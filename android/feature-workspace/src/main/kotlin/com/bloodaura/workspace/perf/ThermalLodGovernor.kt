package com.bloodaura.workspace.perf

import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import kotlin.math.acos
import kotlin.math.roundToInt

/**
 * Thermal pressure tiers reported by XREAL Aura's Snapdragon Reality Elite
 * Compute Puck. Higher tiers shrink the active window budget so the puck can
 * shed render + process load before Android's thermal throttling kicks in.
 */
enum class ThermalPressure(val label: String) {
    NOMINAL("Nominal"),
    MODERATE("Moderate"),
    ELEVATED("Elevated"),
    CRITICAL("Critical"),
    ;

    companion object {
        const val MODERATE_CELSIUS: Float = 40f
        const val ELEVATED_CELSIUS: Float = 44f
        const val CRITICAL_CELSIUS: Float = 47f

        /** Maps a puck skin/SoC temperature reading to a pressure tier. */
        fun fromTemperature(celsius: Float): ThermalPressure = when {
            !celsius.isFinite() -> NOMINAL
            celsius >= CRITICAL_CELSIUS -> CRITICAL
            celsius >= ELEVATED_CELSIUS -> ELEVATED
            celsius >= MODERATE_CELSIUS -> MODERATE
            else -> NOMINAL
        }
    }
}

/**
 * Policy knobs for [ThermalLodGovernor].
 *
 * The per-pressure budgets default to a decreasing ladder derived from the
 * nominal budgets, so a caller that only tunes [fullWindowBudget] /
 * [reducedWindowBudget] still gets sane thermal step-downs:
 *
 * | Pressure | Full | Reduced | Residents |
 * |----------|------|---------|-----------|
 * | NOMINAL  | 5    | 3       | 8         |
 * | MODERATE | 4    | 3       | 7         |
 * | ELEVATED | 2    | 2       | 4         |
 * | CRITICAL | 1    | 1       | 2         |
 *
 * Focused windows and USB-C DP-In realtime streams are always exempt from
 * demotion/hibernation and may overflow the full-rate budget when necessary.
 */
