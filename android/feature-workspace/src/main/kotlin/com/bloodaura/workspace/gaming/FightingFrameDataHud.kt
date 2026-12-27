package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs

// ── Frame timing constants ──────────────────────────────────────────────────

/**
 * Fighting-game frame clock (60 fps) mapped onto the 120 Hz XREAL Aura
 * Micro-OLED scanout. One 60 fps game tick always spans exactly two 120 Hz
 * display sub-frames (16.67 ms / 8.33 ms).
 */
object FrameTiming {
    const val GAME_FPS: Int = 60
    const val DISPLAY_HZ: Int = 120
    const val SUBFRAMES_PER_FRAME: Int = DISPLAY_HZ / GAME_FPS

    const val FRAME_MS_60: Double = 1000.0 / GAME_FPS
    const val SUBFRAME_MS_120: Double = 1000.0 / DISPLAY_HZ

    const val FRAME_NS_60: Double = 1_000_000_000.0 / GAME_FPS
    const val SUBFRAME_NS_120: Double = 1_000_000_000.0 / DISPLAY_HZ

    fun ticksToMs(ticks: Int): Double = ticks * FRAME_MS_60

    fun ticksToMs(ticks: Double): Double = ticks * FRAME_MS_60

    fun subframesToMs(subframes: Int): Double = subframes * SUBFRAME_MS_120

    fun ticksToSubframes(ticks: Int): Int = ticks * SUBFRAMES_PER_FRAME

    fun subframesToTicks(subframes: Int): Int = subframes / SUBFRAMES_PER_FRAME

    fun ticksToSubframeIndex(ticks: Int): Int = ticks * SUBFRAMES_PER_FRAME

    fun nsToTicks(ns: Long): Double = ns / FRAME_NS_60

    fun nsToSubframes(ns: Long): Double = ns / SUBFRAME_NS_120
}

// ── Move frame data ─────────────────────────────────────────────────────────

/** Guard height required to block a move. */
@Serializable
enum class GuardHeight {
    HIGH,
    MID,
    LOW,
    OVERHEAD,
    UNBLOCKABLE,
}

/** One attack in a character's training movelist. */
@Serializable
data class MoveFrameData(
    val id: String,
    val name: String,
    val notation: String,
    val startupFrames: Int,
    val activeFrames: Int,
    val recoveryFrames: Int,
    val onHitAdvantage: Int,
    val onBlockAdvantage: Int,
    val damage: Int,
    val cancelType: String = "NONE",
    val guardHeight: GuardHeight = GuardHeight.MID,
) {
    /** Total 60 fps duration from first startup tick through last recovery tick. */
    val totalFrames: Int
        get() = startupFrames + activeFrames + recoveryFrames

    val isPlusOnBlock: Boolean get() = onBlockAdvantage > 0
    val isMinusOnBlock: Boolean get() = onBlockAdvantage < 0

    /** Safe-on-block threshold (roughly ≤ -3f is punishable by a 4f jab). */
    val isSafeOnBlock: Boolean get() = onBlockAdvantage >= -3

    val totalDurationMs: Double get() = FrameTiming.ticksToMs(totalFrames)

    fun isValid(): Boolean =
        id.isNotBlank() &&
            name.isNotBlank() &&
            startupFrames >= 1 &&
            activeFrames >= 1 &&
            recoveryFrames >= 0 &&
            damage >= 0
}

// ── Built-in Shoto archetype movelist ───────────────────────────────────────

