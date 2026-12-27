package com.bloodaura.workspace.multitask

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** Payload categories understood by the universal spatial clipboard. */
enum class ClipboardPayloadType(val label: String) {
    TEXT("Text"),
    URL("URL"),
    CODE("Code Snippet"),
    IMAGE_URI("Image URI"),
}

/** One clipboard / drag-and-drop payload captured from a spatial window. */
data class SpatialClipboardItem(
    val id: String,
    val type: ClipboardPayloadType,
    val content: String,
    val sourceWindowId: String? = null,
    val label: String? = null,
    val createdAtMillis: Long = 0L,
) {
    val length: Int get() = content.length

    /** Single-line preview suitable for a HUD clipboard shelf pill. */
    val preview: String
        get() {
            val flattened = content.replace(Regex("\\s+"), " ").trim()
            return if (flattened.length <= PREVIEW_MAX_CHARS) {
                flattened
            } else {
                flattened.take(PREVIEW_MAX_CHARS) + "..."
            }
        }

    val isUrl: Boolean get() = type == ClipboardPayloadType.URL

    companion object {
        const val PREVIEW_MAX_CHARS = 64
    }
}

/** Active cross-window drag-and-drop payload handoff. */
data class ClipboardDragSession(
    val payload: SpatialClipboardItem,
    val sourceWindowId: String,
    val startedAtMillis: Long,
    val hoveredWindowId: String? = null,
)

/** Outcome of dropping the active drag payload onto a target window. */
data class ClipboardDropResult(
    val accepted: Boolean,
    val payload: SpatialClipboardItem,
    val sourceWindowId: String,
    val targetWindowId: String,
    val reason: String? = null,
    val droppedAtMillis: Long = 0L,
)

/**
 * Universal Spatial Clipboard for every Blood Aura window.
 *
 * - Manual copy / paste handoff for text, URLs, code snippets and image URIs.
 * - Ring-buffer history of the last [MAX_HISTORY] (20) items, most recent
 *   first, with copy-on-dedupe promotion.
 * - Drag-and-drop handoff between windows: [beginDrag] starts a payload, drop
 *   targets advertise the payload types they accept via [registerDropTarget],
 *   and [dropOn] delivers the payload (recording it in history) only when the
 *   target is valid, not the source window, and accepts that payload type.
 */
