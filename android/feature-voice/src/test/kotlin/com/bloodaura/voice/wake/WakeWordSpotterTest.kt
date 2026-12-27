package com.bloodaura.voice.wake

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class WakeWordSpotterTest {

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun tonePcm(
        frequencyHz: Double,
        amplitude: Float,
        samples: Int,
        sampleRate: Int = WAKE_SAMPLE_RATE,
    ): ShortArray = ShortArray(samples) { i ->
        (sin(2.0 * PI * frequencyHz * i / sampleRate) * amplitude * 32767.0)
            .toInt().toShort()
    }

    private fun noisePcm(seed: Int, amplitude: Float, samples: Int): ShortArray {
        var state = seed
        return ShortArray(samples) {
            state = state * 1664525 + 1013904223
            val n = ((state ushr 16) and 0x7FFF) / 16384f - 1f
            (n * amplitude * 32767f).toInt().toShort()
        }
    }

    private fun concat(vararg parts: ShortArray): ShortArray {
        val total = parts.sumOf { it.size }
        val out = ShortArray(total)
        var cursor = 0
        for (part in parts) {
            System.arraycopy(part, 0, out, cursor, part.size)
            cursor += part.size
        }
        return out
    }

    private fun withTail(pcm: ShortArray, tailHops: Int = 4): ShortArray =
        concat(pcm, ShortArray(tailHops * WAKE_HOP_SAMPLES))

    private fun frameCountFor(sampleCount: Int): Int =
        if (sampleCount < WAKE_WINDOW_SAMPLES) 0
        else (sampleCount - WAKE_WINDOW_SAMPLES) / WAKE_HOP_SAMPLES + 1

    private fun feedScorer(
        scorer: WakeWordScorer,
        pcm: ShortArray,
        startTimestampMs: Long = 0L,
        tailHops: Int = 4,
        assistantSpeaking: Boolean = false,
    ): List<WakeScore> {
        val extractor = WakeAcousticFeatureExtractor()
        val input = withTail(pcm, tailHops)
        val frames = frameCountFor(input.size)
        val results = ArrayList<WakeScore>(frames)
        for (i in 0 until frames) {
            val frame = extractor.extract(input, i * WAKE_HOP_SAMPLES)
            results += scorer.evaluate(frame, startTimestampMs + i * WAKE_HOP_MS.toLong(), assistantSpeaking)
        }
        return results
    }

    private fun spotterWith(
        tier: WakeWordPowerTier = WakeWordPowerTier.ALWAYS_ON_NPU,
        neural: WakeNeuralScorer? = null,
        provider: () -> Boolean = { false },
        configure: WakeWordSpotterConfig.() -> WakeWordSpotterConfig = { this },
    ): WakeWordSpotter {
        val config = WakeWordSpotterConfig(powerTier = tier).configure()
        return WakeWordSpotter(config, neural, provider)
    }

    // -----------------------------------------------------------------------
    // Acoustic feature extractor
    // -----------------------------------------------------------------------

    @Test
    fun extractorConstantsMatch25msWindow10msHop16k() {
        assertEquals(16_000, WakeAcousticFeatureExtractor.SAMPLE_RATE)
        assertEquals(25, WakeAcousticFeatureExtractor.WINDOW_MS)
        assertEquals(10, WakeAcousticFeatureExtractor.HOP_MS)
        assertEquals(400, WakeAcousticFeatureExtractor.WINDOW_SAMPLES)
        assertEquals(160, WakeAcousticFeatureExtractor.HOP_SAMPLES)
        assertEquals(16, WakeAcousticFeatureExtractor.MEL_BANDS)
        assertEquals(512, WakeAcousticFeatureExtractor.FFT_SIZE)
    }

    @Test
    fun extractorRejectsNon16kSampleRate() {
        assertThrows(IllegalArgumentException::class.java) { WakeAcousticFeatureExtractor(48_000) }
    }

    @Test
    fun extractorRejectsTooShortBuffer() {
        val extractor = WakeAcousticFeatureExtractor()
        assertThrows(IllegalArgumentException::class.java) {
            extractor.extract(ShortArray(WAKE_WINDOW_SAMPLES - 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            extractor.extract(ShortArray(WAKE_WINDOW_SAMPLES), offset = 1)
        }
    }

    @Test
    fun extractorReusesSameFrameAndArrayForZeroPerFrameAllocation() {
        val extractor = WakeAcousticFeatureExtractor()
        val pcm = tonePcm(440.0, 0.3f, WAKE_WINDOW_SAMPLES * 2)
        val first = extractor.extract(pcm, 0)
        val melArray = first.logMelEnergies
        val second = extractor.extract(pcm, WAKE_HOP_SAMPLES)
        assertSame(first, second)
        assertSame(melArray, second.logMelEnergies)
    }

    @Test
    fun extractorProducesFinite16BandLogMelForTone() {
        val extractor = WakeAcousticFeatureExtractor()
        val frame = extractor.extract(tonePcm(880.0, 0.4f, WAKE_WINDOW_SAMPLES))
        assertEquals(WAKE_MEL_BANDS, frame.logMelEnergies.size)
        frame.logMelEnergies.forEach { assertTrue("value must be finite", it.isFinite()) }
        assertTrue(frame.rms > 0f)
        assertTrue(frame.spectralFlatness in 0f..1f)
    }

    @Test
    fun extractorSilenceHasZeroRmsAndHighFlatness() {
        val extractor = WakeAcousticFeatureExtractor()
        val frame = extractor.extract(ShortArray(WAKE_WINDOW_SAMPLES))
        assertEquals(0f, frame.rms, 0f)
        assertEquals(-120f, frame.rmsDb, 0.01f)
        assertTrue(frame.spectralFlatness > 0.95f)
        frame.logMelEnergies.forEach { assertTrue(it.isFinite()) }
    }

    @Test
    fun extractorPureToneIsMoreTonalThanWhiteNoise() {
        val extractor = WakeAcousticFeatureExtractor()
        val tone = extractor.extract(tonePcm(1000.0, 0.5f, WAKE_WINDOW_SAMPLES))
        val toneFlatness = tone.spectralFlatness
        val noise = extractor.extract(noisePcm(1234, 0.4f, WAKE_WINDOW_SAMPLES))
        val noiseFlatness = noise.spectralFlatness
        assertTrue("tone flatness=$toneFlatness noise=$noiseFlatness", toneFlatness < noiseFlatness)
        assertTrue(toneFlatness < 0.25f)
        assertTrue(noiseFlatness > 0.35f)
    }

    @Test
    fun extractorRmsTracksAmplitude() {
        val extractor = WakeAcousticFeatureExtractor()
        val loud = extractor.extract(tonePcm(500.0, 0.8f, WAKE_WINDOW_SAMPLES))
        val loudRms = loud.rms
        val quiet = extractor.extract(tonePcm(500.0, 0.1f, WAKE_WINDOW_SAMPLES))
        val quietRms = quiet.rms
        assertTrue(loudRms > quietRms * 5f)
        assertEquals(0.8f / kotlin.math.sqrt(2f), loudRms, 0.05f)
    }

    @Test
    fun extractorLoudFrameHasHigherLogMelEnergyThanQuietFrame() {
        val extractor = WakeAcousticFeatureExtractor()
        val loud = extractor.extract(tonePcm(700.0, 0.8f, WAKE_WINDOW_SAMPLES))
        val loudMean = loud.logMelEnergies.average()
        val quiet = extractor.extract(tonePcm(700.0, 0.05f, WAKE_WINDOW_SAMPLES))
        val quietMean = quiet.logMelEnergies.average()
        assertTrue("loud=$loudMean quiet=$quietMean", loudMean > quietMean + 1.0)
    }

    @Test
    fun extractorSeparatesLowAndHighFrequencyTonesAcrossMelBands() {
        val extractor = WakeAcousticFeatureExtractor()
        val low = extractor.extract(tonePcm(300.0, 0.5f, WAKE_WINDOW_SAMPLES))
        val lowPeakBand = low.logMelEnergies.indices.maxByOrNull { low.logMelEnergies[it] }!!
        val high = extractor.extract(tonePcm(5000.0, 0.5f, WAKE_WINDOW_SAMPLES))
        val highPeakBand = high.logMelEnergies.indices.maxByOrNull { high.logMelEnergies[it] }!!
        assertTrue("lowPeak=$lowPeakBand highPeak=$highPeakBand", lowPeakBand < highPeakBand)
        assertTrue(lowPeakBand <= 3)
        assertTrue(highPeakBand >= 10)
    }

    @Test
    fun extractorIsDeterministicAndIncrementsFrameIndex() {
        val extractor = WakeAcousticFeatureExtractor()
        val pcm = tonePcm(1200.0, 0.35f, WAKE_WINDOW_SAMPLES)
        val first = extractor.extract(pcm).copyLogMel()
        assertEquals(0L, extractor.frame.frameIndex)
        val second = extractor.extract(pcm).copyLogMel()
        assertEquals(1L, extractor.frame.frameIndex)
        assertArrayEquals(first, second, 0f)
    }

    @Test
    fun extractorCopyLogMelIntoWorksAndValidatesSize() {
        val extractor = WakeAcousticFeatureExtractor()
        val frame = extractor.extract(tonePcm(650.0, 0.4f, WAKE_WINDOW_SAMPLES))
        val dest = FloatArray(WAKE_MEL_BANDS + 4)
        frame.copyLogMelInto(dest, 2)
        for (i in 0 until WAKE_MEL_BANDS) {
            assertEquals(frame.logMelEnergies[i], dest[i + 2], 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            frame.copyLogMelInto(FloatArray(8), 0)
        }
    }

    @Test
    fun extractorStaticRmsHelperMatchesFrameRms() {
        val pcm = tonePcm(1000.0, 0.4f, WAKE_WINDOW_SAMPLES)
        val extractor = WakeAcousticFeatureExtractor()
        val frameRms = extractor.extract(pcm).rms
        val helperRms = WakeAcousticFeatureExtractor.computeRms(pcm)
        assertEquals(frameRms, helperRms, 1e-5f)
        assertEquals(-40f, WakeAcousticFeatureExtractor.rmsToDb(0.01f), 0.05f)
        assertEquals(-120f, WakeAcousticFeatureExtractor.rmsToDb(0f), 0f)
    }

    // -----------------------------------------------------------------------
    // Pre-wake ring buffer
    // -----------------------------------------------------------------------

    @Test
    fun ringBufferRetainsLast1200msAt16k() {
        val ring = PreWakeAudioRingBuffer()
        assertEquals(19_200, ring.capacitySamples)
        val input = ShortArray(30_000) { (it % 30_000).toShort() }
        ring.write(input)
        assertEquals(19_200, ring.size)
        assertEquals(1_200, ring.durationMs)
        val snapshot = ring.snapshot()
        assertEquals(19_200, snapshot.size)
        assertEquals(input[30_000 - 19_200], snapshot.first())
        assertEquals(input.last(), snapshot.last())
    }

    @Test
    fun ringBufferWrapsChronologicallyAcrossMultipleWrites() {
        val ring = PreWakeAudioRingBuffer(capacityMs = 100)
        val capacity = ring.capacitySamples
        assertEquals(1_600, capacity)
        val first = ShortArray(1_000) { (it + 1).toShort() }
        val second = ShortArray(1_000) { (it + 1_001).toShort() }
        ring.write(first)
        ring.write(second)
        val snapshot = ring.snapshot()
        assertEquals(capacity, snapshot.size)
        assertEquals((2_001 - capacity).toShort(), snapshot.first())
        assertEquals(2_000.toShort(), snapshot.last())
        assertEquals(100, ring.durationMs)
    }

    @Test
    fun ringBufferClearEmptiesAndSmallWritesPreserveSize() {
        val ring = PreWakeAudioRingBuffer()
        assertTrue(ring.isEmpty)
        assertArrayEquals(ShortArray(0), ring.snapshot())
        ring.write(shortArrayOf(10, 20, 30))
        assertEquals(3, ring.size)
        assertEquals(0, ring.durationMs)
        assertArrayEquals(shortArrayOf(10, 20, 30), ring.snapshot())
        ring.clear()
        assertTrue(ring.isEmpty)
        assertEquals(0, ring.snapshot().size)
    }

    @Test
    fun ringBufferPushSingleSamplesMatchesBulkWrite() {
        val ring = PreWakeAudioRingBuffer(capacityMs = 100)
        for (i in 0 until 2_000) ring.push((i - 1_000).toShort())
        val snapshot = ring.snapshot()
        assertEquals(1_600, snapshot.size)
        assertEquals((-600).toShort(), snapshot.first())
        assertEquals(999.toShort(), snapshot.last())
    }

    // -----------------------------------------------------------------------
    // Phrase synthesis, built-ins, templates
    // -----------------------------------------------------------------------

    @Test
    fun builtInWakePhrasesIncludeHeyAuraOkayAuraAndAura() {
        assertEquals(listOf("Hey Aura", "Okay Aura", "Aura"), BuiltInWakePhrases.DEFAULT_PHRASES)
        assertTrue(BuiltInWakePhrases.isBuiltIn("  hey   AURA "))
        assertFalse(BuiltInWakePhrases.isBuiltIn("Hey Jarvis"))
        assertEquals("hey aura", BuiltInWakePhrases.canonicalPhrase("  HEY   Aura "))
    }

    @Test
    fun phraseSynthesizerIsDeterministicAndBoundsAmplitude() {
        val a = WakePhraseSynthesizer.synthesize("Hey Aura")
        val b = WakePhraseSynthesizer.synthesize("Hey Aura")
        assertArrayEquals(a, b)
        assertTrue(a.size > 2_000)
        assertTrue(a.any { it.toInt() != 0 })
        assertTrue(a.all { abs(it.toInt()) <= 32767 })
        val c = WakePhraseSynthesizer.synthesize("Okay Aura")
        assertFalse(a.contentEquals(c))
    }

    @Test
    fun phraseSynthesizerRejectsBlankAndWrongRate() {
        assertThrows(IllegalArgumentException::class.java) { WakePhraseSynthesizer.synthesize("   ") }
        assertThrows(IllegalArgumentException::class.java) { WakePhraseSynthesizer.synthesize("Aura", 8_000) }
    }

    @Test
    fun wakeTemplateFromPcmNormalizesFramesAndCapsLength() {
        val pcm = WakePhraseSynthesizer.synthesize("Aura")
        val template = WakeTemplate.fromPcm("Aura", pcm)
        assertEquals("Aura", template.phrase)
        assertEquals(frameCountFor(pcm.size).coerceAtMost(WakeTemplate.MAX_FRAMES), template.frameCount)
        assertEquals(template.frameCount * WAKE_MEL_BANDS, template.normalizedFrames.size)
        assertTrue(template.norms.all { it >= 0f })
    }

    @Test
    fun wakeTemplateRejectsInvalidInput() {
        assertThrows(IllegalArgumentException::class.java) {
            WakeTemplate.fromPcm("", ShortArray(1_000))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WakeTemplate.fromPcm("Aura", ShortArray(100))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WakeTemplate.fromPcm("Aura", ShortArray(1_000), 8_000)
        }
    }

    @Test
    fun wakeTemplateFromLogMelFramesCapsAtMaxFrames() {
        val frames = List(120) { i -> FloatArray(WAKE_MEL_BANDS) { b -> -10f - i * 0.1f - b } }
        val template = WakeTemplate.fromLogMelFrames("Long Phrase", frames)
        assertEquals(WakeTemplate.MAX_FRAMES, template.frameCount)
        assertThrows(IllegalArgumentException::class.java) {
            WakeTemplate.fromLogMelFrames("Empty", emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            WakeTemplate.fromLogMelFrames("Bad", listOf(FloatArray(4)))
        }
    }

    @Test
    fun builtInTemplatesAreDistinctAndCached() {
        val hey = BuiltInWakePhrases.templateFor("Hey Aura")
        val okay = BuiltInWakePhrases.templateFor("okay aura")
        val aura = BuiltInWakePhrases.templateFor("Aura")
        assertSame(hey, BuiltInWakePhrases.templateFor("  hey aura "))
        assertEquals("Okay Aura", okay.phrase)
        assertTrue(hey.frameCount > aura.frameCount)
        assertTrue(okay.frameCount > hey.frameCount)
    }

    // -----------------------------------------------------------------------
    // Scorer: DTW, fusion, smoothing, sensitivity
    // -----------------------------------------------------------------------

    @Test
    fun scorerExactTemplateMatchTriggersAfterThreeSustainedFrames() {
        val phrase = "Aura"
        val pcm = WakePhraseSynthesizer.synthesize(phrase)
        val scorer = WakeWordScorer()
        scorer.enrollPhrase(phrase, BuiltInWakePhrases.templateFor(phrase))
        val scores = feedScorer(scorer, pcm)
        val triggerIndex = scores.indexOfFirst { it.triggered }
        assertTrue("expected trigger, got ${scores.map { it.fusedScore }}", triggerIndex >= 0)
        val triggered = scores[triggerIndex]
        assertEquals("Aura", triggered.bestPhrase)
        assertTrue(triggered.dtwScore > 0.8f)
        assertEquals(WakeRejection.NONE, triggered.rejection)
        assertEquals(3, triggered.consecutiveAboveThreshold)
        assertEquals(1, scorer.triggerCount)
        // The two preceding frames must have been above threshold but not yet sustained.
        assertTrue(scores[triggerIndex - 1].consecutiveAboveThreshold >= 1)
        assertFalse(scores[triggerIndex - 1].triggered)
    }

    @Test
    fun scorerDoesNotTriggerBeforeSustainingThreeFrames() {
        val phrase = "Aura"
        val pcm = WakePhraseSynthesizer.synthesize(phrase)
        val scorer = WakeWordScorer(WakeScorerConfig(consecutiveFrames = 3))
        scorer.enrollPhrase(phrase, BuiltInWakePhrases.templateFor(phrase))
        val extractor = WakeAcousticFeatureExtractor()
        // Feed exactly enough for template end + only 2 above-threshold frames.
        val baseFrames = frameCountFor(pcm.size)
        val input = withTail(pcm, 1)
        val total = frameCountFor(input.size)
        var lastScore: WakeScore? = null
        for (i in 0 until minOf(total, baseFrames + 1)) {
            lastScore = scorer.evaluate(extractor.extract(input, i * WAKE_HOP_SAMPLES), i * 10L)
        }
        assertNotNull(lastScore)
        assertFalse(lastScore!!.triggered)
        assertTrue(lastScore!!.consecutiveAboveThreshold in 1..2)
        assertEquals(WakeRejection.NOT_SUSTAINED, lastScore!!.rejection)
        assertEquals(0, scorer.triggerCount)
    }

    @Test
    fun scorerBelowThresholdFramesResetConsecutiveCounter() {
        val phrase = "Aura"
        val pcm = WakePhraseSynthesizer.synthesize(phrase)
        val scorer = WakeWordScorer()
        scorer.enrollPhrase(phrase, BuiltInWakePhrases.templateFor(phrase))
        val extractor = WakeAcousticFeatureExtractor()
        // First get one above-threshold frame (phrase end).
        val baseFrames = frameCountFor(pcm.size)
        for (i in 0 until baseFrames) {
            scorer.evaluate(extractor.extract(pcm, i * WAKE_HOP_SAMPLES), i * 10L)
        }
        val above = scorer.lastRejection
        assertEquals(WakeRejection.NOT_SUSTAINED, above)
        // Now feed unrelated low-energy tone frames until history scrolls phrase out.
        val unrelated = tonePcm(3_000.0, 0.02f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 30)
        var sawReset = false
        for (i in 0 until frameCountFor(unrelated.size)) {
            val score = scorer.evaluate(extractor.extract(unrelated, i * WAKE_HOP_SAMPLES), 2_000L + i * 10L)
            if (score.consecutiveAboveThreshold == 0) sawReset = true
        }
        assertTrue(sawReset)
    }

    @Test
    fun scorerRefractoryCooldownRejectsRetriggerThenAllowsAfter1500ms() {
        val phrase = "Aura"
        val pcm = WakePhraseSynthesizer.synthesize(phrase)
        val scorer = WakeWordScorer(WakeScorerConfig(cooldownMs = 1_500L))
        scorer.enrollPhrase(phrase, BuiltInWakePhrases.templateFor(phrase))
        val extractor = WakeAcousticFeatureExtractor()
        val input = withTail(pcm, 4)
        val frames = frameCountFor(input.size)
        var triggerTs = -1L
        for (i in 0 until frames) {
            val s = scorer.evaluate(extractor.extract(input, i * WAKE_HOP_SAMPLES), 1_000L + i * 10L)
            if (s.triggered) triggerTs = 1_000L + i * 10L
        }
        assertTrue(triggerTs > 0L)
        assertTrue(scorer.isInCooldown(triggerTs + 1_499L))
        assertFalse(scorer.isInCooldown(triggerTs + 1_500L))
        // Feed another phrase 500 ms later: must be rejected by cooldown.
        val duringCooldown = feedScorer(scorer, pcm, startTimestampMs = triggerTs + 500L)
        assertTrue(duringCooldown.none { it.triggered })
        assertTrue(duringCooldown.any { it.rejection == WakeRejection.COOLDOWN })
        assertEquals(1, scorer.triggerCount)
        // Feed another phrase after cooldown expiry: must trigger again.
        val afterCooldown = feedScorer(scorer, pcm, startTimestampMs = triggerTs + 2_000L)
        assertTrue(afterCooldown.any { it.triggered })
        assertEquals(2, scorer.triggerCount)
    }

    @Test
    fun scorerSuppressesTriggerWhileAssistantTtsIsSpeaking() {
        val extractor = WakeAcousticFeatureExtractor()
        val pcm = withTail(tonePcm(600.0, 0.4f, 400 + WAKE_HOP_SAMPLES * 8), 0)
        val scorer = WakeWordScorer(
            WakeScorerConfig(initialNoiseFloorDb = -60f),
            neuralScorer = WakeNeuralScorer { _ -> 1f },
        )
        val frames = frameCountFor(pcm.size)
        val suppressed = ArrayList<WakeScore>()
        for (i in 0 until frames) {
            suppressed += scorer.evaluate(extractor.extract(pcm, i * WAKE_HOP_SAMPLES), i * 10L, assistantSpeaking = true)
        }
        assertTrue(suppressed.all { it.rejection == WakeRejection.TTS_ACTIVE })
        assertTrue(suppressed.none { it.triggered })
        assertEquals(0, scorer.triggerCount)
        assertEquals(-60f, scorer.noiseFloorDb, 0f)
        // Immediately after TTS stops, three valid frames trigger (history was cleared, no stale echo).
        val after = (0 until 3).map { i ->
            scorer.evaluate(extractor.extract(pcm, i * WAKE_HOP_SAMPLES), 5_000L + i * 10L)
        }
        assertEquals(1, after[0].consecutiveAboveThreshold)
        assertEquals(2, after[1].consecutiveAboveThreshold)
        assertTrue(after[2].triggered)
    }

    @Test
    fun scorerRejectsLowSnrFramesBelowEightDbMargin() {
        val extractor = WakeAcousticFeatureExtractor()
        val quietTone = tonePcm(500.0, 0.015f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 4)
        val scorer = WakeWordScorer(
            WakeScorerConfig(
                initialNoiseFloorDb = -20f,
                noiseFloorRiseAlpha = 0f,
                noiseFloorFallAlpha = 0f,
                snrMarginDb = 8f,
            ),
            neuralScorer = WakeNeuralScorer { _ -> 1f },
        )
        val scores = (0 until 4).map { i ->
            scorer.evaluate(extractor.extract(quietTone, i * WAKE_HOP_SAMPLES), i * 10L)
        }
        assertTrue(scores.none { it.triggered })
        assertTrue(scores.all { it.snrDb < 8f })
        assertTrue(scores.any { it.rejection == WakeRejection.LOW_SNR })
        assertEquals(0, scorer.triggerCount)
    }

    @Test
    fun scorerAllowsHighSnrFramesAboveMargin() {
        val extractor = WakeAcousticFeatureExtractor()
        val loudTone = tonePcm(500.0, 0.4f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 4)
        val scorer = WakeWordScorer(
            WakeScorerConfig(initialNoiseFloorDb = -60f),
            neuralScorer = WakeNeuralScorer { _ -> 0.95f },
        )
        var triggered = false
        for (i in 0 until 4) {
            val s = scorer.evaluate(extractor.extract(loudTone, i * WAKE_HOP_SAMPLES), i * 10L)
            assertTrue("snr should clear +8 dB, was ${s.snrDb}", s.snrDb > 8f)
            if (s.triggered) triggered = true
        }
        assertTrue(triggered)
    }

    @Test
    fun scorerNeuralOnlyScoreTriggersWithoutTemplates() {
        val extractor = WakeAcousticFeatureExtractor()
        val pcm = tonePcm(700.0, 0.3f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 5)
        val scorer = WakeWordScorer(neuralScorer = WakeNeuralScorer { _ -> 0.92f })
        var triggered = false
        for (i in 0 until 4) {
            val s = scorer.evaluate(extractor.extract(pcm, i * WAKE_HOP_SAMPLES), i * 10L)
            assertEquals(0f, s.dtwScore, 0f)
            assertEquals(0.92f, s.neuralScore, 1e-4f)
            assertEquals(0.92f, s.fusedScore, 1e-4f)
            if (s.triggered) triggered = true
        }
        assertTrue(triggered)
    }

    @Test
    fun scorerFusesDtwAndNeuralWithConfiguredWeights() {
        val phrase = "Aura"
        val scorer = WakeWordScorer(
            WakeScorerConfig(dtwWeight = 0.6f, neuralWeight = 0.4f),
            neuralScorer = WakeNeuralScorer { _ -> 1f },
        )
        scorer.enrollPhrase(phrase, BuiltInWakePhrases.templateFor(phrase))
        val extractor = WakeAcousticFeatureExtractor()
        val frame = extractor.extract(tonePcm(600.0, 0.3f, WAKE_WINDOW_SAMPLES))
        val score = scorer.evaluate(frame, 0L)
        assertEquals(0f, score.dtwScore, 0f) // not enough history for the template
        assertEquals(1f, score.neuralScore, 1e-5f)
        assertEquals(0.4f, score.fusedScore, 1e-4f)
        assertFalse(score.triggered)
    }

    @Test
    fun scorerWithNoTemplatesAndNoNeuralNeverTriggers() {
        val extractor = WakeAcousticFeatureExtractor()
        val frame = extractor.extract(tonePcm(600.0, 0.5f, WAKE_WINDOW_SAMPLES))
        val scorer = WakeWordScorer()
        val score = scorer.evaluate(frame, 0L)
        assertEquals(0f, score.fusedScore, 0f)
        assertEquals(WakeRejection.BELOW_THRESHOLD, score.rejection)
        assertFalse(score.triggered)
    }

    @Test
    fun scorerSensitivityMapsToThresholdAndClamps() {
        val scorer = WakeWordScorer()
        assertEquals(0.995f, scorer.thresholdForSensitivity(0f), 1e-4f)
        assertEquals(0.86f, scorer.thresholdForSensitivity(1f), 1e-4f)
        assertEquals(0.9275f, scorer.thresholdForSensitivity(0.5f), 1e-4f)
        scorer.setSensitivity(0.2f)
        assertEquals(0.2f, scorer.sensitivity, 0f)
        assertEquals(scorer.thresholdForSensitivity(0.2f), scorer.currentThreshold, 0f)
        scorer.setSensitivity(-3f)
        assertEquals(0f, scorer.sensitivity, 0f)
        scorer.setSensitivity(9f)
        assertEquals(1f, scorer.sensitivity, 0f)
        assertEquals(0.86f, scorer.currentThreshold, 1e-4f)
    }

    @Test
    fun scorerHigherSensitivityTriggersOnLowerNeuralPosterior() {
        val extractor = WakeAcousticFeatureExtractor()
        val pcm = tonePcm(700.0, 0.3f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 3)
        fun run(sensitivity: Float): Boolean {
            val scorer = WakeWordScorer(
                WakeScorerConfig(sensitivity = sensitivity),
                neuralScorer = WakeNeuralScorer { _ -> 0.90f },
            )
            var fired = false
            for (i in 0 until 4) {
                if (scorer.evaluate(extractor.extract(pcm, i * WAKE_HOP_SAMPLES), i * 10L).triggered) fired = true
            }
            return fired
        }
        assertFalse(run(0.0f))
        assertTrue(run(1.0f))
    }

    @Test
    fun scorerAdaptiveNoiseFloorRisesSlowlyAndFallsQuickly() {
        val extractor = WakeAcousticFeatureExtractor()
        val scorer = WakeWordScorer(
            WakeScorerConfig(
                initialNoiseFloorDb = -70f,
                floorMinDb = -80f,
                floorMaxDb = -15f,
                noiseFloorRiseAlpha = 0.05f,
                noiseFloorFallAlpha = 0.4f,
            ),
        )
        val ambient = tonePcm(400.0, 0.02f, WAKE_WINDOW_SAMPLES)
        val startFloor = scorer.noiseFloorDb
        for (i in 0 until 20) scorer.evaluate(extractor.extract(ambient), i * 10L)
        val raisedFloor = scorer.noiseFloorDb
        assertTrue("floor should rise toward ambient: $startFloor -> $raisedFloor", raisedFloor > startFloor)
        val beforeFall = scorer.noiseFloorDb
        val silence = ShortArray(WAKE_WINDOW_SAMPLES)
        for (i in 0 until 5) scorer.evaluate(extractor.extract(silence), 1_000L + i * 10L)
        val afterFall = scorer.noiseFloorDb
        assertTrue("floor should fall for silence: $beforeFall -> $afterFall", afterFall < beforeFall)
        assertTrue(afterFall >= -80f)
    }

    @Test
    fun scorerSkipFrameResetsSustainAndUpdatesNoiseFloor() {
        val scorer = WakeWordScorer(
            WakeScorerConfig(initialNoiseFloorDb = -60f),
            neuralScorer = WakeNeuralScorer { _ -> 1f },
        )
        val extractor = WakeAcousticFeatureExtractor()
        val loud = tonePcm(600.0, 0.4f, WAKE_WINDOW_SAMPLES)
        scorer.evaluate(extractor.extract(loud), 0L)
        scorer.evaluate(extractor.extract(loud), 10L)
        assertEquals(2, scorer.consecutiveFramesAboveThreshold)
        val skip = scorer.skipFrame(0.0005f, 20L, assistantSpeaking = false, gateClosed = true)
        assertEquals(WakeRejection.GATE_CLOSED, skip.rejection)
        assertEquals(0, scorer.consecutiveFramesAboveThreshold)
        assertFalse(skip.triggered)
        assertEquals(-60f, scorer.noiseFloorDb, 0.5f) // 0.0005 -> -66 dB, falls slightly
        assertTrue(scorer.noiseFloorDb < -60f)
    }

    @Test
    fun scorerSkipFrameDuringTtsReportsTtsActiveAndKeepsNoiseFloor() {
        val scorer = WakeWordScorer(WakeScorerConfig(initialNoiseFloorDb = -55f))
        val skip = scorer.skipFrame(0.5f, 123L, assistantSpeaking = true)
        assertEquals(WakeRejection.TTS_ACTIVE, skip.rejection)
        assertEquals(0, skip.consecutiveAboveThreshold)
        assertEquals(-55f, scorer.noiseFloorDb, 0f)
    }

    @Test
    fun scorerResetClearsRuntimeStateButKeepsTemplates() {
        val phrase = "Aura"
        val pcm = WakePhraseSynthesizer.synthesize(phrase)
        val scorer = WakeWordScorer(WakeScorerConfig(initialNoiseFloorDb = -60f))
        scorer.enrollPhrase(phrase, BuiltInWakePhrases.templateFor(phrase))
        assertTrue(feedScorer(scorer, pcm).any { it.triggered })
        assertEquals(1, scorer.triggerCount)
        scorer.reset()
        assertEquals(1, scorer.templateCount)
        assertEquals(0, scorer.triggerCount)
        assertEquals(0, scorer.consecutiveFramesAboveThreshold)
        assertEquals(-60f, scorer.noiseFloorDb, 0f)
        assertFalse(scorer.isInCooldown(1_000L))
        assertTrue(scorer.hasPhrase("Aura"))
    }

    @Test
    fun scorerEnrollAndRemoveCustomPhrase() {
        val scorer = WakeWordScorer()
        val pcm = WakePhraseSynthesizer.synthesize("Hey Jarvis")
        assertTrue(scorer.enrollFromPcm("Hey Jarvis", pcm))
        assertTrue(scorer.hasPhrase("  hey jarvis "))
        assertTrue(scorer.phrases.contains("Hey Jarvis"))
        assertFalse(scorer.enrollFromPcm("", pcm))
        assertFalse(scorer.enrollFromPcm("Short", ShortArray(100)))
        assertFalse(scorer.enrollFromPcm("Bad Rate", pcm, 8_000))
        assertTrue(scorer.removePhrase("Hey Jarvis"))
        assertFalse(scorer.hasPhrase("Hey Jarvis"))
        assertFalse(scorer.removePhrase("Hey Jarvis"))
    }

    @Test
    fun scorerLongerTemplateWinsTieWhenBothMatch() {
        // High sustain requirement prevents triggering so we can inspect
        // phrase tie-breaking when a short and a longer template both match.
        val scorer = WakeWordScorer(
            WakeScorerConfig(consecutiveFrames = 100),
        )
        val extractor = WakeAcousticFeatureExtractor()
        val tone = tonePcm(650.0, 0.35f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 7)
        val melFrames = List(8) { i -> extractor.extract(tone, i * WAKE_HOP_SAMPLES).copyLogMel() }
        scorer.enrollPhrase("Short", WakeTemplate.fromLogMelFrames("Short", melFrames.take(4)))
        scorer.enrollPhrase("Long", WakeTemplate.fromLogMelFrames("Long", melFrames))
        var last: WakeScore? = null
        for (i in 0 until 8) {
            last = scorer.evaluate(extractor.extract(tone, i * WAKE_HOP_SAMPLES), i * 10L)
        }
        assertNotNull(last)
        assertTrue(last!!.dtwScore > 0.85f)
        assertEquals("Long", last!!.bestPhrase)
        assertFalse(last!!.triggered)
    }

    // -----------------------------------------------------------------------
    // Spotter: lifecycle, tiers, detection, pre-wake, guards, telemetry
    // -----------------------------------------------------------------------

    @Test
    fun spotterStateStartsIdleThenListeningAndStopsToIdle() {
        val spotter = spotterWith()
        assertEquals(WakeWordStatus.IDLE, spotter.state.value.status)
        assertEquals(3, spotter.state.value.phrases.size)
        assertTrue(spotter.state.value.phrases.containsAll(listOf("Hey Aura", "Okay Aura", "Aura")))
        spotter.start()
        assertEquals(WakeWordStatus.LISTENING, spotter.state.value.status)
        assertTrue(spotter.isRunning)
        spotter.stop()
        assertEquals(WakeWordStatus.IDLE, spotter.state.value.status)
        assertFalse(spotter.isRunning)
        spotter.close()
        assertEquals(WakeWordStatus.IDLE, spotter.state.value.status)
    }

    @Test
    fun spotterIgnoresAudioBeforeStartAndValidatesSlices() {
        val spotter = spotterWith()
        val pcm = withTail(WakePhraseSynthesizer.synthesize("Aura"))
        assertNull(spotter.process(pcm))
        assertEquals(0, spotter.preWakeBufferSizeSamples())
        spotter.start()
        assertThrows(IllegalArgumentException::class.java) { spotter.process(pcm, offset = -1) }
        assertThrows(IllegalArgumentException::class.java) { spotter.process(pcm, length = pcm.size + 1) }
        assertThrows(IllegalArgumentException::class.java) {
            spotter.process(ShortArray(10), offset = 5, length = 10)
        }
    }

    @Test
    fun spotterDetectsBuiltInHeyAuraInAlwaysOnTier() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val phrasePcm = withTail(WakePhraseSynthesizer.synthesize("Hey Aura"), 4)
        val event = spotter.process(phrasePcm)
        assertNotNull(event)
        assertTrue(event!!.phrase in setOf("Hey Aura", "Aura"))
        assertFalse(event.manualPush)
        assertTrue(event.fusedScore > 0.8f)
        assertTrue(event.dtwScore > 0.8f)
        assertTrue(event.snrDb > 8f)
        assertEquals(3, event.consecutiveFrames)
        assertEquals(WakeWordPowerTier.ALWAYS_ON_NPU, event.powerTier)
        assertEquals(16_000, event.preWakeSampleRate)
        assertTrue(event.preWakePcm.isNotEmpty())
        assertEquals(1, spotter.telemetry.value.triggerCount)
        assertEquals(event.phrase, spotter.telemetry.value.lastTriggerPhrase)
        assertEquals(WakeWordStatus.COOLDOWN, spotter.state.value.status)
        assertEquals(event.phrase, spotter.state.value.lastDetectionPhrase)
    }

    @Test
    fun spotterDetectsBuiltInPhraseInLowPowerVadGatedTierWithTailSilence() {
        val spotter = spotterWith(tier = WakeWordPowerTier.LOW_POWER_VAD_GATED)
        spotter.start()
        val event = spotter.process(withTail(WakePhraseSynthesizer.synthesize("Okay Aura"), 4))
        assertNotNull(event)
        assertTrue(event!!.phrase in setOf("Okay Aura", "Hey Aura", "Aura"))
        assertTrue(spotter.telemetry.value.activeFrames > 0)
        assertEquals(1, spotter.telemetry.value.triggerCount)
    }

    @Test
    fun spotterSharedFlowPublishesDetectionEvent() = runBlocking {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val nextEvent = async(start = CoroutineStart.UNDISPATCHED) { spotter.events.first() }
        val emitted = spotter.process(withTail(WakePhraseSynthesizer.synthesize("Aura"), 4))
        assertNotNull(emitted)
        val collected = withTimeout(1_000L) { nextEvent.await() }
        assertEquals(emitted!!.phrase, collected.phrase)
        assertEquals(emitted.timestampMs, collected.timestampMs)
        assertArrayEquals(emitted.preWakePcm, collected.preWakePcm)
        assertEquals(emitted, spotter.events.replayCache.last())
    }

    @Test
    fun spotterLowPowerTierGatesQuietFrames() {
        val spotter = spotterWith(tier = WakeWordPowerTier.LOW_POWER_VAD_GATED)
        spotter.start()
        spotter.process(ShortArray(WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 20))
        val telemetry = spotter.telemetry.value
        assertTrue(telemetry.totalFrames >= 20)
        assertEquals(telemetry.totalFrames, telemetry.vadGatedFrames)
        assertEquals(0L, telemetry.activeFrames)
        assertEquals(WakeRejection.GATE_CLOSED, telemetry.lastRejection)
        assertNull(spotter.events.replayCache.firstOrNull())
    }

    @Test
    fun spotterAlwaysOnTierProcessesEveryFrame() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        spotter.process(ShortArray(WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 10))
        val telemetry = spotter.telemetry.value
        assertEquals(11L, telemetry.totalFrames)
        assertEquals(11L, telemetry.activeFrames)
        assertEquals(0L, telemetry.vadGatedFrames)
    }

    @Test
    fun spotterPushOnlyTierNeverAutoDetectsButBuffersAndSupportsPushToTalk() {
        val spotter = spotterWith(tier = WakeWordPowerTier.PUSH_ONLY)
        spotter.start()
        assertEquals(WakeWordStatus.PUSH_ONLY, spotter.state.value.status)
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Hey Aura"), 4)
        assertNull(spotter.process(phrase))
        assertEquals(0, spotter.telemetry.value.triggerCount)
        assertEquals(phrase.size.coerceAtMost(spotter.preWakeBufferSizeSamples()), spotter.preWakeBufferSizeSamples())
        val pushEvent = spotter.pushToTalk()
        assertNotNull(pushEvent)
        assertTrue(pushEvent!!.manualPush)
        assertEquals("push_to_talk", pushEvent.phrase)
        assertEquals(1f, pushEvent.fusedScore, 0f)
        assertTrue(pushEvent.preWakePcm.isNotEmpty())
        assertEquals(1, spotter.telemetry.value.triggerCount)
        assertEquals(WakeWordStatus.PUSH_ONLY, spotter.state.value.status)
    }

    @Test
    fun spotterPreWakeBufferRetainsLast12SecondsOfAudioInEvent() {
        val spotter = spotterWith(
            tier = WakeWordPowerTier.ALWAYS_ON_NPU,
            configure = { copy(preWakeBufferMs = 1_200) },
        )
        spotter.start()
        val prefix = tonePcm(220.0, 0.03f, 16_000 * 2) // 2 seconds of ambient hum
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Aura"), 4)
        val combined = concat(prefix, phrase)
        val event = spotter.process(combined)
        assertNotNull(event)
        assertEquals(19_200, event!!.preWakePcm.size)
        assertEquals(1_200, event.preWakeDurationMs)
        assertTrue(event.preWakePcm.any { it.toInt() != 0 })
        // Spotter keeps buffering after detection, still capped at 1.2 s.
        val after = spotter.snapshotPreWakeAudio()
        assertEquals(19_200, after.size)
    }

    @Test
    fun spotterPreWakeSnapshotBeforeTriggerMatchesTrailingSamples() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val input = ShortArray(24_000) { (it % 12_000).toShort() }
        spotter.process(input)
        val snapshot = spotter.snapshotPreWakeAudio()
        assertEquals(19_200, snapshot.size)
        val expected = input.copyOfRange(input.size - 19_200, input.size)
        assertArrayEquals(expected, snapshot)
        spotter.clearPreWakeBuffer()
        assertEquals(0, spotter.preWakeBufferSizeSamples())
    }

    @Test
    fun spotterCooldownBlocksRetriggerThenAllowsAfter1500ms() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Aura"), 4)
        val first = spotter.process(phrase, timestampMs = 10_000L)
        assertNotNull(first)
        val triggerTs = first!!.timestampMs
        assertEquals(WakeWordStatus.COOLDOWN, spotter.state.value.status)

        val during = spotter.process(phrase, timestampMs = triggerTs + 100L)
        assertNull(during)
        assertTrue(spotter.telemetry.value.rejectedCooldownFrames > 0)
        assertEquals(1, spotter.telemetry.value.triggerCount)

        val late = spotter.process(phrase, timestampMs = triggerTs + 1_600L)
        assertNotNull(late)
        assertEquals(2, spotter.telemetry.value.triggerCount)
        assertTrue(late!!.timestampMs > triggerTs + 1_500L)
    }

    @Test
    fun spotterStateLeavesCooldownAfterEnoughAudioTime() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Aura"), 4)
        val event = spotter.process(phrase, timestampMs = 1_000L)
        assertNotNull(event)
        assertEquals(WakeWordStatus.COOLDOWN, spotter.state.value.status)
        // A small quiet chunk timestamped past cooldown should flip state back to LISTENING.
        spotter.process(ShortArray(WAKE_WINDOW_SAMPLES), timestampMs = event!!.timestampMs + 2_000L)
        assertEquals(WakeWordStatus.LISTENING, spotter.state.value.status)
    }

    @Test
    fun spotterSuppressesDetectionWhileAssistantSpeakingViaProvider() {
        var speaking = true
        val spotter = spotterWith(
            tier = WakeWordPowerTier.ALWAYS_ON_NPU,
            provider = { speaking },
        )
        spotter.start()
        assertEquals(WakeWordStatus.SUPPRESSED_TTS, spotter.state.value.status)
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Hey Aura"), 4)
        assertNull(spotter.process(phrase))
        assertTrue(spotter.telemetry.value.rejectedTtsFrames > 0)
        assertEquals(0, spotter.telemetry.value.triggerCount)
        assertEquals(WakeWordStatus.SUPPRESSED_TTS, spotter.state.value.status)

        speaking = false
        val event = spotter.process(phrase, timestampMs = 5_000L)
        assertNotNull(event)
        assertTrue(event!!.phrase in setOf("Hey Aura", "Aura"))
    }

    @Test
    fun spotterSuppressesWhenAssistantSpeakingOverrideSet() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        spotter.setAssistantSpeaking(true)
        assertEquals(WakeWordStatus.SUPPRESSED_TTS, spotter.state.value.status)
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Aura"), 4)
        assertNull(spotter.process(phrase))
        assertNull(spotter.pushToTalk())
        assertTrue(spotter.telemetry.value.rejectedTtsFrames > 0)
        assertEquals(0, spotter.telemetry.value.triggerCount)
        spotter.setAssistantSpeaking(false)
        assertEquals(WakeWordStatus.LISTENING, spotter.state.value.status)
    }

    @Test
    fun spotterPushToTalkRespectsAssistantSpeakingAndCooldownState() {
        val spotter = spotterWith(tier = WakeWordPowerTier.PUSH_ONLY)
        spotter.start()
        val first = spotter.pushToTalk(timestampMs = 5_000L)
        assertNotNull(first)
        assertEquals(1, spotter.telemetry.value.triggerCount)
        // Push-to-talk arms the same refractory cooldown for automatic scoring.
        val second = spotter.pushToTalk(timestampMs = 6_000L)
        assertNotNull(second)
        assertEquals(2, spotter.telemetry.value.triggerCount)
        spotter.setAssistantSpeaking(true)
        assertNull(spotter.pushToTalk(timestampMs = 9_000L))
        assertEquals(2, spotter.telemetry.value.triggerCount)
        assertEquals(1, spotter.telemetry.value.rejectedTtsFrames.toInt())
    }

    @Test
    fun spotterRegistersCustomWakePhraseAndDetectsIt() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val customPcm = WakePhraseSynthesizer.synthesize("Hey Jarvis")
        assertTrue(spotter.registerCustomWakePhrase("Hey Jarvis", customPcm))
        assertTrue(spotter.state.value.customPhrases.contains("Hey Jarvis"))
        assertTrue(spotter.enrolledPhrases.contains("Hey Jarvis"))
        assertEquals(1, spotter.state.value.customPhrases.size)
        val event = spotter.process(withTail(customPcm, 4))
        assertNotNull(event)
        assertEquals("Hey Jarvis", event!!.phrase)
    }

    @Test
    fun spotterRejectsInvalidCustomWakePhraseRegistrations() {
        val spotter = spotterWith()
        spotter.start()
        val pcm = WakePhraseSynthesizer.synthesize("Hey Jarvis")
        assertFalse(spotter.registerCustomWakePhrase("", pcm))
        assertFalse(spotter.registerCustomWakePhrase("  ", pcm))
        assertFalse(spotter.registerCustomWakePhrase("A", pcm))
        assertFalse(spotter.registerCustomWakePhrase("1234", pcm))
        assertFalse(spotter.registerCustomWakePhrase("Hey Jarvis", ShortArray(200)))
        assertFalse(spotter.registerCustomWakePhrase("Hey Jarvis", pcm, 8_000))
        assertTrue(spotter.state.value.customPhrases.isEmpty())
    }

    @Test
    fun spotterRemovesCustomPhraseButProtectsBuiltIns() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val customPcm = WakePhraseSynthesizer.synthesize("Computer")
        assertTrue(spotter.registerCustomWakePhrase("Computer", customPcm))
        assertTrue(spotter.removeCustomWakePhrase("Computer"))
        assertFalse(spotter.enrolledPhrases.contains("Computer"))
        assertFalse(spotter.removeCustomWakePhrase("Computer"))
        assertFalse(spotter.removeCustomWakePhrase("Hey Aura"))
        assertTrue(spotter.enrolledPhrases.contains("Hey Aura"))
    }

    @Test
    fun spotterCanReEnrollBuiltInPhraseWithoutMarkingItCustom() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val pcm = WakePhraseSynthesizer.synthesize("Hey Aura")
        assertTrue(spotter.registerCustomWakePhrase("hey aura", pcm))
        assertTrue(spotter.state.value.customPhrases.isEmpty())
        assertTrue(spotter.enrolledPhrases.any { it.equals("Hey Aura", ignoreCase = true) })
    }

    @Test
    fun spotterSensitivityUpdatesStateAndThreshold() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val initialThreshold = spotter.currentThreshold
        spotter.setSensitivity(1f)
        assertEquals(1f, spotter.state.value.sensitivity, 0f)
        assertEquals(spotter.state.value.threshold, spotter.currentThreshold, 0f)
        assertTrue(spotter.currentThreshold < initialThreshold)
        spotter.setSensitivity(-5f)
        assertEquals(0f, spotter.state.value.sensitivity, 0f)
        spotter.setSensitivity(5f)
        assertEquals(1f, spotter.state.value.sensitivity, 0f)
    }

    @Test
    fun spotterPowerTierSwitchUpdatesStateAndResetsFraming() {
        val spotter = spotterWith(tier = WakeWordPowerTier.LOW_POWER_VAD_GATED)
        spotter.start()
        // Feed a partial frame so framing is mid-window before switching.
        spotter.process(ShortArray(200))
        spotter.setPowerTier(WakeWordPowerTier.ALWAYS_ON_NPU)
        assertEquals(WakeWordPowerTier.ALWAYS_ON_NPU, spotter.state.value.powerTier)
        assertEquals(WakeWordStatus.LISTENING, spotter.state.value.status)
        val event = spotter.process(withTail(WakePhraseSynthesizer.synthesize("Okay Aura"), 4))
        assertNotNull(event)
        spotter.setPowerTier(WakeWordPowerTier.PUSH_ONLY)
        assertEquals(WakeWordStatus.PUSH_ONLY, spotter.state.value.status)
        spotter.setPowerTier(WakeWordPowerTier.LOW_POWER_VAD_GATED)
        assertEquals(WakeWordStatus.COOLDOWN, spotter.state.value.status)
    }

    @Test
    fun spotterTracksFalseAlarmTelemetry() {
        val spotter = spotterWith()
        spotter.start()
        assertEquals(0, spotter.telemetry.value.falseAlarmCount)
        spotter.reportFalseAlarm(timestampMs = 4_321L)
        val telemetry = spotter.telemetry.value
        assertEquals(1, telemetry.falseAlarmCount)
        assertEquals(4_321L, telemetry.lastFalseAlarmTimestampMs)
        spotter.reportFalseAlarm(timestampMs = 5_000L)
        assertEquals(2, spotter.telemetry.value.falseAlarmCount)
    }

    @Test
    fun spotterUpdatesTelemetryOnRunsAndSmoothingRejections() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        // First frame of a matching phrase: above threshold if matched, or at least processed.
        val pcm = WakePhraseSynthesizer.synthesize("Aura")
        val firstFramePcm = pcm.copyOfRange(0, WAKE_WINDOW_SAMPLES)
        spotter.process(firstFramePcm)
        val telemetry = spotter.telemetry.value
        assertTrue(telemetry.totalFrames >= 1)
        assertTrue(telemetry.activeFrames >= 1)
        assertTrue(telemetry.lastThreshold > 0f)
        assertTrue(telemetry.lastFusedScore >= 0f && telemetry.lastFusedScore <= 1f)
    }

    @Test
    fun spotterTelemetryTracksLowSnrRejections() {
        val spotter = WakeWordSpotter(
            config = WakeWordSpotterConfig(
                powerTier = WakeWordPowerTier.ALWAYS_ON_NPU,
                snrMarginDb = 8f,
                dtwWeight = 0f,
                neuralWeight = 1f,
            ),
            neuralScorer = WakeNeuralScorer { _ -> 1f },
        )
        spotter.start()
        // Quiet tone is far below any reasonable voice level; noise floor rises toward it.
        val quiet = tonePcm(500.0, 0.002f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 6)
        val event = spotter.process(quiet)
        assertNull(event)
        val telemetry = spotter.telemetry.value
        assertEquals(0, telemetry.triggerCount)
        assertTrue(
            "expected low-SNR rejections, telemetry=$telemetry",
            telemetry.rejectedLowSnrFrames > 0L,
        )
    }

    @Test
    fun spotterStartResetsFramingAndRegisteredPhrasesPersist() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start()
        val customPcm = WakePhraseSynthesizer.synthesize("Hey Jarvis")
        assertTrue(spotter.registerCustomWakePhrase("Hey Jarvis", customPcm))
        spotter.process(ShortArray(300))
        spotter.stop()
        spotter.start()
        assertEquals(0, spotter.preWakeBufferSizeSamples())
        assertEquals(WakeWordStatus.LISTENING, spotter.state.value.status)
        assertTrue(spotter.enrolledPhrases.contains("Hey Jarvis"))
        val event = spotter.process(withTail(customPcm, 4))
        assertNotNull(event)
        assertEquals("Hey Jarvis", event!!.phrase)
    }

    @Test
    fun spotterStartWithTimestampAlignsClockAndStopIgnoresFurtherAudio() {
        val spotter = spotterWith(tier = WakeWordPowerTier.ALWAYS_ON_NPU)
        spotter.start(timestampMs = 50_000L)
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Aura"), 4)
        val event = spotter.process(phrase)
        assertNotNull(event)
        assertTrue(event!!.timestampMs >= 50_000L)
        spotter.stop()
        assertNull(spotter.process(withTail(WakePhraseSynthesizer.synthesize("Aura"), 4), timestampMs = 100_000L))
    }

    @Test
    fun spotterProcessHandlesMultipleChunksWithoutDroppingFrames() {
        val spotter = spotterWith(
            tier = WakeWordPowerTier.ALWAYS_ON_NPU,
            configure = { copy(consecutiveFrames = 3) },
        )
        spotter.start()
        val phrase = withTail(WakePhraseSynthesizer.synthesize("Aura"), 4)
        var event: WakeDetectionEvent? = null
        var cursor = 0
        while (cursor < phrase.size && event == null) {
            val chunkSize = minOf(137, phrase.size - cursor)
            val chunk = phrase.copyOfRange(cursor, cursor + chunkSize)
            event = spotter.process(chunk)
            cursor += chunkSize
        }
        assertNotNull(event)
        assertEquals("Aura", event!!.phrase)
    }

    @Test
    fun spotterConfigValidationRejectsBadValues() {
        assertThrows(IllegalArgumentException::class.java) { WakeWordSpotterConfig(sampleRate = 8_000) }
        assertThrows(IllegalArgumentException::class.java) { WakeWordSpotterConfig(sensitivity = 1.5f) }
        assertThrows(IllegalArgumentException::class.java) { WakeWordSpotterConfig(preWakeBufferMs = 10) }
        assertThrows(IllegalArgumentException::class.java) { WakeWordSpotterConfig(consecutiveFrames = 0) }
        assertThrows(IllegalArgumentException::class.java) { WakeWordSpotterConfig(cooldownMs = -1) }
        assertThrows(IllegalArgumentException::class.java) { WakeWordSpotterConfig(snrMarginDb = -1f) }
        assertThrows(IllegalArgumentException::class.java) { WakeWordSpotterConfig(dtwWeight = 0f, neuralWeight = 0f) }
        assertThrows(IllegalArgumentException::class.java) { WakeScorerConfig(sensitivity = 2f) }
        assertThrows(IllegalArgumentException::class.java) { WakeScorerConfig(consecutiveFrames = 0) }
        assertThrows(IllegalArgumentException::class.java) { WakeScorerConfig(minThreshold = 0.9f, maxThreshold = 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { WakeScorerConfig(initialNoiseFloorDb = 0f) }
    }

    @Test
    fun spotterCanBeConstructedWithoutBuiltInPhrasesForNeuralOnlyUse() {
        val spotter = WakeWordSpotter(
            config = WakeWordSpotterConfig(
                powerTier = WakeWordPowerTier.ALWAYS_ON_NPU,
                registerBuiltInPhrases = false,
            ),
            neuralScorer = WakeNeuralScorer { _ -> 0.95f },
        )
        spotter.start()
        assertTrue(spotter.enrolledPhrases.isEmpty())
        val event = spotter.process(tonePcm(800.0, 0.3f, WAKE_WINDOW_SAMPLES + WAKE_HOP_SAMPLES * 4))
        assertNotNull(event)
        assertEquals("neural", event!!.phrase)
    }

    @Test
    fun spotterProviderExceptionIsTreatedAsNotSpeaking() {
        val spotter = WakeWordSpotter(
            config = WakeWordSpotterConfig(powerTier = WakeWordPowerTier.ALWAYS_ON_NPU),
            assistantSpeakingProvider = { error("provider unavailable") },
        )
        spotter.start()
        assertNotNull(spotter.process(withTail(WakePhraseSynthesizer.synthesize("Aura"), 4)))
    }
}
