package com.bloodaura.voice.telemetry

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/** Fraction of an SLA target at which a stage starts producing a WARN grade. */
const val VOICE_LATENCY_WARN_RATIO: Double = 0.8

/** Rolling p95 must stay at or below target * this factor or a regression alert fires. */
const val VOICE_LATENCY_REGRESSION_RATIO: Double = 1.25

/** Default number of turns kept in the rolling percentile window. */
const val VOICE_LATENCY_DEFAULT_WINDOW: Int = 100

/**
 * Stages of one voice-to-voice turn on XREAL Aura, in waterfall order.
 *
 * [targetMs] is the per-stage SLA budget used for grading, bottleneck detection and
 * rolling-p95 regression alerts.
 */
enum class VoicePipelineStage(
    val targetMs: Double,
    val displayName: String,
    val description: String,
) {
    WAKE_DETECT(
        targetMs = 30.0,
        displayName = "Wake detect",
        description = "On-device wake-word / attention detection.",
    ),
    STT_ENDPOINT_TO_FINAL(
        targetMs = 120.0,
        displayName = "STT endpoint to final",
        description = "Speech end-of-utterance detection to final transcript.",
    ),
    OPENAI_TTFT(
        targetMs = 450.0,
        displayName = "OpenAI TTFT",
        description = "Time-to-first-token from the ChatGPT Responses SSE stream.",
    ),
    FIRST_SENTENCE_CHUNK(
        targetMs = 180.0,
        displayName = "First sentence chunk",
        description = "SentenceStreamChunker first speakable clause readiness.",
    ),
    NEUTTS_TTFA(
        targetMs = 60.0,
        displayName = "NeuTTS TTFA",
        description = "NeuTTS Mini 1 time-to-first-audio (real median ~47 ms).",
    ),
    AUDIO_TRACK_FIRST_PLAY(
        targetMs = 15.0,
        displayName = "Audio track first play",
        description = "Bose open-ear AudioTrack first sample playback.",
    ),
    TOOL_EXECUTION(
        targetMs = 20.0,
        displayName = "Tool execution",
        description = "Spatial command bus round-trip for tool calls.",
    ),
    BARGE_IN_STOP(
        targetMs = 10.0,
        displayName = "Barge-in stop",
        description = "Flush latency when the user interrupts playback.",
    );

    /** Alias used by report/SLA code. */
    val slaTargetMs: Double get() = targetMs

    /** True for the stages that make up STT-final to Bose-first-audio TTFA. */
    val isVoiceToVoiceStage: Boolean get() = this in VOICE_TO_VOICE_STAGES

    companion object {
        /** Stages summed into voice-to-voice TTFA (STT final -> Bose first audio). */
        val VOICE_TO_VOICE_STAGES: List<VoicePipelineStage> = listOf(
            OPENAI_TTFT,
            FIRST_SENTENCE_CHUNK,
            NEUTTS_TTFA,
            AUDIO_TRACK_FIRST_PLAY,
        )

        /** Voice-to-voice TTFA SLA budget: OPENAI 450 + chunker 180 + NeuTTS 60 + audio 15. */
        val VOICE_TO_VOICE_TARGET_MS: Double = VOICE_TO_VOICE_STAGES.sumOf { it.targetMs }

        /** Full waterfall budget including wake, STT final, tool round-trip and barge-in. */
        val FULL_WATERFALL_TARGET_MS: Double = entries.sumOf { it.targetMs }
    }
}

/** Pass / warn / fail grade for a single stage or a turn. */
enum class SlaGrade { PASS, WARN, FAIL }

/** Per-stage budget status, including stages missing from a partial turn. */
enum class StageBudgetStatus { PASS, WARN, FAIL, NOT_MEASURED }

/**
 * Completed voice-turn latency waterfall.
 *
 * @property stageMs measured duration per stage in fractional milliseconds.
 * @property voiceToVoiceTtfaMs sum of the measured STT-final -> Bose-first-audio stages
 *   ([VoicePipelineStage.OPENAI_TTFT], [FIRST_SENTENCE_CHUNK], [NEUTTS_TTFA],
 *   [AUDIO_TRACK_FIRST_PLAY]); null when none of those stages were recorded.
 * @property cacheHit true when the turn used the sub-1 ms phrase cache fast path.
 * @property offlineNlu true when intent was resolved by the on-device NLU without a cloud round-trip.
 * @property bottleneckStage stage with the highest fraction of its SLA budget.
 * @property grade worst stage status: FAIL if any stage exceeds target, WARN if any stage is
 *   at/above 80% of target, otherwise PASS. Turns with no measured stages grade WARN.
 */
