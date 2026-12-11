package com.wangzan101.mika.hook

import android.os.Message
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Method

/**
 * system_server 里的电源键接管。
 *
 * ColorOS 长按电源键不走 Android 标准 ASSIST,而是在 system_server 的
 * `PhoneWindowManagerExtImpl$OplusSpeechHandler.handleMessage(Message)` 里收到一条固定消息,
 * 直接拉小布。设默认数字助理对它无效——这条路径不读那个设置。所以要替代小布,只能拦这里。
 *
 * **发现驱动,不写死类名**:ColorOS 换版本,类名/包名/消息号都可能变。这里按"类名候选 + 方法签名(收 Message)"
 * 去找,找到才 hook;找不到就只记日志、什么都不动(失败开放)。第一次见到目标时把 `what` 值打进日志,
 * 探测脚本 / 模块日志回报真实值后,把它加进 [PowerKeyRoute.WAKE_WHAT_CANDIDATES]。
 *
 * 移植自 Movo/Eta 的思路([Fartown/Movo](https://github.com/Fartown/Movo) docs/TECHNICAL.md「system_server」节),
 * 但改成失败开放 + 不预设具体混淆名。
 */
internal class SystemServerHooks(
    private val module: XposedInterface,
    private val say: (String) -> Unit,
) {
    /** 装上的 hook,便于回收。 */
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    /** 当前目标。system_server 里没有 App 的上下文,目标从一份 system 级配置读。 */
    @Volatile private var target: AssistantTarget = AssistantTarget.BREENO

    /**
     * 在 system_server 里安装。找不到目标类不视为错误——很多 ROM 没有 OplusSpeechHandler,
     * 那时电源键本来就按标准 ASSIST 走,不需要我们插手。
     */
    fun install(loader: ClassLoader) {
        target = readTarget()
        say("system_server: target=${AssistantTarget.wire(target)}")
        val clazz = findSpeechHandler(loader)
        if (clazz == null) {
            say("system_server: no OplusSpeechHandler for this ROM, power key stays as the system has it")
            return
        }
        say("system_server: found ${clazz.name}, hooking handleMessage")
        // 按签名找 handleMessage(Message),不按混淆名
        val handle = clazz.declaredMethods.firstOrNull { m ->
            m.name == "handleMessage" && m.parameterTypes.size == 1 && m.parameterTypes[0] == Message::class.java
        } ?: clazz.declaredMethods.firstOrNull { m ->
            // 兜底:有些版本方法名被混淆,就按"收 Message 返回 void"找
            m.parameterTypes.size == 1 && m.parameterTypes[0] == Message::class.java
        }
        if (handle == null) {
            say("system_server: ${clazz.name} has no handleMessage(Message); signature drifted")
            return
        }
        handle.isAccessible = true
        runCatching {
            module.hook(handle).setId("mika-power-key").intercept { chain ->
                onHandleMessage(chain, handle)
            }.also { handles += it }
        }.onFailure {
            say("system_server: hook failed: ${it.javaClass.simpleName}")
        }
    }

    /** 每条消息进来:判定是不是唤醒小布,按目标决定放行还是分发。 */
    private fun onHandleMessage(chain: XposedInterface.Chain, method: Method): Any? {
        // 每次触发重读目标:Mika 改了设置,下一次按电源键就按新目标走,不用重启 system_server
        target = readTarget()
        val msg = chain.args.firstOrNull() as? Message
        val what = msg?.what ?: -1
        val wakes = PowerKeyRoute.isWakeMessage(what)
        // 第一次见到不认识的 what,报出来,方便补候选值(只在候选集不含它时报,避免刷屏)
        if (!wakes && what >= 0) {
            say("system_server: saw what=0x${what.toString(16)} (not a known wake id)")
        }
        return when (PowerKeyRoute.decide(target, wakes)) {
            PowerKeyRoute.Action.PassThrough -> chain.proceed()
            PowerKeyRoute.Action.DispatchMika -> {
                say("system_server: power key → Mika")
                // 拦下原逻辑(不拉小布),转去拉起 Mika 的助手
                launchMika()
                null
            }
            PowerKeyRoute.Action.DispatchGemini -> {
                say("system_server: power key → Gemini")
                launchGemini()
                null
            }
        }
    }

    /**
     * 拉起 Mika 的助理会话。system_server 里不能直接 startActivity 到 Mika 的 Activity 之外的东西,
     * 所以走标准 ASSIST Intent,由 Mika 的 AssistActivity / VoiceInteractionService 接。
     */
    private fun launchMika() = launchAssist(MIKA_PACKAGE)

    /** 用 system_server 的 Context 发一条 ASSIST Intent,targetPackage 决定落到哪个助手。 */
    private fun launchAssist(pkg: String) {
        runCatching {
            val ctx = systemContext() ?: error("no system context")
            val intent = android.content.Intent(android.content.Intent.ACTION_ASSIST).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                setPackage(pkg)
            }
            ctx.startActivity(intent)
        }.onFailure { say("system_server: launch $pkg failed: ${it.javaClass.simpleName}") }
    }

    /**
     * 拿 system_server 的 Context。`ActivityThread` 是隐藏类,编译期拿不到,只能反射。
     * 拿不到时返回 null,调用方记日志并放弃(不影响系统原逻辑)。
     */
    private fun systemContext(): android.content.Context? = runCatching {
        val cls = Class.forName("android.app.ActivityThread")
        val current = cls.getMethod("currentActivityThread").invoke(null)
        val m = cls.getMethod("getSystemContext")
        m.invoke(current) as? android.content.Context
    }.getOrNull()

    /** 拉起 Gemini:让它自己的系统助手接,这里只把原逻辑换成 Gemini 的入口。 */
    private fun launchGemini() = launchAssist("com.google.android.googlequicksearchbox")

    /** 按候选类名找 Oplus / ColorOS 的语音处理器。找不到返回 null。 */
    private fun findSpeechHandler(loader: ClassLoader): Class<*>? {
        for (name in CANDIDATE_CLASSES) {
            runCatching { Class.forName(name, false, loader) }.getOrNull()?.let { return it }
        }
        // 兜底:扫一遍已知的 Oplus window manager 扩展类,找带 handleMessage(Message) 的那个
        val wm = runCatching { Class.forName("com.android.server.wm.PhoneWindowManagerExtImpl", false, loader) }.getOrNull() ?: return null
        return wm.declaredClasses.firstOrNull { c ->
            c.declaredMethods.any { it.name == "handleMessage" && it.parameterTypes.getOrNull(0) == Message::class.java }
        }
    }

    /**
     * 读电源键目标。system_server 读不到 App 私有目录,所以这份配置 Mika 用 root 写到
     * [CONFIG_PATH](system_server 有权限读的位置)。文件不在/坏了 → 回落到「保持小布」。
     *
     * 每次电源键触发时也会重读(见 [onHandleMessage] 之前),用户改了目标下一按就生效。
     */
    private fun readTarget(): AssistantTarget = runCatching {
        val f = java.io.File(CONFIG_PATH)
        if (!f.isFile) return@runCatching AssistantTarget.BREENO
        val json = f.readText()
        val key = "\"$KEY_TARGET\""
        val i = json.indexOf(key)
        if (i < 0) return@runCatching AssistantTarget.BREENO
        val colon = json.indexOf(':', i + key.length)
        if (colon < 0) return@runCatching AssistantTarget.BREENO
        val s = json.indexOf('"', colon + 1)
        if (s < 0) return@runCatching AssistantTarget.BREENO
        val e = json.indexOf('"', s + 1)
        if (e < 0) return@runCatching AssistantTarget.BREENO
        AssistantTarget.parse(json.substring(s + 1, e))
    }.getOrElse { AssistantTarget.BREENO }

    fun uninstall() {
        handles.forEach { runCatching { it.unhook() } }
        handles.clear()
    }

    companion object {
        const val MIKA_PACKAGE = "com.wangzan101.mika"

        /** 系统级配置:Mika 用 root 写,system_server 读。和 App 抓包用的 per-app 配置分开。 */
        const val CONFIG_PATH = "/data/system/mika-hook/config.json"

        /** 配置里电源键目标那个键。 */
        const val KEY_TARGET = "assistantTarget"

        /**
         * 已知的处理器类名。从最具体到最泛,逐个试。Movo/Eta 用的是第一个;
         * ColorOS 17 / Android 17 若改名,兜底扫描会接住。
         */
        val CANDIDATE_CLASSES = listOf(
            "com.android.server.wm.PhoneWindowManagerExtImpl\$OplusSpeechHandler",
            "com.android.server.wm.PhoneWindowManagerExtImpl\$SpeechHandler",
            "com.android.server.wm.OplusSpeechHandler",
        )
    }
}
