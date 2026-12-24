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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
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
        0f, 1f, infiniteRepeatable(tween(9000), RepeatMode.Restart), label = "edge-glow",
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

/**
 * 屏幕四周的液态光:不是等宽描边,而是若干团发光液体沿边缘缓慢游动、互相推挤融合,
 * 配合一条粗细不断变化的蜿蜒液丝和柔光漫射,呈现「有表面张力的流动光带」。
 */
@Composable
private fun EdgeGlow(phase: Float, alpha: Float) {
    val time = phase * (Math.PI * 2f).toFloat()
    val palette = listOf(
        Color(0xFFFF7B54), // 珊瑚橙
        Color(0xFFFFB96B), // 暖杏
        Color(0xFF5EE2C4), // 薄荷青
        Color(0xFF6AA9FF), // 柔蓝
        Color(0xFFFF7EA8), // 粉珊瑚
    )
    Canvas(
        Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha },
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val unit = 1.dp.toPx()
        val track = EdgeTrack(size.width, size.height, inset = 9.dp.toPx(), corner = 44.dp.toPx())
        val flowing = flowPalette(palette, phase)

        // 1) 大面液池:极淡的大半径柔光沿边缘缓慢漫,让整片边缘像被彩色液体浸润
        for (i in 0 until 5) {
            val seed = i * 2.13f
            val t = ((phase * (0.34f + 0.07f * i) + i / 5f) % 1f + 1f) % 1f
            val (p, _, n) = track.at(t)
            val breath = (sin(time * 0.7f + seed) + 1f) / 2f
            val radius = lerp(160.dp.toPx(), 250.dp.toPx(), breath)
            val center = p + n * lerp(-28.dp.toPx(), -62.dp.toPx(), breath)
            val color = flowing[(i * 3) % flowing.size]
            drawCircle(
                center = center,
                radius = radius,
                brush = Brush.radialGradient(
                    colors = listOf(
                        color.copy(alpha = 0.20f),
                        color.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius,
                ),
                blendMode = BlendMode.Screen,
            )
        }

        // 2) 柔光液滴:沿轨道以不同速度流动、半径呼吸,一部分向屏内鼓起,靠近时自然融合
        val blobs = 12
        for (i in 0 until blobs) {
            val seed = i * 1.618f
            val speed = 0.55f + 0.14f * (i % 4)
            val t = ((phase * speed + i / blobs.toFloat()) % 1f + 1f) % 1f
            val (p, _, n) = track.at(t)
            val sway = wobble(t, time) * unit
            val breath = 0.55f * (sin(time * 0.9f + seed) + 1f) / 2f +
                0.45f * (sin(time * 1.7f + seed * 2.1f) + 1f) / 2f
            val radius = lerp(42.dp.toPx(), 128.dp.toPx(), breath)
            // 每隔几团往屏内渗一点,像液体被表面张力拉出圆润的鼓包
            val inward = if (i % 3 == 0) -lerp(10.dp.toPx(), 28.dp.toPx(), breath) else 2.dp.toPx()
            val center = p + n * (sway + inward + 4.dp.toPx() * sin(time * 1.2f + seed))
            val color = flowing[(i * 2) % flowing.size]
            drawCircle(
                center = center,
                radius = radius,
                brush = Brush.radialGradient(
                    colors = listOf(
                        color.copy(alpha = 0.46f),
                        color.copy(alpha = 0.21f),
                        color.copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius,
                ),
                blendMode = BlendMode.Screen,
            )
        }

        // 2) 粗细起伏的液丝:宽度由互素频率叠加,有的地方鼓成液滴、有的地方收成细丝
        val samples = 220
        fun ribbonPath(scale: Float): Path {
            val outer = ArrayList<Offset>(samples + 1)
            val inner = ArrayList<Offset>(samples + 1)
            for (i in 0..samples) {
                val t = i / samples.toFloat()
                val (p, _, n) = track.at(t)
                val width = liquidWidth(t, time) * unit * scale
                val base = p + n * (wobble(t, time) * unit)
                outer += base + n * (width / 2f)
                inner += base - n * (width / 2f)
            }
            return Path().apply {
                outer.forEachIndexed { i, pt -> if (i == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y) }
                for (i in inner.size - 1 downTo 0) lineTo(inner[i].x, inner[i].y)
                close()
            }
        }

        fun glowBrush(alpha: Float) = Brush.sweepGradient(
            colors = flowing.map { it.copy(alpha = alpha) },
            center = Offset(cx, cy),
        )
        // 外漫射 → 中层 → 亮核,像光渗在磨砂玻璃里
        drawPath(ribbonPath(4.6f), glowBrush(0.12f), blendMode = BlendMode.Screen)
        drawPath(ribbonPath(2.1f), glowBrush(0.28f), blendMode = BlendMode.Screen)
        drawPath(ribbonPath(1.0f), glowBrush(0.74f), blendMode = BlendMode.Screen)

        // 3) 液滴顶端的高光反光,让光带看起来湿润、有体积
        for (i in 0 until 6) {
            val t = ((phase * 0.8f + i / 6f + 0.07f) % 1f + 1f) % 1f
            val (p, _, n) = track.at(t)
            val base = p + n * (wobble(t, time) * unit)
            val r = liquidWidth(t, time) * unit * 0.42f
            drawCircle(
                center = base - n * (r * 0.25f),
                radius = r.coerceAtLeast(1.5f),
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.12f), Color.Transparent),
                    center = base,
                    radius = r.coerceAtLeast(1.5f),
                ),
                blendMode = BlendMode.Screen,
            )
        }
    }
}

