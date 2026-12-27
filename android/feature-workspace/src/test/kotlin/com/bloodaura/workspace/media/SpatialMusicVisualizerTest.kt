package com.bloodaura.workspace.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialMusicVisualizerTest {

    @Test
    fun bandLayout_is32LogSpacedBandsFrom20HzTo16kHz() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)

        assertEquals(32, visualizer.bandCount)
        assertEquals(512, visualizer.fftSize)
        assertEquals(32, visualizer.bandCenterHz.size)
        assertEquals(20f, visualizer.bandLowHz[0], 0.001f)
        assertEquals(16_000f, visualizer.bandHighHz[31], 0.01f)
        assertEquals(257, visualizer.frame.magnitudes.size)

        val expectedRatio = (16_000.0 / 20.0).pow(1.0 / 32.0)
        var band = 0
        while (band < visualizer.bandCount) {
            assertTrue(visualizer.bandLowHz[band] < visualizer.bandCenterHz[band])
            assertTrue(visualizer.bandCenterHz[band] < visualizer.bandHighHz[band])
            val ratio = (visualizer.bandHighHz[band] / visualizer.bandLowHz[band]).toDouble()
            assertEquals(expectedRatio, ratio, 0.002)
            if (band > 0) {
                assertEquals(visualizer.bandHighHz[band - 1], visualizer.bandLowHz[band], 0.001f)
                assertTrue(visualizer.bandCenterHz[band] > visualizer.bandCenterHz[band - 1])
            }
            band += 1
        }
    }

    @Test
    fun pureSine_binAlignedTones_landInCorrectBandWithAccurateBinAndFrequency() {
        // FFT bins at 48 kHz / 512 samples are 93.75 Hz apart.
        val cases = listOf(
            Triple(10, 937.5, 1.0),      // bin 10, band 18 (mid)
            Triple(43, 4_031.25, 1.0),   // bin 43, band 25 (treble)
            Triple(128, 12_000.0, 1.0),  // bin 128, band 30 (treble)
            Triple(2, 187.5, 0.5),       // bin 2, band 10 (bass), half amplitude
        )

        for ((expectedBin, frequencyHz, amplitude) in cases) {
            val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
            val frame = visualizer.processFrame(sineFrame(frequencyHz, amplitude))
            val expectedBand = expectedBandFor(frequencyHz)

            assertEquals("band for $frequencyHz Hz", expectedBand, frame.dominantBand)
            assertEquals(amplitude.toFloat(), frame.bandLevels[expectedBand], 0.05f)
            assertEquals(amplitude.toFloat(), frame.magnitudes[expectedBin], 0.05f)
            assertTrue(
                "magnitude at bin $expectedBin should dominate",
                frame.magnitudes[expectedBin] > frame.magnitudes[expectedBin - 1] * 1.5f,
            )
            assertTrue(
                "magnitude at bin $expectedBin should dominate high side",
                frame.magnitudes[expectedBin] > frame.magnitudes[expectedBin + 1] * 1.5f,
            )
            assertEquals(frequencyHz.toFloat(), frame.dominantFrequencyHz, 2f)

            val active = expectedBand
            var band = 0
            while (band < visualizer.bandCount) {
                if (band != active) {
                    assertTrue(
                        "off-band $band should be quieter than active band $active",
                        frame.bandLevels[band] < frame.bandLevels[active],
                    )
                }
                band += 1
            }
        }
    }

    @Test
    fun pureSine_nonBinAlignedTones_estimateFrequencyWithinTenHz() {
        val frequencies = listOf(110.0, 440.0, 555.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0)
        for (frequencyHz in frequencies) {
            val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
            val samples = sineFrame(frequencyHz, 0.75)
            var sumSquares = 0.0
            var sample = 0
            while (sample < samples.size) {
                sumSquares += samples[sample] * samples[sample]
                sample += 1
            }
            val expectedRms = sqrt(sumSquares / samples.size).toFloat()
            val frame = visualizer.processFrame(samples)
            assertEquals(
                "dominant frequency for $frequencyHz Hz",
                frequencyHz.toFloat(),
                frame.dominantFrequencyHz,
                10f,
            )
            assertEquals(expectedRms, frame.rms, 0.002f)
            assertTrue(frame.bandLevels[frame.dominantBand] > 0.65f)

            val expectedBand = expectedBandFor(frequencyHz)
            assertTrue(
                "dominant band should be within one band of expected for $frequencyHz Hz",
                frame.dominantBand in (expectedBand - 1)..(expectedBand + 1),
            )
        }
    }

    @Test
    fun pureSine_amplitudeScaling_isProportional() {
        val quiet = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val quietFrame = quiet.processFrame(sineFrame(1_000.0, 0.25))
        val quietPeak = quietFrame.magnitudes[11]

        val loud = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val loudFrame = loud.processFrame(sineFrame(1_000.0, 0.5))
        val loudPeak = loudFrame.magnitudes[11]

        val loudest = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val loudestFrame = loudest.processFrame(sineFrame(1_000.0, 1.0))
        val loudestPeak = loudestFrame.magnitudes[11]

        assertEquals(2f, loudPeak / quietPeak, 0.02f)
        assertEquals(4f, loudestPeak / quietPeak, 0.04f)
        assertEquals(2f, loudestFrame.bandLevels[18] / loudFrame.bandLevels[18], 0.02f)
    }

    @Test
    fun energySplit_separatesBassMidAndTreble() {
        val bass = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val bassFrame = bass.processFrame(sineFrame(93.75, 1.0))
        assertTrue(bassFrame.bassEnergy > 0.3f)
        assertTrue(bassFrame.bassEnergy > bassFrame.midEnergy * 3f)
        assertTrue(bassFrame.trebleEnergy < 0.001f)

        val mid = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val midFrame = mid.processFrame(sineFrame(937.5, 1.0))
        assertTrue(midFrame.midEnergy > 0.1f)
        assertTrue(midFrame.midEnergy > midFrame.bassEnergy * 10f)
        assertTrue(midFrame.midEnergy > midFrame.trebleEnergy * 10f)

        val treble = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val trebleFrame = treble.processFrame(sineFrame(12_000.0, 1.0))
        assertTrue(trebleFrame.trebleEnergy > 0.08f)
        assertTrue(trebleFrame.trebleEnergy > trebleFrame.midEnergy * 10f)
        assertTrue(trebleFrame.trebleEnergy > trebleFrame.bassEnergy * 10f)
    }

    @Test
    fun beatDetection_rhythmicPulsesAt120Bpm_detectsBeatsAndEstimatesTempo() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val stream = rhythmicStream(durationSeconds = 6.0, bpm = 120.0)
        val beatTimes = ArrayList<Float>()
        val frameCount = stream.size / SpatialMusicVisualizer.FFT_SIZE
        var index = 0
        while (index < frameCount) {
            val frame = visualizer.processFrame(stream, index * SpatialMusicVisualizer.FFT_SIZE)
            if (frame.beatDetected) {
                beatTimes.add(frame.timestampSeconds)
                assertTrue(frame.beatStrength > 0f)
                assertTrue(frame.beatStrength <= 1f)
                assertTrue(frame.beatPulse > 0f)
            }
            index += 1
        }

        assertTrue("expected at least 10 beats, got ${beatTimes.size}", beatTimes.size >= 10)
        assertTrue(visualizer.frame.hasBeat)
        assertEquals(120f, visualizer.frame.bpm, 4f)

        var beat = 1
        while (beat < beatTimes.size) {
            val interval = beatTimes[beat] - beatTimes[beat - 1]
            assertEquals("inter-beat interval at beat $beat", 0.5f, interval, 0.04f)
            beat += 1
        }
    }

    @Test
    fun beatDetection_rhythmicPulsesAt90And150Bpm_estimatesBothTempos() {
        val tempos = listOf(90.0 to 8, 150.0 to 13)
        for ((bpm, minimumBeats) in tempos) {
            val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
            val stream = rhythmicStream(durationSeconds = 6.0, bpm = bpm)
            var beatCount = 0
            val frameCount = stream.size / SpatialMusicVisualizer.FFT_SIZE
            var index = 0
            while (index < frameCount) {
                val frame = visualizer.processFrame(stream, index * SpatialMusicVisualizer.FFT_SIZE)
                if (frame.beatDetected) beatCount += 1
                index += 1
            }
            assertTrue("$bpm BPM beats: $beatCount", beatCount >= minimumBeats)
            assertEquals("$bpm BPM estimate", bpm.toFloat(), visualizer.frame.bpm, 4f)
        }
    }

    @Test
    fun beatDetection_steadyTone_suppressesRepeatedOnsetsAfterAdaptation() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val stream = sineFrame(1_000.0, 0.6, SpatialMusicVisualizer.FFT_SIZE * 300)
        var lateBeats = 0
        var index = 0
        while (index < 300) {
            val frame = visualizer.processFrame(stream, index * SpatialMusicVisualizer.FFT_SIZE)
            if (frame.timestampSeconds > 0.5f && frame.beatDetected) lateBeats += 1
            index += 1
        }
        assertEquals(0, lateBeats)
        assertEquals(0f, visualizer.frame.bpm, 0f)
        assertFalse(visualizer.frame.hasBeat)
    }

    @Test
    fun beatDetection_silentFrames_neverTrigger() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val silence = FloatArray(SpatialMusicVisualizer.FFT_SIZE)
        var index = 0
        while (index < 120) {
            val frame = visualizer.processFrame(silence)
            assertFalse(frame.beatDetected)
            assertEquals(0f, frame.beatStrength, 0f)
            assertEquals(0f, frame.beatPulse, 0f)
            assertEquals(0f, frame.rms, 0f)
            index += 1
        }
        assertEquals(0f, visualizer.frame.bpm, 0f)
    }

    @Test
    fun zeroInput_decaysBandsPeaksPulseAndTempoWithoutAllocations() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val loudStream = sineFrame(1_000.0, 0.8, SpatialMusicVisualizer.FFT_SIZE * 8)
        var activeBand = 0
        var lastFrame: SpectrumFrame? = null
        var index = 0
        while (index < 8) {
            lastFrame = visualizer.processFrame(loudStream, index * SpatialMusicVisualizer.FFT_SIZE)
            activeBand = lastFrame.dominantBand
            index += 1
        }
        val loudFrame = lastFrame!!
        val peakBefore = loudFrame.peakLevels[activeBand]
        val displayBefore = loudFrame.displayBands[activeBand]
        val pulseBefore = loudFrame.beatPulse
        assertTrue(peakBefore > 0.4f)
        assertTrue(displayBefore > 0.4f)
        assertTrue(pulseBefore > 0.2f)

        val silence = FloatArray(SpatialMusicVisualizer.FFT_SIZE)
        val afterOne = visualizer.processFrame(silence)
        assertSame(loudFrame, afterOne)
        // Peak hold keeps the marker steady for the first few frames.
        assertEquals(peakBefore, afterOne.peakLevels[activeBand], 0.001f)
        assertTrue(afterOne.displayBands[activeBand] < displayBefore)
        assertTrue(afterOne.beatPulse < pulseBefore)
        assertFalse(afterOne.beatDetected)
        assertEquals(0f, afterOne.rms, 0f)

        var previousPeak = afterOne.peakLevels[activeBand]
        var zeroFrames = 0
        while (zeroFrames < 200) {
            val frame = visualizer.processFrame(silence)
            assertSame(loudFrame, frame)
            assertTrue(frame.peakLevels[activeBand] <= previousPeak + 1e-5f)
            previousPeak = frame.peakLevels[activeBand]
            if (zeroFrames == 19) {
                assertTrue("peak should decay after hold", previousPeak < peakBefore - 0.05f)
            }
            zeroFrames += 1
        }

        val finalFrame = visualizer.frame
        var band = 0
        while (band < visualizer.bandCount) {
            assertEquals(0f, finalFrame.bandLevels[band], 0f)
            assertEquals(0f, finalFrame.displayBands[band], 0f)
            assertEquals(0f, finalFrame.peakLevels[band], 0f)
            band += 1
        }
        assertEquals(0f, finalFrame.bassEnergy, 0f)
        assertEquals(0f, finalFrame.midEnergy, 0f)
        assertEquals(0f, finalFrame.trebleEnergy, 0f)
        assertEquals(0f, finalFrame.rms, 0f)
        assertEquals(0f, finalFrame.beatPulse, 0f)
        assertEquals(0f, finalFrame.beatStrength, 0f)
        assertFalse(finalFrame.beatDetected)
        assertEquals(0f, finalFrame.dominantFrequencyHz, 0f)
    }

    @Test
    fun bpmEstimate_resetsAfterExtendedSilence() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val stream = rhythmicStream(durationSeconds = 3.0, bpm = 120.0)
        val frameCount = stream.size / SpatialMusicVisualizer.FFT_SIZE
        var index = 0
        while (index < frameCount) {
            visualizer.processFrame(stream, index * SpatialMusicVisualizer.FFT_SIZE)
            index += 1
        }
        assertTrue(visualizer.frame.hasBeat)
        assertEquals(120f, visualizer.frame.bpm, 4f)

        val silence = FloatArray(SpatialMusicVisualizer.FFT_SIZE)
        var silentFrames = 0
        while (silentFrames < 320) {
            visualizer.processFrame(silence)
            silentFrames += 1
        }
        assertFalse(visualizer.frame.hasBeat)
        assertEquals(0f, visualizer.frame.bpm, 0f)
        assertEquals(0f, visualizer.frame.beatPulse, 0f)
    }

    @Test
    fun processFrame_reusesBuffersAndResetClearsState() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val frameRef = visualizer.frame
        val magnitudesRef = frameRef.magnitudes
        val levelsRef = frameRef.bandLevels
        val tone = sineFrame(937.5, 0.8)

        var index = 0
        while (index < 10) {
            val frame = visualizer.processFrame(tone)
            assertSame(frameRef, frame)
            assertSame(magnitudesRef, frame.magnitudes)
            assertSame(levelsRef, frame.bandLevels)
            index += 1
        }
        assertTrue(frameRef.timestampSeconds > 0f)
        assertTrue(frameRef.frameIndex == 10L)

        visualizer.reset()
        assertSame(frameRef, visualizer.frame)
        assertSame(magnitudesRef, visualizer.frame.magnitudes)
        assertEquals(0L, visualizer.frame.frameIndex)
        assertEquals(0f, visualizer.frame.timestampSeconds, 0f)
        assertEquals(0f, visualizer.frame.bpm, 0f)
        assertFalse(visualizer.frame.hasBeat)
        var band = 0
        while (band < visualizer.bandCount) {
            assertEquals(0f, visualizer.frame.bandLevels[band], 0f)
            assertEquals(0f, visualizer.frame.displayBands[band], 0f)
            assertEquals(0f, visualizer.frame.peakLevels[band], 0f)
            band += 1
        }

        // Analyzer remains usable after reset.
        val fresh = visualizer.processFrame(tone)
        assertEquals(1L, fresh.frameIndex)
        assertTrue(fresh.bandLevels[18] > 0.3f)
    }

    @Test
    fun additiveEmitter_emitsCrimsonToCyanRibbonsAndBeatHalo() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val stream = multiSineStream(visualizer.bandCenterHz, frames = 3, amplitude = 0.02)
        var frame: SpectrumFrame? = null
        var index = 0
        while (index < 3) {
            frame = visualizer.processFrame(stream, index * SpatialMusicVisualizer.FFT_SIZE)
            index += 1
        }
        val spectrum = frame!!
        assertTrue(spectrum.beatPulse > 0f)

        val emitted = visualizer.emitter.emit(spectrum, 1920f, 1080f)
        assertSame(visualizer.visualFrame, emitted)
        assertEquals(1920f, emitted.width, 0f)
        assertEquals(1080f, emitted.height, 0f)
        assertEquals(1080f * AdditiveRibbonEmitter.HORIZON_FRACTION, emitted.horizonY, 0.01f)
        assertTrue(emitted.additiveOptics)
        assertEquals(3L, emitted.frameIndex)

        var previousX = -1f
        var band = 0
        while (band < emitted.bandCount) {
            assertTrue(emitted.ribbonX[band] > previousX)
            previousX = emitted.ribbonX[band]
            assertTrue(emitted.ribbonX[band] > 0f)
            assertTrue(emitted.ribbonX[band] < emitted.width)
            assertTrue(emitted.ribbonTopY[band] <= emitted.horizonY + 1e-4f)
            assertTrue(emitted.ribbonBottomY[band] >= emitted.horizonY - 1e-4f)
            assertTrue(emitted.peakY[band] <= emitted.ribbonTopY[band] + 1e-4f)
            assertTrue(emitted.ribbonHalfWidth[band] > 0f)
            assertTrue(emitted.ribbonGlowRadius[band] > 0f)
            assertTrue(emitted.ribbonAlpha[band] in 0f..1f)
            assertTrue(emitted.peakAlpha[band] in 0f..1f)
            band += 1
        }

        // Active ribbons carry additive color and non-zero alpha.
        assertTrue(emitted.ribbonAlpha[0] > 0f)
        assertTrue(emitted.ribbonAlpha[31] > 0f)
        assertTrue((emitted.ribbonColorArgb[0] ushr 24) > 0)
        assertTrue((emitted.ribbonColorArgb[31] ushr 24) > 0)
        // Crimson (low) → violet → cyan (high) gradient.
        assertTrue(red(emitted.ribbonColorArgb[0]) > red(emitted.ribbonColorArgb[31]))
        assertTrue(blue(emitted.ribbonColorArgb[31]) > blue(emitted.ribbonColorArgb[0]))
        assertTrue(green(emitted.ribbonColorArgb[31]) > green(emitted.ribbonColorArgb[0]))

        assertTrue(emitted.haloAlpha > 0f)
        assertTrue(emitted.haloRingAlpha > 0f)
        assertTrue(emitted.haloRingAlpha < emitted.haloAlpha)
        assertEquals(960f, emitted.haloCenterX, 0.01f)
        assertEquals(1080f * AdditiveRibbonEmitter.HALO_CENTER_FRACTION, emitted.haloCenterY, 0.01f)
        assertTrue(
            emitted.haloRingRadius > emitted.haloRadius,
        )
        assertTrue(
            emitted.haloRadius > 1080f * AdditiveRibbonEmitter.HALO_BASE_RADIUS_FRACTION,
        )
        assertTrue(red(emitted.haloColorArgb) > blue(emitted.haloColorArgb))
        assertTrue(blue(emitted.haloRingColorArgb) > red(emitted.haloRingColorArgb))
    }

    @Test
    fun additiveEmitter_processAndEmit_reusesFrameAndSilenceExtinguishesGlow() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val tone = sineFrame(1_000.0, 0.8)
        val first = visualizer.processAndEmit(tone, 1200f, 800f)
        assertSame(visualizer.emitter.frame, first)
        assertSame(visualizer.visualFrame, first)
        assertTrue(first.frameIndex == 1L)
        assertTrue(first.haloAlpha > 0f)
        assertTrue(first.ribbonAlpha[18] > 0f)
        assertTrue(first.peakAlpha[18] > 0f)

        // Invalid/yielding dimensions clear geometry without throwing.
        val zeroSized = visualizer.processAndEmit(tone, 0f, 0f)
        assertSame(first, zeroSized)
        assertEquals(0f, zeroSized.width, 0f)
        assertEquals(0f, zeroSized.haloAlpha, 0f)
        assertEquals(0, zeroSized.haloColorArgb)
        assertEquals(0, zeroSized.haloRingColorArgb)
        var band = 0
        while (band < zeroSized.bandCount) {
            assertEquals(0f, zeroSized.ribbonAlpha[band], 0f)
            assertEquals(0, zeroSized.ribbonColorArgb[band])
            assertEquals(0f, zeroSized.peakAlpha[band], 0f)
            band += 1
        }

        // Settle from silence and drive decay until the emitter is completely dark.
        val silence = FloatArray(SpatialMusicVisualizer.FFT_SIZE)
        var emitted = visualizer.processAndEmit(tone, 1200f, 800f)
        var index = 0
        while (index < 200) {
            emitted = visualizer.processAndEmit(silence, 1200f, 800f)
            index += 1
        }
        assertSame(first, emitted)
        assertEquals(0f, emitted.haloAlpha, 0f)
        assertEquals(0, emitted.haloColorArgb)
        assertEquals(0f, emitted.haloRingAlpha, 0f)
        assertEquals(0, emitted.haloRingColorArgb)
        band = 0
        while (band < emitted.bandCount) {
            assertEquals(0f, emitted.ribbonAlpha[band], 0f)
            assertEquals(0, emitted.ribbonColorArgb[band])
            assertEquals(0f, emitted.peakAlpha[band], 0f)
            band += 1
        }
    }

    @Test
    fun emitter_rejectsMismatchedBandCount() {
        val visualizer = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val incompatible = SpatialMusicVisualizer(sampleRate = SAMPLE_RATE)
        val smallEmitter = AdditiveRibbonEmitter(bandCount = 8)
        val frame = incompatible.processFrame(sineFrame(1_000.0, 0.5))
        var threw = false
        try {
            smallEmitter.emit(frame, 640f, 360f)
        } catch (expected: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(32, visualizer.bandCount)
    }

    private fun sineFrame(
        frequencyHz: Double,
        amplitude: Double,
        count: Int = SpatialMusicVisualizer.FFT_SIZE,
    ): FloatArray {
        val out = FloatArray(count)
        var i = 0
        while (i < count) {
            out[i] = (amplitude * sin(2.0 * PI * frequencyHz * i / SAMPLE_RATE)).toFloat()
            i += 1
        }
        return out
    }

    private fun multiSineStream(
        frequenciesHz: FloatArray,
        frames: Int,
        amplitude: Double,
    ): FloatArray {
        val count = frames * SpatialMusicVisualizer.FFT_SIZE
        val out = FloatArray(count)
        var i = 0
        while (i < count) {
            var sum = 0.0
            var f = 0
            while (f < frequenciesHz.size) {
                sum += sin(2.0 * PI * frequenciesHz[f] * i / SAMPLE_RATE)
                f += 1
            }
            out[i] = (amplitude * sum).toFloat()
            i += 1
        }
        return out
    }

    private fun rhythmicStream(
        durationSeconds: Double,
        bpm: Double,
        burstMs: Double = 70.0,
        amplitude: Double = 0.8,
        toneHz: Double = 1_000.0,
    ): FloatArray {
        val totalSamples = (durationSeconds * SAMPLE_RATE).toInt()
        val out = FloatArray(totalSamples)
        val periodSeconds = 60.0 / bpm
        val burstSamples = (burstMs / 1000.0 * SAMPLE_RATE).toInt()
        val attackSamples = (0.005 * SAMPLE_RATE).toInt()
        val releaseSamples = (0.010 * SAMPLE_RATE).toInt()
        var onsetSeconds = 0.2
        while (onsetSeconds < durationSeconds) {
            val start = (onsetSeconds * SAMPLE_RATE).toInt()
            val end = minOf(totalSamples, start + burstSamples)
            var i = start
            while (i < end) {
                val local = i - start
                val attack = minOf(1.0, local.toDouble() / attackSamples)
                val release = minOf(1.0, (end - i).toDouble() / releaseSamples)
                out[i] = (
                    amplitude * attack * release *
                        sin(2.0 * PI * toneHz * i / SAMPLE_RATE)
                    ).toFloat()
                i += 1
            }
            onsetSeconds += periodSeconds
        }
        return out
    }

    private fun expectedBandFor(frequencyHz: Double): Int {
        val ratio = (16_000.0 / 20.0).pow(1.0 / 32.0)
        val index = floor(ln(frequencyHz / 20.0) / ln(ratio)).toInt()
        return index.coerceIn(0, 31)
    }

    private fun red(argb: Int): Int = (argb ushr 16) and 0xFF

    private fun green(argb: Int): Int = (argb ushr 8) and 0xFF

    private fun blue(argb: Int): Int = argb and 0xFF

    private companion object {
        const val SAMPLE_RATE: Int = 48_000
    }
}
