package com.bloodaura.workspace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.AuraPill
import com.bloodaura.workspace.ui.theme.accentColor
import com.bloodaura.workspace.ui.theme.primaryColor

/**
 * Orbital bottom dock for XREAL Aura's additive optics: mode presets,
 * app launcher, palm radial wheel, NeuTTS voice orb, dimming + refresh chips
 * and live window inventory.
 */
@Composable
fun SpatialDock(
    state: AuraWorkspaceState,
    telemetry: VoiceTelemetry?,
    onOpenLauncher: () -> Unit,
    onToggleRadial: () -> Unit,
    onVoiceTap: () -> Unit,
    onSend: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    val nextDimming = (state.hardware.dimmingLevel + 1) % 6
    val refreshCycle = listOf(72, 90, 120)
    val nextRefresh = refreshCycle[(refreshCycle.indexOf(state.hardware.refreshRateHz).let { if (it < 0) 1 else it } + 1) % refreshCycle.size]
    AuraGlassSurface(
        modifier = modifier,
        accent = primary,
        glow = state.theme.borderGlow,
        opacity = state.theme.panelOpacity,
        shape = RoundedCornerShape(28.dp),
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DockAction("☰ APPS", primary, onClick = onOpenLauncher)
            DockDivider()
            AuraMode.entries.forEach { mode ->
                DockModeChip(mode = mode, selected = state.mode == mode, accent = primary) {
                    onSend(SwitchModeCommand(mode))
                }
            }
            DockDivider()
            VoiceOrb(
                telemetry = telemetry,
                accent = primary,
                secondary = accent,
                onClick = onVoiceTap,
            )
            DockAction("✦ RADIAL", accent, onClick = onToggleRadial)
            Spacer(Modifier.width(2.dp))
            DockChip(
                label = "DIM ${state.hardware.dimmingLevel}/5",
                accent = primary,
                selected = false,
                onClick = { onSend(SetElectrochromicDimmingCommand(level = nextDimming)) },
            )
            DockChip(
                label = "${state.hardware.refreshRateHz}Hz",
                accent = accent,
                selected = state.hardware.refreshRateHz == 120,
                onClick = { onSend(SetRefreshRateCommand(hz = nextRefresh)) },
            )
            DockChip(
                label = "${state.windows.size} WIN",
                accent = AuraPalette.TextSecondary,
                selected = false,
                onClick = onOpenLauncher,
            )
        }
    }
}

@Composable
fun DockDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(22.dp)
            .background(AuraPalette.TextMuted.copy(alpha = 0.35f)),
    )
}

@Composable
fun DockAction(label: String, accent: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun DockModeChip(mode: AuraMode, selected: Boolean, accent: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    val tint = if (selected) accent else AuraPalette.TextSecondary
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (selected) accent.copy(alpha = 0.9f) else AuraPalette.Hairline.copy(alpha = 0.7f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = mode.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
fun DockChip(label: String, accent: Color, selected: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick)) {
        AuraPill(text = label, accent = accent, selected = selected)
    }
}

/**
 * Luminous NeuTTS / OpenAI Subscription voice orb. Pulse heights track the
 * microphone RMS while listening and the assistant speech while speaking.
 */
@Composable
fun VoiceOrb(
    telemetry: VoiceTelemetry?,
    accent: Color,
    secondary: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val voiceState = telemetry?.state ?: VoiceState.IDLE
    val orbColor = when (voiceState) {
        VoiceState.IDLE -> secondary
        VoiceState.LISTENING -> accent
        VoiceState.THINKING -> AuraPalette.Amber
        VoiceState.SPEAKING -> AuraPalette.Success
        VoiceState.CLONING -> AuraPalette.Violet
        VoiceState.ERROR -> AuraPalette.Crimson
    }
    val rms = telemetry?.waveformRms ?: 0f
    Box(
        modifier = modifier
            .size(42.dp)
            .clip(CircleShape)
            .border(1.5.dp, orbColor.copy(alpha = 0.9f), CircleShape)
            .background(orbColor.copy(alpha = 0.12f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(28.dp)) {
            val barCount = 5
            val gap = size.width / (barCount * 2f)
            val barWidth = gap * 0.9f
            val level = when (voiceState) {
                VoiceState.SPEAKING, VoiceState.LISTENING -> 0.25f + rms.coerceIn(0f, 1f) * 0.75f
                VoiceState.THINKING -> 0.35f
                VoiceState.CLONING -> 0.6f
                else -> 0.18f
            }
            for (i in 0 until barCount) {
                val wave = when (i) {
                    0, 4 -> 0.45f
                    1, 3 -> 0.75f
                    else -> 1f
                }
                val h = size.height * (0.15f + 0.85f * level * wave)
                val x = gap + i * gap * 2f
                drawLine(
                    color = orbColor,
                    start = androidx.compose.ui.geometry.Offset(x, (size.height - h) / 2f),
                    end = androidx.compose.ui.geometry.Offset(x, (size.height + h) / 2f),
                    strokeWidth = barWidth,
                )
            }
        }
        if (voiceState == VoiceState.THINKING) {
            Canvas(Modifier.size(34.dp)) {
                drawCircle(color = orbColor.copy(alpha = 0.55f), style = Stroke(width = 2f))
            }
        }
    }
}
