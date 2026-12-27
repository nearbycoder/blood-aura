package com.bloodaura.openai.resilience

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.random.Random

// ---------------------------------------------------------------------------
// Rate-limit response header parsing
// ---------------------------------------------------------------------------

/**
 * Normalized snapshot of OpenAI / ChatGPT rate-limit response headers.
 *
 * All fields are nullable so a missing header is distinguishable from a
 * legitimate `0` remaining count.
 */
data class RateLimitSnapshot(
    val limitRequests: Int? = null,
    val remainingRequests: Int? = null,
    val resetRequestsMs: Long? = null,
    val limitTokens: Int? = null,
    val remainingTokens: Int? = null,
    val resetTokensMs: Long? = null,
    val retryAfterMs: Long? = null,
) {
    val hasAny: Boolean
        get() = limitRequests != null ||
            remainingRequests != null ||
            resetRequestsMs != null ||
            limitTokens != null ||
            remainingTokens != null ||
            resetTokensMs != null ||
            retryAfterMs != null

    val isRequestsExhausted: Boolean
        get() = remainingRequests == 0

    val isTokensExhausted: Boolean
        get() = remainingTokens == 0

    val isExhausted: Boolean
        get() = isRequestsExhausted || isTokensExhausted

    companion object {
        val EMPTY: RateLimitSnapshot = RateLimitSnapshot()
    }
}

/**
 * Parses standard OpenAI / ChatGPT rate-limit headers:
 *
 *  - `x-ratelimit-limit-requests`
 *  - `x-ratelimit-remaining-requests`
 *  - `x-ratelimit-reset-requests`
 *  - `x-ratelimit-limit-tokens`
 *  - `x-ratelimit-remaining-tokens`
 *  - `x-ratelimit-reset-tokens`
 *  - `Retry-After` (delta seconds or duration tokens such as `1m30s`,
 *    `450ms`, `12s`; plus `retry-after-ms` as a millisecond fallback)
 *
 * Header lookup is case-insensitive and values are trimmed. Malformed or
 * negative values are ignored rather than throwing, so a malformed proxy
 * header can never break streaming.
 */
object RateLimitHeaders {
    const val LIMIT_REQUESTS = "x-ratelimit-limit-requests"
    const val REMAINING_REQUESTS = "x-ratelimit-remaining-requests"
    const val RESET_REQUESTS = "x-ratelimit-reset-requests"
    const val LIMIT_TOKENS = "x-ratelimit-limit-tokens"
    const val REMAINING_TOKENS = "x-ratelimit-remaining-tokens"
    const val RESET_TOKENS = "x-ratelimit-reset-tokens"
    const val RETRY_AFTER = "retry-after"
    const val RETRY_AFTER_MS = "retry-after-ms"

    /** Parses a case-insensitive header map into a [RateLimitSnapshot]. */
    fun parse(headers: Map<String, String>): RateLimitSnapshot =
        parseEntries(headers.entries.map { it.key to it.value })

    /** Parses a list of raw header name/value pairs. */
    fun parse(headers: List<Pair<String, String>>): RateLimitSnapshot =
        parseEntries(headers)

    private fun parseEntries(headers: List<Pair<String, String>>): RateLimitSnapshot {
        if (headers.isEmpty()) return RateLimitSnapshot.EMPTY
        val normalized = HashMap<String, String>(headers.size * 2)
        for ((rawName, rawValue) in headers) {
            val name = rawName.trim().lowercase(Locale.ROOT)
            if (name.isEmpty()) continue
            normalized[name] = rawValue.trim()
        }

        val retryAfter = parseDurationMs(normalized[RETRY_AFTER])
            ?: parsePlainMilliseconds(normalized[RETRY_AFTER_MS])

        return RateLimitSnapshot(
            limitRequests = parseNonNegativeInt(normalized[LIMIT_REQUESTS]),
            remainingRequests = parseNonNegativeInt(normalized[REMAINING_REQUESTS]),
            resetRequestsMs = parseDurationMs(normalized[RESET_REQUESTS]),
            limitTokens = parseNonNegativeInt(normalized[LIMIT_TOKENS]),
            remainingTokens = parseNonNegativeInt(normalized[REMAINING_TOKENS]),
            resetTokensMs = parseDurationMs(normalized[RESET_TOKENS]),
            retryAfterMs = retryAfter,
        )
    }

    /**
     * Parses a `Retry-After` value.
     *
     * Accepts either delta-seconds (`"12"`, `"1.5"`) or duration tokens
     * (`"1m30s"`, `"450ms"`, `"12s"`, `"1h2m3s"`). Returns milliseconds, or
     * `null` for blank / malformed / negative values.
     */
    fun parseRetryAfterMs(raw: String?): Long? = parseDurationMs(raw)

