package com.bloodaura.bloodxr.telemetry

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Refresh-rate ladder supported by XREAL Aura's dual 1920x1200 micro-OLED panels. */
enum class BloodXrRefreshTier(val hz: Int) {
    HZ_120(120),
    HZ_90(90),
    HZ_72(72);

    /** Next lower tier in the 120 -> 90 -> 72 auto-step ladder. */
    fun nextLower(): BloodXrRefreshTier = when (this) {
        HZ_120 -> HZ_90
        HZ_90 -> HZ_72
        HZ_72 -> HZ_72
    }

    companion object {
        val supportedHz: List<Int> = entries.map { it.hz }

        fun fromHz(hz: Int): BloodXrRefreshTier? = entries.firstOrNull { it.hz == hz }

        /** Closest supported refresh tier for a raw display rate. */
        fun nearest(hz: Int): BloodXrRefreshTier =
            entries.minByOrNull { abs(it.hz - hz) } ?: HZ_90
    }
}

/** Thermal pressure tiers and the refresh rate each one recommends on Aura. */
enum class ThermalTier(val recommendedRefresh: BloodXrRefreshTier) {
    NOMINAL(BloodXrRefreshTier.HZ_120),
    WARM(BloodXrRefreshTier.HZ_90),
    HOT(BloodXrRefreshTier.HZ_72);

    val recommendedHz: Int get() = recommendedRefresh.hz
}

/** Bit flags describing active Blood XR pacing, latency, allocation and thermal warnings. */
object BloodXrWarningFlags {
    const val NONE: Int = 0
    const val P95_OVER_BUDGET: Int = 1 shl 0
    const val P99_OVER_BUDGET: Int = 1 shl 1
    const val X1S_LATENCY_EXCEEDED: Int = 1 shl 2
    const val THERMAL_WARNING: Int = 1 shl 3
    const val THERMAL_THROTTLING: Int = 1 shl 4
    const val SUSTAINED_OVER_BUDGET: Int = 1 shl 5
    const val NON_ZERO_ALLOC_FRAME: Int = 1 shl 6
}

/** Immutable profiler tuning; all thresholds are conservative XREAL Aura defaults. */
data class BloodXrProfilerConfig(
    val windowSize: Int = BloodXrProfiler.DEFAULT_WINDOW_SIZE,
    val targetRefreshHz: Int = 120,
    val autoStepDown: Boolean = true,
    val overBudgetStepFrames: Int = BloodXrProfiler.DEFAULT_OVER_BUDGET_STEP_FRAMES,
    val stepCooldownFrames: Int = BloodXrProfiler.DEFAULT_STEP_COOLDOWN_FRAMES,
    val thermalWarmC: Float = BloodXrProfiler.THERMAL_WARM_C,
    val thermalHotC: Float = BloodXrProfiler.THERMAL_HOT_C,
    val x1sLatencyBudgetMs: Float = BloodXrProfiler.X1S_LATENCY_BUDGET_MS,
    val p95BudgetFraction: Float = 0.95f,
    val p99BudgetFraction: Float = 1.0f,
) {
    init {
        require(windowSize > 0) { "windowSize must be positive" }
        require(BloodXrRefreshTier.fromHz(targetRefreshHz) != null) {
            "targetRefreshHz must be one of ${BloodXrRefreshTier.supportedHz}"
        }
        require(overBudgetStepFrames > 0) { "overBudgetStepFrames must be positive" }
        require(stepCooldownFrames >= 0) { "stepCooldownFrames must not be negative" }
        require(thermalWarmC.isFinite() && thermalHotC.isFinite() && thermalWarmC < thermalHotC) {
            "thermal thresholds must be finite with thermalWarmC < thermalHotC"
        }
        require(x1sLatencyBudgetMs.isFinite() && x1sLatencyBudgetMs > 0f) {
            "x1sLatencyBudgetMs must be finite and positive"
        }
        require(p95BudgetFraction.isFinite() && p95BudgetFraction > 0f) {
            "p95BudgetFraction must be finite and positive"
        }
        require(p99BudgetFraction.isFinite() && p99BudgetFraction > 0f) {
            "p99BudgetFraction must be finite and positive"
        }
    }
}

