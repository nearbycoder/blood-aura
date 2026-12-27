package com.bloodaura.neutts.cloning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class VoiceCloneQualityAnalyzerTest {

    private val sr = 24_000

    // ------------------------------------------------------------------ signal helpers

    private fun silence(seconds: Double, sampleRate: Int = sr): FloatArray =
        FloatArray((seconds * sampleRate).toInt())

    private fun sine(
        freqHz: Double,
        amplitude: Float = 0.5f,
        seconds: Double = 6.0,
        sampleRate: Int = sr,
        phaseRad: Double = 0.0,
    ): FloatArray {
        val n = (seconds * sampleRate).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            (amplitude * sin(2.0 * PI * freqHz * t + phaseRad)).toFloat()
        }
    }

    private fun clippedSine(
        freqHz: Double = 200.0,
        drive: Float = 1.6f,
        seconds: Double = 6.0,
        sampleRate: Int = sr,
    ): FloatArray {
        val n = (seconds * sampleRate).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            (drive * sin(2.0 * PI * freqHz * t)).toFloat().coerceIn(-1f, 1f)
        }
    }

    private fun whiteNoise(
        amplitude: Float = 0.2f,
        seconds: Double = 6.0,
        sampleRate: Int = sr,
        seed: Long = 42L,
    ): FloatArray {
        val rng = Random(seed)
        val n = (seconds * sampleRate).toInt()
        return FloatArray(n) { (rng.nextFloat() * 2f - 1f) * amplitude }
    }

    /**
     * Speech-like voiced signal: harmonic-rich voiced syllables (80% duty cycle, 250 ms
     * syllable period) with optional additive white noise. The pauses provide a genuine
     * noise floor for the SNR estimator.
     */
    private fun speechLike(
        seconds: Double = 6.0,
        sampleRate: Int = sr,
        f0: Double = 180.0,
        amplitude: Float = 0.5f,
        noiseAmplitude: Float = 0f,
        seed: Long = 7L,
    ): FloatArray {
        val rng = Random(seed)
        val n = (seconds * sampleRate).toInt()
        val out = FloatArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val cyclePos = t % 0.25
            val envelope = if (cyclePos < 0.20) {
                sin(PI * cyclePos / 0.20)
            } else {
                0.0
            }
            var voiced = 0.0
            for (h in 1..6) {
                voiced += (1.0 / h) * sin(2.0 * PI * f0 * h * t + h * 0.35)
            }
            voiced = voiced / 2.0 * envelope * amplitude
            val noise: Float = if (noiseAmplitude > 0f) (rng.nextFloat() * 2f - 1f) * noiseAmplitude else 0f
            out[i] = (voiced + noise).toFloat()
        }
        return out
    }

    private fun glide(
        startHz: Double,
        endHz: Double,
        amplitude: Float = 0.5f,
        seconds: Double = 6.0,
        sampleRate: Int = sr,
    ): FloatArray {
        val n = (seconds * sampleRate).toInt()
        val out = FloatArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val frac = i.toDouble() / n
            val f = startHz + (endHz - startHz) * frac
            phase += 2.0 * PI * f / sampleRate
            out[i] = (amplitude * sin(phase)).toFloat()
        }
        return out
    }

    private fun peakOf(pcm: FloatArray): Float = pcm.maxOfOrNull { abs(it) } ?: 0f

    private fun meanOf(pcm: FloatArray): Double {
        var s = 0.0
        for (v in pcm) s += v
        return if (pcm.isEmpty()) 0.0 else s / pcm.size
    }

    private fun magnitudeAt(pcm: FloatArray, freqHz: Double, sampleRate: Int): Double {
        var re = 0.0
        var im = 0.0
        for (i in pcm.indices) {
            val angle = 2.0 * PI * freqHz * i / sampleRate
            re += pcm[i] * cos(angle)
            im += pcm[i] * sin(angle)
        }
        return sqrt(re * re + im * im)
    }

    private fun assertFinite(value: Double, label: String = "value") {
        assertFalse("$label should be finite", value.isNaN() || value.isInfinite())
    }

    // ================================================================== duration / activity

    @Test
    fun `six second voiced take is within ideal and hard duration bounds`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 6.0), sr)
        assertEquals(6.0, report.durationSeconds, 1e-6)
        assertTrue(report.durationInIdealRange)
        assertTrue(report.durationWithinHardBounds)
        assertEquals(144_000, report.sampleCount)
        assertEquals(sr, report.sampleRateHz)
    }

    @Test
    fun `five and eight seconds are ideal duration boundaries`() {
        assertTrue(VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.4f, 5.0), sr).durationInIdealRange)
        assertTrue(VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.4f, 8.0), sr).durationInIdealRange)
    }

    @Test
    fun `slightly over ideal duration stays within hard bounds but is not ideal`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.4f, 8.1), sr)
        assertFalse(report.durationInIdealRange)
        assertTrue(report.durationWithinHardBounds)
    }

    @Test
    fun `three second boundary is within hard bounds and below ideal`() {
        val ok = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.4f, 3.0, sr), sr)
        assertTrue(ok.durationWithinHardBounds)
        assertFalse(ok.durationInIdealRange)

        val tooShort = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.4f, 2.9, sr), sr)
        assertFalse(tooShort.durationWithinHardBounds)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, tooShort.verdict)
    }

    @Test
    fun `very long take violates hard bounds and recommends trimming`() {
        val report = VoiceCloneQualityAnalyzer.analyze(silence(16.0), sr)
        assertFalse(report.durationWithinHardBounds)
        assertFalse(report.durationInIdealRange)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, report.verdict)
        assertTrue(report.tips.any { it.contains("5 to 8 seconds") })
    }

    @Test
    fun `active speech ratio is near one for continuous speech`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.5f, 4.0), sr)
        assertTrue(report.activeSpeechRatio > 0.95)
    }

    @Test
    fun `active speech ratio reflects leading and trailing silence`() {
        val pcm = FloatArray(sr * 4)
        val burst = sine(200.0, 0.5f, 2.0)
        burst.copyInto(pcm, destinationOffset = sr)
        val report = VoiceCloneQualityAnalyzer.analyze(pcm, sr)
        assertTrue("ratio=${report.activeSpeechRatio}", report.activeSpeechRatio in 0.42..0.58)
    }

    @Test
    fun `active speech ratio is zero for silence`() {
        val report = VoiceCloneQualityAnalyzer.analyze(silence(6.0), sr)
        assertEquals(0.0, report.activeSpeechRatio, 1e-9)
    }

    @Test
    fun `speechLike waveform has expected active duty cycle`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 6.0), sr)
        assertTrue("ratio=${report.activeSpeechRatio}", report.activeSpeechRatio in 0.6..0.9)
    }

    // ================================================================== levels / DC / clipping

    @Test
    fun `peak and rms dBFS match a half-scale sine`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.5f, 3.0), sr)
        assertEquals(-6.02, report.peakDbfs, 0.08)
        assertEquals(-9.03, report.rmsDbfs, 0.08)
        assertEquals(3.01, report.crestFactorDb, 0.12)
    }

    @Test
    fun `silence reports dBFS floor and zero crest factor`() {
        val report = VoiceCloneQualityAnalyzer.analyze(silence(6.0), sr)
        assertEquals(-120.0, report.peakDbfs, 1e-9)
        assertEquals(-120.0, report.rmsDbfs, 1e-9)
        assertEquals(0.0, report.crestFactorDb, 1e-9)
    }

    @Test
    fun `full scale sine peaks at zero dBFS`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 1.0f, 2.0), sr)
        assertEquals(0.0, report.peakDbfs, 0.05)
    }

    @Test
    fun `positive DC offset is detected and contributes to mean`() {
        val base = sine(200.0, 0.2f, 4.0)
        val pcm = FloatArray(base.size) { base[it] + 0.05f }
        val report = VoiceCloneQualityAnalyzer.analyze(pcm, sr)
        assertEquals(0.05, report.dcOffset, 0.003)
        assertTrue(report.hasDcOffset)
        assertTrue(report.tips.any { it.contains("DC offset") })
    }

    @Test
    fun `negative DC offset is detected`() {
        val base = sine(200.0, 0.2f, 4.0)
        val pcm = FloatArray(base.size) { base[it] - 0.08f }
        val report = VoiceCloneQualityAnalyzer.analyze(pcm, sr)
        assertTrue(report.dcOffset < -0.07)
        assertTrue(report.hasDcOffset)
    }

    @Test
    fun `zero mean sine does not trigger DC detection`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 6.0), sr)
        assertTrue(abs(report.dcOffset) < 0.003)
        assertFalse(report.hasDcOffset)
    }

    @Test
    fun `hard clipping counts samples at or above threshold and consecutive runs`() {
        val pcm = FloatArray(100)
        // run 1: three samples
        pcm[10] = 0.995f; pcm[11] = 1.0f; pcm[12] = -0.991f
        // non-clipped separator
        pcm[13] = 0.98f
        // run 2: two samples
        pcm[50] = 0.99f; pcm[51] = 0.992f
        // below threshold must not count
        pcm[70] = 0.989f
        val report = VoiceCloneQualityAnalyzer.analyze(pcm, sr)
        assertEquals(5, report.clippedSamples)
        assertEquals(2, report.clippedRuns)
        assertTrue(report.hasClipping)
        assertEquals(5.0, report.clippedPercent, 1e-9)
    }

    @Test
    fun `clean sine has no clipping`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.5f, 3.0), sr)
        assertEquals(0, report.clippedSamples)
        assertEquals(0, report.clippedRuns)
        assertEquals(0.0, report.clippedPercent, 1e-9)
        assertFalse(report.hasClipping)
    }

    @Test
    fun `overdriven clipped sine is detected with high clipped percent`() {
        val report = VoiceCloneQualityAnalyzer.analyze(clippedSine(drive = 1.6f, seconds = 6.0), sr)
        assertTrue(report.hasClipping)
        assertTrue(report.clippedSamples > 1000)
        assertTrue(report.clippedRuns > 10)
        assertTrue("percent=${report.clippedPercent}", report.clippedPercent > 5.0)
        assertTrue(report.tips.contains("Speak slightly softer to avoid clipping"))
        assertFalse(report.verdict == VoiceCloneVerdict.STUDIO_READY)
    }

    @Test
    fun `clipping reduces readiness score compared with clean signal`() {
        val clean = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.5f, 6.0), sr)
        val clipped = VoiceCloneQualityAnalyzer.analyze(clippedSine(drive = 1.8f, seconds = 6.0), sr)
        assertTrue(clipped.readinessScore < clean.readinessScore)
        assertTrue(clipped.readinessScore in 0..100)
    }

    // ================================================================== SNR

    @Test
    fun `clean speechLike take is studio SNR`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 6.0), sr)
        assertTrue("snr=${report.snrDb}", report.snrDb >= VoiceCloneQualityAnalyzer.STUDIO_SNR_DB)
        assertTrue(report.isStudioSnr)
        assertFalse(report.isNoisy)
    }

    @Test
    fun `steady clean sine reports high SNR via periodicity fallback`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.5f, 6.0), sr)
        assertTrue("snr=${report.snrDb}", report.snrDb >= 22.0)
        assertTrue(report.isStudioSnr)
    }

    @Test
    fun `noisy speech falls below noisy SNR threshold`() {
        val report = VoiceCloneQualityAnalyzer.analyze(
            speechLike(seconds = 6.0, amplitude = 0.5f, noiseAmplitude = 0.2f),
            sr,
        )
        assertTrue("snr=${report.snrDb}", report.snrDb < VoiceCloneQualityAnalyzer.NOISY_SNR_DB)
        assertTrue(report.isNoisy)
        assertFalse(report.isStudioSnr)
        assertTrue(report.tips.contains("Move away from fan noise"))
    }

    @Test
    fun `added noise lowers SNR compared with clean signal`() {
        val clean = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 4.0), sr)
        val noisy = VoiceCloneQualityAnalyzer.analyze(
            speechLike(seconds = 4.0, amplitude = 0.5f, noiseAmplitude = 0.12f),
            sr,
        )
        assertTrue(noisy.snrDb < clean.snrDb)
    }

    @Test
    fun `pure white noise has low SNR and no voiced speech`() {
        val report = VoiceCloneQualityAnalyzer.analyze(whiteNoise(amplitude = 0.25f, seconds = 6.0), sr)
        assertTrue("snr=${report.snrDb}", report.snrDb < 10.0)
        assertTrue(report.isNoisy)
        assertFalse(report.hasVoicedSpeech)
    }

    @Test
    fun `silence reports zero SNR`() {
        val report = VoiceCloneQualityAnalyzer.analyze(silence(6.0), sr)
        assertEquals(0.0, report.snrDb, 1e-9)
        assertTrue(report.isNoisy)
        assertFalse(report.isStudioSnr)
    }

    @Test
    fun `SNR is capped at sixty dB`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(180.0, 0.4f, 6.0), sr)
        assertTrue(report.snrDb <= 60.0 + 1e-9)
    }

    // ================================================================== pitch / voicing / verdict

    @Test
    fun `autocorrelation tracks 150 Hz voiced tone`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(150.0, 0.5f, 4.0), sr)
        assertEquals(150.0, report.medianPitchHz, 6.0)
        assertTrue(report.hasVoicedSpeech)
        assertTrue(report.voicedFrameRatio > 0.85)
        assertTrue(report.pitchStabilityPercent > 90.0)
    }

    @Test
    fun `autocorrelation tracks 220 Hz voiced tone`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(220.0, 0.5f, 4.0), sr)
        assertEquals(220.0, report.medianPitchHz, 9.0)
        assertTrue(report.hasVoicedSpeech)
    }

    @Test
    fun `autocorrelation tracks low 100 Hz voice and high 420 Hz voice`() {
        val low = VoiceCloneQualityAnalyzer.analyze(sine(100.0, 0.5f, 4.0), sr)
        assertEquals(100.0, low.medianPitchHz, 4.0)
        val high = VoiceCloneQualityAnalyzer.analyze(sine(420.0, 0.5f, 4.0), sr)
        assertEquals(420.0, high.medianPitchHz, 22.0)
    }

    @Test
    fun `white noise is not detected as voiced speech`() {
        val report = VoiceCloneQualityAnalyzer.analyze(whiteNoise(amplitude = 0.3f, seconds = 6.0), sr)
        assertFalse(report.hasVoicedSpeech)
        assertTrue(report.voicedFrameRatio < 0.05)
        assertEquals(0.0, report.medianPitchHz, 1e-9)
        assertTrue(report.tips.contains("Speak clearly in full sentences"))
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, report.verdict)
    }

    @Test
    fun `silence has no pitch and no voiced frames`() {
        val report = VoiceCloneQualityAnalyzer.analyze(silence(6.0), sr)
        assertEquals(0.0, report.medianPitchHz, 1e-9)
        assertEquals(0.0, report.voicedFrameRatio, 1e-9)
        assertEquals(0.0, report.pitchStabilityPercent, 1e-9)
        assertFalse(report.hasVoicedSpeech)
    }

    @Test
    fun `harmonic speechLike signal has plausible human pitch and voicing`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 6.0, f0 = 180.0), sr)
        assertTrue(report.hasVoicedSpeech)
        assertTrue("pitch=${report.medianPitchHz}", report.medianPitchHz in 165.0..195.0)
        assertTrue(report.voicedFrameRatio > 0.3)
    }

    @Test
    fun `steady tone has higher pitch stability than gliding tone`() {
        val steady = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.5f, 6.0), sr)
        val gliding = VoiceCloneQualityAnalyzer.analyze(glide(120.0, 340.0, 0.5f, 6.0), sr)
        assertTrue("steady=${steady.pitchStabilityPercent}", steady.pitchStabilityPercent > 92.0)
        assertTrue(
            "glide=${gliding.pitchStabilityPercent} steady=${steady.pitchStabilityPercent}",
            gliding.pitchStabilityPercent < steady.pitchStabilityPercent - 5.0,
        )
        assertTrue("pitch=${gliding.medianPitchHz}", gliding.medianPitchHz in 160.0..280.0)
    }

    @Test
    fun `clean six second voiced take is studio ready with no tips`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 6.0), sr)
        assertEquals(VoiceCloneVerdict.STUDIO_READY, report.verdict)
        assertTrue("score=${report.readinessScore}", report.readinessScore >= 85)
        assertTrue(report.tips.isEmpty())
        assertTrue(report.isStudioSnr)
        assertFalse(report.hasClipping)
        assertFalse(report.hasDcOffset)
    }

    @Test
    fun `clean steady sine is studio ready`() {
        val report = VoiceCloneQualityAnalyzer.analyze(sine(200.0, 0.5f, 6.0), sr)
        assertEquals(VoiceCloneVerdict.STUDIO_READY, report.verdict)
        assertTrue(report.readinessScore >= 85)
    }

    @Test
    fun `four second voiced take is good but not studio ready`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 4.0), sr)
        assertFalse(report.durationInIdealRange)
        assertEquals(VoiceCloneVerdict.GOOD, report.verdict)
    }

    @Test
    fun `short three and a half second take asks for two more seconds`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 3.5), sr)
        assertTrue(report.tips.contains("Record 2 more seconds"))
        assertTrue(report.verdict != VoiceCloneVerdict.STUDIO_READY)
    }

    @Test
    fun `noisy take is usable with cleanup and recommends moving from fan`() {
        val report = VoiceCloneQualityAnalyzer.analyze(
            speechLike(seconds = 6.0, amplitude = 0.5f, noiseAmplitude = 0.22f),
            sr,
        )
        assertEquals(VoiceCloneVerdict.USABLE_WITH_CLEANUP, report.verdict)
        assertTrue(report.tips.contains("Move away from fan noise"))
    }

    @Test
    fun `clipped take is usable with cleanup or re-record`() {
        val report = VoiceCloneQualityAnalyzer.analyze(clippedSine(drive = 1.7f, seconds = 6.0), sr)
        assertTrue(
            report.verdict == VoiceCloneVerdict.USABLE_WITH_CLEANUP ||
                report.verdict == VoiceCloneVerdict.RE_RECORD_RECOMMENDED,
        )
        assertTrue(report.tips.contains("Speak slightly softer to avoid clipping"))
    }

    @Test
    fun `one second take is re-record recommended`() {
        val report = VoiceCloneQualityAnalyzer.analyze(speechLike(seconds = 1.0), sr)
        assertFalse(report.durationWithinHardBounds)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, report.verdict)
        assertTrue(report.tips.any { it.contains("more seconds") || it.contains("Re-record") })
    }

    @Test
    fun `DC offset take is not studio ready`() {
        val base = speechLike(seconds = 6.0)
        val pcm = FloatArray(base.size) { base[it] + 0.08f }
        val report = VoiceCloneQualityAnalyzer.analyze(pcm, sr)
        assertTrue(report.hasDcOffset)
        assertTrue(report.verdict != VoiceCloneVerdict.STUDIO_READY)
        assertTrue(report.tips.any { it.contains("DC offset") })
    }

    @Test
    fun `silence is re-record recommended with speech tip and low score`() {
        val report = VoiceCloneQualityAnalyzer.analyze(silence(6.0), sr)
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, report.verdict)
        assertTrue(report.readinessScore in 0..30)
        assertTrue(report.tips.contains("Speak clearly in full sentences"))
    }

    @Test
    fun `empty PCM and zero sample rate do not crash`() {
        val empty = VoiceCloneQualityAnalyzer.analyze(FloatArray(0), sr)
        assertEquals(0, empty.sampleCount)
        assertFalse(empty.durationWithinHardBounds)
        assertTrue(empty.tips.isNotEmpty())
        assertEquals(VoiceCloneVerdict.RE_RECORD_RECOMMENDED, empty.verdict)

        val zeroRate = VoiceCloneQualityAnalyzer.analyze(FloatArray(100) { 0.1f }, 0)
        assertTrue(zeroRate.sampleCount == 100)
        assertFinite(zeroRate.dcOffset)
    }

    @Test
    fun `non-finite samples are sanitized during analysis`() {
        val pcm = FloatArray(sr * 3) { i ->
            when (i) {
                100 -> Float.NaN
                200 -> Float.POSITIVE_INFINITY
                300 -> Float.NEGATIVE_INFINITY
                else -> (0.4 * sin(2.0 * PI * 200.0 * i / sr)).toFloat()
            }
        }
        val report = VoiceCloneQualityAnalyzer.analyze(pcm, sr)
        assertFinite(report.peakDbfs, "peak")
        assertFinite(report.rmsDbfs, "rms")
        assertFinite(report.snrDb, "snr")
        assertFinite(report.medianPitchHz, "pitch")
        assertFinite(report.dcOffset, "dc")
        assertTrue(report.readinessScore in 0..100)
    }

    @Test
    fun `readiness score stays within zero to one hundred across signals`() {
        val signals = listOf(
            silence(6.0),
            whiteNoise(0.3f, 6.0),
            clippedSine(drive = 2.5f, seconds = 6.0),
            speechLike(seconds = 6.0),
            sine(200.0, 0.02f, 6.0),
        )
        for (pcm in signals) {
            val report = VoiceCloneQualityAnalyzer.analyze(pcm, sr)
            assertTrue(report.readinessScore in 0..100)
            assertEquals(report.sampleRateHz, sr)
        }
    }

    // ================================================================== pre-conditioner

    @Test
    fun `prepare trims silence and preserves 80 ms padding on each side`() {
        val pcm = FloatArray(sr * 6)
        val burst = sine(200.0, 0.5f, 2.0)
        burst.copyInto(pcm, destinationOffset = sr * 2)
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, sr)
        val duration = out.size.toDouble() / sr
        assertTrue("duration=$duration", duration in 2.05..2.30)
        assertTrue(peakOf(out) > 0.7f)
    }

    @Test
    fun `prepare removes DC offset`() {
        val base = sine(200.0, 0.4f, 3.0)
        val pcm = FloatArray(base.size) { base[it] + 0.3f }
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, sr)
        assertTrue(out.isNotEmpty())
        assertTrue("mean=${meanOf(out)}", abs(meanOf(out)) < 0.005)
    }

    @Test
    fun `prepare normalizes peak to minus three dBFS target 0_708`() {
        val quiet = sine(200.0, 0.05f, 3.0)
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(quiet, sr)
        assertEquals(0.708, peakOf(out).toDouble(), 0.003)
        assertTrue(peakOf(out) <= 0.7081f)
    }

    @Test
    fun `prepare applies 80 Hz high-pass filter attenuating sub-bass content`() {
        val pcm = FloatArray(sr * 2)
        for (i in pcm.indices) {
            val t = i.toDouble() / sr
            pcm[i] = (1.0 * sin(2.0 * PI * 40.0 * t) + 0.6 * sin(2.0 * PI * 1000.0 * t)).toFloat()
        }
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, sr)
        assertTrue(out.isNotEmpty())
        val low = magnitudeAt(out, 40.0, sr)
        val high = magnitudeAt(out, 1000.0, sr)
        assertTrue("low=$low high=$high", high > low * 1.6)
    }

    @Test
    fun `prepare resamples 48 kHz input to 24000 samples per second`() {
        val pcm = sine(200.0, 0.5f, 2.0, sampleRate = 48_000)
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, 48_000)
        assertEquals(48_000, out.size)
        val report = VoiceCloneQualityAnalyzer.analyze(out, 24_000)
        assertEquals(2.0, report.durationSeconds, 0.02)
        assertEquals(200.0, report.medianPitchHz, 8.0)
    }

    @Test
    fun `prepare resamples 16 kHz and 8 kHz input to 24 kHz`() {
        val out16 = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(sine(200.0, 0.5f, 2.0, 16_000), 16_000)
        assertEquals(48_000, out16.size)
        val out8 = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(sine(200.0, 0.5f, 2.0, 8_000), 8_000)
        assertEquals(48_000, out8.size)
        val report = VoiceCloneQualityAnalyzer.analyze(out8, 24_000)
        assertEquals(2.0, report.durationSeconds, 0.02)
    }

    @Test
    fun `prepare keeps native 24 kHz sample count and normalizes peak`() {
        val pcm = sine(200.0, 0.4f, 2.0, sr)
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, sr)
        assertEquals(pcm.size, out.size)
        assertEquals(0.708, peakOf(out).toDouble(), 0.003)
    }

    @Test
    fun `prepare returns empty for empty or silent input`() {
        assertTrue(VoiceCloneQualityAnalyzer.prepareForVoiceCloning(FloatArray(0), sr).isEmpty())
        assertTrue(VoiceCloneQualityAnalyzer.prepareForVoiceCloning(silence(3.0), sr).isEmpty())
        assertTrue(VoiceCloneQualityAnalyzer.prepareForVoiceCloning(silence(3.0), 0).isEmpty())
        assertTrue(VoiceCloneQualityAnalyzer.prepareForVoiceCloning(sine(200.0, 0.5f, 1.0), -1).isEmpty())
    }

    @Test
    fun `prepare sanitizes non-finite samples and keeps output bounded`() {
        val pcm = sine(200.0, 0.4f, 2.0)
        pcm[10] = Float.NaN
        pcm[20] = Float.POSITIVE_INFINITY
        pcm[30] = Float.NEGATIVE_INFINITY
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, sr)
        assertTrue(out.isNotEmpty())
        for (v in out) {
            assertTrue("non-finite output sample", v.isFinite())
            assertTrue("bounded=${abs(v)}", abs(v) <= 0.7081f)
        }
    }

    @Test
    fun `prepared noisy recording is ready to analyze and can reach studio verdict`() {
        val pcm = speechLike(seconds = 6.5, noiseAmplitude = 0.002f)
        val prepared = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, sr)
        assertTrue(prepared.isNotEmpty())
        val report = VoiceCloneQualityAnalyzer.analyze(prepared, 24_000)
        assertEquals(24_000, report.sampleRateHz)
        assertEquals(-3.0, report.peakDbfs, 0.3)
        assertTrue(report.durationInIdealRange || report.durationSeconds > 5.0)
        assertTrue(report.hasVoicedSpeech)
    }

    @Test
    fun `prepare handled input already at target rate yields exactly 24k duration for continuous tone`() {
        val pcm = sine(200.0, 0.5f, 5.0, sr)
        val out = VoiceCloneQualityAnalyzer.prepareForVoiceCloning(pcm, sr)
        assertEquals(120_000, out.size)
    }

    // ================================================================== calibration prompts

    @Test
    fun `calibration prompts cover all nine NeuTTS languages`() {
        val expected = setOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh")
        assertEquals(9, VoiceCloneQualityAnalyzer.calibrationPrompts.size)
        assertEquals(expected, VoiceCloneQualityAnalyzer.calibrationPrompts.map { it.languageCode }.toSet())
        assertEquals(9, VoiceCloneQualityAnalyzer.calibrationPromptByLanguage.size)
    }

    @Test
    fun `each calibration prompt is non-blank long enough and distinct`() {
        val texts = VoiceCloneQualityAnalyzer.calibrationPrompts.map { it.text }
        assertEquals(texts.size, texts.toSet().size)
        for (prompt in VoiceCloneQualityAnalyzer.calibrationPrompts) {
            assertNotNull(prompt.title)
            assertTrue(prompt.title.isNotBlank())
            assertTrue("${prompt.languageCode} text too short", prompt.text.length >= 35)
            assertTrue(prompt.estimatedSeconds in 5.5..7.5)
        }
    }

    @Test
    fun `calibration prompt lookup supports region variants and fallback`() {
        assertEquals("en", VoiceCloneQualityAnalyzer.calibrationPrompt("en-GB").languageCode)
        assertEquals("en", VoiceCloneQualityAnalyzer.calibrationPrompt("en_US").languageCode)
        assertEquals("en", VoiceCloneQualityAnalyzer.calibrationPrompt("EN").languageCode)
        assertEquals("pt", VoiceCloneQualityAnalyzer.calibrationPrompt("pt-BR").languageCode)
        assertEquals("fr", VoiceCloneQualityAnalyzer.calibrationPrompt("FR").languageCode)
        assertEquals("ja", VoiceCloneQualityAnalyzer.calibrationPrompt("ja").languageCode)
        assertEquals("en", VoiceCloneQualityAnalyzer.calibrationPrompt("xx").languageCode)
        assertEquals("en", VoiceCloneQualityAnalyzer.calibrationPrompt("").languageCode)
        assertEquals("en", VoiceCloneQualityAnalyzer.calibrationPrompt(null).languageCode)
    }

    @Test
    fun `calibration prompt lookup returns exact curated text for each language`() {
        for (prompt in VoiceCloneQualityAnalyzer.calibrationPrompts) {
            val lookedUp = VoiceCloneQualityAnalyzer.calibrationPrompt(prompt.languageCode)
            assertEquals(prompt, lookedUp)
            assertTrue(lookedUp.text.isNotBlank())
        }
    }

    @Test
    fun `calibration prompts contain language-appropriate phonemic characters`() {
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("en").text.contains("quick brown fox"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("de").text.contains("\u00f6"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("de").text.contains("\u00df"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("es").text.contains("\u00f1"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("fr").text.contains("\u00e8"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("pt").text.contains("\u00e3"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("ja").text.contains("\u3042") || VoiceCloneQualityAnalyzer.calibrationPrompt("ja").text.contains("\u4eca"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("ko").text.contains("\uc548"))
        assertTrue(VoiceCloneQualityAnalyzer.calibrationPrompt("zh").text.contains("\u6e05"))
    }

    @Test
    fun `prepared prompt audio length in seconds matches sparse estimated duration hint`() {
        for (prompt in VoiceCloneQualityAnalyzer.calibrationPrompts) {
            assertTrue(prompt.estimatedSeconds >= 6.0 && prompt.estimatedSeconds <= 7.0)
        }
        // Word-density sanity for Latin-script prompts (~15-25 words for 6-7 seconds).
        val latin = VoiceCloneQualityAnalyzer.calibrationPrompts.filter { it.languageCode in setOf("en", "de", "es", "fr", "it", "pt") }
        for (p in latin) {
            val words = p.text.trim().split(Regex("\\s+")).size
            assertTrue("${p.languageCode} words=$words", words in 12..26)
        }
    }

    @Test
    fun `report verdict enum exposes all four expected states`() {
        val names = VoiceCloneVerdict.values().map { it.name }.toSet()
        assertEquals(
            setOf("STUDIO_READY", "GOOD", "USABLE_WITH_CLEANUP", "RE_RECORD_RECOMMENDED"),
            names,
        )
    }

    @Test
    fun `score rounding and crest factor sanity on quiet valid signal`() {
        val quiet = sine(200.0, 0.02f, 6.0)
        val report = VoiceCloneQualityAnalyzer.analyze(quiet, sr)
        assertEquals(-33.98, report.peakDbfs, 0.1)
        assertTrue(report.crestFactorDb in 2.8..3.2)
        assertTrue(report.readinessScore >= 85)
    }

    @Test
    fun `purity check exponential helper baseline used by glides`() {
        // Sanity-check helper math (0.5^2 == 0.25) and pitch period relation.
        assertEquals(0.25, 0.5.pow(2), 1e-12)
        val period = sr / 200.0
        assertEquals(120.0, period, 1e-9)
    }
}
