package com.bloodaura.workspace.gaming

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.workspace.ui.AuraHudButton
import com.bloodaura.workspace.ui.AuraSectionLabel
import com.bloodaura.workspace.ui.AuraSelectablePill
import com.bloodaura.workspace.ui.AuraToggleChip
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.AuraPill
import kotlin.math.roundToInt

private fun formatTenths(value: Float): String {
    if (!value.isFinite() || value <= 0f) return "0.0"
    val tenths = (value * 10f).roundToInt()
    return "${tenths / 10}.${tenths % 10}"
}

/**
 * Additive-optics Hyper Gaming & Console Deck panel: 120 Hz lock, USB-C DP-In
 * source cards, live FPS / p99 frametime sparkline, gamepad badges, crosshair
 * customizer, Blood XR + cloud quick launcher, and companion HUD toggles.
 */
@Composable
fun HyperGamingPanel(
    state: HyperGamingState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val success = AuraPalette.Success
    val crosshairColor = Color(state.crosshair.colorArgb)
    AuraGlassSurface(
        modifier = modifier,
        accent = success,
        glow = 0.85f,
        opacity = 0.72f,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "⚡ HYPER GAMING",
                    style = MaterialTheme.typography.labelLarge,
                    color = success,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                AuraSelectablePill(
                    text = if (state.is120HzLocked) "120Hz LOCK" else "${state.refreshRateHz}Hz › LOCK 120",
                    selected = state.is120HzLocked,
                    accent = success,
                ) { onAction(HyperGamingAction.Lock120Hz) }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraPill(
                    text = "REFRESH ${state.refreshRateHz}Hz",
                    accent = success,
                    selected = state.refreshRateHz == AuraHardwareProfile.MAX_REFRESH_HZ,
                )
                AuraPill(
                    text = "X1S ${formatTenths(AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS)}ms MTP",
                    accent = AuraPalette.PrismCyan,
                    selected = true,
                )
                AuraPill(
                    text = "TARGET ${state.activeTargetLabel.uppercase()}",
                    accent = AuraPalette.Crimson,
                    selected = state.dpInConnected || state.activeCloudService != null || state.activeBloodXrGameId != null,
                )
                AuraPill(
                    text = if (state.gamepad.connected) {
                        "GAMEPAD ${state.gamepad.vendor.label.uppercase()}"
                    } else {
                        "GAMEPAD NONE"
                    },
                    accent = if (state.gamepad.connected) success else AuraPalette.TextMuted,
                    selected = state.gamepad.connected,
                )
                AuraPill(
                    text = if (state.crosshair.enabled) "CROSSHAIR ON" else "CROSSHAIR OFF",
                    accent = crosshairColor,
                    selected = state.crosshair.enabled,
                )
            }

            DpInSourceCards(state = state, onAction = onAction)

            LiveFpsSparkline(
                stats = state.frameStats,
                accent = success,
                frametimeColor = AuraPalette.PrismCyan,
            )

            GamepadStatusBadges(state = state, onAction = onAction)

            CrosshairCustomizer(state = state, onAction = onAction)

            GamingQuickLauncher(state = state, onAction = onAction)

            CompanionQuickLaunchRow(companion = state.companion, onAction = onAction)

            if (state.companion.discordOverlayVisible || state.companion.walkthroughVisible) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.companion.discordOverlayVisible) {
                        DiscordSquadHud(companion = state.companion, onAction = onAction)
                    }
                    if (state.companion.walkthroughVisible) {
                        WalkthroughGuidePanel(companion = state.companion, onAction = onAction)
                    }
                }
            }
        }
    }
}

/** Stateful convenience overload that collects engine state and dispatches intents. */
@Composable
fun HyperGamingPanel(
    engine: HyperGamingEngine,
    modifier: Modifier = Modifier,
) {
    val state by engine.state.collectAsState()
    HyperGamingPanel(
        state = state,
        onAction = { action -> engine.dispatch(action) },
        modifier = modifier,
    )
}

