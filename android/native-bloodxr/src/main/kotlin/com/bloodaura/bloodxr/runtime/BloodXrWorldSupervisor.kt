package com.bloodaura.bloodxr.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Lifecycle of a single Blood XR world slot inside [BloodXrWorldSupervisor].
 *
 * Normal flow:
 * `UNLOADED -> LOADING -> ACTIVE -> SUSPENDED -> ACTIVE ... -> DISPOSED`
 *
 * A world that traps, violates ABI validation, or trips the frame watchdog moves
 * to [FAULTED] and its native `bxr_free` handle is always released. Faulted
 * worlds may be retried (FAULTED -> LOADING) or shut down with the supervisor.
 * Suspended worlds evicted by the LRU warm pool or memory budget move back to
 * [UNLOADED] after their handle is freed.
 */
enum class WorldLifecycleState {
    UNLOADED,
    LOADING,
    ACTIVE,
    SUSPENDED,
    FAULTED,
    DISPOSED,
}

/** ABI constants shared with the Blood XR `bxr` host contract (bxr.abi v1). */
object BloodXrRuntimeAbi {
    /** Supported ABI version written into `cfg[CFG_VERSION]`. */
    const val VERSION: Int = 1

    /** Number of config words passed to `bxr_boot`. */
    const val CONFIG_WORDS: Int = 16

    /** Index of the ABI version inside the boot config word array. */
    const val CFG_VERSION_INDEX: Int = 0

    /** WASM linear memory page size (64 KiB). */
    const val PAGE_SIZE_BYTES: Int = 64 * 1024
}

/**
 * Retained per-world custom state: gameplay state words plus the user's dimming
 * and camera preferences. Timestamps and handles are intentionally excluded so
 * snapshots compare cleanly and can be persisted if ever needed.
 */
data class WorldStateSnapshot(
    /** Custom gameplay/state words previously saved by the world (`bxr` state block). */
    val customStateWords: List<Int> = emptyList(),
    /** Stage dim overlay, normally `0f` (bright) .. `1f` (fully dimmed). */
    val dimLevel: Float = 1f,
    /** World-space camera position `[x, y, z]` in metres. */
    val cameraPosition: List<Float> = listOf(0f, 0f, 0f),
    /** Camera orientation quaternion `[x, y, z, w]`. */
    val cameraOrientation: List<Float> = listOf(0f, 0f, 0f, 1f),
) {
    companion object {
        val DEFAULT: WorldStateSnapshot = WorldStateSnapshot()
    }
}

/** Reason a world slot left the healthy lifecycle and became [WorldLifecycleState.FAULTED]. */
enum class WorldFaultReason {
    /** `boot` returned a null handle. */
    BOOT_FAILURE,

    /** `boot`, `stepFrame`, or another native call threw (WASM trap / JNI crash guard). */
    WASM_TRAP,

    /** The booted handle failed ABI config validation (wrong `CFG_VERSION` or unreadable config). */
    ABI_VALIDATION_FAILED,

    /** Frame time exceeded the watchdog budget for the configured consecutive frame count. */
    FRAME_WATCHDOG,

    /** Restoring a retained state snapshot failed on resume or fresh boot. */
    RESTORE_FAILURE,
}

/** Immutable crash diagnostics captured when a world faults. */
data class WorldCrashDiagnostics(
    val worldId: String,
    val reason: WorldFaultReason,
    val message: String,
    val timestampMillis: Long,
    /** Measured duration of the offending frame, when applicable. */
    val frameMillis: Float = 0f,
    /** Number of consecutive slow frames observed when a watchdog fault fired. */
    val consecutiveSlowFrames: Int = 0,
    /** Native handle that was held by the faulted slot (and freed by the supervisor). */
    val faultedHandle: Long? = null,
)

/** A single lifecycle transition, delivered both via [BloodXrWorldSupervisor.state] and callbacks. */
data class WorldLifecycleEvent(
    /** Monotonic per-supervisor sequence number starting at 1. */
    val sequence: Long = 0L,
    val worldId: String,
    val from: WorldLifecycleState,
    val to: WorldLifecycleState,
    val timestampMillis: Long,
    val detail: String? = null,
    val fault: WorldCrashDiagnostics? = null,
)

/** Observable state of one world slot. */
data class WorldSlotState(
    val worldId: String,
    val lifecycle: WorldLifecycleState = WorldLifecycleState.UNLOADED,
    /** Live native handle while resident; null when freed, faulted, evicted, or disposed. */
    val handle: Long? = null,
    val memoryPages: Int = 0,
    /** Last retained state snapshot (saved on suspend, or supplied at activation). */
    val savedState: WorldStateSnapshot? = null,
    val crash: WorldCrashDiagnostics? = null,
    val bootCount: Int = 0,
    val frameCount: Long = 0L,
    val consecutiveSlowFrames: Int = 0,
    val lastActiveAtNanos: Long = 0L,
    val lastFaultAtMillis: Long = 0L,
) {
    /** True when the world owns a native handle (ACTIVE or warm SUSPENDED). */
    val isResident: Boolean
        get() = (lifecycle == WorldLifecycleState.ACTIVE || lifecycle == WorldLifecycleState.SUSPENDED) &&
            handle != null && handle != 0L

    /** True when the world is parked in the warm LRU pool. */
    val isWarm: Boolean
        get() = lifecycle == WorldLifecycleState.SUSPENDED && handle != null && handle != 0L

    /** Approximate bytes of WASM linear memory held by this slot. */
    val memoryBytes: Long
        get() = memoryPages.coerceAtLeast(0).toLong() * BloodXrRuntimeAbi.PAGE_SIZE_BYTES
}

