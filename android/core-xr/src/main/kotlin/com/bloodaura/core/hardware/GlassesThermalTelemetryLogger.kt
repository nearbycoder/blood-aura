package com.bloodaura.core.hardware

import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Physical thermal zones monitored on the XREAL Aura glasses + compute puck.
 *
 * The three glasses zones are skin-contact surfaces; [PUCK_SOC_C] is the
 * Snapdragon Reality Elite SoC die sensor inside the compute puck. All four
 * share the same ISO-inspired skin/hardware contact comfort limits.
 */
enum class ThermalZone {
    LEFT_TEMPLE_C,
    RIGHT_TEMPLE_C,
    NOSE_BRIDGE_C,
    PUCK_SOC_C,
}

/** Escalating thermal comfort bands. */
enum class ThermalSeverity {
    NOMINAL,
    WARN,
    THROTTLE,
    EMERGENCY,
}

/**
 * Computed refresh-rate / brightness mitigation recommendation for a severity.
 *
 * @property maxRefreshHz display refresh-rate ceiling in Hz.
 * @property maxBrightnessFraction luminance ceiling as a 0..1 fraction of peak.
 * @property coolingRequired true only for [ThermalSeverity.EMERGENCY].
 */
data class ThermalMitigation(
    val maxRefreshHz: Int,
    val maxBrightnessFraction: Float,
    val coolingRequired: Boolean,
    val summary: String,
)

/** Outcome of attempting to record a single thermal reading. */
enum class ReadingDisposition {
    ACCEPTED,
    REJECTED_NEGATIVE_TIMESTAMP,
    REJECTED_NON_FINITE,
    REJECTED_OUT_OF_RANGE,
}

/** A single validated reading retained in the rolling ring buffer. */
data class ThermalSample(
    val timestampMillis: Long,
    val zone: ThermalZone,
    val temperatureC: Float,
)

/** Per-zone telemetry summary derived from the buffered samples. */
data class ThermalZoneSnapshot(
    val zone: ThermalZone,
    val sampleCount: Int,
    val currentC: Float?,
    val minC: Float?,
    val maxC: Float?,
    val meanC: Double?,
    /** Least-squares slope over the recent slope window in °C/min; null if not enough data. */
    val heatingSlopeCPerMin: Double?,
    /** Seconds until the throttle threshold at the current slope; null if not heating toward it. */
    val timeToThrottleSeconds: Double?,
    val severity: ThermalSeverity,
    val mitigation: ThermalMitigation,
)

/** Full multi-zone diagnostics snapshot. */
data class ThermalTelemetrySnapshot(
    val generatedAtMillis: Long,
    val zones: Map<ThermalZone, ThermalZoneSnapshot>,
    val hottestZone: ThermalZone?,
    val maxTemperatureC: Float?,
    val overallSeverity: ThermalSeverity,
    val recommendedMitigation: ThermalMitigation,
    /**
     * True when a zone below THROTTLE is projected to reach the throttle
     * threshold inside [GlassesThermalTelemetryLogger.predictionHorizonSeconds].
     */
    val preemptiveThrottleRecommended: Boolean,
)

@Serializable
internal data class ThermalThresholdsJson(
    val warnC: Float,
    val throttleC: Float,
    val emergencyC: Float,
    val minValidC: Float,
    val maxValidC: Float,
)

@Serializable
internal data class ThermalMitigationJson(
    val maxRefreshHz: Int,
    val maxBrightnessFraction: Float,
    val coolingRequired: Boolean,
    val summary: String,
)

@Serializable
internal data class ThermalZoneSummaryJson(
    val zone: ThermalZone,
    val sampleCount: Int,
    val currentC: Float?,
    val minC: Float?,
    val maxC: Float?,
    val meanC: Double?,
    val heatingSlopeCPerMin: Double?,
    val timeToThrottleSeconds: Double?,
    val severity: ThermalSeverity,
    val mitigation: ThermalMitigationJson,
)

