package com.wangzan101.mika.core.cap.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** root 工具组的登记:有端口才给对应工具,没端口就只留 root_run_command 或全不给。 */
class RootGroupTest {
    @Test fun onlyCommandWhenNoPorts() {
        val names = RootGroup.tools(admin = false, capture = false).map { it.name }
        assertEquals(listOf("root_run_command"), names)
    }

    @Test fun adminPortsAddFileAndJobTools() {
        val names = RootGroup.tools(admin = true, capture = false).map { it.name }
        assertTrue("root_run_command" in names)
        assertTrue("root_job_output" in names)
        assertTrue("root_job_stop" in names)
        assertTrue("root_copy_out" in names)
        assertTrue("root_copy_in" in names)
        assertTrue("root_delete" in names)
        assertTrue("抓包工具不该出现", names.none { it.startsWith("root_capture_") })
    }

    @Test fun capturePortAddsCaptureTools() {
        val names = RootGroup.tools(admin = true, capture = true).map { it.name }
        for (n in listOf("root_capture_start", "root_capture_read", "root_capture_stop", "root_capture_rule", "root_capture_list")) {
            assertTrue("要有 $n", n in names)
        }
    }

    @Test fun everyToolNameIsUnique() {
        val names = RootGroup.tools(admin = true, capture = true).map { it.name }
        assertEquals(names.size, names.toSet().size)
    }

    @Test fun protectedAppsAreRefused() {
        // 微信、支付宝、银行这类做了证书固定,MITM 抓不到,直接拒绝省得白等
        assertTrue(isProtected("com.tencent.mm"))
        assertTrue(isProtected("com.eg.android.AlipayGphone"))
        assertTrue(!isProtected("com.example.app"))
    }
}
