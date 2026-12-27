package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.E
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// ── Shared limits & constants ────────────────────────────────────────────────

private const val SPEED_OF_LIGHT_MPS = 299_792_458.0
private const val FACTORIAL_LIMIT = 170.0
private const val EXPRESSION_CHAR_LIMIT = 2048
private const val NESTING_LIMIT = 128
private const val TRIG_ZERO_EPSILON = 1e-12
private const val TAN_DOMAIN_EPSILON = 1e-12

// ── Calculator models ────────────────────────────────────────────────────────

/** Angular interpretation for trigonometric functions and inverse functions. */
enum class AngleMode(val label: String) {
    RAD("rad"),
    DEG("deg"),
}

/** Stable failure buckets for [MathExpressionEvaluator]. */
enum class MathErrorCode {
    EMPTY_EXPRESSION,
    SYNTAX_ERROR,
    UNBALANCED_PARENTHESES,
    UNKNOWN_IDENTIFIER,
    UNKNOWN_FUNCTION,
    ARITY_ERROR,
    INVALID_ASSIGNMENT,
    DIVISION_BY_ZERO,
    DOMAIN_ERROR,
    OVERFLOW,
    LIMIT_EXCEEDED,
}

/** Thrown by [MathExpressionEvaluator.evaluate] for malformed or undefined math. */
class MathEvaluationException(
    val code: MathErrorCode,
    message: String,
    val position: Int = -1,
) : IllegalArgumentException(message)

/**
 * Outcome of evaluating one expression. [formattedValue] and [prettyExpression]
 * are render-ready for the floating spatial calculator card.
 */
data class MathEvaluationResult(
    val expression: String,
    val value: Double? = null,
    val errorCode: MathErrorCode? = null,
    val errorMessage: String? = null,
    val assignmentName: String? = null,
) {
    val isSuccess: Boolean get() = value != null && errorCode == null

    val formattedValue: String
        get() = value?.let { MathExpressionEvaluator.formatNumber(it) }.orEmpty()

    val prettyExpression: String
        get() = MathPrettyFormatter.toUnicode(expression)
}

/**
 * Recursive-descent scientific expression evaluator.
 *
 * Supports full arithmetic precedence (`+`, `-`, `*`, `/`, `%`, right-associative
 * `^`), unary `+`/`-`, implicit multiplication (`2pi`, `3(4+5)`, `(1+2)(3+4)`),
 * built-in constants (`pi`, `e`, `tau`, `phi`, `c`), named variables via
 * `let fov = 70`, and scientific functions. `sin`/`cos`/`tan` consume angles in
 * the active [angleMode] and `asin`/`acos`/`atan`/`atan2` return angles in it.
 * `deg(x)` always converts radians to degrees and `rad(x)` always converts
 * degrees to radians, independent of [angleMode].
 */
class MathExpressionEvaluator(initialAngleMode: AngleMode = AngleMode.RAD) {
    private val lock = Any()
    private val boundVariables = linkedMapOf<String, Double>()

    @Volatile
    var angleMode: AngleMode = initialAngleMode

    /** Immutable snapshot of variables created with `let` or [setVariable]. */
    val variables: Map<String, Double>
        get() = synchronized(lock) { boundVariables.toMap() }

    /** Binds a user variable outside of an expression. */
    fun setVariable(name: String, value: Double) {
        val normalized = name.trim().lowercase(Locale.US)
        validateAssignableName(normalized, -1)
        if (value.isNaN() || value.isInfinite()) {
            throw MathEvaluationException(MathErrorCode.OVERFLOW, "Variable value must be finite")
        }
        synchronized(lock) { boundVariables[normalized] = value }
    }

    /** Forgets every variable created with `let` or [setVariable]. */
    fun clearVariables() {
        synchronized(lock) { boundVariables.clear() }
    }

    /**
     * Evaluates [expression], throwing [MathEvaluationException] on any error.
     * [variables] are supplied on top of bound variables (for example `ans`).
     */
    fun evaluate(
        expression: String,
        variables: Map<String, Double> = emptyMap(),
        angleMode: AngleMode? = null,
    ): Double = evaluateInternal(expression, variables, angleMode ?: this.angleMode).value

    /** Safe companion to [evaluate] that converts errors into a result value. */
    fun evaluateResult(
        expression: String,
        variables: Map<String, Double> = emptyMap(),
        angleMode: AngleMode? = null,
    ): MathEvaluationResult {
        return try {
            val outcome = evaluateInternal(expression, variables, angleMode ?: this.angleMode)
            MathEvaluationResult(
                expression = expression,
                value = outcome.value,
                assignmentName = outcome.assignmentName,
            )
        } catch (error: MathEvaluationException) {
            MathEvaluationResult(
                expression = expression,
                errorCode = error.code,
                errorMessage = error.message,
            )
        }
    }

    /** LaTeX/ASCII expression → crisp Unicode display text. */
    fun prettyPrint(expression: String): String = MathPrettyFormatter.toUnicode(expression)

    private fun evaluateInternal(
        expression: String,
        variables: Map<String, Double>,
        mode: AngleMode,
    ): InternalMathOutcome {
        if (expression.length > EXPRESSION_CHAR_LIMIT) {
            throw MathEvaluationException(
                MathErrorCode.LIMIT_EXCEEDED,
                "Expression is too long (max $EXPRESSION_CHAR_LIMIT characters)",
            )
        }
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) {
            throw MathEvaluationException(MathErrorCode.EMPTY_EXPRESSION, "Expression is empty")
        }
        synchronized(lock) {
            val lookup = HashMap<String, Double>(
                builtInConstants.size + boundVariables.size + variables.size + 2,
            )
            lookup.putAll(builtInConstants)
            for ((key, value) in boundVariables) {
                lookup[key] = value
            }
            for ((key, value) in variables) {
                val normalized = key.trim().lowercase(Locale.US)
                if (normalized.isNotEmpty()) lookup[normalized] = value
            }
            val tokens = MathTokenizer(trimmed).tokenize()
            val parser = MathParser(tokens, lookup, mode)
            return when (val statement = parser.parseStatement()) {
                is ParsedMathStatement.Value -> {
                    val value = checkedFinite(statement.value, -1, "Result is out of range")
                    InternalMathOutcome(value, null)
                }
                is ParsedMathStatement.Assignment -> {
                    val value = checkedFinite(statement.value, -1, "Result is out of range")
                    boundVariables[statement.name] = value
                    InternalMathOutcome(value, statement.name)
                }
            }
        }
    }

    companion object {
        const val SPEED_OF_LIGHT: Double = SPEED_OF_LIGHT_MPS
        const val MAX_FACTORIAL_ARGUMENT: Double = FACTORIAL_LIMIT
        const val MAX_EXPRESSION_LENGTH: Int = EXPRESSION_CHAR_LIMIT
        const val MAX_NESTING_DEPTH: Int = NESTING_LIMIT

        /** Built-in constants exposed for palette chips and documentation. */
        val builtInConstants: Map<String, Double> = mapOf(
            "pi" to PI,
            "e" to E,
            "tau" to 2.0 * PI,
            "phi" to (1.0 + sqrt(5.0)) / 2.0,
            "c" to SPEED_OF_LIGHT,
        )

        /** Names accepted as function calls. */
        val supportedFunctions: Set<String>
            get() = FUNCTION_ARITIES.keys

        /** Formats a finite number with up to 12 significant digits. */
        fun formatNumber(value: Double): String {
            if (value.isNaN()) return "NaN"
            if (value.isInfinite()) return if (value > 0.0) "∞" else "-∞"
            if (value == 0.0) return "0"
            val magnitude = abs(value)
            if (magnitude >= 1e12 || magnitude < 1e-9) return formatScientific(value)
            val rounded = BigDecimal.valueOf(value).round(MathContext(12)).stripTrailingZeros()
            return if (rounded.scale() <= 0) {
                rounded.toBigInteger().toString()
            } else {
                rounded.toPlainString()
            }
        }

        /** Static alias for [MathPrettyFormatter.toUnicode]. */
        fun formatExpression(expression: String): String = MathPrettyFormatter.toUnicode(expression)

        private fun formatScientific(value: Double): String {
            val formatted = String.format(Locale.US, "%.11E", value)
            val exponentIndex = formatted.indexOf('E')
            if (exponentIndex < 0) return formatted
            val mantissa = formatted.substring(0, exponentIndex).trimEnd('0').trimEnd('.')
            val exponent = formatted.substring(exponentIndex + 1).toIntOrNull() ?: 0
            return "${mantissa}e$exponent"
        }
    }
}

// ── Tokenizer, parser & evaluator internals ──────────────────────────────────

private data class InternalMathOutcome(
    val value: Double,
    val assignmentName: String?,
)

private sealed interface ParsedMathStatement {
    data class Value(val value: Double) : ParsedMathStatement
    data class Assignment(val name: String, val value: Double) : ParsedMathStatement
}

private data class FunctionArity(val min: Int, val max: Int)

private val FUNCTION_ARITIES: Map<String, FunctionArity> = mapOf(
    "sin" to FunctionArity(1, 1),
    "cos" to FunctionArity(1, 1),
    "tan" to FunctionArity(1, 1),
    "asin" to FunctionArity(1, 1),
    "acos" to FunctionArity(1, 1),
    "atan" to FunctionArity(1, 1),
    "atan2" to FunctionArity(2, 2),
    "sqrt" to FunctionArity(1, 1),
    "cbrt" to FunctionArity(1, 1),
    "abs" to FunctionArity(1, 1),
    "ln" to FunctionArity(1, 1),
    "log10" to FunctionArity(1, 1),
    "log2" to FunctionArity(1, 1),
    "exp" to FunctionArity(1, 1),
    "floor" to FunctionArity(1, 1),
    "ceil" to FunctionArity(1, 1),
    "round" to FunctionArity(1, 1),
    "min" to FunctionArity(2, Int.MAX_VALUE),
    "max" to FunctionArity(2, Int.MAX_VALUE),
    "deg" to FunctionArity(1, 1),
    "rad" to FunctionArity(1, 1),
    "pow" to FunctionArity(2, 2),
    "fact" to FunctionArity(1, 1),
)

