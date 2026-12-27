package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToLong

private val REPLAY_JSON: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    isLenient = true
    coerceInputValues = true
}

private val REPLAY_PRETTY_JSON: Json = Json(from = REPLAY_JSON) {
    prettyPrint = true
}

// ── Retention windows, tracks and chunks ───────────────────────────────────

/** Supported rolling replay retention windows on the Compute Puck. */
enum class ReplayRetention(val seconds: Int) {
    SEC_15(15),
    SEC_30(30),
    SEC_60(60),
    SEC_120(120),
    ;

    val windowUs: Long get() = seconds * 1_000_000L

    val label: String get() = "${seconds}s"

    companion object {
        fun fromSeconds(seconds: Int): ReplayRetention? = entries.firstOrNull { it.seconds == seconds }

        /** Picks the closest supported window for an arbitrary requested duration. */
        fun nearestFor(seconds: Int): ReplayRetention = entries.minBy { kotlin.math.abs(it.seconds - seconds) }
    }
}

/** Encoded media tracks kept by the circular replay buffer. */
@Serializable
enum class ReplayTrackKind(val wire: String, val isAudio: Boolean = false) {
    VIDEO("video"),
    AUDIO_GAME("audio_game", isAudio = true),
    AUDIO_MIC("audio_mic", isAudio = true),
    AUDIO_PARTY("audio_party", isAudio = true),
    ;

    val isVideo: Boolean get() = this == VIDEO

