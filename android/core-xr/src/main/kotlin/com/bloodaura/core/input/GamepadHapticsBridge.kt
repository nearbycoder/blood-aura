package com.bloodaura.core.input

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.voice.VoiceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Sony DualSense adaptive-trigger HID constants.
 *
 * Every trigger effect occupies an 11-byte block inside the DualSense output
 * report (bytes 10..20 = right trigger, bytes 21..31 = left trigger on USB
 * report `0x02`; Bluetooth wraps the same 47-byte payload in report `0x31`).
 *
 * Layout of one 11-byte block:
 *  - byte 0: effect mode opcode
 *  - bytes 1..2: little-endian 10-bit active-zone mask (bit `i` = zone `i`,
 *    where zone 0 is fully released and zone 9 is fully pulled)
 *  - bytes 3..6: little-endian packed 3-bit strength per zone (zone `i` at
 *    bits `3*i .. 3*i+2`), encoded as `strength - 1` for strengths `1..8`
 *  - bytes 7..8: reserved (zero)
 *  - byte 9: vibration frequency in Hz for mode `0x26`
 *  - byte 10: reserved (zero)
 */
object DualSenseTriggerMode {
    /** No resistance / effect disabled (`0x05` is the official off opcode). */
    const val OFF: Int = 0x05

    /** Continuous / section resistance (`0x21`, "feedback"). */
    const val FEEDBACK: Int = 0x21

    /** Breakpoint resistance with a release click (`0x25`, "weapon"). */
    const val WEAPON: Int = 0x25

    /** Trigger-body vibration at a chosen frequency (`0x26`). */
    const val VIBRATION: Int = 0x26

    const val CONTINUOUS_RESISTANCE: Int = FEEDBACK
    const val SECTION_RESISTANCE: Int = FEEDBACK
    const val WEAPON_BREAKPOINT: Int = WEAPON

    const val BLOCK_SIZE: Int = 11
    const val ZONE_COUNT: Int = 10
    const val MAX_FORCE: Int = 8
    const val MAX_FREQUENCY_HZ: Int = 255
}

/**
 * A single DualSense adaptive-trigger effect.
 *
 * Trigger travel is quantized into the ten hardware zones `0..9`; strengths
 * and amplitudes are `0..8` (`0` means "no force" and encodes as [OFF], which
 * mirrors the official SDK). Out-of-range inputs are clamped defensively so a
 * malformed call can never emit an invalid HID block.
 *
 * [WEAPON_BREAKPOINT] obeys the DualSense hardware window: the start breakpoint
 * is clamped into `2..7` and the end breakpoint into `start + 1 .. 8`.
 */
sealed interface AdaptiveTriggerEffect {
    /** True when this effect produces no trigger force (or encodes as OFF). */
    val isOff: Boolean

    /**
     * Writes the exact 11-byte DualSense trigger parameter block into
     * [destination] starting at [offset].
     *
     * @throws IllegalArgumentException when the destination slice is too small.
     */
    fun encodeInto(destination: ByteArray, offset: Int = 0)

    /** Returns a fresh 11-byte DualSense trigger parameter block. */
    fun encode(): ByteArray = ByteArray(DualSenseTriggerMode.BLOCK_SIZE).also { encodeInto(it, 0) }

    /** Disables every trigger effect. Encodes to opcode `0x05` + ten zero bytes. */
    data object OFF : AdaptiveTriggerEffect {
        override val isOff: Boolean get() = true

        override fun encodeInto(destination: ByteArray, offset: Int) {
            requireBlockBounds(destination, offset)
            destination.fill(0.toByte(), offset, offset + DualSenseTriggerMode.BLOCK_SIZE)
            destination[offset] = DualSenseTriggerMode.OFF.toByte()
        }

        override fun toString(): String = "OFF"
    }

    /**
     * Constant resistance from [startPos] through the end of travel (zone 9).
     *
     * @param startPos first resisting zone, `0..9`
     * @param force resistance strength, `0..8`; `0` encodes as [OFF]
     */
    data class CONTINUOUS_RESISTANCE(
        val startPos: Int,
        val force: Int,
    ) : AdaptiveTriggerEffect {
        override val isOff: Boolean get() = force <= 0

        override fun encodeInto(destination: ByteArray, offset: Int) {
            requireBlockBounds(destination, offset)
            if (isOff) {
                OFF.encodeInto(destination, offset)
                return
            }
            val start = startPos.coerceIn(0, DualSenseTriggerMode.ZONE_COUNT - 1)
            encodePackedZones(
                destination = destination,
                offset = offset,
                mode = DualSenseTriggerMode.FEEDBACK,
                startZone = start,
                endZone = DualSenseTriggerMode.ZONE_COUNT - 1,
                strength = force,
            )
        }
    }

    /**
     * Resistance confined to the travel section `startPos..endPos`.
     *
     * Encoded with the official feedback opcode `0x21`; zones outside the
     * section have their active-mask and strength bits cleared, so the trigger
     * pushes back only between [startPos] and [endPos].
     *
     * @param startPos first resisting zone, `0..9`
     * @param endPos last resisting zone, `0..9`; values below [startPos] or a
     *   non-positive [force] encode as [OFF]
     * @param force resistance strength, `0..8`
     */
    data class SECTION_RESISTANCE(
        val startPos: Int,
        val endPos: Int,
        val force: Int,
    ) : AdaptiveTriggerEffect {
        override val isOff: Boolean get() = force <= 0 || endPos < startPos

        override fun encodeInto(destination: ByteArray, offset: Int) {
            requireBlockBounds(destination, offset)
            if (isOff) {
                OFF.encodeInto(destination, offset)
                return
            }
            val start = startPos.coerceIn(0, DualSenseTriggerMode.ZONE_COUNT - 1)
            val end = endPos.coerceIn(start, DualSenseTriggerMode.ZONE_COUNT - 1)
            encodePackedZones(
                destination = destination,
                offset = offset,
                mode = DualSenseTriggerMode.FEEDBACK,
                startZone = start,
                endZone = end,
                strength = force,
            )
        }
    }

