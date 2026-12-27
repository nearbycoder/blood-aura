package com.bloodaura.openai.perf

import com.bloodaura.openai.AuraToolDefinitions
import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.ToolCallRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamBackpressureBufferTest {

    // -----------------------------------------------------------------------
    // TokenBudgetEstimator
    // -----------------------------------------------------------------------

    @Test
    fun estimateTextIsDeterministicForAsciiAndNonAscii() {
        assertEquals(0, TokenBudgetEstimator.estimateText(""))
        assertEquals(1, TokenBudgetEstimator.estimateText("a"))
        assertEquals(1, TokenBudgetEstimator.estimateText("abcd"))
        assertEquals(2, TokenBudgetEstimator.estimateText("abcde"))
        assertEquals(3, TokenBudgetEstimator.estimateText("hello world!"))
        assertEquals(1, TokenBudgetEstimator.estimateText("你"))
        assertEquals(2, TokenBudgetEstimator.estimateText("你好"))
        assertEquals(
            TokenBudgetEstimator.estimateText("Hello Aura"),
            TokenBudgetEstimator.estimateText("Hello Aura"),
        )
        // Longer text never estimates fewer tokens.
        assertTrue(TokenBudgetEstimator.estimateText("hi there") >= TokenBudgetEstimator.estimateText("hi"))
    }

    @Test
    fun systemPromptEstimateIsPinnedAndExpandsWithState() {
        val base = TokenBudgetEstimator.estimateSystemPrompt(AuraToolDefinitions.SYSTEM_PROMPT_BASE)
        assertEquals(
            TokenBudgetEstimator.estimateText(AuraToolDefinitions.SYSTEM_PROMPT_BASE),
            base,
        )
        assertTrue("Base system prompt should be substantial", base > 100)

        val withWorkspace = AuraToolDefinitions.systemPrompt(
            workspaceSummary = "Panel 1: YouTube on the left; dimming 2",
            language = "en",
        )
        assertTrue(TokenBudgetEstimator.estimateSystemPrompt(withWorkspace) > base)
    }

    @Test
    fun auraToolSchemaEstimateCoversAll24Tools() {
        assertEquals(24, AuraToolDefinitions.COMMAND_COUNT)
        assertEquals(24, AuraToolDefinitions.definitions.size)

        val cached = TokenBudgetEstimator.estimateAuraToolSchemas()
        assertTrue(cached > 0)
        assertEquals(cached, TokenBudgetEstimator.estimateAuraToolSchemas())
        assertEquals(cached, TokenBudgetEstimator.auraToolSchemaTokens)
        assertEquals(cached, TokenBudgetEstimator.estimateToolSchemas(AuraToolDefinitions.toolsJson()))
    }

    @Test
    fun toolSchemaEstimateSumsEachSchemaWithOverhead() {
        val tool = buildJsonObject {
            put("type", "function")
            put("name", "open_app")
            put("description", "Open an app")
        }
        val single = TokenBudgetEstimator.estimateToolSchemas(tool)
        val two = TokenBudgetEstimator.estimateToolSchemas(JsonArray(listOf<JsonElement>(tool, tool)))
        assertEquals(
            TokenBudgetEstimator.TOOL_SCHEMA_OVERHEAD_TOKENS +
                TokenBudgetEstimator.estimateText(tool.toString()),
            single,
        )
        assertEquals(2 * single, two)
        assertEquals(0, TokenBudgetEstimator.estimateToolSchemas(JsonArray(emptyList<JsonElement>())))
    }

    @Test
    fun workspaceSummaryEstimateHandlesNullBlankAndState() {
        assertEquals(0, TokenBudgetEstimator.estimateWorkspaceSummary(null))
        assertEquals(0, TokenBudgetEstimator.estimateWorkspaceSummary(""))
        assertEquals(0, TokenBudgetEstimator.estimateWorkspaceSummary("   \n\t"))
        assertEquals(0, TokenBudgetEstimator.estimateWorkspaceSummary("  \n\t"))

        val summary = "Panel 1: YouTube on left; dimming 2"
        val estimate = TokenBudgetEstimator.estimateWorkspaceSummary(summary)
        assertEquals(
            TokenBudgetEstimator.WORKSPACE_WRAPPER_TOKENS +
                TokenBudgetEstimator.estimateText(summary),
            estimate,
        )
        assertEquals(estimate, TokenBudgetEstimator.estimateWorkspaceSummary("  $summary \n"))
        assertTrue(TokenBudgetEstimator.estimateWorkspaceSummary("$summary plus more") > estimate)
    }

    @Test
    fun turnAndHistoryEstimatesIncludeRoleAndOverhead() {
        val user = OpenAiConversationTurn.user("Open YouTube")
        val assistant = OpenAiConversationTurn.assistant("Opening YouTube on the left panel.")
        assertEquals(
            TokenBudgetEstimator.MESSAGE_OVERHEAD_TOKENS +
                TokenBudgetEstimator.estimateText("user") +
                TokenBudgetEstimator.estimateText("Open YouTube"),
            TokenBudgetEstimator.estimateTurn(user),
        )
        assertEquals(0, TokenBudgetEstimator.estimateTurn(OpenAiConversationTurn.user("   ")))
        assertEquals(
            TokenBudgetEstimator.estimateTurn(user) + TokenBudgetEstimator.estimateTurn(assistant),
            TokenBudgetEstimator.estimateHistory(listOf(user, assistant)),
        )
        assertEquals(0, TokenBudgetEstimator.estimateHistory(emptyList()))
    }

    @Test
    fun trimHistoryDropsOldestTurnsFirstAndPreservesOrder() {
        val history = (0 until 6).map { OpenAiConversationTurn.user("t00$it") }
        val perTurn = TokenBudgetEstimator.estimateTurn(history.first())
        assertTrue(perTurn > 0)

        val result = TokenBudgetEstimator.trimHistory(history, maxHistoryTokens = perTurn * 2)
        assertEquals(2, result.turns.size)
        assertEquals(listOf("t004", "t005"), result.turns.map { it.content })
        assertEquals(perTurn * 2, result.tokens)
        assertEquals(4, result.droppedCount)
        assertEquals(0, result.pinnedTurns)
        assertTrue(result.truncated)
    }

    @Test
    fun trimHistoryFitsExactBudgetAndHonorsMaxTurns() {
        val history = (0 until 4).map { OpenAiConversationTurn.user("t00$it") }
        val perTurn = TokenBudgetEstimator.estimateTurn(history.first())

        // Exact boundary keeps both turns.
        val exact = TokenBudgetEstimator.trimHistory(history, maxHistoryTokens = perTurn * 2)
        assertEquals(2, exact.turns.size)
        assertEquals("t002", exact.turns.first().content)
        assertEquals("t003", exact.turns.last().content)

        // One token short drops the older of the two.
        val short = TokenBudgetEstimator.trimHistory(history, maxHistoryTokens = perTurn * 2 - 1)
        assertEquals(1, short.turns.size)
        assertEquals("t003", short.turns.single().content)

        // Turn cap applies even with ample token budget.
        val capped = TokenBudgetEstimator.trimHistory(
            history,
            maxHistoryTokens = 10_000,
            maxTurns = 2,
        )
        assertEquals(2, capped.turns.size)
        assertEquals(listOf("t002", "t003"), capped.turns.map { it.content })
        assertEquals(2, capped.droppedCount)
        assertTrue(capped.truncated)

        val emptyCap = TokenBudgetEstimator.trimHistory(history, maxHistoryTokens = 10_000, maxTurns = 0)
        assertTrue(emptyCap.turns.isEmpty())
        assertEquals(4, emptyCap.droppedCount)

        val zeroBudget = TokenBudgetEstimator.trimHistory(history, maxHistoryTokens = 0)
        assertTrue(zeroBudget.turns.isEmpty())
        assertTrue(zeroBudget.truncated)
    }

    @Test
    fun trimHistoryAlwaysPreservesLatestToolRoundTrips() {
        val history = listOf(
            OpenAiConversationTurn.user("old request"),
            OpenAiConversationTurn("tool", """{"ok":true,"old":true}"""),
            OpenAiConversationTurn.user("recent request"),
            OpenAiConversationTurn("function_call", """{"name":"open_app"}"""),
            OpenAiConversationTurn("function_call_output", """{"ok":true}"""),
            OpenAiConversationTurn.assistant("Done."),
        )

        // Zero history budget still pins the latest contiguous tool round-trip.
        val tight = TokenBudgetEstimator.trimHistory(
            history,
            maxHistoryTokens = 0,
            pinnedLatestToolRoundTrips = 1,
        )
        assertEquals(
            listOf("function_call", "function_call_output"),
            tight.turns.map { it.role },
        )
        assertEquals(2, tight.pinnedTurns)
        assertEquals(4, tight.droppedCount)
        assertTrue(tight.tokens > 0)

        // Pinning the latest two groups keeps the older tool turn too.
        val twoGroups = TokenBudgetEstimator.trimHistory(
            history,
            maxHistoryTokens = 0,
            pinnedLatestToolRoundTrips = 2,
        )
        assertEquals(
            listOf("tool", "function_call", "function_call_output"),
            twoGroups.turns.map { it.role },
        )
        assertEquals(3, twoGroups.pinnedTurns)

        // With room for regular turns, trimming still preserves chronological order.
        val roomy = TokenBudgetEstimator.trimHistory(
            history,
            maxHistoryTokens = 1_000,
            pinnedLatestToolRoundTrips = 1,
        )
        assertEquals(history, roomy.turns)
        assertEquals(0, roomy.droppedCount)
        assertFalse(roomy.truncated)
    }

    @Test
    fun trimHistoryPreservesPinnedSystemInstructionsAndSupportsCustomToolPredicate() {
        val history = listOf(
            OpenAiConversationTurn("system", "Pinned spatial rules"),
            OpenAiConversationTurn.user("old question"),
            OpenAiConversationTurn("assistant", "TOOL_STEP open_app"),
            OpenAiConversationTurn.user("newer question"),
        )
        val trimmed = TokenBudgetEstimator.trimHistory(
            history,
            maxHistoryTokens = 0,
            pinnedLatestToolRoundTrips = 1,
            isToolTurn = { it.content.startsWith("TOOL_STEP") },
        )
        assertEquals(listOf("system", "assistant"), trimmed.turns.map { it.role })
        assertEquals(2, trimmed.pinnedTurns)

        // Default recognition covers developer instructions too.
        val withDeveloper = listOf(
            OpenAiConversationTurn("developer", "Pinned developer note"),
            OpenAiConversationTurn.user("hello"),
        )
        val devResult = TokenBudgetEstimator.trimHistory(withDeveloper, maxHistoryTokens = 0)
        assertEquals(listOf("developer"), devResult.turns.map { it.role })
    }

    @Test
    fun trimHistoryRequiresNonNegativeParameters() {
        val history = listOf(OpenAiConversationTurn.user("hello"))
        assertThrows(IllegalArgumentException::class.java) {
            TokenBudgetEstimator.trimHistory(history, maxHistoryTokens = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TokenBudgetEstimator.trimHistory(history, maxHistoryTokens = 10, maxTurns = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TokenBudgetEstimator.trimHistory(
                history,
                maxHistoryTokens = 10,
                pinnedLatestToolRoundTrips = -1,
            )
        }
        val empty = TokenBudgetEstimator.trimHistory(emptyList(), maxHistoryTokens = 0)
        assertEquals(0, empty.tokens)
        assertEquals(0, empty.droppedCount)
        assertFalse(empty.truncated)
    }

    @Test
    fun fitToBudgetReservesFixedSectionsAndTrimsOnlyHistory() {
        val system = "You are Blood Aura."
        val workspace = "Panel 1: YouTube on left"
        val tool = buildJsonObject {
            put("type", "function")
            put("name", "open_app")
            put("description", "Open an app")
        }
        val tools = JsonArray(listOf<JsonElement>(tool))
        val history = (0 until 6).map { OpenAiConversationTurn.user("t00$it") }
        val perTurn = TokenBudgetEstimator.estimateTurn(history.first())

        val fixed = TokenBudgetEstimator.estimateSystemPrompt(system) +
            TokenBudgetEstimator.estimateWorkspaceSummary(workspace) +
            TokenBudgetEstimator.estimateToolSchemas(tools)

        val plan = TokenBudgetEstimator.fitToBudget(
            systemPrompt = system,
            workspaceSummary = workspace,
            history = history,
            maxContextTokens = fixed + perTurn * 2,
            toolSchemas = tools,
        )
        assertEquals(TokenBudgetEstimator.estimateSystemPrompt(system), plan.breakdown.systemTokens)
        assertEquals(TokenBudgetEstimator.estimateToolSchemas(tools), plan.breakdown.toolTokens)
        assertEquals(TokenBudgetEstimator.estimateWorkspaceSummary(workspace), plan.breakdown.workspaceTokens)
        assertEquals(perTurn * 2, plan.breakdown.historyTokens)
        assertEquals(perTurn * 2, plan.historyBudgetTokens)
        assertEquals(fixed + perTurn * 2, plan.totalTokens)
        assertEquals(0, plan.remainingTokens)
        assertFalse(plan.overBudget)
        assertEquals(2, plan.history.turns.size)
        assertEquals(listOf("t004", "t005"), plan.history.turns.map { it.content })

        // Output reserve reduces the history budget, not the pinned prompt.
        val reserved = TokenBudgetEstimator.fitToBudget(
            systemPrompt = system,
            workspaceSummary = workspace,
            history = history,
            maxContextTokens = fixed + perTurn * 3,
            toolSchemas = tools,
            reserveOutputTokens = perTurn,
        )
        assertEquals(perTurn * 2, reserved.historyBudgetTokens)
        assertEquals(2, reserved.history.turns.size)
        assertEquals(0, reserved.remainingTokens)
        assertTrue(reserved.reserveOutputTokens == perTurn)
    }

    @Test
    fun fitToBudgetDefaultsToAll24AuraToolSchemas() {
        val plan = TokenBudgetEstimator.fitToBudget(
            systemPrompt = AuraToolDefinitions.SYSTEM_PROMPT_BASE,
            workspaceSummary = null,
            history = emptyList(),
            maxContextTokens = 128_000,
        )
        assertEquals(TokenBudgetEstimator.auraToolSchemaTokens, plan.breakdown.toolTokens)
        assertEquals(0, plan.breakdown.historyTokens)
        assertEquals(0, plan.breakdown.workspaceTokens)
        assertFalse(plan.overBudget)
        assertTrue(plan.remainingTokens > 0)
    }

    @Test
    fun fitToBudgetPreservesSystemAndLatestToolRoundTripsEvenWhenOverBudget() {
        val history = listOf(
            OpenAiConversationTurn.user("old request"),
            OpenAiConversationTurn("tool", """{"ok":true}"""),
            OpenAiConversationTurn.user("latest request"),
            OpenAiConversationTurn("function_call", """{"name":"open_app"}"""),
            OpenAiConversationTurn("function_call_output", """{"ok":true}"""),
        )
        val plan = TokenBudgetEstimator.fitToBudget(
            systemPrompt = "Pinned system instructions that must never be dropped",
            workspaceSummary = "Big workspace summary ".repeat(20),
            history = history,
            maxContextTokens = 10,
            pinnedLatestToolRoundTrips = 1,
        )
        assertEquals(
            TokenBudgetEstimator.estimateSystemPrompt(
                "Pinned system instructions that must never be dropped",
            ),
            plan.breakdown.systemTokens,
        )
        assertEquals(TokenBudgetEstimator.auraToolSchemaTokens, plan.breakdown.toolTokens)
        assertTrue(plan.breakdown.systemTokens > 0)
        assertEquals(0, plan.historyBudgetTokens)
        assertEquals(
            listOf("function_call", "function_call_output"),
            plan.history.turns.map { it.role },
        )
        assertEquals(2, plan.history.pinnedTurns)
        assertTrue(plan.breakdown.historyTokens > 0)
        assertEquals(0, plan.remainingTokens)
        assertTrue(plan.overBudget)
    }

    @Test
    fun fitToBudgetHonorsMaxHistoryTurnsAndValidatesInputs() {
        val history = (0 until 5).map { OpenAiConversationTurn.user("hello $it") }
        val plan = TokenBudgetEstimator.fitToBudget(
            systemPrompt = "sys",
            history = history,
            maxContextTokens = 10_000,
            maxHistoryTurns = 2,
        )
        assertEquals(2, plan.history.turns.size)
        assertEquals(3, plan.history.droppedCount)
        assertTrue(plan.remainingTokens > 0)

        assertThrows(IllegalArgumentException::class.java) {
            TokenBudgetEstimator.fitToBudget("sys", maxContextTokens = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TokenBudgetEstimator.fitToBudget("sys", reserveOutputTokens = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TokenBudgetEstimator.fitToBudget("sys", maxHistoryTurns = -1)
        }
    }

    @Test
    fun estimateRequestBreaksDownAllSectionsWithoutTrimming() {
        val history = listOf(OpenAiConversationTurn.user("hi"))
        val breakdown = TokenBudgetEstimator.estimateRequest(
            systemPrompt = "system prompt",
            workspaceSummary = "panel state",
            history = history,
        )
        assertEquals(TokenBudgetEstimator.estimateSystemPrompt("system prompt"), breakdown.systemTokens)
        assertEquals(TokenBudgetEstimator.auraToolSchemaTokens, breakdown.toolTokens)
        assertEquals(TokenBudgetEstimator.estimateWorkspaceSummary("panel state"), breakdown.workspaceTokens)
        assertEquals(TokenBudgetEstimator.estimateHistory(history), breakdown.historyTokens)
        assertEquals(
            breakdown.systemTokens + breakdown.toolTokens +
                breakdown.workspaceTokens + breakdown.historyTokens,
            breakdown.totalTokens,
        )
    }

    // -----------------------------------------------------------------------
    // ToolCallDeduplicator
    // -----------------------------------------------------------------------

    @Test
    fun canonicalArgumentsSortsKeysRecursivelyAndIgnoresWhitespace() {
        val a = """ { "b": 2, "a": { "d": 4, "c": 3 }, "arr": [1, {"z": 1, "y": 2}] } """
        val b = """{"arr":[1,{"y":2,"z":1}],"a":{"c":3,"d":4},"b":2}"""
        assertEquals(
            """{"a":{"c":3,"d":4},"arr":[1,{"y":2,"z":1}],"b":2}""",
            ToolCallDeduplicator.canonicalArguments(a),
        )
        assertEquals(
            ToolCallDeduplicator.canonicalArguments(a),
            ToolCallDeduplicator.canonicalArguments(b),
        )
        assertEquals("{}", ToolCallDeduplicator.canonicalArguments(""))
        assertEquals("{}", ToolCallDeduplicator.canonicalArguments("   "))
    }

    @Test
    fun canonicalArgumentsPreservesArrayOrderNormalizesNumbersAndEscapesStrings() {
        assertTrue(
            ToolCallDeduplicator.canonicalArguments("""{"path":[1,2]}""") !=
                ToolCallDeduplicator.canonicalArguments("""{"path":[2,1]}"""),
        )
        assertEquals(
            ToolCallDeduplicator.canonicalArguments("""{"level":1.0,"rate":1e3,"zero":-0.0}"""),
            ToolCallDeduplicator.canonicalArguments("""{"zero":0,"rate":1000,"level":1}"""),
        )
        assertEquals(
            """{"flag":true,"none":null,"text":"a\"b"}""",
            ToolCallDeduplicator.canonicalArguments(
                """{"text":"a\"b","none":null,"flag":true}""",
            ),
        )
        assertTrue(
            ToolCallDeduplicator.canonicalArguments("""{"text":"a"}""") !=
                ToolCallDeduplicator.canonicalArguments("""{"text":"a "}"""),
        )
    }

    @Test
    fun canonicalArgumentsFallbackIsDeterministicForMalformedJson() {
        val malformed = "  {not   json  "
        val collapsed = ToolCallDeduplicator.canonicalArguments(malformed)
        assertEquals("{not json", collapsed)
        assertEquals(collapsed, ToolCallDeduplicator.canonicalArguments("  {not \njson  "))
        assertTrue(collapsed != ToolCallDeduplicator.canonicalArguments("{}"))
    }

    @Test
    fun canonicalKeyNormalizesToolNameAndArguments() {
        val first = ToolCallDeduplicator.canonicalKey(
            " Open_App ",
            """{"target":"com.google.android.youtube","slot":"left"}""",
        )
        val second = ToolCallDeduplicator.canonicalKey(
            "open_app",
            """ { "slot": "left", "target": "com.google.android.youtube" } """,
        )
        assertEquals(first, second)
        assertTrue(first.startsWith("open_app|{"))
        assertTrue(
            first != ToolCallDeduplicator.canonicalKey(
                "open_app",
                """{"target":"com.google.android.youtube","slot":"right"}""",
            ),
        )
    }

    @Test
    fun tryAcceptRejectsIdenticalToolCallWithinRoundAndResetsOnNewRound() {
        val dedup = ToolCallDeduplicator()
        val first = ToolCallRequest(
            callId = "call_1",
            name = "open_app",
            argumentsJson = """{"target":"com.google.android.youtube","slot":"left"}""",
        )
        val reordered = ToolCallRequest(
            callId = "call_2",
            name = "open_app",
            argumentsJson = """{ "slot": "left", "target": "com.google.android.youtube" }""",
        )
        val differentSlot = ToolCallRequest(
            callId = "call_3",
            name = "open_app",
            argumentsJson = """{"target":"com.google.android.youtube","slot":"right"}""",
        )
        val differentTool = ToolCallRequest(
            callId = "call_4",
            name = "focus_window",
            argumentsJson = """{"target":"com.google.android.youtube","slot":"left"}""",
        )

        assertTrue(dedup.tryAccept(first))
        assertFalse(dedup.tryAccept(reordered))
        assertTrue(dedup.tryAccept(differentSlot))
        assertTrue(dedup.tryAccept(differentTool))
        assertEquals(3, dedup.seenCount)
        assertTrue(dedup.isDuplicate(reordered))
        assertFalse(dedup.isDuplicate(ToolCallRequest("call_5", "switch_mode", """{"mode":"focus_pod"}""")))
        assertEquals("call_1", dedup.firstCallIdFor(ToolCallDeduplicator.canonicalKey(first.name, first.argumentsJson)))

        // A new model round may legitimately repeat the same toggle/open.
        dedup.beginRound()
        assertEquals(0, dedup.seenCount)
        assertTrue(dedup.tryAccept(reordered))

        // reset() behaves the same as beginRound().
        dedup.reset()
        assertTrue(dedup.tryAccept(first))
        assertFalse(dedup.tryAccept(reordered))
    }

    @Test
    fun tryAcceptPreventsDoubleTogglesAndDoubleOpens() {
        val dedup = ToolCallDeduplicator()
        val toggle = { id: String ->
            ToolCallRequest(id, "media_control", """{"action":"toggle"}""")
        }
        assertTrue(dedup.tryAccept(toggle("c1")))
        assertFalse(dedup.tryAccept(toggle("c2")))
        assertFalse(dedup.tryAccept(toggle("c3")))

        assertTrue(dedup.tryAccept("media_control", """{"action":"pause"}"""))
        assertFalse(dedup.tryAccept("media_control", """{"action":"pause"}"""))
        assertTrue(dedup.tryAccept("media_control", """{"action":"play"}"""))

        dedup.beginRound()
        assertTrue(dedup.tryAccept(toggle("c4")))
    }

    @Test
    fun filterNewKeepsFirstOccurrencesAndRecordsRoundState() {
        val dedup = ToolCallDeduplicator()
        val calls = listOf(
            ToolCallRequest("c1", "open_app", """{"target":"youtube","slot":"left"}"""),
            ToolCallRequest("c2", "open_app", """{"slot":"left","target":"youtube"}"""),
            ToolCallRequest("c3", "set_electrochromic_dimming", """{"level":4}"""),
            ToolCallRequest("c4", "set_electrochromic_dimming", """{"level":4}"""),
            ToolCallRequest("c5", "set_electrochromic_dimming", """{"level":5}"""),
        )
        val accepted = dedup.filterNew(calls)
        assertEquals(listOf("c1", "c3", "c5"), accepted.map { it.callId })
        assertEquals(3, dedup.seenCount)

        // Same call in a later batch of the same round is still a duplicate.
        val secondBatch = listOf(
            ToolCallRequest("c6", "open_app", """{"target":"youtube","slot":"left"}"""),
            ToolCallRequest("c7", "recenter_space", "{}"),
        )
        assertEquals(listOf("c7"), dedup.filterNew(secondBatch).map { it.callId })

        // Empty batch is a no-op.
        assertTrue(dedup.filterNew(emptyList()).isEmpty())

        dedup.beginRound()
        assertEquals(listOf("c1"), dedup.filterNew(calls.take(1)).map { it.callId })
    }

    @Test
    fun duplicateQueriesArePureAndStaticDeduplicateMatchesFilterNew() {
        val calls = listOf(
            ToolCallRequest("c1", "open_app", """{"target":"netflix"}"""),
            ToolCallRequest("c2", "open_app", """{"target":"netflix"}"""),
            ToolCallRequest("c3", "audio_control", """{"mute":true}"""),
            ToolCallRequest("c4", "open_app", """{"target":"netflix"}"""),
        )
        val dedup = ToolCallDeduplicator()
        val duplicates = dedup.findDuplicates(calls)
        assertEquals(listOf("c2", "c4"), duplicates.map { it.callId })
        assertEquals(setOf("c2", "c4"), dedup.duplicateCallIds(calls))
        // Queries must not pollute round state.
        assertEquals(0, dedup.seenCount)
        assertFalse(dedup.isDuplicate(calls.first()))

        val staticResult = ToolCallDeduplicator.deduplicate(calls)
        assertEquals(listOf("c1", "c3"), staticResult.map { it.callId })
        assertEquals(staticResult.map { it.callId }, dedup.filterNew(calls).map { it.callId })

        assertTrue(ToolCallDeduplicator.deduplicate(emptyList()).isEmpty())
        assertTrue(dedup.findDuplicates(emptyList()).isEmpty())
        assertTrue(dedup.duplicateCallIds(emptyList()).isEmpty())
    }

    @Test
    fun canonicalKeySeesBlankAndMalformedArgumentsDeterministically() {
        assertEquals(
            ToolCallDeduplicator.canonicalKey("recenter_space", ""),
            ToolCallDeduplicator.canonicalKey("recenter_space", "   "),
        )
        assertEquals(
            ToolCallDeduplicator.canonicalKey("recenter_space", "{}"),
            ToolCallDeduplicator.canonicalKey("recenter_space", ""),
        )
        assertEquals(
            ToolCallDeduplicator.canonicalKey("custom", "{ bad   args"),
            ToolCallDeduplicator.canonicalKey("CUSTOM", "{ bad args"),
        )
        assertTrue(
            ToolCallDeduplicator.canonicalKey("custom", "{ bad args") !=
                ToolCallDeduplicator.canonicalKey("custom", "{ bad other"),
        )
    }

    // -----------------------------------------------------------------------
    // DeltaCoalescer
    // -----------------------------------------------------------------------

    @Test
    fun coalescesMicroDeltasAndFlushesOnIntervalTick() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 50, maxBufferedChars = 100)

        assertFalse(coalescer.append("Hel", 100, emit))
        assertFalse(coalescer.append("lo ", 120, emit))
        assertFalse(coalescer.append("world", 140, emit))
        assertTrue(emitted.isEmpty())
        assertEquals(11, coalescer.bufferedChars)
        assertEquals("Hello world", coalescer.pendingText)
        assertEquals(100L, coalescer.pendingSinceMs)

        // 49 ms elapsed: not yet due.
        assertFalse(coalescer.tick(149, emit))
        assertTrue(emitted.isEmpty())
        // 50 ms elapsed: flush one smooth burst.
        assertTrue(coalescer.tick(150, emit))
        assertEquals(listOf("Hello world"), emitted)
        assertFalse(coalescer.hasBufferedText)
        assertEquals(0, coalescer.bufferedChars)
        assertEquals("", coalescer.pendingText)
        assertNull(coalescer.pendingSinceMs)
        assertFalse(coalescer.tick(160, emit))
        assertEquals(1, emitted.size)
    }

    @Test
    fun appendItselfFlushesOnceIntervalElapsed() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 50, maxBufferedChars = 100)

        assertFalse(coalescer.append("Hello", 0, emit))
        assertFalse(coalescer.append(" there", 49, emit))
        assertTrue(emitted.isEmpty())
        // Appending at t=50 triggers the interval flush with the new delta included.
        assertTrue(coalescer.append("!", 50, emit))
        assertEquals(listOf("Hello there!"), emitted)
        assertFalse(coalescer.hasBufferedText)
    }

    @Test
    fun timerStartsAtFirstBufferedDeltaAndNotAtSubsequentDeltas() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 50, maxBufferedChars = 100)

        assertFalse(coalescer.append("a", 100, emit))
        assertFalse(coalescer.append("b", 140, emit))
        assertFalse(coalescer.append("c", 149, emit))
        assertTrue(emitted.isEmpty())
        assertEquals(100L, coalescer.pendingSinceMs)
        assertTrue(coalescer.append("d", 150, emit))
        assertEquals(listOf("abcd"), emitted)
    }

    @Test
    fun zeroFlushIntervalEmitsEveryNonEmptyAppendImmediately() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 0, maxBufferedChars = 100)

        assertTrue(coalescer.append("a", 10, emit))
        assertTrue(coalescer.append("b", 10, emit))
        assertTrue(coalescer.append("c", 10, emit))
        assertEquals(listOf("a", "b", "c"), emitted)
        assertFalse(coalescer.hasBufferedText)
        assertFalse(coalescer.tick(100, emit))
        assertEquals(3, emitted.size)
    }

    @Test
    fun maxBufferedCharsTriggersImmediateBurstAndRestartsTimer() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 1000, maxBufferedChars = 5)

        assertFalse(coalescer.append("abc", 0, emit))
        assertTrue(coalescer.append("de", 10, emit))
        assertEquals(listOf("abcde"), emitted)
        assertFalse(coalescer.hasBufferedText)

        // New buffer starts its own timer at t=20.
        assertFalse(coalescer.append("f", 20, emit))
        assertEquals(20L, coalescer.pendingSinceMs)
        assertFalse(coalescer.tick(1019, emit))
        assertTrue(coalescer.tick(1020, emit))
        assertEquals(listOf("abcde", "f"), emitted)
    }

    @Test
    fun singleDeltaLargerThanMaxBufferedCharsFlushesOnce() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 1000, maxBufferedChars = 4)

        assertTrue(coalescer.append("0123456789", 0, emit))
        assertEquals(listOf("0123456789"), emitted)
        assertFalse(coalescer.hasBufferedText)
    }

    @Test
    fun sentencePunctuationFlushesImmediatelyForEachTerminator() {
        for (punctuation in listOf('.', '!', '?')) {
            val emitted = mutableListOf<String>()
            val emit: (String) -> Unit = { emitted += it }
            val coalescer = DeltaCoalescer(flushIntervalMs = 10_000, maxBufferedChars = 1000)

            assertFalse(coalescer.append("Hello", 0, emit))
            assertFalse(coalescer.append(" world", 1, emit))
            assertTrue(coalescer.append("$punctuation", 2, emit))
            assertEquals(listOf("Hello world$punctuation"), emitted)
            assertFalse(coalescer.hasBufferedText)
            assertNull(coalescer.pendingSinceMs)
        }
    }

    @Test
    fun punctuationAnywhereInDeltaFlushesAccumulatedBufferImmediately() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 10_000, maxBufferedChars = 1000)

        assertFalse(coalescer.append("Opening YouTube", 0, emit))
        assertTrue(coalescer.append(" now. Next words", 5, emit))
        assertEquals(listOf("Opening YouTube now. Next words"), emitted)
        assertFalse(coalescer.hasBufferedText)
    }

    @Test
    fun nonSentencePunctuationDoesNotFlushEarly() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 50, maxBufferedChars = 1000)

        assertFalse(coalescer.append("Hello, world: okay;", 0, emit))
        assertFalse(coalescer.append(" -- fine", 10, emit))
        assertTrue(emitted.isEmpty())
        assertTrue(coalescer.tick(50, emit))
        assertEquals(listOf("Hello, world: okay; -- fine"), emitted)
    }

    @Test
    fun customSentencePunctuationSetIsRespected() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(
            flushIntervalMs = 10_000,
            maxBufferedChars = 100,
            sentencePunctuation = setOf('。'),
        )

        assertFalse(coalescer.append("Hello.", 0, emit))
        assertTrue(coalescer.append("你好。", 1, emit))
        assertEquals(listOf("Hello.你好。"), emitted)
    }

    @Test
    fun whitespaceAndEmptyDeltasAreHandledCorrectly() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 10, maxBufferedChars = 100)

        // Empty deltas are ignored and do not start the timer.
        assertFalse(coalescer.append("", 100, emit))
        assertFalse(coalescer.hasBufferedText)
        assertNull(coalescer.pendingSinceMs)

        // Whitespace-only micro-deltas are meaningful speech text.
        assertFalse(coalescer.append(" ", 200, emit))
        assertFalse(coalescer.append(" ", 201, emit))
        assertEquals("  ", coalescer.pendingText)
        assertTrue(coalescer.tick(210, emit))
        assertEquals(listOf("  "), emitted)

        // Empty delta after buffered text doesn't flush or reset the timer.
        assertFalse(coalescer.append("hi", 300, emit))
        assertFalse(coalescer.append("", 315, emit))
        assertEquals("hi", coalescer.pendingText)
        assertTrue(coalescer.tick(310, emit))
        assertEquals(listOf("  ", "hi"), emitted)
    }

    @Test
    fun flushEmitsOnlyWhenNonEmptyAndFlushAndGetDrainsBuffer() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 1000, maxBufferedChars = 100)

        assertFalse(coalescer.flush(emit))
        assertEquals("", coalescer.flushAndGet())
        assertTrue(emitted.isEmpty())

        assertFalse(coalescer.append("tail", 0, emit))
        assertTrue(coalescer.flush(emit))
        assertEquals(listOf("tail"), emitted)
        assertFalse(coalescer.flush(emit))
        assertEquals(1, emitted.size)

        assertFalse(coalescer.append("drain me", 100, emit))
        assertEquals("drain me", coalescer.flushAndGet())
        assertFalse(coalescer.hasBufferedText)
        assertNull(coalescer.pendingSinceMs)
        assertEquals(1, emitted.size)
    }

    @Test
    fun resetClearsPendingTextAndRestartsTimer() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 50, maxBufferedChars = 100)

        assertFalse(coalescer.append("cancelled text", 0, emit))
        coalescer.reset()
        assertFalse(coalescer.hasBufferedText)
        assertNull(coalescer.pendingSinceMs)
        assertFalse(coalescer.tick(100, emit))
        assertTrue(emitted.isEmpty())

        // Timer starts fresh from the next buffered delta.
        assertFalse(coalescer.append("new", 1000, emit))
        assertFalse(coalescer.tick(1049, emit))
        assertTrue(coalescer.tick(1050, emit))
        assertEquals(listOf("new"), emitted)
    }

    @Test
    fun afterPunctuationFlushNextBurstGetsItsOwnTimer() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 50, maxBufferedChars = 100)

        assertFalse(coalescer.append("First", 0, emit))
        assertTrue(coalescer.append(".", 5, emit))
        assertEquals(listOf("First."), emitted)

        assertFalse(coalescer.append("Second", 10, emit))
        assertEquals(10L, coalescer.pendingSinceMs)
        assertFalse(coalescer.tick(59, emit))
        assertTrue(coalescer.tick(60, emit))
        assertEquals(listOf("First.", "Second"), emitted)
    }

    @Test
    fun clockBasedOverloadsWorkWithDefaultClock() {
        val emitted = mutableListOf<String>()
        val emit: (String) -> Unit = { emitted += it }
        val coalescer = DeltaCoalescer(flushIntervalMs = 60_000, maxBufferedChars = 100)

        assertFalse(coalescer.append("slow ", emit))
        assertFalse(coalescer.append("burst", emit))
        assertTrue(emitted.isEmpty())
        // tick() with a long interval should not be due yet.
        assertFalse(coalescer.tick(emit))
        assertTrue(coalescer.flush(emit))
        assertEquals(listOf("slow burst"), emitted)
    }

    @Test
    fun constructorValidatesIntervalAndBufferSize() {
        assertThrows(IllegalArgumentException::class.java) {
            DeltaCoalescer(flushIntervalMs = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeltaCoalescer(maxBufferedChars = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DeltaCoalescer(maxBufferedChars = -5)
        }
        // Boundary values are accepted.
        val zeroInterval = DeltaCoalescer(flushIntervalMs = 0, maxBufferedChars = 1)
        val emitted = mutableListOf<String>()
        assertTrue(zeroInterval.append("x", 0) { emitted += it })
        assertEquals(listOf("x"), emitted)
    }
}
