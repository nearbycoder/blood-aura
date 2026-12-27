package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToLong

// ── HTTP request model ───────────────────────────────────────────────────────

/** HTTP methods supported by the spatial API workbench. */
@Serializable
enum class HttpVerb {
    GET,
    POST,
    PUT,
    PATCH,
    DELETE,
    HEAD,
    OPTIONS,
}

/** Serializable description of a single REST API request. */
@Serializable
data class ApiRequestSpec(
    val id: String = "",
    val name: String = "",
    val method: HttpVerb = HttpVerb.GET,
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val queryParams: Map<String, String> = emptyMap(),
    val body: String? = null,
    val timeoutMs: Long = 30_000L,
)

/** Named environment profile containing variable substitutions. */
@Serializable
data class ApiEnvironment(
    val id: String = "",
    val name: String = "",
    val variables: Map<String, String> = emptyMap(),
)

/** A named collection of requests plus optional per-request assertions. */
@Serializable
data class ApiCollection(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val variables: Map<String, String> = emptyMap(),
    val requests: List<ApiRequestSpec> = emptyList(),
    val assertions: Map<String, List<ApiAssertion>> = emptyMap(),
)

/** Top-level JSON archive written by `CollectionCodec.encode`. */
@Serializable
data class ApiCollectionArchive(
    val schemaVersion: Int = 1,
    val collections: List<ApiCollection> = emptyList(),
)

// ── Environment variable interpolation ────────────────────────────────────────

/** Result of resolving `{{variable}}` placeholders in a template string. */
data class InterpolationResult(
    val text: String,
    val unresolved: List<String>,
) {
    val hasUnresolved: Boolean get() = unresolved.isNotEmpty()
}

/**
 * Resolves `{{variable}}` placeholders (whitespace inside braces is ignored).
 * Unresolved placeholders are left intact in the output and reported once,
 * in first-seen order, via [InterpolationResult.unresolved].
 */
object EnvironmentInterpolator {
    private val PLACEHOLDER = Regex("\\{\\{\\s*([^{}]+?)\\s*\\}\\}")

    fun interpolate(template: String, variables: Map<String, String>): InterpolationResult {
        if (!template.contains("{{")) {
            return InterpolationResult(template, emptyList())
        }
        val unresolved = LinkedHashSet<String>()
        val resolved = PLACEHOLDER.replace(template) { match ->
            val key = match.groupValues[1].trim()
            val value = variables[key]
            if (value != null) {
                value
            } else {
                unresolved += key
                match.value
            }
        }
        return InterpolationResult(resolved, unresolved.toList())
    }
}

/** A request after variable interpolation, along with any unresolved names. */
data class ResolvedRequest(
    val spec: ApiRequestSpec,
    val unresolvedVariables: List<String>,
    val fullUrl: String,
) {
    val hasUnresolvedVariables: Boolean get() = unresolvedVariables.isNotEmpty()
}

/** Resolves placeholders across URL, headers, query params and body. */
object RequestInterpolator {
    fun resolve(spec: ApiRequestSpec, variables: Map<String, String>): ResolvedRequest {
        val unresolved = LinkedHashSet<String>()

        fun resolveText(template: String): String {
            val result = EnvironmentInterpolator.interpolate(template, variables)
            unresolved += result.unresolved
            return result.text
        }

        val resolvedUrl = resolveText(spec.url)
        val resolvedHeaders = spec.headers.mapValues { (_, value) -> resolveText(value) }
        val resolvedQuery = LinkedHashMap<String, String>()
        for ((key, value) in spec.queryParams) {
            resolvedQuery[resolveText(key)] = resolveText(value)
        }
        val resolvedBody = spec.body?.let { resolveText(it) }
        val resolvedSpec = spec.copy(
            url = resolvedUrl,
            headers = resolvedHeaders,
            queryParams = resolvedQuery,
            body = resolvedBody,
        )
        return ResolvedRequest(
            spec = resolvedSpec,
            unresolvedVariables = unresolved.toList(),
            fullUrl = ApiRequestUrl.build(resolvedSpec),
        )
    }
}

// ── Sensitive header redaction ────────────────────────────────────────────────

/** Redacts credential-bearing headers from logs, history and exports. */
object ApiRedactor {
    const val REDACTED = "[REDACTED]"

    private val SENSITIVE_HEADERS = setOf(
        "authorization",
        "proxy-authorization",
        "x-api-key",
        "cookie",
        "set-cookie",
    )

    fun isSensitiveHeader(name: String): Boolean =
        name.trim().lowercase(Locale.ROOT) in SENSITIVE_HEADERS

    fun redactHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapValues { (name, value) ->
            if (isSensitiveHeader(name)) REDACTED else value
        }

    fun redactRequest(spec: ApiRequestSpec): ApiRequestSpec =
        spec.copy(headers = redactHeaders(spec.headers))

    fun redactCollection(collection: ApiCollection): ApiCollection = collection.copy(
        requests = collection.requests.map { redactRequest(it) },
    )
}

// ── URL assembly helpers ──────────────────────────────────────────────────────

/** Builds a full URL from [ApiRequestSpec.url] and its query params. */
object ApiRequestUrl {
    fun build(spec: ApiRequestSpec): String {
        if (spec.queryParams.isEmpty()) return spec.url
        val query = spec.queryParams.entries.joinToString("&") { (key, value) ->
            "${encodeComponent(key)}=${encodeComponent(value)}"
        }
        return if (spec.url.contains('?')) "${spec.url}&$query" else "${spec.url}?$query"
    }

    /**
     * Splits an inline query string out of [url], returning the base URL and
     * percent-decoded query parameters. Any fragment is discarded.
     */
    fun splitQuery(url: String): Pair<String, Map<String, String>> {
        val hashIndex = url.indexOf('#')
        val withoutFragment = if (hashIndex >= 0) url.substring(0, hashIndex) else url
        val questionIndex = withoutFragment.indexOf('?')
        if (questionIndex < 0) return withoutFragment to emptyMap()
        val base = withoutFragment.substring(0, questionIndex)
        val rawQuery = withoutFragment.substring(questionIndex + 1)
        val params = LinkedHashMap<String, String>()
        if (rawQuery.isNotEmpty()) {
            for (part in rawQuery.split('&')) {
                if (part.isEmpty()) continue
                val equals = part.indexOf('=')
                val key = if (equals >= 0) decodeComponent(part.substring(0, equals)) else decodeComponent(part)
                val value = if (equals >= 0) decodeComponent(part.substring(equals + 1)) else ""
                if (key.isNotEmpty()) {
                    params[key] = value
                }
            }
        }
        return base to params
    }