    /**
     * Weapon-style breakpoint: resist between [startPos] and [endPos], then
     * release sharply at the end breakpoint (official opcode `0x25`).
     *
     * Hardware-valid breakpoint zones are `start = 2..7`, `end = start+1..8`;
     * inputs outside that window are clamped into it before encoding.
     *
     * @param startPos start breakpoint zone
     * @param endPos end breakpoint zone
     * @param force breakpoint strength `0..8`; `0` encodes as [OFF]
     */
    data class WEAPON_BREAKPOINT(
        val startPos: Int,
        val endPos: Int,
        val force: Int,
    ) : AdaptiveTriggerEffect {
        override val isOff: Boolean get() = force <= 0

        override fun encodeInto(destination: ByteArray, offset: Int) {
            requireBlockBounds(destination, offset)
            if (isOff) {
                OFF.encodeInto(destination, offset)
                return
            }
            destination.fill(0.toByte(), offset, offset + DualSenseTriggerMode.BLOCK_SIZE)
            val start = startPos.coerceIn(2, 7)
            val end = endPos.coerceIn(start + 1, 8)
            val breakpoints = (1 shl start) or (1 shl end)
            val strength = force.coerceIn(1, DualSenseTriggerMode.MAX_FORCE) - 1
            destination[offset] = DualSenseTriggerMode.WEAPON.toByte()
            destination[offset + 1] = (breakpoints and 0xFF).toByte()
            destination[offset + 2] = ((breakpoints ushr 8) and 0xFF).toByte()
            destination[offset + 3] = (strength and 0x07).toByte()
        }
    }

    /**
     * Trigger-body vibration from [startPos] through zone 9.
     *
     * @param startPos first vibrating zone, `0..9`
     * @param amplitude vibration strength `0..8`; `0` encodes as [OFF]
     * @param frequencyHz vibration frequency `1..255` Hz; `0` encodes as
     *   [OFF] and values above 255 clamp to 255
     */
    data class VIBRATION(
        val startPos: Int,
        val amplitude: Int,
        val frequencyHz: Int,
    ) : AdaptiveTriggerEffect {
        override val isOff: Boolean get() = amplitude <= 0 || frequencyHz <= 0

        override fun encodeInto(destination: ByteArray, offset: Int) {
            requireBlockBounds(destination, offset)
            if (isOff) {
                OFF.encodeInto(destination, offset)
                return
            }
            val start = startPos.coerceIn(0, DualSenseTriggerMode.ZONE_COUNT - 1)
            val frequency = frequencyHz.coerceIn(1, DualSenseTriggerMode.MAX_FREQUENCY_HZ)
            encodePackedZones(
                destination = destination,
                offset = offset,
                mode = DualSenseTriggerMode.VIBRATION,
                startZone = start,
                endZone = DualSenseTriggerMode.ZONE_COUNT - 1,
                strength = amplitude,
                frequencyHz = frequency,
            )
        }
    }

    companion object {
        const val BLOCK_SIZE: Int = DualSenseTriggerMode.BLOCK_SIZE
        const val ZONE_COUNT: Int = DualSenseTriggerMode.ZONE_COUNT

        fun encode(effect: AdaptiveTriggerEffect): ByteArray = effect.encode()

        fun encodeInto(effect: AdaptiveTriggerEffect, destination: ByteArray, offset: Int = 0) {
            effect.encodeInto(destination, offset)
        }

        fun off(): AdaptiveTriggerEffect = OFF

        fun continuousResistance(startPos: Int, force: Int): AdaptiveTriggerEffect =
            CONTINUOUS_RESISTANCE(startPos, force)

        fun sectionResistance(startPos: Int, endPos: Int, force: Int): AdaptiveTriggerEffect =
            SECTION_RESISTANCE(startPos, endPos, force)

        fun weaponBreakpoint(startPos: Int, endPos: Int, force: Int): AdaptiveTriggerEffect =
            WEAPON_BREAKPOINT(startPos, endPos, force)

        fun vibration(startPos: Int, amplitude: Int, frequencyHz: Int): AdaptiveTriggerEffect =
            VIBRATION(startPos, amplitude, frequencyHz)

        internal fun requireBlockBounds(destination: ByteArray, offset: Int) {
            require(offset >= 0 && offset <= destination.size - DualSenseTriggerMode.BLOCK_SIZE) {
                "Trigger block of ${DualSenseTriggerMode.BLOCK_SIZE} bytes at offset $offset " +
                    "does not fit in ${destination.size} bytes"
            }
        }

        internal fun encodePackedZones(
            destination: ByteArray,
            offset: Int,
            mode: Int,
            startZone: Int,
            endZone: Int,
            strength: Int,
            frequencyHz: Int = 0,
        ) {
            destination.fill(0.toByte(), offset, offset + DualSenseTriggerMode.BLOCK_SIZE)
            var activeZones = 0
            var strengthZones = 0
            val packedStrength = (strength.coerceIn(1, DualSenseTriggerMode.MAX_FORCE) - 1) and 0x07
            for (zone in startZone..endZone) {
                activeZones = activeZones or (1 shl zone)
                strengthZones = strengthZones or (packedStrength shl (3 * zone))
            }
            destination[offset] = mode.toByte()
            destination[offset + 1] = (activeZones and 0xFF).toByte()
            destination[offset + 2] = ((activeZones ushr 8) and 0xFF).toByte()
            destination[offset + 3] = (strengthZones and 0xFF).toByte()
            destination[offset + 4] = ((strengthZones ushr 8) and 0xFF).toByte()
            destination[offset + 5] = ((strengthZones ushr 16) and 0xFF).toByte()
            destination[offset + 6] = ((strengthZones ushr 24) and 0xFF).toByte()
            destination[offset + 9] = (frequencyHz and 0xFF).toByte()
        }
    }
}

/**
 * 24-bit sRGB lightbar color for the DualSense lightbar and player LEDs.
 *
 * Channel values are validated into `0..255`; [scaled] is used for breathing
 * or pulsing brightness without mutating the configured base color.
 */
