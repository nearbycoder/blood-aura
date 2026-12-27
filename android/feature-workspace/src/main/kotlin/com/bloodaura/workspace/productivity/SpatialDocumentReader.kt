package com.bloodaura.workspace.productivity

import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ────────────────────────────────────────────────────────────────────────────
// Inline markdown model
// ────────────────────────────────────────────────────────────────────────────

/** One run of inline text after markdown emphasis/link parsing. */
data class InlineSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val linkUrl: String? = null,
)

/** One list entry after inline parsing. */
data class ListItem(
    val text: String,
    val spans: List<InlineSpan> = emptyList(),
)

// ────────────────────────────────────────────────────────────────────────────
// Block markdown model
// ────────────────────────────────────────────────────────────────────────────

sealed interface MarkdownBlock {
    data class Heading(
        val level: Int,
        val text: String,
        val anchor: String,
    ) : MarkdownBlock

    data class Paragraph(
        val text: String,
        val spans: List<InlineSpan>,
    ) : MarkdownBlock

    data class CodeBlock(
        val language: String,
        val code: String,
    ) : MarkdownBlock

    data class BulletList(
        val items: List<ListItem>,
    ) : MarkdownBlock

    data class NumberedList(
        val startNumber: Int,
        val items: List<ListItem>,
    ) : MarkdownBlock

    data class Blockquote(
        val lines: List<String>,
    ) : MarkdownBlock

    data class HorizontalRule(
        val marker: String = "---",
    ) : MarkdownBlock
}

/** Table-of-contents entry with the page it lands on after pagination. */
data class TocEntry(
    val level: Int,
    val title: String,
    val anchor: String,
    val blockIndex: Int,
    val pageIndex: Int = 0,
)

/** Result of parsing a markdown source document. */
data class ParsedDocument(
    val title: String,
    val blocks: List<MarkdownBlock>,
    val toc: List<TocEntry>,
    val plainText: String,
    val wordCount: Int,
    val characterCount: Int,
)

// ────────────────────────────────────────────────────────────────────────────
// Pure-Kotlin Markdown parser
// ────────────────────────────────────────────────────────────────────────────

object MarkdownDocumentParser {

    private val HEADING_REGEX = Regex("^(#{1,6})[ \\t]+(.*?)(?:[ \\t]+#+)?[ \\t]*$")
    private val HR_REGEX = Regex("^[ \\t]*([-*_])([ \\t]*\\1){2,}[ \\t]*$")
    private val BULLET_REGEX = Regex("^[ \\t]*[-*+][ \\t]+(.*)$")
    private val NUMBERED_REGEX = Regex("^[ \\t]*(\\d+)[.)][ \\t]+(.*)$")
    private val QUOTE_REGEX = Regex("^[ \\t]*>[ \\t]?(.*)$")
    private val WORD_REGEX = Regex("[\\p{L}\\p{N}]+")

    fun parse(markdown: String, title: String = ""): ParsedDocument {
        val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        val toc = mutableListOf<TocEntry>()
        val usedAnchors = HashMap<String, Int>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                i++
                continue
            }

