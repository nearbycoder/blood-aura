package com.bloodaura.workspace.devtools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression and performance tests for [AnsiTerminalBuffer].
 *
 * Covers Int.MAX_VALUE CSI motion/scroll overflow immunity, a 50k-character
 * ANSI color burst, and bounded circular scrollback invariants.
 */
class AnsiTerminalBufferPerfTest {

    private fun assertCursorWithinBounds(buffer: AnsiTerminalBuffer, label: String) {
        assertTrue(
            "$label cursorRow=${buffer.cursorRow} must stay within 0 until ${buffer.rows}",
            buffer.cursorRow in 0 until buffer.rows,
        )
        assertTrue(
            "$label cursorColumn=${buffer.cursorColumn} must stay within 0 until ${buffer.columns}",
            buffer.cursorColumn in 0 until buffer.columns,
        )
    }

    @Test
    fun csiIntMaxMotionAndPositionClampWithoutOverflow() {
        val columns = 12
        val rows = 6
        val max = "2147483647"
        val buffer = AnsiTerminalBuffer(
            columns = columns,
            rows = rows,
            scrollbackLimit = 16,
            tabSize = 8,
        )

        buffer.feed("\u001B[${max}B")
        assertEquals(rows - 1, buffer.cursorRow)
        assertEquals(0, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max down")

        buffer.feed("\u001B[${max}A")
        assertEquals(0, buffer.cursorRow)
        assertEquals(0, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max up")

        buffer.feed("\u001B[${max}C")
        assertEquals(0, buffer.cursorRow)
        assertEquals(columns - 1, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max forward")

        buffer.feed("\u001B[${max}D")
        assertEquals(0, buffer.cursorRow)
        assertEquals(0, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max backward")

        buffer.feed("\u001B[${max};${max}H")
        assertEquals(rows - 1, buffer.cursorRow)
        assertEquals(columns - 1, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max H")

        buffer.feed("\u001B[${max};${max}f")
        assertEquals(rows - 1, buffer.cursorRow)
        assertEquals(columns - 1, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max f")

        buffer.feed("\u001B[${max}G")
        assertEquals(columns - 1, buffer.cursorColumn)
        buffer.feed("\u001B[${max}`")
        assertEquals(columns - 1, buffer.cursorColumn)
        buffer.feed("\u001B[${max}d")
        assertEquals(rows - 1, buffer.cursorRow)
        assertCursorWithinBounds(buffer, "max G/d")

        buffer.feed("\u001B[1;1H\u001B[${max}E")
        assertEquals(rows - 1, buffer.cursorRow)
        assertEquals(0, buffer.cursorColumn)
        buffer.feed("\u001B[${max}F")
        assertEquals(0, buffer.cursorRow)
        assertEquals(0, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max E/F")

        buffer.feed("\u001B[3;4H\u001B[${max}A")
        assertEquals(0, buffer.cursorRow)
        assertEquals(3, buffer.cursorColumn)
        buffer.feed("\u001B[${max}D")
        assertEquals(0, buffer.cursorColumn)
        assertCursorWithinBounds(buffer, "max from interior")

        // Values beyond Int range and negative values must also remain safe.
        buffer.feed("\u001B[-2147483648A\u001B[2147483648B\u001B[999999999999999999999C")
        assertCursorWithinBounds(buffer, "non-int params")
    }

    @Test
    fun csiIntMaxScrollAndEraseCountsStayBoundedAndFast() {
        val columns = 8
        val rows = 4
        val limit = 8
        val max = "2147483647"
        val buffer = AnsiTerminalBuffer(
            columns = columns,
            rows = rows,
            scrollbackLimit = limit,
            tabSize = 8,
        )

        val started = System.nanoTime()

        buffer.feed("a\r\nb\r\nc\r\nd")
        buffer.feed("\u001B[${max}S")
        assertCursorWithinBounds(buffer, "max S")
        assertEquals(rows, buffer.scrollbackSize)
        assertEquals(listOf("a", "b", "c", "d"), buffer.scrollbackLines())
        assertTrue(buffer.trimmedVisibleLines().all { it.isEmpty() })

        buffer.feed("\u001B[${max}T")
        assertCursorWithinBounds(buffer, "max T")
        assertEquals(rows, buffer.scrollbackSize)
        assertTrue(buffer.trimmedVisibleLines().all { it.isEmpty() })

        buffer.feed("\u001B[1;1Habcdefgh\u001B[1;3H\u001B[${max}X")
        assertEquals("ab      ", buffer.rowText(0))

        buffer.feed("\u001B[1;1Habcdefgh\u001B[1;1H\u001B[${max}@")
        assertEquals("        ", buffer.rowText(0))

        buffer.feed("\u001B[1;1Habcdefgh\u001B[1;1H\u001B[${max}P")
        assertEquals("        ", buffer.rowText(0))

        buffer.reset()
        buffer.feed("a\r\nb\r\nc\r\nd\u001B[2;1H\u001B[${max}L")
        assertEquals("a", buffer.rowText(0).trimEnd())
        assertTrue(buffer.rowText(1).isBlank())
        assertTrue(buffer.rowText(2).isBlank())
        assertTrue(buffer.rowText(3).isBlank())
        assertCursorWithinBounds(buffer, "max L")

        buffer.reset()
        buffer.feed("a\r\nb\r\nc\r\nd\u001B[1;1H\u001B[${max}M")
        assertTrue(buffer.trimmedVisibleLines().all { it.isEmpty() })
        assertCursorWithinBounds(buffer, "max M")

        buffer.feed("x\u001B[${max}b")
        assertCursorWithinBounds(buffer, "max b repeat")

        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertTrue("Int.MAX_VALUE CSI handling took ${elapsedMs}ms", elapsedMs < 3_000L)
    }

    @Test
    fun fiftyThousandCharAnsiBurstStaysBoundedAndFast() {
        val columns = 80
        val rows = 24
        val scrollbackLimit = 256
        val buffer = AnsiTerminalBuffer(
            columns = columns,
            rows = rows,
            scrollbackLimit = scrollbackLimit,
            tabSize = 8,
        )

        val builder = StringBuilder(50_000)
        var line = 0
        while (builder.length < 50_000) {
            val color = 30 + (line % 8)
            builder.append("\u001B[").append(color).append('m')
            builder.append("line-").append(line).append(": ")
            builder.append("The quick brown fox jumps over the lazy dog")
            if (line % 5 == 0) builder.append("\u001B[1;4m")
            if (line % 7 == 0) builder.append("\u001B[0m")
            builder.append("\r\n")
            line += 1
        }
        builder.setLength(50_000)
        val payload = builder.toString()
        assertEquals(50_000, payload.length)

        val started = System.nanoTime()
        buffer.feed(payload)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("50k ANSI burst took ${elapsedMs}ms", elapsedMs < 5_000L)
        assertCursorWithinBounds(buffer, "50k burst")
        assertEquals(rows, buffer.visibleLines().size)
        assertTrue(buffer.visibleLines().all { it.length == columns })
        assertTrue(buffer.scrollbackSize <= scrollbackLimit)
        assertTrue(buffer.scrollbackLines().all { it.length <= columns })
    }

    @Test
    fun scrollbackRingCapInvarianceAndContentPreservation() {
        val columns = 20
        val rows = 3
        val limit = 10
        val buffer = AnsiTerminalBuffer(
            columns = columns,
            rows = rows,
            scrollbackLimit = limit,
            tabSize = 8,
        )

        val totalLines = 200
        for (line in 0 until totalLines) {
            buffer.feed("line-$line\r\n")
            assertTrue(
                "scrollback exceeded cap at line $line: ${buffer.scrollbackSize}",
                buffer.scrollbackSize <= limit,
            )
        }

        assertEquals(limit, buffer.scrollbackSize)
        assertTrue(buffer.isScrollbackAtCapacity)
        assertEquals((188..197).map { "line-$it" }, buffer.scrollbackLines())
        assertEquals(listOf("line-198", "line-199", ""), buffer.trimmedVisibleLines())
        assertEquals('l', buffer.scrollbackCellAt(0, 0).char)
        assertEquals('8', buffer.scrollbackCellAt(0, 6).char)

        buffer.clearScrollback()
        assertEquals(0, buffer.scrollbackSize)
        assertFalse(buffer.isScrollbackAtCapacity)

        for (line in 0 until 25) {
            buffer.feed("more-$line\r\n")
        }
        assertEquals(limit, buffer.scrollbackSize)
        assertTrue(buffer.isScrollbackAtCapacity)
        assertEquals((13..22).map { "more-$it" }, buffer.scrollbackLines())
        assertEquals(listOf("more-23", "more-24", ""), buffer.trimmedVisibleLines())

        val single = AnsiTerminalBuffer(
            columns = 12,
            rows = 2,
            scrollbackLimit = 1,
            tabSize = 8,
        )
        for (line in 0 until 10) {
            single.feed("s$line\r\n")
        }
        assertEquals(1, single.scrollbackSize)
        assertTrue(single.isScrollbackAtCapacity)
        assertEquals(listOf("s8"), single.scrollbackLines())

        val styled = AnsiTerminalBuffer(
            columns = 8,
            rows = 1,
            scrollbackLimit = 3,
            tabSize = 8,
        )
        for (line in 0 until 5) {
            styled.feed("\u001B[31mR$line\u001B[0m\r\n")
        }
        assertEquals(3, styled.scrollbackSize)
        assertEquals(listOf("R2", "R3", "R4"), styled.scrollbackLines())
        assertEquals(TerminalColor.Indexed(1), styled.scrollbackCellAt(0, 0).style.foreground)
    }
}
