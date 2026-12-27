package com.bloodaura.workspace.devtools

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialTerminalEmulatorTest {

    private fun buffer(
        columns: Int = 10,
        rows: Int = 3,
        scrollback: Int = 100,
        tabSize: Int = 8,
    ): AnsiTerminalBuffer = AnsiTerminalBuffer(
        columns = columns,
        rows = rows,
        scrollbackLimit = scrollback,
        tabSize = tabSize,
    )

    private fun pos(row: Int, column: Int) = TerminalPosition(row, column)

    private class MuxHarness(
        columns: Int = 20,
        rows: Int = 5,
        scrollback: Int = 50,
        historyLimit: Int = 100,
    ) {
        private var tabCounter = 0
        private var paneCounter = 0

        val mux = SpatialTerminalMultiplexer(
            defaultColumns = columns,
            defaultRows = rows,
            scrollbackLimit = scrollback,
            historyLimit = historyLimit,
            tabIdGenerator = { "tab-${++tabCounter}" },
            paneIdGenerator = { "pane-${++paneCounter}" },
        )
    }

    private fun profile(
        id: String = "profile-1",
        label: String = "Production",
        host: String = "server.example.com",
        port: Int = SshHostProfile.DEFAULT_SSH_PORT,
        username: String = "aura",
        authMethod: SshAuthMethod = SshAuthMethod.ED25519_KEY,
        keepAliveIntervalSeconds: Int = SshHostProfile.DEFAULT_KEEPALIVE_SECONDS,
        startupCommand: String? = null,
        jumpHost: SshJumpHost? = null,
        keyReference: String? = null,
    ): SshHostProfile = SshHostProfile(
        id = id,
        label = label,
        host = host,
        port = port,
        username = username,
        authMethod = authMethod,
        keepAliveIntervalSeconds = keepAliveIntervalSeconds,
        startupCommand = startupCommand,
        jumpHost = jumpHost,
        keyReference = keyReference,
    )

    // ── Grid, printing & control characters ──────────────────────────────────

    @Test
    fun defaultGridIs120x36With2000LineScrollback() {
        val terminal = AnsiTerminalBuffer()

        assertEquals(120, terminal.columns)
        assertEquals(36, terminal.rows)
        assertEquals(2000, terminal.scrollbackLimit)
        assertEquals(8, terminal.tabSize)
        assertEquals(0, terminal.scrollbackSize)
        assertEquals(0, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)
        assertFalse(terminal.wrapPending)
        assertEquals(TerminalStyle.DEFAULT, terminal.currentStyle)
        assertNull(terminal.selection)
    }

    @Test
    fun printingWritesCellsAndAdvancesCursor() {
        val terminal = buffer()

        terminal.feed("abc")

        assertEquals("abc       ", terminal.rowText(0))
        assertEquals('a', terminal.cellAt(0, 0).char)
        assertEquals('b', terminal.cellAt(0, 1).char)
        assertEquals('c', terminal.cellAt(0, 2).char)
        assertEquals(0, terminal.cursorRow)
        assertEquals(3, terminal.cursorColumn)
    }

    @Test
    fun carriageReturnResetsColumnWithoutMovingRow() {
        val terminal = buffer()

        terminal.feed("abc\rX")

        assertEquals("Xbc       ", terminal.rowText(0))
        assertEquals(0, terminal.cursorRow)
        assertEquals(1, terminal.cursorColumn)
    }

    @Test
    fun newlineMovesDownKeepingColumn() {
        val terminal = buffer()

        terminal.feed("ab\ncd")

        assertEquals("ab        ", terminal.rowText(0))
        assertEquals("  cd      ", terminal.rowText(1))
        assertEquals(1, terminal.cursorRow)
        assertEquals(4, terminal.cursorColumn)
    }

    @Test
    fun backspaceMovesCursorLeftAndAllowsOverwrite() {
        val terminal = buffer()

        terminal.feed("abc\bX")

        assertEquals("abX       ", terminal.rowText(0))
        assertEquals(3, terminal.cursorColumn)
    }

    @Test
    fun backspaceAtColumnZeroIsClamped() {
        val terminal = buffer()

        terminal.feed("\b\b\bX")

        assertEquals("X         ", terminal.rowText(0))
        assertEquals(1, terminal.cursorColumn)
    }

    @Test
    fun tabAdvancesToNextEightColumnStopThenClamps() {
        val terminal = buffer(columns = 20, rows = 2)

        terminal.feed("a\tb")

        assertEquals('a', terminal.cellAt(0, 0).char)
        assertEquals('b', terminal.cellAt(0, 8).char)
        assertEquals(9, terminal.cursorColumn)

        terminal.feed("\t\t")

        assertEquals(19, terminal.cursorColumn)
    }

    @Test
    fun backspaceClearsPendingWrapWithoutMoving() {
        val terminal = buffer(columns = 5, rows = 2)
        terminal.feed("abcde")

        assertTrue(terminal.wrapPending)
        assertEquals(4, terminal.cursorColumn)

        terminal.feed("\b")

        assertFalse(terminal.wrapPending)
        assertEquals(4, terminal.cursorColumn)
        assertEquals("abcde", terminal.rowText(0).trimEnd())
    }

    @Test
    fun lineWrapIsDeferredUntilNextPrintableCharacter() {
        val terminal = buffer(columns = 5, rows = 2)

        terminal.feed("abcde")

        assertTrue(terminal.wrapPending)
        assertEquals(4, terminal.cursorColumn)
        assertEquals("     ", terminal.rowText(1))

        terminal.feed("f")

        assertFalse(terminal.wrapPending)
        assertEquals("abcde", terminal.rowText(0).trimEnd())
        assertEquals("f    ", terminal.rowText(1))
        assertEquals(1, terminal.cursorRow)
        assertEquals(1, terminal.cursorColumn)
    }

    @Test
    fun lineFeedAtBottomScrollsTopLineIntoScrollback() {
        val terminal = buffer(columns = 5, rows = 2, scrollback = 10)

        terminal.feed("one\r\ntwo\r\nthree")

        assertEquals(1, terminal.scrollbackSize)
        assertEquals(listOf("one"), terminal.scrollbackLines())
        assertEquals("two", terminal.rowText(0).trimEnd())
        assertEquals("three", terminal.rowText(1).trimEnd())
        assertEquals(1, terminal.cursorRow)
        assertEquals(4, terminal.cursorColumn)
        assertTrue(terminal.wrapPending)
    }

    @Test
    fun scrollbackLimitZeroStillScrollsButStoresNothing() {
        val terminal = buffer(columns = 5, rows = 2, scrollback = 0)

        terminal.feed("a\r\nb\r\nc")

        assertEquals(0, terminal.scrollbackSize)
        assertTrue(terminal.scrollbackLines().isEmpty())
        assertEquals("b", terminal.rowText(0).trimEnd())
        assertEquals("c", terminal.rowText(1).trimEnd())
    }

    @Test
    fun boundedScrollbackEvictsOldestLines() {
        val terminal = buffer(columns = 10, rows = 1, scrollback = 2)

        terminal.feed("l1\r\nl2\r\nl3\r\nl4\r\nl5")

        assertEquals(2, terminal.scrollbackSize)
        assertEquals(listOf("l3", "l4"), terminal.scrollbackLines())
        assertEquals("l5", terminal.rowText(0).trimEnd())
        assertTrue(terminal.isScrollbackAtCapacity)
    }

    @Test
    fun scrollbackRetainsCellStylesAndTrimsForDisplay() {
        val terminal = buffer(columns = 6, rows = 1, scrollback = 4)

        terminal.feed("\u001b[31mred\u001b[0m\r\nnext")

        assertEquals(listOf("red"), terminal.scrollbackLines())
        assertEquals(TerminalColor.Indexed(1), terminal.scrollbackCellAt(0, 0).style.foreground)
        assertEquals(TerminalStyle.DEFAULT, terminal.scrollbackCellAt(0, 3).style)
    }

    @Test
    fun clearScrollbackLeavesVisibleGridIntact() {
        val terminal = buffer(columns = 5, rows = 1, scrollback = 10)
        terminal.feed("a\r\nb\r\nc")
        assertEquals(2, terminal.scrollbackSize)

        terminal.clearScrollback()

        assertEquals(0, terminal.scrollbackSize)
        assertEquals("c", terminal.rowText(0).trimEnd())
    }

    @Test
    fun resetClearsGridScrollbackCursorStyleAndSelection() {
        val terminal = buffer(columns = 8, rows = 1, scrollback = 10)
        terminal.feed("\u001b[31;1mhello\r\nworld")
        terminal.selectRange(0, 0, 0, 2)
        terminal.feed("\u001b[2;3H")

        terminal.reset()

        assertTrue(terminal.scrollbackLines().isEmpty())
        assertEquals("        ", terminal.rowText(0))
        assertEquals(0, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)
        assertFalse(terminal.wrapPending)
        assertEquals(TerminalStyle.DEFAULT, terminal.currentStyle)
        assertNull(terminal.selection)

        terminal.feed("\u001b[32mok")
        assertEquals(TerminalColor.Indexed(2), terminal.cellAt(0, 0).style.foreground)
        assertEquals("ok", terminal.rowText(0).trimEnd())
    }

    // ── Cursor movement CSI ──────────────────────────────────────────────────

    @Test
    fun csiCursorPositionUsesOneBasedCoordinates() {
        val terminal = buffer(columns = 10, rows = 4)

        terminal.feed("\u001b[2;5H")

        assertEquals(1, terminal.cursorRow)
        assertEquals(4, terminal.cursorColumn)

        terminal.feed("X")
        assertEquals('X', terminal.cellAt(1, 4).char)
    }

    @Test
    fun csiCursorHomeAndDefaultParams() {
        val terminal = buffer(columns = 10, rows = 4)
        terminal.feed("hello\u001b[3;3H")

        terminal.feed("\u001b[H")
        assertEquals(0, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)

        terminal.feed("\u001b[3;6H\u001b[f")
        assertEquals(0, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)
    }

    @Test
    fun csiCursorMovementClampsToGridEdges() {
        val terminal = buffer(columns = 5, rows = 3)

        terminal.feed("\u001b[10;10H")
        assertEquals(2, terminal.cursorRow)
        assertEquals(4, terminal.cursorColumn)

        terminal.feed("\u001b[99A")
        assertEquals(0, terminal.cursorRow)

        terminal.feed("\u001b[99B")
        assertEquals(2, terminal.cursorRow)

        terminal.feed("\u001b[99D")
        assertEquals(0, terminal.cursorColumn)

        terminal.feed("\u001b[99C")
        assertEquals(4, terminal.cursorColumn)
    }

    @Test
    fun csiNextAndPreviousLineMoveRowsAndResetColumn() {
        val terminal = buffer(columns = 10, rows = 8)

        terminal.feed("\u001b[2;4H\u001b[2E")
        assertEquals(3, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)

        terminal.feed("\u001b[F")
        assertEquals(2, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)
    }

    @Test
    fun csiAbsoluteColumnAndRowMovement() {
        val terminal = buffer(columns = 10, rows = 5)

        terminal.feed("\u001b[4G")
        assertEquals(3, terminal.cursorColumn)

        terminal.feed("\u001b[3d")
        assertEquals(2, terminal.cursorRow)

        terminal.feed("\u001b[1;1H")
        assertEquals(0, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)
    }

    @Test
    fun cursorMovementClearsPendingWrap() {
        val terminal = buffer(columns = 5, rows = 2)
        terminal.feed("abcde")
        assertTrue(terminal.wrapPending)

        terminal.feed("\u001b[D")

        assertFalse(terminal.wrapPending)
        assertEquals(3, terminal.cursorColumn)
    }

    @Test
    fun csiSaveAndRestoreCursorAndStyle() {
        val terminal = buffer(columns = 10, rows = 4)

        terminal.feed("ab\u001b[31m\u001b[s\u001b[32mCD\u001b[uX")

        assertEquals("abXD", terminal.rowText(0).trimEnd())
        assertEquals(3, terminal.cursorColumn)
        assertEquals(TerminalColor.Indexed(1), terminal.cellAt(0, 2).style.foreground)
        assertEquals(TerminalColor.Indexed(2), terminal.cellAt(0, 3).style.foreground)
    }

    @Test
    fun escSevenAndEightSaveAndRestoreCursor() {
        val terminal = buffer(columns = 10, rows = 4)

        terminal.feed("\u001b[2;3H\u001b7\u001b[1;1H\u001b8Z")

        assertEquals('Z', terminal.cellAt(1, 2).char)
        assertEquals(1, terminal.cursorRow)
        assertEquals(3, terminal.cursorColumn)
    }

    @Test
    fun reverseIndexAtTopScrollsDown() {
        val terminal = buffer(columns = 5, rows = 3, scrollback = 10)
        terminal.feed("a\r\nb\r\nc")

        terminal.feed("\u001b[1;1H\u001bM")

        assertEquals("", terminal.rowText(0).trimEnd())
        assertEquals("a", terminal.rowText(1).trimEnd())
        assertEquals("b", terminal.rowText(2).trimEnd())
        assertEquals(0, terminal.cursorRow)
    }

    // ── Erase, insert & delete ───────────────────────────────────────────────

    @Test
    fun eraseDisplayMode2ClearsEntireScreen() {
        val terminal = buffer(columns = 10, rows = 3)
        terminal.feed("abc\r\ndef\u001b[2;2H")

        terminal.feed("\u001b[2J")

        assertEquals("          ", terminal.rowText(0))
        assertEquals("          ", terminal.rowText(1))
        assertEquals("          ", terminal.rowText(2))
        assertEquals(1, terminal.cursorRow)
        assertEquals(1, terminal.cursorColumn)
    }

    @Test
    fun eraseDisplayMode0ClearsFromCursorToEnd() {
        val terminal = buffer(columns = 10, rows = 3)
        terminal.feed("abc\r\ndef\u001b[1;2H")

        terminal.feed("\u001b[0J")

        assertEquals("a         ", terminal.rowText(0))
        assertEquals("          ", terminal.rowText(1))
        assertEquals(0, terminal.cursorRow)
        assertEquals(1, terminal.cursorColumn)
    }

    @Test
    fun eraseDisplayMode1ClearsFromStartThroughCursor() {
        val terminal = buffer(columns = 10, rows = 3)
        terminal.feed("abc\r\ndef\u001b[2;2H")

        terminal.feed("\u001b[1J")

        assertEquals("          ", terminal.rowText(0))
        assertEquals("  f       ", terminal.rowText(1))
        assertEquals(1, terminal.cursorRow)
        assertEquals(1, terminal.cursorColumn)
    }

    @Test
    fun eraseDisplayMode3ClearsOnlyScrollback() {
        val terminal = buffer(columns = 5, rows = 1, scrollback = 10)
        terminal.feed("a\r\nb\r\nc")
        assertEquals(2, terminal.scrollbackSize)

        terminal.feed("\u001b[3J")

        assertEquals(0, terminal.scrollbackSize)
        assertEquals("c", terminal.rowText(0).trimEnd())
    }

    @Test
    fun eraseLineMode0ClearsCursorToEndOfLine() {
        val terminal = buffer(columns = 6, rows = 2)
        terminal.feed("abcdef\u001b[3G")

        terminal.feed("\u001b[0K")

        assertEquals("ab    ", terminal.rowText(0))
        assertEquals(2, terminal.cursorColumn)
    }

    @Test
    fun eraseLineMode1ClearsStartToCursor() {
        val terminal = buffer(columns = 6, rows = 2)
        terminal.feed("abcdef\u001b[3G")

        terminal.feed("\u001b[1K")

        assertEquals("   def", terminal.rowText(0))
        assertEquals(2, terminal.cursorColumn)
    }

    @Test
    fun eraseLineMode2ClearsOnlyCurrentRow() {
        val terminal = buffer(columns = 6, rows = 3)
        terminal.feed("abcdef\r\nghijkl\u001b[2;1H")

        terminal.feed("\u001b[K")

        assertEquals("abcdef", terminal.rowText(0))
        assertEquals("      ", terminal.rowText(1))
        assertEquals(1, terminal.cursorRow)
        assertEquals(0, terminal.cursorColumn)
    }

    @Test
    fun eraseCharactersOnlyClearsCountCellsWithoutMovingCursor() {
        val terminal = buffer(columns = 10, rows = 2)
        terminal.feed("abcdef\u001b[3G")

        terminal.feed("\u001b[2X")

        assertEquals("ab  ef    ", terminal.rowText(0))
        assertEquals(2, terminal.cursorColumn)
    }

    @Test
    fun insertAndDeleteCharactersShiftRowContent() {
        val terminal = buffer(columns = 10, rows = 2)
        terminal.feed("abcdef\u001b[3G")

        terminal.feed("\u001b[2@")
        assertEquals("ab  cdef  ", terminal.rowText(0))

        terminal.feed("\u001b[2P")
        assertEquals("abcdef    ", terminal.rowText(0))
    }

    @Test
    fun insertAndDeleteLinesShiftRows() {
        val terminal = buffer(columns = 6, rows = 4)
        terminal.feed("a\r\nb\r\nc\r\nd\u001b[2;1H")

        terminal.feed("\u001b[L")
        assertEquals("a", terminal.rowText(0).trimEnd())
        assertEquals("", terminal.rowText(1).trimEnd())
        assertEquals("b", terminal.rowText(2).trimEnd())
        assertEquals("c", terminal.rowText(3).trimEnd())

        terminal.feed("\u001b[M")
        assertEquals("a", terminal.rowText(0).trimEnd())
        assertEquals("b", terminal.rowText(1).trimEnd())
        assertEquals("c", terminal.rowText(2).trimEnd())
        assertEquals("", terminal.rowText(3).trimEnd())
    }

    @Test
    fun csiScrollUpAndScrollDownMoveRows() {
        val terminal = buffer(columns = 5, rows = 3, scrollback = 10)
        terminal.feed("a\r\nb\r\nc\u001b[1;1H")

        terminal.feed("\u001b[S")
        assertEquals("b", terminal.rowText(0).trimEnd())
        assertEquals("c", terminal.rowText(1).trimEnd())
        assertEquals("", terminal.rowText(2).trimEnd())
        assertEquals(listOf("a"), terminal.scrollbackLines())

        terminal.feed("\u001b[T")
        assertEquals("", terminal.rowText(0).trimEnd())
        assertEquals("b", terminal.rowText(1).trimEnd())
        assertEquals("c", terminal.rowText(2).trimEnd())
    }

    // ── SGR colors, attributes & additive optics ─────────────────────────────

    @Test
    fun sgrBasicAnsiForegroundAndReset() {
        val terminal = buffer()
        terminal.feed("\u001b[31mR\u001b[0mN")

        assertEquals(TerminalColor.Indexed(1), terminal.styleAt(0, 0).foreground)
        assertEquals(TerminalColor.Default, terminal.styleAt(0, 1).foreground)
        assertFalse(terminal.styleAt(0, 0).bold)
    }

    @Test
    fun sgrBrightForegroundAndAllBackgroundRanges() {
        val terminal = buffer()
        terminal.feed("\u001b[92;104mA\u001b[37;47mB\u001b[100mC")

        assertEquals(TerminalColor.Indexed(10), terminal.styleAt(0, 0).foreground)
        assertEquals(TerminalColor.Indexed(12), terminal.styleAt(0, 0).background)
        assertEquals(TerminalColor.Indexed(7), terminal.styleAt(0, 1).foreground)
        assertEquals(TerminalColor.Indexed(7), terminal.styleAt(0, 1).background)
        assertEquals(TerminalColor.Indexed(8), terminal.styleAt(0, 2).background)
    }

    @Test
    fun sgrAttributesAndSelectiveResets() {
        val terminal = buffer()
        terminal.feed("\u001b[1;2;3;4;7mA\u001b[22mB\u001b[23mC\u001b[24mD\u001b[27mE")

        val a = terminal.styleAt(0, 0)
        assertTrue(a.bold && a.dim && a.italic && a.underline && a.inverse)

        val b = terminal.styleAt(0, 1)
        assertFalse(b.bold)
        assertFalse(b.dim)
        assertTrue(b.italic && b.underline && b.inverse)

        val c = terminal.styleAt(0, 2)
        assertFalse(c.italic)
        assertTrue(c.underline && c.inverse)

        val d = terminal.styleAt(0, 3)
        assertFalse(d.underline)
        assertTrue(d.inverse)

        val e = terminal.styleAt(0, 4)
        assertFalse(e.inverse)
    }

    @Test
    fun sgrEmptyParameterResetsStyle() {
        val terminal = buffer()
        terminal.feed("\u001b[1;31m\u001b[mX")

        assertEquals(TerminalStyle.DEFAULT, terminal.styleAt(0, 0))
    }

    @Test
    fun sgr256ColorForegroundAndBackground() {
        val terminal = buffer()
        terminal.feed("\u001b[38;5;196;48;5;21mX")

        assertEquals(TerminalColor.Indexed(196), terminal.styleAt(0, 0).foreground)
        assertEquals(TerminalColor.Indexed(21), terminal.styleAt(0, 0).background)
        assertEquals(0xFFFF0000.toInt(), AnsiColorPalette.indexedArgb(196))
        assertEquals(0xFF0000FF.toInt(), AnsiColorPalette.indexedArgb(21))
    }

    @Test
    fun sgrTrueColorForegroundAndBackground() {
        val terminal = buffer()
        terminal.feed("\u001b[38;2;12;34;56;48;2;200;100;50mX")

        val style = terminal.styleAt(0, 0)
        assertEquals(TerminalColor.Rgb(12, 34, 56), style.foreground)
        assertEquals(TerminalColor.Rgb(200, 100, 50), style.background)
        assertEquals(0xFF0C2238.toInt(), style.resolvedForegroundArgb())
        assertEquals(0xFFC86432.toInt(), style.resolvedBackgroundArgb())
    }

    @Test
    fun sgrColonDelimitedExtendedColorsAreSupported() {
        val terminal = buffer()
        terminal.feed("\u001b[38:2::10:20:30;48:5:200mX")

        val style = terminal.styleAt(0, 0)
        assertEquals(TerminalColor.Rgb(10, 20, 30), style.foreground)
        assertEquals(TerminalColor.Indexed(200), style.background)
    }

    @Test
    fun sgrDefaultForegroundAndBackgroundCodesResetColors() {
        val terminal = buffer()
        terminal.feed("\u001b[31;41m\u001b[39;49mX")

        val style = terminal.styleAt(0, 0)
        assertEquals(TerminalColor.Default, style.foreground)
        assertEquals(TerminalColor.Default, style.background)
    }

    @Test
    fun sgrOutOfRangeColorValuesAreClamped() {
        val terminal = buffer()
        terminal.feed("\u001b[38;5;999;48;2;300;-5;10mX")

        val style = terminal.styleAt(0, 0)
        assertEquals(TerminalColor.Indexed(255), style.foreground)
        assertEquals(TerminalColor.Rgb(255, 0, 10), style.background)
    }

    @Test
    fun boldBrightensLowAnsiForegroundAndDimScalesRgb() {
        val boldRed = TerminalStyle(foreground = TerminalColor.Indexed(1), bold = true)
        assertEquals(AnsiColorPalette.indexedArgb(9), boldRed.resolvedForegroundArgb())

        val plainGreen = TerminalStyle(foreground = TerminalColor.Rgb(200, 100, 50))
        val dimmed = plainGreen.copy(dim = true)
        assertEquals(
            TerminalAdditiveOptics.dimArgb(0xFFC86432.toInt()),
            dimmed.resolvedForegroundArgb(),
        )
    }

    @Test
    fun inverseStyleSwapsForegroundAndOpaqueBackground() {
        val style = TerminalStyle(
            foreground = TerminalColor.Indexed(4),
            background = TerminalColor.Indexed(2),
            inverse = true,
        )

        assertEquals(AnsiColorPalette.indexedArgb(4), style.resolvedBackgroundArgb())
        assertEquals(AnsiColorPalette.indexedArgb(2), style.resolvedForegroundArgb())
        assertFalse(style.isBackgroundAdditiveTransparent())
    }

    @Test
    fun additiveOpticsMakeDefaultBackgroundTransparent() {
        assertEquals(TerminalAdditiveOptics.TRANSPARENT_BACKGROUND_ARGB, TerminalStyle.DEFAULT.resolvedBackgroundArgb())
        assertTrue(TerminalStyle.DEFAULT.isBackgroundAdditiveTransparent())
        assertEquals(
            TerminalAdditiveOptics.TRANSPARENT_BACKGROUND_ARGB,
            TerminalAdditiveOptics.backgroundArgbForDisplay(0x00000000),
        )
    }

    @Test
    fun additiveOpticsMakeExplicitBlackAndNearBlackBackgroundsTransparent() {
        val indexedBlack = TerminalStyle(background = TerminalColor.Indexed(0))
        val rgbBlack = TerminalStyle(background = TerminalColor.Rgb(0, 0, 0))
        val nearBlack = TerminalStyle(background = TerminalColor.Rgb(5, 5, 5))
        val darkGray = TerminalStyle(background = TerminalColor.Rgb(20, 20, 20))

        assertTrue(indexedBlack.isBackgroundAdditiveTransparent())
        assertTrue(rgbBlack.isBackgroundAdditiveTransparent())
        assertTrue(nearBlack.isBackgroundAdditiveTransparent())
        assertEquals(0xFF141414.toInt(), darkGray.resolvedBackgroundArgb())
        assertFalse(darkGray.isBackgroundAdditiveTransparent())
    }

    @Test
    fun additiveOpticsKeepColoredBackgroundsOpaque() {
        val green = TerminalStyle(background = TerminalColor.Indexed(2))
        val rgb = TerminalStyle(background = TerminalColor.Rgb(200, 100, 50))

        assertEquals(AnsiColorPalette.indexedArgb(2), green.resolvedBackgroundArgb())
        assertEquals(0xFF, (green.resolvedBackgroundArgb() ushr 24) and 0xFF)
        assertEquals(0xFFC86432.toInt(), rgb.resolvedBackgroundArgb())
        assertFalse(rgb.isBackgroundAdditiveTransparent())
    }

    @Test
    fun additiveOpticsDimDefaultForegroundStaysOpaque() {
        val dimDefault = TerminalStyle(
            foreground = TerminalColor.Default,
            dim = true,
        )

        assertEquals(
            TerminalAdditiveOptics.dimArgb(TerminalAdditiveOptics.DEFAULT_FOREGROUND_ARGB),
            dimDefault.resolvedForegroundArgb(),
        )
        assertEquals(0xFF, (dimDefault.resolvedForegroundArgb() ushr 24) and 0xFF)
    }

    @Test
    fun sgrStylesPersistAcrossCellsUntilChanged() {
        val terminal = buffer()
        terminal.feed("\u001b[1;3;38;2;1;2;3mAB\u001b[22;23mC")

        assertTrue(terminal.styleAt(0, 0).bold)
        assertTrue(terminal.styleAt(0, 1).italic)
        assertEquals(TerminalColor.Rgb(1, 2, 3), terminal.styleAt(0, 1).foreground)
        assertFalse(terminal.styleAt(0, 2).bold)
        assertFalse(terminal.styleAt(0, 2).italic)
        assertEquals(TerminalColor.Rgb(1, 2, 3), terminal.styleAt(0, 2).foreground)
    }

    // ── Streaming parser & escape edge cases ──────────────────────────────────

    @Test
    fun partialCsiSequenceSurvivesAcrossFeeds() {
        val terminal = buffer()

        terminal.feed("\u001b[31")
        assertEquals("          ", terminal.rowText(0))

        terminal.feed("mHi")

        assertEquals(TerminalColor.Indexed(1), terminal.styleAt(0, 0).foreground)
        assertEquals("Hi", terminal.rowText(0).trimEnd())
    }

    @Test
    fun partialEscapeAtChunkBoundaryIsPreserved() {
        val terminal = buffer()

        terminal.feed("A\u001b")
        terminal.feed("[2;3HB")

        assertEquals('A', terminal.cellAt(0, 0).char)
        assertEquals('B', terminal.cellAt(1, 2).char)
        assertEquals(1, terminal.cursorRow)
        assertEquals(3, terminal.cursorColumn)
    }

    @Test
    fun oscTitleSequencesAreIgnored() {
        val terminal = buffer()

        terminal.feed("\u001b]0;Window Title\u0007ok")
        assertEquals("ok", terminal.rowText(0).trimEnd())

        terminal.feed("\u001b]2;Other\u001b\\yes")
        assertEquals("okyes", terminal.rowText(0).trimEnd())
    }

    @Test
    fun dcsSequencesAreIgnored() {
        val terminal = buffer()

        terminal.feed("\u001bPq#0;2;0;0;0\u001b\\hi")

        assertEquals("hi", terminal.rowText(0).trimEnd())
        assertEquals(2, terminal.cursorColumn)
    }

    @Test
    fun privateModeCsiSequencesAreIgnoredSafely() {
        val terminal = buffer()

        terminal.feed("\u001b[?25l\u001b[?2004hhi\u001b[?25h")

        assertEquals("hi", terminal.rowText(0).trimEnd())
        assertEquals(2, terminal.cursorColumn)
    }

    @Test
    fun unknownCsiSequencesAreIgnored() {
        val terminal = buffer()

        terminal.feed("\u001b[123zok")

        assertEquals("ok", terminal.rowText(0).trimEnd())
    }

    @Test
    fun csiRepeatLastPrintedCharacter() {
        val terminal = buffer()

        terminal.feed("x\u001b[3b")

        assertEquals("xxxx", terminal.rowText(0).trimEnd())
        assertEquals(4, terminal.cursorColumn)
    }

    @Test
    fun charsetDesignationSequencesAreConsumed() {
        val terminal = buffer()

        terminal.feed("\u001b(Bok")

        assertEquals("ok", terminal.rowText(0).trimEnd())
    }

    @Test
    fun deviceStatusReportCsiProducesNoOutput() {
        val terminal = buffer()

        terminal.feed("\u001b[6nok")

        assertEquals("ok", terminal.rowText(0).trimEnd())
    }

    @Test
    fun eightBitCsiIntroducerIsSupported() {
        val terminal = buffer()

        terminal.feed("\u009b31mR")

        assertEquals(TerminalColor.Indexed(1), terminal.styleAt(0, 0).foreground)
        assertEquals("R", terminal.rowText(0).trimEnd())
    }

    @Test
    fun feedUtf8DecodesBytes() {
        val terminal = buffer(columns = 12, rows = 2)

        terminal.feedUtf8("héllo".toByteArray(Charsets.UTF_8))

        assertEquals("héllo", terminal.rowText(0).trimEnd())
    }

    // ── Selection & copy ─────────────────────────────────────────────────────

    @Test
    fun selectionCopiesInclusiveSingleLineRange() {
        val terminal = buffer()
        terminal.feed("hello world")

        val selection = terminal.selectRange(0, 0, 0, 4)

        assertEquals("hello", terminal.selectedText(selection))
        assertEquals("hello", terminal.copySelection(selection))
        assertEquals(TerminalPosition(0, 0), selection.start)
        assertEquals(TerminalPosition(0, 4), selection.end)
        assertFalse(selection.isCollapsed)
    }

    @Test
    fun selectionTrimsTrailingBlankCells() {
        val terminal = buffer(columns = 16, rows = 2)
        terminal.feed("hello world")

        val selection = terminal.selectRange(0, 6, 0, 10)

        assertEquals("world", terminal.selectedText(selection))
    }

    @Test
    fun selectionNormalizesReverseAnchor() {
        val terminal = buffer()
        terminal.feed("hello world")

        val selection = terminal.select(TerminalPosition(0, 4), TerminalPosition(0, 0))

        assertEquals(TerminalPosition(0, 0), selection.start)
        assertEquals(TerminalPosition(0, 4), selection.end)
        assertEquals("hello", terminal.selectedText(selection))
    }

    @Test
    fun selectionCopiesAcrossMultipleLines() {
        val terminal = buffer()
        terminal.feed("alpha\r\nbeta\r\ngamma")

        val selection = terminal.selectRange(0, 2, 2, 3)

        assertEquals("pha\nbeta\ngamm", terminal.selectedText(selection))
    }

    @Test
    fun selectionClampsOutOfBoundsCoordinates() {
        val terminal = buffer(columns = 5, rows = 2)
        terminal.feed("abcde\r\nijklm")

        val selection = terminal.selectRange(-4, -4, 99, 99)

        assertEquals(TerminalPosition(0, 0), selection.start)
        assertEquals(TerminalPosition(1, 4), selection.end)
        assertEquals("abcde\nijklm", terminal.selectedText(selection))
    }

    @Test
    fun storedSelectionCanBeginExtendAndClear() {
        val terminal = buffer()
        terminal.feed("hello")

        val began = terminal.beginSelection(0, 1)
        assertTrue(began.isCollapsed)
        assertEquals("", terminal.copySelection())

        val extended = terminal.extendSelection(0, 3)
        assertEquals("ell", terminal.selectedText(extended))
        assertEquals("ell", terminal.copySelection())
        assertEquals("ell", terminal.selectedText())

        terminal.clearSelection()
        assertNull(terminal.selection)
        assertEquals("", terminal.copySelection())
    }

    @Test
    fun collapsedSelectionCopiesEmptyString() {
        val terminal = buffer()
        terminal.feed("hello")

        val selection = terminal.select(pos(0, 2), pos(0, 2))

        assertTrue(selection.isCollapsed)
        assertEquals("", terminal.selectedText(selection))
    }

    @Test
    fun snapshotCapturesLinesCellsCursorStyleAndSelection() {
        val terminal = buffer(columns = 6, rows = 2)
        terminal.feed("\u001b[32mab\u001b[2;2H")
        val selection = terminal.selectRange(0, 0, 0, 1)

        val snapshot = terminal.snapshot()

        assertEquals(6, snapshot.columns)
        assertEquals(2, snapshot.rows)
        assertEquals(listOf("ab    ", "      "), snapshot.lines)
        assertEquals("ab    \n      ", snapshot.visibleText)
        assertEquals('a', snapshot.cells[0][0].char)
        assertEquals(TerminalColor.Indexed(2), snapshot.cells[0][0].style.foreground)
        assertEquals(pos(1, 1), snapshot.cursor)
        assertEquals(0, snapshot.scrollbackSize)
        assertEquals(100, snapshot.scrollbackLimit)
        assertEquals(selection, snapshot.selection)
        assertNotNull(snapshot.cursorLineText)
    }

    @Test
    fun trimmedVisibleLinesRemovesTrailingSpacesPerRow() {
        val terminal = buffer(columns = 8, rows = 2)
        terminal.feed("hi\r\nyo")

        assertEquals(listOf("hi", "yo"), terminal.trimmedVisibleLines())
        assertEquals(listOf("hi      ", "yo      "), terminal.visibleLines())
    }

    // ── SSH host profiles ────────────────────────────────────────────────────

    @Test
    fun sshProfileDefaultsToPort22KeepAlive30AndEd25519() {
        val created = profile()

        assertEquals(22, created.port)
        assertEquals(30, created.keepAliveIntervalSeconds)
        assertEquals(SshAuthMethod.ED25519_KEY, created.authMethod)
        assertEquals("aura@server.example.com", created.target)
        assertEquals("server.example.com:22", created.endpoint)
        assertFalse(created.hasJumpHost)
        assertNull(created.normalizedStartupCommand)
        assertNull(created.normalizedKeyReference)
    }

    @Test
    fun sshAuthMethodEnumIncludesAllThreeModes() {
        assertEquals(
            listOf(SshAuthMethod.ED25519_KEY, SshAuthMethod.AGENT_FORWARD, SshAuthMethod.PASSWORD),
            SshAuthMethod.values().toList(),
        )
    }

    @Test
    fun sshCommandBuildsEd25519KeyPortJumpAndStartupCommand() {
        val withJump = profile(
            port = 2222,
            keepAliveIntervalSeconds = 45,
            keyReference = "keystore:work-key",
            jumpHost = SshJumpHost(host = "bastion.example.com", port = 2200, username = "jump"),
            startupCommand = "  tmux attach  ",
        )

        val command = withJump.toSshCommand()

        assertEquals(
            "ssh -p 2222 -o ServerAliveInterval=45 -i keystore:work-key " +
                "-J jump@bastion.example.com:2200 aura@server.example.com tmux attach",
            command,
        )
    }

    @Test
    fun sshCommandForAgentForwardAndPasswordAvoidKeyFlags() {
        val agent = profile(authMethod = SshAuthMethod.AGENT_FORWARD, keyReference = "ignored")
        val password = profile(authMethod = SshAuthMethod.PASSWORD, keyReference = "ignored")

        val agentCommand = agent.toSshCommand()
        assertTrue(agentCommand.contains(" -A "))
        assertFalse(agentCommand.contains(" -i "))

        val passwordCommand = password.toSshCommand()
        assertFalse(passwordCommand.contains(" -A "))
        assertFalse(passwordCommand.contains(" -i "))
    }

    @Test
    fun sshJumpHostDestinationOmitsDefaultPort() {
        val defaultPortJump = SshJumpHost("bastion.example.com", 22, "ops")
        val customPortJump = SshJumpHost("bastion.example.com", 2200, "ops")

        assertEquals("ops@bastion.example.com", defaultPortJump.destination)
        assertEquals("ops@bastion.example.com:2200", customPortJump.destination)
    }

    @Test
    fun sshRedactedSummaryOmitsKeyReferenceAndStartupCommand() {
        val secured = profile(
            keyReference = "keystore:private-ed25519-alias",
            startupCommand = "htop",
            jumpHost = SshJumpHost("bastion.example.com", 22, "ops"),
        )

        val summary = secured.redactedSummary()

        assertTrue(summary.contains("target=aura@server.example.com"))
        assertTrue(summary.contains("auth=ED25519_KEY"))
        assertTrue(summary.contains("jump=ops@bastion.example.com:22"))
        assertFalse(summary.contains("keystore:private-ed25519-alias"))
        assertFalse(summary.contains("htop"))
        assertFalse(summary.contains("\n"))
    }

    @Test
    fun sshValidationAcceptsValidProfile() {
        assertEquals(emptyList<String>(), SshHostProfileManager.validateSshProfile(profile()))
    }

    @Test
    fun sshValidationRejectsBlankHostUserLabelAndId() {
        val invalid = profile(id = " ", label = " ", host = " ", username = " ")

        val errors = SshHostProfileManager.validateSshProfile(invalid)

        assertTrue(errors.any { it.contains("id") })
        assertTrue(errors.any { it.contains("label") })
        assertTrue(errors.any { it.contains("host") })
        assertTrue(errors.any { it.contains("username") })
    }

    @Test
    fun sshValidationRejectsInvalidPortAndKeepAliveRange() {
        val badPorts = listOf(profile(port = 0), profile(port = 70000))
        val badKeepAlive = listOf(profile(keepAliveIntervalSeconds = -1), profile(keepAliveIntervalSeconds = 99999))

        badPorts.forEach { candidate ->
            assertTrue(SshHostProfileManager.validateSshProfile(candidate).any { it.contains("port") })
        }
        badKeepAlive.forEach { candidate ->
            assertTrue(SshHostProfileManager.validateSshProfile(candidate).any { it.contains("keepAlive") })
        }
        assertTrue(SshHostProfileManager.validateSshProfile(profile(keepAliveIntervalSeconds = 0)).isEmpty())
    }

    @Test
    fun sshValidationRejectsWhitespaceAndControlCharactersInHost() {
        val spaced = profile(host = "bad host")
        val injected = profile(host = "host\nevil")
        val badUser = profile(username = "user name")
        val badStartup = profile(startupCommand = "line1\r\nline2")
        val badJump = profile(jumpHost = SshJumpHost(host = "bad host", username = "ok"))

        assertTrue(SshHostProfileManager.validateSshProfile(spaced).any { it.contains("host") })
        assertTrue(SshHostProfileManager.validateSshProfile(injected).any { it.contains("host") })
        assertTrue(SshHostProfileManager.validateSshProfile(badUser).any { it.contains("username") })
        assertTrue(SshHostProfileManager.validateSshProfile(badStartup).any { it.contains("startupCommand") })
        assertTrue(SshHostProfileManager.validateSshProfile(badJump).any { it.contains("jumpHost.host") })
    }

    @Test
    fun sshManagerAddsFindsUpdatesAndRemovesProfiles() {
        val manager = SshHostProfileManager()
        assertTrue(manager.allProfiles.isEmpty())

        val first = profile(id = "p1", label = "Web")
        val second = profile(id = "p2", label = "Db", host = "db.example.com")
        val firstResult = manager.addProfile(first)
        val secondResult = manager.addProfile(second)

        assertTrue(firstResult.saved)
        assertTrue(secondResult.saved)
        assertEquals(listOf("p1", "p2"), manager.allProfiles.map { it.id })
        assertEquals("Web", manager.findProfile("p1")?.label)
        assertNull(manager.findProfile("missing"))
        assertEquals(2, manager.profiles.value.size)

        val updated = first.copy(label = "Web Prod", port = 2200)
        val updateResult = manager.updateProfile(updated)
        assertTrue(updateResult.saved)
        assertEquals("Web Prod", manager.findProfile("p1")?.label)
        assertEquals(2200, manager.findProfile("p1")?.port)
        assertEquals(listOf("p1", "p2"), manager.allProfiles.map { it.id })

        val removed = manager.removeProfile("p2")
        assertNotNull(removed)
        assertEquals(listOf("p1"), manager.allProfiles.map { it.id })
        assertNull(manager.removeProfile("p2"))
    }

    @Test
    fun sshManagerRejectsDuplicateIdsAndUnknownUpdates() {
        val manager = SshHostProfileManager()
        val original = profile(id = "dup", label = "Original")
        assertTrue(manager.addProfile(original).saved)

        val duplicate = original.copy(label = "Duplicate")
        val duplicateResult = manager.addProfile(duplicate)
        assertFalse(duplicateResult.saved)
        assertEquals(listOf("Original"), manager.allProfiles.map { it.label })
        assertTrue(duplicateResult.errors.any { it.contains("duplicate") })

        val missingUpdate = profile(id = "missing")
        val updateResult = manager.updateProfile(missingUpdate)
        assertFalse(updateResult.saved)
        assertTrue(updateResult.errors.any { it.contains("unknown") })
        assertEquals(1, manager.allProfiles.size)
    }

    @Test
    fun sshManagerRejectsInvalidProfileWithoutMutatingState() {
        val manager = SshHostProfileManager()
        val invalid = profile(id = "bad", host = "bad host")

        val result = manager.addProfile(invalid)

        assertFalse(result.saved)
        assertNull(result.profile)
        assertTrue(result.errors.isNotEmpty())
        assertTrue(manager.allProfiles.isEmpty())
    }

    @Test
    fun sshManagerCreateProfileGeneratesUniqueIds() {
        val manager = SshHostProfileManager(idGenerator = { "ssh-1" })

        val first = manager.createProfile(label = "One", host = "one.example.com", username = "u1")
        val second = manager.createProfile(label = "Two", host = "two.example.com", username = "u2")
        val third = manager.createProfile(label = "Three", host = "three.example.com", username = "u3")

        assertTrue(first.saved)
        assertTrue(second.saved)
        assertTrue(third.saved)
        assertEquals(listOf("ssh-1", "ssh-1-2", "ssh-1-3"), manager.allProfiles.map { it.id })
        assertEquals(3, manager.profiles.value.size)
    }

    @Test
    fun sshManagerSearchesProfilesByLabelHostUserAndId() {
        val manager = SshHostProfileManager(
            initialProfiles = listOf(
                profile(id = "p-web", label = "Web Cluster", host = "web.example.com", username = "deploy"),
                profile(id = "p-db", label = "Database", host = "db.example.com", username = "postgres"),
            ),
        )

        assertEquals(listOf("p-web"), manager.searchProfiles("web").map { it.id })
        assertEquals(listOf("p-db"), manager.searchProfiles("postgres").map { it.id })
        assertEquals(listOf("p-db"), manager.searchProfiles("p-db").map { it.id })
        assertEquals(2, manager.searchProfiles("  ").size)
        assertTrue(manager.searchProfiles("nope").isEmpty())
    }

    @Test
    fun sshManagerConnectionCommandAndLogSummaryResolveStoredProfile() {
        val manager = SshHostProfileManager(
            initialProfiles = listOf(
                profile(id = "p1", port = 2200, keyReference = "keystore:alias", startupCommand = "uptime"),
            ),
        )

        val command = manager.connectionCommand("p1")
        assertNotNull(command)
        assertTrue(command!!.contains("-p 2200"))
        assertTrue(command.contains("-i keystore:alias"))
        assertTrue(command.contains("uptime"))

        val summary = manager.logSummary("p1")
        assertNotNull(summary)
        assertTrue(summary!!.contains("profile id=p1"))
        assertFalse(summary.contains("keystore:alias"))
        assertFalse(summary.contains("uptime"))
        assertNull(manager.connectionCommand("missing"))
        assertNull(manager.logSummary("missing"))
    }

    // ── Multiplexer: tabs, splits & focus ─────────────────────────────────────

    @Test
    fun multiplexerStartsWithOneTabAndOnePane() {
        val h = MuxHarness(columns = 24, rows = 6)

        val state = h.mux.state.value
        assertEquals(1, state.tabCount)
        assertEquals(1, state.paneCount)
        assertEquals("tab-1", state.activeTabId)
        assertEquals("Terminal 1", state.activeTab?.title)
        assertEquals("pane-1", state.activePaneId)
        assertEquals("Shell 1", state.activePane?.title)
        assertEquals(24, state.activePane?.columns)
        assertEquals(6, state.activePane?.rows)
        assertFalse(state.broadcastInput)
        assertNotNull(h.mux.buffer("pane-1"))
        assertNotNull(h.mux.activeBuffer())
        assertTrue(h.mux.commandHistory().isEmpty())
    }

    @Test
    fun createTabSelectsItAndAddsIndependentPane() {
        val h = MuxHarness()

        val second = h.mux.createTab(title = "Build", paneTitle = "Make")
        val third = h.mux.createTab(title = "Logs", select = false)

        assertEquals("tab-2", second.id)
        assertEquals("Build", second.title)
        assertEquals("Make", second.panes.single().title)
        assertEquals("tab-2", h.mux.state.value.activeTabId)
        assertEquals("pane-2", h.mux.state.value.activePaneId)
        assertEquals(3, h.mux.state.value.tabCount)

        assertEquals("tab-3", third.id)
        assertEquals("tab-2", h.mux.state.value.activeTabId)
        assertNotNull(h.mux.buffer("pane-1"))
        assertNotNull(h.mux.buffer("pane-2"))
        assertNotNull(h.mux.buffer("pane-3"))
    }

    @Test
    fun selectTabSwitchesActiveTabAndRejectsUnknown() {
        val h = MuxHarness()
        h.mux.createTab(title = "Two")

        val selected = h.mux.selectTab("tab-1")

        assertEquals("tab-1", selected?.id)
        assertEquals("tab-1", h.mux.state.value.activeTabId)
        assertNull(h.mux.selectTab("missing"))
        assertEquals("tab-1", h.mux.state.value.activeTabId)
    }

    @Test
    fun focusNextAndPreviousTabCycleAndWrap() {
        val h = MuxHarness()
        h.mux.createTab(title = "Two")
        h.mux.createTab(title = "Three")
        h.mux.selectTab("tab-1")

        assertEquals("tab-2", h.mux.focusNextTab()?.id)
        assertEquals("tab-3", h.mux.focusNextTab()?.id)
        assertEquals("tab-1", h.mux.focusNextTab()?.id)
        assertEquals("tab-3", h.mux.focusPreviousTab()?.id)
        assertEquals("tab-2", h.mux.focusPreviousTab()?.id)
    }

    @Test
    fun closeTabActivatesNeighborAndDisposesPaneBuffers() {
        val h = MuxHarness()
        h.mux.createTab(title = "Two")
        h.mux.createTab(title = "Three")
        h.mux.selectTab("tab-2")

        val closed = h.mux.closeTab("tab-2")

        assertEquals("tab-2", closed?.id)
        assertEquals(listOf("tab-1", "tab-3"), h.mux.state.value.tabs.map { it.id })
        assertEquals("tab-3", h.mux.state.value.activeTabId)
        assertNull(h.mux.buffer("pane-2"))
        assertNull(h.mux.closeTab("missing"))
    }

    @Test
    fun closingInactiveTabKeepsActiveTab() {
        val h = MuxHarness()
        h.mux.createTab(title = "Two")

        h.mux.closeTab("tab-1")

        assertEquals("tab-2", h.mux.state.value.activeTabId)
        assertEquals(1, h.mux.state.value.tabCount)
        assertNull(h.mux.buffer("pane-1"))
    }

    @Test
    fun closingLastTabLeavesEmptyState() {
        val h = MuxHarness()

        val closed = h.mux.closeTab("tab-1")

        assertNotNull(closed)
        assertTrue(h.mux.state.value.tabs.isEmpty())
        assertNull(h.mux.state.value.activeTabId)
        assertNull(h.mux.state.value.activePaneId)
        assertEquals(0, h.mux.state.value.paneCount)
        assertNull(h.mux.focusNextTab())
        assertNull(h.mux.focusPreviousTab())
    }

    @Test
    fun renameTabTrimsAndRejectsBlankTitles() {
        val h = MuxHarness()

        assertTrue(h.mux.renameTab("tab-1", "  Work  "))
        assertEquals("Work", h.mux.state.value.activeTab?.title)
        assertFalse(h.mux.renameTab("tab-1", "   "))
        assertEquals("Work", h.mux.state.value.activeTab?.title)
        assertFalse(h.mux.renameTab("missing", "X"))
    }

    @Test
    fun splitVerticalCreatesSideBySideSecondPaneAndFocusesIt() {
        val h = MuxHarness()

        val created = h.mux.splitPane(direction = PaneSplitDirection.VERTICAL, title = "Right")

        assertEquals("pane-2", created?.id)
        assertEquals("Right", created?.title)
        val tab = h.mux.state.value.activeTab!!
        assertEquals(
            PaneLayout.Split(
                direction = PaneSplitDirection.VERTICAL,
                first = PaneLayout.Leaf("pane-1"),
                second = PaneLayout.Leaf("pane-2"),
                ratio = 0.5f,
            ),
            tab.layout,
        )
        assertEquals(listOf("pane-1", "pane-2"), tab.paneIds)
        assertEquals("pane-2", tab.activePaneId)
        assertEquals(2, h.mux.state.value.paneCount)
        assertNotNull(h.mux.buffer("pane-2"))
    }

    @Test
    fun splitHorizontalStacksSecondPaneBelowFirst() {
        val h = MuxHarness()

        val created = h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.HORIZONTAL)

        assertEquals("pane-2", created?.id)
        val layout = h.mux.state.value.activeTab?.layout as PaneLayout.Split
        assertEquals(PaneSplitDirection.HORIZONTAL, layout.direction)
        assertEquals(PaneLayout.Leaf("pane-1"), layout.first)
        assertEquals(PaneLayout.Leaf("pane-2"), layout.second)
        assertEquals("pane-2", h.mux.state.value.activePaneId)
    }

    @Test
    fun splitWithoutSelectKeepsFocusOnOriginalPane() {
        val h = MuxHarness()

        val created = h.mux.splitPane(paneId = "pane-1", select = false)

        assertEquals("pane-2", created?.id)
        assertEquals("pane-1", h.mux.state.value.activePaneId)
        assertEquals(2, h.mux.state.value.paneCount)
    }

    @Test
    fun splitUnknownPaneReturnsNullAndDoesNotChangeState() {
        val h = MuxHarness()

        assertNull(h.mux.splitPane(paneId = "missing"))
        assertEquals(1, h.mux.state.value.paneCount)
        assertEquals(1, h.mux.buffer("pane-1")!!.columns - 19)
    }

    @Test
    fun focusDirectionMovesLeftAndRightBetweenVerticalSplit() {
        val h = MuxHarness()
        h.mux.splitPane(direction = PaneSplitDirection.VERTICAL)
        assertEquals("pane-2", h.mux.state.value.activePaneId)

        assertEquals("pane-1", h.mux.focusDirection(PaneFocusDirection.LEFT))
        assertEquals("pane-1", h.mux.state.value.activePaneId)

        assertEquals("pane-2", h.mux.focusDirection(PaneFocusDirection.RIGHT))
        assertNull(h.mux.focusDirection(PaneFocusDirection.RIGHT))
        assertEquals("pane-2", h.mux.state.value.activePaneId)

        assertEquals("pane-1", h.mux.focusDirection(PaneFocusDirection.LEFT))
        assertNull(h.mux.focusDirection(PaneFocusDirection.LEFT))
    }

    @Test
    fun focusDirectionMovesUpAndDownBetweenHorizontalSplit() {
        val h = MuxHarness()
        h.mux.splitPane(direction = PaneSplitDirection.HORIZONTAL)
        assertEquals("pane-2", h.mux.state.value.activePaneId)

        assertNull(h.mux.focusDirection(PaneFocusDirection.DOWN))
        assertEquals("pane-1", h.mux.focusDirection(PaneFocusDirection.UP))
        assertNull(h.mux.focusDirection(PaneFocusDirection.UP))
        assertEquals("pane-2", h.mux.focusDirection(PaneFocusDirection.DOWN))
    }

    @Test
    fun focusDirectionWorksInNestedSplitLayout() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.HORIZONTAL)
        assertEquals("pane-3", h.mux.state.value.activePaneId)

        assertEquals("pane-2", h.mux.focusDirection(PaneFocusDirection.RIGHT))
        assertEquals("pane-1", h.mux.focusDirection(PaneFocusDirection.UP))
        assertEquals("pane-3", h.mux.focusDirection(PaneFocusDirection.DOWN))
        assertEquals("pane-2", h.mux.focusDirection(PaneFocusDirection.RIGHT))
    }

    @Test
    fun focusDirectionReturnsNullForSinglePane() {
        val h = MuxHarness()

        assertNull(h.mux.focusDirection(PaneFocusDirection.LEFT))
        assertNull(h.mux.focusDirection(PaneFocusDirection.RIGHT))
        assertNull(h.mux.focusDirection(PaneFocusDirection.UP))
        assertNull(h.mux.focusDirection(PaneFocusDirection.DOWN))
    }

    @Test
    fun focusNextPaneAndPreviousPaneCycleLeafOrder() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        // Leaf order: pane-1, pane-3, pane-2; active is pane-3.
        assertEquals("pane-3", h.mux.state.value.activePaneId)

        assertEquals("pane-2", h.mux.focusNextPane())
        assertEquals("pane-1", h.mux.focusNextPane())
        assertEquals("pane-3", h.mux.focusNextPane())
        assertEquals("pane-1", h.mux.focusPreviousPane())
    }

    @Test
    fun focusPaneSwitchesTabAndRejectsUnknown() {
        val h = MuxHarness()
        h.mux.createTab(title = "Two")
        assertEquals("tab-2", h.mux.state.value.activeTabId)

        assertTrue(h.mux.focusPane("pane-1"))
        assertEquals("tab-1", h.mux.state.value.activeTabId)
        assertEquals("pane-1", h.mux.state.value.activePaneId)

        assertFalse(h.mux.focusPane("missing"))
        assertEquals("tab-1", h.mux.state.value.activeTabId)
    }

    @Test
    fun closePaneCollapsesSplitAndFocusesRemainingPane() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        assertEquals("pane-2", h.mux.state.value.activePaneId)

        val closed = h.mux.closePane("pane-2")

        assertEquals("pane-2", closed?.id)
        assertEquals(PaneLayout.Leaf("pane-1"), h.mux.state.value.activeTab?.layout)
        assertEquals("pane-1", h.mux.state.value.activePaneId)
        assertEquals(1, h.mux.state.value.paneCount)
        assertNull(h.mux.buffer("pane-2"))
        assertNotNull(h.mux.buffer("pane-1"))
    }

    @Test
    fun closeMiddlePaneInThreePaneLayoutKeepsRemainingTwo() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        // Layout: (pane-1 | pane-3) | pane-2, active pane-3.
        h.mux.focusPane("pane-1")

        val closed = h.mux.closePane("pane-1")

        assertEquals("pane-1", closed?.id)
        assertEquals(listOf("pane-3", "pane-2"), h.mux.state.value.activeTab?.paneIds)
        assertEquals("pane-3", h.mux.state.value.activePaneId)
        assertEquals(2, h.mux.state.value.paneCount)
        assertNull(h.mux.buffer("pane-1"))
    }

    @Test
    fun closeActiveNonLastPanePicksNeighborByLeafOrder() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        h.mux.focusPane("pane-3") // leaf order pane-1, pane-3, pane-2

        h.mux.closePane("pane-3")

        // Index 1 now points at pane-2 (the old next sibling).
        assertEquals(listOf("pane-1", "pane-2"), h.mux.state.value.activeTab?.paneIds)
        assertEquals("pane-2", h.mux.state.value.activePaneId)
    }

    @Test
    fun closingLastPaneOfTabClosesThatTab() {
        val h = MuxHarness()
        h.mux.createTab(title = "Two")
        assertEquals("pane-2", h.mux.state.value.activePaneId)

        val closed = h.mux.closePane()

        assertEquals("pane-2", closed?.id)
        assertEquals(1, h.mux.state.value.tabCount)
        assertEquals("tab-1", h.mux.state.value.activeTabId)
        assertNull(h.mux.buffer("pane-2"))
    }

    @Test
    fun closingOnlyPaneInOnlyTabLeavesEmptyMultiplexer() {
        val h = MuxHarness()

        val closed = h.mux.closePane()

        assertEquals("pane-1", closed?.id)
        assertTrue(h.mux.state.value.tabs.isEmpty())
        assertNull(h.mux.state.value.activePaneId)
        assertEquals(0, h.mux.state.value.paneCount)
    }

    @Test
    fun closeUnknownPaneReturnsNull() {
        val h = MuxHarness()

        assertNull(h.mux.closePane("missing"))
        assertEquals(1, h.mux.state.value.paneCount)
    }

    @Test
    fun splitPaneCanTargetPaneInInactiveTabWithoutChangingActiveTab() {
        val h = MuxHarness()
        h.mux.createTab(title = "Two")
        assertEquals("tab-2", h.mux.state.value.activeTabId)

        val created = h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.HORIZONTAL)

        assertEquals("pane-3", created?.id)
        assertEquals("tab-2", h.mux.state.value.activeTabId)
        val firstTab = h.mux.state.value.tabs.first { it.id == "tab-1" }
        assertEquals(listOf("pane-1", "pane-3"), firstTab.paneIds)
    }

    // ── Multiplexer: input, broadcast & history search ────────────────────────

    @Test
    fun sendInputWritesOnlyActivePaneByDefault() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1")
        assertEquals("pane-2", h.mux.state.value.activePaneId)

        val targets = h.mux.sendInput("hello")

        assertEquals(listOf("pane-2"), targets)
        assertEquals("hello", h.mux.buffer("pane-2")!!.rowText(0).trimEnd())
        assertEquals("", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
    }

    @Test
    fun sendInputWithExplicitPaneTargetsThatPane() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1")

        val targets = h.mux.sendInput("first", paneId = "pane-1")

        assertEquals(listOf("pane-1"), targets)
        assertEquals("first", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
        assertEquals("", h.mux.buffer("pane-2")!!.rowText(0).trimEnd())
        assertEquals("pane-2", h.mux.state.value.activePaneId)
    }

    @Test
    fun feedActiveWritesOnlyActivePaneIgnoringBroadcast() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1")
        h.mux.setBroadcastInput(true)

        assertTrue(h.mux.feedActive("solo"))

        assertEquals("", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
        assertEquals("solo", h.mux.buffer("pane-2")!!.rowText(0).trimEnd())
    }

    @Test
    fun sendInputUnknownPaneReturnsEmptyList() {
        val h = MuxHarness()

        assertTrue(h.mux.sendInput("x", paneId = "missing").isEmpty())
        assertEquals("", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
    }

    @Test
    fun sendInputWithNoTabsReturnsEmptyList() {
        val h = MuxHarness()
        h.mux.closePane("pane-1")

        assertTrue(h.mux.sendInput("x").isEmpty())
        assertFalse(h.mux.feedActive("x"))
        assertTrue(h.mux.submitCommand("ls").isEmpty())
        assertNull(h.mux.reverseHistorySearch("ls"))
        assertEquals("", h.mux.copyPaneSelection())
    }

    @Test
    fun broadcastInputWritesAllPanesInActiveTabOnly() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1", direction = PaneSplitDirection.VERTICAL)
        h.mux.createTab(title = "Other Tab") // tab-2 pane-3 active
        h.mux.selectTab("tab-1")

        assertTrue(h.mux.setBroadcastInput(true))
        assertTrue(h.mux.state.value.broadcastInput)

        val targets = h.mux.sendInput("pwd\r")

        assertEquals(listOf("pane-1", "pane-2"), targets)
        assertEquals("pwd", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
        assertEquals("pwd", h.mux.buffer("pane-2")!!.rowText(0).trimEnd())
        assertEquals("", h.mux.buffer("pane-3")!!.rowText(0).trimEnd())

        assertFalse(h.mux.toggleBroadcastInput())
        assertFalse(h.mux.state.value.broadcastInput)
        val singleTargets = h.mux.sendInput("single")
        assertEquals(1, singleTargets.size)
        assertEquals("pane-2", singleTargets.single())
    }

    @Test
    fun broadcastInputTargetsActiveTabLeavesWhenSwitchTabs() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1")
        h.mux.createTab(title = "Two")
        h.mux.setBroadcastInput(true)

        val targets = h.mux.sendInput("on-tab-two")

        assertEquals(listOf("pane-3"), targets)
        assertEquals("", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
        assertEquals("", h.mux.buffer("pane-2")!!.rowText(0).trimEnd())
        assertEquals("on-tab-two", h.mux.buffer("pane-3")!!.rowText(0).trimEnd())
    }

    @Test
    fun submitCommandAddsHistoryEchoesAndIgnoresBlank() {
        val h = MuxHarness()

        val accepted = h.mux.submitCommand("  ls -la  ")

        assertEquals(listOf("pane-1"), accepted)
        assertEquals(listOf("ls -la"), h.mux.commandHistory())
        assertEquals("ls -la", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
        assertEquals(1, h.mux.state.value.activePane?.historySize)
        assertEquals(1, h.mux.state.value.activePane?.cursorRow)
        assertEquals(0, h.mux.state.value.activePane?.cursorColumn)

        assertTrue(h.mux.submitCommand("   ").isEmpty())
        assertEquals(listOf("ls -la"), h.mux.commandHistory())
    }

    @Test
    fun submitCommandEchoFalseRecordsHistoryWithoutWritingBuffer() {
        val h = MuxHarness()
        val terminalBefore = h.mux.buffer("pane-1")!!

        val accepted = h.mux.submitCommand("echo hidden", echo = false)

        assertEquals(listOf("pane-1"), accepted)
        assertEquals(listOf("echo hidden"), h.mux.commandHistory())
        assertEquals("", terminalBefore.rowText(0).trimEnd())
        assertEquals(0, terminalBefore.cursorRow)
    }

    @Test
    fun submitCommandDeduplicatesImmediateConsecutiveEntries() {
        val h = MuxHarness()

        h.mux.submitCommand("make")
        h.mux.submitCommand("make", echo = false)
        h.mux.submitCommand("make test", echo = false)
        h.mux.submitCommand("make", echo = false)

        assertEquals(listOf("make", "make test", "make"), h.mux.commandHistory())
    }

    @Test
    fun broadcastCommandSubmissionRecordsHistoryInEveryActiveTabPane() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1")
        h.mux.setBroadcastInput(true)

        val accepted = h.mux.submitCommand("gradle test")

        assertEquals(listOf("pane-1", "pane-2"), accepted)
        assertEquals(listOf("gradle test"), h.mux.commandHistory("pane-1"))
        assertEquals(listOf("gradle test"), h.mux.commandHistory("pane-2"))
        assertEquals("gradle test", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
        assertEquals("gradle test", h.mux.buffer("pane-2")!!.rowText(0).trimEnd())
        assertEquals(1, h.mux.state.value.activePane?.historySize)
    }

    @Test
    fun reverseHistorySearchFindsNewestMatchThenCyclesBack() {
        val h = MuxHarness()
        h.mux.submitCommand("git status", echo = false)
        h.mux.submitCommand("ls -la", echo = false)
        h.mux.submitCommand("git commit -m wip", echo = false)
        h.mux.submitCommand("echo done", echo = false)

        val newest = h.mux.reverseHistorySearch("git")
        assertEquals(HistorySearchMatch("pane-1", 2, "git commit -m wip"), newest)

        val older = h.mux.reverseHistorySearch("git", beforeIndex = newest!!.index)
        assertEquals(HistorySearchMatch("pane-1", 0, "git status"), older)

        assertNull(h.mux.reverseHistorySearch("git", beforeIndex = older!!.index))
        assertNull(h.mux.reverseHistorySearch("does-not-exist"))
    }

    @Test
    fun reverseHistorySearchEmptyQueryReturnsMostRecentEntry() {
        val h = MuxHarness()
        h.mux.submitCommand("first", echo = false)
        h.mux.submitCommand("second", echo = false)

        val match = h.mux.reverseHistorySearch("")

        assertEquals(HistorySearchMatch("pane-1", 1, "second"), match)
    }

    @Test
    fun reverseHistorySearchIsCaseInsensitiveByDefaultWithOverride() {
        val h = MuxHarness()
        h.mux.submitCommand("LS -LA", echo = false)

        assertNotNull(h.mux.reverseHistorySearch("ls"))
        assertNull(h.mux.reverseHistorySearch("ls", ignoreCase = false))
        assertNotNull(h.mux.reverseHistorySearch("LS", ignoreCase = false))
    }

    @Test
    fun reverseHistorySearchIsScopedToRequestedOrActivePane() {
        val h = MuxHarness()
        h.mux.splitPane(paneId = "pane-1")
        h.mux.submitCommand("alpha-command", paneId = "pane-1", echo = false)
        h.mux.submitCommand("beta-command", paneId = "pane-2", echo = false)
        assertEquals("pane-2", h.mux.state.value.activePaneId)

        assertNull(h.mux.reverseHistorySearch("alpha"))
        assertEquals(
            HistorySearchMatch("pane-1", 0, "alpha-command"),
            h.mux.reverseHistorySearch("alpha", paneId = "pane-1"),
        )
        assertEquals(
            HistorySearchMatch("pane-2", 0, "beta-command"),
            h.mux.reverseHistorySearch("beta"),
        )
        assertNull(h.mux.reverseHistorySearch("beta", paneId = "missing"))
    }

    @Test
    fun historyLimitEvictsOldestCommands() {
        val h = MuxHarness(historyLimit = 3)
        h.mux.submitCommand("one", echo = false)
        h.mux.submitCommand("two", echo = false)
        h.mux.submitCommand("three", echo = false)
        h.mux.submitCommand("four", echo = false)

        assertEquals(listOf("two", "three", "four"), h.mux.commandHistory())
        assertNull(h.mux.reverseHistorySearch("one"))
        assertEquals(HistorySearchMatch("pane-1", 2, "four"), h.mux.reverseHistorySearch("four"))
    }

    @Test
    fun clearCommandHistoryEmptiesPaneHistory() {
        val h = MuxHarness()
        h.mux.submitCommand("ls", echo = false)
        assertEquals(1, h.mux.state.value.activePane?.historySize)

        assertTrue(h.mux.clearCommandHistory())
        assertTrue(h.mux.commandHistory().isEmpty())
        assertNull(h.mux.reverseHistorySearch("ls"))
        assertEquals(0, h.mux.state.value.activePane?.historySize)
        assertFalse(h.mux.clearCommandHistory("missing"))
    }

    @Test
    fun historyObjectExposesEntriesAndLastCommand() {
        val h = MuxHarness()
        h.mux.submitCommand("one", echo = false)
        h.mux.submitCommand("two", echo = false)

        val history = h.mux.historyObject()
        assertNotNull(history)
        assertEquals(2, history!!.size)
        assertEquals("one", history.entryAt(0))
        assertEquals("two", history.last())
        assertNull(history.entryAt(99))
        assertNull(h.mux.historyObject("missing"))
    }

    @Test
    fun feedUpdatesStateCursorScrollbackAndHistoryFields() {
        val h = MuxHarness(columns = 10, rows = 2, scrollback = 5)

        val targets = h.mux.sendInput("a\r\nb\r\nc")

        assertEquals(listOf("pane-1"), targets)
        val pane = h.mux.state.value.activePane!!
        assertEquals(1, pane.cursorRow)
        assertEquals(1, pane.cursorColumn)
        assertEquals(1, pane.scrollbackSize)
        assertEquals(0, pane.historySize)
        assertEquals(listOf("a"), h.mux.buffer("pane-1")!!.scrollbackLines())
        assertEquals("b", h.mux.buffer("pane-1")!!.rowText(0).trimEnd())
        assertEquals("c", h.mux.buffer("pane-1")!!.rowText(1).trimEnd())
    }

    @Test
    fun stateFlowNotifiesCollectorsWhenTabsChange() = runTest {
        val h = MuxHarness()
        val awaitingTab = async { h.mux.state.first { it.tabCount == 2 } }

        h.mux.createTab(title = "Two")
        val emitted = awaitingTab.await()

        assertEquals(2, emitted.tabCount)
        assertEquals("tab-2", emitted.activeTabId)
    }

    @Test
    fun copyPaneSelectionUsesActiveOrExplicitPaneBuffer() {
        val h = MuxHarness()
        h.mux.sendInput("hello")
        val activeBuffer = h.mux.buffer("pane-1")!!
        activeBuffer.selectRange(0, 0, 0, 2)

        assertEquals("hel", h.mux.copyPaneSelection())
        assertEquals("hel", h.mux.copyPaneSelection("pane-1"))

        h.mux.splitPane(paneId = "pane-1")
        h.mux.sendInput("world", paneId = "pane-2")
        h.mux.buffer("pane-2")!!.selectRange(0, 0, 0, 4)

        assertEquals("world", h.mux.copyPaneSelection("pane-2"))
        assertEquals("", h.mux.copyPaneSelection("missing"))
    }

    @Test
    fun paneTitlesAndRenameFlowThroughStateSnapshots() {
        val h = MuxHarness()
        h.mux.renameTab("tab-1", "Dev Shell")
        h.mux.splitPane(paneId = "pane-1", title = "Logs")

        val state = h.mux.state.value
        assertEquals("Dev Shell", state.activeTab?.title)
        assertEquals(listOf("Shell 1", "Logs"), state.activeTab?.panes?.map { it.title })
        assertNotEquals("pane-1", state.activePaneId)
    }
}
