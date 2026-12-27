package com.bloodaura.workspace.productivity

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

// ────────────────────────────────────────────────────────────────────────────
// Spatial PDF models
// ────────────────────────────────────────────────────────────────────────────

const val PDF_DARK_PAPER_BACKGROUND_HEX = "#000000"
const val PDF_LIGHT_PAPER_BACKGROUND_HEX = "#FAF7EE"
const val PDF_DEFAULT_HIGHLIGHT_COLOR_HEX = "#FDE68A"
const val PDF_DEFAULT_MARGIN_NOTE_COLOR_HEX = "#93C5FD"
const val PDF_DEFAULT_BOOKMARK_COLOR_HEX = "#F59E0B"

private val PDF_WORD_REGEX = Regex("[\\p{L}\\p{N}]+")
private val PDF_WHITESPACE_REGEX = Regex("\\s+")
private val PDF_HEX_COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")

/** One page of a multi-page spatial PDF document. */
@Serializable
data class PdfDocumentPage(
    val index: Int = 0,
    val text: String = "",
    val widthPt: Float = 612f,
    val heightPt: Float = 792f,
    val label: String = "",
) {
    val wordCount: Int get() = PDF_WORD_REGEX.findAll(text).count()

    val normalizedText: String get() = PDF_WHITESPACE_REGEX.replace(text, " ").trim()

    val excerpt: String
        get() = normalizedText.take(160).ifBlank { label.ifBlank { "Page ${index + 1}" } }
}

/** Table-of-contents / outline entry that jumps to a page in the PDF. */
@Serializable
data class PdfOutlineEntry(
    val title: String,
    val pageIndex: Int,
    val level: Int = 0,
    val id: String = "",
)

/** How many PDF pages are laid out across the spatial workspace at once. */
enum class PdfLayoutMode(
    val displayName: String,
    val panelCount: Int,
) {
    SINGLE_PAGE("Single Page", 1),
    TWO_UP_SPREAD("2-Up Spread", 2),
    THREE_PANEL_RESEARCH_WALL("3-Panel Research Wall", 3),
    ;

    fun next(): PdfLayoutMode = entries[(ordinal + 1) % entries.size]
}

/** Which margin a [PdfAnnotation] note is pinned to. */
@Serializable
enum class PdfMarginSide { LEFT, RIGHT }

/** Kind of persisted PDF annotation. */
@Serializable
enum class PdfAnnotationKind { HIGHLIGHT, MARGIN_NOTE, BOOKMARK }

/**
 * Persistent annotation on a PDF page: colored text highlight, margin note,
 * or bookmark. Serialized with kotlinx.serialization for workspace snapshots.
 */
@Serializable
data class PdfAnnotation(
    val id: String,
    val pageIndex: Int,
    val kind: PdfAnnotationKind = PdfAnnotationKind.HIGHLIGHT,
    val quote: String = "",
    val note: String = "",
    val colorHex: String = PDF_DEFAULT_HIGHLIGHT_COLOR_HEX,
    val marginSide: PdfMarginSide = PdfMarginSide.RIGHT,
    val createdAtMs: Long = 0L,
) {
    val isHighlight: Boolean get() = kind == PdfAnnotationKind.HIGHLIGHT
    val isMarginNote: Boolean get() = kind == PdfAnnotationKind.MARGIN_NOTE
    val isBookmark: Boolean get() = kind == PdfAnnotationKind.BOOKMARK
}

/** One hit from a page-range PDF search. */
@Serializable
data class PdfSearchMatch(
    val pageIndex: Int,
    val snippet: String,
    val matchStart: Int,
    val matchEnd: Int,
    val matchedText: String = "",
)

