package com.bloodaura.openai.hardening

import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PalmMenuHand
import com.bloodaura.core.protocol.PuckTouchpadMode
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.openai.AuraToolDefinitions
import com.bloodaura.openai.InMemoryOpenAiTokenStore
import com.bloodaura.openai.OpenAiAuthConfig
import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.OpenAiLoginResult
import com.bloodaura.openai.OpenAiSubscriptionAuth
import com.bloodaura.openai.PkceHelper
import com.bloodaura.openai.agent.AgenticWorkflowPlanner
import com.bloodaura.openai.agent.ConfirmationMethod
import com.bloodaura.openai.agent.RiskLevel
import com.bloodaura.openai.agent.WorkflowPlanStatus
import com.bloodaura.openai.memory.ConversationCompactor
import com.bloodaura.openai.memory.ConversationCompactorConfig
import com.bloodaura.openai.memory.RollingSummaryBuilder
import com.bloodaura.openai.memory.ToolCallGroupPreserver
import com.bloodaura.openai.perf.TokenBudgetEstimator
import com.bloodaura.openai.plugins.CustomToolDefinition
import com.bloodaura.openai.plugins.CustomToolPluginRegistry
import com.bloodaura.openai.plugins.PluginManifestValidator
import com.bloodaura.openai.plugins.PluginRegistrationResult
import com.bloodaura.openai.plugins.ToolArgumentValidationResult
import com.bloodaura.openai.plugins.ToolArgumentValidator
import com.bloodaura.openai.plugins.ToolParamSpec
import com.bloodaura.openai.plugins.ToolParamType
import com.bloodaura.openai.plugins.ToolPluginManifest
import com.bloodaura.openai.resilience.CircuitState
import com.bloodaura.openai.resilience.GovernorAction
import com.bloodaura.openai.resilience.OpenAiQuotaGovernor
import com.bloodaura.openai.resilience.QuotaGovernorConfig
import com.bloodaura.openai.resilience.RequestGate
import com.bloodaura.openai.resilience.TokenBucketPacer
import com.bloodaura.openai.resilience.computeBackoffMs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

/**
 * Wave 11 security, resilience and agentic-safety audit suite.
 *
 * Exercises the public API surfaces of PKCE auth, quota governance,
 * workflow planning, plugin sandboxing and conversation compaction against
 * adversarial inputs and strict invariants.
 */
class OpenAiSecurityResilienceAuditTest {

    // =====================================================================
    // 1. RFC 7636 PKCE auth audit
    // =====================================================================

    @Test
    fun pkceVerifierMeetsRfc7636EntropyAndEncodingRequirements() {
        val verifier = PkceHelper.generateCodeVerifier()
        assertTrue("PKCE verifier must be at least 43 chars", verifier.length >= 43)
        assertTrue("PKCE verifier must be at most 128 chars", verifier.length <= 128)
        assertTrue(
            "PKCE verifier must be URL-safe base64",
            verifier.matches(Regex("^[A-Za-z0-9_-]+$")),
        )
        assertFalse("PKCE verifier must not contain base64 padding", verifier.contains('='))

        val challenge = PkceHelper.codeChallengeS256(verifier)
        assertFalse("S256 challenge must not contain base64 padding", challenge.contains('='))
        assertTrue(
            "S256 challenge must be URL-safe base64",
            challenge.matches(Regex("^[A-Za-z0-9_-]+$")),
        )
    }

    @Test
    fun pkceS256ChallengeMatchesIndependentSha256Calculation() {
        val verifier = PkceHelper.generateCodeVerifier()
        val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(expected, PkceHelper.codeChallengeS256(verifier))
        assertEquals(43, expected.length)
    }

    @Test
    fun pkceFiftyGeneratedChallengesAreUniqueAndIndependentlyVerifiable() {
        val challenges = HashSet<String>(100)
        val verifiers = HashSet<String>(100)
        val states = HashSet<String>(100)
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val sha256 = MessageDigest.getInstance("SHA-256")

        repeat(50) {
            val pair = PkceHelper.generate()
            assertTrue(pair.codeVerifier.length >= 43)
            assertFalse(pair.codeVerifier.contains('='))
            assertFalse(pair.codeChallenge.contains('='))
            assertFalse(pair.state.contains('='))
            assertEquals(
                encoder.encodeToString(sha256.digest(pair.codeVerifier.toByteArray(Charsets.US_ASCII))),
                pair.codeChallenge,
            )
            assertTrue("Duplicate verifier generated", verifiers.add(pair.codeVerifier))
            assertTrue("Duplicate challenge generated", challenges.add(pair.codeChallenge))
            assertTrue("Duplicate state generated", states.add(pair.state))
        }
        assertEquals(50, challenges.size)
        assertEquals(50, verifiers.size)
        assertEquals(50, states.size)
    }

