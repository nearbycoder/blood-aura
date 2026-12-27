package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.ArrayDeque
import java.util.Locale
import java.util.regex.PatternSyntaxException
import kotlin.math.roundToLong

// ── Public models ───────────────────────────────────────────────────────────

/** Android logcat priority levels, ordered from least to most severe. */
enum class LogSeverity(
    val code: Char,
    val priority: Int,
    val label: String,
) {
    VERBOSE('V', 0, "VERBOSE"),
    DEBUG('D', 1, "DEBUG"),
    INFO('I', 2, "INFO"),
    WARN('W', 3, "WARN"),
    ERROR('E', 4, "ERROR"),
    ASSERT('A', 5, "ASSERT"),
    ;

    companion object {
        /** Parses logcat letters, JSON level names, and common severity aliases. */
        fun fromToken(raw: String?): LogSeverity? {
            val token = raw?.trim()?.uppercase(Locale.US) ?: return null
            if (token.isEmpty()) return null
            return when (token) {
                "V", "VERBOSE", "TRACE" -> VERBOSE
                "D", "DEBUG", "FINE" -> DEBUG
                "I", "INFO", "INFORMATION" -> INFO
                "W", "WARN", "WARNING" -> WARN
                "E", "ERROR", "ERR", "SEVERE" -> ERROR
                "A", "ASSERT", "F", "FATAL", "FTL" -> ASSERT
                else -> null
            }
        }
    }
}

/** Which wire/line shape a parsed log entry came from. */
enum class LogLineFormat {
    THREADTIME,
    JSON,
    PLAIN,
}

/** How a [LogFilter.query] should be interpreted. */
enum class LogQueryMode {
    SUBSTRING,
    REGEX,
}

/** Supported filtered export encodings. */
enum class LogExportFormat {
    PLAIN_TEXT,
    JSONL,
}

/** A single normalized log entry. [raw] is always the untouched source line. */
data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val severity: LogSeverity,
    val tag: String,
    val message: String,
    val pid: Int? = null,
    val tid: Int? = null,
    val raw: String = message,
    val format: LogLineFormat = LogLineFormat.PLAIN,
    val exceptionClass: String? = null,
    val topFrame: String? = null,
    val stackTrace: String? = null,
    val fields: Map<String, String> = emptyMap(),
) {
    /** True for ERROR and ASSERT entries. */
    val isError: Boolean
        get() = severity.priority >= LogSeverity.ERROR.priority
}

/** Cleanly extracted JVM/Kotlin exception header and top stack frame. */
data class ExceptionSignature(
    val className: String,
    val topFrame: String? = null,
    val detail: String? = null,
)

/** Declarative log filter applied to the live buffer and to exports. */
data class LogFilter(
    val minSeverity: LogSeverity = LogSeverity.VERBOSE,
    val maxSeverity: LogSeverity = LogSeverity.ASSERT,
    val includeTags: Set<String> = emptySet(),
    val excludeTags: Set<String> = emptySet(),
    val pid: Int? = null,
    val tid: Int? = null,
    val query: String = "",
    val queryMode: LogQueryMode = LogQueryMode.SUBSTRING,
) {
    val hasActiveCriteria: Boolean
        get() = minSeverity != LogSeverity.VERBOSE ||
            maxSeverity != LogSeverity.ASSERT ||
            includeTags.isNotEmpty() ||
            excludeTags.isNotEmpty() ||
            pid != null ||
            tid != null ||
            query.isNotEmpty()

    companion object {
        val NONE: LogFilter = LogFilter()
    }
}

/** Cumulative grouping of repeating ERROR/ASSERT signatures. */
data class ErrorCluster(
    val signature: String,
    val count: Int,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val sampleMessage: String,
    val exceptionClass: String? = null,
    val topFrame: String? = null,
)

/** Raised when [count] errors land inside a sliding [windowMs] interval. */
data class ErrorBurstAlert(
    val count: Int,
    val threshold: Int,
    val windowMs: Long,
    val windowStartMs: Long,
    val detectedAtMs: Long,
    val signatures: List<String> = emptyList(),
)

/** Immutable snapshot of a bookmarked log entry. */
data class LogBookmark(
    val id: Long,
    val entryId: Long,
    val label: String,
    val createdAtMs: Long,
    val timestampMs: Long,
    val severity: LogSeverity,
    val tag: String,
    val message: String,
    val raw: String,
)

/** Render-ready snapshot of the analyzer's visible log view and anomalies. */
data class LogStreamState(
    val entries: List<LogEntry> = emptyList(),
    val filter: LogFilter = LogFilter.NONE,
    val clusters: List<ErrorCluster> = emptyList(),
    val burstAlerts: List<ErrorBurstAlert> = emptyList(),
    val bookmarks: List<LogBookmark> = emptyList(),
    val totalIngested: Long = 0L,
    val totalDropped: Long = 0L,
    val bufferedCount: Int = 0,
    val errorCount: Int = 0,
    val totalErrorCount: Long = 0L,
    val queryError: String? = null,
    val lastIngestedAtMs: Long = 0L,
) {
    val filteredCount: Int
        get() = entries.size

    val hasActiveFilter: Boolean
        get() = filter.hasActiveCriteria

    val hasEntries: Boolean
        get() = entries.isNotEmpty()
}

// ── Multi-format parser ─────────────────────────────────────────────────────

/**
 * Zero-dependency parser for Android `logcat -v threadtime`, single-line
 * structured JSON logs, and arbitrary plain fallback lines. Parsing never
 * throws on malformed input.
 */
