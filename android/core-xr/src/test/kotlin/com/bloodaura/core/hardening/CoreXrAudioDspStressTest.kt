package com.bloodaura.core.hardening

import com.bloodaura.core.audio.AcousticRoomSimulator
import com.bloodaura.core.audio.BoseNlmsEchoCanceller
import com.bloodaura.core.audio.EchoCancellerConfig
import com.bloodaura.core.audio.HeadQuaternion
import com.bloodaura.core.audio.HeadTrackedHrtfPanner
import com.bloodaura.core.audio.HrtfListener
import com.bloodaura.core.audio.HrtfSoundSource
import com.bloodaura.core.audio.HrtfSpatialFrame
import com.bloodaura.core.audio.ParametricEqEngine
import com.bloodaura.core.audio.RoomPreset
import com.bloodaura.core.audio.RoomVector3
import com.bloodaura.core.audio.RoomWall
import com.bloodaura.core.hardware.Vec3
import com.bloodaura.core.perf.FixedObjectPool
import com.bloodaura.core.perf.MutableVec3
import com.bloodaura.core.perf.PrimitiveFloatRingBuffer
import com.bloodaura.core.perf.PrimitiveLongRingBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Numerical stability and high-throughput stress coverage for the core XR audio
 * DSP pipeline and lock-free spatial hot-path primitives.
 */
class CoreXrAudioDspStressTest {

    // ── Echo canceller ──────────────────────────────────────────────────────

    @Test
    fun echoCancellerContinuous48kSoakWithNonFiniteSpikesStaysFinite() {
        val canceller = BoseNlmsEchoCanceller(
            EchoCancellerConfig(
                sampleRateHz = 24_000f,
                filterLength = 64,
            ),
        )
        val total = 48_000
        var finiteOutputs = 0
        var expectedNonFiniteInputs = 0

        for (i in 0 until total) {
            val t = i / 24_000.0
            var ref = (0.6 * sin(2.0 * PI * 440.0 * t)).toFloat()
            var mic = (0.24 * sin(2.0 * PI * 440.0 * t + 0.3)).toFloat()
            when (i) {
                12_000 -> {
                    mic = Float.NaN
                    expectedNonFiniteInputs++
                }
                16_000 -> {
                    ref = Float.POSITIVE_INFINITY
                    expectedNonFiniteInputs++
                }
                24_000 -> {
                    mic = Float.NEGATIVE_INFINITY
                    ref = Float.NaN
                    expectedNonFiniteInputs += 2
                }
                32_000 -> {
                    ref = Float.NEGATIVE_INFINITY
                    expectedNonFiniteInputs++
                }
                40_000 -> {
                    mic = Float.POSITIVE_INFINITY
                    expectedNonFiniteInputs++
                }
            }

            val out = canceller.processSample(mic, ref)
            assertTrue("non-finite output at sample $i: $out", out.isFinite())
            finiteOutputs++

            if (i % 4_000 == 0) {
                val weights = canceller.filterWeights
                assertTrue("non-finite weight during soak at $i", weights.all { it.isFinite() })
                assertTrue("weightEnergy non-finite at $i", canceller.weightEnergy.isFinite())
            }
        }

        assertEquals(total, finiteOutputs)
        assertEquals(total.toLong(), canceller.processedSamples)
        assertEquals(expectedNonFiniteInputs, canceller.nonFiniteInputSamples)

        val weights = canceller.filterWeights
        assertEquals(64, weights.size)
        assertTrue(
            "weights escaped divergence guard bound",
            weights.all { it.isFinite() && abs(it) <= canceller.config.maxWeightMagnitude },
        )
        assertTrue(canceller.weightEnergy.isFinite())
        assertTrue(canceller.micPower.isFinite())
        assertTrue(canceller.residualPower.isFinite())
        assertTrue(canceller.erleDb.isFinite())
        assertTrue(canceller.cumulativeErleDb.isFinite())
        assertTrue(canceller.erleLinear.isFinite())
    }