    @Test
    fun oauthCallbackWithMismatchedStateIsRejectedForCsrfDefense() = runTest {
        val auth = OpenAiSubscriptionAuth(
            tokenStore = InMemoryOpenAiTokenStore(),
            loginTimeoutMs = 60_000L,
        )
        val authorizeUrlReady = CompletableDeferred<String>()
        val loginDeferred = async {
            auth.login(
                launchBrowser = { url -> authorizeUrlReady.complete(url) },
                redirectUri = OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI,
            )
        }

        val authorizeUrl = authorizeUrlReady.await()
        assertTrue(authorizeUrl.startsWith(OpenAiAuthConfig.AUTHORIZE_ENDPOINT))
        assertTrue(authorizeUrl.contains("code_challenge_method=S256"))
        assertTrue(authorizeUrl.contains("state="))

        val mismatched = auth.completeAuthorization(
            code = "authorization_code_that_must_not_be_exchanged",
            state = "attacker_supplied_state_value",
        )
        assertTrue(mismatched is OpenAiLoginResult.Failure)
        val failure = mismatched as OpenAiLoginResult.Failure
        assertTrue(
            "Expected CSRF state mismatch error, got: ${failure.message}",
            failure.message.contains("state mismatch", ignoreCase = true),
        )

        // Missing state must be rejected just as strictly.
        val loginOutcome = loginDeferred.await()
        assertTrue(loginOutcome is OpenAiLoginResult.Failure)
        assertTrue(auth.currentSession() == null)
    }

    @Test
    fun oauthCallbackWithMissingStateIsRejected() = runTest {
        val auth = OpenAiSubscriptionAuth(
            tokenStore = InMemoryOpenAiTokenStore(),
            loginTimeoutMs = 60_000L,
        )
        val authorizeUrlReady = CompletableDeferred<String>()
        val loginDeferred = async {
            auth.login(
                launchBrowser = { url -> authorizeUrlReady.complete(url) },
                redirectUri = OpenAiAuthConfig.CUSTOM_SCHEME_REDIRECT_URI,
            )
        }
        authorizeUrlReady.await()

        val missingState = auth.completeAuthorization(
            code = "authorization_code_without_state",
            state = null,
        )
        assertTrue(missingState is OpenAiLoginResult.Failure)
        assertTrue(
            (missingState as OpenAiLoginResult.Failure).message.contains("missing the state", ignoreCase = true),
        )
        assertTrue(loginDeferred.await() is OpenAiLoginResult.Failure)
    }

    // =====================================================================
    // 2. OpenAiQuotaGovernor storm stress
    // =====================================================================

    @Test
    fun quotaGovernor429BurstOpensBreakerCleanlyAtThreshold() {
        var now = 1_000L
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(
                failureThreshold = 3,
                openCooldownMs = 5_000L,
                requestsPerMinute = 600,
                maxRequestBurst = 10,
                backoffBaseMs = 100L,
                backoffMaxMs = 1_000L,
            ),
            clockMs = { now },
            randomUnit = { 0.5 },
        )

        val first = governor.onHttpError(429, nowMs = now)
        assertEquals(GovernorAction.RETRY, first.action)
        assertTrue(first.shouldRetry)
        assertEquals(CircuitState.CLOSED, first.circuitState)

        val second = governor.onHttpError(429, nowMs = now)
        assertEquals(GovernorAction.RETRY, second.action)
        assertEquals(CircuitState.CLOSED, governor.state.value.circuitState)

        val third = governor.onHttpError(429, nowMs = now)
        assertEquals(GovernorAction.FALLBACK_OFFLINE, third.action)
        assertFalse(third.shouldRetry)
        assertEquals(CircuitState.OPEN, third.circuitState)
        assertTrue(third.recommendOfflineNluFallback)

        val state = governor.state.value
        assertEquals(CircuitState.OPEN, state.circuitState)
        assertTrue(state.isCircuitOpen)
        assertTrue(state.recommendOfflineNluFallback)
        assertEquals(3, state.consecutiveFailures)
        assertEquals(3L, state.rateLimitHits)
        assertEquals(3L, state.failedRequests)
        assertNotNull(state.circuitOpenedAtMs)
        assertEquals(now + 5_000L, state.nextProbeAtMs)

