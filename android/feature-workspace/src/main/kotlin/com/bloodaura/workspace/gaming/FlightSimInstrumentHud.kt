package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

// ── Additive-optics constants ───────────────────────────────────────────────

/**
 * Geometry and palette constants for the conformal flight-simulator HUD rendered
 * on XREAL Aura's additive waveguide.
 *
 * The Micro-OLED panels emit light only; pure black (`#000000`) is the
 * transparent void, so every instrument is luminous RGB with no backdrop. The
 * XREAL Aura 70° diagonal FOV resolves to 61.4° horizontal × 40.7° vertical.
 * Instruments are kept inside a 12% peripheral safety margin so the central
 * boresight / pitch-ladder cone stays unobstructed.
 */
object FlightHudOptics {
    const val FOV_DIAGONAL_DEG: Float = 70f
    const val HORIZONTAL_FOV_DEG: Float = 61.4f
    const val VERTICAL_FOV_DEG: Float = 40.7f

    /** Fraction trimmed from each half-axis to keep instruments out of the periphery. */
    const val SAFE_AREA_MARGIN_FRACTION: Float = 0.12f
    const val SAFE_HALF_WIDTH_DEG: Float =
        HORIZONTAL_FOV_DEG * 0.5f * (1f - SAFE_AREA_MARGIN_FRACTION)
    const val SAFE_HALF_HEIGHT_DEG: Float =
        VERTICAL_FOV_DEG * 0.5f * (1f - SAFE_AREA_MARGIN_FRACTION)

    // Transparent additive void and luminous instrument colors (opaque RGB).
    const val VOID_BACKGROUND_ARGB: Long = 0x00000000L
    const val VOID_BACKGROUND_HEX: String = "#000000"
    const val COLOR_PRIMARY: Long = 0xFF34D399L
    const val COLOR_CYAN: Long = 0xFF38BDF8L
    const val COLOR_AMBER: Long = 0xFFF5B942L
    const val COLOR_CRIMSON: Long = 0xFFFF3B5CL
    const val COLOR_WHITE: Long = 0xFFF8FAFCL
    const val COLOR_LADDER_HORIZON: Long = 0xFFF8FAFCL
    const val COLOR_LADDER_RUNG: Long = 0xFF34D399L

    // Pitch ladder (conformal boresight window, angular degrees).
    const val PITCH_RUNG_STEP_DEG: Float = 5f
    const val MINOR_RUNG_HALF_LENGTH_DEG: Float = 6f
    const val HORIZON_RUNG_HALF_LENGTH_DEG: Float = 10f
    const val LADDER_HALF_WIDTH_DEG: Float = 10f
    const val LADDER_HALF_HEIGHT_DEG: Float = 11f

    // Roll / bank arc centered on the boresight.
    const val BANK_ARC_RADIUS_DEG: Float = 13f
    const val BANK_LIMIT_DEG: Float = 45f
    val BANK_TICK_ANGLES_DEG: List<Float> =
        listOf(-60f, -45f, -30f, -20f, -10f, 0f, 10f, 20f, 30f, 45f, 60f)

    // Vertical scrolling tapes.
    const val TAPE_HALF_HEIGHT_DEG: Float = 8f
    const val AIRSPEED_TAPE_HALF_SPAN_KTS: Float = 40f
    const val AIRSPEED_TICK_STEP_KTS: Float = 10f
    const val AIRSPEED_MAJOR_STEP_KTS: Float = 20f
    const val AIRSPEED_MIN_KTS: Float = 0f
    const val AIRSPEED_MAX_KTS: Float = 600f
    const val ALTITUDE_TAPE_HALF_SPAN_FT: Float = 1000f
    const val ALTITUDE_TICK_STEP_FT: Float = 100f
    const val ALTITUDE_MAJOR_STEP_FT: Float = 500f
    const val ALTITUDE_MIN_FT: Float = 0f
    const val ALTITUDE_MAX_FT: Float = 60_000f

    // Horizontal compass tape.
    const val HEADING_TAPE_HALF_SPAN_DEG: Float = 30f
    const val HEADING_TICK_STEP_DEG: Float = 5f
    const val HEADING_MAJOR_STEP_DEG: Float = 10f
    const val HEADING_TAPE_HALF_WIDTH_DEG: Float = 10f

    // Peripheral-safe panel placements (angular degrees from boresight).
    const val AIRSPEED_TAPE_CENTER_X_DEG: Float = -22.5f
    const val AIRSPEED_TAPE_CENTER_Y_DEG: Float = 0f
    const val ALTITUDE_TAPE_CENTER_X_DEG: Float = 22.5f
    const val ALTITUDE_TAPE_CENTER_Y_DEG: Float = 0f
    const val HEADING_TAPE_CENTER_X_DEG: Float = 0f
    const val HEADING_TAPE_CENTER_Y_DEG: Float = SAFE_HALF_HEIGHT_DEG - 2.5f
    const val G_LOAD_BAR_CENTER_X_DEG: Float = 0f
    const val G_LOAD_BAR_CENTER_Y_DEG: Float = -14.2f
    const val AOA_BAR_CENTER_X_DEG: Float = 0f
    const val AOA_BAR_CENTER_Y_DEG: Float = -16.0f
    const val CAUTION_CENTER_X_DEG: Float = 0f
    const val CAUTION_CENTER_Y_DEG: Float = -9.0f
}

// ── Enums & serializable models ─────────────────────────────────────────────

