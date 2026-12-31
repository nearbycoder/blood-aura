package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID
import kotlin.math.ln
import kotlin.math.pow

// ── Snippet model ──────────────────────────────────────────────────────────

/**
 * Languages recognised by [SpatialCodeSnippetShelf].
 *
 * The wire name is the enum constant name (e.g. `"SHELL"`). Unknown names
 * decoded from imported JSON degrade to [OTHER] instead of failing the whole
 * backup.
 */
@Serializable(with = SnippetLanguageSerializer::class)
enum class SnippetLanguage(val label: String) {
    BLOOD("Blood"),
    KOTLIN("Kotlin"),
    SHELL("Shell"),
    GIT("Git"),
    ADB("ADB"),
    JSON("JSON"),
    TEXT("Text"),
    OTHER("Other"),
    ;

    /** True for shell-flavoured languages whose line comments start with `#`. */
    val isShellLike: Boolean
        get() = this == SHELL || this == GIT || this == ADB

    companion object {
        private val WIRE_ALIASES: Map<String, SnippetLanguage> = mapOf(
            "BASH" to SHELL,
            "SH" to SHELL,
            "ZSH" to SHELL,
            "CONSOLE" to SHELL,
            "TERMINAL" to SHELL,
            "SHELL_SCRIPT" to SHELL,
            "KT" to KOTLIN,
            "KTS" to KOTLIN,
            "ANDROID" to ADB,
            "ADB_SHELL" to ADB,
            "GIT_COMMAND" to GIT,
            "PLAIN" to TEXT,
            "PLAINTEXT" to TEXT,
            "TXT" to TEXT,
            "NONE" to TEXT,
            "BLOODLANG" to BLOOD,
        )

        /**
         * Resolve a wire / legacy label to a [SnippetLanguage]. Matching is
         * case-insensitive and tolerant of `-` / space separators; unknown or
         * blank values resolve to [OTHER].
         */
        fun fromWire(raw: String?): SnippetLanguage {
            val key = raw?.trim()?.uppercase(Locale.ROOT)
                ?.replace('-', '_')
                ?.replace(' ', '_')
                ?: return OTHER
            if (key.isEmpty()) return OTHER
            entries.firstOrNull { it.name == key }?.let { return it }
            return WIRE_ALIASES[key] ?: OTHER
        }

        /** Like [fromWire] but returns null instead of falling back to [OTHER]. */
        fun fromWireOrNull(raw: String?): SnippetLanguage? {
            val resolved = fromWire(raw)
            return if (resolved == OTHER) null else resolved
        }
    }
}

/** Serializes [SnippetLanguage] as a friendly string, degrading unknowns to [SnippetLanguage.OTHER]. */
object SnippetLanguageSerializer : KSerializer<SnippetLanguage> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(
        "com.bloodaura.workspace.devtools.SnippetLanguage",
        PrimitiveKind.STRING,
    )

    override fun serialize(encoder: Encoder, value: SnippetLanguage) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): SnippetLanguage =
        SnippetLanguage.fromWire(decoder.decodeString())
}

/**
 * One reusable developer command / source snippet stored in the floating
 * snippet vault.
 *
 * [code] may contain `{{param}}` (required) and `{{param:default}}` (optional)
 * placeholders; see [SnippetTemplateEngine]. Statistics ([useCount],
 * [lastUsedAtMs]) drive frecency ranking via
 * [SpatialCodeSnippetShelf.rankedSnippets].
 */
@Serializable
data class CodeSnippet(
    val id: String = "",
    val title: String = "",
    val code: String = "",
    val description: String = "",
    val language: SnippetLanguage = SnippetLanguage.TEXT,
    val tags: List<String> = emptyList(),
    val favorite: Boolean = false,
    val useCount: Int = 0,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val lastUsedAtMs: Long? = null,
) {
    /** Placeholders found in [code], in first-appearance order. */
    val templateVariables: List<SnippetVariable>
        get() = SnippetTemplateEngine.extractVariables(code)

    /** True when [code] contains at least one valid `{{...}}` placeholder. */
    val isTemplate: Boolean
        get() = templateVariables.isNotEmpty()

    /** Variables without a default that the caller is expected to supply. */
    val requiredVariables: List<SnippetVariable>
        get() = templateVariables.filter { it.required }
}

/**
 * One `{{name}}` / `{{name:default}}` placeholder occurrence set in a snippet
 * template.
 */
data class SnippetVariable(
    val name: String,
    val defaultValue: String? = null,
    val occurrences: Int = 1,
) {
    val hasDefault: Boolean get() = defaultValue != null
    val required: Boolean get() = defaultValue == null

    /** Canonical placeholder spelling for this variable. */
    val placeholder: String
        get() = if (defaultValue == null) "{{$name}}" else "{{$name:$defaultValue}}"
}

/**
 * Result of expanding a snippet template.
 *
 * [text] is the fully substituted code. [resolvedVariables] were supplied by
 * the caller, [defaultedVariables] used their inline default and
 * [unresolvedVariables] had neither (their literal `{{name}}` token is left in
 * [text] so the card shows what is still missing).
 */
data class SnippetExpansion(
    val snippetId: String = "",
    val text: String,
    val resolvedVariables: List<String> = emptyList(),
    val defaultedVariables: List<String> = emptyList(),
    val unresolvedVariables: List<String> = emptyList(),
) {
    val isFullyResolved: Boolean get() = unresolvedVariables.isEmpty()
    val hasUnresolved: Boolean get() = unresolvedVariables.isNotEmpty()
}

// ── Template engine ────────────────────────────────────────────────────────

/**
 * Tiny, dependency-free `{{param}}` / `{{param:default}}` template engine.
 *
 * Parsing is a single left-to-right scan using [StringBuilder]; substitution
 * values are appended verbatim and never re-scanned, so a value containing
 * `{{other}}`, `$1`, `\` or `}}` can never trigger recursive expansion or
 * regex replacement surprises.
 *
 * A placeholder is valid when its name matches `[A-Za-z_][A-Za-z0-9_.-]*`
 * after trimming; anything else (`{{}}`, `{{bad name}}`, `{{:x}}`, unclosed
 * `{{foo`) is left untouched as literal text. The first `:` separates the
 * name from the default, so defaults may contain `:` (URLs, ports, etc.).
 */
object SnippetTemplateEngine {
    private val VARIABLE_NAME = Regex("[A-Za-z_][A-Za-z0-9_.-]*")

