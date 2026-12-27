package com.bloodaura.bloodxr.runtime

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.round

/**
 * Violations emitted by [WasmExecutionGuard] while policing a Blood XR WebAssembly module.
 *
 * Violations accumulate on the guard from module load / [WasmExecutionGuard.reset]
 * until the next reset so diagnostics can inspect everything that happened in a session.
 */
enum class WasmViolation {
    /** Linear memory grew beyond the post-warmup baseline in strict (production) mode. */
    MEMORY_GROWTH_AFTER_WARMUP,

    /** Linear memory kept growing frame after frame, indicating a steady leak. */
    MEMORY_LEAK_DETECTED,

    /** Linear memory exceeded the configured per-world ceiling ([WasmGuardConfig.maxPages]). */
    MEMORY_LIMIT_EXCEEDED,

    /** Linear memory exceeded the absolute Aura Compute Puck hard cap ([WasmExecutionGuard.MAX_HARD_CAP_PAGES]). */
    MEMORY_HARD_LIMIT_EXCEEDED,

    /** A single frame consumed more instruction fuel than the thermally-adjusted allowance. */
    FUEL_EXHAUSTED,

    /** Fuel was exhausted on too many consecutive frames; the module is starved. */
    FUEL_STARVATION,

    /** A single frame took more than [WasmGuardConfig.spikeFraction] of the frame budget. */
    FRAME_SPIKE,

    /** A frame overran the active refresh-rate frame budget. */
    FRAME_OVERRUN,

    /** Frames overran the budget for [WasmGuardConfig.sustainedOverrunFrames] consecutive frames. */
    SUSTAINED_OVERRUN,

    /** The watchdog lowered (or recommends lowering) the refresh tier to recover headroom. */
    REFRESH_STEP_DOWN_RECOMMENDED,

    /** A host import is not covered by the granted capability set. */
    DISALLOWED_IMPORT,

    /** The module attempted to reach the network, which Blood XR worlds never permit. */
    NETWORK_ACCESS_DENIED,
}

/** Graduated thermal pressure applied to the WebAssembly instruction fuel allowance. */
enum class WasmThermalPressure(val fuelScale: Float) {
    NOMINAL(1.0f),
    WARM(0.85f),
    HOT(0.65f),
    CRITICAL(0.40f),
}

/** Memory strictness profile: production forbids page growth after warmup; development tolerates it. */
enum class WasmMemoryStrictness {
    PROD_STRICT,
    DEV_PERMISSIVE,
}

/** Host capabilities that can be granted to a Blood XR WebAssembly module. */
enum class WasmCapability {
    CLOCK,
    HAND_TRACKING,
    AUDIO_EVENTS,
    PERSISTENT_KV,

    /** Marker capability for network/socket imports. It can never be granted to a world. */
    NETWORK_DENIED,
}

/**
 * Tuning for [WasmExecutionGuard].
 *
 * Defaults target a 120 Hz world with an 8 MB (128 page) linear memory ceiling and a
 * 32 MB (512 page) hard cap. Use [production] / [development] (or [forEnvironment])
 * to switch between zero-growth-after-warmup enforcement and the permissive dev profile.
 */
