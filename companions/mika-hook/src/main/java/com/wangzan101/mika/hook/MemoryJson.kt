package com.wangzan101.mika.hook

/**
 * 最小 JSON 读写:只够协议用。
 *
 * 不用 org.json 是因为那是 Android API,JVM 单测里是空实现——协议编解码错一个字节,
 * content call 就解析失败,而真机上极难定位。这里手写,单测能覆盖。
 */
internal object MemoryJson {
    fun quote(value: String): String = buildString {
        append('"')
        for (c in value) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
        append('"')
    }

    /** 取顶层数字字段。 */
    fun number(json: String, key: String): Int? {
        val i = json.indexOf("\"$key\"")
        if (i < 0) return null
        val rest = json.substring(i + key.length + 2)
        val colon = rest.indexOf(':')
        if (colon < 0) return null
        val digits = rest.substring(colon + 1).trimStart().takeWhile { it.isDigit() || it == '-' }
        return digits.toIntOrNull()
    }

    /** 取字符串字段。 */
    fun string(json: String, key: String): String? {
        val i = json.indexOf("\"$key\"")
        if (i < 0) return null
        val rest = json.substring(i + key.length + 2)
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

    /** 取对象字段的内容(去掉外层大括号),供嵌套解析。 */
    fun objectBody(json: String, key: String): String? {
        val i = json.indexOf("\"$key\"")
        if (i < 0) return null
        val rest = json.substring(i + key.length + 2)
        val colon = rest.indexOf(':')
        if (colon < 0) return null
        val open = rest.indexOf('{', colon + 1)
        if (open < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (j in open until rest.length) {
            val c = rest[j]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return rest.substring(open + 1, j)
                }
            }
        }
        return null
    }
}
