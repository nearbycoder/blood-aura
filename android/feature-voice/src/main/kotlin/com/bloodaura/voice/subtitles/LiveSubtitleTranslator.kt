package com.bloodaura.voice.subtitles

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.neutts.NeuTtsSynthesisRequest
import kotlin.math.abs
import kotlin.math.tan

/** Supported subtitle container formats. */
enum class SubtitleFormat {
    SRT,
    WEBVTT,
}

/** One parsed subtitle cue with half-open timing `[startMs, endMs)`. */
data class SubtitleCue(
    val sequence: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val identifier: String? = null,
    val translatedText: String? = null,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)

    val lineCount: Int
        get() = text.split('\n').count { it.isNotBlank() }

    fun isActiveAt(positionMs: Long): Boolean = positionMs >= startMs && positionMs < endMs

    fun overlaps(other: SubtitleCue): Boolean = startMs < other.endMs && other.startMs < endMs

    fun withTranslation(translated: String?): SubtitleCue =
        copy(translatedText = translated?.trim()?.takeIf { it.isNotEmpty() })

    fun shiftedBy(offsetMs: Long): SubtitleCue =
        copy(startMs = startMs + offsetMs, endMs = endMs + offsetMs)
}

/** Immutable parsed subtitle track with binary-search cue lookup. */
data class ParsedSubtitleTrack(
    val format: SubtitleFormat,
    val cues: List<SubtitleCue>,
    val warnings: List<String> = emptyList(),
) {
    private val sortedCues: List<SubtitleCue> by lazy(LazyThreadSafetyMode.NONE) {
        cues.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.sequence })
    }

    private val prefixMaxEndMs: LongArray by lazy(LazyThreadSafetyMode.NONE) {
        val array = LongArray(sortedCues.size)
        var running = Long.MIN_VALUE
        for (index in sortedCues.indices) {
            val end = sortedCues[index].endMs
            if (end > running) running = end
            array[index] = running
        }
        array
    }

    val durationMs: Long get() = cues.maxOfOrNull { it.endMs } ?: 0L

    val translatedCount: Int get() = cues.count { !it.translatedText.isNullOrBlank() }

    fun cueBySequence(sequence: Int): SubtitleCue? = cues.firstOrNull { it.sequence == sequence }

    /**
     * Returns every cue active at [positionMs] (start inclusive, end exclusive),
     * including overlapping cues, in start-time order.
     *
     * Uses binary search to find the last cue that starts at or before the
     * position, then walks backward only while earlier cues can still cover it.
     */
    fun activeCuesAt(positionMs: Long): List<SubtitleCue> {
        val sorted = sortedCues
        if (sorted.isEmpty() || positionMs < sorted[0].startMs) return emptyList()

        var low = 0
        var high = sorted.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sorted[mid].startMs <= positionMs) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        var index = low - 1
        if (index < 0) return emptyList()

        val active = ArrayList<SubtitleCue>()
        val maxEnds = prefixMaxEndMs
        while (index >= 0) {
            if (maxEnds[index] <= positionMs) break
            val cue = sorted[index]
            if (cue.endMs > positionMs) active.add(cue)
            index--
        }
        active.reverse()
        return active
    }

    /** Shifts all cues by [offsetMs], dropping cues that end at or before zero. */
    fun shiftedBy(offsetMs: Long): ParsedSubtitleTrack {
        if (offsetMs == 0L) return this
        val shifted = ArrayList<SubtitleCue>(cues.size)
        for (cue in cues) {
            val newEnd = cue.endMs + offsetMs
            if (newEnd <= 0L) continue
            val newStart = (cue.startMs + offsetMs).coerceAtLeast(0L)
            shifted.add(cue.copy(startMs = newStart, endMs = newEnd))
        }
        return copy(
            cues = shifted.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.sequence }),
        )
    }

    /** Shifts the track by a sync offset clamped to the ±10 s range. */
    fun withSyncOffset(offsetMs: Long): ParsedSubtitleTrack = shiftedBy(clampSyncOffsetMs(offsetMs))

    fun withTranslation(sequence: Int, translatedText: String?): ParsedSubtitleTrack {
        val normalized = translatedText?.trim()?.takeIf { it.isNotEmpty() }
        var changed = false
        val updated = cues.map { cue ->
            if (cue.sequence == sequence && cue.translatedText != normalized) {
                changed = true
                cue.copy(translatedText = normalized)
            } else {
                cue
            }
        }
        return if (changed) copy(cues = updated) else this
    }
}

/** Maximum sync offset applied to subtitle lookups and cue shifting (10 seconds). */
const val SUBTITLE_MAX_SYNC_OFFSET_MS: Long = 10_000L

/** Clamps a subtitle sync offset to the supported ±10 second range. */
fun clampSyncOffsetMs(offsetMs: Long): Long =
    offsetMs.coerceIn(-SUBTITLE_MAX_SYNC_OFFSET_MS, SUBTITLE_MAX_SYNC_OFFSET_MS)