    @Test
    fun echoCancellerDivergenceGuardTriggersAndRecoversWithFiniteOutput() {
        val canceller = BoseNlmsEchoCanceller(
            EchoCancellerConfig(
                sampleRateHz = 24_000f,
                filterLength = 16,
                mu = 0.8f,
                epsilon = 1e-6f,
                leakage = 0f,
                doubleTalkDetectionEnabled = false,
                maxWeightMagnitude = 0.01f,
            ),
        )

        // A large residual relative to a unit reference drives the first tap far
        // past maxWeightMagnitude, exercising the divergence guard.
        repeat(5) { i ->
            val out = canceller.processSample(1f, 0.8f)
            assertTrue("divergence output must be finite at $i", out.isFinite())
            assertEquals(0f, out, 0f)
            assertTrue("weights must be reset after divergence", canceller.filterWeights.all { it == 0f })
        }

        assertTrue("divergence guard did not trigger", canceller.divergenceResetCount >= 5)
        assertEquals(canceller.processedSamples - 1L, canceller.lastDivergenceSampleIndex)
        assertEquals(0f, canceller.weightEnergy, 0f)

        // Resume with a small, well-conditioned signal plus non-finite spikes.
        val blockSize = 256
        val mic = FloatArray(blockSize) { i ->
            when (i) {
                32 -> Float.NaN
                128 -> Float.POSITIVE_INFINITY
                else -> (1e-4 * sin(2.0 * PI * 300.0 * i / 24_000.0)).toFloat()
            }
        }
        val ref = FloatArray(blockSize) { i ->
            when (i) {
                64 -> Float.NEGATIVE_INFINITY
                else -> sin(2.0 * PI * 300.0 * i / 24_000.0).toFloat()
            }
        }
        val out = FloatArray(blockSize)
        val nonFiniteBefore = canceller.nonFiniteInputSamples

        canceller.processBlock(mic, ref, out)

        assertTrue("recovery block produced non-finite output", out.all { it.isFinite() })
        assertEquals(nonFiniteBefore + 3, canceller.nonFiniteInputSamples)
        assertTrue(canceller.filterWeights.all { it.isFinite() })
        assertTrue(canceller.filterWeights.all { abs(it) <= 0.01f })
        assertTrue(canceller.weightEnergy.isFinite())
        assertTrue(canceller.erleDb.isFinite())
        assertTrue(canceller.micPower.isFinite())
        assertTrue(canceller.residualPower.isFinite())
    }

