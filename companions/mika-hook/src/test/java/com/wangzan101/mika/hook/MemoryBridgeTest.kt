package com.wangzan101.mika.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小布记忆桥的协议与查询逻辑单测——真机上错一个字节极难定位。 */
class MemoryBridgeTest {

    @Test fun requestRoundTrips() {
        val enc = MemoryBridge.encodeRequest(MemoryBridge.OP_SEARCH, "外卖 订单", 12)
        assertNotNull(enc)
        val req = MemoryBridge.decodeRequest(enc)
        assertNotNull(req)
        assertEquals(MemoryBridge.OP_SEARCH, req!!.operation)
        assertEquals("外卖 订单", req.query)
        assertEquals(12, req.limit)
    }

    @Test fun requestWithSpecialCharsRoundTrips() {
        // 引号、换行、反斜杠都要能原样往返
        val q = "a\"b\\c\nd"
        val enc = MemoryBridge.encodeRequest(MemoryBridge.OP_PLACES, q, 5)!!
        assertEquals(q, MemoryBridge.decodeRequest(enc)!!.query)
    }

    @Test fun unknownOperationRejected() {
        assertNull(MemoryBridge.encodeRequest("drop_tables", "x", 5))
    }

    @Test fun limitIsClamped() {
        val enc = MemoryBridge.encodeRequest(MemoryBridge.OP_SEARCH, "x", 9999)!!
        assertEquals(30, MemoryBridge.decodeRequest(enc)!!.limit)
        val enc2 = MemoryBridge.encodeRequest(MemoryBridge.OP_SEARCH, "x", 0)!!
        assertEquals(1, MemoryBridge.decodeRequest(enc2)!!.limit)
    }

    @Test fun badRequestReturnsNull() {
        assertNull(MemoryBridge.decodeRequest(null))
        assertNull(MemoryBridge.decodeRequest(""))
        assertNull(MemoryBridge.decodeRequest("!!!not-base64!!!"))
    }

    @Test fun versionMismatchRejected() {
        // version=2 的旧/新协议都不能认
        val raw = "{\"version\":2,\"operation\":\"search\",\"args\":{\"query\":\"x\",\"limit\":5}}"
        val enc = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())
        assertNull(MemoryBridge.decodeRequest(enc))
    }

    @Test fun responseRoundTrips() {
        val json = "{\"ok\":true,\"items\":[{\"memory_id\":\"m1\"}],\"count\":1,\"truncated\":false}"
        val enc = MemoryBridge.encodeResponse(json)!!
        assertTrue(enc.startsWith("1:"))
        val stdout = "  Result: Bundle[{${MemoryBridge.RESULT_KEY}=$enc}]}"
        assertEquals(json, MemoryBridge.decodeResponse(stdout))
    }

    @Test fun responseFromContentCallWithoutBundleWrapper() {
        val json = "{\"ok\":true}"
        val enc = MemoryBridge.encodeResponse(json)!!
        assertEquals(json, MemoryBridge.decodeResponse("${MemoryBridge.RESULT_KEY}=$enc"))
    }

    @Test fun malformedResponseReturnsNull() {
        assertNull(MemoryBridge.decodeResponse("no result here"))
        assertNull(MemoryBridge.decodeResponse("${MemoryBridge.RESULT_KEY}=garbage"))
    }

    // ---------- 查询 SQL ----------

    @Test fun searchBuildsParameterizedSql() {
        val reader = FakeReader(mapOf("memories" to setOf("memory_id", "data_text", "created_time", "deleted")))
        val out = MemoryQuery.execute(reader, MemoryBridge.OP_SEARCH, MemoryBridge.Request(MemoryBridge.OP_SEARCH, "外卖", 10))
        assertTrue(out.contains("\"ok\":true"))
        // 关键词用参数绑定,不能拼进 SQL
        assertTrue(reader.sqls.any { it.contains("LIKE ?") && !it.contains("外卖") })
        assertTrue(reader.args.any { it == "%外卖%" })
    }

    @Test fun likeEscapesWildcards() {
        val reader = FakeReader(mapOf("memories" to setOf("memory_id", "data_text")))
        MemoryQuery.execute(reader, MemoryBridge.OP_SEARCH, MemoryBridge.Request(MemoryBridge.OP_SEARCH, "100%_", 5))
        assertTrue(reader.args.any { it == "%100\\%\\_%" })
    }

    @Test fun missingTableReportsSchemaUnsupported() {
        val reader = FakeReader(emptyMap())
        val out = MemoryQuery.execute(reader, MemoryBridge.OP_SEARCH, MemoryBridge.Request(MemoryBridge.OP_SEARCH, "x", 5))
        assertTrue(out.contains("COLOROS_MEMORY_SCHEMA_UNSUPPORTED"))
    }

    @Test fun placesQueryUsesPlaceTable() {
        val reader = FakeReader(mapOf("memory_address" to setOf("memory_id", "name", "address")))
        val out = MemoryQuery.execute(reader, MemoryBridge.OP_PLACES, MemoryBridge.Request(MemoryBridge.OP_PLACES, "北京", 5))
        assertTrue(reader.sqls.any { it.contains("memory_address") })
        assertTrue(out.contains("\"ok\":true"))
    }

    /** 假 Reader:记录 SQL 和参数,返回空行。 */
    private class FakeReader(private val tables: Map<String, Set<String>>) : MemoryQuery.Reader {
        val sqls = mutableListOf<String>()
        val args = mutableListOf<String>()
        override fun columns(table: String): Set<String> = tables[table].orEmpty()
        override fun query(sql: String, args: Array<String>?): MemoryQuery.Rows {
            this.sqls += sql
            if (args != null) this.args += args
            return object : MemoryQuery.Rows {
                override fun next() = false
                override fun names() = emptyList<String>()
                override fun string(i: Int) = null
                override fun longValue(i: Int) = 0L
                override fun double(i: Int) = 0.0
                override fun isNull(i: Int) = true
                override fun kind(i: Int) = 0
                override fun close() = Unit
            }
        }
    }
}