/** Parser for SRT and WebVTT subtitle tracks. */
object SubtitleParser {
    private val INLINE_SPACE_REGEX = Regex("[ \\t\\u00A0]+")
    private val TIMING_SPLIT_REGEX = Regex("\\s+")
    private val TAG_REGEX = Regex("</?[A-Za-z][^>]*>|<[0-9][0-9:.]*>")
    private val ASS_OVERRIDE_REGEX = Regex("\\{\\\\[^}]*\\}")
    private val ENTITY_REGEX = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")
    private val NOTE_BLOCK_REGEX = Regex("^NOTE(?:\\s|$)")

    private data class TimingRange(val startMs: Long, val endMs: Long)

    /** Detects WebVTT by its header, falling back to SRT. */
    fun detectFormat(content: String): SubtitleFormat {
        val normalized = normalizeContent(content).trimStart()
        return if (normalized.startsWith("WEBVTT")) SubtitleFormat.WEBVTT else SubtitleFormat.SRT
    }

    fun parse(content: String, format: SubtitleFormat? = null): ParsedSubtitleTrack {
        val resolved = format ?: detectFormat(content)
        return when (resolved) {
            SubtitleFormat.SRT -> parseSrt(content)
            SubtitleFormat.WEBVTT -> parseWebVtt(content)
        }
    }

