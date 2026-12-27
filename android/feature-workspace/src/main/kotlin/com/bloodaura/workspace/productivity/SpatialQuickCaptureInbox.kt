package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Categories recognised by the Spatial Quick Capture inbox.
 *
 * [label] is a human readable display name for spatial HUD pills; enum
 * constants serialize by name (`NOTE`, `TASK`, `LINK`, `VOICE_MEMO`,
 * `CODE_SNIPPET`).
 */
@Serializable
enum class CaptureKind(val label: String) {
    NOTE("Note"),
    TASK("Task"),
    LINK("Link"),
    VOICE_MEMO("Voice Memo"),
    CODE_SNIPPET("Code Snippet"),
}

/**
 * One instant capture recorded from voice, hand-pinch spatial HUD input or a
 * pasted snippet destined for the user's Obsidian / Markdown vault.
 *
 * [tags] are stored normalized (lowercase, no leading `#`, deduplicated) so
 * every surface and exporter agrees on identity.
 */
@Serializable
data class CaptureItem(
    val id: String,
    val kind: CaptureKind,
    val title: String,
    val body: String,
    val tags: List<String> = emptyList(),
    val sourceApp: String? = null,
    val spatialRoomId: String? = null,
    val createdAtMs: Long = 0L,
    val completed: Boolean = false,
    val archived: Boolean = false,
    val pinned: Boolean = false,
)

/** Output of the smart auto-parser for a single raw capture string. */
data class ParsedCapture(
    val kind: CaptureKind,
    val title: String,
    val body: String,
    val tags: List<String> = emptyList(),
    val urls: List<String> = emptyList(),
    val completed: Boolean = false,
)

/** Immutable snapshot exposed by [SpatialQuickCaptureInbox.state]. */
data class QuickCaptureState(
    val items: List<CaptureItem> = emptyList(),
) {
    val activeItems: List<CaptureItem> get() = items.filter { !it.archived }
    val archivedItems: List<CaptureItem> get() = items.filter { it.archived }
    val pinnedItems: List<CaptureItem> get() = items.filter { it.pinned }
    val activeCount: Int get() = items.count { !it.archived }
    val archivedCount: Int get() = items.count { it.archived }
    val openTaskCount: Int get() = items.count { it.kind == CaptureKind.TASK && !it.completed && !it.archived }
    val completedTaskCount: Int get() = items.count { it.kind == CaptureKind.TASK && it.completed && !it.archived }
}

/** JSON backup envelope produced by [SpatialQuickCaptureInbox.exportBackupJson]. */
@Serializable
data class QuickCaptureBackup(
    val schemaVersion: Int = SpatialQuickCaptureInbox.BACKUP_SCHEMA_VERSION,
    val items: List<CaptureItem> = emptyList(),
)

/** Outcome of restoring a JSON backup into the inbox. */
sealed interface CaptureRestoreResult {
    data class Success(val restored: Int, val totalItems: Int) : CaptureRestoreResult
    data class Failure(val error: String) : CaptureRestoreResult
}

/**
 * Voice + Hand-Pinch Spatial Quick Capture Inbox.
 *
 * Instant scratchpad for notes, tasks, URLs, voice memo transcripts and code
 * snippets. Captures are stored in a [StateFlow] and can be triaged (complete,
 * pin, archive, convert, tag), searched, exported to Obsidian flavoured
 * Markdown (YAML frontmatter + body), rolled up into a Daily Note and backed
 * up / restored as JSON.
 *
 * All mutating methods are thread-safe; [clock] and [idGenerator] are
 * injectable so tests and previews can be fully deterministic.
 */
