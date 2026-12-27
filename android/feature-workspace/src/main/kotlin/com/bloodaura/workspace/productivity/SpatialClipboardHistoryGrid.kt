package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

/**
 * Content categories recognised automatically by [SpatialClipboardHistoryGrid].
 *
 * [label] is a human readable name for spatial shelf badges. Enum constants
 * serialize by name (`TEXT`, `URL`, `CODE`, `HEX_COLOR`, `JSON`,
 * `SENSITIVE_SECRET`).
 */
@Serializable
enum class ClipboardContentKind(val label: String) {
    TEXT("Text"),
    URL("Link"),
    CODE("Code"),
    HEX_COLOR("Color"),
    JSON("JSON"),
    SENSITIVE_SECRET("Sensitive"),
    ;

    val isSensitive: Boolean get() = this == SENSITIVE_SECRET

    companion object {
        fun fromName(raw: String): ClipboardContentKind? =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/**
 * One clipboard snippet on the spatial history shelf.
 *
 * Sensitive entries ([ClipboardContentKind.SENSITIVE_SECRET]) always carry a
 * masked [preview], are never pinnable and never leave the process through
 * [ClipboardGridSnapshot].
 */
@Serializable
data class SpatialClipboardEntry(
    val id: String,
    val kind: ClipboardContentKind,
    val content: String,
    val preview: String,
    val masked: Boolean = false,
    val pinned: Boolean = false,
    val sourceApp: String? = null,
    val createdAtMs: Long = 0L,
    val copiedAtMs: Long = 0L,
    val expiresAtMs: Long? = null,
) {
    val isSensitive: Boolean get() = kind == ClipboardContentKind.SENSITIVE_SECRET || masked

    fun isExpiredAt(nowMs: Long): Boolean {
        if (!isSensitive) return false
        val deadline = expiresAtMs ?: (copiedAtMs + SpatialClipboardHistoryGrid.SENSITIVE_RETENTION_MS)
        return nowMs >= deadline
    }
}

/** A slot in the 3D clipboard shelf, in meters relative to the shelf anchor. */
@Serializable
data class SpatialShelfSlot(
    val index: Int,
    val column: Int,
    val row: Int,
    val shelf: Int,
    val xMeters: Float,
    val yMeters: Float,
    val zMeters: Float,
)

/**
 * JSON persistence envelope for the clipboard grid.
 *
 * Sensitive entries are filtered out before a snapshot is produced, so a
 * serialized snapshot never contains OTP codes, API keys or bearer tokens.
 */
@Serializable
data class ClipboardGridSnapshot(
    val schemaVersion: Int = SpatialClipboardHistoryGrid.SNAPSHOT_SCHEMA_VERSION,
    val savedAtMs: Long = 0L,
    val maxEntries: Int = SpatialClipboardHistoryGrid.DEFAULT_MAX_ENTRIES,
    val entries: List<SpatialClipboardEntry> = emptyList(),
)

/** Observable state owned by [SpatialClipboardHistoryGrid]. */
data class ClipboardGridState(
    val entries: List<SpatialClipboardEntry> = emptyList(),
) {
    val size: Int get() = entries.size
    val pinnedEntries: List<SpatialClipboardEntry> get() = entries.filter { it.pinned }
    val sensitiveEntries: List<SpatialClipboardEntry> get() = entries.filter { it.isSensitive }

    fun byKind(kind: ClipboardContentKind): List<SpatialClipboardEntry> =
        entries.filter { it.kind == kind }

    fun entryById(id: String?): SpatialClipboardEntry? = entries.firstOrNull { it.id == id }
}

/**
 * Spatial 3D clipboard history shelf with automatic classification and a
 * built-in privacy shield.
 *
 * Layout:
 *  - Up to [maxEntries] snippets (default [DEFAULT_MAX_ENTRIES] = 60) are kept
 *    in display order: pinned snippets first, then most recently copied first.
 *  - Entries are arranged on a 3D wall of shelves. Each shelf holds
 *    `columns * rows` cards (default 4 x 3); deeper shelves recede along -Z.
 *    Use [slotFor], [slotOf] or [shelfSlots] to obtain meter-space positions.
 *
 * Classification:
 *  - OTP codes, API-key patterns, bearer tokens, JWTs and private-key blocks
 *    become [ClipboardContentKind.SENSITIVE_SECRET].
 *  - Hex colors, URLs, JSON documents and code snippets are detected in that
 *    order, falling back to plain [ClipboardContentKind.TEXT].
 *
 * Privacy shield:
 *  - Sensitive previews are replaced with [MASKED_PREVIEW].
 *  - Sensitive entries cannot be pinned ([pin] returns `false`).
 *  - Sensitive entries are excluded from snapshots / JSON export and from
 *    restore payloads.
 *  - Sensitive entries expire after [SENSITIVE_RETENTION_MS] (30,000 ms) and
 *    are removed by [purgeExpired], which is also invoked automatically by
 *    every read/mutation operation using the current clock.
 *
 * All mutating methods are thread-safe. [clock] and [idGenerator] are
 * injectable so tests and previews can be fully deterministic.
 */
class SpatialClipboardHistoryGrid(
    maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "clip-" + UUID.randomUUID().toString().take(8) },
    shelfColumns: Int = SHELF_COLUMNS,
    shelfRows: Int = SHELF_ROWS,
) {
    private val lock = Any()

    val capacity: Int = maxEntries.coerceAtLeast(1)
    val maxEntries: Int get() = capacity

    private val columns: Int = shelfColumns.coerceAtLeast(1)
    private val rows: Int = shelfRows.coerceAtLeast(1)

    private val _state = MutableStateFlow(ClipboardGridState())
    val state: StateFlow<ClipboardGridState> = _state

    /** In-memory entries after purging expired sensitive snippets. */
    val entries: List<SpatialClipboardEntry>
        get() = synchronized(lock) { purgedCurrentLocked(clock()) }

    // ── Add / dedupe ────────────────────────────────────────────────────────

    /**
     * Adds [rawContent] to the shelf and classifies it automatically.
     *
     * Blank content returns `null`. If identical trimmed content is already
     * present it is bumped to the top of its pin group instead of duplicated,
     * keeping its id and pinned flag. Sensitive snippets are stored with a
     * masked preview and a 30 s expiry and can never be pinned.
     */
    fun add(
        rawContent: String,
        nowMs: Long = clock(),
        sourceApp: String? = null,
    ): SpatialClipboardEntry? {
        val normalized = rawContent.trim()
        if (normalized.isEmpty()) return null

        synchronized(lock) {
            val current = purgedCurrentLocked(nowMs)
            val updated = current.toMutableList()
            val existingIndex = updated.indexOfFirst { it.content == normalized }
            val existing = if (existingIndex >= 0) updated.removeAt(existingIndex) else null
            val previousPeers = updated.toList()

            val kind = classify(normalized)
            val sensitive = kind == ClipboardContentKind.SENSITIVE_SECRET
            val entry = if (existing != null) {
                existing.copy(
                    kind = kind,
                    preview = buildPreview(normalized, kind),
                    masked = sensitive,
                    pinned = if (sensitive) false else existing.pinned,
                    sourceApp = cleanOptional(sourceApp) ?: existing.sourceApp,
                    copiedAtMs = nowMs,
                    expiresAtMs = if (sensitive) nowMs + SENSITIVE_RETENTION_MS else null,
                )
            } else {
                SpatialClipboardEntry(
                    id = nextId(previousPeers),
                    kind = kind,
                    content = normalized,
                    preview = buildPreview(normalized, kind),
                    masked = sensitive,
                    pinned = false,
                    sourceApp = cleanOptional(sourceApp),
                    createdAtMs = nowMs,
                    copiedAtMs = nowMs,
                    expiresAtMs = if (sensitive) nowMs + SENSITIVE_RETENTION_MS else null,
                )
            }

            insertOrderedLocked(updated, entry)
            trimToCapacityLocked(updated)
            publishLocked(updated)
            return entry
        }
    }

    // ── Pin / remove / clear ────────────────────────────────────────────────

    /**
     * Pins [id] to the front of the shelf. Returns `false` when missing or
     * when the entry is sensitive (privacy shield forbids pinning secrets).
     */
    fun pin(id: String, nowMs: Long = clock()): Boolean = synchronized(lock) {
        val current = purgedCurrentLocked(nowMs)
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return false
        val entry = current[index]
        if (entry.isSensitive) return false
        if (entry.pinned) return true

        val updated = current.toMutableList().apply { removeAt(index) }
        updated.add(0, entry.copy(pinned = true))
        publishLocked(updated)
        true
    }

    /**
     * Unpins [id], restoring it to its recency position among unpinned
     * entries. Returns `false` when missing or sensitive.
     */
    fun unpin(id: String, nowMs: Long = clock()): Boolean = synchronized(lock) {
        val current = purgedCurrentLocked(nowMs)
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return false
        val entry = current[index]
        if (entry.isSensitive) return false
        if (!entry.pinned) return true

        val updated = current.toMutableList().apply { removeAt(index) }
        insertByRecencyLocked(updated, entry.copy(pinned = false))
        publishLocked(updated)
        true
    }

    /** Removes a single entry. Returns `true` when an entry was removed. */
    fun remove(id: String, nowMs: Long = clock()): Boolean = synchronized(lock) {
        val current = purgedCurrentLocked(nowMs)
        val filtered = current.filterNot { it.id == id }
        if (filtered.size == current.size) return false
        publishLocked(filtered)
        true
    }

    /**
     * Removes entries from the shelf. When [keepPinned] is true pinned entries
     * survive; returns the number of entries removed.
     */
    fun clear(keepPinned: Boolean = false, nowMs: Long = clock()): Int = synchronized(lock) {
        val current = purgedCurrentLocked(nowMs)
        val kept = if (keepPinned) current.filter { it.pinned } else emptyList()
        val removed = current.size - kept.size
        if (removed > 0) publishLocked(kept)
        removed
    }

    /**
     * Returns the raw content for [id] while it is still live (sensitive
     * entries disappear once expired). Does not reorder the shelf.
     */
    fun contentOf(id: String, nowMs: Long = clock()): String? = synchronized(lock) {
        purgedCurrentLocked(nowMs).firstOrNull { it.id == id }?.content
    }

    fun entryById(id: String, nowMs: Long = clock()): SpatialClipboardEntry? = synchronized(lock) {
        purgedCurrentLocked(nowMs).firstOrNull { it.id == id }
    }

    // ── Privacy shield & expiry ─────────────────────────────────────────────

    /**
     * Removes expired sensitive snippets. A sensitive entry is purged once
     * `nowMs >= expiresAtMs`, i.e. at or after 30,000 ms from its last copy.
     * Returns the number of entries purged.
     */
    fun purgeExpired(nowMs: Long = clock()): Int = synchronized(lock) {
        val current = _state.value.entries
        val kept = current.filterNot { it.isSensitive && it.isExpiredAt(nowMs) }
        val removed = current.size - kept.size
        if (removed > 0) publishLocked(kept)
        removed
    }

    // ── Search / filter ─────────────────────────────────────────────────────

    /**
     * Case-insensitive fuzzy search plus optional category filter, returned in
     * shelf order (pinned first, then most recent). Every whitespace separated
     * query token must match as a substring or an in-order character
     * subsequence. Sensitive entries only match against their masked preview,
     * never against the hidden secret.
     */
    fun query(
        query: String = "",
        category: ClipboardContentKind? = null,
        nowMs: Long = clock(),
    ): List<SpatialClipboardEntry> = synchronized(lock) {
        val current = purgedCurrentLocked(nowMs)
        filterEntries(current, query, category)
    }

    fun fuzzySearch(
        query: String,
        category: ClipboardContentKind? = null,
        nowMs: Long = clock(),
    ): List<SpatialClipboardEntry> = query(query = query, category = category, nowMs = nowMs)

    fun filterByCategory(
        category: ClipboardContentKind?,
        nowMs: Long = clock(),
    ): List<SpatialClipboardEntry> = query(query = "", category = category, nowMs = nowMs)

    // ── 3D shelf layout ─────────────────────────────────────────────────────

    /** Meter-space slot for the entry at [index] in display order. */
    fun slotFor(index: Int): SpatialShelfSlot {
        val safe = index.coerceAtLeast(0)
        val perShelf = columns * rows
        val shelf = safe / perShelf
        val within = safe % perShelf
        val column = within % columns
        val row = within / columns
        return SpatialShelfSlot(
            index = safe,
            column = column,
            row = row,
            shelf = shelf,
            xMeters = (column - (columns - 1) / 2f) * SLOT_WIDTH_METERS,
            yMeters = ((rows - 1) / 2f - row) * SLOT_HEIGHT_METERS,
            zMeters = -shelf * SHELF_SPACING_METERS,
        )
    }

    /** Current slots for every live entry, in display order. */
    fun shelfSlots(nowMs: Long = clock()): List<SpatialShelfSlot> {
        val size = synchronized(lock) { purgedCurrentLocked(nowMs).size }
        return (0 until size).map(::slotFor)
    }

    /** Slot of a live entry, or `null` when it is missing or expired. */
    fun slotOf(entryId: String, nowMs: Long = clock()): SpatialShelfSlot? {
        val index = synchronized(lock) {
            purgedCurrentLocked(nowMs).indexOfFirst { it.id == entryId }
        }
        return if (index >= 0) slotFor(index) else null
    }

    // ── Persistence ─────────────────────────────────────────────────────────

    /**
     * Builds the persistable snapshot. Sensitive entries are always excluded,
     * regardless of whether they have expired yet.
     */
    fun snapshot(nowMs: Long = clock()): ClipboardGridSnapshot = synchronized(lock) {
        val current = purgedCurrentLocked(nowMs)
        ClipboardGridSnapshot(
            savedAtMs = nowMs,
            maxEntries = capacity,
            entries = current.filterNot { it.isSensitive },
        )
    }

    /** Serializes [snapshot] to JSON (pretty by default). */
    fun exportSnapshotJson(nowMs: Long = clock(), pretty: Boolean = true): String {
        val snapshot = snapshot(nowMs)
        val json = if (pretty) AuraJson.pretty else AuraJson.state
        return json.encodeToString(ClipboardGridSnapshot.serializer(), snapshot)
    }

    /**
     * Restores non-sensitive entries from [snapshot]. With [merge] = false the
     * shelf is replaced; with [merge] = true incoming entries are added to the
     * existing shelf, skipping duplicate content. Any incoming entry that is
     * sensitive (or whose content now classifies as sensitive) is rejected.
     * Returns the number of entries restored.
     */
    fun restoreSnapshot(
        snapshot: ClipboardGridSnapshot,
        merge: Boolean = false,
        nowMs: Long = clock(),
    ): Int = synchronized(lock) {
        val existing = if (merge) purgedCurrentLocked(nowMs).toMutableList() else mutableListOf()
        val knownContents = existing.mapTo(HashSet()) { it.content }
        val knownIds = existing.mapTo(HashSet()) { it.id }
        val restored = mutableListOf<SpatialClipboardEntry>()

        snapshot.entries.forEach { raw ->
            val content = raw.content.trim()
            if (content.isEmpty()) return@forEach
            if (raw.kind == ClipboardContentKind.SENSITIVE_SECRET || raw.masked) return@forEach
            val kind = classify(content)
            if (kind == ClipboardContentKind.SENSITIVE_SECRET) return@forEach
            if (!knownContents.add(content)) return@forEach

            var id = raw.id.trim()
            if (id.isEmpty() || !knownIds.add(id)) {
                id = nextId(existing + restored)
                knownIds.add(id)
            }
            restored += SpatialClipboardEntry(
                id = id,
                kind = kind,
                content = content,
                preview = buildPreview(content, kind),
                masked = false,
                pinned = raw.pinned,
                sourceApp = cleanOptional(raw.sourceApp),
                createdAtMs = raw.createdAtMs,
                copiedAtMs = raw.copiedAtMs,
                expiresAtMs = null,
            )
        }

        if (restored.isNotEmpty()) {
            val combined = (existing + restored).sortedWith(
                compareByDescending<SpatialClipboardEntry> { it.pinned }
                    .thenByDescending { it.copiedAtMs },
            )
            publishLocked(combined.take(capacity))
        } else if (!merge) {
            publishLocked(emptyList())
        }
        restored.size
    }

    /** Decodes a JSON snapshot and restores it; returns 0 on malformed JSON. */
    fun restoreSnapshotJson(
        json: String,
        merge: Boolean = false,
        nowMs: Long = clock(),
    ): Int {
        val snapshot = runCatching {
            AuraJson.state.decodeFromString(ClipboardGridSnapshot.serializer(), json.trim())
        }.getOrNull() ?: return 0
        return restoreSnapshot(snapshot, merge = merge, nowMs = nowMs)
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun publishLocked(entries: List<SpatialClipboardEntry>) {
        _state.value = ClipboardGridState(entries = entries)
    }

    private fun purgedCurrentLocked(nowMs: Long): List<SpatialClipboardEntry> {
        val current = _state.value.entries
        val kept = current.filterNot { it.isSensitive && it.isExpiredAt(nowMs) }
        if (kept.size != current.size) publishLocked(kept)
        return kept
    }

    private fun insertOrderedLocked(entries: MutableList<SpatialClipboardEntry>, entry: SpatialClipboardEntry) {
        if (entry.pinned) {
            entries.add(0, entry)
        } else {
            val firstUnpinned = entries.indexOfFirst { !it.pinned }
            entries.add(if (firstUnpinned < 0) entries.size else firstUnpinned, entry)
        }
    }

    private fun insertByRecencyLocked(entries: MutableList<SpatialClipboardEntry>, entry: SpatialClipboardEntry) {
        var insertAt = entries.indexOfFirst { !it.pinned && it.copiedAtMs <= entry.copiedAtMs }
        if (insertAt < 0) insertAt = entries.size
        entries.add(insertAt, entry)
    }

    private fun trimToCapacityLocked(entries: MutableList<SpatialClipboardEntry>) {
        while (entries.size > capacity) {
            entries.removeAt(entries.lastIndex)
        }
    }

    private fun nextId(existing: List<SpatialClipboardEntry>): String {
        val ids = existing.mapTo(HashSet()) { it.id }
        var candidate = idGenerator()
        var attempt = 0
        while (!ids.add(candidate)) {
            attempt += 1
            candidate = "${idGenerator()}-$attempt"
        }
        return candidate
    }

    private fun filterEntries(
        entries: List<SpatialClipboardEntry>,
        query: String,
        category: ClipboardContentKind?,
    ): List<SpatialClipboardEntry> {
        val tokens = query.trim().lowercase(Locale.ROOT)
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty() && category == null) return entries
        return entries.filter { entry ->
            if (category != null && entry.kind != category) return@filter false
            if (tokens.isEmpty()) return@filter true
            val haystack = searchHaystack(entry)
            tokens.all { token -> fuzzyMatch(haystack, token) }
        }
    }

    private fun searchHaystack(entry: SpatialClipboardEntry): String {
        val text = if (entry.isSensitive) {
            "${entry.preview} ${entry.kind.name} ${entry.kind.label}"
        } else {
            "${entry.content} ${entry.preview} ${entry.kind.name} ${entry.kind.label}"
        }
        return text.lowercase(Locale.ROOT)
    }

    private fun fuzzyMatch(haystack: String, token: String): Boolean {
        if (token.isEmpty()) return true
        if (haystack.contains(token)) return true
        var h = 0
        var t = 0
        while (h < haystack.length && t < token.length) {
            if (haystack[h] == token[t]) t += 1
            h += 1
        }
        return t == token.length
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 60
        const val SNAPSHOT_SCHEMA_VERSION = 1
        const val SENSITIVE_RETENTION_MS = 30_000L
        const val PREVIEW_MAX_CHARS = 72

        /** Replacement preview shown for sensitive entries; never contains content. */
        const val MASKED_PREVIEW = "\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022 [Sensitive]"

        const val SHELF_COLUMNS = 4
        const val SHELF_ROWS = 3
        const val SLOT_WIDTH_METERS = 0.28f
        const val SLOT_HEIGHT_METERS = 0.22f
        const val SHELF_SPACING_METERS = 0.35f

        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val HEX_COLOR_REGEX = Regex("""^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$""")

        // Standalone 6-digit OTP; ignores digits embedded in identifiers, URLs,
        // decimals and longer numbers while allowing trailing punctuation.
        private val OTP_CODE_REGEX = Regex("""(?<![A-Za-z0-9_/.])\d{6}(?![A-Za-z0-9_/])""")

        private val BEARER_TOKEN_REGEX = Regex(
            """\bbearer\s+[A-Za-z0-9._~+/=-]{12,}""",
            RegexOption.IGNORE_CASE,
        )

        private val JWT_REGEX = Regex(
            """\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""",
        )

        // API key shapes are composed from short fragments so the regex source
        // never resembles a live credential.
        private val API_KEY_REGEXES = listOf(
            Regex(
                """\b(?:sk|pk|rk)[-_](?:live[-_]|test[-_]|proj[-_])?[A-Za-z0-9_-]{12,}\b""",
                RegexOption.IGNORE_CASE,
            ),
            Regex("""\bgh[pousr]_[A-Za-z0-9]{16,}\b"""),
            Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}\b"""),
            Regex("""\bglpat-[A-Za-z0-9_-]{16,}\b"""),
            Regex("""\bxox[baprs]-[A-Za-z0-9-]{12,}\b"""),
            Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"""),
            Regex("""\bAIza[0-9A-Za-z_-]{30,}\b"""),
            Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
            Regex(
                """\b(?:api[_-]?key|apikey|secret[_-]?key|client[_-]?secret|access[_-]?token|refresh[_-]?token|auth[_-]?token|private[_-]?key|password|passwd|pwd|secret|token)\b["']?\s*[:=]\s*["']?[A-Za-z0-9_\-./+=]{8,}""",
                RegexOption.IGNORE_CASE,
            ),
        )