    fun parseSrt(content: String): ParsedSubtitleTrack {
        val normalized = normalizeContent(content)
        val blocks = splitBlocks(normalized)
        val cues = ArrayList<SubtitleCue>()
        val warnings = ArrayList<String>()
        var nextSequence = 0
        var blockNumber = 0

        for (block in blocks) {
            blockNumber++
            if (block.isEmpty()) continue
            val timingIndex = when {
                block[0].contains("-->") -> 0
                block.size > 1 && block[1].contains("-->") -> 1
                else -> {
                    warnings.add("SRT block $blockNumber: missing timing line")
                    continue
                }
            }
            val identifier = if (timingIndex == 1) block[0].trim().takeIf { it.isNotEmpty() } else null
            val timing = parseTimingLine(block[timingIndex])
            if (timing == null) {
                warnings.add("SRT block $blockNumber: invalid timestamp line")
                continue
            }
            if (timing.endMs <= timing.startMs) {
                warnings.add("SRT block $blockNumber: end timestamp must be after start")
                continue
            }
            val rawText = block.drop(timingIndex + 1).joinToString("\n")
            val text = stripMarkup(rawText)
            if (text.isEmpty()) {
                warnings.add("SRT block $blockNumber: empty cue text")
                continue
            }
            cues.add(
                SubtitleCue(
                    sequence = nextSequence++,
                    startMs = timing.startMs,
                    endMs = timing.endMs,
                    text = text,
                    identifier = identifier,
                ),
            )
        }

        val sorted = cues.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.sequence })
        return ParsedSubtitleTrack(SubtitleFormat.SRT, sorted, warnings)
    }

    fun parseWebVtt(content: String): ParsedSubtitleTrack {
        val normalized = normalizeContent(content)
        val allLines = normalized.split('\n')
        var bodyStart = 0
        if (allLines.firstOrNull()?.trimStart()?.startsWith("WEBVTT") == true) {
            bodyStart = 1
            while (
                bodyStart < allLines.size &&
                allLines[bodyStart].isNotBlank() &&
                !allLines[bodyStart].contains("-->")
            ) {
                bodyStart++
            }
        }
        val blocks = splitBlocks(allLines.drop(bodyStart).joinToString("\n"))
        val cues = ArrayList<SubtitleCue>()
        val warnings = ArrayList<String>()
        var nextSequence = 0
        var blockNumber = 0

        for (block in blocks) {
            blockNumber++
            if (block.isEmpty()) continue
            val firstTrim = block[0].trim()
            if (
                NOTE_BLOCK_REGEX.containsMatchIn(firstTrim) ||
                firstTrim == "STYLE" ||
                firstTrim.startsWith("STYLE ") ||
                firstTrim == "REGION" ||
                firstTrim.startsWith("REGION ")
            ) {
                continue
            }
            val timingIndex = when {
                block[0].contains("-->") -> 0
                block.size > 1 && block[1].contains("-->") -> 1
                else -> {
                    warnings.add("VTT block $blockNumber: missing timing line")
                    continue
                }
            }
            val identifier = if (timingIndex == 1) block[0].trim().takeIf { it.isNotEmpty() } else null
            val timing = parseTimingLine(block[timingIndex])
            if (timing == null) {
                warnings.add("VTT block $blockNumber: invalid timestamp line")
                continue
            }
            if (timing.endMs <= timing.startMs) {
                warnings.add("VTT block $blockNumber: end timestamp must be after start")
                continue
            }
            val rawText = block.drop(timingIndex + 1).joinToString("\n")
            val text = stripMarkup(rawText)
            if (text.isEmpty()) {
                warnings.add("VTT block $blockNumber: empty cue text")
                continue
            }
            cues.add(
                SubtitleCue(
                    sequence = nextSequence++,
                    startMs = timing.startMs,
                    endMs = timing.endMs,
                    text = text,
                    identifier = identifier,
                ),
            )
        }

        val sorted = cues.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.sequence })
        return ParsedSubtitleTrack(SubtitleFormat.WEBVTT, sorted, warnings)
    }

    /**
     * Parses `HH:MM:SS,mmm`, `HH:MM:SS.mmm`, `MM:SS.mmm` or `MM:SS,mmm`
     * timestamps into milliseconds. Returns null for malformed values.
     */
    fun parseTimestampMs(raw: String): Long? {
        val token = raw.trim()
        if (token.isEmpty()) return null
        val parts = token.split(':')
        if (parts.size != 2 && parts.size != 3) return null

        val last = parts.last()
        val separatorIndex = last.indexOfFirst { it == '.' || it == ',' }
        if (separatorIndex <= 0 || separatorIndex == last.lastIndex) return null
        val secondsPart = last.substring(0, separatorIndex)
        val fractionPart = last.substring(separatorIndex + 1)
        if (!isAsciiDigits(secondsPart) || !isAsciiDigits(fractionPart)) return null
        if (fractionPart.length > 3) return null

        val seconds = secondsPart.toLongOrNull() ?: return null
        if (seconds !in 0L..59L) return null
        val millis = fractionPart.padEnd(3, '0').toLongOrNull() ?: return null

        val minutesPart: String
        val hoursPart: String
        if (parts.size == 3) {
            hoursPart = parts[0]
            minutesPart = parts[1]
        } else {
            hoursPart = "0"
            minutesPart = parts[0]
        }
        if (!isAsciiDigits(hoursPart) || !isAsciiDigits(minutesPart)) return null
        val minutes = minutesPart.toLongOrNull() ?: return null
        if (minutes !in 0L..59L) return null
        val hours = hoursPart.toLongOrNull() ?: return null
        if (hours < 0L || hours > 100_000L) return null

        return hours * 3_600_000L + minutes * 60_000L + seconds * 1_000L + millis
    }

    /** Strips HTML/WebVTT tags, ASS overrides and decodes common entities. */
    fun stripMarkup(raw: String): String {
        val withoutAss = ASS_OVERRIDE_REGEX.replace(raw, "")
        val withoutTags = TAG_REGEX.replace(withoutAss, "")
        val decoded = decodeEntities(withoutTags)
        val cleanedLines = ArrayList<String>()
        for (line in decoded.split('\n')) {
            val normalized = INLINE_SPACE_REGEX.replace(line, " ").trim()
            if (normalized.isNotEmpty()) cleanedLines.add(normalized)
        }
        return cleanedLines.joinToString("\n")
    }

    private fun normalizeContent(raw: String): String =
        raw.removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u2028', '\n')
            .replace('\u2029', '\n')

    private fun splitBlocks(content: String): List<List<String>> {
        val blocks = ArrayList<List<String>>()
        val current = ArrayList<String>()
        for (line in content.split('\n')) {
            if (line.isBlank()) {
                if (current.isNotEmpty()) {
                    blocks.add(current.toList())
                    current.clear()
                }
            } else {
                current.add(line)
            }
        }
        if (current.isNotEmpty()) blocks.add(current.toList())
        return blocks
    }

    private fun parseTimingLine(line: String): TimingRange? {
        val arrow = line.indexOf("-->")
        if (arrow < 0) return null
        val left = line.substring(0, arrow).trim()
        val right = line.substring(arrow + 3).trim()
        if (left.isEmpty() || right.isEmpty()) return null
        val startToken = left.split(TIMING_SPLIT_REGEX).firstOrNull() ?: return null
        val endToken = right.split(TIMING_SPLIT_REGEX).firstOrNull() ?: return null
        val startMs = parseTimestampMs(startToken) ?: return null
        val endMs = parseTimestampMs(endToken) ?: return null
        return TimingRange(startMs, endMs)
    }

    private fun decodeEntities(text: String): String = ENTITY_REGEX.replace(text) { match ->
        val token = match.groupValues[1]
        when {
            token == "amp" -> "&"
            token == "lt" -> "<"
            token == "gt" -> ">"
            token == "quot" -> "\""
            token == "apos" -> "'"
            token == "nbsp" -> " "
            token.startsWith("#x", ignoreCase = true) -> {
                val code = token.drop(2).toIntOrNull(16)
                if (code != null) codePointToString(code) else match.value
            }
            token.startsWith("#") -> {
                val code = token.drop(1).toIntOrNull()
                if (code != null) codePointToString(code) else match.value
            }
            else -> match.value
        }
    }

    private fun codePointToString(codePoint: Int): String =
        if (codePoint in 1..0x10FFFF) String(Character.toChars(codePoint)) else ""

    private fun isAsciiDigits(value: String): Boolean =
        value.isNotEmpty() && value.all { it in '0'..'9' }
}

