package com.bloodaura.openai.perf

import com.bloodaura.openai.AuraToolDefinitions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiPromptCacheOptimizerTest {

    private fun toolSchema(name: String, description: String = "Test tool $name"): JsonObject =
        buildJsonObject {
            put("type", "function")
            put("name", name)
            put("description", description)
            put("parameters", buildJsonObject { put("type", "object") })
        }

    private fun sampleWorkspace(
        windows: List<String> = listOf("YouTube", "Spotify"),
        mode: String = "command_center",
        dimming: Int = 2,
        refreshHz: Int = 90,
    ) = PromptWorkspaceState(
        openWindows = windows,
        mode = mode,
        dimming = dimming,
        refreshHz = refreshHz,
    )

    // -----------------------------------------------------------------------
    // Stable prefix hashing
    // -----------------------------------------------------------------------

    @Test
    fun sha256HexMatchesKnownVectorsAndIsLowercaseHex() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            OpenAiPromptCacheOptimizer.sha256Hex(""),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            OpenAiPromptCacheOptimizer.sha256Hex("abc"),
        )
        val unicode = OpenAiPromptCacheOptimizer.sha256Hex("你好 Blood Aura")
        assertEquals(64, unicode.length)
        assertTrue(Regex("^[0-9a-f]{64}$").matches(unicode))
        assertEquals(unicode, OpenAiPromptCacheOptimizer.sha256Hex("你好 Blood Aura"))
    }

    @Test
    fun prefixFingerprintIsDeterministicAndChangesWithInstructionsOrTools() {
        val tools = JsonArray(listOf(toolSchema("open_app"), toolSchema("switch_mode")))
        val optimizer = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable system instructions",
            toolSchemas = tools,
        )
        assertEquals(64, optimizer.prefixFingerprint.length)
        assertTrue(Regex("^[0-9a-f]{64}$").matches(optimizer.prefixFingerprint))
        assertEquals(
            OpenAiPromptCacheOptimizer.sha256Hex(optimizer.stablePrefixText),
            optimizer.prefixFingerprint,
        )
        assertEquals(2, optimizer.toolCount)

        val same = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable system instructions",
            toolSchemas = tools,
        )
        assertEquals(optimizer.stablePrefixText, same.stablePrefixText)
        assertEquals(optimizer.prefixFingerprint, same.prefixFingerprint)

        val differentInstructions = OpenAiPromptCacheOptimizer(
            systemInstructions = "Different system instructions",
            toolSchemas = tools,
        )
        assertNotEquals(optimizer.prefixFingerprint, differentInstructions.prefixFingerprint)

        val differentTools = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable system instructions",
            toolSchemas = JsonArray(listOf(toolSchema("open_app"), toolSchema("switch_mode"), toolSchema("focus_window"))),
        )
        assertNotEquals(optimizer.prefixFingerprint, differentTools.prefixFingerprint)
        assertEquals(3, differentTools.toolCount)
    }

    @Test
    fun stablePrefixHashSurvivesDynamicWorkspaceMutations() {
        val optimizer = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable system instructions",
            toolSchemas = JsonArray(listOf(toolSchema("open_app"), toolSchema("switch_mode"))),
        )
        val base = sampleWorkspace()
        val first = optimizer.optimize(base)

        assertFalse(first.prefixHit)
        assertTrue(first.workspaceDelta.fullSnapshot)
        assertEquals(optimizer.prefixFingerprint, first.prefixHash)
        assertEquals(optimizer.stablePrefixText, first.stablePrefix)
        assertEquals("${first.stablePrefix}\n\n${first.deltaBlock}", first.prompt)
        assertTrue(first.prompt.startsWith(first.stablePrefix))
        assertTrue(first.prompt.endsWith(first.deltaBlock))

        val dimmingChanged = optimizer.optimize(base.copy(dimming = 5))
        val multiChanged = optimizer.optimize(
            base.copy(dimming = 5, mode = "hyper_gaming", openWindows = listOf("Netflix", "YouTube"), refreshHz = 120),
        )

        for (request in listOf(dimmingChanged, multiChanged)) {
            assertEquals(first.prefixHash, request.prefixHash)
            assertEquals(first.stablePrefix, request.stablePrefix)
            assertTrue(request.prefixHit)
            assertTrue(request.prompt.startsWith(first.stablePrefix + "\n\n"))
            assertEquals(
                first.stablePrefix,
                request.prompt.substring(0, first.stablePrefix.length),
            )
            assertFalse(request.workspaceDelta.fullSnapshot)
        }
        assertEquals(setOf("dimming"), dimmingChanged.workspaceDelta.changedFields)
        assertEquals(5, dimmingChanged.workspaceDelta.dimming)
        assertNotEquals(first.prompt, dimmingChanged.prompt)
        assertNotEquals(first.deltaBlock, dimmingChanged.deltaBlock)

        assertEquals(setOf("openWindows", "mode", "refreshHz"), multiChanged.workspaceDelta.changedFields)
        assertNull(multiChanged.workspaceDelta.dimming)
        assertEquals(listOf("Netflix", "YouTube"), multiChanged.workspaceDelta.openWindows)
    }

    // -----------------------------------------------------------------------
    // WorkspaceDeltaEncoder
    // -----------------------------------------------------------------------

    @Test
    fun firstTurnEmitsFullSnapshotThenOnlyChangedFields() {
        val encoder = WorkspaceDeltaEncoder()
        assertFalse(encoder.hasBaseline)
        assertNull(encoder.previousState())

        val state = sampleWorkspace(windows = listOf("Spotify", "YouTube"), dimming = 2)
        val first = encoder.encode(state)
        assertTrue(encoder.hasBaseline)
        assertEquals(state, encoder.previousState())
        assertTrue(first.fullSnapshot)
        assertEquals(listOf("Spotify", "YouTube"), first.openWindows)
        assertEquals("command_center", first.mode)
        assertEquals(2, first.dimming)
        assertEquals(90, first.refreshHz)
        assertEquals(
            setOf("openWindows", "mode", "dimming", "refreshHz"),
            first.changedFields,
        )
        assertFalse(first.isEmpty)

        val dimmingOnly = encoder.encode(state.copy(dimming = 4))
        assertFalse(dimmingOnly.fullSnapshot)
        assertNull(dimmingOnly.openWindows)
        assertNull(dimmingOnly.mode)
        assertEquals(4, dimmingOnly.dimming)
        assertNull(dimmingOnly.refreshHz)
        assertEquals(setOf("dimming"), dimmingOnly.changedFields)
        assertFalse(dimmingOnly.isEmpty)
        assertEquals("<workspace_delta>{\"dimming\":4}</workspace_delta>", WorkspaceDeltaEncoder.render(dimmingOnly))

        val modeOnly = encoder.encode(state.copy(dimming = 4, mode = "hyper_gaming"))
        assertFalse(modeOnly.fullSnapshot)
        assertNull(modeOnly.dimming)
        assertEquals("hyper_gaming", modeOnly.mode)
        assertEquals(setOf("mode"), modeOnly.changedFields)

        val windowsOnly = encoder.encode(
            state.copy(dimming = 4, mode = "hyper_gaming", openWindows = listOf("Maps", "Netflix")),
        )
        assertEquals(setOf("openWindows"), windowsOnly.changedFields)
        assertEquals(listOf("Maps", "Netflix"), windowsOnly.openWindows)

        val hzOnly = encoder.encode(
            state.copy(
                dimming = 4,
                mode = "hyper_gaming",
                openWindows = listOf("Maps", "Netflix"),
                refreshHz = 120,
            ),
        )
        assertEquals(setOf("refreshHz"), hzOnly.changedFields)
        assertEquals(120, hzOnly.refreshHz)

        val allChanged = encoder.encode(
            state.copy(
                dimming = 5,
                mode = "focus_pod",
                openWindows = listOf("Netflix"),
                refreshHz = 72,
            ),
        )
        assertEquals(
            setOf("openWindows", "mode", "dimming", "refreshHz"),
            allChanged.changedFields,
        )
        assertEquals(
            "<workspace_delta>{\"dimming\":5,\"mode\":\"focus_pod\",\"openWindows\":[\"Netflix\"],\"refreshHz\":72}</workspace_delta>",
            WorkspaceDeltaEncoder.render(allChanged),
        )

        val unchanged = encoder.encode(
            state.copy(
                dimming = 5,
                mode = "focus_pod",
                openWindows = listOf("Netflix"),
                refreshHz = 72,
            ),
        )
        assertTrue(unchanged.isEmpty)
        assertFalse(unchanged.fullSnapshot)
        assertEquals(emptySet<String>(), unchanged.changedFields)
        assertEquals("<workspace_delta>{}</workspace_delta>", WorkspaceDeltaEncoder.render(unchanged))
    }

    @Test
    fun deltaEncodingCutsDynamicTokensByAtLeastHalf() {
        val state = sampleWorkspace(
            windows = listOf("Chrome", "Maps", "Spotify", "YouTube"),
            dimming = 2,
            refreshHz = 90,
        )
        val fullBlock = WorkspaceDeltaEncoder.render(WorkspaceDelta.fullSnapshotOf(state))
        val deltaBlock = WorkspaceDeltaEncoder.render(
            WorkspaceDelta(fullSnapshot = false, dimming = 4),
        )

        // Single-field delta is well below half the full snapshot payload.
        assertTrue(
            "Expected delta block (${deltaBlock.length}) < half full snapshot (${fullBlock.length})",
            deltaBlock.length * 2 < fullBlock.length,
        )
        val fullTokens = TokenBudgetEstimator.estimateText(fullBlock)
        val deltaTokens = TokenBudgetEstimator.estimateText(deltaBlock)
        assertTrue(
            "Expected delta tokens ($deltaTokens) < half full snapshot tokens ($fullTokens)",
            deltaTokens * 2 < fullTokens,
        )

        val optimizer = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable system instructions",
            toolSchemas = JsonArray(listOf(toolSchema("open_app"))),
        )
        val first = optimizer.optimize(state)
        assertTrue(first.workspaceDelta.fullSnapshot)
        assertEquals(0, first.tokensSaved)
        assertEquals(fullTokens, first.fullSnapshotTokens)

        val second = optimizer.optimize(state.copy(dimming = 4))
        assertFalse(second.workspaceDelta.fullSnapshot)
        assertEquals(deltaTokens, second.deltaTokens)
        assertTrue(second.deltaTokens < second.fullSnapshotTokens / 2)
        assertTrue(second.tokensSaved > 0)
        assertTrue(
            "Expected at least 50% dynamic token reduction, got ${second.dynamicReductionPercent}",
            second.dynamicReductionPercent >= 50.0,
        )

        val unchanged = optimizer.optimize(state.copy(dimming = 4))
        assertTrue(unchanged.workspaceDelta.isEmpty)
        assertTrue(unchanged.deltaTokens < second.deltaTokens)
        assertTrue(unchanged.tokensSaved > second.tokensSaved)
        assertTrue(unchanged.dynamicReductionPercent >= 70.0)
    }

    @Test
    fun modeResetFallsBackToFullSnapshotAndExplicitResetClearsBaseline() {
        val encoder = WorkspaceDeltaEncoder()
        val gaming = PromptWorkspaceState(
            openWindows = listOf("Steam VR", "YouTube"),
            mode = "hyper_gaming",
            dimming = 4,
            refreshHz = 120,
        )
        assertTrue(encoder.encode(gaming).fullSnapshot)

        val incremental = encoder.encode(gaming.copy(dimming = 5))
        assertFalse(incremental.fullSnapshot)
        assertEquals(setOf("dimming"), incremental.changedFields)

        // Switching back to the default workspace mode resets the spatial
        // arrangement, so the encoder falls back to a complete snapshot.
        val modeReset = encoder.encode(gaming.copy(mode = "command_center", dimming = 5))
        assertTrue(modeReset.fullSnapshot)
        assertEquals(
            setOf("openWindows", "mode", "dimming", "refreshHz"),
            modeReset.changedFields,
        )
        assertEquals("command_center", modeReset.mode)
        assertEquals(listOf("Steam VR", "YouTube"), modeReset.openWindows)
        assertEquals(5, modeReset.dimming)
        assertEquals(120, modeReset.refreshHz)

        val afterResetIncremental = encoder.encode(
            gaming.copy(mode = "command_center", dimming = 5, refreshHz = 90),
        )
        assertFalse(afterResetIncremental.fullSnapshot)
        assertEquals(setOf("refreshHz"), afterResetIncremental.changedFields)

        val forced = encoder.encode(
            gaming.copy(mode = "command_center", dimming = 5, refreshHz = 90),
            forceFullSnapshot = true,
        )
        assertTrue(forced.fullSnapshot)
        assertEquals(
            setOf("openWindows", "mode", "dimming", "refreshHz"),
            forced.changedFields,
        )

        encoder.reset()
        assertFalse(encoder.hasBaseline)
        assertNull(encoder.previousState())
        val afterReset = encoder.encode(gaming)
        assertTrue(afterReset.fullSnapshot)
        assertEquals(listOf("Steam VR", "YouTube"), afterReset.openWindows)
        assertEquals("hyper_gaming", afterReset.mode)
        assertEquals(4, afterReset.dimming)
        assertEquals(120, afterReset.refreshHz)
    }

    @Test
    fun encoderCanonicalizesWindowsAndWorkspaceFields() {
        val encoder = WorkspaceDeltaEncoder()
        val raw = PromptWorkspaceState(
            openWindows = listOf(" YouTube ", "Spotify", "YouTube", "", "  ", "Chrome"),
            mode = "  COMMAND_CENTER  ",
            dimming = 99,
            refreshHz = -1,
        )
        val first = encoder.encode(raw)
        assertTrue(first.fullSnapshot)
        assertEquals(listOf("Chrome", "Spotify", "YouTube"), first.openWindows)
        assertEquals("command_center", first.mode)
        assertEquals(PromptWorkspaceState.MAX_DIMMING, first.dimming)
        assertEquals(PromptWorkspaceState.DEFAULT_REFRESH_HZ, first.refreshHz)

        // Same canonical workspace with different raw ordering is unchanged.
        val reordered = encoder.encode(
            PromptWorkspaceState(
                openWindows = listOf("YouTube", "Chrome", "Spotify"),
                mode = "command_center",
                dimming = 5,
                refreshHz = 90,
            ),
        )
        assertFalse(reordered.fullSnapshot)
        assertTrue(reordered.isEmpty)
        assertEquals(emptySet<String>(), reordered.changedFields)

        val negativeDimming = encoder.encode(
            PromptWorkspaceState(
                openWindows = listOf("Chrome", "Spotify", "YouTube"),
                mode = "",
                dimming = -3,
                refreshHz = 0,
            ),
        )
        assertFalse(negativeDimming.fullSnapshot)
        assertEquals(setOf("dimming"), negativeDimming.changedFields)
        assertEquals(0, negativeDimming.dimming)
    }

    // -----------------------------------------------------------------------
    // Tool-order canonicalization
    // -----------------------------------------------------------------------

    @Test
    fun toolSchemasAreSortedByNameAndPrefixIsOrderIndependent() {
        val original = OpenAiPromptCacheOptimizer(
            systemInstructions = AuraToolDefinitions.SYSTEM_PROMPT_BASE,
            toolSchemas = AuraToolDefinitions.toolsJson(),
        )
        assertEquals(24, original.toolCount)
        assertTrue(original.stablePrefixText.contains(AuraToolDefinitions.SYSTEM_PROMPT_BASE))
        assertTrue(original.stablePrefixText.contains("<aura_tools>"))

        val canonicalNames = OpenAiPromptCacheOptimizer
            .canonicalizeToolSchemas(AuraToolDefinitions.toolsJson())
            .map { (it as JsonObject).getValue("name").jsonPrimitive.content }
        assertEquals(24, canonicalNames.size)
        assertEquals(AuraToolDefinitions.toolNames().sorted(), canonicalNames)
        assertEquals(canonicalNames.sorted(), canonicalNames)

        val toolsSection = original.stablePrefixText.substringAfter("<aura_tools>")
        var previousIndex = -1
        for (name in canonicalNames) {
            val index = toolsSection.indexOf("\"name\":\"$name\"")
            assertTrue("Missing tool $name in canonical prefix", index > previousIndex)
            previousIndex = index
        }

        val reversed = OpenAiPromptCacheOptimizer(
            systemInstructions = AuraToolDefinitions.SYSTEM_PROMPT_BASE,
            toolSchemas = JsonArray(AuraToolDefinitions.toolsJson().reversed()),
        )
        assertEquals(original.stablePrefixText, reversed.stablePrefixText)
        assertEquals(original.prefixFingerprint, reversed.prefixFingerprint)
        assertEquals(24, reversed.toolCount)

        // Defaults wire in the same 24 Aura tools and the default English prompt.
        val defaultOptimizer = OpenAiPromptCacheOptimizer()
        assertEquals(24, defaultOptimizer.toolCount)
        assertTrue(defaultOptimizer.stablePrefixText.contains("Preferred response language: en."))
        val explicitDefault = OpenAiPromptCacheOptimizer(
            systemInstructions = AuraToolDefinitions.systemPrompt(),
            toolSchemas = AuraToolDefinitions.toolsJson(),
        )
        assertEquals(explicitDefault.prefixFingerprint, defaultOptimizer.prefixFingerprint)
    }

    @Test
    fun canonicalizeToolSchemasSortsNestedObjectKeysDeterministically() {
        val orderedA = buildJsonObject {
            put("type", "function")
            put("name", "beta_tool")
            put("description", "Beta")
            put("parameters", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("zeta", buildJsonObject { put("type", "string") })
                    put("alpha", buildJsonObject { put("type", "integer") })
                })
            })
        }
        val orderedB = buildJsonObject {
            put("parameters", buildJsonObject {
                put("properties", buildJsonObject {
                    put("alpha", buildJsonObject { put("type", "integer") })
                    put("zeta", buildJsonObject { put("type", "string") })
                })
                put("type", "object")
            })
            put("description", "Beta")
            put("name", "beta_tool")
            put("type", "function")
        }
        val alphaTool = toolSchema("alpha_tool")

        val canonicalA = OpenAiPromptCacheOptimizer.canonicalizeToolSchemas(
            JsonArray(listOf(orderedA, alphaTool)),
        )
        val canonicalB = OpenAiPromptCacheOptimizer.canonicalizeToolSchemas(
            JsonArray(listOf(alphaTool, orderedB)),
        )
        assertEquals(canonicalA.toString(), canonicalB.toString())
        assertEquals(
            listOf("alpha_tool", "beta_tool"),
            canonicalA.map { (it as JsonObject).getValue("name").jsonPrimitive.content },
        )

        val optimizerA = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable",
            toolSchemas = JsonArray(listOf(orderedA, alphaTool)),
        )
        val optimizerB = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable",
            toolSchemas = JsonArray(listOf(alphaTool, orderedB)),
        )
        assertEquals(optimizerA.stablePrefixText, optimizerB.stablePrefixText)
        assertEquals(optimizerA.prefixFingerprint, optimizerB.prefixFingerprint)
        assertEquals(2, optimizerA.toolCount)
    }

    @Test
    fun constructorValidationAndEmptyToolList() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenAiPromptCacheOptimizer(systemInstructions = "   \n\t")
        }
        val emptyTools = OpenAiPromptCacheOptimizer(
            systemInstructions = "System only",
            toolSchemas = JsonArray(emptyList()),
        )
        assertEquals(0, emptyTools.toolCount)
        assertEquals(
            OpenAiPromptCacheOptimizer.sha256Hex(emptyTools.stablePrefixText),
            emptyTools.prefixFingerprint,
        )
        val request = emptyTools.optimize(sampleWorkspace())
        assertTrue(request.workspaceDelta.fullSnapshot)
        assertEquals("<workspace_snapshot>{\"dimming\":2,\"mode\":\"command_center\",\"openWindows\":[\"Spotify\",\"YouTube\"],\"refreshHz\":90}</workspace_snapshot>", request.deltaBlock)
    }

    // -----------------------------------------------------------------------
    // Metrics
    // -----------------------------------------------------------------------

    @Test
    fun metricsAccuratelyTrackTurnsHitsSavingsAndRate() {
        val optimizer = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable system instructions",
            toolSchemas = JsonArray(listOf(toolSchema("open_app"), toolSchema("switch_mode"))),
        )
        val empty = optimizer.metrics()
        assertEquals(PromptCacheMetrics(), empty)
        assertEquals(0, empty.totalTurns)
        assertEquals(0, empty.stablePrefixHits)
        assertEquals(0, empty.estimatedTokensSaved)
        assertEquals(0.0, empty.hitRatePercent, 1e-9)
        assertEquals("", empty.lastPrefixHash)

        val states = listOf(
            sampleWorkspace(windows = listOf("YouTube"), dimming = 2, refreshHz = 90),
            sampleWorkspace(windows = listOf("YouTube"), dimming = 3, refreshHz = 90),
            sampleWorkspace(windows = listOf("Spotify", "YouTube"), dimming = 3, refreshHz = 90),
            sampleWorkspace(windows = listOf("Spotify", "YouTube"), mode = "focus_pod", dimming = 4, refreshHz = 90),
            sampleWorkspace(windows = listOf("Spotify", "YouTube"), mode = "focus_pod", dimming = 5, refreshHz = 90),
        )
        val requests = states.map { optimizer.optimize(it) }

        assertEquals(listOf(false, true, true, true, true), requests.map { it.prefixHit })
        assertEquals(0, requests.first().tokensSaved)
        assertTrue(requests[1].tokensSaved > 0)
        assertTrue(requests[2].tokensSaved > 0)
        assertTrue(requests[4].tokensSaved > 0)

        val metrics = optimizer.metrics()
        assertEquals(5, metrics.totalTurns)
        assertEquals(4, metrics.stablePrefixHits)
        assertEquals(80.0, metrics.hitRatePercent, 1e-9)
        assertEquals(optimizer.prefixFingerprint, metrics.lastPrefixHash)
        assertEquals(requests.sumOf { it.tokensSaved }, metrics.estimatedTokensSaved)
        assertTrue(metrics.estimatedTokensSaved > 0)

        // Forced full snapshot is still a prefix hit (prefix unchanged) but
        // saves no dynamic tokens on that turn.
        val forced = optimizer.optimize(states.last(), forceFullSnapshot = true)
        assertTrue(forced.prefixHit)
        assertTrue(forced.workspaceDelta.fullSnapshot)
        assertEquals(0, forced.tokensSaved)

        val afterForced = optimizer.metrics()
        assertEquals(6, afterForced.totalTurns)
        assertEquals(5, afterForced.stablePrefixHits)
        assertEquals(5.0 * 100.0 / 6.0, afterForced.hitRatePercent, 1e-9)
        assertEquals(metrics.estimatedTokensSaved, afterForced.estimatedTokensSaved)

        optimizer.resetWorkspaceBaseline()
        val afterBaselineReset = optimizer.optimize(states[1])
        assertTrue(afterBaselineReset.workspaceDelta.fullSnapshot)
        assertTrue(afterBaselineReset.prefixHit)
        assertEquals(0, afterBaselineReset.tokensSaved)
        val afterBaselineMetrics = optimizer.metrics()
        assertEquals(7, afterBaselineMetrics.totalTurns)
        assertEquals(6, afterBaselineMetrics.stablePrefixHits)
        assertEquals(metrics.estimatedTokensSaved, afterBaselineMetrics.estimatedTokensSaved)

        // Full reset clears metrics, baseline, and prefix tracking.
        optimizer.reset()
        assertEquals(PromptCacheMetrics(), optimizer.metrics())
        val afterReset = optimizer.optimize(states.first())
        assertFalse(afterReset.prefixHit)
        assertTrue(afterReset.workspaceDelta.fullSnapshot)
        val resetMetrics = optimizer.metrics()
        assertEquals(1, resetMetrics.totalTurns)
        assertEquals(0, resetMetrics.stablePrefixHits)
        assertEquals(0.0, resetMetrics.hitRatePercent, 1e-9)
        assertEquals(optimizer.prefixFingerprint, resetMetrics.lastPrefixHash)
        assertEquals(0, resetMetrics.estimatedTokensSaved)
    }

    @Test
    fun metricsAndOptimizedRequestRoundTripThroughSerialization() {
        val optimizer = OpenAiPromptCacheOptimizer(
            systemInstructions = "Stable system instructions",
            toolSchemas = JsonArray(listOf(toolSchema("open_app"))),
        )
        val state = sampleWorkspace()
        optimizer.optimize(state)
        val request = optimizer.optimize(state.copy(dimming = 4))
        val metrics = optimizer.metrics()

        val metricsJson = Json.encodeToString(PromptCacheMetrics.serializer(), metrics)
        assertTrue(metricsJson.contains("\"totalTurns\":2"))
        assertTrue(metricsJson.contains("\"stablePrefixHits\":1"))
        assertTrue(metricsJson.contains("\"estimatedTokensSaved\":"))
        assertTrue(metricsJson.contains("\"hitRatePercent\":50.0"))
        assertTrue(metricsJson.contains("\"lastPrefixHash\":\"${optimizer.prefixFingerprint}\""))
        assertEquals(
            metrics,
            Json.decodeFromString(PromptCacheMetrics.serializer(), metricsJson),
        )

        val requestJson = Json.encodeToString(PromptCacheRequest.serializer(), request)
        assertTrue(requestJson.contains("\"prefixHit\":true"))
        assertTrue(requestJson.contains("\"dimming\":4"))
        assertEquals(
            request,
            Json.decodeFromString(PromptCacheRequest.serializer(), requestJson),
        )
    }
}