    private data class Placeholder(val name: String, val defaultValue: String?)

    /**
     * Extracts placeholders from [template] in first-appearance order.
     *
     * Repeated placeholders collapse into one [SnippetVariable] whose
     * [SnippetVariable.occurrences] counts every valid use. If any occurrence
     * provides a default, that default is attached to the merged variable.
     */
    fun extractVariables(template: String): List<SnippetVariable> {
        if (!template.contains("{{")) return emptyList()
        val merged = LinkedHashMap<String, MutableVariable>()
        var cursor = 0
        while (cursor < template.length) {
            val open = template.indexOf("{{", cursor)
            if (open < 0) break
            val close = template.indexOf("}}", open + 2)
            if (close < 0) break
            val placeholder = parsePlaceholder(template.substring(open + 2, close))
            if (placeholder == null) {
                cursor = open + 2
                continue
            }
            val existing = merged[placeholder.name]
            if (existing == null) {
                merged[placeholder.name] = MutableVariable(placeholder.name, placeholder.defaultValue, 1)
            } else {
                existing.occurrences += 1
                if (existing.defaultValue == null && placeholder.defaultValue != null) {
                    existing.defaultValue = placeholder.defaultValue
                }
            }
            cursor = close + 2
        }
        return merged.values.map { SnippetVariable(it.name, it.defaultValue, it.occurrences) }
    }

    /**
     * Expands [template] with [variables].
     *
     * Resolution is variable-level, matching [extractVariables]: caller value
     * in [variables] (including an explicit empty string) → merged inline
     * default from any occurrence → literal placeholder (kept verbatim and
     * reported in [SnippetExpansion.unresolvedVariables]).
     */
    fun expandTemplate(
        template: String,
        variables: Map<String, String> = emptyMap(),
    ): SnippetExpansion {
        if (!template.contains("{{")) {
            return SnippetExpansion(text = template)
        }
        val mergedDefaults: Map<String, String?> =
            extractVariables(template).associate { it.name to it.defaultValue }
        val output = StringBuilder(template.length + 16)
        val resolved = LinkedHashSet<String>()
        val defaulted = LinkedHashSet<String>()
        val unresolved = LinkedHashSet<String>()
        var cursor = 0
        while (cursor < template.length) {
            val open = template.indexOf("{{", cursor)
            if (open < 0) {
                output.append(template, cursor, template.length)
                break
            }
            if (open > cursor) output.append(template, cursor, open)
            val close = template.indexOf("}}", open + 2)
            if (close < 0) {
                output.append(template, open, template.length)
                break
            }
            val placeholder = parsePlaceholder(template.substring(open + 2, close))
            if (placeholder == null) {
                output.append("{{")
                cursor = open + 2
                continue
            }
            val supplied = variables[placeholder.name]
            val defaultValue = mergedDefaults[placeholder.name]
            when {
                supplied != null -> {
                    output.append(supplied)
                    resolved += placeholder.name
                }
                defaultValue != null -> {
                    output.append(defaultValue)
                    defaulted += placeholder.name
                }
                else -> {
                    output.append(template, open, close + 2)
                    unresolved += placeholder.name
                }
            }
            cursor = close + 2
        }
        return SnippetExpansion(
            text = output.toString(),
            resolvedVariables = resolved.toList(),
            defaultedVariables = defaulted.toList(),
            unresolvedVariables = unresolved.toList(),
        )
    }

    private class MutableVariable(
        val name: String,
        var defaultValue: String?,
        var occurrences: Int,
    )

    private fun parsePlaceholder(raw: String): Placeholder? {
        val colon = raw.indexOf(':')
        val rawName = if (colon >= 0) raw.substring(0, colon) else raw
        val name = rawName.trim()
        if (!VARIABLE_NAME.matches(name)) return null
        val defaultValue = if (colon >= 0) raw.substring(colon + 1).trim() else null
        return Placeholder(name, defaultValue)
    }
}

// ── Syntax spans + additive optics card styling ────────────────────────────

/** Highlight class for a [SyntaxSpan] on an additive-optics code card. */
enum class SyntaxSpanKind { PLAIN, KEYWORD, COMMENT, STRING, NUMBER }

/**
 * One contiguous slice of source code. [start] / [end] are UTF-16 char offsets
 * into the tokenized source and spans always tile the input in order.
 */
data class SyntaxSpan(
    val text: String,
    val kind: SyntaxSpanKind,
    val start: Int,
    val end: Int,
) {
    val length: Int get() = end - start
    val isHighlighted: Boolean get() = kind != SyntaxSpanKind.PLAIN
}

/**
 * Lightweight keyword / comment / string / number tokenizer for floating
 * additive-optics code cards.
 *
 * It is intentionally forgiving: unterminated comments consume to end of
 * input, unterminated single-line strings consume to the end of the line, and
 * adjacent spans of the same kind are merged. Concatenating every
 * `SyntaxSpan.text` always reproduces the original source exactly.
 */