private val SHOTO_ARCHETYPE_MOVES: List<MoveFrameData> = listOf(
    MoveFrameData(
        id = "5lp",
        name = "Standing Light Punch",
        notation = "5LP",
        startupFrames = 4,
        activeFrames = 2,
        recoveryFrames = 8,
        onHitAdvantage = 4,
        onBlockAdvantage = 0,
        damage = 30,
        cancelType = "CHAIN_SPECIAL_SUPER",
        guardHeight = GuardHeight.HIGH,
    ),
    MoveFrameData(
        id = "2lp",
        name = "Crouching Light Punch",
        notation = "2LP",
        startupFrames = 4,
        activeFrames = 2,
        recoveryFrames = 9,
        onHitAdvantage = 4,
        onBlockAdvantage = -2,
        damage = 30,
        cancelType = "CHAIN_SPECIAL_SUPER",
        guardHeight = GuardHeight.MID,
    ),
    MoveFrameData(
        id = "5mp",
        name = "Standing Medium Punch",
        notation = "5MP",
        startupFrames = 6,
        activeFrames = 3,
        recoveryFrames = 12,
        onHitAdvantage = 6,
        onBlockAdvantage = -3,
        damage = 60,
        cancelType = "SPECIAL_SUPER",
        guardHeight = GuardHeight.HIGH,
    ),
    MoveFrameData(
        id = "2mk",
        name = "Crouching Medium Kick",
        notation = "2MK",
        startupFrames = 7,
        activeFrames = 3,
        recoveryFrames = 15,
        onHitAdvantage = 3,
        onBlockAdvantage = -5,
        damage = 60,
        cancelType = "SPECIAL_SUPER",
        guardHeight = GuardHeight.LOW,
    ),
    MoveFrameData(
        id = "5hp",
        name = "Standing Heavy Punch",
        notation = "5HP",
        startupFrames = 9,
        activeFrames = 3,
        recoveryFrames = 18,
        onHitAdvantage = 5,
        onBlockAdvantage = -5,
        damage = 90,
        cancelType = "SPECIAL_SUPER",
        guardHeight = GuardHeight.HIGH,
    ),
    MoveFrameData(
        id = "2hp",
        name = "Crouching Heavy Punch",
        notation = "2HP",
        startupFrames = 8,
        activeFrames = 4,
        recoveryFrames = 22,
        onHitAdvantage = 4,
        onBlockAdvantage = -9,
        damage = 80,
        cancelType = "SPECIAL_SUPER",
        guardHeight = GuardHeight.MID,
    ),
    MoveFrameData(
        id = "5hk",
        name = "Standing Heavy Kick",
        notation = "5HK",
        startupFrames = 10,
        activeFrames = 4,
        recoveryFrames = 21,
        onHitAdvantage = 4,
        onBlockAdvantage = -8,
        damage = 100,
        cancelType = "SPECIAL_SUPER",
        guardHeight = GuardHeight.HIGH,
    ),
    MoveFrameData(
        id = "6mk",
        name = "Overhead Kick",
        notation = "6MK",
        startupFrames = 18,
        activeFrames = 3,
        recoveryFrames = 20,
        onHitAdvantage = 2,
        onBlockAdvantage = -4,
        damage = 70,
        cancelType = "NONE",
        guardHeight = GuardHeight.OVERHEAD,
    ),
    MoveFrameData(
        id = "2hk",
        name = "Low Sweep",
        notation = "2HK",
        startupFrames = 8,
        activeFrames = 4,
        recoveryFrames = 22,
        onHitAdvantage = -2,
        onBlockAdvantage = -11,
        damage = 90,
        cancelType = "NONE",
        guardHeight = GuardHeight.LOW,
    ),
    MoveFrameData(
        id = "hadoken",
        name = "Hadoken",
        notation = "236P",
        startupFrames = 11,
        activeFrames = 1,
        recoveryFrames = 28,
        onHitAdvantage = 2,
        onBlockAdvantage = -6,
        damage = 60,
        cancelType = "SUPER",
        guardHeight = GuardHeight.MID,
    ),
    MoveFrameData(
        id = "shoryuken",
        name = "Shoryuken",
        notation = "623P",
        startupFrames = 4,
        activeFrames = 4,
        recoveryFrames = 32,
        onHitAdvantage = 5,
        onBlockAdvantage = -22,
        damage = 110,
        cancelType = "SUPER",
        guardHeight = GuardHeight.MID,
    ),
    MoveFrameData(
        id = "tatsu",
        name = "Tatsu Spin Kick",
        notation = "214K",
        startupFrames = 8,
        activeFrames = 4,
        recoveryFrames = 18,
        onHitAdvantage = 1,
        onBlockAdvantage = -7,
        damage = 70,
        cancelType = "SUPER",
        guardHeight = GuardHeight.MID,
    ),
    MoveFrameData(
        id = "shinku_hadoken",
        name = "Shinku Hadoken",
        notation = "236236P",
        startupFrames = 7,
        activeFrames = 3,
        recoveryFrames = 30,
        onHitAdvantage = 6,
        onBlockAdvantage = -8,
        damage = 180,
        cancelType = "NONE",
        guardHeight = GuardHeight.MID,
    ),
    MoveFrameData(
        id = "command_grab",
        name = "Soul Drain",
        notation = "63214K",
        startupFrames = 8,
        activeFrames = 2,
        recoveryFrames = 28,
        onHitAdvantage = 10,
        onBlockAdvantage = 0,
        damage = 120,
        cancelType = "NONE",
        guardHeight = GuardHeight.UNBLOCKABLE,
    ),
)

/**
 * Built-in tournament training movelist covering all five [GuardHeight]
 * values and the standard Shoto archetype toolkit. Exposed as a read-only
 * [List] so it can be passed directly into the engine or punish solver.
 */
object ShotoArchetypeMoves : List<MoveFrameData> by SHOTO_ARCHETYPE_MOVES {
    val moves: List<MoveFrameData> get() = SHOTO_ARCHETYPE_MOVES

    val byId: Map<String, MoveFrameData> get() = SHOTO_ARCHETYPE_MOVES.associateBy { it.id }

    fun find(id: String): MoveFrameData? = SHOTO_ARCHETYPE_MOVES.firstOrNull { it.id == id }
}

// ── Frame-bar strip generator ───────────────────────────────────────────────

