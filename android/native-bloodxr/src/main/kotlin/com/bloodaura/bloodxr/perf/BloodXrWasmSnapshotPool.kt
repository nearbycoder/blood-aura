package com.bloodaura.bloodxr.perf

import kotlinx.serialization.Serializable
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Platform thermal severity for [BloodXrWasmSnapshotPool.onThermalLevel].
 *
 * Values mirror Android `PowerManager` thermal status ordinals (0..6). At
 * [SEVERE] and above the pool trims every non-active, unpinned warm world so the
 * Aura Compute Puck can shed WASM linear memory under sustained heat.
 */
enum class WasmPoolThermalLevel {
    NONE,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL,
    EMERGENCY,
    SHUTDOWN;

    /** True when thermal pressure requires evicting non-active warm worlds. */
    val requiresTrim: Boolean
        get() = ordinal >= SEVERE.ordinal

    companion object {
        /**
         * Maps an Android `PowerManager` thermal status int
         * (`THERMAL_STATUS_NONE = 0` .. `THERMAL_STATUS_SHUTDOWN = 6`).
         */
        fun fromPlatformStatus(status: Int): WasmPoolThermalLevel = when (status) {
            in Int.MIN_VALUE..0 -> NONE
            1 -> LIGHT
            2 -> MODERATE
            3 -> SEVERE
            4 -> CRITICAL
            5 -> EMERGENCY
            else -> SHUTDOWN
        }
    }
}

/**
 * Serializable snapshot of [BloodXrWasmSnapshotPool] health and cache counters.
 *
 * [warmCount] counts every resident world slot (active plus suspended/warm);
 * [totalMemoryBytes] is their combined estimated WASM linear-memory footprint.
 * [cacheHits] / [cacheMisses] count [BloodXrWasmSnapshotPool.acquire] and
 * [BloodXrWasmSnapshotPool.prewarm] lookups. [evictions] counts every slot the
 * pool evicted (LRU slot cap, memory cap or thermal trim); [thermalTrims] counts
 * thermal-pressure trim events that actually removed at least one world.
 */
@Serializable
data class WasmPoolStats(
    val warmCount: Int = 0,
    val totalMemoryBytes: Long = 0L,
    val cacheHits: Int = 0,
    val cacheMisses: Int = 0,
    val evictions: Int = 0,
    val thermalTrims: Int = 0,
)

/**
 * Warm pool of pre-compiled / instantiated Blood XR WASM worlds.
 *
 * Switching between Aura Hub ([WORLD_HUB] / catalog id `blood_aura_stage`),
 * Aura Pulse ([WORLD_PULSE]) and Aura Cinema ([WORLD_CINEMA]) reuses resident
 * world instances instead of cold-booting, keeping warm-hit swaps inside the
 * < 2 ms [FAST_SWITCH_BUDGET_NANOS] budget. A request for a world whose binary
 * SHA-256 changed (hot reload) invalidates the stale slot before booting.
 *
 * Policy:
 * - Resident slots are bounded by [maxWarmWorlds] (default 3) and
 *   [maxTotalMemoryBytes] (default 32 MiB).
 * - When a cap is exceeded, the least-recently-used non-active, unpinned world
 *   is evicted first. Pinned worlds ([pin]) and the active world are never
 *   evicted, so caps are soft when pins/active worlds alone exceed them.
 * - [onThermalLevel] at [WasmPoolThermalLevel.SEVERE] or hotter evicts all
 *   non-active, unpinned worlds.
 * - Every resident world's release callback ([onRelease]) is invoked exactly
 *   once, whether it leaves through eviction, thermal trim, SHA-256
 *   invalidation, replacement or [dispose]. Exceptions thrown by the callback
 *   are swallowed so cleanup of other worlds always completes.
 *
 * All public methods are thread-safe (serialized on an internal lock). Release
 * callbacks run while that lock is held and should not block.
 */
