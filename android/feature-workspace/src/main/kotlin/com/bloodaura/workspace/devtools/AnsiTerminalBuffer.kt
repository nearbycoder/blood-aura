package com.bloodaura.workspace.devtools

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

    // Bounded circular scrollback: no per-scroll copy and no unbounded growth.
    private val scrollbackRing: Array<Array<TerminalCell>?> =
        if (scrollbackLimit > 0) arrayOfNulls(scrollbackLimit) else emptyArray<Array<TerminalCell>?>()
    private var scrollbackHead = 0
    private var scrollbackCount = 0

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

    // Reusable parse scratch space so hot paths do not allocate per-sequence
    // String/List objects.
    private val csiParamValues = LongArray(MAX_CSI_PARAMETERS)
    private var csiParamCount = 0
    private val sgrTokenStarts = IntArray(MAX_CSI_PARAMETERS)
    private val sgrTokenEnds = IntArray(MAX_CSI_PARAMETERS)
    private var sgrTokenCount = 0
    private val colonPartStarts = IntArray(MAX_CSI_PARAMETERS)
    private var colonPartCount = 0

    private enum class ParseState {
        GROUND,
        ESCAPE,
        CSI,
        OSC,
        OSC_ESCAPE,
        CHARSET,
    }

    val scrollbackSize: Int
        get() = scrollbackCount

    val isScrollbackAtCapacity: Boolean
        get() = scrollbackLimit > 0 && scrollbackCount >= scrollbackLimit

    // ── Public feeding API ───────────────────────────────────────────────────

    /** Feed raw terminal text/escape sequences, preserving parser state across chunks. */
    fun feed(data: String) {
        val length = data.length
        var index = 0
        while (index < length) {
            if (parseState == ParseState.GROUND) {
                val start = index
                while (index < length) {
                    val code = data[index].code
                    if (code < 0x20 || code > 0x7E) break
                    index += 1
                }
                if (index > start) {
                    putAsciiRun(data, start, index)
                    continue
                }
                consumeChar(data[index])
                index += 1
            } else {
                consumeChar(data[index])
                index += 1
            }
        }
    }

    /** Decode UTF-8 bytes and feed them into the parser. */
    fun feedUtf8(bytes: ByteArray) {
        feed(String(bytes, Charsets.UTF_8))
    }

    /** Reset the grid, scrollback, parser, style, cursor and selection. */
    fun reset() {
        grid = Array(rows) { blankRow() }
        clearScrollback()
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
        csiParamCount = 0
        sgrTokenCount = 0
        colonPartCount = 0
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
    fun scrollbackLines(): List<String> {
        if (scrollbackCount == 0) return emptyList()
        val lines = ArrayList<String>(scrollbackCount)
        for (index in 0 until scrollbackCount) {
            val row = scrollbackRowAt(index)
            lines += buildString(columns) {
                for (column in 0 until columns) append(row[column].char)
            }.trimEnd(' ')
        }
        return lines
    }

    fun scrollbackCellAt(row: Int, column: Int): TerminalCell {
        require(row in 0 until scrollbackCount) { "scrollback row $row out of bounds" }
        require(column in 0 until columns) { "column $column out of bounds 0..${columns - 1}" }
        return scrollbackRowAt(row)[column]
    }

    fun clearScrollback() {
        if (scrollbackCount > 0 && scrollbackLimit > 0) {
            var physical = scrollbackHead
            for (index in 0 until scrollbackCount) {
                scrollbackRing[physical] = null
                physical += 1
                if (physical == scrollbackLimit) physical = 0
            }
        }
        scrollbackHead = 0
        scrollbackCount = 0
    }

    fun snapshot(): TerminalSnapshot = TerminalSnapshot(
        columns = columns,
        rows = rows,
        lines = visibleLines(),
        cells = (0 until rows).map { r -> grid[r].toList() },
        cursorRow = cursorRow,
        cursorColumn = cursorColumn,
        wrapPending = wrapPending,
        scrollbackSize = scrollbackCount,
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
                parseState = ParseState.GROUND
                handleCsi(csiBuffer, ch)
                csiBuffer.setLength(0)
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

    private fun handleCsi(rawParameters: CharSequence, final: Char) {
        if (rawParameters.isNotEmpty()) {
            when (rawParameters[0]) {
                '?', '>', '=', '<' -> return
            }
        }
        if (final == 'm') {
            applySgr(rawParameters)
            return
        }
        parseCsiParameters(rawParameters)
        when (final) {
            'A' -> cursorUp(csiCount(0))
            'B' -> cursorDown(csiCount(0))
            'C' -> cursorForward(csiCount(0))
            'D' -> cursorBackward(csiCount(0))
            'E' -> {
                cursorDown(csiCount(0))
                cursorColumn = 0
            }
            'F' -> {
                cursorUp(csiCount(0))
                cursorColumn = 0
            }
            'G', '`' -> {
                cursorColumn = clampColumn(csiValue(0, 1).toLong() - 1L)
                wrapPending = false
            }
            'H', 'f' -> {
                val row = csiValue(0, 1)
                val column = csiValue(1, 1)
                cursorRow = clampRow(row.toLong() - 1L)
                cursorColumn = clampColumn(column.toLong() - 1L)
                wrapPending = false
            }
            'd' -> {
                cursorRow = clampRow(csiValue(0, 1).toLong() - 1L)
                wrapPending = false
            }
            'J' -> eraseInDisplay(csiMode(0))
            'K' -> eraseInLine(csiMode(0))
            'X' -> eraseCharacters(csiCount(0))
            'L' -> insertLines(csiCount(0))
            'M' -> deleteLines(csiCount(0))
            '@' -> insertCharacters(csiCount(0))
            'P' -> deleteCharacters(csiCount(0))
            'S' -> scrollUp(csiCount(0).coerceAtMost(rows))
            'T' -> scrollDown(csiCount(0).coerceAtMost(rows))
            'b' -> {
                if (lastPrintedChar != ' ') {
                    val maxRepeat = (columns.toLong() * rows.toLong())
                        .coerceAtMost(Int.MAX_VALUE.toLong())
                        .toInt()
                    val count = csiCount(0).coerceAtMost(maxRepeat)
                    repeat(count) { putChar(lastPrintedChar) }
                }
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            else -> Unit // 'n', 'c', 'h', 'l', 'r', 'g', etc. are non-visual / ignored.
        }
    }

    private fun parseCsiParameters(raw: CharSequence) {
        if (raw.isEmpty()) {
            csiParamCount = 0
            return
        }
        val length = raw.length
        var count = 0
        var start = 0
        while (true) {
            var end = start
            while (end < length && raw[end] != ';') end += 1
            var headEnd = start
            while (headEnd < end && raw[headEnd] != ':') headEnd += 1
            if (count < MAX_CSI_PARAMETERS) {
                csiParamValues[count] = parseIntOrNull(raw, start, headEnd, trim = false)?.toLong() ?: NO_PARAM
                count += 1
            }
            if (end >= length) break
            start = end + 1
        }
        csiParamCount = count
    }

    private fun csiCount(index: Int): Int {
        if (index >= csiParamCount) return 1
        val value = csiParamValues[index]
        if (value == NO_PARAM) return 1
        val intValue = value.toInt()
        return if (intValue <= 0) 1 else intValue
    }

    private fun csiValue(index: Int, default: Int): Int {
        if (index >= csiParamCount) return default
        val value = csiParamValues[index]
        if (value == NO_PARAM) return default
        val intValue = value.toInt()
        return if (intValue <= 0) default else intValue
    }

    private fun csiMode(index: Int): Int {
        if (index >= csiParamCount) return 0
        val value = csiParamValues[index]
        return if (value == NO_PARAM) 0 else value.toInt()
    }

    private fun parseIntOrNull(raw: CharSequence, start: Int, end: Int, trim: Boolean): Int? {
        var from = start
        var to = end
        if (trim) {
            while (from < to && raw[from] <= ' ') from += 1
            while (to > from && raw[to - 1] <= ' ') to -= 1
        }
        if (from >= to) return null
        var negative = false
        val first = raw[from]
        if (first == '-' || first == '+') {
            negative = first == '-'
            from += 1
            if (from >= to) return null
        }
        var value = 0L
        var digits = 0
        var index = from
        while (index < to) {
            val ch = raw[index]
            if (ch < '0' || ch > '9') return null
            value = value * 10L + (ch.code - 48)
            if (value > 2147483648L) return null
            digits += 1
            index += 1
        }
        if (digits == 0) return null
        val signed = if (negative) -value else value
        if (signed < Int.MIN_VALUE.toLong() || signed > Int.MAX_VALUE.toLong()) return null
        return signed.toInt()
    }

    // ── SGR ──────────────────────────────────────────────────────────────────

    private fun applySgr(raw: CharSequence) {
        if (raw.isEmpty()) {
            currentStyle = TerminalStyle.DEFAULT
            return
        }
        tokenizeSgr(raw)
        var index = 0
        while (index < sgrTokenCount) {
            val start = sgrTokenStarts[index]
            val end = sgrTokenEnds[index]
            var firstColon = -1
            var scan = start
            while (scan < end) {
                if (raw[scan] == ':') {
                    firstColon = scan
                    break
                }
                scan += 1
            }
            if (firstColon >= 0) {
                applyColonSgrToken(raw, start, end, firstColon)
                index += 1
                continue
            }
            val code = if (start == end) 0 else parseIntOrNull(raw, start, end, trim = false) ?: 0
            when (code) {
                38 -> {
                    val consumed = applyExtendedColor(raw, index, isForeground = true)
                    if (consumed > 0) index += consumed
                }
                48 -> {
                    val consumed = applyExtendedColor(raw, index, isForeground = false)
                    if (consumed > 0) index += consumed
                }
                else -> applySimpleSgrCode(code)
            }
            index += 1
        }
    }

    private fun tokenizeSgr(raw: CharSequence) {
        val length = raw.length
        var count = 0
        var start = 0
        while (true) {
            var end = start
            while (end < length && raw[end] != ';') end += 1
            if (count < MAX_CSI_PARAMETERS) {
                sgrTokenStarts[count] = start
                sgrTokenEnds[count] = end
                count += 1
            }
            if (end >= length) break
            start = end + 1
        }
        sgrTokenCount = count
    }

    private fun applySimpleSgrCode(code: Int) {
        when (code) {
            0 -> currentStyle = TerminalStyle.DEFAULT
            1 -> currentStyle = currentStyle.copy(bold = true)
            2 -> currentStyle = currentStyle.copy(dim = true)
            3 -> currentStyle = currentStyle.copy(italic = true)
            4 -> currentStyle = currentStyle.copy(underline = true)
            7 -> currentStyle = currentStyle.copy(inverse = true)
            21 -> currentStyle = currentStyle.copy(bold = false)
            22 -> currentStyle = currentStyle.copy(bold = false, dim = false)
            23 -> currentStyle = currentStyle.copy(italic = false)
            24 -> currentStyle = currentStyle.copy(underline = false)
            27 -> currentStyle = currentStyle.copy(inverse = false)
            in 30..37 -> currentStyle = currentStyle.copy(foreground = TerminalColor.Indexed(code - 30))
            39 -> currentStyle = currentStyle.copy(foreground = TerminalColor.Default)
            in 40..47 -> currentStyle = currentStyle.copy(background = TerminalColor.Indexed(code - 40))
            49 -> currentStyle = currentStyle.copy(background = TerminalColor.Default)
            in 90..97 -> currentStyle = currentStyle.copy(foreground = TerminalColor.Indexed(code - 90 + 8))
            in 100..107 -> currentStyle = currentStyle.copy(background = TerminalColor.Indexed(code - 100 + 8))
            else -> Unit
        }
    }

    private fun setSgrColor(color: TerminalColor, isForeground: Boolean) {
        currentStyle = if (isForeground) {
            currentStyle.copy(foreground = color)
        } else {
            currentStyle.copy(background = color)
        }
    }

    /**
     * Consume the parameter tokens following 38/48. Returns how many extra
     * tokens were consumed (so the caller can advance past them).
     */
    private fun applyExtendedColor(raw: CharSequence, startIndex: Int, isForeground: Boolean): Int {
        val modeIndex = startIndex + 1
        if (modeIndex >= sgrTokenCount) return 0
        val mode = parseIntOrNull(
            raw,
            sgrTokenStarts[modeIndex],
            sgrTokenEnds[modeIndex],
            trim = true,
        ) ?: return 0
        return when (mode) {
            5 -> {
                val paletteTokenIndex = startIndex + 2
                if (paletteTokenIndex >= sgrTokenCount) return 0
                val paletteIndex = parseIntOrNull(
                    raw,
                    sgrTokenStarts[paletteTokenIndex],
                    sgrTokenEnds[paletteTokenIndex],
                    trim = true,
                ) ?: return 0
                setSgrColor(TerminalColor.Indexed(paletteIndex.coerceIn(0, 255)), isForeground)
                2
            }
            2 -> {
                val redIndex = startIndex + 2
                val greenIndex = startIndex + 3
                val blueIndex = startIndex + 4
                if (blueIndex >= sgrTokenCount) return 0
                val red = parseIntOrNull(raw, sgrTokenStarts[redIndex], sgrTokenEnds[redIndex], trim = true)
                    ?: return 0
                val green = parseIntOrNull(raw, sgrTokenStarts[greenIndex], sgrTokenEnds[greenIndex], trim = true)
                    ?: return 0
                val blue = parseIntOrNull(raw, sgrTokenStarts[blueIndex], sgrTokenEnds[blueIndex], trim = true)
                    ?: return 0
                setSgrColor(
                    TerminalColor.Rgb(
                        red = red.coerceIn(0, 255),
                        green = green.coerceIn(0, 255),
                        blue = blue.coerceIn(0, 255),
                    ),
                    isForeground,
                )
                4
            }
            else -> 0
        }
    }

    private fun applyColonSgrToken(raw: CharSequence, start: Int, end: Int, firstColon: Int) {
        val code = parseIntOrNull(raw, start, firstColon, trim = false) ?: return
        when (code) {
            4 -> {
                val partStart = firstColon + 1
                var partEnd = partStart
                while (partEnd < end && raw[partEnd] != ':') partEnd += 1
                val isZero = partEnd - partStart == 1 && raw[partStart] == '0'
                currentStyle = currentStyle.copy(underline = !isZero)
            }
            38, 48 -> {
                tokenizeColonParts(raw, start, end)
                if (colonPartCount < 2) return
                val part1Start = colonPartStarts[1]
                val part1End = colonPartEnd(1, end)
                val isForeground = code == 38
                when {
                    colonPartEquals(raw, part1Start, part1End, "5") -> {
                        val paletteIndex = if (colonPartCount >= 3) {
                            parseColonPartInt(raw, 2, end)
                        } else {
                            0
                        }
                        setSgrColor(
                            TerminalColor.Indexed(paletteIndex.coerceIn(0, 255)),
                            isForeground,
                        )
                    }
                    colonPartEquals(raw, part1Start, part1End, "2") -> {
                        val tailSize = colonPartCount - 2
                        val red = if (tailSize >= 3) parseColonPartInt(raw, colonPartCount - 3, end) else 0
                        val green = if (tailSize >= 2) parseColonPartInt(raw, colonPartCount - 2, end) else 0
                        val blue = if (tailSize >= 1) parseColonPartInt(raw, colonPartCount - 1, end) else 0
                        setSgrColor(
                            TerminalColor.Rgb(
                                red = red.coerceIn(0, 255),
                                green = green.coerceIn(0, 255),
                                blue = blue.coerceIn(0, 255),
                            ),
                            isForeground,
                        )
                    }
                }
            }
            else -> applySimpleSgrCode(code)
        }
    }

    private fun tokenizeColonParts(raw: CharSequence, start: Int, end: Int) {
        var count = 0
        colonPartStarts[count] = start
        count += 1
        var index = start
        while (index < end) {
            if (raw[index] == ':' && count < MAX_CSI_PARAMETERS) {
                colonPartStarts[count] = index + 1
                count += 1
            }
            index += 1
        }
        colonPartCount = count
    }

    private fun colonPartEnd(partIndex: Int, tokenEnd: Int): Int =
        if (partIndex + 1 < colonPartCount) colonPartStarts[partIndex + 1] - 1 else tokenEnd

    private fun parseColonPartInt(raw: CharSequence, partIndex: Int, tokenEnd: Int): Int {
        val start = colonPartStarts[partIndex]
        val end = colonPartEnd(partIndex, tokenEnd)
        return parseIntOrNull(raw, start, end, trim = false) ?: 0
    }

    private fun colonPartEquals(raw: CharSequence, start: Int, end: Int, literal: String): Boolean {
        if (end - start != literal.length) return false
        for (index in literal.indices) {
            if (raw[start + index] != literal[index]) return false
        }
        return true
    }

    // ── Cursor movement & scrolling ──────────────────────────────────────────

    private fun clampRow(value: Long): Int =
        value.coerceIn(0L, (rows - 1).toLong()).toInt()

    private fun clampColumn(value: Long): Int =
        value.coerceIn(0L, (columns - 1).toLong()).toInt()

    private fun cursorUp(count: Int) {
        val target = cursorRow.toLong() - count.coerceAtLeast(0).toLong()
        cursorRow = clampRow(target)
        wrapPending = false
    }

    private fun cursorDown(count: Int) {
        val target = cursorRow.toLong() + count.coerceAtLeast(0).toLong()
        cursorRow = clampRow(target)
        wrapPending = false
    }

    private fun cursorForward(count: Int) {
        val target = cursorColumn.toLong() + count.coerceAtLeast(0).toLong()
        cursorColumn = clampColumn(target)
        wrapPending = false
    }

    private fun cursorBackward(count: Int) {
        val target = cursorColumn.toLong() - count.coerceAtLeast(0).toLong()
        cursorColumn = clampColumn(target)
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

    private fun scrollbackRowAt(logicalIndex: Int): Array<TerminalCell> {
        var physical = scrollbackHead + logicalIndex
        if (physical >= scrollbackLimit) physical -= scrollbackLimit
        return scrollbackRing[physical] ?: error("scrollback row $logicalIndex missing")
    }

    private fun pushScrollback(row: Array<TerminalCell>) {
        if (scrollbackLimit <= 0) return
        if (scrollbackCount < scrollbackLimit) {
            var physical = scrollbackHead + scrollbackCount
            if (physical >= scrollbackLimit) physical -= scrollbackLimit
            scrollbackRing[physical] = row
            scrollbackCount += 1
        } else {
            scrollbackRing[scrollbackHead] = row
            scrollbackHead += 1
            if (scrollbackHead == scrollbackLimit) scrollbackHead = 0
        }
    }

    private fun scrollUp(count: Int) {
        val iterations = count.coerceIn(0, rows)
        repeat(iterations) {
            if (scrollbackLimit > 0) {
                pushScrollback(grid[0])
            }
            for (row in 0 until rows - 1) {
                grid[row] = grid[row + 1]
            }
            grid[rows - 1] = blankRow()
        }
    }

    private fun scrollDown(count: Int) {
        val iterations = count.coerceIn(0, rows)
        repeat(iterations) {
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

    private fun putAsciiRun(data: String, start: Int, end: Int) {
        val style = currentStyle
        val cols = columns
        var index = start
        while (index < end) {
            if (wrapPending) {
                wrapPending = false
                cursorColumn = 0
                lineFeed()
            }
            var column = cursorColumn
            val row = grid[cursorRow]
            var hitLastColumn = false
            while (index < end) {
                val ch = data[index]
                row[column] = TerminalCell(ch, style)
                lastPrintedChar = ch
                index += 1
                if (column >= cols - 1) {
                    wrapPending = true
                    cursorColumn = column
                    hitLastColumn = true
                    break
                }
                column += 1
            }
            if (!hitLastColumn) {
                cursorColumn = column
            }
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
            3 -> clearScrollback()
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

        private const val MAX_CSI_PARAMETERS = 132
        private const val NO_PARAM = Long.MIN_VALUE

        private val BLANK_CELL = TerminalCell(' ', TerminalStyle.DEFAULT)
    }
}