/** Pluggable translation seam for bilingual subtitle tracks. */
fun interface SubtitleTextTranslator {
    fun translate(text: String, sourceLanguage: String, targetLanguage: String): String?
}

/** How subtitle cues are turned into spoken NeuTTS audio descriptions. */
enum class AudioDescriptionMode {
    OFF,
    SOUND_EFFECTS_ONLY,
    ALL_CUES,
}

enum class AudioDescriptionKind {
    SOUND_EFFECT,
    NARRATION,
}

/** One audio-description cue ready to be synthesized by NeuTTS Mini 1. */
data class AudioDescriptionCue(
    val sourceCueSequence: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val language: String = "en",
    val kind: AudioDescriptionKind = AudioDescriptionKind.SOUND_EFFECT,
    val voiceId: String? = null,
    val speechRate: Float = 1f,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)

    fun isActiveAt(positionMs: Long): Boolean = positionMs >= startMs && positionMs < endMs

    fun toNeuTtsRequest(
        voiceId: String? = this.voiceId,
        language: String = this.language,
        speechRate: Float = this.speechRate,
        seed: Long = 0L,
        playAudio: Boolean = true,
    ): NeuTtsSynthesisRequest = NeuTtsSynthesisRequest(
        text = text,
        language = language,
        voiceId = voiceId,
        seed = seed,
        speechRate = speechRate,
        playAudio = playAudio,
    )
}

/**
 * Extracts SDH sound descriptions (or every cue) from subtitles and emits
 * deduplicated [AudioDescriptionCue]s / NeuTTS synthesis requests as playback
 * advances. Seeking backwards resets the emitted state.
 */
class NeuTtsAudioDescriptionEmitter(
    var mode: AudioDescriptionMode = AudioDescriptionMode.SOUND_EFFECTS_ONLY,
    var language: String = "en",
    var voiceId: String? = null,
    var speechRate: Float = 1f,
    private val onCue: ((AudioDescriptionCue) -> Unit)? = null,
    private val onSynthesisRequest: ((NeuTtsSynthesisRequest) -> Unit)? = null,
) {
    private val emittedKeys = HashSet<String>()
    private var lastPositionMs: Long = Long.MIN_VALUE

    fun reset() {
        emittedKeys.clear()
        lastPositionMs = Long.MIN_VALUE
    }

    fun extract(cues: List<SubtitleCue>): List<AudioDescriptionCue> {
        if (mode == AudioDescriptionMode.OFF) return emptyList()
        val result = ArrayList<AudioDescriptionCue>()
        val ordered = cues.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.sequence })
        for (cue in ordered) {
            val cleaned = SubtitleParser.stripMarkup(cue.text)
            if (cleaned.isBlank()) continue
            when (mode) {
                AudioDescriptionMode.OFF -> Unit
                AudioDescriptionMode.SOUND_EFFECTS_ONLY -> {
                    val descriptions = SDH_BRACKET_REGEX.findAll(cleaned).mapNotNull { match ->
                        val content = match.groupValues[1].ifBlank { match.groupValues[2] }.trim()
                        content.takeIf { it.isNotEmpty() }
                    }.toList()
                    if (descriptions.isNotEmpty()) {
                        result.add(
                            AudioDescriptionCue(
                                sourceCueSequence = cue.sequence,
                                startMs = cue.startMs,
                                endMs = cue.endMs,
                                text = descriptions.joinToString(", "),
                                language = language,
                                kind = AudioDescriptionKind.SOUND_EFFECT,
                                voiceId = voiceId,
                                speechRate = speechRate,
                            ),
                        )
                    }
                }
                AudioDescriptionMode.ALL_CUES -> {
                    val normalized = cleaned.replace(WHITESPACE_REGEX, " ").trim()
                    if (normalized.isNotEmpty()) {
                        result.add(
                            AudioDescriptionCue(
                                sourceCueSequence = cue.sequence,
                                startMs = cue.startMs,
                                endMs = cue.endMs,
                                text = normalized,
                                language = language,
                                kind = AudioDescriptionKind.NARRATION,
                                voiceId = voiceId,
                                speechRate = speechRate,
                            ),
                        )
                    }
                }
            }
        }
        return result
    }

    fun extract(track: ParsedSubtitleTrack): List<AudioDescriptionCue> = extract(track.cues)

    fun emitAt(cues: List<SubtitleCue>, positionMs: Long): List<AudioDescriptionCue> {
        val descriptions = extract(cues)
        val firstTick = lastPositionMs == Long.MIN_VALUE
        if (!firstTick && positionMs < lastPositionMs) {
            emittedKeys.clear()
        }
        val emittedNow = ArrayList<AudioDescriptionCue>()
        if (mode != AudioDescriptionMode.OFF) {
            for (description in descriptions) {
                val key = keyOf(description)
                if (key in emittedKeys) continue
                val active = description.startMs <= positionMs && positionMs < description.endMs
                val startedInWindow = !firstTick &&
                    positionMs >= lastPositionMs &&
                    description.startMs > lastPositionMs &&
                    description.startMs <= positionMs
                if (active || startedInWindow) {
                    emittedKeys.add(key)
                    emittedNow.add(description)
                }
            }
        }
        lastPositionMs = positionMs
        emittedNow.sortWith(compareBy<AudioDescriptionCue> { it.startMs }.thenBy { it.sourceCueSequence })
        for (description in emittedNow) {
            onCue?.invoke(description)
            onSynthesisRequest?.invoke(
                description.toNeuTtsRequest(
                    voiceId = voiceId,
                    language = language,
                    speechRate = speechRate,
                ),
            )
        }
        return emittedNow
    }

    fun emitAt(track: ParsedSubtitleTrack, positionMs: Long): List<AudioDescriptionCue> =
        emitAt(track.cues, positionMs)

    private fun keyOf(description: AudioDescriptionCue): String =
        "${description.sourceCueSequence}:${description.startMs}:${description.endMs}:${description.text}"

    private companion object {
        val WHITESPACE_REGEX = Regex("\\s+")
        val SDH_BRACKET_REGEX = Regex("\\[([^\\]]+)]|\\(([^)]+)\\)")
    }
}

