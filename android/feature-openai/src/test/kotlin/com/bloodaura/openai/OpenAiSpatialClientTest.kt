package com.bloodaura.openai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Simulates actual HTTP bodies. No credential, socket or live workspace is needed. */
class OpenAiSpatialClientTest {
    private val actions = AtomicInteger()
    private val tool = """data: {"type":"response.output_item.added","item":{"type":"function_call","id":"fc","call_id":"call","name":"recenter_space","arguments":"{}"}}""" + "\n\n"
    private val done = """data: {"type":"response.completed","response":{"id":"r"}}""" + "\n\n"
    private val delta = """data: {"type":"response.output_text.delta","delta":"go " }""" + "\n\n"

    private fun client(body: String, http: OkHttpClient.Builder = OkHttpClient.Builder()) = OpenAiSpatialClient(
        credentialsProvider = { OpenAiAuthSession(mode = OpenAiAuthMode.API_KEY, apiKey = "test") },
        toolExecutor = AuraToolExecutor { _, _ ->
            actions.incrementAndGet()
            ToolExecutionResult(true, "{}")
        },
        config = OpenAiSpatialConfig(maxToolRounds = 1),
        httpClient = http.addInterceptor { chain ->
            Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(Protocol.HTTP_1_1)
                .body(body.toResponseBody("text/event-stream".toMediaType()))
                .build()
        }.build(),
    )

    @Test fun droppingTheConnectionAfterAToolRequestCannotChangeTheWorkspace() = runBlocking {
        val result = client(tool).complete(emptyList(), "Recenter")
        assertEquals(0, actions.get())
        assertNotNull(result.error)
    }

    @Test fun incompleteOrMalformedCommandsAreNeverExecutedWithDefaults() = runBlocking {
        val incomplete = """data: {"type":"response.incomplete","response":{"id":"r"}}""" + "\n\n"
        val invalid = tool.replace("{}", "{")
        val second = invalid.replace("\"fc\"", "\"fc2\"").replace("\"call\"", "\"call2\"")
        for (body in listOf(tool + incomplete, invalid + done, tool.replace("{}", "") + done, tool + second + done)) {
            val result = client(body).complete(emptyList(), "Recenter")
            assertEquals(0, actions.get())
            assertNotNull(result.error)
        }
    }

    @Test fun aCompletedRequestWithCarriageReturnFramingRunsExactlyOnce() = runBlocking {
        val result = client((tool + done + tool).replace('\n', '\r')).complete(emptyList(), "Recenter")
        assertNull(result.error)
        assertEquals(1, actions.get())
        assertEquals("r", result.responseId)
    }

    @Test fun aSlowVoiceConsumerReceivesEveryDeltaAndCompletion() = runBlocking {
        val events = mutableListOf<OpenAiStreamEvent>()
        client(delta.repeat(128) + done).streamConversation(emptyList(), "Test").buffer(1).collect {
            events.add(it)
            delay(1)
        }
        assertEquals(128, events.filterIsInstance<OpenAiStreamEvent.TextDelta>().size)
        assertTrue(events.last() is OpenAiStreamEvent.ResponseCompleted)
    }

    @Test fun cancellingEitherTheCollectorOrTheTurnAbortsABlockedHttpRead() = runBlocking {
        for (cancelFromVoice in listOf(false, true)) {
            val reading = CompletableDeferred<Unit>()
            val cancelled = CountDownLatch(1)
            val http = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) = cancelled.countDown()
            }).addInterceptor { chain ->
                reading.complete(Unit)
                cancelled.await(5, TimeUnit.SECONDS)
                chain.proceed(chain.request())
            }
            val client = client(tool + done, http)
            val turn = launch { client.streamConversation(emptyList(), "Recenter").collect() }
            try {
                withTimeout(3_000) { reading.await() }
                if (cancelFromVoice) client.cancelCurrentRequest() else turn.cancel()
                withTimeout(2_000) { turn.join() }
                assertEquals(0L, cancelled.count)
                assertEquals(0, actions.get())
            } finally {
                cancelled.countDown()
                turn.cancel()
            }
        }
    }
}
