package com.bloodaura.core.ergonomics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
class NeckPostureMonitorTest {

    // ── Posture modes ───────────────────────────────────────────────────────

    @Test
    fun postureModesExposeExpectedNeutralPitches() {
        assertEquals(0f, PostureMode.SEATED_UPRIGHT.neutralPitchDeg, 0f)
        assertEquals(-35f, PostureMode.RECLINED_LOUNGE.neutralPitchDeg, 0f)
        assertEquals(-90f, PostureMode.LIE_FLAT_CEILING.neutralPitchDeg, 0f)
        assertEquals(0f, PostureMode.STANDING.neutralPitchDeg, 0f)
        assertEquals(4, PostureMode.entries.size)
    }

    // ── Strain estimator ────────────────────────────────────────────────────

    @Test
    fun neutralPoseWithinThresholdsProducesNoStrain() {
        val estimator = NeckStrainEstimator()
        val reading = estimator.update(15f, -12f, 1_000L)
        assertNull(reading.kind)
        assertEquals(0f, reading.strainDeg, 0f)
        assertFalse(reading.isStrained)
        assertNull(reading.alert)
        assertEquals(0L, reading.sustainedMs)
    }

    @Test
    fun exactThresholdsAreNotStraining() {
        val estimator = NeckStrainEstimator()
        assertNull(estimator.update(20f, 20f, 0L).kind)
        assertNull(estimator.update(-25f, -20f, 16L).kind)
    }

    @Test
    fun flexionBeyond20DegreesReportsExcess() {
        val estimator = NeckStrainEstimator()
        val reading = estimator.update(45f, 0f, 100L)
        assertEquals(StrainKind.FLEXION, reading.kind)
        assertEquals(25f, reading.flexionExcessDeg, 0.001f)
        assertEquals(25f, reading.strainDeg, 0.001f)
        assertEquals(0f, reading.extensionExcessDeg, 0f)
        assertEquals(45f, reading.relativePitchDeg, 0f)
    }

    @Test
    fun extensionBeyond25DegreesReportsExcess() {
        val estimator = NeckStrainEstimator()
        val reading = estimator.update(-50f, 0f, 100L)
        assertEquals(StrainKind.EXTENSION, reading.kind)
        assertEquals(25f, reading.extensionExcessDeg, 0.001f)
        assertEquals(-50f, reading.relativePitchDeg, 0f)
    }

    @Test
    fun lateralTiltBeyond20DegreesReportsExcess() {
        val estimator = NeckStrainEstimator()
        val left = estimator.update(0f, -35f, 100L)
        assertEquals(StrainKind.LATERAL_TILT, left.kind)
        assertEquals(15f, left.lateralExcessDeg, 0.001f)

        val right = estimator.update(0f, 40f, 200L)
        assertEquals(StrainKind.LATERAL_TILT, right.kind)
        assertEquals(20f, right.lateralExcessDeg, 0.001f)
    }

    @Test
    fun prolongedFlexionAlertsOnlyAfterGracePeriod() {
        val config = NeckPostureConfig(strainGraceMs = 5_000L)
        val estimator = NeckStrainEstimator(config)
        estimator.update(35f, 0f, 0L)
        val atFourSeconds = estimator.update(35f, 0f, 4_999L)
        assertNull(atFourSeconds.alert)
        assertEquals(4_999L, atFourSeconds.sustainedMs)

        val atFiveSeconds = estimator.update(35f, 0f, 5_000L)
        assertNotNull(atFiveSeconds.alert)
        assertEquals(StrainKind.FLEXION, atFiveSeconds.alert?.kind)
        assertEquals(5_000L, atFiveSeconds.alert?.heldMs)
        assertEquals(15f, atFiveSeconds.alert?.excessDeg ?: 0f, 0.001f)
    }

    @Test
    fun prolongedExtensionAlertsForExtension() {
        val config = NeckPostureConfig(strainGraceMs = 2_000L)
        val estimator = NeckStrainEstimator(config)
        estimator.update(-40f, 0f, 0L)
        val reading = estimator.update(-40f, 0f, 2_000L)
        assertEquals(StrainKind.EXTENSION, reading.alert?.kind)
        assertTrue(reading.sustainedMs >= 2_000L)
    }

    @Test
    fun returningToNeutralClearsAlertAndResetsEpisode() {
        val config = NeckPostureConfig(strainGraceMs = 2_000L)
        val estimator = NeckStrainEstimator(config)
        estimator.update(35f, 0f, 0L)
        assertNotNull(estimator.update(35f, 0f, 2_000L).alert)

        val neutral = estimator.update(5f, 0f, 2_016L)
        assertNull(neutral.alert)
        assertNull(neutral.kind)
        assertEquals(0L, neutral.sustainedMs)

        val renewed = estimator.update(35f, 0f, 2_032L)
        assertNull(renewed.alert)
        assertEquals(16L, renewed.sustainedMs)
    }

