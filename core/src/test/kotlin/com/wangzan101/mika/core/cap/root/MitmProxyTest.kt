package com.wangzan101.mika.core.cap.root

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate
import kotlin.concurrent.thread

/**
 * MITM 代理的端到端测试:起一个小 HTTP 服务和一个 HTTPS 服务(都用完整证书),让代理去抓。
 * 验证请求能被解出来、响应能改、HTTPS 用 Mika 的根现签证书也能握手。
 *
 * 这些测试跑的是真 socket、真 TLS 握手,不 mock;代理实现里的坑(分块编码、Content-Length、
 * 连接复用)只有这样才能暴露。
 */
class MitmProxyTest {
    private val ca = CaptureCerts.selfSigned("Mika Capture CA")
    private lateinit var proxy: MitmProxy
    private val seen = CopyOnWriteArrayList<MitmProxy.Exchange>()
    private var httpServer: ServerSocket? = null
    private var httpsServer: SSLServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    @Before fun setUp() {
        proxy = MitmProxy(ca) { ex, phase -> if (phase == MitmProxy.Phase.Response) seen += ex; false }
        proxy.start()
    }

    @After fun tearDown() {
        proxy.stop()
        httpServer?.close()
        httpsServer?.close()
        executor.shutdownNow()
    }

    // ---------- 明文 HTTP ----------

    @Test fun capturesPlainHttpRequestAndResponse() {
        val port = startHttpServer { req ->
            assertTrue("请求行要是 GET /hello", req.contains("GET /hello"))
            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\n\r\nhello"
        }
        val body = getThroughProxy("http://127.0.0.1:$port/hello")
        assertEquals("hello", body)
        val ex = seen.single()
        assertEquals("GET", ex.method)
        assertEquals("/hello", ex.path)
        assertEquals(200, ex.status)
        assertEquals("hello", String(ex.responseBody, Charsets.UTF_8))
    }

    @Test fun capturedPlainPostBody() {
        val port = startHttpServer { _ -> "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n" }
        postThroughProxy("http://127.0.0.1:$port/submit", """{"a":1}""")
        val ex = seen.single()
        assertEquals("POST", ex.method)
        assertEquals("""{"a":1}""", String(ex.requestBody, Charsets.UTF_8))
    }

    // ---------- HTTPS ----------

    @Test fun capturesHttpsAndDecrypts() {
        val port = startHttpsServer { "HTTP/1.1 200 OK\r\nContent-Length: 7\r\n\r\nsecret!" }
        val body = getThroughProxyHttps("https://127.0.0.1:$port/hi")
        assertEquals("secret!", body)
        val ex = seen.single()
        assertEquals("GET", ex.method)
        assertEquals(200, ex.status)
        assertEquals("secret!", String(ex.responseBody, Charsets.UTF_8))
    }

    @Test fun rewritesHttpsResponseBody() {
        // 挂一条规则,把响应体换掉
        proxy.stop()
        val hits = CopyOnWriteArrayList<MitmProxy.Exchange>()
        proxy = MitmProxy(ca) { ex, phase ->
            if (phase == MitmProxy.Phase.Response) {
                ex.responseBody = "changed by mika".toByteArray()
                hits += ex
            }
            true
        }
        proxy.start()
        val port = startHttpsServer { "HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\noriginal" }
        val body = getThroughProxyHttps("https://127.0.0.1:$port/x")
        assertEquals("changed by mika", body)
    }

    @Test fun blockedRequestNeverReachesServer() {
        var reached = false
        val port = startHttpsServer { reached = true; "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok" }
        proxy.stop()
        proxy = MitmProxy(ca) { ex, phase ->
            if (phase == MitmProxy.Phase.Request) {
                ex.blocked = true
                ex.status = 502
                ex.responseBody = "{\"blocked\":true}".toByteArray()
                ex.responseHeaders["Content-Type"] = "application/json"
            }
            true
        }
        proxy.start()
        val body = getThroughProxyHttps("https://127.0.0.1:$port/x")
        assertEquals("{\"blocked\":true}", body)
        assertTrue("被拦的请求不该到服务器", !reached)
    }

    // ---------- 辅助:起服务 ----------

