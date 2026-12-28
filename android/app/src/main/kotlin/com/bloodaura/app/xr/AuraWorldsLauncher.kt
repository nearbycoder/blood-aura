package com.bloodaura.app.xr

import com.bloodaura.bloodxr.abi.BxrAbi
import com.bloodaura.bloodxr.abi.BxrAbiFrameBuffers
import com.bloodaura.bloodxr.abi.BxrAbiFrameValidator
import com.bloodaura.bloodxr.abi.BxrAbiViolation
import com.bloodaura.bloodxr.abi.BxrBootConfigResult
import com.bloodaura.bloodxr.catalog.BloodXrWorldCatalog
import com.bloodaura.bloodxr.catalog.BloodXrWorldEntry
import com.bloodaura.bloodxr.materials.AdditiveMaterialCompiler
import com.bloodaura.bloodxr.materials.AdditiveMaterialPreset
import com.bloodaura.bloodxr.materials.MaterialColorSpace
import com.bloodaura.bloodxr.runtime.BloodXrRuntimeBackend
import com.bloodaura.bloodxr.runtime.BloodXrRuntimeAbi
import com.bloodaura.bloodxr.runtime.BloodXrSupervisorConfig
import com.bloodaura.bloodxr.runtime.BloodXrWorldSupervisor
import com.bloodaura.bloodxr.runtime.WasmExecutionGuard
import com.bloodaura.bloodxr.runtime.WasmGuardConfig
import com.bloodaura.bloodxr.runtime.WasmHealthSnapshot
import com.bloodaura.bloodxr.runtime.WorldSupervisorState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** Lifecycle status surfaced to the Blood Aura spatial UI for the active Blood XR world. */
enum class WorldLaunchStatus {
    /** No world has been requested yet. */
    IDLE,

    /** The requested world is booted, active and framed by the supervisor. */
    ACTIVE,

    /** The voice query or world id did not match any catalog entry. */
    NOT_FOUND,

    /** The world was resolved but failed boot/ABI validation or the supervisor Switch. */
    FAULTED,
}

/** Observable UI state for the currently active Blood XR world. */
data class ActiveWorldUiState(
    val activeWorldId: String? = null,
    val displayName: String = "",
    val targetHz: Int = 0,
    val recommendedDimming: Float = 0f,
    val status: WorldLaunchStatus = WorldLaunchStatus.IDLE,
    val warmWorldCount: Int = 0,
) {
    /** True when a world is actively running and ready to receive XR frames. */
    val isActive: Boolean
        get() = status == WorldLaunchStatus.ACTIVE && activeWorldId != null
}

/**
 * Default pure-Kotlin runtime backend used by [AuraWorldsLauncher] on the app side.
 *
 * It lets the supervisor's lifecycle and warm LRU pool run without the native `libblood_aura_xr.so`
 * bridge (for example during unit tests or before the native bridge is attached). Production code
 * may inject the real JNI-backed [BloodXrRuntimeBackend] through the launcher constructor.
 */
class LocalBloodXrBackend : BloodXrRuntimeBackend {
    private val nextHandle = AtomicLong(1L)

    override fun boot(worldId: String, configWords: IntArray): Long =
        nextHandle.getAndIncrement()

    override fun stepFrame(handle: Long, frameTimeMillis: Float): Int =
        BloodXrRuntimeBackend.FRAME_OK

    override fun free(handle: Long) = Unit

    override fun readConfigWords(handle: Long): IntArray =
        intArrayOf(BloodXrRuntimeAbi.VERSION)

    override fun memoryPages(handle: Long): Int = 0
}

/**
 * High-level `:app` facade over Blood XR's twelve built-in compiled Blood 0.0.25 WASM worlds.
 *
 * It bridges voice/catalog lookup ([BloodXrWorldCatalog]), multi-world lifecycle and the warm
 * LRU pool ([BloodXrWorldSupervisor]), per-world instruction/memory/frame budgets
 * ([WasmExecutionGuard]) and additive AR frame validation ([BxrAbiFrameValidator]) into a
 * single [StateFlow]-driven API that the Compose for XR shell can observe.
 */
