package com.wangzan101.mika.core.cap.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** 小布记忆工具:命令构造与响应解析。协议必须和 mika-hook 逐字节对齐。 */
class BreenoMemoryToolTest {

    @Test fun commandUsesPinnedProviderAndMethod() {
        val cmd = invokeBuild("search", "外卖", 10)
        assertTrue(cmd.contains("content call --uri"))
        assertTrue(cmd.contains("com.oplus.aimemory.provider.DataShareProvider"))
        assertTrue(cmd.contains("io.github.mika.coloros_memory.query.v1"))
        // 参数走 --arg,不是拼在 URI 里
        assertTrue(cmd.contains("--arg"))
    }

    @Test fun commandArgIsBase64OfExpectedJson() {
        val cmd = invokeBuild("orders", "机票", 5)
        val arg = cmd.substringAfter("--arg ").substringBefore(" ")
            .trim('\'')
        val json = String(Base64.getUrlDecoder().decode(arg), Charsets.UTF_8)
        assertTrue(json.contains("\"operation\":\"orders\""))
        assertTrue(json.contains("\"query\":\"机票\""))
        assertTrue(json.contains("\"limit\":5"))
        assertTrue(json.contains("\"version\":1"))
    }

    @Test fun commandEscapesSingleQuoteInQuery() {
        // shell 注入防护:查询里的单引号要转义
        val cmd = invokeBuild("search", "it's", 5)
        // 查询先 base64 编码(不含单引号),shellQuote 只在最外层包一层,所以命令里不该有裸的 it's
        assertFalse(cmd.contains("it's"))
        assertTrue(cmd.startsWith("content call"))
    }

    @Test fun commandEscapesJsonSpecialChars() {
        val cmd = invokeBuild("search", "a\"b\\c", 5)
        val arg = cmd.substringAfter("--arg ").substringBefore(" ").trim('\'')
        val json = String(Base64.getUrlDecoder().decode(arg), Charsets.UTF_8)
        assertTrue(json.contains("a\\\"b\\\\c"))
    }

    @Test fun extractsBridgeFromContentCallOutput() {
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(
            "{\"ok\":true,\"count\":1}".toByteArray(),
        )
        val stdout = "  Result: Bundle[{mika_memory_bridge=1:$b64}]}"
        assertEquals("1:$b64", invokeExtract(stdout))
    }

    @Test fun bridgeMissingReturnsNull() {
        assertNull(invokeExtract("Result: Bundle[{errorCode=109}]"))
        assertNull(invokeExtract(""))
    }

    @Test fun decodesBridgeWithVersionPrefix() {
        val json = "{\"ok\":true,\"items\":[]}"
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        assertEquals(json, invokeDecode("1:$b64"))
    }

    @Test fun rejectsWrongVersionOrBadBase64() {
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString("{}".toByteArray())
        assertNull(invokeDecode("2:$b64"))
        assertNull(invokeDecode("1:!!!"))
        assertNull(invokeDecode(""))
    }

    // 反射调私有方法,避免为测试改可见性
    private fun invokeBuild(op: String, q: String, limit: Int): String {
        val m = BreenoMemoryRead.javaClass.getDeclaredMethod("buildCommand", String::class.java, String::class.java, Int::class.javaPrimitiveType)
        m.isAccessible = true
        return m.invoke(BreenoMemoryRead, op, q, limit) as String
    }

    private fun invokeExtract(stdout: String): String? {
        val m = BreenoMemoryRead.javaClass.getDeclaredMethod("extractBridge", String::class.java)
        m.isAccessible = true
        return m.invoke(BreenoMemoryRead, stdout) as? String
    }

    private fun invokeDecode(encoded: String): String? {
        val m = BreenoMemoryRead.javaClass.getDeclaredMethod("decodeBridge", String::class.java)
        m.isAccessible = true
        return m.invoke(BreenoMemoryRead, encoded) as? String
    }
}