data class ControllerLedColor(
    val r: Int,
    val g: Int,
    val b: Int,
) {
    init {
        require(r in 0..255) { "Red channel must be in 0..255, was $r" }
        require(g in 0..255) { "Green channel must be in 0..255, was $g" }
        require(b in 0..255) { "Blue channel must be in 0..255, was $b" }
    }

    /** Returns a brightness-scaled copy; [brightness] is clamped to `0..1`. */
    fun scaled(brightness: Float): ControllerLedColor {
        val factor = if (brightness.isNaN()) 0f else brightness.coerceIn(0f, 1f)
        return ControllerLedColor(
            r = (r * factor).roundToInt().coerceIn(0, 255),
            g = (g * factor).roundToInt().coerceIn(0, 255),
            b = (b * factor).roundToInt().coerceIn(0, 255),
        )
    }

    fun toRgbInt(): Int = (r shl 16) or (g shl 8) or b

    fun toByteArray(): ByteArray = byteArrayOf(r.toByte(), g.toByte(), b.toByte())

    fun toHex(): String = "#%02X%02X%02X".format(r, g, b)

    companion object {
        val OFF: ControllerLedColor = ControllerLedColor(0, 0, 0)
        val CRIMSON: ControllerLedColor = ControllerLedColor(0xFF, 0x3B, 0x5C)
        val PRISM_CYAN: ControllerLedColor = ControllerLedColor(0x38, 0xBD, 0xF8)
        val DIM_AMBER: ControllerLedColor = ControllerLedColor(0xB4, 0x6A, 0x1E)
        val FOCUS_VIOLET: ControllerLedColor = ControllerLedColor(0x8B, 0x7C, 0xF6)
        val PARTY_MAGENTA: ControllerLedColor = ControllerLedColor(0xFF, 0x2D, 0xAA)
        val PULSING_CYAN: ControllerLedColor = ControllerLedColor(0x22, 0xD3, 0xEE)
        val VOICE_CYAN: ControllerLedColor = PULSING_CYAN

        /**
         * Mirrors Blood Aura's active spatial mode:
         *  - Hyper Gaming → Blood Crimson
         *  - Command Center → Prism Cyan
         *  - IMAX Cinema → Dim Amber
         *  - Focus Pod → calm Focus Violet
         *  - Spatial Sandbox → arcade Party Magenta
         */
        fun forMode(mode: AuraMode): ControllerLedColor = when (mode) {
            AuraMode.COMMAND_CENTER -> PRISM_CYAN
            AuraMode.IMAX_CINEMA -> DIM_AMBER
            AuraMode.HYPER_GAMING -> CRIMSON
            AuraMode.FOCUS_POD -> FOCUS_VIOLET
            AuraMode.SPATIAL_PARTY -> PARTY_MAGENTA
        }

        /** Parses `#RRGGBB` or `RRGGBB`. */
        fun fromHex(hex: String): ControllerLedColor {
            val clean = hex.trim().removePrefix("#")
            require(clean.length == 6 && clean.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                "Expected a #RRGGBB hex color, was '$hex'"
            }
            return ControllerLedColor(
                r = clean.substring(0, 2).toInt(16),
                g = clean.substring(2, 4).toInt(16),
                b = clean.substring(4, 6).toInt(16),
            )
        }
    }
}

/**
 * Complete lightbar / player-LED frame for one controller.
 *
 * [color] is the configured base color; [brightness] is the animated pulse
 * factor (`0..1`) that produces [effectiveColor]. [playerLedsMask] is the
 * 5-bit DualSense player LED bitmask (bit 0 = leftmost LED).
 */
data class ControllerLedState(
    val color: ControllerLedColor,
    val pulsing: Boolean = false,
    val pulsePhase: Float = 0f,
    val brightness: Float = 1f,
    val playerLedsMask: Int = PLAYER_LEDS_ALL,
) {
    init {
        require(playerLedsMask in 0..PLAYER_LEDS_ALL) {
            "Player LED mask must fit the 5 DualSense LEDs, was $playerLedsMask"
        }
    }

    val effectiveColor: ControllerLedColor get() = color.scaled(brightness)

    val isVisible: Boolean get() = effectiveColor != ControllerLedColor.OFF

    companion object {
        const val PLAYER_LEDS_ALL: Int = 0x1F
        const val PLAYER_LEDS_CENTER: Int = 0x04
        const val PLAYER_LEDS_OFF: Int = 0x00

        fun solid(color: ControllerLedColor, playerLedsMask: Int = PLAYER_LEDS_ALL): ControllerLedState =
            ControllerLedState(color = color, pulsing = false, playerLedsMask = playerLedsMask)
    }
}

/** Charging state derived from the battery percentage and charging flag. */
enum class BatteryChargeState {
    DISCHARGING,
    CHARGING,
    FULL,
}

/** Severity of a controller battery warning. */
enum class BatteryAlertLevel(val label: String) {
    NONE("Battery OK"),
    LOW("Low battery"),
    CRITICAL("Critical battery"),
}

/** Alias kept for callers that prefer the shorter warning name. */
typealias BatteryAlert = BatteryAlertLevel

/**
 * Battery telemetry snapshot for a connected gamepad.
 *
 * Low-battery warning starts at `<= 15%`; critical starts at `<= 5%`.
 * Estimated remaining minutes default to a DualSense-like 8 hour runtime while
 * discharging, or a 90 minute top-up while charging; callers may pass a
 * measured value explicitly.
 */
data class ControllerBatteryInfo(
    val levelPercent: Int = 100,
    val charging: Boolean = false,
    val estimatedRemainingMinutes: Int = estimateControllerRemainingMinutes(levelPercent, charging),
) {
    init {
        require(levelPercent in 0..100) { "Battery level must be within 0..100, was $levelPercent" }
        require(estimatedRemainingMinutes >= 0) {
            "Estimated remaining minutes must be >= 0, was $estimatedRemainingMinutes"
        }
    }

    val alertLevel: BatteryAlertLevel
        get() = when {
            levelPercent <= CRITICAL_BATTERY_THRESHOLD_PERCENT -> BatteryAlertLevel.CRITICAL
            levelPercent <= LOW_BATTERY_THRESHOLD_PERCENT -> BatteryAlertLevel.LOW
            else -> BatteryAlertLevel.NONE
        }

    val alert: BatteryAlertLevel get() = alertLevel

    val isLowBattery: Boolean get() = alertLevel != BatteryAlertLevel.NONE

    val isCriticalBattery: Boolean get() = alertLevel == BatteryAlertLevel.CRITICAL

    /** True when the battery percentage is in the battery-saver band (below 20%). */
    val belowBatterySaverThreshold: Boolean get() = levelPercent < BATTERY_SAVER_THRESHOLD_PERCENT

    /**
     * Battery saver engages below 20% while running on battery; plugging in a
     * charger lifts the 50% rumble reduction even if the pack is still low.
     */
    val batterySaverRecommended: Boolean get() = belowBatterySaverThreshold && !charging

    val chargeState: BatteryChargeState
        get() = when {
            charging && levelPercent >= 100 -> BatteryChargeState.FULL
            charging -> BatteryChargeState.CHARGING
            else -> BatteryChargeState.DISCHARGING
        }

    val isCharging: Boolean get() = charging
    val isFull: Boolean get() = levelPercent >= 100

    val statusLabel: String
        get() = when {
            charging && levelPercent >= 100 -> "Full 100%"
            charging -> "Charging $levelPercent%"
            levelPercent >= 100 -> "Full 100%"
            else -> "$levelPercent% · $estimatedRemainingMinutes min"
        }

    companion object {
        const val LOW_BATTERY_THRESHOLD_PERCENT: Int = 15
        const val CRITICAL_BATTERY_THRESHOLD_PERCENT: Int = 5
        const val BATTERY_SAVER_THRESHOLD_PERCENT: Int = 20
        const val FULL_CHARGE_RUNTIME_MINUTES: Int = 480
        const val FULL_RECHARGE_MINUTES: Int = 90

        fun estimateRemainingMinutes(levelPercent: Int, charging: Boolean): Int =
            estimateControllerRemainingMinutes(levelPercent, charging)
    }
}

