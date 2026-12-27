package com.bloodaura.openai.memory

import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.perf.TokenBudgetEstimator
import java.util.Locale
import kotlin.math.floor
import kotlin.math.pow

// ---------------------------------------------------------------------------
// Configuration, results & telemetry
// ---------------------------------------------------------------------------

/**
 * Tuning for [ConversationCompactor].
 *
 * Compaction triggers when the estimated session size (history turns plus the
 * existing rolling summary block) strictly exceeds [compactionThresholdRatio]
 * of [maxContextTokens]. The compactor then aims for [targetRatio] of the same
 * context budget while keeping at least [minRecentTurns] recent turns verbatim
 * and bounding the rolling summary to [summaryTokenBudget] tokens.
 */
data class ConversationCompactorConfig(
    val maxContextTokens: Int = TokenBudgetEstimator.DEFAULT_MAX_CONTEXT_TOKENS,
    val compactionThresholdRatio: Double = DEFAULT_COMPACTION_THRESHOLD_RATIO,
    val targetRatio: Double = DEFAULT_TARGET_RATIO,
    val minRecentTurns: Int = DEFAULT_MIN_RECENT_TURNS,
    val summaryTokenBudget: Int = DEFAULT_SUMMARY_TOKEN_BUDGET,
    val maxSummaryItemsPerSection: Int = DEFAULT_MAX_SUMMARY_ITEMS_PER_SECTION,
    val maxSummaryEntryChars: Int = DEFAULT_MAX_SUMMARY_ENTRY_CHARS,
) {
    init {
        require(maxContextTokens > 0) { "maxContextTokens must be > 0" }
        require(!compactionThresholdRatio.isNaN() && compactionThresholdRatio.isFinite()) {
            "compactionThresholdRatio must be finite"
        }
        require(!targetRatio.isNaN() && targetRatio.isFinite()) {
            "targetRatio must be finite"
        }
        require(compactionThresholdRatio > 0.0 && compactionThresholdRatio <= 1.0) {
            "compactionThresholdRatio must be in (0, 1]"
        }
        require(targetRatio > 0.0 && targetRatio <= compactionThresholdRatio) {
            "targetRatio must be in (0, compactionThresholdRatio]"
        }
        require(minRecentTurns >= 0) { "minRecentTurns must be >= 0" }
        require(summaryTokenBudget >= 0) { "summaryTokenBudget must be >= 0" }
        require(maxSummaryItemsPerSection > 0) { "maxSummaryItemsPerSection must be > 0" }
        require(maxSummaryEntryChars >= 8) { "maxSummaryEntryChars must be >= 8" }
    }

    /** Alias used by callers that speak in terms of a context budget. */
    val contextBudgetTokens: Int
        get() = maxContextTokens

    val thresholdTokens: Int
        get() = floor(maxContextTokens * compactionThresholdRatio).toInt()

    val targetTokens: Int
        get() = floor(maxContextTokens * targetRatio).toInt()

    companion object {
        const val DEFAULT_COMPACTION_THRESHOLD_RATIO: Double = 0.75
        const val DEFAULT_TARGET_RATIO: Double = 0.45
        const val DEFAULT_MIN_RECENT_TURNS: Int = 6
        const val DEFAULT_SUMMARY_TOKEN_BUDGET: Int = 320
        const val DEFAULT_MAX_SUMMARY_ITEMS_PER_SECTION: Int = 8
        const val DEFAULT_MAX_SUMMARY_ENTRY_CHARS: Int = 120
    }
}

/** Output of one [ConversationCompactor.compact] pass. */
data class CompactionResult(
    /** Recent + pinned turns kept verbatim, in original chronological order. */
    val keptTurns: List<OpenAiConversationTurn>,
    /** Token-bounded `<session_memory_summary>` block (empty when none). */
    val summaryBlock: String,
    /** Number of original history turns folded into the rolling summary. */
    val evictedCount: Int,
    /** Estimated tokens of history + prior summary before compaction. */
    val tokensBefore: Int,
    /** Estimated tokens of kept turns + new summary block after compaction. */
    val tokensAfter: Int,
    val savedTokens: Int,
) {
    val didCompact: Boolean
        get() = evictedCount > 0
}

/** Cumulative telemetry accumulated across [ConversationCompactor.compact] calls. */
data class CompactionStats(
    val totalCompactions: Int = 0,
    val totalEvictedTurns: Int = 0,
    val totalTokensBefore: Int = 0,
    val totalTokensAfter: Int = 0,
    val totalSavedTokens: Int = 0,
) {
    val compactionCount: Int
        get() = totalCompactions

    val averageEvictedTurns: Int
        get() = if (totalCompactions == 0) 0 else totalEvictedTurns / totalCompactions

    val averageSavedTokens: Int
        get() = if (totalCompactions == 0) 0 else totalSavedTokens / totalCompactions
}

// ---------------------------------------------------------------------------
// Importance scorer
// ---------------------------------------------------------------------------

enum class ImportanceSignal {
    PINNED_ROLE,
    TOOL_ACTIVITY,
    PREFERENCE_OR_FACT,
    ERROR_OR_RECOVERY,
    RECENCY,
}

data class TurnImportance(
    val score: Double,
    val signals: Set<ImportanceSignal>,
) {
    val isImportant: Boolean
        get() = score >= ConversationCompactorConfig.DEFAULT_COMPACTION_THRESHOLD_RATIO
}