/** One rendered line of the bilingual overlay. */
data class BilingualTextLine(
    val language: String,
    val text: String,
    val isTranslated: Boolean,
)

/** Spatial and typographic tuning for the bilingual subtitle overlay. */
data class BilingualOverlayConfig(
    val primaryLanguage: String = "en",
    val translatedLanguage: String? = null,
    val showPrimary: Boolean = true,
    val showTranslated: Boolean = true,
    val maxLinesPerLanguage: Int = 2,
    val azimuthDeg: Float = 0f,
    val elevationDeg: Float = -12f,
    val baseDistanceMeters: Float = 2.1f,
    val widthMeters: Float = 0.68f,
    val curveDeg: Float = 24f,
    val lineHeightDeg: Float = 2.2f,
    val lineGapDeg: Float = 0.4f,
    val verticalPaddingDeg: Float = 0.8f,
    val stackGapDeg: Float = 1f,
    val comfortMarginDeg: Float = 0.5f,
    val depthPopoutMeters: Float = 0.22f,
    val popoutDurationMs: Long = 220L,
    val maxSimultaneousCues: Int = 3,
)

/** One additive-optics-ready spatial overlay composite for an active cue. */
data class SpatialSubtitleOverlay(
    val cueSequence: Int,
    val primaryText: String,
    val translatedText: String?,
    val lines: List<BilingualTextLine>,
    val pose: SpatialPose,
    val angularWidthDeg: Float,
    val angularHeightDeg: Float,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val inComfortCone: Boolean,
    val fitsComfortCone: Boolean,
    val inFov: Boolean,
    val depthPopoutMeters: Float,
    val popoutFactor: Float,
    val translationPending: Boolean,
    val stackIndex: Int,
)

/** All overlays visible at a playback position. */
data class SubtitleOverlayFrame(
    val positionMs: Long,
    val effectivePositionMs: Long,
    val syncOffsetMs: Long,
    val overlays: List<SpatialSubtitleOverlay>,
) {
    val isEmpty: Boolean get() = overlays.isEmpty()

    val primaryText: String? get() = overlays.firstOrNull()?.primaryText

    val translatedText: String? get() = overlays.firstOrNull()?.translatedText
}

/**
 * Composes active cues into one or more stacked dual-language overlays inside
 * XREAL Aura's 54° × 34° comfort cone, with a radial depth popout on cue entry.
 */
