package com.bloodaura.workspace.widgets

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Floating 3D ambient widget & live complication data model for XREAL Aura.
 *
 * Everything here is pure Kotlin (no Android / Compose imports) so the
 * estimator, placement rules and Home Assistant payload builders can be
 * exercised from fast JVM unit tests and shared with the Compose layer.
 */

/** Every ambient micro-widget kind that can float in the Aura spatial shell. */
enum class SpatialWidgetKind(val wire: String, val label: String) {
    WORLD_CLOCK("world_clock", "World Clock"),
    PUCK_TELEMETRY("puck_telemetry", "Puck Telemetry"),
    AMBIENT_LUX_DIMMER("ambient_lux_dimmer", "Ambient Lux Dimmer"),
    BOSE_NOW_PLAYING("bose_now_playing", "Bose Now Playing"),
    DEV_STATUS_TICKER("dev_status_ticker", "Dev Status Ticker"),
    SMART_HOME_LIGHTS("smart_home_lights", "Smart Home Lights"),
    ;

    val defaultTitle: String get() = label

    /**
     * Ergonomic default anchor for each widget:
     *  - clocks / telemetry live in the top HUD corners of the 54° × 34° comfort cone,
     *  - dimmer / status ticker sit in the lower corners (clear of the focused app),
     *  - Bose now-playing dock-attaches to the orbital bottom dock,
     *  - smart-home room chips are world-pinned on the room wall.
     */
    val defaultPlacement: WidgetPlacement
        get() = when (this) {
            WORLD_CLOCK -> WidgetPlacement.Hud(corner = HudCorner.TOP_START, marginDp = 10, slot = 0)
            PUCK_TELEMETRY -> WidgetPlacement.Hud(corner = HudCorner.TOP_END, marginDp = 10, slot = 0)
            AMBIENT_LUX_DIMMER -> WidgetPlacement.Hud(corner = HudCorner.BOTTOM_START, marginDp = 12, slot = 1)
            BOSE_NOW_PLAYING -> WidgetPlacement.DockAttached(slot = 0, edge = DockEdge.BOTTOM)
            DEV_STATUS_TICKER -> WidgetPlacement.Hud(corner = HudCorner.BOTTOM_END, marginDp = 10, slot = 1)
            SMART_HOME_LIGHTS -> WidgetPlacement.WorldPinned(
                anchorId = "room-wall",
                xMeters = 0.55f,
                yMeters = 0.15f,
                zMeters = 1.6f,
            )
        }

    companion object {
        fun fromWire(raw: String?): SpatialWidgetKind? {
            val normalized = raw?.trim()?.lowercase(Locale.US)?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase(Locale.US) == normalized }
        }
    }
}

/** Corner anchor for HUD-attached ambient widgets. */
enum class HudCorner(val wire: String, val label: String) {
    TOP_START("top_start", "Top Left"),
    TOP_END("top_end", "Top Right"),
    BOTTOM_START("bottom_start", "Bottom Left"),
    BOTTOM_END("bottom_end", "Bottom Right"),
    ;

    companion object {
        fun fromWire(raw: String?): HudCorner? {
            val normalized = raw?.trim()?.lowercase(Locale.US)?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase(Locale.US) == normalized }
        }
    }
}

/** Edge of the orbital dock a widget can attach to. */
enum class DockEdge(val wire: String, val label: String) {
    BOTTOM("bottom", "Bottom"),
    LEFT("left", "Left"),
    RIGHT("right", "Right"),
    TOP("top", "Top"),
}

/**
 * Where a floating widget lives in Aura's mixed-reality space:
 *  - [Hud]: pinned to a corner of the user's additive HUD,
 *  - [WorldPinned]: anchored to a 6DoF world position (room-locked),
 *  - [DockAttached]: riding along with the orbital bottom dock.
 */
sealed interface WidgetPlacement {
    data class Hud(
        val corner: HudCorner = HudCorner.TOP_END,
        val marginDp: Int = 12,
        val slot: Int = 0,
    ) : WidgetPlacement

    data class WorldPinned(
        val anchorId: String = "room-wall",
        val xMeters: Float = 0.55f,
        val yMeters: Float = 0.15f,
        val zMeters: Float = 1.6f,
        val yawDeg: Float = 0f,
        val pitchDeg: Float = 0f,
    ) : WidgetPlacement

    data class DockAttached(
        val slot: Int = 0,
        val edge: DockEdge = DockEdge.BOTTOM,
    ) : WidgetPlacement
}

