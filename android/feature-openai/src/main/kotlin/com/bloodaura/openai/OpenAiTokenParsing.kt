package com.bloodaura.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URLDecoder

/** Normalized OpenAI OAuth token endpoint response. */
data class OpenAiTokenResponse(
    val accessToken: String,
    val refreshToken: String?,
    val idToken: String?,
    val expiresInSec: Long,
    val tokenType: String? = null,
    val scope: String? = null,
)

/** Parses `{access_token, refresh_token, id_token, expires_in, token_type, scope}`. */
fun parseTokenResponse(body: String): OpenAiTokenResponse? {
    val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
    val accessToken = json.string("access_token") ?: return null
    if (accessToken.isBlank()) return null
    val expiresIn = json["expires_in"]?.let { element ->
        runCatching {
            when (element) {
                is JsonPrimitive -> element.longOrNull ?: element.contentOrNull?.toLongOrNull()
                else -> null
            }
        }.getOrNull()
    } ?: 3600L
    return OpenAiTokenResponse(
        accessToken = accessToken,
        refreshToken = json.string("refresh_token"),
        idToken = json.string("id_token"),
        expiresInSec = expiresIn.coerceAtLeast(0L),
        tokenType = json.string("token_type"),
        scope = json.string("scope"),
    )
}

/** Extracts a human-readable OAuth error from token endpoint JSON. */
fun parseOAuthError(body: String): String? {
    val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
    val description = json.string("error_description")
    val code = json.string("error")
    val message = json.string("message")
    return when {
        !description.isNullOrBlank() && !code.isNullOrBlank() -> "$description ($code)"
        !description.isNullOrBlank() -> description
        !message.isNullOrBlank() -> message
        !code.isNullOrBlank() -> code
        else -> null
    }
}

/** Decodes an `application/x-www-form-urlencoded` query string into a map. */
fun parseQueryParameters(query: String?): Map<String, String> {
    if (query.isNullOrBlank()) return emptyMap()
    val out = linkedMapOf<String, String>()
    query.split('&').forEach { pair ->
        if (pair.isEmpty()) return@forEach
        val index = pair.indexOf('=')
        val rawKey = if (index >= 0) pair.substring(0, index) else pair
        val rawValue = if (index >= 0) pair.substring(index + 1) else ""
        val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey)
        val value = runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrDefault(rawValue)
        out[key] = value
    }
    return out
}

private fun JsonObject.string(key: String): String? =
    runCatching { (this[key] as? JsonPrimitive)?.contentOrNull }.getOrNull()?.takeIf { it.isNotEmpty() }
