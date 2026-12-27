package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 14 W14-08 coverage for [SpatialPomodoroFlowEngine]: classic 25/5/15,
 * deep focus 50/10, open-ended Flowtime, deterministic tick/clock behavior,
 * XREAL Aura lens dimming ergonomics, 20-20-20 eye-rest micro-prompts,
 * streak/interruption analytics and serializable snapshot round-trips.
 */
class SpatialPomodoroFlowEngineTest {

    private val second = 1_000L
    private val minute = 60_000L
    private val baseTime = 1_700_000_000_000L

    private class TestClock(var nowMs: Long)

    private fun engine(
        clock: TestClock = TestClock(baseTime),
        mode: PomodoroFlowMode = PomodoroFlowMode.CLASSIC_POMODORO,
        config: SpatialPomodoroConfig = SpatialPomodoroConfig(),
    ): SpatialPomodoroFlowEngine = SpatialPomodoroFlowEngine(
        initialMode = mode,
        initialConfig = config,
        clock = { clock.nowMs },
    )

    // ── Mode presets + constants ─────────────────────────────────────────────

    @Test
    fun defaultConstants_matchAuraErgonomics() {
        assertEquals(25, PomodoroFlowMode.CLASSIC_POMODORO.focusMinutes)
        assertEquals(5, PomodoroFlowMode.CLASSIC_POMODORO.shortBreakMinutes)
        assertEquals(15, PomodoroFlowMode.CLASSIC_POMODORO.longBreakMinutes)
        assertEquals(4, PomodoroFlowMode.CLASSIC_POMODORO.longBreakEvery)
        assertEquals(50, PomodoroFlowMode.DEEP_FOCUS.focusMinutes)
        assertEquals(10, PomodoroFlowMode.DEEP_FOCUS.shortBreakMinutes)
        assertEquals(25, PomodoroFlowMode.DEEP_FOCUS.longBreakMinutes)
        assertNull(PomodoroFlowMode.FLOWTIME.focusMinutes)
        assertTrue(PomodoroFlowMode.FLOWTIME.isOpenEnded)

        assertEquals(3, SpatialPomodoroFlowEngine.FOCUS_DIMMING_LEVEL)
        assertEquals(0, SpatialPomodoroFlowEngine.BREAK_DIMMING_LEVEL)
        assertEquals(20, SpatialPomodoroFlowEngine.EYE_REST_INTERVAL_MINUTES)
        assertEquals(20, SpatialPomodoroFlowEngine.EYE_REST_DURATION_SECONDS)
        assertEquals(20, SpatialPomodoroFlowEngine.EYE_REST_DISTANCE_FEET)

        val config = SpatialPomodoroConfig()
        assertEquals(3, config.focusDimmingLevel)
        assertEquals(0, config.breakDimmingLevel)
        assertEquals(20 * minute, config.eyeRestIntervalMs)
        assertEquals(20 * second, config.eyeRestDurationMs)
        assertEquals(20, config.eyeRestDistanceFeet)
        assertTrue(config.autoStartNextSprint)
    }

    @Test
    fun modeFromWire_acceptsNamesAndSerialNames() {
        assertEquals(PomodoroFlowMode.CLASSIC_POMODORO, PomodoroFlowMode.fromWire("classic_pomodoro"))
        assertEquals(PomodoroFlowMode.CLASSIC_POMODORO, PomodoroFlowMode.fromWire(" CLASSIC-POMODORO "))
        assertEquals(PomodoroFlowMode.DEEP_FOCUS, PomodoroFlowMode.fromWire("deep_focus"))
        assertEquals(PomodoroFlowMode.DEEP_FOCUS, PomodoroFlowMode.fromWire("DEEP FOCUS"))
        assertEquals(PomodoroFlowMode.FLOWTIME, PomodoroFlowMode.fromWire("flowtime"))
        assertNull(PomodoroFlowMode.fromWire(null))
        assertNull(PomodoroFlowMode.fromWire("unknown_mode"))
    }

    // ── Classic Pomodoro 25/5/15 ──────────────────────────────────────────────

    @Test
    fun classicMode_startFocusCompleteBreakCycle() {
        val clock = TestClock(baseTime)
        val e = engine(clock)

        val initial = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.IDLE, initial.phase)
        assertFalse(initial.isActive)
        assertEquals(0, initial.suggestedDimmingLevel)

        assertTrue(e.start())
        val focus = e.currentSnapshot
        assertEquals(PomodoroFlowMode.CLASSIC_POMODORO, focus.mode)
        assertEquals(PomodoroFlowPhase.FOCUS, focus.phase)
        assertEquals(0L, focus.phaseElapsedMs)
        assertEquals(25 * minute, focus.phaseTotalMs)
        assertEquals(25 * minute, focus.phaseRemainingMs)
        assertEquals(3, focus.suggestedDimmingLevel)
        assertEquals(3, e.suggestedDimmingLevel)
        assertEquals(
            listOf(SetElectrochromicDimmingCommand(level = 3, auto = false)),
            e.drainLensCommands(),
        )
        assertTrue(e.drainLensCommands().isEmpty())

