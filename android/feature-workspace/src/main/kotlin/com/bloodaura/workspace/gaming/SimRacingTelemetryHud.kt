package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToLong
import kotlin.math.sqrt

// ── Formats, HUD models & evaluator outputs ─────────────────────────────────

/** Supported sim-racing UDP telemetry wire formats. */
@Serializable
enum class SimTelemetryFormat {
    /** Forza Motorsport / Horizon "Data Out" little-endian binary packet (311 or 323 bytes). */
    FORZA_DATA_OUT,

    /** Assetto Corsa "acro" RTCarInfo binary struct (+ JSON handshaker support in the engine). */
    ASSETTO_CORSA_UDP,

    /** EA F1 standard 29-byte UDP header + 60-byte Car Telemetry struct per car. */
    F1_EA_UDP,

    /** Generic JSON telemetry blob for community bridges / simhub shims. */
    GENERIC_JSON,
}

/** Normalized telemetry snapshot produced by a format-specific decoder. */
data class SimTelemetrySnapshot(
    val format: SimTelemetryFormat = SimTelemetryFormat.GENERIC_JSON,
    val isRaceOn: Boolean = true,
    val speedKmh: Float = 0f,
    val rpm: Float = 0f,
    val maxRpm: Float = 0f,
    /** Raw gear value as encoded by the source format; see [gearLabelFor]. */
    val gear: Int = 0,
    val throttle: Float = 0f,
    val brake: Float = 0f,
    val clutch: Float = 0f,
    /** Steering input in [-1, 1], positive = right. */
    val steer: Float = 0f,
    val fuelLiters: Float? = null,
    val gForceLat: Float = 0f,
    val gForceLon: Float = 0f,
    /** Tire temperatures in °C ordered FL, FR, RL, RR. Empty when the format does not carry them. */
    val tireTempsC: List<Float> = emptyList(),
    val currentLapMs: Long = 0L,
    val lastLapMs: Long = 0L,
    val bestLapMs: Long = 0L,
    val lapNumber: Int = 0,
    val drs: Boolean = false,
    val revLightsPercent: Int = 0,
    val packetFormatYear: Int? = null,
    val gameYear: Int? = null,
    val packetId: Int? = null,
)

/** Tire corners in decoder order. */
enum class TireCorner { FL, FR, RL, RR }

/** Thermal classification for a single tire. */
enum class TireThermalState(val label: String, val accentArgb: Long) {
    COLD("COLD", 0xFF38BDF8L),
    OPTIMAL("OPTIMAL", 0xFF34D399L),
    HOT("HOT", 0xFFF5B942L),
    OVERHEATING("OVERHEATING", 0xFFFF3B5CL),
}

/** Progressive 15-LED shift-light bar output. */
enum class ShiftLightStage(val label: String) {
    OFF("OFF"),
    GREEN("GREEN"),
    AMBER("AMBER"),
    CRIMSON_FLASH("CRIMSON_FLASH"),
}

data class ShiftLightBar(
    val ledCount: Int = ShiftLightEvaluator.LED_COUNT,
    val ledsLit: Int = 0,
    val stage: ShiftLightStage = ShiftLightStage.OFF,
    val rpmFraction: Float = 0f,
    val flashOn: Boolean = false,
) {
    val accentArgb: Long
        get() = when (stage) {
            ShiftLightStage.OFF -> 0x00000000L
            ShiftLightStage.GREEN -> 0xFF34D399L
            ShiftLightStage.AMBER -> 0xFFF5B942L
            ShiftLightStage.CRIMSON_FLASH -> 0xFFFF3B5CL
        }
}

/** Inertial ball data for the spatial G-force widget. */
data class GForceBall(
    val lateralG: Float = 0f,
    val longitudinalG: Float = 0f,
    val magnitudeG: Float = 0f,
    val angleDegrees: Float = 0f,
)

/** Live fuel estimate derived from fuel consumption across completed laps. */
data class FuelEstimate(
    val fuelLiters: Float? = null,
    val fuelPerLapLiters: Float? = null,
    val lapsRemaining: Float? = null,
    val lowFuelAlert: Boolean = false,
)

/** Result of recording a completed lap against the personal best. */
data class LapDeltaResult(
    val lapTimeMs: Long,
    val personalBestMs: Long,
    /** Negative means faster than the previous personal best. */
    val deltaMs: Long,
    val isNewPersonalBest: Boolean,
)