val WidgetPlacement.isHud: Boolean get() = this is WidgetPlacement.Hud

val WidgetPlacement.isWorldPinned: Boolean get() = this is WidgetPlacement.WorldPinned

val WidgetPlacement.isDockAttached: Boolean get() = this is WidgetPlacement.DockAttached

val WidgetPlacement.label: String
    get() = when (this) {
        is WidgetPlacement.Hud -> "HUD · ${corner.label} · slot $slot"
        is WidgetPlacement.WorldPinned -> "WORLD · $anchorId"
        is WidgetPlacement.DockAttached -> "DOCK · ${edge.label.lowercase(Locale.US)} · slot $slot"
    }

/** Converts a world-pinned widget placement into a canonical Aura [SpatialPose]. */
fun WidgetPlacement.toSpatialPose(
    widthMeters: Float = 0.26f,
    aspectRatio: Float = 4.0f,
    curveDeg: Float = 0f,
): SpatialPose? = when (this) {
    is WidgetPlacement.WorldPinned -> SpatialPose(
        x = xMeters,
        y = yMeters,
        z = zMeters,
        yawDeg = yawDeg,
        pitchDeg = pitchDeg,
        widthMeters = widthMeters,
        aspectRatio = aspectRatio,
        curveDeg = curveDeg,
    )

    else -> null
}

/** Live placement + presentation state of one mounted ambient widget. */
data class SpatialWidgetState(
    val id: String,
    val kind: SpatialWidgetKind,
    val title: String = kind.defaultTitle,
    val placement: WidgetPlacement = kind.defaultPlacement,
    val pinned: Boolean = false,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val scale: Float = 1f,
    val addedAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val isHud: Boolean get() = placement.isHud

    val isWorldPinned: Boolean get() = placement.isWorldPinned

    val isDockAttached: Boolean get() = placement.isDockAttached

    fun normalized(): SpatialWidgetState = copy(
        title = title.trim().ifEmpty { kind.defaultTitle },
        opacity = if (opacity.isFinite()) opacity.coerceIn(MIN_OPACITY, 1f) else 1f,
        scale = if (scale.isFinite()) scale.coerceIn(MIN_SCALE, MAX_SCALE) else 1f,
    )

    companion object {
        const val MIN_OPACITY: Float = 0.1f
        const val MIN_SCALE: Float = 0.5f
        const val MAX_SCALE: Float = 2.5f
    }
}

/** Thermal state of the Snapdragon Reality Elite compute puck + X1S co-processor. */
enum class PuckThermalState(val wire: String, val label: String) {
    NOMINAL("nominal", "Nominal"),
    WARM("warm", "Warm"),
    HOT("hot", "Hot"),
    CRITICAL("critical", "Critical"),
    ;

    companion object {
        const val WARM_THRESHOLD_C: Float = 45f
        const val HOT_THRESHOLD_C: Float = 60f
        const val CRITICAL_THRESHOLD_C: Float = 75f

        fun fromCelsius(tempC: Float): PuckThermalState = when {
            !tempC.isFinite() -> NOMINAL
            tempC >= CRITICAL_THRESHOLD_C -> CRITICAL
            tempC >= HOT_THRESHOLD_C -> HOT
            tempC >= WARM_THRESHOLD_C -> WARM
            else -> NOMINAL
        }

        fun fromWire(raw: String?): PuckThermalState {
            val normalized = raw?.trim()?.lowercase(Locale.US) ?: return NOMINAL
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase(Locale.US) == normalized } ?: NOMINAL
        }
    }
}

/**
 * Live telemetry from the XREAL Aura compute puck:
 *  - 4,455 mAh (34.84 Wh) battery,
 *  - 57W USB-C PD fast charging,
 *  - Snapdragon Reality Elite / 48 TOPS NPU with 12/16 GB RAM,
 *  - up to 12 concurrent spatial panels and the X1S co-processor temperature.
 */
