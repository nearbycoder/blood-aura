package com.bloodaura.voice.journal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** Who produced a [TranscriptTurn]. */
@Serializable
enum class TranscriptSpeaker {
    USER,
    ASSISTANT,
    TOOL,
    SYSTEM,
}

/**
 * One stored turn of the local voice transcript journal.
 *
 * @property id stable unique identifier; importing a turn with an existing id upserts it.
 * @property sessionId groups turns belonging to one voice conversation session.
 * @property timestampMs wall-clock epoch milliseconds when the turn was spoken.
 * @property text transcript content. Sensitive spans are masked by [TranscriptRedactor]
 *   when local redaction or export redaction is applied.
 * @property language BCP-47-ish language tag (defaults to `en`).
 * @property voiceId NeuTTS voice id used for assistant speech, when applicable.
 * @property executedToolNames names of spatial tools invoked while producing this turn.
 * @property latencyMs pipeline latency in milliseconds (clamped to non-negative).
 * @property pinned pinned turns are exempt from TTL expiry and max-turns cap eviction.
 * @property redacted true when this turn has been scrubbed or was imported/exported sanitized.
 */
@Serializable
data class TranscriptTurn(
    val id: String,
    val sessionId: String,
    val timestampMs: Long,
    val speaker: TranscriptSpeaker,
    val text: String,
    val language: String = "en",
    val voiceId: String? = null,
    val executedToolNames: List<String> = emptyList(),
    val latencyMs: Long = 0L,
    val pinned: Boolean = false,
    val redacted: Boolean = false,
) {
    val isPinned: Boolean get() = pinned
    val isRedacted: Boolean get() = redacted
    val hasExecutedTools: Boolean get() = executedToolNames.isNotEmpty()

    val wordCount: Int
        get() {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return 0
            return trimmed.split(WHITESPACE).size
        }

    companion object {
        private val WHITESPACE = Regex("\\s+")
    }
}

/**
 * Local retention and persistence policy for [VoiceTranscriptJournal].
 *
 * @property maxTurns maximum number of stored turns (default 2,000). Pinned turns are
 *   never evicted to satisfy this cap.
 * @property ttlMs maximum age of an unpinned turn in milliseconds, or null for no expiry.
 *   A turn expires once `nowMs - timestampMs >= ttlMs`.
 * @property ephemeralNoSave when true the journal stays in memory only: persisted data is
 *   not loaded, state is never written to the backing store, and switching into this mode
 *   clears any previously persisted snapshot.
 */
@Serializable
data class TranscriptRetentionPolicy(
    val maxTurns: Int = DEFAULT_MAX_TURNS,
    val ttlMs: Long? = TTL_30_DAYS_MS,
    val ephemeralNoSave: Boolean = false,
) {
    init {
        require(maxTurns > 0) { "maxTurns must be positive (was $maxTurns)" }
        require(ttlMs == null || ttlMs > 0L) { "ttlMs must be positive or null (was $ttlMs)" }
    }

    val isEphemeralNoSave: Boolean get() = ephemeralNoSave
    val hasTtl: Boolean get() = ttlMs != null

    companion object {
        const val DAY_MS: Long = 24L * 60L * 60L * 1_000L
        const val DEFAULT_MAX_TURNS: Int = 2_000

        const val TTL_7_DAYS_MS: Long = 7L * DAY_MS
        const val TTL_30_DAYS_MS: Long = 30L * DAY_MS
        const val TTL_90_DAYS_MS: Long = 90L * DAY_MS

        /** 7-day TTL, 2,000-turn cap, persisted locally. */
        val SEVEN_DAYS: TranscriptRetentionPolicy =
            TranscriptRetentionPolicy(ttlMs = TTL_7_DAYS_MS)

        /** 30-day TTL, 2,000-turn cap, persisted locally (default). */
        val THIRTY_DAYS: TranscriptRetentionPolicy =
            TranscriptRetentionPolicy(ttlMs = TTL_30_DAYS_MS)

        /** 90-day TTL, 2,000-turn cap, persisted locally. */
        val NINETY_DAYS: TranscriptRetentionPolicy =
            TranscriptRetentionPolicy(ttlMs = TTL_90_DAYS_MS)

        /** In-memory-only privacy mode: no loading or saving to the backing store. */
        val EPHEMERAL_NO_SAVE: TranscriptRetentionPolicy =
            TranscriptRetentionPolicy(ttlMs = null, ephemeralNoSave = true)

        val DEFAULT: TranscriptRetentionPolicy = THIRTY_DAYS

        /** Builds a custom TTL policy expressed in whole days. */
        fun forTtlDays(days: Int, maxTurns: Int = DEFAULT_MAX_TURNS): TranscriptRetentionPolicy {
            require(days > 0) { "days must be positive (was $days)" }
            return TranscriptRetentionPolicy(maxTurns = maxTurns, ttlMs = days * DAY_MS)
        }
    }
}

/** Result of applying [TranscriptRedactor] to one string. */
data class RedactionResult(
    val text: String,
    val redacted: Boolean,
    val replacements: Int = 0,
) {
    val changed: Boolean get() = redacted
}

/**
 * Privacy auto-redactor for transcript content.
 *
 * Scrubs email addresses, phone numbers, 16-digit credit-card-shaped runs, SSNs,
 * Bearer/API/JWT tokens and `key=value` secret assignments. Matching is intentionally
 * conservative so ordinary spoken phrases (including dates, versions and IP addresses)
 * stay readable. Redaction is deterministic and idempotent.
 *
 * Redaction runs before local storage (when enabled) and ALWAYS runs for share exports
 * (Markdown, JSON archive and SRT) regardless of the local storage setting.
 */
object TranscriptRedactor {
    const val MASK: String = "[REDACTED]"
    const val EMAIL_MASK: String = "[REDACTED_EMAIL]"
    const val PHONE_MASK: String = "[REDACTED_PHONE]"
    const val CARD_MASK: String = "[REDACTED_CARD]"
    const val SSN_MASK: String = "[REDACTED_SSN]"
    const val TOKEN_MASK: String = "[REDACTED_TOKEN]"