        // Requests while OPEN are denied before consuming local quota.
        val denied = governor.beforeRequest(nowMs = now + 4_999L)
        assertFalse(denied.allowed)
        assertEquals(RequestGate.CIRCUIT_OPEN, denied.gate)
        assertEquals(1L, denied.waitMs)
        assertTrue(denied.recommendOfflineNluFallback)
        assertEquals(CircuitState.OPEN, denied.circuitState)
    }

    @Test
    fun retryAfterFloorExceedsBackoffMaxMsStrictly() {
        assertEquals(
            120_000L,
            computeBackoffMs(
                attempt = 1,
                retryAfterMs = 120_000L,
                baseMs = 100L,
                maxMs = 1_000L,
                randomUnit = 1.0,
            ),
        )

        var now = 0L
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(
                failureThreshold = 4,
                openCooldownMs = 5_000L,
                backoffBaseMs = 100L,
                backoffMaxMs = 1_000L,
                requestsPerMinute = 60,
                maxRequestBurst = 4,
            ),
            clockMs = { now },
            randomUnit = { 1.0 },
        )

        val directive = governor.onHttpError(
            statusCode = 429,
            headers = mapOf("Retry-After" to "120"),
            nowMs = now,
        )
        assertEquals(GovernorAction.RETRY, directive.action)
        assertEquals(120_000L, directive.retryDelayMs)
        assertEquals(120_000L, directive.retryAfterMs)
        assertEquals(120_000L, governor.state.value.lastRetryAfterMs)
        assertEquals(120_000L, governor.pacer.cooldownRemainingMs(now))

        val paced = governor.beforeRequest(nowMs = now + 1_000L)
        assertFalse(paced.allowed)
        assertEquals(RequestGate.PACED, paced.gate)
        assertEquals(119_000L, paced.waitMs)
    }

    @Test
    fun halfOpenProbeClosesBreakerOnSuccess() {
        var now = 0L
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(
                failureThreshold = 2,
                openCooldownMs = 5_000L,
                requestsPerMinute = 600,
                maxRequestBurst = 4,
            ),
            clockMs = { now },
            randomUnit = { 0.5 },
        )

        governor.onHttpError(503, nowMs = now)
        governor.onHttpError(503, nowMs = now)
        assertEquals(CircuitState.OPEN, governor.state.value.circuitState)

        // Still open just before cooldown expires.
        val early = governor.beforeRequest(nowMs = now + 4_999L)
        assertFalse(early.allowed)
        assertEquals(RequestGate.CIRCUIT_OPEN, early.gate)

        now += 5_000L
        val probe = governor.beforeRequest(nowMs = now)
        assertTrue(probe.allowed)
        assertTrue(probe.isProbe)
        assertEquals(CircuitState.HALF_OPEN, probe.circuitState)
        assertEquals(CircuitState.HALF_OPEN, governor.state.value.circuitState)

        // Only one probe may be in flight.
        val concurrent = governor.beforeRequest(nowMs = now)
        assertFalse(concurrent.allowed)
        assertEquals(RequestGate.HALF_OPEN_PROBE_IN_FLIGHT, concurrent.gate)
        assertEquals(CircuitState.HALF_OPEN, concurrent.circuitState)

        val closedState = governor.onSuccess(statusCode = 200, nowMs = now)
        assertEquals(CircuitState.CLOSED, closedState.circuitState)
        assertFalse(closedState.recommendOfflineNluFallback)
        assertEquals(0, closedState.consecutiveFailures)
        assertNull(closedState.nextProbeAtMs)
        assertEquals(CircuitState.CLOSED, governor.state.value.circuitState)
    }

    @Test
    fun halfOpenProbeFailureReopensBreakerAndExtendsCooldown() {
        var now = 0L
        val governor = OpenAiQuotaGovernor(
            config = QuotaGovernorConfig(
                failureThreshold = 2,
                openCooldownMs = 5_000L,
                requestsPerMinute = 600,
                maxRequestBurst = 4,
            ),
            clockMs = { now },
            randomUnit = { 0.5 },
        )

        governor.onHttpError(500, nowMs = now)
        governor.onHttpError(500, nowMs = now)
        assertEquals(CircuitState.OPEN, governor.state.value.circuitState)

        now = 5_000L
        val probe = governor.beforeRequest(nowMs = now)
        assertTrue(probe.allowed)
        assertTrue(probe.isProbe)
        assertEquals(CircuitState.HALF_OPEN, probe.circuitState)

        val failedProbe = governor.onHttpError(503, nowMs = now)
        assertEquals(GovernorAction.FALLBACK_OFFLINE, failedProbe.action)
        assertEquals(CircuitState.OPEN, failedProbe.circuitState)
        assertTrue(failedProbe.recommendOfflineNluFallback)

        val state = governor.state.value
        assertEquals(CircuitState.OPEN, state.circuitState)
        assertEquals(now + 5_000L, state.nextProbeAtMs)
        assertEquals(3, state.consecutiveFailures)

        // A fresh request cannot bypass the cooldown without another probe.
        val blocked = governor.beforeRequest(nowMs = now + 4_999L)
        assertFalse(blocked.allowed)
        assertEquals(RequestGate.CIRCUIT_OPEN, blocked.gate)
    }

    @Test
    fun tokenBucketNeverExposesNegativeTokensAndGatesExcessDemand() {
        var now = 0L
        val bucket = TokenBucketPacer(
            requestsPerMinute = 60_000,
            tokensPerMinute = 6_000,
            maxRequestBurst = 1,
            maxTokenBurst = 100,
            clockMs = { now },
        )

        assertEquals(100.0, bucket.availableTokens(now), 1e-9)

        // Request larger than the configured burst capacity: admitted once at
        // full capacity, but the exposed balance must clamp at zero.
        assertEquals(0L, bucket.acquire(estimatedTokens = 250, nowMs = now))
        val clamped = bucket.availableTokens(now)
        assertTrue("Available tokens must never be negative", clamped >= 0.0)
        assertEquals(0.0, clamped, 0.0)

        // While deficient, acquire returns a positive wait and consumes nothing.
        now += 1_000L
        val beforeWait = bucket.availableTokens(now)
        val wait = bucket.acquire(estimatedTokens = 10, nowMs = now)
        assertTrue("Expected positive wait while token deficit exists", wait > 0L)
        val afterWait = bucket.availableTokens(now)
        assertTrue(afterWait >= 0.0)
        assertTrue("Rejected acquire must not reduce tokens", afterWait >= beforeWait)

        // Advance past the deficit: bucket recovers but still never goes negative.
        now += wait + 1L
        val recovered = bucket.availableTokens(now)
        assertTrue(recovered >= 0.0)
        val admitted = bucket.acquire(estimatedTokens = 10, nowMs = now)
        assertEquals(0L, admitted)
        assertTrue(bucket.availableTokens(now) >= 0.0)
    }

    @Test
    fun tokenBucketRejectsOversizedRequestWithoutGoingNegative() {
        val bucket = TokenBucketPacer(
            requestsPerMinute = 600,
            tokensPerMinute = 6_000,
            maxRequestBurst = 1,
            maxTokenBurst = 50,
            clockMs = { 0L },
        )
        // Wait for a fresh instant is zero because the bucket starts full.
        assertEquals(0L, bucket.waitTimeMs(estimatedTokens = 40, nowMs = 0L))
        assertEquals(0L, bucket.acquire(estimatedTokens = 40, nowMs = 0L))
        val remaining = bucket.availableTokens(0L)
        assertTrue(remaining >= 0.0)
        assertEquals(10.0, remaining, 1e-9)

        // Next instant: request bucket still empty after a single burst slot,
        // so acquire must fail with a wait and leave the token balance intact.
        val wait = bucket.acquire(estimatedTokens = 5, nowMs = 1L)
        assertTrue(wait > 0L)
        assertTrue(bucket.availableTokens(1L) >= 0.0)
    }

    // =====================================================================
    // 3. AgenticWorkflowPlanner safety gates
    // =====================================================================

    @Test
    fun plannerRejectsEmptyAndOversizedPlans() {
        val planner = AgenticWorkflowPlanner()

        assertThrows(IllegalArgumentException::class.java) {
            planner.createPlan("empty", emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            planner.createPlan(
                "too long",
                List(11) { SetRefreshRateCommand(120) },
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            planner.planWorkflow(
                "way too long",
                List(25) { SetDisplayBrightnessCommand(50) },
            )
        }
        assertTrue(planner.state.value.plans.isEmpty())

        // Boundary: exactly 10 steps is permitted.
        val ten = planner.createPlan(
            "ten",
            List(10) { index ->
                if (index % 2 == 0) SetRefreshRateCommand(120) else SetDisplayBrightnessCommand(50)
            },
        )
        assertEquals(10, ten.stepCount)
    }

    @Test
    fun plannerHighRiskCloseAllRequiresConfirmationAndCannotExecuteUnconfirmed() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            goal = "close everything",
            commands = listOf(
                CloseAppCommand(closeAll = true),
                SetDisplayBrightnessCommand(40),
            ),
        )
        assertEquals(RiskLevel.HIGH, plan.riskLevel)
        assertTrue(plan.requiresConfirmation)
        assertTrue(planner.state.value.requiresConfirmation)
        assertFalse(planner.state.value.isConfirmed)

        val dispatched = mutableListOf<AuraCommand>()
        val executor: suspend (AuraCommand) -> AuraCommandResult = { command ->
            dispatched.add(command)
            AuraCommandResult(success = true, summary = "ok")
        }

        val blocked = planner.executePlan(plan.planId, commandExecutor = executor)
        assertFalse(blocked.success)
        assertTrue(blocked.awaitingConfirmation)
        assertEquals(WorkflowPlanStatus.AWAITING_CONFIRMATION, blocked.status)
        assertTrue(blocked.executedStepIndices.isEmpty())
        assertTrue("No command may dispatch without confirmation", dispatched.isEmpty())
        assertFalse(planner.state.value.canUndo)
        assertEquals(WorkflowPlanStatus.AWAITING_CONFIRMATION, planner.state.value.currentStatus)

        // Explicit voice or pinch confirmation is required before dispatch.
        assertTrue(planner.confirmPlan(plan.planId, ConfirmationMethod.VOICE))
        assertTrue(planner.state.value.isConfirmed)
        val executed = planner.executePlan(plan.planId, commandExecutor = executor)
        assertTrue(executed.success)
        assertEquals(WorkflowPlanStatus.COMPLETED, executed.status)
        assertEquals(2, dispatched.size)
    }

    @Test
    fun plannerTenStepExecutionAndUndoRestoreExactInitialWorkspaceFields() = runTest {
        val initial = AuraWorkspaceState()
        val planner = AgenticWorkflowPlanner(
            initialState = initial,
            clock = { 1_000L },
            idGenerator = { "audit" },
        )
        val commands = listOf(
            OpenAppCommand(target = "com.android.chrome"),
            SetElectrochromicDimmingCommand(level = 4),
            SetRefreshRateCommand(hz = 120),
            SetDisplayBrightnessCommand(percent = 35),
            AudioControlCommand(volumePercent = 55, mute = true),
            LaunchBloodXrWorldCommand(worldId = "blood-hunt", immersive = true),
            MutateXrSceneCommand(accentColorHex = "#00FF00", gridIntensity = 0.9f, ambientParticles = false),
            GamingProfileCommand(lowLatencyMode = true, fpsOverlay = false, crosshairHud = true),
            SetVoicePersonaCommand(voiceId = "oscar", speechRate = 1.3f, spatialCaptions = false),
            ToggleHandRaysCommand(
                raysVisible = false,
                palmMenuHand = PalmMenuHand.RIGHT,
                puckTouchpadMode = PuckTouchpadMode.SCROLL_WHEEL,
            ),
        )
        val plan = planner.createPlan("full workspace transform", commands)
        assertEquals(10, plan.steps.size)
        assertFalse(plan.requiresConfirmation)
        assertTrue("All selected commands should be reversible", plan.isFullyReversible)

        val forwardDispatched = mutableListOf<AuraCommand>()
        val executed = planner.executePlan(plan.planId, commandExecutor = { command ->
            forwardDispatched += command
            AuraCommandResult(success = true, summary = "ok ${command.name}")
        })
        assertTrue(executed.success)
        assertEquals(WorkflowPlanStatus.COMPLETED, executed.status)
        assertEquals(commands, forwardDispatched)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), executed.executedStepIndices)
        assertTrue(executed.undoEntryAdded)
        assertTrue(planner.state.value.canUndo)

        val undoDispatched = mutableListOf<AuraCommand>()
        val undoResult = planner.undo { command ->
            undoDispatched += command
            AuraCommandResult(success = true, summary = "undo ${command.name}")
        }
        assertTrue(undoResult.success)
        assertEquals(10, undoDispatched.size)
        assertFalse(planner.state.value.canUndo)
        assertTrue(planner.state.value.canRedo)

        val restored = planner.state.value.workspaceState
        // Revision is a monotonic event counter incremented by every simulated
        // command (10 forward + 10 inverse); every other field must match exactly.
        assertEquals(initial.revision + 20L, restored.revision)
        assertEquals(initial.copy(revision = restored.revision), restored)
        assertEquals(initial.copy(revision = restored.revision), planner.snapshotWorkspaceState())
        assertTrue(planner.state.value.workspaceState.windows.isEmpty())
    }

    @Test
    fun plannerHighRiskLoadAndVoiceCloneAlsoGated() = runTest {
        val planner = AgenticWorkflowPlanner()
        val loadPlan = planner.createPlan(
            "restore snapshot",
            listOf(
                com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand("morning"),
            ),
        )
        assertTrue(loadPlan.requiresConfirmation)
        assertEquals(RiskLevel.HIGH, loadPlan.riskLevel)

        val dispatched = mutableListOf<AuraCommand>()
        val result = planner.executePlan(loadPlan.planId) { command ->
            dispatched.add(command)
            AuraCommandResult(true, "ok")
        }
        assertFalse(result.success)
        assertTrue(result.awaitingConfirmation)
        assertTrue(dispatched.isEmpty())

        val clonePlan = planner.createPlan(
            "clone voice",
            listOf(
                com.bloodaura.core.protocol.StartVoiceCloneCommand("My Voice"),
            ),
        )
        assertTrue(clonePlan.requiresConfirmation)
        assertEquals(RiskLevel.HIGH, clonePlan.riskLevel)
    }

    // =====================================================================
    // 4. CustomToolPluginRegistry sandbox audit
    // =====================================================================

    private fun manifestWithTool(toolName: String): ToolPluginManifest = ToolPluginManifest(
        pluginId = "sandbox_plugin",
        version = "1.0.0",
        author = "audit",
        displayName = "Sandbox Plugin",
        permissions = emptySet(),
        tools = listOf(
            CustomToolDefinition(
                name = toolName,
                description = "Audit tool",
            ),
        ),
    )

    @Test
    fun all24CoreAuraCommandNamesAreReservedAndBlockedFromPluginOverride() {
        val coreNames = AuraToolDefinitions.toolNames()
        assertEquals(AuraToolDefinitions.COMMAND_COUNT, coreNames.size)
        assertEquals(24, coreNames.size)
        assertEquals(coreNames.toSet(), PluginManifestValidator.RESERVED_TOOL_NAMES)
        assertEquals(24, PluginManifestValidator.RESERVED_TOOL_NAMES.size)

        val registry = CustomToolPluginRegistry()
        for (coreName in coreNames) {
            val manifest = manifestWithTool(coreName)
            val validation = PluginManifestValidator.validate(manifest)
            assertFalse(
                "Core command '$coreName' must fail manifest validation",
                validation.isValid,
            )
            assertTrue(
                "Core command '$coreName' must report reserved-name error",
                validation.errors.any { it.contains("reserved", ignoreCase = true) },
            )

            val registration = registry.register(manifest, { _ -> "should never run" })
            assertTrue(
                "Core command '$coreName' must not register",
                registration is PluginRegistrationResult.Failure,
            )
            assertFalse(registry.isRegistered("sandbox_plugin"))
            assertTrue(registry.state.value.plugins.isEmpty())
        }
    }

    @Test
    fun maliciousPluginToolIdentifiersAreRejected() {
        val malicious = listOf(
            "../exec",
            "UPPER",
            "a",
            "a".repeat(60),
            "tool-with-dash",
            "tool with space",
            "tool\$name",
            "",
        )
        for (identifier in malicious) {
            val validation = PluginManifestValidator.validate(manifestWithTool(identifier))
            assertFalse(
                "Identifier '$identifier' must be rejected",
                validation.isValid,
            )
            assertTrue(
                "Identifier '$identifier' must report invalid tool name",
                validation.errors.any { it.contains("Invalid tool name", ignoreCase = true) },
            )
            assertFalse(PluginManifestValidator.TOOL_NAME_REGEX.matches(identifier))
        }

        val valid = PluginManifestValidator.validate(manifestWithTool("good_tool"))
        assertTrue(valid.isValid)
    }

    private fun argumentAuditTool(): CustomToolDefinition = CustomToolDefinition(
        name = "audit_tool",
        description = "Validates sandboxed arguments",
        parameters = listOf(
            ToolParamSpec(
                name = "code",
                type = ToolParamType.STRING,
                description = "Lowercase code",
                required = true,
                regex = "^[a-z0-9_]+$",
                maxLength = 16,
            ),
            ToolParamSpec(
                name = "count",
                type = ToolParamType.INTEGER,
                description = "Count",
                min = 1.0,
                max = 5.0,
                required = true,
            ),
            ToolParamSpec(
                name = "ratio",
                type = ToolParamType.NUMBER,
                description = "Ratio",
                min = 0.0,
                max = 1.0,
            ),
            ToolParamSpec(
                name = "enabled",
                type = ToolParamType.BOOLEAN,
                description = "Flag",
            ),
            ToolParamSpec(
                name = "mode",
                type = ToolParamType.ENUM,
                description = "Mode",
                enumValues = listOf("fast", "safe"),
            ),
            ToolParamSpec(
                name = "tags",
                type = ToolParamType.ARRAY,
                description = "Tags",
                itemType = ToolParamType.STRING,
                minItems = 1,
                maxItems = 3,
            ),
        ),
    )

    private fun parseJsonObject(json: String): JsonObject =
        Json.parseToJsonElement(json).jsonObject

    private fun assertInvalidArgs(
        result: ToolArgumentValidationResult,
        expectedFragment: String,
    ) {
        assertTrue("Expected Invalid result, got $result", result is ToolArgumentValidationResult.Invalid)
        val invalid = result as ToolArgumentValidationResult.Invalid
        assertTrue(
            "Expected error containing '$expectedFragment', got ${invalid.errors}",
            invalid.errors.any { it.contains(expectedFragment, ignoreCase = true) },
        )
    }

    @Test
    fun toolArgumentValidatorBlocksUnknownFieldsAndOutOfRangeNumbers() {
        val tool = argumentAuditTool()

        assertInvalidArgs(
            ToolArgumentValidator.validate(
                tool,
                parseJsonObject("""{"code":"ok","count":2,"unexpected":"injected"}"""),
            ),
            "Unknown argument 'unexpected'",
        )

        val valid = ToolArgumentValidator.validateJson(
            tool,
            """{"code":"ok_1","count":2,"ratio":0.5,"enabled":true,"mode":"safe","tags":["a","b"]}""",
        )
        assertTrue("Expected valid arguments, got $valid", valid is ToolArgumentValidationResult.Valid)
        assertEquals(
            parseJsonObject("""{"code":"ok_1","count":2,"ratio":0.5,"enabled":true,"mode":"safe","tags":["a","b"]}"""),
            (valid as ToolArgumentValidationResult.Valid).arguments,
        )

        for (badCount in listOf("0", "-1", "6", "999999999999999999999")) {
            assertInvalidArgs(
                ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":$badCount}"""),
                if (badCount.startsWith("999")) "outside the supported integer range" else "count",
            )
        }
        for (badRatio in listOf("-0.01", "1.01", "2", "-5")) {
            assertInvalidArgs(
                ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"ratio":$badRatio}"""),
                "ratio",
            )
        }
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(
                tool,
                """{"code":"ok","count":2,"tags":[]}""",
            ),
            "at least 1 items",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(
                tool,
                """{"code":"ok","count":2,"tags":["a","b","c","d"]}""",
            ),
            "at most 3 items",
        )
    }

    @Test
    fun toolArgumentValidatorBlocksRegexMismatchAndWrongScalarTypes() {
        val tool = argumentAuditTool()

        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"BAD NAME","count":2}"""),
            "does not match pattern",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"UPPER","count":2}"""),
            "does not match pattern",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"this_code_is_far_too_long","count":2}"""),
            "exceeds maxLength",
        )

        // Wrong scalar / container types must all fail strict checking.
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":42,"count":2}"""),
            "must be a string",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":"2"}"""),
            "must be an integer",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2.5}"""),
            "must be an integer",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"ratio":"0.5"}"""),
            "must be a finite number",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"enabled":"true"}"""),
            "must be a boolean",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"enabled":1}"""),
            "must be a boolean",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"mode":1}"""),
            "must be a string enum value",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"mode":"unknown"}"""),
            "must be one of",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"tags":"not_an_array"}"""),
            "must be an array",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"tags":[1,2]}"""),
            "must be a string",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2,"enabled":null}"""),
            "must not be null",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"count":2}"""),
            "Missing required argument 'code'",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """["not","an","object"]"""),
            "must be a JSON object",
        )
        assertInvalidArgs(
            ToolArgumentValidator.validateJson(tool, """{"code":"ok","count":2"""),
            "Invalid JSON arguments",
        )
    }

    @Test
    fun registryRejectsInvalidArgumentsBeforeInvokingHandler() = runTest {
        val tool = argumentAuditTool()
        val manifest = ToolPluginManifest(
            pluginId = "audited_plugin",
            version = "1.0.0",
            author = "audit",
            displayName = "Audited Plugin",
            tools = listOf(tool),
        )
        val registry = CustomToolPluginRegistry()
        var invocations = 0
        val registration = registry.register(manifest, { _ ->
            invocations++
            "should not run"
        })
        assertTrue(registration is PluginRegistrationResult.Success)

        val bad = registry.executeJson(
            pluginId = "audited_plugin",
            toolName = "audit_tool",
            argumentsJson = """{"code":"ok","count":2,"evil":true}""",
        )
        assertTrue(bad is com.bloodaura.openai.plugins.ToolExecutionResult.Failure)
        val failure = bad as com.bloodaura.openai.plugins.ToolExecutionResult.Failure
        assertEquals(com.bloodaura.openai.plugins.ToolFailureReason.INVALID_ARGUMENTS, failure.reason)
        assertEquals(0, invocations)
    }

    // =====================================================================
    // 5. ConversationCompactor integrity stress
    // =====================================================================

    private fun toolCallTurn(callId: String, name: String, argsJson: String = "{}"): OpenAiConversationTurn {
        val escapedArgs = argsJson
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return OpenAiConversationTurn(
            "function_call",
            "{\"type\":\"function_call\",\"call_id\":\"$callId\",\"name\":\"$name\",\"arguments\":\"$escapedArgs\"}",
        )
    }

    private fun toolResultTurn(callId: String, output: String = "ok"): OpenAiConversationTurn =
        OpenAiConversationTurn(
            "function_call_output",
            "{\"type\":\"function_call_output\",\"call_id\":\"$callId\",\"output\":\"$output\"}",
        )

    private fun buildHundredTurnInterleavedConversation(
        pinnedRules: OpenAiConversationTurn,
        pinnedPreference: OpenAiConversationTurn,
    ): List<OpenAiConversationTurn> {
        val turns = ArrayList<OpenAiConversationTurn>(100)
        turns += pinnedRules
        turns += pinnedPreference
        for (i in 0 until 32) {
            turns += OpenAiConversationTurn.user("Turn $i: check the workspace.")
            turns += toolCallTurn("call_$i", "open_app", "{\"target\":\"app_$i\"}")
            turns += toolResultTurn("call_$i", "{\"ok\":true}")
        }
        turns += toolCallTurn("call_32", "close_app", "{\"closeAll\":false}")
        turns += toolResultTurn("call_32", "{\"ok\":true}")
        return turns
    }

    private fun assertNoOrphanedToolCallIds(keptTurns: List<OpenAiConversationTurn>) {
        val requestCounts = HashMap<String, Int>()
        val resultCounts = HashMap<String, Int>()

        for (turn in keptTurns) {
            when {
                ToolCallGroupPreserver.isToolRequest(turn) -> {
                    val id = ToolCallGroupPreserver.extractCallId(turn)
                    assertNotNull("Kept tool request must carry a call_id: $turn", id)
                    requestCounts[id!!] = (requestCounts[id] ?: 0) + 1
                }
                ToolCallGroupPreserver.isToolResult(turn) -> {
                    val id = ToolCallGroupPreserver.extractCallId(turn)
                    assertNotNull("Kept tool result must carry a call_id: $turn", id)
                    resultCounts[id!!] = (resultCounts[id] ?: 0) + 1
                }
            }
        }

        val allIds = requestCounts.keys + resultCounts.keys
        for (id in allIds) {
            assertEquals(
                "Orphaned call_id '$id': requests=${requestCounts[id] ?: 0}, results=${resultCounts[id] ?: 0}",
                requestCounts[id] ?: 0,
                resultCounts[id] ?: 0,
            )
        }
    }

    @Test
    fun hundredTurnConversationCompactsWithoutOrphansAndRespectsTokenCap() {
        val pinnedRules = OpenAiConversationTurn(
            "system",
            "You are Aura. Follow spatial safety rules and never execute unconfirmed destructive actions.",
        )
        val pinnedPreference = OpenAiConversationTurn(
            "pinned",
            "Always remember: I prefer dark mode, spatial audio, and my favorite jazz playlist.",
        )
        val turns = buildHundredTurnInterleavedConversation(pinnedRules, pinnedPreference)
        assertEquals(100, turns.size)
        assertEquals(32 + 1, turns.count { ToolCallGroupPreserver.isToolRequest(it) })
        assertEquals(32 + 1, turns.count { ToolCallGroupPreserver.isToolResult(it) })

        val configs = listOf(
            ConversationCompactorConfig(
                maxContextTokens = 1_000,
                compactionThresholdRatio = 0.75,
                targetRatio = 0.45,
                minRecentTurns = 1,
                summaryTokenBudget = 80,
                maxSummaryItemsPerSection = 8,
                maxSummaryEntryChars = 120,
            ),
            ConversationCompactorConfig(
                maxContextTokens = 1_000,
                compactionThresholdRatio = 0.75,
                targetRatio = 0.45,
                minRecentTurns = 2,
                summaryTokenBudget = 80,
                maxSummaryItemsPerSection = 8,
                maxSummaryEntryChars = 120,
            ),
            ConversationCompactorConfig(
                maxContextTokens = 1_000,
                compactionThresholdRatio = 0.75,
                targetRatio = 0.45,
                minRecentTurns = 4,
                summaryTokenBudget = 80,
                maxSummaryItemsPerSection = 8,
                maxSummaryEntryChars = 120,
            ),
            ConversationCompactorConfig(
                maxContextTokens = 1_000,
                compactionThresholdRatio = 0.75,
                targetRatio = 0.45,
                minRecentTurns = 6,
                summaryTokenBudget = 80,
                maxSummaryItemsPerSection = 8,
                maxSummaryEntryChars = 120,
            ),
            ConversationCompactorConfig(
                maxContextTokens = 900,
                compactionThresholdRatio = 0.6,
                targetRatio = 0.4,
                minRecentTurns = 4,
                summaryTokenBudget = 64,
                maxSummaryItemsPerSection = 6,
                maxSummaryEntryChars = 64,
            ),
        )

        for (config in configs) {
            val compactor = ConversationCompactor(config)
            assertTrue(compactor.shouldCompact(turns))
            val result = compactor.maybeCompact(turns)
            assertNotNull("Expected compaction for config=$config", result)
            val compaction = result!!

            assertTrue("Compaction must evict turns", compaction.didCompact)
            assertTrue("Compaction must not evict 100% of the conversation", compaction.keptTurns.isNotEmpty())
            assertTrue(
                "tokensAfter=${compaction.tokensAfter} exceeded maxContextTokens=${config.maxContextTokens}",
                compaction.tokensAfter <= config.maxContextTokens,
            )
            assertTrue(
                "tokensAfter=${compaction.tokensAfter} exceeded targetTokens=${compactor.targetTokens}",
                compaction.tokensAfter <= compactor.targetTokens,
            )
            assertEquals(
                TokenBudgetEstimator.estimateHistory(compaction.keptTurns) +
                    compactor.estimateSummaryTokens(compaction.summaryBlock),
                compaction.tokensAfter,
            )
            assertTrue(
                "Summary must stay within its token budget",
                compactor.estimateSummaryTokens(compaction.summaryBlock) <= config.summaryTokenBudget,
            )

            // Pinned turns (including the user preference memory) are preserved verbatim.
            assertEquals(pinnedRules, compaction.keptTurns.first())
            assertTrue(compaction.keptTurns.contains(pinnedPreference))
            assertEquals(pinnedPreference, compaction.keptTurns[1])
            assertEquals(
                "Pinned preference must not be folded away",
                1,
                compaction.keptTurns.count { it == pinnedPreference },
            )

            // Kept turns must stay in original chronological order.
            val originalIndices = compaction.keptTurns.map { kept ->
                turns.indexOfFirst { it == kept }
            }
            assertTrue(originalIndices.all { it >= 0 })
            assertEquals(originalIndices.sorted(), originalIndices)

            // No orphaned request or result call_id at the compaction boundary.
            assertNoOrphanedToolCallIds(compaction.keptTurns)
            // Also verify relative to the full 100-turn input: every call_id in
            // keptTurns has exactly matching request and result counts.
            val keptIds = compaction.keptTurns
                .filter { ToolCallGroupPreserver.isToolTurn(it) }
                .mapNotNull { ToolCallGroupPreserver.extractCallId(it) }
            assertTrue(keptIds.isNotEmpty())
            assertTrue(compaction.tokensBefore > compaction.tokensAfter)
        }
    }

    @Test
    fun rollingCompactionAcrossSuccessivePassesPreservesPinsAndToolPairs() {
        val pinned = OpenAiConversationTurn("system", "Always prefer safety confirmations.")
        val turns = buildHundredTurnInterleavedConversation(
            pinnedRules = pinned,
            pinnedPreference = OpenAiConversationTurn("pinned", "Remember: favorite workspace is Focus Pod."),
        )
        val compactor = ConversationCompactor(
            ConversationCompactorConfig(
                maxContextTokens = 900,
                compactionThresholdRatio = 0.65,
                targetRatio = 0.4,
                minRecentTurns = 4,
                summaryTokenBudget = 72,
                maxSummaryItemsPerSection = 6,
                maxSummaryEntryChars = 96,
            ),
        )

        val first = compactor.compact(turns, force = true)
        assertNoOrphanedToolCallIds(first.keptTurns)
        assertTrue(first.summaryBlock.contains(RollingSummaryBuilder.SUMMARY_OPEN_TAG))

        // Feed the compacted tail back plus fresh turns and re-compact.
        val appended = first.keptTurns + buildList {
            for (i in 33 until 45) {
                add(OpenAiConversationTurn.user("Follow-up $i: open panel and remember jazz."))
                add(toolCallTurn("call_$i", "open_app", "{\"target\":\"app_$i\"}"))
                add(toolResultTurn("call_$i", "{\"ok\":true}"))
            }
        }
        val second = compactor.compact(appended, previousSummary = first.summaryBlock, force = true)
        assertNoOrphanedToolCallIds(second.keptTurns)
        assertEquals(pinned, second.keptTurns.first())
        assertTrue(second.tokensAfter <= compactor.targetTokens)
        assertTrue(second.tokensAfter <= 900)
        val summaryTokens = compactor.estimateSummaryTokens(second.summaryBlock)
        assertTrue(summaryTokens <= 72)
        assertTrue(compactor.stats.totalCompactions >= 2)
    }
}
