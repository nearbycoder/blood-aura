package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max

// ── Focus cadence profiles ──────────────────────────────────────────────────

/** Built-in deep-work cadence profiles plus a custom slot. */
@Serializable
enum class FocusCadencePreset(
    val label: String,
    val focusMinutes: Int,
    val shortBreakMinutes: Int,
    val longBreakMinutes: Int,
    val longBreakEvery: Int,
) {
    @SerialName("classic_25_5")
    CLASSIC_25_5("Classic 25/5", 25, 5, 15, 4),

    @SerialName("deep_work_50_10")
    DEEP_WORK_50_10("Deep Work 50/10", 50, 10, 25, 4),

    @SerialName("ultra_90_20")
    ULTRA_90_20("Ultra 90/20", 90, 20, 30, 3),

    @SerialName("sprint_15_3")
    SPRINT_15_3("Sprint 15/3", 15, 3, 10, 4),

    @SerialName("custom")
    CUSTOM("Custom", 25, 5, 15, 4),
    ;

    fun toCadence(
        focusMinutes: Int = this.focusMinutes,
        shortBreakMinutes: Int = this.shortBreakMinutes,
        longBreakMinutes: Int = this.longBreakMinutes,
        longBreakEvery: Int = this.longBreakEvery,
    ): FocusCadence = FocusCadence(
        preset = this,
        focusMinutes = focusMinutes,
        shortBreakMinutes = shortBreakMinutes,
        longBreakMinutes = longBreakMinutes,
        longBreakEvery = longBreakEvery,
    ).normalized()

    companion object {
        fun fromWire(raw: String?): FocusCadencePreset? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.name.lowercase() == key }
        }
    }
}

/** Resolved set of focus/break durations used by the engine. */
@Serializable
data class FocusCadence(
    val preset: FocusCadencePreset = FocusCadencePreset.CLASSIC_25_5,
    val focusMinutes: Int = 25,
    val shortBreakMinutes: Int = 5,
    val longBreakMinutes: Int = 15,
    val longBreakEvery: Int = 4,
) {
    val focusMs: Long get() = focusMinutes.toLong() * DWP_MINUTE_MS
    val shortBreakMs: Long get() = shortBreakMinutes.toLong() * DWP_MINUTE_MS
    val longBreakMs: Long get() = longBreakMinutes.toLong() * DWP_MINUTE_MS

    fun durationMsFor(phase: PomodoroPhase): Long = when (phase) {
        PomodoroPhase.FOCUS -> focusMs
        PomodoroPhase.SHORT_BREAK -> shortBreakMs
        PomodoroPhase.LONG_BREAK -> longBreakMs
        else -> 0L
    }

    fun normalized(): FocusCadence = copy(
        focusMinutes = focusMinutes.coerceIn(1, 180),
        shortBreakMinutes = shortBreakMinutes.coerceIn(1, 60),
        longBreakMinutes = longBreakMinutes.coerceIn(1, 120),
        longBreakEvery = longBreakEvery.coerceIn(1, 12),
    )

    companion object {
        fun fromPreset(
            preset: FocusCadencePreset,
            focusMinutes: Int? = null,
            shortBreakMinutes: Int? = null,
            longBreakMinutes: Int? = null,
            longBreakEvery: Int? = null,
        ): FocusCadence = FocusCadence(
            preset = preset,
            focusMinutes = focusMinutes ?: preset.focusMinutes,
            shortBreakMinutes = shortBreakMinutes ?: preset.shortBreakMinutes,
            longBreakMinutes = longBreakMinutes ?: preset.longBreakMinutes,
            longBreakEvery = longBreakEvery ?: preset.longBreakEvery,
        ).normalized()

        fun custom(
            focusMinutes: Int,
            shortBreakMinutes: Int = 5,
            longBreakMinutes: Int = 15,
            longBreakEvery: Int = 4,
        ): FocusCadence = FocusCadence(
            preset = FocusCadencePreset.CUSTOM,
            focusMinutes = focusMinutes,
            shortBreakMinutes = shortBreakMinutes,
            longBreakMinutes = longBreakMinutes,
            longBreakEvery = longBreakEvery,
        ).normalized()
    }
}

// ── Session lifecycle + tags ────────────────────────────────────────────────

/** Phases of a deep-work session cycle. */
@Serializable
enum class PomodoroPhase {
    IDLE,
    FOCUS,
    SHORT_BREAK,
    LONG_BREAK,
    PAUSED,
    COMPLETED,
}

/** Deep-work activity tags tracked in the analytics breakdown. */
@Serializable
enum class FocusTag(val wire: String, val label: String) {
    @SerialName("coding")
    CODING("coding", "Coding"),

    @SerialName("writing")
    WRITING("writing", "Writing"),

    @SerialName("design")
    DESIGN("design", "Design"),

    @SerialName("study")
    STUDY("study", "Study"),
    ;

