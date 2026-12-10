package com.wangzan101.mika.hook

import java.security.cert.X509Certificate

/**
 * 把加解密的参数和返回值写成一行能读懂的文本。
 *
 * 抽出来是为了能单测:这段逻辑错一个字节,记录里的密文就对不上,而真机上极难发现。
 * 只做纯转换,不碰 Android API(除了 X509 的解析)。
 */
object CryptoText {
    /** 一个二进制值最多写多少字节;多的用长度收尾。 */
    const val MAX_BYTES = 200

    /** 文本最多留多少字。 */
    const val MAX_CHARS = 400

    /** 一行记录:方法名、入参、返回值。 */
    fun describe(tag: String, method: String, args: List<Any?>, result: Any?): String =
        "$tag.$method IN[${args.joinToString(", ") { value(it) }}] OUT[${value(result)}]"

    /** 一个值写成可读文本。 */
    fun value(v: Any?): String = when (v) {
        null -> "null"
        is ByteArray -> hex(v)
        is CharArray -> String(v).take(MAX_CHARS)
        is String -> v.take(MAX_CHARS)
        is BooleanArray -> v.joinToString(",", "[", "]")
        is IntArray -> v.joinToString(",", "[", "]")
        is LongArray -> v.joinToString(",", "[", "]")
        is ShortArray -> v.joinToString(",", "[", "]")
        is Array<*> -> v.joinToString(",", "[", "]") { value(it) }
        else -> v.toString().take(MAX_CHARS)
    }

    /**
     * 字节数组转 hex。
     *
     * 为什么必须转:直接 toString 得到的是 `[B@7f8a9c` 这种哈希,既看不出内容也没法比较。
     * 这是同类工具踩过的坑——想按 `0003` 匹配一个参数,先得让它变成可读的 hex。
     */
    fun hex(b: ByteArray): String {
        val head = b.take(MAX_BYTES).joinToString("") { "%02x".format(it) }
        return if (b.size > MAX_BYTES) "hex:$head…(${b.size}B)" else "hex:$head"
    }

    /** 证书的 PEM 解析;不是合法 PEM 返回 null。 */
    fun parsePem(pem: String): X509Certificate? = runCatching {
        java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(pem.byteInputStream()) as X509Certificate
    }.getOrNull()

    /**
     * 叶子证书是不是 [ca] 签的。
     *
     * 判两件事:签发者名字对得上,而且签名能被根的公钥验过。只比名字不够——谁都能写一个同名签发者。
     */
    fun isSignedBy(leaf: X509Certificate, ca: X509Certificate): Boolean =
        runCatching {
            leaf.issuerX500Principal == ca.subjectX500Principal && runCatching { leaf.verify(ca.publicKey) }.isSuccess
        }.getOrDefault(false)
}
