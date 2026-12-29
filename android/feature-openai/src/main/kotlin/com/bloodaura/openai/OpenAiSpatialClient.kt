package com.bloodaura.openai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class OpenAiSpatialConfig(
    /** Null = gpt-5.1-codex for subscription OAuth and gpt-4o-mini for API-key mode. */
    val model: String? = null,
    /** Max tool-call → model round trips for one user utterance. */
    val maxToolRounds: Int = 4,
    val maxOutputTokens: Int? = null,
    val maxHistoryTurns: Int = 16,
    val readTimeoutSeconds: Long = 90,
)

/**
 * Streaming OpenAI Responses API client for Blood Aura's spatial voice controller.
 *
 * - Sends conversation history + live workspace summary + all 24 Aura tools.
 * - Streams `response.output_text.delta` tokens immediately (so NeuTTS Mini 1 can
 *   begin speaking on the very first clause).
 * - Collects `function_call` items, executes them in parallel through
 *   [AuraToolExecutor] (backed by `AuraCommandBus`), feeds `function_call_output`
 *   items back, and runs multi-step spatial orchestration until the model answers.
 * - Automatically forces an OAuth token refresh once on HTTP 401.
 * - Supports [cancelCurrentRequest] for instant barge-in cancellation.
 */
class OpenAiSpatialClient(
    private val toolExecutor: AuraToolExecutor,
    private val credentialsProvider: suspend () -> OpenAiAuthSession?,
    private val refreshCredentialsProvider: (suspend () -> OpenAiAuthSession?)? = null,
    httpClient: OkHttpClient? = null,
    private val config: OpenAiSpatialConfig = OpenAiSpatialConfig(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val client by lazy { httpClient ?: defaultHttpClient() }

    constructor(
        auth: OpenAiSubscriptionAuth,
        toolExecutor: AuraToolExecutor,
        httpClient: OkHttpClient? = null,
        config: OpenAiSpatialConfig = OpenAiSpatialConfig(),
    ) : this(
        toolExecutor = toolExecutor,
        credentialsProvider = { auth.ensureValidSession() },
        refreshCredentialsProvider = { auth.ensureValidSession(forceRefresh = true) },
        httpClient = httpClient,
        config = config,
    )

    private val activeTurn = AtomicReference<Job?>(null)
    private val turnLock = Any()
    @Volatile private var cancelGeneration = 0L

    /** Cancels the in-flight HTTP stream immediately (voice barge-in). */
    fun cancelCurrentRequest() {
        val job = synchronized(turnLock) {
            cancelGeneration++
            activeTurn.getAndSet(null)
        }
        job?.cancel()
    }

    /**
     * Streams one user turn. Emits [OpenAiStreamEvent.TextDelta] as tokens arrive,
     * [OpenAiStreamEvent.ToolCallCompleted] as spatial tools finish, and a final
     * [OpenAiStreamEvent.ResponseCompleted] (or [OpenAiStreamEvent.Error]).
     */
    fun streamConversation(
        history: List<OpenAiConversationTurn>,
        userMessage: String,
        workspaceSummary: String? = null,
        language: String = "en",
    ): Flow<OpenAiStreamEvent> = channelFlow {
        val generation = cancelGeneration
        val turnJob = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val currentJob = currentCoroutineContext().job
            try {
                val initialSession = try {
                    credentialsProvider()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    send(OpenAiStreamEvent.Error("Could not load your OpenAI account. Sign in again in Voice Studio."))
                    return@launch
                }
                if (initialSession == null || !initialSession.hasCredentials) {
                    send(
                        OpenAiStreamEvent.Error(
                            "Not signed in to OpenAI. Connect a ChatGPT subscription or API key in Voice Studio.",
                        ),
                    )
                    return@launch
                }

                var session: OpenAiAuthSession = initialSession
                val inputItems = mutableListOf<JsonObject>()
                val trimmedHistory = if (config.maxHistoryTurns > 0) {
                    history.takeLast(config.maxHistoryTurns)
                } else {
                    emptyList()
                }
                trimmedHistory.forEach { turn ->
                    if (turn.content.isNotBlank()) {
                        inputItems.add(
                            if (turn.role.equals(OpenAiConversationTurn.ROLE_ASSISTANT, ignoreCase = true)) {
                                AuraToolDefinitions.assistantMessageItem(turn.content)
                            } else {
                                AuraToolDefinitions.userMessageItem(turn.content)
                            },
                        )
                    }
                }
                inputItems.add(AuraToolDefinitions.userMessageItem(userMessage))

                val allText = StringBuilder()
                val allOutcomes = mutableListOf<ToolCallOutcome>()
                var lastResponseId: String? = null
                val sessionId = UUID.randomUUID().toString()
                val maxRounds = config.maxToolRounds.coerceAtLeast(1)

                for (round in 0 until maxRounds) {
                    val model = config.model?.takeIf { it.isNotBlank() }
                        ?: OpenAiAuthConfig.defaultModel(session.mode)
                    val instructions = AuraToolDefinitions.systemPrompt(workspaceSummary, language)
                    val body = AuraToolDefinitions.buildRequestBody(
                        input = inputItems,
                        instructions = instructions,
                        model = model,
                        maxOutputTokens = config.maxOutputTokens,
                    )

                    val accumulator = ResponsesStreamAccumulator()
                    var retriedAuth = false
                    while (true) {
                        try {
                            streamRound(
                                session = session,
                                sessionId = sessionId,
                                body = body,
                                accumulator = accumulator,
                                emit = { event ->
                                    if (event is OpenAiStreamEvent.TextDelta) allText.append(event.delta)
                                    send(event)
                                },
                            )
                            break
                        } catch (c: CancellationException) {
                            throw c
                        } catch (e: OpenAiHttpException) {
                            if (e.code == 401 && !retriedAuth && session.isSubscription) {
                                retriedAuth = true
                                val refreshed = try {
                                    refreshCredentialsProvider?.invoke()
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (_: Exception) {
                                    send(OpenAiStreamEvent.Error("OpenAI session refresh failed. Sign in again in Voice Studio."))
                                    return@launch
                                }
                                if (refreshed != null &&
                                    refreshed.hasCredentials &&
                                    isSameAccount(session, refreshed)
                                ) {
                                    session = refreshed
                                    continue
                                }
                            }
                            val message = e.message ?: "OpenAI request failed (HTTP ${e.code})"
                            send(
                                OpenAiStreamEvent.Error(
                                    message = message,
                                    retryable = e.code == 429 || e.code >= 500,
                                    httpCode = e.code,
                                ),
                            )
                            return@launch
                        } catch (t: Throwable) {
                            send(OpenAiStreamEvent.Error(t.message ?: "OpenAI streaming failed"))
                            return@launch
                        }
                    }

                    accumulator.responseId?.let { lastResponseId = it }
                    accumulator.errorMessage?.let { error ->
                        send(OpenAiStreamEvent.Error(error))
                        return@launch
                    }

                    if (!accumulator.completed || accumulator.incomplete) {
                        send(OpenAiStreamEvent.Error("OpenAI did not finish the response. Please try again."))
                        return@launch
                    }

                    val toolCalls = accumulator.toolCalls()
                    if (toolCalls.isEmpty()) break

                    // Validate the entire round before dispatching any action. An invalid
                    // JSON fragment is not a request to run a command with defaults.
                    val arguments = toolCalls.map { call ->
                        val args = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrNull()
                        if (args == null || call.name.isBlank()) {
                            send(OpenAiStreamEvent.Error("OpenAI returned an invalid workspace command."))
                            return@launch
                        }
                        args
                    }
                    currentCoroutineContext().ensureActive()
                    toolCalls.forEach { call ->
                        inputItems.add(AuraToolDefinitions.functionCallItem(call.callId, call.name, call.argumentsJson))
                    }
                    val outcomes = coroutineScope {
                        toolCalls.mapIndexed { i, call -> async { executeToolCall(call, arguments[i]) } }.awaitAll()
                    }
                    outcomes.forEach { outcome ->
                        allOutcomes.add(outcome)
                        send(OpenAiStreamEvent.ToolCallCompleted(outcome))
                        inputItems.add(AuraToolDefinitions.functionCallOutputItem(outcome.callId, outcome.output))
                    }
                    if (round == maxRounds - 1) break
                }

                send(OpenAiStreamEvent.ResponseCompleted(lastResponseId, allText.toString(), allOutcomes))
            } finally {
                activeTurn.compareAndSet(currentJob, null)
            }
        }
        // A turn cancelled while it was being created must never overwrite a
        // newer job's cancellation handle or start its own network work.
        synchronized(turnLock) {
            if (cancelGeneration != generation) {
                turnJob.cancel()
                return@channelFlow
            }
            activeTurn.set(turnJob)
        }
        if (!turnJob.start()) activeTurn.compareAndSet(turnJob, null)
    }

    /** Convenience non-streaming collection of [streamConversation]. */
    suspend fun complete(
        history: List<OpenAiConversationTurn>,
        userMessage: String,
        workspaceSummary: String? = null,
        language: String = "en",
    ): OpenAiSpatialResult {
        val text = StringBuilder()
        val outcomes = mutableListOf<ToolCallOutcome>()
        var responseId: String? = null
        var error: String? = null
        streamConversation(history, userMessage, workspaceSummary, language).collect { event ->
            when (event) {
                is OpenAiStreamEvent.TextDelta -> text.append(event.delta)
                is OpenAiStreamEvent.ToolCallCompleted -> outcomes.add(event.outcome)
                is OpenAiStreamEvent.ResponseCompleted -> {
                    text.setLength(0)
                    text.append(event.text)
                    responseId = event.responseId
                }
                is OpenAiStreamEvent.Error -> error = event.message
                else -> Unit
            }
        }
        return OpenAiSpatialResult(text.toString(), outcomes, responseId, error)
    }

    private suspend fun executeToolCall(call: ToolCallRequest, args: JsonObject): ToolCallOutcome {
        currentCoroutineContext().ensureActive()
        return try {
            val result = toolExecutor.execute(call.name, args)
            currentCoroutineContext().ensureActive()
            ToolCallOutcome(call.callId, call.name, args, result.ok, result.output)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val output = buildJsonObject {
                put("ok", false)
                put("error", t.message ?: "Tool execution failed")
            }.toString()
            ToolCallOutcome(call.callId, call.name, args, false, output)
        }
    }

    private suspend fun streamRound(
        session: OpenAiAuthSession,
        sessionId: String,
        body: JsonObject,
        accumulator: ResponsesStreamAccumulator,
        emit: suspend (OpenAiStreamEvent) -> Unit,
    ) {
        val requestBuilder = Request.Builder()
            .url(responsesEndpoint(session))
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .header("User-Agent", OpenAiAuthConfig.USER_AGENT)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))

        when (session.mode) {
            OpenAiAuthMode.SUBSCRIPTION_OAUTH -> {
                val accessToken = session.accessToken
                if (accessToken.isNullOrBlank()) {
                    throw OpenAiHttpException(401, "OpenAI session is missing an access token. Sign in again.")
                }
                requestBuilder.header("Authorization", "Bearer $accessToken")
                requestBuilder.header("OpenAI-Beta", OpenAiAuthConfig.OPENAI_BETA_HEADER)
                requestBuilder.header("originator", OpenAiAuthConfig.SUBSCRIPTION_ORIGINATOR)
                requestBuilder.header("session_id", sessionId)
                session.accountId?.takeIf { it.isNotBlank() }?.let { accountId ->
                    requestBuilder.header("chatgpt-account-id", accountId)
                }
            }

            OpenAiAuthMode.API_KEY -> {
                val apiKey = session.apiKey
                if (apiKey.isNullOrBlank()) {
                    throw OpenAiHttpException(401, "OpenAI API key is missing. Add one in Voice Studio.")
                }
                requestBuilder.header("Authorization", "Bearer $apiKey")
            }
        }

        val call = client.newCall(requestBuilder.build())
        val activeResponse = AtomicReference<Response?>(null)
        // OkHttp may block waiting for the next byte. The awaiting coroutine can
        // still cancel this call when the collector leaves or the user interrupts.
        supervisorScope {
            val request = async(Dispatchers.IO) {
                val response = call.execute()
                activeResponse.set(response)
                try {
                    response.use {
                        if (call.isCanceled()) throw IOException("Canceled")
                        if (!response.isSuccessful) {
                            val errorBody = runCatching { response.peekBody(8_192).string() }.getOrDefault("")
                            val detail = parseApiErrorMessage(errorBody)
                            val message = when (response.code) {
                                401 -> "OpenAI rejected the session (401). ${detail ?: "Sign in again in Voice Studio."}"
                                403 -> "OpenAI denied access (403). ${detail ?: "Your ChatGPT plan may not include Codex access."}"
                                429 -> "OpenAI rate limit reached (429). ${detail ?: "Try again in a moment."}"
                                else -> "OpenAI request failed (HTTP ${response.code})${detail?.let { ": $it" } ?: ""}"
                            }
                            throw OpenAiHttpException(response.code, message)
                        }
                        val reader = response.body?.charStream() ?: throw IOException("OpenAI returned an empty response body")
                        val parser = SseFrameParser()
                        val buffer = CharArray(4096)
                        val events = mutableListOf<OpenAiStreamEvent>()
                        val accept: (SseFrame) -> Unit = { frame -> handleFrame(frame, accumulator, events::add) }
                        while (!accumulator.completed) {
                            currentCoroutineContext().ensureActive()
                            val count = reader.read(buffer)
                            if (count == -1) parser.finish(accept) else parser.feed(String(buffer, 0, count), accept)
                            // Backpressure matters here. Dropped deltas are missing words in speech.
                            for (event in events) emit(event)
                            events.clear()
                            if (count == -1) break
                        }
                    }
                } finally {
                    activeResponse.compareAndSet(response, null)
                }
            }
            try {
                request.await()
            } finally {
                if (!request.isCompleted) {
                    call.cancel()
                    runCatching { activeResponse.getAndSet(null)?.close() }
                }
            }
        }
    }

    private fun handleFrame(
        frame: SseFrame,
        accumulator: ResponsesStreamAccumulator,
        emit: (OpenAiStreamEvent) -> Unit,
    ) {
        val data = frame.data.trim()
        if (data.isEmpty() || accumulator.completed) return
        if (data == "[DONE]") throw IOException("OpenAI ended the stream before completing the response.")
        val payload = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull()
            ?: throw IOException("OpenAI returned an unreadable stream event.")
        accumulator.onEvent(frame.event, payload, emit)
    }

    private fun responsesEndpoint(session: OpenAiAuthSession): String {
        val override = session.apiBaseUrlOverride?.takeIf { it.isNotBlank() }
        if (override != null && session.mode == OpenAiAuthMode.API_KEY) {
            return "${override.trimEnd('/')}/responses"
        }
        return OpenAiAuthConfig.responsesEndpoint(session.mode)
    }

    /**
     * A 401 refresh may rotate the token for the same principal, but it must not
     * replay the user's in-flight conversation on a different account, mode, key
     * or endpoint that was selected while the request was pending.
     */
    private fun isSameAccount(original: OpenAiAuthSession, refreshed: OpenAiAuthSession): Boolean {
        if (original.mode != refreshed.mode) return false
        if (responsesEndpoint(original) != responsesEndpoint(refreshed)) return false
        return when (original.mode) {
            OpenAiAuthMode.SUBSCRIPTION_OAUTH -> {
                val originalAccountId = original.accountId?.takeIf { it.isNotBlank() }
                val refreshedAccountId = refreshed.accountId?.takeIf { it.isNotBlank() }
                if (originalAccountId != null) return originalAccountId == refreshedAccountId
                // With no account ID, only an unchanged, nonempty refresh
                // credential can establish continuity across an access-token rotation.
                refreshedAccountId == null && !original.refreshToken.isNullOrBlank() &&
                    original.refreshToken == refreshed.refreshToken
            }
            OpenAiAuthMode.API_KEY -> original.apiKey == refreshed.apiKey
        }
    }

    private fun parseApiErrorMessage(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("<")) return null
        val parsed = if (trimmed.startsWith("{")) {
            runCatching {
                val root = Json.parseToJsonElement(trimmed).jsonObject
                val error = root["error"]
                val fromErrorObj = runCatching {
                    error?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                val fromErrorString = runCatching { error?.jsonPrimitive?.contentOrNull }.getOrNull()
                fromErrorObj ?: fromErrorString
                    ?: root["message"]?.jsonPrimitive?.contentOrNull
                    ?: root["detail"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
        } else {
            null
        }
        return parsed?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("<") }?.take(240)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
