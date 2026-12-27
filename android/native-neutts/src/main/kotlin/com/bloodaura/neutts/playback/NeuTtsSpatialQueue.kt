package com.bloodaura.neutts.playback

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// ── Priority lanes ───────────────────────────────────────────────────────────

/**
 * Priority lanes for NeuTTS spatial utterances.
 *
 * Declaration order is significant: earlier entries preempt later lanes. Only
 * [EMERGENCY_ALERT] starts immediately and cancels whatever is currently
 * playing; the remaining lanes drain in priority order and FIFO within a lane.
 *
 * [NOTIFICATION_WHISPER] and [AMBIENT_NARRATION] are the low-priority lanes
 * whose entries may be silently dropped once they exceed their
 * [QueuedUtterance.maxStaleMs] lifetime.
 */
@Serializable
enum class UtterancePriority {
    EMERGENCY_ALERT,
    BARGE_IN_RESPONSE,
    USER_DIALOGUE,
    NOTIFICATION_WHISPER,
    AMBIENT_NARRATION;

    /** True only for the lane that preempts current playback immediately. */
    val isEmergency: Boolean
        get() = this == EMERGENCY_ALERT

    /** Low-priority lanes that may be discarded when stale. */
    val canBeDroppedWhenStale: Boolean
        get() = this == NOTIFICATION_WHISPER || this == AMBIENT_NARRATION

    /** Numeric weight where a larger value means a more important lane. */
    val weight: Int
        get() = values().lastIndex - ordinal

    /** True when this lane is strictly more important than [other]. */
    fun outranks(other: UtterancePriority): Boolean = ordinal < other.ordinal
}

// ── Spatial anchors & stereo gains ───────────────────────────────────────────

/**
 * Stereo gains computed for XREAL Aura's Bose open-ear speakers.
 *
 * Constant-power panning guarantees `left^2 + right^2 == distanceAttenuation^2`
 * so moving an utterance across the sound stage never changes perceived
 * loudness. [left] and [right] already include both pan law and distance
 * attenuation.
 */
@Serializable
data class SpatialStereoGains(
    val left: Float,
    val right: Float,
    val distanceAttenuation: Float = 1f,
    val azimuthDeg: Float = 0f,
    val distanceMeters: Float = 0f,
) {
    val leftGain: Float get() = left
    val rightGain: Float get() = right

    /** Sum of squared channel gains (equals `distanceAttenuation^2`). */
    val totalPower: Float get() = left * left + right * right

    /** Applies an output master gain without altering geometric attenuation. */
    fun withMasterGain(masterGain: Float): SpatialStereoGains {
        val gain = if (masterGain.isNaN()) 0f else masterGain.coerceIn(0f, 1f)
        return copy(left = left * gain, right = right * gain)
    }
}

/**
 * Spatial anchor describing where a synthesized utterance should appear from
 * the listener's perspective. Anchors are JSON-serializable so a queue can be
 * handed across the voice IPC boundary or persisted with a session snapshot.
 */
@Serializable
sealed class SpatialVoiceAnchor {

    /**
     * Computes stereo left/right gains for a listener at
     * `(listenerX, listenerY, listenerZ)` facing [listenerYawDeg] degrees
     * clockwise from canonical `-Z` (+X is the listener's right, +Y is up).
     */
    abstract fun stereoGains(
        listenerX: Float = 0f,
        listenerY: Float = 0f,
        listenerZ: Float = 0f,
        listenerYawDeg: Float = 0f,
    ): SpatialStereoGains

    /** Fixed to the head centre: equal-power stereo, no distance attenuation. */
    @Serializable
    @SerialName("HEAD_LOCKED_CENTER")
    data object HeadLockedCenter : SpatialVoiceAnchor() {
        override fun stereoGains(
            listenerX: Float,
            listenerY: Float,
            listenerZ: Float,
            listenerYawDeg: Float,
        ): SpatialStereoGains {
            val (left, right) = SpatialVoiceAnchor.constantPowerPan(0f)
            return SpatialStereoGains(
                left = left,
                right = right,
                distanceAttenuation = 1f,
                azimuthDeg = 0f,
                distanceMeters = 0f,
            )
        }
    }

    /**
     * Pinned to a point in room space (metres, canonical +X right / +Y up /
     * +Z forward). The source is panned relative to the listener pose and
     * attenuated with an inverse-distance model.
     */
    @Serializable
    @SerialName("VOICE_ORB_WORLD")
    data class VoiceOrbWorld(
        val x: Float,
        val y: Float,
        val z: Float,
    ) : SpatialVoiceAnchor() {
        override fun stereoGains(
            listenerX: Float,
            listenerY: Float,
            listenerZ: Float,
            listenerYawDeg: Float,
        ): SpatialStereoGains {
            val dx = x - listenerX
            val dy = y - listenerY
            val dz = z - listenerZ
            val distance = sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
            // Listener forward is -Z rotated clockwise by yaw around +Y.
            val yawRad = Math.toRadians(listenerYawDeg.toDouble())
            val dxD = dx.toDouble()
            val dzD = dz.toDouble()
            val forward = dxD * sin(yawRad) - dzD * cos(yawRad)
            val right = dxD * cos(yawRad) + dzD * sin(yawRad)
            val azimuthDeg = Math.toDegrees(atan2(right, forward)).toFloat()
            return gainsFor(azimuthDeg = azimuthDeg, distanceMeters = distance)
        }
    }