/** Complete dashboard state projected onto Aura's additive optics. */
data class SimRacingHudState(
    val format: SimTelemetryFormat? = null,
    val connected: Boolean = false,
    val handshakeReceived: Boolean = false,
    val isRaceOn: Boolean = false,
    val packetCount: Long = 0L,
    val malformedPacketCount: Long = 0L,
    val lastPacketAtMillis: Long? = null,
    val lastError: String? = null,
    val speedKmh: Float = 0f,
    val rpm: Float = 0f,
    val maxRpm: Float = 0f,
    val gear: Int = 0,
    val gearLabel: String = "N",
    val throttle: Float = 0f,
    val brake: Float = 0f,
    val clutch: Float = 0f,
    val steer: Float = 0f,
    val shiftLights: ShiftLightBar = ShiftLightBar(),
    val gForceBall: GForceBall = GForceBall(),
    val tireTempsC: List<Float> = emptyList(),
    val tireStates: List<TireThermalState> = emptyList(),
    val fuelLiters: Float? = null,
    val fuelPerLapLiters: Float? = null,
    val lapsRemaining: Float? = null,
    val lowFuelAlert: Boolean = false,
    val currentLapMs: Long = 0L,
    val lastLapMs: Long = 0L,
    val personalBestLapMs: Long = 0L,
    val lapDeltaMs: Long? = null,
    val lapNumber: Int = 0,
    val sectorDeltasMs: List<Long> = emptyList(),
    val drs: Boolean = false,
    val revLightsPercent: Int = 0,
    val packetFormatYear: Int? = null,
    val gameYear: Int? = null,
) {
    val speedMph: Float get() = speedKmh * KMH_TO_MPH

    val shiftStage: ShiftLightStage get() = shiftLights.stage

    val hotTireCount: Int
        get() = tireStates.count { it == TireThermalState.HOT || it == TireThermalState.OVERHEATING }

    val hasOverheatingTire: Boolean
        get() = tireStates.any { it == TireThermalState.OVERHEATING }

    fun tireState(corner: TireCorner): TireThermalState? = tireStates.getOrNull(corner.ordinal)

    fun tireTempC(corner: TireCorner): Float? = tireTempsC.getOrNull(corner.ordinal)

    companion object {
        const val KMH_TO_MPH: Float = 0.6213712f
    }
}

/** Maps a format-specific raw gear value to its dashboard label. */
fun gearLabelFor(format: SimTelemetryFormat, gear: Int): String = when (format) {
    SimTelemetryFormat.F1_EA_UDP -> if (gear <= 0) "N" else gear.toString()
    else -> when (gear) {
        0, 255 -> "R"
        1 -> "N"
        else -> (gear - 1).toString()
    }
}

// ── Little-endian primitive readers (bounds are validated by callers) ───────

private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

private fun ByteArray.i8(offset: Int): Int = this[offset].toInt()