private fun checkedFinite(value: Double, position: Int, overflowMessage: String): Double {
    if (value.isNaN()) {
        throw MathEvaluationException(MathErrorCode.DOMAIN_ERROR, "Result is not a real number", position)
    }
    if (value.isInfinite()) {
        throw MathEvaluationException(MathErrorCode.OVERFLOW, overflowMessage, position)
    }
    return value
}

private fun validateAssignableName(name: String, position: Int) {
    if (!isValidIdentifier(name)) {
        throw MathEvaluationException(
            MathErrorCode.INVALID_ASSIGNMENT,
            "Invalid variable name '$name'",
            position,
        )
    }
    val reserved = name == "let" ||
        name == "ans" ||
        name in MathExpressionEvaluator.builtInConstants ||
        FUNCTION_ARITIES.containsKey(name)
    if (reserved) {
        throw MathEvaluationException(
            MathErrorCode.INVALID_ASSIGNMENT,
            "'$name' is reserved and cannot be assigned",
            position,
        )
    }
}

private fun isValidIdentifier(name: String): Boolean {
    if (name.isEmpty()) return false
    val first = name[0]
    if (!(first.isLetter() || first == '_')) return false
    for (index in 1 until name.length) {
        val character = name[index]
        if (!(character.isLetterOrDigit() || character == '_')) return false
    }
    return true
}

private fun factorial(argument: Double, position: Int): Double {
    if (!argument.isFinite()) {
        throw MathEvaluationException(MathErrorCode.OVERFLOW, "Factorial argument is out of range", position)
    }
    if (argument < 0.0 || argument != floor(argument)) {
        throw MathEvaluationException(
            MathErrorCode.DOMAIN_ERROR,
            "Factorial requires a non-negative integer",
            position,
        )
    }
    if (argument > FACTORIAL_LIMIT) {
        throw MathEvaluationException(MathErrorCode.OVERFLOW, "Factorial result is out of range", position)
    }
    var result = 1.0
    var factor = 2
    val limit = argument.toInt()
    while (factor <= limit) {
        result *= factor
        factor++
    }
    if (!result.isFinite()) {
        throw MathEvaluationException(MathErrorCode.OVERFLOW, "Factorial result is out of range", position)
    }
    return result
}

private fun roundHalfAwayFromZero(value: Double): Double =
    if (value >= 0.0) floor(value + 0.5) else ceil(value - 0.5)

private enum class MathTokenType {
    NUMBER,
    IDENTIFIER,
    PLUS,
    MINUS,
    STAR,
    SLASH,
    PERCENT,
    CARET,
    LPAREN,
    RPAREN,
    COMMA,
    EQUALS,
    BANG,
    EOF,
}

private data class MathToken(
    val type: MathTokenType,
    val text: String,
    val position: Int,
    val numberValue: Double = 0.0,
)

private class MathTokenizer(private val source: String) {
    private var index = 0
    private val tokens = mutableListOf<MathToken>()

    fun tokenize(): List<MathToken> {
        while (index < source.length) {
            val character = source[index]
            when {
                character.isWhitespace() -> index++
                character.isDigit() ||
                    (character == '.' && index + 1 < source.length && source[index + 1].isDigit()) -> {
                    tokens.add(readNumber())
                }
                character == 'π' -> {
                    tokens.add(MathToken(MathTokenType.IDENTIFIER, "pi", index))
                    index++
                }
                character == 'τ' -> {
                    tokens.add(MathToken(MathTokenType.IDENTIFIER, "tau", index))
                    index++
                }
                character == 'φ' -> {
                    tokens.add(MathToken(MathTokenType.IDENTIFIER, "phi", index))
                    index++
                }
                character.isLetter() || character == '_' -> tokens.add(readIdentifier())
                character == '×' || character == '·' -> {
                    tokens.add(MathToken(MathTokenType.STAR, character.toString(), index))
                    index++
                }
                character == '÷' -> {
                    tokens.add(MathToken(MathTokenType.SLASH, character.toString(), index))
                    index++
                }
                character == '−' -> {
                    tokens.add(MathToken(MathTokenType.MINUS, character.toString(), index))
                    index++
                }
                character == '*' -> {
                    if (index + 1 < source.length && source[index + 1] == '*') {
                        tokens.add(MathToken(MathTokenType.CARET, "**", index))
                        index += 2
                    } else {
                        tokens.add(MathToken(MathTokenType.STAR, "*", index))
                        index++
                    }
                }
                else -> {
                    val tokenType = when (character) {
                        '+' -> MathTokenType.PLUS
                        '-' -> MathTokenType.MINUS
                        '/' -> MathTokenType.SLASH
                        '%' -> MathTokenType.PERCENT
                        '^' -> MathTokenType.CARET
                        '(' -> MathTokenType.LPAREN
                        ')' -> MathTokenType.RPAREN
                        ',' -> MathTokenType.COMMA
                        '=' -> MathTokenType.EQUALS
                        '!' -> MathTokenType.BANG
                        else -> null
                    } ?: throw MathEvaluationException(
                        MathErrorCode.SYNTAX_ERROR,
                        "Unexpected character '$character'",
                        index,
                    )
                    tokens.add(MathToken(tokenType, character.toString(), index))
                    index++
                }
            }
        }
        tokens.add(MathToken(MathTokenType.EOF, "", source.length))
        return tokens
    }

    private fun readNumber(): MathToken {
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
        if (!sawDigit) {
            throw MathEvaluationException(MathErrorCode.SYNTAX_ERROR, "Invalid number", start)
        }
        if (index < source.length && source[index] == '.') {
            throw MathEvaluationException(MathErrorCode.SYNTAX_ERROR, "Invalid number", start)
        }
        if (index < source.length && (source[index] == 'e' || source[index] == 'E')) {
            var cursor = index + 1
            if (cursor < source.length && (source[cursor] == '+' || source[cursor] == '-')) {
                cursor++
            }
            if (cursor < source.length && source[cursor].isDigit()) {
                index = cursor
                while (index < source.length && source[index].isDigit()) index++
            }
        }
        val text = source.substring(start, index)
        val value = text.toDoubleOrNull()
            ?: throw MathEvaluationException(MathErrorCode.SYNTAX_ERROR, "Invalid number '$text'", start)
        return MathToken(MathTokenType.NUMBER, text, start, value)
    }

    private fun readIdentifier(): MathToken {
        val start = index
        index++
        while (index < source.length &&
            (source[index].isLetterOrDigit() || source[index] == '_')
        ) {
            index++
        }
        return MathToken(MathTokenType.IDENTIFIER, source.substring(start, index), start)
    }
}