            val fenceChar = fenceCharOf(line)
            if (fenceChar != null) {
                val fenceLength = fenceLengthOf(line, fenceChar)
                val language = line.trimStart().substring(fenceLength).trim().substringBefore(' ')
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size) {
                    val current = lines[i]
                    if (isClosingFence(current, fenceChar, fenceLength)) {
                        i++
                        break
                    }
                    codeLines.add(current)
                    i++
                }
                blocks.add(MarkdownBlock.CodeBlock(language, codeLines.joinToString("\n")))
                continue
            }

            val headingMatch = HEADING_REGEX.matchEntire(line)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length.coerceIn(1, 6)
                val rawHeading = headingMatch.groupValues[2].trim()
                val headingText = spansToPlainText(parseInline(rawHeading))
                val baseSlug = slugify(headingText)
                val seen = (usedAnchors[baseSlug] ?: 0) + 1
                usedAnchors[baseSlug] = seen
                val anchor = if (seen == 1) baseSlug else "$baseSlug-$seen"
                val blockIndex = blocks.size
                blocks.add(MarkdownBlock.Heading(level, headingText, anchor))
                toc.add(TocEntry(level, headingText, anchor, blockIndex))
                i++
                continue
            }

            if (HR_REGEX.matches(line)) {
                blocks.add(MarkdownBlock.HorizontalRule(line.trim()))
                i++
                continue
            }

            if (QUOTE_REGEX.matches(line)) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size) {
                    val match = QUOTE_REGEX.matchEntire(lines[i]) ?: break
                    val quoted = match.groupValues[1].trim()
                    quoteLines.add(spansToPlainText(parseInline(quoted)))
                    i++
                }
                blocks.add(MarkdownBlock.Blockquote(quoteLines))
                continue
            }

            val bulletMatch = BULLET_REGEX.matchEntire(line)
            if (bulletMatch != null) {
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val match = BULLET_REGEX.matchEntire(lines[i])
                    if (match != null) {
                        items.add(match.groupValues[1].trim())
                        i++
                    } else if (
                        items.isNotEmpty() &&
                        lines[i].isNotBlank() &&
                        lines[i].first().isWhitespace() &&
                        !isBlockStart(lines[i])
                    ) {
                        items[items.lastIndex] = items.last() + " " + lines[i].trim()
                        i++
                    } else {
                        break
                    }
                }
                blocks.add(
                    MarkdownBlock.BulletList(
                        items.filter { it.isNotEmpty() }.map { item ->
                            val spans = parseInline(item)
                            ListItem(spansToPlainText(spans), spans)
                        },
                    ),
                )
                continue
            }

            val numberedMatch = NUMBERED_REGEX.matchEntire(line)
            if (numberedMatch != null) {
                val startNumber = numberedMatch.groupValues[1].toIntOrNull() ?: 1
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val match = NUMBERED_REGEX.matchEntire(lines[i])
                    if (match != null) {
                        items.add(match.groupValues[2].trim())
                        i++
                    } else if (
                        items.isNotEmpty() &&
                        lines[i].isNotBlank() &&
                        lines[i].first().isWhitespace() &&
                        !isBlockStart(lines[i])
                    ) {
                        items[items.lastIndex] = items.last() + " " + lines[i].trim()
                        i++
                    } else {
                        break
                    }
                }
                blocks.add(
                    MarkdownBlock.NumberedList(
                        startNumber = startNumber,
                        items = items.filter { it.isNotEmpty() }.map { item ->
                            val spans = parseInline(item)
                            ListItem(spansToPlainText(spans), spans)
                        },
                    ),
                )
                continue
            }

            val paragraphLines = mutableListOf<String>()
            while (i < lines.size) {
                val current = lines[i]
                if (current.isBlank() || (paragraphLines.isNotEmpty() && isBlockStart(current))) {
                    break
                }
                paragraphLines.add(current.trim())
                i++
            }
            val paragraphText = paragraphLines.joinToString(" ").trim()
            if (paragraphText.isNotEmpty()) {
                val spans = parseInline(paragraphText)
                blocks.add(MarkdownBlock.Paragraph(spansToPlainText(spans), spans))
            }
        }

        val plainText = buildPlainText(blocks)
        val firstH1 = blocks.filterIsInstance<MarkdownBlock.Heading>()
            .firstOrNull { it.level == 1 }
            ?.text
        val resolvedTitle = title.trim().ifEmpty { firstH1 ?: "Untitled Document" }
        return ParsedDocument(
            title = resolvedTitle,
            blocks = blocks,
            toc = toc,
            plainText = plainText,
            wordCount = countWords(plainText),
            characterCount = plainText.length,
        )
    }

    /** Parse inline bold / italic / code / link spans from a text run. */
    fun parseInline(text: String): List<InlineSpan> {
        if (text.isEmpty()) return emptyList()
        val spans = mutableListOf<InlineSpan>()
        val buffer = StringBuilder()

        fun flush() {
            if (buffer.isNotEmpty()) {
                spans.add(InlineSpan(buffer.toString()))
                buffer.setLength(0)
            }
        }

        var i = 0
        while (i < text.length) {
            val c = text[i]

            if (c == '\\' && i + 1 < text.length) {
                buffer.append(text[i + 1])
                i += 2
                continue
            }

            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    flush()
                    spans.add(InlineSpan(text.substring(i + 1, end), code = true))
                    i = end + 1
                    continue
                }
                buffer.append(c)
                i++
                continue
            }

            if (c == '[') {
                val close = text.indexOf(']', i + 1)
                if (close > i && close + 1 < text.length && text[close + 1] == '(') {
                    val endParen = text.indexOf(')', close + 2)
                    if (endParen > close + 2) {
                        val label = text.substring(i + 1, close)
                        val url = text.substring(close + 2, endParen).trim()
                        flush()
                        val inner = parseInline(label)
                        if (inner.isEmpty()) {
                            spans.add(InlineSpan(label, linkUrl = url))
                        } else {
                            inner.forEach { span -> spans.add(span.copy(linkUrl = url)) }
                        }
                        i = endParen + 1
                        continue
                    }
                }
                buffer.append(c)
                i++
                continue
            }

            if (c == '*' || c == '_') {
                if (c == '*' && text.startsWith("***", i)) {
                    val end = text.indexOf("***", i + 3)
                    if (end > i + 3) {
                        flush()
                        parseInline(text.substring(i + 3, end)).forEach { span ->
                            spans.add(span.copy(bold = true, italic = true))
                        }
                        i = end + 3
                        continue
                    }
                }

                val doubleMarker = if (c == '*') "**" else "__"
                if (text.startsWith(doubleMarker, i) && i + 2 < text.length) {
                    val end = text.indexOf(doubleMarker, i + 2)
                    if (end > i + 2) {
                        flush()
                        parseInline(text.substring(i + 2, end)).forEach { span ->
                            spans.add(span.copy(bold = true))
                        }
                        i = end + 2
                        continue
                    }
                }

                val end = findSingleEmphasisClose(text, c, i + 1)
                if (end > i + 1) {
                    flush()
                    parseInline(text.substring(i + 1, end)).forEach { span ->
                        spans.add(span.copy(italic = true))
                    }
                    i = end + 1
                    continue
                }
                buffer.append(c)
                i++
                continue
            }

            buffer.append(c)
            i++
        }
        flush()
        return spans
    }

    /** Flatten inline spans back into plain text (markdown markers removed). */
    fun spansToPlainText(spans: List<InlineSpan>): String = spans.joinToString("") { it.text }

    private fun findSingleEmphasisClose(text: String, marker: Char, from: Int): Int {
        if (from >= text.length || text[from].isWhitespace() || text[from] == marker) return -1
        var idx = from
        while (idx < text.length) {
            if (text[idx] == '\\') {
                idx += 2
                continue
            }
            if (text[idx] == marker) {
                if (idx + 1 < text.length && text[idx + 1] == marker) {
                    idx += 2
                    continue
                }
                val prev = text[idx - 1]
                val intrawordUnderscore =
                    marker == '_' && idx + 1 < text.length && text[idx + 1].isLetterOrDigit()
                if (!prev.isWhitespace() && !intrawordUnderscore) return idx
            }
            idx++
        }
        return -1
    }

    private fun fenceCharOf(line: String): Char? {
        val trimmed = line.trimStart()
        return when {
            trimmed.startsWith("```") -> '`'
            trimmed.startsWith("~~~") -> '~'
            else -> null
        }
    }

    private fun fenceLengthOf(line: String, fenceChar: Char): Int =
        line.trimStart().takeWhile { it == fenceChar }.length

    private fun isClosingFence(line: String, fenceChar: Char, minimumLength: Int): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < minimumLength) return false
        if (!trimmed.all { it == fenceChar }) return false
        return trimmed.length >= minimumLength
    }

    private fun isBlockStart(line: String): Boolean {
        if (fenceCharOf(line) != null) return true
        if (HEADING_REGEX.matches(line)) return true
        if (HR_REGEX.matches(line.trim())) return true
        if (QUOTE_REGEX.matches(line)) return true
        if (BULLET_REGEX.matches(line)) return true
        if (NUMBERED_REGEX.matches(line)) return true
        return false
    }

    private fun slugify(text: String): String {
        val slug = text.lowercase()
            .map { ch -> if (ch.isLetterOrDigit()) ch else '-' }
            .joinToString("")
            .split('-')
            .filter { it.isNotEmpty() }
            .joinToString("-")
        return slug.ifEmpty { "section" }
    }

    private fun buildPlainText(blocks: List<MarkdownBlock>): String {
        val parts = mutableListOf<String>()
        blocks.forEach { block ->
            val rendered = when (block) {
                is MarkdownBlock.Heading -> block.text
                is MarkdownBlock.Paragraph -> block.text
                is MarkdownBlock.CodeBlock -> block.code
                is MarkdownBlock.BulletList -> block.items.joinToString("\n") { it.text }
                is MarkdownBlock.NumberedList ->
                    block.items.mapIndexed { index, item -> "${block.startNumber + index}. ${item.text}" }
                        .joinToString("\n")
                is MarkdownBlock.Blockquote -> block.lines.joinToString("\n")
                is MarkdownBlock.HorizontalRule -> ""
            }
            if (rendered.isNotBlank()) parts.add(rendered)
        }
        return parts.joinToString("\n\n")
    }

    internal fun countWords(text: String): Int = WORD_REGEX.findAll(text).count()
}