class BloodXrWasmSnapshotPool<T : Any>(
    val maxWarmWorlds: Int = DEFAULT_MAX_WARM_WORLDS,
    val maxTotalMemoryBytes: Long = DEFAULT_MAX_TOTAL_MEMORY_BYTES,
    private val memoryBytesOf: (T) -> Long = { 0L },
    private val onRelease: (T) -> Unit = {},
    private val nanoTime: () -> Long = { System.nanoTime() },
) : Closeable {

    init {
        require(maxWarmWorlds >= 1) { "maxWarmWorlds must be >= 1 (got $maxWarmWorlds)" }
        require(maxTotalMemoryBytes > 0L) {
            "maxTotalMemoryBytes must be > 0 (got $maxTotalMemoryBytes)"
        }
    }

    private class Entry<T : Any>(
        val worldId: String,
        val sha256Hex: String,
        val value: T,
        val memoryBytes: Long,
    ) {
        val released = AtomicBoolean(false)
    }

    private val lock = Any()

    /** Resident slots ordered least-recently-used first. */
    private val entries = LinkedHashMap<String, Entry<T>>()
    private val pinnedIds = LinkedHashSet<String>()

    private var activeWorldKey: String? = null
    private var disposed: Boolean = false

    private var cacheHits: Int = 0
    private var cacheMisses: Int = 0
    private var evictions: Int = 0
    private var thermalTrims: Int = 0
    private var currentThermalLevel: WasmPoolThermalLevel = WasmPoolThermalLevel.NONE
    private var lastSwitchDurationNanos: Long = 0L

    private inline fun <R> withLock(block: () -> R): R = synchronized(lock) { block() }

    /** True once [dispose] has run. */
    val isDisposed: Boolean
        get() = withLock { disposed }

    /** Active world id, or null when no world is active or after disposal. */
    val activeWorldId: String?
        get() = withLock { activeWorldKey }

    /** Number of resident warm world slots (active plus suspended worlds). */
    val warmCount: Int
        get() = withLock { entries.size }

    /** Combined estimated linear-memory bytes of all resident slots. */
    val totalMemoryBytes: Long
        get() = withLock { totalMemoryInternal() }

    /** Most recent [onThermalLevel] level observed. */
    val lastThermalLevel: WasmPoolThermalLevel
        get() = withLock { currentThermalLevel }

    /** Alias for [lastThermalLevel]. */
    val lastThermalLevelObserved: WasmPoolThermalLevel
        get() = lastThermalLevel

    /** Duration of the last [acquire] switch in nanoseconds. */
    val lastSwitchNanos: Long
        get() = withLock { lastSwitchDurationNanos }

    /** Duration of the last [acquire] switch in milliseconds. */
    val lastSwitchMillis: Float
        get() = withLock { lastSwitchDurationNanos / 1_000_000f }

    /** True when the last [acquire] switch stayed within the 2 ms budget. */
    val lastSwitchWithinBudget: Boolean
        get() = withLock { lastSwitchDurationNanos <= FAST_SWITCH_BUDGET_NANOS }

    /**
     * Acquires [worldId] for [sha256Hex] and marks it active.
     *
     * A resident slot with the matching SHA-256 is returned immediately (warm
     * hit, no `boot` call), moved to most-recently-used and timed for the <2 ms
     * swap budget. A hash mismatch invalidates and releases the stale slot
     * before invoking [boot]. A cold miss increments `cacheMisses`, adds the new
     * slot and enforces both pool caps. If [memoryBytes] is null the footprint
     * is derived via `memoryBytesOf`.
     */
    fun acquire(
        worldId: String,
        sha256Hex: String,
        memoryBytes: Long? = null,
        boot: () -> T,
    ): T = withLock {
        check(!disposed) { "BloodXrWasmSnapshotPool is disposed" }
        val key = normalizeWorldId(worldId)
        val hash = normalizeSha256(sha256Hex)
        val startedAtNanos = nanoTime()

        val existing = entries[key]
        if (existing != null && existing.sha256Hex == hash) {
            cacheHits += 1
            touch(existing)
            activeWorldKey = key
            finishSwitch(startedAtNanos)
            return@withLock existing.value
        }

        cacheMisses += 1
        if (existing != null) {
            // Binary changed (hot reload): drop and release the stale instance.
            removeAndRelease(existing, countEviction = false)
        }

        val value = boot()
        val bytes = resolveMemoryBytes(value, memoryBytes)
        val entry = Entry(
            worldId = key,
            sha256Hex = hash,
            value = value,
            memoryBytes = bytes,
        )
        activeWorldKey = key
        entries[key] = entry
        enforceCapacityLimits()
        finishSwitch(startedAtNanos)
        value
    }

    /**
     * Warms [worldId] without changing the active world.
     *
     * Uses the same SHA-256 lookup/invalidation rules as [acquire] and counts
     * cache hits/misses, but leaves [activeWorldId] untouched. Useful for
     * pre-instantiating Aura Hub, Aura Pulse and Aura Cinema at startup.
     */
    fun prewarm(
        worldId: String,
        sha256Hex: String,
        memoryBytes: Long? = null,
        boot: () -> T,
    ): T = withLock {
        check(!disposed) { "BloodXrWasmSnapshotPool is disposed" }
        val key = normalizeWorldId(worldId)
        val hash = normalizeSha256(sha256Hex)

        val existing = entries[key]
        if (existing != null && existing.sha256Hex == hash) {
            cacheHits += 1
            touch(existing)
            return@withLock existing.value
        }

        cacheMisses += 1
        if (existing != null) {
            removeAndRelease(existing, countEviction = false)
        }

        val value = boot()
        val bytes = resolveMemoryBytes(value, memoryBytes)
        val entry = Entry(
            worldId = key,
            sha256Hex = hash,
            value = value,
            memoryBytes = bytes,
        )
        entries[key] = entry
        enforceCapacityLimits()
        value
    }

    /**
     * Pins [worldId] so it is never evicted by slot/memory caps or thermal
     * trims. Pinning persists across reloads of the same world id.
     *
     * @return true if the world was newly pinned, false if already pinned.
     */
    fun pin(worldId: String): Boolean = withLock {
        pinnedIds.add(normalizeWorldId(worldId))
    }

    /** Releases a pin on [worldId]. Returns true if it was pinned. */
    fun unpin(worldId: String): Boolean = withLock {
        pinnedIds.remove(normalizeWorldId(worldId))
    }

    /** True when [worldId] is pinned. */
    fun isPinned(worldId: String): Boolean = withLock {
        normalizeWorldId(worldId) in pinnedIds
    }

    /** Snapshot of all pinned world ids. */
    fun pinnedWorldIds(): Set<String> = withLock { pinnedIds.toSet() }

    /** True when [worldId] has a resident warm slot. */
    fun contains(worldId: String): Boolean = withLock {
        normalizeWorldId(worldId) in entries
    }

    /**
     * Resident world ids ordered least-recently-used first (the current active
     * world, if any, is included because all resident slots are warm).
     */
    fun warmWorldIds(): List<String> = withLock { entries.keys.toList() }

    /**
     * Unconditionally invalidates [worldId]'s resident slot, releasing it
     * exactly once. If it was active, [activeWorldId] becomes null.
     *
     * @return true if a resident slot was removed.
     */
    fun invalidate(worldId: String): Boolean = withLock {
        if (disposed) return@withLock false
        val key = normalizeWorldId(worldId)
        val entry = entries[key] ?: return@withLock false
        removeAndRelease(entry, countEviction = false)
        true
    }

    /**
     * Hot-reload invalidation: removes [worldId]'s slot if its resident binary
     * SHA-256 differs from [newSha256Hex], releasing the stale instance exactly
     * once. A matching hash leaves the warm slot intact.
     *
     * @return true if a stale slot was invalidated.
     */
    fun invalidateIfHashChanged(worldId: String, newSha256Hex: String): Boolean = withLock {
        if (disposed) return@withLock false
        val key = normalizeWorldId(worldId)
        val hash = normalizeSha256(newSha256Hex)
        val entry = entries[key] ?: return@withLock false
        if (entry.sha256Hex == hash) return@withLock false
        removeAndRelease(entry, countEviction = false)
        true
    }

    /**
     * Releases [worldId]'s resident slot, pinned or not. If it was active,
     * [activeWorldId] becomes null.
     *
     * @return true if a resident slot was released.
     */
    fun releaseWorld(worldId: String): Boolean = withLock {
        if (disposed) return@withLock false
        val key = normalizeWorldId(worldId)
        val entry = entries[key] ?: return@withLock false
        removeAndRelease(entry, countEviction = false)
        true
    }

    /**
     * Applies platform thermal pressure. At [WasmPoolThermalLevel.SEVERE],
     * [WasmPoolThermalLevel.CRITICAL], [WasmPoolThermalLevel.EMERGENCY] or
     * [WasmPoolThermalLevel.SHUTDOWN] every non-active, unpinned resident world
     * is evicted in LRU order. The active world and pinned worlds survive.
     *
     * @return number of worlds evicted by this call.
     */
    fun onThermalLevel(level: WasmPoolThermalLevel): Int = withLock {
        currentThermalLevel = level
        if (disposed || !level.requiresTrim) return@withLock 0

        val victims = entries.values
            .filter { it.worldId != activeWorldKey && it.worldId !in pinnedIds }
            .toList()
        if (victims.isEmpty()) return@withLock 0

        for (victim in victims) {
            removeAndRelease(victim, countEviction = true)
        }
        thermalTrims += 1
        victims.size
    }

    /**
     * Convenience overload accepting an Android `PowerManager` thermal status
     * int (`THERMAL_STATUS_NONE = 0` .. `THERMAL_STATUS_SHUTDOWN = 6`).
     */
    fun onThermalLevel(platformThermalStatus: Int): Int =
        onThermalLevel(WasmPoolThermalLevel.fromPlatformStatus(platformThermalStatus))

    /** Captures current pool counters and memory totals. */
    fun stats(): WasmPoolStats = withLock {
        WasmPoolStats(
            warmCount = entries.size,
            totalMemoryBytes = totalMemoryInternal(),
            cacheHits = cacheHits,
            cacheMisses = cacheMisses,
            evictions = evictions,
            thermalTrims = thermalTrims,
        )
    }

    /** Alias for [stats]. */
    fun snapshotStats(): WasmPoolStats = stats()

    /**
     * Releases every resident world exactly once and clears all slots. The pool
     * remains disposed; further mutating calls are rejected or no-ops.
     * Idempotent and safe to call through [close].
     */
    fun dispose() = withLock {
        if (disposed) return@withLock
        disposed = true
        activeWorldKey = null
        val all = entries.values.toList()
        entries.clear()
        pinnedIds.clear()
        for (entry in all) {
            releaseEntry(entry)
        }
    }

    override fun close() = dispose()

    // ---------------------------------------------------------------------------------
    // Internal helpers (all called while holding [lock])
    // ---------------------------------------------------------------------------------

    private fun touch(entry: Entry<T>) {
        entries.remove(entry.worldId)
        entries[entry.worldId] = entry
    }

    // Ensures a value rejected before becoming an Entry (bad memory metadata)
    // is still handed to the release callback once.
    private fun releaseRejectedValueOnce(value: T) {
        runCatching { onRelease(value) }
    }

    private fun resolveMemoryBytes(value: T, explicit: Long?): Long {
        val bytes = try {
            explicit ?: memoryBytesOf(value)
        } catch (t: Throwable) {
            releaseRejectedValueOnce(value)
            throw t
        }
        if (bytes < 0L) {
            releaseRejectedValueOnce(value)
            throw IllegalArgumentException("memoryBytes must be >= 0 (got $bytes)")
        }
        return bytes
    }

    private fun totalMemoryInternal(): Long =
        entries.values.sumOf { it.memoryBytes.coerceAtLeast(0L) }

    private fun lruEvictable(): Entry<T>? =
        entries.values.firstOrNull {
            it.worldId != activeWorldKey && it.worldId !in pinnedIds
        }

    private fun enforceCapacityLimits() {
        while (entries.size > maxWarmWorlds) {
            val victim = lruEvictable() ?: break
            removeAndRelease(victim, countEviction = true)
        }
        while (totalMemoryInternal() > maxTotalMemoryBytes) {
            val victim = lruEvictable() ?: break
            removeAndRelease(victim, countEviction = true)
        }
    }

    private fun removeAndRelease(entry: Entry<T>, countEviction: Boolean) {
        val removed = entries.remove(entry.worldId) ?: return
        if (removed !== entry) {
            // A different entry now owns this id (should not happen under the lock).
            entries[entry.worldId] = removed
            return
        }
        if (activeWorldKey == entry.worldId) {
            activeWorldKey = null
        }
        releaseEntry(entry)
        if (countEviction) {
            evictions += 1
        }
    }

    private fun releaseEntry(entry: Entry<T>) {
        if (!entry.released.compareAndSet(false, true)) return
        try {
            onRelease(entry.value)
        } catch (_: Throwable) {
            // Exact-once release: a throwing callback must not block the rest of cleanup.
        }
    }

    private fun finishSwitch(startedAtNanos: Long) {
        lastSwitchDurationNanos = (nanoTime() - startedAtNanos).coerceAtLeast(0L)
    }

    private fun normalizeWorldId(raw: String): String {
        val key = raw.trim().lowercase(Locale.ROOT)
        require(key.isNotEmpty()) { "worldId must not be blank" }
        return key
    }

    private fun normalizeSha256(raw: String): String {
        val hash = raw.trim().lowercase(Locale.ROOT)
        require(hash.isNotEmpty()) { "sha256Hex must not be blank" }
        return hash
    }

    companion object {
        /**
         * Aura Hub's catalog id. The catalog entry is `blood_aura_stage`
         * ("Blood Aura Stage") with voice aliases `hub` and `home`.
         */
        const val WORLD_HUB: String = "blood_aura_stage"

        /** Aura Pulse catalog id. */
        const val WORLD_PULSE: String = "aura_pulse"

        /** Aura Cinema catalog id. */
        const val WORLD_CINEMA: String = "aura_cinema"

        /** The three headline worlds kept warm for instant switching. */
        val DEFAULT_WARM_WORLD_IDS: List<String> = listOf(
            WORLD_HUB,
            WORLD_PULSE,
            WORLD_CINEMA,
        )

        /** Default maximum number of resident warm world slots. */
        const val DEFAULT_MAX_WARM_WORLDS: Int = 3

        /** Default total warm-pool memory budget: 32 MiB. */
        const val DEFAULT_MAX_TOTAL_MEMORY_BYTES: Long = 32L * 1024L * 1024L

        /** Warm-hit swap target: < 2 ms. */
        const val FAST_SWITCH_BUDGET_MILLIS: Long = 2L
        const val FAST_SWITCH_BUDGET_NANOS: Long = FAST_SWITCH_BUDGET_MILLIS * 1_000_000L
    }
}
