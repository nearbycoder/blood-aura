package com.bloodaura.openai.agent

import com.bloodaura.openai.perf.TokenBudgetEstimator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SpatialMeetingSummaryAgentTest {

    private val agent = SpatialMeetingSummaryAgent()

    private fun seg(
        speaker: String,
        text: String,
        startMs: Long,
        endMs: Long = 0L,
    ) = TranscriptSegment(speaker = speaker, text = text, startMs = startMs, endMs = endMs)

    private val sampleTranscript = listOf(
        seg("Alice", "Good morning everyone. We decided to launch the new dashboard on Friday.", 0, 15_000),
        seg("Bob", "Great. Alice will send the release notes by Thursday.", 15_000, 25_000),
        seg("Alice", "Bob, can you review the final budget before Monday?", 25_000, 40_000),
        seg("Carol", "I'll update the customer FAQ tomorrow.", 40_000, 50_000),
        seg("Bob", "Should we invite the sales team to the demo?", 50_000, 65_000),
        seg("Carol", "Let's have Dave follow up with the vendor next week.", 65_000, 75_000),
    )

    // ── Offline deterministic extraction ────────────────────────────────────

    @Test
    fun summarizeOffline_extractsFullStructuredReport() {
        val report = agent.summarizeOffline(sampleTranscript, title = "Q3 Launch Sync")

        assertEquals("Q3 Launch Sync", report.title)
        assertEquals(
            listOf("We decided to launch the new dashboard on Friday."),
            report.keyDecisions,
        )
        assertEquals(
            listOf(
                ActionItem(owner = "Alice", task = "send the release notes", dueHint = "by Thursday"),
                ActionItem(owner = "Bob", task = "review the final budget", dueHint = "before Monday"),
                ActionItem(owner = "Carol", task = "update the customer FAQ", dueHint = "tomorrow"),
                ActionItem(owner = "Dave", task = "follow up with the vendor", dueHint = "next week"),
            ),
            report.actionItems,
        )
        assertEquals(
            listOf("Should we invite the sales team to the demo?"),
            report.openQuestions,
        )
        assertTrue(report.conciseMarkdown.startsWith("# Q3 Launch Sync\n"))
        assertTrue(report.conciseMarkdown.contains("## Speaking Shares"))
        assertTrue(report.conciseMarkdown.contains("## Key Decisions"))
        assertTrue(report.conciseMarkdown.contains("## Action Items"))
        assertTrue(report.conciseMarkdown.contains("## Open Questions"))
        assertTrue(report.conciseMarkdown.contains("- Alice: 40.0% (2 segments)"))
        assertTrue(report.conciseMarkdown.contains("- Bob: 33.3% (2 segments)"))
        assertTrue(report.conciseMarkdown.contains("- Carol: 26.7% (2 segments)"))
        assertTrue(
            report.conciseMarkdown.contains(
                "- [ ] Alice: send the release notes (due: by Thursday)",
            ),
        )
        assertTrue(report.conciseMarkdown.contains("- Should we invite the sales team to the demo?"))
        assertTrue(report.conciseMarkdown.contains("Generated offline by Blood Aura"))
    }

    @Test
    fun summarizeOffline_participantSpeakingSharesUseDurationsAndSumToOne() {
        val report = agent.summarizeOffline(sampleTranscript)
        val shares = report.participantSpeakingShares

        assertEquals(listOf("Alice", "Bob", "Carol"), shares.map { it.speaker })
        assertEquals(0.4, shares[0].share, 0.0001)
        assertEquals(0.3333, shares[1].share, 0.0001)
        assertEquals(0.2667, shares[2].share, 0.0001)
        assertEquals(30_000L, shares[0].speakingMs)
        assertEquals(25_000L, shares[1].speakingMs)
        assertEquals(20_000L, shares[2].speakingMs)
        assertEquals(2, shares[0].segmentCount)
        assertEquals(1.0, shares.sumOf { it.share }, 0.001)
    }

    @Test
    fun summarizeOffline_isFullyDeterministicAcrossRepeatedAndReorderedInput() {
        val first = agent.summarizeOffline(sampleTranscript, title = "Sync")
        val second = agent.summarizeOffline(sampleTranscript, title = "Sync")
        val reversed = agent.summarizeOffline(sampleTranscript.reversed(), title = "Sync")

        assertEquals(first, second)
        assertEquals(first.toJson(), second.toJson())
        assertEquals(first, reversed)
        assertEquals(first.conciseMarkdown, reversed.conciseMarkdown)
    }

    @Test
    fun summarizeOffline_ordersSegmentsByTimestampForExtraction() {
        val shuffled = listOf(
            seg("Bob", "I'll book the venue tomorrow.", 30_000, 35_000),
            seg("Alice", "We decided to hold the launch in May.", 0, 10_000),
            seg("Alice", "Can we afford the larger venue?", 10_000, 20_000),
        )
        val report = agent.summarizeOffline(shuffled)
        assertEquals(listOf("We decided to hold the launch in May."), report.keyDecisions)
        assertEquals(listOf("Can we afford the larger venue?"), report.openQuestions)
        assertEquals(
            listOf(ActionItem(owner = "Bob", task = "book the venue", dueHint = "tomorrow")),
            report.actionItems,
        )
    }

    @Test
    fun summarizeOffline_fallsBackToWordCountWhenTimestampsMissing() {
        val report = agent.summarizeOffline(
            listOf(
                seg("Alice", "one two three four", startMs = 0L, endMs = 0L),
                seg("Bob", "one two", startMs = 0L, endMs = 0L),
            ),
        )
        assertEquals(listOf("Alice", "Bob"), report.participantSpeakingShares.map { it.speaker })
        assertEquals(0.6667, report.participantSpeakingShares[0].share, 0.0001)
        assertEquals(0.3333, report.participantSpeakingShares[1].share, 0.0001)
        assertEquals(1_600L, report.participantSpeakingShares[0].speakingMs)
        assertEquals(800L, report.participantSpeakingShares[1].speakingMs)
    }

    @Test
    fun summarizeOffline_blankSpeakerFallsBackToUnknownAndBlankSegmentsIgnored() {
        val report = agent.summarizeOffline(
            listOf(
                seg("   ", "We agreed to ship on Monday.", 0, 5_000),
                seg("Bob", "   ", 5_000, 10_000),
            ),
        )
        assertEquals(1, report.participantSpeakingShares.size)
        assertEquals(SpatialMeetingSummaryAgent.UNKNOWN_SPEAKER, report.participantSpeakingShares.single().speaker)
        assertEquals(1.0, report.participantSpeakingShares.single().share, 0.0001)
        assertEquals(listOf("We agreed to ship on Monday."), report.keyDecisions)
    }

    @Test
    fun summarizeOffline_emptyTranscriptProducesWellFormedEmptyReport() {
        val report = agent.summarizeOffline(emptyList())

        assertEquals(SpatialMeetingSummaryAgent.DEFAULT_MEETING_TITLE, report.title)
        assertTrue(report.participantSpeakingShares.isEmpty())
        assertTrue(report.keyDecisions.isEmpty())
        assertTrue(report.actionItems.isEmpty())
        assertTrue(report.openQuestions.isEmpty())
        assertTrue(report.conciseMarkdown.contains("# Spatial Meeting Summary"))
        assertTrue(report.conciseMarkdown.contains("## Speaking Shares\n- None"))
        assertTrue(report.conciseMarkdown.contains("## Key Decisions\n- None"))
        assertTrue(report.conciseMarkdown.contains("## Action Items\n- None"))
        assertTrue(report.conciseMarkdown.contains("## Open Questions\n- None"))
    }

    @Test
    fun summarizeOffline_derivesDeterministicTitleFromKeywordsWhenNoneProvided() {
        val report = agent.summarizeOffline(
            listOf(
                seg("Alice", "Budget launch plan. Budget launch.", 0, 5_000),
            ),
        )
        assertEquals("Budget Launch Plan", report.title)
    }

    @Test
    fun summarizeOffline_explicitTitleOverridesDerivedTitleAndIsTrimmed() {
        val report = agent.summarizeOffline(
            listOf(seg("Alice", "Budget launch plan budget launch.", 0, 5_000)),
            title = "   Board   Review   ",
        )
        assertEquals("Board Review", report.title)
    }

    @Test
    fun summarizeOffline_extractsActionItemVariants() {
        val report = agent.summarizeOffline(
            listOf(
                seg("Alice", "Action item: Carol to book the room by EOD.", 0, 5_000),
                seg("Bob", "Bob, please review the PR.", 5_000, 10_000),
                seg("Alice", "Can you share the slides tomorrow?", 10_000, 15_000),
                seg("Carol", "We need to prepare the demo next week.", 15_000, 20_000),
            ),
        )
        assertEquals(
            listOf(
                ActionItem(owner = "Carol", task = "book the room", dueHint = "by EOD"),
                ActionItem(owner = "Bob", task = "review the PR", dueHint = null),
                ActionItem(owner = "Alice", task = "share the slides", dueHint = "tomorrow"),
                ActionItem(
                    owner = SpatialMeetingSummaryAgent.UNASSIGNED_OWNER,
                    task = "prepare the demo",
                    dueHint = "next week",
                ),
            ),
            report.actionItems,
        )
        // A direct "Can you ..." request is an action, not an open question.
        assertTrue(report.openQuestions.isEmpty())
    }

    @Test
    fun summarizeOffline_extractsDecisionCuesAndOpenQuestions() {
        val report = agent.summarizeOffline(
            listOf(
                seg("Alice", "We agreed to use the new vendor.", 0, 5_000),
                seg("Bob", "Let's move the beta to Thursday.", 5_000, 10_000),
                seg("Carol", "How should we handle onboarding?", 10_000, 15_000),
                seg("Alice", "When is the next design review", 15_000, 20_000),
                seg("Bob", "We'll go with the blue theme.", 20_000, 25_000),
            ),
        )
        assertEquals(
            listOf(
                "We agreed to use the new vendor.",
                "Let's move the beta to Thursday.",
                "We'll go with the blue theme.",
            ),
            report.keyDecisions,
        )
        assertEquals(
            listOf(
                "How should we handle onboarding?",
                "When is the next design review?",
            ),
            report.openQuestions,
        )
        assertTrue(report.actionItems.isEmpty())
    }

    @Test
    fun summarizeOffline_deduplicatesRepeatedDecisionsActionsAndQuestions() {
        val report = agent.summarizeOffline(
            listOf(
                seg("Alice", "We decided to ship Friday. Alice will email the deck by Friday.", 0, 5_000),
                seg("Bob", "We decided to ship Friday. Alice will email the deck by Friday.", 5_000, 10_000),
                seg("Carol", "Are we ready for launch?", 10_000, 15_000),
                seg("Carol", "Are we ready for launch?", 15_000, 20_000),
            ),
        )
        assertEquals(1, report.keyDecisions.size)
        assertEquals(1, report.actionItems.size)
        assertEquals(1, report.openQuestions.size)
    }

    @Test
    fun summarizeOffline_respectsConfiguredListLimits() {
        val limited = SpatialMeetingSummaryAgent(
            maxKeyDecisions = 1,
            maxActionItems = 2,
            maxOpenQuestions = 1,
        )
        val report = limited.summarizeOffline(
            listOf(
                seg(
                    "Alice",
                    "We decided to ship. We agreed to test. Alice will write docs. " +
                        "Bob will call the vendor. Carol will update budget. " +
                        "Who owns QA? When is launch?",
                    0,
                    10_000,
                ),
            ),
        )
        assertEquals(1, report.keyDecisions.size)
        assertEquals(2, report.actionItems.size)
        assertEquals(1, report.openQuestions.size)
    }

    @Test
    fun constructorRejectsNonPositiveLimits() {
        try {
            SpatialMeetingSummaryAgent(maxKeyDecisions = 0)
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maxKeyDecisions"))
        }
        try {
            SpatialMeetingSummaryAgent(maxActionItems = -1)
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maxActionItems"))
        }
        try {
            SpatialMeetingSummaryAgent(maxOpenQuestions = 0)
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maxOpenQuestions"))
        }
    }

    @Test
    fun summarize_isAliasForSummarizeOffline() {
        assertEquals(
            agent.summarizeOffline(sampleTranscript, title = "Alias"),
            agent.summarize(sampleTranscript, title = "Alias"),
        )
    }

    // ── Sensitive-token redaction ───────────────────────────────────────────

    @Test
    fun stripSensitiveTokens_redactsCredentialsAndPii() {
        val fakeOpenAiKey = listOf("sk", "proj", "AbCdEf1234567890").joinToString("-")
        val raw = "Email alice@example.com, key $fakeOpenAiKey, " +
            "Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abc123XYZ, " +
            "token=abc123, password=hunter2, card 4111 1111 1111 1111, " +
            "phone 555-123-4567, ssn 123-45-6789, jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature123"
        val redacted = agent.stripSensitiveTokens(raw)

        assertFalse(redacted.contains("alice@example.com"))
        assertFalse(redacted.contains(fakeOpenAiKey))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("4111 1111 1111 1111"))
        assertFalse(redacted.contains("555-123-4567"))
        assertFalse(redacted.contains("123-45-6789"))

        assertTrue(redacted.contains("[REDACTED_EMAIL]"))
        assertTrue(redacted.contains("[REDACTED_API_KEY]"))
        assertTrue(redacted.contains("Bearer [REDACTED_TOKEN]"))
        assertTrue(redacted.contains("[REDACTED_SECRET]"))
        assertTrue(redacted.contains("[REDACTED_CARD]"))
        assertTrue(redacted.contains("[REDACTED_PHONE]"))
        assertTrue(redacted.contains("[REDACTED_ID]"))
        assertTrue(redacted.contains("[REDACTED_JWT]"))
    }

    @Test
    fun redactRule_reportsCountsAndIsIdempotentOnText() {
        val fakeKey = "sk-" + "AbCdEf1234567890"
        val first = MeetingSensitiveDataRedactor.redact(
            "password=hunter2 and email alice@example.com or key $fakeKey",
        )
        assertTrue(first.redactionCount >= 3)
        val second = MeetingSensitiveDataRedactor.redact(first.text)
        assertEquals(first.text, second.text)
        assertEquals(0, second.redactionCount)
    }

    @Test
    fun stripSensitiveTokens_leavesOrdinaryMeetingTextUntouched() {
        val text = "We decided to ship v2.0 on Friday at 10:30. Alice will send the deck."
        assertEquals(text, agent.stripSensitiveTokens(text))
    }

    @Test
    fun redactorHandlesPrivateKeysAndProviderTokens() {
        val pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA\n-----END RSA PRIVATE KEY-----"
        val fakeGh = "ghp" + "_abcdefghijklmnopqrstuvwxyz0123456789"
        val fakeAws = "AK" + "IAABCDEFGHIJKLMNOP"
        val raw = "$pem $fakeGh $fakeAws"
        val redacted = MeetingSensitiveDataRedactor.redact(raw)

        assertFalse(redacted.text.contains("PRIVATE KEY"))
        assertFalse(redacted.text.contains("ghp" + "_"))
        assertFalse(redacted.text.contains("AK" + "IA"))
        assertTrue(redacted.text.contains(MeetingSensitiveDataRedactor.REDACTED_PRIVATE_KEY))
        assertTrue(redacted.text.contains(MeetingSensitiveDataRedactor.REDACTED_CREDENTIAL))
        assertTrue(redacted.redactionCount >= 3)
    }

    // ── OpenAI structured-JSON prompt builder ───────────────────────────────

    @Test
    fun buildOpenAiSummaryPrompt_returnsResponsesStructuredJsonSchemaRequest() {
        val prompt = agent.buildOpenAiSummaryPrompt(
            segments = listOf(
                seg("Alice", "We decided to launch on Friday.", 0, 5_000),
                seg("Bob", "Alice will send the notes by Thursday.", 5_000, 10_000),
            ),
            maxTokens = 2_400,
        )
        val root = Json.parseToJsonElement(prompt).jsonObject

        assertEquals("/v1/responses", root["endpoint"]!!.jsonPrimitive.content)
        val responseFormat = root["response_format"]!!.jsonObject
        assertEquals("json_schema", responseFormat["type"]!!.jsonPrimitive.content)
        assertEquals(SpatialMeetingSummaryAgent.RESPONSE_SCHEMA_NAME, responseFormat["name"]!!.jsonPrimitive.content)
        assertEquals("true", responseFormat["strict"]!!.jsonPrimitive.content)
        val schema = responseFormat["schema"]!!.jsonObject
        val required = schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(
            listOf(
                "title",
                "participantSpeakingShares",
                "keyDecisions",
                "actionItems",
                "openQuestions",
                "conciseMarkdown",
            ),
            required,
        )
        val actionProps = schema["properties"]!!.jsonObject["actionItems"]!!.jsonObject["items"]!!
            .jsonObject["properties"]!!.jsonObject
        assertEquals(listOf("owner", "task", "dueHint"), actionProps.keys.toList())

        val inputText = root["input"]!!.jsonArray.single().jsonObject["content"]!!
            .jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(inputText.contains("[00:00] Alice: We decided to launch on Friday."))
        assertTrue(inputText.contains("[00:05] Bob: Alice will send the notes by Thursday."))
    }

    @Test
    fun buildOpenAiSummaryPrompt_stripsSensitiveTokensBeforeCloudHandoff() {
        val fakeKey = listOf("sk", "proj", "AbCdEf1234567890").joinToString("-")
        val segments = listOf(
            seg(
                "alice@example.com",
                "Use API key $fakeKey and password=hunter2.",
                0,
                5_000,
            ),
            seg(
                "Bob",
                "Email me at bob@example.com or call 555-123-4567. " +
                    "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.sig123456",
                5_000,
                10_000,
            ),
            seg("Carol", "My token=secretvalue123 is in the vault.", 10_000, 15_000),
        )
        val plan = agent.planOpenAiSummaryPrompt(segments, maxTokens = 2_400)

        assertFalse(plan.prompt.contains("alice@example.com"))
        assertFalse(plan.prompt.contains("bob@example.com"))
        assertFalse(plan.prompt.contains(fakeKey))
        assertFalse(plan.prompt.contains("hunter2"))
        assertFalse(plan.prompt.contains("secretvalue123"))
        assertFalse(plan.prompt.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(plan.prompt.contains("555-123-4567"))
        assertTrue(plan.prompt.contains("[REDACTED_EMAIL]"))
        assertTrue(plan.prompt.contains("[REDACTED_API_KEY]"))
        assertTrue(plan.prompt.contains("[REDACTED_SECRET]"))
        assertTrue(plan.prompt.contains("[REDACTED_PHONE]"))
        assertTrue(plan.prompt.contains("[REDACTED_TOKEN]"))
        assertTrue(plan.redactedSensitiveTokenCount >= 6)
        assertEquals(3, plan.includedSegmentCount)
        assertEquals(3, plan.totalSegmentCount)
        assertFalse(plan.wasTruncated)
        // Redacted text still forms valid JSON.
        assertNotNull(Json.parseToJsonElement(plan.prompt).jsonObject["input"])
    }

    @Test
    fun buildOpenAiSummaryPrompt_respectsTokenBudgetAndTruncatesChronologically() {
        val segments = (0 until 60).map { index ->
            seg(
                "Speaker$index",
                "Segment number $index discusses the budget planning milestone $index and " +
                    "the launch schedule for the upcoming quarter in detail.",
                startMs = index * 10_000L,
                endMs = index * 10_000L + 5_000L,
            )
        }
        val plan = agent.planOpenAiSummaryPrompt(segments, maxTokens = 800)

        assertTrue(plan.fitsBudget)
        assertTrue(plan.estimatedTokens <= 800)
        assertEquals(800, plan.maxTokens)
        assertTrue(plan.wasTruncated)
        assertTrue(plan.includedSegmentCount in 1 until 60)
        assertTrue(plan.totalSegmentCount == 60)
        assertTrue(plan.prompt.contains("Segment number 0 "))
        assertFalse(plan.prompt.contains("Segment number 59 "))
        assertNotNull(Json.parseToJsonElement(plan.prompt).jsonObject["response_format"])
    }

    @Test
    fun promptBudgetSanitizesEvenSegmentsOmittedByBudget() {
        val fakeLiveKey = "sk-" + "liveSupers3cretValue12345"
        val segments = (0 until 40).map { index ->
            seg(
                "Speaker$index",
                "Filler planning line $index with enough words to consume the token budget quickly.",
                startMs = index * 1_000L,
                endMs = index * 1_000L + 500L,
            )
        } + seg("Dave", "The key is $fakeLiveKey and dave@example.com.", 100_000L, 101_000L)

        val plan = agent.planOpenAiSummaryPrompt(segments, maxTokens = 800)

        assertTrue(plan.wasTruncated)
        assertTrue(plan.includedSegmentCount < segments.size)
        assertFalse(plan.prompt.contains(fakeLiveKey))
        assertFalse(plan.prompt.contains("dave@example.com"))
        // Secret was redacted before budget truncation, so it is still counted.
        assertTrue(plan.redactedSensitiveTokenCount >= 2)
        assertTrue(plan.estimatedTokens <= 800)
    }

    @Test
    fun promptWithGenerousBudgetIncludesEverySegmentUntruncated() {
        val segments = listOf(
            seg("Alice", "We decided to launch on Friday.", 0, 5_000),
            seg("Bob", "Alice will send the notes by Thursday.", 5_000, 10_000),
            seg("Carol", "Are we ready?", 10_000, 15_000),
        )
        val plan = agent.planOpenAiSummaryPrompt(segments, maxTokens = 2_400)

        assertFalse(plan.wasTruncated)
        assertTrue(plan.fitsBudget)
        assertEquals(3, plan.includedSegmentCount)
        assertEquals(3, plan.totalSegmentCount)
        assertTrue(plan.prompt.contains("We decided to launch on Friday."))
        assertTrue(plan.prompt.contains("Alice will send the notes by Thursday."))
        assertTrue(plan.prompt.contains("Are we ready?"))
    }

    @Test
    fun promptWithEmptyTranscriptIsValidAndFits() {
        val plan = agent.planOpenAiSummaryPrompt(emptyList(), maxTokens = 2_400)

        assertFalse(plan.wasTruncated)
        assertEquals(0, plan.includedSegmentCount)
        assertEquals(0, plan.totalSegmentCount)
        assertEquals(0, plan.redactedSensitiveTokenCount)
        assertTrue(plan.fitsBudget)
        val root = Json.parseToJsonElement(plan.prompt).jsonObject
        val text = root["input"]!!.jsonArray.single().jsonObject["content"]!!
            .jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.contains("(no transcript segments)"))
    }

    @Test
    fun promptTooSmallForSchemaFallsBackToCompactStructuredPrompt() {
        val segments = listOf(
            seg("Alice", "We decided to launch on Friday.", 0, 5_000),
            seg("Bob", "Alice will send the notes by Thursday.", 5_000, 10_000),
        )
        // Larger than the compact skeleton (~60-90 tokens) but smaller than the
        // full schema skeleton.
        val maxTokens = 220
        val plan = agent.planOpenAiSummaryPrompt(segments, maxTokens = maxTokens)

        assertTrue(plan.fitsBudget)
        assertTrue(plan.estimatedTokens <= maxTokens)
        val root = Json.parseToJsonElement(plan.prompt).jsonObject
        assertEquals("json_schema", root["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(root.contains("instructions"))
        assertTrue(root["input"]!!.jsonPrimitive.content.contains("Alice"))
    }

    @Test
    fun promptWithTinyBudgetReturnsValidMinimalJson() {
        val plan = agent.planOpenAiSummaryPrompt(
            listOf(seg("Alice", "We decided to launch on Friday.", 0, 5_000)),
            maxTokens = 40,
        )

        assertTrue(plan.fitsBudget)
        assertTrue(plan.wasTruncated)
        assertEquals(0, plan.includedSegmentCount)
        val root = Json.parseToJsonElement(plan.prompt).jsonObject
        assertEquals("json_schema", root["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertFalse(plan.prompt.contains("launch"))
    }

    @Test
    fun promptBetweenSkeletonAndFirstSegmentTruncatesFirstLineToFittingPrefix() {
        val emptyPlan = agent.planOpenAiSummaryPrompt(emptyList(), maxTokens = 2_400)
        val longText = (1..300).joinToString(" ") { "planningword$it" }
        val segment = seg("Alice", longText, 0, 5_000)
        val budget = emptyPlan.estimatedTokens + 25

        val plan = agent.planOpenAiSummaryPrompt(listOf(segment), maxTokens = budget)

        assertTrue(plan.fitsBudget)
        assertTrue(plan.wasTruncated)
        assertEquals(1, plan.includedSegmentCount)
        assertEquals(1, plan.totalSegmentCount)
        val root = Json.parseToJsonElement(plan.prompt).jsonObject
        val inputText = root["input"]!!.jsonArray.single().jsonObject["content"]!!
            .jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(inputText.contains("\u2026"))
        assertFalse(inputText.contains("planningword300"))
    }

    @Test
    fun promptUsesChronologicalTimestampsAndHourFormatting() {
        val segments = listOf(
            seg("Bob", "Second point.", 3_725_000L, 3_730_000L),
            seg("Alice", "First point.", 13_000L, 20_000L),
            seg("Carol", "Opening point.", 0L, 5_000L),
        )
        val prompt = agent.buildOpenAiSummaryPrompt(segments, maxTokens = 2_400)
        val inputText = Json.parseToJsonElement(prompt).jsonObject["input"]!!
            .jsonArray.single().jsonObject["content"]!!
            .jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        val lines = inputText.lines().drop(1)
        assertEquals(
            listOf(
                "[00:00] Carol: Opening point.",
                "[00:13] Alice: First point.",
                "[1:02:05] Bob: Second point.",
            ),
            lines,
        )
    }

    @Test
    fun buildOpenAiSummaryPrompt_requiresPositiveTokenBudget() {
        try {
            agent.buildOpenAiSummaryPrompt(sampleTranscript, maxTokens = 0)
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maxTokens"))
        }
        try {
            agent.planOpenAiSummaryPrompt(sampleTranscript, maxTokens = -10)
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maxTokens"))
        }
    }

    @Test
    fun promptBuilderNeverMutatesInputSegments() {
        val segments = sampleTranscript.toMutableList()
        val snapshot = segments.toList()
        agent.summarizeOffline(segments)
        agent.planOpenAiSummaryPrompt(segments, maxTokens = 2_400)
        assertEquals(snapshot, segments)
    }

    // ── Serialization round-trip ────────────────────────────────────────────

    @Test
    fun meetingSummaryReport_serializesAndDeserializesRoundTrip() {
        val report = agent.summarizeOffline(sampleTranscript, title = "Serialization Check")
        val json = report.toJson()

        assertTrue(json.contains("\"participantSpeakingShares\""))
        assertTrue(json.contains("\"keyDecisions\""))
        assertTrue(json.contains("\"actionItems\""))
        assertTrue(json.contains("\"dueHint\""))
        assertTrue(json.contains("\"openQuestions\""))
        assertTrue(json.contains("\"conciseMarkdown\""))
        assertEquals(report, MeetingSummaryReport.fromJson(json))
    }

    @Test
    fun promptPlanFieldsAreConsistentWithPrompt() {
        val plan = agent.planOpenAiSummaryPrompt(
            listOf(seg("Alice", "Hello team.", 0, 1_000)),
            maxTokens = 2_400,
        )
        assertEquals(plan.prompt, agent.buildOpenAiSummaryPrompt(
            listOf(seg("Alice", "Hello team.", 0, 1_000)),
            maxTokens = 2_400,
        ))
        assertEquals(plan.estimatedTokens, TokenBudgetEstimator.estimateText(plan.prompt))
        assertTrue(plan.fitsBudget)
    }
}
