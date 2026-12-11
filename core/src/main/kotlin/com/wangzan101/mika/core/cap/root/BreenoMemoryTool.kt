package com.wangzan101.mika.core.cap.root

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
import com.wangzan101.mika.core.tool.OutputClip
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.okObj
import com.wangzan101.mika.core.tool.str
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 读小布记忆。
 *
 * 记忆库在 ColorOS 上是加密的,root 直接拷出来打不开。真正能读的是 mika-hook 模块:
 * 它 hook 小布记忆的 DataShareProvider.call,借宿主已初始化的 Room 连接只读查询,
 * 结果塞进 Bundle。这里用 root 跑标准的 `content call` 命令发起查询,再解出结果。
 *
 * 需要先装 Mika Hook 模块并在 LSPosed 里勾选 com.oplus.aimemory。没有模块时
 * `content call` 会返回普通错误,工具如实说明,不假装成功。
 */
internal object BreenoMemoryRead : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCommand
    override val label = "读小布记忆"
    override val risk = Risk.Read
    override val offScreen = true
    override val logged = true

    /** 三种固定操作,和 mika-hook 的协议对齐。 */
    private val OPS = setOf("search", "orders", "places")

    override val def = ToolDef("breeno_memory_read", Prompts.tool("breeno_memory_read"), mapOf(
        "operation" to str(
            "What to read from Breeno memory. 'search' = general memories (notes, saved articles, screenshots); " +
                "'orders' = food delivery / shipping / tickets / bills; 'places' = saved addresses and locations.",
        ),
        "query" to str("Optional keyword to filter. Leave empty to read the most recent items."),
        "limit" to int("How many items to return, 1-30 (default 10).", 1, 30),
    ), listOf("operation"))

    override fun available(ctx: ToolContext) = ctx.rootPort != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val op = a.str("operation", max = 40)!!.trim()
        if (op !in OPS) {
            return fail("breeno_memory_bad_op", "operation must be one of ${OPS.joinToString("/")}.", recoverable = true)
        }
        val query = a.str("query", max = 200).orEmpty()
        val limit = a.int("limit", 1, 30) ?: 10

        val port = ctx.rootPort ?: return unavailable()
        val command = buildCommand(op, query, limit)
        return when (val r = port.run(command, 30_000L)) {
            RootRun.Denied -> denied()
            RootRun.NoAnswer -> noAnswer()
            RootRun.Unavailable -> unavailable()
            is RootRun.Done -> parse(r, op, query)
        }
    }

    /** 构造 content call 命令。参数用单引号包裹并转义,避免 shell 注入。 */
    private fun buildCommand(op: String, query: String, limit: Int): String {
        val request = "{\"version\":1,\"operation\":${jsonStr(op)}," +
            "\"args\":{\"query\":${jsonStr(query)},\"limit\":$limit}}"
        val arg = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(request.toByteArray(StandardCharsets.UTF_8))
        return "content call --uri ${shellQuote(URI)} --method ${shellQuote(METHOD)} --arg ${shellQuote(arg)}"
    }

    /** 解出 Bundle 里的结果。成功时把记忆条目作为结构化数据返回。 */
    private fun parse(r: RootRun.Done, op: String, query: String): ToolExecution {
        val stdout = r.stdout
        val encoded = extractBridge(stdout)
        if (encoded == null) {
            val hint = when {
                stdout.contains("Could not find provider") -> "Mika Hook module is not installed or com.oplus.aimemory is not in its LSPosed scope."
                stdout.contains("errorCode") -> "The hook did not answer. Check that Mika Hook is enabled and the phone was rebooted."
                else -> "Breeno memory bridge did not respond."
            }
            return fail("breeno_memory_unavailable", hint, recoverable = false)
        }
        val json = decodeBridge(encoded)
        if (json == null) return fail("breeno_memory_bad_result", "Could not decode the memory response.", recoverable = false)

        // 结果可能很大,裁剪后返回;记忆是读到的外部数据,标为不可信。
        val (out, clipped) = OutputClip.clip(json)
        val note = Feedback["breeno.memory.note"]
        return ToolExecution(buildJsonObject {
            put("ok", true)
            put("operation", op)
            if (query.isNotBlank()) put("query", query)
            put("memory", Untrusted.wrap(out))
            if (clipped) put("hint", Feedback["root.truncated"])
            put("note", note)
        }, observations = listOf(Observation(
            ObsKind.Output,
            "小布记忆($op${if (query.isBlank()) "" else ":$query"}):\n$out",
            source = ROOT,
            place = Place.command("breeno_memory_read $op"),
            trust = Trust.Untrusted,
        )))
    }

    /** 从 content call 的 stdout 里取 mika_memory_bridge 的值。 */
    private fun extractBridge(stdout: String): String? {
        val marker = "$RESULT_KEY="
        val i = stdout.indexOf(marker)
        if (i < 0) return null
        val start = i + marker.length
        val end = stdout.indexOf('}', start).takeIf { it > start } ?: stdout.length
        return stdout.substring(start, end).trim().trim(',', ']', ' ').takeIf { it.isNotBlank() }
    }

    /** 解 base64,去掉版本前缀。 */
    private fun decodeBridge(encoded: String): String? {
        val body = if (encoded.startsWith("1:")) encoded.substring(2) else return null
        val raw = runCatching { Base64.getUrlDecoder().decode(body) }.getOrNull() ?: return null
        if (raw.isEmpty() || raw.size > MAX_RESULT) return null
        return String(raw, StandardCharsets.UTF_8)
    }

    private fun jsonStr(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
        append('"')
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** 和 mika-hook 的 MemoryBridge 一致。 */
    private const val URI = "content://com.oplus.aimemory.provider.DataShareProvider"
    private const val METHOD = "io.github.mika.coloros_memory.query.v1"
    private const val RESULT_KEY = "mika_memory_bridge"
    private const val MAX_RESULT = 320 * 1024
}
