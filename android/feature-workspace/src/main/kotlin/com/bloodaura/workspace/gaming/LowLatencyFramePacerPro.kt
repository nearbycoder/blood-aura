package com.bloodaura.workspace.gaming

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.ceil

private val FRAME_PACER_PRO_JSON: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    isLenient = true
    coerceInputValues = true
}

private val FRAME_PACER_PRO_PRETTY_JSON: Json = Json(from = FRAME_PACER_PRO_JSON) {
    prettyPrint = true
}

// ── Latency grades ──────────────────────────────────────────────────────────

/**
 * End-to-end motion-to-photon latency grades for cloud streaming and USB-C
 * DP-In gameplay on the XREAL Aura headset.
 *
 * Thresholds are strict upper bounds: `< 18 ms` is [COMPETITIVE_A_PLUS],
 * `< 28 ms` is [RESPONSIVE_A], `< 45 ms` is [PLAYABLE_B], and everything at
 * or above 45 ms falls into [DEGRADED_C].
 */
@Serializable
enum class LatencyGrade(
    val wire: String,
    val label: String,
    val upperBoundMs: Float?,
) {
    @SerialName("competitive_a_plus")
    COMPETITIVE_A_PLUS("competitive_a_plus", "COMPETITIVE_A+", 18f),

    @SerialName("responsive_a")
    RESPONSIVE_A("responsive_a", "RESPONSIVE_A", 28f),

    @SerialName("playable_b")
    PLAYABLE_B("playable_b", "PLAYABLE_B", 45f),

    @SerialName("degraded_c")
    DEGRADED_C("degraded_c", "DEGRADED_C", null),
    ;

    /** True when latency is strictly below this grade's upper bound. */
    fun matches(latencyMs: Float): Boolean {
        if (!latencyMs.isFinite() || latencyMs < 0f) return this == DEGRADED_C
        return when (this) {
            COMPETITIVE_A_PLUS -> latencyMs < 18f
            RESPONSIVE_A -> latencyMs >= 18f && latencyMs < 28f
            PLAYABLE_B -> latencyMs >= 28f && latencyMs < 45f
            DEGRADED_C -> latencyMs >= 45f
        }
    }

    companion object {
        /**
         * Classifies an end-to-end latency sample in milliseconds. Non-finite
         * or negative values are treated as [DEGRADED_C].
         */
        fun fromLatencyMs(latencyMs: Float): LatencyGrade = when {
            !latencyMs.isFinite() || latencyMs < 0f -> DEGRADED_C
            latencyMs < 18f -> COMPETITIVE_A_PLUS
            latencyMs < 28f -> RESPONSIVE_A
            latencyMs < 45f -> PLAYABLE_B
            else -> DEGRADED_C
        }

        fun fromWire(raw: String?): LatencyGrade? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

// ── Latency pipeline model ──────────────────────────────────────────────────

/**
 * Motion-to-photon latency decomposition for one rendered frame.
 *
 * `totalMs = network RTT / 2 + jitter buffer + hardware video decode +
 * compositor submit + XREAL X1S optical warp (3.0 ms)`.
 */
@Serializable
data class LatencyBreakdown(
    val networkHalfRttMs: Float,
    val jitterBufferMs: Float,
    val videoDecodeMs: Float,
    val compositorSubmitMs: Float,
    val x1sOpticalWarpMs: Float = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS,
    val jitterBufferFrames: Int = 0,
    val refreshHz: Int = 90,
) {
    /** Sum of all five pipeline stages; the single motion-to-photon figure. */
    val totalMs: Float
        get() = networkHalfRttMs + jitterBufferMs + videoDecodeMs + compositorSubmitMs + x1sOpticalWarpMs

    fun grade(): LatencyGrade = LatencyGrade.fromLatencyMs(totalMs)
}

/** Raw measured inputs for one frame's pipeline evaluation. */
@Serializable
data class LatencyInputSample(
    /** Full round-trip network latency in ms; only half contributes to MTP. */
    val networkRttMs: Float,
    /** Measured network jitter spread in ms; drives jitter-buffer depth. */
    val jitterMs: Float,
    /** Hardware video decoder latency in ms. */
    val videoDecodeMs: Float,
    /** Compositor submit / GPU scanout latency in ms. */
    val compositorSubmitMs: Float,
    /** Rolling fraction of dropped frames (0..1). */
    val frameDropRatio: Float = 0f,
    /** Available OLED brightness headroom as a fraction (0..1). */
    val brightnessHeadroom: Float = 1f,
    /** Whether the user requested OLED Black Frame Insertion. */
    val bfiRequested: Boolean = true,
)

/** Why BFI cannot currently be engaged. */
@Serializable
enum class BfiBlockReason(val wire: String, val label: String) {
    @SerialName("not_requested")
    NOT_REQUESTED("not_requested", "BFI not requested"),

    @SerialName("frame_drops")
    FRAME_DROPS("frame_drops", "Frame drops detected"),

    @SerialName("insufficient_brightness")
    INSUFFICIENT_BRIGHTNESS("insufficient_brightness", "Insufficient brightness headroom"),
    ;

    companion object {
        fun fromWire(raw: String?): BfiBlockReason? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** Dynamic pacer recommendation derived from the current pipeline sample. */
@Serializable
data class FramePacerRecommendation(
    /** Optimal jitter-buffer depth in frames, clamped to `0..2`. */
    val jitterBufferFrames: Int,
    /** Target panel refresh rate: 72, 90 or 120 Hz. */
    val targetRefreshHz: Int,
    /** One frame interval at [targetRefreshHz], in ms. */
    val frameIntervalMs: Float,
    /** True when BFI may be engaged under the current conditions. */
    val bfiEligible: Boolean,
    /** First blocking reason when BFI is unavailable, else null. */
    val bfiBlockReason: BfiBlockReason? = null,
    /** All conditions blocking BFI (empty when eligible). */
    val bfiBlockReasons: List<BfiBlockReason> = emptyList(),
    /** Jitter-buffer latency implied by [jitterBufferFrames] at [targetRefreshHz]. */
    val jitterBufferMs: Float,
)

/**
 * Rolling end-to-end latency snapshot. [grade] is computed from the rolling
 * p95, which ignores single-frame spikes while still exposing tail latency
 * through [p99LatencyMs].
 */
@Serializable
data class LatencyPipelineSnapshot(
    val sampleCount: Int,
    val windowSize: Int,
    val p50LatencyMs: Float,
    val p95LatencyMs: Float,
    val p99LatencyMs: Float,
    val latestLatencyMs: Float,
    val latestGrade: LatencyGrade? = null,
    val grade: LatencyGrade? = null,
    val latestBreakdown: LatencyBreakdown? = null,
    val recommendation: FramePacerRecommendation? = null,
    val avgFrameDropRatio: Float = 0f,
    val generatedAtMillis: Long = 0L,
) {
    val hasSamples: Boolean get() = sampleCount > 0
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * Pro-tier low-latency frame pacer for streaming and USB-C DP-In sessions on
 * XREAL Aura.
 *
 * Evaluates each frame's measured network / decoder / compositor figures,
 * recommends the jitter-buffer depth (`0..2` frames), target refresh rate
 * (`72 / 90 / 120 Hz`) and OLED BFI eligibility, then records the resulting
 * motion-to-photon latency into a rolling window for p50 / p95 / p99 grading.
 */
class LowLatencyFramePacerPro @JvmOverloads constructor(
    private val windowSize: Int = DEFAULT_WINDOW_SIZE,
    private val x1sOpticalWarpMs: Float = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS,
    maxRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(windowSize > 0) { "windowSize must be > 0" }
        require(x1sOpticalWarpMs.isFinite() && x1sOpticalWarpMs >= 0f) {
            "x1sOpticalWarpMs must be finite and >= 0"
        }
    }

    /** Highest refresh rate this pacer is allowed to recommend. */
    val maxRefreshHz: Int = AuraHardwareProfile.REFRESH_RATES
        .filter { it <= maxRefreshHz.coerceAtLeast(AuraHardwareProfile.REFRESH_RATES.first()) }
        .maxOrNull() ?: AuraHardwareProfile.REFRESH_RATES.first()

    private data class RecordedFrame(
        val totalMs: Float,
        val dropRatio: Float,
        val breakdown: LatencyBreakdown,
        val recommendation: FramePacerRecommendation,
    )

    private val window = ArrayDeque<RecordedFrame>()
    private val _snapshot = MutableStateFlow(emptySnapshot())
    val snapshot: StateFlow<LatencyPipelineSnapshot> = _snapshot

    /** Returns the current rolling snapshot (may be empty before the first frame). */
    fun currentSnapshot(): LatencyPipelineSnapshot = _snapshot.value

    /**
     * Produces the optimal pacer configuration for [sample]. Does not mutate
     * rolling state.
     */
    fun recommend(sample: LatencyInputSample): FramePacerRecommendation {
        val rttMs = sanitizeNonNegative(sample.networkRttMs)
        val jitterMs = sanitizeNonNegative(sample.jitterMs)
        val decodeMs = sanitizeNonNegative(sample.videoDecodeMs)
        val compositorMs = sanitizeNonNegative(sample.compositorSubmitMs)
        val dropRatio = sanitizeFraction(sample.frameDropRatio)
        val brightness = sanitizeFraction(sample.brightnessHeadroom)

        val processingMs = decodeMs + compositorMs
        val candidates = AuraHardwareProfile.REFRESH_RATES
            .filter { it <= maxRefreshHz }
            .sortedDescending()
        val targetRefreshHz = candidates.firstOrNull { hz ->
            val intervalMs = 1000f / hz
            val loadOk = processingMs <= intervalMs * REFRESH_MAX_PROCESSING_LOAD
            val dropOk = when (hz) {
                REFRESH_120_HZ -> dropRatio <= REFRESH_120_MAX_DROP_RATIO
                REFRESH_90_HZ -> dropRatio <= REFRESH_90_MAX_DROP_RATIO
                else -> true
            }
            loadOk && dropOk
        } ?: candidates.last()

        val frameIntervalMs = 1000f / targetRefreshHz
        val jitterBufferFrames = jitterFramesFor(jitterMs, frameIntervalMs)
        val jitterBufferMs = jitterBufferFrames * frameIntervalMs

        val blockReasons = buildList {
            if (!sample.bfiRequested) add(BfiBlockReason.NOT_REQUESTED)
            if (dropRatio > BFI_MAX_FRAME_DROP_RATIO) add(BfiBlockReason.FRAME_DROPS)
            if (brightness < BFI_MIN_BRIGHTNESS_HEADROOM) add(BfiBlockReason.INSUFFICIENT_BRIGHTNESS)
        }

        return FramePacerRecommendation(
            jitterBufferFrames = jitterBufferFrames,
            targetRefreshHz = targetRefreshHz,
            frameIntervalMs = frameIntervalMs,
            bfiEligible = blockReasons.isEmpty(),
            bfiBlockReason = blockReasons.firstOrNull(),
            bfiBlockReasons = blockReasons,
            jitterBufferMs = jitterBufferMs,
        )
    }

    /**
     * Computes the motion-to-photon latency decomposition for [sample] using
     * the recommended jitter-buffer depth and refresh rate.
     */
    fun modelLatency(sample: LatencyInputSample): LatencyBreakdown {
        val recommendation = recommend(sample)
        return breakdownFor(
            networkRttMs = sanitizeNonNegative(sample.networkRttMs),
            jitterBufferFrames = recommendation.jitterBufferFrames,
            refreshHz = recommendation.targetRefreshHz,
            videoDecodeMs = sanitizeNonNegative(sample.videoDecodeMs),
            compositorSubmitMs = sanitizeNonNegative(sample.compositorSubmitMs),
            x1sOpticalWarpMs = x1sOpticalWarpMs,
        )
    }

    /**
     * Evaluates [sample], records its recommended end-to-end latency into the
     * rolling window and publishes an updated [LatencyPipelineSnapshot].
     */
    @Synchronized
    fun record(sample: LatencyInputSample): LatencyPipelineSnapshot {
        val recommendation = recommend(sample)
        val breakdown = LatencyBreakdown(
            networkHalfRttMs = sanitizeNonNegative(sample.networkRttMs) / 2f,
            jitterBufferMs = recommendation.jitterBufferMs,
            videoDecodeMs = sanitizeNonNegative(sample.videoDecodeMs),
            compositorSubmitMs = sanitizeNonNegative(sample.compositorSubmitMs),
            x1sOpticalWarpMs = x1sOpticalWarpMs,
            jitterBufferFrames = recommendation.jitterBufferFrames,
            refreshHz = recommendation.targetRefreshHz,
        )
        val frame = RecordedFrame(
            totalMs = breakdown.totalMs,
            dropRatio = sanitizeFraction(sample.frameDropRatio),
            breakdown = breakdown,
            recommendation = recommendation,
        )
        window.addLast(frame)
        while (window.size > windowSize) window.removeFirst()

        val next = buildSnapshot(
            latest = frame,
            generatedAtMillis = clock(),
        )
        _snapshot.value = next
        return next
    }

    /** Clears all rolling samples and resets the snapshot to its empty state. */
    @Synchronized
    fun reset(): LatencyPipelineSnapshot {
        window.clear()
        val empty = emptySnapshot(generatedAtMillis = clock())
        _snapshot.value = empty
        return empty
    }

    private fun emptySnapshot(generatedAtMillis: Long = 0L): LatencyPipelineSnapshot =
        LatencyPipelineSnapshot(
            sampleCount = 0,
            windowSize = windowSize,
            p50LatencyMs = 0f,
            p95LatencyMs = 0f,
            p99LatencyMs = 0f,
            latestLatencyMs = 0f,
            latestGrade = null,
            grade = null,
            latestBreakdown = null,
            recommendation = null,
            avgFrameDropRatio = 0f,
            generatedAtMillis = generatedAtMillis,
        )

    private fun buildSnapshot(
        latest: RecordedFrame,
        generatedAtMillis: Long,
    ): LatencyPipelineSnapshot {
        val sorted = ArrayList<Float>(window.size)
        var dropSum = 0f
        for (frame in window) {
            sorted += frame.totalMs
            dropSum += frame.dropRatio
        }
        sorted.sort()
        val p50 = framePacerPercentile(sorted, 50f)
        val p95 = framePacerPercentile(sorted, 95f)
        val p99 = framePacerPercentile(sorted, 99f)
        return LatencyPipelineSnapshot(
            sampleCount = window.size,
            windowSize = windowSize,
            p50LatencyMs = p50,
            p95LatencyMs = p95,
            p99LatencyMs = p99,
            latestLatencyMs = latest.totalMs,
            latestGrade = latest.breakdown.grade(),
            grade = LatencyGrade.fromLatencyMs(p95),
            latestBreakdown = latest.breakdown,
            recommendation = latest.recommendation,
            avgFrameDropRatio = if (window.isEmpty()) 0f else dropSum / window.size,
            generatedAtMillis = generatedAtMillis,
        )
    }

    private fun jitterFramesFor(jitterMs: Float, frameIntervalMs: Float): Int {
        if (jitterMs <= frameIntervalMs * JITTER_ZERO_FRACTION) return 0
        return ceil(jitterMs / frameIntervalMs).toInt().coerceIn(1, MAX_JITTER_BUFFER_FRAMES)
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE: Int = 120
        const val MIN_JITTER_BUFFER_FRAMES: Int = 0
        const val MAX_JITTER_BUFFER_FRAMES: Int = 2

        /** Refresh-rate boundary used for load / drop-rate decisions. */
        const val REFRESH_120_HZ: Int = 120
        const val REFRESH_90_HZ: Int = 90
        const val REFRESH_72_HZ: Int = 72

        /** Processing must fit inside this fraction of a frame interval. */
        const val REFRESH_MAX_PROCESSING_LOAD: Float = 0.85f
        const val REFRESH_120_MAX_DROP_RATIO: Float = 0.05f
        const val REFRESH_90_MAX_DROP_RATIO: Float = 0.12f

        /** BFI is suppressed above this drop ratio. */
        const val BFI_MAX_FRAME_DROP_RATIO: Float = 0.02f
        /** BFI requires at least this much OLED brightness headroom (0..1). */
        const val BFI_MIN_BRIGHTNESS_HEADROOM: Float = 0.35f

        /** Jitter below a quarter frame needs no buffered frames. */
        const val JITTER_ZERO_FRACTION: Float = 0.25f

        /** Positional grade thresholds in ms. */
        const val COMPETITIVE_A_PLUS_LIMIT_MS: Float = 18f
        const val RESPONSIVE_A_LIMIT_MS: Float = 28f
        const val PLAYABLE_B_LIMIT_MS: Float = 45f

        /** XREAL X1S optical warp contribution in ms. */
        const val X1S_OPTICAL_WARP_MS: Float = 3f

        /**
         * Builds a [LatencyBreakdown] for an explicit configuration. Jitter
         * buffer delay is `jitterBufferFrames × frame interval at refreshHz`.
         */
        fun breakdownFor(
            networkRttMs: Float,
            jitterBufferFrames: Int,
            refreshHz: Int,
            videoDecodeMs: Float,
            compositorSubmitMs: Float,
            x1sOpticalWarpMs: Float = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS,
        ): LatencyBreakdown {
            val hz = refreshHz.coerceAtLeast(1)
            val frames = jitterBufferFrames.coerceIn(MIN_JITTER_BUFFER_FRAMES, MAX_JITTER_BUFFER_FRAMES)
            val frameIntervalMs = 1000f / hz
            return LatencyBreakdown(
                networkHalfRttMs = sanitizeNonNegative(networkRttMs) / 2f,
                jitterBufferMs = frames * frameIntervalMs,
                videoDecodeMs = sanitizeNonNegative(videoDecodeMs),
                compositorSubmitMs = sanitizeNonNegative(compositorSubmitMs),
                x1sOpticalWarpMs = sanitizeNonNegative(x1sOpticalWarpMs),
                jitterBufferFrames = frames,
                refreshHz = hz,
            )
        }

        /** Nearest-rank percentile, matching the rest of the gaming telemetry. */
        fun percentile(values: List<Float>, percentile: Float): Float {
            if (values.isEmpty()) return 0f
            val sorted = values.filter { it.isFinite() }.sorted()
            if (sorted.isEmpty()) return 0f
            val p = if (percentile.isFinite()) percentile.coerceIn(0f, 100f) else 0f
            val rank = ceil((p / 100f) * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }

        fun encodeSnapshot(snapshot: LatencyPipelineSnapshot, prettyPrint: Boolean = false): String =
            (if (prettyPrint) FRAME_PACER_PRO_PRETTY_JSON else FRAME_PACER_PRO_JSON)
                .encodeToString(snapshot)

        /** Parses a snapshot; returns null on malformed JSON. */
        fun decodeSnapshot(json: String): LatencyPipelineSnapshot? = runCatching {
            FRAME_PACER_PRO_JSON.decodeFromString<LatencyPipelineSnapshot>(json)
        }.getOrNull()
    }
}

private fun sanitizeNonNegative(value: Float): Float =
    if (value.isFinite()) value.coerceAtLeast(0f) else 0f

private fun sanitizeFraction(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

private fun framePacerPercentile(sortedAscending: List<Float>, percentile: Float): Float {
    if (sortedAscending.isEmpty()) return 0f
    val p = if (percentile.isFinite()) percentile.coerceIn(0f, 100f) else 0f
    val rank = ceil((p / 100f) * sortedAscending.size).toInt().coerceIn(1, sortedAscending.size)
    return sortedAscending[rank - 1]
}
