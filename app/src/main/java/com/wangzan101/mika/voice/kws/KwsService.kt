package com.wangzan101.mika.voice.kws

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.wangzan101.mika.ui.MainActivity
import com.wangzan101.mika.enterForeground
import com.wangzan101.mika.assist.MikaVoiceInteractionService
import com.wangzan101.mika.R
import com.wangzan101.mika.voice.PcmRecorder
import com.wangzan101.mika.voice.ondevice.SherpaOnnxBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 本地唤醒词服务:常驻听麦,用 sherpa KeywordSpotter 检测"你好米卡",命中就唤起助手。
 *
 * 全本地推理,不联网、不依赖厂商 ROM 或小布。做成前台服务(麦克风类型)才能后台常驻;
 * 用户开了开关才启动,通知常驻可一键关掉。
 */
class KwsService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())
    private var recorder: PcmRecorder? = null
    private var spotter: SherpaKws? = null
    private var listenJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "stop requested")
            stopSelf()
            return START_NOT_STICKY
        }
        if (spotter != null) return START_STICKY // 已在听

        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "no RECORD_AUDIO permission")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val promoted = enterForeground(
            NOTIFICATION_ID,
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            typeSince = Build.VERSION_CODES.R,
        ) { notification() }
        if (!promoted) {
            Log.w(TAG, "cannot enter foreground")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val pack = KwsAssets.unpack(this)
        if (pack == null) {
            Log.w(TAG, "KWS voice pack not installed")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        spotter = try {
            SherpaKws(pack, minOf(Runtime.getRuntime().availableProcessors(), 4)) { word -> onWake(word) }
        } catch (t: Throwable) {
            Log.w(TAG, "cannot start spotter: ${t.message}")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val rec = PcmRecorder(
            streaming = true,
            unbounded = true,
            chunkMs = 20,
            inputSource = MediaRecorder.AudioSource.VOICE_RECOGNITION,
        )
        recorder = rec
        if (!rec.start()) {
            Log.w(TAG, "recorder start failed")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        listenJob = scope.launch {
            for (chunk in rec.chunks) {
                spotter?.accept(chunk) ?: break
            }
        }
        Log.i(TAG, "listening for wake word")
        return START_STICKY
    }

    /** 命中唤醒词:回主线程唤起助手。showSession 用的是和电源键同一个面板。 */
    private fun onWake(word: String) {
        Log.i(TAG, "wake word detected: $word")
        // 稍延迟唤起,并在 SherpaKws 里对连续命中做冷却(见 wake 回调节流)
        main.postDelayed({ wakeAssistant() }, 300)
    }

    private fun wakeAssistant() {
        val opened = runCatching { MikaVoiceInteractionService.showSession(startListening = true) }.getOrDefault(false)
        if (opened) return
        // 没绑成语音交互服务(用户没设成默认助理)时,退到 ACTION_VOICE_COMMAND 入口
        runCatching {
            startActivity(Intent(this, com.wangzan101.mika.assist.MikaAssistActivity::class.java)
                .setAction(Intent.ACTION_VOICE_COMMAND)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w(TAG, "cannot open assistant from background: ${it.javaClass.simpleName}") }
    }

    private fun notification(): Notification {
        val manager = checkNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.kws_notification_channel), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null); enableVibration(false); setShowBadge(false)
            },
        )
        val open = PendingIntent.getActivity(
            this, NOTIFICATION_ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, NOTIFICATION_ID, Intent(this, KwsService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.kws_notification_ongoing))
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.kws_notification_stop), stop)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        listenJob?.cancel()
        runCatching { spotter?.close() }
        runCatching { recorder?.cancel() }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MikaKws"
        private const val CHANNEL = "mika_kws"
        private const val NOTIFICATION_ID = 90_121
        const val ACTION_STOP = "com.wangzan101.mika.kws.STOP"
        private const val KWS_PACK_ID = "kws-zipformer-zh-mika"

        fun start(context: Context) {
            val i = Intent(context, KwsService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
                else context.startService(i)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, KwsService::class.java).setAction(ACTION_STOP))
            }
        }
    }
}
