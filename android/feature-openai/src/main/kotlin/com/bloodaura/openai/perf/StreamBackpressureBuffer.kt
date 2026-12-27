package com.bloodaura.openai.perf

import com.bloodaura.openai.AuraToolDefinitions
import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.ToolCallRequest
import java.math.BigDecimal
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---------------------------------------------------------------------------
// Token Budget Estimator
// ---------------------------------------------------------------------------

/** Deterministic, allocation-light token estimate for one request payload. */
data class TokenBreakdown(
    val systemTokens: Int,
    val toolTokens: Int,
    val workspaceTokens: Int,
    val historyTokens: Int,
) {
    val totalTokens: Int
        get() = systemTokens + toolTokens + workspaceTokens + historyTokens
}

/** Result of trimming a conversation history to a token / turn budget. */
data class HistoryTrimResult(
    val turns: List<OpenAiConversationTurn>,
    val tokens: Int,
    val droppedCount: Int,
    val pinnedTurns: Int,
    val truncated: Boolean = droppedCount > 0,
)

/** Full context-window plan: pinned fixed payload plus trimmed history. */
data class TokenBudgetPlan(
    val breakdown: TokenBreakdown,
    val history: HistoryTrimResult,
    val maxContextTokens: Int,
    val reserveOutputTokens: Int,
    val historyBudgetTokens: Int,
) {
    val totalTokens: Int
        get() = breakdown.totalTokens

    val remainingTokens: Int
        get() = (maxContextTokens - reserveOutputTokens - totalTokens).coerceAtLeast(0)

    /** True when pinned instructions + pinned tool turns alone exceed the window. */
    val overBudget: Boolean
        get() = totalTokens + reserveOutputTokens > maxContextTokens
}

/**
 * Fast deterministic token estimator for Blood Aura's OpenAI Responses payloads.
 *
 * The estimate is intentionally model-independent (no BPE download / native
 * tokenizer): ASCII costs 1 unit per char and non-ASCII 4 units per char, with
 * 4 units = 1 token. That yields the usual ~4 ASCII chars/token approximation
 * while safely over-estimating CJK/emoji/other non-ASCII text. It is cheap
 * enough to run on every streaming round without allocating.
 */
object TokenBudgetEstimator {

    /** ~4 ASCII characters per token; non-ASCII counts as one token per char. */
    const val ASCII_CHARS_PER_TOKEN: Int = 4
    const val MESSAGE_OVERHEAD_TOKENS: Int = 4
    const val TOOL_SCHEMA_OVERHEAD_TOKENS: Int = 8
    const val WORKSPACE_WRAPPER_TOKENS: Int = 6
    const val AURA_TOOL_COUNT: Int = 24
    const val DEFAULT_PINNED_TOOL_ROUND_TRIPS: Int = 2
    const val DEFAULT_MAX_CONTEXT_TOKENS: Int = 128_000

    private val TOOL_ROLES = setOf(
        "tool",
        "function",
        "function_call",
        "function_call_output",
        "tool_call",
        "tool_result",
        "tool_output",
    )

    private val SYSTEM_ROLES = setOf("system", "developer")

    private val toolSchemaTokens: Int by lazy {
        estimateToolSchemas(AuraToolDefinitions.toolsJson())
    }

    /** Cached estimate of all 24 Aura tool schemas (Responses API format). */
    val auraToolSchemaTokens: Int
        get() = toolSchemaTokens

