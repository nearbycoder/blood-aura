package com.bloodaura.voice.dictation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** How dictated words and spoken symbols are rendered. */
enum class DictationMode {
    /** Ordinary prose with spaces, spoken punctuation and sentence auto-capitalization. */
    PROSE,

    /** Identifiers/expressions joined in lower camelCase, symbols attached directly. */
    CODE_CAMEL,

    /** Identifiers/expressions joined in snake_case, symbols attached directly. */
    CODE_SNAKE,

    /** Shell-like text: words stay space-separated, no auto-capitalization. */
    TERMINAL,
}

/**
 * Immutable snapshot of the spatial dictation session.
 *
 * [committedText] contains only finalized text. [interimText] holds the live
 * partial hypothesis preview; it is deliberately kept separate so high-frequency
 * STT partials never churn committed text, undo history or telemetry.
 */
data class DictationState(
    val committedText: String = "",
    val interimText: String = "",
    val displayText: String = "",
    val mode: DictationMode = DictationMode.PROSE,
    val wordCount: Int = 0,
    val characterCount: Int = 0,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
    val isAllSelected: Boolean = false,
    val insertCursorIndex: Int? = null,
    val lastCommand: String? = null,
    val lastUtterance: String? = null,
    val revision: Long = 0L,
) {
    val hasInterim: Boolean get() = interimText.isNotEmpty()

    val selectedText: String? get() = if (isAllSelected) committedText else null
}

/** Outcome returned by [SpatialDictationEngine.processUtterance]. */
data class DictationResult(
    val applied: Boolean,
    val committedText: String,
    val interimText: String,
    val wordCount: Int,
    val characterCount: Int,
    val appliedCommands: List<String> = emptyList(),
    val message: String? = null,
)

/**
 * Spatial hands-free voice dictation and smart punctuation/editing engine.
 *
 * Designed to complement the Air Keyboard in XREAL Aura: users can dictate
 * messages, emails, code comments, identifiers and terminal commands with
 * spoken punctuation, voice edit commands, code modes, undo/redo history and
 * a non-flickering interim hypothesis preview.
 */
