package com.bloodaura.openai

import java.net.URLEncoder

/**
 * OpenAI OAuth 2.0 PKCE + Responses API endpoints for Blood Aura.
 *
 * The subscription flow uses OpenAI's public Codex/ChatGPT OAuth client with
 * loopback redirect (`http://127.0.0.1:1455/auth/callback`, matching the Codex
 * CLI local callback port) or the `bloodaura://auth/callback` custom scheme.
 * No client secret exists — PKCE S256 protects the code exchange.
 */
object OpenAiAuthConfig {
    const val ISSUER = "https://auth.openai.com"
    const val AUTHORIZE_ENDPOINT = "$ISSUER/oauth/authorize"
    const val TOKEN_ENDPOINT = "$ISSUER/oauth/token"

    /** Public PKCE client id used by OpenAI's first-party CLI OAuth flow. */
    const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"

    const val SCOPES = "openid profile email offline_access"

    const val LOOPBACK_HOST = "127.0.0.1"
    const val LOOPBACK_PORT = 1455
    const val LOOPBACK_CALLBACK_PATH = "/auth/callback"
    const val LOOPBACK_REDIRECT_URI = "http://$LOOPBACK_HOST:$LOOPBACK_PORT$LOOPBACK_CALLBACK_PATH"
    const val CUSTOM_SCHEME = "bloodaura"
    const val CUSTOM_SCHEME_HOST = "auth"
    const val CUSTOM_SCHEME_REDIRECT_URI = "$CUSTOM_SCHEME://$CUSTOM_SCHEME_HOST/callback"

    /** ChatGPT subscription Responses API (used with OAuth access token + chatgpt-account-id). */
    const val SUBSCRIPTION_RESPONSES_ENDPOINT = "https://chatgpt.com/backend-api/codex/responses"

    /** Standard OpenAI Platform Responses API (used with a bring-your-own API key). */
    const val STANDARD_RESPONSES_ENDPOINT = "https://api.openai.com/v1/responses"

    const val DEFAULT_SUBSCRIPTION_MODEL = "gpt-5.1-codex"
    const val DEFAULT_API_KEY_MODEL = "gpt-4o-mini"

    const val SUBSCRIPTION_ORIGINATOR = "codex_cli_rs"
    const val OPENAI_BETA_HEADER = "responses=experimental"
    const val USER_AGENT = "blood-aura/0.1.0 (Android XR; NeuTTS Mini 1)"

    /** Refresh access tokens this many ms before nominal expiry. */
    const val REFRESH_SKEW_MS = 60_000L

    fun authorizeUrl(
        codeChallenge: String,
        state: String,
        redirectUri: String = LOOPBACK_REDIRECT_URI,
    ): String = buildString {
        append(AUTHORIZE_ENDPOINT)
        append("?response_type=code")
        append("&client_id=").append(enc(CLIENT_ID))
        append("&redirect_uri=").append(enc(redirectUri))
        append("&scope=").append(enc(SCOPES))
        append("&state=").append(enc(state))
        append("&code_challenge=").append(enc(codeChallenge))
        append("&code_challenge_method=S256")
        append("&id_token_add_organizations=true")
        append("&codex_cli_simplified_flow=true")
    }

    fun responsesEndpoint(mode: OpenAiAuthMode): String = when (mode) {
        OpenAiAuthMode.SUBSCRIPTION_OAUTH -> SUBSCRIPTION_RESPONSES_ENDPOINT
        OpenAiAuthMode.API_KEY -> STANDARD_RESPONSES_ENDPOINT
    }

    fun defaultModel(mode: OpenAiAuthMode): String = when (mode) {
        OpenAiAuthMode.SUBSCRIPTION_OAUTH -> DEFAULT_SUBSCRIPTION_MODEL
        OpenAiAuthMode.API_KEY -> DEFAULT_API_KEY_MODEL
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