    /**
     * Estimates tokens for arbitrary text. Deterministic and locale-independent.
     * ASCII chars weigh 1 unit, non-ASCII chars weigh 4 units (1 token), and
     * every started token is rounded up.
     */
    fun estimateText(text: String): Int {
        if (text.isEmpty()) return 0
        var units = 0L
        for (ch in text) {
            units += if (ch.code <= 0x7F) 1L else 4L
        }
        val tokens = (units + (ASCII_CHARS_PER_TOKEN - 1)) / ASCII_CHARS_PER_TOKEN
        return if (tokens > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else tokens.toInt()
    }

    /** System instructions are always pinned and never trimmed away. */
    fun estimateSystemPrompt(systemPrompt: String): Int = estimateText(systemPrompt)

    /**
     * Estimates token cost of tool schemas. An array is treated as a list of
     * tool definitions (each adds [TOOL_SCHEMA_OVERHEAD_TOKENS]); any other
     * JSON element is estimated as a single schema.
     */
    fun estimateToolSchemas(toolSchemas: JsonElement): Int = when (toolSchemas) {
        is JsonArray -> toolSchemas.sumOf { element ->
            TOOL_SCHEMA_OVERHEAD_TOKENS + estimateText(element.toString())
        }
        else -> TOOL_SCHEMA_OVERHEAD_TOKENS + estimateText(toolSchemas.toString())
    }

    /** Estimates all 24 Blood Aura function schemas from [AuraToolDefinitions]. */
    fun estimateAuraToolSchemas(): Int = estimateToolSchemas(AuraToolDefinitions.toolsJson())

    /** Estimates the optional `<workspace>` summary block (blank = 0 tokens). */
    fun estimateWorkspaceSummary(workspaceSummary: String?): Int {
        val trimmed = workspaceSummary?.trim().orEmpty()
        if (trimmed.isEmpty()) return 0
        return WORKSPACE_WRAPPER_TOKENS + estimateText(trimmed)
    }

    /** One conversation turn: per-message overhead + role + content. */
    fun estimateTurn(turn: OpenAiConversationTurn): Int {
        if (turn.content.isBlank()) return 0
        return MESSAGE_OVERHEAD_TOKENS +
            estimateText(turn.role) +
            estimateText(turn.content)
    }

    fun estimateHistory(history: List<OpenAiConversationTurn>): Int {
        var total = 0
        for (turn in history) total += estimateTurn(turn)
        return total
    }

    /**
     * Recognizes tool round-trip history turns by role. Callers with a custom
     * encoding can pass their own predicate to [trimHistory].
     */
    fun isToolRoundTripTurn(turn: OpenAiConversationTurn): Boolean =
        turn.role.trim().lowercase(Locale.ROOT) in TOOL_ROLES

    /** System/developer messages embedded in history are pinned like the system prompt. */
    fun isPinnedSystemTurn(turn: OpenAiConversationTurn): Boolean =
        turn.role.trim().lowercase(Locale.ROOT) in SYSTEM_ROLES

    /**
     * Trims oldest regular history first until it fits [maxHistoryTokens] and
     * [maxTurns]. The following are always preserved even if they exceed the
     * budget (the caller can detect this via the returned [HistoryTrimResult]):
     *  - embedded `system` / `developer` turns;
     *  - the latest [pinnedLatestToolRoundTrips] contiguous tool round-trip
     *    groups (detected by [isToolTurn], default [isToolRoundTripTurn]).
     *
     * Kept turns preserve their original chronological order.
     */
    fun trimHistory(
        history: List<OpenAiConversationTurn>,
        maxHistoryTokens: Int,
        maxTurns: Int = Int.MAX_VALUE,
        pinnedLatestToolRoundTrips: Int = DEFAULT_PINNED_TOOL_ROUND_TRIPS,
        isToolTurn: (OpenAiConversationTurn) -> Boolean = { isToolRoundTripTurn(it) },
    ): HistoryTrimResult {
        require(maxHistoryTokens >= 0) { "maxHistoryTokens must be >= 0" }
        require(maxTurns >= 0) { "maxTurns must be >= 0" }
        require(pinnedLatestToolRoundTrips >= 0) {
            "pinnedLatestToolRoundTrips must be >= 0"
        }
        if (history.isEmpty()) {
            return HistoryTrimResult(emptyList(), 0, 0, 0, truncated = false)
        }

        val costs = IntArray(history.size) { estimateTurn(history[it]) }
        val pinned = BooleanArray(history.size)

        // Embedded system/developer instructions are always pinned.
        for (index in history.indices) {
            if (isPinnedSystemTurn(history[index])) pinned[index] = true
        }

        // Pin the newest contiguous tool round-trip groups (scanning backwards).
        if (pinnedLatestToolRoundTrips > 0) {
            var roundsFound = 0
            var index = history.lastIndex
            while (index >= 0 && roundsFound < pinnedLatestToolRoundTrips) {
                if (isToolTurn(history[index])) {
                    while (index >= 0 && isToolTurn(history[index])) {
                        pinned[index] = true
                        index--
                    }
                    roundsFound++
                } else {
                    index--
                }
            }
        }

        var pinnedTokens = 0
        var pinnedCount = 0
        for (index in history.indices) {
            if (pinned[index]) {
                pinnedTokens += costs[index]
                pinnedCount++
            }
        }

        val regularBudget = (maxHistoryTokens - pinnedTokens).coerceAtLeast(0)
        val regularCap = (maxTurns - pinnedCount).coerceAtLeast(0)
        val keep = BooleanArray(history.size)
        var regularTokens = 0
        var regularTurns = 0
        var stopped = false

        for (index in history.lastIndex downTo 0) {
            if (pinned[index]) {
                keep[index] = true
                continue
            }
            if (stopped) continue
            val cost = costs[index]
            val fitsTokens = regularTokens + cost <= regularBudget
            val fitsTurns = regularTurns < regularCap
            if (fitsTokens && fitsTurns) {
                keep[index] = true
                regularTokens += cost
                regularTurns++
            } else {
                // Oldest-first trimming: once a turn doesn't fit, drop it and
                // everything older than it.
                stopped = true
            }
        }

        val kept = ArrayList<OpenAiConversationTurn>(history.size)
        var keptTokens = 0
        var keptPinned = 0
        for (index in history.indices) {
            if (!keep[index]) continue
            kept += history[index]
            keptTokens += costs[index]
            if (pinned[index]) keptPinned++
        }
        return HistoryTrimResult(
            turns = kept,
            tokens = keptTokens,
            droppedCount = history.size - kept.size,
            pinnedTurns = keptPinned,
            truncated = kept.size != history.size,
        )
    }

    /** Estimates all request sections without trimming. */
    fun estimateRequest(
        systemPrompt: String,
        workspaceSummary: String? = null,
        history: List<OpenAiConversationTurn> = emptyList(),
        toolSchemas: JsonElement? = null,
    ): TokenBreakdown {
        val systemTokens = estimateSystemPrompt(systemPrompt)
        val toolTokens = if (toolSchemas == null) {
            auraToolSchemaTokens
        } else {
            estimateToolSchemas(toolSchemas)
        }
        val workspaceTokens = estimateWorkspaceSummary(workspaceSummary)
        val historyTokens = estimateHistory(history)
        return TokenBreakdown(
            systemTokens = systemTokens,
            toolTokens = toolTokens,
            workspaceTokens = workspaceTokens,
            historyTokens = historyTokens,
        )
    }

    /**
     * Fits a full request into [maxContextTokens] while keeping the pinned
     * system prompt, Aura tool schemas, workspace summary, embedded system
     * turns, and the latest tool round-trips. Remaining space after fixed
     * sections and [reserveOutputTokens] is given to the newest history turns.
     */
    fun fitToBudget(
        systemPrompt: String,
        workspaceSummary: String? = null,
        history: List<OpenAiConversationTurn> = emptyList(),
        maxContextTokens: Int = DEFAULT_MAX_CONTEXT_TOKENS,
        toolSchemas: JsonElement? = null,
        maxHistoryTurns: Int = Int.MAX_VALUE,
        reserveOutputTokens: Int = 0,
        pinnedLatestToolRoundTrips: Int = DEFAULT_PINNED_TOOL_ROUND_TRIPS,
        isToolTurn: (OpenAiConversationTurn) -> Boolean = { isToolRoundTripTurn(it) },
    ): TokenBudgetPlan {
        require(maxContextTokens >= 0) { "maxContextTokens must be >= 0" }
        require(reserveOutputTokens >= 0) { "reserveOutputTokens must be >= 0" }
        require(maxHistoryTurns >= 0) { "maxHistoryTurns must be >= 0" }

        val systemTokens = estimateSystemPrompt(systemPrompt)
        val toolTokens = if (toolSchemas == null) {
            auraToolSchemaTokens
        } else {
            estimateToolSchemas(toolSchemas)
        }
        val workspaceTokens = estimateWorkspaceSummary(workspaceSummary)
        val fixedTokens = systemTokens + toolTokens + workspaceTokens
        val historyBudget = (maxContextTokens - reserveOutputTokens - fixedTokens)
            .coerceAtLeast(0)
        val trimmed = trimHistory(
            history = history,
            maxHistoryTokens = historyBudget,
            maxTurns = maxHistoryTurns,
            pinnedLatestToolRoundTrips = pinnedLatestToolRoundTrips,
            isToolTurn = isToolTurn,
        )
        return TokenBudgetPlan(
            breakdown = TokenBreakdown(
                systemTokens = systemTokens,
                toolTokens = toolTokens,
                workspaceTokens = workspaceTokens,
                historyTokens = trimmed.tokens,
            ),
            history = trimmed,
            maxContextTokens = maxContextTokens,
            reserveOutputTokens = reserveOutputTokens,
            historyBudgetTokens = historyBudget,
        )
    }
}

// ---------------------------------------------------------------------------
// Tool-Call Deduplicator
// ---------------------------------------------------------------------------

/**
 * Detects identical redundant tool calls within a single model round so the
 * OS never double-opens an app or double-toggles a setting.
 *
 * Identity is `normalized tool name + canonical sorted JSON arguments`.
 * Object keys are sorted recursively, whitespace is discarded, numeric
 * literals are normalized (e.g. `1.0` == `1`), and array order is preserved.
 * Call [beginRound] (or [reset]) at the start of each model round.
 */
class ToolCallDeduplicator {

