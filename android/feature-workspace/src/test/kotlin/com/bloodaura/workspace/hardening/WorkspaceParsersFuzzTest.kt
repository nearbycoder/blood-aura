package com.bloodaura.workspace.hardening

import com.bloodaura.workspace.devtools.AnsiTerminalBuffer
import com.bloodaura.workspace.devtools.LogFilter
import com.bloodaura.workspace.devtools.LogQueryMode
import com.bloodaura.workspace.devtools.SpatialLogStreamAnalyzer
import com.bloodaura.workspace.devtools.UnifiedDiffParser
import com.bloodaura.workspace.devtools.buildSideBySideRows
import com.bloodaura.workspace.productivity.IcsCalendarParser
import com.bloodaura.workspace.productivity.MarkdownDocumentParser
import com.bloodaura.workspace.productivity.MathErrorCode
import com.bloodaura.workspace.productivity.MathEvaluationException
import com.bloodaura.workspace.productivity.MathExpressionEvaluator
import com.bloodaura.workspace.productivity.SpatialCalendarHudEngine
import com.bloodaura.workspace.productivity.SpatialDocumentReaderEngine
import com.bloodaura.workspace.productivity.SpatialPaginator
import com.bloodaura.workspace.travel.BcbpBoardingPassParser
import java.time.ZoneId
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Deterministic, seeded adversarial parser fuzz tests for workspace parsers.
 *
 * These tests assert that hostile/truncated/binary/malformed inputs never
 * throw, hang, overflow, or escape parser invariants (grid cursor bounds,
 * ring-buffer caps, pagination bounds, clean math error results).
 */
class WorkspaceParsersFuzzTest {

    // ── 1. ANSI / VT100 terminal emulator ────────────────────────────────────

