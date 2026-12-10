package com.wangzan101.mika.core.cap.root

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 一个最小的 HTTP/1.1 中间人代理,只给抓包用。
 *
 * - 明文 HTTP:读请求 → 转发 → 读响应 → 交回;顺带把两边的内容交给 [onExchange]。
 * - HTTPS:收 `CONNECT host:port`,回 200,然后用 [CertAuthority] 现签一张该 host 的证书和 App 握手,
 *   再和真服务器握手;两边解密后的请求/响应各自解析、交给 [onExchange],再把(可能被改过的)内容写回去。
 *
 * 只做 HTTP/1.1:App 请求 HTTP/2 时客户端会看到代理给的证书并按 HTTP/1.1 协商;到真服务器那一侧也强制 HTTP/1.1。
 * 这是抓包工具的常规做法,App 的功能不受影响。
 */
internal class MitmProxy(
    private val authority: CaptureCerts.Issued,
    /** 一次请求和它的响应;返回 true 表示被规则改过。 */
    private val onExchange: (Exchange, Phase) -> Boolean,
) {
    /** 规则在两个时点各跑一次:请求发出去之前(能改请求、能拦),响应读回来之后(能改响应)。 */
    enum class Phase { Request, Response }

    /** 一次请求和它的响应(已解密)。 */
    class Exchange(
        val host: String,
        val port: Int,
        val https: Boolean,
        val method: String,
        val path: String,
        val requestHeaders: MutableMap<String, String>,
        var requestBody: ByteArray,
        var status: Int? = null,
        val responseHeaders: MutableMap<String, String> = linkedMapOf(),
        var responseBody: ByteArray = ByteArray(0),
        /** 规则要求直接拦下这次请求:不连服务器,用当前 status/body 当回复。 */
        var blocked: Boolean = false,
    ) {
        val bytes: Long get() = (requestBody.size + responseBody.size).toLong()
    }

    private var server: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val live = ConcurrentHashMap.newKeySet<Socket>()
    /** 按域名缓存的 SSLContext;同一域名重复握手不再现签证书。 */
    private val contexts = ConcurrentHashMap<String, SSLContext>()

    /** 以服务端身份在 [socket] 上握手;叶子证书用 Mika 的根现签。 */
    private fun serverSocket(socket: Socket, host: String): SSLSocket? = runCatching {
        val ctx = contexts.computeIfAbsent(host) {
            val leaf = CaptureCerts.leaf(authority, host)
            val ks = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("leaf", leaf.key, PASS, arrayOf(leaf.cert, authority.cert))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PASS) }
            SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, java.security.SecureRandom()) }
        }
        (ctx.socketFactory.createSocket(socket, socket.inetAddress.hostAddress, socket.port, true) as SSLSocket).apply {
            useClientMode = false
            // 只谈 http/1.1:代理不做 h2,声明后 App 就按 1.1 发,握手不会因为 ALPN 谈不拢失败
            sslParameters = sslParameters.apply { applicationProtocols = arrayOf("http/1.1") }
            startHandshake()
        }
    }.getOrNull()

    /** 实际监听的端口。 */
    @Volatile var port: Int = 0
        private set

    /** 绑定 127.0.0.1 上的一个空闲端口并开始接连接。 */
    @Synchronized fun start() {
        check(!running.get()) { "already running" }
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress("127.0.0.1", 0), 64)
        server = s
        port = s.localPort
        running.set(true)
        Thread({ acceptLoop(s) }, "mika-mitm-accept").apply { isDaemon = true }.start()
    }

    @Synchronized fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
        live.forEach { runCatching { it.close() } }
        live.clear()
    }

    private fun acceptLoop(s: ServerSocket) {
        var seq = 0
        while (running.get()) {
            val client = try {
                s.accept()
            } catch (_: IOException) {
                break
            }
            live += client
            Thread({ handle(client) }, "mika-mitm-${++seq}").apply { isDaemon = true }.start()
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val input = client.getInputStream().buffered()
            val head = readHead(input) ?: return
            val requestLine = head.lineSequence().firstOrNull().orEmpty()
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val headers = parseHeaders(head)
            if (parts[0].equals("CONNECT", ignoreCase = true)) {
                val (host, port) = splitHostPort(parts[1]) ?: return
                tunnel(client, input, host, port)
            } else {
                plain(client, input, parts[0], parts[1], headers)
            }
        } catch (_: Exception) {
        } finally {
            live -= client
            runCatching { client.close() }
        }
    }

    // ---------- 明文 HTTP ----------

    private fun plain(client: Socket, input: InputStream, method: String, target: String, headers: MutableMap<String, String>) {
        val (host, port, path) = resolve(target, headers) ?: return
        val body = readBody(input, headers)
        val ex = Exchange(host, port, https = false, method = method, path = path, requestHeaders = headers, requestBody = body)
        forward(ex) { out, req ->
            out.write(buildString {
                append("$method $path HTTP/1.1\r\n")
                ex.requestHeaders.forEach { (k, v) ->
                    if (!k.equals("proxy-connection", true) && !k.equals("connection", true) && !k.equals("content-length", true)) {
                        append("$k: $v\r\n")
                    }
                }
                append("Content-Length: ${ex.requestBody.size}\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray())
            if (ex.requestBody.isNotEmpty()) out.write(ex.requestBody)
            out.flush()
        } ?: run {
            writeSimple(client.getOutputStream(), 502, "Bad Gateway")
            return
        }
        reply(client.getOutputStream(), ex, close = true)
    }

    // ---------- HTTPS ----------

    private fun tunnel(client: Socket, input: InputStream, host: String, port: Int) {
        runCatching {
            client.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            client.getOutputStream().flush()
        }.getOrElse { return }

        val clientTls = serverSocket(client, host) ?: return
        try {
            val ci = clientTls.inputStream.buffered()
            val co = clientTls.outputStream
            while (running.get()) {
                val head = readHead(ci) ?: break
                val line = head.lineSequence().firstOrNull().orEmpty().split(' ')
                if (line.size < 2) break
                val reqHeaders = parseHeaders(head)
                val body = readBody(ci, reqHeaders)
                val ex = Exchange(host, port, https = true, method = line[0], path = line[1],
                    requestHeaders = reqHeaders, requestBody = body)
                val ok = forward(ex) { out, _ ->
                    out.write(buildString {
                        append("${ex.method} ${ex.path} HTTP/1.1\r\n")
                        ex.requestHeaders.forEach { (k, v) ->
                            if (!k.equals("connection", true) && !k.equals("content-length", true) &&
                                !k.equals("accept-encoding", true)) {
                                append("$k: $v\r\n")
                            }
                        }
                        append("Content-Length: ${ex.requestBody.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }.toByteArray())
                    if (ex.requestBody.isNotEmpty()) out.write(ex.requestBody)
                    out.flush()
                }
                if (ok == null) {
                    writeSimple(co, 502, "Bad Gateway")
                    break
                }
                reply(co, ex, close = false)
                if (ex.requestHeaders.entries.any { (k, v) -> k.equals("connection", true) && v.contains("close", true) }) break
            }
        } catch (_: Exception) {
        } finally {
            runCatching { clientTls.close() }
        }
    }

    // ---------- 转发一次 ----------

    /**
     * 连上真服务器,把请求写出去,读回响应填进 [ex];返回是否成功。
     * 规则改过请求体或头时,[write] 用的是 [ex] 里改过的内容(调用方读 ex 的字段)。
     */
    private fun forward(ex: Exchange, write: (OutputStream, Exchange) -> Unit): Unit? {
        // 请求阶段:改请求头/体、或者直接拦下
        onExchange(ex, Phase.Request)
        if (ex.blocked) return Unit
        val upstream = runCatching { Socket(ex.host, ex.port) }.getOrNull() ?: return null
        try {
            upstream.soTimeout = SOCKET_TIMEOUT_MS
            val tls = if (ex.https) (plainContext().socketFactory.createSocket(upstream, ex.host, ex.port, true) as SSLSocket).apply {
                sslParameters = sslParameters.apply { applicationProtocols = arrayOf("http/1.1") }
            } else null
            val out = (tls?.outputStream ?: upstream.getOutputStream())
            write(out, ex)
            val input = (tls?.inputStream ?: upstream.getInputStream()).buffered()
            val respHead = readHead(input) ?: return null
            val statusLine = respHead.lineSequence().firstOrNull().orEmpty().split(' ')
            ex.status = statusLine.getOrNull(1)?.toIntOrNull()
            val respHeaders = parseHeaders(respHead)
            ex.responseHeaders.putAll(respHeaders)
            ex.responseBody = readBody(input, respHeaders)
            onExchange(ex, Phase.Response)
            runCatching { tls?.close() }
            return Unit
        } finally {
            runCatching { upstream.close() }
        }
    }

    /** 把 [ex] 里(可能被改过的)响应写回客户端。 */
    private fun reply(out: OutputStream, ex: Exchange, close: Boolean) {
        val status = ex.status ?: 502
        out.write(buildString {
            append("HTTP/1.1 $status ${reason(status)}\r\n")
            ex.responseHeaders.forEach { (k, v) ->
                if (!k.equals("content-length", true) && !k.equals("transfer-encoding", true) && !k.equals("connection", true)) {
                    append("$k: $v\r\n")
                }
            }
            append("Content-Length: ${ex.responseBody.size}\r\n")
            append(if (close) "Connection: close\r\n\r\n" else "Connection: keep-alive\r\n\r\n")
        }.toByteArray())
        if (ex.responseBody.isNotEmpty()) out.write(ex.responseBody)
        out.flush()
    }

    // ---------- 解析 ----------

    /** 读一个消息头(到空行为止);读不到返回 null。 */
    private fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream(1024)
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (buf.size() > MAX_HEAD) return null
        }
        return String(buf.toByteArray(), Charsets.ISO_8859_1)
    }

    private fun parseHeaders(head: String): MutableMap<String, String> {
        val out = linkedMapOf<String, String>()
        head.lineSequence().drop(1).forEach { line ->
            if (line.isEmpty()) return@forEach
            val i = line.indexOf(':')
            if (i > 0) out[line.substring(0, i).trim()] = line.substring(i + 1).trim()
        }
        return out
    }

    /** 按 Content-Length 读正文;chunked 也认。 */
    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val chunked = headers.entries.any { (k, v) -> k.equals("transfer-encoding", true) && v.contains("chunked", true) }
        if (chunked) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLine(input) ?: break
                val size = sizeLine.trim().substringBefore(';').toIntOrNull(16) ?: break
                if (size == 0) {
                    readLine(input)
                    break
                }
                val buf = ByteArray(size)
                var read = 0
                while (read < size) {
                    val n = input.read(buf, read, size - read)
                    if (n < 0) break
                    read += n
                }
                out.write(buf, 0, read)
                readLine(input)
                if (out.size() > MAX_BODY) break
            }
            return out.toByteArray()
        }
        val len = headers.entries.firstOrNull { it.key.equals("content-length", true) }?.value?.trim()?.toIntOrNull()
            ?: return ByteArray(0)
        if (len <= 0) return ByteArray(0)
        val buf = ByteArray(minOf(len, MAX_BODY))
        var read = 0
        while (read < buf.size) {
            val n = input.read(buf, read, buf.size - read)
            if (n < 0) break
            read += n
        }
        return buf.copyOf(read)
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(64)
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else String(buf.toByteArray(), Charsets.ISO_8859_1)
            if (b == '\n'.code) return String(buf.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r')
            buf.write(b)
            if (buf.size() > 8192) return null
        }
    }

    /** 请求行里的目标 → 主机、端口、路径。 */
    private fun resolve(target: String, headers: Map<String, String>): Triple<String, Int, String>? {
        if (target.startsWith("http://")) {
            val url = runCatching { java.net.URI(target) }.getOrNull() ?: return null
            val path = (url.rawPath.ifEmpty { "/" }) + (url.rawQuery?.let { "?$it" } ?: "")
            return Triple(url.host ?: return null, if (url.port > 0) url.port else 80, path)
        }
        val hostHeader = headers.entries.firstOrNull { it.key.equals("host", true) }?.value ?: return null
        val (h, p) = splitHostPort(hostHeader) ?: return null
        return Triple(h, p, target.ifEmpty { "/" })
    }

    private fun splitHostPort(s: String): Pair<String, Int>? {
        if (s.isBlank()) return null
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end < 0) return null
            val host = s.substring(1, end)
            val port = s.substring(end + 1).removePrefix(":").toIntOrNull() ?: 443
            return host to port
        }
        val i = s.lastIndexOf(':')
        if (i < 0) return s to 443
        val port = s.substring(i + 1).toIntOrNull() ?: return s to 443
        return s.substring(0, i) to port
    }

    private fun writeSimple(out: OutputStream, status: Int, reason: String) {
        runCatching {
            out.write("HTTP/1.1 $status $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
        }
    }

    private fun reason(status: Int) = when (status) {
        200 -> "OK"; 204 -> "No Content"; 301 -> "Moved Permanently"; 302 -> "Found"; 304 -> "Not Modified"
        400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 500 -> "Internal Server Error"
        502 -> "Bad Gateway"; 503 -> "Service Unavailable"
        else -> "Status"
    }

    /** 到真服务器那一侧:不校验证书(抓包本来就要看任意站点)。 */
    private fun plainContext(): SSLContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }), java.security.SecureRandom())
    }

    private companion object {
        val PASS = charArrayOf()
        const val SOCKET_TIMEOUT_MS = 30_000
        const val MAX_HEAD = 64 * 1024
        const val MAX_BODY = 8 * 1024 * 1024
    }
}
