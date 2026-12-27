package com.bloodaura.workspace.gaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantReplayBufferTest {

    private val secUs = 1_000_000L
    private val mb = InstantReplayRingBuffer.BYTES_PER_MB

    // ── Helpers ────────────────────────────────────────────────────────────

    private fun encoded(
        ptsUs: Long,
        durationUs: Long = 500_000L,
        sizeBytes: Int = 10_000,
        key: Boolean = false,
        track: ReplayTrackKind = ReplayTrackKind.VIDEO,
        seq: Long = ptsUs,
    ) = EncodedChunk(
        ptsUs = ptsUs,
        durationUs = durationUs,
        sizeBytes = sizeBytes,
        isKeyFrame = key,
        trackKind = track,
        sequenceNumber = seq,
    )

    private fun videoKey(ptsUs: Long, sizeBytes: Int = 20_000, seq: Long = ptsUs) =
        EncodedChunk(ptsUs, 500_000L, sizeBytes, true, ReplayTrackKind.VIDEO, seq)

    private fun videoFrame(ptsUs: Long, sizeBytes: Int = 10_000, seq: Long = ptsUs) =
        EncodedChunk(ptsUs, 500_000L, sizeBytes, false, ReplayTrackKind.VIDEO, seq)

    /** Interleaved video + game audio stream with keyframes every [keyframeEveryUs]. */
    private fun stream(
        endUsExclusive: Long,
        keyframeEveryUs: Long = 2 * secUs,
        stepUs: Long = 500_000L,
        keySize: Int = 20_000,
        frameSize: Int = 10_000,
    ): List<EncodedChunk> {
        val out = ArrayList<EncodedChunk>()
        var t = 0L
        var seq = 0L
        while (t < endUsExclusive) {
            val isKey = t % keyframeEveryUs == 0L
            out += EncodedChunk(t, stepUs, if (isKey) keySize else frameSize, isKey, ReplayTrackKind.VIDEO, seq++)
            out += EncodedChunk(t, stepUs, 4_000, false, ReplayTrackKind.AUDIO_GAME, seq++)
            t += stepUs
        }
        return out
    }

    private fun audioStream(startUs: Long, endUsExclusive: Long, stepUs: Long = 500_000L): List<EncodedChunk> {
        val out = ArrayList<EncodedChunk>()
        var t = startUs
        var seq = 0L
        while (t < endUsExclusive) {
            out += EncodedChunk(t, stepUs, 4_000, false, ReplayTrackKind.AUDIO_MIC, seq++)
            t += stepUs
        }
        return out
    }

    private fun timelineChunks(): List<EncodedChunk> {
        val out = ArrayList<EncodedChunk>()
        var seq = 0L
        for (i in 0..3) {
            val pts = i * secUs
            out += EncodedChunk(pts, secUs, if (i % 3 == 0) 1_000 else 2_000, i % 3 == 0, ReplayTrackKind.VIDEO, seq++)
            out += EncodedChunk(pts, secUs, 400, false, ReplayTrackKind.AUDIO_GAME, seq++)
            out += EncodedChunk(pts, secUs, 200, false, ReplayTrackKind.AUDIO_MIC, seq++)
            out += EncodedChunk(pts, secUs, 100, false, ReplayTrackKind.AUDIO_PARTY, seq++)
        }
        return out
    }

    private fun timelineDraft() = ReplayClipDraft(
        id = "draft-1",
        sourceStartUs = 0L,
        sourceEndUs = 4 * secUs,
        trimStartUs = 1 * secUs,
        trimEndUs = 3 * secUs,
        sourceChunks = timelineChunks(),
    )

    private class ManagerHarness(
        retention: ReplayRetention = ReplayRetention.SEC_60,
        maxRamBytes: Long = InstantReplayRingBuffer.DEFAULT_MAX_RAM_BYTES,
    ) {
        var now: Long = 1_000L
        val saved = mutableListOf<ReplayClipRecord>()
        val emissions = mutableListOf<InstantReplayState>()
        val manager = InstantReplayManager(
            retention = retention,
            maxRamBytes = maxRamBytes,
            clock = { now },
            onClipSaved = { saved += it },
            onStateChange = { emissions += it },
        )
        val state: InstantReplayState get() = manager.state.value
    }

    // ── Ring buffer basics ─────────────────────────────────────────────────

    @Test
    fun append_storesChunksInPtsOrderAndComputesTotals() {
        val buffer = InstantReplayRingBuffer()
        buffer.append(encoded(2 * secUs, sizeBytes = 300, seq = 3))
        buffer.append(encoded(1 * secUs, sizeBytes = 200, seq = 2))
        buffer.append(encoded(0L, sizeBytes = 100, seq = 1))

        assertEquals(listOf(0L, 1 * secUs, 2 * secUs), buffer.snapshot().map { it.ptsUs })
        assertEquals(3, buffer.size)
        assertFalse(buffer.isEmpty)
        assertEquals(600L, buffer.totalBytes)
        assertEquals(0L, buffer.earliestPtsUs)
        assertEquals(2 * secUs, buffer.latestPtsUs)
        assertEquals("end of last chunk drives the buffered clock", 2_500_000L, buffer.latestEndUs)
        assertEquals(2_500_000L, buffer.bufferedDurationUs)
    }

    @Test
    fun append_rejectsInvalidChunkFields() {
        val buffer = InstantReplayRingBuffer()
        assertThrows(IllegalArgumentException::class.java) {
            buffer.append(encoded(-1L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.append(encoded(0L, durationUs = 0L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.append(encoded(0L, durationUs = -500L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.append(encoded(0L, sizeBytes = -1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.append(encoded(0L, seq = -1L))
        }
        assertTrue(buffer.isEmpty)
        assertEquals(0L, buffer.totalBytes)
        assertNull(buffer.latestPtsUs)
    }

    @Test
    fun append_ordersEqualPtsBySequenceThenTrack() {
        val buffer = InstantReplayRingBuffer()
        val audioHigh = encoded(secUs, track = ReplayTrackKind.AUDIO_MIC, seq = 5)
        val video = encoded(secUs, track = ReplayTrackKind.VIDEO, seq = 5)
        val audioLow = encoded(secUs, track = ReplayTrackKind.AUDIO_MIC, seq = 4)
        buffer.append(audioHigh)
        buffer.append(video)
        buffer.append(audioLow)

        val ordered = buffer.snapshot()
        assertEquals(listOf(4L, 5L, 5L), ordered.map { it.sequenceNumber })
        assertEquals(
            listOf(ReplayTrackKind.AUDIO_MIC, ReplayTrackKind.VIDEO, ReplayTrackKind.AUDIO_MIC),
            ordered.map { it.trackKind },
        )
    }

    @Test
    fun clear_resetsBufferAndClock() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(5 * secUs))
        assertFalse(buffer.isEmpty)
        buffer.clear()

        assertTrue(buffer.isEmpty)
        assertEquals(0, buffer.size)
        assertEquals(0L, buffer.totalBytes)
        assertEquals(0L, buffer.bufferedDurationUs)
        assertNull(buffer.latestPtsUs)
        assertEquals(0L, buffer.latestEndUs)
        assertNull(buffer.earliestPtsUs)
        assertNull(buffer.captureLastSeconds(5))
    }

    @Test
    fun snapshot_isDefensiveCopy() {
        val buffer = InstantReplayRingBuffer()
        buffer.append(videoKey(0L))
        val before = buffer.snapshot()
        buffer.append(videoFrame(500_000L))
        assertEquals(1, before.size)
        assertEquals(2, buffer.snapshot().size)
    }

    @Test
    fun constructor_enforcesRamCapRange() {
        assertThrows(IllegalArgumentException::class.java) {
            InstantReplayRingBuffer(maxRamBytes = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InstantReplayRingBuffer(maxRamBytes = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES - 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InstantReplayRingBuffer(maxRamBytes = InstantReplayRingBuffer.MAX_MAX_RAM_BYTES + 1L)
        }
        val min = InstantReplayRingBuffer(maxRamBytes = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES)
        val max = InstantReplayRingBuffer(maxRamBytes = InstantReplayRingBuffer.MAX_MAX_RAM_BYTES)
        assertEquals(64L * mb, min.maxRamBytes)
        assertEquals(256L * mb, max.maxRamBytes)
        assertEquals(128L * mb, InstantReplayRingBuffer().maxRamBytes)
        assertEquals(96L * mb, InstantReplayRingBuffer.megabytes(96))
    }

    // ── Retention windows ──────────────────────────────────────────────────

    @Test
    fun retention_evictsOldGopsFor15sWindow() {
        val buffer = InstantReplayRingBuffer(retention = ReplayRetention.SEC_15)
        buffer.appendAll(stream(30 * secUs, keyframeEveryUs = 2 * secUs))

        // latestEnd=30s, cutoff=15s, last keyframe <= 15s is at 14s.
        assertEquals(14 * secUs, buffer.earliestPtsUs)
        assertEquals(16 * secUs, buffer.bufferedDurationUs)
        assertEquals(30 * secUs, buffer.latestEndUs)
        // 16s of media (14..29.5) in 0.5s steps * 2 tracks = 64 chunks.
        assertEquals(64, buffer.size)
        assertTrue(buffer.snapshot().first().isVideoKeyFrame)
    }

    @Test
    fun retention_supportsAllFourWindows() {
        assertEquals(listOf(15, 30, 60, 120), ReplayRetention.entries.map { it.seconds })
        for (retention in ReplayRetention.entries) {
            val buffer = InstantReplayRingBuffer(retention = retention)
            val end = 200 * secUs
            buffer.appendAll(stream(end, keyframeEveryUs = 2 * secUs))
            val earliest = buffer.earliestPtsUs!!
            val windowStart = end - retention.windowUs
            assertTrue("$retention should keep enough pre-roll", earliest >= windowStart - 2 * secUs)
            assertTrue("$retention should evict past the window", earliest <= windowStart)
            assertEquals(end, buffer.latestEndUs)
            assertTrue(buffer.totalBytes < 200L * 22_000L)
            assertTrue(buffer.snapshot().first().isVideoKeyFrame)
        }
    }

    @Test
    fun retention_changeEvictsStaleGopsImmediately() {
        val buffer = InstantReplayRingBuffer(retention = ReplayRetention.SEC_120)
        buffer.appendAll(stream(60 * secUs, keyframeEveryUs = 2 * secUs))
        assertEquals(0L, buffer.earliestPtsUs)

        buffer.updateRetention(ReplayRetention.SEC_15)
        assertEquals(ReplayRetention.SEC_15, buffer.retention)
        // latestEnd=60s, cutoff=45s, last keyframe <=45s is 44s.
        assertEquals(44 * secUs, buffer.earliestPtsUs)
        assertEquals(16 * secUs, buffer.bufferedDurationUs)
        assertEquals(64, buffer.size)
        assertEquals(60 * secUs, buffer.latestEndUs)
    }

    @Test
    fun retention_preservesPrecedingKeyframeForRollback() {
        val buffer = InstantReplayRingBuffer(retention = ReplayRetention.SEC_15)
        // Keyframes every 5s; frames every 0.5s up to 31s.
        buffer.appendAll(stream(31 * secUs, keyframeEveryUs = 5 * secUs, stepUs = 500_000L))

        // latestEnd=31s, cutoff=16s, last keyframe <=16s is 15s.
        assertEquals(15 * secUs, buffer.earliestPtsUs)
        val captured = buffer.captureLastSeconds(15)!!
        assertEquals(16 * secUs, captured.requestedStartUs)
        assertEquals(15 * secUs, captured.startUs)
        assertTrue(captured.keyframeAligned)
        assertEquals(15 * secUs, captured.leadingKeyframePtsUs)
        assertTrue(captured.chunks.first().isVideoKeyFrame)
        assertEquals(31 * secUs, captured.endUs)
    }

    @Test
    fun retention_audioOnlyEvictsByEndTimestamp() {
        val buffer = InstantReplayRingBuffer(retention = ReplayRetention.SEC_15)
        buffer.appendAll(audioStream(0L, 40 * secUs))
        // latestEnd=40s, cutoff=25s; chunk at 25.0 ends at 25.5 > cutoff so it stays.
        assertEquals(25 * secUs, buffer.earliestPtsUs)
        assertEquals(15 * secUs, buffer.bufferedDurationUs)
        assertEquals(30, buffer.size)
        assertTrue(buffer.snapshot().none { it.isVideoKeyFrame })
    }

    @Test
    fun retention_enumExposesWindowsAndLookup() {
        assertEquals(15_000_000L, ReplayRetention.SEC_15.windowUs)
        assertEquals(30_000_000L, ReplayRetention.SEC_30.windowUs)
        assertEquals(60_000_000L, ReplayRetention.SEC_60.windowUs)
        assertEquals(120_000_000L, ReplayRetention.SEC_120.windowUs)
        assertEquals("30s", ReplayRetention.SEC_30.label)
        assertEquals(ReplayRetention.SEC_30, ReplayRetention.fromSeconds(30))
        assertNull(ReplayRetention.fromSeconds(45))
        assertEquals(ReplayRetention.SEC_15, ReplayRetention.nearestFor(20))
        assertEquals(ReplayRetention.SEC_120, ReplayRetention.nearestFor(100))
    }

    // ── RAM cap enforcement ────────────────────────────────────────────────

    @Test
    fun ramCap_evictsWholeOldestGopWhenSecondKeyframeArrives() {
        val cap = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES
        val buffer = InstantReplayRingBuffer(maxRamBytes = cap)
        buffer.append(EncodedChunk(0L, 500_000L, 40 * mb.toInt(), true, ReplayTrackKind.VIDEO, 0))
        buffer.append(EncodedChunk(500_000L, 500_000L, 10 * mb.toInt(), false, ReplayTrackKind.VIDEO, 1))
        assertEquals(50L * mb, buffer.totalBytes)
        assertEquals(2, buffer.size)

        buffer.append(EncodedChunk(2 * secUs, 500_000L, 40 * mb.toInt(), true, ReplayTrackKind.VIDEO, 2))
        // 90MB > 64MB cap: the whole first GOP (50MB) is dropped, leaving the new keyframe.
        assertEquals(40L * mb, buffer.totalBytes)
        assertEquals(1, buffer.size)
        assertEquals(2 * secUs, buffer.earliestPtsUs)
        assertTrue(buffer.snapshot().single().isVideoKeyFrame)
        assertTrue(buffer.totalBytes <= cap)
    }

    @Test
    fun ramCap_allowsExactlyCapAndDropsOldestChunkOnOverflow() {
        val cap = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES
        val buffer = InstantReplayRingBuffer(maxRamBytes = cap)
        buffer.append(EncodedChunk(0L, 500_000L, 40 * mb.toInt(), true, ReplayTrackKind.VIDEO, 0))
        buffer.append(EncodedChunk(500_000L, 500_000L, 10 * mb.toInt(), false, ReplayTrackKind.VIDEO, 1))
        buffer.append(EncodedChunk(1 * secUs, 500_000L, 10 * mb.toInt(), false, ReplayTrackKind.VIDEO, 2))
        buffer.append(EncodedChunk(1_500_000L, 500_000L, 4 * mb.toInt(), false, ReplayTrackKind.VIDEO, 3))
        assertEquals(cap, buffer.totalBytes)
        assertEquals(4, buffer.size)

        buffer.append(EncodedChunk(2 * secUs, 500_000L, 1 * mb.toInt(), false, ReplayTrackKind.VIDEO, 4))
        // Single GOP over cap: oldest chunk (40MB keyframe) sheds first, then loop stops at 25MB.
        assertEquals(25L * mb, buffer.totalBytes)
        assertEquals(4, buffer.size)
        assertEquals(500_000L, buffer.earliestPtsUs)
        assertTrue(buffer.totalBytes <= cap)
    }

    @Test
    fun ramCap_dropsOrphanPrefixBeforeFirstKeyframe() {
        val cap = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES
        val buffer = InstantReplayRingBuffer(maxRamBytes = cap)
        buffer.append(encoded(0L, sizeBytes = 5 * mb.toInt(), seq = 0))
        buffer.append(videoKey(secUs, sizeBytes = 30 * mb.toInt(), seq = 1))
        buffer.append(videoFrame(1_500_000L, sizeBytes = 5 * mb.toInt(), seq = 2))
        assertEquals(40L * mb, buffer.totalBytes)

        buffer.append(videoKey(3 * secUs, sizeBytes = 30 * mb.toInt(), seq = 3))
        // 70MB > 64MB: prefix (5MB) + first GOP (35MB) dropped -> second keyframe + nothing else yet.
        assertEquals(30L * mb, buffer.totalBytes)
        assertEquals(1, buffer.size)
        assertEquals(3 * secUs, buffer.earliestPtsUs)
        assertTrue(buffer.snapshot().single().isVideoKeyFrame)

        buffer.append(videoFrame(3_500_000L, sizeBytes = 5 * mb.toInt(), seq = 4))
        assertEquals(35L * mb, buffer.totalBytes)
        assertEquals(2, buffer.size)
        assertEquals(3 * secUs, buffer.earliestPtsUs)
    }

    @Test
    fun ramCap_chunkLargerThanCapIsNotRetained() {
        val cap = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES
        val buffer = InstantReplayRingBuffer(maxRamBytes = cap)
        buffer.append(EncodedChunk(0L, 500_000L, 80 * mb.toInt(), true, ReplayTrackKind.VIDEO, 0))

        assertTrue(buffer.isEmpty)
        assertEquals(0L, buffer.totalBytes)
        assertTrue(buffer.totalBytes <= cap)
        assertNull(buffer.captureLastSeconds(5))
        assertEquals(500_000L, buffer.latestEndUs)
    }

    @Test
    fun ramCap_invariantHoldsAcrossManyChunks() {
        val cap = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES
        val buffer = InstantReplayRingBuffer(maxRamBytes = cap)
        repeat(100) { index ->
            buffer.append(
                EncodedChunk(
                    ptsUs = index * 500_000L,
                    durationUs = 500_000L,
                    sizeBytes = 2 * mb.toInt(),
                    isKeyFrame = index % 8 == 0,
                    trackKind = ReplayTrackKind.VIDEO,
                    sequenceNumber = index.toLong(),
                ),
            )
            assertTrue("cap exceeded at index $index", buffer.totalBytes <= cap)
        }
        assertTrue(buffer.totalBytes > 0L)
        assertTrue(buffer.totalBytes <= cap)
        assertTrue(buffer.size in 1..32)
        assertEquals(buffer.totalBytes, buffer.snapshot().sumOf { it.sizeBytes.toLong() })
        assertEquals(50 * secUs, buffer.latestEndUs)
        assertFalse(buffer.isEmpty)
    }

    // ── Keyframe queries ───────────────────────────────────────────────────

    @Test
    fun keyframeQueries_findNearestAndIgnoreNonVideoKeyFrames() {
        val buffer = InstantReplayRingBuffer()
        buffer.append(videoKey(0L, seq = 0))
        buffer.append(videoFrame(secUs, seq = 1))
        buffer.append(EncodedChunk(2 * secUs, 500_000L, 4_000, true, ReplayTrackKind.AUDIO_MIC, 2))
        buffer.append(videoKey(4 * secUs, seq = 3))
        buffer.append(videoKey(8 * secUs, seq = 4))

        assertEquals(0L, buffer.keyframeAtOrBefore(3 * secUs)!!.ptsUs)
        assertEquals(4 * secUs, buffer.keyframeAtOrBefore(4 * secUs)!!.ptsUs)
        assertEquals(4 * secUs, buffer.keyframeAtOrAfter(secUs)!!.ptsUs)
        // Audio sample flagged keyframe at 2s is not a video keyframe.
        assertEquals(4 * secUs, buffer.keyframeAtOrAfter(2 * secUs)!!.ptsUs)
        assertEquals(8 * secUs, buffer.keyframeAtOrAfter(8 * secUs)!!.ptsUs)
        assertNull(buffer.keyframeAtOrAfter(9 * secUs))
        assertNull(buffer.keyframeAtOrBefore(-1L))
    }

    // ── Keyframe-aligned extraction ────────────────────────────────────────

    @Test
    fun captureLastSeconds_emptyBufferReturnsNull() {
        assertNull(InstantReplayRingBuffer().captureLastSeconds(15))
    }

    @Test
    fun captureLastSeconds_rejectsNonPositiveSeconds() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(5 * secUs))
        assertThrows(IllegalArgumentException::class.java) { buffer.captureLastSeconds(0) }
        assertThrows(IllegalArgumentException::class.java) { buffer.captureLastSeconds(-5) }
    }

    @Test
    fun captureLastSeconds_rollsBackToNearestPrecedingKeyframe() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(22 * secUs, keyframeEveryUs = 4 * secUs))

        val captured = buffer.captureLastSeconds(5)!!
        // Requested window 17..22s; nearest preceding IDR is at 16s.
        assertEquals(17 * secUs, captured.requestedStartUs)
        assertEquals(16 * secUs, captured.startUs)
        assertEquals(22 * secUs, captured.endUs)
        assertEquals(6 * secUs, captured.durationUs)
        assertEquals(5 * secUs, captured.requestedDurationUs)
        assertTrue(captured.keyframeAligned)
        assertEquals(16 * secUs, captured.leadingKeyframePtsUs)
        assertTrue(captured.chunks.first().isVideoKeyFrame)
        assertEquals(16 * secUs, captured.chunks.first().ptsUs)
        assertTrue(captured.chunks.all { it.ptsUs in (16 * secUs) until (22 * secUs) })
    }

    @Test
    fun captureLastSeconds_windowStartingOnKeyframeDoesNotOverRoll() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(20 * secUs, keyframeEveryUs = 2 * secUs))

        val captured = buffer.captureLastSeconds(6)!!
        assertEquals(14 * secUs, captured.requestedStartUs)
        assertEquals(14 * secUs, captured.startUs)
        assertEquals(6 * secUs, captured.durationUs)
        assertTrue(captured.keyframeAligned)
        assertEquals(14 * secUs, captured.leadingKeyframePtsUs)
        assertTrue(captured.chunks.first().isVideoKeyFrame)
    }

    @Test
    fun captureLastSeconds_usesEarliestFollowingKeyframeWhenNonePrecedes() {
        val buffer = InstantReplayRingBuffer()
        // Buffer starts at 10s; keyframes only at 12, 16, 20.
        val tail = stream(22 * secUs, keyframeEveryUs = 4 * secUs).filter { it.ptsUs >= 10 * secUs }
        buffer.appendAll(tail)

        val captured = buffer.captureLastSeconds(15)!!
        // Requested window 7..22s; no keyframe <= 7s in buffer, earliest following is 12s.
        assertEquals(7 * secUs, captured.requestedStartUs)
        assertEquals(12 * secUs, captured.startUs)
        assertEquals(12 * secUs, captured.leadingKeyframePtsUs)
        assertTrue(captured.keyframeAligned)
        assertTrue(captured.chunks.first().isVideoKeyFrame)
        assertTrue(captured.chunks.all { it.ptsUs >= 12 * secUs })
        assertEquals(10 * secUs, captured.durationUs)
    }

    @Test
    fun captureLastSeconds_audioOnlyStartsAtFirstAvailableChunk() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(audioStream(10 * secUs, 20 * secUs))

        val captured = buffer.captureLastSeconds(5)!!
        assertEquals(15 * secUs, captured.requestedStartUs)
        assertEquals(15 * secUs, captured.startUs)
        assertEquals(20 * secUs, captured.endUs)
        assertFalse(captured.keyframeAligned)
        assertNull(captured.leadingKeyframePtsUs)
        assertFalse(captured.containsKeyframeAtStart)
        assertEquals(10, captured.chunkCount)
        assertTrue(captured.chunks.all { it.trackKind == ReplayTrackKind.AUDIO_MIC })

        // Requesting more than available starts at the first retained chunk without false alignment.
        val all = buffer.captureLastSeconds(60)!!
        assertEquals(10 * secUs, all.startUs)
        assertEquals(10 * secUs, all.durationUs)
        assertFalse(all.keyframeAligned)
        assertEquals(20, all.chunkCount)
    }

    @Test
    fun captureLastSeconds_explicitEarlierEndLimitsWindow() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(22 * secUs, keyframeEveryUs = 4 * secUs))

        val captured = buffer.captureLastSeconds(5, endUs = 12 * secUs)!!
        // Requested window 7..12s; nearest preceding IDR is 4s.
        assertEquals(7 * secUs, captured.requestedStartUs)
        assertEquals(4 * secUs, captured.startUs)
        assertEquals(12 * secUs, captured.endUs)
        assertEquals(8 * secUs, captured.durationUs)
        assertTrue(captured.keyframeAligned)
        assertTrue(captured.chunks.all { it.ptsUs < 12 * secUs })
        assertTrue(captured.chunks.first().isVideoKeyFrame)
    }

    @Test
    fun captureLastSeconds_longerThanRetentionUsesEarliestKeyframe() {
        val buffer = InstantReplayRingBuffer(retention = ReplayRetention.SEC_15)
        buffer.appendAll(stream(40 * secUs, keyframeEveryUs = 2 * secUs))

        // Retained buffer starts at keyframe 24s.
        val captured = buffer.captureLastSeconds(60)!!
        assertEquals(-20 * secUs, captured.requestedStartUs)
        assertEquals(24 * secUs, captured.startUs)
        assertEquals(24 * secUs, captured.leadingKeyframePtsUs)
        assertEquals(40 * secUs, captured.endUs)
        assertEquals(16 * secUs, captured.durationUs)
        assertTrue(captured.keyframeAligned)
        assertTrue(captured.chunks.first().isVideoKeyFrame)
        assertEquals(24 * secUs, captured.chunks.first().ptsUs)
    }

    @Test
    fun captureRange_validatesArgumentsAndReturnsNullWhenOutOfRange() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(20 * secUs, keyframeEveryUs = 4 * secUs))

        assertThrows(IllegalArgumentException::class.java) { buffer.captureRange(-1L, 5 * secUs) }
        assertThrows(IllegalArgumentException::class.java) { buffer.captureRange(5 * secUs, 5 * secUs) }
        assertThrows(IllegalArgumentException::class.java) { buffer.captureRange(6 * secUs, 5 * secUs) }

        val captured = buffer.captureRange(13 * secUs, 17 * secUs)!!
        assertEquals(12 * secUs, captured.startUs)
        assertEquals(17 * secUs, captured.endUs)
        assertTrue(captured.keyframeAligned)
        assertNull(buffer.captureRange(21 * secUs, 25 * secUs))
        assertNull(InstantReplayRingBuffer().captureRange(0L, 5 * secUs))
    }

    @Test
    fun captureAround_rollsBackAndTruncatesPostWindow() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(21 * secUs, keyframeEveryUs = 2 * secUs))

        val captured = buffer.captureAround(17_200_000L, preSeconds = 6, postSeconds = 5)!!
        // Window 11.2..22.2s; rollback to keyframe 10s; end clamped to latest buffered end 21s.
        assertEquals(11_200_000L, captured.requestedStartUs)
        assertEquals(22_200_000L, captured.requestedEndUs)
        assertEquals(10 * secUs, captured.startUs)
        assertEquals(21 * secUs, captured.endUs)
        assertEquals(11 * secUs, captured.durationUs)
        assertTrue(captured.keyframeAligned)
        assertTrue(captured.chunks.first().isVideoKeyFrame)
        assertTrue(captured.chunks.all { it.ptsUs in (10 * secUs) until (21 * secUs) })
    }

    @Test
    fun captureAround_validatesArguments() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(10 * secUs))
        assertThrows(IllegalArgumentException::class.java) { buffer.captureAround(-1L) }
        assertThrows(IllegalArgumentException::class.java) { buffer.captureAround(secUs, preSeconds = -1) }
        assertThrows(IllegalArgumentException::class.java) { buffer.captureAround(secUs, postSeconds = -1) }
        assertThrows(IllegalArgumentException::class.java) {
            buffer.captureAround(secUs, preSeconds = 0, postSeconds = 0)
        }
        assertNull(buffer.captureAround(50 * secUs, preSeconds = 1, postSeconds = 1))
    }

    @Test
    fun capturedClip_derivedCountsBytesAndAlignment() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(22 * secUs, keyframeEveryUs = 4 * secUs))
        val captured = buffer.captureLastSeconds(5)!!

        assertEquals(24, captured.chunkCount)
        assertEquals(12, captured.videoChunkCount)
        assertEquals(12, captured.audioChunkCount)
        assertEquals(188_000L, captured.totalBytes)
        assertEquals(-1 * secUs, captured.alignmentDeltaUs)
        assertTrue(captured.containsKeyframeAtStart)
        assertEquals("clip-${16 * secUs}-${22 * secUs}", captured.id)

        val named = buffer.captureLastSeconds(5, id = "  custom-clip  ")!!
        assertEquals("custom-clip", named.id)
    }

    @Test
    fun trackAndHighlightEnums_parseWireValues() {
        assertEquals(4, ReplayTrackKind.entries.size)
        assertEquals(3, ReplayTrackKind.AUDIO_TRACKS.size)
        assertTrue(ReplayTrackKind.AUDIO_TRACKS.all { it.isAudio })
        assertEquals(ReplayTrackKind.AUDIO_GAME, ReplayTrackKind.fromWire("Audio Game"))
        assertEquals(ReplayTrackKind.AUDIO_MIC, ReplayTrackKind.fromWire("audio-mic"))
        assertEquals(ReplayTrackKind.VIDEO, ReplayTrackKind.fromWire("VIDEO"))
        assertNull(ReplayTrackKind.fromWire("subtitle"))
        assertNull(ReplayTrackKind.fromWire(null))

        assertEquals(6, HighlightKind.entries.size)
        assertEquals(HighlightKind.CLUTCH, HighlightKind.fromWire("clutch"))
        assertEquals(HighlightKind.HEADSHOT, HighlightKind.fromWire("HEADSHOT"))
        assertEquals(HighlightKind.LAP_RECORD, HighlightKind.fromWire("Lap Record"))
        assertEquals(HighlightKind.VOICE_BOOKMARK, HighlightKind.fromWire("voice-bookmark"))
        assertEquals(HighlightKind.BOSS_KILL, HighlightKind.fromWire("boss_kill"))
        assertNull(HighlightKind.fromWire("nope"))
        assertTrue(HighlightKind.entries.all { (it.accentArgb and 0xFF000000L) == 0xFF000000L })
        assertEquals(4, PrivacyPauseReason.entries.size)
        assertEquals(4, InstantReplayPhase.entries.size)
    }

    // ── Manager: buffering + extraction ────────────────────────────────────

    @Test
    fun manager_initialStateIsArmed() {
        val h = ManagerHarness()
        val state = h.state
        assertTrue(state.isArmed)
        assertEquals(InstantReplayPhase.ARMED, state.phase)
        assertEquals(ReplayRetention.SEC_60, state.retention)
        assertEquals(InstantReplayRingBuffer.DEFAULT_MAX_RAM_BYTES, state.maxRamBytes)
        assertEquals(0, state.bufferedChunks)
        assertEquals(0L, state.bufferedBytes)
        assertEquals(0L, state.bufferedDurationUs)
        assertNull(state.latestPtsUs)
        assertTrue(state.markers.isEmpty())
        assertTrue(state.clips.isEmpty())
        assertFalse(state.canCapture)
        assertNull(state.privacyReason)
        assertFalse(state.isPausedForPrivacy)
        assertEquals(0f, state.bufferFillFraction, 0.0001f)
        assertEquals("Armed · 60s", state.statusLabel)
        assertTrue(h.emissions.isEmpty())
    }

    @Test
    fun manager_appendChunksUpdatesMetricsAndPhase() {
        val h = ManagerHarness()
        val key = videoKey(0L, sizeBytes = 20_000, seq = 0)
        assertTrue(h.manager.appendChunk(key))
        assertEquals(InstantReplayPhase.BUFFERING, h.state.phase)
        assertTrue(h.state.isBuffering)
        assertTrue(h.state.canCapture)
        assertEquals(1, h.state.bufferedChunks)
        assertEquals(20_000L, h.state.bufferedBytes)
        assertEquals(0L, h.state.latestPtsUs)
        assertEquals(1L, h.state.totalChunksIngested)
        assertTrue(h.state.bufferFillFraction > 0f)
        assertEquals("Buffering · 60s", h.state.statusLabel)

        val accepted = h.manager.appendChunks(
            listOf(
                encoded(0L, sizeBytes = 4_000, track = ReplayTrackKind.AUDIO_GAME, seq = 1),
                encoded(500_000L, sizeBytes = 10_000, seq = 2),
            ),
        )
        assertEquals(2, accepted)
        assertEquals(3, h.state.bufferedChunks)
        assertEquals(34_000L, h.state.bufferedBytes)
        assertEquals(3L, h.state.totalChunksIngested)
        assertEquals(500_000L, h.state.latestPtsUs)
        assertEquals(1_000_000L, h.state.bufferedDurationUs)

        val marker = h.manager.addHighlightMarker(500_000L, "Ace", HighlightKind.HEADSHOT)!!
        assertEquals(1, h.state.markers.size)
        h.manager.clearBuffer()
        assertTrue(h.state.isArmed)
        assertEquals(0, h.state.bufferedChunks)
        assertTrue(h.state.markers.isEmpty())
        assertNull(h.state.latestPtsUs)
        assertFalse(h.state.canCapture)
        assertNotNull(marker)
    }

    @Test
    fun manager_captureLastSeconds_savesKeyframeAlignedClip() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(22 * secUs, keyframeEveryUs = 4 * secUs))
        h.emissions.clear()

        val record = h.manager.captureLastSeconds(5)!!
        assertNotNull(record)
        assertEquals("Replay · 5s", record.title)
        assertEquals(16 * secUs, record.trimStartUs)
        assertEquals(22 * secUs, record.trimEndUs)
        assertEquals(6 * secUs, record.durationUs)
        assertTrue(record.keyframeAligned)
        assertEquals(24, record.chunkCount)
        assertEquals(5 * secUs, record.requestedDurationUs)
        assertEquals(188_000L, record.estimatedOutputBytes)
        assertEquals(16 * secUs, record.draft.sourceStartUs)
        assertEquals(22 * secUs, record.draft.sourceEndUs)
        assertTrue(record.draft.keyframeSnapped)
        assertTrue(record.draft.sourceChunks.first().isVideoKeyFrame)
        assertEquals(InstantReplayPhase.BUFFERING, h.state.phase)
        assertEquals(listOf(record), h.state.clips)
        assertEquals(record.id, h.state.lastSavedClipId)
        assertEquals(listOf(record), h.saved)
        assertEquals(
            listOf(InstantReplayPhase.SAVING, InstantReplayPhase.BUFFERING),
            h.emissions.map { it.phase },
        )
        assertEquals(record.id, h.emissions.first().pendingSaveClipId)
    }

    @Test
    fun manager_captureLastSeconds_emptyBufferReturnsNull() {
        val h = ManagerHarness()
        assertNull(h.manager.captureLastSeconds(15))
        assertTrue(h.state.isArmed)
        assertTrue(h.state.clips.isEmpty())
        assertTrue(h.saved.isEmpty())
        assertTrue(h.emissions.isEmpty())
    }

    @Test
    fun manager_captureLastSeconds_titleTrimmedAndOverridable() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(10 * secUs))
        val named = h.manager.captureLastSeconds(3, title = "   Clutch Ace   ")!!
        assertEquals("Clutch Ace", named.title)

        val blank = h.manager.captureLastSeconds(3, title = "    ")!!
        assertEquals("Replay · 3s", blank.title)
        assertEquals(2, h.state.clips.size)
        assertTrue(named.id != blank.id)
        assertTrue(named.id.contains("-"))
        assertEquals("clip-1000-1", named.id)
        assertEquals("clip-1000-2", blank.id)
    }

    @Test
    fun manager_captureLastSeconds_whileManualSaveRejects() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(10 * secUs))
        assertTrue(h.manager.beginSave("manual-9"))
        assertNull(h.manager.captureLastSeconds(3))
        assertNull(h.manager.clipAroundMarker("missing"))
        assertEquals(InstantReplayPhase.SAVING, h.state.phase)
        assertEquals("manual-9", h.state.pendingSaveClipId)
        h.manager.finishSave()
        assertNotNull(h.manager.captureLastSeconds(3))
    }

    @Test
    fun manager_stateTransitionsEmitSavingThenBuffering() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(12 * secUs))
        assertEquals(InstantReplayPhase.BUFFERING, h.state.phase)
        h.emissions.clear()

        val record = h.manager.captureLastSeconds(4)
        assertNotNull(record)
        assertEquals(2, h.emissions.size)
        assertEquals(InstantReplayPhase.SAVING, h.emissions[0].phase)
        assertEquals("clip-1000-1", h.emissions[0].pendingSaveClipId)
        assertEquals(InstantReplayPhase.BUFFERING, h.emissions[1].phase)
        assertNull(h.emissions[1].pendingSaveClipId)
        assertEquals(record!!.id, h.emissions[1].lastSavedClipId)
        assertEquals(1, h.saved.size)
    }

    @Test
    fun manager_beginSaveAndFinishSaveStateMachine() {
        val h = ManagerHarness()
        assertTrue(h.manager.beginSave("manual-1"))
        assertTrue(h.state.isSaving)
        assertEquals("manual-1", h.state.pendingSaveClipId)
        assertFalse(h.state.canCapture)
        assertFalse(h.manager.beginSave("manual-2"))
        assertEquals("manual-1", h.state.pendingSaveClipId)

        // Appends still buffer while saving and keep SAVING.
        assertTrue(h.manager.appendChunk(videoKey(0L)))
        assertEquals(InstantReplayPhase.SAVING, h.state.phase)
        assertEquals(1, h.state.bufferedChunks)

        val finished = h.manager.finishSave()
        assertEquals(InstantReplayPhase.BUFFERING, finished.phase)
        assertNull(finished.pendingSaveClipId)
        assertEquals(finished, h.manager.finishSave())

        h.manager.clearBuffer()
        assertTrue(h.manager.beginSave())
        assertTrue(h.state.pendingSaveClipId!!.startsWith("clip-"))
        assertEquals(InstantReplayPhase.SAVING, h.state.phase)
        assertEquals(InstantReplayPhase.ARMED, h.manager.cancelSave().phase)

        val empty = ManagerHarness()
        assertTrue(empty.manager.beginSave("empty-save"))
        assertEquals(InstantReplayPhase.ARMED, empty.manager.finishSave().phase)
    }

    // ── Manager: markers + auto-clip ───────────────────────────────────────

    @Test
    fun manager_addHighlightMarkerAssignsIdAndSorts() {
        val h = ManagerHarness()
        val late = h.manager.addHighlightMarker(12 * secUs, "  Boss Down  ", HighlightKind.BOSS_KILL)!!
        val blankLabel = h.manager.addHighlightMarker(5 * secUs, "   ", HighlightKind.CLUTCH)!!

        assertTrue(late.id.isNotEmpty())
        assertTrue(blankLabel.id.isNotEmpty())
        assertTrue(late.id != blankLabel.id)
        assertEquals("Boss Down", late.label)
        assertEquals("Clutch", blankLabel.label)
        assertEquals(HighlightKind.BOSS_KILL, late.kind)
        assertEquals(12 * secUs, late.timestampUs)
        assertEquals(12_000L, late.timestampMs)
        assertEquals(listOf(5 * secUs, 12 * secUs), h.state.markers.map { it.timestampUs })
        assertEquals(2, h.state.markers.size)
        assertThrows(IllegalArgumentException::class.java) {
            h.manager.addHighlightMarker(-1L, "bad", HighlightKind.CUSTOM)
        }
    }

    @Test
    fun manager_removeHighlightMarker() {
        val h = ManagerHarness()
        val first = h.manager.addHighlightMarker(3 * secUs, "First", HighlightKind.LAP_RECORD)!!
        val second = h.manager.addHighlightMarker(6 * secUs, "Second", HighlightKind.VOICE_BOOKMARK)!!
        assertEquals(2, h.state.markers.size)

        assertTrue(h.manager.removeHighlightMarker(first.id))
        assertEquals(listOf(second), h.state.markers)
        assertFalse(h.manager.removeHighlightMarker(first.id))
        assertFalse(h.manager.removeHighlightMarker("nope"))
        assertEquals(listOf(second), h.state.markers)
    }

    @Test
    fun manager_clipAroundMarker_autoClipsPreAndPost() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(30 * secUs, keyframeEveryUs = 2 * secUs))
        val marker = h.manager.addHighlightMarker(20 * secUs, "Clutch spray", HighlightKind.CLUTCH)!!
        h.emissions.clear()

        val record = h.manager.clipAroundMarker(marker.id, preSeconds = 10, postSeconds = 5)!!
        assertEquals(10 * secUs, record.trimStartUs)
        assertEquals(25 * secUs, record.trimEndUs)
        assertEquals(15 * secUs, record.durationUs)
        assertEquals(15 * secUs, record.requestedDurationUs)
        assertTrue(record.keyframeAligned)
        assertEquals("Clutch · Clutch spray", record.title)
        assertEquals(marker.id, record.markerId)
        assertEquals(HighlightKind.CLUTCH, record.markerKind)
        assertEquals(listOf(marker), record.draft.markers)
        assertTrue(record.draft.sourceChunks.first().isVideoKeyFrame)
        assertEquals(listOf(record), h.state.clips)
        assertEquals(InstantReplayPhase.BUFFERING, h.state.phase)
        assertEquals(
            listOf(InstantReplayPhase.SAVING, InstantReplayPhase.BUFFERING),
            h.emissions.map { it.phase },
        )

        val titled = h.manager.clipAroundMarker(marker.id, preSeconds = 2, postSeconds = 2, title = "  My Clip  ")!!
        assertEquals("My Clip", titled.title)
        assertEquals(18 * secUs, titled.trimStartUs)
        assertEquals(22 * secUs, titled.trimEndUs)
        assertEquals(4 * secUs, titled.durationUs)
        assertEquals(2, h.state.clips.size)
    }

    @Test
    fun manager_clipAroundMarker_rollsBackOffKeyframeMarker() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(30 * secUs, keyframeEveryUs = 4 * secUs))
        val marker = h.manager.addHighlightMarker(17_300_000L, "Headshot", HighlightKind.HEADSHOT)!!

        val record = h.manager.clipAroundMarker(marker.id, preSeconds = 8, postSeconds = 3)!!
        // Window 9.3..20.3s; preceding keyframe is 8s.
        assertEquals(8 * secUs, record.trimStartUs)
        assertEquals(20_300_000L, record.trimEndUs)
        assertEquals(12_300_000L, record.durationUs)
        assertTrue(record.keyframeAligned)
        assertTrue(record.draft.sourceChunks.first().isVideoKeyFrame)
        assertEquals(8 * secUs, record.draft.sourceChunks.first().ptsUs)
        assertTrue(record.draft.sourceChunks.all { it.ptsUs < 20_300_000L })
    }

    @Test
    fun manager_clipAroundMarker_truncatesAtLatestBufferedTime() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(21 * secUs, keyframeEveryUs = 2 * secUs))
        val marker = h.manager.addHighlightMarker(19 * secUs, "Late", HighlightKind.LAP_RECORD)!!

        val record = h.manager.clipAroundMarker(marker.id, preSeconds = 3, postSeconds = 5)!!
        // Requested window 16..24s, clipped at latest buffered end 21s.
        assertEquals(16 * secUs, record.trimStartUs)
        assertEquals(21 * secUs, record.trimEndUs)
        assertEquals(5 * secUs, record.durationUs)
        assertEquals(8 * secUs, record.requestedDurationUs)
        assertTrue(record.keyframeAligned)
    }

    @Test
    fun manager_clipAroundMarker_unknownAndInvalidInputs() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(20 * secUs))
        val marker = h.manager.addHighlightMarker(10 * secUs, "One", HighlightKind.CUSTOM)!!

        assertNull(h.manager.clipAroundMarker("does-not-exist"))
        assertThrows(IllegalArgumentException::class.java) {
            h.manager.clipAroundMarker(marker.id, preSeconds = -1, postSeconds = 5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            h.manager.clipAroundMarker(marker.id, preSeconds = 5, postSeconds = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            h.manager.clipAroundMarker(marker.id, preSeconds = 0, postSeconds = 0)
        }
        assertTrue(h.state.clips.isEmpty())

        // Empty ring buffer with a marker still yields no clip.
        val empty = ManagerHarness()
        val lonely = empty.manager.addHighlightMarker(5 * secUs, "Lonely", HighlightKind.CUSTOM)!!
        assertNull(empty.manager.clipAroundMarker(lonely.id))
        assertTrue(empty.state.isArmed)
        assertTrue(empty.state.clips.isEmpty())
    }

    @Test
    fun manager_clipAroundMarker_whilePausedReturnsNull() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(20 * secUs))
        val marker = h.manager.addHighlightMarker(10 * secUs, "One", HighlightKind.CUSTOM)!!
        h.manager.onActiveContentChanged(drmProtected = true, privateTabActive = false)
        assertNull(h.manager.clipAroundMarker(marker.id))
        assertNull(h.manager.addHighlightMarker(11 * secUs, "Two", HighlightKind.CLUTCH))
        assertTrue(h.state.isPausedForPrivacy)
        assertTrue(h.state.clips.isEmpty())
    }

    @Test
    fun manager_setRetentionEvictsAndUpdatesState() {
        val h = ManagerHarness(retention = ReplayRetention.SEC_60)
        h.manager.appendChunks(stream(40 * secUs, keyframeEveryUs = 2 * secUs))
        assertEquals(0L, h.manager.ringBuffer.earliestPtsUs)
        assertEquals(40 * secUs, h.state.bufferedDurationUs)

        // Narrow to 30s: latestEnd=40s, cutoff=10s -> last keyframe <=10s is 10s.
        val thirty = h.manager.setRetention(ReplayRetention.SEC_30)
        assertEquals(ReplayRetention.SEC_30, thirty.retention)
        assertEquals(10 * secUs, h.manager.ringBuffer.earliestPtsUs)
        assertEquals(30 * secUs, thirty.bufferedDurationUs)
        assertEquals(120, thirty.bufferedChunks)
        assertEquals(InstantReplayPhase.BUFFERING, thirty.phase)

        // Narrow to 15s: cutoff=25s -> last keyframe <=25s is 24s.
        val fifteen = h.manager.setRetention(ReplayRetention.SEC_15)
        assertEquals(ReplayRetention.SEC_15, fifteen.retention)
        assertEquals(24 * secUs, h.manager.ringBuffer.earliestPtsUs)
        assertEquals(16 * secUs, fifteen.bufferedDurationUs)
        assertEquals(64, fifteen.bufferedChunks)

        // Widening cannot resurrect evicted data, but updates retention state.
        val widened = h.manager.setRetention(ReplayRetention.SEC_60)
        assertEquals(ReplayRetention.SEC_60, widened.retention)
        assertEquals(24 * secUs, h.manager.ringBuffer.earliestPtsUs)
        assertEquals(16 * secUs, widened.bufferedDurationUs)
        assertEquals(64, widened.bufferedChunks)
    }

    // ── Manager: library + non-destructive drafts ──────────────────────────

    @Test
    fun manager_saveDraftAndUpdateClipNonDestructively() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(22 * secUs, keyframeEveryUs = 4 * secUs))
        val base = h.manager.captureLastSeconds(6)!!
        // Captured 16..22s (keyframe at 16, next keyframe at 20).
        assertEquals(16 * secUs, base.trimStartUs)
        assertEquals(22 * secUs, base.trimEndUs)

        val draft = base.draft.withTrim(17_200_000L, 21_500_000L)
        assertFalse(draft.isStartKeyframeAligned)
        val saved = h.manager.saveDraft(draft, title = "  Trimmed  ")!!
        assertEquals("Trimmed", saved.title)
        assertEquals(base.id, saved.draft.sourceClipId)
        assertEquals(17_200_000L, saved.trimStartUs)
        assertEquals(21_500_000L, saved.trimEndUs)
        assertFalse(saved.keyframeAligned)
        assertEquals(2, h.state.clips.size)
        assertTrue(saved.id != base.id)

        val snappedDraft = saved.draft.snapStartToKeyframe()
        assertEquals(16 * secUs, snappedDraft.trimStartUs)
        assertTrue(snappedDraft.isStartKeyframeAligned)
        val updated = h.manager.updateClip(saved.id, snappedDraft, title = "  Snapped  ")!!
        assertEquals("Snapped", updated.title)
        assertEquals(16 * secUs, updated.trimStartUs)
        assertTrue(updated.keyframeAligned)
        assertEquals(updated, h.manager.getClip(saved.id))
        assertEquals(updated, h.state.clips.first { it.id == saved.id })

        // Original capture record is untouched by edits to the derived clip.
        assertEquals(22 * secUs, base.trimEndUs)
        assertNull(h.manager.updateClip("missing", snappedDraft))
        assertNull(h.manager.getClip("missing"))
    }

    @Test
    fun manager_deleteClipAndClearLibrary() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(12 * secUs))
        val first = h.manager.captureLastSeconds(3)!!
        val second = h.manager.captureLastSeconds(3)!!
        assertEquals(2, h.state.clips.size)
        assertEquals(second.id, h.state.lastSavedClipId)

        assertTrue(h.manager.deleteClip(first.id))
        assertFalse(h.manager.deleteClip(first.id))
        assertEquals(listOf(second), h.state.clips)
        assertEquals(second.id, h.state.lastSavedClipId)

        assertTrue(h.manager.deleteClip(second.id))
        assertNull(h.state.lastSavedClipId)
        assertTrue(h.state.clips.isEmpty())
        assertEquals(0, h.manager.clearClipLibrary())
        assertNotNull(h.manager.captureLastSeconds(2))
        assertEquals(1, h.manager.clearClipLibrary())
        assertTrue(h.state.clips.isEmpty())
    }

    @Test
    fun manager_saveDraftRejectedWhilePaused() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(12 * secUs))
        val draft = timelineDraft()
        h.manager.onActiveContentChanged(drmProtected = true, privateTabActive = false)
        assertNull(h.manager.saveDraft(draft, "Blocked"))
        assertTrue(h.state.clips.isEmpty())
        h.manager.onActiveContentChanged(drmProtected = false, privateTabActive = false)
        assertNotNull(h.manager.saveDraft(draft, "Allowed"))
        assertEquals(1, h.state.clips.size)
    }

    // ── Manager: privacy pause ─────────────────────────────────────────────

    @Test
    fun manager_drmContentAutoPausesClearsBufferAndBlocksCapture() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(12 * secUs))
        val marker = h.manager.addHighlightMarker(10 * secUs, "Ace", HighlightKind.HEADSHOT)!!
        val savedBefore = h.manager.captureLastSeconds(4)!!
        val ingestedBefore = h.state.totalChunksIngested
        h.manager.addHighlightMarker(11 * secUs, "Pending", HighlightKind.CUSTOM)
        assertTrue(h.state.markers.isNotEmpty())

        val paused = h.manager.onActiveContentChanged(
            drmProtected = true,
            privateTabActive = false,
            sourceLabel = "  Netflix DRM  ",
        )
        assertEquals(InstantReplayPhase.PAUSED_PRIVACY, paused.phase)
        assertTrue(paused.isPausedForPrivacy)
        assertFalse(paused.canCapture)
        assertEquals(PrivacyPauseReason.DRM_PROTECTED, paused.privacyReason)
        assertTrue(paused.drmProtected)
        assertFalse(paused.privateTabActive)
        assertFalse(paused.manualPrivacyPause)
        assertEquals("Netflix DRM", paused.privacySourceLabel)
        assertEquals(0, paused.bufferedChunks)
        assertEquals(0L, paused.bufferedBytes)
        assertEquals(0L, paused.bufferedDurationUs)
        assertNull(paused.latestPtsUs)
        assertTrue(paused.markers.isEmpty())
        assertEquals("saved clips survive a privacy pause", listOf(savedBefore), paused.clips)
        assertEquals("Paused · DRM-protected content", paused.statusLabel)

        assertFalse(h.manager.appendChunk(videoKey(12 * secUs)))
        assertEquals(0, h.state.bufferedChunks)
        assertEquals(ingestedBefore, h.state.totalChunksIngested)
        assertNull(h.manager.captureLastSeconds(4))
        assertNull(h.manager.addHighlightMarker(12 * secUs, "Blocked", HighlightKind.CLUTCH))
        assertNull(h.manager.clipAroundMarker(marker.id))
        assertFalse(h.manager.beginSave())
        assertEquals(InstantReplayPhase.PAUSED_PRIVACY, h.state.phase)
        assertEquals(0, h.manager.appendChunks(stream(2 * secUs)))
        assertEquals(InstantReplayPhase.PAUSED_PRIVACY, h.state.phase)
    }

    @Test
    fun manager_privateTabAutoPausesAndResumes() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(10 * secUs))
        val paused = h.manager.onActiveContentChanged(
            drmProtected = false,
            privateTabActive = true,
            sourceLabel = "Private Tab",
        )
        assertTrue(paused.isPausedForPrivacy)
        assertEquals(PrivacyPauseReason.PRIVATE_TAB, paused.privacyReason)
        assertFalse(paused.drmProtected)
        assertTrue(paused.privateTabActive)
        assertEquals(0, paused.bufferedChunks)
        assertFalse(h.manager.appendChunk(videoKey(0L)))
        assertEquals("Paused · Private browsing tab", paused.statusLabel)

        val resumed = h.manager.onActiveContentChanged(drmProtected = false, privateTabActive = false)
        assertEquals(InstantReplayPhase.ARMED, resumed.phase)
        assertNull(resumed.privacyReason)
        assertFalse(resumed.privateTabActive)
        assertNull(resumed.privacySourceLabel)
        assertTrue(h.manager.appendChunk(videoKey(0L)))
        assertEquals(InstantReplayPhase.BUFFERING, h.state.phase)
        assertEquals(1, h.state.bufferedChunks)
    }

    @Test
    fun manager_combinedDrmAndPrivateTabReasons() {
        val h = ManagerHarness()
        val both = h.manager.onActiveContentChanged(drmProtected = true, privateTabActive = true)
        assertEquals(PrivacyPauseReason.DRM_AND_PRIVATE_TAB, both.privacyReason)
        assertFalse(h.manager.beginSave())

        val drmOnly = h.manager.onActiveContentChanged(drmProtected = true, privateTabActive = false)
        assertTrue(drmOnly.isPausedForPrivacy)
        assertEquals(PrivacyPauseReason.DRM_PROTECTED, drmOnly.privacyReason)

        val privateOnly = h.manager.onActiveContentChanged(drmProtected = false, privateTabActive = true)
        assertTrue(privateOnly.isPausedForPrivacy)
        assertEquals(PrivacyPauseReason.PRIVATE_TAB, privateOnly.privacyReason)

        val cleared = h.manager.onActiveContentChanged(drmProtected = false, privateTabActive = false)
        assertEquals(InstantReplayPhase.ARMED, cleared.phase)
        assertNull(cleared.privacyReason)
    }

    @Test
    fun manager_manualPrivacyPauseCombinesWithContentSignals() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(8 * secUs))
        val manual = h.manager.setPrivacyPause(true)
        assertTrue(manual.isPausedForPrivacy)
        assertTrue(manual.manualPrivacyPause)
        assertEquals(PrivacyPauseReason.USER_REQUESTED, manual.privacyReason)
        assertEquals(0, manual.bufferedChunks)

        val drmWhileManual = h.manager.onActiveContentChanged(drmProtected = true, privateTabActive = false)
        assertEquals(PrivacyPauseReason.DRM_PROTECTED, drmWhileManual.privacyReason)
        assertTrue(drmWhileManual.manualPrivacyPause)

        val manualOffDrmStillOn = h.manager.setPrivacyPause(false)
        assertTrue(manualOffDrmStillOn.isPausedForPrivacy)
        assertFalse(manualOffDrmStillOn.manualPrivacyPause)
        assertEquals(PrivacyPauseReason.DRM_PROTECTED, manualOffDrmStillOn.privacyReason)

        val resumed = h.manager.onActiveContentChanged(drmProtected = false, privateTabActive = false)
        assertEquals(InstantReplayPhase.ARMED, resumed.phase)
        assertNull(resumed.privacyReason)
    }

    @Test
    fun manager_privacyPauseDuringSavingAbortsPendingSave() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(10 * secUs))
        val marker = h.manager.addHighlightMarker(5 * secUs, "Ace", HighlightKind.CLUTCH)!!
        assertTrue(h.manager.beginSave("manual-save"))
        assertEquals(InstantReplayPhase.SAVING, h.state.phase)

        val paused = h.manager.onActiveContentChanged(drmProtected = true, privateTabActive = false)
        assertEquals(InstantReplayPhase.PAUSED_PRIVACY, paused.phase)
        assertNull(paused.pendingSaveClipId)
        assertEquals(0, paused.bufferedChunks)
        assertTrue(paused.markers.isEmpty())

        val stillPaused = h.manager.finishSave()
        assertEquals(InstantReplayPhase.PAUSED_PRIVACY, stillPaused.phase)
        assertTrue(h.state.clips.isEmpty())
        assertNull(h.manager.clipAroundMarker(marker.id))

        h.manager.onActiveContentChanged(drmProtected = false, privateTabActive = false)
        assertEquals(InstantReplayPhase.ARMED, h.state.phase)
        assertNull(h.state.markers.firstOrNull())
    }

    // ── Trimmer draft ──────────────────────────────────────────────────────

    @Test
    fun draft_fromCaptureInitializesAlignedTrim() {
        val buffer = InstantReplayRingBuffer()
        buffer.appendAll(stream(22 * secUs, keyframeEveryUs = 4 * secUs))
        val capture = buffer.captureLastSeconds(5)!!
        val marker = HighlightMarker(17 * secUs, "Clutch", HighlightKind.CLUTCH, id = "m-1")
        val draft = ReplayClipDraft.fromCapture(capture, id = "draft-1", markers = listOf(marker))

        assertEquals("draft-1", draft.id)
        assertEquals(capture.id, draft.sourceClipId)
        assertEquals(16 * secUs, draft.sourceStartUs)
        assertEquals(22 * secUs, draft.sourceEndUs)
        assertEquals(16 * secUs, draft.trimStartUs)
        assertEquals(22 * secUs, draft.trimEndUs)
        assertEquals(6 * secUs, draft.durationUs)
        assertEquals(6 * secUs, draft.trimmedDurationUs)
        assertTrue(draft.keyframeSnapped)
        assertTrue(draft.isStartKeyframeAligned)
        assertEquals(1f, draft.gameAudioWeight, 0.0001f)
        assertEquals(1f, draft.micAudioWeight, 0.0001f)
        assertEquals(1f, draft.partyAudioWeight, 0.0001f)
        assertTrue(draft.slowMotionSegments.isEmpty())
        assertTrue(draft.chapters.isEmpty())
        assertEquals(capture.chunks, draft.sourceChunks)
        assertEquals(listOf(marker), draft.markers)
    }

    @Test
    fun draft_withTrimClampsAndTracksKeyframeAlignment() {
        val draft = timelineDraft()
        assertEquals(0L, draft.sourceStartUs)
        assertEquals(4 * secUs, draft.sourceEndUs)
        assertEquals(1 * secUs, draft.trimStartUs)
        assertFalse(draft.isStartKeyframeAligned)

        val clamped = draft.withTrim(-5 * secUs, 99 * secUs)
        assertEquals(0L, clamped.trimStartUs)
        assertEquals(4 * secUs, clamped.trimEndUs)
        assertTrue(clamped.isStartKeyframeAligned)
        assertTrue(clamped.keyframeSnapped)

        val snappedToKey = draft.withTrim(3 * secUs, 4 * secUs)
        assertTrue(snappedToKey.isStartKeyframeAligned)
        assertEquals(3 * secUs, snappedToKey.trimStartUs)

        val inside = draft.withTrim(1_500_000L, 2_500_000L)
        assertEquals(1_500_000L, inside.trimStartUs)
        assertEquals(2_500_000L, inside.trimEndUs)
        assertFalse(inside.isStartKeyframeAligned)
        assertFalse(inside.keyframeSnapped)

        assertThrows(IllegalArgumentException::class.java) { draft.withTrim(2 * secUs, 2 * secUs) }
        assertThrows(IllegalArgumentException::class.java) { draft.withTrim(3 * secUs, 2 * secUs) }
        assertThrows(IllegalArgumentException::class.java) { draft.withTrim(9 * secUs, 12 * secUs) }
    }

    @Test
    fun draft_snapStartToKeyframeRollsBackOrFlagsUnsnapped() {
        val draft = timelineDraft().withTrim(2_600_000L, 3_900_000L)
        assertFalse(draft.isStartKeyframeAligned)

        val snapped = draft.snapStartToKeyframe()
        assertEquals(0L, snapped.trimStartUs)
        assertTrue(snapped.isStartKeyframeAligned)
        assertTrue(snapped.keyframeSnapped)
        assertEquals(3_900_000L, snapped.trimEndUs)
        assertEquals(3_900_000L, snapped.durationUs)

        // Already aligned: idempotent.
        val again = snapped.snapStartToKeyframe()
        assertEquals(snapped.trimStartUs, again.trimStartUs)
        assertTrue(again.keyframeSnapped)

        // No preceding keyframe inside the source bounds -> unchanged and flagged unsnapped.
        val noKeyframe = draft.copy(
            sourceStartUs = 1 * secUs,
            trimStartUs = 2_600_000L,
            trimEndUs = 3_900_000L,
            sourceChunks = draft.sourceChunks.filterNot { it.isVideoKeyFrame && it.ptsUs <= 1 * secUs },
        )
        val unsnapped = noKeyframe.snapStartToKeyframe()
        assertEquals(2_600_000L, unsnapped.trimStartUs)
        assertFalse(unsnapped.keyframeSnapped)
        assertFalse(unsnapped.isStartKeyframeAligned)
    }

    @Test
    fun draft_audioMixWeightsClampAndSanitize() {
        val draft = timelineDraft()
        val mixed = draft.withAudioMix(game = -1f, mic = 9f, party = Float.NaN)
        assertEquals(ReplayClipDraft.MIN_AUDIO_WEIGHT, mixed.gameAudioWeight, 0.0001f)
        assertEquals(ReplayClipDraft.MAX_AUDIO_WEIGHT, mixed.micAudioWeight, 0.0001f)
        assertEquals(ReplayClipDraft.DEFAULT_AUDIO_WEIGHT, mixed.partyAudioWeight, 0.0001f)

        val finite = draft.withAudioMix(game = 0.5f, mic = 0.25f, party = 1.5f)
        assertEquals(0.5f, finite.gameAudioWeight, 0.0001f)
        assertEquals(0.25f, finite.micAudioWeight, 0.0001f)
        assertEquals(1.5f, finite.partyAudioWeight, 0.0001f)

        val sanitized = draft.copy(
            gameAudioWeight = Float.POSITIVE_INFINITY,
            micAudioWeight = -50f,
            partyAudioWeight = 50f,
        ).normalized()
        assertEquals(1f, sanitized.gameAudioWeight, 0.0001f)
        assertEquals(0f, sanitized.micAudioWeight, 0.0001f)
        assertEquals(2f, sanitized.partyAudioWeight, 0.0001f)
    }

    @Test
    fun draft_slowMotionClampsSpeedReplacesOverlapAndClears() {
        val draft = timelineDraft()

        val slow = draft.withSlowMotion(1_200_000L, 2_400_000L, speed = 0.1f)
        assertEquals(1, slow.slowMotionSegments.size)
        val first = slow.slowMotionSegments.single()
        assertEquals(1_200_000L, first.startUs)
        assertEquals(2_400_000L, first.endUs)
        assertEquals(SlowMoSegment.MIN_SPEED, first.speed, 0.0001f)
        assertEquals(1_200_000L, first.durationUs)

        val fast = draft.withSlowMotion(1_200_000L, 2_400_000L, speed = 4f)
        assertEquals(SlowMoSegment.MAX_SPEED, fast.slowMotionSegments.single().speed, 0.0001f)
        val nan = draft.withSlowMotion(1_200_000L, 2_400_000L, speed = Float.NaN)
        assertEquals(SlowMoSegment.DEFAULT_SPEED, nan.slowMotionSegments.single().speed, 0.0001f)

        // Overlapping replacement: old 1.2..2.4 is replaced by 2.0..2.8.
        val replaced = slow.withSlowMotion(2_000_000L, 2_800_000L, speed = 0.25f)
        assertEquals(1, replaced.slowMotionSegments.size)
        assertEquals(2_000_000L, replaced.slowMotionSegments.single().startUs)
        assertEquals(2_800_000L, replaced.slowMotionSegments.single().endUs)
        assertEquals(0.25f, replaced.slowMotionSegments.single().speed, 0.0001f)

        // Non-overlapping segments accumulate, clamped into the trim range.
        val multi = slow.withSlowMotion(2_500_000L, 5_000_000L, speed = 0.5f)
        assertEquals(2, multi.slowMotionSegments.size)
        assertEquals(2_500_000L, multi.slowMotionSegments.last().startUs)
        assertEquals(3 * secUs, multi.slowMotionSegments.last().endUs)
        assertEquals(0.5f, multi.slowMotionSegments.last().speed, 0.0001f)
        assertTrue(multi.clearSlowMotion().slowMotionSegments.isEmpty())

        assertThrows(IllegalArgumentException::class.java) {
            draft.withSlowMotion(2_000_000L, 2_000_000L, 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            draft.withSlowMotion(3_500_000L, 3_000_000L, 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            draft.withSlowMotion(0L, 500_000L, 0.5f) // fully outside trim 1..3s
        }
    }

    @Test
    fun draft_estimatedOutputsHandleEmptyChunks() {
        val empty = ReplayClipDraft(
            id = "empty",
            sourceStartUs = 0L,
            sourceEndUs = 5 * secUs,
            trimStartUs = 0L,
            trimEndUs = 5 * secUs,
        )
        assertEquals(0L, empty.estimatedOutputBytes())
        assertEquals(5 * secUs, empty.estimatedOutputDurationUs())
        assertEquals(0L, empty.withSlowMotion(0L, 2 * secUs, 0.25f).estimatedOutputBytes())
        assertEquals(11 * secUs, empty.withSlowMotion(0L, 2 * secUs, 0.25f).estimatedOutputDurationUs())
        assertTrue(empty.exportedChapters().isEmpty())
        assertEquals("[]", empty.exportChaptersJson())
    }

    @Test
    fun draft_estimatedOutputBytesAndDurationAccountForMixAndSlowMo() {
        val base = timelineDraft()
        // Trim 1..3s: video 2000+2000, game 400+400, mic 200+200, party 100+100 = 5400 bytes.
        assertEquals(5_400L, base.estimatedOutputBytes())
        assertEquals(2 * secUs, base.estimatedOutputDurationUs())

        val mixed = base.withAudioMix(game = 1f, mic = 0.5f, party = 0f)
        assertEquals(5_000L, mixed.estimatedOutputBytes())
        assertEquals(2 * secUs, mixed.estimatedOutputDurationUs())

        val slow = mixed.withSlowMotion(1 * secUs, 2 * secUs, speed = 0.5f)
        // Chunks at 1s are fully inside the slow-mo segment (2x output), chunks at 2s are untouched.
        // Video: 2000*2 + 2000 = 6000; game: 400*2 + 400 = 1200;
        // mic: 200*0.5*2 + 200*0.5 = 300; party: 0.
        assertEquals(7_500L, slow.estimatedOutputBytes())
        assertEquals(3 * secUs, slow.estimatedOutputDurationUs())

        // Trimming to a sub-range scales bytes proportionally and keeps slow-mo stretching.
        val partial = slow.withTrim(1_500_000L, 2_500_000L)
        assertEquals(1_500_000L, partial.estimatedOutputDurationUs())
        // Overlap 1.5..2.5 with slow-mo clamped to 1.5..2.0:
        // chunk at 1s (half trimmed, x2 slow): video 2000, game 400, mic 100;
        // chunk at 2s (half trimmed, x1): video 1000, game 200, mic 50; party 0.
        assertEquals(3_750L, partial.estimatedOutputBytes())
    }

    @Test
    fun draft_chaptersRebaseIntoOutputTimelineAndExportJson() {
        val draft = timelineDraft()
            .withAudioMix(1f, 0.5f, 0f)
            .withSlowMotion(1 * secUs, 2 * secUs, 0.5f)
            .withChapter("  Drop  ", 1_500_000L)
            .withChapter("Reset", 2_500_000L)

        val exported = draft.exportedChapters()
        assertEquals(listOf("Drop", "Reset"), exported.map { it.title })
        assertEquals(listOf(1 * secUs, 2_500_000L), exported.map { it.timestampUs })
        assertEquals(1_000L, exported.first().timestampMs)

        val json = draft.exportChaptersJson()
        assertTrue(json.contains("\"Drop\""))
        assertTrue(json.contains("1000000"))
        assertTrue(json.contains("\"Reset\""))
        assertTrue(json.contains("2500000"))
        assertFalse(json.contains("\n"))

        val pretty = draft.exportChaptersJson(prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("\"Drop\""))
    }

    @Test
    fun draft_chaptersClampDeduplicateAndClear() {
        val draft = timelineDraft()
        val first = draft.withChapter("   ", 5 * secUs)
        assertEquals(1, first.chapters.size)
        assertEquals(3 * secUs, first.chapters.single().timestampUs)
        assertEquals("Chapter 1", first.chapters.single().title)

        val clampedLow = draft.withChapter("Start", -10L)
        assertEquals(1 * secUs, clampedLow.chapters.single().timestampUs)

        val deduped = draft
            .withChapter("Old", 2 * secUs)
            .withChapter("New", 2 * secUs)
            .withChapter("Later", 2_500_000L)
        assertEquals(listOf("New", "Later"), deduped.chapters.map { it.title })
        assertEquals(listOf(2 * secUs, 2_500_000L), deduped.chapters.map { it.timestampUs })

        // Trimming out of range drops stale chapters.
        val trimmed = deduped.withTrim(2_200_000L, 2_600_000L)
        assertEquals(listOf("Later"), trimmed.chapters.map { it.title })

        assertTrue(deduped.clearChapters().chapters.isEmpty())
        assertTrue(deduped.clearChapters().exportedChapters().isEmpty())
    }

    @Test
    fun draft_normalizedRepairsMalformedDraft() {
        val malformed = ReplayClipDraft(
            id = "   ",
            sourceStartUs = -50L,
            sourceEndUs = -10L,
            trimStartUs = 500L,
            trimEndUs = -20L,
            keyframeSnapped = true,
            gameAudioWeight = Float.NaN,
            micAudioWeight = 99f,
            partyAudioWeight = -3f,
            slowMotionSegments = listOf(
                SlowMoSegment(0L, 100L, Float.NaN),
                SlowMoSegment(-10L, 200L, 0f),
                SlowMoSegment(50L, 40L, 2f),
            ),
            chapters = listOf(
                ReplayChapter("   ", 0L),
                ReplayChapter("Far", 999_999L),
            ),
            markers = listOf(
                HighlightMarker(
                    timestampUs = -5L,
                    label = "   ",
                    kind = HighlightKind.CLUTCH,
                    id = "   ",
                    createdAtUs = -1L,
                ),
            ),
        )
        val normalized = malformed.normalized()

        assertEquals("clip", normalized.id)
        assertEquals(0L, normalized.sourceStartUs)
        assertEquals(1L, normalized.sourceEndUs)
        assertEquals(0L, normalized.trimStartUs)
        assertEquals(1L, normalized.trimEndUs)
        assertTrue(normalized.isStartKeyframeAligned)
        assertEquals(1f, normalized.gameAudioWeight, 0.0001f)
        assertEquals(2f, normalized.micAudioWeight, 0.0001f)
        assertEquals(0f, normalized.partyAudioWeight, 0.0001f)
        assertEquals(1, normalized.slowMotionSegments.size)
        assertEquals(0.5f, normalized.slowMotionSegments.single().speed, 0.0001f)
        assertEquals(0L, normalized.slowMotionSegments.single().startUs)
        assertEquals(1L, normalized.slowMotionSegments.single().endUs)
        assertEquals(listOf(ReplayChapter("Chapter", 0L)), normalized.chapters)
        val marker = normalized.markers.single()
        assertEquals(0L, marker.timestampUs)
        assertEquals("Clutch", marker.label)
        assertEquals("marker-1", marker.id)
        assertEquals(0L, marker.createdAtUs)

        val validAgain = normalized.normalized()
        assertEquals(normalized, validAgain)
    }

    // ── Manifest + reset ───────────────────────────────────────────────────

    @Test
    fun manager_exportAndImportManifestRoundTrips() {
        val h = ManagerHarness(retention = ReplayRetention.SEC_30, maxRamBytes = 64L * mb)
        h.manager.appendChunks(stream(30 * secUs, keyframeEveryUs = 2 * secUs))
        val marker = h.manager.addHighlightMarker(20 * secUs, "Ace", HighlightKind.BOSS_KILL)!!
        h.manager.captureLastSeconds(6)
        val markerClip = h.manager.clipAroundMarker(marker.id, preSeconds = 5, postSeconds = 3)!!
        val editedDraft = markerClip.draft
            .withTrim(18 * secUs, 23 * secUs)
            .withAudioMix(0.8f, 0.5f, 0.2f)
            .withSlowMotion(19 * secUs, 20 * secUs, 0.5f)
            .withChapter("Climax", 20 * secUs)
        h.manager.updateClip(markerClip.id, editedDraft, title = "Boss Kill — Edited")

        val pretty = h.manager.exportManifest(prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("\"version\": 1"))
        val compact = h.manager.exportManifest()
        assertFalse(compact.contains("\n"))
        assertTrue(compact.contains("\"retentionSeconds\":30"))
        assertTrue(compact.contains("\"maxRamBytes\":${64L * mb}"))

        val decoded = InstantReplayManager.decodeManifest(compact)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.version)
        assertEquals(30, decoded.retentionSeconds)
        assertEquals(64L * mb, decoded.maxRamBytes)
        assertEquals(h.manager.state.value.clips, decoded.clips)
        assertEquals(h.manager.state.value.markers, decoded.markers)

        val other = ManagerHarness()
        val imported = other.manager.importManifest(pretty)!!
        assertEquals(h.manager.state.value.clips, imported.clips)
        assertEquals(h.manager.state.value.clips, other.state.clips)
        assertEquals(listOf(marker), other.state.markers)
        assertEquals(2, other.state.clips.size)
        assertEquals(marker.id, other.state.clips.last().markerId)
        assertEquals(HighlightKind.BOSS_KILL, other.state.clips.last().markerKind)
        assertEquals("Boss Kill — Edited", other.state.clips.last().title)
        assertTrue(other.state.clips.last().keyframeAligned)
        assertEquals(1, other.state.clips.last().chapters.size)
        assertEquals("Climax", other.state.clips.last().chapters.single().title)
        assertTrue(other.state.isArmed)
        assertTrue(other.state.bufferedChunks == 0)
        assertTrue(other.saved.isEmpty())
    }

    @Test
    fun manager_importManifestMalformedLeavesLibraryUntouched() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(12 * secUs))
        val clip = h.manager.captureLastSeconds(3)!!
        val marker = h.manager.addHighlightMarker(5 * secUs, "Keep", HighlightKind.CLUTCH)!!

        assertNull(InstantReplayManager.decodeManifest("not-json-at-all"))
        assertNull(InstantReplayManager.decodeManifest("{ \"clips\": 7 }"))
        assertNull(h.manager.importManifest("not-json-at-all"))
        assertNull(h.manager.importManifest("[1,2,3]"))
        assertEquals(listOf(clip), h.state.clips)
        assertEquals(listOf(marker), h.state.markers)
    }

    @Test
    fun manager_decodeManifestSanitizesDirtyRecords() {
        val dirty = InstantReplayManifest(
            version = 0,
            exportedAtMillis = -100L,
            retentionSeconds = 60,
            clips = listOf(
                ReplayClipRecord(
                    id = "  c1  ",
                    title = "   ",
                    createdAtMs = -5L,
                    draft = ReplayClipDraft(
                        id = "  ",
                        sourceStartUs = 0L,
                        sourceEndUs = 1_000_000L,
                        trimStartUs = -500L,
                        trimEndUs = 9_000_000L,
                        gameAudioWeight = Float.NaN,
                        partyAudioWeight = -9f,
                    ),
                ),
            ),
            markers = listOf(
                HighlightMarker(
                    timestampUs = -10L,
                    label = "   ",
                    kind = HighlightKind.HEADSHOT,
                    id = "   ",
                    createdAtUs = -20L,
                ),
                HighlightMarker(
                    timestampUs = 5 * secUs,
                    label = "  Five  ",
                    kind = HighlightKind.LAP_RECORD,
                    id = "m-five",
                ),
            ),
        )
        val encoded = InstantReplayManager.encodeManifest(dirty)
        val decoded = InstantReplayManager.decodeManifest(encoded)!!

        assertEquals(1, decoded.version)
        assertEquals(0L, decoded.exportedAtMillis)
        val clip = decoded.clips.single()
        assertEquals("c1", clip.id)
        assertEquals("Highlight", clip.title)
        assertEquals(0L, clip.createdAtMs)
        assertEquals(0L, clip.trimStartUs)
        assertEquals(1_000_000L, clip.trimEndUs)
        assertTrue(clip.chapters.isEmpty())
        assertEquals(1f, clip.draft.gameAudioWeight, 0.0001f)
        assertEquals(0f, clip.draft.partyAudioWeight, 0.0001f)

        assertEquals(listOf(0L, 5 * secUs), decoded.markers.map { it.timestampUs })
        assertEquals(listOf("Headshot", "Five"), decoded.markers.map { it.label })
        assertEquals(listOf("marker-imported-1", "m-five"), decoded.markers.map { it.id })
        assertEquals(listOf("headshot", "lap_record"), decoded.markers.map { it.kind.wire })
    }

    @Test
    fun manager_resetClearsEverything() {
        val h = ManagerHarness()
        h.manager.appendChunks(stream(15 * secUs))
        h.manager.addHighlightMarker(10 * secUs, "Ace", HighlightKind.CLUTCH)
        h.manager.captureLastSeconds(4)
        h.manager.setPrivacyPause(true)
        assertTrue(h.state.isPausedForPrivacy)
        h.manager.setPrivacyPause(false)
        h.manager.onActiveContentChanged(drmProtected = true, privateTabActive = true, sourceLabel = "DRM")
        assertFalse(h.state.clips.isEmpty())

        val reset = h.manager.reset()
        assertEquals(InstantReplayPhase.ARMED, reset.phase)
        assertTrue(reset.isArmed)
        assertTrue(reset.clips.isEmpty())
        assertTrue(reset.markers.isEmpty())
        assertEquals(0, reset.bufferedChunks)
        assertEquals(0L, reset.bufferedBytes)
        assertEquals(0L, reset.totalChunksIngested)
        assertNull(reset.lastSavedClipId)
        assertNull(reset.pendingSaveClipId)
        assertFalse(reset.drmProtected)
        assertFalse(reset.privateTabActive)
        assertFalse(reset.manualPrivacyPause)
        assertNull(reset.privacyReason)
        assertNull(reset.privacySourceLabel)
        assertTrue(h.manager.appendChunks(stream(2 * secUs)) > 0)

        // Fresh capture counters restart cleanly after reset.
        val record = h.manager.captureLastSeconds(2)!!
        assertEquals("clip-1000-1", record.id)
        assertEquals(1, h.state.clips.size)
    }
}
