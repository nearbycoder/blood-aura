package com.bloodaura.core.perf

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/**
 * The five XR resource pools tracked against the Compute Puck's unified
 * memory ceiling.
 *
 * [defaultEvictionPriority] is an ordering key where a *lower* value means the
 * pool is evicted earlier. Transient caches sit at the bottom while the active
 * WASM world sits at the top.
 */
@Serializable
enum class MemoryPoolKind(
    val defaultEvictionPriority: Int,
    val defaultBudgetPercent: Int,
) {
    TEXTURE_ATLAS(defaultEvictionPriority = 20, defaultBudgetPercent = 40),
    WASM_LINEAR_MEMORY(defaultEvictionPriority = 50, defaultBudgetPercent = 15),
    AUDIO_PCM_CACHE(defaultEvictionPriority = 10, defaultBudgetPercent = 10),
    WINDOW_SURFACES(defaultEvictionPriority = 40, defaultBudgetPercent = 20),
    AI_MODEL_WEIGHTS(defaultEvictionPriority = 30, defaultBudgetPercent = 15),
}

/**
 * Memory pressure tier derived from total pool usage against the ceiling.
 *
 *  - [NORMAL]   : utilization < 70%
 *  - [MODERATE] : 70% <= utilization < 85%
 *  - [LOW]      : 85% <= utilization < 95% (low headroom)
 *  - [CRITICAL] : utilization >= 95%
 */
@Serializable
enum class MemoryPressureTier {
    NORMAL,
    MODERATE,
    LOW,
    CRITICAL,
}

/**
 * Per-pool accounting snapshot included in [MemoryBudgetReport].
 */
@Serializable
data class MemoryPoolSnapshot(
    val kind: MemoryPoolKind,
    val usedBytes: Long,
    val evictableBytes: Long,
    val budgetBytes: Long,
    val priority: Int,
    val pinned: Boolean,
    val protectedByActiveWork: Boolean,
    val evictionProtected: Boolean,
    val utilizationPercent: Double,
)

/**
 * One eviction step targeting a single pool.
 */
@Serializable
data class EvictionStep(
    val kind: MemoryPoolKind,
    val priority: Int,
    val reclaimBytes: Long,
)

/**
 * One priority stage of an [EvictionPlan]. All pools sharing the same
 * eviction priority are grouped into a single stage so the caller can shed
 * lowest-priority caches before touching higher-priority resources.
 */
@Serializable
data class EvictionStage(
    val stageIndex: Int,
    val priority: Int,
    val steps: List<EvictionStep>,
    val reclaimBytes: Long,
    val cumulativeReclaimBytes: Long,
    val remainingAfterStageBytes: Long,
)

/**
 * Prioritized, staged eviction plan emitted for the current pressure tier.
 *
 * [requiredBytes] is the amount that must be reclaimed to reach the tier's
 * target utilization. [plannedBytes] is what the staged plan can actually
 * reclaim given active protections and evictable cache bytes; [deficitBytes]
 * is the unreclaimable remainder and [feasible] is true when it is zero.
 */
@Serializable
data class EvictionPlan(
    val tier: MemoryPressureTier,
    val requiredBytes: Long,
    val plannedBytes: Long,
    val deficitBytes: Long,
    val feasible: Boolean,
    val protectedPools: List<MemoryPoolKind>,
    val stages: List<EvictionStage>,
)

/**
 * Serializable snapshot of the guard's complete accounting state.
 */
@Serializable
data class MemoryBudgetReport(
    val revision: Long,
    val totalCeilingBytes: Long,
    val totalUsedBytes: Long,
    val totalEvictableBytes: Long,
    val headroomBytes: Long,
    val utilizationPercent: Double,
    val pressureTier: MemoryPressureTier,
    val activeFocusWindowCount: Int,
    val activeWasmWorld: Boolean,
    val pools: List<MemoryPoolSnapshot>,
    val evictionPlan: EvictionPlan,
)

