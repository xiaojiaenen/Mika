package com.wangzan101.mika.core.cap.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * root 侧命令字符串的拼装。这些错一个引号、一个空格,真机上就表现为「命令没效果」,
 * 极难在设备上定位,所以在这里钉死。
 */
class RootShellPlanTest {

    @Test fun quoteProtectsSpacesAndSingleQuotes() {
        assertEquals("'plain'", RootShellPlan.quote("plain"))
        assertEquals("'a b'", RootShellPlan.quote("a b"))
        // 路径里有单引号:sh 里要写成 '\''
        assertEquals("'a'\\''b'", RootShellPlan.quote("a'b"))
    }

    @Test fun redirectRuleTargetsOnlyThatUidAndPort() {
        val spec = RootShellPlan.redirectRuleSpec(10486, 443, 18000)
        assertEquals("-m owner --uid-owner 10486 -p tcp --dport 443 -j REDIRECT --to-ports 18000", spec)
        assertTrue("必须带 -m owner,否则会把整机流量都劫了", spec.contains("-m owner"))
        assertTrue("必须指明 uid", spec.contains("--uid-owner 10486"))
    }

    @Test fun addRedirectDeletesThenAdds() {
        val cmd = RootShellPlan.addRedirectCommand(10086, 80, 9999)
        val del = cmd.indexOf("-D OUTPUT")
        val add = cmd.indexOf("-A OUTPUT")
        assertTrue("先删后加,免得重复", del in 0 until add)
        assertTrue(cmd.contains("--uid-owner 10086"))
        assertTrue(cmd.contains("--dport 80"))
        assertTrue(cmd.contains("--to-ports 9999"))
    }

    @Test fun removeRedirectOnlyDeletes() {
        val cmd = RootShellPlan.removeRedirectCommand(10086, 443, 9999)
        assertTrue(cmd.startsWith("iptables -t nat -D OUTPUT"))
        assertTrue("删的时候不能加规则", "-A OUTPUT" !in cmd)
    }

    @Test fun injectCaEntersTargetNamespace() {
        val cmd = RootShellPlan.injectCaCommand(1234, "/data/local/tmp/ca", "/apex/com.android.conscrypt/cacerts")
        assertTrue("要进目标进程的 mount 命名空间", cmd.contains("nsenter -t 1234 -m"))
        assertTrue("要 bind 到系统 CA 目录", cmd.contains("mount --bind '/data/local/tmp/ca' '/apex/com.android.conscrypt/cacerts'"))
        assertTrue("要确认真的挂上了", cmd.contains("mountpoint -q"))
    }

    @Test fun pathWithSpacesIsQuotedInCommands() {
        val cmd = RootShellPlan.injectCaCommand(1, "/sdcard/my ca/dir", "/apex/com.android.conscrypt/cacerts")
        assertTrue("带空格的路径必须加引号,否则会被拆成两段: $cmd", cmd.contains("'/sdcard/my ca/dir'"))
    }

    @Test fun firstPidReadsTheFirstNumber() {
        assertEquals(4242, RootShellPlan.firstPid("4242\n"))
        assertEquals(1, RootShellPlan.firstPid("1 2 3"))
        assertEquals(99, RootShellPlan.firstPid("  99  "))
        assertNull(RootShellPlan.firstPid(""))
        assertNull(RootShellPlan.firstPid("not a pid"))
    }

    @Test fun parseUidReadsStat() {
        assertEquals(10486, RootShellPlan.parseUid("10486\n"))
        assertNull(RootShellPlan.parseUid("Permission denied"))
    }

    @Test fun caStorePrefersApexWhenPresent() {
        assertEquals("/apex/com.android.conscrypt/cacerts", RootShellPlan.caStore(hasApex = true))
        assertEquals("/system/etc/security/cacerts", RootShellPlan.caStore(hasApex = false))
    }

    @Test fun wrappedForShBase64EncodesTheCommand() {
        var seen: ByteArray? = null
        val out = RootShellPlan.wrappedForSh("echo 'hi' && ls") { seen = it; "QUJD" }
        assertEquals("echo 'hi' && ls", String(seen!!, Charsets.UTF_8))
        assertTrue("要 base64 -d 解回来", out.contains("base64 -d"))
        assertTrue(out.contains("QUJD"))
    }
}
