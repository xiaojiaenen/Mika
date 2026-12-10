package com.wangzan101.mika.core.cap.root

import com.wangzan101.mika.core.action.ActionRisk
import com.wangzan101.mika.core.action.Risk as ApprovalRisk
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.screen.observation.Trust
import com.wangzan101.mika.core.screen.observation.Untrusted
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.bool
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.okObj
import com.wangzan101.mika.core.tool.str
import com.wangzan101.mika.core.model.takeWhole
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 一次读多少条记录。 */
private const val HITS_MAX = 100
/** 一条记录里正文最多多少字。 */
private const val BODY_MAX = 8_000

/**
 * 开始抓一个 App 的接口:按它的 UID 把 TCP 流量引到本地代理,明文 HTTP 直接记,HTTPS 用 Mika 自己的 CA 现签证书解密。
 * 只影响这一个 App。微信、银行、支付宝这类做了证书固定的 App 抓不到,工具会说明。
 */
internal object RootCaptureStart : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCapture
    override val label = "抓 App 接口"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef("root_capture_start", Prompts.tool("root_capture_start"), mapOf(
        "package" to str("Package name of the app to capture, e.g. com.xingin.xhs. Only this app is affected."),
        "https" to bool("Also decrypt HTTPS with Mika's own CA (default true). Set false to only see plain HTTP and the host names."),
    ), listOf("package"))

    override fun available(ctx: ToolContext) = ctx.rootCapture != null

    override fun approvalRisk(args: JsonObject) = ApprovalRisk(ActionRisk.Irreversible)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val pkg = a.str("package", max = 200)!!
        val https = a.bool("https", true)
        val capture = ctx.rootCapture!!
        val module = ctx.hookModule

        // 证书固定的 App 只有模块能抓:它替我们接管 App 内部的校验
        val strategy = TrustStrategyPick.of(pkg, module?.let { runCatching { it.status(pkg) }.getOrNull() })
        if (isProtected(pkg) && strategy != TrustStrategy.Module) {
            return fail("root_capture_protected", Feedback.format("root.capture_protected", "pkg" to pkg), recoverable = false)
        }
        val ca = ctx.rootCaptureCa.orEmpty()
        if (https && ca.isBlank()) {
            return fail("root_capture_no_ca", Feedback["root.capture_no_ca"], recoverable = false)
        }
        val session = runCatching { capture.start(pkg, ca, https, strategy) }.getOrElse {
            return fail("root_capture_failed", it.message ?: "Could not start capturing $pkg.", recoverable = true)
        }
        // 走模块时把配置推过去:让 App 信任 Mika 的证书、顺带记明文
        if (strategy == TrustStrategy.Module && module != null) {
            runCatching { module.configure(pkg, trust = true, caPem = ca, logCrypto = true, session = session.id) }
        }
        return ToolExecution(okObj {
            put("sessionId", session.id); put("package", pkg); put("proxyPort", session.proxyPort); put("https", session.https)
            put("trustVia", if (strategy == TrustStrategy.Module) "module" else "certificate")
            put("note", Feedback.format("root.capture_started", "pkg" to pkg))
            if (strategy == TrustStrategy.Module) put("moduleNote", Feedback["root.capture_module_restart"])
        }, observations = listOf(Observation(ObsKind.Output, "开始抓 $pkg 的接口(会话 ${session.id})", source = ROOT,
            place = Place.command("root_capture_start $pkg"), trust = Trust.Trusted, authored = pkg)))
    }
}

/**
 * 读抓到的接口。默认读所有会话最近的那些;给了 sessionId 只读那一个。
 * 每条带方法、地址、状态码、请求体、响应体(截断);被规则改过的标 changed。
 */
