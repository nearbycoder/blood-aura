package com.bloodaura.openai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Synthetic HTTP fixtures for response, account-boundary and cancellation handling. */
class OpenAiSpatialClientHardeningTest {
    private val done = """data: {"type":"response.completed","response":{"id":"r"}}""" + "\n\n"
    private val delta = """data: {"type":"response.output_text.delta","delta":"hi"}""" + "\n\n"

    private fun client(
        credentials: suspend () -> OpenAiAuthSession?,
        refresh: (suspend () -> OpenAiAuthSession?)? = null,
        http: OkHttpClient,
        onTool: () -> Unit = {},
    ) = OpenAiSpatialClient(
        toolExecutor = AuraToolExecutor { _, _ ->
            onTool()
            ToolExecutionResult(true, "{}")
        },
        credentialsProvider = credentials,
        refreshCredentialsProvider = refresh,
        config = OpenAiSpatialConfig(maxToolRounds = 1),
        httpClient = http,
    )

    @Test
    fun crossAccount401RefreshDoesNotReplayTheTurnOrLeakCredentials() = runBlocking {
        val subscriptionA = OpenAiAuthSession(
            mode = OpenAiAuthMode.SUBSCRIPTION_OAUTH,
            accessToken = "token-a",
            refreshToken = "refresh-a",
            accountId = "acct-a",
        )
        val subscriptionB = subscriptionA.copy(
            accessToken = "token-b",
            refreshToken = "refresh-b",
            accountId = "acct-b",
        )
        val apiKeyA = OpenAiAuthSession(mode = OpenAiAuthMode.API_KEY, apiKey = "sk-a")
        val apiKeyB = OpenAiAuthSession(mode = OpenAiAuthMode.API_KEY, apiKey = "sk-b")

        for ((initial, refreshed) in listOf(
            subscriptionA to subscriptionB,
            subscriptionA.copy(accountId = null) to subscriptionB,
            subscriptionA.copy(accountId = null) to subscriptionB.copy(accountId = null),
            subscriptionA to subscriptionB.copy(accountId = null),
            apiKeyA to apiKeyA.copy(apiBaseUrlOverride = "https://other.example/v1"),
            subscriptionA to apiKeyB,
            apiKeyA to apiKeyB,
            apiKeyA to subscriptionB,
        )) {
            val requests = CopyOnWriteArrayList<Request>()
            val actions = AtomicInteger()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                requests += chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("""{"error":{"message":"expired"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()
            val result = client(
                credentials = { initial },
                refresh = { refreshed },
                http = http,
                onTool = { actions.incrementAndGet() },
            ).complete(emptyList(), "Recenter")

            assertNotNull(result.error)
            assertEquals("Cross-account refresh must not issue a replay", 1, requests.size)
            assertEquals("Bearer " + (initial.apiKey ?: initial.accessToken), requests.single().header("Authorization"))
            assertEquals(0, actions.get())
        }
    }

    @Test
    fun sameAccount401RefreshRetriesOnceWithRotatedToken() = runBlocking {
        val initial = OpenAiAuthSession(
            mode = OpenAiAuthMode.SUBSCRIPTION_OAUTH,
            accessToken = "stale",
            refreshToken = "refresh-a",
            accountId = "acct-a",
        )
        val refreshed = initial.copy(accessToken = "fresh", refreshToken = "refresh-b")
        val requests = AtomicInteger()
        val authorizations = CopyOnWriteArrayList<String>()
        val accountHeaders = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            authorizations += request.header("Authorization").orEmpty()
            accountHeaders += request.header("chatgpt-account-id").orEmpty()
            val attempt = requests.incrementAndGet()
            val response = if (attempt == 1) {
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(401).message("Unauthorized")
                    .body("""{"error":{"message":"rotated"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body((delta + done).toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            response
        }.build()
        var refreshes = 0
        val result = client(
            credentials = { initial },
            refresh = {
                refreshes++
                refreshed
            },
            http = http,
        ).complete(emptyList(), "Hello")

        assertNull(result.error)
        assertEquals("hi", result.text)
        assertEquals(2, requests.get())
        assertEquals(1, refreshes)
        assertEquals(listOf("Bearer stale", "Bearer fresh"), authorizations)
        assertEquals(listOf("acct-a", "acct-a"), accountHeaders)
    }

    @Test
    fun throwingCredentialProvidersBecomeErrorEvents() = runBlocking {
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body(done.toResponseBody("text/event-stream".toMediaType()))
                .build()
        }.build()

        val loadFailure = client(
            credentials = { throw IllegalStateException("vault unavailable") },
            http = http,
        ).complete(emptyList(), "Hello")
        assertNotNull(loadFailure.error)
        assertFalse(loadFailure.error!!.contains("vault unavailable"))
        assertEquals(0, requests.get())

        val refreshFailure = client(
            credentials = { OpenAiAuthSession(accessToken = "expired", refreshToken = "test-refresh") },
            refresh = { throw IllegalStateException("refresh exploded") },
            http = OkHttpClient.Builder().addInterceptor { chain ->
                requests.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(401).message("Unauthorized")
                    .body("""{"error":{"message":"expired"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
        ).complete(emptyList(), "Hello")
        assertNotNull(refreshFailure.error)
        assertFalse(refreshFailure.error!!.contains("refresh exploded"))
        assertEquals(1, requests.get())
    }

    @Test
    fun cancellingAVoiceTurnClosesAResponseBodyBlockedMidRead() = runBlocking {
        val body = BlockingResponseBody()
        val actions = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body(body)
                .build()
        }.build()
        val client = client(
            credentials = { OpenAiAuthSession(mode = OpenAiAuthMode.API_KEY, apiKey = "sk-test") },
            http = http,
            onTool = { actions.incrementAndGet() },
        )
        val turn = launch { client.streamConversation(emptyList(), "Hello").collect() }
        try {
            withTimeout(3_000) { body.readStarted.await() }
            client.cancelCurrentRequest()
            withTimeout(2_000) { turn.join() }
            assertTrue("Blocked response body must be closed on cancellation", body.closeCount.get() >= 1)
            assertEquals(0, actions.get())
        } finally {
            body.close()
            turn.cancel()
        }
    }

    @Test
    fun htmlErrorBodiesAreNotExposedAsStreamErrors() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(502).message("Bad Gateway")
                .body("<html><body>gateway failed</body></html>".toResponseBody("text/html".toMediaType()))
                .build()
        }.build()
        val client = client(
            credentials = { OpenAiAuthSession(mode = OpenAiAuthMode.API_KEY, apiKey = "sk-test") },
            http = http,
        )
        val events = mutableListOf<OpenAiStreamEvent>()
        client.streamConversation(emptyList(), "Hello").collect { events += it }
        val error = events.filterIsInstance<OpenAiStreamEvent.Error>().single()
        assertEquals("OpenAI request failed (HTTP 502)", error.message)
        assertFalse(error.message.contains("<html"))
        assertTrue(error.retryable)
        assertEquals(502, error.httpCode)
    }
}

private class BlockingResponseBody : ResponseBody() {
    private val closed = AtomicBoolean(false)
    val readStarted = CompletableDeferred<Unit>()
    val closeCount = AtomicInteger()

    private val raw = object : Source {
        override fun read(sink: Buffer, byteCount: Long): Long {
            readStarted.complete(Unit)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!closed.get() && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(2)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("interrupted", e)
                }
            }
            throw IOException("closed")
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {
            if (closed.compareAndSet(false, true)) closeCount.incrementAndGet()
        }
    }

    override fun contentType() = "text/event-stream".toMediaType()

    override fun contentLength(): Long = -1L

    override fun source(): BufferedSource = raw.buffer()
}
