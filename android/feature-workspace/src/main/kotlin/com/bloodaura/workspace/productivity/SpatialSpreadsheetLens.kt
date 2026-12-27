package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// ── Public sheet model ───────────────────────────────────────────────────────

/** Error sentinels rendered inside spreadsheet cells. */
enum class SpreadsheetErrorCode(val display: String) {
    CYCLE("#CYCLE!"),
    DIV_ZERO("#DIV/0!"),
    REF("#REF!"),
    SYNTAX("#ERROR!"),
    NAME("#NAME?"),
    VALUE("#VALUE!"),
}

/** Evaluated value of a single cell. */
sealed interface SpreadsheetValue {
    data class Number(val value: Double) : SpreadsheetValue
    data class Text(val text: String) : SpreadsheetValue
    data class BooleanValue(val value: Boolean) : SpreadsheetValue
    data class Error(val code: SpreadsheetErrorCode) : SpreadsheetValue
    data object Empty : SpreadsheetValue

    /** Render-ready text shown on the floating spreadsheet card. */
    val display: String
        get() = when (this) {
            is Number -> formatNumber(value)
            is Text -> text
            is BooleanValue -> if (value) "TRUE" else "FALSE"
            is Error -> code.display
            Empty -> ""
        }

    companion object {
        fun formatNumber(value: Double): String {
            if (value.isNaN()) return SpreadsheetErrorCode.VALUE.display
            if (value.isInfinite()) return SpreadsheetErrorCode.VALUE.display
            if (value == 0.0) return "0"
            if (value == Math.rint(value) && abs(value) <= 9_007_199_254_740_992.0) {
                return value.toLong().toString()
            }
            return try {
                BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
            } catch (_: NumberFormatException) {
                String.format(Locale.US, "%g", value)
            }
        }
    }
}

/**
 * A1-style cell coordinate. [column] is 0..25 (`A..Z`) and [row] is 0..98
 * (displayed rows `1..99`).
 */
data class SpreadsheetCellAddress(val column: Int, val row: Int) {
    val a1: String
        get() = "${('A' + column)}${row + 1}"

    val isInBounds: Boolean
        get() = column in 0..MAX_COLUMN && row in 0..MAX_ROW

    override fun toString(): String = if (isInBounds) a1 else "($column,$row)"

    companion object {
        const val MAX_COLUMN = 25
        const val MAX_ROW = 98

        private val A1_PATTERN = Regex("^([A-Za-z])([1-9][0-9]?)$")

        /** Parses strict `A1..Z99` labels, case-insensitively. Returns null if invalid. */
        fun parse(label: String): SpreadsheetCellAddress? {
            val trimmed = label.trim()
            val match = A1_PATTERN.matchEntire(trimmed) ?: return null
            val column = match.groupValues[1].uppercase(Locale.US)[0] - 'A'
            val row = match.groupValues[2].toIntOrNull()?.minus(1) ?: return null
            if (column !in 0..MAX_COLUMN || row !in 0..MAX_ROW) return null
            return SpreadsheetCellAddress(column, row)
        }

        fun fromA1(label: String): SpreadsheetCellAddress =
            parse(label) ?: throw IllegalArgumentException("Invalid cell address: '$label'")

        fun of(column: Int, row: Int): SpreadsheetCellAddress {
            require(column in 0..MAX_COLUMN) { "Column $column is outside A..Z" }
            require(row in 0..MAX_ROW) { "Row ${row + 1} is outside 1..99" }
            return SpreadsheetCellAddress(column, row)
        }
    }
}

/** Immutable state of one populated cell. */
data class SpreadsheetCellSnapshot(
    val address: SpreadsheetCellAddress,
    val raw: String,
    val value: SpreadsheetValue,
    val dependencies: Set<SpreadsheetCellAddress> = emptySet(),
) {
    val display: String get() = value.display
    val isFormula: Boolean get() = raw.trimStart().startsWith("=")
}

/** Immutable snapshot emitted by [SpatialSpreadsheetLens.state] after every edit. */
data class SpreadsheetSnapshot(
    val revision: Long = 0L,
    val cells: Map<SpreadsheetCellAddress, SpreadsheetCellSnapshot> = emptyMap(),
) {
    fun cell(a1: String): SpreadsheetCellSnapshot? =
        SpreadsheetCellAddress.parse(a1)?.let { cells[it] }

    fun value(a1: String): SpreadsheetValue =
        SpreadsheetCellAddress.parse(a1)?.let { cells[it]?.value } ?: SpreadsheetValue.Empty

    fun display(a1: String): String =
        SpreadsheetCellAddress.parse(a1)?.let { cells[it]?.display }.orEmpty()
}