data class LodPolicyConfig(
    /** Width of the head-centered FOV sweet spot in degrees (XREAL Aura = 70°). */
    val fovDegrees: Float = DEFAULT_FOV_DEGREES,
    /** Maximum FULL-rate windows under [ThermalPressure.NOMINAL]. */
    val fullWindowBudget: Int = DEFAULT_FULL_WINDOW_BUDGET,
    /** Maximum extra REDUCED-rate windows under [ThermalPressure.NOMINAL]. */
    val reducedWindowBudget: Int = DEFAULT_REDUCED_WINDOW_BUDGET,
    val moderateFullBudget: Int = (fullWindowBudget * 4) / 5,
    val moderateReducedBudget: Int = reducedWindowBudget,
    val elevatedFullBudget: Int = (fullWindowBudget * 2) / 5,
    val elevatedReducedBudget: Int = (reducedWindowBudget * 2) / 3,
    val criticalFullBudget: Int = fullWindowBudget / 5,
    val criticalReducedBudget: Int = reducedWindowBudget / 3,
    val fullFpsCap: Int = DEFAULT_FULL_FPS_CAP,
    val reducedFpsCap: Int = DEFAULT_REDUCED_FPS_CAP,
    val hibernatedFpsCap: Int = 0,
    /** Ranking bonus retained by an incumbent FULL window to damp LOD thrash. */
    val fullHysteresisBonus: Float = DEFAULT_FULL_HYSTERESIS_BONUS,
    /** Ranking bonus retained by an incumbent REDUCED window to damp LOD thrash. */
    val reducedHysteresisBonus: Float = DEFAULT_REDUCED_HYSTERESIS_BONUS,
    /** Minimum time a window must stay in its current LOD before a promotion applies. */
    val promotionHoldMillis: Long = DEFAULT_PROMOTION_HOLD_MILLIS,
    /** Minimum time a window must stay in its current LOD before a demotion applies. */
    val demotionHoldMillis: Long = DEFAULT_DEMOTION_HOLD_MILLIS,
    /** Consecutive evaluations a promotion must be desired before it applies. */
    val promotionConfirmEvaluations: Int = DEFAULT_PROMOTION_CONFIRM_EVALUATIONS,
    /** Focus recency horizon: focus older than this earns no recency bonus. */
    val recencyWindowMillis: Long = DEFAULT_RECENCY_WINDOW_MILLIS,
) {
    init {
        require(fovDegrees.isFinite() && fovDegrees > 0f && fovDegrees <= 180f) {
            "fovDegrees must be finite and in (0, 180]; was $fovDegrees"
        }
        require(fullWindowBudget >= 0) { "fullWindowBudget must be >= 0" }
        require(reducedWindowBudget >= 0) { "reducedWindowBudget must be >= 0" }
        require(moderateFullBudget >= 0 && moderateReducedBudget >= 0) {
            "MODERATE budgets must be >= 0"
        }
        require(elevatedFullBudget >= 0 && elevatedReducedBudget >= 0) {
            "ELEVATED budgets must be >= 0"
        }
        require(criticalFullBudget >= 0 && criticalReducedBudget >= 0) {
            "CRITICAL budgets must be >= 0"
        }
        require(fullFpsCap >= 0 && reducedFpsCap >= 0 && hibernatedFpsCap >= 0) {
            "FPS caps must be >= 0"
        }
        require(fullHysteresisBonus.isFinite() && fullHysteresisBonus >= 0f) {
            "fullHysteresisBonus must be finite and >= 0"
        }
        require(reducedHysteresisBonus.isFinite() && reducedHysteresisBonus >= 0f) {
            "reducedHysteresisBonus must be finite and >= 0"
        }
        require(promotionHoldMillis >= 0L) { "promotionHoldMillis must be >= 0" }
        require(demotionHoldMillis >= 0L) { "demotionHoldMillis must be >= 0" }
        require(promotionConfirmEvaluations >= 1) { "promotionConfirmEvaluations must be >= 1" }
        require(recencyWindowMillis > 0L) { "recencyWindowMillis must be > 0" }
    }

    /** Full-rate window budget for [pressure]. Never exceeds the next lower tier. */
    fun fullBudgetFor(pressure: ThermalPressure): Int {
        val nominal = fullWindowBudget.coerceAtLeast(0)
        val moderate = moderateFullBudget.coerceIn(0, nominal)
        val elevated = elevatedFullBudget.coerceIn(0, moderate)
        val critical = criticalFullBudget.coerceIn(0, elevated)
        return when (pressure) {
            ThermalPressure.NOMINAL -> nominal
            ThermalPressure.MODERATE -> moderate
            ThermalPressure.ELEVATED -> elevated
            ThermalPressure.CRITICAL -> critical
        }
    }

    /** Reduced-rate window budget for [pressure]. Never exceeds the next lower tier. */
    fun reducedBudgetFor(pressure: ThermalPressure): Int {
        val nominal = reducedWindowBudget.coerceAtLeast(0)
        val moderate = moderateReducedBudget.coerceIn(0, nominal)
        val elevated = elevatedReducedBudget.coerceIn(0, moderate)
        val critical = criticalReducedBudget.coerceIn(0, elevated)
        return when (pressure) {
            ThermalPressure.NOMINAL -> nominal
            ThermalPressure.MODERATE -> moderate
            ThermalPressure.ELEVATED -> elevated
            ThermalPressure.CRITICAL -> critical
        }
    }

    /** Total resident (FULL + REDUCED) window budget for [pressure]. */
    fun activeBudgetFor(pressure: ThermalPressure): Int =
        fullBudgetFor(pressure) + reducedBudgetFor(pressure)

    /** Target frame-rate cap for a resolved LOD. */
    fun fpsCapFor(lod: WindowLod): Int = when (lod) {
        WindowLod.FULL -> fullFpsCap
        WindowLod.REDUCED -> reducedFpsCap
        WindowLod.HIBERNATED -> hibernatedFpsCap
    }

    companion object {
        const val DEFAULT_FOV_DEGREES: Float = 70f
        const val DEFAULT_FULL_WINDOW_BUDGET: Int = 5
        const val DEFAULT_REDUCED_WINDOW_BUDGET: Int = 3
        const val DEFAULT_FULL_FPS_CAP: Int = 120
        const val DEFAULT_REDUCED_FPS_CAP: Int = 60
        const val DEFAULT_FULL_HYSTERESIS_BONUS: Float = 80f
        const val DEFAULT_REDUCED_HYSTERESIS_BONUS: Float = 40f
        const val DEFAULT_PROMOTION_HOLD_MILLIS: Long = 2_500L
        const val DEFAULT_DEMOTION_HOLD_MILLIS: Long = 750L
        const val DEFAULT_PROMOTION_CONFIRM_EVALUATIONS: Int = 2
        const val DEFAULT_RECENCY_WINDOW_MILLIS: Long = 300_000L

        val DEFAULT: LodPolicyConfig = LodPolicyConfig()
    }
}