private class MathParser(
    private val tokens: List<MathToken>,
    private val variables: Map<String, Double>,
    private val angleMode: AngleMode,
) {
    private var index = 0
    private var nesting = 0

    fun parseStatement(): ParsedMathStatement {
        if (peek().type == MathTokenType.IDENTIFIER && peek().text.equals("let", ignoreCase = true)) {
            advance()
            val nameToken = peek()
            if (nameToken.type != MathTokenType.IDENTIFIER) {
                throw MathEvaluationException(
                    MathErrorCode.SYNTAX_ERROR,
                    "Expected a variable name after 'let'",
                    nameToken.position,
                )
            }
            advance()
            val name = nameToken.text.lowercase(Locale.US)
            validateAssignableName(name, nameToken.position)
            if (peek().type != MathTokenType.EQUALS) {
                throw MathEvaluationException(
                    MathErrorCode.SYNTAX_ERROR,
                    "Expected '=' after 'let $name'",
                    peek().position,
                )
            }
            advance()
            if (peek().type == MathTokenType.EOF) {
                throw MathEvaluationException(
                    MathErrorCode.SYNTAX_ERROR,
                    "Expected an expression after '='",
                    peek().position,
                )
            }
            val value = parseAdditive()
            requireEnd()
            return ParsedMathStatement.Assignment(name, value)
        }
        if (peek().type == MathTokenType.EOF) {
            throw MathEvaluationException(MathErrorCode.EMPTY_EXPRESSION, "Expression is empty")
        }
        val value = parseAdditive()
        requireEnd()
        return ParsedMathStatement.Value(value)
    }

    private fun parseAdditive(): Double {
        var left = parseMultiplicative()
        while (true) {
            val token = peek()
            when (token.type) {
                MathTokenType.PLUS -> {
                    advance()
                    val right = parseMultiplicative()
                    left = checkedFinite(left + right, token.position, "Result is out of range")
                }
                MathTokenType.MINUS -> {
                    advance()
                    val right = parseMultiplicative()
                    left = checkedFinite(left - right, token.position, "Result is out of range")
                }
                else -> return left
            }
        }
    }

    private fun parseMultiplicative(): Double {
        var left = parseUnary()
        while (true) {
            val token = peek()
            when (token.type) {
                MathTokenType.STAR -> {
                    advance()
                    val right = parseUnary()
                    left = checkedFinite(left * right, token.position, "Result is out of range")
                }
                MathTokenType.SLASH -> {
                    advance()
                    val right = parseUnary()
                    if (right == 0.0) {
                        throw MathEvaluationException(
                            MathErrorCode.DIVISION_BY_ZERO,
                            "Division by zero",
                            token.position,
                        )
                    }
                    left = checkedFinite(left / right, token.position, "Result is out of range")
                }
                MathTokenType.PERCENT -> {
                    advance()
                    val right = parseUnary()
                    if (right == 0.0) {
                        throw MathEvaluationException(
                            MathErrorCode.DIVISION_BY_ZERO,
                            "Modulo by zero",
                            token.position,
                        )
                    }
                    left = checkedFinite(left % right, token.position, "Result is out of range")
                }
                MathTokenType.NUMBER, MathTokenType.IDENTIFIER, MathTokenType.LPAREN -> {
                    val right = parseUnary()
                    left = checkedFinite(left * right, token.position, "Result is out of range")
                }
                else -> return left
            }
        }
    }

    private fun parseUnary(): Double {
        return when (peek().type) {
            MathTokenType.MINUS -> {
                val token = advance()
                val depth = enterNesting(token.position)
                try {
                    -parseUnary()
                } finally {
                    nesting = depth - 1
                }
            }
            MathTokenType.PLUS -> {
                val token = advance()
                val depth = enterNesting(token.position)
                try {
                    parseUnary()
                } finally {
                    nesting = depth - 1
                }
            }
            else -> parsePower()
        }
    }

    private fun parsePower(): Double {
        val base = parsePostfix()
        if (peek().type == MathTokenType.CARET) {
            val operator = advance()
            val depth = enterNesting(operator.position)
            val exponent = try {
                parseUnary()
            } finally {
                nesting = depth - 1
            }
            if (base == 0.0 && exponent < 0.0) {
                throw MathEvaluationException(
                    MathErrorCode.DIVISION_BY_ZERO,
                    "Zero cannot be raised to a negative power",
                    operator.position,
                )
            }
            val result = base.pow(exponent)
            if (result.isNaN()) {
                throw MathEvaluationException(
                    MathErrorCode.DOMAIN_ERROR,
                    "Power result is not a real number",
                    operator.position,
                )
            }
            if (result.isInfinite()) {
                throw MathEvaluationException(
                    MathErrorCode.OVERFLOW,
                    "Power result is out of range",
                    operator.position,
                )
            }
            return result
        }
        return base
    }

    private fun parsePostfix(): Double {
        var value = parsePrimary()
        while (peek().type == MathTokenType.BANG) {
            val token = advance()
            value = factorial(value, token.position)
        }
        return value
    }

    private fun parsePrimary(): Double {
        val token = peek()
        return when (token.type) {
            MathTokenType.NUMBER -> {
                advance()
                if (!token.numberValue.isFinite()) {
                    throw MathEvaluationException(
                        MathErrorCode.OVERFLOW,
                        "Numeric literal is out of range",
                        token.position,
                    )
                }
                token.numberValue
            }
            MathTokenType.IDENTIFIER -> parseIdentifier(token)
            MathTokenType.LPAREN -> {
                advance()
                enterNesting(token.position)
                val value = parseAdditive()
                val closing = peek()
                if (closing.type != MathTokenType.RPAREN) {
                    if (closing.type == MathTokenType.EOF) {
                        throw MathEvaluationException(
                            MathErrorCode.UNBALANCED_PARENTHESES,
                            "Missing closing ')'",
                            token.position,
                        )
                    }
                    throw MathEvaluationException(
                        MathErrorCode.SYNTAX_ERROR,
                        "Expected ')' but found '${closing.text}'",
                        closing.position,
                    )
                }
                advance()
                nesting--
                value
            }
            MathTokenType.RPAREN -> throw MathEvaluationException(
                MathErrorCode.SYNTAX_ERROR,
                "Unexpected ')'",
                token.position,
            )
            MathTokenType.COMMA -> throw MathEvaluationException(
                MathErrorCode.SYNTAX_ERROR,
                "Unexpected ','",
                token.position,
            )
            MathTokenType.EOF -> throw MathEvaluationException(
                MathErrorCode.SYNTAX_ERROR,
                "Unexpected end of expression",
                token.position,
            )
            else -> throw MathEvaluationException(
                MathErrorCode.SYNTAX_ERROR,
                "Unexpected token '${token.text}'",
                token.position,
            )
        }
    }

    private fun parseIdentifier(token: MathToken): Double {
        val name = token.text.lowercase(Locale.US)
        advance()
        val arity = FUNCTION_ARITIES[name]
        if (arity != null) {
            if (peek().type != MathTokenType.LPAREN) {
                throw MathEvaluationException(
                    MathErrorCode.SYNTAX_ERROR,
                    "Function '$name' requires parentheses",
                    token.position,
                )
            }
            return parseFunctionCall(name, arity, token.position)
        }
        if (peek().type == MathTokenType.LPAREN) {
            val value = variables[name]
                ?: throw MathEvaluationException(
                    MathErrorCode.UNKNOWN_FUNCTION,
                    "Unknown function '$name'",
                    token.position,
                )
            if (!value.isFinite()) {
                throw MathEvaluationException(
                    MathErrorCode.OVERFLOW,
                    "Variable '$name' is not finite",
                    token.position,
                )
            }
            return value
        }
        val value = variables[name]
            ?: throw MathEvaluationException(
                MathErrorCode.UNKNOWN_IDENTIFIER,
                "Unknown identifier '$name'",
                token.position,
            )
        if (!value.isFinite()) {
            throw MathEvaluationException(
                MathErrorCode.OVERFLOW,
                "Variable '$name' is not finite",
                token.position,
            )
        }
        return value
    }

    private fun parseFunctionCall(name: String, arity: FunctionArity, position: Int): Double {
        val open = advance()
        enterNesting(open.position)
        val arguments = mutableListOf<Double>()
        if (peek().type != MathTokenType.RPAREN) {
            while (true) {
                arguments.add(parseAdditive())
                if (peek().type == MathTokenType.COMMA) {
                    advance()
                    continue
                }
                break
            }
        }
        val closing = peek()
        if (closing.type != MathTokenType.RPAREN) {
            if (closing.type == MathTokenType.EOF) {
                throw MathEvaluationException(
                    MathErrorCode.UNBALANCED_PARENTHESES,
                    "Missing closing ')' in call to '$name'",
                    open.position,
                )
            }
            throw MathEvaluationException(
                MathErrorCode.SYNTAX_ERROR,
                "Expected ')' in call to '$name'",
                closing.position,
            )
        }
        advance()
        nesting--
        if (arguments.size < arity.min || arguments.size > arity.max) {
            val expected = when {
                arity.min == arity.max -> arity.min.toString()
                arity.max == Int.MAX_VALUE -> "${arity.min} or more"
                else -> "${arity.min} to ${arity.max}"
            }
            throw MathEvaluationException(
                MathErrorCode.ARITY_ERROR,
                "Function '$name' expects $expected argument(s), got ${arguments.size}",
                position,
            )
        }
        return applyFunction(name, arguments, position)
    }

    private fun applyFunction(name: String, arguments: List<Double>, position: Int): Double {
        return when (name) {
            "sin" -> snapTrig(sin(toRadians(arguments[0])))
            "cos" -> snapTrig(cos(toRadians(arguments[0])))
            "tan" -> {
                val radians = toRadians(arguments[0])
                if (abs(cos(radians)) < TAN_DOMAIN_EPSILON) {
                    throw MathEvaluationException(
                        MathErrorCode.DOMAIN_ERROR,
                        "tan is undefined for this angle",
                        position,
                    )
                }
                snapTrig(tan(radians))
            }
            "asin" -> {
                val input = arguments[0]
                if (input < -1.0 || input > 1.0) {
                    throw MathEvaluationException(
                        MathErrorCode.DOMAIN_ERROR,
                        "asin requires an argument in [-1, 1]",
                        position,
                    )
                }
                angleFromRadians(asin(input))
            }
            "acos" -> {
                val input = arguments[0]
                if (input < -1.0 || input > 1.0) {
                    throw MathEvaluationException(
                        MathErrorCode.DOMAIN_ERROR,
                        "acos requires an argument in [-1, 1]",
                        position,
                    )
                }
                angleFromRadians(acos(input))
            }
            "atan" -> angleFromRadians(atan(arguments[0]))
            "atan2" -> angleFromRadians(atan2(arguments[0], arguments[1]))
            "sqrt" -> {
                if (arguments[0] < 0.0) {
                    throw MathEvaluationException(
                        MathErrorCode.DOMAIN_ERROR,
                        "sqrt requires a non-negative argument",
                        position,
                    )
                }
                sqrt(arguments[0])
            }
            "cbrt" -> cbrt(arguments[0])
            "abs" -> abs(arguments[0])
            "ln" -> {
                if (arguments[0] <= 0.0) {
                    throw MathEvaluationException(
                        MathErrorCode.DOMAIN_ERROR,
                        "ln requires a positive argument",
                        position,
                    )
                }
                ln(arguments[0])
            }
            "log10" -> {
                if (arguments[0] <= 0.0) {
                    throw MathEvaluationException(
                        MathErrorCode.DOMAIN_ERROR,
                        "log10 requires a positive argument",
                        position,
                    )
                }
                log10(arguments[0])
            }
            "log2" -> {
                if (arguments[0] <= 0.0) {
                    throw MathEvaluationException(
                        MathErrorCode.DOMAIN_ERROR,
                        "log2 requires a positive argument",
                        position,
                    )
                }
                log2(arguments[0])
            }
            "exp" -> checkedFinite(exp(arguments[0]), position, "exp result is out of range")
            "floor" -> floor(arguments[0])
            "ceil" -> ceil(arguments[0])
            "round" -> roundHalfAwayFromZero(arguments[0])
            "min" -> arguments.reduce { accumulator, value -> min(accumulator, value) }
            "max" -> arguments.reduce { accumulator, value -> max(accumulator, value) }
            "deg" -> checkedFinite(Math.toDegrees(arguments[0]), position, "deg result is out of range")
            "rad" -> checkedFinite(Math.toRadians(arguments[0]), position, "rad result is out of range")
            "pow" -> computePower(arguments[0], arguments[1], position)
            "fact" -> factorial(arguments[0], position)
            else -> throw MathEvaluationException(
                MathErrorCode.UNKNOWN_FUNCTION,
                "Unknown function '$name'",
                position,
            )
        }
    }

    private fun computePower(base: Double, exponent: Double, position: Int): Double {
        if (base == 0.0 && exponent < 0.0) {
            throw MathEvaluationException(
                MathErrorCode.DIVISION_BY_ZERO,
                "Zero cannot be raised to a negative power",
                position,
            )
        }
        val result = base.pow(exponent)
        if (result.isNaN()) {
            throw MathEvaluationException(
                MathErrorCode.DOMAIN_ERROR,
                "Power result is not a real number",
                position,
            )
        }
        if (result.isInfinite()) {
            throw MathEvaluationException(
                MathErrorCode.OVERFLOW,
                "Power result is out of range",
                position,
            )
        }
        return result
    }

    private fun toRadians(value: Double): Double = when (angleMode) {
        AngleMode.RAD -> value
        AngleMode.DEG -> Math.toRadians(value)
    }

    private fun angleFromRadians(value: Double): Double = when (angleMode) {
        AngleMode.RAD -> value
        AngleMode.DEG -> Math.toDegrees(value)
    }

    private fun snapTrig(value: Double): Double = if (abs(value) < TRIG_ZERO_EPSILON) 0.0 else value

    private fun enterNesting(position: Int): Int {
        nesting++
        if (nesting > NESTING_LIMIT) {
            throw MathEvaluationException(
                MathErrorCode.LIMIT_EXCEEDED,
                "Expression is nested too deeply",
                position,
            )
        }
        return nesting
    }

    private fun peek(): MathToken = tokens[index]

    private fun advance(): MathToken {
        val token = tokens[index]
        if (index < tokens.size - 1) index++
        return token
    }

    private fun requireEnd() {
        val token = peek()
        if (token.type == MathTokenType.EOF) return
        if (token.type == MathTokenType.RPAREN) {
            throw MathEvaluationException(
                MathErrorCode.UNBALANCED_PARENTHESES,
                "Unexpected ')'",
                token.position,
            )
        }
        throw MathEvaluationException(
            MathErrorCode.SYNTAX_ERROR,
            "Unexpected token '${token.text}'",
            token.position,
        )
    }
}