    @Test
    fun switchingStrainAxisRestartsEpisodeTimer() {
        val config = NeckPostureConfig(strainGraceMs = 2_000L)
        val estimator = NeckStrainEstimator(config)
        estimator.update(35f, 0f, 0L)
        val stillFlexed = estimator.update(35f, 0f, 1_500L)
        assertEquals(1_500L, stillFlexed.sustainedMs)

        val switched = estimator.update(0f, 45f, 2_000L)
        assertNull(switched.alert)
        assertEquals(StrainKind.LATERAL_TILT, switched.kind)
        assertEquals(500L, switched.sustainedMs)
    }

    @Test
    fun cumulativeLoadAndFatigueAccumulateAndRecover() {
        val estimator = NeckStrainEstimator()
        estimator.update(40f, 0f, 0L) // 20° excess
        val strained = estimator.update(40f, 0f, 10_000L) // 20° × 10s = 200 deg·s
        assertEquals(200f, strained.cumulativeDegreeSeconds, 0.001f)
        assertTrue(strained.fatigue > 0f)

        val seedFatigue = strained.fatigue
        val recovered = estimator.update(0f, 0f, 20_000L)
        assertTrue(recovered.fatigue < seedFatigue)
        assertEquals(200f, recovered.cumulativeDegreeSeconds, 0.001f)
    }

    @Test
    fun fatigueIsClampedToOne() {
        val estimator = NeckStrainEstimator()
        estimator.update(60f, 0f, 0L)
        val reading = estimator.update(60f, 0f, 600_000L)
        assertEquals(1f, reading.fatigue, 0f)
    }

    @Test
    fun nonFinitePoseFallsBackToNeutral() {
        val estimator = NeckStrainEstimator()
        val reading = estimator.update(Float.NaN, Float.POSITIVE_INFINITY, 100L)
        assertEquals(0f, reading.relativePitchDeg, 0f)
        assertEquals(0f, reading.relativeRollDeg, 0f)
        assertNull(reading.kind)
    }

    @Test
    fun backwardsTimestampsDoNotAddStrainTime() {
        val estimator = NeckStrainEstimator()
        estimator.update(35f, 0f, 5_000L)
        val reading = estimator.update(35f, 0f, 4_000L)
        assertEquals(0L, reading.sustainedMs)
        assertEquals(0f, reading.cumulativeDegreeSeconds, 0f)
    }

    @Test
    fun clearSustainedKeepsSessionLoad() {
        val estimator = NeckStrainEstimator(NeckPostureConfig(strainGraceMs = 1_000L))
        estimator.update(35f, 0f, 0L)
        estimator.update(35f, 0f, 1_000L)
        estimator.clearSustained()
        val reading = estimator.update(35f, 0f, 1_016L)
        assertNull(reading.alert)
        assertEquals(16L, reading.sustainedMs)
        assertTrue(reading.cumulativeDegreeSeconds > 0f)
    }

    @Test
    fun estimatorResetClearsEverything() {
        val estimator = NeckStrainEstimator(NeckPostureConfig(strainGraceMs = 1_000L))
        estimator.update(35f, 0f, 0L)
        estimator.update(35f, 0f, 2_000L)
        estimator.reset()
        val reading = estimator.update(0f, 0f, 3_000L)
        assertEquals(0f, reading.cumulativeDegreeSeconds, 0f)
        assertEquals(0f, reading.fatigue, 0f)
        assertEquals(0L, reading.sustainedMs)
    }

    @Test
    fun neutralReferenceMakesLieFlatPoseStrainFree() {
        val estimator = NeckStrainEstimator()
        // In lie-flat ceiling mode the neutral spine pose is about -90°.
        val reading = estimator.update(-88f, 5f, 1_000L, neutralPitchDeg = -90f)
        assertNull(reading.kind)
        assertEquals(2f, reading.relativePitchDeg, 0.001f)
        assertEquals(0f, reading.strainDeg, 0f)
    }

    // ── Ceiling cinema detector ─────────────────────────────────────────────

    @Test
    fun detectorStartsUpright() {
        val detector = CeilingCinemaDetector()
        assertEquals(PostureZone.UPRIGHT, detector.currentZone)
        val result = detector.evaluate(0f, 0f, 0L)
        assertEquals(PostureZone.UPRIGHT, result.zone)
        assertEquals(PostureZone.UPRIGHT, result.candidateZone)
        assertFalse(result.changed)
    }