    // fingerprint -> first callId that claimed it in the current round
    private val seen = LinkedHashMap<String, String>()

    /** Clears per-round state; call before processing each new model response. */
    @Synchronized
    fun beginRound() {
        seen.clear()
    }

    /** Alias for [beginRound] (barge-in / cancellation reset). */
    @Synchronized
    fun reset() {
        seen.clear()
    }

    /**
     * Records and accepts [call] if its fingerprint has not been seen this
     * round. Returns `true` for the first occurrence and `false` for duplicates.
     * Thread-safe so parallel tool dispatch cannot double-execute.
     */
    @Synchronized
    fun tryAccept(call: ToolCallRequest): Boolean =
        acceptLocked(call.name, call.argumentsJson, call.callId)

    /** Convenience overload without a [ToolCallRequest]. */
    @Synchronized
    fun tryAccept(name: String, argumentsJson: String): Boolean =
        acceptLocked(name, argumentsJson, "")

    /** Returns true if this call was already accepted in the current round. */
    @Synchronized
    fun isDuplicate(call: ToolCallRequest): Boolean =
        seen.containsKey(canonicalKey(call.name, call.argumentsJson))

    @Synchronized
    fun isDuplicate(name: String, argumentsJson: String): Boolean =
        seen.containsKey(canonicalKey(name, argumentsJson))