class UniversalSpatialClipboard(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "clip-" + UUID.randomUUID().toString().take(8) },
    maxHistory: Int = MAX_HISTORY,
) {
    private val capacity: Int = maxHistory.coerceAtLeast(1)

    private val _history = MutableStateFlow<List<SpatialClipboardItem>>(emptyList())
    val history: StateFlow<List<SpatialClipboardItem>> = _history

    private val _dragSession = MutableStateFlow<ClipboardDragSession?>(null)
    val dragSession: StateFlow<ClipboardDragSession?> = _dragSession

    private val _dropTargets = MutableStateFlow<Map<String, Set<ClipboardPayloadType>>>(emptyMap())
    val dropTargets: StateFlow<Map<String, Set<ClipboardPayloadType>>> = _dropTargets

    private val _lastDrop = MutableStateFlow<ClipboardDropResult?>(null)
    val lastDrop: StateFlow<ClipboardDropResult?> = _lastDrop

    val items: List<SpatialClipboardItem> get() = _history.value

    val latest: SpatialClipboardItem? get() = _history.value.firstOrNull()

    val size: Int get() = _history.value.size

    val ringCapacity: Int get() = capacity

    // ── Copy / history ──────────────────────────────────────────────────────

    /**
     * Copies [content] into the ring-buffer history. When [type] is null the
     * payload type is auto-detected (URL, image URI, otherwise plain text).
     * Blank payloads are rejected. Copying an identical type + content again
     * promotes it to the front instead of duplicating it.
     */
    fun copy(
        content: String,
        type: ClipboardPayloadType? = null,
        sourceWindowId: String? = null,
        label: String? = null,
        nowMillis: Long = clock(),
    ): SpatialClipboardItem? {
        if (content.isBlank()) return null
        val item = SpatialClipboardItem(
            id = idGenerator(),
            type = type ?: detectPayloadType(content),
            content = content,
            sourceWindowId = sourceWindowId,
            label = label?.trim()?.takeIf { it.isNotEmpty() },
            createdAtMillis = nowMillis,
        )
        record(item)
        return item
    }

    fun copyText(
        text: String,
        sourceWindowId: String? = null,
        label: String? = null,
        nowMillis: Long = clock(),
    ): SpatialClipboardItem? = copy(
        content = text,
        type = ClipboardPayloadType.TEXT,
        sourceWindowId = sourceWindowId,
        label = label,
        nowMillis = nowMillis,
    )

    fun copyUrl(
        url: String,
        sourceWindowId: String? = null,
        label: String? = null,
        nowMillis: Long = clock(),
    ): SpatialClipboardItem? = copy(
        content = url,
        type = ClipboardPayloadType.URL,
        sourceWindowId = sourceWindowId,
        label = label,
        nowMillis = nowMillis,
    )

    fun copyCode(
        code: String,
        sourceWindowId: String? = null,
        label: String? = null,
        nowMillis: Long = clock(),
    ): SpatialClipboardItem? = copy(
        content = code,
        type = ClipboardPayloadType.CODE,
        sourceWindowId = sourceWindowId,
        label = label,
        nowMillis = nowMillis,
    )

    fun copyImageUri(
        uri: String,
        sourceWindowId: String? = null,
        label: String? = null,
        nowMillis: Long = clock(),
    ): SpatialClipboardItem? = copy(
        content = uri,
        type = ClipboardPayloadType.IMAGE_URI,
        sourceWindowId = sourceWindowId,
        label = label,
        nowMillis = nowMillis,
    )

    fun latestOfType(type: ClipboardPayloadType): SpatialClipboardItem? =
        _history.value.firstOrNull { it.type == type }

    fun itemById(id: String): SpatialClipboardItem? =
        _history.value.firstOrNull { it.id == id }

    fun removeItem(id: String): Boolean {
        val current = _history.value
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        _history.value = next
        return true
    }

    fun clearHistory() {
        _history.value = emptyList()
    }

    private fun record(item: SpatialClipboardItem) {
        val withoutDuplicate = _history.value.filterNot {
            it.type == item.type && it.content == item.content
        }
        _history.value = (listOf(item) + withoutDuplicate).take(capacity)
    }

    // ── Drop targets & drag-and-drop handoff ────────────────────────────────

    /**
     * Registers a window as a drop target. By default it accepts every payload
     * type; pass [acceptedTypes] to restrict it.
     */
    fun registerDropTarget(
        windowId: String,
        acceptedTypes: Set<ClipboardPayloadType> = ClipboardPayloadType.entries.toSet(),
    ): Boolean {
        val id = windowId.trim()
        if (id.isEmpty()) return false
        _dropTargets.value = _dropTargets.value + (id to acceptedTypes.toSet())
        return true
    }

    fun unregisterDropTarget(windowId: String): Boolean {
        val current = _dropTargets.value
        if (windowId !in current) return false
        _dropTargets.value = current - windowId
        return true
    }

    fun isDropTarget(windowId: String): Boolean = windowId in _dropTargets.value

    fun acceptedTypesFor(windowId: String): Set<ClipboardPayloadType>? =
        _dropTargets.value[windowId]

    /** Starts a drag session from an existing clipboard payload. */
    fun beginDrag(
        sourceWindowId: String,
        payload: SpatialClipboardItem,
        nowMillis: Long = clock(),
    ): ClipboardDragSession {
        val session = ClipboardDragSession(
            payload = payload,
            sourceWindowId = sourceWindowId,
            startedAtMillis = nowMillis,
        )
        _dragSession.value = session
        return session
    }

    /**
     * Starts a drag session directly from [content]. The payload is not stored
     * in clipboard history until a drop succeeds (or the caller copies it).
     * Blank content returns null and leaves any existing session untouched.
     */
    fun beginDrag(
        sourceWindowId: String,
        content: String,
        type: ClipboardPayloadType? = null,
        label: String? = null,
        nowMillis: Long = clock(),
    ): ClipboardDragSession? {
        if (content.isBlank()) return null
        val item = SpatialClipboardItem(
            id = idGenerator(),
            type = type ?: detectPayloadType(content),
            content = content,
            sourceWindowId = sourceWindowId,
            label = label?.trim()?.takeIf { it.isNotEmpty() },
            createdAtMillis = nowMillis,
        )
        return beginDrag(sourceWindowId, item, nowMillis)
    }

    /** Updates which window the active drag is hovering over. */
    fun updateDragHover(targetWindowId: String?): ClipboardDragSession? {
        val session = _dragSession.value ?: return null
        val updated = session.copy(hoveredWindowId = targetWindowId?.trim()?.takeIf { it.isNotEmpty() })
        _dragSession.value = updated
        return updated
    }

    /**
     * Attempts to drop the active drag payload on [targetWindowId]. Rejections
     * keep the drag session alive so the user can drop on another window; an
     * accepted drop records the payload in clipboard history and clears the
     * session. Returns null when no drag is active.
     */
    fun dropOn(targetWindowId: String, nowMillis: Long = clock()): ClipboardDropResult? {
        val session = _dragSession.value ?: return null
        val target = targetWindowId.trim()
        val payload = session.payload

        fun reject(reason: String): ClipboardDropResult {
            val result = ClipboardDropResult(
                accepted = false,
                payload = payload,
                sourceWindowId = session.sourceWindowId,
                targetWindowId = target,
                reason = reason,
                droppedAtMillis = nowMillis,
            )
            _lastDrop.value = result
            _dragSession.value = session.copy(hoveredWindowId = target.takeIf { it.isNotEmpty() })
            return result
        }

        if (target.isEmpty()) return reject("Target window id is blank")
        if (target == session.sourceWindowId) return reject("Cannot drop payload back into the source window")
        val acceptedTypes = _dropTargets.value[target]
            ?: return reject("Window '$target' is not a registered drop target")
        if (payload.type !in acceptedTypes) {
            return reject("Window '$target' does not accept ${payload.type.label}")
        }

        val recorded = payload.copy(
            sourceWindowId = session.sourceWindowId,
            createdAtMillis = nowMillis,
        )
        record(recorded)
        _dragSession.value = null
        val result = ClipboardDropResult(
            accepted = true,
            payload = recorded,
            sourceWindowId = session.sourceWindowId,
            targetWindowId = target,
            reason = null,
            droppedAtMillis = nowMillis,
        )
        _lastDrop.value = result
        return result
    }

    /** Cancels the active drag without touching history. */
    fun cancelDrag(): ClipboardDragSession? {
        val session = _dragSession.value
        _dragSession.value = null
        return session
    }

    companion object {
        const val MAX_HISTORY = 20

        private val IMAGE_EXTENSIONS = listOf(
            ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".heic", ".avif",
        )

        /** Heuristically classifies raw clipboard content. */
        fun detectPayloadType(raw: String): ClipboardPayloadType {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ClipboardPayloadType.TEXT
            val lower = trimmed.lowercase()
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                return ClipboardPayloadType.URL
            }
            if (lower.startsWith("image://") || lower.startsWith("data:image/")) {
                return ClipboardPayloadType.IMAGE_URI
            }
            val looksLikeUri = lower.startsWith("content://") ||
                lower.startsWith("file://") ||
                lower.startsWith("/") ||
                lower.contains("://")
            if (looksLikeUri) {
                val path = lower.substringBefore('?').substringBefore('#')
                val imageLike = lower.contains("image") || IMAGE_EXTENSIONS.any { path.endsWith(it) }
                if (imageLike) return ClipboardPayloadType.IMAGE_URI
            }
            return ClipboardPayloadType.TEXT
        }
    }
}