/** Immutable snapshot of the spatial PDF reader state. */
data class PdfReaderState(
    val documentId: String = "",
    val title: String = "",
    val author: String = "",
    val pages: List<PdfDocumentPage> = emptyList(),
    val outline: List<PdfOutlineEntry> = emptyList(),
    val currentPageIndex: Int = 0,
    val layoutMode: PdfLayoutMode = PdfLayoutMode.SINGLE_PAGE,
    val readingDistanceMeters: Float = SpatialPdfReaderEngine.DEFAULT_READING_DISTANCE_METERS,
    val curvatureDegrees: Float = SpatialPdfReaderEngine.DEFAULT_CURVATURE_DEGREES,
    val darkPaperInversion: Boolean = true,
    val searchQuery: String = "",
    val searchResults: List<PdfSearchMatch> = emptyList(),
    val annotations: List<PdfAnnotation> = emptyList(),
    val bookmarkedPages: Set<Int> = emptySet(),
    val rollingPagesPerMinute: Float = SpatialPdfReaderEngine.DEFAULT_PAGES_PER_MINUTE,
    val pageTurnCount: Int = 0,
    val readingHistorySize: Int = 0,
) {
    val hasDocument: Boolean get() = pages.isNotEmpty()
    val pageCount: Int get() = pages.size
    val currentPage: PdfDocumentPage? get() = pages.getOrNull(currentPageIndex)

    /** Page slots for the active layout; `null` marks an empty panel. */
    val panelSlots: List<Int?>
        get() {
            if (pages.isEmpty()) return emptyList()
            return when (layoutMode) {
                PdfLayoutMode.SINGLE_PAGE -> listOf(currentPageIndex.takeIf { it in pages.indices })
                PdfLayoutMode.TWO_UP_SPREAD -> {
                    val start = (currentPageIndex / 2) * 2
                    listOf(start, start + 1).map { it.takeIf { page -> page in pages.indices } }
                }

                PdfLayoutMode.THREE_PANEL_RESEARCH_WALL -> {
                    listOf(currentPageIndex - 1, currentPageIndex, currentPageIndex + 1)
                        .map { it.takeIf { page -> page in pages.indices } }
                }
            }
        }

    /** Indices of all pages currently visible across the active layout panels. */
    val visiblePages: List<Int> get() = panelSlots.filterNotNull()

    /** Additive-optics background: true `#000000` when dark-paper inversion is on. */
    val backgroundHex: String
        get() = if (darkPaperInversion) {
            PDF_DARK_PAPER_BACKGROUND_HEX
        } else {
            PDF_LIGHT_PAPER_BACKGROUND_HEX
        }

    val textHex: String
        get() = if (darkPaperInversion) "#E2E8F0" else "#1F2937"

    val isBackgroundTransparent: Boolean
        get() = darkPaperInversion && backgroundHex == PDF_DARK_PAPER_BACKGROUND_HEX

    val wordsWritten: Int
        get() = pages.take(currentPageIndex + 1).sumOf { it.wordCount }

    val totalWords: Int get() = pages.sumOf { it.wordCount }

    /** Weighted reading progress in percent (current page counts as read). */
    val progressPercent: Int
        get() {
            if (pages.isEmpty()) return 0
            val weights = pages.map { it.wordCount.coerceAtLeast(1) }
            val total = weights.sum()
            if (total <= 0) return 0
            val read = weights.take(currentPageIndex + 1).sum()
            return ((read * 100f) / total).roundToInt().coerceIn(0, 100)
        }

    val progressFraction: Float get() = progressPercent / 100f

    /** Pages left after the focused page. */
    val remainingPages: Int
        get() = if (pages.isEmpty()) 0 else (pages.lastIndex - currentPageIndex).coerceAtLeast(0)

    val pagesPerMinute: Float
        get() = rollingPagesPerMinute.takeIf { it.isFinite() && it > 0f }
            ?: SpatialPdfReaderEngine.DEFAULT_PAGES_PER_MINUTE

    /** Estimated minutes remaining from rolling pages-per-minute. */
    val etaMinutes: Int
        get() {
            val remaining = remainingPages
            if (remaining <= 0) return 0
            return ceil(remaining.toDouble() / pagesPerMinute).toInt()
        }

    /** Estimated seconds remaining from rolling pages-per-minute. */
    val etaSeconds: Int
        get() {
            val remaining = remainingPages
            if (remaining <= 0) return 0
            return ceil(remaining * 60.0 / pagesPerMinute).toInt()
        }

    val currentPageAnnotations: List<PdfAnnotation>
        get() = annotations.filter { it.pageIndex == currentPageIndex }

    val currentPageBookmarked: Boolean
        get() = currentPageIndex in bookmarkedPages

    val currentPageMarginNotes: List<PdfAnnotation>
        get() = annotations.filter {
            it.pageIndex == currentPageIndex && it.kind == PdfAnnotationKind.MARGIN_NOTE
        }
}

