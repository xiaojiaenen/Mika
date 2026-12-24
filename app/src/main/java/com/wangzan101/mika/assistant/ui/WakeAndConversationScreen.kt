package com.wangzan101.mika.assistant.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.wangzan101.mika.R
import com.wangzan101.mika.assistant.PowerKeyTarget
import com.wangzan101.mika.assistant.WakeRouting
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.theme.MikaIcons
import kotlinx.coroutines.launch

/**
 * 设置 › 唤醒与对话:把「怎么叫出 Mika」收在一处——电源键长按交给谁、默认数字助理角色、本地语音唤醒「你好米卡」。
 * 唤醒后都落在同一个助手面板([AssistantSession])或它的兜底浮层,不打开 Mika 主界面。
 */
@Composable
fun WakeAndConversationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf<PowerKeyTarget?>(null) }
    var hookState by remember { mutableStateOf(HookState.Unknown) }
    var rootAllowed by remember { mutableStateOf(false) }
    var writeFailed by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            val root = PhoneServices.of(context).shellManager.root
            rootAllowed = root.commandsAllowed()
            target = WakeRouting.read(context) ?: PowerKeyTarget.BREENO
            hookState = WakeRouting.hookStatus(context)?.let(::hookStateOf) ?: HookState.Unknown
        }
    }
    LaunchedEffect(Unit) { refresh() }

    PageScaffold(stringResource(R.string.wake_page_title), onBack) {
        GroupLabel(stringResource(R.string.wake_power_group))
        Text(
            stringResource(R.string.wake_power_lead),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = com.wangzan101.mika.ui.theme.MikaType.Caption,
            color = com.wangzan101.mika.ui.theme.MikaTheme.colors.ink2,
        )
        GroupCard {
            RadioRow(
                stringResource(R.string.wake_target_breeno),
                selected = target == PowerKeyTarget.BREENO,
                first = true,
                enabled = rootAllowed,
                onClick = { choosePowerTarget(scope, context, PowerKeyTarget.BREENO) { ok -> writeFailed = !ok; refresh() } },
            )
            RadioRow(
                stringResource(R.string.wake_target_mika),
                selected = target == PowerKeyTarget.MIKA,
                enabled = rootAllowed,
                onClick = { choosePowerTarget(scope, context, PowerKeyTarget.MIKA) { ok -> writeFailed = !ok; refresh() } },
            )
            RadioRow(
                stringResource(R.string.wake_target_gemini),
                selected = target == PowerKeyTarget.GEMINI,
                enabled = rootAllowed,
                onClick = { choosePowerTarget(scope, context, PowerKeyTarget.GEMINI) { ok -> writeFailed = !ok; refresh() } },
            )
        }
        when {
            writeFailed || !rootAllowed -> FooterNote(stringResource(R.string.wake_hook_root_needed))
            hookState == HookState.Ready -> FooterNote(stringResource(R.string.wake_hook_ready))
            hookState == HookState.NotInstalled -> FooterNote(stringResource(R.string.wake_hook_missing))
        }

        GroupLabel(stringResource(R.string.wake_assistant_group))
        AssistantRoleRow()

        GroupLabel(stringResource(R.string.wake_voice_group))
        WakeWordToggle()
        FooterNote(stringResource(R.string.wake_panel_note))
        FooterNote(stringResource(R.string.wake_keyguard_note))
    }
}

private enum class HookState { Ready, NotInstalled, Unknown }

private fun hookStateOf(status: String): HookState = when {
    "INSTALLED OK" in status -> HookState.Ready
    "MISSING:" in status || "AMBIGUOUS:" in status || "FAILED hook install" in status -> HookState.NotInstalled
    else -> HookState.Unknown
}

private fun choosePowerTarget(
    scope: kotlinx.coroutines.CoroutineScope,
    context: Context,
    target: PowerKeyTarget,
    done: (Boolean) -> Unit,
) {
    scope.launch { done(WakeRouting.write(context, target)) }
}

/** 唤醒词开关:常驻听麦检测「你好米卡」。默认关,开了才启动麦克风前台服务。主页面和语音包页共用。 */
@Composable
internal fun WakeWordToggle() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(com.wangzan101.mika.voice.kws.KwsSettings.enabled(context)) }
    GroupCard {
        ListRow(
            MikaIcons.Mic,
            stringResource(R.string.kws_toggle_title),
            subtitle = stringResource(R.string.kws_toggle_subtitle),
            trailing = {
                Switch(
                    checked = on,
                    onCheckedChange = { checked ->
                        if (checked && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            // 没麦克风权限时让主页去申请;这里不直接弹,避免和页面权限流重复
                            on = false
                            return@Switch
                        }
                        on = checked
                        com.wangzan101.mika.voice.kws.KwsSettings.setEnabled(context, checked)
                        if (checked) com.wangzan101.mika.voice.kws.KwsService.start(context)
                        else com.wangzan101.mika.voice.kws.KwsService.stop(context)
                    },
                )
            },
        )
    }
}