/** Pomodoro phases rendered as the spatial focus ring. */
enum class FocusPhase(val label: String, val defaultDurationSeconds: Int) {
    FOCUS("Focus", 25 * 60),
    SHORT_BREAK("Short Break", 5 * 60),
    LONG_BREAK("Long Break", 15 * 60),
}

/** Pomodoro configuration with sane clamping helpers. */
data class PomodoroConfig(
    val focusSeconds: Int = FocusPhase.FOCUS.defaultDurationSeconds,
    val shortBreakSeconds: Int = FocusPhase.SHORT_BREAK.defaultDurationSeconds,
    val longBreakSeconds: Int = FocusPhase.LONG_BREAK.defaultDurationSeconds,
    val focusSessionsPerLongBreak: Int = 4,
    val autoAdvance: Boolean = true,
) {
    /** Phase duration in seconds, always at least 1 so the ring can finish. */
    fun durationFor(phase: FocusPhase): Int = when (phase) {
        FocusPhase.FOCUS -> focusSeconds
        FocusPhase.SHORT_BREAK -> shortBreakSeconds
        FocusPhase.LONG_BREAK -> longBreakSeconds
    }.coerceAtLeast(1)

    fun normalizedSessionsPerLongBreak(): Int = focusSessionsPerLongBreak.coerceAtLeast(1)
}

