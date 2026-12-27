package com.bloodaura.voice.subtitles

import java.util.Locale
import kotlin.math.abs

/** Horizontal field of view used to place live captions near the active speaker. */
const val SPATIAL_LIVE_CAPTION_FOV_DEG: Float = 70f

/** Maximum number of visible characters per wrapped caption line. */
const val SPATIAL_LIVE_CAPTION_MAX_CHARS: Int = 42

/** Maximum number of visible lines per speaker caption card. */
const val SPATIAL_LIVE_CAPTION_MAX_LINES: Int = 2

/** Placeholder substituted for masked email addresses. */
const val SPATIAL_CAPTION_PII_EMAIL: String = "[email]"

/** Placeholder substituted for masked phone numbers. */
const val SPATIAL_CAPTION_PII_PHONE: String = "[phone]"

/** Placeholder substituted for masked six-digit verification codes. */
const val SPATIAL_CAPTION_PII_CODE: String = "[code]"

private const val CAPTION_ELLIPSIS = "…"

private val CAPTION_WHITESPACE_REGEX = Regex("\\s+")
private val CAPTION_EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
private val CAPTION_PHONE_CANDIDATE_REGEX =
    Regex("(?<![A-Za-z0-9])(?:\\+?\\d[\\d\\s().-]{5,}\\d)(?![A-Za-z0-9])")
private val CAPTION_SIX_DIGIT_CODE_REGEX = Regex("(?<!\\d)\\d{6}(?!\\d)")
private val CAPTION_DATE_LIKE_REGEX = Regex("\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}")

/** Tunable behavior for the real-time spatial caption stream. */
data class SpatialLiveCaptionConfig(
    val maxCharsPerLine: Int = SPATIAL_LIVE_CAPTION_MAX_CHARS,
    val maxVisibleLines: Int = SPATIAL_LIVE_CAPTION_MAX_LINES,
    val ttlMs: Long = 4_000L,
    val fadeOutMs: Long = 750L,
    val horizontalFovDeg: Float = SPATIAL_LIVE_CAPTION_FOV_DEG,
    val maskPii: Boolean = false,
    val includeSpeakerLabelsInSrt: Boolean = false,
)

/** One live transcription fragment emitted by speech recognition and diarization. */
data class SpatialCaptionFragment(
    val speakerId: String,
    val text: String,
    val timestampMs: Long,
    val azimuthDeg: Float = 0f,
    val elevationDeg: Float = 0f,
    val confidence: Float = 1f,
    val isFinal: Boolean = true,
)

/** A speaker card ready to be positioned in the spatial caption overlay. */
data class SpatialCaptionCard(
    val speakerId: String,
    val lines: List<String>,
    /** Normalized speaker azimuth in `(-180, 180]` degrees. */
    val azimuthDeg: Float,
    /** Azimuth clamped to the visible horizontal FOV for on-screen placement. */
    val displayAzimuthDeg: Float,
    val elevationDeg: Float,
    /** True when the speaker lies within the visible horizontal FOV. */
    val inFov: Boolean,
    val confidence: Float,
    val isFinal: Boolean,
    val startedAtMs: Long,
    val updatedAtMs: Long,
    val expiresAtMs: Long,
    /** Current fade opacity in `0f..1f` at the frame timestamp. */
    val opacity: Float,
    /** True when text overflowed the visible line budget and was ellipsized. */
    val truncated: Boolean,
) {
    val text: String get() = lines.joinToString("\n")

    val isExpired: Boolean get() = opacity <= 0f
}

/** All active directional caption cards at one point in time. */
data class SpatialCaptionFrame(
    val timestampMs: Long,
    val cards: List<SpatialCaptionCard>,
    val activeSpeakerId: String?,
) {
    val isEmpty: Boolean get() = cards.isEmpty()

    fun cardForSpeaker(speakerId: String): SpatialCaptionCard? =
        cards.firstOrNull { it.speakerId == speakerId }
}