    companion object {
        fun fromWire(raw: String?): FocusTag? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

// ── XR spatial automation ───────────────────────────────────────────────────

/** 20-20-20 eye-rest prompt shown whenever a break phase starts. */
@Serializable
data class EyeRestPrompt(
    val message: String = DEFAULT_MESSAGE,
    val distanceFeet: Int = 20,
    val durationSeconds: Int = 20,
) {
    companion object {
        const val DEFAULT_MESSAGE: String = "Look 20 feet away for 20 seconds to relax your eyes!"
    }
}

/**
 * A bundle of spatial actions the host should apply when a phase begins.
 * [auraCommands] use only the existing `core.protocol` command catalog.
 */
data class SpatialAutomationPlan(
    val triggerPhase: PomodoroPhase,
    val auraCommands: List<AuraCommand> = emptyList(),
    val suggestedMode: AuraMode? = null,
    val dimmingLevel: Int = 0,
    val distractionShieldEnabled: Boolean = false,
    val hiddenAppPackages: List<String> = emptyList(),
    val restoredAppPackages: List<String> = emptyList(),
    val eyeRestPrompt: EyeRestPrompt? = null,
) {
    val dndEnabled: Boolean get() = distractionShieldEnabled
}

/** User-tunable engine configuration. */
data class PomodoroConfig(
    val cadence: FocusCadence = FocusCadence.fromPreset(FocusCadencePreset.CLASSIC_25_5),
    val focusDimmingLevel: Int = 3,
    val distractionShieldEnabled: Boolean = true,
    val blockedAppPackages: List<String> = DEFAULT_BLOCKED_APP_PACKAGES,
    val allowlistedAppPackages: List<String> = emptyList(),
    val dailyGoalMinutes: Int = 120,
    val eyeRestPromptMessage: String = EyeRestPrompt.DEFAULT_MESSAGE,
) {
    fun normalized(): PomodoroConfig = copy(
        cadence = cadence.normalized(),
        focusDimmingLevel = focusDimmingLevel.coerceIn(DWP_DIMMING_MIN, DWP_DIMMING_MAX),
        blockedAppPackages = blockedAppPackages
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct(),
        allowlistedAppPackages = allowlistedAppPackages
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct(),
        dailyGoalMinutes = dailyGoalMinutes.coerceIn(1, 1440),
        eyeRestPromptMessage = eyeRestPromptMessage.trim().ifEmpty { EyeRestPrompt.DEFAULT_MESSAGE },
    )

    /** Blocklisted social/game apps that are not explicitly allowlisted. */
    fun effectiveBlockedPackages(): List<String> {
        val allow = allowlistedAppPackages.toSet()
        return blockedAppPackages.filter { it !in allow }.distinct().sorted()
    }

    companion object {
        val DEFAULT_BLOCKED_APP_PACKAGES: List<String> = listOf(
            "com.instagram.android",
            "com.zhiliaoapp.musically",
            "com.facebook.katana",
            "com.twitter.android",
            "com.reddit.frontpage",
            "com.snapchat.android",
            "com.discord",
            "com.pubg.imobile",
            "com.mojang.minecraftpe",
            "com.epicgames.fortnite",
        )
    }
}

// ── Analytics ───────────────────────────────────────────────────────────────

/** Per-tag focus totals. */
@Serializable
data class TagFocusStats(
    val focusMs: Long = 0L,
    val completedSessions: Int = 0,
    val interruptions: Int = 0,
) {
    val focusMinutes: Int get() = focusMinutesOf(focusMs)
}

/** One completed focus phase recorded for history / audit. */
@Serializable
data class CompletedFocusSession(
    val tag: FocusTag = FocusTag.CODING,
    val startedAtMs: Long = 0L,
    val completedAtMs: Long = 0L,
    val focusMs: Long = 0L,
    val extendedMs: Long = 0L,
) {
    val focusMinutes: Int get() = focusMinutesOf(focusMs)

    fun normalized(): CompletedFocusSession {
        val safeStart = startedAtMs.coerceAtLeast(0L)
        return copy(
            startedAtMs = safeStart,
            completedAtMs = completedAtMs.coerceAtLeast(safeStart),
            focusMs = focusMs.coerceAtLeast(0L),
            extendedMs = extendedMs.coerceAtLeast(0L),
        )
    }
}

/**
 * Durable focus analytics snapshot. Persisted via [DeepWorkPomodoroEngine.exportAnalyticsJson]
 * and [DeepWorkPomodoroEngine.importAnalyticsJson].
 */
@Serializable
data class FocusAnalytics(
    val totalFocusMs: Long = 0L,
    val completedFocusSessions: Int = 0,
    val interruptionCount: Int = 0,
    val interruptedFocusMs: Long = 0L,
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val lastFocusDayIndex: Long? = null,
    val todayDayIndex: Long? = null,
    val todayFocusMs: Long = 0L,
    val dailyGoalMinutes: Int = 120,
    val eyeRestPromptCount: Int = 0,
    val breaksCompleted: Int = 0,
    val tagStats: Map<String, TagFocusStats> = emptyMap(),
    val recentSessions: List<CompletedFocusSession> = emptyList(),
) {
    val totalFocusMinutes: Int get() = focusMinutesOf(totalFocusMs)
    val todayFocusMinutes: Int get() = focusMinutesOf(todayFocusMs)

    /** Daily goal progress in `0f..100f` (clamped once the goal is reached). */
    val dailyGoalProgressPercent: Float
        get() {
            val goalMs = dailyGoalMinutes.coerceAtLeast(1).toLong() * DWP_MINUTE_MS
            val ratio = todayFocusMs.coerceAtLeast(0L).toFloat() / goalMs.toFloat()
            return (ratio * 100f).coerceIn(0f, 100f)
        }

    /** Completed focus sessions per interruption; with zero interruptions this is the session count. */
    val focusVsInterruptionRatio: Float
        get() = if (interruptionCount <= 0) {
            completedFocusSessions.toFloat()
        } else {
            completedFocusSessions.toFloat() / interruptionCount.toFloat()
        }

    fun statsFor(tag: FocusTag): TagFocusStats = tagStats[tag.wire] ?: TagFocusStats()

    /** All four built-in tags, always present even with zero minutes. */
    val tagBreakdown: Map<FocusTag, TagFocusStats>
        get() = FocusTag.entries.associateWith { statsFor(it) }

    fun tagSharePercent(tag: FocusTag): Float {
        val total = totalFocusMs.coerceAtLeast(0L)
        if (total <= 0L) return 0f
        return (statsFor(tag).focusMs.toFloat() / total.toFloat() * 100f).coerceIn(0f, 100f)
    }
}

/** Observable state emitted by [DeepWorkPomodoroEngine]. */
data class PomodoroState(
    val phase: PomodoroPhase = PomodoroPhase.IDLE,
    val pausedFromPhase: PomodoroPhase? = null,
    val cadence: FocusCadence = FocusCadence.fromPreset(FocusCadencePreset.CLASSIC_25_5),
    val activeTag: FocusTag = FocusTag.CODING,
    val remainingMs: Long = FocusCadence.fromPreset(FocusCadencePreset.CLASSIC_25_5).focusMs,
    val totalPhaseMs: Long = FocusCadence.fromPreset(FocusCadencePreset.CLASSIC_25_5).focusMs,
    val extendedMs: Long = 0L,
    val completedFocusInCycle: Int = 0,
    val focusDimmingLevel: Int = 3,
    val distractionShieldEnabled: Boolean = false,
    val hiddenAppPackages: List<String> = emptyList(),
    val activeEyeRestPrompt: EyeRestPrompt? = null,
    val lastAbortReason: String? = null,
    val lastCompletedPhase: PomodoroPhase? = null,
    val phaseStartedAtMs: Long? = null,
    val lastAutomation: SpatialAutomationPlan? = null,
    val automationHistory: List<SpatialAutomationPlan> = emptyList(),
    val analytics: FocusAnalytics = FocusAnalytics(),
    val updatedAtMs: Long = 0L,
) {
    val isRunning: Boolean
        get() = phase == PomodoroPhase.FOCUS ||
            phase == PomodoroPhase.SHORT_BREAK ||
            phase == PomodoroPhase.LONG_BREAK

    val isPaused: Boolean get() = phase == PomodoroPhase.PAUSED

    val isActive: Boolean get() = isRunning || isPaused

    /** Phase actually being timed (unwraps PAUSED). */
    val underlyingPhase: PomodoroPhase
        get() = if (phase == PomodoroPhase.PAUSED) pausedFromPhase ?: PomodoroPhase.IDLE else phase

    val isFocusActive: Boolean get() = underlyingPhase == PomodoroPhase.FOCUS

    val isBreakActive: Boolean
        get() = underlyingPhase == PomodoroPhase.SHORT_BREAK || underlyingPhase == PomodoroPhase.LONG_BREAK

    val remainingSeconds: Int
        get() = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

    val totalSeconds: Int
        get() = (totalPhaseMs.coerceAtLeast(0L) / 1000L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

    val progressFraction: Float
        get() = if (totalPhaseMs <= 0L) {
            0f
        } else {
            ((totalPhaseMs - remainingMs).toFloat() / totalPhaseMs.toFloat()).coerceIn(0f, 1f)
        }

    val eyeRestPromptText: String? get() = activeEyeRestPrompt?.message
}

/** Result of a deterministic [DeepWorkPomodoroEngine.tick] call. */
data class PomodoroTickResult(
    val advancedMs: Long,
    val completedPhases: List<PomodoroPhase>,
    val state: PomodoroState,
) {
    val transitioned: Boolean get() = completedPhases.isNotEmpty()
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * Deep-Work Pomodoro timer with XR spatial automation, 20-20-20 eye-rest
 * prompts, distraction shield and durable analytics/streaks.
 *
 * All time advancement is explicit through [tick]; wall-clock time is only
 * used for timestamps and daily streak/goal buckets.
 */
class DeepWorkPomodoroEngine(
    initialConfig: PomodoroConfig = PomodoroConfig(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private var config: PomodoroConfig = initialConfig.normalized()
    private val listeners = mutableListOf<(SpatialAutomationPlan) -> Unit>()

    private val _state: MutableStateFlow<PomodoroState>

    /** Current observable Pomodoro state. */
    val state: StateFlow<PomodoroState>

    init {
        val now = clock()
        val cadence = config.cadence
        _state = MutableStateFlow(
            PomodoroState(
                phase = PomodoroPhase.IDLE,
                cadence = cadence,
                activeTag = FocusTag.CODING,
                remainingMs = cadence.focusMs,
                totalPhaseMs = cadence.focusMs,
                focusDimmingLevel = config.focusDimmingLevel,
                analytics = FocusAnalytics(
                    dailyGoalMinutes = config.dailyGoalMinutes,
                    todayDayIndex = epochDayIndex(now),
                ),
                updatedAtMs = now,
            ),
        )
        state = _state
    }

    val currentState: PomodoroState get() = _state.value

    // ── Listeners ────────────────────────────────────────────────────────────

    /**
     * Registers a listener invoked whenever a phase automation plan is emitted
     * (focus start/resume, break start/resume, completion/abort cleanup).
     * Returns a function that removes the listener.
     */
    fun addAutomationListener(listener: (SpatialAutomationPlan) -> Unit): () -> Unit =
        synchronized(lock) {
            listeners.add(listener)
            val remove: () -> Unit = {
                synchronized(lock) {
                    listeners.remove(listener)
                }
            }
            remove
        }

    // ── Session lifecycle ────────────────────────────────────────────────────

    /** Starts a fresh focus session from IDLE or COMPLETED. */
    fun start(tag: FocusTag = FocusTag.CODING): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(
            cadence = config.cadence,
            focusDimmingLevel = config.focusDimmingLevel,
            analytics = syncAnalyticsDay(current.analytics, now),
        )
        if (synced.phase != PomodoroPhase.IDLE && synced.phase != PomodoroPhase.COMPLETED) {
            _state.value = synced
            false
        } else {
            val reset = synced.copy(
                phase = PomodoroPhase.IDLE,
                pausedFromPhase = null,
                completedFocusInCycle = 0,
                extendedMs = 0L,
                lastAbortReason = null,
                lastCompletedPhase = null,
                updatedAtMs = now,
            )
            enterFocus(
                current = reset,
                nowMs = now,
                tag = tag,
                completedFocusInCycle = 0,
            )
            true
        }
    }

    /** Pauses the running focus/break phase. */
    fun pause(): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        if (!isRunningPhase(synced.phase)) {
            _state.value = synced
            false
        } else {
            _state.value = synced.copy(
                phase = PomodoroPhase.PAUSED,
                pausedFromPhase = synced.phase,
                updatedAtMs = now,
            )
            true
        }
    }

    /** Resumes a paused phase and reasserts its spatial automation plan. */
    fun resume(): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        val target = synced.pausedFromPhase
        if (synced.phase != PomodoroPhase.PAUSED || target == null || !isRunningPhase(target)) {
            _state.value = synced
            false
        } else {
            val resumed = synced.copy(
                phase = target,
                pausedFromPhase = null,
                updatedAtMs = now,
            )
            val plan = when (target) {
                PomodoroPhase.FOCUS -> {
                    val hidden = resumed.hiddenAppPackages.ifEmpty { config.effectiveBlockedPackages() }
                    focusPlan(hidden)
                }
                PomodoroPhase.SHORT_BREAK, PomodoroPhase.LONG_BREAK -> breakPlan(
                    phase = target,
                    restoredPackages = resumed.hiddenAppPackages,
                    prompt = resumed.activeEyeRestPrompt ?: defaultEyeRestPrompt(),
                )
                else -> null
            }
            if (plan == null) {
                _state.value = resumed
            } else {
                publishState(resumed, plan)
            }
            true
        }
    }

    /**
     * Skips the current phase without awarding focus credit. Skipping a focus
     * phase counts as an interruption; skipping a break does not.
     */
    fun skipPhase(): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        val underlying = underlyingPhaseOf(synced)
        if (underlying == null || !isRunningPhase(underlying)) {
            _state.value = synced
            false
        } else {
            when (underlying) {
                PomodoroPhase.FOCUS -> {
                    val elapsed = (synced.totalPhaseMs - synced.remainingMs).coerceAtLeast(0L)
                    val analytics = recordInterruption(synced.analytics, synced.activeTag, elapsed)
                    val base = synced.copy(
                        pausedFromPhase = null,
                        analytics = analytics,
                    )
                    enterBreak(
                        current = base,
                        nowMs = now,
                        phase = PomodoroPhase.SHORT_BREAK,
                        completedFocusInCycle = base.completedFocusInCycle,
                        restoredPackages = base.hiddenAppPackages,
                        lastCompletedPhase = null,
                        countEyeRest = true,
                    )
                }
                PomodoroPhase.SHORT_BREAK -> {
                    val base = synced.copy(pausedFromPhase = null)
                    enterFocus(
                        current = base,
                        nowMs = now,
                        tag = base.activeTag,
                        completedFocusInCycle = base.completedFocusInCycle,
                    )
                }
                PomodoroPhase.LONG_BREAK -> {
                    val base = synced.copy(
                        phase = PomodoroPhase.COMPLETED,
                        pausedFromPhase = null,
                        remainingMs = 0L,
                        totalPhaseMs = 0L,
                        extendedMs = 0L,
                        phaseStartedAtMs = null,
                        updatedAtMs = now,
                    )
                    publishState(base, cleanupPlan(PomodoroPhase.COMPLETED, synced.hiddenAppPackages))
                }
                else -> {
                    _state.value = synced
                }
            }
            true
        }
    }

    /** Extends the active focus phase by [minutes] (1..240). */
    fun extendFocus(minutes: Int): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        val underlying = underlyingPhaseOf(synced)
        if (minutes !in DWP_EXTEND_MIN_MINUTES..DWP_EXTEND_MAX_MINUTES || underlying != PomodoroPhase.FOCUS) {
            _state.value = synced
            false
        } else {
            val extraMs = minutes.toLong() * DWP_MINUTE_MS
            _state.value = synced.copy(
                remainingMs = synced.remainingMs + extraMs,
                totalPhaseMs = synced.totalPhaseMs + extraMs,
                extendedMs = synced.extendedMs + extraMs,
                updatedAtMs = now,
            )
            true
        }
    }

