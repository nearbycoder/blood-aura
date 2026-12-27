package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Arrays
import kotlin.math.ceil
import kotlin.math.roundToInt

// ── Refresh-rate profiles ───────────────────────────────────────────────────

/**
 * Display refresh profiles supported by the XREAL Aura additive-optics HUD.
 * Each profile derives the per-frame budget used by the sparkline ring, the
 * dropped-frame counter and the p99 alert rule.
 */
@Serializable
enum class DevRefreshRate(val hz: Int, val label: String) {
    HZ_120(120, "120 Hz"),
    HZ_90(90, "90 Hz"),
    HZ_72(72, "72 Hz"),
    ;

    /** Target frame budget in milliseconds (1000 / hz). */
    val frameBudgetMs: Float get() = 1000f / hz

    companion object {
        /** Maps an integer refresh rate onto a supported profile, or null. */
        fun fromHz(hz: Int): DevRefreshRate? = entries.firstOrNull { it.hz == hz }
    }
}

// ── Frame-time ring + sparkline ─────────────────────────────────────────────

/**
 * Immutable summary of the rolling frame-time window. Produced by
 * [FrameTimeSparklineRing.stats] when the HUD publishes a snapshot.
 */
@Serializable
data class FrameTimeWindowStats(
    val sampleCount: Int = 0,
    val capacity: Int = FrameTimeSparklineRing.DEFAULT_CAPACITY,
    val targetHz: Int = DevRefreshRate.HZ_120.hz,
    val targetFrameBudgetMs: Float = 1000f / DevRefreshRate.HZ_120.hz,
    val fps: Float = 0f,
    val p50Ms: Float = 0f,
    val p95Ms: Float = 0f,
    val p99Ms: Float = 0f,
    /** Frames over the target budget inside the current ring window. */
    val droppedFrames: Int = 0,
    /** Lifetime frames over the target budget since the last ring reset. */
    val totalDroppedFrames: Long = 0L,
    val latestCpuMs: Float = 0f,
    val latestGpuMs: Float = 0f,
    val latestMtpMs: Float = 0f,
    val latestDrawCalls: Int = 0,
    val latestInstances: Int = 0,
    val latestTriangles: Int = 0,
    val averageFrameMs: Float = 0f,
    /** Oldest→newest normalized [0..1] frame-time sparkline. */
    val sparkline: List<Float> = emptyList(),
) {
    /** Fraction of the target frame budget consumed by p99. */
    val p99BudgetFraction: Float
        get() = if (targetFrameBudgetMs > 0f) p99Ms / targetFrameBudgetMs else 0f
}

/**
 * Preallocated 120-sample primitive ring for frame-time telemetry.
 *
 * Stores CPU frame ms, GPU frame ms, X1S motion-to-photon (MTP) latency ms,
 * draw calls, instances and triangles in flat primitive arrays. [record] never
 * allocates; stats and sparkline builders reuse a preallocated scratch array.
 *
 * Frame time for fps / percentiles / dropped frames is `max(cpuMs, gpuMs)`,
 * and a frame counts as dropped when that value is strictly greater than the
 * active refresh-rate budget.
 */