/** Colour-coded cell kinds for the frame-data timeline. */
enum class FrameCellKind(val label: String, val colorArgb: Long) {
    STARTUP("Startup", 0xFF38BDF8L),
    ACTIVE("Active", 0xFFFF3B5CL),
    RECOVERY("Recovery", 0xFFF5B942L),
    ADVANTAGE_PLUS("Plus on Block", 0xFF34D399L),
    ADVANTAGE_MINUS("Minus on Block", 0xFFA78BFAL),
}

/**
 * One timeline cell on either the 60 fps game grid or the 120 Hz display grid.
 *
 * @property kind colour-coded phase of the move.
 * @property tick60 60 fps tick index (for 120 Hz cells this is `subframe120 / 2`).
 * @property subframe120 120 Hz display sub-frame index.
 * @property startMs cell start on the shared millisecond timeline.
 * @property endMs cell end on the shared millisecond timeline.
 * @property rateHz grid this cell was generated on (60 or 120).
 */
data class FrameBarCell(
    val kind: FrameCellKind,
    val tick60: Int,
    val subframe120: Int,
    val startMs: Double,
    val endMs: Double,
    val rateHz: Int,
) {
    val durationMs: Double get() = endMs - startMs
}

/** Full 60 fps and 120 Hz frame timeline for a single move. */
data class FrameBarStrip(
    val moveId: String,
    val cells60: List<FrameBarCell>,
    val cells120: List<FrameBarCell>,
    val totalFrames60: Int,
    val totalSubframes120: Int,
    val totalDurationMs: Double,
    val advantageFrames: Int,
    val advantageKind: FrameCellKind?,
) {
    val isEmpty: Boolean get() = cells60.isEmpty()

    /** Returns the 120 Hz sub-frame cell active at [timeMs], if any. */
    fun cellAtMs(timeMs: Double): FrameBarCell? =
        cells120.firstOrNull { timeMs >= it.startMs && timeMs < it.endMs }

    /** Returns the 120 Hz sub-frame cell for [subframe], if in range. */
    fun cellAtSubframe(subframe: Int): FrameBarCell? =
        cells120.getOrNull(subframe)

    /** Returns the 60 fps cell for [tick], if in range. */
    fun cellAtTick(tick: Int): FrameBarCell? =
        cells60.getOrNull(tick)
}

/** Generates colour-coded 60 fps / 120 Hz frame-bar strips from move data. */
object FrameBarGenerator {

    /**
     * Builds a frame timeline: startup → active → recovery → advantage tail.
     * The tail uses [MoveFrameData.onBlockAdvantage] when [useBlockAdvantage]
     * is true, otherwise [MoveFrameData.onHitAdvantage]. Positive advantage
     * emits [FrameCellKind.ADVANTAGE_PLUS] cells, negative emits
     * [FrameCellKind.ADVANTAGE_MINUS] cells, and zero emits no tail cells.
     */
    fun generate(
        move: MoveFrameData,
        useBlockAdvantage: Boolean = true,
    ): FrameBarStrip {
        val startup = move.startupFrames.coerceAtLeast(0)
        val active = move.activeFrames.coerceAtLeast(0)
        val recovery = move.recoveryFrames.coerceAtLeast(0)
        val rawAdvantage = if (useBlockAdvantage) move.onBlockAdvantage else move.onHitAdvantage
        val advantageTicks = abs(rawAdvantage)
        val advantageKind = when {
            rawAdvantage > 0 -> FrameCellKind.ADVANTAGE_PLUS
            rawAdvantage < 0 -> FrameCellKind.ADVANTAGE_MINUS
            else -> null
        }

        val kinds = ArrayList<FrameCellKind>(startup + active + recovery + advantageTicks)
        repeat(startup) { kinds += FrameCellKind.STARTUP }
        repeat(active) { kinds += FrameCellKind.ACTIVE }
        repeat(recovery) { kinds += FrameCellKind.RECOVERY }
        if (advantageKind != null) repeat(advantageTicks) { kinds += advantageKind }

        val cells60 = kinds.mapIndexed { tick, kind ->
            FrameBarCell(
                kind = kind,
                tick60 = tick,
                subframe120 = FrameTiming.ticksToSubframeIndex(tick),
                startMs = FrameTiming.ticksToMs(tick),
                endMs = FrameTiming.ticksToMs(tick + 1),
                rateHz = FrameTiming.GAME_FPS,
            )
        }

        val cells120 = kinds.flatMapIndexed { tick, kind ->
            (0 until FrameTiming.SUBFRAMES_PER_FRAME).map { half ->
                val subframe = FrameTiming.ticksToSubframeIndex(tick) + half
                FrameBarCell(
                    kind = kind,
                    tick60 = tick,
                    subframe120 = subframe,
                    startMs = FrameTiming.subframesToMs(subframe),
                    endMs = FrameTiming.subframesToMs(subframe + 1),
                    rateHz = FrameTiming.DISPLAY_HZ,
                )
            }
        }

        return FrameBarStrip(
            moveId = move.id,
            cells60 = cells60,
            cells120 = cells120,
            totalFrames60 = kinds.size,
            totalSubframes120 = cells120.size,
            totalDurationMs = FrameTiming.ticksToMs(kinds.size),
            advantageFrames = rawAdvantage,
            advantageKind = advantageKind,
        )
    }
}

