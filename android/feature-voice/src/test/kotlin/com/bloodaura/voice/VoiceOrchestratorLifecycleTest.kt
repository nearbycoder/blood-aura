package com.bloodaura.voice

import com.bloodaura.core.voice.VoiceState
import com.bloodaura.neutts.NeuTtsEngineState
import com.bloodaura.neutts.NeuTtsEvent
import com.bloodaura.neutts.NeuTtsSynthesisRequest
import com.bloodaura.neutts.NeuTtsTelemetry
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.openai.InMemoryOpenAiTokenStore
import com.bloodaura.openai.OpenAiAuthSession
import com.bloodaura.openai.OpenAiStreamEvent
import com.bloodaura.openai.OpenAiTokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class VoiceOrchestratorLifecycleTest {

    @Test
    fun oneAccountReadSuppliesStartupAndTelemetry() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val underlying = InMemoryOpenAiTokenStore(testSession())
        var reads = 0
        val store = object : OpenAiTokenStore by underlying {
            override fun load(): OpenAiAuthSession? {
                reads++
                return underlying.load()
            }
        }
        val voice = buildTestOrchestrator(scope, FakeVoiceTtsEngine(), ScriptedSpatialClient { flowOf() }, tokenStore = store)
        try {
            assertTrue(voice.telemetry.value.authConnected)
            assertEquals(1, reads)
            voice.signOut()
            assertEquals(false, voice.telemetry.value.authConnected)
            voice.signInWithApiKey("fixture")
            assertTrue(voice.telemetry.value.authConnected)
            assertEquals(1, reads)
        } finally {
            voice.close()
            scope.cancel()
        }
    }

    /** Delegates to the regular fake, but lets a test interrupt right as playback is handed off. */
    private class InterruptOnSpeakTtsEngine(
        private val onFirstSpeak: () -> Unit,
    ) : VoiceTtsEngine {
        val delegate = FakeVoiceTtsEngine()
        @Volatile private var shouldInterrupt = true

        override val state: StateFlow<NeuTtsEngineState> get() = delegate.state
        override val telemetry: StateFlow<NeuTtsTelemetry?> get() = delegate.telemetry
        override val clonedVoices: StateFlow<List<NeuTtsVoice>> get() = delegate.clonedVoices
        override val activeVoiceId: StateFlow<String> get() = delegate.activeVoiceId

        override suspend fun setVoice(voiceId: String, language: String?): Result<Unit> =
            delegate.setVoice(voiceId, language)

        override fun speak(request: NeuTtsSynthesisRequest): Flow<NeuTtsEvent> {
            if (shouldInterrupt) {
                shouldInterrupt = false
                onFirstSpeak()
            }
            return delegate.speak(request)
        }

        override fun stopAndFlush(): Long = delegate.stopAndFlush()

        override suspend fun cloneVoice(
            displayName: String,
            samples: FloatArray,
            sampleRate: Int,
            transcript: String,
            language: String,
        ): Result<NeuTtsVoice> = delegate.cloneVoice(displayName, samples, sampleRate, transcript, language)

        override fun close() = delegate.close()
    }

    @Test
    fun interruptionWhileFinalizingHistoryDoesNotOverwriteListeningState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tts = FakeVoiceTtsEngine()
        val cloud = ScriptedSpatialClient {
            flowOf(
                OpenAiStreamEvent.TextDelta("First reply."),
                OpenAiStreamEvent.ResponseCompleted(null, "First reply.", emptyList()),
            )
        }
        val voice = buildTestOrchestrator(scope, tts, cloud)
        val interrupted = AtomicBoolean(false)
        val watcher = scope.launch(Dispatchers.Unconfined) {
            voice.conversationHistory.collect { history ->
                if (history.size == 2 && interrupted.compareAndSet(false, true)) {
                    voice.bargeIn()
                }
            }
        }
        try {
            yield()
            voice.submitTextPrompt("First prompt")
            assertTrue("history publication should trigger the barge-in", interrupted.get())
            assertEquals(VoiceState.LISTENING, voice.telemetry.value.state)
            assertTrue(voice.conversationHistory.value.isNotEmpty())
        } finally {
            watcher.cancel()
            voice.close()
            scope.cancel()
        }
    }

    @Test
    fun bargeInBeforePlaybackStartsDoesNotSpeakTheSupersededSentence() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        lateinit var voice: VoiceToVoiceOrchestrator
        val tts = InterruptOnSpeakTtsEngine { voice.bargeIn() }
        val cloud = ScriptedSpatialClient {
            flowOf(
                OpenAiStreamEvent.TextDelta("Stale reply."),
                OpenAiStreamEvent.ResponseCompleted(null, "Stale reply.", emptyList()),
            )
        }
        voice = buildTestOrchestrator(scope, tts, cloud)
        try {
            val turn = scope.launch { voice.submitTextPrompt("Please answer") }
            turn.join()
            assertTrue("superseded sentence must not reach the TTS engine", tts.delegate.spoken.isEmpty())
            assertEquals(VoiceState.LISTENING, voice.telemetry.value.state)
            assertTrue("barge-in must flush TTS", tts.delegate.stopAndFlushCalls >= 1)
            assertTrue("barge-in must cancel the cloud stream", cloud.cancelCount >= 1)
            assertTrue(voice.conversationHistory.value.isEmpty())
        } finally {
            voice.close()
            scope.cancel()
        }
    }
}