/**
 * Deterministic importance scorer in `[0..1]` for one conversation turn.
 *
 * Signals (additive, clamped to `[0, 1]`):
 *  - pinned (`system` / `developer` / `pinned`) role: immediately `1.0`;
 *  - executed tool call / tool result turns: [toolWeight];
 *  - user preferences / facts (`always`, `prefer`, `remember`, `favorite`): [preferenceWeight];
 *  - error / recovery markers: [errorRecoveryWeight];
 *  - recency decay from the newest turn: [recencyWeight] halving every
 *    [recencyHalfLife] turns.
 */
class TurnImportanceScorer(
    private val recencyHalfLife: Double = DEFAULT_RECENCY_HALF_LIFE,
    private val pinnedWeight: Double = 1.0,
    private val toolWeight: Double = 0.45,
    private val preferenceWeight: Double = 0.35,
    private val errorRecoveryWeight: Double = 0.25,
    private val recencyWeight: Double = 0.30,
) {
    init {
        require(recencyHalfLife > 0.0 && !recencyHalfLife.isNaN()) {
            "recencyHalfLife must be > 0"
        }
        require(pinnedWeight >= 0.0) { "pinnedWeight must be >= 0" }
        require(toolWeight >= 0.0) { "toolWeight must be >= 0" }
        require(preferenceWeight >= 0.0) { "preferenceWeight must be >= 0" }
        require(errorRecoveryWeight >= 0.0) { "errorRecoveryWeight must be >= 0" }
        require(recencyWeight >= 0.0) { "recencyWeight must be >= 0" }
    }

    /** Scores one turn at [index] within a history of [totalTurns] turns. */
    fun scoreTurn(
        turn: OpenAiConversationTurn,
        index: Int,
        totalTurns: Int,
    ): TurnImportance {
        val role = normalizeRole(turn.role)
        val signals = LinkedHashSet<ImportanceSignal>()

        if (isPinnedRole(role)) {
            signals.add(ImportanceSignal.PINNED_ROLE)
            return TurnImportance(score = 1.0, signals = signals)
        }

        var score = 0.0
        if (isToolRole(role)) {
            score += toolWeight
            signals.add(ImportanceSignal.TOOL_ACTIVITY)
        }
        if (PREFERENCE_MARKER.containsMatchIn(turn.content)) {
            score += preferenceWeight
            signals.add(ImportanceSignal.PREFERENCE_OR_FACT)
        }
        if (ERROR_RECOVERY_MARKER.containsMatchIn(turn.content)) {
            score += errorRecoveryWeight
            signals.add(ImportanceSignal.ERROR_OR_RECOVERY)
        }

        val age = (totalTurns - 1 - index).coerceAtLeast(0)
        val recency = recencyWeight * 0.5.pow(age / recencyHalfLife)
        if (recency > 0.0) {
            score += recency
            signals.add(ImportanceSignal.RECENCY)
        }

        val clamped = when {
            score.isNaN() -> 0.0
            score < 0.0 -> 0.0
            score > 1.0 -> 1.0
            else -> score
        }
        return TurnImportance(score = clamped, signals = signals)
    }

    /** Scores every turn in [turns] (oldest first). */
    fun scoreAll(turns: List<OpenAiConversationTurn>): List<TurnImportance> {
        if (turns.isEmpty()) return emptyList()
        return turns.mapIndexed { index, turn -> scoreTurn(turn, index, turns.size) }
    }

    /** Convenience: importance score only, in `[0..1]`. */
    fun score(turns: List<OpenAiConversationTurn>): List<Double> =
        scoreAll(turns).map { it.score }

    companion object {
        const val DEFAULT_RECENCY_HALF_LIFE: Double = 6.0
        val PREFERENCE_MARKER: Regex =
            Regex("(?i)\\b(always|prefer|prefers|preferred|remember|favorite|favourite)\\b")
        val ERROR_RECOVERY_MARKER: Regex =
            Regex(
                "(?i)\\b(error|errors|failed|failure|exception|retry|retrying|retried|" +
                    "recovered|recover|recovery|fixed|succeeded|succeed|try again|" +
                    "timed out|timeout|unavailable)\\b",
            )
        private val PINNED_ROLES = setOf("system", "developer", "pinned")
        private val TOOL_ROLES = setOf(
            "tool",
            "function",
            "function_call",
            "function_call_output",
            "tool_call",
            "tool_result",
            "tool_output",
            "tool_use",
            "tool_call_output",
        )

        internal fun normalizeRole(role: String): String =
            role.trim().lowercase(Locale.ROOT)

        internal fun isPinnedRole(role: String): Boolean =
            normalizeRole(role) in PINNED_ROLES

        internal fun isToolRole(role: String): Boolean =
            normalizeRole(role) in TOOL_ROLES
    }

    private fun normalizeRole(role: String): String = Companion.normalizeRole(role)
}

// ---------------------------------------------------------------------------
// Tool-call group preservation
// ---------------------------------------------------------------------------

enum class TurnGroupKind {
    SYSTEM,
    TOOL_GROUP,
    REGULAR,
}

/**
 * Atomic unit of turns that must be kept or evicted together. [indices] point
 * into the original history list; tool request + result pairs land in the same
 * group so an OpenAI `function_call` and its `function_call_output` are never
 * split across the compaction boundary.
 */
data class AtomicTurnGroup(
    val indices: List<Int>,
    val kind: TurnGroupKind,
    val callId: String? = null,
)

object ToolCallGroupPreserver {
    private val TOOL_REQUEST_ROLES = setOf(
        "function_call",
        "tool_call",
        "tool_use",
        "function_call_request",
    )
    private val TOOL_RESULT_ROLES = setOf(
        "tool",
        "function",
        "function_call_output",
        "tool_call_output",
        "tool_result",
        "tool_output",
    )
    private val PINNED_ROLES = setOf("system", "developer", "pinned")