@Serializable
internal data class ThermalSampleJson(
    val timestampMillis: Long,
    val zone: ThermalZone,
    val temperatureC: Float,
    val severity: ThermalSeverity,
)

@Serializable
internal data class ThermalDiagnosticsJson(
    val schemaVersion: Int,
    val generatedAtMillis: Long,
    val capacity: Int,
    val slopeWindowMillis: Long,
    val predictionHorizonSeconds: Double,
    val thresholds: ThermalThresholdsJson,
    val totalSamples: Int,
    val overallSeverity: ThermalSeverity,
    val hottestZone: ThermalZone?,
    val maxTemperatureC: Float?,
    val preemptiveThrottleRecommended: Boolean,
    val recommendedMitigation: ThermalMitigationJson,
    val zones: List<ThermalZoneSummaryJson>,
    val samples: List<ThermalSampleJson>,
)

/**
 * Rolling telemetry logger for glasses/puck thermal sensors.
 *
 * - Keeps the most recent [capacity] (default 300) readings per zone in a
 *   fixed-size ring buffer.
 * - Rejects non-finite readings and physically impossible temperatures outside
 *   [-40°C, 125°C], plus negative timestamps.
 * - Applies comfort bands: WARN >= 41°C, THROTTLE >= 43°C, EMERGENCY >= 45°C.
 * - Computes a least-squares heating slope (°C/min) over the recent
 *   [slopeWindowMillis] and predicts seconds to the throttle threshold.
 * - Recommends adaptive refresh-rate/brightness mitigation and exports clean
 *   CSV and JSON diagnostics.
 *
 * All public methods are thread-safe.
 */
