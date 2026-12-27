package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.InMemoryAuraCommandBus
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.neutts.NeuTtsModelManager
import com.bloodaura.openai.InMemoryOpenAiTokenStore
import com.bloodaura.openai.OpenAiAuthMode
import com.bloodaura.openai.OpenAiAuthSession
import com.bloodaura.openai.OpenAiSpatialClient
import com.bloodaura.openai.OpenAiSubscriptionAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * End-to-end mocked voice → OpenAI Responses SSE (text + tool call) → AuraCommandBus
 * → SentenceStreamChunker → NeuTTS events → VoiceTelemetry pipeline.
 */
class VoicePipelineEndToEndTest {

    private val round1Sse = listOf(
        """event: response.output_text.delta
data: {"type":"response.output_text.delta","delta":"Opening YouTube. "}

""",
        """event: response.output_item.added
data: {"type":"response.output_item.added","output_index":1,"item":{"id":"fc_yt","type":"function_call","call_id":"call_yt","name":"open_app","arguments":""}}

""",
        """event: response.function_call_arguments.delta
data: {"type":"response.function_call_arguments.delta","item_id":"fc_yt","delta":"{\"target\":\"com.google.android.youtube\",\"slot\":\"left\"}"}

""",
        """event: response.completed
data: {"type":"response.completed","response":{"id":"resp_round_1"}}

""",
    ).joinToString("")

    private val round2Sse = listOf(
        """event: response.output_text.delta
data: {"type":"response.output_text.delta","delta":"Done, "}

""",
        """event: response.output_text.delta
data: {"type":"response.output_text.delta","delta":"YouTube is on the left."}

""",
        """event: response.completed
data: {"type":"response.completed","response":{"id":"resp_round_2"}}

""",
    ).joinToString("")