internal object RootCaptureRead : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCapture
    override val label = "读抓到的接口"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef("root_capture_read", Prompts.tool("root_capture_read"), mapOf(
        "sessionId" to str("Session id from root_capture_start. Omit to read every running session."),
        "urlContains" to str("Only requests whose address contains this text."),
        "limit" to int("At most this many, newest last (default 30, at most $HITS_MAX).", 1, HITS_MAX),
        "maxChars" to int("Body characters to return per request (default 2000, at most $BODY_MAX).", 100, BODY_MAX),
        "clear" to bool("Clear what is returned after reading it (default false)."),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.rootCapture != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val capture = ctx.rootCapture!!
        val sessionId = a.str("sessionId", max = 100)
        val urlContains = a.str("urlContains", max = 500)
        val limit = a.int("limit", 1, HITS_MAX) ?: 30
        val maxChars = a.int("maxChars", 100, BODY_MAX) ?: 2_000
        val hits = runCatching { capture.hits(sessionId, urlContains, limit) }.getOrElse {
            return fail("root_capture_failed", it.message ?: "Could not read the capture.", recoverable = true)
        }
        if (a.bool("clear", false)) runCatching { capture.clear(sessionId) }
        if (hits.isEmpty()) {
            return ToolExecution(okObj { put("hits", JsonArray(emptyList<JsonPrimitive>())); put("note", Feedback["root.capture_empty"]) })
        }
        val out = hits.map { h ->
            val red = Redactor.network(url = "https://${h.host}${h.path}", body = h.responseBody,
                headers = h.requestHeaders + h.responseHeaders)
            buildJsonObject {
                put("method", h.method)
                put("url", red.url)
                h.status?.let { put("status", it) }
                put("at", h.atMs)
                if (h.changed) put("changed", true)
                if (h.requestHeaders.isNotEmpty()) put("requestHeaders", headersJson(h.requestHeaders))
                h.requestBody?.let { put("requestBody", Untrusted.wrap(it.takeWhole(maxChars))) }
                if (h.responseHeaders.isNotEmpty()) put("responseHeaders", headersJson(h.responseHeaders))
                red.body?.let { put("responseBody", Untrusted.wrap(it.takeWhole(maxChars))) }
                put("bytes", h.bytes)
            }
        }
        return ToolExecution(okObj {
            put("count", hits.size)
            put("hits", JsonArray(out))
            put("note", Feedback["root.capture_untrusted"])
        }, observations = listOf(Observation(ObsKind.Output, "抓到 ${hits.size} 条接口记录", source = ROOT,
            place = Place.command("root_capture_read"), trust = Trust.Untrusted, authored = "")))
    }

    private fun headersJson(h: Map<String, String>) = JsonObject(h.mapValues { (_, v) -> JsonPrimitive(v) })
}

/** 停掉抓包:撤掉重定向、CA 注入和代理。 */
internal object RootCaptureStop : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCapture
    override val label = "停抓包"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef("root_capture_stop", Prompts.tool("root_capture_stop"), mapOf(
        "sessionId" to str("Session to stop. Omit to stop every session and undo every redirect."),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.rootCapture != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val capture = ctx.rootCapture!!
        val id = a.str("sessionId", max = 100)
        val stopped = runCatching {
            if (id != null) { capture.stop(id); listOf(id) } else capture.sessions().map { s -> capture.stop(s.id); s.id }
        }.getOrElse { return fail("root_capture_failed", it.message ?: "Could not stop capturing.", recoverable = true) }
        return ToolExecution(okObj {
            put("stopped", JsonArray(stopped.map(::JsonPrimitive)))
            put("note", Feedback["root.capture_stopped"])
        })
    }
}

/**
 * 给抓包挂一条改包规则:改请求头、改请求体、改响应体、改状态码、或者直接让这个请求失败。
 * 规则只对这一个 App 的抓包会话生效,停抓包就没了。
 */
