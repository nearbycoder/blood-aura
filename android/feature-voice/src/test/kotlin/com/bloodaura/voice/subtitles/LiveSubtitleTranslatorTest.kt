package com.bloodaura.voice.subtitles

import com.bloodaura.neutts.NeuTtsSynthesisRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LiveSubtitleTranslatorTest {

    // ───────────────────────────── SRT parsing ─────────────────────────────

    private val srtSample = """
        1
        00:00:01,000 --> 00:00:03,500
        <i>Hello</i> <font color="#ffffff">world</font>

        2
        00:00:04,000 --> 00:00:06,250
        First line
        Second &amp; line

        3
        00:00:06,500 --> 00:00:08,125
        <b>Bold</b> &quot;quoted&quot; &#39;apos&#39;
    """.trimIndent()

    @Test
    fun parsesSrtCuesWithMillisecondTimingAndMultilineText() {
        val track = SubtitleParser.parse(srtSample)

        assertEquals(SubtitleFormat.SRT, track.format)
        assertTrue(track.warnings.isEmpty())
        assertEquals(3, track.cues.size)

        val first = track.cues[0]
        assertEquals(0, first.sequence)
        assertEquals("1", first.identifier)
        assertEquals(1_000L, first.startMs)
        assertEquals(3_500L, first.endMs)
        assertEquals("Hello world", first.text)
        assertEquals(2_500L, first.durationMs)

        val second = track.cues[1]
        assertEquals("2", second.identifier)
        assertEquals(4_000L, second.startMs)
        assertEquals(6_250L, second.endMs)
        assertEquals("First line\nSecond & line", second.text)
        assertEquals(2, second.lineCount)

        val third = track.cues[2]
        assertEquals("Bold \"quoted\" 'apos'", third.text)
        assertEquals(8_125L, third.endMs)
        assertEquals(8_125L, track.durationMs)
    }

    @Test
    fun srtParsingHandlesBomCrlfNoIndexAssTagsCoordinatesAndLiteralAngles() {
        val content = "\uFEFF00:00:00,500 --> 00:00:01,500 X1:40 X2:600 Y1:10 Y2:20\r\n" +
            "{\\an8}<u>Hi</u> 3 < 4 &gt; 2\r\n\r\n" +
            "00:00:02,000 --> 00:00:03,000\r\nLine &lt;tag&gt; &amp; more\r\n"
        val track = SubtitleParser.parseSrt(content)

        assertEquals(2, track.cues.size)
        assertTrue(track.warnings.isEmpty())
        assertEquals(500L, track.cues[0].startMs)
        assertEquals(1_500L, track.cues[0].endMs)
        assertNull(track.cues[0].identifier)
        assertEquals("Hi 3 < 4 > 2", track.cues[0].text)
        assertEquals("Line <tag> & more", track.cues[1].text)
    }

    @Test
    fun srtParsingSkipsMalformedBlocksAndRecordsWarnings() {
        val content = """
            1
            00:00:01,000 --> 00:00:02,000
            Good

            not a cue at all

            2
            00:00:05,000 --> 00:00:04,000
            Backwards

            3
            00:00:06,000 --> 00:00:07,000
            <i></i>

            4
            bad --> worse
            Nope

            5
            00:00:08,000 --> 00:00:09,000
            Also good
        """.trimIndent()
        val track = SubtitleParser.parseSrt(content)

        assertEquals(2, track.cues.size)
        assertEquals(listOf("Good", "Also good"), track.cues.map { it.text })
        assertEquals(0, track.cues[0].sequence)
        assertEquals(1, track.cues[1].sequence)
        assertEquals(4, track.warnings.size)
    }

    @Test
    fun parsesShorthandMinuteSecondSrtTimestampsAndCommaOrDot() {
        val content = """
            1
            00:01.200 --> 00:03.450
            Short timing

            2
            1:02:03.004 --> 1:02:04.005
            With hours
        """.trimIndent()
        val track = SubtitleParser.parseSrt(content)

        assertEquals(2, track.cues.size)
        assertEquals(1_200L, track.cues[0].startMs)
        assertEquals(3_450L, track.cues[0].endMs)
        assertEquals(3_723_004L, track.cues[1].startMs)
        assertEquals(3_724_005L, track.cues[1].endMs)
    }

    // ──────────────────────────── WebVTT parsing ───────────────────────────

    private val vttSample = """
        WEBVTT
        Kind: captions
        Language: en

        NOTE This is a comment
        spanning two lines

        STYLE
        ::cue { color: red }

        REGION
        id:fred

        intro
        00:00:01.000 --> 00:00:04.250 align:start position:10%
        <v Speaker>Welcome</v> to <c.highlight>Aura</c>

        00:05.500 --> 00:07.000
        Line one
        Line two &amp; more

        cue-3
        00:00:07.500 --> 00:00:09.000
        <00:00:08.000><b>Timed</b> text
    """.trimIndent()

    @Test
    fun parsesWebVttHeaderMetadataNotesStylesRegionsAndCueTags() {
        val track = SubtitleParser.parse(vttSample)

        assertEquals(SubtitleFormat.WEBVTT, track.format)
        assertTrue(track.warnings.isEmpty())
        assertEquals(3, track.cues.size)

        val first = track.cues[0]
        assertEquals("intro", first.identifier)
        assertEquals(1_000L, first.startMs)
        assertEquals(4_250L, first.endMs)
        assertEquals("Welcome to Aura", first.text)

        val second = track.cues[1]
        assertNull(second.identifier)
        assertEquals(5_500L, second.startMs)
        assertEquals(7_000L, second.endMs)
        assertEquals("Line one\nLine two & more", second.text)

        val third = track.cues[2]
        assertEquals("cue-3", third.identifier)
        assertEquals(7_500L, third.startMs)
        assertEquals("Timed text", third.text)
    }

    @Test
    fun detectsFormatAndParsesWebVttWithoutHeader() {
        val bare = "00:00.000 --> 00:01.000\nBare cue\n"
        assertEquals(SubtitleFormat.WEBVTT, SubtitleParser.detectFormat(vttSample))
        assertEquals(SubtitleFormat.SRT, SubtitleParser.detectFormat(srtSample))

        val track = SubtitleParser.parseWebVtt(bare)
        assertEquals(1, track.cues.size)
        assertEquals(0L, track.cues[0].startMs)
        assertEquals(1_000L, track.cues[0].endMs)
        assertEquals("Bare cue", track.cues[0].text)
    }

    @Test
    fun webVttParsingSkipsMalformedCueAndInvalidTimestamp() {
        val content = """
            WEBVTT

            broken block

            00:00:01.000 --> 00:00:00.500
            Backwards

            00:00:02.000 --> 00:00:03.000
            Valid
        """.trimIndent()
        val track = SubtitleParser.parseWebVtt(content)

        assertEquals(1, track.cues.size)
        assertEquals("Valid", track.cues[0].text)
        assertEquals(2, track.warnings.size)
    }

    @Test
    fun stripMarkupHandlesEntitiesFormatsAndAssOverrides() {
        assertEquals(
            "Hello world\nSecond line",
            SubtitleParser.stripMarkup("{\\an8}<i>Hello</i>   <font color=\"#ff0000\">world</font>\n\nSecond\tline"),
        )
        assertEquals("<tag> & 'x' \"y\" 😀", SubtitleParser.stripMarkup("&lt;tag&gt; &amp; &apos;x&apos; &quot;y&quot; &#x1F600;"))
        assertEquals("1 < 2 and 3 > 2", SubtitleParser.stripMarkup("1 < 2 and 3 > 2"))
    }

    @Test
    fun parseTimestampValidatesAndConvertsAllSupportedForms() {
        assertEquals(0L, SubtitleParser.parseTimestampMs("00:00:00,000"))
        assertEquals(1_200L, SubtitleParser.parseTimestampMs("00:01.200"))
        assertEquals(1_200L, SubtitleParser.parseTimestampMs("00:01,2"))
        assertEquals(3_723_456L, SubtitleParser.parseTimestampMs("01:02:03,456"))
        assertEquals(3_723_004L, SubtitleParser.parseTimestampMs("1:02:03.004"))
        assertEquals(5_000L, SubtitleParser.parseTimestampMs("00:00:05,000".replace(",", ".")))
        assertEquals(
            123L * 3_600_000L + 59L * 60_000L + 59_999L,
            SubtitleParser.parseTimestampMs("123:59:59.999"),
        )

        assertNull(SubtitleParser.parseTimestampMs(""))
        assertNull(SubtitleParser.parseTimestampMs("abc"))
        assertNull(SubtitleParser.parseTimestampMs("00:00:00"))
        assertNull(SubtitleParser.parseTimestampMs("00:00:60,000"))
        assertNull(SubtitleParser.parseTimestampMs("00:61:00,000"))
        assertNull(SubtitleParser.parseTimestampMs("00:00:00,1234"))
        assertNull(SubtitleParser.parseTimestampMs("00:00:00,"))
        assertNull(SubtitleParser.parseTimestampMs("-00:00:01,000"))
        assertNull(SubtitleParser.parseTimestampMs("1:2:3:4,000"))
    }

    // ─────────────────────── active cue binary search ──────────────────────

    @Test
    fun activeCuesAtHandlesBoundariesAndOverlappingIntervals() {
        val track = SubtitleParser.parseSrt(
            """
                1
                00:00:00,000 --> 00:00:10,000
                Long

                2
                00:00:01,000 --> 00:00:02,000
                Short

                3
                00:00:05,000 --> 00:00:06,000
                Mid
            """.trimIndent(),
        )

        assertTrue(track.activeCuesAt(-1).isEmpty())
        assertEquals(listOf("Long"), track.activeCuesAt(0).map { it.text })
        assertEquals(listOf("Long", "Short"), track.activeCuesAt(1_500).map { it.text })
        assertEquals(listOf("Long"), track.activeCuesAt(2_500).map { it.text })
        assertEquals(listOf("Long", "Mid"), track.activeCuesAt(5_500).map { it.text })
        assertEquals(listOf("Long"), track.activeCuesAt(10_000 - 1).map { it.text })
        assertTrue(track.activeCuesAt(10_000).isEmpty())
        assertTrue(track.activeCuesAt(100_000).isEmpty())
    }

    @Test
    fun activeCuesAtMatchesBruteForceAcrossManyOverlappingCues() {
        val cues = ArrayList<SubtitleCue>()
        for (index in 0 until 300) {
            val start = index * 1_000L
            val end = start + (if (index % 10 == 0) 9_000L else 750L)
            cues.add(SubtitleCue(index, start, end, "Cue $index"))
        }
        val track = ParsedSubtitleTrack(SubtitleFormat.SRT, cues.reversed())

        var position = -500L
        while (position <= 305_000L) {
            val expected = cues.filter { position >= it.startMs && position < it.endMs }.map { it.sequence }
            val actual = track.activeCuesAt(position).map { it.sequence }
            assertEquals("Mismatch at $position", expected, actual)
            position += 250L
        }
    }

    @Test
    fun activeCuesAtReturnsNothingForEmptyTrack() {
        val track = ParsedSubtitleTrack(SubtitleFormat.SRT, emptyList())
        assertTrue(track.activeCuesAt(0).isEmpty())
        assertEquals(0L, track.durationMs)
    }

    // ──────────────────────── sync offset (shifter) ────────────────────────

    @Test
    fun clampSyncOffsetMsLimitsToOneHundredSecondsEitherWay() {
        assertEquals(0L, clampSyncOffsetMs(0L))
        assertEquals(10_000L, clampSyncOffsetMs(10_000L))
        assertEquals(10_000L, clampSyncOffsetMs(15_000L))
        assertEquals(-10_000L, clampSyncOffsetMs(-10_000L))
        assertEquals(-10_000L, clampSyncOffsetMs(-99_999L))
        assertEquals(10_000L, LiveSubtitleTranslator.MAX_SYNC_OFFSET_MS)
    }

    @Test
    fun trackShiftedByMovesCuesDropsPastCuesAndWithSyncOffsetClamps() {
        val track = ParsedSubtitleTrack(
            SubtitleFormat.SRT,
            listOf(
                SubtitleCue(0, 1_000, 3_000, "A"),
                SubtitleCue(1, 7_000, 9_000, "B"),
            ),
        )

        val forward = track.shiftedBy(1_500)
        assertEquals(2_500L, forward.cues[0].startMs)
        assertEquals(4_500L, forward.cues[0].endMs)
        assertEquals(8_500L, forward.cues[1].startMs)
        assertEquals(10_500L, forward.cues[1].endMs)

        val backward = track.shiftedBy(-2_000)
        assertEquals(2, backward.cues.size)
        assertEquals(0L, backward.cues[0].startMs)
        assertEquals(1_000L, backward.cues[0].endMs)
        assertEquals("A", backward.cues[0].text)
        assertEquals(5_000L, backward.cues[1].startMs)
        assertEquals(7_000L, backward.cues[1].endMs)
        assertEquals("B", backward.cues[1].text)

        val farBack = track.shiftedBy(-10_000)
        assertTrue(farBack.cues.isEmpty())

        val clamped = track.withSyncOffset(25_000)
        assertEquals(11_000L, clamped.cues[0].startMs)
        assertEquals(13_000L, clamped.cues[0].endMs)

        val clampedBack = track.withSyncOffset(-25_000)
        assertTrue(clampedBack.cues.isEmpty())
    }

    @Test
    fun engineSyncOffsetShiftsLookupAndFrameEffectivePosition() {
        val engine = LiveSubtitleTranslator()
        engine.load(
            """
                1
                00:00:01,000 --> 00:00:02,000
                Hello
            """.trimIndent(),
        )

        assertEquals(listOf("Hello"), engine.activeCuesAt(1_500).map { it.text })
        assertTrue(engine.activeCuesAt(999).isEmpty())

        // Positive offset delays subtitles.
        assertEquals(500L, engine.setSyncOffsetMs(500))
        assertTrue(engine.activeCuesAt(1_499).isEmpty())
        assertEquals(listOf("Hello"), engine.activeCuesAt(1_500).map { it.text })
        assertEquals(listOf("Hello"), engine.activeCuesAt(2_499).map { it.text })
        assertTrue(engine.activeCuesAt(2_500).isEmpty())

        val frame = engine.composeAt(1_500)
        assertEquals(1_500L, frame.positionMs)
        assertEquals(1_000L, frame.effectivePositionMs)
        assertEquals(500L, frame.syncOffsetMs)
        assertEquals(1, frame.overlays.size)

        // Negative offset advances subtitles.
        assertEquals(-500L, engine.setSyncOffsetMs(-500))
        assertTrue(engine.activeCuesAt(499).isEmpty())
        assertEquals(listOf("Hello"), engine.activeCuesAt(500).map { it.text })
        assertTrue(engine.activeCuesAt(1_500).isEmpty())

        // Nudges and clamps at ±10 s.
        assertEquals(9_600L, engine.nudgeSyncOffsetMs(10_100))
        assertEquals(10_000L, engine.setSyncOffsetMs(42_000))
        assertEquals(-10_000L, engine.setSyncOffsetMs(-42_000))
    }

    // ──────────────────── bilingual overlay compositor ─────────────────────

    @Test
    fun engineTranslatesTrackOnLoadAndComposesBilingualOverlay() {
        val calls = ArrayList<Triple<String, String, String>>()
        val engine = LiveSubtitleTranslator(
            config = SubtitleEngineConfig(
                overlay = BilingualOverlayConfig(
                    primaryLanguage = "en",
                    translatedLanguage = "es",
                ),
            ),
            translator = SubtitleTextTranslator { text, source, target ->
                calls.add(Triple(text, source, target))
                when (text) {
                    "Hello" -> "Hola"
                    "Goodbye" -> "Adiós"
                    else -> null
                }
            },
        )
        engine.load(
            """
                1
                00:00:01,000 --> 00:00:03,000
                Hello

                2
                00:00:04,000 --> 00:00:05,000
                Goodbye
            """.trimIndent(),
        )

        assertEquals(listOf(Triple("Hello", "en", "es"), Triple("Goodbye", "en", "es")), calls)
        assertEquals("Hola", engine.translationFor(0))
        assertEquals("Adiós", engine.translationFor(1))
        assertEquals(2, engine.track?.translatedCount)

        val frame = engine.composeAt(1_500)
        assertEquals(1, frame.overlays.size)
        val overlay = frame.overlays[0]
        assertEquals(0, overlay.cueSequence)
        assertEquals("Hello", overlay.primaryText)
        assertEquals("Hola", overlay.translatedText)
        assertEquals(2, overlay.lines.size)
        assertEquals(BilingualTextLine("en", "Hello", isTranslated = false), overlay.lines[0])
        assertEquals(BilingualTextLine("es", "Hola", isTranslated = true), overlay.lines[1])
        assertFalse(overlay.translationPending)
        assertTrue(overlay.inComfortCone)
        assertTrue(overlay.fitsComfortCone)
        assertTrue(overlay.inFov)
        assertTrue(overlay.pose.isInFront)
        assertTrue(overlay.angularWidthDeg > 0f)
        assertTrue(overlay.angularHeightDeg > 0f)
        assertTrue(abs(overlay.azimuthDeg) <= 27f)
        assertTrue(abs(overlay.elevationDeg) + overlay.angularHeightDeg / 2f <= 17f + 0.01f)

        assertTrue(engine.composeAt(10_000).isEmpty)
        assertNull(engine.composeAt(10_000).primaryText)
    }

    @Test
    fun translatorFailureAndBlankResultsAreToleratedThenManualTranslationApplies() {
        val engine = LiveSubtitleTranslator(
            config = SubtitleEngineConfig(
                overlay = BilingualOverlayConfig(translatedLanguage = "ja"),
            ),
            translator = SubtitleTextTranslator { text, _, _ ->
                if (text == "One") throw IllegalStateException("offline") else "   "
            },
        )
        val track = engine.load(
            """
                1
                00:00:01,000 --> 00:00:03,000
                One

                2
                00:00:04,000 --> 00:00:06,000
                Two
            """.trimIndent(),
        )
        assertEquals(2, track.cues.size)
        assertNull(track.cues[0].translatedText)
        assertNull(track.cues[1].translatedText)
        assertEquals(0, track.translatedCount)

        val pending = engine.composeAt(1_500).overlays.single()
        assertTrue(pending.translationPending)
        assertNull(pending.translatedText)
        assertEquals(1, pending.lines.size)

        val updated = engine.applyTranslation(0, "  一  ")
        assertNotNull(updated)
        assertEquals("一", engine.translationFor(0))
        val resolved = engine.composeAt(1_500).overlays.single()
        assertFalse(resolved.translationPending)
        assertEquals("一", resolved.translatedText)
        assertEquals(2, resolved.lines.size)

        engine.setTranslation(0, null)
        assertNull(engine.translationFor(0))
        assertTrue(engine.composeAt(1_500).overlays.single().translationPending)
    }

    @Test
    fun bilingualConfigVisibilityFlagsAndMultilineTruncation() {
        val track = ParsedSubtitleTrack(
            SubtitleFormat.SRT,
            listOf(
                SubtitleCue(
                    sequence = 0,
                    startMs = 0L,
                    endMs = 5_000L,
                    text = "Primary one\nPrimary two\nPrimary three",
                    translatedText = "Translated one\nTranslated two\nTranslated three",
                ),
            ),
        )

        val translatedOnly = BilingualSubtitleCompositor(
            BilingualOverlayConfig(
                translatedLanguage = "fr",
                showPrimary = false,
                showTranslated = true,
                maxLinesPerLanguage = 2,
            ),
        ).composeFrame(track, 500).overlays.single()
        assertTrue(translatedOnly.primaryText.isEmpty())
        assertEquals("Translated one\nTranslated two…", translatedOnly.translatedText)
        assertEquals(1, translatedOnly.lines.size)
        assertTrue(translatedOnly.lines[0].isTranslated)

        val primaryOnly = BilingualSubtitleCompositor(
            BilingualOverlayConfig(
                translatedLanguage = "fr",
                showPrimary = true,
                showTranslated = false,
            ),
        ).composeFrame(track, 500).overlays.single()
        assertEquals("Primary one\nPrimary two…", primaryOnly.primaryText)
        assertNull(primaryOnly.translatedText)
        assertEquals(1, primaryOnly.lines.size)
        assertFalse(primaryOnly.lines[0].isTranslated)
        assertFalse(primaryOnly.translationPending)
    }

    @Test
    fun overlappingCuesStackInsideComfortConeAndRespectCap() {
        val cues = listOf(
            SubtitleCue(0, 0, 5_000, "First", translatedText = "Primero"),
            SubtitleCue(1, 500, 4_000, "Second", translatedText = "Segundo"),
            SubtitleCue(2, 1_000, 3_000, "Third", translatedText = "Tercero"),
        )
        val track = ParsedSubtitleTrack(SubtitleFormat.SRT, cues)
        val compositor = BilingualSubtitleCompositor(
            BilingualOverlayConfig(translatedLanguage = "es", maxSimultaneousCues = 2),
        )
        val overlays = compositor.composeFrame(track, 1_500).overlays

        assertEquals(2, overlays.size)
        assertEquals(listOf(0, 1), overlays.map { it.stackIndex })
        assertEquals(listOf(0, 1), overlays.map { it.cueSequence })
        assertTrue(overlays[0].elevationDeg > overlays[1].elevationDeg)
        for (overlay in overlays) {
            assertTrue(overlay.inComfortCone)
            assertTrue(overlay.fitsComfortCone)
            assertTrue(overlay.inFov)
            assertEquals(1f, overlay.pose.scale, 0.0001f)
        }
        val verticalSeparation = overlays[0].elevationDeg - overlays[1].elevationDeg
        val halfHeights = (overlays[0].angularHeightDeg + overlays[1].angularHeightDeg) / 2f
        assertTrue(verticalSeparation >= halfHeights - 0.05f)
    }

    @Test
    fun extremePlacementIsClampedIntoComfortCone() {
        val track = ParsedSubtitleTrack(
            SubtitleFormat.SRT,
            listOf(SubtitleCue(0, 0, 5_000, "Clamped", translatedText = "Fijado")),
        )
        val compositor = BilingualSubtitleCompositor(
            BilingualOverlayConfig(
                translatedLanguage = "es",
                azimuthDeg = 85f,
                elevationDeg = 80f,
            ),
        )
        val overlay = compositor.composeFrame(track, 1_000).overlays.single()

        assertTrue(overlay.inComfortCone)
        assertTrue(overlay.fitsComfortCone)
        assertTrue(abs(overlay.azimuthDeg) <= 27f)
        assertTrue(abs(overlay.elevationDeg) <= 17f)
        assertTrue(abs(overlay.azimuthDeg) + overlay.angularWidthDeg / 2f <= 27f + 0.01f)
        assertTrue(abs(overlay.elevationDeg) + overlay.angularHeightDeg / 2f <= 17f + 0.01f)
    }

    @Test
    fun wideOverlayPushesOutwardToStayInsideComfortCone() {
        val track = ParsedSubtitleTrack(
            SubtitleFormat.SRT,
            listOf(SubtitleCue(0, 0, 5_000, "Very wide caption")),
        )
        val compositor = BilingualSubtitleCompositor(
            BilingualOverlayConfig(
                baseDistanceMeters = 1.0f,
                widthMeters = 2.4f,
                depthPopoutMeters = 0.2f,
            ),
        )
        val overlay = compositor.composeFrame(track, 1_000).overlays.single()

        assertTrue(overlay.inComfortCone)
        assertTrue(overlay.fitsComfortCone)
        assertTrue(overlay.pose.distanceMeters > 2.0f)
        assertTrue(overlay.angularWidthDeg <= 53.01f)
    }

    @Test
    fun depthPopoutMovesSubtitlesTowardViewerThenRelaxes() {
        val track = ParsedSubtitleTrack(
            SubtitleFormat.SRT,
            listOf(SubtitleCue(0, 1_000, 5_000, "Hello", translatedText = "Hola")),
        )
        val compositor = BilingualSubtitleCompositor(
            BilingualOverlayConfig(
                translatedLanguage = "es",
                baseDistanceMeters = 2.1f,
                depthPopoutMeters = 0.22f,
                popoutDurationMs = 220L,
            ),
        )

        val atStart = compositor.composeFrame(track, 1_000).overlays.single()
        assertEquals(1f, atStart.popoutFactor, 0.0001f)
        assertEquals(0.22f, atStart.depthPopoutMeters, 0.001f)
        assertEquals(1.88f, atStart.pose.distanceMeters, 0.02f)
        assertTrue(atStart.fitsComfortCone)

        val midway = compositor.composeFrame(track, 1_110).overlays.single()
        assertEquals(0.5f, midway.popoutFactor, 0.0001f)
        assertEquals(0.11f, midway.depthPopoutMeters, 0.001f)
        assertTrue(midway.pose.distanceMeters > atStart.pose.distanceMeters)
        assertTrue(midway.fitsComfortCone)

        val settled = compositor.composeFrame(track, 1_220).overlays.single()
        assertEquals(0f, settled.popoutFactor, 0.0001f)
        assertEquals(0f, settled.depthPopoutMeters, 0.001f)
        assertEquals(2.1f, settled.pose.distanceMeters, 0.02f)
        assertTrue(settled.fitsComfortCone)

        val disabledPopout = BilingualSubtitleCompositor(
            BilingualOverlayConfig(popoutDurationMs = 0L),
        ).composeFrame(ParsedSubtitleTrack(SubtitleFormat.SRT, listOf(SubtitleCue(0, 0, 1_000, "Hi"))), 0)
            .overlays.single()
        assertEquals(0f, disabledPopout.popoutFactor, 0.0001f)
        assertEquals(0f, disabledPopout.depthPopoutMeters, 0.001f)
    }

    @Test
    fun engineHandlesNoTrackAndUpdatesOverlayConfig() {
        val engine = LiveSubtitleTranslator(
            config = SubtitleEngineConfig(
                overlay = BilingualOverlayConfig(translatedLanguage = "de", elevationDeg = -5f),
            ),
        )
        assertTrue(engine.composeAt(0).isEmpty)
        assertTrue(engine.activeCuesAt(0).isEmpty())
        assertTrue(engine.audioDescriptionCues().isEmpty())

        engine.load(
            """
                1
                00:00:00,000 --> 00:00:02,000
                Hallo
            """.trimIndent(),
        )
        assertEquals(-5f, engine.composeAt(500).overlays.single().elevationDeg, 1f)

        engine.updateOverlayConfig(BilingualOverlayConfig(translatedLanguage = null, elevationDeg = 8f))
        val moved = engine.composeAt(500).overlays.single()
        assertEquals(8f, moved.elevationDeg, 1f)
        assertTrue(moved.fitsComfortCone)
    }

    // ───────────────────── NeuTTS audio-description emitter ────────────────

    private val sdhCues = listOf(
        SubtitleCue(0, 0, 1_000, "[ambient hum] Hello there"),
        SubtitleCue(1, 1_000, 2_000, "(door creaks) [thunder rumbles]"),
        SubtitleCue(2, 2_000, 3_000, "Just dialogue"),
        SubtitleCue(3, 3_000, 4_000, "<i>[wind howls]</i>\nMore talk"),
    )

    @Test
    fun extractsSdhSoundEffectsFromCues() {
        val emitter = NeuTtsAudioDescriptionEmitter(
            mode = AudioDescriptionMode.SOUND_EFFECTS_ONLY,
            language = "fr",
            voiceId = "voice-x",
            speechRate = 1.2f,
        )
        val descriptions = emitter.extract(sdhCues)

        assertEquals(3, descriptions.size)
        assertEquals("ambient hum", descriptions[0].text)
        assertEquals(AudioDescriptionKind.SOUND_EFFECT, descriptions[0].kind)
        assertEquals(0L, descriptions[0].startMs)
        assertEquals(1_000L, descriptions[0].endMs)
        assertEquals("fr", descriptions[0].language)
        assertEquals("voice-x", descriptions[0].voiceId)
        assertEquals(1.2f, descriptions[0].speechRate, 0.0001f)

        assertEquals("door creaks, thunder rumbles", descriptions[1].text)
        assertEquals(1, descriptions[1].sourceCueSequence)
        assertEquals("wind howls", descriptions[2].text)
        assertEquals(3, descriptions[2].sourceCueSequence)
    }

    @Test
    fun audioDescriptionModesOffAndAllCuesBehaveAsConfigured() {
        val off = NeuTtsAudioDescriptionEmitter(mode = AudioDescriptionMode.OFF)
        assertTrue(off.extract(sdhCues).isEmpty())

        val all = NeuTtsAudioDescriptionEmitter(
            mode = AudioDescriptionMode.ALL_CUES,
            language = "en",
        )
        val descriptions = all.extract(sdhCues)
        assertEquals(4, descriptions.size)
        assertTrue(descriptions.all { it.kind == AudioDescriptionKind.NARRATION })
        assertEquals("[ambient hum] Hello there", descriptions[0].text)
        assertEquals("[wind howls] More talk", descriptions[3].text)
    }

    @Test
    fun audioDescriptionCueBuildsNeuTtsSynthesisRequest() {
        val cue = AudioDescriptionCue(
            sourceCueSequence = 7,
            startMs = 1_000,
            endMs = 2_500,
            text = "glass shatters",
            language = "de",
            kind = AudioDescriptionKind.SOUND_EFFECT,
            voiceId = "voice-7",
            speechRate = 1.15f,
        )
        assertEquals(1_500L, cue.durationMs)
        assertTrue(cue.isActiveAt(1_000))
        assertTrue(cue.isActiveAt(2_499))
        assertFalse(cue.isActiveAt(2_500))

        val request = cue.toNeuTtsRequest(seed = 42L)
        assertEquals("glass shatters", request.text)
        assertEquals("de", request.language)
        assertEquals("voice-7", request.voiceId)
        assertEquals(1.15f, request.speechRate, 0.0001f)
        assertEquals(42L, request.seed)
        assertTrue(request.playAudio)

        val override = cue.toNeuTtsRequest(voiceId = "alternate", speechRate = 0.9f, playAudio = false)
        assertEquals("alternate", override.voiceId)
        assertEquals(0.9f, override.speechRate, 0.0001f)
        assertFalse(override.playAudio)
    }

    @Test
    fun emitterEmitsActiveCueOnceInvokesCallbacksAndResetsOnBackwardSeek() {
        val track = ParsedSubtitleTrack(
            SubtitleFormat.SRT,
            listOf(
                SubtitleCue(0, 1_000, 3_000, "[boom] Hello"),
                SubtitleCue(1, 5_000, 6_000, "[bang] Bye"),
                SubtitleCue(2, 5_100, 6_000, "(click)"),
            ),
        )
        val cueCallbacks = ArrayList<AudioDescriptionCue>()
        val requestCallbacks = ArrayList<NeuTtsSynthesisRequest>()
        val emitter = NeuTtsAudioDescriptionEmitter(
            mode = AudioDescriptionMode.SOUND_EFFECTS_ONLY,
            language = "es",
            voiceId = "narrator",
            speechRate = 1.05f,
            onCue = { cueCallbacks.add(it) },
            onSynthesisRequest = { requestCallbacks.add(it) },
        )

        // First tick mid-cue emits the active description.
        val first = emitter.emitAt(track, 1_500)
        assertEquals(listOf("boom"), first.map { it.text })
        assertEquals(1, cueCallbacks.size)
        assertEquals(1, requestCallbacks.size)
        assertEquals("boom", cueCallbacks[0].text)
        val request = requestCallbacks[0]
        assertEquals("boom", request.text)
        assertEquals("es", request.language)
        assertEquals("narrator", request.voiceId)
        assertEquals(1.05f, request.speechRate, 0.0001f)
        assertTrue(request.playAudio)

        // Advancing inside the same cue does not duplicate.
        assertTrue(emitter.emitAt(track, 2_000).isEmpty())
        assertEquals(1, cueCallbacks.size)

        // A later cue becomes active at its start; overlapping cues follow in order.
        assertTrue(emitter.emitAt(track, 4_900).isEmpty())
        val bang = emitter.emitAt(track, 5_050)
        assertEquals(listOf("bang"), bang.map { it.text })
        val click = emitter.emitAt(track, 5_500)
        assertEquals(listOf("click"), click.map { it.text })
        assertEquals(3, cueCallbacks.size)
        assertTrue(emitter.emitAt(track, 5_600).isEmpty())

        // Seeking backwards clears emitted state and re-emits active cue.
        val afterSeekBack = emitter.emitAt(track, 1_200)
        assertEquals(listOf("boom"), afterSeekBack.map { it.text })
        assertEquals(4, cueCallbacks.size)

        // Reset clears state; first tick emits all overlapping active cues in order.
        emitter.reset()
        val afterReset = emitter.emitAt(track, 5_600)
        assertEquals(listOf("bang", "click"), afterReset.map { it.text })
        assertEquals(6, cueCallbacks.size)
        assertEquals(6, requestCallbacks.size)
    }

    @Test
    fun emitterForwardTickAcrossCueStartEmitsMissedDescription() {
        val track = ParsedSubtitleTrack(
            SubtitleFormat.SRT,
            listOf(SubtitleCue(0, 1_000, 5_000, "[crack]")),
        )
        val emitter = NeuTtsAudioDescriptionEmitter()
        assertTrue(emitter.emitAt(track, 500).isEmpty())
        val crossed = emitter.emitAt(track, 2_500)
        assertEquals(listOf("crack"), crossed.map { it.text })
        assertTrue(emitter.emitAt(track, 3_000).isEmpty())
    }

    @Test
    fun engineEmitsAudioDescriptionsWithSyncOffsetSinksAndModeChanges() {
        val emittedCues = ArrayList<AudioDescriptionCue>()
        val requests = ArrayList<NeuTtsSynthesisRequest>()
        val engine = LiveSubtitleTranslator(
            config = SubtitleEngineConfig(
                overlay = BilingualOverlayConfig(translatedLanguage = null),
                audioDescriptionMode = AudioDescriptionMode.SOUND_EFFECTS_ONLY,
                audioDescriptionLanguage = "de",
                audioDescriptionVoiceId = "voice-1",
                audioDescriptionSpeechRate = 1.1f,
            ),
            audioDescriptionCueSink = { emittedCues.add(it) },
            neuTtsRequestSink = { requests.add(it) },
        )
        engine.load(
            """
                1
                00:00:01,000 --> 00:00:03,000
                [boom] Hello
            """.trimIndent(),
        )
        assertEquals(1, engine.audioDescriptionCues().size)
        assertEquals("boom", engine.audioDescriptionCues()[0].text)

        engine.setSyncOffsetMs(500)
        assertTrue(engine.emitAudioDescriptionsAt(1_499).isEmpty())
        val emitted = engine.emitAudioDescriptionsAt(1_500)
        assertEquals(listOf("boom"), emitted.map { it.text })
        assertEquals(1, emittedCues.size)
        assertEquals(1, requests.size)
        assertEquals("boom", requests[0].text)
        assertEquals("de", requests[0].language)
        assertEquals("voice-1", requests[0].voiceId)
        assertEquals(1.1f, requests[0].speechRate, 0.0001f)

        // No duplicate on the next tick.
        assertTrue(engine.emitAudioDescriptionsAt(1_600).isEmpty())
        assertTrue(engine.emitAudioDescriptionsAt(2_000).isEmpty())
        assertEquals(1, requests.size)

        // Seeking backwards resets emission so the cue can trigger again.
        assertTrue(engine.emitAudioDescriptionsAt(1_499).isEmpty())
        val replayed = engine.emitAudioDescriptionsAt(1_500)
        assertEquals(listOf("boom"), replayed.map { it.text })
        assertEquals(2, requests.size)

        // Mode changes update extraction.
        engine.setAudioDescriptionMode(AudioDescriptionMode.ALL_CUES)
        val all = engine.audioDescriptionCues()
        assertEquals(1, all.size)
        assertEquals("[boom] Hello", all[0].text)
        assertEquals(AudioDescriptionKind.NARRATION, all[0].kind)

        engine.setAudioDescriptionMode(AudioDescriptionMode.OFF)
        assertTrue(engine.audioDescriptionCues().isEmpty())
        assertTrue(engine.emitAudioDescriptionsAt(1_700).isEmpty())

        engine.resetAudioDescriptions()
        engine.setAudioDescriptionMode(AudioDescriptionMode.SOUND_EFFECTS_ONLY)
        assertEquals(listOf("boom"), engine.emitAudioDescriptionsAt(1_700).map { it.text })
    }

    @Test
    fun engineResetClearsTrackOffsetAndDescriptions() {
        val engine = LiveSubtitleTranslator()
        engine.load(
            """
                1
                00:00:01,000 --> 00:00:02,000
                [tick]
            """.trimIndent(),
        )
        engine.setSyncOffsetMs(-300)
        assertEquals(1, engine.emitAudioDescriptionsAt(800).size)
        engine.reset()

        assertNull(engine.track)
        assertTrue(engine.cues.isEmpty())
        assertEquals(0L, engine.syncOffsetMs)
        assertTrue(engine.composeAt(800).isEmpty)
        assertTrue(engine.emitAudioDescriptionsAt(800).isEmpty())
        // Old sequence intentionally not carried across tracks.
        val fresh = engine.load(
            """
                1
                00:00:01,000 --> 00:00:02,000
                [tick]
            """.trimIndent(),
        )
        assertEquals(1, fresh.cues.size)
        assertEquals(1, engine.emitAudioDescriptionsAt(1_200).size)
    }
}
