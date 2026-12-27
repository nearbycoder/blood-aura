package com.bloodaura.app

import com.bloodaura.bloodxr.runtime.WasmExecutionGuard
import com.bloodaura.bloodxr.runtime.WasmHealthSnapshot
import com.bloodaura.core.hardware.ComputePuckPowerGovernor
import com.bloodaura.core.hardware.PowerAlert
import com.bloodaura.core.hardware.PowerAlertSeverity
import com.bloodaura.core.hardware.PuckPowerState
import com.bloodaura.core.hardware.ThermalBand
import com.bloodaura.core.security.AuraPrivacyShield
import com.bloodaura.core.security.PrivacyShieldState
import com.bloodaura.voice.telemetry.VoiceLatencyProfiler
import com.bloodaura.voice.telemetry.VoiceLatencySnapshot
import com.bloodaura.workspace.devtools.DevInspectorState
import com.bloodaura.workspace.devtools.SpatialDevInspectorHud
import com.bloodaura.workspace.devtools.ThermalThrottleTier
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Redaction-safe, shareable health snapshot for Blood Aura.
 *
 * This report intentionally contains only aggregate hardware/telemetry fields
 * (frame timings, WASM growth pages, voice TTFA, privacy actuator state,
 * battery/thermal state and non-identifying alert codes). It never carries
 * user content, voice transcripts, camera frames, OAuth tokens, account
 * identifiers or any other personal/credential data.
 */
@Serializable
data class AuraDiagnosticsReport(
    val appVersion: String = "1.0.0",
    val deviceModel: String = "XREAL Aura",
    val targetRefreshHz: Int = 120,
    val avgFrameTimeMs: Double = 0.0,
    val p99FrameTimeMs: Double = 0.0,
    val wasmMemoryGrowthPages: Int = 0,
    val voiceMedianTtfaMs: Double = 0.0,
    val privacyShutterEngaged: Boolean = false,
    val cameraLedActive: Boolean = false,
    val batteryPercent: Int = 100,
    val thermalState: String = "nominal",
    val alerts: List<String> = emptyList(),
    val healthy: Boolean = true,
) {
    /** Serializes this report as pretty or compact JSON. */
    fun toJson(prettyPrint: Boolean = true): String =
        AuraDiagnosticsAggregator.encode(this, prettyPrint)

    companion object {
        const val DEFAULT_APP_VERSION: String = "1.0.0"
        const val DEFAULT_DEVICE_MODEL: String = "XREAL Aura"
        const val DEFAULT_TARGET_REFRESH_HZ: Int = 120
    }
}

/**
 * Aggregates live telemetry from the Spatial Dev Inspector HUD, voice latency
 * profiler, compute-puck power governor, privacy shield and WASM execution
 * guard into a single [AuraDiagnosticsReport].
 *
 * All sources default to fresh instances so callers can construct the
 * aggregator standalone (for example in diagnostics panels or unit tests) or
 * pass the process-wide instances wired into the runtime.
 */
