package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpatialSpreadsheetLensTest {

    private fun sheet(): SpatialSpreadsheetLens = SpatialSpreadsheetLens()

    private fun SpatialSpreadsheetLens.number(a1: String): Double {
        val value = value(a1)
        assertTrue("Expected number at $a1 but was $value", value is SpreadsheetValue.Number)
        return (value as SpreadsheetValue.Number).value
    }

    private fun SpatialSpreadsheetLens.errorCode(a1: String): SpreadsheetErrorCode? =
        (value(a1) as? SpreadsheetValue.Error)?.code

    private fun assertClose(expected: Double, actual: Double, tolerance: Double = 1e-9) {
        assertTrue("Expected $expected but was $actual", abs(expected - actual) <= tolerance)
    }

    // ── Addressing ───────────────────────────────────────────────────────────

    @Test
    fun addressParsing_acceptsA1ThroughZ99CaseInsensitively() {
        val a1 = SpreadsheetCellAddress.parse("A1")
        assertEquals(SpreadsheetCellAddress(0, 0), a1)
        assertEquals("A1", a1!!.a1)
        assertEquals(SpreadsheetCellAddress(25, 98), SpreadsheetCellAddress.parse("z99"))
        assertEquals("Z99", SpreadsheetCellAddress.parse("Z99")!!.a1)
        assertEquals(SpreadsheetCellAddress(2, 41), SpreadsheetCellAddress.parse("C42"))
    }

    @Test
    fun addressParsing_rejectsOutOfBoundsAndMalformedLabels() {
        assertNull(SpreadsheetCellAddress.parse("A0"))
        assertNull(SpreadsheetCellAddress.parse("A100"))
        assertNull(SpreadsheetCellAddress.parse("AA1"))
        assertNull(SpreadsheetCellAddress.parse("A01"))
        assertNull(SpreadsheetCellAddress.parse("1A"))
        assertNull(SpreadsheetCellAddress.parse(""))
        assertNull(SpreadsheetCellAddress.parse("A1:B2"))
        assertThrows(IllegalArgumentException::class.java) {
            SpreadsheetCellAddress.fromA1("AA1")
        }
        assertThrows(IllegalArgumentException::class.java) {
            sheet().setCell("A100", "1")
        }
    }

    // ── Literals & arithmetic ────────────────────────────────────────────────

    @Test
    fun numericAndTextLiterals_areStoredAndDisplayed() {
        val sheet = sheet()
        sheet.setCell("A1", "42")
        sheet.setCell("A2", " 3.5 ")
        sheet.setCell("A3", "hello")

        assertEquals(42.0, sheet.number("A1"), 0.0)
        assertEquals("42", sheet.displayValue("A1"))
        assertEquals(3.5, sheet.number("A2"), 0.0)
        assertEquals("3.5", sheet.displayValue("A2"))
        assertEquals(SpreadsheetValue.Text("hello"), sheet.value("A3"))
        assertEquals("hello", sheet.displayValue("A3"))
        assertEquals(SpreadsheetValue.Empty, sheet.value("B9"))
        assertEquals("", sheet.displayValue("B9"))
    }

    @Test
    fun arithmetic_respectsPrecedenceParenthesesAndUnaryOperators() {
        val sheet = sheet()
        sheet.setCell("A1", "=1+2*3")
        sheet.setCell("A2", "=(1+2)*3")
        sheet.setCell("A3", "=-4/2+10")
        sheet.setCell("A4", "=2*(3+4)-5/2")
        sheet.setCell("A5", "=10--5")
        sheet.setCell("A6", "=1.5*2")

        assertEquals(7.0, sheet.number("A1"), 0.0)
        assertEquals(9.0, sheet.number("A2"), 0.0)
        assertEquals(8.0, sheet.number("A3"), 0.0)
        assertEquals(11.5, sheet.number("A4"), 0.0)
        assertEquals(15.0, sheet.number("A5"), 0.0)
        assertEquals(3.0, sheet.number("A6"), 0.0)
    }

    @Test
    fun arithmetic_readsCellReferencesAndBlankCellsAsZero() {
        val sheet = sheet()
        sheet.setCell("A1", "10")
        sheet.setCell("A2", "=A1+B1*2")
        sheet.setCell("A3", "=A1/4")
        sheet.setCell("B1", "5")

        assertEquals(20.0, sheet.number("A2"), 0.0)
        assertEquals(2.5, sheet.number("A3"), 0.0)
    }

    @Test
    fun textInArithmetic_producesValueError() {
        val sheet = sheet()
        sheet.setCell("A1", "hello")
        sheet.setCell("A2", "=A1+1")
        sheet.setCell("A3", "=A1&\"!\"")

        assertEquals(SpreadsheetErrorCode.VALUE, sheet.errorCode("A2"))
        assertEquals("#VALUE!", sheet.displayValue("A2"))
        // '&' is not a supported operator.
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A3"))
    }

    // ── Aggregate functions ──────────────────────────────────────────────────

    @Test
    fun aggregateFunctions_handleRangesAndIgnoreTextAndBlanks() {
        val sheet = sheet()
        listOf(10.0, 20.0, 30.0, 40.0).forEachIndexed { index, value ->
            sheet.setCell("A${index + 1}", value.toString())
        }
        sheet.setCell("A5", "note")
        sheet.setCell("B1", "=SUM(A1:A5)")
        sheet.setCell("B2", "=AVG(A1:A5)")
        sheet.setCell("B3", "=MIN(A1:A5)")
        sheet.setCell("B4", "=MAX(A1:A5)")
        sheet.setCell("B5", "=COUNT(A1:A5)")

        assertEquals(100.0, sheet.number("B1"), 0.0)
        assertEquals(25.0, sheet.number("B2"), 0.0)
        assertEquals(10.0, sheet.number("B3"), 0.0)
        assertEquals(40.0, sheet.number("B4"), 0.0)
        assertEquals(4.0, sheet.number("B5"), 0.0)
    }

    @Test
    fun aggregateFunctions_supportMultipleArgumentsAndNestedFormulas() {
        val sheet = sheet()
        sheet.setCell("A1", "1")
        sheet.setCell("A2", "2")
        sheet.setCell("A3", "3")
        sheet.setCell("B1", "=SUM(A1:A2, 10, A3*2)")
        sheet.setCell("B2", "=AVERAGE(2, 4, 6)")
        sheet.setCell("B3", "=MIN(5, 2, 9)")
        sheet.setCell("B4", "=MAX(5, 2, 9)")
        sheet.setCell("B5", "=COUNT(A1:A3, 4, 5)")
        sheet.setCell("B6", "=SUM(A1:A3)+COUNT(A1:A3)")

        assertEquals(19.0, sheet.number("B1"), 0.0)
        assertEquals(4.0, sheet.number("B2"), 0.0)
        assertEquals(2.0, sheet.number("B3"), 0.0)
        assertEquals(9.0, sheet.number("B4"), 0.0)
        assertEquals(5.0, sheet.number("B5"), 0.0)
        assertEquals(9.0, sheet.number("B6"), 0.0)
    }

    @Test
    fun aggregateFunctions_emptyRangeDefaults() {
        val sheet = sheet()
        sheet.setCell("A1", "=SUM(B1:B3)")
        sheet.setCell("A2", "=AVG(B1:B3)")
        sheet.setCell("A3", "=MIN(B1:B3)")
        sheet.setCell("A4", "=MAX(B1:B3)")
        sheet.setCell("A5", "=COUNT(B1:B3)")
        sheet.setCell("A6", "=AVG(1, 2)")

        assertEquals(0.0, sheet.number("A1"), 0.0)
        assertEquals(SpreadsheetErrorCode.DIV_ZERO, sheet.errorCode("A2"))
        assertEquals(0.0, sheet.number("A3"), 0.0)
        assertEquals(0.0, sheet.number("A4"), 0.0)
        assertEquals(0.0, sheet.number("A5"), 0.0)
        assertEquals(1.5, sheet.number("A6"), 0.0)
    }

    @Test
    fun aggregateFunctions_propagateCellErrors() {
        val sheet = sheet()
        sheet.setCell("A1", "=1/0")
        sheet.setCell("A2", "=SUM(A1, A3)")
        sheet.setCell("A3", "=MAX(A1, 5)")
        sheet.setCell("A4", "=COUNT(A1, A3)")

        assertEquals(SpreadsheetErrorCode.DIV_ZERO, sheet.errorCode("A2"))
        assertEquals(SpreadsheetErrorCode.DIV_ZERO, sheet.errorCode("A3"))
        assertEquals(SpreadsheetErrorCode.DIV_ZERO, sheet.errorCode("A4"))
    }

    // ── IF & comparisons ─────────────────────────────────────────────────────

    @Test
    fun ifFunction_handlesComparisonsStringsAndNestedBranches() {
        val sheet = sheet()
        sheet.setCell("A1", "7")
        sheet.setCell("A2", "=IF(A1>5, \"big\", \"small\")")
        sheet.setCell("A3", "=IF(A1<=5, \"big\", \"small\")")
        sheet.setCell("A4", "=IF(A1=7, IF(A1<>8, 100, 200), 300)")
        sheet.setCell("A5", "=IF(\"yes\"=\"YES\", 1, 0)")
        sheet.setCell("A6", "=IF(0, 1, 2)")
        sheet.setCell("A7", "=IF(TRUE, 10)")
        sheet.setCell("A8", "=IF(FALSE, 10)")

        assertEquals(SpreadsheetValue.Text("big"), sheet.value("A2"))
        assertEquals(SpreadsheetValue.Text("small"), sheet.value("A3"))
        assertEquals(100.0, sheet.number("A4"), 0.0)
        assertEquals(1.0, sheet.number("A5"), 0.0)
        assertEquals(2.0, sheet.number("A6"), 0.0)
        assertEquals(10.0, sheet.number("A7"), 0.0)
        assertEquals(SpreadsheetValue.BooleanValue(false), sheet.value("A8"))
    }

    @Test
    fun ifFunction_onlyEvaluatesSelectedBranch() {
        val sheet = sheet()
        sheet.setCell("A1", "1")
        sheet.setCell("A2", "=IF(A1=1, 42, 1/0)")
        sheet.setCell("A3", "=IF(A1=2, 1/0, 99)")

        assertEquals(42.0, sheet.number("A2"), 0.0)
        assertEquals(99.0, sheet.number("A3"), 0.0)
    }

    @Test
    fun ifFunction_propagatesConditionErrorAndRejectsBadArity() {
        val sheet = sheet()
        sheet.setCell("A1", "=1/0")
        sheet.setCell("A2", "=IF(A1>0, 1, 2)")
        sheet.setCell("A3", "=IF(1)")
        sheet.setCell("A4", "=IF(1,2,3,4)")

        assertEquals(SpreadsheetErrorCode.DIV_ZERO, sheet.errorCode("A2"))
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A3"))
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A4"))
    }

    // ── Error handling ───────────────────────────────────────────────────────

    @Test
    fun divisionByZero_isReportedAsDivZeroAndPropagates() {
        val sheet = sheet()
        sheet.setCell("A1", "10")
        sheet.setCell("A2", "=A1/(5-5)")
        sheet.setCell("A3", "=A2+1")
        sheet.setCell("A4", "=0/5")

        assertEquals(SpreadsheetErrorCode.DIV_ZERO, sheet.errorCode("A2"))
        assertEquals("#DIV/0!", sheet.displayValue("A2"))
        assertEquals(SpreadsheetErrorCode.DIV_ZERO, sheet.errorCode("A3"))
        assertEquals(0.0, sheet.number("A4"), 0.0)
    }

    @Test
    fun invalidReferences_produceRefError() {
        val sheet = sheet()
        sheet.setCell("A1", "=A100")
        sheet.setCell("A2", "=AA1")
        sheet.setCell("A3", "=A0")
        sheet.setCell("A4", "=SUM(A1:A100)")
        sheet.setCell("A5", "=SUM(AA1:AB2)")
        sheet.setCell("A6", "=A100+1")
        sheet.setCell("A7", "=A1+1")

        assertEquals(SpreadsheetErrorCode.REF, sheet.errorCode("A1"))
        assertEquals("#REF!", sheet.displayValue("A1"))
        assertEquals(SpreadsheetErrorCode.REF, sheet.errorCode("A2"))
        assertEquals(SpreadsheetErrorCode.REF, sheet.errorCode("A3"))
        assertEquals(SpreadsheetErrorCode.REF, sheet.errorCode("A4"))
        assertEquals(SpreadsheetErrorCode.REF, sheet.errorCode("A5"))
        assertEquals(SpreadsheetErrorCode.REF, sheet.errorCode("A6"))
        assertEquals(SpreadsheetErrorCode.REF, sheet.errorCode("A7"))
    }

    @Test
    fun malformedFormulas_reportSyntaxErrorWithoutCrashing() {
        val sheet = sheet()
        sheet.setCell("A1", "=")
        sheet.setCell("A2", "=1+")
        sheet.setCell("A3", "=(1+2")
        sheet.setCell("A4", "=1+2)")
        sheet.setCell("A5", "=1 2")
        sheet.setCell("A6", "=\"unterminated")
        sheet.setCell("A7", "=UNKNOWN(1)")
        sheet.setCell("A8", "=FOO")

        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A1"))
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A2"))
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A3"))
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A4"))
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A5"))
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A6"))
        assertEquals(SpreadsheetErrorCode.NAME, sheet.errorCode("A7"))
        assertEquals(SpreadsheetErrorCode.NAME, sheet.errorCode("A8"))
    }

    @Test
    fun deeplyNestedFormula_doesNotOverflowStack() {
        val sheet = sheet()
        val deep = "=" + "(".repeat(300) + "1" + ")".repeat(300)
        sheet.setCell("A1", deep)
        assertEquals(SpreadsheetErrorCode.SYNTAX, sheet.errorCode("A1"))
        sheet.setCell("A2", "=1")
        assertEquals(1.0, sheet.number("A2"), 0.0)
    }

    // ── Circular references ──────────────────────────────────────────────────

    @Test
    fun selfReference_isDetectedAsCycle() {
        val sheet = sheet()
        sheet.setCell("A1", "=A1+1")

        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("A1"))
        assertEquals("#CYCLE!", sheet.displayValue("A1"))
    }

    @Test
    fun mutualCycles_andDownstreamCells_reportCycle() {
        val sheet = sheet()
        sheet.setCell("A1", "=A2+1")
        sheet.setCell("A2", "=A1+1")
        sheet.setCell("A3", "=A2*2")
        sheet.setCell("B1", "=B2")
        sheet.setCell("B2", "=B3")
        sheet.setCell("B3", "=B1")

        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("A1"))
        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("A2"))
        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("A3"))
        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("B1"))
        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("B2"))
        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("B3"))
    }

    @Test
    fun cycleThroughRange_isDetected() {
        val sheet = sheet()
        sheet.setCell("A1", "1")
        sheet.setCell("A2", "=SUM(A1:A3)")
        sheet.setCell("A3", "=A2+1")

        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("A2"))
        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("A3"))
    }

    @Test
    fun breakingCycle_recoversAllDependentCells() {
        val sheet = sheet()
        sheet.setCell("A1", "=B1+1")
        sheet.setCell("B1", "=A1+1")
        sheet.setCell("C1", "=A1*10")
        assertEquals(SpreadsheetErrorCode.CYCLE, sheet.errorCode("C1"))

        sheet.setCell("B1", "5")
        assertEquals(6.0, sheet.number("A1"), 0.0)
        assertEquals(5.0, sheet.number("B1"), 0.0)
        assertEquals(60.0, sheet.number("C1"), 0.0)
    }

    // ── Reactive dependency recalculation ───────────────────────────────────

    @Test
    fun editsRecalculateDependentsInDependencyOrder() {
        val sheet = sheet()
        sheet.setCell("A1", "1")
        sheet.setCell("B1", "=A1+1")
        sheet.setCell("C1", "=B1*2")
        sheet.setCell("D1", "=SUM(A1:C1)")

        assertEquals(2.0, sheet.number("B1"), 0.0)
        assertEquals(4.0, sheet.number("C1"), 0.0)
        assertEquals(7.0, sheet.number("D1"), 0.0)

        // Setting C1 before B1 would have observed stale values in a naive pass.
        val reverse = sheet()
        reverse.setCell("C1", "=B1*2")
        reverse.setCell("B1", "=A1+1")
        reverse.setCell("D1", "=SUM(A1:C1)")
        reverse.setCell("A1", "5")
        reverse.setCell("B1", "20")

        assertEquals(20.0, reverse.number("B1"), 0.0)
        assertEquals(40.0, reverse.number("C1"), 0.0)
        assertEquals(65.0, reverse.number("D1"), 0.0)
    }

    @Test
    fun clearingCellUpdatesDependentsAndSnapshot() {
        val sheet = sheet()
        sheet.setCell("A1", "10")
        sheet.setCell("A2", "=A1+5")
        sheet.setCell("A3", "=SUM(A1:A2)")
        assertEquals(25.0, sheet.number("A3"), 0.0)

        sheet.clearCell("A1")
        assertEquals(SpreadsheetValue.Empty, sheet.value("A1"))
        assertEquals("", sheet.rawValue("A1"))
        assertEquals(5.0, sheet.number("A2"), 0.0)
        assertEquals(5.0, sheet.number("A3"), 0.0)

        sheet.setCell("A1", "3")
        assertEquals(8.0, sheet.number("A2"), 0.0)
        assertEquals(11.0, sheet.number("A3"), 0.0)
    }

    @Test
    fun settingCellToEmptyStringClearsIt() {
        val sheet = sheet()
        sheet.setCell("A1", "9")
        sheet.setCell("B1", "=A1*2")
        assertEquals(18.0, sheet.number("B1"), 0.0)

        sheet.setCell("A1", "")
        assertEquals(SpreadsheetValue.Empty, sheet.value("A1"))
        assertEquals(0.0, sheet.number("B1"), 0.0)
        assertNull(sheet.state.value.cells[SpreadsheetCellAddress.parse("A1")])
    }

    @Test
    fun stateFlowEmitsReactiveSnapshotsWithDependencies() = runBlocking {
        val sheet = sheet()
        val initial = sheet.state.value
        assertEquals(0L, initial.revision)
        assertTrue(initial.cells.isEmpty())

        sheet.setCell("A1", "2")
        sheet.setCell("A2", "=A1*3")
        val first = sheet.state.first()
        assertEquals(2L, first.revision)
        assertEquals("6", first.display("A2"))
        val cell = first.cell("A2")
        assertNotNull(cell)
        assertTrue(cell!!.isFormula)
        assertEquals(setOf(SpreadsheetCellAddress(0, 0)), cell.dependencies)

        sheet.setCell("A1", "4")
        val second = sheet.state.value
        assertEquals(3L, second.revision)
        assertEquals(12.0, (second.value("A2") as SpreadsheetValue.Number).value, 0.0)

        sheet.setCell("B1", "=A2+1")
        assertEquals("13", sheet.state.value.display("B1"))

        sheet.clear()
        assertEquals(5L, sheet.state.value.revision)
        assertTrue(sheet.state.value.cells.isEmpty())
        assertEquals(SpreadsheetValue.Empty, sheet.value("A2"))
    }

    @Test
    fun sheetBounds_allowFullZ99SheetAndLargeRangeAggregates() {
        val sheet = sheet()
        sheet.setCell("Z99", "5")
        sheet.setCell("A1", "=SUM(A2:Z99)")
        sheet.setCell("B1", "=COUNT(A2:Z99)")
        sheet.setCell("C1", "=Z99*2")

        assertEquals(5.0, sheet.number("A1"), 0.0)
        assertEquals(1.0, sheet.number("B1"), 0.0)
        assertEquals(10.0, sheet.number("C1"), 0.0)
    }

    // ── CSV import / export ──────────────────────────────────────────────────

    @Test
    fun importCsv_parsesQuotedCommasNewlinesAndEscapedQuotes() {
        val sheet = sheet()
        val csv = "name,note,amount\r\n" +
            "\"Doe, Jane\",\"line1\nline2\",12.5\r\n" +
            "\"He said \"\"hi\"\"\",plain,=C2*4\r\n"
        sheet.importCsv(csv)

        assertEquals(SpreadsheetValue.Text("name"), sheet.value("A1"))
        assertEquals(SpreadsheetValue.Text("Doe, Jane"), sheet.value("A2"))
        assertEquals(SpreadsheetValue.Text("line1\nline2"), sheet.value("B2"))
        assertEquals(12.5, sheet.number("C2"), 0.0)
        assertEquals(SpreadsheetValue.Text("He said \"hi\""), sheet.value("A3"))
        assertEquals(50.0, sheet.number("C3"), 0.0)
    }

    @Test
    fun importCsv_handlesLfCrlfAndTrailingNewlines() {
        val sheet = sheet()
        sheet.importCsv("1,2\r\n3,4\r\n")
        assertEquals(1.0, sheet.number("A1"), 0.0)
        assertEquals(2.0, sheet.number("B1"), 0.0)
        assertEquals(3.0, sheet.number("A2"), 0.0)
        assertEquals(4.0, sheet.number("B2"), 0.0)
        assertNull(sheet.state.value.cells[SpreadsheetCellAddress.parse("A3")])

        sheet.importCsv("5,6\n7,8")
        assertEquals(5.0, sheet.number("A1"), 0.0)
        assertEquals(8.0, sheet.number("B2"), 0.0)
        assertNull(sheet.state.value.cells[SpreadsheetCellAddress.parse("A3")])
    }

    @Test
    fun importCsv_replacesPreviousContentAndRecalculatesFormulas() {
        val sheet = sheet()
        sheet.setCell("Z99", "old")
        sheet.importCsv("10,20,=A1+B1")

        assertEquals(SpreadsheetValue.Empty, sheet.value("Z99"))
        assertEquals(30.0, sheet.number("C1"), 0.0)
        assertEquals(2L, sheet.state.value.revision)
    }

    @Test
    fun importCsv_truncatesBeyondSheetBoundsWithoutCrashing() {
        val sheet = sheet()
        val manyColumns = (1..30).joinToString(",") { it.toString() }
        val manyRows = List(105) { manyColumns }.joinToString("\n")
        sheet.importCsv(manyRows)

        assertEquals(1.0, sheet.number("A1"), 0.0)
        assertEquals(26.0, sheet.number("Z1"), 0.0)
        assertEquals(26 * 99, sheet.state.value.cells.size)
        assertNull(sheet.state.value.cells[SpreadsheetCellAddress.parse("A100")])
    }

    @Test
    fun exportCsv_usesEvaluatedValuesAndRfc4180Quoting() {
        val sheet = sheet()
        sheet.setCell("A1", "name")
        sheet.setCell("B1", "value")
        sheet.setCell("A2", "Doe, Jane")
        sheet.setCell("B2", "=2+3")
        sheet.setCell("A3", "He said \"hi\"")
        sheet.setCell("B3", "line1\nline2")

        val expected = "name,value\r\n" +
            "\"Doe, Jane\",5\r\n" +
            "\"He said \"\"hi\"\"\",\"line1\nline2\""
        assertEquals(expected, sheet.exportCsv())
    }

    @Test
    fun exportCsv_emptySheetReturnsEmptyString() {
        val sheet = sheet()
        assertEquals("", sheet.exportCsv())
        sheet.setCell("A1", "")
        assertEquals("", sheet.exportCsv())
    }

    @Test
    fun exportCsv_roundTripsThroughImport() {
        val sheet = sheet()
        sheet.setCell("A1", "alpha")
        sheet.setCell("B1", "beta, gamma")
        sheet.setCell("A2", "\"quoted\"")
        sheet.setCell("B2", "=1+1")
        val csv = sheet.exportCsv()

        val imported = sheet()
        imported.importCsv(csv)
        assertEquals(SpreadsheetValue.Text("alpha"), imported.value("A1"))
        assertEquals(SpreadsheetValue.Text("beta, gamma"), imported.value("B1"))
        assertEquals(SpreadsheetValue.Text("\"quoted\""), imported.value("A2"))
        assertEquals(2.0, imported.number("B2"), 0.0)
        assertEquals(2.0, imported.number("B2"), 0.0)
        assertEquals(SpreadsheetValue.Empty, imported.value("C1"))
    }

    @Test
    fun importCsv_trailingEmptyFieldsAndBlankLinesArePreservedWithinBounds() {
        val sheet = sheet()
        sheet.importCsv("1,,3\n,,\n5,6,")

        assertEquals(1.0, sheet.number("A1"), 0.0)
        assertEquals(SpreadsheetValue.Empty, sheet.value("B1"))
        assertEquals(3.0, sheet.number("C1"), 0.0)
        assertEquals(SpreadsheetValue.Empty, sheet.value("B2"))
        assertEquals(5.0, sheet.number("A3"), 0.0)
        assertEquals(6.0, sheet.number("B3"), 0.0)
        assertEquals(SpreadsheetValue.Empty, sheet.value("C3"))
    }

    @Test
    fun textLiteralContainingFormulaCharacters_isNotEvaluated() {
        val sheet = sheet()
        sheet.setCell("A1", "'=1+1")
        sheet.setCell("A2", "hello world")
        sheet.setCell("A3", "=IF(TRUE, \"=1+1\", \"no\")")

        assertEquals(SpreadsheetValue.Text("'=1+1"), sheet.value("A1"))
        assertEquals(SpreadsheetValue.Text("hello world"), sheet.value("A2"))
        assertEquals(SpreadsheetValue.Text("=1+1"), sheet.value("A3"))
    }

    @Test
    fun booleanComparisonOperators_workAcrossNumbersAndText() {
        val sheet = sheet()
        sheet.setCell("A1", "=5>=5")
        sheet.setCell("A2", "=5<>5")
        sheet.setCell("A3", "=2<3")
        sheet.setCell("A4", "=10>20")
        sheet.setCell("A5", "=\"a\"<\"b\"")

        assertEquals(SpreadsheetValue.BooleanValue(true), sheet.value("A1"))
        assertEquals(SpreadsheetValue.BooleanValue(false), sheet.value("A2"))
        assertEquals(SpreadsheetValue.BooleanValue(true), sheet.value("A3"))
        assertEquals(SpreadsheetValue.BooleanValue(false), sheet.value("A4"))
        assertEquals(SpreadsheetValue.BooleanValue(true), sheet.value("A5"))
    }

    @Test
    fun numericFormatting_handlesDecimalsAndBankerStyleArtifacts() {
        val sheet = sheet()
        sheet.setCell("A1", "=0.1+0.2")
        sheet.setCell("A2", "=1/3")
        sheet.setCell("A3", "=2.50")
        sheet.setCell("A4", "=TRUE")

        assertClose(0.3, sheet.number("A1"))
        assertEquals("TRUE", sheet.displayValue("A4"))
        assertEquals("2.5", sheet.displayValue("A3"))
    }
}
