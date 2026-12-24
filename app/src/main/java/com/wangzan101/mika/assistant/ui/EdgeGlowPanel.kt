package com.wangzan101.mika.assistant.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.wangzan101.mika.R
import com.wangzan101.mika.assistant.AssistantUi
import com.wangzan101.mika.capsule.CapsuleTalk
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.HoldToTalk
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.cos
import kotlin.math.sin

/** 浮层上的两个识屏动作:和主流助手的「总结屏幕 / 问屏」芯片对齐。 */
enum class EdgeQuickAction {
    SummarizeScreen,
    AskScreen,
}

/** 悬浮在系统之上的唤醒面板:边缘流光描边 + 底部动作胶囊 + 彩色波形主胶囊,不遮挡当前页面。 */
@Composable
internal fun EdgeGlowPanel(
    ui: AssistantUi,
    talk: CapsuleTalk,
    onQuickAction: (EdgeQuickAction) -> Unit,
    onSend: () -> Unit,
    onDismiss: () -> Unit,
    onMicTap: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onOpenMika: () -> Unit,
) {
    val c = MikaTheme.colors
    val reduceMotion = MikaTheme.reduceMotion
    val none = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val state by talk.hold.state.collectAsState()
    val enter = remember { Animatable(if (reduceMotion) 1f else 0f) }
    val phaseRaw = rememberInfiniteTransition(label = "edge-glow").animateFloat(
        0f, 1f, infiniteRepeatable(tween(7200), RepeatMode.Restart), label = "edge-glow",
    ).value
    val phase = if (reduceMotion) 0.18f else phaseRaw
    var dragY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        if (!reduceMotion) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            enter.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 420f, visibilityThreshold = 0.001f))
        }
    }

    // 玻璃深色胶囊在任何壁纸/应用上都清晰;边框光带贴着屏幕四周流动,中间留给用户当前页面
    val capsule = Color(0xE6212125)
    val capsuleEdge = Color.White.copy(alpha = 0.12f)
    val onCapsule = Color.White
    val capsuleMuted = Color.White.copy(alpha = 0.62f)
    val chipShape = RoundedCornerShape(20.dp)
    val mainShape = RoundedCornerShape(28.dp)

    Box(
        Modifier.fillMaxSize()
            .clickable(interactionSource = none, indication = null, onClick = onDismiss)
            .drawBehind {
                drawRect(Color.Black.copy(alpha = 0.10f * enter.value))
            },
    ) {
        EdgeGlow(phase, enter.value)

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .imePadding().navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .graphicsLayer {
                    alpha = enter.value
                    translationY = (1f - enter.value) * 44f + dragY
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ui.note?.let { note ->
                Text(
                    note,
                    style = MikaType.Caption,
                    color = if (ui.noteOpensMika) Color(0xFFFFB472) else capsuleMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (ui.noteOpensMika) Modifier.clickable(onClick = onOpenMika) else Modifier,
                )
            }

            val listening = state is HoldToTalk.State.Listening
            val liveText = (state as? HoldToTalk.State.Listening)?.let { (it.stable + it.tail).trim() }.orEmpty()
            when {
                ui.draft.isNotEmpty() -> {
                    Row(
                        Modifier.fillMaxWidth().clip(chipShape).background(capsule).border(0.5.dp, capsuleEdge, chipShape)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            ui.draft, { ui.draft = it },
                            textStyle = MikaType.Body.copy(color = onCapsule),
                            cursorBrush = SolidColor(Color(0xFF35C9FF)),
                            maxLines = 3,
                            modifier = Modifier.weight(1f).heightIn(min = 22.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier.size(30.dp).clip(CircleShape).background(Color(0xFF35C9FF))
                                .clickable(onClick = onSend),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(MikaIcons.Up, stringResource(R.string.chat_send), tint = Color.White, modifier = Modifier.size(17.dp))
                        }
                    }
                }
                liveText.isNotEmpty() -> Text(
                    liveText, style = MikaType.Body, color = onCapsule, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                )
                else -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionChip(MikaIcons.Doc, stringResource(R.string.wake_quick_summarize), capsule, capsuleEdge, chipShape) {
                        onQuickAction(EdgeQuickAction.SummarizeScreen)
                    }
                    ActionChip(MikaIcons.Screens, stringResource(R.string.wake_quick_ask_screen), capsule, capsuleEdge, chipShape) {
                        onQuickAction(EdgeQuickAction.AskScreen)
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().clip(mainShape).background(capsule).border(0.5.dp, capsuleEdge, mainShape)
                    .clickable(interactionSource = none, indication = null, onClick = onMicTap)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ColorfulWave(state, reduceMotion)
                Spacer(Modifier.width(12.dp))
                Text(
                    when (state) {
                        is HoldToTalk.State.Listening -> stringResource(R.string.voice_listening) + "…"
                        HoldToTalk.State.Converting -> stringResource(R.string.voice_converting)
                        else -> stringResource(R.string.assistant_hint)
                    },
                    style = MikaType.Body, color = onCapsule, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (listening) {
                    Icon(
                        MikaIcons.Close, stringResource(R.string.cancel), tint = capsuleMuted,
                        modifier = Modifier.size(20.dp).clickable(onClick = onDismiss),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Icon(
                    MikaIcons.Screens, stringResource(R.string.wake_quick_ask_screen), tint = capsuleMuted,
                    modifier = Modifier.size(20.dp).clickable(onClick = { onQuickAction(EdgeQuickAction.AskScreen) }),
                )
                Spacer(Modifier.width(12.dp))
                EdgeMicButton(onMicTap, onHoldStart, onHoldEnd, onCapsule)
            }
        }
    }
}

/** 屏幕四周的彩色流光描边:橙红→青绿→蓝→橙缓慢绕边流动,多层叠出柔和外发光。 */
@Composable
private fun EdgeGlow(phase: Float, alpha: Float) {
    val angle = phase * (Math.PI * 2f).toFloat()
    val dx = cos(angle) * 0.65f
    val dy = sin(angle) * 0.65f
    val palette = listOf(
        Color(0xFFFF7A2F), // 暖橙
        Color(0xFF28E3B2), // 青绿
        Color(0xFF2E9BFF), // 天蓝
        Color(0xFFFFB43D), // 琥珀
        Color(0xFFFF5A6E), // 珊瑚
        Color(0xFFFF7A2F),
    )
    Canvas(
        Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha },
    ) {
        val layers = listOf(
            34.dp.toPx() to 0.20f,
            16.dp.toPx() to 0.34f,
            7.dp.toPx() to 0.58f,
            3.dp.toPx() to 1.0f,
        )
        layers.forEach { (width, opacity) ->
            val inset = 8.dp.toPx() + width / 2f
            val cx = size.width / 2f
            val cy = size.height / 2f
            val span = maxOf(size.width, size.height) * 0.72f
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = palette.map { it.copy(alpha = it.alpha * opacity) },
                    start = Offset(cx - dx * span, cy - dy * span),
                    end = Offset(cx + dx * span, cy + dy * span),
                ),
                topLeft = Offset(inset, inset),
                size = androidx.compose.ui.geometry.Size(size.width - 2f * inset, size.height - 2f * inset),
                cornerRadius = CornerRadius(34.dp.toPx()),
                style = Stroke(width = width, cap = StrokeCap.Round),
            )
        }
    }
}

