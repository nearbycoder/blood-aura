package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

// ─────────────────────────────────────────────────────────────────────────────
// ANSI / VT100 Color, Style & Additive-Optics Model
// ─────────────────────────────────────────────────────────────────────────────

/** Terminal color as emitted by SGR/VT100 sequences. */
sealed interface TerminalColor {
    /** Default foreground/background of the terminal theme. */
    data object Default : TerminalColor

    /** 256-color palette entry (0-15 ANSI, 16-231 6×6×6 cube, 232-255 grayscale). */
    data class Indexed(val index: Int) : TerminalColor

    /** 24-bit TrueColor value. */
    data class Rgb(val red: Int, val green: Int, val blue: Int) : TerminalColor
}

/** Standard 16-color ANSI palette and xterm 256-color cube math. */
object AnsiColorPalette {
    /** Classic 16 ANSI colors, always opaque. */
    val ANSI_16_ARGB: List<Int> = listOf(
        0xFF000000.toInt(), // 0 black
        0xFFCC0000.toInt(), // 1 red
        0xFF4E9A06.toInt(), // 2 green
        0xFFC4A000.toInt(), // 3 yellow
        0xFF3465A4.toInt(), // 4 blue
        0xFF75507B.toInt(), // 5 magenta
        0xFF06989A.toInt(), // 6 cyan
        0xFFD3D7CF.toInt(), // 7 white
        0xFF555753.toInt(), // 8 bright black
        0xFFEF2929.toInt(), // 9 bright red
        0xFF8AE234.toInt(), // 10 bright green
        0xFFFCE94F.toInt(), // 11 bright yellow
        0xFF729FCF.toInt(), // 12 bright blue
        0xFFAD7FA8.toInt(), // 13 bright magenta
        0xFF34E2E2.toInt(), // 14 bright cyan
        0xFFEEEEEC.toInt(), // 15 bright white
    )

    private val CUBE_LEVELS = intArrayOf(0, 95, 135, 175, 215, 255)

    /** Pack 8-bit RGB channels into an opaque ARGB int. */
    fun rgbArgb(red: Int, green: Int, blue: Int): Int {
        val r = red.coerceIn(0, 255)
        val g = green.coerceIn(0, 255)
        val b = blue.coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Resolve an xterm 256-color index to an opaque ARGB int. */
    fun indexedArgb(index: Int): Int {
        val clamped = index.coerceIn(0, 255)
        return when {
            clamped < 16 -> ANSI_16_ARGB[clamped]
            clamped < 232 -> {
                val cube = clamped - 16
                val r = CUBE_LEVELS[cube / 36]
                val g = CUBE_LEVELS[(cube / 6) % 6]
                val b = CUBE_LEVELS[cube % 6]
                rgbArgb(r, g, b)
            }
            else -> {
                val gray = 8 + (clamped - 232) * 10
                rgbArgb(gray, gray, gray)
            }
        }
    }
}

/**
 * Additive-optics (XREAL Aura waveguide) display conversion.
 *
 * Aura draws light additively over the real world, so pure-black terminal
 * backgrounds must be fully transparent rather than emitting an opaque black
 * slab. Dark backgrounds below [MAX_TRANSPARENT_CHANNEL] are likewise dropped
 * to alpha 0; everything else is forced opaque before compositing.
 */
object TerminalAdditiveOptics {
    /** Default foreground glyph color (cool bright white, opaque). */
    const val DEFAULT_FOREGROUND_ARGB: Int = 0xFFEAF2FF.toInt()

    /** Default background is transparent so the real world shows through. */
    const val TRANSPARENT_BACKGROUND_ARGB: Int = 0x00000000

    /** Highest RGB channel still treated as additive-transparent background. */
    const val MAX_TRANSPARENT_CHANNEL: Int = 8

    private const val DIM_NUMERATOR = 3
    private const val DIM_DENOMINATOR = 5

    /** True when an RGB triplet is dark enough to vanish on additive optics. */
    fun isDarkTransparent(red: Int, green: Int, blue: Int): Boolean =
        maxOf(red.coerceIn(0, 255), green.coerceIn(0, 255), blue.coerceIn(0, 255)) <= MAX_TRANSPARENT_CHANNEL

    /** Convert a resolved background ARGB to its additive-display equivalent. */
    fun backgroundArgbForDisplay(argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return if (isDarkTransparent(r, g, b)) {
            TRANSPARENT_BACKGROUND_ARGB
        } else {
            argb or 0xFF000000.toInt()
        }
    }