/**
 * Tracks the five XR resource pools against a configurable Compute Puck
 * memory ceiling (default 512 MiB), classifies memory pressure and produces
 * prioritized staged eviction plans while protecting active focus windows
 * and the active WASM world.
 *
 * Accounting is saturating: allocations never overflow [Long.MAX_VALUE], and
 * releases never drive a pool negative. Every mutation publishes a fresh
 * [MemoryBudgetReport] on [report].
 *
 * No JVM management/MXBean APIs are used; all accounting is local integer
 * math suitable for constrained Android/XR runtimes.
 */
class SpatialMemoryBudgetGuard(
    initialCeilingBytes: Long = DEFAULT_CEILING_BYTES,
) {

    private class PoolState(val kind: MemoryPoolKind) {
        var usedBytes: Long = 0L
        var evictableBytes: Long = 0L
        var budgetBytes: Long = 0L
        var budgetExplicit: Boolean = false
        var priority: Int = kind.defaultEvictionPriority
        var pinned: Boolean = false
    }

    private val lock = Any()
    private val poolStates: Array<PoolState> =
        MemoryPoolKind.values().map { PoolState(it) }.toTypedArray()

    private var activeFocusWindowCount: Int = 0
    private var activeWasmWorld: Boolean = false
    private var revision: Long = 0L

    private val _report: MutableStateFlow<MemoryBudgetReport>
    val report: StateFlow<MemoryBudgetReport>

    /** Configured total Compute Puck memory ceiling in bytes. */
    var ceilingBytes: Long = initialCeilingBytes
        private set

    init {
        require(initialCeilingBytes > 0L) {
            "ceilingBytes must be positive, was $initialCeilingBytes"
        }
        applyDefaultBudgetsLocked()
        _report = MutableStateFlow(buildReportLocked())
        report = _report.asStateFlow()
    }

    // ── Configuration ────────────────────────────────────────────────────────

    /**
     * Updates the total ceiling. Pools whose budgets were never explicitly set
     * are rescaled to their default percentage of the new ceiling.
     */
    fun setCeilingBytes(bytes: Long) {
        require(bytes > 0L) { "ceilingBytes must be positive, was $bytes" }
        mutate {
            ceilingBytes = bytes
            applyDefaultBudgetsLocked()
        }
    }

    /** Sets an explicit soft budget for [kind]. */
    fun setPoolBudget(kind: MemoryPoolKind, bytes: Long) {
        require(bytes >= 0L) { "budgetBytes must be non-negative, was $bytes" }
        mutate {
            val pool = pool(kind)
            pool.budgetBytes = bytes
            pool.budgetExplicit = true
        }
    }

    /** Clears an explicit budget and restores the ceiling-derived default. */
    fun resetPoolBudget(kind: MemoryPoolKind) {
        mutate {
            val pool = pool(kind)
            pool.budgetExplicit = false
            pool.budgetBytes = percentOf(ceilingBytes, kind.defaultBudgetPercent)
        }
    }

    /** Overrides the eviction priority for [kind] (lower = evicted earlier). */
    fun setPoolPriority(kind: MemoryPoolKind, priority: Int) {
        require(priority >= 0) { "priority must be non-negative, was $priority" }
        mutate { pool(kind).priority = priority }
    }

    /** Pins or unpins a pool so its cache is never selected for eviction. */
    fun setPoolPinned(kind: MemoryPoolKind, pinned: Boolean) {
        mutate { pool(kind).pinned = pinned }
    }

    /** Updates the number of active focus windows. */
    fun setActiveFocusWindowCount(count: Int) {
        require(count >= 0) { "activeFocusWindowCount must be non-negative, was $count" }
        mutate { activeFocusWindowCount = count }
    }

    /** Marks whether an active WASM world is resident in linear memory. */
    fun setActiveWasmWorld(active: Boolean) {
        mutate { activeWasmWorld = active }
    }

    // ── Usage accounting ─────────────────────────────────────────────────────

    /**
     * Replaces a pool's usage and its cache-evictable portion.
     * [evictableBytes] is clamped into `0..usedBytes`.
     */
    fun setPoolUsage(
        kind: MemoryPoolKind,
        usedBytes: Long,
        evictableBytes: Long = usedBytes,
    ) {
        require(usedBytes >= 0L) { "usedBytes must be non-negative, was $usedBytes" }
        require(evictableBytes >= 0L) {
            "evictableBytes must be non-negative, was $evictableBytes"
        }
        mutate {
            val pool = pool(kind)
            pool.usedBytes = usedBytes
            pool.evictableBytes = evictableBytes.coerceAtMost(usedBytes)
        }
    }

    /** Updates only the cache-evictable portion of a pool, clamped to usage. */
    fun setEvictableBytes(kind: MemoryPoolKind, evictableBytes: Long) {
        require(evictableBytes >= 0L) {
            "evictableBytes must be non-negative, was $evictableBytes"
        }
        mutate {
            val pool = pool(kind)
            pool.evictableBytes = evictableBytes.coerceAtMost(pool.usedBytes)
        }
    }

    /**
     * Adds [bytes] to a pool using saturating addition. Newly allocated bytes
     * are treated as non-evictable until [setEvictableBytes] or
     * [setPoolUsage] marks them reclaimable.
     *
     * @return the pool's new used bytes.
     */
    fun allocate(kind: MemoryPoolKind, bytes: Long): Long {
        require(bytes >= 0L) { "allocate bytes must be non-negative, was $bytes" }
        var updated = 0L
        mutate {
            val pool = pool(kind)
            pool.usedBytes = saturatedAdd(pool.usedBytes, bytes)
            if (pool.evictableBytes > pool.usedBytes) {
                pool.evictableBytes = pool.usedBytes
            }
            updated = pool.usedBytes
        }
        return updated
    }

    /**
     * Releases up to [bytes] from a pool, clamping at zero.
     *
     * @return the number of bytes actually released.
     */
    fun release(kind: MemoryPoolKind, bytes: Long): Long {
        require(bytes >= 0L) { "release bytes must be non-negative, was $bytes" }
        var released = 0L
        mutate {
            val pool = pool(kind)
            val newUsed = if (bytes >= pool.usedBytes) 0L else pool.usedBytes - bytes
            released = pool.usedBytes - newUsed
            pool.usedBytes = newUsed
            if (pool.evictableBytes > newUsed) {
                pool.evictableBytes = newUsed
            }
        }
        return released
    }

    // ── Queries & eviction ───────────────────────────────────────────────────

    /** Returns true when [kind] is currently protected from eviction. */
    fun isPoolProtected(kind: MemoryPoolKind): Boolean = synchronized(lock) {
        isProtectedLocked(kind)
    }

    /** Computes a fresh report without mutating the guard or [report]. */
    fun evaluate(): MemoryBudgetReport = synchronized(lock) { buildReportLocked() }

    /**
     * Applies at most [maxStages] stages of [plan], re-checking active
     * protections at application time so a pool protected after the plan was
     * built is skipped.
     *
     * @return total bytes evicted from pools.
     */
    fun applyEvictionPlan(
        plan: EvictionPlan,
        maxStages: Int = Int.MAX_VALUE,
    ): Long {
        require(maxStages >= 0) { "maxStages must be non-negative, was $maxStages" }
        var evicted = 0L
        synchronized(lock) {
            var stagesApplied = 0
            for (stage in plan.stages) {
                if (stagesApplied >= maxStages) break
                stagesApplied++
                for (step in stage.steps) {
                    if (isProtectedLocked(step.kind)) continue
                    val pool = pool(step.kind)
                    val amount = minOf(step.reclaimBytes, pool.evictableBytes, pool.usedBytes)
                    if (amount > 0L) {
                        pool.usedBytes -= amount
                        pool.evictableBytes -= amount
                        evicted = saturatedAdd(evicted, amount)
                    }
                }
            }
            if (evicted > 0L || stagesApplied > 0) {
                revision++
                _report.value = buildReportLocked()
            }
        }
        return evicted
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    private inline fun mutate(block: () -> Unit) {
        synchronized(lock) {
            block()
            revision++
            _report.value = buildReportLocked()
        }
    }

    private fun pool(kind: MemoryPoolKind): PoolState = poolStates[kind.ordinal]

    private fun applyDefaultBudgetsLocked() {
        for (state in poolStates) {
            if (!state.budgetExplicit) {
                state.budgetBytes = percentOf(
                    ceilingBytes,
                    state.kind.defaultBudgetPercent,
                )
            }
        }
    }

    private fun isProtectedLocked(kind: MemoryPoolKind): Boolean {
        val pool = pool(kind)
        if (pool.pinned) return true
        return when (kind) {
            MemoryPoolKind.WINDOW_SURFACES -> activeFocusWindowCount > 0
            MemoryPoolKind.WASM_LINEAR_MEMORY -> activeWasmWorld
            else -> false
        }
    }

    private fun protectedByActiveWork(kind: MemoryPoolKind): Boolean = when (kind) {
        MemoryPoolKind.WINDOW_SURFACES -> activeFocusWindowCount > 0
        MemoryPoolKind.WASM_LINEAR_MEMORY -> activeWasmWorld
        else -> false
    }

    private fun buildReportLocked(): MemoryBudgetReport {
        var totalUsed = 0L
        var totalEvictable = 0L
        val snapshots = ArrayList<MemoryPoolSnapshot>(poolStates.size)
        for (state in poolStates) {
            totalUsed = saturatedAdd(totalUsed, state.usedBytes)
            totalEvictable = saturatedAdd(totalEvictable, state.evictableBytes)
            val protectedByWork = protectedByActiveWork(state.kind)
            snapshots.add(
                MemoryPoolSnapshot(
                    kind = state.kind,
                    usedBytes = state.usedBytes,
                    evictableBytes = state.evictableBytes,
                    budgetBytes = state.budgetBytes,
                    priority = state.priority,
                    pinned = state.pinned,
                    protectedByActiveWork = protectedByWork,
                    evictionProtected = protectedByWork || state.pinned,
                    utilizationPercent = if (state.budgetBytes > 0L) {
                        state.usedBytes.toDouble() * 100.0 / state.budgetBytes.toDouble()
                    } else {
                        0.0
                    },
                ),
            )
        }
        val tier = tierFor(totalUsed, ceilingBytes)
        val headroom = if (totalUsed >= ceilingBytes) 0L else ceilingBytes - totalUsed
        val utilizationPercent = totalUsed.toDouble() * 100.0 / ceilingBytes.toDouble()
        val plan = buildEvictionPlanLocked(tier, totalUsed)
        return MemoryBudgetReport(
            revision = revision,
            totalCeilingBytes = ceilingBytes,
            totalUsedBytes = totalUsed,
            totalEvictableBytes = totalEvictable,
            headroomBytes = headroom,
            utilizationPercent = utilizationPercent,
            pressureTier = tier,
            activeFocusWindowCount = activeFocusWindowCount,
            activeWasmWorld = activeWasmWorld,
            pools = snapshots,
            evictionPlan = plan,
        )
    }

    private fun buildEvictionPlanLocked(
        tier: MemoryPressureTier,
        totalUsed: Long,
    ): EvictionPlan {
        val protectedPools = poolStates
            .filter { isProtectedLocked(it.kind) }
            .map { it.kind }
        if (tier == MemoryPressureTier.NORMAL) {
            return EvictionPlan(
                tier = tier,
                requiredBytes = 0L,
                plannedBytes = 0L,
                deficitBytes = 0L,
                feasible = true,
                protectedPools = protectedPools,
                stages = emptyList(),
            )
        }
        val targetPercent = when (tier) {
            MemoryPressureTier.NORMAL -> 100
            MemoryPressureTier.MODERATE -> MODERATE_TARGET_PERCENT
            MemoryPressureTier.LOW -> LOW_TARGET_PERCENT
            MemoryPressureTier.CRITICAL -> CRITICAL_TARGET_PERCENT
        }
        val targetBytes = percentOf(ceilingBytes, targetPercent)
        val required = if (totalUsed > targetBytes) totalUsed - targetBytes else 0L
        var remaining = required
        val candidates = poolStates
            .filter { !isProtectedLocked(it.kind) && it.evictableBytes > 0L }
            .sortedWith(compareBy<PoolState>({ it.priority }, { it.kind.ordinal }))

        val stages = ArrayList<EvictionStage>()
        var cumulative = 0L
        var stageIndex = 0
        var index = 0
        while (index < candidates.size && remaining > 0L) {
            val priority = candidates[index].priority
            var groupEnd = index
            while (groupEnd < candidates.size && candidates[groupEnd].priority == priority) {
                groupEnd++
            }
            val steps = ArrayList<EvictionStep>(groupEnd - index)
            var stageReclaim = 0L
            for (i in index until groupEnd) {
                if (remaining <= 0L) break
                val candidate = candidates[i]
                val take = minOf(candidate.evictableBytes, remaining)
                if (take > 0L) {
                    steps.add(
                        EvictionStep(
                            kind = candidate.kind,
                            priority = priority,
                            reclaimBytes = take,
                        ),
                    )
                    stageReclaim = saturatedAdd(stageReclaim, take)
                    remaining -= take
                }
            }
            if (steps.isNotEmpty()) {
                cumulative = saturatedAdd(cumulative, stageReclaim)
                stages.add(
                    EvictionStage(
                        stageIndex = stageIndex++,
                        priority = priority,
                        steps = steps,
                        reclaimBytes = stageReclaim,
                        cumulativeReclaimBytes = cumulative,
                        remainingAfterStageBytes = remaining,
                    ),
                )
            }
            index = groupEnd
        }
        val planned = required - remaining
        return EvictionPlan(
            tier = tier,
            requiredBytes = required,
            plannedBytes = planned,
            deficitBytes = remaining,
            feasible = remaining == 0L,
            protectedPools = protectedPools,
            stages = stages,
        )
    }

    companion object {
        const val KIB: Long = 1024L
        const val MIB: Long = 1024L * KIB

        /** Default 512 MiB Compute Puck ceiling. */
        const val DEFAULT_CEILING_BYTES: Long = 512L * MIB

        const val MODERATE_THRESHOLD_PERCENT: Int = 70
        const val LOW_THRESHOLD_PERCENT: Int = 85
        const val CRITICAL_THRESHOLD_PERCENT: Int = 95

        // Hysteretic eviction targets: each tier sheds down to the next lower
        // band (critical also drops fully back to normal to stop thrashing).
        const val MODERATE_TARGET_PERCENT: Int = 65
        const val LOW_TARGET_PERCENT: Int = 80
        const val CRITICAL_TARGET_PERCENT: Int = 65

        /**
         * Classifies utilization into a [MemoryPressureTier].
         * Thresholds are inclusive on the lower bound of each non-normal band.
         */
        fun tierFor(usedBytes: Long, ceilingBytes: Long): MemoryPressureTier {
            require(ceilingBytes > 0L) {
                "ceilingBytes must be positive, was $ceilingBytes"
            }
            val used = usedBytes.coerceAtLeast(0L)
            val percent = used.toDouble() * 100.0 / ceilingBytes.toDouble()
            return when {
                percent >= CRITICAL_THRESHOLD_PERCENT -> MemoryPressureTier.CRITICAL
                percent >= LOW_THRESHOLD_PERCENT -> MemoryPressureTier.LOW
                percent >= MODERATE_THRESHOLD_PERCENT -> MemoryPressureTier.MODERATE
                else -> MemoryPressureTier.NORMAL
            }
        }

        private fun saturatedAdd(a: Long, b: Long): Long =
            if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

        private fun percentOf(bytes: Long, percent: Int): Long {
            if (bytes <= 0L || percent <= 0) return 0L
            val whole = bytes / 100L
            val remainder = bytes % 100L
            val wholePart = if (whole > Long.MAX_VALUE / percent) {
                Long.MAX_VALUE
            } else {
                whole * percent
            }
            val remainderPart = remainder * percent / 100L
            return saturatedAdd(wholePart, remainderPart)
        }
    }
}
