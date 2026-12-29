package com.bloodaura.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiSseTest {

    @Test
    fun parserDispatchesFramesAcrossArbitraryChunkBoundaries() {
        val frames = mutableListOf<SseFrame>()
        val parser = SseFrameParser()
        parser.feed("event: response.output_text.delta\r\ndata: {\"delta\":\"Hel", frames::add)
        assertTrue(frames.isEmpty())
        parser.feed("lo\"}\r\n\r\n: keep-alive\n\ndata: second\ndata: line\n\n", frames::add)
        assertEquals(2, frames.size)
        assertEquals("response.output_text.delta", frames[0].event)
        assertEquals("{\"delta\":\"Hello\"}", frames[0].data)
        assertNull(frames[1].event)
        assertEquals("second\nline", frames[1].data)
    }

    @Test
    fun parserFlushesTrailingDataWithoutBlankLine() {
        val frames = mutableListOf<SseFrame>()
        val parser = SseFrameParser()
        parser.feedLine("event: response.completed", frames::add)
        parser.feedLine("data: {\"type\":\"response.completed\"}", frames::add)
        assertTrue(frames.isEmpty())
        parser.finish(frames::add)
        assertEquals(1, frames.size)
        assertEquals("response.completed", frames[0].event)
    }

    @Test
    fun parserHandlesLoneCrLineEndingsAndCrLfAcrossChunks() {
        val frames = mutableListOf<SseFrame>()
        val parser = SseFrameParser()
        parser.feed("event: response.output_text.delta\rdata: one\r", frames::add)
        assertTrue(frames.isEmpty())
        parser.feed("\rdata: tw", frames::add)
        assertEquals(1, frames.size)
        assertEquals("one", frames[0].data)

        parser.feed("o\r\rdata: three\r", frames::add)
        assertEquals(2, frames.size)
        assertEquals("two", frames[1].data)

        // The CR at the end of "three" and the LF here are a split CRLF line ending.
        parser.feed("\n\r\n", frames::add)
        assertEquals(3, frames.size)
        assertEquals("three", frames[2].data)
    }

    private fun event(json: String): Pair<String, kotlinx.serialization.json.JsonObject> {
        val obj = Json.parseToJsonElement(json).jsonObject
        return (obj["type"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content } ?: "message") to obj
    }

    @Test
    fun accumulatorStreamsTextAndCollectsToolCalls() {
        val acc = ResponsesStreamAccumulator()
        val emitted = mutableListOf<OpenAiStreamEvent>()

        fun feed(json: String) {
            val (name, obj) = event(json)
            acc.onEvent(name, obj) { emitted += it }
        }

        feed("""{"type":"response.created","response":{"id":"resp_1"}}""")
        feed("""{"type":"response.reasoning_summary_text.delta","delta":"hidden chain of thought"}""")
        feed("""{"type":"response.output_text.delta","delta":"Opening "}""")
        feed("""{"type":"response.output_text.delta","delta":"YouTube."}""")
        feed("""{"type":"response.output_item.added","output_index":1,"item":{"id":"fc_1","type":"function_call","call_id":"call_yt","name":"open_app","arguments":""}}""")
        feed("""{"type":"response.function_call_arguments.delta","item_id":"fc_1","delta":"{\"target\":\"com.google."}""")
        feed("""{"type":"response.function_call_arguments.done","item_id":"fc_1","arguments":"{\"target\":\"com.google.android.youtube\",\"slot\":\"left\"}"}""")
        feed("""{"type":"response.output_item.done","item":{"id":"fc_1","type":"function_call","call_id":"call_yt","name":"open_app","arguments":"{\"target\":\"com.google.android.youtube\",\"slot\":\"left\"}"}}""")
        feed("""{"type":"response.completed","response":{"id":"resp_1"}}""")

        val textDeltas = emitted.filterIsInstance<OpenAiStreamEvent.TextDelta>()
        assertEquals(listOf("Opening ", "YouTube."), textDeltas.map { it.delta })
        assertEquals("Opening YouTube.", acc.accumulatedText)
        assertEquals("resp_1", acc.responseId)
        assertTrue(acc.completed)
        assertNull(acc.errorMessage)

        val calls = acc.toolCalls()
        assertEquals(1, calls.size)
        assertEquals("call_yt", calls[0].callId)
        assertEquals("open_app", calls[0].name)
        assertEquals("{\"target\":\"com.google.android.youtube\",\"slot\":\"left\"}", calls[0].argumentsJson)
        assertTrue(emitted.any { it is OpenAiStreamEvent.ToolCallStarted && it.callId == "call_yt" && it.name == "open_app" })
    }

    @Test
    fun accumulatorHandlesParallelToolCallsAndErrors() {
        val acc = ResponsesStreamAccumulator()
        val emitted = mutableListOf<OpenAiStreamEvent>()
        fun feed(json: String) {
            val (name, obj) = event(json)
            acc.onEvent(name, obj) { emitted += it }
        }
        feed("""{"type":"response.output_item.added","item":{"id":"fc_a","type":"function_call","call_id":"call_a","name":"switch_mode","arguments":""}}""")
        feed("""{"type":"response.function_call_arguments.delta","item_id":"fc_a","delta":"{\"mode\":\"imax_cinema\"}"}""")
        feed("""{"type":"response.output_item.added","item":{"id":"fc_b","type":"function_call","call_id":"call_b","name":"set_refresh_rate","arguments":""}}""")
        feed("""{"type":"response.function_call_arguments.delta","item_id":"fc_b","delta":"{\"hz\":90}"}""")
        val calls = acc.toolCalls()
        assertEquals(2, calls.size)
        assertEquals("switch_mode", calls[0].name)
        assertEquals("set_refresh_rate", calls[1].name)
        assertEquals("{\"hz\":90}", calls[1].argumentsJson)

        val errAcc = ResponsesStreamAccumulator()
        errAcc.onEvent("error", Json.parseToJsonElement("""{"type":"error","message":"rate limited"}""").jsonObject)
        assertEquals("rate limited", errAcc.errorMessage)

        val failedAcc = ResponsesStreamAccumulator()
        failedAcc.onEvent(
            "response.failed",
            Json.parseToJsonElement("""{"type":"response.failed","response":{"id":"resp_x","error":{"message":"model overloaded"}}}""").jsonObject,
        )
        assertEquals("model overloaded", failedAcc.errorMessage)
        assertNotNull(failedAcc.responseId)
    }

    @Test
    fun accumulatorIgnoresReplayedSequenceNumbersAndEventsAfterTerminal() {
        val acc = ResponsesStreamAccumulator()
        val emitted = mutableListOf<OpenAiStreamEvent>()
        fun feed(json: String) {
            val (name, obj) = event(json)
            acc.onEvent(name, obj) { emitted += it }
        }

        feed("""{"type":"response.output_text.delta","sequence_number":1,"delta":"Hi"}""")
        feed("""{"type":"response.output_text.delta","sequence_number":1,"delta":"Hi"}""")
        feed("""{"type":"response.output_item.added","sequence_number":2,"item":{"id":"fc_1","type":"function_call","call_id":"call_1","name":"open_app","arguments":""}}""")
        feed("""{"type":"response.function_call_arguments.delta","sequence_number":3,"item_id":"fc_1","delta":"{\"target\":\"YouTube\"}"}""")
        feed("""{"type":"response.function_call_arguments.delta","sequence_number":3,"item_id":"fc_1","delta":"{\"target\":\"YouTube\"}"}""")
        feed("""{"type":"response.completed","sequence_number":4,"response":{"id":"resp_1"}}""")

        // Late/replayed events after a terminal response event must not add output or tool calls.
        feed("""{"type":"response.output_text.delta","sequence_number":5,"delta":"Hi"}""")
        feed("""{"type":"response.output_item.added","sequence_number":6,"item":{"id":"fc_2","type":"function_call","call_id":"call_2","name":"switch_mode","arguments":""}}""")
        feed("""{"type":"response.function_call_arguments.delta","sequence_number":7,"item_id":"fc_2","delta":"{\"mode\":\"imax_cinema\"}"}""")

        assertEquals("Hi", acc.accumulatedText)
        assertEquals(listOf("Hi"), emitted.filterIsInstance<OpenAiStreamEvent.TextDelta>().map { it.delta })
        val calls = acc.toolCalls()
        assertEquals(1, calls.size)
        assertEquals("call_1", calls[0].callId)
        assertEquals("""{"target":"YouTube"}""", calls[0].argumentsJson)
        assertEquals(1, emitted.count { it is OpenAiStreamEvent.ToolCallStarted })
        assertTrue(acc.completed)
    }

    @Test
    fun accumulatorTreatsErrorEventAsTerminal() {
        val acc = ResponsesStreamAccumulator()
        acc.onEvent("error", Json.parseToJsonElement("""{"type":"error","sequence_number":1,"message":"rate limited"}""").jsonObject)
        acc.onEvent("response.output_text.delta", Json.parseToJsonElement("""{"type":"response.output_text.delta","sequence_number":2,"delta":"late"}""").jsonObject)

        assertEquals("rate limited", acc.errorMessage)
        assertEquals("", acc.accumulatedText)
        assertTrue(acc.toolCalls().isEmpty())
        assertTrue(acc.completed)
    }

    @Test
    fun accumulatorResolvesRepeatedItemsAndRenamedCallIdsWithoutDuplicatingCalls() {
        val acc = ResponsesStreamAccumulator()
        val emitted = mutableListOf<OpenAiStreamEvent>()
        fun feed(json: String) {
            val (name, obj) = event(json)
            acc.onEvent(name, obj) { emitted += it }
        }

        feed("""{"type":"response.output_item.added","item":{"id":"fc_1","type":"function_call","name":"open_app","arguments":""}}""")
        feed("""{"type":"response.output_item.done","item":{"id":"fc_1","type":"function_call","call_id":"call_yt","name":"open_app","arguments":""}}""")
        feed("""{"type":"response.function_call_arguments.delta","call_id":"call_yt","delta":"{\"target\":\"YouTube\"}"}""")
        feed("""{"type":"response.output_item.added","item":{"id":"fc_1","type":"function_call","call_id":"call_yt","name":"open_app","arguments":""}}""")
        feed("""{"type":"response.output_item.done","item":{"id":"fc_1","type":"function_call","call_id":"call_yt","name":"open_app","arguments":""}}""")

        val calls = acc.toolCalls()
        assertEquals(1, calls.size)
        assertEquals("call_yt", calls[0].callId)
        assertEquals("open_app", calls[0].name)
        assertEquals("""{"target":"YouTube"}""", calls[0].argumentsJson)
        assertEquals(1, emitted.count { it is OpenAiStreamEvent.ToolCallStarted })
    }
}