    /**
     * Anchored to a spatial window panel. Pan comes from the panel's azimuth
     * relative to the listener and loudness from its distance in metres.
     */
    @Serializable
    @SerialName("PANEL_ANCHORED")
    data class PanelAnchored(
        val windowId: String,
        val azimuthDeg: Float,
        val distanceMeters: Float,
    ) : SpatialVoiceAnchor() {
        override fun stereoGains(
            listenerX: Float,
            listenerY: Float,
            listenerZ: Float,
            listenerYawDeg: Float,
        ): SpatialStereoGains = gainsFor(azimuthDeg = azimuthDeg, distanceMeters = distanceMeters)
    }

    /** Close-whisper at the left ear with a small constant-power bleed right. */
    @Serializable
    @SerialName("EAR_WHISPER_LEFT")
    data object EarWhisperLeft : SpatialVoiceAnchor() {
        override fun stereoGains(
            listenerX: Float,
            listenerY: Float,
            listenerZ: Float,
            listenerYawDeg: Float,
        ): SpatialStereoGains = earWhisperGains(leftEar = true)
    }

    /** Close-whisper at the right ear with a small constant-power bleed left. */
    @Serializable
    @SerialName("EAR_WHISPER_RIGHT")
    data object EarWhisperRight : SpatialVoiceAnchor() {
        override fun stereoGains(
            listenerX: Float,
            listenerY: Float,
            listenerZ: Float,
            listenerYawDeg: Float,
        ): SpatialStereoGains = earWhisperGains(leftEar = false)
    }

    companion object {
        /** Near-field reference distance in metres; no attenuation inside it. */
        const val REFERENCE_DISTANCE_METERS: Float = 1f

        /** Beyond this distance an anchor is fully attenuated. */
        const val MAX_DISTANCE_METERS: Float = 20f

        /** Crosstalk sent to the opposite ear during an ear whisper. */
        const val EAR_WHISPER_BLEED: Float = 0.15f

        val HEAD_LOCKED_CENTER: SpatialVoiceAnchor = SpatialVoiceAnchor.HeadLockedCenter
        val EAR_WHISPER_LEFT: SpatialVoiceAnchor = SpatialVoiceAnchor.EarWhisperLeft
        val EAR_WHISPER_RIGHT: SpatialVoiceAnchor = SpatialVoiceAnchor.EarWhisperRight

        fun voiceOrbWorld(x: Float, y: Float, z: Float): SpatialVoiceAnchor =
            VoiceOrbWorld(x = x, y = y, z = z)

        fun panelAnchored(
            windowId: String,
            azimuthDeg: Float,
            distanceMeters: Float,
        ): SpatialVoiceAnchor = PanelAnchored(
            windowId = windowId,
            azimuthDeg = azimuthDeg,
            distanceMeters = distanceMeters,
        )

        /**
         * Inverse-distance attenuation clamped to `0..1`: unity at or inside
         * [REFERENCE_DISTANCE_METERS], inverse linear from 1 m to 20 m, and
         * silent at or beyond [MAX_DISTANCE_METERS].
         */
        fun distanceAttenuation(distanceMeters: Float): Float {
            if (distanceMeters.isNaN()) return 0f
            val distance = distanceMeters.coerceAtLeast(0f)
            if (distance <= REFERENCE_DISTANCE_METERS) return 1f
            if (distance >= MAX_DISTANCE_METERS) return 0f
            return (REFERENCE_DISTANCE_METERS / distance).coerceIn(0f, 1f)
        }

        /** Maps an azimuth in degrees to a constant-power pan in `-1..1`. */
        fun azimuthToPan(azimuthDeg: Float): Float {
            if (!azimuthDeg.isFinite()) return 0f
            return sin(Math.toRadians(azimuthDeg.toDouble())).toFloat().coerceIn(-1f, 1f)
        }

        /**
         * Constant-power pan law. `pan = -1` is hard left, `0` is centre
         * (`0.707, 0.707`) and `+1` is hard right. Always satisfies
         * `left^2 + right^2 == 1`.
         */
        fun constantPowerPan(pan: Float): Pair<Float, Float> {
            val clamped = if (pan.isNaN()) 0f else pan.coerceIn(-1f, 1f)
            val angle = (clamped.toDouble() + 1.0) * (PI / 4.0)
            val left = cos(angle).toFloat().coerceIn(0f, 1f)
            val right = sin(angle).toFloat().coerceIn(0f, 1f)
            return left to right
        }
    }
}

