package com.bloodaura.app

import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.security.AuraPrivacyShield
import com.bloodaura.openai.plugins.CustomToolDefinition
import com.bloodaura.openai.plugins.CustomToolPluginRegistry
import com.bloodaura.openai.plugins.PluginRegistrationResult
import com.bloodaura.openai.plugins.ToolPluginManifest
import com.bloodaura.voice.interpreter.BilingualInterpreterEngine
import com.bloodaura.voice.telemetry.VoiceLatencyProfiler
import com.bloodaura.voice.telemetry.VoicePipelineStage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraCommandRouterTest {

    @Test
    fun routesModeDimmingAndAppCommandsOffline() {
        val router = AuraCommandRouter()

        val modeDecision = router.route("switch to cinema mode")
        assertTrue(modeDecision.handledOffline)
        assertFalse(modeDecision.requiresCloudLlm)
        assertFalse(modeDecision.blockedByPrivacy)
        assertEquals("switch_mode", modeDecision.matchedIntent)
        val mode = modeDecision.commands.single() as SwitchModeCommand
        assertEquals(AuraMode.IMAX_CINEMA, mode.mode)
        assertTrue(modeDecision.spokenReply.isNotBlank())

        val dimDecision = router.route("dim to 4")
        assertTrue(dimDecision.handledOffline)
        assertFalse(dimDecision.requiresCloudLlm)
        assertEquals("set_electrochromic_dimming", dimDecision.matchedIntent)
        val dim = dimDecision.commands.single() as SetElectrochromicDimmingCommand
        assertEquals(4, dim.level)

        val appDecision = router.route("open youtube")
        assertTrue(appDecision.handledOffline)
        assertFalse(appDecision.requiresCloudLlm)
        assertEquals("open_app", appDecision.matchedIntent)
        val app = appDecision.commands.single() as OpenAppCommand
        assertEquals("youtube", app.target)
    }

    @Test
    fun routesCompoundOfflineUtteranceInOrder() {
        val router = AuraCommandRouter()
        val decision = router.route("Switch to cinema mode, dim to 5, and open Plex")

        assertTrue(decision.handledOffline)
        assertFalse(decision.requiresCloudLlm)
        assertEquals(3, decision.commands.size)
        assertTrue(decision.commands[0] is SwitchModeCommand)
        assertTrue(decision.commands[1] is SetElectrochromicDimmingCommand)
        assertTrue(decision.commands[2] is OpenAppCommand)
        assertEquals("switch_mode+set_electrochromic_dimming+open_app", decision.matchedIntent)
    }

    @Test
    fun blocksCameraCaptureWhenPrivacyShutterEngaged() {
        val shield = AuraPrivacyShield()
        shield.setCameraPrivacyShutterEngaged(true)
        val router = AuraCommandRouter(privacyShield = shield)

        val decision = router.route("take a photo")

        assertTrue(decision.blockedByPrivacy)
        assertTrue(decision.commands.isEmpty())
        assertTrue(decision.handledOffline)
        assertFalse(decision.requiresCloudLlm)
        assertEquals("capture_spatial_moment", decision.matchedIntent)
        assertTrue(decision.spokenReply.contains("shutter", ignoreCase = true))
    }

    @Test
    fun blocksCameraCaptureWhenPrivacyLedHasFault() {
        val shield = AuraPrivacyShield()
        shield.setCameraLedSelfCheckFault(true)
        val router = AuraCommandRouter(privacyShield = shield)

        val decision = router.route("take a screenshot")

        assertTrue(decision.blockedByPrivacy)
        assertTrue(decision.commands.isEmpty())
        assertTrue(decision.handledOffline)
        assertFalse(decision.requiresCloudLlm)
        assertTrue(decision.spokenReply.contains("LED", ignoreCase = true))
        assertFalse(decision.spokenReply.contains("Capturing", ignoreCase = true))
    }

    @Test
    fun blocksOnlyPrivacySensitiveCommandInMixedUtterance() {
        val shield = AuraPrivacyShield()
        shield.setCameraPrivacyShutterEngaged(true)
        val router = AuraCommandRouter(privacyShield = shield)

        val decision = router.route("dim to 4 and take a photo")

        assertTrue(decision.blockedByPrivacy)
        assertTrue(decision.handledOffline)
        assertFalse(decision.requiresCloudLlm)
        assertEquals(1, decision.commands.size)
        assertTrue(decision.commands.single() is SetElectrochromicDimmingCommand)
        assertTrue(decision.spokenReply.contains("shutter", ignoreCase = true))
    }

    @Test
    fun allowsCaptureWhenPrivacyShieldIsHealthy() {
        val router = AuraCommandRouter(privacyShield = AuraPrivacyShield())

        val decision = router.route("take a photo")

        assertFalse(decision.blockedByPrivacy)
        assertTrue(decision.handledOffline)
        val command = decision.commands.single()
        assertTrue(command is CaptureSpatialMomentCommand)
        assertEquals("capture_spatial_moment", decision.matchedIntent)
    }

    @Test
    fun signalsCloudFallbackForConversationalUtterance() {
        val router = AuraCommandRouter()

        val decision = router.route("What's the capital of Japan?")

        assertTrue(decision.requiresCloudLlm)
        assertFalse(decision.handledOffline)
        assertFalse(decision.blockedByPrivacy)
        assertTrue(decision.commands.isEmpty())
        assertEquals("general_knowledge_query", decision.matchedIntent)
        assertTrue(decision.spokenReply.contains("internet", ignoreCase = true))
    }

    @Test
    fun signalsCloudFallbackForUnmatchedUtterance() {
        val router = AuraCommandRouter()

        val decision = router.route("flurbo glarb the zibble")

        assertTrue(decision.requiresCloudLlm)
        assertFalse(decision.handledOffline)
        assertTrue(decision.commands.isEmpty())
        assertEquals("unknown", decision.matchedIntent)
    }

    @Test
    fun recordsSubMillisecondRoutingLatencyInProfiler() {
        var calls = 0
        val nanoTime: () -> Long = {
            calls += 1
            if (calls == 1) 0L else 750_000L
        }
        val profiler = VoiceLatencyProfiler()
        val router = AuraCommandRouter(
            latencyProfiler = profiler,
            nanoTime = nanoTime,
        )

        val decision = router.route("open youtube")

        assertEquals(0.75, decision.latencyMs, 1e-9)
        assertTrue(decision.handledOffline)
        val snapshot = profiler.snapshot.value
        assertEquals(1, snapshot.totalTurnsRecorded)
        val turn = snapshot.lastTurn
        assertNotNull(turn)
        assertTrue(turn!!.offlineNlu)
        assertFalse(turn.cacheHit)
        assertEquals(0.75, turn.stageMs[VoicePipelineStage.TOOL_EXECUTION]!!, 1e-9)
    }

    @Test
    fun recordsLatencyForEveryRouteDecision() {
        val profiler = VoiceLatencyProfiler()
        val router = AuraCommandRouter(latencyProfiler = profiler)

        val offline = router.route("open youtube")
        val cloud = router.route("tell me a story")

        assertTrue(offline.latencyMs >= 0.0)
        assertTrue(cloud.latencyMs >= 0.0)
        assertEquals(2, profiler.snapshot.value.totalTurnsRecorded)
        assertTrue(profiler.snapshot.value.recentTurns[0].offlineNlu)
        assertFalse(profiler.snapshot.value.recentTurns[1].offlineNlu)
    }

    @Test
    fun delegatesUtteranceToActiveBilingualInterpreter() {
        val interpreter = BilingualInterpreterEngine(
            wearerLanguage = "en",
            interlocutorLanguage = "es",
        )
        interpreter.resume()
        val router = AuraCommandRouter(interpreterEngine = interpreter)

        val decision = router.route("Hello")

        assertEquals(AuraCommandRouter.INTERPRETER_INTENT, decision.matchedIntent)
        assertTrue(decision.commands.isEmpty())
        assertFalse(decision.requiresCloudLlm)
        assertFalse(decision.blockedByPrivacy)
        assertTrue(decision.handledOffline)
        assertEquals("Hola", decision.spokenReply)
        assertEquals(1, interpreter.state.value.turnCount)
    }

    @Test
    fun interpreterOverrideDelegatesWithoutResumingEngine() {
        val interpreter = BilingualInterpreterEngine(
            wearerLanguage = "en",
            interlocutorLanguage = "fr",
        )
        val router = AuraCommandRouter(interpreterEngine = interpreter)
        router.setInterpreterActive(true)

        val decision = router.route("Hello")

        assertEquals(AuraCommandRouter.INTERPRETER_INTENT, decision.matchedIntent)
        assertEquals("Bonjour", decision.spokenReply)
        assertFalse(decision.requiresCloudLlm)
    }

    @Test
    fun doesNotDelegateWhenInterpreterIsIdle() {
        val interpreter = BilingualInterpreterEngine(
            wearerLanguage = "en",
            interlocutorLanguage = "es",
        )
        val router = AuraCommandRouter(interpreterEngine = interpreter)

        val decision = router.route("open youtube")

        assertEquals("open_app", decision.matchedIntent)
        assertEquals(0, interpreter.state.value.turnCount)
    }

    @Test
    fun resolvesInstalledOpenAiPluginToolByName() = runBlocking {
        val registry = CustomToolPluginRegistry()
        val tool = CustomToolDefinition(
            name = "obs_switch_scene",
            description = "Switch the active OBS scene",
        )
        val manifest = ToolPluginManifest(
            pluginId = "obs_bridge",
            version = "1.0.0",
            author = "community_dev",
            displayName = "OBS Bridge",
            tools = listOf(tool),
        )
        val registration = registry.register(manifest, handler = { "ok" })
        assertTrue(registration is PluginRegistrationResult.Success)
        val router = AuraCommandRouter(pluginRegistry = registry)

        val decision = router.route("switch active obs scene")

        assertEquals("obs_switch_scene", decision.matchedIntent)
        assertTrue(decision.requiresCloudLlm)
        assertFalse(decision.handledOffline)
        assertTrue(decision.commands.isEmpty())
        assertTrue(decision.spokenReply.contains("obs_switch_scene"))
    }
}