/**
 * Lightweight reactive spreadsheet engine for the floating spatial HUD.
 *
 * Supports A1..Z99 addressing, numeric/text literals, and formulas with
 * `SUM`, `AVG` (or `AVERAGE`), `MIN`, `MAX`, `COUNT`, `IF`, comparisons,
 * basic `+ - * /` arithmetic and parentheses. Circular references are detected
 * statically and reported as `#CYCLE!`; division by zero reports `#DIV/0!`
 * and out-of-sheet references report `#REF!`. CSV import/export follows
 * RFC-4180 quoting rules.
 */
class SpatialSpreadsheetLens {
    private val lock = Any()
    private val rawCells = LinkedHashMap<SpreadsheetCellAddress, String>()
    private var currentValues: Map<SpreadsheetCellAddress, SpreadsheetValue> = emptyMap()
    private var revision = 0L

    private val _state = MutableStateFlow(SpreadsheetSnapshot())
    val state: StateFlow<SpreadsheetSnapshot> = _state.asStateFlow()

    // ── Public cell API ─────────────────────────────────────────────────────

    fun setCell(address: String, raw: String) {
        setCell(SpreadsheetCellAddress.fromA1(address), raw)
    }

    fun setCell(address: SpreadsheetCellAddress, raw: String) {
        require(address.isInBounds) { "Cell $address is outside A1..Z99" }
        synchronized(lock) {
            val seeds: Set<SpreadsheetCellAddress>
            if (raw.isEmpty()) {
                if (rawCells.remove(address) == null) return
                seeds = setOf(address)
            } else {
                rawCells[address] = raw
                seeds = setOf(address)
            }
            revision++
            recompute(seeds)
        }
    }

    fun clearCell(address: String) {
        clearCell(SpreadsheetCellAddress.fromA1(address))
    }

    fun clearCell(address: SpreadsheetCellAddress) {
        synchronized(lock) {
            if (rawCells.remove(address) == null) return
            revision++
            recompute(setOf(address))
        }
    }

    fun rawValue(address: String): String =
        SpreadsheetCellAddress.parse(address)?.let { rawValue(it) }.orEmpty()

    fun rawValue(address: SpreadsheetCellAddress): String =
        synchronized(lock) { rawCells[address].orEmpty() }

    fun value(address: String): SpreadsheetValue =
        SpreadsheetCellAddress.parse(address)?.let { value(it) } ?: SpreadsheetValue.Error(SpreadsheetErrorCode.REF)

    fun value(address: SpreadsheetCellAddress): SpreadsheetValue =
        synchronized(lock) { currentValues[address] ?: SpreadsheetValue.Empty }

    fun displayValue(address: String): String = value(address).display

    fun cell(address: String): SpreadsheetCellSnapshot? =
        SpreadsheetCellAddress.parse(address)?.let { state.value.cells[it] }

    fun clear() {
        synchronized(lock) {
            rawCells.clear()
            currentValues = emptyMap()
            revision++
            _state.value = SpreadsheetSnapshot(revision = revision)
        }
    }

    /** Replaces the entire sheet with parsed RFC-4180 CSV content. */
    fun importCsv(csv: String) {
        synchronized(lock) {
            val records = parseCsvRecords(csv)
            rawCells.clear()
            val seeds = LinkedHashSet<SpreadsheetCellAddress>()
            val rowLimit = min(records.size, SpreadsheetCellAddress.MAX_ROW + 1)
            for (rowIndex in 0 until rowLimit) {
                val fields = records[rowIndex]
                val columnLimit = min(fields.size, SpreadsheetCellAddress.MAX_COLUMN + 1)
                for (columnIndex in 0 until columnLimit) {
                    val raw = fields[columnIndex]
                    if (raw.isEmpty()) continue
                    val address = SpreadsheetCellAddress(columnIndex, rowIndex)
                    rawCells[address] = raw
                    seeds.add(address)
                }
            }
            currentValues = emptyMap()
            revision++
            recompute(seeds)
        }
    }

    /** Exports the evaluated display values of the used range as RFC-4180 CSV. */
    fun exportCsv(): String {
        synchronized(lock) {
            if (rawCells.isEmpty()) return ""
            var maxColumn = 0
            var maxRow = 0
            for (address in rawCells.keys) {
                maxColumn = max(maxColumn, address.column)
                maxRow = max(maxRow, address.row)
            }
            val builder = StringBuilder()
            for (row in 0..maxRow) {
                if (row > 0) builder.append("\r\n")
                for (column in 0..maxColumn) {
                    if (column > 0) builder.append(',')
                    val address = SpreadsheetCellAddress(column, row)
                    val text = currentValues[address]?.display.orEmpty()
                    builder.append(escapeCsvField(text))
                }
            }
            return builder.toString()
        }
    }

    // ── Recalculation ───────────────────────────────────────────────────────

