package com.bloodaura.workspace.capture

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.SwitchModeCommand
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.floor

/** Stable [RecordedEvent.kind] names emitted by [SpatialSessionRecorder]. */
object RecordedEventKinds {
    const val WINDOW_COMMAND = "window_command"
    const val DIMMING_CHANGE = "dimming_change"
    const val HAND_GESTURE = "hand_gesture"
    const val VOICE_CAPTION = "voice_caption"
    const val MODE_CHANGE = "mode_change"
}

/**
 * One deterministic step in a spatial session timeline.
 *
 * @property offsetMs milliseconds since the start of the [SessionRecording].
 * @property kind one of [RecordedEventKinds].
 * @property payloadJson redacted, JSON-encoded event payload.
 */
@Serializable
data class RecordedEvent(
    val offsetMs: Long,
    val kind: String,
    val payloadJson: String = "{}",
)

/**
 * A recorded spatial session or rolling highlight clip.
 *
 * @property initialMode mode active at [startedAtMs] (or the start of a clip window).
 * @property durationMs length of the timeline in milliseconds.
 */
@Serializable
data class SessionRecording(
    val id: String,
    val startedAtMs: Long,
    val durationMs: Long,
    val initialMode: AuraMode = AuraMode.COMMAND_CENTER,
    val events: List<RecordedEvent> = emptyList(),
) {
    val eventCount: Int get() = events.size

    /** Events whose offset lies in the inclusive range [fromMs, toMs], preserving order. */
    fun eventsBetween(fromMs: Long, toMs: Long): List<RecordedEvent> =
        events.filter { it.offsetMs in fromMs..toMs }
}

/**
 * Detects and masks credentials/tokens before they reach a recording, caption,
 * or exported JSON. Pattern matching is intentionally conservative so normal
 * spoken captions stay readable.
 */
object SessionRedactor {
    const val MASK: String = "[REDACTED]"

    private fun looksLikeSecret(value: String): Boolean =
        value.length >= 8 || value.any { it.isDigit() || !it.isLetterOrDigit() }

    private val rules: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        // Authorization headers.
        Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{4,}""") to { _ -> "Bearer $MASK" },
        // OpenAI / Anthropic / common provider API keys.
        Regex("""\b(?:sk|pk|rk)-[A-Za-z0-9_-]{8,}\b""") to { _ -> MASK },
        // GitHub tokens.
        Regex("""\bgh[pousr]_[A-Za-z0-9]{10,}\b""") to { _ -> MASK },
        // Slack tokens.
        Regex("""\bxox[baprs]-[A-Za-z0-9-]{8,}\b""") to { _ -> MASK },
        // AWS access key IDs.
        Regex("""\bAKIA[0-9A-Z]{16}\b""") to { _ -> MASK },
        // Google API keys.
        Regex("""\bAIza[0-9A-Za-z_-]{20,}\b""") to { _ -> MASK },
        // JWTs.
        Regex("""\beyJ[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{4,}\b""") to { _ -> MASK },
        // key=value / "key": "value" pairs (also keeps JSON structure valid).
        Regex(
            """(?i)\b(api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|client[_-]?secret|authorization|password|passcode|passphrase|passwd|pwd|secret|token)(\\?["']?\s*[:=]\s*\\?["']?)([^"'\\\s,;&}]+)""",
        ) to { m -> m.groupValues[1] + m.groupValues[2] + MASK },
        // Query-string secrets.
        Regex(
            """(?i)([?&](?:token|access_token|refresh_token|api_key|apikey|key|secret|password|passcode|auth)=)([^&\\\s"']+)""",
        ) to { m -> m.groupValues[1] + MASK },
        // Spoken captions such as "my password is hunter2".
        Regex(
            """(?i)\b((?:my\s+)?(?:password|passcode|api[ _-]?key|access[ _-]?token|secret|token)\s+is\s+)([^\s,;"'\\]{4,})""",
        ) to { m ->
            val value = m.groupValues[2]
            if (looksLikeSecret(value)) m.groupValues[1] + MASK else m.value
        },
    )

    /** Returns [text] with recognized secrets/tokens replaced by [MASK]. */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var result = text
        for ((regex, replacement) in rules) {
            result = regex.replace(result, replacement)
        }
        return result
    }
}

