package com.bloodaura.app

import java.net.URLDecoder

/**
 * Pure-Kotlin parser for the OAuth PKCE deep-link redirect
 * `bloodaura://auth/callback?code=...&state=...` (no Android framework
 * dependencies, fully JVM unit-testable).
 */
object OAuthCallbackParser {
    const val SCHEME = "bloodaura"
    const val HOST = "auth"
    const val PATH_PREFIX = "/callback"

    data class Callback(
        val raw: String,
        val code: String?,
        val state: String?,
        val error: String?,
        val errorDescription: String?,
    ) {
        val isSuccess: Boolean get() = !code.isNullOrBlank() && error.isNullOrBlank()
    }

    fun isCallbackUri(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        val trimmed = uri.trim()
        val base = trimmed.substringBefore("?").substringBefore("#")
        return base.startsWith("$SCHEME://$HOST$PATH_PREFIX", ignoreCase = true)
    }

    fun parse(uri: String?): Callback? {
        if (!isCallbackUri(uri)) return null
        val raw = uri!!.trim()
        val params = queryParams(raw)
        return Callback(
            raw = raw,
            code = params["code"]?.takeIf { it.isNotEmpty() },
            state = params["state"]?.takeIf { it.isNotEmpty() },
            error = params["error"]?.takeIf { it.isNotEmpty() },
            errorDescription = params["error_description"]?.takeIf { it.isNotEmpty() },
        )
    }

    /** Extracts the OAuth `state` value from an authorization request URL. */
    fun stateFromAuthorizeUrl(authorizeUrl: String?): String? {
        if (authorizeUrl.isNullOrBlank()) return null
        return queryParams(authorizeUrl)["state"]?.takeIf { it.isNotEmpty() }
    }

    private fun queryParams(raw: String): Map<String, String> {
        val query = raw.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val key = if (idx < 0) part else part.substring(0, idx)
            val value = if (idx < 0) "" else part.substring(idx + 1)
            val decodedKey = decode(key) ?: continue
            val decodedValue = decode(value) ?: ""
            result[decodedKey] = decodedValue
        }
        return result
    }

    private fun decode(value: String): String? =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()
}