class SpatialQuickCaptureInbox(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "cap-" + UUID.randomUUID().toString().take(8) },
) {
    private val lock = Any()

    private val _state = MutableStateFlow(QuickCaptureState())
    val state: StateFlow<QuickCaptureState> = _state

    val items: List<CaptureItem> get() = _state.value.items

    // ── Capture ─────────────────────────────────────────────────────────────

    /**
     * Smart auto-parser entry point. Captures [raw] as a [CaptureItem]:
     *
     *  - `#hashtags` (outside code blocks) become normalized [CaptureItem.tags]
     *  - fenced code blocks or inline backticks → [CaptureKind.CODE_SNIPPET]
     *  - `todo:`, `[ ]`, `[x]` or `remind me to` → [CaptureKind.TASK]
     *  - `http(s)://…` or `www.…` URLs → [CaptureKind.LINK]
     *  - everything else → [CaptureKind.NOTE]
     *
     * Returns null without touching state when [raw] is blank. [title]
     * overrides the derived title, [kindOverride] forces the kind (e.g. voice
     * captures) and [nowMillis] stamps [CaptureItem.createdAtMs].
     */
    fun captureQuickText(
        raw: String,
        sourceApp: String? = null,
        spatialRoomId: String? = null,
        title: String? = null,
        kindOverride: CaptureKind? = null,
        nowMillis: Long = clock(),
    ): CaptureItem? {
        val parsed = parseCapture(raw) ?: return null
        val kind = kindOverride ?: parsed.kind
        val resolvedTitle = when {
            !title.isNullOrBlank() -> truncateTitle(singleLine(title))
            kind != parsed.kind -> deriveTitle(raw.trim(), kind, parsed.urls)
            else -> parsed.title
        }.ifEmpty { fallbackTitle(kind, null) }

        val item = CaptureItem(
            id = nextId(),
            kind = kind,
            title = resolvedTitle,
            body = raw.trim(),
            tags = parsed.tags,
            sourceApp = cleanOptional(sourceApp),
            spatialRoomId = cleanOptional(spatialRoomId),
            createdAtMs = nowMillis,
            completed = kind == CaptureKind.TASK && parsed.completed,
        )
        addItem(item)
        return item
    }

    /**
     * Captures a voice memo transcript as [CaptureKind.VOICE_MEMO]. Tags are
     * pulled from `#hashtags` in the transcript; blank transcripts return null.
     */
    fun captureVoiceMemo(
        transcript: String,
        sourceApp: String? = "Voice",
        spatialRoomId: String? = null,
        title: String? = null,
        nowMillis: Long = clock(),
    ): CaptureItem? = captureQuickText(
        raw = transcript,
        sourceApp = sourceApp,
        spatialRoomId = spatialRoomId,
        title = title,
        kindOverride = CaptureKind.VOICE_MEMO,
        nowMillis = nowMillis,
    )

    /**
     * Direct capture with an explicit kind, title and tag list. Blank titles
     * are rejected. Tags and optional fields are normalized.
     */
    fun capture(
        kind: CaptureKind,
        title: String,
        body: String = "",
        tags: List<String> = emptyList(),
        sourceApp: String? = null,
        spatialRoomId: String? = null,
        nowMillis: Long = clock(),
    ): CaptureItem? {
        val cleanTitle = truncateTitle(singleLine(title))
        if (cleanTitle.isEmpty()) return null
        val item = CaptureItem(
            id = nextId(),
            kind = kind,
            title = cleanTitle,
            body = body.trim(),
            tags = normalizeTagValues(tags),
            sourceApp = cleanOptional(sourceApp),
            spatialRoomId = cleanOptional(spatialRoomId),
            createdAtMs = nowMillis,
            completed = false,
        )
        addItem(item)
        return item
    }

    /** Pure parse preview used by spatial HUD suggestions before capture. */
    fun parseQuickText(raw: String): ParsedCapture? = parseCapture(raw)

    // ── Triage actions ──────────────────────────────────────────────────────

    /** Marks a [CaptureKind.TASK] as completed. Returns false for non-tasks / missing ids. */
    fun completeTask(id: String): Boolean = updateIf(
        id = id,
        predicate = { it.kind == CaptureKind.TASK },
        transform = { it.copy(completed = true) },
    )

    /** Reopens a completed [CaptureKind.TASK]. Returns false for non-tasks / missing ids. */
    fun reopenTask(id: String): Boolean = updateIf(
        id = id,
        predicate = { it.kind == CaptureKind.TASK },
        transform = { it.copy(completed = false) },
    )

    fun pin(id: String): Boolean = mutateItem(id) { it.copy(pinned = true) } != null

    fun unpin(id: String): Boolean = mutateItem(id) { it.copy(pinned = false) } != null

    fun archive(id: String): Boolean = mutateItem(id) { it.copy(archived = true) } != null

    fun unarchive(id: String): Boolean = mutateItem(id) { it.copy(archived = false) } != null

    /**
     * Converts a [CaptureKind.NOTE] into an open [CaptureKind.TASK]. Returns
     * the updated item, or null when the id is missing or not a note.
     */
    fun convertNoteToTask(id: String): CaptureItem? {
        return synchronized(lock) {
            val current = _state.value.items
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return null
            val existing = current[index]
            if (existing.kind != CaptureKind.NOTE) return null
            val updated = existing.copy(kind = CaptureKind.TASK, completed = false)
            val next = current.toMutableList()
            next[index] = updated
            _state.value = _state.value.copy(items = next)
            updated
        }
    }

    /**
     * Adds a normalized tag to an item. Returns false when the item is
     * missing, the tag is blank, or the tag is already present.
     */
    fun addTag(id: String, tag: String): Boolean {
        val normalized = normalizeTag(tag)
        if (normalized.isEmpty()) return false
        return updateIf(
            id = id,
            predicate = { item -> item.tags.none { normalizeTag(it) == normalized } },
            transform = { item -> item.copy(tags = normalizeTagValues(item.tags + normalized)) },
        )
    }

    /** Removes a tag (case-insensitive). Returns false when absent or blank. */
    fun removeTag(id: String, tag: String): Boolean {
        val normalized = normalizeTag(tag)
        if (normalized.isEmpty()) return false
        return updateIf(
            id = id,
            predicate = { item -> item.tags.any { normalizeTag(it) == normalized } },
            transform = { item -> item.copy(tags = item.tags.filterNot { normalizeTag(it) == normalized }) },
        )
    }

    /** Archives every completed, non-archived task and returns how many changed. */
    fun bulkArchiveCompletedTasks(): Int = synchronized(lock) {
        var count = 0
        val current = _state.value.items
        val next = current.map { item ->
            if (item.kind == CaptureKind.TASK && item.completed && !item.archived) {
                count++
                item.copy(archived = true)
            } else {
                item
            }
        }
        if (count > 0) {
            _state.value = _state.value.copy(items = next)
        }
        count
    }

    fun deleteItem(id: String): Boolean {
        return synchronized(lock) {
            val current = _state.value.items
            val next = current.filterNot { it.id == id }
            if (next.size == current.size) return false
            _state.value = _state.value.copy(items = next)
            true
        }
    }

    fun itemById(id: String): CaptureItem? = _state.value.items.firstOrNull { it.id == id }

    fun clear() {
        synchronized(lock) {
            _state.value = QuickCaptureState()
        }
    }

    // ── Search & filtering ──────────────────────────────────────────────────

    /**
     * Full-text + tag + kind search. Every whitespace separated query token
     * must match the title, body, tags, source app or room id
     * (case-insensitive); a leading `#` on a token is ignored. Archived items
     * are hidden unless [includeArchived] is true. Results are ordered pinned
     * first, then newest first.
     */
    fun search(
        query: String = "",
        kind: CaptureKind? = null,
        tag: String? = null,
        includeArchived: Boolean = false,
    ): List<CaptureItem> {
        val tokens = query.trim()
            .lowercase(Locale.US)
            .split(WHITESPACE_REGEX)
            .map { it.trimStart('#') }
            .filter { it.isNotEmpty() }
        val wantedTag = tag?.let { normalizeTag(it) }?.takeIf { it.isNotEmpty() }
        return _state.value.items
            .asSequence()
            .filter { includeArchived || !it.archived }
            .filter { kind == null || it.kind == kind }
            .filter { item -> wantedTag == null || item.tags.any { normalizeTag(it) == wantedTag } }
            .filter { item -> tokens.all { token -> matchesToken(item, token) } }
            .sortedWith(DISPLAY_ORDER)
            .toList()
    }

    // ── Obsidian / Markdown export ──────────────────────────────────────────

    /**
     * Renders an item as an Obsidian note: YAML frontmatter (`tags`,
     * `created`, `source`, `room`) followed by a Markdown heading and body.
     */
    fun exportObsidianMarkdown(item: CaptureItem): String {
        val tags = normalizeTagValues(item.tags)
        val lines = mutableListOf<String>()
        lines += "---"
        if (tags.isEmpty()) {
            lines += "tags: []"
        } else {
            lines += "tags:"
            tags.forEach { tag -> lines += "  - ${yamlScalar(tag)}" }
        }
        lines += "created: ${formatIsoInstant(item.createdAtMs)}"
        lines += "source: ${yamlScalar(cleanOptional(item.sourceApp) ?: DEFAULT_SOURCE)}"
        lines += "room: ${yamlScalar(cleanOptional(item.spatialRoomId) ?: DEFAULT_ROOM)}"
        lines += "---"
        lines += ""
        lines += "# ${singleLine(item.title).ifEmpty { "Untitled" }}"
        val body = item.body.trim()
        if (body.isNotEmpty()) {
            lines += ""
            lines += body
        }
        return lines.joinToString("\n") + "\n"
    }

    /** Convenience overload looking up the item by id. */
    fun exportObsidianMarkdown(itemId: String): String? =
        itemById(itemId)?.let { item -> exportObsidianMarkdown(item) }

    /**
     * Builds an Obsidian Daily Note rollup for [dateIso] (`yyyy-MM-dd`, or a
     * full ISO-8601 instant / offset date-time resolved in UTC). Non-archived
     * captures created that UTC day are grouped into Tasks (with checkboxes),
     * Notes, Links, Voice Memos and Code Snippets.
     */
    fun exportDailyDigest(dateIso: String): String {
        val date = parseLocalDate(dateIso)
        return exportDailyDigest(date)
    }

    fun exportDailyDigest(date: LocalDate): String {
        val dayStart = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val dayItems = _state.value.items
            .filter { !it.archived && it.createdAtMs >= dayStart && it.createdAtMs < dayEnd }
            .sortedWith(compareByDescending<CaptureItem> { it.pinned }.thenBy { it.createdAtMs })

        val lines = mutableListOf<String>()
        lines += "---"
        lines += "tags:"
        lines += "  - daily-note"
        lines += "created: $date"
        lines += "source: ${yamlScalar(DAILY_DIGEST_SOURCE)}"
        lines += "room: all"
        lines += "---"
        lines += ""
        lines += "# Daily Note \u2014 $date"
        lines += ""
        if (dayItems.isEmpty()) {
            lines += "_No captures on this day._"
        } else {
            val tasks = dayItems.filter { it.kind == CaptureKind.TASK }
            if (tasks.isNotEmpty()) {
                lines += "## Tasks"
                tasks.forEach { item ->
                    val box = if (item.completed) "x" else " "
                    lines += "- [$box] ${singleLine(item.title)}"
                }
                lines += ""
            }
            val sections = listOf(
                CaptureKind.NOTE to "Notes",
                CaptureKind.LINK to "Links",
                CaptureKind.VOICE_MEMO to "Voice Memos",
                CaptureKind.CODE_SNIPPET to "Code Snippets",
            )
            sections.forEach { (kind, heading) ->
                val sectionItems = dayItems.filter { it.kind == kind }
                if (sectionItems.isNotEmpty()) {
                    lines += "## $heading"
                    sectionItems.forEach { item ->
                        val title = singleLine(item.title)
                        val snippet = snippetOf(item.body, DIGEST_SNIPPET_MAX_CHARS)
                        if (snippet.isEmpty() || snippet.equals(title, ignoreCase = true)) {
                            lines += "- $title"
                        } else {
                            lines += "- **$title** \u2014 $snippet"
                        }
                    }
                    lines += ""
                }
            }
        }
        while (lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }
        return lines.joinToString("\n") + "\n"
    }

    // ── JSON backup / restore ───────────────────────────────────────────────

    /** Serializes the inbox as a pretty-printed JSON backup envelope. */
    fun exportBackupJson(includeArchived: Boolean = true): String {
        val snapshot = _state.value.items.filter { includeArchived || !it.archived }
        return AuraJson.pretty.encodeToString(QuickCaptureBackup(items = snapshot))
    }

    /**
     * Restores items from a backup envelope, a JSON array of items, or a single
     * item object. With [merge] = false the inbox is replaced; with
     * [merge] = true only items with ids not already present are prepended.
     * Validation is atomic: any invalid item leaves the inbox untouched.
     */
    fun restoreBackupJson(json: String, merge: Boolean = false): CaptureRestoreResult {
        val payload = json.trim()
        if (payload.isEmpty()) {
            return CaptureRestoreResult.Failure("Backup payload is empty")
        }
        val element = runCatching { AuraJson.state.parseToJsonElement(payload) }.getOrElse { error ->
            return CaptureRestoreResult.Failure("Invalid backup JSON: ${error.message ?: "parse error"}")
        }
        val decoded: List<CaptureItem> = runCatching {
            when (element) {
                is JsonArray -> AuraJson.state.decodeFromString(
                    ListSerializer(CaptureItem.serializer()),
                    element.toString(),
                )

                is JsonObject -> {
                    if (element.containsKey("items")) {
                        val backup = AuraJson.state.decodeFromString(QuickCaptureBackup.serializer(), element.toString())
                        if (backup.schemaVersion != BACKUP_SCHEMA_VERSION) {
                            return CaptureRestoreResult.Failure(
                                "Unsupported backup schema version: ${backup.schemaVersion}",
                            )
                        }
                        backup.items
                    } else {
                        listOf(AuraJson.state.decodeFromString(CaptureItem.serializer(), element.toString()))
                    }
                }

                else -> return CaptureRestoreResult.Failure("Invalid backup JSON: expected an object or array")
            }
        }.getOrElse { error ->
            return CaptureRestoreResult.Failure("Invalid backup schema: ${error.message ?: "decode error"}")
        }

        val seenIds = HashSet<String>()
        val normalized = mutableListOf<CaptureItem>()
        decoded.forEachIndexed { index, rawItem ->
            val id = rawItem.id.trim()
            if (id.isEmpty()) {
                return CaptureRestoreResult.Failure("items[$index]: id must not be blank")
            }
            if (rawItem.title.isBlank()) {
                return CaptureRestoreResult.Failure("items[$index]: title must not be blank")
            }
            if (!seenIds.add(id)) {
                return CaptureRestoreResult.Failure("items[$index]: duplicate id '$id'")
            }
            normalized += rawItem.copy(
                id = id,
                title = singleLine(rawItem.title),
                body = rawItem.body.trim(),
                tags = normalizeTagValues(rawItem.tags),
                sourceApp = cleanOptional(rawItem.sourceApp),
                spatialRoomId = cleanOptional(rawItem.spatialRoomId),
            )
        }

        synchronized(lock) {
            val existing = _state.value.items
            return if (merge) {
                val existingIds = existing.map { it.id }.toMutableSet()
                val additions = normalized.filter { existingIds.add(it.id) }
                val next = additions + existing
                _state.value = QuickCaptureState(items = next)
                CaptureRestoreResult.Success(restored = additions.size, totalItems = next.size)
            } else {
                _state.value = QuickCaptureState(items = normalized)
                CaptureRestoreResult.Success(restored = normalized.size, totalItems = normalized.size)
            }
        }
    }

    // ── Internal helpers ────────────────────────────────────────────────────

    private fun matchesToken(item: CaptureItem, token: String): Boolean {
        if (item.title.lowercase(Locale.US).contains(token)) return true
        if (item.body.lowercase(Locale.US).contains(token)) return true
        if (item.tags.any { it.lowercase(Locale.US).contains(token) }) return true
        if (item.sourceApp?.lowercase(Locale.US)?.contains(token) == true) return true
        if (item.spatialRoomId?.lowercase(Locale.US)?.contains(token) == true) return true
        return false
    }

    private fun nextId(): String {
        return synchronized(lock) {
            val base = idGenerator().trim().ifEmpty { "cap" }
            val existing = _state.value.items.map { it.id }.toSet()
            if (base !in existing) return base
            var suffix = 2
            while ("$base-$suffix" in existing) {
                suffix++
            }
            "$base-$suffix"
        }
    }

    private fun addItem(item: CaptureItem) {
        synchronized(lock) {
            _state.value = _state.value.copy(items = listOf(item) + _state.value.items)
        }
    }

    private fun mutateItem(id: String, transform: (CaptureItem) -> CaptureItem): CaptureItem? {
        return synchronized(lock) {
            val current = _state.value.items
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return null
            val updated = transform(current[index])
            val next = current.toMutableList()
            next[index] = updated
            _state.value = _state.value.copy(items = next)
            updated
        }
    }

    private fun updateIf(
        id: String,
        predicate: (CaptureItem) -> Boolean,
        transform: (CaptureItem) -> CaptureItem,
    ): Boolean {
        return synchronized(lock) {
            val current = _state.value.items
            val index = current.indexOfFirst { it.id == id }
            if (index < 0 || !predicate(current[index])) return false
            val next = current.toMutableList()
            next[index] = transform(current[index])
            _state.value = _state.value.copy(items = next)
            true
        }
    }

    companion object {
        const val TITLE_MAX_CHARS = 80
        const val DIGEST_SNIPPET_MAX_CHARS = 120
        const val BACKUP_SCHEMA_VERSION = 1
        const val DEFAULT_SOURCE = "quick_capture"
        const val DEFAULT_ROOM = "unassigned"
        const val DAILY_DIGEST_SOURCE = "Blood Aura Quick Capture"

        /** Normalizes a tag to lowercase, `#`-less, hyphenated form. */
        fun normalizeTag(raw: String): String = normalizeTagValue(raw)

        /** Normalizes, drops blanks and deduplicates a tag list (order preserved). */
        fun normalizeTags(raw: List<String>): List<String> = normalizeTagValues(raw)

        /** Detects the capture kind the same way [captureQuickText] does. */
        fun detectKind(raw: String): CaptureKind? = parseCapture(raw)?.kind
    }
}