    private fun recompute(seeds: Set<SpreadsheetCellAddress>) {
        val rawSnapshot = rawCells.toMap()
        val infos = HashMap<SpreadsheetCellAddress, CellAnalysis>(rawSnapshot.size)
        for ((address, raw) in rawSnapshot) {
            infos[address] = analyzeRaw(raw)
        }

        val dependents = HashMap<SpreadsheetCellAddress, MutableSet<SpreadsheetCellAddress>>()
        for ((address, info) in infos) {
            for (dependency in info.dependencies) {
                dependents.getOrPut(dependency) { LinkedHashSet() }.add(address)
            }
        }

        // Dirty closure: seeded cells plus everything transitively depending on them.
        val dirty = HashSet<SpreadsheetCellAddress>()
        val pending = ArrayDeque<SpreadsheetCellAddress>()
        for (seed in seeds) pending.add(seed)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (!dirty.add(current)) continue
            dependents[current]?.forEach { dependent -> pending.add(dependent) }
        }

        val nodes = dirty.filter { it in rawSnapshot }
        val nodeSet = nodes.toHashSet()

        // Kahn's algorithm over the dirty sub-graph produces dependency order.
        val indegree = HashMap<SpreadsheetCellAddress, Int>(nodes.size)
        for (node in nodes) {
            indegree[node] = infos.getValue(node).dependencies.count { it in nodeSet }
        }
        val ready = nodes
            .filter { indegree.getValue(it) == 0 }
            .sortedWith(compareBy({ it.row }, { it.column }))
            .toMutableList()
        // Simple priority queue behaviour for deterministic recalculation order.
        val orderedReady = ArrayList<SpreadsheetCellAddress>(ready)
        val computed = HashMap<SpreadsheetCellAddress, SpreadsheetValue>(nodeSet.size)

        val lookup: (SpreadsheetCellAddress) -> SpreadsheetValue = { address ->
            computed[address]
                ?: if (address in rawSnapshot) {
                    currentValues[address] ?: SpreadsheetValue.Empty
                } else {
                    SpreadsheetValue.Empty
                }
        }

        while (orderedReady.isNotEmpty()) {
            val current = orderedReady.removeAt(0)
            val info = infos.getValue(current)
            val result = when (info) {
                is CellAnalysis.Literal -> info.value
                is CellAnalysis.ParseFailure -> SpreadsheetValue.Error(info.error)
                is CellAnalysis.Formula -> evaluateFormula(info.ast, lookup)
            }
            computed[current] = result
            dependents[current]?.forEach { dependent ->
                if (dependent in nodeSet && !computed.containsKey(dependent)) {
                    val remaining = (indegree[dependent] ?: 0) - 1
                    indegree[dependent] = remaining
                    if (remaining == 0) {
                        val insertAt = orderedReady.indexOfFirst { candidate ->
                            candidate.row > dependent.row ||
                                (candidate.row == dependent.row && candidate.column > dependent.column)
                        }
                        if (insertAt < 0) orderedReady.add(dependent) else orderedReady.add(insertAt, dependent)
                    }
                }
            }
        }

        // Any node not reached by Kahn's algorithm is part of, or downstream of, a cycle.
        for (node in nodes) {
            if (!computed.containsKey(node)) {
                computed[node] = SpreadsheetValue.Error(SpreadsheetErrorCode.CYCLE)
            }
        }

        val newValues = HashMap<SpreadsheetCellAddress, SpreadsheetValue>(rawSnapshot.size)
        for (address in rawSnapshot.keys) {
            newValues[address] = if (address in nodeSet) {
                computed[address] ?: SpreadsheetValue.Error(SpreadsheetErrorCode.CYCLE)
            } else {
                currentValues[address] ?: SpreadsheetValue.Empty
            }
        }
        currentValues = newValues

