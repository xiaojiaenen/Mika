package com.wangzan101.mika.hook

/**
 * 模块给目标 App 用的那份配置。Mika 在开始抓包时把它写成目标 App 私有目录里的一个 JSON,
 * 模块每次用前重读——所以 Mika 改配置后,目标 App 下次启动就生效。
 *
 * 为什么走文件而不是框架的 RemotePreferences:那个通道是"模块读、框架供",
 * 普通 App(Mika)写不进去。Mika 有 root,直接把文件写进目标 App 的私有目录最简单,
 * 而且模块就跑在那个进程里,天然读得到。
 *
 * JSON 用手写的最小解析而不用 `org.json`:那是 Android API,在 JVM 单测里是空实现,
 * 没法验证。这里只有四个字段,手写更可控。
 */
data class HookConfig(
    /** 要不要让这个 App 信任 Mika 的证书。 */
    val trustMika: Boolean = false,
    /** 要不要记应用层加解密明文。 */
    val logCrypto: Boolean = false,
    /** Mika 的根证书(PEM)。空串表示还没配,那时不接管证书校验。 */
    val caPem: String = "",
    /** 一次会话的编号;变了说明 Mika 重新开始抓包,模块据此重装证书。 */
    val session: String = "",
) {
    /** 证书配好了才谈得上接管校验。 */
    val canTrust: Boolean get() = trustMika && caPem.isNotBlank()

    /** 什么都不做:这时模块不该在目标进程里留下任何痕迹。 */
    val idle: Boolean get() = !canTrust && !logCrypto

    /** 写成 JSON:Mika 侧按同样的字段写,两边只靠这个格式对齐。 */
    fun toJson(): String = buildString {
        append('{')
        append("\"$KEY_TRUST\":").append(trustMika)
        append(",\"$KEY_CRYPTO\":").append(logCrypto)
        append(",\"$KEY_CA\":\"").append(escape(caPem)).append('"')
        append(",\"$KEY_SESSION\":\"").append(escape(session)).append('"')
        append('}')
    }

    companion object {
        const val KEY_TRUST = "trust"
        const val KEY_CRYPTO = "logCrypto"
        const val KEY_CA = "caPem"
        const val KEY_SESSION = "session"

        /** 配置文件名;Mika 写同名文件到目标 App 的 files/ 下。 */
        const val FILE = "mika-hook.json"

        /** 从 JSON 读;字段缺了按默认值(全关),整份坏了也按全关——模块宁可不干活,也不能乱接管。 */
        fun parse(json: String): HookConfig = runCatching {
            val trust = bool(json, KEY_TRUST) ?: false
            val crypto = bool(json, KEY_CRYPTO) ?: false
            val ca = string(json, KEY_CA).orEmpty()
            val session = string(json, KEY_SESSION).orEmpty()
            HookConfig(trust, crypto, ca, session)
        }.getOrElse { HookConfig() }

        /** 找 `"key":true` 或 `"key":false`。 */
        private fun bool(json: String, key: String): Boolean? {
            val i = json.indexOf("\"$key\"")
            if (i < 0) return null
            val rest = json.substring(i + key.length + 2)
            val v = rest.substringAfter(':', "").trimStart()
            return when {
                v.startsWith("true") -> true
                v.startsWith("false") -> false
                else -> null
            }
        }

        /** 找 `"key":"..."` 并还原转义。 */
        private fun string(json: String, key: String): String? {
            val i = json.indexOf("\"$key\"")
            if (i < 0) return null
            val rest = json.substring(i + key.length + 2)
            // 跳过冒号和空白,找到值开头那个引号
            val colon = rest.indexOf(':')
            if (colon < 0) return null
            val start = rest.indexOf('"', colon + 1)
            if (start < 0) return null
            val sb = StringBuilder()
            var j = start + 1
            while (j < rest.length) {
                val c = rest[j]
                if (c == '"') return sb.toString()
                if (c == '\\' && j + 1 < rest.length) {
                    when (val e = rest[j + 1]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        else -> sb.append(e)
                    }
                    j += 2
                    continue
                }
                sb.append(c)
                j++
            }
            return null
        }

        /** JSON 字符串转义:证书 PEM 里有换行,必须转。 */
        private fun escape(s: String): String = buildString {
            for (c in s) when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }
}