class FrameTimeSparklineRing(
    val targetHz: Int = DevRefreshRate.HZ_120.hz,
    val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(targetHz > 0) { "targetHz must be > 0; was $targetHz" }
        require(capacity > 0) { "capacity must be > 0; was $capacity" }
    }

    val targetFrameBudgetMs: Float = 1000f / targetHz

    private val cpuSamples = FloatArray(capacity)
    private val gpuSamples = FloatArray(capacity)
    private val mtpSamples = FloatArray(capacity)
    private val frameSamples = FloatArray(capacity)
    private val drawCallSamples = IntArray(capacity)
    private val instanceSamples = IntArray(capacity)
    private val triangleSamples = IntArray(capacity)
    private val scratch = FloatArray(capacity)

    private var writeIndex = 0
    private var sampleCountValue = 0
    private var totalDroppedFramesValue = 0L

    val sampleCount: Int
        @Synchronized get() = sampleCountValue

    val totalDroppedFrames: Long
        @Synchronized get() = totalDroppedFramesValue

    /**
     * Records one rendered frame. Rejects non-finite/negative timing values.
     * Negative counts are clamped to zero. Allocates nothing.
     */
    @Synchronized
    fun record(
        cpuMs: Float,
        gpuMs: Float,
        x1sMtpMs: Float,
        drawCalls: Int,
        instances: Int,
        triangles: Int,
    ): Boolean {
        if (!cpuMs.isFinite() || cpuMs < 0f) return false
        if (!gpuMs.isFinite() || gpuMs < 0f) return false
        if (!x1sMtpMs.isFinite() || x1sMtpMs < 0f) return false

        val frameMs = if (cpuMs >= gpuMs) cpuMs else gpuMs
        cpuSamples[writeIndex] = cpuMs
        gpuSamples[writeIndex] = gpuMs
        mtpSamples[writeIndex] = x1sMtpMs
        frameSamples[writeIndex] = frameMs
        drawCallSamples[writeIndex] = drawCalls.coerceAtLeast(0)
        instanceSamples[writeIndex] = instances.coerceAtLeast(0)
        triangleSamples[writeIndex] = triangles.coerceAtLeast(0)

        if (frameMs > targetFrameBudgetMs) {
            totalDroppedFramesValue++
        }
        writeIndex = (writeIndex + 1) % capacity
        if (sampleCountValue < capacity) sampleCountValue++
        return true
    }

    /** Clears the ring and lifetime dropped-frame counter. */
    @Synchronized
    fun reset() {
        cpuSamples.fill(0f)
        gpuSamples.fill(0f)
        mtpSamples.fill(0f)
        frameSamples.fill(0f)
        drawCallSamples.fill(0)
        instanceSamples.fill(0)
        triangleSamples.fill(0)
        scratch.fill(0f)
        writeIndex = 0
        sampleCountValue = 0
        totalDroppedFramesValue = 0L
    }

    /** Mean frame time over the active window, or 0 when empty. */
    @Synchronized
    fun averageFrameMs(): Float {
        val count = sampleCountValue
        if (count <= 0) return 0f
        var sum = 0f
        for (offset in 0 until count) {
            sum += frameSamples[indexForLocked(offset)]
        }
        return sum / count
    }

    /** Window FPS derived from the mean frame time, or 0 when empty/idle. */
    @Synchronized
    fun fps(): Float {
        val mean = averageFrameMs()
        return if (mean > 0.0001f) 1000f / mean else 0f
    }

    /**
     * Nearest-rank percentile for [fraction] in `[0..1]` over the active
     * frame-time window. Reuses the preallocated scratch buffer (no garbage).
     */
    @Synchronized
    fun percentile(fraction: Float): Float {
        val count = sampleCountValue
        if (count <= 0) return 0f
        val p = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        copySortedFrameSamplesLocked(count)
        val rank = ceil(p * count).toInt().coerceIn(1, count)
        return scratch[rank - 1]
    }

    /**
     * Fills [out] with the oldest→newest normalized [0..1] frame-time
     * sparkline. Full scale is twice the target frame budget, so an on-budget
     * frame plots at 0.5 and a 2x-budget frame clamps to 1.0. If [out] is
     * shorter than the window, the most recent samples are written.
     *
     * @return number of samples written into [out].
     */
    @Synchronized
    fun sparklineInto(out: FloatArray): Int {
        val count = sampleCountValue
        if (count <= 0 || out.isEmpty()) return 0
        val writeCount = minOf(out.size, count)
        val startOffset = count - writeCount
        val fullScaleMs = targetFrameBudgetMs * SPARKLINE_FULL_SCALE_BUDGET_MULTIPLIER
        for (i in 0 until writeCount) {
            val frameMs = frameSamples[indexForLocked(startOffset + i)]
            val normalized = if (fullScaleMs > 0f) frameMs / fullScaleMs else 0f
            out[i] = normalized.coerceIn(0f, 1f)
        }
        return writeCount
    }

    /** Convenience allocation on demand; not for the per-frame hot path. */
    @Synchronized
    fun sparkline(): FloatArray {
        val out = FloatArray(sampleCountValue)
        sparklineInto(out)
        return out
    }

    /** Builds an immutable window summary (allocates; call at publish cadence). */
    @Synchronized
    fun stats(): FrameTimeWindowStats {
        val count = sampleCountValue
        val capacityValue = capacity
        if (count <= 0) {
            return FrameTimeWindowStats(
                sampleCount = 0,
                capacity = capacityValue,
                targetHz = targetHz,
                targetFrameBudgetMs = targetFrameBudgetMs,
                totalDroppedFrames = totalDroppedFramesValue,
            )
        }

        val oldest = indexForLocked(0)
        val newest = indexForLocked(count - 1)
        var sum = 0f
        var dropped = 0
        for (offset in 0 until count) {
            val frameMs = frameSamples[indexForLocked(offset)]
            sum += frameMs
            if (frameMs > targetFrameBudgetMs) dropped++
        }
        val meanFrameMs = sum / count

        copySortedFrameSamplesLocked(count)
        val p50 = nearestRankLocked(0.50f, count)
        val p95 = nearestRankLocked(0.95f, count)
        val p99 = nearestRankLocked(0.99f, count)

        val sparklineValues = ArrayList<Float>(count)
        val fullScaleMs = targetFrameBudgetMs * SPARKLINE_FULL_SCALE_BUDGET_MULTIPLIER
        for (offset in 0 until count) {
            val frameMs = frameSamples[indexForLocked(offset)]
            val normalized = if (fullScaleMs > 0f) frameMs / fullScaleMs else 0f
            sparklineValues.add(normalized.coerceIn(0f, 1f))
        }

        return FrameTimeWindowStats(
            sampleCount = count,
            capacity = capacityValue,
            targetHz = targetHz,
            targetFrameBudgetMs = targetFrameBudgetMs,
            fps = if (meanFrameMs > 0.0001f) 1000f / meanFrameMs else 0f,
            p50Ms = p50,
            p95Ms = p95,
            p99Ms = p99,
            droppedFrames = dropped,
            totalDroppedFrames = totalDroppedFramesValue,
            latestCpuMs = cpuSamples[newest],
            latestGpuMs = gpuSamples[newest],
            latestMtpMs = mtpSamples[newest],
            latestDrawCalls = drawCallSamples[newest],
            latestInstances = instanceSamples[newest],
            latestTriangles = triangleSamples[newest],
            averageFrameMs = meanFrameMs,
            sparkline = sparklineValues,
        )
    }

    private fun indexForLocked(offset: Int): Int {
        val raw = writeIndex - sampleCountValue + offset
        return ((raw % capacity) + capacity) % capacity
    }

    private fun copySortedFrameSamplesLocked(count: Int) {
        for (offset in 0 until count) {
            scratch[offset] = frameSamples[indexForLocked(offset)]
        }
        Arrays.sort(scratch, 0, count)
    }

    private fun nearestRankLocked(fraction: Float, count: Int): Float {
        val rank = ceil(fraction * count).toInt().coerceIn(1, count)
        return scratch[rank - 1]
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 120
        const val SPARKLINE_FULL_SCALE_BUDGET_MULTIPLIER: Float = 2f
    }
}