class GlassesThermalTelemetryLogger(
    val capacity: Int = DEFAULT_CAPACITY,
    val slopeWindowMillis: Long = DEFAULT_SLOPE_WINDOW_MILLIS,
    val minSlopeSpanMillis: Long = DEFAULT_MIN_SLOPE_SPAN_MILLIS,
    val predictionHorizonSeconds: Double = DEFAULT_PREDICTION_HORIZON_SECONDS,
) {
    init {
        require(capacity > 0) { "capacity must be positive: $capacity" }
        require(slopeWindowMillis > 0L) { "slopeWindowMillis must be positive: $slopeWindowMillis" }
        require(minSlopeSpanMillis >= 0L) {
            "minSlopeSpanMillis must be non-negative: $minSlopeSpanMillis"
        }
        require(minSlopeSpanMillis <= slopeWindowMillis) {
            "minSlopeSpanMillis ($minSlopeSpanMillis) must not exceed slopeWindowMillis ($slopeWindowMillis)"
        }
        require(predictionHorizonSeconds.isFinite() && predictionHorizonSeconds > 0.0) {
            "predictionHorizonSeconds must be finite and positive: $predictionHorizonSeconds"
        }
    }

    private val buffers: Array<ZoneRingBuffer> =
        Array(ThermalZone.entries.size) { ZoneRingBuffer(capacity) }

    private fun buffer(zone: ThermalZone): ZoneRingBuffer = buffers[zone.ordinal]

    // ───────────────────────────────────────────────────────────────────────
    // Recording
    // ───────────────────────────────────────────────────────────────────────

    /**
     * Validate and record one zone reading.
     *
     * Values exactly on -40°C or 125°C are accepted; values beyond those bounds,
     * NaN, infinities and negative timestamps are rejected without modifying the
     * ring buffer.
     */
    @Synchronized
    fun record(timestampMillis: Long, zone: ThermalZone, temperatureC: Float): ReadingDisposition {
        if (timestampMillis < 0L) return ReadingDisposition.REJECTED_NEGATIVE_TIMESTAMP
        if (!temperatureC.isFinite()) return ReadingDisposition.REJECTED_NON_FINITE
        if (temperatureC < MIN_VALID_C || temperatureC > MAX_VALID_C) {
            return ReadingDisposition.REJECTED_OUT_OF_RANGE
        }
        buffer(zone).add(timestampMillis, temperatureC)
        return ReadingDisposition.ACCEPTED
    }

    /**
     * Record a batch of readings sharing one timestamp. Each zone is validated
     * independently, so a bad sensor does not discard the valid zones.
     */
    @Synchronized
    fun recordAll(
        timestampMillis: Long,
        readings: Map<ThermalZone, Float>,
    ): Map<ThermalZone, ReadingDisposition> {
        val results = LinkedHashMap<ThermalZone, ReadingDisposition>(readings.size)
        for ((zone, temperatureC) in readings) {
            results[zone] = record(timestampMillis, zone, temperatureC)
        }
        return results
    }

    /**
     * Convenience recorder for a full four-zone frame.
     *
     * @return number of zones accepted (0..4); invalid zones are skipped.
     */
    @Synchronized
    fun recordFrame(
        timestampMillis: Long,
        leftTempleC: Float,
        rightTempleC: Float,
        noseBridgeC: Float,
        puckSocC: Float,
    ): Int {
        var accepted = 0
        if (record(timestampMillis, ThermalZone.LEFT_TEMPLE_C, leftTempleC) == ReadingDisposition.ACCEPTED) {
            accepted++
        }
        if (record(timestampMillis, ThermalZone.RIGHT_TEMPLE_C, rightTempleC) == ReadingDisposition.ACCEPTED) {
            accepted++
        }
        if (record(timestampMillis, ThermalZone.NOSE_BRIDGE_C, noseBridgeC) == ReadingDisposition.ACCEPTED) {
            accepted++
        }
        if (record(timestampMillis, ThermalZone.PUCK_SOC_C, puckSocC) == ReadingDisposition.ACCEPTED) {
            accepted++
        }
        return accepted
    }

    /** Returns a copy of the retained samples for [zone], oldest first. */
    @Synchronized
    fun samples(zone: ThermalZone): List<ThermalSample> = buffer(zone).toSamples(zone)

    /** Number of buffered samples currently held for [zone]. */
    @Synchronized
    fun sampleCount(zone: ThermalZone): Int = buffer(zone).size

    /** Clears all per-zone ring buffers. */
    @Synchronized
    fun clear() {
        for (b in buffers) b.clear()
    }

    /** Latest timestamp observed across any retained sample, or null when empty. */
    @Synchronized
    fun latestTimestampMillis(): Long? {
        var latest: Long? = null
        for (b in buffers) {
            val candidate = b.maxTimestamp()
            if (candidate != null && (latest == null || candidate > latest)) latest = candidate
        }
        return latest
    }

    // ───────────────────────────────────────────────────────────────────────
    // Snapshot / prediction
    // ───────────────────────────────────────────────────────────────────────

    /**
     * Compute a full diagnostics snapshot.
     *
     * @param generatedAtMillis explicit timestamp for deterministic exports;
     *   defaults to the latest retained sample timestamp (or 0 when empty).
     */
    @Synchronized
    fun snapshot(generatedAtMillis: Long? = null): ThermalTelemetrySnapshot {
        val resolvedGeneratedAt = generatedAtMillis ?: latestTimestampMillis() ?: 0L
        val zoneSnapshots = LinkedHashMap<ThermalZone, ThermalZoneSnapshot>(ThermalZone.entries.size)
        for (zone in ThermalZone.entries) {
            zoneSnapshots[zone] = buildZoneSnapshot(zone)
        }

        var hottestZone: ThermalZone? = null
        var hottestTemp: Float? = null
        var worstSeverity = ThermalSeverity.NOMINAL
        var preemptive = false
        for ((zone, snap) in zoneSnapshots) {
            val current = snap.currentC
            if (current != null && (hottestTemp == null || current > hottestTemp)) {
                hottestTemp = current
                hottestZone = zone
            }
            if (snap.severity.ordinal > worstSeverity.ordinal) worstSeverity = snap.severity
            val timeToThrottle = snap.timeToThrottleSeconds
            if (snap.severity.ordinal < ThermalSeverity.THROTTLE.ordinal &&
                timeToThrottle != null &&
                timeToThrottle <= predictionHorizonSeconds
            ) {
                preemptive = true
            }
        }

        return ThermalTelemetrySnapshot(
            generatedAtMillis = resolvedGeneratedAt,
            zones = zoneSnapshots,
            hottestZone = hottestZone,
            maxTemperatureC = hottestTemp,
            overallSeverity = worstSeverity,
            recommendedMitigation = mitigationFor(worstSeverity),
            preemptiveThrottleRecommended = preemptive,
        )
    }

    private fun buildZoneSnapshot(zone: ThermalZone): ThermalZoneSnapshot {
        val buffer = buffer(zone)
        val count = buffer.size
        if (count == 0) {
            return ThermalZoneSnapshot(
                zone = zone,
                sampleCount = 0,
                currentC = null,
                minC = null,
                maxC = null,
                meanC = null,
                heatingSlopeCPerMin = null,
                timeToThrottleSeconds = null,
                severity = ThermalSeverity.NOMINAL,
                mitigation = mitigationFor(ThermalSeverity.NOMINAL),
            )
        }

        val zoneSamples = buffer.toSamples(zone)
        var newestSample = zoneSamples[0]
        var minC = zoneSamples[0].temperatureC
        var maxC = zoneSamples[0].temperatureC
        var sum = 0.0
        for (sample in zoneSamples) {
            if (sample.timestampMillis >= newestSample.timestampMillis) {
                newestSample = sample
            }
            if (sample.temperatureC < minC) minC = sample.temperatureC
            if (sample.temperatureC > maxC) maxC = sample.temperatureC
            sum += sample.temperatureC.toDouble()
        }

        val currentC = newestSample.temperatureC
        val slope = computeHeatingSlopeCPerMin(zoneSamples, newestSample.timestampMillis)
        val timeToThrottle = predictTimeToThrottleSeconds(currentC, slope)
        val severity = severityFor(currentC)

        return ThermalZoneSnapshot(
            zone = zone,
            sampleCount = count,
            currentC = currentC,
            minC = minC,
            maxC = maxC,
            meanC = sum / count.toDouble(),
            heatingSlopeCPerMin = slope,
            timeToThrottleSeconds = timeToThrottle,
            severity = severity,
            mitigation = mitigationFor(severity),
        )
    }

    private fun computeHeatingSlopeCPerMin(
        samples: List<ThermalSample>,
        referenceTimestamp: Long,
    ): Double? {
        val windowStart = referenceTimestamp - slopeWindowMillis
        val points = samples
            .filter { it.timestampMillis in windowStart..referenceTimestamp }
            .sortedBy { it.timestampMillis }
        if (points.size < 2) return null

        val firstTimestamp = points.first().timestampMillis
        val lastTimestamp = points.last().timestampMillis
        if (lastTimestamp - firstTimestamp < minSlopeSpanMillis) return null

        val n = points.size.toDouble()
        var sumX = 0.0
        var sumY = 0.0
        var sumXY = 0.0
        var sumXX = 0.0
        for (point in points) {
            val xMinutes = (point.timestampMillis - firstTimestamp).toDouble() / 60_000.0
            val y = point.temperatureC.toDouble()
            sumX += xMinutes
            sumY += y
            sumXY += xMinutes * y
            sumXX += xMinutes * xMinutes
        }
        val denominator = sumXX - (sumX * sumX) / n
        if (denominator <= 1e-12) return null
        val numerator = sumXY - (sumX * sumY) / n
        return numerator / denominator
    }

    private fun predictTimeToThrottleSeconds(currentC: Float, slopeCPerMin: Double?): Double? {
        if (currentC >= THROTTLE_THRESHOLD_C) return 0.0
        if (slopeCPerMin == null || slopeCPerMin <= SLOPE_EPSILON) return null
        return ((THROTTLE_THRESHOLD_C.toDouble() - currentC.toDouble()) / slopeCPerMin) * 60.0
    }

    // ───────────────────────────────────────────────────────────────────────
    // Exports
    // ───────────────────────────────────────────────────────────────────────

    /**
     * Export all retained samples as CSV sorted by timestamp then zone:
     * `timestamp_ms,zone,temperature_c,severity` with temperatures formatted to
     * two decimal places using a dot decimal separator.
     */
    @Synchronized
    fun exportCsv(): String {
        val rows = collectAllSamples()
        val out = StringBuilder()
        out.append("timestamp_ms,zone,temperature_c,severity\n")
        for (row in rows) {
            out.append(row.timestampMillis).append(',')
                .append(row.zone.name).append(',')
                .append(String.format(Locale.US, "%.2f", row.temperatureC)).append(',')
                .append(severityFor(row.temperatureC).name)
                .append('\n')
        }
        return out.toString()
    }

    /**
     * Export a pretty-printed JSON diagnostics document containing thresholds,
     * per-zone summaries, mitigation advice and all retained samples.
     *
     * @param generatedAtMillis explicit export timestamp; defaults to the latest
     *   retained sample timestamp (or 0 when empty).
     */
    @Synchronized
    fun exportJson(generatedAtMillis: Long? = null): String {
        val resolvedGeneratedAt = generatedAtMillis ?: latestTimestampMillis() ?: 0L
        val snap = snapshot(resolvedGeneratedAt)
        val allSamples = collectAllSamples()
        val dto = ThermalDiagnosticsJson(
            schemaVersion = JSON_SCHEMA_VERSION,
            generatedAtMillis = resolvedGeneratedAt,
            capacity = capacity,
            slopeWindowMillis = slopeWindowMillis,
            predictionHorizonSeconds = predictionHorizonSeconds,
            thresholds = ThermalThresholdsJson(
                warnC = WARN_THRESHOLD_C,
                throttleC = THROTTLE_THRESHOLD_C,
                emergencyC = EMERGENCY_THRESHOLD_C,
                minValidC = MIN_VALID_C,
                maxValidC = MAX_VALID_C,
            ),
            totalSamples = allSamples.size,
            overallSeverity = snap.overallSeverity,
            hottestZone = snap.hottestZone,
            maxTemperatureC = snap.maxTemperatureC,
            preemptiveThrottleRecommended = snap.preemptiveThrottleRecommended,
            recommendedMitigation = snap.recommendedMitigation.toJson(),
            zones = ThermalZone.entries.map { zone ->
                snap.zones.getValue(zone).toJson()
            },
            samples = allSamples.map { sample ->
                ThermalSampleJson(
                    timestampMillis = sample.timestampMillis,
                    zone = sample.zone,
                    temperatureC = sample.temperatureC,
                    severity = severityFor(sample.temperatureC),
                )
            },
        )
        return jsonEncoder.encodeToString(dto)
    }

    private fun collectAllSamples(): List<ThermalSample> {
        val all = ArrayList<ThermalSample>(
            ThermalZone.entries.size * capacity,
        )
        for (zone in ThermalZone.entries) {
            all.addAll(buffer(zone).toSamples(zone))
        }
        all.sortWith(compareBy<ThermalSample> { it.timestampMillis }.thenBy { it.zone.ordinal })
        return all
    }

    // ───────────────────────────────────────────────────────────────────────
    // Ring buffer
    // ───────────────────────────────────────────────────────────────────────

    private class ZoneRingBuffer(private val capacity: Int) {
        private val timestamps = LongArray(capacity)
        private val temperatures = FloatArray(capacity)
        private var start = 0
        private var count = 0

        val size: Int get() = count

        fun add(timestampMillis: Long, temperatureC: Float) {
            if (count < capacity) {
                val index = (start + count) % capacity
                timestamps[index] = timestampMillis
                temperatures[index] = temperatureC
                count++
            } else {
                timestamps[start] = timestampMillis
                temperatures[start] = temperatureC
                start = (start + 1) % capacity
            }
        }

        fun clear() {
            start = 0
            count = 0
        }

        fun maxTimestamp(): Long? {
            if (count == 0) return null
            var max = Long.MIN_VALUE
            for (i in 0 until count) {
                val value = timestamps[(start + i) % capacity]
                if (value > max) max = value
            }
            return max
        }

        fun toSamples(zone: ThermalZone): List<ThermalSample> {
            val result = ArrayList<ThermalSample>(count)
            for (i in 0 until count) {
                val index = (start + i) % capacity
                result.add(
                    ThermalSample(
                        timestampMillis = timestamps[index],
                        zone = zone,
                        temperatureC = temperatures[index],
                    ),
                )
            }
            return result
        }
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 300
        const val DEFAULT_SLOPE_WINDOW_MILLIS: Long = 60_000L
        const val DEFAULT_MIN_SLOPE_SPAN_MILLIS: Long = 1_000L
        const val DEFAULT_PREDICTION_HORIZON_SECONDS: Double = 120.0

        const val WARN_THRESHOLD_C: Float = 41.0f
        const val THROTTLE_THRESHOLD_C: Float = 43.0f
        const val EMERGENCY_THRESHOLD_C: Float = 45.0f

        const val MIN_VALID_C: Float = -40.0f
        const val MAX_VALID_C: Float = 125.0f

        private const val SLOPE_EPSILON: Double = 1e-6
        private const val JSON_SCHEMA_VERSION: Int = 1

        private val jsonEncoder = Json {
            prettyPrint = true
            encodeDefaults = true
        }

        /** Classify a temperature into its comfort severity band. */
        fun severityFor(temperatureC: Float): ThermalSeverity = when {
            temperatureC >= EMERGENCY_THRESHOLD_C -> ThermalSeverity.EMERGENCY
            temperatureC >= THROTTLE_THRESHOLD_C -> ThermalSeverity.THROTTLE
            temperatureC >= WARN_THRESHOLD_C -> ThermalSeverity.WARN
            else -> ThermalSeverity.NOMINAL
        }

        /** Refresh-rate / brightness mitigation recommendation for a severity. */
        fun mitigationFor(severity: ThermalSeverity): ThermalMitigation = when (severity) {
            ThermalSeverity.NOMINAL -> ThermalMitigation(
                maxRefreshHz = 120,
                maxBrightnessFraction = 1.00f,
                coolingRequired = false,
                summary = "Nominal — no thermal mitigation required",
            )
            ThermalSeverity.WARN -> ThermalMitigation(
                maxRefreshHz = 90,
                maxBrightnessFraction = 0.85f,
                coolingRequired = false,
                summary = "Warm — cap display to 90 Hz and 85% brightness",
            )
            ThermalSeverity.THROTTLE -> ThermalMitigation(
                maxRefreshHz = 72,
                maxBrightnessFraction = 0.70f,
                coolingRequired = false,
                summary = "Throttle — cap display to 72 Hz and 70% brightness",
            )
            ThermalSeverity.EMERGENCY -> ThermalMitigation(
                maxRefreshHz = 60,
                maxBrightnessFraction = 0.40f,
                coolingRequired = true,
                summary = "Emergency cool — cap display to 60 Hz and 40% brightness",
            )
        }
    }
}

private fun ThermalMitigation.toJson(): ThermalMitigationJson = ThermalMitigationJson(
    maxRefreshHz = maxRefreshHz,
    maxBrightnessFraction = maxBrightnessFraction,
    coolingRequired = coolingRequired,
    summary = summary,
)

private fun ThermalZoneSnapshot.toJson(): ThermalZoneSummaryJson = ThermalZoneSummaryJson(
    zone = zone,
    sampleCount = sampleCount,
    currentC = currentC,
    minC = minC,
    maxC = maxC,
    meanC = meanC,
    heatingSlopeCPerMin = heatingSlopeCPerMin,
    timeToThrottleSeconds = timeToThrottleSeconds,
    severity = severity,
    mitigation = mitigation.toJson(),
)