    private const val SECRET_KEY_NAMES =
        "(?:api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|" +
            "client[_-]?secret|authorization|password|passcode|passphrase|" +
            "passwd|pwd|secret|token)"

    private class Rule(
        val regex: Regex,
        val transform: (MatchResult) -> String,
    )

    private val rules: List<Rule> = listOf(
        // Email addresses.
        Rule(
            Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"""),
        ) { EMAIL_MASK },
        // Authorization headers such as "Bearer <token>".
        Rule(
            Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{3,}[A-Za-z0-9_~+/=-]"""),
        ) { "Bearer $TOKEN_MASK" },
        // JWTs.
        Rule(
            Regex("""\beyJ[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{4,}\b"""),
        ) { TOKEN_MASK },
        // OpenAI / Anthropic-style API keys.
        Rule(
            Regex("""\b(?:sk|pk|rk)-[A-Za-z0-9_-]{8,}\b"""),
        ) { TOKEN_MASK },
        // GitHub tokens.
        Rule(
            Regex("""\bgh[pousr]_[A-Za-z0-9]{10,}\b"""),
        ) { TOKEN_MASK },
        // AWS access key ids.
        Rule(
            Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        ) { TOKEN_MASK },
        // Slack tokens.
        Rule(
            Regex("""\bxox[baprs]-[A-Za-z0-9-]{8,}\b"""),
        ) { TOKEN_MASK },
        // Google API keys.
        Rule(
            Regex("""\bAIza[0-9A-Za-z_-]{20,}\b"""),
        ) { TOKEN_MASK },
        // Hugging Face tokens.
        Rule(
            Regex("""\bhf_[A-Za-z0-9]{8,}\b"""),
        ) { TOKEN_MASK },
        // JSON-style quoted key/value secrets: "token": "value".
        Rule(
            Regex("""(?i)(["'])($SECRET_KEY_NAMES)\1(\s*[:=]\s*)(["'])([^"'\r\n]*?)\4"""),
        ) { m ->
            val quote = m.groupValues[1]
            quote + m.groupValues[2] + quote + m.groupValues[3] +
                m.groupValues[4] + TOKEN_MASK + m.groupValues[4]
        },
        // Bare key with quoted value: token="value".
        Rule(
            Regex("""(?i)\b($SECRET_KEY_NAMES)\b(\s*[:=]\s*)(["'])([^"'\r\n]+?)\3"""),
        ) { m ->
            m.groupValues[1] + m.groupValues[2] + m.groupValues[3] +
                TOKEN_MASK + m.groupValues[3]
        },
        // Bare key/value assignment: token=value, password: hunter2.
        Rule(
            Regex("""(?i)\b($SECRET_KEY_NAMES)\b(\s*[:=]\s*)([^\s"'&,;}]+)"""),
        ) { m -> m.groupValues[1] + m.groupValues[2] + TOKEN_MASK },
        // Spoken secrets such as "my password is hunter2" (conservative).
        Rule(
            Regex(
                """(?i)\b((?:my\s+)?(?:password|passcode|api[ _-]?key|access[ _-]?token|secret|token)\s+is\s+)([^\s,;"'\\]{4,})""",
            ),
        ) { m ->
            val value = m.groupValues[2]
            if (looksLikeSpokenSecret(value)) m.groupValues[1] + TOKEN_MASK else m.value
        },
        // Social Security numbers (###-##-####).
        Rule(
            Regex("""(?<![\dA-Za-z-])\d{3}-\d{2}-\d{4}(?![\dA-Za-z-])"""),
        ) { SSN_MASK },
        // Credit-card-shaped 16-digit runs, contiguous or grouped (4-4-4-4 etc.).
        Rule(
            Regex("""(?<![\dA-Za-z-])(?:\d[ -]?){15}\d(?![\dA-Za-z-])"""),
        ) { CARD_MASK },
        // Phone numbers with optional country code, parentheses and separators.
        Rule(
            Regex(
                """(?<![A-Za-z0-9._-])(?:\+\d{1,3}[\s.-]?)?(?:\(\d{2,4}\)|\d{2,4})[\s.-]?\d{2,4}[\s.-]?\d{2,4}(?![A-Za-z0-9_-])(?!\.\d)""",
            ),
        ) { m ->
            val raw = m.value
            val digits = raw.count { it.isDigit() }
            if (digits in 7..15 && !looksLikeDate(raw)) PHONE_MASK else raw
        },
        // Local 7-digit phone numbers such as 555-1234 or (555) 1234.
        Rule(
            Regex(
                """(?<![A-Za-z0-9._-])(?:\(\d{3}\)\s*|\d{3}[-.\s])\d{4}(?![A-Za-z0-9_-])(?!\.\d)""",
            ),
        ) { PHONE_MASK },
    )

    private val dateLikeRegex = Regex(
        """(?:\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4})""",
    )

    private fun looksLikeSpokenSecret(value: String): Boolean =
        value.length >= 8 || value.any { it.isDigit() || !it.isLetterOrDigit() }

    private fun looksLikeDate(value: String): Boolean = dateLikeRegex.matches(value.trim())

    /** Returns [text] with recognized sensitive spans replaced by typed masks. */
    fun redactResult(text: String): RedactionResult {
        if (text.isEmpty()) return RedactionResult(text = text, redacted = false, replacements = 0)
        var current = text
        var totalReplacements = 0
        for (rule in rules) {
            var ruleReplacements = 0
            current = rule.regex.replace(current) { match ->
                val replacement = rule.transform(match)
                if (replacement != match.value) ruleReplacements += 1
                replacement
            }
            totalReplacements += ruleReplacements
        }
        return RedactionResult(
            text = current,
            redacted = totalReplacements > 0,
            replacements = totalReplacements,
        )
    }

    /** Returns [text] with recognized sensitive spans scrubbed. Idempotent. */
    fun redact(text: String): String = redactResult(text).text

    /** True when [text] contains at least one recognized sensitive span. */
    fun containsSensitive(text: String): Boolean = redactResult(text).redacted

    /**
     * Returns a sanitized copy of [turn] with sensitive spans scrubbed from its text,
     * session id, voice id and executed tool names. [TranscriptTurn.redacted] is set when
     * anything changed; already-redacted unchanged turns are returned as-is.
     */
    fun redactTurn(turn: TranscriptTurn): TranscriptTurn {
        val textResult = redactResult(turn.text)
        val sessionResult = redactResult(turn.sessionId)
        val voiceResult = turn.voiceId?.let { redactResult(it) }
        val toolResults = turn.executedToolNames.map { redactResult(it) }
        val anyChanged = textResult.redacted ||
            sessionResult.redacted ||
            voiceResult?.redacted == true ||
            toolResults.any { it.redacted }
        if (!anyChanged) return turn
        return turn.copy(
            sessionId = sessionResult.text,
            text = textResult.text,
            voiceId = voiceResult?.text,
            executedToolNames = toolResults.map { it.text },
            redacted = true,
        )
    }
}