// ── Memory & thermal heatmap tracking ───────────────────────────────────────

/** Thermal throttle tiers surfaced by the HUD. */
@Serializable
enum class ThermalThrottleTier(
    val wire: String,
    val label: String,
) {
    NOMINAL("nominal", "Nominal"),
    MODERATE("moderate", "Moderate"),
    ELEVATED("elevated", "Elevated"),
    CRITICAL("critical", "Critical"),
    ;

    companion object {
        const val MODERATE_CELSIUS: Float = 40f
        const val ELEVATED_CELSIUS: Float = 43f
        const val CRITICAL_CELSIUS: Float = 46f

        /** Classifies a SoC temperature reading into a throttle tier. */
        fun fromTemperature(celsius: Float): ThermalThrottleTier = when {
            !celsius.isFinite() || celsius < MODERATE_CELSIUS -> NOMINAL
            celsius < ELEVATED_CELSIUS -> MODERATE
            celsius < CRITICAL_CELSIUS -> ELEVATED
            else -> CRITICAL
        }
    }
}

/** Immutable memory + thermal snapshot emitted with a HUD state publish. */
@Serializable
data class MemoryThermalSnapshot(
    val jvmHeapMb: Float = 0f,
    val nativeHeapMb: Float = 0f,
    val wasmLinearMemoryPages: Int = 0,
    val wasmBaselinePages: Int = 0,
    val wasmGrowthPages: Int = 0,
    val wasmPagesGrewAfterWarmup: Boolean = false,
    val warmupComplete: Boolean = false,
    val warmupSamples: Int = 0,
    val puckRamUsedMb: Float = 0f,
    val puckRamCeilingGb: Int = MemoryThermalTracker.DEFAULT_PUCK_RAM_CEILING_GB,
    val puckRamCeilingMb: Float = 16f * 1024f,
    val puckRamUsageFraction: Float = 0f,
    val socTemperatureC: Float = 0f,
    val batteryDrawMw: Float = 0f,
    val thermalTier: ThermalThrottleTier = ThermalThrottleTier.NOMINAL,
    val thermalLoadFraction: Float = 0f,
)

/**
 * Tracks JVM/native heap MB, WASM linear-memory pages, Compute Puck RAM usage
 * against a 12 GB or 16 GB ceiling, SoC temperature, battery draw and the
 * derived thermal heatmap fraction.
 *
 * Values are supplied by the platform layer rather than JVM management MXBeans
 * so this stays unit-testable on the JVM and safe in Android CI.
 */
class MemoryThermalTracker(
    val puckRamCeilingGb: Int = DEFAULT_PUCK_RAM_CEILING_GB,
    val warmupFrames: Int = DEFAULT_WARMUP_FRAMES,
) {
    init {
        require(puckRamCeilingGb == 12 || puckRamCeilingGb == 16) {
            "puckRamCeilingGb must be 12 or 16; was $puckRamCeilingGb"
        }
        require(warmupFrames >= 0) { "warmupFrames must be >= 0; was $warmupFrames" }
    }

    private var jvmHeapMbValue = 0f
    private var nativeHeapMbValue = 0f
    private var wasmPagesValue = 0
    private var wasmBaselinePagesValue = 0
    private var warmupCompleteValue = false
    private var recordedSampleCount = 0
    private var puckRamUsedMbValue = 0f
    private var socTemperatureCValue = 0f
    private var batteryDrawMwValue = 0f

    val puckRamCeilingMb: Float get() = puckRamCeilingGb * 1024f

    val warmupComplete: Boolean
        @Synchronized get() = warmupCompleteValue

    val wasmLinearMemoryPages: Int
        @Synchronized get() = wasmPagesValue

    val wasmBaselinePages: Int
        @Synchronized get() = wasmBaselinePagesValue

    val socTemperatureC: Float
        @Synchronized get() = socTemperatureCValue

    val wasmPagesGrewAfterWarmup: Boolean
        @Synchronized get() = warmupCompleteValue && wasmPagesValue > wasmBaselinePagesValue

    val wasmGrowthPages: Int
        @Synchronized get() =
            if (warmupCompleteValue) (wasmPagesValue - wasmBaselinePagesValue).coerceAtLeast(0) else 0

    /** Records one environment sample; sanitizes invalid inputs to zero. */
    @Synchronized
    fun record(
        jvmHeapMb: Float,
        nativeHeapMb: Float,
        wasmLinearMemoryPages: Int,
        puckRamUsedMb: Float,
        socTemperatureC: Float,
        batteryDrawMw: Float,
    ) {
        jvmHeapMbValue = sanitizeNonNegative(jvmHeapMb)
        nativeHeapMbValue = sanitizeNonNegative(nativeHeapMb)
        wasmPagesValue = wasmLinearMemoryPages.coerceAtLeast(0)
        puckRamUsedMbValue = sanitizeNonNegative(puckRamUsedMb)
        socTemperatureCValue = sanitizeNonNegative(socTemperatureC)
        batteryDrawMwValue = sanitizeNonNegative(batteryDrawMw)
        recordedSampleCount++

        if (!warmupCompleteValue && warmupFrames > 0 && recordedSampleCount >= warmupFrames) {
            completeWarmupLocked()
        }
    }

    /** Updates only the WASM linear-memory page count. */
    @Synchronized
    fun recordWasmPages(pages: Int) {
        wasmPagesValue = pages.coerceAtLeast(0)
    }

    /** Marks warmup complete and snapshots current WASM pages as baseline. */
    @Synchronized
    fun completeWarmup() {
        completeWarmupLocked()
    }

    /** Clears all readings and warmup state. */
    @Synchronized
    fun reset() {
        jvmHeapMbValue = 0f
        nativeHeapMbValue = 0f
        wasmPagesValue = 0
        wasmBaselinePagesValue = 0
        warmupCompleteValue = false
        recordedSampleCount = 0
        puckRamUsedMbValue = 0f
        socTemperatureCValue = 0f
        batteryDrawMwValue = 0f
    }

    /** Builds an immutable snapshot (call at publish cadence). */
    @Synchronized
    fun snapshot(): MemoryThermalSnapshot {
        val ceilingMb = puckRamCeilingMb
        val usageFraction = if (ceilingMb > 0f) {
            (puckRamUsedMbValue / ceilingMb).coerceIn(0f, 1f)
        } else {
            0f
        }
        val grew = warmupCompleteValue && wasmPagesValue > wasmBaselinePagesValue
        val growth = if (warmupCompleteValue) {
            (wasmPagesValue - wasmBaselinePagesValue).coerceAtLeast(0)
        } else {
            0
        }
        val thermalLoad = ((socTemperatureCValue - HEATMAP_MIN_CELSIUS) /
            (HEATMAP_MAX_CELSIUS - HEATMAP_MIN_CELSIUS)).coerceIn(0f, 1f)

        return MemoryThermalSnapshot(
            jvmHeapMb = jvmHeapMbValue,
            nativeHeapMb = nativeHeapMbValue,
            wasmLinearMemoryPages = wasmPagesValue,
            wasmBaselinePages = wasmBaselinePagesValue,
            wasmGrowthPages = growth,
            wasmPagesGrewAfterWarmup = grew,
            warmupComplete = warmupCompleteValue,
            warmupSamples = recordedSampleCount,
            puckRamUsedMb = puckRamUsedMbValue,
            puckRamCeilingGb = puckRamCeilingGb,
            puckRamCeilingMb = ceilingMb,
            puckRamUsageFraction = usageFraction,
            socTemperatureC = socTemperatureCValue,
            batteryDrawMw = batteryDrawMwValue,
            thermalTier = ThermalThrottleTier.fromTemperature(socTemperatureCValue),
            thermalLoadFraction = thermalLoad,
        )
    }

    private fun completeWarmupLocked() {
        wasmBaselinePagesValue = wasmPagesValue
        warmupCompleteValue = true
    }

    companion object {
        const val DEFAULT_PUCK_RAM_CEILING_GB: Int = 16
        const val DEFAULT_WARMUP_FRAMES: Int = 120
        const val HEATMAP_MIN_CELSIUS: Float = 30f
        const val HEATMAP_MAX_CELSIUS: Float = 50f
    }
}

