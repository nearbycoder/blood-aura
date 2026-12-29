package com.bloodaura.openai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

sealed interface OpenAiLoginResult {
    data class Success(val session: OpenAiAuthSession) : OpenAiLoginResult
    data object Cancelled : OpenAiLoginResult
    data class Failure(val message: String, val cause: Throwable? = null) : OpenAiLoginResult
}

sealed interface OpenAiAuthState {
    data object Restoring : OpenAiAuthState
    data object SignedOut : OpenAiAuthState
    data class SigningIn(val authorizeUrl: String) : OpenAiAuthState
    data class SignedIn(val session: OpenAiAuthSession) : OpenAiAuthState
    data class Refreshing(val accountId: String?) : OpenAiAuthState
    data class Error(val message: String) : OpenAiAuthState
}

/**
 * OpenAI Subscription OAuth 2.0 PKCE login (`openid profile email offline_access`)
 * plus optional bring-your-own API key mode.
 *
 * Flow:
 *   1. Generate PKCE verifier/challenge (S256) + CSRF state.
 *   2. Launch `https://auth.openai.com/oauth/authorize` in a Custom Tab.
 *   3. Receive `code` on the temporary localhost server (`127.0.0.1:1455`)
 *      or via the `bloodaura://auth/callback` deep link ([completeWithRedirectUri]).
 *   4. Exchange code + verifier at `https://auth.openai.com/oauth/token`.
 *   5. Read `chatgpt_account_id` from JWT claims, persist encrypted tokens.
 *   6. Silently refresh access tokens before expiry via refresh_token grant.
 */
