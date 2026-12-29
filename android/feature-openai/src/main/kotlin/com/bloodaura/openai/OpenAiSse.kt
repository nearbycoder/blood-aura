package com.bloodaura.openai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One Server-Sent Events frame. */
data class SseFrame(
    val event: String?,
    val data: String,
    val id: String? = null,
)

/**
 * Incremental SSE parser implementing the WHATWG event-stream framing rules:
 * `event:`, `data:` (multi-line joined with `\n`), `id:`, `retry:`, comments
 * starting with `:`, and blank-line dispatch. Handles arbitrary network chunk
 * boundaries and CR/CRLF/LF line endings.
 */
class SseFrameParser {
    private val data = StringBuilder()
    private var eventName: String? = null
    private var lastEventId: String? = null
    private var hasData = false
    private val lineBuffer = StringBuilder()
    private var skipNextLf = false

    /** Feeds a single line (without trailing newline). */
    fun feedLine(rawLine: String, onFrame: (SseFrame) -> Unit) {
        skipNextLf = false
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) {
            dispatch(onFrame)
            return
        }
        if (line.startsWith(":")) return
        val colon = line.indexOf(':')
        val field = if (colon >= 0) line.substring(0, colon) else line
        var value = if (colon >= 0) line.substring(colon + 1) else ""
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> eventName = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
            "id" -> if (!value.contains('\u0000')) lastEventId = value
            "retry" -> Unit
            else -> Unit
        }
    }

    /** Feeds an arbitrary raw text chunk; dispatches complete frames immediately. */
    fun feed(chunk: String, onFrame: (SseFrame) -> Unit) {
        for (ch in chunk) {
            when (ch) {
                '\r' -> {
                    val line = lineBuffer.toString()
                    lineBuffer.setLength(0)
                    feedLine(line, onFrame)
                    skipNextLf = true
                }
                '\n' -> {
                    if (skipNextLf) {
                        skipNextLf = false
                    } else {
                        val line = lineBuffer.toString()
                        lineBuffer.setLength(0)
                        feedLine(line, onFrame)
                    }
                }
                else -> {
                    skipNextLf = false
                    lineBuffer.append(ch)
                }
            }
        }
    }

    /** Flushes a trailing line/frame at end of stream. */
    fun finish(onFrame: (SseFrame) -> Unit) {
        if (lineBuffer.isNotEmpty()) {
            val line = lineBuffer.toString()
            lineBuffer.setLength(0)
            feedLine(line, onFrame)
        }
        dispatch(onFrame)
    }

    private fun dispatch(onFrame: (SseFrame) -> Unit) {
        if (!hasData) {
            eventName = null
            return
        }
        val frame = SseFrame(event = eventName, data = data.toString(), id = lastEventId)
        data.setLength(0)
        hasData = false
        eventName = null
        onFrame(frame)
    }
}

/**
 * Reduces OpenAI Responses API SSE events into text deltas, function calls, and
 * completion state. Reasoning summary events are deliberately ignored so only
 * user-facing `output_text` reaches NeuTTS Mini 1.
 */
class ResponsesStreamAccumulator {

    private data class PendingCall(
        var callId: String,
        var itemId: String?,
        var name: String,
        val args: StringBuilder,
        var startedEmitted: Boolean = false,
    )

    private val calls = LinkedHashMap<String, PendingCall>()
    private val itemToCallKey = mutableMapOf<String, String>()
    private val callIdToCallKey = mutableMapOf<String, String>()
    private val seenSequenceNumbers = mutableSetOf<Long>()
    private val text = StringBuilder()

    var responseId: String? = null
        private set
    var errorMessage: String? = null
        private set
    var completed: Boolean = false
        private set
    var incomplete: Boolean = false
        private set

    val accumulatedText: String get() = text.toString()