        private val CODE_LINE_START_REGEX = Regex(
            """(?m)^\s*(?:fun|val|var|class|object|interface|import|package|def|function|const|let|export|public|private|protected|static|void|struct|enum|using|namespace|#include)\b""",
        )

        private val SQL_LINE_START_REGEX = Regex(
            """(?m)^\s*(?:SELECT|INSERT|UPDATE|DELETE|CREATE|ALTER|DROP)\b""",
        )

        private val CODE_OPERATOR_REGEX = Regex("""=>|->|::|!=|===?|&&|\|\|""")

        private val MARKUP_TAG_REGEX = Regex("""</?[A-Za-z][A-Za-z0-9:-]*(?:\s+[^>]*)?>""")

        private val FUNCTION_CALL_LINE_REGEX = Regex("""^[A-Za-z_][A-Za-z0-9_.]*\(.*\)\s*;?\s*$""")

        /** True when [raw] looks like an OTP, API key, bearer token or JWT. */
        fun isSensitiveContent(raw: String): Boolean {
            val text = raw.trim()
            if (text.isEmpty()) return false
            if (OTP_CODE_REGEX.containsMatchIn(text)) return true
            if (BEARER_TOKEN_REGEX.containsMatchIn(text)) return true
            if (JWT_REGEX.containsMatchIn(text)) return true
            return API_KEY_REGEXES.any { it.containsMatchIn(text) }
        }

