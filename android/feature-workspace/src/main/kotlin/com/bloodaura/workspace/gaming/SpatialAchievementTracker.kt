package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Transient
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.Locale

// ── JSON codec ──────────────────────────────────────────────────────────────

private val TRACKER_JSON: Json = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
    isLenient = false
    coerceInputValues = false
}

private val TRACKER_PRETTY_JSON: Json = Json(from = TRACKER_JSON) {
    prettyPrint = true
}

// ── Blood 0.0.28 WASM XR world catalog ──────────────────────────────────────

/**
 * One of the 12 bundled Blood 0.0.28 WebAssembly XR worlds that can award
 * spatial achievements.
 */
@Serializable
data class XrPlayWorld(
    val id: String,
    val displayName: String,
    val wasmFile: String,
    val targetHz: Int,
    val achievementId: String,
    val tagline: String,
)

/** Catalog of the 12 bundled Blood 0.0.28 WASM XR worlds. */
object XrWorldCatalog {
    const val BLOOD_AURA_STAGE_ID: String = "blood-aura"
    const val AURA_PULSE_ID: String = "aura-pulse"
    const val AURA_BEATS_ID: String = "aura-beats"
    const val AURA_TABLETOP_ID: String = "aura-tabletop"
    const val AURA_EARTH_ID: String = "aura-earth"
    const val AURA_SYNTH_ID: String = "aura-synth"
    const val AURA_STUDIO3D_ID: String = "aura-studio3d"
    const val AURA_CINEMA_ID: String = "aura-cinema"
    const val AURA_ZEN_ID: String = "aura-zen"
    const val AURA_SOLAR_ID: String = "aura-solar"
    const val AURA_WHITEBOARD_ID: String = "aura-whiteboard"
    const val AURA_CYBERDECK_ID: String = "aura-cyberdeck"

    const val WORLD_COUNT: Int = 12

    val BLOOD_AURA_STAGE: XrPlayWorld = XrPlayWorld(
        id = BLOOD_AURA_STAGE_ID,
        displayName = "Blood Aura Stage",
        wasmFile = "blood-aura.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_WORLD_EXPLORER,
        tagline = "Spatial OS stage, home hub and system compositor.",
    )

    val AURA_PULSE: XrPlayWorld = XrPlayWorld(
        id = AURA_PULSE_ID,
        displayName = "Aura Pulse",
        wasmFile = "aura-pulse.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_120HZ_REFLEX,
        tagline = "120 Hz rhythm dodge arena with pulse reticle.",
    )

    val AURA_BEATS: XrPlayWorld = XrPlayWorld(
        id = AURA_BEATS_ID,
        displayName = "Aura Beats",
        wasmFile = "aura-beats.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_BEAT_ARCHITECT,
        tagline = "Cooperative spatial beat sequencer and live jam stage.",
    )

    val AURA_TABLETOP: XrPlayWorld = XrPlayWorld(
        id = AURA_TABLETOP_ID,
        displayName = "Aura Tabletop",
        wasmFile = "aura-tabletop.wasm",
        targetHz = 90,
        achievementId = XrWorldAchievementCatalog.ID_GRANDMASTER,
        tagline = "Holographic chess and tabletop strategy world.",
    )

    val AURA_EARTH: XrPlayWorld = XrPlayWorld(
        id = AURA_EARTH_ID,
        displayName = "Aura Earth",
        wasmFile = "aura-earth.wasm",
        targetHz = 90,
        achievementId = XrWorldAchievementCatalog.ID_ORBITAL_NAVIGATOR,
        tagline = "Holographic 3D globe with orbital satellites and city beacons.",
    )

    val AURA_SYNTH: XrPlayWorld = XrPlayWorld(
        id = AURA_SYNTH_ID,
        displayName = "Aura Synth",
        wasmFile = "aura-synth.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_PATCH_WIZARD,
        tagline = "120 Hz modular patch-cable spatial synthesizer rack.",
    )

    val AURA_STUDIO3D: XrPlayWorld = XrPlayWorld(
        id = AURA_STUDIO3D_ID,
        displayName = "Aura Studio 3D",
        wasmFile = "aura-studio3d.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_VOXEL_SCULPTOR,
        tagline = "Additive-optics voxel and CAD turntable sculptor.",
    )

    val AURA_CINEMA: XrPlayWorld = XrPlayWorld(
        id = AURA_CINEMA_ID,
        displayName = "Aura Cinema",
        wasmFile = "aura-cinema.wasm",
        targetHz = 90,
        achievementId = XrWorldAchievementCatalog.ID_PROJECTIONIST,
        tagline = "IMAX cinema dome for spatial films and trailers.",
    )

    val AURA_ZEN: XrPlayWorld = XrPlayWorld(
        id = AURA_ZEN_ID,
        displayName = "Aura Zen",
        wasmFile = "aura-zen.wasm",
        targetHz = 90,
        achievementId = XrWorldAchievementCatalog.ID_ZEN_MASTER,
        tagline = "Meditation garden with ripples and breathing guidance.",
    )

