package com.wangzan101.mika.core.cap.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.cert.X509Certificate

/**
 * 抓包证书的手写 DER 编码:签出来的证书要能被 JDK 的 X.509 解析器读回来,
 * 字段对得上、签名能验、叶子和根的链能建起来。这几条不成立,抓 HTTPS 就一定失败。
 */
class CaptureCertsTest {

    @Test fun selfSignedRootParsesAndVerifies() {
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        val cert = ca.cert
        assertNotNull(cert)
        assertTrue("CN 要对", cert.subjectX500Principal.name.contains("Mika Capture CA"))
        assertEquals("自签:签发者就是自己", cert.subjectX500Principal, cert.issuerX500Principal)
        // 用根自己的公钥验它的签名
        cert.verify(cert.publicKey)
        assertTrue("有效期要覆盖今天", cert.notAfter.after(java.util.Date()))
    }

    @Test fun rootIsCaAndLeafIsNot() {
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        // getBasicConstraints():不是 CA 返回 -1;是 CA 返回 pathLen,没写 pathLen 时是 Integer.MAX_VALUE
        assertTrue("根要带 basicConstraints CA,实际 ${ca.cert.basicConstraints}", ca.cert.basicConstraints >= 0)
        val leaf = CaptureCerts.leaf(ca, "example.com")
        assertEquals("叶子不是 CA", -1, leaf.cert.basicConstraints)
    }

    @Test fun leafChainsToRootAndVerifies() {
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        val leaf = CaptureCerts.leaf(ca, "example.com")
        assertEquals("叶子的签发者是根", ca.cert.subjectX500Principal, leaf.cert.issuerX500Principal)
        // 用根的公钥验叶子的签名:链对不上,App 就会拒绝
        leaf.cert.verify(ca.cert.publicKey)
    }

    @Test fun leafCarriesTheHostAsSan() {
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        val leaf = CaptureCerts.leaf(ca, "api.example.com")
        val sans = leaf.cert.subjectAlternativeNames
        assertNotNull("叶子要带 SAN,否则浏览器和 App 按它核对会失败", sans)
        val dns = sans!!.filter { (it[0] as Int) == 2 }.map { it[1].toString() }
        assertEquals(listOf("api.example.com"), dns)
        assertTrue("CN 也要是域名", leaf.cert.subjectX500Principal.name.contains("api.example.com"))
    }

    @Test fun pemRoundTrips() {
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        val pem = CaptureCerts.pem(ca.cert)
        assertTrue(pem.startsWith("-----BEGIN CERTIFICATE-----"))
        assertTrue(pem.trimEnd().endsWith("-----END CERTIFICATE-----"))
        val parsed = java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(pem.byteInputStream()) as X509Certificate
        assertEquals(ca.cert, parsed)
    }

    @Test fun androidStoreNameIsEightHexDigits() {
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        val name = CaptureCerts.androidStoreName(ca.cert)
        assertTrue("安卓的 CA 文件名是 8 位小写十六进制加 .0:$name", Regex("^[0-9a-f]{8}\\.0$").matches(name))
    }

    @Test fun twoLeavesForTheSameHostDiffer() {
        // 每次现签一张,私钥不同,序列号也不同:同一域名重复注入不会撞文件名
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        val a = CaptureCerts.leaf(ca, "example.com")
        val b = CaptureCerts.leaf(ca, "example.com")
        assertTrue("序列号要不同", a.cert.serialNumber != b.cert.serialNumber)
        assertTrue("公钥要不同", a.cert.publicKey != b.cert.publicKey)
    }

    @Test fun longCommonNameStillEncodes() {
        // 域名可以很长;DER 的长度字节在 128 上下会换写法,这里顺带覆盖到
        val host = "a".repeat(120) + ".example.com"
        val ca = CaptureCerts.selfSigned("Mika Capture CA")
        val leaf = CaptureCerts.leaf(ca, host)
        leaf.cert.verify(ca.cert.publicKey)
        val dns = leaf.cert.subjectAlternativeNames!!.filter { (it[0] as Int) == 2 }.map { it[1].toString() }
        assertEquals(listOf(host), dns)
    }
}