data class WasmGuardConfig(
    val targetRefreshHz: Int = 120,
    val maxPages: Int = WasmExecutionGuard.DEFAULT_MAX_PAGES,
    val hardCapPages: Int = WasmExecutionGuard.MAX_HARD_CAP_PAGES,
    val memoryStrictness: WasmMemoryStrictness = WasmMemoryStrictness.PROD_STRICT,
    val memoryWarmupFrames: Int = 30,
    val leakConsecutiveGrowthFrames: Int = 6,
    val sustainedOverrunFrames: Int = 5,
    val spikeFraction: Double = 0.5,
    val rollingWindowFrames: Int = 120,
    val fuelSafetyHeadroomFraction: Float = 0.10f,
    val maxConsecutiveFuelExhaustions: Int = 3,
    val terminateOnFloorSustainedOverrun: Boolean = true,
) {
    /** Whether any page growth after warmup is itself a terminating violation. */
    val strictNoGrowthAfterWarmup: Boolean
        get() = memoryStrictness == WasmMemoryStrictness.PROD_STRICT

    init {
        require(targetRefreshHz > 0) { "targetRefreshHz must be positive" }
        require(hardCapPages in 1..WasmExecutionGuard.MAX_HARD_CAP_PAGES) {
            "hardCapPages must be in 1..${WasmExecutionGuard.MAX_HARD_CAP_PAGES}"
        }
        require(maxPages in 1..hardCapPages) { "maxPages must be in 1..hardCapPages" }
        require(memoryWarmupFrames >= 0) { "memoryWarmupFrames must not be negative" }
        require(leakConsecutiveGrowthFrames > 0) { "leakConsecutiveGrowthFrames must be positive" }
        require(sustainedOverrunFrames > 0) { "sustainedOverrunFrames must be positive" }
        require(spikeFraction.isFinite() && spikeFraction > 0.0 && spikeFraction <= 1.0) {
            "spikeFraction must be finite and in (0, 1]"
        }
        require(rollingWindowFrames > 0) { "rollingWindowFrames must be positive" }
        require(
            fuelSafetyHeadroomFraction.isFinite() &&
                fuelSafetyHeadroomFraction >= 0f &&
                fuelSafetyHeadroomFraction < 0.5f,
        ) { "fuelSafetyHeadroomFraction must be finite and in [0, 0.5)" }
        require(maxConsecutiveFuelExhaustions > 0) {
            "maxConsecutiveFuelExhaustions must be positive"
        }
    }

    companion object {
        /** Production profile: zero linear-memory growth allowed after warmup. */
        fun production(targetRefreshHz: Int = 120): WasmGuardConfig = WasmGuardConfig(
            targetRefreshHz = targetRefreshHz,
            memoryStrictness = WasmMemoryStrictness.PROD_STRICT,
        )

        /** Development profile: growth up to [maxPages] is tolerated but leaks are still detected. */
        fun development(targetRefreshHz: Int = 120): WasmGuardConfig = WasmGuardConfig(
            targetRefreshHz = targetRefreshHz,
            memoryStrictness = WasmMemoryStrictness.DEV_PERMISSIVE,
            memoryWarmupFrames = 120,
            leakConsecutiveGrowthFrames = 12,
        )

        fun forEnvironment(development: Boolean, targetRefreshHz: Int = 120): WasmGuardConfig =
            if (development) development(targetRefreshHz) else production(targetRefreshHz)
    }
}

/** Result of validating a module's host import table against the capability sandbox. */
data class WasmImportValidation(
    val allowedImports: List<String>,
    val deniedImports: List<String>,
    val grantedCapabilities: Set<WasmCapability>,
    val networkAccessRequested: Boolean,
) {
    val accepted: Boolean get() = deniedImports.isEmpty()

    fun isImportAllowed(name: String): Boolean = name.trim() in allowedImports

    fun hasCapability(capability: WasmCapability): Boolean = capability in grantedCapabilities
}

/**
 * Capability sandbox for WebAssembly host imports.
 *
 * Blood XR worlds are pure deterministic compute/render modules: host imports resolve to one
 * of the known capabilities, unknown imports are denied by default, and any network/socket
 * style import is classified as [WasmCapability.NETWORK_DENIED] and can never be granted.
 */
