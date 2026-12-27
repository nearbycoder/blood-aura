package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.E
import kotlin.math.pow

class SpatialMathWorkbenchTest {

    private fun evaluator(mode: AngleMode = AngleMode.RAD): MathExpressionEvaluator =
        MathExpressionEvaluator(mode)

    private fun converter(): SpatialUnitConverter = SpatialUnitConverter()

    private fun eval(expression: String): Double = MathExpressionEvaluator().evaluate(expression)

    private fun errorCode(evaluator: MathExpressionEvaluator, expression: String): MathErrorCode? {
        val result = evaluator.evaluateResult(expression)
        assertFalse("Expected failure for '$expression'", result.isSuccess)
        return result.errorCode
    }

    private fun conversionError(
        converter: SpatialUnitConverter,
        block: () -> Double,
    ): UnitErrorCode {
        val error = assertThrows(UnitConversionException::class.java) { block() }
        return error.code
    }

    // ── Evaluator: precedence & syntax ──────────────────────────────────────

    @Test
    fun additionAndSubtraction_leftAssociative() {
        assertEquals(3.0, eval("10 - 4 - 3"), 0.0)
        assertEquals(9.0, eval("4 + 5 + 0"), 0.0)
    }

    @Test
    fun multiplicationAndDivision_higherPrecedenceAndLeftAssociative() {
        assertEquals(14.0, eval("2 + 3 * 4"), 0.0)
        assertEquals(2.5, eval("20 / 4 / 2"), 0.0)
        assertEquals(25.0, eval("10 / 2 * 5"), 0.0)
    }

    @Test
    fun modulo_operator() {
        assertEquals(2.0, eval("17 % 5"), 0.0)
        assertEquals(1.0, eval("10 % 3"), 0.0)
        assertEquals(0.0, eval("9 % 3"), 0.0)
    }

    @Test
    fun powerOperator_isRightAssociative() {
        assertEquals(512.0, eval("2^3^2"), 0.0)
    }

    @Test
    fun powerOperator_bindsTighterThanUnaryMinus() {
        assertEquals(-4.0, eval("-2^2"), 0.0)
        assertEquals(4.0, eval("(-2)^2"), 0.0)
    }

    @Test
    fun negativeExponent_isSupported() {
        assertEquals(0.125, eval("2^-3"), 0.0)
        assertEquals(0.25, eval("(-2)^-2"), 0.0)
    }

    @Test
    fun unaryPlusAndMinus_chain() {
        assertEquals(5.0, eval("--3 + +2"), 0.0)
        assertEquals(-6.0, eval("-(2 * 3)"), 0.0)
    }

    @Test
    fun implicitMultiplication_withConstant() {
        assertEquals(2.0 * PI, eval("2pi"), 1e-12)
        assertEquals(3.0 * E, eval("3e"), 1e-12)
    }

    @Test
    fun implicitMultiplication_withParentheses() {
        assertEquals(27.0, eval("3(4+5)"), 0.0)
    }

    @Test
    fun implicitMultiplication_betweenGroups() {
        assertEquals(21.0, eval("(1+2)(3+4)"), 0.0)
    }

    @Test
    fun implicitMultiplication_withFunctionCall() {
        assertEquals(2.0, eval("2sin(pi/2)"), 0.0)
    }

    @Test
    fun decimalAndScientificNotation() {
        assertEquals(2.0, eval(".5 + 1.5"), 0.0)
        assertEquals(150.0, eval("1.5e2"), 0.0)
        assertEquals(0.02, eval("2E-2"), 0.0)
    }

    @Test
    fun whitespaceAndUnicodeOperators() {
        assertEquals(20.0, eval("  6 × 7 ÷ 2 − 1 "), 0.0)
        assertEquals(2.0 * PI, eval("2π"), 1e-12)
    }

    // ── Evaluator: constants & variables ────────────────────────────────────

    @Test
    fun builtInConstants_haveExpectedValues() {
        val evaluator = evaluator()
        assertEquals(PI, evaluator.evaluate("pi"), 0.0)
        assertEquals(E, evaluator.evaluate("e"), 0.0)
        assertEquals(2.0 * PI, evaluator.evaluate("tau"), 0.0)
        assertEquals((1.0 + kotlin.math.sqrt(5.0)) / 2.0, evaluator.evaluate("phi"), 1e-12)
        assertEquals(299_792_458.0, evaluator.evaluate("c"), 0.0)
    }

    @Test
    fun constants_areCaseInsensitive() {
        val evaluator = evaluator()
        assertEquals(3.0 * PI, evaluator.evaluate("PI + Tau"), 1e-12)
    }

    @Test
    fun unknownIdentifier_reportsError() {
        assertEquals(MathErrorCode.UNKNOWN_IDENTIFIER, errorCode(evaluator(), "fov"))
    }

    @Test
    fun speedOfLight_usableInExpressions() {
        assertEquals(299.792458, eval("c / 1e6"), 1e-9)
    }

    @Test
    fun let_bindsNamedVariable() {
        val evaluator = evaluator()
        val binding = evaluator.evaluateResult("let fov = 70")
        assertTrue(binding.isSuccess)
        assertEquals(70.0, binding.value!!, 0.0)
        assertEquals("fov", binding.assignmentName)
        assertEquals(35.0, evaluator.evaluate("fov / 2"), 0.0)
        assertEquals(70.0, evaluator.variables["fov"]!!, 0.0)
    }

    @Test
    fun let_canReassignUsingPreviousValue() {
        val evaluator = evaluator()
        evaluator.evaluate("let x = 2")
        val second = evaluator.evaluateResult("let x = x * 3")
        assertEquals(6.0, second.value!!, 0.0)
        assertEquals(6.0, evaluator.evaluate("x"), 0.0)
    }