    internal fun encodeComponent(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
            .replace("%7B", "{")
            .replace("%7D", "}")

    internal fun decodeComponent(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
}

// ── cURL parser & generator ───────────────────────────────────────────────────

/** Raised when a curl command cannot be parsed into an [ApiRequestSpec]. */
class CurlCodecException(message: String) : IllegalArgumentException(message)

/**
 * Bidirectional codec between shell `curl` commands and [ApiRequestSpec].
 *
 * Supported flags: `-X/--request`, `-H/--header`, `-d/--data/--data-raw/
 * --data-binary/--data-ascii/--data-urlencode`, `--json`, `-u/--user`,
 * `-m/--max-time`, `--url`, `-I/--head`, `-A/--user-agent`, `-b/--cookie`,
 * `-e/--referer`, `--compressed`, plus common no-op flags. Handles single
 * quotes, double quotes with escapes, concatenated shell words and backslash
 * line continuations.
 */
object CurlCodec {
    const val DEFAULT_TIMEOUT_MS = 30_000L

    private val LINE_CONTINUATION = Regex("\\\\\\r?\\n")
    private val SAFE_SHELL_WORD = Regex("^[A-Za-z0-9_./:@%+=,+-]+$")

    fun parse(command: String): ApiRequestSpec {
        val normalized = command.replace(LINE_CONTINUATION, "")
        val tokens = tokenize(normalized)
        if (tokens.isEmpty()) {
            throw CurlCodecException("Empty curl command")
        }
        var i = 0
        if (tokens[0].equals("curl", ignoreCase = true) ||
            tokens[0].endsWith("/curl", ignoreCase = true)
        ) {
            i = 1
        }

        val headers = LinkedHashMap<String, String>()
        val queryParams = LinkedHashMap<String, String>()
        val bodyParts = mutableListOf<String>()
        var method: HttpVerb? = null
        var url: String? = null
        var timeoutMs = DEFAULT_TIMEOUT_MS
        var headFlag = false

        fun takeValue(flag: String): String {
            if (i >= tokens.size) {
                throw CurlCodecException("Missing value for $flag")
            }
            return tokens[i].also { i += 1 }
        }

        fun assignUrl(raw: String) {
            if (url != null) return
            val (base, query) = ApiRequestUrl.splitQuery(raw)
            url = base
            queryParams.putAll(query)
        }

        while (i < tokens.size) {
            val token = tokens[i]
            i += 1
            if (token == "--") {
                while (i < tokens.size) {
                    val positional = tokens[i]
                    i += 1
                    if (positional.isNotEmpty()) assignUrl(positional)
                }
                continue
            }
            if (!token.startsWith("-") || token == "-") {
                if (token.isNotEmpty()) assignUrl(token)
                continue
            }

            when {
                token == "-X" || token == "--request" ->
                    method = parseVerb(takeValue(token))
                token.startsWith("--request=") ->
                    method = parseVerb(token.substringAfter("="))
                token.startsWith("-X") && token.length > 2 ->
                    method = parseVerb(token.substring(2))

                token == "-H" || token == "--header" ->
                    addHeaderLine(headers, takeValue(token))
                token.startsWith("--header=") ->
                    addHeaderLine(headers, token.substringAfter("="))
                token.startsWith("-H") && token.length > 2 ->
                    addHeaderLine(headers, token.substring(2))

                token == "-d" || token == "--data" || token == "--data-raw" ||
                    token == "--data-binary" || token == "--data-ascii" ||
                    token == "--data-urlencode" ->
                    bodyParts += takeValue(token)
                token.startsWith("--data=") ->
                    bodyParts += token.substringAfter("=")
                token.startsWith("--data-raw=") ->
                    bodyParts += token.substringAfter("=")
                token.startsWith("--data-binary=") ->
                    bodyParts += token.substringAfter("=")
                token.startsWith("--data-ascii=") ->
                    bodyParts += token.substringAfter("=")
                token.startsWith("--data-urlencode=") ->
                    bodyParts += token.substringAfter("=")
                token == "--json" -> {
                    bodyParts += takeValue(token)
                    putHeader(headers, "Content-Type", "application/json")
                    putHeader(headers, "Accept", "application/json")
                }
                token.startsWith("--json=") -> {
                    bodyParts += token.substringAfter("=")
                    putHeader(headers, "Content-Type", "application/json")
                    putHeader(headers, "Accept", "application/json")
                }

                token == "-u" || token == "--user" ->
                    addBasicAuth(headers, takeValue(token))
                token.startsWith("--user=") ->
                    addBasicAuth(headers, token.substringAfter("="))
                token.startsWith("-u") && token.length > 2 ->
                    addBasicAuth(headers, token.substring(2))

                token == "-m" || token == "--max-time" ->
                    timeoutMs = parseTimeoutSeconds(takeValue(token))
                token.startsWith("--max-time=") ->
                    timeoutMs = parseTimeoutSeconds(token.substringAfter("="))
                token.startsWith("-m") && token.length > 2 ->
                    timeoutMs = parseTimeoutSeconds(token.substring(2))
                token == "--connect-timeout" -> {
                    takeValue(token)
                }
                token.startsWith("--connect-timeout=") -> Unit

                token == "--url" -> assignUrl(takeValue(token))
                token.startsWith("--url=") -> assignUrl(token.substringAfter("="))

                token == "-I" || token == "--head" -> headFlag = true

                token == "-A" || token == "--user-agent" ->
                    putHeader(headers, "User-Agent", takeValue(token))
                token.startsWith("--user-agent=") ->
                    putHeader(headers, "User-Agent", token.substringAfter("="))
                token == "-b" || token == "--cookie" ->
                    putHeader(headers, "Cookie", takeValue(token))
                token.startsWith("--cookie=") ->
                    putHeader(headers, "Cookie", token.substringAfter("="))
                token == "-e" || token == "--referer" ->
                    putHeader(headers, "Referer", takeValue(token))
                token.startsWith("--referer=") ->
                    putHeader(headers, "Referer", token.substringAfter("="))

                // Common curl flags that take no argument.
                token == "--compressed" || token == "-s" || token == "--silent" ||
                    token == "-S" || token == "--show-error" || token == "-L" ||
                    token == "--location" || token == "-k" || token == "--insecure" ||
                    token == "-i" || token == "--include" || token == "-v" ||
                    token == "--verbose" || token == "-f" || token == "--fail" ||
                    token == "-g" || token == "--globoff" || token == "-N" ||
                    token == "--no-buffer" || token == "-#" ||
                    token == "--progress-bar" || token == "--http1.1" ||
                    token == "--http2" -> Unit

                else -> Unit
            }
        }

        val finalUrl = url ?: throw CurlCodecException("Missing URL in curl command")
        val finalMethod = method ?: when {
            headFlag -> HttpVerb.HEAD
            bodyParts.isNotEmpty() -> HttpVerb.POST
            else -> HttpVerb.GET
        }
        val body = if (bodyParts.isEmpty()) null else bodyParts.joinToString("&")
        return ApiRequestSpec(
            id = "curl-import",
            name = defaultRequestName(finalMethod, finalUrl),
            method = finalMethod,
            url = finalUrl,
            headers = headers.toMap(),
            queryParams = queryParams.toMap(),
            body = body,
            timeoutMs = timeoutMs,
        )
    }

    /**
     * Exports [spec] as a single-line shell-escaped `curl` command.
     * Sensitive headers are redacted unless [redactSensitiveHeaders] is false.
     */
    fun generate(spec: ApiRequestSpec, redactSensitiveHeaders: Boolean = true): String {
        val parts = mutableListOf("curl")
        parts += "-X"
        parts += spec.method.name
        parts += shellQuote(ApiRequestUrl.build(spec))
        val headers = if (redactSensitiveHeaders) {
            ApiRedactor.redactHeaders(spec.headers)
        } else {
            spec.headers
        }
        for ((name, value) in headers) {
            parts += "-H"
            parts += shellQuote("$name: $value")
        }
        spec.body?.let { body ->
            if (body.startsWith("@")) {
                parts += "--data-raw"
            } else {
                parts += "-d"
            }
            parts += shellQuote(body)
        }
        if (spec.timeoutMs != DEFAULT_TIMEOUT_MS) {
            parts += "--max-time"
            parts += formatTimeoutSeconds(spec.timeoutMs)
        }
        return parts.joinToString(" ")
    }

    internal fun shellQuote(value: String): String {
        if (value.isNotEmpty() && SAFE_SHELL_WORD.matches(value)) return value
        return "'" + value.replace("'", "'\\''") + "'"
    }

    internal fun tokenize(input: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var started = false
        var index = 0

        fun flush() {
            if (started) {
                tokens += current.toString()
                current.clear()
                started = false
            }
        }

        while (index < input.length) {
            val ch = input[index]
            when {
                ch.isWhitespace() -> {
                    flush()
                    index += 1
                }
                ch == '\'' -> {
                    started = true
                    index += 1
                    val start = index
                    while (index < input.length && input[index] != '\'') index += 1
                    if (index >= input.length) {
                        throw CurlCodecException("Unterminated single quote")
                    }
                    current.append(input, start, index)
                    index += 1
                }
                ch == '"' -> {
                    started = true
                    index += 1
                    while (index < input.length && input[index] != '"') {
                        val inner = input[index]
                        if (inner == '\\' && index + 1 < input.length) {
                            val next = input[index + 1]
                            if (next == '"' || next == '\\' || next == '$' || next == '`') {
                                current.append(next)
                                index += 2
                            } else {
                                current.append(inner)
                                index += 1
                            }
                        } else {
                            current.append(inner)
                            index += 1
                        }
                    }
                    if (index >= input.length) {
                        throw CurlCodecException("Unterminated double quote")
                    }
                    index += 1
                }
                ch == '\\' -> {
                    started = true
                    if (index + 1 < input.length) {
                        current.append(input[index + 1])
                        index += 2
                    } else {
                        current.append(ch)
                        index += 1
                    }
                }
                else -> {
                    started = true
                    current.append(ch)
                    index += 1
                }
            }
        }
        flush()
        return tokens
    }

    private fun parseVerb(raw: String): HttpVerb {
        val normalized = raw.trim().uppercase(Locale.ROOT)
        return HttpVerb.entries.firstOrNull { it.name == normalized }
            ?: throw CurlCodecException("Unsupported HTTP method: $raw")
    }

    private fun parseTimeoutSeconds(raw: String): Long {
        val seconds = raw.trim().toDoubleOrNull()
            ?: throw CurlCodecException("Invalid timeout value: $raw")
        if (seconds.isNaN() || seconds.isInfinite() || seconds < 0.0) {
            throw CurlCodecException("Invalid timeout value: $raw")
        }
        return (seconds * 1000.0).roundToLong()
    }

    private fun formatTimeoutSeconds(timeoutMs: Long): String {
        if (timeoutMs % 1000L == 0L) return (timeoutMs / 1000L).toString()
        return String.format(Locale.ROOT, "%.3f", timeoutMs / 1000.0)
            .trimEnd('0')
            .trimEnd('.')
    }

    private fun addHeaderLine(headers: MutableMap<String, String>, raw: String) {
        val colon = raw.indexOf(':')
        if (colon <= 0) {
            throw CurlCodecException("Invalid header: $raw")
        }
        val name = raw.substring(0, colon).trim()
        if (name.isEmpty()) {
            throw CurlCodecException("Invalid header: $raw")
        }
        val value = raw.substring(colon + 1).trim()
        putHeader(headers, name, value)
    }

    private fun putHeader(headers: MutableMap<String, String>, name: String, value: String) {
        val existingKey = headers.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        if (existingKey != null && existingKey != name) {
            headers.remove(existingKey)
        }
        headers[name] = value
    }

    private fun addBasicAuth(headers: MutableMap<String, String>, raw: String) {
        val credential = if (raw.contains(':')) raw else "$raw:"
        val encoded = Base64.getEncoder()
            .encodeToString(credential.toByteArray(StandardCharsets.UTF_8))
        putHeader(headers, "Authorization", "Basic $encoded")
    }

    private fun defaultRequestName(method: HttpVerb, url: String): String {
        val withoutScheme = url.substringAfter("://", url)
        val host = withoutScheme
            .substringBefore('/')
            .substringBefore('?')
            .ifBlank { withoutScheme }
        return "${method.name} ${host.ifBlank { "request" }}"
    }
}

// ── Response model, inspection & JSON path queries ────────────────────────────

/** Network timing breakdown for a completed request. */
@Serializable
data class ResponseTiming(
    val dnsMs: Long = 0L,
    val tlsMs: Long = 0L,
    val ttfbMs: Long = 0L,
    val totalMs: Long = 0L,
) {
    val contentDownloadMs: Long get() = (totalMs - ttfbMs).coerceAtLeast(0L)
}

/** A raw HTTP response returned by an [ApiHttpExecutor]. */
@Serializable
data class ApiResponse(
    val statusCode: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
    val timing: ResponseTiming = ResponseTiming(),
    val receivedAtMillis: Long = 0L,
) {
    val sizeBytes: Int get() = body.toByteArray(StandardCharsets.UTF_8).size
}

/** Coarse HTTP status family. */
enum class StatusClass(val label: String) {
    INFORMATIONAL("1xx"),
    SUCCESS("2xx"),
    REDIRECTION("3xx"),
    CLIENT_ERROR("4xx"),
    SERVER_ERROR("5xx"),
    UNKNOWN("unknown"),
}

/** Structural view of a response used by the inspector panel. */
data class ResponseInspection(
    val statusCode: Int,
    val statusClass: StatusClass,
    val statusClassLabel: String,
    val sizeBytes: Int,
    val isJson: Boolean,
    val prettyBody: String,
    val timing: ResponseTiming,
    val headers: Map<String, String>,
)

/** Pretty printing, JSON detection, status classification and size metrics. */
object ApiResponseInspector {
    private val prettyJson = Json { prettyPrint = true }

    fun statusClassOf(code: Int): StatusClass = when (code) {
        in 100..199 -> StatusClass.INFORMATIONAL
        in 200..299 -> StatusClass.SUCCESS
        in 300..399 -> StatusClass.REDIRECTION
        in 400..499 -> StatusClass.CLIENT_ERROR
        in 500..599 -> StatusClass.SERVER_ERROR
        else -> StatusClass.UNKNOWN
    }

    fun statusClassLabel(code: Int): String = statusClassOf(code).label

    fun sizeBytes(body: String): Int = body.toByteArray(StandardCharsets.UTF_8).size

    fun isJsonBody(body: String): Boolean {
        if (body.isBlank()) return false
        return runCatching { Json.parseToJsonElement(body) }.isSuccess
    }

    fun prettyPrintJson(body: String): String {
        if (body.isBlank()) return body
        return runCatching {
            val element = Json.parseToJsonElement(body)
            prettyJson.encodeToString(JsonElement.serializer(), element)
        }.getOrDefault(body)
    }

    fun inspect(response: ApiResponse): ResponseInspection {
        val isJson = isJsonBody(response.body)
        val prettyBody = if (isJson) prettyPrintJson(response.body) else response.body
        val statusClass = statusClassOf(response.statusCode)
        return ResponseInspection(
            statusCode = response.statusCode,
            statusClass = statusClass,
            statusClassLabel = statusClass.label,
            sizeBytes = response.sizeBytes,
            isJson = isJson,
            prettyBody = prettyBody,
            timing = response.timing,
            headers = response.headers,
        )
    }
}

/**
 * Simple JSON path extractor supporting dot and bracket notation such as
 * `data.items[0].name`, `$.data.items[-1].name`, and `data['weird key'].value`.
 */
object JsonPathQuery {
    data class Result(
        val found: Boolean,
        val value: String? = null,
        val rawJson: String? = null,
        val error: String? = null,
    )

    private sealed class PathToken {
        data class Field(val name: String) : PathToken()
        data class Index(val index: Int) : PathToken()
    }

    fun extract(jsonBody: String, path: String): Result {
        val root = try {
            Json.parseToJsonElement(jsonBody)
        } catch (t: Throwable) {
            return Result(false, error = "Invalid JSON: ${t.message}")
        }
        val tokens = try {
            tokenize(path)
        } catch (t: Throwable) {
            return Result(false, error = "Invalid JSON path: ${t.message}")
        }
        var current: JsonElement = root
        for (token in tokens) {
            when (token) {
                is PathToken.Field -> {
                    val obj = current as? JsonObject ?: return Result(false)
                    current = obj[token.name] ?: return Result(false)
                }
                is PathToken.Index -> {
                    val array = current as? JsonArray ?: return Result(false)
                    val resolvedIndex = if (token.index < 0) array.size + token.index else token.index
                    if (resolvedIndex !in array.indices) return Result(false)
                    current = array[resolvedIndex]
                }
            }
        }
        val value = when (current) {
            is JsonNull -> "null"
            is JsonPrimitive -> current.content
            else -> current.toString()
        }
        return Result(found = true, value = value, rawJson = current.toString())
    }

    private fun tokenize(path: String): List<PathToken> {
        var trimmed = path.trim()
        if (trimmed.startsWith("$")) {
            trimmed = trimmed.substring(1)
        }
        val tokens = mutableListOf<PathToken>()
        var index = 0
        while (index < trimmed.length) {
            val ch = trimmed[index]
            when {
                ch == '.' -> index += 1
                ch == '[' -> {
                    val close = findClosingBracket(trimmed, index + 1)
                    if (close < 0) {
                        throw IllegalArgumentException("Unclosed bracket")
                    }
                    val inner = trimmed.substring(index + 1, close).trim()
                    if (inner.length >= 2 &&
                        ((inner.startsWith("'") && inner.endsWith("'")) ||
                            (inner.startsWith("\"") && inner.endsWith("\"")))
                    ) {
                        val rawKey = inner.substring(1, inner.length - 1)
                        tokens += PathToken.Field(unescapeKey(rawKey))
                    } else {
                        val arrayIndex = inner.toIntOrNull()
                        if (arrayIndex != null) {
                            tokens += PathToken.Index(arrayIndex)
                        } else {
                            tokens += PathToken.Field(inner)
                        }
                    }
                    index = close + 1
                }
                else -> {
                    val start = index
                    while (index < trimmed.length && trimmed[index] != '.' && trimmed[index] != '[') {
                        index += 1
                    }
                    val field = trimmed.substring(start, index)
                    if (field.isNotEmpty()) {
                        tokens += PathToken.Field(field)
                    }
                }
            }
        }
        return tokens
    }

    private fun findClosingBracket(text: String, start: Int): Int {
        var quote: Char? = null
        var index = start
        while (index < text.length) {
            val ch = text[index]
            if (quote != null) {
                if (ch == '\\' && index + 1 < text.length) {
                    index += 2
                    continue
                }
                if (ch == quote) quote = null
            } else {
                when (ch) {
                    '\'', '"' -> quote = ch
                    ']' -> return index
                }
            }
            index += 1
        }
        return -1
    }

    private fun unescapeKey(raw: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < raw.length) {
            val ch = raw[index]
            if (ch == '\\' && index + 1 < raw.length) {
                out.append(raw[index + 1])
                index += 2
            } else {
                out.append(ch)
                index += 1
            }
        }
        return out.toString()
    }
}

// ── Assertions ────────────────────────────────────────────────────────────────

@Serializable
enum class AssertionType {
    STATUS_EQUALS,
    HEADER_CONTAINS,
    JSON_PATH_EQUALS,
    LATENCY_UNDER_MS,
}

/**
 * Declarative response assertion.
 *
 * - [AssertionType.STATUS_EQUALS]: [expected] is the status code.
 * - [AssertionType.HEADER_CONTAINS]: [target] is the header name, [expected] a substring.
 * - [AssertionType.JSON_PATH_EQUALS]: [target] is the JSON path, [expected] the value.
 * - [AssertionType.LATENCY_UNDER_MS]: [expected] is the threshold in milliseconds.
 */
@Serializable
data class ApiAssertion(
    val id: String = "",
    val type: AssertionType,
    val target: String = "",
    val expected: String = "",
) {
    companion object {
        fun statusEquals(code: Int, id: String = ""): ApiAssertion =
            ApiAssertion(id = id, type = AssertionType.STATUS_EQUALS, expected = code.toString())

        fun headerContains(header: String, substring: String, id: String = ""): ApiAssertion =
            ApiAssertion(id = id, type = AssertionType.HEADER_CONTAINS, target = header, expected = substring)

        fun jsonPathEquals(path: String, expected: String, id: String = ""): ApiAssertion =
            ApiAssertion(id = id, type = AssertionType.JSON_PATH_EQUALS, target = path, expected = expected)

        fun latencyUnderMs(thresholdMs: Long, id: String = ""): ApiAssertion =
            ApiAssertion(id = id, type = AssertionType.LATENCY_UNDER_MS, expected = thresholdMs.toString())
    }
}

data class AssertionResult(
    val assertion: ApiAssertion,
    val passed: Boolean,
    val actual: String?,
    val message: String,
)

/** Evaluates [ApiAssertion]s against an [ApiResponse]. */
object AssertionEvaluator {
    fun evaluate(response: ApiResponse, assertions: List<ApiAssertion>): List<AssertionResult> =
        assertions.map { evaluateOne(response, it) }