// ────────────────────────────────────────────────────────────────────────────
// Engine
// ────────────────────────────────────────────────────────────────────────────

class SpatialPdfReaderEngine(
    initialPages: List<String>? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val MIN_READING_DISTANCE_METERS = 1.2f
        const val MAX_READING_DISTANCE_METERS = 3.0f
        const val DEFAULT_READING_DISTANCE_METERS = 2.0f

        const val MIN_CURVATURE_DEGREES = 0f
        const val MAX_CURVATURE_DEGREES = 45f
        const val DEFAULT_CURVATURE_DEGREES = 20f

        const val DEFAULT_PAGES_PER_MINUTE = 1.0f
        const val ROLLING_WINDOW_TRANSITIONS = 5

        const val SEARCH_CONTEXT_CHARS = 32
        const val MAX_SEARCH_RESULTS = 200
    }

    private data class PageVisit(val pageIndex: Int, val timestampMs: Long)

    private val _state = MutableStateFlow(PdfReaderState())
    val state: StateFlow<PdfReaderState> = _state.asStateFlow()

    private val visits = mutableListOf<PageVisit>()
    private var annotationSequence: Long = 0L

    init {
        if (initialPages != null) {
            loadPdf(initialPages)
        }
    }

    // ── Loading ─────────────────────────────────────────────────────────────

    fun loadPdf(
        pages: List<String>,
        title: String = "Untitled PDF",
        author: String = "",
        outline: List<PdfOutlineEntry> = emptyList(),
        documentId: String = "pdf-document",
    ) {
        val documentPages = pages.mapIndexed { index, text ->
            PdfDocumentPage(index = index, text = text)
        }
        val resolvedTitle = title.trim().ifEmpty { "Untitled PDF" }
        val resolvedOutline = if (documentPages.isEmpty()) {
            emptyList()
        } else {
            outline.map { entry ->
                entry.copy(pageIndex = entry.pageIndex.coerceIn(0, documentPages.lastIndex))
            }
        }
        annotationSequence = 0L
        visits.clear()
        if (documentPages.isNotEmpty()) {
            visits.add(PageVisit(0, clock()))
        }
        val previous = _state.value
        _state.value = previous.copy(
            documentId = documentId,
            title = resolvedTitle,
            author = author.trim(),
            pages = documentPages,
            outline = resolvedOutline,
            currentPageIndex = 0,
            searchQuery = "",
            searchResults = emptyList(),
            annotations = emptyList(),
            bookmarkedPages = emptySet(),
            rollingPagesPerMinute = DEFAULT_PAGES_PER_MINUTE,
            pageTurnCount = 0,
            readingHistorySize = visits.size,
        )
    }

    fun loadPdfDocument(
        pages: List<PdfDocumentPage>,
        title: String = "Untitled PDF",
        author: String = "",
        outline: List<PdfOutlineEntry> = emptyList(),
        documentId: String = "pdf-document",
    ) {
        val normalized = pages.mapIndexed { index, page -> page.copy(index = index) }
        loadPdf(
            pages = normalized.map { it.text },
            title = title,
            author = author,
            outline = outline,
            documentId = documentId,
        )
        if (normalized.any { it.widthPt != 612f || it.heightPt != 792f || it.label.isNotEmpty() }) {
            _state.value = _state.value.copy(pages = normalized)
        }
    }

    // ── Layout, distance & curvature ───────────────────────────────────────

    fun setLayoutMode(mode: PdfLayoutMode): PdfLayoutMode {
        _state.value = _state.value.copy(layoutMode = mode)
        return mode
    }

    fun cycleLayoutMode(): PdfLayoutMode {
        val next = _state.value.layoutMode.next()
        _state.value = _state.value.copy(layoutMode = next)
        return next
    }

    fun setReadingDistanceMeters(distanceMeters: Float): Float {
        val current = _state.value.readingDistanceMeters
        val clamped = if (distanceMeters.isNaN()) {
            current
        } else {
            distanceMeters.coerceIn(MIN_READING_DISTANCE_METERS, MAX_READING_DISTANCE_METERS)
        }
        if (clamped != current) {
            _state.value = _state.value.copy(readingDistanceMeters = clamped)
        }
        return clamped
    }

    fun setCurvatureDegrees(curvatureDegrees: Float): Float {
        val current = _state.value.curvatureDegrees
        val clamped = if (curvatureDegrees.isNaN()) {
            current
        } else {
            curvatureDegrees.coerceIn(MIN_CURVATURE_DEGREES, MAX_CURVATURE_DEGREES)
        }
        if (clamped != current) {
            _state.value = _state.value.copy(curvatureDegrees = clamped)
        }
        return clamped
    }

    // ── Additive-optics dark-paper inversion ───────────────────────────────

    fun setDarkPaperInversion(enabled: Boolean) {
        _state.value = _state.value.copy(darkPaperInversion = enabled)
    }

    fun toggleDarkPaperInversion(): Boolean {
        val next = !_state.value.darkPaperInversion
        _state.value = _state.value.copy(darkPaperInversion = next)
        return next
    }

    // ── Page navigation, outline jumps & rolling pace ──────────────────────

    fun nextPage(): Boolean = goToPage(_state.value.currentPageIndex + 1)

    fun previousPage(): Boolean = goToPage(_state.value.currentPageIndex - 1)

    fun goToPage(pageIndex: Int): Boolean {
        val current = _state.value
        if (current.pageCount == 0) return false
        val target = pageIndex.coerceIn(0, current.pageCount - 1)
        if (target == current.currentPageIndex) return false
        recordVisit(target)
        _state.value = current.copy(
            currentPageIndex = target,
            pageTurnCount = current.pageTurnCount + 1,
            rollingPagesPerMinute = computeRollingPagesPerMinute(),
            readingHistorySize = visits.size,
        )
        return true
    }

    /** Jumps to an outline entry matched by id or title (case-insensitive). */
    fun jumpToOutline(query: String): Boolean {
        val key = query.trim()
        if (key.isEmpty()) return false
        val state = _state.value
        if (!state.hasDocument) return false
        val entry = state.outline.firstOrNull { it.id.isNotEmpty() && it.id.equals(key, ignoreCase = true) }
            ?: state.outline.firstOrNull { it.title.equals(key, ignoreCase = true) }
            ?: return false
        val target = entry.pageIndex.coerceIn(0, state.pageCount - 1)
        if (target == state.currentPageIndex) return true
        return goToPage(target)
    }

    fun jumpToOutline(entry: PdfOutlineEntry): Boolean {
        val state = _state.value
        if (!state.hasDocument) return false
        val target = entry.pageIndex.coerceIn(0, state.pageCount - 1)
        if (target == state.currentPageIndex) return true
        return goToPage(target)
    }

    private fun recordVisit(pageIndex: Int) {
        visits.add(PageVisit(pageIndex, clock()))
        while (visits.size > ROLLING_WINDOW_TRANSITIONS + 1) {
            visits.removeAt(0)
        }
    }

    private fun computeRollingPagesPerMinute(): Float {
        if (visits.size < 2) return DEFAULT_PAGES_PER_MINUTE
        val first = visits.first()
        val last = visits.last()
        val elapsedMs = last.timestampMs - first.timestampMs
        val pagesRead = last.pageIndex - first.pageIndex
        if (elapsedMs <= 0L || pagesRead <= 0) return DEFAULT_PAGES_PER_MINUTE
        val ppm = (pagesRead * 60_000.0 / elapsedMs).toFloat()
        return if (ppm.isFinite() && ppm > 0f) ppm else DEFAULT_PAGES_PER_MINUTE
    }

    // ── Annotations & bookmarks ────────────────────────────────────────────

    fun highlightPassage(
        quote: String,
        note: String = "",
        colorHex: String = PDF_DEFAULT_HIGHLIGHT_COLOR_HEX,
        pageIndex: Int = _state.value.currentPageIndex,
    ): PdfAnnotation? {
        val trimmedQuote = quote.trim()
        if (trimmedQuote.isEmpty()) return null
        val state = _state.value
        if (!state.hasDocument) return null
        return addAnnotationInternal(
            pageIndex = pageIndex.coerceIn(0, state.pageCount - 1),
            kind = PdfAnnotationKind.HIGHLIGHT,
            quote = trimmedQuote,
            note = note.trim(),
            colorHex = normalizeColor(colorHex, PDF_DEFAULT_HIGHLIGHT_COLOR_HEX),
            marginSide = PdfMarginSide.RIGHT,
        )
    }

    fun addMarginNote(
        note: String,
        quote: String = "",
        colorHex: String = PDF_DEFAULT_MARGIN_NOTE_COLOR_HEX,
        marginSide: PdfMarginSide = PdfMarginSide.RIGHT,
        pageIndex: Int = _state.value.currentPageIndex,
    ): PdfAnnotation? {
        val trimmedNote = note.trim()
        if (trimmedNote.isEmpty()) return null
        val state = _state.value
        if (!state.hasDocument) return null
        return addAnnotationInternal(
            pageIndex = pageIndex.coerceIn(0, state.pageCount - 1),
            kind = PdfAnnotationKind.MARGIN_NOTE,
            quote = quote.trim(),
            note = trimmedNote,
            colorHex = normalizeColor(colorHex, PDF_DEFAULT_MARGIN_NOTE_COLOR_HEX),
            marginSide = marginSide,
        )
    }

    fun bookmarkCurrentPage(note: String = ""): PdfAnnotation? {
        val state = _state.value
        val page = state.currentPage ?: return null
        val existing = state.annotations.firstOrNull {
            it.kind == PdfAnnotationKind.BOOKMARK && it.pageIndex == state.currentPageIndex
        }
        if (existing != null) return existing
        val annotation = PdfAnnotation(
            id = nextAnnotationId("bookmark"),
            pageIndex = state.currentPageIndex,
            kind = PdfAnnotationKind.BOOKMARK,
            quote = page.excerpt,
            note = note.trim(),
            colorHex = PDF_DEFAULT_BOOKMARK_COLOR_HEX,
            marginSide = PdfMarginSide.RIGHT,
            createdAtMs = clock(),
        )
        val updatedAnnotations = state.annotations + annotation
        _state.value = state.copy(
            annotations = updatedAnnotations,
            bookmarkedPages = updatedAnnotations
                .filter { it.kind == PdfAnnotationKind.BOOKMARK }
                .map { it.pageIndex }
                .toSet(),
        )
        return annotation
    }

    fun removeAnnotation(id: String): Boolean {
        val key = id.trim()
        if (key.isEmpty()) return false
        val state = _state.value
        val target = state.annotations.firstOrNull { it.id == key } ?: return false
        val updated = state.annotations.filterNot { it.id == target.id }
        _state.value = state.copy(
            annotations = updated,
            bookmarkedPages = updated
                .filter { it.kind == PdfAnnotationKind.BOOKMARK }
                .map { it.pageIndex }
                .toSet(),
        )
        return true
    }

    fun annotationsForPage(pageIndex: Int): List<PdfAnnotation> =
        _state.value.annotations.filter { it.pageIndex == pageIndex }

    private fun addAnnotationInternal(
        pageIndex: Int,
        kind: PdfAnnotationKind,
        quote: String,
        note: String,
        colorHex: String,
        marginSide: PdfMarginSide,
    ): PdfAnnotation {
        val prefix = when (kind) {
            PdfAnnotationKind.HIGHLIGHT -> "highlight"
            PdfAnnotationKind.MARGIN_NOTE -> "margin"
            PdfAnnotationKind.BOOKMARK -> "bookmark"
        }
        val annotation = PdfAnnotation(
            id = nextAnnotationId(prefix),
            pageIndex = pageIndex,
            kind = kind,
            quote = quote,
            note = note,
            colorHex = colorHex,
            marginSide = marginSide,
            createdAtMs = clock(),
        )
        val state = _state.value
        _state.value = state.copy(annotations = state.annotations + annotation)
        return annotation
    }

    private fun nextAnnotationId(prefix: String): String {
        annotationSequence += 1L
        return "$prefix-${annotationSequence.toString().padStart(2, '0')}"
    }

    private fun normalizeColor(colorHex: String, fallback: String): String {
        val trimmed = colorHex.trim()
        return if (PDF_HEX_COLOR_REGEX.matches(trimmed)) trimmed else fallback
    }

    // ── Page-range search ──────────────────────────────────────────────────

    fun search(
        query: String,
        startPage: Int = 0,
        endPage: Int = Int.MAX_VALUE,
    ): List<PdfSearchMatch> {
        val state = _state.value
        val trimmed = query.trim()
        if (trimmed.isEmpty() || !state.hasDocument) {
            _state.value = state.copy(searchQuery = "", searchResults = emptyList())
            return emptyList()
        }
        val from = startPage.coerceIn(0, state.pageCount - 1)
        val to = endPage.coerceIn(0, state.pageCount - 1)
        if (from > to) {
            _state.value = state.copy(searchQuery = trimmed, searchResults = emptyList())
            return emptyList()
        }
        val results = mutableListOf<PdfSearchMatch>()
        for (pageIndex in from..to) {
            if (results.size >= MAX_SEARCH_RESULTS) break
            val page = state.pages[pageIndex]
            val haystack = page.normalizedText
            if (haystack.isEmpty()) continue
            var searchFrom = 0
            while (results.size < MAX_SEARCH_RESULTS) {
                val hit = haystack.indexOf(trimmed, startIndex = searchFrom, ignoreCase = true)
                if (hit < 0) break
                val contextStart = max(0, hit - SEARCH_CONTEXT_CHARS)
                val contextEnd = min(haystack.length, hit + trimmed.length + SEARCH_CONTEXT_CHARS)
                val prefix = if (contextStart > 0) "…" else ""
                val suffix = if (contextEnd < haystack.length) "…" else ""
                val snippet = prefix + haystack.substring(contextStart, contextEnd) + suffix
                val matchStart = prefix.length + (hit - contextStart)
                val matchEnd = matchStart + trimmed.length
                results.add(
                    PdfSearchMatch(
                        pageIndex = pageIndex,
                        snippet = snippet,
                        matchStart = matchStart,
                        matchEnd = matchEnd,
                        matchedText = haystack.substring(hit, hit + trimmed.length),
                    ),
                )
                searchFrom = hit + max(1, trimmed.length)
            }
        }
        _state.value = state.copy(searchQuery = trimmed, searchResults = results)
        return results
    }

    fun clearSearch() {
        _state.value = _state.value.copy(searchQuery = "", searchResults = emptyList())
    }
}