data class PuckTelemetrySnapshot(
    val batteryPct: Int = 100,
    val wattsCharging: Float = 0f,
    val thermalState: PuckThermalState = PuckThermalState.NOMINAL,
    val ramUsedGb: Float = 3.6f,
    val activePanels: Int = 1,
    val x1sTempC: Float = DEFAULT_X1S_TEMP_C,
    val estimatedHoursLeft: Float = 0f,
) {
    val batteryFraction: Float get() = batteryPct.coerceIn(0, 100) / 100f

    val isCharging: Boolean get() = wattsCharging.isFinite() && wattsCharging > CHARGING_THRESHOLD_WATTS

    val isFull: Boolean get() = batteryPct >= 100

    val chargingPercentOfMax: Int
        get() = if (wattsCharging.isFinite()) {
            ((wattsCharging.coerceIn(0f, MAX_CHARGE_WATTS) / MAX_CHARGE_WATTS) * 100f).roundToInt().coerceIn(0, 100)
        } else {
            0
        }

    val ramFraction: Float
        get() = if (ramUsedGb.isFinite()) ramUsedGb.coerceIn(0f, MAX_RAM_GB) / MAX_RAM_GB else 0f

    /** Clamps sensor noise / out-of-range BLE telemetry into safe physical bounds. */
    fun sanitized(): PuckTelemetrySnapshot {
        val safeCharging = if (wattsCharging.isFinite()) wattsCharging.coerceIn(0f, MAX_CHARGE_WATTS) else 0f
        val safeRam = if (ramUsedGb.isFinite()) ramUsedGb.coerceIn(0f, MAX_RAM_GB) else 0f
        val safeTemp = if (x1sTempC.isFinite()) x1sTempC.coerceIn(MIN_TEMP_C, MAX_TEMP_C) else DEFAULT_X1S_TEMP_C
        val safeHours = if (estimatedHoursLeft.isFinite()) {
            estimatedHoursLeft.coerceIn(0f, MAX_HOURS_ESTIMATE)
        } else {
            0f
        }
        return copy(
            batteryPct = batteryPct.coerceIn(0, 100),
            wattsCharging = safeCharging,
            ramUsedGb = safeRam,
            activePanels = activePanels.coerceIn(0, MAX_ACTIVE_PANELS),
            x1sTempC = safeTemp,
            estimatedHoursLeft = safeHours,
        )
    }

    companion object {
        const val BATTERY_CAPACITY_MAH: Int = 4455
        const val BATTERY_ENERGY_WH: Float = 34.84f
        /** 2S Li-ion nominal pack voltage: 34.84 Wh / 4.455 Ah = 7.82 V. */
        const val NOMINAL_VOLTAGE_V: Float = 7.82f
        const val MAX_CHARGE_WATTS: Float = 57f
        const val CHARGING_THRESHOLD_WATTS: Float = 0.5f
        const val MAX_RAM_GB: Float = 16f
        const val MAX_ACTIVE_PANELS: Int = 12
        const val MIN_TEMP_C: Float = -20f
        const val MAX_TEMP_C: Float = 110f
        const val DEFAULT_X1S_TEMP_C: Float = 38f
        const val MAX_HOURS_ESTIMATE: Float = 24f

        /** Builds a sanitized snapshot from raw sensors, deriving thermal state from X1S temp. */
        fun fromSensors(
            batteryPct: Int,
            wattsCharging: Float = 0f,
            x1sTempC: Float = DEFAULT_X1S_TEMP_C,
            ramUsedGb: Float = 3.6f,
            activePanels: Int = 1,
            estimatedHoursLeft: Float = 0f,
        ): PuckTelemetrySnapshot = PuckTelemetrySnapshot(
            batteryPct = batteryPct,
            wattsCharging = wattsCharging,
            thermalState = PuckThermalState.fromCelsius(x1sTempC),
            ramUsedGb = ramUsedGb,
            activePanels = activePanels,
            x1sTempC = x1sTempC,
            estimatedHoursLeft = estimatedHoursLeft,
        ).sanitized()
    }
}

/** Home Assistant domain subset exposed by the room-chip widget. */
enum class SmartHomeDomain(val wire: String, val label: String, val serviceDomain: String) {
    LIGHT("light", "Light", "light"),
    SCENE("scene", "Scene", "scene"),
    SWITCH("switch", "Switch", "switch"),
    ;

    val supportsBrightness: Boolean get() = this == LIGHT

    val supportsColor: Boolean get() = this == LIGHT

    companion object {
        fun fromWire(raw: String?): SmartHomeDomain? {
            val normalized = raw?.trim()?.lowercase(Locale.US) ?: return null
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase(Locale.US) == normalized }
        }

        fun fromEntityId(entityId: String): SmartHomeDomain =
            fromWire(entityId.trim().substringBefore('.', "")) ?: LIGHT
    }
}

