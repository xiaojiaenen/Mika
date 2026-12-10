package com.wangzan101.mika.core.cap.root

import java.io.File
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * 按 App 抓接口:把目标 App 的 TCP 流量经 iptables 引到本机的一个 MITM 代理,解出请求和响应,
 * 按规则改包,记在内存里给 root_capture_read 读。
 *
 * 每个会话做三件事,停的时候原样撤掉:
 * 1. `iptables -t nat` 按这个 App 的 uid 把 80/443 重定向到代理端口;
 * 2. 把 Mika 的根证书 bind mount 进这个 App 的挂载命名空间(只影响它);
 * 3. 起 MITM 代理。
 *
 * 会话在任务结束时由 [stopAllInBackground] 收掉,进程被杀后由下次任务开头的清场收掉。
 */
class RootCapture(
    private val admin: RootAdminPort,
    private val privateDir: File,
) : RootCapturePort {

    /** 一个会话的全部状态。 */
    private class Session(
        val id: String,
        val packageName: String,
        val uid: Int,
        val https: Boolean,
        /** 这次是不是靠 bind mount 让 App 认证书;走模块时为 false,停的时候也就不撤挂载。 */
        val bindMount: Boolean,
        val ports: List<Int>,
        val proxy: MitmProxy,
        val hits: MutableList<RootCaptureHit>,
        val rules: MutableList<Pair<String, RootCaptureRule>>,
        val ruleHits: ConcurrentHashMap<String, Int>,
        val startedAt: Long,
    )

    private val sessions = ConcurrentHashMap<String, Session>()
    private var seq = 0

    /** Mika 的根证书,第一次抓包时生成,之后复用。 */
    private val authority: CaptureCerts.Issued by lazy {
        val file = File(privateDir, "mika-capture-ca.bin")
        loadOrCreate(file)
    }

    private fun loadOrCreate(file: File): CaptureCerts.Issued {
        if (file.isFile) {
            runCatching {
                val ks = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASS) } }
                val alias = ks.aliases().toList().firstOrNull() ?: error("empty")
                val key = ks.getKey(alias, PASS) as java.security.PrivateKey
                val cert = ks.getCertificate(alias) as java.security.cert.X509Certificate
                return CaptureCerts.Issued(cert, key)
            }.onFailure { file.delete() }
        }
        val created = CaptureCerts.selfSigned("Mika Capture CA")
        runCatching {
            privateDir.mkdirs()
            val ks = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("ca", created.key, PASS, arrayOf(created.cert))
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.outputStream().use { ks.store(it, PASS) }
            tmp.renameTo(file)
        }
        return created
    }

    /** 这个会话的 CA 的 PEM;root_capture_start 用它装进目标 App。 */
    fun caPem(): String = CaptureCerts.pem(authority.cert)

    override suspend fun start(
        packageName: String,
        caPem: String,
        includeHttps: Boolean,
        strategy: TrustStrategy,
    ): RootCaptureSession {
        val identity = admin.identity(packageName)
            ?: throw IllegalStateException("$packageName is not installed on this phone.")
        val sessionId = "cap${++seq}"
        // 走模块时不 bind mount:证书由模块在 App 进程里接管,再塞一遍信任库没有意义(还可能让 App 重启后失效)
        val bindMount = includeHttps && strategy == TrustStrategy.BindMount
        val proxy = MitmProxy(authority) { ex, phase -> applyRules(sessionId, ex, phase) }
        proxy.start()
        val ports = portsFor(includeHttps)
        var injected = false
        try {
            // 目标 App 的 CA 目录:把 Mika 的根证书单独放进一个临时目录,再整体 bind 到它的信任库
            if (bindMount) {
                val caDir = File(privateDir, "ca-$sessionId").apply { mkdirs() }
                File(caDir, CaptureCerts.androidStoreName(authority.cert)).writeBytes(authority.cert.encoded)
                admin.injectCa(packageName, caDir.absolutePath)
                injected = true
            }
            // https 为 false 时不碰 443:没有被信任的证书,重定向只会让 App 的 HTTPS 全部失败
            admin.addRedirect(identity.uid, ports, proxy.port)
        } catch (e: Throwable) {
            // 起了一半失败:把已经做的撤掉,别留下半个会话(否则 App 的网络会一直被引到一个死端口)
            runCatching { proxy.stop() }
            if (injected) runCatching { admin.removeCaInjection(packageName) }
            runCatching { admin.removeRedirect(identity.uid, ports, proxy.port) }
            File(privateDir, "ca-$sessionId").deleteRecursively()
            throw e
        }

        val session = Session(sessionId, packageName, identity.uid, includeHttps, bindMount, ports, proxy,
            java.util.Collections.synchronizedList(mutableListOf()),
            java.util.Collections.synchronizedList(mutableListOf()),
            ConcurrentHashMap(), System.currentTimeMillis())
        sessions[sessionId] = session
        return RootCaptureSession(sessionId, packageName, proxy.port, includeHttps)
    }

    override suspend fun stop(sessionId: String) {
        val s = sessions.remove(sessionId) ?: return
        runCatching { s.proxy.stop() }
        runCatching { admin.removeRedirect(s.uid, portsFor(s.https), s.proxy.port) }
        if (s.bindMount) runCatching { admin.removeCaInjection(s.packageName) }
        File(privateDir, "ca-$sessionId").deleteRecursively()
    }

    override suspend fun hits(sessionId: String?, urlContains: String?, limit: Int): List<RootCaptureHit> {
        val all = sessions.values
            .filter { sessionId == null || it.id == sessionId }
            .flatMap { s -> synchronized(s.hits) { s.hits.toList() } }
            .filter { urlContains == null || it.host.contains(urlContains, ignoreCase = true) || it.path.contains(urlContains, ignoreCase = true) }
        return all.takeLast(limit)
    }

    override suspend fun clear(sessionId: String?) {
        sessions.values.filter { sessionId == null || it.id == sessionId }.forEach { s ->
            synchronized(s.hits) { s.hits.clear() }
        }
    }

    override suspend fun addRule(sessionId: String, rule: RootCaptureRule): String {
        val s = sessions[sessionId] ?: throw IllegalStateException("There is no capture session $sessionId.")
        val id = "r${s.rules.size + 1}"
        synchronized(s.rules) { s.rules += id to rule }
        s.ruleHits[id] = 0
        return id
    }

    override suspend fun rules(sessionId: String): List<RootCaptureRuleEntry> {
        val s = sessions[sessionId] ?: return emptyList()
        return synchronized(s.rules) { s.rules.map { (id, rule) -> RootCaptureRuleEntry(id, rule, s.ruleHits[id] ?: 0) } }
    }

    override suspend fun removeRule(sessionId: String, ruleId: String): Boolean {
        val s = sessions[sessionId] ?: return false
        val removed = synchronized(s.rules) { s.rules.removeAll { it.first == ruleId } }
        s.ruleHits.remove(ruleId)
        return removed
    }

    override suspend fun sessions(): List<RootCaptureSessionInfo> = sessions.values.map { s ->
        RootCaptureSessionInfo(s.id, s.packageName, s.proxy.port, s.https,
            synchronized(s.hits) { s.hits.size }, s.startedAt)
    }

    override fun stopAllInBackground() {
        val all = sessions.values.toList()
        sessions.clear()
        all.forEach { s ->
            runCatching { s.proxy.stop() }
            File(privateDir, "ca-${s.id}").deleteRecursively()
        }
        // 重定向和 CA 注入由 RootAdmin.cleanupInBackground 统一撤(它记着自己加过什么)
    }

    /** 一次请求的阶段回调:请求阶段改请求/拦下,响应阶段改响应;响应阶段之后记一条。 */
    private fun applyRules(sessionId: String, ex: MitmProxy.Exchange, phase: MitmProxy.Phase): Boolean {
        val s = sessions[sessionId] ?: return false
        var changed = false
        val url = "https://${ex.host}${ex.path}"
        val rules = synchronized(s.rules) { s.rules.toList() }
        for ((id, rule) in rules) {
            if (rule.urlContains != null && !url.contains(rule.urlContains, ignoreCase = true)) continue
            if (rule.method != null && !rule.method.equals(ex.method, ignoreCase = true)) continue
            if (phase == MitmProxy.Phase.Request) {
                // 次数只在请求阶段数,免得一条规则算两次
                val used = s.ruleHits[id] ?: 0
                if (rule.times != null && used >= rule.times) continue
                s.ruleHits[id] = used + 1
                if (rule.fail) {
                    ex.blocked = true
                    ex.status = 502
                    ex.responseHeaders.clear()
                    ex.responseHeaders["Content-Type"] = "application/json"
                    ex.responseBody = "{\"error\":\"blocked by Mika\"}".toByteArray()
                    changed = true
                    continue
                }
                if (rule.setRequestHeaders.isNotEmpty() || rule.setRequestBody != null) {
                    changed = true
                    for ((k, v) in rule.setRequestHeaders) {
                        if (v == null) ex.requestHeaders.remove(k) else ex.requestHeaders[k] = v
                    }
                    rule.setRequestBody?.let { ex.requestBody = it.toByteArray(Charsets.UTF_8) }
                }
            } else {
                if (rule.changesResponse) {
                    changed = true
                    for ((k, v) in rule.setResponseHeaders) {
                        if (v == null) ex.responseHeaders.remove(k) else ex.responseHeaders[k] = v
                    }
                    rule.setResponseBody?.let { ex.responseBody = it.toByteArray(Charsets.UTF_8) }
                    if (rule.responseReplacements.isNotEmpty()) {
                        var text = String(ex.responseBody, Charsets.UTF_8)
                        for ((from, to) in rule.responseReplacements) text = text.replace(from, to)
                        ex.responseBody = text.toByteArray(Charsets.UTF_8)
                    }
                    rule.setStatus?.let { ex.status = it }
                }
            }
        }
        if (phase == MitmProxy.Phase.Request) return changed
        synchronized(s.hits) {
            s.hits += RootCaptureHit(
                host = ex.host, port = ex.port, method = ex.method, path = ex.path, status = ex.status,
                requestHeaders = ex.requestHeaders.toMap(), requestBody = textOrNull(ex.requestBody),
                responseHeaders = ex.responseHeaders.toMap(), responseBody = textOrNull(ex.responseBody),
                bytes = ex.bytes, atMs = System.currentTimeMillis(), changed = changed,
            )
            // 只留最近 500 条,抓得久也不会把内存吃掉
            while (s.hits.size > MAX_HITS) s.hits.removeAt(0)
        }
        return changed
    }

    /** 二进制正文不给模型看(图片、protobuf 之类),只留文本。 */
    private fun textOrNull(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val text = String(bytes, Charsets.UTF_8)
        // 含大量替换字符说明不是 UTF-8 文本
        val bad = text.count { it == '\uFFFD' }
        if (bad > text.length / 10) return null
        return text.take(MAX_BODY_CHARS)
    }

    /** 抓哪些端口:解 HTTPS 时 80+443;只抓明文时只 80,不去碰 App 的 HTTPS(否则没被信任的证书会让它全线失败)。 */
    private fun portsFor(https: Boolean): List<Int> = if (https) listOf(80, 443) else listOf(80)

    private companion object {
        val PASS = charArrayOf()
        const val MAX_HITS = 500
        const val MAX_BODY_CHARS = 32_000
    }
}