object LogLineParser {
    const val TAG_PLAIN: String = "Plain"
    const val TAG_JSON: String = "JSON"
    const val TAG_UNKNOWN: String = "unknown"

    private const val EPOCH_SECONDS_MIN: Long = 1_000_000_000L
    private const val EPOCH_MILLIS_MIN: Long = 100_000_000_000L
    private const val EPOCH_SECONDS_MIN_D: Double = 1_000_000_000.0
    private const val EPOCH_MILLIS_MIN_D: Double = 100_000_000_000.0

    private val THREADTIME_REGEX = Regex(
        "^\\s*(\\d{2})-(\\d{2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3})\\s+" +
            "(\\d+)\\s+(\\d+)\\s+([VDIWEAF])\\s+(.*?)\\s*:\\s?(.*)$"
    )
    private val STACK_FRAME_REGEX = Regex("^\\s*at\\s+(.+?)\\s*$")
    private val QUALIFIED_EXCEPTION_REGEX = Regex(
        "^((?:[A-Za-z_$][A-Za-z0-9_$]*\\.)+[A-Z][A-Za-z0-9_$]*)(?:\\s*:\\s*(.*))?$"
    )
    private val SIMPLE_EXCEPTION_REGEX = Regex(
        "^((?:[A-Za-z_$][A-Za-z0-9_$]*\\.)*[A-Z][A-Za-z0-9_$]*(?:Exception|Error|Throwable)|" +
            "Exception|Error|Throwable)(?:\\s*:\\s*(.*))?$"
    )

    private val TS_KEYS = arrayOf("ts", "timestamp", "time", "@timestamp", "epochMs")
    private val LEVEL_KEYS = arrayOf("level", "severity", "lvl", "priority")
    private val TAG_KEYS = arrayOf("tag", "logger", "loggerName", "component")
    private val MSG_KEYS = arrayOf("msg", "message", "text")
    private val PID_KEYS = arrayOf("pid", "processId", "process")
    private val TID_KEYS = arrayOf("tid", "threadId", "thread")
    private val STACK_KEYS = arrayOf("stack", "stackTrace", "stack_trace", "trace", "throwable")
    private val CORE_JSON_KEYS = setOf(
        "ts", "timestamp", "time", "@timestamp", "epochMs",
        "level", "severity", "lvl", "priority",
        "tag", "logger", "loggerName", "component",
        "msg", "message", "text",
        "pid", "processId", "process",
        "tid", "threadId", "thread",
        "stack", "stackTrace", "stack_trace", "trace", "throwable",
        "exception", "exceptionClass", "topFrame", "format", "raw",
    )

    /**
     * Parses one raw line without ever throwing. When the line has no own
     * timestamp, [fallbackTimestampMs] is used (the analyzer supplies its
     * clock; logcat's missing year is derived from the same instant).
     */
    fun parse(line: String, fallbackTimestampMs: Long = 0L): LogEntry {
        val jsonEntry = parseJson(line, fallbackTimestampMs)
        if (jsonEntry != null) return jsonEntry
        val threadtimeEntry = parseThreadTime(line, fallbackTimestampMs)
        if (threadtimeEntry != null) return threadtimeEntry
        return parsePlain(line, fallbackTimestampMs)
    }