// ────────────────────────────────────────────────────────────────────────────
// 32-PPD eye-comfort pagination
// ────────────────────────────────────────────────────────────────────────────

enum class PageLineKind { BODY, HEADING, LIST_ITEM, QUOTE, CODE, RULE }

/** One wrapped display line inside a floating spatial page. */
data class PageLine(
    val text: String,
    val blockIndex: Int,
    val kind: PageLineKind = PageLineKind.BODY,
    val headingLevel: Int = 0,
    val anchor: String? = null,
)

/** One floating spatial page sized for Aura's 32 PPD display. */
data class SpatialPage(
    val index: Int,
    val lines: List<PageLine>,
) {
    val plainText: String get() = lines.joinToString("\n") { it.text }

    val searchableText: String
        get() = lines.filter { it.kind != PageLineKind.RULE }
            .joinToString(" ") { it.text }

    val wordCount: Int
        get() = lines.filter { it.kind != PageLineKind.RULE }
            .sumOf { MarkdownDocumentParser.countWords(it.text) }

    val firstBlockIndex: Int? get() = lines.firstOrNull()?.blockIndex
}

/** Computed angular typography metrics for the current font + reading distance. */
data class PageLayout(
    val charsPerLine: Int,
    val linesPerPage: Int,
    val fontSizeSp: Int,
    val readingDistanceMeters: Float,
) {
    val totalCharactersPerPage: Int get() = charsPerLine * linesPerPage
}

/** Fully paginated document plus TOC entries mapped to page indices. */
data class PaginatedDocument(
    val blocks: List<MarkdownBlock>,
    val pages: List<SpatialPage>,
    val toc: List<TocEntry>,
    val layout: PageLayout,
    val totalWords: Int,
) {
    val pageCount: Int get() = pages.size
    val plainText: String get() = pages.joinToString("\n\n") { it.plainText }

    fun pageForAnchor(anchor: String): Int? =
        toc.firstOrNull { it.anchor == anchor }?.pageIndex
            ?: pages.indexOfFirst { page -> page.lines.any { it.anchor == anchor } }
                .takeIf { it >= 0 }
}

object SpatialPaginator {

    const val MIN_FONT_SP = 12
    const val MAX_FONT_SP = 32
    const val DEFAULT_FONT_SP = 18
    const val MIN_READING_DISTANCE_METERS = 1.2f
    const val MAX_READING_DISTANCE_METERS = 2.8f
    const val DEFAULT_READING_DISTANCE_METERS = 2.0f
    const val MIN_CHARS_PER_LINE = 45
    const val MAX_CHARS_PER_LINE = 80
    const val MIN_LINES_PER_PAGE = 14
    const val MAX_LINES_PER_PAGE = 36

    private const val REFERENCE_FONT_SP = 18f
    private const val REFERENCE_DISTANCE_METERS = 2.0f
    private const val REFERENCE_CHARS_PER_LINE = 74f
    private const val REFERENCE_LINES_PER_PAGE = 26f
    private const val HEADING_KEEP_LINES = 2

    /**
     * Computes legible page geometry for the 32 PPD additive display.
     * Bigger angular font (higher sp or closer reading distance) means fewer
     * characters per line and fewer lines per page, always clamped to the
     * eye-comfort windows required by the spatial reader.
     */
    fun layoutFor(
        fontSizeSp: Int = DEFAULT_FONT_SP,
        readingDistanceMeters: Float = DEFAULT_READING_DISTANCE_METERS,
    ): PageLayout {
        val clampedFont = fontSizeSp.coerceIn(MIN_FONT_SP, MAX_FONT_SP)
        val clampedDistance = readingDistanceMeters.coerceIn(
            MIN_READING_DISTANCE_METERS,
            MAX_READING_DISTANCE_METERS,
        )
        val effectiveAngularFont = clampedFont * (REFERENCE_DISTANCE_METERS / clampedDistance)
        val charsPerLine = (REFERENCE_CHARS_PER_LINE * REFERENCE_FONT_SP / effectiveAngularFont)
            .roundToInt()
            .coerceIn(MIN_CHARS_PER_LINE, MAX_CHARS_PER_LINE)
        val linesPerPage = (REFERENCE_LINES_PER_PAGE * REFERENCE_FONT_SP / effectiveAngularFont)
            .roundToInt()
            .coerceIn(MIN_LINES_PER_PAGE, MAX_LINES_PER_PAGE)
        return PageLayout(
            charsPerLine = charsPerLine,
            linesPerPage = linesPerPage,
            fontSizeSp = clampedFont,
            readingDistanceMeters = clampedDistance,
        )
    }