/**
 * Records spatial workspace activity for highlight clips and deterministic replay.
 *
 * A rolling ring buffer is always maintained (bounded by [retentionMs] and
 * [maxBufferedEvents]) so [clipLastSeconds] can extract the last 15s/30s at any
 * time. Independently, [startRecording] / [stopRecording] capture a complete
 * session from start to stop. Every payload is passed through [SessionRedactor].
 */
class SpatialSessionRecorder(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val maxBufferedEvents: Int = DEFAULT_MAX_BUFFERED_EVENTS,
) {
    init {
        require(retentionMs > 0L) { "retentionMs must be positive" }
        require(maxBufferedEvents > 0) { "maxBufferedEvents must be positive" }
    }

    private data class StampedEvent(
        val timestampMs: Long,
        val kind: String,
        val payloadJson: String,
    )

    private val lock = Any()
    private val buffer = ArrayDeque<StampedEvent>()
    private var latestBufferedTimestampMs: Long? = null

    private var activeStartMs: Long? = null
    private var activeId: String? = null
    private var activeInitialMode: AuraMode = AuraMode.COMMAND_CENTER
    private val activeEvents = mutableListOf<RecordedEvent>()

    private var currentModeValue: AuraMode = AuraMode.COMMAND_CENTER
    private val modeHistory = mutableListOf<Pair<Long, AuraMode>>()
    private var idCounter = 0L

    val isRecording: Boolean
        get() = synchronized(lock) { activeStartMs != null }

    val recordingStartedAtMs: Long?
        get() = synchronized(lock) { activeStartMs }

    val currentMode: AuraMode
        get() = synchronized(lock) { currentModeValue }

    val bufferedEventCount: Int
        get() = synchronized(lock) { buffer.size }

    /** Starts capturing a full session recording. Returns false if already recording. */
    fun startRecording(
        initialMode: AuraMode = AuraMode.COMMAND_CENTER,
        atMs: Long = clock(),
    ): Boolean {
        synchronized(lock) {
            if (activeStartMs != null) return false
            activeStartMs = atMs
            activeId = nextIdLocked("recording", atMs)
            activeInitialMode = initialMode
            activeEvents.clear()
            updateModeLocked(initialMode, atMs)
            return true
        }
    }

    /**
     * Stops the active recording and returns it, or null when not recording.
     * Duration is the elapsed wall time (clamped to at least the last event offset).
     */
    fun stopRecording(atMs: Long = clock()): SessionRecording? {
        synchronized(lock) {
            val start = activeStartMs ?: return null
            val id = activeId ?: return null
            val events = activeEvents.sortedBy { it.offsetMs }.toList()
            val elapsed = (atMs - start).coerceAtLeast(0L)
            val duration = maxOf(elapsed, events.lastOrNull()?.offsetMs ?: 0L)
            activeStartMs = null
            activeId = null
            activeEvents.clear()
            return SessionRecording(
                id = id,
                startedAtMs = start,
                durationMs = duration,
                initialMode = activeInitialMode,
                events = events,
            )
        }
    }

    /** Discards the in-progress full recording without producing a result. */
    fun cancelRecording(): Boolean = synchronized(lock) {
        val wasRecording = activeStartMs != null
        activeStartMs = null
        activeId = null
        activeEvents.clear()
        wasRecording
    }

    /**
     * Extracts the rolling ring-buffer events from the last [seconds] seconds,
     * with offsets relative to the clip start and duration exactly `seconds * 1000`.
     */
    fun clipLastSeconds(seconds: Int, atMs: Long = clock()): SessionRecording {
        require(seconds > 0) { "seconds must be positive" }
        synchronized(lock) {
            val windowMs = seconds * 1000L
            val windowStart = atMs - windowMs
            val events = ArrayList<RecordedEvent>()
            for (stamped in buffer) {
                if (stamped.timestampMs < windowStart) continue
                if (stamped.timestampMs > atMs) break
                events += RecordedEvent(
                    offsetMs = (stamped.timestampMs - windowStart).coerceIn(0L, windowMs),
                    kind = stamped.kind,
                    payloadJson = stamped.payloadJson,
                )
            }
            return SessionRecording(
                id = nextIdLocked("clip-${seconds}s", atMs),
                startedAtMs = windowStart,
                durationMs = windowMs,
                initialMode = modeAtLocked(windowStart),
                events = events,
            )
        }
    }

    fun clipLast15Seconds(atMs: Long = clock()): SessionRecording =
        clipLastSeconds(15, atMs)

    fun clipLast30Seconds(atMs: Long = clock()): SessionRecording =
        clipLastSeconds(30, atMs)

    /**
     * Records a protocol command verbatim (using [AuraProtocolCodec]'s wire
     * envelope as [RecordedEvent.payloadJson]). `switch_mode` also updates the
     * live mode used for future clip headers.
     */
    fun recordWindowCommand(command: AuraCommand, atMs: Long = clock()) {
        synchronized(lock) {
            if (command is SwitchModeCommand) updateModeLocked(command.mode, atMs)
            appendLocked(RecordedEventKinds.WINDOW_COMMAND, AuraProtocolCodec.encode(command), atMs)
        }
    }

    /** Records an explicit mode change event and updates the active mode. */
    fun recordModeChange(mode: AuraMode, atMs: Long = clock()) {
        synchronized(lock) {
            updateModeLocked(mode, atMs)
            val payload = buildJsonObject { put("mode", mode.wire) }.toString()
            appendLocked(RecordedEventKinds.MODE_CHANGE, payload, atMs)
        }
    }

    /**
     * Records an electrochromic dimming change. [level] is clamped to the
     * hardware range 0..5.
     */
    fun recordDimmingChange(level: Int, auto: Boolean = false, atMs: Long = clock()) {
        val clamped = level.coerceIn(MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL)
        val payload = buildJsonObject {
            put("level", clamped)
            put("auto", auto)
        }.toString()
        synchronized(lock) {
            appendLocked(RecordedEventKinds.DIMMING_CHANGE, payload, atMs)
        }
    }

    /** Records a hand-gesture marker such as `pinch`, `palm_menu`, or `swipe_left`. */
    fun recordHandGesture(gesture: String, detail: String? = null, atMs: Long = clock()) {
        require(gesture.isNotBlank()) { "gesture must not be blank" }
        val payload = buildJsonObject {
            put("gesture", SessionRedactor.redact(gesture.trim()))
            if (detail != null) put("detail", SessionRedactor.redact(detail))
        }.toString()
        synchronized(lock) {
            appendLocked(RecordedEventKinds.HAND_GESTURE, payload, atMs)
        }
    }

    /** Records a voice caption after redacting any secrets/tokens it contains. */
    fun recordVoiceCaption(text: String, speaker: String = "aura", atMs: Long = clock()) {
        val payload = buildJsonObject {
            put("speaker", SessionRedactor.redact(speaker))
            put("text", SessionRedactor.redact(text))
        }.toString()
        synchronized(lock) {
            appendLocked(RecordedEventKinds.VOICE_CAPTION, payload, atMs)
        }
    }

    /** Clears only the rolling clip buffer (an active full recording is untouched). */
    fun clearBuffer() {
        synchronized(lock) {
            buffer.clear()
            latestBufferedTimestampMs = null
        }
    }

    /** Stops any active recording and clears the rolling buffer, mode history, and state. */
    fun reset() {
        synchronized(lock) {
            activeStartMs = null
            activeId = null
            activeEvents.clear()
            buffer.clear()
            latestBufferedTimestampMs = null
            modeHistory.clear()
            currentModeValue = AuraMode.COMMAND_CENTER
            idCounter = 0L
        }
    }

    fun exportRecording(recording: SessionRecording, prettyPrint: Boolean = false): String =
        exportJson(recording, prettyPrint)

    fun importRecording(json: String): SessionRecording = importJson(json)

    private fun appendLocked(kind: String, rawPayloadJson: String, atMs: Long) {
        val payload = SessionRedactor.redact(rawPayloadJson)
        insertIntoBufferLocked(StampedEvent(atMs, kind, payload))
        val start = activeStartMs
        if (start != null) {
            val offset = (atMs - start).coerceAtLeast(0L)
            activeEvents += RecordedEvent(offset, kind, payload)
            val size = activeEvents.size
            if (size > 1 && activeEvents[size - 2].offsetMs > offset) {
                activeEvents.sortBy { it.offsetMs }
            }
        }
    }

    private fun insertIntoBufferLocked(event: StampedEvent) {
        if (buffer.isEmpty() || buffer.last().timestampMs <= event.timestampMs) {
            buffer.addLast(event)
        } else {
            var index = buffer.size
            while (index > 0 && buffer[index - 1].timestampMs > event.timestampMs) index--
            buffer.add(index, event)
        }
        val latest = maxOf(latestBufferedTimestampMs ?: event.timestampMs, event.timestampMs)
        latestBufferedTimestampMs = latest
        val cutoff = latest - retentionMs
        while (buffer.isNotEmpty() && buffer.first().timestampMs < cutoff) {
            buffer.removeFirst()
        }
        while (buffer.size > maxBufferedEvents) {
            buffer.removeFirst()
        }
    }

    private fun updateModeLocked(mode: AuraMode, atMs: Long) {
        currentModeValue = mode
        if (modeHistory.isEmpty() || modeHistory.last().first <= atMs) {
            modeHistory += atMs to mode
        } else {
            var index = modeHistory.size
            while (index > 0 && modeHistory[index - 1].first > atMs) index--
            modeHistory.add(index, atMs to mode)
        }
        // Retain the last pre-window mode plus everything inside the rolling window.
        val cutoff = (latestBufferedTimestampMs ?: atMs) - retentionMs
        while (modeHistory.size > 1 && modeHistory[1].first < cutoff) {
            modeHistory.removeAt(0)
        }
    }

    private fun modeAtLocked(timestampMs: Long): AuraMode =
        modeHistory.lastOrNull { it.first <= timestampMs }?.second
            ?: modeHistory.firstOrNull()?.second
            ?: currentModeValue

    private fun nextIdLocked(prefix: String, atMs: Long): String =
        "$prefix-$atMs-${++idCounter}"

    companion object {
        const val DEFAULT_RETENTION_MS: Long = 60_000L
        const val DEFAULT_MAX_BUFFERED_EVENTS: Int = 4096
        const val MIN_DIMMING_LEVEL: Int = 0
        const val MAX_DIMMING_LEVEL: Int = 5

        private val codecJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            isLenient = true
            coerceInputValues = true
        }

        private val codecPrettyJson: Json = Json(from = codecJson) {
            prettyPrint = true
        }

        /** Serializes [recording] to JSON (stable, redacted-safe). */
        fun exportJson(recording: SessionRecording, prettyPrint: Boolean = false): String =
            (if (prettyPrint) codecPrettyJson else codecJson).encodeToString(recording)

        /**
         * Parses a [SessionRecording] JSON document. Payloads are re-sanitized
         * through [SessionRedactor] so imported files can never inject secrets.
         */
        fun importJson(json: String): SessionRecording {
            val parsed = codecJson.decodeFromString<SessionRecording>(json)
            return parsed.copy(
                durationMs = parsed.durationMs.coerceAtLeast(0L),
                events = parsed.events.map { event ->
                    event.copy(
                        offsetMs = event.offsetMs.coerceAtLeast(0L),
                        payloadJson = SessionRedactor.redact(event.payloadJson),
                    )
                },
            )
        }

        fun importJsonOrNull(json: String): SessionRecording? =
            runCatching { importJson(json) }.getOrNull()

        fun redact(text: String): String = SessionRedactor.redact(text)
    }
}

