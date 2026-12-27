package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialMarkdownNotesEngineTest {

    private var now = 1_768_473_000_000L
    private var nextId = 0

    private fun engine(): SpatialMarkdownNotesEngine {
        nextId = 0
        return SpatialMarkdownNotesEngine(
            clock = { now },
            idGenerator = {
                nextId += 1
                "note-$nextId"
            },
        )
    }

    // ── Parser: headings, tasks, bullets, code fences ───────────────────────

    @Test
    fun parseHeadings_levelsOneToThree_includingClosingHashes() {
        val parsed = SpatialMarkdownParser.parse(
            """
            # Title
            ## Section ##
            ### Detail
            #### Too Deep
            """.trimIndent()
        )
        assertEquals(3, parsed.headings.size)
        assertEquals(listOf(1, 2, 3), parsed.headings.map { it.level })
        assertEquals(listOf("Title", "Section", "Detail"), parsed.headings.map { it.text })
        assertEquals(listOf(0, 1, 2), parsed.headings.map { it.lineIndex })
        val deep = parsed.blocks.last()
        assertTrue(deep is SpatialNoteBlock.Paragraph)
        assertEquals("#### Too Deep", (deep as SpatialNoteBlock.Paragraph).text)
    }

    @Test
    fun parseHeadings_requiresSpaceAfterHashes() {
        val parsed = SpatialMarkdownParser.parse("#NotAHeading")
        assertTrue(parsed.headings.isEmpty())
        assertEquals(1, parsed.paragraphs.size)
        assertEquals("#NotAHeading", parsed.paragraphs.single().text)
    }

    @Test
    fun parseTaskChecklist_supportsMarkersAndCheckedStates() {
        val markdown = """
            # Tasks
            - [ ] open dash
            * [x] done star
            + [X] done plus uppercase
              - [ ] nested item
            - plain bullet
        """.trimIndent()
        val parsed = SpatialMarkdownParser.parse(markdown)

        assertEquals(4, parsed.tasks.size)
        assertEquals(listOf(1, 2, 3, 4), parsed.tasks.map { it.lineIndex })
        assertEquals(listOf("open dash", "done star", "done plus uppercase", "nested item"), parsed.tasks.map { it.text })
        assertEquals(listOf(false, true, true, false), parsed.tasks.map { it.checked })
        assertEquals(2, parsed.completedTaskCount)
        assertEquals(2, parsed.openTaskCount)
        assertEquals(4, parsed.taskCount)
        assertEquals(0.5f, parsed.checklistProgress, 0.0001f)

        assertEquals(1, parsed.bullets.size)
        assertEquals("plain bullet", parsed.bullets.single().text)
        assertEquals(5, parsed.bullets.single().lineIndex)
    }

    @Test
    fun parseTaskChecklist_emptyTaskBodyIsAllowed() {
        val parsed = SpatialMarkdownParser.parse("- [ ]\n- [x]   ")
        assertEquals(2, parsed.tasks.size)
        assertEquals("", parsed.tasks[0].text)
        assertFalse(parsed.tasks[0].checked)
        assertEquals("", parsed.tasks[1].text)
        assertTrue(parsed.tasks[1].checked)
    }

    @Test
    fun parseBulletLists_supportsAllMarkers() {
        val parsed = SpatialMarkdownParser.parse(
            """
            - one
            * two
            + three
            """.trimIndent()
        )
        assertEquals(listOf("one", "two", "three"), parsed.bullets.map { it.text })
        assertEquals(listOf(0, 1, 2), parsed.bullets.map { it.lineIndex })
        assertTrue(parsed.tasks.isEmpty())
    }

    @Test
    fun parseFencedCodeBlocks_preservesLanguageBodyAndLineRange() {
        val markdown = """
            Intro
            ```kotlin
            val x = 1
            # not a heading
            ```
            ~~~bash
            echo hi
            ~~~
        """.trimIndent()
        val parsed = SpatialMarkdownParser.parse(markdown)

        assertEquals(1, parsed.paragraphs.size)
        assertEquals("Intro", parsed.paragraphs.single().text)
        assertEquals(2, parsed.codeBlocks.size)

        val kotlinBlock = parsed.codeBlocks[0]
        assertEquals("kotlin", kotlinBlock.language)
        assertEquals("val x = 1\n# not a heading", kotlinBlock.code)
        assertEquals(1, kotlinBlock.lineIndex)
        assertEquals(4, kotlinBlock.endLineIndex)

        val bashBlock = parsed.codeBlocks[1]
        assertEquals("bash", bashBlock.language)
        assertEquals("echo hi", bashBlock.code)
        assertEquals(5, bashBlock.lineIndex)
        assertEquals(7, bashBlock.endLineIndex)

        assertTrue(parsed.headings.isEmpty())
    }

    @Test
    fun parseFencedCodeBlock_unclosedRunsToEndOfDocument() {
        val parsed = SpatialMarkdownParser.parse("```\nline1\nline2")
        val block = parsed.codeBlocks.single()
        assertEquals("", block.language)
        assertEquals("line1\nline2", block.code)
        assertEquals(0, block.lineIndex)
        assertEquals(2, block.endLineIndex)
    }

    @Test
    fun parseParagraphs_mergesConsecutiveProseLines() {
        val parsed = SpatialMarkdownParser.parse(
            """
            First line
            second line

            Another paragraph
            - bullet breaks paragraph
            """.trimIndent()
        )
        assertEquals(2, parsed.paragraphs.size)
        assertEquals("First line second line", parsed.paragraphs[0].text)
        assertEquals(0, parsed.paragraphs[0].lineIndex)
        assertEquals("Another paragraph", parsed.paragraphs[1].text)
        assertEquals(3, parsed.paragraphs[1].lineIndex)
        assertEquals("bullet breaks paragraph", parsed.bullets.single().text)
    }

    // ── Parser: wikilinks, tags, word count, reading time ───────────────────

    @Test
    fun extractWikilinks_handlesAliasesAnchorsAndDedupes() {
        val markdown = """
            See [[Alpha]], [[Beta|the beta]] and [[Gamma#Section|jump]].
            Inline `[[NotALink]]` is ignored.
            [[Alpha]]

            ```md
            [[InsideCodeFence]]
            ```
            Empty [[#OnlyAnchor]] and [[ | alias]] are ignored.
        """.trimIndent()
        val parsed = SpatialMarkdownParser.parse(markdown)
        assertEquals(listOf("Alpha", "Beta", "Gamma"), parsed.wikilinks)
    }

    @Test
    fun extractWikilinks_trimsWhitespaceAndHandlesTildeFence() {
        val markdown = "[[  Spaced Note  ]]\n~~~\n[[Hidden]]\n~~~\n[[After]]"
        assertEquals(listOf("Spaced Note", "After"), SpatialMarkdownParser.extractWikilinks(markdown))
    }

    @Test
    fun extractTags_normalizesAndIgnoresCodeAndCSharp() {
        val markdown = """
            # Sprint Notes
            Plan #Work and #Design/Ideas, plus C# and #work.
            `#NotATag` and `#also-not`

            ```sh
            # shell comment
            echo "#fenced"
            ```
            #trailing- stays #done
        """.trimIndent()
        val tags = SpatialMarkdownParser.extractTags(markdown)
        assertEquals(listOf("work", "design/ideas", "trailing", "done"), tags)
    }

    @Test
    fun countWords_excludesCodeFencesAndMarkdownMarkers() {
        val markdown = """
            # Hello World
            - [x] ship notes
            Some prose here.
            ```kotlin
            val ignored = 42
            ```
            - bullet item
        """.trimIndent()
        // Hello World (2) + ship notes (2) + Some prose here (3) + bullet item (2)
        assertEquals(9, SpatialMarkdownParser.countWords(markdown))
        assertEquals(0, SpatialMarkdownParser.countWords(""))
        assertEquals(0, SpatialMarkdownParser.countWords("```\nonly code\n```"))
    }

    @Test
    fun countWords_countsWikilinkWordsAndContractions() {
        assertEquals(3, SpatialMarkdownParser.countWords("See [[Alpha|Alias]]"))
        assertEquals(2, SpatialMarkdownParser.countWords("don't stop"))
        assertEquals(2, SpatialMarkdownParser.countWords("café résumé"))
    }

    @Test
    fun readingTime_roundsUpAtWordsPerMinute() {
        assertEquals(0, SpatialMarkdownParser.readingTimeMinutes(0))
        assertEquals(0, SpatialMarkdownParser.readingTimeSeconds(0))
        assertEquals(1, SpatialMarkdownParser.readingTimeMinutes(1))
        assertEquals(1, SpatialMarkdownParser.readingTimeSeconds(1))
        assertEquals(1, SpatialMarkdownParser.readingTimeMinutes(200))
        assertEquals(60, SpatialMarkdownParser.readingTimeSeconds(200))
        assertEquals(2, SpatialMarkdownParser.readingTimeMinutes(201))
        assertEquals(61, SpatialMarkdownParser.readingTimeSeconds(201))
        assertEquals(10, SpatialMarkdownParser.readingTimeMinutes(2000))
    }

    @Test
    fun parse_aggregatesFieldsAndReadingTimeFromMarkdown() {
        val words = (1..201).joinToString(" ") { "word" }
        val markdown = "## Body\n\n$words"
        val parsed = SpatialMarkdownParser.parse(markdown)
        assertEquals(202, parsed.wordCount)
        assertEquals(2, parsed.readingTimeMinutes)
        assertEquals(61, parsed.readingTimeSeconds)
        assertEquals("Body", parsed.headings.single().text)
    }

    @Test
    fun parse_normalizesCrLfLineEndings() {
        val parsed = SpatialMarkdownParser.parse("- [ ] one\r\n- [x] two\r\n\r\nText")
        assertEquals(listOf(0, 1), parsed.tasks.map { it.lineIndex })
        assertEquals(0, parsed.tasks[0].lineIndex)
        assertEquals("Text", parsed.paragraphs.single().text)
    }

    // ── Engine: CRUD, ordering, tags ────────────────────────────────────────

    @Test
    fun createNote_appliesDefaultsAndNormalizesTags() {
        val engine = engine()
        val card = engine.createNote(
            title = "  Notes  ",
            markdown = "Body",
            tags = listOf(" Work ", "#Ideas", "WORK", "", "#"),
        )
        assertEquals("note-1", card.id)
        assertEquals("Notes", card.title)
        assertEquals("Body", card.markdown)
        assertEquals(listOf("work", "ideas"), card.tags)
        assertFalse(card.pinned)
        assertEquals(now, card.updatedAtMs)
        assertTrue(card.linkedNoteIds.isEmpty())
        assertEquals(1, engine.notes.size)
        assertEquals(card, engine.note("note-1"))
    }

    @Test
    fun createNote_derivesTitleFromFirstHeadingOrFallback() {
        val engine = engine()
        val withHeading = engine.createNote(title = "   ", markdown = "Intro\n\n## Roadmap\nDetails")
        assertEquals("Roadmap", withHeading.title)

        val empty = engine.createNote(title = "", markdown = "")
        assertEquals(SpatialMarkdownNotesEngine.DEFAULT_TITLE, empty.title)
    }

    @Test
    fun createNote_explicitIdAndDuplicateRejection() {
        val engine = engine()
        val first = engine.createNote(title = "One", id = "custom-id")
        assertEquals("custom-id", first.id)

        val error = runCatching { engine.createNote(title = "Two", id = "custom-id") }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertEquals(1, engine.notes.size)

        val blankError = runCatching { engine.createNote(title = "Blank", id = "  ") }.exceptionOrNull()
        assertNotNull(blankError)
        assertTrue(blankError is IllegalArgumentException)
    }

    @Test
    fun createNote_generatedIdCollisionGetsNumericSuffix() {
        val engine = SpatialMarkdownNotesEngine(
            clock = { now },
            idGenerator = { "fixed" },
        )
        val first = engine.createNote(title = "One")
        val second = engine.createNote(title = "Two")
        val third = engine.createNote(title = "Three")
        assertEquals(listOf("fixed", "fixed-2", "fixed-3"), listOf(first.id, second.id, third.id))
        assertEquals(3, engine.notes.size)
    }

    @Test
    fun createNote_normalizesCrLfMarkdown() {
        val engine = engine()
        val card = engine.createNote(title = "Line endings", markdown = "a\r\nb\rc")
        assertEquals("a\nb\nc", card.markdown)
    }

    @Test
    fun updateNote_editsOnlySuppliedFieldsAndBumpsTimestamp() {
        val engine = engine()
        val card = engine.createNote(title = "Original", markdown = "body", tags = listOf("a"))
        val created = now
        now += 500

        val updated = engine.updateNote(card.id, markdown = "new body")!!
        assertEquals("Original", updated.title)
        assertEquals("new body", updated.markdown)
        assertEquals(listOf("a"), updated.tags)
        assertFalse(updated.pinned)
        assertEquals(created + 500, updated.updatedAtMs)
        assertEquals(updated, engine.note(card.id))

        now += 500
        val pinned = engine.updateNote(card.id, pinned = true, tags = listOf("#B", "b"))!!
        assertEquals("Original", pinned.title)
        assertEquals("new body", pinned.markdown)
        assertEquals(listOf("b"), pinned.tags)
        assertTrue(pinned.pinned)
        assertEquals(created + 1000, pinned.updatedAtMs)
    }

    @Test
    fun updateNote_unknownIdReturnsNull() {
        val engine = engine()
        assertNull(engine.updateNote("missing", title = "X"))
        assertNull(engine.renameNote("missing", "X"))
        assertNull(engine.setPinned("missing", true))
        assertNull(engine.togglePin("missing"))
        assertNull(engine.parseNote("missing"))
    }

    @Test
    fun updateNote_blankTitleResetsFromHeadingOrDefault() {
        val engine = engine()
        val card = engine.createNote(title = "Named", markdown = "# Derived\nText")
        val derived = engine.updateNote(card.id, title = "  ")!!
        assertEquals("Derived", derived.title)

        val untitled = engine.updateNote(card.id, title = " ", markdown = "no heading")!!
        assertEquals(SpatialMarkdownNotesEngine.DEFAULT_TITLE, untitled.title)
    }

    @Test
    fun updateNote_markdownOnUntitledNoteDerivesFirstHeading() {
        val engine = engine()
        val card = engine.createNote(title = "", markdown = "")
        assertEquals(SpatialMarkdownNotesEngine.DEFAULT_TITLE, card.title)
        val updated = engine.updateNote(card.id, markdown = "# Fresh Title\nBody")!!
        assertEquals("Fresh Title", updated.title)
    }

    @Test
    fun togglePin_returnsNewStateAndReordersPinnedFirst() {
        val engine = engine()
        val first = engine.createNote(title = "First")
        now += 1000
        val second = engine.createNote(title = "Second")
        assertEquals(listOf(second.id, first.id), engine.notes.map { it.id })

        assertEquals(true, engine.togglePin(first.id))
        assertTrue(engine.note(first.id)!!.pinned)
        assertEquals(now, engine.note(first.id)!!.updatedAtMs)
        assertEquals(listOf(first.id, second.id), engine.notes.map { it.id })
        assertEquals(1, engine.state.value.pinnedCount)
        assertEquals(listOf(first.id), engine.state.value.pinnedNotes.map { it.id })

        assertEquals(false, engine.togglePin(first.id))
        assertFalse(engine.note(first.id)!!.pinned)
    }

    @Test
    fun notes_orderedPinnedThenUpdatedDescThenId() {
        val engine = engine()
        // Same timestamp ties are broken by id.
        val c = engine.createNote(title = "C", id = "c")
        val a = engine.createNote(title = "A", id = "a")
        val b = engine.createNote(title = "B", id = "b", pinned = true)
        assertEquals(listOf(b.id, a.id, c.id), engine.notes.map { it.id })

        now += 1000
        engine.updateNote(c.id, markdown = "changed")
        assertEquals(listOf(b.id, c.id, a.id), engine.notes.map { it.id })
    }

    @Test
    fun deleteNote_removesCardAndReturnsFalseForUnknown() {
        val engine = engine()
        val card = engine.createNote(title = "Temp")
        assertTrue(engine.deleteNote(card.id))
        assertNull(engine.note(card.id))
        assertTrue(engine.notes.isEmpty())
        assertFalse(engine.deleteNote(card.id))
    }

    @Test
    fun clearVault_emptiesStateAndIndex() {
        val engine = engine()
        val target = engine.createNote(title = "Target")
        engine.createNote(title = "Source", markdown = "[[Target]]")
        assertFalse(engine.state.value.backlinkIndex.isEmpty())

        engine.clearVault()
        assertTrue(engine.notes.isEmpty())
        assertTrue(engine.state.value.backlinkIndex.isEmpty())
        assertEquals(0, engine.state.value.noteCount)
        assertTrue(engine.backlinksFor(target.id).isEmpty())
    }

    @Test
    fun card_hasChecklistReflectsParsedTasks() {
        val engine = engine()
        val withTask = engine.createNote(title = "Tasks", markdown = "- [ ] one")
        val withoutTask = engine.createNote(title = "Plain", markdown = "- bullet")
        assertTrue(withTask.hasChecklist)
        assertFalse(withoutTask.hasChecklist)
        assertEquals(1, engine.checklistItems(withTask.id).size)
        assertTrue(engine.checklistItems(withoutTask.id).isEmpty())
    }

    @Test
    fun state_exposesAggregateCountsTagsAndWordCount() {
        val engine = engine()
        engine.createNote(title = "One", markdown = "alpha beta", tags = listOf("zeta", "#Alpha"))
        engine.createNote(title = "Two", markdown = "gamma", tags = listOf("beta"), pinned = true)
        val state = engine.state.value
        assertEquals(2, state.noteCount)
        assertEquals(1, state.pinnedCount)
        assertEquals(listOf("alpha", "beta", "zeta"), state.allTags)
        assertEquals(3, state.totalWordCount)
        assertEquals(listOf("alpha", "beta", "zeta"), engine.allTags())
    }

    // ── Engine: interactive checklist toggle ────────────────────────────────

    @Test
    fun toggleChecklistItem_flipsCheckboxPreservingFormatting() {
        val engine = engine()
        val card = engine.createNote(
            title = "Plan",
            markdown = "# Plan\n- [ ] first\n  - [x] nested\n* [ ] star\n+ [X] upper",
        )
        val created = now
        now += 250

        assertTrue(engine.toggleChecklistItem(card.id, 1))
        var updated = engine.note(card.id)!!
        assertEquals("# Plan\n- [x] first\n  - [x] nested\n* [ ] star\n+ [X] upper", updated.markdown)
        assertEquals(created + 250, updated.updatedAtMs)

        assertTrue(engine.toggleChecklistItem(card.id, 2))
        assertEquals("# Plan\n- [x] first\n  - [ ] nested\n* [ ] star\n+ [X] upper", engine.note(card.id)!!.markdown)

        assertTrue(engine.toggleChecklistItem(card.id, 3))
        assertEquals("# Plan\n- [x] first\n  - [ ] nested\n* [x] star\n+ [X] upper", engine.note(card.id)!!.markdown)

        assertTrue(engine.toggleChecklistItem(card.id, 4))
        updated = engine.note(card.id)!!
        assertEquals("# Plan\n- [x] first\n  - [ ] nested\n* [x] star\n+ [ ] upper", updated.markdown)
        assertEquals(listOf(true, false, true, false), engine.checklistItems(card.id).map { it.checked })
    }

    @Test
    fun toggleChecklistItem_togglesBackToUnchecked() {
        val engine = engine()
        val card = engine.createNote(title = "T", markdown = "- [ ] item")
        assertTrue(engine.toggleChecklistItem(card.id, 0))
        assertEquals("- [x] item", engine.note(card.id)!!.markdown)
        assertTrue(engine.toggleChecklistItem(card.id, 0))
        assertEquals("- [ ] item", engine.note(card.id)!!.markdown)
        // Surrounding text and trailing whitespace are preserved.
        val spaced = engine.createNote(title = "S", markdown = "- [ ] keep trailing  ")
        assertTrue(engine.toggleChecklistItem(spaced.id, 0))
        assertEquals("- [x] keep trailing  ", engine.note(spaced.id)!!.markdown)
    }

    @Test
    fun toggleChecklistItem_rejectsUnknownNoteAndInvalidIndexes() {
        val engine = engine()
        val card = engine.createNote(title = "T", markdown = "- [ ] item")
        assertFalse(engine.toggleChecklistItem("missing", 0))
        assertFalse(engine.toggleChecklistItem(card.id, -1))
        assertFalse(engine.toggleChecklistItem(card.id, 1))
        assertFalse(engine.toggleChecklistItem(card.id, 999))
    }

    @Test
    fun toggleChecklistItem_rejectsNonChecklistLines() {
        val engine = engine()
        val markdown = """
            # Heading
            - plain bullet
            Paragraph text
            - [y] not a checkbox
            > quoted
        """.trimIndent()
        val card = engine.createNote(title = "T", markdown = markdown)
        val before = now
        now += 500
        for (index in 0..4) {
            assertFalse("line $index should not toggle", engine.toggleChecklistItem(card.id, index))
        }
        assertEquals(markdown, engine.note(card.id)!!.markdown)
        assertEquals(before, engine.note(card.id)!!.updatedAtMs)
    }

    @Test
    fun toggleChecklistItem_ignoresLinesInsideFencedCodeBlocks() {
        val engine = engine()
        val markdown = "# Code\n```md\n- [ ] inside\n```\n- [ ] outside"
        val card = engine.createNote(title = "T", markdown = markdown)
        assertFalse(engine.toggleChecklistItem(card.id, 2))
        assertEquals(markdown, engine.note(card.id)!!.markdown)

        assertTrue(engine.toggleChecklistItem(card.id, 4))
        assertEquals("# Code\n```md\n- [ ] inside\n```\n- [x] outside", engine.note(card.id)!!.markdown)
    }

    @Test
    fun toggleChecklistItem_worksWithCrLfInput() {
        val engine = engine()
        val card = engine.createNote(title = "T", markdown = "- [ ] one\r\n- [x] two\r\n")
        assertTrue(engine.toggleChecklistItem(card.id, 0))
        assertEquals("- [x] one\n- [x] two\n", engine.note(card.id)!!.markdown)
    }

    @Test
    fun toggleChecklistItem_preservesBacklinksAndLinks() {
        val engine = engine()
        val target = engine.createNote(title = "Target")
        val source = engine.createNote(title = "Source", markdown = "[ ] not task\n- [ ] see [[Target]]")
        val beforeLinks = engine.note(source.id)!!.linkedNoteIds
        assertTrue(engine.toggleChecklistItem(source.id, 1))
        assertEquals(beforeLinks, engine.note(source.id)!!.linkedNoteIds)
        assertEquals(listOf(source.id), engine.backlinkIdsFor(target.id))
        assertTrue(engine.note(source.id)!!.markdown.endsWith("- [x] see [[Target]]"))
    }

    // ── Engine: backlinks & wikilink resolution ─────────────────────────────

    @Test
    fun backlinks_areBidirectionalForTitleLinks() {
        val engine = engine()
        val beta = engine.createNote(title = "Beta", id = "beta")
        val alpha = engine.createNote(title = "Alpha", id = "alpha", markdown = "See [[Beta]].")

        assertEquals(listOf("beta"), engine.note("alpha")!!.linkedNoteIds)
        assertEquals(listOf(alpha.id), engine.backlinksFor(beta.id).map { it.id })
        assertEquals(listOf(alpha.id), engine.backlinkIdsFor(beta.id))
        assertEquals(listOf(alpha.id), engine.state.value.backlinkIndex["beta"])
        assertEquals(listOf(beta.id), engine.outgoingLinksFor(alpha.id).map { it.id })
        assertTrue(engine.backlinksFor(alpha.id).isEmpty())
        assertTrue(engine.outgoingLinksFor(beta.id).isEmpty())
        assertTrue(engine.backlinksFor("unknown").isEmpty())
        assertTrue(engine.backlinkIdsFor("unknown").isEmpty())
    }

    @Test
    fun backlinks_resolveWhenTargetNoteIsCreatedLater() {
        val engine = engine()
        val alpha = engine.createNote(title = "Alpha", id = "alpha", markdown = "Link [[Gamma]]")
        assertTrue(engine.note("alpha")!!.linkedNoteIds.isEmpty())

        val gamma = engine.createNote(title = "Gamma", id = "gamma")
        assertEquals(listOf("gamma"), engine.note("alpha")!!.linkedNoteIds)
        assertEquals(listOf("alpha"), engine.backlinkIdsFor(gamma.id))
        assertEquals(listOf("alpha"), engine.backlinksFor(gamma.id).map { it.id })
    }

    @Test
    fun backlinks_areCaseInsensitiveAndMatchAliasesAnchorsSlugsAndIds() {
        val engine = engine()
        val target = engine.createNote(title = "Beta Note", id = "target-1")
        val source = engine.createNote(
            title = "Source",
            id = "source-1",
            markdown = """
                [[beta note]]
                [[BETA-NOTE]]
                [[Beta Note#Details|alias]]
                [[target-1]]
                [[Beta Note]]
            """.trimIndent(),
        )
        assertEquals(listOf("target-1"), engine.note(source.id)!!.linkedNoteIds)
        assertEquals(listOf("source-1"), engine.backlinkIdsFor(target.id))
    }

    @Test
    fun backlinks_matchNoteIdBeforeConflictingTitle() {
        val engine = engine()
        val first = engine.createNote(title = "Other", id = "special")
        val second = engine.createNote(title = "special", id = "second")
        val source = engine.createNote(title = "Source", id = "source", markdown = "[[special]]")
        // Id lookup wins over another note whose title is "special".
        assertEquals(listOf(first.id), engine.note(source.id)!!.linkedNoteIds)
        assertTrue(engine.backlinksFor(second.id).isEmpty())
        assertEquals(listOf("source"), engine.backlinkIdsFor(first.id))
    }

    @Test
    fun backlinks_excludeSelfLinksAndUnresolvedTargets() {
        val engine = engine()
        val self = engine.createNote(title = "Self", id = "self", markdown = "[[Self]] and [[Ghost]]")
        assertTrue(engine.note(self.id)!!.linkedNoteIds.isEmpty())
        assertTrue(engine.backlinksFor(self.id).isEmpty())
        assertTrue(engine.state.value.backlinkIndex.isEmpty())
    }

    @Test
    fun backlinks_multipleSourcesSortedById() {
        val engine = engine()
        val target = engine.createNote(title = "Hub", id = "hub")
        engine.createNote(title = "Zed", id = "z", markdown = "[[Hub]]")
        engine.createNote(title = "Amy", id = "a", markdown = "[[Hub]]")
        engine.createNote(title = "Mid", id = "m", markdown = "[[hub]]")

        assertEquals(listOf("a", "m", "z"), engine.backlinkIdsFor(target.id))
        assertEquals(setOf("a", "m", "z"), engine.backlinksFor(target.id).map { it.id }.toSet())
    }

    @Test
    fun backlinks_updateWhenMarkdownChanges() {
        val engine = engine()
        val target = engine.createNote(title = "Target", id = "target")
        val source = engine.createNote(title = "Source", id = "source", markdown = "[[Target]]")
        assertEquals(listOf("target"), engine.note(source.id)!!.linkedNoteIds)

        engine.setNoteMarkdown(source.id, "no links now")
        assertTrue(engine.note(source.id)!!.linkedNoteIds.isEmpty())
        assertTrue(engine.backlinksFor(target.id).isEmpty())
        assertFalse(engine.state.value.backlinkIndex.containsKey(target.id))

        engine.updateNote(source.id, markdown = "[[Target]] again")
        assertEquals(listOf("source"), engine.backlinkIdsFor(target.id))
    }

    @Test
    fun backlinks_updateWhenTargetRenamedOrDeleted() {
        val engine = engine()
        val beta = engine.createNote(title = "Beta", id = "beta-id")
        val alpha = engine.createNote(title = "Alpha", id = "alpha-id", markdown = "[[Beta]]")
        assertEquals(listOf("beta-id"), engine.note(alpha.id)!!.linkedNoteIds)

        engine.renameNote(beta.id, "Renamed")
        assertTrue(engine.note(alpha.id)!!.linkedNoteIds.isEmpty())
        assertTrue(engine.backlinksFor(beta.id).isEmpty())

        engine.updateNote(alpha.id, markdown = "[[Renamed]]")
        assertEquals(listOf("beta-id"), engine.note(alpha.id)!!.linkedNoteIds)
        assertEquals(listOf("alpha-id"), engine.backlinkIdsFor(beta.id))

        assertTrue(engine.deleteNote(beta.id))
        assertTrue(engine.note(alpha.id)!!.linkedNoteIds.isEmpty())
        assertTrue(engine.backlinksFor(beta.id).isEmpty())
    }

    @Test
    fun backlinks_removedWhenSourceDeleted() {
        val engine = engine()
        val target = engine.createNote(title = "Target", id = "target")
        val source = engine.createNote(title = "Source", id = "source", markdown = "[[Target]]")
        assertTrue(engine.deleteNote(source.id))
        assertTrue(engine.backlinksFor(target.id).isEmpty())
        assertFalse(engine.state.value.backlinkIndex.containsKey("target"))
    }

    @Test
    fun backlinks_linksInCodeAreIgnored() {
        val engine = engine()
        val target = engine.createNote(title = "Target", id = "target")
        val source = engine.createNote(
            title = "Source",
            id = "source",
            markdown = "`[[Target]]`\n```\n[[Target]]\n```",
        )
        assertTrue(engine.note(source.id)!!.linkedNoteIds.isEmpty())
        assertTrue(engine.backlinksFor(target.id).isEmpty())
    }

    // ── Engine: search ──────────────────────────────────────────────────────

    @Test
    fun search_emptyQueryReturnsAllOrderedByPinnedThenUpdated() {
        val engine = engine()
        val a = engine.createNote(title = "A", id = "a")
        now += 1000
        val b = engine.createNote(title = "B", id = "b")
        now += 1000
        val pinned = engine.createNote(title = "Pinned", id = "p", pinned = true)
        val hits = engine.search()
        assertEquals(listOf(pinned.id, b.id, a.id), hits.map { it.note.id })
        assertEquals(listOf(0, 0, 0), hits.map { it.score })
    }

    @Test
    fun search_titleMatchesOutrankBodyMatches() {
        val engine = engine()
        val titleHit = engine.createNote(title = "Alpha Guide", id = "title", markdown = "body text")
        now += 1000
        val bodyHit = engine.createNote(title = "Guide", id = "body", markdown = "alpha in body only")
        val hits = engine.search("alpha")
        assertEquals(listOf(titleHit.id, bodyHit.id), hits.map { it.note.id })

        assertEquals(10, hits[0].score)
        assertTrue(hits[0].matchedInTitle)
        assertFalse(hits[0].matchedInBody)

        assertEquals(3, hits[1].score)
        assertFalse(hits[1].matchedInTitle)
        assertTrue(hits[1].matchedInBody)
    }

    @Test
    fun search_requiresAllTextTokens_caseInsensitive() {
        val engine = engine()
        val both = engine.createNote(title = "Alpha", markdown = "contains BETA too")
        engine.createNote(title = "Alpha", markdown = "nothing else here")
        engine.createNote(title = "Gamma", markdown = "alpha but no bet")
        val hits = engine.search("alpha beta")
        assertEquals(listOf(both.id), hits.map { it.note.id })
        assertTrue(hits.single().matchedInTitle)
        assertTrue(hits.single().matchedInBody)
    }

    @Test
    fun search_noMatchesReturnsEmpty() {
        val engine = engine()
        engine.createNote(title = "Alpha", markdown = "body")
        assertTrue(engine.search("zzzz").isEmpty())
        assertTrue(engine.search("alpha missing").isEmpty())
    }

    @Test
    fun search_tagFiltersAndHashtagTokens() {
        val engine = engine()
        val work = engine.createNote(title = "Sprint", tags = listOf("Work", "urgent"))
        val personal = engine.createNote(title = "Cooking", tags = listOf("personal"))

        val tagParamHits = engine.search(tags = listOf("#WORK"))
        assertEquals(listOf(work.id), tagParamHits.map { it.note.id })
        assertEquals(listOf("work"), tagParamHits.single().matchedTags)
        assertEquals(4, tagParamHits.single().score)

        val hashTokenHits = engine.search("#work")
        assertEquals(listOf(work.id), hashTokenHits.map { it.note.id })
        assertEquals(listOf("work"), hashTokenHits.single().matchedTags)

        val combined = engine.search("sprint #work")
        assertEquals(listOf(work.id), combined.map { it.note.id })
        assertTrue(combined.single().matchedInTitle)
        assertTrue(combined.single().matchedTags.contains("work"))

        val noMatch = engine.search("sprint", tags = listOf("personal"))
        assertTrue(noMatch.isEmpty())

        val personalHits = engine.search("cooking #personal")
        assertEquals(listOf(personal.id), personalHits.map { it.note.id })
    }

    @Test
    fun search_textTokensCanMatchTagsAndEmptyQueryWithTagReturnsTagged() {
        val engine = engine()
        val note = engine.createNote(title = "Notes", markdown = "plain body", tags = listOf("garden"))
        val hits = engine.search("garden")
        assertEquals(listOf(note.id), hits.map { it.note.id })
        assertFalse(hits.single().matchedInTitle)
        assertFalse(hits.single().matchedInBody)
        assertEquals(listOf("garden"), hits.single().matchedTags)
        assertEquals(6, hits.single().score)

        val byTag = engine.search(tags = listOf("garden"))
        assertEquals(listOf(note.id), byTag.map { it.note.id })
        assertFalse(byTag.single().matchedInTitle)
        assertFalse(byTag.single().matchedInBody)
    }

    @Test
    fun search_pinnedOnlyAndNotesWithTagHelpers() {
        val engine = engine()
        val pinned = engine.createNote(title = "Alpha pinned", tags = listOf("work"), pinned = true)
        val open = engine.createNote(title = "Alpha open", tags = listOf("work"))

        val pinnedHits = engine.search("alpha", pinnedOnly = true)
        assertEquals(listOf(pinned.id), pinnedHits.map { it.note.id })
        assertEquals(setOf(pinned.id, open.id), engine.search("alpha").map { it.note.id }.toSet())

        assertEquals(setOf(pinned.id, open.id), engine.notesWithTag("#Work").map { it.id }.toSet())
        assertTrue(engine.notesWithTag("   ").isEmpty())
        assertTrue(engine.notesWithTag("missing").isEmpty())
    }

    @Test
    fun search_multiTokenScoringSumsMatchesAndPhraseBonus() {
        val engine = engine()
        val phrase = engine.createNote(title = "Alpha Beta", id = "phrase", markdown = "alpha beta together")
        val split = engine.createNote(title = "Alpha", id = "split", markdown = "beta separate")
        val hits = engine.search("alpha beta")
        assertEquals(listOf(phrase.id, split.id), hits.map { it.note.id })
        // phrase: title alpha+beta (20) + body alpha+beta (6) + title phrase (15) + body phrase (5)
        assertEquals(46, hits[0].score)
        // split: title alpha (10) + body beta (3)
        assertEquals(13, hits[1].score)
    }

    // ── Engine: JSON vault export / import ──────────────────────────────────

    @Test
    fun exportVaultJson_emitsEnvelopeWithSchemaAndTimestamps() {
        val engine = engine()
        val card = engine.createNote(title = "Alpha", markdown = "# Alpha", tags = listOf("Work"), pinned = true, id = "alpha")
        val pretty = engine.exportVaultJson()
        val compact = engine.exportVaultJson(prettyPrint = false)

        assertTrue(pretty.contains("\"schemaVersion\""))
        assertTrue(pretty.contains("\"exportedAtMs\": $now"))
        assertTrue(pretty.contains("\"alpha\""))
        assertTrue(pretty.contains("\n"))
        assertFalse(compact.contains("\n"))
        assertTrue(compact.contains("\"schemaVersion\":1"))
        assertTrue(compact.contains("\"exportedAtMs\":$now"))
        assertTrue(compact.contains("\"markdown\":\"# Alpha\""))
        assertEquals(listOf(card), engine.notes)
    }

    @Test
    fun importVaultJson_roundTripRestoresCardsAndRebuildsBacklinks() {
        val source = engine()
        val alpha = source.createNote(
            title = "Alpha",
            id = "alpha",
            markdown = "# Alpha\nSee [[Beta]] and [[Missing]]",
            tags = listOf("Work", "#Urgent"),
            pinned = true,
        )
        now += 1000
        val beta = source.createNote(
            title = "Beta",
            id = "beta",
            markdown = "- [ ] task\n[[alpha]]",
            tags = listOf("#Ideas"),
        )

        val json = source.exportVaultJson()
        val restored = engine()
        val result = restored.importVaultJson(json, replaceExisting = true)
        assertTrue(result is NotesVaultImportResult.Success)
        val success = result as NotesVaultImportResult.Success
        assertEquals(2, success.importedCount)
        assertEquals(2, success.totalNotes)
        assertEquals(0, success.skippedCount)
        assertTrue(success.replacedExisting)

        val restoredAlpha = restored.note(alpha.id)!!
        val restoredBeta = restored.note(beta.id)!!
        assertEquals(alpha.title, restoredAlpha.title)
        assertEquals(alpha.markdown, restoredAlpha.markdown)
        assertEquals(listOf("work", "urgent"), restoredAlpha.tags)
        assertTrue(restoredAlpha.pinned)
        assertEquals(alpha.updatedAtMs, restoredAlpha.updatedAtMs)
        // Missing link is dropped; Beta link is resolved bidirectionally.
        assertEquals(listOf("beta"), restoredAlpha.linkedNoteIds)
        assertEquals(listOf("alpha"), restoredBeta.linkedNoteIds)
        assertEquals(beta.markdown, restoredBeta.markdown)
        assertEquals(listOf("ideas"), restoredBeta.tags)
        assertEquals(listOf("beta"), restored.backlinksFor(alpha.id).map { it.id })
        assertEquals(listOf("alpha"), restored.backlinksFor(beta.id).map { it.id })
        assertEquals(listOf("alpha", "beta"), restored.notes.map { it.id })
        assertEquals(listOf(alpha.id, beta.id).sorted(), listOf(restoredAlpha.id, restoredBeta.id).sorted())
    }

    @Test
    fun importVaultJson_mergeUpsertsByIdAndKeepsExisting() {
        val target = engine()
        val stay = target.createNote(title = "Stay", id = "stay", markdown = "untouched")
        target.createNote(title = "Old", id = "shared", markdown = "old body")

        val source = engine()
        now += 1000
        val updatedShared = source.createNote(title = "Updated", id = "shared", markdown = "new body")
        val added = source.createNote(title = "Added", id = "fresh", markdown = "fresh body")
        val json = source.exportVaultJson()

        val result = target.importVaultJson(json, replaceExisting = false)
        assertTrue(result is NotesVaultImportResult.Success)
        val success = result as NotesVaultImportResult.Success
        assertEquals(2, success.importedCount)
        assertEquals(3, success.totalNotes)
        assertFalse(success.replacedExisting)

        assertEquals("untouched", target.note(stay.id)!!.markdown)
        assertEquals("Updated", target.note("shared")!!.title)
        assertEquals("new body", target.note("shared")!!.markdown)
        assertEquals(updatedShared.updatedAtMs, target.note("shared")!!.updatedAtMs)
        assertEquals("fresh body", target.note(added.id)!!.markdown)
    }

    @Test
    fun importVaultJson_replaceExistingDropsNotesNotInBackup() {
        val target = engine()
        target.createNote(title = "Stay", id = "stay")
        val source = engine()
        source.createNote(title = "Only", id = "only")
        val json = source.exportVaultJson()

        val result = target.importVaultJson(json, replaceExisting = true) as NotesVaultImportResult.Success
        assertEquals(1, result.importedCount)
        assertEquals(1, result.totalNotes)
        assertNull(target.note("stay"))
        assertNotNull(target.note("only"))
    }

    @Test
    fun importVaultJson_acceptsBareCardArray() {
        val raw = """[
            {"id":"arr-1","title":"From Array","markdown":"Hello [[arr-2]]","tags":["#X"]},
            {"id":"arr-2","title":"Second","markdown":""}
        ]""".trimIndent()
        val engine = engine()
        val result = engine.importVaultJson(raw) as NotesVaultImportResult.Success
        assertEquals(2, result.importedCount)
        assertEquals(listOf("x"), engine.note("arr-1")!!.tags)
        assertEquals(listOf("arr-2"), engine.note("arr-1")!!.linkedNoteIds)
        assertEquals(listOf("arr-1"), engine.backlinkIdsFor("arr-2"))
        assertEquals(0L, engine.note("arr-1")!!.updatedAtMs)
        assertFalse(engine.note("arr-1")!!.pinned)
    }

    @Test
    fun importVaultJson_skipsBlankIdsDedupesAndSanitizesNotes() {
        val raw = """
            {
              "schemaVersion": 1,
              "exportedAtMs": 5,
              "notes": [
                {"id": "  ", "title": "No Id"},
                {"id": "dup", "title": "First", "markdown": "a", "tags": ["#One"]},
                {"id": "dup", "title": "Second", "markdown": "b\r\n- [x] done", "tags": ["TWO", "two"]},
                {"id": "fresh", "title": "   ", "markdown": "# Derived Title\nHi"}
              ]
            }
        """.trimIndent()
        val engine = engine()
        val result = engine.importVaultJson(raw) as NotesVaultImportResult.Success
        assertEquals(2, result.importedCount)
        assertEquals(2, result.totalNotes)
        assertEquals(2, result.skippedCount)

        val dup = engine.note("dup")!!
        assertEquals("Second", dup.title)
        assertEquals("b\n- [x] done", dup.markdown)
        assertEquals(listOf("two"), dup.tags)

        val fresh = engine.note("fresh")!!
        assertEquals("Derived Title", fresh.title)
        assertEquals("# Derived Title\nHi", fresh.markdown)
        assertNull(engine.note(""))
    }

    @Test
    fun importVaultJson_ignoresUnknownJsonFieldsAndRecomputesStaleLinkedIds() {
        val raw = """
            {
              "schemaVersion": 1,
              "extraEnvelopeField": true,
              "notes": [
                {
                  "id": "a",
                  "title": "A",
                  "markdown": "[[B]]",
                  "linkedNoteIds": ["stale-id"],
                  "extraCardField": 42
                },
                {"id": "b", "title": "B"}
              ]
            }
        """.trimIndent()
        val engine = engine()
        val result = engine.importVaultJson(raw) as NotesVaultImportResult.Success
        assertEquals(2, result.importedCount)
        assertEquals(listOf("b"), engine.note("a")!!.linkedNoteIds)
        assertEquals(listOf("a"), engine.backlinksFor("b").map { it.id })
    }

    @Test
    fun importVaultJson_rejectsBlankMalformedAndUnsupportedPayloads() {
        val engine = engine()
        val existing = engine.createNote(title = "Existing", id = "keep")

        fun assertFailure(json: String, messagePart: String? = null): NotesVaultImportResult.Failure {
            val result = engine.importVaultJson(json)
            assertTrue("expected Failure for: $json", result is NotesVaultImportResult.Failure)
            val failure = result as NotesVaultImportResult.Failure
            if (messagePart != null) assertTrue(failure.error.contains(messagePart))
            return failure
        }

        assertFailure("   ", "empty")
        assertFailure("{not json", "Malformed")
        assertFailure("{\"foo\":1}", "Malformed")
        assertFailure("\"just a string\"", "Malformed")
        assertFailure("[{\"title\":\"missing id\"}]", "Malformed")
        assertFailure("{\"schemaVersion\":2,\"notes\":[]}", "schema")
        assertFailure("{\"schemaVersion\":99,\"notes\":[{\"id\":\"x\",\"title\":\"X\"}]}", "99")

        // Failed imports never mutate the vault.
        assertEquals(listOf(existing), engine.notes)
        assertNull(engine.note("x"))
    }

    @Test
    fun importVaultJson_acceptsMissingOptionalFieldsWithDefaults() {
        val raw = """{"notes":[{"id":"min","title":"Minimal"}]}"""
        val engine = engine()
        val result = engine.importVaultJson(raw) as NotesVaultImportResult.Success
        assertEquals(1, result.importedCount)
        val card = engine.note("min")!!
        assertEquals("Minimal", card.title)
        assertEquals("", card.markdown)
        assertTrue(card.tags.isEmpty())
        assertFalse(card.pinned)
        assertEquals(0L, card.updatedAtMs)
        assertTrue(card.linkedNoteIds.isEmpty())
    }

    @Test
    fun importVaultJson_emptyVaultBackupSucceeds() {
        val source = engine()
        val json = source.exportVaultJson()
        val target = engine()
        target.createNote(title = "Existing", id = "keep")
        val result = target.importVaultJson(json, replaceExisting = false) as NotesVaultImportResult.Success
        assertEquals(0, result.importedCount)
        assertEquals(1, result.totalNotes)
        assertNotNull(target.note("keep"))
    }
}