    @Test
    fun lieFlatIsDetectedAfterHoldTime() {
        val detector = CeilingCinemaDetector(NeckPostureConfig(lieFlatHoldMs = 1_500L))
        detector.evaluate(-85f, 5f, 0L)
        val early = detector.evaluate(-85f, 5f, 1_400L)
        assertFalse(early.changed)
        assertEquals(PostureZone.UPRIGHT, early.zone)
        assertEquals(PostureZone.LIE_FLAT, early.candidateZone)

        val switched = detector.evaluate(-85f, 5f, 1_500L)
        assertTrue(switched.changed)
        assertEquals(PostureZone.LIE_FLAT, switched.zone)
        assertEquals(PostureZone.LIE_FLAT, detector.currentZone)
    }

    @Test
    fun briefGlanceAtCeilingDoesNotTriggerLieFlat() {
        val detector = CeilingCinemaDetector(NeckPostureConfig(lieFlatHoldMs = 1_500L))
        detector.evaluate(-85f, 0f, 0L)
        detector.evaluate(-85f, 0f, 500L)
        val returning = detector.evaluate(0f, 0f, 800L)
        assertEquals(PostureZone.UPRIGHT, returning.candidateZone)
        assertFalse(returning.changed)
        assertEquals(PostureZone.UPRIGHT, detector.currentZone)
    }

    @Test
    fun reclinedLoungeIsDetectedWithItsOwnHoldTime() {
        val config = NeckPostureConfig(reclinedHoldMs = 2_000L)
        val detector = CeilingCinemaDetector(config)
        detector.evaluate(-40f, 0f, 0L)
        assertFalse(detector.evaluate(-40f, 0f, 1_999L).changed)
        val switched = detector.evaluate(-40f, 0f, 2_000L)
        assertTrue(switched.changed)
        assertEquals(PostureZone.RECLINED, switched.zone)
    }

    @Test
    fun pitchBetweenReclinedAndLieFlatEntersReclined() {
        val config = NeckPostureConfig(reclinedHoldMs = 1_000L, lieFlatHoldMs = 1_000L)
        val detector = CeilingCinemaDetector(config)
        detector.evaluate(-65f, 0f, 0L)
        val result = detector.evaluate(-65f, 0f, 1_000L)
        assertTrue(result.changed)
        assertEquals(PostureZone.RECLINED, result.zone)
    }

    @Test
    fun largeLateralRollDisqualifiesCeilingDetection() {
        val config = NeckPostureConfig(lieFlatHoldMs = 1_000L, reclinedHoldMs = 1_000L)
        val detector = CeilingCinemaDetector(config)
        detector.evaluate(-85f, 45f, 0L)
        val result = detector.evaluate(-85f, 45f, 1_000L)
        // Pitch is face-up but rolling onto one's side should not arm ceiling cinema.
        assertEquals(PostureZone.RECLINED, result.zone)
    }

    @Test
    fun lieFlatUsesHysteresisToAvoidFlicker() {
        val config = NeckPostureConfig(
            lieFlatHoldMs = 1_000L,
            reclinedHoldMs = 1_000L,
            uprightHoldMs = 500L,
        )
        val detector = CeilingCinemaDetector(config)
        detector.evaluate(-85f, 0f, 0L)
        assertEquals(PostureZone.LIE_FLAT, detector.evaluate(-85f, 0f, 1_000L).zone)

        // -60° is above the -72° entry threshold but still inside the -55° exit band.
        val stillFlat = detector.evaluate(-60f, 0f, 1_100L)
        assertEquals(PostureZone.LIE_FLAT, stillFlat.zone)
        assertFalse(stillFlat.changed)

        // Rising above -55° to -40° starts the recline transition.
        detector.evaluate(-40f, 0f, 1_200L)
        val toReclined = detector.evaluate(-40f, 0f, 2_200L)
        assertTrue(toReclined.changed)
        assertEquals(PostureZone.RECLINED, toReclined.zone)

        // -20° is above the -18° recline exit threshold? No: -20 <= -18 stays reclined.
        detector.evaluate(-10f, 0f, 2_300L)
        val toUpright = detector.evaluate(-10f, 0f, 2_800L)
        assertTrue(toUpright.changed)
        assertEquals(PostureZone.UPRIGHT, toUpright.zone)
    }

    @Test
    fun detectorHandlesNonFiniteInput() {
        val detector = CeilingCinemaDetector()
        val result = detector.evaluate(Float.NaN, Float.NaN, 100L)
        assertEquals(PostureZone.UPRIGHT, result.zone)
        assertFalse(result.changed)
    }