// ── Punish solver ───────────────────────────────────────────────────────────

/** One guaranteed punish option, ranked by damage. */
data class PunishOption(
    val move: MoveFrameData,
    val blockedAdvantage: Int,
    val punishWindowFrames: Int,
    val startupFrames: Int,
    val damage: Int,
    val spareFrames: Int,
) {
    val moveId: String get() = move.id
    val isGuaranteed: Boolean get() = startupFrames <= punishWindowFrames
}

/** Finds every move that can punish a blocked opponent move. */
object PunishSolver {

    /**
     * Given the opponent's blocked `onBlockAdvantage` (e.g. `-7`), returns
     * every move whose `startupFrames <= -onBlockAdvantage`, sorted by damage
     * descending (ties broken by faster startup, then move id).
     */
    fun findPunishes(
        opponentOnBlockAdvantage: Int,
        moves: List<MoveFrameData>,
    ): List<PunishOption> {
        val window = -opponentOnBlockAdvantage
        if (window <= 0) return emptyList()
        return moves
            .asSequence()
            .filter { it.isValid() && it.startupFrames <= window }
            .map { move ->
                PunishOption(
                    move = move,
                    blockedAdvantage = opponentOnBlockAdvantage,
                    punishWindowFrames = window,
                    startupFrames = move.startupFrames,
                    damage = move.damage,
                    spareFrames = window - move.startupFrames,
                )
            }
            .sortedWith(
                compareByDescending<PunishOption> { it.damage }
                    .thenBy { it.startupFrames }
                    .thenBy { it.moveId },
            )
            .toList()
    }

    /** Convenience overload taking the blocked opponent move directly. */
    fun findPunishes(
        blockedMove: MoveFrameData,
        moves: List<MoveFrameData>,
    ): List<PunishOption> = findPunishes(blockedMove.onBlockAdvantage, moves)

    /** Best (highest-damage) guaranteed punish, or null when none exists. */
    fun bestPunish(
        opponentOnBlockAdvantage: Int,
        moves: List<MoveFrameData>,
    ): PunishOption? = findPunishes(opponentOnBlockAdvantage, moves).firstOrNull()
}

// ── Frame-trap classifier ───────────────────────────────────────────────────

enum class ChainClassification(val label: String) {
    TRUE_BLOCKSTRING("True Blockstring"),
    FRAME_TRAP("Frame Trap"),
    INTERRUPTIBLE("Interruptible"),
}

/** Result of classifying the gap between two chained moves. */
data class FrameTrapResult(
    val classification: ChainClassification,
    val gapFrames: Int,
    val opponentJabStartupFrames: Int = FrameTrapCalculator.DEFAULT_JAB_STARTUP_FRAMES,
    val firstMoveName: String? = null,
    val secondMoveName: String? = null,
) {
    val isTrueBlockstring: Boolean get() = classification == ChainClassification.TRUE_BLOCKSTRING
    val isFrameTrap: Boolean get() = classification == ChainClassification.FRAME_TRAP
    val canBeInterruptedByJab: Boolean get() = classification == ChainClassification.INTERRUPTIBLE

    val summary: String
        get() {
            val chain = if (firstMoveName != null && secondMoveName != null) {
                "$firstMoveName → $secondMoveName · "
            } else {
                ""
            }
            val detail = when (classification) {
                ChainClassification.TRUE_BLOCKSTRING ->
                    "0f gap — opponent remains in blockstun"
                ChainClassification.FRAME_TRAP ->
                    "${gapFrames}f gap — opponent cannot interrupt with a ${opponentJabStartupFrames}f jab"
                ChainClassification.INTERRUPTIBLE ->
                    "${gapFrames}f gap — opponent can interrupt with a ${opponentJabStartupFrames}f jab"
            }
            return chain + detail
        }
}

/** Classifies chained-move gaps into blockstrings, frame traps and gaps. */
object FrameTrapCalculator {
    const val DEFAULT_JAB_STARTUP_FRAMES: Int = 4
    const val MAX_FRAME_TRAP_GAP_FRAMES: Int = 3