    @Test
    fun let_rejectsReservedNames() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.INVALID_ASSIGNMENT, errorCode(evaluator, "let pi = 3"))
        assertEquals(MathErrorCode.INVALID_ASSIGNMENT, errorCode(evaluator, "let sin = 2"))
        assertEquals(MathErrorCode.INVALID_ASSIGNMENT, errorCode(evaluator, "let ans = 1"))
        assertEquals(PI, evaluator.evaluate("pi"), 0.0)
    }

    @Test
    fun let_malformedAssignmentsAreSyntaxErrors() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "let = 4"))
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "let x 4"))
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "let x ="))
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "let 4 = 5"))
    }

    @Test
    fun setVariableAndClearVariables() {
        val evaluator = evaluator()
        evaluator.setVariable("FOV", 70.0)
        assertEquals(70.0, evaluator.evaluate("fov"), 0.0)
        assertEquals(mapOf("fov" to 70.0), evaluator.variables)
        evaluator.clearVariables()
        assertTrue(evaluator.variables.isEmpty())
        assertEquals(MathErrorCode.UNKNOWN_IDENTIFIER, errorCode(evaluator, "fov"))
    }

    @Test
    fun setVariable_rejectsInvalidAndReservedNames() {
        val evaluator = evaluator()
        assertEquals(
            MathErrorCode.INVALID_ASSIGNMENT,
            assertThrows(MathEvaluationException::class.java) {
                evaluator.setVariable("pi", 1.0)
            }.code,
        )
        assertEquals(
            MathErrorCode.INVALID_ASSIGNMENT,
            assertThrows(MathEvaluationException::class.java) {
                evaluator.setVariable("bad name", 1.0)
            }.code,
        )
        assertEquals(
            MathErrorCode.INVALID_ASSIGNMENT,
            assertThrows(MathEvaluationException::class.java) {
                evaluator.setVariable("2x", 1.0)
            }.code,
        )
    }

    @Test
    fun externalVariables_areMergedIntoLookup() {
        val evaluator = evaluator()
        assertEquals(42.0, evaluator.evaluate("ans * 2", mapOf("ans" to 21.0)), 0.0)
        assertEquals(10.0, evaluator.evaluate("fov + 1", mapOf("fov" to 9.0)), 0.0)
    }

    @Test
    fun variables_supportImplicitMultiplicationAndCalls() {
        val evaluator = evaluator()
        evaluator.evaluate("let x = 3")
        assertEquals(6.0, evaluator.evaluate("2x"), 0.0)
        evaluator.evaluate("let x = 5")
        assertEquals(15.0, evaluator.evaluate("x(2+1)"), 0.0)
    }

    // ── Evaluator: scientific functions ─────────────────────────────────────

    @Test
    fun trigFunctions_respectRadians() {
        val evaluator = evaluator(AngleMode.RAD)
        assertEquals(1.0, evaluator.evaluate("sin(pi/2)"), 0.0)
        assertEquals(1.0, evaluator.evaluate("cos(0)"), 0.0)
        assertEquals(1.0, evaluator.evaluate("tan(pi/4)"), 1e-9)
        assertEquals(0.0, evaluator.evaluate("sin(pi)"), 0.0)
        assertEquals(0.0, evaluator.evaluate("cos(pi/2)"), 0.0)
    }

    @Test
    fun trigFunctions_respectDegrees() {
        val evaluator = evaluator(AngleMode.DEG)
        assertEquals(0.5, evaluator.evaluate("sin(30)"), 1e-9)
        assertEquals(0.5, evaluator.evaluate("cos(60)"), 1e-9)
        assertEquals(1.0, evaluator.evaluate("tan(45)"), 1e-9)
        assertEquals(0.0, evaluator.evaluate("sin(180)"), 0.0)
    }

    @Test
    fun inverseTrigFunctions_respectAngleMode() {
        val degrees = evaluator(AngleMode.DEG)
        assertEquals(30.0, degrees.evaluate("asin(0.5)"), 1e-9)
        assertEquals(60.0, degrees.evaluate("acos(0.5)"), 1e-9)
        assertEquals(45.0, degrees.evaluate("atan(1)"), 1e-9)

        val radians = evaluator(AngleMode.RAD)
        assertEquals(PI / 2.0, radians.evaluate("asin(1)"), 1e-12)
    }

    @Test
    fun atan2_respectsAngleMode() {
        val radians = evaluator(AngleMode.RAD)
        assertEquals(PI / 4.0, radians.evaluate("atan2(1, 1)"), 1e-12)
        assertEquals(PI, radians.evaluate("atan2(0, -1)"), 1e-12)
        assertEquals(45.0, evaluator(AngleMode.DEG).evaluate("atan2(1, 1)"), 1e-9)
    }

    @Test
    fun degAndRad_convertExplicitlyRegardlessOfMode() {
        val degrees = evaluator(AngleMode.DEG)
        assertEquals(180.0, degrees.evaluate("deg(pi)"), 1e-9)
        assertEquals(PI, degrees.evaluate("rad(180)"), 1e-12)
        val radians = evaluator(AngleMode.RAD)
        assertEquals(180.0, radians.evaluate("deg(pi)"), 1e-9)
        assertEquals(PI, radians.evaluate("rad(180)"), 1e-12)
    }

    @Test
    fun rootsAndAbsoluteValue() {
        val evaluator = evaluator()
        assertEquals(3.0, evaluator.evaluate("sqrt(9)"), 0.0)
        assertEquals(3.0, evaluator.evaluate("cbrt(27)"), 1e-12)
        assertEquals(-2.0, evaluator.evaluate("cbrt(-8)"), 1e-12)
        assertEquals(4.5, evaluator.evaluate("abs(-4.5)"), 0.0)
    }

    @Test
    fun logarithmsAndExponential() {
        val evaluator = evaluator()
        assertEquals(1.0, evaluator.evaluate("ln(e)"), 1e-12)
        assertEquals(3.0, evaluator.evaluate("log10(1000)"), 1e-12)
        assertEquals(10.0, evaluator.evaluate("log2(1024)"), 1e-12)
        assertEquals(1.0, evaluator.evaluate("exp(0)"), 0.0)
        assertEquals(E, evaluator.evaluate("exp(1)"), 1e-12)
    }

    @Test
    fun roundingFunctions_useHalfAwayFromZero() {
        val evaluator = evaluator()
        assertEquals(2.0, evaluator.evaluate("floor(2.9)"), 0.0)
        assertEquals(3.0, evaluator.evaluate("ceil(2.1)"), 0.0)
        assertEquals(3.0, evaluator.evaluate("round(2.5)"), 0.0)
        assertEquals(-3.0, evaluator.evaluate("round(-2.5)"), 0.0)
        assertEquals(2.0, evaluator.evaluate("round(2.4)"), 0.0)
    }

    @Test
    fun minAndMax_areVariadic() {
        val evaluator = evaluator()
        assertEquals(1.0, evaluator.evaluate("min(3, 1, 2)"), 0.0)
        assertEquals(9.0, evaluator.evaluate("max(3, 9, 2)"), 0.0)
        assertEquals(2.0, evaluator.evaluate("min(5, 2)"), 0.0)
    }

    @Test
    fun powFunction_matchesCaret() {
        val evaluator = evaluator()
        assertEquals(1024.0, evaluator.evaluate("pow(2, 10)"), 0.0)
        assertEquals(3.0, evaluator.evaluate("pow(9, 0.5)"), 1e-12)
    }

    @Test
    fun factorialFunctionAndPostfixOperator() {
        val evaluator = evaluator()
        assertEquals(1.0, evaluator.evaluate("fact(0)"), 0.0)
        assertEquals(120.0, evaluator.evaluate("fact(5)"), 0.0)
        assertEquals(3_628_800.0, evaluator.evaluate("fact(10)"), 0.0)
        assertEquals(120.0, evaluator.evaluate("5!"), 0.0)
        assertEquals(8.0, evaluator.evaluate("3! + 2"), 0.0)
    }

    @Test
    fun factorial_hasOverflowGuard() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.OVERFLOW, errorCode(evaluator, "fact(171)"))
        assertEquals(MathErrorCode.OVERFLOW, errorCode(evaluator, "171!"))
        val largest = evaluator.evaluateResult("fact(170)")
        assertTrue(largest.isSuccess)
        val value = requireNotNull(largest.value)
        assertTrue(value.isFinite())
        assertTrue(value > 1e300)
    }

    @Test
    fun factorial_rejectsNegativeAndFractionalValues() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.DOMAIN_ERROR, errorCode(evaluator, "fact(-1)"))
        assertEquals(MathErrorCode.DOMAIN_ERROR, errorCode(evaluator, "fact(2.5)"))
    }

    @Test
    fun functionArityErrors() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.ARITY_ERROR, errorCode(evaluator, "sin()"))
        assertEquals(MathErrorCode.ARITY_ERROR, errorCode(evaluator, "pow(2)"))
        assertEquals(MathErrorCode.ARITY_ERROR, errorCode(evaluator, "min(1)"))
        assertEquals(MathErrorCode.ARITY_ERROR, errorCode(evaluator, "atan2(1, 2, 3)"))
    }

    @Test
    fun unknownFunctionsAndMissingParentheses() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.UNKNOWN_FUNCTION, errorCode(evaluator, "sinn(0)"))
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "sin 0"))
        assertEquals(MathErrorCode.UNKNOWN_FUNCTION, errorCode(evaluator, "x(2)"))
    }

    // ── Evaluator: error reporting ──────────────────────────────────────────

    @Test
    fun domainErrors_areReported() {
        val evaluator = evaluator()
        listOf(
            "sqrt(-1)",
            "ln(0)",
            "log10(-5)",
            "log2(0)",
            "asin(2)",
            "acos(-2)",
        ).forEach { expression ->
            assertEquals(expression, MathErrorCode.DOMAIN_ERROR, errorCode(evaluator, expression))
        }
    }

    @Test
    fun tanAtRightAngle_reportsDomainError() {
        assertEquals(MathErrorCode.DOMAIN_ERROR, errorCode(evaluator(AngleMode.DEG), "tan(90)"))
        assertEquals(MathErrorCode.DOMAIN_ERROR, errorCode(evaluator(AngleMode.RAD), "tan(pi/2)"))
    }

    @Test
    fun divisionAndModuloByZero_areReported() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, errorCode(evaluator, "1/0"))
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, errorCode(evaluator, "0/0"))
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, errorCode(evaluator, "5 % 0"))
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, errorCode(evaluator, "0^-1"))
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, errorCode(evaluator, "pow(0, -1)"))
    }

    @Test
    fun overflowErrors_areReported() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.OVERFLOW, errorCode(evaluator, "1e308 * 10"))
        assertEquals(MathErrorCode.OVERFLOW, errorCode(evaluator, "pow(10, 400)"))
        assertEquals(MathErrorCode.OVERFLOW, errorCode(evaluator, "exp(1000)"))
    }

    @Test
    fun negativeBaseFractionalExponent_isDomainError() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.DOMAIN_ERROR, errorCode(evaluator, "(-2)^0.5"))
        assertEquals(-8.0, evaluator.evaluate("(-2)^3"), 0.0)
    }

    @Test
    fun syntaxErrors_areClassified() {
        val evaluator = evaluator()
        assertEquals(MathErrorCode.EMPTY_EXPRESSION, errorCode(evaluator, ""))
        assertEquals(MathErrorCode.EMPTY_EXPRESSION, errorCode(evaluator, "   "))
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "2+"))
        assertEquals(MathErrorCode.UNBALANCED_PARENTHESES, errorCode(evaluator, "(1+2"))
        assertEquals(MathErrorCode.UNBALANCED_PARENTHESES, errorCode(evaluator, "1+2)"))
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "2 @ 3"))
        assertEquals(MathErrorCode.SYNTAX_ERROR, errorCode(evaluator, "1..2"))
    }

    @Test
    fun expressionLimits_preventRunawayParsing() {
        val evaluator = evaluator()
        val tooLong = "1+".repeat(1100) + "1"
        assertEquals(MathErrorCode.LIMIT_EXCEEDED, errorCode(evaluator, tooLong))
        val tooDeep = "(".repeat(150) + "1" + ")".repeat(150)
        assertEquals(MathErrorCode.LIMIT_EXCEEDED, errorCode(evaluator, tooDeep))
    }

    @Test
    fun evaluateThrowsMathEvaluationExceptionWithCode() {
        val evaluator = evaluator()
        val error = assertThrows(MathEvaluationException::class.java) {
            evaluator.evaluate("10 / 0")
        }
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, error.code)
        assertEquals("Division by zero", error.message)
    }

    @Test
    fun evaluateResultContainsDisplayMetadata() {
        val result = evaluator().evaluateResult("2+2")
        assertTrue(result.isSuccess)
        assertEquals(4.0, result.value!!, 0.0)
        assertEquals("4", result.formattedValue)
        assertEquals("2+2", result.prettyExpression)
        assertNull(result.errorCode)
        assertNull(result.errorMessage)
    }

    // ── Formatting & LaTeX pretty printer ───────────────────────────────────

    @Test
    fun formatNumber_cleansFloatingPointArtifacts() {
        assertEquals("5", MathExpressionEvaluator.formatNumber(5.0))
        assertEquals("0", MathExpressionEvaluator.formatNumber(-0.0))
        assertEquals("0.3", MathExpressionEvaluator.formatNumber(0.1 + 0.2))
        assertEquals("3.14159265359", MathExpressionEvaluator.formatNumber(PI))
        assertEquals("0.333333333333", MathExpressionEvaluator.formatNumber(1.0 / 3.0))
    }

    @Test
    fun formatNumber_usesScientificNotationForExtremes() {
        assertEquals("6.02214076e23", MathExpressionEvaluator.formatNumber(6.02214076e23))
        assertEquals("1e-10", MathExpressionEvaluator.formatNumber(1e-10))
        assertEquals("1.5e12", MathExpressionEvaluator.formatNumber(1.5e12))
        assertEquals("-2.5e-12", MathExpressionEvaluator.formatNumber(-2.5e-12))
    }

    @Test
    fun prettyPrint_fractions() {
        assertEquals("1/2", MathPrettyFormatter.toUnicode("\\frac{1}{2}"))
        assertEquals("(x+1)/2", MathPrettyFormatter.toUnicode("\\frac{x+1}{2}"))
        assertEquals("1/2", MathPrettyFormatter.toUnicode("\\frac(1)(2)"))
    }

    @Test
    fun prettyPrint_squareAndCubeRoots() {
        assertEquals("√x", MathPrettyFormatter.toUnicode("\\sqrt{x}"))
        assertEquals("√(x²+1)", MathPrettyFormatter.toUnicode("\\sqrt{x^2+1}"))
        assertEquals("∛8", MathPrettyFormatter.toUnicode("\\sqrt[3]{8}"))
    }

    @Test
    fun prettyPrint_constantsAndGreekLetters() {
        assertEquals("π", MathPrettyFormatter.toUnicode("\\pi"))
        assertEquals("2τ", MathPrettyFormatter.toUnicode("2\\tau"))
        assertEquals("α + β", MathPrettyFormatter.toUnicode("\\alpha + \\beta"))
        assertEquals("φ", MathPrettyFormatter.toUnicode("\\phi"))
        assertEquals("2π", MathPrettyFormatter.toUnicode("2pi"))
    }

    @Test
    fun prettyPrint_superscriptsAndSubscripts() {
        assertEquals("x²", MathPrettyFormatter.toUnicode("x^2"))
        assertEquals("x¹⁰", MathPrettyFormatter.toUnicode("x^{10}"))
        assertEquals("x⁻¹", MathPrettyFormatter.toUnicode("x^{-1}"))
        assertEquals("2³", MathPrettyFormatter.toUnicode("2**3"))
        assertEquals("x₁", MathPrettyFormatter.toUnicode("x_1"))
    }

    @Test
    fun prettyPrint_comparisonOperators() {
        assertEquals("a ≤ b", MathPrettyFormatter.toUnicode("a <= b"))
        assertEquals("x ≥ 1", MathPrettyFormatter.toUnicode("x >= 1"))
        assertEquals("a ≠ b", MathPrettyFormatter.toUnicode("a != b"))
        assertEquals("1 → 2", MathPrettyFormatter.toUnicode("1 -> 2"))
    }

    @Test
    fun prettyPrint_nestedLatexAndCalls() {
        assertEquals("√x/2", MathPrettyFormatter.toUnicode("\\frac{\\sqrt{x}}{2}"))
        assertEquals("(1/2)", MathPrettyFormatter.toUnicode("\\left(\\frac{1}{2}\\right)"))
        assertEquals("√(16)", MathPrettyFormatter.toUnicode("sqrt(16)"))
        assertEquals("2×3", MathPrettyFormatter.toUnicode("2*3"))
        assertEquals("", MathPrettyFormatter.toUnicode(""))
    }

    @Test
    fun prettyPrint_exposedFromEvaluatorAndCompanion() {
        val evaluator = evaluator()
        assertEquals("1/2", evaluator.prettyPrint("\\frac{1}{2}"))
        assertEquals("x²", MathExpressionEvaluator.formatExpression("x^2"))
        assertEquals("a ≤ b", MathPrettyFormatter.toUnicode("a <= b"))
    }

    // ── Unit converter: length, mass, temperature ───────────────────────────

    @Test
    fun lengthConversions() {
        val converter = converter()
        assertEquals(100.0, converter.convert(1.0, MathUnit.M, MathUnit.CM), 1e-12)
        assertEquals(1000.0, converter.convert(1.0, MathUnit.KM, MathUnit.M), 1e-12)
        assertEquals(2.54, converter.convert(1.0, MathUnit.IN, MathUnit.CM), 1e-12)
        assertEquals(12.0, converter.convert(1.0, MathUnit.FT, MathUnit.IN), 1e-12)
        assertEquals(3.0, converter.convert(1.0, MathUnit.YD, MathUnit.FT), 1e-12)
        assertEquals(1609.344, converter.convert(1.0, MathUnit.MI, MathUnit.M), 1e-9)
        assertEquals(3.280839895013123, converter.convert(1.0, MathUnit.M, MathUnit.FT), 1e-9)
        assertEquals(1.0, converter.convert(1000.0, MathUnit.MM, MathUnit.M), 1e-12)
    }

    @Test
    fun massConversions() {
        val converter = converter()
        assertEquals(1000.0, converter.convert(1.0, MathUnit.KG, MathUnit.G), 1e-12)
        assertEquals(16.0, converter.convert(1.0, MathUnit.LB, MathUnit.OZ), 1e-12)
        assertEquals(2.2046226218487757, converter.convert(1.0, MathUnit.KG, MathUnit.LB), 1e-9)
        assertEquals(28.349523125, converter.convert(1.0, MathUnit.OZ, MathUnit.G), 1e-12)
    }

    @Test
    fun temperatureConversions() {
        val converter = converter()
        assertEquals(32.0, converter.convert(0.0, MathUnit.C, MathUnit.F), 1e-12)
        assertEquals(373.15, converter.convert(100.0, MathUnit.C, MathUnit.K), 1e-12)
        assertEquals(0.0, converter.convert(32.0, MathUnit.F, MathUnit.C), 1e-12)
        assertEquals(100.0, converter.convert(212.0, MathUnit.F, MathUnit.C), 1e-12)
        assertEquals(0.0, converter.convert(273.15, MathUnit.K, MathUnit.C), 1e-12)
        assertEquals(-40.0, converter.convert(-40.0, MathUnit.C, MathUnit.F), 1e-12)
        val back = converter.convert(converter.convert(37.0, MathUnit.C, MathUnit.F), MathUnit.F, MathUnit.C)
        assertEquals(37.0, back, 1e-12)
    }

    @Test
    fun temperatureBelowAbsoluteZero_isRejected() {
        val converter = converter()
        assertEquals(
            UnitErrorCode.OUT_OF_RANGE,
            conversionError(converter) { converter.convert(-300.0, MathUnit.C, MathUnit.K) },
        )
        assertEquals(
            UnitErrorCode.OUT_OF_RANGE,
            conversionError(converter) { converter.convert(-1.0, MathUnit.K, MathUnit.C) },
        )
        assertEquals(
            UnitErrorCode.OUT_OF_RANGE,
            conversionError(converter) { converter.convert(-500.0, MathUnit.F, MathUnit.C) },
        )
    }

    // ── Unit converter: data, angle, symbols ────────────────────────────────

    @Test
    fun dataSizeConversions_useBinaryMultiples() {
        val converter = converter()
        assertEquals(1024.0, converter.convert(1.0, MathUnit.KB, MathUnit.B), 0.0)
        assertEquals(1024.0, converter.convert(1.0, MathUnit.MB, MathUnit.KB), 0.0)
        assertEquals(1024.0, converter.convert(1.0, MathUnit.GB, MathUnit.MB), 0.0)
        assertEquals(1024.0, converter.convert(1.0, MathUnit.TB, MathUnit.GB), 0.0)
        assertEquals(2.0, converter.convert(2048.0, MathUnit.MB, MathUnit.GB), 0.0)
        assertEquals(1536.0, converter.convert(1.5, MathUnit.GB, MathUnit.MB), 1e-9)
    }

    @Test
    fun dataRateConversions() {
        val converter = converter()
        assertEquals(1000.0, converter.convert(1.0, MathUnit.GBPS, MathUnit.MBPS), 1e-9)
        assertEquals(0.5, converter.convert(500.0, MathUnit.MBPS, MathUnit.GBPS), 1e-12)
    }

    @Test
    fun incompatibleDimensions_areRejected() {
        val converter = converter()
        assertEquals(
            UnitErrorCode.INCOMPATIBLE_UNITS,
            conversionError(converter) { converter.convert(1.0, MathUnit.MB, MathUnit.MBPS) },
        )
        assertEquals(
            UnitErrorCode.INCOMPATIBLE_UNITS,
            conversionError(converter) { converter.convert(1.0, MathUnit.B, MathUnit.GBPS) },
        )
        assertEquals(
            UnitErrorCode.INCOMPATIBLE_UNITS,
            conversionError(converter) { converter.convert(1.0, MathUnit.NIT, MathUnit.DECIBEL) },
        )
    }

    @Test
    fun categoryMismatch_isRejected() {
        val converter = converter()
        assertEquals(
            UnitErrorCode.INCOMPATIBLE_CATEGORIES,
            conversionError(converter) { converter.convert(1.0, MathUnit.M, MathUnit.KG) },
        )
    }

    @Test
    fun angleConversions() {
        val converter = converter()
        assertEquals(PI, converter.convert(180.0, MathUnit.DEG, MathUnit.RAD), 1e-12)
        assertEquals(180.0, converter.convert(PI, MathUnit.RAD, MathUnit.DEG), 1e-9)
        assertEquals(PI / 2.0, converter.convert(90.0, MathUnit.DEG, MathUnit.RAD), 1e-12)
        assertEquals(57.29577951308232, converter.convert(1.0, MathUnit.RAD, MathUnit.DEG), 1e-9)
    }

    @Test
    fun symbolParsingAndStringConversion() {
        val converter = converter()
        assertEquals(MathUnit.KM, converter.parseUnit("km"))
        assertEquals(MathUnit.C, converter.parseUnit("°C"))
        assertEquals(MathUnit.C, converter.parseUnit("celsius"))
        assertEquals(MathUnit.MBPS, converter.parseUnit("Mbps"))
        assertEquals(MathUnit.CD_M2, converter.parseUnit("cd/m2"))
        assertEquals(MathUnit.CD_M2, converter.parseUnit("cd/m²"))
        assertEquals(MathUnit.MI, converter.parseUnit("miles"))
        assertEquals(1000.0, converter.convert(1.0, "km", "m"), 1e-12)
        assertNull(converter.parseUnitOrNull("bogus"))
        assertEquals(
            UnitErrorCode.UNKNOWN_UNIT,
            conversionError(converter) { converter.convert(1.0, "bogus", "m") },
        )
    }

    @Test
    fun unitsForCategoryAndDefaults() {
        val converter = converter()
        assertEquals(8, converter.unitsFor(UnitCategory.LENGTH).size)
        assertEquals(4, converter.unitsFor(UnitCategory.MASS).size)
        assertEquals(3, converter.unitsFor(UnitCategory.TEMPERATURE).size)
        assertEquals(7, converter.unitsFor(UnitCategory.DATA).size)
        assertEquals(2, converter.unitsFor(UnitCategory.ANGLE).size)
        assertEquals(4, converter.unitsFor(UnitCategory.OPTICS).size)
        for (category in UnitCategory.entries) {
            val defaults = converter.defaultUnits(category)
            assertEquals(category, defaults.first.category)
            assertEquals(category, defaults.second.category)
        }
    }

    @Test
    fun sameUnitAndNonFiniteValues() {
        val converter = converter()
        assertEquals(5.0, converter.convert(5.0, MathUnit.M, MathUnit.M), 0.0)
        assertEquals(25.0, converter.convert(25.0, MathUnit.C, MathUnit.C), 0.0)
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.convert(Double.NaN, MathUnit.M, MathUnit.FT) },
        )
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.convert(Double.POSITIVE_INFINITY, MathUnit.M, MathUnit.FT) },
        )
    }

    // ── Optics / display conversions ────────────────────────────────────────

    @Test
    fun optics_pixelsPerDegree() {
        val converter = converter()
        assertEquals(20.0, converter.pixelsPerDegree(90.0, 1800.0), 1e-12)
        assertEquals(30.0, converter.pixelsPerDegree(70.0, 2100.0), 1e-12)
        assertEquals(0.05, converter.degreesPerPixel(90.0, 1800.0), 1e-12)
        assertEquals(20.0, converter.fovToPpd(90.0, 1800.0), 1e-12)
    }

    @Test
    fun optics_pixelsPerDegreeRejectsInvalidInputs() {
        val converter = converter()
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.pixelsPerDegree(0.0, 1800.0) },
        )
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.pixelsPerDegree(90.0, -10.0) },
        )
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.pixelsPerDegree(Double.NaN, 1800.0) },
        )
    }

    @Test
    fun optics_frameDuration() {
        val converter = converter()
        assertEquals(1000.0 / 90.0, converter.frameDurationMs(90.0), 1e-9)
        assertEquals(1000.0 / 60.0, converter.frameDurationMs(60.0), 1e-9)
        assertEquals(1000.0 / 120.0, converter.hzToFrameMs(120.0), 1e-9)
        assertEquals(90.0, converter.refreshRateHz(1000.0 / 90.0), 1e-9)
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.frameDurationMs(0.0) },
        )
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.refreshRateHz(-1.0) },
        )
    }

    @Test
    fun optics_nitsAndCandelas() {
        val converter = converter()
        assertEquals(500.0, converter.nitsToCdPerSquareMeter(500.0), 0.0)
        assertEquals(250.0, converter.cdPerSquareMeterToNits(250.0), 0.0)
        assertEquals(100.0, converter.convert(100.0, MathUnit.NIT, MathUnit.CD_M2), 0.0)
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.convert(-5.0, MathUnit.NIT, MathUnit.CD_M2) },
        )
    }

    @Test
    fun decibelLinearConversions() {
        val converter = converter()
        assertEquals(1.0, converter.decibelsToLinear(0.0), 1e-12)
        assertEquals(10.0, converter.decibelsToLinear(10.0), 1e-12)
        assertEquals(100.0, converter.decibelsToLinear(20.0), 1e-9)
        assertEquals(0.1, converter.decibelsToLinear(-10.0), 1e-12)
        assertEquals(1.9952623149688795, converter.decibelsToLinear(3.0), 1e-9)
        assertEquals(20.0, converter.linearToDecibels(100.0), 1e-12)
        assertEquals(0.0, converter.linearToDecibels(1.0), 1e-12)
        assertEquals(3.9810717055349722, converter.dbToLinear(6.0), 1e-9)
        assertEquals(10.0, converter.linearToDb(10.0), 1e-12)
    }

    @Test
    fun decibelInvalidAndRoundTrip() {
        val converter = converter()
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.linearToDecibels(0.0) },
        )
        assertEquals(
            UnitErrorCode.INVALID_INPUT,
            conversionError(converter) { converter.linearToDecibels(-1.0) },
        )
        assertEquals(
            UnitErrorCode.OUT_OF_RANGE,
            conversionError(converter) { converter.decibelsToLinear(5000.0) },
        )
        for (db in listOf(-20.0, 0.0, 6.0, 30.0)) {
            val roundTrip = converter.linearToDecibels(converter.decibelsToLinear(db))
            assertEquals(db, roundTrip, 1e-9)
        }
    }

    // ── Speech formatting ───────────────────────────────────────────────────

    @Test
    fun speechIntegerWords() {
        assertEquals("zero", MathSpeechFormatter.numberToWords(0.0))
        assertEquals("forty-two", MathSpeechFormatter.numberToWords(42.0))
        assertEquals("one hundred twenty-three", MathSpeechFormatter.numberToWords(123.0))
        assertEquals("one thousand", MathSpeechFormatter.numberToWords(1000.0))
        assertEquals("one thousand twenty-four", MathSpeechFormatter.numberToWords(1024.0))
        assertEquals("negative five", MathSpeechFormatter.numberToWords(-5.0))
        assertEquals("one million", MathSpeechFormatter.numberToWords(1_000_000.0))
    }

    @Test
    fun speechDecimalWords() {
        assertEquals("three point one four", MathSpeechFormatter.numberToWords(3.14))
        assertEquals("zero point five", MathSpeechFormatter.numberToWords(0.5))
        assertEquals("negative zero point two five", MathSpeechFormatter.numberToWords(-0.25))
        assertEquals("one", MathSpeechFormatter.numberToWords(1.0))
    }

    @Test
    fun speechScientificWords() {
        assertEquals(
            "one times ten to the power of fifteen",
            MathSpeechFormatter.numberToWords(1e15),
        )
        assertEquals(
            "one point five times ten to the power of negative twelve",
            MathSpeechFormatter.numberToWords(1.5e-12),
        )
        assertEquals(
            "negative two times ten to the power of twelve",
            MathSpeechFormatter.numberToWords(-2e12),
        )
    }

    @Test
    fun speechRoundsLongDecimals() {
        assertEquals("zero point three three three three", MathSpeechFormatter.numberToWords(1.0 / 3.0))
        assertEquals("three point two eight zero eight", MathSpeechFormatter.numberToWords(3.280839895013123))
    }

    @Test
    fun speechResultSentences() {
        assertEquals("The answer is forty-two.", MathSpeechFormatter.spokenResult(42.0))
        assertEquals("The answer is ninety degrees.", MathSpeechFormatter.spokenResult(90.0, "degrees"))
        assertEquals("The answer is one gigabyte.", MathSpeechFormatter.spokenResult(1.0, "gigabyte"))
        assertEquals("seven", MathSpeechFormatter.spokenValue(7.0))
    }

    @Test
    fun speechIsCleanForNeuTts() {
        val spoken = MathSpeechFormatter.spokenResult(1e15)
        assertEquals("The answer is one times ten to the power of fifteen.", spoken)
        assertFalse(spoken.any { it.isDigit() })
        val decimal = MathSpeechFormatter.numberToWords(1234.56789)
        assertFalse(decimal.any { it.isDigit() })
        assertTrue(decimal.contains("point"))
        assertTrue(decimal.contains("thousand"))
    }

    // ── Workbench state & tape ──────────────────────────────────────────────

    @Test
    fun workbench_initialStateIsUsable() {
        val workbench = SpatialMathWorkbench()
        val state = workbench.state.value
        assertEquals("", state.input)
        assertEquals("", state.prettyPreview)
        assertEquals(AngleMode.RAD, state.angleMode)
        assertNull(state.lastAnswer)
        assertTrue(state.tape.isEmpty())
        assertTrue(state.variables.isEmpty())
        assertEquals(UnitCategory.LENGTH, state.converter.category)
        assertEquals(MathUnit.M, state.converter.fromUnit)
        assertEquals(MathUnit.FT, state.converter.toUnit)
        assertNotNull(state.converter.result)
        assertFalse(state.hasError)
    }

    @Test
    fun setInput_updatesPrettyPreviewAndClearsError() {
        val workbench = SpatialMathWorkbench()
        workbench.evaluate("not-a-variable")
        assertTrue(workbench.state.value.hasError)
        workbench.setInput("\\frac{1}{2}")
        val state = workbench.state.value
        assertEquals("\\frac{1}{2}", state.input)
        assertEquals("1/2", state.prettyPreview)
        assertFalse(state.hasError)
        assertNull(state.lastErrorCode)
    }

    @Test
    fun evaluate_recordsTapeEntriesChronologically() {
        var now = 1_000L
        val workbench = SpatialMathWorkbench(clock = { now })
        val first = workbench.evaluate("2+2")
        assertEquals(1L, first.id)
        assertEquals("2+2", first.expression)
        assertEquals(4.0, first.value!!, 0.0)
        assertEquals("4", first.formattedValue)
        assertEquals("The answer is four.", first.spoken)
        assertEquals(1_000L, first.createdAtMillis)
        assertTrue(first.isSuccess)

        now = 2_000L
        val second = workbench.evaluate("3*3")
        assertEquals(2L, second.id)
        assertEquals(2_000L, second.createdAtMillis)
        val state = workbench.state.value
        assertEquals(2, state.tape.size)
        assertEquals(listOf(1L, 2L), state.tape.map { it.id })
        assertEquals(9.0, state.lastAnswer!!, 0.0)
        assertEquals("9", state.lastAnswerFormatted)
        assertEquals("The answer is nine.", state.lastAnswerSpoken)
        assertEquals(second, state.latestTapeEntry)
    }

    @Test
    fun evaluate_withNoArgumentUsesCurrentInput() {
        val workbench = SpatialMathWorkbench()
        workbench.setInput(" 8 / 2 ")
        val entry = workbench.evaluate()
        assertEquals("8 / 2", entry.expression)
        assertEquals(4.0, entry.value!!, 0.0)
        assertEquals("8 / 2", workbench.state.value.input)
    }

    @Test
    fun evaluate_errorPreservesLastAnswerAndRecordsFailure() {
        val workbench = SpatialMathWorkbench()
        workbench.evaluate("10+5")
        val failure = workbench.evaluate("1/0")
        assertFalse(failure.isSuccess)
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, failure.errorCode)
        assertEquals("Division by zero", failure.errorMessage)
        assertEquals(MathSpeechFormatter.ERROR_SPOKEN, failure.spoken)
        val state = workbench.state.value
        assertEquals(15.0, state.lastAnswer!!, 0.0)
        assertEquals(MathErrorCode.DIVISION_BY_ZERO, state.lastErrorCode)
        assertTrue(state.lastError.orEmpty().contains("Division"))
        assertEquals(2, state.tape.size)
    }

    @Test
    fun ans_chainsPreviousAnswer() {
        val workbench = SpatialMathWorkbench()
        assertEquals(MathErrorCode.UNKNOWN_IDENTIFIER, workbench.evaluate("ans").errorCode)
        assertEquals(42.0, workbench.evaluate("6*7").value!!, 0.0)
        assertEquals(50.0, workbench.evaluate("ans + 8").value!!, 0.0)
        assertEquals(100.0, workbench.evaluate("ans * 2").value!!, 0.0)
        assertEquals(100.0, workbench.state.value.lastAnswer!!, 0.0)
    }

    @Test
    fun reuseEntry_loadsExpressionBackIntoInput() {
        val workbench = SpatialMathWorkbench()
        workbench.evaluate("2+2")
        workbench.evaluate("\\frac{1}{2}")
        assertEquals("2+2", workbench.reuseEntry(1L))
        assertEquals("2+2", workbench.state.value.input)
        assertEquals("2+2", workbench.state.value.prettyPreview)
        assertEquals("\\frac{1}{2}", workbench.reuseEntry(2L))
        assertEquals("1/2", workbench.state.value.prettyPreview)
        assertNull(workbench.reuseEntry(999L))
    }

    @Test
    fun appendTokenBackspaceAndClearInput() {
        val workbench = SpatialMathWorkbench()
        workbench.evaluate("bad") // populate an error
        workbench.setInput("2")
        workbench.appendToken("pi")
        assertEquals("2pi", workbench.state.value.input)
        assertEquals("2π", workbench.state.value.prettyPreview)
        assertFalse(workbench.state.value.hasError)
        workbench.backspace()
        assertEquals("2p", workbench.state.value.input)
        workbench.clearInput()
        assertEquals("", workbench.state.value.input)
        assertEquals("", workbench.state.value.prettyPreview)
        workbench.backspace()
        assertEquals("", workbench.state.value.input)
    }

    @Test
    fun angleModeToggle_affectsTrigEvaluation() {
        val workbench = SpatialMathWorkbench()
        val radEntry = workbench.evaluate("sin(90)")
        assertEquals(0.8939966636005579, radEntry.value!!, 1e-9)
        assertEquals(AngleMode.DEG, workbench.toggleAngleMode())
        assertEquals(AngleMode.DEG, workbench.state.value.angleMode)
        val degEntry = workbench.evaluate("sin(90)")
        assertEquals(1.0, degEntry.value!!, 0.0)
        assertEquals(AngleMode.RAD, radEntry.angleMode)
        assertEquals(AngleMode.DEG, degEntry.angleMode)
        workbench.setAngleMode(AngleMode.RAD)
        assertEquals(AngleMode.RAD, workbench.state.value.angleMode)
        assertEquals(0.0, workbench.evaluate("sin(0)").value!!, 0.0)
    }

    @Test
    fun letVariablesPersistThroughWorkbench() {
        val workbench = SpatialMathWorkbench()
        val binding = workbench.evaluate("let fov = 70")
        assertEquals("fov", binding.assignmentName)
        assertEquals(70.0, binding.value!!, 0.0)
        assertEquals(70.0, workbench.state.value.variables["fov"]!!, 0.0)
        assertEquals(35.0, workbench.evaluate("fov / 2").value!!, 0.0)
        assertEquals(90.0, workbench.evaluate("let fov = 90").value!!, 0.0)
        assertEquals(90.0, workbench.state.value.variables["fov"]!!, 0.0)
        workbench.clearVariables()
        assertTrue(workbench.state.value.variables.isEmpty())
        assertEquals(MathErrorCode.UNKNOWN_IDENTIFIER, workbench.evaluate("fov").errorCode)
    }

    @Test
    fun clearTapeKeepsAnswerWhileResetClearsEverything() {
        val workbench = SpatialMathWorkbench(initialAngleMode = AngleMode.DEG)
        workbench.evaluate("let x = 5")
        workbench.evaluate("5+5")
        workbench.clearTape()
        assertTrue(workbench.state.value.tape.isEmpty())
        assertEquals(10.0, workbench.state.value.lastAnswer!!, 0.0)
        assertEquals(11.0, workbench.evaluate("ans+1").value!!, 0.0)

        workbench.reset()
        val state = workbench.state.value
        assertTrue(state.tape.isEmpty())
        assertNull(state.lastAnswer)
        assertEquals("", state.input)
        assertTrue(state.variables.isEmpty())
        assertEquals(AngleMode.DEG, state.angleMode)
        assertNotNull(state.converter.result)
        assertEquals(MathErrorCode.UNKNOWN_IDENTIFIER, workbench.evaluate("ans").errorCode)
    }

    @Test
    fun workbenchState_exposesLatestSpokenResult() {
        val workbench = SpatialMathWorkbench()
        val entry = workbench.evaluate("6*7")
        assertEquals("The answer is forty-two.", workbench.state.value.lastAnswerSpoken)
        assertEquals("The answer is forty-two.", entry.spoken)
        assertEquals("42", entry.formattedValue)
        assertEquals("42", workbench.state.value.lastAnswerFormatted)
    }

    @Test
    fun tape_trimsToMaximumEntries() {
        val workbench = SpatialMathWorkbench()
        repeat(SpatialMathWorkbench.MAX_TAPE_ENTRIES + 5) {
            workbench.evaluate("1+1")
        }
        val tape = workbench.state.value.tape
        assertEquals(SpatialMathWorkbench.MAX_TAPE_ENTRIES, tape.size)
        assertEquals(6L, tape.first().id)
        assertEquals(205L, tape.last().id)
    }

    // ── Workbench converter integration ─────────────────────────────────────

    @Test
    fun converterCategorySwitch_updatesDefaultsAndSpokenResult() {
        val workbench = SpatialMathWorkbench()
        val mass = workbench.setConverterCategory(UnitCategory.MASS)
        assertEquals(UnitCategory.MASS, mass.category)
        assertEquals(MathUnit.KG, mass.fromUnit)
        assertEquals(MathUnit.LB, mass.toUnit)
        assertEquals(2.2046226218487757, mass.result!!, 1e-9)
        assertEquals("2.20462262185", mass.formattedResult)
        assertEquals("The answer is two point two zero four six pounds.", mass.spokenResult)

        val data = workbench.setConverterCategory(UnitCategory.DATA)
        assertEquals(MathUnit.MB, data.fromUnit)
        assertEquals(MathUnit.GB, data.toUnit)
        assertEquals(1.0 / 1024.0, data.result!!, 1e-15)

        val converted = workbench.setConverterValue("1024")
        assertEquals(1.0, converted.result!!, 0.0)
        assertEquals("1", converted.formattedResult)
        assertEquals("1 GB", converted.formattedWithUnit)
        assertEquals("The answer is one gigabyte.", converted.spokenResult)
    }

    @Test
    fun converterUnitsSwapAndExpressionValue() {
        val workbench = SpatialMathWorkbench()
        val initial = workbench.setConverterUnits(MathUnit.M, MathUnit.CM)
        assertEquals(100.0, initial.result!!, 1e-12)

        val swapped = workbench.swapConverterUnits()
        assertEquals(MathUnit.CM, swapped.fromUnit)
        assertEquals(MathUnit.M, swapped.toUnit)
        assertEquals(0.01, swapped.result!!, 1e-15)

        val expression = workbench.setConverterValue("2 * 3")
        assertEquals(0.06, expression.result!!, 1e-15)
        assertEquals("0.06", expression.formattedResult)
    }

    @Test
    fun converterInvalidInputAndUnitsProduceErrors() {
        val workbench = SpatialMathWorkbench()
        val badValue = workbench.setConverterValue("oops")
        assertNotNull(badValue.error)
        assertNull(badValue.result)
        assertFalse(badValue.isSuccess)

        val divideByZero = workbench.setConverterValue("1/0")
        assertNotNull(divideByZero.error)
        assertNull(divideByZero.result)

        val blank = workbench.setConverterValue("")
        assertNull(blank.error)
        assertNull(blank.result)

        val incompatible = workbench.setConverterUnits(MathUnit.M, MathUnit.KG)
        assertNotNull(incompatible.error)
        assertNull(incompatible.result)

        workbench.setConverterCategory(UnitCategory.LENGTH)
        workbench.setConverterUnits(MathUnit.M, MathUnit.KM)
        val recovered = workbench.setConverterValue("1500")
        assertEquals(1.5, recovered.result!!, 1e-12)
        assertNull(recovered.error)
        assertEquals(UnitCategory.LENGTH, recovered.category)
    }

    @Test
    fun converterTemperatureThroughWorkbench() {
        val workbench = SpatialMathWorkbench()
        workbench.setConverterCategory(UnitCategory.TEMPERATURE)
        val converted = workbench.setConverterValue("100")
        assertEquals(212.0, converted.result!!, 1e-12)
        assertEquals("212", converted.formattedResult)
        assertEquals("The answer is two hundred twelve degrees Fahrenheit.", converted.spokenResult)

        val freezing = workbench.setConverterValue("0")
        assertEquals(32.0, freezing.result!!, 1e-12)
    }

    @Test
    fun workbench_opticsDelegates() {
        val workbench = SpatialMathWorkbench()
        assertEquals(20.0, workbench.pixelsPerDegree(90.0, 1800.0), 1e-12)
        assertEquals(1000.0 / 90.0, workbench.frameDurationMs(90.0), 1e-9)
        assertEquals(500.0, workbench.nitsToCdPerSquareMeter(500.0), 0.0)
        assertEquals(250.0, workbench.cdPerSquareMeterToNits(250.0), 0.0)
        assertEquals(10.0, workbench.decibelsToLinear(10.0), 1e-12)
        assertEquals(20.0, workbench.linearToDecibels(100.0), 1e-12)
        assertEquals(10.0.pow(2.0), workbench.decibelsToLinear(20.0), 1e-9)
    }
}