class AuraWorldsLauncher(
    val catalog: BloodXrWorldCatalog = BloodXrWorldCatalog(),
    backend: BloodXrRuntimeBackend = LocalBloodXrBackend(),
    supervisorConfig: BloodXrSupervisorConfig = BloodXrSupervisorConfig(),
    val supervisor: BloodXrWorldSupervisor = BloodXrWorldSupervisor(backend, supervisorConfig),
) {
    private val _state = MutableStateFlow(ActiveWorldUiState())

    /** Observable active-world UI state for the spatial shell. */
    val state: StateFlow<ActiveWorldUiState> = _state.asStateFlow()

    @Volatile
    private var activeGuard: WasmExecutionGuard? = null

    /** Execution guard prepared for the currently active world, or null before the first launch. */
    fun activeExecutionGuard(): WasmExecutionGuard? = synchronized(this) { activeGuard }

    /** Health snapshot of the active world's execution guard, or null before the first launch. */
    fun activeGuardSnapshot(): WasmHealthSnapshot? = synchronized(this) {
        activeGuard?.snapshot()
    }

    /** Supervisor snapshot including warm-pool ids, swap counts and fault diagnostics. */
    fun supervisorState(): WorldSupervisorState = supervisor.state.value

    /** The twelve bundled Blood XR worlds in canonical catalog order. */
    fun listBuiltInWorlds(): List<BloodXrWorldEntry> = catalog.builtIns()

    /**
     * Resolves a natural-language / voice query to a catalog world.
     *
     * Delegates to [BloodXrWorldCatalog.resolveWorld] so ids, titles, taglines, category names,
     * voice aliases and small typos are all understood.
     */
    fun resolveByVoiceQuery(query: String): BloodXrWorldEntry? =
        catalog.resolveWorld(query)

    /**
     * Resolves [queryOrId], validates its `bxr.abi` v1 boot config, prepares a
     * [WasmExecutionGuard] budget for its target refresh tier (120 Hz or 90 Hz), activates it
     * through the supervisor (parking the previous world in the warm pool) and publishes the
     * resulting [ActiveWorldUiState].
     */
    @Synchronized
    fun launchWorld(queryOrId: String): ActiveWorldUiState {
        val entry = catalog.resolveWorld(queryOrId)
        if (entry == null) {
            return publish(
                ActiveWorldUiState(
                    activeWorldId = null,
                    displayName = "",
                    targetHz = 0,
                    recommendedDimming = 0f,
                    status = WorldLaunchStatus.NOT_FOUND,
                    warmWorldCount = currentWarmCount(),
                ),
            )
        }

        val bootConfig = buildBootConfig(entry)
        if (!bootConfig.isClean ||
            bootConfig.version != BxrAbi.VERSION ||
            bootConfig.targetHz != entry.targetHz
        ) {
            return publishFault(entry)
        }

        val guard = prepareExecutionGuard(entry)
        if (guard.shouldTerminate()) {
            return publishFault(entry)
        }

        val switched = runCatching { supervisor.switchWorld(entry.id) }.getOrDefault(false)
        if (!switched) {
            return publishFault(entry)
        }

        activeGuard = guard
        val supervisorSnapshot = supervisor.state.value
        return publish(
            ActiveWorldUiState(
                activeWorldId = entry.id,
                displayName = entry.title,
                targetHz = entry.targetHz,
                recommendedDimming = entry.recommendedDimming,
                status = WorldLaunchStatus.ACTIVE,
                warmWorldCount = supervisorSnapshot.warmWorldIds.size,
            ),
        )
    }

    /**
     * Builds and validates the `bxr.abi` v1 boot config for [entry], wiring its target refresh
     * tier and AR/VR/bare-hand capability flags.
     */
    fun buildBootConfig(entry: BloodXrWorldEntry): BxrBootConfigResult {
        var wants = BxrAbi.WANT_AR
        if (entry.supportsVr) wants = wants or BxrAbi.WANT_VR
        if (entry.supportsBareHands) wants = wants or BxrAbi.WANT_HANDS
        val config = IntArray(BxrAbi.CFG_WORDS)
        config[BxrAbi.CFG_VERSION] = BxrAbi.VERSION
        config[BxrAbi.CFG_MAX_INSTANCES] = BxrAbi.DEFAULT_MAX_INSTANCES
        config[BxrAbi.CFG_MAX_DRAWS] = BxrAbi.DEFAULT_MAX_DRAWS
        config[BxrAbi.CFG_MAX_EVENTS] = BxrAbi.DEFAULT_MAX_EVENTS
        config[BxrAbi.CFG_WANTS] = wants
        config[BxrAbi.CFG_TARGET_HZ] = entry.targetHz
        return BxrAbiFrameValidator.validateBootConfig(config)
    }

    /**
     * Prepares a production [WasmExecutionGuard] for [entry]'s target refresh tier.
     *
     * The guard receives the world's estimated linear-memory footprint as its loaded page count
     * and targets 120 Hz / 90 Hz fuel budgets (4,000,000 / 5,500,000 base fuel before headroom).
     */
    fun prepareExecutionGuard(entry: BloodXrWorldEntry): WasmExecutionGuard {
        val ceilingPages = maxOf(
            WasmExecutionGuard.DEFAULT_MAX_PAGES,
            entry.estimatedMemoryPages,
        ).coerceAtMost(WasmExecutionGuard.MAX_HARD_CAP_PAGES)
        val config = WasmGuardConfig.production(entry.targetHz).copy(maxPages = ceilingPages)
        val guard = WasmExecutionGuard(config)
        guard.recordModuleLoaded(
            initialPages = entry.estimatedMemoryPages.coerceAtMost(WasmExecutionGuard.MAX_HARD_CAP_PAGES),
        )
        return guard
    }

    /**
     * Confirms the XREAL Aura additive-optics `#000000` pure transparent black invariant.
     *
     * [AdditiveMaterialPreset.PURE_TRANSPARENT_VOID] must be recognized as a pure transparent
     * void, emit zero luminance, and compile to sixteen zero floats at every electrochromic
     * dimming level (0..5) in both AR-additive and non-AR modes. In addition, the bxr.abi AR
     * frame validator must accept `{0, 0, 0, 0}` as a clean clear color and reject any non-black
     * clear with [BxrAbiViolation.AR_CLEAR_NOT_BLACK] while sanitizing it to black.
     */
    fun verifyAdditiveVoidGuarantee(): Boolean = runCatching {
        val voidSpec = AdditiveMaterialPreset.PURE_TRANSPARENT_VOID.spec
        val base = voidSpec.baseColorRgb
        val emissive = voidSpec.emissiveRgb
        if (base.r != 0f || base.g != 0f || base.b != 0f) return false
        if (emissive.r != 0f || emissive.g != 0f || emissive.b != 0f) return false
        if (voidSpec.opacity != 0f || voidSpec.fresnelRimStrength != 0f) return false
        if (!AdditiveMaterialCompiler.isPureTransparentVoid(voidSpec)) return false
        if (AdditiveMaterialCompiler.relativeLuminance(base, MaterialColorSpace.LINEAR) != 0f) {
            return false
        }
        if (AdditiveMaterialCompiler.relativeLuminance(emissive, MaterialColorSpace.SRGB) != 0f) {
            return false
        }
        if (AdditiveMaterialCompiler.luminanceToNits(base) != 0f) return false

        val scratch = FloatArray(AdditiveMaterialCompiler.FLOATS_PER_MATERIAL) { 1f }
        for (level in AdditiveMaterialCompiler.MIN_DIMMING_LEVEL..AdditiveMaterialCompiler.MAX_DIMMING_LEVEL) {
            for (arAdditive in booleanArrayOf(true, false)) {
                val packed = AdditiveMaterialCompiler.compile(
                    voidSpec,
                    dimmingLevel = level,
                    arAdditiveMode = arAdditive,
                )
                if (packed.size != AdditiveMaterialCompiler.FLOATS_PER_MATERIAL) return false
                if (packed.any { it != 0f }) return false
                scratch.fill(1f)
                val written = AdditiveMaterialCompiler.compileInto(
                    voidSpec,
                    level,
                    arAdditive,
                    scratch,
                    0,
                )
                if (written != AdditiveMaterialCompiler.FLOATS_PER_MATERIAL) return false
                if (scratch.any { it != 0f }) return false
            }
        }

        val validator = BxrAbiFrameValidator(
            mode = BxrAbi.MODE_AR,
            blend = BxrAbi.BLEND_ADDITIVE,
        )
        val clearColor = floatArrayOf(0f, 0f, 0f, 0f)
        val accepted = validator.validateFrame(
            BxrAbiFrameBuffers.allocate(validator.limits),
            clearColor,
        )
        if (!accepted.isClean) return false
        if (accepted.sanitizedClearColor.any { it != 0f }) return false
        if (clearColor.any { it != 0f }) return false

        val probe = BxrAbiFrameValidator(
            mode = BxrAbi.MODE_AR,
            blend = BxrAbi.BLEND_ADDITIVE,
        )
        val nonBlack = floatArrayOf(1f, 1f, 1f, 1f)
        val rejected = probe.validateFrame(
            BxrAbiFrameBuffers.allocate(probe.limits),
            nonBlack,
        )
        if (!rejected.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK)) return false
        if (rejected.sanitizedClearColor.any { it != 0f }) return false
        if (nonBlack.any { it != 0f }) return false

        true
    }.getOrDefault(false)

    private fun publish(next: ActiveWorldUiState): ActiveWorldUiState {
        _state.value = next
        return next
    }

    private fun publishFault(entry: BloodXrWorldEntry): ActiveWorldUiState {
        val supervisorSnapshot = supervisor.state.value
        val fallback = supervisorSnapshot.activeWorldId?.let { catalog.byId(it) }
        return publish(
            ActiveWorldUiState(
                activeWorldId = fallback?.id ?: entry.id,
                displayName = fallback?.title ?: entry.title,
                targetHz = fallback?.targetHz ?: entry.targetHz,
                recommendedDimming = fallback?.recommendedDimming ?: entry.recommendedDimming,
                status = WorldLaunchStatus.FAULTED,
                warmWorldCount = supervisorSnapshot.warmWorldIds.size,
            ),
        )
    }

    private fun currentWarmCount(): Int = supervisor.state.value.warmWorldIds.size
}