    /**
     * Gap ≤ 0 → [ChainClassification.TRUE_BLOCKSTRING];
     * gap 1..3 → [ChainClassification.FRAME_TRAP];
     * gap ≥ opponent's jab startup (4f by default) → [ChainClassification.INTERRUPTIBLE].
     */
    fun classify(
        gapFrames: Int,
        opponentJabStartupFrames: Int = DEFAULT_JAB_STARTUP_FRAMES,
    ): FrameTrapResult {
        val jab = opponentJabStartupFrames.coerceAtLeast(1)
        val classification = when {
            gapFrames <= 0 -> ChainClassification.TRUE_BLOCKSTRING
            gapFrames < jab -> ChainClassification.FRAME_TRAP
            else -> ChainClassification.INTERRUPTIBLE
        }
        return FrameTrapResult(
            classification = classification,
            gapFrames = gapFrames.coerceAtLeast(0),
            opponentJabStartupFrames = jab,
        )
    }

    /** Classifies a chain between two concrete moves, attaching their names. */
    fun classify(
        first: MoveFrameData,
        second: MoveFrameData,
        gapFrames: Int,
        opponentJabStartupFrames: Int = DEFAULT_JAB_STARTUP_FRAMES,
    ): FrameTrapResult = classify(gapFrames, opponentJabStartupFrames).copy(
        firstMoveName = first.notation.ifBlank { first.name },
        secondMoveName = second.notation.ifBlank { second.name },
    )
}

// ── Combo link & hit-confirm trainer ────────────────────────────────────────

enum class LinkGrade(val label: String, val colorArgb: Long) {
    PERFECT_1F("Perfect 1F", 0xFF34D399L),
    EARLY("Early", 0xFF38BDF8L),
    LATE("Late", 0xFFF5B942L),
    DROPPED("Dropped", 0xFFFF3B5CL),
}

/** One graded button-press attempt against an expected link timestamp (ns). */
data class ComboLinkAttempt(
    val sequenceIndex: Int,
    val label: String,
    val expectedTimeNs: Long,
    val actualTimeNs: Long?,
    val errorNs: Long,
    val errorMs: Double,
    val errorFrames: Double,
    val grade: LinkGrade,
) {
    val isSuccess: Boolean get() = grade != LinkGrade.DROPPED
    val isPerfect: Boolean get() = grade == LinkGrade.PERFECT_1F
}

/**
 * Records live button press timestamps in nanoseconds and grades each attempt
 * against the expected link timing. Negative error = early, positive = late.
 */
class ComboLinkTrainer(
    val rollingWindowSize: Int = DEFAULT_ROLLING_WINDOW,
    val perfectToleranceFrames: Double = DEFAULT_PERFECT_TOLERANCE_FRAMES,
    val earlyToleranceFrames: Double = DEFAULT_EARLY_TOLERANCE_FRAMES,
    val lateToleranceFrames: Double = DEFAULT_LATE_TOLERANCE_FRAMES,
    val maxHistory: Int = DEFAULT_MAX_HISTORY,
) {
    private val history = mutableListOf<ComboLinkAttempt>()
    var armedExpectedNs: Long? = null
        private set
    var armedLabel: String = ""
        private set
    private var sequenceCounter: Int = 0

    val attempts: List<ComboLinkAttempt> get() = history.toList()

    val isArmed: Boolean get() = armedExpectedNs != null

    /** Arms the trainer to grade the next [press] against [expectedNs]. */
    fun arm(expectedNs: Long, label: String = "") {
        armedExpectedNs = expectedNs
        armedLabel = label
    }

    fun disarm() {
        armedExpectedNs = null
        armedLabel = ""
    }

    /** Grades [actualNs] against [expectedNs] without recording it. */
    fun gradeLink(
        expectedNs: Long,
        actualNs: Long?,
        label: String = "",
        sequenceIndex: Int = 0,
    ): ComboLinkAttempt {
        if (actualNs == null) {
            return ComboLinkAttempt(
                sequenceIndex = sequenceIndex,
                label = label,
                expectedTimeNs = expectedNs,
                actualTimeNs = null,
                errorNs = 0L,
                errorMs = 0.0,
                errorFrames = 0.0,
                grade = LinkGrade.DROPPED,
            )
        }
        val errorNs = actualNs - expectedNs
        val errorMs = errorNs / 1_000_000.0
        val errorFrames = errorMs / FrameTiming.FRAME_MS_60
        val grade = when {
            abs(errorFrames) <= perfectToleranceFrames -> LinkGrade.PERFECT_1F
            errorFrames < 0.0 && abs(errorFrames) <= earlyToleranceFrames -> LinkGrade.EARLY
            errorFrames > 0.0 && errorFrames <= lateToleranceFrames -> LinkGrade.LATE
            else -> LinkGrade.DROPPED
        }
        return ComboLinkAttempt(
            sequenceIndex = sequenceIndex,
            label = label,
            expectedTimeNs = expectedNs,
            actualTimeNs = actualNs,
            errorNs = errorNs,
            errorMs = errorMs,
            errorFrames = errorFrames,
            grade = grade,
        )
    }

    /** Grades and appends an attempt to the rolling history. */
    fun record(
        expectedNs: Long,
        actualNs: Long?,
        label: String = "",
    ): ComboLinkAttempt {
        val attempt = gradeLink(
            expectedNs = expectedNs,
            actualNs = actualNs,
            label = label,
            sequenceIndex = ++sequenceCounter,
        )
        history += attempt
        if (history.size > maxHistory.coerceAtLeast(1)) {
            history.removeAt(0)
        }
        return attempt
    }

    /**
     * Records a live button press (ns). If a link is armed, grades it and
     * disarms; otherwise returns null without changing state.
     */
    fun press(timestampNs: Long): ComboLinkAttempt? {
        val expected = armedExpectedNs ?: return null
        val label = armedLabel
        disarm()
        return record(expectedNs = expected, actualNs = timestampNs, label = label)
    }

    /** Marks the currently armed link as dropped (no button press arrived). */
    fun recordDrop(): ComboLinkAttempt? {
        val expected = armedExpectedNs ?: return null
        val label = armedLabel
        disarm()
        return record(expectedNs = expected, actualNs = null, label = label)
    }

    fun reset() {
        history.clear()
        sequenceCounter = 0
        disarm()
    }

    private fun recentWindow(window: Int): List<ComboLinkAttempt> =
        history.takeLast(window.coerceAtLeast(1))

    /** Rolling execution success rate % (any grade other than DROPPED). */
    fun successRatePercent(window: Int = rollingWindowSize): Double {
        val slice = recentWindow(window)
        if (slice.isEmpty()) return 0.0
        return slice.count { it.isSuccess } * 100.0 / slice.size
    }

    /** Rolling perfect-1F rate % over the last [window] attempts. */
    fun perfectRatePercent(window: Int = rollingWindowSize): Double {
        val slice = recentWindow(window)
        if (slice.isEmpty()) return 0.0
        return slice.count { it.isPerfect } * 100.0 / slice.size
    }

    /** Rolling average signed timing error (ms) across non-dropped attempts. */
    fun averageErrorMs(window: Int = rollingWindowSize): Double {
        val slice = recentWindow(window).filter { it.isSuccess }
        if (slice.isEmpty()) return 0.0
        return slice.sumOf { it.errorMs } / slice.size
    }

    companion object {
        const val DEFAULT_ROLLING_WINDOW: Int = 20
        const val DEFAULT_PERFECT_TOLERANCE_FRAMES: Double = 0.5
        const val DEFAULT_EARLY_TOLERANCE_FRAMES: Double = 3.0
        const val DEFAULT_LATE_TOLERANCE_FRAMES: Double = 3.0
        const val DEFAULT_MAX_HISTORY: Int = 500
    }
}