    fun paginate(
        document: ParsedDocument,
        layout: PageLayout = layoutFor(),
    ): PaginatedDocument {
        val pages = mutableListOf<SpatialPage>()
        var current = mutableListOf<PageLine>()

        fun flushPage() {
            if (current.isNotEmpty()) {
                pages.add(SpatialPage(pages.size, current.toList()))
                current = mutableListOf()
            }
        }

        val blocks = document.blocks
        blocks.forEachIndexed { blockIndex, block ->
            if (block is MarkdownBlock.Heading) {
                val headingLines = wrapText(block.text, layout.charsPerLine).map { text ->
                    PageLine(
                        text = text,
                        blockIndex = blockIndex,
                        kind = PageLineKind.HEADING,
                        headingLevel = block.level,
                        anchor = block.anchor,
                    )
                }
                val hasNextBlock = blockIndex < blocks.lastIndex
                val followingReserve = when {
                    !hasNextBlock -> 0
                    blocks[blockIndex + 1] is MarkdownBlock.HorizontalRule -> 1
                    else -> HEADING_KEEP_LINES
                }
                if (
                    current.isNotEmpty() &&
                    current.size + headingLines.size + followingReserve > layout.linesPerPage
                ) {
                    flushPage()
                }
                headingLines.forEach { line ->
                    if (current.size >= layout.linesPerPage) flushPage()
                    current.add(line)
                }
                return@forEachIndexed
            }

            val blockLines = blockToPageLines(block, blockIndex, layout.charsPerLine)
            blockLines.forEach { line ->
                if (current.size >= layout.linesPerPage) flushPage()
                current.add(line)
            }
        }
        flushPage()

        if (pages.isEmpty()) {
            pages.add(SpatialPage(0, emptyList()))
        }

        val mappedToc = document.toc.map { entry ->
            val pageIndex = pages.indexOfFirst { page ->
                page.lines.any { line -> line.anchor == entry.anchor }
            }
            entry.copy(pageIndex = if (pageIndex >= 0) pageIndex else 0)
        }

        return PaginatedDocument(
            blocks = blocks,
            pages = pages.toList(),
            toc = mappedToc,
            layout = layout,
            totalWords = document.wordCount,
        )
    }

    private fun blockToPageLines(
        block: MarkdownBlock,
        blockIndex: Int,
        charsPerLine: Int,
    ): List<PageLine> {
        return when (block) {
            is MarkdownBlock.Heading -> wrapText(block.text, charsPerLine).map { text ->
                PageLine(text, blockIndex, PageLineKind.HEADING, block.level, block.anchor)
            }

            is MarkdownBlock.Paragraph -> wrapText(block.text, charsPerLine).map { text ->
                PageLine(text, blockIndex, PageLineKind.BODY)
            }

            is MarkdownBlock.CodeBlock -> {
                val rawLines = if (block.code.isEmpty()) listOf("") else block.code.split('\n')
                rawLines.flatMap { line ->
                    if (line.isEmpty()) listOf("") else wrapText(line, charsPerLine)
                }.map { text ->
                    PageLine(text, blockIndex, PageLineKind.CODE)
                }
            }

            is MarkdownBlock.BulletList -> block.items.flatMap { item ->
                wrapWithPrefix("• ", item.text, charsPerLine)
            }.map { text ->
                PageLine(text, blockIndex, PageLineKind.LIST_ITEM)
            }

            is MarkdownBlock.NumberedList -> block.items.mapIndexed { index, item ->
                wrapWithPrefix("${block.startNumber + index}. ", item.text, charsPerLine)
            }.flatten().map { text ->
                PageLine(text, blockIndex, PageLineKind.LIST_ITEM)
            }

            is MarkdownBlock.Blockquote -> block.lines.flatMap { line ->
                wrapWithPrefix("▎ ", line, charsPerLine)
            }.map { text ->
                PageLine(text, blockIndex, PageLineKind.QUOTE)
            }

            is MarkdownBlock.HorizontalRule -> listOf(
                PageLine("──────────", blockIndex, PageLineKind.RULE),
            )
        }
    }

    private fun wrapWithPrefix(prefix: String, text: String, maxChars: Int): List<String> {
        val available = (maxChars - prefix.length).coerceAtLeast(8)
        val wrapped = wrapText(text, available)
        val indent = " ".repeat(prefix.length)
        return wrapped.mapIndexed { index, line ->
            if (index == 0) prefix + line else indent + line
        }
    }

