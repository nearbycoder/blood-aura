package com.bloodaura.voice.accessibility

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

// ============================================================================
// Pure, platform-agnostic UI tree model
// ============================================================================

/**
 * Snapshot of one node in a floating third-party Android app's accessibility
 * tree. Mirrors the subset of `android.view.accessibility.AccessibilityNodeInfo`
 * that the voice bridge needs, with no Android dependency so every behaviour is
 * exercised in plain JVM unit tests.
 *
 * Mapping to `AccessibilityNodeInfo`:
 *  - [nodeId]             <- stable hash / virtual id (or `View.generateViewId`)
 *  - [text]               <- `text?.toString().orEmpty()`
 *  - [contentDescription] <- `contentDescription?.toString().orEmpty()`
 *  - [className]          <- `className?.toString().orEmpty()`
 *  - [clickable], [scrollable], [editable], [focused], [isPassword] <- same flags
 *  - [boundsLeft/Top/Right/Bottom] <- `Rect` from `getBoundsInScreen`
 *  - [children]           <- `getChild(i)` recursively
 */
data class SpatialUiNode(
    val nodeId: String,
    val text: String = "",
    val contentDescription: String = "",
    val className: String = "",
    val clickable: Boolean = false,
    val scrollable: Boolean = false,
    val editable: Boolean = false,
    val focused: Boolean = false,
    val boundsLeft: Int = 0,
    val boundsTop: Int = 0,
    val boundsRight: Int = 0,
    val boundsBottom: Int = 0,
    val children: List<SpatialUiNode> = emptyList(),
    /** Android `AccessibilityNodeInfo.isPassword`; such fields are never read or logged. */
    val isPassword: Boolean = false,
    /** Android `AccessibilityNodeInfo.isEnabled`. */
    val enabled: Boolean = true,
    /** Android `AccessibilityNodeInfo.isVisibleToUser`. */
    val visible: Boolean = true,
) {
    val width: Int get() = boundsRight - boundsLeft
    val height: Int get() = boundsBottom - boundsTop
    val area: Long get() = if (width > 0 && height > 0) width.toLong() * height.toLong() else 0L

    /** Interactive controls receive number badges and can be voice targets. */
    val isInteractive: Boolean
        get() = visible && enabled && (clickable || scrollable || editable)

    /** Sensitive fields must never have their text read aloud, logged, or echoed. */
    val isSensitive: Boolean
        get() = isPassword || className.lowercase(Locale.ROOT).contains("password")

    /** Human-readable label for target matching / disambiguation. */
    val label: String
        get() = when {
            text.isNotBlank() -> text.trim()
            contentDescription.isNotBlank() -> contentDescription.trim()
            else -> ""
        }

    /** Safe label that never exposes a password/PIN field's contents. */
    val safeLabel: String
        get() = when {
            isSensitive -> "password field"
            label.isNotBlank() -> label
            className.isNotBlank() -> className.substringAfterLast('.').ifBlank { "control" }
            else -> "control"
        }
}

/** One 1-indexed badge assigned to an interactive visible node. */
data class NumberedNode(
    val number: Int,
    val node: SpatialUiNode,
) {
    val label: String get() = node.safeLabel
}

// ============================================================================
// Show-Numbers overlay assigner
// ============================================================================

/**
 * Flattens the tree in deterministic reading order: top-to-bottom, then
 * left-to-right. Nodes sharing a position keep their traversal order.
 */
fun flattenInReadingOrder(root: SpatialUiNode?): List<SpatialUiNode> {
    if (root == null) return emptyList()
    val ordered = ArrayList<Pair<Int, SpatialUiNode>>()
    fun visit(node: SpatialUiNode) {
        ordered += ordered.size to node
        for (child in node.children) visit(child)
    }
    visit(root)
    return ordered
        .sortedWith(
            compareBy<Pair<Int, SpatialUiNode>>(
                { it.second.boundsTop },
                { it.second.boundsLeft },
                { it.first },
            ),
        )
        .map { it.second }
}

/** Convenience helper returning all visible nodes in reading order. */
fun SpatialUiNode.flattenReadingOrder(): List<SpatialUiNode> = flattenInReadingOrder(this)

/**
 * Assigns deterministic 1-indexed badges (`1, 2, 3...`) to every interactive,
 * visible, enabled node in reading order so the user can say "Tap 7".
 */
fun assignNumberLabels(root: SpatialUiNode?): List<NumberedNode> =
    flattenInReadingOrder(root)
        .asSequence()
        .filter { it.isInteractive }
        .mapIndexed { index, node -> NumberedNode(number = index + 1, node = node) }
        .toList()

/** Map view of [assignNumberLabels], keyed by badge number. */
fun numberLabelMap(root: SpatialUiNode?): Map<Int, SpatialUiNode> =
    assignNumberLabels(root).associate { it.number to it.node }