data class TurnLatencyBreakdown(
    val turnId: String,
    val stageMs: Map<VoicePipelineStage, Double>,
    val voiceToVoiceTtfaMs: Double?,
    val cacheHit: Boolean,
    val offlineNlu: Boolean,
    val bottleneckStage: VoicePipelineStage?,
    val grade: SlaGrade,
    val recordedAtMs: Long,
) {
    val totalVoiceToVoiceMs: Double? get() = voiceToVoiceTtfaMs
    val ttfaMs: Double? get() = voiceToVoiceTtfaMs
    val withinSla: Boolean get() = grade != SlaGrade.FAIL

    /** True only for a cache-hit turn whose measured TTFA is genuinely below 1 ms. */
    val isSubMillisecondCacheHit: Boolean
        get() = cacheHit && voiceToVoiceTtfaMs != null && voiceToVoiceTtfaMs < 1.0

    fun ms(stage: VoicePipelineStage): Double? = stageMs[stage]

    fun utilization(stage: VoicePipelineStage): Double? {
        val ms = stageMs[stage] ?: return null
        return ms / stage.targetMs
    }

    fun stageStatus(stage: VoicePipelineStage): StageBudgetStatus {
        val ms = stageMs[stage] ?: return StageBudgetStatus.NOT_MEASURED
        return when {
            ms > stage.targetMs -> StageBudgetStatus.FAIL
            ms >= stage.targetMs * VOICE_LATENCY_WARN_RATIO -> StageBudgetStatus.WARN
            else -> StageBudgetStatus.PASS
        }
    }

    val failedStages: List<VoicePipelineStage>
        get() = VoicePipelineStage.entries.filter { stageStatus(it) == StageBudgetStatus.FAIL }

    val warningStages: List<VoicePipelineStage>
        get() = VoicePipelineStage.entries.filter { stageStatus(it) == StageBudgetStatus.WARN }

    val measuredStages: List<VoicePipelineStage>
        get() = VoicePipelineStage.entries.filter { stageMs.containsKey(it) }

    /** Fraction of total measured stage time attributable to the bottleneck stage. */
    val bottleneckShare: Double?
        get() {
            val stage = bottleneckStage ?: return null
            val total = stageMs.values.sum()
            if (total <= 0.0) return null
            return (stageMs[stage] ?: 0.0) / total
        }

    companion object {
        /**
         * Builds a normalized breakdown from raw stage measurements. Stage durations must be
         * finite and non-negative. Stages are stored in waterfall order.
         */
        fun create(
            turnId: String,
            stageMs: Map<VoicePipelineStage, Double>,
            cacheHit: Boolean = false,
            offlineNlu: Boolean = false,
            recordedAtMs: Long = 0L,
        ): TurnLatencyBreakdown {
            val normalized = LinkedHashMap<VoicePipelineStage, Double>()
            VoicePipelineStage.entries.forEach { stage ->
                val value = stageMs[stage] ?: return@forEach
                require(value.isFinite() && value >= 0.0) {
                    "Stage ${stage.name} latency must be finite and non-negative, was $value"
                }
                normalized[stage] = value
            }
            val ttfaStages = VoicePipelineStage.VOICE_TO_VOICE_STAGES.mapNotNull { stage ->
                normalized[stage]
            }
            val ttfa = if (ttfaStages.isEmpty()) null else ttfaStages.sum()
            val bottleneck = normalized.entries.maxWithOrNull(
                compareBy<Map.Entry<VoicePipelineStage, Double>> { it.value / it.key.targetMs }
                    .thenBy { it.value }
                    .thenByDescending { it.key.ordinal },
            )?.key
            val grade = when {
                normalized.isEmpty() -> SlaGrade.WARN
                normalized.any { (stage, ms) -> ms > stage.targetMs } -> SlaGrade.FAIL
                normalized.any { (stage, ms) -> ms >= stage.targetMs * VOICE_LATENCY_WARN_RATIO } -> SlaGrade.WARN
                else -> SlaGrade.PASS
            }
            return TurnLatencyBreakdown(
                turnId = turnId,
                stageMs = java.util.Collections.unmodifiableMap(normalized),
                voiceToVoiceTtfaMs = ttfa,
                cacheHit = cacheHit,
                offlineNlu = offlineNlu,
                bottleneckStage = bottleneck,
                grade = grade,
                recordedAtMs = recordedAtMs,
            )
        }
    }
}

/**
 * Exact rolling latency statistics for one metric.
 *
 * Percentiles use linear interpolation between closest ranks (the same definition as
 * R type 7 / NumPy's default): rank = p / 100 * (n - 1).
 */