        val snapshots = LinkedHashMap<SpreadsheetCellAddress, SpreadsheetCellSnapshot>(rawSnapshot.size)
        val sortedAddresses = rawSnapshot.keys.sortedWith(compareBy({ it.row }, { it.column }))
        for (address in sortedAddresses) {
            val info = infos.getValue(address)
            snapshots[address] = SpreadsheetCellSnapshot(
                address = address,
                raw = rawSnapshot.getValue(address),
                value = newValues[address] ?: SpreadsheetValue.Empty,
                dependencies = info.dependencies,
            )
        }
        _state.value = SpreadsheetSnapshot(revision = revision, cells = snapshots)
    }

    private fun analyzeRaw(raw: String): CellAnalysis {
        val trimmedStart = raw.trimStart()
        if (!trimmedStart.startsWith("=")) {
            return CellAnalysis.Literal(parseLiteral(raw))
        }
        val body = trimmedStart.substring(1)
        if (body.isBlank()) {
            return CellAnalysis.ParseFailure(SpreadsheetErrorCode.SYNTAX)
        }
        if (body.length > MAX_FORMULA_LENGTH) {
            return CellAnalysis.ParseFailure(SpreadsheetErrorCode.SYNTAX)
        }
        return try {
            val parser = FormulaParser(body)
            val ast = parser.parse()
            val dependencies = LinkedHashSet<SpreadsheetCellAddress>()
            collectDependencies(ast, dependencies)
            CellAnalysis.Formula(ast, dependencies)
        } catch (_: FormulaParseException) {
            CellAnalysis.ParseFailure(SpreadsheetErrorCode.SYNTAX)
        } catch (_: StackOverflowError) {
            CellAnalysis.ParseFailure(SpreadsheetErrorCode.SYNTAX)
        }
    }

    private fun parseLiteral(raw: String): SpreadsheetValue {
        if (raw.isEmpty()) return SpreadsheetValue.Empty
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return SpreadsheetValue.Text(raw)
        val number = trimmed.toDoubleOrNull()
        return if (number != null && number.isFinite()) {
            SpreadsheetValue.Number(number)
        } else {
            SpreadsheetValue.Text(raw)
        }
    }

    private sealed interface CellAnalysis {
        val dependencies: Set<SpreadsheetCellAddress>

        data class Literal(val value: SpreadsheetValue) : CellAnalysis {
            override val dependencies: Set<SpreadsheetCellAddress> = emptySet()
        }

        data class ParseFailure(val error: SpreadsheetErrorCode) : CellAnalysis {
            override val dependencies: Set<SpreadsheetCellAddress> = emptySet()
        }

        data class Formula(
            val ast: FormulaNode,
            override val dependencies: Set<SpreadsheetCellAddress>,
        ) : CellAnalysis
    }

    companion object {
        const val MIN_COLUMN: Char = 'A'
        const val MAX_COLUMN: Char = 'Z'
        const val MIN_ROW: Int = 1
        const val MAX_ROW: Int = 99

        private const val MAX_FORMULA_LENGTH = 4096

        private val CSV_ESCAPE_CHARS = charArrayOf(',', '"', '\r', '\n')

        /** Parses an RFC-4180 CSV document into records. */
        internal fun parseCsvRecords(csv: String): List<List<String>> {
            if (csv.isEmpty()) return emptyList()
            val records = ArrayList<List<String>>()
            val record = ArrayList<String>()
            val field = StringBuilder()
            var inQuotes = false
            var fieldStarted = false
            var index = 0
            val length = csv.length

            fun endField() {
                record.add(field.toString())
                field.setLength(0)
                fieldStarted = false
            }

            fun endRecord() {
                endField()
                records.add(record.toList())
                record.clear()
            }

            while (index < length) {
                val character = csv[index]
                if (inQuotes) {
                    if (character == '"') {
                        if (index + 1 < length && csv[index + 1] == '"') {
                            field.append('"')
                            index += 2
                        } else {
                            inQuotes = false
                            index++
                        }
                    } else {
                        field.append(character)
                        index++
                    }
                    continue
                }
                when (character) {
                    '"' -> {
                        if (!fieldStarted || field.isEmpty()) {
                            inQuotes = true
                            fieldStarted = true
                            index++
                        } else {
                            field.append('"')
                            index++
                        }
                    }
                    ',' -> {
                        endField()
                        index++
                    }
                    '\r' -> {
                        if (index + 1 < length && csv[index + 1] == '\n') index++
                        endRecord()
                        index++
                    }
                    '\n' -> {
                        endRecord()
                        index++
                    }
                    else -> {
                        field.append(character)
                        fieldStarted = true
                        index++
                    }
                }
            }
            // A trailing newline flushes its record immediately; only emit a final
            // record when the file did not end on a record boundary.
            if (field.isNotEmpty() || record.isNotEmpty()) {
                endField()
                records.add(record.toList())
            }
            return records
        }

        internal fun escapeCsvField(value: String): String {
            val needsQuotes = value.any { it in CSV_ESCAPE_CHARS } ||
                (value.isNotEmpty() && (value.first().isWhitespace() || value.last().isWhitespace()))
            if (!needsQuotes) return value
            val builder = StringBuilder(value.length + 2)
            builder.append('"')
            for (character in value) {
                if (character == '"') builder.append('"')
                builder.append(character)
            }
            builder.append('"')
            return builder.toString()
        }
    }
}

// ── Formula AST ──────────────────────────────────────────────────────────────

private sealed interface FormulaNode

private data class NumberLiteralNode(val value: Double) : FormulaNode
private data class StringLiteralNode(val value: String) : FormulaNode
private data class BooleanLiteralNode(val value: Boolean) : FormulaNode
private data class CellReferenceNode(val address: SpreadsheetCellAddress) : FormulaNode
private data class RangeReferenceNode(
    val start: SpreadsheetCellAddress,
    val end: SpreadsheetCellAddress,
) : FormulaNode
private data class InvalidReferenceNode(val raw: String) : FormulaNode
private data class NameNode(val name: String) : FormulaNode
private data class UnaryNode(val operator: Char, val operand: FormulaNode) : FormulaNode
private data class BinaryNode(
    val operator: String,
    val left: FormulaNode,
    val right: FormulaNode,
) : FormulaNode
private data class FunctionNode(val name: String, val arguments: List<FormulaNode>) : FormulaNode

private class FormulaParseException(message: String) : RuntimeException(message)

