package com.wangzan101.mika.core.cap.root

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * root 下能做的几件「不只是跑一条命令」的事。和 [RootPort] 分开:这些要状态(在跑的后台命令、临时挂载、抓包会话),
 * 由 App 侧的实现持有;命令本身仍经 [RootPort.run]。
 */
interface RootAdminPort {
    /**
     * 以 root 起一条长驻命令(抓包、监听、大文件处理),输出收进内存,用 [readJob] 按偏移读。
     * 返回后台编号;起不来时抛异常,由工具转成失败。
     */
    suspend fun startJob(command: String, timeoutSec: Int): RootJobStart

    /** 读后台命令从 [offset] 起的输出;进程还在跑时最多等 [waitMs] 新输出。 */
    suspend fun readJob(id: String, offset: Long, waitMs: Long): RootJobRead?

    /** 停掉一个后台命令;已经结束的返回 false。 */
    suspend fun stopJob(id: String): Boolean

    /** 本任务在跑的后台命令。 */
    suspend fun listJobs(): List<RootJobInfo>

    /** 任务结束:停掉全部后台命令,撤掉本任务加的 iptables 规则和临时挂载。实现自己换到后台线程做完。 */
    fun cleanupInBackground()

    /**
     * 把一个文件从手机的任意路径(包括别的 App 的私有目录)复制进 App 自己的私有目录,返回 App 能直接读的绝对路径。
     * 先写临时文件、落盘后原子改名;读不了或写不下时抛异常。这是「root 读到的东西怎么给沙箱用」的唯一通路。
     */
    suspend fun exportFile(source: String, maxBytes: Long): RootExport

    /**
     * 把 App 私有目录里的文件写回手机上的任意路径(包括别的 App 的私有目录、/data/system 这类系统目录)。
     * 先写同目录下的临时文件再原子改名;失败时不留半个文件。
     */
    suspend fun importFile(appPath: String, target: String)

    /**
     * 给一个 App 的挂载命名空间注入一个 CA 目录:之后这个 App 读系统 CA 目录看到的是 [caDir] 里的内容。
     * App 重启后失效,要重新注入。
     */
    suspend fun injectCa(packageName: String, caDir: String): RootCaInjection

    /** 撤销一次 CA 注入(把那个 App 的挂载还原)。 */
    suspend fun removeCaInjection(packageName: String): Boolean

    /** 此刻已经注入过 CA 的包名。 */
    suspend fun injectedPackages(): List<String>

    /**
     * 按 App 的 UID 把 TCP 流量重定向到本地端口;只影响这一个 App,别的 App 照常直连。
     * [ports] 是目标端口列表(通常 80、443);[toPort] 是本地代理端口。
     */
    suspend fun addRedirect(uid: Int, ports: List<Int>, toPort: Int)

    /** 撤掉一次重定向。 */
    suspend fun removeRedirect(uid: Int, ports: List<Int>, toPort: Int)

    /** 此刻还挂着的重定向规则(用于任务结束时清场、以及给模型看现在在抓谁)。 */
    suspend fun redirects(): List<RootRedirect>

    /** 按包名查 uid 和进程号;没装为 null。 */
    suspend fun identity(packageName: String): RootAppIdentity?

    /** 把 Mika 自己的 CA 装成系统级 CA(改系统信任库),返回装在哪、成没成。 */
    suspend fun installSystemCa(caPem: String): RootCaInstall

    /** 撤掉 Mika 装过的系统 CA。 */
    suspend fun removeSystemCa(): Boolean
}

/** 一条后台命令起来了。 */
data class RootJobStart(val id: String, val pid: Int)

/** 读到的输出。[droppedBytes]:比留着的还早、已经被丢掉的字节数。 */
data class RootJobRead(
    val id: String,
    val running: Boolean,
    val exitCode: Int?,
    val output: String,
    val offset: Long,
    val nextOffset: Long,
    val droppedBytes: Long,
)

/** 一个后台命令此刻的样子。 */
data class RootJobInfo(val id: String, val command: String, val running: Boolean, val exitCode: Int?, val runtimeMs: Long)

/** 从 root 侧导出的一个文件。 */
data class RootExport(val appPath: String, val bytes: Long, val truncated: Boolean)

/** 一次 CA 注入。 */
data class RootCaInjection(val packageName: String, val pid: Int, val caDir: String, val store: String)

/** 一条流量重定向。 */
data class RootRedirect(val uid: Int, val ports: List<Int>, val toPort: Int)

/** 给抓包用的一个 App 的网络身份。 */
data class RootAppIdentity(val packageName: String, val uid: Int, val pid: Int?)

/** 装系统 CA 的结果。 */
data class RootCaInstall(val installed: Boolean, val store: String, val detail: String)

/**
 * 抓包端口:按 App 起一个 MITM 代理,把它的 TCP 流量引过来,记下解出来的请求,按规则改包。
 * 明文 HTTP 直接记;HTTPS 用会话的 CA 现签证书。
 */