/** RGB color for Home Assistant lights (0..255 channels). */
data class SmartHomeColor(
    val red: Int = 255,
    val green: Int = 214,
    val blue: Int = 170,
) {
    fun sanitized(): SmartHomeColor = SmartHomeColor(
        red = red.coerceIn(0, 255),
        green = green.coerceIn(0, 255),
        blue = blue.coerceIn(0, 255),
    )

    fun toRgb255(): List<Int> {
        val safe = sanitized()
        return listOf(safe.red, safe.green, safe.blue)
    }

    val hex: String
        get() {
            val safe = sanitized()
            return String.format(Locale.US, "#%02X%02X%02X", safe.red, safe.green, safe.blue)
        }

    companion object {
        val WARM_WHITE = SmartHomeColor(red = 255, green = 214, blue = 170)
        val COOL_WHITE = SmartHomeColor(red = 214, green = 232, blue = 255)
        val MOVIE_AMBER = SmartHomeColor(red = 255, green = 149, blue = 72)
        val CRIMSON_GLOW = SmartHomeColor(red = 255, green = 59, blue = 92)

        fun fromHex(hex: String): SmartHomeColor? {
            val clean = hex.trim().removePrefix("#")
            if (clean.length != 6) return null
            val value = clean.toLongOrNull(16) ?: return null
            return SmartHomeColor(
                red = ((value shr 16) and 0xFF).toInt(),
                green = ((value shr 8) and 0xFF).toInt(),
                blue = (value and 0xFF).toInt(),
            )
        }
    }
}

/**
 * A Home Assistant style light / scene / switch entity shown in the room-chip
 * widget. [brightnessPct] is kept in human 0..100% while [brightness255]
 * converts to Home Assistant's native 0..255 brightness scale.
 */
data class SmartHomeDevice(
    val entityId: String,
    val name: String = entityId.substringAfter('.', entityId),
    val domain: SmartHomeDomain = SmartHomeDomain.fromEntityId(entityId),
    val room: String = "",
    val isOn: Boolean = false,
    val brightnessPct: Int = 100,
    val color: SmartHomeColor = SmartHomeColor.WARM_WHITE,
    val supportsColor: Boolean = domain == SmartHomeDomain.LIGHT,
) {
    val isScene: Boolean get() = domain == SmartHomeDomain.SCENE

    val supportsBrightness: Boolean get() = domain.supportsBrightness

    val displayName: String get() = if (room.isBlank()) name else "$name · $room"

    val brightness255: Int get() = brightnessPctTo255(brightnessPct)

    val rgb: List<Int> get() = color.toRgb255()

    val colorHex: String get() = color.hex

    fun sanitized(): SmartHomeDevice {
        val cleanId = entityId.trim()
        val fallbackName = cleanId.substringAfter('.', cleanId).replace('_', ' ').ifBlank { "Device" }
        return copy(
            entityId = cleanId,
            name = name.trim().ifEmpty { fallbackName },
            room = room.trim(),
            brightnessPct = brightnessPct.coerceIn(0, 100),
            color = color.sanitized(),
            supportsColor = supportsColor && domain.supportsColor,
        )
    }

    companion object {
        /** Converts 0..100% to Home Assistant's 0..255 brightness with half-up rounding. */
        fun brightnessPctTo255(brightnessPct: Int): Int =
            ((brightnessPct.coerceIn(0, 100) * 255 + 50) / 100).coerceIn(0, 255)

        fun light(
            entityId: String,
            name: String = entityId.substringAfter('.', entityId).replace('_', ' '),
            room: String = "",
            isOn: Boolean = false,
            brightnessPct: Int = 100,
            color: SmartHomeColor = SmartHomeColor.WARM_WHITE,
        ): SmartHomeDevice = SmartHomeDevice(
            entityId = entityId,
            name = name,
            domain = SmartHomeDomain.LIGHT,
            room = room,
            isOn = isOn,
            brightnessPct = brightnessPct,
            color = color,
            supportsColor = true,
        ).sanitized()

        fun scene(
            entityId: String,
            name: String = entityId.substringAfter('.', entityId).replace('_', ' '),
            room: String = "",
            isOn: Boolean = false,
        ): SmartHomeDevice = SmartHomeDevice(
            entityId = entityId,
            name = name,
            domain = SmartHomeDomain.SCENE,
            room = room,
            isOn = isOn,
            brightnessPct = 100,
            color = SmartHomeColor.WARM_WHITE,
            supportsColor = false,
        ).sanitized()

        val DEFAULT_ROOM_LIGHTS: List<SmartHomeDevice> = listOf(
            light(
                entityId = "light.living_room",
                name = "Living Room",
                room = "Lounge",
                isOn = true,
                brightnessPct = 65,
                color = SmartHomeColor.WARM_WHITE,
            ),
            light(
                entityId = "light.desk_lamp",
                name = "Desk Lamp",
                room = "Studio",
                isOn = true,
                brightnessPct = 85,
                color = SmartHomeColor.COOL_WHITE,
            ),
            light(
                entityId = "light.cinema_strip",
                name = "Cinema Strip",
                room = "Theater",
                isOn = false,
                brightnessPct = 40,
                color = SmartHomeColor.CRIMSON_GLOW,
            ),
            scene(entityId = "scene.movie_night", name = "Movie Night", room = "Theater"),
            scene(entityId = "scene.focus_mode", name = "Focus Mode", room = "Studio"),
        )
    }
}

