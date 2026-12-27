package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Playtime sources ────────────────────────────────────────────────────────

/** Every Aura gaming source whose sessions are aggregated by [GamingPlaytimeTracker]. */
enum class GamingSource(val wire: String, val label: String) {
    ANDROID_NATIVE("android_native", "Android Native"),
    BLOOD_XR("blood_xr", "Blood XR"),
    MOONLIGHT_PC("moonlight_pc", "Moonlight PC"),
    CLOUD_GAMING("cloud_gaming", "Cloud Gaming"),
    USB_C_DP_IN("usb_c_dp_in", "USB-C DP-In"),
    RETRO_CRT("retro_crt", "Retro CRT"),
    ;

    companion object {
        fun fromWire(raw: String?): GamingSource? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

// ── Completed session record ────────────────────────────────────────────────

/**
 * One completed gaming session, persisted in JSON archives and used for all
 * aggregates and achievements.
 *
 * [activeDurationMs] excludes paused/AFK breaks while [endedAtMs] is the wall
 * clock end of the session.
 */
@Serializable
data class PlaySessionRecord(
    val sessionId: String,
    val gameId: String,
    val title: String = "",
    val source: GamingSource = GamingSource.ANDROID_NATIVE,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val activeDurationMs: Long = 0L,
    val avgFps: Float = 0f,
    val p99FrameMs: Float = 0f,
    val avgDimmingLevel: Int = 0,
    val batteryDeltaPct: Int = 0,
) {
    val activeMinutes: Long get() = activeDurationMs / 60_000L

    val wallDurationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)

    /** Clamps every numeric field into its supported range and trims ids. */
    fun normalized(): PlaySessionRecord {
        val safeEnd = endedAtMs.coerceAtLeast(startedAtMs)
        val wallMs = (safeEnd - startedAtMs).coerceAtLeast(0L)
        val cleanGameId = gameId.trim()
        return copy(
            sessionId = sessionId.trim(),
            gameId = cleanGameId,
            title = title.trim().ifEmpty { cleanGameId },
            startedAtMs = startedAtMs,
            endedAtMs = safeEnd,
            activeDurationMs = activeDurationMs.coerceIn(0L, wallMs),
            avgFps = avgFps.sanitizePlaytimeFloat(0f, 0f, PT_MAX_FPS.toFloat()),
            p99FrameMs = p99FrameMs.sanitizePlaytimeFloat(0f, 0f, PT_MAX_FRAME_MS),
            avgDimmingLevel = avgDimmingLevel.coerceIn(0, PT_MAX_DIMMING_LEVEL),
            batteryDeltaPct = batteryDeltaPct.coerceIn(-100, 100),
        )
    }
}

// ── Live session + aggregates ───────────────────────────────────────────────

/** Snapshot of the currently running (possibly paused) game session. */
data class ActivePlaySession(
    val sessionId: String,
    val gameId: String,
    val title: String,
    val source: GamingSource,
    val startedAtMs: Long,
    val activeDurationMs: Long = 0L,
    val paused: Boolean = false,
    val pausedAtMs: Long? = null,
    val pauseCount: Int = 0,
    val avgFps: Float = 0f,
    val p99FrameMs: Float = 0f,
    val avgDimmingLevel: Int = 0,
    val batteryStartPct: Int? = null,
    val frameSampleCount: Int = 0,
    val remindersFired: Int = 0,
    val nextBreakReminderAtMs: Long? = null,
) {
    val isRunning: Boolean get() = !paused

    val activeMinutes: Long get() = activeDurationMs / 60_000L
}

/** Global or per-game rollup of [PlaySessionRecord] history. */
data class PlaytimeAggregate(
    val gameId: String? = null,
    val title: String = "All Games",
    val totalActiveMs: Long = 0L,
    val sessionCount: Int = 0,
    val longestSessionMs: Long = 0L,
    val currentDailyStreak: Int = 0,
    val longestDailyStreak: Int = 0,
    val currentWeeklyStreak: Int = 0,
    val longestWeeklyStreak: Int = 0,
    val favoriteSource: GamingSource? = null,
    val averageFps: Float = 0f,
    val averageP99FrameMs: Float = 0f,
    val averageDimmingLevel: Float = 0f,
    val totalBatteryDeltaPct: Int = 0,
    val firstPlayedAtMs: Long? = null,
    val lastPlayedAtMs: Long? = null,
) {
    val totalActiveMinutes: Long get() = totalActiveMs / 60_000L

    val totalActiveHours: Float get() = totalActiveMs / 3_600_000f

    val hasPlaytime: Boolean get() = sessionCount > 0
}

// ── Spatial achievements ────────────────────────────────────────────────────

/**
 * A Blood Aura gaming milestone with monotonic incremental progress in
 * `0..target`. Built-in milestones are returned by
 * [SpatialAchievement.builtInAchievements].
 */
@Serializable
data class SpatialAchievement(
    val id: String,
    val title: String,
    val description: String,
    val target: Int,
    val unit: String = "",
    val progress: Int = 0,
    val unlocked: Boolean = false,
    val unlockedAtMs: Long? = null,
) {
    fun normalized(): SpatialAchievement {
        val cleanTarget = target.coerceAtLeast(1)
        val cleanProgress = progress.coerceIn(0, cleanTarget)
        val isUnlocked = unlocked || cleanProgress >= cleanTarget
        return copy(
            id = id.trim(),
            title = title.trim(),
            description = description.trim(),
            target = cleanTarget,
            progress = if (isUnlocked) cleanTarget else cleanProgress,
            unlocked = isUnlocked,
            unlockedAtMs = if (isUnlocked) unlockedAtMs else null,
        )
    }

    val progressFraction: Float
        get() {
            val cleanTarget = target.coerceAtLeast(1)
            return progress.coerceIn(0, cleanTarget).toFloat() / cleanTarget.toFloat()
        }

    companion object {
        const val ID_120HZ_PURIST = "120hz_purist"
        const val ID_IMAX_MARATHON = "imax_marathon"
        const val ID_ZERO_HANDS_VOICE_MASTER = "zero_hands_voice_master"
        const val ID_RETRO_CRT_CONNOISSEUR = "retro_crt_connoisseur"
        const val ID_SIM_PIT_ACE = "sim_pit_ace"
        const val ID_COUCH_COOP_HOST = "couch_coop_host"
        const val ID_BLOOD_XR_EXPLORER = "blood_xr_explorer"
        const val ID_NIGHT_OWL_DIMMING_5 = "night_owl_dimming_5"
        const val ID_CLOUD_NOMAD = "cloud_nomad"
        const val ID_WEEKLY_WARRIOR = "weekly_warrior"
        const val ID_DAILY_DEVOTION = "daily_devotion"
        const val ID_BLOOD_AURA_CENTURY = "blood_aura_century"

        /** The 12 built-in Blood Aura spatial gaming achievements (fresh copies). */
        fun builtInAchievements(): List<SpatialAchievement> = listOf(
            SpatialAchievement(
                id = ID_120HZ_PURIST,
                title = "120Hz Purist",
                description = "Play 120 minutes at 120 FPS or higher.",
                target = 120,
                unit = "min",
            ),
            SpatialAchievement(
                id = ID_IMAX_MARATHON,
                title = "IMAX Marathon",
                description = "Finish a single uninterrupted three-hour session.",
                target = 180,
                unit = "min",
            ),
            SpatialAchievement(
                id = ID_ZERO_HANDS_VOICE_MASTER,
                title = "Zero-Hands Voice Master",
                description = "Complete 25 hands-free tracked gaming sessions.",
                target = 25,
                unit = "sessions",
            ),
            SpatialAchievement(
                id = ID_RETRO_CRT_CONNOISSEUR,
                title = "Retro CRT Connoisseur",
                description = "Spend 60 minutes playing on a Retro CRT source.",
                target = 60,
                unit = "min",
            ),
            SpatialAchievement(
                id = ID_SIM_PIT_ACE,
                title = "Sim Pit Ace",
                description = "Complete 10 USB-C DP-In sim sessions.",
                target = 10,
                unit = "sessions",
            ),
            SpatialAchievement(
                id = ID_COUCH_COOP_HOST,
                title = "Couch Co-Op Host",
                description = "Host 5 Android Native couch sessions.",
                target = 5,
                unit = "sessions",
            ),
            SpatialAchievement(
                id = ID_BLOOD_XR_EXPLORER,
                title = "Blood XR Explorer",
                description = "Explore Blood XR worlds for 120 minutes.",
                target = 120,
                unit = "min",
            ),
            SpatialAchievement(
                id = ID_NIGHT_OWL_DIMMING_5,
                title = "Night Owl Dimming-5",
                description = "Play 30 late-night minutes with dimming level 5+.",
                target = 30,
                unit = "min",
            ),
            SpatialAchievement(
                id = ID_CLOUD_NOMAD,
                title = "Cloud Nomad",
                description = "Stream 90 minutes across Cloud Gaming and Moonlight PC.",
                target = 90,
                unit = "min",
            ),
            SpatialAchievement(
                id = ID_WEEKLY_WARRIOR,
                title = "Weekly Warrior",
                description = "Maintain a four-week play streak.",
                target = 4,
                unit = "weeks",
            ),
            SpatialAchievement(
                id = ID_DAILY_DEVOTION,
                title = "Daily Devotion",
                description = "Maintain a seven-day play streak.",
                target = 7,
                unit = "days",
            ),
            SpatialAchievement(
                id = ID_BLOOD_AURA_CENTURY,
                title = "Blood Aura Century",
                description = "Log 100 total hours of gaming across every source.",
                target = 6000,
                unit = "min",
            ),
        )
    }
}

/** Toast payload emitted when a spatial achievement crosses its target. */
data class AchievementUnlockedEvent(
    val achievementId: String,
    val title: String,
    val description: String,
    val unlockedAtMs: Long,
    val progress: Int,
    val target: Int,
)

/** Healthy-gaming break alert emitted after sustained active play. */
data class BreakReminderEvent(
    val sessionId: String,
    val gameId: String,
    val title: String,
    val intervalMinutes: Int,
    val activeDurationMs: Long,
    val recommendedBreakMinutes: Int,
    val atMs: Long,
)

/** Observable snapshot of all playtime, analytics, achievement and break state. */
data class PlaytimeTrackerState(
    val sessions: List<PlaySessionRecord> = emptyList(),
    val activeSession: ActivePlaySession? = null,
    val global: PlaytimeAggregate = PlaytimeAggregate(),
    val perGame: Map<String, PlaytimeAggregate> = emptyMap(),
    val leaderboard: List<PlaytimeAggregate> = emptyList(),
    val achievements: List<SpatialAchievement> = SpatialAchievement.builtInAchievements(),
    val unlockedAchievementCount: Int = 0,
    val breakReminderIntervalMinutes: Int = GamingPlaytimeTracker.DEFAULT_BREAK_REMINDER_MINUTES,
    val breakReminderEnabled: Boolean = true,
    val breakReminderDue: Boolean = false,
    val lastBreakReminderAtMs: Long? = null,
    val lastBreakReminderDismissedAtMs: Long? = null,
) {
    val unlockedAchievements: List<SpatialAchievement>
        get() = achievements.filter { it.unlocked }

    val totalPlaytimeMs: Long get() = global.totalActiveMs

    val longestSessionMs: Long get() = global.longestSessionMs

    val activePlaytimeMs: Long get() = activeSession?.activeDurationMs ?: 0L

    fun achievement(id: String): SpatialAchievement? = achievements.firstOrNull { it.id == id }
}

// ── JSON archive ────────────────────────────────────────────────────────────

/** Full JSON export/import document for the playtime tracker. */
@Serializable
data class PlaytimeArchive(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtMs: Long = 0L,
    val sessions: List<PlaySessionRecord> = emptyList(),
    val achievements: List<SpatialAchievement> = emptyList(),
    val breakReminderIntervalMinutes: Int = GamingPlaytimeTracker.DEFAULT_BREAK_REMINDER_MINUTES,
    val breakReminderEnabled: Boolean = true,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

// ── Tracker ─────────────────────────────────────────────────────────────────

/**
 * Cross-platform playtime, session analytics and spatial achievement tracker.
 *
 * Tracks live sessions with pause/resume (AFK breaks do not inflate active
 * playtime), aggregates per-game and global statistics, updates the 12 built-in
 * [SpatialAchievement] milestones, emits unlock and break-reminder events, and
 * supports full JSON archive export/import.
 */
class GamingPlaytimeTracker(
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialSessions: List<PlaySessionRecord> = emptyList(),
    initialBreakReminderMinutes: Int = DEFAULT_BREAK_REMINDER_MINUTES,
    initialBreakReminderEnabled: Boolean = true,
    private val sessionIdPrefix: String = "session",
) {
    private val lock = Any()
    private val _state = MutableStateFlow(PlaytimeTrackerState())
    val state: StateFlow<PlaytimeTrackerState> = _state
    val current: PlaytimeTrackerState get() = _state.value

    private val _achievementEvents = MutableSharedFlow<AchievementUnlockedEvent>(extraBufferCapacity = 64)
    val achievementEvents: SharedFlow<AchievementUnlockedEvent> = _achievementEvents

    private val _breakReminderEvents = MutableSharedFlow<BreakReminderEvent>(extraBufferCapacity = 16)
    val breakReminderEvents: SharedFlow<BreakReminderEvent> = _breakReminderEvents

    private val sessionOrder = compareBy<PlaySessionRecord>({ it.startedAtMs }, { it.endedAtMs }, { it.sessionId })

    private var sessions: List<PlaySessionRecord> =
        initialSessions.mapNotNull { sanitizeSessionRecord(it) }.sortedWith(sessionOrder)
    private var activeInternal: ActiveSessionInternal? = null
    private var achievements: List<SpatialAchievement> = SpatialAchievement.builtInAchievements()
    private var breakReminderIntervalMinutes: Int = normalizeBreakInterval(initialBreakReminderMinutes)
    private var breakReminderEnabled: Boolean = initialBreakReminderEnabled
    private var breakReminderDue: Boolean = false
    private var lastBreakReminderAtMs: Long? = null
    private var lastBreakReminderDismissedAtMs: Long? = null
    private var sessionSequence: Long = 0L

    init {
        synchronized(lock) {
            val now = clock()
            recomputeAchievements(nowMs = now, emitEvents = false, seeds = achievements)
            _state.value = buildStateLocked(now)
        }
    }

    // ── Live session lifecycle ──────────────────────────────────────────────

    /**
     * Starts tracking a live session. Returns `null` when [gameId] is blank or
     * another session is already active.
     */
    fun startSession(
        gameId: String,
        title: String = gameId,
        source: GamingSource = GamingSource.ANDROID_NATIVE,
        startedAtMs: Long = clock(),
        batteryPercent: Int? = null,
        sessionId: String? = null,
    ): ActivePlaySession? {
        return synchronized(lock) {
            if (activeInternal != null) return@synchronized null
            val cleanGameId = gameId.trim()
            if (cleanGameId.isEmpty()) return@synchronized null
            val id = allocateSessionIdLocked(sessionId, startedAtMs)
            val active = ActiveSessionInternal(
                sessionId = id,
                gameId = cleanGameId,
                title = title.trim().ifEmpty { cleanGameId },
                source = source,
                startedAtMs = startedAtMs,
                batteryStartPct = batteryPercent?.coerceIn(0, 100),
                segmentStartedAtMs = startedAtMs,
            )
            activeInternal = active
            breakReminderDue = false
            lastBreakReminderAtMs = null
            _state.value = buildStateLocked(startedAtMs)
            _state.value.activeSession
        }
    }

    /** Pauses the active session, excluding subsequent AFK time from playtime. */
    fun pauseSession(atMs: Long = clock()): Boolean {
        var reminder: BreakReminderEvent? = null
        val paused = synchronized(lock) {
            val active = activeInternal
            if (active == null || active.paused) {
                false
            } else {
                reminder = checkBreakReminderLocked(active, atMs)
                val segmentStart = active.segmentStartedAtMs
                if (segmentStart != null) {
                    active.accumulatedMs += (atMs - segmentStart).coerceAtLeast(0L)
                }
                active.segmentStartedAtMs = null
                active.paused = true
                active.pausedAtMs = atMs
                active.pauseCount += 1
                _state.value = buildStateLocked(atMs)
                true
            }
        }
        reminder?.let { _breakReminderEvents.tryEmit(it) }
        return paused
    }

    /** Resumes a paused session; paused wall time is never counted as playtime. */
    fun resumeSession(atMs: Long = clock()): Boolean {
        return synchronized(lock) {
            val active = activeInternal
            if (active == null || !active.paused) {
                false
            } else {
                val resumeAt = maxOf(atMs, active.pausedAtMs ?: atMs)
                active.segmentStartedAtMs = resumeAt
                active.paused = false
                active.pausedAtMs = null
                _state.value = buildStateLocked(resumeAt)
                true
            }
        }
    }

    /**
     * Records a presented frame sample on the active session. Ignored while
     * paused. Returns the refreshed active session snapshot, or `null` if no
     * session is active.
     */
    fun recordFrame(
        fps: Int,
        frametimeMs: Float = if (fps > 0) 1_000f / fps else 0f,
        dimmingLevel: Int? = null,
        atMs: Long = clock(),
    ): ActivePlaySession? {
        var reminder: BreakReminderEvent? = null
        val snapshot = synchronized(lock) {
            val active = activeInternal
            if (active == null) {
                null
            } else if (active.paused) {
                active.toPublicSnapshot(atMs, breakReminderIntervalMinutes)
            } else {
                val cleanFps = fps.coerceIn(0, PT_MAX_FPS)
                val cleanFrame = if (frametimeMs.isFinite() && frametimeMs >= 0f) {
                    frametimeMs.coerceIn(0f, PT_MAX_FRAME_MS)
                } else if (cleanFps > 0) {
                    1_000f / cleanFps
                } else {
                    0f
                }
                active.fpsSum += cleanFps.toDouble()
                active.fpsCount += 1
                active.frameSamplesMs.add(cleanFrame)
                if (active.frameSamplesMs.size > PT_MAX_LIVE_FRAME_SAMPLES) {
                    active.frameSamplesMs.removeAt(0)
                }
                if (dimmingLevel != null) {
                    active.dimmingSum += dimmingLevel.coerceIn(0, PT_MAX_DIMMING_LEVEL).toDouble()
                    active.dimmingCount += 1
                }
                reminder = checkBreakReminderLocked(active, atMs)
                _state.value = buildStateLocked(atMs)
                _state.value.activeSession
            }
        }
        reminder?.let { _breakReminderEvents.tryEmit(it) }
        return snapshot
    }

    /** Advances the live clock (for tickers) and checks break reminders. */
    fun tick(nowMs: Long = clock()): PlaytimeTrackerState {
        var reminder: BreakReminderEvent? = null
        val next = synchronized(lock) {
            val active = activeInternal
            if (active != null && !active.paused) {
                reminder = checkBreakReminderLocked(active, nowMs)
            }
            _state.value = buildStateLocked(nowMs)
            _state.value
        }
        reminder?.let { _breakReminderEvents.tryEmit(it) }
        return next
    }

    /**
     * Completes and archives the active session. Paused wall time is dropped;
     * [batteryEndPercent] is compared against the start battery to compute
     * [PlaySessionRecord.batteryDeltaPct] (`end - start`, negative = drained).
     */
    fun finishSession(
        endedAtMs: Long = clock(),
        batteryEndPercent: Int? = null,
    ): PlaySessionRecord? {
        var unlockEvents: List<AchievementUnlockedEvent> = emptyList()
        val record = synchronized(lock) {
            val active = activeInternal
            if (active == null) {
                null
            } else {
                val endMs = maxOf(endedAtMs, active.startedAtMs)
                val segmentStart = active.segmentStartedAtMs
                if (segmentStart != null) {
                    active.accumulatedMs += (endMs - segmentStart).coerceAtLeast(0L)
                }
                val wallMs = (endMs - active.startedAtMs).coerceAtLeast(0L)
                val activeMs = active.accumulatedMs.coerceIn(0L, wallMs)
                val startBattery = active.batteryStartPct
                val endBattery = batteryEndPercent?.coerceIn(0, 100)
                val delta = if (startBattery != null && endBattery != null) {
                    (endBattery - startBattery).coerceIn(-100, 100)
                } else {
                    0
                }
                val finished = PlaySessionRecord(
                    sessionId = active.sessionId,
                    gameId = active.gameId,
                    title = active.title,
                    source = active.source,
                    startedAtMs = active.startedAtMs,
                    endedAtMs = endMs,
                    activeDurationMs = activeMs,
                    avgFps = active.averageFps(),
                    p99FrameMs = active.p99FrameMs(),
                    avgDimmingLevel = active.averageDimming(),
                    batteryDeltaPct = delta,
                ).normalized()
                sessions = (sessions + finished).sortedWith(sessionOrder)
                activeInternal = null
                breakReminderDue = false
                unlockEvents = recomputeAchievements(
                    nowMs = endMs,
                    emitEvents = true,
                    seeds = achievements,
                )
                _state.value = buildStateLocked(endMs)
                finished
            }
        }
        unlockEvents.forEach { _achievementEvents.tryEmit(it) }
        return record
    }

    /** Drops the active session without creating a record. */
    fun discardActiveSession(): Boolean {
        return synchronized(lock) {
            if (activeInternal == null) {
                false
            } else {
                activeInternal = null
                breakReminderDue = false
                _state.value = buildStateLocked(clock())
                true
            }
        }
    }

    // ── Healthy break reminders ─────────────────────────────────────────────

    /**
     * Configures the break alert interval. Only 45 / 60 / 90 minutes are
     * accepted; unsupported values are ignored and return `false`.
     */
    fun setBreakReminderInterval(minutes: Int): Boolean {
        if (minutes !in ALLOWED_BREAK_INTERVALS) return false
        var reminder: BreakReminderEvent? = null
        val now = clock()
        val applied = synchronized(lock) {
            breakReminderIntervalMinutes = minutes
            val active = activeInternal
            if (active != null && !active.paused) {
                reminder = checkBreakReminderLocked(active, now)
            }
            _state.value = buildStateLocked(now)
            true
        }
        reminder?.let { _breakReminderEvents.tryEmit(it) }
        return applied
    }

    /** Alias matching the configuration noun used by settings UIs. */
    fun setBreakReminderIntervalMinutes(minutes: Int): Boolean = setBreakReminderInterval(minutes)

    fun setBreakReminderEnabled(enabled: Boolean): PlaytimeTrackerState {
        var reminder: BreakReminderEvent? = null
        val now = clock()
        val next = synchronized(lock) {
            breakReminderEnabled = enabled
            val active = activeInternal
            if (!enabled) {
                breakReminderDue = false
            } else if (active != null && !active.paused) {
                reminder = checkBreakReminderLocked(active, now)
            }
            _state.value = buildStateLocked(now)
            _state.value
        }
        reminder?.let { _breakReminderEvents.tryEmit(it) }
        return next
    }

    /** Acknowledges the pending break toast. */
    fun dismissBreakReminder(atMs: Long = clock()): PlaytimeTrackerState {
        return synchronized(lock) {
            if (breakReminderDue) {
                breakReminderDue = false
                lastBreakReminderDismissedAtMs = atMs
            }
            _state.value = buildStateLocked(atMs)
            _state.value
        }
    }

    /** Alias for [dismissBreakReminder]. */
    fun acknowledgeBreakReminder(atMs: Long = clock()): PlaytimeTrackerState =
        dismissBreakReminder(atMs)

    // ── Archive export / import ─────────────────────────────────────────────

    /** Serializes sessions, achievements and break settings to a JSON archive. */
    fun exportArchive(prettyPrint: Boolean = true): String = synchronized(lock) {
        val archive = PlaytimeArchive(
            schemaVersion = PlaytimeArchive.CURRENT_SCHEMA_VERSION,
            exportedAtMs = clock(),
            sessions = sessions.sortedWith(sessionOrder),
            achievements = achievements,
            breakReminderIntervalMinutes = breakReminderIntervalMinutes,
            breakReminderEnabled = breakReminderEnabled,
        )
        val codec = if (prettyPrint) prettyArchiveJson else compactArchiveJson
        codec.encodeToString(PlaytimeArchive.serializer(), archive)
    }

    /**
     * Imports an archive. By default the existing history is replaced and any
     * active session is discarded; pass [merge] = true to keep existing
     * sessions/achievements and upsert imported records by [PlaySessionRecord.sessionId].
     * Returns `null` for malformed JSON, unsupported schema versions or empty input.
     */
    fun importArchive(
        json: String,
        merge: Boolean = false,
        atMs: Long = clock(),
    ): PlaytimeTrackerState? {
        if (json.isBlank()) return null
        val archive = runCatching {
            archiveJson.decodeFromString(PlaytimeArchive.serializer(), json)
        }.getOrNull() ?: return null
        if (archive.schemaVersion <= 0 || archive.schemaVersion > PlaytimeArchive.CURRENT_SCHEMA_VERSION) {
            return null
        }
        return synchronized(lock) {
            val imported = archive.sessions.mapNotNull { sanitizeSessionRecord(it) }.sortedWith(sessionOrder)
            val importedAchievements = archive.achievements
                .map { it.normalized() }
                .filter { it.id.isNotEmpty() }
                .associateBy { it.id }

            val seeds: List<SpatialAchievement>
            if (merge) {
                val importedIds = imported.mapTo(HashSet()) { it.sessionId }
                val retained = sessions.filter { it.sessionId !in importedIds }
                sessions = (retained + imported).sortedWith(sessionOrder)
                val combined = mutableListOf<SpatialAchievement>()
                achievements.forEach { current ->
                    val incoming = importedAchievements[current.id]
                    if (incoming == null) {
                        combined += current
                    } else {
                        combined += current.copy(
                            progress = maxOf(current.progress, incoming.progress),
                            unlocked = current.unlocked || incoming.unlocked,
                            unlockedAtMs = current.unlockedAtMs ?: incoming.unlockedAtMs,
                        ).normalized()
                    }
                }
                importedAchievements.values.filter { incoming ->
                    achievements.none { it.id == incoming.id }
                }.forEach { combined += it }
                seeds = combined
            } else {
                activeInternal = null
                breakReminderDue = false
                lastBreakReminderAtMs = null
                lastBreakReminderDismissedAtMs = null
                sessions = imported
                seeds = SpatialAchievement.builtInAchievements().map { def ->
                    val incoming = importedAchievements[def.id] ?: return@map def
                    def.copy(
                        progress = incoming.progress.coerceIn(0, def.target),
                        unlocked = incoming.unlocked,
                        unlockedAtMs = incoming.unlockedAtMs,
                    ).normalized()
                }
            }
            breakReminderIntervalMinutes = normalizeBreakInterval(archive.breakReminderIntervalMinutes)
            breakReminderEnabled = archive.breakReminderEnabled
            recomputeAchievements(nowMs = atMs, emitEvents = false, seeds = seeds)
            _state.value = buildStateLocked(atMs)
            _state.value
        }
    }

    /** Clears session history and resets achievements (optionally keeping settings). */
    fun clearHistory(keepSettings: Boolean = true): PlaytimeTrackerState {
        return synchronized(lock) {
            val now = clock()
            sessions = emptyList()
            activeInternal = null
            breakReminderDue = false
            lastBreakReminderAtMs = null
            lastBreakReminderDismissedAtMs = null
            if (!keepSettings) {
                breakReminderIntervalMinutes = DEFAULT_BREAK_REMINDER_MINUTES
                breakReminderEnabled = true
            }
            recomputeAchievements(nowMs = now, emitEvents = false, seeds = SpatialAchievement.builtInAchievements())
            _state.value = buildStateLocked(now)
            _state.value
        }
    }

    // ── Internal state helpers ──────────────────────────────────────────────

    private fun allocateSessionIdLocked(requested: String?, startedAtMs: Long): String {
        val existing = HashSet<String>()
        sessions.forEach { existing += it.sessionId }
        activeInternal?.let { existing += it.sessionId }

        val custom = requested?.trim()
        if (!custom.isNullOrEmpty() && custom !in existing) return custom

        var seq = sessionSequence
        val base = custom ?: sessionIdPrefix
        while (true) {
            val candidate = "$base-${startedAtMs}-$seq"
            seq += 1
            if (candidate !in existing) {
                sessionSequence = seq
                return candidate
            }
        }
    }

    private fun checkBreakReminderLocked(
        active: ActiveSessionInternal,
        nowMs: Long,
    ): BreakReminderEvent? {
        if (!breakReminderEnabled) return null
        val elapsed = active.effectiveActiveMs(nowMs)
        if (elapsed <= 0L) return null
        val intervalMs = breakReminderIntervalMinutes * 60_000L
        val lastReminder = active.lastReminderAtActiveMs
        val nextThreshold = if (lastReminder == null) {
            intervalMs
        } else {
            ((lastReminder / intervalMs) + 1L) * intervalMs
        }
        if (elapsed < nextThreshold) return null
        val crossedMultiple = (elapsed / intervalMs).coerceAtLeast(1L) * intervalMs
        active.remindersFired += 1
        active.lastReminderAtActiveMs = maxOf(nextThreshold, crossedMultiple)
        breakReminderDue = true
        lastBreakReminderAtMs = nowMs
        return BreakReminderEvent(
            sessionId = active.sessionId,
            gameId = active.gameId,
            title = active.title,
            intervalMinutes = breakReminderIntervalMinutes,
            activeDurationMs = elapsed,
            recommendedBreakMinutes = RECOMMENDED_BREAK_MINUTES,
            atMs = nowMs,
        )
    }

    private fun buildStateLocked(nowMs: Long): PlaytimeTrackerState {
        val todayDay = epochDayIndex(nowMs)
        val todayWeek = weekIndex(todayDay)
        val global = aggregateSessions(
            gameId = null,
            title = "All Games",
            records = sessions,
            todayDay = todayDay,
            todayWeek = todayWeek,
        )
        val gameAggregates = sessions
            .groupBy { it.gameId }
            .map { (gameId, records) ->
                val latestTitle = records.maxByOrNull { it.startedAtMs }?.title?.trim().orEmpty()
                aggregateSessions(
                    gameId = gameId,
                    title = latestTitle.ifEmpty { gameId },
                    records = records,
                    todayDay = todayDay,
                    todayWeek = todayWeek,
                )
            }
            .sortedWith(
                compareByDescending<PlaytimeAggregate> { it.totalActiveMs }
                    .thenByDescending { it.sessionCount }
                    .thenBy { it.gameId ?: "" },
            )
        val perGame = linkedMapOf<String, PlaytimeAggregate>()
        gameAggregates.forEach { aggregate ->
            aggregate.gameId?.let { perGame[it] = aggregate }
        }
        return PlaytimeTrackerState(
            sessions = sessions,
            activeSession = activeInternal?.toPublicSnapshot(nowMs, breakReminderIntervalMinutes),
            global = global,
            perGame = perGame,
            leaderboard = gameAggregates,
            achievements = achievements,
            unlockedAchievementCount = achievements.count { it.unlocked },
            breakReminderIntervalMinutes = breakReminderIntervalMinutes,
            breakReminderEnabled = breakReminderEnabled,
            breakReminderDue = breakReminderDue,
            lastBreakReminderAtMs = lastBreakReminderAtMs,
            lastBreakReminderDismissedAtMs = lastBreakReminderDismissedAtMs,
        )
    }

    private fun aggregateSessions(
        gameId: String?,
        title: String,
        records: List<PlaySessionRecord>,
        todayDay: Long,
        todayWeek: Long,
    ): PlaytimeAggregate {
        if (records.isEmpty()) {
            return PlaytimeAggregate(gameId = gameId, title = title)
        }
        val totalActiveMs = records.sumOf { it.activeDurationMs.coerceAtLeast(0L) }
        val longestSessionMs = records.maxOf { it.activeDurationMs.coerceAtLeast(0L) }
        val weighted = summarizeWeighted(records)
        val dayIndices = records.map { epochDayIndex(it.startedAtMs) }
        val weekIndices = records.map { weekIndex(epochDayIndex(it.startedAtMs)) }
        val daily = computeStreak(dayIndices, todayDay)
        val weekly = computeStreak(weekIndices, todayWeek)
        val favoriteSource = records
            .groupBy { it.source }
            .map { (source, sourceRecords) ->
                Triple(
                    source,
                    sourceRecords.sumOf { it.activeDurationMs.coerceAtLeast(0L) },
                    sourceRecords.size,
                )
            }
            .sortedWith(
                compareByDescending<Triple<GamingSource, Long, Int>> { it.second }
                    .thenByDescending { it.third }
                    .thenBy { it.first.ordinal },
            )
            .firstOrNull()
            ?.first
        return PlaytimeAggregate(
            gameId = gameId,
            title = title,
            totalActiveMs = totalActiveMs,
            sessionCount = records.size,
            longestSessionMs = longestSessionMs,
            currentDailyStreak = daily.first,
            longestDailyStreak = daily.second,
            currentWeeklyStreak = weekly.first,
            longestWeeklyStreak = weekly.second,
            favoriteSource = favoriteSource,
            averageFps = weighted.first,
            averageP99FrameMs = weighted.second,
            averageDimmingLevel = weighted.third,
            totalBatteryDeltaPct = records.sumOf { it.batteryDeltaPct },
            firstPlayedAtMs = records.minOfOrNull { it.startedAtMs },
            lastPlayedAtMs = records.maxOfOrNull { it.endedAtMs },
        )
    }

    private fun recomputeAchievements(
        nowMs: Long,
        emitEvents: Boolean,
        seeds: List<SpatialAchievement>,
    ): List<AchievementUnlockedEvent> {
        val todayDay = epochDayIndex(nowMs)
        val todayWeek = weekIndex(todayDay)
        val global = aggregateSessions(
            gameId = null,
            title = "All Games",
            records = sessions,
            todayDay = todayDay,
            todayWeek = todayWeek,
        )
        val seedMap = seeds.map { it.normalized() }.associateBy { it.id }
        val events = mutableListOf<AchievementUnlockedEvent>()
        val updated = mutableListOf<SpatialAchievement>()
        for (definition in SpatialAchievement.builtInAchievements()) {
            val target = definition.target.coerceAtLeast(1)
            val metric = achievementMetric(definition.id, sessions, global).coerceIn(0, target)
            val seed = seedMap[definition.id]
            val previousProgress = seed?.progress ?: 0
            val previousUnlocked = seed?.unlocked ?: false
            val progress = maxOf(previousProgress, metric).coerceIn(0, target)
            val nowUnlocked = previousUnlocked || progress >= target
            val unlockedAt = when {
                !nowUnlocked -> null
                seed?.unlockedAtMs != null -> seed.unlockedAtMs
                else -> nowMs
            }
            val achievement = definition.copy(
                progress = if (nowUnlocked) target else progress,
                unlocked = nowUnlocked,
                unlockedAtMs = unlockedAt,
            ).normalized()
            updated += achievement
            if (nowUnlocked && !previousUnlocked && emitEvents) {
                events += AchievementUnlockedEvent(
                    achievementId = achievement.id,
                    title = achievement.title,
                    description = achievement.description,
                    unlockedAtMs = unlockedAt ?: nowMs,
                    progress = achievement.progress,
                    target = achievement.target,
                )
            }
        }
        // Preserve any non-built-in custom achievements supplied via archive merge.
        val builtInIds = updated.mapTo(HashSet()) { it.id }
        val extras = seeds.filter { it.id.isNotEmpty() && it.id !in builtInIds }.map { it.normalized() }
        achievements = updated + extras
        return events
    }

    private fun achievementMetric(
        id: String,
        records: List<PlaySessionRecord>,
        global: PlaytimeAggregate,
    ): Int = when (id) {
        SpatialAchievement.ID_120HZ_PURIST ->
            minutesFromMs(records.filter { it.avgFps >= 120f }.sumOf { it.activeDurationMs })
        SpatialAchievement.ID_IMAX_MARATHON -> minutesFromMs(global.longestSessionMs)
        SpatialAchievement.ID_ZERO_HANDS_VOICE_MASTER -> records.size
        SpatialAchievement.ID_RETRO_CRT_CONNOISSEUR ->
            minutesFromMs(records.filter { it.source == GamingSource.RETRO_CRT }.sumOf { it.activeDurationMs })
        SpatialAchievement.ID_SIM_PIT_ACE ->
            records.count { it.source == GamingSource.USB_C_DP_IN }
        SpatialAchievement.ID_COUCH_COOP_HOST ->
            records.count { it.source == GamingSource.ANDROID_NATIVE }
        SpatialAchievement.ID_BLOOD_XR_EXPLORER ->
            minutesFromMs(records.filter { it.source == GamingSource.BLOOD_XR }.sumOf { it.activeDurationMs })
        SpatialAchievement.ID_NIGHT_OWL_DIMMING_5 ->
            minutesFromMs(
                records.filter { isNightStart(it.startedAtMs) && it.avgDimmingLevel >= 5 }
                    .sumOf { it.activeDurationMs },
            )
        SpatialAchievement.ID_CLOUD_NOMAD ->
            minutesFromMs(
                records.filter {
                    it.source == GamingSource.CLOUD_GAMING || it.source == GamingSource.MOONLIGHT_PC
                }.sumOf { it.activeDurationMs },
            )
        SpatialAchievement.ID_WEEKLY_WARRIOR -> global.longestWeeklyStreak
        SpatialAchievement.ID_DAILY_DEVOTION -> global.longestDailyStreak
        SpatialAchievement.ID_BLOOD_AURA_CENTURY -> minutesFromMs(global.totalActiveMs)
        else -> 0
    }

    private fun summarizeWeighted(records: List<PlaySessionRecord>): Triple<Float, Float, Float> {
        val totalDuration = records.sumOf { it.activeDurationMs.coerceAtLeast(0L) }.toDouble()
        if (totalDuration > 0.0) {
            var fpsWeighted = 0.0
            var p99Weighted = 0.0
            var dimmingWeighted = 0.0
            records.forEach { record ->
                val weight = record.activeDurationMs.coerceAtLeast(0L).toDouble()
                fpsWeighted += record.avgFps.toDouble() * weight
                p99Weighted += record.p99FrameMs.toDouble() * weight
                dimmingWeighted += record.avgDimmingLevel.toDouble() * weight
            }
            return Triple(
                (fpsWeighted / totalDuration).toFloat().sanitizePlaytimeFloat(0f, 0f, PT_MAX_FPS.toFloat()),
                (p99Weighted / totalDuration).toFloat().sanitizePlaytimeFloat(0f, 0f, PT_MAX_FRAME_MS),
                (dimmingWeighted / totalDuration).toFloat().sanitizePlaytimeFloat(0f, 0f, PT_MAX_DIMMING_LEVEL.toFloat()),
            )
        }
        val count = records.size.coerceAtLeast(1).toDouble()
        val avgFps = records.sumOf { it.avgFps.toDouble() } / count
        val avgP99 = records.sumOf { it.p99FrameMs.toDouble() } / count
        val avgDim = records.sumOf { it.avgDimmingLevel.toDouble() } / count
        return Triple(
            avgFps.toFloat().sanitizePlaytimeFloat(0f, 0f, PT_MAX_FPS.toFloat()),
            avgP99.toFloat().sanitizePlaytimeFloat(0f, 0f, PT_MAX_FRAME_MS),
            avgDim.toFloat().sanitizePlaytimeFloat(0f, 0f, PT_MAX_DIMMING_LEVEL.toFloat()),
        )
    }

    // ── Live accumulator ────────────────────────────────────────────────────

    private class ActiveSessionInternal(
        val sessionId: String,
        val gameId: String,
        val title: String,
        val source: GamingSource,
        val startedAtMs: Long,
        val batteryStartPct: Int?,
        var segmentStartedAtMs: Long?,
        var accumulatedMs: Long = 0L,
        var paused: Boolean = false,
        var pausedAtMs: Long? = null,
        var pauseCount: Int = 0,
        var fpsSum: Double = 0.0,
        var fpsCount: Int = 0,
        val frameSamplesMs: MutableList<Float> = ArrayList(),
        var dimmingSum: Double = 0.0,
        var dimmingCount: Int = 0,
        var remindersFired: Int = 0,
        var lastReminderAtActiveMs: Long? = null,
    ) {
        fun effectiveActiveMs(nowMs: Long): Long {
            val segment = segmentStartedAtMs
            val liveSegment = if (segment != null) (nowMs - segment).coerceAtLeast(0L) else 0L
            return (accumulatedMs + liveSegment).coerceAtLeast(0L)
        }

        fun averageFps(): Float {
            if (fpsCount <= 0) return 0f
            return (fpsSum / fpsCount.toDouble()).toFloat()
                .sanitizePlaytimeFloat(0f, 0f, PT_MAX_FPS.toFloat())
        }

        fun p99FrameMs(): Float = percentileNearestRank(frameSamplesMs, 99f)

        fun averageDimming(): Int {
            if (dimmingCount <= 0) return 0
            return (dimmingSum / dimmingCount.toDouble())
                .roundToInt()
                .coerceIn(0, PT_MAX_DIMMING_LEVEL)
        }

        fun toPublicSnapshot(nowMs: Long, intervalMinutes: Int): ActivePlaySession {
            val elapsed = effectiveActiveMs(nowMs)
            val intervalMs = intervalMinutes * 60_000L
            val lastReminder = lastReminderAtActiveMs
            val nextThreshold = if (lastReminder == null) {
                intervalMs
            } else {
                ((lastReminder / intervalMs) + 1L) * intervalMs
            }
            val remainingMs = (nextThreshold - elapsed).coerceAtLeast(0L)
            val nextBreakAt = if (paused) null else nowMs + remainingMs
            return ActivePlaySession(
                sessionId = sessionId,
                gameId = gameId,
                title = title,
                source = source,
                startedAtMs = startedAtMs,
                activeDurationMs = elapsed,
                paused = paused,
                pausedAtMs = pausedAtMs,
                pauseCount = pauseCount,
                avgFps = averageFps(),
                p99FrameMs = p99FrameMs(),
                avgDimmingLevel = averageDimming(),
                batteryStartPct = batteryStartPct,
                frameSampleCount = fpsCount,
                remindersFired = remindersFired,
                nextBreakReminderAtMs = nextBreakAt,
            )
        }
    }

    // ── Archive codecs ──────────────────────────────────────────────────────

    companion object {
        const val DEFAULT_BREAK_REMINDER_MINUTES: Int = 60
        const val RECOMMENDED_BREAK_MINUTES: Int = 5
        val ALLOWED_BREAK_INTERVALS: List<Int> = listOf(45, 60, 90)

        private val archiveJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            isLenient = true
            coerceInputValues = true
        }

        private val prettyArchiveJson: Json = Json(from = archiveJson) {
            prettyPrint = true
        }

        private val compactArchiveJson: Json = Json(from = archiveJson) {
            prettyPrint = false
        }
    }

}

// ── File-private helpers ────────────────────────────────────────────────────

private const val PT_MAX_FPS = 360
private const val PT_MAX_FRAME_MS = 1_000f
private const val PT_MAX_DIMMING_LEVEL = 10
private const val PT_MAX_LIVE_FRAME_SAMPLES = 600
private const val PT_DAY_MS = 86_400_000L
private const val PT_HOUR_MS = 3_600_000L

private fun Float.sanitizePlaytimeFloat(fallback: Float, min: Float, max: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

private fun sanitizeSessionRecord(record: PlaySessionRecord): PlaySessionRecord? {
    if (record.endedAtMs < record.startedAtMs) return null
    val normalized = record.normalized()
    if (normalized.sessionId.isEmpty() || normalized.gameId.isEmpty()) return null
    return normalized
}

private fun percentileNearestRank(values: List<Float>, percentile: Float): Float {
    if (values.isEmpty()) return 0f
    val sorted = values.sorted()
    val clamped = percentile.coerceIn(0f, 100f)
    val rank = kotlin.math.ceil(clamped / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1].sanitizePlaytimeFloat(0f, 0f, PT_MAX_FRAME_MS)
}

private fun epochDayIndex(ms: Long): Long = Math.floorDiv(ms, PT_DAY_MS)

private fun weekIndex(epochDay: Long): Long = Math.floorDiv(epochDay + 3L, 7L)

private fun minutesFromMs(ms: Long): Int {
    val minutes = (ms.coerceAtLeast(0L) / 60_000L)
    return if (minutes > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else minutes.toInt()
}

private fun isNightStart(startedAtMs: Long): Boolean {
    val hour = Math.floorMod(Math.floorDiv(startedAtMs, PT_HOUR_MS), 24L).toInt()
    return hour >= 22 || hour < 6
}

private fun computeStreak(indices: List<Long>, today: Long): Pair<Int, Int> {
    if (indices.isEmpty()) return 0 to 0
    val sorted = indices.distinct().sorted()
    var longest = 1
    var run = 1
    for (index in 1 until sorted.size) {
        if (sorted[index] == sorted[index - 1] + 1L) {
            run += 1
        } else {
            run = 1
        }
        if (run > longest) longest = run
    }
    val latest = sorted.last()
    if (today - latest > 1L) return 0 to longest
    var current = 1
    var expected = latest - 1L
    for (index in sorted.size - 2 downTo 0) {
        if (sorted[index] == expected) {
            current += 1
            expected -= 1L
        } else {
            break
        }
    }
    return current to longest
}

private fun normalizeBreakInterval(minutes: Int): Int =
    if (minutes in GamingPlaytimeTracker.ALLOWED_BREAK_INTERVALS) {
        minutes
    } else {
        GamingPlaytimeTracker.ALLOWED_BREAK_INTERVALS.minByOrNull { abs(it - minutes) }
            ?: GamingPlaytimeTracker.DEFAULT_BREAK_REMINDER_MINUTES
    }