data class LatencyStats(
    val sampleCount: Int,
    val p50Ms: Double,
    val p95Ms: Double,
    val p99Ms: Double,
    val meanMs: Double,
    val minMs: Double,
    val maxMs: Double,
    val targetMs: Double,
) {
    val p95Utilization: Double get() = p95Ms / targetMs
    val p95ExcessPercent: Double get() = ((p95Ms / targetMs) - 1.0) * 100.0
    val meetsSlaAtP95: Boolean get() = p95Ms <= targetMs
    val regressionDetected: Boolean get() = p95Ms > targetMs * VOICE_LATENCY_REGRESSION_RATIO

    val budgetStatus: SlaGrade
        get() = when {
            p95Ms > targetMs -> SlaGrade.FAIL
            p95Ms >= targetMs * VOICE_LATENCY_WARN_RATIO -> SlaGrade.WARN
            else -> SlaGrade.PASS
        }

    companion object {
        /** Returns null for an empty sample set. */
        fun fromSamples(samples: Collection<Double>, targetMs: Double): LatencyStats? {
            if (samples.isEmpty()) return null
            require(targetMs > 0.0 && targetMs.isFinite()) { "targetMs must be positive" }
            require(samples.all { it.isFinite() && it >= 0.0 }) {
                "samples must be finite and non-negative"
            }
            val sorted = samples.sorted()
            return LatencyStats(
                sampleCount = sorted.size,
                p50Ms = percentile(sorted, 50.0),
                p95Ms = percentile(sorted, 95.0),
                p99Ms = percentile(sorted, 99.0),
                meanMs = sorted.sum() / sorted.size,
                minMs = sorted.first(),
                maxMs = sorted.last(),
                targetMs = targetMs,
            )
        }

        /** Exact percentile over an already-sorted list, using linear rank interpolation. */
        fun percentile(sorted: List<Double>, percentile: Double): Double {
            require(sorted.isNotEmpty()) { "Cannot compute percentile of an empty list" }
            if (sorted.size == 1) return sorted[0]
            val clamped = percentile.coerceIn(0.0, 100.0)
            val rank = (clamped / 100.0) * (sorted.size - 1)
            val lower = floor(rank).toInt()
            val upper = ceil(rank).toInt()
            if (lower == upper) return sorted[lower]
            val fraction = rank - lower
            return sorted[lower] + (sorted[upper] - sorted[lower]) * fraction
        }
    }
}

/**
 * Rolling-p95 regression alert.
 *
 * @property stage null identifies the overall voice-to-voice TTFA metric.
 * @property excessPercent percentage above the SLA target (e.g. 32.5 = 32.5% over budget).
 */
data class LatencyRegression(
    val stage: VoicePipelineStage?,
    val p95Ms: Double,
    val targetMs: Double,
    val sampleCount: Int,
) {
    val isOverall: Boolean get() = stage == null
    val allowedMaxMs: Double get() = targetMs * VOICE_LATENCY_REGRESSION_RATIO
    val excessPercent: Double get() = ((p95Ms / targetMs) - 1.0) * 100.0
    val excessMs: Double get() = p95Ms - targetMs
    val label: String get() = stage?.name ?: OVERALL_TTFA_LABEL

    companion object {
        const val OVERALL_TTFA_LABEL: String = "VOICE_TO_VOICE_TTFA"
    }
}

/** Immutable telemetry snapshot published through [VoiceLatencyProfiler.snapshot]. */
data class VoiceLatencySnapshot(
    val windowLimit: Int,
    val windowTurnCount: Int,
    val totalTurnsRecorded: Long,
    val lastTurn: TurnLatencyBreakdown?,
    val recentTurns: List<TurnLatencyBreakdown>,
    val stageStats: Map<VoicePipelineStage, LatencyStats>,
    val overallStats: LatencyStats?,
    val regressions: List<LatencyRegression>,
    val cacheHitRate: Double,
    val offlineNluRate: Double,
    val bottleneckCounts: Map<VoicePipelineStage, Int>,
    val generatedAtMs: Long,
) {
    val windowSize: Int get() = windowTurnCount
    val hasRegression: Boolean get() = regressions.isNotEmpty()
    val regressionDetected: Boolean get() = regressions.isNotEmpty()
    val latestGrade: SlaGrade? get() = lastTurn?.grade
    val grade: SlaGrade? get() = lastTurn?.grade
    val latestVoiceToVoiceTtfaMs: Double? get() = lastTurn?.voiceToVoiceTtfaMs
    val p95VoiceToVoiceMs: Double? get() = overallStats?.p95Ms

    val regressedStages: List<VoicePipelineStage>
        get() = regressions.mapNotNull { it.stage }

    val overallRegression: LatencyRegression?
        get() = regressions.firstOrNull { it.isOverall }

    val worstStageByP95: VoicePipelineStage?
        get() = stageStats.maxByOrNull { it.value.p95Utilization }?.key

    fun statsFor(stage: VoicePipelineStage): LatencyStats? = stageStats[stage]
}

