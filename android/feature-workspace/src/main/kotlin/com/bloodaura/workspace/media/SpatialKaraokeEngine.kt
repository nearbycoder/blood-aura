package com.bloodaura.workspace.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// ── LRC / Enhanced-LRC models ────────────────────────────────────────────────

/**
 * Document-level LRC ID tags. [extra] holds unknown or non-standard tags with
 * lower-cased keys so callers can still surface them.
 */
data class LrcMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val author: String? = null,
    val lyricist: String? = null,
    /** Raw `[offset:]` value in milliseconds; positive delays the lyrics. */
    val offsetMillis: Long = 0L,
    /** `[length:]` duration when supplied by the file. */
    val lengthMillis: Long? = null,
    val extra: Map<String, String> = emptyMap(),
)

/**
 * One timed lyric unit. Plain LRC lines synthesize words proportionally and
 * mark them [estimated]; Enhanced-LRC `<mm:ss.xx>` tags produce exact timings.
 */
data class LyricWord(
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    val estimated: Boolean = false,
) {
    val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)

    fun isActiveAt(positionMillis: Long): Boolean =
        endMillis > startMillis && positionMillis >= startMillis && positionMillis < endMillis

    /** Progress through this word, clamped to `0f..1f`. */
    fun progressAt(positionMillis: Long): Float = progressFraction(
        positionMillis = positionMillis,
        startMillis = startMillis,
        endMillis = endMillis,
    )
}

/**
 * A timed lyric line. [endMillis] is derived from the next timestamp (or an
 * Enhanced-LRC trailing end tag / fallback hold for the final line).
 */
data class LyricLine(
    val startMillis: Long,
    val endMillis: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val enhanced: Boolean = false,
) {
    val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)
    val hasWordTimings: Boolean get() = enhanced

    fun isActiveAt(positionMillis: Long): Boolean =
        endMillis > startMillis && positionMillis >= startMillis && positionMillis < endMillis

    fun progressAt(positionMillis: Long): Float = progressFraction(
        positionMillis = positionMillis,
        startMillis = startMillis,
        endMillis = endMillis,
    )
}

/** Parsed lyric document with timing lookup helpers. */
data class LrcDocument(
    val metadata: LrcMetadata = LrcMetadata(),
    val lines: List<LyricLine> = emptyList(),
) {
    val title: String? get() = metadata.title
    val artist: String? get() = metadata.artist
    val album: String? get() = metadata.album

    /** Effective duration: max of `[length:]` and the end of the last lyric line. */
    val durationMillis: Long get() = maxOf(metadata.lengthMillis ?: 0L, lines.lastOrNull()?.endMillis ?: 0L)

    /** Index of the line sounding at [positionMillis], or `-1` in a gap / before / after. */
    fun lineIndexAt(positionMillis: Long): Int {
        if (lines.isEmpty()) return -1
        val position = positionMillis.coerceAtLeast(0L)
        val candidate = lastIndexWithStartAtMost(position)
        if (candidate < 0) return -1
        val line = lines[candidate]
        return if (position >= line.startMillis && position < line.endMillis) candidate else -1
    }

    fun lineAt(positionMillis: Long): LyricLine? = lines.getOrNull(lineIndexAt(positionMillis))

    /** Index of the most recently finished line at [positionMillis], or `-1`. */
    fun previousLineIndexAt(positionMillis: Long): Int {
        if (lines.isEmpty()) return -1
        val position = positionMillis.coerceAtLeast(0L)
        val active = lineIndexAt(position)
        if (active >= 0) return active - 1
        var low = 0
        var high = lines.lastIndex
        var candidate = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].endMillis <= position) {
                candidate = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return candidate
    }

    /** Index of the next line starting after [positionMillis], or `-1`. */
    fun nextLineIndexAt(positionMillis: Long): Int {
        if (lines.isEmpty()) return -1
        if (positionMillis < 0L) return 0
        val position = positionMillis
        val active = lineIndexAt(position)
        if (active >= 0) return if (active + 1 <= lines.lastIndex) active + 1 else -1
        var low = 0
        var high = lines.lastIndex
        var candidate = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].startMillis > position) {
                candidate = mid
                high = mid - 1
            } else {
                low = mid + 1
            }
        }
        return candidate
    }

    private fun lastIndexWithStartAtMost(position: Long): Int {
        var low = 0
        var high = lines.lastIndex
        var candidate = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].startMillis <= position) {
                candidate = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return candidate
    }

    companion object {
        val EMPTY: LrcDocument = LrcDocument()
    }
}

/**
 * Parser for standard LRC and Enhanced LRC (A2 word-level `<mm:ss.xx>` tags).
 *
 * Supported syntax:
 *  - `[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, `[mm:ss:xx]` timestamps, including
 *    several leading timestamps on one line (`[00:10.00][01:20.00]Chorus`),
 *  - metadata `[ti:] [ar:] [al:] [au:] [by:] [offset:] [length:]` and any
 *    unknown `[key:value]` tag preserved in [LrcMetadata.extra],
 *  - Enhanced-LRC inline word timestamps `<mm:ss.xx>`, with an optional empty
 *    trailing tag (`...last word <00:15.00>`) acting as an explicit line end,
 *  - blank timestamped lines as explicit gaps/end markers (they terminate the
 *    preceding line but are not emitted as lyric lines).
 *
 * `[offset:+500]` delays lyrics by 500 ms; negative values advance them and
 * timestamps are clamped at zero. Lines without timestamps are ignored.
 */
object LrcParser {
    const val DEFAULT_LAST_LINE_DURATION_MILLIS: Long = 5_000L