    val AURA_SOLAR: XrPlayWorld = XrPlayWorld(
        id = AURA_SOLAR_ID,
        displayName = "Aura Solar",
        wasmFile = "aura-solar.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_SOLAR_CARTOGRAPHER,
        tagline = "Interactive orrery and planetary education world.",
    )

    val AURA_WHITEBOARD: XrPlayWorld = XrPlayWorld(
        id = AURA_WHITEBOARD_ID,
        displayName = "Aura Whiteboard",
        wasmFile = "aura-whiteboard.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_AIR_SCULPTOR,
        tagline = "Bare-hand 3D air sculpting and collaborative whiteboard.",
    )

    val AURA_CYBERDECK: XrPlayWorld = XrPlayWorld(
        id = AURA_CYBERDECK_ID,
        displayName = "Aura Cyberdeck",
        wasmFile = "aura-cyberdeck.wasm",
        targetHz = 120,
        achievementId = XrWorldAchievementCatalog.ID_DECK_RUNNER,
        tagline = "Holographic telemetry deck and cyberdeck duel arena.",
    )

    /** All 12 built-in Blood 0.0.28 WASM XR worlds in catalog order. */
    val ALL: List<XrPlayWorld> = listOf(
        BLOOD_AURA_STAGE,
        AURA_PULSE,
        AURA_BEATS,
        AURA_TABLETOP,
        AURA_EARTH,
        AURA_SYNTH,
        AURA_STUDIO3D,
        AURA_CINEMA,
        AURA_ZEN,
        AURA_SOLAR,
        AURA_WHITEBOARD,
        AURA_CYBERDECK,
    )

    private val BY_ID: Map<String, XrPlayWorld> = ALL.associateBy { it.id }

    private val ALIASES: Map<String, String> = buildMap {
        fun alias(raw: String, canonicalId: String) {
            val key = normalizeKey(raw) ?: return
            put(key.replace("-", ""), canonicalId)
        }
        ALL.forEach { world ->
            alias(world.id, world.id)
            alias(world.displayName, world.id)
            alias(world.wasmFile, world.id)
        }
        alias("blood-aura-stage", BLOOD_AURA_STAGE_ID)
        alias("blood_aura_stage", BLOOD_AURA_STAGE_ID)
        alias("stage", BLOOD_AURA_STAGE_ID)
        alias("pulse", AURA_PULSE_ID)
        alias("beats", AURA_BEATS_ID)
        alias("tabletop", AURA_TABLETOP_ID)
        alias("earth", AURA_EARTH_ID)
        alias("synth", AURA_SYNTH_ID)
        alias("studio3d", AURA_STUDIO3D_ID)
        alias("studio-3d", AURA_STUDIO3D_ID)
        alias("cinema", AURA_CINEMA_ID)
        alias("zen", AURA_ZEN_ID)
        alias("solar", AURA_SOLAR_ID)
        alias("whiteboard", AURA_WHITEBOARD_ID)
        alias("cyberdeck", AURA_CYBERDECK_ID)
    }

    /** Every canonical world id in catalog order. */
    val ids: List<String> get() = ALL.map { it.id }

    /** Returns the world for an exact canonical id, or null if unknown. */
    fun byId(canonicalId: String): XrPlayWorld? = BY_ID[canonicalId.trim().lowercase(Locale.ROOT)]

    /** Resolves a canonical id, `.wasm` file name, display name or voice alias. */
    fun find(raw: String?): XrPlayWorld? {
        val canonical = normalizeId(raw) ?: return null
        return BY_ID[canonical]
    }

    /** True when [raw] resolves to one of the 12 bundled worlds. */
    fun isKnown(raw: String?): Boolean = find(raw) != null

    /**
     * Resolves [raw] to its canonical world id, or null when it does not name
     * one of the 12 bundled Blood 0.0.28 worlds.
     */
    fun normalizeId(raw: String?): String? {
        val key = normalizeKey(raw) ?: return null
        return ALIASES[key.replace("-", "")]
    }

    private fun normalizeKey(raw: String?): String? {
        val lowered = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        val withoutExtension = lowered.removeSuffix(".wasm")
        val dashed = withoutExtension
            .replace(Regex("[_\\s]+"), "-")
            .replace(Regex("-+"), "-")
            .trim('-')
        return dashed.ifEmpty { null }
    }
}

// ── Achievements ────────────────────────────────────────────────────────────

/** How a spatial achievement measures progress. */
@Serializable
enum class XrAchievementGoal {
    WORLDS_VISITED,
    WORLD_HIGH_SCORE,
    WORLD_TOTAL_MINUTES,
    WORLD_SESSION_COUNT,
    PLAY_STREAK_DAYS,
}

/**
 * One curated spatial achievement. Progress is monotonic and clamped to
 * `0..target`; unlocked achievements report full progress and a non-null
 * [unlockedAtMs].
 */