// ── JSON movelist import / export ───────────────────────────────────────────

/** Versioned envelope used for custom movelist JSON export. */
@Serializable
data class MovelistEnvelope(
    val schemaVersion: Int = 1,
    val name: String = "Blood Aura Custom Movelist",
    val moves: List<MoveFrameData> = emptyList(),
)

/** JSON codec for custom fighting-game movelists. */
object MovelistJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = false
    }

    fun encode(
        moves: List<MoveFrameData>,
        name: String = "Blood Aura Custom Movelist",
    ): String = json.encodeToString(
        MovelistEnvelope(schemaVersion = 1, name = name, moves = moves),
    )

    fun encodeList(moves: List<MoveFrameData>): String = json.encodeToString(moves)

    /**
     * Decodes either a [MovelistEnvelope] object or a bare JSON array of
     * [MoveFrameData]. Validates every move and rejects duplicate ids.
     */
    fun decode(raw: String): List<MoveFrameData> {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Movelist JSON is empty" }
        val moves = if (trimmed.startsWith("[")) {
            json.decodeFromString<List<MoveFrameData>>(trimmed)
        } else {
            json.decodeFromString<MovelistEnvelope>(trimmed).moves
        }
        val invalid = moves.firstOrNull { !it.isValid() }
        require(invalid == null) { "Invalid move frame data: ${invalid?.id}" }
        require(moves.map { it.id }.toSet().size == moves.size) { "Duplicate move ids" }
        return moves
    }

    fun decodeOrNull(raw: String): List<MoveFrameData>? =
        runCatching { decode(raw) }.getOrNull()
}

// ── HUD state + engine ──────────────────────────────────────────────────────

