package com.wangzan101.mika.assistant

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.wangzan101.mika.cap.phone.PhoneServices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Mika 是不是安卓的默认数字助理(系统里的「助理」角色),和去哪里设。这个角色普通 App 不能自己申请,
 * 只能由用户在系统设置里选;内置助手(shell 身份)连着时可以替用户一步设好,和用户在设置里选是同一个系统命令。
 *
 * 用户明确选过 Mika 之后([optedIn]),系统升级或 ROM 自己把角色改回去时,开机/解锁/回到设置页都会异步校正回来。
 * 没选过就绝不擅自改系统设置。
 */
object AssistantRole {
    private const val PREFS = "mika_assistant_role"
    private const val KEY_OPTED_IN = "opted_in"
    private const val COOLDOWN_MS = 15_000L

    private val syncLock = Any()
    /** 同一时刻最多一次校正在跑;期间来的新请求只置 rerun,跑完再补一次(latest-wins)。 */
    private var syncing = false
    private var rerun = false
    private var lastAttemptMs = 0L

    fun held(context: Context): Boolean = runCatching {
        context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }.getOrDefault(false)

    /** 用户是否明确选过 Mika 当默认助理(在设置页点过一键设置,或在系统设置里选过)。 */
    fun optedIn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_OPTED_IN, false)

    fun markOptedIn(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_OPTED_IN, true).apply()
    }

    /**
     * 系统里选默认数字助理的那一页:先「辅助与语音输入」,没有就「默认应用」,都没有打开设置首页。
     * 各家把这一项放的位置不同,能打开哪一页就打开哪一页。
     */
    fun settingsIntent(context: Context): Intent = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)
        .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        .first { it.resolveActivity(context.packageManager) != null || it.action == Settings.ACTION_SETTINGS }

    fun command(packageName: String) = "cmd role add-role-holder ${RoleManager.ROLE_ASSISTANT} $packageName"

    /** 系统语音交互服务的绑定项:只有绑上它,电源键才走系统助手窗口,而不是被小窗模块接管的普通 Activity。 */
    private const val VOICE_INTERACTION_SERVICE = "voice_interaction_service"

    fun voiceInteractionComponent(context: Context) = "${context.packageName}/.assist.MikaVoiceInteractionService"

    /** 系统是否已经把语音交互服务交给 Mika。 */
    fun voiceInteractionBound(context: Context): Boolean = runCatching {
        Settings.Secure.getString(context.contentResolver, VOICE_INTERACTION_SERVICE)
    }.getOrNull()?.startsWith(context.packageName) == true

    /** 经内置助手设成默认数字助理;返回角色和语音交互服务都设好了没有。 */
    suspend fun setByShell(context: Context): Boolean {
        val runner = PhoneServices.of(context).shellManager.commandRunner
        runCatching { runner.exec(command(context.packageName)) }
        runCatching { runner.exec("settings put secure $VOICE_INTERACTION_SERVICE ${voiceInteractionComponent(context)}") }
        val ok = held(context) && voiceInteractionBound(context)
        if (ok) markOptedIn(context)
        return ok
    }

    /**
     * 用户已经选过 Mika 时,角色或语音交互服务若被系统改回去就校正一次。
     * 带冷却、并发合并,失败不影响调用方;返回当前是否已持有角色。
     */
    suspend fun ensureByShell(context: Context): Boolean {
        if (held(context) && voiceInteractionBound(context)) return true
        // 系统里已经把助理角色给了 Mika(哪怕是在系统设置里手动选的、本地没记 optedIn),
        // 也应该把语音交互服务绑定补回来,否则开机后电源键会退化成会被小窗模块接管的 Activity
        if (!optedIn(context) && !held(context)) return false
        val now = System.currentTimeMillis()
        val shouldRun = synchronized(syncLock) {
            if (syncing) {
                rerun = true
                false
            } else if (now - lastAttemptMs < COOLDOWN_MS) {
                false
            } else {
                syncing = true
                lastAttemptMs = now
                true
            }
        }
        if (!shouldRun) return false
        try {
            var ok = withContext(Dispatchers.IO) { setByShell(context) }
            while (true) {
                val again = synchronized(syncLock) {
                    if (rerun) {
                        rerun = false
                        lastAttemptMs = System.currentTimeMillis()
                        true
                    } else {
                        syncing = false
                        false
                    }
                }
                if (!again) return ok
                ok = withContext(Dispatchers.IO) { setByShell(context) } || ok
            }
        } catch (t: Throwable) {
            synchronized(syncLock) { syncing = false; rerun = false }
            android.util.Log.w("AssistantRole", "role sync failed", t)
            return false
        }
    }
}
