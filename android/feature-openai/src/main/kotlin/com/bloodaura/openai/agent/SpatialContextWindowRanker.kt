package com.bloodaura.openai.agent

import com.bloodaura.openai.perf.TokenBudgetEstimator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// ---------------------------------------------------------------------------
// Serializable models
// ---------------------------------------------------------------------------

/** The kind of spatial context candidate surfaced to the assistant. */
@Serializable
enum class SpatialContextKind {
    WINDOW,
    NOTE,
    CLIPBOARD,
}

/**
 * One open spatial window, note or clipboard snippet that may be promoted into
 * a cloud prompt. [updatedAtMillis] is wall-clock epoch millis used for recency
 * decay; [isSensitive] marks private items that must never leak verbatim to a
 * cloud model.
 */
@Serializable
data class SpatialContextCandidate(
    val id: String,
    val kind: SpatialContextKind,
    val title: String = "",
    val content: String,
    val tags: List<String> = emptyList(),
    val isFocused: Boolean = false,
    val isGazeTarget: Boolean = false,
    val isPinned: Boolean = false,
    val isSensitive: Boolean = false,
    val updatedAtMillis: Long = 0L,
) {
    val hasGazeOrFocusBonus: Boolean
        get() = isFocused || isGazeTarget
}

/** One selected candidate with its computed score and packed token cost. */
@Serializable
data class RankedContextItem(
    val id: String,
    val kind: SpatialContextKind,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val score: Double,
    val tokenCost: Int,
    val redacted: Boolean = false,
)

/**
 * Deterministic result of packing spatial context under a strict token budget.
 * [usedTokens] never exceeds [maxTokens], and [droppedItemCount] is the total
 * audit count of candidates that were not selected (sensitive exclusions plus
 * budget evictions).
 */
@Serializable
data class RankedContextSelection(
    val query: String = "",
    val selectedItems: List<RankedContextItem> = emptyList(),
    val usedTokens: Int = 0,
    val maxTokens: Int = 0,
    val totalCandidateCount: Int = 0,
    val droppedItemCount: Int = 0,
    val droppedSensitiveCount: Int = 0,
    val droppedBudgetCount: Int = 0,
) {
    val remainingTokens: Int
        get() = (maxTokens - usedTokens).coerceAtLeast(0)

    val allCandidatesAccountedFor: Boolean
        get() = selectedItems.size + droppedItemCount == totalCandidateCount

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun fromJson(raw: String): RankedContextSelection =
            json.decodeFromString(serializer(), raw)
    }
}

/** Tunable weights for the spatial context ranking formula. */
@Serializable
data class SpatialRankingWeights(
    val focusedBonus: Double = 3.0,
    val pinnedBonus: Double = 2.0,
    val lexicalWeight: Double = 4.0,
    val tagWeight: Double = 2.5,
    val recencyWeight: Double = 1.5,
    val recencyHalfLifeMs: Long = DEFAULT_RECENCY_HALF_LIFE_MS,
) {
    init {
        require(recencyHalfLifeMs > 0L) { "recencyHalfLifeMs must be positive" }
    }

    companion object {
        const val DEFAULT_RECENCY_HALF_LIFE_MS: Long = 24L * 60L * 60L * 1_000L
    }
}

// ---------------------------------------------------------------------------
// Ranker
// ---------------------------------------------------------------------------

/**
 * Ranks open spatial windows/notes/clipboard snippets against a spoken query
 * and greedily packs the highest-value items strictly within a token budget.
 *
 * Scoring is a weighted sum of:
 *  - gaze/focused bonus (`isFocused` or `isGazeTarget`),
 *  - pinned bonus,
 *  - lexical overlap between query tokens and the item title/content/tags,
 *  - tag overlap between query tokens and item tags,
 *  - recency half-life decay `0.5 ^ (age / halfLife)`.
 *
 * Sensitive candidates (`isSensitive = true`) are excluded from cloud context
 * by default. Callers may explicitly opt in to a redacted placeholder via
 * [includeRedactedSensitive], but raw sensitive content is never emitted.
 *
 * Ordering is deterministic: score descending, then `updatedAtMillis`
 * descending, then `id` ascending, then `title` ascending.
 */