/** Complete floating frame-data HUD snapshot exposed by the engine. */
data class FrameDataHudState(
    val enabled: Boolean = true,
    val moves: List<MoveFrameData> = ShotoArchetypeMoves.moves,
    val selectedMove: MoveFrameData? = moves.firstOrNull(),
    val frameBar: FrameBarStrip? = selectedMove?.let { FrameBarGenerator.generate(it) },
    val blockedAdvantage: Int = DEFAULT_BLOCKED_ADVANTAGE,
    val punishOptions: List<PunishOption> = PunishSolver.findPunishes(blockedAdvantage, moves),
    val lastFrameTrap: FrameTrapResult? = null,
    val lastAttempt: ComboLinkAttempt? = null,
    val recentAttempts: List<ComboLinkAttempt> = emptyList(),
    val rollingSuccessRatePercent: Double = 0.0,
    val rollingPerfectRatePercent: Double = 0.0,
    val armedExpectedNs: Long? = null,
    val armedLabel: String = "",
    val customMovelistLoaded: Boolean = false,
    val statusMessage: String = "Shoto archetype movelist loaded",
) {
    val bestPunish: PunishOption? get() = punishOptions.firstOrNull()

    val hasPunish: Boolean get() = punishOptions.isNotEmpty()

    companion object {
        const val DEFAULT_BLOCKED_ADVANTAGE: Int = -7
        const val RECENT_ATTEMPT_LIMIT: Int = 20
    }
}

/**
 * Frame-data overlay and combo-trainer engine for XREAL Aura. Owns the
 * selected move frame bar, punish solver, frame-trap classification, combo
 * link timing stats and custom JSON movelist state.
 */