/**
 * End-to-end voice-to-voice latency waterfall profiler.
 *
 * Tracks every stage of a single voice turn with an injected monotonic clock
 * ([clockMs], defaulting to `System.nanoTime() / 1_000_000`), publishes an immutable
 * [VoiceLatencySnapshot] via [snapshot], and keeps exact rolling p50/p95/p99 statistics over
 * the last [windowSize] turns (default 100).
 *
 * Typical live usage:
 * ```
 * val id = profiler.startTurn()
 * profiler.markStage(id, VoicePipelineStage.WAKE_DETECT)
 * profiler.markStage(id, VoicePipelineStage.STT_ENDPOINT_TO_FINAL)
 * profiler.markStage(id, VoicePipelineStage.OPENAI_TTFT)
 * profiler.recordStage(id, VoicePipelineStage.TOOL_EXECUTION, 12.4)
 * profiler.markStage(id, VoicePipelineStage.FIRST_SENTENCE_CHUNK)
 * profiler.markStage(id, VoicePipelineStage.NEUTTS_TTFA)
 * profiler.markStage(id, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY)
 * val turn = profiler.finishTurn(id)
 * ```
 */
class VoiceLatencyProfiler(
    val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    val windowSize: Int = VOICE_LATENCY_DEFAULT_WINDOW,
) {
    init {
        require(windowSize > 0) { "windowSize must be positive, was $windowSize" }
    }

    private data class ActiveTurn(
        val cacheHit: Boolean,
        val offlineNlu: Boolean,
        val openedAtMs: Long,
        var lastMarkMs: Long,
        val stageMs: MutableMap<VoicePipelineStage, Double> = LinkedHashMap(),
        val stageStartMs: MutableMap<VoicePipelineStage, Long> = LinkedHashMap(),
    )

    private val lock = Any()
    private val turns = ArrayDeque<TurnLatencyBreakdown>()
    private val activeTurns = LinkedHashMap<String, ActiveTurn>()
    private var turnCounter: Long = 0L
    private var totalTurnsRecorded: Long = 0L

    private val _snapshot = MutableStateFlow(
        buildSnapshot(nowMs = clockMs(), recent = emptyList(), totalRecorded = 0L),
    )
    val snapshot: StateFlow<VoiceLatencySnapshot> = _snapshot.asStateFlow()
    val state: StateFlow<VoiceLatencySnapshot> get() = snapshot

    /** Starts an in-flight turn and returns its id. */
    fun startTurn(
        turnId: String? = null,
        cacheHit: Boolean = false,
        offlineNlu: Boolean = false,
    ): String = synchronized(lock) {
        val id = turnId ?: nextTurnId()
        require(!activeTurns.containsKey(id)) { "Turn '$id' is already active" }
        val now = clockMs()
        activeTurns[id] = ActiveTurn(
            cacheHit = cacheHit,
            offlineNlu = offlineNlu,
            openedAtMs = now,
            lastMarkMs = now,
        )
        id
    }

    /** Alias for [startTurn]. */
    fun beginTurn(
        turnId: String? = null,
        cacheHit: Boolean = false,
        offlineNlu: Boolean = false,
    ): String = startTurn(turnId, cacheHit, offlineNlu)

    /**
     * Sequentially marks the end of [stage] at [atMs]. Its duration is measured from the
     * previous stage boundary (or turn start) to [atMs]. Non-monotonic timestamps clamp at 0.
     */
    fun markStage(
        turnId: String,
        stage: VoicePipelineStage,
        atMs: Long = clockMs(),
    ): Double = synchronized(lock) {
        val turn = requireActive(turnId)
        val elapsed = (atMs - turn.lastMarkMs).coerceAtLeast(0L)
        val duration = elapsed.toDouble()
        turn.stageMs[stage] = duration
        if (atMs > turn.lastMarkMs) turn.lastMarkMs = atMs
        turn.stageStartMs.remove(stage)
        duration
    }

    /** Starts an explicitly timed stage (useful for overlapping tool / barge-in work). */
    fun beginStage(
        turnId: String,
        stage: VoicePipelineStage,
        atMs: Long = clockMs(),
    ) = synchronized(lock) {
        val turn = requireActive(turnId)
        turn.stageStartMs[stage] = atMs
    }

    /** Completes a stage started with [beginStage] and returns its duration in ms. */
    fun completeStage(
        turnId: String,
        stage: VoicePipelineStage,
        atMs: Long = clockMs(),
    ): Double = synchronized(lock) {
        val turn = requireActive(turnId)
        val start = turn.stageStartMs.remove(stage)
            ?: error("Stage ${stage.name} was not started on turn '$turnId'")
        val duration = (atMs - start).coerceAtLeast(0L).toDouble()
        turn.stageMs[stage] = duration
        duration
    }

    /** Records an externally measured stage duration in fractional milliseconds. */
    fun recordStage(
        turnId: String,
        stage: VoicePipelineStage,
        durationMs: Double,
    ) = synchronized(lock) {
        val turn = requireActive(turnId)
        require(durationMs.isFinite() && durationMs >= 0.0) {
            "Stage ${stage.name} latency must be finite and non-negative, was $durationMs"
        }
        turn.stageMs[stage] = durationMs
        turn.stageStartMs.remove(stage)
    }

    /** Records a stage duration measured in nanoseconds (kept as fractional ms). */
    fun recordStageNanos(
        turnId: String,
        stage: VoicePipelineStage,
        durationNanos: Long,
    ) = synchronized(lock) {
        require(durationNanos >= 0L) {
            "Stage ${stage.name} latency must be non-negative, was $durationNanos ns"
        }
        recordStage(turnId, stage, durationNanos / 1_000_000.0)
    }

    /** Updates cache-hit / offline-NLU flags on an active turn. */
    fun updateTurnFlags(
        turnId: String,
        cacheHit: Boolean? = null,
        offlineNlu: Boolean? = null,
    ) = synchronized(lock) {
        val current = requireActive(turnId)
        activeTurns[turnId] = current.copy(
            cacheHit = cacheHit ?: current.cacheHit,
            offlineNlu = offlineNlu ?: current.offlineNlu,
        )
    }

    /**
     * Finishes [turnId], appends it to the rolling window and publishes a new snapshot.
     * Returns null when the turn id is unknown.
     */
    fun finishTurn(
        turnId: String,
        atMs: Long = clockMs(),
    ): TurnLatencyBreakdown? = synchronized(lock) {
        val turn = activeTurns.remove(turnId) ?: return@synchronized null
        val breakdown = TurnLatencyBreakdown.create(
            turnId = turnId,
            stageMs = turn.stageMs,
            cacheHit = turn.cacheHit,
            offlineNlu = turn.offlineNlu,
            recordedAtMs = atMs,
        )
        appendAndPublish(breakdown, nowMs = atMs)
        breakdown
    }

    /** Alias for [finishTurn]. */
    fun endTurn(turnId: String, atMs: Long = clockMs()): TurnLatencyBreakdown? =
        finishTurn(turnId, atMs)

    /** Alias for [finishTurn]. */
    fun completeTurn(turnId: String, atMs: Long = clockMs()): TurnLatencyBreakdown? =
        finishTurn(turnId, atMs)

    /** Discards an active turn without adding it to the rolling window. */
    fun cancelTurn(turnId: String): Boolean = synchronized(lock) {
        activeTurns.remove(turnId) != null
    }

    /**
     * Records a complete turn directly from per-stage durations without using the active-turn
     * lifecycle. Useful for offline replay, tests and hot-path call sites that already collected
     * all stage timings.
     */
    fun recordTurn(
        stageMs: Map<VoicePipelineStage, Double>,
        cacheHit: Boolean = false,
        offlineNlu: Boolean = false,
        turnId: String? = null,
    ): TurnLatencyBreakdown = synchronized(lock) {
        val now = clockMs()
        val id = turnId ?: nextTurnId()
        val breakdown = TurnLatencyBreakdown.create(
            turnId = id,
            stageMs = stageMs,
            cacheHit = cacheHit,
            offlineNlu = offlineNlu,
            recordedAtMs = now,
        )
        appendAndPublish(breakdown, nowMs = now)
        breakdown
    }

    /** Alias for [recordTurn]. */
    fun profileTurn(
        stageMs: Map<VoicePipelineStage, Double>,
        cacheHit: Boolean = false,
        offlineNlu: Boolean = false,
        turnId: String? = null,
    ): TurnLatencyBreakdown = recordTurn(stageMs, cacheHit, offlineNlu, turnId)

    /** Alias for [recordTurn]. */
    fun recordVoiceTurn(
        stageMs: Map<VoicePipelineStage, Double>,
        cacheHit: Boolean = false,
        offlineNlu: Boolean = false,
        turnId: String? = null,
    ): TurnLatencyBreakdown = recordTurn(stageMs, cacheHit, offlineNlu, turnId)

    /** Clears the rolling window, active turns and cumulative counters. */
    fun reset() = synchronized(lock) {
        turns.clear()
        activeTurns.clear()
        totalTurnsRecorded = 0L
        turnCounter = 0L
        _snapshot.value = buildSnapshot(clockMs(), emptyList(), 0L)
    }

    /** Current snapshot value without collecting the flow. */
    fun currentSnapshot(): VoiceLatencySnapshot = snapshot.value

    /** Serializes [snapshot] (or an explicit snapshot) as a pretty-printed JSON report. */
    fun exportJson(snapshot: VoiceLatencySnapshot = this.snapshot.value): String =
        VoiceLatencyReport.toJson(snapshot)

    /** Serializes [snapshot] (or an explicit snapshot) as a Markdown report. */
    fun exportMarkdown(snapshot: VoiceLatencySnapshot = this.snapshot.value): String =
        VoiceLatencyReport.toMarkdown(snapshot)

    fun toJsonReport(snapshot: VoiceLatencySnapshot = this.snapshot.value): String =
        exportJson(snapshot)

    fun toMarkdownReport(snapshot: VoiceLatencySnapshot = this.snapshot.value): String =
        exportMarkdown(snapshot)

    private fun nextTurnId(): String {
        turnCounter += 1L
        return "turn-$turnCounter"
    }

    private fun requireActive(turnId: String): ActiveTurn =
        activeTurns[turnId] ?: error("No active turn with id '$turnId'")

    private fun appendAndPublish(breakdown: TurnLatencyBreakdown, nowMs: Long) {
        turns.addLast(breakdown)
        while (turns.size > windowSize) turns.removeFirst()
        totalTurnsRecorded += 1L
        _snapshot.value = buildSnapshot(nowMs, turns.toList(), totalTurnsRecorded)
    }

    private fun buildSnapshot(
        nowMs: Long,
        recent: List<TurnLatencyBreakdown>,
        totalRecorded: Long,
    ): VoiceLatencySnapshot {
        val stageStats = LinkedHashMap<VoicePipelineStage, LatencyStats>()
        VoicePipelineStage.entries.forEach { stage ->
            val samples = recent.mapNotNull { it.stageMs[stage] }
            LatencyStats.fromSamples(samples, stage.targetMs)?.let { stageStats[stage] = it }
        }
        val overallStats = LatencyStats.fromSamples(
            samples = recent.mapNotNull { it.voiceToVoiceTtfaMs },
            targetMs = VoicePipelineStage.VOICE_TO_VOICE_TARGET_MS,
        )

        val regressions = mutableListOf<LatencyRegression>()
        VoicePipelineStage.entries.forEach { stage ->
            val stats = stageStats[stage] ?: return@forEach
            if (stats.regressionDetected) {
                regressions += LatencyRegression(
                    stage = stage,
                    p95Ms = stats.p95Ms,
                    targetMs = stats.targetMs,
                    sampleCount = stats.sampleCount,
                )
            }
        }
        if (overallStats != null && overallStats.regressionDetected) {
            regressions += LatencyRegression(
                stage = null,
                p95Ms = overallStats.p95Ms,
                targetMs = overallStats.targetMs,
                sampleCount = overallStats.sampleCount,
            )
        }

        val count = recent.size
        val cacheRate = if (count == 0) 0.0 else recent.count { it.cacheHit }.toDouble() / count
        val offlineRate = if (count == 0) 0.0 else recent.count { it.offlineNlu }.toDouble() / count
        val bottleneckCounts = LinkedHashMap<VoicePipelineStage, Int>()
        VoicePipelineStage.entries.forEach { stage ->
            val hits = recent.count { it.bottleneckStage == stage }
            if (hits > 0) bottleneckCounts[stage] = hits
        }

        return VoiceLatencySnapshot(
            windowLimit = windowSize,
            windowTurnCount = count,
            totalTurnsRecorded = totalRecorded,
            lastTurn = recent.lastOrNull(),
            recentTurns = recent,
            stageStats = java.util.Collections.unmodifiableMap(stageStats),
            overallStats = overallStats,
            regressions = regressions.toList(),
            cacheHitRate = cacheRate,
            offlineNluRate = offlineRate,
            bottleneckCounts = java.util.Collections.unmodifiableMap(bottleneckCounts),
            generatedAtMs = nowMs,
        )
    }
}

