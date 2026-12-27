package com.bloodaura.openai.agent

import com.bloodaura.openai.perf.TokenBudgetEstimator
import java.util.Locale
import kotlin.math.round
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// ---------------------------------------------------------------------------
// Serializable models
// ---------------------------------------------------------------------------

/**
 * One timestamped, speaker-attributed transcript segment produced locally
 * (for example by the offline Whisper STT engine). Times are milliseconds from
 * the meeting start. [endMs] may be left at its default `0` when only start
 * times are known; speaking shares then fall back to a word-count estimate.
 */
@Serializable
data class TranscriptSegment(
    val speaker: String = "",
    val text: String,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
) {
    /** Segment duration in ms, or 0 when no end timestamp was captured. */
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(0L)
}

/** Fraction of total meeting speaking time attributed to one participant. */
@Serializable
data class ParticipantSpeakingShare(
    val speaker: String,
    val share: Double,
    val speakingMs: Long = 0L,
    val segmentCount: Int = 0,
) {
    /** Convenience percentage in `[0..100]`. */
    val percent: Double
        get() = share * 100.0
}

/** One follow-up task extracted from the transcript. */
@Serializable
data class ActionItem(
    val owner: String,
    val task: String,
    val dueHint: String? = null,
)

/**
 * Structured meeting summary shared by the offline extractor and the OpenAI
 * structured-JSON Responses API path.
 */
@Serializable
data class MeetingSummaryReport(
    val title: String,
    val participantSpeakingShares: List<ParticipantSpeakingShare> = emptyList(),
    val keyDecisions: List<String> = emptyList(),
    val actionItems: List<ActionItem> = emptyList(),
    val openQuestions: List<String> = emptyList(),
    val conciseMarkdown: String = "",
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun fromJson(raw: String): MeetingSummaryReport =
            json.decodeFromString(serializer(), raw)
    }
}

// ---------------------------------------------------------------------------
// Sensitive-token redaction (runs before any cloud handoff)
// ---------------------------------------------------------------------------

/** Result of redacting sensitive tokens from meeting text. */
data class MeetingRedactionResult(
    val text: String,
    val redactionCount: Int,
) {
    val redacted: Boolean
        get() = redactionCount > 0
}

/**
 * Deterministic, regex-based PII/credential stripper applied to every segment
 * (speaker and text) before a transcript may be included in a cloud prompt.
 * It replaces secrets and contact data with stable `[REDACTED_*]` markers so
 * downstream token budgeting sees deterministic text.
 */
object MeetingSensitiveDataRedactor {

    const val REDACTED_API_KEY = "[REDACTED_API_KEY]"
    const val REDACTED_TOKEN = "[REDACTED_TOKEN]"
    const val REDACTED_JWT = "[REDACTED_JWT]"
    const val REDACTED_CREDENTIAL = "[REDACTED_CREDENTIAL]"
    const val REDACTED_SECRET = "[REDACTED_SECRET]"
    const val REDACTED_ID = "[REDACTED_ID]"
    const val REDACTED_CARD = "[REDACTED_CARD]"
    const val REDACTED_PHONE = "[REDACTED_PHONE]"
    const val REDACTED_EMAIL = "[REDACTED_EMAIL]"
    const val REDACTED_PRIVATE_KEY = "[REDACTED_PRIVATE_KEY]"

    private data class Rule(
        val regex: Regex,
        val replace: (MatchResult) -> String,
    )

    private val RULES: List<Rule> = listOf(
        Rule(
            Regex("(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----"),
        ) { REDACTED_PRIVATE_KEY },
        Rule(
            Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{6,}"),
        ) { "Bearer $REDACTED_TOKEN" },
        Rule(
            Regex("\\beyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\b"),
        ) { REDACTED_JWT },
        Rule(
            Regex("\\bsk-(?:proj-)?[A-Za-z0-9_-]{8,}\\b"),
        ) { REDACTED_API_KEY },
        Rule(
            Regex("\\b(?:sk|rk|pk)_(?:live|test)_[A-Za-z0-9]{8,}\\b"),
        ) { REDACTED_API_KEY },
        Rule(
            Regex(
                "\\b(?:gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,}|" +
                    "AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{20,}|xox[baprs]-[A-Za-z0-9-]{10,})\\b",
            ),
        ) { REDACTED_CREDENTIAL },
        Rule(
            Regex(
                "(?i)\\b(api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|" +
                    "id[_-]?token|auth[_-]?token|token|client[_-]?secret|secret|" +
                    "password|passwd|pwd|authorization)\\s*[:=]\\s*([\"']?)(?!\\[REDACTED_)" +
                    "([^\\s\"',;]{3,})\\2",
            ),
        ) { match ->
            val name = match.groupValues[1]
            val quote = match.groupValues[2]
            "$name=$quote$REDACTED_SECRET$quote"
        },
        Rule(
            Regex("(?i)\\b(password|passcode|pin)\\s+is\\s+[A-Za-z0-9!@#$%^&*._-]{3,}"),
        ) { match -> "${match.groupValues[1]} is $REDACTED_SECRET" },
        Rule(
            Regex("\\b\\d{3}-\\d{2}-\\d{4}\\b"),
        ) { REDACTED_ID },
        Rule(
            Regex("\\b(?:\\d[ -]?){12,15}\\d\\b"),
        ) { REDACTED_CARD },
        Rule(
            Regex(
                "(?<!\\d)(?:\\+?\\d{1,3}[ .-]?)?(?:\\(\\d{2,4}\\)|\\d{3,4})" +
                    "[ .-]?\\d{3,4}[ .-]?\\d{4}(?!\\d)",
            ),
        ) { REDACTED_PHONE },
        Rule(
            Regex("(?i)\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"),
        ) { REDACTED_EMAIL },
    )