    /**
     * Filters [calls] against both the current round state and duplicates
     * inside [calls] itself. Accepted first occurrences are recorded in round
     * state; order is preserved. Safe to call from parallel coroutines.
     */
    @Synchronized
    fun filterNew(calls: List<ToolCallRequest>): List<ToolCallRequest> {
        if (calls.isEmpty()) return emptyList()
        val accepted = ArrayList<ToolCallRequest>(calls.size)
        for (call in calls) {
            if (acceptLocked(call.name, call.argumentsJson, call.callId)) {
                accepted += call
            }
        }
        return accepted
    }

    /** Duplicates occurring inside [calls] itself; does not mutate round state. */
    fun findDuplicates(calls: List<ToolCallRequest>): List<ToolCallRequest> {
        if (calls.isEmpty()) return emptyList()
        val localSeen = HashSet<String>()
        val duplicates = ArrayList<ToolCallRequest>()
        for (call in calls) {
            if (!localSeen.add(canonicalKey(call.name, call.argumentsJson))) {
                duplicates += call
            }
        }
        return duplicates
    }

    /** Call IDs of intra-batch duplicates; does not mutate round state. */
    fun duplicateCallIds(calls: List<ToolCallRequest>): Set<String> =
        findDuplicates(calls).mapTo(LinkedHashSet()) { it.callId }

