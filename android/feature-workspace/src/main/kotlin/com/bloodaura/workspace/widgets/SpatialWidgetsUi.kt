package com.bloodaura.workspace.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.AuraSlider
import com.bloodaura.ui.AuraToggle
import com.bloodaura.workspace.ui.dimmingName
import com.bloodaura.workspace.ui.horizontalScrollable
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** The frame every ambient widget shares. */
@Composable
private fun Widget(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    AuraPanel(modifier) {
        Row(
            Modifier.heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun Lead(icon: ImageVector, tint: Color = Aura.colors.primary) =
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))

@Composable
private fun TwoLines(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            detail, style = MaterialTheme.typography.bodySmall, color = AuraPalette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A clock that keeps itself current. */
@Composable
fun WorldClockWidget(timeZone: ZoneId = ZoneId.systemDefault(), use24Hour: Boolean = true, modifier: Modifier = Modifier) {
    val now by produceState(System.currentTimeMillis(), timeZone) {
        while (true) {
            value = System.currentTimeMillis()
            // Only minutes show, so once a minute is enough.
            delay(60_000L - value % 60_000L)
        }
    }
    WorldClockWidget(now, timeZone, use24Hour, modifier)
}

@Composable
fun WorldClockWidget(nowMillis: Long, timeZone: ZoneId = ZoneId.systemDefault(), use24Hour: Boolean = true, modifier: Modifier = Modifier) {
    val zoned = remember(nowMillis, timeZone) { Instant.ofEpochMilli(nowMillis).atZone(timeZone) }
    fun show(pattern: String) = zoned.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    Widget(modifier) {
        Text(show(if (use24Hour) "HH:mm" else "h:mm a"), style = MaterialTheme.typography.headlineSmall, maxLines = 1)
        TwoLines(timeZone.id.substringAfterLast('/').replace('_', ' '), show("EEEE, MMMM d"))
    }
}

/** "3 h 20 min left", "Charging at 42 W", or both. */
internal fun batteryDetail(telemetry: PuckTelemetrySnapshot, estimate: BatteryRuntimeEstimate?): String {
    if (telemetry.isCharging) return "Charging at ${telemetry.wattsCharging.roundToInt()} W"
    val hours = estimate?.hoursRemaining ?: telemetry.estimatedHoursLeft
    if (!hours.isFinite() || hours <= 0f) return "On battery"
    val minutes = (hours * 60).roundToInt()
    return if (minutes >= 60) "About ${minutes / 60} h ${minutes % 60} min left" else "About $minutes min left"
}

/** Puck battery, and a warning only when it is actually warm. */
@Composable
fun PuckTelemetryWidget(telemetry: PuckTelemetrySnapshot, estimate: BatteryRuntimeEstimate? = null, modifier: Modifier = Modifier) {
    val safe = remember(telemetry) { telemetry.sanitized() }
    val low = safe.batteryPct <= 20 && !safe.isCharging
    Widget(modifier) {
        Lead(if (safe.isCharging) AuraIcons.Bolt else AuraIcons.Battery, if (low) AuraPalette.Amber else AuraPalette.Success)
        TwoLines("${safe.batteryPct}%", batteryDetail(safe, estimate))
        if (safe.thermalState != PuckThermalState.NOMINAL) {
            Icon(AuraIcons.Alert, contentDescription = null, tint = AuraPalette.Amber, modifier = Modifier.size(20.dp))
            Text("Puck is ${safe.thermalState.label.lowercase()}", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Lens tint by hand, or matched to the light in the room. */
@Composable
fun AmbientLuxDimmerWidget(
    lux: Float,
    level: Int,
    auto: Boolean,
    modifier: Modifier = Modifier,
    onLevelChange: (Int) -> Unit = {},
    onAutoToggle: (Boolean) -> Unit = {},
) {
    val light = if (lux.isFinite()) lux.coerceAtLeast(0f).roundToInt() else 0
    Widget(modifier) {
        Lead(AuraIcons.Lens)
        TwoLines("Lens tint", String.format(Locale.getDefault(), "Room light %,d lux", light))
        AuraSlider(
            "Lens tint", level.coerceIn(0, 5).toFloat(), 0f..5f, { dimmingName(it.roundToInt()) },
            { onLevelChange(it.roundToInt()) }, Modifier.width(240.dp), showLabel = false,
        )
        AuraToggle("Match the room", auto, onAutoToggle)
    }
}

@Composable
fun BoseNowPlayingWidget(
    title: String,
    artist: String? = null,
    isPlaying: Boolean = false,
    positionSec: Double = 0.0,
    durationSec: Double = 0.0,
    onPlayPause: () -> Unit = {},
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val known = title.isNotBlank()
    val done = if (durationSec > 0.0 && positionSec.isFinite()) (positionSec / durationSec).coerceIn(0.0, 1.0).toFloat() else 0f
    Widget(modifier) {
        Lead(AuraIcons.Speaker)
        Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TwoLines(title.trim().ifEmpty { "Nothing playing" }, artist?.trim().orEmpty().ifEmpty { if (isPlaying) "Playing" else "Paused" })
            if (durationSec > 0.0) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(AuraPalette.Line)) {
                    Box(Modifier.fillMaxWidth(done).height(4.dp).background(Aura.colors.primary))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            AuraIconButton(AuraIcons.Previous, "Previous", onPrevious, enabled = known)
            AuraIconButton(
                if (isPlaying) AuraIcons.Pause else AuraIcons.Play, if (isPlaying) "Pause" else "Play", onPlayPause,
                tint = AuraPalette.TextPrimary, fill = AuraPalette.High, enabled = known,
            )
            AuraIconButton(AuraIcons.Next, "Next", onNext, enabled = known)
        }
    }
}

@Composable
fun DevStatusTickerWidget(items: List<String>, healthy: Boolean = true, modifier: Modifier = Modifier) {
    Widget(modifier) {
        Lead(if (healthy) AuraIcons.Code else AuraIcons.Alert, if (healthy) AuraPalette.Success else AuraPalette.Amber)
        TwoLines(
            if (healthy) "All good" else "Needs a look",
            items.joinToString(", ").ifEmpty { "Nothing to report" },
            Modifier.widthIn(max = 420.dp),
        )
    }
}

@Composable
fun SmartHomeLightsWidget(devices: List<SmartHomeDevice>, onToggle: (SmartHomeDevice) -> Unit = {}, modifier: Modifier = Modifier) {
    Widget(modifier) {
        Lead(AuraIcons.Lightbulb)
        if (devices.isEmpty()) {
            TwoLines("No lights yet", "Connect Home Assistant to see them here.")
        } else {
            Row(
                Modifier.horizontalScrollable(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                devices.forEach { device ->
                    val safe = remember(device) { device.sanitized() }
                    AuraToggle(
                        if (safe.isOn && safe.supportsBrightness) "${safe.name} ${safe.brightnessPct}%" else safe.name,
                        safe.isOn, { onToggle(safe) }, icon = if (safe.isScene) AuraIcons.Sun else AuraIcons.Lightbulb,
                    )
                }
            }
        }
    }
}

/** Where a heads-up corner sits on screen. */
fun HudCorner.toAlignment(): Alignment = when (this) {
    HudCorner.TOP_START -> Alignment.TopStart
    HudCorner.TOP_END -> Alignment.TopEnd
    HudCorner.BOTTOM_START -> Alignment.BottomStart
    HudCorner.BOTTOM_END -> Alignment.BottomEnd
}

/** Draws any [SpatialWidgetState] by kind. Placement belongs to the host layout. */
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
    val shown = remember(widget) { widget.normalized() }
    val host = modifier.alpha(shown.opacity).scale(shown.scale)
    when (shown.kind) {
        SpatialWidgetKind.WORLD_CLOCK -> WorldClockWidget(timeZone, use24Hour, host)
        SpatialWidgetKind.PUCK_TELEMETRY -> PuckTelemetryWidget(telemetry, estimate, host)
        SpatialWidgetKind.AMBIENT_LUX_DIMMER -> AmbientLuxDimmerWidget(lux, dimmingLevel, autoDimming, host, onDimLevelChange, onAutoDimmingToggle)
        SpatialWidgetKind.BOSE_NOW_PLAYING -> BoseNowPlayingWidget(
            nowPlaying.title, nowPlaying.artist, nowPlaying.isPlaying, nowPlaying.positionSec, nowPlaying.durationSec,
            onPlayPause, onPrevious, onNext, host,
        )
        SpatialWidgetKind.DEV_STATUS_TICKER -> DevStatusTickerWidget(devStatusItems, devStatusHealthy, host)
        SpatialWidgetKind.SMART_HOME_LIGHTS -> SmartHomeLightsWidget(smartHomeDevices, onSmartHomeToggle, host)
    }
}
