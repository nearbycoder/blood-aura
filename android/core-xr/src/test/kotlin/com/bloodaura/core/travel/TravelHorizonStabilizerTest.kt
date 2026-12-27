package com.bloodaura.core.travel

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

class TravelHorizonStabilizerTest {

    private val sampleDt = 1.0 / 90.0
    private val neutralAccel = doubleArrayOf(0.0, 0.0, 1.0)
    private val eps = 1e-6

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun filterOnlyConfig(
        vibrationCutoffHz: Double = 1.0,
        horizonLockStrength: Double = 0.0,
        turnDeadbandDeg: Double = 0.0,
        recenterFollowTauSec: Double = 0.01,
        turnMinRateDegPerSec: Double = 0.5,
        turnMaxRateDegPerSec: Double = 12.0,
        lateralAccelThresholdG: Double = 0.05,
        autoPublishState: Boolean = true,
    ): TravelStabilizerConfig = TravelStabilizerConfig(
        vibrationCutoffHz = vibrationCutoffHz,
        crispCutoffHz = 9.0,
        turnDeadbandDeg = turnDeadbandDeg,
        recenterFollowTauSec = recenterFollowTauSec,
        horizonLockStrength = horizonLockStrength,
        turnMinRateDegPerSec = turnMinRateDegPerSec,
        turnMaxRateDegPerSec = turnMaxRateDegPerSec,
        lateralAccelThresholdG = lateralAccelThresholdG,
        autoPublishState = autoPublishState,
    )

    private fun customStabilizer(config: TravelStabilizerConfig): TravelHorizonStabilizer =
        TravelHorizonStabilizer(TravelVehicleMode.CUSTOM, config)

    private fun assertIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    private fun assertFinitePose(out: TravelPoseOut) {
        assertTrue(out.yawDeg.isFinite())
        assertTrue(out.pitchDeg.isFinite())
        assertTrue(out.rollDeg.isFinite())
        assertTrue(out.rawYawDeg.isFinite())
        assertTrue(out.rawPitchDeg.isFinite())
        assertTrue(out.rawRollDeg.isFinite())
        assertTrue(out.vehicleHeadingDeg.isFinite())
        assertTrue(out.vehicleRollDeg.isFinite())
        assertTrue(out.vehiclePitchDeg.isFinite())
        assertTrue(out.vehicleYawRateDegPerSec.isFinite())
        assertTrue(out.lateralAccelG.isFinite())
        assertTrue(out.turnConfidence.isFinite())
        assertTrue(out.seatRelativeYawDeg.isFinite())
        assertTrue(out.recenterCorrectionDeg.isFinite())
        assertTrue(out.vibrationFilterIntent.isFinite())
        assertTrue(out.vibrationRmsDeg.isFinite())
        assertTrue(out.cabinJerkRmsGPerSec.isFinite())
        assertTrue(out.comfortScore.isFinite())
        assertTrue(out.turbulenceLevel.isFinite())
        assertTrue(out.recommendedFovTightenDeg.isFinite())
        assertTrue(out.windowMotionScale.isFinite())
    }

    private data class SineStats(
        val rawRms: Double,
        val outRms: Double,
        val maxIntent: Double,
        val rawPeak: Double,
        val outPeak: Double,
    )

    private fun runSineYaw(
        stabilizer: TravelHorizonStabilizer,
        out: TravelPoseOut,
        frequencyHz: Double,
        amplitudeDeg: Double,
        durationSec: Double,
        tailStartSec: Double = 5.0,
        accel: DoubleArray = neutralAccel,
    ): SineStats {
        var t = 0.0
        var rawSq = 0.0
        var outSq = 0.0
        var count = 0
        var maxIntent = 0.0
        var rawPeak = 0.0
        var outPeak = 0.0
        val omega = 2.0 * PI * frequencyHz
        while (t < durationSec) {
            val raw = amplitudeDeg * sin(omega * t)
            assertTrue(stabilizer.step(raw, 0.0, 0.0, accel, sampleDt, out))
            if (t >= tailStartSec) {
                rawSq += raw * raw
                outSq += out.yawDeg * out.yawDeg
                rawPeak = max(rawPeak, abs(raw))
                outPeak = max(outPeak, abs(out.yawDeg))
                maxIntent = max(maxIntent, out.vibrationFilterIntent)
                count++
            }
            t += sampleDt
        }
        return SineStats(
            rawRms = sqrt(rawSq / count),
            outRms = sqrt(outSq / count),
            maxIntent = maxIntent,
            rawPeak = rawPeak,
            outPeak = outPeak,
        )
    }

    private fun runSinePitch(
        stabilizer: TravelHorizonStabilizer,
        out: TravelPoseOut,
        frequencyHz: Double,
        amplitudeDeg: Double,
        durationSec: Double,
        tailStartSec: Double = 5.0,
    ): Pair<Double, Double> {
        var t = 0.0
        var rawSq = 0.0
        var outSq = 0.0
        var count = 0
        val omega = 2.0 * PI * frequencyHz
        while (t < durationSec) {
            val raw = amplitudeDeg * sin(omega * t)
            assertTrue(stabilizer.step(0.0, raw, 0.0, neutralAccel, sampleDt, out))
            if (t >= tailStartSec) {
                rawSq += raw * raw
                outSq += out.pitchDeg * out.pitchDeg
                count++
            }
            t += sampleDt
        }
        return Pair(sqrt(rawSq / count), sqrt(outSq / count))
    }

    private fun runSineRoll(
        stabilizer: TravelHorizonStabilizer,
        out: TravelPoseOut,
        frequencyHz: Double,
        amplitudeDeg: Double,
        durationSec: Double,
        tailStartSec: Double = 5.0,
    ): Pair<Double, Double> {
        var t = 0.0
        var rawSq = 0.0
        var outSq = 0.0
        var count = 0
        val omega = 2.0 * PI * frequencyHz
        while (t < durationSec) {
            val raw = amplitudeDeg * sin(omega * t)
            assertTrue(stabilizer.step(0.0, 0.0, raw, neutralAccel, sampleDt, out))
            if (t >= tailStartSec) {
                rawSq += raw * raw
                outSq += out.rollDeg * out.rollDeg
                count++
            }
            t += sampleDt
        }
        return Pair(sqrt(rawSq / count), sqrt(outSq / count))
    }

    private fun runConstantPose(
        stabilizer: TravelHorizonStabilizer,
        out: TravelPoseOut,
        yawDeg: Double,
        pitchDeg: Double,
        rollDeg: Double,
        durationSec: Double,
        accel: DoubleArray = neutralAccel,
    ) {
        var t = 0.0
        while (t < durationSec) {
            assertTrue(stabilizer.step(yawDeg, pitchDeg, rollDeg, accel, sampleDt, out))
            t += sampleDt
        }
    }

    private fun runTurn(
        stabilizer: TravelHorizonStabilizer,
        out: TravelPoseOut,
        yawRateDegPerSec: Double,
        lateralAccelG: Double,
        durationSec: Double,
        rollDeg: Double = 0.0,
        pitchDeg: Double = 0.0,
    ) {
        var t = 0.0
        val accel = doubleArrayOf(lateralAccelG, 0.0, 1.0)
        while (t < durationSec) {
            val yaw = yawRateDegPerSec * t
            assertTrue(stabilizer.step(yaw, pitchDeg, rollDeg, accel, sampleDt, out))
            t += sampleDt
        }
    }

    private data class TurbulenceRun(
        val turbulence: Double,
        val comfort: Double,
        val vibrationRms: Double,
        val jerkRms: Double,
        val fovTighten: Double,
        val dots: Boolean,
        val reduceMotion: Boolean,
        val windowScale: Double,
    )

    private fun runTurbulence(
        stabilizer: TravelHorizonStabilizer,
        out: TravelPoseOut,
        angularAmplitudeDeg: Double,
        accelAmplitudeG: Double,
        durationSec: Double,
        angularHz: Double = 6.0,
        accelHz: Double = 5.0,
    ): TurbulenceRun {
        var t = 0.0
        val omegaAngular = 2.0 * PI * angularHz
        val omegaAccel = 2.0 * PI * accelHz
        while (t < durationSec) {
            val yaw = angularAmplitudeDeg * sin(omegaAngular * t)
            val pitch = angularAmplitudeDeg * sin(omegaAngular * t + 0.7)
            val roll = angularAmplitudeDeg * sin(omegaAngular * t + 1.4)
            val accel = doubleArrayOf(
                accelAmplitudeG * sin(omegaAccel * t),
                accelAmplitudeG * sin(omegaAccel * t + 0.5),
                1.0,
            )
            assertTrue(stabilizer.step(yaw, pitch, roll, accel, sampleDt, out))
            t += sampleDt
        }
        return TurbulenceRun(
            turbulence = out.turbulenceLevel,
            comfort = out.comfortScore,
            vibrationRms = out.vibrationRmsDeg,
            jerkRms = out.cabinJerkRmsGPerSec,
            fovTighten = out.recommendedFovTightenDeg,
            dots = out.horizonDotsEnabled,
            reduceMotion = out.reduceWindowMotion,
            windowScale = out.windowMotionScale,
        )
    }

