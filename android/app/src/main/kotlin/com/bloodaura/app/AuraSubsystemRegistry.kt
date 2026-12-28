package com.bloodaura.app

import com.bloodaura.bloodxr.catalog.BloodXrWorldCatalog
import com.bloodaura.core.hardware.ComputePuckPowerGovernor
import com.bloodaura.core.hardware.PowerProfile
import com.bloodaura.core.optics.AmbientLuxDimmerEngine
import com.bloodaura.core.optics.AmbientLuxMode
import com.bloodaura.core.optics.OpticalCalibrationWizard
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.security.AuraPrivacyShield
import com.bloodaura.core.travel.TravelHorizonStabilizer
import com.bloodaura.neutts.lexicon.NeuTtsPronunciationLexicon
import com.bloodaura.openai.resilience.OpenAiQuotaGovernor
import com.bloodaura.voice.nlu.OfflineSpatialNluEngine
import com.bloodaura.voice.telemetry.VoiceLatencyProfiler
import com.bloodaura.workspace.productivity.SpatialTilingWindowManager
import com.bloodaura.workspace.templates.WorkspaceTemplateLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/**
 * Serializable inventory record for one real Aura subsystem wired by
 * [AuraSubsystemRegistry].
 */
@Serializable
data class AuraSubsystemDescriptor(
    val id: String,
    val module: String,
    val category: String,
    val ready: Boolean,
    val summary: String,
)

/**
 * Aggregated health snapshot across every Wave 3-9 subsystem owned by the app
 * process. Serializable so diagnostics can be logged or exported.
 */
@Serializable
data class AuraSystemHealth(
    val version: String = "1.0.0",
    val totalSubsystems: Int,
    val readySubsystems: Int,
    val allReady: Boolean,
    val activeModeName: String,
    val builtInWorldCount: Int,
    val pronunciationTermCount: Int,
    val descriptors: List<AuraSubsystemDescriptor>,
)

/**
 * Process-level registry of the twelve real Wave 3-9 subsystems available to
 * `:app`.
 *
 * Default parameters construct each subsystem with its production defaults, so
 * tests and alternate hosts can inject preconfigured instances without any
 * service-locator indirection. [applySpatialMode] translates an [AuraMode] into
 * concrete dimming and power policies on the subsystems that own those
 * decisions, then republishes [health].
 */