    @Test
    fun streamsTextRunsSpatialToolAndSpeaksViaNeuTts() = runBlocking {
        val tempDir = Files.createTempDirectory("bloodaura-voice-test").toFile()
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(round1Sse))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(round2Sse))
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val baseUrlOverride = server.url("/v1").toString().trimEnd('/')
            val tokenStore = InMemoryOpenAiTokenStore(
                OpenAiAuthSession(
                    mode = OpenAiAuthMode.API_KEY,
                    apiKey = "sk-test",
                    expiresAtEpochMs = Long.MAX_VALUE,
                    apiBaseUrlOverride = baseUrlOverride,
                ),
            )
            val auth = OpenAiSubscriptionAuth(tokenStore)
            val bus = InMemoryAuraCommandBus()
            val dispatched = CopyOnWriteArrayList<AuraCommand>()
            bus.addHandler { command ->
                dispatched += command
                AuraCommandResult(success = true, summary = "Opened com.google.android.youtube on the left.", stateJson = "{\"windows\":1}")
            }
            val tts = FakeVoiceTtsEngine()
            val spatial = OpenAiSpatialClient(
                toolExecutor = AuraCommandBusToolExecutor(bus),
                credentialsProvider = { auth.ensureValidSession() },
                refreshCredentialsProvider = { auth.ensureValidSession(forceRefresh = true) },
                httpClient = OpenAiSpatialClient.defaultHttpClient(),
            )
            val orchestrator = VoiceToVoiceOrchestrator(
                context = null,
                commandBus = bus,
                modelManager = NeuTtsModelManager.forTesting(tempDir),
                auth = auth,
                tokenStore = tokenStore,
                tts = tts,
                spatialClient = OpenAiSpatialConversationClient(spatial),
                scope = scope,
                config = OrchestratorConfig(continuousConversation = false),
            )
            orchestrator.submitTextPrompt("Open YouTube on the left")

            // ---- tool execution through AuraCommandBus ----
            assertEquals(1, dispatched.size)
            val command = dispatched.first() as OpenAppCommand
            assertEquals("com.google.android.youtube", command.target)
            assertEquals(WindowSlot.LEFT, command.slot)

            // ---- NeuTTS received the chunked sentences ----
            // "Done," (5 chars) is shorter than SentenceChunkerConfig.minClauseChars (12)
            // after the first chunk has already been emitted, so round 2 stays one natural sentence.
            assertEquals(
                listOf("Opening YouTube.", "Done, YouTube is on the left."),
                tts.spoken.toList(),
            )

            // ---- telemetry reflects words, TTFA and caption ----
            val telemetry = orchestrator.telemetry.value
            assertEquals(VoiceState.IDLE, telemetry.state)
            assertEquals("Opening YouTube. Done, YouTube is on the left.", telemetry.assistantCaption)
            assertEquals(-1, telemetry.activeWordIndex)
            assertEquals(7, orchestrator.wordTimings.value.last().index)
            assertEquals(47.0, telemetry.ttfaMs, 0.001)
            assertEquals("amelia", telemetry.activeVoiceId)
            assertEquals("en", telemetry.language)
            assertTrue(telemetry.authConnected)

            // ---- conversation history recorded ----
            val history = orchestrator.conversationHistory.value
            assertEquals(2, history.size)
            assertEquals("user", history[0].role)
            assertEquals("Open YouTube on the left", history[0].content)
            assertEquals("assistant", history[1].role)
            assertTrue(history[1].content.startsWith("Opening YouTube."))

            // ---- OpenAI requests: tools + workspace + tool round trip ----
            assertEquals(2, server.requestCount)
            val request1 = server.takeRequest()
            val request2 = server.takeRequest()
            assertEquals("/v1/responses", request1.path)
            assertEquals("Bearer sk-test", request1.getHeader("Authorization"))
            assertEquals("text/event-stream", request1.getHeader("Accept"))

            val body1 = Json.parseToJsonElement(request1.body.readUtf8()).jsonObject
            assertEquals("gpt-4o-mini", body1["model"]!!.jsonPrimitive.content)
            assertEquals(24, body1["tools"]!!.jsonArray.size)
            val instructions = body1["instructions"]!!.jsonPrimitive.content
            assertTrue(instructions.contains("XREAL Aura"))
            assertTrue(instructions.contains("<workspace>"))
            assertTrue(instructions.contains("mode=command_center"))
            assertTrue(instructions.contains("Preferred response language: en"))
            val input1 = body1["input"]!!.jsonArray
            assertEquals(1, input1.size)
            val firstUserText = input1[0].jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertEquals("Open YouTube on the left", firstUserText)

            val body2 = Json.parseToJsonElement(request2.body.readUtf8()).jsonObject
            val input2 = body2["input"]!!.jsonArray
            assertEquals(3, input2.size)
            val functionCall = input2[1].jsonObject
            assertEquals("function_call", functionCall["type"]!!.jsonPrimitive.content)
            assertEquals("call_yt", functionCall["call_id"]!!.jsonPrimitive.content)
            assertEquals("open_app", functionCall["name"]!!.jsonPrimitive.content)
            val functionOutput = input2[2].jsonObject
            assertEquals("function_call_output", functionOutput["type"]!!.jsonPrimitive.content)
            assertEquals("call_yt", functionOutput["call_id"]!!.jsonPrimitive.content)
            val outputJson = Json.parseToJsonElement(functionOutput["output"]!!.jsonPrimitive.content).jsonObject
            assertEquals("true", outputJson["ok"]!!.jsonPrimitive.content)
            assertTrue(outputJson["summary"]!!.jsonPrimitive.content.contains("Opened com.google.android.youtube"))
        } finally {
            scope.cancel()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun surfacesOpenAiAuthErrorInTelemetry() = runBlocking {
        val tempDir = Files.createTempDirectory("bloodaura-voice-error").toFile()
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"message":"Invalid API key provided"}}"""),
        )
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val tokenStore = InMemoryOpenAiTokenStore(
                OpenAiAuthSession(
                    mode = OpenAiAuthMode.API_KEY,
                    apiKey = "sk-bad",
                    expiresAtEpochMs = Long.MAX_VALUE,
                    apiBaseUrlOverride = server.url("/v1").toString().trimEnd('/'),
                ),
            )
            val auth = OpenAiSubscriptionAuth(tokenStore)
            val bus = InMemoryAuraCommandBus()
            val tts = FakeVoiceTtsEngine()
            val spatial = OpenAiSpatialClient(
                toolExecutor = AuraCommandBusToolExecutor(bus),
                credentialsProvider = { auth.ensureValidSession() },
                refreshCredentialsProvider = { null },
            )
            val orchestrator = VoiceToVoiceOrchestrator(
                context = null,
                commandBus = bus,
                modelManager = NeuTtsModelManager.forTesting(tempDir),
                auth = auth,
                tokenStore = tokenStore,
                tts = tts,
                spatialClient = OpenAiSpatialConversationClient(spatial),
                scope = scope,
                config = OrchestratorConfig(continuousConversation = false),
            )

            orchestrator.submitTextPrompt("Hello")

            val telemetry = orchestrator.telemetry.value
            assertEquals(VoiceState.ERROR, telemetry.state)
            assertTrue(tts.spoken.isEmpty())
            assertTrue(telemetry.assistantCaption.contains("401"))
            assertTrue(telemetry.assistantCaption.contains("Invalid API key"))
            assertEquals(telemetry.assistantCaption, orchestrator.lastError.value)
        } finally {
            scope.cancel()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun setVoicePersonaSwitchesLocalTtsAndTelemetry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val tts = FakeVoiceTtsEngine()
            val orchestrator = buildTestOrchestrator(
                scope,
                tts,
                ScriptedSpatialClient { kotlinx.coroutines.flow.flowOf() },
            )
            orchestrator.setVoicePersona("haruka", "ja", 1.15f)
            assertEquals("haruka" to "ja", tts.voiceSwitches.last())
            assertEquals("haruka", orchestrator.telemetry.value.activeVoiceId)
            assertEquals("ja", orchestrator.telemetry.value.language)
            assertNotNull(orchestrator.clonePromptSentence)
        } finally {
            scope.cancel()
        }
    }
}