    /** Redacts sensitive tokens and reports how many replacements were made. */
    fun redact(text: String): MeetingRedactionResult {
        if (text.isEmpty()) return MeetingRedactionResult(text, 0)
        var current = text
        var total = 0
        for (rule in RULES) {
            var ruleHits = 0
            current = rule.regex.replace(current) { match ->
                ruleHits++
                rule.replace(match)
            }
            total += ruleHits
        }
        return MeetingRedactionResult(current, total)
    }

    /** Convenience: redacted text only. */
    fun redactText(text: String): String = redact(text).text
}

// ---------------------------------------------------------------------------
// Token-budgeted OpenAI prompt plan
// ---------------------------------------------------------------------------

/**
 * Result of [SpatialMeetingSummaryAgent.planOpenAiSummaryPrompt]. [prompt] is
 * a ready-to-send Responses API JSON request body (with `response_format`
 * json_schema and redacted transcript input) whose estimated size fits within
 * [maxTokens] whenever the budget can hold the schema skeleton.
 */
data class OpenAiSummaryPromptPlan(
    val prompt: String,
    val estimatedTokens: Int,
    val maxTokens: Int,
    val includedSegmentCount: Int,
    val totalSegmentCount: Int,
    val wasTruncated: Boolean,
    val redactedSensitiveTokenCount: Int,
) {
    val fitsBudget: Boolean
        get() = estimatedTokens <= maxTokens
}

// ---------------------------------------------------------------------------
// Agent: offline deterministic summarizer + cloud prompt builder
// ---------------------------------------------------------------------------

/**
 * Summarizes a timestamped speaker transcript into a structured
 * [MeetingSummaryReport].
 *
 * Two paths are available:
 *  - [summarizeOffline] is 100% local, deterministic and requires zero network
 *    or model calls, so meeting summaries still work offline or with cloud
 *    latency spikes.
 *  - [buildOpenAiSummaryPrompt] / [planOpenAiSummaryPrompt] build a compact,
 *    token-budgeted Responses API structured-JSON request body with sensitive
 *    tokens stripped from every segment before any cloud handoff.
 */
