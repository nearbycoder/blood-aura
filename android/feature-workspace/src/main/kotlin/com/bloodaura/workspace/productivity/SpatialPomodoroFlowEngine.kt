package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max

// ── Flow modes ──────────────────────────────────────────────────────────────

/**
 * Supported focus cadences for [SpatialPomodoroFlowEngine].
 *
 * [CLASSIC_POMODORO] is the classic 25/5/15 cycle, [DEEP_FOCUS] is 50/10 with a
 * 25 minute long break, and [FLOWTIME] is open-ended: focus counts up until the
 * user explicitly completes the sprint via
 * [SpatialPomodoroFlowEngine.completeFlowtimeSprint].
 */
@Serializable
enum class PomodoroFlowMode(
    val label: String,
    val focusMinutes: Int?,
    val shortBreakMinutes: Int,
    val longBreakMinutes: Int,
    val longBreakEvery: Int,
) {
    @SerialName("classic_pomodoro")
    CLASSIC_POMODORO("Classic Pomodoro 25/5/15", 25, 5, 15, 4),

    @SerialName("deep_focus")
    DEEP_FOCUS("Deep Focus 50/10", 50, 10, 25, 4),

    @SerialName("flowtime")
    FLOWTIME("Flowtime (open-ended)", null, 5, 15, 4),
    ;

    val isOpenEnded: Boolean get() = focusMinutes == null

    val focusMs: Long?
        get() = focusMinutes?.toLong()?.times(SpatialPomodoroFlowEngine.MINUTE_MS)

    val shortBreakMs: Long
        get() = shortBreakMinutes.toLong() * SpatialPomodoroFlowEngine.MINUTE_MS

    val longBreakMs: Long
        get() = longBreakMinutes.toLong() * SpatialPomodoroFlowEngine.MINUTE_MS

    fun breakMs(isLongBreak: Boolean): Long =
        if (isLongBreak) longBreakMs else shortBreakMs

    companion object {
        fun fromWire(raw: String?): PomodoroFlowMode? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { mode ->
                mode.name.lowercase() == key || mode.wireValue == key
            }
        }
    }
}

private val PomodoroFlowMode.wireValue: String
    get() = when (this) {
        PomodoroFlowMode.CLASSIC_POMODORO -> "classic_pomodoro"
        PomodoroFlowMode.DEEP_FOCUS -> "deep_focus"
        PomodoroFlowMode.FLOWTIME -> "flowtime"
    }

// ── Session phase ───────────────────────────────────────────────────────────

/** Lifecycle phase of a spatial Pomodoro/Flowtime session. */
@Serializable
enum class PomodoroFlowPhase {
    IDLE,
    FOCUS,
    SHORT_BREAK,
    LONG_BREAK,
    PAUSED,
}

// ── 20-20-20 eye rest ───────────────────────────────────────────────────────

/** 20-20-20 micro-prompt emitted every 20 minutes of focus. */
@Serializable
data class MicroEyeRestPrompt(
    val message: String = DEFAULT_MESSAGE,
    val distanceFeet: Int = SpatialPomodoroFlowEngine.EYE_REST_DISTANCE_FEET,
    val durationSeconds: Int = SpatialPomodoroFlowEngine.EYE_REST_DURATION_SECONDS,
) {
    companion object {
        const val DEFAULT_MESSAGE: String = "20-20-20 eye rest: look 20 feet away for 20 seconds."
    }
}

// ── Configuration ───────────────────────────────────────────────────────────

/**
 * XREAL Aura ergonomics + timer configuration. Defaults match the Aura
 * recommendation: electrochromic dimming level 3 during focus sprints, level 0
 * (clear passthrough) on breaks, and a 20-20-20 eye-rest prompt every 20 min.
 */
