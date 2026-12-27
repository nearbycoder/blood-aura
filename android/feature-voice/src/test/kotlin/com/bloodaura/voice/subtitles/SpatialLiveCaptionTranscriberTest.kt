package com.bloodaura.voice.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpatialLiveCaptionTranscriberTest {

    // ───────────────────── spatial placement and metadata ─────────────────────

    @Test
    fun normalizesAzimuthAndClampsPlacementToSeventyDegreeFov() {
        val transcriber = SpatialLiveCaptionTranscriber()

        val nearRight = transcriber.ingest("spk-1", "On the right", 1_000L, azimuthDeg = 20f)!!
        assertEquals(20f, nearRight.azimuthDeg, 0.0001f)
        assertEquals(20f, nearRight.displayAzimuthDeg, 0.0001f)
        assertTrue(nearRight.inFov)

        val wrappedLeft = transcriber.ingest("spk-2", "Wrapped", 1_100L, azimuthDeg = 190f)!!
        assertEquals(-170f, wrappedLeft.azimuthDeg, 0.0001f)
        assertEquals(-35f, wrappedLeft.displayAzimuthDeg, 0.0001f)
        assertFalse(wrappedLeft.inFov)

        val edgeLeft = transcriber.ingest("spk-3", "Just outside", 1_200L, azimuthDeg = -40f)!!
        assertEquals(-40f, edgeLeft.azimuthDeg, 0.0001f)
        assertEquals(-35f, edgeLeft.displayAzimuthDeg, 0.0001f)
        assertFalse(edgeLeft.inFov)

        val wrappedNegative = transcriber.ingest("spk-4", "Negative wrap", 1_300L, azimuthDeg = -190f)!!
        assertEquals(170f, wrappedNegative.azimuthDeg, 0.0001f)
        assertEquals(35f, wrappedNegative.displayAzimuthDeg, 0.0001f)
        assertFalse(wrappedNegative.inFov)

        val atBoundary = transcriber.ingest("spk-5", "Boundary", 1_400L, azimuthDeg = 35f)!!
        assertEquals(35f, atBoundary.displayAzimuthDeg, 0.0001f)
        assertTrue(atBoundary.inFov)

        val nonFinite = transcriber.ingest("spk-6", "Broken sensor", 1_500L, azimuthDeg = Float.NaN)!!
        assertEquals(0f, nonFinite.azimuthDeg, 0.0001f)
        assertEquals(0f, nonFinite.displayAzimuthDeg, 0.0001f)
        assertTrue(nonFinite.inFov)
    }

    @Test
    fun attachesDiarizationIdConfidenceElevationAndClampsOutOfRangeValues() {
        val transcriber = SpatialLiveCaptionTranscriber()

        val card = transcriber.ingest(
            SpatialCaptionFragment(
                speakerId = " diarization-7 ",
                text = "Hello from the kitchen",
                timestampMs = 500L,
                azimuthDeg = -12.5f,
                elevationDeg = -8f,
                confidence = 1.7f,
                isFinal = true,
            ),
        )!!

        assertEquals("diarization-7", card.speakerId)
        assertEquals(1f, card.confidence, 0.0001f)
        assertEquals(-12.5f, card.azimuthDeg, 0.0001f)
        assertEquals(-8f, card.elevationDeg, 0.0001f)
        assertEquals(500L, card.startedAtMs)
        assertEquals(500L, card.updatedAtMs)
        assertEquals(4_500L, card.expiresAtMs)
        assertTrue(card.isFinal)
        assertFalse(card.truncated)

        val lowConfidence = transcriber.ingest(
            "spk-2",
            "Low confidence",
            600L,
            confidence = -0.4f,
            elevationDeg = 200f,
        )!!
        assertEquals(0f, lowConfidence.confidence, 0.0001f)
        assertEquals(90f, lowConfidence.elevationDeg, 0.0001f)

        val nanConfidence = transcriber.ingest(
            "spk-3",
            "Bad confidence",
            700L,
            confidence = Float.NaN,
        )!!
        assertEquals(0f, nanConfidence.confidence, 0.0001f)
    }

    @Test
    fun tracksMultipleSpeakerCardsSpatiallyAndIdentifiesActiveSpeaker() {
        val transcriber = SpatialLiveCaptionTranscriber()

        transcriber.ingest("spk-right", "Right speaker", 1_000L, azimuthDeg = 22f)
        transcriber.ingest("spk-left", "Left speaker", 1_200L, azimuthDeg = -18f)

        val frame = transcriber.frameAt(1_300L)
        assertEquals(2, frame.cards.size)
        assertEquals("spk-left", frame.cards[0].speakerId)
        assertEquals("spk-right", frame.cards[1].speakerId)
        assertEquals("spk-left", frame.activeSpeakerId)
        assertNotNull(frame.cardForSpeaker("spk-right"))
        assertNull(frame.cardForSpeaker("missing"))

        transcriber.ingest("spk-right", "Right again", 1_500L, azimuthDeg = 22f)
        val updated = transcriber.frameAt(1_600L)
        assertEquals("spk-right", updated.activeSpeakerId)
        assertEquals("Right again", updated.cardForSpeaker("spk-right")!!.text)
        assertEquals("Left speaker", updated.cardForSpeaker("spk-left")!!.text)
    }

    // ───────────────────────────── readability ─────────────────────────────

    @Test
    fun wrapsTextToFortyTwoCharactersAndTwoLinesPerSpeakerCard() {
        val transcriber = SpatialLiveCaptionTranscriber()
        val longText = "The quick brown fox jumps over the lazy dog while the " +
            "accessibility captions follow the active speaker across the room."

        val card = transcriber.ingest("spk-1", longText, 0L)!!

        assertTrue(card.lines.size <= 2)
        assertTrue(card.lines.all { it.length <= 42 })
        assertTrue(card.truncated)
        assertTrue(card.lines.last().endsWith("…"))
        assertTrue(card.text.contains('\n'))
        // Original words stay intact up to the point of truncation.
        assertTrue(card.lines.first().startsWith("The quick brown fox jumps over the lazy"))
    }

    @Test
    fun shortTextIsNotTruncatedAndWhitespaceIsCollapsed() {
        val transcriber = SpatialLiveCaptionTranscriber()

        val card = transcriber.ingest(
            "spk-1",
            "  Hello\n\tworld   again  ",
            100L,
        )!!

        assertEquals(listOf("Hello world again"), card.lines)
        assertFalse(card.truncated)
        assertEquals("Hello world again", card.text)
    }

    @Test
    fun longUnbrokenTokenIsHardWrappedWithinLineBudget() {
        val wrapTwoLines = wrapSpatialCaptionLines("A".repeat(43), 42, 2)
        assertFalse(wrapTwoLines.truncated)
        assertEquals(listOf("A".repeat(42), "A"), wrapTwoLines.lines)

        val wrapOverflow = wrapSpatialCaptionLines("B".repeat(100), 42, 2)
        assertTrue(wrapOverflow.truncated)
        assertEquals(2, wrapOverflow.lines.size)
        assertEquals(42, wrapOverflow.lines[0].length)
        assertEquals(42, wrapOverflow.lines[1].length)
        assertTrue(wrapOverflow.lines[1].endsWith("…"))

        val singleCharOverflow = wrapSpatialCaptionLines("abc def", 1, 1)
        assertTrue(singleCharOverflow.truncated)
        assertEquals(1, singleCharOverflow.lines.size)
        assertEquals(1, singleCharOverflow.lines[0].length)
        assertEquals("…", singleCharOverflow.lines[0])
    }

    @Test
    fun configCannotExceedErgonomicLineLimits() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(maxCharsPerLine = 200, maxVisibleLines = 9),
        )
        val card = transcriber.ingest(
            "spk-1",
            "one two three four five six seven eight nine ten eleven twelve " +
                "thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty",
            0L,
        )!!
        assertTrue(card.lines.size <= 2)
        assertTrue(card.lines.all { it.length <= 42 })
        assertTrue(card.truncated)

        val narrow = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(maxCharsPerLine = 10, maxVisibleLines = 1),
        )
        val narrowCard = narrow.ingest("spk-1", "Hello wonderful world", 0L)!!
        assertEquals(1, narrowCard.lines.size)
        assertTrue(narrowCard.lines[0].length <= 10)
    }

    @Test
    fun blankFragmentsAndBlankSpeakerIdsAreIgnored() {
        val transcriber = SpatialLiveCaptionTranscriber()

        assertNull(transcriber.ingest("spk-1", "   \n\t ", 0L))
        assertNull(transcriber.ingest("   ", "Hello", 0L))
        assertTrue(transcriber.frameAt(100L).isEmpty)
        assertTrue(transcriber.transcriptSegments.isEmpty())
    }

    // ───────────────────────────── PII masking ─────────────────────────────

    @Test
    fun masksEmailsPhonesAndSixDigitCodesWhenEnabled() {
        val transcriber = SpatialLiveCaptionTranscriber(SpatialLiveCaptionConfig(maskPii = true))

        val card = transcriber.ingest(
            "spk-1",
            "Email a.b+tag@example.co.uk or call +1 (555) 123-4567, enter code 482913, order 12345 on 2026-12-27.",
            0L,
        )!!

        assertTrue(card.text.contains(SPATIAL_CAPTION_PII_EMAIL))
        assertTrue(card.text.contains(SPATIAL_CAPTION_PII_PHONE))
        assertTrue(card.text.contains(SPATIAL_CAPTION_PII_CODE))
        assertFalse(card.text.contains("a.b+tag@example.co.uk"))
        assertFalse(card.text.contains("555"))
        assertFalse(card.text.contains("482913"))
        assertTrue(card.text.contains("12345"))
        assertTrue(card.text.contains("2026-12-27"))
    }

    @Test
    fun piiMaskingIsDisabledByDefaultAndAppliedToSrtExportAndSegments() {
        val unmasked = SpatialLiveCaptionTranscriber()
        val rawCard = unmasked.ingest(
            "spk-1",
            "Reach me at jane.doe@example.com or 555-867-5309",
            0L,
        )!!
        assertTrue(rawCard.text.contains("jane.doe@example.com"))
        assertTrue(rawCard.text.contains("555-867-5309"))

        val masked = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(maskPii = true, ttlMs = 1_000L),
        )
        masked.ingest(
            "spk-1",
            "Reach me at jane.doe@example.com or 555-867-5309 code 654321",
            0L,
        )
        val segment = masked.transcriptSegments.single()
        assertFalse(segment.text.contains("jane.doe@example.com"))
        assertFalse(segment.text.contains("555-867-5309"))
        assertFalse(segment.text.contains("654321"))
        assertTrue(segment.text.contains("[email]"))
        assertTrue(segment.text.contains("[phone]"))
        assertTrue(segment.text.contains("[code]"))

        val srt = masked.exportSrt()
        assertTrue(srt.contains("[email]"))
        assertTrue(srt.contains("[phone]"))
        assertTrue(srt.contains("[code]"))
        assertFalse(srt.contains("jane.doe@example.com"))
        assertFalse(srt.contains("867-5309"))
        assertFalse(srt.contains("654321"))
    }

    @Test
    fun maskSpatialCaptionPiiLeavesNonPiiNumbersAlone() {
        val masked = maskSpatialCaptionPii(
            "Ticket 12345, room 402, six digits inside 1234567890 phone.",
        )
        assertTrue(masked.contains("12345"))
        assertTrue(masked.contains("402"))
        assertTrue(masked.contains("[phone]"))
        assertFalse(masked.contains("1234567890"))
    }

    // ───────────────────────────── TTL and expiry ─────────────────────────────

    @Test
    fun smoothlyFadesAndExpiresStaleCaptionsAfterTtl() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 2_000L, fadeOutMs = 500L),
        )
        transcriber.ingest("spk-1", "Still here", 1_000L)

        val fresh = transcriber.frameAt(1_000L).cards.single()
        assertEquals(1f, fresh.opacity, 0.0001f)

        val beforeFade = transcriber.frameAt(2_400L).cards.single()
        assertEquals(1f, beforeFade.opacity, 0.0001f)

        val midFade = transcriber.frameAt(2_750L).cards.single()
        assertEquals(0.5f, midFade.opacity, 0.0001f)

        val nearlyGone = transcriber.frameAt(2_999L).cards.single()
        assertTrue(nearlyGone.opacity > 0f && nearlyGone.opacity < 0.01f)

        val expiredFrame = transcriber.frameAt(3_000L)
        assertTrue(expiredFrame.isEmpty)
        assertNull(expiredFrame.activeSpeakerId)

        // Expiry is surfaced from tick and pruning keeps later frames empty.
        transcriber.tick(3_000L)
        assertTrue(transcriber.frameAt(3_100L).isEmpty)

        // A new utterance from the same speaker creates a fresh card.
        val refreshed = transcriber.ingest("spk-1", "Back again", 3_500L)!!
        assertEquals(3_500L, refreshed.startedAtMs)
        assertEquals(5_500L, refreshed.expiresAtMs)
        assertEquals(1f, refreshed.opacity, 0.0001f)
    }

    @Test
    fun frameAtDoesNotMutateStateSoTickCanStillSurfaceActiveCards() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 1_000L, fadeOutMs = 200L),
        )
        transcriber.ingest("spk-1", "Persist", 0L)

        assertTrue(transcriber.frameAt(1_500L).isEmpty)
        // The entry was not removed by the pure frame query.
        val ticked = transcriber.tick(900L)
        assertEquals("Persist", ticked.cards.single().text)
        assertEquals(0.5f, ticked.cards.single().opacity, 0.0001f)
    }

    // ───────────────────────────── SRT export ─────────────────────────────

    @Test
    fun exportsStandardSrtWithOrderedCuesAndMillisecondTimestamps() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 2_000L),
        )
        transcriber.ingest("spk-2", "Second line", 1_500L, azimuthDeg = -10f)
        transcriber.ingest("spk-1", "Hello there", 0L, azimuthDeg = 10f)

        val expected = """
            1
            00:00:00,000 --> 00:00:02,000
            Hello there

            2
            00:00:01,500 --> 00:00:03,500
            Second line

        """.trimIndent()
        assertEquals(expected, transcriber.exportSrt())
    }

    @Test
    fun srtExportFormatsHoursAndWrapsLongTextToFortyTwoByTwo() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 1_000L),
        )
        transcriber.ingest(
            "spk-1",
            "This is a deliberately long caption that must wrap cleanly into at most two lines per cue.",
            3_661_234L,
        )

        val srt = transcriber.exportSrt()
        assertTrue(srt.startsWith("1\n01:01:01,234 --> 01:01:02,234\n"))
        val bodyLines = srt.lines().drop(2).filter { it.isNotBlank() }
        assertTrue(bodyLines.size in 1..2)
        assertTrue(bodyLines.all { it.length <= 42 })
        assertTrue(srt.endsWith("\n"))
        assertFalse(srt.contains("\n\n\n"))
    }

    @Test
    fun replacingASpeakerCaptionClosesPreviousSegmentAtReplacementTime() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 4_000L),
        )
        transcriber.ingest("spk-1", "First sentence", 1_000L, azimuthDeg = 5f, confidence = 0.9f)
        transcriber.ingest("spk-1", "Second sentence", 2_500L, azimuthDeg = 7f, confidence = 0.8f)

        val segments = transcriber.transcriptSegments
        assertEquals(2, segments.size)
        assertEquals("First sentence", segments[0].text)
        assertEquals(1_000L, segments[0].startMs)
        assertEquals(2_500L, segments[0].endMs)
        assertEquals("Second sentence", segments[1].text)
        assertEquals(2_500L, segments[1].startMs)
        assertEquals(6_500L, segments[1].endMs)
        assertEquals(5f, segments[0].azimuthDeg, 0.0001f)
        assertEquals(0.9f, segments[0].confidence, 0.0001f)

        assertEquals(1, transcriber.frameAt(2_600L).cards.size)
        assertEquals("Second sentence", transcriber.frameAt(2_600L).cards.single().text)
    }

    @Test
    fun partialFragmentsUpdateCardInPlaceAndFinalizeFromFirstPartialTimestamp() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 3_000L),
        )

        val partial1 = transcriber.ingest("spk-1", "Hel", 1_000L, isFinal = false)!!
        assertFalse(partial1.isFinal)
        assertEquals(1_000L, partial1.startedAtMs)
        assertTrue(transcriber.transcriptSegments.isEmpty())

        val partial2 = transcriber.ingest("spk-1", "Hello wor", 1_300L, isFinal = false)!!
        assertEquals("Hello wor", partial2.text)
        assertEquals(1_000L, partial2.startedAtMs)
        assertEquals(1_300L, partial2.updatedAtMs)
        assertTrue(transcriber.transcriptSegments.isEmpty())

        val finalCard = transcriber.ingest("spk-1", "Hello world", 1_800L, isFinal = true)!!
        assertTrue(finalCard.isFinal)
        assertEquals("Hello world", finalCard.text)
        assertEquals(1_000L, finalCard.startedAtMs)

        val segment = transcriber.transcriptSegments.single()
        assertEquals(1_000L, segment.startMs)
        assertEquals(4_800L, segment.endMs)
        assertEquals("Hello world", segment.text)
    }

    @Test
    fun srtExportCanIncludeWrappedSpeakerLabels() {
        val transcriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 1_000L, includeSpeakerLabelsInSrt = true),
        )
        transcriber.ingest("Speaker 1", "Checking the microphone levels", 0L)

        val srt = transcriber.exportSrt()
        assertTrue(srt.contains("Speaker 1: Checking the microphone levels"))
        val bodyLines = srt.lines().drop(2).filter { it.isNotBlank() }
        assertTrue(bodyLines.all { it.length <= 42 })
    }

    @Test
    fun clearResetsActiveCardsAndExportedSegments() {
        val transcriber = SpatialLiveCaptionTranscriber()
        transcriber.ingest("spk-1", "One", 0L)
        transcriber.ingest("spk-2", "Two", 500L)

        assertFalse(transcriber.frameAt(600L).isEmpty)
        assertEquals(2, transcriber.transcriptSegments.size)

        transcriber.clear()
        assertTrue(transcriber.frameAt(600L).isEmpty)
        assertTrue(transcriber.transcriptSegments.isEmpty())
        assertEquals("", transcriber.exportSrt())
    }

    @Test
    fun cardExposesExpiredAndOpacityInvariants() {
        val noFade = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 1_000L, fadeOutMs = 0L),
        )
        val card = noFade.ingest("spk-1", "No fade window", 0L)!!
        assertEquals(1f, noFade.frameAt(999L).cards.single().opacity, 0.0001f)
        assertTrue(noFade.frameAt(1_000L).isEmpty)
        assertFalse(card.isExpired)

        val fadingTranscriber = SpatialLiveCaptionTranscriber(
            SpatialLiveCaptionConfig(ttlMs = 1_000L, fadeOutMs = 1_000L),
        )
        fadingTranscriber.ingest("spk-1", "Tiny fade", 2_000L)
        val fading = fadingTranscriber.frameAt(2_900L).cards.single()
        assertTrue(abs(fading.opacity - 0.1f) < 0.0001f)
        assertFalse(fading.isExpired)
    }
}
