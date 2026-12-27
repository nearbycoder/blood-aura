package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Ghost spline & recording models ─────────────────────────────────────────

/** One distance-indexed reference-lap sample: track progress in `0.0f..1.0f` vs elapsed lap time. */
@Serializable
data class GhostSplineSample(
    val progress: Float,
    val elapsedSeconds: Float,
) {
    fun isValid(): Boolean =
        progress.isFinite() &&
            elapsedSeconds.isFinite() &&
            progress in 0f..1f &&
            elapsedSeconds >= 0f
}

/**
 * Monotonic piecewise-linear reference-lap spline keyed on normalized track
 * progress (`0.0f` = start/finish line, `1.0f` = end of lap).
 */
class GhostReferenceSpline private constructor(
    private val points: List<GhostSplineSample>,
) {
    val samples: List<GhostSplineSample> get() = points

    val isValid: Boolean get() = points.size >= 2 && laneEndTime > 0f

    val lapTimeSeconds: Float get() = if (points.isEmpty()) 0f else points.last().elapsedSeconds

    val pointCount: Int get() = points.size

    private val laneEndTime: Float get() = if (points.isEmpty()) 0f else points.last().elapsedSeconds

    /** Interpolated reference elapsed time at [progress], clamped to the spline domain. */
    fun timeAt(progress: Float): Float {
        if (points.isEmpty()) return 0f
        if (!progress.isFinite()) return points.first().elapsedSeconds
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped <= points.first().progress) return points.first().elapsedSeconds
        if (clamped >= points.last().progress) return points.last().elapsedSeconds

        var low = 0
        var high = points.size - 1
        while (low + 1 < high) {
            val mid = (low + high) ushr 1
            if (points[mid].progress <= clamped) {
                low = mid
            } else {
                high = mid
            }
        }
        val a = points[low]
        val b = points[high]
        val span = b.progress - a.progress
        if (span <= 1e-6f) return b.elapsedSeconds
        val t = ((clamped - a.progress) / span).coerceIn(0f, 1f)
        return a.elapsedSeconds + (b.elapsedSeconds - a.elapsedSeconds) * t
    }

    /** Live delta relative to the reference spline; negative = ahead of reference. */
    fun deltaAt(progress: Float, elapsedSeconds: Float): Float {
        if (!elapsedSeconds.isFinite()) return 0f
        return elapsedSeconds - timeAt(progress)
    }

    /** Reference duration between two normalized progress points. */
    fun segmentSeconds(startProgress: Float, endProgress: Float): Float {
        if (endProgress <= startProgress) return 0f
        return (timeAt(endProgress) - timeAt(startProgress)).coerceAtLeast(0f)
    }

    companion object {
        /** Builds a sanitized monotonic spline, or `null` when fewer than two usable samples remain. */
        fun fromSamples(samples: List<GhostSplineSample>): GhostReferenceSpline? {
            val cleaned = samples
                .asSequence()
                .filter { it.isValid() }
                .sortedBy { it.progress }
                .toList()
            if (cleaned.isEmpty()) return null

            val deduped = ArrayList<GhostSplineSample>(cleaned.size)
            for (sample in cleaned) {
                if (deduped.isNotEmpty() && abs(deduped.last().progress - sample.progress) <= 1e-5f) {
                    deduped[deduped.size - 1] = sample
                } else {
                    deduped.add(sample)
                }
            }
            if (deduped.size < 2) return null

            // Enforce non-decreasing elapsed time so the spline never runs backwards in time.
            val monotonic = ArrayList<GhostSplineSample>(deduped.size)
            var lastElapsed = -1f
            for (sample in deduped) {
                val elapsed = if (lastElapsed < 0f) sample.elapsedSeconds else maxOf(lastElapsed, sample.elapsedSeconds)
                monotonic.add(sample.copy(elapsedSeconds = elapsed))
                lastElapsed = elapsed
            }
            if (monotonic.last().elapsedSeconds <= 0f) return null
            return GhostReferenceSpline(monotonic)
        }
    }
}

