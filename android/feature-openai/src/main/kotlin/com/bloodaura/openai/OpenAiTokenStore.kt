package com.bloodaura.openai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

enum class OpenAiAuthMode(val storageValue: String) {
    SUBSCRIPTION_OAUTH("subscription_oauth"),
    API_KEY("api_key");

    companion object {
        fun fromStorage(value: String?): OpenAiAuthMode =
            entries.firstOrNull { it.storageValue == value } ?: SUBSCRIPTION_OAUTH
    }
}

data class OpenAiAuthSession(
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val idToken: String? = null,
    val accountId: String? = null,
    val expiresAtEpochMs: Long = 0L,
    val mode: OpenAiAuthMode = OpenAiAuthMode.SUBSCRIPTION_OAUTH,
    val apiKey: String? = null,
    val email: String? = null,
    val planType: String? = null,
    /** Optional override (e.g. proxy) for the standard Responses API base. Null = official endpoints. */
    val apiBaseUrlOverride: String? = null,
) {
    val isSubscription: Boolean get() = mode == OpenAiAuthMode.SUBSCRIPTION_OAUTH
    val isApiKey: Boolean get() = mode == OpenAiAuthMode.API_KEY

    val hasCredentials: Boolean
        get() = when (mode) {
            OpenAiAuthMode.SUBSCRIPTION_OAUTH -> !accessToken.isNullOrBlank() || !refreshToken.isNullOrBlank()
            OpenAiAuthMode.API_KEY -> !apiKey.isNullOrBlank()
        }

    fun isExpired(nowMs: Long = System.currentTimeMillis(), skewMs: Long = OpenAiAuthConfig.REFRESH_SKEW_MS): Boolean {
        if (mode == OpenAiAuthMode.API_KEY) return false
        if (expiresAtEpochMs <= 0L) return false
        return nowMs + skewMs >= expiresAtEpochMs
    }

    fun needsRefresh(nowMs: Long = System.currentTimeMillis()): Boolean =
        mode == OpenAiAuthMode.SUBSCRIPTION_OAUTH &&
            !refreshToken.isNullOrBlank() &&
            (accessToken.isNullOrBlank() || isExpired(nowMs))

    val planLabel: String
        get() = when (mode) {
            OpenAiAuthMode.API_KEY -> "API key (pay-as-you-go)"
            OpenAiAuthMode.SUBSCRIPTION_OAUTH -> when (planType?.lowercase()) {
                "plus" -> "ChatGPT Plus"
                "pro" -> "ChatGPT Pro"
                "team" -> "ChatGPT Team"
                "enterprise" -> "ChatGPT Enterprise"
                "free" -> "ChatGPT Free"
                null, "" -> "ChatGPT subscription"
                else -> planType
            }
        }
}

/** Encrypted persistence for OpenAI OAuth tokens / API key. */
interface OpenAiTokenStore {
    fun load(): OpenAiAuthSession?
    fun save(session: OpenAiAuthSession)
    fun updateTokens(
        accessToken: String?,
        refreshToken: String? = null,
        idToken: String? = null,
        expiresAtEpochMs: Long,
        accountId: String? = null,
        email: String? = null,
        planType: String? = null,
    )
    fun clear()
    val isLoggedIn: Boolean
}

/**
 * Android Keystore-backed encrypted store (`EncryptedSharedPreferences` with
 * AES-256-GCM values and AES-256-SIV keys). Never writes tokens in plaintext.
 */
class EncryptedOpenAiTokenStore(context: Context) : OpenAiTokenStore {