private fun collectDependencies(
    node: FormulaNode,
    output: MutableSet<SpreadsheetCellAddress>,
) {
    when (node) {
        is CellReferenceNode -> output.add(node.address)
        is RangeReferenceNode -> {
            val minColumn = min(node.start.column, node.end.column)
            val maxColumn = max(node.start.column, node.end.column)
            val minRow = min(node.start.row, node.end.row)
            val maxRow = max(node.start.row, node.end.row)
            for (row in minRow..maxRow) {
                for (column in minColumn..maxColumn) {
                    output.add(SpreadsheetCellAddress(column, row))
                }
            }
        }
        is UnaryNode -> collectDependencies(node.operand, output)
        is BinaryNode -> {
            collectDependencies(node.left, output)
            collectDependencies(node.right, output)
        }
        is FunctionNode -> node.arguments.forEach { collectDependencies(it, output) }
        is NumberLiteralNode, is StringLiteralNode, is BooleanLiteralNode,
        is InvalidReferenceNode, is NameNode -> Unit
    }
}

// ── Formula tokenizer & parser ───────────────────────────────────────────────

private enum class FormulaTokenType {
    NUMBER,
    STRING,
    CELL,
    IDENTIFIER,
    OPERATOR,
    LPAREN,
    RPAREN,
    COMMA,
    COLON,
    EOF,
}

private data class FormulaToken(
    val type: FormulaTokenType,
    val text: String,
    val position: Int,
    val numberValue: Double = 0.0,
)

private class FormulaTokenizer(private val source: String) {
    private var index = 0
    private val tokens = ArrayList<FormulaToken>()

    fun tokenize(): List<FormulaToken> {
        while (index < source.length) {
            val character = source[index]
            when {
                character.isWhitespace() -> index++
                character.isDigit() ||
                    (character == '.' && index + 1 < source.length && source[index + 1].isDigit()) -> {
                    tokens.add(readNumber())
                }
                character == '"' -> tokens.add(readString())
                character.isLetter() -> tokens.add(readWord())
                character == '(' -> {
                    tokens.add(FormulaToken(FormulaTokenType.LPAREN, "(", index))
                    index++
                }
                character == ')' -> {
                    tokens.add(FormulaToken(FormulaTokenType.RPAREN, ")", index))
                    index++
                }
                character == ',' -> {
                    tokens.add(FormulaToken(FormulaTokenType.COMMA, ",", index))
                    index++
                }
                character == ':' -> {
                    tokens.add(FormulaToken(FormulaTokenType.COLON, ":", index))
                    index++
                }
                character == '+' || character == '-' || character == '*' || character == '/' -> {
                    tokens.add(FormulaToken(FormulaTokenType.OPERATOR, character.toString(), index))
                    index++
                }
                character == '=' -> {
                    tokens.add(FormulaToken(FormulaTokenType.OPERATOR, "=", index))
                    index++
                }
                character == '<' || character == '>' -> {
                    val start = index
                    index++
                    if (index < source.length) {
                        val next = source[index]
                        if (next == '=' || (character == '<' && next == '>')) index++
                    }
                    tokens.add(FormulaToken(FormulaTokenType.OPERATOR, source.substring(start, index), start))
                }
                else -> throw FormulaParseException("Unexpected character '$character' at $index")
            }
        }
        tokens.add(FormulaToken(FormulaTokenType.EOF, "", source.length))
        return tokens
    }

    private fun readNumber(): FormulaToken {
        val start = index
        var sawDigit = false
        while (index < source.length && source[index].isDigit()) {
            index++
            sawDigit = true
        }
        if (index < source.length && source[index] == '.') {
            index++
            while (index < source.length && source[index].isDigit()) {
                index++
                sawDigit = true
            }
        }
        if (!sawDigit) throw FormulaParseException("Invalid number at $start")
        if (index < source.length && source[index] == '.') {
            throw FormulaParseException("Invalid number at $start")
        }
        if (index < source.length && (source[index] == 'e' || source[index] == 'E')) {
            var cursor = index + 1
            if (cursor < source.length && (source[cursor] == '+' || source[cursor] == '-')) cursor++
            if (cursor < source.length && source[cursor].isDigit()) {
                index = cursor
                while (index < source.length && source[index].isDigit()) index++
            }
        }
        val text = source.substring(start, index)
        val value = text.toDoubleOrNull() ?: throw FormulaParseException("Invalid number '$text'")
        if (!value.isFinite()) throw FormulaParseException("Number out of range '$text'")
        return FormulaToken(FormulaTokenType.NUMBER, text, start, value)
    }

    private fun readString(): FormulaToken {
        val start = index
        index++ // opening quote
        val builder = StringBuilder()
        while (index < source.length) {
            val character = source[index]
            if (character == '"') {
                if (index + 1 < source.length && source[index + 1] == '"') {
                    builder.append('"')
                    index += 2
                } else {
                    index++
                    return FormulaToken(FormulaTokenType.STRING, builder.toString(), start)
                }
            } else {
                builder.append(character)
                index++
            }
        }
        throw FormulaParseException("Unterminated string at $start")
    }

