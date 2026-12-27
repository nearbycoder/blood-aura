package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialDocumentReaderTest {

    private fun pagedMarkdown(): String = buildString {
        appendLine("# Main Heading")
        appendLine()
        repeat(30) { index ->
            appendLine(
                "Paragraph $index " + "spatial optics reading comfort ".repeat(4),
            )
            appendLine()
        }
    }

    private fun deepTocMarkdown(): String = buildString {
        appendLine("# Opening")
        appendLine()
        appendLine("Intro text about spatial reading.")
        appendLine()
        repeat(12) { index ->
            appendLine(
                "Filler paragraph $index " + "filler words for pagination ".repeat(4),
            )
            appendLine()
        }
        appendLine("## Second Section")
        appendLine()
        appendLine("More text about telescopes and optics.")
        appendLine()
        appendLine("### Third Detail")
        appendLine()
        appendLine("Final detail paragraph.")
    }

    // ── Markdown parser ─────────────────────────────────────────────────────

    @Test
    fun parser_parsesAtxHeadingsOfAllLevels() {
        val parsed = MarkdownDocumentParser.parse(
            "# H1\n## H2\n### H3\n#### H4\n##### H5\n###### H6",
        )
        val headings = parsed.blocks.filterIsInstance<MarkdownBlock.Heading>()
        assertEquals(6, headings.size)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), headings.map { it.level })
        assertEquals(listOf("H1", "H2", "H3", "H4", "H5", "H6"), headings.map { it.text })
        assertEquals("H1", parsed.title)
    }

    @Test
    fun parser_usesProvidedTitleOverFirstHeading() {
        val parsed = MarkdownDocumentParser.parse("# Heading\nbody", title = "Custom Title")
        assertEquals("Custom Title", parsed.title)
    }

    @Test
    fun parser_defaultsTitleForUntitledDocument() {
        val parsed = MarkdownDocumentParser.parse("Just a paragraph.")
        assertEquals("Untitled Document", parsed.title)
        assertEquals(0, parsed.toc.size)
    }

    @Test
    fun parser_headingStripsTrailingClosingHashes() {
        val parsed = MarkdownDocumentParser.parse("## Section Title ##")
        val heading = parsed.blocks.single() as MarkdownBlock.Heading
        assertEquals("Section Title", heading.text)
        assertEquals("section-title", heading.anchor)
    }

    @Test
    fun parser_buildsTocWithLevelsAnchorsAndBlockIndices() {
        val markdown = """
            # Intro
            welcome text

            ## First Topic
            details

            ### Sub Point
            more
        """.trimIndent()
        val parsed = MarkdownDocumentParser.parse(markdown)
        assertEquals(3, parsed.toc.size)
        assertEquals(listOf(1, 2, 3), parsed.toc.map { it.level })
        assertEquals(listOf("Intro", "First Topic", "Sub Point"), parsed.toc.map { it.title })
        assertEquals(listOf("intro", "first-topic", "sub-point"), parsed.toc.map { it.anchor })
        for (entry in parsed.toc) {
            assertTrue(parsed.blocks[entry.blockIndex] is MarkdownBlock.Heading)
            val block = parsed.blocks[entry.blockIndex] as MarkdownBlock.Heading
            assertEquals(entry.anchor, block.anchor)
        }
    }

    @Test
    fun parser_duplicateHeadingsReceiveUniqueAnchors() {
        val parsed = MarkdownDocumentParser.parse("# Notes\n## Notes\n### Notes\n## Notes")
        assertEquals(
            listOf("notes", "notes-2", "notes-3", "notes-4"),
            parsed.toc.map { it.anchor },
        )
    }

    @Test
    fun parser_slugifiesPunctuationAndSpaces() {
        val parsed = MarkdownDocumentParser.parse("# Hello, World! (2026)")
        assertEquals("hello-world-2026", parsed.toc.single().anchor)
    }

    @Test
    fun parser_joinsMultiLineParagraphs() {
        val parsed = MarkdownDocumentParser.parse("First line\nsecond line\nthird line")
        val paragraph = parsed.blocks.single() as MarkdownBlock.Paragraph
        assertEquals("First line second line third line", paragraph.text)
    }

    @Test
    fun parser_separatesParagraphsOnBlankLines() {
        val parsed = MarkdownDocumentParser.parse("One\n\nTwo\n\n\nThree")
        val paragraphs = parsed.blocks.filterIsInstance<MarkdownBlock.Paragraph>()
        assertEquals(listOf("One", "Two", "Three"), paragraphs.map { it.text })
    }

    @Test
    fun parser_normalizesCrLfLineEndings() {
        val parsed = MarkdownDocumentParser.parse("# Title\r\n\r\nBody text\r\n")
        assertEquals("Title", parsed.toc.single().title)
        assertEquals("Body text", (parsed.blocks[1] as MarkdownBlock.Paragraph).text)
    }

    @Test
    fun parser_parsesFencedCodeBlockWithLanguageAndKeepsMarkersInside() {
        val markdown = "```kotlin\nval x = \"# not heading\"\n// **not bold**\n```"
        val parsed = MarkdownDocumentParser.parse(markdown)
        val code = parsed.blocks.single() as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val x = \"# not heading\"\n// **not bold**", code.code)
        assertTrue(parsed.toc.isEmpty())
    }

    @Test
    fun parser_parsesTildeFencesAndEmptyLanguage() {
        val parsed = MarkdownDocumentParser.parse("~~~\nplain code\n~~~")
        val code = parsed.blocks.single() as MarkdownBlock.CodeBlock
        assertEquals("", code.language)
        assertEquals("plain code", code.code)
    }

    @Test
    fun parser_unclosedFenceConsumesRestOfDocument() {
        val parsed = MarkdownDocumentParser.parse("```python\nprint(1)\nprint(2)")
        val code = parsed.blocks.single() as MarkdownBlock.CodeBlock
        assertEquals("python", code.language)
        assertEquals("print(1)\nprint(2)", code.code)
    }

    @Test
    fun parser_parsesBulletListsAndContinuationLines() {
        val markdown = """
            - first item
              continued here
            * second item
            + third item
        """.trimIndent()
        val parsed = MarkdownDocumentParser.parse(markdown)
        val list = parsed.blocks.single() as MarkdownBlock.BulletList
        assertEquals(
            listOf("first item continued here", "second item", "third item"),
            list.items.map { it.text },
        )
    }

    @Test
    fun parser_parsesNumberedListsWithStartNumber() {
        val markdown = "3. third\n4. fourth\n5) fifth"
        val parsed = MarkdownDocumentParser.parse(markdown)
        val list = parsed.blocks.single() as MarkdownBlock.NumberedList
        assertEquals(3, list.startNumber)
        assertEquals(listOf("third", "fourth", "fifth"), list.items.map { it.text })
    }

    @Test
    fun parser_parsesBlockquotes() {
        val parsed = MarkdownDocumentParser.parse("> first quote\n> second quote\n\nbody")
        val quote = parsed.blocks.first() as MarkdownBlock.Blockquote
        assertEquals(listOf("first quote", "second quote"), quote.lines)
        assertTrue(parsed.blocks[1] is MarkdownBlock.Paragraph)
    }

    @Test
    fun parser_parsesHorizontalRuleVariants() {
        val parsed = MarkdownDocumentParser.parse("Above\n\n---\n\n***\n\n_ _ _\n\nBelow")
        val rules = parsed.blocks.filterIsInstance<MarkdownBlock.HorizontalRule>()
        assertEquals(3, rules.size)
        assertEquals(2, parsed.blocks.filterIsInstance<MarkdownBlock.Paragraph>().size)
    }

    @Test
    fun parser_stopsParagraphBeforeBlockElements() {
        val markdown = "Intro paragraph\n# Heading\n- bullet"
        val parsed = MarkdownDocumentParser.parse(markdown)
        assertEquals(3, parsed.blocks.size)
        assertTrue(parsed.blocks[0] is MarkdownBlock.Paragraph)
        assertTrue(parsed.blocks[1] is MarkdownBlock.Heading)
        assertTrue(parsed.blocks[2] is MarkdownBlock.BulletList)
    }

    @Test
    fun parser_inlineBoldItalicCodeAndLink() {
        val spans = MarkdownDocumentParser.parseInline(
            "A **bold** and *italic* and `code` plus [link](https://example.com)",
        )
        val bold = spans.single { it.bold }
        assertEquals("bold", bold.text)
        val italic = spans.single { it.italic }
        assertEquals("italic", italic.text)
        val code = spans.single { it.code }
        assertEquals("code", code.text)
        val link = spans.single { it.linkUrl != null }
        assertEquals("link", link.text)
        assertEquals("https://example.com", link.linkUrl)
    }

    @Test
    fun parser_inlineTripleMarkerIsBoldAndItalic() {
        val span = MarkdownDocumentParser.parseInline("***both***").single()
        assertEquals("both", span.text)
        assertTrue(span.bold)
        assertTrue(span.italic)
    }

    @Test
    fun parser_inlineUnderscoreEmphasisAndCombinedFormatting() {
        val spans = MarkdownDocumentParser.parseInline("_soft_ and **_strong mix_**")
        assertTrue(spans.any { it.text == "soft" && it.italic && !it.bold })
        assertTrue(spans.any { it.text == "strong mix" && it.italic && it.bold })
    }

    @Test
    fun parser_inlineLinkWithFormattedLabelKeepsUrlOnAllSpans() {
        val spans = MarkdownDocumentParser.parseInline("[**Bold** link](https://aura.test)")
        val linked = spans.filter { it.linkUrl == "https://aura.test" }
        assertEquals("Bold link", linked.joinToString("") { it.text })
        assertTrue(linked.first().bold)
    }

    @Test
    fun parser_inlineIgnoresIntrawordUnderscores() {
        val spans = MarkdownDocumentParser.parseInline("snake_case_name")
        assertEquals("snake_case_name", MarkdownDocumentParser.spansToPlainText(spans))
        assertTrue(spans.none { it.italic })
    }

    @Test
    fun parser_inlineHandlesBackslashEscapes() {
        val spans = MarkdownDocumentParser.parseInline("\\*not italic\\* and \\[brackets]")
        assertEquals("*not italic* and [brackets]", MarkdownDocumentParser.spansToPlainText(spans))
        assertTrue(spans.none { it.italic || it.linkUrl != null })
    }

    @Test
    fun parser_inlineLeavesUnclosedMarkersLiteral() {
        val text = "2 * 3 and **unclosed bold"
        val spans = MarkdownDocumentParser.parseInline(text)
        assertEquals(text, MarkdownDocumentParser.spansToPlainText(spans))
        assertTrue(spans.none { it.bold || it.italic })
    }

    @Test
    fun parser_paragraphTextAndSpansArePlainAndFormatted() {
        val parsed = MarkdownDocumentParser.parse("Read **fast** with [Aura](https://x)")
        val paragraph = parsed.blocks.single() as MarkdownBlock.Paragraph
        assertEquals("Read fast with Aura", paragraph.text)
        assertTrue(paragraph.spans.any { it.text == "fast" && it.bold })
        assertTrue(paragraph.spans.any { it.text == "Aura" && it.linkUrl == "https://x" })
        assertFalse(parsed.plainText.contains("**"))
    }

    @Test
    fun parser_headingTocTitleStripsInlineMarkup() {
        val parsed = MarkdownDocumentParser.parse("# **Bold** `Heading`")
        val heading = parsed.blocks.single() as MarkdownBlock.Heading
        assertEquals("Bold Heading", heading.text)
        assertEquals("Bold Heading", parsed.toc.single().title)
        assertEquals("bold-heading", heading.anchor)
    }

    @Test
    fun parser_wordAndCharacterCountsReflectPlainText() {
        val parsed = MarkdownDocumentParser.parse("# Hello World\n\nOne two three.")
        assertEquals(5, parsed.wordCount)
        assertEquals(parsed.plainText.length, parsed.characterCount)
    }

    @Test
    fun parser_emptyDocumentHasNoBlocksOrToc() {
        val parsed = MarkdownDocumentParser.parse("   \n\n  ", title = "Blank")
        assertTrue(parsed.blocks.isEmpty())
        assertTrue(parsed.toc.isEmpty())
        assertEquals("Blank", parsed.title)
        assertEquals(0, parsed.wordCount)
    }

    // ── 32-PPD paginator ────────────────────────────────────────────────────

    @Test
    fun paginator_defaultLayoutMatchesReference32PpdGeometry() {
        val layout = SpatialPaginator.layoutFor()
        assertEquals(74, layout.charsPerLine)
        assertEquals(26, layout.linesPerPage)
        assertEquals(18, layout.fontSizeSp)
        assertEquals(2.0f, layout.readingDistanceMeters, 0.0001f)
        assertEquals(74 * 26, layout.totalCharactersPerPage)
    }

    @Test
    fun paginator_layoutClampsFontAndDistanceWithinEyeComfortBounds() {
        val largest = SpatialPaginator.layoutFor(32, 1.2f)
        assertEquals(45, largest.charsPerLine)
        assertEquals(14, largest.linesPerPage)
        val smallest = SpatialPaginator.layoutFor(12, 2.8f)
        assertEquals(80, smallest.charsPerLine)
        assertEquals(36, smallest.linesPerPage)
        assertEquals(32, SpatialPaginator.layoutFor(99, 2.0f).fontSizeSp)
        assertEquals(12, SpatialPaginator.layoutFor(1, 2.0f).fontSizeSp)
        assertEquals(2.8f, SpatialPaginator.layoutFor(18, 9f).readingDistanceMeters, 0.0001f)
        assertEquals(1.2f, SpatialPaginator.layoutFor(18, 0.1f).readingDistanceMeters, 0.0001f)
    }

    @Test
    fun paginator_biggerFontReducesCharsAndLinesPerPage() {
        val small = SpatialPaginator.layoutFor(16, 2.0f)
        val large = SpatialPaginator.layoutFor(24, 2.0f)
        assertTrue(large.charsPerLine < small.charsPerLine)
        assertTrue(large.linesPerPage < small.linesPerPage)
    }

    @Test
    fun paginator_fartherReadingDistanceIncreasesCharsPerLine() {
        val near = SpatialPaginator.layoutFor(18, 1.5f)
        val far = SpatialPaginator.layoutFor(18, 2.5f)
        assertTrue(far.charsPerLine >= near.charsPerLine)
        assertTrue(far.charsPerLine <= SpatialPaginator.MAX_CHARS_PER_LINE)
        assertTrue(far.linesPerPage >= near.linesPerPage)
    }

    @Test
    fun paginator_paginatesBlocksIntoBoundedPages() {
        val parsed = MarkdownDocumentParser.parse(pagedMarkdown())
        val layout = SpatialPaginator.layoutFor(32, 1.2f)
        val doc = SpatialPaginator.paginate(parsed, layout)
        assertTrue(doc.pageCount >= 3)
        doc.pages.forEachIndexed { index, page ->
            assertEquals(index, page.index)
            assertTrue(page.lines.isNotEmpty())
            assertTrue(page.lines.size <= layout.linesPerPage)
        }
    }

    @Test
    fun paginator_everyWrappedLineRespectsCharsPerLine() {
        val markdown = buildString {
            appendLine("# A long heading that should wrap across several visual lines cleanly")
            appendLine()
            appendLine("word ".repeat(120).trim())
            appendLine()
            appendLine("- bullet item " + "detail ".repeat(30))
            appendLine()
            appendLine("> quote line " + "wisdom ".repeat(20))
            appendLine()
            appendLine("```kotlin")
            appendLine("val veryLongLine = " + "\"segment \"".repeat(20))
            appendLine("```")
        }
        val parsed = MarkdownDocumentParser.parse(markdown)
        val layout = SpatialPaginator.layoutFor(24, 1.5f)
        val doc = SpatialPaginator.paginate(parsed, layout)
        doc.pages.forEach { page ->
            page.lines.forEach { line ->
                assertTrue(
                    "line too long (${line.text.length}): ${line.text}",
                    line.text.length <= layout.charsPerLine,
                )
            }
        }
    }

    @Test
    fun paginator_neverLeavesHeadingOrphanedAtPageBottom() {
        val markdown = buildString {
            appendLine("aaaaaaaaaaaa bbbbbbbbbbbb cccccccccccc")
            appendLine()
            appendLine("## Orphan Heading")
            appendLine()
            appendLine("body text follows heading")
        }
        val parsed = MarkdownDocumentParser.parse(markdown)
        val layout = PageLayout(
            charsPerLine = 20,
            linesPerPage = 4,
            fontSizeSp = 18,
            readingDistanceMeters = 2.0f,
        )
        val doc = SpatialPaginator.paginate(parsed, layout)
        assertEquals(3, doc.pages[0].lines.size)
        assertTrue(doc.pages[0].lines.none { it.kind == PageLineKind.HEADING })
        val headingPage = doc.pages[1]
        assertEquals(PageLineKind.HEADING, headingPage.lines[0].kind)
        assertEquals("Orphan Heading", headingPage.lines[0].text)
        assertTrue(headingPage.lines.drop(1).any { it.kind == PageLineKind.BODY })
    }

    @Test
    fun paginator_keepsConsecutiveHeadingsWithFollowingBody() {
        val markdown = buildString {
            appendLine("aaaaaaaaaaaa bbbbbbbbbbbb cccccccccccc")
            appendLine()
            appendLine("## First Heading")
            appendLine("## Second Heading")
            appendLine("body text follows both headings")
        }
        val parsed = MarkdownDocumentParser.parse(markdown)
        val layout = PageLayout(20, 5, 18, 2.0f)
        val doc = SpatialPaginator.paginate(parsed, layout)
        val headingPage = doc.pages.first { page ->
            page.lines.any { it.kind == PageLineKind.HEADING }
        }
        val kinds = headingPage.lines.map { it.kind }
        assertTrue(kinds.contains(PageLineKind.HEADING))
        assertTrue(kinds.contains(PageLineKind.BODY))
        val lastHeading = headingPage.lines.indexOfLast { it.kind == PageLineKind.HEADING }
        assertTrue(headingPage.lines.drop(lastHeading + 1).any { it.kind == PageLineKind.BODY })
    }

    @Test
    fun paginator_emitsTypedLinesForEveryBlockKind() {
        val markdown = """
            # Title

            Paragraph body.

            ```kotlin
            val x = 1
            ```

            - bullet one
            - bullet two

            1. numbered one

            > quoted line

            ---
        """.trimIndent()
        val parsed = MarkdownDocumentParser.parse(markdown)
        val doc = SpatialPaginator.paginate(parsed, SpatialPaginator.layoutFor())
        val kinds = doc.pages.flatMap { it.lines }.map { it.kind }.toSet()
        assertTrue(kinds.contains(PageLineKind.HEADING))
        assertTrue(kinds.contains(PageLineKind.BODY))
        assertTrue(kinds.contains(PageLineKind.CODE))
        assertTrue(kinds.contains(PageLineKind.LIST_ITEM))
        assertTrue(kinds.contains(PageLineKind.QUOTE))
        assertTrue(kinds.contains(PageLineKind.RULE))
        val texts = doc.plainText
        assertTrue(texts.contains("• bullet one"))
        assertTrue(texts.contains("1. numbered one"))
        assertTrue(texts.contains("▎ quoted line"))
        assertTrue(texts.contains("val x = 1"))
    }

    @Test
    fun paginator_mapsTocEntriesToCorrectPageIndices() {
        val parsed = MarkdownDocumentParser.parse(deepTocMarkdown())
        val layout = SpatialPaginator.layoutFor(32, 1.2f)
        val doc = SpatialPaginator.paginate(parsed, layout)
        val second = doc.toc.first { it.anchor == "second-section" }
        assertTrue(second.pageIndex > 0)
        assertTrue(doc.pages[second.pageIndex].lines.any { it.anchor == "second-section" })
        assertEquals(second.pageIndex, doc.pageForAnchor("second-section"))
        assertNull(doc.pageForAnchor("missing-anchor"))
    }

    @Test
    fun paginator_emptyDocumentProducesSingleEmptyPage() {
        val parsed = MarkdownDocumentParser.parse("")
        val doc = SpatialPaginator.paginate(parsed)
        assertEquals(1, doc.pageCount)
        assertTrue(doc.pages.single().lines.isEmpty())
        assertEquals(0, doc.totalWords)
        assertEquals("", doc.plainText)
    }

    @Test
    fun paginator_splitsOverlongWordHardAtBoundary() {
        val longWord = "a".repeat(100)
        val parsed = MarkdownDocumentParser.parse(longWord)
        val layout = SpatialPaginator.layoutFor()
        val doc = SpatialPaginator.paginate(parsed, layout)
        val texts = doc.pages.flatMap { it.lines }.map { it.text }
        assertEquals(2, texts.size)
        assertEquals(longWord, texts.joinToString(""))
        assertTrue(texts.all { it.length <= layout.charsPerLine })
    }

    @Test
    fun paginator_preservesBlockIndicesOnPageLines() {
        val parsed = MarkdownDocumentParser.parse("# One\n\nBody one\n\n## Two\n\nBody two")
        val doc = SpatialPaginator.paginate(parsed)
        val lines = doc.pages.flatMap { it.lines }
        assertTrue(lines.any { it.blockIndex == 0 && it.kind == PageLineKind.HEADING })
        assertTrue(lines.any { it.blockIndex == 1 && it.kind == PageLineKind.BODY })
        assertTrue(lines.any { it.blockIndex == 2 && it.anchor == "two" })
        assertEquals(0, doc.pages.first().firstBlockIndex!!)
    }

    @Test
    fun paginator_pageWordCountsSumToDocumentWordCount() {
        val parsed = MarkdownDocumentParser.parse(pagedMarkdown())
        val doc = SpatialPaginator.paginate(parsed, SpatialPaginator.layoutFor(32, 1.2f))
        val summed = doc.pages.sumOf { it.wordCount }
        assertEquals(doc.totalWords, summed)
    }

    // ── Reading themes ──────────────────────────────────────────────────────

    @Test
    fun themes_obsidianTransparentMatchesSpecifiedColors() {
        val theme = ReadingTheme.OBSIDIAN_TRANSPARENT
        assertEquals("#000000", theme.backgroundHex)
        assertEquals("#E2E8F0", theme.textHex)
        assertEquals("#38BDF8", theme.linkHex)
        assertTrue(theme.backgroundTransparent)
        assertEquals(0, theme.blueLightFilterPercent)
        assertFalse(theme.isLowBlueLight)
    }

    @Test
    fun themes_warmAmberNightIsLowBlueLight() {
        val theme = ReadingTheme.WARM_AMBER_NIGHT
        assertTrue(theme.isLowBlueLight)
        assertTrue(theme.blueLightFilterPercent >= 50)
        assertFalse(theme.backgroundTransparent)
    }

    @Test
    fun themes_allFourThemesAreDistinctAndValidHex() {
        val themes = ReadingTheme.entries
        assertEquals(4, themes.size)
        assertEquals(4, themes.map { it.backgroundHex }.toSet().size)
        val hexPattern = Regex("^#[0-9A-Fa-f]{6}$")
        themes.forEach { theme ->
            listOf(
                theme.backgroundHex,
                theme.textHex,
                theme.linkHex,
                theme.accentHex,
                theme.highlightHex,
                theme.codeBackgroundHex,
                theme.codeTextHex,
            ).forEach { hex ->
                assertTrue("invalid hex $hex for ${theme.name}", hexPattern.matches(hex))
            }
            assertTrue(theme.displayName.isNotBlank())
        }
    }

    @Test
    fun themes_cycleInDeclaredOrderAndWrapAround() {
        assertEquals(ReadingTheme.WARM_AMBER_NIGHT, ReadingTheme.OBSIDIAN_TRANSPARENT.next())
        assertEquals(ReadingTheme.HIGH_CONTRAST_PAPER_DARK, ReadingTheme.WARM_AMBER_NIGHT.next())
        assertEquals(ReadingTheme.CRIMSON_FOCUS, ReadingTheme.HIGH_CONTRAST_PAPER_DARK.next())
        assertEquals(ReadingTheme.OBSIDIAN_TRANSPARENT, ReadingTheme.CRIMSON_FOCUS.next())
    }

    // ── Voice narration / import adapters ───────────────────────────────────

    @Test
    fun narration_cleanTextStripsMarkdownSyntaxAndLinkUrls() {
        val cleaned = VoiceNarrationExtractor.cleanText(
            "# Heading\n**Bold** and _italic_ and `code`\n- bullet item\nVisit [Aura Docs](https://example.com) now",
        )
        assertEquals(
            "Heading\nBold and italic and code\nbullet item\nVisit Aura Docs now",
            cleaned,
        )
    }

    @Test
    fun narration_extractPageSkipsRulesAndKeepsProse() {
        val parsed = MarkdownDocumentParser.parse("# Title\n\nRead this **page**.\n\n---\n\nNext")
        val doc = SpatialPaginator.paginate(parsed)
        val page = SpatialPage(
            index = 0,
            lines = listOf(
                PageLine("Title", 0, PageLineKind.HEADING, 1, "title"),
                PageLine("Read this **page**.", 1, PageLineKind.BODY),
                PageLine("──────────", 2, PageLineKind.RULE),
            ),
        )
        val narration = VoiceNarrationExtractor.extractPage(page)
        assertEquals("Title\nRead this page.", narration)
        assertFalse(narration.contains("────"))
        assertTrue(doc.pageCount >= 1)
    }

    @Test
    fun narration_extractDocumentJoinsNonEmptyPages() {
        val pageOne = SpatialPage(0, listOf(PageLine("First page", 0)))
        val pageTwo = SpatialPage(1, listOf(PageLine("Second page", 1)))
        assertEquals(
            "First page\n\nSecond page",
            VoiceNarrationExtractor.extractDocument(listOf(pageOne, pageTwo)),
        )
    }

    @Test
    fun importAdapter_htmlConvertsHeadingsListsCodeQuotesAndEntities() {
        val html = """
            <html><body>
            <h1>Chapter One</h1>
            <p>Tom &amp; Jerry &mdash; 1 &lt; 2</p>
            <ul><li>First point</li><li>Second point</li></ul>
            <blockquote><p>Quoted wisdom</p></blockquote>
            <pre><code>val x = 1 &lt; 2</code></pre>
            <script>alert('ignored')</script>
            </body></html>
        """.trimIndent()
        val markdown = DocumentImportAdapter.htmlToMarkdown(html)
        assertTrue(markdown.contains("# Chapter One"))
        assertTrue(markdown.contains("Tom & Jerry — 1 < 2"))
        assertTrue(markdown.contains("- First point"))
        assertTrue(markdown.contains("- Second point"))
        assertTrue(markdown.contains("> Quoted wisdom"))
        assertTrue(markdown.contains("val x = 1 < 2"))
        assertFalse(markdown.contains("alert"))
        assertFalse(markdown.contains("<h1>"))
    }

    @Test
    fun importAdapter_pdfPagesJoinWithParagraphBreaks() {
        val markdown = DocumentImportAdapter.pdfPagesToMarkdown(
            listOf("  First page line  ", "Second page text"),
        )
        assertEquals("First page line\n\nSecond page text", markdown)
        assertEquals("", DocumentImportAdapter.pdfPagesToMarkdown(listOf("  ", "")))
    }

    @Test
    fun importAdapter_epubChaptersJoinIntoMarkdown() {
        val markdown = DocumentImportAdapter.epubChaptersToMarkdown(
            listOf("<h1>One</h1><p>Alpha</p>", "<h2>Two</h2><p>Beta</p>"),
        )
        assertTrue(markdown.contains("# One"))
        assertTrue(markdown.contains("## Two"))
        assertTrue(markdown.contains("Alpha"))
        assertTrue(markdown.contains("Beta"))
    }

    // ── Engine: loading & navigation ────────────────────────────────────────

    @Test
    fun engine_initialStateIsSafeAndDocumentless() {
        val engine = SpatialDocumentReaderEngine()
        val state = engine.state.value
        assertFalse(state.hasDocument)
        assertEquals(0, state.pageCount)
        assertNull(state.currentPage)
        assertEquals(0, state.progressPercent)
        assertEquals(0, state.etaMinutes)
        assertEquals(ReadingTheme.OBSIDIAN_TRANSPARENT, state.theme)
        assertEquals(18, state.fontSizeSp)
        assertFalse(engine.nextPage())
        assertFalse(engine.previousPage())
        assertEquals("", engine.readCurrentPageAloud())
        assertNull(engine.bookmarkCurrentPage())
    }

    @Test
    fun engine_loadMarkdownPublishesDocumentStateFlow() = runTest {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown("# Guide\n\nRead **this**.", title = "Spatial Guide", author = "Aura")
        val state = engine.state.first()
        assertTrue(state.hasDocument)
        assertEquals("Spatial Guide", state.title)
        assertEquals("Aura", state.author)
        assertEquals(DocumentFormat.MARKDOWN, state.format)
        assertEquals(1, state.pageCount)
        assertEquals(1, state.toc.size)
        assertEquals("Guide", state.toc.single().title)
        assertTrue(state.currentPage!!.plainText.contains("Read this."))
    }

    @Test
    fun engine_constructorCanLoadInitialMarkdown() {
        val engine = SpatialDocumentReaderEngine(initialMarkdown = "# Start\n\nHello world.")
        assertEquals("Start", engine.state.value.title)
        assertTrue(engine.state.value.currentPage!!.plainText.contains("Hello world."))
    }

    @Test
    fun engine_nextAndPreviousPageRespectBoundsAndCountTurns() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val pageCount = engine.state.value.pageCount
        assertTrue(pageCount >= 3)
        assertFalse(engine.previousPage())
        assertTrue(engine.nextPage())
        assertEquals(1, engine.state.value.currentPageIndex)
        assertEquals(1, engine.state.value.pageTurnCount)
        assertTrue(engine.goToPage(pageCount - 1))
        assertFalse(engine.nextPage())
        assertEquals(pageCount - 1, engine.state.value.currentPageIndex)
        assertTrue(engine.previousPage())
        assertEquals(pageCount - 2, engine.state.value.currentPageIndex)
    }

    @Test
    fun engine_goToPageClampsOutOfRangeAndSkipsNoOp() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val last = engine.state.value.pageCount - 1
        assertTrue(engine.goToPage(999))
        assertEquals(last, engine.state.value.currentPageIndex)
        val turns = engine.state.value.pageTurnCount
        assertFalse(engine.goToPage(999))
        assertEquals(turns, engine.state.value.pageTurnCount)
        assertTrue(engine.goToPage(-5))
        assertEquals(0, engine.state.value.currentPageIndex)
    }

    @Test
    fun engine_swipeDirectionsTurnPagesForwardAndBackward() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        assertTrue(engine.onSwipe(SwipeDirection.LEFT))
        assertEquals(1, engine.state.value.currentPageIndex)
        assertTrue(engine.onSwipe(SwipeDirection.UP))
        assertEquals(2, engine.state.value.currentPageIndex)
        assertTrue(engine.onSwipe(SwipeDirection.RIGHT))
        assertEquals(1, engine.state.value.currentPageIndex)
        assertTrue(engine.onSwipe(SwipeDirection.DOWN))
        assertEquals(0, engine.state.value.currentPageIndex)
        assertFalse(engine.onSwipe(SwipeDirection.DOWN))
    }

    @Test
    fun engine_wristFlickTurnsPagesForwardAndBackward() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        assertTrue(engine.onWristFlick(WristFlickDirection.FORWARD))
        assertEquals(1, engine.state.value.currentPageIndex)
        assertTrue(engine.onWristFlick(WristFlickDirection.BACKWARD))
        assertEquals(0, engine.state.value.currentPageIndex)
        assertFalse(engine.onWristFlick(WristFlickDirection.BACKWARD))
    }

    @Test
    fun engine_goToTocJumpsByAnchorOrTitleAndRejectsUnknown() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(deepTocMarkdown())
        engine.setFontSizeSp(32)
        engine.setReadingDistanceMeters(1.2f)
        val target = engine.state.value.toc.first { it.anchor == "second-section" }
        assertTrue(target.pageIndex > 0)
        assertTrue(engine.goToToc("second-section"))
        assertEquals(target.pageIndex, engine.state.value.currentPageIndex)
        assertTrue(engine.goToToc("Opening"))
        assertEquals(0, engine.state.value.currentPageIndex)
        assertTrue(engine.goToToc("third-detail"))
        assertEquals(
            engine.state.value.toc.first { it.anchor == "third-detail" }.pageIndex,
            engine.state.value.currentPageIndex,
        )
        assertFalse(engine.goToToc("does-not-exist"))
        assertFalse(engine.goToToc("   "))
    }

    // ── Engine: typography & themes ────────────────────────────────────────

    @Test
    fun engine_pinchZoomClampsFontBetween12And32Sp() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        assertEquals(18, engine.state.value.fontSizeSp)
        assertEquals(32, engine.onPinchZoom(10f))
        assertEquals(32, engine.state.value.fontSizeSp)
        assertEquals(45, engine.state.value.layout!!.charsPerLine)
        assertEquals(12, engine.onPinchZoom(0.001f))
        assertEquals(12, engine.state.value.fontSizeSp)
        assertEquals(80, engine.state.value.layout!!.charsPerLine)
        assertEquals(12, engine.onPinchZoom(Float.NaN))
        assertEquals(12, engine.onPinchZoom(-1f))
    }

    @Test
    fun engine_pinchZoomStepsGrowFontGradually() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val grown = engine.onPinchZoom(1.5f)
        assertEquals(27, grown)
        assertEquals(27, engine.state.value.fontSizeSp)
    }

    @Test
    fun engine_setFontSizeRepaginatesAndKeepsReaderNearCurrentBlock() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        engine.goToPage(engine.state.value.pageCount - 1)
        val beforeBlock = engine.state.value.currentPage!!.firstBlockIndex
        assertNotNull(beforeBlock)
        engine.setFontSizeSp(28)
        val state = engine.state.value
        assertEquals(28, state.fontSizeSp)
        assertTrue(state.currentPageIndex > 0)
        assertTrue(
            state.currentPage!!.lines.any { line -> line.blockIndex >= beforeBlock!! },
        )
    }

    @Test
    fun engine_setReadingDistanceClampsAndUpdatesLayout() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        assertEquals(2.8f, engine.setReadingDistanceMeters(10f), 0.0001f)
        assertEquals(2.8f, engine.state.value.layout!!.readingDistanceMeters, 0.0001f)
        assertEquals(1.2f, engine.setReadingDistanceMeters(0.2f), 0.0001f)
        assertEquals(1.2f, engine.state.value.readingDistanceMeters, 0.0001f)
        assertEquals(1.2f, engine.setReadingDistanceMeters(Float.NaN), 0.0001f)
        assertTrue(engine.state.value.layout!!.charsPerLine in 45..80)
        assertTrue(engine.state.value.layout!!.linesPerPage in 14..36)
    }

    @Test
    fun engine_themeSelectionAndCycling() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown("# T\n\ntext")
        assertEquals(ReadingTheme.OBSIDIAN_TRANSPARENT, engine.state.value.theme)
        assertEquals(ReadingTheme.WARM_AMBER_NIGHT, engine.cycleTheme())
        assertEquals(ReadingTheme.HIGH_CONTRAST_PAPER_DARK, engine.cycleTheme())
        assertEquals(ReadingTheme.CRIMSON_FOCUS, engine.cycleTheme())
        assertEquals(ReadingTheme.OBSIDIAN_TRANSPARENT, engine.cycleTheme())
        engine.setTheme(ReadingTheme.WARM_AMBER_NIGHT)
        assertEquals(ReadingTheme.WARM_AMBER_NIGHT, engine.state.value.theme)
    }

    @Test
    fun engine_preferencesPersistAcrossRepaginationBeforeDocumentLoad() {
        val engine = SpatialDocumentReaderEngine()
        engine.setFontSizeSp(24)
        engine.setReadingDistanceMeters(2.4f)
        engine.setWordsPerMinute(300)
        engine.setTheme(ReadingTheme.CRIMSON_FOCUS)
        engine.loadMarkdown("# Loaded\n\nbody text")
        val state = engine.state.value
        assertEquals(24, state.fontSizeSp)
        assertEquals(2.4f, state.readingDistanceMeters, 0.0001f)
        assertEquals(300, state.wordsPerMinute)
        assertEquals(ReadingTheme.CRIMSON_FOCUS, state.theme)
        assertEquals(24, state.layout!!.fontSizeSp)
    }

    // ── Engine: search ──────────────────────────────────────────────────────

    @Test
    fun engine_searchFindsMatchesWithHighlightOffsetsInSnippet() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val matches = engine.search("optics")
        assertTrue(matches.isNotEmpty())
        assertEquals("optics", engine.state.value.searchQuery)
        assertEquals(matches, engine.state.value.searchResults)
        matches.forEach { match ->
            assertEquals(
                "optics",
                match.snippet.substring(match.matchStart, match.matchEnd).lowercase(),
            )
            assertTrue(match.matchEnd <= match.snippet.length)
        }
        assertTrue(matches.all { it.pageIndex in 0 until engine.state.value.pageCount })
        assertTrue(matches.any { it.snippet.startsWith("…") } || matches.any { it.snippet.endsWith("…") })
    }

    @Test
    fun engine_searchIsCaseInsensitive() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val lower = engine.search("optics")
        val upper = engine.search("OPTICS")
        assertEquals(lower.size, upper.size)
        assertTrue(upper.isNotEmpty())
        upper.forEach { match ->
            assertEquals(
                "OPTICS",
                match.snippet.substring(match.matchStart, match.matchEnd).uppercase(),
            )
        }
    }

    @Test
    fun engine_searchSpansMultiplePages() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        engine.setFontSizeSp(32)
        engine.setReadingDistanceMeters(1.2f)
        val matches = engine.search("comfort")
        assertTrue(engine.state.value.pageCount >= 3)
        assertTrue(matches.map { it.pageIndex }.toSet().size >= 2)
        assertTrue(matches.size <= 200)
    }

    @Test
    fun engine_searchBlankOrClearResetsQueryAndResults() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        assertTrue(engine.search("optics").isNotEmpty())
        assertEquals(emptyList<SearchMatch>(), engine.search("   "))
        assertEquals("", engine.state.value.searchQuery)
        assertTrue(engine.search("optics").isNotEmpty())
        engine.clearSearch()
        assertEquals("", engine.state.value.searchQuery)
        assertTrue(engine.state.value.searchResults.isEmpty())
    }

    @Test
    fun engine_searchNoHitsReturnsEmptyButKeepsQuery() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val results = engine.search("nonexistentword")
        assertTrue(results.isEmpty())
        assertEquals("nonexistentword", engine.state.value.searchQuery)
        assertTrue(engine.state.value.searchResults.isEmpty())
    }

    @Test
    fun engine_repaginationRecomputesActiveSearchResults() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val before = engine.search("optics")
        engine.setFontSizeSp(30)
        val after = engine.state.value.searchResults
        assertEquals("optics", engine.state.value.searchQuery)
        assertEquals(before.size, after.size)
        assertTrue(after.all { it.pageIndex in 0 until engine.state.value.pageCount })
    }

    // ── Engine: annotations & bookmarks ────────────────────────────────────

    @Test
    fun engine_highlightPassageCreatesPageAnnotation() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val annotation = engine.highlightPassage(
            quote = "spatial optics",
            note = "Key definition",
            colorHex = "#FF0088",
        )
        assertNotNull(annotation)
        assertEquals(0, annotation!!.pageIndex)
        assertEquals("spatial optics", annotation.quote)
        assertEquals("Key definition", annotation.note)
        assertEquals("#FF0088", annotation.colorHex)
        assertFalse(annotation.isBookmark)
        assertEquals(listOf(annotation), engine.state.value.annotations)
        assertEquals(listOf(annotation), engine.annotationsForPage(0))
        assertTrue(engine.annotationsForPage(1).isEmpty())
        assertEquals(listOf(annotation), engine.state.value.currentPageAnnotations)
    }

    @Test
    fun engine_highlightPassageRejectsBlankQuoteAndUsesThemeDefault() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        engine.setTheme(ReadingTheme.CRIMSON_FOCUS)
        assertNull(engine.highlightPassage("   "))
        val annotation = engine.highlightPassage("optics")
        assertEquals(ReadingTheme.CRIMSON_FOCUS.highlightHex, annotation!!.colorHex)
        assertNotNull(engine.addAnnotation(0, "   ", isBookmark = true))
    }

    @Test
    fun engine_addAnnotationClampsPageIndexAndGeneratesUniqueIds() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val first = engine.addAnnotation(999, "quote one", "note", "#123456")
        val second = engine.addAnnotation(-4, "quote two")
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(engine.state.value.pageCount - 1, first!!.pageIndex)
        assertEquals(0, second!!.pageIndex)
        assertTrue(first.id != second.id)
        assertEquals(2, engine.state.value.annotations.size)
        assertNull(engine.addAnnotation(0, "  "))
    }

    @Test
    fun engine_bookmarkCurrentPageUpdatesBookmarkedPagesAndRemovalClearsIt() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        engine.nextPage()
        val bookmark = engine.bookmarkCurrentPage(note = "Resume here")
        assertNotNull(bookmark)
        assertTrue(bookmark!!.isBookmark)
        assertEquals(1, bookmark.pageIndex)
        assertEquals("Resume here", bookmark.note)
        assertTrue(bookmark.quote.isNotBlank())
        assertTrue(bookmark.quote.length <= 160)
        assertTrue(1 in engine.state.value.bookmarkedPages)
        val removed = engine.removeAnnotation(bookmark.id)
        assertTrue(removed)
        assertTrue(engine.state.value.annotations.isEmpty())
        assertTrue(engine.state.value.bookmarkedPages.isEmpty())
        assertFalse(engine.removeAnnotation("missing-id"))
    }

    @Test
    fun engine_removeAnnotationLeavesOtherAnnotationsAndBookmarksIntact() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val highlight = engine.highlightPassage("optics", note = "h")!!
        val bookmark = engine.bookmarkCurrentPage()!!
        assertTrue(engine.removeAnnotation(highlight.id))
        assertEquals(listOf(bookmark), engine.state.value.annotations)
        assertTrue(0 in engine.state.value.bookmarkedPages)
    }

    // ── Engine: progress, ETA & voice ───────────────────────────────────────

    @Test
    fun engine_progressPercentAndEtaReflectSpokenPositionAtWpm() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val initial = engine.state.value
        val pageCount = initial.pageCount
        assertTrue(pageCount >= 3)
        assertTrue(initial.progressPercent in 1..99)
        assertTrue(initial.remainingWords > 0)
        assertTrue(initial.etaMinutes > 0)
        assertEquals(
            (initial.remainingWords + 220 - 1) / 220,
            initial.etaMinutes,
        )

        engine.goToPage(pageCount - 1)
        val end = engine.state.value
        assertEquals(100, end.progressPercent)
        assertEquals(0, end.remainingWords)
        assertEquals(0, end.etaMinutes)
        assertEquals(1.0f, end.progressFraction, 0.0001f)
    }

    @Test
    fun engine_progressIncreasesMonotonicallyAcrossPages() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        var previousProgress = -1
        var previousEta = Int.MAX_VALUE
        for (page in 0 until engine.state.value.pageCount) {
            engine.goToPage(page)
            val state = engine.state.value
            assertTrue(state.progressPercent >= previousProgress)
            assertTrue(state.etaMinutes <= previousEta)
            previousProgress = state.progressPercent
            previousEta = state.etaMinutes
        }
        assertEquals(100, previousProgress)
        assertEquals(0, previousEta)
    }

    @Test
    fun engine_wordsPerMinuteChangesEtaAndClamps() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        assertEquals(100, engine.setWordsPerMinute(10))
        val slowEta = engine.state.value.etaMinutes
        assertEquals(600, engine.setWordsPerMinute(5000))
        val fastEta = engine.state.value.etaMinutes
        assertTrue(slowEta >= fastEta)
        val remaining = engine.state.value.remainingWords
        if (remaining > 0) {
            assertTrue(fastEta < slowEta)
            assertEquals((remaining + 600 - 1) / 600, fastEta)
        }
        assertEquals(220, engine.setWordsPerMinute(220))
    }

    @Test
    fun engine_emptyDocumentHasZeroProgressAndEta() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown("")
        val state = engine.state.value
        assertEquals(1, state.pageCount)
        assertEquals(0, state.progressPercent)
        assertEquals(0, state.etaMinutes)
        assertEquals(0, state.wordsRead)
        assertEquals(0, state.totalWords)
    }

    @Test
    fun engine_voiceCommandNavigatesAndReadsAloud() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        assertTrue(engine.handleVoiceCommand("next page"))
        assertEquals(1, engine.state.value.currentPageIndex)
        assertTrue(engine.handleVoiceCommand("previous page"))
        assertEquals(0, engine.state.value.currentPageIndex)
        assertTrue(engine.handleVoiceCommand("go to page 3"))
        assertEquals(2, engine.state.value.currentPageIndex)
        assertTrue(engine.handleVoiceCommand("bookmark this"))
        assertTrue(2 in engine.state.value.bookmarkedPages)
        assertTrue(engine.handleVoiceCommand("switch to warm amber"))
        assertEquals(ReadingTheme.WARM_AMBER_NIGHT, engine.state.value.theme)
        assertTrue(engine.handleVoiceCommand("obsidian mode"))
        assertEquals(ReadingTheme.OBSIDIAN_TRANSPARENT, engine.state.value.theme)
        assertFalse(engine.handleVoiceCommand(""))
        assertFalse(engine.handleVoiceCommand("do something unknown"))
    }

    @Test
    fun engine_voiceReadAloudExtractsCleanTextAndResetsOnPageTurn() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(
            "# **Speak** Now\n\nVisit [Aura](https://example.com) with `code`.\n\n" +
                "filler words for extra pages ".repeat(120),
        )
        assertTrue(engine.handleVoiceCommand("Read this page aloud"))
        val narration = engine.state.value.lastNarrationText
        assertTrue(narration.contains("Speak Now"))
        assertTrue(narration.contains("Visit Aura with code."))
        assertFalse(narration.contains("**"))
        assertFalse(narration.contains("`"))
        assertFalse(narration.contains("https://"))
        assertTrue(engine.nextPage())
        assertEquals("", engine.state.value.lastNarrationText)
    }

    @Test
    fun engine_narrationForCurrentPageMatchesReadAloud() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown())
        val preview = engine.narrationForCurrentPage()
        val spoken = engine.readCurrentPageAloud()
        assertEquals(preview, spoken)
        assertTrue(spoken.contains("Main Heading"))
        assertTrue(spoken.contains("Paragraph 0"))
        assertEquals(spoken, engine.state.value.lastNarrationText)
    }

    // ── Engine: imports & reload ────────────────────────────────────────────

    @Test
    fun engine_loadPdfPagesSetsFormatTextAndProgress() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadPdfPages(
            pages = listOf("PDF page one with alpha.", "PDF page two with beta."),
            title = "Research PDF",
            author = "Dr. Optics",
        )
        val state = engine.state.value
        assertEquals(DocumentFormat.PDF, state.format)
        assertEquals("Research PDF", state.title)
        assertEquals("Dr. Optics", state.author)
        assertTrue(state.currentPage!!.plainText.contains("alpha"))
        assertTrue(state.document!!.plainText.contains("beta"))
        assertTrue(state.totalWords > 0)
    }

    @Test
    fun engine_loadEpubExtractsHeadingsAndToc() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadEpub(
            chapters = listOf(
                "<h1>Chapter One</h1><p>Hello <b>world</b>.</p>",
                "<h2>Section Two</h2><ul><li>One</li><li>Two</li></ul>",
            ),
            title = "Spatial Book",
        )
        val state = engine.state.value
        assertEquals(DocumentFormat.EPUB, state.format)
        assertEquals("Spatial Book", state.title)
        assertEquals(listOf("Chapter One", "Section Two"), state.toc.map { it.title })
        val text = state.document!!.plainText
        assertTrue(text.contains("Hello world."))
        assertTrue(text.contains("One"))
        assertTrue(text.contains("Two"))
    }

    @Test
    fun engine_loadDocumentSupportsAllFormats() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadDocument("# Markdown", DocumentFormat.MARKDOWN, title = "Md")
        assertEquals(DocumentFormat.MARKDOWN, engine.state.value.format)
        engine.loadDocument("<h1>EPUB</h1><p>body</p>", DocumentFormat.EPUB, title = "Ep")
        assertEquals(DocumentFormat.EPUB, engine.state.value.format)
        assertEquals("EPUB", engine.state.value.toc.single().title)
        engine.loadDocument("Plain PDF text", DocumentFormat.PDF, title = "Pdf")
        assertEquals(DocumentFormat.PDF, engine.state.value.format)
        assertTrue(engine.state.value.document!!.plainText.contains("Plain PDF text"))
    }

    @Test
    fun engine_reloadResetsReadingStateButKeepsPreferences() {
        val engine = SpatialDocumentReaderEngine()
        engine.loadMarkdown(pagedMarkdown(), author = "First")
        engine.setTheme(ReadingTheme.WARM_AMBER_NIGHT)
        engine.setFontSizeSp(24)
        engine.setWordsPerMinute(300)
        engine.nextPage()
        engine.search("optics")
        engine.highlightPassage("optics")
        engine.bookmarkCurrentPage()

        engine.loadMarkdown("# Fresh Start\n\nNew body text.", author = "Second")
        val state = engine.state.value
        assertEquals("Fresh Start", state.title)
        assertEquals("Second", state.author)
        assertEquals(0, state.currentPageIndex)
        assertEquals(0, state.pageTurnCount)
        assertEquals("", state.searchQuery)
        assertTrue(state.searchResults.isEmpty())
        assertTrue(state.annotations.isEmpty())
        assertTrue(state.bookmarkedPages.isEmpty())
        assertEquals("", state.lastNarrationText)
        assertEquals(ReadingTheme.WARM_AMBER_NIGHT, state.theme)
        assertEquals(24, state.fontSizeSp)
        assertEquals(300, state.wordsPerMinute)
    }
}