    @Test
    fun detectorResetReturnsToUpright() {
        val detector = CeilingCinemaDetector(NeckPostureConfig(lieFlatHoldMs = 500L))
        detector.evaluate(-90f, 0f, 0L)
        assertEquals(PostureZone.LIE_FLAT, detector.evaluate(-90f, 0f, 500L).zone)
        detector.reset()
        assertEquals(PostureZone.UPRIGHT, detector.currentZone)
    }

    // ── Screen re-orientation calculator ────────────────────────────────────

    @Test
    fun firstScreenUpdateSnapsToTarget() {
        val calc = ScreenReorientationCalculator()
        val result = calc.update(-90f, 0f, 1_000L)
        assertEquals(-90f, result.pitchDeg, 0f)
        assertEquals(-90f, result.targetPitchDeg, 0f)
        assertTrue(result.settled)
        assertEquals(0f, result.angularVelocityDegPerSec, 0f)
    }

    @Test
    fun screenReorientationMovesSmoothlyAndConvergesOverhead() {
        val config = NeckPostureConfig(
            reorientTimeConstantMs = 200f,
            maxAngularVelocityDegPerSec = 400f,
        )
        val calc = ScreenReorientationCalculator(config)
        calc.reset(PostureMode.SEATED_UPRIGHT)
        calc.update(0f, 0f, 0L)

        var previous = 0f
        var time = 0L
        var result = calc.update(-90f, 0f, 0L)
        repeat(180) {
            time += 16L
            result = calc.update(-90f, 0f, time)
            assertTrue(result.pitchDeg <= previous + 0.0001f)
            assertTrue(result.pitchDeg >= -90.001f)
            assertTrue(abs(result.angularVelocityDegPerSec) <= config.maxAngularVelocityDegPerSec + 0.01f)
            previous = result.pitchDeg
        }
        assertEquals(-90f, result.pitchDeg, 0.25f)
        assertTrue(result.settled)
        assertEquals(0f, result.angularVelocityDegPerSec, 0f)
    }

    @Test
    fun screenTransitionPassesThroughIntermediateOrientation() {
        val config = NeckPostureConfig(
            reorientTimeConstantMs = 220f,
            maxAngularVelocityDegPerSec = 240f,
        )
        val calc = ScreenReorientationCalculator(config)
        calc.reset()
        calc.update(0f, 0f, 0L)
        val step = calc.update(-90f, 0f, 16L)
        assertTrue(step.pitchDeg < 0f)
        assertTrue(step.pitchDeg > -90f)
        assertFalse(step.settled)
        assertTrue(step.angularVelocityDegPerSec > 0f)
        assertEquals(-3.84f, step.pitchDeg, 0.05f)
    }

    @Test
    fun screenSmoothsRollTowardTarget() {
        val calc = ScreenReorientationCalculator()
        calc.reset()
        calc.update(0f, 0f, 0L)
        val mid = calc.update(0f, 20f, 16L)
        assertTrue(mid.rollDeg > 0f && mid.rollDeg < 20f)
        val settled = calc.update(0f, 20f, 5_000L)
        assertEquals(20f, settled.rollDeg, 0.25f)
        assertTrue(settled.settled)
    }

    @Test
    fun screenSnapAndResetWork() {
        val calc = ScreenReorientationCalculator()
        calc.snapTo(-90f, 10f)
        assertTrue(calc.update(-90f, 10f, 100L).settled)
        calc.reset(PostureMode.RECLINED_LOUNGE)
        val result = calc.update(-35f, 0f, 200L)
        assertEquals(-35f, result.pitchDeg, 0f)
        assertTrue(result.settled)
    }

    @Test
    fun nonFiniteScreenTargetKeepsCurrentOrientation() {
        val calc = ScreenReorientationCalculator()
        calc.update(-35f, 10f, 0L)
        val result = calc.update(Float.NaN, Float.NaN, 16L)
        assertEquals(-35f, result.pitchDeg, 0f)
        assertEquals(10f, result.rollDeg, 0f)
    }

    @Test
    fun zeroElapsedTimeDoesNotMoveScreen() {
        val calc = ScreenReorientationCalculator()
        calc.update(0f, 0f, 100L)
        val result = calc.update(-90f, 0f, 100L)
        assertEquals(0f, result.pitchDeg, 0f)
        assertFalse(result.settled)
    }

    // ── Monitor: automatic modes & ceiling cinema ───────────────────────────

