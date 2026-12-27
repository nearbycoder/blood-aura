package com.bloodaura.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.AuraPill
import com.bloodaura.workspace.ui.theme.accentColor
import com.bloodaura.workspace.ui.theme.primaryColor
import kotlin.math.roundToInt

/**
 * Hyper Gaming cockpit HUD: 120 Hz lock, FPS + X1S motion-to-photon latency
 * pill, USB-C DP-In status/latency, low-latency X1S toggle, FPS overlay,
 * crosshair, and Bluetooth gamepad status.
 */
@Composable
fun GamingCockpitHud(
    state: AuraWorkspaceState,
    onCommand: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
    fps: Int = 120,
    x1sLatencyMs: Float = 3f,
    gamepadConnected: Boolean = false,
    gamepadName: String = "Bluetooth Gamepad",
) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    val green = AuraPalette.Success
    val hzLocked = state.hardware.refreshRateHz == 120
    val hardware = state.hardware
    val gaming = state.gaming

    AuraGlassSurface(
        modifier = modifier.width(330.dp),
        accent = green,
        glow = state.theme.borderGlow,
        opacity = state.theme.panelOpacity,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "⚡ HYPER GAMING",
                    style = MaterialTheme.typography.labelLarge,
                    color = green,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                AuraSelectablePill(
                    text = if (hzLocked) "120Hz LOCK" else "${state.hardware.refreshRateHz}Hz › 120",
                    selected = hzLocked,
                    accent = green,
                ) { onCommand(SetRefreshRateCommand(120)) }
            }

            // Telemetry pills: FPS + X1S latency + dimming
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AuraPill(
                    text = "FPS ${fps.coerceIn(0, 240)}",
                    accent = green,
                    selected = fps >= 60,
                )
                AuraPill(
                    text = "X1S ${x1sLatencyMs.roundToInt().coerceAtLeast(1)}ms",
                    accent = accent,
                    selected = x1sLatencyMs <= 5f,
                )
                AuraPill(
                    text = "DIM ${hardware.dimmingLevel}/5",
                    accent = primary,
                    selected = hardware.dimmingLevel >= 4,
                )
            }

            // DP-In status + toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraToggleChip(
                    label = "USB-C DP-IN",
                    checked = gaming.dpInEnabled,
                    accent = green,
                ) { onCommand(GamingProfileCommand(dpInEnabled = !gaming.dpInEnabled)) }
                AuraPill(
                    text = if (hardware.dpInConnected) {
                        "LIVE ${hardware.dpInLatencyMs.roundToInt()}ms"
                    } else {
                        "NO SIGNAL"
                    },
                    accent = if (hardware.dpInConnected) green else AuraPalette.TextMuted,
                    selected = hardware.dpInConnected,
                )
                hardware.dpInSourceName?.let { source ->
                    Text(
                        text = source,
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextSecondary,
                        maxLines = 1,
                    )
                }
            }

            // Toggles
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AuraToggleChip(
                    label = "LOW-LATENCY X1S",
                    checked = gaming.lowLatencyMode,
                    accent = accent,
                ) { onCommand(GamingProfileCommand(lowLatencyMode = !gaming.lowLatencyMode)) }
                AuraToggleChip(
                    label = "FPS OVERLAY",
                    checked = gaming.fpsOverlay,
                    accent = accent,
                ) { onCommand(GamingProfileCommand(fpsOverlay = !gaming.fpsOverlay)) }
                AuraToggleChip(
                    label = "CROSSHAIR",
                    checked = gaming.crosshairHud,
                    accent = accent,
                ) { onCommand(GamingProfileCommand(crosshairHud = !gaming.crosshairHud)) }
            }

            // Gamepad + audio
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraPill(
                    text = if (gamepadConnected) "⬤ $gamepadName" else "○ NO GAMEPAD · BT 5.3",
                    accent = if (gamepadConnected) green else AuraPalette.TextMuted,
                    selected = gamepadConnected,
                )
                Spacer(Modifier.weight(1f))
                AuraPill(
                    text = "EQ ${state.audio.eqPreset.label.uppercase()}",
                    accent = accent,
                    selected = state.audio.eqPreset == com.bloodaura.core.protocol.AudioEqPreset.GAMING_FOOTSTEPS,
                )
            }

            if (!hzLocked) {
                AuraSectionLabel("Tap 120Hz LOCK to pin the dual Micro-OLED panels at 120 Hz", AuraPalette.Amber)
            }
        }
    }
}