internal object RootCaptureRuleTool : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCapture
    override val label = "改包规则"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef("root_capture_rule", Prompts.tool("root_capture_rule"), mapOf(
        "sessionId" to str("Session to add the rule to. Omit when only one session is running."),
        "urlContains" to str("Only requests whose address contains this text."),
        "method" to str("Only this HTTP method, e.g. GET or POST."),
        "setRequestHeader" to str("A request header to set, written as name: value. Repeat the call for more; use name: to delete one."),
        "setResponseHeader" to str("A response header to set, written as name: value. Repeat the call for more; use name: to delete one."),
        "setRequestBody" to str("Replace the whole request body with this text.", ),
        "setResponseBody" to str("Replace the whole response body with this text."),
        "responseReplace" to str("Replace text in the response body, written as old=>new. Repeat the call for more."),
        "setStatus" to int("Replace the response status code, 100-599.", 100, 599),
        "fail" to bool("Make the request fail without reaching the server (default false)."),
        "times" to int("Stop applying after this many matches. Omit to keep applying.", 1),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.rootCapture != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val capture = ctx.rootCapture!!
        val sessions = runCatching { capture.sessions() }.getOrElse {
            return fail("root_capture_failed", it.message ?: "Could not list sessions.", recoverable = true)
        }
        if (sessions.isEmpty()) return fail("root_capture_no_session", Feedback["root.capture_no_session"], recoverable = true)
        val id = a.str("sessionId", max = 100) ?: sessions.singleOrNull()?.id
            ?: return fail("root_capture_ambiguous", Feedback["root.capture_ambiguous"], recoverable = true)
        if (sessions.none { it.id == id }) return fail("root_capture_no_session", Feedback.format("root.capture_unknown_session", "id" to id))

        val rule = RootCaptureRule(
            urlContains = a.str("urlContains", max = 500),
            method = a.str("method", max = 20),
            setRequestHeaders = header(a.str("setRequestHeader", max = 2_000)),
            setResponseHeaders = header(a.str("setResponseHeader", max = 2_000)),
            setRequestBody = a.str("setRequestBody", max = 64_000),
            setResponseBody = a.str("setResponseBody", max = 64_000),
            responseReplacements = replacement(a.str("responseReplace", max = 4_000)),
            setStatus = a.int("setStatus", 100, 599),
            fail = a.bool("fail", false),
            times = a.int("times", 1, Int.MAX_VALUE),
        )
        if (!rule.changesAnything) {
            return fail("root_capture_empty_rule", Feedback["root.capture_empty_rule"], recoverable = true)
        }
        val ruleId = runCatching { capture.addRule(id, rule) }.getOrElse {
            return fail("root_capture_failed", it.message ?: "Could not add the rule.", recoverable = true)
        }
        return ToolExecution(okObj {
            put("sessionId", id); put("ruleId", ruleId)
            put("rule", rule.describe())
        })
    }

    /** `name: value` → 一条头;`name:`(冒号后为空)→ 删掉这个头(值为 null)。 */
    private fun header(raw: String?): Map<String, String?> {
        if (raw.isNullOrBlank()) return emptyMap()
        val name = raw.substringBefore(':').trim()
        if (name.isEmpty()) return emptyMap()
        val value = raw.substringAfter(':', "").trim()
        return mapOf(name to value.ifEmpty { null })
    }

    /** `old=>new` → 一条替换。 */
    private fun replacement(raw: String?): List<Pair<String, String>> {
        if (raw.isNullOrBlank() || "=>" !in raw) return emptyList()
        val from = raw.substringBefore("=>")
        val to = raw.substringAfter("=>")
        return if (from.isEmpty()) emptyList() else listOf(from to to)
    }
}

/** 列此刻在跑的抓包会话和它们挂的规则。 */
internal object RootCaptureList : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCapture
    override val label = "看抓包状态"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef("root_capture_list", Prompts.tool("root_capture_list"), mapOf(
        "sessionId" to str("Also list the rules of this session."),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.rootCapture != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val capture = ctx.rootCapture!!
        val sessions = runCatching { capture.sessions() }.getOrElse {
            return fail("root_capture_failed", it.message ?: "Could not list sessions.", recoverable = true)
        }
        val id = a.str("sessionId", max = 100)
        val rules = id?.let { sid -> runCatching { capture.rules(sid) }.getOrElse { emptyList() } }.orEmpty()
        return ToolExecution(okObj {
            put("sessions", JsonArray(sessions.map { s -> buildJsonObject {
                put("sessionId", s.id); put("package", s.packageName); put("proxyPort", s.proxyPort)
                put("https", s.https); put("hits", s.hits); put("startedAt", s.startedAtMs)
            } }))
            if (id != null) put("rules", JsonArray(rules.map { e -> buildJsonObject {
                put("ruleId", e.id); put("hits", e.hits); put("rule", e.rule.describe())
            } }))
            if (sessions.isEmpty()) put("note", Feedback["root.capture_none"])
        })
    }
}

/**
 * 这些包做了证书固定(SSL Pinning)或自带 TLS 栈。只靠 bind mount 把根证书塞进信任库抓不到它们:
 * 固定校验不走系统信任库,而是把服务器证书的指纹硬编码在代码里。
 *
 * 装了 Mika Hook 模块时能抓——模块在 App 进程里把校验接管掉。没装时工具直接拒绝,省得用户白等。
 */
private val PROTECTED_PACKAGES = setOf(
    "com.tencent.mm",              // 微信
    "com.tencent.mobileqq",        // QQ
    "com.eg.android.AlipayGphone", // 支付宝
    "com.unionpay",                // 银联
    "com.icbc", "com.chinamworld.main", "com.cmbchina.ccd.pluto.cmbActivity",
    "com.antfortune.wealth",       // 蚂蚁财富
    "com.taobao.taobao", "com.tmall.wireless",
)

internal fun isProtected(packageName: String): Boolean = packageName in PROTECTED_PACKAGES
