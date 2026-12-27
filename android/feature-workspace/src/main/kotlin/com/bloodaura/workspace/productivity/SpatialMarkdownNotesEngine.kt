package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil

/**
 * One floating Markdown note card pinned to the user's spatial workspace wall.
 *
 * [linkedNoteIds] is maintained by [SpatialMarkdownNotesEngine] and holds the
 * sorted, de-duplicated ids of vault notes targeted by `[[wikilinks]]` inside
 * [markdown]. Self-links and links to non-existent notes are not stored here;
 * they resolve automatically as soon as a matching note exists.
 *
 * [tags] are stored normalized (lowercase, no leading `#`, de-duplicated).
 */
@Serializable
data class SpatialNoteCard(
    val id: String,
    val title: String,
    val markdown: String = "",
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val updatedAtMs: Long = 0L,
    val linkedNoteIds: List<String> = emptyList(),
) {
    val hasChecklist: Boolean
        get() = SpatialMarkdownParser.parse(markdown).tasks.isNotEmpty()
}

/** One parsed Markdown block produced by [SpatialMarkdownParser]. */
sealed interface SpatialNoteBlock {
    /** Zero-based line index in the normalized Markdown source. */
    val lineIndex: Int

    data class Heading(
        val level: Int,
        val text: String,
        override val lineIndex: Int,
    ) : SpatialNoteBlock

    data class TaskItem(
        val text: String,
        val checked: Boolean,
        override val lineIndex: Int,
    ) : SpatialNoteBlock

    data class BulletItem(
        val text: String,
        override val lineIndex: Int,
    ) : SpatialNoteBlock

    data class CodeFence(
        val language: String,
        val code: String,
        override val lineIndex: Int,
        val endLineIndex: Int,
    ) : SpatialNoteBlock

    data class Paragraph(
        val text: String,
        override val lineIndex: Int,
    ) : SpatialNoteBlock
}

/** Full pure-Kotlin parse result of a Markdown note body. */
data class ParsedSpatialNote(
    val blocks: List<SpatialNoteBlock> = emptyList(),
    val headings: List<SpatialNoteBlock.Heading> = emptyList(),
    val tasks: List<SpatialNoteBlock.TaskItem> = emptyList(),
    val codeBlocks: List<SpatialNoteBlock.CodeFence> = emptyList(),
    val bullets: List<SpatialNoteBlock.BulletItem> = emptyList(),
    val paragraphs: List<SpatialNoteBlock.Paragraph> = emptyList(),
    val wikilinks: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val wordCount: Int = 0,
    val readingTimeMinutes: Int = 0,
    val readingTimeSeconds: Int = 0,
) {
    val taskCount: Int get() = tasks.size
    val completedTaskCount: Int get() = tasks.count { it.checked }
    val openTaskCount: Int get() = tasks.count { !it.checked }
    val checklistProgress: Float
        get() = if (tasks.isEmpty()) 0f else completedTaskCount.toFloat() / tasks.size
}

/** One full-text / tag search result with relevance scoring. */
data class NoteSearchHit(
    val note: SpatialNoteCard,
    val score: Int = 0,
    val matchedInTitle: Boolean = false,
    val matchedInBody: Boolean = false,
    val matchedTags: List<String> = emptyList(),
)

/** Immutable snapshot exposed by [SpatialMarkdownNotesEngine.state]. */
data class SpatialNotesVaultState(
    val cards: List<SpatialNoteCard> = emptyList(),
    val backlinkIndex: Map<String, List<String>> = emptyMap(),
) {
    val noteCount: Int get() = cards.size
    val pinnedCount: Int get() = cards.count { it.pinned }
    val pinnedNotes: List<SpatialNoteCard> get() = cards.filter { it.pinned }

    /** All distinct tags across the vault, sorted alphabetically. */
    val allTags: List<String>
        get() = cards.flatMap { it.tags }.distinct().sorted()

    val totalWordCount: Int
        get() = cards.sumOf { SpatialMarkdownParser.countWords(it.markdown) }

    fun note(noteId: String): SpatialNoteCard? = cards.firstOrNull { it.id == noteId }
}

/** JSON vault backup envelope produced by [SpatialMarkdownNotesEngine.exportVaultJson]. */
@Serializable
data class NotesVaultBackup(
    val schemaVersion: Int = SpatialMarkdownNotesEngine.BACKUP_SCHEMA_VERSION,
    val exportedAtMs: Long = 0L,
    val notes: List<SpatialNoteCard> = emptyList(),
)