// ── 6DoF anchor & raycast debug overlay model ───────────────────────────────

/** Simple 3D position in metres used by anchor debug entries. */
@Serializable
data class SpatialDebugVector3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
)

/** Tracking health for a spatial anchor. */
@Serializable
enum class AnchorTrackingState(
    val wire: String,
    val label: String,
) {
    TRACKING("tracking", "Tracking"),
    LIMITED("limited", "Limited"),
    LOST("lost", "Lost"),
    PAUSED("paused", "Paused"),
}

/** Debug record for one 6DoF spatial anchor. */
@Serializable
data class AnchorDebugInfo(
    val id: String = "",
    val position: SpatialDebugVector3 = SpatialDebugVector3(),
    val driftMm: Float = 0f,
    val confidence: Float = 1f,
    val trackingState: AnchorTrackingState = AnchorTrackingState.TRACKING,
    val isActive: Boolean = true,
)

/** Wireframe / raycast debug drawing toggles. */
@Serializable
data class AnchorOverlayFlags(
    val wireframeBoundingBoxes: Boolean = false,
    val raycastRays: Boolean = false,
    val anchorLabels: Boolean = true,
)

/**
 * Stores active spatial anchors and wireframe/raycast overlay flags.
 * Anchors are keyed by id; updates sanitize confidence, drift and position.
 */
class SpatialAnchorDebugModel(
    initialAnchors: List<AnchorDebugInfo> = emptyList(),
    initialFlags: AnchorOverlayFlags = AnchorOverlayFlags(),
) {
    private val anchorsById = LinkedHashMap<String, AnchorDebugInfo>()

    var flags: AnchorOverlayFlags = initialFlags
        private set

    init {
        setAnchors(initialAnchors)
    }

    fun upsertAnchor(anchor: AnchorDebugInfo): Boolean {
        val sanitized = sanitizeAnchor(anchor) ?: return false
        anchorsById[sanitized.id] = sanitized
        return true
    }

    fun setAnchors(anchors: List<AnchorDebugInfo>) {
        anchorsById.clear()
        for (anchor in anchors) {
            upsertAnchor(anchor)
        }
    }

    fun removeAnchor(id: String): Boolean = anchorsById.remove(id) != null

    fun clearAnchors() {
        anchorsById.clear()
    }

    fun anchors(): List<AnchorDebugInfo> = anchorsById.values.toList()

    fun activeAnchors(): List<AnchorDebugInfo> = anchorsById.values.filter { it.isActive }

    fun setFlags(newFlags: AnchorOverlayFlags) {
        flags = newFlags
    }

    fun setWireframeBoundingBoxes(enabled: Boolean) {
        flags = flags.copy(wireframeBoundingBoxes = enabled)
    }

    fun setRaycastRays(enabled: Boolean) {
        flags = flags.copy(raycastRays = enabled)
    }

    fun setAnchorLabels(enabled: Boolean) {
        flags = flags.copy(anchorLabels = enabled)
    }

    private fun sanitizeAnchor(anchor: AnchorDebugInfo): AnchorDebugInfo? {
        if (anchor.id.isBlank()) return null
        val p = anchor.position
        val sx = if (p.x.isFinite()) p.x else 0f
        val sy = if (p.y.isFinite()) p.y else 0f
        val sz = if (p.z.isFinite()) p.z else 0f
        val drift = if (anchor.driftMm.isFinite()) anchor.driftMm.coerceAtLeast(0f) else 0f
        val confidence = if (anchor.confidence.isFinite()) {
            anchor.confidence.coerceIn(0f, 1f)
        } else {
            0f
        }
        val needsFix = sx != p.x || sy != p.y || sz != p.z ||
            drift != anchor.driftMm || confidence != anchor.confidence
        if (!needsFix) return anchor
        return anchor.copy(
            position = SpatialDebugVector3(sx, sy, sz),
            driftMm = drift,
            confidence = confidence,
        )
    }
}