// ── Parsing helpers ─────────────────────────────────────────────────────────

private val HASHTAG_REGEX = Regex("""(?<![\p{L}\p{N}_/&#])#([\p{L}\p{N}][\p{L}\p{N}_/\-]*)""")
private val FENCED_SCAN_REGEX = Regex("""(?s)```.*?```|~~~.*?~~~""")
private val INLINE_STRIP_REGEX = Regex("""`[^`\n]*`""")
private val FENCED_CODE_REGEX = Regex("""(```|~~~)""")
private val INLINE_CODE_REGEX = Regex("""`[^`\n]+`""")
private val TASK_MARKER_REGEX = Regex("""(?i)(?:^|\s)todo\s*:|\[[ xX]\]|\bremind me to\b""")
private val CHECKED_CHECKBOX_REGEX = Regex("""\[[xX]\]""")
private val URL_REGEX = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"'`]+""")
private val BULLET_PREFIX_REGEX = Regex("""^(?:[-*+]\s+|\d+[.)]\s+)""")
private val CHECKBOX_PREFIX_REGEX = Regex("""^\[[ xX]\]\s*""")
private val TODO_PREFIX_REGEX = Regex("""(?i)^todo\s*:\s*""")
private val REMIND_PREFIX_REGEX = Regex("""(?i)^remind me to\s+""")
private val HEADING_PREFIX_REGEX = Regex("""^#{1,6}\s+""")
private val WHITESPACE_REGEX = Regex("""\s+""")
private const val URL_TRAILING_PUNCTUATION = ".,;:!?'\"`"

