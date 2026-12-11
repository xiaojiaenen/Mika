package com.wangzan101.mika.hook

import java.util.Base64

/**
 * Mika App 与模块之间的小布记忆查询协议。
 *
 * 调用链:Mika(root) 跑 `content call --uri <provider> --method <METHOD> --arg <base64>`
 *   → 系统转成 DataShareProvider.call(method, arg, bundle)
 *   → 我们的 hook 认出 [METHOD],在持有数据库连接的进程里只读查询
 *   → 把结果 base64 塞进 Bundle 的 [RESULT_KEY] 返回。
 *
 * 为什么走 content call 而不是 root 直接读库:库是加密的,root 拷出来也打不开;
 * 只有小布记忆进程自己持有已经初始化好的 Room 连接,借它查才读得到。
 *
 * 协议格式与 Eta 对齐(本仓库独立实现)。请求/响应都有大小上限,避免 bulk 数据把 binder 撑爆。
 */
internal object MemoryBridge {
    const val PROVIDER_CLASS = "com.oplus.aimemory.provider.DataShareProvider"
    const val PROVIDER_URI = "content://com.oplus.aimemory.provider.DataShareProvider"
    const val DATABASE_NAME = "ai_memory"

    /** 约定 method:只有这个 method 我们才接管,其它一律放行给小布原逻辑。 */
    const val METHOD = "io.github.mika.coloros_memory.query.v1"

    /** Bundle 里结果的 key。 */
    const val RESULT_KEY = "mika_memory_bridge"

    const val OP_SEARCH = "search"
    const val OP_ORDERS = "orders"
    const val OP_PLACES = "places"
    private val OPS = setOf(OP_SEARCH, OP_ORDERS, OP_PLACES)

    private const val VERSION = 1
    const val MAX_REQUEST_BYTES = 8 * 1024
    const val MAX_RESPONSE_BYTES = 320 * 1024

    data class Request(val operation: String, val query: String, val limit: Int)

    /** 编码请求:Mika 侧用(这里也放一份,便于单测与模块共用同一套格式)。 */
    fun encodeRequest(operation: String, query: String, limit: Int): String? {
        if (operation !in OPS) return null
        val json = "{\"version\":$VERSION,\"operation\":${MemoryJson.quote(operation)}," +
            "\"args\":{\"query\":${MemoryJson.quote(query)},\"limit\":$limit}}"
        val raw = json.toByteArray(Charsets.UTF_8)
        if (raw.size > MAX_REQUEST_BYTES) return null
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    /** 解码请求:模块侧用。 */
    fun decodeRequest(encoded: String?): Request? {
        if (encoded.isNullOrBlank()) return null
        val raw = runCatching { Base64.getUrlDecoder().decode(encoded) }.getOrNull() ?: return null
        if (raw.isEmpty() || raw.size > MAX_REQUEST_BYTES) return null
        val json = String(raw, Charsets.UTF_8)
        if (MemoryJson.number(json, "version") != VERSION) return null
        val op = MemoryJson.string(json, "operation") ?: return null
        if (op !in OPS) return null
        val args = MemoryJson.objectBody(json, "args") ?: return null
        val query = MemoryJson.string(args, "query").orEmpty()
        val limit = (MemoryJson.number(args, "limit") ?: 10).coerceIn(1, 30)
        return Request(op, query, limit)
    }

    /** 编码响应:模块侧用,带版本前缀。 */
    fun encodeResponse(content: String): String? {
        val raw = content.toByteArray(Charsets.UTF_8)
        if (raw.size > MAX_RESPONSE_BYTES) return null
        return "$VERSION:" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    /** 解码 content call 的 stdout:Mika 侧用。 */
    fun decodeResponse(stdout: String): String? {
        val marker = "$RESULT_KEY="
        val start = stdout.indexOf(marker)
        if (start < 0) return null
        val valueStart = start + marker.length
        // content call 输出形如 `  Result: Bundle[{mika_memory_bridge=1:eyJ...}]}`
        val valueEnd = stdout.indexOf('}', valueStart).takeIf { it > valueStart } ?: stdout.length
        val envelope = stdout.substring(valueStart, valueEnd).trim().trim(',', ']', ' ')
        val sep = envelope.indexOf(':')
        if (sep <= 0 || envelope.substring(0, sep).toIntOrNull() != VERSION) return null
        val raw = runCatching { Base64.getUrlDecoder().decode(envelope.substring(sep + 1)) }.getOrNull()
            ?: return null
        if (raw.isEmpty() || raw.size > MAX_RESPONSE_BYTES) return null
        return String(raw, Charsets.UTF_8)
    }
}