    fun onEvent(eventName: String?, payload: JsonObject, emit: (OpenAiStreamEvent) -> Unit = {}) {
        if (completed) return
        payload.long("sequence_number")?.let { sequence ->
            if (!seenSequenceNumbers.add(sequence)) return
        }
        val type = payload["type"]?.jsonPrimitive?.contentOrNull ?: eventName ?: return
        when (type) {
            "response.output_text.delta" -> {
                val delta = payload["delta"]?.jsonPrimitive?.contentOrNull ?: return
                if (delta.isNotEmpty()) {
                    text.append(delta)
                    emit(OpenAiStreamEvent.TextDelta(delta))
                }
            }

            "response.output_item.added" -> {
                val item = payload["item"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return
                if (item.string("type") == "function_call") {
                    handleFunctionCallItem(item, initial = true, emit = emit)
                }
            }

            "response.function_call_arguments.delta" -> {
                val delta = payload["delta"]?.jsonPrimitive?.contentOrNull ?: return
                val call = findCall(payload) ?: return
                call.args.append(delta)
            }

            "response.function_call_arguments.done" -> {
                val args = payload["arguments"]?.jsonPrimitive?.contentOrNull
                val call = findCall(payload) ?: return
                if (args != null) {
                    call.args.setLength(0)
                    call.args.append(args)
                }
            }

            "response.output_item.done" -> {
                val item = payload["item"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return
                if (item.string("type") == "function_call") {
                    handleFunctionCallItem(item, initial = false, emit = emit)
                }
            }

            "response.completed" -> {
                val response = payload["response"]?.let { runCatching { it.jsonObject }.getOrNull() }
                response?.string("id")?.let { responseId = it }
                completed = true
            }

            "response.incomplete" -> {
                val response = payload["response"]?.let { runCatching { it.jsonObject }.getOrNull() }
                response?.string("id")?.let { responseId = it }
                incomplete = true
                completed = true
            }

            "response.failed" -> {
                val response = payload["response"]?.let { runCatching { it.jsonObject }.getOrNull() }
                response?.string("id")?.let { responseId = it }
                val error = response?.get("error")?.let { runCatching { it.jsonObject }.getOrNull() }
                errorMessage = error?.string("message") ?: response?.string("message") ?: "OpenAI response failed"
                completed = true
            }

            "error", "response.error" -> {
                val message = payload.string("message")
                    ?: payload["error"]?.let { err ->
                        runCatching { err.jsonObject.string("message") }.getOrNull()
                            ?: runCatching { err.jsonPrimitive.contentOrNull }.getOrNull()
                    }
                    ?: "OpenAI stream error"
                errorMessage = message
                completed = true
            }

            // "response.output_text.done", "response.content_part.*", "response.created",
            // "response.in_progress", reasoning summaries and keep-alives need no action.
            else -> Unit
        }
    }

    fun toolCalls(): List<ToolCallRequest> =
        calls.values.mapIndexed { index, call ->
            val args = call.args.toString().trim()
            ToolCallRequest(
                callId = call.callId.ifBlank { "call_$index" },
                name = call.name,
                argumentsJson = args,
            )
        }

    private fun findCall(payload: JsonObject): PendingCall? {
        val itemId = payload.string("item_id")
        val callId = payload.string("call_id")
        itemId?.let { itemToCallKey[it] }?.let { key -> calls[key]?.let { return it } }
        callId?.let { callIdToCallKey[it] }?.let { key -> calls[key]?.let { return it } }
        itemId?.let { calls[it]?.let { return it } }
        callId?.let { calls[it]?.let { return it } }
        return null
    }

    private fun handleFunctionCallItem(item: JsonObject, initial: Boolean, emit: (OpenAiStreamEvent) -> Unit) {
        val itemId = item.string("id")
        val rawCallId = item.string("call_id")
        val args = item.string("arguments")
        val name = item.string("name") ?: ""
        val existingKey = itemId?.let { itemToCallKey[it] }
            ?: rawCallId?.let { callIdToCallKey[it] }
            ?: itemId?.takeIf { calls.containsKey(it) }
            ?: rawCallId?.takeIf { calls.containsKey(it) }
        val existing = existingKey?.let { calls[it] }
        if (existing == null) {
            val callId = rawCallId ?: itemId ?: return
            val key = itemId ?: callId
            val call = PendingCall(callId = callId, itemId = itemId, name = name, args = StringBuilder())
            if (!args.isNullOrBlank()) call.args.append(args)
            calls[key] = call
            if (itemId != null) itemToCallKey[itemId] = key
            callIdToCallKey[callId] = key
            if (initial) {
                emit(OpenAiStreamEvent.ToolCallStarted(callId, name))
                call.startedEmitted = true
            }
        } else {
            val key = existingKey!!
            if (!rawCallId.isNullOrBlank()) {
                existing.callId = rawCallId
                callIdToCallKey[rawCallId] = key
            }
            if (itemId != null) {
                existing.itemId = itemId
                itemToCallKey[itemId] = key
            }
            if (name.isNotBlank()) existing.name = name
            if (!args.isNullOrBlank()) {
                existing.args.setLength(0)
                existing.args.append(args)
            }
            if (initial && !existing.startedEmitted) {
                emit(OpenAiStreamEvent.ToolCallStarted(existing.callId, existing.name))
                existing.startedEmitted = true
            }
        }
    }

    private fun JsonObject.string(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.long(key: String): Long? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull() }.getOrNull()
}