        val focusDone = e.tick(25 * minute)
        assertEquals(25 * minute, focusDone.advancedMs)
        assertEquals(1, focusDone.completedSprints)
        assertEquals(0, focusDone.completedBreaks)
        assertTrue(focusDone.phaseChanged)
        assertTrue(focusDone.transitioned)

        val breakState = focusDone.snapshot
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, breakState.phase)
        assertEquals(5 * minute, breakState.phaseTotalMs)
        assertEquals(5 * minute, breakState.phaseRemainingMs)
        assertEquals(0L, breakState.phaseElapsedMs)
        assertEquals(1, breakState.completedSprints)
        assertEquals(1, breakState.focusStreak)
        assertEquals(1, breakState.bestFocusStreak)
        assertEquals(25 * minute, breakState.totalFocusMs)
        assertEquals(25, breakState.totalFocusMinutes)
        assertEquals(0, breakState.suggestedDimmingLevel)
        assertTrue(breakState.isBreakActive)
        assertFalse(breakState.isFocusActive)
        assertEquals(
            listOf(SetElectrochromicDimmingCommand(level = 0, auto = false)),
            e.drainLensCommands(),
        )

        val breakDone = e.tick(5 * minute)
        assertEquals(5 * minute, breakDone.advancedMs)
        assertEquals(0, breakDone.completedSprints)
        assertEquals(1, breakDone.completedBreaks)
        assertTrue(breakDone.phaseChanged)
        val nextFocus = breakDone.snapshot
        assertEquals(PomodoroFlowPhase.FOCUS, nextFocus.phase)
        assertEquals(25 * minute, nextFocus.phaseRemainingMs)
        assertEquals(0L, nextFocus.phaseElapsedMs)
        assertEquals(1, nextFocus.completedSprints)
        assertEquals(3, nextFocus.suggestedDimmingLevel)
        assertEquals(
            listOf(SetElectrochromicDimmingCommand(level = 3, auto = false)),
            e.drainLensCommands(),
        )
    }

    @Test
    fun classicMode_longBreakArrivesAfterFourCompletedSprints() {
        val e = engine()
        assertTrue(e.start())

        repeat(4) { index ->
            val focusDone = e.tick(25 * minute)
            assertEquals(1, focusDone.completedSprints)
            assertEquals((index + 1) * 25, focusDone.snapshot.totalFocusMinutes)
            if (index < 3) {
                assertEquals(PomodoroFlowPhase.SHORT_BREAK, focusDone.snapshot.phase)
                assertEquals(5 * minute, focusDone.snapshot.phaseRemainingMs)
                val breakDone = e.tick(5 * minute)
                assertEquals(1, breakDone.completedBreaks)
                assertEquals(PomodoroFlowPhase.FOCUS, breakDone.snapshot.phase)
            }
        }

        val longBreak = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.LONG_BREAK, longBreak.phase)
        assertEquals(15 * minute, longBreak.phaseTotalMs)
        assertEquals(15 * minute, longBreak.phaseRemainingMs)
        assertEquals(4, longBreak.completedSprints)
        assertEquals(4, longBreak.focusStreak)
        assertEquals(4, longBreak.bestFocusStreak)
        assertEquals(100, longBreak.totalFocusMinutes)
        assertEquals(0, longBreak.suggestedDimmingLevel)

        val cycleComplete = e.tick(15 * minute)
        assertEquals(1, cycleComplete.completedBreaks)
        assertEquals(PomodoroFlowPhase.FOCUS, cycleComplete.snapshot.phase)
        assertEquals(4, cycleComplete.snapshot.completedSprints)
        assertEquals(3, cycleComplete.snapshot.suggestedDimmingLevel)
    }

    // ── Deep Focus 50/10 ──────────────────────────────────────────────────────

    @Test
    fun deepFocusMode_runsFiftyTenCadenceWithLongBreak() {
        val e = engine(mode = PomodoroFlowMode.DEEP_FOCUS)
        assertTrue(e.start())
        assertEquals(PomodoroFlowPhase.FOCUS, e.currentSnapshot.phase)
        assertEquals(50 * minute, e.currentSnapshot.phaseTotalMs)
        assertEquals(3, e.currentSnapshot.suggestedDimmingLevel)

        val almost = e.tick(49 * minute)
        assertEquals(0, almost.completedSprints)
        assertEquals(PomodoroFlowPhase.FOCUS, almost.snapshot.phase)
        assertEquals(1 * minute, almost.snapshot.phaseRemainingMs)
        assertEquals(49, almost.snapshot.totalFocusMinutes)

        val done = e.tick(1 * minute)
        assertEquals(1, done.completedSprints)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, done.snapshot.phase)
        assertEquals(10 * minute, done.snapshot.phaseRemainingMs)
        assertEquals(50, done.snapshot.totalFocusMinutes)
        assertEquals(0, done.snapshot.suggestedDimmingLevel)

        val afterBreak = e.tick(10 * minute)
        assertEquals(1, afterBreak.completedBreaks)
        assertEquals(PomodoroFlowPhase.FOCUS, afterBreak.snapshot.phase)
        assertEquals(50 * minute, afterBreak.snapshot.phaseRemainingMs)

        repeat(3) { index ->
            val focusDone = e.tick(50 * minute)
            assertEquals(1, focusDone.completedSprints)
            if (index < 2) {
                assertEquals(PomodoroFlowPhase.SHORT_BREAK, focusDone.snapshot.phase)
                assertEquals(10 * minute, focusDone.snapshot.phaseRemainingMs)
                val breakDone = e.tick(10 * minute)
                assertEquals(1, breakDone.completedBreaks)
                assertEquals(PomodoroFlowPhase.FOCUS, breakDone.snapshot.phase)
            }
        }

        val longBreak = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.LONG_BREAK, longBreak.phase)
        assertEquals(25 * minute, longBreak.phaseRemainingMs)
        assertEquals(4, longBreak.completedSprints)
        assertEquals(200, longBreak.totalFocusMinutes)
    }

    // ── Open-ended Flowtime ───────────────────────────────────────────────────

    @Test
    fun flowtimeMode_countsUpUntilManualCompletionThenIdlesAfterBreak() {
        val e = engine(mode = PomodoroFlowMode.FLOWTIME)
        assertTrue(e.start())
        val started = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.FOCUS, started.phase)
        assertNull(started.phaseTotalMs)
        assertNull(started.phaseRemainingMs)
        assertEquals(3, started.suggestedDimmingLevel)

        val counted = e.tick(37 * minute)
        assertEquals(37 * minute, counted.advancedMs)
        assertEquals(0, counted.completedSprints)
        assertEquals(0, counted.completedBreaks)
        assertFalse(counted.phaseChanged)
        val midFlow = counted.snapshot
        assertEquals(PomodoroFlowPhase.FOCUS, midFlow.phase)
        assertNull(midFlow.phaseTotalMs)
        assertEquals(37 * minute, midFlow.phaseElapsedMs)
        assertEquals(37, midFlow.totalFocusMinutes)

        e.tick(8 * minute)
        assertEquals(45 * minute, e.currentSnapshot.phaseElapsedMs)
        assertEquals(45, e.currentSnapshot.totalFocusMinutes)

        assertTrue(e.completeFlowtimeSprint())
        val resting = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, resting.phase)
        assertEquals(5 * minute, resting.phaseTotalMs)
        assertEquals(1, resting.completedSprints)
        assertEquals(1, resting.focusStreak)
        assertEquals(1, resting.bestFocusStreak)
        assertEquals(45, resting.totalFocusMinutes)
        assertEquals(0, resting.suggestedDimmingLevel)

        val breakDone = e.tick(5 * minute)
        assertEquals(1, breakDone.completedBreaks)
        assertTrue(breakDone.phaseChanged)
        assertEquals(PomodoroFlowPhase.IDLE, breakDone.snapshot.phase)
        assertNull(breakDone.snapshot.phaseRemainingMs)
        assertEquals(0, breakDone.snapshot.suggestedDimmingLevel)
        assertFalse(e.completeFlowtimeSprint())

        // Flowtime restarts in flowtime mode until mode is changed.
        assertTrue(e.start())
        assertEquals(PomodoroFlowMode.FLOWTIME, e.currentSnapshot.mode)
        assertEquals(PomodoroFlowPhase.FOCUS, e.currentSnapshot.phase)
        assertEquals(0L, e.currentSnapshot.phaseElapsedMs)
    }

    @Test
    fun flowtimeCompletionRequiresNonZeroElapsedFocusAndAlternatesLongBreak() {
        val e = engine(mode = PomodoroFlowMode.FLOWTIME)
        assertTrue(e.start())
        assertFalse(e.completeFlowtimeSprint())

        repeat(4) { index ->
            if (index > 0) assertTrue(e.start())
            e.tick(10 * minute)
            assertTrue(e.completeFlowtimeSprint())
            val s = e.currentSnapshot
            assertEquals(index + 1, s.completedSprints)
            assertEquals(index + 1, s.focusStreak)
            assertEquals((index + 1) * 10, s.totalFocusMinutes)
            if (index < 3) {
                assertEquals(PomodoroFlowPhase.SHORT_BREAK, s.phase)
                assertEquals(5 * minute, s.phaseRemainingMs)
                val breakDone = e.tick(5 * minute)
                assertEquals(PomodoroFlowPhase.IDLE, breakDone.snapshot.phase)
            }
        }

        val longBreak = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.LONG_BREAK, longBreak.phase)
        assertEquals(15 * minute, longBreak.phaseRemainingMs)
        assertEquals(4, longBreak.completedSprints)
        assertEquals(40, longBreak.totalFocusMinutes)
        assertEquals(4, longBreak.bestFocusStreak)
    }

    @Test
    fun completeFlowtimeSprint_isRejectedInFixedModes() {
        val e = engine()
        assertTrue(e.start())
        e.tick(1 * minute)
        assertFalse(e.completeFlowtimeSprint())
        assertEquals(PomodoroFlowPhase.FOCUS, e.currentSnapshot.phase)
        assertEquals(0, e.currentSnapshot.completedSprints)
    }

    // ── 20-20-20 eye-rest micro-prompts ───────────────────────────────────────

    @Test
    fun eyeRestPrompt_triggersAtTwentyMinutesAndExpiresAfterTwentySeconds() {
        val clock = TestClock(baseTime)
        val e = engine(clock)
        assertTrue(e.start())

        val before = e.tick(19 * minute)
        assertEquals(0, before.eyeRestPromptsTriggered)
        assertNull(before.snapshot.activeEyeRestPrompt)
        assertEquals(19 * minute, before.snapshot.eyeRestFocusMsSinceLastPrompt)

        clock.nowMs += 1_000L
        val triggered = e.tick(1 * minute)
        assertEquals(1, triggered.eyeRestPromptsTriggered)
        val snapshot = triggered.snapshot
        assertEquals(1, snapshot.eyeRestPromptsTriggered)
        val prompt = snapshot.activeEyeRestPrompt
        assertNotNull(prompt)
        assertEquals(20, prompt!!.distanceFeet)
        assertEquals(20, prompt.durationSeconds)
        assertTrue(prompt.message.contains("20 feet"))
        assertTrue(prompt.message.contains("20 seconds"))
        assertEquals(20 * second, snapshot.eyeRestPromptRemainingMs)
        assertEquals(20 * minute, snapshot.totalFocusMs)
        assertEquals(0L, snapshot.eyeRestFocusMsSinceLastPrompt)
        assertEquals(clock.nowMs, snapshot.lastEyeRestPromptAtMs)

        val half = e.tick(10 * second)
        assertEquals(0, half.eyeRestPromptsTriggered)
        assertNotNull(half.snapshot.activeEyeRestPrompt)
        assertEquals(10 * second, half.snapshot.eyeRestPromptRemainingMs)

        val expired = e.tick(10 * second)
        assertNull(expired.snapshot.activeEyeRestPrompt)
        assertEquals(0L, expired.snapshot.eyeRestPromptRemainingMs)
        assertEquals(20 * minute + 20 * second, expired.snapshot.totalFocusMs)

        val finish = e.tick(4 * minute + 40 * second)
        assertEquals(25 * minute, finish.snapshot.totalFocusMs)
        assertEquals(1, finish.completedSprints)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, finish.snapshot.phase)
        assertNull(finish.snapshot.activeEyeRestPrompt)
        assertEquals(0L, finish.snapshot.eyeRestFocusMsSinceLastPrompt)
    }

    @Test
    fun eyeRestPrompt_firesTwiceWithinDeepFocusAndAccumulatesLeftover() {
        val e = engine(mode = PomodoroFlowMode.DEEP_FOCUS)
        assertTrue(e.start())

        val r = e.tick(45 * minute)
        assertEquals(2, r.eyeRestPromptsTriggered)
        assertEquals(2, r.snapshot.eyeRestPromptsTriggered)
        assertNull(r.snapshot.activeEyeRestPrompt)
        assertEquals(45 * minute, r.snapshot.phaseElapsedMs)
        assertEquals(5 * minute, r.snapshot.eyeRestFocusMsSinceLastPrompt)

        val done = e.tick(5 * minute)
        assertEquals(1, done.completedSprints)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, done.snapshot.phase)
        assertEquals(2, done.snapshot.eyeRestPromptsTriggered)
        assertEquals(50, done.snapshot.totalFocusMinutes)
    }

    @Test
    fun eyeRestPrompt_everyTwentyMinutesInOpenEndedFlowtime() {
        val e = engine(mode = PomodoroFlowMode.FLOWTIME)
        assertTrue(e.start())

        val r = e.tick(65 * minute)
        assertEquals(3, r.eyeRestPromptsTriggered)
        assertEquals(3, r.snapshot.eyeRestPromptsTriggered)
        assertEquals(0, r.completedSprints)
        assertEquals(PomodoroFlowPhase.FOCUS, r.snapshot.phase)
        assertEquals(65 * minute, r.snapshot.phaseElapsedMs)
        assertEquals(65, r.snapshot.totalFocusMinutes)
        assertNull(r.snapshot.activeEyeRestPrompt)
        assertEquals(5 * minute, r.snapshot.eyeRestFocusMsSinceLastPrompt)
    }

    @Test
    fun eyeRestPrompt_resetsItsIntervalAcrossBreak() {
        val e = engine()
        assertTrue(e.start())

        val first = e.tick(25 * minute)
        assertEquals(1, first.snapshot.eyeRestPromptsTriggered)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, first.snapshot.phase)
        assertEquals(0L, first.snapshot.eyeRestFocusMsSinceLastPrompt)

        e.tick(5 * minute)
        val r19 = e.tick(19 * minute)
        assertEquals(0, r19.eyeRestPromptsTriggered)
        assertNull(r19.snapshot.activeEyeRestPrompt)
        assertEquals(1, r19.snapshot.eyeRestPromptsTriggered)
        assertEquals(19 * minute, r19.snapshot.eyeRestFocusMsSinceLastPrompt)

        val r1 = e.tick(1 * minute)
        assertEquals(1, r1.eyeRestPromptsTriggered)
        assertEquals(2, r1.snapshot.eyeRestPromptsTriggered)
        assertNotNull(r1.snapshot.activeEyeRestPrompt)
    }

    @Test
    fun eyeRestPrompt_countdownFreezesWhilePaused() {
        val e = engine(mode = PomodoroFlowMode.DEEP_FOCUS)
        assertTrue(e.start())
        e.tick(20 * minute + 5 * second)
        assertEquals(15 * second, e.currentSnapshot.eyeRestPromptRemainingMs)
        assertNotNull(e.currentSnapshot.activeEyeRestPrompt)

        assertTrue(e.pause())
        val frozen = e.tick(5 * minute)
        assertEquals(0L, frozen.advancedMs)
        assertFalse(frozen.phaseChanged)
        assertEquals(PomodoroFlowPhase.PAUSED, frozen.snapshot.phase)
        assertEquals(PomodoroFlowPhase.FOCUS, frozen.snapshot.pausedFromPhase)
        assertEquals(20 * minute + 5 * second, frozen.snapshot.totalFocusMs)
        assertEquals(15 * second, frozen.snapshot.eyeRestPromptRemainingMs)
        assertNotNull(frozen.snapshot.activeEyeRestPrompt)
        assertEquals(3, frozen.snapshot.suggestedDimmingLevel)

        assertTrue(e.resume())
        val resumed = e.tick(15 * second)
        assertNull(resumed.snapshot.activeEyeRestPrompt)
        assertEquals(20 * minute + 20 * second, resumed.snapshot.totalFocusMs)
        assertEquals(PomodoroFlowPhase.FOCUS, resumed.snapshot.phase)
    }

    @Test
    fun customEyeRestConfig_isRespected() {
        val config = SpatialPomodoroConfig(
            eyeRestIntervalMs = 5 * minute,
            eyeRestDurationMs = 10 * second,
            eyeRestDistanceFeet = 10,
        )
        val e = engine(config = config)
        assertTrue(e.start())

        val r = e.tick(5 * minute)
        assertEquals(1, r.eyeRestPromptsTriggered)
        val prompt = r.snapshot.activeEyeRestPrompt
        assertNotNull(prompt)
        assertEquals(10, prompt!!.distanceFeet)
        assertEquals(10, prompt.durationSeconds)
        assertTrue(prompt.message.contains("10 feet"))
        assertTrue(prompt.message.contains("10 seconds"))
        assertEquals(10 * second, r.snapshot.eyeRestPromptRemainingMs)

        val expired = e.tick(10 * second)
        assertNull(expired.snapshot.activeEyeRestPrompt)
    }

    // ── Distraction interruptions + streaks ───────────────────────────────────

    @Test
    fun distractionInterruptions_resetStreakAndAreTrackedOnlyInFocus() {
        val clock = TestClock(baseTime)
        val e = engine(clock)
        assertFalse(e.recordDistraction("not focusing"))

        // Sprint 1 and 2 complete cleanly -> streak 2.
        assertTrue(e.start())
        e.tick(25 * minute)
        assertFalse(e.recordDistraction("ignored during break"))
        e.tick(5 * minute)
        e.tick(25 * minute)
        var s = e.currentSnapshot
        assertEquals(2, s.completedSprints)
        assertEquals(2, s.focusStreak)
        assertEquals(2, s.bestFocusStreak)
        assertEquals(0, s.distractionInterruptions)

        // Sprint 3: distraction resets current streak but not best.
        e.tick(5 * minute)
        e.tick(10 * minute)
        clock.nowMs += 5_000L
        assertTrue(e.recordDistraction("  Slack ping  "))
        s = e.currentSnapshot
        assertEquals(1, s.distractionInterruptions)
        assertEquals(0, s.focusStreak)
        assertEquals(2, s.bestFocusStreak)
        assertEquals("Slack ping", s.lastDistractionLabel)
        assertEquals(clock.nowMs, s.lastDistractionAtMs)
        assertEquals(clock.nowMs, s.updatedAtMs)

        // Empty/blank labels normalize to null on the next distraction.
        assertTrue(e.recordDistraction("   "))
        s = e.currentSnapshot
        assertEquals(2, s.distractionInterruptions)
        assertNull(s.lastDistractionLabel)

        val done = e.tick(15 * minute)
        assertEquals(1, done.completedSprints)
        assertEquals(3, done.snapshot.completedSprints)
        assertEquals(1, done.snapshot.focusStreak)
        assertEquals(2, done.snapshot.bestFocusStreak)
        assertEquals(2, done.snapshot.distractionInterruptions)
        assertEquals(75, done.snapshot.totalFocusMinutes)

        // Break distraction attempts are rejected and don't increment counter.
        assertFalse(e.recordDistraction("still break"))
        assertEquals(2, e.currentSnapshot.distractionInterruptions)
    }

    @Test
    fun distractionDuringPausedFocus_isStillRecorded() {
        val e = engine()
        assertTrue(e.start())
        e.tick(5 * minute)
        assertTrue(e.pause())
        assertTrue(e.recordDistraction("notification"))
        assertEquals(1, e.currentSnapshot.distractionInterruptions)
        assertEquals(0, e.currentSnapshot.focusStreak)
        assertEquals("notification", e.currentSnapshot.lastDistractionLabel)
        assertEquals(PomodoroFlowPhase.PAUSED, e.currentSnapshot.phase)
    }

    // ── Pause / resume / stop / tick determinism ──────────────────────────────

    @Test
    fun pauseAndResume_freezeTimersAndValidateState() {
        val e = engine()
        assertFalse(e.pause())
        assertFalse(e.resume())

        assertTrue(e.start())
        assertTrue(e.pause())
        assertEquals(PomodoroFlowPhase.PAUSED, e.currentSnapshot.phase)
        assertFalse(e.pause())
        val frozen = e.tick(10 * minute)
        assertEquals(0L, frozen.advancedMs)
        assertEquals(0L, frozen.snapshot.phaseElapsedMs)
        assertEquals(25 * minute, frozen.snapshot.phaseRemainingMs)
        assertEquals(0L, frozen.snapshot.totalFocusMs)

        assertTrue(e.resume())
        assertFalse(e.resume())
        assertEquals(PomodoroFlowPhase.FOCUS, e.currentSnapshot.phase)
        assertNull(e.currentSnapshot.pausedFromPhase)
        val half = e.tick(10 * minute)
        assertEquals(10 * minute, half.advancedMs)
        assertEquals(10 * minute, half.snapshot.phaseElapsedMs)
        assertEquals(15 * minute, half.snapshot.phaseRemainingMs)

        // Pausing during a break also freezes the break countdown.
        e.tick(15 * minute)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, e.currentSnapshot.phase)
        assertTrue(e.pause())
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, e.currentSnapshot.pausedFromPhase)
        e.tick(5 * minute)
        assertEquals(5 * minute, e.currentSnapshot.phaseRemainingMs)
        assertTrue(e.resume())
        val finishedBreak = e.tick(5 * minute)
        assertEquals(1, finishedBreak.completedBreaks)
        assertEquals(PomodoroFlowPhase.FOCUS, finishedBreak.snapshot.phase)
    }

    @Test
    fun stop_resetsSessionAndRestoresClearPassthroughWithoutWipingStats() {
        val e = engine()
        assertFalse(e.stop())

        // Complete one sprint, then stop during its break.
        assertTrue(e.start())
        e.tick(25 * minute)
        assertEquals(0, e.currentSnapshot.suggestedDimmingLevel)
        e.drainLensCommands()
        assertTrue(e.stop())
        var s = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.IDLE, s.phase)
        assertEquals(1, s.completedSprints)
        assertEquals(1, s.focusStreak)
        assertEquals(25, s.totalFocusMinutes)
        assertEquals(0, s.suggestedDimmingLevel)
        assertTrue(e.drainLensCommands().isEmpty())
        assertFalse(e.stop())

        // Start a focus sprint, hit an eye-rest prompt, then stop mid-focus.
        assertTrue(e.start())
        assertEquals(
            listOf(SetElectrochromicDimmingCommand(level = 3, auto = false)),
            e.drainLensCommands(),
        )
        e.tick(20 * minute)
        assertNotNull(e.currentSnapshot.activeEyeRestPrompt)
        assertTrue(e.stop())
        s = e.currentSnapshot
        assertEquals(PomodoroFlowPhase.IDLE, s.phase)
        assertNull(s.activeEyeRestPrompt)
        assertEquals(0L, s.eyeRestPromptRemainingMs)
        assertEquals(0, s.focusStreak)
        assertEquals(1, s.bestFocusStreak)
        assertEquals(1, s.completedSprints)
        assertEquals(45, s.totalFocusMinutes)
        assertEquals(0, s.suggestedDimmingLevel)
        assertEquals(
            listOf(SetElectrochromicDimmingCommand(level = 0, auto = false)),
            e.drainLensCommands(),
        )
    }

    @Test
    fun lensCommands_areEmittedOnlyOnLevelChangesAndConfigIsClamped() {
        val rawConfig = SpatialPomodoroConfig(
            focusDimmingLevel = 99,
            breakDimmingLevel = -5,
            eyeRestIntervalMs = 0L,
            eyeRestDurationMs = 0L,
            eyeRestDistanceFeet = 999,
        )
        val normalized = rawConfig.normalized()
        assertEquals(5, normalized.focusDimmingLevel)
        assertEquals(0, normalized.breakDimmingLevel)
        assertEquals(minute, normalized.eyeRestIntervalMs)
        assertEquals(second, normalized.eyeRestDurationMs)
        assertEquals(100, normalized.eyeRestDistanceFeet)

        val e = engine(config = rawConfig)
        assertTrue(e.start())
        assertEquals(5, e.currentSnapshot.suggestedDimmingLevel)
        assertEquals(
            listOf(SetElectrochromicDimmingCommand(level = 5, auto = false)),
            e.drainLensCommands(),
        )

        e.tick(1 * minute)
        e.pause()
        e.resume()
        assertTrue(e.drainLensCommands().isEmpty())

        // Completing focus drops the lens back to the clamped break level (0).
        val done = e.tick(24 * minute)
        assertEquals(1, done.completedSprints)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, done.snapshot.phase)
        assertEquals(0, done.snapshot.suggestedDimmingLevel)
        assertEquals(
            listOf(SetElectrochromicDimmingCommand(level = 0, auto = false)),
            e.drainLensCommands(),
        )
        // Ticking inside the break does not emit duplicate commands.
        e.tick(1 * minute)
        assertTrue(e.drainLensCommands().isEmpty())
    }

    @Test
    fun tick_ignoresZeroNegativeAndInactiveDeltas() {
        val clock = TestClock(baseTime)
        val e = engine(clock)

        val idle = e.tick(10 * minute)
        assertEquals(0L, idle.advancedMs)
        assertFalse(idle.phaseChanged)
        assertEquals(PomodoroFlowPhase.IDLE, idle.snapshot.phase)

        assertTrue(e.start())
        val zero = e.tick(0L)
        assertEquals(0L, zero.advancedMs)
        assertEquals(0L, zero.snapshot.phaseElapsedMs)

        val negative = e.tick(-5 * minute)
        assertEquals(0L, negative.advancedMs)
        assertEquals(0L, negative.snapshot.phaseElapsedMs)
        assertEquals(25 * minute, negative.snapshot.phaseRemainingMs)
        assertTrue(e.currentSnapshot.isFocusActive)
    }

    @Test
    fun tick_crossesMultiplePhasesAndStopsAtIdleWhenAutoStartDisabled() {
        val e = engine()
        assertTrue(e.start())
        val crossed = e.tick(31 * minute)
        assertEquals(31 * minute, crossed.advancedMs)
        assertEquals(1, crossed.completedSprints)
        assertEquals(1, crossed.completedBreaks)
        assertTrue(crossed.phaseChanged)
        assertEquals(PomodoroFlowPhase.FOCUS, crossed.snapshot.phase)
        assertEquals(1 * minute, crossed.snapshot.phaseElapsedMs)
        assertEquals(24 * minute, crossed.snapshot.phaseRemainingMs)
        assertEquals(26, crossed.snapshot.totalFocusMinutes)

        val manual = engine(config = SpatialPomodoroConfig(autoStartNextSprint = false))
        assertTrue(manual.start())
        val stoppedAtIdle = manual.tick(40 * minute)
        // 25m focus + 5m break = 30m consumed; remaining 10m is ignored at IDLE.
        assertEquals(30 * minute, stoppedAtIdle.advancedMs)
        assertEquals(1, stoppedAtIdle.completedSprints)
        assertEquals(1, stoppedAtIdle.completedBreaks)
        assertEquals(PomodoroFlowPhase.IDLE, stoppedAtIdle.snapshot.phase)
        assertNull(stoppedAtIdle.snapshot.phaseRemainingMs)
        assertEquals(25, stoppedAtIdle.snapshot.totalFocusMinutes)
        assertEquals(0, stoppedAtIdle.snapshot.suggestedDimmingLevel)
    }

    @Test
    fun modeSwitching_isAllowedOnlyWhileIdle() {
        val e = engine(mode = PomodoroFlowMode.CLASSIC_POMODORO)
        assertTrue(e.setMode(PomodoroFlowMode.DEEP_FOCUS))
        assertEquals(PomodoroFlowMode.DEEP_FOCUS, e.currentSnapshot.mode)
        assertTrue(e.start())
        assertFalse(e.start())
        assertFalse(e.setMode(PomodoroFlowMode.FLOWTIME))
        assertFalse(e.start(PomodoroFlowMode.FLOWTIME))
        assertEquals(PomodoroFlowMode.DEEP_FOCUS, e.currentSnapshot.mode)

        assertTrue(e.stop())
        assertTrue(e.setMode(PomodoroFlowMode.FLOWTIME))
        assertTrue(e.start())
        assertEquals(PomodoroFlowMode.FLOWTIME, e.currentSnapshot.mode)
        assertEquals(PomodoroFlowPhase.FOCUS, e.currentSnapshot.phase)
        assertNull(e.currentSnapshot.phaseRemainingMs)
    }

    @Test
    fun snapshot_computedPropertiesReflectCurrentPhase() {
        val e = engine()
        val idle = e.currentSnapshot
        assertFalse(idle.isActive)
        assertEquals(0f, idle.progressFraction, 0.0001f)
        assertEquals(0, idle.remainingSeconds)

        assertTrue(e.start())
        val start = e.currentSnapshot
        assertTrue(start.isActive)
        assertTrue(start.isFocusActive)
        assertFalse(start.isBreakActive)
        assertFalse(start.isPaused)
        assertEquals(PomodoroFlowPhase.FOCUS, start.underlyingPhase)
        assertEquals(1500, start.remainingSeconds)
        assertEquals(0f, start.progressFraction, 0.0001f)

        e.tick(5 * minute)
        val midway = e.currentSnapshot
        assertEquals(1200, midway.remainingSeconds)
        assertEquals(0.2f, midway.progressFraction, 0.0001f)

        e.pause()
        val paused = e.currentSnapshot
        assertTrue(paused.isPaused)
        assertTrue(paused.isFocusActive)
        assertEquals(PomodoroFlowPhase.FOCUS, paused.underlyingPhase)

        e.resume()
        e.tick(20 * minute)
        val breakState = e.currentSnapshot
        assertTrue(breakState.isBreakActive)
        assertFalse(breakState.isFocusActive)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, breakState.underlyingPhase)
        assertEquals(300, breakState.remainingSeconds)
        assertEquals(0f, breakState.progressFraction, 0.0001f)
    }

    // ── Serializable PomodoroSnapshot ─────────────────────────────────────────

    @Test
    fun snapshot_isSerializableAndRestoresTimerContinuation() {
        val clock = TestClock(baseTime)
        val e = engine(clock)
        assertTrue(e.start())
        e.tick(20 * minute)
        clock.nowMs += 2_000L
        assertTrue(e.recordDistraction("email"))
        val snapshot = e.currentSnapshot
        assertEquals(1, snapshot.eyeRestPromptsTriggered)
        assertNotNull(snapshot.activeEyeRestPrompt)

        // Direct serialization round-trip preserves every snapshot field.
        val direct = Json.encodeToString(PomodoroSnapshot.serializer(), snapshot)
        val decoded = Json.decodeFromString(PomodoroSnapshot.serializer(), direct)
        assertEquals(snapshot, decoded)

        val exported = e.exportSnapshotJson()
        val restoredEngine = engine(TestClock(baseTime + 123_456L))
        assertTrue(restoredEngine.importSnapshotJson(exported))
        assertEquals(snapshot, restoredEngine.currentSnapshot)

        // Restored engine continues deterministically from the saved timers.
        val continued = restoredEngine.tick(5 * minute)
        assertEquals(5 * minute, continued.advancedMs)
        // Prompt expires at 20m20s, sprint completes at 25m.
        assertNull(continued.snapshot.activeEyeRestPrompt)
        assertEquals(1, continued.completedSprints)
        assertEquals(PomodoroFlowPhase.SHORT_BREAK, continued.snapshot.phase)
        assertEquals(1, continued.snapshot.focusStreak)
        assertEquals(1, continued.snapshot.bestFocusStreak)
        assertEquals(1, continued.snapshot.distractionInterruptions)
        assertEquals(25, continued.snapshot.totalFocusMinutes)
        assertEquals(0, continued.snapshot.suggestedDimmingLevel)
        assertTrue(
            restoredEngine.drainLensCommands().any { it.level == 0 && !it.auto!! },
        )
    }

    @Test
    fun importSnapshotJson_rejectsInvalidJsonAndSanitizesDirtySnapshots() {
        val e = engine()
        assertTrue(e.start())
        val before = e.currentSnapshot
        assertFalse(e.importSnapshotJson("{ not valid json"))
        assertEquals(before, e.currentSnapshot)
        assertFalse(e.importSnapshotJson(""))
        assertEquals(before, e.currentSnapshot)

        val dirty = PomodoroSnapshot(
            mode = PomodoroFlowMode.CLASSIC_POMODORO,
            phase = PomodoroFlowPhase.PAUSED,
            pausedFromPhase = null,
            phaseElapsedMs = -10L,
            phaseTotalMs = -5L,
            phaseRemainingMs = -20L,
            completedSprints = -2,
            focusStreak = -1,
            bestFocusStreak = -3,
            totalFocusMs = -50L,
            distractionInterruptions = -1,
            eyeRestPromptsTriggered = -2,
            activeEyeRestPrompt = MicroEyeRestPrompt(),
            eyeRestPromptRemainingMs = -5L,
            eyeRestFocusMsSinceLastPrompt = -4L,
            suggestedDimmingLevel = 99,
        )
        val raw = Json.encodeToString(PomodoroSnapshot.serializer(), dirty)
        val restored = engine()
        assertTrue(restored.importSnapshotJson(raw))
        val clean = restored.currentSnapshot
        assertEquals(PomodoroFlowPhase.IDLE, clean.phase)
        assertNull(clean.pausedFromPhase)
        assertEquals(0L, clean.phaseElapsedMs)
        assertNull(clean.phaseTotalMs)
        assertNull(clean.phaseRemainingMs)
        assertEquals(0, clean.completedSprints)
        assertEquals(0, clean.focusStreak)
        assertEquals(0, clean.bestFocusStreak)
        assertEquals(0L, clean.totalFocusMs)
        assertEquals(0, clean.distractionInterruptions)
        assertEquals(0, clean.eyeRestPromptsTriggered)
        assertNull(clean.activeEyeRestPrompt)
        assertEquals(0L, clean.eyeRestPromptRemainingMs)
        assertEquals(0L, clean.eyeRestFocusMsSinceLastPrompt)
        assertEquals(5, clean.suggestedDimmingLevel)
    }
}