    fun evaluateOne(response: ApiResponse, assertion: ApiAssertion): AssertionResult =
        when (assertion.type) {
            AssertionType.STATUS_EQUALS -> evaluateStatus(response, assertion)
            AssertionType.HEADER_CONTAINS -> evaluateHeader(response, assertion)
            AssertionType.JSON_PATH_EQUALS -> evaluateJsonPath(response, assertion)
            AssertionType.LATENCY_UNDER_MS -> evaluateLatency(response, assertion)
        }

    private fun evaluateStatus(response: ApiResponse, assertion: ApiAssertion): AssertionResult {
        val expected = assertion.expected.trim().toIntOrNull()
        val actual = response.statusCode.toString()
        val passed = expected != null && response.statusCode == expected
        val message = if (expected == null) {
            "Invalid expected status code: ${assertion.expected}"
        } else {
            "Expected status $expected but was ${response.statusCode}"
        }
        return AssertionResult(assertion, passed, actual, message)
    }

    private fun evaluateHeader(response: ApiResponse, assertion: ApiAssertion): AssertionResult {
        val headerValue = response.headers.entries
            .firstOrNull { it.key.equals(assertion.target, ignoreCase = true) }
            ?.value
        val passed = headerValue != null && headerValue.contains(assertion.expected)
        val message = when {
            headerValue == null -> "Header '${assertion.target}' was missing"
            passed -> "Header '${assertion.target}' contained '${assertion.expected}'"
            else -> "Header '${assertion.target}' was '$headerValue', expected to contain '${assertion.expected}'"
        }
        return AssertionResult(assertion, passed, headerValue, message)
    }