// ── Alert rule engine ───────────────────────────────────────────────────────

/** Alert identifiers raised by the HUD rule engine. */
@Serializable
enum class DevAlertCode(
    val wire: String,
    val label: String,
) {
    P99_FRAME_BUDGET("p99_frame_budget", "p99 over 80% budget"),
    WASM_PAGES_GROWTH("wasm_pages_growth", "WASM pages grew after warmup"),
    THERMAL_HIGH("thermal_high", "SoC temperature high"),
    ANCHOR_DRIFT("anchor_drift", "Anchor drift high"),
}

/** Non-intrusive warning severity. */
@Serializable
enum class DevAlertSeverity(
    val wire: String,
    val label: String,
) {
    WARNING("warning", "Warning"),
    CRITICAL("critical", "Critical"),
}

/** One HUD warning produced by [AlertRuleEngine.evaluate]. */
@Serializable
data class DevInspectorAlert(
    val code: DevAlertCode,
    val severity: DevAlertSeverity = DevAlertSeverity.WARNING,
    val message: String = "",
    val observed: Float = 0f,
    val threshold: Float = 0f,
    val anchorId: String? = null,
)

/** Thresholds for the four HUD alert rules. */
@Serializable
data class DevAlertThresholds(
    val p99BudgetFraction: Float = DEFAULT_P99_BUDGET_FRACTION,
    val thermalCelsius: Float = DEFAULT_THERMAL_CELSIUS,
    val thermalCriticalCelsius: Float = DEFAULT_THERMAL_CRITICAL_CELSIUS,
    val anchorDriftMm: Float = DEFAULT_ANCHOR_DRIFT_MM,
) {
    init {
        require(p99BudgetFraction.isFinite() && p99BudgetFraction > 0f) {
            "p99BudgetFraction must be finite and > 0"
        }
        require(thermalCelsius.isFinite() && thermalCelsius > 0f) {
            "thermalCelsius must be finite and > 0"
        }
        require(thermalCriticalCelsius.isFinite() && thermalCriticalCelsius >= thermalCelsius) {
            "thermalCriticalCelsius must be >= thermalCelsius"
        }
        require(anchorDriftMm.isFinite() && anchorDriftMm > 0f) {
            "anchorDriftMm must be finite and > 0"
        }
    }

    companion object {
        const val DEFAULT_P99_BUDGET_FRACTION: Float = 0.8f
        const val DEFAULT_THERMAL_CELSIUS: Float = 43f
        const val DEFAULT_THERMAL_CRITICAL_CELSIUS: Float = 46f
        const val DEFAULT_ANCHOR_DRIFT_MM: Float = 15f
    }
}

/**
 * Evaluates non-intrusive HUD warnings:
 *  - p99 frame time strictly exceeds [DevAlertThresholds.p99BudgetFraction]
 *    of the active refresh budget,
 *  - WASM linear memory pages grew after warmup,
 *  - SoC temperature strictly exceeds [DevAlertThresholds.thermalCelsius],
 *  - any active anchor drifts more than [DevAlertThresholds.anchorDriftMm].
 */