/**
 * Mutable state exposed by [VoiceTranscriptJournal] as a [StateFlow].
 */
@Serializable
data class TranscriptJournalState(
    val turns: List<TranscriptTurn> = emptyList(),
    val policy: TranscriptRetentionPolicy = TranscriptRetentionPolicy.DEFAULT,
    val redactOnStore: Boolean = true,
    val totalAppendedCount: Long = 0L,
    val evictedByCapCount: Long = 0L,
    val purgedByTtlCount: Long = 0L,
    val lastPurgeAtMs: Long = 0L,
) {
    val turnCount: Int get() = turns.size
    val pinnedCount: Int get() = turns.count { it.pinned }
    val redactedCount: Int get() = turns.count { it.redacted }
    val isEmpty: Boolean get() = turns.isEmpty()
    val isNotEmpty: Boolean get() = turns.isNotEmpty()
    val latestTurn: TranscriptTurn? get() = turns.lastOrNull()
    val totalRemovedCount: Long get() = evictedByCapCount + purgedByTtlCount
    val isEphemeralNoSave: Boolean get() = policy.ephemeralNoSave

    /** Distinct session ids in chronological order of their first stored turn. */
    val sessionIds: List<String> get() = turns.map { it.sessionId }.distinct()
    val sessionCount: Int get() = sessionIds.size

    fun turnsInSession(sessionId: String): List<TranscriptTurn> =
        turns.filter { it.sessionId == sessionId }

    fun turnById(id: String): TranscriptTurn? = turns.firstOrNull { it.id == id }
}

/** Filter parameters for [VoiceTranscriptJournal.search]. */
@Serializable
data class TranscriptSearchFilter(
    val query: String = "",
    val sessionId: String? = null,
    val speaker: TranscriptSpeaker? = null,
    val language: String? = null,
    val pinnedOnly: Boolean = false,
    val toolExecutedOnly: Boolean = false,
    /** Inclusive lower timestamp bound. */
    val fromMs: Long? = null,
    /** Inclusive upper timestamp bound. */
    val toMs: Long? = null,
    val newestFirst: Boolean = false,
) {
    val hasQuery: Boolean get() = query.isNotBlank()
    val hasDateRange: Boolean get() = fromMs != null || toMs != null
}

/** Counts produced by one retention pass. */
data class TranscriptMaintenanceResult(
    val purgedByTtlCount: Int = 0,
    val evictedByCapCount: Int = 0,
) {
    val totalRemoved: Int get() = purgedByTtlCount + evictedByCapCount
    val removedCount: Int get() = totalRemoved
    val changed: Boolean get() = totalRemoved > 0
}

/** Result of [VoiceTranscriptJournal.importJson]. */
data class TranscriptImportResult(
    val imported: List<TranscriptTurn> = emptyList(),
    val error: String? = null,
) {
    val success: Boolean get() = error == null
    val importedCount: Int get() = imported.size
}

/** Serializable JSON archive envelope used by [TranscriptExporter.exportJson]. */
@Serializable
data class TranscriptArchive(
    val schemaVersion: Int = TranscriptExporter.ARCHIVE_SCHEMA_VERSION,
    val exportedAtMs: Long = 0L,
    val redacted: Boolean = true,
    val turns: List<TranscriptTurn> = emptyList(),
) {
    val turnCount: Int get() = turns.size
}

/** Optional persistence seam for [VoiceTranscriptJournal]. */
interface TranscriptJournalStore {
    /** Returns the persisted snapshot document, or null when nothing is stored. */
    fun load(): String?

    /** Persists the snapshot document. */
    fun save(json: String)

    /** Removes persisted data (used by wipeAll and ephemeral privacy transitions). */
    fun clear() {
        save("")
    }
}

typealias VoiceTranscriptStore = TranscriptJournalStore

/** In-memory store for tests, previews and ephemeral hosts. */
class InMemoryTranscriptJournalStore(initialJson: String? = null) : TranscriptJournalStore {
    var json: String? = initialJson
        private set

    var saveCount: Int = 0
        private set

    var clearCount: Int = 0
        private set

    override fun load(): String? = json

    override fun save(json: String) {
        this.json = json
        saveCount += 1
    }

    override fun clear() {
        json = null
        clearCount += 1
    }
}

typealias InMemoryVoiceTranscriptStore = InMemoryTranscriptJournalStore

/** File-backed store writing the journal snapshot as UTF-8 JSON. */
class JsonFileTranscriptJournalStore(val file: File) : TranscriptJournalStore {
    override fun load(): String? = if (file.isFile) file.readText() else null

    override fun save(json: String) {
        file.absoluteFile.parentFile?.mkdirs()
        file.writeText(json)
    }

    override fun clear() {
        if (file.exists()) file.delete()
    }
}

typealias JsonFileVoiceTranscriptStore = JsonFileTranscriptJournalStore

@Serializable
internal data class TranscriptJournalSnapshot(
    val schemaVersion: Int = 1,
    val turns: List<TranscriptTurn> = emptyList(),
    val policy: TranscriptRetentionPolicy? = null,
    val redactOnStore: Boolean? = null,
    val totalAppendedCount: Long = 0L,
    val evictedByCapCount: Long = 0L,
    val purgedByTtlCount: Long = 0L,
)