object SnippetSyntaxTokenizer {
    private val KOTLIN_KEYWORDS: Set<String> = setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var",
        "typealias", "data", "sealed", "enum", "annotation", "inner", "companion",
        "by", "as", "is", "in", "out", "if", "else", "when", "for", "while", "do",
        "return", "break", "continue", "try", "catch", "finally", "throw", "null",
        "true", "false", "this", "super", "override", "open", "abstract", "final",
        "private", "protected", "public", "internal", "suspend", "inline", "value",
        "lateinit", "const", "operator", "infix", "tailrec", "vararg", "reified",
        "where", "init", "constructor", "get", "set",
    )

    private val BLOOD_KEYWORDS: Set<String> = setOf(
        "namespace", "use", "pub", "priv", "fn", "let", "mut", "move", "struct", "enum",
        "const", "type", "assert", "if", "else", "match", "for", "in", "while", "loop",
        "return", "break", "continue", "is", "true", "false", "defer", "extern", "as",
    )

    private val SHELL_KEYWORDS: Set<String> = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done",
        "case", "esac", "function", "in", "echo", "printf", "export", "unset", "local",
        "readonly", "cd", "pwd", "set", "source", "alias", "return", "exit", "true",
        "false", "break", "continue", "shift", "test", "blood", "grep", "curl", "sed",
        "awk", "find", "cat", "chmod", "mkdir", "rm", "cp", "mv", "less", "tail", "head",
    )

    private val GIT_KEYWORDS: Set<String> = setOf(
        "git", "commit", "push", "pull", "fetch", "merge", "rebase", "reset", "revert",
        "restore", "checkout", "switch", "branch", "tag", "stash", "log", "diff", "show",
        "status", "add", "rm", "mv", "clean", "grep", "blame", "bisect", "worktree",
        "remote", "config", "clone", "init", "cherry", "pick", "reflog", "submodule",
    )

    private val ADB_KEYWORDS: Set<String> = setOf(
        "adb", "shell", "devices", "install", "uninstall", "push", "pull", "logcat",
        "bugreport", "emu", "root", "remount", "reboot", "forward", "reverse", "getprop",
        "setprop", "dumpsys", "am", "pm", "input", "screencap", "screenrecord", "keyevent",
        "grep", "meminfo", "display", "displays", "activity", "package", "list",
    )

    private val JSON_KEYWORDS: Set<String> = setOf("true", "false", "null")

    private class TokenizerProfile(
        val lineComments: List<String> = emptyList(),
        val blockComments: Boolean = false,
        val nestedBlockComments: Boolean = false,
        val doubleQuotedStrings: Boolean = false,
        val singleQuotedStrings: Boolean = false,
        val tripleQuotedStrings: Boolean = false,
        val singleQuoteEscapes: Boolean = true,
        val keywords: Set<String> = emptySet(),
        val numbers: Boolean = false,
    ) {
        val hasAnyRule: Boolean
            get() = lineComments.isNotEmpty() || blockComments || doubleQuotedStrings ||
                singleQuotedStrings || keywords.isNotEmpty() || numbers
    }

    private fun profileFor(language: SnippetLanguage): TokenizerProfile = when (language) {
        SnippetLanguage.KOTLIN -> TokenizerProfile(
            lineComments = listOf("//"),
            blockComments = true,
            nestedBlockComments = true,
            doubleQuotedStrings = true,
            singleQuotedStrings = true,
            tripleQuotedStrings = true,
            keywords = KOTLIN_KEYWORDS,
            numbers = true,
        )
        SnippetLanguage.BLOOD -> TokenizerProfile(
            lineComments = listOf("//"),
            blockComments = true,
            doubleQuotedStrings = true,
            singleQuotedStrings = true,
            keywords = BLOOD_KEYWORDS,
            numbers = true,
        )
        SnippetLanguage.SHELL -> TokenizerProfile(
            lineComments = listOf("#"),
            doubleQuotedStrings = true,
            singleQuotedStrings = true,
            singleQuoteEscapes = false,
            keywords = SHELL_KEYWORDS,
            numbers = true,
        )
        SnippetLanguage.GIT -> TokenizerProfile(
            lineComments = listOf("#"),
            doubleQuotedStrings = true,
            singleQuotedStrings = true,
            singleQuoteEscapes = false,
            keywords = GIT_KEYWORDS + setOf("true", "false"),
            numbers = true,
        )
        SnippetLanguage.ADB -> TokenizerProfile(
            lineComments = listOf("#"),
            doubleQuotedStrings = true,
            singleQuotedStrings = true,
            singleQuoteEscapes = false,
            keywords = ADB_KEYWORDS,
            numbers = true,
        )
        SnippetLanguage.JSON -> TokenizerProfile(
            doubleQuotedStrings = true,
            keywords = JSON_KEYWORDS,
            numbers = true,
        )
        SnippetLanguage.TEXT, SnippetLanguage.OTHER -> TokenizerProfile()
    }

    /** Tokenizes [code] using the rules for [language]. */
    fun tokenize(code: String, language: SnippetLanguage = SnippetLanguage.TEXT): List<SyntaxSpan> {
        if (code.isEmpty()) return emptyList()
        val profile = profileFor(language)
        if (!profile.hasAnyRule) {
            return listOf(SyntaxSpan(code, SyntaxSpanKind.PLAIN, 0, code.length))
        }

        val spans = mutableListOf<SyntaxSpan>()
        var plainStart = 0
        var cursor = 0

        fun flushPlain(endExclusive: Int) {
            if (endExclusive > plainStart) {
                appendSpan(spans, code.substring(plainStart, endExclusive), SyntaxSpanKind.PLAIN, plainStart, endExclusive)
            }
            plainStart = endExclusive
        }

        fun emit(kind: SyntaxSpanKind, start: Int, endExclusive: Int) {
            flushPlain(start)
            appendSpan(spans, code.substring(start, endExclusive), kind, start, endExclusive)
            cursor = endExclusive
            plainStart = endExclusive
        }

        while (cursor < code.length) {
            val ch = code[cursor]

            if (profile.blockComments && code.startsWith("/*", cursor)) {
                emit(SyntaxSpanKind.COMMENT, cursor, scanBlockComment(code, cursor, profile.nestedBlockComments))
                continue
            }

            val lineComment = profile.lineComments.firstOrNull { code.startsWith(it, cursor) }
            if (lineComment != null) {
                val newline = code.indexOf('\n', cursor + lineComment.length)
                val end = if (newline < 0) code.length else newline
                emit(SyntaxSpanKind.COMMENT, cursor, end)
                continue
            }

            if (profile.tripleQuotedStrings && code.startsWith("\"\"\"", cursor)) {
                emit(SyntaxSpanKind.STRING, cursor, scanTripleQuotedString(code, cursor))
                continue
            }

            if (ch == '"' && profile.doubleQuotedStrings) {
                emit(SyntaxSpanKind.STRING, cursor, scanQuotedString(code, cursor, '"', escapes = true))
                continue
            }

            if (ch == '\'' && profile.singleQuotedStrings) {
                emit(SyntaxSpanKind.STRING, cursor, scanQuotedString(code, cursor, '\'', profile.singleQuoteEscapes))
                continue
            }

            if (isIdentifierStart(ch)) {
                var end = cursor + 1
                while (end < code.length && isIdentifierPart(code[end])) end++
                val word = code.substring(cursor, end)
                if (word in profile.keywords) {
                    emit(SyntaxSpanKind.KEYWORD, cursor, end)
                } else {
                    cursor = end
                }
                continue
            }

            if (profile.numbers && ch.isDigit()) {
                emit(SyntaxSpanKind.NUMBER, cursor, scanNumber(code, cursor))
                continue
            }

            cursor++
        }

        if (plainStart < code.length) {
            appendSpan(spans, code.substring(plainStart), SyntaxSpanKind.PLAIN, plainStart, code.length)
        }
        return spans
    }

    /** Convenience overload that tokenizes [CodeSnippet.code] in its own language. */
    fun tokenize(snippet: CodeSnippet): List<SyntaxSpan> = tokenize(snippet.code, snippet.language)

    private fun appendSpan(spans: MutableList<SyntaxSpan>, text: String, kind: SyntaxSpanKind, start: Int, end: Int) {
        val previous = spans.lastOrNull()
        if (previous != null && previous.kind == kind && previous.end == start) {
            spans[spans.lastIndex] = SyntaxSpan(
                text = previous.text + text,
                kind = kind,
                start = previous.start,
                end = end,
            )
        } else {
            spans += SyntaxSpan(text, kind, start, end)
        }
    }

    private fun isIdentifierStart(ch: Char): Boolean = ch == '_' || ch.isLetter()

    private fun isIdentifierPart(ch: Char): Boolean = ch == '_' || ch.isLetterOrDigit()

    private fun scanBlockComment(code: String, start: Int, nested: Boolean): Int {
        var cursor = start + 2
        var depth = 1
        while (cursor < code.length) {
            if (nested && code.startsWith("/*", cursor)) {
                depth++
                cursor += 2
                continue
            }
            if (code.startsWith("*/", cursor)) {
                depth--
                cursor += 2
                if (depth == 0) return cursor
                continue
            }
            cursor++
        }
        return code.length
    }

    private fun scanTripleQuotedString(code: String, start: Int): Int {
        val close = code.indexOf("\"\"\"", start + 3)
        return if (close < 0) code.length else close + 3
    }

    private fun scanQuotedString(code: String, start: Int, quote: Char, escapes: Boolean): Int {
        var cursor = start + 1
        while (cursor < code.length) {
            val ch = code[cursor]
            when {
                ch == '\n' -> return cursor
                escapes && ch == '\\' -> {
                    cursor += 2
                    if (cursor > code.length) cursor = code.length
                }
                ch == quote -> return cursor + 1
                else -> cursor++
            }
        }
        return code.length
    }

    private fun scanNumber(code: String, start: Int): Int {
        var cursor = start
        while (cursor < code.length && code[cursor].isDigit()) cursor++
        if (cursor + 1 < code.length && code[cursor] == '.' && code[cursor + 1].isDigit()) {
            cursor++
            while (cursor < code.length && code[cursor].isDigit()) cursor++
        }
        if (cursor < code.length && (code[cursor] == 'e' || code[cursor] == 'E')) {
            var exponent = cursor + 1
            if (exponent < code.length && (code[exponent] == '+' || code[exponent] == '-')) exponent++
            if (exponent < code.length && code[exponent].isDigit()) {
                cursor = exponent
                while (cursor < code.length && code[cursor].isDigit()) cursor++
            }
        }
        return cursor
    }
}