    private fun evaluateJsonPath(response: ApiResponse, assertion: ApiAssertion): AssertionResult {
        val query = JsonPathQuery.extract(response.body, assertion.target)
        val actual = if (query.found) query.value else null
        val passed = query.found && actual == assertion.expected
        val message = when {
            query.error != null -> query.error
            !query.found -> "JSON path '${assertion.target}' was not found"
            passed -> "JSON path '${assertion.target}' matched '${assertion.expected}'"
            else -> "JSON path '${assertion.target}' was '$actual', expected '${assertion.expected}'"
        }
        return AssertionResult(assertion, passed, actual, message)
    }

    private fun evaluateLatency(response: ApiResponse, assertion: ApiAssertion): AssertionResult {
        val threshold = assertion.expected.trim().toLongOrNull()
        val actual = response.timing.totalMs.toString()
        val passed = threshold != null && response.timing.totalMs < threshold
        val message = if (threshold == null) {
            "Invalid latency threshold: ${assertion.expected}"
        } else {
            "Latency ${response.timing.totalMs}ms must be under ${threshold}ms"
        }
        return AssertionResult(assertion, passed, actual, message)
    }
}

// ── Collections JSON codec ────────────────────────────────────────────────────

internal object ApiWorkbenchJson {
    val compact: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }
    val pretty: Json = Json(from = compact) {
        prettyPrint = true
    }
}

