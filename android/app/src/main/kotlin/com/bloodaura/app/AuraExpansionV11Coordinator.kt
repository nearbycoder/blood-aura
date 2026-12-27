package com.bloodaura.app

import com.bloodaura.bloodxr.BloodXrWorldManifestV2
import com.bloodaura.bloodxr.WorldManifestEntryV2
import com.bloodaura.core.connectivity.MultiPuckClusterCoordinator
import com.bloodaura.core.hardware.ThermalBand
import com.bloodaura.core.optics.FoveatedRenderingScheduler
import com.bloodaura.core.optics.FoveationPlan
import com.bloodaura.core.optics.FoveationPreset
import com.bloodaura.core.perf.FramePacingAction
import com.bloodaura.core.perf.MemoryPressureTier
import com.bloodaura.core.perf.SpatialMemoryBudgetGuard
import com.bloodaura.core.perf.ZeroAllocFramePacer
import com.bloodaura.voice.nlu.VoiceShortcutAliasStore
import com.bloodaura.workspace.multitask.SpatialWindowGroupSwitcher
import com.bloodaura.workspace.productivity.SpatialMarkdownNotesEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Serializable aggregate status for the Wave 13-16 expansion subsystems
 * coordinated by [AuraExpansionV11Coordinator].
 */
@Serializable
data class V11SystemStatus(
    val worldCount: Int = 0,
    val activeRoomId: String = "",
    val memoryPressure: MemoryPressureTier = MemoryPressureTier.NORMAL,
    val foveationSavingsPercent: Float = 0f,
    val clusterHeadsetCount: Int = 0,
    val voiceShortcutCount: Int = 0,
    val healthy: Boolean = true,
)

/**
 * Coordinator that unifies the Wave 13-16 performance, optics, connectivity,
 * world-launch, notes, multitasking and voice-shortcut subsystems behind one
 * observable [V11SystemStatus] snapshot.
 *
 * Every subsystem is injectable so production callers can share process-wide
 * instances and tests can supply deterministic clocks or tuned configurations.
 * [launchWorldByVoice] resolves spoken world requests through the bundled v2
 * Blood XR manifest, while [evaluatePerformancePosture] feeds frame timings
 * into the zero-allocation pacer, recomputes the foveation plan and keeps the
 * spatial memory budget guard's active-work protections and eviction plan in
 * sync. [exportStatusJson] serializes the current status with kotlinx JSON.
 */