/**
 * Additive-optics palette + background rules for floating code cards.
 *
 * Glyph colors are bright, saturated ARGB values that stay visible when
 * emitted from Aura waveguides; dark background colors collapse to a fully
 * transparent ARGB (`0x00000000`) so the real world shows through the card.
 */
object SnippetCardOptics {
    const val TRANSPARENT_BACKGROUND_ARGB: Int = 0x00000000
    const val MAX_TRANSPARENT_CHANNEL: Int = 8

    const val PLAIN_ARGB: Int = 0xFFEAF2FF.toInt()
    const val KEYWORD_ARGB: Int = 0xFF6FD3FF.toInt()
    const val COMMENT_ARGB: Int = 0xFF8A9AB8.toInt()
    const val STRING_ARGB: Int = 0xFFFFC46B.toInt()
    const val NUMBER_ARGB: Int = 0xFFFF8ADF.toInt()

    /** Glyph color for [kind] on an additive-optics code card. */
    fun glyphArgbFor(kind: SyntaxSpanKind): Int = when (kind) {
        SyntaxSpanKind.PLAIN -> PLAIN_ARGB
        SyntaxSpanKind.KEYWORD -> KEYWORD_ARGB
        SyntaxSpanKind.COMMENT -> COMMENT_ARGB
        SyntaxSpanKind.STRING -> STRING_ARGB
        SyntaxSpanKind.NUMBER -> NUMBER_ARGB
    }

    /** Convenience: resolved glyph color for an already tokenized [span]. */
    fun glyphArgbFor(span: SyntaxSpan): Int = glyphArgbFor(span.kind)

    /** True when an RGB triplet is dark enough to vanish on additive optics. */
    fun isAdditiveTransparent(argb: Int): Boolean {
        val red = (argb ushr 16) and 0xFF
        val green = (argb ushr 8) and 0xFF
        val blue = argb and 0xFF
        return maxOf(red, green, blue) <= MAX_TRANSPARENT_CHANNEL
    }

    /**
     * Converts a card background ARGB to its additive-display equivalent:
     * dark/black backgrounds become [TRANSPARENT_BACKGROUND_ARGB], bright ones
     * stay opaque.
     */
    fun backgroundArgbForDisplay(argb: Int): Int =
        if (isAdditiveTransparent(argb)) TRANSPARENT_BACKGROUND_ARGB else argb or 0xFF000000.toInt()
}

// ── Shelf state, backup + import results ───────────────────────────────────

/** Immutable snapshot exposed by [SpatialCodeSnippetShelf.state]. */
@Serializable
data class SnippetShelfState(
    val snippets: List<CodeSnippet> = emptyList(),
) {
    val size: Int get() = snippets.size
    val isEmpty: Boolean get() = snippets.isEmpty()
    val favorites: List<CodeSnippet> get() = snippets.filter { it.favorite }
    val favoriteCount: Int get() = snippets.count { it.favorite }
    val languages: List<SnippetLanguage>
        get() = snippets.map { it.language }.distinct().sortedBy { it.ordinal }
    val tags: List<String>
        get() = snippets.flatMap { it.tags }.distinct().sorted()

    fun byId(id: String): CodeSnippet? = snippets.firstOrNull { it.id == id }
}

/** JSON backup envelope produced by [SpatialCodeSnippetShelf.exportJson]. */
@Serializable
data class SnippetShelfBackup(
    val schemaVersion: Int = SpatialCodeSnippetShelf.BACKUP_SCHEMA_VERSION,
    val exportedAtMs: Long = 0L,
    val snippets: List<CodeSnippet> = emptyList(),
)

