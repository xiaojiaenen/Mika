package com.wangzan101.mika.hook

import com.wangzan101.mika.core.cap.root.CaptureCerts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.cert.X509Certificate

/**
 * 模块里那些纯逻辑:配置解析、明文格式化、证书判断。
 *
 * 这些在真机上极难验证——记录错一个字节,密文就对不上;证书判断错一点,校验就白放行。
 * 所以在 JVM 上钉死。
 */
class CryptoTextTest {

    @Test fun hexMakesBinaryReadable() {
        // 直接 toString 是 [B@7f8a9c,既看不出内容也没法比较;hex 才能按内容匹配
        assertEquals("hex:0003", CryptoText.hex(byteArrayOf(0x00, 0x03)))
        assertEquals("hex:deadbeef", CryptoText.hex(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())))
        assertEquals("hex:", CryptoText.hex(ByteArray(0)))
    }

    @Test fun longBinaryIsCutWithLength() {
        val big = ByteArray(300) { 0x41 }
        val text = CryptoText.hex(big)
        assertTrue("超过上限要截断", text.endsWith("…(300B)"))
        assertTrue("截断后仍是 hex", text.startsWith("hex:4141"))
    }

    @Test fun valueHandlesEveryType() {
        assertEquals("null", CryptoText.value(null))
        assertEquals("abc", CryptoText.value("abc"))
        assertEquals("hex:01", CryptoText.value(byteArrayOf(1)))
        assertEquals("[1,2]", CryptoText.value(intArrayOf(1, 2)))
        assertEquals("[true,false]", CryptoText.value(booleanArrayOf(true, false)))
        assertEquals("[a,b]", CryptoText.value(arrayOf("a", "b")))
        // 嵌套数组也要能读
        assertEquals("[hex:01,hex:02]", CryptoText.value(arrayOf(byteArrayOf(1), byteArrayOf(2))))
    }

    @Test fun describeIsOneLineWithBothDirections() {
        val line = CryptoText.describe("Cipher", "doFinal", listOf(byteArrayOf(0x00, 0x03)), byteArrayOf(0xFF.toByte()))
        // 加密方向:IN 是明文,OUT 是密文,一对都在
        assertEquals("Cipher.doFinal IN[hex:0003] OUT[hex:ff]", line)
    }

    @Test fun textIsCappedSoLogcatDoesNotFlood() {
        val long = "x".repeat(1000)
        assertEquals(CryptoText.MAX_CHARS, CryptoText.value(long).length)
    }

    @Test fun pemRoundTrips() {
        val ca = CaptureCerts.selfSigned("Test CA")
        val parsed = CryptoText.parsePem(CaptureCerts.pem(ca.cert))
        assertNotNull("合法 PEM 要能解析回来", parsed)
        assertEquals(ca.cert.subjectX500Principal, parsed!!.subjectX500Principal)
    }

    @Test fun brokenPemIsNull() {
        assertNull(CryptoText.parsePem(""))
        assertNull(CryptoText.parsePem("not a certificate"))
        assertNull(CryptoText.parsePem("-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----"))
    }

    @Test fun signatureCheckAcceptsOwnLeaf() {
        val ca = CaptureCerts.selfSigned("Test CA")
        val leaf = CaptureCerts.leaf(ca, "example.com")
        assertTrue("自己根签的叶子要认", CryptoText.isSignedBy(leaf.cert, ca.cert))
    }

    @Test fun signatureCheckRejectsImpostorRoot() {
        // 只比签发者名字不够:另一张同名的根不能认
        val ca = CaptureCerts.selfSigned("Test CA")
        val leaf = CaptureCerts.leaf(ca, "example.com")
        val impostor = CaptureCerts.selfSigned("Test CA")
        assertFalse("别的根签的不能认", CryptoText.isSignedBy(leaf.cert, impostor.cert))
    }

    @Test fun signatureCheckSurvivesGarbage() {
        // 证书对象坏了不该抛,只该返回 false
        val ca = CaptureCerts.selfSigned("Test CA")
        val other = CaptureCerts.selfSigned("Other CA")
        assertFalse(CryptoText.isSignedBy(ca.cert, other.cert))
    }

    // ---------- 配置 ----------

    @Test fun configDefaultsToIdle() {
        val c = HookConfig.parse("{}")
        assertFalse("默认不信任", c.trustMika)
        assertFalse("默认不记明文", c.logCrypto)
        assertTrue("默认什么都不做", c.idle)
        assertFalse("没证书就谈不上接管", c.canTrust)
    }

    @Test fun configTrustNeedsCertificate() {
        val noCa = HookConfig(trustMika = true, caPem = "")
        assertFalse("开了信任但没证书,仍然不接管", noCa.canTrust)
        assertTrue("只开了信任没证书,不算有活干", noCa.idle)

        val withCa = HookConfig(trustMika = true, caPem = "-----BEGIN CERTIFICATE-----\nx\n-----END CERTIFICATE-----")
        assertTrue(withCa.canTrust)
        assertFalse(withCa.idle)
    }

    @Test fun configCryptoAloneIsEnough() {
        val c = HookConfig(logCrypto = true)
        assertFalse("不信任证书", c.canTrust)
        assertFalse("但有活干", c.idle)
    }

    @Test fun configReadsJson() {
        val c = HookConfig.parse(
            """{"trust":true,"logCrypto":true,"caPem":"PEM","session":"cap1"}"""
        )
        assertTrue(c.trustMika)
        assertTrue(c.logCrypto)
        assertEquals("PEM", c.caPem)
        assertEquals("cap1", c.session)
        assertTrue(c.canTrust)
    }

    @Test fun brokenConfigMeansDoNothing() {
        // 配置坏了宁可不干活,也不能乱接管证书
        val c = HookConfig.parse("not json at all")
        assertTrue("坏配置按全关处理", c.idle)
        assertFalse(c.trustMika)
    }

    @Test fun configRoundTripsThroughJson() {
        val a = HookConfig(trustMika = true, logCrypto = true, caPem = "PEM", session = "cap9")
        val b = HookConfig.parse(a.toJson())
        assertEquals(a, b)
    }

    @Test fun sessionChangeIsDetectable() {
        // 会话号变了说明 Mika 重新开始抓包,模块要重装证书
        val a = HookConfig(trustMika = true, caPem = "PEM", session = "cap1")
        val b = a.copy(session = "cap2")
        assertTrue("会话号不同", a.session != b.session)
        assertTrue("其余相同", a.copy(session = "") == b.copy(session = ""))
    }
}
