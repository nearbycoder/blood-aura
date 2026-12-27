package com.bloodaura.core.perf

import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.serialization.Serializable

/**
 * Pacing action recommended by [ZeroAllocFramePacer] for the next frame.
 *
 * The pacer mutates its active refresh tier and resolution scale internally
 * when it emits a tier/effects action, so callers can apply [HOLD] as a no-op
 * and honour the returned action on the render side.
 */
@Serializable
enum class FramePacingAction {
    /** Frame times are healthy and inside the dynamic headroom envelope. */
    HOLD,

    /** Sustained misses: lower dynamic resolution / shed render effects. */
    REDUCE_EFFECTS,

    /** Sustained misses at the deadline: step down the refresh tier (120 -> 90 -> 72). */
    STEP_DOWN_HZ,

    /** Long healthy window with headroom for the next tier: step up (72 -> 90 -> 120). */
    STEP_UP_HZ,

    /** Pacing has stabilised after a miss/vsync disturbance: restore resolution and re-lock vsync. */
    RECOVER_VSYNC,
}

/**
 * Immutable telemetry snapshot emitted by [ZeroAllocFramePacer.snapshot].
 *
 * Snapshots are only built on demand (never from [ZeroAllocFramePacer.recordFrame]),
 * so the hot path remains allocation-free.
 */
@Serializable
data class FramePacingSnapshot(
    val targetHz: Int,
    val targetBudgetNanos: Long,
    val headroomMarginNanos: Long,
    val effectiveDeadlineNanos: Long,
    val sampleCount: Int,
    val capacity: Int,
    val p50Nanos: Long,
    val p95Nanos: Long,
    val p99Nanos: Long,
    val maxFrameNanos: Long,
    val lastFrameNanos: Long,
    val lastCpuNanos: Long,
    val lastGpuNanos: Long,
    val lastWasmNanos: Long,
    val lastVsyncNanos: Long,
    val missedDeadlines: Long,
    val consecutiveMissedDeadlines: Int,
    val missedDeadlineRate: Float,
    val totalFrames: Long,
    val resolutionScale: Float,
    val recommendedResolutionScale: Float,
    val recommendedRefreshHz: Int,
    val action: FramePacingAction,
)

/**
 * Allocation-free frame pacer for XREAL Aura's 72 Hz / 90 Hz / 120 Hz dual
 * Sony Micro-OLED pipeline.
 *
 * [recordFrame] stores per-frame CPU + GPU + WASM work in a fixed primitive
 * [LongArray] ring (default [DEFAULT_CAPACITY] = 128 frames), updates EWMA
 * jitter for a dynamically sized headroom margin, tracks consecutive missed
 * deadlines and returns a [FramePacingAction]. No arrays, collections, boxed
 * values, lambdas or strings are allocated on the recording path.
 *
 * Percentiles (p50 / p95 / p99) are computed by copying the live ring window
 * into a reusable scratch [LongArray] and sorting it with primitive
 * `Arrays.sort`; no `List<Long>` is ever created.
 *
 * Hysteresis rules:
 *  - [effectReduceThreshold] consecutive missed deadlines reduce resolution.
 *  - [stepDownThreshold] consecutive missed deadlines step down one tier.
 *  - [recoveryThreshold] consecutive healthy frames restore one degradation
 *    step and emit [FramePacingAction.RECOVER_VSYNC].
 *  - [stepUpThreshold] consecutive healthy frames are required before a tier
 *    step-up, and p95 frame time must fit the higher tier's effective
 *    deadline, preventing 90 Hz <-> 120 Hz oscillation.
 *
 * @param targetHz initial refresh tier (72, 90 or 120).
 * @param capacity ring buffer capacity in frames.
 * @param effectReduceThreshold consecutive misses before [FramePacingAction.REDUCE_EFFECTS].
 * @param stepDownThreshold consecutive misses before [FramePacingAction.STEP_DOWN_HZ].
 * @param recoveryThreshold consecutive healthy frames before [FramePacingAction.RECOVER_VSYNC].
 * @param stepUpThreshold consecutive healthy frames before [FramePacingAction.STEP_UP_HZ].
 * @param baseHeadroomRatio base fraction of the budget reserved as headroom.
 * @param minHeadroomRatio lower clamp for the dynamic headroom margin.
 * @param maxHeadroomRatio upper clamp for the dynamic headroom margin.
 * @param minResolutionScale floor for the dynamic resolution recommendation.
 * @param resolutionScaleStep resolution change per [FramePacingAction.REDUCE_EFFECTS] / recovery step.
 */