    /** Aborts the active session, records an interruption if in focus, and restores XR state. */
    fun abort(reason: String = "user_abort"): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        val underlying = underlyingPhaseOf(synced)
        if (underlying == null || !isRunningPhase(underlying)) {
            _state.value = synced
            false
        } else {
            val analytics = if (underlying == PomodoroPhase.FOCUS) {
                val elapsed = (synced.totalPhaseMs - synced.remainingMs).coerceAtLeast(0L)
                recordInterruption(synced.analytics, synced.activeTag, elapsed)
            } else {
                synced.analytics
            }
            val cleanReason = reason.trim().ifEmpty { "aborted" }
            val cadence = config.cadence
            val base = synced.copy(
                phase = PomodoroPhase.IDLE,
                pausedFromPhase = null,
                remainingMs = cadence.focusMs,
                totalPhaseMs = cadence.focusMs,
                extendedMs = 0L,
                completedFocusInCycle = 0,
                lastCompletedPhase = null,
                lastAbortReason = cleanReason,
                phaseStartedAtMs = null,
                analytics = analytics,
                updatedAtMs = now,
            )
            publishState(base, cleanupPlan(PomodoroPhase.IDLE, synced.hiddenAppPackages))
            true
        }
    }

    /**
     * Advances the timer deterministically by [elapsedMs]. Overflow is carried
     * across phase boundaries; a session stops at [PomodoroPhase.COMPLETED].
     */
    fun tick(elapsedMs: Long): PomodoroTickResult = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        if (elapsedMs <= 0L || !isRunningPhase(synced.phase)) {
            _state.value = synced
            return@synchronized PomodoroTickResult(
                advancedMs = 0L,
                completedPhases = emptyList(),
                state = synced,
            )
        }

        var budget = elapsedMs
        var advanced = 0L
        val completed = mutableListOf<PomodoroPhase>()
        var working = synced

        while (budget > 0L && isRunningPhase(working.phase)) {
            val phaseRemaining = working.remainingMs.coerceAtLeast(0L)
            if (budget >= phaseRemaining) {
                budget -= phaseRemaining
                advanced += phaseRemaining
                val finished = working.phase
                completed.add(finished)
                working = when (finished) {
                    PomodoroPhase.FOCUS -> completeFocus(working, now)
                    PomodoroPhase.SHORT_BREAK,
                    PomodoroPhase.LONG_BREAK,
                    -> completeBreak(working, now)
                    else -> working
                }
            } else {
                advanced += budget
                working = working.copy(
                    remainingMs = phaseRemaining - budget,
                    updatedAtMs = now,
                )
                budget = 0L
            }
        }
        _state.value = working
        PomodoroTickResult(
            advancedMs = advanced,
            completedPhases = completed,
            state = working,
        )
    }

    // ── Configuration ────────────────────────────────────────────────────────

    /** Applies a cadence (built-in or custom) while the engine is idle or completed. */
    fun setCadence(cadence: FocusCadence): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        if (synced.phase != PomodoroPhase.IDLE && synced.phase != PomodoroPhase.COMPLETED) {
            _state.value = synced
            false
        } else {
            val normalized = cadence.normalized()
            config = config.copy(cadence = normalized)
            _state.value = synced.copy(
                cadence = normalized,
                remainingMs = normalized.focusMs,
                totalPhaseMs = normalized.focusMs,
                extendedMs = 0L,
                updatedAtMs = now,
            )
            true
        }
    }

    /** Selects one of the built-in cadence presets while idle or completed. */
    fun selectPreset(preset: FocusCadencePreset): Boolean =
        setCadence(FocusCadence.fromPreset(preset))

    /** Updates the user's preferred electrochromic dimming level for focus (0..5). */
    fun setFocusDimmingLevel(level: Int): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        if (level !in DWP_DIMMING_MIN..DWP_DIMMING_MAX) {
            _state.value = synced
            false
        } else {
            config = config.copy(focusDimmingLevel = level)
            val updated = synced.copy(
                focusDimmingLevel = level,
                updatedAtMs = now,
            )
            if (underlyingPhaseOf(updated) == PomodoroPhase.FOCUS) {
                val hidden = updated.hiddenAppPackages.ifEmpty { config.effectiveBlockedPackages() }
                publishState(updated, focusPlan(hidden))
            } else {
                _state.value = updated
            }
            true
        }
    }

    /** Updates the daily focus goal in minutes (1..1440). */
    fun setDailyGoalMinutes(minutes: Int): Boolean = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = current.copy(analytics = syncAnalyticsDay(current.analytics, now))
        if (minutes !in 1..1440) {
            _state.value = synced
            false
        } else {
            config = config.copy(dailyGoalMinutes = minutes)
            _state.value = synced.copy(
                analytics = synced.analytics.copy(dailyGoalMinutes = minutes),
                updatedAtMs = now,
            )
            true
        }
    }

    // ── Persistence ──────────────────────────────────────────────────────────

    /** Serializes the analytics snapshot as pretty JSON. */
    fun exportAnalyticsJson(): String = synchronized(lock) {
        val now = clock()
        val current = _state.value
        val synced = syncAnalyticsDay(current.analytics, now)
        if (synced != current.analytics) {
            _state.value = current.copy(analytics = synced)
        }
        analyticsJson.encodeToString(synced)
    }

    /** Restores analytics from JSON, sanitizing out-of-range values. */
    fun importAnalyticsJson(raw: String): Boolean = synchronized(lock) {
        val parsed: FocusAnalytics? = if (raw.isBlank()) {
            null
        } else {
            try {
                analyticsJson.decodeFromString<FocusAnalytics>(raw)
            } catch (_: Exception) {
                null
            }
        }
        if (parsed == null) {
            false
        } else {
            val now = clock()
            val current = _state.value
            val sanitized = syncAnalyticsDay(parsed.sanitized(), now)
            _state.value = current.copy(
                analytics = sanitized,
                updatedAtMs = now,
            )
            true
        }
    }

    // ── Internal transitions ─────────────────────────────────────────────────

    private fun enterFocus(
        current: PomodoroState,
        nowMs: Long,
        tag: FocusTag,
        completedFocusInCycle: Int,
    ): PomodoroState {
        val duration = config.cadence.focusMs
        val plan = focusPlan(config.effectiveBlockedPackages())
        val base = current.copy(
            phase = PomodoroPhase.FOCUS,
            pausedFromPhase = null,
            cadence = config.cadence,
            activeTag = tag,
            remainingMs = duration,
            totalPhaseMs = duration,
            extendedMs = 0L,
            completedFocusInCycle = completedFocusInCycle,
            focusDimmingLevel = config.focusDimmingLevel,
            phaseStartedAtMs = nowMs,
            updatedAtMs = nowMs,
        )
        publishState(base, plan)
        return _state.value
    }

    private fun enterBreak(
        current: PomodoroState,
        nowMs: Long,
        phase: PomodoroPhase,
        completedFocusInCycle: Int,
        restoredPackages: List<String>,
        lastCompletedPhase: PomodoroPhase?,
        countEyeRest: Boolean,
    ): PomodoroState {
        val duration = config.cadence.durationMsFor(phase)
        val prompt = defaultEyeRestPrompt()
        val analytics = if (countEyeRest) {
            current.analytics.copy(eyeRestPromptCount = current.analytics.eyeRestPromptCount + 1)
        } else {
            current.analytics
        }
        val plan = breakPlan(
            phase = phase,
            restoredPackages = restoredPackages,
            prompt = prompt,
        )
        val base = current.copy(
            phase = phase,
            pausedFromPhase = null,
            cadence = config.cadence,
            remainingMs = duration,
            totalPhaseMs = duration,
            extendedMs = 0L,
            completedFocusInCycle = completedFocusInCycle,
            focusDimmingLevel = config.focusDimmingLevel,
            phaseStartedAtMs = nowMs,
            lastCompletedPhase = lastCompletedPhase ?: current.lastCompletedPhase,
            analytics = analytics,
            updatedAtMs = nowMs,
        )
        publishState(base, plan)
        return _state.value
    }

    private fun completeFocus(current: PomodoroState, nowMs: Long): PomodoroState {
        val focusMs = current.totalPhaseMs.coerceAtLeast(0L)
        val day = epochDayIndex(nowMs)
        val analytics = recordFocusCompletion(
            analytics = syncAnalyticsDay(current.analytics, nowMs),
            tag = current.activeTag,
            focusMs = focusMs,
            dayIndex = day,
            current = current,
            nowMs = nowMs,
        )
        val completed = current.completedFocusInCycle + 1
        val nextPhase = if (completed % current.cadence.longBreakEvery == 0) {
            PomodoroPhase.LONG_BREAK
        } else {
            PomodoroPhase.SHORT_BREAK
        }
        val base = current.copy(
            analytics = analytics,
            completedFocusInCycle = completed,
        )
        return enterBreak(
            current = base,
            nowMs = nowMs,
            phase = nextPhase,
            completedFocusInCycle = completed,
            restoredPackages = current.hiddenAppPackages,
            lastCompletedPhase = PomodoroPhase.FOCUS,
            countEyeRest = true,
        )
    }

    private fun completeBreak(current: PomodoroState, nowMs: Long): PomodoroState {
        val analytics = syncAnalyticsDay(current.analytics, nowMs).let {
            it.copy(breaksCompleted = it.breaksCompleted + 1)
        }
        return if (current.phase == PomodoroPhase.LONG_BREAK) {
            val base = current.copy(
                phase = PomodoroPhase.COMPLETED,
                pausedFromPhase = null,
                remainingMs = 0L,
                totalPhaseMs = 0L,
                extendedMs = 0L,
                phaseStartedAtMs = null,
                lastCompletedPhase = PomodoroPhase.LONG_BREAK,
                analytics = analytics,
                updatedAtMs = nowMs,
            )
            publishState(base, cleanupPlan(PomodoroPhase.COMPLETED, current.hiddenAppPackages))
            _state.value
        } else {
            val base = current.copy(
                lastCompletedPhase = PomodoroPhase.SHORT_BREAK,
                analytics = analytics,
                updatedAtMs = nowMs,
            )
            enterFocus(
                current = base,
                nowMs = nowMs,
                tag = base.activeTag,
                completedFocusInCycle = base.completedFocusInCycle,
            )
        }
    }

    // ── Automation plans ─────────────────────────────────────────────────────

    private fun focusPlan(hiddenPackages: List<String>): SpatialAutomationPlan {
        val cfg = config
        val shield = cfg.distractionShieldEnabled
        val hidden = if (shield) hiddenPackages else emptyList()
        return SpatialAutomationPlan(
            triggerPhase = PomodoroPhase.FOCUS,
            auraCommands = listOf(
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SetElectrochromicDimmingCommand(level = cfg.focusDimmingLevel),
            ),
            suggestedMode = AuraMode.FOCUS_POD,
            dimmingLevel = cfg.focusDimmingLevel,
            distractionShieldEnabled = shield,
            hiddenAppPackages = hidden,
            restoredAppPackages = emptyList(),
            eyeRestPrompt = null,
        )
    }

    private fun breakPlan(
        phase: PomodoroPhase,
        restoredPackages: List<String>,
        prompt: EyeRestPrompt,
    ): SpatialAutomationPlan = SpatialAutomationPlan(
        triggerPhase = phase,
        auraCommands = listOf(SetElectrochromicDimmingCommand(level = 0)),
        suggestedMode = null,
        dimmingLevel = 0,
        distractionShieldEnabled = false,
        hiddenAppPackages = emptyList(),
        restoredAppPackages = restoredPackages,
        eyeRestPrompt = prompt,
    )

    private fun cleanupPlan(
        triggerPhase: PomodoroPhase,
        restoredPackages: List<String>,
    ): SpatialAutomationPlan = SpatialAutomationPlan(
        triggerPhase = triggerPhase,
        auraCommands = listOf(SetElectrochromicDimmingCommand(level = 0)),
        suggestedMode = null,
        dimmingLevel = 0,
        distractionShieldEnabled = false,
        hiddenAppPackages = emptyList(),
        restoredAppPackages = restoredPackages,
        eyeRestPrompt = null,
    )

    private fun defaultEyeRestPrompt(): EyeRestPrompt = EyeRestPrompt(
        message = config.eyeRestPromptMessage,
        distanceFeet = 20,
        durationSeconds = 20,
    )

    private fun publishState(next: PomodoroState, plan: SpatialAutomationPlan?) {
        val updated = if (plan == null) {
            next
        } else {
            next.copy(
                lastAutomation = plan,
                automationHistory = (next.automationHistory + plan).takeLast(DWP_MAX_AUTOMATION_HISTORY),
                distractionShieldEnabled = plan.distractionShieldEnabled,
                hiddenAppPackages = plan.hiddenAppPackages,
                activeEyeRestPrompt = plan.eyeRestPrompt,
            )
        }
        _state.value = updated
        if (plan != null) {
            val snapshot = listeners.toList()
            for (listener in snapshot) {
                try {
                    listener(plan)
                } catch (_: Exception) {
                    // A misbehaving host listener must never break timer state.
                }
            }
        }
    }

    // ── Analytics helpers ────────────────────────────────────────────────────

    private fun recordFocusCompletion(
        analytics: FocusAnalytics,
        tag: FocusTag,
        focusMs: Long,
        dayIndex: Long,
        current: PomodoroState,
        nowMs: Long,
    ): FocusAnalytics {
        val previousDay = analytics.lastFocusDayIndex
        val newStreak = when {
            previousDay == dayIndex -> analytics.currentStreakDays
            previousDay != null && dayIndex - previousDay == 1L -> analytics.currentStreakDays + 1
            else -> 1
        }
        val stats = analytics.statsFor(tag)
        val updatedStats = stats.copy(
            focusMs = stats.focusMs + focusMs,
            completedSessions = stats.completedSessions + 1,
        )
        val baseToday = if (analytics.todayDayIndex == dayIndex) analytics.todayFocusMs else 0L
        val session = CompletedFocusSession(
            tag = tag,
            startedAtMs = current.phaseStartedAtMs ?: (nowMs - focusMs).coerceAtLeast(0L),
            completedAtMs = nowMs,
            focusMs = focusMs,
            extendedMs = current.extendedMs,
        ).normalized()
        return analytics.copy(
            totalFocusMs = analytics.totalFocusMs + focusMs,
            completedFocusSessions = analytics.completedFocusSessions + 1,
            currentStreakDays = newStreak,
            longestStreakDays = max(analytics.longestStreakDays, newStreak),
            lastFocusDayIndex = dayIndex,
            todayDayIndex = dayIndex,
            todayFocusMs = baseToday + focusMs,
            tagStats = analytics.tagStats + (tag.wire to updatedStats),
            recentSessions = (analytics.recentSessions + session).takeLast(DWP_MAX_RECENT_SESSIONS),
        )
    }

    private fun recordInterruption(
        analytics: FocusAnalytics,
        tag: FocusTag,
        interruptedMs: Long,
    ): FocusAnalytics {
        val stats = analytics.statsFor(tag)
        val updatedStats = stats.copy(interruptions = stats.interruptions + 1)
        return analytics.copy(
            interruptionCount = analytics.interruptionCount + 1,
            interruptedFocusMs = analytics.interruptedFocusMs + interruptedMs.coerceAtLeast(0L),
            tagStats = analytics.tagStats + (tag.wire to updatedStats),
        )
    }

    private fun syncAnalyticsDay(analytics: FocusAnalytics, nowMs: Long): FocusAnalytics {
        val today = epochDayIndex(nowMs)
        var updated = analytics
        if (updated.todayDayIndex != today) {
            updated = updated.copy(
                todayDayIndex = today,
                todayFocusMs = 0L,
            )
        }
        val lastDay = updated.lastFocusDayIndex
        if (lastDay != null && today - lastDay > 1L && updated.currentStreakDays > 0) {
            updated = updated.copy(currentStreakDays = 0)
        }
        return updated
    }

    private fun underlyingPhaseOf(state: PomodoroState): PomodoroPhase? =
        if (state.phase == PomodoroPhase.PAUSED) state.pausedFromPhase else state.phase

    private fun isRunningPhase(phase: PomodoroPhase): Boolean =
        phase == PomodoroPhase.FOCUS ||
            phase == PomodoroPhase.SHORT_BREAK ||
            phase == PomodoroPhase.LONG_BREAK

    companion object {
        private val analyticsJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            isLenient = true
            coerceInputValues = true
            prettyPrint = true
        }
    }
}

