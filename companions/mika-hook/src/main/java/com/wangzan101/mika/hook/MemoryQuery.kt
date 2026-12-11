package com.wangzan101.mika.hook

/**
 * 小布记忆的只读查询。字段白名单——绝不暴露任意 SQL 入口,只支持三种固定操作。
 *
 * SQL 用参数绑定(selectionArgs),关键词里的 %/_ 转义,避免注入。
 * 返回 JSON 字符串,通过 content call 的 Bundle 回给 Mika。
 */
internal object MemoryQuery {
    private const val MEMORIES = "memories"
    private const val DEFAULT_LIMIT = 10
    private const val MAX_LIMIT = 30
    private const val MAX_FIELD = 4000
    private const val MAX_RESULT = 240 * 1024

    /** 查询能力接口,隔离 Android Cursor。真机上由 [MemoryHostDatabase.DbHandle] 实现。 */
    interface Reader {
        fun columns(table: String): Set<String>
        fun query(sql: String, args: Array<String>?): Rows
    }

    /** 一行行的结果,隔离 Cursor。 */
    interface Rows : AutoCloseable {
        fun next(): Boolean
        fun names(): List<String>
        fun string(i: Int): String?
        fun longValue(i: Int): Long
        fun double(i: Int): Double
        fun isNull(i: Int): Boolean
        fun kind(i: Int): Int // 1=int 2=float 3=string
    }

    fun execute(reader: Reader, op: String, req: MemoryBridge.Request): String = when (op) {
        MemoryBridge.OP_SEARCH -> search(reader, req, ordersOnly = false)
        MemoryBridge.OP_ORDERS -> search(reader, req, ordersOnly = true)
        MemoryBridge.OP_PLACES -> places(reader, req)
        else -> err("COLOROS_MEMORY_OPERATION_UNSUPPORTED")
    }

    private fun search(reader: Reader, req: MemoryBridge.Request, ordersOnly: Boolean): String {
        val cols = reader.columns(MEMORIES)
        if (cols.isEmpty() || "memory_id" !in cols) return err("COLOROS_MEMORY_SCHEMA_UNSUPPORTED")

        val projection = CORE_COLUMNS.filter(cols::contains)
        val sel = mutableListOf<String>()
        val args = mutableListOf<String>()
        if ("deleted" in cols) sel += "${q("deleted")}=0"
        if ("recycle_time" in cols) sel += "${q("recycle_time")}=0"

        if (ordersOnly) {
            val predicates = mutableListOf<String>()
            if ("package_name" in cols) {
                predicates += "${q("package_name")} IN (${ORDER_PACKAGES.joinToString { "?" }})"
                args += ORDER_PACKAGES
            }
            val oc = ORDER_COLS.filter(cols::contains)
            for (kw in ORDER_KEYWORDS) {
                val pat = like(kw)
                if (oc.isNotEmpty()) {
                    predicates += "(" + oc.joinToString(" OR ") { "${q(it)} LIKE ? ESCAPE '\\' COLLATE NOCASE" } + ")"
                    repeat(oc.size) { args += pat }
                }
            }
            for (table in listOf("bills", "pickup_codes", "shipments")) {
                if ("associate_memory_id" in reader.columns(table)) {
                    predicates += "EXISTS (SELECT 1 FROM ${q(table)} WHERE ${q("associate_memory_id")}=" +
                        "${q(MEMORIES)}.${q("memory_id")})"
                }
            }
            if (predicates.isEmpty()) return err("COLOROS_ORDER_SCHEMA_UNSUPPORTED")
            sel += "(" + predicates.joinToString(" OR ") + ")"
        }

        if (req.query.isNotBlank()) {
            val pat = like(req.query)
            val preds = mutableListOf<String>()
            val sc = SEARCH_COLS.filter(cols::contains)
            if (sc.isNotEmpty()) {
                preds += sc.map { "${q(it)} LIKE ? ESCAPE '\\' COLLATE NOCASE" }
                repeat(sc.size) { args += pat }
            }
            if (preds.isNotEmpty()) sel += "(" + preds.joinToString(" OR ") + ")"
        }

        val orderBy = if ("created_time" in cols) "${q("created_time")} DESC" else null
        val sql = buildSelect(MEMORIES, projection, sel, orderBy, req.limit.toString())
        return collect(reader.query(sql, args.takeIf { it.isNotEmpty() }?.toTypedArray()))
    }