// ── LaTeX / Unicode pretty formatter ─────────────────────────────────────────

/**
 * Formats calculator and LaTeX-flavoured math into crisp Unicode for the
 * floating spatial display: `\frac{1}{2}` → `1/2`, `\sqrt{x}` → `√x`,
 * `\pi` → `π`, `x^2` → `x²`, `<=` → `≤`.
 */
object MathPrettyFormatter {
    private val GREEK_SYMBOLS: Map<String, String> = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "omicron" to "ο",
        "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "sigma" to "σ", "varsigma" to "ς",
        "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "φ", "chi" to "χ",
        "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ",
        "Pi" to "Π", "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        "infty" to "∞", "partial" to "∂", "nabla" to "∇", "hbar" to "ℏ", "ell" to "ℓ",
        "angle" to "∠", "degree" to "°", "prime" to "′", "ldots" to "…", "cdots" to "⋯",
        "cdot" to "·", "times" to "×", "div" to "÷", "pm" to "±", "mp" to "∓",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
        "approx" to "≈", "equiv" to "≡", "propto" to "∝", "to" to "→",
        "rightarrow" to "→", "leftarrow" to "←", "leftrightarrow" to "↔",
        "Rightarrow" to "⇒", "sum" to "∑", "prod" to "∏", "int" to "∫",
    )

    private val SUPERSCRIPTS: Map<Char, Char> = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ', 'f' to 'ᶠ',
        'g' to 'ᵍ', 'h' to 'ʰ', 'i' to 'ⁱ', 'j' to 'ʲ', 'k' to 'ᵏ', 'l' to 'ˡ',
        'm' to 'ᵐ', 'n' to 'ⁿ', 'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ',
        't' to 'ᵗ', 'u' to 'ᵘ', 'v' to 'ᵛ', 'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ',
        'z' to 'ᶻ',
    )

    private val SUBSCRIPTS: Map<Char, Char> = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
    )

    private val WORD_PI = Regex("""(?<![A-Za-z_])pi(?![A-Za-z0-9_])""")
    private val WORD_TAU = Regex("""(?<![A-Za-z_])tau(?![A-Za-z0-9_])""")
    private val WORD_PHI = Regex("""(?<![A-Za-z_])phi(?![A-Za-z0-9_])""")
    private val SQRT_CALL = Regex("""(?i)(?<![A-Za-z0-9_])sqrt\s*\(""")
    private val CBRT_CALL = Regex("""(?i)(?<![A-Za-z0-9_])cbrt\s*\(""")

    fun toUnicode(latex: String): String {
        if (latex.isEmpty()) return ""
        return postProcess(render(latex))
    }

    private fun render(input: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < input.length) {
            val character = input[index]
            if (character == '\\') {
                if (index + 1 >= input.length) {
                    out.append('\\')
                    index++
                    continue
                }
                val next = input[index + 1]
                if (!next.isLetter()) {
                    when (next) {
                        '\\' -> out.append('\n')
                        ',', '!', ':' -> Unit
                        ';', ' ' -> out.append(' ')
                        else -> out.append(next)
                    }
                    index += 2
                    continue
                }
                var end = index + 1
                while (end < input.length && input[end].isLetter()) end++
                val command = input.substring(index + 1, end)
                index = when (command) {
                    "frac" -> {
                        val numerator = readArgument(input, end)
                        val denominator = if (numerator != null) {
                            readArgument(input, numerator.second)
                        } else {
                            null
                        }
                        if (numerator != null && denominator != null) {
                            out.append(fraction(render(numerator.first), render(denominator.first)))
                            denominator.second
                        } else {
                            out.append("frac")
                            end
                        }
                    }
                    "sqrt" -> {
                        var cursor = end
                        while (cursor < input.length && input[cursor].isWhitespace()) cursor++
                        var rootIndex: String? = null
                        if (cursor < input.length && input[cursor] == '[') {
                            val close = input.indexOf(']', cursor + 1)
                            if (close >= 0) {
                                rootIndex = input.substring(cursor + 1, close)
                                cursor = close + 1
                            }
                        }
                        val argument = readArgument(input, cursor)
                        if (argument != null) {
                            val radicand = render(argument.first)
                            val indexText = rootIndex?.let { render(it).trim() }
                            val prefix = when (indexText) {
                                null, "", "2" -> "√"
                                "3" -> "∛"
                                else -> toSuperscript(indexText) + "√"
                            }
                            out.append(prefix)
                            out.append(if (isAtomic(radicand)) radicand else "($radicand)")
                            argument.second
                        } else {
                            out.append("√")
                            cursor
                        }
                    }
                    "text", "mathrm", "mathbf", "mathit", "operatorname", "mathsf", "mathtt" -> {
                        val argument = readArgument(input, end)
                        if (argument != null) {
                            out.append(render(argument.first))
                            argument.second
                        } else {
                            end
                        }
                    }
                    "left", "right", "big", "Big", "bigg", "Bigg" -> end
                    "quad" -> {
                        out.append("  ")
                        end
                    }
                    "qquad" -> {
                        out.append("    ")
                        end
                    }
                    "pi" -> {
                        out.append("π")
                        end
                    }
                    else -> {
                        val mapped = GREEK_SYMBOLS[command]
                        if (mapped != null) out.append(mapped) else out.append(command)
                        end
                    }
                }
            } else if (character == '{') {
                val group = readGroup(input, index)
                if (group != null) {
                    out.append(render(group.first))
                    index = group.second
                } else {
                    index++
                }
            } else if (character == '}') {
                index++
            } else if (character == '^') {
                val argument = readArgument(input, index + 1)
                if (argument == null) {
                    out.append('^')
                    index++
                } else {
                    out.append(toSuperscript(render(argument.first)))
                    index = argument.second
                }
            } else if (character == '_') {
                val argument = readArgument(input, index + 1)
                if (argument == null) {
                    out.append('_')
                    index++
                } else {
                    out.append(toSubscript(render(argument.first)))
                    index = argument.second
                }
            } else if (character == '*') {
                if (index + 1 < input.length && input[index + 1] == '*') {
                    val argument = readArgument(input, index + 2)
                    if (argument == null) {
                        out.append('^')
                        index += 2
                    } else {
                        out.append(toSuperscript(render(argument.first)))
                        index = argument.second
                    }
                } else {
                    out.append('×')
                    index++
                }
            } else {
                out.append(character)
                index++
            }
        }
        return out.toString()
    }

    private fun fraction(numerator: String, denominator: String): String {
        val top = if (isAtomic(numerator)) numerator else "($numerator)"
        val bottom = if (isAtomic(denominator)) denominator else "($denominator)"
        return "$top/$bottom"
    }

    private fun isAtomic(text: String): Boolean {
        if (text.isEmpty()) return true
        if (text.length >= 2 && text.first() == '(' && text.last() == ')') return true
        return text.none { character ->
            character == '+' || character == '-' || character == '−' ||
                character == '*' || character == '×' || character == '/' || character == '÷' ||
                character == '=' || character == '<' || character == '>' ||
                character == '≤' || character == '≥' || character == ',' || character.isWhitespace()
        }
    }

    private fun readGroup(input: String, start: Int): Pair<String, Int>? {
        var cursor = start
        while (cursor < input.length && input[cursor].isWhitespace()) cursor++
        if (cursor >= input.length || input[cursor] != '{') return null
        return readDelimited(input, cursor, '{', '}')
    }

    private fun readDelimited(input: String, start: Int, open: Char, close: Char): Pair<String, Int>? {
        var depth = 0
        var cursor = start
        val contentStart = start + 1
        while (cursor < input.length) {
            val character = input[cursor]
            if (character == open) {
                depth++
            } else if (character == close) {
                depth--
                if (depth == 0) {
                    return input.substring(contentStart, cursor) to (cursor + 1)
                }
            }
            cursor++
        }
        return null
    }

    private fun readArgument(input: String, start: Int): Pair<String, Int>? {
        var cursor = start
        while (cursor < input.length && input[cursor].isWhitespace()) cursor++
        if (cursor >= input.length) return null
        val character = input[cursor]
        if (character == '{') return readDelimited(input, cursor, '{', '}')
        if (character == '(') return readDelimited(input, cursor, '(', ')')
        if (character == '\\' && cursor + 1 < input.length && input[cursor + 1].isLetter()) {
            var end = cursor + 1
            while (end < input.length && input[end].isLetter()) end++
            return input.substring(cursor, end) to end
        }
        if (character == '}' || character == ')' || character == ',') return null
        return input.substring(cursor, cursor + 1) to (cursor + 1)
    }

    private fun toSuperscript(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val builder = StringBuilder()
        for (character in trimmed) {
            val mapped = SUPERSCRIPTS[character]
            if (mapped == null) {
                return if (trimmed.length == 1) "^$trimmed" else "^($trimmed)"
            }
            builder.append(mapped)
        }
        return builder.toString()
    }

    private fun toSubscript(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val builder = StringBuilder()
        for (character in trimmed) {
            val mapped = SUBSCRIPTS[character]
            if (mapped == null) {
                return if (trimmed.length == 1) "_$trimmed" else "_($trimmed)"
            }
            builder.append(mapped)
        }
        return builder.toString()
    }

    private fun postProcess(text: String): String {
        var result = text
        result = result
            .replace("<=", "≤")
            .replace(">=", "≥")
            .replace("!=", "≠")
            .replace("==", "=")
            .replace("+-", "±")
            .replace("-+", "∓")
            .replace("->", "→")
            .replace("<-", "←")
            .replace("=>", "⇒")
        result = WORD_PI.replace(result, "π")
        result = WORD_TAU.replace(result, "τ")
        result = WORD_PHI.replace(result, "φ")
        result = SQRT_CALL.replace(result, "√(")
        result = CBRT_CALL.replace(result, "∛(")
        return result
    }
}