/** Outcome of restoring a JSON vault backup. */
sealed interface NotesVaultImportResult {
    data class Success(
        val importedCount: Int,
        val replacedExisting: Boolean,
        val totalNotes: Int,
        val skippedCount: Int = 0,
    ) : NotesVaultImportResult

    data class Failure(val error: String) : NotesVaultImportResult
}

/**
 * Pure Markdown parser tailored to spatial note cards.
 *
 * Supported syntax:
 *  - ATX headings `#` through `###` (levels 1..3)
 *  - task checklists `- [ ]` / `- [x]` (also `*` and `+` markers, uppercase `X`)
 *  - bullet lists `-` / `*` / `+`
 *  - fenced code blocks (` ``` ` or `~~~`), preserving language and body
 *  - paragraphs (consecutive prose lines merged with a single space)
 *  - inline `[[wikilink]]` extraction (aliases `|` and heading anchors `#`
 *    are stripped; fenced code and inline code are ignored)
 *  - inline `#hashtag` extraction (fenced and inline code ignored)
 *  - word count over prose (fenced code blocks are excluded) and reading time
 *    at [SpatialMarkdownNotesEngine.WORDS_PER_MINUTE] words per minute
 */
object SpatialMarkdownParser {

    private val HEADING_REGEX = Regex("""^[ \t]{0,3}(#{1,3})[ \t]+(.*?)(?:[ \t]+#+)?[ \t]*$""")
    private val TASK_REGEX = Regex("""^[ \t]*[-*+][ \t]+\[([ xX])\](?:[ \t]+(.*))?$""")
    private val BULLET_REGEX = Regex("""^[ \t]*[-*+][ \t]+(.*)$""")
    private val FENCE_OPEN_REGEX = Regex("""^[ \t]*(`{3,}|~{3,})[ \t]*([^\s`]*)""")
    private val INLINE_CODE_REGEX = Regex("`+[^`]*`+")
    private val WIKILINK_REGEX = Regex("""\[\[([^\[\]\n]+)]]""")
    private val TAG_REGEX = Regex("""(?<![\p{L}\p{N}_])#([\p{L}_][\p{L}\p{N}_/-]*)""")
    private val WORD_REGEX = Regex("""[\p{L}\p{N}]+(?:['’][\p{L}\p{N}]+)*""")
    private val SLUG_REGEX = Regex("""[^\p{L}\p{N}]+""")

    private data class FenceSpec(val char: Char, val length: Int, val language: String)

    /** Normalizes CRLF / CR line endings to LF so line indexes are stable. */
    fun normalizeMarkdown(markdown: String): String =
        markdown.replace("\r\n", "\n").replace('\r', '\n')

    /** Normalizes a single tag: trimmed, lowercase, no leading `#`. */
    fun normalizeTag(raw: String): String =
        raw.trim().trimStart('#').trim().lowercase(Locale.ROOT)

    /** Normalizes a tag list preserving first-seen order and dropping blanks. */
    fun normalizeTags(tags: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (tag in tags) {
            val normalized = normalizeTag(tag)
            if (normalized.isNotEmpty()) out.add(normalized)
        }
        return out.toList()
    }

    /** Parses [markdown] into structured blocks plus derived metadata. */
    fun parse(markdown: String): ParsedSpatialNote {
        val normalized = normalizeMarkdown(markdown)
        val blocks = parseBlocks(normalized)
        val words = countWords(normalized)
        return ParsedSpatialNote(
            blocks = blocks,
            headings = blocks.filterIsInstance<SpatialNoteBlock.Heading>(),
            tasks = blocks.filterIsInstance<SpatialNoteBlock.TaskItem>(),
            codeBlocks = blocks.filterIsInstance<SpatialNoteBlock.CodeFence>(),
            bullets = blocks.filterIsInstance<SpatialNoteBlock.BulletItem>(),
            paragraphs = blocks.filterIsInstance<SpatialNoteBlock.Paragraph>(),
            wikilinks = extractWikilinks(normalized),
            tags = extractTags(normalized),
            wordCount = words,
            readingTimeMinutes = readingTimeMinutes(words),
            readingTimeSeconds = readingTimeSeconds(words),
        )
    }

