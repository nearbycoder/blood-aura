package com.bloodaura.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class GamingMicNoiseGateTest {

    private val fs = 48_000f

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun assertClose(
        expected: Double,
        actual: Double,
        tolerance: Double = 1e-4,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun assertClose(
        expected: Float,
        actual: Float,
        tolerance: Float = 1e-4f,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun sineAmplitude(
        amplitude: Float,
        frequencyHz: Float = 1_000f,
        durationSeconds: Float = 1f,
        sampleRateHz: Float = fs,
        phaseRadians: Float = 0f,
    ): FloatArray {
        val count = (sampleRateHz * durationSeconds).toInt()
        return FloatArray(count) { i ->
            val angle = 2.0 * PI * frequencyHz.toDouble() * i.toDouble() / sampleRateHz.toDouble() +
                phaseRadians.toDouble()
            (amplitude.toDouble() * sin(angle)).toFloat()
        }
    }

    /** Generates a tone whose RMS level is [levelDbfs] dBFS. */
    private fun sineDbfs(
        levelDbfs: Float,
        frequencyHz: Float = 1_000f,
        durationSeconds: Float = 1f,
        sampleRateHz: Float = fs,
    ): FloatArray {
        val amplitude = (sqrt(2.0) * 10.0.pow(levelDbfs.toDouble() / 20.0)).toFloat()
        return sineAmplitude(amplitude, frequencyHz, durationSeconds, sampleRateHz)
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

    private fun rmsDb(buffer: FloatArray, from: Int = 0, to: Int = buffer.size): Double =
        20.0 * log10(rms(buffer, from, to))

    private fun peak(buffer: FloatArray, from: Int = 0, to: Int = buffer.size): Float {
        var max = 0f
        for (i in from until to) {
            val magnitude = abs(buffer[i])
            if (magnitude > max) max = magnitude
        }
        return max
    }

    private fun allFinite(buffer: FloatArray): Boolean = buffer.all { it.isFinite() }

    // ── Beamformer helpers ──────────────────────────────────────────────────

    /**
     * Builds the four microphone signals for a far-field plane wave arriving
     * from ([sourceAzimuthDeg], [sourceElevationDeg]).
     */
    private fun planeWaveInputs(
        count: Int,
        frequencyHz: Float,
        amplitude: Float,
        sampleRateHz: Float,
        sourceAzimuthDeg: Float,
        sourceElevationDeg: Float,
    ): Array<FloatArray> {
        val azRad = sourceAzimuthDeg.toDouble() * PI / 180.0
        val elRad = sourceElevationDeg.toDouble() * PI / 180.0
        val ux = cos(elRad) * sin(azRad)
        val uy = sin(elRad)
        val uz = cos(elRad) * cos(azRad)
        val positions = QuadMicBeamformer.DEFAULT_MIC_POSITIONS
        val channels = Array(4) { FloatArray(count) }
        for (channel in 0 until 4) {
            val p = positions[channel]
            val projection = p.xMeters * ux + p.yMeters * uy + p.zMeters * uz
            // A capsule closer to the source receives the wave earlier.
            val arrivalOffsetSamples = -(projection / 343.0) * sampleRateHz.toDouble()
            val channelBuffer = channels[channel]
            for (i in 0 until count) {
                val phase = 2.0 * PI * frequencyHz.toDouble() *
                    (i.toDouble() - arrivalOffsetSamples) / sampleRateHz.toDouble()
                channelBuffer[i] = (amplitude.toDouble() * sin(phase)).toFloat()
            }
        }
        return channels
    }

    private fun measuredBeamGainDb(
        frequencyHz: Float,
        sourceAzimuthDeg: Float,
        sourceElevationDeg: Float,
        steerAzimuthDeg: Float = QuadMicBeamformer.DEFAULT_MOUTH_AZIMUTH_DEGREES,
        steerElevationDeg: Float = QuadMicBeamformer.DEFAULT_MOUTH_ELEVATION_DEGREES,
        sampleRateHz: Float = fs,
    ): Double {
        val count = (sampleRateHz * 0.1f).toInt()
        val beamformer = QuadMicBeamformer(
            sampleRateHz = sampleRateHz,
            azimuthDegrees = steerAzimuthDeg,
            elevationDegrees = steerElevationDeg,
        )
        val inputs = planeWaveInputs(
            count,
            frequencyHz,
            1f,
            sampleRateHz,
            sourceAzimuthDeg,
            sourceElevationDeg,
        )
        val output = FloatArray(count)
        beamformer.processBlock(inputs, output)
        val skip = count / 2
        return rmsDb(output, skip, count) - rmsDb(inputs[0], skip, count)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  QuadMicBeamformer
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun beamformerDefaultsMatchAuraGeometryAndEqualWeights() {
        val beamformer = QuadMicBeamformer()
        assertEquals(48_000f, beamformer.sampleRateHz, 0f)
        assertEquals(72, beamformer.maxDelaySamples)
        assertEquals(0f, beamformer.azimuthDegrees, 0f)
        assertEquals(-25f, beamformer.elevationDegrees, 0f)
        assertEquals(4, beamformer.micPositions.size)
        assertEquals(4, QuadMicBeamformer.MIC_COUNT)

        val weights = beamformer.steeringWeights
        assertEquals(4, weights.size)
        assertClose(1.0, weights.sumOf { it.toDouble() }, 1e-5)
        for (weight in weights) assertClose(0.25f, weight, 1e-6f)

        val delays = beamformer.delaysSamples
        assertEquals(4, delays.size)
        for (delay in delays) {
            assertTrue(delay.isFinite())
            assertTrue(delay >= 0f && delay <= beamformer.maxDelaySamples.toFloat())
        }
        assertClose(0f, delays.min(), 1e-5f, "nearest capsule should have zero relative delay")
        assertTrue("some capsules must be delayed", delays.max() > 0.5f)
    }

    @Test
    fun beamformerRejectsInvalidConstructionParameters() {
        assertThrows(IllegalArgumentException::class.java) { QuadMicBeamformer(sampleRateHz = 0f) }
        assertThrows(IllegalArgumentException::class.java) { QuadMicBeamformer(sampleRateHz = -48_000f) }
        assertThrows(IllegalArgumentException::class.java) { QuadMicBeamformer(sampleRateHz = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { QuadMicBeamformer(sampleRateHz = 4_000f) }
        assertThrows(IllegalArgumentException::class.java) { QuadMicBeamformer(maxDelaySamples = 3) }
        assertThrows(IllegalArgumentException::class.java) { QuadMicBeamformer(maxDelaySamples = 2_000) }
        assertThrows(IllegalArgumentException::class.java) {
            QuadMicBeamformer(azimuthDegrees = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuadMicBeamformer(elevationDegrees = Float.POSITIVE_INFINITY)
        }
    }

    @Test
    fun beamformerValidatesSteeringWeights() {
        val beamformer = QuadMicBeamformer()
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setSteeringWeights(floatArrayOf(1f, 1f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setSteeringWeights(floatArrayOf(1f, -0.5f, 0f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setSteeringWeights(floatArrayOf(0f, 0f, 0f, 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setSteeringWeights(floatArrayOf(1f, Float.NaN, 0f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuadMicBeamformer(steeringWeights = floatArrayOf(1f, 2f, 3f, 4f, 5f))
        }
        // Invalid attempts must not corrupt the previous weights.
        beamformer.setSteeringWeights(floatArrayOf(1f, 3f, 0f, 0f))
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setSteeringWeights(floatArrayOf(-1f, 0f, 0f, 0f))
        }
        val weights = beamformer.steeringWeights
        assertClose(0.25f, weights[0], 1e-6f)
        assertClose(0.75f, weights[1], 1e-6f)
        assertClose(0f, weights[2], 0f)
        assertClose(0f, weights[3], 0f)
    }

    @Test
    fun beamformerSteeringWeightsGetterReturnsDefensiveCopy() {
        val beamformer = QuadMicBeamformer()
        val copy = beamformer.steeringWeights
        copy[0] = 99f
        assertClose(0.25f, beamformer.steeringWeights[0], 1e-6f)
        val delays = beamformer.delaysSamples
        delays[0] = 999f
        assertTrue(beamformer.delaysSamples[0] <= beamformer.maxDelaySamples.toFloat())
    }

    @Test
    fun beamformerIntegerDelayWeightedSumIsExact() {
        val beamformer = QuadMicBeamformer(
            sampleRateHz = fs,
            steeringWeights = floatArrayOf(1f, 3f, 0f, 0f),
        )
        beamformer.setDelaysSamples(floatArrayOf(0f, 0f, 0f, 0f))

        val mic0 = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f)
        val mic1 = floatArrayOf(10f, 20f, 30f, 40f, 50f, 60f)
        val zeros = FloatArray(6)
        val inputs = arrayOf(mic0, mic1, zeros, zeros)
        val output = FloatArray(6)
        beamformer.processBlock(inputs, output)

        // Two-sample causal baseline, then 0.25 * mic0 + 0.75 * mic1.
        assertClose(0f, output[0], 0f)
        assertClose(0f, output[1], 0f)
        assertClose(7.75f, output[2], 1e-5f)
        assertClose(15.5f, output[3], 1e-5f)
        assertClose(23.25f, output[4], 1e-5f)
        assertClose(31.0f, output[5], 1e-5f)
    }

    @Test
    fun beamformerFractionalDelayLineMatchesIdealInterpolation() {
        val beamformer = QuadMicBeamformer(
            sampleRateHz = fs,
            steeringWeights = floatArrayOf(1f, 0f, 0f, 0f),
        )
        beamformer.setDelaysSamples(floatArrayOf(0.5f, 0f, 0f, 0f))

        val count = 1_200
        val frequency = 1_000.0
        val mic0 = FloatArray(count) { i ->
            sin(2.0 * PI * frequency * i.toDouble() / fs.toDouble()).toFloat()
        }
        val silent = FloatArray(count)
        val output = FloatArray(count)
        beamformer.processBlock(arrayOf(mic0, silent, silent, silent), output)

        var maxError = 0.0
        for (i in 200 until count) {
            // Total delay = configured 0.5 sample + 2-sample causal baseline.
            val expected = sin(2.0 * PI * frequency * (i - 2.5) / fs.toDouble())
            val error = abs(expected - output[i].toDouble())
            if (error > maxError) maxError = error
        }
        assertTrue("cubic Lagrange fractional delay max error was $maxError", maxError < 5e-3)
    }

    @Test
    fun beamformerValidatesExplicitDelays() {
        val beamformer = QuadMicBeamformer()
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setDelaysSamples(floatArrayOf(0f, 0f, 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setDelaysSamples(floatArrayOf(0f, -1f, 0f, 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setDelaysSamples(floatArrayOf(0f, 0f, Float.NaN, 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.setDelaysSamples(
                floatArrayOf(0f, 0f, beamformer.maxDelaySamples + 1f, 0f),
            )
        }
        beamformer.setDelaysSamples(floatArrayOf(1f, 2f, 3f, 4f))
        assertEquals(listOf(1f, 2f, 3f, 4f), beamformer.delaysSamples.toList())
    }

    @Test
    fun beamformerSteerTowardSymmetricGeometryAndDirectionChange() {
        val beamformer = QuadMicBeamformer()
        beamformer.steerToward(0f, 0f)
        assertEquals(0f, beamformer.azimuthDegrees, 0f)
        assertEquals(0f, beamformer.elevationDegrees, 0f)
        val front = beamformer.delaysSamples
        assertClose(front[0], front[2], 1e-5f, "left/right front capsules are symmetric")
        assertClose(front[1], front[3], 1e-5f, "left/right rear capsules are symmetric")
        assertTrue("front capsules sit closer to a source ahead", front[0] > front[1])

        beamformer.steerToward(90f, 0f)
        assertEquals(90f, beamformer.azimuthDegrees, 0f)
        val right = beamformer.delaysSamples
        assertTrue("right-side source delays right capsules more", right[2] > right[0])
        assertTrue("right-side source delays right capsules more", right[3] > right[1])
        assertClose(0f, right.min(), 1e-4f)
        for (delay in right) assertTrue(delay <= beamformer.maxDelaySamples.toFloat())

        assertThrows(IllegalArgumentException::class.java) { beamformer.steerToward(Float.NaN, 0f) }
        assertThrows(IllegalArgumentException::class.java) { beamformer.steerToward(0f, Float.NaN) }
    }

    @Test
    fun beamformerOnAxisGainIsUnityForSpeechBandTones() {
        val gains = listOf(1_000f, 2_000f, 4_000f).map { frequencyHz ->
            measuredBeamGainDb(frequencyHz, 0f, -25f)
        }
        for ((index, gain) in gains.withIndex()) {
            val expected = listOf(1_000f, 2_000f, 4_000f)[index]
            assertClose(0.0, gain, 0.6, "on-axis gain at ${expected}Hz")
        }
    }

    @Test
    fun beamformerAttenuatesSideAndRearSources() {
        val side1k = measuredBeamGainDb(1_000f, 90f, 0f)
        val rear1k = measuredBeamGainDb(1_000f, 180f, 0f)
        val side4k = measuredBeamGainDb(4_000f, 90f, 0f)
        val rear4k = measuredBeamGainDb(4_000f, 180f, 0f)
        assertTrue("side source at 1 kHz should be attenuated, was $side1k dB", side1k < -8.0)
        assertTrue("rear source at 1 kHz should be attenuated, was $rear1k dB", rear1k < -4.0)
        assertTrue("side source at 4 kHz should be attenuated, was $side4k dB", side4k < -8.0)
        assertTrue("rear source at 4 kHz should be attenuated, was $rear4k dB", rear4k < -5.0)
    }

    @Test
    fun beamformerSteeringAwayFromSourceReducesGain() {
        val towardMouth = measuredBeamGainDb(2_000f, 0f, -25f)
        val steeredAway = measuredBeamGainDb(
            frequencyHz = 2_000f,
            sourceAzimuthDeg = 0f,
            sourceElevationDeg = -25f,
            steerAzimuthDeg = 90f,
            steerElevationDeg = 0f,
        )
        assertTrue("expected steering away to attenuate, toward=$towardMouth away=$steeredAway",
            steeredAway < towardMouth - 5.0)
    }

    @Test
    fun beamformerProcessSampleMatchesProcessBlock() {
        val count = 512
        val inputs = planeWaveInputs(count, 1_500f, 0.4f, fs, 20f, -15f)
        val blockOut = FloatArray(count)
        val blockBeamformer = QuadMicBeamformer(azimuthDegrees = 10f, elevationDegrees = -20f)
        blockBeamformer.processBlock(inputs, blockOut)

        val sampleBeamformer = QuadMicBeamformer(azimuthDegrees = 10f, elevationDegrees = -20f)
        val sampleOut = FloatArray(count) { i ->
            sampleBeamformer.processSample(inputs[0][i], inputs[1][i], inputs[2][i], inputs[3][i])
        }
        for (i in 0 until count) {
            assertClose(blockOut[i], sampleOut[i], 1e-6f, "sample mismatch at $i")
        }
    }

    @Test
    fun beamformerSupportsInPlaceOutputAliasingFirstInputChannel() {
        val count = 512
        val original = planeWaveInputs(count, 1_000f, 0.3f, fs, 0f, -25f)
        val reference = FloatArray(count)
        QuadMicBeamformer().processBlock(original, reference)

        val aliasedInputs = planeWaveInputs(count, 1_000f, 0.3f, fs, 0f, -25f)
        val aliasedBeamformer = QuadMicBeamformer()
        aliasedBeamformer.processBlock(aliasedInputs, aliasedInputs[0])
        for (i in 0 until count) {
            assertClose(reference[i], aliasedInputs[0][i], 1e-6f, "alias mismatch at $i")
        }
    }

    @Test
    fun beamformerValidatesBlockRangesAndChannelCount() {
        val beamformer = QuadMicBeamformer()
        val stereo = arrayOf(FloatArray(8), FloatArray(8))
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.processBlock(stereo, FloatArray(8))
        }
        val inputs = Array(4) { FloatArray(8) }
        val output = FloatArray(8)
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.processBlock(inputs, output, offset = -1, length = 4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.processBlock(inputs, output, offset = 0, length = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.processBlock(inputs, output, offset = 6, length = 4)
        }
        val shortInputs = arrayOf(FloatArray(8), FloatArray(4), FloatArray(8), FloatArray(8))
        assertThrows(IllegalArgumentException::class.java) {
            beamformer.processBlock(shortInputs, output, offset = 0, length = 8)
        }
        // Zero-length processing is a no-op.
        beamformer.processBlock(inputs, output, offset = 8, length = 0)
        assertTrue(output.all { it == 0f })
    }

    @Test
    fun beamformerResetClearsDelayLineHistoryAndSanitizesNonFiniteInputs() {
        val beamformer = QuadMicBeamformer(
            steeringWeights = floatArrayOf(1f, 0f, 0f, 0f),
        )
        beamformer.setDelaysSamples(floatArrayOf(0f, 0f, 0f, 0f))
        val inputs = arrayOf(
            floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f),
            FloatArray(6),
            FloatArray(6),
            FloatArray(6),
        )
        val output = FloatArray(6)
        beamformer.processBlock(inputs, output)
        assertEquals(4f, output[5], 1e-5f)

        beamformer.reset()
        // Steering/delay configuration survives reset; history does not.
        assertEquals(listOf(0f, 0f, 0f, 0f), beamformer.delaysSamples.toList())
        val quietInputs = Array(4) { FloatArray(8) }
        val quietOutput = FloatArray(8) { 9f }
        beamformer.processBlock(quietInputs, quietOutput)
        assertTrue(quietOutput.all { it == 0f })

        val dirty = arrayOf(
            floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 1f, Float.NEGATIVE_INFINITY, 2f, Float.NaN),
            FloatArray(6),
            FloatArray(6),
            FloatArray(6),
        )
        val dirtyOut = FloatArray(6)
        beamformer.processBlock(dirty, dirtyOut)
        assertTrue(allFinite(dirtyOut))
        // Sanitized input: [0, 0, 1, 0, 2, 0] delayed by two baseline samples.
        assertEquals(0f, dirtyOut[0], 0f)
        assertEquals(0f, dirtyOut[1], 0f)
        assertEquals(0f, dirtyOut[2], 0f)
        assertEquals(0f, dirtyOut[3], 0f)
        assertEquals(1f, dirtyOut[4], 1e-5f)
        assertEquals(0f, dirtyOut[5], 0f)
    }

    private fun threadAllocatedBytesReader(): (() -> Long)? = runCatching {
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

    @Test
    fun beamformerProcessBlockDoesNotAllocate() {
        val beamformer = QuadMicBeamformer()
        val inputs = planeWaveInputs(256, 1_000f, 0.3f, fs, 0f, -25f)
        val output = FloatArray(256)
        val readAllocatedBytes = threadAllocatedBytesReader() ?: return

        repeat(12) { beamformer.processBlock(inputs, output) }
        val before = readAllocatedBytes()
        var checksum = 0f
        repeat(500) { beamformer.processBlock(inputs, output) }
        checksum += output[0]
        val after = readAllocatedBytes()
        assertTrue("checksum finite", checksum.isFinite())
        assertTrue("beamformer allocated ${after - before} bytes", after - before < 1024L)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  AdaptiveVoiceNoiseGate — configuration & validation
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun gateConfigDefaultsMatchSpecification() {
        val config = VoiceNoiseGateConfig()
        assertEquals(48_000f, config.sampleRateHz, 0f)
        assertEquals(-38f, config.openThresholdDb, 0f)
        assertEquals(-44f, config.closeThresholdDb, 0f)
        assertEquals(3f, config.attackMs, 0f)
        assertEquals(180f, config.holdMs, 0f)
        assertEquals(120f, config.releaseMs, 0f)
        assertEquals(85f, config.highPassCutoffHz, 0f)
        assertEquals(-1f, config.limiterCeilingDb, 0f)
        assertEquals(250f, config.pttReleaseTailMs, 0f)
        assertEquals(5f, config.declickMs, 0f)

        val gate = AdaptiveVoiceNoiseGate()
        assertEquals(MicTransmitMode.OPEN_MIC_GATED, gate.mode)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
        assertFalse(gate.speakingActive)
        assertEquals(-38f, gate.effectiveOpenThresholdDb, 1e-4f)
        assertEquals(-44f, gate.effectiveCloseThresholdDb, 1e-4f)
        assertEquals(-60f, gate.noiseFloorDb, 1e-4f)
        assertEquals(0f, gate.gateGainLinear, 0f)
    }

    @Test
    fun gateRejectsInvalidConfigs() {
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(sampleRateHz = 4_000f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(openThresholdDb = -44f, closeThresholdDb = -38f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(openThresholdDb = -40f, closeThresholdDb = -40f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(openThresholdDb = 1f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(attackMs = 0f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(holdMs = -1f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(releaseMs = 0f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(highPassCutoffHz = 10f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(highPassCutoffHz = 30_000f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(limiterCeilingDb = 3f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(initialNoiseFloorDb = -10f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(pttReleaseTailMs = -5f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(declickMs = 0f) }
        assertThrows(IllegalArgumentException::class.java) { VoiceNoiseGateConfig(detectorSmoothingMs = 0f) }
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Gate hysteresis, timing & envelope
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun silenceStaysClosedWithExactZeroOutput() {
        val gate = AdaptiveVoiceNoiseGate()
        val buffer = FloatArray(4_800)
        gate.processBlock(buffer)
        assertTrue(buffer.all { it == 0f })
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
        assertEquals(0f, gate.gateGainLinear, 0f)
        assertFalse(gate.speakingActive)
        assertEquals(AdaptiveVoiceNoiseGate.DB_FLOOR, gate.inputRmsDb, 0f)
        assertEquals(AdaptiveVoiceNoiseGate.DB_FLOOR, gate.outputRmsDb, 0f)
    }

    @Test
    fun closedGateStaysClosedJustBelowOpenThresholdEvenAboveCloseThreshold() {
        val gate = AdaptiveVoiceNoiseGate()
        // -41 dBFS sits between close (-44) and open (-38): hysteresis must keep a closed gate shut.
        val tone = sineDbfs(-41f, 1_000f, 0.25f)
        gate.processBlock(tone)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
        assertEquals(0f, gate.gateGainLinear, 0f)
        assertFalse(gate.speakingActive)
        assertTrue(tone.all { it == 0f })
    }

    @Test
    fun gateOpensAboveOpenThreshold() {
        val gate = AdaptiveVoiceNoiseGate()
        val tone = sineDbfs(-12f, 1_000f, 0.05f)
        gate.processBlock(tone)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        assertEquals(1f, gate.gateGainLinear, 1e-5f)
        assertTrue(gate.speakingActive)
        assertTrue(gate.outputRmsDb > -15f)
    }

    @Test
    fun gateAttackRampsLinearlyOverConfiguredAttackTime() {
        val gate = AdaptiveVoiceNoiseGate()
        val tone = sineDbfs(-12f, 1_000f, 0.02f)
        var attackStart = -1
        var openAt = -1
        var gainAtHalf = -1f
        for (i in tone.indices) {
            gate.processSample(tone[i])
            if (attackStart < 0 && gate.gateState == VoiceGateState.ATTACK) attackStart = i
            if (attackStart >= 0 && openAt < 0 && i == attackStart + 72) gainAtHalf = gate.gateGainLinear
            if (openAt < 0 && gate.gateState == VoiceGateState.OPEN) openAt = i
        }
        assertTrue("gate never entered ATTACK", attackStart >= 0)
        assertTrue("gate never reached OPEN", openAt > attackStart)
        val expectedAttackSamples = 144 // 3 ms @ 48 kHz
        assertClose(
            expectedAttackSamples.toDouble(),
            (openAt - attackStart).toDouble(),
            4.0,
            "attack duration in samples",
        )
        assertClose(0.5f, gainAtHalf, 0.08f, "gain halfway through attack")
        assertEquals(1f, gate.gateGainLinear, 1e-5f)
    }

    @Test
    fun openGateHoldsThroughLevelBetweenThresholdsWithoutChatter() {
        val gate = AdaptiveVoiceNoiseGate()
        val loud = sineDbfs(-12f, 1_000f, 0.05f)
        gate.processBlock(loud)
        assertEquals(VoiceGateState.OPEN, gate.gateState)

        // Drop into the hysteresis band (-41 dBFS > close -44) for 100 ms.
        val hysteresisTone = sineDbfs(-41f, 1_000f, 0.1f)
        gate.processBlock(hysteresisTone)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        assertEquals(1f, gate.gateGainLinear, 1e-5f)
        assertTrue(gate.speakingActive)
        assertTrue("hysteresis band should still pass audio", rms(hysteresisTone, 2_400, hysteresisTone.size) > 0.005)

        // A brief dip below close must trigger HOLD, not an immediate close.
        val quiet = FloatArray(480) // 10 ms silence
        gate.processBlock(quiet)
        assertEquals(VoiceGateState.HOLD, gate.gateState)
        assertEquals(1f, gate.gateGainLinear, 1e-5f)

        // Rising back above close returns to OPEN instead of releasing.
        val backUp = sineDbfs(-30f, 1_000f, 0.02f)
        gate.processBlock(backUp)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        assertEquals(1f, gate.gateGainLinear, 1f)
    }

    @Test
    fun gateHoldDurationMatchesConfig() {
        val gate = AdaptiveVoiceNoiseGate()
        val loud = sineDbfs(-12f, 1_000f, 0.03f)
        gate.processBlock(loud)
        assertEquals(VoiceGateState.OPEN, gate.gateState)

        val silence = FloatArray((fs * 0.5f).toInt())
        var holdStart = -1
        var releaseStart = -1
        for (i in silence.indices) {
            gate.processSample(0f)
            if (holdStart < 0 && gate.gateState == VoiceGateState.HOLD) holdStart = i
            if (holdStart >= 0 && releaseStart < 0 && gate.gateState == VoiceGateState.RELEASE) {
                releaseStart = i
            }
        }
        assertTrue("never entered HOLD", holdStart >= 0)
        assertTrue("never entered RELEASE", releaseStart > holdStart)
        val expectedHoldSamples = 8_640 // 180 ms @ 48 kHz
        assertClose(
            expectedHoldSamples.toDouble(),
            (releaseStart - holdStart).toDouble(),
            4.0,
            "hold duration in samples",
        )
    }

    @Test
    fun gateReleaseFadesOverConfiguredTimeAndCloses() {
        val gate = AdaptiveVoiceNoiseGate()
        val loud = sineDbfs(-12f, 1_000f, 0.03f)
        gate.processBlock(loud)

        val silence = FloatArray((fs * 0.45f).toInt())
        var releaseStart = -1
        var closedAt = -1
        var gainOneFifth = -1f
        for (i in silence.indices) {
            gate.processSample(0f)
            if (releaseStart < 0 && gate.gateState == VoiceGateState.RELEASE) releaseStart = i
            if (releaseStart >= 0 && i == releaseStart + 1_152) gainOneFifth = gate.gateGainLinear // 24 ms = 20%
            if (releaseStart >= 0 && closedAt < 0 && gate.gateState == VoiceGateState.CLOSED) closedAt = i
        }
        assertTrue("never entered RELEASE", releaseStart >= 0)
        assertTrue("never closed", closedAt > releaseStart)
        val expectedReleaseSamples = 5_760 // 120 ms @ 48 kHz
        assertClose(
            expectedReleaseSamples.toDouble(),
            (closedAt - releaseStart).toDouble(),
            6.0,
            "release duration in samples",
        )
        assertEquals(0f, gate.gateGainLinear, 0f)
        assertFalse(gate.speakingActive)
        // Exponential fade 0 dB -> -60 dB over 120 ms: after 20% of release it is ~-12 dB.
        assertTrue("gain midway through release should be decaying, was $gainOneFifth",
            gainOneFifth > 0f && gainOneFifth < 0.4f)
    }

    @Test
    fun gateEntireBurstCycleClosesWithinHoldPlusReleaseBudget() {
        val gate = AdaptiveVoiceNoiseGate()
        val burst = sineDbfs(-10f, 1_000f, 0.1f)
        gate.processBlock(burst)
        assertEquals(VoiceGateState.OPEN, gate.gateState)

        val tail = FloatArray((fs * 0.5f).toInt())
        gate.processBlock(tail)
        // Detector decay (~few ms) + 180 ms hold + 120 ms release; comfortably inside 500 ms.
        assertTrue(
            "gate should be closed by end of tail, state=${gate.gateState}",
            gate.gateState == VoiceGateState.CLOSED,
        )
        assertTrue(tail.takeLast(480).all { it == 0f })
    }

    @Test
    fun gateAbortedAttackReleasesSmoothlyInsteadOfSnapping() {
        val config = VoiceNoiseGateConfig(
            attackMs = 200f,
            holdMs = 10f,
            releaseMs = 20f,
        )
        val gate = AdaptiveVoiceNoiseGate(config)
        val start = sineDbfs(-10f, 1_000f, 0.02f)
        gate.processBlock(start)
        assertEquals(VoiceGateState.ATTACK, gate.gateState)

        var sawRelease = false
        var sawClosed = false
        val tail = FloatArray((fs * 0.1f).toInt())
        for (i in tail.indices) {
            gate.processSample(0f)
            if (gate.gateState == VoiceGateState.RELEASE) sawRelease = true
            if (sawRelease && gate.gateState == VoiceGateState.CLOSED) sawClosed = true
        }
        assertTrue("aborted attack should pass through RELEASE", sawRelease)
        assertTrue("aborted attack should eventually close", sawClosed)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
    }

    @Test
    fun gateRespectsCustomThresholdsAndSampleRateScaledTiming() {
        val sampleRate = 16_000f
        val config = VoiceNoiseGateConfig(
            sampleRateHz = sampleRate,
            openThresholdDb = -20f,
            closeThresholdDb = -26f,
            holdMs = 100f,
            releaseMs = 50f,
            initialNoiseFloorDb = -70f,
        )
        val gate = AdaptiveVoiceNoiseGate(config)

        // -23 dBFS is between the custom thresholds: closed stays closed.
        val inBand = sineDbfs(-23f, 1_000f, 0.1f, sampleRate)
        gate.processBlock(inBand)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)

        // -15 dBFS opens the gate.
        val loud = sineDbfs(-15f, 1_000f, 0.05f, sampleRate)
        gate.processBlock(loud)
        assertEquals(VoiceGateState.OPEN, gate.gateState)

        // Drop to -23 dBFS: stays open (above -26 close).
        val band = sineDbfs(-23f, 1_000f, 0.05f, sampleRate)
        gate.processBlock(band)
        assertEquals(VoiceGateState.OPEN, gate.gateState)

        // Silence: hold is exactly 100 ms = 1600 samples at 16 kHz.
        var holdSamples = 0
        var sawRelease = false
        for (i in 0 until 2_000) {
            gate.processSample(0f)
            if (gate.gateState == VoiceGateState.HOLD) holdSamples++
            if (gate.gateState == VoiceGateState.RELEASE) {
                sawRelease = true
                break
            }
        }
        assertTrue("should reach release within 100 ms hold, holdSamples=$holdSamples", sawRelease)
        assertClose(1_600.0, holdSamples.toDouble(), 4.0, "sample-rate scaled hold")
    }

    // ════════════════════════════════════════════════════════════════════════
    //  High-pass rumble filter (85 Hz Butterworth)
    // ════════════════════════════════════════════════════════════════════════

    private fun pttBypassedTone(
        frequencyHz: Float,
        amplitude: Float = 0.2f,
        durationSeconds: Float = 0.5f,
    ): FloatArray {
        val gate = AdaptiveVoiceNoiseGate(
            initialMode = MicTransmitMode.PUSH_TO_TALK,
        )
        gate.pushToTalkPressed = true
        val tone = sineAmplitude(amplitude, frequencyHz, durationSeconds)
        gate.processBlock(tone)
        return tone
    }

    @Test
    fun highPassFilterAttenuates30HzRumbleStrongly() {
        val tone1k = pttBypassedTone(1_000f)
        val tone30 = pttBypassedTone(30f)
        val skip = (fs * 0.15f).toInt()
        val gainDb = rmsDb(tone30, skip, tone30.size) - rmsDb(tone1k, skip, tone1k.size)
        // 2nd-order Butterworth at 85 Hz predicts ~ -18.2 dB at 30 Hz.
        assertTrue("expected > 14 dB attenuation at 30 Hz, was $gainDb dB", gainDb < -14.0)
    }

    @Test
    fun highPassFilterAttenuates20HzAndDc() {
        val tone1k = pttBypassedTone(1_000f)
        val tone20 = pttBypassedTone(20f)
        val skip = (fs * 0.15f).toInt()
        val gainDb = rmsDb(tone20, skip, tone20.size) - rmsDb(tone1k, skip, tone1k.size)
        assertTrue("expected > 20 dB attenuation at 20 Hz, was $gainDb dB", gainDb < -20.0)

        // DC / breath-pop offset must be blocked.
        val gate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        gate.pushToTalkPressed = true
        val dc = FloatArray(24_000) { 0.5f }
        gate.processBlock(dc)
        assertTrue("DC should be blocked, tail=${dc.last()}", abs(dc.last()) < 1e-3f)
    }

    @Test
    fun highPassFilterIsMinus3DbAtCutoffFrequency() {
        val tone1k = pttBypassedTone(1_000f)
        val tone85 = pttBypassedTone(85f)
        val skip = (fs * 0.2f).toInt()
        val gainDb = rmsDb(tone85, skip, tone85.size) - rmsDb(tone1k, skip, tone1k.size)
        assertClose(-3.0, gainDb, 0.7, "85 Hz Butterworth corner should be ~-3 dB")
    }

    @Test
    fun highPassFilterRemovesLowFrequencyPopBelowGateThreshold() {
        val gate = AdaptiveVoiceNoiseGate()
        // A loud 30 Hz desk bump is attenuated ~18 dB by the HPF before the
        // detector, so an input near -28 dBFS lands closer to -46 dBFS and
        // must not trip the -38 dBFS open threshold.
        val bump = sineDbfs(-28f, 30f, 0.4f)
        gate.processBlock(bump)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Soft-knee peak limiter
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun limiterCapsHotCalloutAtMinus1Dbfs() {
        val gate = AdaptiveVoiceNoiseGate()
        val hot = sineAmplitude(4f, 1_000f, 0.2f) // +12 dBFS peak callout
        gate.processBlock(hot)
        assertTrue(allFinite(hot))
        val ceiling = 10.0.pow(-1.0 / 20.0).toFloat()
        val maxPeak = peak(hot, 4_800, hot.size)
        assertTrue("peak $maxPeak exceeded ceiling $ceiling", maxPeak <= ceiling + 1e-4f)
        assertTrue("limiter should engage on hot input, peak was $maxPeak", maxPeak > ceiling * 0.95f)
        assertTrue(gate.speakingActive)
    }

    @Test
    fun limiterLeavesModerateSpeechUntouched() {
        val gate = AdaptiveVoiceNoiseGate()
        val moderate = sineDbfs(-18f, 1_000f, 0.1f) // peak ~ -15 dBFS, well below -3 dBFS knee
        val reference = moderate.copyOf()
        gate.processBlock(moderate)
        // Compare against pure HPF output at 1 kHz (HPF gain ~0 dB at 1 kHz).
        val skip = 2_400
        val ratio = rms(moderate, skip, moderate.size) / rms(reference, skip, reference.size)
        assertTrue("moderate speech should pass ~unity gain, ratio=$ratio", ratio in 0.98..1.02)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Adaptive ambient noise-floor tracker
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun noiseFloorRisesSlowlyTowardSteadyLowNoiseWhileClosed() {
        val gate = AdaptiveVoiceNoiseGate()
        val fan = sineDbfs(-55f, 1_000f, 2f)

        // After 100 ms the tracker should have moved only a small amount.
        gate.processBlock(fan, 0, 4_800)
        val after100Ms = gate.noiseFloorDb
        assertTrue("floor moved too quickly: $after100Ms", after100Ms > -60f && after100Ms < -59.2f)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)

        // After 2 s the floor has adapted partway toward -55 dBFS (tau = 4 s).
        gate.processBlock(fan, 4_800, fan.size - 4_800)
        val after2s = gate.noiseFloorDb
        assertTrue("expected floor > -59.2 after 2 s, was $after2s", after2s > -59.2f)
        assertTrue("expected floor < -56 after 2 s, was $after2s", after2s < -56f)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
        assertTrue("output must stay silenced", gate.gateGainLinear == 0f)
    }

    @Test
    fun noiseFloorFallsTowardQuieterAmbient() {
        val gate = AdaptiveVoiceNoiseGate()
        gate.setNoiseFloorDb(-50f)
        val quiet = sineDbfs(-70f, 1_000f, 1.5f)
        gate.processBlock(quiet)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
        // Tau = 800 ms: after 1.5 s the floor is close to -70.
        assertTrue("floor should fall toward -70, was ${gate.noiseFloorDb}", gate.noiseFloorDb < -63f)
        assertTrue("floor should not undershoot target, was ${gate.noiseFloorDb}", gate.noiseFloorDb > -70.5f)
    }

    @Test
    fun noiseFloorDoesNotRiseDuringSpeech() {
        val gate = AdaptiveVoiceNoiseGate()
        gate.setNoiseFloorDb(-55f)
        val speech = sineDbfs(-10f, 1_000f, 1f)
        gate.processBlock(speech)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        // A couple of pre-detect samples may nudge the estimate by <0.01 dB,
        // but speech must never drag the floor upward.
        assertClose(-55f, gate.noiseFloorDb, 0.01f, "floor must stay frozen during speech")
        assertTrue(gate.outputRmsDb > -15f)
    }

    @Test
    fun noiseFloorRemainsFrozenThroughHoldAndReleaseTail() {
        val gate = AdaptiveVoiceNoiseGate()
        gate.setNoiseFloorDb(-54f)
        val speech = sineDbfs(-12f, 1_000f, 0.05f)
        gate.processBlock(speech)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        val tail = FloatArray((fs * 0.25f).toInt()) // 250 ms: still HOLD/RELEASE
        gate.processBlock(tail)
        assertTrue(gate.gateState == VoiceGateState.HOLD || gate.gateState == VoiceGateState.RELEASE)
        assertClose(-54f, gate.noiseFloorDb, 0.01f, "decaying speech tail must not pull the floor")
    }

    @Test
    fun adaptiveFloorRaisesEffectiveThresholdsAndPreservesHysteresis() {
        val gate = AdaptiveVoiceNoiseGate()
        gate.setNoiseFloorDb(-34f)
        // margin 6 dB: open = max(-38, -34 + 6) = -28 dBFS; close = -34 dBFS.
        assertClose(-28f, gate.effectiveOpenThresholdDb, 1e-4f)
        assertClose(-34f, gate.effectiveCloseThresholdDb, 1e-4f)
        assertClose(6f, gate.effectiveOpenThresholdDb - gate.effectiveCloseThresholdDb, 1e-4f)

        // -32 dBFS is above the static -38 open threshold but below the
        // adaptive -28 threshold: must stay closed.
        val noise = sineDbfs(-32f, 1_000f, 0.2f)
        gate.processBlock(noise)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)

        // -25 dBFS is above the adaptive threshold: opens.
        val louder = sineDbfs(-25f, 1_000f, 0.05f)
        gate.processBlock(louder)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
    }

    @Test
    fun steadyLoudFanEventuallyAdaptsFloorAfterLongOpenRun() {
        val config = VoiceNoiseGateConfig(
            steadyOpenAdaptMs = 100f,
            noiseFloorRiseMs = 400f,
        )
        val gate = AdaptiveVoiceNoiseGate(config)
        val loudFan = sineDbfs(-32f, 1_000f, 1.5f)
        gate.processBlock(loudFan)
        // Static threshold is -38 so the fan opens the gate, but once it has
        // been open continuously past the steady-open delay the floor creeps up.
        assertTrue("floor should slowly adapt to a sustained loud fan, was ${gate.noiseFloorDb}",
            gate.noiseFloorDb > -59f)
        assertTrue("adaptation must stay slow, was ${gate.noiseFloorDb}", gate.noiseFloorDb < -32f)
    }

    @Test
    fun setNoiseFloorDbClampsAndResetRestoresInitialValue() {
        val gate = AdaptiveVoiceNoiseGate()
        gate.setNoiseFloorDb(-5f)
        assertEquals(-20f, gate.noiseFloorDb, 0f)
        gate.setNoiseFloorDb(-150f)
        assertEquals(-90f, gate.noiseFloorDb, 0f)
        gate.setNoiseFloorDb(Float.NaN)
        assertEquals(-90f, gate.noiseFloorDb, 0f)
        gate.resetNoiseFloor()
        assertEquals(-60f, gate.noiseFloorDb, 0f)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  PTT / Push-to-mute / Hardware mute
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun pushToTalkTransmitsQuietSpeechWhileHeld() {
        val gate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        gate.pushToTalkPressed = true
        // -70 dBFS is far below the gate threshold: PTT bypasses the gate.
        val quiet = sineDbfs(-70f, 1_000f, 0.05f)
        val reference = quiet.copyOf()
        gate.processBlock(quiet)
        val skip = 480 // skip the 5 ms de-click ramp
        val ratio = rms(quiet, skip, quiet.size) / rms(reference, skip, reference.size)
        assertTrue("PTT should pass quiet speech, ratio=$ratio", ratio in 0.97..1.03)
        assertTrue(gate.speakingActive)
        assertEquals(1f, gate.gateGainLinear, 1e-5f)
    }

    @Test
    fun pushToTalkStaysSilentWhenNotPressed() {
        val gate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        val loud = sineDbfs(-10f, 1_000f, 0.05f)
        gate.processBlock(loud)
        assertTrue(loud.all { it == 0f })
        assertFalse(gate.speakingActive)
        assertEquals(0f, gate.gateGainLinear, 0f)
        assertEquals(0, gate.pttTailRemainingSamples)
    }

    @Test
    fun pushToTalkReleaseTailKeepsLastSyllableFor250Ms() {
        val gate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        gate.pushToTalkPressed = true
        val pressTone = sineDbfs(-20f, 1_000f, 0.02f)
        gate.processBlock(pressTone)
        assertEquals((fs * 0.25f).toInt(), gate.pttTailRemainingSamples)

        // Release: generate 280 ms of continuous speech-like tone.
        gate.pushToTalkPressed = false
        val tailSamples = (fs * 0.28f).toInt()
        val continuous = sineDbfs(-20f, 1_000f, 0.28f)
        val output = FloatArray(tailSamples)
        gate.processBlock(continuous, output, 0, tailSamples)

        // At 200 ms after release the last syllable must still be fully present.
        val windowStart = (fs * 0.195f).toInt()
        val windowEnd = (fs * 0.205f).toInt()
        assertTrue(
            "tail audio missing at 200 ms, rms=${rms(output, windowStart, windowEnd)}",
            rms(output, windowStart, windowEnd) > 0.05,
        )
        // At 240 ms after release the tail is still transmitting.
        val beforeEnd = (fs * 0.24f).toInt()
        assertTrue("tail audio missing at 240 ms", rms(output, beforeEnd - 480, beforeEnd) > 0.05)

        // After 250 ms tail + 5 ms de-click ramp the output is silent.
        val afterFade = (fs * 0.26f).toInt()
        assertTrue(
            "output should be silent after tail + fade, rms=${rms(output, afterFade, tailSamples)}",
            rms(output, afterFade, tailSamples) < 1e-6,
        )
        assertEquals(0, gate.pttTailRemainingSamples)
        assertFalse(gate.speakingActive)
    }

    @Test
    fun pushToTalkRepressDuringTailResetsTailTimer() {
        val gate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        gate.pushToTalkPressed = true
        gate.processBlock(sineDbfs(-20f, 1_000f, 0.02f))
        gate.pushToTalkPressed = false
        val someTail = FloatArray((fs * 0.1f).toInt())
        gate.processBlock(sineDbfs(-20f, 1_000f, 0.1f), someTail)
        val remainingBeforeRepress = gate.pttTailRemainingSamples
        assertTrue(remainingBeforeRepress in 1..(7_500))

        gate.pushToTalkPressed = true
        gate.processBlock(sineDbfs(-20f, 1_000f, 0.01f))
        gate.pushToTalkPressed = false
        assertEquals((fs * 0.25f).toInt(), gate.pttTailRemainingSamples)

        val fullTail = FloatArray((fs * 0.24f).toInt())
        val tone = sineDbfs(-20f, 1_000f, 0.24f)
        gate.processBlock(tone, fullTail)
        assertTrue("re-pressed tail should still be active at 240 ms", rms(fullTail, fullTail.size - 480, fullTail.size) > 0.05)
    }

    @Test
    fun pushToTalkFadesInClickFreeOnPress() {
        val gate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        gate.pushToTalkPressed = true
        // Nyquist-alternating ±0.5 test signal passes the 85 Hz HPF untouched
        // and stays below the limiter knee.
        val ramp = FloatArray(20) { i -> if (i % 2 == 0) 0.5f else -0.5f }
        val out = FloatArray(20)
        gate.processBlock(ramp, out)
        assertTrue("de-click ramp should start near zero, was ${out[0]}", abs(out[0]) < 0.02f)
        // After 5 ms (240 samples) of ramp the gain is unity.
        val more = FloatArray(300) { i -> if (i % 2 == 0) 0.5f else -0.5f }
        val moreOut = FloatArray(300)
        gate.processBlock(more, moreOut)
        assertClose(0.5f, abs(moreOut.last()), 0.01f, "unity gain after de-click ramp")
    }

    @Test
    fun pushToMuteTransmitsWhenLiveAndMutesWithDeclickRampWhileHeld() {
        val gate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_MUTE)
        // Live, gated voice.
        val live = sineDbfs(-15f, 1_000f, 0.06f)
        gate.processBlock(live)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        assertTrue(gate.speakingActive)
        assertTrue("live push-to-mute should pass gated speech", rms(live, 2_400, live.size) > 0.05)

        // Press: mute with 5 ms de-click ramp, then exact silence.
        gate.pushToTalkPressed = true
        val muteBuffer = sineDbfs(-15f, 1_000f, 0.02f)
        val muted = FloatArray(muteBuffer.size)
        gate.processBlock(muteBuffer, muted)
        val earlyPeak = peak(muted, 0, 24)
        assertTrue("mute ramp should taper, not hard-cut, early peak=$earlyPeak", earlyPeak > 0.02f)
        val afterMuteRamp = 241 // 5 ms + 1
        assertTrue("output should be silent after 5 ms mute ramp", muted.copyOfRange(afterMuteRamp, muted.size).all { it == 0f })
        assertFalse(gate.speakingActive)
        assertEquals(0f, gate.gateGainLinear, 0f)

        // Release button: live again after de-click ramp.
        gate.pushToTalkPressed = false
        val unmute = sineDbfs(-15f, 1_000f, 0.03f)
        val unmuted = FloatArray(unmute.size)
        gate.processBlock(unmute, unmuted)
        assertTrue("push-to-mute should resume after release", rms(unmuted, 480, unmuted.size) > 0.05)
        assertTrue(gate.speakingActive)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
    }

    @Test
    fun hardwareMutedSilencesOutputWithin5MsAndReleasesWithoutClick() {
        val gate = AdaptiveVoiceNoiseGate()
        val loud = sineDbfs(-12f, 1_000f, 0.05f)
        gate.processBlock(loud)
        assertTrue(gate.speakingActive)
        assertTrue("open mic should pass audio before mute", rms(loud) > 0.1)

        gate.mode = MicTransmitMode.HARDWARE_MUTED
        val input = sineDbfs(-12f, 1_000f, 0.02f)
        val output = FloatArray(input.size)
        gate.processBlock(input, output)
        val rampSamples = 240 // 5 ms @ 48 kHz
        // During the de-click ramp audio tapers rather than hard-cutting.
        assertTrue("first sample should be attenuated but not zero", abs(output[0]) > 0f)
        assertTrue("ramp should taper monotonically", abs(output[0]) > abs(output[rampSamples - 1]))
        // Exactly silent after the 5 ms ramp.
        for (i in rampSamples until output.size) {
            assertEquals("hardware mute must be exact silence at $i", 0f, output[i], 0f)
        }
        assertFalse(gate.speakingActive)
        assertEquals(0f, gate.gateGainLinear, 0f)

        // Unmute: fades back in over 5 ms instead of clicking.
        gate.mode = MicTransmitMode.OPEN_MIC_GATED
        val resume = sineDbfs(-12f, 1_000f, 0.03f)
        val resumed = FloatArray(resume.size)
        gate.processBlock(resume, resumed)
        assertTrue("first unmute sample should be near zero", abs(resumed[0]) < 0.05f)
        assertTrue("audio should return after unmute ramp", rms(resumed, 480, resumed.size) > 0.1)
        assertTrue(gate.speakingActive)
    }

    @Test
    fun hardwareMutedFromStartIsSilentAndDirectModeSwitchDeClicks() {
        val mutedGate = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.HARDWARE_MUTED)
        val input = sineDbfs(-10f, 1_000f, 0.02f)
        mutedGate.processBlock(input)
        assertTrue(input.all { it == 0f })
        assertFalse(mutedGate.speakingActive)

        // Switch from PTT-transmitting to hardware mute: 5 ms fade, not a step.
        val ptt = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        ptt.pushToTalkPressed = true
        ptt.processBlock(sineDbfs(-12f, 1_000f, 0.02f))
        ptt.mode = MicTransmitMode.HARDWARE_MUTED
        val signal = FloatArray(400) { i -> if (i % 2 == 0) 0.5f else -0.5f }
        val out = FloatArray(400)
        ptt.processBlock(signal, out)
        assertTrue("first muted sample should be close to full gain, was ${out[0]}", abs(out[0]) > 0.45f)
        assertClose(0f, abs(out[239]), 0.02f)
        assertTrue(out.copyOfRange(240, 400).all { it == 0f })
    }

    @Test
    fun switchingModesResetsOrSetsPttTailConsistently() {
        val gate = AdaptiveVoiceNoiseGate()
        gate.pushToTalkPressed = true
        gate.mode = MicTransmitMode.PUSH_TO_TALK
        assertEquals((fs * 0.25f).toInt(), gate.pttTailRemainingSamples)
        gate.mode = MicTransmitMode.OPEN_MIC_GATED
        assertEquals(0, gate.pttTailRemainingSamples)
        gate.mode = MicTransmitMode.PUSH_TO_TALK
        assertEquals((fs * 0.25f).toInt(), gate.pttTailRemainingSamples)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Metering, blocks, reset, sanitization, allocations
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun meterSnapshotReportsInputOutputNoiseFloorGainStateAndSpeaking() {
        val gate = AdaptiveVoiceNoiseGate()
        val tone = sineDbfs(-20f, 1_000f, 0.1f)
        gate.processBlock(tone)
        val snapshot = gate.meterSnapshot()
        assertClose(-20f, snapshot.inputRmsDb, 0.2f, "input RMS dBFS")
        assertClose(-20f, snapshot.outputRmsDb, 0.2f, "output RMS dBFS at 1 kHz")
        assertEquals(VoiceGateState.OPEN, snapshot.gateState)
        assertTrue(snapshot.speakingActive)
        assertClose(1f, snapshot.gateGainLinear, 1e-5f)
        assertTrue(snapshot.noiseFloorDb.isFinite())
        assertClose(gate.noiseFloorDb, snapshot.noiseFloorDb, 0f)
        assertEquals(snapshot, gate.meterSnapshot())
    }

    @Test
    fun speakingActiveTracksAttackOpenHoldAndDropsInRelease() {
        val gate = AdaptiveVoiceNoiseGate()
        val loud = sineDbfs(-12f, 1_000f, 0.03f)
        gate.processBlock(loud)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        assertTrue(gate.speakingActive)

        // Walk through HOLD and RELEASE sample by sample.
        var sawHoldSpeaking = false
        var sawReleaseNotSpeaking = false
        for (i in 0 until (fs * 0.4f).toInt()) {
            gate.processSample(0f)
            if (gate.gateState == VoiceGateState.HOLD) {
                assertTrue(gate.speakingActive)
                sawHoldSpeaking = true
            }
            if (gate.gateState == VoiceGateState.RELEASE) {
                if (!gate.speakingActive) sawReleaseNotSpeaking = true
            }
        }
        assertTrue(sawHoldSpeaking)
        assertTrue(sawReleaseNotSpeaking)
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
    }

    @Test
    fun processBlockInPlaceAndOutOfPlaceMatchAndValidateRanges() {
        val input = sineDbfs(-12f, 1_000f, 0.1f)
        val gateInPlace = AdaptiveVoiceNoiseGate()
        val gateOutOfPlace = AdaptiveVoiceNoiseGate()

        val inPlace = input.copyOf()
        val outOfPlace = FloatArray(input.size)
        gateInPlace.processBlock(inPlace)
        gateOutOfPlace.processBlock(input, outOfPlace)
        for (i in input.indices) {
            assertClose(outOfPlace[i], inPlace[i], 1e-6f, "block mismatch at $i")
        }
        assertEquals(gateOutOfPlace.gateState, gateInPlace.gateState)
        assertEquals(gateOutOfPlace.speakingActive, gateInPlace.speakingActive)
        assertClose(gateOutOfPlace.outputRmsDb, gateInPlace.outputRmsDb, 1e-4f)

        // Sub-range processing only touches the requested slice.
        val buffer = FloatArray(100) { -7f }
        gateInPlace.processBlock(buffer, offset = 10, length = 20)
        for (i in 0 until 10) assertEquals(-7f, buffer[i], 0f)
        for (i in 30 until 100) assertEquals(-7f, buffer[i], 0f)

        assertThrows(IllegalArgumentException::class.java) { gateInPlace.processBlock(buffer, -1, 5) }
        assertThrows(IllegalArgumentException::class.java) { gateInPlace.processBlock(buffer, 0, -1) }
        assertThrows(IllegalArgumentException::class.java) { gateInPlace.processBlock(buffer, 95, 10) }
        assertThrows(IllegalArgumentException::class.java) {
            gateInPlace.processBlock(FloatArray(5), FloatArray(10), 0, 6)
        }
        assertThrows(IllegalArgumentException::class.java) {
            gateInPlace.processBlock(FloatArray(10), FloatArray(5), 0, 6)
        }
    }

    @Test
    fun sampleBySampleProcessingMatchesBlockProcessing() {
        val input = sineDbfs(-14f, 1_000f, 0.08f)
        val blockGate = AdaptiveVoiceNoiseGate()
        val blockOutput = input.copyOf()
        blockGate.processBlock(blockOutput)

        val sampleGate = AdaptiveVoiceNoiseGate()
        val sampleOutput = FloatArray(input.size) { i -> sampleGate.processSample(input[i]) }
        for (i in input.indices) {
            assertClose(blockOutput[i], sampleOutput[i], 1e-6f, "sample/block mismatch at $i")
        }
        assertEquals(blockGate.gateState, sampleGate.gateState)
        assertEquals(blockGate.speakingActive, sampleGate.speakingActive)
        assertEquals(blockGate.pttTailRemainingSamples, sampleGate.pttTailRemainingSamples)
        // Sample-level running meter should be close to the true RMS level.
        assertClose(-14f, sampleGate.meterSnapshot().inputRmsDb, 1.0f)
        assertClose(-14f, sampleGate.meterSnapshot().outputRmsDb, 1.0f)
    }

    @Test
    fun zeroLengthBlockIsNoOpAndPreservesMeters() {
        val gate = AdaptiveVoiceNoiseGate()
        val input = sineDbfs(-15f, 1_000f, 0.05f)
        gate.processBlock(input)
        val snapshotBefore = gate.meterSnapshot()
        val fresh = FloatArray(8)
        gate.processBlock(fresh, 4, 0)
        assertEquals(snapshotBefore, gate.meterSnapshot())
        assertTrue(fresh.all { it == 0f })
    }

    @Test
    fun gateSanitizesNonFiniteSamples() {
        val gate = AdaptiveVoiceNoiseGate()
        val dirty = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 0.5f, Float.NEGATIVE_INFINITY, -0.5f, Float.NaN)
        val out = FloatArray(dirty.size)
        gate.processBlock(dirty, out)
        assertTrue(allFinite(out))
        assertTrue(gate.speakingActive || gate.gateState == VoiceGateState.CLOSED)
        assertTrue(gate.noiseFloorDb.isFinite())
        assertTrue(gate.inputRmsDb.isFinite())
        assertTrue(gate.outputRmsDb.isFinite())

        val ptt = AdaptiveVoiceNoiseGate(initialMode = MicTransmitMode.PUSH_TO_TALK)
        ptt.pushToTalkPressed = true
        val dirtySamples = FloatArray(64) { if (it % 7 == 0) Float.NaN else 0.25f }
        val outSamples = FloatArray(64) { ptt.processSample(dirtySamples[it]) }
        assertTrue(allFinite(outSamples))
    }

    @Test
    fun resetRestoresClosedStateFloorAndClearsFilterHistory() {
        val gate = AdaptiveVoiceNoiseGate()
        gate.setNoiseFloorDb(-45f)
        val loud = sineDbfs(-12f, 1_000f, 0.05f)
        gate.processBlock(loud)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        assertEquals(1f, gate.gateGainLinear, 1e-5f)

        gate.reset()
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
        assertEquals(0f, gate.gateGainLinear, 0f)
        assertFalse(gate.speakingActive)
        assertEquals(-60f, gate.noiseFloorDb, 0f)
        assertEquals(AdaptiveVoiceNoiseGate.DB_FLOOR, gate.inputRmsDb, 0f)
        assertEquals(AdaptiveVoiceNoiseGate.DB_FLOOR, gate.outputRmsDb, 0f)

        // No residual filter state or gate gain leaks into the next block.
        val silence = FloatArray(100)
        gate.processBlock(silence)
        assertTrue(silence.all { it == 0f })
        assertEquals(VoiceGateState.CLOSED, gate.gateState)
    }

    @Test
    fun gateProcessBlockDoesNotAllocateInAllTransmitModes() {
        val gate = AdaptiveVoiceNoiseGate()
        val input = sineDbfs(-15f, 1_000f, 256f / fs)
        val output = FloatArray(256)
        val readAllocatedBytes = threadAllocatedBytesReader() ?: return

        val modes = listOf(
            MicTransmitMode.OPEN_MIC_GATED to false,
            MicTransmitMode.PUSH_TO_TALK to true,
            MicTransmitMode.PUSH_TO_MUTE to false,
            MicTransmitMode.HARDWARE_MUTED to false,
        )
        for ((mode, pressed) in modes) {
            gate.mode = mode
            gate.pushToTalkPressed = pressed
            repeat(12) { gate.processBlock(input, output) }
            val before = readAllocatedBytes()
            var checksum = 0f
            repeat(500) { gate.processBlock(input, output) }
            checksum += output[0]
            val after = readAllocatedBytes()
            assertTrue("checksum finite in $mode", checksum.isFinite())
            assertTrue(
                "gate allocated ${after - before} bytes in $mode",
                after - before < 1024L,
            )

            // Sample-by-sample path must also be allocation-free.
            repeat(64) { gate.processSample(input[it]) }
            val beforeSample = readAllocatedBytes()
            repeat(10_000) { gate.processSample(input[it and 255]) }
            val afterSample = readAllocatedBytes()
            assertTrue(
                "processSample allocated ${afterSample - beforeSample} bytes in $mode",
                afterSample - beforeSample < 1024L,
            )
        }
    }

    @Test
    fun fullChainBeamformerIntoGateSuppressesSideNoiseAndRetainsVoice() {
        val beamformer = QuadMicBeamformer()
        val count = (fs * 0.15f).toInt()
        val voice = planeWaveInputs(count, 1_000f, 0.25f, fs, 0f, -25f)
        val beamOut = FloatArray(count)
        beamformer.processBlock(voice, beamOut)

        val gate = AdaptiveVoiceNoiseGate()
        gate.processBlock(beamOut)
        assertEquals(VoiceGateState.OPEN, gate.gateState)
        assertTrue(gate.speakingActive)
        assertTrue("voice should survive beamformer + gate", rms(beamOut, count / 2, count) > 0.1)

        // A side source at the same capsule amplitude is attenuated by the
        // beamformer before reaching the gate.
        val sideBeamformer = QuadMicBeamformer()
        val side = planeWaveInputs(count, 3_000f, 0.25f, fs, 90f, 0f)
        val sideOut = FloatArray(count)
        sideBeamformer.processBlock(side, sideOut)
        val inputRms = rms(side[0], count / 2, count)
        val outputRms = rms(sideOut, count / 2, count)
        assertTrue(
            "side noise should be attenuated by the beamformer, ratio=${outputRms / inputRms}",
            outputRms < inputRms * 0.4,
        )
    }
}
