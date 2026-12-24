package com.wangzan101.mika.assist

import android.app.Activity
import android.os.Bundle

/**
 * 系统按 `ACTION_ASSIST` / `VOICE_COMMAND` 找助手界面时落到这里(电源键、助手键、蓝牙耳机按键,以及不把语音交互服务交给 Mika、
 * 只按 Activity 启动助手的系统)。Mika 正被系统绑着当语音交互服务时开和长按电源键同一个助手面板,
 * 否则开 [WakeOverlayActivity] 画同一个面板——唤醒绝不直接进 Mika 主界面。清单里登记的全名不能改。
 */
class MikaAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!showSessionWithRetry(startListening = true)) {
            // 和主流 OS 一致:长按电源键直接开听,点一下停听后可以打字
            WakeOverlayActivity.start(this, startListening = true)
        }
        finish()
    }

    /** 刚安装/冷启动时语音交互服务可能还在 onReady,短等几轮,避免退化成会被小窗模块接管的普通 Activity。 */
    private fun showSessionWithRetry(startListening: Boolean): Boolean {
        repeat(4) { i ->
            if (MikaVoiceInteractionService.showSession(startListening)) return true
            if (i < 3) runCatching { Thread.sleep(120) }
        }
        return false
    }
}