class AlertRuleEngine(
    val thresholds: DevAlertThresholds = DevAlertThresholds(),
) {
    fun evaluate(
        frameStats: FrameTimeWindowStats,
        memoryThermal: MemoryThermalSnapshot,
        anchors: List<AnchorDebugInfo>,
    ): List<DevInspectorAlert> {
        val alerts = ArrayList<DevInspectorAlert>()

        val p99LimitMs = frameStats.targetFrameBudgetMs * thresholds.p99BudgetFraction
        if (frameStats.sampleCount > 0 && frameStats.p99Ms > p99LimitMs) {
            alerts.add(
                DevInspectorAlert(
                    code = DevAlertCode.P99_FRAME_BUDGET,
                    severity = DevAlertSeverity.WARNING,
                    message = "Frame p99 ${frameStats.p99Ms.roundToInt()} ms exceeds " +
                        "${(thresholds.p99BudgetFraction * 100f).roundToInt()}% of " +
                        "${frameStats.targetHz} Hz budget (${p99LimitMs.roundToInt()} ms)",
                    observed = frameStats.p99Ms,
                    threshold = p99LimitMs,
                )
            )
        }

        if (memoryThermal.wasmPagesGrewAfterWarmup && memoryThermal.wasmGrowthPages > 0) {
            alerts.add(
                DevInspectorAlert(
                    code = DevAlertCode.WASM_PAGES_GROWTH,
                    severity = DevAlertSeverity.WARNING,
                    message = "WASM linear memory grew by ${memoryThermal.wasmGrowthPages} " +
                        "pages after warmup (${memoryThermal.wasmBaselinePages} -> " +
                        "${memoryThermal.wasmLinearMemoryPages})",
                    observed = memoryThermal.wasmLinearMemoryPages.toFloat(),
                    threshold = memoryThermal.wasmBaselinePages.toFloat(),
                )
            )
        }

        if (memoryThermal.socTemperatureC > thresholds.thermalCelsius) {
            val critical = memoryThermal.socTemperatureC >= thresholds.thermalCriticalCelsius
            alerts.add(
                DevInspectorAlert(
                    code = DevAlertCode.THERMAL_HIGH,
                    severity = if (critical) DevAlertSeverity.CRITICAL else DevAlertSeverity.WARNING,
                    message = "SoC ${memoryThermal.socTemperatureC.roundToInt()}°C exceeds " +
                        "${thresholds.thermalCelsius.roundToInt()}°C thermal guard",
                    observed = memoryThermal.socTemperatureC,
                    threshold = thresholds.thermalCelsius,
                )
            )
        }

        for (anchor in anchors) {
            if (!anchor.isActive) continue
            if (!anchor.driftMm.isFinite() || anchor.driftMm <= thresholds.anchorDriftMm) continue
            val critical = anchor.driftMm >= thresholds.anchorDriftMm * 2f
            alerts.add(
                DevInspectorAlert(
                    code = DevAlertCode.ANCHOR_DRIFT,
                    severity = if (critical) DevAlertSeverity.CRITICAL else DevAlertSeverity.WARNING,
                    message = "Anchor ${anchor.id} drift ${anchor.driftMm.roundToInt()} mm exceeds " +
                        "${thresholds.anchorDriftMm.roundToInt()} mm",
                    observed = anchor.driftMm,
                    threshold = thresholds.anchorDriftMm,
                    anchorId = anchor.id,
                )
            )
        }

        return alerts
    }
}

// ── HUD layout modes ────────────────────────────────────────────────────────

/** Floating additive-optics HUD layout modes. */
@Serializable
enum class DevHudLayoutMode(
    val wire: String,
    val label: String,
) {
    HIDDEN("hidden", "Hidden"),
    COMPACT_PILL("compact_pill", "Compact Pill"),
    GRAPH_STRIP("graph_strip", "Graph Strip"),
    FULL_DIAGNOSTICS("full_diagnostics", "Full Diagnostics"),
}

/** Projection of which HUD widgets/lines are visible for a layout mode. */
@Serializable
data class DevHudLayout(
    val mode: DevHudLayoutMode = DevHudLayoutMode.FULL_DIAGNOSTICS,
    val visible: Boolean = true,
    val showFps: Boolean = true,
    val showMtpLatency: Boolean = true,
    val showBattery: Boolean = true,
    val showSparkline: Boolean = true,
    val showFrameBreakdown: Boolean = true,
    val showMemoryThermal: Boolean = true,
    val showAnchors: Boolean = true,
    val showAlerts: Boolean = true,
) {
    companion object {
        fun forMode(mode: DevHudLayoutMode): DevHudLayout = when (mode) {
            DevHudLayoutMode.HIDDEN -> DevHudLayout(
                mode = mode,
                visible = false,
                showFps = false,
                showMtpLatency = false,
                showBattery = false,
                showSparkline = false,
                showFrameBreakdown = false,
                showMemoryThermal = false,
                showAnchors = false,
                showAlerts = false,
            )
            DevHudLayoutMode.COMPACT_PILL -> DevHudLayout(
                mode = mode,
                visible = true,
                showFps = true,
                showMtpLatency = true,
                showBattery = true,
                showSparkline = false,
                showFrameBreakdown = false,
                showMemoryThermal = false,
                showAnchors = false,
                showAlerts = false,
            )
            DevHudLayoutMode.GRAPH_STRIP -> DevHudLayout(
                mode = mode,
                visible = true,
                showFps = true,
                showMtpLatency = true,
                showBattery = false,
                showSparkline = true,
                showFrameBreakdown = true,
                showMemoryThermal = false,
                showAnchors = false,
                showAlerts = true,
            )
            DevHudLayoutMode.FULL_DIAGNOSTICS -> DevHudLayout(
                mode = mode,
                visible = true,
                showFps = true,
                showMtpLatency = true,
                showBattery = true,
                showSparkline = true,
                showFrameBreakdown = true,
                showMemoryThermal = true,
                showAnchors = true,
                showAlerts = true,
            )
        }
    }
}

// ── Inspect state, config, snapshot export & HUD manager ────────────────────

/** Immutable full diagnostics snapshot emitted on [SpatialDevInspectorHud.state]. */
@Serializable
data class DevInspectorState(
    val refreshRateHz: Int = DevRefreshRate.HZ_120.hz,
    val targetFrameBudgetMs: Float = 1000f / DevRefreshRate.HZ_120.hz,
    val frameStats: FrameTimeWindowStats = FrameTimeWindowStats(),
    val memoryThermal: MemoryThermalSnapshot = MemoryThermalSnapshot(),
    val anchors: List<AnchorDebugInfo> = emptyList(),
    val overlayFlags: AnchorOverlayFlags = AnchorOverlayFlags(),
    val alerts: List<DevInspectorAlert> = emptyList(),
    val layoutMode: DevHudLayoutMode = DevHudLayoutMode.FULL_DIAGNOSTICS,
    val layout: DevHudLayout = DevHudLayout.forMode(DevHudLayoutMode.FULL_DIAGNOSTICS),
    val updatedAtMillis: Long = 0L,
) {
    val activeAnchorCount: Int get() = anchors.count { it.isActive }
    val hasAlerts: Boolean get() = alerts.isNotEmpty()
}