/**
 * Deterministic playback cursor for a [SessionRecording].
 *
 * Time advances by real elapsed milliseconds multiplied by [speed] (0.5x, 1x,
 * 2x, or any positive finite rate). Events at the same offset are emitted in
 * their original recording order, and each event is emitted exactly once per
 * pass until the cursor is rewound with [reset] or [seekTo].
 */
class SessionReplayCursor(
    val recording: SessionRecording,
    speed: Double = SPEED_NORMAL,
) {
    private val lock = Any()
    private val orderedEvents: List<RecordedEvent> = recording.events.sortedBy { it.offsetMs }
    private val timelineEndMs: Long = maxOf(
        recording.durationMs.coerceAtLeast(0L),
        orderedEvents.lastOrNull()?.offsetMs ?: 0L,
    )

    var speed: Double = validateSpeed(speed)
        set(value) {
            field = validateSpeed(value)
        }

    private var exactPositionMs: Double = 0.0
    private var nextEventIndex: Int = 0

    /** Current playback position in whole milliseconds (floored). */
    val positionMs: Long
        get() = synchronized(lock) { floor(exactPositionMs).toLong() }

    val timelineDurationMs: Long
        get() = timelineEndMs

    val eventCount: Int
        get() = orderedEvents.size

    val emittedEventCount: Int
        get() = synchronized(lock) { nextEventIndex }

    val remainingEventCount: Int
        get() = synchronized(lock) { orderedEvents.size - nextEventIndex }

    val nextEvent: RecordedEvent?
        get() = synchronized(lock) { orderedEvents.getOrNull(nextEventIndex) }

    val isFinished: Boolean
        get() = synchronized(lock) {
            exactPositionMs >= timelineEndMs.toDouble() && nextEventIndex >= orderedEvents.size
        }

    /**
     * Advances playback by [elapsedRealMs] of wall-clock time (scaled by [speed])
     * and returns every event whose offset has now been reached, in order.
     */
    fun step(elapsedRealMs: Long): List<RecordedEvent> {
        require(elapsedRealMs >= 0L) { "elapsedRealMs must not be negative" }
        synchronized(lock) {
            val delta = elapsedRealMs.toDouble() * speed
            exactPositionMs = (exactPositionMs + delta).coerceAtMost(timelineEndMs.toDouble())
            return drainDueEventsLocked()
        }
    }

    /**
     * Moves to an absolute timeline position. Moving forward returns crossed
     * events; moving backward rewinds the index without emitting anything.
     */
    fun advanceTo(targetPositionMs: Long): List<RecordedEvent> {
        require(targetPositionMs >= 0L) { "targetPositionMs must not be negative" }
        synchronized(lock) {
            val clamped = targetPositionMs.coerceAtMost(timelineEndMs).toDouble()
            if (clamped < exactPositionMs) {
                exactPositionMs = clamped
                nextEventIndex = countEventsAtOrBeforeLocked(clamped)
                return emptyList()
            }
            exactPositionMs = clamped
            return drainDueEventsLocked()
        }
    }

    /** Advances to the end of the timeline and returns all remaining events. */
    fun stepToEnd(): List<RecordedEvent> = advanceTo(timelineEndMs)

    /**
     * Jumps to [positionMs]; events at or before the target are marked emitted.
     * Seeking to 0 rewinds completely so events at offset 0 fire again.
     */
    fun seekTo(positionMs: Long) {
        synchronized(lock) {
            val clamped = positionMs.coerceIn(0L, timelineEndMs).toDouble()
            exactPositionMs = clamped
            nextEventIndex = if (clamped == 0.0) 0 else countEventsAtOrBeforeLocked(clamped)
        }
    }

    /** Rewinds to the beginning so the same recording can be replayed identically. */
    fun reset() {
        synchronized(lock) {
            exactPositionMs = 0.0
            nextEventIndex = 0
        }
    }

    /** Events that have already been emitted in the current pass. */
    fun emittedEvents(): List<RecordedEvent> = synchronized(lock) {
        orderedEvents.subList(0, nextEventIndex).toList()
    }

    /** Events still waiting to be emitted, in order. */
    fun remainingEvents(): List<RecordedEvent> = synchronized(lock) {
        orderedEvents.subList(nextEventIndex, orderedEvents.size).toList()
    }

    private fun drainDueEventsLocked(): List<RecordedEvent> {
        if (nextEventIndex >= orderedEvents.size) return emptyList()
        val due = ArrayList<RecordedEvent>()
        while (
            nextEventIndex < orderedEvents.size &&
            orderedEvents[nextEventIndex].offsetMs.toDouble() <= exactPositionMs + EPSILON
        ) {
            due += orderedEvents[nextEventIndex]
            nextEventIndex++
        }
        return due
    }

    private fun countEventsAtOrBeforeLocked(positionMs: Double): Int {
        var count = 0
        while (
            count < orderedEvents.size &&
            orderedEvents[count].offsetMs.toDouble() <= positionMs + EPSILON
        ) {
            count++
        }
        return count
    }

    companion object {
        const val SPEED_HALF: Double = 0.5
        const val SPEED_NORMAL: Double = 1.0
        const val SPEED_DOUBLE: Double = 2.0

        val SUPPORTED_SPEEDS: List<Double> = listOf(SPEED_HALF, SPEED_NORMAL, SPEED_DOUBLE)

        private const val EPSILON: Double = 1e-9

        private fun validateSpeed(speed: Double): Double {
            require(speed > 0.0 && !speed.isNaN() && !speed.isInfinite()) {
                "speed must be a positive finite number"
            }
            return speed
        }
    }
}