    private val JSON_CALL_ID = Regex("\"call_id\"\\s*:\\s*\"([^\"]+)\"")
    private val JSON_TOOL_CALL_ID = Regex("\"tool_call_id\"\\s*:\\s*\"([^\"]+)\"")
    private val JSON_ID_CALL = Regex("\"id\"\\s*:\\s*\"(call_[^\"]+)\"")
    private val KV_CALL_ID = Regex("\\b(?:call_id|tool_call_id)\\s*=\\s*([A-Za-z0-9_.:-]+)")

    fun normalizeRole(role: String): String = role.trim().lowercase(Locale.ROOT)

    fun isPinnedTurn(turn: OpenAiConversationTurn): Boolean =
        normalizeRole(turn.role) in PINNED_ROLES

    fun isToolRequest(turn: OpenAiConversationTurn): Boolean =
        normalizeRole(turn.role) in TOOL_REQUEST_ROLES

    fun isToolResult(turn: OpenAiConversationTurn): Boolean =
        normalizeRole(turn.role) in TOOL_RESULT_ROLES

    fun isToolTurn(turn: OpenAiConversationTurn): Boolean =
        isToolRequest(turn) || isToolResult(turn)

    /**
     * Extracts an OpenAI call id from a tool turn. Supports JSON payloads
     * (`"call_id":"call_1"`, `"tool_call_id":"..."`, `"id":"call_..."`) and
     * key/value encodings (`call_id=call_1`, `tool_call_id=call_1`).
     */
    fun extractCallId(turn: OpenAiConversationTurn): String? {
        val content = turn.content
        if (content.isEmpty()) return null
        JSON_CALL_ID.find(content)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        JSON_TOOL_CALL_ID.find(content)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        JSON_ID_CALL.find(content)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        KV_CALL_ID.find(content)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }

    /**
     * Partitions [turns] into atomic groups. Matching request/result pairs
     * (by call id, or adjacent fallback when ids are absent) share one group.
     */
    fun groupTurns(turns: List<OpenAiConversationTurn>): List<AtomicTurnGroup> {
        val count = turns.size
        if (count == 0) return emptyList()

        val assigned = BooleanArray(count)
        val resultIndexByCallId = HashMap<String, MutableList<Int>>()
        for (i in 0 until count) {
            if (!isToolResult(turns[i])) continue
            val id = extractCallId(turns[i])
            if (id != null) {
                resultIndexByCallId.getOrPut(id) { ArrayList() }.add(i)
            }
        }

        val groups = ArrayList<AtomicTurnGroup>()
        for (i in 0 until count) {
            if (assigned[i]) continue
            val turn = turns[i]

            if (isPinnedTurn(turn)) {
                assigned[i] = true
                groups.add(AtomicTurnGroup(listOf(i), TurnGroupKind.SYSTEM))
                continue
            }

            if (isToolRequest(turn)) {
                val callId = extractCallId(turn)
                var partner = -1
                if (callId != null) {
                    val candidates = resultIndexByCallId[callId]
                    if (candidates != null) {
                        for (j in candidates) {
                            if (!assigned[j] && j > i) {
                                partner = j
                                break
                            }
                        }
                        // A result may legally precede its request in malformed
                        // history; still keep the pair atomic if both exist.
                        if (partner < 0) {
                            for (j in candidates) {
                                if (!assigned[j] && j != i) {
                                    partner = j
                                    break
                                }
                            }
                        }
                    }
                } else {
                    // Fallback: pair with the next result turn if it has no id
                    // and no other request intervenes.
                    for (j in (i + 1) until count) {
                        if (assigned[j]) continue
                        if (isToolResult(turns[j])) {
                            if (extractCallId(turns[j]) == null) partner = j
                            break
                        }
                        if (!isToolRequest(turns[j])) break
                    }
                }

                assigned[i] = true
                if (partner >= 0) {
                    assigned[partner] = true
                    val indices = if (partner < i) listOf(partner, i) else listOf(i, partner)
                    groups.add(
                        AtomicTurnGroup(
                            indices = indices,
                            kind = TurnGroupKind.TOOL_GROUP,
                            callId = callId ?: extractCallId(turns[partner]),
                        ),
                    )
                } else {
                    groups.add(
                        AtomicTurnGroup(
                            indices = listOf(i),
                            kind = TurnGroupKind.TOOL_GROUP,
                            callId = callId,
                        ),
                    )
                }
                continue
            }

            if (isToolResult(turn)) {
                val callId = extractCallId(turn)
                // A lone result whose request is missing stays atomic on its own.
                assigned[i] = true
                groups.add(
                    AtomicTurnGroup(
                        indices = listOf(i),
                        kind = TurnGroupKind.TOOL_GROUP,
                        callId = callId,
                    ),
                )
                continue
            }

            assigned[i] = true
            groups.add(AtomicTurnGroup(listOf(i), TurnGroupKind.REGULAR))
        }
        return groups
    }
}

// ---------------------------------------------------------------------------
// Rolling extractive summary builder
// ---------------------------------------------------------------------------

data class SessionMemorySections(
    val preferences: List<String> = emptyList(),
    val spatialActions: List<String> = emptyList(),
    val topics: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = preferences.isEmpty() && spatialActions.isEmpty() && topics.isEmpty()

    val totalItems: Int
        get() = preferences.size + spatialActions.size + topics.size
}

data class SummaryBuildResult(
    val block: String,
    val tokens: Int,
    val sections: SessionMemorySections,
) {
    val isEmpty: Boolean
        get() = block.isEmpty()
}