/** Observable snapshot of the spatial ring focus timer. */
data class SpatialFocusState(
    val phase: FocusPhase = FocusPhase.FOCUS,
    val remainingSeconds: Int = FocusPhase.FOCUS.defaultDurationSeconds,
    val totalSeconds: Int = FocusPhase.FOCUS.defaultDurationSeconds,
    val running: Boolean = false,
    val completedFocusSessions: Int = 0,
    val cycleIndex: Int = 0,
    val lastTickAtMillis: Long? = null,
) {
    /** 0f at session start, 1f when the ring is fully closed. */
    val progress: Float
        get() = if (totalSeconds <= 0) {
            0f
        } else {
            ((totalSeconds - remainingSeconds).toFloat() / totalSeconds.toFloat()).coerceIn(0f, 1f)
        }

    /** Sweep of the spatial ring in degrees (0–360). */
    val ringArcDegrees: Float get() = 360f * progress

    val isFinished: Boolean get() = remainingSeconds <= 0

    val formattedRemaining: String
        get() {
            val safe = remainingSeconds.coerceAtLeast(0)
            val minutes = safe / 60
            val seconds = safe % 60
            return minutes.toString().padStart(2, '0') + ":" + seconds.toString().padStart(2, '0')
        }
}

/**
 * Focus / Pomodoro spatial ring timer.
 *
 * Drives a 25/5/15 minute work-break cycle (configurable) and exposes the
 * remaining time plus ring [SpatialFocusState.ringArcDegrees] so the HUD can
 * draw a circular spatial timer around the user. Supports wall-clock [tick]
 * as well as deterministic [tickSeconds] stepping for tests / voice macros.
 *
 * Cycle rules:
 *  - completing a FOCUS phase increments [SpatialFocusState.completedFocusSessions],
 *    then advances to SHORT_BREAK, or LONG_BREAK every Nth focus session;
 *  - completing a break advances back to FOCUS;
 *  - with `autoAdvance = true` the next phase starts running immediately and
 *    leftover seconds overflow into it; with `autoAdvance = false` the timer
 *    stops at zero and the next [start] rolls into the following phase.
 */