// ── Sector verdicts, tire bands, shift bar & HUD anchors ────────────────────

/** Color-coded sector split verdict: purple = fastest, green = personal best match, amber = slower. */
@Serializable
enum class GhostSectorVerdict(val label: String, val accentArgb: Long) {
    NONE("--", 0x00000000L),
    PURPLE("PURPLE", 0xFFB57BFFL),
    GREEN("GREEN", 0xFF34D399L),
    AMBER("AMBER", 0xFFF5B942L),
}

@Serializable
enum class GhostTireCorner(val label: String) {
    FL("FL"),
    FR("FR"),
    RL("RL"),
    RR("RR"),
}

@Serializable
enum class GhostTireThermalBand(val label: String, val accentArgb: Long) {
    COLD("COLD", 0xFF38BDF8L),
    OPTIMAL("OPTIMAL", 0xFF34D399L),
    HOT("HOT", 0xFFF5B942L),
    OVERHEATING("OVERHEATING", 0xFFFF3B5CL),
}

@Serializable
enum class GhostTireWearBand(val label: String, val accentArgb: Long) {
    FRESH("FRESH", 0xFF34D399L),
    SCRUBBED("SCRUBBED", 0xFFA3E635L),
    WORN("WORN", 0xFFF5B942L),
    CRITICAL("CRITICAL", 0xFFFF3B5CL),
}

@Serializable
enum class GhostShiftStage(val label: String) {
    OFF("OFF"),
    GREEN("GREEN"),
    AMBER("AMBER"),
    CRIMSON_FLASH("CRIMSON_FLASH"),
}

@Serializable
data class GhostShiftBar(
    val ledCount: Int = GhostShiftBarEvaluator.LED_COUNT,
    val ledsLit: Int = 0,
    val stage: GhostShiftStage = GhostShiftStage.OFF,
    val rpmFraction: Float = 0f,
    val flashOn: Boolean = false,
    val redline: Boolean = false,
) {
    val accentArgb: Long
        get() = when (stage) {
            GhostShiftStage.OFF -> 0x00000000L
            GhostShiftStage.GREEN -> 0xFF34D399L
            GhostShiftStage.AMBER -> 0xFFF5B942L
            GhostShiftStage.CRIMSON_FLASH -> 0xFFFF3B5CL
        }
}

/** Screen-space anchor for a ghost overlay element. Center is intentionally never used. */
@Serializable
enum class GhostHudAnchor {
    TOP_BROW,
    CORNERS,
    CENTER,
}

@Serializable
data class GhostSectorSplit(
    val index: Int,
    val progressEnd: Float,
    val sectorSeconds: Float? = null,
    val referenceSeconds: Float? = null,
    val deltaSeconds: Float? = null,
    val verdict: GhostSectorVerdict = GhostSectorVerdict.NONE,
    val completed: Boolean = false,
)

@Serializable
data class GhostTireCornerState(
    val corner: GhostTireCorner,
    val temperatureC: Float = 0f,
    val wearFraction: Float = 0f,
    val thermalBand: GhostTireThermalBand = GhostTireThermalBand.COLD,
    val wearBand: GhostTireWearBand = GhostTireWearBand.FRESH,
)