    private val LINE_TAG_REGEX = Regex("""^\[([^\]]*)\]""")
    private val TIME_TAG_REGEX = Regex("""^(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?$""")
    private val WORD_TAG_REGEX = Regex("""<(\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?)>""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val TOKEN_REGEX = Regex("""\S+""")

    private data class RawWord(
        val rawChunk: String,
        val tagTimeMillis: Long?,
        val explicitTiming: Boolean,
    )

    private data class RawEvent(
        val startMillis: Long,
        val templateStartMillis: Long,
        val order: Int,
        val plainText: String?,
        val rawWords: List<RawWord>?,
        val lineText: String?,
        val explicitEndMillis: Long?,
    )

    private data class TimedRawEvent(
        val startMillis: Long,
        val templateStartMillis: Long,
        val endMillis: Long,
        val plainText: String?,
        val rawWords: List<RawWord>?,
        val lineText: String,
    )

    /**
     * Parses [text] into a [LrcDocument].
     *
     * @param fallbackEndMillis optional playback duration used to close the
     *   final line when the file has no `[length:]` tag.
     * @param defaultLastLineDurationMillis hold duration for the final line
     *   when neither a trailing end tag, `[length:]`, nor [fallbackEndMillis]
     *   is available.
     */
    fun parse(
        text: String,
        fallbackEndMillis: Long? = null,
        defaultLastLineDurationMillis: Long = DEFAULT_LAST_LINE_DURATION_MILLIS,
    ): LrcDocument {
        if (text.isBlank()) return LrcDocument.EMPTY
        val holdMillis = defaultLastLineDurationMillis.coerceAtLeast(0L)
        val normalized = text
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var author: String? = null
        var lyricist: String? = null
        var offsetMillis = 0L
        var lengthMillis: Long? = null
        val extra = linkedMapOf<String, String>()
        val rawEvents = mutableListOf<RawEvent>()
        var order = 0

        fun applyMetadata(key: String, value: String) {
            when (key) {
                "ti" -> title = value.ifEmpty { null }
                "ar" -> artist = value.ifEmpty { null }
                "al" -> album = value.ifEmpty { null }
                "au" -> author = value.ifEmpty { null }
                "by" -> lyricist = value.ifEmpty { null }
                "offset" -> parseOffsetMillis(value)?.let { offsetMillis = it }
                "length" -> parseTimeMillis(value)?.let { lengthMillis = it }
                else -> extra[key] = value
            }
        }

        normalized.split('\n').forEach { sourceLine ->
            var rest = sourceLine.trim()
            if (rest.isEmpty()) return@forEach
            val timestamps = mutableListOf<Long>()

            while (rest.isNotEmpty()) {
                val match = LINE_TAG_REGEX.find(rest) ?: break
                if (match.range.first != 0) break
                val inner = match.groupValues[1].trim()
                val timestamp = parseTimeMillis(inner)
                if (timestamp != null) {
                    timestamps += timestamp
                    rest = rest.substring(match.range.last + 1)
                    continue
                }
                val colon = inner.indexOf(':')
                if (colon > 0) {
                    val key = inner.substring(0, colon).trim().lowercase(Locale.ROOT)
                    val value = inner.substring(colon + 1).trim()
                    if (key.isNotEmpty() && key.first().isLetter()) {
                        applyMetadata(key, value)
                        rest = rest.substring(match.range.last + 1)
                        continue
                    }
                }
                break
            }

            if (timestamps.isEmpty()) return@forEach
            val content = rest.trim()
            val normalizedContent = content.replace(WHITESPACE_REGEX, " ")
            timestamps.forEach { timestamp ->
                if (content.isEmpty()) {
                    rawEvents += RawEvent(
                        startMillis = timestamp,
                        templateStartMillis = timestamp,
                        order = order++,
                        plainText = null,
                        rawWords = null,
                        lineText = null,
                        explicitEndMillis = null,
                    )
                } else if (!WORD_TAG_REGEX.containsMatchIn(content)) {
                    rawEvents += RawEvent(
                        startMillis = timestamp,
                        templateStartMillis = timestamp,
                        order = order++,
                        plainText = content,
                        rawWords = null,
                        lineText = normalizedContent,
                        explicitEndMillis = null,
                    )
                }
            }
            if (content.isEmpty() || !WORD_TAG_REGEX.containsMatchIn(content)) return@forEach

            val baseTimestamp = timestamps.first()
            val rawWords = mutableListOf<RawWord>()
            val rawChunks = mutableListOf<String>()
            var cursor = 0
            var pendingTagTime: Long? = null

            WORD_TAG_REGEX.findAll(content).forEach { match ->
                val chunk = content.substring(cursor, match.range.first)
                val tagTime = parseTimeMillis(match.groupValues[1])
                if (chunk.isNotEmpty()) rawChunks += chunk
                if (chunk.isNotBlank()) {
                    val firstTag = pendingTagTime == null
                    rawWords += RawWord(
                        rawChunk = chunk,
                        tagTimeMillis = if (firstTag) null else pendingTagTime,
                        explicitTiming = !firstTag,
                    )
                }
                pendingTagTime = tagTime
                cursor = match.range.last + 1
            }

            val tail = content.substring(cursor)
            if (tail.isNotEmpty()) rawChunks += tail
            if (tail.isNotBlank() && pendingTagTime != null) {
                rawWords += RawWord(
                    rawChunk = tail,
                    tagTimeMillis = pendingTagTime,
                    explicitTiming = true,
                )
            }
            val hasTrailingEndTag = rawWords.isNotEmpty() && tail.isBlank() && pendingTagTime != null
            val explicitEnd = if (hasTrailingEndTag) pendingTagTime else null
            val lineText = rawChunks.joinToString("").trim().replace(WHITESPACE_REGEX, " ")

            if (rawWords.isEmpty() || lineText.isEmpty()) {
                timestamps.forEach { timestamp ->
                    rawEvents += RawEvent(
                        startMillis = timestamp,
                        templateStartMillis = baseTimestamp,
                        order = order++,
                        plainText = null,
                        rawWords = null,
                        lineText = null,
                        explicitEndMillis = null,
                    )
                }
            } else {
                timestamps.forEach { timestamp ->
                    rawEvents += RawEvent(
                        startMillis = timestamp,
                        templateStartMillis = baseTimestamp,
                        order = order++,
                        plainText = null,
                        rawWords = rawWords,
                        lineText = lineText,
                        explicitEndMillis = explicitEnd,
                    )
                }
            }
        }

        if (rawEvents.isEmpty()) {
            val metadata = LrcMetadata(
                title = title,
                artist = artist,
                album = album,
                author = author,
                lyricist = lyricist,
                offsetMillis = offsetMillis,
                lengthMillis = lengthMillis,
                extra = extra.toMap(),
            )
            return LrcDocument(metadata = metadata)
        }

        val sorted = rawEvents.sortedWith(compareBy<RawEvent> { it.startMillis }.thenBy { it.order })
        val timed = sorted.mapIndexed { index, event ->
            val nextStart = sorted.getOrNull(index + 1)?.startMillis
            val explicitEnd = event.explicitEndMillis?.let { endTag ->
                val offsetFromStart = (endTag - event.templateStartMillis).coerceAtLeast(0L)
                event.startMillis + offsetFromStart
            }
            val hasNext = nextStart != null
            val hasExplicit = explicitEnd != null
            val rawEnd = when {
                hasNext && hasExplicit -> minOf(nextStart!!, maxOf(event.startMillis, explicitEnd!!))
                hasNext -> nextStart!!
                hasExplicit -> maxOf(event.startMillis, explicitEnd!!)
                else -> {
                    val fallback = fallbackEndMillis?.takeIf { it > event.startMillis }
                    val length = lengthMillis?.takeIf { it > event.startMillis }
                    fallback ?: length ?: (event.startMillis + holdMillis)
                }
            }
            val lineText = event.lineText ?: return@mapIndexed null
            TimedRawEvent(
                startMillis = event.startMillis,
                templateStartMillis = event.templateStartMillis,
                endMillis = rawEnd,
                plainText = event.plainText,
                rawWords = event.rawWords,
                lineText = lineText,
            )
        }.filterNotNull()

        val lines = ArrayList<LyricLine>(timed.size)
        timed.forEach { event ->
            val adjustedStart = (event.startMillis + offsetMillis).coerceAtLeast(0L)
            val adjustedEnd = (event.endMillis + offsetMillis).coerceAtLeast(adjustedStart)
            val plainText = event.plainText
            val rawWords = event.rawWords

            if (rawWords != null) {
                val starts = ArrayList<Long>(rawWords.size)
                rawWords.forEach { raw ->
                    val absolute = if (raw.tagTimeMillis == null) {
                        event.startMillis
                    } else {
                        val relative = (raw.tagTimeMillis - event.templateStartMillis).coerceAtLeast(0L)
                        event.startMillis + relative
                    }
                    val adjusted = (absolute + offsetMillis).coerceIn(adjustedStart, adjustedEnd)
                    val monotonic = if (starts.isEmpty()) adjusted else maxOf(starts.last(), adjusted)
                    starts += monotonic.coerceAtMost(adjustedEnd)
                }
                val words = rawWords.mapIndexed { index, raw ->
                    val wordStart = starts[index]
                    val wordEnd = if (index < rawWords.lastIndex) {
                        starts[index + 1].coerceAtLeast(wordStart)
                    } else {
                        adjustedEnd
                    }
                    LyricWord(
                        text = raw.rawChunk.trim().replace(WHITESPACE_REGEX, " "),
                        startMillis = wordStart,
                        endMillis = wordEnd,
                        estimated = !raw.explicitTiming,
                    )
                }
                lines += LyricLine(
                    startMillis = adjustedStart,
                    endMillis = adjustedEnd,
                    text = event.lineText,
                    words = words,
                    enhanced = true,
                )
            } else {
                val text = event.lineText
                val tokens = TOKEN_REGEX.findAll(plainText ?: text).map { it.value }.toList()
                lines += LyricLine(
                    startMillis = adjustedStart,
                    endMillis = adjustedEnd,
                    text = text,
                    words = synthesizeWords(tokens, adjustedStart, adjustedEnd),
                    enhanced = false,
                )
            }
        }

        return LrcDocument(
            metadata = LrcMetadata(
                title = title,
                artist = artist,
                album = album,
                author = author,
                lyricist = lyricist,
                offsetMillis = offsetMillis,
                lengthMillis = lengthMillis,
                extra = extra.toMap(),
            ),
            lines = lines,
        )
    }

    /** Parses a single LRC timestamp token to milliseconds, or `null`. */
    fun parseTimeMillis(token: String): Long? {
        val match = TIME_TAG_REGEX.matchEntire(token.trim()) ?: return null
        val minutes = match.groupValues[1].toLongOrNull() ?: return null
        val seconds = match.groupValues[2].toLongOrNull() ?: return null
        if (seconds !in 0L..59L) return null
        val fraction = match.groupValues[3]
        val millis = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100L
            2 -> fraction.toLong() * 10L
            3 -> fraction.toLong()
            else -> return null
        }
        return ((minutes * 60L) + seconds) * 1_000L + millis
    }

    private fun parseOffsetMillis(value: String): Long? =
        value.trim().removePrefix("+").toLongOrNull()

    private fun synthesizeWords(tokens: List<String>, startMillis: Long, endMillis: Long): List<LyricWord> {
        if (tokens.isEmpty()) return emptyList()
        val duration = (endMillis - startMillis).coerceAtLeast(0L)
        val weights = LongArray(tokens.size) { index -> tokens[index].length.coerceAtLeast(1).toLong() }
        val totalWeight = weights.sum().coerceAtLeast(1L)
        var cumulative = 0L
        return tokens.mapIndexed { index, token ->
            val before = cumulative
            cumulative += weights[index]
            val wordStart = if (index == 0) {
                startMillis
            } else {
                startMillis + (duration * before / totalWeight)
            }
            val wordEnd = if (index == tokens.lastIndex) {
                endMillis
            } else {
                startMillis + (duration * cumulative / totalWeight)
            }
            LyricWord(
                text = token,
                startMillis = wordStart,
                endMillis = wordEnd.coerceAtLeast(wordStart),
                estimated = true,
            )
        }
    }
}

private fun progressFraction(positionMillis: Long, startMillis: Long, endMillis: Long): Float {
    if (endMillis <= startMillis) return if (positionMillis >= endMillis) 1f else 0f
    if (positionMillis <= startMillis) return 0f
    if (positionMillis >= endMillis) return 1f
    val fraction = (positionMillis - startMillis).toDouble() / (endMillis - startMillis).toDouble()
    return fraction.toFloat().coerceIn(0f, 1f)
}

// ── 3D ribbon window models ──────────────────────────────────────────────────

enum class KaraokeRibbonSlot(val label: String) {
    PREVIOUS("previous"),
    CURRENT("current"),
    NEXT("next"),
}

/** Anchor of a ribbon row in viewer space: +X right, +Y up, -Z forward. */
data class RibbonAnchor(
    val xMeters: Float,
    val yMeters: Float,
    val zMeters: Float,
)

/**
 * 3D placement of the active/previous/next lyric rows. The current row is
 * centered at eye level; context rows sit above/below and further away.
 */
data class RibbonSpatialStyle(
    val distanceMeters: Float = DEFAULT_DISTANCE_METERS,
    val rowSpacingMeters: Float = DEFAULT_ROW_SPACING_METERS,
    val contextDepthStepMeters: Float = DEFAULT_CONTEXT_DEPTH_STEP_METERS,
    val currentCurvatureDeg: Float = DEFAULT_CURRENT_CURVATURE_DEG,
    val contextCurvatureDeg: Float = DEFAULT_CONTEXT_CURVATURE_DEG,
    val contextScale: Float = DEFAULT_CONTEXT_SCALE,
    val contextOpacity: Float = DEFAULT_CONTEXT_OPACITY,
) {
    init {
        require(distanceMeters.isFinite() && distanceMeters > 0f) {
            "distanceMeters must be finite and > 0; was $distanceMeters"
        }
        require(rowSpacingMeters.isFinite() && rowSpacingMeters >= 0f) {
            "rowSpacingMeters must be finite and >= 0; was $rowSpacingMeters"
        }
        require(contextDepthStepMeters.isFinite() && contextDepthStepMeters >= 0f) {
            "contextDepthStepMeters must be finite and >= 0; was $contextDepthStepMeters"
        }
        require(currentCurvatureDeg.isFinite() && currentCurvatureDeg >= 0f) {
            "currentCurvatureDeg must be finite and >= 0; was $currentCurvatureDeg"
        }
        require(contextCurvatureDeg.isFinite() && contextCurvatureDeg >= 0f) {
            "contextCurvatureDeg must be finite and >= 0; was $contextCurvatureDeg"
        }
        require(contextScale.isFinite() && contextScale > 0f) {
            "contextScale must be finite and > 0; was $contextScale"
        }
        require(contextOpacity.isFinite() && contextOpacity in 0f..1f) {
            "contextOpacity must be in 0f..1f; was $contextOpacity"
        }
    }

    fun anchorFor(slot: KaraokeRibbonSlot): RibbonAnchor = when (slot) {
        KaraokeRibbonSlot.CURRENT -> RibbonAnchor(
            xMeters = 0f,
            yMeters = 0f,
            zMeters = -distanceMeters,
        )
        KaraokeRibbonSlot.PREVIOUS -> RibbonAnchor(
            xMeters = 0f,
            yMeters = rowSpacingMeters,
            zMeters = -(distanceMeters + contextDepthStepMeters),
        )
        KaraokeRibbonSlot.NEXT -> RibbonAnchor(
            xMeters = 0f,
            yMeters = -rowSpacingMeters,
            zMeters = -(distanceMeters + contextDepthStepMeters),
        )
    }

    fun scaleFor(slot: KaraokeRibbonSlot): Float =
        if (slot == KaraokeRibbonSlot.CURRENT) 1f else contextScale

    fun opacityFor(slot: KaraokeRibbonSlot): Float =
        if (slot == KaraokeRibbonSlot.CURRENT) 1f else contextOpacity

    fun curvatureDegFor(slot: KaraokeRibbonSlot): Float =
        if (slot == KaraokeRibbonSlot.CURRENT) currentCurvatureDeg else contextCurvatureDeg

    companion object {
        const val DEFAULT_DISTANCE_METERS: Float = 2.0f
        const val DEFAULT_ROW_SPACING_METERS: Float = 0.26f
        const val DEFAULT_CONTEXT_DEPTH_STEP_METERS: Float = 0.18f
        const val DEFAULT_CURRENT_CURVATURE_DEG: Float = 16f
        const val DEFAULT_CONTEXT_CURVATURE_DEG: Float = 10f
        const val DEFAULT_CONTEXT_SCALE: Float = 0.84f
        const val DEFAULT_CONTEXT_OPACITY: Float = 0.48f
    }
}

/** A single word ready to render in the 3D lyric ribbon. */
data class RibbonWord(
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    /** Karaoke fill for this word, clamped to `0f..1f`. */
    val progress: Float,
    val active: Boolean,
    val estimated: Boolean = false,
) {
    val complete: Boolean get() = progress >= 1f
}

/** A resolved lyric row with word fills and spatial placement. */
data class RibbonLyric(
    val lineIndex: Int,
    val slot: KaraokeRibbonSlot,
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    /** Line fill `0f..1f` (previous = 1, next = 0). */
    val progress: Float,
    val words: List<RibbonWord>,
    /** Index of the sounding word for the current row, else `null`. */
    val activeWordIndex: Int?,
    /** Active word fill `0f..1f` for the current row; 1 for previous, 0 for next. */
    val wordProgress: Float,
    val anchor: RibbonAnchor,
    val widthScale: Float,
    val opacity: Float,
    val curvatureDeg: Float,
    val enhanced: Boolean = false,
) {
    val isCurrent: Boolean get() = slot == KaraokeRibbonSlot.CURRENT
    val isPrevious: Boolean get() = slot == KaraokeRibbonSlot.PREVIOUS
    val isNext: Boolean get() = slot == KaraokeRibbonSlot.NEXT
}

/** The three-row active/upcoming lyric window. Missing edges are `null`. */
data class KaraokeRibbonWindow(
    val previous: RibbonLyric? = null,
    val current: RibbonLyric? = null,
    val next: RibbonLyric? = null,
    val activeWordIndex: Int? = null,
    val wordProgress: Float = 0f,
    val lineProgress: Float = 0f,
) {
    val visibleLines: List<RibbonLyric> get() = listOfNotNull(previous, current, next)
    val isEmpty: Boolean get() = previous == null && current == null && next == null

    companion object {
        val EMPTY: KaraokeRibbonWindow = KaraokeRibbonWindow()
    }
}

// ── Pitch-guide target bar ───────────────────────────────────────────────────

/**
 * One melody note for the pitch-guide bar. Timings use the same clock as the
 * LRC document; [midiNote] is the untransposed target (60 = middle C).
 */
data class PitchGuideNote(
    val startMillis: Long,
    val endMillis: Long,
    val midiNote: Int,
    val label: String = "",
) {
    val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)

    fun isActiveAt(positionMillis: Long): Boolean =
        endMillis > startMillis && positionMillis >= startMillis && positionMillis < endMillis

    fun progressAt(positionMillis: Long): Float = progressFraction(positionMillis, startMillis, endMillis)
}

/**
 * Render-ready state for the pitch-guide target bar: the transposed MIDI note,
 * its frequency/name, fill progress and normalized bar height (`0f..1f`).
 */
data class PitchGuideTargetBar(
    /** Target MIDI note after [transposeSemitones], clamped to 0..127. */
    val midiNote: Int,
    /** Original MIDI note before transposition. */
    val baseMidiNote: Int,
    val transposeSemitones: Int,
    val noteName: String,
    val frequencyHz: Double,
    val startMillis: Long,
    val endMillis: Long,
    /** Fill through the target note `0f..1f`. */
    val progress: Float,
    /** Bar height in `0f..1f` over MIDI 36 (C2) .. 84 (C6). */
    val normalizedPitch: Float,
    val label: String,
    /** True when synthesized from the active lyric line (no guide supplied). */
    val synthesized: Boolean,
) {
    val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)

    companion object {
        const val MIN_MIDI_NOTE: Int = 0
        const val MAX_MIDI_NOTE: Int = 127
        const val BAR_MIN_MIDI_NOTE: Int = 36
        const val BAR_MAX_MIDI_NOTE: Int = 84
        const val CONCERT_A_MIDI_NOTE: Int = 69
        const val CONCERT_A_FREQUENCY_HZ: Double = 440.0

        private val NOTE_NAMES: List<String> = listOf(
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B",
        )

        fun clampMidiNote(midiNote: Int): Int = midiNote.coerceIn(MIN_MIDI_NOTE, MAX_MIDI_NOTE)

        /** Scientific pitch name, e.g. MIDI 60 -> `"C4"`, 69 -> `"A4"`. */
        fun noteNameForMidi(midiNote: Int): String {
            val clamped = clampMidiNote(midiNote)
            val name = NOTE_NAMES[clamped % 12]
            val octave = (clamped / 12) - 1
            return "$name$octave"
        }

        /** Equal-temperament frequency in Hz, A4 = 440 Hz. */
        fun frequencyHzForMidi(midiNote: Int): Double {
            val clamped = clampMidiNote(midiNote)
            return CONCERT_A_FREQUENCY_HZ * 2.0.pow((clamped - CONCERT_A_MIDI_NOTE) / 12.0)
        }

        /** Height of the note on the pitch-guide bar, clamped to `0f..1f`. */
        fun normalizedPitchForMidi(midiNote: Int): Float {
            val clamped = clampMidiNote(midiNote)
            val normalized = (clamped - BAR_MIN_MIDI_NOTE).toFloat() /
                (BAR_MAX_MIDI_NOTE - BAR_MIN_MIDI_NOTE).toFloat()
            return normalized.coerceIn(0f, 1f)
        }
    }
}

// ── Vocal-cancellation DSP ───────────────────────────────────────────────────

/** One processed stereo sample. */
data class StereoFrame(
    val left: Float,
    val right: Float,
)

/** Output of [VocalCancellationFilter.process]. */
class StereoBuffer(
    val left: FloatArray,
    val right: FloatArray,
) {
    val sampleCount: Int get() = left.size
    val size: Int get() = left.size
}

private class ButterworthLowPass(sampleRateHz: Int, cutoffHz: Double) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var z1: Double = 0.0
    private var z2: Double = 0.0

    init {
        val w0 = 2.0 * PI * cutoffHz / sampleRateHz.toDouble()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * sqrt(0.5))
        val a0 = 1.0 + alpha
        b0 = ((1.0 - cosW0) / 2.0) / a0
        b1 = (1.0 - cosW0) / a0
        b2 = b0
        a1 = (-2.0 * cosW0) / a0
        a2 = (1.0 - alpha) / a0
    }

    fun process(input: Double): Double {
        val output = b0 * input + z1
        z1 = b1 * input - a1 * output + z2
        z2 = b2 * input - a2 * output
        return output
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }
}

/**
 * Stereo center-channel vocal-cancellation filter with bass preservation.
 *
 * The signal is split at [bassCrossoverHz] (default 180 Hz) using complementary
 * low/high bands. Above the crossover, the center-panned vocal is removed with
 * the classic side signal `(L - R) * vocalCut`, where `vocalCut` in `0f..1f`
 * blends from transparent bypass (`0f`) to full cancellation (`1f`):
 *
 * ```
 * lowL  = lowPass(L)                  lowR  = lowPass(R)
 * highL = L - lowL                    highR = R - lowR
 * side  = (highL - highR) * vocalCut
 * outL  = lowL + highL * (1 - vocalCut) + side
 * outR  = lowR + highR * (1 - vocalCut) - side
 * ```
 *
 * Below 180 Hz the low bands are passed through untouched, so center-panned
 * bass/kick fundamentals survive full vocal cancellation. At `vocalCut = 1f`
 * the high band reduces to `side` and `-side`; at `0f` the filter is an exact
 * bypass because `low + high == input`.
 *
 * The filter is streaming/stateful; call [reset] when seeking or switching
 * tracks. Instances are safe for sequential use from one audio thread and
 * synchronize their public operations.
 */
class VocalCancellationFilter(
    val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    val bassCrossoverHz: Float = DEFAULT_BASS_CROSSOVER_HZ,
) {
    private val lowPassLeft: ButterworthLowPass
    private val lowPassRight: ButterworthLowPass

    init {
        require(sampleRateHz > 0) { "sampleRateHz must be > 0; was $sampleRateHz" }
        require(bassCrossoverHz.isFinite() && bassCrossoverHz > 0f) {
            "bassCrossoverHz must be finite and > 0; was $bassCrossoverHz"
        }
        val nyquist = sampleRateHz / 2.0
        require(bassCrossoverHz.toDouble() < nyquist) {
            "bassCrossoverHz ($bassCrossoverHz) must be below Nyquist ($nyquist)"
        }
        val cutoff = bassCrossoverHz.toDouble()
        lowPassLeft = ButterworthLowPass(sampleRateHz, cutoff)
        lowPassRight = ButterworthLowPass(sampleRateHz, cutoff)
    }

    @Synchronized
    fun reset() {
        lowPassLeft.reset()
        lowPassRight.reset()
    }

    /** Processes one stereo frame through the stateful filter. */
    @Synchronized
    fun processSample(left: Float, right: Float, vocalCut: Float = 1f): StereoFrame =
        processFrame(left = left, right = right, cut = sanitizeVocalCut(vocalCut).toDouble())

    /**
     * Processes whole stereo buffers without mutating the inputs.
     *
     * @throws IllegalArgumentException when channel lengths differ.
     */
    @Synchronized
    fun process(left: FloatArray, right: FloatArray, vocalCut: Float = 1f): StereoBuffer {
        require(left.size == right.size) {
            "Stereo channels must have equal length; left=${left.size}, right=${right.size}"
        }
        val cut = sanitizeVocalCut(vocalCut).toDouble()
        val outLeft = FloatArray(left.size)
        val outRight = FloatArray(right.size)
        for (index in left.indices) {
            val frame = processFrame(left = left[index], right = right[index], cut = cut)
            outLeft[index] = frame.left
            outRight[index] = frame.right
        }
        return StereoBuffer(left = outLeft, right = outRight)
    }

    /**
     * Processes stereo buffers in place without allocating an output buffer.
     *
     * @throws IllegalArgumentException when channel lengths differ.
     */
    @Synchronized
    fun processInPlace(left: FloatArray, right: FloatArray, vocalCut: Float = 1f) {
        require(left.size == right.size) {
            "Stereo channels must have equal length; left=${left.size}, right=${right.size}"
        }
        val cut = sanitizeVocalCut(vocalCut).toDouble()
        for (index in left.indices) {
            val frame = processFrame(left = left[index], right = right[index], cut = cut)
            left[index] = frame.left
            right[index] = frame.right
        }
    }

    private fun processFrame(left: Float, right: Float, cut: Double): StereoFrame {
        val lowL = lowPassLeft.process(left.toDouble())
        val lowR = lowPassRight.process(right.toDouble())
        val highL = left.toDouble() - lowL
        val highR = right.toDouble() - lowR
        val side = (highL - highR) * cut
        val residual = 1.0 - cut
        val outL = lowL + highL * residual + side
        val outR = lowR + highR * residual - side
        return StereoFrame(left = outL.toFloat(), right = outR.toFloat())
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ: Int = 48_000
        const val DEFAULT_BASS_CROSSOVER_HZ: Float = 180f

        /** Clamps [vocalCut] into `0f..1f`; NaN falls back to bypass (`0f`). */
        fun sanitizeVocalCut(vocalCut: Float): Float = when {
            vocalCut.isNaN() -> 0f
            vocalCut <= 0f -> 0f
            vocalCut >= 1f -> 1f
            else -> vocalCut
        }
    }
}

// ── Engine state & controller ────────────────────────────────────────────────

/** Complete snapshot published by [SpatialKaraokeEngine]. */
data class KaraokeState(
    val document: LrcDocument = LrcDocument.EMPTY,
    val positionMillis: Long = 0L,
    val durationMillis: Long = 0L,
    val isPlaying: Boolean = false,
    val ribbon: KaraokeRibbonWindow = KaraokeRibbonWindow.EMPTY,
    /** Center-vocal cancellation depth `0f..1f` used by [SpatialKaraokeEngine.processStereo]. */
    val vocalCut: Float = SpatialKaraokeEngine.DEFAULT_VOCAL_CUT,
    /** Pitch/key transpose in semitones, clamped to -12..+12. */
    val keyTransposeSemitones: Int = 0,
    /** Sorted melody notes driving the pitch guide, if supplied. */
    val pitchGuide: List<PitchGuideNote> = emptyList(),
    /** Active pitch-guide target bar, or `null` during rests/no lyrics. */
    val pitchGuideBar: PitchGuideTargetBar? = null,
    val revision: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val previous: RibbonLyric? get() = ribbon.previous
    val current: RibbonLyric? get() = ribbon.current
    val next: RibbonLyric? get() = ribbon.next
    val currentLineIndex: Int? get() = ribbon.current?.lineIndex
    val wordProgress: Float get() = ribbon.wordProgress
    val lineProgress: Float get() = ribbon.lineProgress

    val metadata: LrcMetadata get() = document.metadata
    val lines: List<LyricLine> get() = document.lines
    val title: String? get() = document.metadata.title
    val artist: String? get() = document.metadata.artist
    val album: String? get() = document.metadata.album

    /** Alias for [pitchGuideBar]. */
    val targetPitchBar: PitchGuideTargetBar? get() = pitchGuideBar

    /** Alias for [keyTransposeSemitones]. */
    val keyTranspose: Int get() = keyTransposeSemitones
}

/**
 * Spatial Karaoke LRC Lyric Ribbon & Vocal-Reduction Engine for XREAL Aura.
 *
 * Owns:
 *  - parsing of standard and Enhanced LRC into a timed [LrcDocument],
 *  - an active/previous/next 3D lyric ribbon window with per-word fills,
 *  - selection of the current lyric line, upcoming line and word progress,
 *  - a pitch-guide target bar derived from optional melody notes (or the
 *    active lyric line) and transposed by the key state,
 *  - key-transpose semitone state in `-12..+12`,
 *  - a stereo bass-preserving vocal-cancellation DSP filter.
 *
 * All mutators recompute the derived ribbon/pitch state and publish a new
 * immutable [KaraokeState] through [state].
 */
class SpatialKaraokeEngine(
    initialLrc: String = "",
    initialDurationMillis: Long? = null,
    initialPitchGuide: List<PitchGuideNote> = emptyList(),
    initialKeyTranspose: Int = 0,
    initialVocalCut: Float = DEFAULT_VOCAL_CUT,
    val spatialStyle: RibbonSpatialStyle = RibbonSpatialStyle(),
    val vocalFilter: VocalCancellationFilter = VocalCancellationFilter(),
    private val defaultPitchMidiNote: Int = DEFAULT_PITCH_MIDI_NOTE,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onStateChanged: (KaraokeState) -> Unit = {},
) {
    private val stateLock: Any = Any()
    private val _state: MutableStateFlow<KaraokeState>
    val state: StateFlow<KaraokeState> get() = _state

    val current: KaraokeState get() = _state.value

    init {
        val document = LrcParser.parse(initialLrc, fallbackEndMillis = initialDurationMillis)
        val duration = maxOf(initialDurationMillis ?: 0L, document.durationMillis).coerceAtLeast(0L)
        val base = KaraokeState(
            document = document,
            durationMillis = duration,
            positionMillis = 0L,
            isPlaying = false,
            vocalCut = initialVocalCut,
            keyTransposeSemitones = initialKeyTranspose,
            pitchGuide = sanitizePitchGuide(initialPitchGuide),
            revision = 0L,
        )
        _state = MutableStateFlow(derive(base, bumpRevision = false, updatedAt = clock()))
    }

    // ── Loading & playback ──────────────────────────────────────────────────

    /**
     * Loads a new LRC / Enhanced-LRC document and resets transport to zero.
     * Vocal-cut and key-transpose preferences are preserved; the pitch guide is
     * replaced by [pitchGuide] (empty clears it).
     */
    fun loadLyrics(
        lrc: String,
        durationMillis: Long? = null,
        autoplay: Boolean = false,
        pitchGuide: List<PitchGuideNote> = emptyList(),
    ): KaraokeState {
        val document = LrcParser.parse(lrc, fallbackEndMillis = durationMillis)
        return loadDocument(
            document = document,
            durationMillis = durationMillis,
            autoplay = autoplay,
            pitchGuide = pitchGuide,
        )
    }

    fun load(
        lrc: String,
        durationMillis: Long? = null,
        autoplay: Boolean = false,
        pitchGuide: List<PitchGuideNote> = emptyList(),
    ): KaraokeState = loadLyrics(lrc, durationMillis, autoplay, pitchGuide)

    fun loadLrc(
        lrc: String,
        durationMillis: Long? = null,
        autoplay: Boolean = false,
        pitchGuide: List<PitchGuideNote> = emptyList(),
    ): KaraokeState = loadLyrics(lrc, durationMillis, autoplay, pitchGuide)

    /** Loads an already parsed document, resetting playback position. */
    fun loadDocument(
        document: LrcDocument,
        durationMillis: Long? = null,
        autoplay: Boolean = false,
        pitchGuide: List<PitchGuideNote> = emptyList(),
    ): KaraokeState {
        val safeDuration = maxOf(durationMillis ?: 0L, document.durationMillis).coerceAtLeast(0L)
        val cleanGuide = sanitizePitchGuide(pitchGuide)
        return update { state ->
            state.copy(
                document = document,
                durationMillis = safeDuration,
                positionMillis = 0L,
                isPlaying = autoplay,
                pitchGuide = cleanGuide,
            )
        }
    }

    fun play(): KaraokeState = update { it.copy(isPlaying = true) }

    fun pause(): KaraokeState = update { it.copy(isPlaying = false) }

    fun togglePlayback(): KaraokeState = update { it.copy(isPlaying = !it.isPlaying) }

    /** Seeks to [positionMillis], clamped to `0..durationMillis`. */
    fun seekTo(positionMillis: Long): KaraokeState = update { state ->
        val duration = state.durationMillis.coerceAtLeast(0L)
        state.copy(positionMillis = positionMillis.coerceIn(0L, duration))
    }

    /** Seeks to [seconds] (e.g. from `ExoPlayer.currentPosition / 1000.0`). */
    fun seekToSeconds(seconds: Double): KaraokeState = update { state ->
        if (!seconds.isFinite()) return@update state
        val duration = state.durationMillis.coerceAtLeast(0L)
        val millis = (seconds * 1_000.0).toLong().coerceIn(0L, duration)
        state.copy(positionMillis = millis)
    }

    /** Seeks by a signed delta, clamped to the track bounds. */
    fun seekBy(deltaMillis: Long): KaraokeState = update { state ->
        val duration = state.durationMillis.coerceAtLeast(0L)
        val target = saturatingAdd(state.positionMillis, deltaMillis).coerceIn(0L, duration)
        state.copy(positionMillis = target)
    }

    /**
     * Advances the playback clock by [deltaMillis]. Non-positive deltas are
     * ignored; reaching the track end pauses cleanly.
     */
    fun advanceBy(deltaMillis: Long): KaraokeState {
        if (deltaMillis <= 0L) return current
        return update { state ->
            val duration = state.durationMillis.coerceAtLeast(0L)
            val target = saturatingAdd(state.positionMillis, deltaMillis).coerceIn(0L, duration)
            val ended = duration > 0L && target >= duration
            state.copy(
                positionMillis = target,
                isPlaying = if (ended) false else state.isPlaying,
            )
        }
    }

    /** Advances the playback clock by [deltaSeconds] (fractional seconds). */
    fun advanceBySeconds(deltaSeconds: Double): KaraokeState {
        if (!deltaSeconds.isFinite() || deltaSeconds <= 0.0) return current
        val deltaMillis = (deltaSeconds * 1_000.0).toLong().coerceAtLeast(1L)
        return advanceBy(deltaMillis)
    }

    /** Returns transport to 00:00 without changing play/pause state. */
    fun restart(): KaraokeState = seekTo(0L)

    // ── Key transpose ───────────────────────────────────────────────────────

    /** Sets the key transpose in semitones, clamped to -12..+12. */
    fun setKeyTranspose(semitones: Int): KaraokeState = update { state ->
        state.copy(keyTransposeSemitones = semitones.coerceIn(MIN_TRANSPOSE_SEMITONES, MAX_TRANSPOSE_SEMITONES))
    }

    /** Adjusts the key transpose by [deltaSemitones], clamped to -12..+12. */
    fun transposeBy(deltaSemitones: Int): KaraokeState = update { state ->
        val target = (state.keyTransposeSemitones.toLong() + deltaSemitones.toLong())
            .coerceIn(MIN_TRANSPOSE_SEMITONES.toLong(), MAX_TRANSPOSE_SEMITONES.toLong())
            .toInt()
        state.copy(keyTransposeSemitones = target)
    }

    fun resetKeyTranspose(): KaraokeState = setKeyTranspose(0)

    // ── Pitch guide ─────────────────────────────────────────────────────────

    /**
     * Replaces the melody notes for the pitch-guide bar. Notes are clipped to
     * valid MIDI range and sorted; notes with `endMillis <= startMillis` are
     * dropped. Passing an empty list enables line-based fallback targets.
     */
    fun setPitchGuide(notes: List<PitchGuideNote>): KaraokeState {
        val clean = sanitizePitchGuide(notes)
        return update { state -> state.copy(pitchGuide = clean) }
    }

    fun clearPitchGuide(): KaraokeState = setPitchGuide(emptyList())

    // ── Vocal reduction ─────────────────────────────────────────────────────

    /** Sets the vocal-cut depth in `0f..1f`; NaN leaves the value unchanged. */
    fun setVocalCut(cut: Float): KaraokeState = update { state ->
        if (cut.isNaN()) return@update state
        state.copy(vocalCut = cut.coerceIn(0f, 1f))
    }

    /** Toggles between full vocal cut (`1f`) and off (`0f`). */
    fun toggleVocalReduction(): KaraokeState = update { state ->
        state.copy(vocalCut = if (state.vocalCut > 0f) 0f else 1f)
    }

    /**
     * Runs the stateful [vocalFilter] over a stereo buffer using [vocalCut]
     * (defaults to the live [KaraokeState.vocalCut]).
     */
    fun processStereo(
        left: FloatArray,
        right: FloatArray,
        vocalCut: Float = current.vocalCut,
    ): StereoBuffer = vocalFilter.process(left, right, vocalCut)

    /** Processes one stereo sample through the engine's [vocalFilter]. */
    fun processStereoFrame(
        left: Float,
        right: Float,
        vocalCut: Float = current.vocalCut,
    ): StereoFrame = vocalFilter.processSample(left, right, vocalCut)

    /** Clears the vocal filter's low-pass history (call on seek/track change). */
    fun resetVocalFilter() {
        vocalFilter.reset()
    }

    // ── Internal state plumbing ──────────────────────────────────────────────

    private fun update(transform: (KaraokeState) -> KaraokeState): KaraokeState {
        val next = synchronized(stateLock) {
            val derived = derive(transform(_state.value), bumpRevision = true, updatedAt = clock())
            _state.value = derived
            derived
        }
        onStateChanged(next)
        return next
    }

    private fun derive(
        base: KaraokeState,
        bumpRevision: Boolean,
        updatedAt: Long = clock(),
    ): KaraokeState {
        val duration = base.durationMillis.coerceAtLeast(0L)
        val position = base.positionMillis.coerceIn(0L, duration)
        val transpose = base.keyTransposeSemitones.coerceIn(MIN_TRANSPOSE_SEMITONES, MAX_TRANSPOSE_SEMITONES)
        val cut = if (base.vocalCut.isNaN()) DEFAULT_VOCAL_CUT else base.vocalCut.coerceIn(0f, 1f)
        return base.copy(
            positionMillis = position,
            durationMillis = duration,
            ribbon = buildRibbon(base.document, position),
            vocalCut = cut,
            keyTransposeSemitones = transpose,
            pitchGuideBar = buildPitchGuideBar(base.document, position, base.pitchGuide, transpose),
            revision = if (bumpRevision) base.revision + 1L else base.revision,
            updatedAtMillis = updatedAt,
        )
    }

    private fun buildRibbon(document: LrcDocument, positionMillis: Long): KaraokeRibbonWindow {
        if (document.lines.isEmpty()) return KaraokeRibbonWindow.EMPTY
        val activeIndex = document.lineIndexAt(positionMillis)
        val previousIndex = document.previousLineIndexAt(positionMillis)
        val nextIndex = document.nextLineIndexAt(positionMillis)

        val previous = document.lines.getOrNull(previousIndex)?.let { line ->
            ribbonLyric(
                line = line,
                index = previousIndex,
                slot = KaraokeRibbonSlot.PREVIOUS,
                positionMillis = positionMillis,
            )
        }
        val current = document.lines.getOrNull(activeIndex)?.let { line ->
            ribbonLyric(
                line = line,
                index = activeIndex,
                slot = KaraokeRibbonSlot.CURRENT,
                positionMillis = positionMillis,
            )
        }
        val next = document.lines.getOrNull(nextIndex)?.let { line ->
            ribbonLyric(
                line = line,
                index = nextIndex,
                slot = KaraokeRibbonSlot.NEXT,
                positionMillis = positionMillis,
            )
        }
        return KaraokeRibbonWindow(
            previous = previous,
            current = current,
            next = next,
            activeWordIndex = current?.activeWordIndex,
            wordProgress = current?.wordProgress ?: 0f,
            lineProgress = current?.progress ?: 0f,
        )
    }

    private fun ribbonLyric(
        line: LyricLine,
        index: Int,
        slot: KaraokeRibbonSlot,
        positionMillis: Long,
    ): RibbonLyric {
        val activeWordIndex = if (slot == KaraokeRibbonSlot.CURRENT) {
            resolveActiveWordIndex(line, positionMillis)
        } else {
            null
        }
        val ribbonWords = line.words.mapIndexed { wordIndex, word ->
            val wordFill = when (slot) {
                KaraokeRibbonSlot.PREVIOUS -> 1f
                KaraokeRibbonSlot.NEXT -> 0f
                KaraokeRibbonSlot.CURRENT -> word.progressAt(positionMillis)
            }
            RibbonWord(
                text = word.text,
                startMillis = word.startMillis,
                endMillis = word.endMillis,
                progress = wordFill,
                active = slot == KaraokeRibbonSlot.CURRENT && wordIndex == activeWordIndex,
                estimated = word.estimated,
            )
        }
        val lineProgress = when (slot) {
            KaraokeRibbonSlot.PREVIOUS -> 1f
            KaraokeRibbonSlot.NEXT -> 0f
            KaraokeRibbonSlot.CURRENT -> line.progressAt(positionMillis)
        }
        val wordProgress = when (slot) {
            KaraokeRibbonSlot.PREVIOUS -> 1f
            KaraokeRibbonSlot.NEXT -> 0f
            KaraokeRibbonSlot.CURRENT -> {
                val active = activeWordIndex?.let { ribbonWords.getOrNull(it) }
                active?.progress ?: lineProgress
            }
        }
        return RibbonLyric(
            lineIndex = index,
            slot = slot,
            text = line.text,
            startMillis = line.startMillis,
            endMillis = line.endMillis,
            progress = lineProgress,
            words = ribbonWords,
            activeWordIndex = activeWordIndex,
            wordProgress = wordProgress,
            anchor = spatialStyle.anchorFor(slot),
            widthScale = spatialStyle.scaleFor(slot),
            opacity = spatialStyle.opacityFor(slot),
            curvatureDeg = spatialStyle.curvatureDegFor(slot),
            enhanced = line.enhanced,
        )
    }

    private fun resolveActiveWordIndex(line: LyricLine, positionMillis: Long): Int? {
        if (line.words.isEmpty()) return null
        val sounding = line.words.indexOfFirst { it.isActiveAt(positionMillis) }
        if (sounding >= 0) return sounding
        // Degenerate zero-duration words: prefer the first word not yet complete.
        val upcoming = line.words.indexOfFirst { positionMillis < it.endMillis }
        if (upcoming >= 0) return upcoming
        return line.words.lastIndex
    }

    private fun buildPitchGuideBar(
        document: LrcDocument,
        positionMillis: Long,
        pitchGuide: List<PitchGuideNote>,
        transpose: Int,
    ): PitchGuideTargetBar? {
        if (pitchGuide.isNotEmpty()) {
            val note = pitchGuide.firstOrNull { it.isActiveAt(positionMillis) } ?: return null
            return createPitchBar(
                baseMidiNote = note.midiNote,
                startMillis = note.startMillis,
                endMillis = note.endMillis,
                progress = note.progressAt(positionMillis),
                label = note.label,
                transpose = transpose,
                synthesized = false,
            )
        }
        val line = document.lineAt(positionMillis) ?: return null
        return createPitchBar(
            baseMidiNote = PitchGuideTargetBar.clampMidiNote(defaultPitchMidiNote),
            startMillis = line.startMillis,
            endMillis = line.endMillis,
            progress = line.progressAt(positionMillis),
            label = line.text,
            transpose = transpose,
            synthesized = true,
        )
    }

    private fun createPitchBar(
        baseMidiNote: Int,
        startMillis: Long,
        endMillis: Long,
        progress: Float,
        label: String,
        transpose: Int,
        synthesized: Boolean,
    ): PitchGuideTargetBar {
        val base = PitchGuideTargetBar.clampMidiNote(baseMidiNote)
        val transposed = PitchGuideTargetBar.clampMidiNote(base + transpose)
        return PitchGuideTargetBar(
            midiNote = transposed,
            baseMidiNote = base,
            transposeSemitones = transpose,
            noteName = PitchGuideTargetBar.noteNameForMidi(transposed),
            frequencyHz = PitchGuideTargetBar.frequencyHzForMidi(transposed),
            startMillis = startMillis,
            endMillis = endMillis,
            progress = progress.coerceIn(0f, 1f),
            normalizedPitch = PitchGuideTargetBar.normalizedPitchForMidi(transposed),
            label = label,
            synthesized = synthesized,
        )
    }

    private fun sanitizePitchGuide(notes: List<PitchGuideNote>): List<PitchGuideNote> =
        notes.mapNotNull { note ->
            val start = note.startMillis.coerceAtLeast(0L)
            val end = note.endMillis.coerceAtLeast(0L)
            if (end <= start) {
                null
            } else {
                note.copy(
                    startMillis = start,
                    endMillis = end,
                    midiNote = PitchGuideTargetBar.clampMidiNote(note.midiNote),
                    label = note.label.trim(),
                )
            }
        }.sortedWith(compareBy<PitchGuideNote> { it.startMillis }.thenBy { it.endMillis })

    private fun saturatingAdd(value: Long, delta: Long): Long = when {
        delta > 0L && value > Long.MAX_VALUE - delta -> Long.MAX_VALUE
        delta < 0L && value < Long.MIN_VALUE - delta -> Long.MIN_VALUE
        else -> value + delta
    }

    companion object {
        const val MIN_TRANSPOSE_SEMITONES: Int = -12
        const val MAX_TRANSPOSE_SEMITONES: Int = 12
        const val DEFAULT_VOCAL_CUT: Float = 1f
        const val DEFAULT_PITCH_MIDI_NOTE: Int = 60
    }
}