class SpatialDictationEngine(
    initialMode: DictationMode = DictationMode.PROSE,
    initialText: String = "",
    private val historyLimit: Int = MAX_HISTORY_DEPTH,
) {
    companion object {
        /** Undo/redo snapshot depth. */
        const val MAX_HISTORY_DEPTH: Int = 50
    }

    private val lock = Any()
    private val _state = MutableStateFlow(DictationState())
    val state: StateFlow<DictationState> = _state.asStateFlow()

    private val effectiveHistoryLimit: Int = historyLimit.coerceIn(1, MAX_HISTORY_DEPTH)

    private var currentText: String = initialText
    private var cursorIndex: Int? = null
    private var activeMode: DictationMode = initialMode
    private var interimRaw: String = ""
    private var isAllSelected: Boolean = false
    private var lastCommandName: String? = null
    private var lastUtteranceText: String? = null
    private var revision: Long = 0L

    private val undoStack = ArrayDeque<EditorSnapshot>()
    private val redoStack = ArrayDeque<EditorSnapshot>()

    init {
        publish()
    }

    // ── Public read-only accessors ───────────────────────────────────────────

    val committedText: String get() = _state.value.committedText
    val interimText: String get() = _state.value.interimText
    val displayText: String get() = _state.value.displayText
    val mode: DictationMode get() = _state.value.mode
    val canUndo: Boolean get() = _state.value.canUndo
    val canRedo: Boolean get() = _state.value.canRedo

    // ── Mode + session control ───────────────────────────────────────────────

    /** Switches dictation mode immediately without touching committed text or history. */
    fun setMode(newMode: DictationMode): Unit = synchronized(lock) {
        if (activeMode == newMode) return
        activeMode = newMode
        lastCommandName = "mode:${newMode.name.lowercase(Locale.ROOT)}"
        publish()
    }

    /** Clears text, preview, selection, cursor and history. Keeps the active mode by default. */
    fun reset(keepMode: Boolean = true) = synchronized(lock) {
        currentText = ""
        cursorIndex = null
        interimRaw = ""
        isAllSelected = false
        undoStack.clear()
        redoStack.clear()
        if (!keepMode) activeMode = DictationMode.PROSE
        lastCommandName = "reset"
        lastUtteranceText = null
        publish()
    }

    // ── Main dictation entry point ───────────────────────────────────────────

    /**
     * Processes one finalized utterance: spoken punctuation/formatting, voice
     * editing commands, case transforms and smart code-mode transcription.
     * Any pending interim preview is cleared because finalized text supersedes it.
     */
    fun processUtterance(raw: String): DictationResult = synchronized(lock) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return result(applied = false, message = "Empty utterance")
        }
        lastUtteranceText = trimmed

        val lower = trimmed.lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
        val bare = lower.trimEnd('.', '!', '?', ',', ';', ':')
        when (bare) {
            "scratch that", "undo", "undo that" -> return doUndo()
            "redo", "redo that" -> return doRedo()
            "select all" -> return doSelectAll()
            "clear all", "clear everything", "delete everything" -> return doClearAll()
            "delete last word", "delete word" -> return doDeleteLastWord()
            "delete last sentence" -> return doDeleteLastSentence()
            "capitalize that", "capitalize last word" -> return doCapitalizeThat()
            "go to end", "move to end", "move cursor to end" -> return doGoToEnd()
        }

        REPLACE_COMMAND_REGEX.matchEntire(trimmed)?.let { match ->
            return doReplace(match.groupValues[1], match.groupValues[2])
        }
        ALL_CAPS_COMMAND_REGEX.matchEntire(trimmed)?.let { match ->
            return doAllCaps(match.groupValues[1])
        }
        INSERT_BEFORE_COMMAND_REGEX.matchEntire(trimmed)?.let { match ->
            return doPositionCursor(match.groupValues[1], after = false)
        }
        INSERT_AFTER_COMMAND_REGEX.matchEntire(trimmed)?.let { match ->
            return doPositionCursor(match.groupValues[1], after = true)
        }
        INSERT_TEXT_BEFORE_REGEX.matchEntire(trimmed)?.let { match ->
            return doInsertText(match.groupValues[1], match.groupValues[2], after = false)
        }
        INSERT_TEXT_AFTER_REGEX.matchEntire(trimmed)?.let { match ->
            return doInsertText(match.groupValues[1], match.groupValues[2], after = true)
        }

        val hadSelection = isAllSelected
        val buffer = if (hadSelection) {
            WorkingBuffer("", null, activeMode)
        } else {
            WorkingBuffer(currentText, cursorIndex, activeMode)
        }
        formatTokens(buffer, tokenize(trimmed))

        val oldText = currentText
        val oldCursor = cursorIndex
        val changed = buffer.text != oldText
        if (changed) {
            pushUndo(EditorSnapshot(oldText, oldCursor))
            currentText = buffer.text
            cursorIndex = buffer.cursor
        } else {
            cursorIndex = buffer.cursor
        }
        isAllSelected = false
        interimRaw = ""
        lastCommandName = if (buffer.commands.isEmpty()) {
            "transcribe"
        } else {
            buffer.commands.joinToString(",")
        }
        publish()
        result(
            applied = changed,
            commands = buffer.commands,
            message = if (changed) null else "No text change",
        )
    }

    /** Alias for [processUtterance]. */
    fun dictate(raw: String): DictationResult = processUtterance(raw)

    // ── Interim / partial hypothesis preview ─────────────────────────────────

    /**
     * Replaces the live interim preview without touching committed text, undo
     * history, selection or word/character counts. Identical partials are
     * ignored so UI collectors see no flicker.
     */
    fun updateInterim(raw: String): DictationState = synchronized(lock) {
        val trimmed = raw.trim()
        if (trimmed == interimRaw) return _state.value
        interimRaw = trimmed
        publish()
        _state.value
    }

    /** Alias for [updateInterim]. */
    fun setInterimHypothesis(raw: String): DictationState = updateInterim(raw)

    /** Drops only the interim preview; committed text is unaffected. */
    fun clearInterim(): DictationState = synchronized(lock) {
        if (interimRaw.isEmpty() && _state.value.interimText.isEmpty()) return _state.value
        interimRaw = ""
        publish()
        _state.value
    }

    /** Commits the current interim hypothesis through the full utterance pipeline. */
    fun commitInterim(): DictationResult = synchronized(lock) {
        val raw = interimRaw
        if (raw.isBlank()) {
            if (interimRaw.isNotEmpty()) {
                interimRaw = ""
                publish()
            }
            return result(applied = false, message = "No interim hypothesis")
        }
        processUtterance(raw)
    }

    /** Alias for [commitInterim]. */
    fun commitPartial(): DictationResult = commitInterim()

    // ── Direct editing entry points ──────────────────────────────────────────

    fun undo(): Boolean = synchronized(lock) { doUndo().applied }

    fun redo(): Boolean = synchronized(lock) { doRedo().applied }

    fun selectAll(): Boolean = synchronized(lock) { doSelectAll().applied }

    fun clearAll(): Boolean = synchronized(lock) { doClearAll().applied }

    // ── Voice edit command implementations ───────────────────────────────────

    private fun doUndo(): DictationResult {
        if (undoStack.isEmpty()) {
            lastCommandName = "undo"
            publish()
            return result(applied = false, commands = listOf("undo"), message = "Nothing to undo")
        }
        redoStack.addLast(EditorSnapshot(currentText, cursorIndex))
        val restored = undoStack.removeLast()
        currentText = restored.text
        cursorIndex = restored.cursor?.coerceIn(0, currentText.length)
        isAllSelected = false
        interimRaw = ""
        lastCommandName = "undo"
        publish()
        return result(applied = true, commands = listOf("undo"))
    }

    private fun doRedo(): DictationResult {
        if (redoStack.isEmpty()) {
            lastCommandName = "redo"
            publish()
            return result(applied = false, commands = listOf("redo"), message = "Nothing to redo")
        }
        pushUndoOnly(EditorSnapshot(currentText, cursorIndex))
        val restored = redoStack.removeLast()
        currentText = restored.text
        cursorIndex = restored.cursor?.coerceIn(0, currentText.length)
        isAllSelected = false
        interimRaw = ""
        lastCommandName = "redo"
        publish()
        return result(applied = true, commands = listOf("redo"))
    }

    private fun doSelectAll(): DictationResult {
        isAllSelected = true
        interimRaw = ""
        lastCommandName = "select_all"
        publish()
        return result(applied = true, commands = listOf("select_all"))
    }

    private fun doClearAll(): DictationResult {
        if (currentText.isEmpty() && !isAllSelected) {
            interimRaw = ""
            lastCommandName = "clear_all"
            publish()
            return result(applied = false, commands = listOf("clear_all"), message = "Already empty")
        }
        if (currentText.isNotEmpty()) {
            pushUndo(EditorSnapshot(currentText, cursorIndex))
        }
        currentText = ""
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        lastCommandName = "clear_all"
        publish()
        return result(applied = true, commands = listOf("clear_all"))
    }

    private fun doDeleteLastWord(): DictationResult {
        val oldText = currentText
        if (oldText.isEmpty()) {
            lastCommandName = "delete_last_word"
            publish()
            return result(applied = false, commands = listOf("delete_last_word"), message = "Nothing to delete")
        }
        val newText = deleteLastWordText(oldText)
        if (newText == oldText) {
            lastCommandName = "delete_last_word"
            publish()
            return result(applied = false, commands = listOf("delete_last_word"), message = "Nothing to delete")
        }
        pushUndo(EditorSnapshot(oldText, cursorIndex))
        currentText = newText
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        lastCommandName = "delete_last_word"
        publish()
        return result(applied = true, commands = listOf("delete_last_word"))
    }

    private fun doDeleteLastSentence(): DictationResult {
        val oldText = currentText
        if (oldText.isEmpty()) {
            lastCommandName = "delete_last_sentence"
            publish()
            return result(
                applied = false,
                commands = listOf("delete_last_sentence"),
                message = "Nothing to delete",
            )
        }
        val newText = deleteLastSentenceText(oldText)
        if (newText == oldText) {
            lastCommandName = "delete_last_sentence"
            publish()
            return result(
                applied = false,
                commands = listOf("delete_last_sentence"),
                message = "Nothing to delete",
            )
        }
        pushUndo(EditorSnapshot(oldText, cursorIndex))
        currentText = newText
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        lastCommandName = "delete_last_sentence"
        publish()
        return result(applied = true, commands = listOf("delete_last_sentence"))
    }

    private fun doCapitalizeThat(): DictationResult {
        val oldText = currentText
        val capitalized = capitalizeLastWordText(oldText)
        if (capitalized == null || capitalized == oldText) {
            lastCommandName = "capitalize_that"
            publish()
            return result(
                applied = false,
                commands = listOf("capitalize_that"),
                message = if (capitalized == null) "No word to capitalize" else "Already capitalized",
            )
        }
        pushUndo(EditorSnapshot(oldText, cursorIndex))
        currentText = capitalized
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        lastCommandName = "capitalize_that"
        publish()
        return result(applied = true, commands = listOf("capitalize_that"))
    }

    private fun doGoToEnd(): DictationResult {
        val changed = cursorIndex != null || isAllSelected
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        lastCommandName = "go_to_end"
        publish()
        return result(
            applied = changed,
            commands = listOf("go_to_end"),
            message = if (changed) null else "Cursor already at end",
        )
    }

    private fun doReplace(oldRaw: String, newRaw: String): DictationResult {
        val oldPhrase = oldRaw.trim()
        val newPhrase = newRaw.trim()
        lastCommandName = "replace"
        if (oldPhrase.isEmpty()) {
            publish()
            return result(applied = false, commands = listOf("replace"), message = "Empty search phrase")
        }
        val oldText = currentText
        val replaced = replaceWholePhrase(oldText, oldPhrase, newPhrase)
        if (replaced == null || replaced == oldText) {
            publish()
            return result(
                applied = false,
                commands = listOf("replace"),
                message = "No matching phrase '$oldPhrase'",
            )
        }
        pushUndo(EditorSnapshot(oldText, cursorIndex))
        currentText = replaced
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        publish()
        return result(applied = true, commands = listOf("replace"))
    }

    private fun doAllCaps(phraseRaw: String): DictationResult {
        val phrase = phraseRaw.trim()
        lastCommandName = "all_caps"
        if (phrase.isEmpty()) {
            publish()
            return result(applied = false, commands = listOf("all_caps"), message = "Missing word")
        }
        if (phrase.equals("that", ignoreCase = true)) {
            val oldText = currentText
            val upper = uppercaseLastWordText(oldText)
            if (upper == null || upper == oldText) {
                publish()
                return result(
                    applied = false,
                    commands = listOf("all_caps"),
                    message = if (upper == null) "No word to capitalize" else "Already uppercase",
                )
            }
            pushUndo(EditorSnapshot(oldText, cursorIndex))
            currentText = upper
            cursorIndex = null
            isAllSelected = false
            interimRaw = ""
            publish()
            return result(applied = true, commands = listOf("all_caps"))
        }

        val oldText = currentText
        val regex = phraseRegex(phrase)
        val updated: String = if (regex.containsMatchIn(oldText)) {
            val upper = phrase.uppercase(Locale.ROOT)
            regex.replace(oldText) { upper }
        } else {
            val buffer = WorkingBuffer(oldText, cursorIndex, activeMode)
            for (token in tokenize(phrase)) {
                buffer.appendUppercaseWord(token)
            }
            buffer.text
        }
        if (updated == oldText) {
            publish()
            return result(applied = false, commands = listOf("all_caps"), message = "Already uppercase")
        }
        pushUndo(EditorSnapshot(oldText, cursorIndex))
        currentText = updated
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        publish()
        return result(applied = true, commands = listOf("all_caps"))
    }

    private fun doPositionCursor(anchorRaw: String, after: Boolean): DictationResult {
        val anchor = anchorRaw.trim()
        val commandName = if (after) "insert_after" else "insert_before"
        lastCommandName = commandName
        if (anchor.isEmpty()) {
            publish()
            return result(applied = false, commands = listOf(commandName), message = "Missing anchor word")
        }
        val match = findLastPhraseMatch(currentText, anchor)
        if (match == null) {
            publish()
            return result(
                applied = false,
                commands = listOf(commandName),
                message = "Could not find '$anchor'",
            )
        }
        val targetIndex = if (after) match.range.last + 1 else match.range.first
        cursorIndex = if (targetIndex >= currentText.length) null else targetIndex
        isAllSelected = false
        interimRaw = ""
        publish()
        return result(applied = true, commands = listOf(commandName))
    }

    private fun doInsertText(textToInsertRaw: String, anchorRaw: String, after: Boolean): DictationResult {
        val commandName = if (after) "insert_after" else "insert_before"
        lastCommandName = commandName
        val anchor = anchorRaw.trim()
        val toInsert = textToInsertRaw.trim()
        if (anchor.isEmpty() || toInsert.isEmpty()) {
            publish()
            return result(applied = false, commands = listOf(commandName), message = "Missing text or anchor")
        }
        val match = findLastPhraseMatch(currentText, anchor)
        if (match == null) {
            publish()
            return result(
                applied = false,
                commands = listOf(commandName),
                message = "Could not find '$anchor'",
            )
        }
        val targetIndex = if (after) match.range.last + 1 else match.range.first
        val tempCursor = if (targetIndex >= currentText.length) null else targetIndex
        val buffer = WorkingBuffer(currentText, tempCursor, activeMode)
        formatTokens(buffer, tokenize(toInsert))
        if (buffer.text == currentText) {
            publish()
            return result(applied = false, commands = listOf(commandName), message = "No text change")
        }
        val oldText = currentText
        pushUndo(EditorSnapshot(oldText, cursorIndex))
        currentText = buffer.text
        cursorIndex = null
        isAllSelected = false
        interimRaw = ""
        publish()
        return result(applied = true, commands = listOf(commandName))
    }

    // ── History + state publication ──────────────────────────────────────────

    private fun pushUndo(snapshot: EditorSnapshot) {
        pushUndoOnly(snapshot)
        redoStack.clear()
    }

    private fun pushUndoOnly(snapshot: EditorSnapshot) {
        if (undoStack.size >= effectiveHistoryLimit) {
            undoStack.removeFirst()
        }
        undoStack.addLast(snapshot)
    }

    private fun result(
        applied: Boolean,
        commands: List<String> = emptyList(),
        message: String? = null,
    ): DictationResult {
        val snapshot = _state.value
        return DictationResult(
            applied = applied,
            committedText = snapshot.committedText,
            interimText = snapshot.interimText,
            wordCount = snapshot.wordCount,
            characterCount = snapshot.characterCount,
            appliedCommands = commands,
            message = message,
        )
    }

    private fun publish() {
        revision += 1L
        var previewFull = currentText
        var formattedInterim = ""
        if (interimRaw.isNotEmpty()) {
            val previewBuffer = WorkingBuffer(currentText, cursorIndex, activeMode)
            formatTokens(previewBuffer, tokenize(interimRaw))
            previewFull = previewBuffer.text
            formattedInterim = if (previewFull.startsWith(currentText)) {
                previewFull.substring(currentText.length).trimStart(' ')
            } else {
                val standalone = WorkingBuffer("", null, activeMode)
                formatTokens(standalone, tokenize(interimRaw))
                standalone.text
            }
        }
        _state.value = DictationState(
            committedText = currentText,
            interimText = formattedInterim,
            displayText = previewFull,
            mode = activeMode,
            wordCount = countWords(currentText),
            characterCount = currentText.length,
            canUndo = undoStack.isNotEmpty(),
            canRedo = redoStack.isNotEmpty(),
            undoDepth = undoStack.size,
            redoDepth = redoStack.size,
            isAllSelected = isAllSelected,
            insertCursorIndex = cursorIndex,
            lastCommand = lastCommandName,
            lastUtterance = lastUtteranceText,
            revision = revision,
        )
    }
}