/** Serializes collections to/from JSON, redacting credentials on export by default. */
object CollectionCodec {
    const val SCHEMA_VERSION = 1

    fun encode(
        collections: List<ApiCollection>,
        pretty: Boolean = true,
        redactSensitiveHeaders: Boolean = true,
    ): String {
        val prepared = if (redactSensitiveHeaders) {
            collections.map { ApiRedactor.redactCollection(it) }
        } else {
            collections
        }
        val archive = ApiCollectionArchive(schemaVersion = SCHEMA_VERSION, collections = prepared)
        val json = if (pretty) ApiWorkbenchJson.pretty else ApiWorkbenchJson.compact
        return json.encodeToString(ApiCollectionArchive.serializer(), archive)
    }

    /** Accepts either a full archive object or a bare JSON array of collections. */
    fun decode(jsonText: String): List<ApiCollection> {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Collection JSON is empty")
        }
        try {
            return if (trimmed.startsWith("[")) {
                ApiWorkbenchJson.compact.decodeFromString(
                    ListSerializer(ApiCollection.serializer()),
                    trimmed,
                )
            } else {
                ApiWorkbenchJson.compact
                    .decodeFromString(ApiCollectionArchive.serializer(), trimmed)
                    .collections
            }
        } catch (t: Throwable) {
            throw IllegalArgumentException("Invalid collection JSON: ${t.message}", t)
        }
    }
}