/** Flight simulator title feeding the HUD (normalizes telemetry into knots/feet). */
@Serializable
enum class FlightSimPlatform(val label: String) {
    MSFS("Microsoft Flight Simulator"),
    X_PLANE("X-Plane 12"),
    DCS("DCS World"),
}

/** Cautionary / warning annunciations, ordered by [priority] (lower = higher priority). */
@Serializable
enum class FlightCautionFlag(
    val label: String,
    val accentArgb: Long,
    val priority: Int,
) {
    STALL("STALL", FlightHudOptics.COLOR_CRIMSON, 0),
    TERRAIN_PULL_UP("PULL UP", FlightHudOptics.COLOR_CRIMSON, 1),
    OVERSPEED("OVERSPEED", FlightHudOptics.COLOR_AMBER, 2),
}

/** Tape direction discriminator. */
@Serializable
enum class TapeKind { AIRSPEED, ALTITUDE }

/** Raw per-frame telemetry snapshot accepted from a sim bridge (MSFS / X-Plane / DCS). */
@Serializable
data class FlightHudInput(
    val platform: FlightSimPlatform = FlightSimPlatform.MSFS,
    /** Aircraft pitch, positive nose-up. */
    val pitchDeg: Float = 0f,
    /** Aircraft bank, positive right-wing-down. */
    val rollDeg: Float = 0f,
    /** Magnetic heading, 0..360 (wrapped on ingest). */
    val headingDeg: Float = 0f,
    /** Indicated airspeed in knots. */
    val indicatedAirspeedKts: Float = 0f,
    /** Barometric altitude in feet. */
    val barometricAltitudeFt: Float = 0f,
    /** Vertical speed in feet per minute, positive climbing. */
    val verticalSpeedFpm: Float = 0f,
    /** Angle of attack in degrees, positive nose above the velocity vector. */
    val angleOfAttackDeg: Float = 0f,
    /** Normal load factor in G. */
    val gLoad: Float = 1f,
    /** Sideslip in degrees, positive flight path to the right of the nose. */
    val sideslipDeg: Float = 0f,
    /** Explicit flight-path pitch; when null it is derived as pitch − AoA. */
    val flightPathPitchDeg: Float? = null,
    /** Radio (radar) altitude in feet; when null the barometric altitude is used. */
    val radioAltitudeFt: Float? = null,
    /** Suppresses ground-inappropriate alerts (stall / terrain). */
    val onGround: Boolean = false,
)

/** Configurable envelope / alert thresholds. Non-finite or out-of-range values are sanitized. */
@Serializable
data class FlightHudConfig(
    val stallSpeedKts: Float = 55f,
    val overspeedSpeedKts: Float = 340f,
    val maxAoaDeg: Float = 14f,
    val maxGLoad: Float = 4.5f,
    val pullUpRadioAltitudeFt: Float = 500f,
    /** Vertical speed at or below which the terrain pull-up caution arms. */
    val pullUpDescentFpm: Float = -500f,
) {
    fun sanitized(): FlightHudConfig {
        val stall = stallSpeedKts.sanitizeThreshold(55f, 20f, 400f)
        val rawOverspeed = overspeedSpeedKts.sanitizeThreshold(340f, 60f, 900f)
        val overspeed = if (rawOverspeed <= stall) {
            (stall + 1f).coerceAtMost(1000f)
        } else {
            rawOverspeed
        }
        return copy(
            stallSpeedKts = stall,
            overspeedSpeedKts = overspeed,
            maxAoaDeg = maxAoaDeg.sanitizeThreshold(14f, 1f, 30f),
            maxGLoad = maxGLoad.sanitizeThreshold(4.5f, 1f, 12f),
            pullUpRadioAltitudeFt = pullUpRadioAltitudeFt.sanitizeThreshold(500f, 0f, 5000f),
            pullUpDescentFpm = pullUpDescentFpm.sanitizeThreshold(-500f, -10_000f, 0f),
        )
    }
}

/** A single conformal pitch-ladder rung clipped to the ladder window (x right, y up). */
@Serializable
data class PitchLadderRung(
    val pitchDeg: Float,
    val startXDeg: Float,
    val startYDeg: Float,
    val endXDeg: Float,
    val endYDeg: Float,
    val labelXDeg: Float,
    val labelYDeg: Float,
    val isHorizon: Boolean,
    val isPositive: Boolean,
    val isClipped: Boolean,
    val label: String,
)

/** One bank-angle tick on the roll arc. */
@Serializable
data class BankArcTick(
    val angleDeg: Float,
    val xDeg: Float,
    val yDeg: Float,
    val isMajor: Boolean,
)

/** Roll-bank pointer and its peripheral-safe arc. */
@Serializable
data class BankPointer(
    val rollDeg: Float = 0f,
    val pointerAngleDeg: Float = 0f,
    val pointerXDeg: Float = 0f,
    val pointerYDeg: Float = FlightHudOptics.BANK_ARC_RADIUS_DEG,
    val arcRadiusDeg: Float = FlightHudOptics.BANK_ARC_RADIUS_DEG,
    val bankLimitDeg: Float = FlightHudOptics.BANK_LIMIT_DEG,
    val isSteep: Boolean = false,
    val isInverted: Boolean = false,
    val ticks: List<BankArcTick> = emptyList(),
)

/** One scrolling tick on a vertical speed/altitude tape. Positive offset = above center. */
@Serializable
data class TapeTick(
    val value: Float,
    val offsetDeg: Float,
    val label: String,
    val isMajor: Boolean,
)