    private fun readWord(): FormulaToken {
        val start = index
        while (index < source.length &&
            (source[index].isLetterOrDigit() || source[index] == '_')
        ) {
            index++
        }
        val text = source.substring(start, index)
        val type = if (looksLikeCellToken(text)) FormulaTokenType.CELL else FormulaTokenType.IDENTIFIER
        return FormulaToken(type, text, start)
    }

    private fun looksLikeCellToken(text: String): Boolean {
        if (text.isEmpty() || !text[0].isLetter()) return false
        var cursor = 0
        while (cursor < text.length && text[cursor].isLetter()) cursor++
        if (cursor == 0 || cursor == text.length) return false
        for (position in cursor until text.length) {
            if (!text[position].isDigit()) return false
        }
        return true
    }
}

private class FormulaParser(private val source: String) {
    private val tokens: List<FormulaToken> = FormulaTokenizer(source).tokenize()
    private var index = 0
    private var depth = 0

    fun parse(): FormulaNode {
        val node = parseComparison()
        val next = peek()
        if (next.type != FormulaTokenType.EOF) {
            throw FormulaParseException("Unexpected token '${next.text}' at ${next.position}")
        }
        return node
    }

    private fun parseComparison(): FormulaNode {
        var left = parseAdditive()
        val token = peek()
        if (token.type == FormulaTokenType.OPERATOR && token.text in COMPARISON_OPERATORS) {
            advance()
            val right = parseAdditive()
            left = BinaryNode(token.text, left, right)
        }
        return left
    }

    private fun parseAdditive(): FormulaNode {
        var left = parseMultiplicative()
        while (true) {
            val token = peek()
            if (token.type == FormulaTokenType.OPERATOR && (token.text == "+" || token.text == "-")) {
                advance()
                val right = parseMultiplicative()
                left = BinaryNode(token.text, left, right)
            } else {
                return left
            }
        }
    }

    private fun parseMultiplicative(): FormulaNode {
        var left = parseUnary()
        while (true) {
            val token = peek()
            if (token.type == FormulaTokenType.OPERATOR && (token.text == "*" || token.text == "/")) {
                advance()
                val right = parseUnary()
                left = BinaryNode(token.text, left, right)
            } else {
                return left
            }
        }
    }

    private fun parseUnary(): FormulaNode {
        val token = peek()
        if (token.type == FormulaTokenType.OPERATOR && (token.text == "+" || token.text == "-")) {
            advance()
            enterDepth(token.position)
            try {
                val operand = parseUnary()
                return if (token.text == "+") operand else UnaryNode('-', operand)
            } finally {
                depth--
            }
        }
        return parsePrimary()
    }

    private fun parsePrimary(): FormulaNode {
        val token = peek()
        return when (token.type) {
            FormulaTokenType.NUMBER -> {
                advance()
                NumberLiteralNode(token.numberValue)
            }
            FormulaTokenType.STRING -> {
                advance()
                StringLiteralNode(token.text)
            }
            FormulaTokenType.CELL -> parseCellOrRange()
            FormulaTokenType.IDENTIFIER -> parseIdentifier()
            FormulaTokenType.LPAREN -> {
                advance()
                enterDepth(token.position)
                try {
                    val inner = parseComparison()
                    val closing = peek()
                    if (closing.type != FormulaTokenType.RPAREN) {
                        throw FormulaParseException("Missing ')' at ${closing.position}")
                    }
                    advance()
                    inner
                } finally {
                    depth--
                }
            }
            FormulaTokenType.EOF -> throw FormulaParseException("Unexpected end of formula")
            else -> throw FormulaParseException("Unexpected token '${token.text}' at ${token.position}")
        }
    }

    private fun parseCellOrRange(): FormulaNode {
        val first = advance()
        val firstAddress = SpreadsheetCellAddress.parse(first.text)
        if (peek().type == FormulaTokenType.COLON) {
            advance()
            val second = peek()
            if (second.type != FormulaTokenType.CELL) {
                throw FormulaParseException("Expected cell reference after ':' at ${second.position}")
            }
            advance()
            val secondAddress = SpreadsheetCellAddress.parse(second.text)
            if (firstAddress == null || secondAddress == null) {
                return InvalidReferenceNode("${first.text}:${second.text}")
            }
            return RangeReferenceNode(firstAddress, secondAddress)
        }
        return if (firstAddress == null) {
            InvalidReferenceNode(first.text)
        } else {
            CellReferenceNode(firstAddress)
        }
    }