/** Result of one [BloodXrWorldSupervisor.stepFrame] call. */
data class WorldFrameResult(
    /** World whose frame was stepped (the world that faulted if [ok] is false). */
    val worldId: String?,
    val ok: Boolean,
    val fault: WorldCrashDiagnostics? = null,
    /** World active after the call (fallback world when a fault triggered a fallback). */
    val activeWorldId: String? = null,
    /** Time spent stepping and, if needed, faulting and activating the fallback. */
    val switchDurationNanos: Long = 0L,
) {
    val fallbackActivated: Boolean
        get() = fault != null && activeWorldId != null && activeWorldId != worldId
}

/** Immutable snapshot exposed as [BloodXrWorldSupervisor.state]. */
data class WorldSupervisorState(
    val activeWorldId: String? = null,
    val worlds: Map<String, WorldSlotState> = emptyMap(),
    /** Suspended worlds in LRU order, least-recently-used first. */
    val warmWorldIds: List<String> = emptyList(),
    /** Sum of WASM pages for active and warm suspended worlds. */
    val totalMemoryPages: Int = 0,
    val totalMemoryBytes: Long = 0L,
    val lastFault: WorldCrashDiagnostics? = null,
    val lastEvent: WorldLifecycleEvent? = null,
    val swapCount: Int = 0,
    val faultCount: Int = 0,
    val fallbackCount: Int = 0,
    val evictionCount: Int = 0,
    val lastSwitchDurationNanos: Long = 0L,
) {
    val activeWorld: WorldSlotState?
        get() = activeWorldId?.let { worlds[it] }

    val activeHandle: Long?
        get() = activeWorld?.handle

    val warmWorlds: List<WorldSlotState>
        get() = warmWorldIds.mapNotNull { worlds[it] }

    /** True when the last switch stayed inside the 5 ms hot-swap budget. */
    val lastSwitchWasHotSwap: Boolean
        get() = lastSwitchDurationNanos <= BloodXrWorldSupervisor.HOT_SWAP_BUDGET_NANOS
}

/** Tunable supervisor policy. Defaults are the XREAL Aura production values. */
data class BloodXrSupervisorConfig(
    /** Number of suspended worlds retained in the LRU warm pool. */
    val maxWarmWorlds: Int = BloodXrWorldSupervisor.DEFAULT_MAX_WARM_WORLDS,
    /** A frame slower than this (strictly greater) counts toward the hang watchdog. */
    val frameWatchdogMs: Float = BloodXrWorldSupervisor.DEFAULT_FRAME_WATCHDOG_MS,
    /** Consecutive slow frames before the active world is faulted and freed. */
    val watchdogConsecutiveFrames: Int = BloodXrWorldSupervisor.DEFAULT_WATCHDOG_CONSECUTIVE_FRAMES,
    /** Cap on total WASM pages held by active + warm worlds. */
    val maxMemoryPages: Int = BloodXrWorldSupervisor.DEFAULT_MAX_MEMORY_PAGES,
    /** Stage world automatically activated when any world faults. */
    val fallbackWorldId: String = BloodXrWorldSupervisor.DEFAULT_FALLBACK_WORLD_ID,
    /** Expected ABI version validated against `readConfigWords(handle)[CFG_VERSION_INDEX]`. */
    val abiVersion: Int = BloodXrRuntimeAbi.VERSION,
    /** Number of config words passed to [BloodXrRuntimeBackend.boot]. */
    val configWordCount: Int = BloodXrRuntimeAbi.CONFIG_WORDS,
    /** Bytes per WASM page used for byte accounting. */
    val pageSizeBytes: Int = BloodXrRuntimeAbi.PAGE_SIZE_BYTES,
    /** Automatically activate [fallbackWorldId] after an active-world fault. */
    val autoFallbackOnFault: Boolean = true,
) {
    init {
        require(maxWarmWorlds >= 0) { "maxWarmWorlds must be >= 0" }
        require(frameWatchdogMs > 0f) { "frameWatchdogMs must be > 0" }
        require(watchdogConsecutiveFrames >= 1) { "watchdogConsecutiveFrames must be >= 1" }
        require(maxMemoryPages >= 0) { "maxMemoryPages must be >= 0" }
        require(abiVersion > 0) { "abiVersion must be > 0" }
        require(configWordCount >= 1) { "configWordCount must be >= 1" }
        require(pageSizeBytes > 0) { "pageSizeBytes must be > 0" }
    }
}