// ── Live FPS + p99 frametime sparkline ──────────────────────────────────────

@Composable
fun LiveFpsSparkline(
    stats: FramePacingStats,
    modifier: Modifier = Modifier,
    accent: Color = AuraPalette.Success,
    frametimeColor: Color = AuraPalette.PrismCyan,
) {
    val fpsSeries = stats.sparklineFps
    val frametimeSeries = stats.sparklineFrametimeMs
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AuraPill(
                text = if (stats.sampleCount == 0) "FPS --" else "FPS ${stats.currentFps}",
                accent = accent,
                selected = stats.currentFps >= 90,
            )
            AuraPill(
                text = "p95 ${formatTenths(stats.p95FrametimeMs)}ms",
                accent = frametimeColor,
                selected = stats.hasSamples && stats.p95FrametimeMs <= 12f,
            )
            AuraPill(
                text = "p99 ${formatTenths(stats.p99FrametimeMs)}ms",
                accent = frametimeColor,
                selected = stats.is120HzPaced,
            )
            AuraPill(
                text = "X1S ${formatTenths(stats.x1sMtpMs)}ms",
                accent = AuraPalette.Amber,
                selected = stats.hasSamples && stats.x1sMtpMs <= 4f,
            )
            AuraPill(
                text = "THERM ${stats.thermalLabel} ${(stats.thermalHeadroom * 100f).roundToInt()}%",
                accent = when {
                    stats.thermalHeadroom >= 0.6f -> AuraPalette.Success
                    stats.thermalHeadroom >= 0.3f -> AuraPalette.Amber
                    else -> AuraPalette.Crimson
                },
                selected = stats.hasSamples,
            )
        }
        val chartShape = RoundedCornerShape(10.dp)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(chartShape)
                .border(1.dp, accent.copy(alpha = 0.35f), chartShape),
        ) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            // Additive hairline grid (no opaque backdrop).
            val gridColor = AuraPalette.Hairline.copy(alpha = 0.35f)
            for (line in 1..3) {
                val y = h * line / 4f
                drawLine(
                    color = gridColor,
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = 1f,
                )
            }
            // 120 FPS reference line.
            val refY = h * 0.12f
            drawLine(
                color = accent.copy(alpha = 0.35f),
                start = Offset(0f, refY),
                end = Offset(w, refY),
                strokeWidth = 1f,
            )

            if (fpsSeries.size >= 2) {
                val maxFps = maxOf(120f, fpsSeries.maxOrNull() ?: 120f)
                val path = Path()
                fpsSeries.forEachIndexed { index, value ->
                    val x = w * index / (fpsSeries.size - 1)
                    val norm = (value / maxFps).coerceIn(0f, 1f)
                    val y = h - norm * (h - 4f) - 2f
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = accent,
                    style = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            if (frametimeSeries.size >= 2) {
                val maxFrameMs = maxOf(16.67f, frametimeSeries.maxOrNull() ?: 16.67f)
                val path = Path()
                frametimeSeries.forEachIndexed { index, value ->
                    val x = w * index / (frametimeSeries.size - 1)
                    val norm = (value / maxFrameMs).coerceIn(0f, 1f)
                    val y = h - norm * (h - 4f) - 2f
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = frametimeColor.copy(alpha = 0.85f),
                    style = Stroke(width = 1.4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AuraSectionLabel(
                text = "avg ${stats.avgFps.roundToInt()} FPS · min ${stats.minFps} · max ${stats.maxFps} · drops ${stats.droppedFrames} (${formatTenths(stats.dropRatePercent)}%)",
                color = AuraPalette.TextSecondary,
            )
            Spacer(Modifier.weight(1f))
            AuraSectionLabel(
                text = "${stats.sampleCount}/${HyperGamingEngine.WINDOW_SIZE} samples",
                color = AuraPalette.TextMuted,
            )
        }
        AuraSectionLabel(
            text = "— FPS sparkline   — p99 frametime ms   · 120Hz budget ${formatTenths(stats.frameBudgetMs)}ms",
            color = AuraPalette.TextMuted,
        )
    }
}

// ── USB-C DP-In source cards ────────────────────────────────────────────────

@Composable
fun DpInSourceCards(
    state: HyperGamingState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AuraSectionLabel("USB-C DP-IN SOURCES", AuraPalette.PrismCyan)
            Spacer(Modifier.weight(1f))
            AuraToggleChip(
                label = "AUTO-PROFILE",
                checked = state.autoProfileNegotiation,
                accent = AuraPalette.PrismCyan,
            ) { onAction(HyperGamingAction.SetAutoProfileNegotiation(!state.autoProfileNegotiation)) }
            AuraToggleChip(
                label = "8ms LOW-LATENCY",
                checked = state.dpInLowLatency,
                accent = AuraPalette.Success,
            ) { onAction(HyperGamingAction.SetDpInLowLatency(!state.dpInLowLatency)) }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ConsoleDeviceProfile.entries.forEach { profile ->
                DpInSourceCard(
                    profile = profile,
                    state = state,
                    onClick = { onAction(HyperGamingAction.SelectConsoleProfile(profile)) },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AuraPill(
                text = if (state.dpInConnected) {
                    "⬤ LIVE ${state.dpInSource?.name ?: "DP-In"} · ${state.dpInProfile?.refreshHz ?: 0}Hz"
                } else {
                    "○ NO DP-IN SIGNAL"
                },
                accent = if (state.dpInConnected) AuraPalette.Success else AuraPalette.TextMuted,
                selected = state.dpInConnected,
            )
            state.dpInProfile?.let { profile ->
                AuraPill(
                    text = "${profile.width}×${profile.height} · ${profile.latencyMs.roundToInt()}ms",
                    accent = AuraPalette.PrismCyan,
                    selected = true,
                )
                AuraPill(
                    text = if (profile.hdr) "HDR" else "SDR",
                    accent = AuraPalette.Amber,
                    selected = profile.hdr,
                )
            }
        }
        AuraSectionLabel(state.lastNegotiationSummary, AuraPalette.TextSecondary)
    }
}

@Composable
private fun DpInSourceCard(
    profile: ConsoleDeviceProfile,
    state: HyperGamingState,
    onClick: () -> Unit,
) {
    val selected = state.consoleProfile == profile
    val accent = when (profile) {
        ConsoleDeviceProfile.STEAM_DECK_1200P_120 -> AuraPalette.PrismCyan
        ConsoleDeviceProfile.PS5_1080P_120 -> AuraPalette.PrismCyan
        ConsoleDeviceProfile.XBOX_SERIES_1080P_120 -> AuraPalette.Success
        ConsoleDeviceProfile.SWITCH_1080P_60 -> AuraPalette.Crimson
        ConsoleDeviceProfile.MACBOOK_4K_60 -> AuraPalette.Amber
        ConsoleDeviceProfile.CLOUD_STREAMING -> AuraPalette.Violet
        ConsoleDeviceProfile.NATIVE_BLOOD_XR -> AuraPalette.Crimson
    }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .width(150.dp)
            .clip(shape)
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (selected) accent.copy(alpha = 0.95f) else AuraPalette.Hairline.copy(alpha = 0.75f),
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = profile.label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            text = "${profile.targetWidth}×${profile.targetHeight} · ${profile.targetRefreshHz}Hz",
            style = MaterialTheme.typography.labelSmall,
            color = AuraPalette.TextMuted,
            maxLines = 1,
        )
        Text(
            text = when {
                state.dpInConnected && selected ->
                    "● LIVE ${state.dpInProfile?.width ?: 0}×${state.dpInProfile?.height ?: 0}"
                profile.hdrPreferred -> "HDR · X1S 3ms MTP"
                profile.isPhysicalDpIn -> "USB-C DP Alt Mode"
                else -> "Built-in stream"
            },
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            maxLines = 1,
        )
    }
}