    @Test
    fun ansiTerminalBufferSurvivesHostileEscapeFuzz() {
        val columns = 24
        val rows = 8
        val scrollbackLimit = 32
        val buffer = AnsiTerminalBuffer(
            columns = columns,
            rows = rows,
            scrollbackLimit = scrollbackLimit,
            tabSize = 8,
        )
        val random = Random(0x0A11BEEFL)

        val csiFinals = charArrayOf(
            'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'f', 'd', 'J', 'K',
            'X', 'L', 'M', '@', 'P', 'S', 'T', 'b', 's', 'u', 'm', 'n',
            'h', 'l', 'r', 'c', 'g', '`',
        )
        val hugeParams = arrayOf(
            "999999;999999",
            "999999999999999999999;999999999999999999999",
            "999999;999999999999999999999",
            "-1;-1",
            "",
            ";",
            ";;;",
            "38;5;999999;48;2;999;999;999",
            "38:2::999:999:999",
            "4:3",
            "1;2;3;4;5;6;7;8;9;10",
            "?1049;1049",
        )

        fun assertCursorInBounds(label: String) {
            assertTrue("$label cursorRow=${buffer.cursorRow} not in 0 until $rows", buffer.cursorRow in 0 until rows)
            assertTrue(
                "$label cursorColumn=${buffer.cursorColumn} not in 0 until $columns",
                buffer.cursorColumn in 0 until columns,
            )
        }

        repeat(280) { iteration ->
            val sequence = StringBuilder("\u001B")
            when (random.nextInt(6)) {
                0, 1, 2 -> {
                    sequence.append('[')
                    if (random.nextInt(10) == 0) sequence.append("?...")
                    if (random.nextInt(8) == 0) {
                        sequence.append(hugeParams[random.nextInt(hugeParams.size)])
                    } else {
                        val paramCount = random.nextInt(4)
                        repeat(paramCount) { parameterIndex ->
                            if (parameterIndex > 0) sequence.append(';')
                            when (random.nextInt(5)) {
                                0 -> sequence.append(random.nextInt(100_000))
                                1 -> sequence.append(random.nextInt(300))
                                2 -> sequence.append(hugeParams[random.nextInt(hugeParams.size)])
                                else -> sequence.append(random.nextInt(50))
                            }
                        }
                    }
                    sequence.append(csiFinals[random.nextInt(csiFinals.size)])
                }
                3 -> {
                    sequence.append(']')
                    repeat(random.nextInt(40)) {
                        sequence.append((32 + random.nextInt(95)).toChar())
                    }
                    if (random.nextBoolean()) sequence.append('\u0007') else sequence.append("\u001B\\")
                }
                4 -> {
                    sequence.append(arrayOf('P', '^', '_', 'X')[random.nextInt(4)])
                    repeat(random.nextInt(40)) {
                        sequence.append((32 + random.nextInt(95)).toChar())
                    }
                    sequence.append("\u001B\\")
                }
                else -> {
                    sequence.append('(')
                    sequence.append((32 + random.nextInt(95)).toChar())
                }
            }
            try {
                buffer.feed(sequence.toString())
            } catch (error: Throwable) {
                fail("AnsiTerminalBuffer.feed threw on iteration $iteration: $error")
                return
            }
            assertCursorInBounds("random iteration $iteration")

            if (iteration % 20 == 0) {
                val snapshot = buffer.snapshot()
                assertEquals(rows, snapshot.lines.size)
                assertEquals(columns, snapshot.lines[0].length)
                assertTrue(snapshot.cursorRow in 0 until rows)
                assertTrue(snapshot.cursorColumn in 0 until columns)
                assertTrue(buffer.scrollbackSize <= scrollbackLimit)
            }
        }

        // Huge numeric parameters for every motion/scroll/edit dispatch.
        val hostileCommands = listOf(
            "\u001B[999999;999999H",
            "\u001B[2147483647;2147483647H",
            "\u001B[999999;999999f",
            "\u001B[999999A",
            "\u001B[999999B",
            "\u001B[999999C",
            "\u001B[999999D",
            "\u001B[999999E",
            "\u001B[999999F",
            "\u001B[999999G",
            "\u001B[999999`",
            "\u001B[999999d",
            "\u001B[999999X",
            "\u001B[999999L",
            "\u001B[999999M",
            "\u001B[999999@",
            "\u001B[999999P",
            "\u001B[999999S",
            "\u001B[999999T",
            "\u001B[999999b",
            "\u001B[999999;999999;999999m",
            "\u001B[38;5;999999m\u001B[48;2;999;999;999m",
            "\u001B]0;unterminated-title",
            "\u001BP\u0000\u001B\\",
            "\u001B[?1049h",
        )
        for (command in hostileCommands) {
            try {
                buffer.feed(command)
            } catch (error: Throwable) {
                fail("AnsiTerminalBuffer.feed threw on hostile command: $error")
                return
            }
            assertCursorInBounds("hostile command ${command.replace('\u001B', 'E')}")
        }

        // Truncated/invalid UTF-8, lone surrogates, and control bytes.
        try {
            buffer.feedUtf8(
                byteArrayOf(
                    0xE2.toByte(), 0x82.toByte(), 0x1B, 0x5B, 0x39, 0x39, 0x6D,
                    0xFF.toByte(), 0x00, 0x0D, 0x0A, 0x7F, 0x9B.toByte(),
                ),
            )
            buffer.feed("\u0000\u0001\u0007\u0008\u000B\u000C\u001F\u007F\u009B\uD83D")
        } catch (error: Throwable) {
            fail("AnsiTerminalBuffer threw on binary/control input: $error")
            return
        }
        assertCursorInBounds("post-binary")

        buffer.reset()
        buffer.feed("\u001B[999999;999999H")
        assertEquals(rows - 1, buffer.cursorRow)
        assertEquals(columns - 1, buffer.cursorColumn)
        buffer.feed("\u001B[999999A\u001B[999999D")
        assertEquals(0, buffer.cursorRow)
        assertEquals(0, buffer.cursorColumn)

        buffer.reset()
        buffer.feed("ok\u001B[999999;999999H!")
        assertEquals(rows - 1, buffer.cursorRow)
        assertEquals(columns - 1, buffer.cursorColumn)
        assertTrue(buffer.visibleText().contains("ok"))
        assertEquals(rows, buffer.visibleLines().size)
        assertTrue(buffer.visibleLines().all { it.length == columns })

        buffer.reset()
        repeat(100) { lineIndex -> buffer.feed("line$lineIndex\r\n") }
        assertTrue(buffer.scrollbackSize <= scrollbackLimit)
        assertCursorInBounds("after-scroll")
    }

    // ── 2. Unified diff parser ───────────────────────────────────────────────

