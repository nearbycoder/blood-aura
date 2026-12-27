package com.bloodaura.openai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class PkceHelperTest {

    @Test
    fun rfc7636S256TestVector() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            PkceHelper.codeChallengeS256(verifier),
        )
    }

    @Test
    fun verifierIs64RandomBytesBase64UrlNoPadding() {
        val verifier = PkceHelper.generateCodeVerifier(SecureRandom())
        assertEquals(86, verifier.length)
        assertTrue("verifier must be base64url", verifier.matches(Regex("[A-Za-z0-9_-]{86}")))
        assertTrue("verifier must not contain padding", !verifier.contains('='))
        val challenge = PkceHelper.codeChallengeS256(verifier)
        assertEquals(43, challenge.length)
        assertTrue(challenge.matches(Regex("[A-Za-z0-9_-]{43}")))
    }

    @Test
    fun generateCreatesUnpredictablePairAndState() {
        val first = PkceHelper.generate()
        val second = PkceHelper.generate()
        assertEquals(PkceHelper.codeChallengeS256(first.codeVerifier), first.codeChallenge)
        assertNotEquals(first.codeVerifier, second.codeVerifier)
        assertNotEquals(first.state, second.state)
        assertTrue(first.state.length >= 43)
    }

    @Test
    fun authorizeUrlCarriesAllPkceParameters() {
        val pkce = PkcePair("verifier", "challenge_value", "state_value")
        val url = OpenAiAuthConfig.authorizeUrl(pkce.codeChallenge, pkce.state)
        assertTrue(url.startsWith("https://auth.openai.com/oauth/authorize?"))
        assertTrue(url.contains("response_type=code"))
        assertTrue(url.contains("client_id=${OpenAiAuthConfig.CLIENT_ID}"))
        assertTrue(url.contains("code_challenge=challenge_value"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("state=state_value"))
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback"))
        assertTrue(url.contains("scope=openid%20profile%20email%20offline_access"))

        val custom = OpenAiAuthConfig.authorizeUrl(pkce.codeChallenge, pkce.state, OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI)
        assertTrue(custom.contains("redirect_uri=bloodaura%3A%2F%2Fauth%2Fcallback"))
    }

    @Test
    fun endpointsMatchSpecification() {
        assertEquals("https://auth.openai.com/oauth/token", OpenAiAuthConfig.TOKEN_ENDPOINT)
        assertEquals("https://chatgpt.com/backend-api/codex/responses", OpenAiAuthConfig.SUBSCRIPTION_RESPONSES_ENDPOINT)
        assertEquals("https://api.openai.com/v1/responses", OpenAiAuthConfig.STANDARD_RESPONSES_ENDPOINT)
        assertEquals("app_EMoamEEZ73f0CkXaXp7hrann", OpenAiAuthConfig.CLIENT_ID)
        assertEquals("http://127.0.0.1:1455/auth/callback", OpenAiAuthConfig.LOOPBACK_REDIRECT_URI)
        assertEquals("bloodaura://auth/callback", OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI)
    }
}