private val DISPLAY_ORDER: Comparator<CaptureItem> =
    compareByDescending<CaptureItem> { it.pinned }.thenByDescending { it.createdAtMs }

private fun parseCapture(raw: String): ParsedCapture? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val hasFence = FENCED_CODE_REGEX.containsMatchIn(trimmed)
    val hasInlineCode = INLINE_CODE_REGEX.containsMatchIn(trimmed)
    val urls = extractUrls(trimmed)
    val kind = when {
        hasFence || hasInlineCode -> CaptureKind.CODE_SNIPPET
        TASK_MARKER_REGEX.containsMatchIn(trimmed) -> CaptureKind.TASK
        urls.isNotEmpty() -> CaptureKind.LINK
        else -> CaptureKind.NOTE
    }
    val tags = extractTags(trimmed)
    val completed = kind == CaptureKind.TASK && CHECKED_CHECKBOX_REGEX.containsMatchIn(trimmed)
    return ParsedCapture(
        kind = kind,
        title = deriveTitle(trimmed, kind, urls),
        body = trimmed,
        tags = tags,
        urls = urls,
        completed = completed,
    )
}

private fun normalizeTagValue(raw: String): String {
    val stripped = raw.trim().trimStart('#').trim()
    if (stripped.isEmpty()) return ""
    val builder = StringBuilder()
    for (ch in stripped.lowercase(Locale.US)) {
        when {
            ch.isLetterOrDigit() || ch == '_' || ch == '/' || ch == '-' -> builder.append(ch)
            ch.isWhitespace() -> if (builder.isNotEmpty() && builder.last() != '-') builder.append('-')
        }
    }
    return builder.toString().trim('-', '/')
}

