package com.bloodaura.workspace.fitness

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

// ── BLE Heart Rate Measurement (0x2A37) ────────────────────────────────────

/**
 * Decoded Bluetooth SIG Heart Rate Measurement (`0x2A37`) payload.
 *
 * Sensor contact bits follow the SIG encoding:
 * - `0` / `1`: sensor contact feature not supported → [sensorContactDetected] is `null`.
 * - `2`: supported but contact not detected → `false`.
 * - `3`: supported and contact detected → `true`.
 */
data class HeartRateMeasurement(
    val flags: Int,
    val bpm: Int,
    val sensorContactSupported: Boolean,
    val sensorContactDetected: Boolean?,
    /** Energy expended in kilojoules when present in the characteristic. */
    val energyExpendedKj: Int?,
    /** RR intervals converted from `1/1024 s` ticks into milliseconds. */
    val rrIntervalsMs: List<Double>,
) {
    val isUint16BpmFormat: Boolean
        get() = (flags and BleHeartRateParser.FLAG_HEART_RATE_UINT16) != 0

    val rrCount: Int
        get() = rrIntervalsMs.size

    val hasRrIntervals: Boolean
        get() = rrIntervalsMs.isNotEmpty()

    /** Mean RR interval in ms, or `null` when no RR intervals were present. */
    val meanRrIntervalMs: Double?
        get() = if (rrIntervalsMs.isEmpty()) null else rrIntervalsMs.sum() / rrIntervalsMs.size
}

/**
 * Pure, bounds-checked Bluetooth SIG Heart Rate Measurement decoder.
 * Every field is little-endian and validated against the payload length before reading.
 */
object BleHeartRateParser {
    const val CHARACTERISTIC_UUID: String = "00002a37-0000-1000-8000-00805f9b34fb"

    const val FLAG_HEART_RATE_UINT16: Int = 0x01
    const val FLAG_SENSOR_CONTACT_MASK: Int = 0x06
    const val FLAG_ENERGY_EXPENDED: Int = 0x08
    const val FLAG_RR_INTERVALS: Int = 0x10

    private const val RR_TICK_HZ: Double = 1024.0

    /**
     * Parses a raw `0x2A37` notification.
     *
     * @return decoded measurement, or `null` when the payload is empty,
     * truncated, or declares an RR field without complete 16-bit pairs.
     */
    fun parse(data: ByteArray): HeartRateMeasurement? {
        if (data.size < 2) return null
        val flags = data[0].toInt() and 0xFF
        var offset = 1

        val bpm: Int
        if ((flags and FLAG_HEART_RATE_UINT16) != 0) {
            if (offset + 2 > data.size) return null
            bpm = readU16Le(data, offset)
            offset += 2
        } else {
            bpm = data[offset].toInt() and 0xFF
            offset += 1
        }

        val contactBits = (flags and FLAG_SENSOR_CONTACT_MASK) ushr 1
        val contactSupported = contactBits >= 2
        val contactDetected: Boolean? = when (contactBits) {
            2 -> false
            3 -> true
            else -> null
        }

        var energyExpendedKj: Int? = null
        if ((flags and FLAG_ENERGY_EXPENDED) != 0) {
            if (offset + 2 > data.size) return null
            energyExpendedKj = readU16Le(data, offset)
            offset += 2
        }

        val rrIntervalsMs = mutableListOf<Double>()
        if ((flags and FLAG_RR_INTERVALS) != 0) {
            if (offset + 2 > data.size) return null
            while (offset < data.size) {
                if (offset + 2 > data.size) return null
                val ticks = readU16Le(data, offset)
                rrIntervalsMs.add(ticks * 1000.0 / RR_TICK_HZ)
                offset += 2
            }
        }

        return HeartRateMeasurement(
            flags = flags,
            bpm = bpm,
            sensorContactSupported = contactSupported,
            sensorContactDetected = contactDetected,
            energyExpendedKj = energyExpendedKj,
            rrIntervalsMs = rrIntervalsMs,
        )
    }

    /** Converts a raw little-endian unsigned 16-bit value. */
    fun readU16Le(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
}

// ── BLE FTMS Indoor Bike Data (0x2AD2) ─────────────────────────────────────

/**
 * Decoded Bluetooth SIG Fitness Machine Service Indoor Bike Data (`0x2AD2`) payload.
 * All fields are optional and only populated when their flag bit is set.
 */
data class IndoorBikeData(
    val flags: Int,
    /** Instantaneous speed in km/h (`raw * 0.01`). Absent when More Data bit 0 is set. */
    val instantaneousSpeedKmh: Float?,
    val averageSpeedKmh: Float?,
    /** Instantaneous cadence in rpm (`raw * 0.5`). */
    val instantaneousCadenceRpm: Float?,
    val averageCadenceRpm: Float?,
    val totalDistanceMeters: Int?,
    val resistanceLevel: Float?,
    /** Instantaneous power in watts (signed 16-bit per FTMS). */
    val instantaneousPowerWatts: Int?,
    val averagePowerWatts: Int?,
    val totalEnergyKcal: Int?,
    val energyPerHourKcal: Int?,
    val energyPerMinuteKcal: Int?,
    val heartRateBpm: Int?,
    val metabolicEquivalent: Float?,
    val elapsedTimeSeconds: Int?,
    val remainingTimeSeconds: Int?,
) {
    val moreData: Boolean
        get() = (flags and BleFtmsParser.FLAG_MORE_DATA) != 0

    val hasInstantaneousSpeed: Boolean
        get() = instantaneousSpeedKmh != null

    val hasCadence: Boolean
        get() = instantaneousCadenceRpm != null

    val hasPower: Boolean
        get() = instantaneousPowerWatts != null
}

/**
 * Pure, bounds-checked Bluetooth SIG FTMS Indoor Bike Data (`0x2AD2`) decoder.
 * Field order and scaling follow the Fitness Machine Service specification.
 */
object BleFtmsParser {
    const val INDOOR_BIKE_DATA_UUID: String = "00002ad2-0000-1000-8000-00805f9b34fb"

    const val FLAG_MORE_DATA: Int = 0x0001
    const val FLAG_AVERAGE_SPEED: Int = 0x0002
    const val FLAG_INSTANTANEOUS_CADENCE: Int = 0x0004
    const val FLAG_AVERAGE_CADENCE: Int = 0x0008
    const val FLAG_TOTAL_DISTANCE: Int = 0x0010
    const val FLAG_RESISTANCE_LEVEL: Int = 0x0020
    const val FLAG_INSTANTANEOUS_POWER: Int = 0x0040
    const val FLAG_AVERAGE_POWER: Int = 0x0080
    const val FLAG_TOTAL_ENERGY: Int = 0x0100
    const val FLAG_ENERGY_PER_HOUR: Int = 0x0200
    const val FLAG_ENERGY_PER_MINUTE: Int = 0x0400
    const val FLAG_HEART_RATE: Int = 0x0800
    const val FLAG_METABOLIC_EQUIVALENT: Int = 0x1000
    const val FLAG_ELAPSED_TIME: Int = 0x2000
    const val FLAG_REMAINING_TIME: Int = 0x4000