@Serializable
data class XrAchievement(
    val id: String,
    val title: String,
    val description: String,
    val worldId: String,
    val goal: XrAchievementGoal,
    val target: Int,
    val unit: String = "",
    val progress: Int = 0,
    val unlocked: Boolean = false,
    val unlockedAtMs: Long? = null,
) {
    val progressFraction: Float
        get() {
            val safeTarget = target.coerceAtLeast(1)
            return progress.coerceIn(0, safeTarget).toFloat() / safeTarget.toFloat()
        }
}

/** Toast payload emitted exactly once when an achievement unlocks. */
@Serializable
data class XrAchievementToast(
    val achievementId: String,
    val title: String,
    val description: String,
    val worldId: String,
    val unlockedAtMs: Long,
    val completionPercent: Float,
)

/** Catalog of the 12 curated spatial achievements, one anchored to each world. */
object XrWorldAchievementCatalog {
    const val ACHIEVEMENT_COUNT: Int = 12

    const val ID_WORLD_EXPLORER: String = "world_explorer"
    const val ID_120HZ_REFLEX: String = "120hz_reflex"
    const val ID_BEAT_ARCHITECT: String = "beat_architect"
    const val ID_GRANDMASTER: String = "grandmaster"
    const val ID_ORBITAL_NAVIGATOR: String = "orbital_navigator"
    const val ID_PATCH_WIZARD: String = "patch_wizard"
    const val ID_VOXEL_SCULPTOR: String = "voxel_sculptor"
    const val ID_PROJECTIONIST: String = "projectionist"
    const val ID_ZEN_MASTER: String = "zen_master"
    const val ID_SOLAR_CARTOGRAPHER: String = "solar_cartographer"
    const val ID_AIR_SCULPTOR: String = "air_sculptor"
    const val ID_DECK_RUNNER: String = "deck_runner"

    /**
     * Fresh copies of the 12 built-in achievements. Each of the 12 worlds is
     * represented once; World Explorer is anchored to the Blood Aura Stage home
     * world and unlocks after at least one session in all 12 worlds.
     */
    fun builtInAchievements(): List<XrAchievement> = listOf(
        XrAchievement(
            id = ID_WORLD_EXPLORER,
            title = "World Explorer",
            description = "Play at least one session in all 12 Blood 0.0.28 WASM XR worlds.",
            worldId = XrWorldCatalog.BLOOD_AURA_STAGE_ID,
            goal = XrAchievementGoal.WORLDS_VISITED,
            target = XrWorldCatalog.WORLD_COUNT,
            unit = "worlds",
        ),
        XrAchievement(
            id = ID_120HZ_REFLEX,
            title = "120Hz Reflex",
            description = "Score 12,000 points in Aura Pulse.",
            worldId = XrWorldCatalog.AURA_PULSE_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 12_000,
            unit = "pts",
        ),
        XrAchievement(
            id = ID_BEAT_ARCHITECT,
            title = "Beat Architect",
            description = "Score 8,000 points in Aura Beats.",
            worldId = XrWorldCatalog.AURA_BEATS_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 8_000,
            unit = "pts",
        ),
        XrAchievement(
            id = ID_GRANDMASTER,
            title = "Grandmaster",
            description = "Score 9,000 points in Aura Tabletop.",
            worldId = XrWorldCatalog.AURA_TABLETOP_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 9_000,
            unit = "pts",
        ),
        XrAchievement(
            id = ID_ORBITAL_NAVIGATOR,
            title = "Orbital Navigator",
            description = "Score 6,000 points in Aura Earth.",
            worldId = XrWorldCatalog.AURA_EARTH_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 6_000,
            unit = "pts",
        ),
        XrAchievement(
            id = ID_PATCH_WIZARD,
            title = "Patch Wizard",
            description = "Score 7,500 points in Aura Synth.",
            worldId = XrWorldCatalog.AURA_SYNTH_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 7_500,
            unit = "pts",
        ),
        XrAchievement(
            id = ID_VOXEL_SCULPTOR,
            title = "Voxel Sculptor",
            description = "Score 5,000 points in Aura Studio 3D.",
            worldId = XrWorldCatalog.AURA_STUDIO3D_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 5_000,
            unit = "pts",
        ),
        XrAchievement(
            id = ID_PROJECTIONIST,
            title = "Projectionist",
            description = "Spend 90 total minutes in Aura Cinema.",
            worldId = XrWorldCatalog.AURA_CINEMA_ID,
            goal = XrAchievementGoal.WORLD_TOTAL_MINUTES,
            target = 90,
            unit = "min",
        ),
        XrAchievement(
            id = ID_ZEN_MASTER,
            title = "Zen Master",
            description = "Reach a 7-day consecutive play streak.",
            worldId = XrWorldCatalog.AURA_ZEN_ID,
            goal = XrAchievementGoal.PLAY_STREAK_DAYS,
            target = 7,
            unit = "days",
        ),
        XrAchievement(
            id = ID_SOLAR_CARTOGRAPHER,
            title = "Solar Cartographer",
            description = "Score 4,000 points in Aura Solar.",
            worldId = XrWorldCatalog.AURA_SOLAR_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 4_000,
            unit = "pts",
        ),
        XrAchievement(
            id = ID_AIR_SCULPTOR,
            title = "Air Sculptor",
            description = "Spend 45 total minutes in Aura Whiteboard.",
            worldId = XrWorldCatalog.AURA_WHITEBOARD_ID,
            goal = XrAchievementGoal.WORLD_TOTAL_MINUTES,
            target = 45,
            unit = "min",
        ),
        XrAchievement(
            id = ID_DECK_RUNNER,
            title = "Deck Runner",
            description = "Score 10,000 points in Aura Cyberdeck.",
            worldId = XrWorldCatalog.AURA_CYBERDECK_ID,
            goal = XrAchievementGoal.WORLD_HIGH_SCORE,
            target = 10_000,
            unit = "pts",
        ),
    )