private fun normalizeTagValues(raw: List<String>): List<String> {
    val result = ArrayList<String>(raw.size)
    raw.forEach { tag ->
        val normalized = normalizeTagValue(tag)
        if (normalized.isNotEmpty() && normalized !in result) {
            result.add(normalized)
        }
    }
    return result
}

private fun stripCodeForTagScan(text: String): String {
    val withoutFences = FENCED_SCAN_REGEX.replace(text, " ")
    return INLINE_STRIP_REGEX.replace(withoutFences, " ")
}

private fun extractTags(text: String): List<String> {
    val scan = stripCodeForTagScan(text)
    val result = LinkedHashSet<String>()
    HASHTAG_REGEX.findAll(scan).forEach { match ->
        val tag = normalizeTagValue(match.groupValues[1])
        if (tag.isNotEmpty()) result.add(tag)
    }
    return result.toList()
}

private fun extractUrls(text: String): List<String> {
    val result = LinkedHashSet<String>()
    URL_REGEX.findAll(text).forEach { match ->
        val cleaned = trimUrlTrailing(match.value)
        if (cleaned.isNotEmpty()) result.add(cleaned)
    }
    return result.toList()
}

private fun trimUrlTrailing(url: String): String {
    var result = url
    while (result.isNotEmpty() && result.last() in URL_TRAILING_PUNCTUATION) {
        result = result.dropLast(1)
    }
    while (result.endsWith(")") && result.count { it == ')' } > result.count { it == '(' }) {
        result = result.dropLast(1)
    }
    while (result.endsWith("]") && result.count { it == ']' } > result.count { it == '[' }) {
        result = result.dropLast(1)
    }
    return result
}