    /**
     * Parses a duration into milliseconds.
     *
     * A bare number is interpreted as seconds (matching `Retry-After` delta
     * seconds). Duration tokens support `h`, `m`, `s` and `ms` and may be
     * combined (`"1m30s"`). Decimals are accepted (`"1.5s"` = 1500ms).
     */
    fun parseDurationMs(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null

        // Bare number = seconds per HTTP Retry-After semantics.
        val bare = text.toDoubleOrNull()
        if (bare != null) {
            if (!bare.isFinite() || bare < 0.0) return null
            val ms = bare * 1_000.0
            return if (ms >= Long.MAX_VALUE.toDouble()) Long.MAX_VALUE else ms.roundToLong()
        }

        val lower = text.lowercase(Locale.ROOT)
        var index = 0
        var totalMs = 0.0
        var matched = false

        while (index < lower.length) {
            val numberStart = index
            var sawDigit = false
            var sawDot = false
            while (index < lower.length) {
                val c = lower[index]
                when {
                    c in '0'..'9' -> {
                        sawDigit = true
                        index++
                    }
                    c == '.' && !sawDot -> {
                        sawDot = true
                        index++
                    }
                    else -> break
                }
            }
            if (!sawDigit) return null
            val value = lower.substring(numberStart, index).toDoubleOrNull() ?: return null
            if (!value.isFinite() || value < 0.0) return null

            val unitStart = index
            while (index < lower.length && lower[index] in 'a'..'z') index++
            if (unitStart == index) return null
            val factorMs = when (lower.substring(unitStart, index)) {
                "ms" -> 1.0
                "s" -> 1_000.0
                "m" -> 60_000.0
                "h" -> 3_600_000.0
                else -> return null
            }
            totalMs += value * factorMs
            if (!totalMs.isFinite() || totalMs >= Long.MAX_VALUE.toDouble()) return Long.MAX_VALUE
            matched = true
        }
        return if (matched) totalMs.roundToLong() else null
    }

    private fun parsePlainMilliseconds(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val value = text.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < 0.0) return null
        if (value >= Long.MAX_VALUE.toDouble()) return Long.MAX_VALUE
        return value.roundToLong()
    }

    private fun parseNonNegativeInt(raw: String?): Int? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val value = text.toLongOrNull() ?: return null
        if (value < 0L) return null
        return if (value > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else value.toInt()
    }
}

// ---------------------------------------------------------------------------
// Full-jitter exponential backoff with strict Retry-After floor
// ---------------------------------------------------------------------------

/**
 * Computes a full-jitter exponential backoff delay in milliseconds.
 *
 * `attempt` is 1-based: attempt 1 has an exponential ceiling of [baseMs],
 * attempt 2 has `2 * baseMs`, and so on, saturated at [maxMs]. Full jitter
 * picks `randomUnit * ceiling` (with `randomUnit` clamped to `[0, 1]`).
 *
 * When [retryAfterMs] is present, the returned delay is
 * `max(jitteredDelay, retryAfterMs)` so a server `Retry-After` is always
 * honored strictly — even when it is longer than the exponential ceiling or
 * [maxMs]. That distinction matters for 429 responses where ignoring
 * `Retry-After` causes cascading bans.
 */
fun computeBackoffMs(
    attempt: Int,
    retryAfterMs: Long? = null,
    baseMs: Long = 400L,
    maxMs: Long = 30_000L,
    randomUnit: Double = Random.nextDouble(),
): Long {
    require(baseMs >= 0L) { "baseMs must be >= 0; was $baseMs" }
    require(maxMs >= 0L) { "maxMs must be >= 0; was $maxMs" }

    val normalizedAttempt = attempt.coerceAtLeast(1)
    var exponentialCap = baseMs
    var step = 1
    while (step < normalizedAttempt && exponentialCap < maxMs) {
        exponentialCap = if (exponentialCap > Long.MAX_VALUE / 2L) {
            Long.MAX_VALUE
        } else {
            exponentialCap * 2L
        }
        step++
    }
    val capped = min(exponentialCap, maxMs)
    val unit = when {
        randomUnit.isNaN() -> 0.0
        else -> randomUnit.coerceIn(0.0, 1.0)
    }
    val jittered = if (capped <= 0L) {
        0L
    } else {
        (capped.toDouble() * unit).roundToLong().coerceIn(0L, capped)
    }
    val floorMs = retryAfterMs?.coerceAtLeast(0L) ?: 0L
    return maxOf(jittered, floorMs)
}

// ---------------------------------------------------------------------------
// Token-bucket local pacer
// ---------------------------------------------------------------------------

/**
 * Smooth client-side RPM/TPM pacer built on two continuous token buckets.
 *
 * Burst capacity is intentionally small by default ([maxRequestBurst] = 1) so
 * rapid voice commands are spaced evenly across the minute rather than
 * slamming the API with a full minute's quota in one second and tripping 429.
 *
 * Time is supplied through [clockMs] so behavior is deterministic in tests.
 * All methods are thread-safe.
 */