/** Vertical scrolling tape (airspeed or barometric altitude). */
@Serializable
data class ScrollingTape(
    val kind: TapeKind = TapeKind.AIRSPEED,
    val currentValue: Float = 0f,
    val valueLabel: String = "0",
    val unitLabel: String = "KT",
    val minValue: Float = 0f,
    val maxValue: Float = FlightHudOptics.AIRSPEED_MAX_KTS,
    val halfSpan: Float = FlightHudOptics.AIRSPEED_TAPE_HALF_SPAN_KTS,
    val halfHeightDeg: Float = FlightHudOptics.TAPE_HALF_HEIGHT_DEG,
    val accentArgb: Long = FlightHudOptics.COLOR_CYAN,
    val ticks: List<TapeTick> = emptyList(),
)

/** One tick on the horizontal compass heading tape; positive offset = right of center. */
@Serializable
data class CompassTick(
    val headingDeg: Float,
    val offsetXDeg: Float,
    val label: String,
    val isMajor: Boolean,
    val isCardinal: Boolean,
)

/** Horizontal scrolling compass heading tape with wraparound at 360°. */
@Serializable
data class HeadingTape(
    val headingDeg: Float = 0f,
    val headingLabel: String = "HDG 000",
    val nearestCardinal: String = "N",
    val halfSpanDeg: Float = FlightHudOptics.HEADING_TAPE_HALF_SPAN_DEG,
    val halfWidthDeg: Float = FlightHudOptics.HEADING_TAPE_HALF_WIDTH_DEG,
    val accentArgb: Long = FlightHudOptics.COLOR_WHITE,
    val ticks: List<CompassTick> = emptyList(),
)

/** Conformal flight-path (velocity) vector marker. */
@Serializable
data class FlightPathVector(
    val xDeg: Float = 0f,
    val yDeg: Float = 0f,
    val rawXDeg: Float = 0f,
    val rawYDeg: Float = 0f,
    val isWithinFov: Boolean = true,
    val isClamped: Boolean = false,
    val accentArgb: Long = FlightHudOptics.COLOR_PRIMARY,
)

/** Normalized bar for G-load and angle-of-attack readouts. */
@Serializable
data class InstrumentBar(
    val value: Float = 0f,
    val limit: Float = 0f,
    val rangeMin: Float = 0f,
    val rangeMax: Float = 1f,
    val fillFraction: Float = 0f,
    val limitFraction: Float = 0f,
    val isExceeded: Boolean = false,
    val valueLabel: String = "0",
    val unitLabel: String = "",
    val accentArgb: Long = FlightHudOptics.COLOR_PRIMARY,
)

/** Peripheral-safe angular placements for every HUD element. */
@Serializable
data class FlightHudLayout(
    val horizontalFovDeg: Float = FlightHudOptics.HORIZONTAL_FOV_DEG,
    val verticalFovDeg: Float = FlightHudOptics.VERTICAL_FOV_DEG,
    val safeHalfWidthDeg: Float = FlightHudOptics.SAFE_HALF_WIDTH_DEG,
    val safeHalfHeightDeg: Float = FlightHudOptics.SAFE_HALF_HEIGHT_DEG,
    val airspeedTapeCenterXDeg: Float = FlightHudOptics.AIRSPEED_TAPE_CENTER_X_DEG,
    val airspeedTapeCenterYDeg: Float = FlightHudOptics.AIRSPEED_TAPE_CENTER_Y_DEG,
    val altitudeTapeCenterXDeg: Float = FlightHudOptics.ALTITUDE_TAPE_CENTER_X_DEG,
    val altitudeTapeCenterYDeg: Float = FlightHudOptics.ALTITUDE_TAPE_CENTER_Y_DEG,
    val headingTapeCenterXDeg: Float = FlightHudOptics.HEADING_TAPE_CENTER_X_DEG,
    val headingTapeCenterYDeg: Float = FlightHudOptics.HEADING_TAPE_CENTER_Y_DEG,
    val pitchLadderCenterXDeg: Float = 0f,
    val pitchLadderCenterYDeg: Float = 0f,
    val pitchLadderHalfWidthDeg: Float = FlightHudOptics.LADDER_HALF_WIDTH_DEG,
    val pitchLadderHalfHeightDeg: Float = FlightHudOptics.LADDER_HALF_HEIGHT_DEG,
    val bankArcRadiusDeg: Float = FlightHudOptics.BANK_ARC_RADIUS_DEG,
    val gLoadBarCenterXDeg: Float = FlightHudOptics.G_LOAD_BAR_CENTER_X_DEG,
    val gLoadBarCenterYDeg: Float = FlightHudOptics.G_LOAD_BAR_CENTER_Y_DEG,
    val aoaBarCenterXDeg: Float = FlightHudOptics.AOA_BAR_CENTER_X_DEG,
    val aoaBarCenterYDeg: Float = FlightHudOptics.AOA_BAR_CENTER_Y_DEG,
    val cautionCenterXDeg: Float = FlightHudOptics.CAUTION_CENTER_X_DEG,
    val cautionCenterYDeg: Float = FlightHudOptics.CAUTION_CENTER_Y_DEG,
    val tapeHalfHeightDeg: Float = FlightHudOptics.TAPE_HALF_HEIGHT_DEG,
    val headingTapeHalfWidthDeg: Float = FlightHudOptics.HEADING_TAPE_HALF_WIDTH_DEG,
    val backgroundArgb: Long = FlightHudOptics.VOID_BACKGROUND_ARGB,
    val backgroundHex: String = FlightHudOptics.VOID_BACKGROUND_HEX,
)