class SpatialMeetingSummaryAgent(
    private val maxKeyDecisions: Int = DEFAULT_MAX_KEY_DECISIONS,
    private val maxActionItems: Int = DEFAULT_MAX_ACTION_ITEMS,
    private val maxOpenQuestions: Int = DEFAULT_MAX_OPEN_QUESTIONS,
) {
    init {
        require(maxKeyDecisions > 0) { "maxKeyDecisions must be > 0" }
        require(maxActionItems > 0) { "maxActionItems must be > 0" }
        require(maxOpenQuestions > 0) { "maxOpenQuestions must be > 0" }
    }

    // ── Offline deterministic extractor ──────────────────────────────────────

    /**
     * Produces a structured summary without touching the network.
     *
     * Deterministic guarantees: segments are ordered by `(startMs, endMs)`
     * using a stable sort, speakers are ranked by speaking weight (ties broken
     * lexicographically), and every extracted list preserves first-mention
     * order with case-insensitive deduplication. No clocks, random IDs or
     * locale-sensitive formatting are used.
     */
    fun summarizeOffline(
        segments: List<TranscriptSegment>,
        title: String? = null,
    ): MeetingSummaryReport {
        val ordered = segments.sortedWith(
            compareBy<TranscriptSegment> { it.startMs }.thenBy { it.endMs },
        )

        val speakerWeights = LinkedHashMap<String, SpeakerAccumulator>()
        val decisions = ArrayList<String>()
        val decisionKeys = HashSet<String>()
        val actions = ArrayList<ActionItem>()
        val actionKeys = HashSet<String>()
        val questions = ArrayList<String>()
        val questionKeys = HashSet<String>()

        for (segment in ordered) {
            val normalizedText = normalizeWhitespace(segment.text)
            if (normalizedText.isEmpty()) continue

            val speakerResult = MeetingSensitiveDataRedactor.redact(
                segment.speaker.trim().ifEmpty { UNKNOWN_SPEAKER },
            )
            val speaker = speakerResult.text.ifBlank { UNKNOWN_SPEAKER }

            val speakerKey = speaker.lowercase(Locale.ROOT)
            val accumulator = speakerWeights.getOrPut(speakerKey) {
                SpeakerAccumulator(displayName = speaker)
            }
            accumulator.speakingWeightMs += segmentWeight(segment, normalizedText)
            accumulator.segmentCount += 1

            for (rawSentence in splitSentences(normalizedText)) {
                val sentence = cleanSentence(rawSentence)
                if (sentence.isEmpty()) continue

                val questionLike = isQuestionLike(sentence)
                val strongDecision = !questionLike && STRONG_DECISION_CUE.containsMatchIn(sentence)
                val action = if (strongDecision) null else extractActionItem(sentence, speaker)

                if (action != null) {
                    val key = actionKey(action)
                    if (actionKeys.add(key)) actions.add(action)
                    continue
                }

                if (questionLike) {
                    val question = if (sentence.endsWith("?")) sentence else "$sentence?"
                    val key = dedupeKey(sentence)
                    if (key.isNotEmpty() && questionKeys.add(key)) questions.add(question)
                    continue
                }

                if (DECISION_CUE.containsMatchIn(sentence)) {
                    val key = dedupeKey(sentence)
                    if (key.isNotEmpty() && decisionKeys.add(key)) decisions.add(sentence)
                }
            }
        }

        val shares = buildSpeakingShares(speakerWeights.values)
        val resolvedTitle = resolveTitle(title, ordered)
        val limitedDecisions = decisions.take(maxKeyDecisions)
        val limitedActions = actions.take(maxActionItems)
        val limitedQuestions = questions.take(maxOpenQuestions)

        val markdown = renderMarkdown(
            title = resolvedTitle,
            shares = shares,
            decisions = limitedDecisions,
            actions = limitedActions,
            questions = limitedQuestions,
        )

        return MeetingSummaryReport(
            title = resolvedTitle,
            participantSpeakingShares = shares,
            keyDecisions = limitedDecisions,
            actionItems = limitedActions,
            openQuestions = limitedQuestions,
            conciseMarkdown = markdown,
        )
    }

    /** Alias for [summarizeOffline] for callers that just want a local summary. */
    fun summarize(
        segments: List<TranscriptSegment>,
        title: String? = null,
    ): MeetingSummaryReport = summarizeOffline(segments, title)

    // ── Cloud prompt builder (token-budgeted, redacted) ──────────────────────

    /**
     * Builds the Responses API structured-JSON request body for [segments]
     * within [maxTokens], stripping sensitive tokens first. Convenience wrapper
     * around [planOpenAiSummaryPrompt] returning only the prompt string.
     */
    fun buildOpenAiSummaryPrompt(
        segments: List<TranscriptSegment>,
        maxTokens: Int = DEFAULT_MAX_PROMPT_TOKENS,
    ): String = planOpenAiSummaryPrompt(segments, maxTokens).prompt

    /**
     * Builds a token-budgeted OpenAI Responses API request body containing a
     * json_schema `response_format` for [MeetingSummaryReport] plus a redacted
     * transcript inside `input`.
     *
     * Sensitive tokens are always redacted before inclusion, even for segments
     * later dropped by the token budget. Segments are considered in
     * chronological order; once adding the next segment would exceed
     * [maxTokens] the remaining segments are omitted (or, if no segment fits at
     * all, the first segment is truncated to the longest fitting prefix).
     * [OpenAiSummaryPromptPlan.redactedSensitiveTokenCount] reports the total
     * number of redactions across the whole transcript.
     */
    fun planOpenAiSummaryPrompt(
        segments: List<TranscriptSegment>,
        maxTokens: Int = DEFAULT_MAX_PROMPT_TOKENS,
    ): OpenAiSummaryPromptPlan {
        require(maxTokens > 0) { "maxTokens must be > 0" }

        val ordered = segments.sortedWith(
            compareBy<TranscriptSegment> { it.startMs }.thenBy { it.endMs },
        )
        val lines = ArrayList<String>(ordered.size)
        var redactions = 0
        for (segment in ordered) {
            val speakerResult = MeetingSensitiveDataRedactor.redact(
                normalizeWhitespace(segment.speaker).ifEmpty { UNKNOWN_SPEAKER },
            )
            val textResult = MeetingSensitiveDataRedactor.redact(normalizeWhitespace(segment.text))
            redactions += speakerResult.redactionCount + textResult.redactionCount
            if (textResult.text.isEmpty()) continue
            lines.add(
                "[${formatTimestamp(segment.startMs)}] " +
                    "${speakerResult.text}: ${textResult.text}",
            )
        }

        val fullRenderer: (String) -> String = { transcript -> renderPrompt(transcript, compact = false) }
        val compactRenderer: (String) -> String = { transcript -> renderPrompt(transcript, compact = true) }

        val fullSkeleton = fullRenderer("")
        val fullFit = fillWithinBudget(lines, maxTokens, fullRenderer, fullSkeleton)
        if (fullFit.estimatedTokens <= maxTokens) {
            return OpenAiSummaryPromptPlan(
                prompt = fullFit.prompt,
                estimatedTokens = fullFit.estimatedTokens,
                maxTokens = maxTokens,
                includedSegmentCount = fullFit.included,
                totalSegmentCount = lines.size,
                wasTruncated = fullFit.truncated || fullFit.included < lines.size,
                redactedSensitiveTokenCount = redactions,
            )
        }

        // Budget too tight for the full schema skeleton: drop the embedded
        // schema/input envelope and keep a compact structured-JSON instruction.
        val compactSkeleton = compactRenderer("")
        val compactFit = fillWithinBudget(lines, maxTokens, compactRenderer, compactSkeleton)
        if (compactFit.estimatedTokens <= maxTokens) {
            return OpenAiSummaryPromptPlan(
                prompt = compactFit.prompt,
                estimatedTokens = compactFit.estimatedTokens,
                maxTokens = maxTokens,
                includedSegmentCount = compactFit.included,
                totalSegmentCount = lines.size,
                wasTruncated = compactFit.truncated || compactFit.included < lines.size,
                redactedSensitiveTokenCount = redactions,
            )
        }

        // Extremely small budget: best-effort minimal body with no transcript.
        val minimal = renderMinimalPrompt()
        return OpenAiSummaryPromptPlan(
            prompt = minimal,
            estimatedTokens = TokenBudgetEstimator.estimateText(minimal),
            maxTokens = maxTokens,
            includedSegmentCount = 0,
            totalSegmentCount = lines.size,
            wasTruncated = lines.isNotEmpty(),
            redactedSensitiveTokenCount = redactions,
        )
    }

    /** Redacts sensitive tokens from arbitrary text without modifying it. */
    fun stripSensitiveTokens(text: String): String =
        MeetingSensitiveDataRedactor.redactText(text)

    private data class BudgetFill(
        val prompt: String,
        val estimatedTokens: Int,
        val included: Int,
        val truncated: Boolean,
    )

    private fun fillWithinBudget(
        lines: List<String>,
        maxTokens: Int,
        renderer: (String) -> String,
        skeleton: String,
    ): BudgetFill {
        val skeletonTokens = TokenBudgetEstimator.estimateText(skeleton)
        if (skeletonTokens > maxTokens) {
            return BudgetFill(skeleton, skeletonTokens, 0, lines.isNotEmpty())
        }
        if (lines.isEmpty()) {
            return BudgetFill(skeleton, skeletonTokens, 0, false)
        }

        val includedLines = ArrayList<String>()
        var bestPrompt = skeleton
        var bestTokens = skeletonTokens
        var truncated = false

        for (line in lines) {
            val candidateTranscript = if (includedLines.isEmpty()) {
                line
            } else {
                includedLines.joinToString("\n") + "\n" + line
            }
            val candidatePrompt = renderer(candidateTranscript)
            val candidateTokens = TokenBudgetEstimator.estimateText(candidatePrompt)
            if (candidateTokens <= maxTokens) {
                includedLines.add(line)
                bestPrompt = candidatePrompt
                bestTokens = candidateTokens
            } else {
                truncated = true
                if (includedLines.isEmpty()) {
                    // No complete segment fits: keep the longest fitting prefix
                    // of the first line so the prompt is still useful.
                    val prefix = longestFittingPrefix(line, maxTokens, renderer)
                    if (prefix.isNotEmpty()) {
                        val prefixPrompt = renderer(prefix)
                        val prefixTokens = TokenBudgetEstimator.estimateText(prefixPrompt)
                        if (prefixTokens <= maxTokens) {
                            bestPrompt = prefixPrompt
                            bestTokens = prefixTokens
                            return BudgetFill(bestPrompt, bestTokens, 1, true)
                        }
                    }
                    return BudgetFill(bestPrompt, bestTokens, 0, true)
                }
                break
            }
        }
        if (includedLines.size < lines.size) truncated = true
        return BudgetFill(bestPrompt, bestTokens, includedLines.size, truncated)
    }

    private fun longestFittingPrefix(
        line: String,
        maxTokens: Int,
        renderer: (String) -> String,
    ): String {
        if (line.isEmpty()) return ""
        val fullPrompt = renderer(line)
        if (TokenBudgetEstimator.estimateText(fullPrompt) <= maxTokens) return line
        var low = 1
        var high = line.length - 1
        var best = ""
        while (low <= high) {
            val mid = (low + high) ushr 1
            val candidate = line.take(mid).trimEnd() + "\u2026"
            val prompt = renderer(candidate)
            if (TokenBudgetEstimator.estimateText(prompt) <= maxTokens) {
                best = candidate
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return best
    }

    // ── Prompt rendering ─────────────────────────────────────────────────────

    private fun renderPrompt(transcript: String, compact: Boolean): String {
        val inputText = transcript.ifEmpty { NO_TRANSCRIPT_PLACEHOLDER }
        val payload: JsonObject = if (compact) {
            buildJsonObject {
                putJsonObject("response_format") {
                    put("type", "json_schema")
                    put("name", RESPONSE_SCHEMA_NAME)
                    put("strict", true)
                }
                put("instructions", COMPACT_INSTRUCTIONS)
                put("input", inputText)
            }
        } else {
            buildJsonObject {
                put("endpoint", "/v1/responses")
                put("response_format", summaryResponseFormat())
                put("instructions", FULL_INSTRUCTIONS)
                putJsonArray("input") {
                    addJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "input_text")
                                put("text", "Transcript:\n$inputText")
                            }
                        }
                    }
                }
            }
        }
        return payload.toString()
    }

    private fun renderMinimalPrompt(): String = buildJsonObject {
        putJsonObject("response_format") {
            put("type", "json_schema")
            put("name", RESPONSE_SCHEMA_NAME)
        }
        put("input", "")
    }.toString()

    private fun summaryResponseFormat(): JsonObject = buildJsonObject {
        put("type", "json_schema")
        put("name", RESPONSE_SCHEMA_NAME)
        put("strict", true)
        putJsonObject("schema") {
            put("type", "object")
            put("additionalProperties", false)
            putJsonArray("required") {
                add("title")
                add("participantSpeakingShares")
                add("keyDecisions")
                add("actionItems")
                add("openQuestions")
                add("conciseMarkdown")
            }
            putJsonObject("properties") {
                putJsonObject("title") { put("type", "string") }
                putJsonObject("participantSpeakingShares") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        put("additionalProperties", false)
                        putJsonArray("required") {
                            add("speaker")
                            add("share")
                            add("speakingMs")
                            add("segmentCount")
                        }
                        putJsonObject("properties") {
                            putJsonObject("speaker") { put("type", "string") }
                            putJsonObject("share") { put("type", "number") }
                            putJsonObject("speakingMs") { put("type", "integer") }
                            putJsonObject("segmentCount") { put("type", "integer") }
                        }
                    }
                }
                putJsonObject("keyDecisions") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("actionItems") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        put("additionalProperties", false)
                        putJsonArray("required") {
                            add("owner")
                            add("task")
                            add("dueHint")
                        }
                        putJsonObject("properties") {
                            putJsonObject("owner") { put("type", "string") }
                            putJsonObject("task") { put("type", "string") }
                            putJsonObject("dueHint") {
                                putJsonArray("type") {
                                    add("string")
                                    add("null")
                                }
                            }
                        }
                    }
                }
                putJsonObject("openQuestions") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("conciseMarkdown") { put("type", "string") }
            }
        }
    }

    // ── Offline extraction internals ─────────────────────────────────────────

    private data class SpeakerAccumulator(
        val displayName: String,
        var speakingWeightMs: Long = 0L,
        var segmentCount: Int = 0,
    )

    private fun segmentWeight(segment: TranscriptSegment, normalizedText: String): Long {
        val duration = segment.durationMs
        if (duration > 0L) return duration
        val words = WORD_TOKEN.findAll(normalizedText).count()
        return words.toLong() * FALLBACK_MS_PER_WORD
    }

    private fun buildSpeakingShares(
        accumulators: Collection<SpeakerAccumulator>,
    ): List<ParticipantSpeakingShare> {
        if (accumulators.isEmpty()) return emptyList()
        val sorted = accumulators.sortedWith(
            compareByDescending<SpeakerAccumulator> { it.speakingWeightMs }
                .thenBy { it.displayName.lowercase(Locale.ROOT) }
                .thenBy { it.displayName },
        )
        val total = sorted.sumOf { it.speakingWeightMs }
        val count = sorted.size
        return sorted.map { accumulator ->
            val rawShare = if (total > 0L) {
                accumulator.speakingWeightMs.toDouble() / total.toDouble()
            } else {
                1.0 / count.toDouble()
            }
            ParticipantSpeakingShare(
                speaker = accumulator.displayName,
                share = roundTo4(rawShare),
                speakingMs = accumulator.speakingWeightMs,
                segmentCount = accumulator.segmentCount,
            )
        }
    }

    private fun roundTo4(value: Double): Double = round(value * 10_000.0) / 10_000.0

    private fun resolveTitle(explicitTitle: String?, ordered: List<TranscriptSegment>): String {
        val requested = explicitTitle?.let { normalizeWhitespace(it) }.orEmpty()
        if (requested.isNotEmpty()) return requested
        return deriveTitle(ordered)
    }

    private fun deriveTitle(ordered: List<TranscriptSegment>): String {
        val counts = LinkedHashMap<String, Int>()
        for (segment in ordered) {
            for (match in TITLE_WORD.findAll(segment.text)) {
                val word = match.value.lowercase(Locale.ROOT)
                if (word.length < 3 || word in TITLE_STOPWORDS) continue
                counts[word] = (counts[word] ?: 0) + 1
            }
        }
        if (counts.isEmpty()) return DEFAULT_MEETING_TITLE
        val top = counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { it.key },
            )
            .take(3)
            .map { capitalizeWord(it.key) }
        return top.joinToString(" ")
    }

    private fun capitalizeWord(word: String): String =
        if (word.isEmpty()) {
            word
        } else {
            word.substring(0, 1).uppercase(Locale.ROOT) + word.substring(1)
        }

    private fun splitSentences(text: String): List<String> =
        SENTENCE_BOUNDARY.split(text).map { it.trim() }.filter { it.isNotEmpty() }

    private fun cleanSentence(raw: String): String =
        normalizeWhitespace(raw).trim('-', '*', '\u2022', ' ', '\t').trim()

    private fun isQuestionLike(sentence: String): Boolean {
        if (sentence.endsWith("?")) return true
        return QUESTION_START.containsMatchIn(sentence)
    }

    private fun extractActionItem(sentence: String, speaker: String): ActionItem? {
        var working = sentence.trim()
        if (working.isEmpty()) return null

        working = working.replace(ACTION_PREFIX, "").trim()
        if (working.isEmpty()) return null

        val (withoutDue, dueHint) = stripDueHint(working)
        working = withoutDue.trim().trimEnd('.', '!', '?', ',', ';', ':').trim()
        if (working.isEmpty()) return null

        // Named commit: "Alice will send the report", "Carol to book the room".
        NAMED_COMMIT.matchEntire(working)?.let { match ->
            val owner = match.groupValues[1].trim()
            val task = cleanTask(match.groupValues[2])
            if (!isExcludedOwner(owner) && task.isNotEmpty()) {
                return ActionItem(owner = owner, task = task, dueHint = dueHint)
            }
        }

        // Request with a named owner: "Bob, please review the PR",
        // "Bob, can you review the PR".
        NAMED_REQUEST.matchEntire(working)?.let { match ->
            val owner = match.groupValues[1].trim()
            val task = cleanTask(match.groupValues[2])
            if (!isExcludedOwner(owner) && task.isNotEmpty()) {
                return ActionItem(owner = owner, task = task, dueHint = dueHint)
            }
        }

        // Direct request addressed to the assistant/room: "Can you send ...".
        IMPERSONAL_REQUEST.matchEntire(working)?.let { match ->
            val task = cleanTask(match.groupValues[1])
            if (task.isNotEmpty()) {
                return ActionItem(owner = speaker.ifBlank { UNKNOWN_SPEAKER }, task = task, dueHint = dueHint)
            }
        }

        // First-person commitment -> owner is the current speaker.
        FIRST_PERSON_COMMIT.matchEntire(working)?.let { match ->
            val task = cleanTask(match.groupValues[1])
            if (task.isNotEmpty()) {
                return ActionItem(owner = speaker.ifBlank { UNKNOWN_SPEAKER }, task = task, dueHint = dueHint)
            }
        }

        // "Let's have Dave follow up on the budget next week."
        LET_ACTION.matchEntire(working)?.let { match ->
            val owner = match.groupValues[1].trim()
            val task = cleanTask(match.groupValues[2])
            if (!isExcludedOwner(owner) && task.isNotEmpty()) {
                return ActionItem(owner = owner, task = task, dueHint = dueHint)
            }
        }

        // Collective commitment without a single owner.
        COLLECTIVE_COMMIT.matchEntire(working)?.let { match ->
            val task = cleanTask(match.groupValues[2])
            if (task.isNotEmpty()) {
                return ActionItem(owner = UNASSIGNED_OWNER, task = task, dueHint = dueHint)
            }
        }

        return null
    }

    private fun cleanTask(raw: String): String {
        var task = normalizeWhitespace(raw).trim().trimEnd('.', '!', '?', ',', ';', ':').trim()
        task = task.removePrefix("to ").trim()
        if (task.length > MAX_TASK_CHARS) {
            task = task.take(MAX_TASK_CHARS - 1).trimEnd() + "\u2026"
        }
        return task
    }

    private fun isExcludedOwner(owner: String): Boolean {
        val normalized = owner.trim().lowercase(Locale.ROOT)
        return normalized.isEmpty() || normalized in EXCLUDED_OWNERS
    }

    private fun stripDueHint(sentence: String): Pair<String, String?> {
        for (pattern in DUE_PATTERNS) {
            val match = pattern.first.find(sentence) ?: continue
            val core = sentence.substring(0, match.range.first).trim()
            if (core.isEmpty()) continue
            val hint = normalizeWhitespace(pattern.second(match)).trim()
            if (hint.isEmpty()) continue
            return core to hint
        }
        return sentence to null
    }

    private fun actionKey(action: ActionItem): String =
        "${action.owner.lowercase(Locale.ROOT)}|${dedupeKey(action.task)}|" +
            "${action.dueHint?.lowercase(Locale.ROOT).orEmpty()}"

    private fun dedupeKey(text: String): String =
        normalizeWhitespace(text)
            .lowercase(Locale.ROOT)
            .trimEnd('.', '!', '?', ';', ',')

    private fun formatTimestamp(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        val mm = minutes.toString().padStart(2, '0')
        val ss = seconds.toString().padStart(2, '0')
        return if (hours > 0L) "$hours:$mm:$ss" else "$mm:$ss"
    }

    private fun renderMarkdown(
        title: String,
        shares: List<ParticipantSpeakingShare>,
        decisions: List<String>,
        actions: List<ActionItem>,
        questions: List<String>,
    ): String = buildString {
        append("# ").append(title).append("\n\n")

        append("## Speaking Shares\n")
        if (shares.isEmpty()) {
            append("- None\n")
        } else {
            for (share in shares) {
                val segmentWord = if (share.segmentCount == 1) "segment" else "segments"
                append("- ")
                    .append(share.speaker)
                    .append(": ")
                    .append(formatPercent(share.share))
                    .append("% (")
                    .append(share.segmentCount)
                    .append(' ')
                    .append(segmentWord)
                    .append(")\n")
            }
        }

        append("\n## Key Decisions\n")
        if (decisions.isEmpty()) {
            append("- None\n")
        } else {
            for (decision in decisions) append("- ").append(decision).append('\n')
        }

        append("\n## Action Items\n")
        if (actions.isEmpty()) {
            append("- None\n")
        } else {
            for (action in actions) {
                append("- [ ] ")
                    .append(action.owner)
                    .append(": ")
                    .append(action.task)
                action.dueHint?.takeIf { it.isNotBlank() }?.let { due ->
                    append(" (due: ").append(due).append(')')
                }
                append('\n')
            }
        }

        append("\n## Open Questions\n")
        if (questions.isEmpty()) {
            append("- None\n")
        } else {
            for (question in questions) append("- ").append(question).append('\n')
        }

        append("\n_Generated offline by Blood Aura without cloud calls._")
    }

    private fun formatPercent(share: Double): String {
        val tenths = round(share * 1000.0).toInt().coerceAtLeast(0)
        return "${tenths / 10}.${tenths % 10}"
    }

    companion object {
        const val DEFAULT_MAX_PROMPT_TOKENS: Int = 2_400
        const val DEFAULT_MAX_KEY_DECISIONS: Int = 8
        const val DEFAULT_MAX_ACTION_ITEMS: Int = 10
        const val DEFAULT_MAX_OPEN_QUESTIONS: Int = 8
        const val UNKNOWN_SPEAKER: String = "Unknown Speaker"
        const val UNASSIGNED_OWNER: String = "Unassigned"
        const val DEFAULT_MEETING_TITLE: String = "Spatial Meeting Summary"
        const val RESPONSE_SCHEMA_NAME: String = "spatial_meeting_summary"

        private const val FALLBACK_MS_PER_WORD: Long = 400L
        private const val MAX_TASK_CHARS: Int = 180
        private const val NO_TRANSCRIPT_PLACEHOLDER: String = "(no transcript segments)"

        private const val FULL_INSTRUCTIONS: String =
            "Summarize the timestamped meeting transcript into the strict JSON schema. " +
                "Use only facts present in the transcript. participantSpeakingShares are " +
                "fractions in [0,1] summing to 1; actionItems require owner, task and " +
                "nullable dueHint; conciseMarkdown contains speaking shares, key decisions, " +
                "action items and open questions."

        private const val COMPACT_INSTRUCTIONS: String =
            "Summarize the meeting transcript as JSON with title, participantSpeakingShares, " +
                "keyDecisions, actionItems (owner, task, dueHint), openQuestions and conciseMarkdown."

        private val SENTENCE_BOUNDARY = Regex("(?<=[.!?])\\s+|\\n+")
        private val WHITESPACE = Regex("\\s+")
        private val WORD_TOKEN = Regex("[A-Za-z0-9']+")
        private val TITLE_WORD = Regex("[A-Za-z][A-Za-z'-]+")

        private val QUESTION_START = Regex(
            "(?i)^(?:what|why|how|when|who|whom|whose|where|which|" +
                "can|could|should|would|will|do|does|did|is|are|was|were|" +
                "have|has|had|may|might)\\b",
        )

        private val STRONG_DECISION_CUE = Regex(
            "(?i)\\b(decided|decision|agreed|agree to|agree on|go with|going with|" +
                "finalized|signed off|sign off|chose|chosen|approved)\\b",
        )

        private val DECISION_CUE = Regex(
            "(?i)\\b(decided|decide|decision|agreed|agree|approved|approve|finalized|" +
                "finalize|go with|going with|sign off|signed off|confirmed that|" +
                "let's|let us|we'll|we will|we are going to|we're going to)\\b",
        )

        private val ACTION_PREFIX = Regex(
            "(?i)^(?:action\\s*item|action|todo|to-do|task|follow[- ]?up)\\s*[:\\-]\\s*",
        )

        private val NAMED_COMMIT = Regex(
            "^(?:hey\\s+)?([A-Z][A-Za-z'\u2019-]+(?:\\s+[A-Z][A-Za-z'\u2019-]+)?)" +
                "\\s+(?:will|is going to|is gonna|to|should|needs to|must|can)\\s+(.+)$",
        )

        private val NAMED_REQUEST = Regex(
            "^(?:hey\\s+)?([A-Z][A-Za-z'\u2019-]+(?:\\s+[A-Z][A-Za-z'\u2019-]+)?),?" +
                "\\s+(?:please|can you|could you|would you|will you)\\s+(.+)$",
        )

        private val IMPERSONAL_REQUEST = Regex(
            "(?i)^(?:can|could|would|will)\\s+you\\s+(.+)$",
        )

        private val FIRST_PERSON_COMMIT = Regex(
            "^(?:I['\u2019]?ll|I will|I am going to|I['\u2019]?m going to|" +
                "I need to|I have to|I should|I gotta)\\s+(.+)$",
        )

        private val LET_ACTION = Regex(
            "^(?:[Ll]et['\u2019]?s|[Ll]et)\\s+(?:have\\s+)?([A-Z][A-Za-z'\u2019-]+)" +
                "\\s+(?:will\\s+|to\\s+)?(.+)$",
        )

        private val COLLECTIVE_COMMIT = Regex(
            "^([Ww]e['\u2019]?ll|[Ww]e will|[Ww]e are going to|[Ww]e['\u2019]?re going to|" +
                "[Ww]e need to|[Ww]e have to|[Ww]e should|[Ww]e must|[Tt]eam will|" +
                "[Ee]veryone will)\\s+(.+)$",
        )

        private val PREPOSITIONAL_DUE = Regex(
            "(?i)\\s+((?:on\\s+(?:mon|tues|wednes|thurs|fri|satur|sun)day|" +
                "on\\s+\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?))[.!?]?$",
        )

        private val BY_DUE = Regex(
            "(?i)\\s+((?:by|before|due|no later than)\\s+" +
                "[A-Za-z0-9][A-Za-z0-9:/'\u2019\\- ]{0,30}?)[.!?]?$",
        )

        private val BARE_DUE = Regex(
            "(?i),?\\s+(today|tonight|tomorrow|next week|this week|next month|" +
                "this (?:morning|afternoon|evening)|eod|end of day|" +
                "(?:mon|tues|wednes|thurs|fri|satur|sun)day)[.!?]?$",
        )

        private val DUE_PATTERNS: List<Pair<Regex, (MatchResult) -> String>> = listOf(
            PREPOSITIONAL_DUE to { match -> match.groupValues[1] },
            BY_DUE to { match -> match.groupValues[1] },
            BARE_DUE to { match -> match.groupValues[1] },
        )

        private val EXCLUDED_OWNERS = setOf(
            "we", "i", "you", "they", "he", "she", "it", "everyone", "someone",
            "somebody", "team", "all", "let", "lets", "let's", "what", "why",
            "how", "when", "who", "whom", "whose", "where", "which", "will",
            "can", "could", "should", "would", "do", "does", "did", "is", "are",
            "was", "were", "if", "maybe", "perhaps", "yes", "no", "okay", "ok",
            "thanks", "please", "the", "a", "an", "this", "that", "these", "those",
            "today", "tomorrow", "meeting", "action", "todo", "task", "also",
            "then", "next", "our", "my", "your", "their", "his", "her", "its",
        )

        private val TITLE_STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "have", "has",
            "had", "will", "would", "could", "should", "can", "are", "was",
            "were", "you", "your", "our", "their", "they", "them", "then",
            "than", "but", "not", "all", "any", "about", "into", "over", "under",
            "after", "before", "today", "tomorrow", "meeting", "meet", "call",
            "okay", "ok", "yes", "please", "thanks", "thank", "just", "like",
            "really", "very", "also", "here", "there", "what", "when", "where",
            "which", "who", "why", "how", "let", "lets", "let's", "going", "got",
            "get", "make", "made", "need", "needs", "want", "wants", "think",
            "know", "right", "well", "now", "one", "two", "our", "out", "off",
        )

        private fun normalizeWhitespace(text: String): String =
            text.replace(WHITESPACE, " ").trim()
    }
}