class TokenBucketPacer(
    val requestsPerMinute: Int = 60,
    val tokensPerMinute: Int = 90_000,
    val maxRequestBurst: Int = 1,
    val maxTokenBurst: Int = 8_192,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(requestsPerMinute > 0) {
            "requestsPerMinute must be > 0; was $requestsPerMinute"
        }
        require(tokensPerMinute >= 0) {
            "tokensPerMinute must be >= 0; was $tokensPerMinute"
        }
        require(maxRequestBurst >= 1) {
            "maxRequestBurst must be >= 1; was $maxRequestBurst"
        }
        require(maxTokenBurst >= 1) {
            "maxTokenBurst must be >= 1; was $maxTokenBurst"
        }
    }

    private val requestRatePerMs: Double = requestsPerMinute.toDouble() / 60_000.0
    private val tokenRatePerMs: Double = tokensPerMinute.toDouble() / 60_000.0

    private var requestTokens: Double = maxRequestBurst.toDouble()
    private var tokenTokens: Double = if (tokensPerMinute > 0) maxTokenBurst.toDouble() else 0.0
    private var lastRefillMs: Long? = null
    private var cooldownUntilMs: Long = Long.MIN_VALUE

    /**
     * Attempts to consume one request and [estimatedTokens] tokens at [nowMs].
     *
     * Returns `0` and consumes quota when allowed. Otherwise returns the
     * number of milliseconds the caller should wait before trying again
     * **without** consuming any quota.
     */
    @Synchronized
    fun acquire(estimatedTokens: Int = 0, nowMs: Long = clockMs()): Long {
        refillLocked(nowMs)
        val tokenCost = if (tokensPerMinute > 0) estimatedTokens.coerceAtLeast(0) else 0
        val wait = waitLocked(tokenCost, nowMs)
        if (wait > 0L) return wait

        requestTokens -= 1.0
        if (tokenCost > 0) {
            // A single request larger than the bucket capacity is allowed once
            // the bucket is full and may push the balance negative; subsequent
            // requests wait for the balance to recover.
            tokenTokens -= tokenCost.toDouble()
        }
        return 0L
    }

    /**
     * Non-consuming check: returns `0` if a request for [estimatedTokens] could
     * be admitted immediately at [nowMs], otherwise the wait in milliseconds.
     */
    @Synchronized
    fun waitTimeMs(estimatedTokens: Int = 0, nowMs: Long = clockMs()): Long {
        refillLocked(nowMs)
        val tokenCost = if (tokensPerMinute > 0) estimatedTokens.coerceAtLeast(0) else 0
        return waitLocked(tokenCost, nowMs)
    }

    /** Convenience: `true` when [acquire] would return `0` right now. */
    @Synchronized
    fun tryAcquire(estimatedTokens: Int = 0, nowMs: Long = clockMs()): Boolean =
        acquire(estimatedTokens, nowMs) == 0L

    /**
     * Imposes an external cooldown (for example from a 429 `Retry-After`).
     * New requests are paced until `max(existingCooldown, nowMs + delayMs)`.
     */
    @Synchronized
    fun imposeCooldown(delayMs: Long, nowMs: Long = clockMs()) {
        if (delayMs <= 0L) return
        val until = safeAdd(nowMs, delayMs)
        if (until > cooldownUntilMs) cooldownUntilMs = until
    }

    /** Remaining externally-imposed cooldown at [nowMs]. */
    @Synchronized
    fun cooldownRemainingMs(nowMs: Long = clockMs()): Long =
        if (cooldownUntilMs <= nowMs) 0L else cooldownUntilMs - nowMs

    /** Current (refilled) request-bucket balance; clamped at 0 for callers. */
    @Synchronized
    fun availableRequests(nowMs: Long = clockMs()): Double {
        refillLocked(nowMs)
        return requestTokens.coerceAtLeast(0.0)
    }

    /** Current (refilled) token-bucket balance; clamped at 0 for callers. */
    @Synchronized
    fun availableTokens(nowMs: Long = clockMs()): Double {
        if (tokensPerMinute <= 0) return 0.0
        refillLocked(nowMs)
        return tokenTokens.coerceAtLeast(0.0)
    }

    /** Restores full burst capacity and clears any imposed cooldown. */
    @Synchronized
    fun reset() {
        requestTokens = maxRequestBurst.toDouble()
        tokenTokens = if (tokensPerMinute > 0) maxTokenBurst.toDouble() else 0.0
        lastRefillMs = null
        cooldownUntilMs = Long.MIN_VALUE
    }

    private fun waitLocked(tokenCost: Int, nowMs: Long): Long {
        val requestWait = waitForLocked(
            available = requestTokens,
            cost = 1.0,
            capacity = maxRequestBurst.toDouble(),
            ratePerMs = requestRatePerMs,
        )
        val tokenWait = if (tokenCost > 0) {
            waitForLocked(
                available = tokenTokens,
                cost = tokenCost.toDouble(),
                capacity = maxTokenBurst.toDouble(),
                ratePerMs = tokenRatePerMs,
            )
        } else {
            0L
        }
        val cooldownWait = if (cooldownUntilMs <= nowMs) 0L else cooldownUntilMs - nowMs
        return maxOf(requestWait, tokenWait, cooldownWait)
    }

    private fun waitForLocked(
        available: Double,
        cost: Double,
        capacity: Double,
        ratePerMs: Double,
    ): Long {
        val threshold = min(cost, capacity)
        if (available + EPSILON >= threshold) return 0L
        if (ratePerMs <= 0.0) return Long.MAX_VALUE
        val deficit = threshold - available
        val rawMs = deficit / ratePerMs
        if (!rawMs.isFinite() || rawMs >= Long.MAX_VALUE.toDouble()) return Long.MAX_VALUE
        return ceil(rawMs - EPSILON).toLong().coerceAtLeast(1L)
    }

    private fun refillLocked(nowMs: Long) {
        val previous = lastRefillMs
        if (previous == null) {
            lastRefillMs = nowMs
            return
        }
        if (nowMs <= previous) return
        val elapsed = nowMs - previous
        requestTokens = min(
            maxRequestBurst.toDouble(),
            requestTokens + elapsed.toDouble() * requestRatePerMs,
        )
        if (tokensPerMinute > 0) {
            tokenTokens = min(
                maxTokenBurst.toDouble(),
                tokenTokens + elapsed.toDouble() * tokenRatePerMs,
            )
        }
        lastRefillMs = nowMs
    }

    private companion object {
        const val EPSILON: Double = 1e-9
    }
}