    private fun parseIdentifier(): FormulaNode {
        val token = advance()
        val upper = token.text.uppercase(Locale.US)
        if (peek().type == FormulaTokenType.LPAREN) {
            val open = advance()
            enterDepth(open.position)
            try {
                val arguments = ArrayList<FormulaNode>()
                if (peek().type != FormulaTokenType.RPAREN) {
                    while (true) {
                        arguments.add(parseComparison())
                        if (peek().type == FormulaTokenType.COMMA) {
                            advance()
                            continue
                        }
                        break
                    }
                }
                val closing = peek()
                if (closing.type != FormulaTokenType.RPAREN) {
                    throw FormulaParseException("Missing ')' in call to '${token.text}' at ${closing.position}")
                }
                advance()
                return FunctionNode(upper, arguments)
            } finally {
                depth--
            }
        }
        return when (upper) {
            "TRUE" -> BooleanLiteralNode(true)
            "FALSE" -> BooleanLiteralNode(false)
            else -> NameNode(token.text)
        }
    }

    private fun enterDepth(position: Int) {
        depth++
        if (depth > MAX_FORMULA_NESTING) {
            throw FormulaParseException("Formula nested too deeply at $position")
        }
    }

    private fun peek(): FormulaToken = tokens[index]

    private fun advance(): FormulaToken {
        val token = tokens[index]
        if (index < tokens.size - 1) index++
        return token
    }

    companion object {
        private val COMPARISON_OPERATORS = setOf("=", "<>", "<", "<=", ">", ">=")
        private const val MAX_FORMULA_NESTING = 64
    }
}

// ── Formula evaluator ────────────────────────────────────────────────────────

private fun evaluateFormula(
    root: FormulaNode,
    lookup: (SpreadsheetCellAddress) -> SpreadsheetValue,
): SpreadsheetValue {
    return FormulaEvaluator(lookup).evaluate(root)
}

