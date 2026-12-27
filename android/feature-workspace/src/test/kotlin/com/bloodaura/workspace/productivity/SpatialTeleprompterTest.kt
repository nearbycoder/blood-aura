package com.bloodaura.workspace.productivity

import com.bloodaura.core.hardware.DimmerSource
import com.bloodaura.core.hardware.ElectrochromicDimmerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialTeleprompterTest {

    private val slideScript = """
        [SLIDE 1: Intro]
        One two three.
        [SLIDE 2: Demo]
        Four five six.
        [SLIDE 3: Wrap]
        Seven eight.
    """.trimIndent()

    private val twentyWords =
        "alpha bravo charlie delta echo foxtrot golf hotel india juliet " +
            "kilo lima mike november oscar papa quebec romeo sierra tango"

    private fun engine(
        script: String,
        wpm: Int = SpatialTeleprompter.DEFAULT_WPM,
        mode: PacingMode = PacingMode.CONSTANT_WPM,
        lookahead: Int = SpatialTeleprompter.DEFAULT_LOOKAHEAD_WORDS,
    ): SpatialTeleprompter = SpatialTeleprompter(
        initialScript = script,
        initialWpm = wpm,
        initialPacingMode = mode,
        lookaheadWords = lookahead,
    )

    private fun assertNear(expected: Double, actual: Double, tolerance: Double = 1e-6) {
        assertEquals(expected, actual, tolerance)
    }

    // ── Parser: words, slides, cues, timing ─────────────────────────────────

    @Test
    fun parseBasicWordsAndImplicitSlide() {
        val script = TeleprompterScriptParser.parse("Hello, world! This is a test.")
        assertEquals(6, script.wordCount)
        assertEquals(listOf("Hello,", "world!", "This", "is", "a", "test."), script.wordTexts)
        assertTrue(script.cues.isEmpty())
        assertEquals(1, script.slides.size)
        assertEquals(1, script.slides[0].number)
        assertEquals("Opening", script.slides[0].title)
        assertEquals("Slide 1: Opening", script.slides[0].banner)
        assertEquals(0, script.slides[0].startWordIndex)
        assertEquals(6, script.slides[0].endWordIndexExclusive)
        assertEquals(6, script.tokens.count { it.isWord })
        assertEquals(0, script.tokens.count { it.isCue })
    }

    @Test
    fun parserCountsWordsExactAndIgnoresPunctuationAndCues() {
        val script = TeleprompterScriptParser.parse(
            "[SLIDE 1: Intro]\nHello — world ... 42 [PAUSE 1s] [EMPHASIS]go[/EMPHASIS] now",
        )
        assertEquals(listOf("Hello", "world", "42", "go", "now"), script.wordTexts)
        assertEquals(5, script.wordCount)
        assertEquals(3, TeleprompterScriptParser.countWords("Hello — world ... 42"))
        assertEquals(3, TeleprompterScriptParser.countWords("[SLIDE 1: Intro] One two [PAUSE 2s] three"))
        assertEquals(0, TeleprompterScriptParser.countWords("   — ...  "))
    }

    @Test
    fun parseSlideCuesWithRangesAndBanners() {
        val script = TeleprompterScriptParser.parse(slideScript)
        assertEquals(8, script.wordCount)
        assertEquals(listOf("One", "two", "three.", "Four", "five", "six.", "Seven", "eight."), script.wordTexts)
        assertEquals(3, script.slides.size)
        assertEquals("Slide 1: Intro", script.slides[0].banner)
        assertEquals("Slide 2: Demo", script.slides[1].banner)
        assertEquals("Slide 3: Wrap", script.slides[2].banner)
        assertEquals(0, script.slides[0].startWordIndex)
        assertEquals(3, script.slides[0].endWordIndexExclusive)
        assertEquals(3, script.slides[1].startWordIndex)
        assertEquals(6, script.slides[1].endWordIndexExclusive)
        assertEquals(6, script.slides[2].startWordIndex)
        assertEquals(8, script.slides[2].endWordIndexExclusive)
        assertEquals(listOf(3, 3, 2), script.slides.map { it.wordCount })
        assertEquals(3, script.cues.count { it.type == PrompterCueType.SLIDE })
        assertEquals(0, script.slideIndexForWord(0))
        assertEquals(1, script.slideIndexForWord(3))
        assertEquals(2, script.slideIndexForWord(7))
    }

    @Test
    fun parseNextSlideAutoNumbers() {
        val script = TeleprompterScriptParser.parse(
            "[SLIDE 1: Intro]\nOne two.\n[NEXT_SLIDE]\nThree four five.",
        )
        assertEquals(5, script.wordCount)
        assertEquals(2, script.slides.size)
        assertEquals(1, script.slides[0].number)
        assertEquals("Intro", script.slides[0].title)
        assertEquals(2, script.slides[1].number)
        assertEquals("", script.slides[1].title)
        assertEquals("Slide 2", script.slides[1].banner)
        assertEquals(2, script.slides[1].startWordIndex)
        assertEquals(5, script.slides[1].endWordIndexExclusive)
        val nextCue = script.cues.first { it.type == PrompterCueType.NEXT_SLIDE }
        assertEquals(2, nextCue.slideNumber)
        assertEquals("NEXT_SLIDE", nextCue.raw)
    }

    @Test
    fun parseSlideWithoutTitle() {
        val script = TeleprompterScriptParser.parse("[SLIDE 2]\nHello there")
        assertEquals(1, script.slides.size)
        assertEquals(2, script.slides[0].number)
        assertEquals("", script.slides[0].title)
        assertEquals("Slide 2", script.slides[0].banner)
        assertEquals(2, script.wordCount)
    }

    @Test
    fun parsePauseSecondsAndEstimatedDuration() {
        val script = TeleprompterScriptParser.parse("[PAUSE 2s]\nOne two", 145)
        assertEquals(2, script.wordCount)
        assertEquals(1, script.pausePoints.size)
        assertEquals(0, script.pausePoints[0].beforeWordIndex)
        assertNear(2.0, script.pausePoints[0].seconds)
        val pauseCue = script.cues.single()
        assertEquals(PrompterCueType.PAUSE, pauseCue.type)
        assertNear(2.0, pauseCue.pauseSeconds)
        // 2 words at 145 WPM ≈ 0.827586s + 2s hold.
        assertNear(2.0 + 2.0 * 60.0 / 145.0, script.estimatedDurationSec)
        assertNear(2.0 + 2.0 * 60.0 / 145.0, script.estimatedDurationSecAt(145))
    }

    @Test
    fun parsePauseMillisecondsAndDefaultPause() {
        val script = TeleprompterScriptParser.parse("One [PAUSE 500ms] two [PAUSE] three")
        assertEquals(2, script.pausePoints.size)
        assertNear(0.5, script.pausePoints[0].seconds)
        assertEquals(1, script.pausePoints[0].beforeWordIndex)
        assertNear(1.0, script.pausePoints[1].seconds)
        assertEquals(2, script.pausePoints[1].beforeWordIndex)
        assertNear(1.5, script.totalPauseSec)
        val pauses = script.cues.filter { it.type == PrompterCueType.PAUSE }
        assertEquals(2, pauses.size)
        assertNear(0.5, pauses[0].pauseSeconds)
        assertNear(1.0, pauses[1].pauseSeconds)
        assertEquals(3, script.wordCount)
    }

    @Test
    fun parseEmphasisUntilClosingTag() {
        val script = TeleprompterScriptParser.parse("[EMPHASIS]very important[/EMPHASIS] point")
        assertEquals(3, script.wordCount)
        assertEquals(listOf(true, true, false), script.words.map { it.emphasized })
        assertEquals(listOf(PrompterCueType.EMPHASIS, PrompterCueType.EMPHASIS_END), script.cues.map { it.type })
        assertEquals(listOf(true, true, false), script.tokens.filter { it.isWord }.map { it.emphasized })
    }

    @Test
    fun parseEmphasisClearsAtNewline() {
        val script = TeleprompterScriptParser.parse("[EMPHASIS]key point\nnormal words")
        assertEquals(listOf("key", "point", "normal", "words"), script.wordTexts)
        assertEquals(listOf(true, true, false, false), script.words.map { it.emphasized })
        assertEquals(listOf(PrompterCueType.EMPHASIS), script.cues.map { it.type })
    }

    @Test
    fun parseTokenStreamOrderAndIndices() {
        val script = TeleprompterScriptParser.parse(
            "[SLIDE 1: Intro]\nHello [PAUSE 1s] world [EMPHASIS]now[/EMPHASIS]",
        )
        assertEquals(7, script.tokens.size)
        assertEquals(
            listOf(
                PrompterTokenKind.CUE,
                PrompterTokenKind.WORD,
                PrompterTokenKind.CUE,
                PrompterTokenKind.WORD,
                PrompterTokenKind.CUE,
                PrompterTokenKind.WORD,
                PrompterTokenKind.CUE,
            ),
            script.tokens.map { it.kind },
        )
        assertEquals(listOf(0, 1, 2), script.tokens.filter { it.isWord }.map { it.wordIndex })
        assertEquals(listOf("Hello", "world", "now"), script.tokens.filter { it.isWord }.map { it.text })
        assertEquals(listOf("now"), script.tokens.filter { it.isWord && it.emphasized }.map { it.text })
        assertNull(script.tokens[0].wordIndex)
        assertNotNull(script.tokens[0].cue)
    }

    @Test
    fun parseTimingIncludesPausesAt120Wpm() {
        val script = TeleprompterScriptParser.parse("One [PAUSE 2s] two three", 120)
        assertEquals(3, script.wordCount)
        val words = script.words
        assertNear(0.0, words[0].estimatedStartSec)
        assertNear(0.5, words[0].estimatedEndSec)
        assertNear(2.5, words[1].estimatedStartSec)
        assertNear(3.0, words[1].estimatedEndSec)
        assertNear(3.0, words[2].estimatedStartSec)
        assertNear(3.5, words[2].estimatedEndSec)
        assertNear(3.5, script.estimatedDurationSec)
        val pauseToken = script.tokens.first { it.cue?.type == PrompterCueType.PAUSE }
        assertNear(0.5, pauseToken.estimatedStartSec)
        assertNear(2.5, pauseToken.estimatedEndSec)
    }

    @Test
    fun parserClampsWpmToSupportedRange() {
        assertEquals(240, TeleprompterScriptParser.parse("One two", 500).wpm)
        assertEquals(80, TeleprompterScriptParser.parse("One two", 5).wpm)
        assertEquals(145, TeleprompterScriptParser.parse("One two").wpm)
    }

    @Test
    fun parserDropsUnknownBracketDirections() {
        val script = TeleprompterScriptParser.parse("Hello [STAGE WHISPER] world")
        assertEquals(listOf("Hello", "world"), script.wordTexts)
        assertEquals(2, script.wordCount)
        assertTrue(script.cues.isEmpty())
    }

    @Test
    fun estimatedDurationAtWpmAndHelperFunctions() {
        val script = TeleprompterScriptParser.parse("One two three four", 145)
        assertNear(4.0 * 60.0 / 145.0, script.speakingDurationSec)
        assertNear(2.0, script.estimatedDurationSecAt(120))
        assertNear(1.0, script.estimatedDurationSecAt(240))
        assertNear(2.0, TeleprompterScriptParser.estimateSpeakingSeconds(4, 120))
        assertNear(0.0, TeleprompterScriptParser.estimateSpeakingSeconds(-5, 120))
        assertNear(0.0, TeleprompterScriptParser.estimateSpeakingSeconds(0, 120))
    }

    @Test
    fun parseEmptyScriptIsSafe() {
        val script = TeleprompterScriptParser.parse("")
        assertEquals(0, script.wordCount)
        assertEquals(0, script.cueCount)
        assertTrue(script.tokens.isEmpty())
        assertTrue(script.slides.isEmpty())
        assertNear(0.0, script.estimatedDurationSec)
        assertNear(0.0, script.estimatedDurationSecAt(120))
        assertEquals(-1, script.slideIndexForWord(0))
        assertEquals(0, TeleprompterScriptParser.parse("   \n\t  ").wordCount)
    }

    @Test
    fun trailingPauseRecordedBeforeEndBoundary() {
        val script = TeleprompterScriptParser.parse("One two [PAUSE 1s]")
        assertEquals(1, script.pausePoints.size)
        assertEquals(2, script.pausePoints[0].beforeWordIndex)
        assertNear(1.0, script.pausePoints[0].seconds)
        assertNear(2.0 * 60.0 / 145.0 + 1.0, script.estimatedDurationSec)
        assertNear(1.0, script.pauseSecondsBeforeOrAt(2))
    }

    // ── Engine: defaults, constant-WPM scroll, pauses ───────────────────────

    @Test
    fun initialStateDefaults() {
        val blank = engine("")
        val s = blank.state.value
        assertEquals(TeleprompterStatus.IDLE, s.status)
        assertEquals(PacingMode.CONSTANT_WPM, s.pacingMode)
        assertEquals(145, s.wpm)
        assertEquals(14.0f, s.angularWidthDeg, 1e-4f)
        assertTrue(s.eyeContactColumnValid)
        assertEquals(0, s.recommendedDimmingLevel)
        assertEquals(12, s.lookaheadWords)
        assertEquals(0, s.totalWords)
        assertEquals(0, s.progressPercent)
        assertNull(s.liveWpm)
        assertNull(s.ambientLux)
        assertNull(s.currentSlide)

        val two = engine("one two").state.value
        assertEquals(2, two.totalWords)
        assertEquals(0, two.activeWordIndex)
        assertEquals("one", two.currentWord)
        assertEquals(listOf("one", "two"), two.upcomingWords)
        assertEquals("Slide 1: Opening", two.currentSlideBanner)
        assertEquals(14.0f, two.angularWidthDeg, 1e-4f)
    }

    @Test
    fun constantTickAdvancesAtConfiguredWpm() {
        val e = engine("one two three four five six seven eight nine ten", wpm = 120)
        e.start()
        e.tick(1.0)
        val s = e.state.value
        assertEquals(TeleprompterStatus.RUNNING, s.status)
        assertEquals(2, s.activeWordIndex)
        assertEquals("three", s.currentWord)
        assertNear(1.0, s.elapsedSec)
        assertNear(1.0, s.targetElapsedSec)
        assertNear(0.0, s.paceDeltaSec)
        assertEquals("On pace", s.paceLabel)
        assertEquals(0.2f, s.progressFraction, 1e-4f)
        assertEquals(20, s.progressPercent)
    }

    @Test
    fun constantTickFractionalWordProgress() {
        val e = engine("one two three four five six seven eight nine ten", wpm = 120)
        e.start()
        e.tick(0.25)
        val s = e.state.value
        assertEquals(0, s.activeWordIndex)
        assertEquals("one", s.currentWord)
        assertEquals(0.5f, s.wordProgress, 1e-4f)
        assertEquals(0.05f, s.progressFraction, 1e-4f)
        assertEquals(5, s.progressPercent)
        assertNear(0.25, s.elapsedSec)
        assertEquals("On pace", s.paceLabel)
    }

    @Test
    fun tickIgnoredWhenNotRunning() {
        val e = engine("one two three four five six seven eight nine ten", wpm = 120)
        e.tick(1.0)
        assertEquals(TeleprompterStatus.IDLE, e.state.value.status)
        assertNear(0.0, e.state.value.elapsedSec)

        e.start()
        e.tick(0.5)
        assertEquals(1, e.state.value.activeWordIndex)
        e.pause()
        e.tick(5.0)
        assertEquals(TeleprompterStatus.PAUSED, e.state.value.status)
        assertEquals(1, e.state.value.activeWordIndex)
        assertNear(0.5, e.state.value.elapsedSec)

        e.resume()
        e.tick(-2.0)
        e.tick(Double.NaN)
        e.tick(0.0)
        assertEquals(1, e.state.value.activeWordIndex)
        assertNear(0.5, e.state.value.elapsedSec)
        e.tick(0.5)
        assertEquals(2, e.state.value.activeWordIndex)
        assertNear(1.0, e.state.value.elapsedSec)
    }

    @Test
    fun pauseAndResumePreserveCursor() {
        val e = engine("one two three four five", wpm = 120)
        e.start()
        e.tick(1.0)
        val before = e.state.value
        assertEquals(2, before.activeWordIndex)
        assertEquals("three", before.currentWord)
        e.pause()
        assertEquals(TeleprompterStatus.PAUSED, e.state.value.status)
        e.tick(3.0)
        assertEquals(2, e.state.value.activeWordIndex)
        assertNear(1.0, e.state.value.elapsedSec)
        e.resume()
        e.tick(0.5)
        assertEquals(TeleprompterStatus.RUNNING, e.state.value.status)
        assertEquals(3, e.state.value.activeWordIndex)
        assertEquals("four", e.state.value.currentWord)
        assertNear(1.5, e.state.value.elapsedSec)
    }

    @Test
    fun pauseHoldRespectedMidScript() {
        val e = engine("One [PAUSE 2s] two", wpm = 120)
        e.start()
        e.tick(0.6)
        var s = e.state.value
        assertEquals("two", s.currentWord)
        assertEquals(1, s.activeWordIndex)
        assertEquals(0.5f, s.progressFraction, 1e-4f)
        assertTrue(s.isHoldingPause)
        assertNear(1.9, s.pauseHoldRemainingSec)
        assertNear(0.6, s.elapsedSec)
        assertNear(0.6, s.targetElapsedSec)

        e.tick(1.0)
        s = e.state.value
        assertNear(0.9, s.pauseHoldRemainingSec)
        assertNear(1.6, s.elapsedSec)
        assertEquals(1, s.activeWordIndex)
        assertEquals(0.5f, s.progressFraction, 1e-4f)

        e.tick(0.9)
        s = e.state.value
        assertNear(0.0, s.pauseHoldRemainingSec)
        assertFalse(s.isHoldingPause)
        assertNear(2.5, s.elapsedSec)
        assertEquals(1, s.activeWordIndex)
        assertEquals(0.5f, s.progressFraction, 1e-4f)

        e.tick(0.5)
        s = e.state.value
        assertEquals(TeleprompterStatus.FINISHED, s.status)
        assertNear(3.0, s.elapsedSec)
        assertEquals(1.0f, s.progressFraction, 1e-4f)
    }

    @Test
    fun pauseHoldConsumesRemainingTickTime() {
        val e = engine("One [PAUSE 1s] two", wpm = 120)
        e.start()
        // 0.5s for "One", 1.0s pause hold, then 0.5s for "two" = 2.0s total.
        e.tick(2.0)
        val s = e.state.value
        assertEquals(TeleprompterStatus.FINISHED, s.status)
        assertNear(2.0, s.elapsedSec)
        assertNear(2.0, s.targetElapsedSec)
        assertNear(0.0, s.pauseHoldRemainingSec)
        assertEquals(1.0f, s.progressFraction, 1e-4f)
        assertEquals(100, s.progressPercent)
    }

    @Test
    fun leadingPauseHoldsBeforeFirstWord() {
        val e = engine("[PAUSE 1s] One two", wpm = 120)
        e.start()
        e.tick(0.8)
        var s = e.state.value
        assertEquals(0, s.activeWordIndex)
        assertEquals("One", s.currentWord)
        assertEquals(0.0f, s.progressFraction, 1e-4f)
        assertTrue(s.isHoldingPause)
        assertNear(0.2, s.pauseHoldRemainingSec)
        assertNear(0.8, s.elapsedSec)

        e.tick(0.7)
        s = e.state.value
        assertFalse(s.isHoldingPause)
        assertNear(0.0, s.pauseHoldRemainingSec)
        assertEquals(1, s.activeWordIndex)
        assertEquals("two", s.currentWord)
        assertNear(1.5, s.elapsedSec)
        assertEquals(0.5f, s.progressFraction, 1e-4f)
    }

    @Test
    fun trailingPauseDelaysFinishedStatus() {
        val e = engine("One [PAUSE 1s]", wpm = 120)
        e.start()
        e.tick(0.5)
        var s = e.state.value
        assertEquals(TeleprompterStatus.RUNNING, s.status)
        assertNear(0.5, s.elapsedSec)
        assertEquals(1.0f, s.progressFraction, 1e-4f)

        e.tick(0.4)
        s = e.state.value
        assertEquals(TeleprompterStatus.RUNNING, s.status)
        assertTrue(s.isHoldingPause)
        assertNear(0.6, s.pauseHoldRemainingSec)
        assertNear(0.9, s.elapsedSec)

        e.tick(0.6)
        s = e.state.value
        assertEquals(TeleprompterStatus.FINISHED, s.status)
        assertNear(1.5, s.elapsedSec)
        assertNear(1.5, s.targetElapsedSec)
    }

    @Test
    fun finishesExactlyAtScriptEnd() {
        val e = engine("one two three four", wpm = 120)
        e.start()
        e.tick(1.9)
        var s = e.state.value
        assertEquals(TeleprompterStatus.RUNNING, s.status)
        assertEquals(3, s.activeWordIndex)
        assertEquals("four", s.currentWord)
        assertEquals(0.95f, s.progressFraction, 1e-4f)
        assertNear(1.9, s.elapsedSec)

        e.tick(0.1)
        s = e.state.value
        assertEquals(TeleprompterStatus.FINISHED, s.status)
        assertNear(2.0, s.elapsedSec)
        assertEquals(1.0f, s.progressFraction, 1e-4f)
        assertEquals(100, s.progressPercent)

        e.tick(5.0)
        assertEquals(TeleprompterStatus.FINISHED, e.state.value.status)
        assertNear(2.0, e.state.value.elapsedSec)
    }

    @Test
    fun togglePauseTransitionsAndRestartsFinished() {
        val e = engine("one two", wpm = 60)
        assertEquals(TeleprompterStatus.IDLE, e.state.value.status)
        e.togglePause()
        assertEquals(TeleprompterStatus.RUNNING, e.state.value.status)
        e.togglePause()
        assertEquals(TeleprompterStatus.PAUSED, e.state.value.status)
        e.togglePause()
        assertEquals(TeleprompterStatus.RUNNING, e.state.value.status)
        e.tick(3.0)
        assertEquals(TeleprompterStatus.FINISHED, e.state.value.status)
        e.togglePause()
        assertEquals(TeleprompterStatus.RUNNING, e.state.value.status)
        assertEquals(0, e.state.value.activeWordIndex)
        assertNear(0.0, e.state.value.elapsedSec)
        assertEquals(0, e.state.value.progressPercent)
    }

    @Test
    fun speedUpSlowDownAndClamp() {
        val e = engine("one two three")
        assertEquals(145, e.state.value.wpm)
        assertEquals(155, e.speedUp())
        assertEquals(155, e.state.value.wpm)
        assertEquals(240, e.speedUp(100))
        assertEquals(240, e.speedUp())
        assertEquals(80, e.slowDown(500))
        assertEquals(240, e.setWpm(999))
        assertEquals(80, e.setWpm(-10))
        assertEquals(90, e.speedUp())
        assertEquals(80, e.slowDown())
    }

    @Test
    fun setWpmChangesScrollRate() {
        val e = engine("one two three four five six seven eight nine ten", wpm = 120)
        e.start()
        e.tick(1.0)
        assertEquals(2, e.state.value.activeWordIndex)
        e.setWpm(60)
        e.tick(1.0)
        assertEquals(3, e.state.value.activeWordIndex)
        assertNear(2.0, e.state.value.elapsedSec)
    }

    @Test
    fun loadScriptResetsAndRestartRewinds() {
        val e = engine("one two three four five", wpm = 120)
        e.start()
        e.tick(1.0)
        assertEquals(2, e.state.value.activeWordIndex)
        assertNear(1.0, e.state.value.elapsedSec)

        e.loadScript("alpha beta")
        var s = e.state.value
        assertEquals(TeleprompterStatus.IDLE, s.status)
        assertEquals(2, s.totalWords)
        assertEquals(0, s.activeWordIndex)
        assertEquals("alpha", s.currentWord)
        assertNear(0.0, s.elapsedSec)
        assertEquals(0, s.progressPercent)

        e.start()
        e.tick(0.5)
        assertEquals(1, e.state.value.activeWordIndex)
        e.restart()
        s = e.state.value
        assertEquals(TeleprompterStatus.IDLE, s.status)
        assertEquals(0, s.activeWordIndex)
        assertNear(0.0, s.elapsedSec)
        assertEquals(0, s.progressPercent)
        assertEquals(2, s.totalWords)
    }

    // ── Slide navigation ────────────────────────────────────────────────────

    @Test
    fun jumpToSlideResetsTimingAndKeepsRunning() {
        val e = engine(slideScript, wpm = 120)
        e.start()
        e.tick(1.0)
        assertNear(1.0, e.state.value.elapsedSec)
        assertEquals(0, e.state.value.currentSlideIndex)

        assertTrue(e.jumpToSlide(1))
        var s = e.state.value
        assertEquals(TeleprompterStatus.RUNNING, s.status)
        assertEquals(3, s.activeWordIndex)
        assertEquals("Four", s.currentWord)
        assertEquals(1, s.currentSlideIndex)
        assertEquals("Slide 2: Demo", s.currentSlideBanner)
        assertNear(0.0, s.elapsedSec)
        assertNear(0.0, s.targetElapsedSec)
        assertEquals(37.5f, s.progressFraction * 100f, 1e-3f)

        e.tick(0.5)
        s = e.state.value
        assertEquals(4, s.activeWordIndex)
        assertEquals("five", s.currentWord)
        assertNear(0.5, s.elapsedSec)
    }

    @Test
    fun slideNavigationNextPreviousAndNumber() {
        val e = engine(slideScript, wpm = 120)
        e.start()
        assertEquals(0, e.state.value.currentSlideIndex)

        assertTrue(e.nextSlide())
        assertEquals("Four", e.state.value.currentWord)
        assertEquals("Slide 2: Demo", e.state.value.currentSlideBanner)
        assertTrue(e.nextSlide())
        assertEquals("Seven", e.state.value.currentWord)
        assertEquals("Slide 3: Wrap", e.state.value.currentSlideBanner)
        assertFalse(e.nextSlide())
        assertEquals("Slide 3: Wrap", e.state.value.currentSlideBanner)

        assertTrue(e.previousSlide())
        assertEquals("Four", e.state.value.currentWord)
        assertTrue(e.jumpToSlideNumber(3))
        assertEquals("Seven", e.state.value.currentWord)
        assertFalse(e.jumpToSlideNumber(42))

        assertTrue(e.previousSlide())
        assertTrue(e.previousSlide())
        assertEquals("One", e.state.value.currentWord)
        assertFalse(e.previousSlide())
        assertFalse(e.jumpToSlide(-1))
        assertFalse(e.jumpToSlide(99))
    }

    @Test
    fun slideBannerTracksCursorCrossing() {
        val e = engine(slideScript, wpm = 120)
        e.start()
        assertEquals("Slide 1: Intro", e.state.value.currentSlideBanner)
        e.tick(1.5)
        assertEquals(3, e.state.value.activeWordIndex)
        assertEquals(1, e.state.value.currentSlideIndex)
        assertEquals("Slide 2: Demo", e.state.value.currentSlideBanner)
        e.tick(1.5)
        assertEquals(6, e.state.value.activeWordIndex)
        assertEquals(2, e.state.value.currentSlideIndex)
        assertEquals("Slide 3: Wrap", e.state.value.currentSlideBanner)
    }

    @Test
    fun seekToWordClampsAndUpdatesProgress() {
        val e = engine("one two three four five")
        assertTrue(e.seekToWord(2))
        assertEquals(2, e.state.value.activeWordIndex)
        assertEquals("three", e.state.value.currentWord)
        assertEquals(0.4f, e.state.value.progressFraction, 1e-4f)
        assertEquals(40, e.state.value.progressPercent)
        assertTrue(e.seekToWord(99))
        assertEquals(4, e.state.value.activeWordIndex)
        assertEquals("five", e.state.value.currentWord)
        assertEquals(1.0f, e.state.value.progressFraction, 1e-4f)
        assertTrue(e.seekToWord(-5))
        assertEquals(0, e.state.value.activeWordIndex)
        assertEquals("one", e.state.value.currentWord)
        assertFalse(engine("").seekToWord(0))
    }

    // ── Eye-contact column + dimming ────────────────────────────────────────

    @Test
    fun angularWidthClampedToEyeContactColumn() {
        val e = engine("one two")
        assertEquals(14.0f, e.state.value.angularWidthDeg, 1e-4f)
        assertTrue(e.state.value.eyeContactColumnValid)
        assertEquals(18.0f, e.setAngularWidth(30f), 1e-4f)
        assertEquals(18.0f, e.state.value.angularWidthDeg, 1e-4f)
        assertTrue(e.state.value.eyeContactColumnValid)
        assertTrue(e.state.value.angularWidthDeg <= 18f)
        assertEquals(6.0f, e.setAngularWidth(1f), 1e-4f)
        assertEquals(14.0f, e.setAngularWidth(Float.NaN), 1e-4f)
        assertEquals(12.0f, e.setAngularWidth(12f), 1e-4f)
    }

    @Test
    fun dimmingRecommendationStaysClearOrLightTint() {
        val e = engine("one two")
        assertEquals(0, e.state.value.recommendedDimmingLevel)
        e.onAmbientLuxChanged(10f)
        assertEquals(0, e.state.value.recommendedDimmingLevel)
        assertEquals(10f, e.state.value.ambientLux!!, 1e-4f)
        e.onAmbientLuxChanged(149f)
        assertEquals(0, e.state.value.recommendedDimmingLevel)
        e.onAmbientLuxChanged(150f)
        assertEquals(1, e.state.value.recommendedDimmingLevel)
        e.onAmbientLuxChanged(10_000f)
        assertEquals(1, e.state.value.recommendedDimmingLevel)
        e.onAmbientLuxChanged(Float.NaN)
        assertNull(e.state.value.ambientLux)
        assertEquals(0, e.state.value.recommendedDimmingLevel)
        e.onAmbientLuxChanged(-50f)
        assertEquals(0, e.state.value.recommendedDimmingLevel)

        assertEquals(0, SpatialTeleprompter.recommendedDimmingForLux(null))
        assertEquals(0, SpatialTeleprompter.recommendedDimmingForLux(Float.NaN))
        assertEquals(0, SpatialTeleprompter.recommendedDimmingForLux(20f))
        assertEquals(1, SpatialTeleprompter.recommendedDimmingForLux(400f))

        val bright = SpatialTeleprompter(initialScript = "one two", initialAmbientLux = 900f)
        assertEquals(1, bright.state.value.recommendedDimmingLevel)
    }

    @Test
    fun applyRecommendedDimmingSetsDimmerToZeroOrOne() {
        val dimmer = ElectrochromicDimmerController(initialLevel = 3)
        val e = engine("one two")
        e.onAmbientLuxChanged(500f)
        assertEquals(1, e.state.value.recommendedDimmingLevel)
        assertEquals(1, e.applyRecommendedDimming(dimmer))
        assertEquals(1, dimmer.level)
        assertEquals(DimmerSource.MANUAL, dimmer.state.value.source)

        e.onAmbientLuxChanged(5f)
        assertEquals(0, e.state.value.recommendedDimmingLevel)
        assertEquals(0, e.applyRecommendedDimming(dimmer))
        assertEquals(0, dimmer.level)
    }

    // ── Voice-follow smart alignment ────────────────────────────────────────

    @Test
    fun voiceModeExactAlignmentAdvancesCursor() {
        val e = engine("one two three four five", wpm = 145, mode = PacingMode.VOICE_FOLLOW)
        assertEquals(PacingMode.VOICE_FOLLOW, e.state.value.pacingMode)
        e.start()
        val report = e.feedSpokenTranscript(listOf("one", "two"))
        assertEquals(2, report.matchedWords)
        assertEquals(0, report.adLibWords)
        assertEquals(2, report.advancedWords)
        assertEquals(2, report.cursor)
        assertFalse(report.finished)

        val s = e.state.value
        assertEquals(2, s.activeWordIndex)
        assertEquals("three", s.currentWord)
        assertEquals(2, s.matchedWordCount)
        assertEquals("two", s.lastMatchedWord)
        assertEquals(0.4f, s.progressFraction, 1e-4f)
        assertEquals(40, s.progressPercent)
        assertEquals(TeleprompterStatus.RUNNING, s.status)
    }

    @Test
    fun voiceModeFuzzyMatchingHandlesMisrecognitions() {
        val e = engine(
            "Welcome to the spatial teleprompter today",
            wpm = 145,
            mode = PacingMode.VOICE_FOLLOW,
        )
        e.start()
        val report = e.feedSpokenTranscript(listOf("welcome", "spatiel", "telepromter"))
        assertEquals(3, report.matchedWords)
        assertEquals(0, report.adLibWords)
        assertEquals(5, report.advancedWords)
        assertEquals(5, report.cursor)

        val s = e.state.value
        assertEquals(5, s.activeWordIndex)
        assertEquals("today", s.currentWord)
        assertEquals("teleprompter", s.lastMatchedWord)
        assertEquals(3, s.matchedWordCount)
    }

    @Test
    fun voiceModeLookaheadWindowSkipsBeyondHorizon() {
        val e = engine(twentyWords, wpm = 145, mode = PacingMode.VOICE_FOLLOW)
        e.start()
        // "mike" is word 12, one past the default 12-word window [0..11].
        val miss = e.feedSpokenTranscript(listOf("mike"))
        assertEquals(0, miss.matchedWords)
        assertEquals(1, miss.adLibWords)
        assertEquals(0, miss.cursor)

        // "lima" is word 11, inside the window; cursor advances to 12.
        val hit = e.feedSpokenTranscript(listOf("lima"))
        assertEquals(1, hit.matchedWords)
        assertEquals(12, hit.advancedWords)
        assertEquals(12, hit.cursor)
        assertEquals("mike", e.state.value.currentWord)

        // New window [12..19]; "papa" is word 15 → cursor 16.
        val next = e.feedSpokenTranscript(listOf("papa"))
        assertEquals(1, next.matchedWords)
        assertEquals(4, next.advancedWords)
        assertEquals(16, next.cursor)
        assertEquals("quebec", e.state.value.currentWord)
    }

    @Test
    fun voiceModeConfigurableLookaheadWindow() {
        val e = engine(twentyWords, wpm = 145, mode = PacingMode.VOICE_FOLLOW, lookahead = 3)
        assertEquals(3, e.state.value.lookaheadWords)
        e.start()
        // Window [0..2]: "delta" (word 3) is not reachable yet.
        val miss = e.feedSpokenTranscript(listOf("delta"))
        assertEquals(0, miss.matchedWords)
        assertEquals(1, miss.adLibWords)
        assertEquals(0, e.state.value.activeWordIndex)

        val hit = e.feedSpokenTranscript(listOf("charlie"))
        assertEquals(1, hit.matchedWords)
        assertEquals(3, hit.advancedWords)
        assertEquals(3, hit.cursor)
        assertEquals("delta", e.state.value.currentWord)

        assertEquals(5, e.setLookaheadWords(5))
        assertEquals(5, e.state.value.lookaheadWords)
        assertEquals(1, e.setLookaheadWords(0))
        assertEquals(60, e.setLookaheadWords(999))
    }

    @Test
    fun voiceModeAdLibsPauseCursorAndAreCounted() {
        val e = engine("one two three four", wpm = 145, mode = PacingMode.VOICE_FOLLOW)
        e.start()
        val report = e.feedSpokenTranscript(listOf("one", "um", "uh", "two"))
        assertEquals(2, report.matchedWords)
        assertEquals(2, report.adLibWords)
        assertEquals(2, report.advancedWords)
        assertEquals(2, report.cursor)

        val s = e.state.value
        assertEquals(2, s.activeWordIndex)
        assertEquals("three", s.currentWord)
        assertEquals(2, s.adLibWordCount)
        assertEquals(2, s.matchedWordCount)
        assertEquals("two", s.lastMatchedWord)
        assertEquals(0.5f, s.progressFraction, 1e-4f)
    }

    @Test
    fun voiceModeSkipAheadReportsAheadPace() {
        val e = engine(
            "one two three four five six seven eight nine ten",
            wpm = 120,
            mode = PacingMode.VOICE_FOLLOW,
        )
        e.start()
        e.tick(0.5)
        val report = e.feedSpokenTranscript(listOf("three"))
        assertEquals(1, report.matchedWords)
        assertEquals(3, report.advancedWords)
        assertEquals(3, report.cursor)

        val s = e.state.value
        assertEquals(3, s.activeWordIndex)
        assertEquals("four", s.currentWord)
        assertNear(0.5, s.elapsedSec)
        assertNear(1.5, s.targetElapsedSec)
        assertNear(1.0, s.paceDeltaSec)
        assertEquals("+1s ahead", s.paceLabel)
    }

    @Test
    fun voiceModeSlowSpeakingReportsBehindPaceAndLiveWpm() {
        val e = engine(
            "one two three four five six seven eight nine ten",
            wpm = 120,
            mode = PacingMode.VOICE_FOLLOW,
        )
        e.start()
        e.tick(2.4)
        val report = e.feedSpokenTranscript(listOf("one"))
        assertEquals(1, report.matchedWords)
        assertEquals(1, report.cursor)

        val s = e.state.value
        assertEquals(1, s.activeWordIndex)
        assertEquals("two", s.currentWord)
        assertNear(2.4, s.elapsedSec)
        assertNear(0.5, s.targetElapsedSec)
        assertNear(-1.9, s.paceDeltaSec)
        assertEquals("-2s behind", s.paceLabel)
        assertNotNull(s.liveWpm)
        assertNear(25.0, s.liveWpm!!)
    }

    @Test
    fun voiceModeFinishesOnLastMatchedWord() {
        val e = engine("one two three", wpm = 145, mode = PacingMode.VOICE_FOLLOW)
        e.start()
        val report = e.feedSpokenTranscript(listOf("one", "two", "three"))
        assertEquals(3, report.matchedWords)
        assertEquals(3, report.advancedWords)
        assertEquals(3, report.cursor)
        assertTrue(report.finished)

        val s = e.state.value
        assertEquals(TeleprompterStatus.FINISHED, s.status)
        assertEquals(2, s.activeWordIndex)
        assertEquals("three", s.currentWord)
        assertEquals(1.0f, s.progressFraction, 1e-4f)
        assertEquals(100, s.progressPercent)

        val after = e.feedSpokenTranscript(listOf("one"))
        assertEquals(0, after.matchedWords)
        assertEquals(3, after.cursor)
        assertTrue(after.finished)
    }

    @Test
    fun voiceModeRespectsPauseCuesInTargetTime() {
        val e = engine("One [PAUSE 2s] two three", wpm = 120, mode = PacingMode.VOICE_FOLLOW)
        e.start()
        e.tick(0.5)
        val report = e.feedSpokenTranscript(listOf("three"))
        assertEquals(1, report.matchedWords)
        assertEquals(3, report.cursor)

        val s = e.state.value
        assertEquals(2, s.activeWordIndex)
        assertEquals("three", s.currentWord)
        assertEquals(TeleprompterStatus.FINISHED, s.status)
        assertNear(0.5, s.elapsedSec)
        // 3 words * 0.5s + 2s pause = 3.5s target.
        assertNear(3.5, s.targetElapsedSec)
        assertNear(3.0, s.paceDeltaSec)
        assertEquals("+3s ahead", s.paceLabel)
    }

    @Test
    fun voiceFeedIgnoredInConstantModeAndWhenPaused() {
        val constant = engine("one two", mode = PacingMode.CONSTANT_WPM)
        constant.start()
        val ignored = constant.feedSpokenTranscript(listOf("one"))
        assertEquals(0, ignored.matchedWords)
        assertEquals(0, ignored.advancedWords)
        assertEquals(0, ignored.cursor)
        assertEquals(0, constant.state.value.activeWordIndex)

        val paused = engine("one two", mode = PacingMode.VOICE_FOLLOW)
        paused.start()
        paused.pause()
        val pausedReport = paused.feedSpokenTranscript(listOf("one"))
        assertEquals(0, pausedReport.matchedWords)
        assertEquals(0, pausedReport.cursor)
        assertEquals(0, paused.state.value.activeWordIndex)
        assertEquals(TeleprompterStatus.PAUSED, paused.state.value.status)
    }

    @Test
    fun modeSwitchVoiceToConstantSyncsCursor() {
        val e = engine(
            "one two three four five six seven eight nine ten",
            wpm = 120,
            mode = PacingMode.VOICE_FOLLOW,
        )
        e.start()
        e.tick(0.6)
        e.feedSpokenTranscript(listOf("one", "two", "three"))

        e.setPacingMode(PacingMode.CONSTANT_WPM)
        var s = e.state.value
        assertEquals(PacingMode.CONSTANT_WPM, s.pacingMode)
        assertEquals(3, s.activeWordIndex)
        assertEquals("four", s.currentWord)
        assertNear(0.6, s.elapsedSec)
        assertNear(0.0, s.paceDeltaSec)
        assertEquals("On pace", s.paceLabel)
        assertEquals(0.3f, s.progressFraction, 1e-4f)

        e.tick(0.5)
        s = e.state.value
        assertEquals(4, s.activeWordIndex)
        assertEquals("five", s.currentWord)
        assertNear(1.1, s.elapsedSec)
        assertEquals(0.4f, s.progressFraction, 1e-4f)
    }

    @Test
    fun modeSwitchConstantToVoiceSyncsCursor() {
        val e = engine(
            "one two three four five six seven eight nine ten",
            wpm = 120,
            mode = PacingMode.CONSTANT_WPM,
        )
        e.start()
        e.tick(1.0)
        assertEquals(2, e.state.value.activeWordIndex)

        e.setPacingMode(PacingMode.VOICE_FOLLOW)
        var s = e.state.value
        assertEquals(PacingMode.VOICE_FOLLOW, s.pacingMode)
        assertEquals(2, s.activeWordIndex)
        assertEquals("three", s.currentWord)
        assertNear(1.0, s.elapsedSec)

        val report = e.feedSpokenTranscript(listOf("three"))
        assertEquals(1, report.matchedWords)
        assertEquals(1, report.advancedWords)
        assertEquals(3, report.cursor)
        s = e.state.value
        assertEquals(3, s.activeWordIndex)
        assertEquals("four", s.currentWord)
    }

    @Test
    fun voiceTickOnlyAdvancesElapsed() {
        val e = engine(
            "one two three four five six seven eight nine ten",
            wpm = 120,
            mode = PacingMode.VOICE_FOLLOW,
        )
        e.start()
        e.tick(5.0)
        val s = e.state.value
        assertEquals(0, s.activeWordIndex)
        assertEquals("one", s.currentWord)
        assertEquals(0.0f, s.progressFraction, 1e-4f)
        assertNear(5.0, s.elapsedSec)
        assertNear(0.0, s.targetElapsedSec)
        assertNear(-5.0, s.paceDeltaSec)
        assertEquals("-5s behind", s.paceLabel)
        assertEquals(0, s.matchedWordCount)
        assertNotNull(s.liveWpm)
        assertNear(0.0, s.liveWpm!!)
    }

    @Test
    fun voiceLiveWpmAndOnPaceDelta() {
        val e = engine(
            "one two three four five six seven eight nine ten",
            wpm = 120,
            mode = PacingMode.VOICE_FOLLOW,
        )
        e.start()
        e.tick(2.0)
        val report = e.feedSpokenTranscript(listOf("one", "two", "three", "four"))
        assertEquals(4, report.matchedWords)
        assertEquals(4, report.cursor)

        val s = e.state.value
        assertEquals(4, s.activeWordIndex)
        assertEquals("five", s.currentWord)
        assertNear(2.0, s.targetElapsedSec)
        assertNear(0.0, s.paceDeltaSec)
        assertEquals("On pace", s.paceLabel)
        assertNotNull(s.liveWpm)
        assertNear(120.0, s.liveWpm!!)
        assertEquals(4, s.matchedWordCount)
        assertEquals(0.4f, s.progressFraction, 1e-4f)
    }

    // ── HUD snapshot details / edge cases ───────────────────────────────────

    @Test
    fun currentWordEmphasisAndUpcomingWindow() {
        val e = engine("one [EMPHASIS]two[/EMPHASIS] three four five six seven eight", wpm = 120)
        var s = e.state.value
        assertEquals("one", s.currentWord)
        assertFalse(s.currentWordEmphasized)
        assertEquals(8, s.upcomingWords.size)
        assertEquals("one", s.upcomingWords.first())

        e.start()
        e.tick(0.5)
        s = e.state.value
        assertEquals(1, s.activeWordIndex)
        assertEquals("two", s.currentWord)
        assertTrue(s.currentWordEmphasized)

        e.tick(0.5)
        s = e.state.value
        assertEquals(2, s.activeWordIndex)
        assertEquals("three", s.currentWord)
        assertFalse(s.currentWordEmphasized)

        val small = engine("one two three four five", wpm = 120, lookahead = 3)
        assertEquals(listOf("one", "two", "three"), small.state.value.upcomingWords)
        small.start()
        small.tick(0.5)
        assertEquals(listOf("two", "three", "four"), small.state.value.upcomingWords)
    }

    @Test
    fun startEmptyScriptFinishesImmediately() {
        val e = engine("")
        e.start()
        val s = e.state.value
        assertEquals(TeleprompterStatus.FINISHED, s.status)
        assertEquals(0, s.totalWords)
        assertEquals("", s.currentWord)
        assertEquals(0, s.progressPercent)
        e.tick(1.0)
        assertEquals(TeleprompterStatus.FINISHED, e.state.value.status)
        assertNear(0.0, e.state.value.elapsedSec)
    }

    @Test
    fun stateExposesSlideListAndBanner() {
        val e = engine(slideScript)
        val s = e.state.value
        assertEquals(3, s.slides.size)
        assertEquals(listOf("Slide 1: Intro", "Slide 2: Demo", "Slide 3: Wrap"), s.slides.map { it.banner })
        assertEquals(0, s.currentSlideIndex)
        assertEquals("Slide 1: Intro", s.currentSlideBanner)
        assertNotNull(s.currentSlide)
        assertEquals(8, s.totalWords)
        assertEquals(12, s.lookaheadWords)
        assertEquals(145, s.wpm)
        assertEquals(8, s.upcomingWords.size)
        assertEquals(TeleprompterStatus.IDLE, s.status)
    }
}
