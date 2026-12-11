package com.wangzan101.mika.core.cap.root

import com.wangzan101.mika.core.action.ActionRisk
import com.wangzan101.mika.core.action.Risk as ApprovalRisk
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.prompt.Prompts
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
import com.wangzan101.mika.core.tool.argStr
import com.wangzan101.mika.core.tool.bool
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.okObj
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** root 命令申报的「在哪里」:确认卡片据此显示成 root 命令,而不是某个 App。 */
const val ROOT_CONFIRM_APP = "root"

/** 命令最长多少字;会改动东西的那几条确认卡片上整条显示。 */
private const val COMMAND_MAX = 4_000
private const val DEFAULT_TIMEOUT_SEC = 30
private const val MAX_TIMEOUT_SEC = 300
/** 后台命令一次最多读多少字节。 */
private const val JOB_READ_MAX = 64 * 1024

/**
 * 以 root 跑一条 Android shell 命令(经 su,uid 0),返回退出码、标准输出与标准错误(长的留头尾)。
 * 只读的命令(见 [RootCommandClass])直接跑;其余按参数声明成要问的一步:询问时先给用户看这条命令,同意了才跑。
 * 不动屏幕,进动作清单。
 */
internal object RootRunCommand : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootCommand
    override val label = "root 命令"
    override val risk = Risk.Write
    override val offScreen = true
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("root_run_command", Prompts.tool("root_run_command"), mapOf(
        "command" to buildJsonObject {
            put("type", "string"); put("description", "The Android shell command to run as root, 1-$COMMAND_MAX characters.")
            put("minLength", 1); put("maxLength", COMMAND_MAX)
        },
        "timeoutSec" to int("Time limit in seconds, 1-$MAX_TIMEOUT_SEC (default $DEFAULT_TIMEOUT_SEC). The command is stopped when it runs out.", 1, MAX_TIMEOUT_SEC),
        "background" to bool("Run in the background and return a job id (default false). Use root_job_output to read its output."),
    ), listOf("command"))

    override fun available(ctx: ToolContext) = ctx.rootPort != null

    /** 只读命令算只读;会改动的算不可逆(记进审批),但不再逐条问——用户打开「允许 root 命令」本身就是授权。 */
    override fun approvalRisk(args: JsonObject): ApprovalRisk {
        val command = (args["command"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return if (command.isNotEmpty() && RootCommandClass.classify(command) == RootCommandClass.Kind.ReadOnly) ApprovalRisk(ActionRisk.Read)
        else ApprovalRisk(ActionRisk.Irreversible)
    }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val command = a.str("command", max = COMMAND_MAX)!!
        val timeoutSec = a.int("timeoutSec", 1, MAX_TIMEOUT_SEC) ?: DEFAULT_TIMEOUT_SEC
        if (a.bool("background", false)) return background(command, timeoutSec, ctx)
        return when (val r = ctx.rootPort!!.run(command, timeoutSec * 1000L)) {
            is RootRun.Done -> done(r, command)
            RootRun.Denied -> denied()
            RootRun.NoAnswer -> noAnswer()
            RootRun.Unavailable -> unavailable()
        }
    }

    private suspend fun background(command: String, timeoutSec: Int, ctx: ToolContext): ToolExecution {
        val admin = ctx.rootAdmin ?: return fail("root_background_unsupported", Feedback["root.background_unsupported"], recoverable = false)
        val started = runCatching { admin.startJob(command, timeoutSec) }.getOrElse {
            return fail("root_job_failed", it.message ?: "The background command did not start.", recoverable = false)
        }
        return ToolExecution(okObj {
            put("ok", true); put("jobId", started.id); put("pid", started.pid); put("background", true)
            put("command", command)
            put("note", Feedback["root.background_started"])
        }, observations = listOf(Observation(ObsKind.Output, "后台 root 命令已启动(${started.id}):\n$command", source = ROOT,
            place = Place.command("root_run_command「${command.take(200)}」"), trust = Trust.Untrusted, authored = command)))
    }

    /**
     * 跑完的结果。输出(失败的也是事实)可能被回答引用,记成一条观察:命令是助手自己写的,输出里原样的回显不算读到的;
     * 读的多是别的 App 的数据,只当数据。
     */
    private fun done(r: RootRun.Done, command: String): ToolExecution {
        val (out, outClipped) = OutputClip.clip(r.stdout)
        val (err, errClipped) = OutputClip.clip(r.stderr, head = 1_000, tail = 3_000)
        val hints = listOfNotNull(
            Feedback["root.timed_out"].takeIf { r.timedOut },
            Feedback["root.truncated"].takeIf { outClipped || errClipped || r.droppedBytes > 0 },
        )
        return ToolExecution(buildJsonObject {
            put("ok", r.exitCode == 0 && !r.timedOut); put("exitCode", r.exitCode); put("timedOut", r.timedOut); put("durationMs", r.durationMs)
            put("stdout", Untrusted.wrap(out)); put("stderr", Untrusted.wrap(err))
            if (r.droppedBytes > 0) put("droppedBytes", r.droppedBytes)
            if (hints.isNotEmpty()) put("hint", hints.joinToString(" "))
        }, observations = listOf(Observation(ObsKind.Output, "退出码 ${r.exitCode}:\n$out", source = ROOT,
            place = Place.command("root_run_command「${command.take(200)}」"), trust = Trust.Untrusted, authored = command)))
    }

    /** root 命令失败一律不可重试。 */
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("command")
}