data class SpatialPomodoroConfig(
    val focusDimmingLevel: Int = SpatialPomodoroFlowEngine.FOCUS_DIMMING_LEVEL,
    val breakDimmingLevel: Int = SpatialPomodoroFlowEngine.BREAK_DIMMING_LEVEL,
    val eyeRestIntervalMs: Long =
        SpatialPomodoroFlowEngine.EYE_REST_INTERVAL_MINUTES * SpatialPomodoroFlowEngine.MINUTE_MS,
    val eyeRestDurationMs: Long =
        SpatialPomodoroFlowEngine.EYE_REST_DURATION_SECONDS * SpatialPomodoroFlowEngine.SECOND_MS,
    val eyeRestDistanceFeet: Int = SpatialPomodoroFlowEngine.EYE_REST_DISTANCE_FEET,
    val autoStartNextSprint: Boolean = true,
) {
    fun normalized(): SpatialPomodoroConfig = copy(
        focusDimmingLevel = focusDimmingLevel.coerceIn(
            SpatialPomodoroFlowEngine.MIN_DIMMING_LEVEL,
            SpatialPomodoroFlowEngine.MAX_DIMMING_LEVEL,
        ),
        breakDimmingLevel = breakDimmingLevel.coerceIn(
            SpatialPomodoroFlowEngine.MIN_DIMMING_LEVEL,
            SpatialPomodoroFlowEngine.MAX_DIMMING_LEVEL,
        ),
        eyeRestIntervalMs = eyeRestIntervalMs.coerceAtLeast(SpatialPomodoroFlowEngine.MINUTE_MS),
        eyeRestDurationMs = eyeRestDurationMs.coerceAtLeast(SpatialPomodoroFlowEngine.SECOND_MS),
        eyeRestDistanceFeet = eyeRestDistanceFeet.coerceIn(1, 100),
    )
}

// ── Serializable snapshot ───────────────────────────────────────────────────

/**
 * Durable snapshot of the Pomodoro/Flowtime session and cumulative focus stats.
 * Can be persisted with [SpatialPomodoroFlowEngine.exportSnapshotJson] and
 * restored with [SpatialPomodoroFlowEngine.importSnapshotJson].
 */
