package com.bloodaura.workspace.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialKaraokeEngineTest {

    // ── Fixtures & helpers ───────────────────────────────────────────────────

    private val karaokeLrc: String = listOf(
        "[ti:Neon Sky]",
        "[ar:Aura]",
        "[00:01.00]<00:01.00>We <00:01.50>are <00:02.00>the <00:02.50>stars <00:03.00>",
        "[00:04.00]<00:04.00>Shining <00:05.00>bright <00:06.00>",
        "[00:07.00]<00:07.00>Tonight <00:08.00>",
    ).joinToString("\n")

    private val pitchLrc: String = listOf(
        "[00:01.00]Do re mi",
        "[00:03.00]La so",
    ).joinToString("\n")

    private val mockClock: () -> Long = { 1_000L }

    private fun engine(): SpatialKaraokeEngine = SpatialKaraokeEngine(
        initialLrc = karaokeLrc,
        initialDurationMillis = 12_000L,
        clock = mockClock,
    )

    private fun assertAnchor(expected: RibbonAnchor, actual: RibbonAnchor) {
        assertEquals("anchor.x", expected.xMeters, actual.xMeters, 0.0001f)
        assertEquals("anchor.y", expected.yMeters, actual.yMeters, 0.0001f)
        assertEquals("anchor.z", expected.zMeters, actual.zMeters, 0.0001f)
    }

    private fun requireCurrent(engine: SpatialKaraokeEngine): RibbonLyric =
        requireNotNull(engine.current.current) { "expected an active lyric line" }

    private fun requireBar(engine: SpatialKaraokeEngine): PitchGuideTargetBar =
        requireNotNull(engine.current.pitchGuideBar) { "expected a pitch-guide target bar" }

    private fun sineWave(
        frequencyHz: Double,
        amplitude: Double,
        sampleRateHz: Int,
        sampleCount: Int,
        phase: Double = 0.0,
    ): FloatArray = FloatArray(sampleCount) { index ->
        val value = amplitude * sin(2.0 * PI * frequencyHz * index / sampleRateHz + phase)
        value.toFloat()
    }

    private fun rms(samples: FloatArray, from: Int = 0, to: Int = samples.size): Double {
        val count = (to - from).coerceAtLeast(1)
        var sum = 0.0
        for (index in from until to) {
            val value = samples[index].toDouble()
            sum += value * value
        }
        return sqrt(sum / count)
    }

    private fun medianRms(left: FloatArray, right: FloatArray, from: Int): Double =
        (rms(left, from, left.size) + rms(right, from, right.size)) * 0.5

    // ── LRC timestamp parsing ────────────────────────────────────────────────

    @Test
    fun parseTimeMillis_handlesFractionFormatsMinutesAndInvalidInput() {
        assertEquals(0L, LrcParser.parseTimeMillis("00:00"))
        assertEquals(5_000L, LrcParser.parseTimeMillis("00:05"))
        assertEquals(62_500L, LrcParser.parseTimeMillis("01:02.50"))
        assertEquals(62_500L, LrcParser.parseTimeMillis("01:02.5"))
        assertEquals(62_500L, LrcParser.parseTimeMillis("01:02.500"))
        assertEquals(62_500L, LrcParser.parseTimeMillis("01:02:50"))
        assertEquals(61_230L, LrcParser.parseTimeMillis(" 01:01.23 "))
        assertEquals(7_439_999L, LrcParser.parseTimeMillis("123:59.999"))

        assertNull(LrcParser.parseTimeMillis("00:60.00"))
        assertNull(LrcParser.parseTimeMillis("00:99"))
        assertNull(LrcParser.parseTimeMillis("1:2:3:4"))
        assertNull(LrcParser.parseTimeMillis("00:12.1234"))
        assertNull(LrcParser.parseTimeMillis("abc"))
        assertNull(LrcParser.parseTimeMillis("-1:00.00"))
        assertNull(LrcParser.parseTimeMillis(""))
    }

    // ── Metadata, offset, length ─────────────────────────────────────────────

    @Test
    fun parse_readsAllIdTagsCaseInsensitivelyAndKeepsUnknownTags() {
        val lrc = listOf(
            "[ti:Initial Title]",
            "[ar:Aura]",
            "[al:Neon]",
            "[au:Composer]",
            "[by:Lyricist]",
            "[offset:0]",
            "[length:03:20]",
            "[re:Aura Editor]",
            "[ve:1.2]",
            "[language:en]",
            "[TI:Final Title]",
            "[00:01.00]Hello",
            "[00:02.00]World",
        ).joinToString("\n")

        val document = LrcParser.parse(lrc)
        val metadata = document.metadata

        assertEquals("Final Title", metadata.title)
        assertEquals("Aura", metadata.artist)
        assertEquals("Neon", metadata.album)
        assertEquals("Composer", metadata.author)
        assertEquals("Lyricist", metadata.lyricist)
        assertEquals(0L, metadata.offsetMillis)
        assertEquals(200_000L, metadata.lengthMillis)
        assertEquals("Aura Editor", metadata.extra["re"])
        assertEquals("1.2", metadata.extra["ve"])
        assertEquals("en", metadata.extra["language"])
        assertEquals(3, metadata.extra.size)
        assertEquals("Final Title", document.title)
        assertEquals("Aura", document.artist)
        assertEquals("Neon", document.album)

        assertEquals(2, document.lines.size)
        assertEquals(200_000L, document.lines.last().endMillis)
        assertEquals(200_000L, document.durationMillis)
    }

    @Test
    fun parse_positiveOffsetDelaysLinesAndWords() {
        val document = LrcParser.parse(
            listOf(
                "[offset:+500]",
                "[00:01.00]One",
                "[00:02.00]Two",
            ).joinToString("\n"),
        )

        assertEquals(500L, document.metadata.offsetMillis)
        assertEquals(2, document.lines.size)

        val first = document.lines[0]
        assertEquals(1_500L, first.startMillis)
        assertEquals(2_500L, first.endMillis)
        assertEquals(1_500L, first.words.single().startMillis)
        assertEquals(2_500L, first.words.single().endMillis)

        val second = document.lines[1]
        assertEquals(2_500L, second.startMillis)
        assertEquals(7_500L, second.endMillis)
    }

    @Test
    fun parse_negativeOffsetAdvancesLinesAndClampsAtZero() {
        val document = LrcParser.parse(
            listOf(
                "[offset:-1500]",
                "[00:01.00]One",
                "[00:02.00]Two",
            ).joinToString("\n"),
        )

        assertEquals(-1_500L, document.metadata.offsetMillis)
        assertEquals(2, document.lines.size)

        val first = document.lines[0]
        assertEquals(0L, first.startMillis)
        assertEquals(500L, first.endMillis)
        assertEquals(0L, first.words.single().startMillis)
        assertEquals(500L, first.words.single().endMillis)

        val second = document.lines[1]
        assertEquals(500L, second.startMillis)
        assertEquals(5_500L, second.endMillis)
        document.lines.forEach { line ->
            assertTrue(line.startMillis >= 0L)
            assertTrue(line.endMillis >= line.startMillis)
            line.words.forEach { word ->
                assertTrue(word.startMillis >= 0L)
                assertTrue(word.endMillis >= word.startMillis)
            }
        }
    }

    @Test
    fun parse_lastLineEndPrefersFallbackThenLengthThenDefaultHold() {
        val lrc = "[length:00:10.00]\n[00:04.00]Last"

        val fromLength = LrcParser.parse(lrc)
        assertEquals(10_000L, fromLength.lines.single().endMillis)
        assertEquals(10_000L, fromLength.durationMillis)

        val fromFallback = LrcParser.parse(lrc, fallbackEndMillis = 12_000L)
        assertEquals(12_000L, fromFallback.lines.single().endMillis)
        assertEquals(12_000L, fromFallback.durationMillis)

        val fromHold = LrcParser.parse("[00:04.00]Last", defaultLastLineDurationMillis = 7_500L)
        assertEquals(11_500L, fromHold.lines.single().endMillis)

        val fallbackBeforeStartIgnored = LrcParser.parse("[00:04.00]Last", fallbackEndMillis = 1_000L)
        assertEquals(9_000L, fallbackBeforeStartIgnored.lines.single().endMillis)
    }

    // ── Plain LRC parsing ────────────────────────────────────────────────────

    @Test
    fun parse_plainLrc_sortsLinesDerivesEndsAndSynthesizesWords() {
        val document = LrcParser.parse(
            listOf(
                "[00:10.00]Hello world",
                "[00:05.00]First line",
                "[00:20.00]Last line",
            ).joinToString("\n"),
            fallbackEndMillis = 25_000L,
        )

        assertEquals(3, document.lines.size)
        assertEquals(listOf(5_000L, 10_000L, 20_000L), document.lines.map { it.startMillis })
        assertEquals(listOf(10_000L, 20_000L, 25_000L), document.lines.map { it.endMillis })
        assertEquals(listOf("First line", "Hello world", "Last line"), document.lines.map { it.text })
        assertEquals(25_000L, document.durationMillis)

        val first = document.lines[0]
        assertFalse(first.enhanced)
        assertEquals(2, first.words.size)
        assertEquals(listOf("First", "line"), first.words.map { it.text })
        assertEquals(5_000L, first.words[0].startMillis)
        assertEquals(7_777L, first.words[0].endMillis)
        assertEquals(7_777L, first.words[1].startMillis)
        assertEquals(10_000L, first.words[1].endMillis)
        assertTrue(first.words.all { it.estimated })

        val second = document.lines[1]
        assertEquals(listOf("Hello", "world"), second.words.map { it.text })
        assertEquals(10_000L, second.words[0].startMillis)
        assertEquals(15_000L, second.words[0].endMillis)
        assertEquals(15_000L, second.words[1].startMillis)
        assertEquals(20_000L, second.words[1].endMillis)
    }

    @Test
    fun parse_multiplePlainTimestampsExpandIntoDistinctTimedLines() {
        val document = LrcParser.parse(
            listOf(
                "[00:10.00][00:20.00]Chorus",
                "[00:15.00]Verse",
            ).joinToString("\n"),
            fallbackEndMillis = 25_000L,
        )

        assertEquals(3, document.lines.size)
        assertEquals(listOf("Chorus", "Verse", "Chorus"), document.lines.map { it.text })
        assertEquals(listOf(10_000L, 15_000L, 20_000L), document.lines.map { it.startMillis })
        assertEquals(listOf(15_000L, 20_000L, 25_000L), document.lines.map { it.endMillis })
        assertTrue(document.lines.none { it.enhanced })
        assertTrue(document.lines.all { line -> line.words.all { it.estimated } })
    }

    @Test
    fun parse_plainLrc_normalizesWhitespaceAndPreservesPunctuation() {
        val document = LrcParser.parse("[00:01.00]  Hello,    world!  \n[00:03.00]Bye")
        val line = document.lines[0]

        assertEquals("Hello, world!", line.text)
        assertEquals(listOf("Hello,", "world!"), line.words.map { it.text })
        assertEquals(1_000L, line.startMillis)
        assertEquals(3_000L, line.endMillis)
    }

    // ── Enhanced LRC parsing ─────────────────────────────────────────────────

    @Test
    fun parse_enhancedLrc_wordTagsDriveTimingSpacingAndCjkText() {
        val document = LrcParser.parse(
            listOf(
                "[00:01.00]<00:01.00>Hel<00:01.25>lo <00:01.50>world",
                "[00:03.00]<00:03.00>你<00:03.40>好",
            ).joinToString("\n"),
            fallbackEndMillis = 5_000L,
        )

        assertEquals(2, document.lines.size)

        val first = document.lines[0]
        assertTrue(first.enhanced)
        assertTrue(first.hasWordTimings)
        assertEquals("Hello world", first.text)
        assertEquals(1_000L, first.startMillis)
        assertEquals(3_000L, first.endMillis)
        assertEquals(listOf("Hel", "lo", "world"), first.words.map { it.text })
        assertEquals(listOf(1_000L, 1_250L, 1_500L), first.words.map { it.startMillis })
        assertEquals(listOf(1_250L, 1_500L, 3_000L), first.words.map { it.endMillis })
        assertTrue(first.words.none { it.estimated })

        val second = document.lines[1]
        assertEquals("你好", second.text)
        assertEquals(listOf("你", "好"), second.words.map { it.text })
        assertEquals(3_000L, second.words[0].startMillis)
        assertEquals(3_400L, second.words[0].endMillis)
        assertEquals(3_400L, second.words[1].startMillis)
        assertEquals(5_000L, second.words[1].endMillis)
    }

    @Test
    fun parse_multipleEnhancedTimestampsShiftWordOffsetsPerOccurrence() {
        val document = LrcParser.parse(
            listOf(
                "[00:10.00][00:30.00]<00:10.00>Hello <00:10.50>world <00:11.00>",
                "[00:20.00]Bridge",
            ).joinToString("\n"),
        )

        assertEquals(3, document.lines.size)
        assertEquals(listOf("Hello world", "Bridge", "Hello world"), document.lines.map { it.text })
        assertEquals(listOf(10_000L, 20_000L, 30_000L), document.lines.map { it.startMillis })
        assertEquals(listOf(11_000L, 30_000L, 31_000L), document.lines.map { it.endMillis })
        assertEquals(listOf(true, false, true), document.lines.map { it.enhanced })

        val first = document.lines[0]
        assertEquals(listOf("Hello", "world"), first.words.map { it.text })
        assertEquals(listOf(10_000L, 10_500L), first.words.map { it.startMillis })
        assertEquals(listOf(10_500L, 11_000L), first.words.map { it.endMillis })

        val repeat = document.lines[2]
        assertEquals(listOf("Hello", "world"), repeat.words.map { it.text })
        assertEquals(listOf(30_000L, 30_500L), repeat.words.map { it.startMillis })
        assertEquals(listOf(30_500L, 31_000L), repeat.words.map { it.endMillis })
    }

    @Test
    fun parse_enhancedLrc_leadingUntaggedTextIsEstimatedAndTrailingTagEndsLine() {
        val document = LrcParser.parse(
            listOf(
                "[00:02.00]Oh <00:02.50>baby <00:03.00>",
                "[00:05.00]<00:05.00>Next <00:05.50>line <00:06.00>",
            ).joinToString("\n"),
        )

        val first = document.lines[0]
        assertTrue(first.enhanced)
        assertEquals("Oh baby", first.text)
        assertEquals(2_000L, first.startMillis)
        assertEquals(3_000L, first.endMillis)
        assertEquals(listOf("Oh", "baby"), first.words.map { it.text })
        assertEquals(listOf(true, false), first.words.map { it.estimated })
        assertEquals(listOf(2_000L, 2_500L), first.words.map { it.startMillis })
        assertEquals(listOf(2_500L, 3_000L), first.words.map { it.endMillis })

        val second = document.lines[1]
        assertEquals(5_000L, second.startMillis)
        assertEquals(6_000L, second.endMillis)
        assertEquals(listOf(5_000L, 5_500L), second.words.map { it.startMillis })
        assertEquals(listOf(5_500L, 6_000L), second.words.map { it.endMillis })
    }

    @Test
    fun parse_enhancedTrailingEndTag_closesLineLeavingGapBeforeNextLine() {
        val document = LrcParser.parse(
            listOf(
                "[00:01.00]<00:01.00>One <00:01.40>two <00:02.00>",
                "[00:05.00]Three",
            ).joinToString("\n"),
        )

        val first = document.lines[0]
        assertEquals(1_000L, first.startMillis)
        assertEquals(2_000L, first.endMillis)
        assertEquals(listOf("One", "two"), first.words.map { it.text })
        assertEquals(listOf(1_000L, 1_400L), first.words.map { it.startMillis })
        assertEquals(listOf(1_400L, 2_000L), first.words.map { it.endMillis })
        assertEquals(-1, document.lineIndexAt(3_000L))
        assertEquals(0, document.previousLineIndexAt(3_000L))
        assertEquals(1, document.nextLineIndexAt(3_000L))
    }

    @Test
    fun parse_enhancedTrailingTagWithNoSpaceAndColonFractionWorks() {
        val document = LrcParser.parse(
            listOf(
                "[00:01.00]<00:01.00>Hello<00:01:50>",
                "[00:02.00]Bye",
            ).joinToString("\n"),
        )

        val first = document.lines[0]
        assertEquals("Hello", first.text)
        assertEquals(1, first.words.size)
        assertEquals(1_000L, first.words.single().startMillis)
        assertEquals(1_500L, first.words.single().endMillis)
        assertEquals(1_000L, first.startMillis)
        assertEquals(1_500L, first.endMillis)
    }

    @Test
    fun parse_enhancedWordTagsOutOfBounds_areClampedAndMonotonic() {
        val document = LrcParser.parse(
            listOf(
                "[00:01.00]<00:01.00>A <00:05.00>B",
                "[00:02.00]Next",
            ).joinToString("\n"),
        )

        val line = document.lines[0]
        assertEquals(1_000L, line.startMillis)
        assertEquals(2_000L, line.endMillis)
        assertEquals(listOf(1_000L, 2_000L), line.words.map { it.startMillis })
        assertEquals(listOf(2_000L, 2_000L), line.words.map { it.endMillis })
        line.words.forEach { word ->
            assertTrue(word.startMillis in line.startMillis..line.endMillis)
            assertTrue(word.endMillis in word.startMillis..line.endMillis)
        }
    }

    @Test
    fun parse_enhancedEmptyOrTagOnlyContent_becomesGapMarkerNotLine() {
        val document = LrcParser.parse(
            listOf(
                "[00:01.00]One",
                "[00:03.00]<00:03.00><00:04.00>",
                "[00:05.00]Two",
            ).joinToString("\n"),
        )

        assertEquals(2, document.lines.size)
        assertEquals("One", document.lines[0].text)
        assertEquals(1_000L, document.lines[0].startMillis)
        assertEquals(3_000L, document.lines[0].endMillis)
        assertEquals("Two", document.lines[1].text)
        assertEquals(5_000L, document.lines[1].startMillis)
        assertEquals(-1, document.lineIndexAt(4_000L))
    }

    // ── Gap markers, BOM/CRLF, malformed input ────────────────────────────────

    @Test
    fun parse_blankTimedLinesActAsGapMarkersButAreNotEmitted() {
        val document = LrcParser.parse(
            listOf(
                "[00:01.00]One",
                "[00:03.00]",
                "[00:05.00]Two",
                "[00:08.00]",
            ).joinToString("\n"),
        )

        assertEquals(2, document.lines.size)
        assertEquals("One", document.lines[0].text)
        assertEquals(1_000L, document.lines[0].startMillis)
        assertEquals(3_000L, document.lines[0].endMillis)
        assertEquals("Two", document.lines[1].text)
        assertEquals(5_000L, document.lines[1].startMillis)
        assertEquals(8_000L, document.lines[1].endMillis)
        assertEquals(8_000L, document.durationMillis)
    }

    @Test
    fun parse_bomCrlfUntimedLinesAndMalformedTagsAreHandledGracefully() {
        val raw = listOf(
            "\uFEFF[ti:CRLF Song]",
            "[ar:Aura]",
            "Untimed intro line",
            "[00:99.00]Invalid timestamp",
            "[00:02.00]  Hello    world  ",
            "[xx:keep]",
            "[offset:not-a-number]",
            "[length:bad]",
            "[00:03.00]<bad>Heart <00:03.50>beat",
        ).joinToString("\r\n")

        val document = LrcParser.parse(raw)

        assertEquals("CRLF Song", document.metadata.title)
        assertEquals("Aura", document.metadata.artist)
        assertEquals(0L, document.metadata.offsetMillis)
        assertNull(document.metadata.lengthMillis)
        assertEquals("keep", document.metadata.extra["xx"])
        assertFalse(document.metadata.extra.containsKey("00"))
        assertFalse(document.metadata.extra.containsKey("ti"))

        assertEquals(2, document.lines.size)
        val first = document.lines[0]
        assertEquals("Hello world", first.text)
        assertEquals(2_000L, first.startMillis)
        assertEquals(3_000L, first.endMillis)
        assertFalse(first.enhanced)
        assertEquals(listOf("Hello", "world"), first.words.map { it.text })

        val second = document.lines[1]
        assertTrue(second.enhanced)
        assertEquals("<bad>Heart beat", second.text)
        assertEquals(3_000L, second.startMillis)
        assertEquals(8_000L, second.endMillis)
        assertEquals(listOf("<bad>Heart", "beat"), second.words.map { it.text })
        assertEquals(listOf(true, false), second.words.map { it.estimated })
        assertEquals(listOf(3_000L, 3_500L), second.words.map { it.startMillis })
        assertEquals(listOf(3_500L, 8_000L), second.words.map { it.endMillis })
    }

    @Test
    fun parse_emptyWhitespaceAndMetadataOnlyDocuments() {
        val empty = LrcParser.parse("")
        assertEquals(LrcDocument.EMPTY, empty)
        assertTrue(LrcParser.parse("   \n\t\n").lines.isEmpty())
        assertEquals(-1, empty.lineIndexAt(1_000L))
        assertEquals(-1, empty.previousLineIndexAt(1_000L))
        assertEquals(-1, empty.nextLineIndexAt(1_000L))

        val metaOnly = LrcParser.parse(
            listOf(
                "[ti:Only Tags]",
                "[length:01:05.50]",
                "[offset:-250]",
            ).joinToString("\n"),
        )
        assertTrue(metaOnly.lines.isEmpty())
        assertEquals("Only Tags", metaOnly.title)
        assertEquals(65_500L, metaOnly.durationMillis)
        assertEquals(-250L, metaOnly.metadata.offsetMillis)
        assertNull(metaOnly.lineAt(1_000L))
    }

    // ── Document lookup helpers ──────────────────────────────────────────────

    @Test
    fun document_lookupHandlesBeforeDuringGapAndAfterBoundaries() {
        val document = LrcParser.parse(
            listOf(
                "[00:01.00]One",
                "[00:03.00]",
                "[00:05.00]Two",
                "[00:08.00]",
            ).joinToString("\n"),
        )

        // Before the first line.
        assertEquals(-1, document.lineIndexAt(-500L))
        assertEquals(-1, document.lineIndexAt(0L))
        assertEquals(-1, document.lineIndexAt(999L))
        assertEquals(-1, document.previousLineIndexAt(0L))
        assertEquals(0, document.nextLineIndexAt(0L))
        assertNull(document.lineAt(0L))

        // Start of first line (inclusive).
        assertEquals(0, document.lineIndexAt(1_000L))
        assertEquals(-1, document.previousLineIndexAt(1_000L))
        assertEquals(1, document.nextLineIndexAt(1_000L))
        assertEquals("One", document.lineAt(1_000L)?.text)

        // Last millisecond of first line.
        assertEquals(0, document.lineIndexAt(2_999L))
        assertEquals(-1, document.previousLineIndexAt(2_999L))
        assertEquals(1, document.nextLineIndexAt(2_999L))

        // First line end is exclusive; gap until second line.
        assertEquals(-1, document.lineIndexAt(3_000L))
        assertEquals(0, document.previousLineIndexAt(3_000L))
        assertEquals(1, document.nextLineIndexAt(3_000L))
        assertEquals(-1, document.lineIndexAt(4_999L))
        assertEquals(0, document.previousLineIndexAt(4_999L))
        assertEquals(1, document.nextLineIndexAt(4_999L))

        // Second line live.
        assertEquals(1, document.lineIndexAt(5_000L))
        assertEquals(0, document.previousLineIndexAt(5_000L))
        assertEquals(-1, document.nextLineIndexAt(5_000L))
        assertEquals(1, document.lineIndexAt(7_999L))

        // After the final line.
        assertEquals(-1, document.lineIndexAt(8_000L))
        assertEquals(1, document.previousLineIndexAt(8_000L))
        assertEquals(-1, document.nextLineIndexAt(8_000L))
        assertEquals(-1, document.lineIndexAt(99_999L))
        assertEquals(1, document.previousLineIndexAt(99_999L))
        assertEquals(-1, document.nextLineIndexAt(99_999L))
    }

    @Test
    fun lyricWordAndLine_progressAndActiveBoundaries() {
        val word = LyricWord("hello", startMillis = 1_000L, endMillis = 2_000L)
        assertEquals(1_000L, word.durationMillis)
        assertFalse(word.isActiveAt(999L))
        assertTrue(word.isActiveAt(1_000L))
        assertTrue(word.isActiveAt(1_999L))
        assertFalse(word.isActiveAt(2_000L))
        assertEquals(0f, word.progressAt(500L), 0f)
        assertEquals(0f, word.progressAt(1_000L), 0f)
        assertEquals(0.5f, word.progressAt(1_500L), 0f)
        assertEquals(1f, word.progressAt(2_000L), 0f)

        val zeroWord = LyricWord("zero", 1_000L, 1_000L)
        assertEquals(0L, zeroWord.durationMillis)
        assertFalse(zeroWord.isActiveAt(1_000L))
        assertEquals(0f, zeroWord.progressAt(999L), 0f)
        assertEquals(1f, zeroWord.progressAt(1_000L), 0f)

        val line = LyricLine(2_000L, 4_000L, "Hi", listOf(word.copy(startMillis = 2_000L, endMillis = 4_000L)))
        assertFalse(line.isActiveAt(1_999L))
        assertTrue(line.isActiveAt(2_000L))
        assertTrue(line.isActiveAt(3_999L))
        assertFalse(line.isActiveAt(4_000L))
        assertEquals(0.25f, line.progressAt(2_500L), 0f)
        assertEquals(1f, line.progressAt(9_000L), 0f)
    }

    // ── Engine initial state & ribbon window ─────────────────────────────────

    @Test
    fun initialState_exposesUpcomingLyricAndDefaults() {
        val engine = engine()
        val state = engine.current

        assertEquals("Neon Sky", state.title)
        assertEquals("Aura", state.artist)
        assertFalse(state.isPlaying)
        assertEquals(0L, state.positionMillis)
        assertEquals(12_000L, state.durationMillis)
        assertEquals(0L, state.revision)
        assertEquals(1_000L, state.updatedAtMillis)
        assertEquals(SpatialKaraokeEngine.DEFAULT_VOCAL_CUT, state.vocalCut, 0f)
        assertEquals(1f, state.vocalCut, 0f)
        assertEquals(0, state.keyTransposeSemitones)
        assertTrue(state.pitchGuide.isEmpty())
        assertNull(state.pitchGuideBar)
        assertNull(state.targetPitchBar)
        assertEquals(3, state.lines.size)

        assertNull(state.previous)
        assertNull(state.current)
        assertNull(state.currentLineIndex)
        assertNull(state.ribbon.activeWordIndex)
        assertEquals(0f, state.wordProgress, 0f)
        assertEquals(0f, state.lineProgress, 0f)

        val next = requireNotNull(state.next)
        assertEquals(0, next.lineIndex)
        assertEquals(KaraokeRibbonSlot.NEXT, next.slot)
        assertEquals("We are the stars", next.text)
        assertTrue(next.isNext)
        assertFalse(next.isCurrent)
        assertTrue(next.enhanced)
        assertEquals(4, next.words.size)
        assertTrue(next.words.all { it.progress == 0f && !it.active && !it.complete })
        assertNull(next.activeWordIndex)
        assertEquals(0f, next.wordProgress, 0f)
        assertEquals(0f, next.progress, 0f)
        assertEquals(listOf(next), state.ribbon.visibleLines)
        assertEquals(state, engine.state.value)
        assertSame(engine.current, engine.state.value)
    }

    @Test
    fun ribbon_atFirstLineStart_hasCurrentAndNextWithSpatialStyle() {
        val engine = engine()
        val state = engine.seekTo(1_000L)

        assertNull(state.previous)
        val current = requireNotNull(state.current)
        val next = requireNotNull(state.next)

        assertEquals(0, state.currentLineIndex)
        assertEquals(0, current.lineIndex)
        assertEquals(KaraokeRibbonSlot.CURRENT, current.slot)
        assertTrue(current.isCurrent)
        assertEquals("We are the stars", current.text)
        assertEquals(1_000L, current.startMillis)
        assertEquals(3_000L, current.endMillis)
        assertEquals(4, current.words.size)
        assertEquals(listOf("We", "are", "the", "stars"), current.words.map { it.text })
        assertEquals(listOf(1_000L, 1_500L, 2_000L, 2_500L), current.words.map { it.startMillis })
        assertEquals(listOf(1_500L, 2_000L, 2_500L, 3_000L), current.words.map { it.endMillis })
        assertEquals(0, current.activeWordIndex)
        assertEquals(0, state.ribbon.activeWordIndex)
        assertEquals(0f, current.wordProgress, 0f)
        assertEquals(0f, current.progress, 0f)
        assertEquals(0f, state.wordProgress, 0f)
        assertEquals(0f, state.lineProgress, 0f)
        assertTrue(current.words[0].active)
        assertTrue(current.words.drop(1).none { it.active })
        assertTrue(current.words.all { it.progress == 0f })
        assertTrue(current.enhanced)

        assertEquals(1, next.lineIndex)
        assertEquals("Shining bright", next.text)
        assertEquals(KaraokeRibbonSlot.NEXT, next.slot)
        assertTrue(next.words.none { it.active })
        assertTrue(next.words.all { it.progress == 0f })

        assertAnchor(RibbonAnchor(0f, 0f, -2f), current.anchor)
        assertEquals(1f, current.widthScale, 0f)
        assertEquals(1f, current.opacity, 0f)
        assertEquals(16f, current.curvatureDeg, 0f)

        assertAnchor(RibbonAnchor(0f, -0.26f, -2.18f), next.anchor)
        assertEquals(0.84f, next.widthScale, 0f)
        assertEquals(0.48f, next.opacity, 0f)
        assertEquals(10f, next.curvatureDeg, 0f)

        assertEquals(listOf(current, next), state.ribbon.visibleLines)
    }

    @Test
    fun ribbon_midWord_computesWordAndLineProgressAndBoundaries() {
        val engine = engine()

        engine.seekTo(1_750L)
        val state = engine.current
        val current = requireCurrent(engine)
        assertEquals(1, current.activeWordIndex)
        assertEquals(1, state.ribbon.activeWordIndex)
        assertFalse(current.words[0].active)
        assertTrue(current.words[1].active)
        assertFalse(current.words[2].active)
        assertEquals("are", current.words[1].text)
        assertEquals(1f, current.words[0].progress, 0f)
        assertEquals(0.5f, current.words[1].progress, 0.0001f)
        assertEquals(0f, current.words[2].progress, 0f)
        assertEquals(0f, current.words[3].progress, 0f)
        assertTrue(current.words[0].complete)
        assertFalse(current.words[1].complete)
        assertEquals(0.5f, current.wordProgress, 0.0001f)
        assertEquals(0.5f, state.wordProgress, 0.0001f)
        assertEquals(0.375f, current.progress, 0.0001f)
        assertEquals(0.375f, state.lineProgress, 0.0001f)
        assertEquals(0.375f, state.ribbon.lineProgress, 0.0001f)
        assertEquals(0.5f, state.ribbon.wordProgress, 0.0001f)
        assertNull(state.previous)
        assertEquals(1, state.next?.lineIndex)

        // Exact word boundary: completed word is 1, newly active word starts at 0.
        engine.seekTo(2_500L)
        val boundary = requireCurrent(engine)
        assertEquals(3, boundary.activeWordIndex)
        assertEquals("stars", boundary.words[3].text)
        assertTrue(boundary.words[3].active)
        assertEquals(1f, boundary.words[2].progress, 0f)
        assertEquals(0f, boundary.words[3].progress, 0f)
        assertEquals(0.75f, boundary.progress, 0.0001f)
        assertEquals(0f, boundary.wordProgress, 0f)

        engine.seekTo(2_999L)
        val nearEnd = requireCurrent(engine)
        assertEquals(3, nearEnd.activeWordIndex)
        assertEquals(0.998f, nearEnd.words[3].progress, 0.0001f)
        assertEquals(0.9995f, nearEnd.progress, 0.0001f)
    }

    @Test
    fun ribbon_gap_keepsPreviousCompleteAndNextUpcomingWithNullCurrent() {
        val engine = engine()
        val state = engine.seekTo(3_000L)

        assertNull(state.current)
        assertNull(state.currentLineIndex)
        assertNull(state.ribbon.activeWordIndex)
        assertEquals(0f, state.wordProgress, 0f)
        assertEquals(0f, state.lineProgress, 0f)

        val previous = requireNotNull(state.previous)
        assertEquals(0, previous.lineIndex)
        assertEquals(KaraokeRibbonSlot.PREVIOUS, previous.slot)
        assertTrue(previous.isPrevious)
        assertEquals("We are the stars", previous.text)
        assertTrue(previous.words.all { it.progress == 1f && it.complete && !it.active })
        assertNull(previous.activeWordIndex)
        assertEquals(1f, previous.wordProgress, 0f)
        assertEquals(1f, previous.progress, 0f)
        assertAnchor(RibbonAnchor(0f, 0.26f, -2.18f), previous.anchor)
        assertEquals(0.84f, previous.widthScale, 0f)
        assertEquals(0.48f, previous.opacity, 0f)
        assertEquals(10f, previous.curvatureDeg, 0f)

        val next = requireNotNull(state.next)
        assertEquals(1, next.lineIndex)
        assertEquals(KaraokeRibbonSlot.NEXT, next.slot)
        assertEquals("Shining bright", next.text)
        assertTrue(next.words.all { it.progress == 0f && !it.active })
        assertNull(next.activeWordIndex)
        assertEquals(0f, next.wordProgress, 0f)
        assertEquals(0f, next.progress, 0f)
        assertAnchor(RibbonAnchor(0f, -0.26f, -2.18f), next.anchor)

        assertEquals(listOf(previous, next), state.ribbon.visibleLines)
        assertEquals("previous", previous.slot.label)
    }

    @Test
    fun ribbon_tripleWindowMidTrack_showsAllThreeSlots() {
        val engine = engine()
        val state = engine.seekTo(5_500L)

        val previous = requireNotNull(state.previous)
        val current = requireNotNull(state.current)
        val next = requireNotNull(state.next)

        assertEquals(0, previous.lineIndex)
        assertEquals(1, current.lineIndex)
        assertEquals(2, next.lineIndex)
        assertEquals(1, state.currentLineIndex)
        assertEquals(listOf("We are the stars", "Shining bright", "Tonight"), listOf(previous.text, current.text, next.text))

        assertTrue(previous.words.all { it.progress == 1f })
        assertFalse(previous.words.any { it.active })
        assertNull(previous.activeWordIndex)
        assertEquals(1f, previous.wordProgress, 0f)
        assertEquals(1f, previous.progress, 0f)

        assertEquals(1, current.activeWordIndex)
        assertEquals(listOf("Shining", "bright"), current.words.map { it.text })
        assertEquals(1f, current.words[0].progress, 0f)
        assertEquals(0.5f, current.words[1].progress, 0.0001f)
        assertTrue(current.words[1].active)
        assertEquals(0.5f, current.wordProgress, 0.0001f)
        assertEquals(0.75f, current.progress, 0.0001f)
        assertEquals(0.5f, state.wordProgress, 0.0001f)
        assertEquals(0.75f, state.lineProgress, 0.0001f)

        assertTrue(next.words.all { it.progress == 0f && !it.active })
        assertNull(next.activeWordIndex)
        assertEquals(0f, next.wordProgress, 0f)
        assertEquals(0f, next.progress, 0f)

        assertAnchor(RibbonAnchor(0f, 0f, -2f), current.anchor)
        assertAnchor(RibbonAnchor(0f, 0.26f, -2.18f), previous.anchor)
        assertAnchor(RibbonAnchor(0f, -0.26f, -2.18f), next.anchor)
        assertEquals(listOf(previous, current, next), state.ribbon.visibleLines)
    }

    @Test
    fun ribbon_gapAndLastLineAndPostRoll_publishExpectedWindow() {
        val engine = engine()

        // Gap between second and third line.
        val gap = engine.seekTo(6_000L)
        assertNull(gap.current)
        assertEquals(1, gap.previous?.lineIndex)
        assertEquals(2, gap.next?.lineIndex)
        assertEquals(1f, gap.previous?.wordProgress ?: -1f, 0f)
        assertEquals(0f, gap.next?.wordProgress ?: -1f, 0f)

        // Last line sounding: no next row.
        val last = engine.seekTo(7_250L)
        val current = requireNotNull(last.current)
        assertNull(last.next)
        assertEquals(1, last.previous?.lineIndex)
        assertEquals(2, current.lineIndex)
        assertEquals("Tonight", current.text)
        assertEquals(1, current.words.size)
        assertEquals(0, current.activeWordIndex)
        assertEquals(0.25f, current.words.single().progress, 0.0001f)
        assertEquals(0.25f, current.wordProgress, 0.0001f)
        assertEquals(0.25f, current.progress, 0.0001f)
        assertEquals(0.25f, last.wordProgress, 0.0001f)

        // After the last line (before track end and at track end): post-roll.
        listOf(8_000L, 10_000L, 12_000L).forEach { position ->
            val post = engine.seekTo(position)
            assertNull(post.current)
            val previous = requireNotNull(post.previous)
            assertNull(post.next)
            assertEquals(2, previous.lineIndex)
            assertEquals("Tonight", previous.text)
            assertTrue(previous.words.all { it.progress == 1f && it.complete })
            assertNull(previous.activeWordIndex)
            assertEquals(1f, previous.wordProgress, 0f)
            assertEquals(1f, previous.progress, 0f)
            assertEquals(0f, post.wordProgress, 0f)
            assertEquals(0f, post.lineProgress, 0f)
            assertEquals(listOf(previous), post.ribbon.visibleLines)
        }
    }

    @Test
    fun ribbon_plainLrc_synthesizesEstimatedWordsAndProgress() {
        val engine = SpatialKaraokeEngine(
            initialLrc = "[00:00.00]A B C D",
            initialDurationMillis = 4_000L,
            clock = mockClock,
        )
        val atStart = requireCurrent(engine)
        assertFalse(atStart.enhanced)
        assertEquals(listOf("A", "B", "C", "D"), atStart.words.map { it.text })
        assertTrue(atStart.words.all { it.estimated })
        assertTrue(atStart.words.all { it.progress == 0f })
        assertEquals(0, atStart.activeWordIndex)
        assertEquals(0f, atStart.wordProgress, 0f)
        assertNull(engine.current.previous)
        assertNull(engine.current.next)

        engine.seekTo(500L)
        val firstWord = requireCurrent(engine)
        assertEquals(0, firstWord.activeWordIndex)
        assertEquals(0.5f, firstWord.words[0].progress, 0.0001f)
        assertEquals(0f, firstWord.words[1].progress, 0f)
        assertEquals(0.5f, firstWord.wordProgress, 0.0001f)
        assertEquals(0.5f, engine.current.wordProgress, 0.0001f)
        assertEquals(0.125f, firstWord.progress, 0.0001f)

        engine.seekTo(1_500L)
        val secondWord = requireCurrent(engine)
        assertEquals(1, secondWord.activeWordIndex)
        assertTrue(secondWord.words[1].active)
        assertEquals(1f, secondWord.words[0].progress, 0f)
        assertEquals(0.5f, secondWord.words[1].progress, 0.0001f)
        assertEquals(0f, secondWord.words[2].progress, 0f)
        assertEquals(0.375f, secondWord.progress, 0.0001f)

        engine.seekTo(3_999L)
        val nearEnd = requireCurrent(engine)
        assertEquals(3, nearEnd.activeWordIndex)
        assertEquals(0.999f, nearEnd.words[3].progress, 0.0001f)
        assertEquals(0.99975f, nearEnd.progress, 0.0001f)

        val afterEnd = engine.seekTo(4_000L)
        assertNull(afterEnd.current)
        assertEquals(0, afterEnd.previous?.lineIndex)
        assertEquals(1f, afterEnd.previous?.progress ?: -1f, 0f)
        assertNull(afterEnd.next)
    }

    @Test
    fun emptyLyrics_publishesEmptyRibbonAndZeroDuration() {
        val engine = SpatialKaraokeEngine(clock = mockClock)
        val state = engine.current

        assertTrue(state.document.lines.isEmpty())
        assertTrue(state.ribbon.isEmpty)
        assertTrue(state.ribbon.visibleLines.isEmpty())
        assertNull(state.previous)
        assertNull(state.current)
        assertNull(state.next)
        assertNull(state.currentLineIndex)
        assertNull(state.pitchGuideBar)
        assertEquals(0L, state.durationMillis)
        assertEquals(0L, state.positionMillis)

        val sought = engine.seekTo(5_000L)
        assertEquals(0L, sought.positionMillis)
        assertTrue(sought.ribbon.isEmpty)
        assertNull(sought.current)
    }

    @Test
    fun ribbon_customSpatialStyle_drivesAnchorsScaleOpacityAndCurvature() {
        val style = RibbonSpatialStyle(
            distanceMeters = 3f,
            rowSpacingMeters = 0.4f,
            contextDepthStepMeters = 0.5f,
            currentCurvatureDeg = 30f,
            contextCurvatureDeg = 20f,
            contextScale = 0.7f,
            contextOpacity = 0.3f,
        )
        val engine = SpatialKaraokeEngine(
            initialLrc = karaokeLrc,
            initialDurationMillis = 12_000L,
            spatialStyle = style,
            clock = mockClock,
        )
        val state = engine.seekTo(5_500L)
        val previous = requireNotNull(state.previous)
        val current = requireNotNull(state.current)
        val next = requireNotNull(state.next)

        assertAnchor(RibbonAnchor(0f, 0f, -3f), current.anchor)
        assertAnchor(RibbonAnchor(0f, 0.4f, -3.5f), previous.anchor)
        assertAnchor(RibbonAnchor(0f, -0.4f, -3.5f), next.anchor)

        assertEquals(1f, current.widthScale, 0f)
        assertEquals(1f, current.opacity, 0f)
        assertEquals(30f, current.curvatureDeg, 0f)
        listOf(previous, next).forEach { row ->
            assertEquals(0.7f, row.widthScale, 0f)
            assertEquals(0.3f, row.opacity, 0f)
            assertEquals(20f, row.curvatureDeg, 0f)
        }
        assertEquals(style, engine.spatialStyle)
    }

    @Test
    fun ribbonSpatialStyle_rejectsInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(distanceMeters = 0f) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(distanceMeters = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(distanceMeters = Float.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(rowSpacingMeters = -0.1f) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(contextDepthStepMeters = -1f) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(currentCurvatureDeg = -1f) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(contextCurvatureDeg = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(contextScale = 0f) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(contextOpacity = 1.2f) }
        assertThrows(IllegalArgumentException::class.java) { RibbonSpatialStyle(contextOpacity = Float.NaN) }
    }

    // ── Transport & lifecycle ────────────────────────────────────────────────

    @Test
    fun transport_playPauseToggleAndAdvanceUpdateRibbonAndRevision() {
        var now = 1_000L
        val engine = SpatialKaraokeEngine(
            initialLrc = karaokeLrc,
            initialDurationMillis = 12_000L,
            clock = { now },
        )

        val playing = engine.play()
        assertTrue(playing.isPlaying)
        assertEquals(1L, playing.revision)
        assertTrue(engine.current.isPlaying)

        now = 1_100L
        val early = engine.advanceBy(750L)
        assertEquals(750L, early.positionMillis)
        assertTrue(early.isPlaying)
        assertEquals(2L, early.revision)
        assertEquals(1_100L, early.updatedAtMillis)
        assertNull(early.current)
        assertEquals(0, early.next?.lineIndex)
        assertNull(early.previous)

        now = 2_000L
        val mid = engine.advanceBy(1_000L)
        assertEquals(1_750L, mid.positionMillis)
        assertTrue(mid.isPlaying)
        assertEquals(3L, mid.revision)
        assertEquals(2_000L, mid.updatedAtMillis)
        assertEquals(0, mid.currentLineIndex)
        assertEquals(0.375f, mid.lineProgress, 0.0001f)
        assertEquals(0.5f, mid.wordProgress, 0.0001f)

        val paused = engine.pause()
        assertFalse(paused.isPlaying)
        assertEquals(1_750L, paused.positionMillis)
        assertEquals(4L, paused.revision)

        // Advancing while paused still moves the transport clock (render-thread tick).
        val pausedAdvance = engine.advanceBy(250L)
        assertEquals(2_000L, pausedAdvance.positionMillis)
        assertFalse(pausedAdvance.isPlaying)
        assertEquals(0, pausedAdvance.currentLineIndex)

        assertTrue(engine.togglePlayback().isPlaying)
        assertFalse(engine.togglePlayback().isPlaying)
    }

    @Test
    fun transport_seekMethodsClampAndSaturate() {
        val engine = engine()

        assertEquals(0L, engine.seekTo(-100L).positionMillis)
        assertEquals(12_000L, engine.seekTo(999_999L).positionMillis)
        assertEquals(10_000L, engine.seekTo(10_000L).positionMillis)
        assertEquals(8_000L, engine.seekBy(-2_000L).positionMillis)
        assertEquals(0L, engine.seekBy(Long.MIN_VALUE).positionMillis)
        assertEquals(12_000L, engine.seekBy(Long.MAX_VALUE).positionMillis)

        assertEquals(1_500L, engine.seekToSeconds(1.5).positionMillis)
        assertEquals(0L, engine.seekToSeconds(-3.0).positionMillis)
        assertEquals(0L, engine.seekToSeconds(Double.NaN).positionMillis)
        assertEquals(0L, engine.seekToSeconds(Double.POSITIVE_INFINITY).positionMillis)
        assertEquals(12_000L, engine.seekToSeconds(12.5).positionMillis)
        assertEquals(4_000L, engine.seekToSeconds(4.0).positionMillis)
        assertEquals(4_000L, engine.seekBy(0L).positionMillis)

        engine.seekTo(4_000L)
        assertEquals(0L, engine.restart().positionMillis)
        assertEquals(0, engine.current.next?.lineIndex)
        assertNull(engine.current.current)
    }

    @Test
    fun transport_advanceReachingEndAutoPauses() {
        val engine = engine()
        engine.play()
        engine.seekTo(11_500L)

        val end = engine.advanceBy(1_000L)
        assertEquals(12_000L, end.positionMillis)
        assertFalse(end.isPlaying)
        assertNull(end.current)
        assertEquals(2, end.previous?.lineIndex)
        assertNull(end.next)

        engine.play()
        assertTrue(engine.current.isPlaying)
        val stillEnd = engine.advanceBy(10L)
        assertEquals(12_000L, stillEnd.positionMillis)
        assertFalse(stillEnd.isPlaying)

        // Oversized positive delta saturates at the end without overflow.
        engine.play()
        engine.seekTo(0L)
        val jumped = engine.advanceBy(Long.MAX_VALUE)
        assertEquals(12_000L, jumped.positionMillis)
        assertFalse(jumped.isPlaying)
    }

    @Test
    fun transport_advanceIgnoresNonPositiveAndSupportsSeconds() {
        val engine = engine()
        engine.seekTo(5_000L)
        val before = engine.current

        assertSame(before, engine.advanceBy(0L))
        assertSame(before, engine.advanceBy(-100L))
        assertSame(before, engine.advanceBySeconds(0.0))
        assertSame(before, engine.advanceBySeconds(-1.5))
        assertSame(before, engine.advanceBySeconds(Double.NaN))
        assertSame(before, engine.advanceBySeconds(Double.POSITIVE_INFINITY))
        assertEquals(before, engine.current)

        val advanced = engine.advanceBySeconds(0.25)
        assertEquals(5_250L, advanced.positionMillis)
        assertEquals(1L, before.revision)
        assertEquals(2L, advanced.revision)

        val subMillisecond = engine.advanceBySeconds(0.0001)
        assertEquals(5_251L, subMillisecond.positionMillis)
        assertEquals(3L, subMillisecond.revision)
    }

    @Test
    fun loadLyrics_resetsTransportAndGuideButKeepsAudioPreferences() {
        val oldGuide = listOf(PitchGuideNote(1_000L, 2_000L, 60, "old"))
        val engine = SpatialKaraokeEngine(
            initialLrc = karaokeLrc,
            initialDurationMillis = 12_000L,
            initialPitchGuide = oldGuide,
            initialKeyTranspose = 3,
            initialVocalCut = 0.4f,
            clock = mockClock,
        )
        engine.seekTo(5_500L)
        engine.play()
        val beforeRevision = engine.current.revision

        val newLrc = listOf(
            "[ti:New Song]",
            "[length:00:05.00]",
            "[00:01.00]Fresh line",
        ).joinToString("\n")
        val loaded = engine.loadLyrics(newLrc, durationMillis = null, autoplay = true)

        assertEquals("New Song", loaded.title)
        assertEquals(0L, loaded.positionMillis)
        assertTrue(loaded.isPlaying)
        assertEquals(3, loaded.keyTransposeSemitones)
        assertEquals(0.4f, loaded.vocalCut, 0f)
        assertTrue(loaded.pitchGuide.isEmpty())
        assertNull(loaded.pitchGuideBar)
        assertEquals(5_000L, loaded.durationMillis)
        assertNull(loaded.previous)
        assertNull(loaded.current)
        assertEquals("Fresh line", loaded.next?.text)
        assertEquals(beforeRevision + 1L, loaded.revision)
        assertEquals(1, loaded.lines.size)

        // load() alias with explicit duration larger than file metadata.
        val aliasLoaded = engine.load(
            "[ti:Alias]\n[00:00.00]Alias line",
            durationMillis = 8_000L,
            autoplay = false,
        )
        assertEquals("Alias", aliasLoaded.title)
        assertEquals(8_000L, aliasLoaded.durationMillis)
        assertFalse(aliasLoaded.isPlaying)
        assertEquals("Alias line", aliasLoaded.current?.text)
        assertNull(aliasLoaded.next)

        // loadLrc() alias accepts a fresh pitch guide.
        val guide = listOf(PitchGuideNote(0L, 1_000L, 62, "Re"))
        val guideLoaded = engine.loadLrc(
            "[00:00.00]Guided",
            durationMillis = 2_000L,
            autoplay = false,
            pitchGuide = guide,
        )
        assertEquals(2_000L, guideLoaded.durationMillis)
        assertEquals(1, guideLoaded.pitchGuide.size)
        assertEquals(62, guideLoaded.pitchGuide.single().midiNote)
        assertEquals(3, guideLoaded.keyTransposeSemitones)
        // Transposition preference persists across loads: 62 + 3 = 65.
        assertEquals(62, guideLoaded.pitchGuideBar?.baseMidiNote)
        assertEquals(65, guideLoaded.pitchGuideBar?.midiNote)
        assertEquals("Guided", guideLoaded.current?.text)
    }

    @Test
    fun loadDocument_acceptsPreparsedDocumentAndRecomputesRibbonAtZero() {
        val document = LrcParser.parse("[ti:Preparsed]\n[00:00.00]Loaded now", fallbackEndMillis = 4_000L)
        val engine = engine()
        engine.seekTo(5_500L)

        val loaded = engine.loadDocument(document, durationMillis = 6_000L, autoplay = true)

        assertEquals("Preparsed", loaded.title)
        assertEquals(6_000L, loaded.durationMillis)
        assertEquals(0L, loaded.positionMillis)
        assertTrue(loaded.isPlaying)
        assertEquals("Loaded now", loaded.current?.text)
        assertEquals(2, loaded.current?.words?.size)
        assertNull(loaded.previous)
        assertNull(loaded.next)
    }

    @Test
    fun stateCallbacksAndRevisionAdvanceOnEveryMutation() {
        var now = 100L
        val observed = mutableListOf<KaraokeState>()
        val engine = SpatialKaraokeEngine(
            initialLrc = karaokeLrc,
            initialDurationMillis = 12_000L,
            clock = { now },
            onStateChanged = { observed += it },
        )

        assertEquals(0L, engine.current.revision)
        assertEquals(100L, engine.current.updatedAtMillis)
        assertTrue(observed.isEmpty())

        now = 200L
        val played = engine.play()
        assertEquals(1L, played.revision)
        assertEquals(200L, played.updatedAtMillis)
        assertEquals(1, observed.size)
        assertEquals(played, observed.last())
        assertEquals(played, engine.state.value)

        now = 300L
        engine.seekTo(1_750L)
        now = 400L
        engine.setKeyTranspose(2)
        now = 500L
        engine.setPitchGuide(listOf(PitchGuideNote(1_000L, 2_000L, 60)))
        now = 600L
        engine.setVocalCut(0.5f)

        assertEquals(5, observed.size)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), observed.map { it.revision })
        assertEquals(listOf(200L, 300L, 400L, 500L, 600L), observed.map { it.updatedAtMillis })
        assertEquals(engine.current, observed.last())

        // Ignored non-positive advance neither mutates nor notifies.
        val snapshot = engine.current
        assertSame(snapshot, engine.advanceBy(0L))
        assertEquals(5, observed.size)
    }

    // ── Key transpose & pitch guide ──────────────────────────────────────────

    @Test
    fun pitchGuide_explicitNotes_areTransposedAndProgressed() {
        val engine = SpatialKaraokeEngine(
            initialLrc = pitchLrc,
            initialDurationMillis = 6_000L,
            initialPitchGuide = listOf(
                PitchGuideNote(2_500L, 4_000L, 69, "La"),
                PitchGuideNote(1_000L, 2_500L, 60, " Do "),
                PitchGuideNote(5_000L, 5_000L, 62, "bad"),
            ),
            clock = mockClock,
        )

        assertEquals(2, engine.current.pitchGuide.size)
        assertEquals(listOf("Do", "La"), engine.current.pitchGuide.map { it.label })
        assertNull(engine.current.pitchGuideBar)

        engine.seekTo(1_500L)
        val baseBar = requireBar(engine)
        assertEquals(60, baseBar.midiNote)
        assertEquals(60, baseBar.baseMidiNote)
        assertEquals(0, baseBar.transposeSemitones)
        assertEquals("C4", baseBar.noteName)
        assertEquals(261.6256, baseBar.frequencyHz, 0.001)
        assertEquals(0.5f, baseBar.normalizedPitch, 0.0001f)
        assertEquals(1_000L, baseBar.startMillis)
        assertEquals(2_500L, baseBar.endMillis)
        assertEquals(1f / 3f, baseBar.progress, 0.0001f)
        assertEquals("Do", baseBar.label)
        assertFalse(baseBar.synthesized)
        assertEquals(baseBar, engine.current.targetPitchBar)

        engine.setKeyTranspose(2)
        val upBar = requireBar(engine)
        assertEquals(62, upBar.midiNote)
        assertEquals(60, upBar.baseMidiNote)
        assertEquals(2, upBar.transposeSemitones)
        assertEquals("D4", upBar.noteName)
        assertEquals(293.6648, upBar.frequencyHz, 0.001)
        assertEquals(26f / 48f, upBar.normalizedPitch, 0.0001f)
        assertEquals(1f / 3f, upBar.progress, 0.0001f)
        assertEquals("Do", upBar.label)
        assertFalse(upBar.synthesized)

        engine.seekTo(2_500L)
        val secondNote = requireBar(engine)
        assertEquals(69, secondNote.baseMidiNote)
        assertEquals(71, secondNote.midiNote)
        assertEquals("B4", secondNote.noteName)
        assertEquals(493.8833, secondNote.frequencyHz, 0.001)
        assertEquals(35f / 48f, secondNote.normalizedPitch, 0.0001f)
        assertEquals(0f, secondNote.progress, 0f)
        assertEquals("La", secondNote.label)
        assertEquals(2_500L, secondNote.startMillis)
        assertEquals(4_000L, secondNote.endMillis)

        engine.seekTo(3_000L)
        assertEquals(1f / 3f, requireBar(engine).progress, 0.0001f)
        engine.seekTo(3_999L)
        assertEquals(1_499f / 1_500f, requireBar(engine).progress, 0.0001f)

        // Explicit guide rests while the lyrics line is still active.
        engine.seekTo(4_000L)
        assertNull(engine.current.pitchGuideBar)
        engine.seekTo(4_500L)
        assertNull(engine.current.pitchGuideBar)
        engine.seekTo(5_999L)
        assertNull(engine.current.pitchGuideBar)
        engine.seekTo(99_000L)
        assertEquals(6_000L, engine.current.positionMillis)
        assertNull(engine.current.pitchGuideBar)
    }

    @Test
    fun pitchGuide_withoutNotes_synthesizesFromActiveLyricLine() {
        val engine = SpatialKaraokeEngine(
            initialLrc = pitchLrc,
            initialDurationMillis = 6_000L,
            clock = mockClock,
        )

        assertTrue(engine.current.pitchGuide.isEmpty())
        assertNull(engine.current.pitchGuideBar)

        engine.seekTo(1_500L)
        val bar = requireBar(engine)
        assertTrue(bar.synthesized)
        assertEquals(60, bar.midiNote)
        assertEquals(60, bar.baseMidiNote)
        assertEquals(0, bar.transposeSemitones)
        assertEquals("C4", bar.noteName)
        assertEquals(261.6256, bar.frequencyHz, 0.001)
        assertEquals(1_000L, bar.startMillis)
        assertEquals(3_000L, bar.endMillis)
        assertEquals(0.25f, bar.progress, 0.0001f)
        assertEquals(0.5f, bar.normalizedPitch, 0.0001f)
        assertEquals("Do re mi", bar.label)

        engine.setKeyTranspose(4)
        val upBar = requireBar(engine)
        assertTrue(upBar.synthesized)
        assertEquals(64, upBar.midiNote)
        assertEquals(60, upBar.baseMidiNote)
        assertEquals(4, upBar.transposeSemitones)
        assertEquals("E4", upBar.noteName)
        assertEquals(329.6276, upBar.frequencyHz, 0.001)
        assertEquals(28f / 48f, upBar.normalizedPitch, 0.0001f)
        assertEquals(0.25f, upBar.progress, 0.0001f)
        assertEquals("Do re mi", upBar.label)

        engine.seekTo(3_000L)
        val nextBar = requireBar(engine)
        assertTrue(nextBar.synthesized)
        assertEquals(3_000L, nextBar.startMillis)
        assertEquals(6_000L, nextBar.endMillis)
        assertEquals(0f, nextBar.progress, 0f)
        assertEquals("La so", nextBar.label)
        assertEquals(64, nextBar.midiNote)

        engine.seekTo(3_500L)
        assertEquals(500f / 3_000f, requireBar(engine).progress, 0.0001f)
        engine.seekTo(5_999L)
        assertEquals(2_999f / 3_000f, requireBar(engine).progress, 0.0001f)

        engine.seekTo(6_000L)
        assertNull(engine.current.pitchGuideBar)
    }

    @Test
    fun pitchGuide_clearFallsBackToSynthesizedLineAndCustomDefaultMidi() {
        val engine = SpatialKaraokeEngine(
            initialLrc = pitchLrc,
            initialDurationMillis = 6_000L,
            initialPitchGuide = listOf(PitchGuideNote(1_000L, 2_500L, 72, "C5")),
            defaultPitchMidiNote = 57,
            clock = mockClock,
        )
        engine.seekTo(1_500L)
        val explicitBar = requireBar(engine)
        assertFalse(explicitBar.synthesized)
        assertEquals(72, explicitBar.baseMidiNote)
        assertEquals("C5", explicitBar.noteName)
        assertEquals("C5", explicitBar.label)

        engine.clearPitchGuide()
        val fallbackBar = requireBar(engine)
        assertTrue(fallbackBar.synthesized)
        assertEquals(57, fallbackBar.baseMidiNote)
        assertEquals(57, fallbackBar.midiNote)
        assertEquals("A3", fallbackBar.noteName)
        assertEquals(220.0, fallbackBar.frequencyHz, 0.0001)
        assertEquals(21f / 48f, fallbackBar.normalizedPitch, 0.0001f)
        assertEquals(1_000L, fallbackBar.startMillis)
        assertEquals(3_000L, fallbackBar.endMillis)
        assertEquals(0.25f, fallbackBar.progress, 0.0001f)
        assertEquals("Do re mi", fallbackBar.label)

        // Explicit guide would have rested at 4.5s; synthesized fallback stays live.
        engine.seekTo(4_500L)
        val secondLineBar = requireBar(engine)
        assertTrue(secondLineBar.synthesized)
        assertEquals("La so", secondLineBar.label)
        assertEquals(3_000L, secondLineBar.startMillis)
        assertEquals(6_000L, secondLineBar.endMillis)
        assertEquals(0.5f, secondLineBar.progress, 0.0001f)
        assertEquals(57, secondLineBar.midiNote)
    }

    @Test
    fun pitchGuide_sanitizesNotesSortsAndClampsMidi() {
        val engine = SpatialKaraokeEngine(
            initialLrc = "[00:00.00]Hi",
            initialDurationMillis = 5_000L,
            clock = mockClock,
        )

        val state = engine.setPitchGuide(
            listOf(
                PitchGuideNote(2_000L, 1_500L, 60, "dropped"),
                PitchGuideNote(1_000L, 2_000L, 200, " high "),
                PitchGuideNote(-500L, 500L, -5, "low"),
            ),
        )

        assertEquals(2, state.pitchGuide.size)
        val low = state.pitchGuide[0]
        assertEquals(0L, low.startMillis)
        assertEquals(500L, low.endMillis)
        assertEquals(0, low.midiNote)
        assertEquals("low", low.label)
        val high = state.pitchGuide[1]
        assertEquals(1_000L, high.startMillis)
        assertEquals(2_000L, high.endMillis)
        assertEquals(127, high.midiNote)
        assertEquals("high", high.label)

        val lowBar = requireBar(engine)
        assertFalse(lowBar.synthesized)
        assertEquals(0, lowBar.midiNote)
        assertEquals("C-1", lowBar.noteName)
        assertEquals("low", lowBar.label)
        assertEquals(0L, lowBar.startMillis)
        assertEquals(500L, lowBar.endMillis)

        engine.seekTo(500L)
        assertNull(engine.current.pitchGuideBar)
        engine.seekTo(1_000L)
        val highBar = requireBar(engine)
        assertEquals(127, highBar.midiNote)
        assertEquals("G9", highBar.noteName)
        assertEquals(12_543.854, highBar.frequencyHz, 0.01)
        assertEquals("high", highBar.label)
    }

    @Test
    fun pitchGuide_transposedNotesClampAtMidiBounds() {
        val engine = SpatialKaraokeEngine(
            initialLrc = "[00:00.00]Low\n[00:01.00]High",
            initialDurationMillis = 3_000L,
            initialPitchGuide = listOf(
                PitchGuideNote(0L, 1_000L, 2, "L"),
                PitchGuideNote(1_000L, 2_000L, 125, "H"),
            ),
            clock = mockClock,
        )

        engine.seekTo(500L)
        engine.setKeyTranspose(12)
        val raisedLow = requireBar(engine)
        assertEquals(2, raisedLow.baseMidiNote)
        assertEquals(12, raisedLow.transposeSemitones)
        assertEquals(14, raisedLow.midiNote)
        assertEquals("D0", raisedLow.noteName)
        assertEquals(PitchGuideTargetBar.frequencyHzForMidi(14), raisedLow.frequencyHz, 0.0)
        assertEquals(0f, raisedLow.normalizedPitch, 0f)

        engine.seekTo(1_500L)
        val raisedHigh = requireBar(engine)
        assertEquals(125, raisedHigh.baseMidiNote)
        assertEquals(127, raisedHigh.midiNote)
        assertEquals("G9", raisedHigh.noteName)
        assertEquals(1f, raisedHigh.normalizedPitch, 0f)

        engine.setKeyTranspose(-12)
        val loweredHigh = requireBar(engine)
        assertEquals(125, loweredHigh.baseMidiNote)
        assertEquals(113, loweredHigh.midiNote)
        assertEquals("F8", loweredHigh.noteName)
        assertEquals(-12, loweredHigh.transposeSemitones)
        assertEquals(1f, loweredHigh.normalizedPitch, 0f)

        engine.seekTo(500L)
        val loweredLow = requireBar(engine)
        assertEquals(2, loweredLow.baseMidiNote)
        assertEquals(0, loweredLow.midiNote)
        assertEquals("C-1", loweredLow.noteName)
        assertEquals(-12, loweredLow.transposeSemitones)
        assertEquals(0f, loweredLow.normalizedPitch, 0f)
    }

    @Test
    fun pitchGuideNote_progressAndActivitySemantics() {
        val note = PitchGuideNote(1_000L, 2_000L, 60, "C")
        assertEquals(1_000L, note.durationMillis)
        assertFalse(note.isActiveAt(999L))
        assertTrue(note.isActiveAt(1_000L))
        assertTrue(note.isActiveAt(1_999L))
        assertFalse(note.isActiveAt(2_000L))
        assertEquals(0f, note.progressAt(1_000L), 0f)
        assertEquals(0.5f, note.progressAt(1_500L), 0f)
        assertEquals(1f, note.progressAt(2_000L), 0f)

        val zero = PitchGuideNote(1_000L, 1_000L, 60)
        assertEquals(0L, zero.durationMillis)
        assertFalse(zero.isActiveAt(1_000L))
        assertEquals(0f, zero.progressAt(999L), 0f)
        assertEquals(1f, zero.progressAt(1_000L), 0f)
    }

    @Test
    fun keyTranspose_clampsRangeAndHandlesIntOverflow() {
        val engine = SpatialKaraokeEngine(
            initialLrc = pitchLrc,
            initialDurationMillis = 6_000L,
            clock = mockClock,
        )

        assertEquals(3, engine.setKeyTranspose(3).keyTransposeSemitones)
        assertEquals(3, engine.current.keyTranspose)
        assertEquals(12, engine.setKeyTranspose(99).keyTransposeSemitones)
        assertEquals(-12, engine.setKeyTranspose(-99).keyTransposeSemitones)
        assertEquals(0, engine.resetKeyTranspose().keyTransposeSemitones)
        assertEquals(0, engine.current.keyTranspose)

        assertEquals(12, engine.transposeBy(Int.MAX_VALUE).keyTransposeSemitones)
        assertEquals(-12, engine.transposeBy(Int.MIN_VALUE).keyTransposeSemitones)
        engine.setKeyTranspose(-7)
        assertEquals(-4, engine.transposeBy(3).keyTransposeSemitones)
        assertEquals(5, engine.transposeBy(9).keyTransposeSemitones)

        val clampedHigh = SpatialKaraokeEngine(initialKeyTranspose = 500, clock = mockClock)
        assertEquals(12, clampedHigh.current.keyTransposeSemitones)
        val clampedLow = SpatialKaraokeEngine(initialKeyTranspose = -500, clock = mockClock)
        assertEquals(-12, clampedLow.current.keyTransposeSemitones)
        assertEquals(SpatialKaraokeEngine.MIN_TRANSPOSE_SEMITONES, -12)
        assertEquals(SpatialKaraokeEngine.MAX_TRANSPOSE_SEMITONES, 12)
    }

    @Test
    fun pitchMath_noteNamesFrequenciesAndBarNormalizationAreExact() {
        assertEquals("C-1", PitchGuideTargetBar.noteNameForMidi(0))
        assertEquals("C4", PitchGuideTargetBar.noteNameForMidi(60))
        assertEquals("A4", PitchGuideTargetBar.noteNameForMidi(69))
        assertEquals("A#4", PitchGuideTargetBar.noteNameForMidi(70))
        assertEquals("B4", PitchGuideTargetBar.noteNameForMidi(71))
        assertEquals("C5", PitchGuideTargetBar.noteNameForMidi(72))
        assertEquals("G9", PitchGuideTargetBar.noteNameForMidi(127))
        assertEquals("C-1", PitchGuideTargetBar.noteNameForMidi(-10))
        assertEquals("G9", PitchGuideTargetBar.noteNameForMidi(200))

        assertEquals(8.1757989, PitchGuideTargetBar.frequencyHzForMidi(0), 0.0001)
        assertEquals(261.625565, PitchGuideTargetBar.frequencyHzForMidi(60), 0.001)
        assertEquals(440.0, PitchGuideTargetBar.frequencyHzForMidi(69), 0.0)
        assertEquals(523.251131, PitchGuideTargetBar.frequencyHzForMidi(72), 0.001)
        assertEquals(12_543.85395, PitchGuideTargetBar.frequencyHzForMidi(127), 0.01)
        assertEquals(8.1757989, PitchGuideTargetBar.frequencyHzForMidi(-50), 0.0001)
        assertEquals(12_543.85395, PitchGuideTargetBar.frequencyHzForMidi(500), 0.01)

        assertEquals(0, PitchGuideTargetBar.clampMidiNote(-5))
        assertEquals(127, PitchGuideTargetBar.clampMidiNote(999))
        assertEquals(0f, PitchGuideTargetBar.normalizedPitchForMidi(0), 0f)
        assertEquals(0f, PitchGuideTargetBar.normalizedPitchForMidi(35), 0f)
        assertEquals(0f, PitchGuideTargetBar.normalizedPitchForMidi(36), 0f)
        assertEquals(0.5f, PitchGuideTargetBar.normalizedPitchForMidi(60), 0f)
        assertEquals(1f, PitchGuideTargetBar.normalizedPitchForMidi(84), 0f)
        assertEquals(1f, PitchGuideTargetBar.normalizedPitchForMidi(127), 0f)
    }

    // ── Vocal-cancellation DSP ───────────────────────────────────────────────

    @Test
    fun vocalFilter_metadataExposesDefaultCrossover() {
        val filter = VocalCancellationFilter()
        assertEquals(48_000, filter.sampleRateHz)
        assertEquals(180f, filter.bassCrossoverHz, 0f)
        assertEquals(48_000, VocalCancellationFilter.DEFAULT_SAMPLE_RATE_HZ)
        assertEquals(180f, VocalCancellationFilter.DEFAULT_BASS_CROSSOVER_HZ, 0f)
        assertEquals(180f, VocalCancellationFilter(sampleRateHz = 44_100).bassCrossoverHz, 0f)
    }

    @Test
    fun vocalFilter_zeroCut_isExactTransparentBypass() {
        val random = Random(42)
        val left = FloatArray(4_096) { random.nextFloat() * 2f - 1f }
        val right = FloatArray(4_096) { random.nextFloat() * 2f - 1f }
        val filter = VocalCancellationFilter()

        val output = filter.process(left, right, vocalCut = 0f)

        assertEquals(left.size, output.sampleCount)
        assertEquals(right.size, output.size)
        for (index in left.indices) {
            assertEquals("left[$index]", left[index], output.left[index], 0.00001f)
            assertEquals("right[$index]", right[index], output.right[index], 0.00001f)
        }
    }

    @Test
    fun vocalFilter_fullCut_cancelsCenterVocalAboveCrossover() {
        val sampleRate = 48_000
        val frames = 9_600
        val skip = 4_800
        val input = sineWave(2_500.0, 0.6, sampleRate, frames)
        val filter = VocalCancellationFilter(sampleRateHz = sampleRate)
        val inputRms = 0.6 / sqrt(2.0)

        val output = filter.process(input, input.copyOf(), vocalCut = 1f)
        val outputRms = medianRms(output.left, output.right, skip)

        assertTrue(
            "2.5 kHz center tone should cancel; outputRms=$outputRms inputRms=$inputRms",
            outputRms < inputRms * 0.02,
        )
        // Center bass residual stays identical in both channels.
        for (index in skip until frames step 37) {
            assertEquals(output.left[index], output.right[index], 0.00001f)
        }
    }

    @Test
    fun vocalFilter_fullCut_preservesCenterBassBelow180Hz() {
        val sampleRate = 48_000
        val frames = 9_600
        val skip = 4_800
        val input = sineWave(60.0, 0.5, sampleRate, frames)
        val filter = VocalCancellationFilter(sampleRateHz = sampleRate)
        val inputRms = 0.5 / sqrt(2.0)

        val output = filter.process(input, input.copyOf(), vocalCut = 1f)
        val ratioLeft = rms(output.left, skip, frames) / inputRms
        val ratioRight = rms(output.right, skip, frames) / inputRms

        assertTrue("60 Hz bass should be preserved; ratioLeft=$ratioLeft", ratioLeft > 0.97)
        assertTrue("60 Hz bass should be preserved; ratioRight=$ratioRight", ratioRight > 0.97)
        assertTrue("60 Hz bass should not be boosted; ratioLeft=$ratioLeft", ratioLeft < 1.03)
        assertTrue("60 Hz bass should not be boosted; ratioRight=$ratioRight", ratioRight < 1.03)
        // Center bass stays centered in both output channels.
        for (index in skip until frames step 31) {
            assertEquals(output.left[index], output.right[index], 0.00001f)
        }
    }

    @Test
    fun vocalFilter_mixedSignal_removesCenterVocalAndKeepsBassAndStereoInstrumental() {
        val sampleRate = 48_000
        val frames = 9_600
        val skip = 4_800
        val left = FloatArray(frames) { index ->
            val t = index.toDouble() / sampleRate
            val bass = 0.25 * sin(2.0 * PI * 55.0 * t)
            val vocal = 0.3 * sin(2.0 * PI * 1_500.0 * t)
            val side = 0.2 * sin(2.0 * PI * 2_500.0 * t)
            (bass + vocal + side).toFloat()
        }
        val right = FloatArray(frames) { index ->
            val t = index.toDouble() / sampleRate
            val bass = 0.25 * sin(2.0 * PI * 55.0 * t)
            val vocal = 0.3 * sin(2.0 * PI * 1_500.0 * t)
            val side = 0.2 * sin(2.0 * PI * 2_500.0 * t)
            (bass + vocal - side).toFloat()
        }

        val filter = VocalCancellationFilter(sampleRateHz = sampleRate)
        val output = filter.process(left, right, vocalCut = 1f)

        // Output each channel carries the preserved bass plus doubled side instrumental:
        // RMS = sqrt((0.25/sqrt2)^2 + (0.4/sqrt2)^2) ~= 0.3335.
        val expectedSideOutput = 0.2 * sqrt(2.0)
        val expectedChannelRms = sqrt(
            (0.25 / sqrt(2.0)) * (0.25 / sqrt(2.0)) +
                expectedSideOutput * expectedSideOutput,
        )
        assertEquals(expectedChannelRms, medianRms(output.left, output.right, skip), 0.03)

        // Mid output should equal the preserved bass only; 1.5 kHz center vocal is gone.
        val mid = FloatArray(frames - skip) { index ->
            (output.left[skip + index] + output.right[skip + index]) * 0.5f
        }
        val centerRms = rms(mid)
        val bassRms = 0.25 / sqrt(2.0)
        assertEquals("center output should equal preserved bass", bassRms, centerRms, 0.02)

        // Difference output is anti-phase side instrumental: 2 * (0.4 sin) -> RMS 0.4*sqrt2.
        val difference = FloatArray(frames - skip) { index ->
            output.left[skip + index] - output.right[skip + index]
        }
        assertEquals("difference should preserve stereo instrumental", 0.4 * sqrt(2.0), rms(difference), 0.04)
    }

    @Test
    fun vocalFilter_partialCut_blendsFromDryToFullCancellation() {
        val sampleRate = 48_000
        val frames = 9_600
        val skip = 4_800
        val input = sineWave(2_500.0, 0.6, sampleRate, frames)
        val inputRms = 0.6 / sqrt(2.0)

        val half = VocalCancellationFilter(sampleRateHz = sampleRate)
            .process(input, input.copyOf(), vocalCut = 0.5f)
        val halfRatio = medianRms(half.left, half.right, skip) / inputRms
        assertEquals("cut=0.5 leaves ~50% center", 0.5, halfRatio, 0.02)

        val quarter = VocalCancellationFilter(sampleRateHz = sampleRate)
            .process(input, input.copyOf(), vocalCut = 0.25f)
        val quarterRatio = medianRms(quarter.left, quarter.right, skip) / inputRms
        assertEquals("cut=0.25 leaves ~75% center", 0.75, quarterRatio, 0.02)

        val threeQuarter = VocalCancellationFilter(sampleRateHz = sampleRate)
            .process(input, input.copyOf(), vocalCut = 0.75f)
        val threeQuarterRatio = medianRms(threeQuarter.left, threeQuarter.right, skip) / inputRms
        assertEquals("cut=0.75 leaves ~25% center", 0.25, threeQuarterRatio, 0.02)
    }

    @Test
    fun vocalFilter_processBuffersMatchSampleBySampleAndInPlace() {
        val sampleRate = 48_000
        val frames = 1_024
        val left = FloatArray(frames) { index ->
            (0.4 * sin(2.0 * PI * 120.0 * index / sampleRate) + 0.2 * sin(2.0 * PI * 1_800.0 * index / sampleRate)).toFloat()
        }
        val right = FloatArray(frames) { index ->
            (0.4 * sin(2.0 * PI * 120.0 * index / sampleRate) - 0.15 * sin(2.0 * PI * 2_400.0 * index / sampleRate)).toFloat()
        }
        val originalLeft = left.copyOf()
        val originalRight = right.copyOf()
        val cut = 0.7f

        val filter = VocalCancellationFilter(sampleRateHz = sampleRate)
        val buffered = filter.process(left, right, cut)
        assertArrayEquals(originalLeft, left, 0f)
        assertArrayEquals(originalRight, right, 0f)
        assertFalse(buffered.left === left)
        assertFalse(buffered.right === right)

        filter.reset()
        val sampleBySampleLeft = FloatArray(frames)
        val sampleBySampleRight = FloatArray(frames)
        for (index in 0 until frames) {
            val frame = filter.processSample(left[index], right[index], cut)
            sampleBySampleLeft[index] = frame.left
            sampleBySampleRight[index] = frame.right
        }
        assertArrayEquals(sampleBySampleLeft, buffered.left, 0f)
        assertArrayEquals(sampleBySampleRight, buffered.right, 0f)

        filter.reset()
        val inPlaceLeft = left.copyOf()
        val inPlaceRight = right.copyOf()
        filter.processInPlace(inPlaceLeft, inPlaceRight, cut)
        assertArrayEquals(originalLeft, left, 0f)
        assertArrayEquals(originalRight, right, 0f)
        assertArrayEquals(buffered.left, inPlaceLeft, 0f)
        assertArrayEquals(buffered.right, inPlaceRight, 0f)
    }

    @Test
    fun vocalFilter_emptyBuffersAndSingleSampleAndErrorHandling() {
        val filter = VocalCancellationFilter()
        val empty = filter.process(FloatArray(0), FloatArray(0), 1f)
        assertEquals(0, empty.sampleCount)

        val frame = filter.processSample(0.25f, -0.25f, 1f)
        assertTrue(frame.left.isFinite())
        assertTrue(frame.right.isFinite())

        val mismatch = assertThrows(IllegalArgumentException::class.java) {
            filter.process(FloatArray(4), FloatArray(3), 1f)
        }
        assertTrue(mismatch.message?.contains("equal length") == true)
        assertThrows(IllegalArgumentException::class.java) {
            filter.processInPlace(FloatArray(2), FloatArray(5), 1f)
        }
    }

    @Test
    fun vocalFilter_constructionRejectsInvalidRateAndCrossover() {
        assertThrows(IllegalArgumentException::class.java) { VocalCancellationFilter(sampleRateHz = 0) }
        assertThrows(IllegalArgumentException::class.java) { VocalCancellationFilter(sampleRateHz = -48_000) }
        assertThrows(IllegalArgumentException::class.java) { VocalCancellationFilter(bassCrossoverHz = 0f) }
        assertThrows(IllegalArgumentException::class.java) { VocalCancellationFilter(bassCrossoverHz = -180f) }
        assertThrows(IllegalArgumentException::class.java) { VocalCancellationFilter(bassCrossoverHz = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { VocalCancellationFilter(bassCrossoverHz = Float.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) {
            VocalCancellationFilter(sampleRateHz = 1_000, bassCrossoverHz = 500f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VocalCancellationFilter(sampleRateHz = 1_000, bassCrossoverHz = 700f)
        }
    }

    @Test
    fun vocalFilter_resetClearsLowPassHistory() {
        val filter = VocalCancellationFilter(sampleRateHz = 48_000)
        val frames = 2_000
        val bass = sineWave(60.0, 0.9, 48_000, frames)
        filter.process(bass, bass.copyOf(), vocalCut = 1f)

        filter.reset()
        val firstAfterReset = filter.processSample(0f, 0f, 1f)
        assertEquals(0f, firstAfterReset.left, 0f)
        assertEquals(0f, firstAfterReset.right, 0f)
        val secondAfterReset = filter.processSample(0f, 0f, 1f)
        assertEquals(0f, secondAfterReset.left, 0f)
        assertEquals(0f, secondAfterReset.right, 0f)

        // Without reset, the low-pass state continues ringing after charging on DC.
        val ringingFilter = VocalCancellationFilter(sampleRateHz = 48_000)
        val dc = FloatArray(2_000) { 1f }
        ringingFilter.process(dc, dc.copyOf(), vocalCut = 1f)
        val ringing = ringingFilter.processSample(0f, 0f, 1f)
        assertTrue(kotlin.math.abs(ringing.left) > 0.1f)
        assertTrue(kotlin.math.abs(ringing.right) > 0.1f)
    }

    @Test
    fun vocalFilter_sanitizesVocalCutAndOutOfRangeValuesMatchEndpoints() {
        assertEquals(0f, VocalCancellationFilter.sanitizeVocalCut(-2f), 0f)
        assertEquals(0f, VocalCancellationFilter.sanitizeVocalCut(Float.NaN), 0f)
        assertEquals(0f, VocalCancellationFilter.sanitizeVocalCut(0f), 0f)
        assertEquals(0.35f, VocalCancellationFilter.sanitizeVocalCut(0.35f), 0f)
        assertEquals(1f, VocalCancellationFilter.sanitizeVocalCut(1f), 0f)
        assertEquals(1f, VocalCancellationFilter.sanitizeVocalCut(5f), 0f)
        assertEquals(1f, VocalCancellationFilter.sanitizeVocalCut(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, VocalCancellationFilter.sanitizeVocalCut(Float.NEGATIVE_INFINITY), 0f)

        val left = sineWave(2_500.0, 0.5, 48_000, 256)
        val right = sineWave(2_500.0, 0.5, 48_000, 256)
        val highCut = VocalCancellationFilter().process(left, right, vocalCut = 9f)
        val clampedHigh = VocalCancellationFilter().process(left, right, vocalCut = 1f)
        assertArrayEquals(clampedHigh.left, highCut.left, 0f)
        assertArrayEquals(clampedHigh.right, highCut.right, 0f)

        val negativeCut = VocalCancellationFilter().process(left, right, vocalCut = -4f)
        assertArrayEquals(left, negativeCut.left, 0.00001f)
        assertArrayEquals(right, negativeCut.right, 0.00001f)
    }

    // ── Engine vocal-reduction wiring ────────────────────────────────────────

    @Test
    fun engine_setVocalCutClampsAndToggleTransitionsBetweenZeroAndOne() {
        val engine = engine()
        assertEquals(1f, engine.current.vocalCut, 0f)

        assertEquals(0.5f, engine.setVocalCut(0.5f).vocalCut, 0f)
        assertEquals(1f, engine.setVocalCut(3f).vocalCut, 0f)
        assertEquals(0f, engine.setVocalCut(-1f).vocalCut, 0f)
        assertEquals(0f, engine.setVocalCut(Float.NaN).vocalCut, 0f)
        assertEquals(0f, engine.setVocalCut(Float.NEGATIVE_INFINITY).vocalCut, 0f)
        assertEquals(1f, engine.setVocalCut(Float.POSITIVE_INFINITY).vocalCut, 0f)

        engine.setVocalCut(0.4f)
        assertEquals(0f, engine.toggleVocalReduction().vocalCut, 0f)
        assertEquals(1f, engine.toggleVocalReduction().vocalCut, 0f)
        assertEquals(0f, engine.toggleVocalReduction().vocalCut, 0f)
    }

    @Test
    fun engine_processStereoUsesLiveVocalCutAndDelegatesToFilter() {
        val sampleRate = 48_000
        val frames = 4_800
        val skip = 2_400
        val centerTone = sineWave(2_500.0, 0.6, sampleRate, frames)
        val engine = engine()
        assertEquals(180f, engine.vocalFilter.bassCrossoverHz, 0f)
        assertEquals(48_000, engine.vocalFilter.sampleRateHz)

        engine.setVocalCut(0f)
        engine.resetVocalFilter()
        val bypassed = engine.processStereo(centerTone, centerTone.copyOf())
        assertArrayEquals(centerTone, bypassed.left, 0.00001f)
        assertArrayEquals(centerTone, bypassed.right, 0.00001f)

        engine.setVocalCut(1f)
        engine.resetVocalFilter()
        val cancelled = engine.processStereo(centerTone, centerTone.copyOf())
        val inputRms = 0.6 / sqrt(2.0)
        assertTrue(
            "engine default vocalCut should drive cancellation",
            medianRms(cancelled.left, cancelled.right, skip) < inputRms * 0.02,
        )

        // Explicit argument overrides the state value.
        engine.resetVocalFilter()
        val explicitBypass = engine.processStereo(centerTone, centerTone.copyOf(), vocalCut = 0f)
        assertArrayEquals(centerTone, explicitBypass.left, 0.00001f)

        // Single-frame entry point shares the same filter and state default.
        engine.setVocalCut(0.5f)
        engine.resetVocalFilter()
        val frame = engine.processStereoFrame(0.5f, -0.25f)
        assertTrue(frame.left.isFinite() && frame.right.isFinite())
        val separate = VocalCancellationFilter().processSample(0.5f, -0.25f, 0.5f)
        assertEquals(separate.left, frame.left, 0f)
        assertEquals(separate.right, frame.right, 0f)
    }

    @Test
    fun engine_invalidInitialVocalCutIsClampedOnDerive() {
        val low = SpatialKaraokeEngine(initialVocalCut = -3f, clock = mockClock)
        assertEquals(0f, low.current.vocalCut, 0f)
        val high = SpatialKaraokeEngine(initialVocalCut = 4f, clock = mockClock)
        assertEquals(1f, high.current.vocalCut, 0f)
        val nan = SpatialKaraokeEngine(initialVocalCut = Float.NaN, clock = mockClock)
        assertEquals(SpatialKaraokeEngine.DEFAULT_VOCAL_CUT, nan.current.vocalCut, 0f)
    }
}