/** root 命令的三种失败共用;后台命令那几个工具也用它。 */
internal fun denied() = fail("root_denied", Feedback["root.denied"], recoverable = false)
internal fun noAnswer() = fail("root_no_answer", Feedback["root.no_answer"], recoverable = false)
internal fun unavailable() = fail("root_unavailable", Feedback["root.unavailable"], recoverable = false)

/** 后台命令:列、读、停。命令本身用 root_run_command 的 background 起。 */
internal object RootJobOutput : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootJob
    override val label = "读 root 后台命令"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef("root_job_output", Prompts.tool("root_job_output"), mapOf(
        "jobId" to str("Job id from root_run_command with background, or from root_job_list. Omit to list the jobs."),
        "offset" to int("Read from this byte offset in the output (default 0, or nextOffset from the previous read).", 0),
        "waitSec" to int("Wait up to this many seconds for new output (default 0, at most 30).", 0, 30),
        "maxBytes" to int("Return at most this many bytes (default 16384, at most $JOB_READ_MAX).", 1, JOB_READ_MAX),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.rootAdmin != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val admin = ctx.rootAdmin!!
        val id = a.str("jobId", max = 100)
        if (id == null) {
            val jobs = runCatching { admin.listJobs() }.getOrElse { return fail("root_job_failed", it.message ?: "Could not list jobs.", false) }
            return ToolExecution(okObj {
                put("jobs", JsonArray(jobs.map { j -> buildJsonObject {
                    put("jobId", j.id); put("command", Untrusted.wrap(j.command.take(300)))
                    put("running", j.running); j.exitCode?.let { put("exitCode", it) }; put("runtimeMs", j.runtimeMs)
                } }))
                if (jobs.isEmpty()) put("note", Feedback["root.no_jobs"])
            })
        }
        val offset = (a.int("offset", 0, Int.MAX_VALUE) ?: 0).toLong()
        val waitMs = (a.int("waitSec", 0, 30) ?: 0) * 1000L
        val max = a.int("maxBytes", 1, JOB_READ_MAX) ?: 16_384
        val r = runCatching { admin.readJob(id, offset, waitMs) }.getOrElse {
            return fail("root_job_failed", it.message ?: "Could not read the job.", false)
        } ?: return fail("root_job_not_found", Feedback.format("root.job_not_found", "id" to id))
        val text = if (r.output.length > max) r.output.take(max) else r.output
        val cut = r.output.length > max
        return ToolExecution(okObj {
            put("jobId", r.id); put("running", r.running); r.exitCode?.let { put("exitCode", it) }
            put("output", Untrusted.wrap(text))
            put("offset", r.offset); put("nextOffset", r.nextOffset); put("droppedBytes", r.droppedBytes)
            if (cut) put("truncated", true)
            if (!r.running && r.exitCode != null) put("note", Feedback["root.job_finished"])
        })
    }
}

internal object RootJobStop : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootJob
    override val label = "停 root 后台命令"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef("root_job_stop", Prompts.tool("root_job_stop"), mapOf(
        "jobId" to str("Job id to stop."),
    ), listOf("jobId"))

    override fun available(ctx: ToolContext) = ctx.rootAdmin != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("jobId", max = 100)!!
        val stopped = runCatching { ctx.rootAdmin!!.stopJob(id) }.getOrElse {
            return fail("root_job_failed", it.message ?: "Could not stop the job.", false)
        }
        if (!stopped) return fail("root_job_not_running", Feedback.format("root.job_not_running", "id" to id))
        return ToolExecution(okObj { put("jobId", id); put("stopped", true) })
    }
}

/**
 * root 读文件进工作区:从手机任意路径(含别的 App 的私有目录)复制进 App 私有目录,返回沙箱能读的路径。
 * 这是「root 看到的东西怎么给模型用」的通路——root 命令的输出只有 1 MB,大文件必须走这条。
 */
