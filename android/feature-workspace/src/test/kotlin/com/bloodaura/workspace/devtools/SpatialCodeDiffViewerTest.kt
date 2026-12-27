package com.bloodaura.workspace.devtools

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialCodeDiffViewerTest {

    // ── Fixtures ───────────────────────────────────────────────────────────

    private val modifiedDiff = """
        diff --git a/src/App.kt b/src/App.kt
        index 1111111..2222222 100644
        --- a/src/App.kt
        +++ b/src/App.kt
        @@ -1,4 +1,4 @@ fun main()
         val a = 1
        -val b = 2
        +val b = 3
         val c = 3
         val d = 4
    """.trimIndent()

    private val multiFileDiff = """
        diff --git a/src/App.kt b/src/App.kt
        index 1111111..2222222 100644
        --- a/src/App.kt
        +++ b/src/App.kt
        @@ -1,4 +1,4 @@ fun main()
         val a = 1
        -val b = 2
        +val b = 3
         val c = 3
         val d = 4
        diff --git a/src/Util.kt b/src/Util.kt
        new file mode 100644
        index 0000000..3333333
        --- /dev/null
        +++ b/src/Util.kt
        @@ -0,0 +1,2 @@
        +fun helper() = 1
        +fun other() = 2
    """.trimIndent()

    private val navigationDiff = """
        diff --git a/A.kt b/A.kt
        --- a/A.kt
        +++ b/A.kt
        @@ -1,1 +1,1 @@
        -a
        +b
        @@ -10,1 +10,1 @@
        -c
        +d
        diff --git a/B.kt b/B.kt
        --- a/B.kt
        +++ b/B.kt
        @@ -1,1 +1,1 @@
        -e
        +f
        diff --git a/bin.dat b/bin.dat
        --- a/bin.dat
        +++ b/bin.dat
        Binary files a/bin.dat and b/bin.dat differ
    """.trimIndent()

    private fun line(
        kind: DiffLineKind,
        text: String,
        oldNumber: Int? = null,
        newNumber: Int? = null,
    ): DiffLine = DiffLine(
        kind = kind,
        text = text,
        oldLineNumber = oldNumber,
        newLineNumber = newNumber,
    )

    private fun hunk(vararg lines: DiffLine): DiffHunk = DiffHunk(
        oldStart = 1,
        oldCount = lines.count { it.kind != DiffLineKind.ADDED },
        newStart = 1,
        newCount = lines.count { it.kind != DiffLineKind.REMOVED },
        lines = lines.toList(),
    )

    // ── UnifiedDiffParser ──────────────────────────────────────────────────

    @Test
    fun parse_emptyInput_returnsEmptyDiff() {
        val parsed = UnifiedDiffParser.parse("   \n\n  ")
        assertTrue(parsed.isEmpty)
        assertEquals(0, parsed.fileCount)
        assertEquals(0, parsed.totalAdditions)
        assertEquals(0, parsed.totalDeletions)
        assertTrue(parsed.binaryFiles.isEmpty())
    }

    @Test
    fun parse_singleModifiedFile_extractsPathsHunkLinesAndLineNumbers() {
        val parsed = UnifiedDiffParser.parse(modifiedDiff)
        assertEquals(1, parsed.fileCount)
        val file = parsed.files.single()
        assertEquals("src/App.kt", file.oldPath)
        assertEquals("src/App.kt", file.newPath)
        assertEquals("src/App.kt", file.displayPath)
        assertEquals(FileChangeKind.MODIFIED, file.changeKind)
        assertFalse(file.isBinary)
        assertFalse(file.isNew)
        assertFalse(file.isDeleted)
        assertEquals(1, file.additions)
        assertEquals(1, file.deletions)

        val hunk = file.hunks.single()
        assertEquals(1, hunk.oldStart)
        assertEquals(4, hunk.oldCount)
        assertEquals(1, hunk.newStart)
        assertEquals(4, hunk.newCount)
        assertEquals("fun main()", hunk.sectionHeading)
        assertEquals("@@ -1,4 +1,4 @@ fun main()", hunk.header)
        assertEquals(5, hunk.lines.size)

        val contextA = hunk.lines[0]
        assertEquals(DiffLineKind.CONTEXT, contextA.kind)
        assertEquals(" val a = 1".trimStart(), contextA.text)
        assertEquals(1, contextA.oldLineNumber)
        assertEquals(1, contextA.newLineNumber)

        val removed = hunk.lines[1]
        assertEquals(DiffLineKind.REMOVED, removed.kind)
        assertEquals("val b = 2", removed.text)
        assertEquals(2, removed.oldLineNumber)
        assertNull(removed.newLineNumber)
        assertTrue(removed.isRemoved)

        val added = hunk.lines[2]
        assertEquals(DiffLineKind.ADDED, added.kind)
        assertEquals("val b = 3", added.text)
        assertNull(added.oldLineNumber)
        assertEquals(2, added.newLineNumber)
        assertTrue(added.isAdded)

        assertEquals(3, hunk.lines[3].oldLineNumber)
        assertEquals(3, hunk.lines[3].newLineNumber)
        assertEquals(4, hunk.lines[4].oldLineNumber)
        assertEquals(4, hunk.lines[4].newLineNumber)
    }

    @Test
    fun parse_multipleFiles_preservesOrderAndTotals() {
        val parsed = UnifiedDiffParser.parse(multiFileDiff)
        assertEquals(2, parsed.fileCount)
        assertEquals(listOf("src/App.kt", "src/Util.kt"), parsed.files.map { it.displayPath })
        assertEquals(3, parsed.totalAdditions)
        assertEquals(1, parsed.totalDeletions)
        assertEquals(4, parsed.totalChangedLines)
        assertEquals(1, parsed.files[0].additions)
        assertEquals(2, parsed.files[1].additions)
        assertEquals(0, parsed.files[1].deletions)
    }

    @Test
    fun parse_addedFile_setsKindAndNullOldPath() {
        val diff = """
            diff --git a/src/New.kt b/src/New.kt
            new file mode 100644
            index 0000000..1234567
            --- /dev/null
            +++ b/src/New.kt
            @@ -0,0 +1,2 @@
            +line one
            +line two
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(FileChangeKind.ADDED, file.changeKind)
        assertTrue(file.isNew)
        assertNull(file.oldPath)
        assertEquals("src/New.kt", file.newPath)
        assertEquals("src/New.kt", file.displayPath)
        assertEquals("100644", file.newMode)
        assertEquals(2, file.additions)
        assertEquals(0, file.deletions)
        assertEquals(listOf(1, 2), file.hunks.single().lines.map { it.newLineNumber })
    }

    @Test
    fun parse_deletedFile_setsKindAndNullNewPath() {
        val diff = """
            diff --git a/src/Old.kt b/src/Old.kt
            deleted file mode 100644
            index 1234567..0000000
            --- a/src/Old.kt
            +++ /dev/null
            @@ -1,2 +0,0 @@
            -line one
            -line two
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(FileChangeKind.DELETED, file.changeKind)
        assertTrue(file.isDeleted)
        assertEquals("src/Old.kt", file.oldPath)
        assertNull(file.newPath)
        assertEquals("src/Old.kt", file.displayPath)
        assertEquals("100644", file.oldMode)
        assertEquals(2, file.deletions)
        assertEquals(0, file.additions)
        assertEquals(listOf(1, 2), file.hunks.single().lines.map { it.oldLineNumber })
    }

    @Test
    fun parse_renameOnly_recordsOldAndNewPathAndSimilarity() {
        val diff = """
            diff --git a/src/OldName.kt b/src/NewName.kt
            similarity index 95%
            rename from src/OldName.kt
            rename to src/NewName.kt
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(FileChangeKind.RENAMED, file.changeKind)
        assertTrue(file.isRenamed)
        assertEquals("src/OldName.kt", file.oldPath)
        assertEquals("src/NewName.kt", file.newPath)
        assertEquals("src/NewName.kt", file.displayPath)
        assertEquals(95, file.similarityIndex)
        assertTrue(file.hunks.isEmpty())
    }

    @Test
    fun parse_renameWithEdits_keepsHunksAndStats() {
        val diff = """
            diff --git a/old.kt b/new.kt
            similarity index 88%
            rename from old.kt
            rename to new.kt
            index 1111111..2222222 100644
            --- a/old.kt
            +++ b/new.kt
            @@ -1,2 +1,2 @@
             keep
            -before
            +after
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(FileChangeKind.RENAMED, file.changeKind)
        assertEquals("old.kt", file.oldPath)
        assertEquals("new.kt", file.newPath)
        assertEquals(88, file.similarityIndex)
        assertEquals(1, file.additions)
        assertEquals(1, file.deletions)
    }

    @Test
    fun parse_copiedFile_setsCopiedKind() {
        val diff = """
            diff --git a/orig.kt b/copy.kt
            similarity index 100%
            copy from orig.kt
            copy to copy.kt
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(FileChangeKind.COPIED, file.changeKind)
        assertTrue(file.isCopied)
        assertEquals("orig.kt", file.oldPath)
        assertEquals("copy.kt", file.newPath)
    }

    @Test
    fun parse_binaryFilesDiffer_setsBinaryNoticeAndNoHunks() {
        val diff = """
            diff --git a/assets/logo.png b/assets/logo.png
            index 1111111..2222222 100644
            Binary files a/assets/logo.png and b/assets/logo.png differ
        """.trimIndent()
        val parsed = UnifiedDiffParser.parse(diff)
        val file = parsed.files.single()
        assertTrue(file.isBinary)
        assertEquals("Binary files a/assets/logo.png and b/assets/logo.png differ", file.binaryNotice)
        assertTrue(file.hunks.isEmpty())
        assertEquals(0, file.additions)
        assertEquals(0, file.deletions)
        assertEquals(1, parsed.binaryFiles.size)
    }

    @Test
    fun parse_gitBinaryPatch_skipsPayloadAndParsesFollowingFile() {
        val diff = """
            diff --git a/logo.png b/logo.png
            new file mode 100644
            index 0000000..1111111
            GIT binary patch
            literal 123
            zcmV-!@#$$
            zQ$&*abc

            diff --git a/src/A.kt b/src/A.kt
            --- a/src/A.kt
            +++ b/src/A.kt
            @@ -1 +1 @@
            -x
            +y
        """.trimIndent()
        val parsed = UnifiedDiffParser.parse(diff)
        assertEquals(2, parsed.fileCount)
        val binary = parsed.files[0]
        assertTrue(binary.isBinary)
        assertEquals("GIT binary patch", binary.binaryNotice)
        assertTrue(binary.hunks.isEmpty())
        val text = parsed.files[1]
        assertEquals("src/A.kt", text.displayPath)
        assertFalse(text.isBinary)
        assertEquals(1, text.additions)
        assertEquals(1, text.deletions)
    }

    @Test
    fun parse_modeChangeOnly_recordsOldAndNewMode() {
        val diff = """
            diff --git a/tool.sh b/tool.sh
            old mode 100644
            new mode 100755
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(FileChangeKind.MODIFIED, file.changeKind)
        assertEquals("100644", file.oldMode)
        assertEquals("100755", file.newMode)
        assertTrue(file.hunks.isEmpty())
    }

    @Test
    fun parse_hunkHeaderWithoutCounts_defaultsToOne() {
        val diff = """
            diff --git a/a.txt b/a.txt
            --- a/a.txt
            +++ b/a.txt
            @@ -5 +7 @@
            -old
            +new
        """.trimIndent()
        val hunk = UnifiedDiffParser.parse(diff).files.single().hunks.single()
        assertEquals(5, hunk.oldStart)
        assertEquals(1, hunk.oldCount)
        assertEquals(7, hunk.newStart)
        assertEquals(1, hunk.newCount)
        assertEquals(5, hunk.lines[0].oldLineNumber)
        assertEquals(7, hunk.lines[1].newLineNumber)
    }

    @Test
    fun parse_hunkWithEmptyOldRange_parsesAddedLines() {
        val diff = """
            diff --git a/a.txt b/a.txt
            --- a/a.txt
            +++ b/a.txt
            @@ -0,0 +1,3 @@
            +one
            +two
            +three
        """.trimIndent()
        val hunk = UnifiedDiffParser.parse(diff).files.single().hunks.single()
        assertEquals(0, hunk.oldStart)
        assertEquals(0, hunk.oldCount)
        assertEquals(1, hunk.newStart)
        assertEquals(3, hunk.newCount)
        assertEquals(3, hunk.additions)
        assertEquals(listOf(1, 2, 3), hunk.lines.map { it.newLineNumber })
        assertTrue(hunk.lines.all { it.oldLineNumber == null })
    }

    @Test
    fun parse_hunkWithEmptyNewRange_parsesRemovedLines() {
        val diff = """
            diff --git a/a.txt b/a.txt
            --- a/a.txt
            +++ b/a.txt
            @@ -1,3 +0,0 @@
            -one
            -two
            -three
        """.trimIndent()
        val hunk = UnifiedDiffParser.parse(diff).files.single().hunks.single()
        assertEquals(3, hunk.deletions)
        assertEquals(0, hunk.additions)
        assertEquals(listOf(1, 2, 3), hunk.lines.map { it.oldLineNumber })
        assertTrue(hunk.lines.all { it.newLineNumber == null })
    }

    @Test
    fun parse_noNewlineMarkers_attachToRemovedAndAddedLines() {
        val diff = "diff --git a/a.txt b/a.txt\n" +
            "--- a/a.txt\n" +
            "+++ b/a.txt\n" +
            "@@ -1,2 +1,2 @@\n" +
            " keep\n" +
            "-old\n" +
            "\\ No newline at end of file\n" +
            "+new\n" +
            "\\ No newline at end of file\n"
        val file = UnifiedDiffParser.parse(diff).files.single()
        val hunk = file.hunks.single()
        assertEquals(3, hunk.lines.size)
        assertFalse(hunk.lines[0].noNewlineAtEnd)
        assertTrue(hunk.lines[1].noNewlineAtEnd)
        assertTrue(hunk.lines[2].noNewlineAtEnd)
        assertTrue(hunk.oldNoNewline)
        assertTrue(hunk.newNoNewline)
        assertTrue(file.oldNoNewlineAtEnd)
        assertTrue(file.newNoNewlineAtEnd)
    }

    @Test
    fun parse_crlfInput_handlesWindowsLineEndings() {
        val diff = "diff --git a/a.txt b/a.txt\r\n" +
            "--- a/a.txt\r\n" +
            "+++ b/a.txt\r\n" +
            "@@ -1 +1 @@\r\n" +
            "-old\r\n" +
            "+new\r\n"
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals("a.txt", file.displayPath)
        assertEquals(1, file.additions)
        assertEquals(1, file.deletions)
        assertEquals("new", file.hunks.single().lines[1].text)
        assertFalse(file.hunks.single().lines[1].text.endsWith("\r"))
    }

    @Test
    fun parse_pathsWithSpaces_stripGitPrefixes() {
        val diff = """
            diff --git a/src/My File.kt b/src/My File.kt
            index 1111111..2222222 100644
            --- a/src/My File.kt
            +++ b/src/My File.kt
            @@ -1 +1 @@
            -old
            +new
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals("src/My File.kt", file.oldPath)
        assertEquals("src/My File.kt", file.newPath)
        assertEquals("src/My File.kt", file.displayPath)
        assertEquals(1, file.additions)
    }

    @Test
    fun parse_headerPaths_ignoreTimestampSuffix() {
        val diff = "--- a/src/File.kt\t2024-01-01 00:00:00\n" +
            "+++ b/src/File.kt\t2024-01-02 00:00:00\n" +
            "@@ -1 +1 @@\n" +
            "-a\n" +
            "+b\n"
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals("src/File.kt", file.oldPath)
        assertEquals("src/File.kt", file.newPath)
        assertEquals(1, file.additions)
    }

    @Test
    fun parse_plainUnifiedDiffWithoutGitHeader_works() {
        val diff = """
            --- old.txt
            +++ new.txt
            @@ -1 +1 @@
            -alpha
            +beta
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(FileChangeKind.MODIFIED, file.changeKind)
        assertEquals("old.txt", file.oldPath)
        assertEquals("new.txt", file.newPath)
        assertEquals("new.txt", file.displayPath)
        assertEquals(1, file.additions)
        assertEquals(1, file.deletions)
    }

    @Test
    fun parse_multiplePlainUnifiedFiles_splitsOnNewHeader() {
        val diff = """
            --- one.txt
            +++ one.txt
            @@ -1 +1 @@
            -a
            +b
            --- two.txt
            +++ two.txt
            @@ -1 +1 @@
            -c
            +d
        """.trimIndent()
        val parsed = UnifiedDiffParser.parse(diff)
        assertEquals(2, parsed.fileCount)
        assertEquals(listOf("one.txt", "two.txt"), parsed.files.map { it.displayPath })
        assertEquals(2, parsed.totalAdditions)
        assertEquals(2, parsed.totalDeletions)
    }

    @Test
    fun parse_quotedPathsWithEscapes_decodesFileNames() {
        val diff = "diff --git \"a/dir/my file.kt\" \"b/dir/my file.kt\"\n" +
            "--- \"a/dir/my file.kt\"\n" +
            "+++ \"b/dir/my file.kt\"\n" +
            "@@ -1 +1 @@\n" +
            "-a\n" +
            "+b\n"
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals("dir/my file.kt", file.oldPath)
        assertEquals("dir/my file.kt", file.newPath)
        assertEquals("dir/my file.kt", file.displayPath)
    }

    @Test
    fun parse_unknownExtendedHeaders_areIgnoredSafely() {
        val diff = """
            diff --git a/a.kt b/a.kt
            index 1111111..2222222 100644
            dissimilarity index 12%
            similarity index 88%
            --- a/a.kt
            +++ b/a.kt
            @@ -1,2 +1,2 @@ class A
             context
            -old
            +new
        """.trimIndent()
        val file = UnifiedDiffParser.parse(diff).files.single()
        assertEquals(88, file.similarityIndex)
        assertEquals(1, file.additions)
        assertEquals(1, file.deletions)
        assertFalse(file.isBinary)
    }

    // ── Side-by-side alignment + intra-line diff ───────────────────────────

    @Test
    fun sideBySide_contextOnlyRows_haveUnchangedSpansOnBothSides() {
        val hunk = hunk(
            line(DiffLineKind.CONTEXT, "first", 1, 1),
            line(DiffLineKind.CONTEXT, "second", 2, 2),
        )
        val rows = buildSideBySideRows(hunk)
        assertEquals(2, rows.size)
        rows.forEach { row ->
            assertTrue(row.isContextRow)
            assertFalse(row.isPadding)
            assertFalse(row.isModifiedPair)
            assertEquals(row.left, row.right)
            assertEquals(listOf(InlineDiffSpan(row.left!!.text, false)), row.leftSpans)
            assertEquals(listOf(InlineDiffSpan(row.right!!.text, false)), row.rightSpans)
        }
    }

    @Test
    fun sideBySide_addedLines_placePhantomRowOnLeft() {
        val hunk = hunk(
            line(DiffLineKind.ADDED, "val x = 1", null, 1),
            line(DiffLineKind.ADDED, "val y = 2", null, 2),
        )
        val rows = buildSideBySideRows(hunk)
        assertEquals(2, rows.size)
        rows.forEachIndexed { index, row ->
            assertTrue(row.isPhantomLeft)
            assertTrue(row.isPadding)
            assertTrue(row.isPureAddition)
            assertFalse(row.isPureDeletion)
            assertNull(row.left)
            assertNotNull(row.right)
            assertTrue(row.leftSpans.isEmpty())
            assertEquals(row.right!!.text, row.rightSpans.joinToString("") { it.text })
            assertTrue(row.rightSpans.all { it.isChanged })
            assertEquals(index + 1, row.rightLineNumber)
        }
    }

    @Test
    fun sideBySide_removedLines_placePhantomRowOnRight() {
        val hunk = hunk(
            line(DiffLineKind.REMOVED, "old one", 1, null),
            line(DiffLineKind.REMOVED, "old two", 2, null),
        )
        val rows = buildSideBySideRows(hunk)
        assertEquals(2, rows.size)
        rows.forEach { row ->
            assertTrue(row.isPhantomRight)
            assertTrue(row.isPadding)
            assertTrue(row.isPureDeletion)
            assertNotNull(row.left)
            assertNull(row.right)
            assertTrue(row.rightSpans.isEmpty())
            assertEquals(row.left!!.text, row.leftSpans.joinToString("") { it.text })
            assertTrue(row.leftSpans.all { it.isChanged })
        }
    }

    @Test
    fun sideBySide_equalBlocks_pairIntoModifiedRowsWithIntraLineSpans() {
        val hunk = hunk(
            line(DiffLineKind.REMOVED, "val count = 1", 1, null),
            line(DiffLineKind.ADDED, "val count = 2", null, 1),
        )
        val rows = buildSideBySideRows(hunk)
        assertEquals(1, rows.size)
        val row = rows.single()
        assertTrue(row.isModifiedPair)
        assertFalse(row.isPadding)
        assertFalse(row.isPureAddition)
        assertFalse(row.isPureDeletion)
        assertEquals("val count = 1", row.left!!.text)
        assertEquals("val count = 2", row.right!!.text)
        assertEquals(listOf(InlineDiffSpan("1", true)), row.leftSpans.filter { it.isChanged })
        assertEquals(listOf(InlineDiffSpan("2", true)), row.rightSpans.filter { it.isChanged })
        assertEquals("val count = ", row.leftSpans.first().text)
        assertFalse(row.leftSpans.first().isChanged)
        assertEquals("val count = 2", row.rightSpans.joinToString("") { it.text })
    }

    @Test
    fun sideBySide_insertionLongerThanDeletion_padsLeftWithPhantoms() {
        val hunk = hunk(
            line(DiffLineKind.REMOVED, "one", 1, null),
            line(DiffLineKind.ADDED, "one", null, 1),
            line(DiffLineKind.ADDED, "two", null, 2),
            line(DiffLineKind.ADDED, "three", null, 3),
        )
        val rows = buildSideBySideRows(hunk)
        assertEquals(3, rows.size)
        assertTrue(rows[0].isModifiedPair)
        assertTrue(rows[1].isPhantomLeft)
        assertTrue(rows[2].isPhantomLeft)
        assertTrue(rows[1].isPureAddition)
        assertEquals("two", rows[1].right!!.text)
        assertEquals("three", rows[2].right!!.text)
        assertTrue(rows[1].leftSpans.isEmpty())
    }

    @Test
    fun sideBySide_deletionLongerThanInsertion_padsRightWithPhantoms() {
        val hunk = hunk(
            line(DiffLineKind.REMOVED, "one", 1, null),
            line(DiffLineKind.REMOVED, "two", 2, null),
            line(DiffLineKind.REMOVED, "three", 3, null),
            line(DiffLineKind.ADDED, "uno", null, 1),
        )
        val rows = buildSideBySideRows(hunk)
        assertEquals(3, rows.size)
        assertTrue(rows[0].isModifiedPair)
        assertTrue(rows[1].isPhantomRight)
        assertTrue(rows[2].isPhantomRight)
        assertEquals("two", rows[1].left!!.text)
        assertEquals("three", rows[2].left!!.text)
        assertTrue(rows[1].rightSpans.isEmpty())
    }

    @Test
    fun sideBySide_multipleBlocks_preserveOrderAndContext() {
        val hunk = hunk(
            line(DiffLineKind.CONTEXT, "header", 1, 1),
            line(DiffLineKind.REMOVED, "old", 2, null),
            line(DiffLineKind.ADDED, "new", null, 2),
            line(DiffLineKind.CONTEXT, "middle", 3, 3),
            line(DiffLineKind.ADDED, "extra", null, 4),
        )
        val rows = buildSideBySideRows(hunk)
        assertEquals(4, rows.size)
        assertTrue(rows[0].isContextRow)
        assertTrue(rows[1].isModifiedPair)
        assertTrue(rows[2].isContextRow)
        assertTrue(rows[3].isPureAddition)
        assertEquals("header", rows[0].left!!.text)
        assertEquals("extra", rows[3].right!!.text)
    }

    @Test
    fun inlineDiff_reportsExactChangedTokenForNumberReplacement() {
        val diff = computeInlineDiff("val count = 1", "val count = 2")
        assertTrue(diff.hasChanges)
        assertEquals("1", diff.oldChangedText)
        assertEquals("2", diff.newChangedText)
        assertEquals("val count = 1", diff.oldSpans.joinToString("") { it.text })
        assertEquals("val count = 2", diff.newSpans.joinToString("") { it.text })
    }

    @Test
    fun inlineDiff_multipleChangedTokens_areCoalescedSeparately() {
        val diff = computeInlineDiff("x = 1 + 2", "x = 3 + 4")
        assertTrue(diff.hasChanges)
        assertEquals("12", diff.oldChangedText)
        assertEquals("34", diff.newChangedText)
        assertEquals("x = 1 + 2", diff.oldSpans.joinToString("") { it.text })
        assertEquals("x = 3 + 4", diff.newSpans.joinToString("") { it.text })
    }

    @Test
    fun inlineDiff_identicalLines_hasNoChangedSpans() {
        val diff = computeInlineDiff("same text", "same text")
        assertFalse(diff.hasChanges)
        assertEquals(listOf(InlineDiffSpan("same text", false)), diff.oldSpans)
        assertEquals(listOf(InlineDiffSpan("same text", false)), diff.newSpans)
    }

    @Test
    fun inlineDiff_emptyOldOrNew_marksWholeLineChanged() {
        val addition = computeInlineDiff("", "added")
        assertTrue(addition.hasChanges)
        assertTrue(addition.oldSpans.isEmpty())
        assertEquals(listOf(InlineDiffSpan("added", true)), addition.newSpans)

        val deletion = computeInlineDiff("removed", "")
        assertTrue(deletion.hasChanges)
        assertEquals(listOf(InlineDiffSpan("removed", true)), deletion.oldSpans)
        assertTrue(deletion.newSpans.isEmpty())
    }

    @Test
    fun inlineDiff_spansAlwaysReconstructOriginalLines() {
        val cases = listOf(
            "fun foo(a: Int): String = a.toString()" to
                "fun foo(a: Long): String = a.toString(16)",
            "if (ready && count > 0) {" to "if (ready || count >= 1) {",
            "val list = listOf(1, 2, 3)" to "val list = listOf(1, 2, 3, 4)",
        )
        cases.forEach { (old, new) ->
            val diff = computeInlineDiff(old, new)
            assertTrue(diff.hasChanges)
            assertEquals(old, diff.oldSpans.joinToString("") { it.text })
            assertEquals(new, diff.newSpans.joinToString("") { it.text })
            assertTrue(diff.oldSpans.none { it.text.isEmpty() })
            assertTrue(diff.newSpans.none { it.text.isEmpty() })
        }
    }

    @Test
    fun inlineDiff_unicodeText_reconstructsAndDetectsChanges() {
        val old = "héllo 🌍 world"
        val new = "hallo 🚀 world"
        val diff = computeInlineDiff(old, new)
        assertTrue(diff.hasChanges)
        assertEquals(old, diff.oldSpans.joinToString("") { it.text })
        assertEquals(new, diff.newSpans.joinToString("") { it.text })
        assertTrue(diff.oldChangedText.isNotEmpty())
        assertTrue(diff.newChangedText.isNotEmpty())
    }

    @Test
    fun inlineDiff_veryLongLines_fallbackToWholeChangedLine() {
        val old = "a".repeat(1300) + "x"
        val new = "a".repeat(1300) + "y"
        val diff = computeInlineDiff(old, new)
        assertTrue(diff.hasChanges)
        assertEquals(listOf(InlineDiffSpan(old, true)), diff.oldSpans)
        assertEquals(listOf(InlineDiffSpan(new, true)), diff.newSpans)
    }

    @Test
    fun sideBySide_fileOverload_flattensAllHunks() {
        val parsed = UnifiedDiffParser.parse(
            """
                diff --git a/a.txt b/a.txt
                --- a/a.txt
                +++ b/a.txt
                @@ -1 +1 @@
                -a
                +b
                @@ -10 +10 @@
                -c
                +d
            """.trimIndent(),
        )
        val file = parsed.files.single()
        assertEquals(2, file.hunks.size)
        val fileRows = buildSideBySideRows(file)
        assertEquals(2, fileRows.size)
        assertTrue(fileRows.all { it.isModifiedPair })
        assertEquals(fileRows, buildSideBySideRows(parsed))
    }

    // ── SpatialCodeDiffEngine: state, navigation and inputs ────────────────

    @Test
    fun engine_initialState_fromText_exposesFilesAndStats() {
        val engine = SpatialCodeDiffEngine(modifiedDiff)
        val state = engine.state.value
        assertEquals(1, state.files.size)
        assertEquals("src/App.kt", state.currentFile?.displayPath)
        assertEquals(0, state.currentFileIndex)
        assertEquals(0, state.currentHunkIndex)
        assertEquals(1, state.totalAdditions)
        assertEquals(1, state.totalDeletions)
        assertEquals(DiffDisplayMode.SIDE_BY_SIDE, state.mode)
        assertTrue(state.comments.isEmpty())
        assertFalse(state.awaitingComment)
        assertEquals(0, state.progressPercent)
        assertEquals(4, state.currentRows.size)
        val changedRow = state.currentRows[1]
        assertTrue(changedRow.isModifiedPair)
        assertEquals(listOf(InlineDiffSpan("3", true)), changedRow.rightSpans.takeLast(1))
    }

    @Test
    fun engine_initialState_fromParsedDiffConstructor() {
        val parsed = UnifiedDiffParser.parse(multiFileDiff)
        val engine = SpatialCodeDiffEngine(initialDiff = parsed, clock = { 500L })
        val state = engine.state.value
        assertEquals(2, state.files.size)
        assertEquals(3, state.totalAdditions)
        assertEquals("src/App.kt", state.currentFile?.displayPath)
    }

    @Test
    fun engine_loadDiff_replacesFilesAndResetsReview() {
        val engine = SpatialCodeDiffEngine(modifiedDiff, clock = { 1_000L })
        engine.addComment("src/App.kt", 2, DiffSide.OLD, "first")
        engine.setFileViewed("src/App.kt", true)
        engine.setDisplayMode(DiffDisplayMode.UNIFIED)

        val state = engine.loadDiff(multiFileDiff)
        assertEquals(2, state.files.size)
        assertEquals(listOf("src/App.kt", "src/Util.kt"), state.files.map { it.displayPath })
        assertEquals(0, state.currentFileIndex)
        assertEquals(0, state.currentHunkIndex)
        assertTrue(state.comments.isEmpty())
        assertTrue(state.viewedFiles.isEmpty())
        assertTrue(state.approvedFiles.isEmpty())
        assertFalse(state.awaitingComment)
        assertEquals(DiffDisplayMode.SIDE_BY_SIDE, state.mode)

        val nextId = engine.addComment("src/Util.kt", 1, DiffSide.NEW, "fresh")!!.id
        assertEquals("c-1", nextId)
    }

    @Test
    fun engine_resetReview_clearsReviewStateButKeepsDiff() {
        val engine = SpatialCodeDiffEngine(modifiedDiff, clock = { 10L })
        engine.addComment("src/App.kt", 2, DiffSide.OLD, "note")
        engine.setFileViewed("src/App.kt", true)
        engine.setFileApproved("src/App.kt", true)

        val state = engine.resetReview()
        assertEquals(1, state.files.size)
        assertTrue(state.comments.isEmpty())
        assertTrue(state.viewedFiles.isEmpty())
        assertTrue(state.approvedFiles.isEmpty())
        assertEquals(0, state.progressPercent)
    }

    @Test
    fun engine_nextFileAndPrevFile_wrapAroundAndResetHunk() {
        val engine = SpatialCodeDiffEngine(multiFileDiff)
        engine.selectHunk(0)
        val afterNext = engine.nextFile()
        assertEquals(1, afterNext.currentFileIndex)
        assertEquals(0, afterNext.currentHunkIndex)
        assertEquals("src/Util.kt", afterNext.currentFile?.displayPath)

        val wrapped = engine.nextFile()
        assertEquals(0, wrapped.currentFileIndex)
        assertEquals(0, wrapped.currentHunkIndex)

        val previous = engine.prevFile()
        assertEquals(1, previous.currentFileIndex)
        assertEquals("src/Util.kt", previous.currentFile?.displayPath)
    }

    @Test
    fun engine_nextHunkAndPrevHunk_traverseAcrossFilesAndWrap() {
        val engine = SpatialCodeDiffEngine(navigationDiff)
        // (file 0, hunk 0) -> (0,1) -> (1,0) -> wraps to (0,0), skipping binary file 2.
        engine.nextHunk().let {
            assertEquals(0, it.currentFileIndex)
            assertEquals(1, it.currentHunkIndex)
        }
        engine.nextHunk().let {
            assertEquals(1, it.currentFileIndex)
            assertEquals(0, it.currentHunkIndex)
        }
        engine.nextHunk().let {
            assertEquals(0, it.currentFileIndex)
            assertEquals(0, it.currentHunkIndex)
        }
        engine.prevHunk().let {
            assertEquals(1, it.currentFileIndex)
            assertEquals(0, it.currentHunkIndex)
        }
        engine.prevHunk().let {
            assertEquals(0, it.currentFileIndex)
            assertEquals(1, it.currentHunkIndex)
        }
    }

    @Test
    fun engine_nextHunk_skipsBinaryFiles() {
        val engine = SpatialCodeDiffEngine(navigationDiff)
        engine.selectFile(1)
        val state = engine.nextHunk()
        assertEquals(0, state.currentFileIndex)
        assertEquals(0, state.currentHunkIndex)
        assertNotNull(state.currentHunk)
    }

    @Test
    fun engine_navigationWithoutHunks_isSafeNoOp() {
        val engine = SpatialCodeDiffEngine(
            "diff --git a/logo.png b/logo.png\nBinary files a/logo.png and b/logo.png differ\n",
        )
        val initial = engine.state.value
        assertEquals(1, initial.files.size)
        assertNull(initial.currentHunk)
        assertTrue(initial.currentRows.isEmpty())
        assertEquals(initial, engine.nextHunk())
        assertEquals(initial, engine.prevHunk())
        assertEquals(initial, engine.nextFile())
        assertEquals(initial, engine.prevFile())
    }

    @Test
    fun engine_keyboardShortcuts_handleJKNP() {
        val engine = SpatialCodeDiffEngine(navigationDiff)
        assertTrue(engine.handleKey("j"))
        assertEquals(1, engine.state.value.currentHunkIndex)
        assertTrue(engine.handleKey("k"))
        assertEquals(0, engine.state.value.currentHunkIndex)
        assertEquals(0, engine.state.value.currentFileIndex)
        assertTrue(engine.handleKey("n"))
        assertEquals(1, engine.state.value.currentFileIndex)
        assertTrue(engine.handleKey("p"))
        assertEquals(0, engine.state.value.currentFileIndex)
        assertTrue(engine.handleKey("J"))
        assertEquals(1, engine.state.value.currentHunkIndex)
        assertFalse(engine.handleKey("z"))
        assertFalse(engine.handleKey(""))
    }

    @Test
    fun engine_handSwipeNavigation_mapsDirections() {
        val engine = SpatialCodeDiffEngine(navigationDiff)
        assertTrue(engine.handleHandSwipe(DiffSwipeDirection.LEFT))
        assertEquals(1, engine.state.value.currentHunkIndex)
        assertTrue(engine.handleHandSwipe(DiffSwipeDirection.RIGHT))
        assertEquals(0, engine.state.value.currentHunkIndex)
        assertTrue(engine.onHandSwipe(DiffSwipeDirection.DOWN))
        assertEquals(1, engine.state.value.currentFileIndex)
        assertTrue(engine.onHandSwipe(DiffSwipeDirection.UP))
        assertEquals(0, engine.state.value.currentFileIndex)
    }

    @Test
    fun engine_voiceCommands_navigateHunksAndFiles() {
        val engine = SpatialCodeDiffEngine(navigationDiff)
        assertTrue(engine.handleVoiceCommand("Next change"))
        assertEquals(1, engine.state.value.currentHunkIndex)
        assertTrue(engine.handleVoiceCommand("previous hunk"))
        assertEquals(0, engine.state.value.currentHunkIndex)
        assertTrue(engine.handleVoiceCommand("Next file"))
        assertEquals(1, engine.state.value.currentFileIndex)
        assertTrue(engine.handleVoiceCommand("previous file"))
        assertEquals(0, engine.state.value.currentFileIndex)
        assertTrue(engine.handleVoiceCommand("NEXT CHANGE!"))
        assertEquals(1, engine.state.value.currentHunkIndex)
        assertFalse(engine.handleVoiceCommand("make me a sandwich"))
        assertFalse(engine.handleVoiceCommand("  "))
    }

    // ── SpatialCodeDiffEngine: comments ────────────────────────────────────

    @Test
    fun engine_voiceAddReviewComment_setsPendingAnchorThenCommits() {
        val engine = SpatialCodeDiffEngine(modifiedDiff, clock = { 2_000L })
        assertTrue(engine.handleVoiceCommand("Add review comment"))
        val pendingState = engine.state.value
        assertTrue(pendingState.awaitingComment)
        val anchor = pendingState.pendingCommentAnchor!!
        assertEquals("src/App.kt", anchor.filePath)
        assertEquals(2, anchor.lineNumber)
        assertEquals(DiffSide.OLD, anchor.side)

        val comment = engine.submitPendingComment("Explain why this changed")
        assertNotNull(comment)
        assertEquals("src/App.kt", comment!!.filePath)
        assertEquals(2, comment.lineNumber)
        assertEquals(DiffSide.OLD, comment.side)
        assertEquals("Explain why this changed", comment.body)
        assertEquals(2_000L, comment.createdAtMs)
        assertFalse(comment.resolved)
        assertFalse(engine.state.value.awaitingComment)
        assertEquals(1, engine.state.value.comments.size)
    }

    @Test
    fun engine_voiceAddReviewCommentWithInlineBody_addsImmediately() {
        val engine = SpatialCodeDiffEngine(modifiedDiff, clock = { 3_000L })
        assertTrue(engine.handleVoiceCommand("Add review comment: Extract a constant"))
        assertFalse(engine.state.value.awaitingComment)
        val comment = engine.state.value.comments.single()
        assertEquals("Extract a constant", comment.body)
        assertEquals("src/App.kt", comment.filePath)
        assertEquals(2, comment.lineNumber)
        assertEquals(DiffSide.OLD, comment.side)
    }

    @Test
    fun engine_beginAndCancelPendingComment_togglesAwaitingState() {
        val engine = SpatialCodeDiffEngine(modifiedDiff)
        val anchor = engine.beginCommentAtCurrent()
        assertNotNull(anchor)
        assertTrue(engine.state.value.awaitingComment)
        assertTrue(engine.handleVoiceCommand("Next change"))
        // Navigation clears pending comment.
        assertFalse(engine.state.value.awaitingComment)

        engine.beginCommentAtCurrent()
        assertTrue(engine.state.value.awaitingComment)
        assertTrue(engine.handleVoiceCommand("cancel comment"))
        assertFalse(engine.state.value.awaitingComment)
        assertFalse(engine.handleVoiceCommand("cancel comment"))
    }

    @Test
    fun engine_addComment_validatesAndTrimsInput() {
        val engine = SpatialCodeDiffEngine(modifiedDiff, clock = { 4_500L })
        assertNull(engine.addComment("src/App.kt", 2, DiffSide.OLD, "   "))
        assertNull(engine.addComment("src/App.kt", 0, DiffSide.OLD, "bad line"))
        assertNull(engine.addComment("does/not/Exist.kt", 2, DiffSide.OLD, "missing file"))
        assertTrue(engine.state.value.comments.isEmpty())

        val comment = engine.addComment("src/App.kt", 3, DiffSide.NEW, "  Nice cleanup  ")
        assertNotNull(comment)
        assertEquals("c-1", comment!!.id)
        assertEquals("Nice cleanup", comment.body)
        assertEquals(DiffSide.NEW, comment.side)
        assertEquals(3, comment.lineNumber)
        assertEquals(4_500L, comment.createdAtMs)
        assertFalse(comment.resolved)

        // Convenience overload with default NEW side.
        val second = engine.addComment("src/App.kt", 4, "Trailing comma")
        assertNotNull(second)
        assertEquals(DiffSide.NEW, second!!.side)
        assertEquals("c-2", second.id)
        assertEquals(2, engine.state.value.comments.size)
    }

    @Test
    fun engine_addCommentAtCurrent_anchorsFirstChangedLine() {
        val engine = SpatialCodeDiffEngine(modifiedDiff, clock = { 100L })
        val comment = engine.addCommentAtCurrent("Should stay OLD side")
        assertNotNull(comment)
        assertEquals(2, comment!!.lineNumber)
        assertEquals(DiffSide.OLD, comment.side)
        assertEquals("src/App.kt", comment.filePath)
        assertEquals(1, engine.state.value.comments.size)
    }

    @Test
    fun engine_resolveReopenDeleteComments_updateCounts() {
        val engine = SpatialCodeDiffEngine(modifiedDiff)
        val first = engine.addComment("src/App.kt", 2, DiffSide.OLD, "first")!!
        val second = engine.addComment("src/App.kt", 3, DiffSide.NEW, "second")!!

        var state = engine.resolveComment(first.id)
        assertEquals(1, state.resolvedCommentCount)
        assertEquals(1, state.unresolvedCommentCount)
        assertTrue(state.comments.first { it.id == first.id }.resolved)

        state = engine.reopenComment(first.id)
        assertEquals(0, state.resolvedCommentCount)
        assertEquals(2, state.unresolvedCommentCount)
        assertFalse(state.comments.first { it.id == first.id }.resolved)

        state = engine.setCommentResolved(second.id, true)
        assertEquals(1, state.resolvedCommentCount)
        assertTrue(state.comments.first { it.id == second.id }.resolved)

        state = engine.deleteComment(first.id)
        assertEquals(1, state.comments.size)
        assertEquals(second.id, state.comments.single().id)
        assertEquals(state, engine.deleteComment("missing-id"))
    }

    // ── SpatialCodeDiffEngine: viewed/approved + progress ──────────────────

    @Test
    fun engine_fileViewedCheckbox_updatesProgressPercent() {
        val engine = SpatialCodeDiffEngine(multiFileDiff)
        assertEquals(0, engine.state.value.progressPercent)
        assertEquals(0, engine.state.value.overallProgressPercent)

        var state = engine.setFileViewed("src/App.kt", true)
        assertEquals(50, state.progressPercent)
        assertEquals(setOf("src/App.kt"), state.viewedFiles)
        assertEquals(1, state.reviewedFileCount)

        state = engine.toggleFileViewed("src/Util.kt")
        assertEquals(100, state.progressPercent)
        assertEquals(2, state.reviewedFileCount)

        state = engine.toggleFileViewed("src/App.kt")
        assertEquals(50, state.progressPercent)
        assertFalse("src/App.kt" in state.viewedFiles)

        state = engine.setFileViewed("src/App.kt", false)
        assertEquals(50, state.progressPercent)
        state = engine.setFileViewed("unknown.kt", true)
        assertEquals(50, state.progressPercent)
    }

    @Test
    fun engine_fileApproved_marksViewedAndCountsAsReviewed() {
        val engine = SpatialCodeDiffEngine(multiFileDiff)
        var state = engine.setFileApproved("src/App.kt", true)
        assertTrue("src/App.kt" in state.approvedFiles)
        assertTrue("src/App.kt" in state.viewedFiles)
        assertEquals(50, state.progressPercent)

        state = engine.setFileApproved("src/App.kt", false)
        assertFalse("src/App.kt" in state.approvedFiles)
        assertTrue("src/App.kt" in state.viewedFiles)
        assertEquals(50, state.progressPercent)

        state = engine.setFileViewed("src/App.kt", false)
        assertEquals(0, state.progressPercent)
        state = engine.setFileApproved("unknown.kt", true)
        assertEquals(0, state.progressPercent)
    }

    @Test
    fun engine_toggleApprovedAndIndexSetters_work() {
        val engine = SpatialCodeDiffEngine(multiFileDiff)
        var state = engine.toggleFileApproved("src/App.kt")
        assertTrue("src/App.kt" in state.approvedFiles)
        assertEquals(50, state.progressPercent)

        state = engine.toggleFileApproved("src/App.kt")
        assertFalse("src/App.kt" in state.approvedFiles)
        assertEquals(50, state.progressPercent) // still viewed

        state = engine.setFileViewedAt(0, false)
        assertEquals(0, state.progressPercent)
        state = engine.setFileViewedAt(1, true)
        assertEquals(50, state.progressPercent)
        state = engine.setFileApprovedAt(1, true)
        assertEquals(50, state.progressPercent)
        assertEquals(setOf("src/Util.kt"), state.viewedFiles)
        assertEquals(setOf("src/Util.kt"), state.approvedFiles)
    }

    @Test
    fun engine_fileStatuses_summarizePerFileReview() {
        val engine = SpatialCodeDiffEngine(multiFileDiff)
        val c1 = engine.addComment("src/App.kt", 2, DiffSide.OLD, "Fix")!!
        engine.addComment("src/Util.kt", 1, DiffSide.NEW, "Test")!!
        engine.resolveComment(c1.id)
        engine.setFileViewed("src/App.kt", true)
        engine.setFileApproved("src/Util.kt", true)

        val statuses = engine.state.value.fileStatuses
        assertEquals(2, statuses.size)
        val app = statuses[0]
        assertEquals("src/App.kt", app.filePath)
        assertTrue(app.viewed)
        assertFalse(app.approved)
        assertTrue(app.reviewed)
        assertEquals(1, app.additions)
        assertEquals(1, app.deletions)
        assertEquals(1, app.commentCount)
        assertEquals(0, app.unresolvedCommentCount)

        val util = statuses[1]
        assertEquals("src/Util.kt", util.filePath)
        assertTrue(util.viewed)
        assertTrue(util.approved)
        assertEquals(2, util.additions)
        assertEquals(0, util.deletions)
        assertEquals(1, util.commentCount)
        assertEquals(1, util.unresolvedCommentCount)
    }

    @Test
    fun engine_displayModeToggle_switchesBetweenUnifiedAndSideBySide() {
        val engine = SpatialCodeDiffEngine(modifiedDiff)
        assertEquals(DiffDisplayMode.SIDE_BY_SIDE, engine.state.value.mode)
        var state = engine.toggleDisplayMode()
        assertEquals(DiffDisplayMode.UNIFIED, state.mode)
        state = engine.toggleDisplayMode()
        assertEquals(DiffDisplayMode.SIDE_BY_SIDE, state.mode)
        state = engine.setDisplayMode(DiffDisplayMode.UNIFIED)
        assertEquals(DiffDisplayMode.UNIFIED, state.mode)
    }

    @Test
    fun engine_selectFileAndHunk_validateBounds() {
        val engine = SpatialCodeDiffEngine(navigationDiff)
        var state = engine.selectFile(1)
        assertEquals(1, state.currentFileIndex)
        assertEquals(0, state.currentHunkIndex)
        assertEquals("B.kt", state.currentFile?.displayPath)

        state = engine.selectFile(99)
        assertEquals(1, state.currentFileIndex)
        state = engine.selectFile(-1)
        assertEquals(1, state.currentFileIndex)

        state = engine.selectHunk(0)
        assertEquals(0, state.currentHunkIndex)
        state = engine.selectHunk(5)
        assertEquals(0, state.currentHunkIndex)

        state = engine.selectFile(0)
        state = engine.selectHunk(1)
        assertEquals(0, state.currentFileIndex)
        assertEquals(1, state.currentHunkIndex)
        assertEquals("@@ -10,1 +10,1 @@", state.currentHunk?.header)
        assertEquals(1, state.currentRows.size)
    }

    // ── SpatialCodeDiffEngine: comment export ──────────────────────────────

    @Test
    fun engine_exportMarkdown_groupsCommentsAndShowsResolvedState() {
        val engine = SpatialCodeDiffEngine(multiFileDiff)
        val first = engine.addComment("src/App.kt", 2, DiffSide.OLD, "Rename variable", nowMs = 100L)!!
        engine.addComment("src/App.kt", 3, DiffSide.NEW, "Add a unit test", nowMs = 200L)!!
        engine.addComment("src/Util.kt", 1, DiffSide.NEW, "Make it inline", nowMs = 300L)!!
        engine.resolveComment(first.id)

        val markdown = engine.exportCommentsMarkdown()
        assertTrue(markdown.startsWith("# Code Review Comments"))
        assertTrue(markdown.contains("Unresolved: 2"))
        assertTrue(markdown.contains("Resolved: 1"))
        assertTrue(markdown.contains("## src/App.kt"))
        assertTrue(markdown.contains("## src/Util.kt"))
        assertTrue(markdown.contains("- [x] **Line 2 (OLD)** `c-1`"))
        assertTrue(markdown.contains("- [ ] **Line 3 (NEW)** `c-2`"))
        assertTrue(markdown.contains("> Rename variable"))
        assertTrue(markdown.contains("> Add a unit test"))
        assertTrue(markdown.contains("> Make it inline"))
        assertTrue(markdown.indexOf("src/App.kt") < markdown.indexOf("src/Util.kt"))
    }

    @Test
    fun engine_exportMarkdown_emptyComments_hasPlaceholder() {
        val engine = SpatialCodeDiffEngine(modifiedDiff)
        val markdown = engine.exportCommentsMarkdown()
        assertTrue(markdown.contains("No review comments"))
        assertEquals(markdown, engine.exportComments(ReviewExportFormat.MARKDOWN))
    }

    @Test
    fun engine_exportJson_roundTripsComments() {
        val engine = SpatialCodeDiffEngine(multiFileDiff)
        val first = engine.addComment("src/App.kt", 2, DiffSide.OLD, "Rename variable", nowMs = 100L)!!
        engine.addComment("src/Util.kt", 1, DiffSide.NEW, "Line 1", nowMs = 200L)!!
        engine.resolveComment(first.id)

        val json = engine.exportCommentsJson()
        assertTrue(json.contains("\n"))
        val decoded = Json { ignoreUnknownKeys = true }
            .decodeFromString<List<DiffReviewComment>>(json)
        assertEquals(engine.state.value.comments, decoded)
        assertEquals(2, decoded.size)
        assertEquals(DiffSide.OLD, decoded[0].side)
        assertTrue(decoded[0].resolved)
        assertFalse(decoded[1].resolved)

        val compact = engine.exportCommentsJson(pretty = false)
        assertFalse(compact.contains("\n"))
        assertEquals(decoded, Json.decodeFromString<List<DiffReviewComment>>(compact))
        assertEquals(json, engine.exportComments(ReviewExportFormat.JSON))
    }

    @Test
    fun engine_exportJson_withNoComments_isEmptyArray() {
        val engine = SpatialCodeDiffEngine(modifiedDiff)
        val json = engine.exportCommentsJson()
        assertEquals(emptyList<DiffReviewComment>(), Json.decodeFromString<List<DiffReviewComment>>(json))
    }
}