/**
 * Extractive, deterministic rolling summary builder. Older evicted turns and
 * any previous `<session_memory_summary>` are merged into three structured
 * sections under a hard token cap. No model call is performed.
 */
class RollingSummaryBuilder(
    private val maxSummaryTokens: Int = ConversationCompactorConfig.DEFAULT_SUMMARY_TOKEN_BUDGET,
    private val maxItemsPerSection: Int =
        ConversationCompactorConfig.DEFAULT_MAX_SUMMARY_ITEMS_PER_SECTION,
    private val maxEntryChars: Int =
        ConversationCompactorConfig.DEFAULT_MAX_SUMMARY_ENTRY_CHARS,
) {
    init {
        require(maxSummaryTokens >= 0) { "maxSummaryTokens must be >= 0" }
        require(maxItemsPerSection > 0) { "maxItemsPerSection must be > 0" }
        require(maxEntryChars >= 8) { "maxEntryChars must be >= 8" }
    }

    fun estimateTokens(summaryBlock: String): Int =
        if (summaryBlock.isBlank()) 0 else TokenBudgetEstimator.estimateText(summaryBlock)

    /**
     * Rolls [previousSummary] forward with extractions from [evictedTurns],
     * capped at [tokenBudget] (defaults to this builder's configured budget).
     */
    fun build(
        previousSummary: String,
        evictedTurns: List<OpenAiConversationTurn>,
        tokenBudget: Int = maxSummaryTokens,
    ): SummaryBuildResult {
        val safeBudget = tokenBudget.coerceAtLeast(0).coerceAtMost(maxSummaryTokens)
        if (safeBudget == 0) {
            return SummaryBuildResult("", 0, SessionMemorySections())
        }

        val prior = parse(previousSummary)
        val extracted = extract(evictedTurns)

        val preferences = dedupe(
            prior.preferences + extracted.preferences,
        ).take(maxItemsPerSection)

        val spatialActions = dedupe(
            extracted.spatialActions.reversed() + prior.spatialActions,
        ).take(maxItemsPerSection)

        val topics = dedupe(
            extracted.topics.reversed() + prior.topics,
        ).take(maxItemsPerSection)

        return render(
            SessionMemorySections(
                preferences = preferences,
                spatialActions = spatialActions,
                topics = topics,
            ),
            safeBudget,
        )
    }

    /** Parses a previously rendered `<session_memory_summary>` block. */
    fun parse(summaryBlock: String): SessionMemorySections {
        if (summaryBlock.isBlank()) return SessionMemorySections()
        val preferences = ArrayList<String>()
        val spatial = ArrayList<String>()
        val topics = ArrayList<String>()
        var current: Section = Section.NONE

        for (rawLine in summaryBlock.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith(SUMMARY_OPEN_TAG) || line.startsWith(SUMMARY_CLOSE_TAG) -> {
                    current = Section.NONE
                }
                line.startsWith("##") -> {
                    val lower = line.lowercase(Locale.ROOT)
                    current = when {
                        lower.contains("prefer") -> Section.PREFERENCES
                        lower.contains("spatial") -> Section.SPATIAL
                        lower.contains("topic") || lower.contains("entit") -> Section.TOPICS
                        else -> Section.NONE
                    }
                }
                line.startsWith("- ") && current != Section.NONE -> {
                    val entry = truncate(line.removePrefix("- ").trim(), maxEntryChars)
                    if (entry.isNotEmpty()) {
                        when (current) {
                            Section.PREFERENCES -> preferences.add(entry)
                            Section.SPATIAL -> spatial.add(entry)
                            Section.TOPICS -> topics.add(entry)
                            Section.NONE -> Unit
                        }
                    }
                }
            }
        }
        return SessionMemorySections(
            preferences = dedupe(preferences).take(maxItemsPerSection),
            spatialActions = dedupe(spatial).take(maxItemsPerSection),
            topics = dedupe(topics).take(maxItemsPerSection),
        )
    }

    /** Renders [sections] under a hard token cap, trimming lowest-priority items. */
    fun render(
        sections: SessionMemorySections,
        tokenBudget: Int = maxSummaryTokens,
    ): SummaryBuildResult {
        val safeBudget = tokenBudget.coerceAtLeast(0)
        if (safeBudget == 0) {
            return SummaryBuildResult("", 0, SessionMemorySections())
        }

        var prefs = sections.preferences.map { truncate(it, maxEntryChars) }.filter { it.isNotEmpty() }
        var spatial = sections.spatialActions.map { truncate(it, maxEntryChars) }.filter { it.isNotEmpty() }
        var topics = sections.topics.map { truncate(it, maxEntryChars) }.filter { it.isNotEmpty() }

        while (true) {
            val current = SessionMemorySections(prefs, spatial, topics)
            val block = format(current)
            val tokens = if (block.isEmpty()) 0 else TokenBudgetEstimator.estimateText(block)
            if (tokens <= safeBudget) {
                return SummaryBuildResult(block, tokens, current)
            }
            when {
                topics.isNotEmpty() -> topics = topics.dropLast(1)
                spatial.isNotEmpty() -> spatial = spatial.dropLast(1)
                prefs.size > 1 -> prefs = prefs.dropLast(1)
                prefs.size == 1 -> {
                    // Preserve at least a truncated preference rather than
                    // dropping the whole memory block when the budget is tight.
                    val shortened = shortenPreferenceToFit(prefs.single(), safeBudget)
                    prefs = if (shortened != null) listOf(shortened) else emptyList()
                }
                else -> return SummaryBuildResult("", 0, SessionMemorySections())
            }
        }
    }

    private fun shortenPreferenceToFit(entry: String, tokenBudget: Int): String? {
        if (entry.isEmpty()) return null
        var best: String? = null
        var low = 1
        var high = entry.length - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val candidate = entry.take(mid).trimEnd().trimEnd('-', ' ') + "..."
            val block = format(SessionMemorySections(preferences = listOf(candidate)))
            if (TokenBudgetEstimator.estimateText(block) <= tokenBudget) {
                best = candidate
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return best
    }

    /** Renders sections in the canonical `<session_memory_summary>` layout. */
    fun format(sections: SessionMemorySections): String {
        if (sections.isEmpty) return ""
        val builder = StringBuilder()
        builder.append(SUMMARY_OPEN_TAG).append('\n')
        if (sections.preferences.isNotEmpty()) {
            builder.append(HEADING_PREFERENCES).append('\n')
            for (entry in sections.preferences) {
                builder.append("- ").append(entry).append('\n')
            }
        }
        if (sections.spatialActions.isNotEmpty()) {
            builder.append(HEADING_SPATIAL).append('\n')
            for (entry in sections.spatialActions) {
                builder.append("- ").append(entry).append('\n')
            }
        }
        if (sections.topics.isNotEmpty()) {
            builder.append(HEADING_TOPICS).append('\n')
            for (entry in sections.topics) {
                builder.append("- ").append(entry).append('\n')
            }
        }
        builder.append(SUMMARY_CLOSE_TAG)
        return builder.toString()
    }

    private fun extract(evictedTurns: List<OpenAiConversationTurn>): SessionMemorySections {
        if (evictedTurns.isEmpty()) return SessionMemorySections()
        val preferences = ArrayList<String>()
        val spatial = ArrayList<String>()
        val prioritySpatial = ArrayList<String>()
        val topics = ArrayList<String>()

        // Preferences and topics from regular conversation turns.
        for (turn in evictedTurns) {
            val role = ToolCallGroupPreserver.normalizeRole(turn.role)
            if (role in TOOL_ROLES || role in PINNED_ROLES) continue
            val content = turn.content
            if (content.isBlank()) continue

            if (role == ROLE_USER) {
                for (sentence in splitSentences(content)) {
                    if (TurnImportanceScorer.PREFERENCE_MARKER.containsMatchIn(sentence)) {
                        val cleaned = cleanSentence(sentence)
                        if (cleaned.isNotEmpty()) {
                            preferences.add(truncate(cleaned, maxEntryChars))
                        }
                    }
                }
            }

            for (topic in extractTopics(content)) {
                topics.add(topic)
            }

            if (role == ROLE_ASSISTANT) {
                for (sentence in splitSentences(content)) {
                    val isErrorOrRecovery =
                        TurnImportanceScorer.ERROR_RECOVERY_MARKER.containsMatchIn(sentence)
                    if (SPATIAL_KEYWORD.containsMatchIn(sentence) || isErrorOrRecovery) {
                        val cleaned = cleanSentence(sentence)
                        if (cleaned.isNotEmpty()) {
                            val entry = truncate(cleaned, maxEntryChars)
                            if (isErrorOrRecovery) {
                                prioritySpatial.add(entry)
                            } else {
                                spatial.add(entry)
                            }
                        }
                    }
                }
            }
        }

        // Spatial actions from atomic tool groups.
        val groups = ToolCallGroupPreserver.groupTurns(evictedTurns)
        val actionLines = ArrayList<String>()
        val priorityActions = ArrayList<String>()
        for (group in groups) {
            if (group.kind != TurnGroupKind.TOOL_GROUP) continue
            val groupTurns = group.indices.mapNotNull { evictedTurns.getOrNull(it) }
            val request = groupTurns.firstOrNull { ToolCallGroupPreserver.isToolRequest(it) }
            val results = groupTurns.filter { ToolCallGroupPreserver.isToolResult(it) }
            if (request != null) {
                val name = extractToolName(request.content) ?: "tool"
                val args = extractToolArguments(request.content)
                val failed = results.any { isFailureResult(it.content) }
                val suffix = when {
                    results.isEmpty() -> ""
                    failed -> " -> failed"
                    else -> " -> ok"
                }
                val line = if (args.isEmpty()) "$name$suffix" else "$name($args)$suffix"
                val formatted = truncate(cleanSentence(line), maxEntryChars)
                if (failed) priorityActions.add(formatted) else actionLines.add(formatted)
            } else if (results.isNotEmpty()) {
                val failed = results.any { isFailureResult(it.content) }
                val snippet = cleanSentence(results.first().content)
                val line = if (snippet.isEmpty()) {
                    if (failed) "tool result -> failed" else "tool result -> ok"
                } else {
                    truncate("tool result: $snippet", maxEntryChars)
                }
                actionLines.add(line)
            }
            // Tool argument targets also help keep active app context visible.
            for (request in groupTurns.filter { ToolCallGroupPreserver.isToolRequest(it) }) {
                for (value in extractToolTargetValues(request.content)) {
                    topics.add(value)
                }
            }
        }
        spatial.addAll(actionLines)
        // Priority error/recovery entries are placed last so the newest-first
        // reversal in build() keeps them at the front of the summary.
        spatial.addAll(priorityActions)
        spatial.addAll(prioritySpatial)

        return SessionMemorySections(
            preferences = dedupe(preferences),
            spatialActions = dedupe(spatial),
            topics = dedupe(topics),
        )
    }

    private fun extractTopics(content: String): List<String> {
        val results = ArrayList<String>()
        // Quoted or backticked entities.
        for (match in QUOTED_ENTITY.findAll(content)) {
            val captured = match.groupValues
                .drop(1)
                .firstOrNull { it.isNotBlank() }
                ?: continue
            val value = cleanTopic(captured)
            if (value != null) results.add(value)
        }
        // Verb-target phrases such as "open YouTube" / "search for jazz".
        for (match in VERB_TARGET.findAll(content)) {
            var raw = match.groupValues[1]
            raw = raw.substringBefore('\n')
            raw = raw.replace(TRAILING_CLAUSE, "").trim()
            raw = raw.replace(LEADING_ARTICLE, "").trim()
            raw = raw.trimEnd('.', ',', ';', ':', '!', '?')
            val value = cleanTopic(raw)
            if (value != null) results.add(value)
        }
        // Capitalized multi-word entities.
        val tokenMatches = WORD_TOKEN.findAll(content).toList()
        var phrase = StringBuilder()
        var lastEnd = -1
        fun flushPhrase() {
            if (phrase.isNotEmpty()) {
                val value = cleanTopic(phrase.toString())
                if (value != null) results.add(value)
                phrase = StringBuilder()
            }
        }
        for (match in tokenMatches) {
            val word = match.value
            val start = match.range.first
            val end = match.range.last + 1
            val isCapitalized = word.isNotEmpty() && word[0].isUpperCase()
            val isStop = word.lowercase(Locale.ROOT) in TOPIC_STOPWORDS
            if (isCapitalized && !isStop && word.length >= 2) {
                val continues = phrase.isNotEmpty() && lastEnd >= 0 &&
                    start == lastEnd + 1 && content.getOrNull(lastEnd) == ' '
                if (continues) {
                    phrase.append(' ').append(word)
                } else {
                    flushPhrase()
                    phrase.append(word)
                }
                lastEnd = end
            } else {
                flushPhrase()
                lastEnd = -1
            }
        }
        flushPhrase()
        return results
    }

    private fun cleanTopic(raw: String): String? {
        var value = raw.replace(WHITESPACE, " ").trim().trim('"', '\'', '`', '.', ',', ';', ':', '!', '?')
        if (value.length < 2 || value.length > 48) return null
        if (value.lowercase(Locale.ROOT) in TOPIC_STOPWORDS) return null
        if (value.lowercase(Locale.ROOT) in PREFERENCE_MARKER_WORDS) return null
        if (value.all { it.isDigit() }) return null
        return truncate(value, maxEntryChars)
    }

    private fun extractToolName(content: String): String? {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return null
        TOOL_NAME_JSON.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { return truncate(it, 48) }
        val plain = trimmed
            .substringBefore('(')
            .substringBefore('{')
            .substringBefore('\n')
            .removePrefix("function_call:")
            .removePrefix("tool_call:")
            .trim()
            .trim('"', '\'')
        if (plain.isEmpty() || plain.startsWith("[") || plain.startsWith("<")) return null
        val firstToken = plain.substringBefore(' ').trim()
        return if (firstToken.isNotEmpty() && firstToken.length <= 48 &&
            firstToken.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
        ) {
            firstToken
        } else {
            truncate(plain, 32)
        }
    }

    private fun extractToolArguments(content: String): String {
        val jsonArgs = TOOL_ARGS_JSON.find(content)?.groupValues?.getOrNull(1)
        if (jsonArgs != null) {
            return truncate(cleanSentence(unescapeJsonString(jsonArgs)), 60)
        }
        val parenStart = content.indexOf('(')
        val parenEnd = content.lastIndexOf(')')
        if (parenStart >= 0 && parenEnd > parenStart) {
            return truncate(cleanSentence(content.substring(parenStart + 1, parenEnd)), 60)
        }
        return ""
    }

    private fun extractToolTargetValues(content: String): List<String> {
        val values = ArrayList<String>()
        val expanded = unescapeJsonString(content)
        for (match in TOOL_TARGET_JSON.findAll(expanded)) {
            val raw = match.groupValues[1]
            val value = cleanTopic(raw) ?: cleanTopic(raw.substringBefore(' ').trim())
            if (value != null) values.add(value)
        }
        return values
    }

    private fun isFailureResult(content: String): Boolean {
        if (content.isBlank()) return true
        val trimmed = content.trim()
        if (trimmed.equals("false", ignoreCase = true)) return true
        if (trimmed.equals("ok", ignoreCase = true) || trimmed.equals("true", ignoreCase = true)) {
            return false
        }
        if (FALSE_FLAG.containsMatchIn(trimmed)) return true
        if (FAILURE_MARKER.containsMatchIn(trimmed)) return true
        return false
    }

    private fun unescapeJsonString(raw: String): String =
        raw.replace("\\\"", "\"")
            .replace("\\n", " ")
            .replace("\\t", " ")
            .replace("\\r", " ")
            .replace("\\\\", "\\")

    private fun splitSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return SENTENCE_BOUNDARY.split(text.trim())
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun cleanSentence(text: String): String =
        text.replace(WHITESPACE, " ").trim().trim('-', '*', ' ')

    private fun truncate(text: String, maxChars: Int): String {
        val cleaned = text.trim()
        if (cleaned.length <= maxChars) return cleaned
        if (maxChars <= 1) return cleaned.take(maxChars.coerceAtLeast(0))
        return cleaned.take(maxChars - 1).trimEnd() + "\u2026"
    }

    private fun dedupe(items: List<String>): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>(items.size)
        for (item in items) {
            val trimmed = item.trim()
            if (trimmed.isEmpty()) continue
            val key = trimmed.lowercase(Locale.ROOT)
                .replace(WHITESPACE, " ")
                .trimEnd('.', '!', '?', ';', ',')
            if (seen.add(key)) result.add(trimmed)
        }
        return result
    }

    private enum class Section { NONE, PREFERENCES, SPATIAL, TOPICS }

    companion object {
        const val SUMMARY_OPEN_TAG = "<session_memory_summary>"
        const val SUMMARY_CLOSE_TAG = "</session_memory_summary>"
        const val HEADING_PREFERENCES = "## Active user preferences"
        const val HEADING_SPATIAL = "## Recent spatial actions/modes"
        const val HEADING_TOPICS = "## Open topics/entities"

        private const val ROLE_USER = "user"
        private const val ROLE_ASSISTANT = "assistant"

        private val TOOL_ROLES = setOf(
            "tool",
            "function",
            "function_call",
            "function_call_output",
            "tool_call",
            "tool_call_output",
            "tool_result",
            "tool_output",
            "tool_use",
        )
        private val PINNED_ROLES = setOf("system", "developer", "pinned")

        private val SENTENCE_BOUNDARY = Regex("(?<=[.!?])\\s+|\\n+")
        private val WHITESPACE = Regex("\\s+")
        private val QUOTED_ENTITY = Regex("\"([^\"\\n]{2,40})\"|`([^`\\n]{2,40})`|“([^”\\n]{2,40})”")
        private val VERB_TARGET = Regex(
            "(?i)\\b(?:open|play|launch|show|find|search(?:\\s+for)?|" +
                "navigate(?:\\s+to)?|go\\s+to|switch(?:\\s+to)?)\\s+([A-Za-z0-9][A-Za-z0-9 ._'-]{1,40})",
        )
        private val TRAILING_CLAUSE =
            Regex("(?i)\\s+(?:in|on|at|to|from|for|with|and|please|now|then|because)\\s+.*$")
        private val LEADING_ARTICLE = Regex("(?i)^(?:the|a|an|my|our)\\s+")
        private val WORD_TOKEN = Regex("[A-Za-z][A-Za-z0-9'-]*")
        private val SPATIAL_KEYWORD = Regex(
            "(?i)\\b(mode|layout|panel|panels|window|workspace|dim|dims|dimmed|" +
                "brightness|volume|open|opened|close|closed|play|playing|pause|paused|" +
                "navigate|navigated|switch|switched|spatial|cinema|focus|arrange|" +
                "arranged|move|moved|resize|resized|positioned|placed)\\b",
        )
        private val TOOL_NAME_JSON =
            Regex("(?<!\\\\)\"(?:name|tool|tool_name)\"\\s*:\\s*\"([^\"]+)\"")
        private val TOOL_ARGS_JSON = Regex(
            "(?<!\\\\)\"(?:arguments|args|parameters)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"",
        )
        private val TOOL_TARGET_JSON = Regex(
            "(?<!\\\\)\"(?:app|app_name|query|title|target)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"",
        )
        private val FAILURE_MARKER = Regex(
            "(?i)\\b(error|errors|failed|failure|denied|timeout|unavailable|invalid|rejected|cancelled|canceled)\\b",
        )
        private val FALSE_FLAG = Regex("(?i)\"(?:ok|success)\"\\s*:\\s*false")

        private val PREFERENCE_MARKER_WORDS = setOf(
            "always",
            "prefer",
            "prefers",
            "preferred",
            "remember",
            "favorite",
            "favourite",
        )

        private val TOPIC_STOPWORDS = setOf(
            "the", "a", "an", "i", "i'm", "im", "you", "your", "my", "we", "our", "it", "its",
            "this", "that", "these", "those", "can", "could", "would", "should", "will",
            "do", "does", "did", "have", "has", "had", "please", "hey", "hi", "hello",
            "ok", "okay", "yes", "no", "not", "what", "where", "when", "how", "why", "who",
            "which", "open", "close", "play", "pause", "show", "find", "search", "navigate",
            "go", "switch", "set", "turn", "start", "stop", "launch", "remember", "always",
            "never", "prefer", "prefers", "preferred", "favorite", "favourite", "also", "and",
            "but", "or", "if", "then", "now", "just", "really", "maybe", "let", "lets", "me",
            "tell", "make", "keep", "use", "using", "need", "want", "like", "about", "called",
            "named", "for", "with", "from", "into", "onto", "on", "in", "at", "to", "of", "by",
            "as", "is", "are", "was", "were", "be", "been", "being", "aura", "blood",
        )
    }
}