/** 液丝沿法线的蜿蜒幅度(dp):两组互素频率错开,避免周期性波浪感。 */
private fun wobble(t: Float, time: Float): Float {
    val tau = (Math.PI * 2f).toFloat()
    return 8f * (
        0.62f * sin(t * tau * 2f + time * 0.85f) +
            0.38f * sin(t * tau * 5f - time * 1.35f + 0.9f)
        )
}

/** 液丝宽度(dp):有细颈也有鼓包,随时间缓慢变形而不是固定粗细。 */
private fun liquidWidth(t: Float, time: Float): Float {
    val tau = (Math.PI * 2f).toFloat()
    val a = sin(t * tau * 3f + time * 0.95f)
    val b = sin(t * tau * 7f - time * 1.55f + 1.4f)
    val c = sin(t * tau * 13f + time * 2.1f + 2.7f)
    val bulge = (0.55f * a + 0.30f * b + 0.15f * c + 1f) / 2f
    return 1.0f + 9.5f * bulge.pow(1.9f)
}

/** 调色板沿周向循环平移并插值,让颜色像光一样绕着边框走。 */
private fun flowPalette(palette: List<Color>, phase: Float): List<Color> {
    val n = palette.size
    val shift = ((phase * n) % n + n) % n
    val i = shift.toInt()
    val f = shift - i
    return (0..n).map { k -> lerp(palette[(k + i) % n], palette[(k + i + 1) % n], f) }
}

/** 沿屏幕圆角矩形边缘按弧长匀速采样,提供位置和朝外的法线。 */
private class EdgeTrack(w: Float, h: Float, inset: Float, corner: Float) {
    private sealed interface Seg {
        val len: Float
        fun at(d: Float): Offset
    }

    private class Line(val a: Offset, val b: Offset) : Seg {
        override val len = hypot(b.x - a.x, b.y - a.y)
        override fun at(d: Float): Offset {
            val k = (d / len).coerceIn(0f, 1f)
            return Offset(a.x + (b.x - a.x) * k, a.y + (b.y - a.y) * k)
        }
    }

    private class Arc(val cx: Float, val cy: Float, val r: Float, val start: Float) : Seg {
        override val len = r * (Math.PI.toFloat() / 2f)
        override fun at(d: Float): Offset {
            val ang = start + (d / len).coerceIn(0f, 1f) * (Math.PI.toFloat() / 2f)
            return Offset(cx + r * cos(ang), cy + r * sin(ang))
        }
    }

    private val segs: List<Seg>
    private val total: Float

    init {
        val l = inset
        val t = inset
        val r = w - inset
        val b = h - inset
        val q = Math.PI.toFloat() / 2f
        segs = listOf(
            Line(Offset(l + corner, t), Offset(r - corner, t)),
            Arc(r - corner, t + corner, corner, -q),
            Line(Offset(r, t + corner), Offset(r, b - corner)),
            Arc(r - corner, b - corner, corner, 0f),
            Line(Offset(r - corner, b), Offset(l + corner, b)),
            Arc(l + corner, b - corner, corner, q),
            Line(Offset(l, b - corner), Offset(l, t + corner)),
            Arc(l + corner, t + corner, corner, Math.PI.toFloat()),
        )
        total = segs.sumOf { it.len.toDouble() }.toFloat()
    }

    private fun atDist(distance: Float): Offset {
        var d = ((distance % total) + total) % total
        for (s in segs) {
            if (d <= s.len) return s.at(d)
            d -= s.len
        }
        return segs.last().at(segs.last().len)
    }

    /** 返回 (轨道点, 单位切向, 朝外单位法向)。 */
    fun at(t: Float): Triple<Offset, Offset, Offset> {
        val d = ((t % 1f) + 1f) % 1f * total
        val p = atDist(d)
        val p2 = atDist(d + 2f)
        val tx = p2.x - p.x
        val ty = p2.y - p.y
        val len = hypot(tx, ty).coerceAtLeast(0.001f)
        val ux = tx / len
        val uy = ty / len
        return Triple(p, Offset(ux, uy), Offset(uy, -ux))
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