/**
 * Complete sanitized flight HUD frame rendered on the transparent `#000000`
 * additive void. Every field is finite and serializable for replay / test
 * fixtures.
 */
@Serializable
data class FlightHudFrame(
    val timestampMillis: Long = 0L,
    val platform: FlightSimPlatform = FlightSimPlatform.MSFS,
    val inputSanitized: Boolean = false,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val headingDeg: Float = 0f,
    val indicatedAirspeedKts: Float = 0f,
    val barometricAltitudeFt: Float = 0f,
    val radioAltitudeFt: Float = 0f,
    val verticalSpeedFpm: Float = 0f,
    val angleOfAttackDeg: Float = 0f,
    val gLoad: Float = 1f,
    val sideslipDeg: Float = 0f,
    val flightPathPitchDeg: Float = 0f,
    val pitchLadder: List<PitchLadderRung> = emptyList(),
    val bankPointer: BankPointer = BankPointer(),
    val airspeedTape: ScrollingTape = ScrollingTape(),
    val altitudeTape: ScrollingTape = ScrollingTape(
        kind = TapeKind.ALTITUDE,
        unitLabel = "FT",
        maxValue = FlightHudOptics.ALTITUDE_MAX_FT,
        halfSpan = FlightHudOptics.ALTITUDE_TAPE_HALF_SPAN_FT,
        accentArgb = FlightHudOptics.COLOR_WHITE,
    ),
    val headingTape: HeadingTape = HeadingTape(),
    val flightPathVector: FlightPathVector = FlightPathVector(),
    val gLoadBar: InstrumentBar = InstrumentBar(
        limit = 4.5f,
        rangeMax = 6.75f,
        limitFraction = 4.5f / 6.75f,
        unitLabel = "G",
    ),
    val aoaBar: InstrumentBar = InstrumentBar(
        limit = 14f,
        rangeMax = 21f,
        limitFraction = 14f / 21f,
        unitLabel = "AOA",
        accentArgb = FlightHudOptics.COLOR_CYAN,
    ),
    val cautionFlags: List<FlightCautionFlag> = emptyList(),
    val layout: FlightHudLayout = FlightHudLayout(),
    val backgroundArgb: Long = FlightHudOptics.VOID_BACKGROUND_ARGB,
    val backgroundHex: String = FlightHudOptics.VOID_BACKGROUND_HEX,
) {
    val hasCaution: Boolean get() = cautionFlags.isNotEmpty()
    val allClear: Boolean get() = cautionFlags.isEmpty()
    val primaryCaution: FlightCautionFlag?
        get() = cautionFlags.minByOrNull { it.priority }
}

// ── Sanitization helpers ────────────────────────────────────────────────────

/** Falls back whenever a config threshold is non-finite or outside its supported range. */
private fun Float.sanitizeThreshold(fallback: Float, min: Float, max: Float): Float =
    if (isFinite() && this >= min && this <= max) this else fallback

private fun normalizeHeadingDegrees(deg: Float): Float {
    val mod = deg % 360f
    val positive = if (mod < 0f) mod + 360f else mod
    return if (positive >= 360f) 0f else positive
}

/** Wraps an angle into [-180, 180). */
private fun normalizeSignedDegrees(deg: Float): Float {
    val wrapped = normalizeHeadingDegrees(deg)
    return if (wrapped >= 180f) wrapped - 360f else wrapped
}

private fun isStepMultiple(value: Float, step: Float): Boolean {
    val ratio = value / step
    return abs(ratio - ratio.roundToInt()) < 1e-3f
}

private fun formatOneDecimal(value: Float): String =
    ((value * 10f).roundToInt() / 10f).toString()

// ── Conformal rotation / clipping ───────────────────────────────────────────

private data class RotatedPoint(val x: Float, val y: Float)

/**
 * Rotates a boresight-relative point into HUD angular coordinates. Positive
 * roll (right wing down) rotates the outside world counter-clockwise in the
 * pilot's view, so the horizon right end rises as the aircraft banks right.
 */
private fun rotateForRoll(x: Float, y: Float, rollDeg: Float): RotatedPoint {
    val radians = rollDeg * PI / 180.0
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    return RotatedPoint(
        x = x * c - y * s,
        y = x * s + y * c,
    )
}

private data class ClippedSegment(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val wasClipped: Boolean,
)

/** Liang–Barsky segment clip against [-halfWidth, halfWidth] × [-halfHeight, halfHeight]. */
private fun clipSegmentToWindow(
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    halfWidth: Float,
    halfHeight: Float,
): ClippedSegment? {
    var t0 = 0f
    var t1 = 1f
    val dx = x1 - x0
    val dy = y1 - y0
    val p = floatArrayOf(-dx, dx, -dy, dy)
    val q = floatArrayOf(x0 + halfWidth, halfWidth - x0, y0 + halfHeight, halfHeight - y0)
    for (i in 0..3) {
        val pi = p[i]
        val qi = q[i]
        if (pi == 0f) {
            if (qi < 0f) return null
        } else {
            val r = qi / pi
            if (pi < 0f) {
                if (r > t1) return null
                if (r > t0) t0 = r
            } else {
                if (r < t0) return null
                if (r < t1) t1 = r
            }
        }
    }
    val sx = (x0 + t0 * dx).coerceIn(-halfWidth, halfWidth)
    val sy = (y0 + t0 * dy).coerceIn(-halfHeight, halfHeight)
    val ex = (x0 + t1 * dx).coerceIn(-halfWidth, halfWidth)
    val ey = (y0 + t1 * dy).coerceIn(-halfHeight, halfHeight)
    return ClippedSegment(
        startX = sx,
        startY = sy,
        endX = ex,
        endY = ey,
        wasClipped = t0 > 1e-6f || t1 < 1f - 1e-6f,
    )
}

