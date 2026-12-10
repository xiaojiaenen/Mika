package com.wangzan101.mika.core.cap.root

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 抓包用的证书:一个自签的根,和用它现签的叶子证书。只写抓包用得上的字段
 * (RSA 公钥、有效期、SAN、basicConstraints、keyUsage),签名用 JDK 的 SHA256withRSA。
 *
 * 手写 DER 而不用 BouncyCastle:core 是纯 JVM,Android 上的 `sun.security.x509` 也不可用,
 * 而这里要的字段很少,手写比引一个库可控。
 */
object CaptureCerts {
    /** 一张证书和它的私钥。 */
    class Issued(val cert: X509Certificate, val key: PrivateKey)

    /** 自签根证书;有效期 [days] 天。 */
    fun selfSigned(commonName: String, days: Int = 3650, keySize: Int = 2048): Issued {
        val kp = newKeyPair(keySize)
        val cert = encode(issuerCert = null, issuerKey = kp.private, subjectKey = kp.public,
            commonName = commonName, days = days)
        return Issued(cert, kp.private)
    }

    /** 用根给一个域名签一张叶子证书;有效期 [days] 天。 */
    fun leaf(ca: Issued, host: String, days: Int = 365, keySize: Int = 2048): Issued {
        val kp = newKeyPair(keySize)
        val cert = encode(issuerCert = ca.cert, issuerKey = ca.key, subjectKey = kp.public,
            commonName = host, days = days)
        return Issued(cert, kp.private)
    }

    /** 证书的 PEM 写法。 */
    fun pem(cert: X509Certificate): String = buildString {
        appendLine("-----BEGIN CERTIFICATE-----")
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(cert.encoded).lineSequence().forEach { appendLine(it) }
        appendLine("-----END CERTIFICATE-----")
    }