    @Test
    fun echoCancellerDoubleTalkFreezesFilterWeightsSafely() {
        // Manual near-end override (external VAD path) freezes weights bit-for-bit.
        val manual = BoseNlmsEchoCanceller(
            EchoCancellerConfig(
                sampleRateHz = 24_000f,
                filterLength = 32,
                doubleTalkDetectionEnabled = false,
            ),
        )
        for (i in 0 until 2_000) {
            val x = (0.5f * sin(2.0 * PI * 500.0 * i / 24_000.0)).toFloat()
            manual.processSample(0.3f * x, x)
        }
        val frozenWeights = manual.filterWeights
        assertTrue(frozenWeights.any { it != 0f })

        manual.nearEndSpeechActive = true
        assertTrue(manual.nearEndSpeechActive)
        for (i in 0 until 1_000) {
            val t = i / 24_000.0
            val ref = (0.5 * sin(2.0 * PI * 700.0 * t)).toFloat()
            val mic = (2.4 * sin(2.0 * PI * 1_100.0 * t + 1.1)).toFloat()
            val out = manual.processSample(mic, ref)
            assertTrue(out.isFinite())
            assertFalse("adaptation must be frozen during manual double-talk", manual.adaptationActive)
        }
        assertTrue("weights changed while manual double-talk was active", frozenWeights.contentEquals(manual.filterWeights))

        manual.nearEndSpeechActive = false
        var resumed = false
        for (i in 0 until 400) {
            val x = (0.5f * sin(2.0 * PI * 500.0 * i / 24_000.0)).toFloat()
            manual.processSample(0.3f * x, x)
            if (manual.adaptationActive) resumed = true
        }
        assertTrue("adaptation did not resume after double-talk cleared", resumed)
        assertTrue(manual.filterWeights.all { it.isFinite() })

        // Automatic Geigel + correlation detector freezes adaptation during loud,
        // uncorrelated near-end speech once the filter has converged.
        val auto = BoseNlmsEchoCanceller(
            EchoCancellerConfig(
                sampleRateHz = 24_000f,
                filterLength = 32,
                mu = 0.5f,
                doubleTalkDetectionEnabled = true,
                doubleTalkHoldMs = 10f,
            ),
        )
        for (i in 0 until 2_000) {
            val x = (0.6f * sin(2.0 * PI * 400.0 * i / 24_000.0)).toFloat()
            auto.processSample(0.5f * x, x)
        }
        assertTrue("filter failed to learn echo path", auto.weightEnergy > 1e-4f)
        assertFalse("double-talk should not be active on clean echo", auto.nearEndSpeechActive)

        var detectedAt = -1
        for (i in 0 until 600) {
            val t = i / 24_000.0
            val ref = (0.05 * sin(2.0 * PI * 200.0 * t)).toFloat()
            val mic = (2.0 * sin(2.0 * PI * 2_900.0 * t + 0.7)).toFloat()
            auto.processSample(mic, ref)
            if (auto.nearEndSpeechActive) {
                detectedAt = i
                break
            }
        }
        assertTrue("automatic double-talk detector did not engage", detectedAt >= 0)
        assertTrue(auto.doubleTalkDetected)

        val autoFrozen = auto.filterWeights
        for (i in 0 until 300) {
            val t = (i + detectedAt) / 24_000.0
            val ref = (0.05 * sin(2.0 * PI * 200.0 * t)).toFloat()
            val mic = (2.0 * sin(2.0 * PI * 2_900.0 * t + 0.7)).toFloat()
            val out = auto.processSample(mic, ref)
            assertTrue(out.isFinite())
            assertFalse("adaptation must stay frozen under automatic double-talk", auto.adaptationActive)
            assertTrue(
                "auto double-talk weights changed while frozen",
                autoFrozen.contentEquals(auto.filterWeights),
            )
        }
    }

    // ── Parametric EQ ───────────────────────────────────────────────────────

    @Test
    fun parametricEqExtremeBoostAndCut24kSoakStaysBoundedAndFinite() {
        val eq = ParametricEqEngine(sampleRateHz = 48_000f)
        val blockSize = 480
        val totalSamples = 24_000
        val ceiling = eq.limiter.ceilingLinear

        fun runSoak(gainDb: Float) {
            eq.setBandGainsDb(FloatArray(ParametricEqEngine.BAND_COUNT) { gainDb })
            assertEquals(ParametricEqEngine.CUSTOM_PRESET_NAME, eq.presetName)
            for (band in 0 until ParametricEqEngine.BAND_COUNT) {
                val coeffs = eq.coefficients(band)
                assertTrue("band $band coefficients non-finite at $gainDb dB", coeffs.isFinite)
                assertTrue("band $band coefficients unstable at $gainDb dB", coeffs.isStable)
            }

            var processed = 0
            val block = FloatArray(blockSize)
            while (processed < totalSamples) {
                for (i in 0 until blockSize) {
                    val n = processed + i
                    block[i] = when {
                        n == 0 || n == 12_000 -> 1f
                        else -> (
                            0.45 * sin(2.0 * PI * 997.0 * n / 48_000.0) +
                                0.35 * sin(2.0 * PI * 31.0 * n / 48_000.0) +
                                0.2 * sin(2.0 * PI * 16_000.0 * n / 48_000.0)
                            ).toFloat()
                    }
                }
                eq.processBlock(block)
                for (i in block.indices) {
                    val v = block[i]
                    assertTrue("non-finite EQ output at $gainDb dB, sample ${processed + i}: $v", v.isFinite())
                    assertTrue(
                        "EQ output escaped limiter ceiling at $gainDb dB, sample ${processed + i}: $v",
                        abs(v) <= ceiling + 1e-4f,
                    )
                }
                processed += blockSize
            }
            assertEquals(totalSamples, processed)
        }

        runSoak(ParametricEqEngine.MAX_GAIN_DB)
        runSoak(ParametricEqEngine.MIN_GAIN_DB)

        // Sanity: the flat reference bypasses all bands and remains finite.
        eq.setPreset(com.bloodaura.core.audio.ParametricEqPreset.FLAT_REFERENCE)
        val flat = FloatArray(blockSize) { i -> if (i == 7) Float.NaN else 0.1f }
        eq.processBlock(flat)
        assertTrue(flat.all { it.isFinite() })
        assertEquals(0f, flat[7], 0f)
    }

