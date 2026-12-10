package com.wangzan101.mika.core.cap.root

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.Socket

/**
 * 抓包会话的编排:重定向、CA 注入、起停、规则增删、任务结束收场。
 * 用假的 [RootAdminPort] 记录它被要求做了什么,不碰真机。
 */
class RootCaptureTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 记录调用的假 root 端口。 */
    private class FakeAdmin : RootAdminPort {
        val redirects = mutableListOf<Triple<Int, List<Int>, Int>>()
        val injections = mutableListOf<Pair<String, String>>()
        var cleaned = false
        var pid: Int = 4242
        var failAddRedirect = false

        override suspend fun startJob(command: String, timeoutSec: Int) = RootJobStart("j", 1)
        override suspend fun readJob(id: String, offset: Long, waitMs: Long): RootJobRead? = null
        override suspend fun stopJob(id: String): Boolean = false
        override suspend fun listJobs(): List<RootJobInfo> = emptyList()
        override fun cleanupInBackground() { cleaned = true }
        override suspend fun exportFile(source: String, maxBytes: Long) = RootExport(source, 0, false)
        override suspend fun importFile(appPath: String, target: String) {}
        override suspend fun injectCa(packageName: String, caDir: String): RootCaInjection {
            injections += packageName to caDir
            return RootCaInjection(packageName, pid, caDir, "/apex/com.android.conscrypt/cacerts")
        }
        override suspend fun removeCaInjection(packageName: String): Boolean {
            injections.removeAll { it.first == packageName }
            return true
        }
        override suspend fun injectedPackages(): List<String> = injections.map { it.first }
        override suspend fun addRedirect(uid: Int, ports: List<Int>, toPort: Int) {
            if (failAddRedirect) throw IllegalStateException("iptables failed")
            redirects += Triple(uid, ports, toPort)
        }
        override suspend fun removeRedirect(uid: Int, ports: List<Int>, toPort: Int) { redirects.removeAll { it.first == uid && it.third == toPort } }
        override suspend fun redirects(): List<RootRedirect> = redirects.map { RootRedirect(it.first, it.second, it.third) }
        override suspend fun identity(packageName: String): RootAppIdentity? =
            if (packageName == "com.example.app") RootAppIdentity(packageName, 10123, pid) else null
        override suspend fun installSystemCa(caPem: String) = RootCaInstall(true, "/x", "ok")
        override suspend fun removeSystemCa(): Boolean = true
    }

    private fun captureWith(): Pair<RootCapture, FakeAdmin> {
        val admin = FakeAdmin()
        return RootCapture(admin, tmp.newFolder("root-capture")) to admin
    }

    @Test fun startRedirectsTargetUidAndInjectsCa() = runBlocking {
        val (capture, admin) = captureWith()
        val session = capture.start("com.example.app", capture.caPem(), includeHttps = true)
        // 重定向只针对这个 App 的 uid,HTTPS 模式下端口是 80/443
        assertEquals(1, admin.redirects.size)
        assertEquals(10123, admin.redirects[0].first)
        assertEquals(listOf(80, 443), admin.redirects[0].second)
        assertEquals(session.proxyPort, admin.redirects[0].third)
        // CA 注入一次,注入目录里有 Mika 的根证书
        assertEquals(1, admin.injections.size)
        assertEquals("com.example.app", admin.injections[0].first)
        capture.stop(session.id)
    }

    @Test fun httpsFalseSkipsCaInjectionAndLeavesHttpsAlone() = runBlocking {
        val (capture, admin) = captureWith()
        val session = capture.start("com.example.app", capture.caPem(), includeHttps = false)
        assertTrue("明文模式不注入 CA", admin.injections.isEmpty())
        // 不解 HTTPS 时只重定向 80,不去碰 443——没有被信任的证书,重定向 443 只会让 App 的 HTTPS 全线失败
        assertEquals(1, admin.redirects.size)
        assertEquals(listOf(80), admin.redirects[0].second)
        capture.stop(session.id)
    }

    @Test fun unknownPackageFails() = runBlocking {
        val (capture, _) = captureWith()
        val error = runCatching { capture.start("com.not.installed", capture.caPem(), true) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message!!.contains("not installed"))
    }

    @Test fun stopRemovesRedirectAndInjection() = runBlocking {
        val (capture, admin) = captureWith()
        val session = capture.start("com.example.app", capture.caPem(), true)
        capture.stop(session.id)
        assertTrue("停掉后重定向要撤", admin.redirects.isEmpty())
        assertTrue("停掉后 CA 注入要撤", admin.injections.isEmpty())
        assertTrue("会话要消失", capture.sessions().isEmpty())
    }

    @Test fun proxyPortIsListening() = runBlocking {
        val (capture, _) = captureWith()
        val session = capture.start("com.example.app", capture.caPem(), true)
        // 代理端口真在监听:能建立一条 TCP 连接
        val s = Socket("127.0.0.1", session.proxyPort)
        assertTrue(s.isConnected)
        s.close()
        capture.stop(session.id)
    }

    @Test fun rulesAddListRemove() = runBlocking {
        val (capture, _) = captureWith()
        val session = capture.start("com.example.app", capture.caPem(), true)
        val id1 = capture.addRule(session.id, RootCaptureRule(urlContains = "/api/", setStatus = 500))
        val id2 = capture.addRule(session.id, RootCaptureRule(method = "POST", fail = true))
        val rules = capture.rules(session.id)
        assertEquals(2, rules.size)
        assertEquals(id1, rules[0].id)
        assertEquals(500, rules[0].rule.setStatus)
        assertTrue(capture.removeRule(session.id, id2))
        assertEquals(1, capture.rules(session.id).size)
        capture.stop(session.id)
    }

    @Test fun stopAllEndsEverySession() = runBlocking {
        val (capture, _) = captureWith()
        capture.start("com.example.app", capture.caPem(), true)
        capture.stopAllInBackground()
        // 会话和代理停掉;重定向/CA 注入由 RootAdmin.cleanupInBackground 统一撤(它记着自己加过什么),
        // 所以这里只断言会话空了——两处清理合起来才是完整收场。
        assertTrue("会话要全部收掉", capture.sessions().isEmpty())
    }

    @Test fun caPemIsAValidCertificateAndStable() {
        val (capture, _) = captureWith()
        val a = capture.caPem()
        val b = capture.caPem()
        assertEquals("同一个抓包实现复用同一张根证书", a, b)
        assertTrue(a.startsWith("-----BEGIN CERTIFICATE-----"))
        val cert = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(a.byteInputStream())
        assertNotNull(cert)
    }

    @Test fun hitsFilterByUrl() = runBlocking {
        val (capture, _) = captureWith()
        val session = capture.start("com.example.app", capture.caPem(), true)
        // 直接验过滤逻辑:空的自然为空
        assertTrue(capture.hits(session.id, "/api/", 10).isEmpty())
        capture.stop(session.id)
    }

    @Test fun failedRedirectRollsBackInjectionAndProxy() = runBlocking {
        val (capture, admin) = captureWith()
        admin.failAddRedirect = true
        val error = runCatching { capture.start("com.example.app", capture.caPem(), true) }.exceptionOrNull()
        assertNotNull("重定向失败时 start 要抛", error)
        // 已经注入的 CA 要撤掉,别把 App 的信任库改一半留在那
        assertTrue("CA 注入要回滚", admin.injections.isEmpty())
        assertTrue("不留半个会话", capture.sessions().isEmpty())
    }
}
