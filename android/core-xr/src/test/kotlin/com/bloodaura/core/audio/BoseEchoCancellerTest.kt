package com.bloodaura.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class BoseEchoCancellerTest {

    private companion object {
        const val FS = 24_000f
        const val TAPS = 128
        const val TWO_PI = 2.0 * PI
    }

    // ── Deterministic signal helpers ─────────────────────────────────────────

    /** Small deterministic LCG returning uniform values in [-1, 1). */
    private class Lcg(seed: Long) {
        private var state: Long = seed

        fun nextFloat(): Float {
            state = state * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            return ((state ushr 40).toInt() / 8_388_608f) - 1f
        }
    }

    /**
     * Synthetic temple-speaker to mic acoustic impulse response at 24 kHz:
     * direct coupling at 4 samples (~0.17 ms) plus four open-ear spill
     * reflections, all inside the 128-tap filter span.
     */
    private fun roomImpulseResponse(): FloatArray {
        val ir = FloatArray(TAPS)
        ir[4] = 0.55f
        ir[9] = -0.18f
        ir[17] = 0.12f
        ir[38] = 0.07f
        ir[61] = -0.045f
        ir[95] = 0.02f
        return ir
    }

    /** Streaming FIR room model; feed each speaker reference sample once. */
    private class EchoRoom(private val ir: FloatArray) {
        private val history = FloatArray(ir.size)
        private var writeIndex = 0

        fun echo(referenceSample: Float): Float {
            history[writeIndex] = referenceSample
            var sum = 0f
            for (k in ir.indices) {
                val idx = (writeIndex - k + ir.size) % ir.size
                sum += ir[k] * history[idx]
            }
            writeIndex = (writeIndex + 1) % ir.size
            return sum
        }
    }

    /** Uncancelled wearer speech (uncorrelated with the white-noise reference). */
    private fun nearEndSpeech(sampleIndex: Int, scale: Float = 1f): Float {
        val t = sampleIndex / FS
        val value =
            0.16 * sin(TWO_PI * 220.0 * t) +
                0.10 * sin(TWO_PI * 440.0 * t) +
                0.06 * sin(TWO_PI * 880.0 * t) +
                0.05 * sin(TWO_PI * 1370.0 * t)
        return scale * value.toFloat()
    }

    private fun multiToneReference(sampleIndex: Int): Float {
        val freqs = floatArrayOf(317f, 643f, 1109f, 1873f, 2713f, 3557f, 4421f, 5659f)
        var sum = 0f
        for (f in freqs) {
            sum += 0.05f * sin(TWO_PI * f * sampleIndex / FS).toFloat()
        }
        return sum
    }

    private fun sineSample(sampleIndex: Int, amplitude: Float, frequencyHz: Float, sampleRateHz: Float): Float =
        amplitude * sin(TWO_PI * frequencyHz * sampleIndex / sampleRateHz).toFloat()

    private class Rig(
        val canceller: BoseNlmsEchoCanceller,
        val room: EchoRoom,
        val rng: Lcg,
    )

    /** Runs echo-only single talk with deterministic white-noise reference. */
    private fun convergedRig(
        config: EchoCancellerConfig = EchoCancellerConfig(),
        samples: Int = 16_000,
        seed: Long = 12_345L,
    ): Rig {
        val canceller = BoseNlmsEchoCanceller(config)
        val room = EchoRoom(roomImpulseResponse())
        val rng = Lcg(seed)
        repeat(samples) {
            val ref = rng.nextFloat() * 0.3f
            canceller.processSample(room.echo(ref), ref)
        }
        return Rig(canceller, room, rng)
    }

    private fun runUntilNearEnd(rig: Rig, maxSamples: Int, speechScale: Float = 1f): Int {
        var n = 0
        while (n < maxSamples && !rig.canceller.nearEndSpeechActive) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(n, speechScale)
            rig.canceller.processSample(mic, ref)
            n++
        }
        return n
    }

    private fun correlation(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            aa += a[i] * a[i]
            bb += b[i] * b[i]
        }
        if (aa == 0.0 || bb == 0.0) return 0f
        return (dot / sqrt(aa * bb)).toFloat()
    }

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f, message: String = "") {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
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

    private fun feedSine(
        detector: BargeInDetector,
        samples: Int,
        amplitude: Float,
        frequencyHz: Float = 100f,
        sampleRateHz: Float = detector.sampleRateHz,
        startSample: Int = 0,
    ): Boolean {
        var fired = false
        var i = 0
        while (i < samples) {
            val sample = sineSample(startSample + i, amplitude, frequencyHz, sampleRateHz)
            if (detector.processSample(sample)) fired = true
            i++
        }
        return fired
    }

    private fun feedSilence(detector: BargeInDetector, samples: Int): Boolean {
        var fired = false
        repeat(samples) {
            if (detector.processSample(0f)) fired = true
        }
        return fired
    }

    // ════════════════════════════════════════════════════════════════════════
    //  EchoCancellerConfig validation & defaults
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun echoConfigDefaultsMatchSpecification() {
        val config = EchoCancellerConfig()
        assertEquals(24_000f, config.sampleRateHz, 0f)
        assertEquals(128, config.filterLength)
        assertEquals(0.5f, config.mu, 0f)
        assertTrue(config.mu in 0.05f..0.8f)
        assertEquals(1e-6f, config.epsilon, 0f)
        assertEquals(1e-6f, config.leakage, 0f)
        assertTrue(config.doubleTalkDetectionEnabled)
        assertEquals(0.5f, config.geigelThreshold, 0f)
        assertEquals(0.85f, config.correlationThreshold, 0f)
        assertEquals(10f, config.doubleTalkHoldMs, 0f)
        assertEquals(150f, config.erleSmoothingMs, 0f)
        assertEquals(16f, config.maxWeightMagnitude, 0f)
        // 128 taps at 24 kHz = 5.33 ms coupling window.
        assertClose(5.3333f, config.filterLength * 1_000f / config.sampleRateHz, 1e-3f)
    }

    @Test
    fun echoConfigRejectsInvalidSampleRate() {
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(sampleRateHz = 0f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(sampleRateHz = 7_999f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(sampleRateHz = 96_001f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(sampleRateHz = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(sampleRateHz = Float.POSITIVE_INFINITY) }
        assertEquals(8_000f, EchoCancellerConfig(sampleRateHz = 8_000f).sampleRateHz, 0f)
        assertEquals(96_000f, EchoCancellerConfig(sampleRateHz = 96_000f).sampleRateHz, 0f)
    }

    @Test
    fun echoConfigRejectsInvalidFilterLength() {
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(filterLength = -1) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(filterLength = 0) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(filterLength = 3) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(filterLength = 2_049) }
        assertEquals(4, EchoCancellerConfig(filterLength = 4).filterLength)
        assertEquals(2_048, EchoCancellerConfig(filterLength = 2_048).filterLength)
    }

    @Test
    fun echoConfigRejectsInvalidMu() {
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(mu = 0.049f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(mu = 0.801f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(mu = -0.5f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(mu = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(mu = Float.POSITIVE_INFINITY) }
        assertEquals(0.05f, EchoCancellerConfig(mu = 0.05f).mu, 0f)
        assertEquals(0.8f, EchoCancellerConfig(mu = 0.8f).mu, 0f)
    }

    @Test
    fun echoConfigRejectsInvalidEpsilon() {
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(epsilon = 0f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(epsilon = -1e-6f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(epsilon = 1.1f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(epsilon = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(epsilon = Float.POSITIVE_INFINITY) }
        assertEquals(0.5f, EchoCancellerConfig(epsilon = 0.5f).epsilon, 0f)
    }

    @Test
    fun echoConfigRejectsInvalidLeakage() {
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(leakage = -0.001f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(leakage = 0.11f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(leakage = Float.NaN) }
        assertEquals(0f, EchoCancellerConfig(leakage = 0f).leakage, 0f)
        assertEquals(0.1f, EchoCancellerConfig(leakage = 0.1f).leakage, 0f)
    }

    @Test
    fun echoConfigRejectsInvalidDetectorThresholds() {
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(geigelThreshold = 0.01f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(geigelThreshold = 4.5f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(geigelThreshold = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(correlationThreshold = -0.1f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(correlationThreshold = 1.1f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(correlationThreshold = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(doubleTalkHoldMs = -1f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(doubleTalkHoldMs = 501f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(doubleTalkHoldMs = Float.NaN) }
        assertEquals(0f, EchoCancellerConfig(doubleTalkHoldMs = 0f).doubleTalkHoldMs, 0f)
        assertEquals(1f, EchoCancellerConfig(correlationThreshold = 1f).correlationThreshold, 0f)
    }

    @Test
    fun echoConfigRejectsInvalidSmoothingAndWeightLimit() {
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(erleSmoothingMs = 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(erleSmoothingMs = 20_000f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(erleSmoothingMs = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(maxWeightMagnitude = 0.001f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(maxWeightMagnitude = 2_000f) }
        assertThrows(IllegalArgumentException::class.java) { EchoCancellerConfig(maxWeightMagnitude = Float.NaN) }
        assertEquals(0.01f, EchoCancellerConfig(maxWeightMagnitude = 0.01f).maxWeightMagnitude, 0f)
    }

    @Test
    fun echoMutableTuningPropertiesValidateRanges() {
        val canceller = BoseNlmsEchoCanceller()
        canceller.mu = 0.8f
        assertEquals(0.8f, canceller.mu, 0f)
        assertThrows(IllegalArgumentException::class.java) { canceller.mu = 0.04f }
        assertThrows(IllegalArgumentException::class.java) { canceller.mu = 0.81f }
        assertThrows(IllegalArgumentException::class.java) { canceller.mu = Float.NaN }

        canceller.epsilon = 1e-4f
        assertEquals(1e-4f, canceller.epsilon, 0f)
        assertThrows(IllegalArgumentException::class.java) { canceller.epsilon = 0f }
        assertThrows(IllegalArgumentException::class.java) { canceller.epsilon = Float.NaN }

        canceller.leakage = 0.01f
        assertEquals(0.01f, canceller.leakage, 0f)
        assertThrows(IllegalArgumentException::class.java) { canceller.leakage = -0.01f }
        assertThrows(IllegalArgumentException::class.java) { canceller.leakage = 0.2f }
    }

    @Test
    fun cancellerConvenienceConstructorBuildsConfig() {
        val canceller = BoseNlmsEchoCanceller(filterLength = 64, mu = 0.7f, epsilon = 1e-5f, leakage = 1e-4f, sampleRateHz = 48_000f)
        assertEquals(64, canceller.filterLength)
        assertEquals(0.7f, canceller.mu, 0f)
        assertEquals(1e-5f, canceller.epsilon, 0f)
        assertEquals(1e-4f, canceller.leakage, 0f)
        assertEquals(48_000f, canceller.sampleRateHz, 0f)
        assertEquals(64, canceller.filterWeights.size)
    }

    @Test
    fun cancellerExposesConfiguredGeometryAndWeights() {
        val config = EchoCancellerConfig(sampleRateHz = 48_000f, filterLength = 64)
        val canceller = BoseNlmsEchoCanceller(config)
        assertEquals(config, canceller.config)
        assertEquals(48_000f, canceller.sampleRateHz, 0f)
        assertEquals(64, canceller.filterLength)
        assertEquals(64, canceller.filterWeights.size)
        assertEquals(0f, canceller.weightEnergy, 0f)
        assertEquals(0L, canceller.processedSamples)
        assertEquals(0, canceller.divergenceResetCount)
        assertEquals(0, canceller.nonFiniteInputSamples)
        assertEquals(-1L, canceller.lastDivergenceSampleIndex)
        assertFalse(canceller.nearEndSpeechActive)
        assertFalse(canceller.doubleTalkDetected)
        assertFalse(canceller.adaptationActive)
        assertEquals(0f, canceller.erleDb, 0f)
        assertEquals(0f, canceller.cumulativeErleDb, 0f)
        assertEquals(1f, canceller.erleLinear, 0f)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Baseline / algebraic behavior
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun zeroReferencePassesMicThroughUnchanged() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(5L)
        repeat(500) {
            val mic = rng.nextFloat() * 0.5f
            val out = canceller.processSample(mic, 0f)
            assertEquals("mic must pass through when reference is silent", mic, out, 0f)
            assertFalse(canceller.adaptationActive)
        }
        assertEquals(0f, canceller.weightEnergy, 0f)
        assertEquals(0f, canceller.cumulativeErleDb, 4e-3f)
    }

    @Test
    fun zeroMicWithActiveReferenceStaysSilentAndLeavesWeightsZero() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(7L)
        repeat(1_000) {
            val ref = rng.nextFloat() * 0.4f
            val out = canceller.processSample(0f, ref)
            assertEquals(0f, out, 0f)
        }
        assertEquals(0f, canceller.weightEnergy, 0f)
        canceller.filterWeights.forEach { assertEquals(0f, it, 0f) }
        assertEquals(0f, canceller.erleDb, 0f)
    }

    @Test
    fun firstSampleWithZeroWeightsReturnsMicExactly() {
        val canceller = BoseNlmsEchoCanceller()
        val mic = 0.371f
        val out = canceller.processSample(mic, 0.8f)
        assertEquals(mic, out, 0f)
        assertEquals(1L, canceller.processedSamples)
    }

    @Test
    fun silenceProducesZeroErleAndZeroLinearRatio() {
        val canceller = BoseNlmsEchoCanceller()
        repeat(1_000) {
            assertEquals(0f, canceller.processSample(0f, 0f), 0f)
        }
        assertEquals(0f, canceller.erleDb, 0f)
        assertEquals(0f, canceller.cumulativeErleDb, 0f)
        assertEquals(1f, canceller.erleLinear, 0f)
        assertEquals(0f, canceller.micPower, 0f)
        assertEquals(0f, canceller.residualPower, 0f)
    }

    @Test
    fun micOnlyWithoutReferenceReportsZeroErle() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(9L)
        repeat(2_000) {
            val mic = rng.nextFloat() * 0.2f
            canceller.processSample(mic, 0f)
        }
        assertClose(0f, canceller.erleDb, 1e-3f, "no echo path means 0 dB ERLE")
        assertClose(0f, canceller.cumulativeErleDb, 1e-3f)
        assertClose(1f, canceller.erleLinear, 1e-3f)
        assertFalse(canceller.nearEndSpeechActive)
    }

    @Test
    fun processBlockMatchesProcessSampleSampleForSample() {
        val block = BoseNlmsEchoCanceller()
        val sequential = BoseNlmsEchoCanceller()
        val rng = Lcg(11L)
        val count = 300
        val mic = FloatArray(count) { rng.nextFloat() * 0.3f }
        val ref = FloatArray(count) { rng.nextFloat() * 0.3f }
        val out = FloatArray(count)

        block.processBlock(mic, ref, out, count)
        val expected = FloatArray(count) { sequential.processSample(mic[it], ref[it]) }

        assertArrayEquals(expected, out, 0f)
        assertArrayEquals(sequential.filterWeights, block.filterWeights, 0f)
        assertEquals(sequential.processedSamples, block.processedSamples)
        assertEquals(sequential.erleDb, block.erleDb, 0f)
        assertEquals(sequential.cumulativeErleDb, block.cumulativeErleDb, 0f)
    }

    @Test
    fun processBlockSupportsInPlaceMicBuffer() {
        val inPlace = BoseNlmsEchoCanceller()
        val sequential = BoseNlmsEchoCanceller()
        val rng = Lcg(13L)
        val count = 256
        val ref = FloatArray(count) { rng.nextFloat() * 0.25f }
        val micOriginal = FloatArray(count) { rng.nextFloat() * 0.25f }
        val micInPlace = micOriginal.copyOf()

        inPlace.processBlock(micInPlace, ref, micInPlace, count)
        val expected = FloatArray(count) { sequential.processSample(micOriginal[it], ref[it]) }

        assertArrayEquals(expected, micInPlace, 0f)
        assertArrayEquals(sequential.filterWeights, inPlace.filterWeights, 0f)
    }

    @Test
    fun processBlockRejectsSpeakerRefAliasingOutput() {
        val canceller = BoseNlmsEchoCanceller()
        val mic = FloatArray(64) { 0.1f }
        val shared = FloatArray(64) { 0.05f }
        assertThrows(IllegalArgumentException::class.java) {
            canceller.processBlock(mic, shared, shared, 64)
        }
        assertEquals(0L, canceller.processedSamples)
        // count == 0 returns before touching anything, even with aliased inputs.
        canceller.processBlock(mic, shared, shared, 0)
        assertEquals(0L, canceller.processedSamples)
    }

    @Test
    fun processBlockValidatesCountAndArrayBounds() {
        val canceller = BoseNlmsEchoCanceller()
        val mic = FloatArray(10)
        val ref = FloatArray(8)
        val out = FloatArray(12)

        assertThrows(IllegalArgumentException::class.java) { canceller.processBlock(mic, ref, out, -1) }
        assertThrows(IllegalArgumentException::class.java) { canceller.processBlock(mic, ref, out, 9) }
        assertThrows(IllegalArgumentException::class.java) { canceller.processBlock(mic, ref, out, 11) }
        assertThrows(IllegalArgumentException::class.java) {
            canceller.processBlock(mic, FloatArray(4), out, 5)
        }
        assertEquals(0L, canceller.processedSamples)

        // Default count uses micIn.size when the caller omits it.
        val m = FloatArray(6) { 0.1f }
        val r = FloatArray(6) { 0.2f }
        val o = FloatArray(6)
        canceller.processBlock(m, r, o)
        assertEquals(6L, canceller.processedSamples)
    }

    @Test
    fun processBlockWithZeroCountIsNoOp() {
        val canceller = BoseNlmsEchoCanceller()
        val out = FloatArray(8) { 7f }
        canceller.processBlock(FloatArray(8) { 0.2f }, FloatArray(8) { 0.3f }, out, 0)
        out.forEach { assertEquals(7f, it, 0f) }
        assertEquals(0L, canceller.processedSamples)
        assertEquals(0f, canceller.weightEnergy, 0f)
    }

    @Test
    fun processBlockProcessesPartialCountAndLeavesTailUntouched() {
        val block = BoseNlmsEchoCanceller()
        val sequential = BoseNlmsEchoCanceller()
        val rng = Lcg(17L)
        val total = 200
        val processed = 77
        val mic = FloatArray(total) { rng.nextFloat() * 0.2f }
        val ref = FloatArray(total) { rng.nextFloat() * 0.2f }
        val out = FloatArray(total) { -9f }

        block.processBlock(mic, ref, out, processed)
        for (i in 0 until processed) {
            val expected = sequential.processSample(mic[i], ref[i])
            assertEquals(expected, out[i], 0f)
        }
        for (i in processed until total) {
            assertEquals(-9f, out[i], 0f)
        }
        assertEquals(processed.toLong(), block.processedSamples)
        assertArrayEquals(sequential.filterWeights, block.filterWeights, 0f)
    }

    @Test
    fun processSampleSanitizesNonFiniteInputsToZero() {
        val canceller = BoseNlmsEchoCanceller()
        val nanOut = canceller.processSample(Float.NaN, 0.2f)
        assertTrue(nanOut.isFinite())
        assertEquals(0f, nanOut, 0f) // mic sanitized to 0, weights are 0
        assertEquals(1, canceller.nonFiniteInputSamples)

        val infOut = canceller.processSample(0.25f, Float.POSITIVE_INFINITY)
        assertEquals(0.25f, infOut, 0f) // ref sanitized to 0, mic passes through
        assertTrue(infOut.isFinite())
        assertEquals(2, canceller.nonFiniteInputSamples)

        val negInfOut = canceller.processSample(Float.NEGATIVE_INFINITY, Float.NaN)
        assertEquals(0f, negInfOut, 0f)
        assertEquals(4, canceller.nonFiniteInputSamples)
        assertEquals(0, canceller.divergenceResetCount)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  GENUINE NLMS CONVERGENCE & ERLE
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun nlmsConvergesOnSyntheticRoomPathWithOver15DbErle() {
        val canceller = BoseNlmsEchoCanceller()
        val room = EchoRoom(roomImpulseResponse())
        val rng = Lcg(12_345L)
        val samples = 16_000

        var nearEndEver = false
        var doubleTalkEver = false
        var residualEnergy = 0.0
        var micEnergy = 0.0
        for (n in 0 until samples) {
            val ref = rng.nextFloat() * 0.3f
            val mic = room.echo(ref)
            val out = canceller.processSample(mic, ref)
            assertTrue("output must remain finite", out.isFinite())
            if (canceller.nearEndSpeechActive) nearEndEver = true
            if (canceller.doubleTalkDetected) doubleTalkEver = true
            if (n >= samples - 2_000) {
                residualEnergy += out.toDouble() * out.toDouble()
                micEnergy += mic.toDouble() * mic.toDouble()
            }
        }

        assertFalse("echo-only single talk must not freeze adaptation", nearEndEver)
        assertFalse("echo-only single talk must not flag double talk", doubleTalkEver)
        assertTrue("expected genuine convergence, ERLE was ${canceller.erleDb}", canceller.erleDb > 15f)
        assertTrue(
            "expected cumulative ERLE > 15 dB, was ${canceller.cumulativeErleDb}",
            canceller.cumulativeErleDb > 15f,
        )
        val tailResidualDb = 10.0 * log10(max(residualEnergy, 1e-20) / micEnergy)
        assertTrue("tail residual attenuation was $tailResidualDb dB", tailResidualDb < -20.0)
    }

    @Test
    fun estimatedWeightsMatchRoomImpulseResponse() {
        val rig = convergedRig()
        val weights = rig.canceller.filterWeights
        val truth = roomImpulseResponse()
        val corr = correlation(weights, truth)
        assertTrue("filter weights should track the room path, corr=$corr", corr > 0.95f)
        var peakIndex = 0
        for (i in weights.indices) {
            if (abs(weights[i]) > abs(weights[peakIndex])) peakIndex = i
        }
        assertEquals("dominant tap should land on the direct path delay", 4, peakIndex)
        assertClose(0.55f, weights[4], 0.05f)
    }

    @Test
    fun erleImprovesOverTimeDuringConvergence() {
        val canceller = BoseNlmsEchoCanceller(EchoCancellerConfig(erleSmoothingMs = 20f))
        val room = EchoRoom(roomImpulseResponse())
        val rng = Lcg(21L)
        var earlyErle = 0f
        var lateErle = 0f
        for (n in 0 until 12_000) {
            val ref = rng.nextFloat() * 0.3f
            canceller.processSample(room.echo(ref), ref)
            if (n == 2_399) earlyErle = canceller.erleDb
            if (n == 11_999) lateErle = canceller.erleDb
        }
        assertTrue("early=$earlyErle late=$lateErle", earlyErle > 3f)
        assertTrue("late=$lateErle early=$earlyErle", lateErle > earlyErle + 10f)
        assertTrue("late ERLE should exceed 15 dB, was $lateErle", lateErle > 15f)
    }

    @Test
    fun largerStepSizeConvergesFasterThanSmallStep() {
        val fast = BoseNlmsEchoCanceller(EchoCancellerConfig(mu = 0.8f, erleSmoothingMs = 20f))
        val slow = BoseNlmsEchoCanceller(EchoCancellerConfig(mu = 0.1f, erleSmoothingMs = 20f))
        val fastRoom = EchoRoom(roomImpulseResponse())
        val slowRoom = EchoRoom(roomImpulseResponse())
        val rng = Lcg(31L)
        repeat(1_600) {
            val ref = rng.nextFloat() * 0.3f
            fast.processSample(fastRoom.echo(ref), ref)
            slow.processSample(slowRoom.echo(ref), ref)
        }
        assertTrue(
            "mu=0.8 ERLE ${fast.erleDb} should beat mu=0.1 ERLE ${slow.erleDb}",
            fast.erleDb > slow.erleDb + 3f,
        )
        fast.filterWeights.forEach { assertTrue(it.isFinite()) }
        slow.filterWeights.forEach { assertTrue(it.isFinite()) }
    }

    @Test
    fun leakageStillConvergesWithBoundedWeights() {
        val config = EchoCancellerConfig(leakage = 1e-4f)
        val rig = convergedRig(config)
        val weights = rig.canceller.filterWeights
        assertTrue(weights.all { it.isFinite() && abs(it) <= config.maxWeightMagnitude })
        assertTrue("leaky NLMS should converge, ERLE=${rig.canceller.cumulativeErleDb}", rig.canceller.cumulativeErleDb > 10f)
        assertTrue("leaky weights should still match room path", correlation(weights, roomImpulseResponse()) > 0.9f)
    }

    @Test
    fun zeroLeakageIsAcceptedAndConverges() {
        val config = EchoCancellerConfig(leakage = 0f, filterLength = 64)
        val canceller = BoseNlmsEchoCanceller(config)
        val room = EchoRoom(roomImpulseResponse().copyOf(64))
        val rng = Lcg(37L)
        repeat(12_000) {
            val ref = rng.nextFloat() * 0.3f
            canceller.processSample(room.echo(ref), ref)
        }
        assertTrue(canceller.erleDb > 15f)
        assertTrue(canceller.filterWeights.all { it.isFinite() })
    }

    @Test
    fun multiToneReferenceConvergesOnRoomPath() {
        val canceller = BoseNlmsEchoCanceller()
        val room = EchoRoom(roomImpulseResponse())
        for (n in 0 until 24_000) {
            val ref = multiToneReference(n)
            canceller.processSample(room.echo(ref), ref)
        }
        assertTrue("multi-tone ERLE was ${canceller.erleDb}", canceller.erleDb > 15f)
        assertTrue(canceller.filterWeights.all { it.isFinite() })
        assertTrue(canceller.weightEnergy > 0f)
    }

    @Test
    fun erleMetersAreConsistentWithEachOther() {
        val rig = convergedRig()
        val db = rig.canceller.erleDb
        assertTrue(db > 15f)
        val expectedLinear = 10f.pow(db / 10f)
        assertClose(expectedLinear, rig.canceller.erleLinear, expectedLinear * 0.02f + 1e-3f)
        assertTrue(rig.canceller.cumulativeErleDb > 15f)
        assertTrue(rig.canceller.micPower > rig.canceller.residualPower)
        assertTrue(rig.canceller.micPower > 0f)
    }

    @Test
    fun filterWeightsPropertyReturnsDefensiveCopy() {
        val rig = convergedRig()
        val copy = rig.canceller.filterWeights
        val before = rig.canceller.filterWeights
        copy[0] = 99f
        assertArrayEquals(before, rig.canceller.filterWeights, 0f)
        val copy2 = rig.canceller.copyFilterWeights()
        copy2[4] = -99f
        assertArrayEquals(before, rig.canceller.filterWeights, 0f)
        assertTrue(copy !== copy2)
    }

    @Test
    fun weightEnergyMatchesManualSumOfSquares() {
        val rig = convergedRig(samples = 4_000)
        val weights = rig.canceller.filterWeights
        var sum = 0.0
        for (w in weights) sum += w.toDouble() * w.toDouble()
        assertClose(sum.toFloat(), rig.canceller.weightEnergy, 1e-5f)
        assertTrue(rig.canceller.weightEnergy > 0f)
    }

    @Test
    fun resetClearsFilterMetersAndCounters() {
        val rig = convergedRig()
        val canceller = rig.canceller
        assertTrue(canceller.weightEnergy > 0f)
        assertTrue(canceller.processedSamples > 0L)
        assertTrue(canceller.erleDb > 0f)
        canceller.nearEndSpeechActive = true

        canceller.reset()

        assertEquals(0L, canceller.processedSamples)
        assertEquals(0f, canceller.weightEnergy, 0f)
        assertEquals(0f, canceller.erleDb, 0f)
        assertEquals(0f, canceller.cumulativeErleDb, 0f)
        assertEquals(1f, canceller.erleLinear, 0f)
        assertEquals(0f, canceller.micPower, 0f)
        assertEquals(0f, canceller.residualPower, 0f)
        assertEquals(0, canceller.divergenceResetCount)
        assertEquals(0, canceller.nonFiniteInputSamples)
        assertEquals(-1L, canceller.lastDivergenceSampleIndex)
        assertFalse(canceller.nearEndSpeechActive)
        assertFalse(canceller.doubleTalkDetected)
        assertFalse(canceller.adaptationActive)
        assertTrue(canceller.filterWeights.all { it == 0f })
        // Filter can converge again after a full reset.
        val room = EchoRoom(roomImpulseResponse())
        val rng = Lcg(41L)
        repeat(12_000) {
            val ref = rng.nextFloat() * 0.3f
            canceller.processSample(room.echo(ref), ref)
        }
        assertTrue(canceller.erleDb > 15f)
    }

    @Test
    fun resetFilterClearsWeightsButPreservesMetersAndCounters() {
        val rig = convergedRig()
        val canceller = rig.canceller
        val processedBefore = canceller.processedSamples
        val micPowerBefore = canceller.micPower
        val residualBefore = canceller.residualPower
        canceller.resetFilter()
        assertEquals(0f, canceller.weightEnergy, 0f)
        assertTrue(canceller.filterWeights.all { it == 0f })
        assertEquals(processedBefore, canceller.processedSamples)
        assertEquals(micPowerBefore, canceller.micPower, 0f)
        assertEquals(residualBefore, canceller.residualPower, 0f)
        assertFalse(canceller.adaptationActive)
        assertFalse(canceller.nearEndSpeechActive)
    }

    @Test
    fun resetErleClearsOnlyMeters() {
        val rig = convergedRig()
        val canceller = rig.canceller
        val weightsBefore = canceller.filterWeights
        val processedBefore = canceller.processedSamples
        canceller.resetErle()
        assertEquals(0f, canceller.erleDb, 0f)
        assertEquals(0f, canceller.cumulativeErleDb, 0f)
        assertEquals(0f, canceller.micPower, 0f)
        assertEquals(0f, canceller.residualPower, 0f)
        assertEquals(1f, canceller.erleLinear, 0f)
        assertArrayEquals(weightsBefore, canceller.filterWeights, 0f)
        assertEquals(processedBefore, canceller.processedSamples)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  DOUBLE-TALK DETECTOR & ADAPTATION FREEZE
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun echoOnlySingleTalkNeverFlagsDoubleTalk() {
        val rig = convergedRig(samples = 12_000)
        val rng = rig.rng
        repeat(4_000) {
            val ref = rng.nextFloat() * 0.3f
            rig.canceller.processSample(rig.room.echo(ref), ref)
            assertFalse(rig.canceller.nearEndSpeechActive)
            assertFalse(rig.canceller.doubleTalkDetected)
            assertTrue(rig.canceller.adaptationActive)
        }
    }

    @Test
    fun geigelAndCorrelationMetricsDetectNearEndSpeech() {
        val rig = convergedRig()
        val canceller = rig.canceller
        // Sanity: echo-only correlation is near +1.
        val r0 = rig.rng.nextFloat() * 0.3f
        canceller.processSample(rig.room.echo(r0), r0)
        assertTrue(
            "echo-only correlation was ${canceller.correlationCoefficient}",
            canceller.correlationCoefficient > 0.9f,
        )

        var sawDoubleTalk = false
        var sawGeigelExceeded = false
        var sawLowCorrelation = false
        for (n in 0 until 4_800) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(n)
            canceller.processSample(mic, ref)
            if (canceller.doubleTalkDetected) {
                sawDoubleTalk = true
                if (canceller.geigelStatistic > 0.5f) sawGeigelExceeded = true
                if (abs(canceller.correlationCoefficient) < 0.85f) sawLowCorrelation = true
            }
        }
        assertTrue("near-end speech should be detected", sawDoubleTalk)
        assertTrue("Geigel statistic should cross its threshold", sawGeigelExceeded)
        assertTrue("normalized correlation should drop below threshold", sawLowCorrelation)
        assertTrue(canceller.nearEndSpeechActive)
    }

    @Test
    fun doubleTalkFreezesAdaptationAndWeightsAreBitFrozen() {
        val rig = convergedRig()
        val canceller = rig.canceller
        val onsetSamples = runUntilNearEnd(rig, 4_800)
        assertTrue("near-end speech should activate freeze, took $onsetSamples samples", canceller.nearEndSpeechActive)
        assertTrue("detection should occur within a few milliseconds", onsetSamples < 240)

        val frozenWeights = canceller.filterWeights
        val frozenEnergy = canceller.weightEnergy
        var n = onsetSamples
        repeat(2_400) { i ->
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(n + i)
            canceller.processSample(mic, ref)
            assertTrue(canceller.nearEndSpeechActive)
            assertFalse("adaptation must be frozen during double talk", canceller.adaptationActive)
        }
        assertArrayEquals(frozenWeights, canceller.filterWeights, 0f)
        assertEquals(frozenEnergy, canceller.weightEnergy, 0f)
    }

    @Test
    fun freshFilterFreezesNearEndSpeechEvenWithoutEchoPath() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(83L)
        var firstActive = -1
        var adaptiveAfterActive = 0
        for (n in 0 until 4_800) {
            val ref = rng.nextFloat() * 0.3f
            canceller.processSample(nearEndSpeech(n), ref)
            if (canceller.nearEndSpeechActive) {
                if (firstActive < 0) firstActive = n
                if (canceller.adaptationActive) adaptiveAfterActive++
            }
        }
        assertTrue("near-end speech should be detected, firstActive=$firstActive", firstActive in 0..600)
        assertTrue(canceller.nearEndSpeechActive)
        assertEquals(0, adaptiveAfterActive)
        assertTrue(canceller.filterWeights.all { it.isFinite() })
    }

    @Test
    fun moderateNearEndSpeechStillFreezesAdaptation() {
        val rig = convergedRig()
        val canceller = rig.canceller
        var sawNearEnd = false
        for (n in 0 until 4_800) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(n, scale = 0.6f)
            canceller.processSample(mic, ref)
            if (canceller.nearEndSpeechActive) sawNearEnd = true
        }
        assertTrue("moderate-level near-end speech should be detected", sawNearEnd)
    }

    @Test
    fun adaptationResumesAfterDoubleTalkAndHoldExpire() {
        val rig = convergedRig()
        val canceller = rig.canceller
        runUntilNearEnd(rig, 4_800)
        assertTrue(canceller.nearEndSpeechActive)
        // Keep double-talking briefly so detection is solidly latched.
        var n = 0
        repeat(240) {
            val ref = rig.rng.nextFloat() * 0.3f
            canceller.processSample(rig.room.echo(ref) + nearEndSpeech(n++), ref)
        }
        // Back to echo-only; wait for the hold timer to expire.
        var samplesUntilResume = -1
        for (i in 0 until 1_000) {
            val ref = rig.rng.nextFloat() * 0.3f
            canceller.processSample(rig.room.echo(ref), ref)
            if (!canceller.nearEndSpeechActive && canceller.adaptationActive) {
                samplesUntilResume = i
                break
            }
        }
        assertTrue("adaptation should resume after hold, resumed at $samplesUntilResume", samplesUntilResume >= 0)
        assertFalse(canceller.doubleTalkDetected)
    }

    @Test
    fun doubleTalkHoldExtendsFreezeAfterSpeechStops() {
        val rig = convergedRig()
        val canceller = rig.canceller
        runUntilNearEnd(rig, 4_800)
        var n = 0
        repeat(240) {
            val ref = rig.rng.nextFloat() * 0.3f
            canceller.processSample(rig.room.echo(ref) + nearEndSpeech(n++), ref)
        }
        assertTrue(canceller.nearEndSpeechActive)
        // Same rig with a canceller whose hold is known from config.
        val holdSamples = (EchoCancellerConfig().doubleTalkHoldMs * FS / 1_000f).toInt()
        var activeSamples = 0
        while (canceller.nearEndSpeechActive && activeSamples < 1_000) {
            val ref = rig.rng.nextFloat() * 0.3f
            canceller.processSample(rig.room.echo(ref), ref)
            if (canceller.nearEndSpeechActive) activeSamples++
        }
        assertTrue(
            "hold freeze should last at least $holdSamples samples, lasted $activeSamples",
            activeSamples >= holdSamples,
        )
        assertTrue("hold freeze lasted too long: $activeSamples", activeSamples < holdSamples + 400)
    }

    @Test
    fun manualNearEndSpeechOverrideFreezesWeights() {
        val rig = convergedRig()
        val canceller = rig.canceller
        val before = canceller.filterWeights
        canceller.nearEndSpeechActive = true
        assertTrue(canceller.nearEndSpeechActive)
        repeat(1_000) {
            val ref = rig.rng.nextFloat() * 0.3f
            canceller.processSample(rig.room.echo(ref), ref)
            assertFalse(canceller.adaptationActive)
        }
        assertArrayEquals(before, canceller.filterWeights, 0f)
        canceller.nearEndSpeechActive = false
        assertFalse(canceller.nearEndSpeechActive)
        repeat(200) {
            val ref = rig.rng.nextFloat() * 0.3f
            canceller.processSample(rig.room.echo(ref), ref)
            assertTrue(canceller.adaptationActive)
        }
        assertTrue(arraysDiffer(before, canceller.filterWeights))
    }

    private fun arraysDiffer(a: FloatArray, b: FloatArray): Boolean {
        if (a.size != b.size) return true
        for (i in a.indices) if (a[i] != b[i]) return true
        return false
    }

    @Test
    fun adaptationEnabledFalseFreezesWeightsButStillOutputsResidual() {
        val rig = convergedRig()
        val canceller = rig.canceller
        val before = canceller.filterWeights
        canceller.adaptationEnabled = false
        repeat(500) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref)
            val out = canceller.processSample(mic, ref)
            assertTrue(out.isFinite())
            assertFalse(canceller.adaptationActive)
            assertTrue(abs(out) < abs(mic) + 0.1f)
        }
        assertArrayEquals(before, canceller.filterWeights, 0f)
        canceller.adaptationEnabled = true
        repeat(200) {
            val ref = rig.rng.nextFloat() * 0.3f
            canceller.processSample(rig.room.echo(ref), ref)
            assertTrue(canceller.adaptationActive)
        }
        assertTrue(arraysDiffer(before, canceller.filterWeights))
    }

    @Test
    fun doubleTalkDetectionDisabledConfigNeverFreezes() {
        val config = EchoCancellerConfig(doubleTalkDetectionEnabled = false)
        val rig = convergedRig(config)
        val canceller = rig.canceller
        val before = canceller.filterWeights
        var anyAdapted = false
        for (n in 0 until 2_400) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(n)
            canceller.processSample(mic, ref)
            assertFalse(canceller.nearEndSpeechActive)
            assertFalse(canceller.doubleTalkDetected)
            if (canceller.adaptationActive) anyAdapted = true
        }
        assertTrue("adaptation should remain enabled when DTD is disabled", anyAdapted)
        assertTrue(arraysDiffer(before, canceller.filterWeights))
    }

    @Test
    fun convergedFilterSurvivesDoubleTalkEpisodeAndRecovers() {
        val rig = convergedRig()
        val canceller = rig.canceller
        val weightsBefore = canceller.filterWeights
        for (n in 0 until 4_800) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(n)
            canceller.processSample(mic, ref)
        }
        // Only the sub-millisecond detector onset may perturb weights slightly.
        assertTrue(
            "double-talk onset should barely disturb the filter",
            correlation(weightsBefore, canceller.filterWeights) > 0.97f,
        )
        // Echo-only again: filter should recover and residual should vanish.
        canceller.resetErle()
        var residualEnergy = 0.0
        var micEnergy = 0.0
        for (n in 0 until 16_000) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref)
            val out = canceller.processSample(mic, ref)
            if (n >= 14_000) {
                residualEnergy += out.toDouble() * out.toDouble()
                micEnergy += mic.toDouble() * mic.toDouble()
            }
        }
        val tailAttenuationDb = 10.0 * log10(max(residualEnergy, 1e-20) / micEnergy)
        assertTrue("tail attenuation after recovery was $tailAttenuationDb dB", tailAttenuationDb < -15.0)
        assertTrue(canceller.erleDb > 10f)
        assertTrue(correlation(canceller.filterWeights, roomImpulseResponse()) > 0.9f)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  NaN / Inf divergence guard
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun nonFiniteMicInputsProduceFiniteOutputs() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(51L)
        repeat(200) {
            val ref = rng.nextFloat() * 0.3f
            val bad = when (it % 3) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                else -> Float.NEGATIVE_INFINITY
            }
            val out = canceller.processSample(bad, ref)
            assertTrue("output must be finite", out.isFinite())
            assertTrue(canceller.filterWeights.all { w -> w.isFinite() })
        }
        assertTrue(canceller.nonFiniteInputSamples >= 200)
        assertEquals(0, canceller.divergenceResetCount)
    }

    @Test
    fun nonFiniteReferenceInputsProduceFiniteOutputs() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(53L)
        repeat(200) {
            val mic = rng.nextFloat() * 0.3f
            val bad = when (it % 3) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                else -> Float.NEGATIVE_INFINITY
            }
            val out = canceller.processSample(mic, bad)
            assertTrue("output must be finite", out.isFinite())
            assertTrue(canceller.filterWeights.all { w -> w.isFinite() })
        }
        assertTrue(canceller.nonFiniteInputSamples >= 200)
        assertEquals(0, canceller.divergenceResetCount)
    }

    @Test
    fun nonFiniteInputsDoNotPreventSubsequentConvergence() {
        val canceller = BoseNlmsEchoCanceller()
        canceller.processSample(Float.NaN, 0.2f)
        canceller.processSample(0.2f, Float.NaN)
        canceller.processSample(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)

        val room = EchoRoom(roomImpulseResponse())
        val rng = Lcg(59L)
        repeat(16_000) {
            val ref = rng.nextFloat() * 0.3f
            val out = canceller.processSample(room.echo(ref), ref)
            assertTrue(out.isFinite())
        }
        assertTrue("filter should still converge, ERLE=${canceller.erleDb}", canceller.erleDb > 15f)
    }

    @Test
    fun extremeAmplitudeOverflowTriggersDivergenceGuard() {
        val canceller = BoseNlmsEchoCanceller()
        val out = canceller.processSample(Float.MAX_VALUE, 1f)
        assertEquals(0f, out, 0f)
        assertEquals(1, canceller.divergenceResetCount)
        assertEquals(1L, canceller.processedSamples)
        assertEquals(0L, canceller.lastDivergenceSampleIndex)
        assertEquals(0f, canceller.weightEnergy, 0f)
        assertTrue(canceller.filterWeights.all { it == 0f })
        assertEquals(0f, canceller.erleDb, 0f)
        assertEquals(0f, canceller.cumulativeErleDb, 0f)
    }

    @Test
    fun overflowReferenceTriggersDivergenceGuard() {
        val canceller = BoseNlmsEchoCanceller()
        // x^2 overflows Float to +Infinity -> guard must reset safely.
        val out = canceller.processSample(0.1f, 1e30f)
        assertEquals(0f, out, 0f)
        assertTrue(canceller.divergenceResetCount >= 1)
        assertTrue(canceller.filterWeights.all { it.isFinite() })
        assertTrue(canceller.weightEnergy.isFinite())
    }

    @Test
    fun tinyMaxWeightMagnitudeEnforcesGuardAndResetsWeights() {
        val config = EchoCancellerConfig(maxWeightMagnitude = 0.01f)
        val canceller = BoseNlmsEchoCanceller(config)
        val room = EchoRoom(roomImpulseResponse())
        val rng = Lcg(61L)
        var minEnergyAfterReset = 0f
        var sawReset = false
        repeat(3_000) {
            val ref = rng.nextFloat() * 0.3f
            val out = canceller.processSample(room.echo(ref), ref)
            assertTrue(out.isFinite())
            assertTrue(canceller.filterWeights.all { w -> w.isFinite() && abs(w) <= 0.01f })
            if (canceller.divergenceResetCount > 0) {
                sawReset = true
                minEnergyAfterReset = minOf(minEnergyAfterReset, canceller.weightEnergy)
            }
        }
        assertTrue("weight clamp should have tripped", sawReset)
        assertTrue(canceller.divergenceResetCount >= 1)
        assertTrue(canceller.weightEnergy.isFinite())
        assertTrue(minEnergyAfterReset >= 0f)
    }

    @Test
    fun divergenceResetRecoversOnNextSamples() {
        val canceller = BoseNlmsEchoCanceller()
        canceller.processSample(0.3f, 0.4f)
        canceller.processSample(Float.MAX_VALUE, 1f)
        assertEquals(1, canceller.divergenceResetCount)

        // Fresh state should adapt cleanly after the guard reset.
        val room = EchoRoom(roomImpulseResponse())
        val rng = Lcg(67L)
        repeat(12_000) {
            val ref = rng.nextFloat() * 0.3f
            val out = canceller.processSample(room.echo(ref), ref)
            assertTrue(out.isFinite())
        }
        assertTrue("ERLE after recovery was ${canceller.erleDb}", canceller.erleDb > 15f)
        assertEquals(1, canceller.divergenceResetCount)
    }

    @Test
    fun processBlockKeepsFiniteOutputsWithMixedNanAndInf() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(71L)
        val count = 512
        val mic = FloatArray(count) { i ->
            when {
                i == 10 -> Float.NaN
                i == 20 -> Float.POSITIVE_INFINITY
                i == 30 -> Float.NEGATIVE_INFINITY
                else -> rng.nextFloat() * 0.3f
            }
        }
        val ref = FloatArray(count) { i ->
            when {
                i == 40 -> Float.NaN
                i == 50 -> Float.POSITIVE_INFINITY
                i == 60 -> Float.MAX_VALUE
                else -> rng.nextFloat() * 0.3f
            }
        }
        val out = FloatArray(count)
        canceller.processBlock(mic, ref, out, count)
        out.forEachIndexed { index, value ->
            assertTrue("output[$index] must be finite, was $value", value.isFinite())
        }
        assertTrue(canceller.filterWeights.all { it.isFinite() })
        assertEquals(count.toLong(), canceller.processedSamples)
        assertTrue(canceller.nonFiniteInputSamples >= 5)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Allocation-free hot path
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun processBlockDoesNotAllocateOnTheAudioThread() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(73L)
        val count = 256
        val mic = FloatArray(count) { rng.nextFloat() * 0.2f }
        val ref = FloatArray(count) { rng.nextFloat() * 0.2f }
        val out = FloatArray(count)

        repeat(10) { canceller.processBlock(mic, ref, out, count) }

        val reader = threadAllocatedBytesReader() ?: return
        val before = reader()
        var checksum = 0f
        repeat(500) {
            canceller.processBlock(mic, ref, out, count)
            checksum += out[0]
        }
        val after = reader()
        assertTrue("checksum must stay finite", checksum.isFinite())
        assertTrue("processBlock allocated ${after - before} bytes", after - before < 1_024L)
    }

    @Test
    fun processSampleDoesNotAllocateOnTheAudioThread() {
        val canceller = BoseNlmsEchoCanceller()
        val rng = Lcg(79L)
        val mic = FloatArray(128) { rng.nextFloat() * 0.2f }
        val ref = FloatArray(128) { rng.nextFloat() * 0.2f }

        repeat(10) {
            for (i in 0 until 128) canceller.processSample(mic[i], ref[i])
        }

        val reader = threadAllocatedBytesReader() ?: return
        val before = reader()
        var checksum = 0f
        var i = 0
        while (i < 20_000) {
            val idx = i and 127
            checksum += canceller.processSample(mic[idx], ref[idx])
            i++
        }
        val after = reader()
        assertTrue("checksum must stay finite", checksum.isFinite())
        assertTrue("processSample allocated ${after - before} bytes", after - before < 1_024L)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  BargeInConfig validation & detector geometry
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun bargeInConfigDefaultsMatchSpecification() {
        val config = BargeInConfig()
        assertEquals(24_000f, config.sampleRateHz, 0f)
        assertEquals(-42f, config.residualThresholdDb, 0f)
        assertEquals(80f, config.minSpeechMs, 0f)
        assertEquals(10f, config.frameMs, 0f)
        assertEquals(120f, config.releaseMs, 0f)
        assertEquals(-48f, config.releaseThresholdDb, 0f)
        // Custom threshold derives release hysteresis from the configured threshold.
        val custom = BargeInConfig(residualThresholdDb = -30f)
        assertEquals(-36f, custom.releaseThresholdDb, 0f)
    }

    @Test
    fun bargeInConfigRejectsInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(sampleRateHz = 7_999f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(sampleRateHz = 96_001f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(sampleRateHz = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(residualThresholdDb = -121f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(residualThresholdDb = 1f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(residualThresholdDb = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(minSpeechMs = 0f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(minSpeechMs = 5_001f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(minSpeechMs = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(frameMs = 0f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(frameMs = 101f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(frameMs = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(releaseMs = -1f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(releaseMs = 5_001f) }
        assertThrows(IllegalArgumentException::class.java) { BargeInConfig(releaseMs = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) {
            BargeInConfig(residualThresholdDb = -42f, releaseThresholdDb = -42f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BargeInConfig(residualThresholdDb = -42f, releaseThresholdDb = -30f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BargeInConfig(residualThresholdDb = -42f, releaseThresholdDb = -141f)
        }
    }

    @Test
    fun bargeInDetectorComputesFrameGeometry() {
        val default = BargeInDetector()
        assertEquals(240, default.frameSamples)
        assertEquals(10f, default.frameDurationMs, 0f)
        assertEquals(8, default.requiredSpeechFrames)
        assertEquals(12, default.releaseFrames)
        // Sustained speech requirement: 8 frames * 10 ms = 80 ms.
        assertEquals(80f, default.requiredSpeechFrames * default.frameDurationMs, 0f)
        assertFalse(default.playbackActive)
        assertFalse(default.isLatched)
        assertEquals(0, default.triggerCount)
        assertNull(default.lastTrigger)

        val custom = BargeInDetector(
            BargeInConfig(sampleRateHz = 48_000f, frameMs = 5f, minSpeechMs = 85f, releaseMs = 50f),
        )
        assertEquals(240, custom.frameSamples)
        assertEquals(5f, custom.frameDurationMs, 0f)
        assertEquals(17, custom.requiredSpeechFrames) // ceil(85 / 5)
        assertEquals(10, custom.releaseFrames)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  BargeInDetector behavior
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun bargeInDoesNotTriggerWhenPlaybackInactive() {
        val detector = BargeInDetector()
        assertFalse(feedSine(detector, 4_800, amplitude = 0.2f))
        assertEquals(0, detector.triggerCount)
        assertNull(detector.lastTrigger)
        assertFalse(detector.isLatched)
        assertEquals(0, detector.consecutiveSpeechFrames)
        assertEquals(0f, detector.sustainedSpeechMs, 0f)
        assertEquals(4_800L, detector.processedSamples)
    }

    @Test
    fun bargeInDoesNotTriggerForResidualBelowThreshold() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        // -49 dBFS sine is below the -42 dBFS speech threshold.
        assertFalse(feedSine(detector, 12_000, amplitude = 0.005f))
        assertEquals(0, detector.triggerCount)
        assertNull(detector.lastTrigger)
        assertFalse(detector.isLatched)
        assertEquals(0, detector.consecutiveSpeechFrames)
        // 100 frames of 10 ms = 1 s, last frame level should be reported in dBFS.
        assertTrue(detector.lastFrameResidualDb > -52f && detector.lastFrameResidualDb < -46f)
    }

    @Test
    fun bargeInDoesNotTriggerBefore80MsOfSustainedSpeech() {
        val detector = BargeInDetector()
        detector.playbackActive = true

        // 70 ms = 7 frames, still short of the 80 ms requirement.
        assertFalse(feedSine(detector, 7 * 240, amplitude = 0.2f))
        assertEquals(0, detector.triggerCount)
        assertNull(detector.lastTrigger)
        assertEquals(7, detector.consecutiveSpeechFrames)
        assertEquals(70f, detector.sustainedSpeechMs, 1e-3f)
        assertFalse(detector.isLatched)

        // 79.96 ms (one sample short of the 8th frame).
        assertFalse(feedSine(detector, 239, amplitude = 0.2f, startSample = 7 * 240))
        assertEquals(0, detector.triggerCount)
        assertNull(detector.lastTrigger)
    }

    @Test
    fun bargeInTriggersAfter80MsOfSustainedSpeechDuringPlayback() {
        val detector = BargeInDetector()
        detector.playbackActive = true

        assertFalse(feedSine(detector, 7 * 240, amplitude = 0.2f))
        assertEquals(0, detector.triggerCount)

        // The 1920th sample completes frame 8 (80 ms) and fires synchronously.
        assertTrue(feedSine(detector, 240, amplitude = 0.2f, startSample = 7 * 240))
        assertEquals(1, detector.triggerCount)
        assertTrue(detector.isLatched)
        val trigger = detector.lastTrigger
        assertNotNull(trigger)
        assertEquals(1_920L, trigger!!.sampleIndex)
        assertEquals(8, trigger.frameCount)
        assertEquals(80f, trigger.sustainedMs, 1e-3f)
        assertEquals(80f, trigger.playbackElapsedMs, 1e-3f)
        assertTrue("residual db ${trigger.residualDb}", trigger.residualDb in -18f..-16.5f)
    }

    @Test
    fun bargeInCallbackFiresSynchronouslyInSameSample() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        val callbacks = ArrayList<BargeInTrigger>()
        var callbackSawDetectorCount = -1L
        var callbackInvokedBeforeReturn = false
        detector.onBargeIn = { trigger ->
            callbacks.add(trigger)
            callbackSawDetectorCount = detector.processedSamples
            callbackInvokedBeforeReturn = true
        }

        var firedAtIndex = -1
        for (i in 0 until 2_400) {
            val sample = sineSample(i, 0.2f, 100f, FS)
            if (detector.processSample(sample)) {
                firedAtIndex = i
                assertTrue("callback must run synchronously before processSample returns", callbackInvokedBeforeReturn)
            }
            if (firedAtIndex >= 0) break
        }

        assertEquals(1_919, firedAtIndex)
        assertEquals(1, callbacks.size)
        assertEquals(1_920L, callbackSawDetectorCount)
        assertEquals(callbacks[0].sampleIndex, detector.processedSamples)
        // Trigger is delivered on the exact sample that completes 80 ms; the
        // only latency is the frame boundary (0 samples here, < 10 ms worst case).
        val latencyFromSustainedBoundarySamples = (firedAtIndex + 1) - 1_920
        assertEquals(0, latencyFromSustainedBoundarySamples)
        assertTrue("latency must be under 10 ms", latencyFromSustainedBoundarySamples < 240)
    }

    @Test
    fun bargeInCallbackIsOptionalAndProcessSampleReturnsTriggerFlag() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        var firedCount = 0
        repeat(1_920) { i ->
            if (detector.processSample(sineSample(i, 0.2f, 100f, FS))) firedCount++
        }
        assertEquals(1, firedCount)
        assertEquals(1, detector.triggerCount)
        // Callback assigned after trigger only fires on subsequent triggers.
        var callbackCount = 0
        detector.onBargeIn = { callbackCount++ }
        feedSine(detector, 2_400, amplitude = 0.2f, startSample = 1_920)
        assertEquals(0, callbackCount)
    }

    @Test
    fun bargeInProcessSampleTriggerReturnsSnapshotOnFireSample() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        var trigger: BargeInTrigger? = null
        for (i in 0 until 2_400) {
            val fired = detector.processSampleTrigger(sineSample(i, 0.2f, 100f, FS))
            if (fired != null) {
                trigger = fired
                assertEquals(1_919, i)
                break
            }
        }
        assertNotNull(trigger)
        assertEquals(1_920L, trigger!!.sampleIndex)
        assertTrue(detector.isBargeInActive)
        assertTrue(detector.isLatched)
        assertNull(detector.processSampleTrigger(0f))
    }

    @Test
    fun bargeInLatchesOneTriggerPerUtterance() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f))
        val firstTrigger = detector.lastTrigger
        assertNotNull(firstTrigger)
        assertEquals(1, detector.triggerCount)

        // Continuing loud speech must not re-fire while latched.
        assertFalse(feedSine(detector, 7_200, amplitude = 0.2f, startSample = 1_920))
        assertEquals(1, detector.triggerCount)
        assertTrue(detector.isLatched)
        assertEquals(firstTrigger, detector.lastTrigger)
        assertEquals(0, detector.consecutiveSpeechFrames)
    }

    @Test
    fun bargeInRearmsAfterResidualReleaseAndFiresAgain() {
        val config = BargeInConfig(releaseMs = 20f) // 2 frames below release threshold
        val detector = BargeInDetector(config)
        detector.playbackActive = true
        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f))
        assertEquals(1, detector.triggerCount)

        // One quiet frame is not enough to re-arm.
        assertFalse(feedSilence(detector, 240))
        assertTrue(detector.isLatched)
        assertFalse(feedSilence(detector, 240))
        assertFalse(detector.isLatched)
        assertEquals(1, detector.triggerCount)

        // Next sustained utterance fires a second independent trigger.
        assertFalse(feedSine(detector, 7 * 240, amplitude = 0.2f, startSample = 2_400))
        assertTrue(feedSine(detector, 240, amplitude = 0.2f, startSample = 9 * 240))
        assertEquals(2, detector.triggerCount)
        assertEquals(4_320L, detector.lastTrigger!!.sampleIndex)
        assertEquals(180f, detector.lastTrigger!!.playbackElapsedMs, 1e-3f)
    }

    @Test
    fun bargeInRearmsWhenPlaybackStopsAndRestarts() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f))
        assertEquals(1, detector.triggerCount)
        assertTrue(detector.isLatched)

        detector.playbackActive = false
        assertFalse(detector.isLatched)
        assertFalse(feedSine(detector, 4_800, amplitude = 0.2f))
        assertEquals(1, detector.triggerCount)

        detector.playbackActive = true
        assertEquals(0f, detector.playbackElapsedMs, 0f)
        assertFalse(feedSine(detector, 7 * 240, amplitude = 0.2f))
        assertTrue(feedSine(detector, 240, amplitude = 0.2f, startSample = 7 * 240))
        assertEquals(2, detector.triggerCount)
    }

    @Test
    fun bargeInIntermittentShortBurstsDoNotTrigger() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        var fired = false
        // 50 ms bursts (5 frames) separated by 20 ms silence (2 frames), x10.
        repeat(10) {
            if (feedSine(detector, 5 * 240, amplitude = 0.2f)) fired = true
            if (feedSilence(detector, 2 * 240)) fired = true
        }
        assertFalse(fired)
        assertEquals(0, detector.triggerCount)
        assertNull(detector.lastTrigger)
        assertFalse(detector.isLatched)
    }

    @Test
    fun bargeInSilenceDipResetsSustainedFrameCount() {
        val detector = BargeInDetector()
        detector.playbackActive = true

        // 6 speech frames (60 ms), then one silent frame resets the run.
        assertFalse(feedSine(detector, 6 * 240, amplitude = 0.2f))
        assertEquals(6, detector.consecutiveSpeechFrames)
        assertFalse(feedSilence(detector, 240))
        assertEquals(0, detector.consecutiveSpeechFrames)
        assertEquals(0f, detector.sustainedSpeechMs, 0f)

        // Another 6 frames still must not trigger (would have been 12 if merged).
        assertFalse(feedSine(detector, 6 * 240, amplitude = 0.2f, startSample = 1_680))
        assertEquals(0, detector.triggerCount)
        assertEquals(6, detector.consecutiveSpeechFrames)
        assertTrue(feedSine(detector, 2 * 240, amplitude = 0.2f, startSample = 3_120))
        assertEquals(1, detector.triggerCount)
        assertEquals(8, detector.lastTrigger!!.frameCount)
    }

    @Test
    fun bargeInUsesHysteresisBetweenSpeechAndReleaseThresholds() {
        val detector = BargeInDetector(BargeInConfig(releaseMs = 20f))
        detector.playbackActive = true

        // -45 dBFS sits between the -48 dB release and -42 dB speech thresholds.
        // Before latching it does not count as speech.
        assertFalse(feedSine(detector, 12_000, amplitude = 0.00795f))
        assertEquals(0, detector.consecutiveSpeechFrames)
        assertEquals(0, detector.triggerCount)

        // Latch a real trigger first.
        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f, startSample = 12_000))
        assertEquals(1, detector.triggerCount)

        // Sustained -45 dBFS never drops below the -48 dB release threshold,
        // so it must NOT re-arm even after several release windows.
        assertFalse(feedSine(detector, 12_000, amplitude = 0.00795f, startSample = 13_920))
        assertTrue(detector.isLatched)
        assertEquals(1, detector.triggerCount)

        // Real silence re-arms after two frames, and a new utterance fires again.
        assertFalse(feedSilence(detector, 2 * 240))
        assertFalse(detector.isLatched)
        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f))
        assertEquals(2, detector.triggerCount)
    }

    @Test
    fun bargeInResetClearsAllState() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f))
        assertEquals(1, detector.triggerCount)
        detector.processSample(Float.NaN)
        assertTrue(detector.nonFiniteInputSamples >= 1)

        detector.reset()

        assertFalse(detector.playbackActive)
        assertFalse(detector.isLatched)
        assertEquals(0, detector.triggerCount)
        assertNull(detector.lastTrigger)
        assertEquals(0L, detector.processedSamples)
        assertEquals(0, detector.consecutiveSpeechFrames)
        assertEquals(0f, detector.sustainedSpeechMs, 0f)
        assertEquals(0f, detector.playbackElapsedMs, 0f)
        assertEquals(0, detector.nonFiniteInputSamples)
        assertEquals(-120f, detector.lastFrameResidualDb, 0f)
    }

    @Test
    fun bargeInResetDetectionClearsLatchButKeepsTriggerHistory() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f))
        val firstTrigger = detector.lastTrigger
        assertNotNull(firstTrigger)
        assertEquals(1, detector.triggerCount)

        detector.resetDetection()
        assertFalse(detector.isLatched)
        assertEquals(1, detector.triggerCount)
        assertEquals(firstTrigger, detector.lastTrigger)
        assertTrue(detector.playbackActive)
        assertEquals(0, detector.consecutiveSpeechFrames)

        assertTrue(feedSine(detector, 1_920, amplitude = 0.2f, startSample = 1_920))
        assertEquals(2, detector.triggerCount)
    }

    @Test
    fun bargeInProcessBlockCountsTriggersAndValidatesCount() {
        val detector = BargeInDetector(BargeInConfig(releaseMs = 20f))
        detector.playbackActive = true
        val count = 1_920 + 480 + 1_920
        val residual = FloatArray(count) { i ->
            val inFirst = i < 1_920
            val inGap = i in 1_920 until (1_920 + 480)
            val secondLocal = i - (1_920 + 480)
            if (inFirst || (!inGap && secondLocal >= 0)) {
                sineSample(if (inFirst) i else secondLocal, 0.2f, 100f, FS)
            } else {
                0f
            }
        }
        assertEquals(2, detector.processBlock(residual, count))
        assertEquals(2, detector.triggerCount)

        val detector2 = BargeInDetector()
        detector2.playbackActive = true
        assertThrows(IllegalArgumentException::class.java) { detector2.processBlock(residual, -1) }
        assertThrows(IllegalArgumentException::class.java) { detector2.processBlock(residual, count + 1) }
        assertEquals(0, detector2.processBlock(residual, 0))
        assertEquals(0L, detector2.processedSamples)
    }

    @Test
    fun bargeInSanitizesNonFiniteResidualSamples() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        var fired = false
        repeat(4_800) { i ->
            val bad = when (i % 3) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                else -> Float.NEGATIVE_INFINITY
            }
            if (detector.processSample(bad)) fired = true
        }
        assertFalse(fired)
        assertEquals(0, detector.triggerCount)
        assertEquals(4_800, detector.nonFiniteInputSamples)
        assertEquals(0, detector.consecutiveSpeechFrames)
        assertEquals(-120f, detector.lastFrameResidualDb, 0f)
    }

    @Test
    fun bargeInCustomFrameLengthAndMinSpeechAreRespected() {
        val config = BargeInConfig(
            sampleRateHz = 48_000f,
            residualThresholdDb = -40f,
            minSpeechMs = 20f,
            frameMs = 5f,
            releaseMs = 25f,
        )
        val detector = BargeInDetector(config)
        detector.playbackActive = true
        assertEquals(240, detector.frameSamples)
        assertEquals(4, detector.requiredSpeechFrames)

        assertFalse(feedSine(detector, 3 * 240, amplitude = 0.2f, frequencyHz = 1_000f, sampleRateHz = 48_000f))
        assertEquals(0, detector.triggerCount)
        assertEquals(3, detector.consecutiveSpeechFrames)
        assertTrue(feedSine(detector, 240, amplitude = 0.2f, frequencyHz = 1_000f, sampleRateHz = 48_000f, startSample = 720))
        assertEquals(1, detector.triggerCount)
        val trigger = detector.lastTrigger!!
        assertEquals(4, trigger.frameCount)
        assertEquals(20f, trigger.sustainedMs, 1e-3f)
        assertEquals(960L, trigger.sampleIndex)
        assertEquals(20f, trigger.playbackElapsedMs, 1e-3f)
    }

    @Test
    fun bargeInBlockProcessingDoesNotAllocateOnNonTriggerPath() {
        val detector = BargeInDetector()
        detector.playbackActive = true
        val buffer = FloatArray(240) { i -> sineSample(i, 0.001f, 100f, FS) } // -66 dBFS, no trigger
        repeat(20) { detector.processBlock(buffer, buffer.size) }

        val reader = threadAllocatedBytesReader() ?: return
        val before = reader()
        var triggers = 0
        repeat(500) { triggers += detector.processBlock(buffer, buffer.size) }
        val after = reader()
        assertEquals(0, triggers)
        assertTrue("barge-in processBlock allocated ${after - before} bytes", after - before < 1_024L)
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Full-duplex AEC + barge-in integration
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun fullDuplexEchoOnlyPlaybackNeverTriggersBargeIn() {
        val rig = convergedRig(samples = 16_000)
        val detector = BargeInDetector()
        detector.playbackActive = true
        var fired = false
        var nearEndEver = false
        for (i in 0 until 12_000) {
            val ref = rig.rng.nextFloat() * 0.3f
            val residual = rig.canceller.processSample(rig.room.echo(ref), ref)
            if (rig.canceller.nearEndSpeechActive) nearEndEver = true
            if (detector.processSample(residual)) fired = true
        }
        assertFalse("echo-only playback must never sound like barge-in", fired)
        assertEquals(0, detector.triggerCount)
        assertNull(detector.lastTrigger)
        assertFalse(nearEndEver)
    }

    @Test
    fun fullDuplexPipelineDetectsBargeInAndFreezesEchoFilter() {
        val rig = convergedRig(samples = 16_000)
        val canceller = rig.canceller
        val detector = BargeInDetector()
        detector.playbackActive = true
        val triggers = ArrayList<BargeInTrigger>()
        detector.onBargeIn = { triggers.add(it) }

        // Echo-only playback phase: no barge-in, filter stays adapted.
        val echoOnlySamples = 4_800
        for (i in 0 until echoOnlySamples) {
            val ref = rig.rng.nextFloat() * 0.3f
            val residual = canceller.processSample(rig.room.echo(ref), ref)
            assertFalse(detector.processSample(residual))
        }
        assertEquals(0, detector.triggerCount)
        assertTrue(canceller.adaptationActive)

        // Wearer begins talking over NeuTTS playback.
        var firstNearEndSample = -1
        var weightsAtFreeze: FloatArray? = null
        var triggerLocalSample = -1
        var lockedForAllRemainingSamples = true
        val speechSamples = 3_600
        for (i in 0 until speechSamples) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(i)
            val residual = canceller.processSample(mic, ref)
            if (canceller.nearEndSpeechActive) {
                if (firstNearEndSample < 0) {
                    firstNearEndSample = i
                    weightsAtFreeze = canceller.filterWeights
                } else if (canceller.adaptationActive) {
                    lockedForAllRemainingSamples = false
                }
            }
            if (detector.processSample(residual)) {
                triggerLocalSample = i
            }
        }

        assertTrue("AEC double-talk detector should fire", firstNearEndSample >= 0)
        assertTrue("AEC must detect near-end speech within a few ms", firstNearEndSample < 240)
        assertTrue("AEC adaptation must stay frozen for the whole utterance", lockedForAllRemainingSamples)
        assertTrue(canceller.nearEndSpeechActive)
        assertNotNull(weightsAtFreeze)
        assertArrayEquals(weightsAtFreeze!!, canceller.filterWeights, 0f)

        assertEquals("exactly one barge-in trigger expected", 1, triggers.size)
        assertEquals(1, detector.triggerCount)
        assertTrue("trigger should fire within 10 ms of the 80 ms boundary", triggerLocalSample >= 1_919)
        assertTrue("barge-in took ${triggerLocalSample + 1} samples (> 90 ms)", triggerLocalSample + 1 <= 2_400)

        val trigger = triggers[0]
        assertEquals(detector.lastTrigger, trigger)
        assertEquals(echoOnlySamples + 1_920L, trigger.sampleIndex)
        assertEquals(80f, trigger.sustainedMs, 1e-3f)
        assertTrue("post-AEC residual level ${trigger.residualDb} dBFS", trigger.residualDb > -42f)
        assertTrue(trigger.playbackElapsedMs > 80f)
        assertEquals(echoOnlySamples.toLong() + speechSamples, detector.processedSamples)
    }

    @Test
    fun fullDuplexBargeInStopsPlaybackAndDetectorCanTriggerAgain() {
        val rig = convergedRig(samples = 12_000)
        val canceller = rig.canceller
        val detector = BargeInDetector(BargeInConfig(releaseMs = 20f))
        detector.playbackActive = true

        // First barge-in.
        for (i in 0 until 2_400) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(i)
            val residual = canceller.processSample(mic, ref)
            detector.processSample(residual)
        }
        assertEquals(1, detector.triggerCount)

        // App stops playback in response to the trigger.
        detector.playbackActive = false
        assertFalse(detector.isLatched)

        // NeuTTS starts a new response later; echo-only playback should not
        // trigger, but a second user utterance should.
        detector.playbackActive = true
        var falseTrigger = false
        for (i in 0 until 2_400) {
            val ref = rig.rng.nextFloat() * 0.3f
            val residual = canceller.processSample(rig.room.echo(ref), ref)
            if (detector.processSample(residual)) falseTrigger = true
        }
        assertFalse(falseTrigger)

        for (i in 2_400 until 6_000) {
            val ref = rig.rng.nextFloat() * 0.3f
            val mic = rig.room.echo(ref) + nearEndSpeech(i)
            val residual = canceller.processSample(mic, ref)
            detector.processSample(residual)
        }
        assertEquals(2, detector.triggerCount)
        assertTrue(detector.lastTrigger!!.residualDb > -42f)
    }
}
