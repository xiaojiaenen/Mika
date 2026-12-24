package com.wangzan101.mika.hook

import android.content.Intent
import android.os.Message
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

/**
 * system_server 里的电源键接管。
 *
 * ColorOS 长按电源键不走 Android 标准 ASSIST,而是在 system_server 的
 * `PhoneWindowManagerExtImpl$OplusSpeechHandler.handleMessage(Message)` 里收到一条固定消息,
 * 直接拉小布。设默认数字助理对它无效——这条路径不读那个设置。所以要替代小布,只能拦这里。
 *
 * **发现驱动,不写死类名**:ColorOS 换版本,类名/包名/消息号都可能变。这里按"类名候选 + 方法签名(收 Message)"
 * 去找,找到唯一候选才 hook;找不到或有多个候选就只记状态、什么都不动(失败开放)。
 * 分发失败立刻回退小布原逻辑,绝不把用户锁在"按了没反应"的状态。
 *
 * 思路参考 Eta 的公开技术实现(Mangi-11/Eta, docs/TECHNICAL.md「system_server」节),
 * 改成不预设具体混淆名 + 多候选放弃 + 失败回退。
 */
internal class SystemServerHooks(
    private val module: XposedInterface,
    private val say: (String) -> Unit,
) {
    /** 装上的 hook,便于回收。 */
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    /** 当前目标。system_server 里没有 App 的上下文,目标从一份 system 级配置读。 */
    @Volatile private var target: AssistantTarget = AssistantTarget.BREENO

    /** 采样记录未命中的 what,帮助 ROM 升级后确定真实消息号;去重且有上限,不刷屏。 */
    private val seenWhats = mutableSetOf<Int>()
    private var observedSamples = 0

    private enum class Discovery { READY, MISSING, AMBIGUOUS }
    private class HandlerTarget(val clazz: Class<*>, val method: Method)
    private data class DiscoveryResult(val state: Discovery, val target: HandlerTarget? = null, val detail: String = "")

    /**
     * 在 system_server 里安装。找不到目标类不视为错误——很多 ROM 没有 OplusSpeechHandler,
     * 那时电源键本来就按标准 ASSIST 走,不需要我们插手。
     */
    fun install(loader: ClassLoader) {
        target = readTarget()
        probe("install called, target=${AssistantTarget.wire(target)}")
        val found = findSpeechHandler(loader)
        val hit = found.target
        if (hit == null) {
            probe("${found.state}: ${found.detail} (power key stays as the system has it)")
            return
        }
        probe("READY class=${hit.clazz.name} method=${hit.method.name}(Message)")
        hit.method.isAccessible = true
        runCatching {
            module.hook(hit.method).setId("mika-power-key").intercept { chain ->
                onHandleMessage(chain, hit.method)
            }.also { handles += it }
            probe("INSTALLED OK class=${hit.clazz.name} method=${hit.method.name}")
        }.onFailure {
            probe("FAILED hook install: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /**
     * 写状态文件 + 日志。system_server 里 logcat 会被过滤,状态文件是唯一可靠的观测手段,
     * 也是排查 ColorOS ROM 升级后 hook 漂移的依据。写在 /data/system/mika-hook/,root 可读。
     * 状态文件有上限,长期运行不会无限增长。
     */
    private fun probe(msg: String) {
        say("system_server: $msg")
        runCatching {
            val f = java.io.File("/data/system/mika-hook/status")
            if (f.length() > 256 * 1024) {
                val tail = f.readLines().takeLast(200)
                f.writeText(tail.joinToString("\n") + "\n")
            }
            f.appendText("${System.currentTimeMillis()} $msg\n")
        }
    }

    /** 每条消息进来:判定是不是唤醒小布,按目标决定放行还是分发;分发失败立即回退小布。 */
    private fun onHandleMessage(chain: XposedInterface.Chain, method: Method): Any? {
        // 每次触发重读目标:Mika 改了设置,下一次按电源键就按新目标走,不用重启 system_server
        target = readTarget()
        val msg = chain.args.firstOrNull() as? Message
        val what = msg?.what ?: -1
        val wakes = PowerKeyRoute.isWakeMessage(what)
        // 接管已开启时,对未列入候选的 what 采样记录,ROM 升级漂移后能直接拿去补候选
        if (!wakes && target != AssistantTarget.BREENO && observedSamples < 20 && seenWhats.add(what)) {
            observedSamples++
            probe("observe what=0x${what.toString(16)} (not in candidates, ${method.name})")
        }
        if (wakes) {
            probe("power key wake what=0x${what.toString(16)} → dispatch ${AssistantTarget.wire(target)}")
        }
        return when (PowerKeyRoute.decide(target, wakes)) {
            PowerKeyRoute.Action.PassThrough -> chain.proceed()
            PowerKeyRoute.Action.DispatchMika ->
                dispatchOrFallback(chain, "Mika") { launchAssist(MIKA_PACKAGE) }
            PowerKeyRoute.Action.DispatchGemini ->
                dispatchOrFallback(chain, "Gemini") { launchAssist(GEMINI_PACKAGE) }
        }
    }

    /** 分发失败就执行原方法,用户至少还能唤出小布,不会按了没反应。 */
    private fun dispatchOrFallback(chain: XposedInterface.Chain, name: String, launch: () -> Boolean): Any? {
        if (launch()) {
            say("system_server: power key → $name")
            return null
        }
        probe("dispatch $name failed, falling back to original handler")
        return chain.proceed()
    }

    /**
     * 用 system_server 的 Context 发一条 ASSIST Intent,targetPackage 决定落到哪个助手。
     * 走标准 ASSIST Intent,由目标的 AssistActivity / VoiceInteractionService 接。
     */
    private fun launchAssist(pkg: String): Boolean = runCatching {
        val ctx = systemContext() ?: error("no system context")
        val intent = Intent(Intent.ACTION_ASSIST).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(pkg)
        }
        ctx.startActivity(intent)
        true
    }.onFailure {
        probe("launch $pkg failed: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(false)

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

    /**
     * 按候选类名 + 方法签名定位处理器。
     * 精确候选按列表优先级取第一个命中;兜底扫描出现多个匹配一律放弃(宁可不接管,也不猜错类)。
     */
    private fun findSpeechHandler(loader: ClassLoader): DiscoveryResult {
        val clazz = CANDIDATE_CLASSES.mapNotNull { name ->
            runCatching { Class.forName(name, false, loader) }.getOrNull()
        }.firstOrNull()
        val targetClass = clazz ?: run {
            val hits = OUTER_CLASSES.mapNotNull { outer ->
                runCatching { Class.forName(outer, false, loader) }.getOrNull()
            }.flatMap { wm ->
                wm.declaredClasses.filter { c ->
                    c.declaredMethods.any { it.name == "handleMessage" && it.parameterTypes.getOrNull(0) == Message::class.java }
                }
            }
            when (hits.size) {
                0 -> return DiscoveryResult(Discovery.MISSING, detail = "no OplusSpeechHandler for this ROM")
                1 -> hits.single()
                else -> return DiscoveryResult(Discovery.AMBIGUOUS, detail = "multiple handler classes: ${hits.joinToString { it.name }}")
            }
        }
        // 优先精确方法名 handleMessage(Message);混淆过就按"收 Message 返回 void"找,多候选放弃
        val named = targetClass.declaredMethods.filter {
            it.name == "handleMessage" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Message::class.java
        }
        val candidates = named.ifEmpty {
            targetClass.declaredMethods.filter {
                it.parameterTypes.size == 1 && it.parameterTypes[0] == Message::class.java && it.returnType == Void.TYPE
            }
        }
        return when (candidates.size) {
            0 -> DiscoveryResult(Discovery.MISSING, detail = "${targetClass.name} has no handleMessage(Message); signature drifted")
            1 -> DiscoveryResult(Discovery.READY, HandlerTarget(targetClass, candidates.single()))
            else -> DiscoveryResult(Discovery.AMBIGUOUS, detail = "${targetClass.name} has ${candidates.size} Message methods")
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
        const val GEMINI_PACKAGE = "com.google.android.googlequicksearchbox"

        /** 系统级配置:Mika 用 root 写,system_server 读。和 App 抓包用的 per-app 配置分开。 */
        const val CONFIG_PATH = "/data/system/mika-hook/config.json"

        /** 配置里电源键目标那个键。 */
        const val KEY_TARGET = "assistantTarget"

        /**
         * 已知的处理器类名。从最具体到最泛,逐个试;
         * ColorOS 17 / Android 17 若改名,兜底扫描会接住。
         */
        /** 外层类:内部类找不到时按它扫。 */
        val OUTER_CLASSES = listOf(
            "com.android.server.policy.PhoneWindowManagerExtImpl",
            "com.android.server.wm.PhoneWindowManagerExtImpl",
        )

        val CANDIDATE_CLASSES = listOf(
            // realme RMX6699 / ColorOS 17 (oplus-services.jar) 实测就在这个包下。
            // 注意是 policy 不是 wm——Eta 文档写的 wm 是别的 ROM 版本。
            "com.android.server.policy.PhoneWindowManagerExtImpl\$OplusSpeechHandler",
            "com.android.server.wm.PhoneWindowManagerExtImpl\$OplusSpeechHandler",
            "com.android.server.policy.PhoneWindowManagerExtImpl\$SpeechHandler",
            "com.android.server.wm.PhoneWindowManagerExtImpl\$SpeechHandler",
        )
    }
}
