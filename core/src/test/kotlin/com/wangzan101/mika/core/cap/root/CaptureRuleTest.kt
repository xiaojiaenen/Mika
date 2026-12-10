package com.wangzan101.mika.core.cap.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 改包规则的纯逻辑:哪些算改请求、哪些算改响应、哪些什么也没改。 */
class CaptureRuleTest {
    @Test fun headerOnlyRuleChangesRequest() {
        val r = RootCaptureRule(setRequestHeaders = mapOf("X-Test" to "1"))
        assertTrue(r.changesRequest)
        assertFalse(r.changesResponse)
    }

    @Test fun responseOnlyRuleChangesResponse() {
        val r = RootCaptureRule(setResponseBody = "x")
        assertFalse(r.changesRequest)
        assertTrue(r.changesResponse)
    }

    @Test fun replacementCountsAsResponseChange() {
        assertTrue(RootCaptureRule(responseReplacements = listOf("a" to "b")).changesResponse)
    }

    @Test fun statusCountsAsResponseChange() {
        assertTrue(RootCaptureRule(setStatus = 500).changesResponse)
    }

    @Test fun failChangesRequest() {
        assertTrue(RootCaptureRule(fail = true).changesRequest)
    }

    @Test fun matchOnlyRuleChangesNothing() {
        val r = RootCaptureRule(urlContains = "/api/")
        assertFalse(r.changesAnything)
    }

    @Test fun describeListsOnlySetFields() {
        val r = RootCaptureRule(urlContains = "/api/", setStatus = 500)
        val json = r.describe()
        assertTrue(json.containsKey("urlContains"))
        assertTrue(json.containsKey("setStatus"))
        assertFalse("没设的字段不该出现", json.containsKey("setRequestBody"))
    }

    @Test fun deletingAHeaderIsNullValue() {
        val r = RootCaptureRule(setRequestHeaders = mapOf("Cookie" to null))
        assertTrue(r.changesRequest)
        assertTrue("值为 null 表示删掉这个头", r.describe()["setRequestHeaders"].toString().contains("null"))
    }
}