    @Test
    fun unifiedDiffParserSurvivesMalformedAndHostileDiffs() {
        val random = Random(0x0D1FFL)
        val fragments = listOf(
            "diff --git a/src/Foo.kt b/src/Foo.kt",
            "diff --git a/unterminated b/",
            "diff --git \"a/quoted \\\"name\\\".kt\" \"b/quoted \\\"name\\\".kt\"",
            "diff --git \"a/truncated\\",
            "diff --git a/ b/",
            "--- a/file.kt",
            "+++ b/file.kt",
            "--- /dev/null",
            "+++ /dev/null",
            "--- \"a/weird\\n\\t\\999x.kt\"",
            "+++ \"b/unterminated",
            "new file mode 100644",
            "deleted file mode 100755",
            "old mode 100644",
            "new mode 100755",
            "similarity index 999999999999999999999999%",
            "similarity index -50%",
            "rename from a/old.kt",
            "rename to b/new.kt",
            "copy from a/src.kt",
            "copy to b/dst.kt",
            "Binary files a/img.png and b/img.png differ",
            "GIT binary patch",
            "literal 99999999999",
            "@@ -1,3 +1,4 @@ section heading",
            "@@ -999999999999,2147483647 +999999999999,2147483647 @@",
            "@@ -0,0 +1,999999999 @@",
            "@@ -1 +1 @@",
            "@@ -1, +1, @@",
            "@@ -- -1 +1 @@",
            "@@ -1,2 +1,2 @@",
            "-old line",
            "+new line",
            " context line",
            "+",
            "-",
            " ",
            "",
            "\\ No newline at end of file",
            "\\ No newline at end of file weird",
            "\u0000\u0001binary\u0002",
            "some random garbage line with \uD83D lone surrogate",
        )
        val cases = mutableListOf(
            "",
            "   \n \t\n",
            "diff --git a/a.kt b/a.kt\n@@ -1,2 +1,2 @@\n-a\n+b\n\\ No newline at end of file\n" +
                "diff --git a/b.kt b/b.kt\n@@ -1 +1 @@\n-x\n+y",
            "--- a/x\n+++ b/x\n@@ -2147483647,2147483647 +2147483647,2147483647 @@\n" +
                (1..25).joinToString("\n") { "+line$it" },
            "diff --git a/x b/x\nGIT binary patch\n" + (1..200).joinToString("\n") { "literal $it" },
            "@@ -1,1 +1,1 @@\n+truncated without header",
            "--- a/only-old\n@@ -1,1 +1,1 @@\n-old",
            "diff --git a/x b/x\n@@ -1,1 +1,1 @@\n\\ No newline at end of file",
            "--- \"a/broken\\q\\777\\\"\n+++ \"b/broken\\x\"\n@@ -1 +1 @@\n-a\n+b",
        )

        repeat(140) { iteration ->
            val builder = StringBuilder()
            val lineCount = 1 + random.nextInt(10)
            for (lineIndex in 0 until lineCount) {
                if (lineIndex > 0) builder.append(if (random.nextInt(10) == 0) "\r\n" else "\n")
                if (random.nextInt(8) == 0) {
                    val randomLength = random.nextInt(120)
                    repeat(randomLength) {
                        builder.append((32 + random.nextInt(95)).toChar())
                    }
                } else {
                    builder.append(fragments[random.nextInt(fragments.size)])
                }
            }
            cases += builder.toString()
        }

        for ((index, diff) in cases.withIndex()) {
            val parsed = try {
                UnifiedDiffParser.parse(diff)
            } catch (error: Throwable) {
                fail("UnifiedDiffParser.parse threw on case $index: $error")
                return
            }
            assertEquals("case $index raw preservation", diff, parsed.raw)
            for (file in parsed.files) {
                file.displayPath
                file.additions
                file.deletions
                file.changedLines
                for (hunk in file.hunks) {
                    assertTrue("case $index oldCount", hunk.oldCount >= 0)
                    assertTrue("case $index newCount", hunk.newCount >= 0)
                    hunk.header
                    hunk.additions
                    hunk.deletions
                    for (line in hunk.lines) {
                        line.content
                        line.kind
                    }
                }
            }
            assertNotNull(buildSideBySideRows(parsed))
        }
    }

    // ── 3. Log stream analyzer ───────────────────────────────────────────────

