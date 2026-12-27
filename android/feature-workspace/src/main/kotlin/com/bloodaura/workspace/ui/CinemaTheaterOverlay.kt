package com.bloodaura.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.accentColor
import com.bloodaura.workspace.ui.theme.primaryColor
import kotlin.math.roundToInt

/**
 * IMAX Cinema control deck overlaid on the curved virtual theater screen:
 * live curvature slider, 0–5 electrochromic dimming, auto-ambient tint,
 * ambient glow, spatial subtitles, transport controls and Bose EQ presets.
 */
@Composable
fun CinemaTheaterOverlay(
    state: AuraWorkspaceState,
    onCommand: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    var curveDraft by remember { mutableStateOf(state.layoutCurvatureDeg) }
    LaunchedEffect(state.layoutCurvatureDeg) { curveDraft = state.layoutCurvatureDeg }

    AuraGlassSurface(
        modifier = modifier.fillMaxWidth(0.94f),
        accent = primary,
        glow = state.theme.borderGlow,
        opacity = state.theme.panelOpacity,
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Header row: title + live status pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "▰ IMAX CINEMA",
                    style = MaterialTheme.typography.labelLarge,
                    color = primary,
                    fontWeight = FontWeight.Bold,
                )
                AuraSelectablePill(
                    text = "${state.layoutCurvatureDeg.roundToInt()}° CURVE · ${state.layoutRadiusMeters.let { "%.1f".format(it) }}m",
                    selected = true,
                    accent = accent,
                    onClick = { },
                )
                AuraSelectablePill(
                    text = if (state.hardware.autoDimming) "AUTO DIM ${state.hardware.dimmingLevel}/5"
                    else "DIM ${state.hardware.dimmingLevel}/5 · ${state.hardware.dimmingLabel.uppercase()}",
                    selected = true,
                    accent = primary,
                    onClick = { },
                )
                Spacer(Modifier.weight(1f))
                AuraToggleChip(
                    label = "AMBIENT GLOW",
                    checked = state.media.ambientGlowEnabled,
                    accent = accent,
                    onClick = { onCommand(MediaControlCommand(MediaAction.TOGGLE_AMBIENT_GLOW)) },
                )
                AuraToggleChip(
                    label = "SUBTITLES",
                    checked = state.media.subtitlesEnabled,
                    accent = accent,
                    onClick = { onCommand(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES)) },
                )
            }

            // Electrochromic dimmer + curvature
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraSectionLabel("ELECTROCHROMIC")
                for (level in 0..5) {
                    AuraLevelDot(
                        level = level,
                        selected = state.hardware.dimmingLevel == level,
                        accent = primary,
                    ) { onCommand(SetElectrochromicDimmingCommand(level = level)) }
                }
                AuraToggleChip(
                    label = "AUTO",
                    checked = state.hardware.autoDimming,
                    accent = primary,
                ) { onCommand(SetElectrochromicDimmingCommand(auto = !state.hardware.autoDimming)) }
                Spacer(Modifier.width(10.dp))
                AuraSectionLabel("CURVE ${curveDraft.roundToInt()}°")
                Slider(
                    value = curveDraft,
                    onValueChange = { curveDraft = it },
                    onValueChangeFinished = {
                        onCommand(
                            ArrangeWorkspaceCommand(
                                layout = WorkspaceLayout.CINEMA_HERO,
                                curvatureDeg = curveDraft,
                            ),
                        )
                    },
                    valueRange = 0f..60f,
                    colors = SliderDefaults.colors(
                        thumbColor = primary,
                        activeTrackColor = primary,
                        inactiveTrackColor = primary.copy(alpha = 0.22f),
                    ),
                    modifier = Modifier.weight(1f).height(26.dp),
                )
            }

            // Transport + Bose EQ
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraHudButton("⏮", accent) { onCommand(MediaControlCommand(MediaAction.PREVIOUS)) }
                AuraHudButton("⏪ 10s", accent) {
                    onCommand(MediaControlCommand(MediaAction.SEEK_BACK, seconds = 10f))
                }
                AuraHudButton(
                    label = if (state.media.isPlaying) "⏸" else "▶",
                    accent = primary,
                    filled = true,
                ) { onCommand(MediaControlCommand(MediaAction.TOGGLE)) }
                AuraHudButton("10s ⏩", accent) {
                    onCommand(MediaControlCommand(MediaAction.SEEK_FORWARD, seconds = 10f))
                }
                AuraHudButton("⏭", accent) { onCommand(MediaControlCommand(MediaAction.NEXT)) }
                Text(
                    text = "${formatPlaybackClock(state.media.positionSec)} · item ${state.media.queueIndex + 1}",
                    style = MaterialTheme.typography.labelMedium,
                    color = AuraPalette.TextSecondary,
                )
                Spacer(Modifier.weight(1f))
                AuraSectionLabel("BOSE EQ")
                AudioEqPreset.entries.forEach { preset ->
                    AuraSelectablePill(
                        text = preset.label.uppercase(),
                        selected = state.audio.eqPreset == preset,
                        accent = accent,
                    ) { onCommand(AudioControlCommand(eqPreset = preset)) }
                }
            }
        }
    }
}
