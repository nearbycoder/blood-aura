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
}