class OpenAiSubscriptionAuth(
    private val tokenStore: OpenAiTokenStore,
    httpClient: OkHttpClient? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val loginTimeoutMs: Long = 180_000L,
    private val callbackPort: Int = OpenAiAuthConfig.LOOPBACK_PORT,
    restoreScope: CoroutineScope? = null,
) {
    private val client by lazy { httpClient ?: defaultHttpClient() }
    private val _authState = MutableStateFlow(
        if (restoreScope == null) initialState() else OpenAiAuthState.Restoring,
    )
    val authState: StateFlow<OpenAiAuthState> = _authState.asStateFlow()

    // Never hold the monitor across a network request. A response may commit only to the login
    // attempt or account that started it, even after a timeout or a sign-out.
    private val lock = Any()
    private val refreshGate = Mutex()
    private var accountRevision = 0L
    private var pendingLogin: PendingLogin? = null
    private var pendingDeferred: CompletableDeferred<OpenAiLoginResult>? = null
    private val activeServer = AtomicReference<LoopbackListener?>(null)

    init {
        // Opening encrypted preferences can require Keystore IPC. Never hold
        // the account lock during that read. A newer login or sign-out wins.
        restoreScope?.launch(Dispatchers.IO) {
            val restored = initialState()
            ensureActive()
            _authState.compareAndSet(OpenAiAuthState.Restoring, restored)
        }
    }

    val isSignedIn: Boolean
        get() = currentSession() != null

    fun currentSession(): OpenAiAuthSession? = (initialState() as? OpenAiAuthState.SignedIn)?.session

    // A transient Keystore read failure is different from an empty store.
    // Preserve the account for a retry and keep private diagnostics out of the UI.
    private fun initialState(): OpenAiAuthState = try {
        tokenStore.load()?.takeIf { it.hasCredentials }?.let { OpenAiAuthState.SignedIn(it) } ?: OpenAiAuthState.SignedOut
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        OpenAiAuthState.Error("Couldn’t read the saved account. You can still use local shortcuts.")
    }

    private inline fun readForRequest(onError: () -> Nothing): OpenAiAuthSession? {
        val account = initialState()
        if (account is OpenAiAuthState.Error) {
            _authState.value = account
            onError()
        }
        return (account as? OpenAiAuthState.SignedIn)?.session
    }

    // ------------------------------ login ------------------------------

    /**
     * Runs the full PKCE flow. [launchBrowser] must open the authorize URL (see
     * [openInCustomTab]); the suspend call resolves after callback + token exchange.
     */
    suspend fun login(
        launchBrowser: (String) -> Unit,
        redirectUri: String = OpenAiAuthConfig.LOOPBACK_REDIRECT_URI,
    ): OpenAiLoginResult {
        val pkce = PkceHelper.generate()
        val pending = PendingLogin(pkce, redirectUri, clock())
        val authorizeUrl = OpenAiAuthConfig.authorizeUrl(pkce.codeChallenge, pkce.state, redirectUri)
        synchronized(lock) {
            cancelPendingLogin()
            accountRevision++
            pendingLogin = pending
            _authState.value = OpenAiAuthState.SigningIn(authorizeUrl)
        }
        return if (redirectUri.startsWith("http://${OpenAiAuthConfig.LOOPBACK_HOST}")) {
            loginViaLoopback(pending, authorizeUrl, launchBrowser)
        } else {
            loginViaCustomScheme(pending, authorizeUrl, launchBrowser)
        }
    }

    private suspend fun loginViaLoopback(
        pending: PendingLogin,
        authorizeUrl: String,
        launchBrowser: (String) -> Unit,
    ): OpenAiLoginResult = coroutineScope {
        val server = try {
            LoopbackListener(callbackPort, loginTimeoutMs)
        } catch (t: Throwable) {
            return@coroutineScope finishLogin(
                pending,
                OpenAiLoginResult.Failure("Could not bind localhost callback port $callbackPort: ${t.message}", t),
            )
        }
        try {
            synchronized(lock) {
                if (pendingLogin !== pending) return@coroutineScope OpenAiLoginResult.Cancelled
                activeServer.set(server)
            }
            currentCoroutineContext().ensureActive()
            launchBrowser(authorizeUrl)
            val callback = awaitLoopbackCallbackOrCancel(server)
            currentCoroutineContext().ensureActive()
            val result = when {
                !callback.error.isNullOrBlank() -> OpenAiLoginResult.Failure(
                    callback.errorDescription?.takeIf { it.isNotBlank() } ?: "OpenAI authorization failed: ${callback.error}",
                )
                callback.code.isNullOrBlank() -> OpenAiLoginResult.Failure("Authorization callback did not include a code")
                else -> {
                    val stateProblem = validateState(pending, callback.state)
                    if (stateProblem != null) OpenAiLoginResult.Failure(stateProblem)
                    else exchangeCode(pending, callback.code)
                }
            }
            finishLogin(pending, result)
        } catch (c: CancellationException) {
            finishLogin(pending, OpenAiLoginResult.Cancelled)
            throw c
        } catch (t: Throwable) {
            finishLogin(pending, OpenAiLoginResult.Failure(t.message ?: "OpenAI login failed", t))
        } finally {
            activeServer.compareAndSet(server, null)
            server.close()
        }
    }

    /**
     * Runs the blocking accept on an IO worker while keeping cancellation prompt for
     * the caller. Closing the listener unblocks accept instead of leaving the login
     * pending until the socket timeout.
     */
    private suspend fun awaitLoopbackCallbackOrCancel(server: LoopbackListener): CallbackParams = coroutineScope {
        val result = async(Dispatchers.IO) { awaitLoopbackCallback(server) }
        try {
            result.await()
        } finally {
            // Wake either accept or readLine, and release the port before exchanging tokens.
            server.close()
        }
    }

    private suspend fun loginViaCustomScheme(
        pending: PendingLogin,
        authorizeUrl: String,
        launchBrowser: (String) -> Unit,
    ): OpenAiLoginResult {
        val deferred = CompletableDeferred<OpenAiLoginResult>()
        synchronized(lock) {
            if (pendingLogin !== pending) return OpenAiLoginResult.Cancelled
            pendingDeferred = deferred
        }
        return try {
            currentCoroutineContext().ensureActive()
            launchBrowser(authorizeUrl)
            withTimeoutOrNull(loginTimeoutMs) { deferred.await() }
                ?: finishLogin(pending, OpenAiLoginResult.Cancelled)
        } catch (c: CancellationException) {
            finishLogin(pending, OpenAiLoginResult.Cancelled)
            throw c
        } catch (e: Exception) {
            finishLogin(pending, OpenAiLoginResult.Failure(e.message ?: "OpenAI login failed", e))
        }
    }

    /** Handles a `bloodaura://auth/callback?code=...&state=...` deep link. */
    suspend fun completeWithRedirectUri(uri: Uri): OpenAiLoginResult {
        if (uri.scheme != null && !uri.scheme.equals(OpenAiAuthConfig.CUSTOM_SCHEME, ignoreCase = true) && !uri.scheme.equals("http", true)) {
            return OpenAiLoginResult.Failure("Unsupported OAuth redirect scheme: ${uri.scheme}")
        }
        val params = parseQueryParameters(uri.encodedQuery)
        return completeAuthorization(
            code = params["code"],
            state = params["state"],
            error = params["error"],
            errorDescription = params["error_description"],
        )
    }

    /** Completes a pending login from raw callback params (used by custom scheme + tests). */
    suspend fun completeAuthorization(
        code: String?,
        state: String?,
        error: String? = null,
        errorDescription: String? = null,
    ): OpenAiLoginResult {
        val activePending = synchronized(lock) { pendingLogin }
        if (activePending == null) {
            return OpenAiLoginResult.Failure("No OpenAI login is in progress")
        }
        val result = when {
            !error.isNullOrBlank() -> OpenAiLoginResult.Failure(errorDescription?.takeIf { it.isNotBlank() } ?: "OpenAI authorization failed: $error")
            code.isNullOrBlank() -> OpenAiLoginResult.Failure("Authorization callback did not include a code")
            else -> {
                val stateProblem = validateState(activePending, state)
                if (stateProblem != null) OpenAiLoginResult.Failure(stateProblem) else exchangeCode(activePending, code)
            }
        }
        return finishLogin(activePending, result)
    }

    private fun validateState(pending: PendingLogin, returnedState: String?): String? {
        if (returnedState.isNullOrBlank()) return "OAuth callback is missing the state parameter"
        val expected = pending.pkce.state.toByteArray(Charsets.UTF_8)
        val actual = returnedState.toByteArray(Charsets.UTF_8)
        if (!MessageDigest.isEqual(expected, actual)) {
            return "OAuth state mismatch — login aborted to protect against CSRF"
        }
        return null
    }

    /** Cancels an in-flight login (closes the localhost server / completes deep-link wait). */
    fun cancelLogin() = synchronized(lock) {
        cancelPendingLogin()
        _authState.value = initialState()
    }

    private fun cancelPendingLogin() {
        closeActiveServer()
        pendingLogin = null
        val waiting = pendingDeferred
        pendingDeferred = null
        waiting?.complete(OpenAiLoginResult.Cancelled)
    }

    private fun closeActiveServer() {
        activeServer.getAndSet(null)?.close()
    }

    private fun finishLogin(pending: PendingLogin, result: OpenAiLoginResult): OpenAiLoginResult = synchronized(lock) {
        if (pendingLogin !== pending) return OpenAiLoginResult.Cancelled
        when (result) {
            is OpenAiLoginResult.Success -> {
                tokenStore.save(result.session)
                accountRevision++
                _authState.value = OpenAiAuthState.SignedIn(result.session)
            }
            is OpenAiLoginResult.Cancelled -> _authState.value = initialState()
            is OpenAiLoginResult.Failure -> _authState.value = OpenAiAuthState.Error(result.message)
        }
        pendingLogin = null
        closeActiveServer()
        val waiting = pendingDeferred
        pendingDeferred = null
        waiting?.complete(result)
        result
    }

    private suspend fun exchangeCode(pending: PendingLogin, code: String): OpenAiLoginResult =
        withContext(Dispatchers.IO) {
            try {
                val form = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("redirect_uri", pending.redirectUri)
                    .add("client_id", OpenAiAuthConfig.CLIENT_ID)
                    .add("code_verifier", pending.pkce.codeVerifier)
                    .build()
                val request = Request.Builder()
                    .url(OpenAiAuthConfig.TOKEN_ENDPOINT)
                    .header("Accept", "application/json")
                    .header("User-Agent", OpenAiAuthConfig.USER_AGENT)
                    .post(form)
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val detail = parseOAuthError(body) ?: "HTTP ${response.code}"
                        return@withContext OpenAiLoginResult.Failure("OpenAI token exchange failed: $detail")
                    }
                    val token = parseTokenResponse(body)
                        ?: return@withContext OpenAiLoginResult.Failure("OpenAI token endpoint returned an unexpected response")
                    val claims = JwtUtils.extractAccountClaims(token.idToken, token.accessToken)
                    val session = OpenAiAuthSession(
                        accessToken = token.accessToken,
                        refreshToken = token.refreshToken,
                        idToken = token.idToken,
                        accountId = claims.accountId,
                        expiresAtEpochMs = clock() + token.expiresInSec * 1000L,
                        mode = OpenAiAuthMode.SUBSCRIPTION_OAUTH,
                        apiKey = null,
                        email = claims.email,
                        planType = claims.planType,
                    )
                    OpenAiLoginResult.Success(session)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                OpenAiLoginResult.Failure(t.message ?: "OpenAI token exchange failed", t)
            }
        }

    // ----------------------------- refresh -----------------------------

    /**
     * Returns a valid session, refreshing the access token silently if it is
     * within [OpenAiAuthConfig.REFRESH_SKEW_MS] of expiry or [forceRefresh] is set.
     */
    suspend fun ensureValidSession(forceRefresh: Boolean = false): OpenAiAuthSession? =
        resolveSession(forceRefresh, refreshOnly = false)

    /** Forces a refresh_token grant. Returns true if a new access token was saved. */
    suspend fun refreshTokens(): Boolean = resolveSession(forceRefresh = true, refreshOnly = true) != null

    private suspend fun resolveSession(forceRefresh: Boolean, refreshOnly: Boolean): OpenAiAuthSession? {
        val (revision, original) = synchronized(lock) {
            if (pendingLogin != null) return null
            val current = readForRequest { return null }
            if (current == null || !current.hasCredentials) {
                _authState.value = OpenAiAuthState.SignedOut
                return null
            }
            if (refreshOnly && (current.isApiKey || current.refreshToken.isNullOrBlank())) return null
            if (current.isApiKey || (!forceRefresh && !current.accessToken.isNullOrBlank() && !current.isExpired(clock()))) {
                _authState.value = OpenAiAuthState.SignedIn(current)
                return current
            }
            if (current.refreshToken.isNullOrBlank()) {
                tokenStore.clear()
                accountRevision++
                _authState.value = OpenAiAuthState.SignedOut
                return null
            }
            accountRevision to current
        }

        return refreshGate.withLock {
            val toRefresh = synchronized(lock) {
                if (revision != accountRevision) return@withLock null
                // Another caller may have already rotated this refresh token.
                val latest = readForRequest { return@withLock null }
                if (latest == null || !latest.hasCredentials) {
                    _authState.value = OpenAiAuthState.SignedOut
                    return@withLock null
                }
                if (latest != original) {
                    if (refreshOnly && latest.isApiKey) return@withLock null
                    if (latest.isApiKey || !latest.isExpired(clock())) {
                        _authState.value = OpenAiAuthState.SignedIn(latest)
                        return@withLock latest
                    }
                }
                if (refreshOnly && latest.isApiKey) return@withLock null
                if (latest.refreshToken.isNullOrBlank()) {
                    tokenStore.clear()
                    accountRevision++
                    _authState.value = OpenAiAuthState.SignedOut
                    return@withLock null
                }
                _authState.value = OpenAiAuthState.Refreshing(latest.accountId)
                latest
            }
            val response = try {
                refreshTokensInternal(toRefresh)
            } catch (c: CancellationException) {
                synchronized(lock) {
                    if (revision == accountRevision) _authState.value = initialState()
                }
                throw c
            }
            synchronized(lock) {
                if (revision != accountRevision) return@withLock null
                val stored = readForRequest { return@withLock null }
                if (stored != toRefresh) {
                    // The stored account changed while the request was in flight.
                    _authState.value = initialState()
                    return@withLock stored?.takeIf { it.hasCredentials && !it.isExpired(clock()) }
                }
                val updated = response?.session
                when {
                    updated != null -> {
                        tokenStore.save(updated)
                        _authState.value = OpenAiAuthState.SignedIn(updated)
                    }
                    response?.revoked == true -> {
                        tokenStore.clear()
                        accountRevision++
                        _authState.value = OpenAiAuthState.SignedOut
                    }
                    else -> _authState.value = OpenAiAuthState.Error("Could not refresh OpenAI session. Please sign in again.")
                }
                updated
            }
        }
    }

    private data class RefreshResponse(val session: OpenAiAuthSession? = null, val revoked: Boolean = false)

    private suspend fun refreshTokensInternal(current: OpenAiAuthSession): RefreshResponse? =
        withContext(Dispatchers.IO) {
            val refresh = current.refreshToken ?: return@withContext null
            try {
                val form = FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", refresh)
                    .add("client_id", OpenAiAuthConfig.CLIENT_ID)
                    .add("scope", OpenAiAuthConfig.SCOPES)
                    .build()
                val request = Request.Builder()
                    .url(OpenAiAuthConfig.TOKEN_ENDPOINT)
                    .header("Accept", "application/json")
                    .header("User-Agent", OpenAiAuthConfig.USER_AGENT)
                    .post(form)
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext RefreshResponse(revoked = response.code == 400 || response.code == 401)
                    }
                    val token = parseTokenResponse(body) ?: return@withContext null
                    val claims = JwtUtils.extractAccountClaims(token.idToken ?: current.idToken, token.accessToken)
                    val updated = current.copy(
                        accessToken = token.accessToken,
                        refreshToken = token.refreshToken ?: current.refreshToken,
                        idToken = token.idToken ?: current.idToken,
                        accountId = claims.accountId ?: current.accountId,
                        expiresAtEpochMs = clock() + token.expiresInSec * 1000L,
                        email = claims.email ?: current.email,
                        planType = claims.planType ?: current.planType,
                    )
                    RefreshResponse(updated)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
        }

    // --------------------------- API key mode ---------------------------

    /** Switches to standard OpenAI Platform API mode with a user-supplied API key. */
    fun signInWithApiKey(apiKey: String): OpenAiAuthSession {
        val trimmed = apiKey.trim()
        require(trimmed.isNotEmpty()) { "API key must not be empty" }
        val session = OpenAiAuthSession(
            accessToken = null,
            refreshToken = null,
            idToken = null,
            accountId = null,
            expiresAtEpochMs = Long.MAX_VALUE,
            mode = OpenAiAuthMode.API_KEY,
            apiKey = trimmed,
            email = null,
            planType = null,
        )
        synchronized(lock) {
            cancelPendingLogin()
            accountRevision++
            tokenStore.save(session)
            _authState.value = OpenAiAuthState.SignedIn(session)
        }
        return session
    }

    fun signOut() = synchronized(lock) {
        cancelPendingLogin()
        accountRevision++
        tokenStore.clear()
        _authState.value = OpenAiAuthState.SignedOut
    }

    fun clearError() = synchronized(lock) {
        if (_authState.value is OpenAiAuthState.Error) _authState.value = initialState()
    }

    // -------------------------- loopback server --------------------------

    private data class PendingLogin(val pkce: PkcePair, val redirectUri: String, val createdAtMs: Long)

    private data class CallbackParams(
        val code: String? = null,
        val state: String? = null,
        val error: String? = null,
        val errorDescription: String? = null,
    )

    /** The listening socket and the single accepted browser connection share one lifetime. */
    private class LoopbackListener(port: Int, timeoutMs: Long) {
        private val listener = ServerSocket()
        private val peer = AtomicReference<Socket?>(null)

        init {
            try {
                listener.reuseAddress = true
                listener.bind(InetSocketAddress(OpenAiAuthConfig.LOOPBACK_HOST, port), 1)
                listener.soTimeout = timeoutMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        fun accept(): Socket = listener.accept().also { socket ->
            peer.set(socket)
            // Cancellation can race the handoff between accept and publication.
            if (listener.isClosed) socket.close()
        }

        fun close() {
            runCatching { listener.close() }
            peer.getAndSet(null)?.let { socket -> runCatching { socket.close() } }
        }
    }

    private fun awaitLoopbackCallback(server: LoopbackListener): CallbackParams {
        try {
            server.accept().use { socket ->
                socket.soTimeout = 10_000
                val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                val requestLine = reader.readLine().orEmpty()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val target = requestLine.split(" ").getOrNull(1).orEmpty()
                val path = target.substringBefore('?')
                val params = parseQueryParameters(target.substringAfter('?', ""))
                val isCallback = path == OpenAiAuthConfig.LOOPBACK_CALLBACK_PATH
                val success = isCallback && params["code"] != null && params["error"] == null
                if (isCallback) {
                    writeHtmlResponse(socket, success, params)
                } else {
                    writeHtmlResponse(socket, false, emptyMap())
                }
                if (!isCallback) {
                    return CallbackParams(error = "not_found", errorDescription = "Unexpected callback path: $path")
                }
                return CallbackParams(
                    code = params["code"],
                    state = params["state"],
                    error = params["error"],
                    errorDescription = params["error_description"],
                )
            }
        } catch (t: Throwable) {
            // finishLogin discards the result if the caller cancelled or switched accounts.
            return CallbackParams(error = "callback_failed", errorDescription = t.message ?: "Localhost callback failed")
        }
    }

    private fun writeHtmlResponse(socket: Socket, success: Boolean, params: Map<String, String>) {
        val title = if (success) "Blood Aura — Finishing sign-in" else "Blood Aura — Sign-in failed"
        val heading = if (success) "Finishing sign-in" else "Sign-in was not completed"
        val detail = if (success) {
            "Return to Blood Aura to check whether your account connected."
        } else {
            (params["error_description"] ?: params["error"] ?: "Unexpected callback").replace("<", "&lt;").replace(">", "&gt;")
        }
        val html = """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>$title</title>
            <style>
              html,body{margin:0;min-height:100%;background:#050507;color:#f8fafc;font-family:system-ui,-apple-system,sans-serif;display:grid;place-items:center}
              main{max-width:420px;padding:32px;border:1.5px solid #FF3B5C;border-radius:20px;text-align:center;box-shadow:0 0 28px rgba(255,59,92,.35)}
              h1{font-size:22px;margin:0 0 12px;letter-spacing:.02em}
              p{margin:0;color:#cbd5e1;line-height:1.5;font-size:15px}
              .dot{width:10px;height:10px;border-radius:50%;background:${if (success) "#38BDF8" else "#FF3B5C"};display:inline-block;margin-right:8px}
            </style></head>
            <body><main><h1><span class="dot"></span>$heading</h1><p>$detail</p></main></body></html>
        """.trimIndent()
        val body = html.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching {
            socket.getOutputStream().use { out ->
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.write(body)
                out.flush()
            }
        }
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        /** Opens the OpenAI authorize URL in an AndroidX Browser Custom Tab. */
        fun openInCustomTab(context: Context, url: String) {
            val uri = Uri.parse(url)
            val launched = runCatching {
                val customTabs = CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .setUrlBarHidingEnabled(true)
                    .build()
                if (context !is Activity) {
                    customTabs.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                customTabs.launchUrl(context, uri)
            }.isSuccess
            if (!launched) {
                runCatching {
                    val fallback = Intent(Intent.ACTION_VIEW, uri)
                    if (context !is Activity) fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(fallback)
                }
            }
        }
    }
}