/**
 * Multi-format share exporter for transcript turns.
 *
 * Every export method passes turns through [TranscriptRedactor] unconditionally so
 * Markdown, JSON archives and SRT subtitles never leak recognized sensitive spans,
 * even when local storage redaction was disabled.
 */
object TranscriptExporter {
    const val DEFAULT_MARKDOWN_TITLE: String = "Voice Transcript"
    const val ARCHIVE_SCHEMA_VERSION: Int = 1

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    private val compactJson = Json {
        encodeDefaults = true
    }

    private val parserJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private fun chronological(turns: List<TranscriptTurn>): List<TranscriptTurn> =
        turns.sortedBy { it.timestampMs }

    private fun isoInstant(timestampMs: Long): String =
        Instant.ofEpochMilli(timestampMs).toString()

    private fun srtTimestamp(ms: Long): String {
        val total = ms.coerceAtLeast(0L)
        val hours = total / 3_600_000L
        val minutes = (total / 60_000L) % 60L
        val seconds = (total / 1_000L) % 60L
        val millis = total % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    private fun estimatedCueDurationMs(turn: TranscriptTurn): Long =
        (turn.text.trim().length * 55L).coerceIn(1_200L, 8_000L)

    /**
     * Renders a clean Markdown transcript with speaker headings, ISO-8601 UTC timestamps
     * and optional per-turn metadata. Sensitive spans are ALWAYS redacted.
     */
    fun exportMarkdown(
        turns: List<TranscriptTurn>,
        title: String = DEFAULT_MARKDOWN_TITLE,
        exportedAtMs: Long? = null,
        includeMetadata: Boolean = true,
    ): String {
        val ordered = chronological(turns).map { TranscriptRedactor.redactTurn(it) }
        val safeTitle = TranscriptRedactor.redact(title.trim().ifEmpty { DEFAULT_MARKDOWN_TITLE })
        val out = StringBuilder()
        out.append("# ").append(safeTitle).append("\n\n")

        if (includeMetadata) {
            out.append("_")
            if (exportedAtMs != null) {
                out.append("Exported: ").append(isoInstant(exportedAtMs)).append(" · ")
            }
            val sessionCount = ordered.map { it.sessionId }.distinct().size
            out.append("Turns: ").append(ordered.size)
            out.append(" · Sessions: ").append(sessionCount)
            out.append(" · Privacy: sensitive content redacted_")
            out.append("\n\n")
        }

        if (ordered.isEmpty()) {
            out.append("_No transcript turns._\n")
            return out.toString()
        }

        ordered.forEachIndexed { index, turn ->
            out.append("### ").append(index + 1).append(". ").append(turn.speaker.name)
            out.append(" — ").append(isoInstant(turn.timestampMs)).append("\n\n")
            out.append(turn.text.ifEmpty { "_(empty)_" }).append("\n\n")
            if (includeMetadata) {
                val parts = mutableListOf<String>()
                parts += "session: `${turn.sessionId}`"
                parts += "language: `${turn.language}`"
                turn.voiceId?.let { parts += "voice: `$it`" }
                if (turn.latencyMs > 0L) parts += "latency: `${turn.latencyMs} ms`"
                if (turn.executedToolNames.isNotEmpty()) {
                    parts += "tools: " + turn.executedToolNames.joinToString(", ") { "`$it`" }
                }
                if (turn.pinned) parts += "pinned"
                if (turn.redacted) parts += "redacted"
                out.append("_").append(parts.joinToString(" · ")).append("_\n\n")
            }
        }
        return out.toString().trimEnd() + "\n"
    }

    /**
     * Serializes turns as a redacted [TranscriptArchive] JSON document. Sensitive spans
     * are ALWAYS scrubbed, regardless of local storage settings.
     */
    fun exportJson(
        turns: List<TranscriptTurn>,
        exportedAtMs: Long = 0L,
        pretty: Boolean = true,
    ): String {
        val safeTurns = chronological(turns).map { TranscriptRedactor.redactTurn(it) }
        val archive = TranscriptArchive(
            schemaVersion = ARCHIVE_SCHEMA_VERSION,
            exportedAtMs = exportedAtMs,
            redacted = true,
            turns = safeTurns,
        )
        val codec = if (pretty) prettyJson else compactJson
        return codec.encodeToString(TranscriptArchive.serializer(), archive)
    }

    /**
     * Parses a JSON archive (`{"turns":[...]}`), a bare turn array, or a single turn
     * object. Every imported turn is sanitized through [TranscriptRedactor].
     *
     * @throws SerializationException when the payload is malformed.
     */
    fun importJson(json: String): List<TranscriptTurn> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) throw SerializationException("Empty transcript JSON")
        val root = try {
            parserJson.parseToJsonElement(trimmed)
        } catch (t: Throwable) {
            throw SerializationException("Invalid transcript JSON: ${t.message ?: "parse error"}", t)
        }
        val rawTurns: List<TranscriptTurn> = when (root) {
            is JsonArray -> parserJson.decodeFromJsonElement(
                ListSerializer(TranscriptTurn.serializer()),
                root,
            )
            is JsonObject -> {
                val turnsElement = root["turns"]
                when {
                    turnsElement is JsonArray -> parserJson.decodeFromJsonElement(
                        ListSerializer(TranscriptTurn.serializer()),
                        turnsElement,
                    )
                    root.containsKey("turns") ->
                        throw SerializationException("Expected 'turns' to be a JSON array")
                    root.containsKey("schemaVersion") || root.containsKey("exportedAtMs") ->
                        throw SerializationException("Transcript archive is missing 'turns'")
                    else -> listOf(
                        parserJson.decodeFromJsonElement(TranscriptTurn.serializer(), root),
                    )
                }
            }
            else -> throw SerializationException("Expected a transcript JSON object or array")
        }
        return rawTurns.map { TranscriptRedactor.redactTurn(it) }
    }

    /**
     * Renders an SRT subtitle file from the journal turns. Cue start times come from each
     * turn's timestamp; cue ends are bounded by the next cue start and a readable
     * text-length-based duration. Sensitive spans are ALWAYS redacted.
     */
    fun exportSrt(turns: List<TranscriptTurn>): String {
        val ordered = chronological(turns)
        if (ordered.isEmpty()) return ""
        val out = StringBuilder()
        ordered.forEachIndexed { index, raw ->
            val turn = TranscriptRedactor.redactTurn(raw)
            val start = turn.timestampMs.coerceAtLeast(0L)
            val naturalEnd = start + estimatedCueDurationMs(turn)
            val nextStart = ordered.getOrNull(index + 1)?.timestampMs?.coerceAtLeast(0L)
            val end = if (nextStart != null && nextStart > start) {
                minOf(nextStart, naturalEnd)
            } else {
                naturalEnd
            }
            val safeEnd = if (end <= start) start + 1L else end
            out.append(index + 1).append('\n')
            out.append(srtTimestamp(start)).append(" --> ").append(srtTimestamp(safeEnd)).append('\n')
            val body = turn.text
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
                .ifEmpty { "(empty)" }
            out.append('[').append(turn.speaker.name).append("] ").append(body).append("\n\n")
        }
        return out.toString().trimEnd() + "\n"
    }
}