/**
 * Pluggable bridge to the native Blood XR WASM runtime (`bxr_boot`, `bxr_frame`,
 * `bxr_free`, ...). Every call the supervisor makes into this interface is
 * guarded: a thrown trap or bad return value faults only the offending world.
 */
interface BloodXrRuntimeBackend {
    /**
     * Boots a world (`bxr_boot`). Returns a non-zero native handle, or `0` on failure.
     * [configWords] always has at least one word with the expected ABI version at
     * [BloodXrRuntimeAbi.CFG_VERSION_INDEX].
     */
    fun boot(worldId: String, configWords: IntArray): Long

    /**
     * Steps one XR frame (`bxr_frame`). Returns `0` on success; any non-zero status
     * is treated as a world fault.
     */
    fun stepFrame(handle: Long, frameTimeMillis: Float): Int

    /** Releases a native handle (`bxr_free`). Must be safe to call once per live handle. */
    fun free(handle: Long)

    /**
     * Reads the booted world's ABI config words (`nativeConfig`). The supervisor
     * validates that the array is non-empty and `words[0] == abiVersion`.
     */
    fun readConfigWords(handle: Long): IntArray = intArrayOf(BloodXrRuntimeAbi.VERSION)

    /** Current WASM linear memory size in 64 KiB pages. */
    fun memoryPages(handle: Long): Int = 0

    /** Extracts retained state when the world is suspended. */
    fun readState(handle: Long): WorldStateSnapshot = WorldStateSnapshot.DEFAULT

    /** Restores retained state when a warm world is resumed or a fresh boot requests it. */
    fun restoreState(handle: Long, snapshot: WorldStateSnapshot): Boolean = true

    companion object {
        const val FRAME_OK: Int = 0
    }
}

/** Lifecycle callback. Invoked synchronously on the thread performing the transition. */
fun interface BloodXrLifecycleListener {
    fun onWorldLifecycleEvent(event: WorldLifecycleEvent)
}

/**
 * Multi-world lifecycle supervisor for Blood XR on XREAL Aura.
 *
 * Responsibilities:
 * - Clean per-world lifecycle transitions (`UNLOADED -> LOADING -> ACTIVE ->
 *   SUSPENDED -> FAULTED -> DISPOSED`) with guaranteed `bxr_free` on swap, fault,
 *   eviction, dispose, and failed ABI validation.
 * - Fast hot-swap via an LRU warm pool of up to [BloodXrSupervisorConfig.maxWarmWorlds]
 *   suspended worlds whose handles stay alive and whose custom state words,
 *   dimming, and camera preferences are saved on suspend and restored on resume.
 * - Crash and hang isolation: traps, non-zero frame status, ABI validation failure,
 *   and > [BloodXrSupervisorConfig.frameWatchdogMs] frames for
 *   [BloodXrSupervisorConfig.watchdogConsecutiveFrames] consecutive frames fault the
 *   offending world and automatically fall back to `blood_aura_stage`.
 * - Memory budget accounting over active + warm worlds (64 KiB pages), evicting
 *   least-recently-used warm worlds until the total fits.
 *
 * All mutating methods are thread-safe (serialised on an internal lock). Lifecycle
 * listeners run synchronously while that lock is held, so they should only read
 * [state] or hand work off to another thread.
 */
