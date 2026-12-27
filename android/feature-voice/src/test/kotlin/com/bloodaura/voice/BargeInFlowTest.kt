package com.bloodaura.voice

import com.bloodaura.core.voice.VoiceState
import com.bloodaura.openai.OpenAiStreamEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BargeInFlowTest {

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