    @Test
    fun logStreamAnalyzerSurvivesMalformedJsonBadRegexAndFlood() {
        val clockMs = 1_700_000_000_000L
        val analyzer = SpatialLogStreamAnalyzer(clock = { clockMs })
        val malformedLines = listOf(
            "{",
            "}",
            "{}",
            "{\"msg\":\"unterminated",
            "{\"level\":\"ERROR\",\"msg\":\"bad \\uZZZZ escape\"}",
            "{\"a\":}",
            "{\"nested\":" + "[".repeat(300) + "]}",
            "{\"deep\":" + "{\"a\":".repeat(120) + "1" + "}".repeat(120) + "}",
            "{\"ts\":1e999999,\"level\":\"ERROR\",\"msg\":\"huge\"}",
            "99-99 99:99:99.999 9999999999 9999999999 E Tag: invalid date",
            "{\"level\":\"ERROR\",\"msg\":\"boom\",\"stack\":\"java.lang.IllegalStateException: x\\n\\tat a.b(C.java:1)\"}",
            "not json at all \u0000 \uD83D",
            "\u0007\u0008\u001B[31mred",
        )
        for ((index, line) in malformedLines.withIndex()) {
            val entry = try {
                analyzer.ingestLine(line, clockMs)
            } catch (error: Throwable) {
                fail("ingestLine threw on malformed line #$index: $error")
                return
            }
            assertNotNull("expected parsed fallback entry for line #$index", entry)
        }

        // Invalid regex queries must surface queryError instead of throwing.
        for (pattern in listOf("(", "[", "*", "\\", "[z-a]", "(?<bad")) {
            try {
                analyzer.setQuery(pattern, LogQueryMode.REGEX)
            } catch (error: Throwable) {
                fail("setQuery('$pattern') threw $error")
                return
            }
            assertNotNull("expected queryError for '$pattern'", analyzer.state.value.queryError)
            analyzer.ingestLine("line after regex error $pattern", clockMs)
        }

        // Catastrophic-shaped regex on short inputs completes cleanly.
        val regexAnalyzer = SpatialLogStreamAnalyzer(capacity = 64, clock = { clockMs })
        repeat(24) { index ->
            regexAnalyzer.ingestLine("aaaaab $index", clockMs + index)
        }
        regexAnalyzer.setQuery("(a+)+$", LogQueryMode.REGEX)
        assertNull(regexAnalyzer.state.value.queryError)
        assertTrue(regexAnalyzer.state.value.entries.size <= 64)

        // 6,000-line burst flood into the default 5,000-entry ring buffer.
        val floodAnalyzer = SpatialLogStreamAnalyzer(clock = { clockMs })
        val flood = StringBuilder()
        for (index in 0 until 6_000) {
            if (index > 0) flood.append('\n')
            if (index % 10 == 0) {
                flood.append("{\"a\":}")
            } else {
                flood.append("flood line ").append(index)
            }
        }
        val stored = try {
            floodAnalyzer.ingestLines(flood.toString(), clockMs)
        } catch (error: Throwable) {
            fail("ingestLines threw on 6,000-line flood: $error")
            return
        }
        assertEquals(6_000, stored.size)
        val state = floodAnalyzer.state.value
        assertEquals(5_000, floodAnalyzer.capacity)
        assertEquals(5_000, state.bufferedCount)
        assertEquals(5_000, state.entries.size)
        assertEquals(6_000L, state.totalIngested)
        assertEquals(1_000L, state.totalDropped)
        assertEquals(1_001L, state.entries.first().id)
        assertEquals(6_000L, state.entries.last().id)
        assertTrue(state.entries.all { it.raw.isNotEmpty() })

        // Exports stay bounded and safe.
        assertTrue(floodAnalyzer.exportFiltered().isNotEmpty())
        assertTrue(floodAnalyzer.exportAll().isNotEmpty())

        // Ad-hoc filter copy with a query is also safe.
        val withFilter = try {
            floodAnalyzer.exportWithFilter(
                LogFilter(minSeverity = com.bloodaura.workspace.devtools.LogSeverity.ERROR),
            )
        } catch (error: Throwable) {
            fail("exportWithFilter threw: $error")
            return
        }
        assertTrue(withFilter.isEmpty())
    }

