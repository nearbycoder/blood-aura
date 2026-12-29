package com.bloodaura.voice

import com.bloodaura.neutts.NeuTtsEngine
import com.bloodaura.neutts.NeuTtsEngineState
import com.bloodaura.neutts.NeuTtsEvent
import com.bloodaura.neutts.NeuTtsSynthesisRequest
import com.bloodaura.neutts.NeuTtsTelemetry
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.OpenAiSpatialClient
import com.bloodaura.openai.OpenAiStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/** Small seam over [OpenAiSpatialClient] so the orchestrator is unit-testable. */
interface SpatialConversationClient {
    fun streamConversation(
        history: List<OpenAiConversationTurn>,
        userMessage: String,
        workspaceSummary: String? = null,
        language: String = "en",
    ): Flow<OpenAiStreamEvent>

    fun cancelCurrentRequest()
}

class OpenAiSpatialConversationClient(
    private val delegate: OpenAiSpatialClient,
) : SpatialConversationClient {
    override fun streamConversation(
        history: List<OpenAiConversationTurn>,
        userMessage: String,
        workspaceSummary: String?,
        language: String,
    ): Flow<OpenAiStreamEvent> = delegate.streamConversation(history, userMessage, workspaceSummary, language)

    override fun cancelCurrentRequest() = delegate.cancelCurrentRequest()
}

/** Small seam over [NeuTtsEngine] for NeuTTS Mini 1 streaming synthesis. */
interface VoiceTtsEngine : Closeable {
    val state: StateFlow<NeuTtsEngineState>
    val telemetry: StateFlow<NeuTtsTelemetry?>
    val clonedVoices: StateFlow<List<NeuTtsVoice>>
    val activeVoiceId: StateFlow<String>

    suspend fun setVoice(voiceId: String, language: String? = null): Result<Unit>

    fun speak(request: NeuTtsSynthesisRequest): Flow<NeuTtsEvent>

    fun stopAndFlush(): Long

    suspend fun cloneVoice(
        displayName: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
    ): Result<NeuTtsVoice>

    suspend fun deleteClonedVoice(voiceId: String): Boolean = false

    fun refreshClonedVoices() {}

    override fun close() {}
}

class NeuTtsVoiceEngineAdapter(
    private val engine: NeuTtsEngine,
) : VoiceTtsEngine {
    override val state: StateFlow<NeuTtsEngineState> get() = engine.state
    override val telemetry: StateFlow<NeuTtsTelemetry?> get() = engine.telemetry
    override val clonedVoices: StateFlow<List<NeuTtsVoice>> get() = engine.clonedVoices
    override val activeVoiceId: StateFlow<String> get() = engine.activeVoiceId

    override suspend fun setVoice(voiceId: String, language: String?): Result<Unit> = engine.setVoice(voiceId, language)

    override fun speak(request: NeuTtsSynthesisRequest): Flow<NeuTtsEvent> = engine.speak(request)

    override fun stopAndFlush(): Long = engine.stopAndFlush()

    override suspend fun cloneVoice(
        displayName: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
    ): Result<NeuTtsVoice> = engine.cloneVoice(displayName, samples, sampleRate, transcript, language)

    override suspend fun deleteClonedVoice(voiceId: String): Boolean = engine.deleteClonedVoice(voiceId)

    override fun refreshClonedVoices() = engine.refreshClonedVoices()

    override fun close() = engine.close()
}
