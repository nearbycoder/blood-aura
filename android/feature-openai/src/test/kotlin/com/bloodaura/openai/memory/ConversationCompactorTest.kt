package com.bloodaura.openai.memory

import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.perf.TokenBudgetEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationCompactorTest {

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun user(text: String) = OpenAiConversationTurn.user(text)

    private fun assistant(text: String) = OpenAiConversationTurn.assistant(text)

    private fun system(text: String) = OpenAiConversationTurn("system", text)

    private fun toolCall(callId: String, name: String, argsJson: String = "{}"): OpenAiConversationTurn {
        val escapedArgs = argsJson
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return OpenAiConversationTurn(
            "function_call",
            "{\"type\":\"function_call\",\"call_id\":\"$callId\",\"name\":\"$name\",\"arguments\":\"$escapedArgs\"}",
        )
    }

    private fun toolResult(callId: String, output: String = "{\"ok\":true}"): OpenAiConversationTurn =
        OpenAiConversationTurn(
            "function_call_output",
            "{\"type\":\"function_call_output\",\"call_id\":\"$callId\",\"output\":\"$output\"}",
        )

    private fun testConfig(
        maxContextTokens: Int = 400,
        thresholdRatio: Double = 0.75,
        targetRatio: Double = 0.45,
        minRecentTurns: Int = 4,
        summaryTokenBudget: Int = 80,
        maxItems: Int = 8,
        maxChars: Int = 120,
    ) = ConversationCompactorConfig(
        maxContextTokens = maxContextTokens,
        compactionThresholdRatio = thresholdRatio,
        targetRatio = targetRatio,
        minRecentTurns = minRecentTurns,
        summaryTokenBudget = summaryTokenBudget,
        maxSummaryItemsPerSection = maxItems,
        maxSummaryEntryChars = maxChars,
    )

    private fun chatHistory(
        pairs: Int,
        text: String = "We discussed spatial panels and layouts in the workspace today.",
        startAt: Int = 0,
    ): List<OpenAiConversationTurn> {
        val out = ArrayList<OpenAiConversationTurn>(pairs * 2)
        for (i in startAt until startAt + pairs) {
            out.add(user("Turn $i: $text"))
            out.add(assistant("Reply $i: $text"))
        }
        return out
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var index = haystack.indexOf(needle)
        while (index >= 0) {
            count++
            index = haystack.indexOf(needle, index + needle.length)
        }
        return count
    }

    private fun assertNoOrphanToolResults(turns: List<OpenAiConversationTurn>) {
        val requestIds = turns
            .filter { ToolCallGroupPreserver.isToolRequest(it) }
            .mapNotNull { ToolCallGroupPreserver.extractCallId(it) }
            .toSet()
        for (turn in turns) {
            if (!ToolCallGroupPreserver.isToolResult(turn)) continue
            val id = ToolCallGroupPreserver.extractCallId(turn)
            if (id != null) {
                assertTrue("Orphan tool result without request for id=$id", id in requestIds)
            } else {
                assertTrue(
                    "Unidentified tool result should not survive alone",
                    turns.any { ToolCallGroupPreserver.isToolRequest(it) },
                )
            }
        }
    }

    // -----------------------------------------------------------------------
    // TurnImportanceScorer
    // -----------------------------------------------------------------------

    @Test
    fun scorerPinnedSystemTurnScoresOne() {
        val scorer = TurnImportanceScorer()
        val importance = scorer.scoreTurn(system("You are Aura."), 0, 10)
        assertEquals(1.0, importance.score, 1e-9)
        assertTrue(importance.signals.contains(ImportanceSignal.PINNED_ROLE))
    }

    @Test
    fun scorerDeveloperRoleIsPinned() {
        val scorer = TurnImportanceScorer()
        val importance = scorer.scoreTurn(OpenAiConversationTurn("developer", "Rules"), 3, 10)
        assertEquals(1.0, importance.score, 1e-9)
        assertTrue(importance.signals.contains(ImportanceSignal.PINNED_ROLE))
    }

    @Test
    fun scorerPinnedRoleVariantIsPinned() {
        val scorer = TurnImportanceScorer()
        val importance = scorer.scoreTurn(OpenAiConversationTurn(" PINNED ", "memory"), 0, 1)
        assertEquals(1.0, importance.score, 1e-9)
        assertTrue(importance.signals.contains(ImportanceSignal.PINNED_ROLE))
    }

    @Test
    fun scorerNormalRecentTurnHasRecencySignal() {
        val scorer = TurnImportanceScorer()
        val importance = scorer.scoreTurn(user("Hello there"), 9, 10)
        assertTrue(importance.score > 0.0)
        assertTrue(importance.score <= 1.0)
        assertTrue(importance.signals.contains(ImportanceSignal.RECENCY))
        assertFalse(importance.signals.contains(ImportanceSignal.PINNED_ROLE))
    }

    @Test
    fun scorerOlderTurnsDecayBelowNewerTurns() {
        val scorer = TurnImportanceScorer()
        val turns = (0 until 12).map { user("Plain message $it") }
        val scores = scorer.score(turns)
        for (i in 0 until scores.size - 1) {
            assertTrue("Older turn $i should score <= newer", scores[i] <= scores[i + 1])
        }
        assertTrue(scores.first() < scores.last())
    }

    @Test
    fun scorerRecencyHalvesAtHalfLife() {
        val scorer = TurnImportanceScorer(recencyHalfLife = 4.0, recencyWeight = 0.4)
        val newest = scorer.scoreTurn(user("same text"), 4, 5).score
        val oneHalfLifeOld = scorer.scoreTurn(user("same text"), 0, 5).score
        assertEquals(0.4, newest, 1e-9)
        assertEquals(0.2, oneHalfLifeOld, 1e-9)
    }

    @Test
    fun scorerPreferenceMarkersEachAddSignal() {
        val scorer = TurnImportanceScorer()
        val markers = listOf("I always use dark panels", "I prefer tea", "remember my layout", "my favorite mode")
        markers.forEach { text ->
            val result = scorer.scoreTurn(user(text), 5, 10)
            assertTrue("Expected preference signal for: $text", result.signals.contains(ImportanceSignal.PREFERENCE_OR_FACT))
        }
    }

    @Test
    fun scorerPreferenceMarkersAreCaseInsensitive() {
        val scorer = TurnImportanceScorer()
        val result = scorer.scoreTurn(user("ALWAYS keep the HUD on the right"), 5, 10)
        assertTrue(result.signals.contains(ImportanceSignal.PREFERENCE_OR_FACT))
    }

    @Test
    fun scorerPreferenceMarkerDoesNotMatchSubstring() {
        val scorer = TurnImportanceScorer()
        val result = scorer.scoreTurn(user("That is preferably not relevant"), 5, 10)
        assertFalse(result.signals.contains(ImportanceSignal.PREFERENCE_OR_FACT))
    }

    @Test
    fun scorerPreferenceIncreasesScoreOverPlainTurn() {
        val scorer = TurnImportanceScorer()
        val plain = scorer.scoreTurn(user("Open the panel"), 4, 10).score
        val pref = scorer.scoreTurn(user("Remember I always prefer dark mode"), 4, 10).score
        assertTrue(pref > plain)
    }

    @Test
    fun scorerToolRequestTurnGetsToolSignal() {
        val scorer = TurnImportanceScorer()
        val result = scorer.scoreTurn(toolCall("call_1", "open_app"), 2, 10)
        assertTrue(result.signals.contains(ImportanceSignal.TOOL_ACTIVITY))
        assertTrue(result.score > 0.4)
    }

    @Test
    fun scorerToolResultTurnGetsToolSignal() {
        val scorer = TurnImportanceScorer()
        val result = scorer.scoreTurn(toolResult("call_1"), 2, 10)
        assertTrue(result.signals.contains(ImportanceSignal.TOOL_ACTIVITY))
    }

    @Test
    fun scorerErrorMarkerAddsErrorSignal() {
        val scorer = TurnImportanceScorer()
        val result = scorer.scoreTurn(assistant("The app open failed with an error"), 5, 10)
        assertTrue(result.signals.contains(ImportanceSignal.ERROR_OR_RECOVERY))
    }

    @Test
    fun scorerRecoveryMarkerAddsErrorSignal() {
        val scorer = TurnImportanceScorer()
        val result = scorer.scoreTurn(assistant("Recovered and retried successfully"), 5, 10)
        assertTrue(result.signals.contains(ImportanceSignal.ERROR_OR_RECOVERY))
    }

    @Test
    fun scorerScoreIsClampedToUnitInterval() {
        val scorer = TurnImportanceScorer(
            toolWeight = 0.9,
            preferenceWeight = 0.9,
            errorRecoveryWeight = 0.9,
            recencyWeight = 0.9,
        )
        val result = scorer.scoreTurn(
            OpenAiConversationTurn(
                "function_call",
                "{\"call_id\":\"call_1\",\"output\":\"failed\",\"text\":\"remember always\"}",
            ),
            9,
            10,
        )
        assertTrue(result.score in 0.0..1.0)
        assertEquals(1.0, result.score, 1e-9)
    }

    @Test
    fun scorerScoreAllMatchesTurnCountAndBounds() {
        val scorer = TurnImportanceScorer()
        val turns = listOf(user("hi"), assistant("hello"), toolCall("call_1", "dim"), system("rules"))
        val all = scorer.scoreAll(turns)
        assertEquals(turns.size, all.size)
        all.forEach { assertTrue(it.score in 0.0..1.0) }
        assertEquals(turns.size, scorer.score(turns).size)
    }

    @Test
    fun scorerEmptyHistoryReturnsEmptyScores() {
        val scorer = TurnImportanceScorer()
        assertTrue(scorer.scoreAll(emptyList()).isEmpty())
        assertTrue(scorer.score(emptyList()).isEmpty())
    }

    @Test
    fun scorerCustomZeroWeightsGiveZeroForPlainTurn() {
        val scorer = TurnImportanceScorer(
            recencyWeight = 0.0,
            toolWeight = 0.0,
            preferenceWeight = 0.0,
            errorRecoveryWeight = 0.0,
        )
        val result = scorer.scoreTurn(user("plain"), 0, 1)
        assertEquals(0.0, result.score, 1e-9)
    }

    @Test
    fun scorerImportanceFlagReflectsThreshold() {
        val high = TurnImportance(score = 0.9, signals = emptySet())
        val low = TurnImportance(score = 0.2, signals = emptySet())
        assertTrue(high.isImportant)
        assertFalse(low.isImportant)
    }

    @Test
    fun scorerRejectsNonPositiveHalfLife() {
        assertThrows(IllegalArgumentException::class.java) {
            TurnImportanceScorer(recencyHalfLife = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TurnImportanceScorer(recencyHalfLife = -2.0)
        }
    }

    @Test
    fun scorerRejectsNegativeWeights() {
        assertThrows(IllegalArgumentException::class.java) {
            TurnImportanceScorer(toolWeight = -0.1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TurnImportanceScorer(recencyWeight = -1.0)
        }
    }

    // -----------------------------------------------------------------------
    // ToolCallGroupPreserver
    // -----------------------------------------------------------------------

    @Test
    fun groupTurnsPairsMatchingCallIdsAcrossParallelCalls() {
        val turns = listOf(
            toolCall("call_1", "open_app"),
            toolCall("call_2", "set_volume"),
            toolResult("call_1"),
            toolResult("call_2"),
        )
        val groups = ToolCallGroupPreserver.groupTurns(turns)
        assertEquals(2, groups.size)
        val pair1 = groups.first { it.callId == "call_1" }
        val pair2 = groups.first { it.callId == "call_2" }
        assertEquals(listOf(0, 2), pair1.indices)
        assertEquals(listOf(1, 3), pair2.indices)
        assertTrue(groups.all { it.kind == TurnGroupKind.TOOL_GROUP })
    }

    @Test
    fun groupTurnsPairsAdjacentToolTurnsWithoutCallIds() {
        val turns = listOf(
            OpenAiConversationTurn("function_call", "open_app {\"app\":\"YouTube\"}"),
            OpenAiConversationTurn("function_call_output", "ok"),
        )
        val groups = ToolCallGroupPreserver.groupTurns(turns)
        assertEquals(1, groups.size)
        assertEquals(listOf(0, 1), groups.single().indices)
        assertEquals(TurnGroupKind.TOOL_GROUP, groups.single().kind)
    }

    @Test
    fun extractCallIdSupportsJsonAndKeyValueForms() {
        assertEquals(
            "call_a",
            ToolCallGroupPreserver.extractCallId(toolCall("call_a", "open_app")),
        )
        assertEquals(
            "call_b",
            ToolCallGroupPreserver.extractCallId(
                OpenAiConversationTurn("tool_result", "{\"tool_call_id\":\"call_b\"}"),
            ),
        )
        assertEquals(
            "call_c",
            ToolCallGroupPreserver.extractCallId(OpenAiConversationTurn("tool", "call_id=call_c")),
        )
        assertEquals(
            "call_d",
            ToolCallGroupPreserver.extractCallId(
                OpenAiConversationTurn("function_call", "{\"id\":\"call_d\",\"name\":\"x\"}"),
            ),
        )
        assertNull(ToolCallGroupPreserver.extractCallId(user("no id here")))
    }

    @Test
    fun groupTurnsKeepsRequestWithoutResultAtomic() {
        val turns = listOf(toolCall("call_1", "open_app"), user("next"))
        val groups = ToolCallGroupPreserver.groupTurns(turns)
        assertEquals(2, groups.size)
        assertEquals(listOf(0), groups[0].indices)
        assertEquals("call_1", groups[0].callId)
    }

    @Test
    fun groupTurnsKeepsLoneResultAtomic() {
        val turns = listOf(user("hi"), toolResult("call_orphan"), assistant("ok"))
        val groups = ToolCallGroupPreserver.groupTurns(turns)
        assertEquals(3, groups.size)
        assertEquals(listOf(1), groups[1].indices)
        assertTrue(ToolCallGroupPreserver.isToolResult(turns[1]))
    }

    @Test
    fun groupTurnsMarksPinnedTurnsAsSystemGroups() {
        val turns = listOf(system("rules"), user("hi"))
        val groups = ToolCallGroupPreserver.groupTurns(turns)
        assertEquals(TurnGroupKind.SYSTEM, groups[0].kind)
        assertEquals(TurnGroupKind.REGULAR, groups[1].kind)
    }

    @Test
    fun groupTurnsEmptyHistoryProducesNoGroups() {
        assertTrue(ToolCallGroupPreserver.groupTurns(emptyList()).isEmpty())
    }

    @Test
    fun groupTurnsCoversEveryIndexExactlyOnce() {
        val turns = listOf(
            system("rules"),
            user("open youtube"),
            toolCall("call_1", "open_app"),
            toolResult("call_1"),
            toolCall("call_2", "dim"),
            assistant("done"),
            toolResult("call_3"),
        )
        val groups = ToolCallGroupPreserver.groupTurns(turns)
        val all = groups.flatMap { it.indices }.sorted()
        assertEquals(turns.indices.toList(), all)
    }

    // -----------------------------------------------------------------------
    // RollingSummaryBuilder
    // -----------------------------------------------------------------------

    @Test
    fun summaryBuilderEmptyInputReturnsEmptyBlock() {
        val builder = RollingSummaryBuilder()
        val result = builder.build("", emptyList())
        assertTrue(result.isEmpty)
        assertEquals("", result.block)
        assertEquals(0, result.tokens)
        assertTrue(result.sections.isEmpty)
    }

    @Test
    fun summaryBuilderExtractsPreferencesWithHeading() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(user("Remember I always prefer dark mode."), assistant("Got it.")),
        )
        assertTrue(result.sections.preferences.isNotEmpty())
        assertTrue(result.block.contains(RollingSummaryBuilder.HEADING_PREFERENCES))
        assertTrue(result.block.contains("dark mode"))
    }

    @Test
    fun summaryBuilderDeduplicatesPreferencesCaseInsensitively() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(
                user("Always prefer dark mode"),
                user("always prefer dark mode!"),
                user("ALWAYS prefer DARK MODE."),
            ),
        )
        assertEquals(1, result.sections.preferences.size)
    }

    @Test
    fun summaryBuilderExtractsToolActionsWithStatusAndArgs() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(
                toolCall("call_1", "open_app", "{\"app\":\"YouTube\",\"panel\":\"left\"}"),
                toolResult("call_1", "{\"ok\":true}"),
            ),
        )
        val actions = result.sections.spatialActions
        assertEquals(1, actions.size)
        assertTrue(actions.single().contains("open_app"))
        assertTrue(actions.single().contains("YouTube"))
        assertTrue(actions.single().contains("-> ok"))
        assertTrue(result.block.contains(RollingSummaryBuilder.HEADING_SPATIAL))
    }

    @Test
    fun summaryBuilderMarksFailedToolResult() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(
                toolCall("call_1", "set_brightness", "{\"level\":90}"),
                toolResult("call_1", "{\"ok\":false,\"error\":\"permission denied\"}"),
            ),
        )
        assertTrue(result.sections.spatialActions.single().contains("-> failed"))
    }

    @Test
    fun summaryBuilderExtractsAssistantSpatialStatements() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(assistant("I switched the workspace to cinema mode on the left panel.")),
        )
        assertTrue(result.sections.spatialActions.any { it.contains("cinema mode", ignoreCase = true) })
    }

    @Test
    fun summaryBuilderExtractsQuotedAndCapitalizedTopics() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(
                user("Open \"YouTube Music\" and check Netflix tonight"),
                user("Look up `jazz playlists` for me"),
            ),
        )
        val topics = result.sections.topics
        assertTrue(topics.any { it.contains("YouTube Music") })
        assertTrue(topics.any { it.equals("Netflix", ignoreCase = true) })
        assertTrue(topics.any { it.contains("jazz playlists", ignoreCase = true) })
    }

    @Test
    fun summaryBuilderExtractsVerbTargetAndToolArgTopics() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(
                user("Please open YouTube in the living room"),
                toolCall("call_1", "play_media", "{\"app\":\"Spotify\",\"query\":\"lofi beats\"}"),
                toolResult("call_1", "ok"),
            ),
        )
        val topics = result.sections.topics
        assertTrue(topics.any { it.equals("YouTube", ignoreCase = true) })
        assertTrue(topics.any { it.equals("Spotify", ignoreCase = true) })
        assertTrue(topics.any { it.contains("lofi beats", ignoreCase = true) })
    }

    @Test
    fun summaryBuilderHardCapsTokens() {
        val builder = RollingSummaryBuilder(maxSummaryTokens = 48)
        val turns = (0 until 40).map { i ->
            user("Remember I always prefer workspace layout number $i with many panels open")
        } + (0 until 20).map { i ->
            assistant("I switched workspace to mode $i on panel $i.")
        }
        val result = builder.build("", turns)
        assertTrue(result.tokens <= 48)
        assertTrue(TokenBudgetEstimator.estimateText(result.block) <= 48)
        assertEquals(TokenBudgetEstimator.estimateText(result.block), result.tokens)
    }

    @Test
    fun summaryBuilderZeroBudgetReturnsEmpty() {
        val builder = RollingSummaryBuilder(maxSummaryTokens = 48)
        val result = builder.build("", listOf(user("Remember I prefer dark mode")), tokenBudget = 0)
        assertTrue(result.isEmpty)
        assertEquals(0, result.tokens)
    }

    @Test
    fun summaryBuilderTinyBudgetPrefersDroppingLowestPriorityTopics() {
        val builder = RollingSummaryBuilder(maxSummaryTokens = 200)
        val result = builder.render(
            SessionMemorySections(
                preferences = listOf("Always prefer dark mode"),
                spatialActions = listOf("open_app(YouTube) -> ok"),
                topics = listOf("Netflix", "Spotify", "Chrome"),
            ),
            tokenBudget = 35,
        )
        assertTrue(result.tokens <= 35)
        assertTrue(result.block.contains("dark mode"))
        assertFalse(result.block.contains("Chrome"))
    }

    @Test
    fun summaryBuilderRenderedBlockHasCanonicalWrapperTags() {
        val builder = RollingSummaryBuilder()
        val result = builder.build("", listOf(user("Remember I prefer tea")))
        assertTrue(result.block.startsWith(RollingSummaryBuilder.SUMMARY_OPEN_TAG))
        assertTrue(result.block.endsWith(RollingSummaryBuilder.SUMMARY_CLOSE_TAG))
        assertTrue(result.block.contains(RollingSummaryBuilder.HEADING_PREFERENCES))
    }

    @Test
    fun summaryBuilderParseRoundTripsRenderedBlock() {
        val builder = RollingSummaryBuilder()
        val original = SessionMemorySections(
            preferences = listOf("Always prefer dark mode"),
            spatialActions = listOf("open_app(YouTube) -> ok"),
            topics = listOf("YouTube", "Netflix"),
        )
        val block = builder.format(original)
        val parsed = builder.parse(block)
        assertEquals(original, parsed)
    }

    @Test
    fun summaryParserIgnoresUnknownSectionsAndGarbage() {
        val builder = RollingSummaryBuilder()
        val parsed = builder.parse(
            "random text\n## Unknown section\n- nope\n## Active user preferences\n- Always prefer dark mode\n",
        )
        assertEquals(listOf("Always prefer dark mode"), parsed.preferences)
        assertTrue(parsed.spatialActions.isEmpty())
        assertTrue(parsed.topics.isEmpty())
    }

    @Test
    fun summaryBuilderRollsForwardPreviousPreferences() {
        val builder = RollingSummaryBuilder()
        val first = builder.build("", listOf(user("Remember I always prefer dark mode")))
        assertTrue(first.block.contains("dark mode"))
        val second = builder.build(
            first.block,
            listOf(user("My favorite movie app is Netflix"), assistant("Opened Netflix in the main panel.")),
        )
        assertTrue(second.block.contains("dark mode"))
        assertTrue(second.block.contains("Netflix"))
        assertEquals(1, countOccurrences(second.block, RollingSummaryBuilder.SUMMARY_OPEN_TAG))
        assertEquals(1, countOccurrences(second.block, RollingSummaryBuilder.SUMMARY_CLOSE_TAG))
    }

    @Test
    fun summaryBuilderDoesNotDuplicateRolledForwardEntries() {
        val builder = RollingSummaryBuilder()
        val first = builder.build("", listOf(user("Always prefer dark mode"), user("Open YouTube")))
        val second = builder.build(
            first.block,
            listOf(user("Always prefer dark mode"), user("Open YouTube")),
        )
        assertEquals(1, countOccurrences(second.block, "Always prefer dark mode"))
        assertEquals(1, countOccurrences(second.block, "YouTube"))
    }

    @Test
    fun summaryBuilderRespectsMaxItemsPerSection() {
        val builder = RollingSummaryBuilder(
            maxSummaryTokens = 500,
            maxItemsPerSection = 3,
            maxEntryChars = 120,
        )
        val turns = (0 until 10).map { i -> user("Remember I prefer layout variant $i") }
        val result = builder.build("", turns)
        assertTrue(result.sections.preferences.size <= 3)
        assertTrue(result.sections.totalItems <= 9)
    }

    @Test
    fun summaryBuilderTruncatesLongEntries() {
        val builder = RollingSummaryBuilder(maxSummaryTokens = 500, maxEntryChars = 40)
        val result = builder.build("", listOf(user("Remember I always prefer " + "x".repeat(200))))
        val entry = result.sections.preferences.single()
        assertTrue(entry.length <= 40)
        assertTrue(entry.endsWith("\u2026"))
    }

    @Test
    fun summaryBuilderSkipsPinnedTurnsWhenExtracting() {
        val builder = RollingSummaryBuilder()
        val result = builder.build(
            "",
            listOf(system("Always remember system rules"), user("hello")),
        )
        assertTrue(result.sections.preferences.isEmpty())
    }

    @Test
    fun summaryBuilderEstimateTokensMatchesBlockEstimate() {
        val builder = RollingSummaryBuilder()
        val result = builder.build("", listOf(user("Remember I prefer dark mode")))
        assertEquals(builder.estimateTokens(result.block), result.tokens)
        assertEquals(0, builder.estimateTokens("   "))
    }

    @Test
    fun summaryBuilderRejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException::class.java) { RollingSummaryBuilder(maxSummaryTokens = -1) }
        assertThrows(IllegalArgumentException::class.java) { RollingSummaryBuilder(maxItemsPerSection = 0) }
        assertThrows(IllegalArgumentException::class.java) { RollingSummaryBuilder(maxEntryChars = 4) }
    }

    // -----------------------------------------------------------------------
    // ConversationCompactorConfig
    // -----------------------------------------------------------------------

    @Test
    fun configDefaultsMatchSpecification() {
        val config = ConversationCompactorConfig()
        assertEquals(TokenBudgetEstimator.DEFAULT_MAX_CONTEXT_TOKENS, config.maxContextTokens)
        assertEquals(0.75, config.compactionThresholdRatio, 1e-9)
        assertEquals(0.45, config.targetRatio, 1e-9)
        assertEquals(6, config.minRecentTurns)
        assertEquals(320, config.summaryTokenBudget)
        assertEquals(config.maxContextTokens, config.contextBudgetTokens)
        assertEquals(96_000, config.thresholdTokens)
        assertEquals(57_600, config.targetTokens)
    }

    @Test
    fun configRejectsInvalidContextAndRatios() {
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(maxContextTokens = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(compactionThresholdRatio = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(compactionThresholdRatio = 1.2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(targetRatio = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(compactionThresholdRatio = 0.5, targetRatio = 0.6)
        }
    }

    @Test
    fun configRejectsInvalidTurnAndSummaryBounds() {
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(minRecentTurns = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(summaryTokenBudget = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(maxSummaryItemsPerSection = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConversationCompactorConfig(maxSummaryEntryChars = 4)
        }
    }

    // -----------------------------------------------------------------------
    // ConversationCompactor
    // -----------------------------------------------------------------------

    @Test
    fun compactorBelowThresholdIsNoOp() {
        val compactor = ConversationCompactor(testConfig())
        val turns = listOf(user("Hello Aura"), assistant("Hi, how can I help?"))
        val result = compactor.compact(turns)
        assertEquals(turns, result.keptTurns)
        assertEquals("", result.summaryBlock)
        assertEquals(0, result.evictedCount)
        assertEquals(result.tokensBefore, result.tokensAfter)
        assertEquals(0, result.savedTokens)
        assertFalse(result.didCompact)
        assertEquals(0, compactor.stats.totalCompactions)
    }

    @Test
    fun compactorShouldCompactTriggersStrictlyAboveThreshold() {
        val config = testConfig(maxContextTokens = 100, thresholdRatio = 0.75, targetRatio = 0.45)
        val compactor = ConversationCompactor(config)
        val atThreshold = listOf(user("a".repeat(280)))
        val aboveThreshold = listOf(user("a".repeat(281)))
        assertEquals(75, compactor.estimateSessionTokens(atThreshold))
        assertEquals(75, compactor.compactionThresholdTokens)
        assertFalse(compactor.shouldCompact(atThreshold))
        assertTrue(compactor.shouldCompact(aboveThreshold))
    }

    @Test
    fun compactorTriggersWhenOverThresholdAndSavesTokens() {
        val compactor = ConversationCompactor(testConfig())
        val turns = chatHistory(pairs = 18)
        assertTrue(compactor.shouldCompact(turns))
        val result = compactor.compact(turns)
        assertTrue(result.didCompact)
        assertTrue(result.evictedCount > 0)
        assertTrue(result.tokensBefore > compactor.compactionThresholdTokens)
        assertTrue(result.tokensAfter < result.tokensBefore)
        assertTrue(result.savedTokens > 0)
        assertEquals(result.tokensBefore - result.tokensAfter, result.savedTokens)
    }

    @Test
    fun compactorMaybeCompactReturnsNullBelowThreshold() {
        val compactor = ConversationCompactor(testConfig())
        assertNull(compactor.maybeCompact(listOf(user("hi"), assistant("hello"))))
    }

    @Test
    fun compactorMaybeCompactReturnsResultAboveThreshold() {
        val compactor = ConversationCompactor(testConfig())
        val result = compactor.maybeCompact(chatHistory(pairs = 18))
        assertNotNull(result)
        assertTrue(result!!.didCompact)
    }

    @Test
    fun compactorTargetsConfiguredRatio() {
        val config = testConfig(maxContextTokens = 400, minRecentTurns = 4, summaryTokenBudget = 80)
        val compactor = ConversationCompactor(config)
        assertEquals(180, compactor.targetTokens)
        val result = compactor.compact(chatHistory(pairs = 25), force = true)
        assertTrue("tokensAfter=${result.tokensAfter} target=${compactor.targetTokens}", result.tokensAfter <= compactor.targetTokens)
    }

    @Test
    fun compactorPreservesRecentTurnsVerbatim() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 6))
        val turns = chatHistory(pairs = 20)
        val expectedRecent = turns.takeLast(6)
        val result = compactor.compact(turns, force = true)
        assertTrue(result.keptTurns.size >= 6)
        assertEquals(expectedRecent, result.keptTurns.takeLast(6))
    }

    @Test
    fun compactorKeepsPinnedSystemTurnEvenWhenOld() {
        val pinned = system("You are Aura. Follow spatial safety rules.")
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 2))
        val turns = listOf(pinned) + chatHistory(pairs = 20)
        val result = compactor.compact(turns, force = true)
        assertTrue(result.keptTurns.any { it == pinned })
        assertEquals(pinned, result.keptTurns.first())
        assertTrue(result.summaryBlock.isNotBlank())
    }

    @Test
    fun compactorFoldsOldPreferenceIntoRollingSummary() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 4))
        val preference = user("Remember I always prefer dark mode in the cinema.")
        val turns = listOf(preference) + chatHistory(pairs = 20)
        val result = compactor.compact(turns)
        assertFalse(result.keptTurns.contains(preference))
        assertTrue(result.summaryBlock.contains("dark mode"))
        assertTrue(result.summaryBlock.contains(RollingSummaryBuilder.HEADING_PREFERENCES))
    }

    @Test
    fun compactorSummaryBlockStaysWithinSummaryTokenBudget() {
        val config = testConfig(summaryTokenBudget = 60)
        val compactor = ConversationCompactor(config)
        val turns = listOf(
            user("Remember I always prefer dark mode and jazz music."),
            toolCall("call_1", "open_app", "{\"app\":\"YouTube\",\"panel\":\"left\"}"),
            toolResult("call_1"),
        ) + chatHistory(pairs = 20)
        val result = compactor.compact(turns, force = true)
        val summaryTokens = TokenBudgetEstimator.estimateText(result.summaryBlock)
        assertTrue(summaryTokens <= config.summaryTokenBudget)
    }

    @Test
    fun compactorTokensAfterMatchesKeptTurnsPlusSummary() {
        val compactor = ConversationCompactor(testConfig())
        val result = compactor.compact(chatHistory(pairs = 20), force = true)
        val expected = TokenBudgetEstimator.estimateHistory(result.keptTurns) +
            TokenBudgetEstimator.estimateText(result.summaryBlock)
        assertEquals(expected, result.tokensAfter)
        assertEquals(result.tokensBefore - result.tokensAfter, result.savedTokens)
    }

    @Test
    fun compactorKeptTurnsRemainChronological() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 6))
        val turns = chatHistory(pairs = 20)
        val result = compactor.compact(turns, force = true)
        val originalIndex = turns.withIndex().associate { it.value to it.index }
        val indices = result.keptTurns.mapNotNull { originalIndex[it] }
        assertEquals(indices.sorted(), indices)
    }

    @Test
    fun compactorDoesNotSplitOldToolCallGroupIntoKeptHistory() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 4))
        val turns = listOf(
            user("Open YouTube on the left panel"),
            toolCall("call_1", "open_app", "{\"app\":\"YouTube\",\"panel\":\"left\"}"),
            toolResult("call_1", "{\"ok\":true}"),
        ) + chatHistory(pairs = 20)
        val result = compactor.compact(turns)
        assertTrue(result.evictedCount > 0)
        assertFalse(result.keptTurns.any { ToolCallGroupPreserver.isToolTurn(it) })
        assertNoOrphanToolResults(result.keptTurns)
        assertTrue(result.summaryBlock.contains("open_app"))
    }

    @Test
    fun compactorKeepsToolGroupWhenInsideRecentTail() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 2))
        val call = toolCall("call_9", "open_app", "{\"app\":\"Netflix\"}")
        val res = toolResult("call_9", "{\"ok\":true}")
        val turns = chatHistory(pairs = 18) + listOf(call, res)
        val result = compactor.compact(turns, force = true)
        assertTrue(result.keptTurns.contains(call))
        assertTrue(result.keptTurns.contains(res))
        assertNoOrphanToolResults(result.keptTurns)
    }

    @Test
    fun compactorNeverSplitsToolGroupAtRecentBoundary() {
        val config = testConfig(minRecentTurns = 1)
        val compactor = ConversationCompactor(config)
        val call = toolCall("call_7", "dim_room", "{\"level\":40}")
        val res = toolResult("call_7", "{\"ok\":true}")
        val turns = chatHistory(pairs = 18) + listOf(call, res)
        val result = compactor.compact(turns, force = true)
        assertTrue(result.keptTurns.contains(call))
        assertTrue(result.keptTurns.contains(res))
        assertNoOrphanToolResults(result.keptTurns)
    }

    @Test
    fun compactorDoesNotLeaveOrphanResultWhenRecentTailContainsOnlyResult() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 3))
        val turns = chatHistory(pairs = 18) + listOf(
            toolCall("call_5", "set_volume", "{\"level\":30}"),
            toolResult("call_5", "{\"ok\":true}"),
        )
        val result = compactor.compact(turns, force = true)
        assertNoOrphanToolResults(result.keptTurns)
    }

    @Test
    fun compactorForceWithMinRecentZeroKeepsPinnedOnly() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 0))
        val pinned = system("Rules")
        val turns = listOf(pinned, user("hi"), assistant("hello"), user("Remember I prefer tea"))
        val result = compactor.compact(turns, force = true)
        assertEquals(listOf(pinned), result.keptTurns)
        assertEquals(3, result.evictedCount)
        assertTrue(result.summaryBlock.contains("tea"))
    }

    @Test
    fun compactorMultiRoundCompactionPreservesRollingPreference() {
        val compactor = ConversationCompactor(
            testConfig(maxContextTokens = 300, minRecentTurns = 3, summaryTokenBudget = 60),
        )
        val round1Turns = listOf(user("Remember I always prefer dark mode")) + chatHistory(pairs = 18)
        val round1 = compactor.compact(round1Turns, force = true)
        assertTrue(round1.summaryBlock.contains("dark mode"))
        assertTrue(round1.summaryBlock.contains(RollingSummaryBuilder.HEADING_PREFERENCES))

        val round2Turns = round1.keptTurns + chatHistory(pairs = 18, startAt = 100)
        assertTrue(compactor.shouldCompact(round2Turns, round1.summaryBlock))
        val round2 = compactor.compact(round2Turns, round1.summaryBlock)
        assertTrue(round2.evictedCount > 0)
        assertTrue(round2.summaryBlock.contains("dark mode"))
        assertEquals(1, countOccurrences(round2.summaryBlock, "dark mode"))
        assertEquals(1, countOccurrences(round2.summaryBlock, RollingSummaryBuilder.SUMMARY_OPEN_TAG))
        assertEquals(1, countOccurrences(round2.summaryBlock, RollingSummaryBuilder.SUMMARY_CLOSE_TAG))
    }

    @Test
    fun compactorMultiRoundDoesNotAccumulateDuplicateSummaryBlocks() {
        val compactor = ConversationCompactor(
            testConfig(maxContextTokens = 300, minRecentTurns = 3, summaryTokenBudget = 60),
        )
        var kept = emptyList<OpenAiConversationTurn>()
        var summary = ""
        var totalRounds = 0
        var base = 0
        repeat(4) {
            val turns = kept + chatHistory(pairs = 12, startAt = base)
            base += 12
            val result = compactor.compact(turns, summary, force = true)
            kept = result.keptTurns
            summary = result.summaryBlock
            totalRounds++
            assertEquals(1, countOccurrences(summary, RollingSummaryBuilder.SUMMARY_OPEN_TAG))
            assertEquals(1, countOccurrences(summary, RollingSummaryBuilder.SUMMARY_CLOSE_TAG))
            assertNoOrphanToolResults(kept)
        }
        assertEquals(4, totalRounds)
    }

    @Test
    fun compactorStatsAccumulateAcrossCompactions() {
        val compactor = ConversationCompactor(
            testConfig(maxContextTokens = 300, minRecentTurns = 3, summaryTokenBudget = 60),
        )
        val first = compactor.compact(chatHistory(pairs = 15), force = true)
        val second = compactor.compact(
            first.keptTurns + chatHistory(pairs = 15, startAt = 50),
            first.summaryBlock,
            force = true,
        )
        val stats = compactor.stats
        assertEquals(2, stats.totalCompactions)
        assertEquals(2, stats.compactionCount)
        assertEquals(first.evictedCount + second.evictedCount, stats.totalEvictedTurns)
        assertEquals(first.tokensBefore + second.tokensBefore, stats.totalTokensBefore)
        assertEquals(first.tokensAfter + second.tokensAfter, stats.totalTokensAfter)
        assertEquals(first.savedTokens + second.savedTokens, stats.totalSavedTokens)
        assertEquals(stats.totalSavedTokens / 2, stats.averageSavedTokens)
        assertEquals(stats, compactor.telemetry)
    }

    @Test
    fun compactorResetStatsClearsTelemetry() {
        val compactor = ConversationCompactor(testConfig())
        compactor.compact(chatHistory(pairs = 20), force = true)
        assertTrue(compactor.stats.totalCompactions > 0)
        compactor.resetStats()
        assertEquals(0, compactor.stats.totalCompactions)
        assertEquals(0, compactor.stats.totalEvictedTurns)
        assertEquals(0, compactor.stats.totalSavedTokens)
        assertEquals(0, compactor.stats.averageSavedTokens)
        assertEquals(0, compactor.stats.averageEvictedTurns)
    }

    @Test
    fun compactorEmptyTurnsWithExistingSummaryReturnsUnchanged() {
        val compactor = ConversationCompactor(testConfig())
        val summary = "<session_memory_summary>\n## Active user preferences\n- Always prefer dark mode\n</session_memory_summary>"
        val result = compactor.compact(emptyList(), summary, force = true)
        assertTrue(result.keptTurns.isEmpty())
        assertEquals(summary, result.summaryBlock)
        assertEquals(0, result.evictedCount)
        assertEquals(0, result.savedTokens)
        assertEquals(compactor.estimateSummaryTokens(summary), result.tokensBefore)
        assertEquals(compactor.estimateSummaryTokens(summary), result.tokensAfter)
        assertEquals(0, compactor.stats.totalCompactions)
    }

    @Test
    fun compactorExistingSummaryCountsTowardThreshold() {
        val compactor = ConversationCompactor(
            testConfig(maxContextTokens = 100, thresholdRatio = 0.75, targetRatio = 0.45, minRecentTurns = 1, summaryTokenBudget = 40),
        )
        val turns = listOf(user("hello"), assistant("hi"))
        val bigSummary = buildString {
            append("<session_memory_summary>\n")
            append(RollingSummaryBuilder.HEADING_PREFERENCES).append('\n')
            repeat(60) { i ->
                append("- Always prefer workspace layout variant $i with panels on the left and center\n")
            }
            append("</session_memory_summary>")
        }
        assertFalse(compactor.shouldCompact(turns))
        assertTrue(compactor.shouldCompact(turns, bigSummary))
        val result = compactor.compact(turns, bigSummary)
        assertEquals(1, result.evictedCount)
        assertTrue(result.tokensAfter <= compactor.targetTokens)
        assertTrue(result.summaryBlock.contains("Always prefer"))
    }

    @Test
    fun compactorForceCompactsSmallHistoryAndReportsEvictions() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 2))
        val turns = listOf(
            user("first"),
            assistant("second"),
            user("Remember I prefer tea"),
            assistant("fourth"),
            user("fifth"),
        )
        val result = compactor.compact(turns, force = true)
        assertEquals(3, result.evictedCount)
        assertEquals(2, result.keptTurns.size)
        assertEquals(turns.takeLast(2), result.keptTurns)
        assertTrue(result.savedTokens >= 0)
    }

    @Test
    fun compactorSavedTokensIsNeverNegative() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 1))
        val turns = listOf(user("Remember I prefer dark mode"), user("next"))
        val result = compactor.compact(turns, force = true)
        assertTrue(result.savedTokens >= 0)
        assertTrue(result.tokensAfter >= 0)
    }

    @Test
    fun compactorDoesNotTouchStatsWhenNoTurnsEvicted() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 6))
        val turns = listOf(user("hi"), assistant("hello"))
        val result = compactor.compact(turns, force = true)
        assertEquals(0, result.evictedCount)
        assertEquals(turns, result.keptTurns)
        assertEquals(0, compactor.stats.totalCompactions)
    }

    @Test
    fun compactorPreservesActiveAppContextInSummary() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 4))
        val turns = listOf(
            user("Open YouTube in the left panel"),
            toolCall("call_1", "open_app", "{\"app\":\"YouTube\",\"panel\":\"left\"}"),
            toolResult("call_1", "{\"ok\":true}"),
            assistant("YouTube is now open in the left panel."),
        ) + chatHistory(pairs = 20)
        val result = compactor.compact(turns)
        assertTrue(result.summaryBlock.contains("YouTube"))
        assertTrue(result.summaryBlock.contains("left"))
    }

    @Test
    fun compactorPreservesErrorRecoveryInSummary() {
        val compactor = ConversationCompactor(testConfig(minRecentTurns = 4))
        val turns = listOf(
            user("Open Netflix"),
            assistant("The open action failed with an error, retrying now."),
            assistant("Recovered: Netflix opened after the retry."),
        ) + chatHistory(pairs = 20)
        val result = compactor.compact(turns)
        assertTrue(
            result.summaryBlock.contains("failed", ignoreCase = true) ||
                result.summaryBlock.contains("Recovered", ignoreCase = true) ||
                result.summaryBlock.contains("Netflix"),
        )
    }

    @Test
    fun compactorLargeHistoryShrinksToSmallFraction() {
        val compactor = ConversationCompactor(testConfig(maxContextTokens = 1200, minRecentTurns = 6, summaryTokenBudget = 200))
        val turns = chatHistory(pairs = 70)
        val before = compactor.estimateSessionTokens(turns)
        val result = compactor.compact(turns)
        assertTrue(before > compactor.compactionThresholdTokens)
        assertTrue(result.tokensAfter <= compactor.targetTokens)
        assertTrue(result.savedTokens > before / 2)
        assertNoOrphanToolResults(result.keptTurns)
    }

    @Test
    fun compactorThresholdStaysInsideContextBudget() {
        val compactor = ConversationCompactor(testConfig())
        assertEquals(0, compactor.stats.totalCompactions)
        assertTrue(compactor.compactionThresholdTokens < compactor.config.maxContextTokens)
        assertTrue(compactor.targetTokens < compactor.compactionThresholdTokens)
    }
}