// ── Internal editor model ────────────────────────────────────────────────────

private data class EditorSnapshot(
    val text: String,
    val cursor: Int?,
)

private enum class PunctStyle {
    ATTACH,
    JOIN,
    DASH,
    OPEN_QUOTE,
    CLOSE_QUOTE,
    NEW_LINE,
    NEW_PARAGRAPH,
    OPEN_GROUP,
    CLOSE_GROUP,
}

private enum class CaseTransform {
    CAMEL,
    SNAKE,
    PASCAL,
    KEBAB,
    SCREAMING_SNAKE,
}

private sealed interface SpokenSpec

private data class CaseSpec(val transform: CaseTransform) : SpokenSpec

private object AllCapsSpec : SpokenSpec

private data class SymbolSpec(
    val symbol: String,
    val style: PunctStyle,
    val codeOnly: Boolean = false,
) : SpokenSpec

private data class PhraseEntry(
    val words: List<String>,
    val spec: SpokenSpec,
)

private data class PhraseMatch(
    val spec: SpokenSpec,
    val tokenCount: Int,
)

private class WorkingBuffer(
    initialText: String,
    initialCursor: Int?,
    val mode: DictationMode,
) {
    var text: String = initialText
    var cursor: Int? = initialCursor
    val commands: MutableList<String> = mutableListOf()

    fun appendWord(raw: String) {
        when (mode) {
            DictationMode.PROSE -> appendWith { existing -> appendProseWordText(existing, raw) }
            DictationMode.CODE_CAMEL -> appendCamel(raw)
            DictationMode.CODE_SNAKE -> appendSnake(raw)
            DictationMode.TERMINAL -> appendWith { existing -> existing + terminalSeparator(existing) + raw }
        }
    }

    fun appendUppercaseWord(raw: String) {
        val upper = raw.uppercase(Locale.ROOT)
        when (mode) {
            DictationMode.PROSE -> appendWith { existing ->
                appendProseWordText(existing, upper, autoCap = false)
            }
            DictationMode.CODE_CAMEL, DictationMode.CODE_SNAKE -> appendIdentifier(upper)
            DictationMode.TERMINAL -> appendWith { existing -> existing + terminalSeparator(existing) + upper }
        }
    }

    fun appendIdentifier(identifier: String) {
        if (identifier.isEmpty()) return
        when (mode) {
            DictationMode.PROSE -> appendWith { existing ->
                existing + proseSeparator(existing) + identifier
            }
            DictationMode.CODE_CAMEL -> appendWith { existing ->
                if (existing.isNotEmpty() && isIdentifierChar(existing.last())) {
                    existing + capitalizeFirstLetter(identifier)
                } else {
                    existing + identifier
                }
            }
            DictationMode.CODE_SNAKE -> appendWith { existing ->
                if (existing.isNotEmpty() && isIdentifierChar(existing.last())) {
                    existing + "_" + identifier
                } else {
                    existing + identifier
                }
            }
            DictationMode.TERMINAL -> appendWith { existing ->
                existing + terminalSeparator(existing) + identifier
            }
        }
    }

    fun appendSymbol(spec: SymbolSpec) {
        when (mode) {
            DictationMode.PROSE -> appendWith { existing -> proseAppendSymbolText(existing, spec) }
            DictationMode.CODE_CAMEL, DictationMode.CODE_SNAKE -> appendWith { existing ->
                codeAppendSymbolText(existing, spec)
            }
            DictationMode.TERMINAL -> appendWith { existing -> terminalAppendSymbolText(existing, spec) }
        }
    }

    private fun appendCamel(raw: String) {
        val parts = splitIdentifierParts(raw)
        if (parts.isEmpty()) return
        appendWith { existing ->
            val continuing = existing.isNotEmpty() && isIdentifierChar(existing.last())
            buildString {
                append(existing)
                if (continuing) {
                    for (part in parts) {
                        append(capitalizeFirstLetter(part.lowercase(Locale.ROOT)))
                    }
                } else {
                    append(parts.first().lowercase(Locale.ROOT))
                    for (part in parts.drop(1)) {
                        append(capitalizeFirstLetter(part.lowercase(Locale.ROOT)))
                    }
                }
            }
        }
    }

    private fun appendSnake(raw: String) {
        val parts = splitIdentifierParts(raw)
        if (parts.isEmpty()) return
        appendWith { existing ->
            val joined = parts.joinToString("_") { it.lowercase(Locale.ROOT) }
            if (existing.isNotEmpty() && isIdentifierChar(existing.last())) {
                existing + "_" + joined
            } else {
                existing + joined
            }
        }
    }

    private fun appendWith(transform: (String) -> String) {
        val c = cursor
        if (c != null && c >= 0 && c < text.length) {
            val before = text.substring(0, c)
            val after = text.substring(c)
            val newBefore = transform(before)
            val separator = insertionSeparator(newBefore, after, mode)
            text = newBefore + separator + after
            cursor = newBefore.length
        } else {
            text = transform(text)
            cursor = null
        }
    }
}