// ── Crosshair customizer + HUD overlay ──────────────────────────────────────

@Composable
fun CrosshairCustomizer(
    state: HyperGamingState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val crosshair = state.crosshair
    val neon = Color(crosshair.colorArgb)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AuraSectionLabel("CROSSHAIR HUD", neon)
            Spacer(Modifier.weight(1f))
            AuraToggleChip(
                label = "OVERLAY",
                checked = crosshair.enabled,
                accent = neon,
            ) { onAction(HyperGamingAction.ToggleCrosshair) }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CrosshairPreview(config = crosshair, modifier = Modifier.size(84.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CrosshairStyle.entries.forEach { style ->
                        AuraSelectablePill(
                            text = style.label,
                            selected = crosshair.style == style,
                            accent = neon,
                        ) { onAction(HyperGamingAction.SetCrosshairStyle(style)) }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    CrosshairConfig.NEON_COLORS.forEach { argb ->
                        val swatch = Color(argb)
                        val selected = (crosshair.colorArgb and 0xFFFFFFL) == (argb and 0xFFFFFFL)
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(swatch.copy(alpha = 0.85f))
                                .border(
                                    width = 1.5.dp,
                                    color = if (selected) AuraPalette.TextPrimary else swatch.copy(alpha = 0.6f),
                                    shape = CircleShape,
                                )
                                .clickable { onAction(HyperGamingAction.SetCrosshairColor(argb)) },
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AuraHudButton(label = "←", accent = neon) { onAction(HyperGamingAction.NudgeCrosshair(-4f, 0f)) }
                    AuraHudButton(label = "→", accent = neon) { onAction(HyperGamingAction.NudgeCrosshair(4f, 0f)) }
                    AuraHudButton(label = "↑", accent = neon) { onAction(HyperGamingAction.NudgeCrosshair(0f, -4f)) }
                    AuraHudButton(label = "↓", accent = neon) { onAction(HyperGamingAction.NudgeCrosshair(0f, 4f)) }
                    AuraHudButton(label = "RESET", accent = AuraPalette.TextMuted) {
                        onAction(HyperGamingAction.ResetCrosshair)
                    }
                }
            }
        }
        AuraSliderRow(
            label = "THICKNESS",
            valueText = "${formatTenths(crosshair.thickness)}px",
            value = crosshair.thickness,
            range = CrosshairConfig.MIN_THICKNESS..CrosshairConfig.MAX_THICKNESS,
            accent = neon,
        ) { onAction(HyperGamingAction.SetCrosshairThickness(it)) }
        AuraSliderRow(
            label = "OPACITY",
            valueText = "${(crosshair.opacity * 100f).roundToInt()}%",
            value = crosshair.opacity,
            range = CrosshairConfig.MIN_OPACITY..CrosshairConfig.MAX_OPACITY,
            accent = neon,
        ) { onAction(HyperGamingAction.SetCrosshairOpacity(it)) }
        AuraSectionLabel(
            text = "${crosshair.style.label.uppercase()} · ${crosshair.colorHex} · offset " +
                "${crosshair.offsetX.roundToInt()}, ${crosshair.offsetY.roundToInt()} · additive neon",
            color = AuraPalette.TextMuted,
        )
    }
}

