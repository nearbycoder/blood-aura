package com.bloodaura.voice

/**
 * Tuning for [SentenceStreamChunker].
 *
 * @param minFirstClauseChars emit a short clause break (`,`, `;`, `:`) on the very first
 *   spoken fragment once this many chars accumulated, for ~47 ms NeuTTS Mini 1 TTFA.
 * @param minClauseChars minimum length for subsequent comma/clause breaks.
 * @param maxChunkChars hard cap so each NeuTTS call stays comfortably under its 30 s limit.
 * @param softMaxChars when no punctuation exists, split at the last whitespace after this length.
 */
data class SentenceChunkerConfig(
    val minFirstClauseChars: Int = 4,
    val minClauseChars: Int = 12,
    val maxChunkChars: Int = 180,
    val softMaxChars: Int = 80,
)

/**
 * Splits streaming LLM text tokens at natural punctuation boundaries so the
 * first clause can be sent to NeuTTS Mini 1 immediately instead of waiting for
 * the entire response.
 *
 * Boundaries:
 *  - Sentence ends: `.` `!` `?` `…` `。` `！` `？` (when followed by whitespace/end or CJK)
 *    Emitted immediately regardless of length, so short acknowledgments like "Done." speak right away.
 *  - Clause breaks: `,` `;` `:` `—` `，` `、` `；` `：` when the clause is long enough.
 *  - Newlines.
 *  - Hard cap at [SentenceChunkerConfig.maxChunkChars] (whitespace preferred).
 *
 * Handles decimals ("3.5"), abbreviations are tolerated, and CJK punctuation
 * without spaces. Use [feedToken] for each streamed token, then [flush] once at
 * end of stream.
 */
class SentenceStreamChunker(
    private val config: SentenceChunkerConfig = SentenceChunkerConfig(),
) {
    private val buffer = StringBuilder()
    private var emittedAny = false
    private var terminated = false

    val pending: String get() = buffer.toString()
    val isEmpty: Boolean get() = buffer.isEmpty()

    /** Appends a token (or partial token) and returns zero or more ready-to-speak chunks. */
    fun feedToken(token: String): List<String> {
        if (token.isEmpty()) return emptyList()
        buffer.append(token)
        return drainReady()
    }

    /** Alias for [feedToken]. */
    fun feed(token: String): List<String> = feedToken(token)

    /** Returns the remaining text at end-of-stream (or null when empty) and resets. */
    fun flush(): String? {
        val remaining = buffer.toString().trim()
        buffer.setLength(0)
        emittedAny = false
        terminated = false
        return remaining.ifEmpty { null }
    }

    fun reset() {
        buffer.setLength(0)
        emittedAny = false
        terminated = false
    }

    private fun drainReady(): List<String> {
        val ready = mutableListOf<String>()
        while (true) {
            val boundary = findBoundary()
            if (boundary == null) break
            val end = boundary.endExclusive.coerceIn(1, buffer.length)
            val chunk = buffer.substring(0, end).trim()
            buffer.delete(0, end)
            // Strip whitespace/newlines between utterances.
            while (buffer.isNotEmpty() && buffer[0].isWhitespace()) buffer.deleteCharAt(0)
            if (chunk.isNotEmpty()) {
                ready.add(chunk)
                emittedAny = true
                if (boundary.hardLimit) terminated = true
            }
        }
        return ready
    }

    private data class Boundary(val endExclusive: Int, val hardLimit: Boolean = false)

    private fun findBoundary(): Boundary? {
        val text = buffer
        val len = text.length
        if (len == 0) return null
        val threshold = if (emittedAny) config.minClauseChars else config.minFirstClauseChars
        // Never scan for punctuation past the hard cap: a late comma/period must not
        // produce an oversized NeuTTS chunk when fallback splitting could cap it.
        val searchLimit = minOf(len, config.maxChunkChars)

        var i = 0
        while (i < searchLimit) {
            val c = text[i]
            if (c == '\n') {
                val segmentLen = text.substring(0, i).trim().length
                if (segmentLen >= threshold || segmentLen >= 2) {
                    return Boundary(i + 1)
                }
                i++
                continue
            }

            // CJK sentence terminators — no whitespace required.
            if (c == '。' || c == '！' || c == '？' || c == '；') {
                return Boundary(i + 1)
            }

            // CJK clause punctuation — emit shorter first clauses for instant TTFA.
            if (c == '，' || c == '、' || c == '：') {
                val cjkThreshold = if (emittedAny) config.minClauseChars else 2
                if (i + 1 >= cjkThreshold) return Boundary(i + 1)
                i++
                continue
            }

            if (c == '.' || c == '!' || c == '?' || c == '…') {
                // Decimal number: "3.5" / "2.5" must not split.
                val prev = if (i > 0) text[i - 1] else '\u0000'
                val next = if (i + 1 < len) text[i + 1] else '\u0000'
                if (c == '.' && prev.isDigit() && next.isDigit()) {
                    i++
                    continue
                }
                // Consume trailing closing quotes/brackets so they stay with the sentence.
                var end = i + 1
                while (end < len && text[end] in CLOSING_CHARS) end++
                val after = if (end < len) text[end] else '\u0000'
                val atEnd = end >= len
                val boundaryHere = when {
                    after == '\u0000' -> {
                        // At buffer end: '!' and '?' always end a sentence; '.' does so unless
                        // it ends a numbered list item like "1." or an initial like "Dr.".
                        if (c == '.') !(prev.isDigit() || prev == '\u0000' || prev == ' ') else true
                    }
                    after.isWhitespace() -> true
                    else -> false // e.g. "Hello.World" or "3.5" — wait for more context.
                }
                if (boundaryHere) {
                    if (end > config.maxChunkChars) break
                    return Boundary(end)
                }
                i = end
                continue
            }

            if (c == ',' || c == ';' || c == ':' || c == '—' || c == '–') {
                var end = i + 1
                while (end < len && text[end] in CLOSING_CHARS) end++
                val after = if (end < len) text[end] else '\u0000'
                val atEnd = end >= len
                if (atEnd || after.isWhitespace()) {
                    val segmentLen = text.substring(0, i).trim().length
                    if (segmentLen >= threshold) {
                        if (end > config.maxChunkChars) break
                        return Boundary(end)
                    }
                }
                i = end
                continue
            }

            i++
        }

        // No punctuation boundary: enforce max chunk size, preferring whitespace.
        if (len >= config.maxChunkChars) {
            val windowStart = config.softMaxChars.coerceAtMost(config.maxChunkChars - 1)
            var splitAt = -1
            var j = minOf(len, config.maxChunkChars) - 1
            while (j >= windowStart) {
                if (text[j].isWhitespace()) {
                    splitAt = j + 1
                    break
                }
                j--
            }
            if (splitAt <= 0) splitAt = config.maxChunkChars
            return Boundary(splitAt, hardLimit = true)
        }
        return null
    }

    companion object {
        private const val CLOSING_CHARS = "\"'”’)]}»"

        /** Convenience: splits a complete string into speakable chunks. */
        fun split(text: String, config: SentenceChunkerConfig = SentenceChunkerConfig()): List<String> {
            val chunker = SentenceStreamChunker(config)
            val out = mutableListOf<String>()
            out += chunker.feedToken(text)
            chunker.flush()?.let { out += it }
            return out
        }
    }
}