    @Test
    fun parametricEqExtremeLimiterDisabledStillBoundedForModerateDrive() {
        val eq = ParametricEqEngine(sampleRateHz = 48_000f)
        eq.limiterEnabled = false
        eq.setBandGainsDb(FloatArray(ParametricEqEngine.BAND_COUNT) { 12f })
        val block = FloatArray(12_000) { n ->
            (0.25 * sin(2.0 * PI * 1000.0 * n / 48_000.0)).toFloat()
        }
        eq.processBlock(block)
        assertTrue("EQ blowup without limiter", block.all { it.isFinite() && abs(it) < 1_000f })
        for (band in 0 until ParametricEqEngine.BAND_COUNT) {
            assertTrue(eq.coefficients(band).isStable)
        }
    }

    // ── Head-tracked HRTF ───────────────────────────────────────────────────

    @Test
    fun hrtfRapidHeadRotationSweepAcrossPolesStaysFiniteAndSmooth() {
        val panner = HeadTrackedHrtfPanner()
        val source = HrtfSoundSource(
            id = "orbit",
            positionMeters = Vec3(0.5f, 0.25f, 1.0f),
            gain = 1f,
        )

        var prevLowLeft = 0f
        var prevLowRight = 0f
        var prevMidLeft = 0f
        var prevMidRight = 0f
        var prevHighLeft = 0f
        var prevHighRight = 0f
        var maxDelta = 0f
        var finiteFrames = 0

        for (i in 0 until 10_000) {
            val yawDeg = ((i * 1.8f) % 360f) - 180f
            val pitchDeg = (90.0 * sin(2.0 * PI * i / 2_000.0)).toFloat()
            val rollDeg = (30.0 * sin(4.0 * PI * i / 4_000.0)).toFloat()
            val orientation = HeadQuaternion.fromYawPitchRoll(yawDeg, pitchDeg, rollDeg)
            assertTrue("non-finite orientation at frame $i", orientation.isFinite)

            val frame = panner.pan(HrtfListener(orientation = orientation), source)
            assertFrameFinite(frame, i)
            assertTrue("frame $i unexpectedly invalid", frame.isValid)
            finiteFrames++

            if (i > 0) {
                maxDelta = maxOf(
                    maxDelta,
                    abs(frame.lowLeftGain - prevLowLeft),
                    abs(frame.lowRightGain - prevLowRight),
                    abs(frame.midLeftGain - prevMidLeft),
                    abs(frame.midRightGain - prevMidRight),
                    abs(frame.highLeftGain - prevHighLeft),
                    abs(frame.highRightGain - prevHighRight),
                )
            }
            prevLowLeft = frame.lowLeftGain
            prevLowRight = frame.lowRightGain
            prevMidLeft = frame.midLeftGain
            prevMidRight = frame.midRightGain
            prevHighLeft = frame.highLeftGain
            prevHighRight = frame.highRightGain
        }

        assertEquals(10_000, finiteFrames)
        assertTrue("stereo gain discontinuity during sweep: maxDelta=$maxDelta", maxDelta <= 0.5f)

        // Explicit pole and yaw-wrap orientations against cardinal directions,
        // including a source exactly at the listener origin.
        val poleAngles = listOf(
            Triple(0f, 90f, 0f),
            Triple(180f, 90f, 0f),
            Triple(-180f, 90f, 0f),
            Triple(0f, -90f, 0f),
            Triple(180f, -90f, 0f),
            Triple(-180f, -90f, 0f),
            Triple(180f, 0f, 90f),
            Triple(-180f, 0f, -90f),
            Triple(90f, 90f, 0f),
            Triple(-90f, -90f, 0f),
        )
        val positions = listOf(
            Vec3(0f, 0f, 1f),
            Vec3(0f, 2f, 0f),
            Vec3(0f, -2f, 0f),
            Vec3(1f, 0f, 0f),
            Vec3(-1f, 0f, 0f),
            Vec3(0f, 0f, 0f),
        )
        var poleIndex = 0
        for ((yaw, pitch, roll) in poleAngles) {
            val orientation = HeadQuaternion.fromYawPitchRoll(yaw, pitch, roll)
            val listener = HrtfListener(orientation = orientation)
            for (position in positions) {
                val frame = panner.pan(listener, HrtfSoundSource("pole", position, gain = 1f))
                assertFrameFinite(frame, poleIndex++)
                assertTrue(frame.isValid)
                assertTrue(frame.azimuthDeg in -180.001f..180.001f)
                assertTrue(frame.elevationDeg in -90.001f..90.001f)
                assertTrue(frame.lateralAngleDeg in -90.001f..90.001f)
                assertTrue(abs(frame.itdMicroseconds) < 1_000f)
            }
        }

        // Direct helper calls at degenerate and extreme local directions.
        for (dir in listOf(Vec3(0f, 1f, 0f), Vec3(0f, -1f, 0f), Vec3(1f, 0f, 0f), Vec3(-1f, 0f, 0f), Vec3.ZERO)) {
            assertTrue(panner.computeItdMicroseconds(dir).isFinite())
            assertTrue(panner.computeIldDb(8_000f, dir).isFinite())
            assertTrue(panner.computeIldDb(Float.NaN, dir).isFinite())
        }
    }