/**
 * Resolved per-window priority + LOD instruction produced by
 * [ThermalLodGovernor.evaluate].
 *
 * @param windowId id of the [SpatialWindow].
 * @param score raw priority score (higher = more deserving of active/FULL rate).
 * @param targetLod LOD the window should adopt for this tick.
 * @param targetFpsCap frame-rate cap implied by [targetLod].
 * @param reason human-readable factor summary (focused, dp_in_realtime, fov, hysteresis...).
 */
data class WindowPriorityScore(
    val windowId: String,
    val score: Float,
    val targetLod: WindowLod,
    val targetFpsCap: Int,
    val reason: String,
)

/**
 * Predictive multi-window thermal LOD & hibernation governor for XREAL Aura.
 *
 * On every [evaluate] the governor:
 *  1. Scores each open window from its angular distance to the 70° FOV center,
 *     active focus, audio focus, media playback, USB-C DP-In realtime priority,
 *     pin state, immersive mode and focus recency.
 *  2. Ranks windows under the active [ThermalPressure] budget to derive a
 *     desired LOD (`FULL` / `REDUCED` / `HIBERNATED`) per window.
 *  3. Applies hysteresis (incumbent score bonus + promote/demote dwell timers +
 *     promotion confirmation) so windows near a budget boundary cannot flicker.
 *  4. Guarantees the active-window budget while keeping focused and DP-In
 *     windows at `FULL` (they are immune to demotion and may overflow the
 *     full-rate budget).
 *
 * A fresh governor assigns every window directly on its first evaluation, so
 * initial state is immediately optimal without waiting for hysteresis timers.
 */
