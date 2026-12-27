package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

// ── Unified diff model ─────────────────────────────────────────────────────

/** Kind of a single line inside a unified diff hunk. */
enum class DiffLineKind { CONTEXT, ADDED, REMOVED }

/**
 * One line in a unified diff hunk.
 *
 * [oldLineNumber] is null for pure additions and [newLineNumber] is null for
 * pure deletions. [noNewlineAtEnd] is set when the line was immediately
 * followed by `\ No newline at end of file`.
 */
data class DiffLine(
    val kind: DiffLineKind,
    val text: String,
    val oldLineNumber: Int? = null,
    val newLineNumber: Int? = null,
    val noNewlineAtEnd: Boolean = false,
) {
    val content: String get() = text
    val type: DiffLineKind get() = kind

    val isAdded: Boolean get() = kind == DiffLineKind.ADDED
    val isRemoved: Boolean get() = kind == DiffLineKind.REMOVED
    val isContext: Boolean get() = kind == DiffLineKind.CONTEXT
}

/**
 * One `@@ -oldStart,oldCount +newStart,newCount @@ section` block.
 */
data class DiffHunk(
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val lines: List<DiffLine> = emptyList(),
    val sectionHeading: String = "",
    val oldNoNewline: Boolean = false,
    val newNoNewline: Boolean = false,
) {
    val section: String get() = sectionHeading
    val additions: Int get() = lines.count { it.kind == DiffLineKind.ADDED }
    val deletions: Int get() = lines.count { it.kind == DiffLineKind.REMOVED }
    val changedLines: Int get() = additions + deletions

    val header: String
        get() {
            val base = "@@ -$oldStart,$oldCount +$newStart,$newCount @@"
            return if (sectionHeading.isBlank()) base else "$base $sectionHeading"
        }
}

/** High-level change classification for a file in a git diff. */
enum class FileChangeKind { MODIFIED, ADDED, DELETED, RENAMED, COPIED }

/**
 * Parsed representation of one file entry in a git diff.
 *
 * [oldPath] / [newPath] are normalized without the `a/` / `b/` git prefixes and
 * are null for added / deleted files respectively.
 */
data class DiffFile(
    val oldPath: String?,
    val newPath: String?,
    val changeKind: FileChangeKind,
    val isBinary: Boolean = false,
    val hunks: List<DiffHunk> = emptyList(),
    val oldMode: String? = null,
    val newMode: String? = null,
    val similarityIndex: Int? = null,
    val binaryNotice: String? = null,
    val isNew: Boolean = changeKind == FileChangeKind.ADDED,
    val isDeleted: Boolean = changeKind == FileChangeKind.DELETED,
    val isRenamed: Boolean = changeKind == FileChangeKind.RENAMED,
    val isCopied: Boolean = changeKind == FileChangeKind.COPIED,
) {
    /** Preferred label to show in UI / review comments. */
    val displayPath: String get() = newPath ?: oldPath ?: ""

    val additions: Int get() = hunks.sumOf { it.additions }
    val deletions: Int get() = hunks.sumOf { it.deletions }
    val changedLines: Int get() = additions + deletions

    val hasHunks: Boolean get() = hunks.isNotEmpty()
    val oldNoNewlineAtEnd: Boolean get() = hunks.any { it.oldNoNewline }
    val newNoNewlineAtEnd: Boolean get() = hunks.any { it.newNoNewline }
}

/** Result of parsing a complete (possibly multi-file) git diff. */
data class ParsedDiff(
    val files: List<DiffFile> = emptyList(),
    val raw: String = "",
) {
    val fileCount: Int get() = files.size
    val totalAdditions: Int get() = files.sumOf { it.additions }
    val totalDeletions: Int get() = files.sumOf { it.deletions }
    val totalChangedLines: Int get() = totalAdditions + totalDeletions
    val isEmpty: Boolean get() = files.isEmpty()
    val binaryFiles: List<DiffFile> get() = files.filter { it.isBinary }

    companion object {
        val EMPTY: ParsedDiff = ParsedDiff()
    }
}

// ── Unified diff parser ────────────────────────────────────────────────────

/**
 * Parser for unified / `git diff` output. Handles multi-file diffs, extended
 * git headers (rename / copy / mode / similarity), binary notices, new and
 * deleted files, section headings, and `\ No newline at end of file` markers.
 */
object UnifiedDiffParser {