/** Configuration for [SpatialDevInspectorHud]. */
data class DevInspectorConfig(
    val refreshRate: DevRefreshRate = DevRefreshRate.HZ_120,
    val ringCapacity: Int = FrameTimeSparklineRing.DEFAULT_CAPACITY,
    val puckRamCeilingGb: Int = MemoryThermalTracker.DEFAULT_PUCK_RAM_CEILING_GB,
    val warmupFrames: Int = MemoryThermalTracker.DEFAULT_WARMUP_FRAMES,
    val thresholds: DevAlertThresholds = DevAlertThresholds(),
    val initialLayoutMode: DevHudLayoutMode = DevHudLayoutMode.FULL_DIAGNOSTICS,
    val initialAnchors: List<AnchorDebugInfo> = emptyList(),
    val initialOverlayFlags: AnchorOverlayFlags = AnchorOverlayFlags(),
) {
    init {
        require(ringCapacity > 0) { "ringCapacity must be > 0; was $ringCapacity" }
        require(puckRamCeilingGb == 12 || puckRamCeilingGb == 16) {
            "puckRamCeilingGb must be 12 or 16; was $puckRamCeilingGb"
        }
        require(warmupFrames >= 0) { "warmupFrames must be >= 0; was $warmupFrames" }
    }
}

/** JSON / CSV diagnostics snapshot export helpers. */
object DevInspectorSnapshotExporter {
    private val compactJson: Json = Json {
        encodeDefaults = true
        explicitNulls = false
    }
    private val prettyJson: Json = Json(from = compactJson) {
        prettyPrint = true
    }

    fun toJson(state: DevInspectorState, prettyPrint: Boolean = false): String {
        val codec = if (prettyPrint) prettyJson else compactJson
        return codec.encodeToString(DevInspectorState.serializer(), state)
    }

    fun toCsv(state: DevInspectorState): String {
        val stats = state.frameStats
        val mem = state.memoryThermal
        val header = "refreshRateHz,targetFrameBudgetMs,sampleCount,fps,p50Ms,p95Ms,p99Ms," +
            "droppedFrames,totalDroppedFrames,cpuFrameMs,gpuFrameMs,x1sMtpMs,drawCalls," +
            "instances,triangles,jvmHeapMb,nativeHeapMb,wasmPages,wasmBaselinePages," +
            "wasmPagesGrewAfterWarmup,puckRamUsedMb,puckRamCeilingGb,puckRamUsageFraction," +
            "socTempC,batteryDrawMw,thermalTier,thermalLoadFraction,layoutMode,alertCount," +
            "alertCodes,anchorCount,activeAnchorCount,sparkline"

        val values = listOf(
            state.refreshRateHz.toString(),
            state.targetFrameBudgetMs.toString(),
            stats.sampleCount.toString(),
            stats.fps.toString(),
            stats.p50Ms.toString(),
            stats.p95Ms.toString(),
            stats.p99Ms.toString(),
            stats.droppedFrames.toString(),
            stats.totalDroppedFrames.toString(),
            stats.latestCpuMs.toString(),
            stats.latestGpuMs.toString(),
            stats.latestMtpMs.toString(),
            stats.latestDrawCalls.toString(),
            stats.latestInstances.toString(),
            stats.latestTriangles.toString(),
            mem.jvmHeapMb.toString(),
            mem.nativeHeapMb.toString(),
            mem.wasmLinearMemoryPages.toString(),
            mem.wasmBaselinePages.toString(),
            mem.wasmPagesGrewAfterWarmup.toString(),
            mem.puckRamUsedMb.toString(),
            mem.puckRamCeilingGb.toString(),
            mem.puckRamUsageFraction.toString(),
            mem.socTemperatureC.toString(),
            mem.batteryDrawMw.toString(),
            mem.thermalTier.wire,
            mem.thermalLoadFraction.toString(),
            state.layoutMode.wire,
            state.alerts.size.toString(),
            state.alerts.joinToString("|") { it.code.wire },
            state.anchors.size.toString(),
            state.activeAnchorCount.toString(),
            stats.sparkline.joinToString(";") { it.toString() },
        )

        return buildString {
            append(header)
            append('\n')
            values.forEachIndexed { index, value ->
                if (index > 0) append(',')
                append(csvEscape(value))
            }
            append('\n')
        }
    }

    private fun csvEscape(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuotes) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }
}

/**
 * Live Spatial Dev Inspector HUD for Blood Aura app and Blood XR world
 * developers. Owns:
 *  - a 120-sample preallocated frame-time sparkline ring (zero-allocation
 *    [recordFrame] hot path),
 *  - memory + thermal heatmap tracking with WASM growth-after-warmup checks,
 *  - a 6DoF anchor and wireframe/raycast debug overlay model,
 *  - the alert rule engine and layout-mode projection,
 *  - a [StateFlow] diagnostics snapshot updated by [publishState].
 *
 * Call [recordFrame] / [recordEnvironment] on the render hot path, then call
 * [publishState] at HUD refresh cadence to emit a fresh [DevInspectorState].
 */
