package com.wangzan101.mika.assistant.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.assistant.AssistantUi
import com.wangzan101.mika.capsule.CapsuleTalk
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.HoldToTalk

/** 按住话筒这么久才算按住说话;更短的是点一下(开始 / 结束听写)。 */
private const val HOLD_MS = 300L

/** 流光扫过顶边多久;下滑多少像素算收起。 */
private const val SWEEP_MS = 620
private const val DISMISS_DRAG_PX = 56f

/**
 * 默认数字助理的面板:铺在系统给助手的窗口底部,点上面空白处或把顶部小横条往下拉收起。
 * 出场时面板自下而上弹起、顶边扫过一道主题色流光,语音球在安静/聆听/整理三态之间变形;
 * 上面一行是这一屏(缩略图、App 名,可以不附;防截屏的页面只说截不到;禁止名单里的 App 先问放不放行),
 * 中间是在听的字和提示,底下输入框、话筒、发送。系统关了动画时全部直接到位。
 */
@Composable
internal fun AssistantPanel(
    ui: AssistantUi,
    talk: CapsuleTalk,
    onSend: () -> Unit,
    onDismiss: () -> Unit,
    onMicTap: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onShareChoice: (Int) -> Unit,
    onOpenMika: () -> Unit,
) {
    val colors = MikaTheme.colors
    val reduceMotion = MikaTheme.reduceMotion
    val none = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val enter = remember { Animatable(if (reduceMotion) 1f else 0f) }
    val sweep = remember { Animatable(if (reduceMotion) 1f else 0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        if (!reduceMotion) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            enter.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 420f, visibilityThreshold = 0.001f))
            sweep.animateTo(1f, tween(SWEEP_MS, easing = MikaMotion.Decelerate))
        }
    }

    val panelShape = RoundedCornerShape(28.dp)
    Box(
        Modifier.fillMaxSize()
            // 底层柔光 + 遮罩一起淡入:光从下方升起,暗示「AI 已介入、能看见这一屏」
            .drawBehind {
                drawRect(Color.Black.copy(alpha = 0.34f * enter.value))
                drawRect(
                    Brush.radialGradient(
                        listOf(colors.accent.copy(alpha = 0.13f * enter.value), Color.Transparent),
                        center = Offset(size.width / 2f, size.height * 0.95f),
                        radius = size.width * 0.85f,
                    ),
                )
            }
            .clickable(interactionSource = none, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(10.dp)
                .graphicsLayer {
                    alpha = enter.value
                    translationY = (1f - enter.value) * 36f + dragY
                    val s = 0.96f + 0.04f * enter.value
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin(0.5f, 1f)
                }
                .clip(panelShape)
                .background(colors.glass)
                .drawBehind {
                    // 顶部镜面高光,和全 app 的玻璃面同一套质感
                    drawRect(
                        Brush.radialGradient(
                            listOf(Color.White.copy(alpha = if (colors.isDark) 0.10f else 0.55f), Color.Transparent),
                            center = Offset(size.width * 0.28f, -size.height * 0.08f),
                            radius = maxOf(size.width * 0.6f, size.height),
                        ),
                    )
                    // 启动时沿顶边扫过一道主题色流光,扫完即隐,不常驻干扰
                    if (sweep.value < 1f) {
                        val w = size.width * 0.44f
                        val left = size.width * (-0.22f + 1.44f * sweep.value)
                        drawRect(
                            Brush.linearGradient(
                                listOf(Color.Transparent, colors.accent.copy(alpha = 0.85f), Color.Transparent),
                                start = Offset(left, 0f),
                                end = Offset(left + w, 0f),
                            ),
                            topLeft = Offset(left, 0f),
                            size = androidx.compose.ui.geometry.Size(w, 2.5.dp.toPx()),
                        )
                    }
                }
                .border(0.5.dp, colors.glassEdge, panelShape)
                .clickable(interactionSource = none, indication = null) {}
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("assistant-panel"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 顶部小横条:下拉收起(和主流助手浮层一致),右边是关闭
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f).padding(vertical = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        Modifier.size(width = 44.dp, height = 24.dp)
                            .pointerInput(onDismiss) {
                                detectVerticalDragGestures(
                                    onDragEnd = { if (dragY > DISMISS_DRAG_PX) onDismiss() else dragY = 0f },
                                    onDragCancel = { dragY = 0f },
                                ) { _, dy -> dragY = (dragY + dy).coerceAtLeast(0f) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(width = 32.dp, height = 4.dp)
                                .clip(CircleShape).background(colors.ink3.copy(alpha = 0.45f)),
                        )
                    }
                }
                Icon(
                    MikaIcons.Close, stringResource(R.string.cancel), tint = colors.ink3,
                    modifier = Modifier.size(22.dp).clickable(onClick = onDismiss),
                )
            }
            VoiceStage(ui, talk, onOpenMika)
            ScreenRow(ui, onShareChoice)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.weight(1f).clip(MikaShapes.Chip).background(colors.fill)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    if (ui.draft.isEmpty()) Text(stringResource(R.string.assistant_hint), style = MikaType.Body, color = colors.ink3)
                    BasicTextField(
                        ui.draft, { ui.draft = it },
                        textStyle = MikaType.Body.copy(color = colors.ink),
                        cursorBrush = SolidColor(colors.accent),
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 22.dp).testTag("assistant-input"),
                    )
                }
                MicButton(talk, onMicTap, onHoldStart, onHoldEnd)
                val canSend = ui.draft.isNotBlank() || (ui.screen != null && ui.attach && ui.shareBlocked == null) || ui.collecting
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(if (canSend) colors.accent else colors.fill)
                        .clickable(enabled = canSend, onClick = onSend).testTag("assistant-send"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(MikaIcons.Up, stringResource(R.string.chat_send), tint = if (canSend) colors.onAccent else colors.ink3, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** 语音球 + 状态与转写:安静时是一句问候,聆听时实时显示听见的字,出错时在球旁给一句可点的提示。 */
@Composable
private fun VoiceStage(ui: AssistantUi, talk: CapsuleTalk, onOpenMika: () -> Unit) {
    val colors = MikaTheme.colors
    val state by talk.hold.state.collectAsState()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        WakeOrb(state, Modifier.size(76.dp))
        Column(Modifier.weight(1f)) {
            val status = when (state) {
                is HoldToTalk.State.Listening -> stringResource(R.string.voice_listening) + "…"
                HoldToTalk.State.Converting -> stringResource(R.string.voice_converting)
                else -> stringResource(R.string.app_name)
            }
            Text(status, style = MikaType.Label, color = colors.accent, maxLines = 1)
            Spacer(Modifier.height(3.dp))
            val current = state
            when (current) {
                is HoldToTalk.State.Listening -> Text(
                    (current.stable + current.tail).ifBlank { stringResource(R.string.assistant_hint) },
                    style = MikaType.Body, color = colors.ink, maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
                HoldToTalk.State.Converting -> Text(
                    stringResource(R.string.voice_converting), style = MikaType.Caption, color = colors.ink3,
                )
                else -> ui.note?.let {
                    Text(
                        it, style = MikaType.Caption, color = colors.warn,
                        modifier = if (ui.noteOpensMika) Modifier.clickable(onClick = onOpenMika) else Modifier,
                    )
                } ?: Text(stringResource(R.string.assistant_hint), style = MikaType.Caption, color = colors.ink3)
            }
        }
    }
}

@Composable
private fun ScreenRow(ui: AssistantUi, onShareChoice: (Int) -> Unit) {
    val colors = MikaTheme.colors
    if (ui.collecting) {
        Text(stringResource(R.string.assistant_screen_reading), style = MikaType.Caption, color = colors.ink3)
        return
    }
    val screen = ui.screen ?: return
    val app = screen.shot.screen.app
    ui.shareBlocked?.let { (_, label) ->
        Text(stringResource(R.string.assistant_share_blocked, label), style = MikaType.Caption, color = colors.ink2)
        Row {
            TextButton({ onShareChoice(1) }) { Text(stringResource(R.string.appaccess_share_allow)) }
            TextButton({ onShareChoice(2) }) { Text(stringResource(R.string.appaccess_share_unblock)) }
        }
        return
    }
    if (screen.shot.screen.blocked) {
        Text(stringResource(R.string.assistant_screen_blocked, app), style = MikaType.Caption, color = colors.ink3)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        screen.thumb?.let {
            Image(
                it, null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 36.dp, height = 64.dp).clip(MikaShapes.Micro)
                    .background(colors.fill),
                alpha = if (ui.attach) 1f else 0.35f,
            )
            Spacer(Modifier.width(10.dp))
        }
        Text(
            stringResource(if (ui.attach) R.string.assistant_screen_of else R.string.assistant_screen_dropped, app),
            style = MikaType.Caption, color = if (ui.attach) colors.ink2 else colors.ink3,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        TextButton({ ui.attach = !ui.attach }) {
            Text(stringResource(if (ui.attach) R.string.assistant_screen_remove else R.string.assistant_screen_add))
        }
    }
}

/** 话筒:按住说话、松开发出;点一下开始听写、再点一下结束(字进输入框)。 */
@Composable
private fun MicButton(talk: CapsuleTalk, onTap: () -> Unit, onHoldStart: () -> Unit, onHoldEnd: () -> Unit) {
    val colors = MikaTheme.colors
    val listening = talk.active && !talk.released
    val pulseRaw = rememberInfiniteTransition(label = "mic-pulse").animateFloat(
        1f, 1.08f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "mic-pulse",
    ).value
    val pulse = if (listening && !MikaTheme.reduceMotion) pulseRaw else 1f
    val desc = stringResource(R.string.assistant_mic)
    Box(
        Modifier.size(40.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }
            .clip(CircleShape).background(if (listening) colors.accent else colors.fill)
            .semantics { contentDescription = desc }
            .testTag("assistant-mic")
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    // null:按满了还没松开;true:点了一下;false:手势被别处收走
                    val tapped = withTimeoutOrNull(HOLD_MS) { waitForUpOrCancellation() != null }
                    if (tapped != null) {
                        if (tapped) onTap()
                        return@awaitEachGesture
                    }
                    onHoldStart()
                    do {
                        val e = awaitPointerEvent()
                    } while (e.changes.any { it.pressed })
                    onHoldEnd()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(MikaIcons.Mic, null, tint = if (listening) colors.onAccent else colors.ink2, modifier = Modifier.size(20.dp))
    }
}