    // ── 4. Calendar .ics parser & HUD engine ─────────────────────────────────

    @Test
    fun icsCalendarParserSurvivesTruncatedInvalidAndFoldedInput() {
        val parser = IcsCalendarParser(defaultZone = ZoneId.of("UTC"))
        val now = 1_700_000_000_000L

        val folded = buildString {
            append("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n")
            append("UID:folded-1\r\n")
            append("SUMMARY:Long ")
            repeat(1_500) { append("\r\n continued") }
            append("\r\nDTSTART:20260101T120000Z\r\nDTEND:20260101T130000Z\r\nEND:VEVENT\r\nEND:VCALENDAR")
        }
        val foldedResult = try {
            parser.parseResult(folded)
        } catch (error: Throwable) {
            fail("IcsCalendarParser threw on folded input: $error")
            return
        }
        assertEquals(1, foldedResult.events.size)
        assertTrue(foldedResult.events[0].summary.startsWith("Long"))
        assertTrue(foldedResult.events[0].summary.length > 5_000)

        val truncated = """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:truncated
            SUMMARY:No end marker
            DTSTART:20260101T100000Z
        """.trimIndent()
        val truncatedResult = parser.parseResult(truncated)
        assertTrue(truncatedResult.events.isEmpty())
        assertTrue(truncatedResult.warnings.any { it.contains("Unterminated") })

        val invalidDates = """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:bad-date
            SUMMARY:Invalid start
            DTSTART:20260230T250000Z
            END:VEVENT
            BEGIN:VEVENT
            UID:bad-date-only
            SUMMARY:Invalid date only
            DTSTART;VALUE=DATE:20241399
            END:VEVENT
            BEGIN:VEVENT
            UID:bad-end
            SUMMARY:End before start
            DTSTART:20260101T120000Z
            DTEND:20250101T120000Z
            END:VEVENT
            BEGIN:VEVENT
            UID:bad-duration
            SUMMARY:Negative duration
            DTSTART:20260101T120000Z
            DURATION:-PT5H
            END:VEVENT
            BEGIN:VEVENT
            UID:weird-params
            SUMMARY:Quoted; params\, with escapes
            DTSTART;TZID="Mars/Olympus_Mons":20260101T120000
            ATTENDEE;CN="A, B":mailto:test@example.com
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val invalidResult = try {
            parser.parseResult(invalidDates)
        } catch (error: Throwable) {
            fail("IcsCalendarParser threw on invalid dates: $error")
            return
        }
        assertEquals(3, invalidResult.events.size)
        assertTrue(invalidResult.warnings.isNotEmpty())
        assertTrue(invalidResult.events.any { it.uid == "bad-end" && it.endMillis == it.startMillis })

        val random = Random(0x1C5F0L)
        val lineTokens = listOf(
            "BEGIN:VCALENDAR", "END:VCALENDAR", "BEGIN:VEVENT", "END:VEVENT",
            "BEGIN:VALARM", "END:VALARM",
            "UID:", "SUMMARY:", "DESCRIPTION:", "LOCATION:", "URL:",
            "DTSTART:", "DTEND:", "DURATION:", "STATUS:", "ATTENDEE:",
            "DTSTART;VALUE=DATE:", "DTSTART;TZID=\"Mars/Olympus_Mons\":",
            "ATTENDEE;CN=\"A, B\":mailto:a@b.c",
            "DESCRIPTION;LANGUAGE=en:",
            ":", ";", "\"", "\\", "\u0000", "X-FOLDED:",
            "SUMMARY:hello\\, world\\nnext",
            "DURATION:P99999999999999999999W",
            "STATUS:CANCELLED",
        )
        val values = listOf(
            "20260101T120000Z", "20260101T120000", "20260101", "20260230T250000Z",
            "20241399", "99999999T999999", "", "P1DT2H", "-PT5H",
            "P99999999999999999999W", "mailto:a@b.c", "https://meet.google.com/abc-defg-hij",
            "CONFIRMED", "CANCELLED", "hello\\, world\\; \\n", "\"quoted:value\"", ";;;::",
        )
        val hostileDocs = mutableListOf<String>()
        repeat(160) {
            val builder = StringBuilder()
            val lineCount = 1 + random.nextInt(14)
            repeat(lineCount) { lineIndex ->
                if (lineIndex > 0) builder.append(if (random.nextBoolean()) "\r\n" else "\n")
                if (random.nextInt(5) == 0) builder.append(' ')
                val base = lineTokens[random.nextInt(lineTokens.size)]
                builder.append(base)
                if (base.endsWith(":")) {
                    if (random.nextInt(3) != 0) builder.append(values[random.nextInt(values.size)])
                } else if (random.nextInt(6) == 0) {
                    builder.append(values[random.nextInt(values.size)])
                }
            }
            hostileDocs += builder.toString()
        }

        for ((index, ics) in hostileDocs.withIndex()) {
            val result = try {
                parser.parseResult(ics)
            } catch (error: Throwable) {
                fail("IcsCalendarParser threw on hostile case $index: $error")
                return
            }
            for (event in result.events) {
                event.durationMillis
                event.durationMinutes
                event.isBusy
                event.joinAction
            }
            result.warnings.forEach { warning -> assertTrue(warning.isNotEmpty()) }
        }

        val engine = SpatialCalendarHudEngine(clock = { now }, zoneId = ZoneId.of("UTC"))
        val engineResult = try {
            engine.importIcs(folded, now)
            for (ics in hostileDocs.take(80)) {
                engine.importIcs(ics, now)
            }
            engine.refresh(now)
        } catch (error: Throwable) {
            fail("SpatialCalendarHudEngine threw on hostile ICS: $error")
            return
        }
        assertTrue(engineResult.events.isNotEmpty())
        assertNotNull(engineResult.timeline)
        assertTrue(engine.state.value.importedEventCount >= 1)
    }

    // ── 5. Markdown parser + paginator ───────────────────────────────────────

    @Test
    fun markdownParserAndPaginatorSurvivePathologicalStructure() {
        val deepBlockquotes = (1..250).joinToString("\n") { depth ->
            ">".repeat(depth) + " deep quote $depth"
        }
        val unclosedFence = "```kotlin\n" + (1..150).joinToString("\n") { index ->
            "    val value$index = $index"
        }
        val manyHeadings = (1..120).joinToString("\n") { index ->
            "#".repeat((index % 6) + 1) + " Heading $index"
        }
        val malformedHeadings = (1..40).joinToString("\n") { index ->
            "#".repeat(7 + index) + " not a heading $index"
        }
        val longUnbrokenToken = "a".repeat(4_000)
        val pathologicalInline = listOf(
            "*".repeat(400),
            "`".repeat(300),
            "[" + "x".repeat(600) + "](" + "y".repeat(600) + ")",
            "> > > > nested quotes",
            "~~~",
            "````",
            "---",
            "***",
            "___",
            " \t\u0000 \uD83D",
            "    " + "b".repeat(2_000),
        ).joinToString("\n")

        val documents = listOf(
            "deep blockquotes" to deepBlockquotes,
            "unclosed fence" to unclosedFence,
            "many headings" to manyHeadings,
            "malformed headings" to malformedHeadings,
            "long unbroken token" to longUnbrokenToken,
            "pathological inline" to pathologicalInline,
            "combined" to listOf(
                manyHeadings,
                deepBlockquotes,
                malformedHeadings,
                longUnbrokenToken,
                pathologicalInline,
                unclosedFence,
            ).joinToString("\n\n"),
        )

        for ((name, markdown) in documents) {
            val parsed = try {
                MarkdownDocumentParser.parse(markdown)
            } catch (error: Throwable) {
                fail("MarkdownDocumentParser.parse threw on '$name': $error")
                return
            }
            assertTrue(parsed.plainText.isNotEmpty())
            assertTrue(parsed.wordCount >= 1)
            assertTrue(parsed.characterCount > 0)
            if (name == "many headings") {
                assertTrue("expected TOC entries for headings", parsed.toc.isNotEmpty())
            }
            val paginated = try {
                SpatialPaginator.paginate(parsed)
            } catch (error: Throwable) {
                fail("SpatialPaginator.paginate threw on '$name': $error")
                return
            }
            assertTrue("'$name' should produce at least one page", paginated.pageCount >= 1)
            assertTrue("'$name' produced runaway pagination: ${paginated.pageCount}", paginated.pageCount < 5_000)
            assertTrue(
                "'$name' page line limit exceeded",
                paginated.pages.all { it.lines.size <= paginated.layout.linesPerPage },
            )
            for (page in paginated.pages) {
                page.plainText
                page.searchableText
                page.wordCount
            }
            assertNotNull(paginated.plainText)
            if (parsed.toc.isNotEmpty()) {
                paginated.pageForAnchor(parsed.toc.first().anchor)
            }
        }

        val engine = SpatialDocumentReaderEngine()
        val engineMarkdown = documents.last().second
        try {
            engine.loadMarkdown(engineMarkdown)
        } catch (error: Throwable) {
            fail("SpatialDocumentReaderEngine.loadMarkdown threw: $error")
            return
        }
        val state = engine.state.value
        assertTrue(state.hasDocument)
        assertTrue(state.pageCount >= 1)
        assertTrue(state.currentPageIndex in 0 until state.pageCount)
        repeat(5) { engine.nextPage() }
        assertTrue(engine.state.value.currentPageIndex in 0 until engine.state.value.pageCount)
        repeat(20) { engine.previousPage() }
        assertEquals(0, engine.state.value.currentPageIndex)
    }

    // ── 6. Math expression evaluator ─────────────────────────────────────────

    @Test
    fun mathExpressionEvaluatorReturnsCleanErrorsForHostileInput() {
        val evaluator = MathExpressionEvaluator()

        fun expectError(expression: String, expected: MathErrorCode) {
            val result = try {
                evaluator.evaluateResult(expression)
            } catch (error: Throwable) {
                fail("evaluateResult('$expression') threw $error")
                return
            }
            assertFalse("expected failure for '$expression'", result.isSuccess)
            assertEquals("error code for '$expression'", expected, result.errorCode)
            assertNotNull("error message for '$expression'", result.errorMessage)

            val thrown = try {
                evaluator.evaluate(expression)
                null
            } catch (error: Throwable) {
                error
            }
            assertTrue(
                "expected MathEvaluationException for '$expression' but got $thrown",
                thrown is MathEvaluationException,
            )
            if (thrown is MathEvaluationException) {
                assertEquals("thrown code for '$expression'", expected, thrown.code)
            }
        }

        expectError("1/0", MathErrorCode.DIVISION_BY_ZERO)
        expectError("1 % 0", MathErrorCode.DIVISION_BY_ZERO)
        expectError("0^-1", MathErrorCode.DIVISION_BY_ZERO)
        expectError("pow(0, -2)", MathErrorCode.DIVISION_BY_ZERO)
        expectError("1000!", MathErrorCode.OVERFLOW)
        expectError("171!", MathErrorCode.OVERFLOW)
        expectError("fact(1000)", MathErrorCode.OVERFLOW)
        expectError("1e999999", MathErrorCode.OVERFLOW)
        expectError("1e308 * 10", MathErrorCode.OVERFLOW)
        expectError("sqrt(-4)", MathErrorCode.DOMAIN_ERROR)
        expectError("ln(0)", MathErrorCode.DOMAIN_ERROR)
        expectError("log2(-1)", MathErrorCode.DOMAIN_ERROR)
        expectError("asin(2)", MathErrorCode.DOMAIN_ERROR)
        expectError("(-1)!", MathErrorCode.DOMAIN_ERROR)
        expectError("fact(-1)", MathErrorCode.DOMAIN_ERROR)
        expectError("fact(2.5)", MathErrorCode.DOMAIN_ERROR)
        expectError("foo(1)", MathErrorCode.UNKNOWN_FUNCTION)
        expectError("bar", MathErrorCode.UNKNOWN_IDENTIFIER)
        expectError("1 @ 2", MathErrorCode.SYNTAX_ERROR)
        expectError("$", MathErrorCode.SYNTAX_ERROR)
        expectError("1.2.3", MathErrorCode.SYNTAX_ERROR)
        expectError("((1 + 2)", MathErrorCode.UNBALANCED_PARENTHESES)
        expectError("1 + 2)", MathErrorCode.UNBALANCED_PARENTHESES)
        expectError("", MathErrorCode.EMPTY_EXPRESSION)
        expectError("   ", MathErrorCode.EMPTY_EXPRESSION)

        // Deeply nested parentheses hit the nesting limit cleanly.
        expectError(
            "(".repeat(200) + "1" + ")".repeat(200),
            MathErrorCode.LIMIT_EXCEEDED,
        )
        expectError(
            "(".repeat(3_000) + "1",
            MathErrorCode.LIMIT_EXCEEDED,
        )
        expectError(
            "-".repeat(200) + "1",
            MathErrorCode.LIMIT_EXCEEDED,
        )

        // A depth inside the limit still evaluates correctly.
        val okDepthResult = evaluator.evaluateResult("(".repeat(100) + "1" + ")".repeat(100))
        assertTrue(okDepthResult.isSuccess)
        assertEquals(1.0, okDepthResult.value ?: Double.NaN, 0.0)

        // Seeded random expression fuzz.
        val random = Random(0xAA7F00DL)
        val alphabet = "0123456789+-*/%^()!., abcdefxyzπτφ×÷−√∞"
        repeat(350) { index ->
            val length = if (index % 7 == 0) 0 else random.nextInt(90)
            val expression = buildString(length) {
                repeat(length) {
                    append(alphabet[random.nextInt(alphabet.length)])
                }
            }
            val result = try {
                evaluator.evaluateResult(expression)
            } catch (error: Throwable) {
                fail("evaluateResult threw on random expression #$index '$expression': $error")
                return
            }
            if (result.isSuccess) {
                val value = result.value
                assertNotNull(value)
                assertTrue("non-finite success for '$expression'", value!!.isFinite())
                assertNull(result.errorCode)
            } else {
                assertNotNull("missing error code for '$expression'", result.errorCode)
            }
        }
    }

    // ── 7. IATA BCBP boarding pass parser ────────────────────────────────────

    @Test
    fun bcbpBoardingPassParserSurvivesCorruptedRandomScans() {
        assertNull(BcbpBoardingPassParser.parse(null))
        assertNull(BcbpBoardingPassParser.parse(""))
        assertNull(BcbpBoardingPassParser.parse("   "))
        assertNull(BcbpBoardingPassParser.parse("M"))
        assertNull(BcbpBoardingPassParser.parse("X1" + "A".repeat(80)))

        val minimal = BcbpBoardingPassParser.parse("M1")
        assertNotNull(minimal)
        assertNull(minimal!!.origin)
        assertNull(minimal.seat)
        assertNull(minimal.passengerName)

        val random = Random(0xBCB91L)
        val exotic = charArrayOf(' ', '/', '-', '.', ':', ';', '"', '\\', '\u0000', '\uFFFF', '\uD83D')
        val prefixes = arrayOf("", "M1", "m1", "M1 ", "M", "1", "M1DESMARAIS/LUC", "M1\u0000")
        repeat(700) { iteration ->
            val length = if (iteration < 150) random.nextInt(10) else random.nextInt(140)
            val builder = StringBuilder(length + 12)
            if (random.nextInt(3) == 0) builder.append(prefixes[random.nextInt(prefixes.size)])
            repeat(length) {
                when (random.nextInt(12)) {
                    0 -> builder.append(random.nextInt(0x20).toChar())
                    1 -> builder.append((0x7F + random.nextInt(0x200)).toChar())
                    2 -> builder.append('M')
                    3 -> builder.append('1')
                    4 -> builder.append('0' + random.nextInt(10))
                    5 -> builder.append('A' + random.nextInt(26))
                    6 -> builder.append('a' + random.nextInt(26))
                    7 -> builder.append(exotic[random.nextInt(exotic.size)])
                    else -> builder.append((32 + random.nextInt(95)).toChar())
                }
            }
            val raw = builder.toString()
            val parsed = try {
                BcbpBoardingPassParser.parse(raw)
            } catch (error: Throwable) {
                fail("BcbpBoardingPassParser.parse threw on case $iteration: $error")
                return
            }
            if (parsed != null) {
                assertEquals("M1", parsed.format)
                assertEquals(raw.trim(), parsed.raw)
                parsed.passengerName
                parsed.route
                parsed.flightLabel
                parsed.isComplete
                parsed.julianDay?.let { assertTrue("julianDay=$it", it in 1..366) }
                parsed.flightNumber?.let { assertTrue("flightNumber=$it", it > 0) }
                parsed.checkInSequence?.let { assertTrue("sequence=$it", it > 0) }
            }
        }
    }
}
