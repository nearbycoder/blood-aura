package com.bloodaura.neutts.prosody

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeuTtsProsodyProcessorTest {

    private val processor = NeuTtsProsodyProcessor()

    private fun plan(input: String, language: String = "en"): ProsodySpeechPlan =
        processor.compile(input, language)

    private fun singleSpeak(input: String): SpeakSegment {
        val compiled = plan(input)
        assertEquals(1, compiled.segments.size)
        return compiled.segments.single() as SpeakSegment
    }

    private fun singlePause(input: String): PauseSegment {
        val compiled = plan(input)
        assertEquals(1, compiled.segments.size)
        return compiled.segments.single() as PauseSegment
    }

    private fun assertClose(expected: Float, actual: Float, delta: Float = 1e-3f) {
        assertEquals(expected, actual, delta)
    }

    // ------------------------------------------------------------ basic plan compilation

    @Test
    fun plainTextCompilesToSingleUnitySegment() {
        val segment = singleSpeak("Hello from Blood Aura")
        assertEquals("Hello from Blood Aura", segment.text)
        assertClose(1.0f, segment.speechRate)
        assertClose(1.0f, segment.gainLinear)
        assertEquals("en", segment.languageHint)
    }

    @Test
    fun blankAndWhitespaceInputCompileToEmptyPlan() {
        assertTrue(plan("").isEmpty())
        assertTrue(plan("   \t \n  ").isEmpty())
        assertEquals(0L, plan("").estimateDurationMs())
    }

    @Test
    fun processIsAliasForCompile() {
        val a = processor.compile("Hello")
        val b = processor.process("Hello")
        assertEquals(a, b)
    }

    @Test
    fun customLanguageHintPropagatesAndBlankFallsBackToEnglish() {
        assertEquals("es", processor.compile("Hola", "es").segments.single().let {
            (it as SpeakSegment).languageHint
        })
        val blank = NeuTtsProsodyProcessor("  ").compile("Hello")
        assertEquals("en", (blank.segments.single() as SpeakSegment).languageHint)
    }

    @Test
    fun speakAndPauseSegmentDefaults() {
        val speak = SpeakSegment("Hi")
        assertEquals(1.0f, speak.speechRate, 0f)
        assertEquals(1.0f, speak.gainLinear, 0f)
        assertEquals("en", speak.languageHint)

        val pause = PauseSegment(350)
        assertEquals(350, pause.durationMs)
        assertEquals(8_400, pause.sampleCountAt24kHz)
        assertEquals(0, PauseSegment(-10).sampleCountAt24kHz)
        assertEquals(0, PauseSegment(0).sampleCountAt24kHz)
    }

    // ------------------------------------------------------------ <break>

    @Test
    fun breakMillisecondsProducesExact24kSamples() {
        val pause = singlePause("""<break time="350ms"/>""")
        assertEquals(350, pause.durationMs)
        assertEquals(8_400, pause.sampleCountAt24kHz)
    }

    @Test
    fun breakSecondsProducesExact24kSamples() {
        val pause = singlePause("""<break time="1.2s"/>""")
        assertEquals(1_200, pause.durationMs)
        assertEquals(28_800, pause.sampleCountAt24kHz)
    }

    @Test
    fun breakOneSecondAndFractionalSecond() {
        assertEquals(1_000, singlePause("""<break time="1s"/>""").durationMs)
        assertEquals(500, singlePause("""<break time="0.5s"/>""").durationMs)
        assertEquals(12_000, singlePause("""<break time="0.5s"/>""").sampleCountAt24kHz)
    }

    @Test
    fun breakStrengthWeakMediumStrong() {
        val weak = singlePause("""<break strength="weak"/>""")
        val medium = singlePause("""<break strength="medium"/>""")
        val strong = singlePause("""<break strength="strong"/>""")
        assertEquals(200, weak.durationMs)
        assertEquals(400, medium.durationMs)
        assertEquals(800, strong.durationMs)
        assertEquals(4_800, weak.sampleCountAt24kHz)
        assertEquals(9_600, medium.sampleCountAt24kHz)
        assertEquals(19_200, strong.sampleCountAt24kHz)
    }

    @Test
    fun breakCaseInsensitiveAndUppercaseUnits() {
        val pause = singlePause("""<BREAK TIME="1.2S"/>""")
        assertEquals(1_200, pause.durationMs)
    }

    @Test
    fun breakZeroDurationIsPreservedAsZeroSamples() {
        val pause = singlePause("""<break time="0ms"/>""")
        assertEquals(0, pause.durationMs)
        assertEquals(0, pause.sampleCountAt24kHz)
    }

    @Test
    fun breakInvalidTimeFallsBackToDefault() {
        val pause = singlePause("""<break time="soon"/>""")
        assertEquals(NeuTtsProsodyProcessor.DEFAULT_BREAK_MS, pause.durationMs)
    }

    @Test
    fun breakInvalidTimeFallsBackToValidStrength() {
        val pause = singlePause("""<break time="oops" strength="weak"/>""")
        assertEquals(200, pause.durationMs)
    }

    @Test
    fun breakMissingAttributesFallsBackToDefault() {
        assertEquals(400, singlePause("<break/>").durationMs)
        assertEquals(400, singlePause("<break></break>").durationMs)
    }

    @Test
    fun breakDurationIsClampedToMaxBreak() {
        val pause = singlePause("""<break time="100s"/>""")
        assertEquals(NeuTtsProsodyProcessor.MAX_BREAK_MS, pause.durationMs)
        assertEquals(720_000, pause.sampleCountAt24kHz)
    }

    @Test
    fun breakBetweenTextPreservesOrder() {
        val compiled = plan("""Hello <break time="350ms"/> world""")
        assertEquals(3, compiled.segments.size)
        assertEquals("Hello", (compiled.segments[0] as SpeakSegment).text)
        assertEquals(350, (compiled.segments[1] as PauseSegment).durationMs)
        assertEquals("world", (compiled.segments[2] as SpeakSegment).text)
    }

    @Test
    fun breakWithSingleQuotesAndWhitespaceAttributesWorks() {
        val pause = singlePause("<break  time = '420ms'  />")
        assertEquals(420, pause.durationMs)
    }

    // ------------------------------------------------------------ <prosody>

    @Test
    fun prosodyRateNumericApplied() {
        val segment = singleSpeak("""<prosody rate="1.15">Hello</prosody>""")
        assertClose(1.15f, segment.speechRate)
        assertClose(1.0f, segment.gainLinear)
    }

    @Test
    fun prosodyRateClampedHighAndLow() {
        assertClose(2.0f, singleSpeak("""<prosody rate="3.0">Fast</prosody>""").speechRate)
        assertClose(0.5f, singleSpeak("""<prosody rate="0.1">Slow</prosody>""").speechRate)
    }

    @Test
    fun prosodyRateSupportsPercentAndXSuffix() {
        assertClose(1.15f, singleSpeak("""<prosody rate="115%">Hi</prosody>""").speechRate)
        assertClose(1.5f, singleSpeak("""<prosody rate="1.5x">Hi</prosody>""").speechRate)
        assertClose(0.8f, singleSpeak("""<prosody rate="slow">Hi</prosody>""").speechRate)
    }

    @Test
    fun prosodyInvalidOrMissingRateFallsBackToUnity() {
        assertClose(1.0f, singleSpeak("""<prosody rate="abc">Hi</prosody>""").speechRate)
        assertClose(1.0f, singleSpeak("""<prosody rate="-1">Hi</prosody>""").speechRate)
        assertClose(1.0f, singleSpeak("""<prosody>Hi</prosody>""").speechRate)
    }

    @Test
    fun prosodyVolumePositiveDbConvertsToLinearGain() {
        val segment = singleSpeak("""<prosody volume="+2dB">Hello</prosody>""")
        assertClose(1.2589254f, segment.gainLinear, 1e-4f)
        assertClose(1.0f, segment.speechRate)
    }

    @Test
    fun prosodyVolumeNegativeDbConvertsToLinearGain() {
        val segment = singleSpeak("""<prosody volume="-6dB">Hello</prosody>""")
        assertClose(0.5011872f, segment.gainLinear, 1e-4f)
    }

    @Test
    fun prosodyVolumeSupportsLinearAndPercent() {
        assertClose(0.75f, singleSpeak("""<prosody volume="0.75">Hi</prosody>""").gainLinear)
        assertClose(0.5f, singleSpeak("""<prosody volume="50%">Hi</prosody>""").gainLinear)
    }

    @Test
    fun prosodyVolumeInvalidFallsBackToUnity() {
        assertClose(1.0f, singleSpeak("""<prosody volume="loud">Hi</prosody>""").gainLinear)
        assertClose(1.0f, singleSpeak("""<prosody volume="-2">Hi</prosody>""").gainLinear)
    }

    @Test
    fun prosodyVolumeIsClampedToMaxGain() {
        val segment = singleSpeak("""<prosody volume="+100dB">Hi</prosody>""")
        assertClose(NeuTtsProsodyProcessor.MAX_GAIN, segment.gainLinear)
    }

    @Test
    fun nestedProsodyMultipliesRateAndGainWithClamp() {
        val segment = singleSpeak(
            """<prosody rate="1.5" volume="2.0"><prosody rate="1.5" volume="2.0">Hi</prosody></prosody>""",
        )
        assertClose(2.0f, segment.speechRate)
        assertClose(4.0f, segment.gainLinear)
    }

    @Test
    fun unclosedProsodyAppliesToRemainingText() {
        val segment = singleSpeak("""<prosody rate="1.5">Hello""")
        assertEquals("Hello", segment.text)
        assertClose(1.5f, segment.speechRate)
    }

    @Test
    fun strayClosingProsodyIsIgnored() {
        val segment = singleSpeak("Hello</prosody> world")
        assertEquals("Hello world", segment.text)
        assertClose(1.0f, segment.speechRate)
    }

    @Test
    fun prosodyAppliesOnlyToItsScope() {
        val compiled = plan("""<prosody rate="1.5" volume="+2dB">Inside</prosody> outside""")
        assertEquals(2, compiled.segments.size)
        val inside = compiled.segments[0] as SpeakSegment
        val outside = compiled.segments[1] as SpeakSegment
        assertEquals("Inside", inside.text)
        assertClose(1.5f, inside.speechRate)
        assertClose(1.2589254f, inside.gainLinear, 1e-4f)
        assertEquals("outside", outside.text)
        assertClose(1.0f, outside.speechRate)
        assertClose(1.0f, outside.gainLinear)
    }

    // ------------------------------------------------------------ <emphasis>

    @Test
    fun emphasisStrongSubtlySlowsAndBoosts() {
        val segment = singleSpeak("""<emphasis level="strong">Critical</emphasis>""")
        assertEquals("Critical", segment.text)
        assertClose(0.94f, segment.speechRate)
        assertClose(1.18f, segment.gainLinear)
    }

    @Test
    fun emphasisModerateSubtlyShapes() {
        val segment = singleSpeak("""<emphasis level="moderate">Notice</emphasis>""")
        assertClose(0.97f, segment.speechRate)
        assertClose(1.06f, segment.gainLinear)
    }

    @Test
    fun emphasisReducedSpeedsUpAndLowersGain() {
        val segment = singleSpeak("""<emphasis level="reduced">aside</emphasis>""")
        assertClose(1.06f, segment.speechRate)
        assertClose(0.85f, segment.gainLinear)
    }

    @Test
    fun emphasisMissingOrUnknownLevelFallsBackToModerate() {
        val missing = singleSpeak("<emphasis>Hi</emphasis>")
        assertClose(0.97f, missing.speechRate)
        assertClose(1.06f, missing.gainLinear)
        val unknown = singleSpeak("""<emphasis level="shout">Hi</emphasis>""")
        assertClose(0.97f, unknown.speechRate)
        assertClose(1.06f, unknown.gainLinear)
    }

    @Test
    fun emphasisCombinesWithOuterProsody() {
        val segment = singleSpeak(
            """<prosody rate="1.5" volume="2.0"><emphasis level="strong">Hi</emphasis></prosody>""",
        )
        assertClose(1.41f, segment.speechRate)
        assertClose(2.36f, segment.gainLinear)
    }

    // ------------------------------------------------------------ <say-as>

    @Test
    fun sayAsDigitsSpellsEachDigit() {
        assertEquals(
            "one two zero",
            singleSpeak("""<say-as interpret-as="digits">120</say-as>""").text,
        )
        assertEquals(
            "two zero two six",
            singleSpeak("""<say-as interpret-as="digits">2026</say-as>""").text,
        )
    }

    @Test
    fun sayAsDigitsHandlesDecimalPointAndSpaces() {
        assertEquals(
            "three point one four",
            singleSpeak("""<say-as interpret-as="digits">3.14</say-as>""").text,
        )
        assertEquals(
            "four two",
            singleSpeak("""<say-as interpret-as="digits">4 2</say-as>""").text,
        )
    }

    @Test
    fun sayAsCharactersSpellsLettersAndDigits() {
        assertEquals(
            "x r e a l",
            singleSpeak("""<say-as interpret-as="characters">XREAL</say-as>""").text,
        )
        assertEquals(
            "a one",
            singleSpeak("""<say-as interpret-as="characters">A1</say-as>""").text,
        )
    }

    @Test
    fun sayAsIsoDateExpandsNaturally() {
        assertEquals(
            "December twenty-sixth, twenty twenty-six",
            singleSpeak("""<say-as interpret-as="date">2026-12-26</say-as>""").text,
        )
        assertEquals(
            "January ninth, two thousand five",
            singleSpeak("""<say-as interpret-as="date">2005-01-09</say-as>""").text,
        )
    }

    @Test
    fun sayAsSlashDateExpandsNaturally() {
        assertEquals(
            "December twenty-sixth, twenty twenty-six",
            singleSpeak("""<say-as interpret-as="date">12/26/2026</say-as>""").text,
        )
        assertEquals(
            "December twenty-sixth, twenty twenty-six",
            singleSpeak("""<say-as interpret-as="date">12/26/26</say-as>""").text,
        )
        assertEquals(
            "July fourth, seventeen seventy-six",
            singleSpeak("""<say-as interpret-as="date">7/4/1776</say-as>""").text,
        )
    }

    @Test
    fun sayAsInvalidDatePassesThroughWithoutCrash() {
        assertEquals(
            "2026-13-40",
            singleSpeak("""<say-as interpret-as="date">2026-13-40</say-as>""").text,
        )
    }

    @Test
    fun sayAsTimeConverts24HourTo12HourAmPm() {
        assertEquals(
            "2:30 PM",
            singleSpeak("""<say-as interpret-as="time">14:30</say-as>""").text,
        )
        assertEquals(
            "9:05 AM",
            singleSpeak("""<say-as interpret-as="time">09:05</say-as>""").text,
        )
        assertEquals(
            "9:05 AM",
            singleSpeak("""<say-as interpret-as="time">9:05</say-as>""").text,
        )
    }

    @Test
    fun sayAsTimeHandlesMidnightNoonAndSeconds() {
        assertEquals(
            "12:15 AM",
            singleSpeak("""<say-as interpret-as="time">00:15</say-as>""").text,
        )
        assertEquals(
            "12:00 PM",
            singleSpeak("""<say-as interpret-as="time">12:00</say-as>""").text,
        )
        assertEquals(
            "11:59 PM",
            singleSpeak("""<say-as interpret-as="time">23:59</say-as>""").text,
        )
        assertEquals(
            "2:30:45 PM",
            singleSpeak("""<say-as interpret-as="time">14:30:45</say-as>""").text,
        )
    }

    @Test
    fun sayAsTimeKeepsExistingAmPmInput() {
        assertEquals(
            "2:30 PM",
            singleSpeak("""<say-as interpret-as="time">2:30 PM</say-as>""").text,
        )
    }

    @Test
    fun sayAsCurrencyFormatsDollarsAndCents() {
        assertEquals(
            "forty-nine dollars and ninety-nine cents",
            singleSpeak("""<say-as interpret-as="currency">${'$'}49.99</say-as>""").text,
        )
        assertEquals(
            "two dollars and one cent",
            singleSpeak("""<say-as interpret-as="currency">${'$'}2.01</say-as>""").text,
        )
    }

    @Test
    fun sayAsCurrencyHandlesSingularWholeAndCentsOnly() {
        assertEquals(
            "one dollar",
            singleSpeak("""<say-as interpret-as="currency">${'$'}1</say-as>""").text,
        )
        assertEquals(
            "fifty cents",
            singleSpeak("""<say-as interpret-as="currency">${'$'}0.50</say-as>""").text,
        )
        assertEquals(
            "one thousand two hundred ninety-nine dollars",
            singleSpeak("""<say-as interpret-as="currency">${'$'}1,299.00</say-as>""").text,
        )
    }

    @Test
    fun sayAsCurrencyHandlesNegativeAndPlainAmount() {
        assertEquals(
            "minus five dollars",
            singleSpeak("""<say-as interpret-as="currency">-${'$'}5</say-as>""").text,
        )
        assertEquals(
            "twelve dollars and fifty cents",
            singleSpeak("""<say-as interpret-as="currency">12.50</say-as>""").text,
        )
    }

    @Test
    fun sayAsOrdinalExpandsSuffixedNumbers() {
        assertEquals("third", singleSpeak("""<say-as interpret-as="ordinal">3rd</say-as>""").text)
        assertEquals("first", singleSpeak("""<say-as interpret-as="ordinal">1st</say-as>""").text)
        assertEquals("second", singleSpeak("""<say-as interpret-as="ordinal">2nd</say-as>""").text)
        assertEquals("twenty-first", singleSpeak("""<say-as interpret-as="ordinal">21st</say-as>""").text)
        assertEquals("eleventh", singleSpeak("""<say-as interpret-as="ordinal">11th</say-as>""").text)
        assertEquals("twelfth", singleSpeak("""<say-as interpret-as="ordinal">12th</say-as>""").text)
        assertEquals("thirteenth", singleSpeak("""<say-as interpret-as="ordinal">13th</say-as>""").text)
        assertEquals("one hundredth", singleSpeak("""<say-as interpret-as="ordinal">100th</say-as>""").text)
    }

    @Test
    fun sayAsOrdinalOnBareNumber() {
        assertEquals(
            "forty-second",
            singleSpeak("""<say-as interpret-as="ordinal">42</say-as>""").text,
        )
    }

    @Test
    fun unknownSayAsInterpretFallsBackToNormalizedText() {
        assertEquals(
            "120 hertz",
            singleSpeak("""<say-as interpret-as="telephone">120Hz</say-as>""").text,
        )
    }

    // ------------------------------------------------------------ general text normalizer

    @Test
    fun normalizerExpandsCommonUnits() {
        assertEquals("120 hertz", processor.normalizeText("120Hz"))
        assertEquals("24 kilohertz", processor.normalizeText("24kHz"))
        assertEquals("2.4 gigahertz", processor.normalizeText("2.4GHz"))
        assertEquals("10 milliseconds", processor.normalizeText("10ms"))
        assertEquals("3 decibels", processor.normalizeText("3dB"))
        assertEquals("8 gigabytes", processor.normalizeText("8GB"))
        assertEquals("2 pixels", processor.normalizeText("2px"))
        assertEquals("20 degrees Celsius", processor.normalizeText("20°C"))
    }

    @Test
    fun normalizerExpandsResolutionAndPercent() {
        assertEquals("1920 by 1200", processor.normalizeText("1920x1200"))
        assertEquals("1920 by 1200", processor.normalizeText("1920 × 1200"))
        assertEquals("75 percent", processor.normalizeText("75%"))
    }

    @Test
    fun normalizerExpandsTimeCurrencyAndOrdinal() {
        assertEquals("2:30 PM", processor.normalizeText("14:30"))
        assertEquals("2:30 PM", processor.normalizeText("2:30 PM"))
        assertEquals(
            "forty-nine dollars and ninety-nine cents",
            processor.normalizeText("\$49.99"),
        )
        assertEquals("third", processor.normalizeText("3rd"))
        assertEquals("twenty-first", processor.normalizeText("21st"))
    }

    @Test
    fun normalizerConvertsAmpersandAndDashes() {
        assertEquals("salt and pepper", processor.normalizeText("salt & pepper"))
        assertEquals("one, two", processor.normalizeText("one—two"))
    }

    @Test
    fun normalizerOutputIsStableWhenReapplied() {
        val once = processor.normalizeText("120Hz at 14:30 costs \$49.99 on the 3rd")
        assertEquals(once, processor.normalizeText(once))
    }

    // ------------------------------------------------------------ Markdown & ChatGPT stripping

    @Test
    fun stripsBoldItalicAndStrikethrough() {
        assertEquals("Hello world", singleSpeak("**Hello** *world*").text)
        assertEquals("gone kept", singleSpeak("~~gone~~ __kept__").text)
    }

    @Test
    fun stripsHeadingsAndBlockquotes() {
        val segment = singleSpeak("# Title\n## Subtitle\n> quoted")
        assertEquals("Title Subtitle quoted", segment.text)
    }

    @Test
    fun stripsBulletAndNumberedListPrefixes() {
        assertEquals(
            "one two three",
            singleSpeak("- one\n* two\n• three").text,
        )
        assertEquals(
            "First Second",
            singleSpeak("1. First\n2) Second").text,
        )
    }

    @Test
    fun stripsCodeFencesAndInlineCode() {
        assertEquals(
            "Before after",
            singleSpeak("Before ```kotlin\nval x = 1\n``` after").text,
        )
        assertEquals(
            "Before after",
            singleSpeak("Before ~~~\ncode\n~~~ after").text,
        )
        assertEquals(
            "Run ./gradlew test now",
            singleSpeak("Run `./gradlew test` now").text,
        )
    }

    @Test
    fun stripsStrayFenceLinesAndHorizontalRules() {
        assertEquals("above below", singleSpeak("above\n---\nbelow").text)
        assertEquals("text", singleSpeak("text\n```").text)
    }

    @Test
    fun stripsMarkdownLinksAndImagesKeepingVisibleText() {
        assertEquals("Blood Aura", singleSpeak("[Blood Aura](https://bloodxr.com)").text)
        assertEquals("logo", singleSpeak("![logo](https://bloodxr.com/logo.png)").text)
    }

    @Test
    fun expandsBareUrlsToSpokenDomain() {
        assertEquals("bloodxr dot com", singleSpeak("https://bloodxr.com").text)
        assertEquals("bloodxr dot com", singleSpeak("http://www.bloodxr.com").text)
        assertEquals(
            "bloodxr dot com slash docs setup",
            singleSpeak("https://bloodxr.com/docs/setup").text,
        )
    }

    @Test
    fun urlPreservesTrailingPunctuation() {
        assertEquals("Visit bloodxr dot com.", singleSpeak("Visit https://bloodxr.com.").text)
    }

    @Test
    fun emailAddressesAreSpokenNaturally() {
        assertEquals(
            "support at bloodxr dot com",
            singleSpeak("support@bloodxr.com").text,
        )
    }

    @Test
    fun stripsEmojisIncludingZwjFlagsAndSkinTones() {
        assertEquals("Hello world", singleSpeak("Hello 👋 world 🚀").text)
        assertEquals("Family time", singleSpeak("Family 👨‍👩‍👧 time").text)
        assertEquals("USA", singleSpeak("USA 🇺🇸").text)
        assertEquals("Hi there", singleSpeak("Hi👋there").text)
        assertEquals("ok", singleSpeak("👍🏽 ok").text)
    }

    @Test
    fun emojiOnlyInputProducesEmptyPlan() {
        assertTrue(plan("😀😀").isEmpty())
    }

    @Test
    fun stripsMarkdownTables() {
        assertEquals(
            "A B 1 2",
            singleSpeak("| A | B |\n|---|---|\n| 1 | 2 |").text,
        )
    }

    @Test
    fun stripsFullChatGptStyleResponse() {
        val input = "## Latest\n- **Battery** is 92% 🔋\n- Open https://bloodxr.com for details ✅"
        assertEquals(
            "Latest Battery is 92 percent Open bloodxr dot com for details",
            singleSpeak(input).text,
        )
    }

    // ------------------------------------------------------------ mixed / malformed SSML safety

    @Test
    fun mixedMarkdownAndSsmlCompilesInOrder() {
        val compiled = plan(
            "**Hello** <break time=\"350ms\"/> " +
                "<prosody rate=\"1.15\" volume=\"+2dB\">world 120Hz</prosody>",
        )
        assertEquals(3, compiled.segments.size)
        assertEquals("Hello", (compiled.segments[0] as SpeakSegment).text)
        val pause = compiled.segments[1] as PauseSegment
        assertEquals(350, pause.durationMs)
        assertEquals(8_400, pause.sampleCountAt24kHz)
        val tail = compiled.segments[2] as SpeakSegment
        assertEquals("world 120 hertz", tail.text)
        assertClose(1.15f, tail.speechRate)
        assertClose(1.2589254f, tail.gainLinear, 1e-4f)
    }

    @Test
    fun sayAsInsideProsodyKeepsStyle() {
        val segment = singleSpeak(
            """<prosody rate="1.25" volume="0.8"><say-as interpret-as="currency">${'$'}49.99</say-as></prosody>""",
        )
        assertEquals("forty-nine dollars and ninety-nine cents", segment.text)
        assertClose(1.25f, segment.speechRate)
        assertClose(0.8f, segment.gainLinear)
    }

    @Test
    fun unknownTagsAreDroppedButContentIsKept() {
        assertEquals("Hello world", singleSpeak("<speak>Hello <b>world</b></speak>").text)
    }

    @Test
    fun malformedRateAttributeFallsBackToDefaults() {
        val segment = singleSpeak("""<prosody rate=>Hi</prosody>""")
        assertEquals("Hi", segment.text)
        assertClose(1.0f, segment.speechRate)
    }

    @Test
    fun malformedUnclosedTagIsPreservedAsLiteralTextWithoutCrash() {
        val segment = singleSpeak("Hello <prosody rate=\"2.0 Hello")
        assertTrue(segment.text.startsWith("Hello"))
        assertClose(1.0f, segment.speechRate)
    }

    @Test
    fun malformedEmptyTagAndComparisonTextDoNotCrash() {
        val empty = singleSpeak("<>")
        assertEquals("<>", empty.text)
        val comparison = singleSpeak("1 < 2 and 3 > 2")
        assertTrue(comparison.text.contains("1 < 2 and 3 > 2"))
    }

    @Test
    fun interleavedAndStrayClosingTagsRecoverSafely() {
        val compiled = plan("""<prosody rate="1.5">A<emphasis level="strong">B</prosody>C""")
        assertTrue(compiled.segments.isNotEmpty())
        val last = compiled.segments.last() as SpeakSegment
        assertEquals("C", last.text)
        assertClose(1.0f, last.speechRate)
    }

    @Test
    fun breakInsideProsodyDoesNotLeakStyleToNextSegment() {
        val compiled = plan("""<prosody rate="1.5">A<break time="350ms"/>B</prosody>""")
        assertEquals(3, compiled.segments.size)
        assertClose(1.5f, (compiled.segments[0] as SpeakSegment).speechRate)
        assertEquals(350, (compiled.segments[1] as PauseSegment).durationMs)
        assertClose(1.5f, (compiled.segments[2] as SpeakSegment).speechRate)
    }

    // ------------------------------------------------------------ plan duration and pause PCM

    @Test
    fun renderPausePcm24kHzProducesExactZeroSampleCount() {
        val pcm350 = NeuTtsProsodyProcessor.renderPausePcm24kHz(350)
        assertEquals(8_400, pcm350.size)
        assertTrue(pcm350.all { it == 0f })

        val pcm1200 = NeuTtsProsodyProcessor.renderPausePcm24kHz(1_200)
        assertEquals(28_800, pcm1200.size)
        assertTrue(pcm1200.all { it == 0f })

        assertEquals(24, NeuTtsProsodyProcessor.renderPausePcm24kHz(1).size)
        assertEquals(0, NeuTtsProsodyProcessor.renderPausePcm24kHz(0).size)
        assertEquals(0, NeuTtsProsodyProcessor.renderPausePcm24kHz(-50).size)
    }

    @Test
    fun pauseSegmentRendersItsOwnZeroPcm() {
        val pause = singlePause("""<break time="350ms"/>""")
        val pcm = FloatArray(pause.sampleCountAt24kHz)
        assertTrue(pcm.all { it == 0f })
        assertEquals(8_400, NeuTtsProsodyProcessor.samplesForDurationMs(pause.durationMs))
    }

    @Test
    fun planRenderPauseHelperMatchesProcessorCompanion() {
        val compiled = plan("Hello")
        val fromPlan = compiled.renderPausePcm24kHz(250)
        val fromCompanion = NeuTtsProsodyProcessor.renderPausePcm24kHz(250)
        assertEquals(6_000, fromPlan.size)
        assertTrue(fromPlan.contentEquals(fromCompanion))
    }

    @Test
    fun estimateDurationMsSumsPausesExactly() {
        val compiled = plan("""<break time="350ms"/><break time="1.2s"/>""")
        assertEquals(1_550L, compiled.estimateDurationMs())
    }

    @Test
    fun estimateDurationMsUsesWordCountAndSpeechRate() {
        assertEquals(600L, plan("Hello world").estimateDurationMs())
        assertEquals(300L, plan("""<prosody rate="2.0">Hello world</prosody>""").estimateDurationMs())
        assertEquals(1_200L, plan("""<prosody rate="0.5">Hello world</prosody>""").estimateDurationMs())
    }

    @Test
    fun estimateDurationMsCombinesSpeechAndPause() {
        val compiled = plan("""Hello world <break time="350ms"/> again""")
        // 600 ms (2 words) + 350 ms pause + 300 ms (1 word)
        assertEquals(1_250L, compiled.estimateDurationMs())
    }

    @Test
    fun emptySpeakSegmentsAreNotCreatedForWhitespaceOnlyChunks() {
        val compiled = plan("""<break time="200ms"/>   <break time="300ms"/>""")
        assertEquals(2, compiled.segments.size)
        assertFalse(compiled.segments.any { it is SpeakSegment })
        assertEquals(500L, compiled.estimateDurationMs())
    }
}
