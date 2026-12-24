package com.wangzan101.mika.setup

import com.wangzan101.mika.cap.phone.setup.BootRestoreHandler
import com.wangzan101.mika.task.TriggerRuntime
import android.content.Context
import android.content.Intent
import android.app.AlarmManager
import kotlinx.coroutines.launch

/**
 * 开机广播的入口:清单里登记的是这个全名;实现在手机能力里。
 * App 更新后([Intent.ACTION_MY_PACKAGE_REPLACED])和开机一样恢复附属服务,见 [BootRestoreHandler.isRestart]。
 */
class BootRestoreReceiver : BootRestoreHandler() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val restart = isRestart(intent.action)
        if (restart || intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.rearm(context)
        // 换了时区:跟随设备时区的当地时间计划立刻按新时区重算(内部会重新布置闹钟),显式钉了其他时区的不动
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.syncTimeZone(context)
        // 开机或更新后局域网那种电脑连接开着就重新监听(USB 那种不跨重启:换了开机编号,这里已按关着算,上次的连接信息也清掉)
        // 连着崩时不自动拉起(用户打开 Mika 时界面会补上)
        if (restart && !com.wangzan101.mika.diag.CrashGuard.crashLoop) (context.applicationContext as com.wangzan101.mika.MikaApp).mcp.ensureRunning()
        // AI 电话之前设置过:把通话运行时拉起来,内置助手恢复连接后它会自动重做开机后丢掉的那一步。
        // 更新不换开机编号:本次开机已设置好的也要拉起来
        if (restart) {
            val access = com.wangzan101.mika.calls.CallTelecomAccess(context.applicationContext)
            if (access.preparedOnEarlierBoot() || access.ready()) (context.applicationContext as com.wangzan101.mika.MikaApp).calls
        }
        // 开机或用户解锁后,若用户此前选过 Mika 当默认助理,把被系统改回去的角色与语音服务绑定校正回来。
        // 这里用 Application 作用域而不是 goAsync():开机广播里父类已经 goAsync 并会先 finish,
        // 再调一次 goAsync() 拿到的 PendingResult 可能已被置空,延迟 3 秒后 finish() 会崩。
        if (restart || intent.action == Intent.ACTION_USER_UNLOCKED) {
            (context.applicationContext as com.wangzan101.mika.MikaApp).appScope.launch {
                // 等 root 守护进程和语音交互服务都起来再校正,太早写会被系统重置
                kotlinx.coroutines.delay(3_000L)
                runCatching { com.wangzan101.mika.assistant.AssistantRole.ensureByShell(context) }
            }
        }
    }
}