// ============================================================================
// Fuzzy target resolver
// ============================================================================

/** Result of resolving a spoken target query against the visible UI tree. */
sealed class ResolvedTarget {
    data class Single(
        val node: SpatialUiNode,
        val number: Int? = null,
    ) : ResolvedTarget()

    data class Ambiguous(
        val candidates: List<SpatialUiNode>,
        val query: String = "",
    ) : ResolvedTarget()

    data object NotFound : ResolvedTarget()
}

private val PUNCTUATION_REGEX = Regex("[^\\p{L}\\p{N}]+")
private val WHITESPACE_REGEX = Regex("\\s+")
private val NUMBER_QUERY_REGEX = Regex("^(?:(?:tap|click|press|select|number|no|button|#)\\s*)*(\\d+)$")

internal fun normalizeSpokenText(value: String): String =
    value.lowercase(Locale.ROOT)
        .replace(PUNCTUATION_REGEX, " ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()

private fun tokenize(value: String): List<String> =
    normalizeSpokenText(value).split(' ').filter { it.isNotBlank() }

private fun ratioBonus(queryLength: Int, candidateLength: Int): Int {
    if (candidateLength <= 0 || queryLength <= 0) return 0
    val clamped = queryLength.coerceAtMost(candidateLength)
    return (200 * clamped) / candidateLength
}

private fun scoreCandidate(node: SpatialUiNode, normalizedQuery: String, queryTokens: List<String>): Int {
    val fields = listOfNotNull(
        node.text.takeIf { it.isNotBlank() }?.let(::normalizeSpokenText),
        node.contentDescription.takeIf { it.isNotBlank() }?.let(::normalizeSpokenText),
    ).filter { it.isNotBlank() }

    var best = 0
    for (field in fields) {
        when {
            field == normalizedQuery -> best = maxOf(best, 1000)
            field.startsWith(normalizedQuery) ->
                best = maxOf(best, 700 + ratioBonus(normalizedQuery.length, field.length))
            field.contains(normalizedQuery) ->
                best = maxOf(best, 500 + ratioBonus(normalizedQuery.length, field.length))
        }
        val fieldTokens = field.split(' ').filter { it.isNotBlank() }
        if (queryTokens.isNotEmpty()) {
            val matchedTokens = queryTokens.count { q -> fieldTokens.any { it == q || it.startsWith(q) } }
            if (matchedTokens > 0) {
                val tokenScore = 300 + (300 * matchedTokens) / queryTokens.size
                best = maxOf(best, tokenScore)
            }
        }
    }
    return best
}

/**
 * Resolves [spokenQuery] against the numbered interactive nodes of [root].
 *
 * Priority: exact badge number, exact text/contentDescription, prefix,
 * substring, then token overlap. Ties at the top score come back as
 * [ResolvedTarget.Ambiguous] so the bridge can ask for clarification.
 */
fun resolveTarget(root: SpatialUiNode?, spokenQuery: String): ResolvedTarget {
    if (root == null) return ResolvedTarget.NotFound
    val trimmed = spokenQuery.trim()
    if (trimmed.isEmpty()) return ResolvedTarget.NotFound

    val numbered = assignNumberLabels(root)
    if (numbered.isEmpty()) return ResolvedTarget.NotFound

    val normalized = normalizeSpokenText(trimmed)
    if (normalized.isEmpty()) return ResolvedTarget.NotFound

    NUMBER_QUERY_REGEX.matchEntire(normalized)?.let { match ->
        val requested = match.groupValues[1].toIntOrNull()
        if (requested != null) {
            numbered.firstOrNull { it.number == requested }?.let { return ResolvedTarget.Single(it.node, it.number) }
            return ResolvedTarget.NotFound
        }
    }

    val queryTokens = tokenize(trimmed)
    if (queryTokens.isEmpty()) return ResolvedTarget.NotFound

    val scored = numbered.mapNotNull { entry ->
        val score = scoreCandidate(entry.node, normalized, queryTokens)
        if (score > 0) Triple(entry, score, entry.number) else null
    }
    if (scored.isEmpty()) return ResolvedTarget.NotFound

    val topScore = scored.maxOf { it.second }
    val best = scored.filter { it.second == topScore }
    return if (best.size == 1) {
        ResolvedTarget.Single(best.single().first.node, best.single().first.number)
    } else {
        val candidates = best
            .sortedBy { it.first.number }
            .map { it.first.node }
        ResolvedTarget.Ambiguous(candidates, trimmed)
    }
}

// ============================================================================
// Voice UI intent parser
// ============================================================================

enum class VoiceActionType {
    CLICK,
    LONG_CLICK,
    SCROLL_DOWN,
    SCROLL_UP,
    SCROLL_LEFT,
    SCROLL_RIGHT,
    INPUT_TEXT,
    CLEAR_TEXT,
    BACK,
    HOME,
    SHOW_NUMBERS,
    HIDE_NUMBERS,
    READ_VISIBLE_TEXT,
    UNKNOWN,
}

typealias VoiceUiActionType = VoiceActionType

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

data class VoiceUiIntent(
    val type: VoiceActionType,
    val query: String? = null,
    val text: String? = null,
    val rawUtterance: String = "",
) {
    val action: VoiceActionType get() = type
    val command: VoiceActionType get() = type
}

private const val INPUT_TEXT_PATTERN = "^(?:type|enter|write|input|dictate)\\s+(.+)$"
private const val LONG_CLICK_PATTERN =
    "^(?:long\\s*click|long\\s*press|press\\s+and\\s+hold|hold)\\s+(.+)$"
private const val CLICK_PATTERN =
    "^(?:click|tap|press|select|choose|activate|hit)\\s+(.+)$"

private fun stripWrappingQuotes(value: String): String {
    var result = value.trim()
    val quotePairs = listOf('"' to '"', '\'' to '\'')
    for ((open, close) in quotePairs) {
        if (result.length >= 2 && result.first() == open && result.last() == close) {
            result = result.substring(1, result.length - 1).trim()
        }
    }
    return result
}

private fun extractAfter(regex: String, input: String): String? =
    Regex(regex, RegexOption.IGNORE_CASE).matchEntire(input)?.groupValues?.getOrNull(1)

/** Stateless natural-language -> UI action parser. */
object VoiceUiIntentParser {

    fun parse(utterance: String): VoiceUiIntent {
        val raw = utterance.trim()
        if (raw.isEmpty()) return VoiceUiIntent(VoiceActionType.UNKNOWN, rawUtterance = utterance)

        val normalized = normalizeSpokenText(raw)
        if (normalized.isEmpty()) return VoiceUiIntent(VoiceActionType.UNKNOWN, rawUtterance = utterance)

        // Long click must be checked before plain click.
        extractAfter(LONG_CLICK_PATTERN, raw)?.let { target ->
            val query = cleanTargetQuery(target)
            if (query.isNotEmpty()) {
                return VoiceUiIntent(VoiceActionType.LONG_CLICK, query = query, rawUtterance = utterance)
            }
        }

        // Text input preserves original casing and spacing.
        extractAfter(INPUT_TEXT_PATTERN, raw)?.let { dictated ->
            val text = stripWrappingQuotes(dictated)
            if (text.isNotEmpty()) {
                return VoiceUiIntent(VoiceActionType.INPUT_TEXT, text = text, rawUtterance = utterance)
            }
        }

        // Navigation phrases before generic click so "press back" is BACK.
        if (normalized == "back" ||
            normalized == "go back" ||
            normalized == "press back" ||
            normalized == "navigate back" ||
            normalized == "previous page"
        ) {
            return VoiceUiIntent(VoiceActionType.BACK, rawUtterance = utterance)
        }
        if (normalized == "home" ||
            normalized == "go home" ||
            normalized == "press home" ||
            normalized == "go to home" ||
            normalized == "home screen" ||
            normalized == "go to home screen"
        ) {
            return VoiceUiIntent(VoiceActionType.HOME, rawUtterance = utterance)
        }

        extractAfter(CLICK_PATTERN, raw)?.let { target ->
            val query = cleanTargetQuery(target)
            if (query.isNotEmpty()) {
                return VoiceUiIntent(VoiceActionType.CLICK, query = query, rawUtterance = utterance)
            }
        }

        when {
            matchesClearText(normalized) ->
                return VoiceUiIntent(VoiceActionType.CLEAR_TEXT, rawUtterance = utterance)

            matchesScroll(normalized, "down") ->
                return VoiceUiIntent(VoiceActionType.SCROLL_DOWN, rawUtterance = utterance)
            matchesScroll(normalized, "up") ->
                return VoiceUiIntent(VoiceActionType.SCROLL_UP, rawUtterance = utterance)
            matchesScroll(normalized, "left") ->
                return VoiceUiIntent(VoiceActionType.SCROLL_LEFT, rawUtterance = utterance)
            matchesScroll(normalized, "right") ->
                return VoiceUiIntent(VoiceActionType.SCROLL_RIGHT, rawUtterance = utterance)

            matchesHideNumbers(normalized) ->
                return VoiceUiIntent(VoiceActionType.HIDE_NUMBERS, rawUtterance = utterance)

            matchesShowNumbers(normalized) ->
                return VoiceUiIntent(VoiceActionType.SHOW_NUMBERS, rawUtterance = utterance)

            matchesReadVisibleText(normalized) ->
                return VoiceUiIntent(VoiceActionType.READ_VISIBLE_TEXT, rawUtterance = utterance)

            else -> return VoiceUiIntent(VoiceActionType.UNKNOWN, rawUtterance = utterance)
        }
    }
}

private fun cleanTargetQuery(target: String): String {
    var result = stripWrappingQuotes(target)
    result = result.trim().trimEnd('.', '!', '?', ',', ';', ':')
    result = result.replace(Regex("^(?:on|the)\\s+", RegexOption.IGNORE_CASE), "").trim()
    // "the subscribe button" -> "subscribe" so filler words do not create ties.
    val withoutButton = result.replace(Regex("\\s+button$", RegexOption.IGNORE_CASE), "").trim()
    if (withoutButton.isNotEmpty()) result = withoutButton
    return result
}

private fun matchesClearText(normalized: String): Boolean {
    if (normalized == "clear" || normalized == "clear all" || normalized == "erase") return true
    val prefixes = listOf(
        "clear text",
        "clear the text",
        "clear field",
        "clear the field",
        "clear input",
        "clear the input",
        "clear everything",
        "erase text",
        "delete text",
        "delete the text",
    )
    return prefixes.any { normalized == it || normalized.startsWith("$it ") }
}

private fun matchesScroll(normalized: String, direction: String): Boolean {
    val verb = Regex("^(?:scroll|swipe|page|flick|move)\\b").containsMatchIn(normalized)
    if (!verb) return false
    val tokens = normalized.split(' ')
    return direction in tokens || "$direction" in normalized && tokens.any { it == "${direction}ward" || it == "${direction}s" }
}

private fun matchesShowNumbers(normalized: String): Boolean {
    if (normalized == "numbers" || normalized == "show numbers" || normalized == "number buttons") return true
    if (Regex("^(?:show|display|put|overlay)\\b.*\\b(?:numbers|number\\s+labels|labels|badges)\\b").containsMatchIn(normalized)) {
        return true
    }
    if (Regex("^(?:number|label)\\s+(?:the\\s+)?(?:buttons|controls|items|links|everything|it\\s+all)\\b").containsMatchIn(normalized)) {
        return true
    }
    if (Regex("^(?:assign|add)\\s+(?:numbers|number\\s+labels|labels|badges)\\b").containsMatchIn(normalized)) {
        return true
    }
    return false
}

private fun matchesHideNumbers(normalized: String): Boolean {
    if (normalized == "hide numbers" || normalized == "hide labels") return true
    if (Regex("^(?:hide|remove|clear|dismiss|turn\\s+off)\\b.*\\b(?:numbers|number\\s+labels|labels|badges|overlay)\\b").containsMatchIn(normalized)) {
        return true
    }
    return false
}

private fun matchesReadVisibleText(normalized: String): Boolean {
    val exact = setOf(
        "read this",
        "read page",
        "read screen",
        "read this page",
        "read the page",
        "read the screen",
        "read this screen",
        "read visible text",
        "read aloud",
        "read this aloud",
        "read it",
        "read everything",
        "what s on screen",
        "what is on screen",
        "what s on this screen",
        "what is on this screen",
        "what s on the screen",
        "what is on the screen",
    )
    if (normalized in exact) return true
    val hasVerb = Regex("\\b(?:read|describe|summarize)\\b").containsMatchIn(normalized)
    val hasTarget = Regex("\\b(?:page|screen|visible|text|content|aloud|everything|this)\\b").containsMatchIn(normalized)
    return hasVerb && hasTarget
}

/** Top-level convenience wrapper for [VoiceUiIntentParser.parse]. */
fun parseVoiceUiIntent(utterance: String): VoiceUiIntent = VoiceUiIntentParser.parse(utterance)

// ============================================================================
// Sink interface & state model
// ============================================================================

/** Sink that performs resolved actions on the floating app (e.g. via AccessibilityService). */
interface UiActionExecutor {
    fun click(node: SpatialUiNode): Boolean = true
    fun longClick(node: SpatialUiNode): Boolean = true
    fun scroll(direction: ScrollDirection): Boolean = true
    fun inputText(node: SpatialUiNode, text: String): Boolean = true
    fun clearText(node: SpatialUiNode): Boolean = true
    fun back(): Boolean = true
    fun home(): Boolean = true
    fun showNumberOverlay(labels: List<NumberedNode>): Boolean = true
    fun hideNumberOverlay(): Boolean = true
    fun speak(text: String) {}
}

data class VoiceAppBridgeState(
    val root: SpatialUiNode? = null,
    val numbersVisible: Boolean = false,
    val numberLabels: List<NumberedNode> = emptyList(),
    val lastIntent: VoiceUiIntent? = null,
    val lastResult: VoiceUiActionResult? = null,
    val lastSpokenFeedback: String? = null,
    val lastReadAloudText: String? = null,
    val ambiguousCandidates: List<SpatialUiNode> = emptyList(),
) {
    val numberOverlayVisible: Boolean get() = numbersVisible
    val interactiveCount: Int get() = numberLabels.size
}

data class VoiceUiActionResult(
    val action: VoiceActionType,
    val success: Boolean,
    val spokenFeedback: String,
    val resolvedNode: SpatialUiNode? = null,
    val targetNumber: Int? = null,
    val readAloudText: String? = null,
    val ambiguousCandidates: List<SpatialUiNode> = emptyList(),
    val error: String? = null,
) {
    val message: String get() = spokenFeedback
    val spokenText: String get() = spokenFeedback
}

// ============================================================================
// Read-aloud summary & sensitive-field guard
// ============================================================================

const val DEFAULT_MAX_READ_ALOUD_CHARS: Int = 600

/**
 * Extracts clean reading-order text for NeuTTS Mini 1. Password/PIN fields and
 * their subtrees are always skipped so secrets are never read aloud.
 */
fun extractReadableSummary(
    root: SpatialUiNode?,
    maxChars: Int = DEFAULT_MAX_READ_ALOUD_CHARS,
): String {
    if (root == null || maxChars <= 0) return ""
    val pieces = ArrayList<String>()
    val seen = HashSet<String>()

    // Traverse in sorted reading order while pruning sensitive subtrees.
    val ordered = flattenInReadingOrder(root)
    // Build a set of sensitive subtree ids by walking recursively first.
    val sensitiveSubtreeIds = HashSet<String>()
    fun markSensitive(node: SpatialUiNode) {
        if (node.isSensitive) {
            fun markAll(n: SpatialUiNode) {
                sensitiveSubtreeIds += n.nodeId
                for (child in n.children) markAll(child)
            }
            markAll(node)
        } else {
            for (child in node.children) markSensitive(child)
        }
    }
    markSensitive(root)

    for (node in ordered) {
        if (node.nodeId in sensitiveSubtreeIds) continue
        if (!node.visible) continue
        val text = node.text.trim()
        val description = node.contentDescription.trim()
        val spoken = when {
            text.isNotEmpty() && description.isNotEmpty() && text != description -> "$text, $description"
            text.isNotEmpty() -> text
            description.isNotEmpty() -> description
            else -> ""
        }
        if (spoken.isNotEmpty()) {
            val key = normalizeSpokenText(spoken)
            if (key.isNotEmpty() && seen.add(key)) {
                pieces += spoken
            }
        }
    }

    if (pieces.isEmpty()) return ""
    val joined = buildString {
        pieces.forEachIndexed { index, piece ->
            if (index > 0) append(". ")
            append(piece.trimEnd('.', '!', '?', ',', ';', ':'))
        }
    }
    val cleaned = joined.trim()
    if (cleaned.length <= maxChars) return cleaned
    if (maxChars <= 1) return "…".take(maxChars)
    val cut = cleaned.take(maxChars - 1).trimEnd()
    return "$cut…"
}

/** Top-level alias for [extractReadableSummary]. */
fun readVisibleTextSummary(
    root: SpatialUiNode?,
    maxChars: Int = DEFAULT_MAX_READ_ALOUD_CHARS,
): String = extractReadableSummary(root, maxChars)

// ============================================================================
// Bridge
// ============================================================================

/**
 * Voice-to-app UI tree action bridge.
 *
 * Feed it the current app tree (or pass [root] per utterance) and the user's
 * spoken command; it parses the intent, resolves the fuzzy target, invokes the
 * [UiActionExecutor] sink, and publishes all results on [state].
 */
class VoiceAppActionBridge(
    private val executor: UiActionExecutor,
    private val maxReadAloudChars: Int = DEFAULT_MAX_READ_ALOUD_CHARS,
) {
    private val _state = MutableStateFlow(VoiceAppBridgeState())
    val state: StateFlow<VoiceAppBridgeState> = _state.asStateFlow()

    /** Refreshes the cached tree; keeps the number overlay in sync if visible. */
    fun updateTree(root: SpatialUiNode) {
        val wasVisible = _state.value.numbersVisible
        val labels = if (wasVisible) assignNumberLabels(root) else _state.value.numberLabels
        _state.update {
            it.copy(
                root = root,
                numberLabels = labels,
                lastResult = it.lastResult,
            )
        }
        if (wasVisible) {
            executor.showNumberOverlay(labels)
        }
    }

    fun showNumbers(root: SpatialUiNode? = _state.value.root): List<NumberedNode> {
        val effectiveRoot = root ?: _state.value.root
        val labels = assignNumberLabels(effectiveRoot)
        executor.showNumberOverlay(labels)
        val feedback = if (labels.isEmpty()) {
            "No interactive controls found to number."
        } else {
            "Showing ${labels.size} numbered controls."
        }
        val result = VoiceUiActionResult(
            action = VoiceActionType.SHOW_NUMBERS,
            success = effectiveRoot != null,
            spokenFeedback = feedback,
        )
        _state.update {
            it.copy(
                root = effectiveRoot ?: it.root,
                numbersVisible = true,
                numberLabels = labels,
                lastIntent = VoiceUiIntent(VoiceActionType.SHOW_NUMBERS, rawUtterance = "number the buttons"),
                lastResult = result,
                lastSpokenFeedback = feedback,
                ambiguousCandidates = emptyList(),
            )
        }
        speakIfNeeded(feedback)
        return labels
    }

    fun hideNumbers(): VoiceUiActionResult {
        executor.hideNumberOverlay()
        val feedback = "Numbers hidden."
        val result = VoiceUiActionResult(
            action = VoiceActionType.HIDE_NUMBERS,
            success = true,
            spokenFeedback = feedback,
        )
        _state.update {
            it.copy(
                numbersVisible = false,
                numberLabels = emptyList(),
                lastIntent = VoiceUiIntent(VoiceActionType.HIDE_NUMBERS, rawUtterance = "hide numbers"),
                lastResult = result,
                lastSpokenFeedback = feedback,
                ambiguousCandidates = emptyList(),
            )
        }
        speakIfNeeded(feedback)
        return result
    }

    fun readVisibleText(
        root: SpatialUiNode? = _state.value.root,
        maxChars: Int = maxReadAloudChars,
    ): VoiceUiActionResult {
        val effectiveRoot = root ?: _state.value.root
        val summary = extractReadableSummary(effectiveRoot, maxChars)
        val feedback = summary.ifBlank { "Nothing readable on this screen." }
        val result = VoiceUiActionResult(
            action = VoiceActionType.READ_VISIBLE_TEXT,
            success = effectiveRoot != null,
            spokenFeedback = feedback,
            readAloudText = summary,
        )
        _state.update {
            it.copy(
                root = effectiveRoot ?: it.root,
                lastIntent = VoiceUiIntent(VoiceActionType.READ_VISIBLE_TEXT, rawUtterance = "read this page"),
                lastResult = result,
                lastSpokenFeedback = feedback,
                lastReadAloudText = summary,
                ambiguousCandidates = emptyList(),
            )
        }
        speakIfNeeded(feedback)
        return result
    }

    /** Primary entry point: processes one utterance against an optional fresh tree snapshot. */
    fun handleUtterance(
        utterance: String,
        root: SpatialUiNode? = _state.value.root,
    ): VoiceUiActionResult {
        val intent = VoiceUiIntentParser.parse(utterance)
        val effectiveRoot = root ?: _state.value.root
        if (root != null) {
            val wasVisible = _state.value.numbersVisible
            val labels = if (wasVisible) assignNumberLabels(root) else _state.value.numberLabels
            _state.update { it.copy(root = root, numberLabels = labels) }
        }
        val result = dispatch(intent, effectiveRoot)
        val storedIntent = sanitizeIntent(intent, result)
        _state.update {
            it.copy(
                root = effectiveRoot ?: it.root,
                lastIntent = storedIntent,
                lastResult = result,
                lastSpokenFeedback = result.spokenFeedback,
                lastReadAloudText = result.readAloudText ?: it.lastReadAloudText,
                ambiguousCandidates = result.ambiguousCandidates,
            )
        }
        speakIfNeeded(result.spokenFeedback)
        return result
    }

    /** Type-swapped overload so callers can pass `(root, utterance)` naturally. */
    fun handleUtterance(root: SpatialUiNode, utterance: String): VoiceUiActionResult =
        handleUtterance(utterance, root)

    fun processUtterance(utterance: String, root: SpatialUiNode? = null): VoiceUiActionResult =
        handleUtterance(utterance, root)

    private fun sanitizeIntent(intent: VoiceUiIntent, result: VoiceUiActionResult): VoiceUiIntent {
        if (result.resolvedNode?.isSensitive == true) {
            return intent.copy(
                text = if (intent.text != null) "[REDACTED]" else null,
                rawUtterance = if (intent.text != null) "[REDACTED]" else intent.rawUtterance,
            )
        }
        return intent
    }

    private fun dispatch(intent: VoiceUiIntent, root: SpatialUiNode?): VoiceUiActionResult =
        when (intent.type) {
            VoiceActionType.CLICK -> handleClick(intent, root, long = false)
            VoiceActionType.LONG_CLICK -> handleClick(intent, root, long = true)
            VoiceActionType.SCROLL_DOWN -> performScroll(ScrollDirection.DOWN, "Scrolled down.")
            VoiceActionType.SCROLL_UP -> performScroll(ScrollDirection.UP, "Scrolled up.")
            VoiceActionType.SCROLL_LEFT -> performScroll(ScrollDirection.LEFT, "Scrolled left.")
            VoiceActionType.SCROLL_RIGHT -> performScroll(ScrollDirection.RIGHT, "Scrolled right.")
            VoiceActionType.INPUT_TEXT -> handleInputText(intent, root)
            VoiceActionType.CLEAR_TEXT -> handleClearText(root)
            VoiceActionType.BACK -> {
                val ok = executor.back()
                actionResult(
                    VoiceActionType.BACK,
                    ok,
                    if (ok) "Back." else "Couldn't go back.",
                    error = if (ok) null else "back action failed",
                )
            }
            VoiceActionType.HOME -> {
                val ok = executor.home()
                actionResult(
                    VoiceActionType.HOME,
                    ok,
                    if (ok) "Home." else "Couldn't go home.",
                    error = if (ok) null else "home action failed",
                )
            }
            VoiceActionType.SHOW_NUMBERS -> {
                val labels = assignNumberLabels(root)
                val ok = executor.showNumberOverlay(labels)
                val feedback = if (labels.isEmpty()) "No interactive controls found to number." else "Showing ${labels.size} numbered controls."
                _state.update { it.copy(numbersVisible = true, numberLabels = labels) }
                actionResult(
                    VoiceActionType.SHOW_NUMBERS,
                    ok && root != null,
                    feedback,
                    error = if (!ok) "overlay failed" else null,
                )
            }
            VoiceActionType.HIDE_NUMBERS -> {
                executor.hideNumberOverlay()
                _state.update { it.copy(numbersVisible = false, numberLabels = emptyList()) }
                actionResult(VoiceActionType.HIDE_NUMBERS, true, "Numbers hidden.")
            }
            VoiceActionType.READ_VISIBLE_TEXT -> {
                val summary = extractReadableSummary(root, maxReadAloudChars)
                val feedback = summary.ifBlank { "Nothing readable on this screen." }
                actionResult(
                    VoiceActionType.READ_VISIBLE_TEXT,
                    root != null,
                    feedback,
                    readAloudText = summary,
                )
            }
            VoiceActionType.UNKNOWN -> actionResult(
                VoiceActionType.UNKNOWN,
                false,
                "I didn't understand that command.",
                error = "unrecognized intent",
            )
        }

    private fun handleClick(
        intent: VoiceUiIntent,
        root: SpatialUiNode?,
        long: Boolean,
    ): VoiceUiActionResult {
        val action = if (long) VoiceActionType.LONG_CLICK else VoiceActionType.CLICK
        val query = intent.query?.trim().orEmpty()
        if (query.isEmpty()) {
            return actionResult(action, false, "What should I ${if (long) "long click" else "tap"}?", error = "missing target")
        }
        if (root == null) {
            return actionResult(action, false, "There is no app on screen.", error = "no ui tree")
        }
        return when (val resolved = resolveTarget(root, query)) {
            is ResolvedTarget.Single -> {
                val number = resolved.number
                val ok = if (long) executor.longClick(resolved.node) else executor.click(resolved.node)
                val name = displayName(resolved.node, number)
                val feedback = if (ok) {
                    if (long) "Long-pressed $name." else "Tapped $name."
                } else {
                    "Couldn't ${if (long) "long press" else "tap"} $name."
                }
                actionResult(
                    action = action,
                    success = ok,
                    spokenFeedback = feedback,
                    resolvedNode = resolved.node,
                    targetNumber = number,
                    error = if (ok) null else if (long) "long click action failed" else "click action failed",
                )
            }
            is ResolvedTarget.Ambiguous -> {
                val listing = resolved.candidates.take(3).mapIndexed { index, node ->
                    val number = numberFor(root, node)
                    displayName(node, number).let { if (index == 0) it else "or $it" }
                }.joinToString(", ")
                actionResult(
                    action = action,
                    success = false,
                    spokenFeedback = "Did you mean $listing?",
                    ambiguousCandidates = resolved.candidates,
                    error = "ambiguous target",
                )
            }
            ResolvedTarget.NotFound -> actionResult(
                action = action,
                success = false,
                spokenFeedback = "I couldn't find \"$query\" on this screen.",
                error = "target not found",
            )
        }
    }

    private fun handleInputText(intent: VoiceUiIntent, root: SpatialUiNode?): VoiceUiActionResult {
        val text = intent.text.orEmpty()
        if (root == null) {
            return actionResult(VoiceActionType.INPUT_TEXT, false, "There is no app on screen.", error = "no ui tree")
        }
        return when (val target = resolveEditableTarget(root)) {
            is EditableResolution.None -> actionResult(
                VoiceActionType.INPUT_TEXT,
                false,
                "No text field is focused.",
                error = "no editable field",
            )
            is EditableResolution.Ambiguous -> actionResult(
                VoiceActionType.INPUT_TEXT,
                false,
                "Which field should I type into?",
                ambiguousCandidates = target.nodes,
                error = "ambiguous field",
            )
            is EditableResolution.Single -> {
                val node = target.node
                val ok = executor.inputText(node, text)
                val sensitive = node.isSensitive
                val feedback = when {
                    !ok -> "Couldn't type into ${displayName(node, numberFor(root, node))}."
                    sensitive -> "Text entered."
                    else -> "Typed \"$text\"."
                }
                actionResult(
                    action = VoiceActionType.INPUT_TEXT,
                    success = ok,
                    spokenFeedback = feedback,
                    resolvedNode = node,
                    targetNumber = numberFor(root, node),
                    error = if (ok) null else "input action failed",
                )
            }
        }
    }

    private fun handleClearText(root: SpatialUiNode?): VoiceUiActionResult {
        if (root == null) {
            return actionResult(VoiceActionType.CLEAR_TEXT, false, "There is no app on screen.", error = "no ui tree")
        }
        return when (val target = resolveEditableTarget(root)) {
            is EditableResolution.None -> actionResult(
                VoiceActionType.CLEAR_TEXT,
                false,
                "No text field is focused.",
                error = "no editable field",
            )
            is EditableResolution.Ambiguous -> actionResult(
                VoiceActionType.CLEAR_TEXT,
                false,
                "Which field should I clear?",
                ambiguousCandidates = target.nodes,
                error = "ambiguous field",
            )
            is EditableResolution.Single -> {
                val node = target.node
                val ok = executor.clearText(node)
                val name = displayName(node, numberFor(root, node))
                val feedback = when {
                    !ok -> "Couldn't clear $name."
                    node.isSensitive -> "Field cleared."
                    else -> "Cleared $name."
                }
                actionResult(
                    action = VoiceActionType.CLEAR_TEXT,
                    success = ok,
                    spokenFeedback = feedback,
                    resolvedNode = node,
                    targetNumber = numberFor(root, node),
                    error = if (ok) null else "clear action failed",
                )
            }
        }
    }

    private sealed class EditableResolution {
        data class Single(val node: SpatialUiNode) : EditableResolution()
        data class Ambiguous(val nodes: List<SpatialUiNode>) : EditableResolution()
        data object None : EditableResolution()
    }

    private fun resolveEditableTarget(root: SpatialUiNode): EditableResolution {
        val editables = flattenInReadingOrder(root).filter { it.visible && it.enabled && it.editable }
        if (editables.isEmpty()) return EditableResolution.None
        val focused = editables.filter { it.focused }
        if (focused.size == 1) return EditableResolution.Single(focused.single())
        if (focused.size > 1) return EditableResolution.Ambiguous(focused)
        if (editables.size == 1) return EditableResolution.Single(editables.single())
        return EditableResolution.Ambiguous(editables)
    }

    private fun performScroll(direction: ScrollDirection, feedback: String): VoiceUiActionResult {
        val action = when (direction) {
            ScrollDirection.DOWN -> VoiceActionType.SCROLL_DOWN
            ScrollDirection.UP -> VoiceActionType.SCROLL_UP
            ScrollDirection.LEFT -> VoiceActionType.SCROLL_LEFT
            ScrollDirection.RIGHT -> VoiceActionType.SCROLL_RIGHT
        }
        val ok = executor.scroll(direction)
        return actionResult(
            action,
            ok,
            if (ok) feedback else "Couldn't scroll.",
            error = if (ok) null else "scroll action failed",
        )
    }

    private fun actionResult(
        action: VoiceActionType,
        success: Boolean,
        spokenFeedback: String,
        resolvedNode: SpatialUiNode? = null,
        targetNumber: Int? = null,
        readAloudText: String? = null,
        ambiguousCandidates: List<SpatialUiNode> = emptyList(),
        error: String? = null,
    ): VoiceUiActionResult = VoiceUiActionResult(
        action = action,
        success = success,
        spokenFeedback = spokenFeedback,
        resolvedNode = resolvedNode,
        targetNumber = targetNumber,
        readAloudText = readAloudText,
        ambiguousCandidates = ambiguousCandidates,
        error = error,
    )

    private fun numberFor(root: SpatialUiNode?, node: SpatialUiNode): Int? {
        if (root == null) return null
        return assignNumberLabels(root).firstOrNull { it.node.nodeId == node.nodeId }?.number
    }

    /** Password/PIN fields never have their text or description included in speech. */
    private fun displayName(node: SpatialUiNode, number: Int?): String {
        if (node.isSensitive) {
            return if (number != null) "password field $number" else "password field"
        }
        val label = node.label
        return when {
            label.isNotEmpty() && number != null -> "$label, number $number"
            label.isNotEmpty() -> label
            number != null -> "control $number"
            else -> "control"
        }
    }

    private fun speakIfNeeded(feedback: String) {
        if (feedback.isNotBlank()) {
            executor.speak(feedback)
        }
    }
}