/** Snapshot returned by [BloodXrProfiler.snapshot]; safe for HUD/telemetry use. */
data class BloodXrProfilerSnapshot(
    val targetRefreshHz: Int,
    val recommendedRefreshHz: Int,
    val frameBudgetMs: Float,
    val totalFrames: Long,
    val windowSamples: Int,
    val frameLastMs: Float,
    val frameP50Ms: Float,
    val frameP95Ms: Float,
    val frameP99Ms: Float,
    val frameMinMs: Float,
    val frameMaxMs: Float,
    val frameAvgMs: Float,
    val p95Utilization: Float,
    val p99Utilization: Float,
    val p95OverBudget: Boolean,
    val p99OverBudget: Boolean,
    val missedFrameCount: Long,
    val missedFrameRatio: Float,
    val consecutiveOverBudgetFrames: Int,
    val drawsAvg: Float,
    val drawsMax: Int,
    val drawsLast: Int,
    val instancesAvg: Float,
    val instancesMax: Int,
    val instancesLast: Int,
    val trianglesAvg: Float,
    val trianglesLast: Int,
    val zeroAllocFrameCount: Long,
    val allocatedFrameCount: Long,
    val totalAllocatedBytes: Long,
    val maxAllocatedBytes: Long,
    val zeroAllocRatio: Float,
    val zeroAllocVerified: Boolean,
    val x1sMotionToPhotonP50Ms: Float,
    val x1sMotionToPhotonP95Ms: Float,
    val x1sMotionToPhotonMaxMs: Float,
    val x1sLatencyBudgetMs: Float,
    val x1sLatencyExceeded: Boolean,
    val x1sExceededFrameCount: Long,
    val thermalTemperatureC: Float,
    val hasThermalReading: Boolean,
    val thermalTier: ThermalTier,
    val thermalWarning: Boolean,
    val thermalThrottling: Boolean,
    val autoStepCount: Int,
    val warningFlags: Int,
) {
    fun hasWarning(flag: Int): Boolean = (warningFlags and flag) != 0
}

/**
 * Frame-time, draw/instance, zero-allocation, X1S motion-to-photon and thermal
 * profiler for the Blood XR OpenXR render loop.
 *
 * [recordFrame] is allocation-free: it writes primitive values into fixed ring
 * buffers and never creates objects. Only [snapshot] allocates a report object,
 * so call it at telemetry cadence (e.g. once per 250 ms), not every frame.
 */