class SpatialFocusTimer(
    val config: PomodoroConfig = PomodoroConfig(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(
        SpatialFocusState(
            phase = FocusPhase.FOCUS,
            remainingSeconds = config.durationFor(FocusPhase.FOCUS),
            totalSeconds = config.durationFor(FocusPhase.FOCUS),
        ),
    )
    val state: StateFlow<SpatialFocusState> = _state

    val current: SpatialFocusState get() = _state.value

    val progress: Float get() = current.progress

    val ringArcDegrees: Float get() = current.ringArcDegrees

    /** Starts or resumes the timer. Rolls into the next phase if finished. */
    fun start(nowMillis: Long = clock()): SpatialFocusState {
        val state = _state.value
        if (state.running) return state
        val prepared = if (state.remainingSeconds <= 0) {
            val nextPhase = nextPhaseAfter(state.phase, state.completedFocusSessions)
            val duration = config.durationFor(nextPhase)
            state.copy(phase = nextPhase, remainingSeconds = duration, totalSeconds = duration)
        } else {
            state
        }
        val next = prepared.copy(running = true, lastTickAtMillis = nowMillis)
        _state.value = next
        return next
    }

    fun pause(): SpatialFocusState {
        val state = _state.value
        if (!state.running) return state
        val next = state.copy(running = false, lastTickAtMillis = null)
        _state.value = next
        return next
    }

    fun toggle(nowMillis: Long = clock()): SpatialFocusState =
        if (_state.value.running) pause() else start(nowMillis)

    /**
     * Wall-clock tick. Advances by every whole elapsed second since the last
     * anchor and keeps sub-second remainder so repeated ticks stay accurate.
     */
    fun tick(nowMillis: Long = clock()): SpatialFocusState {
        val state = _state.value
        if (!state.running) return state
        val last = state.lastTickAtMillis
        if (last == null) {
            val anchored = state.copy(lastTickAtMillis = nowMillis)
            _state.value = anchored
            return anchored
        }
        val elapsedMillis = nowMillis - last
        if (elapsedMillis < 1000L) return state
        val wholeSeconds = (elapsedMillis / 1000L).toInt()
        val anchor = last + wholeSeconds * 1000L
        return advanceLock(wholeSeconds, anchor)
    }

    /** Deterministically advances the running timer by [seconds]. */
    fun tickSeconds(seconds: Int = 1, nowMillis: Long = clock()): SpatialFocusState {
        if (seconds <= 0) return _state.value
        if (!_state.value.running) return _state.value
        return advanceLock(seconds, nowMillis)
    }

    /** Skips the current phase without counting it as a completed focus. */
    fun skip(nowMillis: Long = clock()): SpatialFocusState {
        val state = _state.value
        val nextPhase = nextPhaseAfter(state.phase, state.completedFocusSessions)
        val duration = config.durationFor(nextPhase)
        val next = state.copy(
            phase = nextPhase,
            remainingSeconds = duration,
            totalSeconds = duration,
            lastTickAtMillis = if (state.running) nowMillis else null,
        )
        _state.value = next
        return next
    }

    /** Stops the timer and resets the whole Pomodoro cycle. */
    fun reset(): SpatialFocusState {
        val duration = config.durationFor(FocusPhase.FOCUS)
        val next = SpatialFocusState(
            phase = FocusPhase.FOCUS,
            remainingSeconds = duration,
            totalSeconds = duration,
            running = false,
            completedFocusSessions = 0,
            cycleIndex = 0,
            lastTickAtMillis = null,
        )
        _state.value = next
        return next
    }

    private fun advanceLock(seconds: Int, anchorMillis: Long): SpatialFocusState {
        var remainingInput = seconds
        var state = _state.value
        var guard = 0
        while (remainingInput > 0 && state.running && guard < MAX_ADVANCE_LOOPS) {
            guard++
            if (state.remainingSeconds > remainingInput) {
                state = state.copy(
                    remainingSeconds = state.remainingSeconds - remainingInput,
                    lastTickAtMillis = anchorMillis,
                )
                remainingInput = 0
                continue
            }
            remainingInput -= state.remainingSeconds.coerceAtLeast(0)
            val completedFocus = if (state.phase == FocusPhase.FOCUS) {
                state.completedFocusSessions + 1
            } else {
                state.completedFocusSessions
            }
            val cycle = completedFocus % config.normalizedSessionsPerLongBreak()
            val nextPhase = nextPhaseAfter(state.phase, completedFocus)
            val nextDuration = config.durationFor(nextPhase)
            if (config.autoAdvance) {
                state = state.copy(
                    phase = nextPhase,
                    remainingSeconds = nextDuration,
                    totalSeconds = nextDuration,
                    completedFocusSessions = completedFocus,
                    cycleIndex = cycle,
                    running = true,
                    lastTickAtMillis = anchorMillis,
                )
            } else {
                state = state.copy(
                    remainingSeconds = 0,
                    completedFocusSessions = completedFocus,
                    cycleIndex = cycle,
                    running = false,
                    lastTickAtMillis = null,
                )
                remainingInput = 0
            }
        }
        _state.value = state
        return state
    }

    private fun nextPhaseAfter(phase: FocusPhase, completedFocusCount: Int): FocusPhase = when (phase) {
        FocusPhase.FOCUS -> {
            val perLongBreak = config.normalizedSessionsPerLongBreak()
            if (completedFocusCount > 0 && completedFocusCount % perLongBreak == 0) {
                FocusPhase.LONG_BREAK
            } else {
                FocusPhase.SHORT_BREAK
            }
        }
        FocusPhase.SHORT_BREAK, FocusPhase.LONG_BREAK -> FocusPhase.FOCUS
    }

    companion object {
        private const val MAX_ADVANCE_LOOPS = 10_000

        const val DEFAULT_RING_YAW_DEG = 0f
        const val DEFAULT_RING_ELEVATION_DEG = -9f
        const val DEFAULT_RING_RADIUS_METERS = 1.55f
        const val DEFAULT_RING_WIDTH_METERS = 0.52f

        /** Spatial pose of the HUD ring panel just below the user's sight line. */
        fun ringAnchorPose(
            radiusMeters: Float = DEFAULT_RING_RADIUS_METERS,
            elevationDeg: Float = DEFAULT_RING_ELEVATION_DEG,
            widthMeters: Float = DEFAULT_RING_WIDTH_METERS,
        ): SpatialPose = SpatialPose.fromSpherical(
            yawDeg = DEFAULT_RING_YAW_DEG,
            elevationDeg = elevationDeg,
            radiusMeters = radiusMeters.coerceIn(
                AuraHardwareProfile.MIN_RADIUS_METERS,
                AuraHardwareProfile.MAX_RADIUS_METERS,
            ),
            widthMeters = widthMeters.coerceIn(
                AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
                AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
            ),
            aspectRatio = 1f,
            curveDeg = 12f,
        )
    }
}