/** Home Assistant REST call descriptor returned by the registry's payload builder. */
data class HomeAssistantRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
)

/** Local voice pipeline usage of NeuTTS Mini 1 / 4-mic capture on the compute puck. */
enum class NeuttsUsage(val label: String, val averageWatts: Float) {
    OFF("Off", 0f),
    STANDBY("Standby", 0.06f),
    LISTENING("Listening", 0.35f),
    SPEAKING("Speaking", 1.35f),
    CLONING("Cloning", 1.85f),
}

/** Operating conditions that drive the XREAL Aura puck battery runtime estimator. */
data class BatteryDrainInputs(
    val refreshRateHz: Int = 90,
    val brightnessPercent: Int = 80,
    val dimmingLevel: Int = 2,
    val activePanels: Int = 1,
    val neuttsUsage: NeuttsUsage = NeuttsUsage.OFF,
) {
    /** Clamps every field into XREAL Aura hardware bounds without changing refresh support logic. */
    fun sanitized(): BatteryDrainInputs = copy(
        refreshRateHz = if (refreshRateHz in AuraHardwareProfile.REFRESH_RATES) {
            refreshRateHz
        } else {
            AuraHardwareProfile.REFRESH_RATES.minByOrNull { kotlin.math.abs(it - refreshRateHz) } ?: 90
        },
        brightnessPercent = brightnessPercent.coerceIn(0, 100),
        dimmingLevel = dimmingLevel.coerceIn(
            AuraHardwareProfile.DIMMING_LEVELS.first,
            AuraHardwareProfile.DIMMING_LEVELS.last,
        ),
        activePanels = activePanels.coerceIn(0, AuraHardwareProfile.MAX_CONCURRENT_APPS),
    )
}

/** Result of estimating remaining runtime on the 34.84 Wh XREAL Aura compute puck. */
data class BatteryRuntimeEstimate(
    val batteryPct: Int,
    val remainingWh: Float,
    val drainWatts: Float,
    val hoursRemaining: Float,
    val minutesRemaining: Int,
    val baselineWatts: Float,
    val displayWatts: Float,
    val panelWatts: Float,
    val neuttsWatts: Float,
    val effectiveRefreshHz: Int,
) {
    val isDepleted: Boolean get() = batteryPct <= 0

    val formattedRuntime: String get() = formatHoursMinutes(hoursRemaining)

    val summary: String
        get() = "$formattedRuntime · ${String.format(Locale.US, "%.1f", drainWatts)}W"

    companion object {
        fun formatHoursMinutes(hours: Float): String {
            if (!hours.isFinite() || hours <= 0f) return "0m"
            val totalMinutes = (hours * 60f).roundToInt().coerceAtLeast(0)
            val h = totalMinutes / 60
            val m = totalMinutes % 60
            return if (h > 0) "${h}h ${m}m" else "${m}m"
        }
    }
}

/** Now-playing metadata rendered by the Bose spatial audio mini-bar widget. */
data class NowPlayingSnapshot(
    val title: String = "",
    val artist: String? = null,
    val isPlaying: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val eqPresetLabel: String? = "Bose Spatial",
    val volumePercent: Int = 70,
) {
    val progress: Float
        get() = if (durationSec.isFinite() && durationSec > 0.0 && positionSec.isFinite()) {
            (positionSec / durationSec).coerceIn(0.0, 1.0).toFloat()
        } else {
            0f
        }
}
