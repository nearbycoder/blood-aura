package com.bloodaura.neutts.prosody

import kotlin.math.pow
import kotlin.math.round

private val PROSODY_WHITESPACE_REGEX = Regex("""\s+""")

/**
 * Sample rate used by the NeuTTS Mini 1 runtime and by all pause PCM generated here.
 */
const val NEUTTS_PROSODY_SAMPLE_RATE_HZ: Int = 24_000

/** Exact sample count for a silence of [durationMs] milliseconds at 24 kHz. */
fun pauseSampleCountAt24kHz(durationMs: Int): Int {
    if (durationMs <= 0) return 0
    val samples = (durationMs.toLong() * NEUTTS_PROSODY_SAMPLE_RATE_HZ.toLong()) / 1000L
    return samples.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** A single ordered piece of a compiled prosody speech plan. */
sealed interface ProsodySegment

/**
 * Text to synthesize at a given speech rate and linear gain.
 *
 * [speechRate] is clamped to `0.5..2.0`; [gainLinear] is a linear multiplier
 * (1.0 = unity, values above 1.0 amplify).
 */
data class SpeakSegment(
    val text: String,
    val speechRate: Float = 1.0f,
    val gainLinear: Float = 1.0f,
    val languageHint: String = "en",
) : ProsodySegment

/**
 * Silence between speech segments. [sampleCountAt24kHz] is exactly
 * `durationMs * 24000 / 1000` (24 samples per millisecond).
 */
data class PauseSegment(
    val durationMs: Int,
    val sampleCountAt24kHz: Int = pauseSampleCountAt24kHz(durationMs),
) : ProsodySegment

/**
 * Ordered result of compiling SSML-Lite + Markdown text for NeuTTS Mini 1.
 *
 * Segments are never reordered; adjacent [SpeakSegment]s with identical style
 * are not merged, but empty speech is dropped.
 */
data class ProsodySpeechPlan(
    val segments: List<ProsodySegment>,
) {
    /** True when there is nothing to synthesize or pause on. */
    fun isEmpty(): Boolean = segments.isEmpty()

    /**
     * Deterministic duration estimate: exact pause durations plus a
     * word-count-based speech estimate (`300 ms / word / speechRate`).
     */
    fun estimateDurationMs(): Long {
        var totalMs = 0L
        for (segment in segments) {
            when (segment) {
                is PauseSegment -> {
                    totalMs += segment.durationMs.coerceAtLeast(0).toLong()
                }
                is SpeakSegment -> {
                    val words = segment.text
                        .trim()
                        .split(PROSODY_WHITESPACE_REGEX)
                        .count { it.isNotEmpty() }
                    if (words > 0) {
                        val rate = segment.speechRate.coerceIn(
                            NeuTtsProsodyProcessor.MIN_SPEECH_RATE,
                            NeuTtsProsodyProcessor.MAX_SPEECH_RATE,
                        )
                        val ms = round(words * SPEECH_MS_PER_WORD / rate.toDouble())
                            .toLong()
                            .coerceAtLeast(1L)
                        totalMs += ms
                    }
                }
            }
        }
        return totalMs
    }

    /** Builds a zero-filled 24 kHz mono float PCM buffer for a pause. */
    fun renderPausePcm24kHz(durationMs: Int): FloatArray =
        NeuTtsProsodyProcessor.renderPausePcm24kHz(durationMs)

    private companion object {
        const val SPEECH_MS_PER_WORD: Double = 300.0
    }
}

/**
 * Pure-Kotlin SSML-Lite prosody compiler, pause generator and Markdown/text
 * normalizer for NeuTTS Mini 1. No Android or DOM/XML dependency is used, so it
 * is safe in JVM unit tests and can run on any thread.
 *
 * Supported markup:
 *  - `<break time="350ms|1.2s|1m"/>` and `<break strength="weak|medium|strong"/>`
 *  - `<prosody rate="0.5..2.0" volume="+2dB|-3dB|0.8|80%">...</prosody>`
 *  - `<emphasis level="strong|moderate|reduced">...</emphasis>`
 *  - `<say-as interpret-as="digits|characters|date|time|currency|ordinal">...</say-as>`
 *
 * Malformed or unknown markup never throws: known tags fall back to safe
 * defaults, unknown tags are dropped (their text content is kept), and broken
 * angle-bracket fragments are preserved as literal text.
 */
class NeuTtsProsodyProcessor(
    private val defaultLanguageHint: String = "en",
) {

    /**
     * Compiles [input] into an ordered [ProsodySpeechPlan]. Markdown/ChatGPT
     * decoration is stripped before SSML is parsed.
     */
    fun compile(
        input: String,
        languageHint: String = defaultLanguageHint,
    ): ProsodySpeechPlan {
        val cleaned = stripMarkdown(input)
        val segments = ArrayList<ProsodySegment>()
        val stack = ArrayList<StyleFrame>()
        stack.add(StyleFrame(1.0f, 1.0f, null, null))

        val buffer = StringBuilder()
        var bufferStyle = stack[0].style

        fun flushBuffer() {
            if (buffer.isEmpty()) return
            val raw = buffer.toString()
            buffer.setLength(0)
            val spoken = normalizeForSpeech(raw, bufferStyle.sayAs)
            if (spoken.isNotBlank()) {
                segments.add(
                    SpeakSegment(
                        text = spoken,
                        speechRate = bufferStyle.rate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE),
                        gainLinear = bufferStyle.gain.coerceIn(0.0f, MAX_GAIN),
                        languageHint = languageHint.ifBlank { "en" },
                    ),
                )
            }
        }

        fun appendText(chunk: String) {
            if (chunk.isEmpty()) return
            val currentStyle = stack.last().style
            if (buffer.isNotEmpty() && currentStyle != bufferStyle) {
                flushBuffer()
            }
            if (buffer.isEmpty()) {
                bufferStyle = currentStyle
            }
            buffer.append(chunk)
        }

        var index = 0
        val length = cleaned.length
        while (index < length) {
            val ch = cleaned[index]
            if (ch != '<') {
                val nextTag = cleaned.indexOf('<', index)
                val end = if (nextTag < 0) length else nextTag
                appendText(cleaned.substring(index, end))
                index = end
                continue
            }
            val close = cleaned.indexOf('>', index + 1)
            if (close < 0) {
                // Unterminated tag: keep the remainder as literal speech.
                appendText(cleaned.substring(index))
                break
            }
            val rawTag = cleaned.substring(index + 1, close)
            index = close + 1
            when (val token = parseTag(rawTag)) {
                is ParsedTag.Literal -> appendText(token.text)
                is ParsedTag.Close -> {
                    if (token.name == TAG_PROSODY ||
                        token.name == TAG_EMPHASIS ||
                        token.name == TAG_SAY_AS
                    ) {
                        var matchIndex = -1
                        for (i in stack.indices.reversed()) {
                            if (stack[i].tag == token.name) {
                                matchIndex = i
                                break
                            }
                        }
                        if (matchIndex > 0) {
                            while (stack.size > matchIndex) {
                                stack.removeAt(stack.size - 1)
                            }
                        }
                    }
                }
                is ParsedTag.Open -> {
                    when (token.name) {
                        TAG_BREAK -> {
                            flushBuffer()
                            val durationMs = parseBreakDurationMs(token.attrs)
                            segments.add(PauseSegment(durationMs))
                        }
                        TAG_PROSODY -> {
                            if (!token.selfClosing) {
                                val parent = stack.last()
                                val rateFactor = parseRateFactor(token.attrs[ATTR_RATE]) ?: 1.0f
                                val gainFactor = parseGainFactor(token.attrs[ATTR_VOLUME]) ?: 1.0f
                                val newStyle = parent.style.copy(
                                    rate = (parent.style.rate * rateFactor)
                                        .coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE),
                                    gain = (parent.style.gain * gainFactor)
                                        .coerceIn(0.0f, MAX_GAIN),
                                )
                                stack.add(StyleFrame(newStyle.rate, newStyle.gain, newStyle.sayAs, TAG_PROSODY))
                            }
                        }
                        TAG_EMPHASIS -> {
                            if (!token.selfClosing) {
                                val parent = stack.last()
                                val level = token.attrs[ATTR_LEVEL]?.trim()?.lowercase()
                                    ?: "moderate"
                                val (rateFactor, gainFactor) = emphasisShaping(level)
                                val newStyle = parent.style.copy(
                                    rate = (parent.style.rate * rateFactor)
                                        .coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE),
                                    gain = (parent.style.gain * gainFactor)
                                        .coerceIn(0.0f, MAX_GAIN),
                                )
                                stack.add(StyleFrame(newStyle.rate, newStyle.gain, newStyle.sayAs, TAG_EMPHASIS))
                            }
                        }
                        TAG_SAY_AS -> {
                            if (!token.selfClosing) {
                                val parent = stack.last()
                                val interpret = token.attrs[ATTR_INTERPRET_AS]?.trim()?.lowercase()
                                val mode = if (interpret in SUPPORTED_SAY_AS) {
                                    interpret
                                } else {
                                    parent.style.sayAs
                                }
                                val newStyle = parent.style.copy(sayAs = mode)
                                stack.add(StyleFrame(newStyle.rate, newStyle.gain, newStyle.sayAs, TAG_SAY_AS))
                            }
                        }
                        else -> {
                            // Unknown tags (e.g. <speak>, <p>, HTML leftovers) are dropped; content remains.
                        }
                    }
                }
            }
        }
        flushBuffer()

        return ProsodySpeechPlan(segments)
    }

    /** Alias for [compile] for callers that prefer "process" naming. */
    fun process(
        input: String,
        languageHint: String = defaultLanguageHint,
    ): ProsodySpeechPlan = compile(input, languageHint)

    // ------------------------------------------------------------ Markdown/URL/emoji stripping

    /**
     * Strips ChatGPT/Markdown decoration so output sounds natural through TTS:
     * code fences, inline backticks, emphasis markers, headings, bullets,
     * blockquotes, tables, links, bare URLs, e-mail addresses and emojis.
     */
    fun stripMarkdown(input: String): String {
        if (input.isEmpty()) return ""
        var text = input.replace("\r\n", "\n").replace('\r', '\n')

        // Fenced code blocks are not spoken.
        text = FENCED_CODE_REGEX.replace(text, " ")

        // Line-oriented cleanup: stray fences, horizontal rules, tables, headings, quotes, bullets.
        val lines = text.split('\n')
        val cleanedLines = ArrayList<String>(lines.size)
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) continue
            if (trimmed.isNotEmpty() && HORIZONTAL_RULE_REGEX.matches(trimmed)) continue
            if (trimmed.isNotEmpty() && TABLE_SEPARATOR_REGEX.matches(trimmed)) continue
            var current = HEADING_PREFIX_REGEX.replace(line, "")
            current = BLOCKQUOTE_PREFIX_REGEX.replace(current, "")
            current = BULLET_PREFIX_REGEX.replace(current, "")
            cleanedLines.add(current)
        }
        text = cleanedLines.joinToString(" ")

        // Markdown images and links: keep visible label, drop target URL.
        text = IMAGE_REGEX.replace(text) { match -> match.groupValues[1] }
        text = LINK_REGEX.replace(text) { match -> match.groupValues[1] }

        // Inline code markers and emphasis markers.
        text = text.replace("`", "")
        text = text.replace("**", "")
        text = text.replace("__", "")
        text = text.replace("~~", "")
        text = text.replace("*", "")
        text = text.replace("_", " ")

        // Tables: pipes become spacing.
        text = text.replace("|", " ")

        // Bare URLs and e-mail addresses are spoken naturally.
        text = URL_REGEX.replace(text) { match -> speakUrl(match.value) }
        text = EMAIL_REGEX.replace(text) { match -> speakEmail(match.value) }

        // Emoji and pictographs.
        text = stripEmojis(text)

        return WHITESPACE_REGEX.replace(text, " ").trim()
    }

    // ------------------------------------------------------------ Text normalization

    /**
     * Normalizes TTS-hostile tokens into natural spoken text while keeping
     * ordinary numbers readable (e.g. `120Hz` -> `120 hertz`,
     * `$49.99` -> `forty-nine dollars and ninety-nine cents`,
     * `14:30` -> `2:30 PM`, `3rd` -> `third`, `1920x1200` -> `1920 by 1200`).
     */
    fun normalizeText(input: String): String {
        if (input.isBlank()) return ""
        var text = input

        text = CURRENCY_REGEX.replace(text) { match ->
            expandCurrencyMatch(match)
        }
        text = TIME_REGEX.replace(text) { match ->
            expandTime(match.value)
        }
        text = RESOLUTION_REGEX.replace(text) { match ->
            "${match.groupValues[1]} by ${match.groupValues[2]}"
        }
        text = ORDINAL_REGEX.replace(text) { match ->
            val number = match.groupValues[1].replace(",", "").toLongOrNull()
            if (number == null) match.value else ordinalWords(number)
        }
        text = PERCENT_REGEX.replace(text) { match ->
            "${match.groupValues[1]} percent"
        }
        text = UNIT_REGEX.replace(text) { match ->
            val number = match.groupValues[1]
            val unit = match.groupValues[2]
            val spokenUnit = UNIT_WORDS[unit] ?: unit
            "$number $spokenUnit"
        }

        text = text.replace("&", " and ")
        text = text.replace(Regex("[\\u2014\\u2013]"), ", ")
        return WHITESPACE_REGEX.replace(text, " ").trim()
    }

    // ------------------------------------------------------------ Internal: SSML parsing helpers

    private data class Style(
        val rate: Float,
        val gain: Float,
        val sayAs: String?,
    )

    private data class StyleFrame(
        val rate: Float,
        val gain: Float,
        val sayAs: String?,
        val tag: String?,
    ) {
        val style: Style get() = Style(rate, gain, sayAs)
    }

    private sealed interface ParsedTag {
        data class Open(
            val name: String,
            val attrs: Map<String, String>,
            val selfClosing: Boolean,
        ) : ParsedTag

        data class Close(val name: String) : ParsedTag
        data class Literal(val text: String) : ParsedTag
    }

    private fun parseTag(rawTag: String): ParsedTag {
        val trimmed = rawTag.trim()
        if (trimmed.isEmpty()) return ParsedTag.Literal("<>")

        val isClosing = trimmed.startsWith("/")
        var body = if (isClosing) trimmed.substring(1).trim() else trimmed
        var selfClosing = false
        if (!isClosing && body.endsWith("/")) {
            selfClosing = true
            body = body.dropLast(1).trimEnd()
        }
        if (body.isEmpty()) return ParsedTag.Literal("<$rawTag>")

        val nameMatch = TAG_NAME_REGEX.find(body)
            ?: return ParsedTag.Literal("<$rawTag>")
        if (nameMatch.range.first != 0) return ParsedTag.Literal("<$rawTag>")
        val name = nameMatch.value.lowercase()
        val remainder = body.substring(nameMatch.range.last + 1)

        if (isClosing) {
            if (remainder.isNotBlank()) return ParsedTag.Literal("<$rawTag>")
            return ParsedTag.Close(name)
        }

        if (remainder.isNotEmpty() && !remainder[0].isWhitespace()) {
            return ParsedTag.Literal("<$rawTag>")
        }

        val attrs = LinkedHashMap<String, String>()
        for (match in ATTRIBUTE_REGEX.findAll(remainder)) {
            val key = match.groupValues[1].lowercase()
            val doubleQuoted = match.groups[2]?.value
            val singleQuoted = match.groups[3]?.value
            val unquoted = match.groups[4]?.value
            attrs[key] = doubleQuoted ?: singleQuoted ?: unquoted ?: ""
        }
        return ParsedTag.Open(name, attrs, selfClosing)
    }

    private fun parseBreakDurationMs(attrs: Map<String, String>): Int {
        val timeRaw = attrs[ATTR_TIME]?.trim()
        if (!timeRaw.isNullOrEmpty()) {
            val parsed = parseDurationMs(timeRaw)
            if (parsed != null) return parsed
        }
        val strength = attrs[ATTR_STRENGTH]?.trim()?.lowercase()
        return when (strength) {
            "none" -> 0
            "x-weak" -> 100
            "weak" -> WEAK_BREAK_MS
            "medium" -> MEDIUM_BREAK_MS
            "strong" -> STRONG_BREAK_MS
            "x-strong" -> 1_200
            else -> DEFAULT_BREAK_MS
        }
    }

    private fun parseDurationMs(raw: String): Int? {
        val match = DURATION_REGEX.matchEntire(raw) ?: return null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < 0.0) return null
        val unit = match.groupValues[2].lowercase()
        val multiplierMs = when (unit) {
            "", "ms" -> 1.0
            "s" -> 1_000.0
            "m" -> 60_000.0
            else -> return null
        }
        val ms = round(value * multiplierMs)
        if (!ms.isFinite()) return null
        return ms.coerceIn(0.0, MAX_BREAK_MS.toDouble()).toInt()
    }

    private fun parseRateFactor(raw: String?): Float? {
        val token = raw?.trim()?.lowercase().orEmpty()
        if (token.isEmpty()) return null
        val value = when (token) {
            "x-slow" -> 0.5f
            "slow" -> 0.8f
            "medium" -> 1.0f
            "fast" -> 1.25f
            "x-fast" -> 1.75f
            else -> {
                val withoutX = token.removeSuffix("x")
                if (withoutX.endsWith("%")) {
                    withoutX.dropLast(1).toFloatOrNull()?.div(100f)
                } else {
                    withoutX.toFloatOrNull()
                }
            }
        }
        return value?.takeIf { it.isFinite() && it > 0f }
    }

    private fun parseGainFactor(raw: String?): Float? {
        val token = raw?.trim()?.lowercase().orEmpty()
        if (token.isEmpty()) return null
        val dbMatch = DB_REGEX.matchEntire(token)
        if (dbMatch != null) {
            val db = dbMatch.groupValues[1].toDoubleOrNull() ?: return null
            if (!db.isFinite()) return null
            val linear = 10.0.pow(db / 20.0)
            return if (linear.isFinite()) {
                linear.toFloat().coerceIn(0.0f, MAX_GAIN)
            } else {
                null
            }
        }
        if (token.endsWith("%")) {
            val percent = token.dropLast(1).toFloatOrNull() ?: return null
            if (!percent.isFinite()) return null
            return (percent / 100f).coerceIn(0.0f, MAX_GAIN)
        }
        val linear = token.removeSuffix("x").toFloatOrNull() ?: return null
        if (!linear.isFinite() || linear < 0f) return null
        return linear.coerceIn(0.0f, MAX_GAIN)
    }

    private fun emphasisShaping(level: String): Pair<Float, Float> = when (level) {
        "strong" -> 0.94f to 1.18f
        "reduced" -> 1.06f to 0.85f
        // moderate (and unknown-level fallback) is a subtle lift.
        else -> 0.97f to 1.06f
    }

    // ------------------------------------------------------------ Internal: say-as + normalization

    private fun normalizeForSpeech(raw: String, sayAs: String?): String {
        var text = raw
        if (sayAs != null) {
            text = applySayAs(text, sayAs)
        }
        return normalizeText(text)
    }

    private fun applySayAs(raw: String, mode: String): String = when (mode) {
        "digits" -> expandDigits(raw)
        "characters" -> expandCharacters(raw)
        "date" -> expandDate(raw)
        "time" -> expandTime(raw.trim())
        "currency" -> expandCurrencyText(raw)
        "ordinal" -> expandOrdinalText(raw)
        else -> raw
    }

    private fun expandDigits(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val tokens = ArrayList<String>()
        var hasDigit = false
        for (index in trimmed.indices) {
            val ch = trimmed[index]
            when {
                ch in '0'..'9' -> {
                    tokens.add(DIGIT_WORDS[ch - '0'])
                    hasDigit = true
                }
                ch == '.' && index > 0 && index < trimmed.lastIndex &&
                    trimmed[index - 1].isDigit() && trimmed[index + 1].isDigit() -> {
                    tokens.add("point")
                }
            }
        }
        return if (hasDigit) tokens.joinToString(" ") else trimmed
    }

    private fun expandCharacters(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val tokens = ArrayList<String>()
        for (ch in trimmed) {
            when {
                ch in '0'..'9' -> tokens.add(DIGIT_WORDS[ch - '0'])
                ch.isLetter() -> tokens.add(ch.lowercaseChar().toString())
                ch == '&' -> tokens.add("and")
                ch == '+' -> tokens.add("plus")
                ch == '-' -> tokens.add("minus")
                ch == '%' -> tokens.add("percent")
            }
        }
        return if (tokens.isEmpty()) trimmed else tokens.joinToString(" ")
    }

    private fun expandDate(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed

        ISO_DATE_REGEX.matchEntire(trimmed)?.let { match ->
            val year = match.groupValues[1].toIntOrNull()
            val month = match.groupValues[2].toIntOrNull()
            val day = match.groupValues[3].toIntOrNull()
            if (year != null && month != null && day != null && month in 1..12 && day in 1..31) {
                return "${MONTH_NAMES[month - 1]} ${ordinalWords(day.toLong())}, ${yearWords(year)}"
            }
        }

        SLASH_DATE_REGEX.matchEntire(trimmed)?.let { match ->
            val month = match.groupValues[1].toIntOrNull()
            val day = match.groupValues[2].toIntOrNull()
            val yearRaw = match.groupValues[3]
            if (month != null && day != null && month in 1..12 && day in 1..31) {
                val dayPart = "${MONTH_NAMES[month - 1]} ${ordinalWords(day.toLong())}"
                if (yearRaw.isEmpty()) return dayPart
                val year = yearRaw.toIntOrNull() ?: return dayPart
                val fullYear = when {
                    yearRaw.length <= 2 -> if (year <= 29) 2000 + year else 1900 + year
                    else -> year
                }
                return "$dayPart, ${yearWords(fullYear)}"
            }
        }
        return trimmed
    }

    private fun expandTime(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val match = TIME_FULL_REGEX.matchEntire(trimmed) ?: return trimmed
        val hour = match.groupValues[1].toIntOrNull() ?: return trimmed
        val minute = match.groupValues[2].toIntOrNull() ?: return trimmed
        val secondRaw = match.groupValues[3]
        val second = if (secondRaw.isEmpty()) null else secondRaw.toIntOrNull()
        val suffixRaw = match.groupValues[4]

        if (minute !in 0..59) return trimmed
        if (second != null && second !in 0..59) return trimmed
        if (secondRaw.isNotEmpty() && second == null) return trimmed

        val suffix: String
        if (suffixRaw.isNotEmpty()) {
            if (hour !in 1..12) return trimmed
            suffix = if (suffixRaw.startsWith("a", ignoreCase = true)) "AM" else "PM"
        } else {
            if (hour !in 0..23) return trimmed
            suffix = if (hour < 12) "AM" else "PM"
        }

        val hour12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        val minutePart = minute.toString().padStart(2, '0')
        val base = if (second != null) {
            "$hour12:$minutePart:${second.toString().padStart(2, '0')}"
        } else {
            "$hour12:$minutePart"
        }
        return "$base $suffix"
    }

    private fun expandCurrencyText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.contains('$')) {
            return CURRENCY_REGEX.replace(trimmed) { match -> expandCurrencyMatch(match) }
        }
        val plain = PLAIN_AMOUNT_REGEX.matchEntire(trimmed) ?: return trimmed
        val dollars = plain.groupValues[1].replace(",", "").toLongOrNull() ?: return trimmed
        val centsPart = plain.groupValues[2]
        val cents = when (centsPart.length) {
            0 -> 0
            1 -> (centsPart.toIntOrNull() ?: 0) * 10
            else -> centsPart.take(2).toIntOrNull() ?: 0
        }
        return currencyWords(dollars, cents, negative = false)
    }

    private fun expandCurrencyMatch(match: MatchResult): String {
        val leadingMinus = match.groupValues[1] == "-"
        val innerMinus = match.groupValues[2] == "-"
        val dollars = match.groupValues[3].replace(",", "").toLongOrNull() ?: return match.value
        val centsRaw = match.groupValues[4]
        val cents = when (centsRaw.length) {
            0 -> 0
            1 -> (centsRaw.toIntOrNull() ?: 0) * 10
            else -> centsRaw.take(2).toIntOrNull() ?: 0
        }
        return currencyWords(dollars, cents, negative = leadingMinus || innerMinus)
    }

    private fun currencyWords(dollars: Long, cents: Int, negative: Boolean): String {
        val parts = ArrayList<String>(2)
        if (dollars > 0L || cents == 0) {
            parts.add(numberToWords(dollars) + if (dollars == 1L) " dollar" else " dollars")
        }
        if (cents > 0) {
            parts.add(numberToWords(cents.toLong()) + if (cents == 1) " cent" else " cents")
        }
        val joined = if (parts.size == 2) {
            "${parts[0]} and ${parts[1]}"
        } else {
            parts.joinToString(" ")
        }
        return if (negative) "minus $joined" else joined
    }

    private fun expandOrdinalText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        SUFFIXED_ORDINAL_FULL_REGEX.matchEntire(trimmed)?.let { match ->
            val number = match.groupValues[1].replace(",", "").toLongOrNull()
            if (number != null) return ordinalWords(number)
        }
        if (trimmed.all { it in '0'..'9' }) {
            val number = trimmed.toLongOrNull()
            if (number != null) return ordinalWords(number)
        }
        return trimmed
    }

    // ------------------------------------------------------------ Internal: number words

    private fun numberToWords(value: Long): String {
        if (value == 0L) return "zero"
        if (value < 0L) {
            if (value == Long.MIN_VALUE) return "minus ${Long.MAX_VALUE}"
            return "minus ${numberToWords(-value)}"
        }
        val scales = arrayOf("", " thousand", " million", " billion", " trillion")
        val parts = ArrayList<String>(scales.size)
        var remaining = value
        var scaleIndex = 0
        while (remaining > 0L && scaleIndex < scales.size) {
            val chunk = (remaining % 1000L).toInt()
            if (chunk != 0) {
                parts.add(0, chunkToWords(chunk) + scales[scaleIndex])
            }
            remaining /= 1000L
            scaleIndex++
        }
        if (remaining > 0L) return value.toString()
        return parts.joinToString(" ")
    }

    private fun chunkToWords(chunk: Int): String {
        var value = chunk
        val parts = ArrayList<String>(3)
        if (value >= 100) {
            parts.add("${ONES_WORDS[value / 100]} hundred")
            value %= 100
        }
        if (value >= 20) {
            val tens = TENS_WORDS[value / 10]
            val ones = value % 10
            if (ones != 0) {
                parts.add("$tens-${ONES_WORDS[ones]}")
            } else {
                parts.add(tens)
            }
        } else if (value > 0) {
            parts.add(ONES_WORDS[value])
        }
        return parts.joinToString(" ")
    }

    private fun ordinalWords(value: Long): String {
        val words = numberToWords(value)
        var splitIndex = -1
        for (i in words.indices.reversed()) {
            val ch = words[i]
            if (ch == ' ' || ch == '-') {
                splitIndex = i
                break
            }
        }
        val head = if (splitIndex >= 0) words.substring(0, splitIndex + 1) else ""
        val last = if (splitIndex >= 0) words.substring(splitIndex + 1) else words
        return head + ordinalizeWord(last)
    }

    private fun ordinalizeWord(word: String): String = when (word) {
        "zero" -> "zeroth"
        "one" -> "first"
        "two" -> "second"
        "three" -> "third"
        "four" -> "fourth"
        "five" -> "fifth"
        "six" -> "sixth"
        "seven" -> "seventh"
        "eight" -> "eighth"
        "nine" -> "ninth"
        "ten" -> "tenth"
        "eleven" -> "eleventh"
        "twelve" -> "twelfth"
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen" -> "${word}th"
        "twenty" -> "twentieth"
        "thirty" -> "thirtieth"
        "forty" -> "fortieth"
        "fifty" -> "fiftieth"
        "sixty" -> "sixtieth"
        "seventy" -> "seventieth"
        "eighty" -> "eightieth"
        "ninety" -> "ninetieth"
        "hundred" -> "hundredth"
        "thousand" -> "thousandth"
        "million" -> "millionth"
        "billion" -> "billionth"
        "trillion" -> "trillionth"
        else -> "${word}th"
    }

    private fun yearWords(year: Int): String {
        if (year < 0) return numberToWords(year.toLong())
        if (year < 1000) return numberToWords(year.toLong())
        if (year in 2000..2009) {
            return if (year == 2000) "two thousand" else "two thousand ${ONES_WORDS[year - 2000]}"
        }
        if (year in 1000..9999) {
            val high = year / 100
            val low = year % 100
            val highWords = numberToWords(high.toLong())
            return when {
                low == 0 -> if (year == 2000) "two thousand" else "$highWords hundred"
                low < 10 -> "$highWords oh ${numberToWords(low.toLong())}"
                else -> "$highWords ${numberToWords(low.toLong())}"
            }
        }
        return numberToWords(year.toLong())
    }

    // ------------------------------------------------------------ Internal: URL/e-mail/emoji

    private fun speakUrl(raw: String): String {
        var url = raw.trim()
        var trailing = ""
        while (url.isNotEmpty() && url.last() in ".,;:!?") {
            trailing = url.last() + trailing
            url = url.dropLast(1)
        }
        var rest = url
        rest = rest.replace(Regex("(?i)^https?://"), "")
        rest = rest.replace(Regex("(?i)^www\\."), "")

        val hostEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val hostPort = if (hostEnd >= 0) rest.substring(0, hostEnd) else rest
        val pathPart = if (hostEnd >= 0) rest.substring(hostEnd) else ""
        val host = hostPort.substringBefore(':')
        val port = if (hostPort.contains(':')) hostPort.substringAfter(':') else ""

        val words = ArrayList<String>()
        val hostWords = host.split('.').filter { it.isNotBlank() }.joinToString(" dot ")
        if (hostWords.isNotBlank()) words.add(hostWords)
        if (port.isNotBlank()) words.add("port $port")
        if (pathPart.startsWith("/")) {
            val pathOnly = pathPart.substringBefore('?').substringBefore('#')
            val segments = pathOnly.split('/').filter { it.isNotBlank() }
            if (segments.isNotEmpty()) {
                words.add("slash")
                words.addAll(segments)
            }
        }
        val spoken = words.joinToString(" ")
        return spoken + trailing
    }

    private fun speakEmail(raw: String): String {
        val parts = raw.trim().split('@', limit = 2)
        if (parts.size != 2) return raw
        val local = parts[0].split('.').filter { it.isNotBlank() }.joinToString(" dot ")
        val domain = parts[1].split('.').filter { it.isNotBlank() }.joinToString(" dot ")
        return "$local at $domain"
    }

    private fun stripEmojis(text: String): String {
        if (text.isEmpty()) return text
        val builder = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            if (isEmojiCodePoint(codePoint)) {
                if (builder.isNotEmpty() && builder[builder.length - 1] != ' ') {
                    builder.append(' ')
                }
            } else {
                builder.appendCodePoint(codePoint)
            }
            i += Character.charCount(codePoint)
        }
        return builder.toString()
    }

    private fun isEmojiCodePoint(codePoint: Int): Boolean = when (codePoint) {
        in 0x1F000..0x1FAFF,
        in 0x1F1E6..0x1F1FF,
        in 0x2600..0x27BF,
        in 0x2B00..0x2BFF,
        in 0x2300..0x23FF,
        in 0xFE00..0xFE0F,
        in 0xE0020..0xE007F,
        0x200D,
        0x20E3,
        0x3030,
        0x303D,
        0x3297,
        0x3299,
        0x00A9,
        0x00AE,
        0x2122,
        0x2139 -> true
        else -> false
    }

    companion object {
        const val SAMPLE_RATE_HZ: Int = NEUTTS_PROSODY_SAMPLE_RATE_HZ

        const val MIN_SPEECH_RATE: Float = 0.5f
        const val MAX_SPEECH_RATE: Float = 2.0f
        const val MAX_GAIN: Float = 4.0f

        const val DEFAULT_BREAK_MS: Int = 400
        const val WEAK_BREAK_MS: Int = 200
        const val MEDIUM_BREAK_MS: Int = 400
        const val STRONG_BREAK_MS: Int = 800
        const val MAX_BREAK_MS: Int = 30_000

        /** Exact number of 24 kHz samples in [durationMs] ms of silence. */
        @JvmStatic
        fun samplesForDurationMs(durationMs: Int): Int = pauseSampleCountAt24kHz(durationMs)

        /**
         * Renders [durationMs] of digital silence as mono float PCM at 24 kHz.
         * Every sample is exactly `0f`. Non-positive durations yield an empty array.
         */
        @JvmStatic
        fun renderPausePcm24kHz(durationMs: Int): FloatArray =
            FloatArray(samplesForDurationMs(durationMs))

        private const val TAG_BREAK = "break"
        private const val TAG_PROSODY = "prosody"
        private const val TAG_EMPHASIS = "emphasis"
        private const val TAG_SAY_AS = "say-as"

        private const val ATTR_TIME = "time"
        private const val ATTR_STRENGTH = "strength"
        private const val ATTR_RATE = "rate"
        private const val ATTR_VOLUME = "volume"
        private const val ATTR_LEVEL = "level"
        private const val ATTR_INTERPRET_AS = "interpret-as"

        private val SUPPORTED_SAY_AS = setOf(
            "digits",
            "characters",
            "date",
            "time",
            "currency",
            "ordinal",
        )

        private val TAG_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9-]*")
        private val ATTRIBUTE_REGEX = Regex(
            """([A-Za-z_][A-Za-z0-9_:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'<>`]+))""",
        )
        private val DURATION_REGEX = Regex("""^(\d+(?:\.\d+)?)\s*(ms|s|m|)$""", RegexOption.IGNORE_CASE)
        private val DB_REGEX = Regex("""^([+-]?\d+(?:\.\d+)?)\s*db$""", RegexOption.IGNORE_CASE)

        private val WHITESPACE_REGEX = Regex("""\s+""")

        private val FENCED_CODE_REGEX = Regex("""(?s)```[\s\S]*?```|~~~[\s\S]*?~~~""")
        private val HORIZONTAL_RULE_REGEX = Regex("""(?:[-*_]\s*){3,}""")
        private val TABLE_SEPARATOR_REGEX = Regex("""^\|?\s*:?-{2,}:?\s*(?:\|\s*:?-{2,}:?\s*)*\|?$""")
        private val HEADING_PREFIX_REGEX = Regex("""^\s{0,3}#{1,6}\s+""")
        private val BLOCKQUOTE_PREFIX_REGEX = Regex("""^(?:\s{0,3}>\s?)+""")
        private val BULLET_PREFIX_REGEX = Regex("""^\s*(?:[-*+•▪◦]|\d+[.)])\s+""")
        private val IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(([^)]*)\)""")
        private val LINK_REGEX = Regex("""\[([^\]]*)\]\(([^)]*)\)""")
        private val URL_REGEX = Regex("""(?i)\b(?:https?://|www\.)[^\s<>()\[\]"']+""")
        private val EMAIL_REGEX = Regex("""(?i)\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b""")

        private val CURRENCY_REGEX = Regex(
            """(?<![\p{L}\d])(-?)\$\s*(-?)(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?""",
        )
        private val PLAIN_AMOUNT_REGEX = Regex("""^(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?$""")
        private val TIME_REGEX = Regex(
            """(?<![\d:])([01]?\d|2[0-3]):([0-5]\d)(?::([0-5]\d))?(?![\d:])(?!\s*[APap]\.?[Mm]\b)""",
        )
        private val TIME_FULL_REGEX = Regex(
            """^(\d{1,2}):(\d{2})(?::(\d{2}))?(?:\s*([APap]\.?[Mm]\.?))?$""",
        )
        private val RESOLUTION_REGEX = Regex("""(?<![\p{L}\d])(\d+)\s*[xX×]\s*(\d+)(?![\p{L}\d])""")
        private val ORDINAL_REGEX = Regex(
            """(?<![\p{L}\d])(\d{1,3}(?:,\d{3})+|\d+)(st|nd|rd|th)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val SUFFIXED_ORDINAL_FULL_REGEX = Regex(
            """^(\d{1,3}(?:,\d{3})+|\d+)(?:st|nd|rd|th)$""",
            RegexOption.IGNORE_CASE,
        )
        private val PERCENT_REGEX = Regex("""(\d+(?:\.\d+)?)\s*%""")
        private val UNIT_REGEX = Regex(
            """(?<![\p{L}\d.])(\d+(?:\.\d+)?)\s*(mAh|Gbps|Mbps|bps|GHz|MHz|kHz|Hz|ms|fps|dB|GB|MB|KB|TB|km|cm|mm|kg|mg|ml|px|°C|°F|°|W|V|min|hr|sec|s)(?![\p{L}])""",
        )
        private val ISO_DATE_REGEX = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})$""")
        private val SLASH_DATE_REGEX = Regex("""^(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?$""")

        private val DIGIT_WORDS = arrayOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        )
        private val ONES_WORDS = arrayOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen",
        )
        private val TENS_WORDS = arrayOf(
            "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
        )
        private val MONTH_NAMES = arrayOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December",
        )
        private val UNIT_WORDS = mapOf(
            "mAh" to "milliamp hours",
            "Gbps" to "gigabits per second",
            "Mbps" to "megabits per second",
            "bps" to "bits per second",
            "GHz" to "gigahertz",
            "MHz" to "megahertz",
            "kHz" to "kilohertz",
            "Hz" to "hertz",
            "ms" to "milliseconds",
            "fps" to "frames per second",
            "dB" to "decibels",
            "GB" to "gigabytes",
            "MB" to "megabytes",
            "KB" to "kilobytes",
            "TB" to "terabytes",
            "km" to "kilometers",
            "cm" to "centimeters",
            "mm" to "millimeters",
            "kg" to "kilograms",
            "mg" to "milligrams",
            "ml" to "milliliters",
            "px" to "pixels",
            "°C" to "degrees Celsius",
            "°F" to "degrees Fahrenheit",
            "°" to "degrees",
            "W" to "watts",
            "V" to "volts",
            "min" to "minutes",
            "hr" to "hours",
            "sec" to "seconds",
            "s" to "seconds",
        )
    }
}