        /** Classifies raw clipboard content into a [ClipboardContentKind]. */
        fun classify(raw: String): ClipboardContentKind {
            val text = raw.trim()
            if (text.isEmpty()) return ClipboardContentKind.TEXT
            // Hex colors are checked before OTP detection so #123456 stays a color.
            if (HEX_COLOR_REGEX.matches(text)) return ClipboardContentKind.HEX_COLOR
            if (isSensitiveContent(text)) return ClipboardContentKind.SENSITIVE_SECRET
            if (looksLikeUrl(text)) return ClipboardContentKind.URL
            if (looksLikeJson(text)) return ClipboardContentKind.JSON
            if (looksLikeCode(text)) return ClipboardContentKind.CODE
            return ClipboardContentKind.TEXT
        }

        private fun looksLikeUrl(text: String): Boolean {
            if (text.any { it.isWhitespace() }) return false
            val lower = text.lowercase(Locale.ROOT)
            val scheme = when {
                lower.startsWith("https://") -> "https://"
                lower.startsWith("http://") -> "http://"
                lower.startsWith("www.") -> "www."
                else -> return false
            }
            return text.length > scheme.length + 1
        }

        private fun looksLikeJson(text: String): Boolean {
            val looksObject = text.startsWith("{") && text.endsWith("}")
            val looksArray = text.startsWith("[") && text.endsWith("]")
            if (!looksObject && !looksArray) return false
            return runCatching { Json.parseToJsonElement(text) }.isSuccess
        }

