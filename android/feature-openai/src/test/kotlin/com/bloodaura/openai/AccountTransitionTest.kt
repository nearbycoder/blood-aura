package com.bloodaura.openai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Simulate slow token endpoint replies without opening a connection. */
class AccountTransitionTest {
    private val sent = CompletableDeferred<Unit>()
    private val respond = CountDownLatch(1)
    private val requests = AtomicInteger()
    private var status = 200
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        requests.incrementAndGet()
        sent.complete(Unit)
        check(respond.await(10, TimeUnit.SECONDS))
        Response.Builder()
            .request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
            .body("""{"access_token":"new-access","refresh_token":"new-refresh","expires_in":3600}""".toResponseBody())
            .build()
    }.build()
    private val store = InMemoryOpenAiTokenStore(
        OpenAiAuthSession(accessToken = "stale", refreshToken = "old-refresh", expiresAtEpochMs = 1L),
    )
    private val auth = OpenAiSubscriptionAuth(store, client)

    @Test fun lateRefreshCannotSignBackInAfterLogout() = runBlocking {
        val request = async { auth.ensureValidSession() }
        withTimeout(5_000) { sent.await() }
        auth.signOut()
        respond.countDown()
        assertNull(request.await())
        assertNull(store.load())
        assertEquals(OpenAiAuthState.SignedOut, auth.authState.value)
    }

    @Test fun lateRefreshRejectionCannotDeleteTheNextAccount() = runBlocking {
        status = 401
        val request = async { auth.refreshTokens() }
        withTimeout(5_000) { sent.await() }
        val next = auth.signInWithApiKey("sk-test")
        respond.countDown()
        assertFalse(request.await())
        assertEquals(next, store.load())
        assertEquals(OpenAiAuthState.SignedIn(next), auth.authState.value)
    }

    @Test fun signingOutDuringAnExchangeInvalidatesBothCallbackAndLogin() = runBlocking {
        val browser = CompletableDeferred<String>()
        val login = async {
            auth.login({ browser.complete(it) }, OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI)
        }
        val state = browser.await().toHttpUrl().queryParameter("state")
        val callback = async { auth.completeAuthorization(code = "test-code", state = state) }
        withTimeout(5_000) { sent.await() }
        auth.signOut()
        respond.countDown()
        assertEquals(OpenAiLoginResult.Cancelled, login.await())
        assertEquals(OpenAiLoginResult.Cancelled, callback.await())
        assertNull(store.load())
        assertEquals(OpenAiAuthState.SignedOut, auth.authState.value)
    }

    @Test fun concurrentRequestsShareASingleRefresh() = runBlocking {
        val pending = List(8) { async { auth.ensureValidSession() } }
        withTimeout(5_000) { sent.await() }
        respond.countDown()
        for (request in pending) assertEquals("new-access", request.await()?.accessToken)
        assertEquals(1, requests.get())
        assertTrue(auth.isSignedIn)
    }

    @Test fun successfulCallbackCommitsTheNewAccountAndCompletesTheLoginOnce() = runBlocking {
        val browser = CompletableDeferred<String>()
        val login = async {
            auth.login({ browser.complete(it) }, OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI)
        }
        val state = browser.await().toHttpUrl().queryParameter("state")
        respond.countDown()
        val result = auth.completeAuthorization(code = "test-code", state = state)
        assertTrue(result is OpenAiLoginResult.Success)
        assertEquals(result, login.await())
        assertEquals("new-access", store.load()?.accessToken)
        assertEquals("new-refresh", store.load()?.refreshToken)
        assertEquals(store.load(), auth.ensureValidSession())
        assertTrue(auth.completeAuthorization("test-code", state) is OpenAiLoginResult.Failure)
        assertEquals(1, requests.get())
    }

    @Test fun revokedRefreshSignsOutButATemporaryFailureKeepsTheSavedAccount() = runBlocking {
        status = 503
        respond.countDown()
        assertNull(auth.ensureValidSession())
        assertTrue(auth.authState.value is OpenAiAuthState.Error)
        assertEquals("old-refresh", store.load()?.refreshToken)
        status = 401
        assertNull(auth.ensureValidSession())
        assertEquals(OpenAiAuthState.SignedOut, auth.authState.value)
        assertNull(store.load())
        assertEquals(2, requests.get())
    }

    @Test fun failedBrowserLaunchAndCancellationLeaveNoPendingLogin() = runBlocking {
        auth.signOut()
        val result = auth.login({ error("no browser") }, OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI)
        assertTrue(result is OpenAiLoginResult.Failure)
        val browser = CompletableDeferred<String>()
        val login = async {
            auth.login({ browser.complete(it) }, OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI)
        }
        val state = browser.await().toHttpUrl().queryParameter("state")
        login.cancel()
        login.join()
        assertTrue(auth.completeAuthorization("test-code", state) is OpenAiLoginResult.Failure)
        assertEquals(OpenAiAuthState.SignedOut, auth.authState.value)
        assertEquals(0, requests.get())
    }

    @Test fun browserReturnsToLoopbackAndTheResultWaitsForTokenExchange() = runBlocking {
        val host = OpenAiAuthConfig.LOOPBACK_HOST
        val port = ServerSocket(0, 1, InetAddress.getByName(host)).use { it.localPort }
        val redirect = "http://$host:$port${OpenAiAuthConfig.LOOPBACK_CALLBACK_PATH}"
        val loopbackAuth = OpenAiSubscriptionAuth(store, client, loginTimeoutMs = 5_000, callbackPort = port)
        val browser = CompletableDeferred<String>()
        val login = async {
            loopbackAuth.login({ browser.complete(it) }, redirect)
        }
        val authorize = withTimeout(5_000) { browser.await() }.toHttpUrl()
        assertEquals(redirect, authorize.queryParameter("redirect_uri"))
        val target = redirect.toHttpUrl().newBuilder()
            .addQueryParameter("code", "test-code")
            .addQueryParameter("state", authorize.queryParameter("state"))
            .build()
        val callback = async(Dispatchers.IO) {
            val local = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).build()
            local.newCall(Request.Builder().url(target).build()).execute().use { response ->
                assertTrue(response.isSuccessful)
                assertEquals("no-store", response.header("Cache-Control"))
                assertTrue(response.body!!.string().contains("Finishing sign-in"))
            }
        }
        try {
            withTimeout(5_000) { callback.await(); sent.await() }
            assertFalse(login.isCompleted)
            assertTrue(loopbackAuth.authState.value is OpenAiAuthState.SigningIn)
        } finally {
            respond.countDown()
        }
        assertTrue(login.await() is OpenAiLoginResult.Success)
        assertEquals("new-access", store.load()?.accessToken)
        assertEquals(1, requests.get())
    }

    @Test fun cancellingALoopbackLoginPromptlyClearsPendingWork() = runBlocking {
        auth.signOut()
        val host = OpenAiAuthConfig.LOOPBACK_HOST
        val port = ServerSocket(0, 1, InetAddress.getByName(host)).use { it.localPort }
        val redirect = "http://$host:$port${OpenAiAuthConfig.LOOPBACK_CALLBACK_PATH}"
        val loopbackAuth = OpenAiSubscriptionAuth(store, client, loginTimeoutMs = 60_000, callbackPort = port)
        val browser = CompletableDeferred<String>()
        val login = async {
            loopbackAuth.login({ browser.complete(it) }, redirect)
        }
        val authorize = withTimeout(5_000) { browser.await() }.toHttpUrl()
        awaitBlockedLoopbackAccept()
        login.cancel()
        val completedPromptly = withTimeoutOrNull(2_000) { login.join(); true } == true
        if (!completedPromptly) loopbackAuth.cancelLogin()
        login.join()
        assertTrue("cancelled loopback login must not wait for the socket timeout", completedPromptly)
        assertEquals(OpenAiAuthState.SignedOut, loopbackAuth.authState.value)
        val late = loopbackAuth.completeAuthorization("test-code", authorize.queryParameter("state"))
        assertTrue(late is OpenAiLoginResult.Failure)
        assertTrue((late as OpenAiLoginResult.Failure).message.contains("No OpenAI login is in progress"))
        assertEquals(0, requests.get())
        ServerSocket().use { it.bind(InetSocketAddress(host, port)) }
    }

    @Test fun cancellingLoginClosesAnAcceptedButUnfinishedBrowserRequest() = runBlocking {
        val host = OpenAiAuthConfig.LOOPBACK_HOST
        val port = ServerSocket(0, 1, InetAddress.getByName(host)).use { it.localPort }
        val auth = OpenAiSubscriptionAuth(store, client, loginTimeoutMs = 60_000, callbackPort = port)
        val browser = CompletableDeferred<String>()
        val login = async {
            auth.login({ browser.complete(it) }, "http://$host:$port${OpenAiAuthConfig.LOOPBACK_CALLBACK_PATH}")
        }
        withTimeout(5_000) { browser.await() }
        Socket(host, port).use { peer ->
            // Leave the HTTP header open so the listener is blocked reading the
            // connection instead of waiting for another browser to connect.
            peer.getOutputStream().write("GET / HTTP/1.1\r\n".toByteArray())
            withTimeout(5_000) {
                while (Thread.getAllStackTraces().values.none { stack ->
                    stack.any { it.className == OpenAiSubscriptionAuth::class.java.name && it.methodName == "awaitLoopbackCallback" } &&
                        stack.any { it.className == "java.io.BufferedReader" && it.methodName == "readLine" }
                }) delay(5)
            }
            auth.cancelLogin()
            val result = withTimeoutOrNull(1_500) { login.await() }
            assertEquals(OpenAiLoginResult.Cancelled, result)
            assertEquals(0, requests.get())
        }
    }

    @Test fun deepLinkCompletionOfLoopbackLoginReleasesTheCallbackPort() = runBlocking {
        val host = OpenAiAuthConfig.LOOPBACK_HOST
        val port = ServerSocket(0, 1, InetAddress.getByName(host)).use { it.localPort }
        val redirect = "http://$host:$port${OpenAiAuthConfig.LOOPBACK_CALLBACK_PATH}"
        val loopbackAuth = OpenAiSubscriptionAuth(store, client, loginTimeoutMs = 60_000, callbackPort = port)
        val browser = CompletableDeferred<String>()
        val login = async {
            loopbackAuth.login({ browser.complete(it) }, redirect)
        }
        val authorize = withTimeout(5_000) { browser.await() }.toHttpUrl()
        respond.countDown()
        val result = loopbackAuth.completeAuthorization("test-code", authorize.queryParameter("state"))
        assertTrue(result is OpenAiLoginResult.Success)
        assertEquals("new-access", store.load()?.accessToken)
        assertEquals(OpenAiAuthState.SignedIn(store.load()!!), loopbackAuth.authState.value)
        // Closing a listener wakes accept(). The kernel can finish releasing
        // its port as that worker exits, so wait for the actual login to stop.
        val stopped = withTimeoutOrNull(2_000) { login.await() }
        if (stopped == null) loopbackAuth.cancelLogin()
        assertEquals(OpenAiLoginResult.Cancelled, stopped)
        ServerSocket().use { it.bind(InetSocketAddress(host, port)) }
        assertEquals(1, requests.get())
    }

    @Test fun expiredRotatedTokenFromConcurrentRefreshIsRefreshedAgain() = runBlocking {
        val firstSent = CompletableDeferred<Unit>()
        val releaseFirst = CountDownLatch(1)
        val calls = AtomicInteger()
        val usedRefreshTokens = CopyOnWriteArrayList<String>()
        val localClient = OkHttpClient.Builder().addInterceptor { chain ->
            usedRefreshTokens.add(formValue(chain.request(), "refresh_token").orEmpty())
            val body = when (calls.incrementAndGet()) {
                1 -> {
                    firstSent.complete(Unit)
                    check(releaseFirst.await(10, TimeUnit.SECONDS))
                    """{"access_token":"rotated-access","refresh_token":"rotated-refresh","expires_in":30}"""
                }
                else -> """{"access_token":"fresh-access","refresh_token":"fresh-refresh","expires_in":3600}"""
            }
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(body.toResponseBody())
                .build()
        }.build()
        val localStore = InMemoryOpenAiTokenStore(
            OpenAiAuthSession(accessToken = "stale", refreshToken = "old-refresh", expiresAtEpochMs = 1L),
        )
        val localAuth = OpenAiSubscriptionAuth(localStore, localClient)
        val first = async { localAuth.ensureValidSession() }
        try {
            withTimeout(5_000) { firstSent.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { localAuth.ensureValidSession() }
            releaseFirst.countDown()
            assertEquals("rotated-access", first.await()?.accessToken)
            assertEquals("fresh-access", withTimeout(5_000) { second.await() }?.accessToken)
        } finally {
            releaseFirst.countDown()
        }
        assertEquals(listOf("old-refresh", "rotated-refresh"), usedRefreshTokens.toList())
        assertEquals("fresh-refresh", localStore.load()?.refreshToken)
        assertEquals(OpenAiAuthState.SignedIn(localStore.load()!!), localAuth.authState.value)
        assertEquals(2, calls.get())
    }

    @Test fun replacingTheStoredSessionDuringRefreshDoesNotStickInRefreshing() = runBlocking {
        val request = async { auth.ensureValidSession() }
        withTimeout(5_000) { sent.await() }
        val replacement = OpenAiAuthSession(
            accessToken = "replacement-access",
            refreshToken = "replacement-refresh",
            expiresAtEpochMs = Long.MAX_VALUE,
        )
        store.save(replacement)
        respond.countDown()
        assertEquals(replacement, request.await())
        assertEquals(replacement, store.load())
        assertEquals(OpenAiAuthState.SignedIn(replacement), auth.authState.value)
    }

    private suspend fun awaitBlockedLoopbackAccept() {
        withTimeout(5_000) {
            while (Thread.getAllStackTraces().values.none { stack ->
                    stack.any { frame ->
                        frame.className == OpenAiSubscriptionAuth::class.java.name &&
                            frame.methodName.startsWith("awaitLoopback")
                    }
                }
            ) {
                delay(5)
            }
        }
    }

    private fun formValue(request: Request, name: String): String? {
        val form = request.body as? FormBody ?: return null
        for (index in 0 until form.size) {
            if (form.name(index) == name) return form.value(index)
        }
        return null
    }
}
