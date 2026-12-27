package com.bloodaura.openai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiTokenParsingTest {

    @Test
    fun parsesTokenExchangeResponse() {
        val body = """
            {
              "access_token": "eyJ.access.token",
              "refresh_token": "rt_123",
              "id_token": "eyJ.id.token",
              "expires_in": 3600,
              "token_type": "Bearer",
              "scope": "openid profile email offline_access"
            }
        """.trimIndent()
        val parsed = parseTokenResponse(body)
        assertNotNull(parsed)
        assertEquals("eyJ.access.token", parsed!!.accessToken)
        assertEquals("rt_123", parsed.refreshToken)
        assertEquals("eyJ.id.token", parsed.idToken)
        assertEquals(3600L, parsed.expiresInSec)
        assertEquals("Bearer", parsed.tokenType)
    }

    @Test
    fun defaultsExpiryAndRejectsMissingAccessToken() {
        val parsed = parseTokenResponse("""{"access_token":"abc","refresh_token":"r"}""")
        assertEquals(3600L, parsed!!.expiresInSec)
        assertNull(parseTokenResponse("""{"refresh_token":"r"}"""))
        assertNull(parseTokenResponse("not json"))
    }

    @Test
    fun parsesOAuthErrors() {
        assertEquals(
            "Invalid authorization code (invalid_grant)",
            parseOAuthError("""{"error":"invalid_grant","error_description":"Invalid authorization code"}"""),
        )
        assertEquals("invalid_request", parseOAuthError("""{"error":"invalid_request"}"""))
        assertNull(parseOAuthError(""))
    }

    @Test
    fun parsesQueryParametersForLoopbackAndDeepLink() {
        val params = parseQueryParameters("code=abc123&state=xyz%2D1&error_description=Sign%20in%20cancelled")
        assertEquals("abc123", params["code"])
        assertEquals("xyz-1", params["state"])
        assertEquals("Sign in cancelled", params["error_description"])
        assertTrue(parseQueryParameters(null).isEmpty())
    }

    @Test
    fun sessionExpiryAndLabels() {
        val session = OpenAiAuthSession(
            accessToken = "token",
            refreshToken = "refresh",
            expiresAtEpochMs = 1_000_000L,
            mode = OpenAiAuthMode.SUBSCRIPTION_OAUTH,
            planType = "plus",
        )
        assertTrue(session.hasCredentials)
        assertTrue(session.isExpired(nowMs = 950_000L, skewMs = 60_000L))
        assertTrue(!session.isExpired(nowMs = 900_000L, skewMs = 60_000L))
        assertEquals("ChatGPT Plus", session.planLabel)

        val apiKey = OpenAiAuthSession(mode = OpenAiAuthMode.API_KEY, apiKey = "sk-test", expiresAtEpochMs = 0L)
        assertTrue(apiKey.hasCredentials)
        assertTrue(!apiKey.isExpired(nowMs = Long.MAX_VALUE / 2))
        assertEquals("API key (pay-as-you-go)", apiKey.planLabel)
    }
}