/**
 * Local voice transcript journal with searchable history, privacy redaction, retention
 * enforcement, optional persistence and Markdown/JSON/SRT export.
 *
 * - Local storage redaction is enabled by default and can be toggled via
 *   [setRedactOnStore]; share exports ALWAYS redact.
 * - Retention (max-turns cap + TTL) is enforced automatically on add, pin changes,
 *   policy changes, imports, searches, exports and explicit [applyRetention] /
 *   [purgeExpired] calls. Pinned turns are exempt from both TTL expiry and cap eviction.
 * - Pass a [TranscriptJournalStore] (for example [JsonFileTranscriptJournalStore]) to
 *   persist the journal across launches. In [TranscriptRetentionPolicy.EPHEMERAL_NO_SAVE]
 *   mode the journal reads/writes only memory and never persists.
 */
class VoiceTranscriptJournal(
    private val store: TranscriptJournalStore? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialPolicy: TranscriptRetentionPolicy = TranscriptRetentionPolicy.DEFAULT,
    initialRedactOnStore: Boolean = true,
    initialTurns: List<TranscriptTurn> = emptyList(),
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val lock = Any()

    private val storeJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var rewriteStoreAfterInit = false

    private val _state: MutableStateFlow<TranscriptJournalState>
    val state: StateFlow<TranscriptJournalState>

    init {
        val initialState = loadInitialState(initialPolicy, initialRedactOnStore, initialTurns)
        _state = MutableStateFlow(initialState)
        state = _state.asStateFlow()
        if (rewriteStoreAfterInit && store != null && !initialState.policy.ephemeralNoSave) {
            store.save(encodeSnapshot(initialState))
        }
    }

    // ── Snapshot / read helpers ─────────────────────────────────────────────

    /** Latest state snapshot (call [applyRetention] or a read helper to force TTL checks). */
    val currentState: TranscriptJournalState get() = _state.value

    val policy: TranscriptRetentionPolicy get() = _state.value.policy
    val redactOnStore: Boolean get() = _state.value.redactOnStore

    /** Current turns, applying retention at the current clock first. */
    val turns: List<TranscriptTurn>
        get() {
            applyRetention(clock())
            return _state.value.turns
        }

    val turnCount: Int get() = turns.size

    fun turnById(id: String): TranscriptTurn? = _state.value.turns.firstOrNull { it.id == id }

    // ── Recording ───────────────────────────────────────────────────────────

    /**
     * Normalizes and stores [turn], redacting it first when [redactOnStore] is enabled.
     * Adding a turn with an existing id replaces that turn. Retention is enforced
     * immediately. Returns the stored (possibly redacted) turn even in the rare case it
     * is immediately expired by policy.
     */
    fun addTurn(turn: TranscriptTurn): TranscriptTurn = synchronized(lock) {
        val now = clock()
        val normalized = normalizeTurn(turn)
        val current = _state.value
        val stored = if (current.redactOnStore) {
            TranscriptRedactor.redactTurn(normalized)
        } else {
            normalized
        }
        val merged = current.turns.filterNot { it.id == stored.id } + stored
        val ordered = merged.sortedBy { it.timestampMs }
        val outcome = retain(ordered, current.policy, now)
        val removed = outcome.purgedByTtl + outcome.evictedByCap
        val updated = current.copy(
            turns = outcome.turns,
            totalAppendedCount = current.totalAppendedCount + 1L,
            evictedByCapCount = current.evictedByCapCount + outcome.evictedByCap,
            purgedByTtlCount = current.purgedByTtlCount + outcome.purgedByTtl,
            lastPurgeAtMs = if (removed > 0) now else current.lastPurgeAtMs,
        )
        _state.value = updated
        persistLocked(updated)
        stored
    }

    /**
     * Convenience builder for [addTurn] that generates an id, timestamps with [clock] and
     * accepts the common metadata fields directly.
     */
    fun record(
        sessionId: String,
        speaker: TranscriptSpeaker,
        text: String,
        language: String = "en",
        voiceId: String? = null,
        executedToolNames: List<String> = emptyList(),
        latencyMs: Long = 0L,
        pinned: Boolean = false,
        timestampMs: Long = clock(),
        id: String = idGenerator(),
    ): TranscriptTurn {
        val resolvedId = id.trim().ifEmpty {
            idGenerator().trim().ifEmpty { UUID.randomUUID().toString() }
        }
        return addTurn(
            TranscriptTurn(
                id = resolvedId,
                sessionId = sessionId,
                timestampMs = timestampMs,
                speaker = speaker,
                text = text,
                language = language,
                voiceId = voiceId,
                executedToolNames = executedToolNames,
                latencyMs = latencyMs,
                pinned = pinned,
            ),
        )
    }

    // ── Search & filtering ──────────────────────────────────────────────────

    /**
     * Case-insensitive full-text search plus structured filters. Multi-word queries
     * require every whitespace-delimited term to appear in the turn text. Date bounds
     * `[fromMs, toMs]` are inclusive. Retention is applied before matching.
     */
    fun search(filter: TranscriptSearchFilter): List<TranscriptTurn> {
        val snapshot = snapshotForRead()
        val terms = if (filter.query.isBlank()) {
            emptyList()
        } else {
            filter.query.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        }
        val language = filter.language?.trim()?.takeIf { it.isNotEmpty() }
        val matched = snapshot.turns.filter { turn ->
            if (filter.sessionId != null && turn.sessionId != filter.sessionId) return@filter false
            if (filter.speaker != null && turn.speaker != filter.speaker) return@filter false
            if (language != null && !turn.language.equals(language, ignoreCase = true)) {
                return@filter false
            }
            if (filter.pinnedOnly && !turn.pinned) return@filter false
            if (filter.toolExecutedOnly && turn.executedToolNames.isEmpty()) return@filter false
            if (filter.fromMs != null && turn.timestampMs < filter.fromMs) return@filter false
            if (filter.toMs != null && turn.timestampMs > filter.toMs) return@filter false
            if (terms.isNotEmpty() && !terms.all { turn.text.contains(it, ignoreCase = true) }) {
                return@filter false
            }
            true
        }
        return if (filter.newestFirst) matched.reversed() else matched
    }

    /** Convenience overload of [search]. */
    @Suppress("LongParameterList")
    fun search(
        query: String = "",
        sessionId: String? = null,
        speaker: TranscriptSpeaker? = null,
        language: String? = null,
        pinnedOnly: Boolean = false,
        toolExecutedOnly: Boolean = false,
        fromMs: Long? = null,
        toMs: Long? = null,
        newestFirst: Boolean = false,
    ): List<TranscriptTurn> = search(
        TranscriptSearchFilter(
            query = query,
            sessionId = sessionId,
            speaker = speaker,
            language = language,
            pinnedOnly = pinnedOnly,
            toolExecutedOnly = toolExecutedOnly,
            fromMs = fromMs,
            toMs = toMs,
            newestFirst = newestFirst,
        ),
    )

    /** Alias for [search] highlighting the filtering role. */
    fun filterTurns(filter: TranscriptSearchFilter): List<TranscriptTurn> = search(filter)

    // ── Pinning ─────────────────────────────────────────────────────────────

    fun pin(id: String): Boolean = setPinned(id, pinned = true)

    fun unpin(id: String): Boolean = setPinned(id, pinned = false)

    /**
     * Pins or unpins a turn by id. Pinning exempts the turn from TTL and cap eviction;
     * unpinning immediately re-evaluates retention. Returns false when [id] is unknown.
     */
    fun setPinned(id: String, pinned: Boolean): Boolean = synchronized(lock) pin@{
        val current = _state.value
        val index = current.turns.indexOfFirst { it.id == id }
        if (index < 0) return@pin false
        val existing = current.turns[index]
        if (existing.pinned == pinned) return@pin true

        val now = clock()
        val updatedTurns = current.turns.toMutableList()
        updatedTurns[index] = existing.copy(pinned = pinned)
        val outcome = retain(updatedTurns.toList(), current.policy, now)
        val removed = outcome.purgedByTtl + outcome.evictedByCap
        val updated = current.copy(
            turns = outcome.turns,
            evictedByCapCount = current.evictedByCapCount + outcome.evictedByCap,
            purgedByTtlCount = current.purgedByTtlCount + outcome.purgedByTtl,
            lastPurgeAtMs = if (removed > 0) now else current.lastPurgeAtMs,
        )
        _state.value = updated
        persistLocked(updated)
        true
    }

    /** Toggles pin state for [id]; returns the new pinned value or null when unknown. */
    fun togglePin(id: String): Boolean? = synchronized(lock) toggle@{
        val existing = _state.value.turns.firstOrNull { it.id == id } ?: return@toggle null
        val target = !existing.pinned
        setPinned(id, target)
        target
    }

    // ── Redaction & retention controls ──────────────────────────────────────

    /**
     * Enables or disables redaction for newly stored turns. Enabling it immediately
     * scrubs every already-stored turn. Disabling it never unmasks prior masks.
     */
    fun setRedactOnStore(enabled: Boolean) = synchronized(lock) redact@{
        val current = _state.value
        if (current.redactOnStore == enabled) return@redact
        val turns = if (enabled) {
            current.turns.map { TranscriptRedactor.redactTurn(it) }
        } else {
            current.turns
        }
        val updated = current.copy(turns = turns, redactOnStore = enabled)
        _state.value = updated
        persistLocked(updated)
    }

    /**
     * Replaces the retention policy and immediately enforces it. Switching into
     * [TranscriptRetentionPolicy.EPHEMERAL_NO_SAVE] clears any persisted snapshot and
     * stops further persistence writes.
     */
    fun setRetentionPolicy(
        policy: TranscriptRetentionPolicy,
        nowMs: Long = clock(),
    ): TranscriptMaintenanceResult = synchronized(lock) {
        val current = _state.value
        if (policy.ephemeralNoSave && !current.policy.ephemeralNoSave) {
            store?.clear()
        }
        val outcome = retain(current.turns, policy, nowMs)
        val removed = outcome.purgedByTtl + outcome.evictedByCap
        val updated = current.copy(
            policy = policy,
            turns = outcome.turns,
            evictedByCapCount = current.evictedByCapCount + outcome.evictedByCap,
            purgedByTtlCount = current.purgedByTtlCount + outcome.purgedByTtl,
            lastPurgeAtMs = if (removed > 0) nowMs else current.lastPurgeAtMs,
        )
        _state.value = updated
        if (!policy.ephemeralNoSave) persistLocked(updated)
        TranscriptMaintenanceResult(
            purgedByTtlCount = outcome.purgedByTtl,
            evictedByCapCount = outcome.evictedByCap,
        )
    }

    /** Enforces TTL expiry and the max-turns cap at [nowMs]. */
    fun applyRetention(nowMs: Long = clock()): TranscriptMaintenanceResult = synchronized(lock) {
        applyRetentionLocked(nowMs)
    }

    /**
     * Runs retention at [nowMs] and returns the number of turns removed (TTL expiry plus
     * cap eviction). Pinned turns are never removed by retention.
     */
    fun purgeExpired(nowMs: Long = clock()): Int = applyRetention(nowMs).totalRemoved

    // ── Wiping ──────────────────────────────────────────────────────────────

    /** Removes every stored turn (including pinned), resets counters and clears the store. */
    fun wipeAll() = synchronized(lock) {
        val current = _state.value
        val updated = current.copy(
            turns = emptyList(),
            totalAppendedCount = 0L,
            evictedByCapCount = 0L,
            purgedByTtlCount = 0L,
            lastPurgeAtMs = 0L,
        )
        _state.value = updated
        store?.clear()
    }

    /** Removes every turn for [sessionId] (including pinned turns); returns removed count. */
    fun wipeSession(sessionId: String): Int = synchronized(lock) wipe@{
        val current = _state.value
        val remaining = current.turns.filterNot { it.sessionId == sessionId }
        val removed = current.turns.size - remaining.size
        if (removed == 0) return@wipe 0
        val updated = current.copy(turns = remaining)
        _state.value = updated
        persistLocked(updated)
        removed
    }

    // ── Export / import ─────────────────────────────────────────────────────

    /** Exports a redacted Markdown transcript for all turns or one session. */
    fun exportMarkdown(
        sessionId: String? = null,
        title: String = TranscriptExporter.DEFAULT_MARKDOWN_TITLE,
        includeMetadata: Boolean = true,
    ): String {
        val now = clock()
        val snapshot = snapshotForRead(now)
        val turns = snapshot.turns.filter { sessionId == null || it.sessionId == sessionId }
        return TranscriptExporter.exportMarkdown(
            turns = turns,
            title = title,
            exportedAtMs = now,
            includeMetadata = includeMetadata,
        )
    }

    /** Exports a redacted JSON archive for all turns or one session. */
    fun exportJson(
        sessionId: String? = null,
        pretty: Boolean = true,
    ): String {
        val now = clock()
        val snapshot = snapshotForRead(now)
        val turns = snapshot.turns.filter { sessionId == null || it.sessionId == sessionId }
        return TranscriptExporter.exportJson(turns = turns, exportedAtMs = now, pretty = pretty)
    }

    /** Exports a redacted SRT subtitle file for all turns or one session. */
    fun exportSrt(sessionId: String? = null): String {
        val snapshot = snapshotForRead(clock())
        val turns = snapshot.turns.filter { sessionId == null || it.sessionId == sessionId }
        return TranscriptExporter.exportSrt(turns)
    }

    /**
     * Imports turns from a JSON archive, bare array or single turn object, always
     * sanitizing them through [TranscriptRedactor]. With [replaceExisting] the current
     * journal turns are replaced by the archive contents (an empty archive clears them).
     * Retention is enforced on the merged result.
     */
    fun importJson(json: String, replaceExisting: Boolean = false): TranscriptImportResult =
        synchronized(lock) import@{
            val parsed = try {
                TranscriptExporter.importJson(json)
            } catch (t: Throwable) {
                return@import TranscriptImportResult(
                    error = t.message ?: "Invalid transcript JSON",
                )
            }
            val current = _state.value
            val now = clock()
            val base = if (replaceExisting) emptyList() else current.turns
            val byId = LinkedHashMap<String, TranscriptTurn>()
            base.forEach { byId[it.id] = it }

            val imported = ArrayList<TranscriptTurn>(parsed.size)
            for (raw in parsed) {
                val normalized = try {
                    normalizeTurn(raw)
                } catch (t: IllegalArgumentException) {
                    continue
                }
                val stored = if (current.redactOnStore) {
                    TranscriptRedactor.redactTurn(normalized)
                } else {
                    normalized
                }
                byId.remove(stored.id)
                byId[stored.id] = stored
                imported += stored
            }

            val ordered = byId.values.sortedBy { it.timestampMs }
            val outcome = retain(ordered, current.policy, now)
            val removed = outcome.purgedByTtl + outcome.evictedByCap
            val updated = current.copy(
                turns = outcome.turns,
                totalAppendedCount = if (replaceExisting) {
                    imported.size.toLong()
                } else {
                    current.totalAppendedCount + imported.size.toLong()
                },
                evictedByCapCount = if (replaceExisting) {
                    outcome.evictedByCap.toLong()
                } else {
                    current.evictedByCapCount + outcome.evictedByCap
                },
                purgedByTtlCount = if (replaceExisting) {
                    outcome.purgedByTtl.toLong()
                } else {
                    current.purgedByTtlCount + outcome.purgedByTtl
                },
                lastPurgeAtMs = when {
                    removed > 0 -> now
                    replaceExisting -> 0L
                    else -> current.lastPurgeAtMs
                },
            )
            _state.value = updated
            persistLocked(updated)
            TranscriptImportResult(imported = imported)
        }

    /** Like [importJson] but throws [SerializationException] on malformed payloads. */
    fun importJsonOrThrow(json: String, replaceExisting: Boolean = false): List<TranscriptTurn> {
        val result = importJson(json, replaceExisting)
        val error = result.error
        if (error != null) throw SerializationException(error)
        return result.imported
    }

    // ── Internal helpers ────────────────────────────────────────────────────

    private fun loadInitialState(
        initialPolicy: TranscriptRetentionPolicy,
        initialRedactOnStore: Boolean,
        initialTurns: List<TranscriptTurn>,
    ): TranscriptJournalState {
        var policy = initialPolicy
        var redactOnStore = initialRedactOnStore
        var loadedTurns: List<TranscriptTurn> = emptyList()
        var totalAppended = 0L
        var evicted = 0L
        var purged = 0L
        var hadSnapshot = false

        if (store != null && !initialPolicy.ephemeralNoSave) {
            val snapshot = decodeSnapshot(store.load())
            if (snapshot != null) {
                hadSnapshot = true
                loadedTurns = snapshot.turns
                snapshot.policy?.let { policy = it }
                snapshot.redactOnStore?.let { redactOnStore = it }
                totalAppended = snapshot.totalAppendedCount.coerceAtLeast(0L)
                evicted = snapshot.evictedByCapCount.coerceAtLeast(0L)
                purged = snapshot.purgedByTtlCount.coerceAtLeast(0L)
            }
        }

        val now = clock()
        val byId = LinkedHashMap<String, TranscriptTurn>()
        fun absorb(raw: TranscriptTurn, skipInvalid: Boolean): Boolean {
            val normalized = try {
                normalizeTurn(raw)
            } catch (t: IllegalArgumentException) {
                if (skipInvalid) return false
                throw t
            }
            val stored = if (redactOnStore) TranscriptRedactor.redactTurn(normalized) else normalized
            byId.remove(stored.id)
            byId[stored.id] = stored
            return true
        }

        loadedTurns.forEach { absorb(it, skipInvalid = true) }
        initialTurns.forEach { if (absorb(it, skipInvalid = false)) totalAppended += 1L }

        val ordered = byId.values.sortedBy { it.timestampMs }
        val outcome = retain(ordered, policy, now)
        purged += outcome.purgedByTtl
        evicted += outcome.evictedByCap

        rewriteStoreAfterInit = store != null &&
            !policy.ephemeralNoSave &&
            (hadSnapshot || initialTurns.isNotEmpty())

        return TranscriptJournalState(
            turns = outcome.turns,
            policy = policy,
            redactOnStore = redactOnStore,
            totalAppendedCount = totalAppended,
            evictedByCapCount = evicted,
            purgedByTtlCount = purged,
            lastPurgeAtMs = if (hadSnapshot || outcome.purgedByTtl + outcome.evictedByCap > 0) {
                now
            } else {
                0L
            },
        )
    }

    private fun normalizeTurn(turn: TranscriptTurn): TranscriptTurn {
        require(turn.id.isNotBlank()) { "TranscriptTurn.id must not be blank" }
        require(turn.sessionId.isNotBlank()) { "TranscriptTurn.sessionId must not be blank" }
        val tools = turn.executedToolNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return turn.copy(
            id = turn.id.trim(),
            sessionId = turn.sessionId.trim(),
            language = turn.language.trim().ifEmpty { "en" },
            voiceId = turn.voiceId?.trim()?.takeIf { it.isNotEmpty() },
            executedToolNames = tools,
            latencyMs = turn.latencyMs.coerceAtLeast(0L),
        )
    }

    private fun retain(
        turns: List<TranscriptTurn>,
        policy: TranscriptRetentionPolicy,
        nowMs: Long,
    ): RetentionOutcome {
        val ttlMs = policy.ttlMs
        val afterTtl = ArrayList<TranscriptTurn>(turns.size)
        var purged = 0
        for (turn in turns) {
            val expired = ttlMs != null &&
                !turn.pinned &&
                turn.timestampMs <= nowMs &&
                nowMs - turn.timestampMs >= ttlMs
            if (expired) purged += 1 else afterTtl += turn
        }

        var evicted = 0
        val afterCap: List<TranscriptTurn> = if (afterTtl.size <= policy.maxTurns) {
            afterTtl
        } else {
            val mutable = afterTtl.toMutableList()
            while (mutable.size > policy.maxTurns) {
                val victimIndex = mutable.indexOfFirst { !it.pinned }
                if (victimIndex < 0) break
                mutable.removeAt(victimIndex)
                evicted += 1
            }
            mutable
        }
        return RetentionOutcome(turns = afterCap, purgedByTtl = purged, evictedByCap = evicted)
    }

    private fun applyRetentionLocked(nowMs: Long): TranscriptMaintenanceResult {
        val current = _state.value
        val outcome = retain(current.turns, current.policy, nowMs)
        val removed = outcome.purgedByTtl + outcome.evictedByCap
        if (removed == 0) return TranscriptMaintenanceResult()
        val updated = current.copy(
            turns = outcome.turns,
            evictedByCapCount = current.evictedByCapCount + outcome.evictedByCap,
            purgedByTtlCount = current.purgedByTtlCount + outcome.purgedByTtl,
            lastPurgeAtMs = nowMs,
        )
        _state.value = updated
        persistLocked(updated)
        return TranscriptMaintenanceResult(
            purgedByTtlCount = outcome.purgedByTtl,
            evictedByCapCount = outcome.evictedByCap,
        )
    }

    private fun snapshotForRead(nowMs: Long = clock()): TranscriptJournalState = synchronized(lock) {
        applyRetentionLocked(nowMs)
        _state.value
    }

    private fun persistLocked(state: TranscriptJournalState) {
        val target = store ?: return
        if (state.policy.ephemeralNoSave) return
        target.save(encodeSnapshot(state))
    }

    private fun encodeSnapshot(state: TranscriptJournalState): String = storeJson.encodeToString(
        TranscriptJournalSnapshot.serializer(),
        TranscriptJournalSnapshot(
            turns = state.turns,
            policy = state.policy,
            redactOnStore = state.redactOnStore,
            totalAppendedCount = state.totalAppendedCount,
            evictedByCapCount = state.evictedByCapCount,
            purgedByTtlCount = state.purgedByTtlCount,
        ),
    )

    private fun decodeSnapshot(raw: String?): TranscriptJournalSnapshot? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return try {
            when (val root = storeJson.parseToJsonElement(trimmed)) {
                is JsonArray -> {
                    val turns = storeJson.decodeFromJsonElement(
                        ListSerializer(TranscriptTurn.serializer()),
                        root,
                    )
                    TranscriptJournalSnapshot(turns = turns)
                }
                is JsonObject -> {
                    if (root["turns"] is JsonArray) {
                        storeJson.decodeFromJsonElement(
                            TranscriptJournalSnapshot.serializer(),
                            root,
                        )
                    } else {
                        null
                    }
                }
                else -> null
            }
        } catch (t: Throwable) {
            null
        }
    }

    private data class RetentionOutcome(
        val turns: List<TranscriptTurn>,
        val purgedByTtl: Int,
        val evictedByCap: Int,
    )

    private companion object {
        val WHITESPACE: Regex = Regex("\\s+")
    }
}