    fun find(id: String): XrAchievement? = builtInAchievements().firstOrNull { it.id == id }
}

// ── State ───────────────────────────────────────────────────────────────────

/** Tracker state snapshot, JSON-serializable with the exception of [toastHistory]. */
@Serializable
data class XrAchievementTrackerState(
    val totalSessions: Int = 0,
    val totalDurationMs: Long = 0L,
    val totalScore: Long = 0L,
    val highScores: Map<String, Int> = emptyMap(),
    val durationMsByWorld: Map<String, Long> = emptyMap(),
    val sessionsByWorld: Map<String, Int> = emptyMap(),
    val playedDayEpochs: List<Long> = emptyList(),
    val achievements: List<XrAchievement> = XrWorldAchievementCatalog.builtInAchievements(),
    @Transient val toastHistory: List<XrAchievementToast> = emptyList(),
) {
    /** Total tracked gameplay time rounded down to whole minutes. */
    val totalMinutes: Long get() = totalDurationMs / MILLIS_PER_MINUTE

    /** Canonical ids of every world that has at least one recorded session. */
    val visitedWorldIds: Set<String>
        get() = sessionsByWorld.filterValues { it > 0 }.keys

    val visitedWorldCount: Int get() = visitedWorldIds.size

    val unlockedAchievements: List<XrAchievement> get() = achievements.filter { it.unlocked }

    val lockedAchievements: List<XrAchievement> get() = achievements.filter { !it.unlocked }

    val unlockedCount: Int get() = achievements.count { it.unlocked }

    /** Completion in `0f..100f` across the 12 curated achievements. */
    val completionPercent: Float
        get() = if (achievements.isEmpty()) 0f else unlockedCount * 100f / achievements.size

    val isComplete: Boolean
        get() = achievements.isNotEmpty() && achievements.all { it.unlocked }

    val currentStreakDays: Int get() = XrPlayStreakCalculator.currentStreak(playedDayEpochs)

    val longestStreakDays: Int get() = XrPlayStreakCalculator.longestStreak(playedDayEpochs)

    fun achievement(id: String): XrAchievement? = achievements.firstOrNull { it.id == id }

    fun highScore(worldId: String): Int {
        val canonical = XrWorldCatalog.normalizeId(worldId) ?: return 0
        return highScores[canonical] ?: 0
    }

    fun sessionsInWorld(worldId: String): Int {
        val canonical = XrWorldCatalog.normalizeId(worldId) ?: return 0
        return sessionsByWorld[canonical] ?: 0
    }

    fun minutesInWorld(worldId: String): Long {
        val canonical = XrWorldCatalog.normalizeId(worldId) ?: return 0L
        return (durationMsByWorld[canonical] ?: 0L) / MILLIS_PER_MINUTE
    }

    companion object {
        const val MILLIS_PER_MINUTE: Long = 60_000L
    }
}

/** Outcome of recording one completed play session. */
data class XrSessionRecordResult(
    val accepted: Boolean,
    val worldId: String? = null,
    val newlyUnlocked: List<XrAchievementToast> = emptyList(),
    val state: XrAchievementTrackerState = XrAchievementTrackerState(),
)

/** A session that has started but has not yet been finalized. */
data class XrActivePlaySession(
    val worldId: String,
    val startedAtMs: Long,
)

/** Persisted JSON envelope for a tracker state. */
@Serializable
data class XrAchievementSnapshot(
    val schemaVersion: Int = SpatialAchievementTracker.CURRENT_SCHEMA_VERSION,
    val savedAtMs: Long = 0L,
    val state: XrAchievementTrackerState = XrAchievementTrackerState(),
)

// ── Streak helpers ──────────────────────────────────────────────────────────

/** Consecutive-day streak math over UTC day epochs. */
object XrPlayStreakCalculator {
    const val MILLIS_PER_DAY: Long = 86_400_000L

    fun epochDay(atMs: Long): Long = Math.floorDiv(atMs.coerceAtLeast(0L), MILLIS_PER_DAY)