    internal fun wrapText(text: String, maxChars: Int): List<String> {
        val limit = maxChars.coerceAtLeast(1)
        val cleaned = text.replace('\t', ' ').trimEnd()
        if (cleaned.isEmpty()) return listOf("")
        if (cleaned.length <= limit) return listOf(cleaned)
        val result = mutableListOf<String>()
        var remaining = cleaned
        while (remaining.length > limit) {
            var cut = remaining.lastIndexOf(' ', limit)
            if (cut <= 0) {
                cut = limit
            }
            val segment = remaining.substring(0, cut).trimEnd()
            if (segment.isNotEmpty()) result.add(segment)
            remaining = remaining.substring(cut).trimStart()
        }
        if (remaining.isNotEmpty()) result.add(remaining)
        return if (result.isEmpty()) listOf("") else result
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Additive-optics reading themes
// ────────────────────────────────────────────────────────────────────────────

enum class ReadingTheme(
    val displayName: String,
    val backgroundHex: String,
    val textHex: String,
    val linkHex: String,
    val accentHex: String,
    val mutedTextHex: String,
    val quoteHex: String,
    val codeBackgroundHex: String,
    val codeTextHex: String,
    val highlightHex: String,
    val backgroundTransparent: Boolean,
    val blueLightFilterPercent: Int,
) {
    /** True additive black: only glyph pixels emit light on the waveguides. */
    OBSIDIAN_TRANSPARENT(
        displayName = "Obsidian Transparent",
        backgroundHex = "#000000",
        textHex = "#E2E8F0",
        linkHex = "#38BDF8",
        accentHex = "#0EA5E9",
        mutedTextHex = "#94A3B8",
        quoteHex = "#CBD5E1",
        codeBackgroundHex = "#0B1220",
        codeTextHex = "#BAE6FD",
        highlightHex = "#FDE68A",
        backgroundTransparent = true,
        blueLightFilterPercent = 0,
    ),

    /** Low blue light amber palette for bedtime reading. */
    WARM_AMBER_NIGHT(
        displayName = "Warm Amber Night",
        backgroundHex = "#140D05",
        textHex = "#F5E6C8",
        linkHex = "#FFB454",
        accentHex = "#F59E0B",
        mutedTextHex = "#C9B08A",
        quoteHex = "#D6B98C",
        codeBackgroundHex = "#1F1608",
        codeTextHex = "#FDE68A",
        highlightHex = "#F59E0B",
        backgroundTransparent = false,
        blueLightFilterPercent = 72,
    ),

    /** Maximum contrast paper-dark palette for bright environments. */
    HIGH_CONTRAST_PAPER_DARK(
        displayName = "High Contrast Paper Dark",
        backgroundHex = "#050505",
        textHex = "#FFFFFF",
        linkHex = "#7DD3FC",
        accentHex = "#FACC15",
        mutedTextHex = "#D4D4D8",
        quoteHex = "#E5E5E5",
        codeBackgroundHex = "#111111",
        codeTextHex = "#FFFFFF",
        highlightHex = "#FDE047",
        backgroundTransparent = false,
        blueLightFilterPercent = 15,
    ),

    /** Crimson focus palette tuned to reduce peripheral distraction. */
    CRIMSON_FOCUS(
        displayName = "Crimson Focus",
        backgroundHex = "#120507",
        textHex = "#F5E6E8",
        linkHex = "#FF7A8A",
        accentHex = "#DC2626",
        mutedTextHex = "#C9A7AC",
        quoteHex = "#D9A3AA",
        codeBackgroundHex = "#1F0A0D",
        codeTextHex = "#FECDD3",
        highlightHex = "#FDE68A",
        backgroundTransparent = false,
        blueLightFilterPercent = 35,
    ),
    ;

    val isLowBlueLight: Boolean get() = blueLightFilterPercent >= 50

    fun next(): ReadingTheme {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Annotations, search & navigation models
// ────────────────────────────────────────────────────────────────────────────

data class DocumentAnnotation(
    val pageIndex: Int,
    val quote: String,
    val note: String = "",
    val colorHex: String = "#FDE68A",
    val isBookmark: Boolean = false,
    val id: String = "",
    val createdAtMs: Long = 0L,
)

data class SearchMatch(
    val pageIndex: Int,
    val snippet: String,
    val matchStart: Int,
    val matchEnd: Int,
)

enum class SwipeDirection { LEFT, RIGHT, UP, DOWN }

enum class WristFlickDirection { FORWARD, BACKWARD }

enum class DocumentFormat(val displayName: String) {
    MARKDOWN("Markdown"),
    PDF("PDF"),
    EPUB("ePub"),
}

// ────────────────────────────────────────────────────────────────────────────
// PDF / ePub -> markdown adapter
// ────────────────────────────────────────────────────────────────────────────

object DocumentImportAdapter {

    private val SCRIPT_STYLE_REGEX = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
    private val PRE_REGEX = Regex("(?is)<pre[^>]*>(.*?)</pre>")
    private val HEADING_REGEX = Regex("(?is)<h([1-6])[^>]*>(.*?)</h\\1>")
    private val LIST_ITEM_REGEX = Regex("(?is)<li[^>]*>(.*?)</li>")
    private val BLOCKQUOTE_REGEX = Regex("(?is)<blockquote[^>]*>(.*?)</blockquote>")
    private val BR_REGEX = Regex("(?i)<br\\s*/?>")
    private val BLOCK_END_REGEX = Regex("(?i)</(p|div|section|article|tr)>")
    private val HR_REGEX = Regex("(?i)<hr[^>]*>")
    private val TAG_REGEX = Regex("(?s)<[^>]+>")
    private val MULTI_NEWLINE_REGEX = Regex("\n{3,}")
    private val SPACE_BEFORE_NEWLINE_REGEX = Regex("[ \\t]+\n")
    private val NUMERIC_ENTITY_REGEX = Regex("&#(\\d+);")
    private val HEX_ENTITY_REGEX = Regex("&#[xX]([0-9a-fA-F]+);")
    private val ENTITY_REGEX = Regex("&(amp|lt|gt|quot|apos|nbsp|mdash|ndash|hellip|rsquo|lsquo|ldquo|rdquo);")
    private val SPACES_REGEX = Regex("[ \\t]+")

    fun toMarkdown(format: DocumentFormat, content: String): String = when (format) {
        DocumentFormat.MARKDOWN -> content
        DocumentFormat.EPUB -> htmlToMarkdown(content)
        DocumentFormat.PDF -> pdfPagesToMarkdown(listOf(content))
    }

    fun pdfPagesToMarkdown(pages: List<String>): String {
        return pages.map { page ->
            page.replace("\r\n", "\n").replace('\r', '\n')
                .split('\n')
                .joinToString("\n") { it.trim() }
                .trim()
        }.filter { it.isNotEmpty() }
            .joinToString("\n\n")
    }

    fun epubChaptersToMarkdown(chapters: List<String>): String =
        chapters.map { htmlToMarkdown(it) }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")

    fun htmlToMarkdown(html: String): String {
        var text = html.replace("\r\n", "\n").replace('\r', '\n')
        text = SCRIPT_STYLE_REGEX.replace(text, "")
        val codeBlocks = mutableListOf<String>()
        text = PRE_REGEX.replace(text) { match ->
            val index = codeBlocks.size
            codeBlocks.add(stripTagsAndDecode(match.groupValues[1]).trim('\n'))
            "\n\n\u0000CODE$index\u0000\n\n"
        }
        text = HEADING_REGEX.replace(text) { match ->
            val level = match.groupValues[1].toIntOrNull()?.coerceIn(1, 6) ?: 1
            val title = stripTagsOnly(match.groupValues[2])
            "\n\n${"#".repeat(level)} $title\n\n"
        }
        text = BLOCKQUOTE_REGEX.replace(text) { match ->
            val inner = stripTagsOnly(BR_REGEX.replace(match.groupValues[1], "\n"))
            val quoted = inner.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n") { "> $it" }
            "\n\n$quoted\n\n"
        }
        text = LIST_ITEM_REGEX.replace(text) { match ->
            val item = stripTagsOnly(match.groupValues[1])
            "\n- $item\n"
        }
        text = BR_REGEX.replace(text, "\n")
        text = HR_REGEX.replace(text, "\n\n---\n\n")
        text = BLOCK_END_REGEX.replace(text, "\n\n")
        text = TAG_REGEX.replace(text, "")
        text = decodeEntities(text)
        text = text.lines().joinToString("\n") { it.trim() }
        text = SPACE_BEFORE_NEWLINE_REGEX.replace(text, "\n")
        text = MULTI_NEWLINE_REGEX.replace(text, "\n\n")
        codeBlocks.forEachIndexed { index, code ->
            text = text.replace("\u0000CODE$index\u0000", "```\n$code\n```")
        }
        return text.trim()
    }

    private fun stripTagsOnly(value: String): String {
        val withoutTags = TAG_REGEX.replace(value, " ")
        return SPACES_REGEX.replace(withoutTags, " ").trim()
    }

    private fun stripTagsAndDecode(value: String): String {
        val withoutTags = TAG_REGEX.replace(value, " ")
        val decoded = decodeEntities(withoutTags)
        return SPACES_REGEX.replace(decoded, " ").trim()
    }

    private fun decodeEntities(value: String): String {
        var result = NUMERIC_ENTITY_REGEX.replace(value) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else match.value
        }
        result = HEX_ENTITY_REGEX.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else match.value
        }
        result = ENTITY_REGEX.replace(result) { match ->
            when (match.groupValues[1].lowercase()) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                "mdash" -> "—"
                "ndash" -> "–"
                "hellip" -> "…"
                "rsquo" -> "’"
                "lsquo" -> "‘"
                "ldquo" -> "“"
                "rdquo" -> "”"
                else -> match.value
            }
        }
        return result
    }
}

// ────────────────────────────────────────────────────────────────────────────
// NeuTTS clean-text extractor
// ────────────────────────────────────────────────────────────────────────────

object VoiceNarrationExtractor {