/** Estimated remaining runtime (discharging) or minutes to full (charging). */
fun estimateControllerRemainingMinutes(levelPercent: Int, charging: Boolean): Int {
    val level = levelPercent.coerceIn(0, 100)
    return if (charging) {
        ((100 - level) * ControllerBatteryInfo.FULL_RECHARGE_MINUTES / 100.0).roundToInt()
    } else {
        (level * ControllerBatteryInfo.FULL_CHARGE_RUNTIME_MINUTES / 100.0).roundToInt()
    }
}

/** Thermal envelope of the controller SoC / charging board. */
enum class ControllerThermalState(val label: String) {
    NOMINAL("Nominal"),
    WARM("Warm"),
    HOT("Hot"),
    THROTTLED("Thermally throttled"),
}

/** Classifies a controller surface temperature into a coarse thermal state. */
fun controllerThermalStateFor(temperatureCelsius: Float): ControllerThermalState = when {
    temperatureCelsius.isNaN() -> ControllerThermalState.NOMINAL
    temperatureCelsius >= ControllerThermalInfo.THROTTLED_THRESHOLD_CELSIUS -> ControllerThermalState.THROTTLED
    temperatureCelsius >= ControllerThermalInfo.HOT_THRESHOLD_CELSIUS -> ControllerThermalState.HOT
    temperatureCelsius >= ControllerThermalInfo.WARM_THRESHOLD_CELSIUS -> ControllerThermalState.WARM
    else -> ControllerThermalState.NOMINAL
}

/** Battery/board thermal telemetry snapshot. */
data class ControllerThermalInfo(
    val temperatureCelsius: Float = DEFAULT_TEMPERATURE_CELSIUS,
    val state: ControllerThermalState = controllerThermalStateFor(temperatureCelsius),
) {
    init {
        require(!temperatureCelsius.isNaN()) { "Thermal telemetry must not be NaN" }
    }

    companion object {
        const val DEFAULT_TEMPERATURE_CELSIUS: Float = 32f
        const val WARM_THRESHOLD_CELSIUS: Float = 45f
        const val HOT_THRESHOLD_CELSIUS: Float = 55f
        const val THROTTLED_THRESHOLD_CELSIUS: Float = 65f
        const val MIN_TEMPERATURE_CELSIUS: Float = -40f
        const val MAX_TEMPERATURE_CELSIUS: Float = 125f
    }
}

/** Shape of the timed amplitude envelope applied to a [HapticPattern]. */
enum class HapticEnvelopeShape {
    /** Smooth single bell (sin) peak in the middle of the pattern. */
    SINE_PULSE {
        override fun evaluate(progress: Float): Float {
            val p = progress.coerceIn(0f, 1f)
            return sin(PI * p.toDouble()).toFloat().coerceIn(0f, 1f)
        }
    },

    /** Instant peak then quadratic decay to zero. */
    QUADRATIC_DECAY {
        override fun evaluate(progress: Float): Float {
            val remaining = 1f - progress.coerceIn(0f, 1f)
            return (remaining * remaining).coerceIn(0f, 1f)
        }
    },

    /** Fade in/out with a slow three-cycle tremolo sustain. */
    TREMOLO_SUSTAIN {
        override fun evaluate(progress: Float): Float {
            val p = progress.coerceIn(0f, 1f)
            val fadeIn = (p / 0.08f).coerceIn(0f, 1f)
            val fadeOut = ((1f - p) / 0.08f).coerceIn(0f, 1f)
            val fade = minOf(fadeIn, fadeOut)
            val tremolo = 0.82f + 0.18f * sin(2.0 * PI * 3.0 * p.toDouble()).toFloat()
            return (fade * tremolo).coerceIn(0f, 1f)
        }
    },

    /** Two distinct cardiac beats ("lub-dub") followed by silence. */
    DOUBLE_BEAT {
        override fun evaluate(progress: Float): Float {
            val p = progress.coerceIn(0f, 1f)
            val first = beatBump(p, start = 0f, width = 0.30f)
            val second = 0.72f * beatBump(p, start = 0.38f, width = 0.32f)
            return (first + second).coerceIn(0f, 1f)
        }
    },

    /** Very fast cubic decay for crisp UI ticks. */
    SHARP_TICK {
        override fun evaluate(progress: Float): Float {
            val remaining = 1f - progress.coerceIn(0f, 1f)
            return (remaining * remaining * remaining).coerceIn(0f, 1f)
        }
    },

    /** Deep 2.4-power decay for long explosion tails. */
    DEEP_DECAY {
        override fun evaluate(progress: Float): Float {
            val remaining = (1f - progress.coerceIn(0f, 1f)).toDouble()
            return remaining.pow(2.4).toFloat().coerceIn(0f, 1f)
        }
    },
    ;

    /** Evaluates this envelope at normalized [progress] (`0..1`). */
    abstract fun evaluate(progress: Float): Float

    private companion object {
        fun beatBump(progress: Float, start: Float, width: Float): Float {
            if (progress <= start || progress >= start + width) return 0f
            val local = (progress - start) / width
            return sin(PI * local.toDouble()).toFloat().coerceIn(0f, 1f)
        }
    }
}

/**
 * Semantic haptic waveform understood by every gamepad transport.
 *
 * Each pattern carries its own base low-frequency (rumble) and high-frequency
 * (HD haptics / voice-coil) intensities in `0..1`, a duration in milliseconds
 * and an [HapticEnvelopeShape]. Final motor output is always the base value
 * multiplied by the envelope, caller intensity, global master scale and the
 * battery-saver factor, then clipped to `0..1`.
 */
enum class HapticPattern(
    val durationMillis: Long,
    val baseLowIntensity: Float,
    val baseHighIntensity: Float,
    val envelopeShape: HapticEnvelopeShape,
) {
    /** Short rounded rumble pulse. */
    PULSE(
        durationMillis = 60L,
        baseLowIntensity = 0.65f,
        baseHighIntensity = 0.35f,
        envelopeShape = HapticEnvelopeShape.SINE_PULSE,
    ),

    /** Heavy low-end thump with a strong high-frequency crack. */
    IMPACT(
        durationMillis = 140L,
        baseLowIntensity = 0.95f,
        baseHighIntensity = 0.80f,
        envelopeShape = HapticEnvelopeShape.QUADRATIC_DECAY,
    ),

    /** Sustained engine idle hum with a gentle tremolo. */
    ENGINE_IDLE(
        durationMillis = 600L,
        baseLowIntensity = 0.40f,
        baseHighIntensity = 0.18f,
        envelopeShape = HapticEnvelopeShape.TREMOLO_SUSTAIN,
    ),

    /** Two-beat "lub-dub" pulse. */
    HEARTBEAT(
        durationMillis = 360L,
        baseLowIntensity = 0.80f,
        baseHighIntensity = 0.22f,
        envelopeShape = HapticEnvelopeShape.DOUBLE_BEAT,
    ),

    /** Tiny, predominantly high-frequency pinch confirmation tick. */
    UI_PINCH_TICK(
        durationMillis = 30L,
        baseLowIntensity = 0.18f,
        baseHighIntensity = 0.65f,
        envelopeShape = HapticEnvelopeShape.SHARP_TICK,
    ),

    /** Long, rumbling explosion tail that decays to silence. */
    EXPLOSION_DECAY(
        durationMillis = 900L,
        baseLowIntensity = 1.00f,
        baseHighIntensity = 0.90f,
        envelopeShape = HapticEnvelopeShape.DEEP_DECAY,
    ),
    ;

    val baseLowFrequency: Float get() = baseLowIntensity
    val baseHighFrequency: Float get() = baseHighIntensity

    /** Envelope amplitude at [progress] (`0..1`), independent of scale factors. */
    fun envelopeAt(progress: Float): Float = envelopeShape.evaluate(progress)
}