// ---------------------------------------------------------------------------
// Semantic conversation compactor
// ---------------------------------------------------------------------------

/**
 * Keeps long XREAL Aura voice sessions fast and within token budgets.
 *
 * When estimated session tokens exceed `compactionThresholdRatio` of the
 * context budget, older turns are folded into a token-bounded
 * `<session_memory_summary>` block while the newest [minRecentTurns] turns and
 * all pinned system/developer turns are retained verbatim. Tool-call requests
 * and their matching results are always evicted/kept as one atomic group.
 */
class ConversationCompactor(
    val config: ConversationCompactorConfig = ConversationCompactorConfig(),
    val scorer: TurnImportanceScorer = TurnImportanceScorer(),
) {
    private val summaryBuilder = RollingSummaryBuilder(
        maxSummaryTokens = config.summaryTokenBudget,
        maxItemsPerSection = config.maxSummaryItemsPerSection,
        maxEntryChars = config.maxSummaryEntryChars,
    )

    private val telemetryLock = Any()
    private var totalCompactions = 0
    private var totalEvictedTurns = 0
    private var totalTokensBefore = 0
    private var totalTokensAfter = 0
    private var totalSavedTokens = 0

    /** Tokens above which compaction triggers (strictly greater than this). */
    val compactionThresholdTokens: Int
        get() = config.thresholdTokens

    /** Post-compaction session token target. */
    val targetTokens: Int
        get() = config.targetTokens

    /** Snapshot of cumulative compaction telemetry. */
    val stats: CompactionStats
        get() = synchronized(telemetryLock) {
            CompactionStats(
                totalCompactions = totalCompactions,
                totalEvictedTurns = totalEvictedTurns,
                totalTokensBefore = totalTokensBefore,
                totalTokensAfter = totalTokensAfter,
                totalSavedTokens = totalSavedTokens,
            )
        }

    /** Alias for [stats]. */
    val telemetry: CompactionStats
        get() = stats

    /** Clears accumulated telemetry counters. */
    fun resetStats() {
        synchronized(telemetryLock) {
            totalCompactions = 0
            totalEvictedTurns = 0
            totalTokensBefore = 0
            totalTokensAfter = 0
            totalSavedTokens = 0
        }
    }

    fun estimateSummaryTokens(summaryBlock: String): Int =
        summaryBuilder.estimateTokens(summaryBlock)

    /** Estimated full session memory size: history turns + existing summary. */
    fun estimateSessionTokens(
        turns: List<OpenAiConversationTurn>,
        previousSummary: String = "",
    ): Int = TokenBudgetEstimator.estimateHistory(turns) + estimateSummaryTokens(previousSummary)

    /** True once the estimated session size strictly exceeds the threshold. */
    fun shouldCompact(
        turns: List<OpenAiConversationTurn>,
        previousSummary: String = "",
    ): Boolean = estimateSessionTokens(turns, previousSummary) > compactionThresholdTokens

    /**
     * Compacts only when [shouldCompact] is true; otherwise returns null.
     * [previousSummary] is the rolling summary block produced by the previous
     * compaction pass (or empty on a fresh session).
     */
    fun maybeCompact(
        turns: List<OpenAiConversationTurn>,
        previousSummary: String = "",
    ): CompactionResult? {
        if (!shouldCompact(turns, previousSummary)) return null
        return compact(turns, previousSummary, force = true)
    }

    /**
     * Runs one incremental compaction pass.
     *
     * When [force] is false and the estimated session size is at or below the
     * threshold, the input is returned unchanged with zero evictions. When
     * compaction runs, evicted older turns are merged into a token-bounded
     * summary, pinned turns and the newest [ConversationCompactorConfig.minRecentTurns]
     * turns are kept verbatim, and tool call request/result groups are never
     * split. The summary budget is further shrunk if needed so the result fits
     * inside the target ratio whenever the protected tail allows it.
     */
    fun compact(
        turns: List<OpenAiConversationTurn>,
        previousSummary: String = "",
        force: Boolean = false,
    ): CompactionResult {
        val tokensBefore = estimateSessionTokens(turns, previousSummary)
        if (!force && tokensBefore <= compactionThresholdTokens) {
            return CompactionResult(
                keptTurns = turns,
                summaryBlock = previousSummary,
                evictedCount = 0,
                tokensBefore = tokensBefore,
                tokensAfter = tokensBefore,
                savedTokens = 0,
            )
        }

        if (turns.isEmpty()) {
            val priorSummaryTokens = estimateSummaryTokens(previousSummary)
            return CompactionResult(
                keptTurns = emptyList(),
                summaryBlock = previousSummary,
                evictedCount = 0,
                tokensBefore = tokensBefore,
                tokensAfter = priorSummaryTokens,
                savedTokens = 0,
            )
        }

        val groups = ToolCallGroupPreserver.groupTurns(turns)

        val pinnedIndices = HashSet<Int>()
        for (index in turns.indices) {
            if (ToolCallGroupPreserver.isPinnedTurn(turns[index])) pinnedIndices.add(index)
        }

        // Protect the newest minRecentTurns turns at atomic-group granularity.
        val recentIndices = HashSet<Int>()
        var recentCount = 0
        val groupsNewestFirst = groups.sortedByDescending { group ->
            group.indices.maxOrNull() ?: -1
        }
        for (group in groupsNewestFirst) {
            if (recentCount >= config.minRecentTurns) break
            recentIndices.addAll(group.indices)
            recentCount += group.indices.size
        }

        val keptIndices = sortedSetOf<Int>()
        keptIndices.addAll(pinnedIndices)
        keptIndices.addAll(recentIndices)

        val evictedTurns = ArrayList<OpenAiConversationTurn>()
        for (index in turns.indices) {
            if (index !in keptIndices) evictedTurns.add(turns[index])
        }
        val evictedCount = evictedTurns.size

        val keptTurns = keptIndices.map { turns[it] }
        val keptTokens = TokenBudgetEstimator.estimateHistory(keptTurns)

        val availableForSummary = (targetTokens - keptTokens).coerceAtLeast(0)
        val effectiveSummaryBudget = minOf(config.summaryTokenBudget, availableForSummary)
        val built = summaryBuilder.build(
            previousSummary = previousSummary,
            evictedTurns = evictedTurns,
            tokenBudget = effectiveSummaryBudget,
        )

        val tokensAfter = keptTokens + built.tokens
        val savedTokens = (tokensBefore - tokensAfter).coerceAtLeast(0)

        val result = CompactionResult(
            keptTurns = keptTurns,
            summaryBlock = built.block,
            evictedCount = evictedCount,
            tokensBefore = tokensBefore,
            tokensAfter = tokensAfter,
            savedTokens = savedTokens,
        )

        if (evictedCount > 0) {
            synchronized(telemetryLock) {
                totalCompactions += 1
                totalEvictedTurns += evictedCount
                totalTokensBefore += tokensBefore
                totalTokensAfter += tokensAfter
                totalSavedTokens += savedTokens
            }
        }
        return result
    }
}