class SpatialDevInspectorHud(
    val config: DevInspectorConfig = DevInspectorConfig(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    val ring: FrameTimeSparklineRing =
        FrameTimeSparklineRing(config.refreshRate.hz, config.ringCapacity)
    val memoryThermal: MemoryThermalTracker =
        MemoryThermalTracker(config.puckRamCeilingGb, config.warmupFrames)
    val anchorModel: SpatialAnchorDebugModel =
        SpatialAnchorDebugModel(config.initialAnchors, config.initialOverlayFlags)
    val alertEngine: AlertRuleEngine = AlertRuleEngine(config.thresholds)

    var layoutMode: DevHudLayoutMode = config.initialLayoutMode
        private set

    private val _state = MutableStateFlow(buildState(0L))
    val state: StateFlow<DevInspectorState> = _state

    val current: DevInspectorState get() = _state.value

    /**
     * Zero-allocation frame telemetry hot path. Does not emit a new StateFlow
     * value; call [publishState] at display cadence to update [state].
     */
    @Synchronized
    fun recordFrame(
        cpuMs: Float,
        gpuMs: Float,
        x1sMtpMs: Float,
        drawCalls: Int,
        instances: Int,
        triangles: Int,
    ): Boolean = ring.record(cpuMs, gpuMs, x1sMtpMs, drawCalls, instances, triangles)

    /** Zero-allocation memory/thermal hot path. */
    @Synchronized
    fun recordEnvironment(
        jvmHeapMb: Float,
        nativeHeapMb: Float,
        wasmLinearMemoryPages: Int,
        puckRamUsedMb: Float,
        socTemperatureC: Float,
        batteryDrawMw: Float,
    ) {
        memoryThermal.record(
            jvmHeapMb = jvmHeapMb,
            nativeHeapMb = nativeHeapMb,
            wasmLinearMemoryPages = wasmLinearMemoryPages,
            puckRamUsedMb = puckRamUsedMb,
            socTemperatureC = socTemperatureC,
            batteryDrawMw = batteryDrawMw,
        )
    }

    @Synchronized
    fun updateWasmPages(pages: Int) {
        memoryThermal.recordWasmPages(pages)
    }

    @Synchronized
    fun completeWarmup() {
        memoryThermal.completeWarmup()
    }

    @Synchronized
    fun upsertAnchor(anchor: AnchorDebugInfo): Boolean {
        val updated = anchorModel.upsertAnchor(anchor)
        if (updated) publishLocked(clock())
        return updated
    }

    @Synchronized
    fun setAnchors(anchors: List<AnchorDebugInfo>) {
        anchorModel.setAnchors(anchors)
        publishLocked(clock())
    }

    @Synchronized
    fun removeAnchor(id: String): Boolean {
        val removed = anchorModel.removeAnchor(id)
        if (removed) publishLocked(clock())
        return removed
    }

    @Synchronized
    fun clearAnchors() {
        anchorModel.clearAnchors()
        publishLocked(clock())
    }

    @Synchronized
    fun setOverlayFlags(flags: AnchorOverlayFlags) {
        anchorModel.setFlags(flags)
        publishLocked(clock())
    }

    @Synchronized
    fun setWireframeBoundingBoxes(enabled: Boolean) {
        anchorModel.setWireframeBoundingBoxes(enabled)
        publishLocked(clock())
    }

    @Synchronized
    fun setRaycastRays(enabled: Boolean) {
        anchorModel.setRaycastRays(enabled)
        publishLocked(clock())
    }

    @Synchronized
    fun setAnchorLabels(enabled: Boolean) {
        anchorModel.setAnchorLabels(enabled)
        publishLocked(clock())
    }

    @Synchronized
    fun setLayoutMode(mode: DevHudLayoutMode) {
        layoutMode = mode
        publishLocked(clock())
    }

    /** Publishes a fresh immutable snapshot into [state]. */
    @Synchronized
    fun publishState(): DevInspectorState {
        val snapshot = buildState(clock())
        _state.value = snapshot
        return snapshot
    }

    /** Clears telemetry and restores initial anchors/flags/layout from config. */
    @Synchronized
    fun reset() {
        ring.reset()
        memoryThermal.reset()
        anchorModel.setAnchors(config.initialAnchors)
        anchorModel.setFlags(config.initialOverlayFlags)
        layoutMode = config.initialLayoutMode
        publishLocked(clock())
    }

    /** Publishes then exports the current diagnostics snapshot as JSON. */
    @Synchronized
    fun exportJson(prettyPrint: Boolean = true): String {
        val snapshot = buildState(clock())
        _state.value = snapshot
        return DevInspectorSnapshotExporter.toJson(snapshot, prettyPrint)
    }

    /** Publishes then exports the current diagnostics snapshot as CSV. */
    @Synchronized
    fun exportCsv(): String {
        val snapshot = buildState(clock())
        _state.value = snapshot
        return DevInspectorSnapshotExporter.toCsv(snapshot)
    }

    private fun publishLocked(atMillis: Long): DevInspectorState {
        val snapshot = buildState(atMillis)
        _state.value = snapshot
        return snapshot
    }

    private fun buildState(atMillis: Long): DevInspectorState {
        val stats = ring.stats()
        val memSnapshot = memoryThermal.snapshot()
        val anchors = anchorModel.anchors()
        val alerts = alertEngine.evaluate(stats, memSnapshot, anchors)
        val mode = layoutMode
        return DevInspectorState(
            refreshRateHz = ring.targetHz,
            targetFrameBudgetMs = ring.targetFrameBudgetMs,
            frameStats = stats,
            memoryThermal = memSnapshot,
            anchors = anchors,
            overlayFlags = anchorModel.flags,
            alerts = alerts,
            layoutMode = mode,
            layout = DevHudLayout.forMode(mode),
            updatedAtMillis = atMillis,
        )
    }
}

private fun sanitizeNonNegative(value: Float): Float =
    if (value.isFinite() && value > 0f) value else 0f