    // ── Mode / config / serialization ───────────────────────────────────────

    @Test
    fun vehicleModeExposesAllFiveRequiredEntries() {
        assertEquals(5, TravelVehicleMode.entries.size)
        assertEquals(
            listOf(
                "STATIONARY_6DOF",
                "AIRPLANE_CABIN",
                "HIGH_SPEED_TRAIN",
                "CAR_PASSENGER",
                "CUSTOM",
            ),
            TravelVehicleMode.entries.map { it.name },
        )
    }

    @Test
    fun vehicleModeSerializesByEnumName() {
        val encoded = Json.encodeToString(TravelVehicleMode.AIRPLANE_CABIN)
        assertEquals("\"AIRPLANE_CABIN\"", encoded)
        assertEquals(
            TravelVehicleMode.HIGH_SPEED_TRAIN,
            Json.decodeFromString<TravelVehicleMode>("\"HIGH_SPEED_TRAIN\""),
        )
    }

    @Test
    fun vehicleModeFromNameSupportsNamesAndLabels() {
        assertEquals(TravelVehicleMode.CAR_PASSENGER, TravelVehicleMode.fromName("CAR_PASSENGER"))
        assertEquals(TravelVehicleMode.AIRPLANE_CABIN, TravelVehicleMode.fromName("Airplane Cabin"))
        assertEquals(null, TravelVehicleMode.fromName("SPACESHIP"))
    }

    @Test
    fun modePresetsHaveDistinctExpectedProperties() {
        val stationary = TravelVehicleMode.STATIONARY_6DOF.defaultConfig()
        val airplane = TravelVehicleMode.AIRPLANE_CABIN.defaultConfig()
        val train = TravelVehicleMode.HIGH_SPEED_TRAIN.defaultConfig()
        val car = TravelVehicleMode.CAR_PASSENGER.defaultConfig()
        val custom = TravelVehicleMode.CUSTOM.defaultConfig()

        assertEquals(0.0, stationary.horizonLockStrength, eps)
        assertEquals(0.0, stationary.turnDeadbandDeg, eps)
        assertEquals(1.0, airplane.horizonLockStrength, eps)
        assertEquals(6.0, airplane.turnDeadbandDeg, eps)
        assertTrue(airplane.vibrationCutoffHz <= train.vibrationCutoffHz)
        assertTrue(airplane.fovTightenMaxDeg > car.fovTightenMaxDeg)
        assertEquals(6.0, custom.turnDeadbandDeg, eps)
        assertTrue(car.horizonLockStrength in 0.5..1.0)
        assertNotNull(TravelVehicleMode.DEFAULT)
    }

    @Test
    fun defaultConfigMatchesDocumentedValues() {
        val cfg = TravelStabilizerConfig()
        assertEquals(1.0, cfg.vibrationCutoffHz, eps)
        assertEquals(6.0, cfg.turnDeadbandDeg, eps)
        assertEquals(0.5, cfg.turnMinRateDegPerSec, eps)
        assertEquals(12.0, cfg.turnMaxRateDegPerSec, eps)
        assertEquals(0.30, cfg.lateralAccelTauSec, eps)
    }

    @Test
    fun configSerializationRoundTrips() {
        val config = TravelVehicleMode.AIRPLANE_CABIN.defaultConfig()
        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(config)
        assertTrue(encoded.contains("vibrationCutoffHz"))
        assertTrue(encoded.contains("turnDeadbandDeg"))
        val decoded = Json.decodeFromString<TravelStabilizerConfig>(encoded)
        assertEquals(config, decoded)
    }

    @Test
    fun stabilizerStateAndComfortScoreSerialize() {
        val state = TravelStabilizerState(
            mode = TravelVehicleMode.AIRPLANE_CABIN,
            initialized = true,
            yawDeg = 1.5,
            pitchDeg = -2.0,
            rollDeg = 0.25,
            comfort = MotionComfortScore(
                comfortScore = 0.4,
                rmsVibrationDeg = 1.3,
                rmsCabinJerkGPerSec = 2.1,
                turbulenceLevel = 0.6,
                recommendedFovTightenDeg = 5.0,
                horizonDotsEnabled = true,
                reduceWindowMotion = true,
                windowMotionScale = 0.6,
            ),
        )
        val encoded = Json.encodeToString(state)
        val decoded = Json.decodeFromString<TravelStabilizerState>(encoded)
        assertEquals(state, decoded)
    }

    @Test
    fun motionComfortScoreDerivedFlags() {
        val calm = MotionComfortScore(comfortScore = 0.9)
        assertTrue(calm.isComfortable)
        assertFalse(calm.hasActiveRecommendation)

        val bad = MotionComfortScore(
            comfortScore = 0.5,
            recommendedFovTightenDeg = 4.0,
            horizonDotsEnabled = true,
        )
        assertFalse(bad.isComfortable)
        assertTrue(bad.hasActiveRecommendation)
    }

    @Test
    fun invalidConfigCutoffRejected() {
        assertIllegalArgument { TravelStabilizerConfig(vibrationCutoffHz = 0.0) }
        assertIllegalArgument { TravelStabilizerConfig(vibrationCutoffHz = -1.0) }
        assertIllegalArgument { TravelStabilizerConfig(vibrationCutoffHz = 25.0) }
        assertIllegalArgument { TravelStabilizerConfig(vibrationCutoffHz = 2.0, crispCutoffHz = 1.0) }
    }

    @Test
    fun invalidConfigHorizonAndDeadbandRejected() {
        assertIllegalArgument { TravelStabilizerConfig(horizonLockStrength = 1.2) }
        assertIllegalArgument { TravelStabilizerConfig(horizonLockStrength = -0.1) }
        assertIllegalArgument { TravelStabilizerConfig(turnDeadbandDeg = -1.0) }
        assertIllegalArgument { TravelStabilizerConfig(turnDeadbandDeg = 50.0) }
    }

    @Test
    fun invalidConfigTurnRatesAndTausRejected() {
        assertIllegalArgument { TravelStabilizerConfig(turnMinRateDegPerSec = 0.0) }
        assertIllegalArgument {
            TravelStabilizerConfig(turnMinRateDegPerSec = 5.0, turnMaxRateDegPerSec = 5.0)
        }
        assertIllegalArgument { TravelStabilizerConfig(recenterFollowTauSec = 0.0) }
        assertIllegalArgument { TravelStabilizerConfig(turnAttackTauSec = -0.1) }
        assertIllegalArgument { TravelStabilizerConfig(horizonTiltTauSec = 0.0) }
    }

    @Test
    fun invalidConfigComfortThresholdsRejected() {
        assertIllegalArgument { TravelStabilizerConfig(vibrationRefDeg = 0.0) }
        assertIllegalArgument { TravelStabilizerConfig(jerkRefGPerSec = -1.0) }
        assertIllegalArgument { TravelStabilizerConfig(horizonDotsThreshold = 1.5) }
        assertIllegalArgument { TravelStabilizerConfig(windowMotionThreshold = -0.1) }
        assertIllegalArgument { TravelStabilizerConfig(windowMotionMinScale = 1.2) }
        assertIllegalArgument { TravelStabilizerConfig(fovTightenMaxDeg = -2.0) }
        assertIllegalArgument { TravelStabilizerConfig(maxPitchDeg = 95.0) }
        assertIllegalArgument { TravelStabilizerConfig(snapshotPublishIntervalSec = 0.0) }
    }

    // ── High-frequency vibration & turbulence filter ─────────────────────────