// ── NeuTTS-friendly speech formatting ────────────────────────────────────────

/**
 * Converts numeric results into clean spoken English for NeuTTS. Powers of ten
 * are spoken as "times ten to the power of …" instead of reading `e` notation,
 * and non-integer values are rounded to [SPOKEN_DECIMAL_PLACES] decimals so the
 * assistant never recites twelve digits of floating-point noise.
 */
object MathSpeechFormatter {
    const val SPOKEN_DECIMAL_PLACES: Int = 4
    const val ERROR_SPOKEN: String = "That expression could not be evaluated."

    private val ONES = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen",
    )
    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
    )
    private val SCALES = arrayOf(
        "", "thousand", "million", "billion", "trillion", "quadrillion", "quintillion",
        "sextillion",
    )
    private val DIGIT_WORDS = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
    )

    /** Spoken English words for a numeric value, without trailing punctuation. */
    fun numberToWords(value: Double): String {
        if (value.isNaN()) return "not a number"
        if (value.isInfinite()) return if (value > 0.0) "infinity" else "negative infinity"
        if (value == 0.0) return "zero"
        val display = speechDisplay(value)
        val exponentIndex = display.indexOf('e')
        if (exponentIndex > 0) {
            val mantissa = display.substring(0, exponentIndex)
            val exponent = display.substring(exponentIndex + 1).toIntOrNull() ?: 0
            val mantissaWords = decimalToWords(mantissa)
            val powerWords = integerToWords(abs(exponent).toLong())
            val signedPower = if (exponent < 0) "negative $powerWords" else powerWords
            return "$mantissaWords times ten to the power of $signedPower"
        }
        return decimalToWords(display)
    }

    /** Alias used by UI/voice bridges. */
    fun spokenValue(value: Double): String = numberToWords(value)

    /**
     * Full sentence for NeuTTS, optionally including a unit label such as
     * "degrees" or "megabytes".
     */
    fun spokenResult(value: Double, unitLabel: String? = null): String {
        val words = numberToWords(value)
        val label = unitLabel?.trim().orEmpty()
        return if (label.isEmpty()) "The answer is $words." else "The answer is $words $label."
    }

    private fun speechDisplay(value: Double): String {
        if (value == 0.0) return "0"
        val magnitude = abs(value)
        if (magnitude >= 1e12 || magnitude < 1e-4) {
            return MathExpressionEvaluator.formatNumber(value)
        }
        val rounded = BigDecimal.valueOf(value)
            .setScale(SPOKEN_DECIMAL_PLACES, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        if (rounded.compareTo(BigDecimal.ZERO) == 0) return "0"
        return MathExpressionEvaluator.formatNumber(rounded.toDouble())
    }

    private fun decimalToWords(display: String): String {
        val negative = display.startsWith("-")
        val unsigned = if (negative) display.substring(1) else display
        val dotIndex = unsigned.indexOf('.')
        val integerPart = if (dotIndex >= 0) unsigned.substring(0, dotIndex) else unsigned
        val fractionPart = if (dotIndex >= 0) unsigned.substring(dotIndex + 1) else ""
        val builder = StringBuilder()
        if (negative) builder.append("negative ")
        builder.append(integerToWords(integerPart.toLongOrNull() ?: 0L))
        if (fractionPart.isNotEmpty()) {
            builder.append(" point")
            for (character in fractionPart) {
                val digit = character - '0'
                if (digit in 0..9) {
                    builder.append(' ').append(DIGIT_WORDS[digit])
                }
            }
        }
        return builder.toString()
    }

    private fun integerToWords(value: Long): String {
        if (value == 0L) return "zero"
        val negative = value < 0L
        var remaining = if (negative) -value else value
        val groups = mutableListOf<Int>()
        while (remaining > 0L) {
            groups.add((remaining % 1000L).toInt())
            remaining /= 1000L
        }
        val parts = mutableListOf<String>()
        for (groupIndex in groups.indices.reversed()) {
            val group = groups[groupIndex]
            if (group == 0) continue
            val scale = SCALES.getOrNull(groupIndex).orEmpty()
            val groupText = underThousand(group)
            parts.add(if (scale.isEmpty()) groupText else "$groupText $scale")
        }
        val body = if (parts.isEmpty()) "zero" else parts.joinToString(" ")
        return if (negative) "negative $body" else body
    }

    private fun underThousand(number: Int): String {
        var remaining = number
        val parts = mutableListOf<String>()
        if (remaining >= 100) {
            parts.add(ONES[remaining / 100] + " hundred")
            remaining %= 100
        }
        if (remaining >= 20) {
            val tens = remaining / 10
            val ones = remaining % 10
            parts.add(if (ones == 0) TENS[tens] else "${TENS[tens]}-${ONES[ones]}")
        } else if (remaining > 0) {
            parts.add(ONES[remaining])
        }
        return parts.joinToString(" ")
    }
}

// ── Unit conversion ──────────────────────────────────────────────────────────

/** Unit family surfaced as converter tabs. */
enum class UnitCategory(val label: String, val glyph: String) {
    LENGTH("Length", "↔"),
    MASS("Mass", "⚖"),
    TEMPERATURE("Temperature", "△"),
    DATA("Data", "▤"),
    ANGLE("Angle", "∠"),
    OPTICS("Optics", "◉"),
}

/** Failure buckets for [SpatialUnitConverter]. */
enum class UnitErrorCode {
    UNKNOWN_UNIT,
    INCOMPATIBLE_CATEGORIES,
    INCOMPATIBLE_UNITS,
    INVALID_INPUT,
    OUT_OF_RANGE,
}

/** Thrown by [SpatialUnitConverter] for invalid units or values. */
class UnitConversionException(
    val code: UnitErrorCode,
    message: String,
) : IllegalArgumentException(message)

private const val DIM_LENGTH = "length"
private const val DIM_MASS = "mass"
private const val DIM_TEMPERATURE = "temperature"
private const val DIM_DATA_SIZE = "data_size"
private const val DIM_DATA_RATE = "data_rate"
private const val DIM_ANGLE = "angle"
private const val DIM_LUMINANCE = "luminance"
private const val DIM_POWER_RATIO = "power_ratio"

private const val BYTES_PER_KB = 1024.0
private const val BYTES_PER_MB = BYTES_PER_KB * 1024.0
private const val BYTES_PER_GB = BYTES_PER_MB * 1024.0
private const val BYTES_PER_TB = BYTES_PER_GB * 1024.0
private const val MEGABITS_PER_SECOND = 1_000_000.0
private const val GIGABITS_PER_SECOND = 1_000_000_000.0
private const val ABSOLUTE_ZERO_CELSIUS = -273.15
private const val FRAME_MS_PER_SECOND = 1000.0

/**
 * Every unit understood by [SpatialUnitConverter], with its conversion factor
 * toward the category base unit. Temperature and dB/linear conversions use
 * dedicated non-linear formulas inside the converter.
 */