    private fun startHttpServer(handler: (String) -> String): Int {
        val server = ServerSocket(0)
        httpServer = server
        executor.submit {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: return@submit
                executor.submit {
                    runCatching {
                        client.soTimeout = 5000
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        val requestLine = reader.readLine() ?: return@runCatching
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.lowercase().startsWith("content-length:")) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        repeat(contentLength) { reader.read() }
                        client.getOutputStream().write(handler(requestLine).toByteArray())
                        client.getOutputStream().flush()
                    }
                    runCatching { client.close() }
                }
            }
        }
        return server.localPort
    }

    private fun startHttpsServer(handler: () -> String): Int {
        val ctx = serverContextForHost("127.0.0.1")
        val server = (ctx.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        httpsServer = server
        executor.submit {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: return@submit
                executor.submit {
                    runCatching {
                        client.soTimeout = 5000
                        runCatching { (client as javax.net.ssl.SSLSocket).startHandshake() }
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        reader.readLine()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        client.getOutputStream().write(handler().toByteArray())
                        client.getOutputStream().flush()
                    }
                    runCatching { client.close() }
                }
            }
        }
        return server.localPort
    }

    /** 服务端用的 SSLContext:叶子证书由 Mika 的根签,给 127.0.0.1。 */
    private fun serverContextForHost(host: String): SSLContext {
        val leaf = CaptureCerts.leaf(ca, host)
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("leaf", leaf.key, charArrayOf(), arrayOf(leaf.cert, ca.cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, charArrayOf()) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, java.security.SecureRandom()) }
    }

    // ---------- 辅助:经代理发请求 ----------

    private fun getThroughProxy(url: String): String {
        // 明文 HTTP:让连接打到代理端口,请求行用绝对 URL
        val (host, port) = parseAuthority(url)
        Socket("127.0.0.1", proxy.port).use { socket ->
            socket.soTimeout = 5000
            socket.getOutputStream().write("GET $url HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n\r\n".toByteArray())
            socket.getOutputStream().flush()
            return readHttpBody(socket.getInputStream().readBytes())
        }
    }

    private fun postThroughProxy(url: String, body: String): String {
        val (host, port) = parseAuthority(url)
        Socket("127.0.0.1", proxy.port).use { socket ->
            socket.soTimeout = 5000
            socket.getOutputStream().write(
                "POST $url HTTP/1.1\r\nHost: $host:$port\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray(),
            )
            socket.getOutputStream().flush()
            return readHttpBody(socket.getInputStream().readBytes())
        }
    }

    private fun getThroughProxyHttps(url: String): String {
        val (host, port) = parseAuthority(url)
        // 先 CONNECT 建隧道,再在隧道上跑 TLS(信任 Mika 的根)
        Socket("127.0.0.1", proxy.port).use { raw ->
            raw.soTimeout = 5000
            raw.getOutputStream().write("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n\r\n".toByteArray())
            raw.getOutputStream().flush()
            // 读到 200 那一行
            val reader = BufferedReader(InputStreamReader(raw.getInputStream()))
            val status = reader.readLine()
            assertTrue("CONNECT 应回 200,实际:$status", status?.contains("200") == true)
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }
            val ctx = clientContextTrusting(ca.cert)
            val tls = ctx.socketFactory.createSocket(raw, host, port, true) as javax.net.ssl.SSLSocket
            tls.startHandshake()
            tls.outputStream.write("GET /hi HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n\r\n".toByteArray())
            tls.outputStream.flush()
            return readHttpBody(tls.inputStream.readBytes())
        }
    }

    /** 只信任 Mika 这张根:能握手成功,就说明代理给出的叶子确实是它签的。 */
    private fun clientContextTrusting(cert: X509Certificate): SSLContext {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("ca", cert)
        }
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, java.security.SecureRandom()) }
    }

    private fun parseAuthority(url: String): Pair<String, Int> {
        val u = URL(url)
        return u.host to (if (u.port > 0) u.port else 80)
    }

    private fun readHttpBody(all: ByteArray): String {
        val text = String(all, Charsets.ISO_8859_1)
        val idx = text.indexOf("\r\n\r\n")
        return if (idx >= 0) text.substring(idx + 4) else ""
    }
}