// ---------------------------------------------------------------------------
// Circuit breaker + quota governor state
// ---------------------------------------------------------------------------

enum class CircuitState {
    CLOSED,
    OPEN,
    HALF_OPEN,
}

typealias CircuitBreakerState = CircuitState

enum class RequestGate {
    ALLOWED,
    CIRCUIT_OPEN,
    HALF_OPEN_PROBE_IN_FLIGHT,
    PACED,
}

enum class GovernorAction {
    NONE,
    RETRY,
    REFRESH_AUTH,
    AUTH_REFRESH_EXHAUSTED,
    FALLBACK_OFFLINE,
    FAIL_FAST,
}

/** Result of asking the governor whether a request may be sent now. */
data class RequestPermit(
    val allowed: Boolean,
    val waitMs: Long = 0L,
    val gate: RequestGate = if (allowed) RequestGate.ALLOWED else RequestGate.CIRCUIT_OPEN,
    val circuitState: CircuitState = CircuitState.CLOSED,
    val isProbe: Boolean = false,
    val recommendOfflineNluFallback: Boolean = false,
)

/** Action recommendation after an HTTP or network failure. */
data class GovernorDirective(
    val action: GovernorAction = GovernorAction.NONE,
    val shouldRetry: Boolean = false,
    val retryDelayMs: Long = 0L,
    val triggerAuthRefresh: Boolean = false,
    val circuitState: CircuitState = CircuitState.CLOSED,
    val recommendOfflineNluFallback: Boolean = false,
    val retryAfterMs: Long? = null,
)

/** Telemetry snapshot emitted through `OpenAiQuotaGovernor.state`. */
data class QuotaGovernorState(
    val circuitState: CircuitState = CircuitState.CLOSED,
    val recommendOfflineNluFallback: Boolean = false,
    val consecutiveFailures: Int = 0,
    val totalRequests: Long = 0L,
    val successfulRequests: Long = 0L,
    val failedRequests: Long = 0L,
    val rateLimitHits: Long = 0L,
    val serverErrorCount: Long = 0L,
    val networkErrorCount: Long = 0L,
    val authFailureCount: Long = 0L,
    val retryCount: Long = 0L,
    val authRefreshTriggers: Long = 0L,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0,
    val lastRateLimit: RateLimitSnapshot? = null,
    val lastRetryAfterMs: Long? = null,
    val lastHttpStatus: Int? = null,
    val circuitOpenedAtMs: Long? = null,
    val nextProbeAtMs: Long? = null,
) {
    val totalTokens: Long
        get() = promptTokens + completionTokens

    val isCircuitOpen: Boolean
        get() = circuitState == CircuitState.OPEN

    val isHalfOpen: Boolean
        get() = circuitState == CircuitState.HALF_OPEN
}