private fun ByteArray.u16Le(offset: Int): Int =
    (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

private fun ByteArray.i32Le(offset: Int): Int =
    (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16) or
        ((this[offset + 3].toInt() and 0xFF) shl 24)

private fun ByteArray.f32Le(offset: Int): Float = Float.fromBits(i32Le(offset))

private fun finiteClamped(value: Float, fallback: Float, min: Float, max: Float): Float =
    value.clampFinite(fallback, min, max)

private fun msFromSeconds(seconds: Float): Long {
    if (!seconds.isFinite() || seconds <= 0f) return 0L
    return (seconds * 1000.0).roundToLong().coerceIn(0L, 86_400_000L)
}

private fun msFromInt(raw: Int): Long = if (raw <= 0) 0L else raw.toLong().coerceAtMost(86_400_000L)

// ── Forza Data Out decoder ─────────────────────────────────────────────────

/**
 * Forza "Data Out" UDP decoder.
 *
 * Layout is little-endian. Sled block starts at `offset`; the dash block starts
 * at +244 for the 323-byte FH4/FM7 packet or +232 for the legacy 311-byte
 * packet (12-byte Horizon placeholder omitted).
 */
object ForzaUdpDecoder {
    const val PACKET_SIZE_323: Int = 323
    const val PACKET_SIZE_311: Int = 311
    private const val SLED_DASH_323: Int = 244
    private const val SLED_DASH_311: Int = 232

    fun decode(
        bytes: ByteArray,
        offset: Int = 0,
        tankCapacityLiters: Float = 50f,
    ): SimTelemetrySnapshot? {
        if (offset < 0) return null
        val available = bytes.size - offset
        val dashOffset = when {
            available >= PACKET_SIZE_323 -> offset + SLED_DASH_323
            available >= PACKET_SIZE_311 -> offset + SLED_DASH_311
            else -> return null
        }

        // Sled block (identical offsets in 311 and 323 packets).
        val isRaceOn = bytes.i32Le(offset) != 0
        val engineMaxRpm = finiteClamped(bytes.f32Le(offset + 8), 0f, 0f, 30_000f)
        val currentEngineRpm = finiteClamped(bytes.f32Le(offset + 16), 0f, 0f, 30_000f)
        val accelX = finiteClamped(bytes.f32Le(offset + 20), 0f, -10f, 10f)
        val accelY = finiteClamped(bytes.f32Le(offset + 24), 0f, -10f, 10f)
        val velocityX = finiteClamped(bytes.f32Le(offset + 32), 0f, -400f, 400f)
        val velocityY = finiteClamped(bytes.f32Le(offset + 36), 0f, -400f, 400f)
        val velocityZ = finiteClamped(bytes.f32Le(offset + 40), 0f, -400f, 400f)
        val velocityMs = sqrt(velocityX * velocityX + velocityY * velocityY + velocityZ * velocityZ)
        val speedKmh = (velocityMs * 3.6f).coerceIn(0f, 1000f)

        // Dash block.
        val tireFlF = finiteClamped(bytes.f32Le(dashOffset + 24), 32f, -40f, 400f)
        val tireFrF = finiteClamped(bytes.f32Le(dashOffset + 28), 32f, -40f, 400f)
        val tireRlF = finiteClamped(bytes.f32Le(dashOffset + 32), 32f, -40f, 400f)
        val tireRrF = finiteClamped(bytes.f32Le(dashOffset + 36), 32f, -40f, 400f)
        val fuelFraction = finiteClamped(bytes.f32Le(dashOffset + 44), 0f, 0f, 1f)
        val bestLapMs = msFromSeconds(bytes.f32Le(dashOffset + 52))
        val lastLapMs = msFromSeconds(bytes.f32Le(dashOffset + 56))
        val currentLapMs = msFromSeconds(bytes.f32Le(dashOffset + 60))
        val lapNumber = bytes.u16Le(dashOffset + 68)
        val throttle = bytes.u8(dashOffset + 71) / 255f
        val brake = bytes.u8(dashOffset + 72) / 255f
        val clutch = bytes.u8(dashOffset + 73) / 255f
        val gear = bytes.u8(dashOffset + 75)
        val steer = (bytes.i8(dashOffset + 76) / 127f).coerceIn(-1f, 1f)

        val tank = if (tankCapacityLiters.isFinite() && tankCapacityLiters > 0f) tankCapacityLiters else 50f

        return SimTelemetrySnapshot(
            format = SimTelemetryFormat.FORZA_DATA_OUT,
            isRaceOn = isRaceOn,
            speedKmh = speedKmh,
            rpm = currentEngineRpm,
            maxRpm = engineMaxRpm,
            gear = gear,
            throttle = throttle,
            brake = brake,
            clutch = clutch,
            steer = steer,
            fuelLiters = fuelFraction * tank,
            gForceLat = accelX,
            gForceLon = accelY,
            tireTempsC = listOf(
                fahrenheitToCelsius(tireFlF),
                fahrenheitToCelsius(tireFrF),
                fahrenheitToCelsius(tireRlF),
                fahrenheitToCelsius(tireRrF),
            ),
            currentLapMs = currentLapMs,
            lastLapMs = lastLapMs,
            bestLapMs = bestLapMs,
            lapNumber = lapNumber,
        )
    }

    private fun fahrenheitToCelsius(fahrenheit: Float): Float =
        ((fahrenheit - 32f) * 5f / 9f).coerceIn(-40f, 200f)
}

// ── Assetto Corsa UDP decoder ──────────────────────────────────────────────

/**
 * Assetto Corsa "acro" RTCarInfo binary UDP decoder.
 *
 * Supported little-endian struct layout (60 bytes, optional 64-byte extension):
 * ```
 *  0  char[4] "acro"
 *  4  u8      size
 *  5  u8      speedKmh
 *  6  u8      flags
 *  7  u8      reserved
 *  8  i32     gear (0=R, 1=N, 2=1st ...)
 * 12  i32     engineRpm
 * 16  f32     gas
 * 20  f32     brake
 * 24  f32     clutch
 * 28  f32     steer
 * 32  i32     lapTimeMs
 * 36  i32     lastLapMs
 * 40  i32     bestLapMs
 * 44  f32     gForceLat
 * 48  f32     gForceLon
 * 52  f32     fuelLiters
 * 56  i32     lapNumber
 * 60  f32     engineMaxRpm (optional extension)
 * ```
 */
object AssettoCorsaUdpDecoder {
    const val MIN_PACKET_SIZE: Int = 60
    const val EXTENDED_PACKET_SIZE: Int = 64
    private const val MAGIC_0 = 0x61 // a
    private const val MAGIC_1 = 0x63 // c
    private const val MAGIC_2 = 0x72 // r
    private const val MAGIC_3 = 0x6F // o

    fun isHandshake(bytes: ByteArray, offset: Int = 0): Boolean {
        if (offset < 0 || bytes.size - offset < 8) return false
        val raw = bytes[offset].toInt() and 0xFF
        val plausibleStart = raw == '{'.code || raw == 'H'.code || raw == 'h'.code ||
            raw == ' '.code || raw == '\t'.code || raw == '\n'.code || raw == '\r'.code
        if (!plausibleStart) return false
        val text = String(bytes, offset, bytes.size - offset, Charsets.US_ASCII).lowercase()
        return text.contains("handshake")
    }

    fun decode(bytes: ByteArray, offset: Int = 0): SimTelemetrySnapshot? {
        if (offset < 0) return null
        val available = bytes.size - offset
        if (available < MIN_PACKET_SIZE) return null
        if (bytes.u8(offset) != MAGIC_0 ||
            bytes.u8(offset + 1) != MAGIC_1 ||
            bytes.u8(offset + 2) != MAGIC_2 ||
            bytes.u8(offset + 3) != MAGIC_3
        ) {
            return null
        }

        val speedKmh = bytes.u8(offset + 5).toFloat()
        val gear = bytes.i32Le(offset + 8)
        val rpm = bytes.i32Le(offset + 12).coerceAtLeast(0).toFloat()
        val gas = finiteClamped(bytes.f32Le(offset + 16), 0f, 0f, 1f)
        val brake = finiteClamped(bytes.f32Le(offset + 20), 0f, 0f, 1f)
        val clutch = finiteClamped(bytes.f32Le(offset + 24), 0f, 0f, 1f)
        val steer = finiteClamped(bytes.f32Le(offset + 28), 0f, -1f, 1f)
        val lapTimeMs = msFromInt(bytes.i32Le(offset + 32))
        val lastLapMs = msFromInt(bytes.i32Le(offset + 36))
        val bestLapMs = msFromInt(bytes.i32Le(offset + 40))
        val gForceLat = finiteClamped(bytes.f32Le(offset + 44), 0f, -10f, 10f)
        val gForceLon = finiteClamped(bytes.f32Le(offset + 48), 0f, -10f, 10f)
        val fuel = finiteClamped(bytes.f32Le(offset + 52), 0f, 0f, 200f)
        val lapNumber = bytes.i32Le(offset + 56).coerceAtLeast(0)
        val maxRpm = if (available >= EXTENDED_PACKET_SIZE) {
            finiteClamped(bytes.f32Le(offset + 60), 0f, 0f, 30_000f)
        } else {
            0f
        }

        return SimTelemetrySnapshot(
            format = SimTelemetryFormat.ASSETTO_CORSA_UDP,
            isRaceOn = true,
            speedKmh = speedKmh,
            rpm = rpm,
            maxRpm = maxRpm,
            gear = gear,
            throttle = gas,
            brake = brake,
            clutch = clutch,
            steer = steer,
            fuelLiters = fuel,
            gForceLat = gForceLat,
            gForceLon = gForceLon,
            tireTempsC = emptyList(),
            currentLapMs = lapTimeMs,
            lastLapMs = lastLapMs,
            bestLapMs = bestLapMs,
            lapNumber = lapNumber,
        )
    }
}

// ── EA F1 UDP decoder ───────────────────────────────────────────────────────

/**
 * EA F1 UDP decoder for Car Telemetry packets (packet id 6).
 *
 * 29-byte little-endian header followed by 60-byte CarTelemetryData structs.
 * Only the active player car (header offset 23) is decoded.
 */
object F1UdpDecoder {
    const val HEADER_SIZE: Int = 29
    const val CAR_TELEMETRY_SIZE: Int = 60
    const val PACKET_ID_CAR_TELEMETRY: Int = 6
    private const val OFFSET_PACKET_FORMAT = 0
    private const val OFFSET_GAME_YEAR = 2
    private const val OFFSET_PACKET_ID = 6
    private const val OFFSET_PLAYER_CAR_INDEX = 23

    fun decode(bytes: ByteArray, offset: Int = 0): SimTelemetrySnapshot? {
        if (offset < 0) return null
        val available = bytes.size - offset
        if (available < HEADER_SIZE + CAR_TELEMETRY_SIZE) return null

        val packetId = bytes.u8(offset + OFFSET_PACKET_ID)
        if (packetId != PACKET_ID_CAR_TELEMETRY) return null

        val packetFormat = bytes.u16Le(offset + OFFSET_PACKET_FORMAT)
        val gameYear = bytes.u8(offset + OFFSET_GAME_YEAR)
        val playerCarIndex = bytes.u8(offset + OFFSET_PLAYER_CAR_INDEX)
        val carBase = offset + HEADER_SIZE + playerCarIndex * CAR_TELEMETRY_SIZE
        if (carBase < offset || carBase + CAR_TELEMETRY_SIZE > bytes.size) return null

        val speedKmh = bytes.u16Le(carBase).toFloat().coerceIn(0f, 500f)
        val throttle = finiteClamped(bytes.f32Le(carBase + 2), 0f, 0f, 1f)
        val steer = finiteClamped(bytes.f32Le(carBase + 6), 0f, -1f, 1f)
        val brake = finiteClamped(bytes.f32Le(carBase + 10), 0f, 0f, 1f)
        val clutch = bytes.u8(carBase + 14) / 100f
        val gear = bytes.u8(carBase + 15)
        val engineRpm = bytes.u16Le(carBase + 16).toFloat()
        val drsRaw = bytes.u8(carBase + 18)
        val revLightsPercent = bytes.u8(carBase + 19).coerceIn(0, 100)
        val tireFl = bytes.u8(carBase + 30).toFloat()
        val tireFr = bytes.u8(carBase + 31).toFloat()
        val tireRl = bytes.u8(carBase + 32).toFloat()
        val tireRr = bytes.u8(carBase + 33).toFloat()

        return SimTelemetrySnapshot(
            format = SimTelemetryFormat.F1_EA_UDP,
            isRaceOn = true,
            speedKmh = speedKmh,
            rpm = engineRpm,
            maxRpm = 0f,
            gear = gear,
            throttle = throttle,
            brake = brake,
            clutch = clutch,
            steer = steer,
            fuelLiters = null,
            gForceLat = 0f,
            gForceLon = 0f,
            tireTempsC = listOf(tireFl, tireFr, tireRl, tireRr),
            currentLapMs = 0L,
            lastLapMs = 0L,
            bestLapMs = 0L,
            lapNumber = 0,
            drs = drsRaw == 1,
            revLightsPercent = revLightsPercent,
            packetFormatYear = packetFormat,
            gameYear = gameYear,
            packetId = packetId,
        )
    }
}

// ── Generic JSON decoder ───────────────────────────────────────────────────

@Serializable
data class GenericTelemetryPayload(
    val isRaceOn: Boolean = true,
    val speedKmh: Float = 0f,
    val rpm: Float = 0f,
    val maxRpm: Float = 0f,
    val gear: Int = 0,
    val throttle: Float = 0f,
    val brake: Float = 0f,
    val clutch: Float = 0f,
    val steer: Float = 0f,
    val fuelLiters: Float? = null,
    val gForceLat: Float = 0f,
    val gForceLon: Float = 0f,
    val tireTempsC: List<Float> = emptyList(),
    val currentLapMs: Long = 0L,
    val lastLapMs: Long = 0L,
    val bestLapMs: Long = 0L,
    val lapNumber: Int = 0,
    val drs: Boolean = false,
    val revLightsPercent: Int = 0,
)

object GenericJsonTelemetryDecoder {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun decode(text: String): SimTelemetrySnapshot? {
        if (text.isBlank()) return null
        val payload = try {
            json.decodeFromString(GenericTelemetryPayload.serializer(), text)
        } catch (_: Exception) {
            return null
        }
        val fuel = payload.fuelLiters?.takeIf { it.isFinite() }?.coerceIn(0f, 200f)
        return SimTelemetrySnapshot(
            format = SimTelemetryFormat.GENERIC_JSON,
            isRaceOn = payload.isRaceOn,
            speedKmh = finiteClamped(payload.speedKmh, 0f, 0f, 1000f),
            rpm = finiteClamped(payload.rpm, 0f, 0f, 30_000f),
            maxRpm = finiteClamped(payload.maxRpm, 0f, 0f, 30_000f),
            gear = payload.gear,
            throttle = finiteClamped(payload.throttle, 0f, 0f, 1f),
            brake = finiteClamped(payload.brake, 0f, 0f, 1f),
            clutch = finiteClamped(payload.clutch, 0f, 0f, 1f),
            steer = finiteClamped(payload.steer, 0f, -1f, 1f),
            fuelLiters = fuel,
            gForceLat = finiteClamped(payload.gForceLat, 0f, -10f, 10f),
            gForceLon = finiteClamped(payload.gForceLon, 0f, -10f, 10f),
            tireTempsC = payload.tireTempsC.take(4).map { finiteClamped(it, 0f, -40f, 200f) },
            currentLapMs = payload.currentLapMs.coerceIn(0L, 86_400_000L),
            lastLapMs = payload.lastLapMs.coerceIn(0L, 86_400_000L),
            bestLapMs = payload.bestLapMs.coerceIn(0L, 86_400_000L),
            lapNumber = payload.lapNumber.coerceAtLeast(0),
            drs = payload.drs,
            revLightsPercent = payload.revLightsPercent.coerceIn(0, 100),
        )
    }
}

// ── Shift-light evaluator ──────────────────────────────────────────────────

/**
 * Maps RPM fraction onto a 15-LED progressive shift bar:
 *  - < 60%   OFF
 *  - 60–85%  GREEN (progressively fills)
 *  - 85–96%  AMBER
 *  - >= 96%  CRIMSON_FLASH with all 15 LEDs lit
 */
object ShiftLightEvaluator {
    const val LED_COUNT: Int = 15
    const val GREEN_START_FRACTION: Float = 0.60f
    const val AMBER_START_FRACTION: Float = 0.85f
    const val CRIMSON_START_FRACTION: Float = 0.96f

    fun evaluate(
        rpm: Float,
        maxRpm: Float,
        flashPhaseOn: Boolean = true,
    ): ShiftLightBar {
        if (!rpm.isFinite() || !maxRpm.isFinite() || maxRpm <= 0f || rpm <= 0f) {
            return ShiftLightBar(
                ledCount = LED_COUNT,
                ledsLit = 0,
                stage = ShiftLightStage.OFF,
                rpmFraction = 0f,
                flashOn = false,
            )
        }
        val fraction = (rpm / maxRpm).coerceIn(0f, 1.5f)
        return when {
            fraction < GREEN_START_FRACTION -> ShiftLightBar(
                ledCount = LED_COUNT,
                ledsLit = 0,
                stage = ShiftLightStage.OFF,
                rpmFraction = fraction,
                flashOn = false,
            )
            fraction >= CRIMSON_START_FRACTION -> ShiftLightBar(
                ledCount = LED_COUNT,
                ledsLit = LED_COUNT,
                stage = ShiftLightStage.CRIMSON_FLASH,
                rpmFraction = fraction,
                flashOn = flashPhaseOn,
            )
            else -> {
                val span = CRIMSON_START_FRACTION - GREEN_START_FRACTION
                val scaled = ((fraction - GREEN_START_FRACTION) / span * LED_COUNT)
                val ledsLit = ceil(scaled.toDouble()).toInt().coerceIn(1, LED_COUNT - 1)
                val stage = if (fraction >= AMBER_START_FRACTION) {
                    ShiftLightStage.AMBER
                } else {
                    ShiftLightStage.GREEN
                }
                ShiftLightBar(
                    ledCount = LED_COUNT,
                    ledsLit = ledsLit,
                    stage = stage,
                    rpmFraction = fraction,
                    flashOn = false,
                )
            }
        }
    }
}

// ── Tire thermal evaluator ─────────────────────────────────────────────────

/**
 * Classifies tire temperatures in °C:
 *  - COLD:          < 75°C (spec COLD < 70°C plus the 70–75°C warm-up band)
 *  - OPTIMAL:       75–98°C inclusive
 *  - HOT:           > 98°C and <= 112°C
 *  - OVERHEATING:   > 112°C
 */
object TireThermalEvaluator {
    const val COLD_BELOW_C: Float = 70f
    const val OPTIMAL_MIN_C: Float = 75f
    const val OPTIMAL_MAX_C: Float = 98f
    const val HOT_MAX_C: Float = 112f

    fun classify(tempC: Float): TireThermalState = when {
        !tempC.isFinite() -> TireThermalState.COLD
        tempC < OPTIMAL_MIN_C -> TireThermalState.COLD
        tempC <= OPTIMAL_MAX_C -> TireThermalState.OPTIMAL
        tempC <= HOT_MAX_C -> TireThermalState.HOT
        else -> TireThermalState.OVERHEATING
    }

    fun classifyAll(tempsC: List<Float>): List<TireThermalState> = tempsC.map { classify(it) }
}

// ── Fuel-per-lap estimator ─────────────────────────────────────────────────

/**
 * Tracks fuel usage per completed lap with EMA smoothing and estimates laps
 * remaining. A refuel (fuel rising between packets) keeps the learned per-lap
 * consumption and simply rebases the fuel level.
 */
class FuelEstimator(
    private val reserveLaps: Float = 2f,
    private val lowFuelLitersThreshold: Float = 5f,
    private val smoothing: Float = 0.4f,
) {
    var fuelPerLapLiters: Float = 0f
        private set

    var lastFuelLiters: Float? = null
        private set

    private var lastLapNumber: Int = -1

    fun reset() {
        fuelPerLapLiters = 0f
        lastFuelLiters = null
        lastLapNumber = -1
    }

    fun update(lapNumber: Int, fuelLiters: Float?): FuelEstimate {
        val fuel = fuelLiters?.takeIf { it.isFinite() }?.coerceIn(0f, 200f)
        if (fuel == null) {
            return FuelEstimate(
                fuelLiters = null,
                fuelPerLapLiters = fuelPerLapLiters.takeIf { it > MIN_LAP_FUEL },
                lapsRemaining = null,
                lowFuelAlert = false,
            )
        }

        if (lastLapNumber > 0 && lapNumber > 0 && lapNumber < lastLapNumber) {
            // Session restarted; discard stale consumption.
            reset()
        }

        val prevFuel = lastFuelLiters
        if (lapNumber > 0 && lastLapNumber > 0 && lapNumber - lastLapNumber == 1 && prevFuel != null) {
            val used = prevFuel - fuel
            if (used > 0.01f && used < 50f) {
                fuelPerLapLiters = if (fuelPerLapLiters <= MIN_LAP_FUEL) {
                    used
                } else {
                    fuelPerLapLiters + smoothing.coerceIn(0f, 1f) * (used - fuelPerLapLiters)
                }
            }
        }

        if (lapNumber > 0) lastLapNumber = lapNumber
        lastFuelLiters = fuel

        val perLap = fuelPerLapLiters.takeIf { it > MIN_LAP_FUEL }
        val lapsRemaining = perLap?.let { (fuel / it).coerceAtLeast(0f) }
        val lowFuelAlert = when {
            lapsRemaining != null -> lapsRemaining <= reserveLaps
            else -> fuel <= lowFuelLitersThreshold
        }
        return FuelEstimate(
            fuelLiters = fuel,
            fuelPerLapLiters = perLap,
            lapsRemaining = lapsRemaining,
            lowFuelAlert = lowFuelAlert,
        )
    }

    private companion object {
        const val MIN_LAP_FUEL: Float = 0.001f
    }
}

// ── Lap / sector delta tracker ─────────────────────────────────────────────

/** Tracks personal-best lap and sector deltas across a stint. */
class LapDeltaTracker(private val maxSectors: Int = 3) {
    private val sectorCount = maxSectors.coerceAtLeast(1)
    private val sectorBests = LongArray(sectorCount)
    private val sectorDeltas = LongArray(sectorCount)

    var personalBestLapMs: Long = 0L
        private set

    var lastLapDeltaMs: Long? = null
        private set

    val sectorDeltasMs: List<Long>
        get() = sectorDeltas.toList()

    fun reset() {
        personalBestLapMs = 0L
        lastLapDeltaMs = null
        sectorBests.fill(0L)
        sectorDeltas.fill(0L)
    }

    /** Adopts a personal best reported by the game without regressing it. */
    fun syncPersonalBest(lapMs: Long) {
        if (lapMs <= 0L) return
        if (personalBestLapMs <= 0L || lapMs < personalBestLapMs) {
            personalBestLapMs = lapMs
        }
    }

    fun recordLap(lapTimeMs: Long): LapDeltaResult? {
        if (lapTimeMs <= 0L) return null
        val previousBest = personalBestLapMs
        val delta = if (previousBest <= 0L) 0L else lapTimeMs - previousBest
        val isNewBest = previousBest <= 0L || lapTimeMs < previousBest
        if (isNewBest) personalBestLapMs = lapTimeMs
        lastLapDeltaMs = delta
        return LapDeltaResult(
            lapTimeMs = lapTimeMs,
            personalBestMs = personalBestLapMs,
            deltaMs = delta,
            isNewPersonalBest = isNewBest,
        )
    }

    /** Records a sector time; returns delta vs best sector (negative = faster). */
    fun recordSector(index: Int, sectorMs: Long): Long? {
        if (index !in 0 until sectorCount || sectorMs <= 0L) return null
        val previousBest = sectorBests[index]
        val delta = if (previousBest <= 0L) 0L else sectorMs - previousBest
        if (previousBest <= 0L || sectorMs < previousBest) {
            sectorBests[index] = sectorMs
        }
        sectorDeltas[index] = delta
        return delta
    }
}

// ── Telemetry engine ───────────────────────────────────────────────────────

/**
 * Hot-path UDP telemetry parser and spatial windshield HUD state engine.
 *
 * Feed raw datagrams into [ingestPacket]; malformed or truncated packets are
 * counted and rejected without touching the last good HUD snapshot.
 */
class SimRacingTelemetryEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val tankCapacityLiters: Float = 50f,
    reserveLaps: Float = 2f,
    private val fuelEstimator: FuelEstimator = FuelEstimator(reserveLaps = reserveLaps),
    private val lapDeltaTracker: LapDeltaTracker = LapDeltaTracker(),
) {
    private val _state = MutableStateFlow(SimRacingHudState())
    val state: StateFlow<SimRacingHudState> = _state

    val current: SimRacingHudState get() = _state.value

    private var lastLapNumber: Int = 0
    private var lastCurrentLapMs: Long = 0L

    /** Parses one raw UDP packet. Returns true when the HUD state was updated. */
    fun ingestPacket(format: SimTelemetryFormat, bytes: ByteArray): Boolean {
        val now = clock()
        if (format == SimTelemetryFormat.ASSETTO_CORSA_UDP && AssettoCorsaUdpDecoder.isHandshake(bytes)) {
            val current = _state.value
            _state.value = current.copy(
                format = format,
                connected = true,
                handshakeReceived = true,
                packetCount = current.packetCount + 1L,
                lastPacketAtMillis = now,
                lastError = null,
            )
            return true
        }
        val snapshot: SimTelemetrySnapshot? = when (format) {
            SimTelemetryFormat.FORZA_DATA_OUT -> ForzaUdpDecoder.decode(bytes, 0, tankCapacityLiters)
            SimTelemetryFormat.ASSETTO_CORSA_UDP ->
                AssettoCorsaUdpDecoder.decode(bytes)
                    ?: if (looksLikeJson(bytes)) decodeJsonBytes(bytes) else null
            SimTelemetryFormat.F1_EA_UDP -> F1UdpDecoder.decode(bytes)
            SimTelemetryFormat.GENERIC_JSON -> decodeJsonBytes(bytes)
        }
        if (snapshot == null) {
            recordMalformed(format)
            return false
        }
        applySnapshot(snapshot, now)
        return true
    }

    private fun looksLikeJson(bytes: ByteArray): Boolean {
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code || b == '\n'.code || b == '\r'.code) {
                i++
                continue
            }
            return b == '{'.code
        }
        return false
    }

    private fun decodeJsonBytes(bytes: ByteArray): SimTelemetrySnapshot? {
        if (bytes.isEmpty()) return null
        val text = String(bytes, Charsets.UTF_8)
        return GenericJsonTelemetryDecoder.decode(text)
    }

    private fun recordMalformed(format: SimTelemetryFormat) {
        val current = _state.value
        _state.value = current.copy(
            malformedPacketCount = current.malformedPacketCount + 1L,
            lastError = "Malformed ${format.name} packet",
        )
    }

    private fun applySnapshot(snapshot: SimTelemetrySnapshot, now: Long) {
        val current = _state.value
        val format = snapshot.format
        val resolvedMaxRpm = when {
            snapshot.maxRpm > 0f -> snapshot.maxRpm
            format == SimTelemetryFormat.F1_EA_UDP -> DEFAULT_F1_MAX_RPM
            format == SimTelemetryFormat.ASSETTO_CORSA_UDP -> DEFAULT_AC_MAX_RPM
            else -> DEFAULT_FALLBACK_MAX_RPM
        }

        val flashOn = if (snapshot.rpm / resolvedMaxRpm >= ShiftLightEvaluator.CRIMSON_START_FRACTION && snapshot.rpm > 0f) {
            (now / SHIFT_FLASH_PERIOD_MS) % 2L == 0L
        } else {
            false
        }
        val shiftLights = ShiftLightEvaluator.evaluate(snapshot.rpm, resolvedMaxRpm, flashOn)
        val gForceBall = buildGForceBall(snapshot.gForceLat, snapshot.gForceLon)

        // Lap delta tracking.
        val incomingLap = snapshot.lapNumber
        var lapDelta = current.lapDeltaMs
        if (incomingLap > 0 && lastLapNumber > 0 && incomingLap < lastLapNumber) {
            lapDeltaTracker.reset()
            fuelEstimator.reset()
            lapDelta = null
        } else if (incomingLap > 0 && lastLapNumber > 0 && incomingLap > lastLapNumber) {
            val completedLapMs = when {
                snapshot.lastLapMs > 0L -> snapshot.lastLapMs
                lastCurrentLapMs > 0L -> lastCurrentLapMs
                else -> 0L
            }
            if (completedLapMs > 0L) {
                lapDeltaTracker.recordLap(completedLapMs)?.let { lapDelta = it.deltaMs }
            }
        }
        if (snapshot.bestLapMs > 0L) lapDeltaTracker.syncPersonalBest(snapshot.bestLapMs)
        if (incomingLap > 0) lastLapNumber = incomingLap
        if (snapshot.currentLapMs > 0L || incomingLap > 0) lastCurrentLapMs = snapshot.currentLapMs

        // Fuel estimator.
        val fuelEstimate = fuelEstimator.update(incomingLap, snapshot.fuelLiters)

        // Tire thermals (FL, FR, RL, RR).
        val tireTemps: List<Float>
        val tireStates: List<TireThermalState>
        if (snapshot.tireTempsC.isEmpty()) {
            tireTemps = emptyList()
            tireStates = emptyList()
        } else {
            tireTemps = List(4) { index ->
                (snapshot.tireTempsC.getOrNull(index) ?: 0f).clampFinite(0f, -40f, 200f)
            }
            tireStates = TireThermalEvaluator.classifyAll(tireTemps)
        }

        val personalBest = lapDeltaTracker.personalBestLapMs.takeIf { it > 0L } ?: snapshot.bestLapMs

        _state.value = SimRacingHudState(
            format = format,
            connected = true,
            handshakeReceived = current.handshakeReceived,
            isRaceOn = snapshot.isRaceOn,
            packetCount = current.packetCount + 1L,
            malformedPacketCount = current.malformedPacketCount,
            lastPacketAtMillis = now,
            lastError = null,
            speedKmh = snapshot.speedKmh.clampFinite(0f, 0f, 1000f),
            rpm = snapshot.rpm.clampFinite(0f, 0f, 30_000f),
            maxRpm = resolvedMaxRpm,
            gear = snapshot.gear,
            gearLabel = gearLabelFor(format, snapshot.gear),
            throttle = snapshot.throttle.clampFinite(0f, 0f, 1f),
            brake = snapshot.brake.clampFinite(0f, 0f, 1f),
            clutch = snapshot.clutch.clampFinite(0f, 0f, 1f),
            steer = snapshot.steer.clampFinite(0f, -1f, 1f),
            shiftLights = shiftLights,
            gForceBall = gForceBall,
            tireTempsC = tireTemps,
            tireStates = tireStates,
            fuelLiters = fuelEstimate.fuelLiters,
            fuelPerLapLiters = fuelEstimate.fuelPerLapLiters,
            lapsRemaining = fuelEstimate.lapsRemaining,
            lowFuelAlert = fuelEstimate.lowFuelAlert,
            currentLapMs = snapshot.currentLapMs.coerceAtLeast(0L),
            lastLapMs = snapshot.lastLapMs.coerceAtLeast(0L),
            personalBestLapMs = personalBest.coerceAtLeast(0L),
            lapDeltaMs = lapDelta,
            lapNumber = if (incomingLap > 0) incomingLap else current.lapNumber,
            sectorDeltasMs = lapDeltaTracker.sectorDeltasMs,
            drs = snapshot.drs,
            revLightsPercent = snapshot.revLightsPercent.coerceIn(0, 100),
            packetFormatYear = snapshot.packetFormatYear,
            gameYear = snapshot.gameYear,
        )
    }

    private fun buildGForceBall(lateralG: Float, longitudinalG: Float): GForceBall {
        val lat = lateralG.clampFinite(0f, -10f, 10f)
        val lon = longitudinalG.clampFinite(0f, -10f, 10f)
        val magnitude = hypot(lat.toDouble(), lon.toDouble()).toFloat()
        val angle = (atan2(lat.toDouble(), lon.toDouble()) * 180.0 / PI).toFloat()
        return GForceBall(
            lateralG = lat,
            longitudinalG = lon,
            magnitudeG = magnitude,
            angleDegrees = angle,
        )
    }

    /** Clears the HUD snapshot and all per-stint trackers. */
    fun reset() {
        lastLapNumber = 0
        lastCurrentLapMs = 0L
        fuelEstimator.reset()
        lapDeltaTracker.reset()
        _state.value = SimRacingHudState()
    }

    companion object {
        const val DEFAULT_F1_MAX_RPM: Float = 15_000f
        const val DEFAULT_AC_MAX_RPM: Float = 8_000f
        const val DEFAULT_FALLBACK_MAX_RPM: Float = 8_000f
        const val SHIFT_FLASH_PERIOD_MS: Long = 90L
    }
}
