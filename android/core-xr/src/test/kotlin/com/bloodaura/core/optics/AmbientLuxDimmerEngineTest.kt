package com.bloodaura.core.optics

import kotlin.math.abs
import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientLuxDimmerEngineTest {

    private val allModes: List<AmbientLuxMode> = listOf(
        AmbientLuxMode.AR_WALKING_SAFE,
        AmbientLuxMode.WORK_CONTRAST,
        AmbientLuxMode.CINEMA_IMMERSION,
    )

    private fun logLuxSweep(): List<Double> {
        val luxes = ArrayList<Double>()
        var exponent = -1.0
        while (exponent <= 5.0001) {
            luxes.add(10.0.powCompat(exponent))
            exponent += 0.1
        }
        return luxes
    }

    private fun Double.powCompat(exponent: Double): Double =
        Math.pow(this, exponent)

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        var thrown = false
        try {
            block()
        } catch (error: IllegalArgumentException) {
            thrown = true
        }
        assertTrue("Expected IllegalArgumentException", thrown)
    }

    // ── Policy: log-lux domain ──────────────────────────────────────────────

    @Test
    fun policyExposesAuraHardwareEnvelope() {
        assertEquals(0.1, LuxDimmingPolicy.MIN_AMBIENT_LUX, 0.0)
        assertEquals(100_000.0, LuxDimmingPolicy.MAX_AMBIENT_LUX, 0.0)
        assertEquals(40f, LuxDimmingPolicy.MIN_OLED_NITS, 0f)
        assertEquals(1050f, LuxDimmingPolicy.MAX_OLED_NITS, 0f)
        assertEquals(0, LuxDimmingPolicy.MIN_ELECTROCHROMIC_LEVEL)
        assertEquals(5, LuxDimmingPolicy.MAX_ELECTROCHROMIC_LEVEL)
    }

    @Test
    fun normalizedLogLuxMapsPitchDarkBedroomToZero() {
        assertEquals(0.0, LuxDimmingPolicy.normalizedLogLux(0.1), 1e-9)
        assertEquals(0.0, LuxDimmingPolicy.normalizedLogLux(0.01), 1e-9)
    }

    @Test
    fun normalizedLogLuxMapsMiddaySunToZero() {
        assertEquals(1.0, LuxDimmingPolicy.normalizedLogLux(100_000.0), 1e-9)
        assertEquals(1.0, LuxDimmingPolicy.normalizedLogLux(1_000_000.0), 1e-9)
    }

    @Test
    fun normalizedLogLuxIsHalfwayAtGeometricMidpoint() {
        assertEquals(0.5, LuxDimmingPolicy.normalizedLogLux(100.0), 1e-9)
    }

    @Test
    fun normalizedLogLuxIsStrictlyMonotonicAcrossSixDecades() {
        val sweep = logLuxSweep()
        var previous = -1.0
        for (lux in sweep) {
            val normalized = LuxDimmingPolicy.normalizedLogLux(lux)
            assertTrue(normalized >= previous)
            previous = normalized
        }
    }

    @Test
    fun luxAtNormalizedInvertsNormalizedLogLux() {
        for (fraction in listOf(0.0, 0.2, 0.5, 0.75, 1.0)) {
            val lux = LuxDimmingPolicy.luxAtNormalized(fraction)
            assertEquals(fraction, LuxDimmingPolicy.normalizedLogLux(lux), 1e-9)
        }
    }

    @Test
    fun sanitizeLuxClampsOutOfRangeAndNonFiniteInputs() {
        assertEquals(0.1, LuxDimmingPolicy.sanitizeLux(-50.0), 0.0)
        assertEquals(0.1, LuxDimmingPolicy.sanitizeLux(0.0), 0.0)
        assertEquals(100_000.0, LuxDimmingPolicy.sanitizeLux(1e12), 0.0)
        assertEquals(0.1, LuxDimmingPolicy.sanitizeLux(Double.NaN), 0.0)
        assertEquals(100_000.0, LuxDimmingPolicy.sanitizeLux(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.1, LuxDimmingPolicy.sanitizeLux(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(42.0, LuxDimmingPolicy.sanitizeLux(42.0), 0.0)
    }

    // ── Policy: AR_WALKING_SAFE ─────────────────────────────────────────────

    @Test
    fun arWalkingSafeStartsAtLevelZeroAndFortyNitsInDarkBedroom() {
        val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.AR_WALKING_SAFE, 0.1)
        assertEquals(0, target.electrochromicLevel)
        assertEquals(40f, target.oledBrightnessNits, 0.001f)
    }

    @Test
    fun arWalkingSafeCapsDimmingAtLevelTwoInDirectSun() {
        for (lux in listOf(1_000.0, 10_000.0, 50_000.0, 100_000.0)) {
            val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.AR_WALKING_SAFE, lux)
            assertEquals(2, target.electrochromicLevel)
        }
    }

    @Test
    fun arWalkingSafeBoostsMicroOledToPeakInDirectSun() {
        val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.AR_WALKING_SAFE, 100_000.0)
        assertEquals(1050f, target.oledBrightnessNits, 0.001f)
    }

    @Test
    fun arWalkingSafeNeverExceedsLevelTwoAcrossFullSweep() {
        for (lux in logLuxSweep()) {
            val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.AR_WALKING_SAFE, lux)
            assertTrue(target.electrochromicLevel in 0..2)
            assertTrue(target.oledBrightnessNits in 40f..1050f)
        }
    }

    // ── Policy: WORK_CONTRAST ───────────────────────────────────────────────

    @Test
    fun workContrastFloorsAtLevelOneAndOneEightyNitsInDark() {
        val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.WORK_CONTRAST, 0.1)
        assertEquals(1, target.electrochromicLevel)
        assertEquals(180f, target.oledBrightnessNits, 0.001f)
    }

    @Test
    fun workContrastReachesLevelFourAndSevenFiftyNitsInSun() {
        val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.WORK_CONTRAST, 100_000.0)
        assertEquals(4, target.electrochromicLevel)
        assertEquals(750f, target.oledBrightnessNits, 0.001f)
    }

    @Test
    fun workContrastStaysWithinLevelOneToFourAndNitsBand() {
        for (lux in logLuxSweep()) {
            val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.WORK_CONTRAST, lux)
            assertTrue(target.electrochromicLevel in 1..4)
            assertTrue(target.oledBrightnessNits in 180f..750f)
        }
    }

    @Test
    fun workContrastMaintainsAtLeastTenToOneReadingContrastAcrossFullSweep() {
        for (lux in logLuxSweep()) {
            val ratio = LuxDimmingPolicy.estimatedReadingContrast(
                AmbientLuxMode.WORK_CONTRAST,
                lux,
            )
            assertTrue("ratio=$ratio at lux=$lux", ratio >= 10.0)
        }
    }

    @Test
    fun workContrastDirectSunContrastIsAtLeastTenToOne() {
        val ratio = LuxDimmingPolicy.contrastRatio(
            ambientLux = 100_000.0,
            electrochromicLevel = 4,
            oledBrightnessNits = 750f,
        )
        assertTrue(ratio >= LuxDimmingPolicy.MIN_READING_CONTRAST_RATIO)
        assertTrue(ratio > 15.0)
    }

    @Test
    fun workContrastEstimatedContrastMatchesDirectCalculation() {
        val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.WORK_CONTRAST, 5_000.0)
        val direct = LuxDimmingPolicy.contrastRatio(
            5_000.0,
            target.electrochromicLevel,
            target.oledBrightnessNits,
        )
        assertEquals(
            direct,
            LuxDimmingPolicy.estimatedReadingContrast(AmbientLuxMode.WORK_CONTRAST, 5_000.0),
            1e-9,
        )
    }

    // ── Policy: CINEMA_IMMERSION ────────────────────────────────────────────

    @Test
    fun cinemaImmersionBiasesToLevelFiveInAnyLitRoom() {
        for (lux in listOf(5.0, 10.0, 25.0, 100.0, 1_000.0, 100_000.0)) {
            assertEquals(
                "lux=$lux",
                5,
                LuxDimmingPolicy.electrochromicLevelFor(
                    AmbientLuxMode.CINEMA_IMMERSION,
                    lux,
                ),
            )
        }
    }

    @Test
    fun cinemaImmersionDropsToLevelTwoInDarkBedroom() {
        assertEquals(
            2,
            LuxDimmingPolicy.electrochromicLevelFor(AmbientLuxMode.CINEMA_IMMERSION, 0.1),
        )
        assertEquals(
            2,
            LuxDimmingPolicy.electrochromicLevelFor(AmbientLuxMode.CINEMA_IMMERSION, 0.2),
        )
    }

    @Test
    fun cinemaImmersionStaysWithinLevelTwoToFiveAcrossSweep() {
        for (lux in logLuxSweep()) {
            val target = LuxDimmingPolicy.rawTarget(AmbientLuxMode.CINEMA_IMMERSION, lux)
            assertTrue(target.electrochromicLevel in 2..5)
            assertTrue(target.oledBrightnessNits in 40f..550f)
        }
    }

    @Test
    fun cinemaImmersionKeepsDarkBedroomNitsGentlerThanWorkMode() {
        val dark = 1.0
        val cinemaNits = LuxDimmingPolicy.oledNitsFor(AmbientLuxMode.CINEMA_IMMERSION, dark)
        val workNits = LuxDimmingPolicy.oledNitsFor(AmbientLuxMode.WORK_CONTRAST, dark)
        assertTrue(cinemaNits < workNits)
        assertTrue(cinemaNits < 200f)
    }

    @Test
    fun cinemaImmersionStartsAtFortyNitsInPitchDark() {
        assertEquals(
            40f,
            LuxDimmingPolicy.oledNitsFor(AmbientLuxMode.CINEMA_IMMERSION, 0.1),
            0.001f,
        )
    }

    // ── Policy: general curve properties ────────────────────────────────────

    @Test
    fun oledNitsAreMonotonicNonDecreasingWithinEachMode() {
        for (mode in allModes) {
            var previous = -1f
            for (lux in logLuxSweep()) {
                val nits = LuxDimmingPolicy.oledNitsFor(mode, lux)
                assertTrue("mode=$mode lux=$lux", nits >= previous - 1e-4f)
                previous = nits
            }
        }
    }

    @Test
    fun electrochromicLevelIsMonotonicNonDecreasingWithinEachMode() {
        for (mode in allModes) {
            var previous = mode.minLevel - 1
            for (lux in logLuxSweep()) {
                val level = LuxDimmingPolicy.electrochromicLevelFor(mode, lux)
                assertTrue("mode=$mode lux=$lux", level >= previous)
                previous = level
            }
        }
    }

    @Test
    fun electrochromicTransmissionDecreasesWithEveryLevel() {
        var previous = Double.MAX_VALUE
        for (level in 0..5) {
            val transmission = LuxDimmingPolicy.electrochromicTransmission(level)
            assertTrue(transmission < previous)
            assertTrue(transmission > 0.0)
            previous = transmission
        }
    }

    @Test
    fun nominalNitsForManualLevelSpansModeBand() {
        assertEquals(
            40f,
            LuxDimmingPolicy.nominalNitsForLevel(AmbientLuxMode.AR_WALKING_SAFE, 0),
            0.001f,
        )
        assertEquals(
            1050f,
            LuxDimmingPolicy.nominalNitsForLevel(AmbientLuxMode.AR_WALKING_SAFE, 5),
            0.001f,
        )
        val mid = LuxDimmingPolicy.nominalNitsForLevel(AmbientLuxMode.WORK_CONTRAST, 5)
        assertEquals(750f, mid, 0.001f)
    }

    @Test
    fun entryThresholdsAreIncreasingAndExitThresholdsMatchBoundaries() {
        for (mode in allModes) {
            val thresholds = LuxDimmingPolicy.levelThresholdsLux(mode)
            assertEquals(mode.maxLevel - mode.minLevel, thresholds.size)
            var previous = 0.0
            for (threshold in thresholds) {
                assertTrue(threshold > previous)
                previous = threshold
            }
            assertEquals(
                LuxDimmingPolicy.MIN_AMBIENT_LUX,
                LuxDimmingPolicy.entryThresholdLux(mode, mode.minLevel),
                0.0,
            )
            for (level in (mode.minLevel + 1)..mode.maxLevel) {
                assertEquals(
                    thresholds[level - mode.minLevel - 1],
                    LuxDimmingPolicy.entryThresholdLux(mode, level),
                    0.0,
                )
            }
            for (level in mode.minLevel until mode.maxLevel) {
                assertEquals(
                    thresholds[level - mode.minLevel],
                    LuxDimmingPolicy.downwardExitThresholdLux(mode, level),
                    0.0,
                )
            }
        }
    }

    @Test
    fun targetForMatchesRawTargetAlias() {
        assertEquals(
            LuxDimmingPolicy.rawTarget(AmbientLuxMode.WORK_CONTRAST, 250.0),
            LuxDimmingPolicy.targetFor(AmbientLuxMode.WORK_CONTRAST, 250.0),
        )
    }

    // ── Engine: initialization and sampling ─────────────────────────────────

    @Test
    fun initialEngineStateMatchesPolicyTarget() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.WORK_CONTRAST,
            initialLux = 500.0,
        )
        val expected = LuxDimmingPolicy.rawTarget(AmbientLuxMode.WORK_CONTRAST, 500.0)
        val state = engine.state.value
        assertEquals(AmbientLuxMode.WORK_CONTRAST, state.mode)
        assertEquals(500.0, state.ambientLux, 0.0)
        assertEquals(expected.electrochromicLevel, state.electrochromicLevel)
        assertEquals(expected.oledBrightnessNits, state.oledBrightnessNits, 0.001f)
        assertEquals(expected.electrochromicLevel, state.targetElectrochromicLevel)
        assertEquals(expected.oledBrightnessNits, state.targetOledBrightnessNits, 0.001f)
        assertFalse(state.isManualOverride)
        assertFalse(state.isLevelTransitionPending)
    }

    @Test
    fun onAmbientLuxSampleUpdatesStateFlowSnapshot() {
        val engine = AmbientLuxDimmerEngine(initialLux = 10.0)
        val next = engine.onAmbientLuxSample(800.0, timestampMillis = 100L)
        assertEquals(800.0, next.ambientLux, 0.0)
        assertEquals(next, engine.state.value)
        assertEquals(next, engine.currentState)
        assertEquals(100L, next.timestampMillis)
    }

    @Test
    fun updateAmbientLuxAliasMatchesOnAmbientLuxSample() {
        val engine = AmbientLuxDimmerEngine(initialLux = 10.0)
        val viaAlias = engine.updateAmbientLux(2_000.0, timestampMillis = 250L)
        assertEquals(engine.state.value, viaAlias)
        assertEquals(2_000.0, viaAlias.ambientLux, 0.0)
    }

    @Test
    fun engineSanitizesInvalidAmbientSamples() {
        val engine = AmbientLuxDimmerEngine(initialLux = 10.0)
        val low = engine.onAmbientLuxSample(-100.0, timestampMillis = 0L)
        assertEquals(0.1, low.ambientLux, 0.0)
        val high = engine.onAmbientLuxSample(1e20, timestampMillis = 10L)
        assertEquals(100_000.0, high.ambientLux, 0.0)
        val nan = engine.onAmbientLuxSample(Double.NaN, timestampMillis = 20L)
        assertEquals(0.1, nan.ambientLux, 0.0)
        assertTrue(nan.oledBrightnessNits.isFinite())
    }

    @Test
    fun stateExposesContrastAndLogLuxDerivedProperties() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.WORK_CONTRAST,
            initialLux = 100_000.0,
        )
        val state = engine.state.value
        assertEquals(1.0, state.normalizedLogLux, 1e-9)
        assertTrue(state.estimatedContrastRatio >= 10.0)
        assertEquals(4, state.electrochromicLevel)
    }

    // ── Engine: Schmitt hysteresis and dwell ────────────────────────────────

    @Test
    fun stepUpInsideTwentyFivePercentMarginIsNotScheduled() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        val boundary = LuxDimmingPolicy.entryThresholdLux(
            AmbientLuxMode.AR_WALKING_SAFE,
            1,
        )
        val state = engine.onAmbientLuxSample(boundary * 1.20, timestampMillis = 0L)
        assertEquals(0, state.electrochromicLevel)
        assertNull(state.pendingElectrochromicLevel)
        assertTrue(state.targetElectrochromicLevel == 1)
    }

    @Test
    fun stepUpAtMarginBoundaryNeedsQualifiedSample() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        val boundary = LuxDimmingPolicy.entryThresholdLux(
            AmbientLuxMode.AR_WALKING_SAFE,
            1,
        )
        val below = engine.onAmbientLuxSample(boundary * 1.24, timestampMillis = 0L)
        assertNull(below.pendingElectrochromicLevel)
        val above = engine.onAmbientLuxSample(boundary * 1.26, timestampMillis = 100L)
        assertEquals(1, above.pendingElectrochromicLevel)
        assertEquals(0, above.electrochromicLevel)
        assertEquals(0L, above.pendingDwellMs)
    }

    @Test
    fun qualifiedStepUpWaitsForTwelveHundredMillisecondDwell() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        val lux = 50.0 // AR level 1, well above +25% threshold

        val start = engine.onAmbientLuxSample(lux, timestampMillis = 1_000L)
        assertEquals(0, start.electrochromicLevel)
        assertEquals(1, start.pendingElectrochromicLevel)
        assertEquals(0L, start.pendingDwellMs)

        val mid = engine.onAmbientLuxSample(lux, timestampMillis = 1_600L)
        assertEquals(0, mid.electrochromicLevel)
        assertEquals(1, mid.pendingElectrochromicLevel)
        assertEquals(600L, mid.pendingDwellMs)

        val almost = engine.onAmbientLuxSample(lux, timestampMillis = 2_199L)
        assertEquals(0, almost.electrochromicLevel)
        assertEquals(1_199L, almost.pendingDwellMs)

        val done = engine.onAmbientLuxSample(lux, timestampMillis = 2_200L)
        assertEquals(1, done.electrochromicLevel)
        assertNull(done.pendingElectrochromicLevel)
        assertEquals(0L, done.pendingDwellMs)
    }

    @Test
    fun passingCloudResetsDwellBeforeCommit() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.onAmbientLuxSample(50_000.0, timestampMillis = 0L)
        val cloud = engine.onAmbientLuxSample(0.1, timestampMillis = 700L)
        assertEquals(0, cloud.electrochromicLevel)
        assertNull(cloud.pendingElectrochromicLevel)
        assertEquals(0L, cloud.pendingDwellMs)

        val back = engine.onAmbientLuxSample(50_000.0, timestampMillis = 900L)
        assertEquals(0, back.electrochromicLevel)
        assertEquals(2, back.pendingElectrochromicLevel)
        assertEquals(0L, back.pendingDwellMs)

        val tooEarly = engine.onAmbientLuxSample(50_000.0, timestampMillis = 2_000L)
        assertEquals(0, tooEarly.electrochromicLevel)
        assertEquals(1_100L, tooEarly.pendingDwellMs)

        val committed = engine.onAmbientLuxSample(50_000.0, timestampMillis = 2_100L)
        assertEquals(2, committed.electrochromicLevel)
        assertNull(committed.pendingElectrochromicLevel)
    }

    @Test
    fun flickeringCeilingLightNeverStepsLevel() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        var timestamp = 0L
        repeat(30) { index ->
            val lux = if (index % 2 == 0) 50_000.0 else 0.1
            val state = engine.onAmbientLuxSample(lux, timestampMillis = timestamp)
            assertEquals(0, state.electrochromicLevel)
            timestamp += 500L
        }
    }

    @Test
    fun changingCandidateRestartsDwellTimer() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        // 50 lux -> AR candidate 1, start at t=0.
        engine.onAmbientLuxSample(50.0, timestampMillis = 0L)
        // 1 000 lux -> candidate 2, restart at t=700.
        val second = engine.onAmbientLuxSample(1_000.0, timestampMillis = 700L)
        assertEquals(2, second.pendingElectrochromicLevel)
        assertEquals(0L, second.pendingDwellMs)
        val notYet = engine.onAmbientLuxSample(1_000.0, timestampMillis = 1_800L)
        assertEquals(0, notYet.electrochromicLevel)
        assertEquals(1_100L, notYet.pendingDwellMs)
        val committed = engine.onAmbientLuxSample(1_000.0, timestampMillis = 1_900L)
        assertEquals(2, committed.electrochromicLevel)
    }

    @Test
    fun stepDownInsideTwentyFivePercentMarginIsBlocked() {
        val engine = AmbientLuxDimmerEngine(initialLux = 1_000.0)
        assertEquals(2, engine.state.value.electrochromicLevel)
        // Downward boundary for level 1 is ~398 lux; 0.80x is still inside margin.
        val boundary = LuxDimmingPolicy.downwardExitThresholdLux(
            AmbientLuxMode.AR_WALKING_SAFE,
            1,
        )
        val state = engine.onAmbientLuxSample(boundary * 0.80, timestampMillis = 0L)
        assertEquals(1, state.targetElectrochromicLevel)
        assertEquals(2, state.electrochromicLevel)
        assertNull(state.pendingElectrochromicLevel)
    }

    @Test
    fun stepDownBelowMarginAfterDwellCommits() {
        val engine = AmbientLuxDimmerEngine(initialLux = 1_000.0)
        val boundary = LuxDimmingPolicy.downwardExitThresholdLux(
            AmbientLuxMode.AR_WALKING_SAFE,
            1,
        )
        val lowered = boundary * 0.70
        val pending = engine.onAmbientLuxSample(lowered, timestampMillis = 5_000L)
        assertEquals(2, pending.electrochromicLevel)
        assertEquals(1, pending.pendingElectrochromicLevel)
        val committed = engine.onAmbientLuxSample(lowered, timestampMillis = 6_200L)
        assertEquals(1, committed.electrochromicLevel)
        assertNull(committed.pendingElectrochromicLevel)
    }

    @Test
    fun arEngineNeverStepsAboveLevelTwoEvenAfterLongSunExposure() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.AR_WALKING_SAFE,
            initialLux = 100_000.0,
        )
        assertEquals(2, engine.state.value.electrochromicLevel)
        val state = engine.onAmbientLuxSample(100_000.0, timestampMillis = 60_000L)
        assertEquals(2, state.electrochromicLevel)
        assertEquals(1050f, state.oledBrightnessNits, 0.01f)
    }

    @Test
    fun arbitrationWithZeroDwellCommitsOnFirstQualifiedSample() {
        val engine = AmbientLuxDimmerEngine(
            initialLux = 0.1,
            config = LuxDimmerConfig(levelDwellMs = 0L),
        )
        val state = engine.onAmbientLuxSample(50.0, timestampMillis = 77L)
        assertEquals(1, state.electrochromicLevel)
        assertNull(state.pendingElectrochromicLevel)
    }

    // ── Engine: eye-adaptation brightness ramp ──────────────────────────────

    @Test
    fun brighteningStepIsSmoothNotInstant() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.onAmbientLuxSample(100_000.0, timestampMillis = 0L)
        val state = engine.onAmbientLuxSample(100_000.0, timestampMillis = 100L)
        assertTrue(state.oledBrightnessNits > 40f)
        assertTrue(state.oledBrightnessNits < 1050f)
        assertEquals(1050f, state.targetOledBrightnessNits, 0.001f)
    }

    @Test
    fun brighteningFollowsFastExponentialTimeConstant() {
        val engine = AmbientLuxDimmerEngine(
            initialLux = 0.1,
            config = LuxDimmerConfig(brightenTimeConstantMs = 250.0),
        )
        engine.onAmbientLuxSample(100_000.0, timestampMillis = 0L)
        val state = engine.onAmbientLuxSample(100_000.0, timestampMillis = 250L)
        val alpha = 1.0 - exp(-250.0 / 250.0)
        val expected = 40f + (1050f - 40f) * alpha.toFloat()
        assertEquals(expected, state.oledBrightnessNits, 0.05f)
    }

    @Test
    fun dimmingStepIsSmoothNotInstant() {
        val engine = AmbientLuxDimmerEngine(initialLux = 100_000.0)
        engine.onAmbientLuxSample(0.1, timestampMillis = 0L)
        val state = engine.onAmbientLuxSample(0.1, timestampMillis = 100L)
        assertTrue(state.oledBrightnessNits < 1050f)
        assertTrue(state.oledBrightnessNits > 40f)
        assertEquals(40f, state.targetOledBrightnessNits, 0.001f)
    }

    @Test
    fun dimmingFollowsSlowExponentialTimeConstant() {
        val engine = AmbientLuxDimmerEngine(
            initialLux = 100_000.0,
            config = LuxDimmerConfig(dimTimeConstantMs = 1_500.0),
        )
        engine.onAmbientLuxSample(0.1, timestampMillis = 0L)
        val state = engine.onAmbientLuxSample(0.1, timestampMillis = 300L)
        val alpha = 1.0 - exp(-300.0 / 1_500.0)
        val expected = 1050f + (40f - 1050f) * alpha.toFloat()
        assertEquals(expected, state.oledBrightnessNits, 0.05f)
    }

    @Test
    fun brighteningIsFasterThanDimmingOverSameInterval() {
        val brightenEngine = AmbientLuxDimmerEngine(initialLux = 0.1)
        brightenEngine.onAmbientLuxSample(100_000.0, timestampMillis = 0L)
        val brightened = brightenEngine.onAmbientLuxSample(
            100_000.0,
            timestampMillis = 100L,
        ).oledBrightnessNits

        val dimEngine = AmbientLuxDimmerEngine(initialLux = 100_000.0)
        dimEngine.onAmbientLuxSample(0.1, timestampMillis = 0L)
        val dimmed = dimEngine.onAmbientLuxSample(0.1, timestampMillis = 100L).oledBrightnessNits

        val brightenDelta = abs(brightened - 40f)
        val dimDelta = abs(dimmed - 1050f)
        assertTrue("brightenDelta=$brightenDelta dimDelta=$dimDelta", brightenDelta > dimDelta)
    }

    @Test
    fun oledRampConvergesToTargetAfterLargeInterval() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.onAmbientLuxSample(100_000.0, timestampMillis = 0L)
        val state = engine.onAmbientLuxSample(100_000.0, timestampMillis = 30_000L)
        assertEquals(1050f, state.oledBrightnessNits, 0.001f)
    }

    @Test
    fun tickAdvancesBrightnessRampWithoutNewSample() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.onAmbientLuxSample(100_000.0, timestampMillis = 0L)
        val afterSample = engine.state.value.oledBrightnessNits
        val afterTick = engine.tick(timestampMillis = 400L)
        assertTrue(afterTick.oledBrightnessNits > afterSample)
        assertEquals(100_000.0, afterTick.ambientLux, 0.0)
    }

    @Test
    fun tickCompletesPendingDwell() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.onAmbientLuxSample(50.0, timestampMillis = 0L)
        val pendingState = engine.state.value
        assertEquals(1, pendingState.pendingElectrochromicLevel)
        val done = engine.tick(timestampMillis = 1_200L)
        assertEquals(1, done.electrochromicLevel)
        assertNull(done.pendingElectrochromicLevel)
    }

    @Test
    fun backwardsTimestampDoesNotRewindOrCorruptState() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.onAmbientLuxSample(50.0, timestampMillis = 1_000L)
        val rewind = engine.onAmbientLuxSample(50.0, timestampMillis = 500L)
        assertEquals(1_000L, rewind.timestampMillis)
        assertEquals(0L, rewind.pendingDwellMs)
        assertEquals(0, rewind.electrochromicLevel)
    }

    // ── Engine: manual override and expiry ──────────────────────────────────

    @Test
    fun manualOverrideSetsLevelImmediatelyAndFlagsState() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        val state = engine.manualOverride(
            electrochromicLevel = 4,
            oledBrightnessNits = 600f,
            timestampMillis = 0L,
        )
        assertTrue(state.isManualOverride)
        assertEquals(4, state.electrochromicLevel)
        assertEquals(4, state.targetElectrochromicLevel)
        assertEquals(600f, state.targetOledBrightnessNits, 0.001f)
        assertNull(state.pendingElectrochromicLevel)
    }

    @Test
    fun manualOverrideHoldsLevelDespiteSunSamplesAndDwell() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.manualOverride(4, 600f, timestampMillis = 0L)
        var state = engine.onAmbientLuxSample(100_000.0, timestampMillis = 500L)
        state = engine.onAmbientLuxSample(100_000.0, timestampMillis = 3_000L)
        state = engine.onAmbientLuxSample(0.1, timestampMillis = 6_000L)
        assertTrue(state.isManualOverride)
        assertEquals(4, state.electrochromicLevel)
        assertEquals(4, state.targetElectrochromicLevel)
        assertNull(state.pendingElectrochromicLevel)
    }

    @Test
    fun manualOverrideRampsNitsTowardExplicitTarget() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.manualOverride(3, 800f, timestampMillis = 0L)
        val after = engine.tick(timestampMillis = 2_000L)
        assertTrue(after.oledBrightnessNits > 700f)
        assertEquals(800f, after.oledBrightnessNits, 5f)
    }

    @Test
    fun manualOverrideClampsOutOfRangeLevelAndNits() {
        val engine = AmbientLuxDimmerEngine(initialLux = 10.0)
        val high = engine.manualOverride(99, 9_999f, timestampMillis = 0L)
        assertEquals(5, high.electrochromicLevel)
        assertEquals(1050f, high.targetOledBrightnessNits, 0.001f)
        val low = engine.manualOverride(-7, 0f, timestampMillis = 10L)
        assertEquals(0, low.electrochromicLevel)
        assertEquals(40f, low.targetOledBrightnessNits, 0.001f)
    }

    @Test
    fun manualOverrideWithoutNitsUsesNominalModeBrightness() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.WORK_CONTRAST,
            initialLux = 10.0,
        )
        val state = engine.manualOverride(0, timestampMillis = 0L)
        val expected = LuxDimmingPolicy.nominalNitsForLevel(AmbientLuxMode.WORK_CONTRAST, 0)
        assertEquals(180f, expected, 0.001f)
        assertEquals(expected, state.targetOledBrightnessNits, 0.001f)
    }

    @Test
    fun requestManualOverrideAliasBehavesLikeManualOverride() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        val state = engine.requestManualOverride(5, null, timestampMillis = 0L)
        assertTrue(state.isManualOverride)
        assertEquals(5, state.electrochromicLevel)
    }

    @Test
    fun resumeAutoReleasesOverrideAndClampsToCurrentPolicy() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.manualOverride(5, 900f, timestampMillis = 0L)
        engine.onAmbientLuxSample(1_000.0, timestampMillis = 100L)
        val auto = engine.resumeAuto(timestampMillis = 1_000L)
        assertFalse(auto.isManualOverride)
        val expected = LuxDimmingPolicy.rawTarget(AmbientLuxMode.AR_WALKING_SAFE, 1_000.0)
        assertEquals(expected.electrochromicLevel, auto.electrochromicLevel)
        assertEquals(expected.oledBrightnessNits, auto.targetOledBrightnessNits, 0.001f)
        assertNull(auto.pendingElectrochromicLevel)
    }

    @Test
    fun resumeAutoWhenAlreadyAutoIsSafeNoOpOnLevel() {
        val engine = AmbientLuxDimmerEngine(initialLux = 500.0)
        val before = engine.state.value
        val after = engine.resumeAuto(timestampMillis = 100L)
        assertFalse(after.isManualOverride)
        assertEquals(before.electrochromicLevel, after.electrochromicLevel)
        assertEquals(before.ambientLux, after.ambientLux, 0.0)
    }

    @Test
    fun afterResumeAutoHysteresisAndDwellApplyAgain() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.manualOverride(1, 100f, timestampMillis = 0L)
        engine.resumeAuto(timestampMillis = 100L)
        val boundary = LuxDimmingPolicy.entryThresholdLux(
            AmbientLuxMode.AR_WALKING_SAFE,
            2,
        )
        val insideMargin = engine.onAmbientLuxSample(
            boundary * 1.10,
            timestampMillis = 200L,
        )
        assertEquals(2, insideMargin.targetElectrochromicLevel)
        assertEquals(0, insideMargin.electrochromicLevel)
        assertNull(insideMargin.pendingElectrochromicLevel)
        val qualified = engine.onAmbientLuxSample(
            boundary * 1.30,
            timestampMillis = 300L,
        )
        assertEquals(2, qualified.pendingElectrochromicLevel)
        assertEquals(0, qualified.electrochromicLevel)
        val committed = engine.onAmbientLuxSample(
            boundary * 1.30,
            timestampMillis = 1_500L,
        )
        assertEquals(2, committed.electrochromicLevel)
    }

    @Test
    fun modeChangeClearsManualOverrideAndClampsLensImmediately() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.CINEMA_IMMERSION,
            initialLux = 1_000.0,
        )
        engine.manualOverride(5, 900f, timestampMillis = 0L)
        val changed = engine.setMode(AmbientLuxMode.AR_WALKING_SAFE, timestampMillis = 100L)
        assertFalse(changed.isManualOverride)
        assertEquals(AmbientLuxMode.AR_WALKING_SAFE, changed.mode)
        val expected = LuxDimmingPolicy.rawTarget(AmbientLuxMode.AR_WALKING_SAFE, 1_000.0)
        assertEquals(expected.electrochromicLevel, changed.electrochromicLevel)
        assertTrue(changed.electrochromicLevel <= 2)
        assertEquals(expected.oledBrightnessNits, changed.targetOledBrightnessNits, 0.001f)
    }

    @Test
    fun setModeToSameModeKeepsManualOverride() {
        val engine = AmbientLuxDimmerEngine(initialLux = 10.0)
        engine.manualOverride(3, 400f, timestampMillis = 0L)
        val same = engine.setMode(AmbientLuxMode.AR_WALKING_SAFE, timestampMillis = 100L)
        assertTrue(same.isManualOverride)
        assertEquals(3, same.electrochromicLevel)
        assertEquals(400f, same.targetOledBrightnessNits, 0.001f)
    }

    @Test
    fun modeChangeResetsPendingDwell() {
        val engine = AmbientLuxDimmerEngine(initialLux = 0.1)
        engine.onAmbientLuxSample(50.0, timestampMillis = 0L)
        assertNotNull(engine.state.value.pendingElectrochromicLevel)
        val changed = engine.setMode(AmbientLuxMode.CINEMA_IMMERSION, timestampMillis = 500L)
        assertNull(changed.pendingElectrochromicLevel)
        assertEquals(0L, changed.pendingDwellMs)
        val expected = LuxDimmingPolicy.rawTarget(AmbientLuxMode.CINEMA_IMMERSION, 50.0)
        assertEquals(expected.electrochromicLevel, changed.electrochromicLevel)
    }

    @Test
    fun modeChangeRampsNitsTowardNewModeTarget() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.AR_WALKING_SAFE,
            initialLux = 100_000.0,
        )
        assertEquals(1050f, engine.state.value.oledBrightnessNits, 0.001f)
        val changed = engine.setMode(AmbientLuxMode.CINEMA_IMMERSION, timestampMillis = 500L)
        assertEquals(AmbientLuxMode.CINEMA_IMMERSION, changed.mode)
        assertEquals(550f, changed.targetOledBrightnessNits, 0.001f)
        // First call has no elapsed baseline, so smooth ramp holds the prior nits.
        assertTrue(changed.oledBrightnessNits > changed.targetOledBrightnessNits)
        val later = engine.tick(timestampMillis = 1_000L)
        assertTrue(later.oledBrightnessNits < changed.oledBrightnessNits)
    }

    @Test
    fun modeChangeImmediatelyReflectsCinemaBlackoutInLitRoom() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.AR_WALKING_SAFE,
            initialLux = 20.0,
        )
        assertEquals(1, engine.state.value.electrochromicLevel)
        val cinema = engine.setMode(AmbientLuxMode.CINEMA_IMMERSION, timestampMillis = 50L)
        assertEquals(5, cinema.electrochromicLevel)
        assertEquals(AmbientLuxMode.CINEMA_IMMERSION, cinema.mode)
    }

    @Test
    fun workEngineStateHoldsTenToOneContrastAfterSettlingInSun() {
        val engine = AmbientLuxDimmerEngine(
            initialMode = AmbientLuxMode.WORK_CONTRAST,
            initialLux = 100_000.0,
        )
        val settled = engine.tick(timestampMillis = 10_000L)
        assertEquals(4, settled.electrochromicLevel)
        assertEquals(750f, settled.oledBrightnessNits, 0.001f)
        assertTrue(settled.estimatedContrastRatio >= 10.0)
    }

    // ── Configuration validation ────────────────────────────────────────────

    @Test
    fun configRejectsInvalidHysteresisFraction() {
        assertThrowsIllegalArgument { LuxDimmerConfig(hysteresisFraction = -0.01) }
        assertThrowsIllegalArgument { LuxDimmerConfig(hysteresisFraction = 1.0) }
        assertThrowsIllegalArgument { LuxDimmerConfig(hysteresisFraction = Double.NaN) }
    }

    @Test
    fun configRejectsNegativeDwellAndNonPositiveTimeConstants() {
        assertThrowsIllegalArgument { LuxDimmerConfig(levelDwellMs = -1L) }
        assertThrowsIllegalArgument { LuxDimmerConfig(brightenTimeConstantMs = 0.0) }
        assertThrowsIllegalArgument { LuxDimmerConfig(dimTimeConstantMs = -5.0) }
    }

    @Test
    fun configAcceptsBoundaryZeroHysteresisAndZeroDwell() {
        val config = LuxDimmerConfig(
            hysteresisFraction = 0.0,
            levelDwellMs = 0L,
            brightenTimeConstantMs = 100.0,
            dimTimeConstantMs = 2_000.0,
        )
        assertEquals(0.0, config.hysteresisFraction, 0.0)
        assertEquals(0L, config.levelDwellMs)
    }

    @Test
    fun customConfigChangesDwellTiming() {
        val engine = AmbientLuxDimmerEngine(
            initialLux = 0.1,
            config = LuxDimmerConfig(levelDwellMs = 500L),
        )
        engine.onAmbientLuxSample(50.0, timestampMillis = 0L)
        val notYet = engine.onAmbientLuxSample(50.0, timestampMillis = 499L)
        assertEquals(0, notYet.electrochromicLevel)
        val committed = engine.onAmbientLuxSample(50.0, timestampMillis = 500L)
        assertEquals(1, committed.electrochromicLevel)
    }
}