enum class MathUnit(
    val symbol: String,
    val displayName: String,
    val singularName: String,
    val category: UnitCategory,
    internal val dimension: String,
    internal val factor: Double,
) {
    // Length — base: meter
    MM("mm", "millimeters", "millimeter", UnitCategory.LENGTH, DIM_LENGTH, 0.001),
    CM("cm", "centimeters", "centimeter", UnitCategory.LENGTH, DIM_LENGTH, 0.01),
    M("m", "meters", "meter", UnitCategory.LENGTH, DIM_LENGTH, 1.0),
    KM("km", "kilometers", "kilometer", UnitCategory.LENGTH, DIM_LENGTH, 1000.0),
    IN("in", "inches", "inch", UnitCategory.LENGTH, DIM_LENGTH, 0.0254),
    FT("ft", "feet", "foot", UnitCategory.LENGTH, DIM_LENGTH, 0.3048),
    YD("yd", "yards", "yard", UnitCategory.LENGTH, DIM_LENGTH, 0.9144),
    MI("mi", "miles", "mile", UnitCategory.LENGTH, DIM_LENGTH, 1609.344),

    // Mass — base: kilogram
    G("g", "grams", "gram", UnitCategory.MASS, DIM_MASS, 0.001),
    KG("kg", "kilograms", "kilogram", UnitCategory.MASS, DIM_MASS, 1.0),
    OZ("oz", "ounces", "ounce", UnitCategory.MASS, DIM_MASS, 0.028349523125),
    LB("lb", "pounds", "pound", UnitCategory.MASS, DIM_MASS, 0.45359237),

    // Temperature — affine conversion via Kelvin
    C("C", "degrees Celsius", "degree Celsius", UnitCategory.TEMPERATURE, DIM_TEMPERATURE, 1.0),
    F("F", "degrees Fahrenheit", "degree Fahrenheit", UnitCategory.TEMPERATURE, DIM_TEMPERATURE, 1.0),
    K("K", "kelvin", "kelvin", UnitCategory.TEMPERATURE, DIM_TEMPERATURE, 1.0),

    // Data size — base: byte
    B("B", "bytes", "byte", UnitCategory.DATA, DIM_DATA_SIZE, 1.0),
    KB("KB", "kilobytes", "kilobyte", UnitCategory.DATA, DIM_DATA_SIZE, BYTES_PER_KB),
    MB("MB", "megabytes", "megabyte", UnitCategory.DATA, DIM_DATA_SIZE, BYTES_PER_MB),
    GB("GB", "gigabytes", "gigabyte", UnitCategory.DATA, DIM_DATA_SIZE, BYTES_PER_GB),
    TB("TB", "terabytes", "terabyte", UnitCategory.DATA, DIM_DATA_SIZE, BYTES_PER_TB),

    // Data rate — base: bit per second
    MBPS("Mbps", "megabits per second", "megabit per second", UnitCategory.DATA, DIM_DATA_RATE, MEGABITS_PER_SECOND),
    GBPS("Gbps", "gigabits per second", "gigabit per second", UnitCategory.DATA, DIM_DATA_RATE, GIGABITS_PER_SECOND),

    // Angle — base: radian
    DEG("deg", "degrees", "degree", UnitCategory.ANGLE, DIM_ANGLE, PI / 180.0),
    RAD("rad", "radians", "radian", UnitCategory.ANGLE, DIM_ANGLE, 1.0),

    // Optics / display helpers
    NIT("nits", "nits", "nit", UnitCategory.OPTICS, DIM_LUMINANCE, 1.0),
    CD_M2("cd/m2", "candelas per square meter", "candela per square meter", UnitCategory.OPTICS, DIM_LUMINANCE, 1.0),
    DECIBEL("dB", "decibels", "decibel", UnitCategory.OPTICS, DIM_POWER_RATIO, 1.0),
    LINEAR("linear", "linear ratio", "linear ratio", UnitCategory.OPTICS, DIM_POWER_RATIO, 1.0),
    ;

    /** Singular/plural spoken label matching [value]. */
    fun spokenLabelFor(value: Double): String = if (abs(value) == 1.0) singularName else displayName
}

private val UNIT_ALIASES: Map<String, MathUnit> = buildMap {
    for (unit in MathUnit.entries) {
        put(unit.symbol.lowercase(Locale.US), unit)
        put(unit.name.lowercase(Locale.US), unit)
    }
    put("°c", MathUnit.C)
    put("celsius", MathUnit.C)
    put("deg c", MathUnit.C)
    put("degc", MathUnit.C)
    put("°f", MathUnit.F)
    put("fahrenheit", MathUnit.F)
    put("deg f", MathUnit.F)
    put("degf", MathUnit.F)
    put("kelvin", MathUnit.K)
    put("°", MathUnit.DEG)
    put("degree", MathUnit.DEG)
    put("degrees", MathUnit.DEG)
    put("radian", MathUnit.RAD)
    put("radians", MathUnit.RAD)
    put("byte", MathUnit.B)
    put("bytes", MathUnit.B)
    put("kilobyte", MathUnit.KB)
    put("kilobytes", MathUnit.KB)
    put("kib", MathUnit.KB)
    put("megabyte", MathUnit.MB)
    put("megabytes", MathUnit.MB)
    put("mib", MathUnit.MB)
    put("gigabyte", MathUnit.GB)
    put("gigabytes", MathUnit.GB)
    put("gib", MathUnit.GB)
    put("terabyte", MathUnit.TB)
    put("terabytes", MathUnit.TB)
    put("tib", MathUnit.TB)
    put("megabits per second", MathUnit.MBPS)
    put("megabit per second", MathUnit.MBPS)
    put("gigabits per second", MathUnit.GBPS)
    put("gigabit per second", MathUnit.GBPS)
    put("meter", MathUnit.M)
    put("meters", MathUnit.M)
    put("metre", MathUnit.M)
    put("metres", MathUnit.M)
    put("millimeter", MathUnit.MM)
    put("millimeters", MathUnit.MM)
    put("centimeter", MathUnit.CM)
    put("centimeters", MathUnit.CM)
    put("kilometer", MathUnit.KM)
    put("kilometers", MathUnit.KM)
    put("inch", MathUnit.IN)
    put("inches", MathUnit.IN)
    put("foot", MathUnit.FT)
    put("feet", MathUnit.FT)
    put("yard", MathUnit.YD)
    put("yards", MathUnit.YD)
    put("mile", MathUnit.MI)
    put("miles", MathUnit.MI)
    put("gram", MathUnit.G)
    put("grams", MathUnit.G)
    put("kilogram", MathUnit.KG)
    put("kilograms", MathUnit.KG)
    put("ounce", MathUnit.OZ)
    put("ounces", MathUnit.OZ)
    put("pound", MathUnit.LB)
    put("pounds", MathUnit.LB)
    put("lbs", MathUnit.LB)
    put("nit", MathUnit.NIT)
    put("nits", MathUnit.NIT)
    put("cd/m²", MathUnit.CD_M2)
    put("cd/m^2", MathUnit.CD_M2)
    put("candela", MathUnit.CD_M2)
    put("candelas per square meter", MathUnit.CD_M2)
    put("decibel", MathUnit.DECIBEL)
    put("decibels", MathUnit.DECIBEL)
    put("ratio", MathUnit.LINEAR)
}

/**
 * Comprehensive unit converter covering length, mass, temperature, data size
 * and transfer rate, angle, and XR optics/display relations:
 * PPD, frame duration, nits ↔ cd/m², and dB ↔ linear power ratio.
 */
class SpatialUnitConverter {
    fun parseUnitOrNull(symbol: String): MathUnit? =
        UNIT_ALIASES[symbol.trim().lowercase(Locale.US)]

    fun parseUnit(symbol: String): MathUnit = parseUnitOrNull(symbol)
        ?: throw UnitConversionException(UnitErrorCode.UNKNOWN_UNIT, "Unknown unit '$symbol'")

    fun unitsFor(category: UnitCategory): List<MathUnit> =
        MathUnit.entries.filter { it.category == category }

    fun defaultUnits(category: UnitCategory): Pair<MathUnit, MathUnit> = when (category) {
        UnitCategory.LENGTH -> MathUnit.M to MathUnit.FT
        UnitCategory.MASS -> MathUnit.KG to MathUnit.LB
        UnitCategory.TEMPERATURE -> MathUnit.C to MathUnit.F
        UnitCategory.DATA -> MathUnit.MB to MathUnit.GB
        UnitCategory.ANGLE -> MathUnit.DEG to MathUnit.RAD
        UnitCategory.OPTICS -> MathUnit.NIT to MathUnit.CD_M2
    }

    /** Converts [value] from [from] to [to], rejecting incompatible dimensions. */
    fun convert(value: Double, from: MathUnit, to: MathUnit): Double {
        if (value.isNaN() || value.isInfinite()) {
            throw UnitConversionException(UnitErrorCode.INVALID_INPUT, "Value must be a finite number")
        }
        if (from.category != to.category) {
            throw UnitConversionException(
                UnitErrorCode.INCOMPATIBLE_CATEGORIES,
                "Cannot convert ${from.category.label} (${from.symbol}) to ${to.category.label} (${to.symbol})",
            )
        }
        if (from.dimension != to.dimension) {
            throw UnitConversionException(
                UnitErrorCode.INCOMPATIBLE_UNITS,
                "Cannot convert ${from.symbol} to ${to.symbol}: incompatible dimensions",
            )
        }
        if (from.dimension == DIM_LUMINANCE && value < 0.0) {
            throw UnitConversionException(UnitErrorCode.INVALID_INPUT, "Luminance must be non-negative")
        }
        if (from == to) {
            return if (from.dimension == DIM_TEMPERATURE) convertTemperature(value, from, to) else value
        }
        val result = when (from.dimension) {
            DIM_TEMPERATURE -> convertTemperature(value, from, to)
            DIM_POWER_RATIO -> convertPowerRatio(value, from, to)
            else -> (value * from.factor) / to.factor
        }
        if (result.isNaN() || result.isInfinite()) {
            throw UnitConversionException(UnitErrorCode.OUT_OF_RANGE, "Conversion result is out of range")
        }
        return result
    }

    /** Converts using unit symbols such as `"km"`, `"°C"`, `"Mbps"`, or `"cd/m2"`. */
    fun convert(value: Double, fromSymbol: String, toSymbol: String): Double =
        convert(value, parseUnit(fromSymbol), parseUnit(toSymbol))

