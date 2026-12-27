package com.bloodaura.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

data class OpenAiAccountClaims(
    val accountId: String? = null,
    val email: String? = null,
    val planType: String? = null,
    val userId: String? = null,
)

/**
 * Pure-Kotlin JWT payload reader for OpenAI OIDC tokens.
 *
 * OpenAI puts `chatgpt_account_id`, `chatgpt_plan_type` and `chatgpt_user_id` inside
 * the `https://api.openai.com/auth` namespace of both id_token and access_token.
 * The ChatGPT backend requires the account id in the `chatgpt-account-id` header.
 */
object JwtUtils {
    private const val AUTH_NAMESPACE = "https://api.openai.com/auth"
    private const val PROFILE_NAMESPACE = "https://api.openai.com/profile"

    fun decodePayload(jwt: String?): JsonObject? {
        if (jwt.isNullOrBlank()) return null
        val parts = jwt.trim().split(".")
        if (parts.size < 2) return null
        return runCatching {
            val padded = padBase64Url(parts[1])
            val bytes = Base64.getUrlDecoder().decode(padded)
            val text = String(bytes, Charsets.UTF_8)
            Json.parseToJsonElement(text).jsonObject
        }.getOrNull()
    }

    fun extractAccountClaims(idToken: String?, accessToken: String?): OpenAiAccountClaims {
        val fromId = claimsFromPayload(decodePayload(idToken))
        val fromAccess = claimsFromPayload(decodePayload(accessToken))
        return OpenAiAccountClaims(
            accountId = fromId.accountId ?: fromAccess.accountId,
            email = fromId.email ?: fromAccess.email,
            planType = fromId.planType ?: fromAccess.planType,
            userId = fromId.userId ?: fromAccess.userId,
        )
    }

    private fun claimsFromPayload(payload: JsonObject?): OpenAiAccountClaims {
        if (payload == null) return OpenAiAccountClaims()
        val auth = payload[AUTH_NAMESPACE]?.let { runCatching { it.jsonObject }.getOrNull() }
        val profile = payload[PROFILE_NAMESPACE]?.let { runCatching { it.jsonObject }.getOrNull() }

        val accountId =
            payload.stringOrNull("chatgpt_account_id")
                ?: auth?.stringOrNull("chatgpt_account_id")
                ?: auth?.stringOrNull("account_id")
                ?: firstOrganizationId(payload)
                ?: payload.stringOrNull("organization_id")

        val email =
            payload.stringOrNull("email")
                ?: profile?.stringOrNull("email")
                ?: auth?.stringOrNull("email")

        val planType =
            auth?.stringOrNull("chatgpt_plan_type")
                ?: auth?.stringOrNull("plan_type")
                ?: payload.stringOrNull("chatgpt_plan_type")
                ?: payload.stringOrNull("plan_type")

        val userId =
            auth?.stringOrNull("chatgpt_user_id")
                ?: auth?.stringOrNull("user_id")
                ?: payload.stringOrNull("sub")

        return OpenAiAccountClaims(accountId, email, planType, userId)
    }

    private fun firstOrganizationId(payload: JsonObject): String? {
        val orgs = payload["organizations"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return null
        return orgs.firstNotNullOfOrNull { element ->
            runCatching {
                val obj = element.jsonObject
                obj.stringOrNull("id") ?: obj.stringOrNull("organization_id")
            }.getOrNull()
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        return runCatching {
            when (element) {
                is JsonPrimitive -> element.contentOrNull
                else -> null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun padBase64Url(value: String): String {
        val clean = value.replace('+', '-').replace('/', '_').trimEnd('=')
        val remainder = clean.length % 4
        return if (remainder == 0) clean else clean + "=".repeat(4 - remainder)
    }
}