private fun gainsFor(azimuthDeg: Float, distanceMeters: Float): SpatialStereoGains {
    val safeDistance = if (distanceMeters.isNaN()) 0f else distanceMeters.coerceAtLeast(0f)
    val attenuation = SpatialVoiceAnchor.distanceAttenuation(safeDistance)
    val (left, right) = SpatialVoiceAnchor.constantPowerPan(
        SpatialVoiceAnchor.azimuthToPan(azimuthDeg),
    )
    return SpatialStereoGains(
        left = left * attenuation,
        right = right * attenuation,
        distanceAttenuation = attenuation,
        azimuthDeg = azimuthDeg,
        distanceMeters = safeDistance,
    )
}

private fun earWhisperGains(leftEar: Boolean): SpatialStereoGains {
    val bleed = SpatialVoiceAnchor.EAR_WHISPER_BLEED
    val main = sqrt((1f - bleed * bleed).toDouble()).toFloat()
    return SpatialStereoGains(
        left = if (leftEar) main else bleed,
        right = if (leftEar) bleed else main,
        distanceAttenuation = 1f,
        azimuthDeg = if (leftEar) -90f else 90f,
        distanceMeters = 0f,
    )
}

// ── Queued utterance ─────────────────────────────────────────────────────────

/**
 * A single utterance waiting to be spoken by NeuTTS Mini 1.
 *
 * @param createdAtMs Epoch timestamp when the utterance was generated/queued.
 * @param maxStaleMs Maximum age before a low-priority notification/ambient
 *   utterance is dropped automatically. Values `<= 0` disable staleness;
 *   higher-priority lanes are never dropped as stale.
 * @param sequenceId Optional multi-voice dialogue sequence id populated by
 *   [NeuTtsSpatialQueue.enqueueDialogue].
 * @param sequenceIndex Zero-based turn index within [sequenceId].
 */
@Serializable
data class QueuedUtterance(
    val id: String,
    val text: String,
    val voiceId: String,
    val language: String,
    val priority: UtterancePriority,
    val anchor: SpatialVoiceAnchor,
    val speechRate: Float = 1f,
    val interruptible: Boolean = true,
    val createdAtMs: Long = 0L,
    val maxStaleMs: Long = DEFAULT_MAX_STALE_MS,
    val sequenceId: String? = null,
    val sequenceIndex: Int = 0,
) {
    init {
        require(id.isNotBlank()) { "Utterance id must not be blank" }
    }

    /** Speech rate clamped to the NeuTTS supported `0.5x..2.0x` range. */
    val effectiveSpeechRate: Float
        get() = speechRate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)

    val isEmergency: Boolean get() = priority.isEmergency

    fun ageMs(nowMs: Long): Long = nowMs - createdAtMs

    /**
     * True when this is a low-priority lane, [maxStaleMs] is enabled and the
     * utterance has been delayed strictly past that age. Future timestamps are
     * treated as fresh.
     */
    fun isStale(nowMs: Long): Boolean {
        if (!priority.canBeDroppedWhenStale) return false
        if (maxStaleMs <= 0L) return false
        return ageMs(nowMs) > maxStaleMs
    }

    fun gains(): SpatialStereoGains = anchor.stereoGains()

    fun gains(
        listenerX: Float,
        listenerY: Float,
        listenerZ: Float,
        listenerYawDeg: Float,
    ): SpatialStereoGains = anchor.stereoGains(listenerX, listenerY, listenerZ, listenerYawDeg)

    companion object {
        const val DEFAULT_MAX_STALE_MS: Long = 4_000L
        const val MIN_SPEECH_RATE: Float = 0.5f
        const val MAX_SPEECH_RATE: Float = 2.0f
    }
}

// ── Barge-in ─────────────────────────────────────────────────────────────────

/** Canonical reasons a barge-in may be triggered. */
enum class BargeInReason(val wireName: String) {
    USER_SPEECH("user_speech"),
    BARGE_IN_RESPONSE("barge_in_response"),
    WAKE_WORD("wake_word"),
    EMERGENCY_ALERT("emergency_alert"),
    MANUAL("manual"),
    PHONE_CALL("phone_call"),
}

/**
 * Immutable record of one instantaneous barge-in interruption.
 *
 * [stopLatencyMicros] measures the in-memory cancellation + queue flush path;
 * the XREAL Aura fast audio path is expected to complete it under 10 ms.
 */
@Serializable
data class BargeInEvent(
    val reason: String,
    val timestampMs: Long,
    val stopLatencyMicros: Long,
    val stopLatencyMs: Float,
    val within10MsBudget: Boolean,
    val cancelledUtteranceId: String? = null,
    val cancelledPriority: UtterancePriority? = null,
    val flushedQueuedCount: Int = 0,
    val preservedEmergencyCount: Int = 0,
    val preservedNonInterruptibleCount: Int = 0,
) {
    val totalPreservedCount: Int
        get() = preservedEmergencyCount + preservedNonInterruptibleCount
}

// ── Multi-voice dialogue sequencing ──────────────────────────────────────────