/** Complete serializable projection of the sim-racing delta ghost overlay. */
@Serializable
data class RacingDeltaSnapshot(
    val referenceAvailable: Boolean = false,
    val referenceSampleCount: Int = 0,
    val referenceLapSeconds: Float = 0f,
    val lapNumber: Int = 1,
    val trackProgress: Float = 0f,
    val elapsedSeconds: Float = 0f,
    /** Negative = faster than reference; positive = slower than reference. */
    val liveDeltaSeconds: Float = 0f,
    val predictedLapSeconds: Float = 0f,
    val deltaText: String = "0.000",
    val currentSectorIndex: Int = 0,
    val sectorDeltasSeconds: List<Float> = listOf(0f, 0f, 0f),
    val sectorSplits: List<GhostSectorSplit> = listOf(
        GhostSectorSplit(index = 0, progressEnd = 1f / 3f),
        GhostSectorSplit(index = 1, progressEnd = 2f / 3f),
        GhostSectorSplit(index = 2, progressEnd = 1f),
    ),
    val tireCorners: List<GhostTireCornerState> = GhostTireCorner.entries.map { GhostTireCornerState(corner = it) },
    val shiftBar: GhostShiftBar = GhostShiftBar(),
    val shiftBarAnchor: GhostHudAnchor = GhostHudAnchor.TOP_BROW,
    val cornerDeltaAnchor: GhostHudAnchor = GhostHudAnchor.CORNERS,
    val centerVisionClear: Boolean = true,
    val updatedAtMillis: Long = 0L,
) {
    val isAheadOfReference: Boolean get() = liveDeltaSeconds < 0f
    val isBehindReference: Boolean get() = liveDeltaSeconds > 0f
    val anyOverheatingTire: Boolean
        get() = tireCorners.any { it.thermalBand == GhostTireThermalBand.OVERHEATING }
    val anyCriticalWear: Boolean
        get() = tireCorners.any { it.wearBand == GhostTireWearBand.CRITICAL }
    val flashingRedline: Boolean
        get() = shiftBar.stage == GhostShiftStage.CRIMSON_FLASH && shiftBar.flashOn
}

// ── Evaluators ──────────────────────────────────────────────────────────────

/** Four-corner tire temperature + wear thermal band classification. */
object GhostTireThermalEvaluator {
    const val COLD_BELOW_C: Float = 70f
    const val HOT_ABOVE_C: Float = 95f
    const val OVERHEATING_ABOVE_C: Float = 112f

    const val FRESH_BELOW_WEAR: Float = 0.20f
    const val WORN_ABOVE_WEAR: Float = 0.50f
    const val CRITICAL_ABOVE_WEAR: Float = 0.80f

    fun classifyTemperature(tempC: Float): GhostTireThermalBand = when {
        !tempC.isFinite() -> GhostTireThermalBand.COLD
        tempC < COLD_BELOW_C -> GhostTireThermalBand.COLD
        tempC <= HOT_ABOVE_C -> GhostTireThermalBand.OPTIMAL
        tempC <= OVERHEATING_ABOVE_C -> GhostTireThermalBand.HOT
        else -> GhostTireThermalBand.OVERHEATING
    }

    fun classifyWear(wearFraction: Float): GhostTireWearBand {
        if (!wearFraction.isFinite()) return GhostTireWearBand.FRESH
        val wear = wearFraction.coerceIn(0f, 1f)
        return when {
            wear < FRESH_BELOW_WEAR -> GhostTireWearBand.FRESH
            wear <= WORN_ABOVE_WEAR -> GhostTireWearBand.SCRUBBED
            wear <= CRITICAL_ABOVE_WEAR -> GhostTireWearBand.WORN
            else -> GhostTireWearBand.CRITICAL
        }
    }

    /** Evaluates exactly four corners in FL, FR, RL, RR order; missing entries default to cold/fresh. */
    fun evaluate(tempsC: List<Float>, wearFractions: List<Float>): List<GhostTireCornerState> =
        GhostTireCorner.entries.mapIndexed { index, corner ->
            val rawTemp = tempsC.getOrNull(index)?.takeIf { it.isFinite() } ?: 0f
            val rawWear = wearFractions.getOrNull(index)?.takeIf { it.isFinite() } ?: 0f
            val wear = rawWear.coerceIn(0f, 1f)
            GhostTireCornerState(
                corner = corner,
                temperatureC = rawTemp.coerceAtLeast(-50f),
                wearFraction = wear,
                thermalBand = classifyTemperature(rawTemp),
                wearBand = classifyWear(wear),
            )
        }
}

/** 12-LED shift-RPM lightbar evaluator with progressive stages and redline flash. */
object GhostShiftBarEvaluator {
    const val LED_COUNT: Int = 12
    const val AMBER_FRACTION: Float = 0.75f
    const val REDLINE_FRACTION: Float = 0.92f
    const val FLASH_PERIOD_MS: Long = 90L

