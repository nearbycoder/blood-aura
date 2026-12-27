package com.bloodaura.openai

import kotlinx.serialization.json.JsonObject
import java.io.IOException

/** One prior turn of the voice conversation sent back as Responses API input. */
data class OpenAiConversationTurn(
    val role: String,
    val content: String,
) {
    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
        fun user(text: String) = OpenAiConversationTurn(ROLE_USER, text)
        fun assistant(text: String) = OpenAiConversationTurn(ROLE_ASSISTANT, text)
    }
}

/** A single `function_call` emitted by the model. */
data class ToolCallRequest(
    val callId: String,
    val name: String,
    val argumentsJson: String,
)

/** Result returned by an [AuraToolExecutor] for one tool call. */
data class ToolExecutionResult(
    val ok: Boolean,
    val output: String,
)

/**
 * Executes a spatial tool call. In Blood Aura this is backed by
 * `com.bloodaura.core.protocol.AuraCommandBus.dispatch(AuraCommand)`.
 */
fun interface AuraToolExecutor {
    suspend fun execute(toolName: String, arguments: JsonObject): ToolExecutionResult
}

/** Executed tool call with parsed arguments and serialized output (fed back to OpenAI). */
data class ToolCallOutcome(
    val callId: String,
    val name: String,
    val arguments: JsonObject,
    val success: Boolean,
    val output: String,
)

/** Streaming events emitted by [OpenAiSpatialClient.streamConversation]. */
sealed interface OpenAiStreamEvent {
    /** Incremental assistant text (speak immediately via SentenceStreamChunker → NeuTTS). */
    data class TextDelta(val delta: String) : OpenAiStreamEvent

    /** Model started a function call. */
    data class ToolCallStarted(val callId: String, val name: String) : OpenAiStreamEvent

    /** A tool call finished executing through [AuraToolExecutor]. */
    data class ToolCallCompleted(val outcome: ToolCallOutcome) : OpenAiStreamEvent

    /** Whole multi-step response finished. */
    data class ResponseCompleted(
        val responseId: String?,
        val text: String,
        val toolOutcomes: List<ToolCallOutcome>,
    ) : OpenAiStreamEvent

    /** Terminal error for this request. */
    data class Error(
        val message: String,
        val retryable: Boolean = false,
        val httpCode: Int? = null,
    ) : OpenAiStreamEvent
}

data class OpenAiSpatialResult(
    val text: String,
    val toolOutcomes: List<ToolCallOutcome>,
    val responseId: String?,
    val error: String? = null,
)

class OpenAiHttpException(val code: Int, message: String) : IOException(message)

internal class OpenAiRequestCancelledException : IOException("OpenAI request cancelled")