    @Test
    fun vibrationAt6HzIsStronglyAttenuated() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        val stats = runSineYaw(stabilizer, out, 6.0, 2.0, 8.0)
        assertTrue("raw rms ${stats.rawRms}", stats.rawRms > 1.3)
        assertTrue(
            "expected >90% attenuation, out=${stats.outRms} raw=${stats.rawRms}",
            stats.outRms < stats.rawRms * 0.10,
        )
        assertTrue("crisp intent should not trigger: ${stats.maxIntent}", stats.maxIntent < 0.05)
    }

    @Test
    fun vibrationAt15HzIsNearlyEliminated() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        val stats = runSineYaw(stabilizer, out, 15.0, 2.0, 8.0)
        assertTrue(
            "expected >95% attenuation, 15Hz out=${stats.outRms} raw=${stats.rawRms}",
            stats.outRms < stats.rawRms * 0.05,
        )
        assertTrue(stats.maxIntent < 0.05)
    }

    @Test
    fun vibrationAt1Point5HzIsSelectivelyAttenuated() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        val stats = runSineYaw(stabilizer, out, 1.5, 2.0, 8.0)
        assertTrue(
            "expected >55% attenuation at 1.5Hz, out=${stats.outRms} raw=${stats.rawRms}",
            stats.outRms < stats.rawRms * 0.45,
        )
        assertTrue(stats.maxIntent < 0.05)
    }

    @Test
    fun vibrationAt2HzIsAttenuatedMoreThanAt1Point5Hz() {
        val out15 = TravelPoseOut()
        val ratio15 = runSineYaw(customStabilizer(filterOnlyConfig()), out15, 1.5, 1.5, 7.0).let {
            it.outRms / it.rawRms
        }
        val out2 = TravelPoseOut()
        val ratio2 = runSineYaw(customStabilizer(filterOnlyConfig()), out2, 2.0, 1.5, 7.0).let {
            it.outRms / it.rawRms
        }
        assertTrue("1.5Hz ratio $ratio15 should exceed 2Hz ratio $ratio2", ratio15 > ratio2)
        assertTrue(ratio2 < 0.35)
    }

    @Test
    fun pitchVibrationAt6HzIsAttenuated() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        val (rawRms, outRms) = runSinePitch(stabilizer, out, 6.0, 2.0, 8.0)
        assertTrue("pitch out=$outRms raw=$rawRms", outRms < rawRms * 0.12)
        assertTrue(out.pitchDeg.isFinite())
    }

    @Test
    fun rollVibrationAt6HzIsAttenuatedWithHorizonLockDisabled() {
        val stabilizer = customStabilizer(filterOnlyConfig(horizonLockStrength = 0.0))
        val out = TravelPoseOut()
        val (rawRms, outRms) = runSineRoll(stabilizer, out, 6.0, 2.0, 8.0)
        assertTrue("roll out=$outRms raw=$rawRms", outRms < rawRms * 0.12)
    }

    @Test
    fun rollVibrationAt6HzIsAttenuatedWithAirplaneHorizonLock() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        val (rawRms, outRms) = runSineRoll(stabilizer, out, 6.0, 2.0, 8.0)
        assertTrue("airplane roll out=$outRms raw=$rawRms", outRms < rawRms * 0.15)
        assertTrue(abs(out.vehicleRollDeg) < 0.5)
    }

    @Test
    fun threeAxisTurbulenceDoesNotEngageCrispIntent() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        var t = 0.0
        var count = 0
        var yawSq = 0.0
        var outSq = 0.0
        var maxIntent = 0.0
        while (t < 8.0) {
            val omega = 2.0 * PI * 5.0
            val yaw = 1.5 * sin(omega * t)
            val pitch = 1.5 * sin(omega * t + 0.6)
            val roll = 1.5 * sin(omega * t + 1.2)
            assertTrue(stabilizer.step(yaw, pitch, roll, neutralAccel, sampleDt, out))
            if (t > 5.0) {
                yawSq += yaw * yaw
                outSq += out.yawDeg * out.yawDeg
                maxIntent = max(maxIntent, out.vibrationFilterIntent)
                count++
            }
            t += sampleDt
        }
        assertTrue("max intent $maxIntent", maxIntent < 0.05)
        assertTrue(sqrt(outSq / count) < sqrt(yawSq / count) * 0.12)
    }

    @Test
    fun intentionalHeadTurnStepStaysCrisp() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        var t = 0.0
        var yawAtStep = 0.0
        var yawAfter150Ms = 0.0
        var yawAfter300Ms = 0.0
        var maxYaw = 0.0
        val stepTime = 0.10
        while (t < 1.0) {
            val raw = if (t >= stepTime) 30.0 else 0.0
            assertTrue(stabilizer.step(raw, 0.0, 0.0, neutralAccel, sampleDt, out))
            maxYaw = max(maxYaw, out.yawDeg)
            if (abs(t - stepTime) < sampleDt / 2.0) yawAtStep = out.yawDeg
            if (abs(t - (stepTime + 0.15)) < sampleDt / 2.0) yawAfter150Ms = out.yawDeg
            if (abs(t - (stepTime + 0.30)) < sampleDt / 2.0) yawAfter300Ms = out.yawDeg
            t += sampleDt
        }
        assertTrue("should begin tracking immediately, got $yawAtStep", yawAtStep > 0.5)
        assertTrue("150ms progress $yawAfter150Ms", yawAfter150Ms > 26.0)
        assertTrue("300ms progress $yawAfter300Ms", yawAfter300Ms > 29.0)
        assertTrue("no overshoot, max $maxYaw", maxYaw <= 30.01)
    }

    @Test
    fun headTurnIntentDecaysAfterTurnCompletes() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 3.0) {
            val raw = if (t >= 0.1) 30.0 else 0.0
            assertTrue(stabilizer.step(raw, 0.0, 0.0, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertTrue("intent should decay, got ${out.vibrationFilterIntent}", out.vibrationFilterIntent < 0.1)
        assertEquals(30.0, out.yawDeg, 0.05)
    }

    @Test
    fun slowIntentionalRampTracksWithoutMeaningfulLag() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        var t = 0.0
        val rate = 20.0
        while (t < 1.2) {
            val raw = if (t >= 0.1) rate * (t - 0.1) else 0.0
            assertTrue(stabilizer.step(raw, 0.0, 0.0, neutralAccel, sampleDt, out))
            if (t >= 0.9) {
                val expected = rate * (t - 0.1)
                assertTrue(
                    "ramp lag too large: raw=$expected out=${out.yawDeg}",
                    abs(out.yawDeg - expected) < 2.0,
                )
            }
            t += sampleDt
        }
    }

    @Test
    fun intentionalPitchTurnConvergesCrisply() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        var t = 0.0
        var pitchAt400Ms = 0.0
        while (t < 1.0) {
            val raw = if (t >= 0.1) 25.0 else 0.0
            assertTrue(stabilizer.step(0.0, raw, 0.0, neutralAccel, sampleDt, out))
            if (abs(t - 0.5) < sampleDt / 2.0) pitchAt400Ms = out.pitchDeg
            t += sampleDt
        }
        assertTrue("pitch after 400ms $pitchAt400Ms", pitchAt400Ms > 22.0)
        assertEquals(25.0, out.pitchDeg, 0.1)
    }

    @Test
    fun intentionalRollHeadTiltPassesWhenHorizonLockDisabled() {
        val stabilizer = customStabilizer(filterOnlyConfig(horizonLockStrength = 0.0))
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 0.0, 0.0, 15.0, 1.0)
        assertEquals(15.0, out.rollDeg, 0.2)
        assertFalse(out.horizonLockActive)
    }

    // ── Vehicle turn compensator ─────────────────────────────────────────────

    @Test
    fun bankedTurnRightIsDetectedFromYawRateAndLateralAccel() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0, recenterFollowTauSec = 0.12))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, 0.15, 6.0)
        assertTrue(out.vehicleTurnActive)
        assertTrue("confidence ${out.turnConfidence}", out.turnConfidence > 0.9)
        assertTrue("heading ${out.vehicleHeadingDeg}", out.vehicleHeadingDeg in 14.0..20.0)
        assertTrue("seat relative ${out.seatRelativeYawDeg}", abs(out.seatRelativeYawDeg) < 2.0)
        assertTrue("workspace yaw ${out.yawDeg}", abs(out.yawDeg) < 0.5)
        assertEquals(0.15, out.lateralAccelG, 0.02)
        assertTrue(out.vehicleYawRateDegPerSec in 2.5..3.5)
    }

    @Test
    fun bankedTurnLeftIsDetectedSymmetrically() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0, recenterFollowTauSec = 0.12))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, -2.0, -0.10, 6.0)
        assertTrue(out.vehicleTurnActive)
        assertTrue(out.vehicleHeadingDeg in -14.0..-10.0)
        assertTrue(abs(out.seatRelativeYawDeg) < 2.0)
        assertTrue(abs(out.yawDeg) < 0.5)
        assertTrue(out.turnConfidence > 0.85)
    }

    @Test
    fun workspaceRemainsSeatLockedAcrossLongSustainedTurn() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0, recenterFollowTauSec = 0.12))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, 0.15, 25.0)
        assertTrue(out.vehicleTurnActive)
        assertTrue("heading ${out.vehicleHeadingDeg}", out.vehicleHeadingDeg in 70.0..76.0)
        assertTrue("workspace drifted: ${out.yawDeg}", abs(out.yawDeg) < 1.0)
        assertTrue("seat drift ${out.seatRelativeYawDeg}", abs(out.seatRelativeYawDeg) < 2.0)
        assertTrue(out.rawYawDeg > 70.0)
    }

    @Test
    fun slowTurnBelowMinimumRateIsNotDetected() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 0.2, 0.10, 5.0)
        assertFalse(out.vehicleTurnActive)
        assertTrue(out.turnConfidence < 0.2)
        assertEquals(0.0, out.vehicleHeadingDeg, 1e-9)
    }

    @Test
    fun minimumRateTurnNearHalfDegreePerSecondIsDetected() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 0.55, 0.08, 5.0)
        assertTrue(out.vehicleTurnActive)
        assertTrue(out.vehicleHeadingDeg > 1.0)
    }

    @Test
    fun fastHeadTurnWithoutLateralAccelIsIntentionalNotVehicle() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 40.0, 0.0, 1.5)
        assertFalse(out.vehicleTurnActive)
        assertTrue(out.intentionalHeadTurn)
        assertTrue(out.turnConfidence < 0.1)
        assertEquals(0.0, out.vehicleHeadingDeg, 1e-9)
        assertTrue("head turn should be followed, got ${out.yawDeg}", out.yawDeg > 35.0)
    }

    @Test
    fun fastHeadTurnRejectedEvenWithLateralAccel() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 40.0, 0.25, 1.5)
        assertFalse(out.vehicleTurnActive)
        assertTrue(out.intentionalHeadTurn)
        assertEquals(0.0, out.vehicleHeadingDeg, 1e-9)
        assertTrue(out.yawDeg > 35.0)
    }

    @Test
    fun turnWithZeroLateralAccelIsNotDetected() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, 0.0, 5.0)
        assertFalse(out.vehicleTurnActive)
        assertTrue(out.intentionalHeadTurn)
        assertEquals(0.0, out.vehicleHeadingDeg, 1e-9)
    }

    @Test
    fun turnWithSignMismatchedLateralAccelIsNotDetected() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, -0.20, 5.0)
        assertFalse(out.vehicleTurnActive)
        assertTrue(out.intentionalHeadTurn)
        assertEquals(0.0, out.vehicleHeadingDeg, 1e-9)
    }

    @Test
    fun turnWithInsufficientLateralAccelIsNotDetected() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 6.0, lateralAccelThresholdG = 0.05),
        )
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, 0.02, 5.0)
        assertFalse(out.vehicleTurnActive)
        assertTrue(out.turnConfidence < 0.2)
    }

    @Test
    fun yawRateAboveTwelveDegreesPerSecondIsNotVehicleTurn() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 13.0, 0.30, 3.0)
        assertFalse(out.vehicleTurnActive)
        assertTrue(out.intentionalHeadTurn)
        // Only the short pre-veto ramp transient may be absorbed; the bulk of
        // the 13 deg/s (39 deg total) head turn must not be attributed to the vehicle.
        assertTrue("heading ${out.vehicleHeadingDeg}", abs(out.vehicleHeadingDeg) < 3.0)
        assertTrue("workspace should follow the head turn, got ${out.yawDeg}", out.yawDeg > 30.0)
    }

    @Test
    fun turnCompensatorReleasesAfterTurnEndsAndRetainsHeading() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, 0.15, 4.0)
        val headingAtTurnEnd = out.vehicleHeadingDeg
        val yawAtTurnEnd = 3.0 * 4.0
        assertTrue(out.vehicleTurnActive)
        assertTrue(headingAtTurnEnd in 9.0..13.0)

        var t = 0.0
        val straightAccel = doubleArrayOf(0.0, 0.0, 1.0)
        while (t < 4.0) {
            assertTrue(stabilizer.step(yawAtTurnEnd, 0.0, 0.0, straightAccel, sampleDt, out))
            t += sampleDt
        }
        assertFalse(out.vehicleTurnActive)
        assertTrue("confidence did not decay: ${out.turnConfidence}", out.turnConfidence < 0.1)
        assertEquals(headingAtTurnEnd, out.vehicleHeadingDeg, 4.0)
        assertTrue(abs(out.yawDeg) < 4.0)
        assertFalse(out.intentionalHeadTurn)
    }

    @Test
    fun turnCompensatorDirectApiMatchesSignAndResetBehavior() {
        val config = filterOnlyConfig(turnDeadbandDeg = 6.0)
        val compensator = VehicleTurnCompensator(config)
        val out = TurnCompensationOut()
        assertTrue(compensator.update(0.0, neutralAccel, sampleDt, out))
        var t = sampleDt
        while (t < 4.0) {
            assertTrue(
                compensator.update(3.0 * t, doubleArrayOf(0.15, 0.0, 1.0), sampleDt, out),
            )
            t += sampleDt
        }
        assertTrue(out.vehicleTurnActive)
        assertTrue(compensator.vehicleTurnActive)
        assertTrue(out.vehicleHeadingDeg in 8.0..14.0)
        assertTrue(abs(out.recenterCorrectionDeg) <= 6.001)

        compensator.reset()
        assertEquals(0.0, compensator.vehicleHeadingDeg, 0.0)
        assertEquals(0.0, compensator.vehicleYawRateDegPerSec, 0.0)
        assertFalse(compensator.vehicleTurnActive)
        assertEquals(0.0, compensator.turnConfidence, 0.0)
    }

    @Test
    fun turnCompensatorRejectsInvalidInputsWithoutMutation() {
        val compensator = VehicleTurnCompensator(filterOnlyConfig())
        val out = TurnCompensationOut()
        assertFalse(compensator.update(0.0, doubleArrayOf(0.0, 0.0), sampleDt, out))
        assertFalse(compensator.update(Double.NaN, neutralAccel, sampleDt, out))
        assertFalse(compensator.update(0.0, doubleArrayOf(Double.POSITIVE_INFINITY, 0.0, 1.0), sampleDt, out))
        assertFalse(compensator.updateLateral(0.0, 0.0, 0.0, out))
        assertFalse(compensator.updateLateral(0.0, 0.0, -sampleDt, out))
        assertEquals(0.0, out.vehicleHeadingDeg, 0.0)

        assertTrue(compensator.updateLateral(0.0, 0.0, sampleDt, out))
        val snapshot = out.vehicleHeadingDeg
        assertFalse(compensator.updateLateral(Double.NaN, 1.0, sampleDt, out))
        assertEquals(snapshot, out.vehicleHeadingDeg, 0.0)
    }

    // ── Deadband + smooth-follow slerp ───────────────────────────────────────

    @Test
    fun smallHeadDriftInsideDeadbandDoesNotMoveWorkspace() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 2.0) {
            val yaw = 3.0 + 0.2 * sin(2.0 * PI * 0.2 * t)
            assertTrue(stabilizer.step(yaw, 0.0, 0.0, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertEquals(0.0, out.yawDeg, 0.05)
        assertTrue(abs(out.seatRelativeYawDeg - 3.0) < 0.5)
        assertTrue(out.recenterCorrectionDeg < -2.0)
        assertTrue(out.recenterCorrectionDeg >= -6.001)
    }

    @Test
    fun deadbandHoldsInsideConeAndFollowsOutsideCone() {
        val inside = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val outInside = TravelPoseOut()
        runConstantPose(inside, outInside, 5.5, 0.0, 0.0, 1.0)
        assertEquals(0.0, outInside.yawDeg, 0.05)

        val outside = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0))
        val outOutside = TravelPoseOut()
        runConstantPose(outside, outOutside, 6.5, 0.0, 0.0, 1.0)
        assertEquals(6.5, outOutside.yawDeg, 0.2)
    }

    @Test
    fun outsideDeadbandSmoothFollowIsNotInstantAndConverges() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 6.0, recenterFollowTauSec = 0.12),
        )
        val out = TravelPoseOut()
        assertTrue(stabilizer.step(0.0, 0.0, 0.0, neutralAccel, sampleDt, out))
        assertTrue(stabilizer.step(20.0, 0.0, 0.0, neutralAccel, sampleDt, out))
        val firstAfterStep = out.yawDeg
        assertTrue("first step should not snap to 20, got $firstAfterStep", firstAfterStep < 12.0)
        var t = 0.0
        while (t < 1.0) {
            assertTrue(stabilizer.step(20.0, 0.0, 0.0, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertEquals(20.0, out.yawDeg, 0.3)
    }

    @Test
    fun slowDriftAcrossDeadbandEdgeProducesContinuousMotion() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 6.0, recenterFollowTauSec = 0.12),
        )
        val out = TravelPoseOut()
        var t = 0.0
        var previousYaw = 0.0
        var maxStepDelta = 0.0
        while (t < 3.0) {
            val raw = if (t < 0.1) 0.0 else (t - 0.1) * 5.0 // 5 deg/s crossing 6 deg deadband
            assertTrue(stabilizer.step(raw, 0.0, 0.0, neutralAccel, sampleDt, out))
            maxStepDelta = max(maxStepDelta, abs(out.yawDeg - previousYaw))
            previousYaw = out.yawDeg
            t += sampleDt
        }
        assertTrue("continuity violated, max step $maxStepDelta", maxStepDelta < 2.0)
        assertTrue("should follow after crossing cone, got $previousYaw", previousYaw > 10.0)
    }

    @Test
    fun recenterInsideDeadbandPullsWorkspaceBackToSeatAxis() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 6.0, recenterFollowTauSec = 0.12),
        )
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 20.0, 0.0, 0.0, 1.0)
        assertEquals(20.0, out.yawDeg, 0.3)

        // Head now moves inside the deadband cone; workspace recenters to 0.
        assertTrue(stabilizer.step(4.0, 0.0, 0.0, neutralAccel, sampleDt, out))
        val firstAfterInside = out.yawDeg
        assertTrue("should not snap instantly, got $firstAfterInside", firstAfterInside > 8.0)
        var t = 0.0
        var previous = out.yawDeg
        while (t < 1.5) {
            assertTrue(stabilizer.step(4.0, 0.0, 0.0, neutralAccel, sampleDt, out))
            assertTrue("recenter should be monotonic", out.yawDeg <= previous + 1e-6)
            previous = out.yawDeg
            t += sampleDt
        }
        assertEquals(0.0, out.yawDeg, 0.3)
    }

    @Test
    fun slerpFollowsShortestArcAcrossYawWrap() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 0.0, recenterFollowTauSec = 0.12),
        )
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 170.0, 0.0, 0.0, 1.0)
        assertEquals(170.0, out.yawDeg, 0.5)

        var t = 0.0
        while (t < 1.5) {
            assertTrue(stabilizer.step(-170.0, 0.0, 0.0, neutralAccel, sampleDt, out))
            if (t > 0.02) {
                // Shortest arc passes through +/-180, not through zero.
                assertTrue(
                    "crossed through zero at yaw=${out.yawDeg}",
                    abs(out.yawDeg) > 120.0,
                )
            }
            t += sampleDt
        }
        assertEquals(-170.0, out.yawDeg, 0.5)
    }

    @Test
    fun slerpHandlesCombinedPitchAndRollTargets() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 0.0, horizonLockStrength = 0.0, recenterFollowTauSec = 0.05),
        )
        val out = TravelPoseOut()
        assertTrue(stabilizer.step(0.0, 0.0, 0.0, neutralAccel, sampleDt, out))
        runConstantPose(stabilizer, out, 0.0, 45.0, -30.0, 1.5)
        assertEquals(45.0, out.pitchDeg, 0.5)
        assertEquals(-30.0, out.rollDeg, 0.5)
        assertTrue(out.yawDeg.isFinite() && abs(out.yawDeg) < 1.0)
    }

    @Test
    fun yawInputIsWrappedIntoCanonicalRange() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 0.0, horizonLockStrength = 0.0, recenterFollowTauSec = 0.05),
        )
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 370.0, 0.0, 0.0, 0.5)
        assertEquals(10.0, out.rawYawDeg, 0.01)
        assertEquals(10.0, out.yawDeg, 0.3)
        assertTrue(out.yawDeg in -180.0..180.0)
    }

    // ── Horizon-level lock ──────────────────────────────────────────────────

    @Test
    fun airplaneBankOf25DegreesIsCancelledToLevel() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 5.0) {
            val roll = if (t > 0.1) 25.0 else 0.0
            assertTrue(stabilizer.step(0.0, 0.0, roll, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertTrue(out.horizonLockActive)
        assertTrue("locked roll ${out.rollDeg}", abs(out.rollDeg) < 0.5)
        assertEquals(25.0, out.vehicleRollDeg, 0.5)
    }

    @Test
    fun bankEntryTransientSettlesSmoothly() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        var t = 0.0
        var rollAt500Ms = 0.0
        var rollAt2Sec = 0.0
        while (t < 2.5) {
            val roll = if (t > 0.1) 25.0 else 0.0
            assertTrue(stabilizer.step(0.0, 0.0, roll, neutralAccel, sampleDt, out))
            if (abs(t - 0.6) < sampleDt / 2.0) rollAt500Ms = out.rollDeg
            if (abs(t - 2.1) < sampleDt / 2.0) rollAt2Sec = out.rollDeg
            t += sampleDt
        }
        assertTrue("transient roll $rollAt500Ms should be positive and below 25", rollAt500Ms in 1.0..24.0)
        assertTrue("settled roll $rollAt2Sec should be much smaller", abs(rollAt2Sec) < abs(rollAt500Ms))
        assertTrue(abs(rollAt2Sec) < 3.0)
    }

    @Test
    fun airplanePitchTiltDuringClimbIsCancelled() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 5.0) {
            val pitch = if (t > 0.1) 8.0 else 0.0
            assertTrue(stabilizer.step(0.0, pitch, 0.0, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertTrue("locked pitch ${out.pitchDeg}", abs(out.pitchDeg) < 0.5)
        assertEquals(8.0, out.vehiclePitchDeg, 0.4)
    }

    @Test
    fun combined25DegreeBankAndBankedTurnStaysHorizonLocked() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, 0.46, 8.0, rollDeg = 25.0)
        assertTrue(out.vehicleTurnActive)
        assertTrue("roll not locked: ${out.rollDeg}", abs(out.rollDeg) < 0.5)
        assertTrue("workspace yaw drift: ${out.yawDeg}", abs(out.yawDeg) < 1.0)
        assertEquals(25.0, out.vehicleRollDeg, 0.5)
        assertTrue(out.turnConfidence > 0.9)
    }

    @Test
    fun stationaryModeDisablesHorizonLock() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.STATIONARY_6DOF)
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 0.0, 0.0, 15.0, 0.6)
        assertFalse(out.horizonLockActive)
        assertEquals(15.0, out.rollDeg, 0.6)
    }

    @Test
    fun horizonLockStrengthScalesTiltCancellation() {
        val config = filterOnlyConfig(
            horizonLockStrength = 0.5,
            turnDeadbandDeg = 0.0,
            recenterFollowTauSec = 0.05,
        )
        val stabilizer = customStabilizer(config)
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 5.0) {
            val roll = if (t > 0.1) 20.0 else 0.0
            assertTrue(stabilizer.step(0.0, 0.0, roll, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertTrue(out.horizonLockActive)
        assertEquals(10.0, out.rollDeg, 1.0)
        assertEquals(20.0, out.vehicleRollDeg, 0.6)
    }

    @Test
    fun zeroHorizonLockStrengthPreservesSustainedRoll() {
        val config = filterOnlyConfig(
            horizonLockStrength = 0.0,
            turnDeadbandDeg = 0.0,
            recenterFollowTauSec = 0.05,
        )
        val stabilizer = customStabilizer(config)
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 3.0) {
            val roll = if (t > 0.1) 15.0 else 0.0
            assertTrue(stabilizer.step(0.0, 0.0, roll, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertFalse(out.horizonLockActive)
        assertEquals(15.0, out.rollDeg, 0.4)
    }

    // ── Motion comfort guard ────────────────────────────────────────────────

    @Test
    fun calmCabinHasPerfectComfortAndNoRecommendations() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 0.0, 0.0, 0.0, 2.0)
        assertEquals(1.0, out.comfortScore, 0.001)
        assertEquals(0.0, out.turbulenceLevel, 0.001)
        assertEquals(0.0, out.vibrationRmsDeg, 0.001)
        assertEquals(0.0, out.cabinJerkRmsGPerSec, 0.001)
        assertEquals(0.0, out.recommendedFovTightenDeg, 0.001)
        assertFalse(out.horizonDotsEnabled)
        assertFalse(out.reduceWindowMotion)
        assertEquals(1.0, out.windowMotionScale, 0.001)
    }

    @Test
    fun turbulenceSpikeTriggersAllComfortRecommendations() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        val run = runTurbulence(stabilizer, out, 1.5, 0.12, 4.0)
        assertTrue("turbulence ${run.turbulence}", run.turbulence > 0.85)
        assertTrue("comfort ${run.comfort}", run.comfort < 0.15)
        assertTrue("vibration rms ${run.vibrationRms}", run.vibrationRms > 0.5)
        assertTrue("jerk rms ${run.jerkRms}", run.jerkRms > 1.0)
        assertTrue("fov tighten ${run.fovTighten}", run.fovTighten > 8.0)
        assertTrue(run.dots)
        assertTrue(run.reduceMotion)
        assertTrue("window scale ${run.windowScale}", run.windowScale < 0.5)
        assertTrue(run.windowScale >= stabilizer.config.windowMotionMinScale - 0.001)
    }

    @Test
    fun turbulenceSeverityIsMonotonic() {
        val mild = runTurbulence(
            TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN),
            TravelPoseOut(),
            0.12,
            0.02,
            3.0,
        )
        val moderate = runTurbulence(
            TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN),
            TravelPoseOut(),
            0.6,
            0.06,
            3.0,
        )
        val severe = runTurbulence(
            TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN),
            TravelPoseOut(),
            2.0,
            0.2,
            3.0,
        )
        assertTrue(mild.turbulence <= moderate.turbulence)
        assertTrue(moderate.turbulence <= severe.turbulence)
        assertTrue(mild.comfort >= moderate.comfort)
        assertTrue(moderate.comfort >= severe.comfort)
        assertTrue(mild.fovTighten <= moderate.fovTighten)
        assertTrue(moderate.fovTighten <= severe.fovTighten)
        assertTrue(mild.windowScale >= moderate.windowScale)
        assertTrue(moderate.windowScale >= severe.windowScale)
        assertTrue(mild.vibrationRms <= severe.vibrationRms)
    }

    @Test
    fun fovTighteningNeverExceedsConfiguredMaximum() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        val run = runTurbulence(stabilizer, out, 4.0, 0.3, 5.0)
        assertTrue(run.fovTighten >= 0.0)
        assertTrue(run.fovTighten <= stabilizer.config.fovTightenMaxDeg + 1e-6)
        assertEquals(stabilizer.config.windowMotionMinScale, run.windowScale, 0.01)
    }

    @Test
    fun horizonDotsEnableBeforeWindowMotionReduction() {
        val config = TravelStabilizerConfig(
            vibrationRefDeg = 1.2,
            horizonDotsThreshold = 0.35,
            windowMotionThreshold = 0.5,
            windowMotionMinScale = 0.35,
        )
        val guard = MotionComfortGuard(config)
        // Single-axis constant removed yaw of 1.0 deg -> RMS = sqrt(1/3) = 0.577 deg,
        // normalized turbulence target = 0.577 / 1.2 = 0.481.
        var t = 0.0
        while (t < 3.0) {
            assertTrue(guard.updateFromVibration(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, sampleDt))
            t += sampleDt
        }
        assertTrue("turbulence ${guard.turbulenceLevel}", guard.turbulenceLevel in 0.42..0.49)
        assertTrue(guard.horizonDotsEnabled)
        assertFalse(guard.reduceWindowMotion)
        assertEquals(1.0, guard.windowMotionScale, 0.001)
        assertTrue(guard.recommendedFovTightenDeg > 0.0)
        assertFalse(guard.snapshot().isComfortable)
    }

    @Test
    fun mildVibrationDoesNotEnableHorizonDots() {
        val guard = MotionComfortGuard(
            TravelStabilizerConfig(
                vibrationRefDeg = 1.2,
                horizonDotsThreshold = 0.35,
                windowMotionThreshold = 0.5,
            ),
        )
        // Single-axis 0.5 deg removed vibration -> normalized 0.24, below 0.35.
        var t = 0.0
        while (t < 3.0) {
            assertTrue(guard.updateFromVibration(0.5, 0.0, 0.0, 0.0, 0.0, 0.0, sampleDt))
            t += sampleDt
        }
        assertTrue(guard.turbulenceLevel < 0.3)
        assertFalse(guard.horizonDotsEnabled)
        assertFalse(guard.reduceWindowMotion)
        assertEquals(0.0, guard.recommendedFovTightenDeg, 0.001)
        assertTrue(guard.snapshot().isComfortable)
    }

    @Test
    fun strongerVibrationEnablesWindowMotionReduction() {
        val guard = MotionComfortGuard(
            TravelStabilizerConfig(
                vibrationRefDeg = 1.2,
                horizonDotsThreshold = 0.35,
                windowMotionThreshold = 0.5,
                windowMotionMinScale = 0.35,
            ),
        )
        var t = 0.0
        while (t < 3.0) {
            assertTrue(guard.updateFromVibration(1.0, 1.0, 1.0, 0.0, 0.0, 0.0, sampleDt))
            t += sampleDt
        }
        // All-axis 1.0 deg -> RMS 1.0 deg -> normalized 0.833.
        assertTrue("turbulence ${guard.turbulenceLevel}", guard.turbulenceLevel in 0.75..0.9)
        assertTrue(guard.horizonDotsEnabled)
        assertTrue(guard.reduceWindowMotion)
        assertTrue(guard.windowMotionScale in 0.35..0.8)
        assertTrue(guard.windowMotionScale >= 0.35 - 1e-9)
    }

    @Test
    fun comfortRecoversAfterTurbulenceEnds() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        val run = runTurbulence(stabilizer, out, 1.5, 0.12, 3.0)
        assertTrue(run.turbulence > 0.8)
        runConstantPose(stabilizer, out, 0.0, 0.0, 0.0, 12.0)
        assertTrue("turbulence ${out.turbulenceLevel}", out.turbulenceLevel < 0.08)
        assertTrue("comfort ${out.comfortScore}", out.comfortScore > 0.92)
        assertTrue(out.recommendedFovTightenDeg < 0.5)
        assertFalse(out.horizonDotsEnabled)
        assertFalse(out.reduceWindowMotion)
        assertEquals(1.0, out.windowMotionScale, 0.02)
    }

    @Test
    fun cabinJerkAloneCanDriveTurbulence() {
        val guard = MotionComfortGuard(
            TravelStabilizerConfig(
                vibrationRefDeg = 1.2,
                jerkRefGPerSec = 2.5,
                horizonDotsThreshold = 0.35,
            ),
        )
        var t = 0.0
        val omega = 2.0 * PI * 5.0
        while (t < 4.0) {
            val accel = 0.25 * sin(omega * t)
            assertTrue(guard.updateFromVibration(0.0, 0.0, 0.0, accel, 0.0, 1.0, sampleDt))
            t += sampleDt
        }
        assertTrue("jerk rms ${guard.rmsCabinJerkGPerSec}", guard.rmsCabinJerkGPerSec > 0.5)
        assertTrue("turbulence ${guard.turbulenceLevel}", guard.turbulenceLevel > 0.25)
        assertTrue(guard.comfortScore < 0.8)
    }

    @Test
    fun comfortGuardRejectsInvalidInputsAndPreservesState() {
        val guard = MotionComfortGuard(TravelStabilizerConfig())
        var t = 0.0
        while (t < 0.5) {
            assertTrue(guard.updateFromVibration(0.1, 0.0, 0.0, 0.0, 0.0, 0.0, sampleDt))
            t += sampleDt
        }
        val rms = guard.rmsVibrationDeg
        val score = guard.comfortScore
        assertFalse(guard.updateFromVibration(Double.NaN, 0.0, 0.0, 0.0, 0.0, 0.0, sampleDt))
        assertFalse(guard.updateFromVibration(0.0, Double.POSITIVE_INFINITY, 0.0, 0.0, 0.0, 0.0, sampleDt))
        assertFalse(guard.updateFromVibration(0.0, 0.0, 0.0, Double.NaN, 0.0, 0.0, sampleDt))
        assertFalse(guard.updateFromVibration(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertFalse(guard.updateFromVibration(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -0.1))
        assertEquals(rms, guard.rmsVibrationDeg, 0.0)
        assertEquals(score, guard.comfortScore, 0.0)
    }

    @Test
    fun comfortGuardSnapshotMatchesFieldsAndResetRestoresCalm() {
        val guard = MotionComfortGuard(
            TravelStabilizerConfig(
                vibrationRefDeg = 1.0,
                horizonDotsThreshold = 0.3,
                windowMotionThreshold = 0.4,
            ),
        )
        var t = 0.0
        while (t < 2.0) {
            assertTrue(guard.updateFromVibration(2.0, 2.0, 2.0, 0.3, 0.0, 1.0, sampleDt))
            t += sampleDt
        }
        val snapshot = guard.snapshot()
        assertEquals(guard.comfortScore, snapshot.comfortScore, 0.0)
        assertEquals(guard.rmsVibrationDeg, snapshot.rmsVibrationDeg, 0.0)
        assertEquals(guard.rmsCabinJerkGPerSec, snapshot.rmsCabinJerkGPerSec, 0.0)
        assertEquals(guard.turbulenceLevel, snapshot.turbulenceLevel, 0.0)
        assertEquals(guard.recommendedFovTightenDeg, snapshot.recommendedFovTightenDeg, 0.0)
        assertEquals(guard.horizonDotsEnabled, snapshot.horizonDotsEnabled)
        assertEquals(guard.reduceWindowMotion, snapshot.reduceWindowMotion)
        assertEquals(guard.windowMotionScale, snapshot.windowMotionScale, 0.0)
        assertTrue(snapshot.hasActiveRecommendation)

        guard.reset()
        assertEquals(1.0, guard.comfortScore, 0.0)
        assertEquals(0.0, guard.turbulenceLevel, 0.0)
        assertEquals(0.0, guard.rmsVibrationDeg, 0.0)
        assertEquals(0.0, guard.rmsCabinJerkGPerSec, 0.0)
        assertFalse(guard.horizonDotsEnabled)
        assertFalse(guard.reduceWindowMotion)
        assertEquals(1.0, guard.windowMotionScale, 0.0)
    }

    // ── NaN safety & invalid input handling ──────────────────────────────────

    @Test
    fun nanHeadInputIsRejectedWithoutStateMutation() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 0.0))
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 12.0, 3.0, -2.0, 0.5)
        val stateBefore = stabilizer.state.value
        val yawBefore = out.yawDeg
        val pitchBefore = out.pitchDeg
        val rollBefore = out.rollDeg
        val comfortBefore = out.comfortScore

        assertFalse(stabilizer.step(Double.NaN, 3.0, -2.0, neutralAccel, sampleDt, out))
        assertFalse(stabilizer.step(12.0, Double.NaN, -2.0, neutralAccel, sampleDt, out))
        assertFalse(stabilizer.step(12.0, 3.0, Double.NaN, neutralAccel, sampleDt, out))
        assertFalse(stabilizer.step(Double.POSITIVE_INFINITY, 3.0, -2.0, neutralAccel, sampleDt, out))
        assertFalse(stabilizer.step(Double.NEGATIVE_INFINITY, 3.0, -2.0, neutralAccel, sampleDt, out))

        assertEquals(yawBefore, out.yawDeg, 0.0)
        assertEquals(pitchBefore, out.pitchDeg, 0.0)
        assertEquals(rollBefore, out.rollDeg, 0.0)
        assertEquals(comfortBefore, out.comfortScore, 0.0)
        assertEquals(stateBefore, stabilizer.state.value)

        runConstantPose(stabilizer, out, 12.0, 3.0, -2.0, 0.2)
        assertFinitePose(out)
        assertEquals(12.0, out.yawDeg, 0.1)
    }

    @Test
    fun invalidAccelAndDtAreRejectedWithoutStateMutation() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 0.0))
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 5.0, 0.0, 0.0, 0.2)
        val yawBefore = out.yawDeg

        assertFalse(stabilizer.step(5.0, 0.0, 0.0, doubleArrayOf(Double.NaN, 0.0, 1.0), sampleDt, out))
        assertFalse(stabilizer.step(5.0, 0.0, 0.0, doubleArrayOf(0.0, Double.NaN, 1.0), sampleDt, out))
        assertFalse(stabilizer.step(5.0, 0.0, 0.0, doubleArrayOf(0.0, 0.0, Double.NEGATIVE_INFINITY), sampleDt, out))
        assertFalse(stabilizer.step(5.0, 0.0, 0.0, neutralAccel, 0.0, out))
        assertFalse(stabilizer.step(5.0, 0.0, 0.0, neutralAccel, -0.01, out))
        assertFalse(stabilizer.step(5.0, 0.0, 0.0, neutralAccel, Double.NaN, out))
        assertFalse(stabilizer.step(5.0, 0.0, 0.0, neutralAccel, Double.POSITIVE_INFINITY, out))
        assertEquals(yawBefore, out.yawDeg, 0.0)
    }

    @Test
    fun shortAccelerationArrayIsRejected() {
        val stabilizer = customStabilizer(filterOnlyConfig())
        val out = TravelPoseOut()
        assertFalse(stabilizer.step(0.0, 0.0, 0.0, doubleArrayOf(0.0, 0.0), sampleDt, out))
        assertFalse(stabilizer.step(0.0, 0.0, 0.0, doubleArrayOf(), sampleDt, out))
        assertTrue(stabilizer.step(0.0, 0.0, 0.0, neutralAccel, sampleDt, out))
        assertTrue(out.initialized)
    }

    @Test
    fun extremeInputsRemainFiniteAndBounded() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 0.0))
        val out = TravelPoseOut()
        val wild = doubleArrayOf(1e9, -1e9, 1e9)
        var t = 0.0
        while (t < 1.0) {
            assertTrue(stabilizer.step(1e9 * sin(t * 30.0), -1e9, 1e9, wild, sampleDt, out))
            assertFinitePose(out)
            assertTrue(out.yawDeg in -180.0..180.0)
            assertTrue(abs(out.pitchDeg) <= stabilizer.config.maxPitchDeg + 1e-6)
            assertTrue(out.rollDeg in -180.0..180.0)
            assertTrue(out.comfortScore in 0.0..1.0)
            assertTrue(out.turbulenceLevel in 0.0..1.0)
            assertTrue(out.windowMotionScale in 0.0..1.0)
            assertTrue(out.recommendedFovTightenDeg <= stabilizer.config.fovTightenMaxDeg + 1e-6)
            t += sampleDt
        }
    }

    @Test
    fun invalidInputDoesNotCorruptSubsequentTurnCompensation() {
        val stabilizer = customStabilizer(filterOnlyConfig(turnDeadbandDeg = 6.0, recenterFollowTauSec = 0.12))
        val out = TravelPoseOut()
        runTurn(stabilizer, out, 3.0, 0.15, 3.0)
        val heading = out.vehicleHeadingDeg
        assertFalse(stabilizer.step(Double.NaN, 0.0, 0.0, neutralAccel, sampleDt, out))
        assertEquals(heading, out.vehicleHeadingDeg, 0.0)
        runTurn(stabilizer, out, 3.0, 0.15, 3.0)
        assertTrue(out.vehicleTurnActive)
        assertTrue(out.vehicleHeadingDeg > heading)
        assertFinitePose(out)
    }

    // ── StateFlow telemetry, modes, resets, hot path ─────────────────────────

    @Test
    fun stateFlowStartsUninitializedWithSelectedMode() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.HIGH_SPEED_TRAIN)
        val state = stabilizer.state.value
        assertEquals(TravelVehicleMode.HIGH_SPEED_TRAIN, state.mode)
        assertFalse(state.initialized)
        assertEquals(1.0, state.comfort.comfortScore, 0.0)
        assertEquals(0.0, state.yawDeg, 0.0)
    }

    @Test
    fun stateFlowPublishesStabilizedPoseAfterStepping() {
        val stabilizer = TravelHorizonStabilizer(
            TravelVehicleMode.CUSTOM,
            filterOnlyConfig(turnDeadbandDeg = 0.0, autoPublishState = true),
        )
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 12.0, 0.0, 0.0, 0.6)
        val state = stabilizer.state.value
        assertTrue(state.initialized)
        assertEquals(TravelVehicleMode.CUSTOM, state.mode)
        assertEquals(out.yawDeg, state.yawDeg, 0.5)
        assertEquals(out.pitchDeg, state.pitchDeg, 0.5)
        assertEquals(out.rollDeg, state.rollDeg, 0.5)
        assertEquals(out.comfortScore, state.comfort.comfortScore, 0.5)
    }

    @Test
    fun stateFlowFlagsUpdateImmediatelyOnDiscreteTransitions() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        var t = 0.0
        var sawDots = false
        while (t < 4.0) {
            val yaw = 1.5 * sin(2.0 * PI * 6.0 * t)
            val pitch = 1.5 * sin(2.0 * PI * 6.0 * t + 0.7)
            val roll = 1.5 * sin(2.0 * PI * 6.0 * t + 1.4)
            assertTrue(
                stabilizer.step(
                    yaw,
                    pitch,
                    roll,
                    doubleArrayOf(0.12 * sin(2.0 * PI * 5.0 * t), 0.0, 1.0),
                    sampleDt,
                    out,
                ),
            )
            if (out.horizonDotsEnabled) {
                assertTrue(stabilizer.state.value.comfort.horizonDotsEnabled)
                sawDots = true
            }
            if (out.vehicleTurnActive) {
                assertTrue(stabilizer.state.value.vehicleTurnActive)
            }
            t += sampleDt
        }
        assertTrue(sawDots)
    }

    @Test
    fun manualPublishModeAvoidsTelemetryAllocationsUntilRequested() {
        val stabilizer = customStabilizer(
            filterOnlyConfig(turnDeadbandDeg = 0.0, autoPublishState = false),
        )
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 9.0, 0.0, 0.0, 0.8)
        assertFalse(stabilizer.state.value.initialized)
        stabilizer.publishState()
        assertTrue(stabilizer.state.value.initialized)
        assertEquals(9.0, stabilizer.state.value.yawDeg, 0.3)
    }

    @Test
    fun setModeAppliesPresetResetsDynamicsAndPublishesState() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.STATIONARY_6DOF)
        val out = TravelPoseOut()
        runConstantPose(stabilizer, out, 10.0, 0.0, 0.0, 0.4)
        assertTrue(out.initialized)

        stabilizer.setMode(TravelVehicleMode.AIRPLANE_CABIN)
        assertEquals(TravelVehicleMode.AIRPLANE_CABIN, stabilizer.mode)
        assertEquals(TravelVehicleMode.AIRPLANE_CABIN.defaultConfig(), stabilizer.config)
        assertFalse(stabilizer.state.value.initialized)
        assertEquals(TravelVehicleMode.AIRPLANE_CABIN, stabilizer.state.value.mode)

        val custom = filterOnlyConfig(
            horizonLockStrength = 0.25,
            turnDeadbandDeg = 2.0,
            autoPublishState = false,
        )
        stabilizer.setMode(TravelVehicleMode.CUSTOM, custom)
        assertEquals(TravelVehicleMode.CUSTOM, stabilizer.mode)
        assertEquals(custom, stabilizer.config)
        assertEquals(custom, stabilizer.turnCompensator.config)
        assertEquals(custom, stabilizer.comfortGuard.config)
    }

    @Test
    fun updateConfigPropagatesToSubComponents() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.CUSTOM)
        val newConfig = filterOnlyConfig(
            vibrationCutoffHz = 0.8,
            horizonLockStrength = 0.6,
            turnDeadbandDeg = 8.0,
        )
        stabilizer.updateConfig(newConfig)
        assertEquals(newConfig, stabilizer.config)
        assertEquals(newConfig, stabilizer.turnCompensator.config)
        assertEquals(newConfig, stabilizer.comfortGuard.config)
    }

    @Test
    fun resetRestoresCleanStateAfterMotionAndTurbulence() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN)
        val out = TravelPoseOut()
        runTurbulence(stabilizer, out, 1.5, 0.12, 2.0)
        assertTrue(out.turbulenceLevel > 0.5)
        runTurn(stabilizer, out, 3.0, 0.2, 3.0)
        assertTrue(out.vehicleTurnActive)

        stabilizer.reset()
        val state = stabilizer.state.value
        assertFalse(state.initialized)
        assertEquals(0.0, state.yawDeg, 0.0)
        assertEquals(0.0, state.vehicleHeadingDeg, 0.0)
        assertEquals(1.0, state.comfort.comfortScore, 0.0)
        assertFalse(state.comfort.horizonDotsEnabled)
        assertEquals(0.0, stabilizer.turnCompensator.vehicleHeadingDeg, 0.0)
        assertEquals(1.0, stabilizer.comfortGuard.comfortScore, 0.0)

        val fresh = TravelPoseOut()
        assertTrue(stabilizer.step(0.0, 0.0, 0.0, neutralAccel, sampleDt, fresh))
        assertTrue(fresh.initialized)
        assertFinitePose(fresh)
        assertEquals(1.0, fresh.comfortScore, 0.001)
    }

    @Test
    fun tripleOverloadMatchesArrayOverloadExactly() {
        val cfg = filterOnlyConfig(vibrationCutoffHz = 1.0, turnDeadbandDeg = 4.0, horizonLockStrength = 0.4)
        val arrayStabilizer = customStabilizer(cfg)
        val tripleStabilizer = customStabilizer(cfg)
        val outArray = TravelPoseOut()
        val outTriple = TravelPoseOut()
        var t = 0.0
        var stepIndex = 0
        while (t < 1.5) {
            val yaw = 12.0 * sin(2.0 * PI * 2.0 * t)
            val pitch = 3.0 * sin(2.0 * PI * 3.0 * t)
            val roll = 2.0 * sin(2.0 * PI * 4.0 * t)
            val ax = 0.05 * sin(t * 5.0)
            val ay = 0.02 * sin(t * 7.0)
            val az = 1.0
            assertTrue(
                arrayStabilizer.step(
                    yaw,
                    pitch,
                    roll,
                    doubleArrayOf(ax, ay, az),
                    sampleDt,
                    outArray,
                ),
            )
            assertTrue(
                tripleStabilizer.step(
                    yaw,
                    pitch,
                    roll,
                    Triple(ax, ay, az),
                    sampleDt,
                    outTriple,
                ),
            )
            if (stepIndex % 13 == 0) {
                assertEquals(outArray.yawDeg, outTriple.yawDeg, 1e-9)
                assertEquals(outArray.pitchDeg, outTriple.pitchDeg, 1e-9)
                assertEquals(outArray.rollDeg, outTriple.rollDeg, 1e-9)
                assertEquals(outArray.comfortScore, outTriple.comfortScore, 1e-9)
                assertEquals(outArray.turbulenceLevel, outTriple.turbulenceLevel, 1e-9)
                assertEquals(outArray.vehicleTurnActive, outTriple.vehicleTurnActive)
            }
            stepIndex++
            t += sampleDt
        }
    }

    @Test
    fun repeatedHotPathIsDeterministicAndFinite() {
        val cfg = filterOnlyConfig(turnDeadbandDeg = 4.0, horizonLockStrength = 0.5)
        val left = customStabilizer(cfg)
        val right = customStabilizer(cfg)
        val leftOut = TravelPoseOut()
        val rightOut = TravelPoseOut()
        var t = 0.0
        var lastYaw = 0.0
        while (t < 4.0) {
            val yaw = 20.0 * sin(2.0 * PI * 0.3 * t) + 1.2 * sin(2.0 * PI * 7.0 * t)
            val pitch = 1.5 + 0.9 * sin(2.0 * PI * 9.0 * t)
            val roll = -2.0 + 1.0 * sin(2.0 * PI * 5.0 * t)
            val accel = doubleArrayOf(0.04 * sin(t * 4.0), 0.03 * sin(t * 6.0), 1.0)
            assertTrue(left.step(yaw, pitch, roll, accel, sampleDt, leftOut))
            assertTrue(right.step(yaw, pitch, roll, accel, sampleDt, rightOut))
            lastYaw = leftOut.yawDeg
            assertFinitePose(leftOut)
            t += sampleDt
        }
        assertEquals(lastYaw, rightOut.yawDeg, 1e-12)
        assertEquals(leftOut.pitchDeg, rightOut.pitchDeg, 1e-12)
        assertEquals(leftOut.rollDeg, rightOut.rollDeg, 1e-12)
        assertEquals(leftOut.comfortScore, rightOut.comfortScore, 1e-12)
        assertEquals(leftOut.vibrationRmsDeg, rightOut.vibrationRmsDeg, 1e-12)
    }

    @Test
    fun customModeUsesSuppliedInitialConfig() {
        val custom = filterOnlyConfig(turnDeadbandDeg = 2.0, horizonLockStrength = 0.3)
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.CUSTOM, custom)
        assertEquals(custom, stabilizer.config)
        assertEquals(custom, stabilizer.turnCompensator.config)
        assertEquals(custom, stabilizer.comfortGuard.config)
        assertEquals(2.0, stabilizer.config.turnDeadbandDeg, 0.0)
    }

    @Test
    fun outputBufferResetRestoresNeutralDefaults() {
        val out = TravelPoseOut()
        runConstantPose(
            TravelHorizonStabilizer(TravelVehicleMode.AIRPLANE_CABIN),
            out,
            10.0,
            5.0,
            5.0,
            0.5,
        )
        assertTrue(out.initialized)
        out.reset()
        assertEquals(0.0, out.yawDeg, 0.0)
        assertEquals(0.0, out.pitchDeg, 0.0)
        assertEquals(0.0, out.rollDeg, 0.0)
        assertEquals(1.0, out.comfortScore, 0.0)
        assertEquals(1.0, out.windowMotionScale, 0.0)
        assertFalse(out.horizonDotsEnabled)
        assertFalse(out.reduceWindowMotion)
        assertFalse(out.vehicleTurnActive)
        assertFalse(out.intentionalHeadTurn)
        assertFalse(out.horizonLockActive)
        assertFalse(out.initialized)
    }

    @Test
    fun turnCompensationOutResetRestoresDefaults() {
        val out = TurnCompensationOut()
        out.seatRelativeYawDeg = 12.0
        out.gatedYawDeg = 6.0
        out.recenterCorrectionDeg = -6.0
        out.vehicleHeadingDeg = 4.0
        out.vehicleYawRateDegPerSec = 3.0
        out.lateralAccelG = 0.2
        out.turnConfidence = 0.9
        out.vehicleTurnActive = true
        out.intentionalHeadTurn = true
        out.reset()
        assertEquals(0.0, out.seatRelativeYawDeg, 0.0)
        assertEquals(0.0, out.gatedYawDeg, 0.0)
        assertEquals(0.0, out.recenterCorrectionDeg, 0.0)
        assertEquals(0.0, out.vehicleHeadingDeg, 0.0)
        assertEquals(0.0, out.vehicleYawRateDegPerSec, 0.0)
        assertEquals(0.0, out.lateralAccelG, 0.0)
        assertEquals(0.0, out.turnConfidence, 0.0)
        assertFalse(out.vehicleTurnActive)
        assertFalse(out.intentionalHeadTurn)
    }

    @Test
    fun stationaryModeHeadTrackingPassesThroughWithMinimalLag() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.STATIONARY_6DOF)
        val out = TravelPoseOut()
        assertTrue(stabilizer.step(0.0, 0.0, 0.0, neutralAccel, sampleDt, out))
        assertTrue(stabilizer.step(25.0, -10.0, 5.0, neutralAccel, sampleDt, out))
        var t = 0.0
        while (t < 0.5) {
            assertTrue(stabilizer.step(25.0, -10.0, 5.0, neutralAccel, sampleDt, out))
            t += sampleDt
        }
        assertEquals(25.0, out.yawDeg, 0.2)
        assertEquals(-10.0, out.pitchDeg, 0.2)
        assertEquals(5.0, out.rollDeg, 0.2)
        assertFalse(out.horizonLockActive)
        // Stationary mode still rejects high-frequency 6 Hz vibration.
        val stats = runSineYaw(TravelHorizonStabilizer(TravelVehicleMode.STATIONARY_6DOF), TravelPoseOut(), 6.0, 2.0, 7.0)
        assertTrue(stats.outRms < stats.rawRms * 0.25)
    }

    @Test
    fun carPassengerModeHandlesRoadBumpsAndTurnsTogether() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.CAR_PASSENGER)
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 6.0) {
            val yaw = 3.5 * t + 0.8 * sin(2.0 * PI * 11.0 * t)
            val pitch = 1.2 * sin(2.0 * PI * 7.0 * t)
            val roll = 2.5 + 0.8 * sin(2.0 * PI * 9.0 * t)
            val accel = doubleArrayOf(0.18 + 0.05 * sin(2.0 * PI * 6.0 * t), 0.04, 1.0)
            assertTrue(stabilizer.step(yaw, pitch, roll, accel, sampleDt, out))
            t += sampleDt
        }
        assertFinitePose(out)
        assertTrue(out.vehicleTurnActive)
        assertTrue("workspace yaw should stay near seat axis, got ${out.yawDeg}", abs(out.yawDeg) < 1.5)
        assertTrue("road roll should be horizon locked, got ${out.rollDeg}", abs(out.rollDeg) < 1.0)
        assertTrue(out.turnConfidence > 0.85)
    }

    @Test
    fun trainModeDetectsGentleCurveAndFiltersTrackVibration() {
        val stabilizer = TravelHorizonStabilizer(TravelVehicleMode.HIGH_SPEED_TRAIN)
        val out = TravelPoseOut()
        var t = 0.0
        while (t < 8.0) {
            val yaw = 1.2 * t + 0.9 * sin(2.0 * PI * 8.0 * t)
            val roll = 6.0 + 0.6 * sin(2.0 * PI * 10.0 * t)
            val accel = doubleArrayOf(0.06, 0.0, 1.0)
            assertTrue(stabilizer.step(yaw, 0.0, roll, accel, sampleDt, out))
            t += sampleDt
        }
        assertFinitePose(out)
        assertTrue(out.vehicleTurnActive)
        assertTrue(abs(out.yawDeg) < 1.5)
        assertTrue("banked track roll should be largely cancelled, got ${out.rollDeg}", abs(out.rollDeg) < 1.2)
    }
}