    @Test
    fun monitorStartsSeatedUprightWithNoNudge() {
        val monitor = NeckPostureMonitor()
        val state = monitor.state.value
        assertEquals(PostureMode.SEATED_UPRIGHT, state.mode)
        assertEquals(PostureZone.UPRIGHT, state.detectedZone)
        assertFalse(state.ceilingCinemaActive)
        assertNull(state.nudge)
        assertEquals(NeckPostureConfig().breakIntervalMs, state.nextBreakInMs)
        assertTrue(state.screen.settled)
    }

    @Test
    fun monitorAutoSwitchesToLieFlatCeilingCinemaAndOrientsScreenOverhead() {
        val config = NeckPostureConfig(lieFlatHoldMs = 1_000L, reorientTimeConstantMs = 150f)
        val monitor = NeckPostureMonitor(config)
        monitor.start(0L)

        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(-88f, 3f, time))
        assertEquals(PostureMode.SEATED_UPRIGHT, snapshot.mode)
        while (time < 1_000L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(-88f, 3f, time))
        }
        assertEquals(PostureMode.LIE_FLAT_CEILING, snapshot.mode)
        assertEquals(PostureZone.LIE_FLAT, snapshot.detectedZone)
        assertTrue(snapshot.ceilingCinemaActive)
        assertEquals(-88f, snapshot.screen.targetPitchDeg, 0.001f)
        assertEquals(3f, snapshot.screen.targetRollDeg, 0.001f)

        // Let the gimbal settle overhead.
        repeat(120) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(-88f, 3f, time))
        }
        assertTrue(snapshot.screen.settled)
        assertEquals(-88f, snapshot.screen.pitchDeg, 0.5f)
        assertEquals(3f, snapshot.screen.rollDeg, 0.5f)
        // Zero neck strain despite ~-88° world pitch because lie-flat neutral is -90°.
        assertNull(snapshot.strain.kind)
        assertNull(snapshot.strain.alert)
        assertEquals(2f, snapshot.relativePitchDeg, 0.001f)
    }

    @Test
    fun lieFlatCeilingCinemaRemainsStrainFreeForLongSessions() {
        val config = NeckPostureConfig(lieFlatHoldMs = 500L, strainGraceMs = 1_000L)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(-90f, 0f, time))
        while (time <= 120_000L) {
            time += 500L
            snapshot = monitor.process(HeadPoseSample(-90f, 0f, time))
        }
        assertEquals(PostureMode.LIE_FLAT_CEILING, snapshot.mode)
        assertTrue(snapshot.ceilingCinemaActive)
        assertNull(snapshot.strain.alert)
        assertEquals(0f, snapshot.strain.cumulativeDegreeSeconds, 0f)
    }

    @Test
    fun monitorAutoSwitchesToReclinedLounge() {
        val config = NeckPostureConfig(reclinedHoldMs = 500L, reorientTimeConstantMs = 100f)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(-38f, 0f, time))
        assertEquals(PostureMode.SEATED_UPRIGHT, snapshot.mode)
        while (time < 600L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(-38f, 0f, time))
        }
        assertEquals(PostureMode.RECLINED_LOUNGE, snapshot.mode)
        assertEquals(PostureZone.RECLINED, snapshot.detectedZone)
        assertFalse(snapshot.ceilingCinemaActive)
        assertEquals(-38f, snapshot.screen.targetPitchDeg, 0.001f)
        assertEquals(-3f, snapshot.relativePitchDeg, 0.001f)
        assertNull(snapshot.strain.kind)
    }

    @Test
    fun monitorReturnsToSeatedUprightWhenWearerSitsUp() {
        val config = NeckPostureConfig(
            lieFlatHoldMs = 300L,
            reclinedHoldMs = 300L,
            uprightHoldMs = 200L,
        )
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(-85f, 0f, time))
        while (time < 400L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(-85f, 0f, time))
        }
        assertEquals(PostureMode.LIE_FLAT_CEILING, snapshot.mode)

        while (time < 1_200L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(0f, 0f, time))
        }
        assertEquals(PostureMode.SEATED_UPRIGHT, snapshot.mode)
        assertEquals(PostureZone.UPRIGHT, snapshot.detectedZone)
        assertFalse(snapshot.ceilingCinemaActive)
    }

    @Test
    fun manualModePinsPostureAndDisablesAutoDetection() {
        val config = NeckPostureConfig(lieFlatHoldMs = 200L)
        val monitor = NeckPostureMonitor(config)
        monitor.setMode(PostureMode.STANDING)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(-85f, 0f, time))
        while (time < 1_000L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(-85f, 0f, time))
        }
        assertEquals(PostureMode.STANDING, snapshot.mode)
        assertEquals(PostureZone.LIE_FLAT, snapshot.detectedZone)
        assertFalse(snapshot.ceilingCinemaActive)
        // In standing mode, a -85° head pose is 60° of extension past the 25° limit.
        assertEquals(StrainKind.EXTENSION, snapshot.strain.kind)
        assertEquals(60f, snapshot.strain.extensionExcessDeg, 0.001f)

        monitor.setAutoModeEnabled(true)
        assertEquals(PostureMode.LIE_FLAT_CEILING, monitor.state.value.mode)
        assertTrue(monitor.state.value.ceilingCinemaActive)
    }

    @Test
    fun manualSetModeWorksAndReenablingAutoMapsDetectedZone() {
        val monitor = NeckPostureMonitor()
        monitor.setMode(PostureMode.RECLINED_LOUNGE)
        assertEquals(PostureMode.RECLINED_LOUNGE, monitor.state.value.mode)
        monitor.setAutoModeEnabled(true)
        // Detector is still upright, so auto mode returns to seated upright.
        assertEquals(PostureMode.SEATED_UPRIGHT, monitor.state.value.mode)
    }

    @Test
    fun calibrationOffsetShiftsNeutralPose() {
        val monitor = NeckPostureMonitor(NeckPostureConfig(strainGraceMs = 1_000L))
        monitor.calibrateNeutral(pitchOffsetDeg = -10f, rollOffsetDeg = 5f)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(15f, 0f, time))
        // Neutral is now -10°, so +15° world pitch is 25° relative flexion, 5° excess.
        assertEquals(25f, snapshot.relativePitchDeg, 0.001f)
        assertEquals(5f, snapshot.strain.flexionExcessDeg, 0.001f)
        while (time < 1_100L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(15f, 0f, time))
        }
        assertNotNull(snapshot.strain.alert)
    }

    // ── Monitor: ergonomic nudges ───────────────────────────────────────────

    @Test
    fun prolongedFlexionRaisesStrainNudgeAndAcknowledgeClearsIt() {
        val config = NeckPostureConfig(strainGraceMs = 2_000L, breakIntervalMs = 600_000L)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(40f, 0f, time))
        assertNull(snapshot.nudge)

        while (time < 2_100L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(40f, 0f, time))
        }
        val nudge = snapshot.nudge
        assertNotNull(nudge)
        assertEquals(NudgeKind.NECK_STRAIN, nudge?.kind)
        assertEquals(NeckPostureMonitor.STRAIN_NUDGE_MESSAGE, nudge?.message)
        assertEquals(20f, snapshot.strain.alert?.excessDeg ?: 0f, 0.001f)

        monitor.acknowledgeBreak(time)
        assertNull(monitor.state.value.nudge)
        assertEquals(1, monitor.acknowledgedBreakCount())
    }

    @Test
    fun strainNudgeDoesNotRepeatUntilRecovery() {
        val config = NeckPostureConfig(strainGraceMs = 1_000L, breakIntervalMs = 600_000L)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(40f, 0f, time))
        while (time < 1_100L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(40f, 0f, time))
        }
        assertNotNull(snapshot.nudge)
        // Still flexed: nudge stays latched, and after clearing it should not refire.
        snapshot = monitor.process(HeadPoseSample(40f, 0f, time + 100L))
        assertNotNull(snapshot.nudge)
        monitor.acknowledgeBreak(time + 100L)
        snapshot = monitor.process(HeadPoseSample(40f, 0f, time + 200L))
        assertNull(snapshot.nudge)

        // Recover to neutral, then a new prolonged episode should nudge again.
        time += 300L
        snapshot = monitor.process(HeadPoseSample(0f, 0f, time))
        assertNull(snapshot.strain.alert)
        time += 1_500L
        monitor.process(HeadPoseSample(40f, 0f, time))
        while (time < 3_000L) {
            time += 100L
            snapshot = monitor.process(HeadPoseSample(40f, 0f, time))
        }
        assertEquals(NudgeKind.NECK_STRAIN, snapshot.nudge?.kind)
    }

    @Test
    fun strainNudgeClearsAutomaticallyWhenNeckReturnsToNeutral() {
        val config = NeckPostureConfig(strainGraceMs = 1_000L, breakIntervalMs = 600_000L)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        monitor.process(HeadPoseSample(40f, 0f, time))
        while (time < 1_100L) {
            time += 100L
            monitor.process(HeadPoseSample(40f, 0f, time))
        }
        assertNotNull(monitor.state.value.nudge)
        val neutral = monitor.process(HeadPoseSample(0f, 0f, time + 100L))
        assertNull(neutral.nudge)
        assertNull(neutral.strain.alert)
    }

    @Test
    fun scheduledBreakNudgeFiresAtIntervalAndResetsOnAcknowledge() {
        val config = NeckPostureConfig(breakIntervalMs = 10_000L)
        val monitor = NeckPostureMonitor(config)
        monitor.start(0L)
        var time = 0L
        var snapshot = monitor.process(HeadPoseSample(0f, 0f, time))
        assertEquals(10_000L, snapshot.nextBreakInMs)

        while (time < 9_000L) {
            time += 1_000L
            snapshot = monitor.process(HeadPoseSample(0f, 0f, time))
        }
        assertNull(snapshot.nudge)
        assertEquals(1_000L, snapshot.nextBreakInMs)

        time = 10_000L
        snapshot = monitor.process(HeadPoseSample(0f, 0f, time))
        val nudge = snapshot.nudge
        assertNotNull(nudge)
        assertEquals(NudgeKind.SCHEDULED_BREAK, nudge?.kind)
        assertEquals(NeckPostureMonitor.BREAK_NUDGE_MESSAGE, nudge?.message)
        assertEquals(0L, snapshot.nextBreakInMs)

        monitor.acknowledgeBreak(time)
        assertEquals(1, monitor.acknowledgedBreakCount())
        assertNull(monitor.state.value.nudge)
        assertEquals(10_000L, monitor.state.value.nextBreakInMs)
        assertEquals(0L, monitor.state.value.continuousUseMs)

        snapshot = monitor.process(HeadPoseSample(0f, 0f, time + 1_000L))
        assertNull(snapshot.nudge)
        assertEquals(9_000L, snapshot.nextBreakInMs)
    }

    @Test
    fun snoozeDelaysBreakNudgeAndSuppressesNewNudges() {
        val config = NeckPostureConfig(breakIntervalMs = 5_000L, snoozeMs = 3_000L)
        val monitor = NeckPostureMonitor(config)
        val start = monitor.process(HeadPoseSample(0f, 0f, 0L))
        assertNull(start.nudge)

        val due = monitor.process(HeadPoseSample(0f, 0f, 5_000L))
        assertEquals(NudgeKind.SCHEDULED_BREAK, due.nudge?.kind)

        monitor.snoozeBreak(5_000L) // until 8_000L
        assertNull(monitor.state.value.nudge)
        assertEquals(3_000L, monitor.state.value.nextBreakInMs)

        val duringSnooze = monitor.process(HeadPoseSample(0f, 0f, 6_000L))
        assertNull(duringSnooze.nudge)
        assertEquals(2_000L, duringSnooze.nextBreakInMs)

        val afterSnooze = monitor.process(HeadPoseSample(0f, 0f, 8_000L))
        assertEquals(NudgeKind.SCHEDULED_BREAK, afterSnooze.nudge?.kind)
    }

    @Test
    fun snoozeSuppressesStrainNudgesUntilExpiry() {
        val config = NeckPostureConfig(strainGraceMs = 1_000L, breakIntervalMs = 600_000L, snoozeMs = 2_000L)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        monitor.process(HeadPoseSample(40f, 0f, time))
        while (time < 1_100L) {
            time += 100L
            monitor.process(HeadPoseSample(40f, 0f, time))
        }
        assertNotNull(monitor.state.value.nudge)
        monitor.snoozeBreak(time, 2_000L)
        val during = monitor.process(HeadPoseSample(40f, 0f, time + 500L))
        assertNull(during.nudge)
        val after = monitor.process(HeadPoseSample(40f, 0f, time + 2_500L))
        assertEquals(NudgeKind.NECK_STRAIN, after.nudge?.kind)
    }

    @Test
    fun zeroSnoozeDoesNotBlockImmediateNudge() {
        val config = NeckPostureConfig(breakIntervalMs = 1_000L)
        val monitor = NeckPostureMonitor(config)
        monitor.process(HeadPoseSample(0f, 0f, 0L))
        monitor.process(HeadPoseSample(0f, 0f, 1_000L))
        monitor.snoozeBreak(1_000L, 0L)
        val next = monitor.process(HeadPoseSample(0f, 0f, 1_016L))
        assertEquals(NudgeKind.SCHEDULED_BREAK, next.nudge?.kind)
    }

    @Test
    fun longInactivityGapResetsSessionTimersAndStrain() {
        val config = NeckPostureConfig(strainGraceMs = 1_000L, breakIntervalMs = 10_000L, inactivityResetMs = 5_000L)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        monitor.process(HeadPoseSample(40f, 0f, time))
        while (time < 6_000L) {
            time += 500L
            monitor.process(HeadPoseSample(40f, 0f, time))
        }
        val beforeGap = monitor.state.value
        assertNotNull(beforeGap.nudge)
        assertTrue(beforeGap.continuousUseMs > 0L)

        // Headset doffed for two minutes, then resumed upright.
        time += 120_000L
        val afterGap = monitor.process(HeadPoseSample(0f, 0f, time))
        assertNull(afterGap.nudge)
        assertEquals(0L, afterGap.continuousUseMs)
        assertEquals(10_000L, afterGap.nextBreakInMs)
        assertNull(afterGap.strain.alert)
        assertEquals(0f, afterGap.strain.fatigue, 0f)
        assertEquals(0f, afterGap.strain.cumulativeDegreeSeconds, 0f)
    }

    @Test
    fun headsetDoffGapDoesNotInflateFatigue() {
        val monitor = NeckPostureMonitor(NeckPostureConfig(inactivityResetMs = 1_000L))
        monitor.process(HeadPoseSample(0f, 0f, 0L))
        monitor.process(HeadPoseSample(40f, 0f, 100L))
        // 10 minute gap while flexed should be discarded as an inactivity reset.
        val afterGap = monitor.process(HeadPoseSample(40f, 0f, 600_100L))
        assertTrue(afterGap.strain.fatigue <= 0.01f)
        assertEquals(0f, afterGap.strain.cumulativeDegreeSeconds, 0f)
    }

    @Test
    fun nonFiniteSampleIsSanitized() {
        val monitor = NeckPostureMonitor()
        val snapshot = monitor.process(HeadPoseSample(Float.NaN, Float.NEGATIVE_INFINITY, 0L))
        assertEquals(PostureMode.SEATED_UPRIGHT, snapshot.mode)
        assertEquals(0f, snapshot.relativePitchDeg, 0f)
        assertNull(snapshot.strain.kind)
        assertEquals(0f, snapshot.screen.pitchDeg, 0f)
    }

    @Test
    fun screenTargetClampsToSafeFollowRange() {
        val config = NeckPostureConfig(breakIntervalMs = 600_000L)
        val monitor = NeckPostureMonitor(config)
        var snapshot = monitor.process(HeadPoseSample(40f, 50f, 0L))
        // Active seated mode neutral 0°; follow is clamped to ±10° pitch and ±30° roll.
        assertEquals(NeckPostureMonitor.MAX_SCREEN_FOLLOW_PITCH, snapshot.screen.targetPitchDeg, 0.001f)
        assertEquals(NeckPostureMonitor.MAX_SCREEN_FOLLOW_ROLL, snapshot.screen.targetRollDeg, 0.001f)
        snapshot = monitor.process(HeadPoseSample(-60f, -50f, 16L))
        assertEquals(-NeckPostureMonitor.MAX_SCREEN_FOLLOW_PITCH, snapshot.screen.targetPitchDeg, 0.001f)
        assertEquals(-NeckPostureMonitor.MAX_SCREEN_FOLLOW_ROLL, snapshot.screen.targetRollDeg, 0.001f)
    }

    @Test
    fun monitorResetClearsAllState() {
        val config = NeckPostureConfig(lieFlatHoldMs = 200L, strainGraceMs = 500L, breakIntervalMs = 1_000L)
        val monitor = NeckPostureMonitor(config)
        var time = 0L
        monitor.process(HeadPoseSample(-85f, 0f, time))
        while (time < 3_000L) {
            time += 100L
            monitor.process(HeadPoseSample(-85f, 0f, time))
        }
        monitor.acknowledgeBreak(time)
        monitor.setMode(PostureMode.STANDING)
        assertEquals(PostureMode.STANDING, monitor.state.value.mode)

        monitor.reset()
        val state = monitor.state.value
        assertEquals(PostureMode.SEATED_UPRIGHT, state.mode)
        assertEquals(PostureZone.UPRIGHT, state.detectedZone)
        assertFalse(state.ceilingCinemaActive)
        assertNull(state.nudge)
        assertEquals(0, monitor.acknowledgedBreakCount())
        assertEquals(0L, state.continuousUseMs)
        assertTrue(state.screen.settled)
    }

    @Test
    fun stateFlowEmitsEachProcessedSnapshot() = runTest {
        val monitor = NeckPostureMonitor(NeckPostureConfig(lieFlatHoldMs = 200L))
        val collected = mutableListOf<PostureSnapshot>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            monitor.state.collect { collected.add(it) }
        }
        val first = monitor.process(HeadPoseSample(-85f, 0f, 0L))
        val second = monitor.process(HeadPoseSample(-85f, 0f, 300L))
        assertEquals(3, collected.size) // initial + two updates
        assertEquals(first, collected[1])
        assertEquals(second, collected[2])
        assertEquals(PostureMode.LIE_FLAT_CEILING, collected.last().mode)
        job.cancel()
    }
}