class BilingualSubtitleCompositor(
    var config: BilingualOverlayConfig = BilingualOverlayConfig(),
) {
    private data class Draft(
        val cue: SubtitleCue,
        val primaryText: String,
        val translatedText: String?,
        val lines: List<BilingualTextLine>,
        val heightDeg: Float,
        val translationPending: Boolean,
    )

    private data class Slot(
        val draft: Draft,
        val worstHeightDeg: Float,
        val heightMeters: Float,
    )

    fun composeFrame(
        track: ParsedSubtitleTrack,
        positionMs: Long,
        syncOffsetMs: Long = 0L,
    ): SubtitleOverlayFrame {
        val effective = positionMs - syncOffsetMs
        val active = track.activeCuesAt(effective)
        return SubtitleOverlayFrame(
            positionMs = positionMs,
            effectivePositionMs = effective,
            syncOffsetMs = syncOffsetMs,
            overlays = compose(active, effective),
        )
    }

    fun compose(activeCues: List<SubtitleCue>, positionMs: Long): List<SpatialSubtitleOverlay> {
        if (activeCues.isEmpty()) return emptyList()
        val cfg = config
        val maxVisible = cfg.maxSimultaneousCues.coerceAtLeast(1)
        val selected = activeCues
            .sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.sequence })
            .take(maxVisible)
        val maxLines = cfg.maxLinesPerLanguage.coerceAtLeast(1)
        val lineHeight = cfg.lineHeightDeg.coerceAtLeast(0.1f)
        val lineGap = cfg.lineGapDeg.coerceAtLeast(0f)
        val verticalPadding = cfg.verticalPaddingDeg.coerceAtLeast(0f)

        val drafts = ArrayList<Draft>(selected.size)
        for (cue in selected) {
            val limitedPrimary = if (cfg.showPrimary) limitLines(cue.text, maxLines) else ""
            val translatedRaw = cue.translatedText?.trim()?.takeIf { it.isNotEmpty() }
            val limitedTranslated = if (cfg.showTranslated && translatedRaw != null) {
                limitLines(translatedRaw, maxLines)
            } else {
                ""
            }
            val lines = ArrayList<BilingualTextLine>(2)
            if (limitedPrimary.isNotEmpty()) {
                lines.add(BilingualTextLine(cfg.primaryLanguage, limitedPrimary, isTranslated = false))
            }
            if (limitedTranslated.isNotEmpty()) {
                lines.add(
                    BilingualTextLine(
                        language = cfg.translatedLanguage ?: "translated",
                        text = limitedTranslated,
                        isTranslated = true,
                    ),
                )
            }
            if (lines.isEmpty()) continue
            val visualLines = lines.sumOf { line -> visualLineCount(line.text) }
            val heightDeg = verticalPadding * 2f +
                visualLines * lineHeight +
                (visualLines - 1).coerceAtLeast(0) * lineGap
            val pending = cfg.showTranslated &&
                !cfg.translatedLanguage.isNullOrBlank() &&
                translatedRaw == null
            drafts.add(
                Draft(
                    cue = cue,
                    primaryText = limitedPrimary,
                    translatedText = limitedTranslated.takeIf { it.isNotEmpty() },
                    lines = lines,
                    heightDeg = heightDeg,
                    translationPending = pending,
                ),
            )
        }
        if (drafts.isEmpty()) return emptyList()

        val margin = cfg.comfortMarginDeg.coerceIn(0f, 10f)
        val popoutConfig = cfg.depthPopoutMeters.coerceIn(
            0f,
            (AuraHardwareProfile.MAX_RADIUS_METERS - AuraHardwareProfile.MIN_RADIUS_METERS).coerceAtLeast(0f),
        )
        val widthMeters = cfg.widthMeters.coerceIn(0.05f, AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS)

        val maxHalfWidthDeg = (AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f - margin).coerceAtLeast(0.5f)
        val minRadiusForWidth = radiusForAngularWidth(widthMeters, maxHalfWidthDeg * 2f)
        val minCenterRadius = maxOf(
            AuraHardwareProfile.MIN_RADIUS_METERS + popoutConfig,
            minRadiusForWidth + popoutConfig,
        )
        val centerRadius = maxOf(cfg.baseDistanceMeters, minCenterRadius)
            .coerceIn(AuraHardwareProfile.MIN_RADIUS_METERS, AuraHardwareProfile.MAX_RADIUS_METERS)
        val worstRadius = (centerRadius - popoutConfig).coerceAtLeast(AuraHardwareProfile.MIN_RADIUS_METERS)

        val worstWidthDeg = AuraHardwareProfile.angularWidthDeg(widthMeters, worstRadius)
        val allowedAzimuth = (
            AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f - margin - worstWidthDeg / 2f
            ).coerceAtLeast(0f)
        val azimuth = cfg.azimuthDeg.coerceIn(-allowedAzimuth, allowedAzimuth)

        val slots = ArrayList<Slot>(drafts.size)
        for (draft in drafts) {
            val heightMeters = AuraHardwareProfile.widthForDegrees(draft.heightDeg, centerRadius)
            val worstHeight = AuraHardwareProfile.angularHeightDeg(heightMeters, worstRadius)
            slots.add(Slot(draft, worstHeight, heightMeters))
        }

        val stackGap = cfg.stackGapDeg.coerceAtLeast(0f)
        val totalStackHeight = slots.sumOf { it.worstHeightDeg.toDouble() }.toFloat() +
            stackGap * (slots.size - 1).coerceAtLeast(0)
        val maxHalfHeightDeg = (AuraHardwareProfile.COMFORT_CONE_V_DEG / 2f - margin).coerceAtLeast(0.5f)
        val fitsVertically = totalStackHeight <= maxHalfHeightDeg * 2f + 0.001f
        val maxCenterElevation = (maxHalfHeightDeg - totalStackHeight / 2f).coerceAtLeast(0f)
        val stackCenterElevation = if (fitsVertically) {
            cfg.elevationDeg.coerceIn(-maxCenterElevation, maxCenterElevation)
        } else {
            0f
        }

        val overlays = ArrayList<SpatialSubtitleOverlay>(slots.size)
        var cursorTop = stackCenterElevation + totalStackHeight / 2f
        for ((index, slot) in slots.withIndex()) {
            val draft = slot.draft
            val slotElevation = cursorTop - slot.worstHeightDeg / 2f
            cursorTop -= slot.worstHeightDeg + stackGap

            val ageMs = (positionMs - draft.cue.startMs).coerceAtLeast(0L)
            val popoutFactor = if (cfg.popoutDurationMs <= 0L) {
                0f
            } else {
                (1f - ageMs.toFloat() / cfg.popoutDurationMs.toFloat()).coerceIn(0f, 1f)
            }
            val appliedPopout = popoutConfig * popoutFactor
            val actualRadius = (centerRadius - appliedPopout)
                .coerceAtLeast(AuraHardwareProfile.MIN_RADIUS_METERS)
            val aspectRatio = (widthMeters / slot.heightMeters.coerceAtLeast(0.001f))
                .coerceIn(0.05f, 20f)
            val pose = SpatialPose.fromSpherical(
                yawDeg = azimuth,
                elevationDeg = slotElevation,
                radiusMeters = actualRadius,
                widthMeters = widthMeters,
                aspectRatio = aspectRatio,
                curveDeg = cfg.curveDeg,
                scale = 1f,
            )
            val (angularWidth, angularHeight) = AuraHardwareProfile.angularSizeDeg(pose)
            val inComfortCone = AuraHardwareProfile.isInComfortCone(azimuth, slotElevation)
            val fitsComfortCone = inComfortCone &&
                abs(azimuth) + angularWidth / 2f <= AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f + 0.01f &&
                abs(slotElevation) + angularHeight / 2f <= AuraHardwareProfile.COMFORT_CONE_V_DEG / 2f + 0.01f
            overlays.add(
                SpatialSubtitleOverlay(
                    cueSequence = draft.cue.sequence,
                    primaryText = draft.primaryText,
                    translatedText = draft.translatedText,
                    lines = draft.lines,
                    pose = pose,
                    angularWidthDeg = angularWidth,
                    angularHeightDeg = angularHeight,
                    azimuthDeg = azimuth,
                    elevationDeg = slotElevation,
                    inComfortCone = inComfortCone,
                    fitsComfortCone = fitsComfortCone,
                    inFov = AuraHardwareProfile.isPanelFullyInFov(pose),
                    depthPopoutMeters = centerRadius - actualRadius,
                    popoutFactor = popoutFactor,
                    translationPending = draft.translationPending,
                    stackIndex = index,
                ),
            )
        }
        return overlays
    }

    private fun limitLines(text: String, maxLines: Int): String {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""
        if (lines.size <= maxLines) return lines.joinToString("\n")
        val kept = lines.take(maxLines).toMutableList()
        kept[kept.lastIndex] = kept.last().trimEnd() + "…"
        return kept.joinToString("\n")
    }

    private fun visualLineCount(text: String): Int =
        text.split('\n').count { it.isNotBlank() }.coerceAtLeast(1)

    private fun radiusForAngularWidth(widthMeters: Float, angularWidthDeg: Float): Float {
        val halfRadians = Math.toRadians((angularWidthDeg.coerceIn(0.1f, 179f) / 2f).toDouble())
        val tan = tan(halfRadians).toFloat().coerceAtLeast(0.0001f)
        return (widthMeters / (2f * tan)).coerceAtLeast(AuraHardwareProfile.MIN_RADIUS_METERS)
    }
}

