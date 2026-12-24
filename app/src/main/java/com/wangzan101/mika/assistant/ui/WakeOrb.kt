package com.wangzan101.mika.assistant.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voicecall.ui.VoiceCallBall
import com.wangzan101.mika.voicecall.ui.VoiceCallShape

/**
 * 唤醒浮层里的语音球:和通话页同一颗 3D 点阵球,形态跟着这一轮的状态走——
 * 安静时慢转的球、聆听时随真实麦克风电平起伏的波、转写时绕着转的轨道。
 * 出场时从中心弹开,背后有一圈很淡的呼吸光晕;系统关了动画就静默到位。
 */
@Composable
internal fun WakeOrb(
    state: HoldToTalk.State,
    modifier: Modifier = Modifier,
    diameter: Dp = 76.dp,
) {
    val c = MikaTheme.colors
    val reduceMotion = MikaTheme.reduceMotion
    val shape = when (state) {
        is HoldToTalk.State.Listening -> VoiceCallShape.Wave
        HoldToTalk.State.Converting -> VoiceCallShape.Orbits
        else -> VoiceCallShape.Globe
    }
    val level = when (state) {
        is HoldToTalk.State.Listening -> state.level.coerceIn(0f, 1f)
        HoldToTalk.State.Converting -> 0.3f
        else -> 0f
    }
    val near = if (c.isDark) lerp(c.accent, Color.White, 0.45f) else c.accent
    val far = lerp(c.bg, c.accent, if (c.isDark) 0.35f else 0.22f)

    val appear = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reduceMotion) {
            appear.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 380f, visibilityThreshold = 0.001f))
        }
    }
    val breathRaw = rememberInfiniteTransition(label = "wake-orb-breath").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "wake-orb-breath",
    ).value
    val breath = if (reduceMotion) 0f else breathRaw
    val glow = (0.10f + 0.08f * breath + 0.16f * level) * appear.value

    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val radius = size.minDimension / 2f * (1.12f + 0.08f * breath + 0.14f * level)
            drawCircle(
                Brush.radialGradient(listOf(c.accent.copy(alpha = glow), Color.Transparent)),
                radius = radius,
                center = Offset(size.width / 2f, size.height / 2f),
            )
        }
        VoiceCallBall(
            shape, level,
            Modifier.matchParentSize().graphicsLayer {
                val s = 0.35f + 0.65f * appear.value
                scaleX = s
                scaleY = s
                alpha = appear.value
            },
            dotCount = 220, dotRadius = 0.035f, near = near, far = far,
        )
    }
}
