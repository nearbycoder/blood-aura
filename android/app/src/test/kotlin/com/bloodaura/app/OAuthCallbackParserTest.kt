package com.bloodaura.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthCallbackParserTest {

    @Test
    fun recognizesBloodAuraAuthCallback() {
        assertTrue(OAuthCallbackParser.isCallbackUri("bloodaura://auth/callback?code=abc&state=xyz"))
        assertTrue(OAuthCallbackParser.isCallbackUri("BLOODAURA://AUTH/callback"))
        assertFalse(OAuthCallbackParser.isCallbackUri("https://example.com/callback?code=abc"))
        assertFalse(OAuthCallbackParser.isCallbackUri("bloodaura://other/callback"))
        assertFalse(OAuthCallbackParser.isCallbackUri("bloodaura://auth/elsewhere"))
        assertFalse(OAuthCallbackParser.isCallbackUri(null))
        assertFalse(OAuthCallbackParser.isCallbackUri("   "))
    }

    @Test
    fun parsesCodeAndState() {
        val callback = OAuthCallbackParser.parse(
            "bloodaura://auth/callback?code=abc123&state=st%2F42&scope=openid+profile",
        )
        assertNotNull(callback)
        assertEquals("abc123", callback!!.code)
        assertEquals("st/42", callback.state)
        assertNull(callback.error)
        assertTrue(callback.isSuccess)
        assertEquals("bloodaura://auth/callback?code=abc123&state=st%2F42&scope=openid+profile", callback.raw)
    }

    @Test
    fun parsesErrorCallback() {
        val callback = OAuthCallbackParser.parse(
            "bloodaura://auth/callback?error=access_denied&error_description=User+denied+consent",
        )!!
        assertNull(callback.code)
        assertEquals("access_denied", callback.error)
        assertEquals("User denied consent", callback.errorDescription)
        assertFalse(callback.isSuccess)
    }

    @Test
    fun rejectsUnrelatedUris() {
        assertNull(OAuthCallbackParser.parse("https://example.com/?code=abc"))
        assertNull(OAuthCallbackParser.parse(null))
        assertNull(OAuthCallbackParser.parse(""))
    }

    @Test
    fun extractsStateFromAuthorizeUrl() {
        assertEquals(
            "state-99",
            OAuthCallbackParser.stateFromAuthorizeUrl(
                "https://auth.openai.com/oauth/authorize?response_type=code&client_id=x&state=state-99&redirect_uri=bloodaura%3A%2F%2Fauth%2Fcallback",
            ),
        )
        assertNull(OAuthCallbackParser.stateFromAuthorizeUrl("https://auth.openai.com/oauth/authorize"))
        assertNull(OAuthCallbackParser.stateFromAuthorizeUrl(null))
    }
}