// ── Conformal flight HUD ────────────────────────────────────────────────────

/**
 * Conformal additive-optics cockpit HUD for flight simulators (MSFS / X-Plane /
 * DCS). Turns normalized telemetry into a [FlightHudFrame] containing:
 *
 *  - conformal 5° pitch-ladder rungs rotated for bank and clipped to the
 *    central boresight window,
 *  - a roll-bank arc + pointer with steep-bank and inverted flags,
 *  - scrolling indicated-airspeed and barometric-altitude tapes,
 *  - a wrapping compass heading tape with cardinal labels,
 *  - a conformal flight-path (velocity) vector derived from AoA / sideslip,
 *  - G-load and angle-of-attack limit bars,
 *  - stall / overspeed / terrain pull-up cautionary flags.
 *
 * Every numeric input is sanitized (NaN / Infinity and out-of-range values are
 * replaced with safe fallbacks) before any geometry is produced.
 */
class FlightSimInstrumentHud(
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialConfig: FlightHudConfig = FlightHudConfig(),
) {
    private val _state = MutableStateFlow(FlightHudFrame())
    val state: StateFlow<FlightHudFrame> = _state

    val current: FlightHudFrame get() = _state.value

    var config: FlightHudConfig = initialConfig.sanitized()
        private set

    private var lastInput: FlightHudInput? = null

    /** Ingests one telemetry snapshot, renders a frame and publishes it on [state]. */
    fun updateInput(input: FlightHudInput): FlightHudFrame {
        lastInput = input
        val frame = computeFrame(input, config, clock())
        _state.value = frame
        return frame
    }

    /** Replaces alert/envelope thresholds, re-rendering the last input if present. */
    fun updateConfig(newConfig: FlightHudConfig): FlightHudFrame {
        config = newConfig.sanitized()
        val input = lastInput ?: return _state.value
        val frame = computeFrame(input, config, clock())
        _state.value = frame
        return frame
    }

    /** Clears retained telemetry and returns the HUD to its idle frame. */
    fun reset() {
        lastInput = null
        _state.value = FlightHudFrame()
    }

    companion object {
        const val FOV_DIAGONAL_DEG: Float = FlightHudOptics.FOV_DIAGONAL_DEG
        const val HORIZONTAL_FOV_DEG: Float = FlightHudOptics.HORIZONTAL_FOV_DEG
        const val VERTICAL_FOV_DEG: Float = FlightHudOptics.VERTICAL_FOV_DEG
        const val SAFE_HALF_WIDTH_DEG: Float = FlightHudOptics.SAFE_HALF_WIDTH_DEG
        const val SAFE_HALF_HEIGHT_DEG: Float = FlightHudOptics.SAFE_HALF_HEIGHT_DEG
        const val VOID_COLOR_HEX: String = FlightHudOptics.VOID_BACKGROUND_HEX
        const val VOID_COLOR_ARGB: Long = FlightHudOptics.VOID_BACKGROUND_ARGB
        const val PITCH_RUNG_STEP_DEG: Float = FlightHudOptics.PITCH_RUNG_STEP_DEG
        const val LADDER_HALF_WIDTH_DEG: Float = FlightHudOptics.LADDER_HALF_WIDTH_DEG
        const val LADDER_HALF_HEIGHT_DEG: Float = FlightHudOptics.LADDER_HALF_HEIGHT_DEG
        const val BANK_LIMIT_DEG: Float = FlightHudOptics.BANK_LIMIT_DEG
        const val TAPE_HALF_HEIGHT_DEG: Float = FlightHudOptics.TAPE_HALF_HEIGHT_DEG

        /**
         * Pure frame renderer. Safe to call from any thread; no shared state is
         * mutated. [timestampMillis] is stamped verbatim onto the frame.
         */
        fun computeFrame(
            input: FlightHudInput,
            config: FlightHudConfig = FlightHudConfig(),
            timestampMillis: Long = 0L,
        ): FlightHudFrame {
            val cfg = config.sanitized()
            var sanitized = false

            fun clean(raw: Float, fallback: Float, min: Float, max: Float): Float {
                val value = if (raw.isFinite()) raw.coerceIn(min, max) else fallback
                if (raw != value) sanitized = true
                return value
            }

            val pitch = clean(input.pitchDeg, 0f, -90f, 90f)

            val rawRoll = input.rollDeg
            val roll = when {
                !rawRoll.isFinite() -> {
                    sanitized = true
                    0f
                }
                rawRoll < -180f || rawRoll > 180f -> {
                    sanitized = true
                    normalizeSignedDegrees(rawRoll)
                }
                else -> rawRoll
            }

            val rawHeading = input.headingDeg
            val heading = if (!rawHeading.isFinite()) {
                sanitized = true
                0f
            } else {
                val normalized = normalizeHeadingDegrees(rawHeading)
                if (rawHeading != normalized) sanitized = true
                normalized
            }

            val airspeed = clean(
                input.indicatedAirspeedKts,
                0f,
                FlightHudOptics.AIRSPEED_MIN_KTS,
                FlightHudOptics.AIRSPEED_MAX_KTS,
            )
            val altitude = clean(
                input.barometricAltitudeFt,
                0f,
                FlightHudOptics.ALTITUDE_MIN_FT,
                FlightHudOptics.ALTITUDE_MAX_FT,
            )
            val verticalSpeed = clean(input.verticalSpeedFpm, 0f, -10_000f, 10_000f)
            val aoa = clean(input.angleOfAttackDeg, 0f, -20f, 45f)
            val gLoad = clean(input.gLoad, 1f, -5f, 15f)
            val sideslip = clean(input.sideslipDeg, 0f, -30f, 30f)

            val rawRadio = input.radioAltitudeFt
            val radioAltitude = when {
                rawRadio == null -> altitude
                !rawRadio.isFinite() -> {
                    sanitized = true
                    altitude
                }
                else -> {
                    val clamped = rawRadio.coerceIn(0f, FlightHudOptics.ALTITUDE_MAX_FT)
                    if (rawRadio != clamped) sanitized = true
                    clamped
                }
            }

            val rawFpa = input.flightPathPitchDeg
            val derivedFpa = (pitch - aoa).coerceIn(-90f, 90f)
            val flightPathPitch = when {
                rawFpa == null -> derivedFpa
                !rawFpa.isFinite() -> {
                    sanitized = true
                    derivedFpa
                }
                else -> {
                    val clamped = rawFpa.coerceIn(-90f, 90f)
                    if (rawFpa != clamped) sanitized = true
                    clamped
                }
            }

            val pitchLadder = buildPitchLadder(pitch, roll)
            val bankPointer = buildBankPointer(roll)
            val airspeedTape = buildAirspeedTape(airspeed)
            val altitudeTape = buildAltitudeTape(altitude)
            val headingTape = buildHeadingTape(heading)
            val fpv = buildFlightPathVector(
                sideslipDeg = sideslip,
                relativePitchDeg = flightPathPitch - pitch,
                rollDeg = roll,
            )
            val gBar = buildGLoadBar(gLoad, cfg.maxGLoad)
            val aoaBar = buildAoABar(aoa, cfg.maxAoaDeg)

            val flags = ArrayList<FlightCautionFlag>(3)
            if (!input.onGround) {
                if (airspeed < cfg.stallSpeedKts || aoa >= cfg.maxAoaDeg) {
                    flags += FlightCautionFlag.STALL
                }
                if (radioAltitude <= cfg.pullUpRadioAltitudeFt &&
                    verticalSpeed <= cfg.pullUpDescentFpm
                ) {
                    flags += FlightCautionFlag.TERRAIN_PULL_UP
                }
            }
            if (airspeed > cfg.overspeedSpeedKts) {
                flags += FlightCautionFlag.OVERSPEED
            }
            flags.sortBy { it.priority }

            return FlightHudFrame(
                timestampMillis = timestampMillis,
                platform = input.platform,
                inputSanitized = sanitized,
                pitchDeg = pitch,
                rollDeg = roll,
                headingDeg = heading,
                indicatedAirspeedKts = airspeed,
                barometricAltitudeFt = altitude,
                radioAltitudeFt = radioAltitude,
                verticalSpeedFpm = verticalSpeed,
                angleOfAttackDeg = aoa,
                gLoad = gLoad,
                sideslipDeg = sideslip,
                flightPathPitchDeg = flightPathPitch,
                pitchLadder = pitchLadder,
                bankPointer = bankPointer,
                airspeedTape = airspeedTape,
                altitudeTape = altitudeTape,
                headingTape = headingTape,
                flightPathVector = fpv,
                gLoadBar = gBar,
                aoaBar = aoaBar,
                cautionFlags = flags,
                layout = FlightHudLayout(),
                backgroundArgb = FlightHudOptics.VOID_BACKGROUND_ARGB,
                backgroundHex = FlightHudOptics.VOID_BACKGROUND_HEX,
            )
        }

        // ── Pitch ladder ────────────────────────────────────────────────────

        private fun buildPitchLadder(pitchDeg: Float, rollDeg: Float): List<PitchLadderRung> {
            val rungs = ArrayList<PitchLadderRung>(12)
            val halfW = FlightHudOptics.LADDER_HALF_WIDTH_DEG
            val halfH = FlightHudOptics.LADDER_HALF_HEIGHT_DEG
            var wholePitch = -90
            while (wholePitch <= 90) {
                val rungPitch = wholePitch.toFloat()
                val relativeY = rungPitch - pitchDeg
                val isHorizon = wholePitch == 0
                val halfLength = if (isHorizon) {
                    FlightHudOptics.HORIZON_RUNG_HALF_LENGTH_DEG
                } else {
                    FlightHudOptics.MINOR_RUNG_HALF_LENGTH_DEG
                }
                val start = rotateForRoll(-halfLength, relativeY, rollDeg)
                val end = rotateForRoll(halfLength, relativeY, rollDeg)
                val clipped = clipSegmentToWindow(
                    start.x,
                    start.y,
                    end.x,
                    end.y,
                    halfW,
                    halfH,
                )
                if (clipped != null) {
                    val mid = rotateForRoll(0f, relativeY, rollDeg)
                    rungs += PitchLadderRung(
                        pitchDeg = rungPitch,
                        startXDeg = clipped.startX,
                        startYDeg = clipped.startY,
                        endXDeg = clipped.endX,
                        endYDeg = clipped.endY,
                        labelXDeg = mid.x.coerceIn(-halfW, halfW),
                        labelYDeg = mid.y.coerceIn(-halfH, halfH),
                        isHorizon = isHorizon,
                        isPositive = wholePitch > 0,
                        isClipped = clipped.wasClipped,
                        label = wholePitch.toString(),
                    )
                }
                wholePitch += FlightHudOptics.PITCH_RUNG_STEP_DEG.toInt()
            }
            return rungs
        }

        // ── Bank pointer ────────────────────────────────────────────────────

        private fun buildBankPointer(rollDeg: Float): BankPointer {
            val radius = FlightHudOptics.BANK_ARC_RADIUS_DEG
            val ticks = FlightHudOptics.BANK_TICK_ANGLES_DEG.map { angle ->
                val radians = angle * PI / 180.0
                val magnitude = abs(angle)
                BankArcTick(
                    angleDeg = angle,
                    xDeg = (radius * sin(radians)).toFloat(),
                    yDeg = (radius * cos(radians)).toFloat(),
                    isMajor = magnitude == 0f || magnitude == 30f ||
                        magnitude == 45f || magnitude == 60f,
                )
            }
            val pointerRadians = rollDeg * PI / 180.0
            return BankPointer(
                rollDeg = rollDeg,
                pointerAngleDeg = rollDeg,
                pointerXDeg = (radius * sin(pointerRadians)).toFloat(),
                pointerYDeg = (radius * cos(pointerRadians)).toFloat(),
                arcRadiusDeg = radius,
                bankLimitDeg = FlightHudOptics.BANK_LIMIT_DEG,
                isSteep = abs(rollDeg) > FlightHudOptics.BANK_LIMIT_DEG,
                isInverted = abs(rollDeg) > 90f,
                ticks = ticks,
            )
        }

        // ── Airspeed tape ───────────────────────────────────────────────────

        private fun buildAirspeedTape(airspeedKts: Float): ScrollingTape {
            val halfSpan = FlightHudOptics.AIRSPEED_TAPE_HALF_SPAN_KTS
            val step = FlightHudOptics.AIRSPEED_TICK_STEP_KTS
            val degPerKt = FlightHudOptics.TAPE_HALF_HEIGHT_DEG / halfSpan
            val first = floor((airspeedKts - halfSpan) / step).toInt() * step.toInt()
            val last = ceil((airspeedKts + halfSpan) / step).toInt() * step.toInt()
            val ticks = ArrayList<TapeTick>()
            var value = first
            while (value <= last) {
                if (value >= FlightHudOptics.AIRSPEED_MIN_KTS.toInt() &&
                    value <= FlightHudOptics.AIRSPEED_MAX_KTS.toInt()
                ) {
                    val numeric = value.toFloat()
                    val offset = (numeric - airspeedKts) * degPerKt
                    if (abs(offset) <= FlightHudOptics.TAPE_HALF_HEIGHT_DEG + 1e-4f) {
                        val major = isStepMultiple(
                            numeric,
                            FlightHudOptics.AIRSPEED_MAJOR_STEP_KTS,
                        )
                        ticks += TapeTick(
                            value = numeric,
                            offsetDeg = offset,
                            label = if (major) value.toString() else "",
                            isMajor = major,
                        )
                    }
                }
                value += step.toInt()
            }
            return ScrollingTape(
                kind = TapeKind.AIRSPEED,
                currentValue = airspeedKts,
                valueLabel = airspeedKts.roundToInt().toString(),
                unitLabel = "KT",
                minValue = FlightHudOptics.AIRSPEED_MIN_KTS,
                maxValue = FlightHudOptics.AIRSPEED_MAX_KTS,
                halfSpan = halfSpan,
                halfHeightDeg = FlightHudOptics.TAPE_HALF_HEIGHT_DEG,
                accentArgb = FlightHudOptics.COLOR_CYAN,
                ticks = ticks,
            )
        }

        // ── Altitude tape ───────────────────────────────────────────────────

        private fun buildAltitudeTape(altitudeFt: Float): ScrollingTape {
            val halfSpan = FlightHudOptics.ALTITUDE_TAPE_HALF_SPAN_FT
            val step = FlightHudOptics.ALTITUDE_TICK_STEP_FT
            val degPerFt = FlightHudOptics.TAPE_HALF_HEIGHT_DEG / halfSpan
            val first = floor((altitudeFt - halfSpan) / step).toInt() * step.toInt()
            val last = ceil((altitudeFt + halfSpan) / step).toInt() * step.toInt()
            val ticks = ArrayList<TapeTick>()
            var value = first
            while (value <= last) {
                if (value >= FlightHudOptics.ALTITUDE_MIN_FT.toInt() &&
                    value <= FlightHudOptics.ALTITUDE_MAX_FT.toInt()
                ) {
                    val numeric = value.toFloat()
                    val offset = (numeric - altitudeFt) * degPerFt
                    if (abs(offset) <= FlightHudOptics.TAPE_HALF_HEIGHT_DEG + 1e-4f) {
                        val major = isStepMultiple(
                            numeric,
                            FlightHudOptics.ALTITUDE_MAJOR_STEP_FT,
                        )
                        ticks += TapeTick(
                            value = numeric,
                            offsetDeg = offset,
                            label = if (major) value.toString() else "",
                            isMajor = major,
                        )
                    }
                }
                value += step.toInt()
            }
            return ScrollingTape(
                kind = TapeKind.ALTITUDE,
                currentValue = altitudeFt,
                valueLabel = altitudeFt.roundToInt().toString(),
                unitLabel = "FT",
                minValue = FlightHudOptics.ALTITUDE_MIN_FT,
                maxValue = FlightHudOptics.ALTITUDE_MAX_FT,
                halfSpan = halfSpan,
                halfHeightDeg = FlightHudOptics.TAPE_HALF_HEIGHT_DEG,
                accentArgb = FlightHudOptics.COLOR_WHITE,
                ticks = ticks,
            )
        }

        // ── Compass heading tape ────────────────────────────────────────────

        private fun buildHeadingTape(headingDeg: Float): HeadingTape {
            val degPerDeg = FlightHudOptics.HEADING_TAPE_HALF_WIDTH_DEG /
                FlightHudOptics.HEADING_TAPE_HALF_SPAN_DEG
            val ticks = ArrayList<CompassTick>()
            var tick = 0
            while (tick < 360) {
                val delta = normalizeSignedDegrees(tick.toFloat() - headingDeg)
                if (abs(delta) <= FlightHudOptics.HEADING_TAPE_HALF_SPAN_DEG + 1e-4f) {
                    val cardinal = when (tick) {
                        0 -> "N"
                        90 -> "E"
                        180 -> "S"
                        270 -> "W"
                        else -> null
                    }
                    val major = tick % FlightHudOptics.HEADING_MAJOR_STEP_DEG.toInt() == 0
                    val label = cardinal ?: if (major) {
                        tick.toString().padStart(3, '0')
                    } else {
                        ""
                    }
                    ticks += CompassTick(
                        headingDeg = tick.toFloat(),
                        offsetXDeg = delta * degPerDeg,
                        label = label,
                        isMajor = major || cardinal != null,
                        isCardinal = cardinal != null,
                    )
                }
                tick += FlightHudOptics.HEADING_TICK_STEP_DEG.toInt()
            }
            val roundedHeading = headingDeg.roundToInt() % 360
            val nearestCardinal = when {
                headingDeg < 45f || headingDeg >= 315f -> "N"
                headingDeg < 135f -> "E"
                headingDeg < 225f -> "S"
                else -> "W"
            }
            return HeadingTape(
                headingDeg = headingDeg,
                headingLabel = "HDG " + roundedHeading.toString().padStart(3, '0'),
                nearestCardinal = nearestCardinal,
                halfSpanDeg = FlightHudOptics.HEADING_TAPE_HALF_SPAN_DEG,
                halfWidthDeg = FlightHudOptics.HEADING_TAPE_HALF_WIDTH_DEG,
                accentArgb = FlightHudOptics.COLOR_WHITE,
                ticks = ticks.sortedBy { it.offsetXDeg },
            )
        }

        // ── Flight-path vector ──────────────────────────────────────────────

        private fun buildFlightPathVector(
            sideslipDeg: Float,
            relativePitchDeg: Float,
            rollDeg: Float,
        ): FlightPathVector {
            val rotated = rotateForRoll(sideslipDeg, relativePitchDeg, rollDeg)
            val withinFov = abs(rotated.x) <= FlightHudOptics.HORIZONTAL_FOV_DEG * 0.5f &&
                abs(rotated.y) <= FlightHudOptics.VERTICAL_FOV_DEG * 0.5f
            val clampedX = rotated.x.coerceIn(
                -FlightHudOptics.LADDER_HALF_WIDTH_DEG,
                FlightHudOptics.LADDER_HALF_WIDTH_DEG,
            )
            val clampedY = rotated.y.coerceIn(
                -FlightHudOptics.LADDER_HALF_HEIGHT_DEG,
                FlightHudOptics.LADDER_HALF_HEIGHT_DEG,
            )
            return FlightPathVector(
                xDeg = clampedX,
                yDeg = clampedY,
                rawXDeg = rotated.x,
                rawYDeg = rotated.y,
                isWithinFov = withinFov,
                isClamped = clampedX != rotated.x || clampedY != rotated.y,
                accentArgb = FlightHudOptics.COLOR_PRIMARY,
            )
        }

        // ── G-load & AoA bars ───────────────────────────────────────────────

        private fun buildGLoadBar(gLoad: Float, maxGLoad: Float): InstrumentBar {
            val rangeMax = max(maxGLoad * 1.5f, 1f)
            val clamped = gLoad.coerceIn(0f, rangeMax)
            val exceeded = gLoad > maxGLoad
            return InstrumentBar(
                value = clamped,
                limit = maxGLoad,
                rangeMin = 0f,
                rangeMax = rangeMax,
                fillFraction = (clamped / rangeMax).coerceIn(0f, 1f),
                limitFraction = (maxGLoad / rangeMax).coerceIn(0f, 1f),
                isExceeded = exceeded,
                valueLabel = formatOneDecimal(gLoad),
                unitLabel = "G",
                accentArgb = if (exceeded) {
                    FlightHudOptics.COLOR_CRIMSON
                } else {
                    FlightHudOptics.COLOR_PRIMARY
                },
            )
        }

        private fun buildAoABar(aoaDeg: Float, maxAoaDeg: Float): InstrumentBar {
            val rangeMax = max(maxAoaDeg * 1.5f, 1f)
            val clamped = aoaDeg.coerceIn(0f, rangeMax)
            val exceeded = aoaDeg >= maxAoaDeg
            return InstrumentBar(
                value = clamped,
                limit = maxAoaDeg,
                rangeMin = 0f,
                rangeMax = rangeMax,
                fillFraction = (clamped / rangeMax).coerceIn(0f, 1f),
                limitFraction = (maxAoaDeg / rangeMax).coerceIn(0f, 1f),
                isExceeded = exceeded,
                valueLabel = formatOneDecimal(aoaDeg),
                unitLabel = "AOA",
                accentArgb = if (exceeded) {
                    FlightHudOptics.COLOR_CRIMSON
                } else {
                    FlightHudOptics.COLOR_CYAN
                },
            )
        }
    }
}