    /** Parses a single-line JSON log object, or returns null if it is not one. */
    fun parseJson(line: String, fallbackTimestampMs: Long = 0L): LogEntry? {
        val trimmed = line.trim()
        if (trimmed.length < 2 || !trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        val obj = MiniJson.parseObjectOrNull(trimmed) ?: return null
        val timestampMs = parseJsonTimestamp(firstJsonValue(obj, TS_KEYS), fallbackTimestampMs)
        val severity = LogSeverity.fromToken(jsonString(obj, LEVEL_KEYS)) ?: LogSeverity.INFO
        val tag = jsonString(obj, TAG_KEYS)?.trim()?.takeIf { it.isNotEmpty() } ?: TAG_JSON
        val rawMessage = firstJsonValue(obj, MSG_KEYS)
        val message = when (rawMessage) {
            null -> ""
            is String -> rawMessage
            is Long -> rawMessage.toString()
            is Double -> if (rawMessage % 1.0 == 0.0) rawMessage.toLong().toString() else rawMessage.toString()
            is Boolean -> rawMessage.toString()
            else -> rawMessage.toString()
        }
        val pid = parseJsonInt(firstJsonValue(obj, PID_KEYS))?.takeIf { it >= 0 }
        val tid = parseJsonInt(firstJsonValue(obj, TID_KEYS))?.takeIf { it >= 0 }
        val stackParts = ArrayList<String>()
        for (key in STACK_KEYS) {
            val part = jsonScalarText(obj[key])
            if (!part.isNullOrBlank()) stackParts.add(part)
        }
        val stackTrace = if (stackParts.isEmpty()) null else stackParts.joinToString("\n")
        val exceptionField = jsonScalarText(obj["exception"])?.takeIf { it.isNotBlank() }
        val exceptionTextParts = ArrayList<String>()
        if (message.isNotBlank()) exceptionTextParts.add(message)
        if (stackTrace != null) exceptionTextParts.add(stackTrace)
        if (exceptionField != null) exceptionTextParts.add(exceptionField)
        val signature = extractException(exceptionTextParts.joinToString("\n"))
        val exceptionClass = signature?.className
            ?: jsonScalarText(obj["exceptionClass"])?.trim()?.takeIf { it.isNotEmpty() }
        val topFrame = signature?.topFrame
            ?: jsonScalarText(obj["topFrame"])?.trim()?.takeIf { it.isNotEmpty() }
        val extras = LinkedHashMap<String, String>()
        for ((key, value) in obj) {
            if (key in CORE_JSON_KEYS) continue
            val scalar = jsonScalarText(value) ?: continue
            extras[key] = scalar
        }
        return LogEntry(
            id = 0L,
            timestampMs = timestampMs,
            severity = severity,
            tag = tag,
            message = message,
            pid = pid,
            tid = tid,
            raw = line,
            format = LogLineFormat.JSON,
            exceptionClass = exceptionClass,
            topFrame = topFrame,
            stackTrace = stackTrace,
            fields = extras,
        )
    }

    /**
     * Extracts the exception class, optional detail, and the first `at ...`
     * stack frame from a message and/or stack trace. Returns null when no
     * JVM/Kotlin exception header can be identified.
     */
    fun extractException(message: String, stackTrace: String? = null): ExceptionSignature? {
        val combined = if (stackTrace.isNullOrBlank()) message else message + "\n" + stackTrace
        if (combined.isBlank()) return null
        var className: String? = null
        var detail: String? = null
        var topFrame: String? = null
        for (rawLine in combined.split('\n')) {
            val line = rawLine.trimEnd('\r')
            if (topFrame == null) {
                val frameMatch = STACK_FRAME_REGEX.matchEntire(line)
                if (frameMatch != null) {
                    topFrame = frameMatch.groupValues[1].trim()
                    continue
                }
            }
            if (className == null) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("at ")) continue
                val candidate = normalizeExceptionHeaderLine(trimmed)
                val qualified = QUALIFIED_EXCEPTION_REGEX.matchEntire(candidate)
                val simple = if (qualified == null) SIMPLE_EXCEPTION_REGEX.matchEntire(candidate) else null
                val match = qualified ?: simple
                if (match != null) {
                    className = match.groupValues[1].trim()
                    val parsedDetail = match.groupValues.getOrNull(2)?.trim()
                    if (!parsedDetail.isNullOrEmpty()) detail = parsedDetail
                }
            }
            if (className != null && topFrame != null) break
        }
        val resolvedClass = className ?: return null
        return ExceptionSignature(resolvedClass, topFrame, detail)
    }

    /** Parses an Android `logcat -v threadtime` line, or returns null. */
    fun parseThreadTime(line: String, fallbackTimestampMs: Long = 0L): LogEntry? {
        val match = THREADTIME_REGEX.matchEntire(line) ?: return null
        val values = match.groupValues
        val month = values[1].toIntOrNull() ?: return null
        val day = values[2].toIntOrNull() ?: return null
        val hour = values[3].toIntOrNull() ?: return null
        val minute = values[4].toIntOrNull() ?: return null
        val second = values[5].toIntOrNull() ?: return null
        val millis = values[6].toIntOrNull() ?: return null
        val pid = values[7].toIntOrNull()
        val tid = values[8].toIntOrNull()
        val severity = LogSeverity.fromToken(values[9]) ?: LogSeverity.INFO
        val tag = values[10].trim().ifEmpty { TAG_UNKNOWN }
        val message = values[11]
        val baseInstant = if (fallbackTimestampMs > 0L) {
            Instant.ofEpochMilli(fallbackTimestampMs)
        } else {
            Instant.now()
        }
        val year = baseInstant.atZone(ZoneOffset.UTC).year
        val timestampMs = try {
            LocalDateTime.of(year, month, day, hour, minute, second, millis * 1_000_000)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        } catch (ignored: RuntimeException) {
            fallbackTimestampMs
        }
        val signature = extractException(message)
        return LogEntry(
            id = 0L,
            timestampMs = timestampMs,
            severity = severity,
            tag = tag,
            message = message,
            pid = pid,
            tid = tid,
            raw = line,
            format = LogLineFormat.THREADTIME,
            exceptionClass = signature?.className,
            topFrame = signature?.topFrame,
        )
    }

    /** Wraps any line in a plain fallback entry without ever throwing. */
    fun parsePlain(line: String, fallbackTimestampMs: Long = 0L): LogEntry {
        val signature = extractException(line)
        return LogEntry(
            id = 0L,
            timestampMs = fallbackTimestampMs,
            severity = LogSeverity.INFO,
            tag = TAG_PLAIN,
            message = line,
            pid = null,
            tid = null,
            raw = line,
            format = LogLineFormat.PLAIN,
            exceptionClass = signature?.className,
            topFrame = signature?.topFrame,
        )
    }

    private fun normalizeExceptionHeaderLine(rawLine: String): String {
        var text = rawLine.trim()
        var changed = true
        while (changed) {
            changed = false
            if (text.startsWith("Caused by:")) {
                text = text.substring("Caused by:".length).trim()
                changed = true
            } else if (text.startsWith("Suppressed:")) {
                text = text.substring("Suppressed:".length).trim()
                changed = true
            } else if (text.startsWith("Exception in thread")) {
                val firstQuote = text.indexOf('"')
                val secondQuote = if (firstQuote >= 0) text.indexOf('"', firstQuote + 1) else -1
                if (secondQuote >= 0) {
                    text = text.substring(secondQuote + 1).trim()
                    changed = true
                }
            }
        }
        val slash = text.indexOf('/')
        if (slash > 0) {
            val prefix = text.substring(0, slash)
            val suffix = text.substring(slash + 1)
            val moduleLike = prefix.isNotEmpty() && prefix.all {
                it.isLetterOrDigit() || it == '.' || it == '_' || it == '-'
            }
            if (moduleLike && suffix.contains('.')) text = suffix
        }
        return text
    }

    private fun parseJsonTimestamp(value: Any?, fallback: Long): Long {
        return when (value) {
            is Long -> when {
                value <= 0L -> fallback
                value >= EPOCH_SECONDS_MIN && value < EPOCH_MILLIS_MIN -> value * 1_000L
                else -> value
            }
            is Int -> when {
                value <= 0 -> fallback
                value.toLong() >= EPOCH_SECONDS_MIN -> value.toLong() * 1_000L
                else -> value.toLong()
            }
            is Double -> {
                if (!value.isFinite() || value <= 0.0) {
                    fallback
                } else if (value >= EPOCH_SECONDS_MIN_D && value < EPOCH_MILLIS_MIN_D) {
                    (value * 1_000.0).roundToLong()
                } else {
                    value.roundToLong()
                }
            }
            is String -> {
                val trimmed = value.trim()
                if (trimmed.isEmpty()) {
                    fallback
                } else {
                    val numeric = trimmed.toDoubleOrNull()
                    if (numeric != null && numeric.isFinite() && numeric > 0.0) {
                        if (numeric >= EPOCH_SECONDS_MIN_D && numeric < EPOCH_MILLIS_MIN_D) {
                            (numeric * 1_000.0).roundToLong()
                        } else {
                            numeric.roundToLong()
                        }
                    } else {
                        parseIsoTimestamp(trimmed) ?: fallback
                    }
                }
            }
            else -> fallback
        }
    }

    private fun parseIsoTimestamp(raw: String): Long? {
        val normalized = if (raw.length > 10 && raw[10] == ' ') {
            raw.substring(0, 10) + "T" + raw.substring(11)
        } else {
            raw
        }
        try {
            return Instant.parse(normalized).toEpochMilli()
        } catch (ignored: DateTimeParseException) {
            // Try the next representation.
        }
        try {
            return OffsetDateTime.parse(normalized).toInstant().toEpochMilli()
        } catch (ignored: DateTimeParseException) {
            // Try the next representation.
        }
        try {
            return LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        } catch (ignored: DateTimeParseException) {
            // Try the next representation.
        }
        try {
            return LocalDate.parse(normalized).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } catch (ignored: DateTimeParseException) {
            // Fall through to null.
        }
        return null
    }

    private fun firstJsonValue(obj: Map<String, Any?>, keys: Array<String>): Any? {
        for (key in keys) {
            if (obj.containsKey(key)) {
                val value = obj[key]
                if (value != null) return value
            }
        }
        return null
    }

    private fun jsonString(obj: Map<String, Any?>, keys: Array<String>): String? {
        for (key in keys) {
            val text = jsonScalarText(obj[key])
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun jsonScalarText(value: Any?): String? {
        return when (value) {
            null -> null
            is String -> value
            is Boolean -> value.toString()
            is Long -> value.toString()
            is Int -> value.toString()
            is Double -> if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
            is Float -> value.toString()
            else -> null
        }
    }

    private fun parseJsonInt(value: Any?): Int? {
        return when (value) {
            is Long -> if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) value.toInt() else null
            is Int -> value
            is Double -> if (value.isFinite() &&
                value >= Int.MIN_VALUE.toDouble() &&
                value <= Int.MAX_VALUE.toDouble()
            ) {
                value.toInt()
            } else {
                null
            }
            is String -> value.trim().toIntOrNull()
            else -> null
        }
    }
}