    /**
     * Parses a raw `0x2AD2` notification.
     *
     * @return decoded data, or `null` when the flags field or any flagged field
     * is truncated.
     */
    fun parseIndoorBikeData(data: ByteArray): IndoorBikeData? {
        if (data.size < 2) return null
        val flags = readU16Le(data, 0) ?: return null
        var offset = 2

        var instantaneousSpeedKmh: Float? = null
        if ((flags and FLAG_MORE_DATA) == 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            instantaneousSpeedKmh = raw / 100f
        }

        var averageSpeedKmh: Float? = null
        if ((flags and FLAG_AVERAGE_SPEED) != 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            averageSpeedKmh = raw / 100f
        }

        var instantaneousCadenceRpm: Float? = null
        if ((flags and FLAG_INSTANTANEOUS_CADENCE) != 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            instantaneousCadenceRpm = raw / 2f
        }

        var averageCadenceRpm: Float? = null
        if ((flags and FLAG_AVERAGE_CADENCE) != 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            averageCadenceRpm = raw / 2f
        }

        var totalDistanceMeters: Int? = null
        if ((flags and FLAG_TOTAL_DISTANCE) != 0) {
            val raw = readU24Le(data, offset) ?: return null
            offset += 3
            totalDistanceMeters = raw
        }

        var resistanceLevel: Float? = null
        if ((flags and FLAG_RESISTANCE_LEVEL) != 0) {
            val raw = readS16Le(data, offset) ?: return null
            offset += 2
            resistanceLevel = raw / 10f
        }

        var instantaneousPowerWatts: Int? = null
        if ((flags and FLAG_INSTANTANEOUS_POWER) != 0) {
            val raw = readS16Le(data, offset) ?: return null
            offset += 2
            instantaneousPowerWatts = raw
        }

        var averagePowerWatts: Int? = null
        if ((flags and FLAG_AVERAGE_POWER) != 0) {
            val raw = readS16Le(data, offset) ?: return null
            offset += 2
            averagePowerWatts = raw
        }

        var totalEnergyKcal: Int? = null
        if ((flags and FLAG_TOTAL_ENERGY) != 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            totalEnergyKcal = raw
        }

        var energyPerHourKcal: Int? = null
        if ((flags and FLAG_ENERGY_PER_HOUR) != 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            energyPerHourKcal = raw
        }

        var energyPerMinuteKcal: Int? = null
        if ((flags and FLAG_ENERGY_PER_MINUTE) != 0) {
            val raw = readU8(data, offset) ?: return null
            offset += 1
            energyPerMinuteKcal = raw
        }

        var heartRateBpm: Int? = null
        if ((flags and FLAG_HEART_RATE) != 0) {
            val raw = readU8(data, offset) ?: return null
            offset += 1
            heartRateBpm = raw
        }

        var metabolicEquivalent: Float? = null
        if ((flags and FLAG_METABOLIC_EQUIVALENT) != 0) {
            val raw = readU8(data, offset) ?: return null
            offset += 1
            metabolicEquivalent = raw / 10f
        }

        var elapsedTimeSeconds: Int? = null
        if ((flags and FLAG_ELAPSED_TIME) != 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            elapsedTimeSeconds = raw
        }

        var remainingTimeSeconds: Int? = null
        if ((flags and FLAG_REMAINING_TIME) != 0) {
            val raw = readU16Le(data, offset) ?: return null
            offset += 2
            remainingTimeSeconds = raw
        }

        return IndoorBikeData(
            flags = flags,
            instantaneousSpeedKmh = instantaneousSpeedKmh,
            averageSpeedKmh = averageSpeedKmh,
            instantaneousCadenceRpm = instantaneousCadenceRpm,
            averageCadenceRpm = averageCadenceRpm,
            totalDistanceMeters = totalDistanceMeters,
            resistanceLevel = resistanceLevel,
            instantaneousPowerWatts = instantaneousPowerWatts,
            averagePowerWatts = averagePowerWatts,
            totalEnergyKcal = totalEnergyKcal,
            energyPerHourKcal = energyPerHourKcal,
            energyPerMinuteKcal = energyPerMinuteKcal,
            heartRateBpm = heartRateBpm,
            metabolicEquivalent = metabolicEquivalent,
            elapsedTimeSeconds = elapsedTimeSeconds,
            remainingTimeSeconds = remainingTimeSeconds,
        )
    }

    fun readU8(data: ByteArray, offset: Int): Int? =
        if (offset in data.indices) data[offset].toInt() and 0xFF else null

