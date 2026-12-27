package com.bloodaura.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry

fun VoiceState.label(): String = when (this) {
    VoiceState.IDLE -> "Ready"
    VoiceState.LISTENING -> "Listening"
    VoiceState.THINKING -> "Thinking"
    VoiceState.SPEAKING -> "Speaking"
    VoiceState.CLONING -> "Recording your voice"
    VoiceState.ERROR -> "Something went wrong"
}

/** What tapping the voice button does right now, for screen readers. */
fun VoiceState.actionLabel(): String = when (this) {
    VoiceState.IDLE, VoiceState.ERROR -> "Start talking"
    VoiceState.LISTENING -> "Stop listening"
    VoiceState.THINKING, VoiceState.SPEAKING -> "Interrupt"
    VoiceState.CLONING -> "Cancel recording"
}

private val Tokens = Regex("\\S+|\\s+")

/** Lights up the word being spoken. Words are counted by whitespace, as NeuTTS counts them. */
fun highlightCaption(caption: String, activeWordIndex: Int, highlight: Color): AnnotatedString = buildAnnotatedString {
    var word = 0
    Tokens.findAll(caption).forEach { match ->
        val token = match.value
        if (token.isBlank()) {
            append(token)
        } else {
            if (word == activeWordIndex) withStyle(SpanStyle(color = highlight)) { append(token) } else append(token)
            word++
        }
    }
}

/** The voice button. Bars follow the live level while listening or speaking. */
@Composable
fun VoiceOrb(
    telemetry: VoiceTelemetry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
) {
    val state = telemetry.state
    val primary = Aura.colors.primary
    val live = state == VoiceState.LISTENING || state == VoiceState.SPEAKING || state == VoiceState.CLONING
    val level by animateFloatAsState(if (live) telemetry.waveformRms.coerceIn(0f, 1f) else 0f, tween(90), label = "level")
    val fill = when (state) {
        VoiceState.LISTENING, VoiceState.CLONING -> primary
        VoiceState.ERROR -> AuraPalette.Amber
        else -> AuraPalette.High
    }
    val ink = if (fill == AuraPalette.High) AuraPalette.TextPrimary else Color.Black
    Box(
        modifier = modifier
            .size(size)
            .auraClickable(CircleShape, label = state.actionLabel(), onClick = onClick)
            .background(fill)
            .border(2.dp, if (state == VoiceState.ERROR) AuraPalette.Amber else primary, CircleShape)
            .semantics {
                contentDescription = "Voice"
                stateDescription = state.label()
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            live -> Canvas(Modifier.size(size * 0.5f)) {
                val weights = floatArrayOf(0.45f, 0.8f, 1f, 0.8f, 0.45f)
                val step = this.size.width / weights.size
                weights.forEachIndexed { index, weight ->
                    val h = this.size.height * (0.18f + 0.82f * level * weight)
                    val x = step * (index + 0.5f)
                    drawLine(ink, Offset(x, (this.size.height - h) / 2f), Offset(x, (this.size.height + h) / 2f), step * 0.48f, StrokeCap.Round)
                }
            }
            state == VoiceState.THINKING -> {
                val spin by rememberInfiniteTransition(label = "thinking").animateFloat(
                    0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "spin",
                )
                Canvas(Modifier.fillMaxSize()) {
                    val inset = this.size.minDimension * 0.28f
                    drawArc(
                        primary, spin, 260f, useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = androidx.compose.ui.geometry.Size(this.size.width - inset * 2, this.size.height - inset * 2),
                        style = Stroke(3.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
            else -> Icon(
                if (state == VoiceState.ERROR) AuraIcons.Alert else AuraIcons.Mic,
                contentDescription = null, tint = ink, modifier = Modifier.size(size * 0.44f),
            )
        }
    }
}