// ── Minimal JSON reader (keeps the analyzer dependency-free) ────────────────

private class JsonSyntaxException : RuntimeException()

private object MiniJson {
    fun parseObjectOrNull(text: String): Map<String, Any?>? {
        return try {
            val parser = JsonParser(text)
            val value = parser.parseDocument()
            if (value !is Map<*, *>) return null
            val result = LinkedHashMap<String, Any?>()
            for ((key, rawValue) in value) {
                if (key is String) result[key] = rawValue
            }
            result
        } catch (ignored: JsonSyntaxException) {
            null
        } catch (ignored: NumberFormatException) {
            null
        }
    }

    private class JsonParser(private val source: String) {
        private var index: Int = 0
        private var depth: Int = 0

        fun parseDocument(): Any? {
            skipWhitespace()
            val value = parseValue()
            skipWhitespace()
            if (index != source.length) fail()
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (index >= source.length) fail()
            return when (val ch = source[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> {
                    expectLiteral("true")
                    true
                }
                'f' -> {
                    expectLiteral("false")
                    false
                }
                'n' -> {
                    expectLiteral("null")
                    null
                }
                '-', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> parseNumber()
                else -> {
                    if (ch.isDigit()) parseNumber() else fail()
                }
            }
        }

        private fun parseObject(): Map<String, Any?> {
            enterDepth()
            index++ // {
            val result = LinkedHashMap<String, Any?>()
            while (true) {
                skipWhitespace()
                if (index >= source.length) fail()
                if (source[index] == '}') {
                    index++
                    break
                }
                if (source[index] != '"') fail()
                val key = parseString()
                skipWhitespace()
                if (index >= source.length || source[index] != ':') fail()
                index++
                val value = parseValue()
                result[key] = value
                skipWhitespace()
                if (index >= source.length) fail()
                when (source[index]) {
                    ',' -> index++
                    '}' -> {
                        index++
                        break
                    }
                    else -> fail()
                }
            }
            depth--
            return result
        }

        private fun parseArray(): List<Any?> {
            enterDepth()
            index++ // [
            val result = ArrayList<Any?>()
            while (true) {
                skipWhitespace()
                if (index >= source.length) fail()
                if (source[index] == ']') {
                    index++
                    break
                }
                result.add(parseValue())
                skipWhitespace()
                if (index >= source.length) fail()
                when (source[index]) {
                    ',' -> index++
                    ']' -> {
                        index++
                        break
                    }
                    else -> fail()
                }
            }
            depth--
            return result
        }

        private fun parseString(): String {
            if (index >= source.length || source[index] != '"') fail()
            index++
            val builder = StringBuilder()
            while (index < source.length) {
                val ch = source[index++]
                when (ch) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        if (index >= source.length) fail()
                        when (val escape = source[index++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                if (index + 4 > source.length) fail()
                                val hex = source.substring(index, index + 4)
                                val code = hex.toIntOrNull(16) ?: fail()
                                builder.append(code.toChar())
                                index += 4
                            }
                            else -> fail()
                        }
                    }
                    else -> {
                        if (ch < ' ') fail()
                        builder.append(ch)
                    }
                }
            }
            fail()
        }