class AuraExpansionV11Coordinator(
    val framePacer: ZeroAllocFramePacer = ZeroAllocFramePacer(),
    val memoryBudgetGuard: SpatialMemoryBudgetGuard = SpatialMemoryBudgetGuard(),
    val foveatedScheduler: FoveatedRenderingScheduler = FoveatedRenderingScheduler(),
    val clusterCoordinator: MultiPuckClusterCoordinator = MultiPuckClusterCoordinator(
        clusterId = DEFAULT_CLUSTER_ID,
        localDeviceId = DEFAULT_LOCAL_DEVICE_ID,
    ),
    val markdownNotesEngine: SpatialMarkdownNotesEngine = SpatialMarkdownNotesEngine(),
    val windowGroupSwitcher: SpatialWindowGroupSwitcher = SpatialWindowGroupSwitcher(),
    val shortcutAliasStore: VoiceShortcutAliasStore = VoiceShortcutAliasStore(),
    private val worldResolver: (String) -> WorldManifestEntryV2? =
        BloodXrWorldManifestV2::resolveWorld,
) {
    /** World id most recently resolved by [launchWorldByVoice], if any. */
    var activeWorldId: String? = null
        private set

    private var lastThermalLevel: ThermalBand = ThermalBand.NOMINAL
    private var lastFoveationPlan: FoveationPlan =
        foveatedScheduler.computePlan(
            preset = presetFor(framePacer.targetHz, ThermalBand.NOMINAL),
        )

    private val _status: MutableStateFlow<V11SystemStatus>
    val status: StateFlow<V11SystemStatus>

    init {
        // Protect active focus and WASM memory pools according to current state.
        syncMemoryProtectionsLocked()
        _status = MutableStateFlow(buildStatus())
        status = _status.asStateFlow()
    }

    /**
     * Resolves [query] against [BloodXrWorldManifestV2.resolveWorld], records
     * the resolved world as active and publishes a fresh status snapshot.
     *
     * Returns `null` when the utterance matches no world; the previously active
     * world is left untouched in that case.
     */
    @Synchronized
    fun launchWorldByVoice(query: String): WorldManifestEntryV2? {
        val resolved = worldResolver(query) ?: return null
        activeWorldId = resolved.id
        memoryBudgetGuard.setActiveWasmWorld(true)
        publishStatus()
        return resolved
    }

    /**
     * Records one completed frame in [ZeroAllocFramePacer], recomputes the
     * foveation plan for the current refresh tier and thermal band, and updates
     * [SpatialMemoryBudgetGuard] protections plus staged eviction when under
     * performance/thermal stress or critical memory pressure.
     *
     * Negative frame timings are clamped to zero. Returns the refreshed status.
     */
    @Synchronized
    fun evaluatePerformancePosture(
        cpuNanos: Long,
        gpuNanos: Long,
        thermalLevel: ThermalBand = ThermalBand.NOMINAL,
    ): V11SystemStatus {
        val safeCpu = cpuNanos.coerceAtLeast(0L)
        val safeGpu = gpuNanos.coerceAtLeast(0L)
        val action = framePacer.recordFrame(
            cpuNanos = safeCpu,
            gpuNanos = safeGpu,
            wasmNanos = 0L,
            vsyncNanos = 0L,
        )
        lastThermalLevel = thermalLevel

        syncMemoryProtectionsLocked()
        val preset = presetFor(framePacer.targetHz, thermalLevel)
        val frameTimeMs =
            ((safeCpu.toDouble() + safeGpu.toDouble()) / NANOS_PER_MILLISECOND).toFloat()
        lastFoveationPlan = foveatedScheduler.computePlan(
            preset = preset,
            frameTimeMs = frameTimeMs,
            thermalBand = thermalLevel,
        )

        val report = memoryBudgetGuard.report.value
        val stressed = thermalLevel != ThermalBand.NOMINAL ||
            action == FramePacingAction.REDUCE_EFFECTS ||
            action == FramePacingAction.STEP_DOWN_HZ
        if (report.pressureTier != MemoryPressureTier.NORMAL &&
            (stressed || report.pressureTier == MemoryPressureTier.CRITICAL)
        ) {
            memoryBudgetGuard.applyEvictionPlan(report.evictionPlan)
        }

        return publishStatus()
    }

    /** Recomputes and publishes a fresh [V11SystemStatus]. */
    @Synchronized
    fun refreshStatus(): V11SystemStatus = publishStatus()

    /** Serializes the latest status snapshot as compact or pretty JSON. */
    @Synchronized
    fun exportStatusJson(prettyPrint: Boolean = true): String {
        val snapshot = publishStatus()
        return encodeStatus(snapshot, prettyPrint)
    }

    private fun publishStatus(): V11SystemStatus {
        val next = buildStatus()
        _status.value = next
        return next
    }

    private fun buildStatus(): V11SystemStatus {
        val report = memoryBudgetGuard.report.value
        val pressure = report.pressureTier
        val thermal = lastThermalLevel
        val pacingHealthy =
            framePacer.consecutiveMissedDeadlines < framePacer.stepDownThreshold
        val healthy = pressure != MemoryPressureTier.CRITICAL &&
            thermal != ThermalBand.CRITICAL &&
            pacingHealthy
        return V11SystemStatus(
            worldCount = BloodXrWorldManifestV2.worlds.size,
            activeRoomId = windowGroupSwitcher.activeRoomId,
            memoryPressure = pressure,
            foveationSavingsPercent = lastFoveationPlan.savingsPercent,
            clusterHeadsetCount = clusterCoordinator.memberCount(),
            voiceShortcutCount = shortcutAliasStore.size,
            healthy = healthy,
        )
    }

    private fun syncMemoryProtectionsLocked() {
        memoryBudgetGuard.setActiveFocusWindowCount(
            if (windowGroupSwitcher.activeFocusWindowId != null) 1 else 0,
        )
        memoryBudgetGuard.setActiveWasmWorld(activeWorldId != null)
    }

    private fun presetFor(targetHz: Int, thermalLevel: ThermalBand): FoveationPreset = when {
        thermalLevel == ThermalBand.HOT || thermalLevel == ThermalBand.CRITICAL ->
            FoveationPreset.THERMAL_SAVER

        targetHz >= ZeroAllocFramePacer.HZ_120 -> FoveationPreset.PERFORMANCE_120HZ
        targetHz >= ZeroAllocFramePacer.HZ_90 -> FoveationPreset.BALANCED
        else -> FoveationPreset.THERMAL_SAVER
    }

    companion object {
        /** Schema version emitted by [exportStatusJson]. */
        const val STATUS_SCHEMA_VERSION: Int = 11

        const val DEFAULT_CLUSTER_ID: String = "blood-aura-v11-cluster"
        const val DEFAULT_LOCAL_DEVICE_ID: String = "aura-local-headset"

        private const val NANOS_PER_MILLISECOND: Double = 1_000_000.0

        private val compactJson: Json = Json {
            encodeDefaults = true
            explicitNulls = false
            isLenient = false
            ignoreUnknownKeys = false
        }

        private val prettyJson: Json = Json(from = compactJson) {
            prettyPrint = true
        }

        /** Encodes [status] with the coordinator's canonical JSON settings. */
        fun encodeStatus(status: V11SystemStatus, prettyPrint: Boolean = true): String {
            val codec = if (prettyPrint) prettyJson else compactJson
            return codec.encodeToString(V11SystemStatus.serializer(), status)
        }

        /** Decodes a status produced by [encodeStatus] / [exportStatusJson]. */
        fun decodeStatus(json: String): V11SystemStatus =
            compactJson.decodeFromString(V11SystemStatus.serializer(), json)
    }
}
