package com.bloodaura.openai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AccountRestoreTest {
    private val session = OpenAiAuthSession(accessToken = "test-session")

    @Test
    fun openingTheStoreAndReadingCredentialsWaitForAnIoThread() = runBlocking {
        val caller = Thread.currentThread()
        val opens = AtomicInteger()
        val store = DeferredOpenAiTokenStore {
            check(Thread.currentThread() !== caller)
            opens.incrementAndGet()
            InMemoryOpenAiTokenStore(session)
        }
        assertEquals(0, opens.get())
        val auth = OpenAiSubscriptionAuth(store, restoreScope = this)
        val ready = withTimeout(5_000) { auth.authState.first { it != OpenAiAuthState.Restoring } }
        assertEquals(OpenAiAuthState.SignedIn(session), ready)
        auth.signOut()
        assertFalse(store.isLoggedIn)
        assertEquals(1, opens.get())
    }

    @Test
    fun aLateReadCannotUndoSignOutOrReplaceANewAccount() = runBlocking {
        for (replace in listOf(false, true)) {
            val started = CountDownLatch(1)
            val resume = CountDownLatch(1)
            val source = InMemoryOpenAiTokenStore(session)
            val slowStore = object : OpenAiTokenStore by source {
                override fun load(): OpenAiAuthSession? {
                    val old = source.load()
                    started.countDown()
                    check(resume.await(5, TimeUnit.SECONDS))
                    return old
                }
            }
            val lifetime = SupervisorJob()
            val scope = CoroutineScope(lifetime + Dispatchers.Default)
            try {
                val auth = OpenAiSubscriptionAuth(slowStore, restoreScope = scope)
                assertTrue(started.await(5, TimeUnit.SECONDS))
                assertEquals(OpenAiAuthState.Restoring, auth.authState.value)
                val expected = if (replace) {
                    OpenAiAuthState.SignedIn(auth.signInWithApiKey("replacement"))
                } else {
                    auth.signOut()
                    OpenAiAuthState.SignedOut
                }
                resume.countDown()
                withTimeout(5_000) { lifetime.children.toList().joinAll() }
                assertEquals(expected, auth.authState.value)
            } finally {
                resume.countDown()
                scope.cancel()
            }
        }
    }

    @Test
    fun storageFailuresLeaveLocalUseAvailableWithoutExposingExceptionText() = runBlocking {
        val store = DeferredOpenAiTokenStore { error("private diagnostic") }
        val auth = OpenAiSubscriptionAuth(store, restoreScope = this)
        val state = withTimeout(5_000) { auth.authState.first { it != OpenAiAuthState.Restoring } }
        assertTrue(state is OpenAiAuthState.Error)
        assertFalse((state as OpenAiAuthState.Error).message.contains("private diagnostic"))
        auth.clearError()
        assertEquals(state, auth.authState.value)
        assertFalse(auth.isSignedIn)
        assertEquals(null, auth.currentSession())
        assertEquals(null, auth.ensureValidSession())
        assertEquals(state, auth.authState.value)
        auth.cancelLogin()
        assertEquals(state, auth.authState.value)
    }

    @Test
    fun transientStoreErrorsCanRecoverWithoutStartingANewLogin() {
        var available = false
        val store = DeferredOpenAiTokenStore {
            check(available) { "private diagnostic" }
            InMemoryOpenAiTokenStore().apply { save(session) }
        }
        val auth = OpenAiSubscriptionAuth(store)
        assertTrue(auth.authState.value is OpenAiAuthState.Error)
        available = true
        auth.clearError()
        assertEquals(OpenAiAuthState.SignedIn(session), auth.authState.value)
        assertTrue(auth.isSignedIn)
    }
}