class WasmCapabilityPolicy(
    val allowedCapabilities: Set<WasmCapability> = DEFAULT_ALLOWED_CAPABILITIES,
) {
    init {
        require(WasmCapability.NETWORK_DENIED !in allowedCapabilities) {
            "NETWORK_DENIED can never be granted to a Blood XR world"
        }
    }

    /** True when [capability] is safe and present in [allowedCapabilities]. */
    fun isGranted(capability: WasmCapability): Boolean =
        capability != WasmCapability.NETWORK_DENIED && capability in allowedCapabilities

    /**
     * Maps an arbitrary host import name (for example `env.clock_time_get`,
     * `xr.hand_tracking` or `wasi_snapshot_preview1.sock_accept`) to its capability.
     * Returns null for unknown imports, which are denied by default.
     */
    fun classifyImport(importName: String): WasmCapability? {
        val normalized = importName.trim().lowercase()
        if (normalized.isEmpty()) {
            return null
        }
        val module = normalized.substringBefore('.')
        val field = normalized.substringAfterLast('.')
        val tokens = normalized.split(NON_ALNUM).filter { it.isNotEmpty() }
        val tokenSet = tokens.toSet()

        val networkModules = setOf(
            "net", "network", "socket", "sockets", "http", "https", "tcp", "udp", "ws", "wss", "fetch",
        )
        val networkTokens = setOf(
            "socket", "sockets", "network", "tcp", "udp", "http", "https", "dns", "fetch",
            "websocket", "connect", "bind", "listen", "accept", "sendto", "recvfrom", "url",
            "shutdown",
        )
        if (module in networkModules ||
            field.startsWith("sock") ||
            tokenSet.any { it in networkTokens } ||
            normalized.contains("://") ||
            normalized.contains("network_")
        ) {
            return WasmCapability.NETWORK_DENIED
        }

        val handTokens = setOf("hand", "hands", "handtracking", "handpose", "controller", "pinch", "grab")
        if (tokenSet.any { it in handTokens } ||
            normalized.contains("hand_") ||
            normalized.contains("hand.")
        ) {
            return WasmCapability.HAND_TRACKING
        }

        val audioTokens = setOf("audio", "sound", "speaker", "spatialaudio", "haptic")
        if (tokenSet.any { it in audioTokens } || normalized.contains("audio")) {
            return WasmCapability.AUDIO_EVENTS
        }

        val kvTokens = setOf("kv", "storage", "persistent", "prefs", "preferences", "keyvalue")
        if (tokenSet.any { it in kvTokens } ||
            field.contains("kv") ||
            module == "kv"
        ) {
            return WasmCapability.PERSISTENT_KV
        }

        val clockTokens = setOf("clock", "time", "monotonic", "timestamp", "now", "timer", "performance")
        if (tokenSet.any { it in clockTokens } || normalized.contains("clock")) {
            return WasmCapability.CLOCK
        }

        return null
    }

    /** True when [importName] resolves to a granted capability. */
    fun isImportAllowed(importName: String): Boolean {
        val capability = classifyImport(importName) ?: return false
        return isGranted(capability)
    }

    companion object {
        private val NON_ALNUM = Regex("[^a-z0-9]+")

        val DEFAULT_ALLOWED_CAPABILITIES: Set<WasmCapability> = setOf(
            WasmCapability.CLOCK,
            WasmCapability.HAND_TRACKING,
            WasmCapability.AUDIO_EVENTS,
            WasmCapability.PERSISTENT_KV,
        )

        /** Full safe policy: clock, hand tracking, audio events and persistent KV; no network. */
        fun standard(): WasmCapabilityPolicy = WasmCapabilityPolicy(DEFAULT_ALLOWED_CAPABILITIES)

        /** Restrictive policy granting only a deterministic clock. */
        fun clockOnly(): WasmCapabilityPolicy =
            WasmCapabilityPolicy(setOf(WasmCapability.CLOCK))

        /** Pure compute policy: no host imports at all. */
        fun pureCompute(): WasmCapabilityPolicy = WasmCapabilityPolicy(emptySet())
    }
}

/**
 * Immutable health snapshot produced after every execution event.
 *
 * [violations] is cumulative since module load / reset; [terminated] mirrors
 * [WasmExecutionGuard.shouldTerminate].
 */