class ThermalLodGovernor(
    val config: LodPolicyConfig = LodPolicyConfig.DEFAULT,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class ScoredWindow(
        val window: SpatialWindow,
        val score: Float,
        val angularDistanceDeg: Float,
        val inFov: Boolean,
        val mediaPlaying: Boolean,
        val factors: List<String>,
    )

    private data class HysteresisState(
        val lod: WindowLod,
        val lastChangedAtMillis: Long,
        val pendingLod: WindowLod? = null,
        val pendingTicks: Int = 0,
    )

    private val hysteresis = HashMap<String, HysteresisState>()
    private var lastPressure: ThermalPressure? = null

    // ── Public budget/introspection API ──────────────────────────────────────

    /** Full-rate window budget active under [pressure]. */
    fun fullWindowBudget(pressure: ThermalPressure): Int = config.fullBudgetFor(pressure)

    /** Reduced-rate window budget active under [pressure]. */
    fun reducedWindowBudget(pressure: ThermalPressure): Int = config.reducedBudgetFor(pressure)

    /** Total resident window budget (FULL + REDUCED) active under [pressure]. */
    fun activeWindowBudget(pressure: ThermalPressure): Int = config.activeBudgetFor(pressure)

    /** Clears all hysteresis/dwell state (e.g. after workspace reset). */
    @Synchronized
    fun reset() {
        hysteresis.clear()
        lastPressure = null
    }

    // ── Evaluation ───────────────────────────────────────────────────────────

    /**
     * Scores every window and resolves its target LOD.
     *
     * @param windows all open spatial windows.
     * @param pressure current puck thermal pressure tier.
     * @param nowMillis monotonic evaluation timestamp.
     * @param focusedWindowId optional explicit focus id; otherwise the window
     *   flagged `focused` is used.
     * @param playingMediaWindowIds ids currently decoding media; media-player
     *   kind windows that are focused/audio-focused are also treated as playing.
     * @return one [WindowPriorityScore] per input window, sorted by descending
     *   priority score (ties broken by window id).
     */
    @Synchronized
    fun evaluate(
        windows: List<SpatialWindow>,
        pressure: ThermalPressure = ThermalPressure.NOMINAL,
        nowMillis: Long = clock(),
        focusedWindowId: String? = null,
        playingMediaWindowIds: Set<String> = emptySet(),
    ): List<WindowPriorityScore> {
        if (windows.isEmpty()) {
            hysteresis.clear()
            lastPressure = pressure
            return emptyList()
        }

        val resolvedFocusId = focusedWindowId?.takeIf { id -> windows.any { it.id == id } }
            ?: windows.firstOrNull { it.focused }?.id
        val scored = windows.map { scoreWindow(it, resolvedFocusId, playingMediaWindowIds, nowMillis) }
        val scoredById = scored.associateBy { it.window.id }
        val pressureEscalated = lastPressure?.let { pressure.ordinal > it.ordinal } ?: false

        val protectedWindows = scored.filter { isProtected(it.window, resolvedFocusId) }
        val protectedIds = protectedWindows.map { it.window.id }.toSet()
        val minimizedWindows = scored.filter { !isProtected(it.window, resolvedFocusId) && it.window.minimized }
        val normalWindows = scored.filter { !isProtected(it.window, resolvedFocusId) && !it.window.minimized }

        val fullBudget = config.fullBudgetFor(pressure)
        val reducedBudget = config.reducedBudgetFor(pressure)
        // Protected windows are guaranteed FULL and consume budget slots. If
        // there are more protected windows than the full budget, they overflow
        // it but leave no non-protected resident slots.
        val totalResidentBudget = maxOf(fullBudget + reducedBudget, protectedWindows.size)
        val nonProtectedResidentSlots = (totalResidentBudget - protectedWindows.size).coerceAtLeast(0)
        val nonProtectedFullSlots = (fullBudget - protectedWindows.size)
            .coerceAtLeast(0)
            .coerceAtMost(nonProtectedResidentSlots)
        val nonProtectedReducedSlots = (nonProtectedResidentSlots - nonProtectedFullSlots).coerceAtLeast(0)

        fun effectiveScore(scoredWindow: ScoredWindow): Float {
            val bonus = when (hysteresis[scoredWindow.window.id]?.lod) {
                WindowLod.FULL -> config.fullHysteresisBonus
                WindowLod.REDUCED -> config.reducedHysteresisBonus
                WindowLod.HIBERNATED, null -> 0f
            }
            return scoredWindow.score + bonus
        }

        val ranking = compareByDescending<ScoredWindow> { effectiveScore(it) }
            .thenByDescending { it.score }
            .thenBy { it.window.id }

        // Desired assignment under the current pressure budget (no hysteresis).
        val desired = HashMap<String, WindowLod>(windows.size)
        protectedWindows.forEach { desired[it.window.id] = WindowLod.FULL }
        minimizedWindows.forEach { desired[it.window.id] = WindowLod.HIBERNATED }
        val orderedNormal = normalWindows.sortedWith(ranking)
        orderedNormal.forEachIndexed { index, scoredWindow ->
            desired[scoredWindow.window.id] = when {
                index < nonProtectedFullSlots -> WindowLod.FULL
                index < nonProtectedFullSlots + nonProtectedReducedSlots -> WindowLod.REDUCED
                else -> WindowLod.HIBERNATED
            }
        }

        val nextState = HashMap<String, HysteresisState>(windows.size)
        val finalLod = HashMap<String, WindowLod>(windows.size)
        val notes = HashMap<String, String>(windows.size)
        val promotionCandidates = ArrayList<ScoredWindow>()

        // ── Phase 0: fresh windows, protected windows and minimized windows ──
        for (scoredWindow in scored) {
            val id = scoredWindow.window.id
            val target = desired[id] ?: WindowLod.HIBERNATED
            val old = hysteresis[id]
            val isProtectedWindow = id in protectedIds
            when {
                old == null -> {
                    finalLod[id] = target
                    nextState[id] = HysteresisState(target, nowMillis)
                    notes[id] = if (isProtectedWindow) "protected" else "initial"
                }

                isProtectedWindow -> {
                    // Focused + DP-In are immune: revive/keep FULL immediately.
                    finalLod[id] = WindowLod.FULL
                    nextState[id] = if (old.lod == WindowLod.FULL) {
                        old.copy(pendingLod = null, pendingTicks = 0)
                    } else {
                        HysteresisState(WindowLod.FULL, nowMillis)
                    }
                    notes[id] = "protected_immune"
                }

                scoredWindow.window.minimized -> {
                    finalLod[id] = WindowLod.HIBERNATED
                    nextState[id] = if (old.lod == WindowLod.HIBERNATED) {
                        old.copy(pendingLod = null, pendingTicks = 0)
                    } else {
                        HysteresisState(WindowLod.HIBERNATED, nowMillis)
                    }
                    notes[id] = "minimized"
                }

                else -> {
                    // Handled in phases 1 and 2.
                    finalLod[id] = old.lod
                }
            }
        }

        // ── Phase 1: steady state + demotions (promotions deferred) ──────────
        for (scoredWindow in normalWindows) {
            val id = scoredWindow.window.id
            val old = hysteresis[id] ?: continue
            val target = desired[id] ?: WindowLod.HIBERNATED
            val current = old.lod
            when {
                target == current -> {
                    finalLod[id] = current
                    nextState[id] = old.copy(pendingLod = null, pendingTicks = 0)
                    notes[id] = "steady"
                }

                rank(target) < rank(current) -> {
                    val elapsed = (nowMillis - old.lastChangedAtMillis).coerceAtLeast(0L)
                    if (pressureEscalated || elapsed >= config.demotionHoldMillis) {
                        finalLod[id] = target
                        nextState[id] = HysteresisState(target, nowMillis)
                        notes[id] = if (pressureEscalated) "thermal_step_down" else "demoted"
                    } else {
                        finalLod[id] = current
                        nextState[id] = old.copy(pendingLod = null, pendingTicks = 0)
                        notes[id] = "demotion_hold"
                    }
                }

                else -> {
                    // Desired promotion: keep current LOD until phase 2 verifies
                    // capacity, dwell time and confirmation.
                    finalLod[id] = current
                    nextState[id] = old.copy()
                    notes[id] = "promotion_pending"
                    promotionCandidates += scoredWindow
                }
            }
        }

        // ── Phase 2: promotions (capacity-aware, ordered by target tier) ─────
        var nonProtectedFullCount = finalLod.count { (id, lod) ->
            lod == WindowLod.FULL && id !in protectedIds
        }
        var nonProtectedResidentCount = finalLod.count { (id, lod) ->
            lod != WindowLod.HIBERNATED && id !in protectedIds
        }

        val promotionOrder = compareByDescending<ScoredWindow> { rank(desired.getValue(it.window.id)) }
            .thenByDescending { effectiveScore(it) }
            .thenByDescending { it.score }
            .thenBy { it.window.id }

        for (scoredWindow in promotionCandidates.sortedWith(promotionOrder)) {
            val id = scoredWindow.window.id
            val old = hysteresis.getValue(id)
            val target = desired.getValue(id)
            val needsResidentSlot = old.lod == WindowLod.HIBERNATED
            val hasCapacity = when (target) {
                WindowLod.FULL ->
                    nonProtectedFullCount < nonProtectedFullSlots &&
                        (!needsResidentSlot || nonProtectedResidentCount < nonProtectedResidentSlots)

                WindowLod.REDUCED ->
                    needsResidentSlot && nonProtectedResidentCount < nonProtectedResidentSlots

                WindowLod.HIBERNATED -> false
            }
            val continuing = old.pendingLod == target
            val ticks = if (continuing) old.pendingTicks + 1 else 1
            val elapsed = (nowMillis - old.lastChangedAtMillis).coerceAtLeast(0L)
            val dwellOk = elapsed >= config.promotionHoldMillis
            val confirmed = ticks >= config.promotionConfirmEvaluations
            val accepted = hasCapacity && (pressureEscalated || (dwellOk && confirmed))

            if (accepted) {
                val wasResident = old.lod != WindowLod.HIBERNATED
                finalLod[id] = target
                nextState[id] = HysteresisState(target, nowMillis)
                notes[id] = if (pressureEscalated) "thermal_rebalance" else "promoted"
                if (target == WindowLod.FULL && old.lod != WindowLod.FULL) nonProtectedFullCount++
                if (target != WindowLod.HIBERNATED && !wasResident) nonProtectedResidentCount++
            } else {
                finalLod[id] = old.lod
                nextState[id] = old.copy(
                    pendingLod = target,
                    pendingTicks = if (hasCapacity) ticks else 0,
                )
                notes[id] = when {
                    !hasCapacity -> "budget_wait"
                    !dwellOk -> "promotion_hold"
                    !confirmed -> "promotion_confirm"
                    else -> "promotion_hold"
                }
            }
        }

        // ── Phase 3: hard budget enforcement safety net ──────────────────────
        val fullExcess = finalLod.count { (id, lod) ->
            lod == WindowLod.FULL && id !in protectedIds
        } - nonProtectedFullSlots
        if (fullExcess > 0) {
            val victims = scored
                .filter { it.window.id !in protectedIds && finalLod[it.window.id] == WindowLod.FULL }
                .sortedWith(compareBy<ScoredWindow> { effectiveScore(it) }.thenBy { it.window.id })
            for (victim in victims.take(fullExcess)) {
                val id = victim.window.id
                finalLod[id] = WindowLod.REDUCED
                nextState[id] = HysteresisState(WindowLod.REDUCED, nowMillis)
                notes[id] = "budget_enforced"
            }
        }

        val residentExcess = finalLod.count { (id, lod) ->
            lod != WindowLod.HIBERNATED && id !in protectedIds
        } - nonProtectedResidentSlots
        if (residentExcess > 0) {
            val victims = scored
                .filter { scoredWindow ->
                    scoredWindow.window.id !in protectedIds &&
                        finalLod[scoredWindow.window.id]?.let { it != WindowLod.HIBERNATED } == true
                }
                // Shed REDUCED windows before FULL windows, then lowest priority.
                .sortedWith(
                    compareBy<ScoredWindow> { rank(finalLod.getValue(it.window.id)) }
                        .thenBy { effectiveScore(it) }
                        .thenBy { it.window.id },
                )
            for (victim in victims.take(residentExcess)) {
                val id = victim.window.id
                finalLod[id] = WindowLod.HIBERNATED
                nextState[id] = HysteresisState(WindowLod.HIBERNATED, nowMillis)
                notes[id] = "budget_enforced"
            }
        }

        // ── Commit state + emit results ───────────────────────────────────────
        hysteresis.clear()
        hysteresis.putAll(nextState)
        lastPressure = pressure

        val results = windows.map { window ->
            val scoredWindow = scoredById.getValue(window.id)
            val lod = finalLod[window.id] ?: WindowLod.HIBERNATED
            val desiredLod = desired[window.id] ?: WindowLod.HIBERNATED
            val note = notes[window.id] ?: "steady"
            val factorText = if (scoredWindow.factors.isEmpty()) "neutral" else scoredWindow.factors.joinToString("+")
            val reason = buildString {
                append(factorText)
                append("; target=").append(lod.name.lowercase())
                append(" (desired=").append(desiredLod.name.lowercase())
                append(", ").append(note).append(')')
            }
            WindowPriorityScore(
                windowId = window.id,
                score = scoredWindow.score,
                targetLod = lod,
                targetFpsCap = config.fpsCapFor(lod),
                reason = reason,
            )
        }

        return results.sortedWith(
            compareByDescending<WindowPriorityScore> { it.score }.thenBy { it.windowId },
        )
    }

    /**
     * Convenience overload that evaluates a full [AuraWorkspaceState], using
     * its focused window and playing-media state.
     */
    @Synchronized
    fun evaluate(
        state: AuraWorkspaceState,
        pressure: ThermalPressure = ThermalPressure.NOMINAL,
        nowMillis: Long = clock(),
    ): List<WindowPriorityScore> {
        val playingMedia = if (state.media.isPlaying) {
            state.windows.filter { it.kind == WindowKind.MEDIA_PLAYER }.map { it.id }.toSet()
        } else {
            emptySet()
        }
        return evaluate(
            windows = state.windows,
            pressure = pressure,
            nowMillis = nowMillis,
            focusedWindowId = state.focusedWindowId,
            playingMediaWindowIds = playingMedia,
        )
    }

    /**
     * Applies resolved [scores] to [windows], returning copies with updated
     * `lod` fields. Windows missing from [scores] are returned unchanged.
     */
    fun applyTo(windows: List<SpatialWindow>, scores: List<WindowPriorityScore>): List<SpatialWindow> {
        if (scores.isEmpty()) return windows
        val byId = scores.associateBy { it.windowId }
        return windows.map { window ->
            val resolved = byId[window.id]
            if (resolved == null || resolved.targetLod == window.lod) {
                window
            } else {
                window.copy(lod = resolved.targetLod)
            }
        }
    }

    // ── Scoring internals ────────────────────────────────────────────────────

    private fun scoreWindow(
        window: SpatialWindow,
        focusedId: String?,
        playingMediaWindowIds: Set<String>,
        nowMillis: Long,
    ): ScoredWindow {
        val isFocused = window.focused || window.id == focusedId
        val isDpIn = window.kind == WindowKind.DP_IN_STREAM
        val angular = angularDistanceFromCenterDeg(window.pose)
        val halfFov = config.fovDegrees / 2f
        val inFov = angular <= halfFov + FOV_EPSILON_DEG

        var score = 0f
        val factors = ArrayList<String>(8)

        if (isFocused) {
            score += FOCUS_BONUS
            factors += "focused"
        }
        if (isDpIn) {
            score += DP_IN_REALTIME_BONUS
            factors += "dp_in_realtime"
        }
        if (window.audioFocus) {
            score += AUDIO_FOCUS_BONUS
            factors += "audio_focus"
        }
        val mediaPlaying = window.id in playingMediaWindowIds ||
            (window.kind == WindowKind.MEDIA_PLAYER && (isFocused || window.audioFocus))
        if (mediaPlaying) {
            score += MEDIA_PLAYBACK_BONUS
            factors += "media_playing"
        }
        if (window.pinned) {
            score += PINNED_BONUS
            factors += "pinned"
        }
        if (window.immersive) {
            score += IMMERSIVE_BONUS
            factors += "immersive"
        }

        if (inFov) {
            score += IN_FOV_BONUS
            val closeness = (1f - (angular / halfFov).coerceIn(0f, 1f)).coerceIn(0f, 1f)
            score += ANGULAR_PROXIMITY_BONUS * closeness
            factors += "in_fov(${formatAngle(angular)}deg)"
        } else {
            val overflow = angular - halfFov
            score -= OFF_FOV_PENALTY_PER_DEG * overflow
            factors += "off_fov(${formatAngle(angular)}deg)"
        }

        val recency = recencyFactor(window, nowMillis)
        if (recency > 0f) {
            score += RECENCY_BONUS * recency
            if (recency >= 0.05f) factors += "recent"
        }

        if (window.minimized) {
            score -= MINIMIZED_PENALTY
            factors += "minimized"
        }

        return ScoredWindow(
            window = window,
            score = score,
            angularDistanceDeg = angular,
            inFov = inFov,
            mediaPlaying = mediaPlaying,
            factors = factors,
        )
    }

    private fun recencyFactor(window: SpatialWindow, nowMillis: Long): Float {
        val lastTouched = maxOf(window.lastFocusedAtMillis, window.createdAtMillis)
        if (lastTouched <= 0L) return 0f
        val ageMillis = (nowMillis - lastTouched).coerceAtLeast(0L)
        if (ageMillis >= config.recencyWindowMillis) return 0f
        return 1f - (ageMillis.toFloat() / config.recencyWindowMillis.toFloat())
    }

    private fun isProtected(window: SpatialWindow, focusedId: String?): Boolean =
        !window.minimized && (
            window.focused ||
                window.id == focusedId ||
                window.kind == WindowKind.DP_IN_STREAM
            )

    private fun rank(lod: WindowLod): Int = when (lod) {
        WindowLod.FULL -> 2
        WindowLod.REDUCED -> 1
        WindowLod.HIBERNATED -> 0
    }

    private fun formatAngle(degrees: Float): String {
        val rounded = (degrees * 10f).roundToInt() / 10f
        return rounded.toString()
    }

    companion object {
        /** XREAL Aura head-centered FOV width. */
        const val FOV_DEGREES: Float = 70f

        // Score weights. Focused and DP-In windows sit well above everything
        // else so they stay resident even before protection is applied.
        const val FOCUS_BONUS: Float = 1_000f
        const val DP_IN_REALTIME_BONUS: Float = 900f
        const val AUDIO_FOCUS_BONUS: Float = 350f
        const val MEDIA_PLAYBACK_BONUS: Float = 300f
        const val PINNED_BONUS: Float = 250f
        const val IN_FOV_BONUS: Float = 200f
        const val ANGULAR_PROXIMITY_BONUS: Float = 150f
        const val OFF_FOV_PENALTY_PER_DEG: Float = 2f
        const val RECENCY_BONUS: Float = 120f
        const val IMMERSIVE_BONUS: Float = 40f
        const val MINIMIZED_PENALTY: Float = 2_000f
        private const val FOV_EPSILON_DEG: Float = 0.001f

        /**
         * True spherical angle between the user's forward axis (+Z) and the
         * window center, in degrees [0, 180]. Panels behind the head return 180.
         */
        fun angularDistanceFromCenterDeg(pose: SpatialPose): Float {
            val distance = pose.distanceMeters
            if (!distance.isFinite() || distance <= 1e-4f) return 180f
            val cosine = (pose.z / distance).coerceIn(-1f, 1f)
            val degrees = Math.toDegrees(acos(cosine.toDouble())).toFloat()
            return if (degrees.isFinite()) degrees.coerceIn(0f, 180f) else 180f
        }
    }
}