internal object RootCopyOut : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootFile
    override val label = "root 取文件"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef("root_copy_out", Prompts.tool("root_copy_out"), mapOf(
        "path" to str("Absolute path on the phone to read, e.g. /data/data/<pkg>/databases/app.db. Globs are not expanded."),
        "maxMB" to int("Refuse files larger than this many megabytes (default 64, at most 512).", 1, 512),
        "workspacePath" to str("Optional path under /workspace to copy the file to as well, e.g. /workspace/inbox/app.db."),
    ), listOf("path"))

    override fun available(ctx: ToolContext) = ctx.rootAdmin != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 4096)!!
        val maxMb = a.int("maxMB", 1, 512) ?: 64
        val wsPath = a.str("workspacePath", max = 4096)
        val admin = ctx.rootAdmin!!
        val exported = runCatching { admin.exportFile(path, maxMb.toLong() * 1024 * 1024) }.getOrElse {
            return fail("root_file_failed", it.message ?: "Could not read $path as root.", recoverable = true)
        }
        return ToolExecution(okObj {
            put("path", path); put("appPath", exported.appPath); put("bytes", exported.bytes)
            if (exported.truncated) put("truncated", true)
            wsPath?.let { put("workspacePath", it) }
            put("note", Feedback["root.file_copied"])
        }, observations = listOf(Observation(ObsKind.Output, "root 读到文件 $path(${exported.bytes} 字节)", source = ROOT,
            place = Place.file(path), trust = Trust.Untrusted, authored = path)))
    }
}

/** root 写文件:把 App 私有目录里的文件写回手机上任意路径。改别的 App 的数据、放系统文件都走这条。 */
internal object RootCopyIn : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootFile
    override val label = "root 写文件"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef("root_copy_in", Prompts.tool("root_copy_in"), mapOf(
        "appPath" to str("Absolute path of a file Mika can already read (a workspace file, or what root_copy_out returned)."),
        "target" to str("Absolute path on the phone to write, e.g. /data/data/<pkg>/databases/app.db."),
    ), listOf("appPath", "target"))

    override fun available(ctx: ToolContext) = ctx.rootAdmin != null

    /** 写别的 App 的数据、系统目录:一律算不可逆,询问时先给用户看。 */
    override fun approvalRisk(args: JsonObject) = ApprovalRisk(ActionRisk.Irreversible)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val appPath = a.str("appPath", max = 4096)!!
        val target = a.str("target", max = 4096)!!
        runCatching { ctx.rootAdmin!!.importFile(appPath, target) }.getOrElse {
            return fail("root_file_failed", it.message ?: "Could not write $target as root.", recoverable = true)
        }
        return ToolExecution(okObj { put("appPath", appPath); put("target", target); put("written", true) })
    }
}

/** root 删文件:显式一条,不和 shell 混在一起,好让用户看清楚删的是什么。 */
internal object RootDelete : AgentTool {
    override val capability: String get() = ROOT
    override val verb = Verb.RootFile
    override val label = "root 删文件"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef("root_delete", Prompts.tool("root_delete"), mapOf(
        "path" to str("Absolute path to delete on the phone."),
        "recursive" to bool("Delete a directory and everything under it (default false)."),
    ), listOf("path"))

    override fun available(ctx: ToolContext) = ctx.rootAdmin != null

    override fun approvalRisk(args: JsonObject) = ApprovalRisk(ActionRisk.Irreversible)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 4096)!!
        val recursive = a.bool("recursive", false)
        if (path == "/" || path.isBlank()) return fail("root_delete_refused", Feedback["root.delete_root"], recoverable = false)
        val cmd = if (recursive) "rm -rf ${PermissionQuote.of(path)}" else "rm -f ${PermissionQuote.of(path)}"
        return when (val r = ctx.rootPort!!.run("$cmd; test ! -e ${PermissionQuote.of(path)} && echo GONE", 30_000)) {
            is RootRun.Done -> {
                val gone = r.stdout.contains("GONE")
                ToolExecution(okObj {
                    put("path", path); put("deleted", gone); put("exitCode", r.exitCode)
                    if (!gone) put("hint", Feedback["root.delete_still_there"])
                })
            }
            RootRun.Denied -> denied()
            RootRun.NoAnswer -> noAnswer()
            RootRun.Unavailable -> unavailable()
        }
    }
}

/** 单引号包一个路径给 sh 用;路径里的单引号按 sh 的写法转义。 */
internal object PermissionQuote {
    fun of(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}

internal object RootGroup {
    /** 按装配层给了哪些端口决定登记哪些工具。 */
    fun tools(admin: Boolean, capture: Boolean, memoryBridge: Boolean = false): List<AgentTool> = buildList {
        add(RootRunCommand)
        if (admin) add(RootGrantSelf)
        if (memoryBridge) add(BreenoMemoryRead)
        if (admin) {
            add(RootJobOutput); add(RootJobStop)
            add(RootCopyOut); add(RootCopyIn); add(RootDelete)
        }
        if (capture) {
            add(RootCaptureStart); add(RootCaptureRead); add(RootCaptureStop)
            add(RootCaptureRuleTool); add(RootCaptureList)
        }
    }
}