/**
 * One scheduled haptic output sample.
 *
 * [lowFrequency] and [highFrequency] are the final motor intensities in
 * `0..1` after envelope, intensity, master scale and battery saver have been
 * applied. [active] is false once the pattern has completed.
 */
data class HapticFrame(
    val pattern: HapticPattern? = null,
    val lowFrequency: Float = 0f,
    val highFrequency: Float = 0f,
    val envelope: Float = 0f,
    val elapsedMillis: Long = 0L,
    val durationMillis: Long = 0L,
    val progress: Float = 0f,
    val active: Boolean = false,
    val intensity: Float = 1f,
    val masterScale: Float = 1f,
    val batterySaverActive: Boolean = false,
    val timestampMillis: Long = 0L,
) {
    val lowMotorIntensity: Float get() = lowFrequency
    val highMotorIntensity: Float get() = highFrequency
    val lowFrequencyIntensity: Float get() = lowFrequency
    val highFrequencyIntensity: Float get() = highFrequency
    val isActive: Boolean get() = active
    val isSilent: Boolean get() = lowFrequency <= 0f && highFrequency <= 0f

    companion object {
        val IDLE: HapticFrame = HapticFrame()

        fun idle(timestampMillis: Long = 0L): HapticFrame = IDLE.copy(timestampMillis = timestampMillis)
    }
}

/**
 * Pure, deterministic rumble / HD-haptics waveform scheduler.
 *
 * The scheduler owns no clock and no side effects: callers pass the elapsed
 * time (or an absolute timestamp) and receive the scaled motor intensities.
 * This makes envelope decay and battery throttling reproducible in tests and
 * identical on every gamepad transport.
 */
class HapticWaveformScheduler {
    /** Envelope value of [pattern] at [elapsedMillis]; zero at/after completion. */
    fun envelopeAt(pattern: HapticPattern, elapsedMillis: Long): Float {
        val elapsed = elapsedMillis.coerceAtLeast(0L)
        if (elapsed >= pattern.durationMillis) return 0f
        val progress = elapsed.toFloat() / pattern.durationMillis.toFloat()
        return pattern.envelopeAt(progress)
    }

    fun isFinished(pattern: HapticPattern, elapsedMillis: Long): Boolean =
        elapsedMillis >= pattern.durationMillis

    /**
     * Samples [pattern] at [elapsedMillis] and returns the scaled frame.
     *
     * [intensity] and [masterScale] clamp to `0..1`. When [batterySaverActive]
     * is true, both motor intensities are reduced to 50%.
     */
    fun sample(
        pattern: HapticPattern,
        elapsedMillis: Long,
        intensity: Float = 1f,
        masterScale: Float = 1f,
        batterySaverActive: Boolean = false,
        timestampMillis: Long = 0L,
    ): HapticFrame {
        val elapsed = elapsedMillis.coerceAtLeast(0L)
        val finished = elapsed >= pattern.durationMillis
        val progress = if (finished) {
            1f
        } else {
            (elapsed.toFloat() / pattern.durationMillis.toFloat()).coerceIn(0f, 1f)
        }
        val envelope = if (finished) 0f else pattern.envelopeAt(progress)
        val safeIntensity = if (intensity.isNaN()) 0f else intensity.coerceIn(0f, 1f)
        val safeMaster = if (masterScale.isNaN()) 0f else masterScale.coerceIn(0f, 1f)
        val saverScale = if (batterySaverActive) GamepadHapticsBridge.BATTERY_SAVER_SCALE else 1f
        val gain = safeIntensity * safeMaster * saverScale
        return HapticFrame(
            pattern = if (finished) null else pattern,
            lowFrequency = (pattern.baseLowIntensity * envelope * gain).coerceIn(0f, 1f),
            highFrequency = (pattern.baseHighIntensity * envelope * gain).coerceIn(0f, 1f),
            envelope = envelope.coerceIn(0f, 1f),
            elapsedMillis = elapsed,
            durationMillis = pattern.durationMillis,
            progress = progress,
            active = !finished,
            intensity = safeIntensity,
            masterScale = safeMaster,
            batterySaverActive = batterySaverActive,
            timestampMillis = timestampMillis,
        )
    }
}

/**
 * Full observable snapshot published by [GamepadHapticsBridge].
 */
data class HapticsBridgeState(
    val activePattern: HapticPattern? = null,
    val activeIntensity: Float = 1f,
    val rumbleLow: Float = 0f,
    val rumbleHigh: Float = 0f,
    val envelope: Float = 0f,
    val elapsedMillis: Long = 0L,
    val durationMillis: Long = 0L,
    val isHapticActive: Boolean = false,
    val masterScale: Float = 1f,
    val battery: ControllerBatteryInfo = ControllerBatteryInfo(),
    val batterySaverActive: Boolean = false,
    val batteryAlert: BatteryAlertLevel = BatteryAlertLevel.NONE,
    val led: ControllerLedState = ControllerLedState(ControllerLedColor.PRISM_CYAN),
    val voiceListening: Boolean = false,
    val auraMode: AuraMode = AuraMode.COMMAND_CENTER,
    val leftTrigger: AdaptiveTriggerEffect = AdaptiveTriggerEffect.OFF,
    val rightTrigger: AdaptiveTriggerEffect = AdaptiveTriggerEffect.OFF,
    val thermal: ControllerThermalInfo = ControllerThermalInfo(),
    val lastTickMillis: Long = 0L,
) {
    val lowFrequencyIntensity: Float get() = rumbleLow
    val highFrequencyIntensity: Float get() = rumbleHigh
    val lowMotorIntensity: Float get() = rumbleLow
    val highMotorIntensity: Float get() = rumbleHigh
    val rumbleActive: Boolean get() = isHapticActive && (rumbleLow > 0f || rumbleHigh > 0f)

    val ledColor: ControllerLedColor get() = led.color
    val ledPulsing: Boolean get() = led.pulsing
    val ledPulsePhase: Float get() = led.pulsePhase
    val ledBrightness: Float get() = led.brightness
    val effectiveLedColor: ControllerLedColor get() = led.effectiveColor
    val playerLedsMask: Int get() = led.playerLedsMask

    val isBatteryLow: Boolean get() = battery.isLowBattery
    val isBatteryCritical: Boolean get() = battery.isCriticalBattery
    val batterySaverEngaged: Boolean get() = batterySaverActive
}

