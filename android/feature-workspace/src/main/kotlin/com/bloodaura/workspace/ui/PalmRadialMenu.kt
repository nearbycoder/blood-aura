package com.bloodaura.workspace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.NeuVoiceCatalog
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.accentColor
import com.bloodaura.workspace.ui.theme.primaryColor
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private data class RadialSegment(
    val label: String,
    val sub: String,
    val glyph: String,
    val accent: Color,
    val selected: Boolean,
    val command: AuraCommand,
)

const val RADIAL_SEGMENT_COUNT = 8

/**
 * Blood Aura radial command wheel, bloomed by glancing at the left palm.
 *
 * Eight luminous sectors (starting at 12 o'clock, clockwise):
 * Command Center · IMAX Cinema · Hyper Gaming · Focus Pod · Spatial Sandbox ·
 * Dimming cycle · NeuTTS voice cycle · Recenter space.
 * The center disc shows the active mode and dimming level; pinch/click the
 * center (or anywhere outside) to dismiss.
 */
@Composable
fun PalmRadialMenu(
    state: AuraWorkspaceState,
    onDismiss: () -> Unit,
    onCommand: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    val nextDim = (state.hardware.dimmingLevel + 1) % 6
    val voices = NeuVoiceCatalog.BUILT_IN
    val voiceIndex = voices.indexOfFirst { it.id == state.voice.voiceId }.let { if (it < 0) 0 else it }
    val nextVoice = voices[(voiceIndex + 1) % voices.size]

    val segments = remember(state.mode, state.hardware.dimmingLevel, state.voice.voiceId, primary, accent) {
        listOf(
            RadialSegment(AuraMode.COMMAND_CENTER.label, "90Hz · dim 2", "◈", primary, state.mode == AuraMode.COMMAND_CENTER, SwitchModeCommand(AuraMode.COMMAND_CENTER)),
            RadialSegment(AuraMode.IMAX_CINEMA.label, "42° · dim 5", "▰", accent, state.mode == AuraMode.IMAX_CINEMA, SwitchModeCommand(AuraMode.IMAX_CINEMA)),
            RadialSegment(AuraMode.HYPER_GAMING.label, "120Hz · dim 4", "⚡", AuraPalette.Success, state.mode == AuraMode.HYPER_GAMING, SwitchModeCommand(AuraMode.HYPER_GAMING)),
            RadialSegment(AuraMode.FOCUS_POD.label, "Pinned · dim 3", "◉", AuraPalette.Amber, state.mode == AuraMode.FOCUS_POD, SwitchModeCommand(AuraMode.FOCUS_POD)),
            RadialSegment(AuraMode.SPATIAL_PARTY.label, "Passthrough · dim 1", "✦", AuraPalette.Violet, state.mode == AuraMode.SPATIAL_PARTY, SwitchModeCommand(AuraMode.SPATIAL_PARTY)),
            RadialSegment("Dimming ${nextDim}/5", "Electrochromic tint", "◐", primary, false, SetElectrochromicDimmingCommand(level = nextDim)),
            RadialSegment("Voice ${NeuVoiceCatalog.labelFor(nextVoice.id)}", "NeuTTS Mini 1", "♪", accent, false, SetVoicePersonaCommand(voiceId = nextVoice.id)),
            RadialSegment("Recenter", "Re-anchor space", "◎", AuraPalette.TextSecondary, false, RecenterSpaceCommand(includePinned = false)),
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable(onClick = onDismiss),
        )
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "LEFT PALM-UP · PINCH TO SELECT",
                style = MaterialTheme.typography.labelMedium,
                color = primary,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .size(392.dp)
                    .pointerInput(segments, onDismiss, onCommand) {
                        detectTapGestures { tap ->
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val radius = minOf(size.width, size.height) * 0.5f
                            val dx = tap.x - cx
                            val dy = tap.y - cy
                            val dist = hypot(dx, dy)
                            when {
                                dist < radius * 0.30f -> onDismiss()
                                dist in radius * 0.30f..radius * 0.98f -> {
                                    val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
                                    val relative = ((angle + 90.0 + 22.5 + 720.0) % 360.0)
                                    val index = ((relative / 45.0).toInt()) % RADIAL_SEGMENT_COUNT
                                    onCommand(segments[index].command)
                                    onDismiss()
                                }
                            }
                        }
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = minOf(size.width, size.height) * 0.5f * 0.90f
                    val stroke = 2.dp.toPx()
                    segments.forEachIndexed { index, segment ->
                        val start = -90f + index * 45f - 21f
                        drawArc(
                            color = segment.accent.copy(alpha = if (segment.selected) 0.34f else 0.10f),
                            startAngle = start,
                            sweepAngle = 42f,
                            useCenter = true,
                            topLeft = Offset(center.x - radius, center.y - radius),
                            size = Size(radius * 2f, radius * 2f),
                        )
                        drawArc(
                            color = segment.accent.copy(alpha = if (segment.selected) 1f else 0.62f),
                            startAngle = start,
                            sweepAngle = 42f,
                            useCenter = false,
                            style = Stroke(width = if (segment.selected) stroke * 1.6f else stroke),
                            topLeft = Offset(center.x - radius, center.y - radius),
                            size = Size(radius * 2f, radius * 2f),
                        )
                    }
                    drawCircle(
                        color = primary.copy(alpha = 0.85f),
                        radius = radius * 0.30f,
                        center = center,
                        style = Stroke(width = stroke * 1.4f),
                    )
                }

                // Segment labels
                val centerDp = 196f
                val labelRadiusDp = 142f
                segments.forEachIndexed { index, segment ->
                    val angleRad = Math.toRadians((-90 + index * 45).toDouble())
                    val x = centerDp + labelRadiusDp * cos(angleRad).toFloat()
                    val y = centerDp + labelRadiusDp * sin(angleRad).toFloat()
                    Column(
                        modifier = Modifier
                            .offset(x = (x - 50f).dp, y = (y - 28f).dp)
                            .width(100.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = segment.glyph,
                            style = MaterialTheme.typography.titleMedium,
                            color = segment.accent,
                        )
                        Text(
                            text = segment.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (segment.selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
                            fontWeight = if (segment.selected) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                        Text(
                            text = segment.sub,
                            style = MaterialTheme.typography.labelSmall,
                            color = AuraPalette.TextMuted.copy(alpha = 0.85f),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }

                // Center hub
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(112.dp)
                        .clip(CircleShape)
                        .background(primary.copy(alpha = 0.14f))
                        .border(1.5.dp, primary.copy(alpha = 0.9f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = state.mode.label.uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            color = AuraPalette.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                        Text(
                            text = "DIM ${state.hardware.dimmingLevel}/5 · ${state.hardware.refreshRateHz}Hz",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Quick wrist flick parks or closes the focused window · gaze + pinch selects distant panels",
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
            )
        }
    }
}
