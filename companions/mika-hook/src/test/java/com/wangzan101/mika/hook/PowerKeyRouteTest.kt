package com.wangzan101.mika.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 电源键路由:判错要么把小布弄坏,要么把用户锁在没助手的状态,所以在 JVM 上钉死。
 */
class PowerKeyRouteTest {

    @Test fun nonWakeMessageAlwaysPassesThrough() {
        // 不是唤醒小布的消息,不管目标是什么都不能被我们拦:别的系统逻辑不能被干扰
        for (t in AssistantTarget.entries) {
            assertEquals(t.name, PowerKeyRoute.Action.PassThrough, PowerKeyRoute.decide(t, isWakeMessage = false))
        }
    }

    @Test fun breenoTargetPassesThroughEvenForWakeMessage() {
        // 目标是小布 = 保持厂商原样:长按还是小布,我们不插手
        assertEquals(PowerKeyRoute.Action.PassThrough,
            PowerKeyRoute.decide(AssistantTarget.BREENO, isWakeMessage = true))
    }

    @Test fun mikaTargetDispatchesToMika() {
        assertEquals(PowerKeyRoute.Action.DispatchMika,
            PowerKeyRoute.decide(AssistantTarget.MIKA, isWakeMessage = true))
    }

    @Test fun geminiTargetDispatchesToGemini() {
        assertEquals(PowerKeyRoute.Action.DispatchGemini,
            PowerKeyRoute.decide(AssistantTarget.GEMINI, isWakeMessage = true))
    }

    @Test fun knownWakeIdIsRecognized() {
        // Movo/Eta 文档里针对 ColorOS 验证过的值
        assertTrue(PowerKeyRoute.isWakeMessage(0x3F3))
        assertFalse(PowerKeyRoute.isWakeMessage(0x123))
    }

    @Test fun candidateListCanBeExtended() {
        // 换 ROM 消息号变了,加一个候选就能认;集合可传入,方便设备探测后扩展
        assertFalse(PowerKeyRoute.isWakeMessage(0x777, setOf(0x3F3)))
        assertTrue(PowerKeyRoute.isWakeMessage(0x777, setOf(0x3F3, 0x777)))
    }

    @Test fun targetParsesFromConfigString() {
        assertEquals(AssistantTarget.MIKA, AssistantTarget.parse("mika"))
        assertEquals(AssistantTarget.MIKA, AssistantTarget.parse("  MIKA  "))
        assertEquals(AssistantTarget.GEMINI, AssistantTarget.parse("gemini"))
        assertEquals(AssistantTarget.BREENO, AssistantTarget.parse("breeno"))
    }

    @Test fun unknownTargetFallsBackToBreeno() {
        // 配置坏了/认不出 → 宁可不管,也不能瞎接管
        assertEquals(AssistantTarget.BREENO, AssistantTarget.parse(""))
        assertEquals(AssistantTarget.BREENO, AssistantTarget.parse(null))
        assertEquals(AssistantTarget.BREENO, AssistantTarget.parse("something-weird"))
    }

    @Test fun wireRoundTrips() {
        for (t in AssistantTarget.entries) {
            assertEquals(t, AssistantTarget.parse(AssistantTarget.wire(t)))
        }
    }
}