private fun hostOf(url: String): String? {
    val candidate = if (
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
    ) {
        url
    } else {
        "https://$url"
    }
    val parsedHost = runCatching { URI(candidate).host }.getOrNull()
    val rawHost = parsedHost ?: candidate
        .substringAfter("://", "")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    return rawHost.removePrefix("www.").lowercase(Locale.US).takeIf { it.isNotBlank() }
}

private fun fallbackTitle(kind: CaptureKind, fenceLanguage: String?): String = when (kind) {
    CaptureKind.CODE_SNIPPET -> fenceLanguage?.let { "$it snippet" } ?: "Code snippet"
    CaptureKind.LINK -> "Link"
    CaptureKind.TASK -> "Untitled task"
    CaptureKind.VOICE_MEMO -> "Voice memo"
    CaptureKind.NOTE -> "Untitled note"
}

private fun deriveTitle(raw: String, kind: CaptureKind, urls: List<String>): String {
    val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
    var fenceLanguage: String? = null
    val candidate: String = if (kind == CaptureKind.CODE_SNIPPET) {
        val fenced = lines.any { it.startsWith("```") || it.startsWith("~~~") }
        if (fenced) {
            val opening = lines.firstOrNull { it.startsWith("```") || it.startsWith("~~~") }
            fenceLanguage = opening?.dropWhile { it == '`' || it == '~' }?.trim()?.takeIf { it.isNotEmpty() }
            lines.firstOrNull { !it.startsWith("```") && !it.startsWith("~~~") } ?: ""
        } else {
            lines.firstOrNull() ?: ""
        }
    } else {
        lines.firstOrNull() ?: ""
    }
    var title = cleanTitleCandidate(candidate, kind, urls)
    if (title.isEmpty()) {
        if (kind == CaptureKind.LINK) {
            val host = urls.firstOrNull()?.let { url -> hostOf(url) }
            if (!host.isNullOrEmpty()) title = host
        }
        if (title.isEmpty()) title = fallbackTitle(kind, fenceLanguage)
    }
    return truncateTitle(title)
}

