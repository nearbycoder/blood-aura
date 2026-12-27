package com.bloodaura.workspace.media

import com.bloodaura.core.hardware.ElectrochromicDimmerController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialPodcastAudiobookDeckTest {

    // ── RSS / Atom parser ───────────────────────────────────────────────────

    private val rssFeedXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:content="http://purl.org/rss/1.0/modules/content/" xmlns:media="http://search.yahoo.com/mrss/">
          <channel>
            <title>Blood &amp; Aura Audio</title>
            <link>https://example.com/podcast</link>
            <description><![CDATA[<p>Spatial <b>stories</b></p>]]></description>
            <item>
              <title><![CDATA[Ep 1: The & Gate]]></title>
              <guid isPermaLink="false">ep-001</guid>
              <link>https://example.com/ep1</link>
              <description><![CDATA[<p>Hello &amp; welcome</p><br><p>Second line</p>]]></description>
              <enclosure url="https://cdn.example.com/ep1.mp3" length="12345" type="audio/mpeg"/>
              <itunes:duration>01:02:03</itunes:duration>
              <pubDate>Tue, 10 Jun 2008 12:00:00 GMT</pubDate>
              <itunes:author>Mira</itunes:author>
              <itunes:explicit>yes</itunes:explicit>
              <itunes:image href="https://cdn.example.com/art.jpg"/>
            </item>
            <item>
              <title>Ep 2 &quot;Quotes&quot; &#x1F3A7;</title>
              <description>&lt;p&gt;Tom &amp;amp; Jerry&lt;/p&gt;</description>
              <content:encoded><![CDATA[<div>Bonus notes</div>]]></content:encoded>
              <link>https://example.com/ep2</link>
              <itunes:duration>45:30</itunes:duration>
              <media:content url="https://cdn.example.com/ep2.m4a" type="audio/mp4"/>
              <pubDate>2024-01-02T03:04:05Z</pubDate>
            </item>
          </channel>
        </rss>
    """.trimIndent()

    @Test
    fun rssParser_parsesChannelMetadataAndItems() {
        val feed = RssAtomFeedParser.parse(rssFeedXml)
        assertEquals(FeedFormat.RSS, feed.format)
        assertEquals("Blood & Aura Audio", feed.title)
        assertEquals("Spatial stories", feed.subtitle)
        assertEquals("https://example.com/podcast", feed.link)
        assertEquals(2, feed.itemCount)
        assertEquals(2, feed.items.size)
    }

    @Test
    fun rssParser_parsesEnclosureDurationAuthorDateArtworkAndEntities() {
        val item = RssAtomFeedParser.parse(rssFeedXml).items[0]
        assertEquals("ep-001", item.id)
        assertEquals("Ep 1: The & Gate", item.title)
        assertEquals("Hello & welcome Second line", item.description)
        assertEquals("https://cdn.example.com/ep1.mp3", item.audioUrl)
        assertEquals("https://example.com/ep1", item.link)
        assertEquals("Mira", item.author)
        assertEquals("https://cdn.example.com/art.jpg", item.imageUrl)
        assertEquals(3_723_000L, item.durationMs)
        assertEquals("2008-06-10T12:00:00Z".let { java.time.Instant.parse(it).toEpochMilli() }, item.publishedAtMs)
        assertTrue(item.explicit)
    }

    @Test
    fun rssParser_handlesEscapedHtmlMediaContentAndNumericHexEntities() {
        val item = RssAtomFeedParser.parse(rssFeedXml).items[1]
        assertEquals("https://example.com/ep2", item.id)
        assertEquals("Ep 2 \"Quotes\" \uD83C\uDFA7", item.title)
        assertEquals("Tom & Jerry", item.description)
        assertEquals("https://cdn.example.com/ep2.m4a", item.audioUrl)
        assertEquals(2_730_000L, item.durationMs)
        assertEquals(1_704_164_645_000L, item.publishedAtMs)
        assertNull(item.author)
        assertFalse(item.explicit)
    }

    @Test
    fun rssParser_supportsSingleQuotedAttributesAndFallbackIds() {
        val xml = """
            <rss><channel><title>Feed</title>
              <item>
                <title>One</title>
                <enclosure url='https://cdn.example.com/one.ogg' type='audio/ogg' />
              </item>
            </channel></rss>
        """.trimIndent()
        val feed = RssAtomFeedParser.parse(xml)
        assertEquals(1, feed.items.size)
        val item = feed.items[0]
        assertEquals("https://cdn.example.com/one.ogg", item.audioUrl)
        assertEquals("https://cdn.example.com/one.ogg", item.id)
        assertEquals("One", item.title)
        assertEquals(0L, item.durationMs)
        assertNull(item.publishedAtMs)
    }

    @Test
    fun rssParser_handlesUntitledItemsAndUnclosedMarkupGracefully() {
        val feed = RssAtomFeedParser.parse("<rss><channel><title>Only</title><item></item></channel></rss>")
        assertEquals(FeedFormat.RSS, feed.format)
        assertEquals("Only", feed.title)
        assertEquals(1, feed.items.size)
        assertEquals("Untitled Episode 1", feed.items[0].title)
        assertEquals("rss-item-1", feed.items[0].id)

        val broken = RssAtomFeedParser.parse("<rss><channel><title>Broken")
        assertEquals(FeedFormat.RSS, broken.format)
        assertEquals("Untitled Feed", broken.title)
        assertTrue(broken.items.isEmpty())

        val blank = RssAtomFeedParser.parse("   ")
        assertEquals("Untitled Feed", blank.title)
        assertTrue(blank.items.isEmpty())
    }

    private val atomFeedXml = """
        <?xml version="1.0" encoding="utf-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
          <title>Aura Audiobooks</title>
          <subtitle>Serialized stories in spatial audio</subtitle>
          <link rel="alternate" href="https://example.com/books"/>
          <entry>
            <id>tag:example.com,2024:book-1</id>
            <title>Chapter &amp; One</title>
            <updated>2024-05-01T10:00:00Z</updated>
            <published>2024-04-30T10:00:00Z</published>
            <author><name>Nova Writer</name></author>
            <link rel="alternate" href="https://example.com/books/1"/>
            <link rel="enclosure" type="audio/mpeg" href="https://cdn.example.com/book1.mp3"/>
            <summary type="html">&lt;p&gt;First chapter&lt;/p&gt;</summary>
            <itunes:duration>1:02:03</itunes:duration>
          </entry>
          <entry>
            <title>Chapter Two</title>
            <link rel="enclosure" type="audio/mp4" href="https://cdn.example.com/book2.m4a"/>
            <summary>Second chapter summary</summary>
            <updated>2024-05-02T10:00:00Z</updated>
          </entry>
        </feed>
    """.trimIndent()

    @Test
    fun atomParser_parsesFeedMetadataAndEntries() {
        val feed = RssAtomFeedParser.parse(atomFeedXml)
        assertEquals(FeedFormat.ATOM, feed.format)
        assertEquals("Aura Audiobooks", feed.title)
        assertEquals("Serialized stories in spatial audio", feed.subtitle)
        assertEquals("https://example.com/books", feed.link)
        assertEquals(2, feed.items.size)
    }

    @Test
    fun atomParser_parsesEntryLinksAuthorSummaryAndDates() {
        val feed = RssAtomFeedParser.parse(atomFeedXml)
        val first = feed.items[0]
        assertEquals("tag:example.com,2024:book-1", first.id)
        assertEquals("Chapter & One", first.title)
        assertEquals("https://cdn.example.com/book1.mp3", first.audioUrl)
        assertEquals("https://example.com/books/1", first.link)
        assertEquals("Nova Writer", first.author)
        assertEquals("First chapter", first.description)
        assertEquals(3_723_000L, first.durationMs)
        assertEquals("2024-04-30T10:00:00Z".let { java.time.Instant.parse(it).toEpochMilli() }, first.publishedAtMs)

        val second = feed.items[1]
        assertEquals("https://cdn.example.com/book2.m4a", second.audioUrl)
        assertEquals("https://cdn.example.com/book2.m4a", second.id)
        assertEquals("https://cdn.example.com/book2.m4a", second.link)
        assertEquals("Second chapter summary", second.description)
        assertEquals("2024-05-02T10:00:00Z".let { java.time.Instant.parse(it).toEpochMilli() }, second.publishedAtMs)
        assertNull(second.author)
        assertEquals(0L, second.durationMs)
    }

    @Test
    fun parseItems_returnsOnlyItems() {
        val items = RssAtomFeedParser.parseItems(atomFeedXml)
        assertEquals(2, items.size)
        assertEquals("Chapter & One", items[0].title)
    }

    @Test
    fun parseDurationMs_handlesSecondsMinutesHoursAndInvalidValues() {
        assertEquals(0L, RssAtomFeedParser.parseDurationMs(null))
        assertEquals(0L, RssAtomFeedParser.parseDurationMs("   "))
        assertEquals(90_000L, RssAtomFeedParser.parseDurationMs("90"))
        assertEquals(90_500L, RssAtomFeedParser.parseDurationMs("90.5s"))
        assertEquals(3_723_000L, RssAtomFeedParser.parseDurationMs("62:03"))
        assertEquals(2_730_000L, RssAtomFeedParser.parseDurationMs("45:30"))
        assertEquals(3_723_000L, RssAtomFeedParser.parseDurationMs("1:02:03"))
        assertEquals(0L, RssAtomFeedParser.parseDurationMs("not-a-duration"))
        assertEquals(0L, RssAtomFeedParser.parseDurationMs("1:xx"))
        assertEquals(0L, RssAtomFeedParser.parseDurationMs("-5"))
        assertEquals(0L, RssAtomFeedParser.parseDurationMs("12:99:oops"))
    }

    @Test
    fun parseDateMs_handlesRfc822GmtOffsetAndIso8601() {
        val gmt = RssAtomFeedParser.parseDateMs("Tue, 10 Jun 2008 12:00:00 GMT")
        assertEquals(1_213_099_200_000L, gmt)
        val offset = RssAtomFeedParser.parseDateMs("Tue, 10 Jun 2008 14:00:00 +0200")
        assertEquals(gmt, offset)
        val iso = RssAtomFeedParser.parseDateMs("2024-01-02T03:04:05Z")
        assertEquals(1_704_164_645_000L, iso)
        val isoOffset = RssAtomFeedParser.parseDateMs("2024-01-02T05:04:05+02:00")
        assertEquals(iso, isoOffset)
        val dateOnly = RssAtomFeedParser.parseDateMs("2024-01-02")
        assertEquals(1_704_153_600_000L, dateOnly)
        assertNull(RssAtomFeedParser.parseDateMs("not a date"))
        assertNull(RssAtomFeedParser.parseDateMs(""))
    }

    @Test
    fun entityDecoding_leavesUnknownEntitiesUntouched() {
        val xml = """
            <rss><channel><title>Feed</title>
              <item>
                <title>A &amp; B &lt;3 &copy; &#8217; &#65;</title>
                <description>One&nbsp;&nbsp;Two</description>
              </item>
            </channel></rss>
        """.trimIndent()
        val item = RssAtomFeedParser.parse(xml).items[0]
        assertEquals("A & B <3 &copy; \u2019 A", item.title)
        assertEquals("One Two", item.description)
    }

    // ── Chapters ────────────────────────────────────────────────────────────

    @Test
    fun chapterTimeline_normalizesSortsDeduplicatesAndResolvesEnds() {
        val chapters = ChapterTimeline.normalize(
            listOf(
                ChapterMarker("Intro", 0L),
                ChapterMarker("Ch 2", 60_000L),
                ChapterMarker("Ch 2 duplicate", 60_000L),
                ChapterMarker("   ", 120_000L),
                ChapterMarker("Outro", 300_000L),
                ChapterMarker("Late", 999_999L),
                ChapterMarker("Negative", -5_000L),
            ),
            durationMs = 300_000L,
        )
        assertEquals(3, chapters.size)
        assertEquals(Chapter(0, "Intro", 0L, 60_000L), chapters[0])
        assertEquals(Chapter(1, "Ch 2", 60_000L, 120_000L), chapters[1])
        assertEquals(Chapter(2, "Chapter 3", 120_000L, 300_000L), chapters[2])
        assertEquals(60_000L, chapters[0].durationMs)
        assertEquals(180_000L, chapters[2].durationMs)
    }

    @Test
    fun chapterTimeline_indexAtMatchesChapterBoundaries() {
        val chapters = ChapterTimeline.normalize(
            listOf(ChapterMarker("A", 10_000L), ChapterMarker("B", 60_000L)),
            durationMs = 120_000L,
        )
        assertEquals(-1, ChapterTimeline.indexAt(chapters, 0L))
        assertEquals(-1, ChapterTimeline.indexAt(chapters, 9_999L))
        assertEquals(0, ChapterTimeline.indexAt(chapters, 10_000L))
        assertEquals(0, ChapterTimeline.indexAt(chapters, 59_999L))
        assertEquals(1, ChapterTimeline.indexAt(chapters, 60_000L))
        assertEquals(1, ChapterTimeline.indexAt(chapters, 120_000L))
        assertEquals(-1, ChapterTimeline.indexAt(emptyList(), 10L))
    }

    @Test
    fun chapterTimeline_emptyAndUnknownDuration() {
        assertTrue(ChapterTimeline.normalize(emptyList(), 100_000L).isEmpty())
        val unknown = ChapterTimeline.normalize(
            listOf(ChapterMarker("A", 0L), ChapterMarker("B", 5_000L)),
            durationMs = 0L,
        )
        assertEquals(2, unknown.size)
        assertEquals(0L, unknown[0].startMs)
        assertEquals(5_000L, unknown[0].endMs)
        assertEquals(5_000L, unknown[1].startMs)
        assertEquals(5_000L, unknown[1].endMs)
        assertTrue(ChapterTimeline.normalize(listOf(ChapterMarker("Out", 20_000L)), 10_000L).isEmpty())
    }

    // ── Playback speed ──────────────────────────────────────────────────────

    @Test
    fun playbackSpeed_clampsAndHandlesInvalidValues() {
        assertEquals(0.75f, PlaybackSpeed.clamp(0.1f), 0f)
        assertEquals(3.0f, PlaybackSpeed.clamp(9f), 0f)
        assertEquals(1.0f, PlaybackSpeed.clamp(Float.NaN), 0f)
        assertEquals(3.0f, PlaybackSpeed.clamp(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0.75f, PlaybackSpeed.clamp(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(1.3f, PlaybackSpeed.clamp(1.3f), 0f)
        assertEquals(8, PlaybackSpeed.PRESETS.size)
        assertEquals(0.75f, PlaybackSpeed.PRESETS.first(), 0f)
        assertEquals(3.0f, PlaybackSpeed.PRESETS.last(), 0f)
    }

    @Test
    fun playbackSpeed_presetsStepUpAndDown() {
        assertEquals(1.25f, PlaybackSpeed.nextPreset(1.0f), 0f)
        assertEquals(1.5f, PlaybackSpeed.nextPreset(1.3f), 0f)
        assertEquals(3.0f, PlaybackSpeed.nextPreset(3.0f), 0f)
        assertEquals(0.75f, PlaybackSpeed.previousPreset(1.0f), 0f)
        assertEquals(1.25f, PlaybackSpeed.previousPreset(1.3f), 0f)
        assertEquals(0.75f, PlaybackSpeed.previousPreset(0.75f), 0f)
        assertEquals(2.0f, PlaybackSpeed.previousPreset(2.5f), 0f)
    }

    // ── RMS silence trimmer ─────────────────────────────────────────────────

    private fun pcm(vararg blocks: Pair<Int, Int>): ShortArray {
        val total = blocks.sumOf { it.second }
        val output = ShortArray(total)
        var cursor = 0
        for ((amplitude, length) in blocks) {
            for (i in 0 until length) output[cursor + i] = amplitude.toShort()
            cursor += length
        }
        return output
    }

    private fun trimmer() = RmsSilenceTrimmer(
        sampleRateHz = 1_000,
        windowMs = 20,
        thresholdRms = 0.02f,
        minSilenceMs = 250L,
        paddingMs = 60L,
    )

    @Test
    fun trimmer_detectsSingleSilenceWithPaddingAndMarksKeptSegments() {
        val samples = pcm(8000 to 200, 0 to 1_000, 8000 to 200)
        val analysis = trimmer().analyze(samples)
        assertEquals(1_400, analysis.totalSamples)
        assertEquals(1_400L, analysis.totalDurationMs)
        assertEquals(1, analysis.skippedRegions.size)
        val region = analysis.skippedRegions[0]
        assertEquals(260, region.startSample)
        assertEquals(1_140, region.endSample)
        assertEquals(260L, region.startMs)
        assertEquals(1_140L, region.endMs)
        assertEquals(880L, region.durationMs)
        assertEquals(0f, region.rms, 0.0001f)

        assertEquals(2, analysis.keptSegments.size)
        assertEquals(KeptSegment(0, 260, 0L, 260L), analysis.keptSegments[0])
        assertEquals(KeptSegment(1_140, 1_400, 1_140L, 1_400L), analysis.keptSegments[1])
        assertEquals(880L, analysis.skippedDurationMs)
        assertEquals(520L, analysis.keptDurationMs)
        assertEquals(880f / 1400f, analysis.trimmedFraction, 0.0001f)
        assertTrue(analysis.hasSkippableSilence)
    }

    @Test
    fun trimmer_trimRemovesSilenceAndPreservesSpeechPadding() {
        val samples = pcm(8000 to 200, 0 to 1_000, 8000 to 200)
        val trimmed = trimmer().trim(samples)
        // 200ms speech + 60ms padding + 60ms padding + 200ms speech.
        assertEquals(520, trimmed.size)
        for (i in 0 until 200) assertEquals(8000, trimmed[i].toInt())
        for (i in 200 until 260) assertEquals(0, trimmed[i].toInt())
        for (i in 260 until 320) assertEquals(0, trimmed[i].toInt())
        for (i in 320 until 520) assertEquals(8000, trimmed[i].toInt())
    }

    @Test
    fun trimmer_skipFromAndIsSilentAtRespectRegionBoundaries() {
        val analysis = trimmer().analyze(pcm(8000 to 200, 0 to 1_000, 8000 to 200))
        assertFalse(analysis.isSilentAt(259L))
        assertTrue(analysis.isSilentAt(260L))
        assertTrue(analysis.isSilentAt(1_139L))
        assertFalse(analysis.isSilentAt(1_140L))
        assertEquals(259L, analysis.skipFrom(259L))
        assertEquals(1_140L, analysis.skipFrom(260L))
        assertEquals(1_140L, analysis.skipFrom(700L))
        assertEquals(1_140L, analysis.skipFrom(1_140L))
        assertEquals(1_300L, analysis.skipFrom(1_300L))
        assertEquals(0L, analysis.skipFrom(0L))
    }

    @Test
    fun trimmer_ignoresShortSilenceBelowMinimumDuration() {
        val samples = pcm(8000 to 200, 0 to 150, 8000 to 150)
        val analysis = trimmer().analyze(samples)
        assertTrue(analysis.skippedRegions.isEmpty())
        assertEquals(1, analysis.keptSegments.size)
        assertEquals(500, analysis.keptSegments[0].endSample)
        assertArrayEquals(samples, trimmer().trim(samples))
    }

    @Test
    fun trimmer_handlesMultipleSilencesAndSilenceAtEdges() {
        val samples = pcm(
            0 to 500,
            8000 to 300,
            0 to 500,
            8000 to 300,
            0 to 400,
        )
        val analysis = trimmer().analyze(samples)
        assertEquals(3, analysis.skippedRegions.size)
        // Leading run [0,500) trimmed to [60,440)
        assertEquals(60, analysis.skippedRegions[0].startSample)
        assertEquals(440, analysis.skippedRegions[0].endSample)
        // Middle run [800,1300) trimmed to [860,1240)
        assertEquals(860, analysis.skippedRegions[1].startSample)
        assertEquals(1_240, analysis.skippedRegions[1].endSample)
        // Trailing run [1600,2000) trimmed to [1660,1940)
        assertEquals(1_660, analysis.skippedRegions[2].startSample)
        assertEquals(1_940, analysis.skippedRegions[2].endSample)
        assertEquals(4, analysis.keptSegments.size)
        val trimmed = trimmer().trim(samples)
        assertEquals(2_000 - (380 + 380 + 280), trimmed.size)
        // Each kept segment carries 60 samples of padding on both sides.
        fun assertAll(start: Int, end: Int, expected: Int) {
            for (i in start until end) assertEquals(expected, trimmed[i].toInt())
        }
        assertAll(0, 60, 0)        // leading edge padding
        assertAll(60, 120, 0)      // padding before first tone
        assertAll(120, 420, 8000)  // first tone
        assertAll(420, 480, 0)     // padding after first tone
        assertAll(480, 540, 0)     // padding before second tone
        assertAll(540, 840, 8000)  // second tone
        assertAll(840, 900, 0)     // padding after second tone
        assertAll(900, 960, 0)     // trailing edge padding
    }

    @Test
    fun trimmer_thresholdComparesWindowRms() {
        // Constant amplitude 16384 ≈ 0.5 full-scale.
        val samples = ShortArray(500) { 16_384 }
        val quiet = RmsSilenceTrimmer(
            sampleRateHz = 1_000,
            thresholdRms = 0.6f,
            minSilenceMs = 100L,
            paddingMs = 0L,
        ).analyze(samples)
        assertEquals(1, quiet.skippedRegions.size)
        assertEquals(0.5f, quiet.skippedRegions[0].rms, 0.001f)

        val audible = RmsSilenceTrimmer(
            sampleRateHz = 1_000,
            thresholdRms = 0.4f,
            minSilenceMs = 100L,
            paddingMs = 0L,
        ).analyze(samples)
        assertTrue(audible.skippedRegions.isEmpty())

        val zeros = RmsSilenceTrimmer(
            sampleRateHz = 1_000,
            thresholdRms = 0.0f,
            minSilenceMs = 100L,
            paddingMs = 0L,
        ).analyze(ShortArray(1000))
        assertTrue(zeros.skippedRegions.isEmpty())
    }

    @Test
    fun trimmer_supportsFloatArraysAndEmptyInput() {
        val floats = FloatArray(400) { i -> if (i in 100 until 300) 0f else 0.5f }
        val trimmer = RmsSilenceTrimmer(
            sampleRateHz = 1_000,
            thresholdRms = 0.05f,
            minSilenceMs = 100L,
            paddingMs = 0L,
        )
        val analysis = trimmer.analyze(floats)
        assertEquals(1, analysis.skippedRegions.size)
        assertEquals(100, analysis.skippedRegions[0].startSample)
        assertEquals(300, analysis.skippedRegions[0].endSample)
        val trimmed = trimmer.trim(floats)
        assertEquals(200, trimmed.size)
        for (value in trimmed) assertEquals(0.5f, value, 0.0001f)

        val emptyShort = trimmer.analyze(ShortArray(0))
        assertEquals(0, emptyShort.totalSamples)
        assertEquals(0L, emptyShort.totalDurationMs)
        assertTrue(emptyShort.keptSegments.isEmpty())
        assertTrue(emptyShort.skippedRegions.isEmpty())
        assertEquals(0, trimmer.trim(ShortArray(0)).size)
        val emptyFloat = trimmer.analyze(FloatArray(0))
        assertTrue(emptyFloat.keptSegments.isEmpty())
    }

    @Test
    fun trimmer_wholeBufferSilenceKeepsEdgePadding() {
        val analysis = trimmer().analyze(ShortArray(1_000))
        assertEquals(1, analysis.skippedRegions.size)
        assertEquals(60, analysis.skippedRegions[0].startSample)
        assertEquals(940, analysis.skippedRegions[0].endSample)
        assertEquals(2, analysis.keptSegments.size)
        assertEquals(0, analysis.keptSegments[0].startSample)
        assertEquals(60, analysis.keptSegments[0].endSample)
        assertEquals(940, analysis.keptSegments[1].startSample)
        assertEquals(1_000, analysis.keptSegments[1].endSample)
        assertEquals(120, trimmer().trim(ShortArray(1_000)).size)
    }

    @Test
    fun trimmer_rejectsInvalidConfiguration() {
        fun expectIllegal(block: () -> Unit) {
            var threw = false
            try {
                block()
            } catch (expected: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException", threw)
        }
        expectIllegal { RmsSilenceTrimmer(sampleRateHz = 0) }
        expectIllegal { RmsSilenceTrimmer(windowMs = 0) }
        expectIllegal { RmsSilenceTrimmer(thresholdRms = -0.1f) }
        expectIllegal { RmsSilenceTrimmer(thresholdRms = Float.NaN) }
        expectIllegal { RmsSilenceTrimmer(minSilenceMs = -1L) }
        expectIllegal { RmsSilenceTrimmer(paddingMs = -1L) }
    }

    // ── Gentle sleep timer ──────────────────────────────────────────────────

    @Test
    fun sleepTimer_countsDownThenFadesOverFinalSixtySeconds() {
        val applied = mutableListOf<Int>()
        val tracked = ElectrochromicDimmerController(onLevelApplied = { applied += it })
        val timer = GentleSleepTimer(dimmer = tracked)
        assertEquals(2, tracked.level)

        val started = timer.start(300_000L, nowMs = 0L)
        assertEquals(SleepTimerPhase.RUNNING, started.phase)
        assertEquals(300_000L, started.remainingMs)
        assertEquals(1f, started.audioVolumeScale, 0f)
        assertEquals(1f, started.displayBrightness, 0f)
        assertEquals(2, started.electrochromicLevel)
        assertTrue(started.isActive)

        val beforeFade = timer.tick(nowMs = 239_000L)
        assertEquals(SleepTimerPhase.RUNNING, beforeFade.phase)
        assertEquals(61_000L, beforeFade.remainingMs)
        assertEquals(0f, beforeFade.fadeProgress, 0f)
        assertEquals(1f, beforeFade.audioVolumeScale, 0f)
        assertEquals(1f, beforeFade.displayBrightness, 0f)
        assertEquals(2, beforeFade.electrochromicLevel)
        assertTrue(applied.isEmpty())

        val fadeStart = timer.tick(nowMs = 240_000L)
        assertEquals(SleepTimerPhase.FADING, fadeStart.phase)
        assertEquals(60_000L, fadeStart.remainingMs)
        assertEquals(0f, fadeStart.fadeProgress, 0f)
        assertEquals(1f, fadeStart.audioVolumeScale, 0f)
        assertEquals(1f, fadeStart.displayBrightness, 0f)
        assertEquals(2, fadeStart.electrochromicLevel)

        val mid = timer.tick(nowMs = 270_000L)
        assertEquals(SleepTimerPhase.FADING, mid.phase)
        assertEquals(30_000L, mid.remainingMs)
        assertEquals(0.5f, mid.fadeProgress, 0.0001f)
        assertEquals(0.5f, mid.audioVolumeScale, 0.0001f)
        assertEquals(0.575f, mid.displayBrightness, 0.0001f)
        assertEquals(3.5f, mid.electrochromicValue, 0.0001f)
        assertEquals(4, mid.electrochromicLevel)
        assertEquals(4, tracked.level)

        val almost = timer.tick(nowMs = 299_000L)
        assertEquals(SleepTimerPhase.FADING, almost.phase)
        assertEquals(1_000L, almost.remainingMs)
        assertEquals(59f / 60f, almost.fadeProgress, 0.0001f)
        assertTrue(almost.audioVolumeScale > 0f && almost.audioVolumeScale < 0.01f)

        val done = timer.tick(nowMs = 300_000L)
        assertEquals(SleepTimerPhase.COMPLETED, done.phase)
        assertEquals(0L, done.remainingMs)
        assertEquals(1f, done.fadeProgress, 0f)
        assertEquals(0f, done.audioVolumeScale, 0f)
        assertEquals(0.15f, done.displayBrightness, 0.0001f)
        assertEquals(5, done.electrochromicLevel)
        assertEquals(5, tracked.level)
        assertFalse(done.isActive)
        assertTrue(done.isCompleted)
        assertTrue(applied.isNotEmpty())
        assertEquals(applied.sorted(), applied)
        assertEquals(5, applied.last())

        val after = timer.tick(nowMs = 400_000L)
        assertEquals(done, after)
    }

    @Test
    fun sleepTimer_cancelRestoresDimmerBrightnessAndVolume() {
        val tracked = ElectrochromicDimmerController()
        val applied = mutableListOf<Int>()
        val controller = ElectrochromicDimmerController(onLevelApplied = { applied += it })
        val timer = GentleSleepTimer(dimmer = tracked)
        timer.start(300_000L, nowMs = 0L)
        timer.tick(nowMs = 270_000L)
        assertEquals(4, tracked.level)

        val cancelled = timer.cancel(nowMs = 275_000L)
        assertEquals(SleepTimerPhase.IDLE, cancelled.phase)
        assertEquals(1f, cancelled.audioVolumeScale, 0f)
        assertEquals(1f, cancelled.displayBrightness, 0f)
        assertEquals(0f, cancelled.fadeProgress, 0f)
        assertEquals(2, cancelled.electrochromicLevel)
        assertEquals(2f, cancelled.electrochromicValue, 0f)
        assertEquals(2, tracked.level)
        assertEquals(2, controller.level)

        // Cancel while already idle is a no-op reset.
        val idleAgain = timer.cancel(nowMs = 280_000L)
        assertEquals(SleepTimerPhase.IDLE, idleAgain.phase)
        assertEquals(2, tracked.level)
    }

    @Test
    fun sleepTimer_shortDurationFadesForItsWholeLength() {
        val timer = GentleSleepTimer()
        val started = timer.start(30_000L, nowMs = 0L)
        assertEquals(SleepTimerPhase.FADING, started.phase)
        assertEquals(30_000L, started.remainingMs)
        assertEquals(0f, started.fadeProgress, 0f)
        assertEquals(1f, started.audioVolumeScale, 0f)

        val half = timer.tick(nowMs = 15_000L)
        assertEquals(0.5f, half.fadeProgress, 0.0001f)
        assertEquals(0.5f, half.audioVolumeScale, 0.0001f)
        assertEquals(0.575f, half.displayBrightness, 0.0001f)

        val done = timer.tick(nowMs = 30_000L)
        assertEquals(SleepTimerPhase.COMPLETED, done.phase)
        assertEquals(0f, done.audioVolumeScale, 0f)
    }

    @Test
    fun sleepTimer_customBaseBrightnessAndClockRollback() {
        val timer = GentleSleepTimer(baseDisplayBrightness = 0.8f, minDisplayBrightness = 0.2f)
        val started = timer.start(300_000L, nowMs = 1_000L)
        assertEquals(0.8f, started.displayBrightness, 0.0001f)
        assertEquals(0.8f, timer.state.value.displayBrightness, 0.0001f)

        // Clock moving backwards clamps elapsed to zero.
        val rolledBack = timer.tick(nowMs = 500L)
        assertEquals(SleepTimerPhase.RUNNING, rolledBack.phase)
        assertEquals(300_000L, rolledBack.remainingMs)
        assertEquals(0f, rolledBack.fadeProgress, 0f)

        val mid = timer.tick(nowMs = 1_000L + 270_000L)
        assertEquals(0.8f + (0.2f - 0.8f) * 0.5f, mid.displayBrightness, 0.0001f)
        val done = timer.tick(nowMs = 301_000L)
        assertEquals(0.2f, done.displayBrightness, 0.0001f)

        // Zero / negative duration completes immediately.
        val immediate = timer.start(0L, nowMs = 302_000L)
        assertEquals(SleepTimerPhase.COMPLETED, immediate.phase)
        assertEquals(0f, immediate.audioVolumeScale, 0f)
        val restarted = timer.start(300_000L, nowMs = 310_000L)
        assertEquals(SleepTimerPhase.RUNNING, restarted.phase)
        assertEquals(0.8f, restarted.displayBrightness, 0.0001f)
    }

    @Test
    fun sleepTimer_restartMidFadeResetsProgressAndKeepsBaseLevel() {
        val tracked = ElectrochromicDimmerController()
        val timer = GentleSleepTimer(dimmer = tracked)
        timer.start(300_000L, nowMs = 0L)
        timer.tick(nowMs = 270_000L)
        assertEquals(4, tracked.level)

        val restarted = timer.start(120_000L, nowMs = 270_000L)
        assertEquals(SleepTimerPhase.RUNNING, restarted.phase)
        assertEquals(120_000L, restarted.remainingMs)
        assertEquals(1f, restarted.audioVolumeScale, 0f)
        assertEquals(1f, restarted.displayBrightness, 0f)
        assertEquals(2, restarted.electrochromicLevel)
        assertEquals(2, tracked.level)

        val done = timer.tick(nowMs = 390_000L)
        assertEquals(SleepTimerPhase.COMPLETED, done.phase)
        assertEquals(5, tracked.level)
    }

    @Test
    fun sleepTimer_fadeCurveIsSmoothstep() {
        assertEquals(0f, GentleSleepTimer.fadeCurve(0f), 0f)
        assertEquals(0.5f, GentleSleepTimer.fadeCurve(0.5f), 0.0001f)
        assertEquals(1f, GentleSleepTimer.fadeCurve(1f), 0f)
        assertEquals(0f, GentleSleepTimer.fadeCurve(-2f), 0f)
        assertEquals(1f, GentleSleepTimer.fadeCurve(3f), 0f)
        assertEquals(0.15625f, GentleSleepTimer.fadeCurve(0.25f), 0.0001f)
    }

    @Test
    fun sleepTimer_rejectsInvalidConfiguration() {
        fun expectIllegal(block: () -> Unit) {
            var threw = false
            try {
                block()
            } catch (expected: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException", threw)
        }
        expectIllegal { GentleSleepTimer(fadeWindowMs = 0L) }
        expectIllegal { GentleSleepTimer(minDisplayBrightness = -0.1f) }
        expectIllegal { GentleSleepTimer(minDisplayBrightness = 1.1f) }
        expectIllegal { GentleSleepTimer(baseDisplayBrightness = Float.NaN) }
        expectIllegal { GentleSleepTimer(baseDisplayBrightness = 2f) }
    }

    // ── Voice-note bookmarks ────────────────────────────────────────────────

    private fun bookmark(
        id: String = "b1",
        itemId: String = "ep1",
        positionMs: Long = 75_000L,
        note: String = "Remember this",
    ) = VoiceNoteBookmark(
        id = id,
        itemId = itemId,
        itemTitle = "Ep 1",
        positionMs = positionMs,
        chapterIndex = 1,
        chapterTitle = "Deep Dive",
        note = note,
        createdAtMs = 1_234L,
        durationMs = 300_000L,
    )

    @Test
    fun bookmarkCodec_roundTripsListAndArchive() {
        val bookmarks = listOf(
            bookmark(),
            bookmark(
                id = "b2",
                itemId = "ep2",
                positionMs = 12_345L,
                note = "Line one\n\"Quoted\" & \uD83C\uDFA7 \u4F60\u597D",
            ),
        )
        val rawArray = VoiceNoteBookmarkCodec.encode(bookmarks)
        assertTrue(rawArray.startsWith("["))
        assertEquals(bookmarks, VoiceNoteBookmarkCodec.decode(rawArray))

        val archiveJson = VoiceNoteBookmarkCodec.encodeArchive(bookmarks)
        assertTrue(archiveJson.contains("\"version\":1"))
        assertTrue(archiveJson.contains("\"bookmarks\""))
        assertEquals(bookmarks, VoiceNoteBookmarkCodec.decode(archiveJson))
        val archive = VoiceNoteBookmarkCodec.decodeArchive(archiveJson)
        assertNotNull(archive)
        assertEquals(1, archive!!.version)
        assertEquals(bookmarks, archive.bookmarks)
    }

    @Test
    fun bookmarkCodec_prettyPrintAndUnknownFieldsAndInvalidInput() {
        val bookmarks = listOf(bookmark())
        val pretty = VoiceNoteBookmarkCodec.encodeArchive(bookmarks, prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("\"note\": \"Remember this\""))
        assertEquals(bookmarks, VoiceNoteBookmarkCodec.decode(pretty))

        val withExtra = """
            {"version":1,"futureField":"ignored","bookmarks":[
              {"id":"x","itemId":"ep1","positionMs":42,"note":"hi","unknown":true}
            ]}
        """.trimIndent()
        val decoded = VoiceNoteBookmarkCodec.decode(withExtra)
        assertEquals(1, decoded.size)
        assertEquals("x", decoded[0].id)
        assertEquals(42L, decoded[0].positionMs)
        assertEquals("", decoded[0].itemTitle)
        assertEquals(0L, decoded[0].createdAtMs)
        assertNull(decoded[0].chapterIndex)

        assertTrue(VoiceNoteBookmarkCodec.decode("not json").isEmpty())
        assertTrue(VoiceNoteBookmarkCodec.decode("").isEmpty())
        assertTrue(VoiceNoteBookmarkCodec.decode("[]").isEmpty())
        assertNull(VoiceNoteBookmarkCodec.decodeArchive("not json"))
        assertNull(VoiceNoteBookmarkCodec.decodeArchive("   "))
        assertNotNull(VoiceNoteBookmarkCodec.decodeArchive("[]"))
        assertTrue(VoiceNoteBookmarkCodec.decodeArchive("[]")!!.bookmarks.isEmpty())
        // Missing required field fails gracefully.
        assertTrue(VoiceNoteBookmarkCodec.decode("""[{"id":"x"}]""").isEmpty())
    }

    // ── Deck: feed + transport + chapters + speed ───────────────────────────

    private fun twoItemFeed(): PodcastFeed = PodcastFeed(
        format = FeedFormat.RSS,
        title = "Deck Feed",
        items = listOf(
            FeedItem(
                id = "ep1",
                title = "Ep 1",
                audioUrl = "https://cdn.example.com/ep1.mp3",
                durationMs = 300_000L,
            ),
            FeedItem(
                id = "ep2",
                title = "Ep 2",
                audioUrl = "https://cdn.example.com/ep2.mp3",
                durationMs = 120_000L,
            ),
        ),
    )

    @Test
    fun deck_loadFeedAutoSelectsFirstItemAndSelectorsWork() {
        val deck = SpatialPodcastAudiobookDeck()
        val feed = deck.loadFeed(rssFeedXml, nowMs = 0L)
        assertEquals(2, feed.items.size)
        val state = deck.state.value
        assertEquals(feed, state.feed)
        assertEquals(0, state.itemIndex)
        assertEquals("ep-001", state.currentItem!!.id)
        assertEquals(3_723_000L, state.durationMs)
        assertEquals(0L, state.positionMs)
        assertFalse(state.isPlaying)

        assertTrue(deck.setFeed(twoItemFeed(), nowMs = 0L).itemIndex == 0)
        assertTrue(deck.nextItem(nowMs = 0L))
        assertEquals("ep2", deck.state.value.currentItem!!.id)
        assertEquals(120_000L, deck.state.value.durationMs)
        assertFalse(deck.nextItem(nowMs = 0L))
        assertTrue(deck.previousItem(nowMs = 0L))
        assertEquals("ep1", deck.state.value.currentItem!!.id)
        assertFalse(deck.previousItem(nowMs = 0L))

        assertFalse(deck.selectItem(99))
        assertTrue(deck.selectItem(1))
        assertEquals("ep2", deck.state.value.currentItem!!.id)
        assertTrue(deck.selectItemById("ep1"))
        assertEquals("ep1", deck.state.value.currentItem!!.id)
        assertFalse(deck.selectItemById("missing"))

        val emptyDeck = SpatialPodcastAudiobookDeck()
        assertFalse(emptyDeck.play(nowMs = 0L))
        assertFalse(emptyDeck.nextItem(nowMs = 0L))
        assertNull(emptyDeck.addVoiceNote("hi", nowMs = 0L))
        assertEquals("Untitled Feed", emptyDeck.loadFeed("", nowMs = 0L).title)
        assertEquals(-1, emptyDeck.state.value.itemIndex)
    }

    @Test
    fun deck_playTickPauseSeekAndSpeedAffectPosition() {
        val deck = SpatialPodcastAudiobookDeck()
        deck.setFeed(twoItemFeed(), nowMs = 0L)

        assertTrue(deck.play(nowMs = 0L))
        assertTrue(deck.state.value.isPlaying)
        assertEquals(1_000L, deck.tick(nowMs = 1_000L).positionMs)

        assertEquals(2.0f, deck.setSpeed(2.0f), 0f)
        val ticked = deck.tick(nowMs = 2_000L)
        assertEquals(3_000L, ticked.positionMs)

        deck.pause(nowMs = 2_000L)
        assertFalse(deck.state.value.isPlaying)
        assertEquals(3_000L, deck.tick(nowMs = 5_000L).positionMs)

        assertEquals(1.5f, deck.setSpeed(1.5f), 0f)
        deck.play(nowMs = 5_000L)
        assertEquals(3_000L + 1_500L, deck.tick(nowMs = 6_000L).positionMs)
        assertEquals(false, deck.togglePlay(nowMs = 6_000L))
        assertEquals(true, deck.togglePlay(nowMs = 6_000L))
        deck.pause(nowMs = 6_000L)

        // Direct deterministic stepping: 2x speed advances 2x real time.
        deck.setSpeed(2.0f)
        deck.seekTo(0L)
        deck.play(nowMs = 0L)
        assertEquals(4_000L, deck.advancePlayback(2_000L).positionMs)

        // Seeking clamps and snaps the playhead to the end -> pauses.
        val clampedLow = deck.seekTo(-500L)
        assertEquals(0L, clampedLow.positionMs)
        assertTrue(clampedLow.isPlaying)
        val clampedHigh = deck.seekTo(999_999L)
        assertEquals(300_000L, clampedHigh.positionMs)
        assertFalse(clampedHigh.isPlaying)
        assertEquals(0L, clampedHigh.remainingMs)

        // skipBy is relative and clamps.
        deck.seekTo(100_000L)
        assertEquals(115_000L, deck.skipBy(15_000L).positionMs)
        assertEquals(0L, deck.skipBy(-999_999L).positionMs)
        assertEquals(0L, deck.skipBy(-10L).positionMs)

        // Replaying at the end restarts from zero.
        deck.seekTo(300_000L)
        assertTrue(deck.play(nowMs = 10_000L))
        assertEquals(0L, deck.state.value.positionMs)
        assertEquals(200L, deck.tick(nowMs = 10_100L).positionMs)

        // setDuration clamps the playhead and rebuilds chapter ends.
        deck.pause(nowMs = 10_100L)
        deck.setChapters(listOf(ChapterMarker("A", 0L), ChapterMarker("B", 50_000L)))
        val shrunk = deck.setDuration(40_000L)
        assertEquals(40_000L, shrunk.durationMs)
        assertEquals(1, shrunk.chapters.size)
        assertEquals(40_000L, shrunk.chapters[0].endMs)
        assertEquals(200L, shrunk.positionMs)

        // Shrinking below the playhead clamps the position to the new duration.
        deck.seekTo(30_000L)
        assertEquals(30_000L, deck.seekTo(30_000L).positionMs)
        val tiny = deck.setDuration(10_000L)
        assertEquals(10_000L, tiny.positionMs)
    }

    @Test
    fun deck_speedControlsClampAndPresetSteps() {
        val deck = SpatialPodcastAudiobookDeck()
        deck.setFeed(twoItemFeed(), nowMs = 0L)
        assertEquals(0.75f, deck.setSpeed(0.1f), 0f)
        assertEquals(3.0f, deck.setSpeed(99f), 0f)
        assertEquals(1.0f, deck.setSpeed(Float.NaN), 0f)
        assertEquals(1.25f, deck.speedUp(), 0f)
        assertEquals(1.5f, deck.speedUp(), 0f)
        assertEquals(1.25f, deck.speedDown(), 0f)
        assertEquals(1.0f, deck.speedDown(), 0f)
        assertEquals(0.75f, deck.speedDown(), 0f)
        assertEquals(0.75f, deck.speedDown(), 0f)
        deck.setSpeed(3.0f)
        assertEquals(3.0f, deck.speedUp(), 0f)

        deck.setSpeed(0.75f)
        deck.play(nowMs = 0L)
        assertEquals(750L, deck.advancePlayback(1_000L).positionMs)
    }

    @Test
    fun deck_chapterNavigationSeeksAndRestartsIntelligently() {
        val deck = SpatialPodcastAudiobookDeck()
        deck.setFeed(twoItemFeed(), nowMs = 0L)
        val updated = deck.setChapters(
            listOf(
                ChapterMarker("Intro", 0L),
                ChapterMarker("Middle", 60_000L),
                ChapterMarker("Finale", 180_000L),
            ),
        )
        assertEquals(3, updated.chapters.size)
        assertEquals(0, updated.currentChapterIndex)
        assertEquals("Intro", updated.currentChapter!!.title)

        assertTrue(deck.seekToChapter(1))
        assertEquals(60_000L, deck.state.value.positionMs)
        assertEquals(1, deck.state.value.currentChapterIndex)
        assertFalse(deck.seekToChapter(9))
        assertFalse(deck.seekToChapter(-1))

        assertTrue(deck.nextChapter())
        assertEquals(180_000L, deck.state.value.positionMs)
        assertEquals(2, deck.state.value.currentChapterIndex)
        assertFalse(deck.nextChapter())

        deck.seekTo(190_000L)
        assertTrue(deck.previousChapter())
        assertEquals(180_000L, deck.state.value.positionMs)

        assertTrue(deck.previousChapter())
        assertEquals(60_000L, deck.state.value.positionMs)
        assertEquals(1, deck.state.value.currentChapterIndex)

        assertTrue(deck.previousChapter(restartThresholdMs = 3_000L))
        assertEquals(0L, deck.state.value.positionMs)
        assertFalse(deck.previousChapter())

        // Before first marker, nextChapter goes to the first marker.
        deck.setChapters(listOf(ChapterMarker("Later", 50_000L), ChapterMarker("End", 100_000L)))
        deck.seekTo(10_000L)
        assertEquals(-1, deck.state.value.currentChapterIndex)
        assertTrue(deck.nextChapter())
        assertEquals(50_000L, deck.state.value.positionMs)
        assertTrue(deck.previousChapter())
        assertEquals(0L, deck.state.value.positionMs)

        deck.clearChapters()
        assertTrue(deck.state.value.chapters.isEmpty())
        assertFalse(deck.nextChapter())
        deck.seekTo(1_000L)
        assertTrue(deck.previousChapter())
        assertEquals(0L, deck.state.value.positionMs)
        assertFalse(deck.previousChapter())

        // Selecting a new item clears chapters and keeps speed/bookmarks.
        deck.setSpeed(1.5f)
        deck.nextItem()
        assertEquals("ep2", deck.state.value.currentItem!!.id)
        assertTrue(deck.state.value.chapters.isEmpty())
        assertEquals(1.5f, deck.state.value.speed, 0f)
        assertEquals(-1, deck.state.value.currentChapterIndex)
    }

    // ── Deck: silence skipping integration ──────────────────────────────────

    private fun silenceDeck(): SpatialPodcastAudiobookDeck {
        val deck = SpatialPodcastAudiobookDeck(trimmer = trimmer())
        deck.setFeed(
            PodcastFeed(
                format = FeedFormat.RSS,
                title = "Silence Feed",
                items = listOf(FeedItem(id = "s1", title = "Tone & Gaps", durationMs = 0L)),
            ),
            nowMs = 0L,
        )
        return deck
    }

    @Test
    fun deck_analyzeSilenceAdoptsDurationAndEnablesSkip() {
        val deck = silenceDeck()
        val analysis = deck.analyzeSilence(pcm(8000 to 200, 0 to 1_000, 8000 to 200))
        val state = deck.state.value
        assertEquals(analysis, state.silenceAnalysis)
        assertEquals(1_400L, state.durationMs)
        assertTrue(state.silenceSkipEnabled)
        assertEquals(0L, state.positionMs)
        assertFalse(analysis.isSilentAt(0L))
    }

    @Test
    fun deck_advanceSkipsSilenceForFreeAndTracksSavedAudio() {
        val deck = silenceDeck()
        deck.analyzeSilence(pcm(8000 to 200, 0 to 1_000, 8000 to 200))
        deck.play(nowMs = 0L)

        assertEquals(100L, deck.advancePlayback(100L).positionMs)
        assertEquals(0L, deck.state.value.silenceSavedMs)

        // Reaching the silence edge snaps through the whole region for free.
        val snapped = deck.advancePlayback(160L)
        assertEquals(1_140L, snapped.positionMs)
        assertEquals(880L, snapped.silenceSavedMs)
        assertTrue(snapped.isPlaying)

        val after = deck.advancePlayback(100L)
        assertEquals(1_240L, after.positionMs)
        assertEquals(880L, after.silenceSavedMs)

        // Jumping past the end clamps to the duration and stops playback.
        val longStep = deck.advancePlayback(500L)
        assertEquals(1_400L, longStep.positionMs)
        assertEquals(880L, longStep.silenceSavedMs)
        assertFalse(longStep.isPlaying)
    }

    @Test
    fun deck_seekSnapsOutOfSilenceOnlyWhenSkipEnabled() {
        val deck = silenceDeck()
        deck.analyzeSilence(pcm(8000 to 200, 0 to 1_000, 8000 to 200))
        assertEquals(1_140L, deck.seekTo(300L).positionMs)

        val disabled = deck.setSilenceSkipEnabled(false)
        assertFalse(disabled.silenceSkipEnabled)
        assertEquals(300L, deck.seekTo(300L).positionMs)
        deck.play(nowMs = 0L)
        assertEquals(400L, deck.advancePlayback(100L).positionMs)
        assertEquals(0L, deck.state.value.silenceSavedMs)

        val reenabled = deck.setSilenceSkipEnabled(true)
        assertTrue(reenabled.silenceSkipEnabled)
        assertEquals(1_140L, reenabled.positionMs)

        val cleared = deck.clearSilenceAnalysis()
        assertNull(cleared.silenceAnalysis)
        assertEquals(300L, deck.seekTo(300L).positionMs)
        deck.play(nowMs = 0L)
        assertEquals(400L, deck.advancePlayback(100L).positionMs)
    }

    @Test
    fun deck_tickAdvancesPlaybackAcrossSilenceAndRespectsEnd() {
        val deck = silenceDeck()
        deck.analyzeSilence(pcm(8000 to 200, 0 to 1_000, 8000 to 200))
        deck.play(nowMs = 0L)

        val first = deck.tick(nowMs = 200L)
        assertEquals(200L, first.positionMs)
        assertEquals(0L, first.silenceSavedMs)

        val second = deck.tick(nowMs = 400L)
        // From 200ms, 200ms of wall time reaches 260ms, skips to 1140ms, plays 140ms.
        assertEquals(1_280L, second.positionMs)
        assertEquals(880L, second.silenceSavedMs)
        assertTrue(second.isPlaying)

        val nearEnd = deck.seekTo(1_300L)
        assertTrue(nearEnd.isPlaying)
        val ended = deck.tick(nowMs = 1_000L)
        // delta from 400 to 1000 = 600ms -> clamped to duration 1400ms (300ms after 1300? actually 1300+600 > 1400)
        assertEquals(1_400L, ended.positionMs)
        assertFalse(ended.isPlaying)
        assertEquals(0L, ended.remainingMs)
    }

    @Test
    fun deck_trimSilenceDelegatesToConfiguredTrimmer() {
        val deck = silenceDeck()
        val trimmed = deck.trimSilence(pcm(8000 to 200, 0 to 1_000, 8000 to 200))
        assertEquals(520, trimmed.size)
        assertEquals(8000, trimmed[0].toInt())
        assertEquals(0, trimmed[230].toInt())
        assertEquals(8000, trimmed[400].toInt())
    }

    // ── Deck: sleep timer integration ───────────────────────────────────────

    @Test
    fun deck_sleepTimerFadesEffectiveVolumeBrightnessAndDimmerAndPausesPlayback() {
        val dimmer = ElectrochromicDimmerController()
        val deck = SpatialPodcastAudiobookDeck(dimmer = dimmer)
        deck.setFeed(
            PodcastFeed(
                format = FeedFormat.RSS,
                title = "Sleep Feed",
                items = listOf(FeedItem(id = "long", title = "Long Read", durationMs = 600_000L)),
            ),
            nowMs = 0L,
        )
        deck.setVolume(0.8f)
        assertEquals(0.8f, deck.setVolume(0.8f), 0f)
        assertEquals(1.0f, deck.setVolume(9f), 0f)
        assertEquals(0.8f, deck.setVolume(0.8f), 0f)

        deck.play(nowMs = 0L)
        val started = deck.startSleepTimer(300_000L, nowMs = 0L)
        assertEquals(SleepTimerPhase.RUNNING, started.phase)
        assertEquals(started, deck.state.value.sleepTimer)
        assertEquals(0.8f, deck.state.value.effectiveVolume, 0.0001f)
        assertEquals(1f, deck.state.value.effectiveDisplayBrightness, 0f)
        assertEquals(2, deck.state.value.effectiveElectrochromicLevel)

        val beforeFade = deck.tick(nowMs = 240_000L)
        assertEquals(240_000L, beforeFade.positionMs)
        assertEquals(SleepTimerPhase.FADING, beforeFade.sleepTimer.phase)
        assertEquals(0.8f, beforeFade.effectiveVolume, 0.0001f)
        assertEquals(1f, beforeFade.effectiveDisplayBrightness, 0f)
        assertEquals(2, beforeFade.effectiveElectrochromicLevel)
        assertEquals(2, dimmer.level)

        val mid = deck.tick(nowMs = 270_000L)
        assertEquals(270_000L, mid.positionMs)
        assertEquals(0.5f, mid.sleepTimer.fadeProgress, 0.0001f)
        assertEquals(0.4f, mid.effectiveVolume, 0.0001f)
        assertEquals(0.575f, mid.effectiveDisplayBrightness, 0.0001f)
        assertEquals(4, mid.effectiveElectrochromicLevel)
        assertEquals(4, dimmer.level)
        assertTrue(mid.isPlaying)

        val done = deck.tick(nowMs = 300_000L)
        assertEquals(300_000L, done.positionMs)
        assertEquals(SleepTimerPhase.COMPLETED, done.sleepTimer.phase)
        assertFalse(done.isPlaying)
        assertEquals(0f, done.effectiveVolume, 0f)
        assertEquals(0.15f, done.effectiveDisplayBrightness, 0.0001f)
        assertEquals(5, done.effectiveElectrochromicLevel)
        assertEquals(5, dimmer.level)

        // Playback restarts with the sleep timer reset and dimmer restored.
        assertTrue(deck.play(nowMs = 310_000L))
        val resumed = deck.state.value
        assertEquals(SleepTimerPhase.IDLE, resumed.sleepTimer.phase)
        assertTrue(resumed.isPlaying)
        assertEquals(0.8f, resumed.effectiveVolume, 0.0001f)
        assertEquals(1f, resumed.effectiveDisplayBrightness, 0f)
        assertEquals(2, resumed.effectiveElectrochromicLevel)
        assertEquals(2, dimmer.level)
    }

    @Test
    fun deck_cancelSleepTimerRestoresStateAndKeepsPlayback() {
        val dimmer = ElectrochromicDimmerController()
        val deck = SpatialPodcastAudiobookDeck(dimmer = dimmer)
        deck.setFeed(twoItemFeed(), nowMs = 0L)
        deck.play(nowMs = 0L)
        deck.startSleepTimer(300_000L, nowMs = 0L)
        deck.tick(nowMs = 270_000L)
        assertEquals(4, dimmer.level)

        val cancelled = deck.cancelSleepTimer(nowMs = 275_000L)
        assertEquals(SleepTimerPhase.IDLE, cancelled.phase)
        assertEquals(2, dimmer.level)
        assertEquals(1f, deck.state.value.effectiveVolume, 0f)
        assertEquals(1f, deck.state.value.effectiveDisplayBrightness, 0f)
        assertEquals(2, deck.state.value.effectiveElectrochromicLevel)
        assertTrue(deck.state.value.isPlaying)

        // A timer that expires between ticks only advances playback to its end time.
        deck.startSleepTimer(1_000L, nowMs = 275_000L)
        val ticked = deck.tick(nowMs = 277_000L)
        assertEquals(276_000L, ticked.positionMs)
        assertFalse(ticked.isPlaying)
        assertEquals(SleepTimerPhase.COMPLETED, ticked.sleepTimer.phase)
    }

    // ── Deck: voice-note bookmarks ──────────────────────────────────────────

    @Test
    fun deck_addVoiceNoteCapturesTimestampChapterAndItem() {
        val deck = SpatialPodcastAudiobookDeck()
        deck.setFeed(twoItemFeed(), nowMs = 0L)
        deck.setChapters(listOf(ChapterMarker("Intro", 0L), ChapterMarker("Deep Dive", 60_000L)))
        deck.seekTo(75_000L)

        assertNull(deck.addVoiceNote("   ", nowMs = 1_000L))
        val bookmark = deck.addVoiceNote("  Great point about spatial audio  ", nowMs = 1_234L)
        assertNotNull(bookmark)
        bookmark!!
        assertEquals("ep1", bookmark.itemId)
        assertEquals("Ep 1", bookmark.itemTitle)
        assertEquals(75_000L, bookmark.positionMs)
        assertEquals(1, bookmark.chapterIndex)
        assertEquals("Deep Dive", bookmark.chapterTitle)
        assertEquals("Great point about spatial audio", bookmark.note)
        assertEquals(1_234L, bookmark.createdAtMs)
        assertEquals(300_000L, bookmark.durationMs)
        assertTrue(bookmark.id.startsWith("note-"))

        val introNote = deck.addVoiceNote("Overture", nowMs = 2_000L, positionMs = 5_000L)
        assertNotNull(introNote)
        assertEquals(0, introNote!!.chapterIndex)
        assertEquals("Intro", introNote.chapterTitle)
        assertEquals(5_000L, introNote.positionMs)

        // Position is clamped to the item duration.
        val clamped = deck.addVoiceNote("Ending", nowMs = 3_000L, positionMs = 999_999L)
        assertEquals(300_000L, clamped!!.positionMs)
        assertEquals(1, clamped.chapterIndex)
        assertEquals("Deep Dive", clamped.chapterTitle)

        val state = deck.state.value
        assertEquals(3, state.bookmarks.size)
        assertEquals(3, state.currentItemBookmarks.size)
        assertEquals(3, state.bookmarks.map { it.id }.distinct().size)

        assertFalse(deck.deleteBookmark("missing"))
        assertTrue(deck.deleteBookmark(bookmark.id))
        assertEquals(2, deck.state.value.bookmarks.size)
        assertFalse(deck.state.value.bookmarks.any { it.id == bookmark.id })
    }

    @Test
    fun deck_exportImportBookmarksAndSeekAcrossItems() {
        val deck = SpatialPodcastAudiobookDeck()
        deck.setFeed(twoItemFeed(), nowMs = 0L)
        deck.seekTo(75_000L)
        val ep1Note = deck.addVoiceNote("First note", nowMs = 1_000L)!!

        deck.selectItem(1)
        assertEquals("ep2", deck.state.value.currentItem!!.id)
        assertEquals(0, deck.state.value.currentItemBookmarks.size)
        assertEquals(1, deck.state.value.bookmarks.size)
        deck.seekTo(50_000L)
        val ep2Note = deck.addVoiceNote("Second note", nowMs = 2_000L)!!
        assertEquals(1, deck.state.value.currentItemBookmarks.size)

        val exported = deck.exportBookmarksJson()
        assertTrue(exported.contains("\"version\":1"))
        assertTrue(exported.contains("First note"))
        assertEquals(listOf(ep1Note, ep2Note), VoiceNoteBookmarkCodec.decode(exported))

        // Jumping to a bookmark switches to the right item, then seeks.
        assertTrue(deck.seekToBookmark(ep1Note.id))
        assertEquals("ep1", deck.state.value.currentItem!!.id)
        assertEquals(75_000L, deck.state.value.positionMs)
        assertTrue(deck.seekToBookmark(ep2Note.id))
        assertEquals("ep2", deck.state.value.currentItem!!.id)
        assertEquals(50_000L, deck.state.value.positionMs)
        assertFalse(deck.seekToBookmark("missing"))

        // Import replaces bookmarks, sorts them, sanitizes, and ignores garbage.
        val sorted = deck.importBookmarksJson(
            """
                {"version":1,"bookmarks":[
                  {"id":"b2","itemId":"ep1","positionMs":-5,"note":"  late  ","createdAtMs":9},
                  {"id":"b1","itemId":"ep2","positionMs":100,"note":"early","createdAtMs":10},
                  {"id":"","itemId":"ep1","positionMs":1,"note":"dropped"},
                  {"id":"b3","itemId":"ep2","positionMs":2,"note":"   "}
                ]}
            """.trimIndent(),
        )
        assertEquals(2, sorted)
        val bookmarks = deck.state.value.bookmarks
        assertEquals(listOf("b2", "b1"), bookmarks.map { it.id })
        assertEquals(0L, bookmarks[0].positionMs)
        assertEquals("late", bookmarks[0].note)
        assertEquals(listOf("b2", "b1"), deck.state.value.bookmarks.map { it.id })

        val invalidCount = deck.importBookmarksJson("{not valid json")
        assertEquals(0, invalidCount)
        assertEquals(2, deck.state.value.bookmarks.size)

        val emptyCount = deck.importBookmarksJson("[]")
        assertEquals(0, emptyCount)
        assertTrue(deck.state.value.bookmarks.isEmpty())
    }

    @Test
    fun deck_preservesSpeedBookmarksAndTimerStateAcrossItemSwitch() {
        val deck = SpatialPodcastAudiobookDeck()
        deck.setFeed(twoItemFeed(), nowMs = 0L)
        deck.setSpeed(1.75f)
        deck.startSleepTimer(300_000L, nowMs = 0L)
        deck.seekTo(10_000L)
        val note = deck.addVoiceNote("Keep me", nowMs = 5L, positionMs = 10_000L)!!
        deck.nextItem(nowMs = 0L)
        val state = deck.state.value
        assertEquals(1.75f, state.speed, 0f)
        assertEquals(listOf(note), state.bookmarks)
        assertEquals(SleepTimerPhase.RUNNING, state.sleepTimer.phase)
        assertEquals(300_000L, state.sleepTimer.remainingMs)
        assertEquals(0L, state.positionMs)
    }
}
