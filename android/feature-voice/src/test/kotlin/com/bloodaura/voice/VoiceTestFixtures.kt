package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.InMemoryAuraCommandBus
import com.bloodaura.neutts.NeuTtsEngineState
import com.bloodaura.neutts.NeuTtsEvent
import com.bloodaura.neutts.NeuTtsModelManager
import com.bloodaura.neutts.NeuTtsSynthesisRequest
import com.bloodaura.neutts.NeuTtsTelemetry
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.neutts.NeuTtsWordTiming
import com.bloodaura.openai.OpenAiAuthMode
import com.bloodaura.openai.OpenAiAuthSession
import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.OpenAiStreamEvent
import com.bloodaura.openai.OpenAiSubscriptionAuth
import com.bloodaura.openai.OpenAiTokenStore
import com.bloodaura.openai.InMemoryOpenAiTokenStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.CopyOnWriteArrayList

class FakeVoiceTtsEngine : VoiceTtsEngine {
    override val state = MutableStateFlow<NeuTtsEngineState>(NeuTtsEngineState.Ready("amelia", "en", false, "fake"))
    override val telemetry = MutableStateFlow<NeuTtsTelemetry?>(null)
    override val clonedVoices = MutableStateFlow<List<NeuTtsVoice>>(emptyList())
    override val activeVoiceId = MutableStateFlow("amelia")

    val spoken = CopyOnWriteArrayList<String>()
    val voiceSwitches = CopyOnWriteArrayList<Pair<String, String?>>()
    val requests = CopyOnWriteArrayList<NeuTtsSynthesisRequest>()

    @Volatile var stopAndFlushCalls = 0
    @Volatile var stopAndFlushLatencyMicros = 420L
    @Volatile var slowSpeak = false
    @Volatile var onSpeakStarted: (() -> Unit)? = null
    @Volatile var closed = false

    override suspend fun setVoice(voiceId: String, language: String?): Result<Unit> {
        voiceSwitches += voiceId to language
        activeVoiceId.value = voiceId
        return Result.success(Unit)
    }

    override fun speak(request: NeuTtsSynthesisRequest): Flow<NeuTtsEvent> = flow {
        requests += request
        spoken += request.text
        val words = request.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        emit(NeuTtsEvent.AudioChunk(FloatArray(480) { 0f }, 24_000, 0))
        words.forEachIndexed { index, word ->
            emit(NeuTtsEvent.Word(NeuTtsWordTiming(index, word, index.toLong() * 200L, (index + 1).toLong() * 200L)))
        }
        if (slowSpeak) {
            onSpeakStarted?.invoke()
            awaitCancellation()
        } else {
            emit(
                NeuTtsEvent.Completed(
                    NeuTtsTelemetry(
                        voiceId = request.voiceId ?: "amelia",
                        language = request.language ?: "en",
                        ttfaMs = 47L,
                        generationMs = 120L,
                        audioDurationMs = words.size.toLong() * 250L,
                        realTimeFactor = 0.12f,
                        chunkCount = 1,
                        wordCount = words.size,
                        cancelled = false,
                        engine = "fake-neutts",
                        usingFallback = true,
                        statusCode = 0,
                    ),
                ),
            )
        }
    }

    override fun stopAndFlush(): Long {
        stopAndFlushCalls++
        return stopAndFlushLatencyMicros
    }

    override suspend fun cloneVoice(
        displayName: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
    ): Result<NeuTtsVoice> = Result.failure(UnsupportedOperationException("clone not configured in fake"))

    override fun close() {
        closed = true
    }
}

class ScriptedSpatialClient(
    private val script: (String) -> Flow<OpenAiStreamEvent>,
) : SpatialConversationClient {
    @Volatile var cancelCount = 0
    val prompts = CopyOnWriteArrayList<String>()
    @Volatile var lastWorkspaceSummary: String? = null
    @Volatile var lastHistory: List<OpenAiConversationTurn> = emptyList()

    override fun streamConversation(
        history: List<OpenAiConversationTurn>,
        userMessage: String,
        workspaceSummary: String?,
        language: String,
    ): Flow<OpenAiStreamEvent> {
        prompts += userMessage
        lastWorkspaceSummary = workspaceSummary
        lastHistory = history
        return script(userMessage)
    }

    override fun cancelCurrentRequest() {
        cancelCount++
    }
}

fun testSession(): OpenAiAuthSession = OpenAiAuthSession(
    accessToken = "test-access-token",
    refreshToken = "test-refresh-token",
    accountId = "acct_test",
    expiresAtEpochMs = Long.MAX_VALUE / 2,
    mode = OpenAiAuthMode.API_KEY,
    apiKey = "sk-test",
    apiBaseUrlOverride = null,
)

fun buildTestOrchestrator(
    scope: CoroutineScope,
    tts: VoiceTtsEngine,
    spatial: SpatialConversationClient,
    bus: AuraCommandBus = InMemoryAuraCommandBus(),
    tokenStore: OpenAiTokenStore = InMemoryOpenAiTokenStore(testSession()),
    config: OrchestratorConfig = OrchestratorConfig(continuousConversation = false),
    capture: AuraVoiceCapture? = null,
    systemStt: AndroidSpeechRecognizerStt? = null,
    deviceVoice: VoiceTtsEngine? = tts as? AndroidDeviceSpeech,
): VoiceToVoiceOrchestrator {
    val auth = OpenAiSubscriptionAuth(tokenStore)
    return VoiceToVoiceOrchestrator(
        context = null,
        commandBus = bus,
        modelManager = NeuTtsModelManager.forTesting(),
        auth = auth,
        tokenStore = tokenStore,
        tts = tts,
        spatialClient = spatial,
        capture = capture,
        systemStt = systemStt,
        localSttBridge = null,
        scope = scope,
        config = config,
        ownsScope = false,
        deviceVoice = deviceVoice,
    )
}

/** Waits until [condition] becomes true, polling cooperatively. */
suspend fun awaitCondition(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        if (System.currentTimeMillis() > deadline) error("Timed out waiting for condition")
        kotlinx.coroutines.delay(10)
    }
}