/** Engine tuning for [LiveSubtitleTranslator]. */
data class SubtitleEngineConfig(
    val overlay: BilingualOverlayConfig = BilingualOverlayConfig(),
    val audioDescriptionMode: AudioDescriptionMode = AudioDescriptionMode.SOUND_EFFECTS_ONLY,
    val audioDescriptionLanguage: String = "en",
    val audioDescriptionVoiceId: String? = null,
    val audioDescriptionSpeechRate: Float = 1f,
    val autoTranslateOnLoad: Boolean = true,
)

/**
 * Real-time bilingual spatial subtitle engine:
 *  - parses SRT/WebVTT tracks,
 *  - binary-searches active cues with a ±10 s sync offset,
 *  - translates and composes bilingual overlays in the comfort cone,
 *  - emits NeuTTS audio-description cues.
 */
class LiveSubtitleTranslator(
    val config: SubtitleEngineConfig = SubtitleEngineConfig(),
    val translator: SubtitleTextTranslator? = null,
    private val audioDescriptionCueSink: ((AudioDescriptionCue) -> Unit)? = null,
    private val neuTtsRequestSink: ((NeuTtsSynthesisRequest) -> Unit)? = null,
) {
    companion object {
        const val MAX_SYNC_OFFSET_MS: Long = SUBTITLE_MAX_SYNC_OFFSET_MS
    }

    var track: ParsedSubtitleTrack? = null
        private set

    var syncOffsetMs: Long = 0L
        private set

    val compositor = BilingualSubtitleCompositor(config.overlay)

    val audioDescriptionEmitter = NeuTtsAudioDescriptionEmitter(
        mode = config.audioDescriptionMode,
        language = config.audioDescriptionLanguage,
        voiceId = config.audioDescriptionVoiceId,
        speechRate = config.audioDescriptionSpeechRate,
        onCue = { cue -> audioDescriptionCueSink?.invoke(cue) },
        onSynthesisRequest = { request -> neuTtsRequestSink?.invoke(request) },
    )

    val cues: List<SubtitleCue> get() = track?.cues.orEmpty()

    val overlayConfig: BilingualOverlayConfig get() = compositor.config

    fun load(content: String, format: SubtitleFormat? = null): ParsedSubtitleTrack {
        val parsed = SubtitleParser.parse(content, format)
        return loadTrack(parsed)
    }

    fun loadTrack(parsed: ParsedSubtitleTrack): ParsedSubtitleTrack {
        audioDescriptionEmitter.reset()
        val prepared = if (config.autoTranslateOnLoad) translateTrack(parsed) else parsed
        track = prepared
        return prepared
    }

    fun updateOverlayConfig(newConfig: BilingualOverlayConfig) {
        compositor.config = newConfig
    }

    fun activeCuesAt(positionMs: Long): List<SubtitleCue> {
        val current = track ?: return emptyList()
        return current.activeCuesAt(positionMs - syncOffsetMs)
    }

    fun composeAt(positionMs: Long): SubtitleOverlayFrame {
        val effective = positionMs - syncOffsetMs
        val active = track?.activeCuesAt(effective).orEmpty()
        return SubtitleOverlayFrame(
            positionMs = positionMs,
            effectivePositionMs = effective,
            syncOffsetMs = syncOffsetMs,
            overlays = compositor.compose(active, effective),
        )
    }

    fun renderAt(positionMs: Long): SubtitleOverlayFrame = composeAt(positionMs)

    fun setSyncOffsetMs(offsetMs: Long): Long {
        syncOffsetMs = clampSyncOffsetMs(offsetMs)
        return syncOffsetMs
    }

    fun nudgeSyncOffsetMs(deltaMs: Long): Long = setSyncOffsetMs(syncOffsetMs + deltaMs)

    fun setAudioDescriptionMode(mode: AudioDescriptionMode) {
        audioDescriptionEmitter.mode = mode
    }

    fun audioDescriptionCues(): List<AudioDescriptionCue> =
        audioDescriptionEmitter.extract(cues)

    fun emitAudioDescriptionsAt(positionMs: Long): List<AudioDescriptionCue> {
        val current = track ?: return emptyList()
        val effective = positionMs - syncOffsetMs
        return audioDescriptionEmitter.emitAt(current.cues, effective)
    }

    fun resetAudioDescriptions() {
        audioDescriptionEmitter.reset()
    }

    fun applyTranslation(sequence: Int, translatedText: String?): ParsedSubtitleTrack? {
        val current = track ?: return null
        val updated = current.withTranslation(sequence, translatedText)
        track = updated
        return updated
    }

    fun setTranslation(sequence: Int, translatedText: String?): ParsedSubtitleTrack? =
        applyTranslation(sequence, translatedText)

    fun translationFor(sequence: Int): String? = track?.cueBySequence(sequence)?.translatedText

    fun reset() {
        track = null
        syncOffsetMs = 0L
        audioDescriptionEmitter.reset()
    }

    private fun translateTrack(parsed: ParsedSubtitleTrack): ParsedSubtitleTrack {
        val target = compositor.config.translatedLanguage?.takeIf { it.isNotBlank() } ?: return parsed
        val activeTranslator = translator ?: return parsed
        val source = compositor.config.primaryLanguage
        var updated = parsed
        for (cue in parsed.cues) {
            val translated = runCatching {
                activeTranslator.translate(cue.text, source, target)
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            if (translated != null) {
                updated = updated.withTranslation(cue.sequence, translated)
            }
        }
        return updated
    }
}
