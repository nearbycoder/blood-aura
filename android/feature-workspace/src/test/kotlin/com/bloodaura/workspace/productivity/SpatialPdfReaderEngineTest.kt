package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraJson
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialPdfReaderEngineTest {

    private fun samplePages(count: Int = 8): List<String> =
        (0 until count).map { index ->
            "Page ${index + 1} body text about spatial reading, optics, and research. " +
                "Repeated filler sentence number ${index + 1}."
        }

    private fun sampleOutline(): List<PdfOutlineEntry> = listOf(
        PdfOutlineEntry(title = "Introduction", pageIndex = 0, level = 0, id = "intro"),
        PdfOutlineEntry(title = "Methods", pageIndex = 3, level = 1, id = "methods"),
        PdfOutlineEntry(title = "Results", pageIndex = 6, level = 1, id = "results"),
    )

    private fun loadedEngine(
        count: Int = 8,
        clock: () -> Long = { 0L },
    ): SpatialPdfReaderEngine =
        SpatialPdfReaderEngine(clock = clock).apply {
            loadPdf(
                pages = samplePages(count),
                title = "Spatial PDF Study",
                author = "Dr. Optics",
                outline = sampleOutline(),
            )
        }

    // ── Loading & initial state ─────────────────────────────────────────────

    @Test
    fun initialState_isSafeAndEmpty() {
        val engine = SpatialPdfReaderEngine()
        val state = engine.state.value
        assertFalse(state.hasDocument)
        assertEquals(0, state.pageCount)
        assertNull(state.currentPage)
        assertEquals(0, state.progressPercent)
        assertEquals(0, state.etaMinutes)
        assertEquals(PdfLayoutMode.SINGLE_PAGE, state.layoutMode)
        assertTrue(state.darkPaperInversion)
        assertEquals("#000000", state.backgroundHex)
        assertTrue(state.isBackgroundTransparent)
        assertEquals(2.0f, state.readingDistanceMeters, 0.0001f)
        assertEquals(20f, state.curvatureDegrees, 0.0001f)
        assertFalse(engine.nextPage())
        assertFalse(engine.previousPage())
        assertFalse(engine.jumpToOutline("intro"))
        assertNull(engine.bookmarkCurrentPage())
        assertNull(engine.highlightPassage("quote"))
        assertNull(engine.addMarginNote("note"))
    }

    @Test
    fun loadPdf_publishesMultiPageDocumentAndMetadata() {
        val engine = loadedEngine()
        val state = engine.state.value
        assertTrue(state.hasDocument)
        assertEquals("Spatial PDF Study", state.title)
        assertEquals("Dr. Optics", state.author)
        assertEquals(8, state.pageCount)
        assertEquals(0, state.currentPage!!.index)
        assertTrue(state.currentPage!!.text.contains("Page 1 body text"))
        assertEquals(3, state.outline.size)
        assertEquals("pdf-document", state.documentId)
    }

    @Test
    fun loadPdf_clampsOutlinePageIndicesAndDefaultsBlankTitle() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdf(
            pages = listOf("one", "two"),
            title = "   ",
            outline = listOf(
                PdfOutlineEntry("Start", -4),
                PdfOutlineEntry("End", 99),
            ),
        )
        val state = engine.state.value
        assertEquals("Untitled PDF", state.title)
        assertEquals(0, state.outline[0].pageIndex)
        assertEquals(1, state.outline[1].pageIndex)
    }

    @Test
    fun loadPdfDocument_preservesPageGeometryAndLabels() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdfDocument(
            pages = listOf(
                PdfDocumentPage(text = "cover", widthPt = 595f, heightPt = 842f, label = "Cover"),
                PdfDocumentPage(text = "chapter"),
            ),
            title = "A4 Paper",
        )
        val state = engine.state.value
        assertEquals(2, state.pageCount)
        assertEquals(listOf(0, 1), state.pages.map { it.index })
        assertEquals(595f, state.pages[0].widthPt, 0.001f)
        assertEquals("Cover", state.pages[0].label)
        assertEquals("Cover", state.pages[0].excerpt)
    }

    // ── Layouts ─────────────────────────────────────────────────────────────

    @Test
    fun singlePageLayout_showsOnlyFocusedPage() {
        val engine = loadedEngine(6)
        engine.goToPage(2)
        val state = engine.state.value
        assertEquals(PdfLayoutMode.SINGLE_PAGE, state.layoutMode)
        assertEquals(listOf(2), state.visiblePages)
        assertEquals(listOf<Int?>(2), state.panelSlots)
    }

    @Test
    fun twoUpSpread_groupsPagesIntoPairsAndHandlesLastOddPage() {
        val engine = loadedEngine(5)
        engine.setLayoutMode(PdfLayoutMode.TWO_UP_SPREAD)
        assertEquals(PdfLayoutMode.TWO_UP_SPREAD, engine.state.value.layoutMode)

        engine.goToPage(0)
        assertEquals(listOf(0, 1), engine.state.value.visiblePages)
        assertEquals(listOf<Int?>(0, 1), engine.state.value.panelSlots)

        engine.goToPage(1)
        assertEquals(listOf(0, 1), engine.state.value.visiblePages)

        engine.goToPage(2)
        assertEquals(listOf(2, 3), engine.state.value.visiblePages)

        engine.goToPage(4)
        assertEquals(listOf(4), engine.state.value.visiblePages)
        assertEquals(listOf<Int?>(4, null), engine.state.value.panelSlots)
    }

    @Test
    fun threePanelResearchWall_centersFocusedPageWithNeighbors() {
        val engine = loadedEngine(5)
        engine.setLayoutMode(PdfLayoutMode.THREE_PANEL_RESEARCH_WALL)

        engine.goToPage(0)
        assertEquals(listOf<Int?>(null, 0, 1), engine.state.value.panelSlots)
        assertEquals(listOf(0, 1), engine.state.value.visiblePages)

        engine.goToPage(2)
        assertEquals(listOf<Int?>(1, 2, 3), engine.state.value.panelSlots)
        assertEquals(listOf(1, 2, 3), engine.state.value.visiblePages)

        engine.goToPage(4)
        assertEquals(listOf<Int?>(3, 4, null), engine.state.value.panelSlots)
        assertEquals(listOf(3, 4), engine.state.value.visiblePages)
    }

    @Test
    fun emptyDocument_hasNoPanelSlotsForAnyLayout() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdf(emptyList())
        assertFalse(engine.state.value.hasDocument)
        PdfLayoutMode.entries.forEach { mode ->
            engine.setLayoutMode(mode)
            assertTrue(engine.state.value.panelSlots.isEmpty())
            assertTrue(engine.state.value.visiblePages.isEmpty())
        }
    }

    @Test
    fun cycleLayoutMode_walksSingleSpreadResearchWallAndWraps() {
        val engine = loadedEngine(4)
        assertEquals(PdfLayoutMode.TWO_UP_SPREAD, engine.cycleLayoutMode())
        assertEquals(PdfLayoutMode.THREE_PANEL_RESEARCH_WALL, engine.cycleLayoutMode())
        assertEquals(PdfLayoutMode.SINGLE_PAGE, engine.cycleLayoutMode())
    }

    // ── Comfort clamping: distance & curvature ─────────────────────────────

    @Test
    fun readingDistance_isClampedToComfortWindow() {
        val engine = loadedEngine(2)
        assertEquals(3.0f, engine.setReadingDistanceMeters(10f), 0.0001f)
        assertEquals(3.0f, engine.state.value.readingDistanceMeters, 0.0001f)
        assertEquals(1.2f, engine.setReadingDistanceMeters(-5f), 0.0001f)
        assertEquals(1.2f, engine.state.value.readingDistanceMeters, 0.0001f)
        assertEquals(2.4f, engine.setReadingDistanceMeters(2.4f), 0.0001f)
        assertEquals(2.4f, engine.state.value.readingDistanceMeters, 0.0001f)
        assertEquals(2.4f, engine.setReadingDistanceMeters(Float.NaN), 0.0001f)
        assertTrue(engine.state.value.readingDistanceMeters in 1.2f..3.0f)
    }

    @Test
    fun curvature_isClampedToZeroThroughFortyFiveDegrees() {
        val engine = loadedEngine(2)
        assertEquals(45f, engine.setCurvatureDegrees(72f), 0.0001f)
        assertEquals(45f, engine.state.value.curvatureDegrees, 0.0001f)
        assertEquals(0f, engine.setCurvatureDegrees(-10f), 0.0001f)
        assertEquals(0f, engine.state.value.curvatureDegrees, 0.0001f)
        assertEquals(30f, engine.setCurvatureDegrees(30f), 0.0001f)
        assertEquals(30f, engine.setCurvatureDegrees(Float.NaN), 0.0001f)
        assertTrue(engine.state.value.curvatureDegrees in 0f..45f)
    }

    // ── Dark-paper inversion ────────────────────────────────────────────────

    @Test
    fun darkPaperInversion_defaultsToTrueBlackTransparentBackground() {
        val engine = loadedEngine(2)
        val state = engine.state.value
        assertTrue(state.darkPaperInversion)
        assertEquals("#000000", state.backgroundHex)
        assertTrue(state.isBackgroundTransparent)
        assertEquals("#E2E8F0", state.textHex)
    }

    @Test
    fun darkPaperInversion_toggleAndExplicitSetSwitchPaperBackground() {
        val engine = loadedEngine(2)
        assertFalse(engine.toggleDarkPaperInversion())
        val light = engine.state.value
        assertFalse(light.darkPaperInversion)
        assertEquals(PDF_LIGHT_PAPER_BACKGROUND_HEX, light.backgroundHex)
        assertFalse(light.isBackgroundTransparent)
        assertEquals("#1F2937", light.textHex)

        assertTrue(engine.toggleDarkPaperInversion())
        assertEquals("#000000", engine.state.value.backgroundHex)
        assertTrue(engine.state.value.isBackgroundTransparent)

        engine.setDarkPaperInversion(false)
        assertFalse(engine.state.value.darkPaperInversion)
        assertFalse(engine.state.value.isBackgroundTransparent)
        engine.setDarkPaperInversion(true)
        assertTrue(engine.state.value.isBackgroundTransparent)
    }

    // ── Page navigation & outline jumps ─────────────────────────────────────

    @Test
    fun nextAndPreviousPage_respectBoundsAndCountTurns() {
        val engine = loadedEngine(4)
        assertFalse(engine.previousPage())
        assertTrue(engine.nextPage())
        assertEquals(1, engine.state.value.currentPageIndex)
        assertEquals(1, engine.state.value.pageTurnCount)
        assertTrue(engine.goToPage(999))
        assertEquals(3, engine.state.value.currentPageIndex)
        assertFalse(engine.nextPage())
        assertTrue(engine.previousPage())
        assertEquals(2, engine.state.value.currentPageIndex)
        assertEquals(3, engine.state.value.pageTurnCount)
    }

    @Test
    fun goToPage_clampsOutOfRangeAndSkipsNoOp() {
        val engine = loadedEngine(4)
        assertTrue(engine.goToPage(100))
        assertEquals(3, engine.state.value.currentPageIndex)
        val turns = engine.state.value.pageTurnCount
        assertFalse(engine.goToPage(100))
        assertEquals(turns, engine.state.value.pageTurnCount)
        assertTrue(engine.goToPage(-7))
        assertEquals(0, engine.state.value.currentPageIndex)
    }

    @Test
    fun jumpToOutline_matchesTitleOrIdCaseInsensitively() {
        val engine = loadedEngine(8)
        assertTrue(engine.jumpToOutline("Methods"))
        assertEquals(3, engine.state.value.currentPageIndex)
        assertTrue(engine.jumpToOutline("results"))
        assertEquals(6, engine.state.value.currentPageIndex)
        assertTrue(engine.jumpToOutline("intro"))
        assertEquals(0, engine.state.value.currentPageIndex)
        assertTrue(engine.jumpToOutline("results"))
        assertTrue(engine.jumpToOutline(engine.state.value.outline[1]))
        assertEquals(3, engine.state.value.currentPageIndex)
        assertFalse(engine.jumpToOutline("missing"))
        assertFalse(engine.jumpToOutline("   "))
    }

    @Test
    fun jumpToOutline_onSamePageReturnsTrueWithoutCountingTurn() {
        val engine = loadedEngine(4)
        assertTrue(engine.jumpToOutline("Introduction"))
        assertEquals(0, engine.state.value.currentPageIndex)
        assertEquals(0, engine.state.value.pageTurnCount)
    }

    // ── Highlights, margin notes & bookmarks ────────────────────────────────

    @Test
    fun highlightPassage_storesColoredHighlightWithNote() {
        val engine = loadedEngine(4)
        engine.goToPage(1)
        val highlight = engine.highlightPassage(
            quote = "  spatial reading  ",
            note = "Key concept",
            colorHex = "#FF0088",
        )
        assertNotNull(highlight)
        highlight!!
        assertEquals(1, highlight.pageIndex)
        assertEquals(PdfAnnotationKind.HIGHLIGHT, highlight.kind)
        assertTrue(highlight.isHighlight)
        assertEquals("spatial reading", highlight.quote)
        assertEquals("Key concept", highlight.note)
        assertEquals("#FF0088", highlight.colorHex)
        assertEquals(listOf(highlight), engine.annotationsForPage(1))
        assertEquals(listOf(highlight), engine.state.value.currentPageAnnotations)
        assertTrue(engine.annotationsForPage(0).isEmpty())
    }

    @Test
    fun highlightPassage_rejectsBlankAndFallsBackForInvalidColor() {
        val engine = loadedEngine(4)
        assertNull(engine.highlightPassage("   ", note = "ignored"))
        val highlight = engine.highlightPassage("optics", colorHex = "not-a-color")!!
        assertEquals(PDF_DEFAULT_HIGHLIGHT_COLOR_HEX, highlight.colorHex)
        val clamped = engine.highlightPassage("far page", pageIndex = 99)!!
        assertEquals(3, clamped.pageIndex)
    }

    @Test
    fun addMarginNote_storesSideColorAndQuote() {
        val engine = loadedEngine(4)
        val note = engine.addMarginNote(
            note = "Compare with chapter 2",
            quote = "rolling",
            colorHex = "#34D399",
            marginSide = PdfMarginSide.LEFT,
            pageIndex = 2,
        )
        assertNotNull(note)
        note!!
        assertEquals(PdfAnnotationKind.MARGIN_NOTE, note.kind)
        assertTrue(note.isMarginNote)
        assertEquals(2, note.pageIndex)
        assertEquals("Compare with chapter 2", note.note)
        assertEquals("rolling", note.quote)
        assertEquals("#34D399", note.colorHex)
        assertEquals(PdfMarginSide.LEFT, note.marginSide)
        assertNull(engine.addMarginNote("   "))
        val defaulted = engine.addMarginNote("Default styled")!!
        assertEquals(PDF_DEFAULT_MARGIN_NOTE_COLOR_HEX, defaulted.colorHex)
        assertEquals(PdfMarginSide.RIGHT, defaulted.marginSide)
        assertEquals(0, defaulted.pageIndex)
    }

    @Test
    fun marginNotes_areFilteredForCurrentPage() {
        val engine = loadedEngine(4)
        engine.addMarginNote("first", pageIndex = 0)
        engine.addMarginNote("second", pageIndex = 0)
        engine.addMarginNote("third", pageIndex = 1)
        engine.highlightPassage("highlight only", pageIndex = 0)
        engine.goToPage(1)
        assertEquals(listOf("third"), engine.state.value.currentPageMarginNotes.map { it.note })
        assertTrue(engine.state.value.currentPageAnnotations.any { it.note == "third" })
        assertEquals(1, engine.state.value.currentPageMarginNotes.first().pageIndex)
    }

    @Test
    fun bookmarkCurrentPage_createsExcerptBookmarkAndAvoidsDuplicates() {
        val engine = loadedEngine(4)
        engine.goToPage(2)
        val bookmark = engine.bookmarkCurrentPage(note = "Resume here")
        assertNotNull(bookmark)
        bookmark!!
        assertTrue(bookmark.isBookmark)
        assertEquals(2, bookmark.pageIndex)
        assertEquals("Resume here", bookmark.note)
        assertTrue(bookmark.quote.startsWith("Page 3 body text"))
        assertTrue(bookmark.quote.length <= 160)
        assertTrue(engine.state.value.currentPageBookmarked)
        assertEquals(setOf(2), engine.state.value.bookmarkedPages)

        val duplicate = engine.bookmarkCurrentPage(note = "again")
        assertEquals(bookmark, duplicate)
        assertEquals(1, engine.state.value.annotations.count { it.isBookmark })
    }

    @Test
    fun removeAnnotation_updatesBookmarkedPagesAndLeavesOthers() {
        val engine = loadedEngine(4)
        val highlight = engine.highlightPassage("optics")!!
        val bookmark = engine.bookmarkCurrentPage()!!
        assertTrue(engine.removeAnnotation(highlight.id))
        assertEquals(listOf(bookmark), engine.state.value.annotations)
        assertTrue(0 in engine.state.value.bookmarkedPages)

        assertTrue(engine.removeAnnotation(bookmark.id))
        assertTrue(engine.state.value.annotations.isEmpty())
        assertTrue(engine.state.value.bookmarkedPages.isEmpty())
        assertFalse(engine.removeAnnotation(bookmark.id))
        assertFalse(engine.removeAnnotation("   "))
    }

    @Test
    fun annotations_receiveUniqueIdsAndTimestamps() {
        var now = 1_000L
        val engine = loadedEngine(4) { now }
        val first = engine.highlightPassage("one")!!
        val second = engine.highlightPassage("two")!!
        val margin = engine.addMarginNote("three")!!
        val bookmark = engine.bookmarkCurrentPage()!!
        val ids = listOf(first.id, second.id, margin.id, bookmark.id)
        assertEquals(4, ids.toSet().size)
        assertTrue(ids.none { it.isBlank() })
        assertEquals(1_000L, first.createdAtMs)
        assertEquals(1_000L, second.createdAtMs)
        now = 5_000L
        val later = engine.highlightPassage("four")!!
        assertEquals(5_000L, later.createdAtMs)
        assertEquals(5, engine.state.value.annotations.size)
    }

    @Test
    fun pdfAnnotation_isSerializableRoundTrip() {
        val highlight = PdfAnnotation(
            id = "highlight-01",
            pageIndex = 3,
            kind = PdfAnnotationKind.HIGHLIGHT,
            quote = "spatial optics",
            note = "definition",
            colorHex = "#FFAA00",
            marginSide = PdfMarginSide.LEFT,
            createdAtMs = 123_456L,
        )
        val json = AuraJson.protocol.encodeToString(highlight)
        assertTrue(json.contains("#FFAA00"))
        assertEquals(highlight, AuraJson.protocol.decodeFromString<PdfAnnotation>(json))

        val bookmark = PdfAnnotation(
            id = "bookmark-02",
            pageIndex = 5,
            kind = PdfAnnotationKind.BOOKMARK,
        )
        val bookmarkJson = AuraJson.protocol.encodeToString(bookmark)
        assertEquals(bookmark, AuraJson.protocol.decodeFromString<PdfAnnotation>(bookmarkJson))
    }

    // ── Page-range search ───────────────────────────────────────────────────

    @Test
    fun search_findsCaseInsensitiveMatchesWithOffsetAndMatchedText() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdf(
            listOf(
                "alpha one alpha",
                "Beta has ALPHA inside",
                "Gamma none",
            ),
        )
        val all = engine.search("alpha")
        assertEquals(3, all.size)
        assertEquals(listOf(0, 0, 1), all.map { it.pageIndex })
        all.forEach { match ->
            assertEquals("alpha", match.matchedText.lowercase())
            assertEquals(
                "alpha",
                match.snippet.substring(match.matchStart, match.matchEnd).lowercase(),
            )
            assertTrue(match.matchEnd <= match.snippet.length)
        }
        assertEquals("alpha", engine.state.value.searchQuery)
        assertEquals(all, engine.state.value.searchResults)
    }

    @Test
    fun search_restrictsToInclusivePageRange() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdf(
            listOf(
                "alpha page zero",
                "alpha page one",
                "alpha page two",
                "alpha page three",
            ),
        )
        val middle = engine.search("alpha", startPage = 1, endPage = 2)
        assertEquals(listOf(1, 2), middle.map { it.pageIndex })
        assertEquals(listOf(2, 3), engine.search("alpha", startPage = 2, endPage = 99).map { it.pageIndex })
        assertEquals(listOf(2), engine.search("alpha", startPage = 2, endPage = 2).map { it.pageIndex })
        assertEquals(listOf(0), engine.search("alpha", startPage = -5, endPage = 0).map { it.pageIndex })
        assertTrue(engine.search("alpha", startPage = 3, endPage = 1).isEmpty())
        assertEquals("alpha", engine.state.value.searchQuery)
    }

    @Test
    fun search_snippetsAddEllipsesAndKeepOffsetsInBounds() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdf(
            listOf("x".repeat(100) + " needle " + "y".repeat(100)),
        )
        val match = engine.search("needle").single()
        assertTrue(match.snippet.startsWith("…"))
        assertTrue(match.snippet.endsWith("…"))
        assertEquals(
            "needle",
            match.snippet.substring(match.matchStart, match.matchEnd),
        )
        assertTrue(match.matchStart >= 1)
        assertTrue(match.matchEnd < match.snippet.length)
    }

    @Test
    fun search_blankQueryClearsStateAndNoHitsKeepsQuery() {
        val engine = loadedEngine(4)
        assertTrue(engine.search("spatial").isNotEmpty())
        assertTrue(engine.search("   ").isEmpty())
        assertEquals("", engine.state.value.searchQuery)
        assertTrue(engine.state.value.searchResults.isEmpty())

        val none = engine.search("doesnotexist")
        assertTrue(none.isEmpty())
        assertEquals("doesnotexist", engine.state.value.searchQuery)
        assertTrue(engine.state.value.searchResults.isEmpty())

        engine.search("spatial")
        engine.clearSearch()
        assertEquals("", engine.state.value.searchQuery)
        assertTrue(engine.state.value.searchResults.isEmpty())
    }

    @Test
    fun search_capsResultsAtMaximum() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdf(listOf("term ".repeat(300)))
        val hits = engine.search("term")
        assertEquals(SpatialPdfReaderEngine.MAX_SEARCH_RESULTS, hits.size)
    }

    // ── Progress & rolling ETA ──────────────────────────────────────────────

    @Test
    fun progressPercent_isWeightedAndMonotonicThroughLastPage() {
        val engine = SpatialPdfReaderEngine()
        engine.loadPdf(
            listOf(
                "one two three",
                "four five six seven eight",
                "nine ten eleven",
                "twelve thirteen",
            ),
        )
        var previous = -1
        for (page in 0 until engine.state.value.pageCount) {
            engine.goToPage(page)
            val progress = engine.state.value.progressPercent
            assertTrue(progress > previous)
            previous = progress
        }
        assertEquals(100, engine.state.value.progressPercent)
        assertEquals(1.0f, engine.state.value.progressFraction, 0.0001f)
        assertEquals(0, engine.state.value.remainingPages)
        assertEquals(0, engine.state.value.etaMinutes)
        assertEquals(0, engine.state.value.etaSeconds)
    }

    @Test
    fun progressPercent_isZeroForEmptyDocumentAndHundredForSinglePage() {
        val empty = SpatialPdfReaderEngine()
        empty.loadPdf(emptyList())
        assertEquals(0, empty.state.value.progressPercent)
        assertEquals(0, empty.state.value.etaMinutes)
        assertEquals(0, empty.state.value.etaSeconds)

        val single = SpatialPdfReaderEngine()
        single.loadPdf(listOf("only page"))
        assertEquals(100, single.state.value.progressPercent)
        assertEquals(0, single.state.value.remainingPages)
        assertEquals(0, single.state.value.etaMinutes)
        assertEquals(0, single.state.value.remainingPages)
    }

    @Test
    fun rollingPagesPerMinute_isDerivedFromPageTurnTimestamps() {
        var now = 0L
        val engine = SpatialPdfReaderEngine(clock = { now })
        engine.loadPdf(samplePages(8), outline = sampleOutline())
        assertEquals(
            SpatialPdfReaderEngine.DEFAULT_PAGES_PER_MINUTE,
            engine.state.value.rollingPagesPerMinute,
            0.0001f,
        )
        assertEquals(1, engine.state.value.readingHistorySize)

        now = 30_000L
        engine.nextPage()
        assertEquals(2.0f, engine.state.value.rollingPagesPerMinute, 0.0001f)
        assertEquals(2, engine.state.value.readingHistorySize)

        now = 60_000L
        engine.nextPage()
        assertEquals(2.0f, engine.state.value.rollingPagesPerMinute, 0.0001f)

        // Remaining pages after focused page 2 of 8 = 5; at 2 ppm -> 2.5 min.
        val state = engine.state.value
        assertEquals(5, state.remainingPages)
        assertEquals(3, state.etaMinutes)
        assertEquals(150, state.etaSeconds)
    }

    @Test
    fun rollingPagesPerMinute_usesOnlyRecentWindow() {
        var now = 0L
        val engine = SpatialPdfReaderEngine(clock = { now })
        engine.loadPdf(samplePages(10))
        now = 30_000L
        engine.nextPage()
        now = 60_000L
        engine.nextPage()
        // Switch to faster 15s per page turns for pages 3..7 (5 transitions).
        for (page in 3..7) {
            now += 15_000L
            engine.goToPage(page)
        }
        // Window now covers page 2 @60s .. page 7 @135s: 5 pages over 75s = 4 ppm.
        assertEquals(4.0f, engine.state.value.rollingPagesPerMinute, 0.0001f)
        assertEquals(SpatialPdfReaderEngine.ROLLING_WINDOW_TRANSITIONS + 1, engine.state.value.readingHistorySize)
        assertEquals(2, engine.state.value.remainingPages)
        assertEquals(1, engine.state.value.etaMinutes)
        assertEquals(30, engine.state.value.etaSeconds)
    }

    @Test
    fun rollingPagesPerMinute_fallsBackWhenElapsedZero() {
        val engine = loadedEngine(4) { 1_000L }
        engine.nextPage()
        assertEquals(
            SpatialPdfReaderEngine.DEFAULT_PAGES_PER_MINUTE,
            engine.state.value.rollingPagesPerMinute,
            0.0001f,
        )
        // After turning to page 1 of 4, 2 pages remain at the default 1 ppm.
        assertEquals(2, engine.state.value.remainingPages)
        assertEquals(2, engine.state.value.etaMinutes)
    }

    // ── Reload / preferences ────────────────────────────────────────────────

    @Test
    fun reload_resetsReadingStateButKeepsDisplayPreferences() {
        val engine = loadedEngine(6)
        engine.setLayoutMode(PdfLayoutMode.THREE_PANEL_RESEARCH_WALL)
        engine.setReadingDistanceMeters(2.7f)
        engine.setCurvatureDegrees(35f)
        engine.setDarkPaperInversion(false)
        engine.goToPage(3)
        engine.search("spatial")
        engine.highlightPassage("spatial")
        engine.addMarginNote("note")
        engine.bookmarkCurrentPage()
        engine.setLayoutMode(PdfLayoutMode.THREE_PANEL_RESEARCH_WALL)

        engine.loadPdf(samplePages(2), title = "Fresh PDF", outline = emptyList())
        val state = engine.state.value
        assertEquals("Fresh PDF", state.title)
        assertEquals(2, state.pageCount)
        assertEquals(0, state.currentPageIndex)
        assertTrue(state.annotations.isEmpty())
        assertTrue(state.bookmarkedPages.isEmpty())
        assertTrue(state.searchResults.isEmpty())
        assertEquals("", state.searchQuery)
        assertEquals(0, state.pageTurnCount)
        assertEquals(1, state.readingHistorySize)
        assertEquals(PdfLayoutMode.THREE_PANEL_RESEARCH_WALL, state.layoutMode)
        assertEquals(2.7f, state.readingDistanceMeters, 0.0001f)
        assertEquals(35f, state.curvatureDegrees, 0.0001f)
        assertFalse(state.darkPaperInversion)
    }

    @Test
    fun constructor_canLoadInitialPages() {
        val engine = SpatialPdfReaderEngine(initialPages = listOf("first", "second"))
        assertEquals(2, engine.state.value.pageCount)
        assertEquals(1, engine.state.value.currentPage?.index?.plus(1))
        assertTrue(engine.state.value.currentPage!!.text.contains("first"))
    }
}
