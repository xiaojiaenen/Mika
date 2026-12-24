package com.wangzan101.mika.assist

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.assistant.AssistantUi
import com.wangzan101.mika.assistant.ui.EdgeGlowPanel
import com.wangzan101.mika.assistant.ui.EdgeQuickAction
import com.wangzan101.mika.capsule.CapsuleTalk
import com.wangzan101.mika.capsule.CapsuleVoice
import com.wangzan101.mika.capsule.handIn
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.MainActivity
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.ui.VoiceCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 没把 Mika 设成默认数字助理时,电源键 / 唤醒词的兜底落点。
 *
 * 只画和 [com.wangzan101.mika.assistant.AssistantSession] 同一个助手面板,不打开 Mika 主界面;
 * 用户说一句或打一行字,走和胶囊同一条 [CapsuleVoice.Drop.Send] 派单链路,发完就收起。
 * 面板上点错误提示去开权限才由用户主动进入主界面。
 */
class WakeOverlayActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ui = AssistantUi().apply { reset(collecting = false) }
    private val app get() = applicationContext as MikaApp
    private var tapMode = false
    private lateinit var talk: CapsuleTalk

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startListening = intent?.getBooleanExtra(EXTRA_START_LISTENING, false) == true
        // 包围式边缘流光:不压暗、不盖住当前页面,和「打开 Mika 主界面」彻底区分开
        window.setDimAmount(0f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.setBackgroundBlurRadius(12)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // 状态栏透明、内容铺到屏幕四边:边缘流光不被状态栏黑边截断
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        talk = CapsuleTalk(this, { app.voice }, scope, ::spoken)
        setContent {
            MikaTheme(reduceMotion = animationsOff(this)) {
                EdgeGlowPanel(
                    ui, talk,
                    onQuickAction = { action ->
                        when (action) {
                            EdgeQuickAction.SummarizeScreen -> send("总结当前屏幕")
                            EdgeQuickAction.AskScreen -> begin(byTouch = false)
                        }
                    },
                    onSend = { send(null) },
                    onDismiss = ::finish,
                    onMicTap = ::micTap,
                    onHoldStart = { begin(byTouch = true) },
                    onHoldEnd = { talk.finish(CapsuleVoice.Drop.Send) },
                    onOpenMika = ::openMika,
                )
            }
        }
        if (startListening) scope.launch {
            delay(200)
            begin(byTouch = false)
        }
    }

    private fun send(spoken: String?) {
        val words = (spoken ?: ui.draft).trim()
        if (words.isEmpty()) return
        val ok = app.capsule.handIn(null, words) { kind ->
            Toast.makeText(this, CapsuleVoice.sent(kind, words), Toast.LENGTH_SHORT).show()
        }
        if (ok) finish()
    }

    private fun micTap() {
        if (talk.active && !talk.released) {
            talk.finish(CapsuleVoice.Drop.Edit)
            return
        }
        begin(byTouch = false)
        tapMode = true
    }

    private fun begin(byTouch: Boolean) {
        tapMode = false
        ui.note = null
        when (talk.begin("", byTouch)) {
            CapsuleTalk.Begin.Started -> Unit
            CapsuleTalk.Begin.NoPermission -> note(tr(R.string.capsule_voice_need_mic), opensMika = true)
            is CapsuleTalk.Begin.Unavailable -> note(tr(R.string.capsule_voice_not_ready), opensMika = true)
        }
    }

    private fun spoken(drop: CapsuleVoice.Drop, state: HoldToTalk.State) {
        val tapped = tapMode
        tapMode = false
        when (state) {
            is HoldToTalk.State.Done -> {
                val text = HoldToTalk.join(ui.draft.trim(), state.text)
                if (tapped || drop == CapsuleVoice.Drop.Edit) ui.draft = text else send(text)
            }
            is HoldToTalk.State.Problem -> when (val why = state.why) {
                null -> note(VoiceCopy.NO_MATCH, opensMika = false)
                SpeechFailure.NoPermission -> note(tr(R.string.capsule_voice_need_mic), opensMika = true)
                is SpeechFailure.ServiceNoPermission -> note(tr(R.string.capsule_voice_service_need_mic), opensMika = true)
                is SpeechFailure.Unavailable -> note(tr(R.string.capsule_voice_not_ready), opensMika = true)
                else -> note(VoiceCopy.failure(why), opensMika = false)
            }
            else -> Unit
        }
    }

    private fun note(text: String, opensMika: Boolean) {
        ui.note = text
        ui.noteOpensMika = opensMika
    }

    private fun openMika() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            runCatching { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        finish()
    }

    override fun onDestroy() {
        talk.abort()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** 唤醒词叫起来时为 true:面板一显示就自动开听。 */
        const val EXTRA_START_LISTENING = "mika.wake_overlay.start_listening"

        fun start(context: android.content.Context, startListening: Boolean = false) {
            runCatching {
                context.startActivity(
                    Intent(context, WakeOverlayActivity::class.java)
                        .setAction(Intent.ACTION_VOICE_COMMAND)
                        .putExtra(EXTRA_START_LISTENING, startListening)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                )
            }
        }
    }
}