@Composable
private fun AuraSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AuraSectionLabel(label, accent)
            Spacer(Modifier.weight(1f))
            AuraSectionLabel(valueText, AuraPalette.TextSecondary)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun CrosshairPreview(
    config: CrosshairConfig,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    val previewConfig = config.copy(enabled = true, offsetX = 0f, offsetY = 0f)
    Canvas(
        modifier = modifier
            .clip(shape)
            .border(1.dp, Color(config.colorArgb).copy(alpha = 0.45f), shape),
    ) {
        drawCrosshair(previewConfig, Offset(size.width / 2f, size.height / 2f))
    }
}

/**
 * Floating additive crosshair overlay. Pure black is transparent, so this can
 * be pinned to the center of the DP-In / cloud window as a HEAD_HUD layer.
 */
@Composable
fun CrosshairHudOverlay(
    config: CrosshairConfig,
    modifier: Modifier = Modifier.size(320.dp, 240.dp),
) {
    if (!config.enabled) return
    val normalized = config.normalized()
    Canvas(modifier = modifier) {
        val center = Offset(
            x = size.width / 2f + normalized.offsetX * density,
            y = size.height / 2f + normalized.offsetY * density,
        )
        drawCrosshair(normalized, center)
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

// ── Gamepad status badges + tuning ──────────────────────────────────────────

@Composable
fun GamepadStatusBadges(
    state: HyperGamingState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val gamepad = state.gamepad
    val accent = if (gamepad.connected) AuraPalette.Success else AuraPalette.TextMuted
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AuraSectionLabel("BT 5.3 GAMEPADS", accent)
            Spacer(Modifier.weight(1f))
            AuraPill(
                text = if (gamepad.connected) "⬤ ${gamepad.deviceName}" else "○ NO GAMEPAD",
                accent = accent,
                selected = gamepad.connected,
            )
            if (gamepad.connected) {
                gamepad.batteryPercent?.let { battery ->
                    AuraPill(
                        text = "BAT $battery%",
                        accent = if (battery > 20) AuraPalette.Success else AuraPalette.Crimson,
                        selected = true,
                    )
                }
                AuraHudButton(label = "DISCONNECT", accent = AuraPalette.TextMuted) {
                    onAction(HyperGamingAction.DisconnectGamepad)
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GamepadVendor.entries.forEach { vendor ->
                val selected = gamepad.connected && gamepad.vendor == vendor
                AuraSelectablePill(
                    text = vendor.label,
                    selected = selected,
                    accent = if (selected) AuraPalette.Success else AuraPalette.PrismCyan,
                ) {
                    if (gamepad.connected && gamepad.vendor == vendor) {
                        onAction(HyperGamingAction.DisconnectGamepad)
                    } else {
                        onAction(
                            HyperGamingAction.ConnectGamepad(
                                deviceName = demoGamepadName(vendor),
                                vendor = vendor,
                            ),
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GamepadAction.entries.forEach { action ->
                AuraPill(
                    text = "${action.label.uppercase()} = ${gamepad.mapping.buttonFor(action).label}",
                    accent = if (gamepad.activeAction == action) AuraPalette.Success else accent,
                    selected = gamepad.activeAction == action,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AuraHudButton(label = "DZ −", accent = AuraPalette.PrismCyan) {
                onAction(HyperGamingAction.SetGamepadDeadzone(gamepad.mapping.deadzone - 0.02f))
            }
            AuraPill(
                text = "DEADZONE ${(gamepad.mapping.deadzone * 100f).roundToInt()}%",
                accent = AuraPalette.PrismCyan,
                selected = true,
            )
            AuraHudButton(label = "DZ +", accent = AuraPalette.PrismCyan) {
                onAction(HyperGamingAction.SetGamepadDeadzone(gamepad.mapping.deadzone + 0.02f))
            }
            AuraHudButton(label = "TRIG −", accent = AuraPalette.Amber) {
                onAction(HyperGamingAction.SetTriggerThreshold(gamepad.mapping.triggerThreshold - 0.02f))
            }
            AuraPill(
                text = "TRIG ${(gamepad.mapping.triggerThreshold * 100f).roundToInt()}%",
                accent = AuraPalette.Amber,
                selected = true,
            )
            AuraHudButton(label = "TRIG +", accent = AuraPalette.Amber) {
                onAction(HyperGamingAction.SetTriggerThreshold(gamepad.mapping.triggerThreshold + 0.02f))
            }
            AuraHudButton(label = "RESET MAP", accent = AuraPalette.TextMuted) {
                onAction(HyperGamingAction.ResetGamepadMapping)
            }
        }
        AuraSectionLabel(
            text = if (gamepad.connected) {
                "${gamepad.vendor.label} · ${gamepad.mappingSummary}" +
                    (gamepad.activeAction?.let { " · INPUT ${it.label.uppercase()}" } ?: "")
            } else {
                "Tap a vendor badge to pair a Bluetooth 5.3 gamepad profile"
            },
            color = AuraPalette.TextMuted,
        )
    }
}

private fun demoGamepadName(vendor: GamepadVendor): String = when (vendor) {
    GamepadVendor.XBOX -> "Xbox Wireless Controller"
    GamepadVendor.DUALSENSE -> "DualSense Wireless Controller"
    GamepadVendor.SWITCH_PRO -> "Nintendo Switch Pro Controller"
    GamepadVendor.EIGHTBITDO -> "8BitDo Pro 2"
    GamepadVendor.GENERIC_HID -> "Bluetooth Gamepad"
}

// ── Blood XR + Cloud Gaming quick launcher ──────────────────────────────────

@Composable
fun GamingQuickLauncher(
    state: HyperGamingState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AuraSectionLabel("BLOOD XR NATIVE · 120Hz", AuraPalette.Crimson)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BLOOD_XR_QUICK_GAMES.forEach { game ->
                val selected = state.activeBloodXrGameId == game.worldId
                val accent = Color(game.accentArgb)
                val shape = RoundedCornerShape(12.dp)
                Column(
                    modifier = Modifier
                        .width(150.dp)
                        .clip(shape)
                        .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (selected) accent else accent.copy(alpha = 0.45f),
                            shape = shape,
                        )
                        .clickable { onAction(HyperGamingAction.QuickLaunchBloodXr(game.worldId)) }
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = game.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = AuraPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = game.tagline,
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextSecondary,
                        maxLines = 1,
                    )
                    Text(
                        text = "${game.targetFps} FPS · ${game.targetRefreshHz}Hz",
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        maxLines = 1,
                    )
                }
            }
        }
        AuraSectionLabel("CLOUD GAMING · LOW-LATENCY STREAM", AuraPalette.Violet)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CloudGamingService.entries.forEach { service ->
                val selected = state.activeCloudService == service
                val accent = Color(service.accentArgb)
                val shape = RoundedCornerShape(12.dp)
                Column(
                    modifier = Modifier
                        .width(160.dp)
                        .clip(shape)
                        .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (selected) accent else accent.copy(alpha = 0.45f),
                            shape = shape,
                        )
                        .clickable { onAction(HyperGamingAction.QuickLaunchCloud(service)) }
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = service.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = AuraPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = "${service.streamWidth}×${service.streamHeight} @ ${service.streamRefreshHz}Hz",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextSecondary,
                        maxLines = 1,
                    )
                    Text(
                        text = "${service.recommendedBitrateMbps} Mbps · ≤${service.latencyBudgetMs}ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        maxLines = 1,
                    )
                }
            }
        }
        state.lastQuickLaunch?.let { launch ->
            AuraSectionLabel(
                text = "LAST LAUNCH · ${launch.label} · ${launch.streamProfile?.label ?: "120Hz Blood XR"}",
                color = AuraPalette.TextMuted,
            )
        }
    }
}

// ── Companion HUDs: Discord squad + walkthrough side-panel ──────────────────

@Composable
fun CompanionQuickLaunchRow(
    companion: CompanionHudState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AuraSectionLabel("COMPANION HUDs", AuraPalette.TextMuted)
        AuraToggleChip(
            label = "DISCORD SQUAD (${companion.squad.size})",
            checked = companion.discordOverlayVisible,
            accent = AuraPalette.Violet,
        ) { onAction(HyperGamingAction.ToggleDiscordOverlay) }
        AuraToggleChip(
            label = "WALKTHROUGH GUIDE",
            checked = companion.walkthroughVisible,
            accent = AuraPalette.Amber,
        ) { onAction(HyperGamingAction.ToggleWalkthroughGuide) }
    }
}

