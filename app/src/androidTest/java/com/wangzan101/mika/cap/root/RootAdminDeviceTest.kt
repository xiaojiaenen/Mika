package com.wangzan101.mika.cap.root

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.phone.setup.RootShell
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 真机上的 root 端口:只在这台机器确实 root 且开了授权时跑,否则跳过。
 * 验证后台命令、文件导出、按 UID 重定向这几条「只有真机能测」的路径。
 */
@RunWith(AndroidJUnit4::class)
class RootAdminDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun admin(): RootAdmin? {
        val su = RootShell.su() ?: return null
        val a = RootAdmin({ su }, { true }, File(context.cacheDir, "mika-root-test"))
        val started = runCatching { a.startJob("echo ROOT_OK && id -u", 5) }.getOrNull() ?: return null
        if (started.pid < 0) return null
        return a
    }

    @Test fun backgroundJobProducesOutput() = runBlocking {
        val a = admin()
        assumeTrue("这台手机没有可用的 root 授权,跳过", a != null)
        val started = a!!.startJob("echo hello-from-root; sleep 0.2; echo done", 10)
        var out = ""
        repeat(40) {
            val r = a.readJob(started.id, 0, 300)
            if (r != null) {
                out = r.output
                if (!r.running) return@repeat
            }
            Thread.sleep(100)
        }
        assertTrue("后台命令要能读到输出:$out", out.contains("hello-from-root"))
        a.stopJob(started.id)
        a.cleanupInBackground()
    }

    @Test fun exportFileCopiesToAppPrivateStorage() = runBlocking {
        val a = admin()
        assumeTrue("这台手机没有可用的 root 授权,跳过", a != null)
        val exported = a!!.exportFile("/system/build.prop", 1 shl 20)
        assertNotNull(exported.appPath)
        val f = File(exported.appPath)
        assertTrue("导出的文件要真的在 App 能读的位置", f.isFile)
        assertTrue("build.prop 应该有内容", f.length() > 0)
        a.cleanupInBackground()
    }

    @Test fun identityReadsUid() = runBlocking {
        val a = admin()
        assumeTrue("这台手机没有可用的 root 授权,跳过", a != null)
        val me = a!!.identity(context.packageName)
        assertNotNull("要能查到 Mika 自己的 uid", me)
        assertTrue("uid 应该是 10000 以上", me!!.uid >= 10000)
        a.cleanupInBackground()
    }

    @Test fun redirectAddedAndRemoved() = runBlocking {
        val a = admin()
        assumeTrue("这台手机没有可用的 root 授权,跳过", a != null)
        val me = a!!.identity(context.packageName)!!
        a.addRedirect(me.uid, listOf(80, 443), 18099)
        assertTrue("加重定向后规则表里要有", a.redirects().isNotEmpty())
        a.removeRedirect(me.uid, listOf(80, 443), 18099)
        assertTrue("撤掉后规则表要空", a.redirects().isEmpty())
        a.cleanupInBackground()
    }
}
