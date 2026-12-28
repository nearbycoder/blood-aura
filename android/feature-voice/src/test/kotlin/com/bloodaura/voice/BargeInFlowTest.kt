package com.bloodaura.voice

import com.bloodaura.core.voice.VoiceState
import com.bloodaura.openai.OpenAiStreamEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

class BargeInFlowTest {

    @Test
    fun interruptionDuringTheFirstCallbackCanCancelTheRegisteredTurn() = runBlocking {
        // Force a callback before launch() returns, independent of scheduler timing.
        val immediate = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        lateinit var voice: VoiceToVoiceOrchestrator
        val cloud = ScriptedSpatialClient {
            kotlinx.coroutines.flow.flow {
                voice.bargeIn()
                awaitCancellation()
            }
        }
        voice = buildTestOrchestrator(scope, FakeVoiceTtsEngine(), cloud)
        try {
            withTimeout(2_000) {
                withContext(immediate) { voice.submitTextPrompt("Interrupt right away") }
            }
            assertEquals(VoiceState.LISTENING, voice.telemetry.value.state)
            assertTrue(voice.conversationHistory.value.isEmpty())
        } finally {
            voice.close()
            scope.cancel()
        }
    }

    @Test
    fun leavingTheAppStopsSpokenRepliesAndCancelsTheTurn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val tts = FakeVoiceTtsEngine().apply {
            slowSpeak = true
            onSpeakStarted = { started.complete(Unit) }
        }
        val cloud = ScriptedSpatialClient { flowOf(OpenAiStreamEvent.TextDelta("Still speaking.")) }
        val voice = buildTestOrchestrator(scope, tts, cloud)
        try {
            val job = scope.launch { voice.submitTextPrompt("Read this aloud") }
            withTimeout(5_000) { started.await() }
            val flushes = tts.stopAndFlushCalls
            val cancels = cloud.cancelCount
            voice.stopListening()
            assertEquals(VoiceState.IDLE, voice.telemetry.value.state)
            assertTrue(tts.stopAndFlushCalls > flushes)
            assertTrue(cloud.cancelCount > cancels)
            withTimeout(5_000) { job.join() }
            assertTrue(voice.conversationHistory.value.isEmpty())
        } finally {
            voice.close()
            scope.cancel()
        }
    }

    @Test
    fun signOutClearsTheLastReplyAndHistoryBeforeSwitchingAccounts() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cloud = ScriptedSpatialClient { flowOf(OpenAiStreamEvent.TextDelta("A private reply.")) }
        val voice = buildTestOrchestrator(scope, FakeVoiceTtsEngine(), cloud)
        try {
            voice.submitTextPrompt("A private request")
            assertEquals(2, voice.conversationHistory.value.size)
            voice.signOut()
            assertTrue(voice.conversationHistory.value.isEmpty())
            assertTrue(voice.wordTimings.value.isEmpty())
            assertEquals("", voice.telemetry.value.assistantCaption)
            voice.signInWithApiKey("sk-test")
            voice.submitTextPrompt("Fresh request")
            assertTrue(cloud.lastHistory.isEmpty())
        } finally {
            voice.close()
            scope.cancel()
        }
    }

    @Test
    fun bargeInCancelsTtsAndOpenAiStreamAndResumesListening() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val tts = FakeVoiceTtsEngine().apply { slowSpeak = true }
            val speakStarted = CompletableDeferred<Unit>()
            tts.onSpeakStarted = { speakStarted.complete(Unit) }
            val spatial = ScriptedSpatialClient {
                flowOf(OpenAiStreamEvent.TextDelta("Hello there, this is a long answer."))
            }
            val orchestrator = buildTestOrchestrator(scope, tts, spatial)
            orchestrator.startListening()
            assertEquals(VoiceState.LISTENING, orchestrator.telemetry.value.state)

            val promptJob = launch(Dispatchers.Default) {
                orchestrator.submitTextPrompt("Tell me a long story")
            }
            withTimeout(5_000L) { speakStarted.await() }
            awaitCondition { orchestrator.telemetry.value.state == VoiceState.SPEAKING }
            assertTrue(tts.spoken.isNotEmpty())
            assertTrue(orchestrator.telemetry.value.assistantCaption.isNotEmpty())

            orchestrator.bargeIn()

            assertEquals(VoiceState.LISTENING, orchestrator.telemetry.value.state)
            assertEquals("", orchestrator.telemetry.value.assistantCaption)
            assertEquals("", orchestrator.telemetry.value.partialTranscript)
            assertEquals(-1, orchestrator.telemetry.value.activeWordIndex)
            assertTrue("TTS must flush immediately on barge-in", tts.stopAndFlushCalls >= 1)
            assertTrue("OpenAI stream must be cancelled on barge-in", spatial.cancelCount >= 1)

            withTimeout(3_000L) { promptJob.join() }
            assertTrue(promptJob.isCompleted)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bargeInDuringThinkingInterruptsBeforeSpeechStarts() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val tts = FakeVoiceTtsEngine()
            val never = CompletableDeferred<Unit>()
            val spatial = ScriptedSpatialClient {
                kotlinx.coroutines.flow.flow<OpenAiStreamEvent> {
                    emit(OpenAiStreamEvent.TextDelta("partial "))
                    never.await()
                }
            }
            val orchestrator = buildTestOrchestrator(scope, tts, spatial)
            orchestrator.startListening()
            val job = launch(Dispatchers.Default) { orchestrator.submitTextPrompt("Slow request") }
            awaitCondition { spatial.prompts.isNotEmpty() }
            // Text was streamed and chunker may already have sent nothing until boundary; state THINKING or SPEAKING.
            awaitCondition {
                orchestrator.telemetry.value.state == VoiceState.THINKING ||
                    orchestrator.telemetry.value.state == VoiceState.SPEAKING
            }
            orchestrator.bargeIn()
            assertEquals(VoiceState.LISTENING, orchestrator.telemetry.value.state)
            assertTrue(tts.stopAndFlushCalls >= 1)
            assertTrue(spatial.cancelCount >= 1)
            withTimeout(3_000L) { job.join() }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun stopListeningReturnsToIdle() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val orchestrator = buildTestOrchestrator(
                scope,
                FakeVoiceTtsEngine(),
                ScriptedSpatialClient { flowOf<OpenAiStreamEvent>() },
            )
            orchestrator.startListening()
            assertEquals(VoiceState.LISTENING, orchestrator.telemetry.value.state)
            orchestrator.stopListening()
            assertEquals(VoiceState.IDLE, orchestrator.telemetry.value.state)
        } finally {
            scope.cancel()
        }
    }
}