class AuraDiagnosticsAggregator(
    private val inspectorHud: SpatialDevInspectorHud = SpatialDevInspectorHud(),
    private val voiceProfiler: VoiceLatencyProfiler = VoiceLatencyProfiler(),
    private val powerGovernor: ComputePuckPowerGovernor = ComputePuckPowerGovernor(),
    private val privacyShield: AuraPrivacyShield = AuraPrivacyShield(),
    private val wasmExecutionGuard: WasmExecutionGuard = WasmExecutionGuard(),
    private val appVersion: String = AuraDiagnosticsReport.DEFAULT_APP_VERSION,
    private val deviceModel: String = AuraDiagnosticsReport.DEFAULT_DEVICE_MODEL,
) {
    /** Generates a fresh live diagnostics snapshot from every telemetry source. */
    fun snapshot(): AuraDiagnosticsReport {
        val inspectorState: DevInspectorState = inspectorHud.publishState()
        val voiceState: VoiceLatencySnapshot = voiceProfiler.currentSnapshot()
        val powerState: PuckPowerState = powerGovernor.state.value
        val privacyState: PrivacyShieldState = privacyShield.state.value
        val wasmState: WasmHealthSnapshot = wasmExecutionGuard.snapshot()

        val stats = inspectorState.frameStats
        val targetHz = inspectorState.refreshRateHz.coerceAtLeast(1)
        val targetBudgetMs = 1000.0 / targetHz.toDouble()
        val avgFrameMs = sanitizeNonNegative(stats.averageFrameMs.toDouble())
        val p99FrameMs = sanitizeNonNegative(stats.p99Ms.toDouble())

        val wasmGrowthPages = if (wasmState.moduleLoaded) {
            (wasmState.currentMemoryPages -
                maxOf(wasmState.initialMemoryPages, wasmState.warmupMemoryPages))
                .coerceAtLeast(0)
        } else {
            inspectorState.memoryThermal.wasmGrowthPages.coerceAtLeast(0)
        }

        val voiceMedianMs = sanitizeNonNegative(
            voiceState.overallStats?.p50Ms
                ?: voiceState.lastTurn?.voiceToVoiceTtfaMs
                ?: 0.0,
        )

        val shutterEngaged = privacyState.camera.privacyShutterEngaged ||
            privacyState.indicator.privacyShutterEngaged
        val cameraLedActive = privacyState.camera.privacyLedActive ||
            privacyState.indicator.cameraPrivacyLedActive

        val alerts = LinkedHashSet<String>()

        // HUD rule-engine alerts are enum-driven codes only (no user content).
        inspectorState.alerts.forEach { alert ->
            alerts.add(alert.code.wire)
        }

        if (shutterEngaged) alerts.add(ALERT_PRIVACY_SHUTTER_ENGAGED)
        if (privacyState.camera.ledSelfCheckFault) alerts.add(ALERT_CAMERA_LED_FAULT)

        powerState.alerts.forEach { alert ->
            if (alert.severity != PowerAlertSeverity.INFO) {
                alerts.add("power_${alert.name.lowercase()}")
            }
        }

        wasmState.violations
            .sortedBy { it.ordinal }
            .forEach { violation ->
                alerts.add("wasm_${violation.name.lowercase()}")
            }
        if (wasmState.terminated) alerts.add(ALERT_WASM_TERMINATED)

        if (voiceState.hasRegression) alerts.add(ALERT_VOICE_REGRESSION)

        val thermalState = when {
            powerState.thermalBand != ThermalBand.NOMINAL ->
                powerState.thermalBand.name.lowercase()
            inspectorState.memoryThermal.thermalTier != ThermalThrottleTier.NOMINAL ->
                inspectorState.memoryThermal.thermalTier.wire
            else -> "nominal"
        }

        val healthy = alerts.isEmpty() &&
            !wasmState.terminated &&
            (stats.sampleCount == 0 || p99FrameMs <= targetBudgetMs + FRAME_BUDGET_EPSILON_MS)

        return AuraDiagnosticsReport(
            appVersion = appVersion,
            deviceModel = deviceModel,
            targetRefreshHz = targetHz,
            avgFrameTimeMs = avgFrameMs,
            p99FrameTimeMs = p99FrameMs,
            wasmMemoryGrowthPages = wasmGrowthPages,
            voiceMedianTtfaMs = voiceMedianMs,
            privacyShutterEngaged = shutterEngaged,
            cameraLedActive = cameraLedActive,
            batteryPercent = powerState.batteryPercent.coerceIn(0, 100),
            thermalState = thermalState,
            alerts = alerts.toList(),
            healthy = healthy,
        )
    }

    /** Refreshes and serializes the live diagnostics snapshot as JSON. */
    fun exportJson(prettyPrint: Boolean = true): String =
        encode(snapshot(), prettyPrint)

    companion object {
        private const val ALERT_PRIVACY_SHUTTER_ENGAGED = "privacy_shutter_engaged"
        private const val ALERT_CAMERA_LED_FAULT = "camera_led_self_check_fault"
        private const val ALERT_WASM_TERMINATED = "wasm_terminated"
        private const val ALERT_VOICE_REGRESSION = "voice_latency_regression"
        private const val FRAME_BUDGET_EPSILON_MS = 1e-6

        private val compactJson: Json = Json {
            encodeDefaults = true
            explicitNulls = false
            isLenient = false
            ignoreUnknownKeys = false
        }

        private val prettyJson: Json = Json(from = compactJson) {
            prettyPrint = true
        }

        /** Encodes [report] with the aggregator's redaction-safe schema. */
        fun encode(report: AuraDiagnosticsReport, prettyPrint: Boolean = true): String {
            val codec = if (prettyPrint) prettyJson else compactJson
            return codec.encodeToString(AuraDiagnosticsReport.serializer(), report)
        }

        /** Decodes a report produced by [encode] / [exportJson]. */
        fun decode(json: String): AuraDiagnosticsReport =
            compactJson.decodeFromString(AuraDiagnosticsReport.serializer(), json)

        /** Convenience mapper for power alerts that are safe to expose externally. */
        @Suppress("unused")
        internal fun isActionable(alert: PowerAlert): Boolean =
            alert.severity != PowerAlertSeverity.INFO

        private fun sanitizeNonNegative(value: Double): Double =
            if (value.isFinite() && value > 0.0) value else 0.0
    }
}