@Composable
fun DiscordSquadHud(
    companion: CompanionHudState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val violet = AuraPalette.Violet
    AuraGlassSurface(
        modifier = modifier.width(260.dp),
        accent = violet,
        glow = 0.85f,
        opacity = 0.72f,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "🎧 DISCORD VOICE",
                    style = MaterialTheme.typography.labelLarge,
                    color = violet,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                AuraPill(
                    text = "${companion.speakingCount} LIVE",
                    accent = if (companion.speakingCount > 0) AuraPalette.Success else AuraPalette.TextMuted,
                    selected = companion.speakingCount > 0,
                )
            }
            AuraSectionLabel(companion.discordChannel, AuraPalette.TextSecondary)
            companion.squad.forEach { member ->
                val memberColor = Color(member.accentArgb)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (member.speaking && !member.muted) {
                                    AuraPalette.Success
                                } else {
                                    memberColor.copy(alpha = 0.5f)
                                },
                            ),
                    )
                    Text(
                        text = member.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (member.muted) AuraPalette.TextMuted else AuraPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    if (member.gameLabel.isNotEmpty()) {
                        Text(
                            text = member.gameLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = AuraPalette.TextMuted,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    AuraSelectablePill(
                        text = when {
                            member.muted -> "MUTED"
                            member.speaking -> "TALKING"
                            else -> "MUTE"
                        },
                        selected = member.muted,
                        accent = if (member.muted) AuraPalette.Crimson else AuraPalette.TextMuted,
                    ) { onAction(HyperGamingAction.ToggleSquadMute(member.id)) }
                }
            }
            AuraSectionLabel(
                text = "${companion.squad.size} squad · ${companion.mutedCount} muted · 4-mic beamforming",
                color = AuraPalette.TextMuted,
            )
        }
    }
}