data class WasmHealthSnapshot(
    val moduleLoaded: Boolean,
    val targetRefreshHz: Int,
    val recommendedRefreshHz: Int,
    val thermalPressure: WasmThermalPressure,
    val thermalFuelScale: Float,
    val baseFuelAllowance: Long,
    val effectiveFuelAllowance: Long,
    val fuelConsumedLast: Long,
    val fuelRemaining: Long,
    val consecutiveFuelExhaustions: Int,
    val frameIndex: Long,
    val frameBudgetMicros: Double,
    val frameLastMicros: Long,
    val frameUtilization: Float,
    val rollingFrameCount: Int,
    val rollingAvgMicros: Double,
    val rollingP95Micros: Double,
    val rollingMaxMicros: Long,
    val consecutiveOverrunFrames: Int,
    val totalOverrunFrames: Long,
    val spikeFrameCount: Long,
    val initialMemoryPages: Int,
    val warmupMemoryPages: Int,
    val currentMemoryPages: Int,
    val peakMemoryPages: Int,
    val maxMemoryPages: Int,
    val hardCapMemoryPages: Int,
    val memoryCeilingBytes: Long,
    val hardCapBytes: Long,
    val currentMemoryBytes: Long,
    val memoryUtilization: Float,
    val pageGrowthFrames: Int,
    val leakGrowthEvents: Long,
    val refreshStepDowns: Int,
    val violations: Set<WasmViolation>,
    val deniedImports: List<String>,
    val terminated: Boolean,
) {
    fun hasViolation(violation: WasmViolation): Boolean = violation in violations

    val frameHeadroomMicros: Double get() = frameBudgetMicros - frameLastMicros.toDouble()

    val memoryHeadroomPages: Int get() = max(0, maxMemoryPages - currentMemoryPages)
}

/**
 * WASM linear-memory guard, instruction-fuel budgeter and 120 Hz frame watchdog for
 * third-party and built-in Blood XR `.wasm` modules running on the XREAL Aura Compute Puck.
 *
 * Responsibilities:
 *  - **Linear memory**: tracks initial / warmup / current 64 KB pages, enforces [WasmGuardConfig.maxPages]
 *    (default 128 = 8 MB) and the hard cap ([MAX_HARD_CAP_PAGES] = 512 = 32 MB), rejects
 *    post-warmup growth in production and detects steady page creep as [WasmViolation.MEMORY_LEAK_DETECTED].
 *  - **Instruction fuel**: computes per-frame fuel from the active refresh tier
 *    (120 Hz -> 4,000,000, 90 Hz -> 5,500,000, 72 Hz -> 7,000,000), scales it gradually with
 *    [WasmThermalPressure] and reserves [WasmGuardConfig.fuelSafetyHeadroomFraction] headroom.
 *  - **Frame watchdog**: keeps a rolling frame-time window, flags spikes above
 *    [WasmGuardConfig.spikeFraction] of the frame budget, flags [WasmViolation.SUSTAINED_OVERRUN]
 *    after consecutive overrun frames and steps refresh down 120 -> 90 -> 72 Hz or terminates
 *    once already at the 72 Hz floor.
 *  - **Capability sandbox**: validates host imports through [WasmCapabilityPolicy], rejecting
 *    unknown imports and any network attempt.
 *
 * All public methods are synchronized; snapshots are immutable value objects.
 */