        private fun parseNumber(): Any {
            val start = index
            while (index < source.length) {
                val ch = source[index]
                if (ch.isDigit() || ch == '-' || ch == '+' || ch == '.' || ch == 'e' || ch == 'E') {
                    index++
                } else {
                    break
                }
            }
            if (start == index) fail()
            val token = source.substring(start, index)
            val isInteger = token.indexOf('.') < 0 && token.indexOf('e') < 0 && token.indexOf('E') < 0
            if (isInteger) {
                val longValue = token.toLongOrNull()
                if (longValue != null) return longValue
            }
            return token.toDoubleOrNull() ?: fail()
        }

        private fun expectLiteral(literal: String) {
            if (!source.startsWith(literal, index)) fail()
            index += literal.length
        }

        private fun skipWhitespace() {
            while (index < source.length && source[index].isWhitespace()) index++
        }

        private fun enterDepth() {
            depth++
            if (depth > 64) fail()
        }

        private fun fail(): Nothing = throw JsonSyntaxException()
    }
}

// ── Bounded log store, live filter, anomaly detector ────────────────────────

/**
 * Bounded in-memory logcat / JSON-log stream analyzer.
 *
 * Keeps at most [capacity] entries in a pre-allocated circular buffer, exposes
 * a filtered [StateFlow] view, groups repeating errors into [ErrorCluster]s,
 * and raises [ErrorBurstAlert]s when [burstThreshold] errors arrive inside
 * [burstWindowMs].
 */