@Composable
fun WalkthroughGuidePanel(
    companion: CompanionHudState,
    onAction: (HyperGamingAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val amber = AuraPalette.Amber
    AuraGlassSurface(
        modifier = modifier.width(280.dp),
        accent = amber,
        glow = 0.85f,
        opacity = 0.72f,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "📖 WALKTHROUGH",
                    style = MaterialTheme.typography.labelLarge,
                    color = amber,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                AuraPill(
                    text = "${companion.completedSteps}/${companion.walkthroughSteps.size}",
                    accent = amber,
                    selected = companion.completedSteps > 0,
                )
            }
            AuraSectionLabel(companion.walkthroughTitle, AuraPalette.TextSecondary)
            companion.walkthroughSteps.forEachIndexed { index, step ->
                val isActive = index == companion.activeStepIndex && !step.completed
                val stepColor = when {
                    step.completed -> AuraPalette.Success
                    isActive -> amber
                    else -> AuraPalette.TextMuted
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (step.completed) "✓" else "${index + 1}.",
                        style = MaterialTheme.typography.labelMedium,
                        color = stepColor,
                        fontWeight = FontWeight.Bold,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = step.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isActive || step.completed) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                        )
                        if (step.detail.isNotEmpty()) {
                            Text(
                                text = step.detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = AuraPalette.TextMuted,
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraHudButton(label = "BACK", accent = AuraPalette.TextMuted) {
                    onAction(HyperGamingAction.PreviousWalkthrough)
                }
                AuraHudButton(label = "DONE · NEXT", accent = amber, filled = true) {
                    onAction(HyperGamingAction.AdvanceWalkthrough)
                }
                Spacer(Modifier.weight(1f))
                AuraPill(
                    text = "${(companion.walkthroughProgress * 100f).roundToInt()}%",
                    accent = AuraPalette.Success,
                    selected = companion.allStepsCompleted,
                )
            }
        }
    }
}
