package com.bloodaura.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.VoiceOrb
import com.bloodaura.ui.auraClickable
import com.bloodaura.ui.auraSelectable
import kotlinx.coroutines.delay
import java.util.Date

/** Where you are on the left; the handful of readings worth a glance on the right. */
@Composable
fun StatusBar(
    state: AuraWorkspaceState,
    showSignIn: Boolean,
    onSignIn: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Row(
        modifier.fillMaxWidth().testTag("status-bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                state.mode.label,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() },
            )
            Text(openSummary(state), style = MaterialTheme.typography.bodyMedium, color = AuraPalette.TextSecondary, maxLines = 1)
        }
        if (showSignIn) AuraButton("Sign in for voice", onSignIn, icon = AuraIcons.User)
        val hardware = state.hardware
        val volume = if (state.audio.muted) "muted" else "${state.audio.volumePercent}%"
        Row(
            Modifier
                .heightIn(min = Aura.MinTarget)
                .auraClickable(label = "Open settings", onClick = onOpenSettings)
                .semantics {
                    contentDescription = "Brightness ${hardware.brightnessPercent}%, lens tint ${dimmingName(hardware.dimmingLevel)}, " +
                        "${hardware.refreshRateHz} hertz, volume $volume"
                }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Reading(AuraIcons.Sun, "${hardware.brightnessPercent}%")
            Reading(AuraIcons.Lens, dimmingName(hardware.dimmingLevel))
            if (!compact) Reading(AuraIcons.Pulse, "${hardware.refreshRateHz} Hz")
            Reading(if (state.audio.muted) AuraIcons.VolumeOff else AuraIcons.Volume, volume)
            Text(rememberClock(), style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
}

@Composable
private fun Reading(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, contentDescription = null, tint = AuraPalette.TextMuted, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = AuraPalette.TextSecondary, maxLines = 1)
    }
}

/** The time in the user's own 12 or 24 hour format. */
@Composable
private fun rememberClock(): String {
    val context = LocalContext.current
    val format = { android.text.format.DateFormat.getTimeFormat(context).format(Date()) }
    val time by produceState(format(), context) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            value = format()
        }
    }
    return time
}

/** Apps, the five modes, voice, the quick wheel and settings. */
@Composable
fun SpatialDock(
    mode: AuraMode,
    telemetry: VoiceTelemetry?,
    onOpenLauncher: () -> Unit,
    onOpenWheel: () -> Unit,
    onOpenSettings: () -> Unit,
    onVoiceTap: () -> Unit,
    onSend: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    AuraPanel(modifier.testTag("dock"), shape = RoundedCornerShape(28.dp)) {
        Row(
            Modifier.horizontalScrollable().padding(horizontal = 10.dp, vertical = if (compact) 4.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
        ) {
            DockItem(AuraIcons.Apps, "Apps", compact, onClick = onOpenLauncher)
            DockGap()
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AuraMode.entries.forEach { entry ->
                    DockItem(
                        entry.icon, entry.shortLabel, compact,
                        description = "${entry.shortLabel}: ${entry.label}",
                        selected = entry == mode,
                    ) { if (entry != mode) onSend(SwitchModeCommand(entry)) }
                }
            }
            DockGap()
            if (telemetry != null) {
                VoiceOrb(telemetry, onVoiceTap, Modifier.padding(horizontal = 6.dp), size = if (compact) 48.dp else 64.dp)
            }
            DockItem(AuraIcons.Wheel, "Wheel", compact, description = "Quick wheel", onClick = onOpenWheel)
            DockItem(AuraIcons.Settings, "Settings", compact, onClick = onOpenSettings)
        }
    }
}

@Composable
private fun DockGap() = Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(32.dp).background(AuraPalette.Line))

@Composable
private fun DockItem(
    icon: ImageVector,
    label: String,
    compact: Boolean,
    description: String = label,
    selected: Boolean? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val ink = if (selected == true) Color.Black else AuraPalette.TextPrimary
    Column(
        Modifier
            .widthIn(min = if (compact) 48.dp else 76.dp)
            .heightIn(min = if (compact) 48.dp else 64.dp)
            .then(
                if (selected != null) Modifier.auraSelectable(selected, shape, role = Role.Tab, onClick = onClick)
                else Modifier.auraClickable(shape, onClick = onClick),
            )
            .background(if (selected == true) Aura.colors.primary else Color.Transparent)
            .padding(horizontal = 8.dp)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(26.dp))
        if (!compact) Text(label, style = MaterialTheme.typography.labelSmall, color = ink, maxLines = 1)
    }
}