/** One turn in a chained multi-voice dialogue (e.g. amelia → haruka → oscar). */
data class DialogueTurn(
    val voiceId: String,
    val text: String,
    val language: String = "en",
    val anchor: SpatialVoiceAnchor = SpatialVoiceAnchor.HeadLockedCenter,
    val speechRate: Float = 1f,
    val priority: UtterancePriority = UtterancePriority.USER_DIALOGUE,
    val interruptible: Boolean = true,
    val maxStaleMs: Long = QueuedUtterance.DEFAULT_MAX_STALE_MS,
)

/** Result of enqueuing a chained multi-voice dialogue sequence. */
data class DialogueSequence(
    val sequenceId: String,
    val utterances: List<QueuedUtterance>,
    val interTurnGapMs: Long,
    val declickRampSamples: Int = NeuTtsSpatialQueue.DEFAULT_DECLICK_RAMP_SAMPLES,
) {
    val turnCount: Int get() = utterances.size

    val speakers: List<String> get() = utterances.map { it.voiceId }

    val isMultiVoice: Boolean get() = speakers.distinct().size > 1

    val totalInterTurnGapMs: Long
        get() = if (utterances.size <= 1) 0L else interTurnGapMs * (utterances.size - 1)

    val declickRampDurationMs: Float
        get() = NeuTtsSpatialQueue.declickRampDurationMs(declickRampSamples)
}

/**
 * Applies a linear 5 ms-scale de-click fade to the tail of 24 kHz mono PCM.
 *
 * Returns a new array; [pcm] is never mutated. With the default 120-sample
 * ramp at 24 kHz the fade spans exactly 5 ms, ending at zero on the final
 * sample. A ramp of `0` (or negative) returns an unchanged copy.
 */
fun declickFadeOut(
    pcm: FloatArray,
    rampSamples: Int = NeuTtsSpatialQueue.DEFAULT_DECLICK_RAMP_SAMPLES,
): FloatArray {
    val faded = pcm.copyOf()
    if (faded.isEmpty() || rampSamples <= 0) return faded
    val ramp = minOf(rampSamples, faded.size)
    val start = faded.size - ramp
    if (ramp == 1) {
        faded[start] = 0f
        return faded
    }
    val denominator = (ramp - 1).toFloat()
    for (i in 0 until ramp) {
        val gain = 1f - i.toFloat() / denominator
        faded[start + i] = faded[start + i] * gain
    }
    return faded
}

// ── Queue state ──────────────────────────────────────────────────────────────

/** Immutable snapshot emitted through [NeuTtsSpatialQueue.state]. */
data class SpatialQueueState(
    val current: QueuedUtterance? = null,
    val queued: List<QueuedUtterance> = emptyList(),
    val paused: Boolean = false,
    val interTurnGapMs: Long = NeuTtsSpatialQueue.DEFAULT_INTER_TURN_GAP_MS,
    val declickRampSamples: Int = NeuTtsSpatialQueue.DEFAULT_DECLICK_RAMP_SAMPLES,
    val currentGains: SpatialStereoGains? = null,
    val interTurnGapRemainingMs: Long = 0L,
    val lastCompleted: QueuedUtterance? = null,
    val lastPreempted: QueuedUtterance? = null,
    val lastBargeIn: BargeInEvent? = null,
    val lastDialogue: DialogueSequence? = null,
    val enqueuedCount: Long = 0L,
    val startedCount: Long = 0L,
    val completedCount: Long = 0L,
    val droppedStaleCount: Long = 0L,
    val preemptionCount: Long = 0L,
    val bargeInCount: Long = 0L,
    val flushedOnBargeInCount: Long = 0L,
    val lastBargeInLatencyMicros: Long = 0L,
    val maxBargeInLatencyMicros: Long = 0L,
    val bargeInUnder10MsCount: Long = 0L,
) {
    val isIdle: Boolean get() = current == null
    val isPlaying: Boolean get() = current != null && !paused
    val isEmpty: Boolean get() = current == null && queued.isEmpty()
    val pendingCount: Int get() = queued.size
    val lastBargeInLatencyMs: Float get() = lastBargeInLatencyMicros / 1000f
    val lastBargeInWithin10Ms: Boolean
        get() = bargeInCount > 0L &&
            lastBargeInLatencyMicros < NeuTtsSpatialQueue.BARGE_IN_BUDGET_MICROS
}

// ── Scheduler ────────────────────────────────────────────────────────────────

/**
 * Multi-voice priority scheduler, barge-in controller and spatial anchor
 * mixer for NeuTTS Mini 1 playback on XREAL Aura.
 *
 * Key behaviours:
 * - Priority lanes ordered `EMERGENCY_ALERT` → `BARGE_IN_RESPONSE` →
 *   `USER_DIALOGUE` → `NOTIFICATION_WHISPER` → `AMBIENT_NARRATION`, FIFO
 *   within each lane.
 * - `EMERGENCY_ALERT` utterances enqueued via [enqueue] preempt immediately
 *   (when idle they become current right away; while another non-emergency is
 *   playing they cancel it and become current).
 * - Stale low-priority notifications/ambient narration past `maxStaleMs` are
 *   dropped automatically on enqueue, dequeue, completion and [pruneStale].
 * - [bargeIn] cancels current playback, flushes interruptible queued items
 *   while preserving queued `EMERGENCY_ALERT` (and non-interruptible) items,
 *   records sub-10 ms latency metrics and emits a [BargeInEvent].
 * - [enqueueDialogue] chains speakers with a configurable inter-turn gap (ms)
 *   and [declickFadeOut] provides the 24 kHz tail ramp for click-free cuts.
 *
 * All state transitions are serialized on one lock, so the scheduler is safe
 * to drive from audio, UI and voice-recognition threads concurrently.
 */
