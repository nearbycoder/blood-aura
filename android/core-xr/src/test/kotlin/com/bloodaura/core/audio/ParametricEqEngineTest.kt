package com.bloodaura.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class ParametricEqEngineTest {

    private val fs = 48000f

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f, message: String = "") {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun assertClose(expected: Double, actual: Double, tolerance: Double = 1e-4, message: String = "") {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun sine(
        frequencyHz: Float,
        amplitude: Float = 1f,
        sampleRateHz: Float = fs,
        durationSeconds: Float = 1.5f,
        phase: Float = 0f,
    ): FloatArray {
        val count = (sampleRateHz * durationSeconds).toInt()
        val phaseRadians = phase.toDouble()
        return FloatArray(count) { i ->
            val angle = 2.0 * PI * frequencyHz.toDouble() * i.toDouble() / sampleRateHz.toDouble() + phaseRadians
            (amplitude.toDouble() * sin(angle)).toFloat()
        }
    }

    private fun rms(buffer: FloatArray, from: Int = 0, to: Int = buffer.size): Double {
        if (to <= from) return 0.0
        var sum = 0.0
        for (i in from until to) {
            val value = buffer[i].toDouble()
            sum += value * value
        }
        return sqrt(sum / (to - from).toDouble())
    }

    private fun peak(buffer: FloatArray): Float {
        var max = 0f
        for (value in buffer) {
            val magnitude = abs(value)
            if (magnitude > max) max = magnitude
        }
        return max
    }

    private fun flatEngine(sampleRateHz: Float = fs): ParametricEqEngine {
        val engine = ParametricEqEngine(sampleRateHz, ParametricEqPreset.FLAT_REFERENCE)
        engine.limiterEnabled = false
        return engine
    }

    /** Steady-state gain of the engine at [frequencyHz], measured over the last second of a 1.5 s tone. */
    private fun steadyStateGainDb(engine: ParametricEqEngine, frequencyHz: Float, sampleRateHz: Float = fs): Double {
        val count = (sampleRateHz * 1.5f).toInt()
        val input = FloatArray(count) { i ->
            (0.2 * sin(2.0 * PI * frequencyHz.toDouble() * i.toDouble() / sampleRateHz.toDouble())).toFloat()
        }
        val output = input.copyOf()
        engine.processBlock(output)
        val skip = count / 3
        return 20.0 * log10(rms(output, skip, count) / rms(input, skip, count))
    }

    private fun responseDb(engine: ParametricEqEngine, frequencyHz: Float): Double = engine.responseDbAt(frequencyHz).toDouble()

    // ── Biquad Audio EQ Cookbook calculator ─────────────────────────────────

    @Test
    fun peakingFilterHasExactGainAtCentreFrequency() {
        for (gain in listOf(-12.0, -6.0, -3.0, 3.0, 6.0, 12.0)) {
            for (frequency in listOf(62.0, 1000.0, 4000.0)) {
                val coeffs = BiquadCalculator.design(ParametricEqShape.PEAKING, frequency, gain, 1.0, fs.toDouble())
                assertTrue("finite gain=$gain f=$frequency", coeffs.isFinite)
                assertTrue("stable gain=$gain f=$frequency", coeffs.isStable)
                assertClose(gain, coeffs.responseDbAt(frequency, fs.toDouble()), 1e-6, "peak at $frequency Hz")
            }
        }
    }

    @Test
    fun lowShelfBoostsLowsAndIsFlatAtHighs() {
        val boost = BiquadCalculator.design(ParametricEqShape.LOW_SHELF, 125.0, 6.0, 1.0, fs.toDouble())
        assertTrue(boost.isStable)
        assertClose(6.0, boost.responseDbAt(5.0, fs.toDouble()), 0.05, "deep below corner")
        assertClose(3.0, boost.responseDbAt(125.0, fs.toDouble()), 1e-6, "half gain at corner")
        assertClose(0.0, boost.responseDbAt(10000.0, fs.toDouble()), 0.01, "flat above corner")

        val cut = BiquadCalculator.design(ParametricEqShape.LOW_SHELF, 125.0, -6.0, 1.0, fs.toDouble())
        assertTrue(cut.isStable)
        assertClose(-6.0, cut.responseDbAt(5.0, fs.toDouble()), 0.05, "deep cut below corner")
        assertClose(-3.0, cut.responseDbAt(125.0, fs.toDouble()), 1e-6, "half cut at corner")
        assertClose(0.0, cut.responseDbAt(10000.0, fs.toDouble()), 0.01, "flat above corner")
    }

    @Test
    fun highShelfBoostsHighsAndIsFlatAtLows() {
        val boost = BiquadCalculator.design(ParametricEqShape.HIGH_SHELF, 4000.0, 6.0, 1.0, fs.toDouble())
        assertTrue(boost.isStable)
        assertClose(6.0, boost.responseDbAt(23000.0, fs.toDouble()), 0.01, "deep above corner")
        assertClose(3.0, boost.responseDbAt(4000.0, fs.toDouble()), 1e-6, "half gain at corner")
        assertClose(0.0, boost.responseDbAt(50.0, fs.toDouble()), 0.01, "flat below corner")

        val cut = BiquadCalculator.design(ParametricEqShape.HIGH_SHELF, 4000.0, -6.0, 1.0, fs.toDouble())
        assertTrue(cut.isStable)
        assertClose(-6.0, cut.responseDbAt(23000.0, fs.toDouble()), 0.01, "deep cut above corner")
        assertClose(-3.0, cut.responseDbAt(4000.0, fs.toDouble()), 1e-6, "half cut at corner")
        assertClose(0.0, cut.responseDbAt(50.0, fs.toDouble()), 0.01, "flat below corner")
    }

    @Test
    fun zeroGainDesignIsExactIdentity() {
        for (shape in ParametricEqShape.entries) {
            for (gain in listOf(0.0, -0.0, 1e-9, -1e-9)) {
                val coeffs = BiquadCalculator.design(shape, 1000.0, gain, 1.0, fs.toDouble())
                assertEquals("identity for $shape gain=$gain", BiquadCoefficients.IDENTITY, coeffs)
                assertEquals(0.0, coeffs.responseDbAt(1000.0, fs.toDouble()), 0.0)
            }
        }
        assertEquals(1.0, BiquadCoefficients.IDENTITY.b0, 0.0)
        assertEquals(0.0, BiquadCoefficients.IDENTITY.b1, 0.0)
        assertEquals(0.0, BiquadCoefficients.IDENTITY.b2, 0.0)
        assertEquals(0.0, BiquadCoefficients.IDENTITY.a1, 0.0)
        assertEquals(0.0, BiquadCoefficients.IDENTITY.a2, 0.0)
        assertTrue(BiquadCoefficients.IDENTITY.isFinite)
        assertTrue(BiquadCoefficients.IDENTITY.isStable)

        val broken = BiquadCoefficients(Double.NaN, 0.0, 0.0, 0.0, 0.0)
        assertFalse(broken.isFinite)
        assertFalse(broken.isStable)
        assertFalse(BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 1.5).isStable)
    }

    @Test
    fun allDesignedBiquadsAreStableAcrossRatesShapesGainsAndQs() {
        val sampleRates = listOf(32000.0, 44100.0, 48000.0, 96000.0, 192000.0)
        val frequencies = listOf(10.0, 31.0, 62.0, 1000.0, 16000.0, 30000.0)
        val gains = listOf(-24.0, -12.0, -1.0, 1.0, 12.0, 24.0)
        val qs = listOf(0.1, 0.707, 1.0, 5.0, 20.0)
        val slopes = listOf(0.1, 0.5, 0.707, 1.0, 1.5)
        var checked = 0
        for (rate in sampleRates) {
            for (shape in ParametricEqShape.entries) {
                for (frequency in frequencies) {
                    for (gain in gains) {
                        for (q in qs) {
                            for (slope in slopes) {
                                val coeffs = BiquadCalculator.design(shape, frequency, gain, q, rate, slope)
                                if (!coeffs.isFinite || !coeffs.isStable) {
                                    throw AssertionError("unstable $shape f=$frequency g=$gain q=$q rate=$rate slope=$slope -> $coeffs")
                                }
                                checked++
                            }
                        }
                    }
                }
            }
        }
        assertTrue(checked >= 13000)
    }

    @Test
    fun invalidDesignInputsFallBackToFiniteStableCoefficients() {
        assertEquals(
            BiquadCoefficients.IDENTITY,
            BiquadCalculator.design(ParametricEqShape.PEAKING, Double.NaN, 6.0, 1.0, 48000.0),
        )
        assertEquals(
            BiquadCoefficients.IDENTITY,
            BiquadCalculator.design(ParametricEqShape.PEAKING, Double.POSITIVE_INFINITY, 6.0, 1.0, 48000.0),
        )
        assertEquals(
            BiquadCoefficients.IDENTITY,
            BiquadCalculator.design(ParametricEqShape.PEAKING, 1000.0, Double.NaN, 1.0, 48000.0),
        )
        assertEquals(
            BiquadCoefficients.IDENTITY,
            BiquadCalculator.design(ParametricEqShape.PEAKING, 1000.0, 6.0, 1.0, Double.NaN),
        )
        assertEquals(
            BiquadCoefficients.IDENTITY,
            BiquadCalculator.design(ParametricEqShape.LOW_SHELF, 100.0, 6.0, 1.0, 0.0),
        )
        assertEquals(
            BiquadCoefficients.IDENTITY,
            BiquadCalculator.design(ParametricEqShape.HIGH_SHELF, 100.0, 6.0, 1.0, -48000.0),
        )
        assertEquals(
            BiquadCoefficients.IDENTITY,
            BiquadCalculator.design(ParametricEqShape.PEAKING, 1000.0, 6.0, 1.0, 500.0),
        )

        // Out-of-range but finite inputs are clamped to stable designs.
        val clamped = listOf(
            BiquadCalculator.design(ParametricEqShape.PEAKING, 1e9, 200.0, 0.0, 48000.0, 0.0),
            BiquadCalculator.design(ParametricEqShape.PEAKING, -50.0, -200.0, -5.0, 44100.0, -1.0),
            BiquadCalculator.design(ParametricEqShape.LOW_SHELF, 31.0, 200.0, Double.NaN, 48000.0, Double.NaN),
            BiquadCalculator.design(ParametricEqShape.HIGH_SHELF, 16000.0, -200.0, Double.NaN, 48000.0, 100.0),
            BiquadCalculator.design(ParametricEqShape.HIGH_SHELF, 16000.0, 6.0, 1.0, 32000.0),
            BiquadCalculator.design(ParametricEqShape.PEAKING, 10.0, 24.0, 20.0, 192000.0),
            BiquadCalculator.design(ParametricEqShape.LOW_SHELF, 1e9, 24.0, 1.0, 48000.0, 1.5),
        )
        for (coeffs in clamped) {
            assertTrue(coeffs.isFinite)
            assertTrue(coeffs.isStable)
            for (frequency in listOf(0.0, 20.0, 1000.0, 20000.0, 24000.0)) {
                assertTrue(coeffs.responseDbAt(frequency, 48000.0).isFinite())
            }
        }

        val peak = BiquadCalculator.design(ParametricEqShape.PEAKING, 1000.0, 6.0, 1.0, 48000.0)
        assertEquals(0.0, peak.responseDbAt(Double.NaN, 48000.0), 0.0)
        assertEquals(0.0, peak.responseDbAt(Double.POSITIVE_INFINITY, 48000.0), 0.0)
        assertEquals(0.0, peak.responseDbAt(1000.0, Double.NaN), 0.0)
        assertEquals(0.0, peak.responseDbAt(1000.0, 0.0), 0.0)
        assertEquals(0.0, peak.responseDbAt(1000.0, -48000.0), 0.0)
        // Out-of-range frequencies clamp to DC / Nyquist.
        assertClose(peak.responseDbAt(0.0, 48000.0), peak.responseDbAt(-500.0, 48000.0), 1e-12)
        assertClose(peak.responseDbAt(24000.0, 48000.0), peak.responseDbAt(1e9, 48000.0), 1e-12)
    }

    // ── Presets and 10-band layout ──────────────────────────────────────────

    @Test
    fun presetsExposeFiveCuratedTenBandCurves() {
        assertEquals(
            listOf("BOSE_OPEN_EAR_COMP", "IMAX_SUB_PUNCH", "GAMING_FOOTSTEPS", "VOICE_PRESENCE", "FLAT_REFERENCE"),
            ParametricEqPreset.entries.map { it.name },
        )
        for (preset in ParametricEqPreset.entries) {
            assertEquals("${preset.name} band count", ParametricEqEngine.BAND_COUNT, preset.gainsDb.size)
            assertTrue("${preset.name} display name", preset.displayName.isNotBlank())
            assertTrue("${preset.name} description", preset.description.isNotBlank())
            for (gain in preset.gainsDb) {
                assertTrue("${preset.name} gain $gain finite", gain.isFinite())
                assertTrue(
                    "${preset.name} gain $gain in range",
                    gain >= ParametricEqEngine.MIN_GAIN_DB && gain <= ParametricEqEngine.MAX_GAIN_DB,
                )
            }
        }
        assertTrue(ParametricEqPreset.FLAT_REFERENCE.gainsDb.all { it == 0f })
        assertTrue(ParametricEqPreset.BOSE_OPEN_EAR_COMP.gainsDb.any { it > 0f })
        assertTrue(ParametricEqPreset.BOSE_OPEN_EAR_COMP.gainsDb.any { it < 0f })
    }

    @Test
    fun bandLayoutCoversTenOctaveBandsFrom31HzTo16kHz() {
        assertEquals(10, ParametricEqEngine.BAND_COUNT)
        assertEquals(
            listOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f),
            ParametricEqEngine.BAND_FREQUENCIES_HZ,
        )
        assertEquals(ParametricEqShape.LOW_SHELF, ParametricEqEngine.BAND_SHAPES.first())
        assertEquals(ParametricEqShape.HIGH_SHELF, ParametricEqEngine.BAND_SHAPES.last())
        assertEquals(8, ParametricEqEngine.BAND_SHAPES.count { it == ParametricEqShape.PEAKING })
        assertEquals(ParametricEqEngine.BAND_COUNT, ParametricEqEngine.BAND_Q.size)

        val engine = ParametricEqEngine(fs, ParametricEqPreset.FLAT_REFERENCE)
        for (band in 0 until ParametricEqEngine.BAND_COUNT) {
            assertEquals(ParametricEqEngine.BAND_FREQUENCIES_HZ[band], engine.bandFrequencyHz(band), 0f)
            assertEquals(ParametricEqEngine.BAND_SHAPES[band], engine.bandShape(band))
            assertEquals(ParametricEqEngine.BAND_Q[band], engine.bandQ(band), 0f)
            assertEquals(0f, engine.bandGainDb(band), 0f)
        }
    }

    @Test
    fun defaultEngineUsesBoseOpenEarCurveAt48k() {
        val engine = ParametricEqEngine()
        assertEquals(48000f, engine.sampleRateHz, 0f)
        assertEquals(ParametricEqPreset.BOSE_OPEN_EAR_COMP, engine.preset)
        assertEquals("BOSE_OPEN_EAR_COMP", engine.presetName)
        assertTrue(engine.limiterEnabled)
        assertEquals(ParametricEqPreset.BOSE_OPEN_EAR_COMP.gainsDb.size, engine.snapshotGainsDb().size)
        assertArrayEquals(ParametricEqPreset.BOSE_OPEN_EAR_COMP.gainsDb.toFloatArray(), engine.snapshotGainsDb(), 0f)
        assertEquals(LoudnessNormalizer.DEFAULT_TARGET_LUFS, engine.targetLufs, 0f)
    }

    @Test
    fun flatReferenceIsNeutralAtEveryFrequency() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.FLAT_REFERENCE)
        assertEquals("FLAT_REFERENCE", engine.presetName)
        for (band in 0 until ParametricEqEngine.BAND_COUNT) {
            assertEquals(0f, engine.bandGainDb(band), 0f)
            assertEquals(BiquadCoefficients.IDENTITY, engine.coefficients(band))
        }
        var frequency = 20f
        while (frequency <= 20000f) {
            assertEquals("response at $frequency", 0f, engine.responseDbAt(frequency), 0f)
            frequency *= 1.07f
        }
    }

    @Test
    fun curatedPresetsShapeTheirSignatureRegions() {
        val bose = ParametricEqEngine(fs, ParametricEqPreset.BOSE_OPEN_EAR_COMP)
        assertTrue("Bose sub-bass lift", bose.responseDbAt(62f) > 3.0f)
        assertTrue("Bose 31 Hz lift", bose.responseDbAt(31f) > 2.0f)
        assertTrue("Bose nasal cut", bose.responseDbAt(2000f) < -1.0f)
        assertTrue("Bose air lift", bose.responseDbAt(16000f) > 0.8f)

        val imax = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        assertTrue("IMAX sub shelf", imax.responseDbAt(31f) > 3.5f)
        assertTrue("IMAX 62 Hz punch", imax.responseDbAt(62f) > 4.5f)
        assertTrue("IMAX 250 Hz mud cut", imax.responseDbAt(250f) < -0.8f)
        assertTrue("IMAX mids left intact", abs(imax.responseDbAt(1000f)) < 1.0f)
        assertTrue("IMAX sub dominates mids", imax.responseDbAt(62f) - imax.responseDbAt(1000f) > 5f)

        val gaming = ParametricEqEngine(fs, ParametricEqPreset.GAMING_FOOTSTEPS)
        assertTrue("footstep lift at 4 kHz", gaming.responseDbAt(4000f) > 3.5f)
        assertTrue("footstep lift at 2 kHz", gaming.responseDbAt(2000f) > 2.0f)
        assertTrue("low-mid scoop at 250 Hz", gaming.responseDbAt(250f) < -2.0f)
        assertTrue("scoop vs footstep", gaming.responseDbAt(4000f) - gaming.responseDbAt(250f) > 6f)

        val voice = ParametricEqEngine(fs, ParametricEqPreset.VOICE_PRESENCE)
        assertTrue("voice presence lift at 2 kHz", voice.responseDbAt(2000f) > 3.0f)
        assertTrue("voice lift at 1 kHz", voice.responseDbAt(1000f) > 1.5f)
        assertTrue("voice rumble cut at 31 Hz", voice.responseDbAt(31f) < -1.0f)

        val flat = ParametricEqEngine(fs, ParametricEqPreset.FLAT_REFERENCE)
        assertTrue(abs(flat.responseDbAt(62f)) < 1e-6f)
        assertTrue(abs(flat.responseDbAt(4000f)) < 1e-6f)
    }

    @Test
    fun switchingPresetsReplacesGainsCoefficientsAndResponse() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.BOSE_OPEN_EAR_COMP)
        val boseLow = engine.responseDbAt(31f)

        for (preset in ParametricEqPreset.entries) {
            engine.setPreset(preset)
            assertEquals(preset, engine.preset)
            assertEquals(preset.name, engine.presetName)
            assertArrayEquals(preset.gainsDb.toFloatArray(), engine.snapshotGainsDb(), 0f)
            for (band in 0 until ParametricEqEngine.BAND_COUNT) {
                val expected = BiquadCalculator.design(
                    shape = ParametricEqEngine.BAND_SHAPES[band],
                    frequencyHz = ParametricEqEngine.BAND_FREQUENCIES_HZ[band].toDouble(),
                    gainDb = preset.gainsDb[band].toDouble(),
                    q = ParametricEqEngine.BAND_Q[band].toDouble(),
                    sampleRateHz = fs.toDouble(),
                    shelfSlope = ParametricEqEngine.SHELF_SLOPE,
                )
                assertEquals("${preset.name} band $band", expected, engine.coefficients(band))
                assertTrue("${preset.name} band $band stable", engine.coefficients(band).isStable)
            }
        }
        engine.setPreset(ParametricEqPreset.BOSE_OPEN_EAR_COMP)
        assertClose(boseLow, engine.responseDbAt(31f), 1e-4f)
    }

    @Test
    fun manualBandEditBecomesCustomAndRevertingRestoresMatchingPreset() {
        val engine = flatEngine()
        assertEquals(ParametricEqPreset.FLAT_REFERENCE, engine.preset)

        engine.setBandGainDb(5, 6f)
        assertEquals(6f, engine.bandGainDb(5), 0f)
        assertNull(engine.preset)
        assertEquals(ParametricEqEngine.CUSTOM_PRESET_NAME, engine.presetName)
        assertClose(6f, engine.responseDbAt(1000f), 0.001f)
        assertTrue(engine.coefficients(5).isStable)
        assertEquals(BiquadCoefficients.IDENTITY, engine.coefficients(4))

        // Setting the same value again is a no-op and keeps the custom state.
        engine.setBandGainDb(5, 6f)
        assertNull(engine.preset)
        assertEquals(6f, engine.bandGainDb(5), 0f)

        engine.setBandGainDb(5, 0f)
        assertEquals(ParametricEqPreset.FLAT_REFERENCE, engine.preset)
        assertEquals("FLAT_REFERENCE", engine.presetName)
        assertEquals(0f, engine.responseDbAt(1000f), 0f)

        val gains = ParametricEqPreset.VOICE_PRESENCE.gainsDb.toFloatArray()
        engine.setBandGainsDb(gains)
        assertEquals(ParametricEqPreset.VOICE_PRESENCE, engine.preset)
        assertArrayEquals(gains, engine.snapshotGainsDb(), 0f)

        gains[2] = 3.5f
        engine.setBandGainsDb(gains)
        assertNull(engine.preset)
        assertEquals(3.5f, engine.bandGainDb(2), 0f)

        // Snapshot is a copy: mutating it must not affect the engine.
        val snapshot = engine.snapshotGainsDb()
        snapshot[0] = 9f
        assertEquals(-2f, engine.bandGainDb(0), 0f)
    }

    @Test
    fun bandGainsAreClampedAndNonFiniteGainsBecomeZero() {
        val engine = flatEngine()
        engine.setBandGainDb(3, 99f)
        assertEquals(ParametricEqEngine.MAX_GAIN_DB, engine.bandGainDb(3), 0f)
        engine.setBandGainDb(3, -99f)
        assertEquals(ParametricEqEngine.MIN_GAIN_DB, engine.bandGainDb(3), 0f)
        engine.setBandGainDb(3, Float.NaN)
        assertEquals(0f, engine.bandGainDb(3), 0f)
        engine.setBandGainDb(3, Float.POSITIVE_INFINITY)
        assertEquals(0f, engine.bandGainDb(3), 0f)
        engine.setBandGainDb(3, Float.NEGATIVE_INFINITY)
        assertEquals(0f, engine.bandGainDb(3), 0f)
        assertEquals(ParametricEqPreset.FLAT_REFERENCE, engine.preset)

        engine.setBandGainsDb(FloatArray(10) { 50f })
        for (band in 0 until 10) assertEquals(ParametricEqEngine.MAX_GAIN_DB, engine.bandGainDb(band), 0f)

        engine.setBandGainsDb(FloatArray(10) { Float.NaN })
        assertEquals(ParametricEqPreset.FLAT_REFERENCE, engine.preset)
        assertTrue(engine.snapshotGainsDb().all { it == 0f })
    }

    @Test
    fun invalidBandIndexesAndGainArraySizesThrow() {
        val engine = flatEngine()
        for (bad in listOf(-1, 10, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { engine.bandGainDb(bad) }
            assertThrows(IllegalArgumentException::class.java) { engine.setBandGainDb(bad, 3f) }
            assertThrows(IllegalArgumentException::class.java) { engine.bandFrequencyHz(bad) }
            assertThrows(IllegalArgumentException::class.java) { engine.bandShape(bad) }
            assertThrows(IllegalArgumentException::class.java) { engine.bandQ(bad) }
            assertThrows(IllegalArgumentException::class.java) { engine.coefficients(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { engine.setBandGainsDb(FloatArray(9)) }
        assertThrows(IllegalArgumentException::class.java) { engine.setBandGainsDb(FloatArray(11)) }
        assertThrows(IllegalArgumentException::class.java) { engine.setBandGainsDb(FloatArray(0)) }
    }

    // ── Magnitude response evaluator ────────────────────────────────────────

    @Test
    fun responseMatchesSingleBandBoostAndCutAtBandCentre() {
        val engine = flatEngine()
        engine.setBandGainDb(4, 6f)
        assertClose(6.0, responseDb(engine, 500f), 0.001, "500 Hz boost")
        assertClose(0.0, responseDb(engine, 31f), 0.05, "far below 500 Hz")
        assertClose(0.0, responseDb(engine, 16000f), 0.05, "far above 500 Hz")

        engine.setPreset(ParametricEqPreset.FLAT_REFERENCE)
        engine.setBandGainDb(7, -9f)
        assertClose(-9.0, responseDb(engine, 4000f), 0.001, "4 kHz cut")
        assertClose(0.0, responseDb(engine, 250f), 0.05, "far below 4 kHz")
        assertClose(0.0, responseDb(engine, 62f), 0.05, "deep below 4 kHz")
    }

    @Test
    fun responseIsTheSumOfIndependentBandResponses() {
        val combined = flatEngine()
        combined.setBandGainDb(0, -3f)
        combined.setBandGainDb(2, 4f)
        combined.setBandGainDb(6, 5f)
        combined.setBandGainDb(9, 2.5f)

        val band0 = flatEngine().apply { setBandGainDb(0, -3f) }
        val band2 = flatEngine().apply { setBandGainDb(2, 4f) }
        val band6 = flatEngine().apply { setBandGainDb(6, 5f) }
        val band9 = flatEngine().apply { setBandGainDb(9, 2.5f) }

        for (frequency in listOf(20f, 62f, 125f, 250f, 1000f, 2000f, 4000f, 8000f, 16000f, 22000f)) {
            val expected = band0.responseDbAt(frequency) + band2.responseDbAt(frequency) +
                band6.responseDbAt(frequency) + band9.responseDbAt(frequency)
            assertClose(expected, combined.responseDbAt(frequency), 1e-4f, "sum at $frequency Hz")
        }
    }

    @Test
    fun responseHandlesNonFiniteNegativeAndAboveNyquistFrequencies() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        assertEquals(0f, engine.responseDbAt(Float.NaN), 0f)
        assertEquals(0f, engine.responseDbAt(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, engine.responseDbAt(Float.NEGATIVE_INFINITY), 0f)

        val dc = engine.responseDbAt(0f)
        val nyquist = engine.responseDbAt(24000f)
        assertTrue(dc.isFinite())
        assertTrue(nyquist.isFinite())
        assertEquals(dc, engine.responseDbAt(-120f), 0f)
        assertEquals(nyquist, engine.responseDbAt(96000f), 0f)
        assertEquals(nyquist, engine.responseDbAt(1e9f), 0f)
        assertTrue("IMAX DC response approaches the +6 dB shelf", dc > 4f)
        assertTrue("IMAX Nyquist response is above the 16 kHz corner gain", nyquist > 1f)
    }

    @Test
    fun lowAndHighShelfBandsReachHalfGainAtCornerAndFullGainOutward() {
        val low = flatEngine()
        low.setBandGainDb(0, 6f)
        assertClose(3.0, responseDb(low, 31f), 0.01, "low shelf at 31 Hz corner")
        assertTrue("low shelf DC approaches +6 dB", responseDb(low, 0f) > 5.5)
        assertClose(0.0, responseDb(low, 8000f), 0.05, "low shelf far above corner")

        val high = flatEngine()
        high.setBandGainDb(9, 6f)
        assertClose(3.0, responseDb(high, 16000f), 0.01, "high shelf at 16 kHz corner")
        assertTrue("high shelf Nyquist above corner gain", responseDb(high, 24000f) > 3.5)
        assertTrue("high shelf never exceeds +6 dB", responseDb(high, 24000f) <= 6.0001)
        assertClose(0.0, responseDb(high, 125f), 0.05, "high shelf far below corner")
    }

    // ── Processing (Direct Form II Transposed) ──────────────────────────────

    @Test
    fun flatReferencePassesSignalThroughBitExactly() {
        val input = sine(997f, 0.42f, fs, 0.25f)
        for (i in input.indices) {
            input[i] = (input[i] + ((i * 37) % 101 - 50) * 0.0007f).toFloat()
        }

        val bypassed = flatEngine()
        val a = input.copyOf()
        bypassed.processBlock(a)
        assertArrayEquals(input, a, 0f)

        val limited = flatEngine().apply { limiterEnabled = true }
        val b = input.copyOf()
        limited.processBlock(b)
        assertArrayEquals(input, b, 0f)

        val prefixed = FloatArray(input.size + 20) { -7f }
        input.copyInto(prefixed, destinationOffset = 10)
        bypassed.processBlock(prefixed, 10, input.size)
        assertArrayEquals(input, prefixed.copyOfRange(10, 10 + input.size), 0f)
        assertEquals(-7f, prefixed[0], 0f)
        assertEquals(-7f, prefixed[9], 0f)
        assertEquals(-7f, prefixed[10 + input.size], 0f)
        assertEquals(-7f, prefixed[prefixed.size - 1], 0f)
    }

    @Test
    fun processingBoostsAndCutsToneAtBandCentreByRequestedGain() {
        for (gain in listOf(6f, -6f, 12f, -12f)) {
            val engine = flatEngine()
            engine.setBandGainDb(5, gain)
            val measured = steadyStateGainDb(engine, 1000f)
            assertClose(gain.toDouble(), measured, 0.05, "1 kHz band gain $gain dB")
        }
    }

    @Test
    fun processingMatchesAnalyticResponseForPresetAndShelfBands() {
        val gaming = ParametricEqEngine(fs, ParametricEqPreset.GAMING_FOOTSTEPS)
        gaming.limiterEnabled = false
        for (frequency in listOf(250f, 1000f, 2000f, 4000f, 8000f)) {
            assertClose(
                gaming.responseDbAt(frequency).toDouble(),
                steadyStateGainDb(gaming, frequency),
                0.05,
                "gaming preset at $frequency Hz",
            )
        }
        assertTrue(gaming.responseDbAt(4000f) > gaming.responseDbAt(250f) + 6f)

        val lowShelf = flatEngine()
        lowShelf.setBandGainDb(0, 6f)
        for (frequency in listOf(16f, 31f, 62f)) {
            assertClose(
                lowShelf.responseDbAt(frequency).toDouble(),
                steadyStateGainDb(lowShelf, frequency),
                0.08,
                "low shelf at $frequency Hz",
            )
        }
        assertClose(3.0, steadyStateGainDb(lowShelf, 31f), 0.08, "low shelf corner gain")

        val highShelf = flatEngine()
        highShelf.setBandGainDb(9, 6f)
        for (frequency in listOf(8000f, 16000f, 20000f)) {
            assertClose(
                highShelf.responseDbAt(frequency).toDouble(),
                steadyStateGainDb(highShelf, frequency),
                0.08,
                "high shelf at $frequency Hz",
            )
        }
    }

    @Test
    fun processingInSmallBlocksMatchesOneShotProcessing() {
        val input = sine(523.25f, 0.3f, fs, 0.5f)
        for (i in input.indices) {
            input[i] = (input[i] + 0.1f * sin(i * 0.031f)).toFloat()
        }

        val oneShot = ParametricEqEngine(fs, ParametricEqPreset.VOICE_PRESENCE)
        oneShot.limiterEnabled = false
        val expected = input.copyOf()
        oneShot.processBlock(expected)

        val chunked = ParametricEqEngine(fs, ParametricEqPreset.VOICE_PRESENCE)
        chunked.limiterEnabled = false
        val actual = input.copyOf()
        var position = 0
        var chunk = 1
        while (position < actual.size) {
            val length = minOf(chunk, actual.size - position)
            chunked.processBlock(actual, position, length)
            position += length
            chunk = when (chunk) {
                1 -> 37
                37 -> 128
                else -> 1
            }
        }
        assertArrayEquals(expected, actual, 0f)
    }

    @Test
    fun everyPresetProducesFiniteBoundedOutputForHotInput() {
        for (preset in ParametricEqPreset.entries) {
            for (enabled in listOf(false, true)) {
                val engine = ParametricEqEngine(fs, preset)
                engine.limiterEnabled = enabled
                val hot = FloatArray(24000) { i ->
                    (0.95 * sin(2.0 * PI * 110.0 * i / fs) + 0.3 * sin(2.0 * PI * 3000.0 * i / fs)).toFloat()
                }
                val quiet = sine(997f, 0.01f, fs, 0.5f)
                engine.processBlock(hot)
                engine.processBlock(quiet)
                for (value in hot) assertTrue("${preset.name} finite", value.isFinite())
                for (value in quiet) assertTrue("${preset.name} finite", value.isFinite())
                if (enabled) {
                    assertTrue(
                        "${preset.name} respects ceiling",
                        peak(hot) <= engine.limiter.ceilingLinear + 1e-6f,
                    )
                } else {
                    assertTrue("${preset.name} stays in sane range", peak(hot) < 12f)
                }
                assertTrue("${preset.name} output not silent", rms(hot) > 0.0)
                assertTrue("${preset.name} quiet output not silent", rms(quiet) > 0.0)
            }
        }
    }

    @Test
    fun constantDcInputStaysFiniteAndSettlesToDcGain() {
        for (preset in ParametricEqPreset.entries) {
            val engine = ParametricEqEngine(fs, preset)
            engine.limiterEnabled = false
            val dc = FloatArray(48000) { 0.25f }
            engine.processBlock(dc)
            assertTrue("${preset.name} finite", dc.all { it.isFinite() })
            val measuredDcGainDb = 20.0 * log10(dc.last().toDouble() / 0.25)
            assertClose(
                engine.responseDbAt(0f).toDouble(),
                measuredDcGainDb,
                0.05,
                "${preset.name} DC gain",
            )
        }
    }

    @Test
    fun emptyBlocksAreNoOpsAndInvalidRangesThrow() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        val empty = FloatArray(0)
        engine.processBlock(empty)
        assertEquals(1f, engine.processBlockNormalized(empty), 0f)
        assertEquals(Float.NEGATIVE_INFINITY, engine.measureLufs(empty), 0f)
        assertEquals(1f, engine.loudnessGainFor(empty), 0f)

        val buffer = floatArrayOf(0.1f, 0.2f, 0.3f)
        engine.processBlock(buffer, 1, 0)
        assertEquals(1f, engine.processBlockNormalized(buffer, 0, 0), 0f)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), buffer, 0f)

        assertThrows(IllegalArgumentException::class.java) { engine.processBlock(buffer, -1, 1) }
        assertThrows(IllegalArgumentException::class.java) { engine.processBlock(buffer, 0, -1) }
        assertThrows(IllegalArgumentException::class.java) { engine.processBlock(buffer, 2, 2) }
        assertThrows(IllegalArgumentException::class.java) { engine.processBlock(buffer, 4, 0) }
        assertThrows(IllegalArgumentException::class.java) { engine.processBlockNormalized(buffer, -1, 1) }
        assertThrows(IllegalArgumentException::class.java) { engine.processBlockNormalized(buffer, 0, 4) }
        assertThrows(IllegalArgumentException::class.java) { engine.measureLufs(buffer, 3, 1) }
        assertThrows(IllegalArgumentException::class.java) { engine.limiter.applyInPlace(buffer, 1, 5) }
        assertThrows(IllegalArgumentException::class.java) { LoudnessNormalizer.integratedLufs(buffer, fs, -1, 1) }
        assertThrows(IllegalArgumentException::class.java) { LoudnessNormalizer.integratedLufs(buffer, fs, 0, -2) }
    }

    @Test
    fun processBlockDoesNotAllocateOnTheAudioThread() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.GAMING_FOOTSTEPS)
        val samples = FloatArray(256) { i -> (0.4 * sin(2.0 * PI * 997.0 * i / 48000.0)).toFloat() }

        // Warm up JIT and stabilise filter state before sampling allocations.
        repeat(6) { engine.processBlock(samples) }

        val readAllocatedBytes: (() -> Long)? = runCatching {
            val mgmtClass = Class.forName("java.lang.management.ManagementFactory")
            val threadBean = mgmtClass.getMethod("getThreadMXBean").invoke(null)
            val sunBeanClass = Class.forName("com.sun.management.ThreadMXBean")
            if (!sunBeanClass.isInstance(threadBean)) return@runCatching null
            val supported = sunBeanClass.getMethod("isThreadAllocatedMemorySupported").invoke(threadBean) as Boolean
            if (!supported) return@runCatching null
            val enabled = sunBeanClass.getMethod("isThreadAllocatedMemoryEnabled").invoke(threadBean) as Boolean
            if (!enabled) {
                sunBeanClass.getMethod("setThreadAllocatedMemoryEnabled", Boolean::class.javaPrimitiveType)
                    .invoke(threadBean, true)
            }
            val getter = sunBeanClass.getMethod("getCurrentThreadAllocatedBytes")
            val reader: () -> Long = { getter.invoke(threadBean) as Long }
            reader
        }.getOrNull()

        val before = readAllocatedBytes?.invoke()
        var checksum = 0f
        repeat(400) { engine.processBlock(samples) }
        checksum += samples[0]
        val after = readAllocatedBytes?.invoke()
        assertTrue("checksum finite", checksum.isFinite())
        if (before != null && after != null) {
            assertTrue("processBlock allocated ${after - before} bytes", after - before < 1024L)
        }
    }

    // ── Soft-knee limiter ───────────────────────────────────────────────────

    @Test
    fun limiterLeavesEverythingBelowKneeUntouched() {
        val limiter = SoftKneeLimiter()
        assertEquals(-1f, limiter.thresholdDb, 0f)
        assertEquals(4f, limiter.kneeDb, 0f)
        assertEquals(-3f, limiter.kneeStartDb, 1e-6f)
        assertEquals(1f, limiter.kneeTopDb, 1e-6f)
        assertClose(10.0.pow(-1.0 / 20.0).toFloat(), limiter.ceilingLinear, 1e-6f)

        val kneeStartLinear = 10.0.pow(-3.0 / 20.0).toFloat()
        val samples = floatArrayOf(
            -0.7f, -0.6f, -0.5f, -0.25f, -0.1f, 0f, 0.1f, 0.25f, 0.5f, 0.6f, 0.7f, kneeStartLinear,
        )
        for (sample in samples) {
            assertEquals("sample $sample below knee", sample, limiter.limit(sample), 0f)
        }
        val quiet = sine(997f, 0.5f, fs, 0.2f)
        val processed = quiet.copyOf()
        limiter.applyInPlace(processed)
        assertArrayEquals(quiet, processed, 0f)
    }

    @Test
    fun limiterSoftensKneeAndNeverExceedsCeiling() {
        val limiter = SoftKneeLimiter()
        val ceiling = limiter.ceilingLinear.toDouble()
        val dbToLinear = { db: Double -> 10.0.pow(db / 20.0) }

        // -2.5 dBFS sits inside the knee: reduced, but still above -3 dBFS.
        val inKnee = limiter.limit(0.75f)
        assertTrue("in-knee sample is reduced", inKnee < 0.75f)
        assertTrue("in-knee sample stays above knee start", inKnee > 0.7079f)
        assertClose(0.7473, inKnee.toDouble(), 1e-3, "soft knee at -2.5 dBFS")

        // -1 dBFS input takes exactly -0.5 dB of gain, landing at -1.5 dBFS.
        val atMinusOne = limiter.limit(dbToLinear(-1.0).toFloat())
        assertTrue("ceiling-onset sample is reduced", atMinusOne < dbToLinear(-1.0).toFloat())
        assertClose(dbToLinear(-1.5), atMinusOne.toDouble(), 1e-4, "output at -1 dBFS input")

        // 0 dBFS input lands at -1.125 dBFS.
        assertClose(dbToLinear(-1.125), limiter.limit(1f).toDouble(), 1e-4, "output at 0 dBFS input")

        // At kneeTop (+1 dBFS) and above the output equals the ceiling.
        assertClose(ceiling, limiter.limit(dbToLinear(1.0).toFloat()).toDouble(), 1e-5, "output at knee top")
        for (huge in listOf(2f, 10f, 100f, 1e6f, 1e30f, Float.MAX_VALUE)) {
            assertClose(limiter.ceilingLinear, limiter.limit(huge), 1e-6f, "huge $huge")
            assertClose(-limiter.ceilingLinear, limiter.limit(-huge), 1e-6f, "-huge $huge")
        }

        // Output is monotonic in the input across and beyond the knee.
        var previous = 0f
        for (step in 0..3000) {
            val level = step * 0.01f
            val output = limiter.limit(level)
            assertTrue("finite at $level", output.isFinite())
            assertTrue("bounded at $level", output <= limiter.ceilingLinear + 1e-6f)
            assertTrue("monotonic at $level: $output < $previous", output >= previous - 1e-7f)
            previous = output
        }
    }

    @Test
    fun limiterKneeIsContinuousAtBothBoundaries() {
        val limiter = SoftKneeLimiter()
        val startLinear = 10.0.pow(limiter.kneeStartDb.toDouble() / 20.0)
        val topLinear = 10.0.pow(limiter.kneeTopDb.toDouble() / 20.0)

        val belowStart = limiter.limit((startLinear - 1e-4).toFloat())
        val aboveStart = limiter.limit((startLinear + 1e-4).toFloat())
        assertClose(belowStart.toDouble(), aboveStart.toDouble(), 5e-4, "continuity at knee start")

        val belowTop = limiter.limit((topLinear - 1e-4).toFloat())
        val atTop = limiter.limit(topLinear.toFloat())
        val aboveTop = limiter.limit((topLinear + 1e-4).toFloat())
        assertClose(belowTop.toDouble(), atTop.toDouble(), 5e-4, "continuity at knee top")
        assertClose(atTop.toDouble(), aboveTop.toDouble(), 1e-5, "continuity above knee top")
        assertClose(limiter.ceilingLinear.toDouble(), atTop.toDouble(), 1e-5, "knee top reaches ceiling")

        // C1 smoothness: the output slope approaches 1 at knee start and 0 at knee top.
        val slopeAtStart = (limiter.limit((startLinear + 1e-3).toFloat()) - limiter.limit((startLinear - 1e-3).toFloat())) / 2e-3
        assertTrue("slope at knee start $slopeAtStart", slopeAtStart > 0.95)
        val slopeAtTop = (limiter.limit((topLinear + 1e-3).toFloat()) - limiter.limit((topLinear - 1e-3).toFloat())) / 2e-3
        assertTrue("slope at knee top $slopeAtTop", slopeAtTop in 0.0..0.05)
    }

    @Test
    fun limiterIsOddSymmetricAndSanitisesNonFiniteInput() {
        val limiter = SoftKneeLimiter()
        for (level in listOf(0.1f, 0.6f, 0.75f, 0.9f, 1f, 1.05f, 1.2f, 5f, 100f)) {
            assertClose(-limiter.limit(level), limiter.limit(-level), 0f, "symmetry at $level")
        }
        assertEquals(0f, limiter.limit(Float.NaN), 0f)
        assertEquals(0f, limiter.limit(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, limiter.limit(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0f, limiter.limit(0f), 0f)
        assertEquals(0f, limiter.limit(-0f), 0f)

        val buffer = floatArrayOf(
            Float.NaN, 0.5f, Float.POSITIVE_INFINITY, -0.75f, Float.NEGATIVE_INFINITY, 2f, Float.MAX_VALUE, -Float.MAX_VALUE,
        )
        limiter.applyInPlace(buffer)
        for (value in buffer) assertTrue(value.isFinite())
        assertEquals(0f, buffer[0], 0f)
        assertEquals(0.5f, buffer[1], 0f)
        assertEquals(0f, buffer[2], 0f)
        assertEquals(limiter.limit(-0.75f), buffer[3], 0f)
        assertEquals(0f, buffer[4], 0f)
        assertClose(limiter.ceilingLinear, buffer[5], 1e-6f)
        assertClose(limiter.ceilingLinear, buffer[6], 1e-6f)
        assertClose(-limiter.ceilingLinear, buffer[7], 1e-6f)
    }

    @Test
    fun limiterSanitisesConfigurationAndSupportsZeroKneeHardLimit() {
        val fallback = SoftKneeLimiter(thresholdDb = Float.NaN, kneeDb = Float.NaN)
        assertEquals(SoftKneeLimiter.DEFAULT_THRESHOLD_DB, fallback.thresholdDb, 0f)
        assertEquals(SoftKneeLimiter.DEFAULT_KNEE_DB, fallback.kneeDb, 0f)

        assertEquals(0f, SoftKneeLimiter(thresholdDb = 12f, kneeDb = 4f).thresholdDb, 0f)
        assertEquals(-24f, SoftKneeLimiter(thresholdDb = -200f, kneeDb = 4f).thresholdDb, 0f)
        assertEquals(0f, SoftKneeLimiter(thresholdDb = -1f, kneeDb = -5f).kneeDb, 0f)
        assertEquals(24f, SoftKneeLimiter(thresholdDb = -1f, kneeDb = 500f).kneeDb, 0f)

        val hard = SoftKneeLimiter(thresholdDb = -6f, kneeDb = 0f)
        assertEquals(hard.thresholdDb, hard.kneeStartDb, 0f)
        assertEquals(hard.thresholdDb, hard.kneeTopDb, 0f)
        val ceiling = 10.0.pow(-6.0 / 20.0).toFloat()
        assertClose(ceiling, hard.ceilingLinear, 1e-6f)
        assertEquals(0.4f, hard.limit(0.4f), 0f)
        assertClose(ceiling, hard.limit(0.6f), 1e-6f, "hard limit above ceiling")
        assertClose(ceiling, hard.limit(1.5f), 1e-6f, "hard limit saturated")
        assertClose(-ceiling, hard.limit(-10f), 1e-6f, "hard limit negative saturated")

        val gentle = SoftKneeLimiter(thresholdDb = -3f, kneeDb = 6f)
        assertEquals(-6f, gentle.kneeStartDb, 1e-6f)
        assertEquals(0f, gentle.kneeTopDb, 1e-6f)
        assertClose(10.0.pow(-3.0 / 20.0).toFloat(), gentle.ceilingLinear, 1e-6f)
    }

    @Test
    fun engineLimiterProtectsOutputAfterEQBoost() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        val ceiling = engine.limiter.ceilingLinear
        val input = sine(62f, 0.5f, fs, 1.0f)
        val limited = input.copyOf()
        engine.processBlock(limited)
        assertTrue("output respects ceiling", peak(limited) <= ceiling + 1e-6f)
        assertTrue("limited output still has signal", peak(limited) > 0.6f)

        val unlimited = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        unlimited.limiterEnabled = false
        val raw = input.copyOf()
        unlimited.processBlock(raw)
        assertTrue("EQ boost alone exceeds limiter ceiling", peak(raw) > ceiling + 0.05f)
        assertTrue("hot samples were actually limited", peak(raw) > peak(limited) + 0.05f)

        val custom = ParametricEqEngine(fs, ParametricEqPreset.FLAT_REFERENCE)
        custom.limiter = SoftKneeLimiter(thresholdDb = -6f, kneeDb = 2f)
        val hot = sine(1000f, 1.0f, fs, 0.5f)
        custom.processBlock(hot)
        assertTrue("custom ceiling respected", peak(hot) <= custom.limiter.ceilingLinear + 1e-6f)
        assertTrue("custom ceiling is lower than default", custom.limiter.ceilingLinear < SoftKneeLimiter().ceilingLinear)
    }

    // ── NaN safety, sanitised settings and state recovery ───────────────────

    @Test
    fun nonFiniteInputSamplesBecomeSilenceAndNeverCorruptFilterState() {
        val flat = flatEngine()
        val simple = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 0.25f, Float.NEGATIVE_INFINITY, -0.5f)
        flat.processBlock(simple)
        assertArrayEquals(floatArrayOf(0f, 0f, 0.25f, 0f, -0.5f), simple, 0f)

        for (limiterOn in listOf(false, true)) {
            for (preset in listOf(
                ParametricEqPreset.GAMING_FOOTSTEPS,
                ParametricEqPreset.IMAX_SUB_PUNCH,
                ParametricEqPreset.VOICE_PRESENCE,
                ParametricEqPreset.BOSE_OPEN_EAR_COMP,
            )) {
                val engine = ParametricEqEngine(fs, preset)
                engine.limiterEnabled = limiterOn
                val dirty = FloatArray(4800) { i ->
                    when (i % 5) {
                        0 -> Float.NaN
                        1 -> Float.POSITIVE_INFINITY
                        2 -> Float.NEGATIVE_INFINITY
                        3 -> 1e38f
                        else -> (0.3 * sin(i * 0.05)).toFloat()
                    }
                }
                engine.processBlock(dirty)
                for (value in dirty) assertTrue("${preset.name} limiter=$limiterOn dirty output finite", value.isFinite())

                // Even without an explicit reset the next clean block must never emit NaN.
                val clean = sine(440f, 0.25f, fs, 0.1f)
                val afterDirty = clean.copyOf()
                engine.processBlock(afterDirty)
                for (value in afterDirty) assertTrue("${preset.name} limiter=$limiterOn no poisoned state", value.isFinite())

                // After reset the engine behaves exactly like a fresh instance.
                engine.reset()
                val recovered = clean.copyOf()
                engine.processBlock(recovered)
                val freshEngine = ParametricEqEngine(fs, preset)
                freshEngine.limiterEnabled = limiterOn
                val fresh = clean.copyOf()
                freshEngine.processBlock(fresh)
                assertArrayEquals("${preset.name} limiter=$limiterOn state recovery", fresh, recovered, 0f)
                assertTrue("${preset.name} recovered signal not silent", rms(recovered) > 0.0)
            }
        }
    }

    @Test
    fun engineSanitisesSampleRateTargetAndLoudnessLimits() {
        assertEquals(48000f, ParametricEqEngine(Float.NaN, ParametricEqPreset.FLAT_REFERENCE).sampleRateHz, 0f)
        assertEquals(
            ParametricEqEngine.MIN_SAMPLE_RATE_HZ,
            ParametricEqEngine(-100f, ParametricEqPreset.FLAT_REFERENCE).sampleRateHz,
            0f,
        )
        assertEquals(
            ParametricEqEngine.MAX_SAMPLE_RATE_HZ,
            ParametricEqEngine(1e9f, ParametricEqPreset.FLAT_REFERENCE).sampleRateHz,
            0f,
        )
        assertEquals(
            48000f,
            ParametricEqEngine(Float.POSITIVE_INFINITY, ParametricEqPreset.FLAT_REFERENCE).sampleRateHz,
            0f,
        )

        val engine = flatEngine()
        engine.targetLufs = Float.NaN
        assertEquals(LoudnessNormalizer.DEFAULT_TARGET_LUFS, engine.targetLufs, 0f)
        engine.targetLufs = -200f
        assertEquals(LoudnessNormalizer.MIN_TARGET_LUFS, engine.targetLufs, 0f)
        engine.targetLufs = 20f
        assertEquals(LoudnessNormalizer.MAX_TARGET_LUFS, engine.targetLufs, 0f)
        engine.targetLufs = Float.POSITIVE_INFINITY
        assertEquals(LoudnessNormalizer.DEFAULT_TARGET_LUFS, engine.targetLufs, 0f)

        engine.maxLoudnessBoostDb = Float.NaN
        assertEquals(LoudnessNormalizer.MAX_BOOST_DB, engine.maxLoudnessBoostDb, 0f)
        engine.maxLoudnessBoostDb = -5f
        assertEquals(0f, engine.maxLoudnessBoostDb, 0f)
        engine.maxLoudnessBoostDb = 999f
        assertEquals(LoudnessNormalizer.MAX_GAIN_LIMIT_DB, engine.maxLoudnessBoostDb, 0f)
        engine.maxLoudnessCutDb = Float.NEGATIVE_INFINITY
        assertEquals(LoudnessNormalizer.MAX_CUT_DB, engine.maxLoudnessCutDb, 0f)
        engine.maxLoudnessCutDb = -1f
        assertEquals(0f, engine.maxLoudnessCutDb, 0f)
        engine.maxLoudnessCutDb = 999f
        assertEquals(LoudnessNormalizer.MAX_GAIN_LIMIT_DB, engine.maxLoudnessCutDb, 0f)

        engine.sampleRateHz = Float.NaN
        assertEquals(ParametricEqEngine.DEFAULT_SAMPLE_RATE_HZ, engine.sampleRateHz, 0f)
    }

    @Test
    fun changingSampleRateRedesignsBandsForTheNewRate() {
        val engine = flatEngine()
        engine.setBandGainDb(5, 6f)
        engine.processBlock(sine(1000f, 0.3f, fs, 0.05f))
        engine.sampleRateHz = 44100f
        assertEquals(44100f, engine.sampleRateHz, 0f)
        assertClose(6.0, responseDb(engine, 1000f), 0.01, "1 kHz response at 44.1 kHz")
        assertTrue(engine.coefficients(5).isStable)

        // State was reset, so processing matches a fresh 44.1 kHz engine bit for bit.
        val fresh = flatEngine(44100f)
        fresh.setBandGainDb(5, 6f)
        val input = sine(1000f, 0.2f, 44100f, 0.2f)
        val fromChanged = input.copyOf()
        engine.processBlock(fromChanged)
        val fromFresh = input.copyOf()
        fresh.processBlock(fromFresh)
        assertArrayEquals(fromFresh, fromChanged, 0f)
        assertClose(6.0, steadyStateGainDb(fresh, 1000f, 44100f), 0.08, "measured gain at 44.1 kHz")

        // Setting the same rate again is a no-op and keeps filter state running.
        val continuous = flatEngine(44100f)
        continuous.setBandGainDb(5, 6f)
        val oneShot = flatEngine(44100f)
        oneShot.setBandGainDb(5, 6f)
        val signal = sine(440f, 0.25f, 44100f, 0.2f)
        val expected = signal.copyOf()
        oneShot.processBlock(expected)
        val actual = signal.copyOf()
        val half = actual.size / 2
        continuous.processBlock(actual, 0, half)
        continuous.sampleRateHz = 44100f
        continuous.processBlock(actual, half, actual.size - half)
        assertArrayEquals(expected, actual, 0f)
    }

    @Test
    fun resetClearsAllFilterState() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        engine.processBlock(sine(62f, 0.5f, fs, 0.3f))
        engine.reset()

        val probe = sine(997f, 0.2f, fs, 0.1f)
        val actual = probe.copyOf()
        engine.processBlock(actual)
        val freshEngine = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        val expected = probe.copyOf()
        freshEngine.processBlock(expected)
        assertArrayEquals(expected, actual, 0f)

        // Re-applying the active preset also resets filter state.
        engine.processBlock(sine(62f, 0.5f, fs, 0.3f))
        engine.setPreset(ParametricEqPreset.IMAX_SUB_PUNCH)
        val afterReload = probe.copyOf()
        engine.processBlock(afterReload)
        assertArrayEquals(expected, afterReload, 0f)
    }

    // ── BS.1770 loudness and LUFS target gain ───────────────────────────────

    @Test
    fun integratedLufsMatchesBs1770CalibrationTone() {
        val fullScale = LoudnessNormalizer.integratedLufs(sine(997f, 1f, fs, 2f), fs)
        assertClose(-3.01, fullScale.toDouble(), 0.1, "997 Hz full-scale mono")

        val minusTwenty = LoudnessNormalizer.integratedLufs(sine(997f, 0.1f, fs, 2f), fs)
        assertClose(-23.01, minusTwenty.toDouble(), 0.1, "997 Hz at -20 dBFS")

        val half = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, fs, 2f), fs)
        assertClose(-9.03, half.toDouble(), 0.1, "997 Hz at -6 dBFS")
    }

    @Test
    fun integratedLufsScalesTwentyDbPerAmplitudeDecade() {
        val a = LoudnessNormalizer.integratedLufs(sine(1000f, 0.8f, fs, 2f), fs)
        val b = LoudnessNormalizer.integratedLufs(sine(1000f, 0.08f, fs, 2f), fs)
        val c = LoudnessNormalizer.integratedLufs(sine(1000f, 0.008f, fs, 2f), fs)
        assertClose(-20.0, (b - a).toDouble(), 0.02, "0.8 -> 0.08")
        assertClose(-20.0, (c - b).toDouble(), 0.02, "0.08 -> 0.008")
        assertClose(-40.0, (c - a).toDouble(), 0.03, "0.8 -> 0.008")
    }

    @Test
    fun integratedLufsIsSilentForZerosAndGatesOutQuietMaterial() {
        assertEquals(Float.NEGATIVE_INFINITY, LoudnessNormalizer.integratedLufs(FloatArray(96000), fs), 0f)
        assertEquals(Float.NEGATIVE_INFINITY, LoudnessNormalizer.integratedLufs(FloatArray(0), fs), 0f)

        // About -83 LUFS, below the -70 LUFS absolute gate.
        val quiet = sine(1000f, 0.0001f, fs, 2f)
        assertEquals(Float.NEGATIVE_INFINITY, LoudnessNormalizer.integratedLufs(quiet, fs), 0f)

        val nonFinite = FloatArray(4800) { i -> if (i % 2 == 0) Float.NaN else Float.POSITIVE_INFINITY }
        assertEquals(Float.NEGATIVE_INFINITY, LoudnessNormalizer.integratedLufs(nonFinite, fs), 0f)
    }

    @Test
    fun integratedLufsIgnoresAQuietTailAfterLoudProgram() {
        val loudOnly = sine(1000f, 0.5f, fs, 3f)
        val combined = FloatArray(4 * 48000)
        loudOnly.copyInto(combined, destinationOffset = 0)
        for (i in 3 * 48000 until combined.size) {
            combined[i] = (0.0001 * sin(2.0 * PI * 1000.0 * i / 48000.0)).toFloat()
        }
        val loudLufs = LoudnessNormalizer.integratedLufs(loudOnly, fs)
        val combinedLufs = LoudnessNormalizer.integratedLufs(combined, fs)
        assertTrue(combinedLufs.isFinite())
        assertTrue("combined $combinedLufs should not exceed loud-only $loudLufs", combinedLufs <= loudLufs)
        assertClose(loudLufs.toDouble(), combinedLufs.toDouble(), 0.5, "quiet tail gated out")
    }

    @Test
    fun integratedLufsMeasuresShortClipsUngated() {
        val long = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, fs, 2f), fs)
        val short = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, fs, 0.05f), fs)
        assertTrue(short.isFinite())
        assertClose(long.toDouble(), short.toDouble(), 0.1, "0.05 s clip vs 2 s clip")

        // Offset / length select a sub-range.
        val tone = sine(997f, 0.5f, fs, 0.05f)
        val padded = FloatArray(5000)
        tone.copyInto(padded, destinationOffset = 1000)
        val subRange = LoudnessNormalizer.integratedLufs(padded, fs, 1000, tone.size)
        assertClose(long.toDouble(), subRange.toDouble(), 0.1, "sub-range measure")
    }

    @Test
    fun integratedLufsIsSampleRateIndependent() {
        val at48 = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, 48000f, 2f), 48000f)
        val at441 = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, 44100f, 2f), 44100f)
        val at96 = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, 96000f, 2f), 96000f)
        assertClose(at48.toDouble(), at441.toDouble(), 0.05, "44.1 kHz")
        assertClose(at48.toDouble(), at96.toDouble(), 0.05, "96 kHz")

        // Non-finite sample rates fall back to 48 kHz; out-of-range rates clamp.
        val fallback = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, 48000f, 2f), Float.NaN)
        assertClose(at48.toDouble(), fallback.toDouble(), 0.05, "NaN sample rate")
        val clampedLow = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, 8000f, 2f), 500f)
        val at8k = LoudnessNormalizer.integratedLufs(sine(997f, 0.5f, 8000f, 2f), 8000f)
        assertClose(at8k.toDouble(), clampedLow.toDouble(), 0.01, "sample rate clamped to 8 kHz")
    }

    @Test
    fun targetGainComputesClampedLinearGainAndHandlesNonFiniteLoudness() {
        assertClose(10.0.pow(8.0 / 20.0).toFloat(), LoudnessNormalizer.gainForTarget(-24f, -16f), 1e-5f, "+8 dB")
        assertClose(10.0.pow(-6.0 / 20.0).toFloat(), LoudnessNormalizer.gainForTarget(-10f, -16f), 1e-5f, "-6 dB")
        assertClose(8f, LoudnessNormalizer.gainDbForTarget(-24f, -16f), 1e-5f)
        assertClose(-6f, LoudnessNormalizer.gainDbForTarget(-10f, -16f), 1e-5f)

        // Default target is -16 LUFS.
        assertEquals(LoudnessNormalizer.gainForTarget(-20f, -16f), LoudnessNormalizer.gainForTarget(-20f), 0f)

        // Boost / cut limits are honoured.
        assertClose(10.0.pow(3.0 / 20.0).toFloat(), LoudnessNormalizer.gainForTarget(-24f, -16f, maxBoostDb = 3f), 1e-5f)
        assertClose(10.0.pow(-2.0 / 20.0).toFloat(), LoudnessNormalizer.gainForTarget(-10f, -16f, maxCutDb = 2f), 1e-5f)
        assertClose(3f, LoudnessNormalizer.gainDbForTarget(-24f, -16f, maxBoostDb = 3f), 1e-5f)
        assertClose(-2f, LoudnessNormalizer.gainDbForTarget(-10f, -16f, maxCutDb = 2f), 1e-5f)
        // Negative limits clamp to 0 dB of correction; absurd limits clamp to 24 dB.
        assertClose(1f, LoudnessNormalizer.gainForTarget(-24f, -16f, maxBoostDb = -5f), 1e-6f)
        assertClose(10.0.pow(24.0 / 20.0).toFloat(), LoudnessNormalizer.gainForTarget(-80f, -16f, maxBoostDb = 100f), 1e-4f)
        // 0 dBFS material only needs -16 dB to hit -16 LUFS, inside the 24 dB limit cap.
        assertClose(10.0.pow(-16.0 / 20.0).toFloat(), LoudnessNormalizer.gainForTarget(0f, -16f, maxCutDb = 100f), 1e-4f)

        // Non-finite loudness values or limits mean "no correction".
        assertEquals(1f, LoudnessNormalizer.gainForTarget(Float.NEGATIVE_INFINITY, -16f), 0f)
        assertEquals(1f, LoudnessNormalizer.gainForTarget(Float.NaN, -16f), 0f)
        assertEquals(1f, LoudnessNormalizer.gainForTarget(-20f, Float.NaN), 0f)
        assertEquals(1f, LoudnessNormalizer.gainForTarget(-20f, Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, LoudnessNormalizer.gainDbForTarget(Float.NEGATIVE_INFINITY, -16f), 0f)
        assertEquals(0f, LoudnessNormalizer.gainDbForTarget(Float.NaN, -16f), 0f)
        val nanLimitsGain = LoudnessNormalizer.gainForTarget(-24f, -16f, maxBoostDb = Float.NaN, maxCutDb = Float.NaN)
        assertClose(10.0.pow(8.0 / 20.0).toFloat(), nanLimitsGain, 1e-5f, "NaN limits fall back to defaults")
    }

    @Test
    fun processBlockNormalizedBringsQuietProgramToTargetLufs() {
        val engine = flatEngine()
        engine.targetLufs = -16f
        engine.maxLoudnessBoostDb = 24f
        val input = sine(997f, 0.05f, fs, 1.5f)
        val before = engine.measureLufs(input)
        assertTrue("unexpected input loudness $before", before < -25f && before > -35f)
        // The quiet tone needs more than 12 dB (the default boost limit), so 24 dB is allowed above.
        assertTrue("tone should need more than the default boost", -16f - before > 12f)
        val expectedGain = LoudnessNormalizer.gainForTarget(before, -16f, 24f, 12f)
        assertClose(expectedGain, engine.loudnessGainFor(input), 1e-6f)

        val buffer = input.copyOf()
        val applied = engine.processBlockNormalized(buffer)
        assertClose(expectedGain, applied, 1e-6f, "returned gain")
        val after = engine.measureLufs(buffer)
        assertClose(-16.0, after.toDouble(), 0.05, "normalised loudness")
        for (value in buffer) assertTrue(value.isFinite())
    }

    @Test
    fun processBlockNormalizedAppliesEqBeforeMeasuringAndLimiterAfterGain() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.GAMING_FOOTSTEPS)
        engine.targetLufs = -14f
        engine.maxLoudnessBoostDb = 24f
        engine.maxLoudnessCutDb = 24f
        val input = sine(250f, 0.06f, fs, 1.5f)

        val probe = ParametricEqEngine(fs, ParametricEqPreset.GAMING_FOOTSTEPS)
        probe.limiterEnabled = false
        val probeBuffer = input.copyOf()
        probe.processBlock(probeBuffer)
        val postEqLufs = probe.measureLufs(probeBuffer)
        val expectedGain = LoudnessNormalizer.gainForTarget(postEqLufs, -14f, 24f, 24f)

        val buffer = input.copyOf()
        val applied = engine.processBlockNormalized(buffer)
        assertClose(expectedGain, applied, 1e-5f, "gain measured on post-EQ signal")
        for (value in buffer) assertTrue(value.isFinite())
        assertTrue(peak(buffer) <= engine.limiter.ceilingLinear + 1e-6f)
        val after = engine.measureLufs(buffer)
        assertClose(-14.0, after.toDouble(), 0.35, "post-EQ loudness target")
    }

    @Test
    fun processBlockNormalizedRespectsBoostLimitAndLimiterCeiling() {
        val engine = flatEngine()
        engine.limiterEnabled = true
        engine.limiter = SoftKneeLimiter(thresholdDb = -9f, kneeDb = 4f)
        engine.targetLufs = -5f
        engine.maxLoudnessBoostDb = 12f
        val input = sine(997f, 0.2f, fs, 1.5f)
        val before = engine.measureLufs(input)
        assertTrue("expected more than 12 dB of missing loudness, got ${-5f - before}", -5f - before > 12f)

        val buffer = input.copyOf()
        val applied = engine.processBlockNormalized(buffer)
        assertClose(10.0.pow(12.0 / 20.0).toFloat(), applied, 1e-5f, "boost clamped to +12 dB")
        for (value in buffer) assertTrue(value.isFinite())
        val ceiling = engine.limiter.ceilingLinear
        assertTrue("limited peak ${peak(buffer)} <= $ceiling", peak(buffer) <= ceiling + 1e-6f)
        assertClose(ceiling, peak(buffer), 1e-5f, "limiter pins the boosted tone to the ceiling")
        assertTrue("without the limiter the boosted tone would exceed the ceiling", 0.2f * applied > ceiling + 0.1f)

        val cut = flatEngine()
        cut.targetLufs = -30f
        cut.maxLoudnessCutDb = 12f
        val hot = sine(997f, 0.8f, fs, 1.5f)
        val hotBefore = cut.measureLufs(hot)
        val cutGain = cut.processBlockNormalized(hot)
        assertClose(10.0.pow(-12.0 / 20.0).toFloat(), cutGain, 1e-5f, "cut clamped to -12 dB")
        assertClose(
            (hotBefore - 12f).toDouble(),
            cut.measureLufs(hot).toDouble(),
            0.1,
            "attenuated loudness equals input loudness minus the clamped 12 dB cut",
        )
    }

    @Test
    fun processBlockNormalizedLeavesSilenceAtUnityAndSanitisesHostileBuffers() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.BOSE_OPEN_EAR_COMP)
        val silence = FloatArray(4800)
        assertEquals(1f, engine.processBlockNormalized(silence), 0f)
        assertTrue(silence.all { it == 0f })

        val hostile = FloatArray(4800) { i ->
            when (i % 3) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                else -> Float.NEGATIVE_INFINITY
            }
        }
        assertEquals(1f, engine.processBlockNormalized(hostile), 0f)
        assertTrue(hostile.all { it == 0f })
    }

    @Test
    fun fullChainNormalisesAndLimitsLoudProgram() {
        val engine = ParametricEqEngine(fs, ParametricEqPreset.IMAX_SUB_PUNCH)
        engine.targetLufs = -16f
        engine.maxLoudnessBoostDb = 12f
        engine.maxLoudnessCutDb = 12f
        val buffer = sine(62f, 0.9f, fs, 1.5f)
        val gain = engine.processBlockNormalized(buffer)
        assertTrue(gain.isFinite())
        assertTrue(gain <= 1f)
        for (value in buffer) assertTrue(value.isFinite())
        assertTrue(peak(buffer) <= engine.limiter.ceilingLinear + 1e-6f)
        assertTrue("signal survived the chain", rms(buffer) > 0.1)
    }
}
