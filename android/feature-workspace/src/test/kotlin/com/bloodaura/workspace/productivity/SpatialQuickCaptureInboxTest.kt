package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class SpatialQuickCaptureInboxTest {

    private var now = 1_768_473_000_000L
    private var nextId = 0

    private fun inbox(): SpatialQuickCaptureInbox {
        nextId = 0
        return SpatialQuickCaptureInbox(
            clock = { now },
            idGenerator = {
                nextId += 1
                "cap-$nextId"
            },
        )
    }

    private fun utcMs(iso: String): Long = Instant.parse(iso).toEpochMilli()

    // ── Auto-parser: notes, tags & titles ────────────────────────────────

    @Test
    fun plainText_capturesAsNote() {
        val inbox = inbox()
        val item = inbox.captureQuickText("Pick up dry cleaning")!!
        assertEquals(CaptureKind.NOTE, item.kind)
        assertEquals("Pick up dry cleaning", item.title)
        assertEquals("Pick up dry cleaning", item.body)
        assertTrue(item.tags.isEmpty())
        assertFalse(item.completed)
        assertFalse(item.archived)
        assertFalse(item.pinned)
        assertEquals(now, item.createdAtMs)
        assertEquals(1, inbox.state.value.items.size)
    }

    @Test
    fun hashtags_areExtractedNormalizedAndDeduped() {
        val item = inbox().captureQuickText("Plan sprint #Work #ideas #Work #Design/Ideas")!!
        assertEquals("Plan sprint", item.title)
        assertEquals(listOf("work", "ideas", "design/ideas"), item.tags)
        assertEquals("Plan sprint #Work #ideas #Work #Design/Ideas", item.body)
    }

    @Test
    fun hashtagOnlyRaw_fallsBackToUntitledNote() {
        val item = inbox().captureQuickText("#someday")!!
        assertEquals(CaptureKind.NOTE, item.kind)
        assertEquals("Untitled note", item.title)
        assertEquals(listOf("someday"), item.tags)
    }

    @Test
    fun headingHash_isNotTreatedAsTag() {
        val item = inbox().captureQuickText("# Project Phoenix\nShip the inbox")!!
        assertEquals("Project Phoenix", item.title)
        assertTrue(item.tags.isEmpty())
    }

    @Test
    fun hashtagsInsideCodeFence_areIgnored() {
        val raw = "```cpp\n#include <stdio.h>\n// #notatag\n```\n#notes"
        val item = inbox().captureQuickText(raw)!!
        assertEquals(CaptureKind.CODE_SNIPPET, item.kind)
        assertEquals(listOf("notes"), item.tags)
    }

    @Test
    fun cSharpText_isNotMistakenForHashtag() {
        val item = inbox().captureQuickText("Learn C# generics")!!
        assertEquals(CaptureKind.NOTE, item.kind)
        assertTrue(item.tags.isEmpty())
        assertEquals("Learn C# generics", item.title)
    }

    @Test
    fun title_isDerivedFromFirstNonEmptyLineAndMarkersAreStripped() {
        val item = inbox().captureQuickText("\n\n- Patched capture HUD\nSecond line #hud")!!
        assertEquals("Patched capture HUD", item.title)
        assertEquals(listOf("hud"), item.tags)
        assertTrue(item.body.startsWith("- Patched capture HUD"))
    }

    @Test
    fun title_isTruncatedToMaxChars() {
        val raw = "a".repeat(140) + " #long"
        val item = inbox().captureQuickText(raw)!!
        assertEquals(SpatialQuickCaptureInbox.TITLE_MAX_CHARS, item.title.length)
        assertTrue(item.title.endsWith("..."))
        assertTrue(item.title.startsWith("a".repeat(20)))
    }

    // ── Auto-parser: URLs, tasks & code ────────────────────────────────────

    @Test
    fun httpsUrl_isClassifiedAsLink_withHostTitle() {
        val item = inbox().captureQuickText("https://www.github.com/openai/codex")!!
        assertEquals(CaptureKind.LINK, item.kind)
        assertEquals("github.com", item.title)
    }

    @Test
    fun wwwUrlWithoutScheme_isClassifiedAsLink() {
        val item = inbox().captureQuickText("www.example.com/docs")!!
        assertEquals(CaptureKind.LINK, item.kind)
        assertEquals("example.com", item.title)
        assertEquals("www.example.com/docs", item.body)
    }

    @Test
    fun urlWithCaption_usesCleanCaptionAsTitle() {
        val item = inbox().captureQuickText("Read this later https://example.com/post.")!!
        assertEquals(CaptureKind.LINK, item.kind)
        assertEquals("Read this later", item.title)
    }

    @Test
    fun parenthesisedUrl_trimsTrailingPunctuation() {
        val item = inbox().captureQuickText("(https://en.wikipedia.org/wiki/Kotlin_(programming_language))")!!
        assertEquals(CaptureKind.LINK, item.kind)
        assertEquals("en.wikipedia.org", item.title)
    }

    @Test
    fun todoPrefix_isClassifiedAsTask() {
        val item = inbox().captureQuickText("todo: send invoice #finance")!!
        assertEquals(CaptureKind.TASK, item.kind)
        assertEquals("send invoice", item.title)
        assertEquals(listOf("finance"), item.tags)
        assertFalse(item.completed)
    }

    @Test
    fun checkboxMarker_isClassifiedAsTask() {
        val item = inbox().captureQuickText("- [ ] Call mom #family")!!
        assertEquals(CaptureKind.TASK, item.kind)
        assertEquals("Call mom", item.title)
        assertFalse(item.completed)
    }

    @Test
    fun checkedCheckbox_marksTaskCompleted() {
        val item = inbox().captureQuickText("- [x] File taxes #finance")!!
        assertEquals(CaptureKind.TASK, item.kind)
        assertEquals("File taxes", item.title)
        assertTrue(item.completed)
    }

    @Test
    fun remindMeTo_isClassifiedAsTask() {
        val item = inbox().captureQuickText("Remind me to book the dentist #health")!!
        assertEquals(CaptureKind.TASK, item.kind)
        assertEquals("book the dentist", item.title)
        assertFalse(item.completed)
    }

    @Test
    fun todoOnly_fallsBackToUntitledTask() {
        val item = inbox().captureQuickText("todo:")!!
        assertEquals(CaptureKind.TASK, item.kind)
        assertEquals("Untitled task", item.title)
    }

    @Test
    fun taskWithUrl_staysTask() {
        val item = inbox().captureQuickText("todo: read https://example.com/post")!!
        assertEquals(CaptureKind.TASK, item.kind)
    }

    @Test
    fun fencedCode_isClassifiedAsCodeSnippet() {
        val raw = "```kotlin\nfun main() {\n    println(\"hi\")\n}\n```"
        val item = inbox().captureQuickText(raw)!!
        assertEquals(CaptureKind.CODE_SNIPPET, item.kind)
        assertEquals("fun main() {", item.title)
        assertEquals(raw, item.body)
    }

    @Test
    fun emptyFenceWithLanguage_fallsBackToLanguageSnippetTitle() {
        val item = inbox().captureQuickText("```python\n```")!!
        assertEquals(CaptureKind.CODE_SNIPPET, item.kind)
        assertEquals("python snippet", item.title)
    }

    @Test
    fun inlineBackticks_areClassifiedAsCodeSnippet() {
        val item = inbox().captureQuickText("Use `Flow` to collect state")!!
        assertEquals(CaptureKind.CODE_SNIPPET, item.kind)
        assertEquals("Use `Flow` to collect state", item.title)
    }

    @Test
    fun codeBeatsTaskMarkerInsideFence() {
        val item = inbox().captureQuickText("```\n// todo: fix later\n```")!!
        assertEquals(CaptureKind.CODE_SNIPPET, item.kind)
        assertFalse(item.completed)
    }

    @Test
    fun singleUnpairedBacktick_staysNote() {
        val item = inbox().captureQuickText("it's fine ` here")!!
        assertEquals(CaptureKind.NOTE, item.kind)
    }

    @Test
    fun blankRaw_returnsNullWithoutTouchingState() {
        val inbox = inbox()
        assertNull(inbox.captureQuickText(""))
        assertNull(inbox.captureQuickText("   \n\t  "))
        assertTrue(inbox.state.value.items.isEmpty())
    }

    @Test
    fun explicitTitleAndOverride_areApplied() {
        val inbox = inbox()
        val titled = inbox.captureQuickText("Buy milk #errand", title = "Shopping run")!!
        assertEquals("Shopping run", titled.title)
        assertEquals(listOf("errand"), titled.tags)

        val overridden = inbox.captureQuickText("remember this thought", kindOverride = CaptureKind.VOICE_MEMO)!!
        assertEquals(CaptureKind.VOICE_MEMO, overridden.kind)
        assertEquals("remember this thought", overridden.title)
    }

    @Test
    fun sourceAppAndRoom_areTrimmedAndBlankBecomesNull() {
        val inbox = inbox()
        val item = inbox.captureQuickText(
            "note",
            sourceApp = "  Obsidian Mobile  ",
            spatialRoomId = "  ",
        )!!
        assertEquals("Obsidian Mobile", item.sourceApp)
        assertNull(item.spatialRoomId)
    }

    @Test
    fun parseQuickText_isPurePreview() {
        val inbox = inbox()
        val parsed = inbox.parseQuickText("todo: ship #release")
        assertNotNull(parsed)
        assertEquals(CaptureKind.TASK, parsed!!.kind)
        assertEquals("ship", parsed.title)
        assertEquals(listOf("release"), parsed.tags)
        assertTrue(inbox.state.value.items.isEmpty())
        assertNull(inbox.parseQuickText("   "))
        assertEquals(CaptureKind.LINK, SpatialQuickCaptureInbox.detectKind("https://example.com"))
        assertNull(SpatialQuickCaptureInbox.detectKind(""))
    }

    // ── Capture helpers & ids ──────────────────────────────────────────────

    @Test
    fun captureVoiceMemo_setsVoiceKindAndExtractsTags() {
        val inbox = inbox()
        val item = inbox.captureVoiceMemo(
            transcript = "Remember the milk #errand",
            spatialRoomId = "kitchen",
            nowMillis = 1234L,
        )!!
        assertEquals(CaptureKind.VOICE_MEMO, item.kind)
        assertEquals("Remember the milk", item.title)
        assertEquals(listOf("errand"), item.tags)
        assertEquals("Voice", item.sourceApp)
        assertEquals("kitchen", item.spatialRoomId)
        assertEquals(1234L, item.createdAtMs)
        assertNull(inbox.captureVoiceMemo("  "))
        assertEquals(1, inbox.state.value.items.size)
    }

    @Test
    fun directCapture_normalizesFieldsAndRejectsBlankTitle() {
        val inbox = inbox()
        assertNull(inbox.capture(CaptureKind.NOTE, "   ", "body"))
        val item = inbox.capture(
            kind = CaptureKind.NOTE,
            title = "  Scratch  ",
            body = "  line one  ",
            tags = listOf("#Work", "work", "  ", "Ideas"),
            nowMillis = 55L,
        )!!
        assertEquals("Scratch", item.title)
        assertEquals("line one", item.body)
        assertEquals(listOf("work", "ideas"), item.tags)
        assertEquals(55L, item.createdAtMs)
    }

    @Test
    fun newCapturesArePrependedNewestFirst() {
        val inbox = inbox()
        inbox.captureQuickText("first", nowMillis = 10L)
        inbox.captureQuickText("second", nowMillis = 20L)
        assertEquals(listOf("second", "first"), inbox.state.value.items.map { it.title })
    }

    @Test
    fun duplicateGeneratedIds_areDisambiguated() {
        val inbox = SpatialQuickCaptureInbox(
            clock = { 10L },
            idGenerator = { "same" },
        )
        val first = inbox.captureQuickText("one")!!
        val second = inbox.captureQuickText("two")!!
        val third = inbox.captureQuickText("three")!!
        assertEquals("same", first.id)
        assertEquals("same-2", second.id)
        assertEquals("same-3", third.id)
        assertEquals(3, inbox.state.value.items.map { it.id }.distinct().size)
    }

    @Test
    fun itemById_findsItemsAndReturnsNullWhenMissing() {
        val inbox = inbox()
        val item = inbox.captureQuickText("find me")!!
        assertEquals(item, inbox.itemById(item.id))
        assertNull(inbox.itemById("nope"))
    }

    // ── Triage actions ─────────────────────────────────────────────────────

    @Test
    fun completeAndReopenTask_toggleCompleted() {
        val inbox = inbox()
        val task = inbox.captureQuickText("todo: ship release")!!
        assertTrue(inbox.completeTask(task.id))
        assertTrue(inbox.itemById(task.id)!!.completed)
        assertTrue(inbox.reopenTask(task.id))
        assertFalse(inbox.itemById(task.id)!!.completed)
    }

    @Test
    fun completeTask_rejectsNotesAndMissingIds() {
        val inbox = inbox()
        val note = inbox.captureQuickText("just a note")!!
        assertFalse(inbox.completeTask(note.id))
        assertFalse(inbox.itemById(note.id)!!.completed)
        assertFalse(inbox.completeTask("missing"))
        assertFalse(inbox.reopenTask(note.id))
        assertFalse(inbox.reopenTask("missing"))
    }

    @Test
    fun pinAndUnpin_updatePinnedFlag() {
        val inbox = inbox()
        val item = inbox.captureQuickText("pin me")!!
        assertTrue(inbox.pin(item.id))
        assertTrue(inbox.itemById(item.id)!!.pinned)
        assertTrue(inbox.unpin(item.id))
        assertFalse(inbox.itemById(item.id)!!.pinned)
        assertFalse(inbox.pin("missing"))
        assertFalse(inbox.unpin("missing"))
    }

    @Test
    fun archiveAndUnarchive_updateArchivedFlag() {
        val inbox = inbox()
        val item = inbox.captureQuickText("archive me")!!
        assertTrue(inbox.archive(item.id))
        assertTrue(inbox.itemById(item.id)!!.archived)
        assertTrue(inbox.unarchive(item.id))
        assertFalse(inbox.itemById(item.id)!!.archived)
        assertFalse(inbox.archive("missing"))
        assertFalse(inbox.unarchive("missing"))
    }

    @Test
    fun convertNoteToTask_onlyConvertsNotes() {
        val inbox = inbox()
        val note = inbox.captureQuickText("follow up with Alex")!!
        val converted = inbox.convertNoteToTask(note.id)
        assertNotNull(converted)
        assertEquals(CaptureKind.TASK, converted!!.kind)
        assertFalse(converted.completed)
        assertEquals(CaptureKind.TASK, inbox.itemById(note.id)!!.kind)

        val link = inbox.captureQuickText("https://example.com")!!
        assertNull(inbox.convertNoteToTask(link.id))
        assertEquals(CaptureKind.LINK, inbox.itemById(link.id)!!.kind)
        assertNull(inbox.convertNoteToTask("missing"))
    }

    @Test
    fun addTag_normalizesDedupesAndRejectsBlanks() {
        val inbox = inbox()
        val item = inbox.captureQuickText("note")!!
        assertTrue(inbox.addTag(item.id, "#Urgent"))
        assertFalse(inbox.addTag(item.id, "urgent"))
        assertFalse(inbox.addTag(item.id, "  #  "))
        assertTrue(inbox.addTag(item.id, "Deep Work"))
        assertEquals(listOf("urgent", "deep-work"), inbox.itemById(item.id)!!.tags)
        assertFalse(inbox.addTag("missing", "tag"))
    }

    @Test
    fun removeTag_isCaseInsensitiveAndReportsAbsence() {
        val inbox = inbox()
        val item = inbox.captureQuickText("note #Work #ideas")!!
        assertTrue(inbox.removeTag(item.id, "#WORK"))
        assertEquals(listOf("ideas"), inbox.itemById(item.id)!!.tags)
        assertFalse(inbox.removeTag(item.id, "work"))
        assertFalse(inbox.removeTag(item.id, "#"))
        assertFalse(inbox.removeTag("missing", "ideas"))
    }

    @Test
    fun bulkArchiveCompletedTasks_archivesOnlyOpenCompletedTasks() {
        val inbox = inbox()
        val completed = inbox.captureQuickText("[x] Done #work")!!
        val open = inbox.captureQuickText("[ ] Still open #work")!!
        val archivedCompleted = inbox.captureQuickText("[x] Already archived")!!
        inbox.archive(archivedCompleted.id)

        assertEquals(1, inbox.bulkArchiveCompletedTasks())
        assertTrue(inbox.itemById(completed.id)!!.archived)
        assertFalse(inbox.itemById(open.id)!!.archived)
        assertTrue(inbox.itemById(archivedCompleted.id)!!.archived)
        assertEquals(0, inbox.bulkArchiveCompletedTasks())
        assertEquals(1, inbox.state.value.openTaskCount)
        assertEquals(0, inbox.state.value.completedTaskCount)
        assertEquals(1, inbox.state.value.activeCount)
        assertEquals(2, inbox.state.value.archivedCount)
    }

    @Test
    fun deleteItem_andClear_removeCaptures() {
        val inbox = inbox()
        val first = inbox.captureQuickText("one")!!
        inbox.captureQuickText("two")
        assertTrue(inbox.deleteItem(first.id))
        assertFalse(inbox.deleteItem(first.id))
        assertEquals(1, inbox.state.value.items.size)
        inbox.clear()
        assertTrue(inbox.state.value.items.isEmpty())
    }

    // ── Search ─────────────────────────────────────────────────────────────

    private fun seededInbox(): SpatialQuickCaptureInbox {
        val inbox = inbox()
        inbox.captureQuickText(
            "Alpha project notes #physics",
            sourceApp = "Obsidian Mobile",
            spatialRoomId = "office_room",
            nowMillis = 1_000L,
        )
        inbox.captureQuickText("todo: Write report #work", sourceApp = "Slack", nowMillis = 2_000L)
        inbox.captureQuickText("Kotlin docs https://kotlinlang.org/docs #dev", nowMillis = 3_000L)
        return inbox
    }

    @Test
    fun search_matchesTitleBodyTagsSourceAndRoom() {
        val inbox = seededInbox()
        assertEquals(listOf("Alpha project notes"), inbox.search("alpha").map { it.title })
        assertEquals(listOf("Alpha project notes"), inbox.search("physics").map { it.title })
        assertEquals(listOf("Alpha project notes"), inbox.search("obsidian").map { it.title })
        assertEquals(listOf("Alpha project notes"), inbox.search("office_room").map { it.title })
        assertEquals(listOf("Write report"), inbox.search("report").map { it.title })
        assertTrue(inbox.search("zzzz").isEmpty())
    }

    @Test
    fun search_requiresAllQueryTokens() {
        val inbox = seededInbox()
        assertEquals(1, inbox.search("alpha notes").size)
        assertEquals(0, inbox.search("alpha missing").size)
        assertEquals(1, inbox.search("work write").size)
    }

    @Test
    fun search_filtersByKindAndTag() {
        val inbox = seededInbox()
        assertEquals(listOf("Write report"), inbox.search(kind = CaptureKind.TASK).map { it.title })
        assertEquals(listOf("Kotlin docs"), inbox.search(kind = CaptureKind.LINK).map { it.title })
        assertEquals(listOf("Write report"), inbox.search(tag = "work").map { it.title })
        assertEquals(listOf("Alpha project notes"), inbox.search(tag = "#PHYSICS").map { it.title })
        assertTrue(inbox.search(tag = "nope").isEmpty())
        assertTrue(inbox.search("#work", kind = CaptureKind.NOTE).isEmpty())
    }

    @Test
    fun search_ordersPinnedFirstThenNewest() {
        val inbox = seededInbox()
        assertEquals(
            listOf("Kotlin docs", "Write report", "Alpha project notes"),
            inbox.search().map { it.title },
        )
        val alpha = inbox.state.value.items.first { it.title == "Alpha project notes" }
        inbox.pin(alpha.id)
        assertEquals(
            listOf("Alpha project notes", "Kotlin docs", "Write report"),
            inbox.search().map { it.title },
        )
    }

    @Test
    fun search_hidesArchivedByDefault() {
        val inbox = seededInbox()
        val alpha = inbox.state.value.items.first { it.title == "Alpha project notes" }
        inbox.archive(alpha.id)
        assertEquals(0, inbox.search("alpha").size)
        assertEquals(1, inbox.search("alpha", includeArchived = true).size)
        assertEquals(2, inbox.search().size)
        assertEquals(3, inbox.search(includeArchived = true).size)
    }

    // ── Obsidian / Markdown export ─────────────────────────────────────────

    @Test
    fun exportObsidianMarkdown_rendersFrontmatterAndBody() {
        val inbox = inbox()
        val item = inbox.capture(
            kind = CaptureKind.NOTE,
            title = "Sprint Plan",
            body = "Line one\nLine two",
            tags = listOf("#Work", "Ideas"),
            sourceApp = "Obsidian Mobile",
            spatialRoomId = "office",
            nowMillis = utcMs("2026-01-15T10:30:00Z"),
        )!!
        val expected = """
            ---
            tags:
              - work
              - ideas
            created: 2026-01-15T10:30:00Z
            source: "Obsidian Mobile"
            room: office
            ---

            # Sprint Plan

            Line one
            Line two
        """.trimIndent() + "\n"
        assertEquals(expected, inbox.exportObsidianMarkdown(item))
    }

    @Test
    fun exportObsidianMarkdown_usesDefaultsAndCompactEmptyTags() {
        val inbox = inbox()
        val item = inbox.capture(CaptureKind.NOTE, "Scratch", "plain body", nowMillis = 0L)!!
        val md = inbox.exportObsidianMarkdown(item)
        assertTrue(md.contains("tags: []\n"))
        assertTrue(md.contains("created: 1970-01-01T00:00:00Z\n"))
        assertTrue(md.contains("source: quick_capture\n"))
        assertTrue(md.contains("room: unassigned\n"))
        assertTrue(md.endsWith("# Scratch\n\nplain body\n"))
    }

    @Test
    fun exportObsidianMarkdown_omitsBodyWhenBlank() {
        val inbox = inbox()
        val item = inbox.capture(CaptureKind.NOTE, "Empty", "   ", nowMillis = 1L)!!
        val md = inbox.exportObsidianMarkdown(item)
        assertTrue(md.endsWith("---\n\n# Empty\n"))
    }

    @Test
    fun exportObsidianMarkdownById_resolvesOrReturnsNull() {
        val inbox = inbox()
        val item = inbox.captureQuickText("Export me #obsidian")!!
        assertEquals(inbox.exportObsidianMarkdown(item), inbox.exportObsidianMarkdown(item.id))
        assertNull(inbox.exportObsidianMarkdown("missing"))
    }

    // ── Daily Note digest ──────────────────────────────────────────────────

    @Test
    fun exportDailyDigest_groupsKindsInCanonicalOrder() {
        val inbox = inbox()
        val base = utcMs("2026-01-15T09:00:00Z")
        inbox.capture(CaptureKind.TASK, "Pay rent", "", tags = listOf("home"), nowMillis = base)
        inbox.capture(CaptureKind.TASK, "File taxes", "", nowMillis = base + 1_000)
        inbox.completeTask(inbox.state.value.items.first { it.title == "File taxes" }.id)
        inbox.capture(CaptureKind.NOTE, "Meeting notes", "Discussed roadmap", nowMillis = base + 2_000)
        inbox.capture(CaptureKind.LINK, "github.com", "https://github.com/openai", nowMillis = base + 3_000)
        inbox.capture(CaptureKind.VOICE_MEMO, "Standup recap", "Shipped the capture HUD", nowMillis = base + 4_000)
        inbox.capture(CaptureKind.CODE_SNIPPET, "Snippet", "val x = 1", nowMillis = base + 5_000)

        val digest = inbox.exportDailyDigest("2026-01-15")
        assertTrue(digest.startsWith("---\ntags:\n  - daily-note\ncreated: 2026-01-15\n"))
        assertTrue(digest.contains("room: all\n---\n\n# Daily Note \u2014 2026-01-15\n"))
        assertTrue(digest.contains("## Tasks\n- [ ] Pay rent\n- [x] File taxes\n"))
        assertTrue(digest.contains("## Notes\n- **Meeting notes** \u2014 Discussed roadmap\n"))
        assertTrue(digest.contains("## Links\n- **github.com** \u2014 https://github.com/openai\n"))
        assertTrue(digest.contains("## Voice Memos\n- **Standup recap** \u2014 Shipped the capture HUD\n"))
        assertTrue(digest.contains("## Code Snippets\n- **Snippet** \u2014 val x = 1\n"))

        val tasksIndex = digest.indexOf("## Tasks")
        val notesIndex = digest.indexOf("## Notes")
        val linksIndex = digest.indexOf("## Links")
        val voiceIndex = digest.indexOf("## Voice Memos")
        val codeIndex = digest.indexOf("## Code Snippets")
        assertTrue(tasksIndex < notesIndex && notesIndex < linksIndex && linksIndex < voiceIndex && voiceIndex < codeIndex)
        assertTrue(digest.endsWith("\n"))
    }

    @Test
    fun exportDailyDigest_skipsRedundantSnippetAndExcludesArchivedAndOtherDays() {
        val inbox = inbox()
        val day = utcMs("2026-01-16T12:00:00Z")
        inbox.capture(CaptureKind.NOTE, "Same title", "Same title", nowMillis = day)
        val archived = inbox.capture(CaptureKind.NOTE, "Hidden note", "secret", nowMillis = day + 1_000)!!
        inbox.archive(archived.id)
        inbox.capture(CaptureKind.NOTE, "Yesterday", "old", nowMillis = utcMs("2026-01-15T23:59:59Z"))
        inbox.capture(CaptureKind.NOTE, "Tomorrow", "new", nowMillis = utcMs("2026-01-17T00:00:00Z"))

        val digest = inbox.exportDailyDigest("2026-01-16")
        assertTrue(digest.contains("## Notes\n- Same title\n"))
        assertFalse(digest.contains("Same title**"))
        assertFalse(digest.contains("Hidden note"))
        assertFalse(digest.contains("Yesterday"))
        assertFalse(digest.contains("Tomorrow"))
        assertFalse(digest.contains("## Tasks"))
    }

    @Test
    fun exportDailyDigest_emptyDayRendersPlaceholder() {
        val digest = inbox().exportDailyDigest("2026-01-20")
        assertTrue(digest.contains("# Daily Note \u2014 2026-01-20\n\n_No captures on this day._\n"))
    }

    @Test
    fun exportDailyDigest_acceptsLocalDateAndIsoInstants() {
        val inbox = inbox()
        inbox.capture(CaptureKind.NOTE, "Late UTC", "body", nowMillis = utcMs("2026-01-15T23:30:00Z"))
        val byInstant = inbox.exportDailyDigest("2026-01-15T23:30:00Z")
        val byOffset = inbox.exportDailyDigest("2026-01-16T01:30:00+02:00")
        val byLocalDate = inbox.exportDailyDigest(LocalDate.of(2026, 1, 15))
        assertEquals(byInstant, byLocalDate)
        assertEquals(byInstant, byOffset)
        assertTrue(byInstant.contains("Late UTC"))
    }

    @Test
    fun exportDailyDigest_invalidDateThrows() {
        val inbox = inbox()
        for (bad in listOf("2026-13-40", "not-a-date", "   ")) {
            val threw = runCatching { inbox.exportDailyDigest(bad) }.isFailure
            assertTrue("expected failure for '$bad'", threw)
        }
    }

    // ── JSON backup / restore ──────────────────────────────────────────────

    private fun fullInbox(): SpatialQuickCaptureInbox {
        val inbox = inbox()
        val base = utcMs("2026-02-01T08:00:00Z")
        inbox.capture(
            kind = CaptureKind.TASK,
            title = "Ship backup",
            body = "Verify restore",
            tags = listOf("#Work"),
            sourceApp = "Obsidian",
            spatialRoomId = "office",
            nowMillis = base,
        )
        val done = inbox.state.value.items.first()
        inbox.completeTask(done.id)
        inbox.pin(done.id)
        val archived = inbox.captureQuickText("Old note #archive", nowMillis = base + 1_000)!!
        inbox.archive(archived.id)
        inbox.captureVoiceMemo("Voice memo body #voice", nowMillis = base + 2_000)
        inbox.capture(CaptureKind.CODE_SNIPPET, "Snippet", "val x = 1", tags = listOf("kotlin"), nowMillis = base + 3_000)
        return inbox
    }

    @Test
    fun backupRestore_roundTripsAllFieldsAndOrder() {
        val source = fullInbox()
        val backup = source.exportBackupJson()
        assertTrue(backup.contains("\"schemaVersion\": 1"))
        assertTrue(backup.contains("\"items\""))

        val target = inbox()
        val result = target.restoreBackupJson(backup)
        assertTrue(result is CaptureRestoreResult.Success)
        result as CaptureRestoreResult.Success
        assertEquals(4, result.restored)
        assertEquals(4, result.totalItems)
        assertEquals(source.state.value.items, target.state.value.items)
        assertTrue(target.state.value.items.first { it.title == "Ship backup" }.completed)
        assertTrue(target.state.value.items.first { it.title == "Ship backup" }.pinned)
        assertTrue(target.state.value.items.first { it.title == "Old note" }.archived)
    }

    @Test
    fun exportBackupJson_canExcludeArchivedItems() {
        val source = fullInbox()
        val backup = source.exportBackupJson(includeArchived = false)
        assertFalse(backup.contains("Old note"))
        val target = inbox()
        val result = target.restoreBackupJson(backup) as CaptureRestoreResult.Success
        assertEquals(3, result.restored)
        assertTrue(target.state.value.items.none { it.archived })
    }

    @Test
    fun restoreBackupJson_mergeSkipsExistingIds() {
        val source = fullInbox()
        val backup = source.exportBackupJson()
        val target = inbox()
        val existing = target.capture(CaptureKind.NOTE, "Existing cap-1", "local", nowMillis = 5L)!!
        assertEquals("cap-1", existing.id)

        val result = target.restoreBackupJson(backup, merge = true)
        assertTrue(result is CaptureRestoreResult.Success)
        result as CaptureRestoreResult.Success
        assertEquals(3, result.restored)
        assertEquals(4, result.totalItems)
        assertEquals("Existing cap-1", target.itemById("cap-1")!!.title)

        val second = target.restoreBackupJson(backup, merge = true) as CaptureRestoreResult.Success
        assertEquals(0, second.restored)
        assertEquals(4, second.totalItems)
    }

    @Test
    fun restoreBackupJson_acceptsRawArrayAndNormalizesItems() {
        val json = """
            [
              {
                "id": " x1 ",
                "kind": "TASK",
                "title": "  Do   it  ",
                "body": "  body  ",
                "tags": ["#Home", "home", "Deep Work"],
                "sourceApp": "  ",
                "createdAtMs": 123,
                "completed": true
              }
            ]
        """.trimIndent()
        val inbox = inbox()
        val result = inbox.restoreBackupJson(json)
        assertTrue(result is CaptureRestoreResult.Success)
        val item = inbox.itemById("x1")!!
        assertEquals(CaptureKind.TASK, item.kind)
        assertEquals("Do it", item.title)
        assertEquals("body", item.body)
        assertEquals(listOf("home", "deep-work"), item.tags)
        assertNull(item.sourceApp)
        assertEquals(123L, item.createdAtMs)
        assertTrue(item.completed)
        assertEquals(1, (result as CaptureRestoreResult.Success).totalItems)
    }

    @Test
    fun restoreBackupJson_acceptsSingleItemObject() {
        val json = """{"id":"solo","kind":"NOTE","title":"Solo capture","body":"text"}"""
        val inbox = inbox()
        val result = inbox.restoreBackupJson(json)
        assertTrue(result is CaptureRestoreResult.Success)
        assertEquals("Solo capture", inbox.itemById("solo")!!.title)
        assertEquals(1, (result as CaptureRestoreResult.Success).restored)
    }

    @Test
    fun restoreBackupJson_rejectsInvalidAndBlankPayloadsAtomically() {
        val inbox = fullInbox()
        val snapshot = inbox.state.value.items

        assertTrue(inbox.restoreBackupJson("") is CaptureRestoreResult.Failure)
        assertTrue(inbox.restoreBackupJson("   ") is CaptureRestoreResult.Failure)
        assertTrue(inbox.restoreBackupJson("{not json") is CaptureRestoreResult.Failure)
        assertTrue(inbox.restoreBackupJson("\"just a string\"") is CaptureRestoreResult.Failure)
        assertTrue(
            inbox.restoreBackupJson("""{"schemaVersion":2,"items":[]}""") is CaptureRestoreResult.Failure,
        )
        assertEquals(snapshot, inbox.state.value.items)
    }

    @Test
    fun restoreBackupJson_rejectsDuplicateIdsAndBlankRequiredFields() {
        val inbox = inbox()
        val duplicate = """
            [
              {"id":"a","kind":"NOTE","title":"One","body":""},
              {"id":"a","kind":"NOTE","title":"Two","body":""}
            ]
        """.trimIndent()
        val dupResult = inbox.restoreBackupJson(duplicate)
        assertTrue(dupResult is CaptureRestoreResult.Failure)
        assertTrue((dupResult as CaptureRestoreResult.Failure).error.contains("duplicate"))

        val blankId = inbox.restoreBackupJson("""[{"id":"  ","kind":"NOTE","title":"T","body":""}]""")
        assertTrue(blankId is CaptureRestoreResult.Failure)

        val blankTitle = inbox.restoreBackupJson("""[{"id":"i","kind":"NOTE","title":"  ","body":""}]""")
        assertTrue(blankTitle is CaptureRestoreResult.Failure)
        assertTrue(inbox.state.value.items.isEmpty())
    }

    @Test
    fun restoreBackupJson_emptyBackupReplacesWithEmptyInbox() {
        val inbox = fullInbox()
        val result = inbox.restoreBackupJson("""{"schemaVersion":1,"items":[]}""")
        assertTrue(result is CaptureRestoreResult.Success)
        assertEquals(0, (result as CaptureRestoreResult.Success).totalItems)
        assertTrue(inbox.state.value.items.isEmpty())
    }

    // ── Tag normalization & state helpers ──────────────────────────────────

    @Test
    fun normalizeTag_handlesPunctuationWhitespaceAndCase() {
        assertEquals("work-ideas", SpatialQuickCaptureInbox.normalizeTag("  #Work   Ideas! "))
        assertEquals("design/ui", SpatialQuickCaptureInbox.normalizeTag("#Design/UI"))
        assertEquals("", SpatialQuickCaptureInbox.normalizeTag("  #  "))
        assertEquals(listOf("a-b", "c/d"), SpatialQuickCaptureInbox.normalizeTags(listOf("A B", "#a-b", "C/D", " ")))
    }

    @Test
    fun stateComputedProperties_reflectTriage() {
        val inbox = inbox()
        val open = inbox.captureQuickText("[ ] open #work")!!
        val done = inbox.captureQuickText("[x] done #work")!!
        val note = inbox.captureQuickText("note")!!
        inbox.pin(note.id)
        inbox.archive(done.id)

        val state = inbox.state.value
        assertEquals(3, state.items.size)
        assertEquals(2, state.activeCount)
        assertEquals(1, state.archivedCount)
        assertEquals(1, state.openTaskCount)
        assertEquals(0, state.completedTaskCount)
        assertEquals(listOf(note.id), state.pinnedItems.map { it.id })
        assertEquals(
            listOf(open.id),
            state.items.filter { it.kind == CaptureKind.TASK && !it.completed && !it.archived }.map { it.id },
        )
        assertTrue(inbox.state.value.items.any { it.id == done.id && it.completed && it.archived })
    }
}
