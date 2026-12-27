package com.bloodaura.core.ergonomics

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EyeComfortBlinkReminderTest {

    // ── Circadian phase & warmth curve ─────────────────────────────────────

    @Test
    fun circadianPhaseMatchesLocalTimeBoundaries() {
        assertEquals(CircadianPhase.LATE_NIGHT, EyeComfortBlinkReminder.circadianPhaseAt(0))
        assertEquals(CircadianPhase.LATE_NIGHT, EyeComfortBlinkReminder.circadianPhaseAt(5 * 60 + 59))
        assertEquals(CircadianPhase.DAYTIME, EyeComfortBlinkReminder.circadianPhaseAt(6 * 60))
        assertEquals(CircadianPhase.DAYTIME, EyeComfortBlinkReminder.circadianPhaseAt(12 * 60))
        assertEquals(CircadianPhase.DAYTIME, EyeComfortBlinkReminder.circadianPhaseAt(17 * 60 + 59))
        assertEquals(CircadianPhase.EVENING, EyeComfortBlinkReminder.circadianPhaseAt(18 * 60))
        assertEquals(CircadianPhase.EVENING, EyeComfortBlinkReminder.circadianPhaseAt(21 * 60 + 59))
        assertEquals(CircadianPhase.LATE_NIGHT, EyeComfortBlinkReminder.circadianPhaseAt(22 * 60))
    }

    @Test
    fun circadianPhaseWrapsMinutesOutsideTheDay() {
        assertEquals(CircadianPhase.LATE_NIGHT, EyeComfortBlinkReminder.circadianPhaseAt(-1))
        assertEquals(CircadianPhase.DAYTIME, EyeComfortBlinkReminder.circadianPhaseAt(1440 + 12 * 60))
        assertEquals(CircadianPhase.EVENING, EyeComfortBlinkReminder.circadianPhaseAt(-6 * 60))
    }

    @Test
    fun colorTemperatureHoldsNominalPlateaus() {
        assertEquals(6500, EyeComfortBlinkReminder.colorTemperatureKelvinAt(8 * 60))
        assertEquals(6500, EyeComfortBlinkReminder.colorTemperatureKelvinAt(12 * 60))
        assertEquals(6500, EyeComfortBlinkReminder.colorTemperatureKelvinAt(16 * 60))
        assertEquals(4200, EyeComfortBlinkReminder.colorTemperatureKelvinAt(18 * 60))
        assertEquals(4200, EyeComfortBlinkReminder.colorTemperatureKelvinAt(19 * 60))
        assertEquals(4200, EyeComfortBlinkReminder.colorTemperatureKelvinAt(20 * 60))
        assertEquals(3400, EyeComfortBlinkReminder.colorTemperatureKelvinAt(22 * 60))
        assertEquals(3400, EyeComfortBlinkReminder.colorTemperatureKelvinAt(23 * 60 + 59))
        assertEquals(3400, EyeComfortBlinkReminder.colorTemperatureKelvinAt(2 * 60))
        assertEquals(3400, EyeComfortBlinkReminder.colorTemperatureKelvinAt(6 * 60))
    }

    @Test
    fun colorTemperatureInterpolatesSmoothlyBetweenPhases() {
        // Dawn ramp: 06:00 3400 → 08:00 6500.
        assertEquals(4950, EyeComfortBlinkReminder.colorTemperatureKelvinAt(7 * 60))
        // Afternoon ramp: 16:00 6500 → 18:00 4200.
        assertEquals(5350, EyeComfortBlinkReminder.colorTemperatureKelvinAt(17 * 60))
        // Evening ramp: 20:00 4200 → 22:00 3400.
        assertEquals(3800, EyeComfortBlinkReminder.colorTemperatureKelvinAt(21 * 60))
        assertEquals(3600, EyeComfortBlinkReminder.colorTemperatureKelvinAt(21 * 60 + 30))
    }

    @Test
    fun colorTemperatureRampsAreMonotonicAndWrapped() {
        var previous = EyeComfortBlinkReminder.colorTemperatureKelvinAt(6 * 60)
        for (minute in 6 * 60 + 1..8 * 60) {
            val current = EyeComfortBlinkReminder.colorTemperatureKelvinAt(minute)
            assertTrue("dawn ramp must not cool", current >= previous)
            previous = current
        }
        previous = EyeComfortBlinkReminder.colorTemperatureKelvinAt(16 * 60)
        for (minute in 16 * 60 + 1..18 * 60) {
            val current = EyeComfortBlinkReminder.colorTemperatureKelvinAt(minute)
            assertTrue("dusk ramp must not warm", current <= previous)
            previous = current
        }
        previous = EyeComfortBlinkReminder.colorTemperatureKelvinAt(20 * 60)
        for (minute in 20 * 60 + 1..22 * 60) {
            val current = EyeComfortBlinkReminder.colorTemperatureKelvinAt(minute)
            assertTrue("late-night ramp must not warm", current <= previous)
            previous = current
        }
        assertEquals(
            EyeComfortBlinkReminder.colorTemperatureKelvinAt(23 * 60),
            EyeComfortBlinkReminder.colorTemperatureKelvinAt(-60),
        )
        assertEquals(
            EyeComfortBlinkReminder.colorTemperatureKelvinAt(12 * 60),
            EyeComfortBlinkReminder.colorTemperatureKelvinAt(1440 + 12 * 60),
        )
    }

    @Test
    fun reportTracksCircadianPhaseAndKelvinFromSamples() {
        val reminder = EyeComfortBlinkReminder()
        val noon = reminder.process(EyeComfortSample(timestampMs = 0L, minuteOfDay = 12 * 60))
        assertEquals(CircadianPhase.DAYTIME, noon.circadianPhase)
        assertEquals(6500, noon.colorTemperatureKelvin)

        val evening = reminder.process(EyeComfortSample(timestampMs = 1_000L, minuteOfDay = 20 * 60))
        assertEquals(CircadianPhase.EVENING, evening.circadianPhase)
        assertEquals(4200, evening.colorTemperatureKelvin)

        val lateNight = reminder.process(EyeComfortSample(timestampMs = 2_000L, minuteOfDay = 23 * 60))
        assertEquals(CircadianPhase.LATE_NIGHT, lateNight.circadianPhase)
        assertEquals(3400, lateNight.colorTemperatureKelvin)
    }

    // ── Continuous wearing time ────────────────────────────────────────────

    @Test
    fun continuousWearingTimeAccumulatesAndIgnoresNonMonotonicSamples() {
        val reminder = EyeComfortBlinkReminder(
            EyeComfortConfig(inactivityResetMs = 60_000L, lowBlinkRatePerMinute = 0f),
        )
        assertEquals(0L, reminder.process(EyeComfortSample(timestampMs = 1_000L)).continuousWearingMs)
        assertEquals(1_000L, reminder.process(EyeComfortSample(timestampMs = 2_000L)).continuousWearingMs)
        assertEquals(4_000L, reminder.process(EyeComfortSample(timestampMs = 5_000L)).continuousWearingMs)
        // Older timestamp must not roll the session clock backwards.
        val outOfOrder = reminder.process(EyeComfortSample(timestampMs = 4_000L))
        assertEquals(4_000L, outOfOrder.continuousWearingMs)
        assertEquals(4_000L, outOfOrder.timestampMs)
        // Next valid sample continues from the last accepted timestamp.
        assertEquals(5_000L, reminder.process(EyeComfortSample(timestampMs = 6_000L)).continuousWearingMs)
    }

    @Test
    fun doffGapResetsWearingTimersWithoutPenalizingTheWearer() {
        val reminder = EyeComfortBlinkReminder(
            EyeComfortConfig(
                inactivityResetMs = 60_000L,
                restIntervalMs = 10_000L,
                restDurationMs = 5_000L,
                lowBlinkRatePerMinute = 0f,
            ),
        )
        reminder.process(EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 0.5f))
        val beforeGap = reminder.process(EyeComfortSample(timestampMs = 8_000L, nearestPanelDistanceMeters = 0.5f))
        assertEquals(8_000L, beforeGap.continuousWearingMs)
        assertTrue(beforeGap.accumulatedVergenceStrain > 0f)

        // Exactly at the threshold is not a doff; one millisecond beyond is.
        val atThreshold = reminder.process(EyeComfortSample(timestampMs = 68_000L, nearestPanelDistanceMeters = 1.5f))
        assertEquals(68_000L, atThreshold.continuousWearingMs)
        val afterGap = reminder.process(EyeComfortSample(timestampMs = 129_000L, nearestPanelDistanceMeters = 1.5f))
        assertEquals(0L, afterGap.continuousWearingMs)
        assertEquals(0f, afterGap.accumulatedVergenceStrain, 0f)
        assertFalse(afterGap.restActive)
        assertEquals(10_000L, afterGap.restDueInMs)
        assertNull(afterGap.activeCue)
        assertNull(afterGap.lowBlinkRatePerMinute)
        assertEquals(0, afterGap.blinksInWindow)

        assertEquals(2_000L, reminder.process(EyeComfortSample(timestampMs = 131_000L)).continuousWearingMs)
    }

    // ── Near-plane vergence strain ─────────────────────────────────────────

    @Test
    fun vergenceScorePenalizesOnlyPanelsCloserThanOneMeter() {
        assertEquals(0f, EyeComfortBlinkReminder.vergenceScoreFor(2.0f), 0.0001f)
        assertEquals(0f, EyeComfortBlinkReminder.vergenceScoreFor(1.0f), 0.0001f)
        assertEquals(25f, EyeComfortBlinkReminder.vergenceScoreFor(0.75f), 0.0001f)
        assertEquals(50f, EyeComfortBlinkReminder.vergenceScoreFor(0.5f), 0.0001f)
        assertEquals(100f, EyeComfortBlinkReminder.vergenceScoreFor(0.0f), 0.0001f)
        assertEquals(100f, EyeComfortBlinkReminder.vergenceScoreFor(-0.5f), 0.0001f)
        assertEquals(0f, EyeComfortBlinkReminder.vergenceScoreFor(Float.NaN), 0.0001f)
        assertEquals(0f, EyeComfortBlinkReminder.vergenceScoreFor(Float.POSITIVE_INFINITY), 0.0001f)
        // Custom comfort distance scales the penalty.
        assertEquals(50f, EyeComfortBlinkReminder.vergenceScoreFor(0.25f, comfortDistanceMeters = 0.5f), 0.0001f)
    }

    @Test
    fun reportExposesInstantaneousVergenceScoreAndSanitizesDistance() {
        val reminder = EyeComfortBlinkReminder(
            EyeComfortConfig(lowBlinkRatePerMinute = 0f),
        )
        val near = reminder.process(EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 0.6f))
        assertEquals(0.6f, near.nearPanelDistanceMeters, 0.0001f)
        assertEquals(40f, near.vergenceStrainScore, 0.001f)
        assertNull(near.activeCue)

        val far = reminder.process(EyeComfortSample(timestampMs = 1_000L, nearestPanelDistanceMeters = 1.5f))
        assertEquals(0f, far.vergenceStrainScore, 0.0001f)

        val invalid = reminder.process(EyeComfortSample(timestampMs = 2_000L, nearestPanelDistanceMeters = Float.NaN))
        assertEquals(0f, invalid.vergenceStrainScore, 0.0001f)
        assertEquals(1.0f, invalid.nearPanelDistanceMeters, 0.0001f)
    }

    @Test
    fun sustainedNearPanelTriggersPeripheralVergenceCueAfterGrace() {
        val reminder = EyeComfortBlinkReminder(
            EyeComfortConfig(
                vergenceGraceMs = 5_000L,
                vergenceScoreThreshold = 20f,
                cueDurationMs = 2_000L,
                cueCooldownMs = 30_000L,
                restIntervalMs = 1_000_000L,
                lowBlinkRatePerMinute = 0f,
                inactivityResetMs = 1_000_000L,
            ),
        )
        reminder.process(EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 0.75f))
        val almost = reminder.process(EyeComfortSample(timestampMs = 4_999L, nearestPanelDistanceMeters = 0.75f))
        assertNull(almost.activeCue)
        assertEquals(25f, almost.vergenceStrainScore, 0.001f)
        assertTrue(almost.accumulatedVergenceStrain > 0f)

        val due = reminder.process(EyeComfortSample(timestampMs = 5_000L, nearestPanelDistanceMeters = 0.75f))
        val cue = due.activeCue
        assertNotNull(cue)
        assertEquals(EyeComfortCueKind.VERGENCE_STRAIN, cue?.kind)
        assertEquals(EyeComfortBlinkReminder.VERGENCE_CUE_MESSAGE, cue?.message)
        assertEquals(5_000L, cue?.triggeredAtMs)
        assertTrue(cue?.peripheralOnly == true)
        assertTrue((cue?.intensity ?: 0f) in 0.05f..0.35f)
        assertTrue(due.accumulatedVergenceStrain > 0f)
        assertTrue(due.accumulatedVergenceStrain <= 1f)
    }

    @Test
    fun returningPanelToComfortableDistanceClearsVergenceCueAndSustain() {
        val reminder = EyeComfortBlinkReminder(
            EyeComfortConfig(
                vergenceGraceMs = 2_000L,
                cueDurationMs = 5_000L,
                cueCooldownMs = 1_000L,
                restIntervalMs = 1_000_000L,
                lowBlinkRatePerMinute = 0f,
                inactivityResetMs = 1_000_000L,
            ),
        )
        reminder.process(EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 0.5f))
        val triggered = reminder.process(EyeComfortSample(timestampMs = 2_000L, nearestPanelDistanceMeters = 0.5f))
        assertEquals(EyeComfortCueKind.VERGENCE_STRAIN, triggered.activeCue?.kind)
        val loadWhileNear = triggered.accumulatedVergenceStrain

        val relaxed = reminder.process(EyeComfortSample(timestampMs = 3_000L, nearestPanelDistanceMeters = 1.4f))
        assertNull(relaxed.activeCue)
        assertEquals(0f, relaxed.vergenceStrainScore, 0.0001f)
        assertTrue(relaxed.accumulatedVergenceStrain < loadWhileNear)

        // Sustained strain timer must restart from zero on the next close panel.
        val again = reminder.process(EyeComfortSample(timestampMs = 4_000L, nearestPanelDistanceMeters = 0.5f))
        assertNull(again.activeCue)
        val justBeforeGrace = reminder.process(EyeComfortSample(timestampMs = 4_999L, nearestPanelDistanceMeters = 0.5f))
        assertNull(justBeforeGrace.activeCue)
        val renewed = reminder.process(EyeComfortSample(timestampMs = 5_000L, nearestPanelDistanceMeters = 0.5f))
        assertEquals(EyeComfortCueKind.VERGENCE_STRAIN, renewed.activeCue?.kind)
    }

    @Test
    fun accumulatedVergenceStrainGrowsNearAndRecoversFar() {
        val reminder = EyeComfortBlinkReminder(
            EyeComfortConfig(
                vergenceGraceMs = 1_000_000L,
                vergenceLoadGainPerSecond = 1f / 1_000f,
                vergenceLoadRecoveryPerSecond = 1f / 1_000f,
                restIntervalMs = 1_000_000L,
                lowBlinkRatePerMinute = 0f,
                inactivityResetMs = 1_000_000L,
            ),
        )
        reminder.process(EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 0.0f))
        val afterTenNear = reminder.process(
            EyeComfortSample(timestampMs = 10_000L, nearestPanelDistanceMeters = 0.0f),
        )
        assertEquals(0.01f, afterTenNear.accumulatedVergenceStrain, 0.0005f)

        val afterTenFar = reminder.process(
            EyeComfortSample(timestampMs = 20_000L, nearestPanelDistanceMeters = 2.0f),
        )
        assertEquals(0f, afterTenFar.accumulatedVergenceStrain, 0.0005f)
        // Load never goes below zero on extra recovery.
        val extraFar = reminder.process(
            EyeComfortSample(timestampMs = 30_000L, nearestPanelDistanceMeters = 2.0f),
        )
        assertEquals(0f, extraFar.accumulatedVergenceStrain, 0f)
    }

    // ── Blink rate & low-blink reminders ───────────────────────────────────

    private fun lowBlinkConfig(
        lowBlinkGraceMs: Long = 15_000L,
        cueDurationMs: Long = 2_000L,
        cueCooldownMs: Long = 20_000L,
        lowBlinkRatePerMinute: Float = 12f,
    ) = EyeComfortConfig(
        blinkWindowMs = 30_000L,
        minBlinkEvaluationMs = 10_000L,
        lowBlinkRatePerMinute = lowBlinkRatePerMinute,
        lowBlinkGraceMs = lowBlinkGraceMs,
        restIntervalMs = 1_000_000L,
        restDurationMs = 5_000L,
        cueDurationMs = cueDurationMs,
        cueCooldownMs = cueCooldownMs,
        inactivityResetMs = 1_000_000L,
    )

    @Test
    fun blinkRateIsInvalidUntilMinimumObservationWindow() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        val first = reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        assertNull(first.lowBlinkRatePerMinute)
        assertFalse(first.lowBlinkSustainedMs > 0L)
        assertNull(first.activeCue)

        val atNineSeconds = reminder.process(EyeComfortSample(timestampMs = 9_000L, blinkCount = 2))
        assertNull(atNineSeconds.lowBlinkRatePerMinute)
        assertEquals(2, atNineSeconds.blinksInWindow)
        assertNull(atNineSeconds.activeCue)
    }

    @Test
    fun healthyBlinkRateProducesNoCue() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        val report = reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 3))
        assertNotNull(report.lowBlinkRatePerMinute)
        assertEquals(18f, report.lowBlinkRatePerMinute ?: 0f, 0.01f)
        assertEquals(0L, report.lowBlinkSustainedMs)
        assertNull(report.activeCue)
    }

    @Test
    fun lowBlinkRateRaisesCueOnlyAfterGracePeriod() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        val atTenSeconds = reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        assertEquals(0f, atTenSeconds.lowBlinkRatePerMinute ?: -1f, 0.0001f)
        assertEquals(10_000L, atTenSeconds.lowBlinkSustainedMs)
        assertNull(atTenSeconds.activeCue)

        val atFifteenSeconds = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        val cue = atFifteenSeconds.activeCue
        assertNotNull(cue)
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, cue?.kind)
        assertEquals(EyeComfortBlinkReminder.LOW_BLINK_CUE_MESSAGE, cue?.message)
        assertEquals(15_000L, cue?.triggeredAtMs)
        assertTrue(cue?.peripheralOnly == true)
        assertTrue((cue?.intensity ?: 0f) in 0.05f..0.35f)
        assertEquals(15_000L, atFifteenSeconds.lowBlinkSustainedMs)
    }

    @Test
    fun blinkRateSlidesOverWindowAndDiscardsOldIntervals() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        val active = reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 30))
        assertEquals(180f, active.lowBlinkRatePerMinute ?: 0f, 0.01f)
        assertNull(active.activeCue)

        // At t=40s the t=10s observation falls out of the 30s window.
        val quiet = reminder.process(EyeComfortSample(timestampMs = 40_000L, blinkCount = 0))
        assertEquals(0, quiet.blinksInWindow)
        assertEquals(0f, quiet.lowBlinkRatePerMinute ?: -1f, 0.0001f)
    }

    @Test
    fun recoveringBlinkRateClearsLowBlinkCue() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        val cued = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, cued.activeCue?.kind)

        val recovered = reminder.process(EyeComfortSample(timestampMs = 20_000L, blinkCount = 30))
        assertEquals(30, recovered.blinksInWindow)
        assertEquals(90f, recovered.lowBlinkRatePerMinute ?: 0f, 0.01f)
        assertEquals(0L, recovered.lowBlinkSustainedMs)
        assertNull(recovered.activeCue)
    }

    @Test
    fun lowBlinkCueRespectsCooldownAndDismissal() {
        val reminder = EyeComfortBlinkReminder(
            lowBlinkConfig(cueDurationMs = 2_000L, cueCooldownMs = 20_000L),
        )
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        val cued = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        assertEquals(15_000L, cued.activeCue?.triggeredAtMs)

        reminder.dismissCue()
        assertNull(reminder.report.value.activeCue)
        val stillCooldown = reminder.process(EyeComfortSample(timestampMs = 16_000L, blinkCount = 0))
        assertNull(stillCooldown.activeCue)
        assertTrue(stillCooldown.lowBlinkSustainedMs >= 15_000L)

        // Once the original cue expires and cooldown elapses, it re-prompts.
        val afterCooldown = reminder.process(EyeComfortSample(timestampMs = 35_000L, blinkCount = 0))
        val restored = afterCooldown.activeCue
        assertNotNull(restored)
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, restored?.kind)
        assertEquals(35_000L, restored?.triggeredAtMs)
    }

    // ── 20-20-20 rest cadence ──────────────────────────────────────────────

    private fun restConfig(
        restIntervalMs: Long = 10_000L,
        restDurationMs: Long = 5_000L,
        cueDurationMs: Long = 2_000L,
    ) = EyeComfortConfig(
        vergenceGraceMs = 1_000_000L,
        restIntervalMs = restIntervalMs,
        restDurationMs = restDurationMs,
        distantFocusThresholdMeters = 6.0f,
        cueDurationMs = cueDurationMs,
        cueCooldownMs = 60_000L,
        lowBlinkRatePerMinute = 0f,
        inactivityResetMs = 1_000_000L,
    )

    @Test
    fun restCueFiresAtTwentyMinuteCadenceAndRequiresDistantFocus() {
        val reminder = EyeComfortBlinkReminder(restConfig())
        reminder.process(
            EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 0.5f),
        )
        val beforeDue = reminder.process(
            EyeComfortSample(timestampMs = 9_000L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 0.5f),
        )
        assertFalse(beforeDue.restActive)
        assertEquals(1_000L, beforeDue.restDueInMs)
        assertNull(beforeDue.activeCue)

        val due = reminder.process(
            EyeComfortSample(timestampMs = 10_000L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 0.5f),
        )
        assertTrue(due.restActive)
        assertEquals(0L, due.restDueInMs)
        assertEquals(5_000L, due.restRemainingMs)
        assertEquals(0L, due.restDistantFocusMs)
        val cue = due.activeCue
        assertNotNull(cue)
        assertEquals(EyeComfortCueKind.REST_20_20_20, cue?.kind)
        assertEquals(EyeComfortBlinkReminder.REST_CUE_MESSAGE, cue?.message)
        assertEquals(10_000L, cue?.triggeredAtMs)
        assertTrue(cue?.peripheralOnly == true)
        assertTrue((cue?.intensity ?: 0f) in 0.05f..0.35f)

        // Looking at a near panel does not make rest progress.
        val nearAgain = reminder.process(
            EyeComfortSample(timestampMs = 11_000L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 0.5f),
        )
        assertTrue(nearAgain.restActive)
        assertEquals(0L, nearAgain.restDistantFocusMs)
        assertEquals(5_000L, nearAgain.restRemainingMs)

        // Cue expires, but the pending rest persists without spamming a second cue.
        val expired = reminder.process(
            EyeComfortSample(timestampMs = 12_000L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 0.5f),
        )
        assertNull(expired.activeCue)
        assertTrue(expired.restActive)

        var progressed: EyeComfortReport = expired
        for (step in 1..4) {
            progressed = reminder.process(
                EyeComfortSample(
                    timestampMs = 12_000L + step * 1_000L,
                    nearestPanelDistanceMeters = 2f,
                    focusDistanceMeters = 7.0f,
                ),
            )
            assertTrue(progressed.restActive)
            assertEquals(step * 1_000L, progressed.restDistantFocusMs)
            assertEquals((5 - step) * 1_000L, progressed.restRemainingMs)
        }
        val completed = reminder.process(
            EyeComfortSample(timestampMs = 17_000L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 7.0f),
        )
        assertFalse(completed.restActive)
        assertEquals(1, completed.restsCompleted)
        assertEquals(0L, completed.restDistantFocusMs)
        assertEquals(0L, completed.restRemainingMs)
        assertEquals(10_000L, completed.restDueInMs)
        assertNull(completed.activeCue)

        // Cadence restarts from the completion anchor.
        val nextNearlyDue = reminder.process(
            EyeComfortSample(timestampMs = 26_000L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 0.5f),
        )
        assertFalse(nextNearlyDue.restActive)
        assertEquals(1_000L, nextNearlyDue.restDueInMs)
        val secondCycle = reminder.process(
            EyeComfortSample(timestampMs = 27_000L, nearestPanelDistanceMeters = 2f, focusDistanceMeters = 0.5f),
        )
        assertTrue(secondCycle.restActive)
        assertEquals(EyeComfortCueKind.REST_20_20_20, secondCycle.activeCue?.kind)
        assertEquals(1, secondCycle.restsCompleted)
    }

    @Test
    fun focusExactlyAtTwentyFeetCountsAsDistantFocus() {
        val reminder = EyeComfortBlinkReminder(restConfig(restIntervalMs = 5_000L, restDurationMs = 3_000L))
        reminder.process(EyeComfortSample(timestampMs = 0L, focusDistanceMeters = 6.0f))
        val due = reminder.process(EyeComfortSample(timestampMs = 5_000L, focusDistanceMeters = 6.0f))
        assertTrue(due.restActive)
        val progressed = reminder.process(EyeComfortSample(timestampMs = 7_000L, focusDistanceMeters = 6.0f))
        assertEquals(2_000L, progressed.restDistantFocusMs)
        val completed = reminder.process(EyeComfortSample(timestampMs = 8_000L, focusDistanceMeters = 6.0f))
        assertFalse(completed.restActive)
        assertEquals(1, completed.restsCompleted)
    }

    @Test
    fun focusDistanceDefaultsToNearestPanelDistance() {
        val reminder = EyeComfortBlinkReminder(restConfig(restIntervalMs = 5_000L, restDurationMs = 2_000L))
        reminder.process(EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 8.0f))
        val due = reminder.process(EyeComfortSample(timestampMs = 5_000L, nearestPanelDistanceMeters = 8.0f))
        assertTrue(due.restActive)
        val completed = reminder.process(EyeComfortSample(timestampMs = 7_000L, nearestPanelDistanceMeters = 8.0f))
        assertFalse(completed.restActive)
        assertEquals(1, completed.restsCompleted)
    }

    @Test
    fun completeRestManuallyFinishesAndRestartsCadence() {
        val reminder = EyeComfortBlinkReminder(restConfig(restIntervalMs = 5_000L))
        reminder.process(EyeComfortSample(timestampMs = 0L, focusDistanceMeters = 0.5f))
        val due = reminder.process(EyeComfortSample(timestampMs = 5_000L, focusDistanceMeters = 0.5f))
        assertTrue(due.restActive)
        assertEquals(EyeComfortCueKind.REST_20_20_20, due.activeCue?.kind)

        reminder.completeRest()
        val report = reminder.report.value
        assertFalse(report.restActive)
        assertNull(report.activeCue)
        assertEquals(1, report.restsCompleted)
        assertEquals(5_000L, report.restDueInMs)

        // Idempotent when no rest is active.
        reminder.completeRest()
        assertEquals(1, reminder.report.value.restsCompleted)
    }

    @Test
    fun doffGapCancelsPendingRestAndResetsAnchor() {
        val reminder = EyeComfortBlinkReminder(
            restConfig(restIntervalMs = 10_000L).copy(inactivityResetMs = 2_000L),
        )
        reminder.process(EyeComfortSample(timestampMs = 0L, focusDistanceMeters = 0.5f))
        for (second in 1..10) {
            reminder.process(EyeComfortSample(timestampMs = second * 1_000L, focusDistanceMeters = 0.5f))
        }
        assertTrue(reminder.report.value.restActive)
        assertEquals(EyeComfortCueKind.REST_20_20_20, reminder.report.value.activeCue?.kind)

        val afterGap = reminder.process(EyeComfortSample(timestampMs = 15_000L, focusDistanceMeters = 0.5f))
        assertFalse(afterGap.restActive)
        assertNull(afterGap.activeCue)
        assertEquals(0, afterGap.restsCompleted)
        assertEquals(0L, afterGap.continuousWearingMs)
        assertEquals(10_000L, afterGap.restDueInMs)
    }

    @Test
    fun restCueHasPriorityOverVergenceWhenBothBecomeDue() {
        val reminder = EyeComfortBlinkReminder(
            EyeComfortConfig(
                nearPlaneComfortDistanceMeters = 1.0f,
                vergenceGraceMs = 5_000L,
                restIntervalMs = 5_000L,
                restDurationMs = 5_000L,
                cueDurationMs = 2_000L,
                lowBlinkRatePerMinute = 0f,
                inactivityResetMs = 1_000_000L,
            ),
        )
        reminder.process(
            EyeComfortSample(timestampMs = 0L, nearestPanelDistanceMeters = 0.5f, focusDistanceMeters = 0.5f),
        )
        val bothDue = reminder.process(
            EyeComfortSample(timestampMs = 5_000L, nearestPanelDistanceMeters = 0.5f, focusDistanceMeters = 0.5f),
        )
        assertTrue(bothDue.restActive)
        assertEquals(50f, bothDue.vergenceStrainScore, 0.001f)
        assertEquals(EyeComfortCueKind.REST_20_20_20, bothDue.activeCue?.kind)
    }

    // ── IMAX Cinema blackout pause & override ──────────────────────────────

    @Test
    fun cinemaBlackoutSuppressesNewCuesUntilItEnds() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.setCinemaBlackoutActive(true)
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        val suppressed = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        assertTrue(suppressed.cuesPaused)
        assertTrue(suppressed.cinemaBlackoutActive)
        assertFalse(suppressed.cinemaBlackoutOverride)
        assertNull(suppressed.activeCue)
        assertTrue(suppressed.lowBlinkSustainedMs >= 15_000L)

        reminder.setCinemaBlackoutActive(false)
        val resumed = reminder.process(EyeComfortSample(timestampMs = 16_000L, blinkCount = 0))
        assertFalse(resumed.cuesPaused)
        assertNotNull(resumed.activeCue)
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, resumed.activeCue?.kind)
        assertEquals(16_000L, resumed.activeCue?.triggeredAtMs)
    }

    @Test
    fun activeCuePausesDuringBlackoutAndResumesAfterwards() {
        val reminder = EyeComfortBlinkReminder(
            lowBlinkConfig(cueDurationMs = 5_000L, cueCooldownMs = 60_000L),
        )
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        val cued = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, cued.activeCue?.kind)

        reminder.setCinemaBlackoutActive(true)
        val pausedReport = reminder.report.value
        assertTrue(pausedReport.cuesPaused)
        assertNull(pausedReport.activeCue)

        // Processing during blackout extends the paused cue's lifetime.
        val stillBlackedOut = reminder.process(EyeComfortSample(timestampMs = 22_000L, blinkCount = 0))
        assertTrue(stillBlackedOut.cuesPaused)
        assertNull(stillBlackedOut.activeCue)

        reminder.setCinemaBlackoutActive(false)
        val resumed = reminder.process(EyeComfortSample(timestampMs = 22_500L, blinkCount = 0))
        assertFalse(resumed.cuesPaused)
        val cue = resumed.activeCue
        assertNotNull(cue)
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, cue?.kind)
        assertEquals(15_000L, cue?.triggeredAtMs)
    }

    @Test
    fun cinemaBlackoutOverrideAllowsCuesDuringBlackout() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.setCinemaBlackoutActive(true)
        reminder.setCinemaBlackoutOverride(true)
        val overrideReport = reminder.report.value
        assertTrue(overrideReport.cinemaBlackoutActive)
        assertTrue(overrideReport.cinemaBlackoutOverride)
        assertFalse(overrideReport.cuesPaused)

        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        val cued = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        assertFalse(cued.cuesPaused)
        assertNotNull(cued.activeCue)
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, cued.activeCue?.kind)

        // Turning the override back off hides the active cue immediately.
        reminder.setCinemaBlackoutOverride(false)
        val hidden = reminder.report.value
        assertTrue(hidden.cuesPaused)
        assertNull(hidden.activeCue)
    }

    @Test
    fun blackoutPauseCanBeDisabledByConfiguration() {
        val reminder = EyeComfortBlinkReminder(
            lowBlinkConfig().copy(pauseCuesInCinemaBlackout = false),
        )
        reminder.setCinemaBlackoutActive(true)
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        val report = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        assertTrue(report.cinemaBlackoutActive)
        assertFalse(report.cuesPaused)
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, report.activeCue?.kind)
    }

    @Test
    fun restCueDeferredDuringBlackoutAppearsWhenBlackoutEnds() {
        val reminder = EyeComfortBlinkReminder(restConfig(restIntervalMs = 5_000L))
        reminder.setCinemaBlackoutActive(true)
        reminder.process(EyeComfortSample(timestampMs = 0L, focusDistanceMeters = 0.5f))
        val due = reminder.process(EyeComfortSample(timestampMs = 5_000L, focusDistanceMeters = 0.5f))
        assertTrue(due.restActive)
        assertTrue(due.cuesPaused)
        assertNull(due.activeCue)

        reminder.setCinemaBlackoutActive(false)
        val afterBlackout = reminder.process(
            EyeComfortSample(timestampMs = 6_000L, focusDistanceMeters = 0.5f),
        )
        assertTrue(afterBlackout.restActive)
        assertFalse(afterBlackout.cuesPaused)
        assertEquals(EyeComfortCueKind.REST_20_20_20, afterBlackout.activeCue?.kind)
        assertEquals(6_000L, afterBlackout.activeCue?.triggeredAtMs)
    }

    // ── Reporting, state flow & serialization ──────────────────────────────

    @Test
    fun initialReportHasSafeDefaults() {
        val reminder = EyeComfortBlinkReminder()
        val initial = reminder.report.value
        assertEquals(0L, initial.timestampMs)
        assertEquals(0L, initial.continuousWearingMs)
        assertEquals(0f, initial.vergenceStrainScore, 0f)
        assertNull(initial.lowBlinkRatePerMinute)
        assertFalse(initial.restActive)
        assertEquals(20 * 60_000L, initial.restDueInMs)
        assertEquals(CircadianPhase.DAYTIME, initial.circadianPhase)
        assertEquals(6500, initial.colorTemperatureKelvin)
        assertNull(initial.activeCue)
        assertFalse(initial.cuesPaused)
        assertFalse(initial.cinemaBlackoutActive)
    }

    @Test
    fun processPublishesReportToStateFlow() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0))
        val result = reminder.process(EyeComfortSample(timestampMs = 15_000L, blinkCount = 0))
        assertEquals(result, reminder.report.value)
        assertEquals(15_000L, reminder.report.value.timestampMs)
        assertEquals(EyeComfortCueKind.LOW_BLINK_RATE, reminder.report.value.activeCue?.kind)
    }

    @Test
    fun reportAndCueRoundTripThroughJson() {
        val reminder = EyeComfortBlinkReminder(
            lowBlinkConfig().copy(pauseCuesInCinemaBlackout = true),
        )
        reminder.process(
            EyeComfortSample(timestampMs = 0L, blinkCount = 0, nearestPanelDistanceMeters = 0.5f),
        )
        reminder.process(
            EyeComfortSample(timestampMs = 10_000L, blinkCount = 0, nearestPanelDistanceMeters = 0.5f),
        )
        val report = reminder.process(
            EyeComfortSample(timestampMs = 15_000L, blinkCount = 0, nearestPanelDistanceMeters = 0.5f),
        )
        assertNotNull(report.activeCue)
        assertTrue(report.accumulatedVergenceStrain > 0f)

        val json = Json.encodeToString(report)
        val decoded = Json.decodeFromString<EyeComfortReport>(json)
        assertEquals(report, decoded)
        assertEquals(report.activeCue?.kind, decoded.activeCue?.kind)
        assertTrue(json.contains("LOW_BLINK_RATE"))
        assertTrue(json.contains("activeCue"))
    }

    @Test
    fun resetClearsSessionTimersCuesAndBlackoutOverride() {
        val reminder = EyeComfortBlinkReminder(lowBlinkConfig())
        reminder.setCinemaBlackoutActive(true)
        reminder.setCinemaBlackoutOverride(true)
        reminder.process(EyeComfortSample(timestampMs = 0L, blinkCount = 0, nearestPanelDistanceMeters = 0.5f))
        reminder.process(EyeComfortSample(timestampMs = 10_000L, blinkCount = 0, nearestPanelDistanceMeters = 0.5f))
        val report = reminder.process(
            EyeComfortSample(timestampMs = 15_000L, blinkCount = 0, nearestPanelDistanceMeters = 0.5f),
        )
        assertNotNull(report.activeCue)
        assertTrue(report.continuousWearingMs > 0L)

        reminder.reset()
        val cleared = reminder.report.value
        assertEquals(0L, cleared.timestampMs)
        assertEquals(0L, cleared.continuousWearingMs)
        assertEquals(0f, cleared.vergenceStrainScore, 0f)
        assertEquals(0f, cleared.accumulatedVergenceStrain, 0f)
        assertNull(cleared.activeCue)
        assertNull(cleared.lowBlinkRatePerMinute)
        assertFalse(cleared.cinemaBlackoutActive)
        assertFalse(cleared.cinemaBlackoutOverride)
        assertFalse(cleared.cuesPaused)
        assertEquals(0, cleared.restsCompleted)
        // lowBlinkConfig uses a one-thousand-second rest interval.
        assertEquals(1_000_000L, cleared.restDueInMs)
    }
}