// ── Execution sink, history & workbench state ─────────────────────────────────

/** Pluggable transport sink that turns a resolved request into a response. */
fun interface ApiHttpExecutor {
    suspend fun execute(request: ApiRequestSpec): ApiResponse
}

object UnconfiguredApiHttpExecutor : ApiHttpExecutor {
    override suspend fun execute(request: ApiRequestSpec): ApiResponse {
        throw IllegalStateException("No ApiHttpExecutor configured")
    }
}

/** Redacted record of a completed (or failed) request execution. */
data class ApiRequestHistoryEntry(
    val id: String,
    val requestId: String,
    val requestName: String,
    val method: HttpVerb,
    val url: String,
    val headers: Map<String, String>,
    val statusCode: Int? = null,
    val latencyMs: Long? = null,
    val responseSizeBytes: Int? = null,
    val assertionsPassed: Boolean = false,
    val executedAtMillis: Long = 0L,
    val curl: String = "",
    val errorMessage: String? = null,
)

/** Observable snapshot of the entire workbench. */
data class ApiWorkbenchState(
    val variables: Map<String, String> = emptyMap(),
    val environments: List<ApiEnvironment> = emptyList(),
    val activeEnvironmentId: String? = null,
    val collections: List<ApiCollection> = emptyList(),
    val activeCollectionId: String? = null,
    val selectedRequestId: String? = null,
    val isRunning: Boolean = false,
    val lastResponse: ApiResponse? = null,
    val lastResponseInspection: ResponseInspection? = null,
    val lastAssertionResults: List<AssertionResult> = emptyList(),
    val lastUnresolvedVariables: List<String> = emptyList(),
    val lastCurl: String? = null,
    val lastError: String? = null,
    val history: List<ApiRequestHistoryEntry> = emptyList(),
) {
    val activeEnvironment: ApiEnvironment?
        get() = environments.firstOrNull { it.id == activeEnvironmentId }

    val activeCollection: ApiCollection?
        get() = collections.firstOrNull { it.id == activeCollectionId }

    val lastRunPassed: Boolean?
        get() = if (lastResponse == null) null else lastAssertionResults.all { it.passed }

    val historyCount: Int get() = history.size
}

/** Result returned by [SpatialApiWorkbench.send]. */
data class ApiExecutionResult(
    val resolvedRequest: ApiRequestSpec,
    val resolvedUrl: String,
    val unresolvedVariables: List<String>,
    val response: ApiResponse?,
    val assertions: List<AssertionResult>,
    val passed: Boolean,
    val historyEntry: ApiRequestHistoryEntry?,
    val errorMessage: String? = null,
)

/**
 * Spatial HTTP/REST API workbench: environment interpolation, curl import/export,
 * collection storage, pluggable execution, response assertions and request
 * history, all exposed through a [StateFlow] of [ApiWorkbenchState].
 */