/** Policy knobs for [OpenAiQuotaGovernor]. */
data class QuotaGovernorConfig(
    val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    val openCooldownMs: Long = DEFAULT_OPEN_COOLDOWN_MS,
    val requestsPerMinute: Int = DEFAULT_REQUESTS_PER_MINUTE,
    val tokensPerMinute: Int = DEFAULT_TOKENS_PER_MINUTE,
    val maxRequestBurst: Int = DEFAULT_MAX_REQUEST_BURST,
    val maxTokenBurst: Int = DEFAULT_MAX_TOKEN_BURST,
    val backoffBaseMs: Long = DEFAULT_BACKOFF_BASE_MS,
    val backoffMaxMs: Long = DEFAULT_BACKOFF_MAX_MS,
    val promptUsdPerMillion: Double = DEFAULT_PROMPT_USD_PER_MILLION,
    val completionUsdPerMillion: Double = DEFAULT_COMPLETION_USD_PER_MILLION,
) {
    init {
        require(failureThreshold >= 1) {
            "failureThreshold must be >= 1; was $failureThreshold"
        }
        require(openCooldownMs >= 0L) {
            "openCooldownMs must be >= 0; was $openCooldownMs"
        }
        require(requestsPerMinute > 0) {
            "requestsPerMinute must be > 0; was $requestsPerMinute"
        }
        require(tokensPerMinute >= 0) {
            "tokensPerMinute must be >= 0; was $tokensPerMinute"
        }
        require(maxRequestBurst >= 1) {
            "maxRequestBurst must be >= 1; was $maxRequestBurst"
        }
        require(maxTokenBurst >= 1) {
            "maxTokenBurst must be >= 1; was $maxTokenBurst"
        }
        require(backoffBaseMs >= 0L) {
            "backoffBaseMs must be >= 0; was $backoffBaseMs"
        }
        require(backoffMaxMs >= 0L) {
            "backoffMaxMs must be >= 0; was $backoffMaxMs"
        }
        require(promptUsdPerMillion.isFinite() && promptUsdPerMillion >= 0.0) {
            "promptUsdPerMillion must be finite and >= 0; was $promptUsdPerMillion"
        }
        require(completionUsdPerMillion.isFinite() && completionUsdPerMillion >= 0.0) {
            "completionUsdPerMillion must be finite and >= 0; was $completionUsdPerMillion"
        }
    }

    companion object {
        const val DEFAULT_FAILURE_THRESHOLD: Int = 4
        const val DEFAULT_OPEN_COOLDOWN_MS: Long = 15_000L
        const val DEFAULT_REQUESTS_PER_MINUTE: Int = 60
        const val DEFAULT_TOKENS_PER_MINUTE: Int = 90_000
        const val DEFAULT_MAX_REQUEST_BURST: Int = 1
        const val DEFAULT_MAX_TOKEN_BURST: Int = 8_192
        const val DEFAULT_BACKOFF_BASE_MS: Long = 400L
        const val DEFAULT_BACKOFF_MAX_MS: Long = 30_000L
        const val DEFAULT_PROMPT_USD_PER_MILLION: Double = 2.50
        const val DEFAULT_COMPLETION_USD_PER_MILLION: Double = 10.0

        val DEFAULT: QuotaGovernorConfig = QuotaGovernorConfig()
    }
}

/**
 * OpenAI subscription quota, pacing, retry and circuit-breaker governor for
 * Blood Aura's spatial voice loop.
 *
 * Responsibilities:
 *  - **Local pacing**: a [TokenBucketPacer] smooths bursty voice commands so
 *    clients stay under RPM/TPM limits before the server ever returns 429.
 *  - **Rate-limit awareness**: parses response headers into
 *    [RateLimitSnapshot] and honors `Retry-After` strictly.
 *  - **Circuit breaker**: opens after [QuotaGovernorConfig.failureThreshold]
 *    consecutive transient failures (5xx / network / 429), emits
 *    `recommendOfflineNluFallback = true` while `OPEN`, then probes exactly one
 *    request after cooldown in `HALF_OPEN` and closes immediately on 200 OK.
 *  - **Auth-refresh guard**: a single 401 requests one PKCE token refresh;
 *    repeated 401s report `AUTH_REFRESH_EXHAUSTED` instead of looping.
 *  - **Usage telemetry**: tracks requests, failures, 429s, retries, auth
 *    refreshes, prompt/completion tokens and estimated cost in a
 *    [StateFlow] of [QuotaGovernorState].
 */