/**
 * Output transport for haptic/LED/trigger/battery telemetry writes.
 *
 * Implementations adapt these calls to Android `InputDevice` vibrator / HID
 * output reports in production, or record them in unit tests. Every method has
 * a no-op default; [NONE] is a ready-made sink for fire-and-forget usage.
 */
interface HapticTransportSink {
    /** One scheduled motor sample (also sent as a zero frame on completion/stop). */
    fun onHapticFrame(frame: HapticFrame) {}

    /** Lightbar / player-LED color and pulse frame. */
    fun onLedUpdate(state: ControllerLedState) {}

    /** DualSense adaptive-trigger effect pair for the left and right triggers. */
    fun onAdaptiveTriggers(left: AdaptiveTriggerEffect, right: AdaptiveTriggerEffect) {}

    /** Edge-triggered battery warning change (LOW, CRITICAL, or cleared NONE). */
    fun onBatteryAlert(alert: BatteryAlertLevel, battery: ControllerBatteryInfo) {}

    /** Edge-triggered thermal state change. */
    fun onThermalState(thermal: ControllerThermalInfo) {}

    companion object {
        val NONE: HapticTransportSink = object : HapticTransportSink {}

        fun noOp(): HapticTransportSink = NONE
    }
}

/**
 * DualSense adaptive trigger, multi-gamepad haptics, LED sync and
 * battery/thermal telemetry bridge for Blood Aura's spatial OS.
 *
 * The bridge is transport-agnostic: hardware writes go through
 * [HapticTransportSink], while [state] exposes a [StateFlow] snapshot for
 * Compose HUDs (gaming cockpit, cinema overlay, voice orb). Time is fully
 * deterministic: [play] arms a waveform, [tick] (alias [dispatch]) advances to
 * a caller-supplied timestamp and emits motor frames, and LED pulses are
 * computed from the same timestamp.
 *
 * Key behaviours:
 *  - **Adaptive triggers**: [setAdaptiveTriggers] / [setLeftTrigger] /
 *    [setRightTrigger] / [clearAdaptiveTriggers] publish and dispatch
 *    [AdaptiveTriggerEffect]s encoded as 11-byte DualSense HID blocks.
 *  - **Haptics**: [play] + [tick] schedule any [HapticPattern] with timed
 *    envelope decay, per-play intensity, global [setMasterScale] scaling and
 *    automatic 50% battery-saver throttling below 20% (while discharging).
 *  - **LED sync**: [setMode] mirrors the active [AuraMode] color;
 *    [setVoiceListening] overrides it with pulsing cyan while the NeuTTS
 *    Voice Orb listens and restores the mode color afterwards.
 *  - **Battery / thermal**: [updateBattery] emits edge-triggered low (`<=15%`)
 *    and critical (`<=5%`) alerts; [updateThermal] tracks thermal state.
 */