    /** Scale an opaque foreground color down to emulate SGR dim (faint). */
    fun dimArgb(argb: Int): Int {
        val r = ((argb ushr 16) and 0xFF) * DIM_NUMERATOR / DIM_DENOMINATOR
        val g = ((argb ushr 8) and 0xFF) * DIM_NUMERATOR / DIM_DENOMINATOR
        val b = (argb and 0xFF) * DIM_NUMERATOR / DIM_DENOMINATOR
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Attribute state attached to every cell. */
data class TerminalStyle(
    val foreground: TerminalColor = TerminalColor.Default,
    val background: TerminalColor = TerminalColor.Default,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false,
) {
    private fun rawForegroundArgb(defaultForegroundArgb: Int): Int =
        when (val color = foreground) {
            is TerminalColor.Default -> defaultForegroundArgb
            is TerminalColor.Indexed -> {
                val index = if (bold && color.index in 0..7) color.index + 8 else color.index
                AnsiColorPalette.indexedArgb(index)
            }
            is TerminalColor.Rgb -> AnsiColorPalette.rgbArgb(color.red, color.green, color.blue)
        }

    private fun rawBackgroundArgb(defaultBackgroundArgb: Int): Int =
        when (val color = background) {
            is TerminalColor.Default -> defaultBackgroundArgb
            is TerminalColor.Indexed -> AnsiColorPalette.indexedArgb(color.index)
            is TerminalColor.Rgb -> AnsiColorPalette.rgbArgb(color.red, color.green, color.blue)
        }

    private fun normalForegroundArgb(defaultForegroundArgb: Int): Int {
        val base = rawForegroundArgb(defaultForegroundArgb) or 0xFF000000.toInt()
        return if (dim) TerminalAdditiveOptics.dimArgb(base) else base
    }

    /** Resolve the glyph color to ARGB, handling bold, dim and inverse. */
    fun resolvedForegroundArgb(
        defaultForegroundArgb: Int = TerminalAdditiveOptics.DEFAULT_FOREGROUND_ARGB,
        defaultBackgroundArgb: Int = TerminalAdditiveOptics.TRANSPARENT_BACKGROUND_ARGB,
    ): Int {
        if (inverse) {
            val bgRaw = rawBackgroundArgb(defaultBackgroundArgb)
            val r = (bgRaw ushr 16) and 0xFF
            val g = (bgRaw ushr 8) and 0xFF
            val b = bgRaw and 0xFF
            return if (background == TerminalColor.Default || TerminalAdditiveOptics.isDarkTransparent(r, g, b)) {
                0xFF000000.toInt()
            } else {
                bgRaw or 0xFF000000.toInt()
            }
        }
        return normalForegroundArgb(defaultForegroundArgb)
    }

    /**
     * Resolve the background cell color to ARGB. On Aura additive optics the
     * default background (and any dark/black background) becomes transparent.
     */
    fun resolvedBackgroundArgb(
        defaultForegroundArgb: Int = TerminalAdditiveOptics.DEFAULT_FOREGROUND_ARGB,
        defaultBackgroundArgb: Int = TerminalAdditiveOptics.TRANSPARENT_BACKGROUND_ARGB,
    ): Int {
        if (inverse) {
            return normalForegroundArgb(defaultForegroundArgb) or 0xFF000000.toInt()
        }
        return TerminalAdditiveOptics.backgroundArgbForDisplay(rawBackgroundArgb(defaultBackgroundArgb))
    }

    /** True when this cell's background should draw nothing on waveguides. */
    fun isBackgroundAdditiveTransparent(): Boolean {
        if (inverse) return false
        return resolvedBackgroundArgb() == TerminalAdditiveOptics.TRANSPARENT_BACKGROUND_ARGB
    }

    companion object {
        val DEFAULT: TerminalStyle = TerminalStyle()
    }
}

/** One character cell in the terminal grid. */
data class TerminalCell(
    val char: Char = ' ',
    val style: TerminalStyle = TerminalStyle.DEFAULT,
)

/** 0-based grid coordinate. */
data class TerminalPosition(
    val row: Int,
    val column: Int,
)

/** Inclusive text selection with normalized [start]/[end] ordering. */
data class TerminalSelection(
    val anchor: TerminalPosition,
    val focus: TerminalPosition,
) {
    val start: TerminalPosition
        get() = if (anchor.row < focus.row || (anchor.row == focus.row && anchor.column <= focus.column)) {
            anchor
        } else {
            focus
        }

    val end: TerminalPosition
        get() = if (anchor.row < focus.row || (anchor.row == focus.row && anchor.column <= focus.column)) {
            focus
        } else {
            anchor
        }

    val isCollapsed: Boolean
        get() = start == end
}

/** Immutable snapshot of the visible grid and cursor. */
data class TerminalSnapshot(
    val columns: Int,
    val rows: Int,
    val lines: List<String>,
    val cells: List<List<TerminalCell>>,
    val cursorRow: Int,
    val cursorColumn: Int,
    val wrapPending: Boolean,
    val scrollbackSize: Int,
    val scrollbackLimit: Int,
    val currentStyle: TerminalStyle,
    val selection: TerminalSelection?,
) {
    val visibleText: String
        get() = lines.joinToString("\n")

    val cursor: TerminalPosition
        get() = TerminalPosition(cursorRow, cursorColumn)

    val cursorLineText: String?
        get() = lines.getOrNull(cursorRow)
}

// ─────────────────────────────────────────────────────────────────────────────
// ANSI / VT100 Terminal Buffer
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Fixed-grid ANSI/VT100 terminal emulator with a bounded scrollback ring and
 * streaming escape-sequence parser.
 *
 * Supports SGR 16-color, xterm 256-color and 24-bit TrueColor, cursor movement,
 * erase-in-display/line, scrolling, insert/delete, OSC/DCS skipping, deferred
 * line wrap, 8-column tab stops, selection/copy, and additive-optics style
 * resolution for Aura waveguides.
 */
class AnsiTerminalBuffer(
    val columns: Int = DEFAULT_COLUMNS,
    val rows: Int = DEFAULT_ROWS,
    val scrollbackLimit: Int = DEFAULT_SCROLLBACK_LIMIT,
    val tabSize: Int = DEFAULT_TAB_SIZE,
) {
    init {
        require(columns > 0) { "columns must be positive" }
        require(rows > 0) { "rows must be positive" }
        require(scrollbackLimit >= 0) { "scrollbackLimit must be >= 0" }
        require(tabSize > 0) { "tabSize must be positive" }
    }

    private var grid: Array<Array<TerminalCell>> = Array(rows) { blankRow() }
    private val scrollback = ArrayDeque<Array<TerminalCell>>()

    var cursorRow: Int = 0
        private set
    var cursorColumn: Int = 0
        private set
    var wrapPending: Boolean = false
        private set

    var currentStyle: TerminalStyle = TerminalStyle.DEFAULT
        private set

    var selection: TerminalSelection? = null
        private set

    private var savedCursorRow: Int = 0
    private var savedCursorColumn: Int = 0
    private var savedStyle: TerminalStyle = TerminalStyle.DEFAULT
    private var hasSavedCursor: Boolean = false
    private var lastPrintedChar: Char = ' '

    private var parseState: ParseState = ParseState.GROUND
    private val csiBuffer = StringBuilder()

    private enum class ParseState {
        GROUND,
        ESCAPE,
        CSI,
        OSC,
        OSC_ESCAPE,
        CHARSET,
    }

    val scrollbackSize: Int
        get() = scrollback.size

    val isScrollbackAtCapacity: Boolean
        get() = scrollbackLimit > 0 && scrollback.size >= scrollbackLimit

    // ── Public feeding API ───────────────────────────────────────────────────

    /** Feed raw terminal text/escape sequences, preserving parser state across chunks. */
    fun feed(data: String) {
        for (ch in data) {
            consumeChar(ch)
        }
    }

    /** Decode UTF-8 bytes and feed them into the parser. */
    fun feedUtf8(bytes: ByteArray) {
        feed(String(bytes, Charsets.UTF_8))
    }

    /** Reset the grid, scrollback, parser, style, cursor and selection. */
    fun reset() {
        grid = Array(rows) { blankRow() }
        scrollback.clear()
        cursorRow = 0
        cursorColumn = 0
        wrapPending = false
        currentStyle = TerminalStyle.DEFAULT
        selection = null
        savedCursorRow = 0
        savedCursorColumn = 0
        savedStyle = TerminalStyle.DEFAULT
        hasSavedCursor = false
        lastPrintedChar = ' '
        parseState = ParseState.GROUND
        csiBuffer.setLength(0)
    }

    // ── Reading API ──────────────────────────────────────────────────────────

    fun cellAt(row: Int, column: Int): TerminalCell {
        require(row in 0 until rows) { "row $row out of bounds 0..${rows - 1}" }
        require(column in 0 until columns) { "column $column out of bounds 0..${columns - 1}" }
        return grid[row][column]
    }

    fun styleAt(row: Int, column: Int): TerminalStyle = cellAt(row, column).style

    fun rowText(row: Int): String {
        require(row in 0 until rows) { "row $row out of bounds 0..${rows - 1}" }
        return buildString(columns) {
            val cells = grid[row]
            for (column in 0 until columns) append(cells[column].char)
        }
    }

    fun visibleLines(): List<String> = (0 until rows).map { rowText(it) }

    /** Visible lines with trailing blank cells trimmed (ergonomic assertions/copy). */
    fun trimmedVisibleLines(): List<String> = visibleLines().map { it.trimEnd(' ') }

    fun visibleText(): String = visibleLines().joinToString("\n")

    /** Scrollback lines, oldest first, trailing blank padding trimmed. */
    fun scrollbackLines(): List<String> = scrollback.map { row ->
        buildString(columns) {
            for (cell in row) append(cell.char)
        }.trimEnd(' ')
    }

    fun scrollbackCellAt(row: Int, column: Int): TerminalCell {
        require(row in 0 until scrollback.size) { "scrollback row $row out of bounds" }
        require(column in 0 until columns) { "column $column out of bounds 0..${columns - 1}" }
        return scrollback[row][column]
    }

    fun clearScrollback() {
        scrollback.clear()
    }

    fun snapshot(): TerminalSnapshot = TerminalSnapshot(
        columns = columns,
        rows = rows,
        lines = visibleLines(),
        cells = (0 until rows).map { r -> grid[r].toList() },
        cursorRow = cursorRow,
        cursorColumn = cursorColumn,
        wrapPending = wrapPending,
        scrollbackSize = scrollback.size,
        scrollbackLimit = scrollbackLimit,
        currentStyle = currentStyle,
        selection = selection,
    )

    // ── Selection & copy ─────────────────────────────────────────────────────

    fun select(anchor: TerminalPosition, focus: TerminalPosition): TerminalSelection {
        val normalizedAnchor = clampPosition(anchor)
        val normalizedFocus = clampPosition(focus)
        val created = TerminalSelection(normalizedAnchor, normalizedFocus)
        selection = created
        return created
    }

    fun selectRange(startRow: Int, startColumn: Int, endRow: Int, endColumn: Int): TerminalSelection =
        select(TerminalPosition(startRow, startColumn), TerminalPosition(endRow, endColumn))

    fun beginSelection(row: Int, column: Int): TerminalSelection {
        val position = clampPosition(TerminalPosition(row, column))
        val created = TerminalSelection(position, position)
        selection = created
        return created
    }

    fun extendSelection(row: Int, column: Int): TerminalSelection {
        val anchor = selection?.anchor ?: clampPosition(TerminalPosition(row, column))
        val focus = clampPosition(TerminalPosition(row, column))
        val created = TerminalSelection(anchor, focus)
        selection = created
        return created
    }

    fun clearSelection() {
        selection = null
    }

    fun copySelection(): String = selectedText(selection)

    fun copySelection(selection: TerminalSelection?): String = selectedText(selection)

    fun selectedText(selection: TerminalSelection?): String {
        if (selection == null) return ""
        val start = clampPosition(selection.start)
        val end = clampPosition(selection.end)
        if (start == end) return ""
        val output = StringBuilder()
        for (row in start.row..end.row) {
            if (row > start.row) output.append('\n')
            val fromColumn = if (row == start.row) start.column else 0
            val toColumn = if (row == end.row) end.column else columns - 1
            val line = StringBuilder()
            if (toColumn >= fromColumn) {
                for (column in fromColumn..toColumn) {
                    line.append(grid[row][column].char)
                }
            }
            output.append(line.toString().trimEnd(' '))
        }
        return output.toString()
    }

    fun selectedText(): String = selectedText(selection)

    private fun clampPosition(position: TerminalPosition): TerminalPosition = TerminalPosition(
        row = position.row.coerceIn(0, rows - 1),
        column = position.column.coerceIn(0, columns - 1),
    )

    // ── Streaming parser ─────────────────────────────────────────────────────

    private fun consumeChar(ch: Char) {
        when (parseState) {
            ParseState.GROUND -> consumeGround(ch)
            ParseState.ESCAPE -> consumeEscape(ch)
            ParseState.CSI -> consumeCsi(ch)
            ParseState.OSC -> consumeOsc(ch)
            ParseState.OSC_ESCAPE -> consumeOscEscape(ch)
            ParseState.CHARSET -> parseState = ParseState.GROUND
        }
    }

    private fun consumeGround(ch: Char) {
        when (ch) {
            '\u001b' -> {
                parseState = ParseState.ESCAPE
            }
            '\u009b' -> {
                csiBuffer.setLength(0)
                parseState = ParseState.CSI
            }
            '\r' -> {
                cursorColumn = 0
                wrapPending = false
            }
            '\n' -> {
                lineFeed()
            }
            '\b' -> {
                if (wrapPending) {
                    wrapPending = false
                } else if (cursorColumn > 0) {
                    cursorColumn -= 1
                }
            }
            '\t' -> {
                val nextStop = ((cursorColumn / tabSize) + 1) * tabSize
                cursorColumn = nextStop.coerceAtMost(columns - 1)
                wrapPending = false
            }
            '\u0007', '\u0000' -> Unit
            else -> {
                if (ch.code < 0x20 || ch.code == 0x7F) {
                    // Other C0 controls are ignored.
                } else {
                    putChar(ch)
                }
            }
        }
    }

    private fun consumeEscape(ch: Char) {
        when (ch) {
            '[' -> {
                csiBuffer.setLength(0)
                parseState = ParseState.CSI
            }
            ']' -> parseState = ParseState.OSC
            'P', '^', '_', 'X' -> parseState = ParseState.OSC
            '(', ')', '*', '+', '-', '.', '/' -> parseState = ParseState.CHARSET
            '7' -> {
                saveCursor()
                parseState = ParseState.GROUND
            }
            '8' -> {
                restoreCursor()
                parseState = ParseState.GROUND
            }
            'c' -> reset()
            'D' -> {
                lineFeed()
                parseState = ParseState.GROUND
            }
            'E' -> {
                cursorColumn = 0
                lineFeed()
                parseState = ParseState.GROUND
            }
            'M' -> {
                reverseIndex()
                parseState = ParseState.GROUND
            }
            else -> parseState = ParseState.GROUND
        }
    }

    private fun consumeCsi(ch: Char) {
        val code = ch.code
        when {
            ch == '\u001b' -> {
                csiBuffer.setLength(0)
                parseState = ParseState.ESCAPE
            }
            code in 0x40..0x7E -> {
                val parameters = csiBuffer.toString()
                csiBuffer.setLength(0)
                parseState = ParseState.GROUND
                handleCsi(parameters, ch)
            }
            code in 0x20..0x3F -> {
                if (csiBuffer.length < 128) csiBuffer.append(ch)
            }
            else -> Unit
        }
    }

    private fun consumeOsc(ch: Char) {
        when (ch) {
            '\u0007' -> parseState = ParseState.GROUND
            '\u001b' -> parseState = ParseState.OSC_ESCAPE
            else -> Unit
        }
    }

    private fun consumeOscEscape(ch: Char) {
        when (ch) {
            '\\' -> parseState = ParseState.GROUND
            '\u001b' -> parseState = ParseState.OSC_ESCAPE
            else -> parseState = ParseState.OSC
        }
    }

    // ── CSI dispatch ─────────────────────────────────────────────────────────

    private fun handleCsi(rawParameters: String, final: Char) {
        if (rawParameters.isNotEmpty() && rawParameters[0] in "?>=<") {
            // Private modes (cursor visibility, alt screen, bracketed paste) are ignored.
            return
        }
        if (final == 'm') {
            applySgr(rawParameters)
            return
        }
        val parameters = parseCsiParameters(rawParameters)
        when (final) {
            'A' -> cursorUp(csiCount(parameters, 0))
            'B' -> cursorDown(csiCount(parameters, 0))
            'C' -> cursorForward(csiCount(parameters, 0))
            'D' -> cursorBackward(csiCount(parameters, 0))
            'E' -> {
                cursorDown(csiCount(parameters, 0))
                cursorColumn = 0
            }
            'F' -> {
                cursorUp(csiCount(parameters, 0))
                cursorColumn = 0
            }
            'G', '`' -> {
                cursorColumn = (csiValue(parameters, 0, 1) - 1).coerceIn(0, columns - 1)
                wrapPending = false
            }
            'H', 'f' -> {
                val row = csiValue(parameters, 0, 1)
                val column = csiValue(parameters, 1, 1)
                cursorRow = (row - 1).coerceIn(0, rows - 1)
                cursorColumn = (column - 1).coerceIn(0, columns - 1)
                wrapPending = false
            }
            'd' -> {
                cursorRow = (csiValue(parameters, 0, 1) - 1).coerceIn(0, rows - 1)
                wrapPending = false
            }
            'J' -> eraseInDisplay(parameters.getOrNull(0) ?: 0)
            'K' -> eraseInLine(parameters.getOrNull(0) ?: 0)
            'X' -> eraseCharacters(csiCount(parameters, 0))
            'L' -> insertLines(csiCount(parameters, 0))
            'M' -> deleteLines(csiCount(parameters, 0))
            '@' -> insertCharacters(csiCount(parameters, 0))
            'P' -> deleteCharacters(csiCount(parameters, 0))
            'S' -> scrollUp(csiCount(parameters, 0).coerceAtMost(rows))
            'T' -> scrollDown(csiCount(parameters, 0).coerceAtMost(rows))
            'b' -> {
                if (lastPrintedChar != ' ') {
                    val count = csiCount(parameters, 0).coerceAtMost(columns * rows)
                    repeat(count) { putChar(lastPrintedChar) }
                }
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            else -> Unit // 'n', 'c', 'h', 'l', 'r', 'g', etc. are non-visual / ignored.
        }
    }

    private fun parseCsiParameters(raw: String): List<Int?> {
        if (raw.isEmpty()) return emptyList()
        return raw.split(';').map { token ->
            val head = token.substringBefore(':')
            if (head.isEmpty()) null else head.toIntOrNull()
        }
    }

    private fun csiCount(parameters: List<Int?>, index: Int): Int {
        val value = parameters.getOrNull(index) ?: return 1
        return if (value <= 0) 1 else value
    }

    private fun csiValue(parameters: List<Int?>, index: Int, default: Int): Int {
        val value = parameters.getOrNull(index) ?: return default
        return if (value <= 0) default else value
    }

    // ── SGR ──────────────────────────────────────────────────────────────────

    private fun applySgr(raw: String) {
        if (raw.isEmpty()) {
            currentStyle = TerminalStyle.DEFAULT
            return
        }
        val tokens = raw.split(';')
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (token.contains(':')) {
                applyColonSgrToken(token)
                index += 1
                continue
            }
            val code = if (token.isEmpty()) 0 else token.toIntOrNull() ?: 0
            when {
                code == 0 -> currentStyle = TerminalStyle.DEFAULT
                code == 1 -> currentStyle = currentStyle.copy(bold = true)
                code == 2 -> currentStyle = currentStyle.copy(dim = true)
                code == 3 -> currentStyle = currentStyle.copy(italic = true)
                code == 4 -> currentStyle = currentStyle.copy(underline = true)
                code == 7 -> currentStyle = currentStyle.copy(inverse = true)
                code == 21 -> currentStyle = currentStyle.copy(bold = false)
                code == 22 -> currentStyle = currentStyle.copy(bold = false, dim = false)
                code == 23 -> currentStyle = currentStyle.copy(italic = false)
                code == 24 -> currentStyle = currentStyle.copy(underline = false)
                code == 27 -> currentStyle = currentStyle.copy(inverse = false)
                code in 30..37 -> currentStyle = currentStyle.copy(foreground = TerminalColor.Indexed(code - 30))
                code == 38 -> {
                    val consumed = applyExtendedColor(tokens, index, isForeground = true)
                    if (consumed > 0) {
                        index += consumed
                    }
                }
                code == 39 -> currentStyle = currentStyle.copy(foreground = TerminalColor.Default)
                code in 40..47 -> currentStyle = currentStyle.copy(background = TerminalColor.Indexed(code - 40))
                code == 48 -> {
                    val consumed = applyExtendedColor(tokens, index, isForeground = false)
                    if (consumed > 0) {
                        index += consumed
                    }
                }
                code == 49 -> currentStyle = currentStyle.copy(background = TerminalColor.Default)
                code in 90..97 -> currentStyle = currentStyle.copy(foreground = TerminalColor.Indexed(code - 90 + 8))
                code in 100..107 -> currentStyle = currentStyle.copy(background = TerminalColor.Indexed(code - 100 + 8))
                else -> Unit
            }
            index += 1
        }
    }

    /**
     * Consume the parameter tokens following 38/48. Returns how many extra
     * tokens were consumed (so the caller can advance past them).
     */
    private fun applyExtendedColor(tokens: List<String>, startIndex: Int, isForeground: Boolean): Int {
        val mode = tokens.getOrNull(startIndex + 1)?.trim()?.toIntOrNull() ?: return 0
        return when (mode) {
            5 -> {
                val paletteIndex = tokens.getOrNull(startIndex + 2)?.trim()?.toIntOrNull() ?: return 0
                val color = TerminalColor.Indexed(paletteIndex.coerceIn(0, 255))
                currentStyle = if (isForeground) {
                    currentStyle.copy(foreground = color)
                } else {
                    currentStyle.copy(background = color)
                }
                2
            }
            2 -> {
                val red = tokens.getOrNull(startIndex + 2)?.trim()?.toIntOrNull() ?: return 0
                val green = tokens.getOrNull(startIndex + 3)?.trim()?.toIntOrNull() ?: return 0
                val blue = tokens.getOrNull(startIndex + 4)?.trim()?.toIntOrNull() ?: return 0
                val color = TerminalColor.Rgb(
                    red = red.coerceIn(0, 255),
                    green = green.coerceIn(0, 255),
                    blue = blue.coerceIn(0, 255),
                )
                currentStyle = if (isForeground) {
                    currentStyle.copy(foreground = color)
                } else {
                    currentStyle.copy(background = color)
                }
                4
            }
            else -> 0
        }
    }

    private fun applyColonSgrToken(token: String) {
        val parts = token.split(':')
        val code = parts.getOrNull(0)?.toIntOrNull() ?: return
        when (code) {
            4 -> currentStyle = currentStyle.copy(underline = parts.getOrNull(1) != "0")
            38, 48 -> {
                val isForeground = code == 38
                when (parts.getOrNull(1)) {
                    "5" -> {
                        val paletteIndex = (parts.getOrNull(2)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                        val color = TerminalColor.Indexed(paletteIndex)
                        currentStyle = if (isForeground) {
                            currentStyle.copy(foreground = color)
                        } else {
                            currentStyle.copy(background = color)
                        }
                    }
                    "2" -> {
                        val tail = parts.drop(2)
                        val r = tail.getOrNull(tail.size - 3)?.toIntOrNull() ?: 0
                        val g = tail.getOrNull(tail.size - 2)?.toIntOrNull() ?: 0
                        val b = tail.getOrNull(tail.size - 1)?.toIntOrNull() ?: 0
                        val color = TerminalColor.Rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
                        currentStyle = if (isForeground) {
                            currentStyle.copy(foreground = color)
                        } else {
                            currentStyle.copy(background = color)
                        }
                    }
                }
            }
            else -> {
                val codeString = parts[0]
                applySgr(codeString)
            }
        }
    }

    // ── Cursor movement & scrolling ──────────────────────────────────────────

    private fun cursorUp(count: Int) {
        cursorRow = (cursorRow.toLong() - count.coerceAtLeast(0).toLong()).coerceIn(0L, (rows - 1).toLong()).toInt()
        wrapPending = false
    }

    private fun cursorDown(count: Int) {
        cursorRow = (cursorRow.toLong() + count.coerceAtLeast(0).toLong()).coerceIn(0L, (rows - 1).toLong()).toInt()
        wrapPending = false
    }

    private fun cursorForward(count: Int) {
        cursorColumn = (cursorColumn.toLong() + count.coerceAtLeast(0).toLong()).coerceIn(0L, (columns - 1).toLong()).toInt()
        wrapPending = false
    }

    private fun cursorBackward(count: Int) {
        cursorColumn = (cursorColumn.toLong() - count.coerceAtLeast(0).toLong()).coerceIn(0L, (columns - 1).toLong()).toInt()
        wrapPending = false
    }

    private fun saveCursor() {
        savedCursorRow = cursorRow
        savedCursorColumn = cursorColumn
        savedStyle = currentStyle
        hasSavedCursor = true
        wrapPending = false
    }

    private fun restoreCursor() {
        if (!hasSavedCursor) return
        cursorRow = savedCursorRow.coerceIn(0, rows - 1)
        cursorColumn = savedCursorColumn.coerceIn(0, columns - 1)
        currentStyle = savedStyle
        wrapPending = false
    }

    private fun lineFeed() {
        wrapPending = false
        if (cursorRow >= rows - 1) {
            scrollUp(1)
            cursorRow = rows - 1
        } else {
            cursorRow += 1
        }
    }

    private fun reverseIndex() {
        wrapPending = false
        if (cursorRow <= 0) {
            scrollDown(1)
            cursorRow = 0
        } else {
            cursorRow -= 1
        }
    }

    private fun scrollUp(count: Int) {
        repeat(count) {
            if (scrollbackLimit > 0) {
                scrollback.addLast(grid[0].copyOf())
                while (scrollback.size > scrollbackLimit) {
                    scrollback.removeFirst()
                }
            }
            for (row in 0 until rows - 1) {
                grid[row] = grid[row + 1]
            }
            grid[rows - 1] = blankRow()
        }
    }

    private fun scrollDown(count: Int) {
        repeat(count) {
            for (row in rows - 1 downTo 1) {
                grid[row] = grid[row - 1]
            }
            grid[0] = blankRow()
        }
    }

    // ── Editing ──────────────────────────────────────────────────────────────

    private fun putChar(ch: Char) {
        if (wrapPending) {
            wrapPending = false
            cursorColumn = 0
            lineFeed()
        }
        grid[cursorRow][cursorColumn] = TerminalCell(ch, currentStyle)
        lastPrintedChar = ch
        if (cursorColumn >= columns - 1) {
            wrapPending = true
        } else {
            cursorColumn += 1
        }
    }

    private fun eraseInDisplay(mode: Int) {
        when (mode) {
            0 -> {
                for (column in cursorColumn until columns) {
                    grid[cursorRow][column] = BLANK_CELL
                }
                for (row in cursorRow + 1 until rows) {
                    grid[row] = blankRow()
                }
            }
            1 -> {
                for (row in 0 until cursorRow) {
                    grid[row] = blankRow()
                }
                for (column in 0..cursorColumn) {
                    grid[cursorRow][column] = BLANK_CELL
                }
            }
            2 -> {
                for (row in 0 until rows) {
                    grid[row] = blankRow()
                }
            }
            3 -> scrollback.clear()
            else -> Unit
        }
        wrapPending = false
    }

    private fun eraseInLine(mode: Int) {
        when (mode) {
            0 -> {
                for (column in cursorColumn until columns) {
                    grid[cursorRow][column] = BLANK_CELL
                }
            }
            1 -> {
                for (column in 0..cursorColumn) {
                    grid[cursorRow][column] = BLANK_CELL
                }
            }
            2 -> {
                for (column in 0 until columns) {
                    grid[cursorRow][column] = BLANK_CELL
                }
            }
            else -> Unit
        }
        wrapPending = false
    }

    private fun eraseCharacters(count: Int) {
        val usable = count.coerceAtMost(columns - cursorColumn)
        for (column in cursorColumn until cursorColumn + usable) {
            grid[cursorRow][column] = BLANK_CELL
        }
        wrapPending = false
    }

    private fun insertCharacters(count: Int) {
        val usable = count.coerceAtMost(columns - cursorColumn)
        if (usable <= 0) return
        val row = grid[cursorRow]
        for (column in columns - 1 downTo cursorColumn + usable) {
            row[column] = row[column - usable]
        }
        for (column in cursorColumn until cursorColumn + usable) {
            row[column] = BLANK_CELL
        }
        wrapPending = false
    }

    private fun deleteCharacters(count: Int) {
        val usable = count.coerceAtMost(columns - cursorColumn)
        if (usable <= 0) return
        val row = grid[cursorRow]
        for (column in cursorColumn until columns - usable) {
            row[column] = row[column + usable]
        }
        for (column in columns - usable until columns) {
            row[column] = BLANK_CELL
        }
        wrapPending = false
    }

    private fun insertLines(count: Int) {
        val usable = count.coerceAtMost(rows - cursorRow)
        if (usable <= 0) return
        for (row in rows - 1 downTo cursorRow + usable) {
            grid[row] = grid[row - usable]
        }
        for (row in cursorRow until cursorRow + usable) {
            grid[row] = blankRow()
        }
        cursorColumn = 0
        wrapPending = false
    }

    private fun deleteLines(count: Int) {
        val usable = count.coerceAtMost(rows - cursorRow)
        if (usable <= 0) return
        for (row in cursorRow until rows - usable) {
            grid[row] = grid[row + usable]
        }
        for (row in rows - usable until rows) {
            grid[row] = blankRow()
        }
        cursorColumn = 0
        wrapPending = false
    }

    private fun blankRow(): Array<TerminalCell> = Array(columns) { BLANK_CELL }

    companion object {
        const val DEFAULT_COLUMNS = 120
        const val DEFAULT_ROWS = 36
        const val DEFAULT_SCROLLBACK_LIMIT = 2000
        const val DEFAULT_TAB_SIZE = 8

        private val BLANK_CELL = TerminalCell(' ', TerminalStyle.DEFAULT)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// SSH Host Profiles
// ─────────────────────────────────────────────────────────────────────────────

/** Supported SSH authentication mechanisms. Secrets are never stored here. */
enum class SshAuthMethod {
    /** Public-key auth via an external key/agent reference. */
    ED25519_KEY,

    /** SSH agent forwarding (`ssh -A`). */
    AGENT_FORWARD,

    /** Password auth handled interactively by the host credential UI. */
    PASSWORD,
}

/** One SSH jump hop (`ssh -J user@host:port`). */
data class SshJumpHost(
    val host: String,
    val port: Int = SshHostProfile.DEFAULT_SSH_PORT,
    val username: String,
) {
    val destination: String
        get() = if (port == SshHostProfile.DEFAULT_SSH_PORT) {
            "$username@$host"
        } else {
            "$username@$host:$port"
        }
}

/**
 * Connection metadata for one SSH destination.
 *
 * Deliberately contains no password or private-key material: [keyReference]
 * is only an opaque alias/path for an external key store, and [authMethod]
 * selects how the platform credential layer authenticates. Use
 * [redactedSummary] for logs; it never emits credential content.
 */
data class SshHostProfile(
    val id: String,
    val label: String,
    val host: String,
    val port: Int = DEFAULT_SSH_PORT,
    val username: String,
    val authMethod: SshAuthMethod = SshAuthMethod.ED25519_KEY,
    val keepAliveIntervalSeconds: Int = DEFAULT_KEEPALIVE_SECONDS,
    val startupCommand: String? = null,
    val jumpHost: SshJumpHost? = null,
    /** Opaque external key alias/path only — never private-key bytes. */
    val keyReference: String? = null,
) {
    val target: String
        get() = "$username@$host"

    val endpoint: String
        get() = "$host:$port"

    val hasJumpHost: Boolean
        get() = jumpHost != null

    val normalizedStartupCommand: String?
        get() = startupCommand?.trim()?.takeIf { it.isNotEmpty() }

    val normalizedKeyReference: String?
        get() = keyReference?.trim()?.takeIf { it.isNotEmpty() }

    /** Safe log line with connection metadata only. */
    fun redactedSummary(): String {
        val jumpText = jumpHost?.let { "${it.username}@${it.host}:${it.port}" } ?: "direct"
        return "ssh profile id=$id label=$label target=$target port=$port auth=$authMethod keepAlive=${keepAliveIntervalSeconds}s jump=$jumpText"
    }

    /** Build the equivalent ssh command line without any credential material. */
    fun toSshCommand(): String {
        val parts = mutableListOf("ssh")
        parts += "-p"
        parts += port.toString()
        parts += "-o"
        parts += "ServerAliveInterval=$keepAliveIntervalSeconds"
        when (authMethod) {
            SshAuthMethod.ED25519_KEY -> {
                normalizedKeyReference?.let { reference ->
                    parts += "-i"
                    parts += reference
                }
            }
            SshAuthMethod.AGENT_FORWARD -> parts += "-A"
            SshAuthMethod.PASSWORD -> Unit // interactive prompt; no secret on the command line
        }
        jumpHost?.let { jump ->
            parts += "-J"
            parts += jump.destination
        }
        parts += target
        normalizedStartupCommand?.let { command -> parts += command }
        return parts.joinToString(" ")
    }

    companion object {
        const val DEFAULT_SSH_PORT = 22
        const val DEFAULT_KEEPALIVE_SECONDS = 30
        const val MIN_PORT = 1
        const val MAX_PORT = 65535
        const val MAX_KEEPALIVE_SECONDS = 3600
    }
}

/** Result of validating/saving an SSH host profile. */
data class SshProfileSaveResult(
    val profile: SshHostProfile?,
    val errors: List<String>,
) {
    val saved: Boolean
        get() = profile != null && errors.isEmpty()
}

/** Validates and persists SSH host profiles without ever storing secrets. */
class SshHostProfileManager(
    initialProfiles: List<SshHostProfile> = emptyList(),
    private val idGenerator: () -> String = { "ssh-" + UUID.randomUUID().toString().take(8) },
) {
    private val _profiles = MutableStateFlow(initialProfiles.toList())
    val profiles: StateFlow<List<SshHostProfile>> = _profiles

    val allProfiles: List<SshHostProfile>
        get() = _profiles.value

    fun validate(profile: SshHostProfile): List<String> = validateSshProfile(profile)

    fun findProfile(id: String): SshHostProfile? = _profiles.value.firstOrNull { it.id == id }

    fun searchProfiles(query: String): List<SshHostProfile> {
        val needle = query.trim()
        if (needle.isEmpty()) return _profiles.value
        return _profiles.value.filter { profile ->
            profile.label.contains(needle, ignoreCase = true) ||
                profile.host.contains(needle, ignoreCase = true) ||
                profile.username.contains(needle, ignoreCase = true) ||
                profile.id.contains(needle, ignoreCase = true)
        }
    }

    fun createProfile(
        label: String,
        host: String,
        username: String,
        port: Int = SshHostProfile.DEFAULT_SSH_PORT,
        authMethod: SshAuthMethod = SshAuthMethod.ED25519_KEY,
        keepAliveIntervalSeconds: Int = SshHostProfile.DEFAULT_KEEPALIVE_SECONDS,
        startupCommand: String? = null,
        jumpHost: SshJumpHost? = null,
        keyReference: String? = null,
    ): SshProfileSaveResult {
        val candidate = SshHostProfile(
            id = generateUniqueId(),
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
        return addProfile(candidate)
    }

    fun addProfile(profile: SshHostProfile): SshProfileSaveResult {
        val errors = validate(profile).toMutableList()
        if (errors.isEmpty() && _profiles.value.any { it.id == profile.id }) {
            errors += "duplicate profile id: ${profile.id}"
        }
        if (errors.isNotEmpty()) return SshProfileSaveResult(null, errors)
        _profiles.value = _profiles.value + profile
        return SshProfileSaveResult(profile, emptyList())
    }

    fun updateProfile(profile: SshHostProfile): SshProfileSaveResult {
        val errors = validate(profile).toMutableList()
        if (errors.isEmpty() && _profiles.value.none { it.id == profile.id }) {
            errors += "unknown profile id: ${profile.id}"
        }
        if (errors.isNotEmpty()) return SshProfileSaveResult(null, errors)
        _profiles.value = _profiles.value.map { existing -> if (existing.id == profile.id) profile else existing }
        return SshProfileSaveResult(profile, emptyList())
    }

    fun removeProfile(id: String): SshHostProfile? {
        val existing = findProfile(id) ?: return null
        _profiles.value = _profiles.value.filterNot { it.id == id }
        return existing
    }

    fun connectionCommand(profileId: String): String? = findProfile(profileId)?.toSshCommand()

    fun logSummary(profileId: String): String? = findProfile(profileId)?.redactedSummary()

    private fun generateUniqueId(): String {
        val taken = _profiles.value.map { it.id }.toSet()
        val candidate = idGenerator().ifBlank { "ssh-profile" }
        if (candidate !in taken) return candidate
        var suffix = 2
        while ("$candidate-$suffix" in taken) suffix += 1
        return "$candidate-$suffix"
    }

    companion object {
        private val HOST_PATTERN = Regex("^[A-Za-z0-9._:\\[\\]-]+$")
        private val USER_PATTERN = Regex("^[A-Za-z0-9._-]+$")

        /** Static validation shared by the manager and direct profile callers. */
        fun validateSshProfile(profile: SshHostProfile): List<String> {
            val errors = mutableListOf<String>()
            if (profile.id.isBlank()) errors += "id must not be blank"
            if (profile.label.isBlank()) errors += "label must not be blank"
            if (profile.host.isBlank()) {
                errors += "host must not be blank"
            } else if (!HOST_PATTERN.matches(profile.host)) {
                errors += "host contains unsupported characters"
            }
            if (profile.username.isBlank()) {
                errors += "username must not be blank"
            } else if (!USER_PATTERN.matches(profile.username)) {
                errors += "username contains unsupported characters"
            }
            if (profile.port !in SshHostProfile.MIN_PORT..SshHostProfile.MAX_PORT) {
                errors += "port must be in ${SshHostProfile.MIN_PORT}..${SshHostProfile.MAX_PORT}"
            }
            if (profile.keepAliveIntervalSeconds !in 0..SshHostProfile.MAX_KEEPALIVE_SECONDS) {
                errors += "keepAliveIntervalSeconds must be in 0..${SshHostProfile.MAX_KEEPALIVE_SECONDS}"
            }
            profile.normalizedStartupCommand?.let { command ->
                if (command.any { it == '\n' || it == '\r' || it.code < 0x20 }) {
                    errors += "startupCommand must be a single line"
                }
            }
            profile.jumpHost?.let { jump ->
                if (jump.host.isBlank() || !HOST_PATTERN.matches(jump.host)) {
                    errors += "jumpHost.host is invalid"
                }
                if (jump.username.isBlank() || !USER_PATTERN.matches(jump.username)) {
                    errors += "jumpHost.username is invalid"
                }
                if (jump.port !in SshHostProfile.MIN_PORT..SshHostProfile.MAX_PORT) {
                    errors += "jumpHost.port must be in ${SshHostProfile.MIN_PORT}..${SshHostProfile.MAX_PORT}"
                }
            }
            profile.normalizedKeyReference?.let { reference ->
                if (reference.any { it == '\n' || it == '\r' }) {
                    errors += "keyReference must be a single line"
                }
            }
            return errors
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Command History + Reverse Search
// ─────────────────────────────────────────────────────────────────────────────

/** Bounded shell command history with Ctrl+R-style reverse substring search. */
class TerminalCommandHistory(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val entries = ArrayList<String>()

    val size: Int
        get() = entries.size

    fun entries(): List<String> = entries.toList()

    fun entryAt(index: Int): String? = entries.getOrNull(index)

    fun last(): String? = entries.lastOrNull()

    /**
     * Append a command. Blank commands and immediate consecutive duplicates are
     * ignored (matching common shell behaviour). Returns true when appended.
     */
    fun add(command: String): Boolean {
        val normalized = command.trim()
        if (normalized.isEmpty()) return false
        if (entries.lastOrNull() == normalized) return false
        entries.add(normalized)
        while (entries.size > maxEntries) {
            entries.removeAt(0)
        }
        return true
    }

    fun clear() {
        entries.clear()
    }

    /**
     * Find the newest entry strictly before [beforeIndex] containing [query].
     * Returns the entry index or -1. Pass a previous match's index as
     * `beforeIndex` to step further back (Ctrl+R cycling).
     */
    fun reverseSearch(
        query: String,
        beforeIndex: Int = Int.MAX_VALUE,
        ignoreCase: Boolean = true,
    ): Int {
        if (entries.isEmpty()) return -1
        val exclusiveUpper = if (beforeIndex == Int.MAX_VALUE) entries.size else beforeIndex
        var index = minOf(exclusiveUpper - 1, entries.lastIndex)
        while (index >= 0) {
            val candidate = entries[index]
            val matches = if (query.isEmpty()) {
                true
            } else {
                candidate.contains(query, ignoreCase = ignoreCase)
            }
            if (matches) return index
            index -= 1
        }
        return -1
    }

    fun reverseSearchMatch(
        query: String,
        paneId: String,
        beforeIndex: Int = Int.MAX_VALUE,
        ignoreCase: Boolean = true,
    ): HistorySearchMatch? {
        val index = reverseSearch(query, beforeIndex, ignoreCase)
        if (index < 0) return null
        return HistorySearchMatch(paneId = paneId, index = index, command = entries[index])
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 500
    }
}

/** One reverse-history-search result bound to a pane. */
data class HistorySearchMatch(
    val paneId: String,
    val index: Int,
    val command: String,
)

// ─────────────────────────────────────────────────────────────────────────────
// Multiplexed Spatial Terminal Panes
// ─────────────────────────────────────────────────────────────────────────────

/** Split direction: HORIZONTAL stacks top/bottom, VERTICAL places left/right. */
enum class PaneSplitDirection {
    HORIZONTAL,
    VERTICAL,
}

/** Spatial focus navigation direction between panes. */
enum class PaneFocusDirection {
    LEFT,
    RIGHT,
    UP,
    DOWN,
}

/** Binary split tree describing a tab's pane layout. */
sealed interface PaneLayout {
    data class Leaf(val paneId: String) : PaneLayout

    data class Split(
        val direction: PaneSplitDirection,
        val first: PaneLayout,
        val second: PaneLayout,
        val ratio: Float = 0.5f,
    ) : PaneLayout
}

/** Immutable pane summary exposed through [TerminalMuxState]. */
data class TerminalPaneInfo(
    val id: String,
    val title: String,
    val columns: Int,
    val rows: Int,
    val cursorRow: Int,
    val cursorColumn: Int,
    val historySize: Int,
    val scrollbackSize: Int,
)

/** Immutable tab summary exposed through [TerminalMuxState]. */
data class TerminalTabInfo(
    val id: String,
    val title: String,
    val layout: PaneLayout,
    val panes: List<TerminalPaneInfo>,
    val activePaneId: String,
) {
    val paneIds: List<String>
        get() = panes.map { it.id }

    val paneCount: Int
        get() = panes.size

    val activePane: TerminalPaneInfo?
        get() = panes.firstOrNull { it.id == activePaneId }
}

/** Immutable multiplexer state published on [SpatialTerminalMultiplexer.state]. */
data class TerminalMuxState(
    val tabs: List<TerminalTabInfo> = emptyList(),
    val activeTabId: String? = null,
    val broadcastInput: Boolean = false,
) {
    val activeTab: TerminalTabInfo?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()

    val activePaneId: String?
        get() = activeTab?.activePaneId

    val activePane: TerminalPaneInfo?
        get() = activeTab?.activePane

    val tabCount: Int
        get() = tabs.size

    val paneCount: Int
        get() = tabs.sumOf { it.panes.size }

    val allPanes: List<TerminalPaneInfo>
        get() = tabs.flatMap { it.panes }
}

/**
 * Multiplexed spatial terminal engine.
 *
 * Owns tabs, binary split layouts, per-pane [AnsiTerminalBuffer] instances and
 * command histories. Publishes immutable topology/cursor snapshots via
 * [state] and supports directional focus, broadcast input and Ctrl+R reverse
 * history search.
 */
class SpatialTerminalMultiplexer(
    private val defaultColumns: Int = AnsiTerminalBuffer.DEFAULT_COLUMNS,
    private val defaultRows: Int = AnsiTerminalBuffer.DEFAULT_ROWS,
    private val scrollbackLimit: Int = AnsiTerminalBuffer.DEFAULT_SCROLLBACK_LIMIT,
    private val historyLimit: Int = TerminalCommandHistory.DEFAULT_MAX_ENTRIES,
    private val tabIdGenerator: () -> String = { "tab-" + UUID.randomUUID().toString().take(8) },
    private val paneIdGenerator: () -> String = { "pane-" + UUID.randomUUID().toString().take(8) },
    createInitialTab: Boolean = true,
) {
    init {
        require(defaultColumns > 0) { "defaultColumns must be positive" }
        require(defaultRows > 0) { "defaultRows must be positive" }
        require(scrollbackLimit >= 0) { "scrollbackLimit must be >= 0" }
        require(historyLimit > 0) { "historyLimit must be positive" }
    }

    private class PaneRuntime(
        val id: String,
        var title: String,
        val buffer: AnsiTerminalBuffer,
        val history: TerminalCommandHistory,
    )

    private class TabRuntime(
        val id: String,
        var title: String,
        var layout: PaneLayout,
        var activePaneId: String,
    )

    private class PaneRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    private val tabs = ArrayList<TabRuntime>()
    private val panes = LinkedHashMap<String, PaneRuntime>()
    private var activeTabId: String? = null
    private var broadcastInput: Boolean = false

    private val _state = MutableStateFlow(TerminalMuxState())
    val state: StateFlow<TerminalMuxState> = _state

    init {
        if (createInitialTab) {
            createTab()
        }
    }

    // ── Lookups ──────────────────────────────────────────────────────────────

    fun buffer(paneId: String): AnsiTerminalBuffer? = panes[paneId]?.buffer

    fun activeBuffer(): AnsiTerminalBuffer? {
        val paneId = state.value.activePaneId ?: return null
        return panes[paneId]?.buffer
    }

    fun commandHistory(paneId: String? = null): List<String> {
        val targetId = paneId ?: state.value.activePaneId ?: return emptyList()
        return panes[targetId]?.history?.entries() ?: emptyList()
    }

    fun historyObject(paneId: String? = null): TerminalCommandHistory? {
        val targetId = paneId ?: state.value.activePaneId ?: return null
        return panes[targetId]?.history
    }

    // ── Tab lifecycle ────────────────────────────────────────────────────────

    @Synchronized
    fun createTab(
        title: String? = null,
        select: Boolean = true,
        paneTitle: String? = null,
    ): TerminalTabInfo {
        val tabId = uniqueId(tabIdGenerator(), tabs.map { it.id }.toSet(), "tab")
        val paneId = uniqueId(paneIdGenerator(), panes.keys.toSet(), "pane")
        val paneRuntime = PaneRuntime(
            id = paneId,
            title = paneTitle?.takeIf { it.isNotBlank() } ?: "Shell ${panes.size + 1}",
            buffer = AnsiTerminalBuffer(defaultColumns, defaultRows, scrollbackLimit),
            history = TerminalCommandHistory(historyLimit),
        )
        panes[paneId] = paneRuntime
        val tabRuntime = TabRuntime(
            id = tabId,
            title = title?.takeIf { it.isNotBlank() } ?: "Terminal ${tabs.size + 1}",
            layout = PaneLayout.Leaf(paneId),
            activePaneId = paneId,
        )
        tabs.add(tabRuntime)
        if (select || activeTabId == null) {
            activeTabId = tabId
        }
        publishState()
        return requireNotNull(tabInfo(tabRuntime))
    }

    @Synchronized
    fun selectTab(tabId: String): TerminalTabInfo? {
        val target = tabs.firstOrNull { it.id == tabId } ?: return null
        activeTabId = target.id
        publishState()
        return tabInfo(target)
    }

    @Synchronized
    fun closeTab(tabId: String): TerminalTabInfo? {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return null
        val target = tabs[index]
        val closedInfo = tabInfo(target)
        val removedPaneIds = layoutLeaves(target.layout)
        tabs.removeAt(index)
        for (paneId in removedPaneIds) {
            panes.remove(paneId)
        }
        if (activeTabId == tabId || tabs.none { it.id == activeTabId }) {
            activeTabId = when {
                tabs.isEmpty() -> null
                index < tabs.size -> tabs[index].id
                else -> tabs.last().id
            }
        }
        publishState()
        return closedInfo
    }

    @Synchronized
    fun renameTab(tabId: String, title: String): Boolean {
        val target = tabs.firstOrNull { it.id == tabId } ?: return false
        val normalized = title.trim()
        if (normalized.isEmpty()) return false
        target.title = normalized
        publishState()
        return true
    }

    @Synchronized
    fun focusNextTab(): TerminalTabInfo? {
        if (tabs.isEmpty()) return null
        val currentIndex = tabs.indexOfFirst { it.id == activeTabId }.coerceAtLeast(0)
        val next = tabs[(currentIndex + 1) % tabs.size]
        activeTabId = next.id
        publishState()
        return tabInfo(next)
    }

    @Synchronized
    fun focusPreviousTab(): TerminalTabInfo? {
        if (tabs.isEmpty()) return null
        val currentIndex = tabs.indexOfFirst { it.id == activeTabId }.coerceAtLeast(0)
        val previous = tabs[(currentIndex - 1 + tabs.size) % tabs.size]
        activeTabId = previous.id
        publishState()
        return tabInfo(previous)
    }

    // ── Pane lifecycle ───────────────────────────────────────────────────────

    @Synchronized
    fun splitPane(
        paneId: String? = null,
        direction: PaneSplitDirection = PaneSplitDirection.VERTICAL,
        title: String? = null,
        select: Boolean = true,
    ): TerminalPaneInfo? {
        val targetPaneId = paneId ?: state.value.activePaneId ?: return null
        val targetTab = findTabForPane(targetPaneId) ?: return null
        val newPaneId = uniqueId(paneIdGenerator(), panes.keys.toSet(), "pane")
        val paneRuntime = PaneRuntime(
            id = newPaneId,
            title = title?.takeIf { it.isNotBlank() } ?: "Shell ${panes.size + 1}",
            buffer = AnsiTerminalBuffer(defaultColumns, defaultRows, scrollbackLimit),
            history = TerminalCommandHistory(historyLimit),
        )
        val replacement = PaneLayout.Split(
            direction = direction,
            first = PaneLayout.Leaf(targetPaneId),
            second = PaneLayout.Leaf(newPaneId),
            ratio = 0.5f,
        )
        val updatedLayout = replaceLeaf(targetTab.layout, targetPaneId, replacement) ?: return null
        panes[newPaneId] = paneRuntime
        targetTab.layout = updatedLayout
        if (select) {
            targetTab.activePaneId = newPaneId
        }
        publishState()
        return paneInfo(paneRuntime)
    }

    @Synchronized
    fun closePane(paneId: String? = null): TerminalPaneInfo? {
        val targetPaneId = paneId ?: state.value.activePaneId ?: return null
        val targetTab = findTabForPane(targetPaneId) ?: return null
        val targetPane = panes[targetPaneId] ?: return null
        val closedInfo = paneInfo(targetPane)
        val beforeLeaves = layoutLeaves(targetTab.layout)
        if (beforeLeaves.size <= 1) {
            closeTab(targetTab.id)
            return closedInfo
        }
        val updatedLayout = removeLeaf(targetTab.layout, targetPaneId) ?: return null
        targetTab.layout = updatedLayout
        panes.remove(targetPaneId)
        if (targetTab.activePaneId == targetPaneId) {
            val remaining = layoutLeaves(updatedLayout)
            val oldIndex = beforeLeaves.indexOf(targetPaneId)
            val nextId = remaining.getOrNull(oldIndex.coerceAtMost(remaining.lastIndex)) ?: remaining.first()
            targetTab.activePaneId = nextId
        }
        publishState()
        return closedInfo
    }

    @Synchronized
    fun focusPane(paneId: String): Boolean {
        val targetTab = findTabForPane(paneId) ?: return false
        if (panes[paneId] == null) return false
        targetTab.activePaneId = paneId
        activeTabId = targetTab.id
        publishState()
        return true
    }

    @Synchronized
    fun focusDirection(direction: PaneFocusDirection): String? {
        val tab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull() ?: return null
        if (layoutLeaves(tab.layout).size <= 1) return null
        val rects = computeRects(tab.layout)
        val currentRect = rects[tab.activePaneId] ?: return null
        val candidateIds = rects.keys.filter { it != tab.activePaneId }
        val chosen = when (direction) {
            PaneFocusDirection.LEFT -> {
                val adjacent = candidateIds.filter { id ->
                    val rect = rects.getValue(id)
                    rect.centerX < currentRect.centerX - EPSILON && rect.right <= currentRect.left + EPSILON
                }
                val pool = adjacent.ifEmpty { candidateIds.filter { rects.getValue(it).centerX < currentRect.centerX - EPSILON } }
                pool.minWithOrNull(
                    compareByDescending<String> { rects.getValue(it).right }
                        .thenBy { kotlin.math.abs(rects.getValue(it).centerY - currentRect.centerY) },
                )
            }
            PaneFocusDirection.RIGHT -> {
                val adjacent = candidateIds.filter { id ->
                    val rect = rects.getValue(id)
                    rect.centerX > currentRect.centerX + EPSILON && rect.left >= currentRect.right - EPSILON
                }
                val pool = adjacent.ifEmpty { candidateIds.filter { rects.getValue(it).centerX > currentRect.centerX + EPSILON } }
                pool.minWithOrNull(
                    compareBy<String> { rects.getValue(it).left }
                        .thenBy { kotlin.math.abs(rects.getValue(it).centerY - currentRect.centerY) },
                )
            }
            PaneFocusDirection.UP -> {
                val adjacent = candidateIds.filter { id ->
                    val rect = rects.getValue(id)
                    rect.centerY < currentRect.centerY - EPSILON && rect.bottom <= currentRect.top + EPSILON
                }
                val pool = adjacent.ifEmpty { candidateIds.filter { rects.getValue(it).centerY < currentRect.centerY - EPSILON } }
                pool.minWithOrNull(
                    compareByDescending<String> { rects.getValue(it).bottom }
                        .thenBy { kotlin.math.abs(rects.getValue(it).centerX - currentRect.centerX) },
                )
            }
            PaneFocusDirection.DOWN -> {
                val adjacent = candidateIds.filter { id ->
                    val rect = rects.getValue(id)
                    rect.centerY > currentRect.centerY + EPSILON && rect.top >= currentRect.bottom - EPSILON
                }
                val pool = adjacent.ifEmpty { candidateIds.filter { rects.getValue(it).centerY > currentRect.centerY + EPSILON } }
                pool.minWithOrNull(
                    compareBy<String> { rects.getValue(it).top }
                        .thenBy { kotlin.math.abs(rects.getValue(it).centerX - currentRect.centerX) },
                )
            }
        } ?: return null
        tab.activePaneId = chosen
        publishState()
        return chosen
    }

    @Synchronized
    fun focusNextPane(): String? {
        val tab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull() ?: return null
        val leaves = layoutLeaves(tab.layout)
        if (leaves.isEmpty()) return null
        val currentIndex = leaves.indexOf(tab.activePaneId).coerceAtLeast(0)
        val nextId = leaves[(currentIndex + 1) % leaves.size]
        tab.activePaneId = nextId
        publishState()
        return nextId
    }

    @Synchronized
    fun focusPreviousPane(): String? {
        val tab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull() ?: return null
        val leaves = layoutLeaves(tab.layout)
        if (leaves.isEmpty()) return null
        val currentIndex = leaves.indexOf(tab.activePaneId).coerceAtLeast(0)
        val previousId = leaves[(currentIndex - 1 + leaves.size) % leaves.size]
        tab.activePaneId = previousId
        publishState()
        return previousId
    }

    // ── Broadcast input ──────────────────────────────────────────────────────

    @Synchronized
    fun setBroadcastInput(enabled: Boolean): Boolean {
        broadcastInput = enabled
        publishState()
        return broadcastInput
    }

    @Synchronized
    fun toggleBroadcastInput(): Boolean = setBroadcastInput(!broadcastInput)

    // ── Input, command submission & history search ───────────────────────────

    /** Feed raw terminal data to one pane, or broadcast to all active-tab panes. */
    @Synchronized
    fun sendInput(text: String, paneId: String? = null): List<String> {
        val targets = resolveTargets(paneId)
        if (targets.isEmpty()) return emptyList()
        val fed = ArrayList<String>(targets.size)
        for (targetId in targets) {
            val runtime = panes[targetId] ?: continue
            runtime.buffer.feed(text)
            fed += targetId
        }
        if (fed.isNotEmpty()) publishState()
        return fed
    }

    /** Feed raw terminal data to the active pane only (ignores broadcast). */
    @Synchronized
    fun feedActive(text: String): Boolean {
        val targetId = state.value.activePaneId ?: return false
        val runtime = panes[targetId] ?: return false
        runtime.buffer.feed(text)
        publishState()
        return true
    }

    /**
     * Record a command in the target pane history (or all active-tab panes when
     * broadcast input is enabled) and optionally echo it into the buffer.
     */
    @Synchronized
    fun submitCommand(
        command: String,
        paneId: String? = null,
        echo: Boolean = true,
    ): List<String> {
        val normalized = command.trim()
        if (normalized.isEmpty()) return emptyList()
        val targets = resolveTargets(paneId)
        if (targets.isEmpty()) return emptyList()
        val accepted = ArrayList<String>(targets.size)
        for (targetId in targets) {
            val runtime = panes[targetId] ?: continue
            runtime.history.add(normalized)
            if (echo) {
                runtime.buffer.feed(normalized + "\r\n")
            }
            accepted += targetId
        }
        if (accepted.isNotEmpty()) publishState()
        return accepted
    }

    fun clearCommandHistory(paneId: String? = null): Boolean {
        val targetId = paneId ?: state.value.activePaneId ?: return false
        val history = panes[targetId]?.history ?: return false
        history.clear()
        publishState()
        return true
    }

    /**
     * Ctrl+R-style reverse substring search in a pane's history (active pane
     * by default). Pass the previous match's `index` as [beforeIndex] to step
     * to the next older match.
     */
    fun reverseHistorySearch(
        query: String,
        paneId: String? = null,
        beforeIndex: Int = Int.MAX_VALUE,
        ignoreCase: Boolean = true,
    ): HistorySearchMatch? {
        val targetId = paneId ?: state.value.activePaneId ?: return null
        val history = panes[targetId]?.history ?: return null
        return history.reverseSearchMatch(query, targetId, beforeIndex, ignoreCase)
    }

    /** Copy the stored selection from a pane's buffer (active pane by default). */
    fun copyPaneSelection(paneId: String? = null): String {
        val targetId = paneId ?: state.value.activePaneId ?: return ""
        return panes[targetId]?.buffer?.copySelection() ?: ""
    }

    // ── State publication ────────────────────────────────────────────────────

    private fun resolveTargets(explicitPaneId: String?): List<String> {
        if (broadcastInput) {
            val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: return emptyList()
            return layoutLeaves(activeTab.layout).filter { panes.containsKey(it) }
        }
        val targetId = explicitPaneId ?: state.value.activePaneId ?: return emptyList()
        return if (panes.containsKey(targetId)) listOf(targetId) else emptyList()
    }

    private fun publishState() {
        val tabInfos = tabs.map { tab ->
            val paneInfos = layoutLeaves(tab.layout).mapNotNull { paneId ->
                panes[paneId]?.let { paneInfo(it) }
            }
            TerminalTabInfo(
                id = tab.id,
                title = tab.title,
                layout = tab.layout,
                panes = paneInfos,
                activePaneId = tab.activePaneId,
            )
        }
        _state.value = TerminalMuxState(
            tabs = tabInfos,
            activeTabId = activeTabId,
            broadcastInput = broadcastInput,
        )
    }

    private fun tabInfo(tab: TabRuntime): TerminalTabInfo? {
        val paneInfos = layoutLeaves(tab.layout).mapNotNull { paneId ->
            panes[paneId]?.let { paneInfo(it) }
        }
        return TerminalTabInfo(
            id = tab.id,
            title = tab.title,
            layout = tab.layout,
            panes = paneInfos,
            activePaneId = tab.activePaneId,
        )
    }

    private fun paneInfo(pane: PaneRuntime): TerminalPaneInfo = TerminalPaneInfo(
        id = pane.id,
        title = pane.title,
        columns = pane.buffer.columns,
        rows = pane.buffer.rows,
        cursorRow = pane.buffer.cursorRow,
        cursorColumn = pane.buffer.cursorColumn,
        historySize = pane.history.size,
        scrollbackSize = pane.buffer.scrollbackSize,
    )

    private fun findTabForPane(paneId: String): TabRuntime? =
        tabs.firstOrNull { tab -> layoutLeaves(tab.layout).contains(paneId) }

    private fun uniqueId(candidate: String, taken: Set<String>, fallbackPrefix: String): String {
        val base = candidate.ifBlank { "$fallbackPrefix-" + UUID.randomUUID().toString().take(6) }
        if (base !in taken) return base
        var suffix = 2
        while ("$base-$suffix" in taken) suffix += 1
        return "$base-$suffix"
    }

    // ── Layout tree helpers ──────────────────────────────────────────────────

    private fun layoutLeaves(layout: PaneLayout): List<String> = when (layout) {
        is PaneLayout.Leaf -> listOf(layout.paneId)
        is PaneLayout.Split -> layoutLeaves(layout.first) + layoutLeaves(layout.second)
    }

    private fun replaceLeaf(
        layout: PaneLayout,
        targetPaneId: String,
        replacement: PaneLayout,
    ): PaneLayout? = when (layout) {
        is PaneLayout.Leaf -> if (layout.paneId == targetPaneId) replacement else null
        is PaneLayout.Split -> {
            val firstReplaced = replaceLeaf(layout.first, targetPaneId, replacement)
            if (firstReplaced != null) {
                layout.copy(first = firstReplaced)
            } else {
                val secondReplaced = replaceLeaf(layout.second, targetPaneId, replacement)
                if (secondReplaced != null) layout.copy(second = secondReplaced) else null
            }
        }
    }

    private fun removeLeaf(layout: PaneLayout, targetPaneId: String): PaneLayout? = when (layout) {
        is PaneLayout.Leaf -> if (layout.paneId == targetPaneId) null else layout
        is PaneLayout.Split -> {
            if (containsPane(layout.first, targetPaneId)) {
                val updatedFirst = removeLeaf(layout.first, targetPaneId)
                if (updatedFirst == null) layout.second else layout.copy(first = updatedFirst)
            } else if (containsPane(layout.second, targetPaneId)) {
                val updatedSecond = removeLeaf(layout.second, targetPaneId)
                if (updatedSecond == null) layout.first else layout.copy(second = updatedSecond)
            } else {
                null
            }
        }
    }

    private fun containsPane(layout: PaneLayout, paneId: String): Boolean =
        layoutLeaves(layout).contains(paneId)

    private fun computeRects(layout: PaneLayout): Map<String, PaneRect> {
        val result = LinkedHashMap<String, PaneRect>()
        fun assign(node: PaneLayout, rect: PaneRect) {
            when (node) {
                is PaneLayout.Leaf -> result[node.paneId] = rect
                is PaneLayout.Split -> {
                    val ratio = node.ratio.coerceIn(0.1f, 0.9f)
                    when (node.direction) {
                        PaneSplitDirection.HORIZONTAL -> {
                            val splitY = rect.top + (rect.bottom - rect.top) * ratio
                            assign(node.first, PaneRect(rect.left, rect.top, rect.right, splitY))
                            assign(node.second, PaneRect(rect.left, splitY, rect.right, rect.bottom))
                        }
                        PaneSplitDirection.VERTICAL -> {
                            val splitX = rect.left + (rect.right - rect.left) * ratio
                            assign(node.first, PaneRect(rect.left, rect.top, splitX, rect.bottom))
                            assign(node.second, PaneRect(splitX, rect.top, rect.right, rect.bottom))
                        }
                    }
                }
            }
        }
        assign(layout, PaneRect(0f, 0f, 1f, 1f))
        return result
    }

    companion object {
        private const val EPSILON = 0.0001f
    }
}