class BloodXrProfiler(
    val config: BloodXrProfilerConfig = BloodXrProfilerConfig(),
) {
    private val windowSize: Int = config.windowSize
    private val frameTimeWindow = DoubleArray(windowSize)
    private val x1sLatencyWindow = DoubleArray(windowSize)
    private val drawWindow = IntArray(windowSize)
    private val instanceWindow = IntArray(windowSize)
    private val triangleWindow = IntArray(windowSize)

    private var writeIndex: Int = 0
    private var windowCount: Int = 0

    private var currentTier: BloodXrRefreshTier =
        BloodXrRefreshTier.fromHz(config.targetRefreshHz) ?: BloodXrRefreshTier.HZ_90

    private var totalFrames: Long = 0L
    private var missedFrameCount: Long = 0L
    private var consecutiveOverBudgetFrames: Int = 0
    private var framesSinceStep: Int = config.stepCooldownFrames
    private var autoStepCount: Int = 0

    private var frameLastMs: Float = 0f
    private var drawsLast: Int = 0
    private var instancesLast: Int = 0
    private var trianglesLast: Int = 0

    private var zeroAllocFrameCount: Long = 0L
    private var allocatedFrameCount: Long = 0L
    private var totalAllocatedBytes: Long = 0L
    private var maxAllocatedBytes: Long = 0L

    private var x1sExceededFrameCount: Long = 0L
    private var hasThermalReading: Boolean = false
    private var thermalTemperatureC: Float = THERMAL_NOMINAL_C

    /** Current target refresh rate in Hz (120, 90 or 72). */
    val targetRefreshHz: Int get() = currentTier.hz

    /** Current target refresh tier. */
    val targetTier: BloodXrRefreshTier get() = currentTier

    /** Frame budget in milliseconds for the current target refresh rate. */
    val frameBudgetMs: Float get() = frameBudgetMsFor(currentTier.hz).toFloat()

    /**
     * Records one rendered frame. Returns true when this frame triggered an
     * automatic thermal/pacing step-down (e.g. 120 -> 90 Hz).
     *
     * @param allocatedBytes heap bytes allocated while producing this frame; 0 verifies zero-alloc.
     * @param temperatureC optional puck thermal reading; NaN means keep the previous reading.
     */
    @Synchronized
    fun recordFrame(
        frameTimeMs: Float,
        draws: Int,
        instances: Int,
        triangles: Int = 0,
        allocatedBytes: Long = 0L,
        x1sMotionToPhotonMs: Float = X1S_MOTION_TO_PHOTON_MS,
        temperatureC: Float = Float.NaN,
    ): Boolean {
        require(frameTimeMs.isFinite() && frameTimeMs > 0f) {
            "frameTimeMs must be finite and positive"
        }
        require(draws >= 0) { "draws must not be negative" }
        require(instances >= 0) { "instances must not be negative" }
        require(triangles >= 0) { "triangles must not be negative" }
        require(allocatedBytes >= 0L) { "allocatedBytes must not be negative" }
        require(x1sMotionToPhotonMs.isFinite() && x1sMotionToPhotonMs >= 0f) {
            "x1sMotionToPhotonMs must be finite and non-negative"
        }
        require(temperatureC.isNaN() || temperatureC.isFinite()) {
            "temperatureC must be finite or NaN"
        }

        if (temperatureC.isFinite()) {
            hasThermalReading = true
            thermalTemperatureC = temperatureC
        }

        val budgetMs = frameBudgetMsFor(currentTier.hz)
        val frameMsDouble = frameTimeMs.toDouble()
        frameTimeWindow[writeIndex] = frameMsDouble
        x1sLatencyWindow[writeIndex] = x1sMotionToPhotonMs.toDouble()
        drawWindow[writeIndex] = draws
        instanceWindow[writeIndex] = instances
        triangleWindow[writeIndex] = triangles
        writeIndex += 1
        if (writeIndex >= windowSize) {
            writeIndex = 0
        }
        if (windowCount < windowSize) {
            windowCount += 1
        }

        totalFrames += 1L
        frameLastMs = frameTimeMs
        drawsLast = draws
        instancesLast = instances
        trianglesLast = triangles

        if (frameMsDouble > budgetMs) {
            missedFrameCount += 1L
            if (consecutiveOverBudgetFrames < Int.MAX_VALUE) {
                consecutiveOverBudgetFrames += 1
            }
        } else {
            consecutiveOverBudgetFrames = 0
        }

        if (x1sMotionToPhotonMs > config.x1sLatencyBudgetMs) {
            x1sExceededFrameCount += 1L
        }

        if (allocatedBytes == 0L) {
            zeroAllocFrameCount += 1L
        } else {
            allocatedFrameCount += 1L
            totalAllocatedBytes += allocatedBytes
            if (allocatedBytes > maxAllocatedBytes) {
                maxAllocatedBytes = allocatedBytes
            }
        }

        if (framesSinceStep < Int.MAX_VALUE) {
            framesSinceStep += 1
        }

        return maybeAutoStepDown()
    }

    /** Updates the puck thermal reading without recording a frame. */
    @Synchronized
    fun updateThermalTemperature(celsius: Float): Boolean {
        require(celsius.isFinite()) { "thermal temperature must be finite" }
        hasThermalReading = true
        thermalTemperatureC = celsius
        return maybeAutoStepDown()
    }

    /** Manually selects a supported target refresh rate and resets the step soak timer. */
    @Synchronized
    fun setTargetRefreshHz(hz: Int) {
        val tier = requireNotNull(BloodXrRefreshTier.fromHz(hz)) {
            "refresh rate must be one of ${BloodXrRefreshTier.supportedHz}"
        }
        currentTier = tier
        consecutiveOverBudgetFrames = 0
        framesSinceStep = config.stepCooldownFrames
    }

    /** Clears all rolling windows, counters and thermal state back to the configured target. */
    @Synchronized
    fun reset() {
        frameTimeWindow.fill(0.0)
        x1sLatencyWindow.fill(0.0)
        drawWindow.fill(0)
        instanceWindow.fill(0)
        triangleWindow.fill(0)
        writeIndex = 0
        windowCount = 0
        currentTier = BloodXrRefreshTier.fromHz(config.targetRefreshHz) ?: BloodXrRefreshTier.HZ_90
        totalFrames = 0L
        missedFrameCount = 0L
        consecutiveOverBudgetFrames = 0
        framesSinceStep = config.stepCooldownFrames
        autoStepCount = 0
        frameLastMs = 0f
        drawsLast = 0
        instancesLast = 0
        trianglesLast = 0
        zeroAllocFrameCount = 0L
        allocatedFrameCount = 0L
        totalAllocatedBytes = 0L
        maxAllocatedBytes = 0L
        x1sExceededFrameCount = 0L
        hasThermalReading = false
        thermalTemperatureC = THERMAL_NOMINAL_C
    }

    /** Builds an immutable telemetry snapshot. Allocates one report object. */
    @Synchronized
    fun snapshot(): BloodXrProfilerSnapshot {
        val budgetMs = frameBudgetMsFor(currentTier.hz)
        val frameTimes = sortedWindow(frameTimeWindow)
        val x1sLatencies = sortedWindow(x1sLatencyWindow)

        val frameP50 = percentileFromSorted(frameTimes, 0.50)
        val frameP95 = percentileFromSorted(frameTimes, 0.95)
        val frameP99 = percentileFromSorted(frameTimes, 0.99)
        val frameMin = if (frameTimes.isNotEmpty()) frameTimes[0] else 0.0
        val frameMax = if (frameTimes.isNotEmpty()) frameTimes[frameTimes.size - 1] else 0.0
        val frameAvg = average(frameTimes)

        val x1sP50 = percentileFromSorted(x1sLatencies, 0.50)
        val x1sP95 = percentileFromSorted(x1sLatencies, 0.95)
        val x1sMax = if (x1sLatencies.isNotEmpty()) x1sLatencies[x1sLatencies.size - 1] else 0.0

        var drawsSum = 0L
        var drawsMax = 0
        var instancesSum = 0L
        var instancesMax = 0
        var trianglesSum = 0L
        val oldest = oldestIndex()
        for (offset in 0 until windowCount) {
            val index = (oldest + offset) % windowSize
            val frameDraws = drawWindow[index]
            val frameInstances = instanceWindow[index]
            val frameTriangles = triangleWindow[index]
            drawsSum += frameDraws
            instancesSum += frameInstances
            trianglesSum += frameTriangles
            if (frameDraws > drawsMax) drawsMax = frameDraws
            if (frameInstances > instancesMax) instancesMax = frameInstances
        }

        val p95Utilization = if (budgetMs > 0.0) frameP95 / budgetMs else 0.0
        val p99Utilization = if (budgetMs > 0.0) frameP99 / budgetMs else 0.0
        val hasSamples = windowCount > 0
        val p95OverBudget = hasSamples && frameP95 > budgetMs * config.p95BudgetFraction
        val p99OverBudget = hasSamples && frameP99 > budgetMs * config.p99BudgetFraction
        val x1sLatencyExceeded = hasSamples && x1sP95 > config.x1sLatencyBudgetMs.toDouble()
        val sustainedOverBudget =
            config.overBudgetStepFrames > 0 &&
                consecutiveOverBudgetFrames >= config.overBudgetStepFrames

        val thermalTier = thermalTierFor(thermalTemperatureC)
        val thermalWarning = hasThermalReading && thermalTier != ThermalTier.NOMINAL
        val thermalThrottling = hasThermalReading && thermalTier == ThermalTier.HOT

        val zeroAllocRatio = if (totalFrames > 0L) {
            zeroAllocFrameCount.toDouble().div(totalFrames.toDouble()).toFloat()
        } else {
            0f
        }
        val zeroAllocVerified = totalFrames > 0L && allocatedFrameCount == 0L

        val needsStepDown = currentTier != BloodXrRefreshTier.HZ_72 &&
            (thermalWarning || sustainedOverBudget)
        val recommendedRefreshHz =
            if (needsStepDown) currentTier.nextLower().hz else currentTier.hz

        var flags = BloodXrWarningFlags.NONE
        if (p95OverBudget) flags = flags or BloodXrWarningFlags.P95_OVER_BUDGET
        if (p99OverBudget) flags = flags or BloodXrWarningFlags.P99_OVER_BUDGET
        if (x1sLatencyExceeded) flags = flags or BloodXrWarningFlags.X1S_LATENCY_EXCEEDED
        if (thermalWarning) flags = flags or BloodXrWarningFlags.THERMAL_WARNING
        if (thermalThrottling) flags = flags or BloodXrWarningFlags.THERMAL_THROTTLING
        if (sustainedOverBudget) flags = flags or BloodXrWarningFlags.SUSTAINED_OVER_BUDGET
        if (allocatedFrameCount > 0L) flags = flags or BloodXrWarningFlags.NON_ZERO_ALLOC_FRAME

        return BloodXrProfilerSnapshot(
            targetRefreshHz = currentTier.hz,
            recommendedRefreshHz = recommendedRefreshHz,
            frameBudgetMs = budgetMs.toFloat(),
            totalFrames = totalFrames,
            windowSamples = windowCount,
            frameLastMs = frameLastMs,
            frameP50Ms = frameP50.toFloat(),
            frameP95Ms = frameP95.toFloat(),
            frameP99Ms = frameP99.toFloat(),
            frameMinMs = frameMin.toFloat(),
            frameMaxMs = frameMax.toFloat(),
            frameAvgMs = frameAvg.toFloat(),
            p95Utilization = p95Utilization.toFloat(),
            p99Utilization = p99Utilization.toFloat(),
            p95OverBudget = p95OverBudget,
            p99OverBudget = p99OverBudget,
            missedFrameCount = missedFrameCount,
            missedFrameRatio = if (totalFrames > 0L) {
                missedFrameCount.toDouble().div(totalFrames.toDouble()).toFloat()
            } else {
                0f
            },
            consecutiveOverBudgetFrames = consecutiveOverBudgetFrames,
            drawsAvg = if (windowCount > 0) {
                drawsSum.toDouble().div(windowCount.toDouble()).toFloat()
            } else {
                0f
            },
            drawsMax = drawsMax,
            drawsLast = drawsLast,
            instancesAvg = if (windowCount > 0) {
                instancesSum.toDouble().div(windowCount.toDouble()).toFloat()
            } else {
                0f
            },
            instancesMax = instancesMax,
            instancesLast = instancesLast,
            trianglesAvg = if (windowCount > 0) {
                trianglesSum.toDouble().div(windowCount.toDouble()).toFloat()
            } else {
                0f
            },
            trianglesLast = trianglesLast,
            zeroAllocFrameCount = zeroAllocFrameCount,
            allocatedFrameCount = allocatedFrameCount,
            totalAllocatedBytes = totalAllocatedBytes,
            maxAllocatedBytes = maxAllocatedBytes,
            zeroAllocRatio = zeroAllocRatio,
            zeroAllocVerified = zeroAllocVerified,
            x1sMotionToPhotonP50Ms = x1sP50.toFloat(),
            x1sMotionToPhotonP95Ms = x1sP95.toFloat(),
            x1sMotionToPhotonMaxMs = x1sMax.toFloat(),
            x1sLatencyBudgetMs = config.x1sLatencyBudgetMs,
            x1sLatencyExceeded = x1sLatencyExceeded,
            x1sExceededFrameCount = x1sExceededFrameCount,
            thermalTemperatureC = thermalTemperatureC,
            hasThermalReading = hasThermalReading,
            thermalTier = thermalTier,
            thermalWarning = thermalWarning,
            thermalThrottling = thermalThrottling,
            autoStepCount = autoStepCount,
            warningFlags = flags,
        )
    }

    /** Computes thermal tier from a puck temperature reading. */
    fun thermalTierFor(celsius: Float): ThermalTier = when {
        celsius >= config.thermalHotC -> ThermalTier.HOT
        celsius >= config.thermalWarmC -> ThermalTier.WARM
        else -> ThermalTier.NOMINAL
    }

    /** True when no frame in this profiling session has allocated heap bytes. */
    val isZeroAllocVerified: Boolean
        @Synchronized get() = totalFrames > 0L && allocatedFrameCount == 0L

    /** Number of auto-step events performed since construction/reset. */
    val autoStepDownCount: Int
        @Synchronized get() = autoStepCount

    @Synchronized
    private fun maybeAutoStepDown(): Boolean {
        if (!config.autoStepDown || currentTier == BloodXrRefreshTier.HZ_72) {
            return false
        }
        val thermalNeedsStep = hasThermalReading &&
            thermalTierFor(thermalTemperatureC) != ThermalTier.NOMINAL
        val pacingNeedsStep =
            config.overBudgetStepFrames > 0 &&
                consecutiveOverBudgetFrames >= config.overBudgetStepFrames
        if (!thermalNeedsStep && !pacingNeedsStep) {
            return false
        }
        if (framesSinceStep < config.stepCooldownFrames) {
            return false
        }
        currentTier = currentTier.nextLower()
        consecutiveOverBudgetFrames = 0
        framesSinceStep = 0
        autoStepCount += 1
        return true
    }

    private fun oldestIndex(): Int = if (windowCount < windowSize) 0 else writeIndex

    private fun sortedWindow(ring: DoubleArray): DoubleArray {
        val count = windowCount
        if (count == 0) {
            return DoubleArray(0)
        }
        val oldest = oldestIndex()
        val result = DoubleArray(count)
        for (offset in 0 until count) {
            result[offset] = ring[(oldest + offset) % windowSize]
        }
        result.sort()
        return result
    }

    private fun percentileFromSorted(sorted: DoubleArray, percentile: Double): Double {
        val count = sorted.size
        if (count == 0) {
            return 0.0
        }
        if (count == 1) {
            return sorted[0]
        }
        val clamped = percentile.coerceIn(0.0, 1.0)
        val rank = clamped * (count - 1)
        val lower = floor(rank).toInt().coerceIn(0, count - 1)
        val upper = ceil(rank).toInt().coerceIn(0, count - 1)
        val weight = rank - lower
        return sorted[lower] * (1.0 - weight) + sorted[upper] * weight
    }

    private fun average(sorted: DoubleArray): Double {
        if (sorted.isEmpty()) {
            return 0.0
        }
        var sum = 0.0
        for (value in sorted) {
            sum += value
        }
        return sum / sorted.size
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE: Int = 240
        const val DEFAULT_OVER_BUDGET_STEP_FRAMES: Int = 12
        const val DEFAULT_STEP_COOLDOWN_FRAMES: Int = 60

        /** XREAL X1S co-processor motion-to-photon latency. */
        const val X1S_MOTION_TO_PHOTON_MS: Float = 3.0f
        const val X1S_LATENCY_BUDGET_MS: Float = 3.5f

        /** Thermal thresholds for the actively cooled Snapdragon Reality Elite puck. */
        const val THERMAL_WARM_C: Float = 42.0f
        const val THERMAL_HOT_C: Float = 47.0f
        private const val THERMAL_NOMINAL_C: Float = 30.0f

        /** Frame budget in milliseconds for a refresh rate. */
        fun frameBudgetMsFor(refreshHz: Int): Double =
            if (refreshHz > 0) 1000.0 / refreshHz.toDouble() else 0.0

        /** Temperature-to-thermal-tier mapping using default Aura thresholds. */
        fun thermalTierForTemperature(
            celsius: Float,
            warmC: Float = THERMAL_WARM_C,
            hotC: Float = THERMAL_HOT_C,
        ): ThermalTier = when {
            celsius >= hotC -> ThermalTier.HOT
            celsius >= warmC -> ThermalTier.WARM
            else -> ThermalTier.NOMINAL
        }

        /** Next refresh rate recommendation in the 120 -> 90 -> 72 ladder. */
        fun recommendedRefreshHz(
            currentHz: Int,
            temperatureC: Float,
            sustainedOverBudget: Boolean,
            warmC: Float = THERMAL_WARM_C,
            hotC: Float = THERMAL_HOT_C,
        ): Int {
            val current = BloodXrRefreshTier.nearest(currentHz)
            val tier = thermalTierForTemperature(temperatureC, warmC, hotC)
            val thermalWantsStep = tier != ThermalTier.NOMINAL
            return if ((thermalWantsStep || sustainedOverBudget) && current != BloodXrRefreshTier.HZ_72) {
                current.nextLower().hz
            } else {
                current.hz
            }
        }
    }
}
