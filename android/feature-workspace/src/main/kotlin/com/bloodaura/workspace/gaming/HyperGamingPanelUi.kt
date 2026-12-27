package com.bloodaura.workspace.gaming

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraButtonStyle
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.AuraSection
import com.bloodaura.ui.AuraSegmented
import com.bloodaura.ui.AuraSelectablePill
import com.bloodaura.ui.AuraSlider
import com.bloodaura.ui.AuraSwitchRow
import com.bloodaura.ui.AuraTileShape
import com.bloodaura.ui.auraClickable
import com.bloodaura.ui.auraSelectable
import java.util.Locale
import kotlin.math.roundToInt

/** Detailed gaming setup: picture source, frame pacing, controller feel, crosshair, launchers and companions. */
@Composable
fun HyperGamingPanel(state: HyperGamingState, onAction: (HyperGamingAction) -> Unit, modifier: Modifier = Modifier) {
    AuraPanel(modifier) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Text("Gaming", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            SourceSection(state, onAction)
            PacingSection(state, onAction)
            ControllerSection(state.gamepad, onAction)
            CrosshairSection(state.crosshair, onAction)
            LaunchSection(state, onAction)
            CompanionSection(state.companion, onAction)
        }
    }
}

/** Wired straight to an engine. */
@Composable
fun HyperGamingPanel(engine: HyperGamingEngine, modifier: Modifier = Modifier) {
    val state by engine.state.collectAsState()
    HyperGamingPanel(state, { engine.dispatch(it) }, modifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Wrap(content: @Composable () -> Unit) = FlowRow(
    Modifier.selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) { content() }

@Composable
private fun SourceSection(state: HyperGamingState, onAction: (HyperGamingAction) -> Unit) {
    val live = state.dpInProfile
    AuraSection(
        "Picture from",
        detail = if (state.dpInConnected && live != null) {
            "${state.dpInSource?.name ?: "USB-C input"} is connected at ${live.width} × ${live.height}, ${live.refreshHz} Hz"
        } else {
            "Nothing is plugged into the USB-C port."
        },
    ) {
        Wrap {
            ConsoleDeviceProfile.entries.forEach { profile ->
                AuraSelectablePill(profile.label, state.consoleProfile == profile, Aura.colors.primary) {
                    onAction(HyperGamingAction.SelectConsoleProfile(profile))
                }
            }
        }
        AuraSwitchRow(
            "Pick the best picture settings for me", state.autoProfileNegotiation,
            { onAction(HyperGamingAction.SetAutoProfileNegotiation(it)) }, detail = "Uses what the console says it can do.",
        )
        AuraSwitchRow("Low latency", state.dpInLowLatency, { onAction(HyperGamingAction.SetDpInLowLatency(it)) })
    }
}

@Composable
private fun PacingSection(state: HyperGamingState, onAction: (HyperGamingAction) -> Unit) {
    val stats = state.frameStats
    AuraSection(
        "Frame rate",
        detail = if (stats.hasSamples) {
            "Now ${stats.currentFps} fps, lowest ${stats.minFps}, ${stats.droppedFrames} dropped"
        } else {
            "Shows up once a game is running."
        },
    ) {
        AuraSwitchRow("Stay at 120 Hz", state.is120HzLocked, { on ->
            onAction(if (on) HyperGamingAction.Lock120Hz else HyperGamingAction.SetRefreshRateLock(false))
        })
        if (stats.sparklineFps.size >= 2) FrameRateChart(stats.sparklineFps)
    }
}

/** Frames per second over the last few seconds, with 60 and 120 marked. */
@Composable
private fun FrameRateChart(series: List<Float>) {
    val line = Aura.colors.primary
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.height(96.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text("120", style = MaterialTheme.typography.labelSmall, color = AuraPalette.TextMuted)
            Text("60", style = MaterialTheme.typography.labelSmall, color = AuraPalette.TextMuted)
            Text("0", style = MaterialTheme.typography.labelSmall, color = AuraPalette.TextMuted)
        }
        Canvas(Modifier.weight(1f).height(96.dp).semantics { contentDescription = "Frame rate chart" }) {
            val inset = 8.dp.toPx()
            fun y(fps: Float) = size.height - inset - (fps / 120f).coerceIn(0f, 1f) * (size.height - inset * 2)
            listOf(0f, 60f, 120f).forEach { drawLine(AuraPalette.Line, Offset(0f, y(it)), Offset(size.width, y(it)), 1.dp.toPx()) }
            val path = Path()
            series.forEachIndexed { index, value ->
                val x = size.width * index / (series.size - 1)
                if (index == 0) path.moveTo(x, y(value)) else path.lineTo(x, y(value))
            }
            drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun ControllerSection(pad: GamepadState, onAction: (HyperGamingAction) -> Unit) {
    AuraSection(
        "Controller",
        detail = if (pad.connected) {
            pad.deviceName + pad.batteryPercent?.let { ", battery $it%" }.orEmpty()
        } else {
            "Pair one in Android’s Bluetooth settings and it shows up here."
        },
    ) {
        AuraSlider(
            "Stick dead zone", pad.mapping.deadzone, GamepadButtonMapping.MIN_DEADZONE..GamepadButtonMapping.MAX_DEADZONE, { "${(it * 100).roundToInt()}%" },
            { onAction(HyperGamingAction.SetGamepadDeadzone(it)) }, Modifier.fillMaxWidth(), labelWidth = 128.dp,
        )
        AuraSlider(
            "Trigger point", pad.mapping.triggerThreshold, GamepadButtonMapping.MIN_TRIGGER_THRESHOLD..GamepadButtonMapping.MAX_TRIGGER_THRESHOLD, { "${(it * 100).roundToInt()}%" },
            { onAction(HyperGamingAction.SetTriggerThreshold(it)) }, Modifier.fillMaxWidth(), labelWidth = 128.dp,
        )
        if (pad.connected) {
            Column(Modifier.fillMaxWidth().clip(AuraTileShape).background(AuraPalette.Raised).padding(horizontal = 18.dp, vertical = 12.dp)) {
                GamepadAction.entries.forEach { action ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(action.label, style = MaterialTheme.typography.bodyMedium, color = AuraPalette.TextSecondary, modifier = Modifier.weight(1f))
                        Text(pad.mapping.buttonFor(action).label, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
        AuraButton("Reset controller settings", { onAction(HyperGamingAction.ResetGamepadMapping) })
    }
}

private fun colorName(argb: Long): String = when (argb) {
    CrosshairConfig.NEON_GREEN -> "Green"
    CrosshairConfig.NEON_CYAN -> "Blue"
    CrosshairConfig.NEON_CRIMSON -> "Red"
    CrosshairConfig.NEON_AMBER -> "Yellow"
    CrosshairConfig.NEON_VIOLET -> "Purple"
    CrosshairConfig.NEON_WHITE -> "White"
    else -> "Color"
}

@Composable
private fun CrosshairSection(crosshair: CrosshairConfig, onAction: (HyperGamingAction) -> Unit) {
    AuraSection("Crosshair") {
        AuraSwitchRow("Show a crosshair", crosshair.enabled, { onAction(HyperGamingAction.ToggleCrosshair) })
        if (!crosshair.enabled) return@AuraSection
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CrosshairPreview(crosshair, Modifier.size(112.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AuraSegmented(
                    CrosshairStyle.entries, crosshair.style, { it.label }, { onAction(HyperGamingAction.SetCrosshairStyle(it)) }, Modifier.fillMaxWidth(),
                )
                Row(Modifier.selectableGroup()) {
                    CrosshairConfig.NEON_COLORS.forEach { argb ->
                        val selected = crosshair.colorArgb and 0xFFFFFFL == argb and 0xFFFFFFL
                        Box(
                            Modifier
                                .size(Aura.MinTarget)
                                .auraSelectable(selected, CircleShape) { onAction(HyperGamingAction.SetCrosshairColor(argb)) }
                                .semantics { contentDescription = colorName(argb) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(argb)), contentAlignment = Alignment.Center) {
                                if (selected) Icon(AuraIcons.Check, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
        AuraSlider(
            "Thickness", crosshair.thickness, CrosshairConfig.MIN_THICKNESS..CrosshairConfig.MAX_THICKNESS,
            { String.format(Locale.getDefault(), "%.1f", it) }, { onAction(HyperGamingAction.SetCrosshairThickness(it)) },
            Modifier.fillMaxWidth(), labelWidth = 84.dp,
        )
        AuraSlider(
            "Opacity", crosshair.opacity, CrosshairConfig.MIN_OPACITY..CrosshairConfig.MAX_OPACITY,
            { "${(it * 100).roundToInt()}%" }, { onAction(HyperGamingAction.SetCrosshairOpacity(it)) },
            Modifier.fillMaxWidth(), labelWidth = 84.dp,
        )
        AuraButton("Reset crosshair", { onAction(HyperGamingAction.ResetCrosshair) })
    }
}

@Composable
fun CrosshairPreview(config: CrosshairConfig, modifier: Modifier = Modifier) {
    val centered = config.normalized().copy(enabled = true, offsetX = 0f, offsetY = 0f)
    Canvas(modifier.clip(AuraTileShape).background(AuraPalette.PureBlack).border(1.5.dp, AuraPalette.Line, AuraTileShape)) {
        drawCrosshair(centered, Offset(size.width / 2f, size.height / 2f))
    }
}

/** The crosshair itself, for laying over a game. */
@Composable
fun CrosshairHudOverlay(config: CrosshairConfig, modifier: Modifier = Modifier.size(320.dp, 240.dp)) {
    if (!config.enabled) return
    val normalized = config.normalized()
    Canvas(modifier) {
        drawCrosshair(normalized, Offset(size.width / 2f + normalized.offsetX * density, size.height / 2f + normalized.offsetY * density))
    }
}

private fun DrawScope.drawCrosshair(config: CrosshairConfig, center: Offset) {
    val color = Color(config.colorArgb).copy(alpha = config.alpha)
    val thickness = config.thickness
    val half = config.size / 2f
    val gap = config.gap
    when (config.style) {
        CrosshairStyle.DOT -> {
            drawCircle(
                color = color,
                radius = (thickness * 1.25f).coerceAtLeast(1.5f),
                center = center,
            )
        }
        CrosshairStyle.CROSS -> {
            drawLine(
                color = color,
                start = Offset(center.x - gap - half, center.y),
                end = Offset(center.x - gap, center.y),
                strokeWidth = thickness,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(center.x + gap, center.y),
                end = Offset(center.x + gap + half, center.y),
                strokeWidth = thickness,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(center.x, center.y - gap - half),
                end = Offset(center.x, center.y - gap),
                strokeWidth = thickness,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(center.x, center.y + gap),
                end = Offset(center.x, center.y + gap + half),
                strokeWidth = thickness,
                cap = StrokeCap.Round,
            )
        }
        CrosshairStyle.CHEVRON -> {
            val leftWing = Offset(center.x - half, center.y + half * 0.35f)
            val apex = Offset(center.x, center.y - half * 0.55f)
            val rightWing = Offset(center.x + half, center.y + half * 0.35f)
            val path = Path().apply {
                moveTo(leftWing.x, leftWing.y)
                lineTo(apex.x, apex.y)
                lineTo(rightWing.x, rightWing.y)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = thickness, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawCircle(
                color = color,
                radius = (thickness * 0.9f).coerceAtLeast(1.2f),
                center = Offset(center.x, center.y + half * 0.4f),
            )
        }
        CrosshairStyle.CIRCLE_DOT -> {
            drawCircle(
                color = color,
                radius = half,
                center = center,
                style = Stroke(width = thickness),
            )
            drawCircle(
                color = color,
                radius = (thickness * 1.15f).coerceAtLeast(1.5f),
                center = center,
            )
        }
    }
}

@Composable
private fun LaunchSection(state: HyperGamingState, onAction: (HyperGamingAction) -> Unit) {
    AuraSection("Worlds") {
        BLOOD_XR_QUICK_GAMES.forEach { game ->
            LaunchRow(game.title, game.tagline, state.activeBloodXrGameId == game.worldId) { onAction(HyperGamingAction.QuickLaunchBloodXr(game.worldId)) }
        }
    }
    AuraSection("Stream from elsewhere") {
        CloudGamingService.entries.forEach { service ->
            LaunchRow(
                service.label, "Up to ${service.streamWidth} × ${service.streamHeight}, ${service.streamRefreshHz} Hz", state.activeCloudService == service,
            ) { onAction(HyperGamingAction.QuickLaunchCloud(service)) }
        }
    }
}

@Composable
private fun LaunchRow(title: String, detail: String, active: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().auraClickable(AuraTileShape, onClick = onClick).background(AuraPalette.Raised).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = AuraPalette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (active) Text("Open", style = MaterialTheme.typography.labelMedium, color = Aura.colors.primary)
        Icon(AuraIcons.Chevron, contentDescription = null, tint = AuraPalette.TextMuted, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun CompanionSection(companion: CompanionHudState, onAction: (HyperGamingAction) -> Unit) {
    AuraSection("Beside the game") {
        AuraSwitchRow("Who’s talking", companion.discordOverlayVisible, { onAction(HyperGamingAction.ToggleDiscordOverlay) })
        if (companion.discordOverlayVisible) Tile { SquadList(companion, onAction) }
        AuraSwitchRow("Walkthrough", companion.walkthroughVisible, { onAction(HyperGamingAction.ToggleWalkthroughGuide) })
        if (companion.walkthroughVisible) Tile { Walkthrough(companion, onAction) }
    }
}

@Composable
private fun Tile(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().clip(AuraTileShape).background(AuraPalette.Raised).padding(18.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    content = content,
)

@Composable
private fun SquadList(companion: CompanionHudState, onAction: (HyperGamingAction) -> Unit) {
    if (companion.squad.isEmpty()) Text("Nobody is in the channel.", style = MaterialTheme.typography.bodyMedium, color = AuraPalette.TextSecondary)
    companion.squad.forEach { member ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val talking = member.speaking && !member.muted
            Icon(
                if (member.muted) AuraIcons.VolumeOff else AuraIcons.Volume, contentDescription = null,
                tint = if (talking) AuraPalette.Success else AuraPalette.TextMuted, modifier = Modifier.size(22.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(member.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when { member.muted -> "Muted"; talking -> "Talking"; else -> member.gameLabel.ifEmpty { "Listening" } },
                    style = MaterialTheme.typography.bodySmall, color = AuraPalette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            AuraButton(
                if (member.muted) "Unmute" else "Mute", { onAction(HyperGamingAction.ToggleSquadMute(member.id)) },
                Modifier.semantics { contentDescription = "${if (member.muted) "Unmute" else "Mute"} ${member.displayName}" },
            )
        }
    }
}

@Composable
private fun Walkthrough(companion: CompanionHudState, onAction: (HyperGamingAction) -> Unit) {
    Text(companion.walkthroughTitle, style = MaterialTheme.typography.titleMedium)
    companion.walkthroughSteps.forEachIndexed { index, step ->
        val current = index == companion.activeStepIndex && !step.completed
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (step.completed) {
                    Icon(AuraIcons.Check, contentDescription = "Done", tint = AuraPalette.Success, modifier = Modifier.size(20.dp))
                } else {
                    Text("${index + 1}", style = MaterialTheme.typography.titleSmall, color = if (current) Aura.colors.primary else AuraPalette.TextMuted)
                }
            }
            Column {
                Text(step.title, style = MaterialTheme.typography.titleSmall, color = if (current) AuraPalette.TextPrimary else AuraPalette.TextSecondary)
                if (current && step.detail.isNotEmpty()) {
                    Text(step.detail, style = MaterialTheme.typography.bodyMedium, color = AuraPalette.TextSecondary)
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AuraButton("Previous step", { onAction(HyperGamingAction.PreviousWalkthrough) })
        AuraButton("Done, next", { onAction(HyperGamingAction.AdvanceWalkthrough) }, style = AuraButtonStyle.PRIMARY, enabled = !companion.allStepsCompleted)
    }
}