class SpatialApiWorkbench(
    private val executor: ApiHttpExecutor = UnconfiguredApiHttpExecutor,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "req-" + UUID.randomUUID().toString().take(8) },
    private val historyIdGenerator: () -> String = { "hist-" + UUID.randomUUID().toString().take(8) },
    private val historyLimit: Int = DEFAULT_HISTORY_LIMIT,
) {
    private val _state = MutableStateFlow(ApiWorkbenchState())
    val state: StateFlow<ApiWorkbenchState> = _state

    // ── Variables & environments ─────────────────────────────────────────────

    fun setVariables(variables: Map<String, String>) {
        _state.update { it.copy(variables = variables.toMap()) }
    }

    fun setVariable(name: String, value: String) {
        _state.update { it.copy(variables = it.variables + (name to value)) }
    }

    fun removeVariable(name: String) {
        _state.update { it.copy(variables = it.variables - name) }
    }

    fun upsertEnvironment(environment: ApiEnvironment): ApiEnvironment {
        val saved = if (environment.id.isBlank()) {
            environment.copy(id = idGenerator())
        } else {
            environment
        }
        _state.update { state ->
            val index = state.environments.indexOfFirst { it.id == saved.id }
            val environments = if (index >= 0) {
                state.environments.toMutableList().apply { this[index] = saved }
            } else {
                state.environments + saved
            }
            state.copy(
                environments = environments,
                activeEnvironmentId = state.activeEnvironmentId ?: saved.id,
            )
        }
        return saved
    }

    fun selectEnvironment(environmentId: String?): Boolean {
        if (environmentId == null) {
            _state.update { it.copy(activeEnvironmentId = null) }
            return true
        }
        if (_state.value.environments.none { it.id == environmentId }) return false
        _state.update { it.copy(activeEnvironmentId = environmentId) }
        return true
    }

    fun deleteEnvironment(environmentId: String): Boolean {
        if (_state.value.environments.none { it.id == environmentId }) return false
        _state.update { state ->
            val environments = state.environments.filterNot { it.id == environmentId }
            val active = if (state.activeEnvironmentId == environmentId) {
                environments.firstOrNull()?.id
            } else {
                state.activeEnvironmentId
            }
            state.copy(environments = environments, activeEnvironmentId = active)
        }
        return true
    }

    /** Collection variables < active environment < explicit workbench variables. */
    fun mergedVariables(collection: ApiCollection? = null): Map<String, String> {
        val state = _state.value
        val environmentVariables = state.environments
            .firstOrNull { it.id == state.activeEnvironmentId }
            ?.variables
            ?: emptyMap()
        return (collection?.variables ?: emptyMap()) + environmentVariables + state.variables
    }

    // ── Collections & requests ───────────────────────────────────────────────

    fun saveCollection(collection: ApiCollection): ApiCollection {
        val saved = if (collection.id.isBlank()) collection.copy(id = idGenerator()) else collection
        _state.update { state ->
            val index = state.collections.indexOfFirst { it.id == saved.id }
            val collections = if (index >= 0) {
                state.collections.toMutableList().apply { this[index] = saved }
            } else {
                state.collections + saved
            }
            state.copy(
                collections = collections,
                activeCollectionId = state.activeCollectionId ?: saved.id,
            )
        }
        return saved
    }

    fun deleteCollection(collectionId: String): Boolean {
        if (_state.value.collections.none { it.id == collectionId }) return false
        _state.update { state ->
            val collections = state.collections.filterNot { it.id == collectionId }
            val active = if (state.activeCollectionId == collectionId) {
                collections.firstOrNull()?.id
            } else {
                state.activeCollectionId
            }
            state.copy(collections = collections, activeCollectionId = active)
        }
        return true
    }

    fun selectCollection(collectionId: String?): Boolean {
        if (collectionId == null) {
            _state.update { it.copy(activeCollectionId = null) }
            return true
        }
        if (_state.value.collections.none { it.id == collectionId }) return false
        _state.update { it.copy(activeCollectionId = collectionId) }
        return true
    }

    fun getCollection(collectionId: String): ApiCollection? =
        _state.value.collections.firstOrNull { it.id == collectionId }

    fun getRequest(collectionId: String, requestId: String): ApiRequestSpec? =
        getCollection(collectionId)?.requests?.firstOrNull { it.id == requestId }

    fun addRequest(collectionId: String, request: ApiRequestSpec): ApiRequestSpec? {
        val existingCollection = getCollection(collectionId) ?: return null
        val toAdd = if (request.id.isBlank()) request.copy(id = idGenerator()) else request
        if (existingCollection.requests.any { it.id == toAdd.id }) return null
        _state.update { state ->
            val collections = state.collections.map { collection ->
                if (collection.id == collectionId) {
                    collection.copy(requests = collection.requests + toAdd)
                } else {
                    collection
                }
            }
            state.copy(collections = collections, selectedRequestId = toAdd.id)
        }
        return toAdd
    }

    fun updateRequest(collectionId: String, request: ApiRequestSpec): Boolean {
        val collection = getCollection(collectionId) ?: return false
        if (collection.requests.none { it.id == request.id }) return false
        _state.update { state ->
            val collections = state.collections.map { existing ->
                if (existing.id == collectionId) {
                    existing.copy(
                        requests = existing.requests.map { current ->
                            if (current.id == request.id) request else current
                        },
                    )
                } else {
                    existing
                }
            }
            state.copy(collections = collections)
        }
        return true
    }

    fun removeRequest(collectionId: String, requestId: String): Boolean {
        val collection = getCollection(collectionId) ?: return false
        if (collection.requests.none { it.id == requestId }) return false
        _state.update { state ->
            val collections = state.collections.map { existing ->
                if (existing.id == collectionId) {
                    existing.copy(
                        requests = existing.requests.filterNot { it.id == requestId },
                        assertions = existing.assertions - requestId,
                    )
                } else {
                    existing
                }
            }
            val selected = if (state.selectedRequestId == requestId) null else state.selectedRequestId
            state.copy(collections = collections, selectedRequestId = selected)
        }
        return true
    }

    fun setAssertions(collectionId: String, requestId: String, assertions: List<ApiAssertion>): Boolean {
        val collection = getCollection(collectionId) ?: return false
        if (collection.requests.none { it.id == requestId }) return false
        _state.update { state ->
            val collections = state.collections.map { existing ->
                if (existing.id == collectionId) {
                    val updatedAssertions = if (assertions.isEmpty()) {
                        existing.assertions - requestId
                    } else {
                        existing.assertions + (requestId to assertions)
                    }
                    existing.copy(assertions = updatedAssertions)
                } else {
                    existing
                }
            }
            state.copy(collections = collections)
        }
        return true
    }

    fun selectRequest(requestId: String?) {
        _state.update { it.copy(selectedRequestId = requestId) }
    }

    // ── Collection import / export ───────────────────────────────────────────

    fun exportCollections(
        pretty: Boolean = true,
        redactSensitiveHeaders: Boolean = true,
    ): String = CollectionCodec.encode(
        collections = _state.value.collections,
        pretty = pretty,
        redactSensitiveHeaders = redactSensitiveHeaders,
    )

    fun importCollections(jsonText: String, merge: Boolean = false): List<ApiCollection> {
        val decoded = try {
            CollectionCodec.decode(jsonText)
        } catch (t: Throwable) {
            _state.update { it.copy(lastError = "Collection import failed: ${t.message}") }
            return emptyList()
        }
        val normalized = decoded.map { collection ->
            val collectionId = collection.id.ifBlank { idGenerator() }
            collection.copy(
                id = collectionId,
                requests = collection.requests.map { request ->
                    if (request.id.isBlank()) request.copy(id = idGenerator()) else request
                },
            )
        }
        _state.update { state ->
            val collections = if (merge) {
                val byId = LinkedHashMap<String, ApiCollection>()
                state.collections.forEach { byId[it.id] = it }
                normalized.forEach { byId[it.id] = it }
                byId.values.toList()
            } else {
                normalized
            }
            val active = state.activeCollectionId
                ?.takeIf { id -> collections.any { it.id == id } }
                ?: collections.firstOrNull()?.id
            state.copy(collections = collections, activeCollectionId = active, lastError = null)
        }
        return normalized
    }

    // ── Request preview & execution ──────────────────────────────────────────

    fun resolve(spec: ApiRequestSpec, collectionId: String? = null): ResolvedRequest {
        val collection = collectionId?.let { getCollection(it) }
        return RequestInterpolator.resolve(spec, mergedVariables(collection))
    }

    fun previewCurl(
        spec: ApiRequestSpec,
        collectionId: String? = null,
        redactSensitiveHeaders: Boolean = true,
    ): String {
        val resolved = resolve(spec, collectionId)
        return CurlCodec.generate(resolved.spec, redactSensitiveHeaders = redactSensitiveHeaders)
    }

    suspend fun send(
        spec: ApiRequestSpec,
        collectionId: String? = null,
        assertions: List<ApiAssertion>? = null,
    ): ApiExecutionResult {
        val collection = collectionId?.let { getCollection(it) }
        val resolved = RequestInterpolator.resolve(spec, mergedVariables(collection))
        val curl = CurlCodec.generate(resolved.spec, redactSensitiveHeaders = true)

        if (resolved.unresolvedVariables.isNotEmpty()) {
            val message = "Unresolved variables: " +
                resolved.unresolvedVariables.joinToString(", ")
            _state.update {
                it.copy(
                    isRunning = false,
                    lastCurl = curl,
                    lastUnresolvedVariables = resolved.unresolvedVariables,
                    lastError = message,
                    lastResponse = null,
                    lastResponseInspection = null,
                    lastAssertionResults = emptyList(),
                )
            }
            return ApiExecutionResult(
                resolvedRequest = resolved.spec,
                resolvedUrl = resolved.fullUrl,
                unresolvedVariables = resolved.unresolvedVariables,
                response = null,
                assertions = emptyList(),
                passed = false,
                historyEntry = null,
                errorMessage = message,
            )
        }

        val effectiveAssertions = assertions
            ?: collection?.assertions?.get(spec.id)
            ?: emptyList()

        _state.update {
            it.copy(
                isRunning = true,
                lastCurl = curl,
                lastUnresolvedVariables = emptyList(),
                lastError = null,
            )
        }

        return try {
            val response = executor.execute(resolved.spec)
            val assertionResults = AssertionEvaluator.evaluate(response, effectiveAssertions)
            val passed = assertionResults.all { it.passed }
            val inspection = ApiResponseInspector.inspect(response)
            val entry = historyEntry(
                spec = resolved.spec,
                resolvedUrl = resolved.fullUrl,
                curl = curl,
                response = response,
                assertionsPassed = passed,
                errorMessage = null,
            )
            _state.update { state ->
                state.copy(
                    isRunning = false,
                    lastResponse = response,
                    lastResponseInspection = inspection,
                    lastAssertionResults = assertionResults,
                    lastError = null,
                    history = prependHistory(state.history, entry),
                )
            }
            ApiExecutionResult(
                resolvedRequest = resolved.spec,
                resolvedUrl = resolved.fullUrl,
                unresolvedVariables = emptyList(),
                response = response,
                assertions = assertionResults,
                passed = passed,
                historyEntry = entry,
                errorMessage = null,
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val message = t.message?.takeIf { it.isNotBlank() }
                ?: t::class.simpleName
                ?: "Request failed"
            val entry = historyEntry(
                spec = resolved.spec,
                resolvedUrl = resolved.fullUrl,
                curl = curl,
                response = null,
                assertionsPassed = false,
                errorMessage = message,
            )
            _state.update { state ->
                state.copy(
                    isRunning = false,
                    lastResponse = null,
                    lastResponseInspection = null,
                    lastAssertionResults = emptyList(),
                    lastError = message,
                    history = prependHistory(state.history, entry),
                )
            }
            ApiExecutionResult(
                resolvedRequest = resolved.spec,
                resolvedUrl = resolved.fullUrl,
                unresolvedVariables = emptyList(),
                response = null,
                assertions = emptyList(),
                passed = false,
                historyEntry = entry,
                errorMessage = message,
            )
        }
    }

    suspend fun sendRequest(collectionId: String, requestId: String): ApiExecutionResult? {
        val collection = getCollection(collectionId) ?: return null
        val request = collection.requests.firstOrNull { it.id == requestId } ?: return null
        return send(request, collectionId = collectionId)
    }

    suspend fun sendCurl(command: String, collectionId: String? = null): ApiExecutionResult {
        val spec = CurlCodec.parse(command)
        return send(spec, collectionId = collectionId)
    }

    fun clearHistory() {
        _state.update { it.copy(history = emptyList()) }
    }

    private fun historyEntry(
        spec: ApiRequestSpec,
        resolvedUrl: String,
        curl: String,
        response: ApiResponse?,
        assertionsPassed: Boolean,
        errorMessage: String?,
    ): ApiRequestHistoryEntry = ApiRequestHistoryEntry(
        id = historyIdGenerator(),
        requestId = spec.id,
        requestName = spec.name,
        method = spec.method,
        url = resolvedUrl,
        headers = ApiRedactor.redactHeaders(spec.headers),
        statusCode = response?.statusCode,
        latencyMs = response?.timing?.totalMs,
        responseSizeBytes = response?.sizeBytes,
        assertionsPassed = assertionsPassed,
        executedAtMillis = clock(),
        curl = curl,
        errorMessage = errorMessage,
    )

    private fun prependHistory(
        history: List<ApiRequestHistoryEntry>,
        entry: ApiRequestHistoryEntry,
    ): List<ApiRequestHistoryEntry> {
        if (historyLimit <= 0) return emptyList()
        return (listOf(entry) + history).take(historyLimit)
    }

    companion object {
        const val DEFAULT_HISTORY_LIMIT = 100
    }
}
