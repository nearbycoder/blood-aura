package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.InMemoryAuraCommandBus
import com.bloodaura.neutts.NeuTtsCatalog
import com.bloodaura.neutts.NeuTtsInstallState
import com.bloodaura.openai.InMemoryOpenAiTokenStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class VoiceInstallationRoutingTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val native = FakeVoiceTtsEngine()
    private val device = FakeVoiceTtsEngine()
    private val bus = InMemoryAuraCommandBus().apply { addHandler { AuraCommandResult(true, "Opened Aura Solar.") } }
    private val voice = buildTestOrchestrator(
        scope, native, ScriptedSpatialClient { emptyFlow() }, bus, InMemoryOpenAiTokenStore(),
        deviceVoice = device,
    )
    private val ready = NeuTtsInstallState.Ready(File("."), true, NeuTtsCatalog.voiceById.keys, true, true, false, "2.0.1")

    @After fun cleanUp() {
        voice.close()
        scope.cancel()
    }

    @Test fun playbackFollowsTheInstallStateWithoutRestart() {
        assertTrue(voice.hasNeuTts)
        for (state in listOf(
            NeuTtsInstallState.Preparing("Preparing"),
            NeuTtsInstallState.NotInstalled(listOf("decoder"), false, 0),
            NeuTtsInstallState.Downloading("decoder", 1, 2, 10, 100, 0.5f),
            NeuTtsInstallState.Verifying("decoder", 0.95f),
            NeuTtsInstallState.Error("No network"),
            ready.copy(modelFilesPresent = false),
            ready.copy(stockVoiceIds = emptySet()),
            ready.copy(usingFallback = true),
        )) assertSame(device, voice.speechFor(state))
        assertSame(native, voice.speechFor(ready))
        assertSame(device, voice.speechFor(ready.copy(hasJapaneseDictionary = false), "ja"))
        assertSame(native, voice.speechFor(ready.copy(hasJapaneseDictionary = false), "en"))
        assertSame(native, voice.speechFor(ready, "ja"))
        assertSame(native, voice.speechFor(ready.copy(hasVoiceEncoder = false)))
        assertSame(device, voice.speechFor(NeuTtsInstallState.Error("Cancelled")))
    }

    @Test fun aPartialInstallCanUseTheVoicesThatAreActuallyPresent() {
        val partial = ready.copy(stockVoiceIds = setOf("oscar"))
        assertSame(device, voice.speechFor(partial, "en", "amelia"))
        assertSame(native, voice.speechFor(partial, "en", "oscar"))
        assertSame(native, voice.speechFor(NeuTtsInstallState.Error("Offline", partial), "en", "oscar"))
        assertSame(device, voice.speechFor(NeuTtsInstallState.Error("Offline", partial), "en", "amelia"))
    }

    @Test fun nativeBuildPlaysDeviceSpeechBeforeWeightsAndDoesNotStartCloning() = runBlocking {
        assertFalse(voice.supportsVoiceCloning)
        voice.setVoicePersona("amelia", "en", 1.2f)
        assertEquals("amelia", device.voiceSwitches.single().first)
        assertTrue(voice.previewDeviceVoice())
        voice.submitTextPrompt("Open Solar")
        assertEquals(2, device.requests.size)
        assertEquals("Opened Aura Solar.", device.spoken.last())
        assertEquals(1.2f, device.requests.last().speechRate)
        assertTrue(native.spoken.isEmpty())
        assertTrue(native.voiceSwitches.isEmpty())
        voice.stopListening()
        assertTrue(device.stopAndFlushCalls > 0)
        assertTrue(native.stopAndFlushCalls > 0)
        voice.close()
        assertTrue(device.closed)
        assertTrue(native.closed)
    }
}