private fun cleanTitleCandidate(line: String, kind: CaptureKind, urls: List<String>): String {
    var text = line.trim()
    text = BULLET_PREFIX_REGEX.replace(text, "")
    text = CHECKBOX_PREFIX_REGEX.replace(text, "")
    text = TODO_PREFIX_REGEX.replace(text, "")
    text = REMIND_PREFIX_REGEX.replace(text, "")
    text = HEADING_PREFIX_REGEX.replace(text, "")
    if (kind == CaptureKind.LINK) {
        var withoutUrls = text
        urls.forEach { url -> withoutUrls = withoutUrls.replace(url, " ") }
        withoutUrls = withoutUrls.trim(
            ' ', '-', ':', '|', ',', '.', ';', '!', '?', '(', ')', '[', ']', '\u2014', '\u2013',
        )
        text = if (withoutUrls.isNotEmpty()) withoutUrls else urls.firstOrNull()?.let { url -> hostOf(url) } ?: ""
    }
    text = HASHTAG_REGEX.replace(text, " ")
    return text.replace(WHITESPACE_REGEX, " ").trim()
}

private fun singleLine(text: String): String = text.replace(WHITESPACE_REGEX, " ").trim()

private fun truncateTitle(title: String): String {
    val collapsed = singleLine(title)
    if (collapsed.length <= SpatialQuickCaptureInbox.TITLE_MAX_CHARS) return collapsed
    val keep = (SpatialQuickCaptureInbox.TITLE_MAX_CHARS - 3).coerceAtLeast(1)
    return collapsed.take(keep).trimEnd() + "..."
}