    companion object {
        val AUDIO_TRACKS: List<ReplayTrackKind> = entries.filter { it.isAudio }

        fun fromWire(raw: String?): ReplayTrackKind? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/**
 * Metadata for one encoded video or audio chunk. The buffer never stores the
 * payload bytes itself — only the muxer/encoder references needed to assemble
 * a clean clip at export time.
 *
 * @property ptsUs presentation timestamp in microseconds.
 * @property durationUs chunk duration in microseconds (must be positive).
 * @property sizeBytes encoded payload size used for RAM accounting.
 * @property isKeyFrame true for IDR/keyframe video samples.
 * @property trackKind video or one of the audio mix tracks.
 * @property sequenceNumber monotonic track/mux sequence number.
 */
@Serializable
data class EncodedChunk(
    val ptsUs: Long,
    val durationUs: Long,
    val sizeBytes: Int,
    val isKeyFrame: Boolean,
    val trackKind: ReplayTrackKind,
    val sequenceNumber: Long,
) {
    val endUs: Long get() = ptsUs + durationUs
    val ptsMs: Long get() = ptsUs / 1000L

    /** Only video samples can anchor a clean GOP boundary. */
    val isVideoKeyFrame: Boolean get() = isKeyFrame && trackKind == ReplayTrackKind.VIDEO
}

// ── Highlight markers ──────────────────────────────────────────────────────

/** Event tags that can be bookmarked in the rolling buffer. */
@Serializable
enum class HighlightKind(val wire: String, val label: String, val accentArgb: Long) {
    CLUTCH("clutch", "Clutch", 0xFFF5B942L),
    HEADSHOT("headshot", "Headshot", 0xFFFF3B5CL),
    LAP_RECORD("lap_record", "Lap Record", 0xFF34D399L),
    VOICE_BOOKMARK("voice_bookmark", "Voice Bookmark", 0xFF38BDF8L),
    BOSS_KILL("boss_kill", "Boss Kill", 0xFFA78BFAL),
    CUSTOM("custom", "Custom", 0xFFF8FAFCL),
    ;

    companion object {
        fun fromWire(raw: String?): HighlightKind? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/**
 * A user or game-event bookmark on the media timeline.
 *
 * [id] is assigned by [InstantReplayManager] / [InstantReplayRingBuffer] when
 * blank; [createdAtUs] defaults to the media timestamp.
 */
@Serializable
data class HighlightMarker(
    val timestampUs: Long,
    val label: String,
    val kind: HighlightKind,
    val id: String = "",
    val createdAtUs: Long = timestampUs,
) {
    val timestampMs: Long get() = timestampUs / 1000L

    fun normalized(idFallback: String = id, createdAtFallbackUs: Long = createdAtUs): HighlightMarker = copy(
        timestampUs = timestampUs.coerceAtLeast(0L),
        label = label.trim().take(MAX_LABEL_LENGTH).ifEmpty { kind.label },
        id = id.trim().ifEmpty { idFallback.trim().ifEmpty { "marker" } },
        createdAtUs = if (createdAtUs < 0L) createdAtFallbackUs.coerceAtLeast(0L) else createdAtUs,
    )

    companion object {
        const val MAX_LABEL_LENGTH: Int = 80
    }
}

/**
 * Result of extracting a range from the ring buffer. [startUs] is keyframe
 * aligned whenever an IDR sample exists so decoders never start mid-GOP.
 */
@Serializable
data class CapturedReplayClip(
    val id: String,
    val requestedStartUs: Long,
    val requestedEndUs: Long,
    val startUs: Long,
    val endUs: Long,
    val keyframeAligned: Boolean,
    val leadingKeyframePtsUs: Long? = null,
    val chunks: List<EncodedChunk> = emptyList(),
) {
    val durationUs: Long get() = (endUs - startUs).coerceAtLeast(0L)
    val requestedDurationUs: Long get() = (requestedEndUs - requestedStartUs).coerceAtLeast(0L)
    val chunkCount: Int get() = chunks.size
    val totalBytes: Long get() = chunks.sumOf { it.sizeBytes.toLong() }
    val videoChunkCount: Int get() = chunks.count { it.trackKind.isVideo }
    val audioChunkCount: Int get() = chunks.size - videoChunkCount
    val containsKeyframeAtStart: Boolean
        get() = chunks.any { it.isVideoKeyFrame && it.ptsUs == startUs }

    /** Signed delta from the requested start (negative = keyframe rollback, positive = late keyframe). */
    val alignmentDeltaUs: Long get() = startUs - requestedStartUs
}

// ── GOP-aware circular ring buffer ─────────────────────────────────────────

/**
 * Memory-bounded, GOP-aware circular frame/packet ring buffer.
 *
 * Retention eviction only drops complete GOPs older than the configured
 * window, always keeping the nearest preceding IDR keyframe so
 * [captureLastSeconds] can roll back cleanly. RAM cap eviction drops whole
 * oldest GOPs first, then the oldest chunks if a single GOP exceeds the cap.
 * The hard RAM invariant (`totalBytes <= maxRamBytes`) always holds.
 */
class InstantReplayRingBuffer(
    retention: ReplayRetention = ReplayRetention.SEC_60,
    maxRamBytes: Long = DEFAULT_MAX_RAM_BYTES,
) {
    private val lock = Any()
    private val chunks = ArrayDeque<EncodedChunk>()

    var retention: ReplayRetention = retention
        private set

    var maxRamBytes: Long = maxRamBytes
        private set

    private var totalBytesValue: Long = 0L
    private var latestPtsValue: Long? = null
    private var latestEndValue: Long = 0L

    init {
        require(maxRamBytes in MIN_MAX_RAM_BYTES..MAX_MAX_RAM_BYTES) {
            "maxRamBytes must be in $MIN_MAX_RAM_BYTES..$MAX_MAX_RAM_BYTES (64..256 MB)"
        }
    }

    val size: Int get() = synchronized(lock) { chunks.size }
    val isEmpty: Boolean get() = size == 0
    val totalBytes: Long get() = synchronized(lock) { totalBytesValue }
    val latestPtsUs: Long? get() = synchronized(lock) { latestPtsValue }
    val latestEndUs: Long get() = synchronized(lock) { latestEndValue }
    val earliestPtsUs: Long? get() = synchronized(lock) { chunks.firstOrNull()?.ptsUs }

    /** Span of media currently retained, from earliest buffered chunk to latest end. */
    val bufferedDurationUs: Long
        get() = synchronized(lock) {
            if (chunks.isEmpty()) 0L else (latestEndValue - chunks.first().ptsUs).coerceAtLeast(0L)
        }

    /** Defensive snapshot in timeline order. */
    fun snapshot(): List<EncodedChunk> = synchronized(lock) { chunks.toList() }

    /**
     * Inserts [chunk] in `(ptsUs, sequenceNumber, trackKind)` order, then
     * enforces retention and the hard RAM cap before returning.
     */
    fun append(chunk: EncodedChunk) {
        validateChunk(chunk)
        synchronized(lock) {
            insertSortedLocked(chunk)
            totalBytesValue += chunk.sizeBytes.toLong()
            val currentLatest = latestPtsValue
            latestPtsValue = if (currentLatest == null) chunk.ptsUs else maxOf(currentLatest, chunk.ptsUs)
            latestEndValue = maxOf(latestEndValue, chunk.endUs)
            enforceRetentionLocked()
            enforceRamCapLocked()
        }
    }

    fun appendAll(incoming: Iterable<EncodedChunk>) {
        incoming.forEach { append(it) }
    }

    /** Clears all chunks and resets the internal media clock. */
    fun clear() {
        synchronized(lock) {
            chunks.clear()
            totalBytesValue = 0L
            latestPtsValue = null
            latestEndValue = 0L
        }
    }

    /** Reconfigures the retention window and immediately evicts stale GOPs. */
    fun updateRetention(newRetention: ReplayRetention) {
        synchronized(lock) {
            retention = newRetention
            enforceRetentionLocked()
            enforceRamCapLocked()
        }
    }

    // ── Keyframe queries ───────────────────────────────────────────────────

    /** Nearest video IDR keyframe at or before [timestampUs], if retained. */
    fun keyframeAtOrBefore(timestampUs: Long): EncodedChunk? = synchronized(lock) {
        keyframeAtOrBeforeLocked(timestampUs)
    }

    /** Earliest video IDR keyframe at or after [timestampUs], if retained. */
    fun keyframeAtOrAfter(timestampUs: Long): EncodedChunk? = synchronized(lock) {
        keyframeAtOrAfterLocked(timestampUs)
    }

    /** Chunks whose presentation timestamp lies in `[startUs, endUs)`. */
    fun chunksInRange(startUs: Long, endUs: Long): List<EncodedChunk> = synchronized(lock) {
        if (endUs <= startUs) return@synchronized emptyList()
        val result = ArrayList<EncodedChunk>()
        for (chunk in chunks) {
            if (chunk.ptsUs < startUs) continue
            if (chunk.ptsUs >= endUs) break
            result += chunk
        }
        result
    }

    // ── Extraction ─────────────────────────────────────────────────────────

    /**
     * Captures the last [seconds] seconds ending at [endUs] (defaults to the
     * latest buffered media end). The returned clip always rolls its start
     * back to the nearest preceding IDR keyframe so it decodes cleanly; if no
     * preceding keyframe is retained, the earliest following keyframe is used.
     * Returns null when the buffer holds no chunks in range.
     */
    fun captureLastSeconds(seconds: Int, endUs: Long? = null, id: String? = null): CapturedReplayClip? {
        require(seconds > 0) { "seconds must be positive" }
        synchronized(lock) {
            if (chunks.isEmpty()) return null
            val requestedEnd = (endUs ?: latestEndValue).coerceAtMost(latestEndValue)
            val requestedStart = requestedEnd - seconds * 1_000_000L
            if (requestedEnd <= requestedStart) return null
            return captureRangeLocked(requestedStart, requestedEnd, id)
        }
    }

    /**
     * Captures an explicit absolute range `[startUs, endUs)`. The clip start
     * snaps back to the nearest preceding IDR keyframe (or the earliest
     * following keyframe when none precedes the range). Returns null if no
     * chunks overlap the range.
     */
    fun captureRange(startUs: Long, endUs: Long, id: String? = null): CapturedReplayClip? {
        require(startUs >= 0L) { "startUs must not be negative" }
        require(endUs > startUs) { "endUs must be greater than startUs" }
        synchronized(lock) {
            if (chunks.isEmpty()) return null
            return captureRangeLocked(startUs, endUs, id)
        }
    }

    /**
     * Captures `[timestampUs - preSeconds, timestampUs + postSeconds]` snapped
     * to a clean GOP boundary. The end is clamped to the latest buffered time.
     */
    fun captureAround(
        timestampUs: Long,
        preSeconds: Int = 10,
        postSeconds: Int = 5,
        id: String? = null,
    ): CapturedReplayClip? {
        require(timestampUs >= 0L) { "timestampUs must not be negative" }
        require(preSeconds >= 0 && postSeconds >= 0) { "preSeconds and postSeconds must not be negative" }
        require(preSeconds + postSeconds > 0) { "preSeconds + postSeconds must be positive" }
        val startUs = (timestampUs - preSeconds * 1_000_000L).coerceAtLeast(0L)
        val endUs = timestampUs + postSeconds * 1_000_000L
        if (endUs <= startUs) return null
        return captureRange(startUs, endUs, id)
    }

    // ── Internals ──────────────────────────────────────────────────────────

    private fun keyframeAtOrBeforeLocked(timestampUs: Long): EncodedChunk? {
        var result: EncodedChunk? = null
        for (chunk in chunks) {
            if (chunk.ptsUs > timestampUs) break
            if (chunk.isVideoKeyFrame) result = chunk
        }
        return result
    }

    private fun keyframeAtOrAfterLocked(timestampUs: Long): EncodedChunk? {
        for (chunk in chunks) {
            if (chunk.ptsUs < timestampUs) continue
            if (chunk.isVideoKeyFrame) return chunk
        }
        return null
    }

    private fun captureRangeLocked(requestedStartUs: Long, requestedEndUs: Long, id: String?): CapturedReplayClip? {
        if (chunks.isEmpty()) return null
        val requestedEnd = requestedEndUs.coerceAtMost(latestEndValue)
        if (requestedEnd <= 0L || requestedStartUs >= requestedEnd) return null

        val preceding = keyframeAtOrBeforeLocked(requestedStartUs)
        var aligned = true
        var startUs: Long
        var leading: EncodedChunk? = null
        if (preceding != null) {
            startUs = preceding.ptsUs
            leading = preceding
        } else {
            val following = keyframeAtOrAfterLocked(requestedStartUs)
            if (following != null && following.ptsUs < requestedEnd) {
                startUs = following.ptsUs
                leading = following
            } else {
                startUs = maxOf(requestedStartUs, chunks.first().ptsUs)
                aligned = false
            }
        }
        startUs = startUs.coerceAtLeast(0L)
        if (startUs >= requestedEnd) return null

        val selected = ArrayList<EncodedChunk>()
        for (chunk in chunks) {
            if (chunk.ptsUs < startUs) continue
            if (chunk.ptsUs >= requestedEnd) break
            selected += chunk
        }
        if (selected.isEmpty()) return null

        val clipId = id?.trim()?.takeIf { it.isNotEmpty() } ?: "clip-$startUs-$requestedEnd"
        return CapturedReplayClip(
            id = clipId,
            requestedStartUs = requestedStartUs,
            requestedEndUs = requestedEndUs,
            startUs = startUs,
            endUs = requestedEnd,
            keyframeAligned = aligned,
            leadingKeyframePtsUs = leading?.ptsUs,
            chunks = selected,
        )
    }

    private fun insertSortedLocked(chunk: EncodedChunk) {
        if (chunks.isEmpty() || compareChunks(chunks.last(), chunk) <= 0) {
            chunks.addLast(chunk)
            return
        }
        var index = chunks.size
        while (index > 0 && compareChunks(chunks[index - 1], chunk) > 0) index--
        chunks.add(index, chunk)
    }

    private fun compareChunks(a: EncodedChunk, b: EncodedChunk): Int {
        val byPts = a.ptsUs.compareTo(b.ptsUs)
        if (byPts != 0) return byPts
        val bySeq = a.sequenceNumber.compareTo(b.sequenceNumber)
        if (bySeq != 0) return bySeq
        return a.trackKind.ordinal.compareTo(b.trackKind.ordinal)
    }

    private fun enforceRetentionLocked() {
        if (chunks.isEmpty()) return
        val cutoffUs = latestEndValue - retention.windowUs
        if (cutoffUs <= 0L) return

        // Keep the nearest preceding keyframe so the window still rolls back cleanly.
        var anchorIndex = -1
        for (index in chunks.indices) {
            val chunk = chunks[index]
            if (chunk.ptsUs > cutoffUs) break
            if (chunk.isVideoKeyFrame) anchorIndex = index
        }
        if (anchorIndex > 0) {
            dropFrontLocked(anchorIndex)
            return
        }
        if (anchorIndex == 0) return

        val hasAnyKeyframe = chunks.any { it.isVideoKeyFrame }
        if (hasAnyKeyframe) return // only keyframes newer than the cutoff; keep this one GOP intact

        // Audio-only (or keyframe-less) stream: evict strictly by chunk end time.
        var drop = 0
        while (drop < chunks.size && chunks[drop].endUs <= cutoffUs) drop++
        if (drop > 0) dropFrontLocked(drop)
    }

    private fun enforceRamCapLocked() {
        while (totalBytesValue > maxRamBytes && chunks.isNotEmpty()) {
            dropFrontLocked(gopDropCountLocked())
        }
    }

    private fun gopDropCountLocked(): Int {
        val keyframeIndices = ArrayList<Int>()
        for (index in chunks.indices) {
            if (chunks[index].isVideoKeyFrame) keyframeIndices += index
        }
        if (keyframeIndices.isEmpty()) return 1
        val first = keyframeIndices[0]
        val second = keyframeIndices.getOrNull(1)
        return when {
            second != null -> second // prefix + first complete GOP, landing on next keyframe
            first > 0 -> first // drop orphaned prefix before the lone keyframe
            else -> 1 // single GOP larger than the cap: shed oldest chunk to honor hard cap
        }
    }

    private fun dropFrontLocked(count: Int) {
        var remaining = count.coerceAtMost(chunks.size)
        while (remaining > 0) {
            val removed = chunks.removeFirst()
            totalBytesValue -= removed.sizeBytes.toLong()
            remaining--
        }
        if (totalBytesValue < 0L) totalBytesValue = 0L
    }

    private fun validateChunk(chunk: EncodedChunk) {
        require(chunk.ptsUs >= 0L) { "ptsUs must not be negative" }
        require(chunk.durationUs > 0L) { "durationUs must be positive" }
        require(chunk.sizeBytes >= 0) { "sizeBytes must not be negative" }
        require(chunk.sequenceNumber >= 0L) { "sequenceNumber must not be negative" }
    }

    companion object {
        const val BYTES_PER_MB: Long = 1024L * 1024L
        const val MIN_MAX_RAM_BYTES: Long = 64L * BYTES_PER_MB
        const val DEFAULT_MAX_RAM_BYTES: Long = 128L * BYTES_PER_MB
        const val MAX_MAX_RAM_BYTES: Long = 256L * BYTES_PER_MB

        fun megabytes(value: Int): Long = value.toLong() * BYTES_PER_MB
    }
}

// ── Non-destructive clip trimmer ───────────────────────────────────────────

/** A slow-motion region inside a trimmed clip. Speed is clamped to 0.25x..1.0x. */
@Serializable
data class SlowMoSegment(
    val startUs: Long,
    val endUs: Long,
    val speed: Float = DEFAULT_SPEED,
) {
    val durationUs: Long get() = (endUs - startUs).coerceAtLeast(0L)

    companion object {
        const val MIN_SPEED: Float = 0.25f
        const val MAX_SPEED: Float = 1.0f
        const val DEFAULT_SPEED: Float = 0.5f

        fun clampSpeed(speed: Float): Float =
            if (speed.isFinite()) speed.coerceIn(MIN_SPEED, MAX_SPEED) else DEFAULT_SPEED
    }
}

/** A chapter marker stored on the source timeline; [timestampUs] is output-relative once exported. */
@Serializable
data class ReplayChapter(
    val title: String,
    val timestampUs: Long,
) {
    val timestampMs: Long get() = timestampUs / 1000L

    companion object {
        const val MAX_TITLE_LENGTH: Int = 80
    }
}

/**
 * Non-destructive edit draft over a captured replay clip.
 *
 * Trimming never mutates the source chunks; slow-mo, audio mix, chapters and
 * estimated output size are all derived from the immutable timeline metadata.
 * [trimStartUs] / [trimEndUs] are absolute media timestamps in microseconds.
 */
@Serializable
data class ReplayClipDraft(
    val id: String,
    val sourceStartUs: Long,
    val sourceEndUs: Long,
    val trimStartUs: Long,
    val trimEndUs: Long,
    val keyframeSnapped: Boolean = false,
    val gameAudioWeight: Float = DEFAULT_AUDIO_WEIGHT,
    val micAudioWeight: Float = DEFAULT_AUDIO_WEIGHT,
    val partyAudioWeight: Float = DEFAULT_AUDIO_WEIGHT,
    val slowMotionSegments: List<SlowMoSegment> = emptyList(),
    val chapters: List<ReplayChapter> = emptyList(),
    val sourceClipId: String? = null,
    val sourceChunks: List<EncodedChunk> = emptyList(),
    val markers: List<HighlightMarker> = emptyList(),
) {
    val durationUs: Long get() = (trimEndUs - trimStartUs).coerceAtLeast(0L)
    val trimmedDurationUs: Long get() = durationUs

    /** True when the trim start sits exactly on a video IDR keyframe. */
    val isStartKeyframeAligned: Boolean
        get() = hasKeyframeAt(trimStartUs) || (sourceChunks.isEmpty() && keyframeSnapped)

    /**
     * Sets a new trim range. Values are clamped into the source bounds; the
     * resulting end must still be greater than the start.
     */
    fun withTrim(startUs: Long, endUs: Long): ReplayClipDraft {
        val (srcStart, srcEnd) = sourceBounds()
        val start = startUs.coerceIn(srcStart, srcEnd)
        val end = endUs.coerceIn(srcStart, srcEnd)
        require(end > start) { "trimEndUs must be greater than trimStartUs" }
        return copy(
            sourceStartUs = srcStart,
            sourceEndUs = srcEnd,
            trimStartUs = start,
            trimEndUs = end,
            keyframeSnapped = hasKeyframeAt(start),
            gameAudioWeight = clampWeight(gameAudioWeight, DEFAULT_AUDIO_WEIGHT),
            micAudioWeight = clampWeight(micAudioWeight, DEFAULT_AUDIO_WEIGHT),
            partyAudioWeight = clampWeight(partyAudioWeight, DEFAULT_AUDIO_WEIGHT),
            slowMotionSegments = normalizeSlowMotion(slowMotionSegments, start, end),
            chapters = normalizeChapters(chapters, start, end),
        )
    }

    /**
     * Snaps [trimStartUs] back to the nearest preceding video keyframe inside
     * the source bounds. Leaves the trim untouched (and flags unsnapped) when
     * no keyframe is available.
     */
    fun snapStartToKeyframe(): ReplayClipDraft {
        val (srcStart, _) = sourceBounds()
        val keyframe = sourceChunks
            .filter { it.isVideoKeyFrame && it.ptsUs >= srcStart && it.ptsUs <= trimStartUs }
            .maxByOrNull { it.ptsUs }
        if (keyframe == null || keyframe.ptsUs >= trimEndUs) {
            return copy(keyframeSnapped = hasKeyframeAt(trimStartUs))
        }
        val newStart = keyframe.ptsUs
        return copy(
            trimStartUs = newStart,
            keyframeSnapped = true,
            slowMotionSegments = normalizeSlowMotion(slowMotionSegments, newStart, trimEndUs),
            chapters = normalizeChapters(chapters, newStart, trimEndUs),
        )
    }

    /** Sets game / mic / party audio mix weights, each clamped to 0..2 (NaN -> 1). */
    fun withAudioMix(game: Float, mic: Float, party: Float): ReplayClipDraft = copy(
        gameAudioWeight = clampWeight(game, DEFAULT_AUDIO_WEIGHT),
        micAudioWeight = clampWeight(mic, DEFAULT_AUDIO_WEIGHT),
        partyAudioWeight = clampWeight(party, DEFAULT_AUDIO_WEIGHT),
    )

    /**
     * Adds a slow-motion segment inside the current trim range. Speed clamps to
     * 0.25x..1.0x; any overlapping existing segment is replaced.
     */
    fun withSlowMotion(startUs: Long, endUs: Long, speed: Float = SlowMoSegment.DEFAULT_SPEED): ReplayClipDraft {
        require(endUs > startUs) { "slow-motion endUs must be greater than startUs" }
        val clampedStart = startUs.coerceIn(trimStartUs, trimEndUs)
        val clampedEnd = endUs.coerceIn(trimStartUs, trimEndUs)
        require(clampedEnd > clampedStart) { "slow-motion segment must overlap the trimmed clip" }
        val segment = SlowMoSegment(clampedStart, clampedEnd, SlowMoSegment.clampSpeed(speed))
        val remaining = slowMotionSegments.filterNot { overlaps(it, segment) }
        return copy(
            slowMotionSegments = normalizeSlowMotion(remaining + segment, trimStartUs, trimEndUs),
        )
    }

    fun clearSlowMotion(): ReplayClipDraft = copy(slowMotionSegments = emptyList())

    /** Adds or replaces a chapter at [timestampUs] (clamped into the trim range). */
    fun withChapter(title: String, timestampUs: Long): ReplayClipDraft {
        val timestamp = timestampUs.coerceIn(trimStartUs, trimEndUs)
        val cleanTitle = title.trim().take(ReplayChapter.MAX_TITLE_LENGTH).ifEmpty { "Chapter ${chapters.size + 1}" }
        val remaining = chapters.filter { it.timestampUs != timestamp && it.timestampUs in trimStartUs..trimEndUs }
        return copy(chapters = (remaining + ReplayChapter(cleanTitle, timestamp)).sortedBy { it.timestampUs })
    }

    fun clearChapters(): ReplayClipDraft = copy(chapters = emptyList())

    /** Output duration after slow-motion stretching (microseconds). */
    fun estimatedOutputDurationUs(): Long {
        val segments = normalizeSlowMotion(slowMotionSegments, trimStartUs, trimEndUs)
        var outputUs = durationUs.toDouble()
        for (segment in segments) {
            outputUs += segment.durationUs.toDouble() * (1.0 / segment.speed.toDouble() - 1.0)
        }
        return outputUs.roundToLong().coerceAtLeast(durationUs)
    }

    /** Estimated encoded bytes after trim, slow-motion and audio-mix adjustments. */
    fun estimatedOutputBytes(): Long {
        if (sourceChunks.isEmpty() || trimEndUs <= trimStartUs) return 0L
        val segments = normalizeSlowMotion(slowMotionSegments, trimStartUs, trimEndUs)
        var total = 0.0
        for (chunk in sourceChunks) {
            val chunkEnd = chunk.endUs
            val overlapStart = maxOf(chunk.ptsUs, trimStartUs)
            val overlapEnd = minOf(chunkEnd, trimEndUs)
            if (overlapEnd <= overlapStart) continue
            val fraction = (overlapEnd - overlapStart).toDouble() / chunk.durationUs.toDouble()
            val slowFactor = slowMotionFactor(overlapStart, overlapEnd, segments)
            val weight = when (chunk.trackKind) {
                ReplayTrackKind.VIDEO -> 1.0
                ReplayTrackKind.AUDIO_GAME -> gameAudioWeight.toDouble()
                ReplayTrackKind.AUDIO_MIC -> micAudioWeight.toDouble()
                ReplayTrackKind.AUDIO_PARTY -> partyAudioWeight.toDouble()
            }
            total += chunk.sizeBytes.toDouble() * fraction * slowFactor * weight
        }
        return total.roundToLong().coerceAtLeast(0L)
    }

    /** Chapters rebased to the trimmed, slow-motion adjusted output timeline. */
    fun exportedChapters(): List<ReplayChapter> {
        val segments = normalizeSlowMotion(slowMotionSegments, trimStartUs, trimEndUs)
        return normalizeChapters(chapters, trimStartUs, trimEndUs)
            .map { chapter -> ReplayChapter(chapter.title, outputOffsetUs(chapter.timestampUs, segments)) }
            .sortedBy { it.timestampUs }
    }

    /** Serializes the rebased chapters as a JSON manifest. */
    fun exportChaptersJson(prettyPrint: Boolean = false): String =
        (if (prettyPrint) REPLAY_PRETTY_JSON else REPLAY_JSON).encodeToString(exportedChapters())

    /** Lenient repair used by manifest import: guarantees a valid trim and weights. */
    fun normalized(): ReplayClipDraft {
        val srcStart = sourceStartUs.coerceAtLeast(0L)
        val srcEnd = maxOf(sourceEndUs, srcStart + 1L)
        var start = trimStartUs.coerceIn(srcStart, srcEnd)
        var end = trimEndUs.coerceIn(srcStart, srcEnd)
        if (end <= start) {
            if (start >= srcEnd) {
                start = srcEnd - 1L
                end = srcEnd
            } else {
                end = start + 1L
            }
        }
        val cleanMarkers = markers.mapIndexed { index, marker ->
            marker.normalized(idFallback = marker.id.trim().ifEmpty { "marker-${index + 1}" })
        }
        return copy(
            id = id.trim().ifEmpty { "clip" },
            sourceStartUs = srcStart,
            sourceEndUs = srcEnd,
            trimStartUs = start,
            trimEndUs = end,
            keyframeSnapped = hasKeyframeAt(start) || (sourceChunks.isEmpty() && keyframeSnapped),
            gameAudioWeight = clampWeight(gameAudioWeight, DEFAULT_AUDIO_WEIGHT),
            micAudioWeight = clampWeight(micAudioWeight, DEFAULT_AUDIO_WEIGHT),
            partyAudioWeight = clampWeight(partyAudioWeight, DEFAULT_AUDIO_WEIGHT),
            slowMotionSegments = normalizeSlowMotion(slowMotionSegments, start, end),
            chapters = normalizeChapters(chapters, start, end),
            markers = cleanMarkers,
        )
    }

    private fun sourceBounds(): Pair<Long, Long> {
        val start = sourceStartUs.coerceAtLeast(0L)
        val end = maxOf(sourceEndUs, start + 1L)
        return start to end
    }

    private fun hasKeyframeAt(timestampUs: Long): Boolean =
        sourceChunks.any { it.isVideoKeyFrame && it.ptsUs == timestampUs }

    private fun overlaps(a: SlowMoSegment, b: SlowMoSegment): Boolean =
        a.startUs < b.endUs && b.startUs < a.endUs

    private fun slowMotionFactor(startUs: Long, endUs: Long, segments: List<SlowMoSegment>): Double {
        if (endUs <= startUs) return 0.0
        var cursor = startUs
        var equivalent = 0.0
        for (segment in segments) {
            val segStart = maxOf(segment.startUs, startUs)
            val segEnd = minOf(segment.endUs, endUs)
            if (segEnd <= segStart || segEnd <= cursor) continue
            val clippedStart = maxOf(segStart, cursor)
            if (clippedStart > cursor) equivalent += (clippedStart - cursor).toDouble()
            equivalent += (segEnd - clippedStart).toDouble() / segment.speed.toDouble()
            cursor = segEnd
        }
        if (cursor < endUs) equivalent += (endUs - cursor).toDouble()
        return equivalent / (endUs - startUs).toDouble()
    }

    private fun outputOffsetUs(sourceTimestampUs: Long, segments: List<SlowMoSegment>): Long {
        val target = sourceTimestampUs.coerceIn(trimStartUs, trimEndUs)
        var offset = (target - trimStartUs).toDouble()
        for (segment in segments) {
            val segStart = maxOf(segment.startUs, trimStartUs)
            val segEnd = minOf(segment.endUs, trimEndUs)
            if (segEnd <= segStart) continue
            val realInSegment = (minOf(target, segEnd) - segStart).coerceAtLeast(0L)
            if (realInSegment > 0L) {
                offset += realInSegment.toDouble() * (1.0 / segment.speed.toDouble() - 1.0)
            }
        }
        return offset.roundToLong().coerceAtLeast(0L)
    }

    companion object {
        const val DEFAULT_AUDIO_WEIGHT: Float = 1.0f
        const val MIN_AUDIO_WEIGHT: Float = 0f
        const val MAX_AUDIO_WEIGHT: Float = 2f

        fun clampWeight(value: Float, fallback: Float = DEFAULT_AUDIO_WEIGHT): Float =
            if (value.isFinite()) value.coerceIn(MIN_AUDIO_WEIGHT, MAX_AUDIO_WEIGHT) else fallback

        fun fromCapture(
            capture: CapturedReplayClip,
            id: String = capture.id,
            markers: List<HighlightMarker> = emptyList(),
        ): ReplayClipDraft = ReplayClipDraft(
            id = id,
            sourceStartUs = capture.startUs,
            sourceEndUs = capture.endUs,
            trimStartUs = capture.startUs,
            trimEndUs = capture.endUs,
            keyframeSnapped = capture.keyframeAligned,
            sourceClipId = capture.id,
            sourceChunks = capture.chunks,
            markers = markers,
        )

        private fun normalizeSlowMotion(
            segments: List<SlowMoSegment>,
            startUs: Long,
            endUs: Long,
        ): List<SlowMoSegment> {
            if (endUs <= startUs) return emptyList()
            val sorted = segments.mapNotNull { segment ->
                val start = segment.startUs.coerceIn(startUs, endUs)
                val end = segment.endUs.coerceIn(startUs, endUs)
                if (end <= start) {
                    null
                } else {
                    SlowMoSegment(start, end, SlowMoSegment.clampSpeed(segment.speed))
                }
            }.sortedBy { it.startUs }
            val result = ArrayList<SlowMoSegment>(sorted.size)
            for (segment in sorted) {
                if (result.isEmpty()) {
                    result += segment
                    continue
                }
                val previous = result.last()
                when {
                    segment.startUs >= previous.endUs -> result += segment
                    segment.endUs > previous.endUs ->
                        result += SlowMoSegment(previous.endUs, segment.endUs, segment.speed)
                }
            }
            return result
        }

        private fun normalizeChapters(
            chapters: List<ReplayChapter>,
            startUs: Long,
            endUs: Long,
        ): List<ReplayChapter> {
            val dedup = LinkedHashMap<Long, ReplayChapter>()
            for (chapter in chapters) {
                if (chapter.timestampUs < startUs || chapter.timestampUs > endUs) continue
                val title = chapter.title.trim().take(ReplayChapter.MAX_TITLE_LENGTH).ifEmpty { "Chapter" }
                dedup[chapter.timestampUs] = ReplayChapter(title, chapter.timestampUs)
            }
            return dedup.values.sortedBy { it.timestampUs }
        }
    }
}

// ── Clip library records and manifest ──────────────────────────────────────

/** A saved clip in the replay library with its editable non-destructive draft. */
@Serializable
data class ReplayClipRecord(
    val id: String,
    val title: String,
    val createdAtMs: Long,
    val draft: ReplayClipDraft,
    val markerId: String? = null,
    val markerKind: HighlightKind? = null,
    val requestedDurationUs: Long? = null,
) {
    val keyframeAligned: Boolean get() = draft.isStartKeyframeAligned
    val trimStartUs: Long get() = draft.trimStartUs
    val trimEndUs: Long get() = draft.trimEndUs
    val durationUs: Long get() = draft.durationUs
    val chunkCount: Int get() = draft.sourceChunks.size
    val chapters: List<ReplayChapter> get() = draft.exportedChapters()
    val estimatedOutputBytes: Long get() = draft.estimatedOutputBytes()
    val estimatedOutputDurationUs: Long get() = draft.estimatedOutputDurationUs()
    val markerLabel: String?
        get() = draft.markers.firstOrNull { it.id == markerId }?.label ?: markerKind?.label

    fun normalized(): ReplayClipRecord = copy(
        id = id.trim().ifEmpty { "clip" },
        title = title.trim().take(MAX_TITLE_LENGTH).ifEmpty { "Highlight" },
        createdAtMs = createdAtMs.coerceAtLeast(0L),
        draft = draft.normalized(),
    )

    companion object {
        const val MAX_TITLE_LENGTH: Int = 80
    }
}

/** JSON manifest covering saved clips, markers and buffer configuration. */
@Serializable
data class InstantReplayManifest(
    val version: Int = CURRENT_VERSION,
    val exportedAtMillis: Long = 0L,
    val retentionSeconds: Int = ReplayRetention.SEC_60.seconds,
    val maxRamBytes: Long = InstantReplayRingBuffer.DEFAULT_MAX_RAM_BYTES,
    val clips: List<ReplayClipRecord> = emptyList(),
    val markers: List<HighlightMarker> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION: Int = 1
    }
}

// ── Manager state ──────────────────────────────────────────────────────────

enum class InstantReplayPhase {
    ARMED,
    BUFFERING,
    SAVING,
    PAUSED_PRIVACY,
}

enum class PrivacyPauseReason(val wire: String, val label: String) {
    DRM_PROTECTED("drm_protected", "DRM-protected content"),
    PRIVATE_TAB("private_tab", "Private browsing tab"),
    DRM_AND_PRIVATE_TAB("drm_and_private_tab", "DRM content in private tab"),
    USER_REQUESTED("user_requested", "Paused manually"),
    ;

    companion object {
        fun fromWire(raw: String?): PrivacyPauseReason? =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase() }
    }
}

data class InstantReplayState(
    val phase: InstantReplayPhase = InstantReplayPhase.ARMED,
    val retention: ReplayRetention = ReplayRetention.SEC_60,
    val maxRamBytes: Long = InstantReplayRingBuffer.DEFAULT_MAX_RAM_BYTES,
    val bufferedChunks: Int = 0,
    val bufferedBytes: Long = 0L,
    val bufferedDurationUs: Long = 0L,
    val latestPtsUs: Long? = null,
    val markers: List<HighlightMarker> = emptyList(),
    val clips: List<ReplayClipRecord> = emptyList(),
    val drmProtected: Boolean = false,
    val privateTabActive: Boolean = false,
    val manualPrivacyPause: Boolean = false,
    val privacyReason: PrivacyPauseReason? = null,
    val privacySourceLabel: String? = null,
    val pendingSaveClipId: String? = null,
    val lastSavedClipId: String? = null,
    val totalChunksIngested: Long = 0L,
) {
    val isArmed: Boolean get() = phase == InstantReplayPhase.ARMED
    val isBuffering: Boolean get() = phase == InstantReplayPhase.BUFFERING
    val isSaving: Boolean get() = phase == InstantReplayPhase.SAVING
    val isPausedForPrivacy: Boolean get() = phase == InstantReplayPhase.PAUSED_PRIVACY
    val canCapture: Boolean
        get() = !isPausedForPrivacy && !isSaving && bufferedChunks > 0

    val bufferFillFraction: Float
        get() = if (maxRamBytes <= 0L) {
            0f
        } else {
            (bufferedBytes.toDouble() / maxRamBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }

    val statusLabel: String
        get() = when (phase) {
            InstantReplayPhase.ARMED -> "Armed · ${retention.label}"
            InstantReplayPhase.BUFFERING -> "Buffering · ${retention.label}"
            InstantReplayPhase.SAVING -> "Saving clip…"
            InstantReplayPhase.PAUSED_PRIVACY -> "Paused · ${privacyReason?.label ?: "Privacy"}"
        }

    val totalLibraryBytes: Long get() = clips.sumOf { it.estimatedOutputBytes }
}

// ── Manager ────────────────────────────────────────────────────────────────

/**
 * Instant Replay coordinator. Owns the circular ring buffer, marker bookmarks,
 * non-destructive clip library and privacy pause state machine exposed through
 * [state].
 *
 * Privacy: DRM-protected content or a private browsing tab immediately pauses
 * capture, clears the rolling buffer and discards active markers. Already-saved
 * clips in the library stay intact.
 */
class InstantReplayManager(
    retention: ReplayRetention = ReplayRetention.SEC_60,
    maxRamBytes: Long = InstantReplayRingBuffer.DEFAULT_MAX_RAM_BYTES,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onClipSaved: (ReplayClipRecord) -> Unit = {},
    private val onStateChange: (InstantReplayState) -> Unit = {},
) {
    private val lock = Any()
    private val ring = InstantReplayRingBuffer(retention, maxRamBytes)

    val ringBuffer: InstantReplayRingBuffer get() = ring

    private val markers = ArrayList<HighlightMarker>()
    private val clips = ArrayList<ReplayClipRecord>()
    private var clipCounter = 0L
    private var markerCounter = 0L
    private var totalChunksIngested = 0L
    private var lastSavedClipId: String? = null
    private var drmProtected = false
    private var privateTabActive = false
    private var manualPrivacyPause = false
    private var privacySourceLabel: String? = null
    private var pendingSaveClipId: String? = null

    private val _state = MutableStateFlow(buildState(InstantReplayPhase.ARMED))
    val state: StateFlow<InstantReplayState> = _state

    val current: InstantReplayState get() = _state.value

    // ── Buffering ──────────────────────────────────────────────────────────

    /**
     * Appends one encoded chunk. Returns false without touching the buffer
     * while paused for privacy (DRM / private tab / manual pause).
     */
    fun appendChunk(chunk: EncodedChunk): Boolean = synchronized(lock) {
        if (privacyPaused()) return false
        ring.append(chunk)
        totalChunksIngested++
        emit(activeCapturePhase())
        true
    }

    /** Bulk append; returns the number of accepted chunks. */
    fun appendChunks(incoming: Iterable<EncodedChunk>): Int = synchronized(lock) {
        if (privacyPaused()) return 0
        var accepted = 0
        try {
            for (chunk in incoming) {
                ring.append(chunk)
                totalChunksIngested++
                accepted++
            }
        } finally {
            if (accepted > 0) emit(activeCapturePhase())
        }
        accepted
    }

    /** Drops buffered chunks and unsaved markers; saved clips remain. */
    fun clearBuffer() = synchronized(lock) {
        ring.clear()
        markers.clear()
        pendingSaveClipId = null
        emit(idlePhase())
    }

    /** Reconfigures the rolling retention window and immediately evicts stale GOPs. */
    fun setRetention(newRetention: ReplayRetention): InstantReplayState = synchronized(lock) {
        ring.updateRetention(newRetention)
        emit(activeCapturePhase())
    }

    // ── Highlight markers ──────────────────────────────────────────────────

    /**
     * Adds a bookmark at [timestampUs] and returns it (null while paused).
     * A blank label falls back to the [kind]'s display label.
     */
    fun addHighlightMarker(timestampUs: Long, label: String, kind: HighlightKind): HighlightMarker? {
        require(timestampUs >= 0L) { "timestampUs must not be negative" }
        synchronized(lock) {
            if (privacyPaused()) return null
            val id = nextMarkerIdLocked()
            val marker = HighlightMarker(
                timestampUs = timestampUs,
                label = label,
                kind = kind,
                id = id,
                createdAtUs = timestampUs,
            ).normalized(idFallback = id)
            markers += marker
            markers.sortBy { it.timestampUs }
            emit(activeCapturePhase())
            return marker
        }
    }

    fun removeHighlightMarker(markerId: String): Boolean = synchronized(lock) {
        val removed = markers.removeAll { it.id == markerId }
        if (removed) emit(activeCapturePhase())
        removed
    }

    /**
     * Auto-clips around a saved marker with [preSeconds] of lead-in (rolled
     * back to a clean keyframe) and [postSeconds] of tail. Returns null when
     * paused, the marker is unknown, or no buffered media overlaps.
     */
    fun clipAroundMarker(
        markerId: String,
        preSeconds: Int = 10,
        postSeconds: Int = 5,
        title: String? = null,
    ): ReplayClipRecord? {
        require(preSeconds >= 0 && postSeconds >= 0) { "preSeconds and postSeconds must not be negative" }
        require(preSeconds + postSeconds > 0) { "preSeconds + postSeconds must be positive" }
        synchronized(lock) {
            if (privacyPaused() || pendingSaveClipId != null) return null
            val marker = markers.firstOrNull { it.id == markerId } ?: return null
            if (ring.isEmpty) return null
            val cleanTitle = title?.trim()?.take(ReplayClipRecord.MAX_TITLE_LENGTH)?.ifEmpty { null }
                ?: "${marker.kind.label} · ${marker.label}"
            return runSaveLocked { pendingId ->
                val capture = ring.captureAround(marker.timestampUs, preSeconds, postSeconds, id = pendingId)
                    ?: return@runSaveLocked null
                persistCaptureLocked(capture, pendingId, cleanTitle, marker)
            }
        }
    }

    // ── Clip extraction + saving ───────────────────────────────────────────

    /**
     * Extracts the last [seconds] seconds as a keyframe-aligned clip, saves it
     * to the library and returns its record. Returns null when paused, already
     * saving, or the buffer has no media in range.
     */
    fun captureLastSeconds(seconds: Int, title: String? = null): ReplayClipRecord? {
        require(seconds > 0) { "seconds must be positive" }
        synchronized(lock) {
            if (privacyPaused() || pendingSaveClipId != null) return null
            if (ring.isEmpty) return null
            return runSaveLocked { pendingId ->
                val capture = ring.captureLastSeconds(seconds, id = pendingId) ?: return@runSaveLocked null
                val cleanTitle = title?.trim()?.take(ReplayClipRecord.MAX_TITLE_LENGTH)?.ifEmpty { null }
                    ?: "Replay · ${seconds}s"
                persistCaptureLocked(capture, pendingId, cleanTitle, null)
            }
        }
    }

    /** Saves a trimmed / mixed / slow-mo draft into the clip library. */
    fun saveDraft(
        draft: ReplayClipDraft,
        title: String = "Highlight",
        markerId: String? = null,
        markerKind: HighlightKind? = null,
    ): ReplayClipRecord? = synchronized(lock) {
        if (privacyPaused() || pendingSaveClipId != null) return null
        return runSaveLocked { pendingId ->
            val resolvedMarker = markerId?.let { id -> markers.firstOrNull { it.id == id } }
            val cleanDraft = draft.copy(id = pendingId).normalized()
            ReplayClipRecord(
                id = pendingId,
                title = title,
                createdAtMs = clock(),
                draft = cleanDraft,
                markerId = resolvedMarker?.id ?: markerId,
                markerKind = resolvedMarker?.kind ?: markerKind,
            ).normalized()
        }
    }

    /**
     * Begins an explicit save transition so UIs can show SAVING while an
     * exporter works. Returns false when paused or a save is already active.
     */
    fun beginSave(clipId: String? = null): Boolean = synchronized(lock) {
        if (privacyPaused() || pendingSaveClipId != null) return false
        pendingSaveClipId = clipId?.trim()?.takeIf { it.isNotEmpty() } ?: nextClipIdLocked()
        emit(InstantReplayPhase.SAVING)
        true
    }

    /** Finishes (or cancels) the explicit save transition. */
    fun finishSave(): InstantReplayState = synchronized(lock) {
        if (pendingSaveClipId == null) return _state.value
        pendingSaveClipId = null
        emit(idlePhase())
    }

    fun cancelSave(): InstantReplayState = finishSave()

    // ── Clip library ───────────────────────────────────────────────────────

    fun getClip(clipId: String): ReplayClipRecord? = synchronized(lock) {
        clips.firstOrNull { it.id == clipId }
    }

    fun clipLibrary(): List<ReplayClipRecord> = current.clips

    /** Non-destructively replaces a library clip's draft and/or title. */
    fun updateClip(clipId: String, draft: ReplayClipDraft, title: String? = null): ReplayClipRecord? =
        synchronized(lock) {
            val index = clips.indexOfFirst { it.id == clipId }
            if (index < 0) return null
            val existing = clips[index]
            val updated = existing.copy(
                title = title?.trim()?.take(ReplayClipRecord.MAX_TITLE_LENGTH)?.ifEmpty { null } ?: existing.title,
                draft = draft.copy(id = clipId).normalized(),
            ).normalized()
            clips[index] = updated
            emit(idlePhase())
            updated
        }

    fun deleteClip(clipId: String): Boolean = synchronized(lock) {
        val removed = clips.removeAll { it.id == clipId }
        if (removed) {
            if (lastSavedClipId == clipId) lastSavedClipId = clips.lastOrNull()?.id
            emit(idlePhase())
        }
        removed
    }

    fun clearClipLibrary(): Int = synchronized(lock) {
        val count = clips.size
        clips.clear()
        lastSavedClipId = null
        if (count > 0) emit(idlePhase())
        count
    }

    // ── Privacy pause (DRM / private tabs) ─────────────────────────────────

    /**
     * Auto-pause hook for DRM-protected or private-browsing foreground content.
     * While either flag is set the ring buffer and unsaved markers are wiped
     * immediately and all capture/save calls are rejected.
     */
    fun onActiveContentChanged(
        drmProtected: Boolean,
        privateTabActive: Boolean,
        sourceLabel: String? = null,
    ): InstantReplayState = synchronized(lock) {
        this.drmProtected = drmProtected
        this.privateTabActive = privateTabActive
        this.privacySourceLabel = sourceLabel?.trim()?.take(120)?.ifEmpty { null }
        applyPrivacyLocked()
    }

    /** Manual privacy pause toggle; combines with DRM/private-tab detection. */
    fun setPrivacyPause(active: Boolean): InstantReplayState = synchronized(lock) {
        manualPrivacyPause = active
        applyPrivacyLocked()
    }

    // ── Manifest serialization ─────────────────────────────────────────────

    fun exportManifest(prettyPrint: Boolean = false): String = synchronized(lock) {
        val manifest = InstantReplayManifest(
            version = InstantReplayManifest.CURRENT_VERSION,
            exportedAtMillis = clock(),
            retentionSeconds = ring.retention.seconds,
            maxRamBytes = ring.maxRamBytes,
            clips = clips.toList(),
            markers = markers.toList(),
        )
        encodeManifest(manifest, prettyPrint)
    }

    /**
     * Imports a JSON manifest, replacing the clip library and markers with
     * normalized copies. Returns null and leaves state untouched on bad JSON.
     */
    fun importManifest(json: String): InstantReplayManifest? = synchronized(lock) {
        val manifest = decodeManifest(json) ?: return null
        clips.clear()
        clips += manifest.clips
        markers.clear()
        markers += manifest.markers
        clipCounter = maxOf(clipCounter, clips.size.toLong())
        markerCounter = maxOf(markerCounter, markers.size.toLong())
        emit(idlePhase())
        manifest
    }

    /** Resets buffering, markers, library, privacy flags and counters. */
    fun reset(): InstantReplayState = synchronized(lock) {
        ring.clear()
        markers.clear()
        clips.clear()
        clipCounter = 0L
        markerCounter = 0L
        totalChunksIngested = 0L
        lastSavedClipId = null
        drmProtected = false
        privateTabActive = false
        manualPrivacyPause = false
        privacySourceLabel = null
        pendingSaveClipId = null
        emit(InstantReplayPhase.ARMED)
    }

    // ── Internals ──────────────────────────────────────────────────────────

    private fun persistCaptureLocked(
        capture: CapturedReplayClip,
        id: String,
        title: String,
        marker: HighlightMarker?,
    ): ReplayClipRecord {
        val relevantMarkers = markers.filter { it.timestampUs in capture.startUs..capture.endUs }.toList()
        val draft = ReplayClipDraft.fromCapture(capture, id = id, markers = relevantMarkers)
        val cleanTitle = title.trim().take(ReplayClipRecord.MAX_TITLE_LENGTH).ifEmpty { "Highlight" }
        return ReplayClipRecord(
            id = id,
            title = cleanTitle,
            createdAtMs = clock(),
            draft = draft,
            markerId = marker?.id,
            markerKind = marker?.kind,
            requestedDurationUs = capture.requestedDurationUs,
        ).normalized()
    }

    private fun runSaveLocked(block: (String) -> ReplayClipRecord?): ReplayClipRecord? {
        val pendingId = nextClipIdLocked()
        pendingSaveClipId = pendingId
        emit(InstantReplayPhase.SAVING)
        var record: ReplayClipRecord? = null
        try {
            record = block(pendingId)
            if (record != null) {
                clips += record
                lastSavedClipId = record.id
            }
        } finally {
            pendingSaveClipId = null
            emit(idlePhase())
        }
        val saved = record
        if (saved != null) onClipSaved(saved)
        return saved
    }

    private fun applyPrivacyLocked(): InstantReplayState {
        if (privacyPaused()) {
            ring.clear()
            markers.clear()
            pendingSaveClipId = null
            return emit(InstantReplayPhase.PAUSED_PRIVACY)
        }
        return emit(idlePhase())
    }

    private fun privacyPaused(): Boolean = drmProtected || privateTabActive || manualPrivacyPause

    private fun activeCapturePhase(): InstantReplayPhase = when {
        privacyPaused() -> InstantReplayPhase.PAUSED_PRIVACY
        pendingSaveClipId != null -> InstantReplayPhase.SAVING
        ring.size > 0 -> InstantReplayPhase.BUFFERING
        else -> InstantReplayPhase.ARMED
    }

    private fun idlePhase(): InstantReplayPhase = when {
        privacyPaused() -> InstantReplayPhase.PAUSED_PRIVACY
        pendingSaveClipId != null -> InstantReplayPhase.SAVING
        ring.size > 0 -> InstantReplayPhase.BUFFERING
        else -> InstantReplayPhase.ARMED
    }

    private fun nextClipIdLocked(): String = "clip-${clock()}-${++clipCounter}"

    private fun nextMarkerIdLocked(): String = "marker-${clock()}-${++markerCounter}"

    private fun buildState(phase: InstantReplayPhase): InstantReplayState {
        val reason = when {
            !(drmProtected || privateTabActive || manualPrivacyPause) -> null
            drmProtected && privateTabActive -> PrivacyPauseReason.DRM_AND_PRIVATE_TAB
            drmProtected -> PrivacyPauseReason.DRM_PROTECTED
            privateTabActive -> PrivacyPauseReason.PRIVATE_TAB
            else -> PrivacyPauseReason.USER_REQUESTED
        }
        return InstantReplayState(
            phase = phase,
            retention = ring.retention,
            maxRamBytes = ring.maxRamBytes,
            bufferedChunks = ring.size,
            bufferedBytes = ring.totalBytes,
            bufferedDurationUs = ring.bufferedDurationUs,
            latestPtsUs = ring.latestPtsUs,
            markers = markers.toList(),
            clips = clips.toList(),
            drmProtected = drmProtected,
            privateTabActive = privateTabActive,
            manualPrivacyPause = manualPrivacyPause,
            privacyReason = reason,
            privacySourceLabel = privacySourceLabel,
            pendingSaveClipId = pendingSaveClipId,
            lastSavedClipId = lastSavedClipId,
            totalChunksIngested = totalChunksIngested,
        )
    }

    private fun emit(phase: InstantReplayPhase): InstantReplayState {
        val next = buildState(phase)
        _state.value = next
        onStateChange(next)
        return next
    }

    companion object {
        fun encodeManifest(manifest: InstantReplayManifest, prettyPrint: Boolean = false): String =
            (if (prettyPrint) REPLAY_PRETTY_JSON else REPLAY_JSON).encodeToString(sanitizeManifest(manifest))

        /** Parses and repairs a manifest; returns null on malformed JSON. */
        fun decodeManifest(json: String): InstantReplayManifest? = runCatching {
            REPLAY_JSON.decodeFromString<InstantReplayManifest>(json)
        }.getOrNull()?.let { sanitizeManifest(it) }

        private fun sanitizeManifest(manifest: InstantReplayManifest): InstantReplayManifest {
            val restoredClips = manifest.clips.map { it.normalized() }
            val restoredMarkers = manifest.markers.mapIndexed { index, marker ->
                marker.normalized(idFallback = marker.id.trim().ifEmpty { "marker-imported-${index + 1}" })
            }.sortedBy { it.timestampUs }
            return manifest.copy(
                version = manifest.version.coerceAtLeast(1),
                exportedAtMillis = manifest.exportedAtMillis.coerceAtLeast(0L),
                clips = restoredClips,
                markers = restoredMarkers,
            )
        }
    }
}