class SpatialContextWindowRanker(
    private val weights: SpatialRankingWeights = SpatialRankingWeights(),
) {
    companion object {
        /** Placeholder replacing any sensitive candidate content. */
        const val REDACTED_SENSITIVE_CONTENT: String = "[REDACTED_SENSITIVE]"

        /** Placeholder replacing any sensitive candidate title. */
        const val REDACTED_SENSITIVE_TITLE: String = "[REDACTED_SENSITIVE_TITLE]"

        private const val SCORE_TIE_EPSILON: Double = 1e-9
        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}_-]+")

        fun tokenize(text: String): Set<String> =
            text.lowercase(Locale.ROOT)
                .split(TOKEN_SPLIT_REGEX)
                .asSequence()
                .map { it.trim('_', '-') }
                .filter { it.isNotEmpty() }
                .toSet()
    }

    /**
     * Ranks [candidates] for [query] and fits as many as possible within
     * [maxTokens]. When [includeRedactedSensitive] is true, sensitive items are
     * still eligible for selection but their title/content are replaced with
     * redaction markers (and their tags are dropped).
     */
    fun rank(
        query: String,
        candidates: List<SpatialContextCandidate>,
        maxTokens: Int,
        nowMillis: Long = 0L,
        includeRedactedSensitive: Boolean = false,
    ): RankedContextSelection {
        require(maxTokens >= 0) { "maxTokens must be >= 0" }

        val queryTokens = tokenize(query)
        val scored = ArrayList<ScoredCandidate>(candidates.size)
        var droppedSensitive = 0

        for (candidate in candidates) {
            if (candidate.isSensitive && !includeRedactedSensitive) {
                droppedSensitive++
                continue
            }
            val redacted = candidate.isSensitive
            val packed = if (redacted) {
                candidate.copy(
                    title = REDACTED_SENSITIVE_TITLE,
                    content = REDACTED_SENSITIVE_CONTENT,
                    tags = emptyList(),
                )
            } else {
                candidate
            }
            val tokenCost = estimateCandidateTokens(packed)
            val score = scoreCandidate(candidate, queryTokens, nowMillis)
            scored.add(ScoredCandidate(packed, score, tokenCost, redacted))
        }

        // Deterministic rank order.
        scored.sortWith { a, b -> compareCandidates(a, b) }

        val selected = ArrayList<RankedContextItem>()
        var usedTokens = 0
        var droppedBudget = 0

        for (entry in scored) {
            if (entry.tokenCost <= maxTokens - usedTokens) {
                usedTokens += entry.tokenCost
                selected.add(
                    RankedContextItem(
                        id = entry.candidate.id,
                        kind = entry.candidate.kind,
                        title = entry.candidate.title,
                        content = entry.candidate.content,
                        tags = entry.candidate.tags,
                        score = entry.score,
                        tokenCost = entry.tokenCost,
                        redacted = entry.redacted,
                    ),
                )
            } else {
                droppedBudget++
            }
        }

        val total = selected.size + droppedSensitive + droppedBudget
        return RankedContextSelection(
            query = query,
            selectedItems = selected,
            usedTokens = usedTokens,
            maxTokens = maxTokens,
            totalCandidateCount = total,
            droppedItemCount = droppedSensitive + droppedBudget,
            droppedSensitiveCount = droppedSensitive,
            droppedBudgetCount = droppedBudget,
        )
    }

    /** Deterministic token cost for a candidate (title + newline + content). */
    fun estimateCandidateTokens(candidate: SpatialContextCandidate): Int {
        val text = if (candidate.title.isEmpty()) {
            candidate.content
        } else {
            candidate.title + "\n" + candidate.content
        }
        return TokenBudgetEstimator.estimateText(text)
    }

    private fun scoreCandidate(
        candidate: SpatialContextCandidate,
        queryTokens: Set<String>,
        nowMillis: Long,
    ): Double {
        var score = 0.0
        if (candidate.hasGazeOrFocusBonus) score += weights.focusedBonus
        if (candidate.isPinned) score += weights.pinnedBonus

        if (queryTokens.isNotEmpty()) {
            val titleTokens = tokenize(candidate.title)
            val contentTokens = tokenize(candidate.content)
            val tagTokens = candidate.tags
                .asSequence()
                .flatMap { tokenize(it).asSequence() }
                .toSet()

            val lexicalHits = queryTokens.count { qt ->
                titleTokens.contains(qt) || contentTokens.contains(qt) || tagTokens.contains(qt)
            }
            val lexicalRatio = lexicalHits.toDouble() / queryTokens.size.toDouble()
            score += weights.lexicalWeight * lexicalRatio

            if (tagTokens.isNotEmpty()) {
                val tagHits = queryTokens.count { tagTokens.contains(it) }
                val denominator = minOf(queryTokens.size, tagTokens.size).coerceAtLeast(1)
                val tagRatio = tagHits.toDouble() / denominator.toDouble()
                score += weights.tagWeight * tagRatio.coerceIn(0.0, 1.0)
            }
        }

        score += weights.recencyWeight * recencyDecay(candidate.updatedAtMillis, nowMillis)
        return score
    }

    private fun recencyDecay(updatedAtMillis: Long, nowMillis: Long): Double {
        if (updatedAtMillis <= 0L || nowMillis <= 0L) return 0.0
        val ageMs = (nowMillis - updatedAtMillis).coerceAtLeast(0L)
        if (ageMs == 0L) return 1.0
        return 0.5.pow(ageMs.toDouble() / weights.recencyHalfLifeMs.toDouble())
    }

    private fun compareCandidates(a: ScoredCandidate, b: ScoredCandidate): Int {
        val scoreDiff = a.score - b.score
        if (abs(scoreDiff) > SCORE_TIE_EPSILON) {
            return if (scoreDiff > 0.0) -1 else 1
        }
        val byUpdated = b.candidate.updatedAtMillis.compareTo(a.candidate.updatedAtMillis)
        if (byUpdated != 0) return byUpdated
        val byId = a.candidate.id.compareTo(b.candidate.id)
        if (byId != 0) return byId
        val byTitle = a.candidate.title.compareTo(b.candidate.title)
        if (byTitle != 0) return byTitle
        return a.candidate.kind.ordinal.compareTo(b.candidate.kind.ordinal)
    }

    private data class ScoredCandidate(
        val candidate: SpatialContextCandidate,
        val score: Double,
        val tokenCost: Int,
        val redacted: Boolean,
    )
}
