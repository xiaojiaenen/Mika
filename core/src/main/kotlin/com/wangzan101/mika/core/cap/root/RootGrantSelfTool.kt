package com.wangzan101.mika.core.cap.root

import com.wangzan101.mika.core.action.Risk as ApprovalRisk
import com.wangzan101.mika.core.action.ActionRisk
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.screen.observation.Trust
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.bool
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.okObj
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 给 Mika 自己开系统权限:无障碍(读屏)、通知监听、使用统计。
 *
 * 这三项在系统设置里要手动点好几层,root 下用命令直接写。开的是 Mika 自己的权限,
 * 不碰别的 App;每项可单独开,也可以一次全开。写的是 secure settings,和用户在设置里点是同一份数据。
 */
internal object RootGrantSelf : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCommand
    override val label = "开 Mika 的系统权限"
    override val risk = Risk.Write
    override val offScreen = true
    override val logged = true

    override val def = ToolDef("root_grant_self", Prompts.tool("root_grant_self"), mapOf(
        "accessibility" to bool("Grant Mika's accessibility service (screen reading). Default false."),
        "notification" to bool("Grant Mika's notification listener (read notifications). Default false."),
        "usageStats" to bool("Grant Mika usage access (which apps are used). Default false."),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.rootPort != null

    override fun approvalRisk(args: JsonObject) = ApprovalRisk(ActionRisk.Irreversible)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val accessibility = a.bool("accessibility", false)
        val notification = a.bool("notification", false)
        val usage = a.bool("usageStats", false)
        if (!accessibility && !notification && !usage) {
            return fail("root_grant_nothing", Feedback["root.grant_nothing"], recoverable = true)
        }
        val port = ctx.rootPort ?: return unavailable()
        val done = mutableListOf<String>()
        val failed = mutableListOf<String>()

        if (accessibility) {
            // 先清空再写,让系统重新绑定(服务上次崩过时不会被记住)
            val cmd = "settings put secure enabled_accessibility_services ''; " +
                "settings put secure enabled_accessibility_services ${q(ACCESSIBILITY_COMPONENT)}; " +
                "settings put secure accessibility_enabled 1"
            if (run(port, cmd)) done += "accessibility" else failed += "accessibility"
        }
        if (notification) {
            // 先启用组件,再用标准命令授权(cmd notification 会写 settings 并让系统重绑)
            val cmd = "pm enable ${q(NOTIFICATION_COMPONENT)}; " +
                "cmd notification allow_listener ${q(NOTIFICATION_COMPONENT)}"
            if (run(port, cmd)) done += "notification" else failed += "notification"
        }
        if (usage) {
            if (run(port, "cmd appops set $MIKA_PACKAGE GET_USAGE_STATS allow")) done += "usageStats" else failed += "usageStats"
        }

        return ToolExecution(okObj {
            put("ok", failed.isEmpty())
            put("granted", done.joinToString(","))
            if (failed.isNotEmpty()) put("failed", failed.joinToString(","))
            put("note", if (failed.isEmpty()) Feedback["root.grant_done"] else Feedback["root.grant_partial"])
        }, observations = listOf(Observation(
            ObsKind.Output,
            "Mika 系统权限:已开 ${done.joinToString(", ").ifEmpty { "无" }}" +
                if (failed.isEmpty()) "" else ";失败 ${failed.joinToString(", ")}",
            source = ROOT,
            place = Place.command("root_grant_self"),
            trust = Trust.Trusted,
        )))
    }

    /** 跑一条命令;非零退出算失败。 */
    private suspend fun run(port: RootPort, command: String): Boolean =
        when (val r = port.run(command, 20_000L)) {
            is RootRun.Done -> r.exitCode == 0 && !r.timedOut
            else -> false
        }

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private const val MIKA_PACKAGE = "com.wangzan101.mika"
    private const val ACCESSIBILITY_COMPONENT = "com.wangzan101.mika/com.wangzan101.mika.a11y.MikaAccessibilityService"
    private const val NOTIFICATION_COMPONENT = "com.wangzan101.mika/com.wangzan101.mika.proactive.NoticeListenerService"
}