// ── Spoken phrase table ──────────────────────────────────────────────────────

private val WHITESPACE_REGEX = Regex("\\s+")
private val TOKEN_SPLIT_REGEX = Regex("\\s+")
private val SENTENCE_BOUNDARY_REGEX = Regex("[.!?…]+[\"'\\)\\]]*")
private val LETTER_WORD_REGEX = Regex("[A-Za-z]+(?:['’][A-Za-z]+)?")

private val REPLACE_COMMAND_REGEX = Regex(
    "^replace\\s+(.+?)\\s+with\\s+(.+)$",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val ALL_CAPS_COMMAND_REGEX = Regex("^all\\s+caps\\s+(.+)$", RegexOption.IGNORE_CASE)
private val INSERT_BEFORE_COMMAND_REGEX = Regex("^insert\\s+before\\s+(.+)$", RegexOption.IGNORE_CASE)
private val INSERT_AFTER_COMMAND_REGEX = Regex("^insert\\s+after\\s+(.+)$", RegexOption.IGNORE_CASE)
private val INSERT_TEXT_BEFORE_REGEX = Regex(
    "^insert\\s+(.+?)\\s+before\\s+(.+)$",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val INSERT_TEXT_AFTER_REGEX = Regex(
    "^insert\\s+(.+?)\\s+after\\s+(.+)$",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private val TERMINAL_SPACED_OPERATORS: Set<String> = setOf("->", "=>", "|", "=", "+", "&")

private val PHRASE_TABLE: List<PhraseEntry> = buildPhraseTable()

private fun buildPhraseTable(): List<PhraseEntry> {
    val entries = mutableListOf<Pair<String, SpokenSpec>>()
    fun add(phrases: List<String>, spec: SpokenSpec) {
        for (phrase in phrases) entries += phrase to spec
    }

    // Core spoken punctuation and formatting available in every mode.
    add(listOf("period", "full stop"), SymbolSpec(".", PunctStyle.ATTACH))
    add(listOf("comma"), SymbolSpec(",", PunctStyle.ATTACH))
    add(listOf("question mark"), SymbolSpec("?", PunctStyle.ATTACH))
    add(listOf("exclamation point", "exclamation mark"), SymbolSpec("!", PunctStyle.ATTACH))
    add(listOf("colon"), SymbolSpec(":", PunctStyle.ATTACH))
    add(listOf("semicolon"), SymbolSpec(";", PunctStyle.ATTACH))
    add(listOf("ellipsis"), SymbolSpec("…", PunctStyle.ATTACH))
    add(listOf("dash", "em dash"), SymbolSpec("—", PunctStyle.DASH))
    add(listOf("hyphen"), SymbolSpec("-", PunctStyle.JOIN))
    add(listOf("apostrophe"), SymbolSpec("'", PunctStyle.JOIN))
    add(listOf("open quote", "begin quote"), SymbolSpec("\"", PunctStyle.OPEN_QUOTE))
    add(listOf("close quote", "end quote"), SymbolSpec("\"", PunctStyle.CLOSE_QUOTE))
    add(listOf("new line", "newline"), SymbolSpec("\n", PunctStyle.NEW_LINE))
    add(listOf("new paragraph"), SymbolSpec("\n\n", PunctStyle.NEW_PARAGRAPH))
    add(
        listOf("open paren", "open parenthesis", "left paren", "left parenthesis"),
        SymbolSpec("(", PunctStyle.OPEN_GROUP),
    )
    add(
        listOf("close paren", "close parenthesis", "right paren", "right parenthesis"),
        SymbolSpec(")", PunctStyle.CLOSE_GROUP),
    )
    add(listOf("open bracket", "left bracket"), SymbolSpec("[", PunctStyle.OPEN_GROUP))
    add(listOf("close bracket", "right bracket"), SymbolSpec("]", PunctStyle.CLOSE_GROUP))
    add(
        listOf("open brace", "open curly", "left brace", "left curly"),
        SymbolSpec("{", PunctStyle.OPEN_GROUP),
    )
    add(
        listOf("close brace", "close curly", "right brace", "right curly"),
        SymbolSpec("}", PunctStyle.CLOSE_GROUP),
    )

    // Tech/code-only symbols: in PROSE these remain ordinary spoken words.
    add(
        listOf("open angle bracket", "less than"),
        SymbolSpec("<", PunctStyle.OPEN_GROUP, codeOnly = true),
    )
    add(
        listOf("close angle bracket", "greater than"),
        SymbolSpec(">", PunctStyle.CLOSE_GROUP, codeOnly = true),
    )
    add(listOf("arrow"), SymbolSpec("->", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("fat arrow"), SymbolSpec("=>", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("equals", "equal sign"), SymbolSpec("=", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("plus"), SymbolSpec("+", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("minus"), SymbolSpec("-", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("asterisk", "star"), SymbolSpec("*", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("ampersand"), SymbolSpec("&", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("pipe"), SymbolSpec("|", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("backslash"), SymbolSpec("\\", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("slash"), SymbolSpec("/", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("underscore"), SymbolSpec("_", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("dot"), SymbolSpec(".", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("tab"), SymbolSpec("\t", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("space bar", "space character"), SymbolSpec(" ", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("hash", "pound sign"), SymbolSpec("#", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("at sign"), SymbolSpec("@", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("dollar sign"), SymbolSpec("$", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("percent", "percent sign"), SymbolSpec("%", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("caret"), SymbolSpec("^", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("tilde"), SymbolSpec("~", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("backtick"), SymbolSpec("`", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("bang"), SymbolSpec("!", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("single quote"), SymbolSpec("'", PunctStyle.ATTACH, codeOnly = true))
    add(listOf("double quote"), SymbolSpec("\"", PunctStyle.ATTACH, codeOnly = true))

    // Case / identifier transforms.
    add(listOf("camel case", "camelcase"), CaseSpec(CaseTransform.CAMEL))
    add(listOf("snake case", "snakecase"), CaseSpec(CaseTransform.SNAKE))
    add(listOf("pascal case", "pascalcase"), CaseSpec(CaseTransform.PASCAL))
    add(listOf("kebab case", "kebabcase", "dash case"), CaseSpec(CaseTransform.KEBAB))
    add(
        listOf("screaming snake case", "constant case"),
        CaseSpec(CaseTransform.SCREAMING_SNAKE),
    )
    add(listOf("all caps"), AllCapsSpec)

    return entries
        .map { (phrase, spec) -> PhraseEntry(phrase.split(' '), spec) }
        .sortedWith(
            compareByDescending<PhraseEntry> { it.words.size }
                .thenBy { it.words.joinToString(" ") },
        )
}

// ── Tokenizer / formatter ────────────────────────────────────────────────────

private fun tokenize(raw: String): List<String> =
    raw.trim().split(TOKEN_SPLIT_REGEX).filter { it.isNotEmpty() }

private fun normalizeMatchToken(token: String): String =
    token.lowercase(Locale.ROOT).trim { !it.isLetterOrDigit() }

private fun matchSpokenSpec(tokens: List<String>, index: Int): PhraseMatch? {
    for (entry in PHRASE_TABLE) {
        val count = entry.words.size
        if (index + count > tokens.size) continue
        var matched = true
        for (offset in 0 until count) {
            if (normalizeMatchToken(tokens[index + offset]) != entry.words[offset]) {
                matched = false
                break
            }
        }
        if (matched) return PhraseMatch(entry.spec, count)
    }
    return null
}

private fun formatTokens(buffer: WorkingBuffer, tokens: List<String>) {
    var index = 0
    while (index < tokens.size) {
        val match = matchSpokenSpec(tokens, index)
        if (match != null) {
            when (val spec = match.spec) {
                is CaseSpec -> {
                    var next = index + match.tokenCount
                    val collected = mutableListOf<String>()
                    while (next < tokens.size) {
                        if (matchSpokenSpec(tokens, next) != null) break
                        collected += tokens[next]
                        next++
                    }
                    val identifier = applyCaseTransform(spec.transform, collected)
                    if (identifier.isNotEmpty()) {
                        buffer.appendIdentifier(identifier)
                        buffer.commands += "case:${spec.transform.name.lowercase(Locale.ROOT)}"
                    }
                    index = next
                    continue
                }
                AllCapsSpec -> {
                    val next = index + match.tokenCount
                    if (next < tokens.size) {
                        buffer.appendUppercaseWord(tokens[next])
                        buffer.commands += "all_caps"
                        index = next + 1
                    } else {
                        index = next
                    }
                    continue
                }
                is SymbolSpec -> {
                    if (!spec.codeOnly || buffer.mode != DictationMode.PROSE) {
                        buffer.appendSymbol(spec)
                        buffer.commands += "symbol:${spec.style.name.lowercase(Locale.ROOT)}"
                    } else {
                        for (offset in 0 until match.tokenCount) {
                            buffer.appendWord(tokens[index + offset])
                        }
                    }
                    index += match.tokenCount
                    continue
                }
            }
        }
        buffer.appendWord(tokens[index])
        index++
    }
}

private fun applyCaseTransform(transform: CaseTransform, words: List<String>): String {
    val parts = words
        .flatMap { splitIdentifierParts(it) }
        .map { it.lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
    if (parts.isEmpty()) return ""
    return when (transform) {
        CaseTransform.CAMEL -> parts.first() + parts.drop(1).joinToString("") { capitalizeFirstLetter(it) }
        CaseTransform.SNAKE -> parts.joinToString("_")
        CaseTransform.PASCAL -> parts.joinToString("") { capitalizeFirstLetter(it) }
        CaseTransform.KEBAB -> parts.joinToString("-")
        CaseTransform.SCREAMING_SNAKE -> parts.joinToString("_").uppercase(Locale.ROOT)
    }
}

// ── Text formatting helpers ──────────────────────────────────────────────────

private fun appendProseWordText(
    existing: String,
    word: String,
    autoCap: Boolean = true,
): String {
    val shouldCap = autoCap && computeCapNext(existing)
    val rendered = if (shouldCap) capitalizeFirstLetter(word) else word
    return existing + proseSeparator(existing) + rendered
}

private fun capitalizeFirstLetter(value: String): String {
    if (value.isEmpty()) return value
    val index = value.indexOfFirst { it.isLetter() }
    if (index < 0) return value
    return value.substring(0, index) + value[index].uppercaseChar() + value.substring(index + 1)
}

private fun computeCapNext(text: String): Boolean {
    var index = text.length - 1
    while (index >= 0) {
        val ch = text[index]
        when {
            ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' -> {
                if (ch == '\n' || ch == '\r') return true
                index--
            }
            ch == '"' || ch == '\'' || ch == ')' || ch == ']' || ch == '}' ||
                ch == '(' || ch == '[' || ch == '{' -> index--
            else -> return ch == '.' || ch == '!' || ch == '?' || ch == '…'
        }
    }
    return true
}

private fun quotesOpen(text: String): Boolean {
    var count = 0
    for (ch in text) if (ch == '"') count++
    return count % 2 == 1
}

private fun proseSeparator(existing: String): String {
    if (existing.isEmpty()) return ""
    val last = existing.last()
    if (last.isWhitespace()) return ""
    if (last == '(' || last == '[' || last == '{') return ""
    if (last == '"' && quotesOpen(existing)) return ""
    if (last == '-' || last == '\'') return ""
    return " "
}

private fun terminalSeparator(existing: String): String {
    if (existing.isEmpty()) return ""
    val last = existing.last()
    if (last.isWhitespace()) return ""
    if (last == '(' || last == '[' || last == '{') return ""
    if (last == '"' && quotesOpen(existing)) return ""
    return " "
}

private fun insertionSeparator(before: String, after: String, mode: DictationMode): String {
    if (before.isEmpty() || after.isEmpty()) return ""
    val last = before.last()
    val first = after.first()
    if (first.isWhitespace() || last.isWhitespace()) return ""
    if (first in ".,;:?!)]}…") return ""
    if (last == '(' || last == '[' || last == '{') return ""
    if (last == '"' && quotesOpen(before)) return ""
    return if (mode == DictationMode.PROSE || mode == DictationMode.TERMINAL) " " else ""
}

private fun proseAppendSymbolText(existing: String, spec: SymbolSpec): String = when (spec.style) {
    PunctStyle.ATTACH, PunctStyle.JOIN -> existing.trimEnd(' ', '\t') + spec.symbol
    PunctStyle.DASH -> {
        val base = existing.trimEnd(' ', '\t')
        when {
            base.isEmpty() -> "—"
            base.last() == '\n' -> base + "—"
            else -> base + " —"
        }
    }
    PunctStyle.OPEN_QUOTE -> {
        val base = existing.trimEnd(' ', '\t')
        val separator = if (
            base.isNotEmpty() &&
            !base.last().isWhitespace() &&
            base.last() !in "([{"
        ) {
            " "
        } else {
            ""
        }
        base + separator + "\""
    }
    PunctStyle.CLOSE_QUOTE -> existing.trimEnd(' ', '\t') + "\""
    PunctStyle.OPEN_GROUP -> {
        val base = existing.trimEnd(' ', '\t')
        val separator = when {
            base.isEmpty() -> ""
            base.last().isWhitespace() -> ""
            base.last() == '(' || base.last() == '[' || base.last() == '{' -> ""
            base.last() == '"' && quotesOpen(base) -> ""
            else -> " "
        }
        base + separator + spec.symbol
    }
    PunctStyle.CLOSE_GROUP -> existing.trimEnd(' ', '\t') + spec.symbol
    PunctStyle.NEW_LINE -> existing.trimEnd(' ', '\t') + "\n"
    PunctStyle.NEW_PARAGRAPH -> {
        val base = existing.trimEnd(' ', '\t', '\n')
        if (base.isEmpty()) "\n\n" else base + "\n\n"
    }
}

private fun codeAppendSymbolText(existing: String, spec: SymbolSpec): String = when (spec.style) {
    PunctStyle.DASH -> existing.trimEnd(' ', '\t') + "-"
    PunctStyle.OPEN_QUOTE -> existing + "\""
    PunctStyle.CLOSE_QUOTE -> existing.trimEnd(' ', '\t') + "\""
    PunctStyle.OPEN_GROUP, PunctStyle.CLOSE_GROUP, PunctStyle.ATTACH, PunctStyle.JOIN -> existing + spec.symbol
    PunctStyle.NEW_LINE -> existing.trimEnd(' ', '\t') + "\n"
    PunctStyle.NEW_PARAGRAPH -> {
        val base = existing.trimEnd(' ', '\t', '\n')
        if (base.isEmpty()) "\n\n" else base + "\n\n"
    }
}

private fun terminalAppendSymbolText(existing: String, spec: SymbolSpec): String = when (spec.style) {
    PunctStyle.DASH -> {
        val base = existing.trimEnd(' ', '\t')
        if (base.isEmpty()) "-" else base + " -"
    }
    PunctStyle.OPEN_QUOTE -> {
        val base = existing.trimEnd(' ', '\t')
        val separator = if (
            base.isNotEmpty() &&
            !base.last().isWhitespace() &&
            base.last() !in "([{"
        ) {
            " "
        } else {
            ""
        }
        base + separator + "\""
    }
    PunctStyle.CLOSE_QUOTE -> existing.trimEnd(' ', '\t') + "\""
    PunctStyle.OPEN_GROUP -> {
        val base = existing.trimEnd(' ', '\t')
        val separator = if (
            base.isNotEmpty() &&
            !base.last().isWhitespace() &&
            base.last() !in "([{"
        ) {
            " "
        } else {
            ""
        }
        base + separator + spec.symbol
    }
    PunctStyle.CLOSE_GROUP -> existing.trimEnd(' ', '\t') + spec.symbol
    PunctStyle.JOIN -> existing.trimEnd(' ', '\t') + spec.symbol
    PunctStyle.ATTACH -> {
        val base = existing.trimEnd(' ', '\t')
        if (spec.symbol in TERMINAL_SPACED_OPERATORS) {
            if (base.isEmpty()) spec.symbol else base + " " + spec.symbol
        } else {
            base + spec.symbol
        }
    }
    PunctStyle.NEW_LINE -> existing.trimEnd(' ', '\t') + "\n"
    PunctStyle.NEW_PARAGRAPH -> {
        val base = existing.trimEnd(' ', '\t', '\n')
        if (base.isEmpty()) "\n\n" else base + "\n\n"
    }
}

// ── Editing / utility helpers ────────────────────────────────────────────────

private fun isIdentifierChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_' || ch == '$'

private fun splitIdentifierParts(raw: String): List<String> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    for (ch in raw) {
        if (ch.isLetterOrDigit()) {
            current.append(ch)
        } else if (current.isNotEmpty()) {
            parts.add(current.toString())
            current.clear()
        }
    }
    if (current.isNotEmpty()) parts.add(current.toString())
    return parts
}

private fun countWords(text: String): Int {
    if (text.isBlank()) return 0
    return text.trim()
        .split(TOKEN_SPLIT_REGEX)
        .count { token -> token.any { it.isLetterOrDigit() } }
}

private fun deleteLastWordText(text: String): String {
    val trimmed = text.trimEnd()
    if (trimmed.isEmpty()) return ""
    val lastWhitespace = trimmed.indexOfLast { it.isWhitespace() }
    val start = lastWhitespace + 1
    if (start >= trimmed.length) return trimmed
    return trimmed.substring(0, start).trimEnd()
}

private fun deleteLastSentenceText(text: String): String {
    val trimmed = text.trimEnd()
    if (trimmed.isEmpty()) return ""
    val boundaries = SENTENCE_BOUNDARY_REGEX.findAll(trimmed).map { it.range.last + 1 }.toList()
    if (boundaries.isEmpty()) return ""
    val lastEnd = boundaries.last()
    return if (lastEnd >= trimmed.length) {
        val previousEnd = boundaries.getOrNull(boundaries.size - 2) ?: 0
        trimmed.substring(0, previousEnd).trimEnd()
    } else {
        trimmed.substring(0, lastEnd).trimEnd()
    }
}

private fun capitalizeLastWordText(text: String): String? {
    val match = LETTER_WORD_REGEX.findAll(text).lastOrNull() ?: return null
    val capitalized = capitalizeFirstLetter(match.value)
    if (capitalized == match.value) return text
    return text.substring(0, match.range.first) + capitalized + text.substring(match.range.last + 1)
}

private fun uppercaseLastWordText(text: String): String? {
    val match = LETTER_WORD_REGEX.findAll(text).lastOrNull() ?: return null
    val upper = match.value.uppercase(Locale.ROOT)
    if (upper == match.value) return text
    return text.substring(0, match.range.first) + upper + text.substring(match.range.last + 1)
}

private fun phraseRegex(phrase: String): Regex {
    val startsWord = phrase.firstOrNull()?.isLetterOrDigit() == true
    val endsWord = phrase.lastOrNull()?.isLetterOrDigit() == true
    val prefix = if (startsWord) "(?<![A-Za-z0-9_])" else ""
    val suffix = if (endsWord) "(?![A-Za-z0-9_])" else ""
    return Regex(prefix + Regex.escape(phrase) + suffix, RegexOption.IGNORE_CASE)
}

private fun replaceWholePhrase(text: String, target: String, replacement: String): String? {
    if (target.isEmpty()) return null
    val regex = phraseRegex(target)
    if (!regex.containsMatchIn(text)) return null
    return regex.replace(text) { replacement }
}

private fun findLastPhraseMatch(text: String, phrase: String): MatchResult? {
    if (text.isEmpty() || phrase.isEmpty()) return null
    return phraseRegex(phrase).findAll(text).lastOrNull()
}
