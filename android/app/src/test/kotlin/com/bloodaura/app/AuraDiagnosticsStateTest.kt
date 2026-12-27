package com.bloodaura.app

import com.bloodaura.core.security.AuraPrivacyShield
import com.bloodaura.core.security.CaptureConsent
import com.bloodaura.core.security.VisionCaptureRequest
import com.bloodaura.voice.telemetry.VoiceLatencyProfiler
import com.bloodaura.voice.telemetry.VoicePipelineStage
import com.bloodaura.workspace.devtools.SpatialDevInspectorHud
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraDiagnosticsStateTest {

    private class Fixture {
        val hud = SpatialDevInspectorHud()
        val voice = VoiceLatencyProfiler()
        val privacy = AuraPrivacyShield()

        val aggregator = AuraDiagnosticsAggregator(
            inspectorHud = hud,
            voiceProfiler = voice,
            privacyShield = privacy,
        )
    }

    @Test
    fun nominalReportIsHealthy() {
        val fixture = Fixture()
        val hz = 120
        val budgetMs = 1000.0 / hz

        fixture.hud.recordFrame(
            cpuMs = 4f,
            gpuMs = 3f,
            x1sMtpMs = 5f,
            drawCalls = 10,
            instances = 2,
            triangles = 100,
        )
        fixture.voice.recordTurn(
            stageMs = mapOf(
                VoicePipelineStage.OPENAI_TTFT to 300.0,
                VoicePipelineStage.FIRST_SENTENCE_CHUNK to 100.0,
                VoicePipelineStage.NEUTTS_TTFA to 40.0,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 10.0,
            ),
        )

        val report = fixture.aggregator.snapshot()

        assertTrue(report.healthy)
        assertTrue(report.alerts.isEmpty())
        assertEquals("1.0.0", report.appVersion)
        assertEquals("XREAL Aura", report.deviceModel)
        assertEquals(hz, report.targetRefreshHz)
        assertTrue(report.avgFrameTimeMs > 0.0)
        assertTrue(report.p99FrameTimeMs <= budgetMs)
        assertEquals(0, report.wasmMemoryGrowthPages)
        assertTrue(report.voiceMedianTtfaMs > 0.0)
        assertFalse(report.privacyShutterEngaged)
        assertFalse(report.cameraLedActive)
        assertEquals(80, report.batteryPercent)
        assertEquals("nominal", report.thermalState)
    }

    @Test
    fun frameBudgetOverrunRaisesAlert() {
        val fixture = Fixture()
        val budgetMs = 1000.0 / 120.0
        val overBudgetMs = (budgetMs + 1.5).toFloat()

        fixture.hud.recordFrame(
            cpuMs = overBudgetMs,
            gpuMs = overBudgetMs,
            x1sMtpMs = 1f,
            drawCalls = 10,
            instances = 1,
            triangles = 50,
        )

        val report = fixture.aggregator.snapshot()

        assertFalse(report.healthy)
        assertTrue(report.alerts.contains("p99_frame_budget"))
        assertTrue(report.p99FrameTimeMs > budgetMs)
        assertTrue(report.avgFrameTimeMs > 0.0)
    }

    @Test
    fun privacyShutterTriggerRaisesAlert() {
        val fixture = Fixture()
        fixture.privacy.setCameraPrivacyShutterEngaged(true)

        val report = fixture.aggregator.snapshot()

        assertTrue(report.privacyShutterEngaged)
        assertFalse(report.healthy)
        assertTrue(report.alerts.contains("privacy_shutter_engaged"))
    }

    @Test
    fun cameraCaptureActivatesPrivacyLed() {
        val fixture = Fixture()
        val decision = fixture.privacy.requestCameraCapture(
            VisionCaptureRequest(
                caller = "diagnostics-test",
                purpose = "unit-test",
                ephemeralOnly = true,
                consent = CaptureConsent.MANUAL_CAPTURE,
            ),
        )
        assertTrue(decision.allowed)
        assertNotNull(decision.frameLeaseId)

        val report = fixture.aggregator.snapshot()

        assertTrue(report.cameraLedActive)
        assertFalse(report.privacyShutterEngaged)
        assertFalse(report.alerts.contains("privacy_shutter_engaged"))
    }

    @Test
    fun jsonSerializationRoundTrips() {
        val report = AuraDiagnosticsReport(
            appVersion = "1.2.3",
            deviceModel = "XREAL Aura",
            targetRefreshHz = 90,
            avgFrameTimeMs = 7.25,
            p99FrameTimeMs = 9.5,
            wasmMemoryGrowthPages = 2,
            voiceMedianTtfaMs = 410.5,
            privacyShutterEngaged = true,
            cameraLedActive = false,
            batteryPercent = 42,
            thermalState = "warm",
            alerts = listOf("p99_frame_budget", "privacy_shutter_engaged"),
            healthy = false,
        )

        val pretty = AuraDiagnosticsAggregator.encode(report, prettyPrint = true)
        val compact = AuraDiagnosticsAggregator.encode(report, prettyPrint = false)

        assertTrue(pretty.contains("\n"))
        assertFalse(compact.contains("\n"))
        assertEquals(report, AuraDiagnosticsAggregator.decode(pretty))
        assertEquals(report, AuraDiagnosticsAggregator.decode(compact))
        assertEquals(
            report,
            AuraDiagnosticsAggregator.decode(report.toJson(prettyPrint = true)),
        )
    }

    @Test
    fun aggregatorExportJsonMatchesLiveSnapshot() {
        val fixture = Fixture()
        fixture.privacy.setCameraPrivacyShutterEngaged(true)

        val json = fixture.aggregator.exportJson(prettyPrint = false)
        val decoded = AuraDiagnosticsAggregator.decode(json)

        assertEquals(fixture.aggregator.snapshot(), decoded)
        assertTrue(decoded.alerts.contains("privacy_shutter_engaged"))
        assertFalse(decoded.healthy)
    }
}