    private val HUNK_HEADER = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)$""")

    fun parse(diffText: String): ParsedDiff {
        if (diffText.isBlank()) return ParsedDiff(emptyList(), diffText)
        val lines = diffText.split('\n').map { if (it.endsWith("\r")) it.dropLast(1) else it }
        val files = mutableListOf<DiffFile>()
        var current: FileBuilder? = null

        fun flush() {
            current?.let { files += it.build() }
            current = null
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]

            if (line.startsWith("diff --git ")) {
                flush()
                val builder = FileBuilder()
                val paths = parseGitHeaderPaths(line.removePrefix("diff --git ").trim())
                builder.oldPath = paths.first
                builder.newPath = paths.second
                builder.gitHeaderSeen = true
                current = builder
                i++
                continue
            }

            if (line.startsWith("--- ")) {
                // A `--- ` after hunks (or after an explicit prior header) starts
                // a new plain unified-diff file; otherwise it belongs to the
                // current `diff --git` file.
                val builder: FileBuilder
                val existing = current
                if (existing == null || existing.hunks.isNotEmpty() || existing.minusHeaderSeen) {
                    flush()
                    builder = FileBuilder()
                    current = builder
                } else {
                    builder = existing
                }
                builder.oldPath = parseFileHeaderPath(line.removePrefix("--- "), isOld = true)
                builder.minusHeaderSeen = true
                if (i + 1 < lines.size && lines[i + 1].startsWith("+++ ")) {
                    builder.newPath = parseFileHeaderPath(lines[i + 1].removePrefix("+++ "), isOld = false)
                    builder.plusHeaderSeen = true
                    i += 2
                } else {
                    i += 1
                }
                continue
            }

            val builder = current
            if (builder == null) {
                i++
                continue
            }

            if (line.startsWith("@@")) {
                val match = HUNK_HEADER.matchEntire(line)
                if (match != null) {
                    val oldStart = match.groupValues[1].toIntOrNull() ?: 0
                    val oldCount = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
                    val newStart = match.groupValues[3].toIntOrNull() ?: 0
                    val newCount = match.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
                    val section = match.groupValues[5].trim()
                    val result = parseHunkBody(lines, i + 1, oldStart, oldCount, newStart, newCount, section)
                    builder.hunks += result.hunk
                    i = result.nextIndex
                    continue
                }
            }

            when {
                line.startsWith("new file mode ") -> {
                    builder.isNew = true
                    builder.newMode = line.removePrefix("new file mode ").trim()
                }
                line.startsWith("deleted file mode ") -> {
                    builder.isDeleted = true
                    builder.oldMode = line.removePrefix("deleted file mode ").trim()
                }
                line.startsWith("old mode ") -> builder.oldMode = line.removePrefix("old mode ").trim()
                line.startsWith("new mode ") -> builder.newMode = line.removePrefix("new mode ").trim()
                line.startsWith("similarity index ") -> {
                    builder.similarityIndex = line.removePrefix("similarity index ").trim()
                        .removeSuffix("%").toIntOrNull()
                }
                line.startsWith("rename from ") -> {
                    builder.oldPath = decodePathToken(line.removePrefix("rename from ").trim())
                    builder.renamed = true
                }
                line.startsWith("rename to ") -> {
                    builder.newPath = decodePathToken(line.removePrefix("rename to ").trim())
                    builder.renamed = true
                }
                line.startsWith("copy from ") -> {
                    builder.oldPath = decodePathToken(line.removePrefix("copy from ").trim())
                    builder.copied = true
                }
                line.startsWith("copy to ") -> {
                    builder.newPath = decodePathToken(line.removePrefix("copy to ").trim())
                    builder.copied = true
                }
                line.startsWith("Binary files ") && line.endsWith(" differ") -> {
                    builder.isBinary = true
                    builder.binaryNotice = line
                }
                line.startsWith("GIT binary patch") -> {
                    builder.isBinary = true
                    builder.binaryNotice = builder.binaryNotice ?: "GIT binary patch"
                    i++
                    while (i < lines.size && !lines[i].startsWith("diff --git ")) i++
                    continue
                }
            }
            i++
        }
        flush()
        return ParsedDiff(files, diffText)
    }

    private data class HunkParseResult(val hunk: DiffHunk, val nextIndex: Int)

    private fun parseHunkBody(
        lines: List<String>,
        startIndex: Int,
        oldStart: Int,
        oldCount: Int,
        newStart: Int,
        newCount: Int,
        section: String,
    ): HunkParseResult {
        val parsed = ArrayList<DiffLine>()
        var oldRemaining = oldCount
        var newRemaining = newCount
        var oldLine = oldStart
        var newLine = newStart
        var oldNoNewline = false
        var newNoNewline = false
        var i = startIndex

        while (i < lines.size) {
            val line = lines[i]

            if (isNoNewlineMarker(line)) {
                if (parsed.isNotEmpty()) {
                    val last = parsed.removeAt(parsed.size - 1)
                    parsed += last.copy(noNewlineAtEnd = true)
                    when (last.kind) {
                        DiffLineKind.REMOVED -> oldNoNewline = true
                        DiffLineKind.ADDED -> newNoNewline = true
                        DiffLineKind.CONTEXT -> {
                            oldNoNewline = true
                            newNoNewline = true
                        }
                    }
                }
                i++
                continue
            }

            if (oldRemaining <= 0 && newRemaining <= 0) break
            if (line.startsWith("diff --git ") || line.startsWith("@@ ")) break

            val diffLine: DiffLine = when {
                line.startsWith("+") -> {
                    val dl = DiffLine(
                        kind = DiffLineKind.ADDED,
                        text = line.substring(1),
                        oldLineNumber = null,
                        newLineNumber = newLine,
                    )
                    newLine++
                    newRemaining--
                    dl
                }
                line.startsWith("-") -> {
                    val dl = DiffLine(
                        kind = DiffLineKind.REMOVED,
                        text = line.substring(1),
                        oldLineNumber = oldLine,
                        newLineNumber = null,
                    )
                    oldLine++
                    oldRemaining--
                    dl
                }
                line.startsWith(" ") -> {
                    val dl = DiffLine(
                        kind = DiffLineKind.CONTEXT,
                        text = line.substring(1),
                        oldLineNumber = oldLine,
                        newLineNumber = newLine,
                    )
                    oldLine++
                    newLine++
                    oldRemaining--
                    newRemaining--
                    dl
                }
                line.isEmpty() -> {
                    // Tolerate a stripped blank context line.
                    val dl = DiffLine(
                        kind = DiffLineKind.CONTEXT,
                        text = "",
                        oldLineNumber = oldLine,
                        newLineNumber = newLine,
                    )
                    oldLine++
                    newLine++
                    oldRemaining--
                    newRemaining--
                    dl
                }
                else -> break
            }
            parsed += diffLine
            i++
        }

        return HunkParseResult(
            hunk = DiffHunk(
                oldStart = oldStart,
                oldCount = oldCount,
                newStart = newStart,
                newCount = newCount,
                lines = parsed.toList(),
                sectionHeading = section,
                oldNoNewline = oldNoNewline,
                newNoNewline = newNoNewline,
            ),
            nextIndex = i,
        )
    }

    private fun isNoNewlineMarker(line: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.startsWith("\\") && trimmed.contains("No newline at end of file")
    }

    private fun parseGitHeaderPaths(rest: String): Pair<String?, String?> {
        if (rest.startsWith("\"")) {
            val tokens = tokenizeGitTokens(rest)
            val first = tokens.getOrNull(0)?.let { stripGitPrefix(decodeQuoted(it)) }
            val second = tokens.getOrNull(1)?.let { stripGitPrefix(decodeQuoted(it)) }
            if (first != null && second != null) return first to second
        }
        // Unquoted: split on the ` b/` separator. Prefer the first occurrence
        // that leaves a plausible b/ path.
        val separator = rest.indexOf(" b/")
        if (separator > 0) {
            val oldRaw = rest.substring(0, separator).trim()
            val newRaw = rest.substring(separator + 1).trim()
            return stripGitPrefix(decodePathToken(oldRaw)) to stripGitPrefix(decodePathToken(newRaw))
        }
        val tokens = rest.trim().split(Regex("\\s+"), limit = 2)
        if (tokens.size == 2) {
            return stripGitPrefix(decodePathToken(tokens[0])) to stripGitPrefix(decodePathToken(tokens[1]))
        }
        return null to null
    }

    private fun tokenizeGitTokens(input: String): List<String> {
        val result = mutableListOf<String>()
        var i = 0
        while (i < input.length) {
            while (i < input.length && input[i].isWhitespace()) i++
            if (i >= input.length) break
            if (input[i] == '"') {
                val start = i
                i++
                while (i < input.length) {
                    if (input[i] == '\\') {
                        i += 2
                    } else if (input[i] == '"') {
                        i++
                        break
                    } else {
                        i++
                    }
                }
                result += input.substring(start, i.coerceAtMost(input.length))
            } else {
                val start = i
                while (i < input.length && !input[i].isWhitespace()) i++
                result += input.substring(start, i)
            }
        }
        return result
    }

    private fun parseFileHeaderPath(raw: String, isOld: Boolean): String? {
        val withoutTimestamp = raw.substringBefore('\t').trim()
        val token = if (withoutTimestamp.startsWith("\"")) {
            decodeQuoted(withoutTimestamp)
        } else {
            withoutTimestamp
        }
        if (token == "/dev/null") return null
        val decoded = decodePathToken(token)
        return if (isOld) {
            if (decoded.startsWith("a/")) decoded.substring(2) else decoded
        } else {
            if (decoded.startsWith("b/")) decoded.substring(2) else decoded
        }
    }

    private fun stripGitPrefix(path: String): String {
        return if (path.startsWith("a/") || path.startsWith("b/")) path.substring(2) else path
    }

    private fun decodePathToken(token: String): String {
        return if (token.startsWith("\"") && token.endsWith("\"") && token.length >= 2) {
            decodeQuoted(token)
        } else {
            token
        }
    }

    private fun decodeQuoted(quoted: String): String {
        if (quoted.length < 2 || quoted.first() != '"') return quoted
        val end = if (quoted.endsWith("\"")) quoted.length - 1 else quoted.length
        val sb = StringBuilder()
        var i = 1
        while (i < end) {
            val c = quoted[i]
            if (c != '\\') {
                sb.append(c)
                i++
                continue
            }
            i++
            if (i >= end) break
            val esc = quoted[i]
            when (esc) {
                'n' -> sb.append('\n')
                't' -> sb.append('\t')
                'r' -> sb.append('\r')
                '\\' -> sb.append('\\')
                '"' -> sb.append('"')
                in '0'..'7' -> {
                    var value = esc - '0'
                    var digits = 1
                    while (digits < 3 && i + 1 < end && quoted[i + 1] in '0'..'7') {
                        i++
                        value = value * 8 + (quoted[i] - '0')
                        digits++
                    }
                    sb.append(value.toChar())
                }
                else -> sb.append(esc)
            }
            i++
        }
        return sb.toString()
    }

    private class FileBuilder {
        var oldPath: String? = null
        var newPath: String? = null
        var minusHeaderSeen: Boolean = false
        var plusHeaderSeen: Boolean = false
        var gitHeaderSeen: Boolean = false
        var isNew: Boolean = false
        var isDeleted: Boolean = false
        var renamed: Boolean = false
        var copied: Boolean = false
        var isBinary: Boolean = false
        var oldMode: String? = null
        var newMode: String? = null
        var similarityIndex: Int? = null
        var binaryNotice: String? = null
        val hunks = mutableListOf<DiffHunk>()

        fun build(): DiffFile {
            val rawOld = oldPath?.takeUnless { it == "/dev/null" }
            val rawNew = newPath?.takeUnless { it == "/dev/null" }
            val resolvedOld = if (isNew) null else rawOld
            val resolvedNew = if (isDeleted) null else rawNew
            val kind = when {
                copied -> FileChangeKind.COPIED
                renamed -> FileChangeKind.RENAMED
                isNew || (resolvedOld == null && resolvedNew != null) -> FileChangeKind.ADDED
                isDeleted || (resolvedNew == null && resolvedOld != null) -> FileChangeKind.DELETED
                else -> FileChangeKind.MODIFIED
            }
            return DiffFile(
                oldPath = resolvedOld,
                newPath = resolvedNew,
                changeKind = kind,
                isBinary = isBinary,
                hunks = hunks.toList(),
                oldMode = oldMode,
                newMode = newMode,
                similarityIndex = similarityIndex,
                binaryNotice = binaryNotice,
            )
        }
    }
}

// ── Side-by-side alignment + intra-line diff ───────────────────────────────

/** A contiguous run of characters in a line, flagged as changed or unchanged. */
data class InlineDiffSpan(
    val text: String,
    val isChanged: Boolean,
) {
    val changed: Boolean get() = isChanged
    val isUnchanged: Boolean get() = !isChanged
}

/** Paired intra-line diff spans for an old (left) and new (right) line. */
data class InlineDiff(
    val oldSpans: List<InlineDiffSpan>,
    val newSpans: List<InlineDiffSpan>,
) {
    val hasChanges: Boolean get() = oldSpans.any { it.isChanged } || newSpans.any { it.isChanged }
    val oldChangedText: String get() = oldSpans.filter { it.isChanged }.joinToString("") { it.text }
    val newChangedText: String get() = newSpans.filter { it.isChanged }.joinToString("") { it.text }
}

private const val MAX_INTRALINE_DP_CELLS: Long = 1_500_000L

private class SpanBuilder {
    private val spans = mutableListOf<InlineDiffSpan>()
    private val current = StringBuilder()
    private var currentChanged: Boolean? = null

    fun append(chunk: String, changed: Boolean) {
        if (chunk.isEmpty()) return
        if (currentChanged == changed) {
            current.append(chunk)
        } else {
            flush()
            currentChanged = changed
            current.append(chunk)
        }
    }

    private fun flush() {
        val flag = currentChanged
        if (flag != null && current.isNotEmpty()) {
            spans += InlineDiffSpan(current.toString(), flag)
        }
        current.setLength(0)
    }

    fun build(): List<InlineDiffSpan> {
        flush()
        return spans.toList()
    }
}

private fun unchangedSpans(text: String): List<InlineDiffSpan> =
    if (text.isEmpty()) emptyList() else listOf(InlineDiffSpan(text, isChanged = false))

private fun changedSpans(text: String): List<InlineDiffSpan> =
    if (text.isEmpty()) emptyList() else listOf(InlineDiffSpan(text, isChanged = true))

/**
 * Character-level LCS diff for a paired removed/added line. Adjacent changed
 * characters are coalesced into token spans so the UI can highlight the exact
 * modified words/punctuation inside a line.
 */
fun computeInlineDiff(oldText: String, newText: String): InlineDiff {
    if (oldText == newText) {
        return InlineDiff(unchangedSpans(oldText), unchangedSpans(newText))
    }
    if (oldText.isEmpty() || newText.isEmpty()) {
        return InlineDiff(changedSpans(oldText), changedSpans(newText))
    }
    val oldLen = oldText.length
    val newLen = newText.length
    if (oldLen.toLong() * newLen.toLong() > MAX_INTRALINE_DP_CELLS) {
        return InlineDiff(changedSpans(oldText), changedSpans(newText))
    }

    // dp[i][j] = LCS length of oldText[i..] and newText[j..].
    val dp = Array(oldLen + 1) { IntArray(newLen + 1) }
    for (i in oldLen - 1 downTo 0) {
        val oi = oldText[i]
        val row = dp[i]
        val nextRow = dp[i + 1]
        for (j in newLen - 1 downTo 0) {
            row[j] = if (oi == newText[j]) {
                nextRow[j + 1] + 1
            } else {
                maxOf(nextRow[j], row[j + 1])
            }
        }
    }

    val oldBuilder = SpanBuilder()
    val newBuilder = SpanBuilder()
    var i = 0
    var j = 0
    while (i < oldLen && j < newLen) {
        if (oldText[i] == newText[j]) {
            oldBuilder.append(oldText[i].toString(), changed = false)
            newBuilder.append(newText[j].toString(), changed = false)
            i++
            j++
        } else if (dp[i + 1][j] >= dp[i][j + 1]) {
            oldBuilder.append(oldText[i].toString(), changed = true)
            i++
        } else {
            newBuilder.append(newText[j].toString(), changed = true)
            j++
        }
    }
    while (i < oldLen) {
        oldBuilder.append(oldText[i].toString(), changed = true)
        i++
    }
    while (j < newLen) {
        newBuilder.append(newText[j].toString(), changed = true)
        j++
    }
    return InlineDiff(oldBuilder.build(), newBuilder.build())
}

/** Alias kept for callers that refer to the spans directly. */
fun computeInlineDiffSpans(oldText: String, newText: String): InlineDiff = computeInlineDiff(oldText, newText)

/**
 * One visual row of a side-by-side diff. [left] is the OLD pane line, [right]
 * is the NEW pane line. A null side represents a phantom spacer row inserted
 * when the deleted / added block lengths differ.
 */
data class SideBySideRow(
    val left: DiffLine?,
    val right: DiffLine?,
    val leftSpans: List<InlineDiffSpan> = emptyList(),
    val rightSpans: List<InlineDiffSpan> = emptyList(),
) {
    val isPhantomLeft: Boolean get() = left == null
    val isPhantomRight: Boolean get() = right == null
    val isPadding: Boolean get() = left == null || right == null
    val isModifiedPair: Boolean
        get() = left?.kind == DiffLineKind.REMOVED && right?.kind == DiffLineKind.ADDED
    val isPureAddition: Boolean get() = left == null && right?.kind == DiffLineKind.ADDED
    val isPureDeletion: Boolean get() = right == null && left?.kind == DiffLineKind.REMOVED
    val isContextRow: Boolean
        get() = left?.kind == DiffLineKind.CONTEXT && right?.kind == DiffLineKind.CONTEXT
    val leftLineNumber: Int? get() = left?.oldLineNumber
    val rightLineNumber: Int? get() = right?.newLineNumber
}

/**
 * Aligns a unified hunk into side-by-side rows. Deleted and added blocks are
 * paired index-by-index; the shorter side receives phantom `null` rows.
 */
fun buildSideBySideRows(hunk: DiffHunk): List<SideBySideRow> {
    val rows = mutableListOf<SideBySideRow>()
    val lines = hunk.lines
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.kind == DiffLineKind.CONTEXT) {
            rows += SideBySideRow(
                left = line,
                right = line,
                leftSpans = unchangedSpans(line.text),
                rightSpans = unchangedSpans(line.text),
            )
            i++
            continue
        }
        val removed = mutableListOf<DiffLine>()
        val added = mutableListOf<DiffLine>()
        while (i < lines.size && lines[i].kind != DiffLineKind.CONTEXT) {
            val changed = lines[i]
            if (changed.kind == DiffLineKind.REMOVED) removed += changed else added += changed
            i++
        }
        val max = maxOf(removed.size, added.size)
        for (k in 0 until max) {
            val left = removed.getOrNull(k)
            val right = added.getOrNull(k)
            when {
                left != null && right != null -> {
                    val inline = computeInlineDiff(left.text, right.text)
                    rows += SideBySideRow(
                        left = left,
                        right = right,
                        leftSpans = inline.oldSpans,
                        rightSpans = inline.newSpans,
                    )
                }
                left != null -> {
                    rows += SideBySideRow(
                        left = left,
                        right = null,
                        leftSpans = changedSpans(left.text),
                        rightSpans = emptyList(),
                    )
                }
                right != null -> {
                    rows += SideBySideRow(
                        left = null,
                        right = right,
                        leftSpans = emptyList(),
                        rightSpans = changedSpans(right.text),
                    )
                }
            }
        }
    }
    return rows
}

/** Flattens all hunks of a file into side-by-side rows. */
fun buildSideBySideRows(file: DiffFile): List<SideBySideRow> =
    file.hunks.flatMap { buildSideBySideRows(it) }

/** Flattens all files of a diff into side-by-side rows. */
fun buildSideBySideRows(diff: ParsedDiff): List<SideBySideRow> =
    diff.files.flatMap { buildSideBySideRows(it) }

// ── Spatial review workflow ────────────────────────────────────────────────

/** Which pane a review comment is anchored to. */
@Serializable
enum class DiffSide { OLD, NEW }

/** Inline code review comment anchored to one line on one side of the diff. */
@Serializable
data class DiffReviewComment(
    val id: String,
    val filePath: String,
    val lineNumber: Int,
    val side: DiffSide,
    val body: String,
    val resolved: Boolean = false,
    val createdAtMs: Long = 0L,
) {
    fun normalized(): DiffReviewComment = copy(
        id = id.trim(),
        filePath = filePath.trim(),
        lineNumber = lineNumber.coerceAtLeast(1),
        body = body.trim(),
    )
}

/** Anchor where a voice / gesture initiated comment will be attached. */
data class CommentAnchor(
    val filePath: String,
    val lineNumber: Int,
    val side: DiffSide,
)

/** Whether the panel renders a single unified column or two aligned panes. */
enum class DiffDisplayMode { UNIFIED, SIDE_BY_SIDE }

/** Format for exporting review comments. */
enum class ReviewExportFormat { MARKDOWN, JSON }

/** Direction of a spatial hand swipe over the diff panel. */
enum class DiffSwipeDirection { LEFT, RIGHT, UP, DOWN }

/** Per-file review progress summary. */
data class FileReviewStatus(
    val filePath: String,
    val viewed: Boolean,
    val approved: Boolean,
    val additions: Int,
    val deletions: Int,
    val commentCount: Int,
    val unresolvedCommentCount: Int,
) {
    val reviewed: Boolean get() = viewed || approved
}

/** Immutable UI state exposed by [SpatialCodeDiffEngine]. */
data class CodeDiffState(
    val diff: ParsedDiff = ParsedDiff.EMPTY,
    val currentFileIndex: Int = 0,
    val currentHunkIndex: Int = 0,
    val mode: DiffDisplayMode = DiffDisplayMode.SIDE_BY_SIDE,
    val comments: List<DiffReviewComment> = emptyList(),
    val viewedFiles: Set<String> = emptySet(),
    val approvedFiles: Set<String> = emptySet(),
    val pendingCommentAnchor: CommentAnchor? = null,
) {
    val files: List<DiffFile> get() = diff.files
    val totalAdditions: Int get() = diff.totalAdditions
    val totalDeletions: Int get() = diff.totalDeletions

    val currentFile: DiffFile? get() = files.getOrNull(currentFileIndex)
    val currentHunk: DiffHunk? get() = currentFile?.hunks?.getOrNull(currentHunkIndex)
    val currentRows: List<SideBySideRow>
        get() = currentHunk?.let { buildSideBySideRows(it) } ?: emptyList()

    val awaitingComment: Boolean get() = pendingCommentAnchor != null

    val currentAnchor: CommentAnchor?
        get() {
            val file = currentFile ?: return null
            val hunk = currentHunk ?: return null
            val line = hunk.lines.firstOrNull { it.kind != DiffLineKind.CONTEXT }
                ?: hunk.lines.firstOrNull()
                ?: return null
            return when (line.kind) {
                DiffLineKind.REMOVED -> CommentAnchor(
                    filePath = file.displayPath,
                    lineNumber = line.oldLineNumber ?: (hunk.oldStart + 1),
                    side = DiffSide.OLD,
                )
                DiffLineKind.ADDED -> CommentAnchor(
                    filePath = file.displayPath,
                    lineNumber = line.newLineNumber ?: (hunk.newStart + 1),
                    side = DiffSide.NEW,
                )
                DiffLineKind.CONTEXT -> CommentAnchor(
                    filePath = file.displayPath,
                    lineNumber = line.newLineNumber ?: line.oldLineNumber ?: (hunk.newStart + 1),
                    side = DiffSide.NEW,
                )
            }
        }

    val reviewedFileCount: Int
        get() = files.count { it.displayPath in viewedFiles || it.displayPath in approvedFiles }

    /** Overall review progress as a rounded 0..100 percentage of reviewed files. */
    val progressPercent: Int
        get() = if (files.isEmpty()) {
            0
        } else {
            ((reviewedFileCount.toDouble() / files.size.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        }

    val overallProgressPercent: Int get() = progressPercent
    val unresolvedCommentCount: Int get() = comments.count { !it.resolved }
    val resolvedCommentCount: Int get() = comments.count { it.resolved }

    val fileStatuses: List<FileReviewStatus>
        get() = files.map { file ->
            val path = file.displayPath
            val fileComments = comments.filter { it.filePath == path }
            FileReviewStatus(
                filePath = path,
                viewed = path in viewedFiles,
                approved = path in approvedFiles,
                additions = file.additions,
                deletions = file.deletions,
                commentCount = fileComments.size,
                unresolvedCommentCount = fileComments.count { !it.resolved },
            )
        }
}

private val DIFF_EXPORT_JSON: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

private val DIFF_COMPACT_JSON: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * Spatial code review workflow over a parsed unified diff. Supports hunk/file
 * navigation via hand swipes, keyboard (`j`/`k`/`n`/`p`) and voice commands,
 * inline review comments, per-file viewed/approved checkboxes, progress
 * tracking, and Markdown/JSON comment export.
 */
class SpatialCodeDiffEngine(
    initialDiffText: String = "",
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _state: MutableStateFlow<CodeDiffState> =
        MutableStateFlow(initialState(UnifiedDiffParser.parse(initialDiffText)))
    val state: StateFlow<CodeDiffState> = _state

    private var commentSequence: Int = 1

    constructor(
        initialDiff: ParsedDiff,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this("", clock) {
        _state.value = initialState(initialDiff)
    }

    private fun initialState(diff: ParsedDiff): CodeDiffState = CodeDiffState(
        diff = diff,
        currentFileIndex = 0,
        currentHunkIndex = 0,
    )

    private fun update(transform: (CodeDiffState) -> CodeDiffState): CodeDiffState {
        val next = transform(_state.value)
        _state.value = next
        return next
    }

    // ── Diff loading ───────────────────────────────────────────────────────

    fun loadDiff(diffText: String): CodeDiffState {
        commentSequence = 1
        return update { initialState(UnifiedDiffParser.parse(diffText)) }
    }

    fun loadDiff(diff: ParsedDiff): CodeDiffState {
        commentSequence = 1
        return update { initialState(diff) }
    }

    /** Clears comments / viewed / approved flags while keeping the loaded diff. */
    fun resetReview(): CodeDiffState {
        commentSequence = 1
        return update {
            it.copy(
                comments = emptyList(),
                viewedFiles = emptySet(),
                approvedFiles = emptySet(),
                pendingCommentAnchor = null,
            )
        }
    }

    // ── Navigation ─────────────────────────────────────────────────────────

    fun selectFile(index: Int): CodeDiffState = update { st ->
        if (index !in st.files.indices) st
        else st.copy(currentFileIndex = index, currentHunkIndex = 0, pendingCommentAnchor = null)
    }

    fun selectHunk(index: Int): CodeDiffState = update { st ->
        val hunkCount = st.currentFile?.hunks?.size ?: 0
        if (index !in 0 until hunkCount) st
        else st.copy(currentHunkIndex = index, pendingCommentAnchor = null)
    }

    fun nextFile(): CodeDiffState = update { st ->
        if (st.files.isEmpty()) st
        else {
            val next = (st.currentFileIndex + 1) % st.files.size
            st.copy(currentFileIndex = next, currentHunkIndex = 0, pendingCommentAnchor = null)
        }
    }

    fun prevFile(): CodeDiffState = update { st ->
        if (st.files.isEmpty()) st
        else {
            val prev = (st.currentFileIndex - 1 + st.files.size) % st.files.size
            st.copy(currentFileIndex = prev, currentHunkIndex = 0, pendingCommentAnchor = null)
        }
    }

    fun nextHunk(): CodeDiffState = update { st ->
        val positions = hunkPositions(st.files)
        if (positions.isEmpty()) return@update st
        val currentIdx = positions.indexOfFirst {
            it.first == st.currentFileIndex && it.second == st.currentHunkIndex
        }
        val target = if (currentIdx < 0) {
            positions.first()
        } else {
            positions[(currentIdx + 1) % positions.size]
        }
        st.copy(
            currentFileIndex = target.first,
            currentHunkIndex = target.second,
            pendingCommentAnchor = null,
        )
    }

    fun prevHunk(): CodeDiffState = update { st ->
        val positions = hunkPositions(st.files)
        if (positions.isEmpty()) return@update st
        val currentIdx = positions.indexOfFirst {
            it.first == st.currentFileIndex && it.second == st.currentHunkIndex
        }
        val target = if (currentIdx < 0) {
            positions.last()
        } else {
            positions[(currentIdx - 1 + positions.size) % positions.size]
        }
        st.copy(
            currentFileIndex = target.first,
            currentHunkIndex = target.second,
            pendingCommentAnchor = null,
        )
    }

    private fun hunkPositions(files: List<DiffFile>): List<Pair<Int, Int>> {
        val positions = mutableListOf<Pair<Int, Int>>()
        files.forEachIndexed { fileIdx, file ->
            file.hunks.indices.forEach { hunkIdx -> positions += fileIdx to hunkIdx }
        }
        return positions
    }

    // ── Input adapters: keyboard / gestures / voice ────────────────────────

    /** Handles `j` (next hunk), `k` (prev hunk), `n` (next file), `p` (prev file). */
    fun handleKey(key: String): Boolean {
        when (key.trim().lowercase()) {
            "j" -> nextHunk()
            "k" -> prevHunk()
            "n" -> nextFile()
            "p" -> prevFile()
            else -> return false
        }
        return true
    }

    /** Spatial hand swipe: left/right move hunks, down/up move files. */
    fun handleHandSwipe(direction: DiffSwipeDirection): Boolean {
        when (direction) {
            DiffSwipeDirection.LEFT -> nextHunk()
            DiffSwipeDirection.RIGHT -> prevHunk()
            DiffSwipeDirection.DOWN -> nextFile()
            DiffSwipeDirection.UP -> prevFile()
        }
        return true
    }

    fun onHandSwipe(direction: DiffSwipeDirection): Boolean = handleHandSwipe(direction)

    /**
     * Parses voice commands such as "Next change", "Previous change",
     * "Next file", "Add review comment", or "Add review comment: fix typo".
     */
    fun handleVoiceCommand(transcript: String, nowMs: Long = clock()): Boolean {
        val normalized = transcript.trim().lowercase()
            .replace(Regex("\\s+"), " ")
            .trimEnd('.', '!', '?')
        if (normalized.isEmpty()) return false

        if (normalized.startsWith("add review comment") || normalized.startsWith("add comment")) {
            val colonIndex = transcript.indexOf(':')
            val inlineBody = if (colonIndex >= 0) transcript.substring(colonIndex + 1).trim() else ""
            if (inlineBody.isNotEmpty()) {
                return addVoiceComment(inlineBody, nowMs) != null
            }
            return beginCommentAtCurrent() != null
        }
        if (normalized == "cancel comment" || normalized == "cancel review comment") {
            if (_state.value.pendingCommentAnchor == null) return false
            cancelPendingComment()
            return true
        }
        return when (normalized) {
            "next change", "next hunk", "next diff", "next" -> {
                nextHunk(); true
            }
            "previous change", "prev change", "previous hunk", "prev hunk", "previous", "prev" -> {
                prevHunk(); true
            }
            "next file", "next file change" -> {
                nextFile(); true
            }
            "previous file", "prev file", "last file" -> {
                prevFile(); true
            }
            else -> false
        }
    }

    // ── Review comments ────────────────────────────────────────────────────

    fun addComment(
        filePath: String,
        lineNumber: Int,
        side: DiffSide,
        body: String,
        nowMs: Long = clock(),
    ): DiffReviewComment? {
        val trimmed = body.trim()
        if (trimmed.isEmpty() || lineNumber <= 0) return null
        val file = findFile(filePath) ?: return null
        val comment = DiffReviewComment(
            id = "c-${commentSequence++}",
            filePath = file.displayPath,
            lineNumber = lineNumber,
            side = side,
            body = trimmed,
            resolved = false,
            createdAtMs = nowMs,
        )
        update { it.copy(comments = it.comments + comment) }
        return comment
    }

    fun addComment(
        filePath: String,
        lineNumber: Int,
        body: String,
        side: DiffSide = DiffSide.NEW,
        nowMs: Long = clock(),
    ): DiffReviewComment? = addComment(filePath, lineNumber, side, body, nowMs)

    /** Begins a voice/gesture initiated comment at the current hunk's first change. */
    fun beginCommentAtCurrent(): CommentAnchor? {
        val anchor = _state.value.currentAnchor ?: return null
        update { it.copy(pendingCommentAnchor = anchor) }
        return anchor
    }

    fun cancelPendingComment(): CodeDiffState = update { it.copy(pendingCommentAnchor = null) }

    /** Commits the pending voice comment at its anchor (or the current anchor). */
    fun addVoiceComment(body: String, nowMs: Long = clock()): DiffReviewComment? {
        val anchor = _state.value.pendingCommentAnchor ?: _state.value.currentAnchor ?: return null
        val comment = addComment(anchor.filePath, anchor.lineNumber, anchor.side, body, nowMs) ?: return null
        update { it.copy(pendingCommentAnchor = null) }
        return comment
    }

    /** Submits a comment draft for the pending anchor. */
    fun submitPendingComment(body: String, nowMs: Long = clock()): DiffReviewComment? = addVoiceComment(body, nowMs)

    fun addCommentAtCurrent(body: String, nowMs: Long = clock()): DiffReviewComment? {
        val anchor = _state.value.currentAnchor ?: return null
        return addComment(anchor.filePath, anchor.lineNumber, anchor.side, body, nowMs)
    }

    fun resolveComment(commentId: String): CodeDiffState = setCommentResolved(commentId, true)

    fun reopenComment(commentId: String): CodeDiffState = setCommentResolved(commentId, false)

    fun setCommentResolved(commentId: String, resolved: Boolean): CodeDiffState = update { st ->
        if (st.comments.none { it.id == commentId }) st
        else st.copy(
            comments = st.comments.map {
                if (it.id == commentId) it.copy(resolved = resolved) else it
            },
        )
    }

    fun deleteComment(commentId: String): CodeDiffState = update { st ->
        val filtered = st.comments.filterNot { it.id == commentId }
        if (filtered.size == st.comments.size) st else st.copy(comments = filtered)
    }

    // ── File viewed / approved checkboxes + display mode ───────────────────

    fun setFileViewed(filePath: String, viewed: Boolean): CodeDiffState = update { st ->
        val file = findFile(st.files, filePath) ?: return@update st
        val path = file.displayPath
        val next = if (viewed) st.viewedFiles + path else st.viewedFiles - path
        st.copy(viewedFiles = next)
    }

    fun toggleFileViewed(filePath: String): CodeDiffState = update { st ->
        val file = findFile(st.files, filePath) ?: return@update st
        val path = file.displayPath
        val next = if (path in st.viewedFiles) st.viewedFiles - path else st.viewedFiles + path
        st.copy(viewedFiles = next)
    }

    fun setFileViewedAt(index: Int, viewed: Boolean): CodeDiffState = update { st ->
        val file = st.files.getOrNull(index) ?: return@update st
        val next = if (viewed) st.viewedFiles + file.displayPath else st.viewedFiles - file.displayPath
        st.copy(viewedFiles = next)
    }

    /** Approving a file also marks it viewed. */
    fun setFileApproved(filePath: String, approved: Boolean): CodeDiffState = update { st ->
        val file = findFile(st.files, filePath) ?: return@update st
        val path = file.displayPath
        if (approved) {
            st.copy(
                approvedFiles = st.approvedFiles + path,
                viewedFiles = st.viewedFiles + path,
            )
        } else {
            st.copy(approvedFiles = st.approvedFiles - path)
        }
    }

    fun toggleFileApproved(filePath: String): CodeDiffState = update { st ->
        val file = findFile(st.files, filePath) ?: return@update st
        val path = file.displayPath
        if (path in st.approvedFiles) {
            st.copy(approvedFiles = st.approvedFiles - path)
        } else {
            st.copy(
                approvedFiles = st.approvedFiles + path,
                viewedFiles = st.viewedFiles + path,
            )
        }
    }

    fun setFileApprovedAt(index: Int, approved: Boolean): CodeDiffState = update { st ->
        val file = st.files.getOrNull(index) ?: return@update st
        val path = file.displayPath
        if (approved) {
            st.copy(
                approvedFiles = st.approvedFiles + path,
                viewedFiles = st.viewedFiles + path,
            )
        } else {
            st.copy(approvedFiles = st.approvedFiles - path)
        }
    }

    fun setDisplayMode(mode: DiffDisplayMode): CodeDiffState = update { it.copy(mode = mode) }

    fun toggleDisplayMode(): CodeDiffState = update { st ->
        val next = if (st.mode == DiffDisplayMode.SIDE_BY_SIDE) {
            DiffDisplayMode.UNIFIED
        } else {
            DiffDisplayMode.SIDE_BY_SIDE
        }
        st.copy(mode = next)
    }

    // ── Comment export ─────────────────────────────────────────────────────

    fun exportCommentsMarkdown(): String {
        val st = _state.value
        val sb = StringBuilder()
        sb.append("# Code Review Comments\n\n")
        if (st.comments.isEmpty()) {
            sb.append("_No review comments._\n")
            return sb.toString()
        }
        sb.append("Unresolved: ${st.unresolvedCommentCount} · Resolved: ${st.resolvedCommentCount}\n\n")
        val order = st.files.map { it.displayPath }
        val grouped = st.comments.groupBy { it.filePath }
        val paths = grouped.keys.sortedWith(compareBy<String> { path ->
            val idx = order.indexOf(path)
            if (idx >= 0) idx else Int.MAX_VALUE
        }.thenBy { it })

        for (path in paths) {
            val comments = grouped.getValue(path)
            sb.append("## ").append(path.ifBlank { "(unknown file)" }).append("\n\n")
            comments.sortedWith(compareBy({ it.lineNumber }, { it.createdAtMs }, { it.id }))
                .forEach { comment ->
                    val box = if (comment.resolved) "x" else " "
                    sb.append("- [").append(box).append("] **Line ")
                        .append(comment.lineNumber).append(" (")
                        .append(comment.side.name).append(")** `")
                        .append(comment.id).append("`\n")
                    comment.body.lines().forEach { bodyLine ->
                        sb.append("  > ").append(bodyLine).append("\n")
                    }
                    sb.append("\n")
                }
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun exportCommentsJson(pretty: Boolean = true): String {
        val json = if (pretty) DIFF_EXPORT_JSON else DIFF_COMPACT_JSON
        return json.encodeToString(_state.value.comments)
    }

    fun exportComments(format: ReviewExportFormat): String = when (format) {
        ReviewExportFormat.MARKDOWN -> exportCommentsMarkdown()
        ReviewExportFormat.JSON -> exportCommentsJson()
    }

    private fun findFile(filePath: String): DiffFile? = findFile(_state.value.files, filePath)

    private fun findFile(files: List<DiffFile>, filePath: String): DiffFile? {
        val key = filePath.trim()
        if (key.isEmpty()) return null
        return files.firstOrNull {
            it.displayPath == key || it.newPath == key || it.oldPath == key
        }
    }
}