@Serializable
data class PomodoroSnapshot(
    val mode: PomodoroFlowMode = PomodoroFlowMode.CLASSIC_POMODORO,
    val phase: PomodoroFlowPhase = PomodoroFlowPhase.IDLE,
    val pausedFromPhase: PomodoroFlowPhase? = null,
    val phaseElapsedMs: Long = 0L,
    val phaseTotalMs: Long? = null,
    val phaseRemainingMs: Long? = null,
    val completedSprints: Int = 0,
    val focusStreak: Int = 0,
    val bestFocusStreak: Int = 0,
    val totalFocusMs: Long = 0L,
    val distractionInterruptions: Int = 0,
    val eyeRestPromptsTriggered: Int = 0,
    val activeEyeRestPrompt: MicroEyeRestPrompt? = null,
    val eyeRestPromptRemainingMs: Long = 0L,
    val eyeRestFocusMsSinceLastPrompt: Long = 0L,
    val suggestedDimmingLevel: Int = SpatialPomodoroFlowEngine.BREAK_DIMMING_LEVEL,
    val lastDistractionLabel: String? = null,
    val lastDistractionAtMs: Long? = null,
    val lastEyeRestPromptAtMs: Long? = null,
    val updatedAtMs: Long = 0L,
) {
    /** Phase being timed, unwrapping PAUSED to the phase that was paused. */
    val underlyingPhase: PomodoroFlowPhase
        get() = if (phase == PomodoroFlowPhase.PAUSED) {
            pausedFromPhase ?: PomodoroFlowPhase.IDLE
        } else {
            phase
        }

    val isPaused: Boolean get() = phase == PomodoroFlowPhase.PAUSED

    val isFocusActive: Boolean get() = underlyingPhase == PomodoroFlowPhase.FOCUS

    val isBreakActive: Boolean
        get() = underlyingPhase == PomodoroFlowPhase.SHORT_BREAK ||
            underlyingPhase == PomodoroFlowPhase.LONG_BREAK

    val isActive: Boolean get() = phase != PomodoroFlowPhase.IDLE

    /** Cumulative focused time rounded down to whole minutes. */
    val totalFocusMinutes: Int
        get() = (totalFocusMs.coerceAtLeast(0L) / SpatialPomodoroFlowEngine.MINUTE_MS)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

    /** Remaining time in the active phase, or 0 for open-ended Flowtime. */
    val remainingMs: Long
        get() = phaseRemainingMs?.coerceAtLeast(0L) ?: 0L

    /** Remaining time in the active phase rounded up to whole seconds. */
    val remainingSeconds: Int
        get() = if (phaseRemainingMs == null) {
            0
        } else {
            ((remainingMs + 999L) / 1000L)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        }

    /** Progress through the current timed phase in `0f..1f`. */
    val progressFraction: Float
        get() {
            val total = phaseTotalMs ?: return 0f
            val remaining = phaseRemainingMs ?: return 0f
            if (total <= 0L) return 0f
            return ((total - remaining).toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }
}

// ── Tick result ─────────────────────────────────────────────────────────────

/** Deterministic outcome of a [SpatialPomodoroFlowEngine.tick] call. */
data class PomodoroFlowTickResult(
    val advancedMs: Long,
    val completedSprints: Int,
    val completedBreaks: Int,
    val eyeRestPromptsTriggered: Int,
    val phaseChanged: Boolean,
    val snapshot: PomodoroSnapshot,
) {
    val transitioned: Boolean get() = phaseChanged
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * Deterministic spatial Pomodoro/Flowtime engine with XREAL Aura ergonomics.
 *
 * Time only advances through explicit [tick] calls with a caller-supplied
 * `deltaMs`, so the timer is fully testable and independent of wall clock
 * drift; the injectable [clock] is used solely for timestamps. On focus the
 * engine suggests electrochromic lens dimming level 3, on break it lifts to
 * level 0 for clear passthrough, and every 20 minutes of focus it emits a
 * 20-20-20 eye-rest micro-prompt (look 20 feet away for 20 seconds).
 */
class SpatialPomodoroFlowEngine(
    initialMode: PomodoroFlowMode = PomodoroFlowMode.CLASSIC_POMODORO,
    initialConfig: SpatialPomodoroConfig = SpatialPomodoroConfig(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val config: SpatialPomodoroConfig = initialConfig.normalized()
    private val pendingLensCommands = mutableListOf<SetElectrochromicDimmingCommand>()

    private val _snapshot: MutableStateFlow<PomodoroSnapshot>

    /** Observable session + analytics snapshot. */
    val snapshot: StateFlow<PomodoroSnapshot>

    init {
        val now = clock()
        _snapshot = MutableStateFlow(
            PomodoroSnapshot(
                mode = initialMode,
                phase = PomodoroFlowPhase.IDLE,
                suggestedDimmingLevel = config.breakDimmingLevel,
                updatedAtMs = now,
            ),
        )
        snapshot = _snapshot
    }

    val currentSnapshot: PomodoroSnapshot get() = _snapshot.value

    /** Current recommended electrochromic lens dimming level. */
    val suggestedDimmingLevel: Int get() = _snapshot.value.suggestedDimmingLevel

    // ── Session lifecycle ────────────────────────────────────────────────────

    /**
     * Starts a focus sprint from [PomodoroFlowPhase.IDLE]. The optional [mode]
     * selects the cadence for this sprint; by default the current mode is used.
     */
    fun start(mode: PomodoroFlowMode = _snapshot.value.mode): Boolean = synchronized(lock) {
        val current = _snapshot.value
        if (current.phase != PomodoroFlowPhase.IDLE) {
            false
        } else {
            _snapshot.value = enterFocus(current, mode)
            true
        }
    }

    /** Changes the cadence while idle; returns false while a session is active. */
    fun setMode(mode: PomodoroFlowMode): Boolean = synchronized(lock) {
        val current = _snapshot.value
        if (current.phase != PomodoroFlowPhase.IDLE) {
            false
        } else {
            _snapshot.value = current.copy(mode = mode, updatedAtMs = clock())
            true
        }
    }

    /**
     * Completes the active open-ended Flowtime focus sprint, credits it as a
     * completed sprint and transitions to a short/long break. Returns false if
     * the engine is not in an active Flowtime focus with elapsed focus time.
     */
    fun completeFlowtimeSprint(): Boolean = synchronized(lock) {
        val current = _snapshot.value
        if (current.mode != PomodoroFlowMode.FLOWTIME ||
            current.phase != PomodoroFlowPhase.FOCUS ||
            current.phaseElapsedMs <= 0L
        ) {
            false
        } else {
            val updatedSprints = current.completedSprints + 1
            val updatedStreak = current.focusStreak + 1
            val completed = current.copy(
                completedSprints = updatedSprints,
                focusStreak = updatedStreak,
                bestFocusStreak = max(current.bestFocusStreak, updatedStreak),
                updatedAtMs = clock(),
            )
            _snapshot.value = enterBreak(completed, updatedSprints)
            true
        }
    }

    /**
     * Pauses the running focus or break phase. Timers and eye-rest countdowns
     * freeze until [resume] is called.
     */
    fun pause(): Boolean = synchronized(lock) {
        val current = _snapshot.value
        if (current.phase != PomodoroFlowPhase.FOCUS &&
            current.phase != PomodoroFlowPhase.SHORT_BREAK &&
            current.phase != PomodoroFlowPhase.LONG_BREAK
        ) {
            false
        } else {
            _snapshot.value = current.copy(
                phase = PomodoroFlowPhase.PAUSED,
                pausedFromPhase = current.phase,
                updatedAtMs = clock(),
            )
            true
        }
    }

    /** Resumes a paused focus or break phase. */
    fun resume(): Boolean = synchronized(lock) {
        val current = _snapshot.value
        val target = current.pausedFromPhase
        if (current.phase != PomodoroFlowPhase.PAUSED ||
            target == null ||
            target == PomodoroFlowPhase.IDLE ||
            target == PomodoroFlowPhase.PAUSED
        ) {
            false
        } else {
            _snapshot.value = current.copy(
                phase = target,
                pausedFromPhase = null,
                updatedAtMs = clock(),
            )
            true
        }
    }

    /**
     * Stops the active session and returns to IDLE, restoring clear passthrough
     * dimming. Stopping during focus breaks the current focus streak without
     * recording a distraction interruption; cumulative stats are preserved.
     */
    fun stop(): Boolean = synchronized(lock) {
        val current = _snapshot.value
        if (current.phase == PomodoroFlowPhase.IDLE) {
            false
        } else {
            val underlying = current.underlyingPhase
            val cleared = current.copy(
                phase = PomodoroFlowPhase.IDLE,
                pausedFromPhase = null,
                phaseElapsedMs = 0L,
                phaseTotalMs = null,
                phaseRemainingMs = null,
                activeEyeRestPrompt = null,
                eyeRestPromptRemainingMs = 0L,
                eyeRestFocusMsSinceLastPrompt = 0L,
                focusStreak = if (underlying == PomodoroFlowPhase.FOCUS) 0 else current.focusStreak,
                updatedAtMs = clock(),
            )
            _snapshot.value = withLensSuggestion(cleared, config.breakDimmingLevel)
            true
        }
    }

    // ── Distractions ─────────────────────────────────────────────────────────

    /**
     * Records a distraction interruption during an active focus phase (including
     * paused focus). Resets the current focus streak, increments the interruption
     * counter and stores the latest label/timestamp. Returns false outside focus.
     */
    fun recordDistraction(label: String? = null): Boolean = synchronized(lock) {
        val current = _snapshot.value
        if (current.underlyingPhase != PomodoroFlowPhase.FOCUS) {
            false
        } else {
            val now = clock()
            val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }
            _snapshot.value = current.copy(
                distractionInterruptions = current.distractionInterruptions + 1,
                focusStreak = 0,
                lastDistractionLabel = cleanLabel,
                lastDistractionAtMs = now,
                updatedAtMs = now,
            )
            true
        }
    }

    // ── Deterministic time advancement ───────────────────────────────────────

    /**
     * Advances timers by [deltaMs]. Negative values are treated as zero.
     *
     * Handles phase completion, automatic next-sprint start (fixed modes),
     * Flowtime return-to-idle after break, lens dimming suggestions and
     * 20-20-20 eye-rest prompts. Eye-rest prompts trigger every configured
     * interval of accumulated focus and stay active for the configured duration.
     */
    fun tick(deltaMs: Long): PomodoroFlowTickResult = synchronized(lock) {
        val current = _snapshot.value
        val safeDelta = deltaMs.coerceAtLeast(0L)
        if (safeDelta == 0L ||
            current.phase == PomodoroFlowPhase.IDLE ||
            current.phase == PomodoroFlowPhase.PAUSED
        ) {
            val updated = current.copy(updatedAtMs = clock())
            if (updated != current) _snapshot.value = updated
            PomodoroFlowTickResult(
                advancedMs = 0L,
                completedSprints = 0,
                completedBreaks = 0,
                eyeRestPromptsTriggered = 0,
                phaseChanged = false,
                snapshot = updated,
            )
        } else {
            var s = current.copy(updatedAtMs = clock())
            var remainingDelta = safeDelta
            var advanced = 0L
            var completedSprints = 0
            var completedBreaks = 0
            var promptsTriggered = 0
            var phaseChanged = false

            while (true) {
                // 1) Expire an active eye-rest prompt once its countdown ends.
                if (s.activeEyeRestPrompt != null && s.eyeRestPromptRemainingMs <= 0L) {
                    s = s.copy(
                        activeEyeRestPrompt = null,
                        eyeRestPromptRemainingMs = 0L,
                    )
                }

                // 2) Trigger the 20-20-20 prompt every eye-rest interval of focus.
                if (s.phase == PomodoroFlowPhase.FOCUS &&
                    s.eyeRestFocusMsSinceLastPrompt >= config.eyeRestIntervalMs
                ) {
                    s = s.copy(
                        activeEyeRestPrompt = buildEyeRestPrompt(),
                        eyeRestPromptRemainingMs = config.eyeRestDurationMs,
                        eyeRestFocusMsSinceLastPrompt =
                            s.eyeRestFocusMsSinceLastPrompt - config.eyeRestIntervalMs,
                        eyeRestPromptsTriggered = s.eyeRestPromptsTriggered + 1,
                        lastEyeRestPromptAtMs = clock(),
                    )
                    promptsTriggered++
                    continue
                }

                // 3) Complete a fixed-duration focus sprint.
                if (s.phase == PomodoroFlowPhase.FOCUS) {
                    val phaseRemaining = s.phaseRemainingMs
                    if (phaseRemaining != null && phaseRemaining <= 0L) {
                        val updatedSprints = s.completedSprints + 1
                        val updatedStreak = s.focusStreak + 1
                        val completed = s.copy(
                            completedSprints = updatedSprints,
                            focusStreak = updatedStreak,
                            bestFocusStreak = max(s.bestFocusStreak, updatedStreak),
                            phaseRemainingMs = 0L,
                        )
                        s = enterBreak(completed, updatedSprints)
                        completedSprints++
                        phaseChanged = true
                        continue
                    }
                }

                // 4) Complete a break and either auto-start the next focus
                //    sprint (fixed modes) or return to IDLE (Flowtime / opt-out).
                if (s.phase == PomodoroFlowPhase.SHORT_BREAK ||
                    s.phase == PomodoroFlowPhase.LONG_BREAK
                ) {
                    val phaseRemaining = s.phaseRemainingMs ?: 0L
                    if (phaseRemaining <= 0L) {
                        val idle = s.copy(
                            phase = PomodoroFlowPhase.IDLE,
                            pausedFromPhase = null,
                            phaseElapsedMs = 0L,
                            phaseTotalMs = null,
                            phaseRemainingMs = null,
                            activeEyeRestPrompt = null,
                            eyeRestPromptRemainingMs = 0L,
                            eyeRestFocusMsSinceLastPrompt = 0L,
                            updatedAtMs = clock(),
                        )
                        completedBreaks++
                        phaseChanged = true
                        s = if (!s.mode.isOpenEnded && config.autoStartNextSprint) {
                            enterFocus(idle, s.mode)
                        } else {
                            withLensSuggestion(idle, config.breakDimmingLevel)
                        }
                        continue
                    }
                }

                if (s.phase == PomodoroFlowPhase.IDLE ||
                    s.phase == PomodoroFlowPhase.PAUSED ||
                    remainingDelta <= 0L
                ) {
                    break
                }

                // 5) Advance to the earliest upcoming event.
                val phaseRemaining = s.phaseRemainingMs
                val promptRemaining = if (s.activeEyeRestPrompt != null) {
                    s.eyeRestPromptRemainingMs
                } else {
                    Long.MAX_VALUE
                }
                val untilEyeRest = if (s.phase == PomodoroFlowPhase.FOCUS) {
                    (config.eyeRestIntervalMs - s.eyeRestFocusMsSinceLastPrompt)
                        .coerceAtLeast(0L)
                } else {
                    Long.MAX_VALUE
                }

                var step = remainingDelta
                if (phaseRemaining != null && phaseRemaining > 0L) {
                    step = minOf(step, phaseRemaining)
                }
                if (promptRemaining > 0L && promptRemaining < step) {
                    step = promptRemaining
                }
                if (untilEyeRest > 0L && untilEyeRest < step) {
                    step = untilEyeRest
                }
                if (step <= 0L) break

                val promptExpired = s.activeEyeRestPrompt != null
                var next = s.copy(
                    phaseElapsedMs = s.phaseElapsedMs + step,
                    phaseRemainingMs = s.phaseRemainingMs?.let { (it - step).coerceAtLeast(0L) },
                    eyeRestPromptRemainingMs = if (promptExpired) {
                        (s.eyeRestPromptRemainingMs - step).coerceAtLeast(0L)
                    } else {
                        0L
                    },
                )
                if (next.phase == PomodoroFlowPhase.FOCUS) {
                    next = next.copy(
                        totalFocusMs = next.totalFocusMs + step,
                        eyeRestFocusMsSinceLastPrompt = next.eyeRestFocusMsSinceLastPrompt + step,
                    )
                }
                remainingDelta -= step
                advanced += step
                s = next
            }

            s = s.copy(updatedAtMs = clock())
            _snapshot.value = s
            PomodoroFlowTickResult(
                advancedMs = advanced,
                completedSprints = completedSprints,
                completedBreaks = completedBreaks,
                eyeRestPromptsTriggered = promptsTriggered,
                phaseChanged = phaseChanged,
                snapshot = s,
            )
        }
    }

    // ── XREAL Aura lens commands ─────────────────────────────────────────────

    /**
     * Returns and clears queued electrochromic dimming commands emitted by
     * phase transitions: level 3 on focus start, level 0 on break/idle.
     */
    fun drainLensCommands(): List<SetElectrochromicDimmingCommand> = synchronized(lock) {
        if (pendingLensCommands.isEmpty()) {
            emptyList()
        } else {
            val drained = pendingLensCommands.toList()
            pendingLensCommands.clear()
            drained
        }
    }

    // ── Serialization ────────────────────────────────────────────────────────

    /** Serializes the current [PomodoroSnapshot] to JSON. */
    fun exportSnapshotJson(): String = synchronized(lock) {
        snapshotJson.encodeToString(PomodoroSnapshot.serializer(), _snapshot.value)
    }

    /**
     * Restores a snapshot previously produced by [exportSnapshotJson]. Invalid
     * JSON or malformed values leave the current state untouched and return
     * false. Pending lens commands are cleared on a successful import.
     */
    fun importSnapshotJson(raw: String): Boolean = synchronized(lock) {
        val parsed = try {
            snapshotJson.decodeFromString(PomodoroSnapshot.serializer(), raw)
        } catch (_: Exception) {
            null
        }
        if (parsed == null) {
            false
        } else {
            pendingLensCommands.clear()
            _snapshot.value = parsed.sanitized()
            true
        }
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    private fun enterFocus(state: PomodoroSnapshot, mode: PomodoroFlowMode): PomodoroSnapshot {
        val now = clock()
        val focusTotal = mode.focusMs
        val focused = state.copy(
            mode = mode,
            phase = PomodoroFlowPhase.FOCUS,
            pausedFromPhase = null,
            phaseElapsedMs = 0L,
            phaseTotalMs = focusTotal,
            phaseRemainingMs = focusTotal,
            activeEyeRestPrompt = null,
            eyeRestPromptRemainingMs = 0L,
            eyeRestFocusMsSinceLastPrompt = 0L,
            updatedAtMs = now,
        )
        return withLensSuggestion(focused, config.focusDimmingLevel)
    }

    private fun enterBreak(state: PomodoroSnapshot, completedSprintsForCycle: Int): PomodoroSnapshot {
        val now = clock()
        val mode = state.mode
        val isLongBreak = completedSprintsForCycle > 0 &&
            completedSprintsForCycle % mode.longBreakEvery == 0
        val duration = mode.breakMs(isLongBreak)
        val breakPhase = if (isLongBreak) {
            PomodoroFlowPhase.LONG_BREAK
        } else {
            PomodoroFlowPhase.SHORT_BREAK
        }
        val resting = state.copy(
            phase = breakPhase,
            pausedFromPhase = null,
            phaseElapsedMs = 0L,
            phaseTotalMs = duration,
            phaseRemainingMs = duration,
            activeEyeRestPrompt = null,
            eyeRestPromptRemainingMs = 0L,
            eyeRestFocusMsSinceLastPrompt = 0L,
            updatedAtMs = now,
        )
        return withLensSuggestion(resting, config.breakDimmingLevel)
    }

    private fun withLensSuggestion(state: PomodoroSnapshot, level: Int): PomodoroSnapshot {
        val clamped = level.coerceIn(
            SpatialPomodoroFlowEngine.MIN_DIMMING_LEVEL,
            SpatialPomodoroFlowEngine.MAX_DIMMING_LEVEL,
        )
        if (state.suggestedDimmingLevel == clamped) return state
        pendingLensCommands.add(SetElectrochromicDimmingCommand(level = clamped, auto = false))
        if (pendingLensCommands.size > MAX_QUEUED_LENS_COMMANDS) {
            pendingLensCommands.removeAt(0)
        }
        return state.copy(suggestedDimmingLevel = clamped)
    }

    private fun buildEyeRestPrompt(): MicroEyeRestPrompt {
        val seconds = (config.eyeRestDurationMs / SECOND_MS).coerceAtLeast(1L)
        return MicroEyeRestPrompt(
            message = "20-20-20 eye rest: look ${config.eyeRestDistanceFeet} feet away for $seconds seconds.",
            distanceFeet = config.eyeRestDistanceFeet,
            durationSeconds = seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    private fun PomodoroSnapshot.sanitized(): PomodoroSnapshot {
        val resolvedPausedFrom = if (phase == PomodoroFlowPhase.PAUSED &&
            pausedFromPhase != null &&
            pausedFromPhase != PomodoroFlowPhase.PAUSED &&
            pausedFromPhase != PomodoroFlowPhase.IDLE
        ) {
            pausedFromPhase
        } else {
            null
        }
        val resolvedPhase = if (phase == PomodoroFlowPhase.PAUSED && resolvedPausedFrom == null) {
            PomodoroFlowPhase.IDLE
        } else {
            phase
        }
        val underlying = if (resolvedPhase == PomodoroFlowPhase.PAUSED) {
            resolvedPausedFrom
        } else {
            resolvedPhase
        }
        val cleanPrompt = if (underlying == PomodoroFlowPhase.FOCUS) {
            activeEyeRestPrompt
        } else {
            null
        }
        val cleanSprints = completedSprints.coerceAtLeast(0)
        val cleanStreak = focusStreak.coerceAtLeast(0)
        return copy(
            phase = resolvedPhase,
            pausedFromPhase = if (resolvedPhase == PomodoroFlowPhase.PAUSED) resolvedPausedFrom else null,
            phaseElapsedMs = if (resolvedPhase == PomodoroFlowPhase.IDLE) 0L else phaseElapsedMs.coerceAtLeast(0L),
            phaseTotalMs = if (resolvedPhase == PomodoroFlowPhase.IDLE) null else phaseTotalMs?.coerceAtLeast(0L),
            phaseRemainingMs = if (resolvedPhase == PomodoroFlowPhase.IDLE) null else phaseRemainingMs?.coerceAtLeast(0L),
            completedSprints = cleanSprints,
            focusStreak = cleanStreak,
            bestFocusStreak = max(bestFocusStreak.coerceAtLeast(0), cleanStreak),
            totalFocusMs = totalFocusMs.coerceAtLeast(0L),
            distractionInterruptions = distractionInterruptions.coerceAtLeast(0),
            eyeRestPromptsTriggered = eyeRestPromptsTriggered.coerceAtLeast(0),
            activeEyeRestPrompt = cleanPrompt,
            eyeRestPromptRemainingMs = if (cleanPrompt != null) {
                eyeRestPromptRemainingMs.coerceAtLeast(0L)
            } else {
                0L
            },
            eyeRestFocusMsSinceLastPrompt = eyeRestFocusMsSinceLastPrompt.coerceAtLeast(0L),
            suggestedDimmingLevel = suggestedDimmingLevel.coerceIn(
                MIN_DIMMING_LEVEL,
                MAX_DIMMING_LEVEL,
            ),
        )
    }

    companion object {
        const val MINUTE_MS: Long = 60_000L
        const val SECOND_MS: Long = 1_000L
        const val EYE_REST_INTERVAL_MINUTES: Int = 20
        const val EYE_REST_DURATION_SECONDS: Int = 20
        const val EYE_REST_DISTANCE_FEET: Int = 20
        const val FOCUS_DIMMING_LEVEL: Int = 3
        const val BREAK_DIMMING_LEVEL: Int = 0
        const val MIN_DIMMING_LEVEL: Int = 0
        const val MAX_DIMMING_LEVEL: Int = 5

        private const val MAX_QUEUED_LENS_COMMANDS: Int = 64

        private val snapshotJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            isLenient = true
            coerceInputValues = true
        }
    }
}