class ZeroAllocFramePacer @JvmOverloads constructor(
    targetHz: Int = DEFAULT_TARGET_HZ,
    val capacity: Int = DEFAULT_CAPACITY,
    val effectReduceThreshold: Int = DEFAULT_EFFECT_REDUCE_THRESHOLD,
    val stepDownThreshold: Int = DEFAULT_STEP_DOWN_THRESHOLD,
    val recoveryThreshold: Int = DEFAULT_RECOVERY_THRESHOLD,
    val stepUpThreshold: Int = DEFAULT_STEP_UP_THRESHOLD,
    val baseHeadroomRatio: Float = DEFAULT_BASE_HEADROOM_RATIO,
    val minHeadroomRatio: Float = DEFAULT_MIN_HEADROOM_RATIO,
    val maxHeadroomRatio: Float = DEFAULT_MAX_HEADROOM_RATIO,
    val minResolutionScale: Float = DEFAULT_MIN_RESOLUTION_SCALE,
    val resolutionScaleStep: Float = DEFAULT_RESOLUTION_SCALE_STEP,
) {
    init {
        require(targetHz > 0) { "targetHz must be > 0" }
        require(capacity > 0) { "capacity must be > 0" }
        require(effectReduceThreshold > 0) { "effectReduceThreshold must be > 0" }
        require(stepDownThreshold > 0) { "stepDownThreshold must be > 0" }
        require(effectReduceThreshold <= stepDownThreshold) {
            "effectReduceThreshold must be <= stepDownThreshold"
        }
        require(recoveryThreshold > 0) { "recoveryThreshold must be > 0" }
        require(stepUpThreshold > 0) { "stepUpThreshold must be > 0" }
        require(baseHeadroomRatio > 0f && baseHeadroomRatio < 1f) {
            "baseHeadroomRatio must be in (0, 1)"
        }
        require(minHeadroomRatio > 0f && minHeadroomRatio <= baseHeadroomRatio) {
            "minHeadroomRatio must be in (0, baseHeadroomRatio]"
        }
        require(maxHeadroomRatio >= baseHeadroomRatio && maxHeadroomRatio < 1f) {
            "maxHeadroomRatio must be in [baseHeadroomRatio, 1)"
        }
        require(minResolutionScale > 0f && minResolutionScale <= 1f) {
            "minResolutionScale must be in (0, 1]"
        }
        require(resolutionScaleStep > 0f && resolutionScaleStep <= 1f) {
            "resolutionScaleStep must be in (0, 1]"
        }
    }

    private val initialTargetHz: Int = targetHz

    /** Active refresh tier; changes automatically on step-down / step-up actions. */
    var targetHz: Int = targetHz
        private set

    /** Exact target frame budget for [targetHz] in nanoseconds. */
    val frameBudgetNanos: Long
        get() = budgetNanosForHz(targetHz)

    /**
     * Dynamic headroom margin in nanoseconds, derived from the base ratio plus
     * an EWMA of frame-time deviation (2x jitter allowance), clamped to
     * [minHeadroomRatio]..[maxHeadroomRatio] of the active budget.
     */
    var headroomMarginNanos: Long = 0L
        private set

    /** Deadline actually enforced for miss detection: budget minus dynamic margin. */
    val effectiveDeadlineNanos: Long
        get() = frameBudgetNanos - headroomMarginNanos

    /** Ring buffer capacity in frames (fixed after construction). */
    val ringCapacity: Int get() = capacity

    /** Number of live samples in the ring (at most [capacity]). */
    var sampleCount: Int = 0
        private set

    /** Total frames recorded since construction or the last [reset]. */
    var totalFrames: Long = 0L
        private set

    /** Cumulative frames that missed the effective deadline (or vsync tolerance). */
    var missedDeadlines: Long = 0L
        private set

    /** Consecutive frames that missed the effective deadline; resets on a healthy frame. */
    var consecutiveMissedDeadlines: Int = 0
        private set

    /** Most recent pacing action returned by [recordFrame]. */
    var lastAction: FramePacingAction = FramePacingAction.HOLD
        private set

    /** Current dynamic resolution recommendation (1.0 = full resolution). */
    var resolutionScale: Float = 1f
        private set

    /** Alias for [resolutionScale]. */
    val recommendedResolutionScale: Float get() = resolutionScale

    /** Recommended refresh tier; mirrors [targetHz] as the pacer applies tier steps itself. */
    val recommendedRefreshHz: Int get() = targetHz

    var lastFrameNanos: Long = 0L
        private set
    var lastCpuNanos: Long = 0L
        private set
    var lastGpuNanos: Long = 0L
        private set
    var lastWasmNanos: Long = 0L
        private set
    var lastVsyncNanos: Long = 0L
        private set

    // ── Primitive fixed storage (zero allocation on the hot path) ────────────

    private val ring = LongArray(capacity)

    /** Reused for percentile sorts; never exposed. */
    private val scratch = LongArray(capacity)

    private var writeIndex: Int = 0
    private var healthyStreak: Int = 0
    private var vsyncDisturbed: Boolean = false
    private var hasEwmaSample: Boolean = false
    private var ewmaFrameNanos: Double = 0.0
    private var ewmaAbsDeviationNanos: Double = 0.0

    init {
        headroomMarginNanos = computeHeadroomNanos(targetHz)
    }

    // ── Hot path ────────────────────────────────────────────────────────────

    /**
     * Records one completed frame and returns the pacing action to apply.
     *
     * [cpuNanos], [gpuNanos] and [wasmNanos] are the per-frame stage costs; the
     * frame work time is their sum. [vsyncNanos] is the observed vblank interval
     * (or 0 when unavailable) and is only used to detect missed vsync windows.
     *
     * Negative inputs are clamped to 0. This method performs no heap
     * allocations.
     */
    fun recordFrame(
        cpuNanos: Long,
        gpuNanos: Long,
        wasmNanos: Long,
        vsyncNanos: Long,
    ): FramePacingAction {
        val cpu = if (cpuNanos < 0L) 0L else cpuNanos
        val gpu = if (gpuNanos < 0L) 0L else gpuNanos
        val wasm = if (wasmNanos < 0L) 0L else wasmNanos
        val vsync = if (vsyncNanos < 0L) 0L else vsyncNanos

        lastCpuNanos = cpu
        lastGpuNanos = gpu
        lastWasmNanos = wasm
        lastVsyncNanos = vsync

        val frameNanos = saturatingAdd(saturatingAdd(cpu, gpu), wasm)
        lastFrameNanos = frameNanos

        // Fixed ring write: overwrite oldest slot once full.
        ring[writeIndex] = frameNanos
        writeIndex += 1
        if (writeIndex == capacity) writeIndex = 0
        if (sampleCount < capacity) sampleCount += 1
        totalFrames += 1L

        val budget = frameBudgetNanos
        val vsyncTolerance = budget / 50L + 250_000L
        val vsyncMissed = vsync > 0L && vsync > budget + vsyncTolerance
        val missed = frameNanos > effectiveDeadlineNanos || vsyncMissed

        if (missed) {
            missedDeadlines += 1L
            consecutiveMissedDeadlines += 1
            healthyStreak = 0
            vsyncDisturbed = true
        } else {
            consecutiveMissedDeadlines = 0
            if (healthyStreak < Int.MAX_VALUE) healthyStreak += 1
        }

        updateJitterEwma(frameNanos)
        headroomMarginNanos = computeHeadroomNanos(targetHz)

        val action = decideAction(missed)
        lastAction = action
        return action
    }

    private fun decideAction(missed: Boolean): FramePacingAction {
        if (missed) {
            val lowerHz = nextLowerHz(targetHz)
            if (consecutiveMissedDeadlines >= stepDownThreshold && lowerHz != targetHz) {
                targetHz = lowerHz
                // Jitter from the old tier must not tighten the new tier's budget.
                resetJitterEwma()
                headroomMarginNanos = computeHeadroomNanos(targetHz)
                consecutiveMissedDeadlines = 0
                healthyStreak = 0
                return FramePacingAction.STEP_DOWN_HZ
            }

            if (consecutiveMissedDeadlines >= effectReduceThreshold &&
                resolutionScale > minResolutionScale + 1e-4f &&
                consecutiveMissedDeadlines % effectReduceThreshold == 0
            ) {
                val nextScale = resolutionScale - resolutionScaleStep
                resolutionScale = if (nextScale < minResolutionScale) {
                    minResolutionScale
                } else {
                    nextScale
                }
                return FramePacingAction.REDUCE_EFFECTS
            }
            return FramePacingAction.HOLD
        }

        // Healthy frame: recover degraded state after a stable streak.
        if (healthyStreak >= recoveryThreshold && (resolutionScale < 1f || vsyncDisturbed)) {
            if (resolutionScale < 1f) {
                val nextScale = resolutionScale + resolutionScaleStep
                resolutionScale = if (nextScale >= 1f - 1e-4f) 1f else nextScale
            }
            vsyncDisturbed = false
            healthyStreak = 0
            return FramePacingAction.RECOVER_VSYNC
        }

        // Step up only with a full healthy window and p95 that fits the higher tier.
        if (healthyStreak >= stepUpThreshold && resolutionScale >= 1f - 1e-4f) {
            val higherHz = nextHigherHz(targetHz)
            if (higherHz != targetHz) {
                val higherDeadline = budgetNanosForHz(higherHz) - computeHeadroomNanos(higherHz)
                val p95 = percentileNanosInternal(95.0)
                if (p95 <= higherDeadline) {
                    targetHz = higherHz
                    resetJitterEwma()
                    headroomMarginNanos = computeHeadroomNanos(targetHz)
                    healthyStreak = 0
                    consecutiveMissedDeadlines = 0
                    return FramePacingAction.STEP_UP_HZ
                }
            }
        }

        return FramePacingAction.HOLD
    }

    private fun resetJitterEwma() {
        hasEwmaSample = false
        ewmaFrameNanos = 0.0
        ewmaAbsDeviationNanos = 0.0
    }

    private fun updateJitterEwma(frameNanos: Long) {
        val sample = frameNanos.toDouble()
        if (!hasEwmaSample) {
            ewmaFrameNanos = sample
            ewmaAbsDeviationNanos = 0.0
            hasEwmaSample = true
            return
        }
        val deviation = abs(sample - ewmaFrameNanos)
        ewmaAbsDeviationNanos += EWMA_ALPHA * (deviation - ewmaAbsDeviationNanos)
        ewmaFrameNanos += EWMA_ALPHA * (sample - ewmaFrameNanos)
    }

    private fun computeHeadroomNanos(hz: Int): Long {
        val budget = budgetNanosForHz(hz).toDouble()
        val raw = budget * baseHeadroomRatio.toDouble() + 2.0 * ewmaAbsDeviationNanos
        val minMargin = budget * minHeadroomRatio.toDouble()
        val maxMargin = budget * maxHeadroomRatio.toDouble()
        val clamped = when {
            raw < minMargin -> minMargin
            raw > maxMargin -> maxMargin
            else -> raw
        }
        return Math.round(clamped)
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        if (b > 0L && a > Long.MAX_VALUE - b) return Long.MAX_VALUE
        if (b < 0L && a < Long.MIN_VALUE - b) return Long.MIN_VALUE
        return a + b
    }

    // ── Percentile statistics (reusable scratch array, no boxing) ───────────

    /** Copies the live ring window into [scratch] and sorts it ascending. */
    private fun sortScratch(): Int {
        val n = sampleCount
        if (n == 0) return 0
        // Until full, valid slots are 0..sampleCount-1; when full, all slots are valid.
        var i = 0
        while (i < n) {
            scratch[i] = ring[i]
            i += 1
        }
        Arrays.sort(scratch, 0, n)
        return n
    }

    private fun percentileFromSorted(n: Int, percentile: Double): Long {
        if (n <= 0) return 0L
        if (percentile <= 0.0) return scratch[0]
        if (percentile >= 100.0) return scratch[n - 1]
        var rank = ceil(percentile * 0.01 * n.toDouble()).toInt()
        if (rank < 1) rank = 1
        if (rank > n) rank = n
        return scratch[rank - 1]
    }

    private fun percentileNanosInternal(percentile: Double): Long {
        val n = sortScratch()
        return percentileFromSorted(n, percentile)
    }

    /** Nearest-rank percentile of the live ring window; `0` when empty. */
    fun percentileNanos(percentile: Double): Long = percentileNanosInternal(percentile)

    val p50Nanos: Long get() = percentileNanosInternal(50.0)
    val p95Nanos: Long get() = percentileNanosInternal(95.0)
    val p99Nanos: Long get() = percentileNanosInternal(99.0)

    // ── Snapshots and lifecycle ─────────────────────────────────────────────

    /** Builds an immutable snapshot; allocates one data object per call. */
    fun snapshot(): FramePacingSnapshot {
        val n = sortScratch()
        val p50 = percentileFromSorted(n, 50.0)
        val p95 = percentileFromSorted(n, 95.0)
        val p99 = percentileFromSorted(n, 99.0)
        var maxFrame = 0L
        var i = 0
        while (i < n) {
            val value = ring[i]
            if (value > maxFrame) maxFrame = value
            i += 1
        }
        val rate = if (totalFrames == 0L) {
            0f
        } else {
            missedDeadlines.toFloat() / totalFrames.toFloat()
        }
        return FramePacingSnapshot(
            targetHz = targetHz,
            targetBudgetNanos = frameBudgetNanos,
            headroomMarginNanos = headroomMarginNanos,
            effectiveDeadlineNanos = effectiveDeadlineNanos,
            sampleCount = sampleCount,
            capacity = capacity,
            p50Nanos = p50,
            p95Nanos = p95,
            p99Nanos = p99,
            maxFrameNanos = maxFrame,
            lastFrameNanos = lastFrameNanos,
            lastCpuNanos = lastCpuNanos,
            lastGpuNanos = lastGpuNanos,
            lastWasmNanos = lastWasmNanos,
            lastVsyncNanos = lastVsyncNanos,
            missedDeadlines = missedDeadlines,
            consecutiveMissedDeadlines = consecutiveMissedDeadlines,
            missedDeadlineRate = rate,
            totalFrames = totalFrames,
            resolutionScale = resolutionScale,
            recommendedResolutionScale = resolutionScale,
            recommendedRefreshHz = targetHz,
            action = lastAction,
        )
    }

    /** Clears telemetry and returns the pacer to its initial configuration. */
    fun reset() {
        Arrays.fill(ring, 0L)
        Arrays.fill(scratch, 0L)
        writeIndex = 0
        sampleCount = 0
        totalFrames = 0L
        missedDeadlines = 0L
        consecutiveMissedDeadlines = 0
        healthyStreak = 0
        vsyncDisturbed = false
        resetJitterEwma()
        targetHz = initialTargetHz
        resolutionScale = 1f
        lastAction = FramePacingAction.HOLD
        lastFrameNanos = 0L
        lastCpuNanos = 0L
        lastGpuNanos = 0L
        lastWasmNanos = 0L
        lastVsyncNanos = 0L
        headroomMarginNanos = computeHeadroomNanos(targetHz)
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 128
        const val DEFAULT_TARGET_HZ: Int = 120
        const val HZ_72: Int = 72
        const val HZ_90: Int = 90
        const val HZ_120: Int = 120

        /** Exact frame budgets for the Aura Micro-OLED refresh ladder. */
        const val BUDGET_120HZ_NANOS: Long = 8_333_333L
        const val BUDGET_90HZ_NANOS: Long = 11_111_111L
        const val BUDGET_72HZ_NANOS: Long = 13_888_889L

        const val DEFAULT_EFFECT_REDUCE_THRESHOLD: Int = 3
        const val DEFAULT_STEP_DOWN_THRESHOLD: Int = 8
        const val DEFAULT_RECOVERY_THRESHOLD: Int = 30
        const val DEFAULT_STEP_UP_THRESHOLD: Int = 90

        const val DEFAULT_BASE_HEADROOM_RATIO: Float = 0.08f
        const val DEFAULT_MIN_HEADROOM_RATIO: Float = 0.03f
        const val DEFAULT_MAX_HEADROOM_RATIO: Float = 0.25f
        const val DEFAULT_MIN_RESOLUTION_SCALE: Float = 0.5f
        const val DEFAULT_RESOLUTION_SCALE_STEP: Float = 0.1f

        private const val EWMA_ALPHA: Double = 0.1

        /** Exact nanosecond budget for 72 / 90 / 120 Hz; generic fallback otherwise. */
        @JvmStatic
        fun budgetNanosForHz(hz: Int): Long {
            require(hz > 0) { "hz must be > 0" }
            return when (hz) {
                HZ_120 -> BUDGET_120HZ_NANOS
                HZ_90 -> BUDGET_90HZ_NANOS
                HZ_72 -> BUDGET_72HZ_NANOS
                else -> Math.round(1_000_000_000.0 / hz)
            }
        }

        /** Next lower tier on the 120 -> 90 -> 72 Hz ladder, or [hz] at the floor. */
        @JvmStatic
        fun nextLowerHz(hz: Int): Int = when {
            hz > HZ_120 -> HZ_120
            hz > HZ_90 -> HZ_90
            hz > HZ_72 -> HZ_72
            else -> hz
        }

        /** Next higher tier on the 72 -> 90 -> 120 Hz ladder, or [hz] at the ceiling. */
        @JvmStatic
        fun nextHigherHz(hz: Int): Int = when {
            hz < HZ_72 -> HZ_72
            hz < HZ_90 -> HZ_90
            hz < HZ_120 -> HZ_120
            else -> hz
        }
    }
}