    @Synchronized
    fun seenKeys(): Set<String> = LinkedHashSet(seen.keys)

    @Synchronized
    fun firstCallIdFor(canonicalKey: String): String? = seen[canonicalKey]

    @get:Synchronized
    val seenCount: Int
        get() = seen.size

    private fun acceptLocked(name: String, argumentsJson: String, callId: String): Boolean {
        val key = canonicalKey(name, argumentsJson)
        if (seen.containsKey(key)) return false
        seen[key] = callId
        return true
    }

    companion object {
        private val NUMBER_REGEX = Regex("-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?")
        private val WHITESPACE_REGEX = Regex("\\s+")

        /**
         * Canonical JSON string for model tool arguments: recursively sorted
         * object keys, no insignificant whitespace, normalized numbers,
         * preserved array order. Blank input is `{}`. Invalid JSON falls back
         * to a trimmed, whitespace-collapsed string so malformed arguments
         * still dedupe deterministically.
         */
        fun canonicalArguments(argumentsJson: String): String {
            val raw = argumentsJson.trim()
            if (raw.isEmpty()) return "{}"
            return try {
                canonicalize(Json.parseToJsonElement(raw))
            } catch (_: Exception) {
                raw.replace(WHITESPACE_REGEX, " ")
            }
        }

        /** `normalizedToolName|canonicalArgumentsJson` fingerprint key. */
        fun canonicalKey(name: String, argumentsJson: String): String {
            val normalizedName = name.trim().lowercase(Locale.ROOT)
            return "$normalizedName|${canonicalArguments(argumentsJson)}"
        }

        /** Pure one-round deduplication preserving first occurrences and order. */
        fun deduplicate(calls: List<ToolCallRequest>): List<ToolCallRequest> =
            ToolCallDeduplicator().filterNew(calls)

        private fun canonicalize(element: JsonElement): String = when (element) {
            JsonNull -> "null"
            is JsonObject -> element.entries
                .sortedBy { it.key }
                .joinToString(separator = ",", prefix = "{", postfix = "}") { (key, value) ->
                    "${JsonPrimitive(key)}:${canonicalize(value)}"
                }
            is JsonArray -> element.joinToString(separator = ",", prefix = "[", postfix = "]") {
                canonicalize(it)
            }
            is JsonPrimitive -> canonicalPrimitive(element)
        }

        private fun canonicalPrimitive(primitive: JsonPrimitive): String {
            if (primitive.isString) return JsonPrimitive(primitive.content).toString()
            val content = primitive.content
            if (NUMBER_REGEX.matches(content)) {
                try {
                    return BigDecimal(content).stripTrailingZeros().toPlainString()
                } catch (_: NumberFormatException) {
                    // Fall through to raw content below.
                }
            }
            return content
        }
    }
}

// ---------------------------------------------------------------------------
// Streaming Delta Coalescer
// ---------------------------------------------------------------------------

/**
 * Coalesces micro-token SSE deltas into smooth UI/TTS bursts to keep
 * NeuTTS Mini 1 TTFA low without flickering the HUD on every token.
 *
 * Flush rules (checked on every [append] and on [tick]):
 *  1. immediately when the new delta contains sentence punctuation
 *     (`.`, `!`, `?` by default) for minimal first-audio latency;
 *  2. immediately when buffered text reaches [maxBufferedChars];
 *  3. when [flushIntervalMs] has elapsed since the first buffered character;
 *  4. explicitly via [flush] at end-of-stream or barge-in cancel.
 *
 * Time is supplied by the caller's monotonic clock (or injected [clock]) so
 * the class is deterministic and easy to test. Not thread-safe; drive it from
 * the single SSE collector coroutine.
 */
class DeltaCoalescer(
    val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    val maxBufferedChars: Int = DEFAULT_MAX_BUFFERED_CHARS,
    val sentencePunctuation: Set<Char> = DEFAULT_SENTENCE_PUNCTUATION,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val buffer = StringBuilder()
    private var firstBufferedAtMs: Long? = null

    init {
        require(flushIntervalMs >= 0L) { "flushIntervalMs must be >= 0" }
        require(maxBufferedChars > 0) { "maxBufferedChars must be > 0" }
    }

    val bufferedChars: Int
        get() = buffer.length

    val hasBufferedText: Boolean
        get() = buffer.isNotEmpty()

    /** Current unflushed text (snapshot). */
    val pendingText: String
        get() = buffer.toString()

    /** Clock timestamp of the first buffered delta, or null when empty. */
    val pendingSinceMs: Long?
        get() = firstBufferedAtMs

    /** Appends [delta] using the injected clock. Returns true if it flushed. */
    fun append(delta: String, emit: (String) -> Unit): Boolean =
        append(delta, clock(), emit)

    /**
     * Appends [delta], then flushes synchronously if punctuation, max chars,
     * or [flushIntervalMs] triggered. Empty deltas are ignored. Returns true
     * when non-empty text was emitted.
     */
    fun append(delta: String, nowMs: Long, emit: (String) -> Unit): Boolean {
        if (delta.isEmpty()) return false
        if (buffer.isEmpty()) firstBufferedAtMs = nowMs
        buffer.append(delta)
        val punctuationHit = delta.any { it in sentencePunctuation }
        val maxCharsHit = buffer.length >= maxBufferedChars
        val intervalHit = flushIntervalMs == 0L || elapsedReached(nowMs)
        return if (punctuationHit || maxCharsHit || intervalHit) {
            flush(emit)
        } else {
            false
        }
    }

    /** Periodic timer hook using the injected clock. */
    fun tick(emit: (String) -> Unit): Boolean = tick(clock(), emit)

    /**
     * Periodic timer hook: flushes buffered text once [flushIntervalMs] has
     * elapsed since the first buffered delta. Returns true if it emitted.
     */
    fun tick(nowMs: Long, emit: (String) -> Unit): Boolean {
        if (buffer.isEmpty()) return false
        return if (elapsedReached(nowMs)) flush(emit) else false
    }

    /**
     * Flushes all buffered text immediately (end-of-response / cancel).
     * Emits nothing and returns false when the buffer is empty.
     */
    fun flush(emit: (String) -> Unit): Boolean {
        if (buffer.isEmpty()) return false
        val value = buffer.toString()
        buffer.setLength(0)
        firstBufferedAtMs = null
        emit(value)
        return true
    }

    /** Flushes and returns the buffered text (or `""` when empty). */
    fun flushAndGet(): String {
        if (buffer.isEmpty()) return ""
        val value = buffer.toString()
        buffer.setLength(0)
        firstBufferedAtMs = null
        return value
    }

    /** Clears pending text and timer (barge-in / cancellation). */
    fun reset() {
        buffer.setLength(0)
        firstBufferedAtMs = null
    }

    private fun elapsedReached(nowMs: Long): Boolean {
        val started = firstBufferedAtMs ?: return false
        return nowMs - started >= flushIntervalMs
    }

    companion object {
        const val DEFAULT_FLUSH_INTERVAL_MS: Long = 45L
        const val DEFAULT_MAX_BUFFERED_CHARS: Int = 48
        val DEFAULT_SENTENCE_PUNCTUATION: Set<Char> = setOf('.', '!', '?')
    }
}