private fun snippetOf(text: String, maxChars: Int): String {
    val collapsed = singleLine(text)
    if (collapsed.length <= maxChars) return collapsed
    val keep = (maxChars - 3).coerceAtLeast(1)
    return collapsed.take(keep).trimEnd() + "..."
}

private fun cleanOptional(value: String?): String? =
    value?.trim()?.takeIf { it.isNotEmpty() }

private fun yamlScalar(raw: String): String {
    val safe = raw.isNotEmpty() &&
        raw.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' || it == '/' } &&
        !raw.startsWith("-")
    if (safe) return raw
    val escaped = raw.replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

private fun formatIsoInstant(epochMs: Long): String =
    DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(epochMs))

private fun parseLocalDate(dateIso: String): LocalDate {
    val trimmed = dateIso.trim()
    require(trimmed.isNotEmpty()) { "Date must not be blank" }
    val parsed = if (trimmed.length == 10) {
        runCatching { LocalDate.parse(trimmed) }.getOrNull()
    } else {
        runCatching { Instant.parse(trimmed).atZone(ZoneOffset.UTC).toLocalDate() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(trimmed).atZoneSameInstant(ZoneOffset.UTC).toLocalDate() }.getOrNull()
    } ?: runCatching { LocalDate.parse(trimmed) }.getOrNull()
    return parsed ?: throw IllegalArgumentException("Invalid date: $dateIso")
}