class GamepadHapticsBridge(
    private val sink: HapticTransportSink = HapticTransportSink.NONE,
    initialMode: AuraMode = AuraMode.COMMAND_CENTER,
    initialBattery: ControllerBatteryInfo = ControllerBatteryInfo(),
    masterScale: Float = 1f,
    batterySaverEnabled: Boolean = true,
    initialThermal: ControllerThermalInfo = ControllerThermalInfo(),
    private val scheduler: HapticWaveformScheduler = HapticWaveformScheduler(),
) {
    private var currentTimeMillis: Long = 0L
    private var activePattern: HapticPattern? = null
    private var activeStartMillis: Long = 0L
    private var activeIntensity: Float = 1f
    private var saverEnabled: Boolean = batterySaverEnabled
    private var voiceListening: Boolean = false
    private var ledPulseStartMillis: Long = 0L

    private val _state = MutableStateFlow(
        HapticsBridgeState(
            masterScale = sanitizeScale(masterScale),
            battery = initialBattery,
            batterySaverActive = batterySaverEnabled && initialBattery.batterySaverRecommended,
            batteryAlert = initialBattery.alertLevel,
            led = ControllerLedState.solid(ControllerLedColor.forMode(initialMode)),
            voiceListening = false,
            auraMode = initialMode,
            thermal = initialThermal,
        ),
    )

    /** Observable bridge snapshot for HUDs and diagnostics. */
    val state: StateFlow<HapticsBridgeState> = _state.asStateFlow()

    val isBatterySaverEnabled: Boolean get() = saverEnabled

    val batterySaverEnabled: Boolean get() = saverEnabled

    // ── DualSense adaptive triggers ─────────────────────────────────────────

    /** Sets both trigger effects, updates [state] and dispatches the pair. */
    fun setAdaptiveTriggers(
        left: AdaptiveTriggerEffect,
        right: AdaptiveTriggerEffect,
    ) {
        _state.update { it.copy(leftTrigger = left, rightTrigger = right) }
        sink.onAdaptiveTriggers(left, right)
    }

    fun setLeftTrigger(effect: AdaptiveTriggerEffect) {
        setAdaptiveTriggers(effect, _state.value.rightTrigger)
    }

    fun setRightTrigger(effect: AdaptiveTriggerEffect) {
        setAdaptiveTriggers(_state.value.leftTrigger, effect)
    }

    /** Disables both triggers (official `0x05` off encoding on hardware). */
    fun clearAdaptiveTriggers() {
        setAdaptiveTriggers(AdaptiveTriggerEffect.OFF, AdaptiveTriggerEffect.OFF)
    }

    // ── Haptic playback ─────────────────────────────────────────────────────

    /**
     * Arms [pattern] to start at [startMillis] (defaults to the current bridge
     * time). State is updated immediately; motor output is emitted on the next
     * [tick]/[dispatch] so transports receive a strictly ordered frame stream.
     */
    fun play(
        pattern: HapticPattern,
        intensity: Float = 1f,
        startMillis: Long = currentTimeMillis,
    ): HapticFrame {
        val start = startMillis.coerceAtLeast(0L)
        val safeIntensity = sanitizeScale(intensity)
        activePattern = pattern
        activeStartMillis = start
        activeIntensity = safeIntensity
        if (start > currentTimeMillis) currentTimeMillis = start

        val current = _state.value
        val saver = saverEnabled && current.battery.batterySaverRecommended
        val frame = scheduler.sample(
            pattern = pattern,
            elapsedMillis = 0L,
            intensity = safeIntensity,
            masterScale = current.masterScale,
            batterySaverActive = saver,
            timestampMillis = start,
        )
        _state.update {
            it.copy(
                activePattern = pattern,
                activeIntensity = safeIntensity,
                isHapticActive = true,
                rumbleLow = frame.lowFrequency,
                rumbleHigh = frame.highFrequency,
                envelope = frame.envelope,
                elapsedMillis = 0L,
                durationMillis = pattern.durationMillis,
                batterySaverActive = saver,
                lastTickMillis = start,
            )
        }
        return frame
    }

    /** Alias for [play] with positional pattern/intensity. */
    fun startHaptic(pattern: HapticPattern, intensity: Float = 1f): HapticFrame =
        play(pattern, intensity, currentTimeMillis)

    /**
     * Advances the bridge to [nowMillis], samples the active waveform and
     * dispatches the resulting [HapticFrame] to the sink.
     *
     * When the active pattern completes, the terminal frame is emitted exactly
     * once (with zero motor intensities and `active = false`) and the active
     * pattern is cleared. Ticks with no active pattern emit nothing and return
     * [HapticFrame.idle].
     */
    fun tick(nowMillis: Long = currentTimeMillis): HapticFrame {
        currentTimeMillis = nowMillis
        val before = _state.value
        val saver = saverEnabled && before.battery.batterySaverRecommended
        val pattern = activePattern
        var next = before.copy(batterySaverActive = saver, lastTickMillis = nowMillis)
        val frame: HapticFrame

        if (pattern != null) {
            val elapsed = (nowMillis - activeStartMillis).coerceAtLeast(0L)
            val sampled = scheduler.sample(
                pattern = pattern,
                elapsedMillis = elapsed,
                intensity = activeIntensity,
                masterScale = before.masterScale,
                batterySaverActive = saver,
                timestampMillis = nowMillis,
            )
            frame = if (sampled.active) sampled else sampled.copy(pattern = null)
            if (sampled.active) {
                next = next.copy(
                    activePattern = pattern,
                    activeIntensity = activeIntensity,
                    isHapticActive = true,
                    rumbleLow = frame.lowFrequency,
                    rumbleHigh = frame.highFrequency,
                    envelope = frame.envelope,
                    elapsedMillis = frame.elapsedMillis,
                    durationMillis = pattern.durationMillis,
                )
            } else {
                activePattern = null
                next = next.copy(
                    activePattern = null,
                    activeIntensity = 1f,
                    isHapticActive = false,
                    rumbleLow = 0f,
                    rumbleHigh = 0f,
                    envelope = 0f,
                    elapsedMillis = frame.elapsedMillis,
                    durationMillis = pattern.durationMillis,
                )
            }
            sink.onHapticFrame(frame)
        } else {
            frame = HapticFrame.idle(timestampMillis = nowMillis)
            next = next.copy(
                activePattern = null,
                isHapticActive = false,
                rumbleLow = 0f,
                rumbleHigh = 0f,
                envelope = 0f,
            )
        }

        val ledAfter = computeLedState(next.led, nowMillis)
        next = next.copy(led = ledAfter)
        _state.value = next
        if (ledAfter != before.led) sink.onLedUpdate(ledAfter)
        return frame
    }

    /** Deterministic alias for [tick]. */
    fun dispatch(nowMillis: Long = currentTimeMillis): HapticFrame = tick(nowMillis)

    /**
     * Immediately cancels the active waveform, updates state to silent and
     * dispatches a zero frame so hardware motors stop.
     */
    fun stopHaptics(nowMillis: Long = currentTimeMillis): HapticFrame {
        currentTimeMillis = nowMillis
        val pattern = activePattern
        activePattern = null
        val current = _state.value
        val saver = saverEnabled && current.battery.batterySaverRecommended
        val elapsed = if (pattern != null) (nowMillis - activeStartMillis).coerceAtLeast(0L) else 0L
        val frame = HapticFrame(
            pattern = null,
            elapsedMillis = elapsed,
            durationMillis = pattern?.durationMillis ?: 0L,
            progress = 1f,
            active = false,
            intensity = 1f,
            masterScale = current.masterScale,
            batterySaverActive = saver,
            timestampMillis = nowMillis,
        )
        _state.update {
            it.copy(
                activePattern = null,
                activeIntensity = 1f,
                isHapticActive = false,
                rumbleLow = 0f,
                rumbleHigh = 0f,
                envelope = 0f,
                elapsedMillis = elapsed,
                durationMillis = pattern?.durationMillis ?: it.durationMillis,
                batterySaverActive = saver,
                lastTickMillis = nowMillis,
            )
        }
        sink.onHapticFrame(frame)
        return frame
    }

    /** Alias for [stopHaptics]. */
    fun stop(nowMillis: Long = currentTimeMillis): HapticFrame = stopHaptics(nowMillis)

    /** Global master rumble scale `0..1`; multiplies every playback frame. */
    fun setMasterScale(scale: Float) {
        val safe = sanitizeScale(scale)
        _state.update { state ->
            val pattern = activePattern
            if (pattern == null) {
                state.copy(masterScale = safe)
            } else {
                val saver = saverEnabled && state.battery.batterySaverRecommended
                val elapsed = (currentTimeMillis - activeStartMillis).coerceAtLeast(0L)
                val sample = scheduler.sample(
                    pattern = pattern,
                    elapsedMillis = elapsed,
                    intensity = activeIntensity,
                    masterScale = safe,
                    batterySaverActive = saver,
                    timestampMillis = currentTimeMillis,
                )
                state.copy(
                    masterScale = safe,
                    rumbleLow = sample.lowFrequency,
                    rumbleHigh = sample.highFrequency,
                    envelope = sample.envelope,
                    elapsedMillis = sample.elapsedMillis,
                    batterySaverActive = saver,
                )
            }
        }
    }

    // ── Lightbar / player LED sync ──────────────────────────────────────────

    /** Mirrors the active Blood Aura spatial mode onto the controller LEDs. */
    fun setMode(mode: AuraMode) {
        val current = _state.value
        val updatedLed = if (voiceListening) {
            current.led
        } else {
            ControllerLedState.solid(ControllerLedColor.forMode(mode))
        }
        _state.value = current.copy(auraMode = mode, led = updatedLed)
        if (updatedLed != current.led) sink.onLedUpdate(updatedLed)
    }

    /**
     * Pulses the lightbar cyan while the NeuTTS Voice Orb is listening, then
     * restores the color of the active [AuraMode] when listening stops.
     */
    fun setVoiceListening(listening: Boolean, atMillis: Long = currentTimeMillis) {
        if (voiceListening == listening) return
        voiceListening = listening
        val current = _state.value
        val updatedLed = if (listening) {
            ledPulseStartMillis = atMillis
            ControllerLedState(
                color = ControllerLedColor.PULSING_CYAN,
                pulsing = true,
                pulsePhase = 0f,
                brightness = pulseBrightness(0f),
                playerLedsMask = ControllerLedState.PLAYER_LEDS_ALL,
            )
        } else {
            ControllerLedState.solid(ControllerLedColor.forMode(current.auraMode))
        }
        _state.value = current.copy(voiceListening = listening, led = updatedLed)
        sink.onLedUpdate(updatedLed)
    }

    /** Mirrors the on-device voice loop's state onto the pulsing LED cue. */
    fun syncVoiceState(voiceState: VoiceState, atMillis: Long = currentTimeMillis) {
        setVoiceListening(voiceState == VoiceState.LISTENING, atMillis)
    }

    // ── Battery telemetry ───────────────────────────────────────────────────

    /**
     * Applies a clamped battery reading and emits an alert transition when the
     * warning level changes. Also recalculates battery-saver throttling.
     */
    fun updateBattery(levelPercent: Int, charging: Boolean = false): ControllerBatteryInfo =
        updateBattery(ControllerBatteryInfo(levelPercent = levelPercent.coerceIn(0, 100), charging = charging))

    /** Applies a prepared [ControllerBatteryInfo] snapshot. */
    fun updateBattery(info: ControllerBatteryInfo): ControllerBatteryInfo {
        val previous = _state.value
        val saver = saverEnabled && info.batterySaverRecommended
        _state.update {
            it.copy(
                battery = info,
                batteryAlert = info.alertLevel,
                batterySaverActive = saver,
            )
        }
        if (info.alertLevel != previous.batteryAlert) {
            sink.onBatteryAlert(info.alertLevel, info)
        }
        refreshActiveFrameForScaling()
        return info
    }

    /** Enables/disables the automatic below-20% rumble reduction. */
    fun setBatterySaverEnabled(enabled: Boolean) {
        if (saverEnabled == enabled) return
        saverEnabled = enabled
        val saver = enabled && _state.value.battery.batterySaverRecommended
        _state.update { it.copy(batterySaverActive = saver) }
        refreshActiveFrameForScaling()
    }

    // ── Thermal telemetry ───────────────────────────────────────────────────

    /** Updates thermal telemetry from a clamped Celsius reading. */
    fun updateThermal(temperatureCelsius: Float): ControllerThermalInfo {
        val safe = if (temperatureCelsius.isNaN()) {
            ControllerThermalInfo.DEFAULT_TEMPERATURE_CELSIUS
        } else {
            temperatureCelsius.coerceIn(
                ControllerThermalInfo.MIN_TEMPERATURE_CELSIUS,
                ControllerThermalInfo.MAX_TEMPERATURE_CELSIUS,
            )
        }
        return updateThermal(ControllerThermalInfo(temperatureCelsius = safe))
    }

    /** Applies a prepared [ControllerThermalInfo] snapshot. */
    fun updateThermal(info: ControllerThermalInfo): ControllerThermalInfo {
        val previous = _state.value.thermal
        _state.update { it.copy(thermal = info) }
        if (info.state != previous.state) {
            sink.onThermalState(info)
        }
        return info
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun refreshActiveFrameForScaling() {
        val pattern = activePattern ?: return
        val current = _state.value
        val elapsed = (currentTimeMillis - activeStartMillis).coerceAtLeast(0L)
        val saver = saverEnabled && current.battery.batterySaverRecommended
        val sample = scheduler.sample(
            pattern = pattern,
            elapsedMillis = elapsed,
            intensity = activeIntensity,
            masterScale = current.masterScale,
            batterySaverActive = saver,
            timestampMillis = currentTimeMillis,
        )
        _state.update {
            it.copy(
                rumbleLow = sample.lowFrequency,
                rumbleHigh = sample.highFrequency,
                envelope = sample.envelope,
                elapsedMillis = sample.elapsedMillis,
                batterySaverActive = saver,
            )
        }
    }

    private fun computeLedState(led: ControllerLedState, nowMillis: Long): ControllerLedState {
        if (!led.pulsing) {
            return if (led.pulsePhase == 0f && led.brightness == 1f) {
                led
            } else {
                led.copy(pulsePhase = 0f, brightness = 1f)
            }
        }
        val elapsed = (nowMillis - ledPulseStartMillis).coerceAtLeast(0L)
        val phase = ((elapsed % LED_PULSE_PERIOD_MS).toFloat() / LED_PULSE_PERIOD_MS.toFloat())
            .coerceIn(0f, 1f)
        return led.copy(pulsePhase = phase, brightness = pulseBrightness(phase))
    }

    private fun pulseBrightness(phase: Float): Float {
        val p = phase.coerceIn(0f, 1f).toDouble()
        val wave = 0.5 - 0.5 * cos(2.0 * PI * p)
        return (LED_PULSE_MIN_BRIGHTNESS + LED_PULSE_DEPTH * wave).toFloat().coerceIn(0f, 1f)
    }

    private fun sanitizeScale(value: Float): Float =
        if (value.isNaN()) 0f else value.coerceIn(0f, 1f)

    companion object {
        /** Battery percentage below which rumble is automatically halved. */
        const val BATTERY_SAVER_THRESHOLD_PERCENT: Int =
            ControllerBatteryInfo.BATTERY_SAVER_THRESHOLD_PERCENT

        const val LOW_BATTERY_THRESHOLD_PERCENT: Int =
            ControllerBatteryInfo.LOW_BATTERY_THRESHOLD_PERCENT

        const val CRITICAL_BATTERY_THRESHOLD_PERCENT: Int =
            ControllerBatteryInfo.CRITICAL_BATTERY_THRESHOLD_PERCENT

        /** Multiplier applied to both motors while battery saver is active. */
        const val BATTERY_SAVER_SCALE: Float = 0.5f

        /** Period of the pulsing-cyan voice-listening lightbar cue. */
        const val LED_PULSE_PERIOD_MS: Long = 1_200L

        const val LED_PULSE_MIN_BRIGHTNESS: Float = 0.30f
        const val LED_PULSE_DEPTH: Float = 0.70f

        /** DualSense USB output report ID that carries the 47-byte body. */
        const val DUALSENSE_USB_REPORT_ID: Int = 0x02

        /** DualSense Bluetooth output report ID. */
        const val DUALSENSE_BLUETOOTH_REPORT_ID: Int = 0x31
    }
}