class FightingFrameDataEngine(
    initialMoves: List<MoveFrameData> = ShotoArchetypeMoves.moves,
    private val clockNs: () -> Long = { System.nanoTime() },
    val trainer: ComboLinkTrainer = ComboLinkTrainer(),
) {
    private val _state = MutableStateFlow(buildState(initialMoves))
    val state: StateFlow<FrameDataHudState> = _state

    val current: FrameDataHudState get() = _state.value

    private fun update(transform: (FrameDataHudState) -> FrameDataHudState): FrameDataHudState {
        val next = transform(_state.value)
        _state.value = next
        return next
    }

    private fun buildState(
        moves: List<MoveFrameData>,
        previous: FrameDataHudState? = null,
        customLoaded: Boolean = previous?.customMovelistLoaded ?: false,
        status: String = previous?.statusMessage ?: "Shoto archetype movelist loaded",
    ): FrameDataHudState {
        val cleaned = moves.filter { it.isValid() }.distinctBy { it.id }
        val keepSelectedId = previous?.selectedMove?.id
        val selected = cleaned.firstOrNull { it.id == keepSelectedId } ?: cleaned.firstOrNull()
        val blockedAdvantage = previous?.blockedAdvantage ?: FrameDataHudState.DEFAULT_BLOCKED_ADVANTAGE
        return FrameDataHudState(
            enabled = previous?.enabled ?: true,
            moves = cleaned,
            selectedMove = selected,
            frameBar = selected?.let { FrameBarGenerator.generate(it) },
            blockedAdvantage = blockedAdvantage,
            punishOptions = PunishSolver.findPunishes(blockedAdvantage, cleaned),
            lastFrameTrap = previous?.lastFrameTrap,
            lastAttempt = previous?.lastAttempt,
            recentAttempts = previous?.recentAttempts ?: emptyList(),
            rollingSuccessRatePercent = trainer.successRatePercent(),
            rollingPerfectRatePercent = trainer.perfectRatePercent(),
            armedExpectedNs = trainer.armedExpectedNs,
            armedLabel = trainer.armedLabel,
            customMovelistLoaded = customLoaded,
            statusMessage = status,
        )
    }

    // ── HUD / move selection ────────────────────────────────────────────────

    fun setHudVisible(enabled: Boolean): FrameDataHudState =
        update { it.copy(enabled = enabled) }

    fun toggleHud(): FrameDataHudState = update { it.copy(enabled = !it.enabled) }

    fun selectMove(moveId: String): FrameDataHudState {
        val state = _state.value
        val move = state.moves.firstOrNull { it.id == moveId }
            ?: return update { it.copy(statusMessage = "Move not found: $moveId") }
        return update {
            it.copy(
                selectedMove = move,
                frameBar = FrameBarGenerator.generate(move),
                statusMessage = "Selected ${move.notation.ifBlank { move.name }}",
            )
        }
    }

    fun generateFrameBar(moveId: String, useBlockAdvantage: Boolean = true): FrameBarStrip? {
        val move = _state.value.moves.firstOrNull { it.id == moveId } ?: return null
        return FrameBarGenerator.generate(move, useBlockAdvantage)
    }

    // ── Punish solver + frame trap ──────────────────────────────────────────

    fun setBlockedAdvantage(opponentOnBlockAdvantage: Int): FrameDataHudState =
        update {
            it.copy(
                blockedAdvantage = opponentOnBlockAdvantage,
                punishOptions = PunishSolver.findPunishes(opponentOnBlockAdvantage, it.moves),
                statusMessage = "Punish window ${(-opponentOnBlockAdvantage).coerceAtLeast(0)}f",
            )
        }

    fun evaluateBlockedMove(moveId: String): FrameDataHudState {
        val move = _state.value.moves.firstOrNull { it.id == moveId }
            ?: return update { it.copy(statusMessage = "Move not found: $moveId") }
        val next = setBlockedAdvantage(move.onBlockAdvantage)
        return update {
            next.copy(statusMessage = "${move.notation.ifBlank { move.name }} blocked (${signed(move.onBlockAdvantage)})")
        }
    }

    fun classifyGap(
        gapFrames: Int,
        opponentJabStartupFrames: Int = FrameTrapCalculator.DEFAULT_JAB_STARTUP_FRAMES,
    ): FrameTrapResult {
        val result = FrameTrapCalculator.classify(gapFrames, opponentJabStartupFrames)
        update { it.copy(lastFrameTrap = result) }
        return result
    }

    fun evaluateFrameTrap(
        firstMoveId: String,
        secondMoveId: String,
        gapFrames: Int,
        opponentJabStartupFrames: Int = FrameTrapCalculator.DEFAULT_JAB_STARTUP_FRAMES,
    ): FrameTrapResult? {
        val state = _state.value
        val first = state.moves.firstOrNull { it.id == firstMoveId } ?: return null
        val second = state.moves.firstOrNull { it.id == secondMoveId } ?: return null
        val result = FrameTrapCalculator.classify(first, second, gapFrames, opponentJabStartupFrames)
        update { it.copy(lastFrameTrap = result) }
        return result
    }

    // ── Combo link trainer ──────────────────────────────────────────────────

    fun armLink(expectedNs: Long, label: String = ""): FrameDataHudState {
        trainer.arm(expectedNs, label)
        return update {
            it.copy(armedExpectedNs = expectedNs, armedLabel = label)
        }
    }

    /** Arms the next link [delayFrames] from the engine's nanosecond clock. */
    fun armLinkFromNow(delayFrames: Int, label: String = ""): FrameDataHudState =
        armLink(clockNs() + (delayFrames * FrameTiming.FRAME_NS_60).toLong(), label)

    fun recordPress(timestampNs: Long): ComboLinkAttempt? {
        val attempt = trainer.press(timestampNs) ?: return null
        syncTraining(attempt)
        return attempt
    }

    fun recordLinkAttempt(
        expectedNs: Long,
        actualNs: Long?,
        label: String = "",
    ): ComboLinkAttempt {
        val attempt = trainer.record(expectedNs, actualNs, label)
        syncTraining(attempt)
        return attempt
    }

    fun recordDrop(): ComboLinkAttempt? {
        val attempt = trainer.recordDrop() ?: return null
        syncTraining(attempt)
        return attempt
    }

    fun resetTrainingStats(): FrameDataHudState {
        trainer.reset()
        return update {
            it.copy(
                lastAttempt = null,
                recentAttempts = emptyList(),
                rollingSuccessRatePercent = 0.0,
                rollingPerfectRatePercent = 0.0,
                armedExpectedNs = null,
                armedLabel = "",
            )
        }
    }

    private fun syncTraining(attempt: ComboLinkAttempt) {
        update {
            it.copy(
                lastAttempt = attempt,
                recentAttempts = trainer.attempts.takeLast(FrameDataHudState.RECENT_ATTEMPT_LIMIT),
                rollingSuccessRatePercent = trainer.successRatePercent(),
                rollingPerfectRatePercent = trainer.perfectRatePercent(),
                armedExpectedNs = trainer.armedExpectedNs,
                armedLabel = trainer.armedLabel,
            )
        }
    }

    // ── Movelist management ─────────────────────────────────────────────────

    fun setMoves(
        moves: List<MoveFrameData>,
        customMovelist: Boolean = true,
    ): FrameDataHudState {
        val cleaned = moves.filter { it.isValid() }.distinctBy { it.id }
        return update {
            buildState(
                moves = cleaned,
                previous = it,
                customLoaded = customMovelist,
                status = "Loaded ${cleaned.size} moves",
            )
        }
    }

    fun resetToSampleMovelist(): FrameDataHudState =
        update {
            buildState(
                moves = ShotoArchetypeMoves.moves,
                previous = it,
                customLoaded = false,
                status = "Shoto archetype movelist loaded",
            )
        }

    /** Imports a custom movelist from JSON; returns false on any invalid payload. */
    fun importCustomMovelist(json: String): Boolean {
        val decoded = MovelistJson.decodeOrNull(json)
        if (decoded == null) {
            update { it.copy(statusMessage = "Invalid movelist JSON") }
            return false
        }
        if (decoded.isEmpty()) {
            update { it.copy(statusMessage = "Movelist JSON contains no moves") }
            return false
        }
        setMoves(decoded, customMovelist = true)
        update { it.copy(statusMessage = "Imported ${decoded.size} custom moves") }
        return true
    }

    fun exportCustomMovelist(name: String = "Blood Aura Custom Movelist"): String =
        MovelistJson.encode(_state.value.moves, name)

    private fun signed(value: Int): String = if (value > 0) "+$value" else value.toString()
}