    private fun assertFrameFinite(frame: HrtfSpatialFrame, index: Int) {
        val values = floatArrayOf(
            frame.azimuthDeg,
            frame.elevationDeg,
            frame.lateralAngleDeg,
            frame.distanceMeters,
            frame.effectiveDistanceMeters,
            frame.itdMicroseconds,
            frame.itdSamples,
            frame.leftDelaySamples,
            frame.rightDelaySamples,
            frame.ildLowDb,
            frame.ildMidDb,
            frame.ildHighDb,
            frame.pinna.lowShelfGainDb,
            frame.pinna.elevationHighShelfDb,
            frame.pinna.frontBackHighShelfDb,
            frame.pinna.notchFrequencyHz,
            frame.pinna.notchDepthDb,
            frame.inverseDistanceGainDb,
            frame.airAbsorptionLowDb,
            frame.airAbsorptionMidDb,
            frame.airAbsorptionHighDb,
            frame.lowLeftGain,
            frame.lowRightGain,
            frame.midLeftGain,
            frame.midRightGain,
            frame.highLeftGain,
            frame.highRightGain,
        )
        assertTrue(
            "non-finite HRTF field at frame $index",
            values.all { it.isFinite() },
        )
        assertTrue("non-finite local direction at frame $index", frame.localDirection.isFinite)
        assertTrue(frame.distanceMeters >= 0f)
        assertTrue(frame.leftDelaySamples >= 0f)
        assertTrue(frame.rightDelaySamples >= 0f)
        val gains = floatArrayOf(
            frame.lowLeftGain,
            frame.lowRightGain,
            frame.midLeftGain,
            frame.midRightGain,
            frame.highLeftGain,
            frame.highRightGain,
        )
        assertTrue("negative gain at frame $index", gains.all { it >= 0f })
        assertTrue("unbounded gain at frame $index", gains.all { it <= 1_200f })
    }

    // ── Acoustic room simulator ─────────────────────────────────────────────