    fun evaluate(
        rpm: Float,
        maxRpm: Float,
        nowMillis: Long,
        redlineFraction: Float = REDLINE_FRACTION,
        ledCount: Int = LED_COUNT,
    ): GhostShiftBar {
        val count = ledCount.coerceAtLeast(1)
        if (!rpm.isFinite() || !maxRpm.isFinite() || rpm <= 0f || maxRpm <= 0f) {
            return GhostShiftBar(ledCount = count)
        }
        val fraction = (rpm / maxRpm).coerceIn(0f, 1f)
        val threshold = redlineFraction.coerceIn(0.01f, 1f)
        if (fraction >= threshold) {
            val flashOn = ((nowMillis / FLASH_PERIOD_MS) % 2L) == 0L
            return GhostShiftBar(
                ledCount = count,
                ledsLit = count,
                stage = GhostShiftStage.CRIMSON_FLASH,
                rpmFraction = fraction,
                flashOn = flashOn,
                redline = true,
            )
        }
        val lit = (fraction * count).toInt().coerceIn(0, count)
        val stage = when {
            lit == 0 -> GhostShiftStage.OFF
            fraction >= AMBER_FRACTION -> GhostShiftStage.AMBER
            else -> GhostShiftStage.GREEN
        }
        return GhostShiftBar(
            ledCount = count,
            ledsLit = lit,
            stage = stage,
            rpmFraction = fraction,
            flashOn = false,
            redline = false,
        )
    }
}

// ── Ghost overlay engine ────────────────────────────────────────────────────

/**
 * Real-time sim-racing delta ghost overlay.
 *
 * Records a distance-indexed best-lap reference spline (`0.0f..1.0f` track
 * progress), interpolates live `±deltaSeconds` and predicted lap time, tracks
 * three sector splits (purple/green/amber), computes four-corner tire
 * temperature/wear bands and drives a 12-LED top-brow shift bar. All HUD
 * elements stay out of the center vision cone (top brow + corners only).
 */
