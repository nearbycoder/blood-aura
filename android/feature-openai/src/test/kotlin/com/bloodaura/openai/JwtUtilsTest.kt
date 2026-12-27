package com.bloodaura.openai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class JwtUtilsTest {

    private val encoder = Base64.getUrlEncoder().withoutPadding()

    private fun makeJwt(payloadJson: String): String {
        val header = encoder.encodeToString("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
        val payload = encoder.encodeToString(payloadJson.toByteArray())
        return "$header.$payload.signature"
    }

    @Test
    fun extractsChatGptAccountClaimsFromIdToken() {
        val claimsJson = """
            {
              "iss": "https://auth.openai.com",
              "sub": "auth0|user_123",
              "email": "aura@example.com",
              "https://api.openai.com/auth": {
                "chatgpt_account_id": "acct_abc123",
                "chatgpt_plan_type": "plus",
                "chatgpt_user_id": "user_123"
              }
            }
        """.trimIndent()
        val claims = JwtUtils.extractAccountClaims(makeJwt(claimsJson), null)
        assertEquals("acct_abc123", claims.accountId)
        assertEquals("aura@example.com", claims.email)
        assertEquals("plus", claims.planType)
        assertEquals("user_123", claims.userId)
    }

    @Test
    fun fallsBackToAccessTokenWhenIdTokenMissing() {
        val accessJson = """
            {
              "https://api.openai.com/auth": {
                "chatgpt_account_id": "acct_from_access",
                "chatgpt_plan_type": "pro"
              },
              "https://api.openai.com/profile": { "email": "pro@example.com" }
            }
        """.trimIndent()
        val claims = JwtUtils.extractAccountClaims(null, makeJwt(accessJson))
        assertEquals("acct_from_access", claims.accountId)
        assertEquals("pro@example.com", claims.email)
        assertEquals("pro", claims.planType)
    }

    @Test
    fun readsTopLevelAccountIdAndFirstOrganizationFallback() {
        val topLevel = JwtUtils.decodePayload(makeJwt("""{"chatgpt_account_id":"acct_top","email":"top@example.com"}"""))
        assertEquals("acct_top", topLevel?.get("chatgpt_account_id")?.toString()?.trim('"'))

        val orgJwt = makeJwt("""{"organizations":[{"id":"org_1","is_default":true}]}""")
        val claims = JwtUtils.extractAccountClaims(null, orgJwt)
        assertEquals("org_1", claims.accountId)
    }

    @Test
    fun handlesMalformedTokensGracefully() {
        assertNull(JwtUtils.decodePayload(null))
        assertNull(JwtUtils.decodePayload(""))
        assertNull(JwtUtils.decodePayload("not-a-jwt"))
        assertNull(JwtUtils.decodePayload("a.!!!invalid-base64!!!.c"))
        val empty = JwtUtils.extractAccountClaims("bad", "also.bad")
        assertNull(empty.accountId)
        assertNull(empty.email)
        assertNull(empty.planType)
        assertNull(empty.userId)
    }
}