    @Test
    fun acousticRoomSabineRt60FinitePositiveAcrossExtremeDimensionsAndAbsorption() {
        val rooms = listOf(
            Triple(0.05f, 0.05f, 0.05f),
            Triple(0.2f, 4.0f, 0.1f),
            Triple(4f, 2.7f, 3.5f),
            Triple(45f, 22f, 40f),
            Triple(1_000f, 500f, 2_000f),
        )
        val absorptions = listOf(1e-6f, 1e-4f, 0.01f, 0.25f, 0.55f, 0.999f, 1f)
        val speeds = listOf(1f, 343f, 1_500f)

        for ((w, h, d) in rooms) {
            val volume = w * h * d
            val area = 2f * (w * h + w * d + h * d)
            for (alpha in absorptions) {
                for (c in speeds) {
                    val rt60 = AcousticRoomSimulator.sabineRt60Seconds(
                        volumeCubicMeters = volume,
                        surfaceAreaSquareMeters = area,
                        averageAbsorption = alpha,
                        speedOfSoundMps = c,
                    )
                    assertTrue(
                        "non-finite/non-positive RT60 room=($w,$h,$d) alpha=$alpha c=$c -> $rt60",
                        rt60.isFinite() && rt60 > 0f,
                    )
                }
            }
        }

        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(100f, 200f, 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(100f, 200f, 1.01f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(0f, 200f, 0.2f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(100f, 0f, 0.2f)
        }
    }

    @Test
    fun acousticRoomReflectionsValidForAllPresetsAndNearWallExtremes() {
        for (preset in RoomPreset.entries) {
            val simulator = AcousticRoomSimulator(preset)
            val rt60 = simulator.estimateRt60Seconds()
            assertTrue("${preset.name} RT60 invalid: $rt60", rt60.isFinite() && rt60 > 0f)

            val reflections = simulator.solveDefault()
            assertEquals(AcousticRoomSimulator.WALL_COUNT, reflections.size)
            assertEquals(RoomWall.entries.toList(), reflections.map { it.wall })

            for (reflection in reflections) {
                assertReflectionFinite(reflection, "${preset.name}/${reflection.wall}")
                assertTrue(reflection.delayMs > 0f)
                assertTrue(reflection.pathLengthMeters >= 1e-4f)
                assertTrue(reflection.attenuationGain > 0f)
                assertTrue(reflection.airAbsorptionGain > 0f && reflection.airAbsorptionGain <= 1f)
                assertTrue(reflection.totalGain > 0f)
                assertTrue(reflection.pan in -1.0001f..1.0001f)
                assertTrue(reflection.azimuthDeg in -180.001f..180.001f)

                val p = reflection.reflectionPoint
                assertTrue(p.x in -1e-3f..preset.widthMeters + 1e-3f)
                assertTrue(p.y in -1e-3f..preset.heightMeters + 1e-3f)
                assertTrue(p.z in -1e-3f..preset.depthMeters + 1e-3f)
                when (reflection.wall) {
                    RoomWall.FLOOR -> assertEquals(0f, p.y, 1e-2f)
                    RoomWall.CEILING -> assertEquals(preset.heightMeters, p.y, 1e-2f)
                    RoomWall.LEFT -> assertEquals(0f, p.x, 1e-2f)
                    RoomWall.RIGHT -> assertEquals(preset.widthMeters, p.x, 1e-2f)
                    RoomWall.FRONT -> assertEquals(0f, p.z, 1e-2f)
                    RoomWall.BACK -> assertEquals(preset.depthMeters, p.z, 1e-2f)
                }
            }

            // Listener and source pinned just inside opposite corners.
            val w = preset.widthMeters
            val h = preset.heightMeters
            val d = preset.depthMeters
            val listener = RoomVector3(1e-3f, 1e-3f, 1e-3f)
            val source = RoomVector3(w - 1e-3f, h - 1e-3f, d - 1e-3f)
            val cornerSim = AcousticRoomSimulator(preset = preset, listenerPosition = listener)
            val cornerReflections = cornerSim.solve(source)
            assertEquals(AcousticRoomSimulator.WALL_COUNT, cornerReflections.size)
            for (reflection in cornerReflections) {
                assertReflectionFinite(reflection, "${preset.name}-corner/${reflection.wall}")
                assertTrue(reflection.delayMs.isFinite() && reflection.delayMs > 0f)
                assertTrue(reflection.pathLengthMeters.isFinite() && reflection.pathLengthMeters > 0f)
                assertTrue(reflection.totalGain.isFinite() && reflection.totalGain > 0f)
                assertTrue(reflection.pan in -1.0001f..1.0001f)
            }
        }
    }

    private fun assertReflectionFinite(
        reflection: com.bloodaura.core.audio.EarlyReflection,
        label: String,
    ) {
        val values = floatArrayOf(
            reflection.delayMs,
            reflection.pathLengthMeters,
            reflection.attenuationGain,
            reflection.airAbsorptionGain,
            reflection.totalGain,
            reflection.reflectionPoint.x,
            reflection.reflectionPoint.y,
            reflection.reflectionPoint.z,
            reflection.imageSource.x,
            reflection.imageSource.y,
            reflection.imageSource.z,
            reflection.azimuthDeg,
            reflection.pan,
        )
        assertTrue("non-finite reflection field for $label", values.all { it.isFinite() })
    }

    // ── Lock-free ring buffers ──────────────────────────────────────────────

    @Test
    fun lockFreeRingBuffersConcurrentSpsc20kItemsPreserveStrictFifo() {
        val total = 20_000

        val longRing = PrimitiveLongRingBuffer(capacity = 256, overwrite = false)
        runLongSpscStress(longRing, total)
        assertEquals(total.toLong(), longRing.totalPushes)
        assertEquals(total.toLong(), longRing.totalReads)
        assertEquals(0, longRing.size)
        assertTrue(longRing.isEmpty)

        val floatRing = PrimitiveFloatRingBuffer(capacity = 128, overwrite = false)
        runFloatSpscStress(floatRing, total)
        assertEquals(total.toLong(), floatRing.totalPushes)
        assertEquals(total.toLong(), floatRing.totalReads)
        assertEquals(0, floatRing.size)
        assertTrue(floatRing.isEmpty)
    }

    private fun runLongSpscStress(ring: PrimitiveLongRingBuffer, total: Int) {
        val failure = AtomicReference<Throwable?>(null)
        val producer = Thread({
            try {
                var next = 0L
                val limit = total.toLong()
                while (next < limit && failure.get() == null) {
                    if (ring.tryPush(next)) {
                        next++
                    } else {
                        Thread.onSpinWait()
                    }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }, "long-ring-producer")

        val consumer = Thread({
            try {
                val scratch = LongArray(64)
                var expected = 0L
                val limit = total.toLong()
                while (expected < limit && failure.get() == null) {
                    val want = minOf(scratch.size.toLong(), limit - expected).toInt()
                    val read = ring.read(scratch, 0, want)
                    if (read == 0) {
                        Thread.onSpinWait()
                        continue
                    }
                    for (i in 0 until read) {
                        val actual = scratch[i]
                        if (actual != expected) {
                            throw AssertionError("FIFO violation: expected=$expected actual=$actual")
                        }
                        expected++
                    }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }, "long-ring-consumer")

        joinOrFail(producer, consumer, "PrimitiveLongRingBuffer")
        failure.get()?.let { throw AssertionError("PrimitiveLongRingBuffer stress failed", it) }
    }

    private fun runFloatSpscStress(ring: PrimitiveFloatRingBuffer, total: Int) {
        val failure = AtomicReference<Throwable?>(null)
        val producer = Thread({
            try {
                var next = 0
                while (next < total && failure.get() == null) {
                    if (ring.tryPush(next.toFloat())) {
                        next++
                    } else {
                        Thread.onSpinWait()
                    }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }, "float-ring-producer")

        val consumer = Thread({
            try {
                val scratch = FloatArray(64)
                var expected = 0
                while (expected < total && failure.get() == null) {
                    val want = minOf(scratch.size, total - expected)
                    val read = ring.read(scratch, 0, want)
                    if (read == 0) {
                        Thread.onSpinWait()
                        continue
                    }
                    for (i in 0 until read) {
                        val actual = scratch[i]
                        val expectedValue = expected.toFloat()
                        if (actual != expectedValue) {
                            throw AssertionError("FIFO violation: expected=$expectedValue actual=$actual")
                        }
                        expected++
                    }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }, "float-ring-consumer")

        joinOrFail(producer, consumer, "PrimitiveFloatRingBuffer")
        failure.get()?.let { throw AssertionError("PrimitiveFloatRingBuffer stress failed", it) }
    }

    private fun joinOrFail(producer: Thread, consumer: Thread, label: String) {
        producer.start()
        consumer.start()
        producer.join(5_000L)
        consumer.join(5_000L)
        if (producer.isAlive || consumer.isAlive) {
            producer.interrupt()
            consumer.interrupt()
            producer.join(1_000L)
            consumer.join(1_000L)
            fail("$label SPSC stress deadlocked (producerAlive=${producer.isAlive}, consumerAlive=${consumer.isAlive})")
        }
    }

    // ── Spatial object pool ─────────────────────────────────────────────────

    @Test
    fun spatialObjectPoolChurn50kMaintainsCapacityAndResetInvariants() {
        val capacity = 8
        var factoryCalls = 0
        var resetCalls = 0
        val pool = FixedObjectPool(
            capacity = capacity,
            factory = {
                factoryCalls++
                MutableVec3(9f, -3f, 4f)
            },
            reset = { value ->
                resetCalls++
                value.zero()
            },
        )

        assertEquals(capacity, factoryCalls)
        assertEquals(capacity, pool.availableCount)
        assertEquals(0, pool.inUseCount)
        assertEquals(0, pool.overflowCount)
        assertEquals(0, pool.highWaterMark)

        val borrowed = Array(capacity) { pool.borrow() }
        assertEquals(capacity, borrowed.size)
        assertEquals(0, pool.availableCount)
        assertEquals(capacity, pool.inUseCount)
        assertEquals(capacity, pool.highWaterMark)
        assertEquals(0, pool.overflowCount)

        // Overflow beyond capacity is allowed but tracked and bounded on release.
        val overflow = pool.borrow()
        assertEquals(1, pool.overflowCount)
        assertEquals(capacity + 1, pool.inUseCount)
        assertEquals(capacity + 1, pool.highWaterMark)
        assertEquals(0, pool.availableCount)
        overflow.set(7f, 7f, 7f)

        pool.release(overflow)
        assertEquals(capacity, pool.inUseCount)
        assertEquals(1, pool.availableCount)

        for (value in borrowed) {
            value.set(-1f, -2f, -3f)
            pool.release(value)
        }
        assertEquals(0, pool.inUseCount)
        assertEquals(capacity, pool.availableCount)
        assertEquals(capacity + 1, factoryCalls)
        assertEquals(capacity + 1, resetCalls)
        assertTrue("pool capacity exceeded after releases", pool.availableCount <= capacity)

        // 50,000 acquire/mutate/release cycles stay bounded and always reset.
        val resetsBeforeChurn = resetCalls
        repeat(50_000) { cycle ->
            val value = pool.borrow()
            if (value.x != 0f || value.y != 0f || value.z != 0f) {
                fail("dirty instance returned from pool at cycle $cycle: $value")
            }
            value.set(cycle.toFloat(), -cycle.toFloat(), 1f)
            pool.release(value)
            if (pool.availableCount != capacity || pool.inUseCount != 0) {
                fail(
                    "pool invariants broken at cycle $cycle: available=${pool.availableCount}, " +
                        "inUse=${pool.inUseCount}",
                )
            }
            if (pool.availableCount > capacity) {
                fail("pool exceeded capacity at cycle $cycle")
            }
        }
        assertEquals(resetsBeforeChurn + 50_000, resetCalls)
        assertEquals(capacity + 1, factoryCalls)
        assertEquals(1, pool.overflowCount)
        assertEquals(capacity + 1, pool.highWaterMark)
        assertEquals(0, pool.inUseCount)
        assertEquals(capacity, pool.availableCount)

        // Exception path through inline use{} still releases and resets.
        val resetsBeforeUse = resetCalls
        try {
            pool.use { value ->
                value.set(1f, 2f, 3f)
                throw IllegalStateException("boom")
            }
            fail("expected IllegalStateException from pool.use")
        } catch (expected: IllegalStateException) {
            assertEquals("boom", expected.message)
        }
        assertEquals(0, pool.inUseCount)
        assertEquals(capacity, pool.availableCount)
        assertEquals(resetsBeforeUse + 1, resetCalls)

        val clean = pool.borrow()
        assertNotNull(clean)
        assertEquals(0f, clean.x, 0f)
        assertEquals(0f, clean.y, 0f)
        assertEquals(0f, clean.z, 0f)
        pool.release(clean)
        assertEquals(0, pool.inUseCount)
        assertEquals(capacity, pool.availableCount)
    }
}