    private fun places(reader: Reader, req: MemoryBridge.Request): String {
        val cols = reader.columns("memory_address")
        if ("memory_id" !in cols) return err("COLOROS_PLACE_SCHEMA_UNSUPPORTED")
        val projection = PLACE_COLS.filter(cols::contains)
        val sc = PLACE_SEARCH_COLS.filter(cols::contains)
        var sel: String? = null
        var args: Array<String>? = null
        if (req.query.isNotBlank() && sc.isNotEmpty()) {
            sel = "(" + sc.joinToString(" OR ") { "${q(it)} LIKE ? ESCAPE '\\' COLLATE NOCASE" } + ")"
            args = Array(sc.size) { like(req.query) }
        }
        val orderBy = if ("create_time" in cols) "${q("create_time")} DESC" else null
        return collect(reader.query(buildSelect("memory_address", projection, sel, orderBy, req.limit.toString()), args))
    }

    /** 把 Cursor 收集成 JSON 数组字符串。 */
    private fun collect(rows: Rows?): String {
        if (rows == null) return err("COLOROS_MEMORY_QUERY_FAILED")
        val items = StringBuilder("[")
        var count = 0
        var bytes = 0
        var truncated = false
        rows.use {
            while (it.next()) {
                val row = rowJson(it)
                val b = row.toByteArray(Charsets.UTF_8).size
                if (bytes + b > MAX_RESULT) { truncated = true; break }
                if (count > 0) items.append(',')
                items.append(row)
                bytes += b
                count++
            }
        }
        items.append(']')
        return "{\"ok\":true,\"items\":$items,\"count\":$count,\"truncated\":$truncated}"
    }

    private fun rowJson(row: Rows): String {
        val sb = StringBuilder("{")
        var first = true
        for (i in 0 until row.names().size) {
            if (row.kind(i) == 3 && row.isNull(i)) continue
            if (!first) sb.append(',')
            first = false
            sb.append(q(row.names()[i])).append(':')
            when (row.kind(i)) {
                1 -> sb.append(row.longValue(i))
                2 -> sb.append(row.double(i))
                3 -> {
                    var s = row.string(i).orEmpty()
                    if (s.length > MAX_FIELD) s = s.take(MAX_FIELD) + "…"
                    sb.append(MemoryJson.quote(s))
                }
                else -> sb.append("null")
            }
        }
        sb.append('}')
        return sb.toString()
    }

    private fun buildSelect(table: String, projection: List<String>, where: List<String>?, orderBy: String?, limit: String): String =
        buildString {
            append("SELECT ")
            append(projection.joinToString(",") { q(it) }).append(" FROM ").append(q(table))
            if (!where.isNullOrEmpty()) append(" WHERE ").append(where.joinToString(" AND "))
            if (orderBy != null) append(" ORDER BY ").append(orderBy)
            append(" LIMIT ").append(limit)
        }

    private fun buildSelect(table: String, projection: List<String>, where: String?, orderBy: String?, limit: String): String =
        buildString {
            append("SELECT ")
            append(projection.joinToString(",") { q(it) }).append(" FROM ").append(q(table))
            if (where != null) append(" WHERE ").append(where)
            if (orderBy != null) append(" ORDER BY ").append(orderBy)
            append(" LIMIT ").append(limit)
        }

    private fun like(keyword: String): String = "%" + keyword
        .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    private fun q(id: String): String = "\"" + id.replace("\"", "\"\"") + "\""

    private fun err(code: String): String = "{\"ok\":false,\"code\":\"$code\"}"

    private val CORE_COLUMNS = listOf(
        "memory_id", "data_source", "data_text", "package_name", "app_name", "activity_name",
        "data_category", "data_entity", "ocr_entity", "trigger_type", "memory_type",
        "scene_name", "scene_type", "data_abstract", "extra_data", "created_time", "update_time",
        "notes", "classify", "data_text_cleanup",
    )
    private val SEARCH_COLS = listOf(
        "data_text", "data_text_cleanup", "data_abstract", "notes", "app_name", "package_name",
        "data_category", "data_entity", "ocr_entity", "scene_name", "classify",
    )
    private val ORDER_COLS = listOf(
        "data_text", "data_text_cleanup", "data_abstract", "notes", "app_name", "scene_name", "classify",
    )
    private val ORDER_KEYWORDS = listOf(
        "订单", "外卖", "取餐", "配送", "骑手", "快递", "车票", "机票", "酒店", "电影票",
    )
    private val ORDER_PACKAGES = listOf(
        "com.sankuai.meituan", "me.ele", "com.ss.android.ugc.lifeservices",
        "com.jingdong.app.mall", "com.taobao.taobao", "com.xunmeng.pinduoduo",
        "com.taobao.trip", "com.sdu.didi.psnger",
    )
    private val PLACE_COLS = listOf(
        "memory_id", "category", "sub_type", "name", "address", "full_address", "country",
        "province", "city", "district", "location", "longitude", "latitude", "reason", "insight",
    )
    private val PLACE_SEARCH_COLS = listOf(
        "category", "sub_type", "name", "address", "full_address", "country", "province", "city",
        "district", "location", "reason", "insight",
    )
}