/** How [SpatialCodeSnippetShelf.importJson] / `importBackup` reconciles ids. */
enum class SnippetImportMode {
    /** Keep existing snippets; add new ids and replace existing ids only when incoming is newer. */
    MERGE,

    /** Discard the current shelf and restore exactly the valid snippets in the payload. */
    REPLACE,
}

/** Outcome of importing a snippet backup. Never throws on malformed input. */
sealed interface SnippetImportResult {
    /**
     * @param imported number of newly added snippets
     * @param updated number of existing snippets replaced
     * @param skipped number of invalid entries or older merge conflicts
     * @param total number of snippets on the shelf after the import
     */
    data class Success(
        val mode: SnippetImportMode,
        val imported: Int,
        val updated: Int,
        val skipped: Int,
        val total: Int,
    ) : SnippetImportResult

    data class Failure(val error: String) : SnippetImportResult
}

private val SNIPPET_WHITESPACE = Regex("\\s+")

private fun normalizeSnippetTitle(raw: String): String? =
    raw.trim().replace(SNIPPET_WHITESPACE, " ").takeIf { it.isNotEmpty() }

private fun normalizeSnippetTag(raw: String): String =
    raw.trim().trimStart('#').trim().lowercase(Locale.ROOT)

private fun normalizeSnippetTags(raw: List<String>): List<String> {
    val result = LinkedHashSet<String>()
    for (tag in raw) {
        val normalized = normalizeSnippetTag(tag)
        if (normalized.isNotEmpty()) result += normalized
    }
    return result.toList()
}

private val SNIPPET_SHELF_PRETTY_JSON: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    prettyPrint = true
}

private val SNIPPET_SHELF_COMPACT_JSON: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Floating developer snippet vault for spatial workspaces.
 *
 * Comes pre-seeded with useful Blood CLI, XR logcat, adb, git and workspace
 * snippets (disable with `seedDefaults = false`). Supports full CRUD, favorite
 * toggling, template variable extraction and safe single-pass expansion,
 * language/tag/favorite/query filtering, frecency ranking (use frequency ×
 * recency decay) and JSON backup export / import with merge or replace modes.
 *
 * Every mutating method is thread-safe; [clock] and [idGenerator] are
 * injectable so tests and previews stay deterministic.
 */
