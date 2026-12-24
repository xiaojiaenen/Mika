package com.wangzan101.mika.assistant

import android.content.Context
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.phone.setup.RootShell
import com.wangzan101.mika.cap.root.RootCommands
import com.wangzan101.mika.core.cap.root.RootRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 电源键长按交给了谁。取值必须和 `companions/mika-hook` 的 [AssistantTarget.wire] 逐字一致:
 * 模块在 system_server 里每次按键都重读这份配置,文件不存在或不认识时保持厂商原样(小布)。
 */
enum class PowerKeyTarget(val wire: String) {
    /** 保持系统原样:长按还是小布。 */
    BREENO("breeno"),

    /** 拦下,交给 Mika 的助手面板。 */
    MIKA("mika"),

    /** 拦下,交给 Gemini。 */
    GEMINI("gemini"),
}

/**
 * 电源键目标配置的读写。system_server 读不到 App 私有目录,所以这份配置放在
 * `/data/system/mika-hook/config.json`,由 Mika 经 root 写、system_server 以系统身份读。
 * 没开 root 命令或 su 拒绝时全部返回 null,不冒充「已接管」。
 */
object WakeRouting {
    const val CONFIG_PATH = "/data/system/mika-hook/config.json"
    const val STATUS_PATH = "/data/system/mika-hook/status"
    private const val KEY_TARGET = "assistantTarget"
    private const val TIMEOUT_MS = 5_000L

    /** 当前配置;读不到返回 null。 */
    suspend fun read(context: Context): PowerKeyTarget? =
        exec(context, "cat $CONFIG_PATH 2>/dev/null")?.let(::parse)

    /** 模块在 system_server 里留下的安装状态末尾若干行,用来判断 hook 是否真的装上了。 */
    suspend fun hookStatus(context: Context): String? =
        exec(context, "tail -n 30 $STATUS_PATH 2>/dev/null")

    /** 写入目标。配置路径和值都在编译期定死,不拼任何用户输入。 */
    suspend fun write(context: Context, target: PowerKeyTarget): Boolean {
        val json = "{\"$KEY_TARGET\":\"${target.wire}\"}"
        val cmd = "mkdir -p /data/system/mika-hook && chmod 755 /data/system/mika-hook && " +
            "printf '%s' '$json' > $CONFIG_PATH && chmod 644 $CONFIG_PATH"
        return exec(context, cmd) != null
    }

    /** 和 hook 侧一样,只认已知的三个值,认不出就当没配置。 */
    fun parse(raw: String): PowerKeyTarget? {
        val key = "\"$KEY_TARGET\""
        val i = raw.indexOf(key)
        if (i < 0) return null
        val colon = raw.indexOf(':', i + key.length)
        if (colon < 0) return null
        val s = raw.indexOf('"', colon + 1)
        if (s < 0) return null
        val e = raw.indexOf('"', s + 1)
        if (e < 0) return null
        return PowerKeyTarget.entries.firstOrNull { it.wire == raw.substring(s + 1, e).lowercase() }
    }

    /** 用已经授权的 root 命令通道跑一条短命令;没开 root 命令时直接返回 null。 */
    private suspend fun exec(context: Context, command: String): String? = withContext(Dispatchers.IO) {
        val root = PhoneServices.of(context).shellManager.root
        if (!root.commandsAllowed()) return@withContext null
        val port = RootCommands(RootShell::su, root::commandsAllowed) {}
        when (val run = port.run(command, TIMEOUT_MS)) {
            is RootRun.Done -> if (run.exitCode == 0 && !run.timedOut) run.stdout else null
            else -> null
        }
    }
}
