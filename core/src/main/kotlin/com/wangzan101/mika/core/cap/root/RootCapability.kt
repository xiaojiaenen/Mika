package com.wangzan101.mika.core.cap.root

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ToolContext

internal const val ROOT = "root"

/** 以 root 跑命令的端口:已 root 的手机上、用户打开了「允许 Mika 执行 root 命令」时由 App 给出,否则不给(工具也就不登记)。 */
interface RootPort {
    /** 以 root 跑 [command],最多 [timeoutMs]。会阻塞,实现自己换到 IO 线程。 */
    suspend fun run(command: String, timeoutMs: Long): RootRun
}

/** 一条 root 命令的结局。 */
sealed interface RootRun {
    /**
     * 跑了。[stdout]、[stderr] 各最多留 1 MB,多的丢掉并计入 [droppedBytes];[timedOut]:到时限被结束。
     */
    data class Done(
        val exitCode: Int, val timedOut: Boolean, val stdout: String, val stderr: String, val droppedBytes: Long, val durationMs: Long,
    ) : RootRun

    /** su 拒绝了(用户在 root 管理器里收回了授权)。 */
    data object Denied : RootRun

    /** su 没回话。 */
    data object NoAnswer : RootRun

    /** 手机上找不到 su 了。 */
    data object Unavailable : RootRun
}

/**
 * root 能力:命令、后台命令、文件进出、按 App 抓包改包。
 *
 * [admin] 为空时只给 [RootRunCommand];[capture] 为空时不登记抓包那几个工具。
 * 两者都由装配层按「用户打开了 root、App 有没有对应的实现」决定。
 */
internal class RootCapability(
    val port: RootPort,
    val admin: RootAdminPort? = null,
    val capture: RootCapturePort? = null,
    /** 给 Mika Hook 模块推配置的通道;模块没装时为 null。 */
    val hookModule: HookModulePort? = null,
    /** Mika 自己的根证书(PEM);抓 HTTPS 时装进目标 App 的信任库。没有时抓包只能看明文。 */
    val caPem: String? = null,
) : Capability {
    override val id = ROOT

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = RootGroup.tools(admin != null, capture != null, hookModule != null)

    override fun sections(env: PromptEnv): List<String> =
        if (RootGroup.tools(admin != null, capture != null, hookModule != null).any { it.name in env.offered }) {
            listOf(env.gate(Prompts.capability(ROOT)))
        } else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        caPem?.let { ctx[CA_KEY] = it }
    }

    /** 任务结束:后台命令、重定向、CA 注入、抓包会话全部收掉(实现自己换到后台线程做完)。 */
    override fun onTaskEnd(ctx: ToolContext) {
        runCatching { admin?.cleanupInBackground() }
        runCatching { capture?.stopAllInBackground() }
    }

    companion object {
        val KEY = CapabilityKey<RootCapability>(ROOT)
        val CA_KEY = CapabilityKey<String>("root.ca")
    }
}

internal val ToolContext.rootPort: RootPort? get() = this[RootCapability.KEY]?.port
internal val ToolContext.rootAdmin: RootAdminPort? get() = this[RootCapability.KEY]?.admin
internal val ToolContext.rootCapture: RootCapturePort? get() = this[RootCapability.KEY]?.capture
internal val ToolContext.rootCaptureCa: String? get() = this[RootCapability.CA_KEY]
internal val ToolContext.hookModule: HookModulePort? get() = this[RootCapability.KEY]?.hookModule
