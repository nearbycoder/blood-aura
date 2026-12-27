package com.bloodaura.openai.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialContextWindowRankerTest {

    private val ranker = SpatialContextWindowRanker()
    private val now = 1_000_000_000_000L
    private val halfLife = SpatialRankingWeights.DEFAULT_RECENCY_HALF_LIFE_MS

    private fun candidate(
        id: String,
        content: String,
        title: String = "",
        kind: SpatialContextKind = SpatialContextKind.WINDOW,
        tags: List<String> = emptyList(),
        isFocused: Boolean = false,
        isGazeTarget: Boolean = false,
        isPinned: Boolean = false,
        isSensitive: Boolean = false,
        updatedAtMillis: Long = 0L,
    ) = SpatialContextCandidate(
        id = id,
        kind = kind,
        title = title,
        content = content,
        tags = tags,
        isFocused = isFocused,
        isGazeTarget = isGazeTarget,
        isPinned = isPinned,
        isSensitive = isSensitive,
        updatedAtMillis = updatedAtMillis,
    )

    // ── Scoring components ──────────────────────────────────────────────────

    @Test
    fun focusedAndGazeTargetItems_rankAbovePlainItems() {
        val items = listOf(
            candidate("plain", "budget notes"),
            candidate("focused", "budget notes", isFocused = true),
            candidate("gaze", "budget notes", isGazeTarget = true),
        )
        val result = ranker.rank("budget", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(3, result.selectedItems.size)
        val byId = result.selectedItems.associateBy { it.id }
        assertTrue(byId.getValue("focused").score > byId.getValue("plain").score)
        assertTrue(byId.getValue("gaze").score > byId.getValue("plain").score)
        assertEquals("focused", result.selectedItems.first().id)
        assertEquals("gaze", result.selectedItems[1].id)
        assertEquals("plain", result.selectedItems.last().id)
    }

    @Test
    fun pinnedItem_getsBonusAboveUnpinnedEquivalent() {
        val items = listOf(
            candidate("plain", "quarterly roadmap", updatedAtMillis = now),
            candidate("pinned", "quarterly roadmap", isPinned = true, updatedAtMillis = now),
        )
        val result = ranker.rank("roadmap", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(listOf("pinned", "plain"), result.selectedItems.map { it.id })
        assertEquals(
            SpatialRankingWeights().pinnedBonus,
            result.selectedItems[0].score - result.selectedItems[1].score,
            1e-9,
        )
    }

    @Test
    fun lexicalOverlap_ranksOnTopicItemFirst() {
        val items = listOf(
            candidate("cooking", "simmer tomato sauce for twenty minutes"),
            candidate("deploy", "roll back the staging deploy before Friday"),
            candidate("weather", "rain expected tomorrow afternoon"),
        )
        val result = ranker.rank("when is the staging deploy", items, maxTokens = 10_000, nowMillis = now)

        assertEquals("deploy", result.selectedItems.first().id)
        assertTrue(
            result.selectedItems.first().score > result.selectedItems[1].score,
        )
    }

    @Test
    fun tagOverlap_contributesToScore() {
        val items = listOf(
            candidate("untagged", "unrelated body text"),
            candidate("tagged", "unrelated body text", tags = listOf("architecture", "design")),
        )
        val result = ranker.rank("design review", items, maxTokens = 10_000, nowMillis = now)

        assertEquals("tagged", result.selectedItems.first().id)
        assertTrue(result.selectedItems.first().score > result.selectedItems[1].score)
    }

    @Test
    fun recencyHalfLifeDecay_halvesScoreAtOneHalfLife() {
        val items = listOf(
            candidate("fresh", "same text", updatedAtMillis = now),
            candidate("old", "same text", updatedAtMillis = now - halfLife),
        )
        val result = ranker.rank("same", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(listOf("fresh", "old"), result.selectedItems.map { it.id })
        val expectedDecayDelta = SpatialRankingWeights().recencyWeight * 0.5
        assertEquals(
            expectedDecayDelta,
            result.selectedItems[0].score - result.selectedItems[1].score,
            1e-9,
        )
    }

    @Test
    fun futureTimestamp_clampsRecencyToFullValue() {
        val items = listOf(
            candidate("future", "same text", updatedAtMillis = now + halfLife),
            candidate("now", "same text", updatedAtMillis = now),
        )
        val result = ranker.rank("same", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(
            result.selectedItems[0].score,
            result.selectedItems[1].score,
            1e-9,
        )
        // Deterministic tie-break: newer updatedAtMillis first.
        assertEquals("future", result.selectedItems.first().id)
    }

    // ── Token budget packing ────────────────────────────────────────────────

    @Test
    fun packing_strictlyRespectsMaxTokensAndSkipsOversizedItem() {
        // Each candidate costs ~8-10 tokens. Budget only fits one mid item.
        val items = listOf(
            candidate("huge", "x".repeat(400), isFocused = true),
            candidate("small", "short note"),
            candidate("tiny", "ok"),
        )
        val maxTokens = ranker.estimateCandidateTokens(items[1])
        assertTrue(ranker.estimateCandidateTokens(items[0]) > maxTokens)
        val result = ranker.rank("", items, maxTokens = maxTokens, nowMillis = now)

        assertTrue(result.usedTokens <= maxTokens)
        assertEquals(maxTokens, result.maxTokens)
        assertEquals(2, result.droppedBudgetCount)
        assertEquals(1, result.selectedItems.size)
        assertEquals("small", result.selectedItems.first().id)
        assertTrue(result.droppedItemCount == 2)
    }

    @Test
    fun packing_greedyIncludesLowerRankedItemWhenHigherRankedDoesNotFit() {
        // Higher score item too large; two smaller lower-score items fit.
        val large = candidate("large", "y".repeat(200), isPinned = true)
        val smallA = candidate("smallA", "alpha")
        val smallB = candidate("smallB", "beta")
        val budget = ranker.estimateCandidateTokens(smallA) + ranker.estimateCandidateTokens(smallB)
        val result = ranker.rank("", listOf(large, smallA, smallB), maxTokens = budget, nowMillis = now)

        assertEquals(listOf("smallA", "smallB"), result.selectedItems.map { it.id })
        assertEquals(budget, result.usedTokens)
        assertEquals(1, result.droppedBudgetCount)
        assertTrue(result.remainingTokens == 0)
    }

    @Test
    fun packing_everythingFits_keepsAllCandidates() {
        val items = listOf(
            candidate("a", "alpha"),
            candidate("b", "beta"),
            candidate("c", "gamma"),
        )
        val result = ranker.rank("alpha", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(3, result.selectedItems.size)
        assertEquals(0, result.droppedItemCount)
        assertEquals(0, result.droppedSensitiveCount)
        assertEquals(0, result.droppedBudgetCount)
        assertEquals(3, result.totalCandidateCount)
        assertEquals(
            result.selectedItems.sumOf { it.tokenCost },
            result.usedTokens,
        )
        assertTrue(result.allCandidatesAccountedFor)
    }

    @Test
    fun zeroBudget_selectsNothingAndDropsAllBudgetEligibleItems() {
        val items = listOf(candidate("a", "alpha"), candidate("b", "beta"))
        val result = ranker.rank("alpha", items, maxTokens = 0, nowMillis = now)

        assertTrue(result.selectedItems.isEmpty())
        assertEquals(0, result.usedTokens)
        assertEquals(0, result.remainingTokens)
        assertEquals(2, result.droppedBudgetCount)
        assertEquals(2, result.droppedItemCount)
        assertTrue(result.allCandidatesAccountedFor)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeBudget_rejected() {
        ranker.rank("", emptyList(), maxTokens = -1, nowMillis = now)
    }

    // ── Sensitive data handling ─────────────────────────────────────────────

    @Test
    fun sensitiveItems_excludedByDefaultAndAudited() {
        val secret = listOf("sk", "proj", "supersecretvalue1234567890").joinToString("-")
        val items = listOf(
            candidate("note", "public architecture notes"),
            candidate(
                id = "secret",
                content = secret,
                isSensitive = true,
                isFocused = true,
                updatedAtMillis = now,
            ),
        )
        val result = ranker.rank("architecture secret", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(listOf("note"), result.selectedItems.map { it.id })
        assertEquals(1, result.droppedSensitiveCount)
        assertEquals(0, result.droppedBudgetCount)
        assertEquals(1, result.droppedItemCount)
        assertEquals(2, result.totalCandidateCount)
        assertFalse(result.selectedItems.any { it.id == "secret" })
        assertFalse(result.toJson().contains(secret))
        assertTrue(result.allCandidatesAccountedFor)
    }

    @Test
    fun sensitiveItems_optInStillNeverEmitRawContent() {
        val secret = "password=hunter2-private-clipboard"
        val items = listOf(
            candidate(
                id = "secret",
                title = "Private vault",
                content = secret,
                tags = listOf("passwords"),
                isSensitive = true,
                isPinned = true,
                updatedAtMillis = now,
            ),
        )
        val result = ranker.rank(
            query = "vault",
            candidates = items,
            maxTokens = 10_000,
            nowMillis = now,
            includeRedactedSensitive = true,
        )

        assertEquals(1, result.selectedItems.size)
        val selected = result.selectedItems.first()
        assertTrue(selected.redacted)
        assertEquals(SpatialContextWindowRanker.REDACTED_SENSITIVE_CONTENT, selected.content)
        assertEquals(SpatialContextWindowRanker.REDACTED_SENSITIVE_TITLE, selected.title)
        assertTrue(selected.tags.isEmpty())
        assertEquals(0, result.droppedSensitiveCount)
        val json = result.toJson()
        assertFalse(json.contains(secret))
        assertFalse(json.contains("Private vault"))
        assertFalse(json.contains("hunter2"))
        assertTrue(json.contains("REDACTED_SENSITIVE"))
    }

    @Test
    fun sensitiveItemWithOptIn_stillDroppedIfRedactedTextExceedsBudget() {
        val items = listOf(
            candidate("secret", "very private content", isSensitive = true),
        )
        val result = ranker.rank(
            query = "",
            candidates = items,
            maxTokens = 0,
            nowMillis = now,
            includeRedactedSensitive = true,
        )
        assertTrue(result.selectedItems.isEmpty())
        assertEquals(0, result.droppedSensitiveCount)
        assertEquals(1, result.droppedBudgetCount)
        assertTrue(result.allCandidatesAccountedFor)
    }

    // ── Determinism and tie-breaking ────────────────────────────────────────

    @Test
    fun tieBreak_usesUpdatedAtThenIdDeterministically() {
        val items = listOf(
            candidate("b", "same content", updatedAtMillis = now),
            candidate("a", "same content", updatedAtMillis = now),
            candidate("newest", "same content", updatedAtMillis = now + 5),
            candidate("oldest", "same content", updatedAtMillis = now - 5),
        )
        val result = ranker.rank("", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(
            listOf("newest", "a", "b", "oldest"),
            result.selectedItems.map { it.id },
        )
    }

    @Test
    fun repeatedRuns_produceIdenticalSelections() {
        val items = listOf(
            candidate("n1", "project launch checklist", tags = listOf("launch"), updatedAtMillis = now),
            candidate("n2", "project launch checklist", tags = listOf("launch"), isPinned = true, updatedAtMillis = now),
            candidate("w1", "launch dashboard", isFocused = true, updatedAtMillis = now - 1000),
            candidate("c1", "clipboard snippet", isSensitive = true, updatedAtMillis = now),
        )
        val first = ranker.rank("launch checklist", items, maxTokens = 50, nowMillis = now)
        val second = ranker.rank("launch checklist", items, maxTokens = 50, nowMillis = now)

        assertEquals(first, second)
        assertEquals(first.selectedItems.map { it.id }, second.selectedItems.map { it.id })
    }

    // ── Query edge cases ────────────────────────────────────────────────────

    @Test
    fun emptyQuery_ranksByStructuralBonusesAndRecencyOnly() {
        val items = listOf(
            candidate("plain", "some text", updatedAtMillis = now - halfLife),
            candidate("pinned", "some text", isPinned = true, updatedAtMillis = now - halfLife),
        )
        val result = ranker.rank("   ", items, maxTokens = 10_000, nowMillis = now)

        assertEquals(listOf("pinned", "plain"), result.selectedItems.map { it.id })
        assertEquals(
            SpatialRankingWeights().pinnedBonus,
            result.selectedItems[0].score - result.selectedItems[1].score,
            1e-9,
        )
    }

    @Test
    fun emptyCandidates_returnsEmptySelectionWithZeroUsage() {
        val result = ranker.rank("anything", emptyList(), maxTokens = 100, nowMillis = now)

        assertTrue(result.selectedItems.isEmpty())
        assertEquals(0, result.usedTokens)
        assertEquals(100, result.maxTokens)
        assertEquals(0, result.totalCandidateCount)
        assertEquals(0, result.droppedItemCount)
        assertTrue(result.allCandidatesAccountedFor)
    }

    @Test
    fun tokenize_isCaseInsensitiveAndSplitsPunctuation() {
        val tokens = SpatialContextWindowRanker.tokenize("Hello, WORLD! deploy_v2 -- staging")
        assertEquals(setOf("hello", "world", "deploy_v2", "staging"), tokens)
        assertTrue(tokens.contains("hello"))
        assertFalse(tokens.contains("hello,"))
    }

    // ── Serialization round-trip ────────────────────────────────────────────

    @Test
    fun selection_serializationRoundTripPreservesEverything() {
        val items = listOf(
            candidate(
                id = "w1",
                kind = SpatialContextKind.WINDOW,
                title = "Deploy dashboard",
                content = "staging deploy status is green",
                tags = listOf("deploy"),
                isFocused = true,
                updatedAtMillis = now,
            ),
            candidate(
                id = "c1",
                kind = SpatialContextKind.CLIPBOARD,
                content = "hidden secret",
                isSensitive = true,
            ),
        )
        val original = ranker.rank("deploy status", items, maxTokens = 200, nowMillis = now)
        val restored = RankedContextSelection.fromJson(original.toJson())

        assertNotNull(restored)
        assertEquals(original, restored)
        assertEquals(original.selectedItems, restored.selectedItems)
        assertEquals(original.usedTokens, restored.usedTokens)
        assertEquals(original.droppedItemCount, restored.droppedItemCount)
        assertEquals(original.droppedSensitiveCount, restored.droppedSensitiveCount)
    }

    @Test
    fun customWeights_areHonouredByConstructor() {
        val custom = SpatialContextWindowRanker(
            SpatialRankingWeights(focusedBonus = 10.0, pinnedBonus = 0.0, recencyWeight = 0.0),
        )
        val items = listOf(
            candidate("pinned", "text", isPinned = true, updatedAtMillis = now),
            candidate("focused", "text", isFocused = true, updatedAtMillis = now - halfLife),
        )
        val result = custom.rank("unrelated", items, maxTokens = 10_000, nowMillis = now)

        assertEquals("focused", result.selectedItems.first().id)
        assertEquals(10.0, result.selectedItems.first().score, 1e-9)
        assertEquals(0.0, result.selectedItems.last().score, 1e-9)
    }
}