    // ── Optics / display ────────────────────────────────────────────────────

    /** Pixels per degree for a horizontal resolution across a horizontal FOV. */
    fun pixelsPerDegree(fovDeg: Double, resolutionPx: Double): Double {
        if (!fovDeg.isFinite() || fovDeg <= 0.0) {
            throw UnitConversionException(
                UnitErrorCode.INVALID_INPUT,
                "Field of view must be a positive finite number",
            )
        }
        if (!resolutionPx.isFinite() || resolutionPx <= 0.0) {
            throw UnitConversionException(
                UnitErrorCode.INVALID_INPUT,
                "Resolution must be a positive finite number",
            )
        }
        val result = resolutionPx / fovDeg
        if (!result.isFinite()) {
            throw UnitConversionException(UnitErrorCode.OUT_OF_RANGE, "PPD result is out of range")
        }
        return result
    }

    fun degreesPerPixel(fovDeg: Double, resolutionPx: Double): Double =
        1.0 / pixelsPerDegree(fovDeg, resolutionPx)

    fun fovToPpd(fovDeg: Double, resolutionPx: Double): Double =
        pixelsPerDegree(fovDeg, resolutionPx)

    /** Frame duration in milliseconds for a refresh rate in Hz. */
    fun frameDurationMs(refreshHz: Double): Double {
        if (!refreshHz.isFinite() || refreshHz <= 0.0) {
            throw UnitConversionException(
                UnitErrorCode.INVALID_INPUT,
                "Refresh rate must be a positive finite number",
            )
        }
        val result = FRAME_MS_PER_SECOND / refreshHz
        if (!result.isFinite()) {
            throw UnitConversionException(UnitErrorCode.OUT_OF_RANGE, "Frame duration is out of range")
        }
        return result
    }

    fun hzToFrameMs(refreshHz: Double): Double = frameDurationMs(refreshHz)

    fun refreshRateHz(frameDurationMs: Double): Double {
        if (!frameDurationMs.isFinite() || frameDurationMs <= 0.0) {
            throw UnitConversionException(
                UnitErrorCode.INVALID_INPUT,
                "Frame duration must be a positive finite number",
            )
        }
        val result = FRAME_MS_PER_SECOND / frameDurationMs
        if (!result.isFinite()) {
            throw UnitConversionException(UnitErrorCode.OUT_OF_RANGE, "Refresh rate is out of range")
        }
        return result
    }

    fun frameMsToHz(frameDurationMs: Double): Double = refreshRateHz(frameDurationMs)

    /** 1 nit is exactly 1 cd/m². */
    fun nitsToCdPerSquareMeter(nits: Double): Double =
        convert(nits, MathUnit.NIT, MathUnit.CD_M2)

    fun cdPerSquareMeterToNits(cdPerSquareMeter: Double): Double =
        convert(cdPerSquareMeter, MathUnit.CD_M2, MathUnit.NIT)

    /** Decibel power ratio to linear: `10^(dB / 10)`. */
    fun decibelsToLinear(db: Double): Double =
        convert(db, MathUnit.DECIBEL, MathUnit.LINEAR)

    fun dbToLinear(db: Double): Double = decibelsToLinear(db)

    /** Linear power ratio to decibels: `10 * log10(linear)`. */
    fun linearToDecibels(linear: Double): Double =
        convert(linear, MathUnit.LINEAR, MathUnit.DECIBEL)

    fun linearToDb(linear: Double): Double = linearToDecibels(linear)

    private fun convertTemperature(value: Double, from: MathUnit, to: MathUnit): Double {
        val kelvin = when (from) {
            MathUnit.C -> value - ABSOLUTE_ZERO_CELSIUS
            MathUnit.F -> (value - 32.0) * 5.0 / 9.0 - ABSOLUTE_ZERO_CELSIUS
            MathUnit.K -> value
            else -> throw UnitConversionException(
                UnitErrorCode.INCOMPATIBLE_UNITS,
                "Unsupported temperature unit '${from.symbol}'",
            )
        }
        if (kelvin < -1e-9) {
            throw UnitConversionException(
                UnitErrorCode.OUT_OF_RANGE,
                "Temperature is below absolute zero",
            )
        }
        return when (to) {
            MathUnit.C -> kelvin + ABSOLUTE_ZERO_CELSIUS
            MathUnit.F -> (kelvin + ABSOLUTE_ZERO_CELSIUS) * 9.0 / 5.0 + 32.0
            MathUnit.K -> kelvin
            else -> throw UnitConversionException(
                UnitErrorCode.INCOMPATIBLE_UNITS,
                "Unsupported temperature unit '${to.symbol}'",
            )
        }
    }

    private fun convertPowerRatio(value: Double, from: MathUnit, to: MathUnit): Double {
        val linear = when (from) {
            MathUnit.DECIBEL -> 10.0.pow(value / 10.0)
            MathUnit.LINEAR -> value
            else -> throw UnitConversionException(
                UnitErrorCode.INCOMPATIBLE_UNITS,
                "Unsupported ratio unit '${from.symbol}'",
            )
        }
        if (linear.isNaN() || linear.isInfinite()) {
            throw UnitConversionException(
                UnitErrorCode.OUT_OF_RANGE,
                "Decibel value is out of range",
            )
        }
        return when (to) {
            MathUnit.DECIBEL -> {
                if (linear <= 0.0) {
                    throw UnitConversionException(
                        UnitErrorCode.INVALID_INPUT,
                        "Linear ratio must be positive to convert to decibels",
                    )
                }
                10.0 * log10(linear)
            }
            MathUnit.LINEAR -> linear
            else -> throw UnitConversionException(
                UnitErrorCode.INCOMPATIBLE_UNITS,
                "Unsupported ratio unit '${to.symbol}'",
            )
        }
    }

    companion object {
        const val BYTES_PER_KB: Double = 1024.0
        const val BYTES_PER_MB: Double = BYTES_PER_KB * 1024.0
        const val BYTES_PER_GB: Double = BYTES_PER_MB * 1024.0
        const val BYTES_PER_TB: Double = BYTES_PER_GB * 1024.0
        const val MEGABITS_PER_SECOND: Double = 1_000_000.0
        const val GIGABITS_PER_SECOND: Double = 1_000_000_000.0
        const val ABSOLUTE_ZERO_CELSIUS: Double = -273.15
    }
}

// ── Math workbench state ─────────────────────────────────────────────────────

/** One calculator / conversion tape row; tap [expression] to reuse it. */
data class MathTapeEntry(
    val id: Long,
    val expression: String,
    val prettyExpression: String,
    val value: Double? = null,
    val formattedValue: String = "",
    val spoken: String = "",
    val errorCode: MathErrorCode? = null,
    val errorMessage: String? = null,
    val assignmentName: String? = null,
    val angleMode: AngleMode = AngleMode.RAD,
    val createdAtMillis: Long = 0L,
) {
    val isSuccess: Boolean get() = value != null && errorCode == null
}

/** Live state of the unit converter panel inside the math workbench. */
data class UnitConverterState(
    val category: UnitCategory = UnitCategory.LENGTH,
    val valueInput: String = "1",
    val fromUnit: MathUnit = MathUnit.M,
    val toUnit: MathUnit = MathUnit.FT,
    val result: Double? = null,
    val formattedResult: String = "",
    val spokenResult: String = "",
    val error: String? = null,
) {
    val isSuccess: Boolean get() = result != null && error == null

    val formattedWithUnit: String
        get() = if (result != null && error == null) "$formattedResult ${toUnit.symbol}" else ""

    val availableUnits: List<MathUnit>
        get() = MathUnit.entries.filter { it.category == category }
}

/** Observable UI snapshot for the Spatial Math Workbench. */
data class MathWorkbenchState(
    val input: String = "",
    val prettyPreview: String = "",
    val angleMode: AngleMode = AngleMode.RAD,
    val lastAnswer: Double? = null,
    val lastAnswerFormatted: String = "",
    val lastAnswerSpoken: String = "",
    val lastError: String? = null,
    val lastErrorCode: MathErrorCode? = null,
    val variables: Map<String, Double> = emptyMap(),
    val tape: List<MathTapeEntry> = emptyList(),
    val converter: UnitConverterState = UnitConverterState(),
) {
    val hasError: Boolean get() = lastError != null
    val latestTapeEntry: MathTapeEntry? get() = tape.lastOrNull()
}

/**
 * Stateful Spatial Scientific Calculator + Unit Converter workbench.
 *
 * Owns a [MathExpressionEvaluator], a rolling evaluation tape with tap-to-reuse,
 * `ans` chaining, NeuTTS spoken results, and a live [UnitConverterState] panel.
 * All public reads and writes flow through [state].
 */