    /**
     * 安卓信任库按「subject 的旧式哈希」给证书起文件名:subject 的 DER 编码做 SHA-1,
     * 取前 4 字节按小端写成 8 位十六进制,再加 `.0`。
     */
    fun androidStoreName(cert: X509Certificate): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1").digest(cert.subjectX500Principal.encoded)
        val v = (digest[0].toInt() and 0xFF) or
            ((digest[1].toInt() and 0xFF) shl 8) or
            ((digest[2].toInt() and 0xFF) shl 16) or
            ((digest[3].toInt() and 0xFF) shl 24)
        return "%08x.0".format(v)
    }

    private fun newKeyPair(keySize: Int): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(keySize, SecureRandom()) }.generateKeyPair()

    // ---------- 证书结构 ----------

    private fun encode(
        issuerCert: X509Certificate?,
        issuerKey: PrivateKey,
        subjectKey: java.security.PublicKey,
        commonName: String,
        days: Int,
    ): X509Certificate {
        val encoded = encodeBytes(issuerCert, issuerKey, subjectKey, commonName, days)
        return CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream()) as X509Certificate
    }

    private fun encodeBytes(
        issuerCert: X509Certificate?,
        issuerKey: PrivateKey,
        subjectKey: java.security.PublicKey,
        commonName: String,
        days: Int,
    ): ByteArray {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600 * 1000)
        val notAfter = Date(now + days.toLong() * 24 * 3600 * 1000)
        val serial = BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)
        val isCa = issuerCert == null

        val tbs = build {
            seq {
                // [0] version = v3
                contextConstructed(0) { integer(BigInteger.valueOf(2)) }
                integer(serial)
                // AlgorithmIdentifier: sha256WithRSAEncryption,参数 NULL
                seq { oid(OID_SHA256_RSA); nullValue() }
                // 签发者:自签时就是自己
                issuerCert?.let { raw(it.subjectX500Principal.encoded) } ?: name(commonName)
                // Validity
                seq { utcTime(notBefore); utcTime(notAfter) }
                name(commonName)
                raw(subjectKey.encoded)
                // [3] extensions
                contextConstructed(3) {
                    seq {
                        // basicConstraints:根是 CA,叶子不是
                        extension(OID_BASIC_CONSTRAINTS, critical = true) {
                            if (isCa) seq { boolean(true) } else seq {}
                        }
                        // keyUsage:CA 是 keyCertSign|cRLSign(bit 5、6);叶子是 digitalSignature|keyEncipherment(bit 0、2)
                        extension(OID_KEY_USAGE, critical = true) {
                            // keyCertSign(bit 5)+cRLSign(bit 6)=0x06,末尾 1 位没用;叶子 digitalSignature(0)+keyEncipherment(2)=0xA0,末尾 5 位没用
                            if (isCa) bitString(byteArrayOf(0x06), unused = 1) else bitString(byteArrayOf(0xA0.toByte()), unused = 5)
                        }
                        // subjectAltName:叶子证书带 DNS 名,App 按它核对主机
                        if (!isCa) {
                            extension(OID_SUBJECT_ALT_NAME, critical = false) {
                                seq { contextPrimitive(2) { raw(commonName.toByteArray(Charsets.UTF_8)) } }
                            }
                        }
                    }
                }
            }
        }
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(issuerKey)
            update(tbs)
        }.sign()
        val encoded = build {
            seq {
                raw(tbs)
                seq { oid(OID_SHA256_RSA); nullValue() }
                bitString(sig)
            }
        }
        return encoded
    }

    /** Name:一个 RDNSequence,里面一个 RDN(CN)。直接写进 [Writer]。 */
    private fun Writer.name(cn: String) = seq {
        set {
            seq {
                oid(OID_COMMON_NAME)
                utf8(cn)
            }
        }
    }

    /** 一个扩展:OID [+ critical] + OCTET STRING 包住的扩展值([value] 自己给出完整的值结构)。 */
    private fun Writer.extension(oidText: String, critical: Boolean, value: Writer.() -> Unit) = seq {
        oid(oidText)
        if (critical) boolean(true)
        octetString(value)
    }

    private fun Writer.utcTime(d: Date) {
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        tlv(0x17) { raw(f.format(d).toByteArray(Charsets.US_ASCII)) }
    }

    // ---------- DER 写入器 ----------

    /**
     * 一个把 DER 写进缓冲的写入器。每个子结构在 [Writer] 上写,写完自动带上长度头——
     * 这样调用方不需要记得把返回值塞回去(那正是手写 DER 最容易错的地方)。
     */
    private class Writer {
        val out = ByteArrayOutputStream()

        fun raw(b: ByteArray) { out.write(b) }

        /** 带长度头的一个 TLV。 */
        fun tlv(tag: Int, body: Writer.() -> Unit) {
            val inner = Writer().apply(body).out.toByteArray()
            out.write(tag)
            writeLength(inner.size)
            out.write(inner)
        }

        fun seq(body: Writer.() -> Unit) = tlv(0x30, body)
        fun set(body: Writer.() -> Unit) = tlv(0x31, body)
        fun contextConstructed(n: Int, body: Writer.() -> Unit) = tlv(0xA0 or n, body)
        fun contextPrimitive(n: Int, body: Writer.() -> Unit) = tlv(0x80 or n, body)
        fun integer(v: BigInteger) = tlv(0x02) { raw(v.toByteArray()) }
        fun nullValue() = tlv(0x05) {}
        fun boolean(v: Boolean) = tlv(0x01) { raw(byteArrayOf(if (v) 0xFF.toByte() else 0x00)) }
        fun utf8(s: String) = tlv(0x0C) { raw(s.toByteArray(Charsets.UTF_8)) }
        /** DER BIT STRING:[unused] 是末尾几个没用到的位(签名是 0)。 */
        fun bitString(bits: ByteArray, unused: Int = 0) = tlv(0x03) { raw(byteArrayOf(unused.toByte())); raw(bits) }
        fun octetString(body: Writer.() -> Unit) = tlv(0x04, body)

        fun oid(text: String) {
            val parts = text.split('.').map { it.toLong() }
            val bytes = ByteArrayOutputStream()
            bytes.write((parts[0] * 40 + parts[1]).toInt())
            for (i in 2 until parts.size) {
                var v = parts[i]
                val stack = ArrayDeque<Int>()
                stack.addFirst((v and 0x7F).toInt())
                v = v shr 7
                while (v > 0) {
                    stack.addFirst(((v and 0x7F) or 0x80).toInt())
                    v = v shr 7
                }
                stack.forEach { bytes.write(it) }
            }
            tlv(0x06) { raw(bytes.toByteArray()) }
        }

        private fun writeLength(len: Int) {
            if (len < 0x80) {
                out.write(len)
                return
            }
            var v = len
            val bytes = mutableListOf<Int>()
            while (v > 0) {
                bytes.add(0, v and 0xFF)
                v = v shr 8
            }
            out.write(0x80 or bytes.size)
            bytes.forEach { out.write(it) }
        }
    }

    private fun build(body: Writer.() -> Unit): ByteArray = Writer().apply(body).out.toByteArray()

    private const val OID_COMMON_NAME = "2.5.4.3"
    private const val OID_SHA256_RSA = "1.2.840.113549.1.1.11"
    private const val OID_BASIC_CONSTRAINTS = "2.5.29.19"
    private const val OID_KEY_USAGE = "2.5.29.15"
    private const val OID_SUBJECT_ALT_NAME = "2.5.29.17"
}