    fun longestStreak(days: Collection<Long>): Int {
        val sorted = days.distinct().sorted()
        if (sorted.isEmpty()) return 0
        var best = 1
        var run = 1
        for (i in 1 until sorted.size) {
            if (sorted[i] - sorted[i - 1] == 1L) {
                run += 1
            } else {
                run = 1
            }
            if (run > best) best = run
        }
        return best
    }

    fun currentStreak(days: Collection<Long>): Int {
        val sorted = days.distinct().sorted()
        if (sorted.isEmpty()) return 0
        var run = 1
        for (i in sorted.lastIndex downTo 1) {
            if (sorted[i] - sorted[i - 1] == 1L) {
                run += 1
            } else {
                break
            }
        }
        return run
    }
}

// ── Tracker ─────────────────────────────────────────────────────────────────

/**
 * Tracks Blood 0.0.28 WASM XR play sessions, per-world and global high scores,
 * total play minutes, daily streaks and the 12 curated spatial achievements.
 *
 * Newly unlocked achievements are emitted once on [toastEvents] and appended to
 * [XrAchievementTrackerState.toastHistory]. JSON export/import validates the
 * schema, counters, world ids and achievement consistency before restoring.
 */
class SpatialAchievementTracker @JvmOverloads constructor(
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialSnapshotJson: String? = null,
) {
    private val lock = Any()
    private val _state = MutableStateFlow(XrAchievementTrackerState())
    val state: StateFlow<XrAchievementTrackerState> = _state

    private val _toastEvents = MutableSharedFlow<XrAchievementToast>(extraBufferCapacity = TOAST_BUFFER_CAPACITY)
    val toastEvents: SharedFlow<XrAchievementToast> = _toastEvents

    private var activeSession: XrActivePlaySession? = null

    init {
        if (initialSnapshotJson != null) {
            restoreJson(initialSnapshotJson)
        }
    }

    val unlockedCount: Int get() = _state.value.unlockedCount

    val completionPercent: Float get() = _state.value.completionPercent

    val activeSessionSnapshot: XrActivePlaySession?
        get() = synchronized(lock) { activeSession }

    // ── Session recording ───────────────────────────────────────────────────

    /**
     * Records a completed play session for [worldId]. Negative duration/score
     * values are clamped to zero; unknown worlds are rejected without mutating
     * state or emitting toasts.
     */
    @JvmOverloads
    fun recordSession(
        worldId: String,
        durationMs: Long,
        score: Int = 0,
        playedAtMs: Long = clock(),
    ): XrSessionRecordResult = synchronized(lock) {
        val world = XrWorldCatalog.find(worldId)
            ?: return@synchronized rejectedResult()
        recordSessionLocked(
            world = world,
            durationMs = durationMs.coerceAtLeast(0L),
            score = score.coerceAtLeast(0),
            playedAtMs = playedAtMs.coerceAtLeast(0L),
        )
    }

    /** Convenience wrapper accepting whole minutes instead of milliseconds. */
    @JvmOverloads
    fun recordSessionMinutes(
        worldId: String,
        minutes: Int,
        score: Int = 0,
        playedAtMs: Long = clock(),
    ): XrSessionRecordResult = recordSession(
        worldId = worldId,
        durationMs = minutes.coerceAtLeast(0).toLong() * XrAchievementTrackerState.MILLIS_PER_MINUTE,
        score = score,
        playedAtMs = playedAtMs,
    )

    /** Records a scored session (zero duration) and returns the unlock outcome. */
    @JvmOverloads
    fun recordHighScore(
        worldId: String,
        score: Int,
        playedAtMs: Long = clock(),
    ): XrSessionRecordResult = recordSession(
        worldId = worldId,
        durationMs = 0L,
        score = score,
        playedAtMs = playedAtMs,
    )

    /** Starts a live session; fails if the world is unknown or another session is active. */
    @JvmOverloads
    fun startSession(worldId: String, startedAtMs: Long = clock()): Boolean = synchronized(lock) {
        val world = XrWorldCatalog.find(worldId) ?: return@synchronized false
        if (activeSession != null) return@synchronized false
        activeSession = XrActivePlaySession(
            worldId = world.id,
            startedAtMs = startedAtMs.coerceAtLeast(0L),
        )
        true
    }

    /**
     * Finishes the active session using the elapsed wall-clock duration and
     * records it. Returns null when no session is active.
     */
    @JvmOverloads
    fun finishSession(score: Int = 0, endedAtMs: Long = clock()): XrSessionRecordResult? = synchronized(lock) {
        val active = activeSession ?: return@synchronized null
        activeSession = null
        val world = XrWorldCatalog.find(active.worldId) ?: return@synchronized null
        val safeEnd = endedAtMs.coerceAtLeast(active.startedAtMs)
        recordSessionLocked(
            world = world,
            durationMs = safeEnd - active.startedAtMs,
            score = score.coerceAtLeast(0),
            playedAtMs = safeEnd,
        )
    }

    /** Discards the active session without recording it. */
    fun cancelSession(): Boolean = synchronized(lock) {
        val hadActive = activeSession != null
        activeSession = null
        hadActive
    }

    private fun recordSessionLocked(
        world: XrPlayWorld,
        durationMs: Long,
        score: Int,
        playedAtMs: Long,
    ): XrSessionRecordResult {
        val previous = _state.value
        val canonical = world.id
        val newSessions = (previous.sessionsByWorld[canonical] ?: 0) + 1
        val newSessionsMap = previous.sessionsByWorld + (canonical to newSessions)
        val newDurationMap = if (durationMs > 0L) {
            previous.durationMsByWorld + (canonical to ((previous.durationMsByWorld[canonical] ?: 0L) + durationMs))
        } else {
            previous.durationMsByWorld
        }
        val newHighScore = maxOf(previous.highScores[canonical] ?: 0, score)
        val newHighScores = if (newHighScore > 0) {
            previous.highScores + (canonical to newHighScore)
        } else {
            previous.highScores
        }
        val day = XrPlayStreakCalculator.epochDay(playedAtMs)
        val newDays = (previous.playedDayEpochs + day).distinct().sorted()

        val draft = previous.copy(
            totalSessions = previous.totalSessions + 1,
            totalDurationMs = previous.totalDurationMs + durationMs,
            totalScore = previous.totalScore + score.toLong(),
            highScores = newHighScores,
            durationMsByWorld = newDurationMap,
            sessionsByWorld = newSessionsMap,
            playedDayEpochs = newDays,
        )
        val unlocked = applyAchievementProgress(draft, previous, playedAtMs)
        _state.value = unlocked.first
        unlocked.second.forEach { _toastEvents.tryEmit(it) }

        return XrSessionRecordResult(
            accepted = true,
            worldId = canonical,
            newlyUnlocked = unlocked.second,
            state = unlocked.first,
        )
    }

    private fun applyAchievementProgress(
        draft: XrAchievementTrackerState,
        previous: XrAchievementTrackerState,
        unlockAtMs: Long,
    ): Pair<XrAchievementTrackerState, List<XrAchievementToast>> {
        val oldById = previous.achievements.associateBy { it.id }
        val updated = XrWorldAchievementCatalog.builtInAchievements().map { definition ->
            val progress = computeAchievementProgress(definition, draft)
            val old = oldById[definition.id]
            val wasUnlocked = old?.unlocked == true
            val nowUnlocked = wasUnlocked || progress >= definition.target
            definition.copy(
                progress = if (nowUnlocked) definition.target else progress.coerceIn(0, definition.target),
                unlocked = nowUnlocked,
                unlockedAtMs = when {
                    wasUnlocked -> old?.unlockedAtMs ?: unlockAtMs
                    nowUnlocked -> unlockAtMs
                    else -> null
                },
            )
        }
        val unlockedCount = updated.count { it.unlocked }
        val completion = if (updated.isEmpty()) 0f else unlockedCount * 100f / updated.size
        val newToasts = updated.mapNotNull { achievement ->
            val wasUnlocked = oldById[achievement.id]?.unlocked == true
            if (achievement.unlocked && !wasUnlocked) {
                XrAchievementToast(
                    achievementId = achievement.id,
                    title = achievement.title,
                    description = achievement.description,
                    worldId = achievement.worldId,
                    unlockedAtMs = achievement.unlockedAtMs ?: unlockAtMs,
                    completionPercent = completion,
                )
            } else {
                null
            }
        }
        val newState = draft.copy(
            achievements = updated,
            toastHistory = (previous.toastHistory + newToasts).takeLast(TOAST_HISTORY_LIMIT),
        )
        return newState to newToasts
    }

    private fun rejectedResult(): XrSessionRecordResult = XrSessionRecordResult(
        accepted = false,
        worldId = null,
        newlyUnlocked = emptyList(),
        state = _state.value,
    )

    // ── JSON persistence ────────────────────────────────────────────────────

    /** Encodes the current tracker state as a validated JSON snapshot. */
    @JvmOverloads
    fun exportJson(prettyPrint: Boolean = false): String = synchronized(lock) {
        val snapshot = XrAchievementSnapshot(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            savedAtMs = clock().coerceAtLeast(0L),
            state = _state.value.copy(toastHistory = emptyList()),
        )
        (if (prettyPrint) TRACKER_PRETTY_JSON else TRACKER_JSON).encodeToString(snapshot)
    }

    /** Alias for [exportJson]. */
    @JvmOverloads
    fun saveJson(prettyPrint: Boolean = false): String = exportJson(prettyPrint)

    /**
     * Restores state from a JSON snapshot. Validation failures leave the
     * tracker untouched and return null; restored achievements never re-emit
     * toast events.
     */
    fun restoreJson(json: String): XrAchievementTrackerState? {
        val canonical = decodeAndValidate(json) ?: return null
        synchronized(lock) {
            activeSession = null
            _state.value = canonical
        }
        return canonical
    }

    /** Alias for [restoreJson]. */
    fun loadJson(json: String): XrAchievementTrackerState? = restoreJson(json)

    /** Returns validation errors for [json] without mutating tracker state. */
    fun validateJson(json: String): List<String> = validateSnapshotJson(json)

    /** Clears all tracked stats, streaks and achievements. */
    fun reset(): XrAchievementTrackerState = synchronized(lock) {
        activeSession = null
        val fresh = XrAchievementTrackerState()
        _state.value = fresh
        fresh
    }

    // ── Validation ──────────────────────────────────────────────────────────

    private fun decodeAndValidate(json: String): XrAchievementTrackerState? {
        val snapshot = parseSnapshot(json) ?: return null
        if (XrAchievementSnapshotValidator.validate(snapshot).isNotEmpty()) return null
        return canonicalizeSnapshot(snapshot.state)
    }

    private fun canonicalizeSnapshot(state: XrAchievementTrackerState): XrAchievementTrackerState {
        val oldById = state.achievements.associateBy { it.id }
        val canonicalAchievements = XrWorldAchievementCatalog.builtInAchievements().map { definition ->
            val old = oldById.getValue(definition.id)
            val computed = computeAchievementProgress(definition, state)
            definition.copy(
                progress = if (old.unlocked) definition.target else computed.coerceIn(0, definition.target),
                unlocked = old.unlocked,
                unlockedAtMs = old.unlockedAtMs,
            )
        }
        return state.copy(
            highScores = state.highScores.toSortedMap(),
            durationMsByWorld = state.durationMsByWorld.toSortedMap(),
            sessionsByWorld = state.sessionsByWorld.toSortedMap(),
            playedDayEpochs = state.playedDayEpochs.distinct().sorted(),
            achievements = canonicalAchievements,
            toastHistory = emptyList(),
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val ACHIEVEMENT_COUNT: Int = XrWorldAchievementCatalog.ACHIEVEMENT_COUNT
        const val WORLD_COUNT: Int = XrWorldCatalog.WORLD_COUNT
        const val TOAST_BUFFER_CAPACITY: Int = 64
        const val TOAST_HISTORY_LIMIT: Int = 64

        /** Creates a tracker pre-loaded from a valid JSON snapshot, or null if invalid. */
        @JvmStatic
        @JvmOverloads
        fun fromJson(
            json: String,
            clock: () -> Long = { System.currentTimeMillis() },
        ): SpatialAchievementTracker? {
            if (validateSnapshotJson(json).isNotEmpty()) return null
            val tracker = SpatialAchievementTracker(clock = clock)
            return if (tracker.restoreJson(json) != null) tracker else null
        }

        /** Validates a raw JSON snapshot and returns a list of human-readable errors. */
        @JvmStatic
        fun validateSnapshotJson(json: String): List<String> {
            if (json.isBlank()) return listOf("Snapshot JSON is blank")
            val root = runCatching { TRACKER_JSON.parseToJsonElement(json) }.getOrNull()
                ?: return listOf("Snapshot is not valid JSON")
            if (root !is JsonObject) return listOf("Snapshot root must be a JSON object")
            val obj = root.jsonObject
            if ("schemaVersion" !in obj) return listOf("Missing required field: schemaVersion")
            if ("state" !in obj) return listOf("Missing required field: state")
            val snapshot = parseSnapshot(json)
                ?: return listOf("Snapshot does not match the spatial achievement schema")
            return XrAchievementSnapshotValidator.validate(snapshot)
        }

        private fun parseSnapshot(json: String): XrAchievementSnapshot? = runCatching {
            TRACKER_JSON.decodeFromString<XrAchievementSnapshot>(json)
        }.getOrNull()
    }
}

// ── Snapshot validation ─────────────────────────────────────────────────────

private object XrAchievementSnapshotValidator {
    fun validate(snapshot: XrAchievementSnapshot): List<String> {
        val errors = mutableListOf<String>()
        if (snapshot.schemaVersion != SpatialAchievementTracker.CURRENT_SCHEMA_VERSION) {
            errors += "Unsupported schemaVersion ${snapshot.schemaVersion}; " +
                "expected ${SpatialAchievementTracker.CURRENT_SCHEMA_VERSION}"
        }
        if (snapshot.savedAtMs < 0L) errors += "savedAtMs must be non-negative"
        val state = snapshot.state

        if (state.totalSessions < 0) errors += "totalSessions must be non-negative"
        if (state.totalDurationMs < 0L) errors += "totalDurationMs must be non-negative"
        if (state.totalScore < 0L) errors += "totalScore must be non-negative"

        val knownWorlds = XrWorldCatalog.ALL.map { it.id }.toSet()

        state.highScores.forEach { (worldId, score) ->
            if (worldId !in knownWorlds) errors += "Unknown world id in highScores: $worldId"
            if (score <= 0) errors += "highScores[$worldId] must be positive"
        }
        state.sessionsByWorld.forEach { (worldId, count) ->
            if (worldId !in knownWorlds) errors += "Unknown world id in sessionsByWorld: $worldId"
            if (count <= 0) errors += "sessionsByWorld[$worldId] must be positive"
        }
        state.durationMsByWorld.forEach { (worldId, duration) ->
            if (worldId !in knownWorlds) errors += "Unknown world id in durationMsByWorld: $worldId"
            if (duration <= 0L) errors += "durationMsByWorld[$worldId] must be positive"
        }

        if (state.sessionsByWorld.values.sum() != state.totalSessions) {
            errors += "totalSessions does not equal the sum of sessionsByWorld"
        }
        if (state.durationMsByWorld.values.sum() != state.totalDurationMs) {
            errors += "totalDurationMs does not equal the sum of durationMsByWorld"
        }
        if (state.highScores.keys.any { it !in state.sessionsByWorld }) {
            errors += "highScores contains a world without a recorded session"
        }
        if (state.durationMsByWorld.keys.any { it !in state.sessionsByWorld }) {
            errors += "durationMsByWorld contains a world without a recorded session"
        }
        val maxHighScore = state.highScores.values.maxOrNull() ?: 0
        if (state.totalScore < maxHighScore.toLong()) {
            errors += "totalScore cannot be lower than the highest world score"
        }

        val days = state.playedDayEpochs
        if (days.any { it < 0L }) errors += "playedDayEpochs must be non-negative"
        if (days.distinct().size != days.size) errors += "playedDayEpochs must not contain duplicates"
        if (days != days.sorted()) errors += "playedDayEpochs must be sorted ascending"
        if (days.size > state.totalSessions) {
            errors += "playedDayEpochs cannot contain more days than totalSessions"
        }
        if (state.totalSessions == 0 && days.isNotEmpty()) {
            errors += "playedDayEpochs must be empty when totalSessions is 0"
        }
        if (state.totalSessions > 0 && days.isEmpty()) {
            errors += "playedDayEpochs must not be empty when totalSessions is positive"
        }

        val definitions = XrWorldAchievementCatalog.builtInAchievements()
        val expectedIds = definitions.map { it.id }.toSet()
        val byId = state.achievements.groupBy { it.id }
        if (state.achievements.size != definitions.size) {
            errors += "Expected ${definitions.size} achievements, found ${state.achievements.size}"
        }
        byId.forEach { (id, entries) ->
            if (id !in expectedIds) errors += "Unknown achievement id: $id"
            if (entries.size > 1) errors += "Duplicate achievement id: $id"
        }
        definitions.forEach { definition ->
            val entry = byId[definition.id]?.firstOrNull()
            if (entry == null) {
                errors += "Missing achievement: ${definition.id}"
                return@forEach
            }
            if (entry.worldId != definition.worldId) {
                errors += "Achievement ${definition.id} has wrong worldId '${entry.worldId}'"
            }
            if (entry.target != definition.target) {
                errors += "Achievement ${definition.id} has wrong target ${entry.target}"
            }
            if (entry.progress < 0 || entry.progress > definition.target) {
                errors += "Achievement ${definition.id} progress ${entry.progress} is out of range"
            }
            val computed = computeAchievementProgress(definition, state)
            if (entry.unlocked) {
                if (entry.unlockedAtMs == null) {
                    errors += "Unlocked achievement ${definition.id} is missing unlockedAtMs"
                } else if (entry.unlockedAtMs < 0L) {
                    errors += "Achievement ${definition.id} unlockedAtMs must be non-negative"
                }
                if (computed < definition.target) {
                    errors += "Achievement ${definition.id} is unlocked without meeting its target"
                }
                if (entry.progress != definition.target) {
                    errors += "Unlocked achievement ${definition.id} must report full progress"
                }
            } else {
                if (entry.unlockedAtMs != null) {
                    errors += "Locked achievement ${definition.id} must not have unlockedAtMs"
                }
                if (computed >= definition.target) {
                    errors += "Achievement ${definition.id} meets its target but is still locked"
                }
                if (entry.progress != computed.coerceIn(0, definition.target)) {
                    errors += "Achievement ${definition.id} progress does not match tracked stats"
                }
            }
        }
        return errors
    }
}

private fun computeAchievementProgress(
    definition: XrAchievement,
    state: XrAchievementTrackerState,
): Int {
    val raw: Long = when (definition.goal) {
        XrAchievementGoal.WORLDS_VISITED -> state.visitedWorldIds.count { XrWorldCatalog.isKnown(it) }.toLong()
        XrAchievementGoal.WORLD_HIGH_SCORE -> (state.highScores[definition.worldId] ?: 0).toLong()
        XrAchievementGoal.WORLD_TOTAL_MINUTES ->
            (state.durationMsByWorld[definition.worldId] ?: 0L) / XrAchievementTrackerState.MILLIS_PER_MINUTE
        XrAchievementGoal.WORLD_SESSION_COUNT -> (state.sessionsByWorld[definition.worldId] ?: 0).toLong()
        XrAchievementGoal.PLAY_STREAK_DAYS -> state.longestStreakDays.toLong()
    }
    return raw.coerceIn(0L, definition.target.coerceAtLeast(1).toLong()).toInt()
}