class NeuTtsSpatialQueue(
    val interTurnGapMs: Long = DEFAULT_INTER_TURN_GAP_MS,
    val declickRampSamples: Int = DEFAULT_DECLICK_RAMP_SAMPLES,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(interTurnGapMs >= 0L) {
            "interTurnGapMs must be >= 0, was $interTurnGapMs"
        }
        require(declickRampSamples >= 0) {
            "declickRampSamples must be >= 0, was $declickRampSamples"
        }
    }

    private data class PendingEntry(
        val utterance: QueuedUtterance,
        val sequence: Long,
    )

    private val lock = Any()
    private var pending = mutableListOf<PendingEntry>()
    private var current: QueuedUtterance? = null
    private var paused: Boolean = false
    private var nextEnqueueSequence: Long = 0L

    private val sequenceGapMs = mutableMapOf<String, Long>()
    private val sequenceResumeAtMs = mutableMapOf<String, Long>()
    private var sequenceCounter: Long = 0L

    private var lastCompleted: QueuedUtterance? = null
    private var lastPreempted: QueuedUtterance? = null
    private var lastBargeInEvent: BargeInEvent? = null
    private var lastDialogue: DialogueSequence? = null

    private var enqueuedCount: Long = 0L
    private var startedCount: Long = 0L
    private var completedCount: Long = 0L
    private var droppedStaleCount: Long = 0L
    private var preemptionCount: Long = 0L
    private var bargeInCount: Long = 0L
    private var flushedOnBargeInCount: Long = 0L
    private var lastBargeInLatencyMicros: Long = 0L
    private var maxBargeInLatencyMicros: Long = 0L
    private var bargeInUnder10MsCount: Long = 0L

    private val bargeInLog = mutableListOf<BargeInEvent>()

    private val _state = MutableStateFlow(
        SpatialQueueState(
            interTurnGapMs = interTurnGapMs,
            declickRampSamples = declickRampSamples,
        ),
    )
    val state: StateFlow<SpatialQueueState> = _state.asStateFlow()

    private val _bargeInEvents = MutableSharedFlow<BargeInEvent>(
        replay = 1,
        extraBufferCapacity = 16,
    )
    val bargeInEvents: SharedFlow<BargeInEvent> = _bargeInEvents.asSharedFlow()

    /** Recent [BargeInEvent] records (newest last, capped at [MAX_BARGE_IN_HISTORY]). */
    val bargeInHistory: List<BargeInEvent>
        get() = synchronized(lock) { bargeInLog.toList() }

    val currentUtterance: QueuedUtterance?
        get() = state.value.current

    // ── Queueing ────────────────────────────────────────────────────────────

    /**
     * Enqueues [utterance] at [nowMs].
     *
     * @return `false` if it was dropped as stale (low-priority lanes only) or
     *   if an utterance with the same id is already queued/playing. Emergency
     *   alerts are promoted to current immediately.
     */
    fun enqueue(utterance: QueuedUtterance, nowMs: Long = clock()): Boolean = synchronized(lock) {
        pruneStaleLocked(nowMs)
        val accepted = enqueueLocked(utterance, nowMs)
        publishLocked(nowMs)
        accepted
    }

    /** Alias for [enqueue] matching the queue/dequeue scheduler naming. */
    fun queue(utterance: QueuedUtterance, nowMs: Long = clock()): Boolean =
        enqueue(utterance = utterance, nowMs = nowMs)

    /** Enqueues every utterance in order and returns how many were accepted. */
    fun enqueueAll(utterances: List<QueuedUtterance>, nowMs: Long = clock()): Int =
        synchronized(lock) {
            pruneStaleLocked(nowMs)
            var accepted = 0
            for (utterance in utterances) {
                if (enqueueLocked(utterance, nowMs)) accepted++
            }
            publishLocked(nowMs)
            accepted
        }

    /**
     * Enqueues a chained multi-voice dialogue where turn `n + 1` becomes
     * eligible only after turn `n` completes plus [interTurnGapMs].
     */
    fun enqueueDialogue(
        turns: List<DialogueTurn>,
        interTurnGapMs: Long = this.interTurnGapMs,
        declickRampSamples: Int = this.declickRampSamples,
        createdAtMs: Long = clock(),
        nowMs: Long = createdAtMs,
        sequenceId: String? = null,
    ): DialogueSequence {
        require(turns.isNotEmpty()) { "Dialogue requires at least one turn" }
        require(interTurnGapMs >= 0L) {
            "interTurnGapMs must be >= 0, was $interTurnGapMs"
        }
        require(declickRampSamples >= 0) {
            "declickRampSamples must be >= 0, was $declickRampSamples"
        }
        return synchronized(lock) {
            val id = sequenceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: "dialogue-${++sequenceCounter}"
            pruneStaleLocked(nowMs)
            val utterances = turns.mapIndexed { index, turn ->
                QueuedUtterance(
                    id = "$id#$index",
                    text = turn.text,
                    voiceId = turn.voiceId,
                    language = turn.language,
                    priority = turn.priority,
                    anchor = turn.anchor,
                    speechRate = turn.speechRate,
                    interruptible = turn.interruptible,
                    createdAtMs = createdAtMs,
                    maxStaleMs = turn.maxStaleMs,
                    sequenceId = id,
                    sequenceIndex = index,
                )
            }
            sequenceGapMs[id] = interTurnGapMs
            for (utterance in utterances) {
                enqueueLocked(utterance, nowMs)
            }
            val sequence = DialogueSequence(
                sequenceId = id,
                utterances = utterances,
                interTurnGapMs = interTurnGapMs,
                declickRampSamples = declickRampSamples,
            )
            lastDialogue = sequence
            publishLocked(nowMs)
            sequence
        }
    }

    /**
     * Explicitly preempts current playback with [utterance]. Unlike enqueueing
     * a regular lane, this bypasses the queue ordering and promotes the
     * utterance to current immediately; pending items are preserved.
     */
    fun preempt(utterance: QueuedUtterance, nowMs: Long = clock()): Boolean = synchronized(lock) {
        pruneStaleLocked(nowMs)
        if (utterance.isStale(nowMs)) {
            droppedStaleCount++
            publishLocked(nowMs)
            return@synchronized false
        }
        if (current?.id == utterance.id) {
            publishLocked(nowMs)
            return@synchronized true
        }
        pending.removeAll { it.utterance.id == utterance.id }
        val previous = current
        if (previous != null) {
            preemptionCount++
            lastPreempted = previous
        }
        current = utterance
        paused = false
        utterance.sequenceId?.let { sequenceResumeAtMs.remove(it) }
        enqueuedCount++
        startedCount++
        publishLocked(nowMs)
        true
    }

    // ── Playback lifecycle ──────────────────────────────────────────────────

    /**
     * Pops the highest-priority eligible utterance and makes it current.
     * Returns `null` while paused, while another utterance is already current,
     * or when the queue has no eligible work.
     */
    fun dequeue(nowMs: Long = clock()): QueuedUtterance? = synchronized(lock) {
        pruneStaleLocked(nowMs)
        if (paused || current != null) {
            publishLocked(nowMs)
            return@synchronized null
        }
        val index = findEligibleIndexLocked(nowMs)
        if (index < 0) {
            publishLocked(nowMs)
            return@synchronized null
        }
        val entry = pending.removeAt(index)
        val utterance = entry.utterance
        current = utterance
        paused = false
        utterance.sequenceId?.let { sequenceResumeAtMs.remove(it) }
        startedCount++
        publishLocked(nowMs)
        utterance
    }

    /**
     * Marks the active utterance as finished, clears [SpatialQueueState.current]
     * and arms the inter-turn gap for any chained dialogue sequence.
     *
     * @param utteranceId When non-null, completion is ignored unless it matches
     *   the current utterance id. Pass `null` to complete whatever is current.
     */
    fun complete(utteranceId: String? = null, nowMs: Long = clock()): QueuedUtterance? =
        synchronized(lock) {
            pruneStaleLocked(nowMs)
            val active = current
            if (active == null) {
                publishLocked(nowMs)
                return@synchronized null
            }
            if (utteranceId != null && utteranceId != active.id) {
                publishLocked(nowMs)
                return@synchronized null
            }
            current = null
            completedCount++
            lastCompleted = active
            val seqId = active.sequenceId
            if (seqId != null) {
                val hasLaterPending = pending.any {
                    it.utterance.sequenceId == seqId &&
                        it.utterance.sequenceIndex > active.sequenceIndex
                }
                if (hasLaterPending) {
                    val gap = sequenceGapMs[seqId] ?: interTurnGapMs
                    if (gap > 0L) {
                        sequenceResumeAtMs[seqId] = nowMs + gap
                    } else {
                        sequenceResumeAtMs.remove(seqId)
                    }
                } else {
                    sequenceResumeAtMs.remove(seqId)
                    sequenceGapMs.remove(seqId)
                }
            }
            publishLocked(nowMs)
            active
        }

    /** Pauses dequeuing without discarding the current utterance. */
    fun pause(nowMs: Long = clock()) {
        synchronized(lock) {
            if (!paused) {
                paused = true
                publishLocked(nowMs)
            }
        }
    }

    /** Resumes dequeuing after [pause]. */
    fun resume(nowMs: Long = clock()) {
        synchronized(lock) {
            if (paused) {
                paused = false
                publishLocked(nowMs)
            }
        }
    }

    // ── Barge-in ────────────────────────────────────────────────────────────

    /**
     * Instant barge-in: cancels current playback immediately, flushes queued
     * interruptible utterances, preserves `EMERGENCY_ALERT` and non-interruptible
     * queued utterances, records latency metrics and emits a [BargeInEvent].
     */
    fun bargeIn(
        reason: String = DEFAULT_BARGE_IN_REASON,
        nowMs: Long = clock(),
    ): BargeInEvent {
        val startedNanos = System.nanoTime()
        val event = synchronized(lock) {
            pruneStaleLocked(nowMs)
            val cancelled = current
            current = null
            paused = false

            val preserved = mutableListOf<PendingEntry>()
            var flushed = 0
            var preservedEmergency = 0
            var preservedNonInterruptible = 0
            for (entry in pending) {
                val utterance = entry.utterance
                when {
                    utterance.priority == UtterancePriority.EMERGENCY_ALERT -> {
                        preserved.add(entry)
                        preservedEmergency++
                    }
                    !utterance.interruptible -> {
                        preserved.add(entry)
                        preservedNonInterruptible++
                    }
                    else -> flushed++
                }
            }
            pending = preserved

            bargeInCount++
            flushedOnBargeInCount += flushed.toLong()
            val elapsedMicros = ((System.nanoTime() - startedNanos) / 1000L).coerceAtLeast(0L)
            val withinBudget = elapsedMicros < BARGE_IN_BUDGET_MICROS
            val created = BargeInEvent(
                reason = reason,
                timestampMs = nowMs,
                stopLatencyMicros = elapsedMicros,
                stopLatencyMs = elapsedMicros / 1000f,
                within10MsBudget = withinBudget,
                cancelledUtteranceId = cancelled?.id,
                cancelledPriority = cancelled?.priority,
                flushedQueuedCount = flushed,
                preservedEmergencyCount = preservedEmergency,
                preservedNonInterruptibleCount = preservedNonInterruptible,
            )
            lastBargeInEvent = created
            lastBargeInLatencyMicros = elapsedMicros
            maxBargeInLatencyMicros = maxOf(maxBargeInLatencyMicros, elapsedMicros)
            if (withinBudget) bargeInUnder10MsCount++
            bargeInLog.add(created)
            if (bargeInLog.size > MAX_BARGE_IN_HISTORY) {
                bargeInLog.removeAt(0)
            }
            publishLocked(nowMs)
            created
        }
        _bargeInEvents.tryEmit(event)
        return event
    }

    /** Convenience overload using a typed [BargeInReason]. */
    fun bargeIn(reason: BargeInReason, nowMs: Long = clock()): BargeInEvent =
        bargeIn(reason = reason.wireName, nowMs = nowMs)

    // ── Staleness, gains & telemetry ────────────────────────────────────────

    /**
     * Drops stale low-priority queued utterances at [nowMs].
     *
     * @return number of dropped utterances.
     */
    fun pruneStale(nowMs: Long = clock()): Int = synchronized(lock) {
        val removed = pruneStaleLocked(nowMs)
        publishLocked(nowMs)
        removed
    }

    /** Stereo gains for the current utterance given a listener pose. */
    fun activeStereoGains(
        listenerX: Float = 0f,
        listenerY: Float = 0f,
        listenerZ: Float = 0f,
        listenerYawDeg: Float = 0f,
    ): SpatialStereoGains? = synchronized(lock) {
        current?.anchor?.stereoGains(listenerX, listenerY, listenerZ, listenerYawDeg)
    }

    /** Stereo gains for an arbitrary utterance and listener pose. */
    fun stereoGainsFor(
        utterance: QueuedUtterance,
        listenerX: Float = 0f,
        listenerY: Float = 0f,
        listenerZ: Float = 0f,
        listenerYawDeg: Float = 0f,
    ): SpatialStereoGains =
        utterance.anchor.stereoGains(listenerX, listenerY, listenerZ, listenerYawDeg)

    // ── Internal helpers (all called while holding [lock]) ──────────────────

    private fun enqueueLocked(utterance: QueuedUtterance, nowMs: Long): Boolean {
        if (utterance.isStale(nowMs)) {
            droppedStaleCount++
            return false
        }
        if (current?.id == utterance.id) return false
        if (pending.any { it.utterance.id == utterance.id }) return false

        val entry = PendingEntry(utterance = utterance, sequence = nextEnqueueSequence++)
        if (utterance.priority == UtterancePriority.EMERGENCY_ALERT) {
            val active = current
            if (active != null && active.priority == UtterancePriority.EMERGENCY_ALERT) {
                insertPendingLocked(entry)
                enqueuedCount++
                return true
            }
            if (active != null) {
                preemptionCount++
                lastPreempted = active
            }
            current = utterance
            paused = false
            utterance.sequenceId?.let { sequenceResumeAtMs.remove(it) }
            enqueuedCount++
            startedCount++
            return true
        }
        insertPendingLocked(entry)
        enqueuedCount++
        return true
    }

    private fun insertPendingLocked(entry: PendingEntry) {
        var index = 0
        while (index < pending.size && compareEntries(pending[index], entry) <= 0) {
            index++
        }
        pending.add(index, entry)
    }

    private fun compareEntries(a: PendingEntry, b: PendingEntry): Int {
        val byPriority = a.utterance.priority.ordinal.compareTo(b.utterance.priority.ordinal)
        return if (byPriority != 0) byPriority else a.sequence.compareTo(b.sequence)
    }

    private fun pruneStaleLocked(nowMs: Long): Int {
        if (pending.isEmpty()) return 0
        var removed = 0
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().utterance.isStale(nowMs)) {
                iterator.remove()
                removed++
            }
        }
        if (removed > 0) droppedStaleCount += removed
        return removed
    }

    private fun findEligibleIndexLocked(nowMs: Long): Int {
        for (index in pending.indices) {
            if (isEligibleLocked(pending[index].utterance, nowMs)) return index
        }
        return -1
    }

    private fun isEligibleLocked(utterance: QueuedUtterance, nowMs: Long): Boolean {
        val seqId = utterance.sequenceId ?: return true
        val resumeAt = sequenceResumeAtMs[seqId]
        if (resumeAt != null && nowMs < resumeAt) return false
        for (entry in pending) {
            val other = entry.utterance
            if (other.sequenceId == seqId && other.sequenceIndex < utterance.sequenceIndex) {
                return false
            }
        }
        return true
    }

    private fun cleanupSequenceStateLocked() {
        val activeSequences = mutableSetOf<String>()
        current?.sequenceId?.let { activeSequences.add(it) }
        for (entry in pending) {
            entry.utterance.sequenceId?.let { activeSequences.add(it) }
        }
        val gapIterator = sequenceGapMs.keys.iterator()
        while (gapIterator.hasNext()) {
            if (gapIterator.next() !in activeSequences) gapIterator.remove()
        }
        val resumeIterator = sequenceResumeAtMs.keys.iterator()
        while (resumeIterator.hasNext()) {
            val seqId = resumeIterator.next()
            if (seqId !in activeSequences || pending.none { it.utterance.sequenceId == seqId }) {
                resumeIterator.remove()
            }
        }
    }

    private fun gapRemainingLocked(nowMs: Long): Long {
        var minimum = Long.MAX_VALUE
        for ((sequenceId, resumeAtMs) in sequenceResumeAtMs) {
            if (pending.none { it.utterance.sequenceId == sequenceId }) continue
            val remaining = resumeAtMs - nowMs
            if (remaining >= 0L && remaining < minimum) minimum = remaining
        }
        return if (minimum == Long.MAX_VALUE) 0L else minimum
    }

    private fun publishLocked(nowMs: Long) {
        cleanupSequenceStateLocked()
        _state.value = SpatialQueueState(
            current = current,
            queued = pending.map { it.utterance },
            paused = paused,
            interTurnGapMs = interTurnGapMs,
            declickRampSamples = declickRampSamples,
            currentGains = current?.anchor?.stereoGains(),
            interTurnGapRemainingMs = gapRemainingLocked(nowMs),
            lastCompleted = lastCompleted,
            lastPreempted = lastPreempted,
            lastBargeIn = lastBargeInEvent,
            lastDialogue = lastDialogue,
            enqueuedCount = enqueuedCount,
            startedCount = startedCount,
            completedCount = completedCount,
            droppedStaleCount = droppedStaleCount,
            preemptionCount = preemptionCount,
            bargeInCount = bargeInCount,
            flushedOnBargeInCount = flushedOnBargeInCount,
            lastBargeInLatencyMicros = lastBargeInLatencyMicros,
            maxBargeInLatencyMicros = maxBargeInLatencyMicros,
            bargeInUnder10MsCount = bargeInUnder10MsCount,
        )
    }

    companion object {
        /** NeuTTS Mini 1 native sample rate. */
        const val SAMPLE_RATE: Int = 24_000

        /** 5 ms declick ramp at 24 kHz. */
        const val DEFAULT_DECLICK_RAMP_SAMPLES: Int = 120

        /** Default silence between chained multi-voice dialogue turns. */
        const val DEFAULT_INTER_TURN_GAP_MS: Long = 120L

        const val DEFAULT_BARGE_IN_REASON: String = "user_speech"

        /** Barge-in stop latency budget on XREAL Aura's fast audio path. */
        const val BARGE_IN_BUDGET_MS: Long = 10L
        const val BARGE_IN_BUDGET_MICROS: Long = BARGE_IN_BUDGET_MS * 1_000L

        private const val MAX_BARGE_IN_HISTORY: Int = 64

        /** Converts a declick ramp length at 24 kHz into milliseconds. */
        fun declickRampDurationMs(rampSamples: Int): Float =
            rampSamples * 1_000f / SAMPLE_RATE.toFloat()
    }
}
