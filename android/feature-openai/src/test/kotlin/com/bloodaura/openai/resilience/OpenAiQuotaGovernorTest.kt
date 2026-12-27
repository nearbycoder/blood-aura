package com.bloodaura.openai.resilience

import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiQuotaGovernorTest {

    // -----------------------------------------------------------------------
    // RateLimitHeaders
    // -----------------------------------------------------------------------

    @Test
    fun parseFullRateLimitHeaderSnapshot() {
        val snapshot = RateLimitHeaders.parse(
            mapOf(
                "x-ratelimit-limit-requests" to "500",
                "x-ratelimit-remaining-requests" to "499",
                "x-ratelimit-reset-requests" to "6m0s",
                "x-ratelimit-limit-tokens" to "120000",
                "x-ratelimit-remaining-tokens" to "119000",
                "x-ratelimit-reset-tokens" to "12s",
                "Retry-After" to "7",
            ),
        )
        assertEquals(500, snapshot.limitRequests)
        assertEquals(499, snapshot.remainingRequests)
        assertEquals(360_000L, snapshot.resetRequestsMs)
        assertEquals(120_000, snapshot.limitTokens)
        assertEquals(119_000, snapshot.remainingTokens)
        assertEquals(12_000L, snapshot.resetTokensMs)
        assertEquals(7_000L, snapshot.retryAfterMs)
        assertTrue(snapshot.hasAny)
        assertFalse(snapshot.isExhausted)
    }

    @Test
    fun parseHeaderNamesCaseInsensitivelyAndTrimValues() {
        val snapshot = RateLimitHeaders.parse(
            mapOf(
                "  X-RateLimit-Limit-Requests " to " 30 ",
                "X-RATELIMIT-REMAINING-REQUESTS" to "\t12\n",
                "X-Ratelimit-Reset-Requests" to " 450ms ",
                "x-RATELIMIT-LIMIT-TOKENS" to " 9000 ",
                "X-RateLimit-Remaining-Tokens" to " 42 ",
                "X-RateLimit-Reset-Tokens" to " 1m30s ",
                "rEtRy-AfTeR" to " 12s ",
            ),
        )
        assertEquals(30, snapshot.limitRequests)
        assertEquals(12, snapshot.remainingRequests)
        assertEquals(450L, snapshot.resetRequestsMs)
        assertEquals(9_000, snapshot.limitTokens)
        assertEquals(42, snapshot.remainingTokens)
        assertEquals(90_000L, snapshot.resetTokensMs)
        assertEquals(12_000L, snapshot.retryAfterMs)
    }

    @Test
    fun parseEmptyAndMissingHeadersReturnEmptySnapshot() {
        val empty = RateLimitHeaders.parse(emptyMap())
        assertFalse(empty.hasAny)
        assertNull(empty.limitRequests)
        assertNull(empty.remainingRequests)
        assertNull(empty.resetRequestsMs)
        assertNull(empty.limitTokens)
        assertNull(empty.remainingTokens)
        assertNull(empty.resetTokensMs)
        assertNull(empty.retryAfterMs)
        assertEquals(RateLimitSnapshot.EMPTY, empty)

        val unrelated = RateLimitHeaders.parse(
            mapOf("content-type" to "application/json", "server" to "cloudflare"),
        )
        assertFalse(unrelated.hasAny)
        assertEquals(RateLimitSnapshot.EMPTY, unrelated)
    }

    @Test
    fun parseIgnoresInvalidAndNegativeHeaderValues() {
        val snapshot = RateLimitHeaders.parse(
            mapOf(
                "x-ratelimit-limit-requests" to "-1",
                "x-ratelimit-remaining-requests" to "abc",
                "x-ratelimit-reset-requests" to "nope",
                "x-ratelimit-limit-tokens" to "150000",
                "x-ratelimit-remaining-tokens" to "1.5",
                "x-ratelimit-reset-tokens" to "-5s",
                "Retry-After" to "soon",
            ),
        )
        assertNull(snapshot.limitRequests)
        assertNull(snapshot.remainingRequests)
        assertNull(snapshot.resetRequestsMs)
        assertEquals(150_000, snapshot.limitTokens)
        assertNull(snapshot.remainingTokens)
        assertNull(snapshot.resetTokensMs)
        assertNull(snapshot.retryAfterMs)
    }

    @Test
    fun parseResetHeadersWithDurationTokens() {
        val snapshot = RateLimitHeaders.parse(
            mapOf(
                "x-ratelimit-reset-requests" to "1m30s",
                "x-ratelimit-reset-tokens" to "450ms",
            ),
        )
        assertEquals(90_000L, snapshot.resetRequestsMs)
        assertEquals(450L, snapshot.resetTokensMs)
    }

    @Test
    fun parseMillisecondDurationToken() {
        assertEquals(450L, RateLimitHeaders.parseDurationMs("450ms"))
        assertEquals(1L, RateLimitHeaders.parseDurationMs("1ms"))
        assertEquals(0L, RateLimitHeaders.parseDurationMs("0ms"))
    }

    @Test
    fun parseSecondDurationToken() {
        assertEquals(12_000L, RateLimitHeaders.parseDurationMs("12s"))
        assertEquals(1_000L, RateLimitHeaders.parseDurationMs("1s"))
        assertEquals(0L, RateLimitHeaders.parseDurationMs("0s"))
    }

    @Test
    fun parseCompoundMinuteSecondDuration() {
        assertEquals(90_000L, RateLimitHeaders.parseDurationMs("1m30s"))
        assertEquals(360_000L, RateLimitHeaders.parseDurationMs("6m0s"))
    }

    @Test
    fun parseCompoundHourMinuteSecondDuration() {
        assertEquals(3_723_000L, RateLimitHeaders.parseDurationMs("1h2m3s"))
        assertEquals(3_600_000L, RateLimitHeaders.parseDurationMs("1h"))
    }

    @Test
    fun parseDecimalDurationValues() {
        assertEquals(1_500L, RateLimitHeaders.parseDurationMs("1.5s"))
        assertEquals(250L, RateLimitHeaders.parseDurationMs("0.25s"))
        assertEquals(500L, RateLimitHeaders.parseDurationMs(".5s"))
        assertEquals(1_500L, RateLimitHeaders.parseDurationMs("1.5"))
    }

    @Test
    fun parseBareNumberAsDeltaSeconds() {
        assertEquals(12_000L, RateLimitHeaders.parseDurationMs("12"))
        assertEquals(0L, RateLimitHeaders.parseDurationMs("0"))
        assertEquals(2_500L, RateLimitHeaders.parseDurationMs("2.5"))
    }

    @Test
    fun parseDurationInvalidValuesReturnNull() {
        assertNull(RateLimitHeaders.parseDurationMs(null))
        assertNull(RateLimitHeaders.parseDurationMs(""))
        assertNull(RateLimitHeaders.parseDurationMs("   "))
        assertNull(RateLimitHeaders.parseDurationMs("abc"))
        assertNull(RateLimitHeaders.parseDurationMs("-5s"))
        assertNull(RateLimitHeaders.parseDurationMs("-5"))
        assertNull(RateLimitHeaders.parseDurationMs("12x"))
        assertNull(RateLimitHeaders.parseDurationMs("12 s"))
        assertNull(RateLimitHeaders.parseDurationMs("1m30"))
        assertNull(RateLimitHeaders.parseDurationMs("1m-30s"))
    }

    @Test
    fun parseRetryAfterSecondsAndDurationForms() {
        val seconds = RateLimitHeaders.parse(mapOf("Retry-After" to "12"))
        assertEquals(12_000L, seconds.retryAfterMs)
        assertEquals(12_000L, RateLimitHeaders.parseRetryAfterMs("12"))

        val tokens = RateLimitHeaders.parse(mapOf("Retry-After" to "1m30s"))
        assertEquals(90_000L, tokens.retryAfterMs)
        assertEquals(90_000L, RateLimitHeaders.parseRetryAfterMs("1m30s"))

        val millis = RateLimitHeaders.parse(mapOf("retry-after" to "450ms"))
        assertEquals(450L, millis.retryAfterMs)
        assertEquals(450L, RateLimitHeaders.parseRetryAfterMs("450ms"))
    }

    @Test
    fun parseRetryAfterPrefersHeaderOverMillisecondFallback() {
        val both = RateLimitHeaders.parse(
            mapOf(
                "Retry-After" to "2",
                "retry-after-ms" to "9999",
            ),
        )
        assertEquals(2_000L, both.retryAfterMs)

        val fallbackOnly = RateLimitHeaders.parse(mapOf("Retry-After-Ms" to "1500"))
        assertEquals(1_500L, fallbackOnly.retryAfterMs)
    }

    @Test
    fun parseListHeaderOverload() {
        val snapshot = RateLimitHeaders.parse(
            listOf(
                "X-RateLimit-Limit-Requests" to "100",
                "x-ratelimit-remaining-requests" to "99",
                "X-RateLimit-Reset-Requests" to "1s",
                "Retry-After" to "1m30s",
            ),
        )
        assertEquals(100, snapshot.limitRequests)
        assertEquals(99, snapshot.remainingRequests)
        assertEquals(1_000L, snapshot.resetRequestsMs)
        assertEquals(90_000L, snapshot.retryAfterMs)
    }

    @Test
    fun parseClampsVeryLargeLimitsToIntMax() {
        val snapshot = RateLimitHeaders.parse(
            mapOf("x-ratelimit-limit-requests" to "999999999999999999999"),
        )
        assertNull(snapshot.limitRequests)

        val withinLong = RateLimitHeaders.parse(
            mapOf("x-ratelimit-limit-requests" to "3000000000"),
        )
        assertEquals(Int.MAX_VALUE, withinLong.limitRequests)
    }

    @Test
    fun snapshotExhaustionHelpers() {
        val requestsGone = RateLimitSnapshot(remainingRequests = 0, remainingTokens = 10)
        assertTrue(requestsGone.isRequestsExhausted)
        assertFalse(requestsGone.isTokensExhausted)
        assertTrue(requestsGone.isExhausted)

        val tokensGone = RateLimitSnapshot(remainingRequests = 10, remainingTokens = 0)
        assertFalse(tokensGone.isRequestsExhausted)
        assertTrue(tokensGone.isTokensExhausted)
        assertTrue(tokensGone.isExhausted)

        val healthy = RateLimitSnapshot(remainingRequests = 1, remainingTokens = 1)
        assertFalse(healthy.isExhausted)
    }

    // -----------------------------------------------------------------------
    // computeBackoffMs
    // -----------------------------------------------------------------------

    @Test
    fun backoffFirstAttemptFullJitterScale() {
        assertEquals(200L, computeBackoffMs(1, null, 400L, 30_000L, 0.5))
        assertEquals(400L, computeBackoffMs(1, null, 400L, 30_000L, 1.0))
        assertEquals(0L, computeBackoffMs(1, null, 400L, 30_000L, 0.0))
    }

    @Test
    fun backoffDoublesExponentialCeilingPerAttempt() {
        // attempt 1 cap 400; attempt 2 cap 800; attempt 3 cap 1600; attempt 4 cap 3200
        assertEquals(400L, computeBackoffMs(2, null, 400L, 30_000L, 0.5))
        assertEquals(400L, computeBackoffMs(3, null, 400L, 30_000L, 0.25))
        assertEquals(1_600L, computeBackoffMs(4, null, 400L, 30_000L, 0.5))
    }

    @Test
    fun backoffCapsAtMaxMillis() {
        assertEquals(30_000L, computeBackoffMs(20, null, 400L, 30_000L, 1.0))
        assertEquals(15_000L, computeBackoffMs(20, null, 400L, 30_000L, 0.5))
        assertEquals(1_000L, computeBackoffMs(20, null, 400L, 1_000L, 1.0))
    }

    @Test
    fun backoffZeroRandomUnitProducesZeroWithoutRetryAfter() {
        assertEquals(0L, computeBackoffMs(3, null, 400L, 30_000L, 0.0))
        assertEquals(0L, computeBackoffMs(3, 0L, 400L, 30_000L, 0.0))
    }

    @Test
    fun backoffRandomUnitIsClampedAndHandlesNaN() {
        assertEquals(0L, computeBackoffMs(1, null, 400L, 30_000L, -1.0))
        assertEquals(400L, computeBackoffMs(1, null, 400L, 30_000L, 2.0))
        assertEquals(0L, computeBackoffMs(1, null, 400L, 30_000L, Double.NaN))
    }

    @Test
    fun backoffHonorsRetryAfterWhenLargerThanExponential() {
        // attempt 1 jittered = 400 * 0.1 = 40; Retry-After = 5000 wins strictly.
        assertEquals(5_000L, computeBackoffMs(1, 5_000L, 400L, 30_000L, 0.1))
    }

    @Test
    fun backoffExponentialWinsWhenLargerThanRetryAfter() {
        // attempt 4 cap 3200 * 0.5 = 1600 > 500.
        assertEquals(1_600L, computeBackoffMs(4, 500L, 400L, 30_000L, 0.5))
    }

    @Test
    fun backoffHonorsRetryAfterBeyondMaxMillis() {
        assertEquals(
            120_000L,
            computeBackoffMs(5, 120_000L, 400L, 30_000L, 1.0),
        )
    }

    @Test
    fun backoffCustomBaseAndMaxValues() {
        assertEquals(1_000L, computeBackoffMs(10, null, 100L, 1_000L, 1.0))
        assertEquals(100L, computeBackoffMs(2, null, 100L, 1_000L, 0.5))
        assertEquals(750L, computeBackoffMs(1, 750L, 100L, 1_000L, 0.0))
    }

    @Test
    fun backoffNonPositiveAttemptTreatedAsFirstAttempt() {
        assertEquals(200L, computeBackoffMs(0, null, 400L, 30_000L, 0.5))
        assertEquals(200L, computeBackoffMs(-3, null, 400L, 30_000L, 0.5))
    }

    @Test
    fun backoffNegativeRetryAfterIgnored() {
        assertEquals(200L, computeBackoffMs(1, -5_000L, 400L, 30_000L, 0.5))
    }

    @Test
    fun backoffZeroBaseStillHonorsRetryAfter() {
        assertEquals(750L, computeBackoffMs(3, 750L, 0L, 30_000L, 1.0))
        assertEquals(0L, computeBackoffMs(3, null, 0L, 30_000L, 1.0))
    }

    @Test
    fun backoffRejectsNegativeBaseOrMax() {
        assertThrows(IllegalArgumentException::class.java) {
            computeBackoffMs(1, null, -1L, 30_000L, 0.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            computeBackoffMs(1, null, 400L, -1L, 0.5)
        }
    }

    // -----------------------------------------------------------------------
    // TokenBucketPacer
    // -----------------------------------------------------------------------

    @Test
    fun pacerFirstRequestAllowedImmediately() {
        val pacer = TokenBucketPacer(requestsPerMinute = 60, tokensPerMinute = 0)
        assertEquals(0L, pacer.acquire(0, nowMs = 1_000L))
    }

    @Test
    fun pacerSecondRequestSameInstantReturnsSpacing() {
        val pacer = TokenBucketPacer(requestsPerMinute = 60, tokensPerMinute = 0)
        assertEquals(0L, pacer.acquire(0, nowMs = 1_000L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 1_000L))
        // Denied acquire does not consume further quota.
        assertEquals(1_000L, pacer.acquire(0, nowMs = 1_000L))
        assertTrue(pacer.tryAcquire(0, nowMs = 1_000L).not())
    }

    @Test
    fun pacerAllowsNextRequestAfterSpacingElapsed() {
        val pacer = TokenBucketPacer(requestsPerMinute = 60, tokensPerMinute = 0)
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 1_000L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 1_000L))
    }

    @Test
    fun pacerBurstAllowsConfiguredBurstBeforePacing() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 60,
            tokensPerMinute = 0,
            maxRequestBurst = 3,
        )
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 0L))
    }

    @Test
    fun pacerRpm30SpacingIsTwoSeconds() {
        val pacer = TokenBucketPacer(requestsPerMinute = 30, tokensPerMinute = 0)
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(2_000L, pacer.acquire(0, nowMs = 0L))
        assertEquals(1L, pacer.acquire(0, nowMs = 1_999L))
        assertEquals(0L, pacer.acquire(0, nowMs = 2_000L))
    }

    @Test
    fun pacerTokenBucketPacesTokenHeavyRequests() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 600,
            tokensPerMinute = 6_000,
            maxRequestBurst = 5,
            maxTokenBurst = 1_000,
        )
        assertEquals(0L, pacer.acquire(800, nowMs = 0L))
        assertEquals(6_000L, pacer.acquire(800, nowMs = 0L))
        assertEquals(0L, pacer.acquire(800, nowMs = 6_000L))
    }

    @Test
    fun pacerBothLimitsUseMaxWait() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 60,
            tokensPerMinute = 6_000,
            maxRequestBurst = 1,
            maxTokenBurst = 1_000,
        )
        assertEquals(0L, pacer.acquire(900, nowMs = 0L))
        // Request wait = 1000ms (60 rpm); token wait = 8000ms (900 cost, 100 left).
        assertEquals(8_000L, pacer.acquire(900, nowMs = 0L))
    }

    @Test
    fun pacerRefillCappedAtBurstCapacity() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 60,
            tokensPerMinute = 0,
            maxRequestBurst = 2,
        )
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 0L))
        // Huge elapsed time refills only up to capacity (2).
        assertEquals(2.0, pacer.availableRequests(nowMs = 1_000_000L), 1e-9)
        assertEquals(0L, pacer.acquire(0, nowMs = 1_000_000L))
        assertEquals(0L, pacer.acquire(0, nowMs = 1_000_000L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 1_000_000L))
    }

    @Test
    fun pacerTryAcquireDoesNotConsumeOnDenial() {
        val pacer = TokenBucketPacer(requestsPerMinute = 60, tokensPerMinute = 0)
        assertTrue(pacer.tryAcquire(0, nowMs = 0L))
        assertFalse(pacer.tryAcquire(0, nowMs = 0L))
        assertTrue(pacer.tryAcquire(0, nowMs = 1_000L))
    }

    @Test
    fun pacerWaitTimeDoesNotConsumeQuota() {
        val pacer = TokenBucketPacer(requestsPerMinute = 60, tokensPerMinute = 0)
        assertEquals(0L, pacer.waitTimeMs(0, nowMs = 0L))
        assertEquals(0L, pacer.waitTimeMs(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(1_000L, pacer.waitTimeMs(0, nowMs = 0L))
        assertEquals(1_000L, pacer.waitTimeMs(0, nowMs = 0L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 1_000L))
    }

    @Test
    fun pacerImposeCooldownDelaysRequests() {
        val pacer = TokenBucketPacer(requestsPerMinute = 60, tokensPerMinute = 0)
        pacer.imposeCooldown(5_000L, nowMs = 1_000L)
        assertEquals(5_000L, pacer.acquire(0, nowMs = 1_000L))
        assertEquals(1L, pacer.acquire(0, nowMs = 5_999L))
        assertEquals(0L, pacer.acquire(0, nowMs = 6_000L))
    }

    @Test
    fun pacerCooldownRemainingDecaysAndKeepsLongestDeadline() {
        val pacer = TokenBucketPacer(requestsPerMinute = 60, tokensPerMinute = 0)
        pacer.imposeCooldown(5_000L, nowMs = 0L)
        assertEquals(5_000L, pacer.cooldownRemainingMs(nowMs = 0L))
        assertEquals(3_000L, pacer.cooldownRemainingMs(nowMs = 2_000L))
        pacer.imposeCooldown(1_000L, nowMs = 2_000L)
        assertEquals(3_000L, pacer.cooldownRemainingMs(nowMs = 2_000L))
        assertEquals(0L, pacer.cooldownRemainingMs(nowMs = 6_000L))
    }

    @Test
    fun pacerResetRestoresBurstAndClearsCooldown() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 60,
            tokensPerMinute = 0,
            maxRequestBurst = 2,
        )
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        pacer.imposeCooldown(5_000L, nowMs = 0L)
        assertEquals(5_000L, pacer.acquire(0, nowMs = 0L))
        pacer.reset()
        assertEquals(0L, pacer.cooldownRemainingMs(nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(0L, pacer.acquire(0, nowMs = 0L))
        assertEquals(1_000L, pacer.acquire(0, nowMs = 0L))
    }

    @Test
    fun pacerTokensPerMinuteZeroDisablesTokenPacing() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 60,
            tokensPerMinute = 0,
            maxTokenBurst = 10,
        )
        assertEquals(0L, pacer.acquire(1_000_000, nowMs = 0L))
        assertEquals(0L, pacer.acquire(1_000_000, nowMs = 1_000L))
        assertEquals(0.0, pacer.availableTokens(nowMs = 0L), 1e-9)
    }

    @Test
    fun pacerNegativeEstimatedTokensTreatedAsZero() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 600,
            tokensPerMinute = 6_000,
            maxRequestBurst = 5,
            maxTokenBurst = 100,
        )
        assertEquals(0L, pacer.acquire(-500, nowMs = 0L))
        assertEquals(100.0, pacer.availableTokens(nowMs = 0L), 1e-9)
    }

    @Test
    fun pacerOversizedTokenRequestAllowedOnceWhenFull() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 600,
            tokensPerMinute = 60_000,
            maxRequestBurst = 5,
            maxTokenBurst = 1_000,
        )
        // Cost 5000 exceeds capacity 1000, but bucket is full so request is allowed.
        assertEquals(0L, pacer.acquire(5_000, nowMs = 0L))
        // Tokens are now -4000; next request with cost 100 needs 4100ms at 1 token/ms.
        assertEquals(4_100L, pacer.acquire(100, nowMs = 0L))
        assertEquals(0L, pacer.acquire(100, nowMs = 4_100L))
    }

    @Test
    fun pacerWaitTimeMatchesAcquireWait() {
        val pacer = TokenBucketPacer(
            requestsPerMinute = 60,
            tokensPerMinute = 6_000,
            maxRequestBurst = 1,
            maxTokenBurst = 1_000,
        )
        assertEquals(0L, pacer.acquire(900, nowMs = 0L))
        val wait = pacer.waitTimeMs(900, nowMs = 0L)
        assertEquals(8_000L, wait)
        assertEquals(wait, pacer.acquire(900, nowMs = 0L))
    }

    @Test
    fun pacerValidatesConstructorArguments() {
        assertThrows(IllegalArgumentException::class.java) {
            TokenBucketPacer(requestsPerMinute = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TokenBucketPacer(tokensPerMinute = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TokenBucketPacer(maxRequestBurst = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TokenBucketPacer(maxTokenBurst = 0)
        }
    }

    // -----------------------------------------------------------------------
    // OpenAiQuotaGovernor - state, telemetry, cost
    // -----------------------------------------------------------------------

    @Test
    fun governorInitialStateIsClosedAndEmpty() {
        val governor = OpenAiQuotaGovernor(clockMs = { 1_000L })
        val flow: StateFlow<QuotaGovernorState> = governor.state
        val state = flow.value
        assertEquals(CircuitState.CLOSED, state.circuitState)
        assertFalse(state.recommendOfflineNluFallback)
        assertEquals(0, state.consecutiveFailures)
        assertEquals(0L, state.totalRequests)
        assertEquals(0L, state.successfulRequests)
        assertEquals(0L, state.failedRequests)
        assertEquals(0L, state.rateLimitHits)
        assertEquals(0L, state.retryCount)
        assertEquals(0L, state.authRefreshTriggers)
        assertEquals(0L, state.totalTokens)
        assertEquals(0.0, state.estimatedCostUsd, 0.0)
        assertNull(state.lastRateLimit)
        assertNull(state.lastHttpStatus)
    }

    @Test
    fun governorSuccessTracksTelemetryAndCost() {
        val config = QuotaGovernorConfig(
            promptUsdPerMillion = 3.0,
            completionUsdPerMillion = 15.0,
        )
        val governor = OpenAiQuotaGovernor(config = config, clockMs = { 100L })
        val state = governor.onSuccess(
            statusCode = 200,
            promptTokens = 1_000,
            completionTokens = 500,
            nowMs = 100L,
        )
        assertEquals(1L, state.totalRequests)
        assertEquals(1L, state.successfulRequests)
        assertEquals(0L, state.failedRequests)
        assertEquals(1_000L, state.promptTokens)
        assertEquals(500L, state.completionTokens)
        assertEquals(1_500L, state.totalTokens)
        assertEquals(0.0105, state.estimatedCostUsd, 1e-9)
        assertEquals(200, state.lastHttpStatus)
        assertEquals(CircuitState.CLOSED, state.circuitState)
        assertEquals(state, governor.state.value)
    }

    @Test
    fun governorSuccessParsesRateLimitHeaders() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        val state = governor.onSuccess(
            statusCode = 200,
            headers = mapOf(
                "x-ratelimit-limit-requests" to "500",
                "x-ratelimit-remaining-requests" to "450",
                "x-ratelimit-reset-requests" to "6m0s",
                "x-ratelimit-limit-tokens" to "200000",
                "x-ratelimit-remaining-tokens" to "180000",
                "x-ratelimit-reset-tokens" to "12s",
            ),
            nowMs = 0L,
        )
        val snapshot = state.lastRateLimit
        assertNotNull(snapshot)
        assertEquals(500, snapshot!!.limitRequests)
        assertEquals(450, snapshot.remainingRequests)
        assertEquals(360_000L, snapshot.resetRequestsMs)
        assertEquals(200_000, snapshot.limitTokens)
        assertEquals(180_000, snapshot.remainingTokens)
        assertEquals(12_000L, snapshot.resetTokensMs)
        // Remaining quotas are non-zero, so no pacer cooldown is imposed.
        assertEquals(0L, governor.pacer.cooldownRemainingMs(0L))
    }

    @Test
    fun governorFirst401TriggersRefreshOnceAndNeverLoops() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })

        val first = governor.onHttpError(
            statusCode = 401,
            nowMs = 100L,
        )
        assertEquals(GovernorAction.REFRESH_AUTH, first.action)
        assertTrue(first.triggerAuthRefresh)
        assertFalse(first.shouldRetry)
        assertEquals(CircuitState.CLOSED, first.circuitState)
        var state = governor.state.value
        assertEquals(1L, state.authFailureCount)
        assertEquals(1L, state.authRefreshTriggers)
        assertEquals(1L, state.failedRequests)
        assertEquals(1L, state.totalRequests)
        assertEquals(CircuitState.CLOSED, state.circuitState)

        val second = governor.onHttpError(
            statusCode = 401,
            nowMs = 200L,
        )
        assertEquals(GovernorAction.AUTH_REFRESH_EXHAUSTED, second.action)
        assertFalse(second.triggerAuthRefresh)
        assertFalse(second.shouldRetry)
        state = governor.state.value
        assertEquals(2L, state.authFailureCount)
        assertEquals(1L, state.authRefreshTriggers)
        assertEquals(2L, state.failedRequests)
    }

    @Test
    fun governor401AfterSuccessCanRefreshAgain() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        val first = governor.onHttpError(401, nowMs = 0L)
        assertTrue(first.triggerAuthRefresh)
        assertEquals(1L, governor.state.value.authRefreshTriggers)

        governor.onSuccess(statusCode = 200, nowMs = 50L)
        val next = governor.onHttpError(401, nowMs = 100L)
        assertEquals(GovernorAction.REFRESH_AUTH, next.action)
        assertTrue(next.triggerAuthRefresh)
        assertEquals(2L, governor.state.value.authRefreshTriggers)
    }

    @Test
    fun governor401DoesNotOpenCircuit() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(5) { index ->
            val directive = governor.onHttpError(401, nowMs = index * 10L)
            assertFalse(directive.recommendOfflineNluFallback)
            assertEquals(CircuitState.CLOSED, directive.circuitState)
        }
        val state = governor.state.value
        assertEquals(CircuitState.CLOSED, state.circuitState)
        assertEquals(0, state.consecutiveFailures)
        assertEquals(1L, state.authRefreshTriggers)
        assertEquals(5L, state.authFailureCount)
        assertEquals(5L, state.failedRequests)
    }

    @Test
    fun governorResetAuthRefreshAllowsNewTrigger() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        assertTrue(governor.onHttpError(401, nowMs = 0L).triggerAuthRefresh)
        assertFalse(governor.onHttpError(401, nowMs = 1L).triggerAuthRefresh)
        governor.resetAuthRefresh()
        val third = governor.onHttpError(401, nowMs = 2L)
        assertEquals(GovernorAction.REFRESH_AUTH, third.action)
        assertTrue(third.triggerAuthRefresh)
        assertEquals(2L, governor.state.value.authRefreshTriggers)
    }

    @Test
    fun governorRecordUsageAddsTokensAndCost() {
        val config = QuotaGovernorConfig(
            promptUsdPerMillion = 2.5,
            completionUsdPerMillion = 10.0,
        )
        val governor = OpenAiQuotaGovernor(config = config, clockMs = { 0L })
        val state = governor.recordUsage(promptTokens = 2_000, completionTokens = 1_000)
        assertEquals(2_000L, state.promptTokens)
        assertEquals(1_000L, state.completionTokens)
        assertEquals(3_000L, state.totalTokens)
        assertEquals(0.015, state.estimatedCostUsd, 1e-9)
        assertEquals(0L, state.totalRequests)
        assertEquals(state, governor.state.value)
    }

    @Test
    fun governorRecordUsageClampsNegativeValues() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        val state = governor.recordUsage(promptTokens = -100, completionTokens = -50)
        assertEquals(0L, state.promptTokens)
        assertEquals(0L, state.completionTokens)
        assertEquals(0.0, state.estimatedCostUsd, 0.0)
    }

    // -----------------------------------------------------------------------
    // OpenAiQuotaGovernor - 429 handling + circuit breaker
    // -----------------------------------------------------------------------

    @Test
    fun governor429CountsRateLimitAndSchedulesRetry() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 100L },
            randomUnit = { 0.0 },
        )
        val directive = governor.onHttpError(
            statusCode = 429,
            headers = mapOf("Retry-After" to "2s"),
            nowMs = 100L,
        )
        assertEquals(GovernorAction.RETRY, directive.action)
        assertTrue(directive.shouldRetry)
        assertEquals(2_000L, directive.retryDelayMs)
        assertEquals(2_000L, directive.retryAfterMs)
        assertEquals(CircuitState.CLOSED, directive.circuitState)
        assertFalse(directive.recommendOfflineNluFallback)

        val state = governor.state.value
        assertEquals(1L, state.rateLimitHits)
        assertEquals(1L, state.failedRequests)
        assertEquals(1L, state.totalRequests)
        assertEquals(1L, state.retryCount)
        assertEquals(2_000L, state.lastRetryAfterMs)
        assertEquals(429, state.lastHttpStatus)
        assertEquals(2_000L, state.lastRateLimit?.retryAfterMs)
        assertEquals(1, state.consecutiveFailures)
        assertEquals(CircuitState.CLOSED, state.circuitState)
    }

    @Test
    fun governor429DirectiveRetryDelayHonorsLongRetryAfter() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 1.0 },
        )
        val directive = governor.onHttpError(
            statusCode = 429,
            headers = mapOf("Retry-After" to "1m30s"),
            nowMs = 0L,
        )
        assertEquals(90_000L, directive.retryDelayMs)
        assertEquals(90_000L, governor.state.value.lastRetryAfterMs)
    }

    @Test
    fun governor429OpensCircuitAfterThresholdWithOfflineFallback() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 0.0 },
        )
        repeat(3) { index ->
            val directive = governor.onHttpError(429, nowMs = index * 10L)
            assertEquals(GovernorAction.RETRY, directive.action)
            assertTrue(directive.shouldRetry)
            assertFalse(directive.recommendOfflineNluFallback)
        }
        assertEquals(3L, governor.state.value.retryCount)
        assertEquals(CircuitState.CLOSED, governor.state.value.circuitState)

        val opened = governor.onHttpError(429, nowMs = 1_000L)
        assertEquals(GovernorAction.FALLBACK_OFFLINE, opened.action)
        assertFalse(opened.shouldRetry)
        assertTrue(opened.recommendOfflineNluFallback)
        assertEquals(CircuitState.OPEN, opened.circuitState)

        val state = governor.state.value
        assertEquals(CircuitState.OPEN, state.circuitState)
        assertTrue(state.recommendOfflineNluFallback)
        assertEquals(4, state.consecutiveFailures)
        assertEquals(4L, state.rateLimitHits)
        assertEquals(4L, state.failedRequests)
        assertEquals(3L, state.retryCount)
        assertEquals(1_000L, state.circuitOpenedAtMs)
        assertEquals(16_000L, state.nextProbeAtMs)
    }

    @Test
    fun governor5xxOpensCircuitAfterDefaultFourFailures() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 0.5 },
        )
        val first = governor.onHttpError(500, nowMs = 100L)
        assertEquals(GovernorAction.RETRY, first.action)
        assertTrue(first.shouldRetry)
        assertEquals(200L, first.retryDelayMs) // base 400 * 0.5
        assertEquals(1L, governor.state.value.serverErrorCount)

        governor.onHttpError(502, nowMs = 200L)
        val third = governor.onHttpError(503, nowMs = 300L)
        assertEquals(GovernorAction.RETRY, third.action)
        assertEquals(3, governor.state.value.consecutiveFailures)
        assertEquals(3L, governor.state.value.retryCount)

        val fourth = governor.onHttpError(504, nowMs = 1_000L)
        assertEquals(GovernorAction.FALLBACK_OFFLINE, fourth.action)
        assertFalse(fourth.shouldRetry)
        assertTrue(fourth.recommendOfflineNluFallback)
        val state = governor.state.value
        assertEquals(CircuitState.OPEN, state.circuitState)
        assertTrue(state.recommendOfflineNluFallback)
        assertEquals(4, state.consecutiveFailures)
        assertEquals(4L, state.serverErrorCount)
        assertEquals(4L, state.failedRequests)
        assertEquals(3L, state.retryCount)
        assertEquals(1_000L, state.circuitOpenedAtMs)
        assertEquals(16_000L, state.nextProbeAtMs)
    }

    @Test
    fun governorNetworkErrorsOpenCircuit() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 0.5 },
        )
        repeat(3) { index ->
            val directive = governor.onNetworkError(nowMs = index * 100L)
            assertEquals(GovernorAction.RETRY, directive.action)
            assertTrue(directive.shouldRetry)
            assertEquals(CircuitState.CLOSED, directive.circuitState)
        }
        assertEquals(3L, governor.state.value.networkErrorCount)
        assertEquals(3L, governor.state.value.retryCount)

        val fourth = governor.onNetworkError(nowMs = 2_000L)
        assertEquals(GovernorAction.FALLBACK_OFFLINE, fourth.action)
        assertFalse(fourth.shouldRetry)
        assertTrue(fourth.recommendOfflineNluFallback)
        val state = governor.state.value
        assertEquals(CircuitState.OPEN, state.circuitState)
        assertTrue(state.recommendOfflineNluFallback)
        assertEquals(4L, state.networkErrorCount)
        assertEquals(4L, state.failedRequests)
        assertNull(state.lastHttpStatus)
        assertEquals(2_000L, state.circuitOpenedAtMs)
    }

    @Test
    fun governorClient4xxFailsFastWithoutCircuitPenalty() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(4) { index ->
            val directive = governor.onHttpError(400, nowMs = index * 10L)
            assertEquals(GovernorAction.FAIL_FAST, directive.action)
            assertFalse(directive.shouldRetry)
            assertFalse(directive.triggerAuthRefresh)
            assertFalse(directive.recommendOfflineNluFallback)
            assertEquals(CircuitState.CLOSED, directive.circuitState)
        }
        val state = governor.state.value
        assertEquals(CircuitState.CLOSED, state.circuitState)
        assertEquals(0, state.consecutiveFailures)
        assertEquals(4L, state.failedRequests)
        assertEquals(0L, state.retryCount)
        assertEquals(0L, state.authRefreshTriggers)
    }

    @Test
    fun governorOpenCircuitDeniesBeforeRequestWithOfflineFallback() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(4) { index -> governor.onHttpError(500, nowMs = 1_000L + index) }
        assertEquals(CircuitState.OPEN, governor.state.value.circuitState)
        val probeAt = governor.state.value.nextProbeAtMs!!

        val permit = governor.beforeRequest(nowMs = 2_000L)
        assertFalse(permit.allowed)
        assertEquals(RequestGate.CIRCUIT_OPEN, permit.gate)
        assertTrue(permit.recommendOfflineNluFallback)
        assertEquals(CircuitState.OPEN, permit.circuitState)
        assertEquals(probeAt - 2_000L, permit.waitMs)
    }

    @Test
    fun governorTransitionsToHalfOpenAfterCooldown() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(4) { governor.onHttpError(500, nowMs = 1_000L) }
        assertEquals(16_000L, governor.state.value.nextProbeAtMs)

        val stillOpen = governor.refresh(nowMs = 15_999L)
        assertEquals(CircuitState.OPEN, stillOpen.circuitState)
        assertTrue(stillOpen.recommendOfflineNluFallback)

        val halfOpen = governor.refresh(nowMs = 16_000L)
        assertEquals(CircuitState.HALF_OPEN, halfOpen.circuitState)
        assertFalse(halfOpen.recommendOfflineNluFallback)
        assertEquals(CircuitState.HALF_OPEN, governor.state.value.circuitState)
    }

    @Test
    fun governorHalfOpenAllowsSingleProbe() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(4) { governor.onHttpError(500, nowMs = 1_000L) }

        val probe = governor.beforeRequest(nowMs = 16_000L)
        assertTrue(probe.allowed)
        assertEquals(RequestGate.ALLOWED, probe.gate)
        assertEquals(CircuitState.HALF_OPEN, probe.circuitState)
        assertTrue(probe.isProbe)
        assertFalse(probe.recommendOfflineNluFallback)

        val concurrent = governor.beforeRequest(nowMs = 16_000L)
        assertFalse(concurrent.allowed)
        assertEquals(RequestGate.HALF_OPEN_PROBE_IN_FLIGHT, concurrent.gate)
        assertEquals(CircuitState.HALF_OPEN, concurrent.circuitState)
        assertTrue(concurrent.recommendOfflineNluFallback)
    }

    @Test
    fun governorHalfOpenSuccessClosesImmediately() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(4) { governor.onHttpError(500, nowMs = 1_000L) }
        val probe = governor.beforeRequest(nowMs = 16_000L)
        assertTrue(probe.isProbe)

        val closed = governor.onSuccess(statusCode = 200, nowMs = 16_000L)
        assertEquals(CircuitState.CLOSED, closed.circuitState)
        assertFalse(closed.recommendOfflineNluFallback)
        assertEquals(0, closed.consecutiveFailures)
        assertNull(closed.circuitOpenedAtMs)
        assertNull(closed.nextProbeAtMs)

        // Next request after pacer spacing is admitted normally, not as probe.
        val next = governor.beforeRequest(nowMs = 17_000L)
        assertTrue(next.allowed)
        assertEquals(CircuitState.CLOSED, next.circuitState)
        assertFalse(next.isProbe)
    }

    @Test
    fun governorHalfOpenFailureReopensCircuit() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(4) { governor.onHttpError(500, nowMs = 1_000L) }
        assertTrue(governor.beforeRequest(nowMs = 16_000L).isProbe)

        val reopened = governor.onHttpError(500, nowMs = 17_000L)
        assertEquals(GovernorAction.FALLBACK_OFFLINE, reopened.action)
        assertTrue(reopened.recommendOfflineNluFallback)
        val state = governor.state.value
        assertEquals(CircuitState.OPEN, state.circuitState)
        assertTrue(state.recommendOfflineNluFallback)
        assertEquals(5, state.consecutiveFailures)
        assertEquals(17_000L, state.circuitOpenedAtMs)
        assertEquals(32_000L, state.nextProbeAtMs)
    }

    @Test
    fun governorOpenCooldownHonorsLargeRetryAfterOn429() {
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(
                failureThreshold = 1,
                openCooldownMs = 15_000L,
            ),
            clockMs = { 0L },
            randomUnit = { 0.0 },
        )
        val directive = governor.onHttpError(
            statusCode = 429,
            headers = mapOf("Retry-After" to "60s"),
            nowMs = 5_000L,
        )
        assertEquals(GovernorAction.FALLBACK_OFFLINE, directive.action)
        assertEquals(60_000L, directive.retryDelayMs)
        val state = governor.state.value
        assertEquals(CircuitState.OPEN, state.circuitState)
        assertEquals(5_000L, state.circuitOpenedAtMs)
        assertEquals(65_000L, state.nextProbeAtMs)
        assertEquals(60_000L, state.lastRetryAfterMs)
    }

    @Test
    fun governor429ImposesPacerCooldown() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 0.0 },
        )
        governor.onHttpError(
            statusCode = 429,
            headers = mapOf("Retry-After" to "2s"),
            nowMs = 0L,
        )
        assertEquals(2_000L, governor.pacer.cooldownRemainingMs(0L))

        val paced = governor.beforeRequest(nowMs = 0L)
        assertFalse(paced.allowed)
        assertEquals(RequestGate.PACED, paced.gate)
        assertEquals(2_000L, paced.waitMs)

        val allowed = governor.beforeRequest(nowMs = 2_000L)
        assertTrue(allowed.allowed)
        assertEquals(RequestGate.ALLOWED, allowed.gate)
    }

    @Test
    fun governorOnSuccessResetsConsecutiveFailures() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 0.5 },
        )
        repeat(3) { index -> governor.onHttpError(500, nowMs = index * 10L) }
        assertEquals(3, governor.state.value.consecutiveFailures)

        val afterSuccess = governor.onSuccess(statusCode = 200, nowMs = 100L)
        assertEquals(0, afterSuccess.consecutiveFailures)
        assertEquals(CircuitState.CLOSED, afterSuccess.circuitState)

        val nextFailure = governor.onHttpError(500, nowMs = 200L)
        assertEquals(GovernorAction.RETRY, nextFailure.action)
        assertEquals(1, governor.state.value.consecutiveFailures)
        assertEquals(CircuitState.CLOSED, governor.state.value.circuitState)
    }

    @Test
    fun governorOnHttpResponseRoutesSuccessAndErrors() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 0.5 },
        )
        val ok = governor.onHttpResponse(
            statusCode = 200,
            promptTokens = 10,
            completionTokens = 5,
            nowMs = 0L,
        )
        assertEquals(GovernorAction.NONE, ok.action)
        assertEquals(CircuitState.CLOSED, ok.circuitState)
        assertEquals(1L, governor.state.value.successfulRequests)
        assertEquals(15L, governor.state.value.totalTokens)

        val error = governor.onHttpResponse(statusCode = 503, nowMs = 1L)
        assertEquals(GovernorAction.RETRY, error.action)
        assertTrue(error.shouldRetry)
        assertEquals(1L, governor.state.value.serverErrorCount)

        val auth = governor.onHttpResponse(statusCode = 401, nowMs = 2L)
        assertEquals(GovernorAction.REFRESH_AUTH, auth.action)
        assertTrue(auth.triggerAuthRefresh)
    }

    @Test
    fun governorOnHttpError2xxDelegatesToSuccess() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        val directive = governor.onHttpError(
            statusCode = 204,
            promptTokens = 7,
            completionTokens = 3,
            nowMs = 0L,
        )
        assertEquals(GovernorAction.NONE, directive.action)
        assertEquals(204, governor.state.value.lastHttpStatus)
        assertEquals(1L, governor.state.value.successfulRequests)
        assertEquals(10L, governor.state.value.totalTokens)
    }

    // -----------------------------------------------------------------------
    // OpenAiQuotaGovernor - pacer integration + headers
    // -----------------------------------------------------------------------

    @Test
    fun governorBeforeRequestPacesLocalRpm() {
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(requestsPerMinute = 60, tokensPerMinute = 0),
            clockMs = { 0L },
        )
        val first = governor.beforeRequest(nowMs = 0L)
        assertTrue(first.allowed)
        assertEquals(RequestGate.ALLOWED, first.gate)
        assertFalse(first.recommendOfflineNluFallback)

        val paced = governor.beforeRequest(nowMs = 0L)
        assertFalse(paced.allowed)
        assertEquals(RequestGate.PACED, paced.gate)
        assertEquals(1_000L, paced.waitMs)
        assertFalse(paced.recommendOfflineNluFallback)
        // Gate does not count as completed telemetry until an outcome arrives.
        assertEquals(0L, governor.state.value.totalRequests)

        val afterSpacing = governor.beforeRequest(nowMs = 1_000L)
        assertTrue(afterSpacing.allowed)
    }

    @Test
    fun governorBeforeRequestPacesLocalTokens() {
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(
                requestsPerMinute = 600,
                tokensPerMinute = 6_000,
                maxRequestBurst = 5,
                maxTokenBurst = 1_000,
            ),
            clockMs = { 0L },
        )
        assertTrue(governor.beforeRequest(estimatedTokens = 900, nowMs = 0L).allowed)

        val paced = governor.beforeRequest(estimatedTokens = 900, nowMs = 0L)
        assertFalse(paced.allowed)
        assertEquals(RequestGate.PACED, paced.gate)
        assertEquals(8_000L, paced.waitMs)
    }

    @Test
    fun governorOnSuccessExhaustedHeadersImposePacerCooldown() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        governor.onSuccess(
            statusCode = 200,
            headers = mapOf(
                "x-ratelimit-remaining-requests" to "0",
                "x-ratelimit-reset-requests" to "2s",
                "x-ratelimit-remaining-tokens" to "0",
                "x-ratelimit-reset-tokens" to "1s",
            ),
            nowMs = 0L,
        )
        // Max of the two reset delays is imposed.
        assertEquals(2_000L, governor.pacer.cooldownRemainingMs(0L))

        val paced = governor.beforeRequest(nowMs = 0L)
        assertFalse(paced.allowed)
        assertEquals(RequestGate.PACED, paced.gate)
        assertEquals(2_000L, paced.waitMs)
        assertTrue(governor.beforeRequest(nowMs = 2_000L).allowed)
    }

    @Test
    fun governorOnHeadersUpdatesSnapshotAndCooldown() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        val snapshot = governor.onHeaders(
            mapOf(
                "x-ratelimit-limit-requests" to "100",
                "x-ratelimit-remaining-requests" to "10",
                "x-ratelimit-reset-requests" to "1m30s",
            ),
            nowMs = 0L,
        )
        assertEquals(100, snapshot.limitRequests)
        assertEquals(10, snapshot.remainingRequests)
        assertEquals(90_000L, snapshot.resetRequestsMs)
        assertEquals(snapshot, governor.state.value.lastRateLimit)
        // Non-zero remaining does not block the pacer.
        assertEquals(0L, governor.pacer.cooldownRemainingMs(0L))

        val exhausted = governor.onHeaders(
            mapOf(
                "x-ratelimit-remaining-tokens" to "0",
                "x-ratelimit-reset-tokens" to "3s",
            ),
            nowMs = 0L,
        )
        assertTrue(exhausted.isTokensExhausted)
        assertEquals(3_000L, governor.pacer.cooldownRemainingMs(0L))
    }

    // -----------------------------------------------------------------------
    // OpenAiQuotaGovernor - resets + config validation
    // -----------------------------------------------------------------------

    @Test
    fun governorResetCircuitPreservesTelemetry() {
        val governor = OpenAiQuotaGovernor(clockMs = { 0L })
        repeat(4) { index -> governor.onHttpError(500, nowMs = index * 10L) }
        assertEquals(CircuitState.OPEN, governor.state.value.circuitState)

        governor.resetCircuit()
        val state = governor.state.value
        assertEquals(CircuitState.CLOSED, state.circuitState)
        assertFalse(state.recommendOfflineNluFallback)
        assertEquals(0, state.consecutiveFailures)
        assertNull(state.circuitOpenedAtMs)
        assertNull(state.nextProbeAtMs)
        assertEquals(4L, state.totalRequests)
        assertEquals(4L, state.failedRequests)
        assertEquals(4L, state.serverErrorCount)

        assertTrue(governor.beforeRequest(nowMs = 10L).allowed)
    }

    @Test
    fun governorResetSessionClearsEverything() {
        val governor = OpenAiQuotaGovernor(
            clockMs = { 0L },
            randomUnit = { 0.0 },
        )
        governor.beforeRequest(nowMs = 0L)
        governor.onHttpError(
            statusCode = 429,
            headers = mapOf("Retry-After" to "5s"),
            nowMs = 0L,
        )
        governor.recordUsage(promptTokens = 100, completionTokens = 50)
        assertTrue(governor.state.value.totalRequests > 0L)
        assertTrue(governor.state.value.estimatedCostUsd > 0.0)
        assertTrue(governor.pacer.cooldownRemainingMs(0L) > 0L)

        governor.resetSession()
        assertEquals(QuotaGovernorState(), governor.state.value)
        assertEquals(0L, governor.pacer.cooldownRemainingMs(0L))
        assertEquals(1.0, governor.pacer.availableRequests(0L), 1e-9)
        assertTrue(governor.beforeRequest(nowMs = 0L).allowed)
    }

    @Test
    fun governorConfigValidationRejectsInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(failureThreshold = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(openCooldownMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(requestsPerMinute = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(tokensPerMinute = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(maxRequestBurst = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(maxTokenBurst = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(backoffBaseMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(backoffMaxMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(promptUsdPerMillion = -1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuotaGovernorConfig(completionUsdPerMillion = Double.NaN)
        }
    }

    @Test
    fun governorBackoffForUsesInjectedRandomUnit() {
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(
                backoffBaseMs = 200L,
                backoffMaxMs = 1_000L,
            ),
            clockMs = { 0L },
            randomUnit = { 0.5 },
        )
        assertEquals(100L, governor.backoffFor(1))
        assertEquals(200L, governor.backoffFor(2))
        assertEquals(400L, governor.backoffFor(3))
        assertEquals(500L, governor.backoffFor(20))
        assertEquals(900L, governor.backoffFor(1, retryAfterMs = 900L))
    }
}