class OpenAiQuotaGovernor(
    val config: QuotaGovernorConfig = QuotaGovernorConfig.DEFAULT,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val randomUnit: () -> Double = { Random.nextDouble() },
) {
    val pacer: TokenBucketPacer = TokenBucketPacer(
        requestsPerMinute = config.requestsPerMinute,
        tokensPerMinute = config.tokensPerMinute,
        maxRequestBurst = config.maxRequestBurst,
        maxTokenBurst = config.maxTokenBurst,
        clockMs = clockMs,
    )

    private val _state = MutableStateFlow(QuotaGovernorState())
    val state: StateFlow<QuotaGovernorState> = _state.asStateFlow()

    private var probeInFlight: Boolean = false
    private var authRefreshRequested: Boolean = false

    // ── Circuit refresh / request gate ──────────────────────────────────────

    /**
     * Advances the breaker clock: an `OPEN` breaker whose cooldown has elapsed
     * transitions to `HALF_OPEN` so the next request becomes the single probe.
     */
    @Synchronized
    fun refresh(nowMs: Long = clockMs()): QuotaGovernorState {
        refreshLocked(nowMs)
        return _state.value
    }

    /**
     * Gate a request before it is sent.
     *
     * Denies while `OPEN` (with `recommendOfflineNluFallback = true`), denies a
     * second concurrent request while a `HALF_OPEN` probe is in flight, and
     * applies local RPM/TPM pacing.
     */
    @Synchronized
    fun beforeRequest(
        estimatedTokens: Int = 0,
        nowMs: Long = clockMs(),
    ): RequestPermit {
        refreshLocked(nowMs)
        val current = _state.value

        when (current.circuitState) {
            CircuitState.OPEN -> {
                val wait = current.nextProbeAtMs
                    ?.let { (it - nowMs).coerceAtLeast(0L) }
                    ?: 0L
                return RequestPermit(
                    allowed = false,
                    waitMs = wait,
                    gate = RequestGate.CIRCUIT_OPEN,
                    circuitState = CircuitState.OPEN,
                    isProbe = false,
                    recommendOfflineNluFallback = true,
                )
            }

            CircuitState.HALF_OPEN -> {
                if (probeInFlight) {
                    return RequestPermit(
                        allowed = false,
                        waitMs = 0L,
                        gate = RequestGate.HALF_OPEN_PROBE_IN_FLIGHT,
                        circuitState = CircuitState.HALF_OPEN,
                        isProbe = false,
                        recommendOfflineNluFallback = true,
                    )
                }
            }

            CircuitState.CLOSED -> Unit
        }

        val waitMs = pacer.acquire(estimatedTokens, nowMs)
        if (waitMs > 0L) {
            val latest = _state.value
            return RequestPermit(
                allowed = false,
                waitMs = waitMs,
                gate = RequestGate.PACED,
                circuitState = latest.circuitState,
                isProbe = false,
                recommendOfflineNluFallback = latest.circuitState == CircuitState.OPEN,
            )
        }

        val isProbe = _state.value.circuitState == CircuitState.HALF_OPEN
        if (isProbe) probeInFlight = true
        return RequestPermit(
            allowed = true,
            waitMs = 0L,
            gate = RequestGate.ALLOWED,
            circuitState = _state.value.circuitState,
            isProbe = isProbe,
            recommendOfflineNluFallback = false,
        )
    }

    // ── Outcomes ────────────────────────────────────────────────────────────

    /** Records a 2xx completion, closes the breaker, and adds token/cost usage. */
    @Synchronized
    fun onSuccess(
        statusCode: Int = 200,
        headers: Map<String, String> = emptyMap(),
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        nowMs: Long = clockMs(),
    ): QuotaGovernorState {
        val snapshot = RateLimitHeaders.parse(headers)
        val prompt = promptTokens.coerceAtLeast(0)
        val completion = completionTokens.coerceAtLeast(0)
        probeInFlight = false
        authRefreshRequested = false
        val current = _state.value
        var next = current.copy(
            circuitState = CircuitState.CLOSED,
            recommendOfflineNluFallback = false,
            consecutiveFailures = 0,
            totalRequests = current.totalRequests + 1L,
            successfulRequests = current.successfulRequests + 1L,
            promptTokens = current.promptTokens + prompt,
            completionTokens = current.completionTokens + completion,
            estimatedCostUsd = current.estimatedCostUsd + costFor(prompt, completion),
            lastHttpStatus = statusCode,
            circuitOpenedAtMs = null,
            nextProbeAtMs = null,
        )
        if (snapshot.hasAny) next = next.copy(lastRateLimit = snapshot)
        _state.value = next
        applyServerCooldown(snapshot, nowMs)
        return next
    }

    /**
     * Convenience router for any HTTP status: 2xx delegates to [onSuccess],
     * everything else to [onHttpError].
     */
    @Synchronized
    fun onHttpResponse(
        statusCode: Int,
        headers: Map<String, String> = emptyMap(),
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        nowMs: Long = clockMs(),
    ): GovernorDirective {
        if (statusCode in 200..299) {
            val next = onSuccess(statusCode, headers, promptTokens, completionTokens, nowMs)
            return GovernorDirective(
                action = GovernorAction.NONE,
                shouldRetry = false,
                retryDelayMs = 0L,
                triggerAuthRefresh = false,
                circuitState = next.circuitState,
                recommendOfflineNluFallback = next.recommendOfflineNluFallback,
            )
        }
        return onHttpError(statusCode, headers, promptTokens, completionTokens, nowMs)
    }

    /**
     * Records a non-2xx HTTP status and returns the recommended next action.
     *
     *  - `401`: request a single PKCE refresh; repeated 401s return
     *    [GovernorAction.AUTH_REFRESH_EXHAUSTED] without looping.
     *  - `429`: count a rate-limit hit, honor `Retry-After`, and feed the
     *    circuit breaker.
     *  - `5xx`: count a server error and feed the circuit breaker.
     *  - other `4xx`: fail fast without opening the circuit.
     */
    @Synchronized
    fun onHttpError(
        statusCode: Int,
        headers: Map<String, String> = emptyMap(),
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        nowMs: Long = clockMs(),
        retryAfterMs: Long? = null,
    ): GovernorDirective {
        if (statusCode in 200..299) {
            return onHttpResponse(statusCode, headers, promptTokens, completionTokens, nowMs)
        }

        val snapshot = RateLimitHeaders.parse(headers)
        val prompt = promptTokens.coerceAtLeast(0)
        val completion = completionTokens.coerceAtLeast(0)
        val parsedRetryAfter = (retryAfterMs ?: snapshot.retryAfterMs)?.coerceAtLeast(0L)

        val current = _state.value
        var next = current.copy(
            totalRequests = current.totalRequests + 1L,
            failedRequests = current.failedRequests + 1L,
            promptTokens = current.promptTokens + prompt,
            completionTokens = current.completionTokens + completion,
            estimatedCostUsd = current.estimatedCostUsd + costFor(prompt, completion),
            lastHttpStatus = statusCode,
        )
        if (snapshot.hasAny) next = next.copy(lastRateLimit = snapshot)
        if (parsedRetryAfter != null) next = next.copy(lastRetryAfterMs = parsedRetryAfter)
        _state.value = next

        return when {
            statusCode == 401 -> handleUnauthorizedLocked()

            statusCode == 429 -> {
                probeInFlight = false
                _state.value = _state.value.copy(
                    rateLimitHits = _state.value.rateLimitHits + 1L,
                )
                if (parsedRetryAfter != null && parsedRetryAfter > 0L) {
                    pacer.imposeCooldown(parsedRetryAfter, nowMs)
                }
                handleTransientFailureLocked(
                    nowMs = nowMs,
                    retryAfterForCircuit = parsedRetryAfter,
                    retryAfter = parsedRetryAfter,
                )
            }

            statusCode in 500..599 -> {
                probeInFlight = false
                _state.value = _state.value.copy(
                    serverErrorCount = _state.value.serverErrorCount + 1L,
                )
                handleTransientFailureLocked(
                    nowMs = nowMs,
                    retryAfterForCircuit = parsedRetryAfter,
                    retryAfter = parsedRetryAfter,
                )
            }

            else -> {
                probeInFlight = false
                val latest = _state.value
                GovernorDirective(
                    action = GovernorAction.FAIL_FAST,
                    shouldRetry = false,
                    retryDelayMs = 0L,
                    triggerAuthRefresh = false,
                    circuitState = latest.circuitState,
                    recommendOfflineNluFallback = latest.recommendOfflineNluFallback,
                    retryAfterMs = parsedRetryAfter,
                )
            }
        }
    }

    /** Records a timeout / connectivity failure and returns a retry directive. */
    @Synchronized
    fun onNetworkError(nowMs: Long = clockMs()): GovernorDirective {
        probeInFlight = false
        val current = _state.value
        _state.value = current.copy(
            totalRequests = current.totalRequests + 1L,
            failedRequests = current.failedRequests + 1L,
            networkErrorCount = current.networkErrorCount + 1L,
            lastHttpStatus = null,
        )
        return handleTransientFailureLocked(
            nowMs = nowMs,
            retryAfterForCircuit = null,
            retryAfter = null,
        )
    }

    /** Records response rate-limit headers without completing a request. */
    @Synchronized
    fun onHeaders(
        headers: Map<String, String>,
        nowMs: Long = clockMs(),
    ): RateLimitSnapshot {
        val snapshot = RateLimitHeaders.parse(headers)
        if (snapshot.hasAny) {
            _state.value = _state.value.copy(lastRateLimit = snapshot)
        }
        applyServerCooldown(snapshot, nowMs)
        return snapshot
    }

    /** Adds token usage from a streaming response's final usage frame. */
    @Synchronized
    fun recordUsage(
        promptTokens: Int = 0,
        completionTokens: Int = 0,
    ): QuotaGovernorState {
        val prompt = promptTokens.coerceAtLeast(0)
        val completion = completionTokens.coerceAtLeast(0)
        val current = _state.value
        val next = current.copy(
            promptTokens = current.promptTokens + prompt,
            completionTokens = current.completionTokens + completion,
            estimatedCostUsd = current.estimatedCostUsd + costFor(prompt, completion),
        )
        _state.value = next
        return next
    }

    /** Applies the configured backoff policy using the governor's RNG. */
    fun backoffFor(attempt: Int, retryAfterMs: Long? = null): Long =
        computeBackoffMs(
            attempt = attempt,
            retryAfterMs = retryAfterMs,
            baseMs = config.backoffBaseMs,
            maxMs = config.backoffMaxMs,
            randomUnit = randomUnit(),
        )

    // ── Reset helpers ───────────────────────────────────────────────────────

    /** Closes the breaker immediately while keeping session telemetry intact. */
    @Synchronized
    fun resetCircuit() {
        probeInFlight = false
        val current = _state.value
        _state.value = current.copy(
            circuitState = CircuitState.CLOSED,
            recommendOfflineNluFallback = false,
            consecutiveFailures = 0,
            circuitOpenedAtMs = null,
            nextProbeAtMs = null,
        )
    }

    /** Clears the one-shot 401 refresh guard (e.g. after explicit re-login). */
    @Synchronized
    fun resetAuthRefresh() {
        authRefreshRequested = false
    }

    /** Clears all telemetry, circuit state, auth guard and pacer state. */
    @Synchronized
    fun resetSession() {
        probeInFlight = false
        authRefreshRequested = false
        pacer.reset()
        _state.value = QuotaGovernorState()
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun refreshLocked(nowMs: Long) {
        val current = _state.value
        if (current.circuitState != CircuitState.OPEN) return
        val probeAt = current.nextProbeAtMs ?: return
        if (nowMs < probeAt) return
        probeInFlight = false
        _state.value = current.copy(
            circuitState = CircuitState.HALF_OPEN,
            recommendOfflineNluFallback = false,
        )
    }

    private fun handleUnauthorizedLocked(): GovernorDirective {
        val current = _state.value
        val authFailures = current.authFailureCount + 1L
        probeInFlight = false
        if (!authRefreshRequested) {
            authRefreshRequested = true
            val next = current.copy(
                authFailureCount = authFailures,
                authRefreshTriggers = current.authRefreshTriggers + 1L,
            )
            _state.value = next
            return GovernorDirective(
                action = GovernorAction.REFRESH_AUTH,
                shouldRetry = false,
                retryDelayMs = 0L,
                triggerAuthRefresh = true,
                circuitState = next.circuitState,
                recommendOfflineNluFallback = next.recommendOfflineNluFallback,
            )
        }
        val next = current.copy(authFailureCount = authFailures)
        _state.value = next
        return GovernorDirective(
            action = GovernorAction.AUTH_REFRESH_EXHAUSTED,
            shouldRetry = false,
            retryDelayMs = 0L,
            triggerAuthRefresh = false,
            circuitState = next.circuitState,
            recommendOfflineNluFallback = next.recommendOfflineNluFallback,
        )
    }

    private fun handleTransientFailureLocked(
        nowMs: Long,
        retryAfterForCircuit: Long?,
        retryAfter: Long?,
    ): GovernorDirective {
        val current = _state.value
        val failures = current.consecutiveFailures + 1
        val backoff = computeBackoffMs(
            attempt = failures,
            retryAfterMs = retryAfter,
            baseMs = config.backoffBaseMs,
            maxMs = config.backoffMaxMs,
            randomUnit = randomUnit(),
        )

        if (current.circuitState == CircuitState.OPEN) {
            // Already open (e.g. duplicate error callback): keep the original
            // opened timestamp and only extend the probe time if needed.
            val cooldown = maxOf(config.openCooldownMs, retryAfterForCircuit ?: 0L)
            val extendedProbe = maxOf(
                current.nextProbeAtMs ?: nowMs,
                safeAdd(nowMs, cooldown),
            )
            _state.value = current.copy(
                consecutiveFailures = failures,
                circuitState = CircuitState.OPEN,
                recommendOfflineNluFallback = true,
                nextProbeAtMs = extendedProbe,
            )
            return GovernorDirective(
                action = GovernorAction.FALLBACK_OFFLINE,
                shouldRetry = false,
                retryDelayMs = backoff,
                triggerAuthRefresh = false,
                circuitState = CircuitState.OPEN,
                recommendOfflineNluFallback = true,
                retryAfterMs = retryAfter,
            )
        }

        val shouldOpen = current.circuitState == CircuitState.HALF_OPEN ||
            failures >= config.failureThreshold

        if (shouldOpen) {
            val cooldown = maxOf(config.openCooldownMs, retryAfterForCircuit ?: 0L)
            probeInFlight = false
            _state.value = current.copy(
                consecutiveFailures = failures,
                circuitState = CircuitState.OPEN,
                recommendOfflineNluFallback = true,
                circuitOpenedAtMs = nowMs,
                nextProbeAtMs = safeAdd(nowMs, cooldown),
            )
            return GovernorDirective(
                action = GovernorAction.FALLBACK_OFFLINE,
                shouldRetry = false,
                retryDelayMs = backoff,
                triggerAuthRefresh = false,
                circuitState = CircuitState.OPEN,
                recommendOfflineNluFallback = true,
                retryAfterMs = retryAfter,
            )
        }

        _state.value = current.copy(
            consecutiveFailures = failures,
            retryCount = current.retryCount + 1L,
            recommendOfflineNluFallback = false,
        )
        return GovernorDirective(
            action = GovernorAction.RETRY,
            shouldRetry = true,
            retryDelayMs = backoff,
            triggerAuthRefresh = false,
            circuitState = current.circuitState,
            recommendOfflineNluFallback = false,
            retryAfterMs = retryAfter,
        )
    }

    private fun applyServerCooldown(snapshot: RateLimitSnapshot, nowMs: Long) {
        val delays = ArrayList<Long>(2)
        if (snapshot.remainingRequests == 0) {
            snapshot.resetRequestsMs?.takeIf { it > 0L }?.let { delays += it }
        }
        if (snapshot.remainingTokens == 0) {
            snapshot.resetTokensMs?.takeIf { it > 0L }?.let { delays += it }
        }
        val maxDelay = delays.maxOrNull() ?: return
        pacer.imposeCooldown(maxDelay, nowMs)
    }

    private fun costFor(promptTokens: Int, completionTokens: Int): Double =
        (promptTokens.toDouble() / 1_000_000.0) * config.promptUsdPerMillion +
            (completionTokens.toDouble() / 1_000_000.0) * config.completionUsdPerMillion
}

private fun safeAdd(a: Long, b: Long): Long {
    if (b <= 0L) return a
    return if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}