/** JSON / Markdown report exporters for [VoiceLatencySnapshot]. */
object VoiceLatencyReport {
    private val prettyJson = Json { prettyPrint = true }

    fun toJson(snapshot: VoiceLatencySnapshot): String {
        val root = buildJsonObject {
            put("schemaVersion", 1)
            put("generatedAtMs", snapshot.generatedAtMs)
            putJsonObject("window") {
                put("limit", snapshot.windowLimit)
                put("size", snapshot.windowTurnCount)
                put("totalTurnsRecorded", snapshot.totalTurnsRecorded)
            }
            put("grade", snapshot.latestGrade?.name ?: "NONE")
            put("regressionDetected", snapshot.hasRegression)
            put("cacheHitRate", snapshot.cacheHitRate)
            put("offlineNluRate", snapshot.offlineNluRate)
            put(
                "latestTurn",
                snapshot.lastTurn?.let { turnToJson(it) } ?: JsonNull,
            )
            putJsonObject("rolling") {
                put("overallTargetMs", VoicePipelineStage.VOICE_TO_VOICE_TARGET_MS)
                put(
                    "overall",
                    snapshot.overallStats?.let { statsToJson(it) } ?: JsonNull,
                )
                putJsonObject("stages") {
                    snapshot.stageStats.forEach { (stage, stats) ->
                        put(stage.name, statsToJson(stats))
                    }
                }
            }
            putJsonArray("regressions") {
                snapshot.regressions.forEach { regression ->
                    add(buildJsonObject {
                        put("stage", regression.stage?.name ?: LatencyRegression.OVERALL_TTFA_LABEL)
                        put("isOverall", regression.isOverall)
                        put("p95Ms", regression.p95Ms)
                        put("targetMs", regression.targetMs)
                        put("allowedMaxMs", regression.allowedMaxMs)
                        put("excessPercent", regression.excessPercent)
                        put("excessMs", regression.excessMs)
                        put("sampleCount", regression.sampleCount)
                    })
                }
            }
            putJsonObject("bottleneckCounts") {
                snapshot.bottleneckCounts.forEach { (stage, hits) ->
                    put(stage.name, hits)
                }
            }
            putJsonArray("recentTurns") {
                snapshot.recentTurns.forEach { add(turnToJson(it)) }
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    fun toMarkdown(snapshot: VoiceLatencySnapshot): String = buildString {
        val latest = snapshot.lastTurn
        appendLine("# Voice Latency Waterfall Report")
        appendLine()
        appendLine("- **Generated at:** ${snapshot.generatedAtMs} ms (monotonic)")
        appendLine(
            "- **Rolling window:** ${snapshot.windowTurnCount}/${snapshot.windowLimit} turns " +
                "(total recorded: ${snapshot.totalTurnsRecorded})",
        )
        appendLine("- **Latest grade:** ${latest?.grade?.name ?: "NONE"}")
        appendLine(
            "- **Latest voice-to-voice TTFA:** ${formatMs(latest?.voiceToVoiceTtfaMs)} " +
                "(target ${formatMs(VoicePipelineStage.VOICE_TO_VOICE_TARGET_MS)} ms)",
        )
        appendLine(
            "- **Latest turn:** ${escapeMarkdown(latest?.turnId ?: "n/a")} | " +
                "cache hit: ${yesNo(latest?.cacheHit)} | offline NLU: ${yesNo(latest?.offlineNlu)} | " +
                "bottleneck: ${latest?.bottleneckStage?.name ?: "n/a"}",
        )
        appendLine(
            "- **Cache hit rate:** ${formatPercent(snapshot.cacheHitRate)} | " +
                "**Offline NLU rate:** ${formatPercent(snapshot.offlineNluRate)}",
        )
        appendLine(
            "- **Regression alerts:** ${if (snapshot.hasRegression) snapshot.regressions.size.toString() else "none"}",
        )
        appendLine()
        appendLine("## Rolling Latency (last ${snapshot.windowTurnCount} turns)")
        appendLine()
        appendLine(
            "| Stage | Target ms | Latest ms | P50 ms | P95 ms | P99 ms | Mean ms | Min ms | Max ms | P95 Budget |",
        )
        appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |")
        VoicePipelineStage.entries.forEach { stage ->
            val stats = snapshot.stageStats[stage]
            val latestMs = latest?.ms(stage)
            appendLine(
                "| ${stage.name} | ${formatMs(stage.targetMs)} | ${formatMs(latestMs)} | " +
                    "${formatMs(stats?.p50Ms)} | ${formatMs(stats?.p95Ms)} | " +
                    "${formatMs(stats?.p99Ms)} | ${formatMs(stats?.meanMs)} | " +
                    "${formatMs(stats?.minMs)} | ${formatMs(stats?.maxMs)} | " +
                    "${stats?.budgetStatus?.name ?: "N/A"} |",
            )
        }
        val overall = snapshot.overallStats
        appendLine(
            "| **VOICE_TO_VOICE_TTFA** | ${formatMs(VoicePipelineStage.VOICE_TO_VOICE_TARGET_MS)} | " +
                "${formatMs(latest?.voiceToVoiceTtfaMs)} | ${formatMs(overall?.p50Ms)} | " +
                "${formatMs(overall?.p95Ms)} | ${formatMs(overall?.p99Ms)} | " +
                "${formatMs(overall?.meanMs)} | ${formatMs(overall?.minMs)} | " +
                "${formatMs(overall?.maxMs)} | ${overall?.budgetStatus?.name ?: "N/A"} |",
        )
        appendLine()
        appendLine("## Bottleneck Distribution")
        appendLine()
        if (snapshot.bottleneckCounts.isEmpty()) {
            appendLine("- No turns recorded.")
        } else {
            snapshot.bottleneckCounts.forEach { (stage, hits) ->
                appendLine("- ${stage.name}: $hits turn(s)")
            }
        }
        appendLine()
        appendLine("## SLA Regression Alerts (>25% over budget at P95)")
        appendLine()
        if (snapshot.regressions.isEmpty()) {
            appendLine("- None detected.")
        } else {
            appendLine("| Metric | P95 ms | Target ms | Allowed max ms | Excess | Samples |")
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: |")
            snapshot.regressions.forEach { regression ->
                appendLine(
                    "| ${regression.label} | ${formatMs(regression.p95Ms)} | " +
                        "${formatMs(regression.targetMs)} | ${formatMs(regression.allowedMaxMs)} | " +
                        "+${formatPercent(regression.excessPercent / 100.0)} | ${regression.sampleCount} |",
                )
            }
        }
    }

    private fun turnToJson(turn: TurnLatencyBreakdown): JsonObject = buildJsonObject {
        put("turnId", turn.turnId)
        put("grade", turn.grade.name)
        put(
            "voiceToVoiceTtfaMs",
            turn.voiceToVoiceTtfaMs?.let { JsonPrimitive(it) } ?: JsonNull,
        )
        put("cacheHit", turn.cacheHit)
        put("offlineNlu", turn.offlineNlu)
        put(
            "bottleneckStage",
            turn.bottleneckStage?.let { JsonPrimitive(it.name) } ?: JsonNull,
        )
        put("recordedAtMs", turn.recordedAtMs)
        putJsonObject("stages") {
            VoicePipelineStage.entries.forEach { stage ->
                val ms = turn.stageMs[stage] ?: return@forEach
                put(stage.name, buildJsonObject {
                    put("ms", ms)
                    put("targetMs", stage.targetMs)
                    put("status", turn.stageStatus(stage).name)
                })
            }
        }
    }

    private fun statsToJson(stats: LatencyStats): JsonObject = buildJsonObject {
        put("sampleCount", stats.sampleCount)
        put("p50Ms", stats.p50Ms)
        put("p95Ms", stats.p95Ms)
        put("p99Ms", stats.p99Ms)
        put("meanMs", stats.meanMs)
        put("minMs", stats.minMs)
        put("maxMs", stats.maxMs)
        put("targetMs", stats.targetMs)
        put("p95BudgetStatus", stats.budgetStatus.name)
        put("regressionDetected", stats.regressionDetected)
    }

    private fun formatMs(value: Double?): String =
        if (value == null) "n/a" else String.format(Locale.US, "%.2f", value)

    private fun formatPercent(fraction: Double): String =
        String.format(Locale.US, "%.1f%%", fraction * 100.0)

    private fun yesNo(value: Boolean?): String = when (value) {
        true -> "yes"
        false -> "no"
        null -> "n/a"
    }

    private fun escapeMarkdown(text: String): String =
        text.replace("|", "\\|").replace("\n", " ")
}

/** Convenience extension: JSON report for this snapshot. */
fun VoiceLatencySnapshot.toJsonReport(): String = VoiceLatencyReport.toJson(this)

/** Convenience extension: Markdown report for this snapshot. */
fun VoiceLatencySnapshot.toMarkdownReport(): String = VoiceLatencyReport.toMarkdown(this)