/** One finalized utterance recorded for `.srt` export. */
data class SpatialCaptionSegment(
    val speakerId: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val azimuthDeg: Float,
    val confidence: Float,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

internal data class SpatialCaptionWrappedText(
    val lines: List<String>,
    val truncated: Boolean,
)

/** Normalizes any finite azimuth into the inclusive `-180f..180f` range. */
internal fun normalizeSpatialAzimuthDeg(azimuthDeg: Float): Float {
    if (!azimuthDeg.isFinite()) return 0f
    if (azimuthDeg in -180f..180f) return azimuthDeg
    var wrapped = (azimuthDeg + 180f) % 360f
    if (wrapped < 0f) wrapped += 360f
    return wrapped - 180f
}

/** Masks email addresses, phone numbers, and standalone six-digit codes. */
internal fun maskSpatialCaptionPii(text: String): String {
    if (text.isEmpty()) return text
    var masked = CAPTION_EMAIL_REGEX.replace(text, SPATIAL_CAPTION_PII_EMAIL)
    masked = CAPTION_PHONE_CANDIDATE_REGEX.replace(masked) { match ->
        val candidate = match.value
        val digits = candidate.count { it.isDigit() }
        if (digits in 7..15 && !CAPTION_DATE_LIKE_REGEX.matches(candidate.trim())) {
            SPATIAL_CAPTION_PII_PHONE
        } else {
            candidate
        }
    }
    masked = CAPTION_SIX_DIGIT_CODE_REGEX.replace(masked, SPATIAL_CAPTION_PII_CODE)
    return masked
}

/**
 * Collapses whitespace and word-wraps caption text into at most [maxLines]
 * lines of at most [maxChars] characters. Overflow is marked with an ellipsis.
 */
internal fun wrapSpatialCaptionLines(
    rawText: String,
    maxChars: Int,
    maxLines: Int,
): SpatialCaptionWrappedText {
    val width = maxChars.coerceAtLeast(1)
    val lineLimit = maxLines.coerceAtLeast(1)
    val normalized = rawText.replace(CAPTION_WHITESPACE_REGEX, " ").trim()
    if (normalized.isEmpty()) return SpatialCaptionWrappedText(emptyList(), truncated = false)

    val allLines = ArrayList<String>()
    val current = StringBuilder()

    fun flushCurrent() {
        if (current.isNotEmpty()) {
            allLines.add(current.toString())
            current.setLength(0)
        }
    }

    for (word in normalized.split(' ')) {
        if (word.isEmpty()) continue
        if (current.isNotEmpty() && current.length + 1 + word.length <= width) {
            current.append(' ').append(word)
            continue
        }
        flushCurrent()
        if (word.length <= width) {
            current.append(word)
        } else {
            var offset = 0
            while (offset < word.length) {
                val end = minOf(offset + width, word.length)
                current.append(word, offset, end)
                flushCurrent()
                offset = end
            }
        }
    }
    flushCurrent()

    if (allLines.isEmpty()) return SpatialCaptionWrappedText(emptyList(), truncated = false)
    val truncated = allLines.size > lineLimit
    if (!truncated) return SpatialCaptionWrappedText(allLines, truncated = false)

    val visible = allLines.take(lineLimit).toMutableList()
    val last = visible[visible.lastIndex]
    visible[visible.lastIndex] = if (last.length >= width) {
        last.take(width - 1).trimEnd() + CAPTION_ELLIPSIS
    } else {
        last + CAPTION_ELLIPSIS
    }
    return SpatialCaptionWrappedText(visible, truncated = true)
}

/**
 * Real-time directional spatial caption stream for accessibility and noisy
 * rooms. It attaches diarized speaker IDs, 3D placement angles, and confidence
 * scores to live caption fragments, wraps each speaker card into a compact
 * two-line / 42-character layout, fades stale captions after a TTL, optionally
 * masks PII, and can export the finalized stream as standard `.srt`.
 *
 * Not thread-safe; callers should confine mutations to one thread or guard
 * externally.
 */
class SpatialLiveCaptionTranscriber(
    val config: SpatialLiveCaptionConfig = SpatialLiveCaptionConfig(),
) {
    private val effectiveWidth: Int =
        config.maxCharsPerLine.coerceIn(1, SPATIAL_LIVE_CAPTION_MAX_CHARS)
    private val effectiveLines: Int =
        config.maxVisibleLines.coerceIn(1, SPATIAL_LIVE_CAPTION_MAX_LINES)
    private val effectiveTtlMs: Long = config.ttlMs.coerceAtLeast(1L)
    private val effectiveFadeOutMs: Long = config.fadeOutMs.coerceIn(0L, effectiveTtlMs)
    private val effectiveFovDeg: Float =
        if (config.horizontalFovDeg.isFinite()) {
            config.horizontalFovDeg.coerceIn(10f, 180f)
        } else {
            SPATIAL_LIVE_CAPTION_FOV_DEG
        }
    private val halfFovDeg: Float get() = effectiveFovDeg / 2f

    private data class ActiveEntry(
        val speakerId: String,
        val lines: List<String>,
        val truncated: Boolean,
        val azimuthDeg: Float,
        val elevationDeg: Float,
        val confidence: Float,
        val isFinal: Boolean,
        val startedAtMs: Long,
        val updatedAtMs: Long,
        val expiresAtMs: Long,
        val segmentStartMs: Long,
        val segmentIndex: Int?,
    )

    private class MutableSegment(
        val speakerId: String,
        val startMs: Long,
        var endMs: Long,
        val text: String,
        val azimuthDeg: Float,
        val confidence: Float,
    )

    private val entries = LinkedHashMap<String, ActiveEntry>()
    private val finalizedSegments = ArrayList<MutableSegment>()

    /** Ingests one live fragment and returns the updated speaker card. */
    fun ingest(fragment: SpatialCaptionFragment): SpatialCaptionCard? {
        val timestampMs = fragment.timestampMs.coerceAtLeast(0L)
        val speakerId = fragment.speakerId.trim()
        if (speakerId.isEmpty()) return null
        expireEntries(timestampMs)

        val normalizedInput = fragment.text.replace(CAPTION_WHITESPACE_REGEX, " ").trim()
        if (normalizedInput.isEmpty()) return null
        val processedText = if (config.maskPii) {
            maskSpatialCaptionPii(normalizedInput)
        } else {
            normalizedInput
        }
        if (processedText.isEmpty()) return null

        val azimuthDeg = normalizeSpatialAzimuthDeg(fragment.azimuthDeg)
        val elevationDeg = if (fragment.elevationDeg.isFinite()) {
            fragment.elevationDeg.coerceIn(-90f, 90f)
        } else {
            0f
        }
        val confidence = if (fragment.confidence.isFinite()) {
            fragment.confidence.coerceIn(0f, 1f)
        } else {
            0f
        }

        val existing = entries[speakerId]
        val segmentStartMs: Long
        var segmentIndex: Int? = null

        if (fragment.isFinal) {
            if (existing != null) {
                existing.segmentIndex?.let { closeSegment(it, timestampMs) }
                segmentStartMs = if (existing.isFinal) timestampMs else existing.segmentStartMs
            } else {
                segmentStartMs = timestampMs
            }
            val newSegment = MutableSegment(
                speakerId = speakerId,
                startMs = segmentStartMs,
                endMs = timestampMs + effectiveTtlMs,
                text = processedText,
                azimuthDeg = azimuthDeg,
                confidence = confidence,
            )
            segmentIndex = finalizedSegments.size
            finalizedSegments.add(newSegment)
        } else {
            segmentStartMs = when {
                existing == null -> timestampMs
                existing.isFinal -> {
                    existing.segmentIndex?.let { closeSegment(it, timestampMs) }
                    timestampMs
                }
                else -> existing.segmentStartMs
            }
        }

        val wrapped = wrapSpatialCaptionLines(processedText, effectiveWidth, effectiveLines)
        if (wrapped.lines.isEmpty()) return null

        val entry = ActiveEntry(
            speakerId = speakerId,
            lines = wrapped.lines,
            truncated = wrapped.truncated,
            azimuthDeg = azimuthDeg,
            elevationDeg = elevationDeg,
            confidence = confidence,
            isFinal = fragment.isFinal,
            startedAtMs = segmentStartMs,
            updatedAtMs = timestampMs,
            expiresAtMs = timestampMs + effectiveTtlMs,
            segmentStartMs = segmentStartMs,
            segmentIndex = segmentIndex,
        )
        entries[speakerId] = entry
        return entry.toCard(timestampMs)
    }

    /** Convenience overload accepting primitive fragment fields. */
    fun ingest(
        speakerId: String,
        text: String,
        timestampMs: Long,
        azimuthDeg: Float = 0f,
        confidence: Float = 1f,
        isFinal: Boolean = true,
        elevationDeg: Float = 0f,
    ): SpatialCaptionCard? = ingest(
        SpatialCaptionFragment(
            speakerId = speakerId,
            text = text,
            timestampMs = timestampMs,
            azimuthDeg = azimuthDeg,
            elevationDeg = elevationDeg,
            confidence = confidence,
            isFinal = isFinal,
        ),
    )

    /**
     * Pure view of the active caption cards at [timestampMs], including smooth
     * fade opacity as captions approach expiry. Does not mutate state.
     */
    fun frameAt(timestampMs: Long): SpatialCaptionFrame {
        val timestamp = timestampMs.coerceAtLeast(0L)
        val active = entries.values.filter { timestamp < it.expiresAtMs }
        val cards = active
            .map { it.toCard(timestamp) }
            .sortedWith(
                compareBy<SpatialCaptionCard> { it.displayAzimuthDeg }
                    .thenBy { it.speakerId },
            )
        val activeSpeakerId = active
            .maxWithOrNull(
                compareBy<ActiveEntry> { it.updatedAtMs }
                    .thenBy { it.confidence },
            )
            ?.speakerId
        return SpatialCaptionFrame(
            timestampMs = timestamp,
            cards = cards,
            activeSpeakerId = activeSpeakerId,
        )
    }

    /** Removes expired entries and returns the resulting frame at [timestampMs]. */
    fun tick(timestampMs: Long): SpatialCaptionFrame {
        val timestamp = timestampMs.coerceAtLeast(0L)
        expireEntries(timestamp)
        return frameAt(timestamp)
    }

    /** Snapshot of all finalized utterance segments, ordered by start time. */
    val transcriptSegments: List<SpatialCaptionSegment>
        get() = finalizedSegments
            .map { segment ->
                SpatialCaptionSegment(
                    speakerId = segment.speakerId,
                    startMs = segment.startMs,
                    endMs = segment.endMs,
                    text = segment.text,
                    azimuthDeg = segment.azimuthDeg,
                    confidence = segment.confidence,
                )
            }
            .sortedWith(
                compareBy<SpatialCaptionSegment> { it.startMs }
                    .thenBy { it.endMs }
                    .thenBy { it.speakerId },
            )

    /** Clears all active cards and recorded segments. */
    fun clear() {
        entries.clear()
        finalizedSegments.clear()
    }

    /**
     * Exports all finalized caption segments as standard SubRip (`.srt`) text:
     * one-based cue indexes, `HH:MM:SS,mmm --> HH:MM:SS,mmm` timings, and text
     * wrapped to the same ergonomic line budget as the live cards.
     */
    fun exportSrt(): String {
        val exportable = finalizedSegments.mapNotNull { segment ->
            val endMs = maxOf(segment.endMs, segment.startMs + 1L)
            val textInput = if (config.includeSpeakerLabelsInSrt) {
                "${segment.speakerId}: ${segment.text}"
            } else {
                segment.text
            }
            val wrapped = wrapSpatialCaptionLines(textInput, effectiveWidth, effectiveLines)
            if (wrapped.lines.isEmpty()) {
                null
            } else {
                ExportCue(
                    startMs = segment.startMs,
                    endMs = endMs,
                    lines = wrapped.lines,
                )
            }
        }.sortedWith(
            compareBy<ExportCue> { it.startMs }
                .thenBy { it.endMs }
                .thenBy { it.lines.joinToString("\n") },
        )
        if (exportable.isEmpty()) return ""

        val builder = StringBuilder()
        exportable.forEachIndexed { index, cue ->
            builder.append(index + 1).append('\n')
            builder.append(formatSrtTimestamp(cue.startMs))
                .append(" --> ")
                .append(formatSrtTimestamp(cue.endMs))
                .append('\n')
            cue.lines.forEach { line ->
                builder.append(line).append('\n')
            }
            builder.append('\n')
        }
        return builder.toString().trimEnd('\n') + "\n"
    }

    private data class ExportCue(
        val startMs: Long,
        val endMs: Long,
        val lines: List<String>,
    )

    private fun ActiveEntry.toCard(timestampMs: Long): SpatialCaptionCard {
        val displayAzimuth = azimuthDeg.coerceIn(-halfFovDeg, halfFovDeg)
        val inFov = abs(azimuthDeg) <= halfFovDeg + 0.0001f
        return SpatialCaptionCard(
            speakerId = speakerId,
            lines = lines,
            azimuthDeg = azimuthDeg,
            displayAzimuthDeg = displayAzimuth,
            elevationDeg = elevationDeg,
            inFov = inFov,
            confidence = confidence,
            isFinal = isFinal,
            startedAtMs = startedAtMs,
            updatedAtMs = updatedAtMs,
            expiresAtMs = expiresAtMs,
            opacity = this@SpatialLiveCaptionTranscriber.opacityAt(this, timestampMs),
            truncated = truncated,
        )
    }

    private fun opacityAt(entry: ActiveEntry, timestampMs: Long): Float {
        val remainingMs = entry.expiresAtMs - timestampMs
        if (remainingMs <= 0L) return 0f
        if (effectiveFadeOutMs <= 0L || remainingMs >= effectiveFadeOutMs) return 1f
        return (remainingMs.toFloat() / effectiveFadeOutMs.toFloat()).coerceIn(0f, 1f)
    }

    private fun closeSegment(index: Int, atMs: Long) {
        val segment = finalizedSegments.getOrNull(index) ?: return
        val closedEnd = maxOf(atMs, segment.startMs + 1L)
        if (closedEnd < segment.endMs) {
            segment.endMs = closedEnd
        }
    }

    private fun expireEntries(timestampMs: Long) {
        if (entries.isEmpty()) return
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (timestampMs >= entry.expiresAtMs) {
                entry.segmentIndex?.let { index ->
                    val segment = finalizedSegments.getOrNull(index)
                    if (segment != null && entry.expiresAtMs > segment.startMs) {
                        val boundedEnd = maxOf(entry.expiresAtMs, segment.startMs + 1L)
                        if (boundedEnd < segment.endMs) segment.endMs = boundedEnd
                    }
                }
                iterator.remove()
            }
        }
    }

    private companion object {
        fun formatSrtTimestamp(totalMs: Long): String {
            val safeMs = totalMs.coerceAtLeast(0L)
            val hours = safeMs / 3_600_000L
            val minutes = (safeMs % 3_600_000L) / 60_000L
            val seconds = (safeMs % 60_000L) / 1_000L
            val millis = safeMs % 1_000L
            return String.format(
                Locale.US,
                "%02d:%02d:%02d,%03d",
                hours,
                minutes,
                seconds,
                millis,
            )
        }
    }
}