class RacingDeltaGhostOverlay(
    sectorBoundaries: List<Float> = DEFAULT_SECTOR_BOUNDARIES,
    private val redlineFraction: Float = GhostShiftBarEvaluator.REDLINE_FRACTION,
) {
    private val lock = Any()
    private val boundaries: FloatArray = normalizeBoundaries(sectorBoundaries)

    private val _state = MutableStateFlow(RacingDeltaSnapshot())
    val state: StateFlow<RacingDeltaSnapshot> = _state
    val snapshot: RacingDeltaSnapshot get() = _state.value

    private var reference: GhostReferenceSpline? = null
    private var recordingActive: Boolean = false
    private val recordingSamples = ArrayList<GhostSplineSample>()

    private val sessionBestSectorSeconds = arrayOfNulls<Float>(SECTOR_COUNT)
    private val completedSectors = arrayOfNulls<GhostSectorSplit>(SECTOR_COUNT)
    private val sectorDeltas = FloatArray(SECTOR_COUNT)

    private var lapNumber: Int = 1
    private var currentSectorIndex: Int = 0
    private var sectorStartElapsed: Float = 0f
    private var lastElapsedSeconds: Float = 0f
    private var lastProgress: Float = 0f
    private var hasPreviousUpdate: Boolean = false

    private var lastRpm: Float = 0f
    private var lastMaxRpm: Float = 0f
    private var lastTemps: List<Float> = emptyList()
    private var lastWear: List<Float> = emptyList()
    private var lastUpdatedAtMillis: Long = 0L

    val referenceLapTimeSeconds: Float
        get() = synchronized(lock) { reference?.lapTimeSeconds ?: 0f }

    // ── Reference lap recording ─────────────────────────────────────────────

    /** Starts buffering distance-indexed reference-lap samples. */
    fun startReferenceRecording(): Boolean = synchronized(lock) {
        recordingSamples.clear()
        recordingActive = true
        true
    }

    /** Buffers a reference sample at normalized [progress] and [elapsedSeconds]. */
    fun recordReferenceSample(progress: Float, elapsedSeconds: Float): Boolean = synchronized(lock) {
        if (!recordingActive) return false
        val sample = GhostSplineSample(progress, elapsedSeconds)
        if (!sample.isValid()) return false
        if (recordingSamples.isNotEmpty()) {
            val last = recordingSamples.last()
            if (sample.progress <= last.progress || sample.elapsedSeconds < last.elapsedSeconds) return false
        }
        recordingSamples.add(sample)
        true
    }

    /**
     * Commits the buffered reference lap. Requires at least two monotonic
     * samples that span start/finish (`<= 0.05f`) through lap end (`>= 0.95f`).
     */
    fun commitReferenceRecording(): Boolean = synchronized(lock) {
        if (!recordingActive) return false
        val samples = recordingSamples.toList()
        recordingActive = false
        recordingSamples.clear()
        if (samples.size < 2) return false
        if (samples.first().progress > 0.05f || samples.last().progress < 0.95f) return false
        return installReference(samples)
    }

    /** Directly installs a reference spline from arbitrary samples (sorted/sanitized). */
    fun setReferenceSamples(samples: List<GhostSplineSample>): Boolean = synchronized(lock) {
        recordingActive = false
        recordingSamples.clear()
        if (samples.size < 2) return false
        installReference(samples)
    }

    private fun installReference(samples: List<GhostSplineSample>): Boolean {
        val spline = GhostReferenceSpline.fromSamples(samples) ?: return false
        reference = spline
        seedSessionBestFromReference(spline)
        resetLapState()
        publish()
        return true
    }

    /** Removes the reference spline and clears session splits. */
    fun clearReference(): RacingDeltaSnapshot = synchronized(lock) {
        recordingActive = false
        recordingSamples.clear()
        reference = null
        seedSessionBestFromReference(null)
        resetLapState()
        publish()
        _state.value
    }

    /** Resets lap/sector state while keeping the installed reference spline. */
    fun resetLap(): RacingDeltaSnapshot = synchronized(lock) {
        resetLapState()
        publish()
        _state.value
    }

    /** Full reset: clears reference, recording buffer, lap state and stale telemetry inputs. */
    fun reset(): RacingDeltaSnapshot = synchronized(lock) {
        recordingActive = false
        recordingSamples.clear()
        reference = null
        lastRpm = 0f
        lastMaxRpm = 0f
        lastTemps = emptyList()
        lastWear = emptyList()
        lastUpdatedAtMillis = 0L
        seedSessionBestFromReference(null)
        resetLapState()
        publish()
        _state.value
    }

    // ── Live telemetry update ───────────────────────────────────────────────

    fun update(
        lapProgress: Float,
        elapsedSeconds: Float,
        rpm: Float = 0f,
        maxRpm: Float = 0f,
        tireTempsC: List<Float> = emptyList(),
        tireWear: List<Float> = emptyList(),
        nowMillis: Long = 0L,
    ): RacingDeltaSnapshot = synchronized(lock) {
        val progress = if (lapProgress.isFinite()) lapProgress.coerceIn(0f, 1f) else 0f
        val elapsed = if (elapsedSeconds.isFinite()) elapsedSeconds.coerceAtLeast(0f) else 0f

        lastRpm = rpm
        lastMaxRpm = maxRpm
        lastTemps = tireTempsC
        lastWear = tireWear
        lastUpdatedAtMillis = nowMillis

        // Lap wrap detection before boundary crossing so the new lap starts clean.
        if (hasPreviousUpdate && progress < lastProgress - WRAP_THRESHOLD) {
            finalizeSectorOnWrap()
            lapNumber += 1
            currentSectorIndex = 0
            sectorStartElapsed = 0f
            completedSectors.fill(null)
            sectorDeltas.fill(0f)
        }

        // Complete any sector boundaries crossed during this update.
        while (currentSectorIndex < SECTOR_COUNT && progress >= boundaries[currentSectorIndex]) {
            completeSector(
                index = currentSectorIndex,
                progressEnd = boundaries[currentSectorIndex],
                endElapsedSeconds = elapsed,
            )
            sectorStartElapsed = elapsed
            currentSectorIndex += 1
        }

        lastProgress = progress
        lastElapsedSeconds = elapsed
        hasPreviousUpdate = true
        publish()
        _state.value
    }

    // ── Snapshot assembly ───────────────────────────────────────────────────

    private fun publish() {
        val spline = reference
        val progress = lastProgress
        val elapsed = lastElapsedSeconds
        val hasReference = spline != null && spline.isValid
        val refElapsed = if (hasReference) spline!!.timeAt(progress) else 0f
        val liveDelta = if (hasReference) elapsed - refElapsed else 0f
        val predicted = if (hasReference) (spline!!.lapTimeSeconds + liveDelta).coerceAtLeast(0f) else 0f
        val splits = buildSectorSplits(spline, progress, elapsed)

        val snapshot = RacingDeltaSnapshot(
            referenceAvailable = hasReference,
            referenceSampleCount = spline?.pointCount ?: 0,
            referenceLapSeconds = if (hasReference) spline!!.lapTimeSeconds else 0f,
            lapNumber = lapNumber,
            trackProgress = progress,
            elapsedSeconds = elapsed,
            liveDeltaSeconds = liveDelta,
            predictedLapSeconds = predicted,
            deltaText = formatDeltaSeconds(liveDelta),
            currentSectorIndex = currentSectorIndex.coerceIn(0, SECTOR_COUNT),
            sectorDeltasSeconds = sectorDeltas.toList(),
            sectorSplits = splits,
            tireCorners = GhostTireThermalEvaluator.evaluate(lastTemps, lastWear),
            shiftBar = GhostShiftBarEvaluator.evaluate(
                rpm = lastRpm,
                maxRpm = lastMaxRpm,
                nowMillis = lastUpdatedAtMillis,
                redlineFraction = redlineFraction,
            ),
            shiftBarAnchor = GhostHudAnchor.TOP_BROW,
            cornerDeltaAnchor = GhostHudAnchor.CORNERS,
            centerVisionClear = true,
            updatedAtMillis = lastUpdatedAtMillis,
        )
        _state.value = snapshot
    }

    private fun buildSectorSplits(
        spline: GhostReferenceSpline?,
        progress: Float,
        elapsed: Float,
    ): List<GhostSectorSplit> {
        val hasReference = spline != null
        return (0 until SECTOR_COUNT).map { index ->
            val existing = completedSectors[index]
            if (existing != null) return@map existing

            val startProgress = if (index == 0) 0f else boundaries[index - 1]
            val endProgress = boundaries[index]
            val refSeconds = if (hasReference) spline!!.segmentSeconds(startProgress, endProgress) else null

            if (index == currentSectorIndex && currentSectorIndex < SECTOR_COUNT) {
                val liveSector = (elapsed - sectorStartElapsed).coerceAtLeast(0f)
                val partialProgress = progress.coerceIn(startProgress, endProgress)
                val refPartial = if (hasReference) {
                    spline!!.segmentSeconds(startProgress, partialProgress)
                } else {
                    null
                }
                val partialDelta = if (refPartial != null) liveSector - refPartial else null
                GhostSectorSplit(
                    index = index,
                    progressEnd = endProgress,
                    sectorSeconds = liveSector,
                    referenceSeconds = refSeconds,
                    deltaSeconds = partialDelta,
                    verdict = GhostSectorVerdict.NONE,
                    completed = false,
                )
            } else {
                GhostSectorSplit(
                    index = index,
                    progressEnd = endProgress,
                    sectorSeconds = null,
                    referenceSeconds = refSeconds,
                    deltaSeconds = null,
                    verdict = GhostSectorVerdict.NONE,
                    completed = false,
                )
            }
        }
    }

    // ── Sector logic ────────────────────────────────────────────────────────

    private fun completeSector(
        index: Int,
        progressEnd: Float,
        endElapsedSeconds: Float,
    ) {
        if (completedSectors[index] != null) return
        val startProgress = if (index == 0) 0f else boundaries[index - 1]
        val segment = (endElapsedSeconds - sectorStartElapsed).coerceAtLeast(0f)
        val base = reference?.segmentSeconds(startProgress, progressEnd)
        val priorBest = sessionBestSectorSeconds[index]
        val tolerance = SECTOR_TOLERANCE_SECONDS

        val verdict = when {
            priorBest == null -> GhostSectorVerdict.PURPLE
            segment < priorBest - tolerance -> GhostSectorVerdict.PURPLE
            base != null && segment <= base + tolerance -> GhostSectorVerdict.GREEN
            segment <= priorBest + tolerance -> GhostSectorVerdict.GREEN
            else -> GhostSectorVerdict.AMBER
        }
        val delta = if (base != null) segment - base else 0f
        sectorDeltas[index] = delta
        completedSectors[index] = GhostSectorSplit(
            index = index,
            progressEnd = progressEnd,
            sectorSeconds = segment,
            referenceSeconds = base,
            deltaSeconds = if (base != null) delta else null,
            verdict = verdict,
            completed = true,
        )
        if (priorBest == null || segment < priorBest) {
            sessionBestSectorSeconds[index] = segment
        }
    }

    private fun finalizeSectorOnWrap() {
        if (currentSectorIndex < SECTOR_COUNT && completedSectors[currentSectorIndex] == null) {
            completeSector(
                index = currentSectorIndex,
                progressEnd = boundaries[currentSectorIndex],
                endElapsedSeconds = lastElapsedSeconds,
            )
        }
    }

    private fun seedSessionBestFromReference(spline: GhostReferenceSpline?) {
        sessionBestSectorSeconds.fill(null)
        if (spline == null) return
        for (index in 0 until SECTOR_COUNT) {
            val start = if (index == 0) 0f else boundaries[index - 1]
            val end = boundaries[index]
            sessionBestSectorSeconds[index] = spline.segmentSeconds(start, end)
        }
    }

    private fun resetLapState() {
        lapNumber = 1
        currentSectorIndex = 0
        sectorStartElapsed = 0f
        lastElapsedSeconds = 0f
        lastProgress = 0f
        hasPreviousUpdate = false
        completedSectors.fill(null)
        sectorDeltas.fill(0f)
    }

    companion object {
        val DEFAULT_SECTOR_BOUNDARIES: List<Float> = listOf(1f / 3f, 2f / 3f, 1f)
        const val SECTOR_COUNT: Int = 3
        const val WRAP_THRESHOLD: Float = 0.5f
        const val SECTOR_TOLERANCE_SECONDS: Float = 0.005f

        private fun normalizeBoundaries(input: List<Float>): FloatArray {
            if (input.size != SECTOR_COUNT) return DEFAULT_SECTOR_BOUNDARIES.toFloatArray()
            val result = FloatArray(SECTOR_COUNT)
            var previous = 0f
            for (index in 0 until SECTOR_COUNT - 1) {
                val value = input[index]
                if (!value.isFinite() || value <= previous || value >= 1f) {
                    return DEFAULT_SECTOR_BOUNDARIES.toFloatArray()
                }
                result[index] = value
                previous = value
            }
            val last = input[SECTOR_COUNT - 1]
            if (!last.isFinite() || last <= previous) return DEFAULT_SECTOR_BOUNDARIES.toFloatArray()
            result[SECTOR_COUNT - 1] = 1f
            return result
        }

        fun formatDeltaSeconds(deltaSeconds: Float): String {
            if (!deltaSeconds.isFinite()) return "0.000"
            val roundedMs = (deltaSeconds * 1000f).roundToInt()
            if (roundedMs == 0) return "0.000"
            val sign = if (roundedMs > 0) "+" else "-"
            val absMs = abs(roundedMs)
            return String.format(Locale.US, "%s%d.%03d", sign, absMs / 1000, absMs % 1000)
        }
    }
}