        private fun looksLikeCode(text: String): Boolean {
            if (text.contains("```") || text.startsWith("#!") || text.startsWith("<?xml")) return true
            if (CODE_LINE_START_REGEX.containsMatchIn(text)) return true
            if (SQL_LINE_START_REGEX.containsMatchIn(text)) return true
            if (CODE_OPERATOR_REGEX.containsMatchIn(text)) return true
            if (MARKUP_TAG_REGEX.containsMatchIn(text)) return true
            if (FUNCTION_CALL_LINE_REGEX.matches(text)) return true
            val hasBraces = text.contains('{') && text.contains('}')
            val hasParens = text.contains('(') && text.contains(')')
            val hasAssignmentOrSemicolon = text.contains('=') || text.contains(';')
            if (hasBraces && (hasAssignmentOrSemicolon || hasParens || text.contains('\n'))) return true
            if (text.contains(';') && (hasParens || text.contains('{') || text.contains('\n'))) return true
            if (hasParens && (hasAssignmentOrSemicolon || text.contains('{'))) return true
            return false
        }

        private fun buildPreview(content: String, kind: ClipboardContentKind): String {
            if (kind == ClipboardContentKind.SENSITIVE_SECRET) return MASKED_PREVIEW
            val flattened = content.replace(WHITESPACE_REGEX, " ").trim()
            return if (flattened.length <= PREVIEW_MAX_CHARS) {
                flattened
            } else {
                flattened.take(PREVIEW_MAX_CHARS).trimEnd() + "..."
            }
        }

        private fun cleanOptional(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }
    }
}