class WasmExecutionGuard(
    val config: WasmGuardConfig = WasmGuardConfig(),
    val capabilityPolicy: WasmCapabilityPolicy = WasmCapabilityPolicy.standard(),
) {
    private val targetRefreshHz: Int = normalizeRefreshRate(config.targetRefreshHz)
    private var recommendedRefreshHz: Int = targetRefreshHz
    private var thermalPressure: WasmThermalPressure = WasmThermalPressure.NOMINAL

    private val frameWindow = ArrayDeque<Long>()
    private var frameIndex: Long = 0L
    private var framesSinceLoad: Long = 0L
    private var totalOverrunFrames: Long = 0L
    private var consecutiveOverrunFrames: Int = 0
    private var spikeFrameCount: Long = 0L
    private var refreshStepDowns: Int = 0
    private var lastFrameMicros: Long = 0L
    private var lastFrameBudgetMicros: Double = MICROS_PER_SECOND / recommendedRefreshHz.toDouble()
    private var lastFuelConsumed: Long = 0L
    private var consecutiveFuelExhaustions: Int = 0

    private var moduleLoaded: Boolean = false
    private var initialPages: Int = 0
    private var warmupPages: Int = 0
    private var currentPages: Int = 0
    private var peakPages: Int = 0
    private var pageGrowthFrames: Int = 0
    private var leakGrowthEvents: Long = 0L

    private var terminated: Boolean = false
    private val violations = LinkedHashSet<WasmViolation>()
    private val terminationReasons = LinkedHashSet<WasmViolation>()
    private var deniedImports: List<String> = emptyList()

    /** Refresh tier currently in force (starts at normalized target, steps down on sustained overrun). */
    val activeRefreshHz: Int
        @Synchronized get() = recommendedRefreshHz

    /** Current effective fuel allowance (after thermal scaling and safety headroom). */
    @Synchronized
    fun effectiveFuelAllowance(): Long = fuelAllowanceFor(
        refreshHz = recommendedRefreshHz,
        thermal = thermalPressure,
        headroomFraction = config.fuelSafetyHeadroomFraction,
    )

    /** Clears all execution, memory, fuel and termination state back to initial conditions. */
    @Synchronized
    fun reset() {
        recommendedRefreshHz = targetRefreshHz
        thermalPressure = WasmThermalPressure.NOMINAL
        frameWindow.clear()
        frameIndex = 0L
        framesSinceLoad = 0L
        totalOverrunFrames = 0L
        consecutiveOverrunFrames = 0
        spikeFrameCount = 0L
        refreshStepDowns = 0
        lastFrameMicros = 0L
        lastFrameBudgetMicros = MICROS_PER_SECOND / recommendedRefreshHz.toDouble()
        lastFuelConsumed = 0L
        consecutiveFuelExhaustions = 0
        moduleLoaded = false
        initialPages = 0
        warmupPages = 0
        currentPages = 0
        peakPages = 0
        pageGrowthFrames = 0
        leakGrowthEvents = 0L
        terminated = false
        violations.clear()
        terminationReasons.clear()
        deniedImports = emptyList()
    }

    /**
     * Registers a freshly instantiated module with its initial linear-memory page count
     * (1 page = 64 KB). Resets prior state first.
     */
    @Synchronized
    fun recordModuleLoaded(initialPages: Int = 0): WasmHealthSnapshot {
        require(initialPages >= 0) { "initialPages must not be negative" }
        reset()
        moduleLoaded = true
        this.initialPages = initialPages
        this.warmupPages = initialPages
        this.currentPages = initialPages
        this.peakPages = initialPages
        evaluateMemoryCeilings(initialPages)
        return snapshot()
    }

    /** Records the module's current linear-memory page count outside of a frame callback. */
    @Synchronized
    fun recordMemoryPages(pages: Int): WasmHealthSnapshot {
        require(pages >= 0) { "pages must not be negative" }
        observeMemoryPages(pages)
        return snapshot()
    }

    /** Updates the thermal pressure tier used to scale instruction fuel. */
    @Synchronized
    fun updateThermalPressure(pressure: WasmThermalPressure) {
        thermalPressure = pressure
    }

    /**
     * Validates the module's import table against [capabilityPolicy].
     *
     * Any denied import latches termination so the runtime refuses to instantiate the module.
     */
    @Synchronized
    fun validateImportTable(importNames: Iterable<String>): WasmImportValidation {
        val allowed = ArrayList<String>()
        val denied = ArrayList<String>()
        val granted = LinkedHashSet<WasmCapability>()
        var networkRequested = false

        for (raw in importNames) {
            val name = raw.trim()
            val capability = capabilityPolicy.classifyImport(name)
            if (capability == WasmCapability.NETWORK_DENIED) {
                networkRequested = true
                denied.add(name)
                violations.add(WasmViolation.NETWORK_ACCESS_DENIED)
                violations.add(WasmViolation.DISALLOWED_IMPORT)
            } else if (capability != null && capabilityPolicy.isGranted(capability)) {
                allowed.add(name)
                granted.add(capability)
            } else {
                denied.add(name)
                violations.add(WasmViolation.DISALLOWED_IMPORT)
            }
        }

        if (denied.isNotEmpty()) {
            deniedImports = (deniedImports + denied).distinct()
            if (networkRequested) {
                latchTermination(WasmViolation.NETWORK_ACCESS_DENIED)
            }
            latchTermination(WasmViolation.DISALLOWED_IMPORT)
        }

        return WasmImportValidation(
            allowedImports = allowed,
            deniedImports = denied,
            grantedCapabilities = granted,
            networkAccessRequested = networkRequested,
        )
    }

    /**
     * Records one frame of module execution.
     *
     * @param frameMicros wall-clock execution time of the WASM frame in microseconds.
     * @param fuelConsumed instruction fuel consumed by this frame.
     * @param memoryPages optional observed linear-memory page count for this frame.
     * @param thermalPressure optional thermal pressure update for this frame.
     */
    @Synchronized
    fun recordFrameExecution(
        frameMicros: Long,
        fuelConsumed: Long = 0L,
        memoryPages: Int? = null,
        thermalPressure: WasmThermalPressure? = null,
    ): WasmHealthSnapshot {
        require(frameMicros >= 0) { "frameMicros must not be negative" }
        require(fuelConsumed >= 0) { "fuelConsumed must not be negative" }
        require(memoryPages == null || memoryPages >= 0) { "memoryPages must not be negative" }

        if (thermalPressure != null) {
            this.thermalPressure = thermalPressure
        }

        frameIndex += 1L
        framesSinceLoad += 1L

        val activeHz = recommendedRefreshHz
        val budgetMicros = MICROS_PER_SECOND / activeHz.toDouble()
        lastFrameBudgetMicros = budgetMicros
        lastFrameMicros = frameMicros

        frameWindow.addLast(frameMicros)
        while (frameWindow.size > config.rollingWindowFrames) {
            frameWindow.removeFirst()
        }

        if (frameMicros.toDouble() > budgetMicros * config.spikeFraction) {
            spikeFrameCount += 1L
            violations.add(WasmViolation.FRAME_SPIKE)
        }

        if (frameMicros.toDouble() > budgetMicros) {
            totalOverrunFrames += 1L
            consecutiveOverrunFrames += 1
            violations.add(WasmViolation.FRAME_OVERRUN)
        } else {
            consecutiveOverrunFrames = 0
        }

        if (consecutiveOverrunFrames >= config.sustainedOverrunFrames) {
            violations.add(WasmViolation.SUSTAINED_OVERRUN)
            val nextTier = stepDownRefreshTier(recommendedRefreshHz)
            if (nextTier < recommendedRefreshHz) {
                recommendedRefreshHz = nextTier
                refreshStepDowns += 1
                violations.add(WasmViolation.REFRESH_STEP_DOWN_RECOMMENDED)
                consecutiveOverrunFrames = 0
            } else if (config.terminateOnFloorSustainedOverrun) {
                latchTermination(WasmViolation.SUSTAINED_OVERRUN)
            }
        }

        val allowance = fuelAllowanceFor(
            refreshHz = recommendedRefreshHz,
            thermal = this.thermalPressure,
            headroomFraction = config.fuelSafetyHeadroomFraction,
        )
        lastFuelConsumed = fuelConsumed
        if (fuelConsumed > allowance) {
            violations.add(WasmViolation.FUEL_EXHAUSTED)
            consecutiveFuelExhaustions += 1
            if (consecutiveFuelExhaustions >= config.maxConsecutiveFuelExhaustions) {
                violations.add(WasmViolation.FUEL_STARVATION)
                latchTermination(WasmViolation.FUEL_STARVATION)
            }
        } else {
            consecutiveFuelExhaustions = 0
        }

        if (memoryPages != null) {
            observeMemoryPages(memoryPages)
        }

        return snapshot()
    }

    /** True once a terminating violation (hard memory cap, leak, denied import, sustained floor overrun, starvation) latched. */
    @Synchronized
    fun shouldTerminate(): Boolean = terminated

    /** Violations that latched termination since load / reset. */
    @Synchronized
    fun terminationReasons(): Set<WasmViolation> = terminationReasons.toSet()

    /** Captures the current health state without mutating counters. */
    @Synchronized
    fun snapshot(): WasmHealthSnapshot {
        val frames = frameWindow.toList()
        val rollingCount = frames.size
        val average = if (rollingCount == 0) {
            0.0
        } else {
            var sum = 0.0
            for (value in frames) {
                sum += value.toDouble()
            }
            sum / rollingCount.toDouble()
        }
        val sorted = frames.sorted()
        val maxFrame = sorted.lastOrNull() ?: 0L
        val p95 = if (rollingCount == 0) {
            0.0
        } else {
            val index = (ceil(rollingCount * 0.95).toInt() - 1).coerceIn(0, rollingCount - 1)
            sorted[index].toDouble()
        }

        val baseFuel = baseFuelAllowanceForRefresh(recommendedRefreshHz)
        val effectiveFuel = fuelAllowanceFor(
            refreshHz = recommendedRefreshHz,
            thermal = thermalPressure,
            headroomFraction = config.fuelSafetyHeadroomFraction,
        )
        val utilization = if (lastFrameBudgetMicros > 0.0) {
            (lastFrameMicros.toDouble() / lastFrameBudgetMicros).toFloat()
        } else {
            0f
        }
        val ceilingBytes = config.maxPages.toLong() * PAGE_SIZE_BYTES
        val hardCapBytes = config.hardCapPages.toLong() * PAGE_SIZE_BYTES

        return WasmHealthSnapshot(
            moduleLoaded = moduleLoaded,
            targetRefreshHz = targetRefreshHz,
            recommendedRefreshHz = recommendedRefreshHz,
            thermalPressure = thermalPressure,
            thermalFuelScale = thermalPressure.fuelScale,
            baseFuelAllowance = baseFuel,
            effectiveFuelAllowance = effectiveFuel,
            fuelConsumedLast = lastFuelConsumed,
            fuelRemaining = max(0L, effectiveFuel - lastFuelConsumed),
            consecutiveFuelExhaustions = consecutiveFuelExhaustions,
            frameIndex = frameIndex,
            frameBudgetMicros = lastFrameBudgetMicros,
            frameLastMicros = lastFrameMicros,
            frameUtilization = utilization,
            rollingFrameCount = rollingCount,
            rollingAvgMicros = average,
            rollingP95Micros = p95,
            rollingMaxMicros = maxFrame,
            consecutiveOverrunFrames = consecutiveOverrunFrames,
            totalOverrunFrames = totalOverrunFrames,
            spikeFrameCount = spikeFrameCount,
            initialMemoryPages = initialPages,
            warmupMemoryPages = warmupPages,
            currentMemoryPages = currentPages,
            peakMemoryPages = peakPages,
            maxMemoryPages = config.maxPages,
            hardCapMemoryPages = config.hardCapPages,
            memoryCeilingBytes = ceilingBytes,
            hardCapBytes = hardCapBytes,
            currentMemoryBytes = currentPages.toLong() * PAGE_SIZE_BYTES,
            memoryUtilization = if (config.maxPages > 0) {
                currentPages.toFloat() / config.maxPages.toFloat()
            } else {
                0f
            },
            pageGrowthFrames = pageGrowthFrames,
            leakGrowthEvents = leakGrowthEvents,
            refreshStepDowns = refreshStepDowns,
            violations = violations.toSet(),
            deniedImports = deniedImports,
            terminated = terminated,
        )
    }

    private fun observeMemoryPages(pages: Int) {
        if (!moduleLoaded) {
            moduleLoaded = true
            initialPages = pages
            warmupPages = pages
            currentPages = pages
            peakPages = pages
            evaluateMemoryCeilings(pages)
            return
        }

        val previous = currentPages
        val inWarmup = framesSinceLoad <= config.memoryWarmupFrames.toLong()
        currentPages = pages
        if (pages > peakPages) {
            peakPages = pages
        }

        if (inWarmup) {
            if (pages > warmupPages) {
                warmupPages = pages
            }
            pageGrowthFrames = 0
        } else {
            val baseline = max(initialPages, warmupPages)
            if (pages > previous) {
                pageGrowthFrames += 1
            } else {
                pageGrowthFrames = 0
            }
            if (pages > baseline && pages > previous) {
                leakGrowthEvents += 1L
                if (config.strictNoGrowthAfterWarmup) {
                    violations.add(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP)
                    latchTermination(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP)
                }
            }
            if (pageGrowthFrames >= config.leakConsecutiveGrowthFrames) {
                violations.add(WasmViolation.MEMORY_LEAK_DETECTED)
                latchTermination(WasmViolation.MEMORY_LEAK_DETECTED)
            }
        }

        evaluateMemoryCeilings(pages)
    }

    private fun evaluateMemoryCeilings(pages: Int) {
        if (pages > config.hardCapPages) {
            violations.add(WasmViolation.MEMORY_HARD_LIMIT_EXCEEDED)
            latchTermination(WasmViolation.MEMORY_HARD_LIMIT_EXCEEDED)
        } else if (pages > config.maxPages) {
            violations.add(WasmViolation.MEMORY_LIMIT_EXCEEDED)
            latchTermination(WasmViolation.MEMORY_LIMIT_EXCEEDED)
        }
    }

    private fun latchTermination(reason: WasmViolation) {
        terminated = true
        terminationReasons.add(reason)
    }

    companion object {
        /** WASM linear memory page size in bytes (64 KB). */
        const val PAGE_SIZE_BYTES: Long = 65_536L

        /** Default per-world linear memory ceiling: 128 pages = 8 MB. */
        const val DEFAULT_MAX_PAGES: Int = 128

        /** Absolute Aura Compute Puck hard cap: 512 pages = 32 MB. */
        const val MAX_HARD_CAP_PAGES: Int = 512

        private const val MICROS_PER_SECOND: Double = 1_000_000.0

        private const val FUEL_120_HZ: Long = 4_000_000L
        private const val FUEL_90_HZ: Long = 5_500_000L
        private const val FUEL_72_HZ: Long = 7_000_000L

        /** Supported Blood XR refresh tiers, richest to most conservative. */
        val SUPPORTED_REFRESH_RATES: List<Int> = listOf(120, 90, 72)

        /** Snaps an arbitrary refresh rate to the nearest supported tier (ties prefer the lower tier). */
        fun normalizeRefreshRate(refreshHz: Int): Int {
            require(refreshHz > 0) { "refreshHz must be positive" }
            var best = 72
            var bestDelta = abs(refreshHz - best)
            for (candidate in intArrayOf(72, 90, 120)) {
                val delta = abs(refreshHz - candidate)
                if (delta < bestDelta) {
                    best = candidate
                    bestDelta = delta
                }
            }
            return best
        }

        /** Base per-frame WebAssembly fuel allowance for a refresh tier. */
        fun baseFuelAllowanceForRefresh(refreshHz: Int): Long =
            when (normalizeRefreshRate(refreshHz)) {
                120 -> FUEL_120_HZ
                90 -> FUEL_90_HZ
                else -> FUEL_72_HZ
            }

        /**
         * Fuel allowance after graduated thermal scaling and safety-headroom reservation.
         * The default 10% headroom keeps a reserve so misbehaving modules cannot starve
         * compositor / hand-tracking work on the shared Compute Puck.
         */
        fun fuelAllowanceFor(
            refreshHz: Int,
            thermal: WasmThermalPressure = WasmThermalPressure.NOMINAL,
            headroomFraction: Float = 0.10f,
        ): Long {
            require(headroomFraction.isFinite() && headroomFraction >= 0f && headroomFraction < 0.5f) {
                "headroomFraction must be finite and in [0, 0.5)"
            }
            val base = baseFuelAllowanceForRefresh(refreshHz).toDouble()
            val scaled = base * thermal.fuelScale.toDouble() * (1.0 - headroomFraction.toDouble())
            return round(scaled).toLong().coerceAtLeast(0L)
        }

        /** Next refresh tier down: 120 -> 90 -> 72 -> 72. */
        fun stepDownRefreshTier(refreshHz: Int): Int =
            when (normalizeRefreshRate(refreshHz)) {
                120 -> 90
                90 -> 72
                else -> 72
            }
    }
}