    private val LINK_REGEX = Regex("\\[([^]]+)]\\([^)]+\\)")
    private val LEADING_HEADING_REGEX = Regex("^#{1,6}\\s+")
    private val LEADING_QUOTE_REGEX = Regex("^[▎>]\\s*")
    private val LEADING_BULLET_REGEX = Regex("^[-•*+]\\s+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val MARKER_CHARS = Regex("[*`_~#>]")

    /** Strips markdown syntax and returns clean, speakable prose. */
    fun cleanText(text: String): String {
        var cleaned = LINK_REGEX.replace(text) { match -> match.groupValues[1] }
        cleaned = cleaned.replace("\r\n", "\n").replace('\r', '\n')
        val lines = cleaned.split('\n').map { rawLine ->
            var line = rawLine.trim()
            line = LEADING_HEADING_REGEX.replace(line, "")
            line = LEADING_QUOTE_REGEX.replace(line, "")
            line = LEADING_BULLET_REGEX.replace(line, "")
            line = MARKER_CHARS.replace(line, "")
            WHITESPACE_REGEX.replace(line, " ").trim()
        }
        return lines.filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** Extracts one spatial page as clean narration text for NeuTTS. */
    fun extractPage(page: SpatialPage): String {
        val parts = page.lines
            .filter { it.kind != PageLineKind.RULE }
            .map { cleanText(it.text) }
            .filter { it.isNotEmpty() }
        return parts.joinToString("\n")
    }

    /** Extracts the whole document page by page with paragraph pauses. */
    fun extractDocument(pages: List<SpatialPage>): String =
        pages.map { extractPage(it) }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
}

// ────────────────────────────────────────────────────────────────────────────
// Reader state + engine
// ────────────────────────────────────────────────────────────────────────────

data class DocumentReaderState(
    val documentId: String = "",
    val title: String = "",
    val author: String = "",
    val format: DocumentFormat = DocumentFormat.MARKDOWN,
    val document: PaginatedDocument? = null,
    val currentPageIndex: Int = 0,
    val theme: ReadingTheme = ReadingTheme.OBSIDIAN_TRANSPARENT,
    val fontSizeSp: Int = SpatialPaginator.DEFAULT_FONT_SP,
    val readingDistanceMeters: Float = SpatialPaginator.DEFAULT_READING_DISTANCE_METERS,
    val wordsPerMinute: Int = SpatialDocumentReaderEngine.DEFAULT_WPM,
    val searchQuery: String = "",
    val searchResults: List<SearchMatch> = emptyList(),
    val annotations: List<DocumentAnnotation> = emptyList(),
    val bookmarkedPages: Set<Int> = emptySet(),
    val pageTurnCount: Int = 0,
    val lastNarrationText: String = "",
) {
    val pages: List<SpatialPage> get() = document?.pages ?: emptyList()
    val pageCount: Int get() = pages.size
    val currentPage: SpatialPage? get() = pages.getOrNull(currentPageIndex)
    val toc: List<TocEntry> get() = document?.toc ?: emptyList()
    val layout: PageLayout? get() = document?.layout
    val totalWords: Int get() = document?.totalWords ?: 0
    val hasDocument: Boolean get() = document != null

    val wordsRead: Int
        get() {
            if (document == null) return 0
            val cumulative = pages.take(currentPageIndex + 1).sumOf { it.wordCount }
            return cumulative.coerceAtMost(totalWords)
        }

    val remainingWords: Int get() = (totalWords - wordsRead).coerceAtLeast(0)

    val progressPercent: Int
        get() {
            if (totalWords <= 0) return 0
            return ((wordsRead * 100f) / totalWords).roundToInt().coerceIn(0, 100)
        }

    val etaMinutes: Int
        get() {
            if (remainingWords <= 0) return 0
            return ceil(remainingWords.toDouble() / wordsPerMinute.coerceAtLeast(1)).toInt()
        }

    val progressFraction: Float get() = progressPercent / 100f

    val currentPageAnnotations: List<DocumentAnnotation>
        get() = annotations.filter { it.pageIndex == currentPageIndex }
}

class SpatialDocumentReaderEngine(
    initialMarkdown: String? = null,
) {
    private val _state = MutableStateFlow(DocumentReaderState())
    val state: StateFlow<DocumentReaderState> = _state.asStateFlow()

    private var parsedDocument: ParsedDocument? = null
    private var annotationSequence: Long = 0L

    init {
        if (initialMarkdown != null) {
            loadMarkdown(initialMarkdown)
        }
    }

    // ── Loading ─────────────────────────────────────────────────────────────

    fun loadMarkdown(
        markdown: String,
        title: String = "",
        author: String = "",
        documentId: String = "markdown-document",
    ) {
        loadParsed(markdown, DocumentFormat.MARKDOWN, title, author, documentId)
    }

    fun loadDocument(
        content: String,
        format: DocumentFormat,
        title: String = "",
        author: String = "",
        documentId: String = "imported-document",
    ) {
        val markdown = DocumentImportAdapter.toMarkdown(format, content)
        loadParsed(markdown, format, title, author, documentId)
    }

    fun loadEpub(
        chapters: List<String>,
        title: String = "",
        author: String = "",
        documentId: String = "epub-document",
    ) {
        val markdown = DocumentImportAdapter.epubChaptersToMarkdown(chapters)
        loadParsed(markdown, DocumentFormat.EPUB, title, author, documentId)
    }

    fun loadPdfPages(
        pages: List<String>,
        title: String = "",
        author: String = "",
        documentId: String = "pdf-document",
    ) {
        val markdown = DocumentImportAdapter.pdfPagesToMarkdown(pages)
        loadParsed(markdown, DocumentFormat.PDF, title, author, documentId)
    }

    private fun loadParsed(
        markdown: String,
        format: DocumentFormat,
        title: String,
        author: String,
        documentId: String,
    ) {
        val previous = _state.value
        val parsed = MarkdownDocumentParser.parse(markdown, title)
        parsedDocument = parsed
        val layout = SpatialPaginator.layoutFor(previous.fontSizeSp, previous.readingDistanceMeters)
        val paginated = SpatialPaginator.paginate(parsed, layout)
        _state.value = previous.copy(
            documentId = documentId,
            title = parsed.title,
            author = author.trim(),
            format = format,
            document = paginated,
            currentPageIndex = 0,
            searchQuery = "",
            searchResults = emptyList(),
            annotations = emptyList(),
            bookmarkedPages = emptySet(),
            pageTurnCount = 0,
            lastNarrationText = "",
        )
        annotationSequence = 0L
    }

    // ── Page navigation (swipe / wrist-flick / voice) ──────────────────────

    fun nextPage(): Boolean = goToPage(_state.value.currentPageIndex + 1)

    fun previousPage(): Boolean = goToPage(_state.value.currentPageIndex - 1)

    fun goToPage(pageIndex: Int): Boolean {
        val current = _state.value
        if (current.pageCount == 0) return false
        val target = pageIndex.coerceIn(0, current.pageCount - 1)
        if (target == current.currentPageIndex) return false
        _state.value = current.copy(
            currentPageIndex = target,
            pageTurnCount = current.pageTurnCount + 1,
            lastNarrationText = "",
        )
        return true
    }

    fun onSwipe(direction: SwipeDirection): Boolean = when (direction) {
        SwipeDirection.LEFT, SwipeDirection.UP -> nextPage()
        SwipeDirection.RIGHT, SwipeDirection.DOWN -> previousPage()
    }

    fun onWristFlick(direction: WristFlickDirection): Boolean = when (direction) {
        WristFlickDirection.FORWARD -> nextPage()
        WristFlickDirection.BACKWARD -> previousPage()
    }

    fun handleVoiceCommand(command: String): Boolean {
        val normalized = command.trim().lowercase()
        if (normalized.isEmpty()) return false
        val pageCommand = Regex("go to page (\\d+)").find(normalized)
        return when {
            normalized.contains("read this page") ||
                normalized.contains("read the page") ||
                normalized.contains("read aloud") ||
                normalized == "read this page aloud" -> {
                readCurrentPageAloud()
                true
            }

            pageCommand != null -> {
                val oneBased = pageCommand.groupValues[1].toIntOrNull() ?: return false
                goToPage(oneBased - 1)
                true
            }

            normalized.contains("next page") ||
                normalized == "next" ||
                normalized.contains("turn the page") -> {
                nextPage()
                true
            }

            normalized.contains("previous page") ||
                normalized.contains("back a page") ||
                normalized == "previous" ||
                normalized == "back" -> {
                previousPage()
                true
            }

            normalized.contains("bookmark") -> {
                bookmarkCurrentPage()
                true
            }

            normalized.contains("warm amber") || normalized.contains("night mode") -> {
                setTheme(ReadingTheme.WARM_AMBER_NIGHT)
                true
            }

            normalized.contains("obsidian") || normalized.contains("transparent mode") -> {
                setTheme(ReadingTheme.OBSIDIAN_TRANSPARENT)
                true
            }

            else -> false
        }
    }

    fun goToToc(anchor: String): Boolean {
        val key = anchor.trim()
        if (key.isEmpty()) return false
        val entry = _state.value.toc.firstOrNull { it.anchor == key }
            ?: _state.value.toc.firstOrNull { it.title.equals(key, ignoreCase = true) }
        if (entry == null) return false
        goToPage(entry.pageIndex)
        return true
    }

    fun jumpToTocEntry(entry: TocEntry): Boolean {
        if (_state.value.pageCount == 0) return false
        goToPage(entry.pageIndex)
        return true
    }

    // ── Typography & themes ────────────────────────────────────────────────

    fun setFontSizeSp(fontSizeSp: Int): Int {
        val current = _state.value
        val clamped = fontSizeSp.coerceIn(
            SpatialPaginator.MIN_FONT_SP,
            SpatialPaginator.MAX_FONT_SP,
        )
        if (clamped == current.fontSizeSp) return clamped
        applyLayout(clamped, current.readingDistanceMeters)
        return clamped
    }

    /** Pinch out (factor > 1) grows text; pinch in shrinks it within 12..32sp. */
    fun onPinchZoom(pinchFactor: Float): Int {
        if (pinchFactor.isNaN() || pinchFactor <= 0f) return _state.value.fontSizeSp
        val current = _state.value.fontSizeSp
        val target = (current * pinchFactor).roundToInt().coerceIn(
            SpatialPaginator.MIN_FONT_SP,
            SpatialPaginator.MAX_FONT_SP,
        )
        setFontSizeSp(target)
        return _state.value.fontSizeSp
    }

    fun setReadingDistanceMeters(distanceMeters: Float): Float {
        val current = _state.value
        val clamped = if (distanceMeters.isNaN()) {
            current.readingDistanceMeters
        } else {
            distanceMeters.coerceIn(
                SpatialPaginator.MIN_READING_DISTANCE_METERS,
                SpatialPaginator.MAX_READING_DISTANCE_METERS,
            )
        }
        if (clamped == current.readingDistanceMeters) return clamped
        applyLayout(current.fontSizeSp, clamped)
        return clamped
    }

    fun setTheme(theme: ReadingTheme) {
        _state.value = _state.value.copy(theme = theme)
    }

    fun cycleTheme(): ReadingTheme {
        val next = _state.value.theme.next()
        _state.value = _state.value.copy(theme = next)
        return next
    }

    private fun applyLayout(fontSizeSp: Int, readingDistanceMeters: Float) {
        val current = _state.value
        val parsed = parsedDocument
        if (parsed == null) {
            _state.value = current.copy(
                fontSizeSp = fontSizeSp,
                readingDistanceMeters = readingDistanceMeters,
            )
            return
        }
        val anchorBlock = current.currentPage?.firstBlockIndex
        val layout = SpatialPaginator.layoutFor(fontSizeSp, readingDistanceMeters)
        val paginated = SpatialPaginator.paginate(parsed, layout)
        val targetPage = findPageForBlock(paginated, anchorBlock)
        val updated = current.copy(
            fontSizeSp = fontSizeSp,
            readingDistanceMeters = readingDistanceMeters,
            document = paginated,
            currentPageIndex = targetPage,
            searchResults = if (current.searchQuery.isNotBlank()) {
                findMatches(paginated.pages, current.searchQuery)
            } else {
                emptyList()
            },
        )
        _state.value = updated
    }

    private fun findPageForBlock(document: PaginatedDocument, blockIndex: Int?): Int {
        if (blockIndex == null || document.pages.isEmpty()) return 0
        val index = document.pages.indexOfFirst { page ->
            page.lines.any { line -> line.blockIndex >= blockIndex }
        }
        return if (index >= 0) index else document.pages.lastIndex
    }

    // ── Full-text search ───────────────────────────────────────────────────

    fun search(query: String): List<SearchMatch> {
        val current = _state.value
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _state.value = current.copy(searchQuery = "", searchResults = emptyList())
            return emptyList()
        }
        val matches = findMatches(current.pages, trimmed)
        _state.value = current.copy(searchQuery = trimmed, searchResults = matches)
        return matches
    }

    fun clearSearch() {
        _state.value = _state.value.copy(searchQuery = "", searchResults = emptyList())
    }

    private fun findMatches(pages: List<SpatialPage>, query: String): List<SearchMatch> {
        if (query.isBlank()) return emptyList()
        val results = mutableListOf<SearchMatch>()
        val needle = query.lowercase()
        pages.forEach { page ->
            val text = page.searchableText
            if (text.isEmpty()) return@forEach
            val haystack = text.lowercase()
            var fromIndex = 0
            while (results.size < MAX_SEARCH_RESULTS) {
                val hit = haystack.indexOf(needle, fromIndex)
                if (hit < 0) break
                val windowStart = (hit - SNIPPET_BEFORE).coerceAtLeast(0)
                val windowEnd = (hit + needle.length + SNIPPET_AFTER).coerceAtMost(text.length)
                val prefix = if (windowStart > 0) "…" else ""
                val suffix = if (windowEnd < text.length) "…" else ""
                val snippet = prefix + text.substring(windowStart, windowEnd) + suffix
                val matchStart = prefix.length + (hit - windowStart)
                results.add(
                    SearchMatch(
                        pageIndex = page.index,
                        snippet = snippet,
                        matchStart = matchStart,
                        matchEnd = matchStart + query.length,
                    ),
                )
                fromIndex = hit + needle.length.coerceAtLeast(1)
            }
        }
        return results
    }

    // ── Highlights, bookmarks & annotations ────────────────────────────────

    fun addAnnotation(
        pageIndex: Int,
        quote: String,
        note: String = "",
        colorHex: String = ReadingTheme.OBSIDIAN_TRANSPARENT.highlightHex,
        isBookmark: Boolean = false,
    ): DocumentAnnotation? {
        val current = _state.value
        if (current.pageCount == 0) return null
        if (quote.isBlank() && !isBookmark) return null
        val targetPage = pageIndex.coerceIn(0, current.pageCount - 1)
        val annotation = DocumentAnnotation(
            pageIndex = targetPage,
            quote = quote.trim(),
            note = note.trim(),
            colorHex = colorHex.trim().ifEmpty { current.theme.highlightHex },
            isBookmark = isBookmark,
            id = "annotation-${++annotationSequence}",
            createdAtMs = annotationSequence,
        )
        val updatedBookmarks = if (isBookmark) {
            current.bookmarkedPages + targetPage
        } else {
            current.bookmarkedPages
        }
        _state.value = current.copy(
            annotations = current.annotations + annotation,
            bookmarkedPages = updatedBookmarks,
        )
        return annotation
    }

    fun highlightPassage(
        quote: String,
        note: String = "",
        colorHex: String = _state.value.theme.highlightHex,
        pageIndex: Int = _state.value.currentPageIndex,
    ): DocumentAnnotation? = addAnnotation(
        pageIndex = pageIndex,
        quote = quote,
        note = note,
        colorHex = colorHex,
        isBookmark = false,
    )

    fun bookmarkCurrentPage(note: String = ""): DocumentAnnotation? {
        val current = _state.value
        val page = current.currentPage ?: return null
        val quote = page.searchableText.take(BOOKMARK_QUOTE_LIMIT).trim()
        return addAnnotation(
            pageIndex = current.currentPageIndex,
            quote = quote,
            note = note,
            colorHex = current.theme.accentHex,
            isBookmark = true,
        )
    }

    fun removeAnnotation(annotationId: String): Boolean {
        val current = _state.value
        val target = current.annotations.firstOrNull { it.id == annotationId } ?: return false
        val remaining = current.annotations.filterNot { it.id == annotationId }
        val bookmarks = remaining.filter { it.isBookmark }.map { it.pageIndex }.toSet()
        _state.value = current.copy(
            annotations = remaining,
            bookmarkedPages = bookmarks,
        )
        return true
    }

    fun annotationsForPage(pageIndex: Int): List<DocumentAnnotation> =
        _state.value.annotations.filter { it.pageIndex == pageIndex }

    // ── Reading speed, progress & narration ────────────────────────────────

    fun setWordsPerMinute(wordsPerMinute: Int): Int {
        val clamped = wordsPerMinute.coerceIn(MIN_WPM, MAX_WPM)
        _state.value = _state.value.copy(wordsPerMinute = clamped)
        return clamped
    }

    /** NeuTTS clean-text extraction of the visible page. */
    fun readCurrentPageAloud(): String {
        val current = _state.value
        val page = current.currentPage ?: return ""
        val narration = VoiceNarrationExtractor.extractPage(page)
        _state.value = current.copy(lastNarrationText = narration)
        return narration
    }

    fun narrationForCurrentPage(): String {
        val page = _state.value.currentPage ?: return ""
        return VoiceNarrationExtractor.extractPage(page)
    }

    companion object {
        const val DEFAULT_WPM = 220
        const val MIN_WPM = 100
        const val MAX_WPM = 600
        private const val SNIPPET_BEFORE = 36
        private const val SNIPPET_AFTER = 44
        private const val MAX_SEARCH_RESULTS = 200
        private const val BOOKMARK_QUOTE_LIMIT = 160
    }
}