private class FormulaEvaluator(
    private val lookup: (SpreadsheetCellAddress) -> SpreadsheetValue,
) {
    fun evaluate(node: FormulaNode): SpreadsheetValue = when (node) {
        is NumberLiteralNode -> SpreadsheetValue.Number(node.value)
        is StringLiteralNode -> SpreadsheetValue.Text(node.value)
        is BooleanLiteralNode -> SpreadsheetValue.BooleanValue(node.value)
        is CellReferenceNode -> lookup(node.address)
        is RangeReferenceNode -> SpreadsheetValue.Error(SpreadsheetErrorCode.VALUE)
        is InvalidReferenceNode -> SpreadsheetValue.Error(SpreadsheetErrorCode.REF)
        is NameNode -> SpreadsheetValue.Error(SpreadsheetErrorCode.NAME)
        is UnaryNode -> evaluateUnary(node)
        is BinaryNode -> evaluateBinary(node)
        is FunctionNode -> evaluateFunction(node)
    }

    private fun evaluateUnary(node: UnaryNode): SpreadsheetValue {
        val operand = evaluate(node.operand)
        if (operand is SpreadsheetValue.Error) return operand
        val number = toNumber(operand)
            ?: return SpreadsheetValue.Error(SpreadsheetErrorCode.VALUE)
        val result = if (node.operator == '-') -number else number
        return finiteNumber(result)
    }

    private fun evaluateBinary(node: BinaryNode): SpreadsheetValue {
        if (node.operator in COMPARISON_OPERATORS) {
            return evaluateComparison(node)
        }
        val left = evaluate(node.left)
        if (left is SpreadsheetValue.Error) return left
        val right = evaluate(node.right)
        if (right is SpreadsheetValue.Error) return right
        val leftNumber = toNumber(left)
            ?: return SpreadsheetValue.Error(SpreadsheetErrorCode.VALUE)
        val rightNumber = toNumber(right)
            ?: return SpreadsheetValue.Error(SpreadsheetErrorCode.VALUE)
        return when (node.operator) {
            "+" -> finiteNumber(leftNumber + rightNumber)
            "-" -> finiteNumber(leftNumber - rightNumber)
            "*" -> finiteNumber(leftNumber * rightNumber)
            "/" -> {
                if (rightNumber == 0.0) {
                    SpreadsheetValue.Error(SpreadsheetErrorCode.DIV_ZERO)
                } else {
                    finiteNumber(leftNumber / rightNumber)
                }
            }
            else -> SpreadsheetValue.Error(SpreadsheetErrorCode.SYNTAX)
        }
    }

    private fun evaluateComparison(node: BinaryNode): SpreadsheetValue {
        val left = evaluate(node.left)
        if (left is SpreadsheetValue.Error) return left
        val right = evaluate(node.right)
        if (right is SpreadsheetValue.Error) return right

        val comparison: Int = when {
            left is SpreadsheetValue.Text && right is SpreadsheetValue.Text -> {
                if (node.operator == "=" || node.operator == "<>") {
                    val equal = left.text.equals(right.text, ignoreCase = true)
                    return SpreadsheetValue.BooleanValue(if (node.operator == "=") equal else !equal)
                }
                left.text.compareTo(right.text, ignoreCase = true)
            }
            left is SpreadsheetValue.BooleanValue && right is SpreadsheetValue.BooleanValue -> {
                left.value.compareTo(right.value)
            }
            else -> {
                val leftNumber = toNumber(left)
                    ?: return SpreadsheetValue.Error(SpreadsheetErrorCode.VALUE)
                val rightNumber = toNumber(right)
                    ?: return SpreadsheetValue.Error(SpreadsheetErrorCode.VALUE)
                leftNumber.compareTo(rightNumber)
            }
        }
        val matched = when (node.operator) {
            "=" -> comparison == 0
            "<>" -> comparison != 0
            "<" -> comparison < 0
            "<=" -> comparison <= 0
            ">" -> comparison > 0
            ">=" -> comparison >= 0
            else -> return SpreadsheetValue.Error(SpreadsheetErrorCode.SYNTAX)
        }
        return SpreadsheetValue.BooleanValue(matched)
    }

    private fun evaluateFunction(node: FunctionNode): SpreadsheetValue {
        return when (node.name) {
            "SUM" -> aggregate(node.arguments) { values ->
                SpreadsheetValue.Number(values.sum())
            }
            "AVG", "AVERAGE" -> aggregate(node.arguments) { values ->
                if (values.isEmpty()) {
                    SpreadsheetValue.Error(SpreadsheetErrorCode.DIV_ZERO)
                } else {
                    SpreadsheetValue.Number(values.sum() / values.size)
                }
            }
            "MIN" -> aggregate(node.arguments) { values ->
                SpreadsheetValue.Number(values.minOrNull() ?: 0.0)
            }
            "MAX" -> aggregate(node.arguments) { values ->
                SpreadsheetValue.Number(values.maxOrNull() ?: 0.0)
            }
            "COUNT" -> aggregate(node.arguments) { values ->
                SpreadsheetValue.Number(values.size.toDouble())
            }
            "IF" -> evaluateIf(node.arguments)
            else -> SpreadsheetValue.Error(SpreadsheetErrorCode.NAME)
        }
    }

    private inline fun aggregate(
        arguments: List<FormulaNode>,
        combine: (List<Double>) -> SpreadsheetValue,
    ): SpreadsheetValue {
        if (arguments.isEmpty()) {
            return combine(emptyList())
        }
        val numbers = ArrayList<Double>()
        for (argument in arguments) {
            val values: List<SpreadsheetValue> = if (argument is RangeReferenceNode) {
                expandRange(argument)
            } else {
                listOf(evaluate(argument))
            }
            for (value in values) {
                when (value) {
                    is SpreadsheetValue.Error -> return value
                    is SpreadsheetValue.Number -> numbers.add(value.value)
                    // Text, booleans and blanks are ignored by aggregate functions.
                    is SpreadsheetValue.Text, is SpreadsheetValue.BooleanValue,
                    SpreadsheetValue.Empty -> Unit
                }
            }
        }
        return combine(numbers)
    }

    private fun expandRange(range: RangeReferenceNode): List<SpreadsheetValue> {
        val minColumn = min(range.start.column, range.end.column)
        val maxColumn = max(range.start.column, range.end.column)
        val minRow = min(range.start.row, range.end.row)
        val maxRow = max(range.start.row, range.end.row)
        val values = ArrayList<SpreadsheetValue>((maxColumn - minColumn + 1) * (maxRow - minRow + 1))
        for (row in minRow..maxRow) {
            for (column in minColumn..maxColumn) {
                values.add(lookup(SpreadsheetCellAddress(column, row)))
            }
        }
        return values
    }

    private fun evaluateIf(arguments: List<FormulaNode>): SpreadsheetValue {
        if (arguments.size < 2 || arguments.size > 3) {
            return SpreadsheetValue.Error(SpreadsheetErrorCode.SYNTAX)
        }
        val condition = evaluate(arguments[0])
        val truth = when (condition) {
            is SpreadsheetValue.Error -> return condition
            is SpreadsheetValue.BooleanValue -> condition.value
            is SpreadsheetValue.Number -> condition.value != 0.0
            is SpreadsheetValue.Text -> condition.text.isNotEmpty()
            SpreadsheetValue.Empty -> false
        }
        if (truth) return evaluate(arguments[1])
        return if (arguments.size == 3) {
            evaluate(arguments[2])
        } else {
            SpreadsheetValue.BooleanValue(false)
        }
    }

    private fun toNumber(value: SpreadsheetValue): Double? = when (value) {
        is SpreadsheetValue.Number -> value.value
        is SpreadsheetValue.BooleanValue -> if (value.value) 1.0 else 0.0
        is SpreadsheetValue.Text -> value.text.trim().toDoubleOrNull()
        SpreadsheetValue.Empty -> 0.0
        is SpreadsheetValue.Error -> null
    }

    private fun finiteNumber(value: Double): SpreadsheetValue =
        if (value.isFinite()) {
            SpreadsheetValue.Number(value)
        } else {
            SpreadsheetValue.Error(SpreadsheetErrorCode.VALUE)
        }

    companion object {
        private val COMPARISON_OPERATORS = setOf("=", "<>", "<", "<=", ">", ">=")
    }
}
