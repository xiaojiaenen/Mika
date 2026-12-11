package com.wangzan101.mika.voice.kws

/**
 * 唤醒词到 sherba KWS 关键词表的一行。
 *
 * WenetSpeech KWS 模型用 ppinyin(声母+韵母)建模,关键词表每行的格式是:
 *   token token ... [:boost] [#threshold] @显示名
 * 空格分开的是拼音单元,必须与 tokens.txt 里的条目一一对应。
 * 例如"你好军哥" = `n ǐ h ǎo j ūn g ē @你好军哥`。
 */
data class WakeWord(val label: String, val tokens: List<String>, val boost: Float? = null, val threshold: Float? = null) {

    /** 生成关键词表里的一行。显示名不能含空格(空格用下划线替代)。 */
    fun toKeywordLine(): String = buildString {
        append(tokens.joinToString(" "))
        if (boost != null) append(" :$boost")
        if (threshold != null) append(" #$threshold")
        append(" @").append(label.replace(' ', '_'))
    }

    companion object {
        /** 默认唤醒词"你好米卡",token 已对照模型的 tokens.txt 验证齐全。 */
        val DEFAULT = WakeWord("你好米卡", listOf("n", "ǐ", "h", "ǎo", "m", "ǐ", "k", "ǎ"))

        /** 备选唤醒词,同样对照过 token。 */
        val ALTERNATIVES = listOf(
            WakeWord("米卡米卡", listOf("m", "ǐ", "k", "ǎ", "m", "ǐ", "k", "ǎ")),
            WakeWord("你好米卡", DEFAULT.tokens),
            WakeWord("小爱同学", listOf("x", "iǎo", "ài", "t", "óng", "x", "ué")),
        )

        /** 从 keyword 结果里去掉 @显示名等标记,只留可读的唤醒词。 */
        fun readable(keyword: String): String =
            keyword.substringAfterLast('@', keyword).trim().ifEmpty { keyword.trim() }
    }
}