    fun readU16Le(data: ByteArray, offset: Int): Int? =
        if (offset >= 0 && offset + 2 <= data.size) {
            (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
        } else {
            null
        }

    fun readS16Le(data: ByteArray, offset: Int): Int? {
        val raw = readU16Le(data, offset) ?: return null
        return if ((raw and 0x8000) != 0) raw - 0x10000 else raw
    }

    fun readU24Le(data: ByteArray, offset: Int): Int? =
        if (offset >= 0 && offset + 3 <= data.size) {
            (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                ((data[offset + 2].toInt() and 0xFF) shl 16)
        } else {
            null
        }
}

// ── Additive-optics zone model ──────────────────────────────────────────────

/** Five-zone heart-rate model derived from a configurable maximum heart rate. */
@Serializable
enum class HeartRateZone(
    val number: Int,
    val displayName: String,
    val minPercentOfMax: Int,
    val accentArgb: Long,
    val glowAlpha: Float,
    val pulseHz: Float,
) {
    Z1_RECOVERY(1, "Recovery", 0, 0xFF38BDF8L, 0.42f, 0.40f),
    Z2_ENDURANCE(2, "Endurance", 60, 0xFF34D399L, 0.52f, 0.52f),
    Z3_TEMPO(3, "Tempo", 70, 0xFFF5B942L, 0.64f, 0.68f),
    Z4_THRESHOLD(4, "Threshold", 80, 0xFFFF8A3DL, 0.78f, 0.90f),
    Z5_VO2MAX(5, "VO2 Max", 90, 0xFFFF3B5CL, 0.90f, 1.25f);

    companion object {
        fun forBpm(bpm: Int, maxHeartRateBpm: Int = 190): HeartRateZone {
            val max = maxHeartRateBpm.coerceAtLeast(1)
            val safeBpm = bpm.coerceAtLeast(0)
            return when {
                safeBpm * 100 >= max * 90 -> Z5_VO2MAX
                safeBpm * 100 >= max * 80 -> Z4_THRESHOLD
                safeBpm * 100 >= max * 70 -> Z3_TEMPO
                safeBpm * 100 >= max * 60 -> Z2_ENDURANCE
                else -> Z1_RECOVERY
            }
        }
    }
}

/** Seven-zone FTP-based cycling power model (Coggan-style percentages). */
@Serializable
enum class PowerZone(
    val number: Int,
    val displayName: String,
    val minPercentFtp: Int,
    val accentArgb: Long,
    val glowAlpha: Float,
    val pulseHz: Float,
) {
    Z1_RECOVERY(1, "Active Recovery", 0, 0xFF7DD3FCL, 0.38f, 0.36f),
    Z2_ENDURANCE(2, "Endurance", 55, 0xFF34D399L, 0.50f, 0.48f),
    Z3_TEMPO(3, "Tempo", 75, 0xFFFACC15L, 0.62f, 0.62f),
    Z4_THRESHOLD(4, "Lactate Threshold", 90, 0xFFFB923CL, 0.76f, 0.82f),
    Z5_VO2MAX(5, "VO2 Max", 105, 0xFFF43F5EL, 0.88f, 1.05f),
    Z6_ANAEROBIC(6, "Anaerobic Capacity", 120, 0xFFD946EFL, 0.94f, 1.30f),
    Z7_NEUROMUSCULAR(7, "Neuromuscular", 150, 0xFFA78BFAL, 1.00f, 1.55f);

    companion object {
        fun forWatts(watts: Int, ftpWatts: Int = 250): PowerZone {
            val ftp = ftpWatts.coerceAtLeast(1)
            val safeWatts = watts.coerceAtLeast(0)
            return when {
                safeWatts * 100 >= ftp * 150 -> Z7_NEUROMUSCULAR
                safeWatts * 100 >= ftp * 120 -> Z6_ANAEROBIC
                safeWatts * 100 >= ftp * 105 -> Z5_VO2MAX
                safeWatts * 100 >= ftp * 90 -> Z4_THRESHOLD
                safeWatts * 100 >= ftp * 75 -> Z3_TEMPO
                safeWatts * 100 >= ftp * 55 -> Z2_ENDURANCE
                else -> Z1_RECOVERY
            }
        }
    }
}

/** Additive-optics glow recipe projected into the HUD's upper periphery. */
@Serializable
data class ZoneGlow(
    val colorArgb: Long,
    val alpha: Float,
    val pulseHz: Float,
    val additive: Boolean = true,
)

/** Convenience entry points for HR/power zone classification and glow recipes. */
object FitnessZoneEngine {
    fun heartRateZone(bpm: Int, maxHeartRateBpm: Int = 190): HeartRateZone =
        HeartRateZone.forBpm(bpm, maxHeartRateBpm)

    fun powerZone(watts: Int, ftpWatts: Int = 250): PowerZone =
        PowerZone.forWatts(watts, ftpWatts)

    fun heartRatePercentOfMax(bpm: Int, maxHeartRateBpm: Int): Float {
        if (maxHeartRateBpm <= 0) return 0f
        return (bpm.coerceAtLeast(0).toFloat() / maxHeartRateBpm.toFloat() * 100f)
            .coerceIn(0f, 200f)
    }

    fun powerPercentOfFtp(watts: Int, ftpWatts: Int): Float {
        if (ftpWatts <= 0) return 0f
        return (watts.coerceAtLeast(0).toFloat() / ftpWatts.toFloat() * 100f)
            .coerceIn(0f, 500f)
    }

    fun heartRateGlow(zone: HeartRateZone): ZoneGlow = ZoneGlow(
        colorArgb = zone.accentArgb,
        alpha = zone.glowAlpha,
        pulseHz = zone.pulseHz,
    )

    fun powerGlow(zone: PowerZone): ZoneGlow = ZoneGlow(
        colorArgb = zone.accentArgb,
        alpha = zone.glowAlpha,
        pulseHz = zone.pulseHz,
    )

    fun emptyHrZoneDurations(): Map<HeartRateZone, Long> =
        HeartRateZone.entries.associateWith { 0L }

    fun emptyPowerZoneDurations(): Map<PowerZone, Long> =
        PowerZone.entries.associateWith { 0L }
}

// ── Workout plan, splits, cues & HUD state ──────────────────────────────────

@Serializable
enum class CardioMachine(val displayName: String) {
    INDOOR_BIKE("Indoor Cycling"),
    TREADMILL("Treadmill"),
    ROWER("Rowing"),
}

@Serializable
enum class WorkoutStatus {
    IDLE,
    RUNNING,
    PAUSED,
    COMPLETED,
}

@Serializable
enum class IntervalKind(val displayName: String) {
    WARMUP("Warmup"),
    WORK("Work"),
    REST("Rest"),
    COOLDOWN("Cooldown"),
}

@Serializable
data class IntervalStep(
    val kind: IntervalKind,
    val durationSeconds: Int,
    val targetPowerWatts: Int? = null,
    val targetHrZone: HeartRateZone? = null,
    val label: String = "",
) {
    val durationMs: Long
        get() = durationSeconds.coerceAtLeast(0).toLong() * 1000L

    val effectiveLabel: String
        get() = label.ifBlank { kind.displayName }
}

@Serializable
data class IntervalWorkoutPlan(
    val name: String,
    val steps: List<IntervalStep>,
    val ftpWatts: Int = DEFAULT_FTP_WATTS,
    val maxHeartRateBpm: Int = DEFAULT_MAX_HEART_RATE_BPM,
) {
    val totalDurationMs: Long
        get() = steps.sumOf { it.durationMs }

    val isValid: Boolean
        get() = steps.isNotEmpty() && steps.all { it.durationSeconds > 0 }

    companion object {
        const val DEFAULT_FTP_WATTS: Int = 250
        const val DEFAULT_MAX_HEART_RATE_BPM: Int = 190

        fun defaultHiit(
            ftpWatts: Int = DEFAULT_FTP_WATTS,
            maxHeartRateBpm: Int = DEFAULT_MAX_HEART_RATE_BPM,
            warmupSeconds: Int = 300,
            workSeconds: Int = 30,
            restSeconds: Int = 60,
            rounds: Int = 4,
            cooldownSeconds: Int = 180,
            warmupTargetWatts: Int = 120,
            workTargetWatts: Int = 240,
            restTargetWatts: Int = 110,
            cooldownTargetWatts: Int = 100,
        ): IntervalWorkoutPlan {
            val steps = mutableListOf<IntervalStep>()
            if (warmupSeconds > 0) {
                steps += IntervalStep(
                    kind = IntervalKind.WARMUP,
                    durationSeconds = warmupSeconds,
                    targetPowerWatts = warmupTargetWatts,
                    targetHrZone = HeartRateZone.Z2_ENDURANCE,
                    label = "Warmup",
                )
            }
            val safeRounds = rounds.coerceAtLeast(0)
            for (round in 0 until safeRounds) {
                steps += IntervalStep(
                    kind = IntervalKind.WORK,
                    durationSeconds = workSeconds.coerceAtLeast(1),
                    targetPowerWatts = workTargetWatts,
                    targetHrZone = HeartRateZone.Z4_THRESHOLD,
                    label = "Work ${round + 1}",
                )
                steps += IntervalStep(
                    kind = IntervalKind.REST,
                    durationSeconds = restSeconds.coerceAtLeast(1),
                    targetPowerWatts = restTargetWatts,
                    targetHrZone = HeartRateZone.Z1_RECOVERY,
                    label = "Rest ${round + 1}",
                )
            }
            if (cooldownSeconds > 0) {
                steps += IntervalStep(
                    kind = IntervalKind.COOLDOWN,
                    durationSeconds = cooldownSeconds,
                    targetPowerWatts = cooldownTargetWatts,
                    targetHrZone = HeartRateZone.Z1_RECOVERY,
                    label = "Cooldown",
                )
            }
            return IntervalWorkoutPlan(
                name = "HIIT 30/60 × $safeRounds",
                steps = steps,
                ftpWatts = ftpWatts,
                maxHeartRateBpm = maxHeartRateBpm,
            )
        }
    }
}

@Serializable
data class IntervalSplit(
    val index: Int,
    val kind: IntervalKind,
    val label: String,
    val targetPowerWatts: Int?,
    val targetHrZone: HeartRateZone?,
    val plannedDurationMs: Long,
    val actualDurationMs: Long,
    val averagePowerWatts: Float,
    val maxPowerWatts: Int,
    val averageHeartRateBpm: Int,
    val maxHeartRateBpm: Int,
    val averageCadenceRpm: Float,
    val distanceMeters: Float,
    val completed: Boolean,
)

@Serializable
enum class VoiceCueKind {
    INTERVAL_START,
    COUNTDOWN,
    ZONE_CHANGE,
    WORKOUT_COMPLETE,
}

/** A single NeuTTS coach line emitted by the interval runner. */
@Serializable
data class VoiceCue(
    val sequence: Long,
    val kind: VoiceCueKind,
    val text: String,
    val atElapsedMs: Long,
    val stepIndex: Int? = null,
)

/** Sink invoked for every coach line; wire to NeuTTS Mini 1 in production. */
fun interface FitnessVoiceSink {
    fun announce(text: String)
}

@Serializable
enum class HudAnchor {
    UPPER_PERIPHERAL,
    UPPER_LEFT,
    UPPER_RIGHT,
}

/** Spatial placement of the transparent HUD over a 180" floating media screen. */
@Serializable
data class SpatialFitnessOverlay(
    val mediaScreenDiagonalInches: Float = 180f,
    val mediaAspectRatio: String = "16:9",
    val hudAnchor: HudAnchor = HudAnchor.UPPER_PERIPHERAL,
    val elevationDegrees: Float = 16f,
    val horizontalOffsetDegrees: Float = 0f,
    val transparentBackground: Boolean = true,
    val maxPanelOpacity: Float = 0.82f,
    val additiveGlowEnabled: Boolean = true,
)

@Serializable
data class WorkoutSummary(
    val planName: String,
    val totalDurationMs: Long,
    val totalDistanceMeters: Float,
    val averagePowerWatts: Float,
    val normalizedPowerWatts: Float,
    val maxPowerWatts: Int,
    val averageHeartRateBpm: Int,
    val maxHeartRateBpm: Int,
    val averageCadenceRpm: Float,
    val estimatedKcal: Float,
    val hrZoneDurationsMs: Map<HeartRateZone, Long>,
    val powerZoneDurationsMs: Map<PowerZone, Long>,
    val splits: List<IntervalSplit>,
    val completedSteps: Int,
    val totalSteps: Int,
    val ftpWatts: Int = IntervalWorkoutPlan.DEFAULT_FTP_WATTS,
    val configuredMaxHeartRateBpm: Int = IntervalWorkoutPlan.DEFAULT_MAX_HEART_RATE_BPM,
)

/** Live state projected into the upper-peripheral additive HUD. */
data class FitnessHudState(
    val status: WorkoutStatus = WorkoutStatus.IDLE,
    val machine: CardioMachine = CardioMachine.INDOOR_BIKE,
    val overlay: SpatialFitnessOverlay = SpatialFitnessOverlay(),
    val plan: IntervalWorkoutPlan? = null,
    val currentStepIndex: Int = -1,
    val currentStep: IntervalStep? = null,
    val stepElapsedMs: Long = 0L,
    val stepRemainingMs: Long = 0L,
    val totalElapsedMs: Long = 0L,
    val totalRemainingMs: Long = 0L,
    val totalPlannedMs: Long = 0L,
    val ftpWatts: Int = IntervalWorkoutPlan.DEFAULT_FTP_WATTS,
    val maxHeartRateLimitBpm: Int = IntervalWorkoutPlan.DEFAULT_MAX_HEART_RATE_BPM,
    val heartRateBpm: Int? = null,
    val heartRatePercentOfMax: Float = 0f,
    val hrZone: HeartRateZone? = null,
    val hrZoneGlow: ZoneGlow? = null,
    val sensorContactSupported: Boolean? = null,
    val sensorContactDetected: Boolean? = null,
    val energyExpendedKj: Int? = null,
    val latestRrIntervalsMs: List<Double> = emptyList(),
    val speedKmh: Float = 0f,
    val cadenceRpm: Float = 0f,
    val powerWatts: Int? = null,
    val powerZone: PowerZone? = null,
    val powerZoneGlow: ZoneGlow? = null,
    val averagePowerWatts: Float = 0f,
    val normalizedPowerWatts: Float = 0f,
    val maxPowerWatts: Int = 0,
    val averageHeartRateBpm: Int = 0,
    val maxObservedHeartRateBpm: Int = 0,
    val averageCadenceRpm: Float = 0f,
    val totalDistanceMeters: Float = 0f,
    val estimatedKcal: Float = 0f,
    val timeInHrZoneMs: Map<HeartRateZone, Long> = emptyMap(),
    val timeInPowerZoneMs: Map<PowerZone, Long> = emptyMap(),
    val splits: List<IntervalSplit> = emptyList(),
    val currentSplit: IntervalSplit? = null,
    val lastVoiceCue: VoiceCue? = null,
    val voiceCueHistory: List<VoiceCue> = emptyList(),
    val latestIndoorBikeData: IndoorBikeData? = null,
    val latestHeartRateMeasurement: HeartRateMeasurement? = null,
    val heartRateSampleCount: Long = 0L,
    val bikeDataSampleCount: Long = 0L,
    val malformedPacketCount: Long = 0L,
    val summary: WorkoutSummary? = null,
) {
    val currentIntervalKind: IntervalKind?
        get() = currentStep?.kind

    val isRunning: Boolean
        get() = status == WorkoutStatus.RUNNING

    val isPaused: Boolean
        get() = status == WorkoutStatus.PAUSED

    val isCompleted: Boolean
        get() = status == WorkoutStatus.COMPLETED

    val hrZoneLabel: String
        get() = hrZone?.let { "Z${it.number} ${it.displayName}" } ?: "—"

    val powerZoneLabel: String
        get() = powerZone?.let { "Z${it.number} ${it.displayName}" } ?: "—"

    val stepProgressFraction: Float
        get() {
            val step = currentStep ?: return 0f
            val duration = step.durationMs
            if (duration <= 0L) return 0f
            return (stepElapsedMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        }

    val totalProgressFraction: Float
        get() {
            if (totalPlannedMs <= 0L) return 0f
            return (totalElapsedMs.toFloat() / totalPlannedMs.toFloat()).coerceIn(0f, 1f)
        }

    fun timeInHrZone(zone: HeartRateZone): Long = timeInHrZoneMs[zone] ?: 0L

    fun timeInPowerZone(zone: PowerZone): Long = timeInPowerZoneMs[zone] ?: 0L
}

/** JSON and CSV exporters for a completed [WorkoutSummary]. */
object WorkoutSummaryExporter {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun toJson(summary: WorkoutSummary): String = json.encodeToString(WorkoutSummary.serializer(), summary)

    /**
     * Two clean CSV tables separated by a blank line: one summary row followed
     * by one row per interval split.
     */
    fun toCsv(summary: WorkoutSummary): String {
        val sb = StringBuilder()
        sb.append(
            "planName,totalDurationMs,totalDistanceMeters,averagePowerWatts,normalizedPowerWatts," +
                "maxPowerWatts,averageHeartRateBpm,maxHeartRateBpm,averageCadenceRpm,estimatedKcal," +
                "completedSteps,totalSteps,ftpWatts,hrZoneSeconds,powerZoneSeconds\n",
        )
        sb.append(csvEscape(summary.planName)).append(',')
        sb.append(summary.totalDurationMs).append(',')
        sb.append(formatFloat(summary.totalDistanceMeters)).append(',')
        sb.append(formatFloat(summary.averagePowerWatts)).append(',')
        sb.append(formatFloat(summary.normalizedPowerWatts)).append(',')
        sb.append(summary.maxPowerWatts).append(',')
        sb.append(summary.averageHeartRateBpm).append(',')
        sb.append(summary.maxHeartRateBpm).append(',')
        sb.append(formatFloat(summary.averageCadenceRpm)).append(',')
        sb.append(formatFloat(summary.estimatedKcal)).append(',')
        sb.append(summary.completedSteps).append(',')
        sb.append(summary.totalSteps).append(',')
        sb.append(summary.ftpWatts).append(',')
        sb.append(csvEscape(formatZoneMap(summary.hrZoneDurationsMs))).append(',')
        sb.append(csvEscape(formatZoneMap(summary.powerZoneDurationsMs))).append('\n')
        sb.append('\n')
        sb.append(
            "splitIndex,kind,label,plannedDurationMs,actualDurationMs,averagePowerWatts,maxPowerWatts," +
                "averageHeartRateBpm,maxHeartRateBpm,averageCadenceRpm,distanceMeters,completed\n",
        )
        for (split in summary.splits) {
            sb.append(split.index).append(',')
            sb.append(split.kind.name).append(',')
            sb.append(csvEscape(split.label)).append(',')
            sb.append(split.plannedDurationMs).append(',')
            sb.append(split.actualDurationMs).append(',')
            sb.append(formatFloat(split.averagePowerWatts)).append(',')
            sb.append(split.maxPowerWatts).append(',')
            sb.append(split.averageHeartRateBpm).append(',')
            sb.append(split.maxHeartRateBpm).append(',')
            sb.append(formatFloat(split.averageCadenceRpm)).append(',')
            sb.append(formatFloat(split.distanceMeters)).append(',')
            sb.append(split.completed).append('\n')
        }
        return sb.toString()
    }

    private fun formatZoneMap(map: Map<*, Long>): String =
        map.entries.joinToString("|") { (key, value) -> "${key.toString()}:${value / 1000L}" }

    private fun formatFloat(value: Float): String = String.format(Locale.US, "%.2f", value)

    private fun csvEscape(value: String): String {
        val needsQuotes = value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')
        if (!needsQuotes) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * Spatial fitness HUD engine for indoor cycling / treadmill / rowing sessions.
 *
 * Feed raw BLE `0x2A37` / `0x2AD2` notifications through [onHeartRateMeasurement]
 * and [onIndoorBikeData], drive the interval clock with [tick], and observe the
 * projected overlay through [state].
 */
class SpatialFitnessHudEngine(
    private val voiceSink: FitnessVoiceSink? = null,
    private val overlay: SpatialFitnessOverlay = SpatialFitnessOverlay(),
) {
    private val _state = MutableStateFlow(
        FitnessHudState(
            overlay = overlay,
            timeInHrZoneMs = FitnessZoneEngine.emptyHrZoneDurations(),
            timeInPowerZoneMs = FitnessZoneEngine.emptyPowerZoneDurations(),
        ),
    )
    val state: StateFlow<FitnessHudState> = _state

    private var activePlan: IntervalWorkoutPlan? = null
    private var status: WorkoutStatus = WorkoutStatus.IDLE
    private var machine: CardioMachine = CardioMachine.INDOOR_BIKE
    private var ftpWatts: Int = IntervalWorkoutPlan.DEFAULT_FTP_WATTS
    private var maxHeartRateLimitBpm: Int = IntervalWorkoutPlan.DEFAULT_MAX_HEART_RATE_BPM

    private var currentStepIndex: Int = -1
    private var stepElapsedMs: Long = 0L
    private var totalElapsedMs: Long = 0L

    private var currentHeartRateBpm: Int? = null
    private var currentSpeedKmh: Float = 0f
    private var currentCadenceRpm: Float = 0f
    private var currentPowerWatts: Int? = null
    private var cadenceKnown: Boolean = false
    private var hrZone: HeartRateZone? = null
    private var powerZone: PowerZone? = null
    private var latestHeartRateMeasurement: HeartRateMeasurement? = null
    private var latestIndoorBikeData: IndoorBikeData? = null

    private var heartRateSampleCount: Long = 0L
    private var bikeDataSampleCount: Long = 0L
    private var malformedPacketCount: Long = 0L

    private var powerWattMs: Double = 0.0
    private var powerTimeMs: Long = 0L
    private var hrBpmMs: Double = 0.0
    private var hrTimeMs: Long = 0L
    private var cadenceMs: Double = 0.0
    private var cadenceTimeMs: Long = 0L
    private var maxPowerWatts: Int = 0
    private var peakHeartRateBpm: Int = 0
    private var totalDistanceMeters: Double = 0.0

    private val hrZoneMs: MutableMap<HeartRateZone, Long> = mutableMapOf()
    private val powerZoneMs: MutableMap<PowerZone, Long> = mutableMapOf()

    private val completedSplits: MutableList<IntervalSplit> = mutableListOf()
    private var stepPowerWattMs: Double = 0.0
    private var stepPowerMs: Long = 0L
    private var stepMaxPower: Int = 0
    private var stepHrBpmMs: Double = 0.0
    private var stepHrMs: Long = 0L
    private var stepMaxHr: Int = 0
    private var stepCadenceMs: Double = 0.0
    private var stepCadenceTimeMs: Long = 0L
    private var stepDistanceMeters: Double = 0.0
    private val stepFiredCountdowns: MutableSet<Long> = mutableSetOf()

    private val recentPowerSamples: ArrayDeque<Int> = ArrayDeque()
    private var powerSampleWindowSum: Long = 0L
    private var npFourthPowerSum: Double = 0.0
    private var npSampleCount: Long = 0L

    private val cueHistory: MutableList<VoiceCue> = mutableListOf()
    private var cueSequence: Long = 0L
    private var lastSummary: WorkoutSummary? = null

    init {
        resetZoneMaps()
    }

    // ── Session control ─────────────────────────────────────────────────────

    /** Starts a structured interval workout, resetting all aggregates. */
    fun startWorkout(plan: IntervalWorkoutPlan = IntervalWorkoutPlan.defaultHiit()) {
        val validSteps = plan.steps.filter { it.durationSeconds > 0 }
        if (validSteps.isEmpty()) return
        val sanitizedPlan = plan.copy(steps = validSteps)
        resetSession()
        activePlan = sanitizedPlan
        ftpWatts = sanitizedPlan.ftpWatts.coerceAtLeast(1)
        maxHeartRateLimitBpm = sanitizedPlan.maxHeartRateBpm.coerceAtLeast(1)
        status = WorkoutStatus.RUNNING
        currentStepIndex = 0
        val firstStep = sanitizedPlan.steps[0]
        emitCue(VoiceCueKind.INTERVAL_START, startCueText(firstStep), 0)
        publish()
    }

    /** Pauses the interval clock; telemetry still updates live HR/power. */
    fun pauseWorkout() {
        if (status != WorkoutStatus.RUNNING) return
        status = WorkoutStatus.PAUSED
        publish()
    }

    /** Resumes a paused workout. */
    fun resumeWorkout() {
        if (status != WorkoutStatus.PAUSED) return
        status = WorkoutStatus.RUNNING
        publish()
    }

    /** Ends an active workout early, finalizes the partial split and summary. */
    fun finishWorkout() {
        if (status != WorkoutStatus.RUNNING && status != WorkoutStatus.PAUSED) return
        val plan = activePlan
        val step = plan?.steps?.getOrNull(currentStepIndex)
        if (step != null && stepElapsedMs > 0L) {
            completedSplits.add(buildSplit(step, completed = false))
        }
        finishWorkoutInternal(emitCompleteCue = true)
        publish()
    }

    /** Clears all session metrics and returns to [WorkoutStatus.IDLE]. */
    fun reset() {
        resetSession()
        publish()
    }

    fun setMachine(machine: CardioMachine) {
        this.machine = machine
        publish()
    }

    // ── BLE ingestion ───────────────────────────────────────────────────────

    /**
     * Parses and ingests a raw `0x2A37` Heart Rate Measurement notification.
     * Malformed payloads increment [FitnessHudState.malformedPacketCount].
     */
    fun onHeartRateMeasurement(data: ByteArray): HeartRateMeasurement? {
        val parsed = BleHeartRateParser.parse(data)
        if (parsed == null) {
            malformedPacketCount += 1L
            publish()
            return null
        }
        ingestHeartRate(parsed)
        return parsed
    }

    /** Ingests an already-decoded heart-rate measurement. */
    fun ingestHeartRate(measurement: HeartRateMeasurement) {
        latestHeartRateMeasurement = measurement
        heartRateSampleCount += 1L
        recordHeartRate(measurement.bpm)
        publish()
    }

    /** Convenience path for tests / sensors that already surface BPM only. */
    fun updateHeartRateBpm(bpm: Int) {
        val measurement = HeartRateMeasurement(
            flags = 0,
            bpm = bpm,
            sensorContactSupported = false,
            sensorContactDetected = null,
            energyExpendedKj = null,
            rrIntervalsMs = emptyList(),
        )
        latestHeartRateMeasurement = measurement
        heartRateSampleCount += 1L
        recordHeartRate(bpm)
        publish()
    }

    /**
     * Parses and ingests a raw `0x2AD2` FTMS Indoor Bike Data notification.
     * Malformed payloads increment [FitnessHudState.malformedPacketCount].
     */
    fun onIndoorBikeData(data: ByteArray): IndoorBikeData? {
        val parsed = BleFtmsParser.parseIndoorBikeData(data)
        if (parsed == null) {
            malformedPacketCount += 1L
            publish()
            return null
        }
        ingestIndoorBikeData(parsed)
        return parsed
    }

    /** Ingests an already-decoded FTMS Indoor Bike Data snapshot. */
    fun ingestIndoorBikeData(data: IndoorBikeData) {
        latestIndoorBikeData = data
        bikeDataSampleCount += 1L
        applyBikeData(data)
        publish()
    }

    /** Convenience update for synthetic or non-FTMS cardio machines. */
    fun updateBikeMetrics(
        powerWatts: Int? = null,
        cadenceRpm: Float? = null,
        speedKmh: Float? = null,
    ) {
        val data = IndoorBikeData(
            flags = if (speedKmh == null) BleFtmsParser.FLAG_MORE_DATA else 0,
            instantaneousSpeedKmh = speedKmh,
            averageSpeedKmh = null,
            instantaneousCadenceRpm = cadenceRpm,
            averageCadenceRpm = null,
            totalDistanceMeters = null,
            resistanceLevel = null,
            instantaneousPowerWatts = powerWatts,
            averagePowerWatts = null,
            totalEnergyKcal = null,
            energyPerHourKcal = null,
            energyPerMinuteKcal = null,
            heartRateBpm = null,
            metabolicEquivalent = null,
            elapsedTimeSeconds = null,
            remainingTimeSeconds = null,
        )
        latestIndoorBikeData = data
        bikeDataSampleCount += 1L
        applyBikeData(data)
        publish()
    }

    // ── Interval clock ───────────────────────────────────────────────────────

    /**
     * Advances the running workout by [deltaMs], integrating distance, power,
     * heart-rate zones, normalized power and interval countdown cues.
     */
    fun tick(deltaMs: Long) {
        if (deltaMs <= 0L) return
        if (status != WorkoutStatus.RUNNING) return
        val plan = activePlan ?: return
        var remaining = deltaMs.coerceAtMost(MAX_TICK_DELTA_MS)
        while (remaining > 0L && status == WorkoutStatus.RUNNING) {
            val step = plan.steps.getOrNull(currentStepIndex)
            if (step == null) {
                finishWorkoutInternal(emitCompleteCue = true)
                break
            }
            val stepRemaining = (step.durationMs - stepElapsedMs).coerceAtLeast(0L)
            if (stepRemaining <= 0L) {
                completeCurrentStep()
                continue
            }
            val chunk = if (remaining < stepRemaining) remaining else stepRemaining
            advanceChunk(chunk)
            remaining -= chunk
            if (stepElapsedMs >= step.durationMs) {
                completeCurrentStep()
            }
        }
        publish()
    }

    // ── Export ───────────────────────────────────────────────────────────────

    fun exportSummaryJson(): String? =
        _state.value.summary?.let { WorkoutSummaryExporter.toJson(it) }

    fun exportSummaryCsv(): String? =
        _state.value.summary?.let { WorkoutSummaryExporter.toCsv(it) }

    // ── Internal telemetry / interval logic ─────────────────────────────────

    private fun resetSession() {
        activePlan = null
        status = WorkoutStatus.IDLE
        currentStepIndex = -1
        ftpWatts = IntervalWorkoutPlan.DEFAULT_FTP_WATTS
        maxHeartRateLimitBpm = IntervalWorkoutPlan.DEFAULT_MAX_HEART_RATE_BPM
        totalElapsedMs = 0L
        currentHeartRateBpm = null
        currentSpeedKmh = 0f
        currentCadenceRpm = 0f
        currentPowerWatts = null
        cadenceKnown = false
        hrZone = null
        powerZone = null
        latestHeartRateMeasurement = null
        latestIndoorBikeData = null
        heartRateSampleCount = 0L
        bikeDataSampleCount = 0L
        malformedPacketCount = 0L
        powerWattMs = 0.0
        powerTimeMs = 0L
        hrBpmMs = 0.0
        hrTimeMs = 0L
        cadenceMs = 0.0
        cadenceTimeMs = 0L
        maxPowerWatts = 0
        peakHeartRateBpm = 0
        totalDistanceMeters = 0.0
        resetZoneMaps()
        completedSplits.clear()
        recentPowerSamples.clear()
        powerSampleWindowSum = 0L
        npFourthPowerSum = 0.0
        npSampleCount = 0L
        cueHistory.clear()
        cueSequence = 0L
        lastSummary = null
        resetStepAccumulators()
    }

    private fun resetZoneMaps() {
        hrZoneMs.clear()
        HeartRateZone.entries.forEach { hrZoneMs[it] = 0L }
        powerZoneMs.clear()
        PowerZone.entries.forEach { powerZoneMs[it] = 0L }
    }

    private fun resetStepAccumulators() {
        stepElapsedMs = 0L
        stepPowerWattMs = 0.0
        stepPowerMs = 0L
        stepMaxPower = 0
        stepHrBpmMs = 0.0
        stepHrMs = 0L
        stepMaxHr = 0
        stepCadenceMs = 0.0
        stepCadenceTimeMs = 0L
        stepDistanceMeters = 0.0
        stepFiredCountdowns.clear()
    }

    private fun recordHeartRate(bpm: Int) {
        currentHeartRateBpm = bpm
        if (bpm > peakHeartRateBpm) peakHeartRateBpm = bpm
        val zone = HeartRateZone.forBpm(bpm, maxHeartRateLimitBpm)
        if (zone != hrZone) {
            hrZone = zone
            if (status == WorkoutStatus.RUNNING) {
                emitCue(
                    kind = VoiceCueKind.ZONE_CHANGE,
                    text = "Heart rate Zone ${zone.number} — ${zone.displayName}, $bpm bpm.",
                )
            }
        }
    }

    private fun applyBikeData(data: IndoorBikeData) {
        data.instantaneousSpeedKmh?.let { currentSpeedKmh = it }
        data.instantaneousCadenceRpm?.let {
            currentCadenceRpm = it
            cadenceKnown = true
        }
        data.instantaneousPowerWatts?.let { watts ->
            currentPowerWatts = watts
            if (watts > maxPowerWatts) maxPowerWatts = watts
            val zone = PowerZone.forWatts(watts, ftpWatts)
            if (zone != powerZone) {
                powerZone = zone
                if (status == WorkoutStatus.RUNNING) {
                    emitCue(
                        kind = VoiceCueKind.ZONE_CHANGE,
                        text = "Power Zone ${zone.number} — ${zone.displayName}, $watts watts.",
                    )
                }
            }
        }
        data.heartRateBpm?.let { bpm ->
            heartRateSampleCount += 1L
            recordHeartRate(bpm)
        }
    }

    private fun advanceChunk(chunkMs: Long) {
        val step = activePlan?.steps?.getOrNull(currentStepIndex) ?: return
        val beforeRemaining = (step.durationMs - stepElapsedMs).coerceAtLeast(0L)
        val power = currentPowerWatts
        if (power != null) {
            val wattMs = power.toDouble() * chunkMs.toDouble()
            powerWattMs += wattMs
            powerTimeMs += chunkMs
            stepPowerWattMs += wattMs
            stepPowerMs += chunkMs
            if (power > stepMaxPower) stepMaxPower = power
        }
        val hr = currentHeartRateBpm
        if (hr != null) {
            val bpmMs = hr.toDouble() * chunkMs.toDouble()
            hrBpmMs += bpmMs
            hrTimeMs += chunkMs
            stepHrBpmMs += bpmMs
            stepHrMs += chunkMs
            if (hr > stepMaxHr) stepMaxHr = hr
        }
        if (cadenceKnown) {
            val cadence = currentCadenceRpm.toDouble() * chunkMs.toDouble()
            cadenceMs += cadence
            cadenceTimeMs += chunkMs
            stepCadenceMs += cadence
            stepCadenceTimeMs += chunkMs
        }
        hrZone?.let { zone ->
            hrZoneMs[zone] = (hrZoneMs[zone] ?: 0L) + chunkMs
        }
        powerZone?.let { zone ->
            powerZoneMs[zone] = (powerZoneMs[zone] ?: 0L) + chunkMs
        }
        val chunkDistance = currentSpeedKmh.toDouble() * chunkMs.toDouble() / 3600.0
        totalDistanceMeters += chunkDistance
        stepDistanceMeters += chunkDistance

        val oldTotal = totalElapsedMs
        val newTotal = oldTotal + chunkMs
        totalElapsedMs = newTotal
        stepElapsedMs += chunkMs
        sampleNormalizedPowerWindow(oldTotal, newTotal)

        val afterRemaining = (step.durationMs - stepElapsedMs).coerceAtLeast(0L)
        for (threshold in COUNTDOWN_THRESHOLDS_MS) {
            if (beforeRemaining > threshold && afterRemaining <= threshold && stepFiredCountdowns.add(threshold)) {
                val seconds = threshold / 1000L
                val text = if (seconds == 1L) "1 second left" else "$seconds seconds left"
                emitCue(VoiceCueKind.COUNTDOWN, text)
            }
        }
    }

    private fun sampleNormalizedPowerWindow(oldTotalMs: Long, newTotalMs: Long) {
        val oldSecond = oldTotalMs / 1000L
        val newSecond = newTotalMs / 1000L
        if (newSecond <= oldSecond) return
        val sample = currentPowerWatts ?: 0
        val seconds = (newSecond - oldSecond).coerceAtMost(MAX_TICK_DELTA_MS / 1000L)
        for (i in 0 until seconds) {
            recentPowerSamples.addLast(sample)
            powerSampleWindowSum += sample.toLong()
            if (recentPowerSamples.size > NP_WINDOW_SECONDS) {
                powerSampleWindowSum -= recentPowerSamples.removeFirst().toLong()
            }
            // Standard normalized power discards the initial partial 30 s window.
            if (recentPowerSamples.size == NP_WINDOW_SECONDS) {
                val rollingAvg = powerSampleWindowSum.toDouble() / recentPowerSamples.size.toDouble()
                val squared = rollingAvg * rollingAvg
                npFourthPowerSum += squared * squared
                npSampleCount += 1L
            }
        }
    }

    private fun completeCurrentStep() {
        val plan = activePlan ?: return
        val step = plan.steps.getOrNull(currentStepIndex) ?: return
        completedSplits.add(buildSplit(step, completed = true))
        currentStepIndex += 1
        if (currentStepIndex < plan.steps.size) {
            resetStepAccumulators()
            val nextStep = plan.steps[currentStepIndex]
            emitCue(VoiceCueKind.INTERVAL_START, startCueText(nextStep), currentStepIndex)
        } else {
            finishWorkoutInternal(emitCompleteCue = true)
        }
    }

    private fun finishWorkoutInternal(emitCompleteCue: Boolean) {
        status = WorkoutStatus.COMPLETED
        val summary = buildSummary(activePlan)
        lastSummary = summary
        if (emitCompleteCue) {
            val kcal = summary.estimatedKcal.roundToInt()
            val minutes = summary.totalDurationMs / 60_000L
            val durationText = if (minutes > 0L) "$minutes min" else "${summary.totalDurationMs / 1000L} s"
            emitCue(
                kind = VoiceCueKind.WORKOUT_COMPLETE,
                text = "Workout complete! $kcal kilocalories in $durationText.",
                stepIndex = null,
            )
        }
    }

    private fun buildSplit(step: IntervalStep, completed: Boolean): IntervalSplit {
        val avgPower = if (stepPowerMs > 0L) (stepPowerWattMs / stepPowerMs.toDouble()).toFloat() else 0f
        val avgHr = if (stepHrMs > 0L) (stepHrBpmMs / stepHrMs.toDouble()).roundToInt() else 0
        val avgCadence = if (stepCadenceTimeMs > 0L) {
            (stepCadenceMs / stepCadenceTimeMs.toDouble()).toFloat()
        } else {
            0f
        }
        return IntervalSplit(
            index = currentStepIndex,
            kind = step.kind,
            label = step.effectiveLabel,
            targetPowerWatts = step.targetPowerWatts,
            targetHrZone = step.targetHrZone,
            plannedDurationMs = step.durationMs,
            actualDurationMs = stepElapsedMs,
            averagePowerWatts = avgPower,
            maxPowerWatts = stepMaxPower,
            averageHeartRateBpm = avgHr,
            maxHeartRateBpm = stepMaxHr,
            averageCadenceRpm = avgCadence,
            distanceMeters = stepDistanceMeters.toFloat(),
            completed = completed,
        )
    }

    private fun buildSummary(plan: IntervalWorkoutPlan?): WorkoutSummary {
        val avgPower = if (powerTimeMs > 0L) (powerWattMs / powerTimeMs.toDouble()).toFloat() else 0f
        val normalizedPower = if (npSampleCount > 0L) {
            (npFourthPowerSum / npSampleCount.toDouble()).pow(0.25).toFloat()
        } else {
            0f
        }
        val avgHr = if (hrTimeMs > 0L) (hrBpmMs / hrTimeMs.toDouble()).roundToInt() else 0
        val avgCadence = if (cadenceTimeMs > 0L) {
            (cadenceMs / cadenceTimeMs.toDouble()).toFloat()
        } else {
            0f
        }
        val kcal = (powerWattMs / KCAL_POWER_DIVISOR).toFloat()
        return WorkoutSummary(
            planName = plan?.name ?: "Quick Workout",
            totalDurationMs = totalElapsedMs,
            totalDistanceMeters = totalDistanceMeters.toFloat(),
            averagePowerWatts = avgPower,
            normalizedPowerWatts = normalizedPower,
            maxPowerWatts = maxPowerWatts,
            averageHeartRateBpm = avgHr,
            maxHeartRateBpm = peakHeartRateBpm,
            averageCadenceRpm = avgCadence,
            estimatedKcal = kcal,
            hrZoneDurationsMs = HeartRateZone.entries.associateWith { hrZoneMs[it] ?: 0L },
            powerZoneDurationsMs = PowerZone.entries.associateWith { powerZoneMs[it] ?: 0L },
            splits = completedSplits.toList(),
            completedSteps = completedSplits.count { it.completed },
            totalSteps = plan?.steps?.size ?: 0,
            ftpWatts = ftpWatts,
            configuredMaxHeartRateBpm = maxHeartRateLimitBpm,
        )
    }

    private fun emitCue(kind: VoiceCueKind, text: String, stepIndex: Int? = currentStepIndex.takeIf { it >= 0 }) {
        cueSequence += 1L
        val cue = VoiceCue(
            sequence = cueSequence,
            kind = kind,
            text = text,
            atElapsedMs = totalElapsedMs,
            stepIndex = stepIndex,
        )
        cueHistory.add(cue)
        voiceSink?.announce(text)
    }

    private fun startCueText(step: IntervalStep): String {
        val seconds = step.durationSeconds
        val power = step.targetPowerWatts
        val zone = step.targetHrZone
        return when (step.kind) {
            IntervalKind.WARMUP -> when {
                power != null -> "Warmup for $seconds seconds at $power watts — ease in."
                zone != null -> "Warmup for $seconds seconds in Zone ${zone.number} ${zone.displayName} — ease in."
                else -> "Warmup for $seconds seconds — ease in."
            }
            IntervalKind.WORK -> when {
                power != null -> "$seconds seconds at $power watts — push!"
                zone != null -> "$seconds seconds in Zone ${zone.number} ${zone.displayName} — push!"
                else -> "$seconds seconds — push!"
            }
            IntervalKind.REST -> when {
                power != null -> "Rest for $seconds seconds at $power watts — recover."
                zone != null -> "Rest for $seconds seconds in Zone ${zone.number} — recover."
                else -> "Rest for $seconds seconds — recover."
            }
            IntervalKind.COOLDOWN -> when {
                power != null -> "Cooldown for $seconds seconds at $power watts — spin down."
                zone != null -> "Cooldown for $seconds seconds in Zone ${zone.number} — spin down."
                else -> "Cooldown for $seconds seconds — spin down."
            }
        }
    }

    private fun publish() {
        val plan = activePlan
        val step = plan?.steps?.getOrNull(currentStepIndex)
        val stepRemaining = if (step != null) (step.durationMs - stepElapsedMs).coerceAtLeast(0L) else 0L
        val totalPlanned = plan?.totalDurationMs ?: 0L
        val totalRemaining = if (plan != null && currentStepIndex in plan.steps.indices) {
            stepRemaining + plan.steps.drop(currentStepIndex + 1).sumOf { it.durationMs }
        } else {
            0L
        }
        val avgPower = if (powerTimeMs > 0L) (powerWattMs / powerTimeMs.toDouble()).toFloat() else 0f
        val normalizedPower = if (npSampleCount > 0L) {
            (npFourthPowerSum / npSampleCount.toDouble()).pow(0.25).toFloat()
        } else {
            0f
        }
        val avgHr = if (hrTimeMs > 0L) (hrBpmMs / hrTimeMs.toDouble()).roundToInt() else 0
        val avgCadence = if (cadenceTimeMs > 0L) {
            (cadenceMs / cadenceTimeMs.toDouble()).toFloat()
        } else {
            0f
        }
        val kcal = (powerWattMs / KCAL_POWER_DIVISOR).toFloat()
        val currentHr = currentHeartRateBpm
        val currentPower = currentPowerWatts
        _state.value = FitnessHudState(
            status = status,
            machine = machine,
            overlay = overlay,
            plan = plan,
            currentStepIndex = currentStepIndex,
            currentStep = step,
            stepElapsedMs = stepElapsedMs,
            stepRemainingMs = stepRemaining,
            totalElapsedMs = totalElapsedMs,
            totalRemainingMs = totalRemaining,
            totalPlannedMs = totalPlanned,
            ftpWatts = ftpWatts,
            maxHeartRateLimitBpm = maxHeartRateLimitBpm,
            heartRateBpm = currentHr,
            heartRatePercentOfMax = currentHr?.let {
                FitnessZoneEngine.heartRatePercentOfMax(it, maxHeartRateLimitBpm)
            } ?: 0f,
            hrZone = hrZone,
            hrZoneGlow = hrZone?.let { FitnessZoneEngine.heartRateGlow(it) },
            sensorContactSupported = latestHeartRateMeasurement?.sensorContactSupported,
            sensorContactDetected = latestHeartRateMeasurement?.sensorContactDetected,
            energyExpendedKj = latestHeartRateMeasurement?.energyExpendedKj,
            latestRrIntervalsMs = latestHeartRateMeasurement?.rrIntervalsMs ?: emptyList(),
            speedKmh = currentSpeedKmh,
            cadenceRpm = currentCadenceRpm,
            powerWatts = currentPower,
            powerZone = powerZone,
            powerZoneGlow = powerZone?.let { FitnessZoneEngine.powerGlow(it) },
            averagePowerWatts = avgPower,
            normalizedPowerWatts = normalizedPower,
            maxPowerWatts = maxPowerWatts,
            averageHeartRateBpm = avgHr,
            maxObservedHeartRateBpm = peakHeartRateBpm,
            averageCadenceRpm = avgCadence,
            totalDistanceMeters = totalDistanceMeters.toFloat(),
            estimatedKcal = kcal,
            timeInHrZoneMs = HeartRateZone.entries.associateWith { hrZoneMs[it] ?: 0L },
            timeInPowerZoneMs = PowerZone.entries.associateWith { powerZoneMs[it] ?: 0L },
            splits = completedSplits.toList(),
            currentSplit = if (step != null && status != WorkoutStatus.COMPLETED) {
                buildSplit(step, completed = false)
            } else {
                null
            },
            lastVoiceCue = cueHistory.lastOrNull(),
            voiceCueHistory = cueHistory.toList(),
            latestIndoorBikeData = latestIndoorBikeData,
            latestHeartRateMeasurement = latestHeartRateMeasurement,
            heartRateSampleCount = heartRateSampleCount,
            bikeDataSampleCount = bikeDataSampleCount,
            malformedPacketCount = malformedPacketCount,
            summary = lastSummary,
        )
    }

    companion object {
        /** 1 W·ms = 0.001 J; at 24% gross efficiency kcal = W·ms / 1_004_160. */
        const val KCAL_POWER_DIVISOR: Double = 1_004_160.0
        const val NP_WINDOW_SECONDS: Int = 30
        const val MAX_TICK_DELTA_MS: Long = 86_400_000L
        val COUNTDOWN_THRESHOLDS_MS: List<Long> = listOf(30_000L, 10_000L, 3_000L, 2_000L, 1_000L)
    }
}