    /** Parses Markdown into an ordered list of [SpatialNoteBlock]s. */
    fun parseBlocks(markdown: String): List<SpatialNoteBlock> {
        val lines = normalizeMarkdown(markdown).split('\n')
        val blocks = ArrayList<SpatialNoteBlock>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                i++
                continue
            }

            val fence = fenceOpenOf(line)
            if (fence != null) {
                val start = i
                val codeLines = ArrayList<String>()
                var end = lines.lastIndex.coerceAtLeast(start)
                var closed = false
                i++
                while (i < lines.size) {
                    if (isClosingFence(lines[i], fence)) {
                        end = i
                        i++
                        closed = true
                        break
                    }
                    codeLines.add(lines[i])
                    i++
                }
                if (!closed) end = lines.lastIndex.coerceAtLeast(start)
                blocks.add(
                    SpatialNoteBlock.CodeFence(
                        language = fence.language,
                        code = codeLines.joinToString("\n"),
                        lineIndex = start,
                        endLineIndex = end,
                    )
                )
                continue
            }

            val heading = HEADING_REGEX.matchEntire(line)
            if (heading != null) {
                val text = heading.groupValues[2].trim()
                if (text.isNotEmpty()) {
                    blocks.add(
                        SpatialNoteBlock.Heading(
                            level = heading.groupValues[1].length,
                            text = text,
                            lineIndex = i,
                        )
                    )
                    i++
                    continue
                }
            }

            val task = TASK_REGEX.matchEntire(line)
            if (task != null) {
                blocks.add(
                    SpatialNoteBlock.TaskItem(
                        text = task.groups[2]?.value?.trim().orEmpty(),
                        checked = task.groupValues[1].equals("x", ignoreCase = true),
                        lineIndex = i,
                    )
                )
                i++
                continue
            }

            val bullet = BULLET_REGEX.matchEntire(line)
            if (bullet != null) {
                blocks.add(
                    SpatialNoteBlock.BulletItem(
                        text = bullet.groupValues[1].trim(),
                        lineIndex = i,
                    )
                )
                i++
                continue
            }

            val start = i
            val paragraph = StringBuilder(line.trim())
            i++
            while (i < lines.size && !lines[i].isBlank() && !startsBlock(lines[i])) {
                paragraph.append(' ').append(lines[i].trim())
                i++
            }
            blocks.add(SpatialNoteBlock.Paragraph(paragraph.toString(), start))
        }
        return blocks
    }

    /**
     * Extracts distinct `[[wikilink]]` targets in first-seen order. Aliases
     * (`[[Target|Label]]`) and heading anchors (`[[Target#Section]]`) are
     * reduced to the note target. Fenced code blocks and inline code spans are
     * ignored.
     */
    fun extractWikilinks(markdown: String): List<String> {
        val out = LinkedHashSet<String>()
        for (line in proseLines(markdown)) {
            val cleaned = stripInlineCode(line)
            for (match in WIKILINK_REGEX.findAll(cleaned)) {
                val target = normalizeWikilinkTarget(match.groupValues[1])
                if (target.isNotEmpty()) out.add(target)
            }
        }
        return out.toList()
    }

    /** Reduces the inside of a `[[...]]` link to its target note name. */
    fun normalizeWikilinkTarget(raw: String): String =
        raw.substringBefore('|').substringBefore('#').trim()

    /** Extracts distinct inline `#hashtags` outside code, in first-seen order. */
    fun extractTags(markdown: String): List<String> {
        val out = LinkedHashSet<String>()
        for (line in proseLines(markdown)) {
            val cleaned = stripInlineCode(line)
            for (match in TAG_REGEX.findAll(cleaned)) {
                val tag = normalizeTag(match.groupValues[1].trimEnd('-', '/'))
                if (tag.isNotEmpty()) out.add(tag)
            }
        }
        return out.toList()
    }

    /**
     * Counts words in prose lines. Fenced code blocks, Markdown markers and
     * checkbox characters are excluded from the count.
     */
    fun countWords(markdown: String): Int {
        var count = 0
        for (line in proseLines(markdown)) {
            var cleaned = line
            HEADING_REGEX.matchEntire(cleaned)?.let { cleaned = it.groupValues[2] }
            TASK_REGEX.matchEntire(cleaned)?.let { cleaned = it.groups[2]?.value.orEmpty() }
            BULLET_REGEX.matchEntire(cleaned)?.let { cleaned = it.groupValues[1] }
            cleaned = cleaned
                .replace("[[", " ")
                .replace("]]", " ")
                .replace('|', ' ')
            count += WORD_REGEX.findAll(cleaned).count()
        }
        return count
    }

    /** Reading time in whole minutes (0 for an empty body). */
    fun readingTimeMinutes(wordCount: Int): Int {
        if (wordCount <= 0) return 0
        return ceil(wordCount / SpatialMarkdownNotesEngine.WORDS_PER_MINUTE.toDouble()).toInt()
    }

    /** Reading time in seconds (0 for an empty body). */
    fun readingTimeSeconds(wordCount: Int): Int {
        if (wordCount <= 0) return 0
        val seconds = wordCount * 60.0 / SpatialMarkdownNotesEngine.WORDS_PER_MINUTE
        return ceil(seconds).toInt().coerceAtLeast(1)
    }

    /** Creates a slug key used to match `[[my-note]]` against `My Note`. */
    fun slugify(raw: String): String =
        raw.trim()
            .lowercase(Locale.ROOT)
            .replace(SLUG_REGEX, "-")
            .trim('-')

    private fun startsBlock(line: String): Boolean =
        fenceOpenOf(line) != null ||
            HEADING_REGEX.matches(line) ||
            TASK_REGEX.matches(line) ||
            BULLET_REGEX.matches(line)

    private fun proseLines(markdown: String): List<String> {
        val lines = normalizeMarkdown(markdown).split('\n')
        val out = ArrayList<String>(lines.size)
        var fence: FenceSpec? = null
        for (line in lines) {
            val current = fence
            if (current != null) {
                if (isClosingFence(line, current)) fence = null
                continue
            }
            val opened = fenceOpenOf(line)
            if (opened != null) {
                fence = opened
                continue
            }
            out.add(line)
        }
        return out
    }

    private fun stripInlineCode(line: String): String =
        INLINE_CODE_REGEX.replace(line, " ")

    private fun fenceOpenOf(line: String): FenceSpec? {
        val match = FENCE_OPEN_REGEX.find(line) ?: return null
        val marker = match.groupValues[1]
        val language = match.groupValues[2]
        return FenceSpec(marker[0], marker.length, language)
    }

    private fun isClosingFence(line: String, fence: FenceSpec): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < fence.length) return false
        return trimmed.all { it == fence.char }
    }
}