/** 四根彩色竖条:安静时轻起伏,聆听时随真实麦克风电平跳动。 */
@Composable
private fun ColorfulWave(state: HoldToTalk.State, reduceMotion: Boolean) {
    val colors = listOf(
        Color(0xFFFF5A3C), Color(0xFFFFC53D), Color(0xFF2FD39B), Color(0xFF3B8CFF),
    )
    val level = when (state) {
        is HoldToTalk.State.Listening -> state.level.coerceIn(0f, 1f)
        HoldToTalk.State.Converting -> 0.25f
        else -> 0f
    }
    val wave = rememberInfiniteTransition(label = "edge-wave").animateFloat(
        0f, 1f, infiniteRepeatable(tween(560), RepeatMode.Reverse), label = "edge-wave",
    ).value
    val motion = if (reduceMotion) 0.5f else wave
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        colors.forEachIndexed { i, color ->
            val offset = sin((motion + i * 0.23f) * Math.PI.toFloat()).let { (it + 1f) / 2f }
            val height = lerp(10f, 24f, level * (0.45f + 0.55f * offset) + (if (level == 0f) 0.12f * offset else 0f))
            Box(
                Modifier.size(width = 3.dp, height = height.dp).clip(CircleShape).background(color),
            )
        }
    }
}

@Composable
private fun ActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    background: Color,
    edge: Color,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    Row(
        Modifier.clip(shape).background(background).border(0.5.dp, edge, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = Color.White.copy(alpha = 0.78f), modifier = Modifier.size(15.dp))
        Text(label, style = MikaType.Caption, color = Color.White)
    }
}

/** 主胶囊右侧话筒:点一下开始/结束听写,按住说话松开发送。 */
@Composable
private fun EdgeMicButton(
    onTap: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    activeTint: Color,
) {
    val desc = stringResource(R.string.assistant_mic)
    Box(
        Modifier.size(30.dp)
            .semantics { contentDescription = desc }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val tapped = withTimeoutOrNull(300L) { waitForUpOrCancellation() != null }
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
        Icon(MikaIcons.Mic, null, tint = activeTint, modifier = Modifier.size(20.dp))
    }
}