// ── File-private helpers ────────────────────────────────────────────────────

private const val DWP_MINUTE_MS: Long = 60_000L
private const val DWP_DAY_MS: Long = 86_400_000L
private const val DWP_MAX_RECENT_SESSIONS: Int = 50
private const val DWP_MAX_AUTOMATION_HISTORY: Int = 20
private const val DWP_DIMMING_MIN: Int = 0
private const val DWP_DIMMING_MAX: Int = 5
private const val DWP_EXTEND_MIN_MINUTES: Int = 1
private const val DWP_EXTEND_MAX_MINUTES: Int = 240

private fun epochDayIndex(ms: Long): Long = Math.floorDiv(ms, DWP_DAY_MS)

private fun focusMinutesOf(ms: Long): Int =
    (ms.coerceAtLeast(0L) / DWP_MINUTE_MS)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()

private fun TagFocusStats.sanitized(): TagFocusStats = copy(
    focusMs = focusMs.coerceAtLeast(0L),
    completedSessions = completedSessions.coerceAtLeast(0),
    interruptions = interruptions.coerceAtLeast(0),
)

private fun FocusAnalytics.sanitized(): FocusAnalytics {
    val cleanCurrentStreak = currentStreakDays.coerceAtLeast(0)
    return copy(
        totalFocusMs = totalFocusMs.coerceAtLeast(0L),
        completedFocusSessions = completedFocusSessions.coerceAtLeast(0),
        interruptionCount = interruptionCount.coerceAtLeast(0),
        interruptedFocusMs = interruptedFocusMs.coerceAtLeast(0L),
        currentStreakDays = cleanCurrentStreak,
        longestStreakDays = max(longestStreakDays.coerceAtLeast(0), cleanCurrentStreak),
        todayFocusMs = todayFocusMs.coerceAtLeast(0L),
        dailyGoalMinutes = dailyGoalMinutes.coerceIn(1, 1440),
        eyeRestPromptCount = eyeRestPromptCount.coerceAtLeast(0),
        breaksCompleted = breaksCompleted.coerceAtLeast(0),
        tagStats = tagStats.entries.mapNotNull { entry ->
            val tag = FocusTag.fromWire(entry.key) ?: return@mapNotNull null
            tag.wire to entry.value.sanitized()
        }.toMap(),
        recentSessions = recentSessions
            .filter { it.focusMs >= 0L && it.completedAtMs >= it.startedAtMs }
            .takeLast(DWP_MAX_RECENT_SESSIONS)
            .map { it.normalized() },
    )
}