class AuraSubsystemRegistry(
    val dimmerEngine: AmbientLuxDimmerEngine = AmbientLuxDimmerEngine(),
    val calibrationWizard: OpticalCalibrationWizard = OpticalCalibrationWizard(),
    val powerGovernor: ComputePuckPowerGovernor = ComputePuckPowerGovernor(),
    val privacyShield: AuraPrivacyShield = AuraPrivacyShield(),
    val travelStabilizer: TravelHorizonStabilizer = TravelHorizonStabilizer(),
    val tilingWindowManager: SpatialTilingWindowManager = SpatialTilingWindowManager(),
    val templateLibrary: WorkspaceTemplateLibrary = WorkspaceTemplateLibrary(),
    val offlineNluEngine: OfflineSpatialNluEngine = OfflineSpatialNluEngine(),
    val voiceLatencyProfiler: VoiceLatencyProfiler = VoiceLatencyProfiler(),
    val worldCatalog: BloodXrWorldCatalog = BloodXrWorldCatalog(),
    val pronunciationLexicon: NeuTtsPronunciationLexicon = NeuTtsPronunciationLexicon(),
    val quotaGovernor: OpenAiQuotaGovernor = OpenAiQuotaGovernor(),
    initialMode: AuraMode = AuraMode.COMMAND_CENTER,
) {
    private var activeMode: AuraMode = initialMode

    private val _health: MutableStateFlow<AuraSystemHealth> =
        MutableStateFlow(buildHealth(initialMode))

    /** Latest aggregated subsystem health, updated on construction and mode switches. */
    val health: StateFlow<AuraSystemHealth> = _health.asStateFlow()

    init {
        applySpatialMode(initialMode)
    }

    /**
     * Applies the hardware policy implied by [mode] to the dimming and compute
     * puck subsystems and publishes a fresh [AuraSystemHealth] snapshot.
     */
    fun applySpatialMode(mode: AuraMode): AuraSystemHealth {
        activeMode = mode
        dimmerEngine.setMode(ambientLuxModeFor(mode))
        powerGovernor.setProfile(powerProfileFor(mode))
        val next = buildHealth(mode)
        _health.value = next
        return next
    }

    /** Returns the descriptor for [id], or `null` when no such subsystem exists. */
    fun lookupDescriptor(id: String): AuraSubsystemDescriptor? {
        val trimmed = id.trim()
        return buildDescriptors().firstOrNull { it.id == trimmed }
    }

    /** Returns every descriptor whose category matches [category], ignoring case. */
    fun listByCategory(category: String): List<AuraSubsystemDescriptor> {
        val trimmed = category.trim()
        return buildDescriptors().filter { it.category.equals(trimmed, ignoreCase = true) }
    }

    /** Current descriptor inventory with live readiness checks. */
    fun descriptors(): List<AuraSubsystemDescriptor> = buildDescriptors()

    private fun ambientLuxModeFor(mode: AuraMode): AmbientLuxMode = when {
        mode.defaultDimming <= 1 -> AmbientLuxMode.AR_WALKING_SAFE
        mode.defaultDimming <= 2 -> AmbientLuxMode.WORK_CONTRAST
        else -> AmbientLuxMode.CINEMA_IMMERSION
    }

    private fun powerProfileFor(mode: AuraMode): PowerProfile =
        if (mode.targetRefreshHz >= 120) {
            PowerProfile.PERFORMANCE_120HZ
        } else {
            PowerProfile.BALANCED_90HZ
        }

    private fun buildHealth(mode: AuraMode): AuraSystemHealth {
        val items = buildDescriptors()
        val readyCount = items.count { it.ready }
        return AuraSystemHealth(
            version = VERSION,
            totalSubsystems = items.size,
            readySubsystems = readyCount,
            allReady = items.isNotEmpty() && readyCount == items.size,
            activeModeName = mode.label,
            builtInWorldCount = worldCatalog.builtIns().size,
            pronunciationTermCount = pronunciationLexicon.builtInCount,
            descriptors = items,
        )
    }

    private fun buildDescriptors(): List<AuraSubsystemDescriptor> = listOf(
        AuraSubsystemDescriptor(
            id = "ambient_lux_dimmer",
            module = ":core-xr",
            category = "optics",
            ready = readiness { dimmerEngine.currentState.mode },
            summary = "Electrochromic dimming and OLED brightness curve for the active ambient light policy.",
        ),
        AuraSubsystemDescriptor(
            id = "optical_calibration_wizard",
            module = ":core-xr",
            category = "optics",
            ready = readiness { calibrationWizard.state.value.step },
            summary = "Guided optical calibration flow with multi-profile storage and JSON import/export.",
        ),
        AuraSubsystemDescriptor(
            id = "compute_puck_power_governor",
            module = ":core-xr",
            category = "hardware",
            ready = readiness { powerGovernor.state.value.thermalBand },
            summary = "Thermal and battery step-down governor for the compute puck refresh and brightness ceilings.",
        ),
        AuraSubsystemDescriptor(
            id = "aura_privacy_shield",
            module = ":core-xr",
            category = "security",
            ready = readiness { privacyShield.state.value.indicator },
            summary = "Camera shutter, LED invariant, mic hardware mute and public-space bystander shield.",
        ),
        AuraSubsystemDescriptor(
            id = "travel_horizon_stabilizer",
            module = ":core-xr",
            category = "travel",
            ready = readiness { travelStabilizer.state.value.mode },
            summary = "Travel horizon lock, turn compensation and motion-comfort stabilization.",
        ),
        AuraSubsystemDescriptor(
            id = "spatial_tiling_window_manager",
            module = ":feature-workspace",
            category = "workspace",
            ready = readiness { tilingWindowManager.state.value.algorithm },
            summary = "Deterministic tiling and cylindrical panel projection for floating workspaces.",
        ),
        AuraSubsystemDescriptor(
            id = "workspace_template_library",
            module = ":feature-workspace",
            category = "workspace",
            ready = readiness { templateLibrary.size() > 0 },
            summary = "Built-in and custom workspace blueprints that compile into spatial commands.",
        ),
        AuraSubsystemDescriptor(
            id = "offline_spatial_nlu_engine",
            module = ":feature-voice",
            category = "voice",
            ready = readiness { offlineNluEngine.isFullyOffline },
            summary = "On-device multilingual intent parser for spatial workspace voice commands.",
        ),
        AuraSubsystemDescriptor(
            id = "voice_latency_profiler",
            module = ":feature-voice",
            category = "telemetry",
            ready = readiness { voiceLatencyProfiler.snapshot.value.windowLimit > 0 },
            summary = "Voice-to-voice stage latency profiling against per-stage SLA budgets.",
        ),
        AuraSubsystemDescriptor(
            id = "blood_xr_world_catalog",
            module = ":native-bloodxr",
            category = "bloodxr",
            ready = readiness { worldCatalog.builtIns().isNotEmpty() },
            summary = "Registry of the twelve built-in Blood XR worlds plus verified community worlds.",
        ),
        AuraSubsystemDescriptor(
            id = "neutts_pronunciation_lexicon",
            module = ":native-neutts",
            category = "voice",
            ready = readiness { pronunciationLexicon.builtInCount > 0 },
            summary = "Curated and user pronunciation rules that normalize text before NeuTTS synthesis.",
        ),
        AuraSubsystemDescriptor(
            id = "openai_quota_governor",
            module = ":feature-openai",
            category = "resilience",
            ready = readiness { quotaGovernor.state.value.circuitState },
            summary = "Request gate, token pacing and circuit breaker with offline NLU fallback guidance.",
        ),
    )

    private inline fun readiness(probe: () -> Any?): Boolean =
        runCatching { probe() }.isSuccess

    companion object {
        /** Registry schema version reported in every [AuraSystemHealth] snapshot. */
        const val VERSION: String = "1.0.0"
    }
}
