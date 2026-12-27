package com.bloodaura.workspace.widgets

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.bloodaura.core.hardware.ElectrochromicDimmerController
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.AuraTheme
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-black additive-optics micro-widget pills for XREAL Aura.
 *
 * Every widget is a luminous capsule on `#000000` (which renders as clear air
 * through the X Prism optical see-through lenses). There are zero drop shadows
 * or opaque backdrops; separation comes from a crisp 1.5dp crimson / cyan /
 * amber rim.
 */

/** Base capsule shared by every ambient micro-widget. */
@Composable
fun SpatialWidgetPill(
    modifier: Modifier = Modifier,
    accent: Color = AuraPalette.Crimson,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        modifier = modifier
            .clip(shape)
            .background(AuraPalette.PureBlack)
            .border(width = 1.5.dp, color = accent.copy(alpha = 0.9f), shape = shape)
            .then(clickModifier)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

// ── 1. World Clock ───────────────────────────────────────────────────────────

/** Live ticking world clock complication. */
@Composable
fun WorldClockWidget(
    timeZone: ZoneId = ZoneId.systemDefault(),
    use24Hour: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val now by produceState(initialValue = System.currentTimeMillis(), timeZone, use24Hour) {
        while (true) {
            val current = System.currentTimeMillis()
            value = current
            delay((1000L - current % 1000L).coerceAtLeast(16L))
        }
    }
    WorldClockWidget(
        nowMillis = now,
        timeZone = timeZone,
        use24Hour = use24Hour,
        modifier = modifier,
    )
}

/** Stateless world clock pill (deterministic for previews + tests). */
@Composable
fun WorldClockWidget(
    nowMillis: Long,
    timeZone: ZoneId = ZoneId.systemDefault(),
    use24Hour: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val zoned = remember(nowMillis, timeZone) { Instant.ofEpochMilli(nowMillis).atZone(timeZone) }
    val timeText = remember(zoned, use24Hour) {
        zoned.format(DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm", Locale.US))
    }
    val secondsText = remember(zoned) { zoned.format(DateTimeFormatter.ofPattern("ss", Locale.US)) }
    val dateText = remember(zoned) {
        zoned.format(DateTimeFormatter.ofPattern("EEE · MMM d", Locale.US)).uppercase(Locale.US)
    }
    val zoneLabel = remember(timeZone) {
        timeZone.id.substringAfterLast('/').replace('_', ' ').uppercase(Locale.US)
    }
    SpatialWidgetPill(modifier = modifier, accent = AuraPalette.PrismCyan) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(AuraPalette.PrismCyan),
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = "WORLD CLOCK · $zoneLabel",
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.titleMedium,
                    color = AuraPalette.TextPrimary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = ":$secondsText",
                    style = MaterialTheme.typography.labelMedium,
                    color = AuraPalette.PrismCyan,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 1.dp),
                )
                Text(
                    text = dateText,
                    style = MaterialTheme.typography.labelSmall,
                    color = AuraPalette.TextSecondary,
                    modifier = Modifier.padding(bottom = 2.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

// ── 2. Puck Telemetry ────────────────────────────────────────────────────────

/**
 * Puck battery / 57W PD / thermal gauge: 34.84 Wh battery ring, charging watts,
 * X1S temperature, RAM usage, live panel count and estimated hours remaining.
 */
@Composable
fun PuckTelemetryWidget(
    telemetry: PuckTelemetrySnapshot,
    estimate: BatteryRuntimeEstimate? = null,
    modifier: Modifier = Modifier,
) {
    val safe = remember(telemetry) { telemetry.sanitized() }
    val accent = when {
        safe.thermalState == PuckThermalState.CRITICAL || safe.batteryPct <= 15 -> AuraPalette.Crimson
        safe.thermalState == PuckThermalState.HOT || safe.batteryPct <= 35 -> AuraPalette.Amber
        safe.isCharging -> AuraPalette.PrismCyan
        else -> AuraPalette.Success
    }
    val thermalColor = when (safe.thermalState) {
        PuckThermalState.NOMINAL -> AuraPalette.Success
        PuckThermalState.WARM -> AuraPalette.Amber
        PuckThermalState.HOT, PuckThermalState.CRITICAL -> AuraPalette.Crimson
    }
    val hours = estimate?.hoursRemaining ?: safe.estimatedHoursLeft
    val runtimeLabel = if (hours.isFinite() && hours > 0f) {
        "~${BatteryRuntimeEstimate.formatHoursMinutes(hours)}"
    } else {
        "--"
    }
    SpatialWidgetPill(modifier = modifier, accent = accent) {
        Canvas(modifier = Modifier.size(30.dp)) {
            val stroke = 3.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = accent.copy(alpha = 0.20f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (safe.batteryFraction > 0f) {
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = 360f * safe.batteryFraction,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "${safe.batteryPct}%",
                    style = MaterialTheme.typography.titleMedium,
                    color = AuraPalette.TextPrimary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (safe.isCharging) {
                        "⚡ ${formatWatts(safe.wattsCharging)}W / ${PuckTelemetrySnapshot.MAX_CHARGE_WATTS.roundToInt()}W PD"
                    } else {
                        "ON BATTERY"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (safe.isCharging) AuraPalette.PrismCyan else AuraPalette.TextMuted,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Text(
                text = "X1S ${safe.x1sTempC.roundToInt()}°C · RAM " +
                    "${String.format(Locale.US, "%.1f", safe.ramUsedGb)}/${PuckTelemetrySnapshot.MAX_RAM_GB.roundToInt()}GB · " +
                    "${safe.activePanels} PANELS",
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
                maxLines = 1,
            )
        }
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = runtimeLabel,
                style = MaterialTheme.typography.titleSmall,
                color = AuraPalette.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Text(
                text = if (estimate != null) {
                    "${safe.thermalState.label.uppercase(Locale.US)} · " +
                        "${String.format(Locale.US, "%.1f", estimate.drainWatts)}W"
                } else {
                    safe.thermalState.label.uppercase(Locale.US)
                },
                style = MaterialTheme.typography.labelSmall,
                color = thermalColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

// ── 3. Ambient Lux Auto-Dimmer ───────────────────────────────────────────────

/**
 * Ambient lux read-out with automatic electrochromic tint suggestion and a
 * compact 0..5 dimming slider. Auto mode follows the lux curve in
 * [ElectrochromicDimmerController].
 */
@Composable
fun AmbientLuxDimmerWidget(
    lux: Float,
    level: Int,
    auto: Boolean,
    modifier: Modifier = Modifier,
    recommendedLevel: Int = ElectrochromicDimmerController.levelForLux(lux),
    onLevelChange: (Int) -> Unit = {},
    onAutoToggle: (Boolean) -> Unit = {},
) {
    val safeLux = if (lux.isFinite()) lux.coerceAtLeast(0f) else 0f
    val safeLevel = level.coerceIn(
        ElectrochromicDimmerController.MIN_LEVEL,
        ElectrochromicDimmerController.MAX_LEVEL,
    )
    val luxLabel = if (safeLux >= 100f) {
        String.format(Locale.US, "%,.0f lx", safeLux)
    } else {
        String.format(Locale.US, "%.1f lx", safeLux)
    }
    SpatialWidgetPill(modifier = modifier, accent = AuraPalette.Amber) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "AMBIENT LUX",
                    style = MaterialTheme.typography.labelSmall,
                    color = AuraPalette.TextMuted,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = luxLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = AuraPalette.Amber,
                    fontWeight = FontWeight.SemiBold,
                )
                WidgetToggleChip(
                    label = "AUTO",
                    checked = auto,
                    accent = AuraPalette.Amber,
                    onClick = { onAutoToggle(!auto) },
                )
                Text(
                    text = if (auto) {
                        "AUTO → L${recommendedLevel.coerceIn(0, 5)}"
                    } else {
                        "MANUAL"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AuraPalette.TextSecondary,
                    maxLines = 1,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "TINT",
                    style = MaterialTheme.typography.labelSmall,
                    color = AuraPalette.TextMuted,
                )
                Slider(
                    value = safeLevel.toFloat(),
                    onValueChange = { onLevelChange(it.roundToInt().coerceIn(0, 5)) },
                    valueRange = 0f..5f,
                    steps = 4,
                    colors = SliderDefaults.colors(
                        thumbColor = AuraPalette.Amber,
                        activeTrackColor = AuraPalette.Amber,
                        inactiveTrackColor = AuraPalette.Amber.copy(alpha = 0.22f),
                    ),
                    modifier = Modifier
                        .width(112.dp)
                        .height(24.dp),
                )
                Text(
                    text = "L$safeLevel/5",
                    style = MaterialTheme.typography.labelSmall,
                    color = AuraPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

// ── 4. Bose Now Playing ──────────────────────────────────────────────────────

/** Bose spatial now-playing pill with animated mini equalizer bars. */
@Composable
fun BoseNowPlayingWidget(
    title: String,
    artist: String? = null,
    isPlaying: Boolean = false,
    positionSec: Double = 0.0,
    durationSec: Double = 0.0,
    eqPresetLabel: String? = null,
    volumePercent: Int = 70,
    onPlayPause: () -> Unit = {},
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "bose-bars")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "bose-phase",
    )
    val progress = if (durationSec.isFinite() && durationSec > 0.0 && positionSec.isFinite()) {
        (positionSec / durationSec).coerceIn(0.0, 1.0).toFloat()
    } else {
        0f
    }
    val subtitle = buildString {
        append("BOSE")
        artist?.trim()?.takeIf { it.isNotEmpty() }?.let { append(" · ${it.uppercase(Locale.US)}") }
        eqPresetLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { append(" · ${it.uppercase(Locale.US)}") }
        append(" · ${volumePercent.coerceIn(0, 100)}%")
    }
    SpatialWidgetPill(
        modifier = modifier,
        accent = AuraPalette.Crimson,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Canvas(
            modifier = Modifier
                .width(28.dp)
                .height(22.dp),
        ) {
            val barCount = 5
            val gap = size.width / (barCount * 2f - 1f)
            for (i in 0 until barCount) {
                val shape = when (i) {
                    0, 4 -> 0.42f
                    1, 3 -> 0.72f
                    else -> 1f
                }
                val wave = if (isPlaying) {
                    val angle = phase * 2.0 * PI + i * 1.1
                    0.55f + 0.45f * sin(angle).toFloat()
                } else {
                    0.30f + 0.12f * shape
                }
                val barHeight = (size.height * shape * wave).coerceIn(size.height * 0.14f, size.height)
                val x = gap / 2f + i * gap * 2f
                drawLine(
                    color = AuraPalette.PrismCyan.copy(alpha = if (isPlaying) 1f else 0.55f),
                    start = Offset(x, (size.height - barHeight) / 2f),
                    end = Offset(x, (size.height + barHeight) / 2f),
                    strokeWidth = gap,
                    cap = StrokeCap.Round,
                )
            }
        }
        Column(
            modifier = Modifier.widthIn(min = 118.dp, max = 210.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title.trim().ifEmpty { "Nothing Playing" },
                style = MaterialTheme.typography.titleSmall,
                color = AuraPalette.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(AuraPalette.PrismCyan.copy(alpha = 0.20f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(if (isPlaying) AuraPalette.PrismCyan else AuraPalette.TextMuted),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            WidgetIconButton(label = "⏮", accent = AuraPalette.TextSecondary, onClick = onPrevious)
            WidgetIconButton(
                label = if (isPlaying) "⏸" else "▶",
                accent = AuraPalette.Crimson,
                onClick = onPlayPause,
                highlighted = true,
            )
            WidgetIconButton(label = "⏭", accent = AuraPalette.TextSecondary, onClick = onNext)
        }
    }
}

// ── 5. Dev Status Ticker ─────────────────────────────────────────────────────

/** Single-line developer / build / hardware status ticker. */
@Composable
fun DevStatusTickerWidget(
    items: List<String>,
    healthy: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val accent = if (healthy) AuraPalette.Success else AuraPalette.Amber
    val ticker = if (items.isEmpty()) "SYSTEM NOMINAL" else items.joinToString("  ·  ")
    SpatialWidgetPill(modifier = modifier, accent = accent) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Text(
            text = "DEV",
            style = MaterialTheme.typography.labelSmall,
            color = AuraPalette.TextMuted,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = ticker,
            style = MaterialTheme.typography.labelMedium,
            color = AuraPalette.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 360.dp),
        )
    }
}

// ── 6. Smart Home Room Light Chips ───────────────────────────────────────────

/** Home Assistant room chips with RGB glow, brightness bar and scene state. */
@Composable
fun SmartHomeLightsWidget(
    devices: List<SmartHomeDevice>,
    onToggle: (SmartHomeDevice) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    SpatialWidgetPill(modifier = modifier, accent = AuraPalette.Violet) {
        Text(
            text = "HOME",
            style = MaterialTheme.typography.labelSmall,
            color = AuraPalette.TextMuted,
            fontWeight = FontWeight.Bold,
        )
        if (devices.isEmpty()) {
            Text(
                text = "NO HOME ASSISTANT ENTITIES",
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
            )
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                devices.forEach { device ->
                    SmartHomeLightChip(device = device, onToggle = onToggle)
                }
            }
        }
    }
}

/** Individual Home Assistant room light / scene chip. */
@Composable
fun SmartHomeLightChip(
    device: SmartHomeDevice,
    onToggle: (SmartHomeDevice) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val safe = remember(device) { device.sanitized() }
    val lampColor = Color(
        red = safe.color.red / 255f,
        green = safe.color.green / 255f,
        blue = safe.color.blue / 255f,
        alpha = 1f,
    )
    val activeColor = if (safe.isScene) AuraPalette.Violet else lampColor
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (safe.isOn) activeColor.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (safe.isOn) activeColor.copy(alpha = 0.92f) else AuraPalette.Hairline.copy(alpha = 0.85f),
                shape = shape,
            )
            .clickable { onToggle(safe) }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (safe.isOn) activeColor else AuraPalette.Hairline),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = safe.name,
                style = MaterialTheme.typography.labelSmall,
                color = if (safe.isOn) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
                fontWeight = if (safe.isOn) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (safe.isOn && !safe.isScene) {
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(activeColor.copy(alpha = 0.22f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(safe.brightnessPct.coerceIn(0, 100) / 100f)
                            .fillMaxHeight()
                            .background(activeColor),
                    )
                }
            } else if (safe.isOn && safe.isScene) {
                Text(
                    text = "SCENE ACTIVE",
                    style = MaterialTheme.typography.labelSmall,
                    color = activeColor,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Compact brightness slider for an expanded smart-home light control. */
@Composable
fun SmartHomeBrightnessSlider(
    device: SmartHomeDevice,
    onBrightnessChange: (SmartHomeDevice, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val safe = remember(device) { device.sanitized() }
    if (!safe.supportsBrightness) return
    val lampColor = Color(
        red = safe.color.red / 255f,
        green = safe.color.green / 255f,
        blue = safe.color.blue / 255f,
        alpha = 1f,
    )
    SpatialWidgetPill(
        modifier = modifier,
        accent = if (safe.isOn) lampColor else AuraPalette.TextMuted,
    ) {
        Text(
            text = safe.name.uppercase(Locale.US),
            style = MaterialTheme.typography.labelSmall,
            color = AuraPalette.TextMuted,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Slider(
            value = safe.brightnessPct.toFloat(),
            onValueChange = { onBrightnessChange(safe, it.roundToInt().coerceIn(0, 100)) },
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(
                thumbColor = lampColor,
                activeTrackColor = lampColor,
                inactiveTrackColor = lampColor.copy(alpha = 0.22f),
            ),
            modifier = Modifier
                .width(128.dp)
                .height(24.dp),
        )
        Text(
            text = "${safe.brightnessPct}%",
            style = MaterialTheme.typography.labelSmall,
            color = AuraPalette.TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// ── Host dispatcher ──────────────────────────────────────────────────────────

/** Maps a HUD corner to Compose alignment for overlay placement. */
fun HudCorner.toAlignment(): Alignment = when (this) {
    HudCorner.TOP_START -> Alignment.TopStart
    HudCorner.TOP_END -> Alignment.TopEnd
    HudCorner.BOTTOM_START -> Alignment.BottomStart
    HudCorner.BOTTOM_END -> Alignment.BottomEnd
}

/**
 * Renders any [SpatialWidgetState] by kind with its normalized opacity and
 * scale applied. HUD/world/dock positioning is owned by the host layout using
 * [SpatialWidgetState.placement].
 */
@Composable
fun SpatialWidgetHost(
    widget: SpatialWidgetState,
    telemetry: PuckTelemetrySnapshot = PuckTelemetrySnapshot(),
    estimate: BatteryRuntimeEstimate? = null,
    timeZone: ZoneId = ZoneId.systemDefault(),
    use24Hour: Boolean = true,
    lux: Float = 0f,
    dimmingLevel: Int = 2,
    autoDimming: Boolean = false,
    nowPlaying: NowPlayingSnapshot = NowPlayingSnapshot(),
    devStatusItems: List<String> = emptyList(),
    devStatusHealthy: Boolean = true,
    smartHomeDevices: List<SmartHomeDevice> = emptyList(),
    onDimLevelChange: (Int) -> Unit = {},
    onAutoDimmingToggle: (Boolean) -> Unit = {},
    onPlayPause: () -> Unit = {},
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
    onSmartHomeToggle: (SmartHomeDevice) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!widget.visible) return
    val normalized = remember(widget) { widget.normalized() }
    val hostModifier = modifier
        .alpha(normalized.opacity)
        .scale(normalized.scale)
    when (normalized.kind) {
        SpatialWidgetKind.WORLD_CLOCK -> WorldClockWidget(
            timeZone = timeZone,
            use24Hour = use24Hour,
            modifier = hostModifier,
        )
        SpatialWidgetKind.PUCK_TELEMETRY -> PuckTelemetryWidget(
            telemetry = telemetry,
            estimate = estimate,
            modifier = hostModifier,
        )
        SpatialWidgetKind.AMBIENT_LUX_DIMMER -> AmbientLuxDimmerWidget(
            lux = lux,
            level = dimmingLevel,
            auto = autoDimming,
            onLevelChange = onDimLevelChange,
            onAutoToggle = onAutoDimmingToggle,
            modifier = hostModifier,
        )
        SpatialWidgetKind.BOSE_NOW_PLAYING -> BoseNowPlayingWidget(
            title = nowPlaying.title,
            artist = nowPlaying.artist,
            isPlaying = nowPlaying.isPlaying,
            positionSec = nowPlaying.positionSec,
            durationSec = nowPlaying.durationSec,
            eqPresetLabel = nowPlaying.eqPresetLabel,
            volumePercent = nowPlaying.volumePercent,
            onPlayPause = onPlayPause,
            onPrevious = onPrevious,
            onNext = onNext,
            modifier = hostModifier,
        )
        SpatialWidgetKind.DEV_STATUS_TICKER -> DevStatusTickerWidget(
            items = devStatusItems,
            healthy = devStatusHealthy,
            modifier = hostModifier,
        )
        SpatialWidgetKind.SMART_HOME_LIGHTS -> SmartHomeLightsWidget(
            devices = smartHomeDevices,
            onToggle = onSmartHomeToggle,
            modifier = hostModifier,
        )
    }
}

// ── Small local primitives ───────────────────────────────────────────────────

@Composable
private fun WidgetToggleChip(
    label: String,
    checked: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (checked) accent.copy(alpha = 0.18f) else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (checked) accent.copy(alpha = 0.92f) else AuraPalette.Hairline.copy(alpha = 0.85f),
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "${if (checked) "●" else "○"} $label",
            style = MaterialTheme.typography.labelSmall,
            color = if (checked) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
            fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun WidgetIconButton(
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (highlighted) accent.copy(alpha = 0.18f) else Color.Transparent)
            .border(1.dp, accent.copy(alpha = if (highlighted) 0.9f else 0.5f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            maxLines = 1,
        )
    }
}

private fun formatWatts(watts: Float): String =
    if (kotlin.math.abs(watts - watts.roundToInt()) < 0.05f) {
        watts.roundToInt().toString()
    } else {
        String.format(Locale.US, "%.1f", watts)
    }

// ── Previews ─────────────────────────────────────────────────────────────────

@Preview(name = "Ambient Widgets Gallery", showBackground = true, backgroundColor = 0xFF000000, widthDp = 560, heightDp = 380)
@Composable
private fun SpatialWidgetsGalleryPreview() {
    val telemetry = PuckTelemetrySnapshot.fromSensors(
        batteryPct = 78,
        wattsCharging = 42f,
        x1sTempC = 46f,
        ramUsedGb = 5.4f,
        activePanels = 3,
    )
    val inputs = BatteryDrainInputs(
        refreshRateHz = 90,
        brightnessPercent = 80,
        dimmingLevel = 2,
        activePanels = 3,
        neuttsUsage = NeuttsUsage.SPEAKING,
    )
    AuraTheme {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WorldClockWidget(
                nowMillis = 1_735_000_000_000L,
                timeZone = ZoneId.of("America/Los_Angeles"),
            )
            PuckTelemetryWidget(
                telemetry = telemetry,
                estimate = AuraBatteryEstimator.estimate(inputs, telemetry.batteryPct),
            )
            AmbientLuxDimmerWidget(lux = 320f, level = 2, auto = true)
            BoseNowPlayingWidget(
                title = "Midnight City",
                artist = "M83",
                isPlaying = true,
                positionSec = 93.0,
                durationSec = 243.0,
                eqPresetLabel = "Bose Spatial",
            )
            DevStatusTickerWidget(
                items = listOf("X1S 3ms", "120Hz", "12 APPS · 5 LIVE"),
            )
            SmartHomeLightsWidget(devices = SmartHomeDevice.DEFAULT_ROOM_LIGHTS)
        }
    }
}
