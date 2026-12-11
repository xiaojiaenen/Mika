package com.wangzan101.mika.hook

/**
 * 电源键接管的目标。ColorOS 上长按电源键是一条 system_server 内的固定消息,直接拉小布;
 * 我们要决定这条消息最终落到谁手里。
 *
 * 三档和 Movo/Eta 一致,默认 [BREENO]——新装不动系统的既有行为,用户主动切才算接管。
 */
enum class AssistantTarget {
    /** 保持厂商原样:长按还是小布。 */
    BREENO,

    /** 拦截,交给 Mika 的助理浮窗。 */
    MIKA,

    /** 拦截,交给 Gemini(装了 Google 助手时才有意义)。 */
    GEMINI;

    companion object {
        /** 从配置字符串读;认不出就回落到 [BREENO](宁可不管,也不能瞎接管)。 */
        fun parse(raw: String?): AssistantTarget = when (raw?.trim()?.lowercase()) {
            "mika" -> MIKA
            "gemini" -> GEMINI
            else -> BREENO
        }

        fun wire(t: AssistantTarget): String = t.name.lowercase()
    }
}

/**
 * 电源键那条消息该怎么处理。抽成纯函数是为了能单测——
 * 这是整个接管里最容易出错的一步:判错了要么把小布弄坏,要么把用户锁在没助手的状态。
 */
object PowerKeyRoute {
    /** 我们的 hook 拿到一条消息后该做什么。 */
    enum class Action {
        /** 调原方法,保持厂商行为(目标是小布,或消息不是唤醒小布的那条)。 */
        PassThrough,

        /** 拦下,分发到 Mika。 */
        DispatchMika,

        /** 拦下,分发到 Gemini。 */
        DispatchGemini,
    }

    /**
     * 决定怎么处理。
     *
     * @param target 用户在设置里选的目标
     * @param isWakeMessage 这条消息是不是"唤醒小布"的那条(按 what 判定)
     */
    fun decide(target: AssistantTarget, isWakeMessage: Boolean): Action {
        // 不是唤醒小布的消息,一律放行:别的系统逻辑不能被我们干扰
        if (!isWakeMessage) return Action.PassThrough
        return when (target) {
            AssistantTarget.BREENO -> Action.PassThrough
            AssistantTarget.MIKA -> Action.DispatchMika
            AssistantTarget.GEMINI -> Action.DispatchGemini
        }
    }

    /**
     * 已知的"唤醒小布"消息号候选。ColorOS 换版本可能变,所以按列表试,不是写死一个。
     * 设备上真正命中哪个,由模块日志回报(见 [SystemServerHooks] 的日志)。
     */
    val WAKE_WHAT_CANDIDATES: Set<Int> = setOf(
        0x3F3, // Movo / Eta 文档里针对 ColorOS 验证过的值
    )

    /** 这条消息是不是唤醒小布。 */
    fun isWakeMessage(what: Int, candidates: Set<Int> = WAKE_WHAT_CANDIDATES): Boolean = what in candidates
}