    private val prefs: SharedPreferences = run {
        val appContext = context.applicationContext ?: context
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun load(): OpenAiAuthSession? {
        if (!prefs.contains(KEY_MODE) && !prefs.contains(KEY_ACCESS_TOKEN) && !prefs.contains(KEY_REFRESH_TOKEN) && !prefs.contains(KEY_API_KEY)) {
            return null
        }
        val session = OpenAiAuthSession(
            accessToken = prefs.getString(KEY_ACCESS_TOKEN, null),
            refreshToken = prefs.getString(KEY_REFRESH_TOKEN, null),
            idToken = prefs.getString(KEY_ID_TOKEN, null),
            accountId = prefs.getString(KEY_ACCOUNT_ID, null),
            expiresAtEpochMs = prefs.getLong(KEY_EXPIRES_AT, 0L),
            mode = OpenAiAuthMode.fromStorage(prefs.getString(KEY_MODE, null)),
            apiKey = prefs.getString(KEY_API_KEY, null),
            email = prefs.getString(KEY_EMAIL, null),
            planType = prefs.getString(KEY_PLAN_TYPE, null),
            apiBaseUrlOverride = prefs.getString(KEY_API_BASE, null),
        )
        return if (session.hasCredentials) session else null
    }

    override fun save(session: OpenAiAuthSession) {
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, session.accessToken)
            .putString(KEY_REFRESH_TOKEN, session.refreshToken)
            .putString(KEY_ID_TOKEN, session.idToken)
            .putString(KEY_ACCOUNT_ID, session.accountId)
            .putLong(KEY_EXPIRES_AT, session.expiresAtEpochMs)
            .putString(KEY_MODE, session.mode.storageValue)
            .putString(KEY_API_KEY, session.apiKey)
            .putString(KEY_EMAIL, session.email)
            .putString(KEY_PLAN_TYPE, session.planType)
            .putString(KEY_API_BASE, session.apiBaseUrlOverride)
            .commit()
    }

    override fun updateTokens(
        accessToken: String?,
        refreshToken: String?,
        idToken: String?,
        expiresAtEpochMs: Long,
        accountId: String?,
        email: String?,
        planType: String?,
    ) {
        val current = load() ?: return
        save(
            current.copy(
                accessToken = accessToken ?: current.accessToken,
                refreshToken = refreshToken ?: current.refreshToken,
                idToken = idToken ?: current.idToken,
                expiresAtEpochMs = expiresAtEpochMs,
                accountId = accountId ?: current.accountId,
                email = email ?: current.email,
                planType = planType ?: current.planType,
            ),
        )
    }

    override fun clear() {
        prefs.edit().clear().commit()
    }

    override val isLoggedIn: Boolean
        get() = load() != null

    companion object {
        private const val PREFS_NAME = "blood_aura_openai_auth"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_ID_TOKEN = "id_token"
        private const val KEY_ACCOUNT_ID = "account_id"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_MODE = "mode"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_EMAIL = "email"
        private const val KEY_PLAN_TYPE = "plan_type"
        private const val KEY_API_BASE = "api_base"
    }
}

/** Non-persistent store for unit tests and as a safe fallback if Keystore is unavailable. */
class InMemoryOpenAiTokenStore(initial: OpenAiAuthSession? = null) : OpenAiTokenStore {
    private var session: OpenAiAuthSession? = initial

    override fun load(): OpenAiAuthSession? = session

    override fun save(session: OpenAiAuthSession) {
        this.session = session
    }

    override fun updateTokens(
        accessToken: String?,
        refreshToken: String?,
        idToken: String?,
        expiresAtEpochMs: Long,
        accountId: String?,
        email: String?,
        planType: String?,
    ) {
        val current = session ?: return
        session = current.copy(
            accessToken = accessToken ?: current.accessToken,
            refreshToken = refreshToken ?: current.refreshToken,
            idToken = idToken ?: current.idToken,
            expiresAtEpochMs = expiresAtEpochMs,
            accountId = accountId ?: current.accountId,
            email = email ?: current.email,
            planType = planType ?: current.planType,
        )
    }

    override fun clear() {
        session = null
    }

    override val isLoggedIn: Boolean
        get() = session?.hasCredentials == true
}

/** Delay opening the Keystore until the first operation. Only cache the store,
 * never a second copy of the current account or its decrypted credentials. */
internal class DeferredOpenAiTokenStore(open: () -> OpenAiTokenStore) : OpenAiTokenStore {
    private val store by lazy(open)
    override fun load() = store.load()
    override fun save(session: OpenAiAuthSession) = store.save(session)
    override fun clear() = store.clear()
    override val isLoggedIn: Boolean get() = store.isLoggedIn
    override fun updateTokens(
        accessToken: String?,
        refreshToken: String?,
        idToken: String?,
        expiresAtEpochMs: Long,
        accountId: String?,
        email: String?,
        planType: String?,
    ) = store.updateTokens(accessToken, refreshToken, idToken, expiresAtEpochMs, accountId, email, planType)
}

object OpenAiTokenStores {
    /** Fall back to memory only when Keystore is unavailable. */
    fun create(context: Context): OpenAiTokenStore {
        val app = context.applicationContext ?: context
        return DeferredOpenAiTokenStore {
            runCatching { EncryptedOpenAiTokenStore(app) }.getOrElse { InMemoryOpenAiTokenStore() }
        }
    }
}