class SpatialLogStreamAnalyzer(
    val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = { System.currentTimeMillis() },
    val burstThreshold: Int = DEFAULT_BURST_THRESHOLD,
    val burstWindowMs: Long = DEFAULT_BURST_WINDOW_MS,
    private val maxClusters: Int = DEFAULT_MAX_CLUSTERS,
    private val maxBurstAlerts: Int = DEFAULT_MAX_BURST_ALERTS,
) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
        require(burstThreshold > 0) { "burstThreshold must be > 0" }
        require(burstWindowMs > 0L) { "burstWindowMs must be > 0" }
        require(maxClusters > 0) { "maxClusters must be > 0" }
        require(maxBurstAlerts > 0) { "maxBurstAlerts must be > 0" }
    }

    private data class MutableCluster(
        val signature: String,
        var count: Int,
        var firstSeenMs: Long,
        var lastSeenMs: Long,
        val sampleMessage: String,
        val exceptionClass: String?,
        val topFrame: String?,
    ) {
        fun snapshot(): ErrorCluster = ErrorCluster(
            signature = signature,
            count = count,
            firstSeenMs = firstSeenMs,
            lastSeenMs = lastSeenMs,
            sampleMessage = sampleMessage,
            exceptionClass = exceptionClass,
            topFrame = topFrame,
        )
    }

    private data class ErrorEvent(
        val timestampMs: Long,
        val signature: String,
    )

    private val buffer: Array<LogEntry?> = arrayOfNulls(capacity)
    private var bufferHead: Int = 0
    private var bufferSize: Int = 0
    private var nextEntryId: Long = 1L

    private var currentFilter: LogFilter = LogFilter.NONE
    private var compiledFilter: CompiledFilter = CompiledFilter(currentFilter)
    private val visible: ArrayDeque<LogEntry> = ArrayDeque()

    private val clusterStats: LinkedHashMap<String, MutableCluster> = LinkedHashMap()
    private val errorEvents: MutableList<ErrorEvent> = ArrayList()
    private val alertQueue: ArrayDeque<ErrorBurstAlert> = ArrayDeque()
    private var lastBurstAlertAtMs: Long? = null

    private val bookmarkList: MutableList<LogBookmark> = ArrayList()
    private var nextBookmarkId: Long = 1L

    private var totalIngested: Long = 0L
    private var totalDropped: Long = 0L
    private var bufferedErrorCount: Int = 0
    private var totalErrorCount: Long = 0L
    private var lastIngestedAtMs: Long = 0L

    private val _state: MutableStateFlow<LogStreamState> = MutableStateFlow(buildState())

    /** Live filtered log view, anomaly clusters, burst alerts, and bookmarks. */
    val state: StateFlow<LogStreamState> = _state.asStateFlow()

    /**
     * Parses and appends one raw line. Blank lines are ignored and return
     * null. [receivedAtMs] is used as the fallback timestamp and the logcat
     * year anchor; it defaults to [clock].
     */
    @Synchronized
    fun ingestLine(rawLine: String, receivedAtMs: Long? = null): LogEntry? {
        val now = receivedAtMs ?: clock()
        val stored = ingestInternal(rawLine, now)
        if (stored != null) publish()
        return stored
    }

    /** Parses and appends multiple lines, publishing one coalesced state. */
    @Synchronized
    fun ingestLines(text: String, receivedAtMs: Long? = null): List<LogEntry> {
        val now = receivedAtMs ?: clock()
        val stored = ArrayList<LogEntry>()
        for (line in text.lines()) {
            val entry = ingestInternal(line, now)
            if (entry != null) stored.add(entry)
        }
        if (stored.isNotEmpty()) publish()
        return stored
    }

    /** Replaces the active filter and rebuilds the visible view. */
    @Synchronized
    fun setFilter(filter: LogFilter) {
        currentFilter = filter
        compiledFilter = CompiledFilter(filter)
        rebuildVisible()
        publish()
    }

    @Synchronized
    fun updateFilter(transform: (LogFilter) -> LogFilter) {
        setFilter(transform(currentFilter))
    }

    @Synchronized
    fun clearFilter() {
        setFilter(LogFilter.NONE)
    }

    @Synchronized
    fun setMinSeverity(severity: LogSeverity) {
        updateFilter { it.copy(minSeverity = severity) }
    }

    @Synchronized
    fun setSeverityRange(minSeverity: LogSeverity, maxSeverity: LogSeverity = LogSeverity.ASSERT) {
        updateFilter { it.copy(minSeverity = minSeverity, maxSeverity = maxSeverity) }
    }

    @Synchronized
    fun setTagFilter(includeTags: Set<String>, excludeTags: Set<String> = emptySet()) {
        updateFilter { it.copy(includeTags = includeTags, excludeTags = excludeTags) }
    }

    @Synchronized
    fun setProcessFilter(pid: Int? = null, tid: Int? = null) {
        updateFilter { it.copy(pid = pid, tid = tid) }
    }

    @Synchronized
    fun setQuery(query: String, mode: LogQueryMode = LogQueryMode.SUBSTRING) {
        updateFilter { it.copy(query = query, queryMode = mode) }
    }

    @Synchronized
    fun clearQuery() {
        updateFilter { it.copy(query = "", queryMode = LogQueryMode.SUBSTRING) }
    }

    /**
     * Bookmarks an entry currently in the ring buffer. Bookmarking the same
     * entry twice returns the existing bookmark.
     */
    @Synchronized
    fun bookmark(entryId: Long, label: String = ""): LogBookmark? {
        val existing = bookmarkList.firstOrNull { it.entryId == entryId }
        if (existing != null) return existing
        val entry = findEntry(entryId) ?: return null
        val resolvedLabel = if (label.isBlank()) "${entry.severity.label}/${entry.tag}" else label
        val bookmark = LogBookmark(
            id = nextBookmarkId++,
            entryId = entry.id,
            label = resolvedLabel,
            createdAtMs = clock(),
            timestampMs = entry.timestampMs,
            severity = entry.severity,
            tag = entry.tag,
            message = entry.message,
            raw = entry.raw,
        )
        bookmarkList.add(bookmark)
        while (bookmarkList.size > MAX_BOOKMARKS) bookmarkList.removeAt(0)
        publish()
        return bookmark
    }

    @Synchronized
    fun removeBookmark(bookmarkId: Long): Boolean {
        val before = bookmarkList.size
        bookmarkList.removeAll { it.id == bookmarkId }
        val removed = bookmarkList.size != before
        if (removed) publish()
        return removed
    }

    @Synchronized
    fun clearBookmarks() {
        if (bookmarkList.isEmpty()) return
        bookmarkList.clear()
        publish()
    }

    /** Clears buffered logs, anomalies, bookmarks, and counters; keeps filter. */
    @Synchronized
    fun clear() {
        buffer.fill(null)
        bufferHead = 0
        bufferSize = 0
        nextEntryId = 1L
        visible.clear()
        clusterStats.clear()
        errorEvents.clear()
        alertQueue.clear()
        lastBurstAlertAtMs = null
        bookmarkList.clear()
        nextBookmarkId = 1L
        totalIngested = 0L
        totalDropped = 0L
        bufferedErrorCount = 0
        totalErrorCount = 0L
        lastIngestedAtMs = 0L
        publish()
    }

    /** Exports the currently filtered view as raw lines or JSONL. */
    @Synchronized
    fun exportFiltered(format: LogExportFormat = LogExportFormat.PLAIN_TEXT): String {
        return encodeEntries(visible.toList(), format)
    }

    /** Exports every entry currently retained in the ring buffer. */
    @Synchronized
    fun exportAll(format: LogExportFormat = LogExportFormat.PLAIN_TEXT): String {
        return encodeEntries(ringSnapshot(), format)
    }

    /** Exports retained entries matching an ad-hoc filter without mutating state. */
    @Synchronized
    fun exportWithFilter(
        filter: LogFilter,
        format: LogExportFormat = LogExportFormat.PLAIN_TEXT,
    ): String {
        val matcher = CompiledFilter(filter)
        val entries = ringSnapshot().filter { matcher.matches(it) }
        return encodeEntries(entries, format)
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun ingestInternal(rawLine: String, now: Long): LogEntry? {
        if (rawLine.isBlank()) return null
        val parsed = LogLineParser.parse(rawLine, now)
        val stored = parsed.copy(id = nextEntryId++)
        val evicted = if (bufferSize < capacity) {
            buffer[(bufferHead + bufferSize) % capacity] = stored
            bufferSize++
            null
        } else {
            val old = buffer[bufferHead]
            buffer[bufferHead] = stored
            bufferHead = (bufferHead + 1) % capacity
            old
        }
        if (evicted != null) {
            totalDropped++
            if (evicted.isError) {
                bufferedErrorCount = (bufferedErrorCount - 1).coerceAtLeast(0)
            }
            if (compiledFilter.matches(evicted)) {
                if (visible.peekFirst()?.id == evicted.id) {
                    visible.removeFirst()
                } else {
                    visible.remove(evicted)
                }
            }
        }
        if (compiledFilter.matches(stored)) visible.addLast(stored)
        totalIngested++
        lastIngestedAtMs = stored.timestampMs
        if (stored.isError) {
            bufferedErrorCount++
            totalErrorCount++
            processError(stored)
        }
        return stored
    }

    private fun processError(entry: LogEntry) {
        val signature = buildErrorSignature(entry)
        val timestamp = entry.timestampMs
        val existing = clusterStats[signature]
        if (existing != null) {
            existing.count++
            if (timestamp < existing.firstSeenMs) existing.firstSeenMs = timestamp
            if (timestamp > existing.lastSeenMs) existing.lastSeenMs = timestamp
        } else {
            if (clusterStats.size >= maxClusters) {
                var oldestKey: String? = null
                var oldestTime = Long.MAX_VALUE
                for ((key, cluster) in clusterStats) {
                    if (cluster.lastSeenMs < oldestTime) {
                        oldestTime = cluster.lastSeenMs
                        oldestKey = key
                    }
                }
                if (oldestKey != null) clusterStats.remove(oldestKey)
            }
            clusterStats[signature] = MutableCluster(
                signature = signature,
                count = 1,
                firstSeenMs = timestamp,
                lastSeenMs = timestamp,
                sampleMessage = entry.message,
                exceptionClass = entry.exceptionClass,
                topFrame = entry.topFrame,
            )
        }

        errorEvents.removeAll { event ->
            event.timestampMs > timestamp || timestamp - event.timestampMs > burstWindowMs
        }
        errorEvents.add(ErrorEvent(timestamp, signature))
        if (errorEvents.size >= burstThreshold) {
            val previousAlertAt = lastBurstAlertAtMs
            val cooledDown = previousAlertAt == null || timestamp - previousAlertAt >= burstWindowMs
            if (cooledDown) {
                val counts = LinkedHashMap<String, Int>()
                for (event in errorEvents) {
                    counts[event.signature] = (counts[event.signature] ?: 0) + 1
                }
                val topSignatures = counts.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                    .take(5)
                    .map { it.key }
                val alert = ErrorBurstAlert(
                    count = errorEvents.size,
                    threshold = burstThreshold,
                    windowMs = burstWindowMs,
                    windowStartMs = errorEvents.minOfOrNull { it.timestampMs } ?: timestamp,
                    detectedAtMs = timestamp,
                    signatures = topSignatures,
                )
                alertQueue.addLast(alert)
                while (alertQueue.size > maxBurstAlerts) alertQueue.removeFirst()
                lastBurstAlertAtMs = timestamp
            }
        }
    }

    private fun buildErrorSignature(entry: LogEntry): String {
        val exceptionClass = entry.exceptionClass?.trim()
        if (!exceptionClass.isNullOrEmpty()) {
            val frame = entry.topFrame?.trim().orEmpty()
            return if (frame.isEmpty()) exceptionClass else "$exceptionClass @ $frame"
        }
        val normalized = normalizeSignatureText(entry.message)
        val suffix = if (normalized.isEmpty()) "<empty>" else normalized
        return "${entry.tag}: $suffix"
    }

    private fun normalizeSignatureText(message: String): String {
        var text = message.replace(UUID_REGEX, "<uuid>")
        text = text.replace(HEX_REGEX, "<hex>")
        text = text.replace(NUMBER_REGEX, "<n>")
        text = text.replace(WHITESPACE_REGEX, " ").trim()
        if (text.length > MAX_SIGNATURE_LENGTH) text = text.substring(0, MAX_SIGNATURE_LENGTH)
        return text
    }

    private fun findEntry(entryId: Long): LogEntry? {
        for (offset in 0 until bufferSize) {
            val entry = buffer[(bufferHead + offset) % capacity]
            if (entry != null && entry.id == entryId) return entry
        }
        return null
    }

    private fun ringSnapshot(): List<LogEntry> {
        val result = ArrayList<LogEntry>(bufferSize)
        for (offset in 0 until bufferSize) {
            val entry = buffer[(bufferHead + offset) % capacity]
            if (entry != null) result.add(entry)
        }
        return result
    }

    private fun rebuildVisible() {
        visible.clear()
        for (offset in 0 until bufferSize) {
            val entry = buffer[(bufferHead + offset) % capacity]
            if (entry != null && compiledFilter.matches(entry)) {
                visible.addLast(entry)
            }
        }
    }

    private fun buildState(): LogStreamState {
        val clusters = clusterStats.values
            .map { it.snapshot() }
            .sortedWith(
                compareByDescending<ErrorCluster> { it.count }
                    .thenByDescending { it.lastSeenMs }
                    .thenBy { it.signature }
            )
        return LogStreamState(
            entries = visible.toList(),
            filter = currentFilter,
            clusters = clusters,
            burstAlerts = alertQueue.toList(),
            bookmarks = bookmarkList.toList(),
            totalIngested = totalIngested,
            totalDropped = totalDropped,
            bufferedCount = bufferSize,
            errorCount = bufferedErrorCount,
            totalErrorCount = totalErrorCount,
            queryError = compiledFilter.queryError,
            lastIngestedAtMs = lastIngestedAtMs,
        )
    }

    private fun publish() {
        _state.value = buildState()
    }

    private fun encodeEntries(entries: List<LogEntry>, format: LogExportFormat): String {
        return when (format) {
            LogExportFormat.PLAIN_TEXT -> entries.joinToString("\n") { it.raw }
            LogExportFormat.JSONL -> entries.joinToString("\n") { encodeEntryJson(it) }
        }
    }

    private fun encodeEntryJson(entry: LogEntry): String {
        val builder = StringBuilder()
        builder.append('{')
        builder.append("\"ts\":").append(entry.timestampMs)
        builder.append(",\"level\":\"").append(entry.severity.label).append('"')
        builder.append(",\"tag\":\"").append(escapeJson(entry.tag)).append('"')
        builder.append(",\"msg\":\"").append(escapeJson(entry.message)).append('"')
        val pid = entry.pid
        if (pid != null) builder.append(",\"pid\":").append(pid)
        val tid = entry.tid
        if (tid != null) builder.append(",\"tid\":").append(tid)
        val stack = entry.stackTrace
        if (!stack.isNullOrEmpty()) {
            builder.append(",\"stack\":\"").append(escapeJson(stack)).append('"')
        }
        val exception = entry.exceptionClass
        if (!exception.isNullOrEmpty()) {
            builder.append(",\"exception\":\"").append(escapeJson(exception)).append('"')
        }
        val topFrame = entry.topFrame
        if (!topFrame.isNullOrEmpty()) {
            builder.append(",\"topFrame\":\"").append(escapeJson(topFrame)).append('"')
        }
        builder.append(",\"format\":\"").append(entry.format.name).append('"')
        builder.append(",\"raw\":\"").append(escapeJson(entry.raw)).append('"')
        builder.append('}')
        return builder.toString()
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 5_000
        const val DEFAULT_BURST_THRESHOLD: Int = 10
        const val DEFAULT_BURST_WINDOW_MS: Long = 10_000L
        const val DEFAULT_MAX_CLUSTERS: Int = 256
        const val DEFAULT_MAX_BURST_ALERTS: Int = 20
        private const val MAX_BOOKMARKS: Int = 200
        private const val MAX_SIGNATURE_LENGTH: Int = 240

        private val UUID_REGEX = Regex(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b"
        )
        private val HEX_REGEX = Regex("\\b0[xX][0-9a-fA-F]+\\b")
        private val NUMBER_REGEX = Regex("\\b\\d+(?:\\.\\d+)?\\b")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}

// ── Filter compilation + JSON escaping helpers ──────────────────────────────

private class CompiledFilter(val filter: LogFilter) {
    val queryError: String?
    private val queryRegex: Regex?
    private val includeTagMatchers: List<Regex>
    private val excludeTagMatchers: List<Regex>

    init {
        var compiledRegex: Regex? = null
        var error: String? = null
        if (filter.query.isNotEmpty() && filter.queryMode == LogQueryMode.REGEX) {
            try {
                compiledRegex = Regex(filter.query, RegexOption.IGNORE_CASE)
            } catch (exception: PatternSyntaxException) {
                error = exception.message ?: "Invalid regular expression"
            }
        }
        queryRegex = compiledRegex
        queryError = error
        includeTagMatchers = filter.includeTags
            .filter { it.isNotBlank() }
            .map { compileTagPattern(it.trim()) }
        excludeTagMatchers = filter.excludeTags
            .filter { it.isNotBlank() }
            .map { compileTagPattern(it.trim()) }
    }

    fun matches(entry: LogEntry): Boolean {
        if (entry.severity.priority < filter.minSeverity.priority) return false
        if (entry.severity.priority > filter.maxSeverity.priority) return false
        val pid = filter.pid
        if (pid != null && entry.pid != pid) return false
        val tid = filter.tid
        if (tid != null && entry.tid != tid) return false
        if (includeTagMatchers.isNotEmpty() && includeTagMatchers.none { it.matches(entry.tag) }) return false
        if (excludeTagMatchers.any { it.matches(entry.tag) }) return false
        if (filter.query.isNotEmpty()) {
            if (!matchesQuery(entry)) return false
        }
        return true
    }

    private fun matchesQuery(entry: LogEntry): Boolean {
        val regex = queryRegex
        if (regex != null) {
            return regex.containsMatchIn(entry.raw) ||
                regex.containsMatchIn(entry.tag) ||
                regex.containsMatchIn(entry.message)
        }
        val query = filter.query
        return entry.raw.contains(query, ignoreCase = true) ||
            entry.tag.contains(query, ignoreCase = true) ||
            entry.message.contains(query, ignoreCase = true)
    }

    private fun compileTagPattern(pattern: String): Regex {
        val builder = StringBuilder("^")
        for (ch in pattern) {
            when (ch) {
                '*' -> builder.append(".*")
                '?' -> builder.append('.')
                else -> {
                    val regexSpecial = ch == '\\' || ch == '^' || ch == '$' || ch == '.' ||
                        ch == '|' || ch == '+' || ch == '(' || ch == ')' || ch == '[' ||
                        ch == ']' || ch == '{' || ch == '}'
                    if (regexSpecial) builder.append('\\')
                    builder.append(ch)
                }
            }
        }
        builder.append('$')
        return Regex(builder.toString(), RegexOption.IGNORE_CASE)
    }
}

private fun escapeJson(value: String): String {
    val builder = StringBuilder(value.length + 8)
    for (ch in value) {
        when (ch) {
            '"' -> builder.append("\\\"")
            '\\' -> builder.append("\\\\")
            '\b' -> builder.append("\\b")
            '\u000C' -> builder.append("\\f")
            '\n' -> builder.append("\\n")
            '\r' -> builder.append("\\r")
            '\t' -> builder.append("\\t")
            else -> {
                if (ch < ' ') {
                    builder.append("\\u")
                    builder.append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    builder.append(ch)
                }
            }
        }
    }
    return builder.toString()
}