interface RootCapturePort {
    /**
     * 开始抓 [packageName] 的流量。[caPem] 是 Mika 自己的根证书(装进目标 App 的信任库用的)。
     * [includeHttps] 为 false 时只抓明文 HTTP(不解密,但也不会因为证书问题让 App 报错)。
     */
    suspend fun start(
        packageName: String,
        caPem: String,
        includeHttps: Boolean,
        /** 证书怎么让 App 认:[TrustStrategy.BindMount] 塞信任库,[TrustStrategy.Module] 交给 Hook 模块接管。 */
        strategy: TrustStrategy = TrustStrategy.BindMount,
    ): RootCaptureSession

    /** 停掉抓包,撤掉重定向和注入。 */
    suspend fun stop(sessionId: String)

    /** 读一个会话攒下的记录;不传 [sessionId] 时读当前所有会话。 */
    suspend fun hits(sessionId: String?, urlContains: String?, limit: Int): List<RootCaptureHit>

    /** 清空记录,但不停会话。 */
    suspend fun clear(sessionId: String?)

    /** 在会话上挂一条改包规则,返回规则编号。 */
    suspend fun addRule(sessionId: String, rule: RootCaptureRule): String

    /** 列规则。 */
    suspend fun rules(sessionId: String): List<RootCaptureRuleEntry>

    /** 删规则。 */
    suspend fun removeRule(sessionId: String, ruleId: String): Boolean

    /** 此刻在跑的会话。 */
    suspend fun sessions(): List<RootCaptureSessionInfo>

    /** 任务结束:停掉全部会话并把手机恢复原样。实现自己换到后台线程做完。 */
    fun stopAllInBackground()
}

/** 一个抓包会话。 */
data class RootCaptureSession(val id: String, val packageName: String, val proxyPort: Int, val https: Boolean)

/** 会话此刻的样子。 */
data class RootCaptureSessionInfo(
    val id: String,
    val packageName: String,
    val proxyPort: Int,
    val https: Boolean,
    val hits: Int,
    val startedAtMs: Long,
)

/** 抓包代理收到的一次请求(解出来的)。 */
data class RootCaptureHit(
    val host: String,
    val port: Int,
    val method: String,
    val path: String,
    val status: Int?,
    val requestHeaders: Map<String, String>,
    val requestBody: String?,
    val responseHeaders: Map<String, String>,
    val responseBody: String?,
    val bytes: Long,
    val atMs: Long,
    val changed: Boolean,
)

/** 一条规则和它的编号。 */
data class RootCaptureRuleEntry(val id: String, val rule: RootCaptureRule, val hits: Int)

/**
 * 一条改包规则。[urlContains]、[method] 都可选,给了就要命中才改。
 * [setRequestHeaders]、[setResponseHeaders]:要设的头;值为 null 表示删掉这个头。
 * [setRequestBody]、[setResponseBody]:整个换掉;null 不改。
 * [responseReplacements]:响应体里的字面文字替换(全文替换),按顺序做。
 * [setStatus]:换响应状态码;null 不改。[fail]:直接让这次请求失败,不发给服务器。
 * [times]:命中几次后失效;null 一直有效。
 */
data class RootCaptureRule(
    val urlContains: String? = null,
    val method: String? = null,
    val setRequestHeaders: Map<String, String?> = emptyMap(),
    val setResponseHeaders: Map<String, String?> = emptyMap(),
    val setRequestBody: String? = null,
    val setResponseBody: String? = null,
    val responseReplacements: List<Pair<String, String>> = emptyList(),
    val setStatus: Int? = null,
    val fail: Boolean = false,
    val times: Int? = null,
) {
    /** 这条规则会不会改动请求本身(而不只是看)。 */
    val changesRequest: Boolean get() = setRequestHeaders.isNotEmpty() || setRequestBody != null || fail

    /** 这条规则会不会改动响应。 */
    val changesResponse: Boolean
        get() = setResponseHeaders.isNotEmpty() || setResponseBody != null ||
            responseReplacements.isNotEmpty() || setStatus != null

    /** 这条规则会不会改任何东西;只带匹配条件、不带改法的规则没有意义。 */
    val changesAnything: Boolean get() = changesRequest || changesResponse

    /** 给模型和运行记录看的写法:只写设了的项,值为 null 的头写成 null。 */
    fun describe(): JsonObject = buildJsonObject {
        urlContains?.let { put("urlContains", JsonPrimitive(it)) }
        method?.let { put("method", JsonPrimitive(it)) }
        if (setRequestHeaders.isNotEmpty()) put("setRequestHeaders", headerJson(setRequestHeaders))
        if (setResponseHeaders.isNotEmpty()) put("setResponseHeaders", headerJson(setResponseHeaders))
        setRequestBody?.let { put("setRequestBody", JsonPrimitive(it)) }
        setResponseBody?.let { put("setResponseBody", JsonPrimitive(it)) }
        if (responseReplacements.isNotEmpty()) put("responseReplacements", JsonArray(responseReplacements.map { (from, to) ->
            buildJsonObject { put("from", JsonPrimitive(from)); put("to", JsonPrimitive(to)) }
        }))
        setStatus?.let { put("setStatus", JsonPrimitive(it)) }
        if (fail) put("fail", JsonPrimitive(true))
        times?.let { put("times", JsonPrimitive(it)) }
    }

    private fun headerJson(h: Map<String, String?>): JsonObject =
        JsonObject(h.mapValues { (_, v) -> if (v == null) JsonPrimitive(null as String?) else JsonPrimitive(v) })
}