class SpatialMathWorkbench(
    initialAngleMode: AngleMode = AngleMode.RAD,
    private val clock: () -> Long = { System.currentTimeMillis() },
    val unitConverter: SpatialUnitConverter = SpatialUnitConverter(),
) {
    private val lock = Any()
    private val defaultAngleMode: AngleMode = initialAngleMode
    private val evaluator = MathExpressionEvaluator(initialAngleMode)
    private var nextEntryId: Long = 1L

    private val _state = MutableStateFlow(MathWorkbenchState(angleMode = initialAngleMode))
    val state: StateFlow<MathWorkbenchState> = _state

    init {
        val initial = _state.value
        _state.value = initial.copy(
            converter = evaluateConverterState(initial.converter, initial.lastAnswer),
        )
    }

    // ── Calculator input ────────────────────────────────────────────────────

    fun setInput(expression: String) {
        synchronized(lock) {
            val current = _state.value
            _state.value = current.copy(
                input = expression,
                prettyPreview = MathPrettyFormatter.toUnicode(expression),
                lastError = null,
                lastErrorCode = null,
            )
        }
    }

    fun clearInput() {
        synchronized(lock) {
            val current = _state.value
            _state.value = current.copy(
                input = "",
                prettyPreview = "",
                lastError = null,
                lastErrorCode = null,
            )
        }
    }

    fun appendToken(token: String) {
        synchronized(lock) {
            val current = _state.value
            val updated = current.input + token
            _state.value = current.copy(
                input = updated,
                prettyPreview = MathPrettyFormatter.toUnicode(updated),
                lastError = null,
                lastErrorCode = null,
            )
        }
    }

    fun backspace() {
        synchronized(lock) {
            val current = _state.value
            if (current.input.isEmpty()) return
            val updated = current.input.dropLast(1)
            _state.value = current.copy(
                input = updated,
                prettyPreview = MathPrettyFormatter.toUnicode(updated),
                lastError = null,
                lastErrorCode = null,
            )
        }
    }

    fun setAngleMode(mode: AngleMode) {
        synchronized(lock) {
            evaluator.angleMode = mode
            _state.value = _state.value.copy(angleMode = mode)
        }
    }

    fun toggleAngleMode(): AngleMode {
        synchronized(lock) {
            val next = if (_state.value.angleMode == AngleMode.DEG) AngleMode.RAD else AngleMode.DEG
            evaluator.angleMode = next
            _state.value = _state.value.copy(angleMode = next)
            return next
        }
    }

    // ── Evaluation & tape ───────────────────────────────────────────────────

    /**
     * Evaluates [expression] (defaults to the current input), appends a tape
     * entry, updates `ans` on success, and refreshes the spoken result.
     */
    fun evaluate(expression: String = _state.value.input): MathTapeEntry = synchronized(lock) {
        val current = _state.value
        val raw = expression.trim()
        val pretty = MathPrettyFormatter.toUnicode(raw)
        val result = evaluator.evaluateResult(
            expression = raw,
            variables = externalVariables(current.lastAnswer),
            angleMode = current.angleMode,
        )
        val entryId = nextEntryId++
        val timestamp = clock()
        val value = result.value
        val entry: MathTapeEntry
        if (result.isSuccess && value != null) {
            val formatted = MathExpressionEvaluator.formatNumber(value)
            val spoken = MathSpeechFormatter.spokenResult(value)
            entry = MathTapeEntry(
                id = entryId,
                expression = raw,
                prettyExpression = pretty,
                value = value,
                formattedValue = formatted,
                spoken = spoken,
                assignmentName = result.assignmentName,
                angleMode = current.angleMode,
                createdAtMillis = timestamp,
            )
            _state.value = current.copy(
                input = raw,
                prettyPreview = pretty,
                lastAnswer = value,
                lastAnswerFormatted = formatted,
                lastAnswerSpoken = spoken,
                lastError = null,
                lastErrorCode = null,
                variables = evaluator.variables,
                tape = (current.tape + entry).takeLast(MAX_TAPE_ENTRIES),
            )
        } else {
            val code = result.errorCode ?: MathErrorCode.SYNTAX_ERROR
            val message = result.errorMessage ?: "Invalid expression"
            entry = MathTapeEntry(
                id = entryId,
                expression = raw,
                prettyExpression = pretty,
                value = null,
                formattedValue = message,
                spoken = MathSpeechFormatter.ERROR_SPOKEN,
                errorCode = code,
                errorMessage = message,
                angleMode = current.angleMode,
                createdAtMillis = timestamp,
            )
            _state.value = current.copy(
                input = raw,
                prettyPreview = pretty,
                lastError = message,
                lastErrorCode = code,
                variables = evaluator.variables,
                tape = (current.tape + entry).takeLast(MAX_TAPE_ENTRIES),
            )
        }
        entry
    }

    /** Loads a tape row's expression back into the input for editing/re-running. */
    fun reuseEntry(entryId: Long): String? = synchronized(lock) {
        val entry = _state.value.tape.firstOrNull { it.id == entryId }
        if (entry == null) {
            null
        } else {
            val current = _state.value
            _state.value = current.copy(
                input = entry.expression,
                prettyPreview = MathPrettyFormatter.toUnicode(entry.expression),
                lastError = null,
                lastErrorCode = null,
            )
            entry.expression
        }
    }

    fun clearTape() {
        synchronized(lock) {
            _state.value = _state.value.copy(tape = emptyList())
        }
    }

    fun clearVariables() {
        synchronized(lock) {
            evaluator.clearVariables()
            _state.value = _state.value.copy(variables = emptyMap())
        }
    }

    // ── Converter panel ─────────────────────────────────────────────────────

    fun setConverterCategory(category: UnitCategory): UnitConverterState = synchronized(lock) {
        val current = _state.value
        val defaults = unitConverter.defaultUnits(category)
        val candidate = current.converter.copy(
            category = category,
            fromUnit = defaults.first,
            toUnit = defaults.second,
            result = null,
            formattedResult = "",
            spokenResult = "",
            error = null,
        )
        val converted = evaluateConverterState(candidate, current.lastAnswer)
        _state.value = current.copy(converter = converted)
        converted
    }

    fun setConverterUnits(from: MathUnit, to: MathUnit): UnitConverterState = synchronized(lock) {
        val current = _state.value
        val candidate = current.converter.copy(
            category = from.category,
            fromUnit = from,
            toUnit = to,
            result = null,
            formattedResult = "",
            spokenResult = "",
            error = null,
        )
        val converted = evaluateConverterState(candidate, current.lastAnswer)
        _state.value = current.copy(converter = converted)
        converted
    }

    fun setConverterValue(valueInput: String): UnitConverterState = synchronized(lock) {
        val current = _state.value
        val candidate = current.converter.copy(
            valueInput = valueInput,
            result = null,
            formattedResult = "",
            spokenResult = "",
            error = null,
        )
        val converted = evaluateConverterState(candidate, current.lastAnswer)
        _state.value = current.copy(converter = converted)
        converted
    }

    fun swapConverterUnits(): UnitConverterState = synchronized(lock) {
        val current = _state.value
        val candidate = current.converter.copy(
            fromUnit = current.converter.toUnit,
            toUnit = current.converter.fromUnit,
            result = null,
            formattedResult = "",
            spokenResult = "",
            error = null,
        )
        val converted = evaluateConverterState(candidate, current.lastAnswer)
        _state.value = current.copy(converter = converted)
        converted
    }

    fun convertNow(): UnitConverterState = synchronized(lock) {
        val current = _state.value
        val converted = evaluateConverterState(current.converter, current.lastAnswer)
        _state.value = current.copy(converter = converted)
        converted
    }

    // ── Optics convenience delegates ────────────────────────────────────────

    fun pixelsPerDegree(fovDeg: Double, resolutionPx: Double): Double =
        unitConverter.pixelsPerDegree(fovDeg, resolutionPx)

    fun frameDurationMs(refreshHz: Double): Double =
        unitConverter.frameDurationMs(refreshHz)

    fun nitsToCdPerSquareMeter(nits: Double): Double =
        unitConverter.nitsToCdPerSquareMeter(nits)

    fun cdPerSquareMeterToNits(cdPerSquareMeter: Double): Double =
        unitConverter.cdPerSquareMeterToNits(cdPerSquareMeter)

    fun decibelsToLinear(db: Double): Double =
        unitConverter.decibelsToLinear(db)

    fun linearToDecibels(linear: Double): Double =
        unitConverter.linearToDecibels(linear)

    // ── Reset ───────────────────────────────────────────────────────────────

    /** Clears tape, variables, input, `ans`, angle mode, and converter state. */
    fun reset() {
        synchronized(lock) {
            evaluator.clearVariables()
            evaluator.angleMode = defaultAngleMode
            nextEntryId = 1L
            val base = MathWorkbenchState(angleMode = defaultAngleMode)
            val converter = evaluateConverterState(base.converter, null)
            _state.value = base.copy(converter = converter)
        }
    }

    private fun externalVariables(lastAnswer: Double?): Map<String, Double> =
        if (lastAnswer != null) mapOf("ans" to lastAnswer) else emptyMap()

    private fun unitPairError(from: MathUnit, to: MathUnit): String? =
        try {
            unitConverter.convert(1.0, from, to)
            null
        } catch (error: UnitConversionException) {
            error.message ?: "Conversion failed"
        }

    private fun evaluateConverterState(
        candidate: UnitConverterState,
        lastAnswer: Double?,
    ): UnitConverterState {
        val raw = candidate.valueInput.trim()
        if (raw.isEmpty()) {
            return candidate.copy(
                result = null,
                formattedResult = "",
                spokenResult = "",
                error = unitPairError(candidate.fromUnit, candidate.toUnit),
            )
        }
        val parsed = evaluator.evaluateResult(
            expression = raw,
            variables = externalVariables(lastAnswer),
            angleMode = evaluator.angleMode,
        )
        val value = parsed.value
        if (!parsed.isSuccess || value == null) {
            return candidate.copy(
                result = null,
                formattedResult = "",
                spokenResult = "",
                error = parsed.errorMessage ?: "Invalid value",
            )
        }
        return try {
            val converted = unitConverter.convert(value, candidate.fromUnit, candidate.toUnit)
            val formatted = MathExpressionEvaluator.formatNumber(converted)
            val spoken = MathSpeechFormatter.spokenResult(
                value = converted,
                unitLabel = candidate.toUnit.spokenLabelFor(converted),
            )
            candidate.copy(
                result = converted,
                formattedResult = formatted,
                spokenResult = spoken,
                error = null,
            )
        } catch (error: UnitConversionException) {
            candidate.copy(
                result = null,
                formattedResult = "",
                spokenResult = "",
                error = error.message ?: "Conversion failed",
            )
        }
    }

    companion object {
        const val MAX_TAPE_ENTRIES: Int = 200
    }
}