class BloodXrWorldSupervisor(
    private val backend: BloodXrRuntimeBackend,
    private val config: BloodXrSupervisorConfig = BloodXrSupervisorConfig(),
    private val nanoTime: () -> Long = { System.nanoTime() },
    private val wallClockMillis: () -> Long = { System.currentTimeMillis() },
) : Closeable {
    private val lock = Any()
    private val slots = LinkedHashMap<String, WorldSlotState>()

    /** Warm suspended world ids ordered least-recently-used first. */
    private val warmOrder = ArrayList<String>()
    private val listeners = CopyOnWriteArrayList<BloodXrLifecycleListener>()

    private var activeWorldId: String? = null
    private var disposed = false
    private var eventSequence = 0L

    private val _state = MutableStateFlow(WorldSupervisorState())
    val state: StateFlow<WorldSupervisorState> = _state.asStateFlow()

    private inline fun <T> withLock(block: () -> T): T = synchronized(lock) { block() }

    /** Registers a lifecycle listener. Registering the same listener twice is a no-op. */
    fun addLifecycleListener(listener: BloodXrLifecycleListener) {
        listeners.addIfAbsent(listener)
    }

    /** Removes a previously registered lifecycle listener. */
    fun removeLifecycleListener(listener: BloodXrLifecycleListener) {
        listeners.remove(listener)
    }

    /**
     * Registers a lambda lifecycle callback and returns its listener handle so it
     * can be passed to [removeLifecycleListener].
     */
    fun onLifecycleEvent(callback: (WorldLifecycleEvent) -> Unit): BloodXrLifecycleListener {
        val listener = BloodXrLifecycleListener { callback(it) }
        addLifecycleListener(listener)
        return listener
    }

    /** True once [dispose] has run. */
    val isDisposed: Boolean
        get() = withLock { disposed }

    /** True when [worldId] is parked in the warm LRU pool with a live handle. */
    fun isWarm(worldId: String): Boolean = withLock {
        val slot = slots[worldId]
        slot != null && slot.lifecycle == WorldLifecycleState.SUSPENDED && slot.handle != null && slot.handle != 0L
    }

    /**
     * Hot-swaps to [worldId].
     *
     * The currently active world is suspended into the warm LRU pool (state saved,
     * handle kept resident). If [worldId] is already warm it is resumed in place
     * with [restoreState] (or its last retained snapshot) without calling `boot`.
     * Otherwise it is freshly booted, after which warm worlds are pruned to both
     * the warm-count cap and the memory budget.
     *
     * If the requested world faults and [BloodXrSupervisorConfig.autoFallbackOnFault]
     * is enabled, `blood_aura_stage` is activated and this method returns `false`
     * (the requested world did not become active). Passing an explicit
     * [restoreState] applies that snapshot at activation, or to the active world if
     * it is already the requested target.
     */
    fun switchWorld(worldId: String, restoreState: WorldStateSnapshot? = null): Boolean = withLock {
        if (disposed) return@withLock false
        val target = worldId.trim()
        if (target.isEmpty()) return@withLock false

        val startedAt = nanoTime()
        val currentId = activeWorldId
        if (currentId == target) {
            if (restoreState == null) return@withLock true
            val slot = slots[target] ?: return@withLock false
            val handle = slot.handle ?: return@withLock false
            if (!safeRestore(handle, restoreState)) {
                faultSlot(target, WorldFaultReason.RESTORE_FAILURE, "restoreState failed on active world")
                tryFallback(target)
                finishSwitch(startedAt, succeeded = false)
                return@withLock false
            }
            slots[target] = slots.getValue(target).copy(savedState = restoreState)
            publishWorlds()
            return@withLock true
        }

        // Park the current world warm; its handle stays alive for instant resume.
        if (currentId != null) {
            suspendActiveInternal(startedAt)
        }

        val targetSlot = slots[target]
        val targetIsWarm = targetSlot != null &&
            targetSlot.lifecycle == WorldLifecycleState.SUSPENDED &&
            targetSlot.handle != null && targetSlot.handle != 0L

        val activated = if (targetIsWarm) {
            // Resume first, then prune: the resumed world leaves the warm pool, so
            // the pool never over-evicts an unrelated warm world.
            resumeWarmInternal(target, restoreState)
        } else {
            pruneWarmToCapacity()
            loadFreshInternal(target, restoreState)
        }

        if (!activated) {
            // loadFreshInternal/resumeWarmInternal already freed the handle and
            // recorded FAULTED diagnostics. Keep the glasses alive on the stage.
            tryFallback(target)
            finishSwitch(startedAt, succeeded = false)
            return@withLock false
        }

        pruneWarmToCapacity()
        enforceMemoryBudgetInternal()
        finishSwitch(startedAt, succeeded = true)
        true
    }

    /**
     * Moves the active world into the warm LRU pool without activating another
     * world. The handle remains resident; [stepFrame] becomes a no-op until
     * [switchWorld] resumes a world.
     */
    fun suspendActiveWorld(): Boolean = withLock {
        if (disposed) return@withLock false
        if (activeWorldId == null) return@withLock false
        val suspended = suspendActiveInternal(nanoTime())
        if (suspended) {
            pruneWarmToCapacity()
            enforceMemoryBudgetInternal()
        }
        suspended
    }

    /**
     * Steps the active world by one XR frame.
     *
     * Wraps [BloodXrRuntimeBackend.stepFrame] in the crash guard and frame-time
     * watchdog. If the world throws, returns a non-zero status, or exceeds
     * [BloodXrSupervisorConfig.frameWatchdogMs] for
     * [BloodXrSupervisorConfig.watchdogConsecutiveFrames] consecutive frames, its
     * handle is freed, the slot becomes [WorldLifecycleState.FAULTED] with
     * diagnostics, and the stage fallback world is activated.
     *
     * Also refreshes the active world's WASM memory pages and evicts warm worlds
     * if the budget is exceeded.
     */
    fun stepFrame(frameTimeMillis: Float = DEFAULT_FRAME_TIME_MS): WorldFrameResult = withLock {
        val startedAt = nanoTime()
        if (disposed) {
            return@withLock WorldFrameResult(worldId = null, ok = false, activeWorldId = null)
        }
        val id = activeWorldId
            ?: return@withLock WorldFrameResult(worldId = null, ok = false, activeWorldId = null)
        val slot = slots[id]
        val handle = slot?.handle
        if (slot == null || slot.lifecycle != WorldLifecycleState.ACTIVE || handle == null || handle == 0L) {
            return@withLock WorldFrameResult(worldId = id, ok = false, activeWorldId = activeWorldId)
        }

        val frameStartedAt = nanoTime()
        val status: Int = try {
            backend.stepFrame(handle, frameTimeMillis)
        } catch (t: Throwable) {
            val elapsedMs = nanosToMillis(nanoTime() - frameStartedAt)
            val diagnostics = faultSlot(
                worldId = id,
                reason = WorldFaultReason.WASM_TRAP,
                message = "stepFrame trapped: ${describeThrowable(t)}",
                frameMillis = elapsedMs,
                slowFrames = slot.consecutiveSlowFrames + 1,
            )
            tryFallback(id)
            publishWorlds()
            return@withLock WorldFrameResult(
                worldId = id,
                ok = false,
                fault = diagnostics,
                activeWorldId = activeWorldId,
                switchDurationNanos = (nanoTime() - startedAt).coerceAtLeast(0L),
            )
        }
        val elapsedNanos = (nanoTime() - frameStartedAt).coerceAtLeast(0L)
        val elapsedMs = nanosToMillis(elapsedNanos)

        if (status != BloodXrRuntimeBackend.FRAME_OK) {
            val diagnostics = faultSlot(
                worldId = id,
                reason = WorldFaultReason.WASM_TRAP,
                message = "stepFrame returned non-zero status $status",
                frameMillis = elapsedMs,
                slowFrames = slot.consecutiveSlowFrames + 1,
            )
            tryFallback(id)
            publishWorlds()
            return@withLock WorldFrameResult(
                worldId = id,
                ok = false,
                fault = diagnostics,
                activeWorldId = activeWorldId,
                switchDurationNanos = (nanoTime() - startedAt).coerceAtLeast(0L),
            )
        }

        var slowFrames = 0
        if (elapsedMs > config.frameWatchdogMs) {
            slowFrames = slot.consecutiveSlowFrames + 1
            if (slowFrames >= config.watchdogConsecutiveFrames) {
                val diagnostics = faultSlot(
                    worldId = id,
                    reason = WorldFaultReason.FRAME_WATCHDOG,
                    message = "frame watchdog: ${elapsedMs} ms exceeded ${config.frameWatchdogMs} ms " +
                        "for $slowFrames consecutive frames",
                    frameMillis = elapsedMs,
                    slowFrames = slowFrames,
                )
                tryFallback(id)
                publishWorlds()
                return@withLock WorldFrameResult(
                    worldId = id,
                    ok = false,
                    fault = diagnostics,
                    activeWorldId = activeWorldId,
                    switchDurationNanos = (nanoTime() - startedAt).coerceAtLeast(0L),
                )
            }
        }

        val current = slots[id] ?: slot
        val refreshedPages = readPagesSafe(handle, current.memoryPages)
        slots[id] = current.copy(
            frameCount = current.frameCount + 1,
            consecutiveSlowFrames = slowFrames,
            memoryPages = refreshedPages,
        )
        publishWorlds()
        enforceMemoryBudgetInternal()
        WorldFrameResult(
            worldId = id,
            ok = true,
            fault = null,
            activeWorldId = activeWorldId,
            switchDurationNanos = 0L,
        )
    }

    /**
     * Evicts least-recently-used warm worlds until total active + warm WASM pages
     * fit within [BloodXrSupervisorConfig.maxMemoryPages]. Active worlds are never
     * evicted. Returns the ids of evicted worlds.
     */
    fun enforceMemoryBudget(): List<String> = withLock {
        if (disposed) return@withLock emptyList()
        enforceMemoryBudgetInternal()
    }

    /**
     * Explicitly unloads a world, freeing its handle if resident. Active worlds
     * become inactive; suspended worlds are removed from the warm pool; faulted or
     * unloaded slots are reset to UNLOADED. Returns false if nothing was unloaded.
     */
    fun unloadWorld(worldId: String): Boolean = withLock {
        if (disposed) return@withLock false
        val slot = slots[worldId] ?: return@withLock false
        when (slot.lifecycle) {
            WorldLifecycleState.ACTIVE -> {
                activeWorldId = null
                warmOrder.remove(worldId)
                safeFree(slot.handle, worldId)
                slots[worldId] = slot.copy(
                    lifecycle = WorldLifecycleState.UNLOADED,
                    handle = null,
                    memoryPages = 0,
                    savedState = null,
                    consecutiveSlowFrames = 0,
                )
                publishWorlds()
                emitEvent(worldId, WorldLifecycleState.ACTIVE, WorldLifecycleState.UNLOADED, detail = "unload")
                true
            }

            WorldLifecycleState.SUSPENDED -> evictWarm(worldId, "unload")

            WorldLifecycleState.FAULTED -> {
                slots[worldId] = slot.copy(
                    lifecycle = WorldLifecycleState.UNLOADED,
                    handle = null,
                    memoryPages = 0,
                    savedState = null,
                    crash = null,
                    consecutiveSlowFrames = 0,
                )
                publishWorlds()
                emitEvent(worldId, WorldLifecycleState.FAULTED, WorldLifecycleState.UNLOADED, detail = "unload")
                true
            }

            WorldLifecycleState.UNLOADED,
            WorldLifecycleState.LOADING,
            WorldLifecycleState.DISPOSED,
            -> false
        }
    }

    /**
     * Frees every live handle exactly once (active and warm worlds), transitions
     * all tracked slots to [WorldLifecycleState.DISPOSED], and makes all further
     * mutating calls no-ops. Idempotent and safe to call through [close].
     */
    fun dispose() = withLock {
        if (disposed) return@withLock
        disposed = true
        activeWorldId = null
        warmOrder.clear()
        for (id in slots.keys.toList()) {
            val slot = slots[id] ?: continue
            val from = slot.lifecycle
            val handle = slot.handle
            safeFree(handle, id)
            slots[id] = slot.copy(
                lifecycle = WorldLifecycleState.DISPOSED,
                handle = null,
                memoryPages = 0,
                savedState = null,
                consecutiveSlowFrames = 0,
            )
            publishWorlds()
            if (from != WorldLifecycleState.DISPOSED) {
                emitEvent(id, from, WorldLifecycleState.DISPOSED, detail = "dispose")
            }
        }
        publishWorlds()
    }

    override fun close() = dispose()

    // ---------------------------------------------------------------------------------
    // Internal lifecycle helpers (all called while holding [lock])
    // ---------------------------------------------------------------------------------

    private fun suspendActiveInternal(nowNanos: Long): Boolean {
        val id = activeWorldId ?: return false
        val slot = slots[id] ?: return false
        if (slot.lifecycle != WorldLifecycleState.ACTIVE) return false
        val handle = slot.handle ?: return false

        // Retained state is best-effort: a failing readState must not lose the
        // previously saved snapshot or leak the handle.
        val snapshot = safeReadState(handle) ?: slot.savedState
        activeWorldId = null
        warmOrder.remove(id)
        warmOrder.add(id)
        slots[id] = slot.copy(
            lifecycle = WorldLifecycleState.SUSPENDED,
            savedState = snapshot,
            consecutiveSlowFrames = 0,
            lastActiveAtNanos = nowNanos,
        )
        publishWorlds()
        emitEvent(id, WorldLifecycleState.ACTIVE, WorldLifecycleState.SUSPENDED, detail = "suspend")
        return true
    }

    private fun resumeWarmInternal(worldId: String, explicitRestore: WorldStateSnapshot?): Boolean {
        val slot = slots[worldId] ?: return false
        val handle = slot.handle ?: return false
        if (slot.lifecycle != WorldLifecycleState.SUSPENDED || handle == 0L) return false

        val snapshot = explicitRestore ?: slot.savedState
        if (snapshot != null && !safeRestore(handle, snapshot)) {
            faultSlot(
                worldId = worldId,
                reason = WorldFaultReason.RESTORE_FAILURE,
                message = "restoreState failed while resuming warm world",
            )
            return false
        }

        val pages = readPagesSafe(handle, slot.memoryPages)
        warmOrder.remove(worldId)
        activeWorldId = worldId
        slots[worldId] = slot.copy(
            lifecycle = WorldLifecycleState.ACTIVE,
            memoryPages = pages,
            savedState = snapshot,
            crash = null,
            consecutiveSlowFrames = 0,
            lastActiveAtNanos = nanoTime(),
        )
        publishWorlds()
        emitEvent(worldId, WorldLifecycleState.SUSPENDED, WorldLifecycleState.ACTIVE, detail = "resume")
        return true
    }

    private fun loadFreshInternal(worldId: String, restore: WorldStateSnapshot?): Boolean {
        val existing = slots[worldId]
        if (existing != null) {
            if (existing.lifecycle == WorldLifecycleState.DISPOSED) return false
            // Defensive: never leak an unexpected resident handle on the same slot.
            if (existing.handle != null && existing.handle != 0L) {
                safeFree(existing.handle, worldId)
            }
            warmOrder.remove(worldId)
            if (activeWorldId == worldId) activeWorldId = null
            slots[worldId] = existing.copy(
                lifecycle = WorldLifecycleState.UNLOADED,
                handle = null,
                memoryPages = 0,
                savedState = null,
                crash = null,
                consecutiveSlowFrames = 0,
            )
        } else {
            slots[worldId] = WorldSlotState(worldId = worldId, lifecycle = WorldLifecycleState.UNLOADED)
        }

        transition(worldId, WorldLifecycleState.LOADING, detail = "boot") { base ->
            base.copy(
                handle = null,
                memoryPages = 0,
                savedState = null,
                crash = null,
                consecutiveSlowFrames = 0,
            )
        }

        val configWords = IntArray(config.configWordCount)
        configWords[BloodXrRuntimeAbi.CFG_VERSION_INDEX] = config.abiVersion

        val handle: Long = try {
            backend.boot(worldId, configWords)
        } catch (t: Throwable) {
            faultSlot(
                worldId = worldId,
                reason = WorldFaultReason.WASM_TRAP,
                message = "boot trapped: ${describeThrowable(t)}",
            )
            return false
        }
        if (handle == 0L) {
            faultSlot(
                worldId = worldId,
                reason = WorldFaultReason.BOOT_FAILURE,
                message = "boot returned a null handle",
            )
            return false
        }

        // Record the handle immediately so every later failure path frees it.
        slots[worldId] = slots.getValue(worldId).copy(handle = handle)

        val abiValid: Boolean = try {
            val words = backend.readConfigWords(handle)
            words.isNotEmpty() && words[BloodXrRuntimeAbi.CFG_VERSION_INDEX] == config.abiVersion
        } catch (t: Throwable) {
            faultSlot(
                worldId = worldId,
                reason = WorldFaultReason.ABI_VALIDATION_FAILED,
                message = "ABI validation threw: ${describeThrowable(t)}",
            )
            return false
        }
        if (!abiValid) {
            faultSlot(
                worldId = worldId,
                reason = WorldFaultReason.ABI_VALIDATION_FAILED,
                message = "ABI validation failed: expected config version ${config.abiVersion}",
            )
            return false
        }

        if (restore != null && !safeRestore(handle, restore)) {
            faultSlot(
                worldId = worldId,
                reason = WorldFaultReason.RESTORE_FAILURE,
                message = "restoreState failed after fresh boot",
            )
            return false
        }

        val pages = readPagesSafe(handle, 0)
        activeWorldId = worldId
        transition(worldId, WorldLifecycleState.ACTIVE, detail = "boot") { base ->
            base.copy(
                handle = handle,
                memoryPages = pages,
                savedState = restore,
                crash = null,
                consecutiveSlowFrames = 0,
                bootCount = base.bootCount + 1,
                lastActiveAtNanos = nanoTime(),
            )
        }
        return true
    }

    private fun faultSlot(
        worldId: String,
        reason: WorldFaultReason,
        message: String,
        frameMillis: Float = 0f,
        slowFrames: Int = 0,
    ): WorldCrashDiagnostics {
        val existing = slots[worldId]
            ?: WorldSlotState(worldId = worldId, lifecycle = WorldLifecycleState.UNLOADED)
        val faultedHandle = existing.handle
        // bxr_free is guaranteed on every fault path, even if the free itself traps.
        safeFree(faultedHandle, worldId)
        warmOrder.remove(worldId)
        if (activeWorldId == worldId) activeWorldId = null

        val now = wallClockMillis()
        val diagnostics = WorldCrashDiagnostics(
            worldId = worldId,
            reason = reason,
            message = message,
            timestampMillis = now,
            frameMillis = frameMillis,
            consecutiveSlowFrames = slowFrames,
            faultedHandle = faultedHandle,
        )
        val from = existing.lifecycle
        slots[worldId] = existing.copy(
            lifecycle = WorldLifecycleState.FAULTED,
            handle = null,
            memoryPages = 0,
            savedState = null,
            crash = diagnostics,
            consecutiveSlowFrames = 0,
            lastFaultAtMillis = now,
        )
        _state.value = _state.value.copy(
            faultCount = _state.value.faultCount + 1,
            lastFault = diagnostics,
        )
        publishWorlds()
        emitEvent(worldId, from, WorldLifecycleState.FAULTED, detail = reason.name, fault = diagnostics)
        return diagnostics
    }

    private fun tryFallback(faultedWorldId: String): Boolean {
        if (disposed || !config.autoFallbackOnFault) return false
        val fallbackId = config.fallbackWorldId.trim()
        if (fallbackId.isEmpty() || fallbackId == faultedWorldId) return false

        val fallbackSlot = slots[fallbackId]
        val fallbackIsWarm = fallbackSlot != null &&
            fallbackSlot.lifecycle == WorldLifecycleState.SUSPENDED &&
            fallbackSlot.handle != null && fallbackSlot.handle != 0L

        val activated = if (fallbackIsWarm) {
            resumeWarmInternal(fallbackId, null)
        } else {
            pruneWarmToCapacity()
            loadFreshInternal(fallbackId, null)
        }
        if (!activated) {
            publishWorlds()
            return false
        }
        pruneWarmToCapacity()
        enforceMemoryBudgetInternal()
        _state.value = _state.value.copy(fallbackCount = _state.value.fallbackCount + 1)
        publishWorlds()
        return true
    }

    private fun evictWarm(worldId: String, reason: String): Boolean {
        val slot = slots[worldId] ?: return false
        if (slot.lifecycle != WorldLifecycleState.SUSPENDED) return false
        safeFree(slot.handle, worldId)
        warmOrder.remove(worldId)
        slots[worldId] = slot.copy(
            lifecycle = WorldLifecycleState.UNLOADED,
            handle = null,
            memoryPages = 0,
            savedState = null,
            crash = null,
            consecutiveSlowFrames = 0,
        )
        _state.value = _state.value.copy(evictionCount = _state.value.evictionCount + 1)
        publishWorlds()
        emitEvent(worldId, WorldLifecycleState.SUSPENDED, WorldLifecycleState.UNLOADED, detail = "evicted:$reason")
        return true
    }

    private fun pruneWarmToCapacity(): List<String> {
        val evicted = mutableListOf<String>()
        while (currentWarmIds().size > config.maxWarmWorlds) {
            val victim = currentWarmIds().firstOrNull() ?: break
            if (evictWarm(victim, "lru")) {
                evicted.add(victim)
            } else {
                warmOrder.remove(victim)
            }
        }
        return evicted
    }

    private fun enforceMemoryBudgetInternal(): List<String> {
        val evicted = mutableListOf<String>()
        while (totalMemoryPagesInternal() > config.maxMemoryPages) {
            val victim = currentWarmIds().firstOrNull() ?: break
            if (evictWarm(victim, "memory_budget")) {
                evicted.add(victim)
            } else {
                warmOrder.remove(victim)
            }
        }
        return evicted
    }

    private fun finishSwitch(startedAtNanos: Long, succeeded: Boolean) {
        val elapsed = (nanoTime() - startedAtNanos).coerceAtLeast(0L)
        _state.value = _state.value.copy(
            swapCount = _state.value.swapCount + if (succeeded) 1 else 0,
            lastSwitchDurationNanos = elapsed,
        )
        publishWorlds()
    }

    private fun transition(
        worldId: String,
        to: WorldLifecycleState,
        detail: String? = null,
        mutate: (WorldSlotState) -> WorldSlotState = { it },
    ): WorldSlotState {
        val before = slots.getValue(worldId)
        val next = mutate(before).copy(lifecycle = to)
        slots[worldId] = next
        publishWorlds()
        emitEvent(worldId, before.lifecycle, to, detail = detail, fault = next.crash)
        return next
    }

    private fun totalMemoryPagesInternal(): Int = slots.values
        .filter {
            it.lifecycle == WorldLifecycleState.ACTIVE || it.lifecycle == WorldLifecycleState.SUSPENDED
        }
        .sumOf { it.memoryPages.coerceAtLeast(0) }

    private fun currentWarmIds(): List<String> = warmOrder.filter { id ->
        val slot = slots[id]
        slot != null && slot.lifecycle == WorldLifecycleState.SUSPENDED
    }

    private fun publishWorlds() {
        val pages = totalMemoryPagesInternal()
        _state.value = _state.value.copy(
            activeWorldId = activeWorldId,
            worlds = slots.toMap(),
            warmWorldIds = currentWarmIds(),
            totalMemoryPages = pages,
            totalMemoryBytes = pages.toLong() * config.pageSizeBytes.toLong(),
        )
    }

    private fun emitEvent(
        worldId: String,
        from: WorldLifecycleState,
        to: WorldLifecycleState,
        detail: String? = null,
        fault: WorldCrashDiagnostics? = null,
    ) {
        val event = WorldLifecycleEvent(
            sequence = ++eventSequence,
            worldId = worldId,
            from = from,
            to = to,
            timestampMillis = wallClockMillis(),
            detail = detail,
            fault = fault,
        )
        _state.value = _state.value.copy(lastEvent = event)
        for (listener in listeners) {
            try {
                listener.onWorldLifecycleEvent(event)
            } catch (_: Throwable) {
                // A broken listener must never interrupt lifecycle transitions or
                // prevent another world's handle from being freed.
            }
        }
    }

    private fun safeFree(handle: Long?, worldId: String) {
        if (handle == null || handle == 0L) return
        try {
            backend.free(handle)
        } catch (_: Throwable) {
            // bxr_free was attempted; the handle is dropped from the slot regardless.
        }
    }

    private fun safeRestore(handle: Long, snapshot: WorldStateSnapshot): Boolean = try {
        backend.restoreState(handle, snapshot)
    } catch (_: Throwable) {
        false
    }

    private fun safeReadState(handle: Long): WorldStateSnapshot? = try {
        backend.readState(handle)
    } catch (_: Throwable) {
        null
    }

    private fun readPagesSafe(handle: Long, fallback: Int): Int = try {
        backend.memoryPages(handle).coerceAtLeast(0)
    } catch (_: Throwable) {
        fallback.coerceAtLeast(0)
    }

    private fun nanosToMillis(nanos: Long): Float = nanos.coerceAtLeast(0L) / 1_000_000f

    private fun describeThrowable(t: Throwable): String {
        val message = t.message
        return if (message.isNullOrBlank()) t::class.java.simpleName else "${t::class.java.simpleName}: $message"
    }

    companion object {
        /** Default number of suspended worlds kept hot for instant swap. */
        const val DEFAULT_MAX_WARM_WORLDS: Int = 3

        /** Default frame-time watchdog threshold (ms); 3 consecutive frames above this fault the world. */
        const val DEFAULT_FRAME_WATCHDOG_MS: Float = 50f

        /** Default number of consecutive slow frames before the watchdog faults a world. */
        const val DEFAULT_WATCHDOG_CONSECUTIVE_FRAMES: Int = 3

        /** Default total WASM memory cap in 64 KiB pages (256 pages = 16 MB). */
        const val DEFAULT_MAX_MEMORY_PAGES: Int = 256

        /** Stage world activated automatically when any other world faults. */
        const val DEFAULT_FALLBACK_WORLD_ID: String = "blood_aura_stage"

        /** Default frame delta used when [stepFrame] is called without one (~120 Hz). */
        const val DEFAULT_FRAME_TIME_MS: Float = 1000f / 120f

        /** Hot-swap / warm-resume performance target: 5 ms. */
        const val HOT_SWAP_BUDGET_MILLIS: Long = 5L
        const val HOT_SWAP_BUDGET_NANOS: Long = HOT_SWAP_BUDGET_MILLIS * 1_000_000L
    }
}