class SpatialCodeSnippetShelf(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "snip-" + UUID.randomUUID().toString().take(8) },
    seedDefaults: Boolean = true,
) {
    private val lock = Any()
    private var fallbackIdCounter = 0

    private val _state = MutableStateFlow(
        SnippetShelfState(snippets = if (seedDefaults) defaultSnippets(clock()) else emptyList()),
    )

    /** Observable shelf snapshot. */
    val state: StateFlow<SnippetShelfState> = _state

    /** Current snippets in shelf order. */
    val snippets: List<CodeSnippet> get() = _state.value.snippets

    // ── Reads ──────────────────────────────────────────────────────────────

    /** Returns the snippet with [id], or null when missing / blank. */
    fun get(id: String): CodeSnippet? {
        val key = id.trim()
        if (key.isEmpty()) return null
        return _state.value.snippets.firstOrNull { it.id == key }
    }

    /** True when a snippet with [id] exists. */
    fun contains(id: String): Boolean = get(id) != null

    // ── CRUD ───────────────────────────────────────────────────────────────

    /**
     * Adds a new snippet and returns it.
     *
     * [title] (trimmed, whitespace-collapsed) and [code] must be non-blank;
     * otherwise null is returned and the shelf is untouched. [tags] are
     * normalized to lowercase without a leading `#` and deduplicated.
     */
    fun add(
        title: String,
        code: String,
        language: SnippetLanguage = SnippetLanguage.TEXT,
        description: String = "",
        tags: List<String> = emptyList(),
        favorite: Boolean = false,
        nowMillis: Long = clock(),
    ): CodeSnippet? {
        val cleanTitle = normalizeSnippetTitle(title) ?: return null
        if (code.isBlank()) return null
        return synchronized(lock) {
            val current = _state.value.snippets
            val taken = current.mapTo(HashSet()) { it.id }
            val snippet = CodeSnippet(
                id = nextIdLocked(taken),
                title = cleanTitle,
                code = code,
                description = description.trim(),
                language = language,
                tags = normalizeSnippetTags(tags),
                favorite = favorite,
                useCount = 0,
                createdAtMs = nowMillis,
                updatedAtMs = nowMillis,
                lastUsedAtMs = null,
            )
            _state.value = _state.value.copy(snippets = current + snippet)
            snippet
        }
    }

    /**
     * Partially updates the snippet with [id]; null arguments keep existing
     * values. Returns the updated snippet, or null when [id] is missing or a
     * supplied [title] / [code] is blank (in which case nothing changes).
     */
    fun update(
        id: String,
        title: String? = null,
        code: String? = null,
        language: SnippetLanguage? = null,
        description: String? = null,
        tags: List<String>? = null,
        nowMillis: Long = clock(),
    ): CodeSnippet? {
        val key = id.trim()
        if (key.isEmpty()) return null
        val cleanTitle = if (title != null) normalizeSnippetTitle(title) ?: return null else null
        if (code != null && code.isBlank()) return null
        return synchronized(lock) {
            val current = _state.value.snippets
            val index = current.indexOfFirst { it.id == key }
            if (index < 0) return@synchronized null
            val existing = current[index]
            val updated = existing.copy(
                title = cleanTitle ?: existing.title,
                code = code ?: existing.code,
                language = language ?: existing.language,
                description = description?.trim() ?: existing.description,
                tags = tags?.let { normalizeSnippetTags(it) } ?: existing.tags,
                updatedAtMs = nowMillis,
            )
            val next = current.toMutableList()
            next[index] = updated
            _state.value = _state.value.copy(snippets = next)
            updated
        }
    }

    /** Removes the snippet with [id]. Returns true when something was deleted. */
    fun delete(id: String): Boolean {
        val key = id.trim()
        if (key.isEmpty()) return false
        return synchronized(lock) {
            val current = _state.value.snippets
            if (current.none { it.id == key }) return@synchronized false
            _state.value = _state.value.copy(snippets = current.filterNot { it.id == key })
            true
        }
    }

    /**
     * Marks the snippet with [id] as a favorite (or clears the flag when
     * [favorite] is false). Returns the updated snippet, or null if missing.
     */
    fun favorite(id: String, favorite: Boolean = true): CodeSnippet? =
        mutateSnippet(id) { it.copy(favorite = favorite) }

    /** Flips the favorite flag. Returns the updated snippet, or null if missing. */
    fun toggleFavorite(id: String): CodeSnippet? =
        mutateSnippet(id) { it.copy(favorite = !it.favorite) }

    /**
     * Records one use of the snippet with [id] at [nowMillis]: increments
     * [CodeSnippet.useCount] (saturating at `Int.MAX_VALUE`) and stamps
     * [CodeSnippet.lastUsedAtMs]. Does not change `updatedAtMs` or `code`.
     */
    fun recordUse(id: String, nowMillis: Long = clock()): CodeSnippet? = mutateSnippet(id) { snippet ->
        val nextCount = if (snippet.useCount >= Int.MAX_VALUE) Int.MAX_VALUE else snippet.useCount + 1
        snippet.copy(useCount = nextCount, lastUsedAtMs = nowMillis)
    }

    private fun mutateSnippet(id: String, transform: (CodeSnippet) -> CodeSnippet): CodeSnippet? {
        val key = id.trim()
        if (key.isEmpty()) return null
        return synchronized(lock) {
            val current = _state.value.snippets
            val index = current.indexOfFirst { it.id == key }
            if (index < 0) return@synchronized null
            val existing = current[index]
            val updated = transform(existing)
            if (updated == existing) return@synchronized existing
            val next = current.toMutableList()
            next[index] = updated
            _state.value = _state.value.copy(snippets = next)
            updated
        }
    }

    // ── Template expansion ────────────────────────────────────────────────

    /** Extracts the template variables of the snippet with [id], or null if missing. */
    fun variablesOf(id: String): List<SnippetVariable>? = get(id)?.let { SnippetTemplateEngine.extractVariables(it.code) }

    /**
     * Expands the snippet with [id] using [vars] without mutating the shelf
     * (previews and repeated expansions do not affect frecency). Returns null
     * when [id] does not exist.
     */
    fun expandSnippet(id: String, vars: Map<String, String> = emptyMap()): SnippetExpansion? {
        val snippet = get(id) ?: return null
        return SnippetTemplateEngine.expandTemplate(snippet.code, vars).copy(snippetId = snippet.id)
    }

    /**
     * Expands the snippet with [id] and records one use (frequency + recency)
     * at [nowMillis]. Returns null when [id] does not exist.
     */
    fun useSnippet(
        id: String,
        vars: Map<String, String> = emptyMap(),
        nowMillis: Long = clock(),
    ): SnippetExpansion? {
        val updated = recordUse(id, nowMillis) ?: return null
        return SnippetTemplateEngine.expandTemplate(updated.code, vars).copy(snippetId = updated.id)
    }

    // ── Filtering + frecency ranking ──────────────────────────────────────

    /**
     * Filters snippets in shelf order.
     *
     * @param language only snippets in this language
     * @param tag only snippets carrying this tag (case-insensitive, optional `#`)
     * @param favoriteOnly only favorites
     * @param query whitespace-separated terms that must all appear somewhere in
     *   title, description, code, language or tags (case-insensitive)
     */
    fun filter(
        language: SnippetLanguage? = null,
        tag: String? = null,
        favoriteOnly: Boolean = false,
        query: String? = null,
    ): List<CodeSnippet> {
        val normalizedTag = tag?.let { normalizeSnippetTag(it) }?.takeIf { it.isNotEmpty() }
        val terms = query
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.split(SNIPPET_WHITESPACE)
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        if (language == null && normalizedTag == null && !favoriteOnly && terms.isEmpty()) {
            return _state.value.snippets
        }
        return _state.value.snippets.filter { snippet ->
            if (language != null && snippet.language != language) return@filter false
            if (favoriteOnly && !snippet.favorite) return@filter false
            if (normalizedTag != null && normalizedTag !in snippet.tags) return@filter false
            if (terms.isNotEmpty()) {
                val haystack = buildString {
                    append(snippet.title.lowercase(Locale.ROOT)).append(' ')
                    append(snippet.description.lowercase(Locale.ROOT)).append(' ')
                    append(snippet.code.lowercase(Locale.ROOT)).append(' ')
                    append(snippet.language.label.lowercase(Locale.ROOT)).append(' ')
                    append(snippet.language.name.lowercase(Locale.ROOT)).append(' ')
                    append(snippet.tags.joinToString(" "))
                }
                if (!terms.all { it in haystack }) return@filter false
            }
            true
        }
    }

    /**
     * Frecency score for [snippet] at [nowMillis].
     *
     * `frequency = 1 + ln(1 + useCount)` multiplied by a recency weight that
     * halves every [RECENCY_HALF_LIFE_MS] since the last use, with a floor of
     * [MIN_RECENCY_WEIGHT] so an old but frequently used snippet still beats a
     * never-used one. Never-used snippets score `0.0`; future timestamps clamp
     * to full recency `1.0`.
     */
    fun frecencyScore(snippet: CodeSnippet, nowMillis: Long = clock()): Double {
        if (snippet.useCount <= 0) return 0.0
        val frequency = 1.0 + ln(1.0 + snippet.useCount.toDouble())
        val reference = snippet.lastUsedAtMs ?: snippet.updatedAtMs.takeIf { it > 0L }
        val recencyWeight = when {
            reference == null -> MIN_RECENCY_WEIGHT
            reference >= nowMillis -> 1.0
            else -> {
                val ageMs = nowMillis - reference
                val decay = 0.5.pow(ageMs.toDouble() / RECENCY_HALF_LIFE_MS.toDouble())
                MIN_RECENCY_WEIGHT + (1.0 - MIN_RECENCY_WEIGHT) * decay
            }
        }
        return frequency * recencyWeight
    }

    /** Frecency score for the snippet with [id], or null when missing. */
    fun frecencyScore(id: String, nowMillis: Long = clock()): Double? =
        get(id)?.let { frecencyScore(it, nowMillis) }

    /**
     * Returns snippets matching the filter options ordered by frecency, highest
     * first. Ties break by favorite, most recent use, use count, then title
     * (case-insensitive) and id so ordering is fully deterministic.
     *
     * @param limit optional maximum number of results (0 yields empty)
     */
    fun rankedSnippets(
        nowMillis: Long = clock(),
        language: SnippetLanguage? = null,
        tag: String? = null,
        favoriteOnly: Boolean = false,
        query: String? = null,
        limit: Int? = null,
    ): List<CodeSnippet> {
        val candidates = filter(
            language = language,
            tag = tag,
            favoriteOnly = favoriteOnly,
            query = query,
        )
        val sorted = candidates.sortedWith(
            compareByDescending<CodeSnippet> { frecencyScore(it, nowMillis) }
                .thenByDescending { it.favorite }
                .thenByDescending { it.lastUsedAtMs ?: Long.MIN_VALUE }
                .thenByDescending { it.useCount }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.id },
        )
        return if (limit == null) sorted else sorted.take(limit.coerceAtLeast(0))
    }

    // ── JSON export / import ───────────────────────────────────────────────

    /** Builds a fresh backup envelope snapshot of the shelf. */
    fun exportBackup(nowMillis: Long = clock()): SnippetShelfBackup =
        SnippetShelfBackup(
            schemaVersion = BACKUP_SCHEMA_VERSION,
            exportedAtMs = nowMillis,
            snippets = _state.value.snippets,
        )

    /** Serializes the shelf as a versioned JSON backup (pretty by default). */
    fun exportJson(pretty: Boolean = true, nowMillis: Long = clock()): String {
        val json = if (pretty) SNIPPET_SHELF_PRETTY_JSON else SNIPPET_SHELF_COMPACT_JSON
        return json.encodeToString(exportBackup(nowMillis))
    }

    /**
     * Parses and imports a JSON backup produced by [exportJson].
     *
     * Malformed JSON, blank input and unsupported schema versions produce
     * [SnippetImportResult.Failure] without touching the shelf. See
     * [importBackup] for merge / replace semantics.
     */
    fun importJson(
        jsonText: String,
        mode: SnippetImportMode = SnippetImportMode.MERGE,
        nowMillis: Long = clock(),
    ): SnippetImportResult {
        if (jsonText.isBlank()) return SnippetImportResult.Failure("JSON payload is empty")
        val backup = try {
            SNIPPET_SHELF_PRETTY_JSON.decodeFromString<SnippetShelfBackup>(jsonText)
        } catch (e: SerializationException) {
            return SnippetImportResult.Failure("Invalid snippet shelf JSON: ${e.message ?: "parse error"}")
        } catch (e: IllegalArgumentException) {
            return SnippetImportResult.Failure("Invalid snippet shelf JSON: ${e.message ?: "parse error"}")
        }
        return importBackup(backup, mode, nowMillis)
    }

    /**
     * Applies an already parsed [backup].
     *
     * Entries with blank title or code are skipped. Blank ids receive a fresh
     * generated id, tags are normalized, negative counters/timestamps are
     * clamped and missing timestamps fall back to [nowMillis].
     *
     * In [SnippetImportMode.MERGE] new ids are appended and an existing id is
     * replaced only when the incoming `updatedAtMs` is strictly newer; stale
     * or duplicate entries count as `skipped`. In [SnippetImportMode.REPLACE]
     * the shelf is rebuilt from the payload in order (later duplicate ids
     * overwrite earlier ones).
     */
    fun importBackup(
        backup: SnippetShelfBackup,
        mode: SnippetImportMode = SnippetImportMode.MERGE,
        nowMillis: Long = clock(),
    ): SnippetImportResult {
        if (backup.schemaVersion < 1 || backup.schemaVersion > BACKUP_SCHEMA_VERSION) {
            return SnippetImportResult.Failure(
                "Unsupported snippet backup schema version ${backup.schemaVersion} " +
                    "(supported: 1..$BACKUP_SCHEMA_VERSION)",
            )
        }
        return synchronized(lock) {
            val working = if (mode == SnippetImportMode.REPLACE) {
                mutableListOf<CodeSnippet>()
            } else {
                _state.value.snippets.toMutableList()
            }
            val taken = working.mapTo(HashSet()) { it.id }
            var imported = 0
            var updated = 0
            var skipped = 0

            for (raw in backup.snippets) {
                val normalized = normalizeImportedSnippet(raw, taken, nowMillis)
                if (normalized == null) {
                    skipped += 1
                    continue
                }
                taken += normalized.id
                val index = working.indexOfFirst { it.id == normalized.id }
                if (index < 0) {
                    working += normalized
                    imported += 1
                } else {
                    val existing = working[index]
                    val shouldReplace = mode == SnippetImportMode.REPLACE ||
                        normalized.updatedAtMs > existing.updatedAtMs
                    if (shouldReplace) {
                        working[index] = normalized
                        updated += 1
                    } else {
                        skipped += 1
                    }
                }
            }

            _state.value = _state.value.copy(snippets = working.toList())
            SnippetImportResult.Success(
                mode = mode,
                imported = imported,
                updated = updated,
                skipped = skipped,
                total = working.size,
            )
        }
    }

    private fun normalizeImportedSnippet(
        raw: CodeSnippet,
        taken: MutableSet<String>,
        nowMillis: Long,
    ): CodeSnippet? {
        val title = normalizeSnippetTitle(raw.title) ?: return null
        if (raw.code.isBlank()) return null
        val rawId = raw.id.trim()
        val id = if (rawId.isEmpty()) nextIdLocked(taken) else rawId
        val createdAtMs = raw.createdAtMs.takeIf { it > 0L }
            ?: raw.updatedAtMs.takeIf { it > 0L }
            ?: nowMillis
        val updatedAtMs = raw.updatedAtMs.takeIf { it > 0L } ?: createdAtMs
        return raw.copy(
            id = id,
            title = title,
            code = raw.code,
            description = raw.description.trim(),
            tags = normalizeSnippetTags(raw.tags),
            useCount = raw.useCount.coerceAtLeast(0),
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            lastUsedAtMs = raw.lastUsedAtMs?.takeIf { it >= 0L },
        )
    }

    private fun nextIdLocked(taken: MutableSet<String>): String {
        var base = idGenerator().trim()
        if (base.isEmpty()) {
            fallbackIdCounter += 1
            base = "snip-local-$fallbackIdCounter"
        }
        var candidate = base
        var suffix = 2
        while (candidate in taken) {
            candidate = "$base-$suffix"
            suffix += 1
        }
        taken += candidate
        return candidate
    }

    companion object {
        /** Current JSON backup envelope version. */
        const val BACKUP_SCHEMA_VERSION: Int = 1

        /** Recency half-life used by frecency ranking: seven days. */
        const val RECENCY_HALF_LIFE_MS: Long = 7L * 24L * 60L * 60L * 1000L

        /** Old-but-proven snippets never decay below this fraction of their frequency score. */
        const val MIN_RECENCY_WEIGHT: Double = 0.05

        /**
         * Built-in developer snippets covering Blood CLI, XR logcat, adb, git
         * and the workspace manifest. Ids are stable (`seed-*`) so merge
         * imports can update them cleanly.
         */
        fun defaultSnippets(nowMillis: Long = 0L): List<CodeSnippet> {
            fun seed(
                id: String,
                title: String,
                code: String,
                language: SnippetLanguage,
                description: String,
                tags: List<String>,
                favorite: Boolean = false,
            ): CodeSnippet = CodeSnippet(
                id = id,
                title = title,
                code = code,
                description = description,
                language = language,
                tags = tags,
                favorite = favorite,
                createdAtMs = nowMillis,
                updatedAtMs = nowMillis,
            )

            return listOf(
                seed(
                    id = "seed-blood-check",
                    title = "Typecheck Blood XR package",
                    code = "blood check {{package:xr-engine}}",
                    language = SnippetLanguage.SHELL,
                    description = "Typecheck + ownership pass for a Blood XR package before building.",
                    tags = listOf("blood", "xr", "check", "compiler"),
                    favorite = true,
                ),
                seed(
                    id = "seed-blood-test",
                    title = "Run Blood package tests",
                    code = "blood test {{package:xr-engine}}",
                    language = SnippetLanguage.SHELL,
                    description = "Run the Blood package test suite (do not run alongside blood check).",
                    tags = listOf("blood", "xr", "test"),
                ),
                seed(
                    id = "seed-blood-build-wasm",
                    title = "Build Blood XR plugin for WebAssembly",
                    code = "blood build {{package:xr-engine}} --target wasm32-unknown-unknown --emit cdylib -o {{output:dist/blood-aura.wasm}}",
                    language = SnippetLanguage.SHELL,
                    description = "Compile an XR package to a WebAssembly cdylib for the web showcase.",
                    tags = listOf("blood", "xr", "wasm", "build"),
                ),
                seed(
                    id = "seed-blood-build-android",
                    title = "Build Blood XR plugin for Android ARM64",
                    code = "blood build {{package:xr-engine}} --target android-arm64 --emit cdylib -o {{output:dist/libblood_aura_xr.so}}",
                    language = SnippetLanguage.SHELL,
                    description = "Compile an XR package to libblood_aura_xr.so for XREAL Aura via JNI.",
                    tags = listOf("blood", "xr", "android", "build"),
                ),
                seed(
                    id = "seed-blood-map",
                    title = "Inspect bxr signatures",
                    code = "blood map --sig '{{pattern:bxr.*}}'",
                    language = SnippetLanguage.SHELL,
                    description = "Print package signatures matching a glob, e.g. bxr.* or aura_*.",
                    tags = listOf("blood", "xr", "signature", "reference"),
                ),
                seed(
                    id = "seed-blood-workspace",
                    title = "Blood workspace manifest",
                    code = "Workspace {\n    members: [{{members:\"vendor/blood-xr/engine/*\", \"xr-engine\"}}]\n    toolchain: \"{{toolchain:0.0.28}}\"\n}",
                    language = SnippetLanguage.BLOOD,
                    description = "Minimal workspace.blood listing XR members and pinned compiler toolchain.",
                    tags = listOf("blood", "xr", "workspace", "config"),
                ),
                seed(
                    id = "seed-git-undo-commit",
                    title = "Undo last commit but keep changes",
                    code = "git reset --soft HEAD~{{count:1}}",
                    language = SnippetLanguage.GIT,
                    description = "Move HEAD back N commits while staging all changes for re-commit.",
                    tags = listOf("git", "reset", "undo"),
                ),
                seed(
                    id = "seed-git-log",
                    title = "Pretty one-line graph log",
                    code = "git log --oneline --graph --decorate --all -n {{limit:20}}",
                    language = SnippetLanguage.GIT,
                    description = "Compact decorated history across all branches.",
                    tags = listOf("git", "log", "history"),
                ),
                seed(
                    id = "seed-git-branch-contains",
                    title = "Find branch containing a commit",
                    code = "git branch --contains {{commit:HEAD}} --all",
                    language = SnippetLanguage.GIT,
                    description = "List local and remote branches that contain the given commit.",
                    tags = listOf("git", "branch", "debug"),
                ),
                seed(
                    id = "seed-adb-xr-logs",
                    title = "Stream Blood XR logcat tags",
                    code = "adb logcat -s BloodXrHost BloodAuraXr BloodXrReload",
                    language = SnippetLanguage.ADB,
                    description = "Watch XR host, Aura stage and hot-reload logs from an attached Aura device.",
                    tags = listOf("adb", "xr", "logcat", "debug"),
                    favorite = true,
                ),
                seed(
                    id = "seed-adb-meminfo",
                    title = "Inspect app memory usage",
                    code = "adb shell dumpsys meminfo {{package:com.bloodaura}}",
                    language = SnippetLanguage.ADB,
                    description = "Dump Java heap + native allocations for the Blood Aura app process.",
                    tags = listOf("adb", "memory", "perf"),
                ),
                seed(
                    id = "seed-adb-install",
                    title = "Install debug APK",
                    code = "adb install -r {{apk}}",
                    language = SnippetLanguage.ADB,
                    description = "Reinstall an APK in place, keeping existing app data.",
                    tags = listOf("adb", "install", "deploy"),
                ),
                seed(
                    id = "seed-adb-devices",
                    title = "List connected ADB devices",
                    code = "adb devices -l",
                    language = SnippetLanguage.ADB,
                    description = "Show serials, models and transports of attached devices.",
                    tags = listOf("adb", "device"),
                ),
                seed(
                    id = "seed-adb-xr-display",
                    title = "Filter XR display diagnostics",
                    code = "adb shell dumpsys display | grep -i '{{filter:xreal}}'",
                    language = SnippetLanguage.ADB,
                    description = "Grep the display service dump for XR panel / refresh information.",
                    tags = listOf("adb", "xr", "display", "debug"),
                ),
            )
        }
    }
}