/**
 * Spatial Markdown notes engine.
 *
 * Manages floating Markdown note cards in a thread-safe [StateFlow], parses
 * Markdown checklists/code/bullets/headings/wikilinks, toggles checklist items
 * in place, maintains a bidirectional backlink index, supports scored
 * full-text + tag search, and exports/imports a JSON vault backup.
 *
 * [clock] and [idGenerator] are injectable for deterministic tests.
 */
class SpatialMarkdownNotesEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "note-" + UUID.randomUUID().toString().take(8) },
) {
    companion object {
        const val BACKUP_SCHEMA_VERSION: Int = 1
        const val WORDS_PER_MINUTE: Int = 200
        const val DEFAULT_TITLE: String = "Untitled note"

        private val CHECKLIST_LINE_REGEX = Regex("""^([ \t]*[-*+][ \t]+\[)([ xX])(\][ \t]*.*)$""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val NOTE_ORDER: Comparator<SpatialNoteCard> =
            compareByDescending<SpatialNoteCard> { it.pinned }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.id }

        private val prettyJson: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = true
            coerceInputValues = true
            prettyPrint = true
        }
        private val compactJson: Json = Json(from = prettyJson) {
            prettyPrint = false
        }
        private val lenientJson: Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            encodeDefaults = true
        }

        /** Convenience parser entry point for callers holding raw Markdown. */
        fun parse(markdown: String): ParsedSpatialNote = SpatialMarkdownParser.parse(markdown)
    }

    private val lock = Any()
    private val _state = MutableStateFlow(SpatialNotesVaultState())
    val state: StateFlow<SpatialNotesVaultState> = _state.asStateFlow()

    /** Cards ordered pinned-first, then most recently updated, then by id. */
    val notes: List<SpatialNoteCard> get() = _state.value.cards

    // ── Card CRUD ───────────────────────────────────────────────────────────

    /**
     * Creates a new note card. When [title] is blank, the first parsed heading
     * is used, falling back to [DEFAULT_TITLE]. Throws [IllegalArgumentException]
     * if an explicit [id] already exists in the vault.
     */
    fun createNote(
        title: String = "",
        markdown: String = "",
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        id: String? = null,
    ): SpatialNoteCard = synchronized(lock) {
        val current = _state.value.cards
        val normalizedMarkdown = SpatialMarkdownParser.normalizeMarkdown(markdown)
        val resolvedTitle = resolveNewTitle(title, normalizedMarkdown)
        val resolvedId = if (id != null) {
            val explicit = id.trim()
            require(explicit.isNotEmpty()) { "Note id must not be blank" }
            require(current.none { it.id == explicit }) { "Note id already exists: $explicit" }
            explicit
        } else {
            generateUniqueId(current.mapTo(HashSet()) { it.id })
        }
        val card = SpatialNoteCard(
            id = resolvedId,
            title = resolvedTitle,
            markdown = normalizedMarkdown,
            tags = SpatialMarkdownParser.normalizeTags(tags),
            pinned = pinned,
            updatedAtMs = clock(),
            linkedNoteIds = emptyList(),
        )
        _state.value = buildState(current + card)
        _state.value.note(resolvedId) ?: card
    }

    /**
     * Updates the supplied fields of [noteId] (null leaves a field untouched),
     * bumps [SpatialNoteCard.updatedAtMs] and refreshes the wikilink index.
     * Returns the updated card, or null when [noteId] does not exist.
     */
    fun updateNote(
        noteId: String,
        title: String? = null,
        markdown: String? = null,
        tags: List<String>? = null,
        pinned: Boolean? = null,
    ): SpatialNoteCard? = synchronized(lock) {
        val current = _state.value.cards
        val existing = current.firstOrNull { it.id == noteId } ?: return null
        val newMarkdown = markdown?.let { SpatialMarkdownParser.normalizeMarkdown(it) } ?: existing.markdown
        val newTitle = when {
            title != null -> resolveUpdatedTitle(title, newMarkdown)
            newMarkdown != existing.markdown && existing.title == DEFAULT_TITLE ->
                firstHeading(newMarkdown) ?: existing.title
            else -> existing.title
        }
        val updated = existing.copy(
            title = newTitle,
            markdown = newMarkdown,
            tags = tags?.let { SpatialMarkdownParser.normalizeTags(it) } ?: existing.tags,
            pinned = pinned ?: existing.pinned,
            updatedAtMs = clock(),
        )
        _state.value = buildState(current.map { if (it.id == noteId) updated else it })
        _state.value.note(noteId) ?: updated
    }

    fun renameNote(noteId: String, newTitle: String): SpatialNoteCard? =
        updateNote(noteId, title = newTitle)

    fun setNoteMarkdown(noteId: String, markdown: String): SpatialNoteCard? =
        updateNote(noteId, markdown = markdown)

    fun setNoteTags(noteId: String, tags: List<String>): SpatialNoteCard? =
        updateNote(noteId, tags = tags)

    fun setPinned(noteId: String, pinned: Boolean): SpatialNoteCard? =
        updateNote(noteId, pinned = pinned)

    /** Toggles the pinned flag; returns the new pinned value or null if unknown. */
    fun togglePin(noteId: String): Boolean? = synchronized(lock) {
        val existing = _state.value.cards.firstOrNull { it.id == noteId } ?: return null
        val updated = existing.copy(pinned = !existing.pinned, updatedAtMs = clock())
        _state.value = buildState(_state.value.cards.map { if (it.id == noteId) updated else it })
        _state.value.note(noteId)?.pinned ?: !existing.pinned
    }

    /** Deletes a note and refreshes backlinks so dangling links disappear. */
    fun deleteNote(noteId: String): Boolean = synchronized(lock) {
        val current = _state.value.cards
        if (current.none { it.id == noteId }) return false
        _state.value = buildState(current.filterNot { it.id == noteId })
        true
    }

    /** Removes every note from the vault. */
    fun clearVault() = synchronized(lock) {
        _state.value = SpatialNotesVaultState()
    }

    fun note(noteId: String): SpatialNoteCard? = _state.value.note(noteId)

    fun parseNote(noteId: String): ParsedSpatialNote? =
        _state.value.note(noteId)?.let { SpatialMarkdownParser.parse(it.markdown) }

    /** Parsed checklist tasks for a note in document order. */
    fun checklistItems(noteId: String): List<SpatialNoteBlock.TaskItem> =
        parseNote(noteId)?.tasks.orEmpty()

    // ── Interactive checklist toggling ──────────────────────────────────────

    /**
     * Toggles the `- [ ]` / `- [x]` checkbox on zero-based [lineIndex] of the
     * note's Markdown, preserving indentation, list marker and trailing text.
     *
     * Returns false when the note is unknown, the line index is out of range,
     * the line is not a checklist item, or the line sits inside a fenced code
     * block.
     */
    fun toggleChecklistItem(noteId: String, lineIndex: Int): Boolean = synchronized(lock) {
        val current = _state.value.cards
        val card = current.firstOrNull { it.id == noteId } ?: return false
        val lines = card.markdown.split('\n')
        if (lineIndex !in lines.indices) return false
        val insideCode = SpatialMarkdownParser.parseBlocks(card.markdown)
            .filterIsInstance<SpatialNoteBlock.CodeFence>()
            .any { lineIndex in it.lineIndex..it.endLineIndex }
        if (insideCode) return false
        val match = CHECKLIST_LINE_REGEX.matchEntire(lines[lineIndex]) ?: return false
        val checked = match.groupValues[2].equals("x", ignoreCase = true)
        val toggledMarker = if (checked) " " else "x"
        val newLine = match.groupValues[1] + toggledMarker + match.groupValues[3]
        val updatedLines = lines.toMutableList().apply { set(lineIndex, newLine) }
        val updated = card.copy(
            markdown = updatedLines.joinToString("\n"),
            updatedAtMs = clock(),
        )
        _state.value = buildState(current.map { if (it.id == noteId) updated else it })
        true
    }

    // ── Backlinks ───────────────────────────────────────────────────────────

    /** Notes that link to [noteId] via `[[wikilink]]`, in vault order. */
    fun backlinksFor(noteId: String): List<SpatialNoteCard> {
        val target = noteId.trim()
        if (target.isEmpty()) return emptyList()
        return _state.value.cards.filter { it.id != target && target in it.linkedNoteIds }
    }

    /** Ids of notes that link to [noteId]. */
    fun backlinkIdsFor(noteId: String): List<String> =
        _state.value.backlinkIndex[noteId.trim()].orEmpty()

    /** Cards targeted by [noteId]'s `[[wikilinks]]` that exist in the vault. */
    fun outgoingLinksFor(noteId: String): List<SpatialNoteCard> {
        val card = _state.value.note(noteId) ?: return emptyList()
        val byId = _state.value.cards.associateBy { it.id }
        return card.linkedNoteIds.mapNotNull { byId[it] }
    }

    // ── Search ──────────────────────────────────────────────────────────────

    /**
     * Full-text and tag search.
     *
     * [query] is split on whitespace; tokens starting with `#` filter by tag,
     * other tokens must all match (case-insensitive substring) somewhere in
     * the note's title, tags or Markdown. [tags] adds required tag filters and
     * [pinnedOnly] restricts results to pinned cards. An empty query with no
     * filters returns every note. Results are ranked by relevance, then
     * pinned-first, most recently updated, then id.
     */
    fun search(
        query: String = "",
        tags: List<String> = emptyList(),
        pinnedOnly: Boolean = false,
    ): List<NoteSearchHit> {
        val rawTokens = query.trim().split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        val tagTokens = rawTokens
            .filter { it.length > 1 && it.startsWith('#') }
            .map { SpatialMarkdownParser.normalizeTag(it) }
            .filter { it.isNotEmpty() }
        val textTokens = rawTokens
            .filterNot { it.length > 1 && it.startsWith('#') }
            .map { it.lowercase(Locale.ROOT) }
        val requiredTags = (SpatialMarkdownParser.normalizeTags(tags) + tagTokens).distinct()
        val phrase = query.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() && tagTokens.isEmpty() }

        val hits = ArrayList<NoteSearchHit>()
        for (card in _state.value.cards) {
            if (pinnedOnly && !card.pinned) continue
            if (requiredTags.any { it !in card.tags }) continue

            val lowerTitle = card.title.lowercase(Locale.ROOT)
            val lowerBody = card.markdown.lowercase(Locale.ROOT)
            var titleMatched = false
            var bodyMatched = false
            val matchedTags = LinkedHashSet<String>()
            var score = 0
            var allTokensMatched = true

            for (token in textTokens) {
                val inTitle = lowerTitle.contains(token)
                val inBody = lowerBody.contains(token)
                val matchingTags = card.tags.filter { it.contains(token) }
                if (!inTitle && !inBody && matchingTags.isEmpty()) {
                    allTokensMatched = false
                    break
                }
                if (inTitle) {
                    titleMatched = true
                    score += 10
                }
                if (inBody) {
                    bodyMatched = true
                    score += 3
                }
                if (matchingTags.isNotEmpty()) {
                    score += 6
                    matchedTags.addAll(matchingTags)
                }
            }
            if (!allTokensMatched) continue

            if (phrase != null && textTokens.size > 1) {
                if (lowerTitle.contains(phrase)) {
                    titleMatched = true
                    score += 15
                }
                if (lowerBody.contains(phrase)) {
                    bodyMatched = true
                    score += 5
                }
            }
            if (requiredTags.isNotEmpty()) {
                matchedTags.addAll(card.tags.filter { it in requiredTags })
                score += requiredTags.size * 4
            }

            hits.add(
                NoteSearchHit(
                    note = card,
                    score = score,
                    matchedInTitle = titleMatched,
                    matchedInBody = bodyMatched,
                    matchedTags = matchedTags.toList(),
                )
            )
        }
        return hits.sortedWith(
            compareByDescending<NoteSearchHit> { it.score }
                .thenByDescending { it.note.pinned }
                .thenByDescending { it.note.updatedAtMs }
                .thenBy { it.note.id }
        )
    }

    /** Notes carrying [tag] (normalized before comparison). */
    fun notesWithTag(tag: String): List<SpatialNoteCard> {
        val normalized = SpatialMarkdownParser.normalizeTag(tag)
        if (normalized.isEmpty()) return emptyList()
        return _state.value.cards.filter { normalized in it.tags }
    }

    fun allTags(): List<String> = _state.value.allTags

    // ── JSON vault export / import ──────────────────────────────────────────

    /**
     * Serializes the vault to a [NotesVaultBackup] JSON envelope. With
     * [prettyPrint] enabled the output is human-readable; compact output is
     * suitable for sync payloads.
     */
    fun exportVaultJson(prettyPrint: Boolean = true): String {
        val backup = NotesVaultBackup(
            schemaVersion = BACKUP_SCHEMA_VERSION,
            exportedAtMs = clock(),
            notes = _state.value.cards,
        )
        val json = if (prettyPrint) prettyJson else compactJson
        return json.encodeToString(NotesVaultBackup.serializer(), backup)
    }

    /**
     * Restores a vault from JSON produced by [exportVaultJson] (a bare JSON
     * array of [SpatialNoteCard]s is also accepted).
     *
     * With [replaceExisting] the incoming vault replaces the current vault;
     * otherwise incoming notes are upserted by id and existing notes are kept.
     * Incoming markdown/tags are normalized and wikilink/backlink indexes are
     * rebuilt. Notes with blank ids are skipped; duplicate ids keep the last
     * occurrence.
     */
    fun importVaultJson(raw: String, replaceExisting: Boolean = false): NotesVaultImportResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return NotesVaultImportResult.Failure("Vault JSON is empty")

        val root = runCatching { lenientJson.parseToJsonElement(trimmed) }.getOrNull()
            ?: return NotesVaultImportResult.Failure("Malformed vault JSON")
        val incomingSource: List<SpatialNoteCard> = when (root) {
            is JsonArray -> runCatching {
                lenientJson.decodeFromJsonElement(
                    ListSerializer(SpatialNoteCard.serializer()),
                    root,
                )
            }.getOrNull() ?: return NotesVaultImportResult.Failure("Malformed vault JSON")
            is JsonObject -> {
                if (!root.containsKey("notes")) {
                    return NotesVaultImportResult.Failure("Malformed vault JSON")
                }
                val envelope = runCatching {
                    lenientJson.decodeFromJsonElement(NotesVaultBackup.serializer(), root)
                }.getOrNull() ?: return NotesVaultImportResult.Failure("Malformed vault JSON")
                if (envelope.schemaVersion > BACKUP_SCHEMA_VERSION) {
                    return NotesVaultImportResult.Failure(
                        "Unsupported vault schema version ${envelope.schemaVersion}"
                    )
                }
                envelope.notes
            }
            else -> return NotesVaultImportResult.Failure("Malformed vault JSON")
        }

        synchronized(lock) {
            var skipped = 0
            val incoming = LinkedHashMap<String, SpatialNoteCard>()
            for (note in incomingSource) {
                val id = note.id.trim()
                if (id.isEmpty()) {
                    skipped++
                    continue
                }
                if (incoming.containsKey(id)) skipped++
                incoming[id] = note.copy(
                    id = id,
                    title = resolveUpdatedTitle(note.title, SpatialMarkdownParser.normalizeMarkdown(note.markdown)),
                    markdown = SpatialMarkdownParser.normalizeMarkdown(note.markdown),
                    tags = SpatialMarkdownParser.normalizeTags(note.tags),
                    updatedAtMs = note.updatedAtMs.coerceAtLeast(0L),
                    linkedNoteIds = emptyList(),
                )
            }
            val merged = LinkedHashMap<String, SpatialNoteCard>()
            if (!replaceExisting) {
                for (card in _state.value.cards) merged[card.id] = card
            }
            for ((id, card) in incoming) merged[id] = card
            _state.value = buildState(merged.values.toList())
            return NotesVaultImportResult.Success(
                importedCount = incoming.size,
                replacedExisting = replaceExisting,
                totalNotes = _state.value.cards.size,
                skippedCount = skipped,
            )
        }
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun buildState(rawCards: List<SpatialNoteCard>): SpatialNotesVaultState {
        val linked = rebuildLinks(rawCards)
        val sorted = linked.sortedWith(NOTE_ORDER)
        return SpatialNotesVaultState(
            cards = sorted,
            backlinkIndex = buildBacklinkIndex(sorted),
        )
    }

    private fun rebuildLinks(cards: List<SpatialNoteCard>): List<SpatialNoteCard> {
        val byId = cards.sortedBy { it.id }
        val lookup = HashMap<String, String>()
        for (card in byId) {
            val idKey = lookupKey(card.id)
            if (idKey.isNotEmpty()) lookup[idKey] = card.id
        }
        for (card in byId) {
            val titleKey = lookupKey(card.title)
            if (titleKey.isNotEmpty() && !lookup.containsKey(titleKey)) lookup[titleKey] = card.id
        }
        for (card in byId) {
            val slug = SpatialMarkdownParser.slugify(card.title)
            if (slug.isNotEmpty() && !lookup.containsKey(slug)) lookup[slug] = card.id
        }
        return cards.map { card ->
            val resolved = SpatialMarkdownParser.extractWikilinks(card.markdown)
                .mapNotNull { target ->
                    val key = lookupKey(target)
                    if (key.isEmpty()) return@mapNotNull null
                    lookup[key] ?: lookup[SpatialMarkdownParser.slugify(target)]
                }
                .filter { it != card.id }
                .distinct()
                .sorted()
            if (resolved == card.linkedNoteIds) card else card.copy(linkedNoteIds = resolved)
        }
    }

    private fun buildBacklinkIndex(cards: List<SpatialNoteCard>): Map<String, List<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        for (card in cards) {
            for (target in card.linkedNoteIds) {
                map.getOrPut(target) { mutableListOf() }.add(card.id)
            }
        }
        return map.mapValues { (_, ids) -> ids.distinct().sorted() }
    }

    private fun lookupKey(raw: String): String = raw.trim().lowercase(Locale.ROOT)

    private fun generateUniqueId(existingIds: Set<String>): String {
        val base = idGenerator().trim().ifEmpty { "note" }
        if (base !in existingIds) return base
        var suffix = 2
        while ("$base-$suffix" in existingIds) suffix++
        return "$base-$suffix"
    }

    private fun firstHeading(markdown: String): String? =
        SpatialMarkdownParser.parse(markdown).headings.firstOrNull()?.text?.let { sanitizeTitle(it) }

    private fun resolveNewTitle(rawTitle: String, markdown: String): String =
        sanitizeTitle(rawTitle).ifEmpty {
            firstHeading(markdown).orEmpty().ifEmpty { DEFAULT_TITLE }
        }

    private fun resolveUpdatedTitle(rawTitle: String, markdown: String): String =
        sanitizeTitle(rawTitle).ifEmpty {
            firstHeading(markdown).orEmpty().ifEmpty { DEFAULT_TITLE }
        }

    private fun sanitizeTitle(raw: String): String =
        WHITESPACE_REGEX.replace(raw.trim(), " ").trim()
}
