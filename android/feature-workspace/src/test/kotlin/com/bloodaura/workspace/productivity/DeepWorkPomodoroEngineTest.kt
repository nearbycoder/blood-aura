package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 8 W8-08 coverage for the Deep-Work Pomodoro engine: cadence presets,
 * XR spatial automation hooks, deterministic timer lifecycle, distraction
 * shield, 20-20-20 eye-rest prompts, analytics/streaks and JSON persistence.
 */
class DeepWorkPomodoroEngineTest {

    private val minute = 60_000L
    private val day = 86_400_000L
    private val baseTime = 1_700_000_000_000L

    private class TestClock(var nowMs: Long)

    private fun clockAt(ms: Long): TestClock = TestClock(ms)

    private fun engineFor(
        clock: TestClock,
        config: PomodoroConfig = PomodoroConfig(),
    ): DeepWorkPomodoroEngine = DeepWorkPomodoroEngine(config, clock = { clock.nowMs })

    private fun advanceFocusAndBreakToLongBreak(engine: DeepWorkPomodoroEngine) {
        engine.start()
        engine.tick(25 * minute)
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        engine.tick(5 * minute)
        engine.tick(25 * minute)
    }

    // ── Cadence presets + custom durations ──────────────────────────────────

    @Test
    fun classicPreset_hasExpectedDurations() {
        val cadence = FocusCadence.fromPreset(FocusCadencePreset.CLASSIC_25_5)
        assertEquals(FocusCadencePreset.CLASSIC_25_5, cadence.preset)
        assertEquals(25, cadence.focusMinutes)
        assertEquals(5, cadence.shortBreakMinutes)
        assertEquals(15, cadence.longBreakMinutes)
        assertEquals(4, cadence.longBreakEvery)
        assertEquals(25 * minute, cadence.focusMs)
        assertEquals(5 * minute, cadence.shortBreakMs)
        assertEquals(15 * minute, cadence.longBreakMs)
    }

    @Test
    fun deepWorkPreset_hasExpectedDurations() {
        val cadence = FocusCadence.fromPreset(FocusCadencePreset.DEEP_WORK_50_10)
        assertEquals(50, cadence.focusMinutes)
        assertEquals(10, cadence.shortBreakMinutes)
        assertEquals(25, cadence.longBreakMinutes)
        assertEquals(4, cadence.longBreakEvery)
        assertEquals(50 * minute, cadence.focusMs)
        assertEquals(10 * minute, cadence.shortBreakMs)
        assertEquals(25 * minute, cadence.longBreakMs)
    }

    @Test
    fun ultraPreset_hasExpectedDurations() {
        val cadence = FocusCadence.fromPreset(FocusCadencePreset.ULTRA_90_20)
        assertEquals(90, cadence.focusMinutes)
        assertEquals(20, cadence.shortBreakMinutes)
        assertEquals(30, cadence.longBreakMinutes)
        assertEquals(3, cadence.longBreakEvery)
        assertEquals(90 * minute, cadence.focusMs)
        assertEquals(20 * minute, cadence.shortBreakMs)
        assertEquals(30 * minute, cadence.longBreakMs)
    }

    @Test
    fun sprintPreset_hasExpectedDurations() {
        val cadence = FocusCadence.fromPreset(FocusCadencePreset.SPRINT_15_3)
        assertEquals(15, cadence.focusMinutes)
        assertEquals(3, cadence.shortBreakMinutes)
        assertEquals(10, cadence.longBreakMinutes)
        assertEquals(4, cadence.longBreakEvery)
        assertEquals(15 * minute, cadence.focusMs)
        assertEquals(3 * minute, cadence.shortBreakMs)
        assertEquals(10 * minute, cadence.longBreakMs)
    }

    @Test
    fun customCadence_usesProvidedDurationsAndNormalizes() {
        val custom = FocusCadence.custom(
            focusMinutes = 45,
            shortBreakMinutes = 8,
            longBreakMinutes = 20,
            longBreakEvery = 3,
        )
        assertEquals(FocusCadencePreset.CUSTOM, custom.preset)
        assertEquals(45, custom.focusMinutes)
        assertEquals(8, custom.shortBreakMinutes)
        assertEquals(20, custom.longBreakMinutes)
        assertEquals(3, custom.longBreakEvery)

        val low = FocusCadence.custom(0, 0, 0, 0)
        assertEquals(1, low.focusMinutes)
        assertEquals(1, low.shortBreakMinutes)
        assertEquals(1, low.longBreakMinutes)
        assertEquals(1, low.longBreakEvery)

        val high = FocusCadence.custom(999, 999, 999, 99)
        assertEquals(180, high.focusMinutes)
        assertEquals(60, high.shortBreakMinutes)
        assertEquals(120, high.longBreakMinutes)
        assertEquals(12, high.longBreakEvery)
    }

    @Test
    fun presetFromWire_supportsSerialNamesAndEnumNames() {
        assertEquals(FocusCadencePreset.DEEP_WORK_50_10, FocusCadencePreset.fromWire("deep_work_50_10"))
        assertEquals(FocusCadencePreset.CLASSIC_25_5, FocusCadencePreset.fromWire("CLASSIC_25_5"))
        assertEquals(FocusCadencePreset.SPRINT_15_3, FocusCadencePreset.fromWire(" Sprint 15 3 "))
        assertNull(FocusCadencePreset.fromWire("nope"))
        assertNull(FocusCadencePreset.fromWire(null))
    }

    @Test
    fun selectPreset_whileIdleUpdatesTimerAndIsRejectedWhileRunning() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertTrue(engine.selectPreset(FocusCadencePreset.DEEP_WORK_50_10))
        assertEquals(FocusCadencePreset.DEEP_WORK_50_10, engine.state.value.cadence.preset)
        assertEquals(50 * minute, engine.state.value.remainingMs)
        assertEquals(50 * minute, engine.state.value.totalPhaseMs)

        engine.start()
        assertFalse(engine.selectPreset(FocusCadencePreset.SPRINT_15_3))
        assertEquals(FocusCadencePreset.DEEP_WORK_50_10, engine.state.value.cadence.preset)
        assertFalse(engine.setCadence(FocusCadence.custom(10, 2, 5, 2)))
    }

    @Test
    fun customCadenceInConfig_drivesLongBreakCadence() {
        val clock = clockAt(baseTime)
        val config = PomodoroConfig(cadence = FocusCadence.custom(30, 6, 18, 2))
        val engine = engineFor(clock, config)
        assertEquals(30 * minute, engine.state.value.remainingMs)

        engine.start()
        engine.tick(30 * minute)
        assertEquals(PomodoroPhase.SHORT_BREAK, engine.state.value.phase)
        assertEquals(6 * minute, engine.state.value.remainingMs)

        engine.tick(6 * minute)
        assertEquals(PomodoroPhase.FOCUS, engine.state.value.phase)
        engine.tick(30 * minute)
        assertEquals(PomodoroPhase.LONG_BREAK, engine.state.value.phase)
        assertEquals(18 * minute, engine.state.value.remainingMs)

        engine.tick(18 * minute)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
    }

    // ── Start + focus automation ────────────────────────────────────────────

    @Test
    fun start_entersFocusWithExpectedState() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertTrue(engine.start(FocusTag.WRITING))

        val state = engine.state.value
        assertEquals(PomodoroPhase.FOCUS, state.phase)
        assertTrue(state.isRunning)
        assertFalse(state.isPaused)
        assertEquals(FocusTag.WRITING, state.activeTag)
        assertEquals(25 * minute, state.remainingMs)
        assertEquals(25 * minute, state.totalPhaseMs)
        assertEquals(0L, state.extendedMs)
        assertEquals(0, state.completedFocusInCycle)
        assertEquals(baseTime, state.phaseStartedAtMs)
        assertEquals(baseTime, state.updatedAtMs)
        assertTrue(state.distractionShieldEnabled)
        assertNull(state.activeEyeRestPrompt)
    }

    @Test
    fun start_whenAlreadyRunningReturnsFalse() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertTrue(engine.start())
        engine.tick(3 * minute)
        val before = engine.state.value
        assertFalse(engine.start(FocusTag.STUDY))
        val after = engine.state.value
        assertEquals(before.remainingMs, after.remainingMs)
        assertEquals(before.activeTag, after.activeTag)
        assertFalse(engine.start())
    }

    @Test
    fun enteringFocus_emitsFocusPodCommandsDimmingShieldAndHiddenApps() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start(FocusTag.CODING)

        val state = engine.state.value
        val plan = state.lastAutomation
        assertNotNull(plan)
        plan!!
        assertEquals(PomodoroPhase.FOCUS, plan.triggerPhase)
        assertEquals(AuraMode.FOCUS_POD, plan.suggestedMode)
        assertEquals(2, plan.auraCommands.size)
        assertTrue(plan.auraCommands[0] is SwitchModeCommand)
        assertEquals(AuraMode.FOCUS_POD, (plan.auraCommands[0] as SwitchModeCommand).mode)
        assertTrue(plan.auraCommands[1] is SetElectrochromicDimmingCommand)
        assertEquals(3, (plan.auraCommands[1] as SetElectrochromicDimmingCommand).level)
        assertEquals(3, plan.dimmingLevel)
        assertTrue(plan.distractionShieldEnabled)
        assertTrue(plan.dndEnabled)
        assertEquals(PomodoroConfig.DEFAULT_BLOCKED_APP_PACKAGES.sorted(), plan.hiddenAppPackages)
        assertTrue(plan.restoredAppPackages.isEmpty())
        assertNull(plan.eyeRestPrompt)
        assertTrue(state.hiddenAppPackages.contains("com.instagram.android"))
        assertTrue(state.hiddenAppPackages.contains("com.mojang.minecraftpe"))
        assertFalse(state.hiddenAppPackages.contains("com.android.settings"))
        assertEquals(1, state.automationHistory.size)
    }

    @Test
    fun focusDimmingPreference_isHonoredByCommandAndPlan() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock, PomodoroConfig(focusDimmingLevel = 4))
        engine.start()

        val plan = engine.state.value.lastAutomation!!
        assertEquals(4, plan.dimmingLevel)
        assertEquals(4, engine.state.value.focusDimmingLevel)
        val dimming = plan.auraCommands.filterIsInstance<SetElectrochromicDimmingCommand>().single()
        assertEquals(4, dimming.level)
    }

    @Test
    fun allowlistedApps_areExcludedFromHiddenDistractionApps() {
        val clock = clockAt(baseTime)
        val config = PomodoroConfig(
            blockedAppPackages = listOf("com.instagram.android", "com.discord", "com.facebook.katana"),
            allowlistedAppPackages = listOf("com.discord"),
        )
        val engine = engineFor(clock, config)
        assertEquals(
            listOf("com.facebook.katana", "com.instagram.android"),
            config.normalized().effectiveBlockedPackages(),
        )

        engine.start()
        assertEquals(
            listOf("com.facebook.katana", "com.instagram.android"),
            engine.state.value.lastAutomation!!.hiddenAppPackages,
        )
        assertEquals(
            listOf("com.facebook.katana", "com.instagram.android"),
            engine.state.value.hiddenAppPackages,
        )
    }

    @Test
    fun distractionShieldDisabled_stillSwitchesModeAndDimsButHidesNothing() {
        val clock = clockAt(baseTime)
        val engine = engineFor(
            clock,
            PomodoroConfig(
                distractionShieldEnabled = false,
                blockedAppPackages = listOf("com.instagram.android"),
            ),
        )
        engine.start()

        val plan = engine.state.value.lastAutomation!!
        assertFalse(plan.distractionShieldEnabled)
        assertFalse(plan.dndEnabled)
        assertTrue(plan.hiddenAppPackages.isEmpty())
        assertTrue(engine.state.value.hiddenAppPackages.isEmpty())
        assertTrue(plan.auraCommands.any { it is SwitchModeCommand })
        assertTrue(plan.auraCommands.any { it is SetElectrochromicDimmingCommand })
    }

    @Test
    fun automationListener_receivesPlansAndCanUnsubscribe() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        val received = mutableListOf<SpatialAutomationPlan>()
        val remove = engine.addAutomationListener { plan -> received.add(plan) }

        engine.start()
        assertEquals(1, received.size)
        assertEquals(PomodoroPhase.FOCUS, received[0].triggerPhase)

        remove()
        engine.tick(25 * minute)
        assertEquals(1, received.size)

        val second = mutableListOf<SpatialAutomationPlan>()
        engine.addAutomationListener { plan -> second.add(plan) }
        engine.tick(5 * minute)
        assertEquals(1, second.size)
        assertEquals(PomodoroPhase.FOCUS, second[0].triggerPhase)
    }

    @Test
    fun automationListener_throwingListenerDoesNotBreakEngine() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.addAutomationListener { throw IllegalStateException("host failure") }
        val received = mutableListOf<SpatialAutomationPlan>()
        engine.addAutomationListener { plan -> received.add(plan) }

        assertTrue(engine.start())
        assertEquals(PomodoroPhase.FOCUS, engine.state.value.phase)
        assertEquals(1, received.size)
    }

    @Test
    fun setFocusDimmingLevel_updatesPreferenceAndReemitsDuringFocus() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        assertEquals(1, engine.state.value.automationHistory.size)

        assertTrue(engine.setFocusDimmingLevel(5))
        assertEquals(5, engine.state.value.focusDimmingLevel)
        assertEquals(2, engine.state.value.automationHistory.size)
        val plan = engine.state.value.lastAutomation!!
        assertEquals(5, plan.dimmingLevel)
        assertEquals(5, plan.auraCommands.filterIsInstance<SetElectrochromicDimmingCommand>().single().level)

        assertFalse(engine.setFocusDimmingLevel(-1))
        assertFalse(engine.setFocusDimmingLevel(6))
        assertEquals(5, engine.state.value.focusDimmingLevel)
    }

    @Test
    fun setFocusDimmingLevel_whileIdleDoesNotEmitAutomation() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertTrue(engine.setFocusDimmingLevel(2))
        assertEquals(2, engine.state.value.focusDimmingLevel)
        assertNull(engine.state.value.lastAutomation)
        assertTrue(engine.state.value.automationHistory.isEmpty())

        engine.start()
        assertEquals(2, engine.state.value.lastAutomation!!.dimmingLevel)
    }

    // ── Deterministic tick + phase transitions ──────────────────────────────

    @Test
    fun tick_partialAdvanceUpdatesRemainingAndProgress() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()

        val result = engine.tick(10 * minute)
        assertEquals(10 * minute, result.advancedMs)
        assertTrue(result.completedPhases.isEmpty())
        assertFalse(result.transitioned)
        assertEquals(PomodoroPhase.FOCUS, result.state.phase)
        assertEquals(15 * minute, result.state.remainingMs)
        assertEquals(0.4f, result.state.progressFraction, 0.001f)
        assertEquals(15 * 60, result.state.remainingSeconds)
        assertEquals(25 * 60, result.state.totalSeconds)
    }

    @Test
    fun tick_progressAndRemainingSecondsRoundUp() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(1_500L)
        val state = engine.state.value
        assertEquals(25 * minute - 1_500L, state.remainingMs)
        assertEquals(1499, state.remainingSeconds)
        assertEquals(1500, state.totalSeconds)
        assertEquals(0.001f, state.progressFraction, 0.0001f)
    }

    @Test
    fun tick_completingFocus_entersShortBreakWithEyeRestAndClearPassthrough() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start(FocusTag.CODING)

        val result = engine.tick(25 * minute)
        assertEquals(listOf(PomodoroPhase.FOCUS), result.completedPhases)
        assertEquals(25 * minute, result.advancedMs)

        val state = engine.state.value
        assertEquals(PomodoroPhase.SHORT_BREAK, state.phase)
        assertTrue(state.isBreakActive)
        assertEquals(5 * minute, state.remainingMs)
        assertEquals(5 * minute, state.totalPhaseMs)
        assertEquals(1, state.completedFocusInCycle)
        assertEquals(PomodoroPhase.FOCUS, state.lastCompletedPhase)
        assertFalse(state.distractionShieldEnabled)
        assertTrue(state.hiddenAppPackages.isEmpty())

        val prompt = state.activeEyeRestPrompt
        assertNotNull(prompt)
        prompt!!
        assertEquals("Look 20 feet away for 20 seconds to relax your eyes!", prompt.message)
        assertEquals(20, prompt.distanceFeet)
        assertEquals(20, prompt.durationSeconds)
        assertEquals(prompt.message, state.eyeRestPromptText)

        val plan = state.lastAutomation!!
        assertEquals(PomodoroPhase.SHORT_BREAK, plan.triggerPhase)
        assertEquals(listOf(SetElectrochromicDimmingCommand(level = 0)), plan.auraCommands)
        assertEquals(0, plan.dimmingLevel)
        assertFalse(plan.distractionShieldEnabled)
        assertTrue(plan.hiddenAppPackages.isEmpty())
        assertEquals(PomodoroConfig.DEFAULT_BLOCKED_APP_PACKAGES.sorted(), plan.restoredAppPackages)
        assertEquals(prompt, plan.eyeRestPrompt)

        val analytics = state.analytics
        assertEquals(25, analytics.totalFocusMinutes)
        assertEquals(25, analytics.todayFocusMinutes)
        assertEquals(1, analytics.completedFocusSessions)
        assertEquals(1, analytics.currentStreakDays)
        assertEquals(1, analytics.eyeRestPromptCount)
        assertEquals(0, analytics.breaksCompleted)
    }

    @Test
    fun tick_overflowCarriesIntoFollowingBreak() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()

        val result = engine.tick(27 * minute)
        assertEquals(listOf(PomodoroPhase.FOCUS), result.completedPhases)
        assertEquals(27 * minute, result.advancedMs)
        assertEquals(PomodoroPhase.SHORT_BREAK, result.state.phase)
        assertEquals(3 * minute, result.state.remainingMs)
    }

    @Test
    fun tick_shortBreakCompletionAutoStartsNextFocusWithAutomation() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        assertEquals(2, engine.state.value.automationHistory.size)

        val result = engine.tick(5 * minute)
        assertEquals(listOf(PomodoroPhase.SHORT_BREAK), result.completedPhases)
        val state = result.state
        assertEquals(PomodoroPhase.FOCUS, state.phase)
        assertEquals(25 * minute, state.remainingMs)
        assertEquals(1, state.completedFocusInCycle)
        assertNull(state.activeEyeRestPrompt)
        assertTrue(state.distractionShieldEnabled)
        assertEquals(PomodoroConfig.DEFAULT_BLOCKED_APP_PACKAGES.sorted(), state.hiddenAppPackages)
        assertEquals(3, state.automationHistory.size)
        assertEquals(PomodoroPhase.FOCUS, state.lastAutomation!!.triggerPhase)
        assertEquals(AuraMode.FOCUS_POD, state.lastAutomation!!.suggestedMode)
        assertEquals(1, state.analytics.completedFocusSessions)
        assertEquals(1, state.analytics.breaksCompleted)
        assertEquals(1, state.analytics.eyeRestPromptCount)
    }

    @Test
    fun tick_longBreakEveryFourthFocusAndCompletesCycle() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        engine.tick(5 * minute)

        assertEquals(3, engine.state.value.completedFocusInCycle)
        engine.tick(25 * minute)
        val longBreak = engine.state.value
        assertEquals(PomodoroPhase.LONG_BREAK, longBreak.phase)
        assertEquals(15 * minute, longBreak.remainingMs)
        assertEquals(4, longBreak.completedFocusInCycle)

        val done = engine.tick(15 * minute)
        assertEquals(listOf(PomodoroPhase.LONG_BREAK), done.completedPhases)
        val completed = engine.state.value
        assertEquals(PomodoroPhase.COMPLETED, completed.phase)
        assertFalse(completed.isActive)
        assertEquals(0L, completed.remainingMs)
        assertEquals(PomodoroPhase.LONG_BREAK, completed.lastCompletedPhase)
        assertEquals(4, completed.analytics.completedFocusSessions)
        assertEquals(4, completed.analytics.breaksCompleted)
        assertEquals(4, completed.analytics.eyeRestPromptCount)
        assertFalse(completed.distractionShieldEnabled)
        assertNull(completed.activeEyeRestPrompt)
        assertEquals(PomodoroPhase.COMPLETED, completed.lastAutomation!!.triggerPhase)
        assertEquals(listOf(SetElectrochromicDimmingCommand(level = 0)), completed.lastAutomation!!.auraCommands)
    }

    @Test
    fun tick_hugeElapsedRunsThroughWholeClassicCycleAndStopsAtCompleted() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        val result = engine.tick(300 * minute)
        assertEquals(
            listOf(
                PomodoroPhase.FOCUS,
                PomodoroPhase.SHORT_BREAK,
                PomodoroPhase.FOCUS,
                PomodoroPhase.SHORT_BREAK,
                PomodoroPhase.FOCUS,
                PomodoroPhase.SHORT_BREAK,
                PomodoroPhase.FOCUS,
                PomodoroPhase.LONG_BREAK,
            ),
            result.completedPhases,
        )
        assertEquals(130 * minute, result.advancedMs)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
        assertEquals(100, engine.state.value.analytics.totalFocusMinutes)
    }

    @Test
    fun deepWorkPreset_ticksFiftyAndTenWithLongBreakAfterFour() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock, PomodoroConfig(cadence = FocusCadence.fromPreset(FocusCadencePreset.DEEP_WORK_50_10)))
        engine.start()
        engine.tick(50 * minute)
        assertEquals(PomodoroPhase.SHORT_BREAK, engine.state.value.phase)
        assertEquals(10 * minute, engine.state.value.remainingMs)
        engine.tick(10 * minute)
        assertEquals(PomodoroPhase.FOCUS, engine.state.value.phase)
        engine.tick(50 * minute)
        engine.tick(10 * minute)
        engine.tick(50 * minute)
        engine.tick(10 * minute)
        engine.tick(50 * minute)
        assertEquals(PomodoroPhase.LONG_BREAK, engine.state.value.phase)
        assertEquals(25 * minute, engine.state.value.remainingMs)
        engine.tick(25 * minute)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
        assertEquals(200, engine.state.value.analytics.totalFocusMinutes)
    }

    @Test
    fun tick_whenIdleIsNoOp() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        val result = engine.tick(10 * minute)
        assertEquals(0L, result.advancedMs)
        assertTrue(result.completedPhases.isEmpty())
        assertEquals(PomodoroPhase.IDLE, engine.state.value.phase)
        assertEquals(25 * minute, engine.state.value.remainingMs)
    }

    @Test
    fun tick_whilePausedIsNoOp() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(5 * minute)
        assertTrue(engine.pause())
        val result = engine.tick(10 * minute)
        assertEquals(0L, result.advancedMs)
        assertTrue(result.completedPhases.isEmpty())
        assertEquals(PomodoroPhase.PAUSED, engine.state.value.phase)
        assertEquals(20 * minute, engine.state.value.remainingMs)
    }

    @Test
    fun tick_nonPositiveElapsedIsNoOp() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        val zero = engine.tick(0L)
        val negative = engine.tick(-5 * minute)
        assertEquals(0L, zero.advancedMs)
        assertEquals(0L, negative.advancedMs)
        assertTrue(zero.completedPhases.isEmpty())
        assertEquals(25 * minute, engine.state.value.remainingMs)
    }

    @Test
    fun tick_afterCompletedIsNoOp() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(135 * minute)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
        val result = engine.tick(10 * minute)
        assertEquals(0L, result.advancedMs)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
    }

    // ── Pause / resume ──────────────────────────────────────────────────────

    @Test
    fun pauseFocus_preservesRemainingAndMarksPaused() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(5 * minute)
        assertTrue(engine.pause())

        val state = engine.state.value
        assertEquals(PomodoroPhase.PAUSED, state.phase)
        assertTrue(state.isPaused)
        assertFalse(state.isRunning)
        assertEquals(PomodoroPhase.FOCUS, state.pausedFromPhase)
        assertEquals(PomodoroPhase.FOCUS, state.underlyingPhase)
        assertTrue(state.isFocusActive)
        assertEquals(20 * minute, state.remainingMs)
        assertFalse(engine.pause())
    }

    @Test
    fun pause_whenIdleOrCompletedReturnsFalse() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertFalse(engine.pause())
        engine.start()
        engine.tick(135 * minute)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
        assertFalse(engine.pause())
    }

    @Test
    fun resume_restoresFocusRemainingAndReemitsFocusAutomation() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(5 * minute)
        assertTrue(engine.pause())
        val historyBefore = engine.state.value.automationHistory.size

        assertTrue(engine.resume())
        val state = engine.state.value
        assertEquals(PomodoroPhase.FOCUS, state.phase)
        assertNull(state.pausedFromPhase)
        assertEquals(20 * minute, state.remainingMs)
        assertEquals(historyBefore + 1, state.automationHistory.size)
        assertEquals(PomodoroPhase.FOCUS, state.lastAutomation!!.triggerPhase)
        assertTrue(state.distractionShieldEnabled)
        assertEquals(PomodoroConfig.DEFAULT_BLOCKED_APP_PACKAGES.sorted(), state.hiddenAppPackages)
        assertFalse(engine.resume())
    }

    @Test
    fun pauseResumeBreak_preservesEyeRestPromptWithoutDoubleCounting() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        val promptBefore = engine.state.value.activeEyeRestPrompt
        assertNotNull(promptBefore)

        assertTrue(engine.pause())
        assertEquals(PomodoroPhase.PAUSED, engine.state.value.phase)
        assertEquals(PomodoroPhase.SHORT_BREAK, engine.state.value.pausedFromPhase)
        assertTrue(engine.state.value.isBreakActive)
        assertEquals(promptBefore, engine.state.value.activeEyeRestPrompt)
        engine.tick(2 * minute)
        assertEquals(5 * minute, engine.state.value.remainingMs)

        assertTrue(engine.resume())
        val state = engine.state.value
        assertEquals(PomodoroPhase.SHORT_BREAK, state.phase)
        assertEquals(5 * minute, state.remainingMs)
        assertEquals(promptBefore, state.activeEyeRestPrompt)
        assertEquals(PomodoroPhase.SHORT_BREAK, state.lastAutomation!!.triggerPhase)
        assertEquals(1, state.analytics.eyeRestPromptCount)
    }

    // ── extendFocus ─────────────────────────────────────────────────────────

    @Test
    fun extendFocus_addsMinutesToRemainingTotalAndCompletionCredit() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        assertTrue(engine.extendFocus(10))

        var state = engine.state.value
        assertEquals(35 * minute, state.remainingMs)
        assertEquals(35 * minute, state.totalPhaseMs)
        assertEquals(10 * minute, state.extendedMs)

        engine.tick(34 * minute)
        assertEquals(PomodoroPhase.FOCUS, engine.state.value.phase)
        assertEquals(1 * minute, engine.state.value.remainingMs)
        engine.tick(1 * minute)
        state = engine.state.value
        assertEquals(PomodoroPhase.SHORT_BREAK, state.phase)
        assertEquals(35, state.analytics.totalFocusMinutes)
        val session = state.analytics.recentSessions.single()
        assertEquals(35 * minute, session.focusMs)
        assertEquals(10 * minute, session.extendedMs)
        assertEquals(35, session.focusMinutes)
    }

    @Test
    fun extendFocus_repeatedExtensionsAccumulate() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        assertTrue(engine.extendFocus(5))
        assertTrue(engine.extendFocus(15))
        val state = engine.state.value
        assertEquals(45 * minute, state.remainingMs)
        assertEquals(45 * minute, state.totalPhaseMs)
        assertEquals(20 * minute, state.extendedMs)
    }

    @Test
    fun extendFocus_invalidMinutesRejected() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        assertFalse(engine.extendFocus(0))
        assertFalse(engine.extendFocus(-5))
        assertFalse(engine.extendFocus(241))
        assertEquals(25 * minute, engine.state.value.remainingMs)
        assertEquals(0L, engine.state.value.extendedMs)
    }

    @Test
    fun extendFocus_outsideFocusRejected() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertFalse(engine.extendFocus(5))
        engine.start()
        engine.tick(25 * minute)
        assertEquals(PomodoroPhase.SHORT_BREAK, engine.state.value.phase)
        assertFalse(engine.extendFocus(5))
        assertEquals(5 * minute, engine.state.value.remainingMs)
    }

    @Test
    fun extendFocus_whilePausedFocusAddsTime() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        assertTrue(engine.pause())
        assertTrue(engine.extendFocus(5))
        var state = engine.state.value
        assertEquals(PomodoroPhase.PAUSED, state.phase)
        assertEquals(30 * minute, state.remainingMs)
        assertEquals(30 * minute, state.totalPhaseMs)
        assertEquals(5 * minute, state.extendedMs)
        assertTrue(engine.resume())
        engine.tick(30 * minute)
        state = engine.state.value
        assertEquals(PomodoroPhase.SHORT_BREAK, state.phase)
        assertEquals(30, state.analytics.totalFocusMinutes)
    }

    // ── skipPhase ───────────────────────────────────────────────────────────

    @Test
    fun skipFocus_entersShortBreakCountsInterruptionAndRestoresApps() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start(FocusTag.CODING)
        engine.tick(10 * minute)
        assertTrue(engine.skipPhase())

        val state = engine.state.value
        assertEquals(PomodoroPhase.SHORT_BREAK, state.phase)
        assertEquals(5 * minute, state.remainingMs)
        assertEquals(0, state.completedFocusInCycle)
        assertEquals(0, state.analytics.completedFocusSessions)
        assertEquals(0L, state.analytics.totalFocusMs)
        assertEquals(1, state.analytics.interruptionCount)
        assertEquals(10 * minute, state.analytics.interruptedFocusMs)
        assertEquals(1, state.analytics.statsFor(FocusTag.CODING).interruptions)
        assertEquals(0f, state.analytics.focusVsInterruptionRatio, 0.001f)
        assertEquals(1, state.analytics.eyeRestPromptCount)
        assertEquals(PomodoroPhase.SHORT_BREAK, state.lastAutomation!!.triggerPhase)
        assertEquals(PomodoroConfig.DEFAULT_BLOCKED_APP_PACKAGES.sorted(), state.lastAutomation!!.restoredAppPackages)
        assertNotNull(state.activeEyeRestPrompt)
        assertFalse(state.distractionShieldEnabled)
        assertTrue(state.hiddenAppPackages.isEmpty())
    }

    @Test
    fun skipShortBreak_startsNextFocusWithoutAwardingBreakCompletion() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        assertTrue(engine.skipPhase())

        val state = engine.state.value
        assertEquals(PomodoroPhase.FOCUS, state.phase)
        assertEquals(25 * minute, state.remainingMs)
        assertEquals(PomodoroPhase.FOCUS, state.lastAutomation!!.triggerPhase)
        assertEquals(1, state.analytics.completedFocusSessions)
        assertEquals(0, state.analytics.breaksCompleted)
        assertNull(state.activeEyeRestPrompt)
        assertTrue(state.distractionShieldEnabled)
    }

    @Test
    fun skipLongBreak_completesSession() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        advanceFocusAndBreakToLongBreak(engine)
        assertEquals(PomodoroPhase.LONG_BREAK, engine.state.value.phase)
        assertEquals(3, engine.state.value.analytics.breaksCompleted)

        assertTrue(engine.skipPhase())
        val state = engine.state.value
        assertEquals(PomodoroPhase.COMPLETED, state.phase)
        assertEquals(3, state.analytics.breaksCompleted)
        assertEquals(4, state.analytics.completedFocusSessions)
        assertEquals(PomodoroPhase.COMPLETED, state.lastAutomation!!.triggerPhase)
        assertFalse(state.distractionShieldEnabled)
    }

    @Test
    fun skipPhase_whenIdleOrCompletedReturnsFalse() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertFalse(engine.skipPhase())
        engine.start()
        engine.tick(135 * minute)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
        assertFalse(engine.skipPhase())
    }

    @Test
    fun skipPhase_whilePausedFocusSkipsToBreak() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(3 * minute)
        assertTrue(engine.pause())
        assertTrue(engine.skipPhase())

        val state = engine.state.value
        assertEquals(PomodoroPhase.SHORT_BREAK, state.phase)
        assertNull(state.pausedFromPhase)
        assertEquals(1, state.analytics.interruptionCount)
        assertEquals(3 * minute, state.analytics.interruptedFocusMs)
        assertNotNull(state.activeEyeRestPrompt)
    }

    // ── abort ───────────────────────────────────────────────────────────────

    @Test
    fun abortFocus_recordsInterruptionRestoresAppsAndResetsToIdle() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start(FocusTag.DESIGN)
        engine.tick(10 * minute)
        assertTrue(engine.abort("meeting"))

        val state = engine.state.value
        assertEquals(PomodoroPhase.IDLE, state.phase)
        assertNull(state.pausedFromPhase)
        assertEquals(25 * minute, state.remainingMs)
        assertEquals(25 * minute, state.totalPhaseMs)
        assertEquals("meeting", state.lastAbortReason)
        assertEquals(0, state.completedFocusInCycle)
        assertFalse(state.distractionShieldEnabled)
        assertTrue(state.hiddenAppPackages.isEmpty())
        assertNull(state.activeEyeRestPrompt)

        val analytics = state.analytics
        assertEquals(1, analytics.interruptionCount)
        assertEquals(10 * minute, analytics.interruptedFocusMs)
        assertEquals(1, analytics.statsFor(FocusTag.DESIGN).interruptions)
        assertEquals(0, analytics.completedFocusSessions)
        assertEquals(0L, analytics.totalFocusMs)

        val plan = state.lastAutomation!!
        assertEquals(PomodoroPhase.IDLE, plan.triggerPhase)
        assertEquals(listOf(SetElectrochromicDimmingCommand(level = 0)), plan.auraCommands)
        assertEquals(0, plan.dimmingLevel)
        assertFalse(plan.distractionShieldEnabled)
        assertEquals(PomodoroConfig.DEFAULT_BLOCKED_APP_PACKAGES.sorted(), plan.restoredAppPackages)
        assertEquals(0, engine.state.value.lastAutomation!!.hiddenAppPackages.size)
    }

    @Test
    fun abortBreak_doesNotCountFocusInterruption() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        assertTrue(engine.abort("done"))

        val state = engine.state.value
        assertEquals(PomodoroPhase.IDLE, state.phase)
        assertEquals(0, state.analytics.interruptionCount)
        assertEquals(0L, state.analytics.interruptedFocusMs)
        assertEquals(1, state.analytics.completedFocusSessions)
        assertEquals("done", state.lastAbortReason)
        assertFalse(state.distractionShieldEnabled)
        assertTrue(state.hiddenAppPackages.isEmpty())
        assertEquals(PomodoroPhase.IDLE, state.lastAutomation!!.triggerPhase)
    }

    @Test
    fun abortPausedFocus_recordsInterruption() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(4 * minute)
        assertTrue(engine.pause())
        assertTrue(engine.abort())

        val state = engine.state.value
        assertEquals(PomodoroPhase.IDLE, state.phase)
        assertEquals(1, state.analytics.interruptionCount)
        assertEquals(4 * minute, state.analytics.interruptedFocusMs)
        assertEquals("user_abort", state.lastAbortReason)
    }

    @Test
    fun abort_whenIdleOrCompletedReturnsFalse() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertFalse(engine.abort("nope"))
        engine.start()
        engine.tick(135 * minute)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
        assertFalse(engine.abort("late"))
    }

    @Test
    fun abort_withBlankReasonFallsBackToDefaultLabel() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        assertTrue(engine.abort("   "))
        assertEquals("aborted", engine.state.value.lastAbortReason)
    }

    @Test
    fun start_afterCompletedStartsFreshCycleButKeepsAnalytics() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(135 * minute)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
        assertEquals(100, engine.state.value.analytics.totalFocusMinutes)

        clock.nowMs = baseTime + 1_000L
        assertTrue(engine.start(FocusTag.STUDY))
        val state = engine.state.value
        assertEquals(PomodoroPhase.FOCUS, state.phase)
        assertEquals(FocusTag.STUDY, state.activeTag)
        assertEquals(0, state.completedFocusInCycle)
        assertEquals(baseTime + 1_000L, state.phaseStartedAtMs)
        assertNull(state.lastAbortReason)
        assertEquals(100, state.analytics.totalFocusMinutes)
        assertTrue(state.analytics.recentSessions.isNotEmpty())
    }

    // ── Analytics + streaks ─────────────────────────────────────────────────

    @Test
    fun dailyGoalProgress_tracksMinutesAndClampsAtHundredPercent() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock, PomodoroConfig(dailyGoalMinutes = 50))
        engine.start()
        engine.tick(25 * minute)
        assertEquals(50f, engine.state.value.analytics.dailyGoalProgressPercent, 0.01f)

        engine.tick(5 * minute)
        engine.tick(25 * minute)
        assertEquals(50, engine.state.value.analytics.todayFocusMinutes)
        assertEquals(100f, engine.state.value.analytics.dailyGoalProgressPercent, 0.01f)

        engine.tick(5 * minute)
        engine.tick(25 * minute)
        assertEquals(75, engine.state.value.analytics.todayFocusMinutes)
        assertEquals(100f, engine.state.value.analytics.dailyGoalProgressPercent, 0.01f)
    }

    @Test
    fun streaks_incrementOnConsecutiveDaysAndStayFlatOnSameDay() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        assertEquals(1, engine.state.value.analytics.currentStreakDays)
        assertEquals(1, engine.state.value.analytics.longestStreakDays)

        clock.nowMs += day
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        assertEquals(2, engine.state.value.analytics.currentStreakDays)
        assertEquals(2, engine.state.value.analytics.longestStreakDays)

        engine.tick(5 * minute)
        engine.tick(25 * minute)
        assertEquals(2, engine.state.value.analytics.currentStreakDays)
        assertEquals(2, engine.state.value.analytics.longestStreakDays)
        assertEquals(3, engine.state.value.analytics.completedFocusSessions)
    }

    @Test
    fun streak_resetsAfterGapButKeepsLongestStreak() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        clock.nowMs += day
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        assertEquals(2, engine.state.value.analytics.currentStreakDays)
        assertEquals(2, engine.state.value.analytics.longestStreakDays)

        clock.nowMs += 2 * day
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        assertEquals(1, engine.state.value.analytics.currentStreakDays)
        assertEquals(2, engine.state.value.analytics.longestStreakDays)
        assertEquals(3, engine.state.value.analytics.completedFocusSessions)
    }

    @Test
    fun streak_resetsToZeroWhenDayMissedDuringSync() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        assertEquals(1, engine.state.value.analytics.currentStreakDays)

        clock.nowMs += 2 * day
        engine.pause()
        assertEquals(0, engine.state.value.analytics.currentStreakDays)
        assertEquals(1, engine.state.value.analytics.longestStreakDays)
    }

    @Test
    fun todayAnalytics_resetOnNewDayWhileTotalRemains() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        assertEquals(25, engine.state.value.analytics.todayFocusMinutes)

        clock.nowMs += day
        engine.pause()
        val analytics = engine.state.value.analytics
        assertEquals(0, analytics.todayFocusMinutes)
        assertEquals(0f, analytics.dailyGoalProgressPercent, 0.01f)
        assertEquals(25, analytics.totalFocusMinutes)
        assertEquals(1, analytics.currentStreakDays)
    }

    @Test
    fun tagBreakdown_tracksCodingWritingDesignStudy() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        for (tag in listOf(FocusTag.CODING, FocusTag.WRITING, FocusTag.DESIGN, FocusTag.STUDY)) {
            engine.start(tag)
            engine.tick(25 * minute)
            engine.abort("switch")
        }

        val analytics = engine.state.value.analytics
        assertEquals(4, analytics.completedFocusSessions)
        assertEquals(100, analytics.totalFocusMinutes)
        assertEquals(
            setOf(FocusTag.CODING, FocusTag.WRITING, FocusTag.DESIGN, FocusTag.STUDY),
            analytics.tagBreakdown.keys,
        )
        for (tag in FocusTag.entries) {
            val stats = analytics.statsFor(tag)
            assertEquals(25 * minute, stats.focusMs)
            assertEquals(25, stats.focusMinutes)
            assertEquals(1, stats.completedSessions)
            assertEquals(0, stats.interruptions)
            assertEquals(25f, analytics.tagSharePercent(tag), 0.01f)
        }
        assertEquals(0, analytics.interruptionCount)
    }

    @Test
    fun tagBreakdown_freshAnalyticsIncludesAllFourZeroEntries() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        val analytics = engine.state.value.analytics
        assertEquals(FocusTag.entries.toSet(), analytics.tagBreakdown.keys)
        assertTrue(FocusTag.entries.all { analytics.statsFor(it).focusMinutes == 0 })
        assertTrue(FocusTag.entries.all { analytics.tagSharePercent(it) == 0f })
    }

    @Test
    fun focusVsInterruptionRatio_tracksSessionsVersusInterruptions() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertEquals(0f, engine.state.value.analytics.focusVsInterruptionRatio, 0.001f)

        engine.start()
        engine.tick(25 * minute)
        engine.tick(5 * minute)
        engine.tick(25 * minute)
        engine.tick(5 * minute)
        engine.tick(10 * minute)
        engine.abort("interrupted")

        val analytics = engine.state.value.analytics
        assertEquals(2, analytics.completedFocusSessions)
        assertEquals(1, analytics.interruptionCount)
        assertEquals(2f, analytics.focusVsInterruptionRatio, 0.001f)

        val cleanClock = clockAt(baseTime)
        val clean = engineFor(cleanClock)
        clean.start()
        clean.tick(25 * minute)
        assertEquals(1f, clean.state.value.analytics.focusVsInterruptionRatio, 0.001f)
    }

    @Test
    fun eyeRestAndBreakAnalytics_countPromptsAndCompletedBreaks() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        assertEquals(1, engine.state.value.analytics.eyeRestPromptCount)
        engine.tick(5 * minute)
        assertEquals(1, engine.state.value.analytics.breaksCompleted)
        engine.tick(25 * minute)
        assertEquals(2, engine.state.value.analytics.eyeRestPromptCount)
        engine.tick(5 * minute)
        assertEquals(2, engine.state.value.analytics.breaksCompleted)
        engine.tick(25 * minute)
        assertEquals(3, engine.state.value.analytics.eyeRestPromptCount)
        engine.tick(5 * minute)
        assertEquals(3, engine.state.value.analytics.breaksCompleted)
        engine.tick(25 * minute)
        assertEquals(4, engine.state.value.analytics.eyeRestPromptCount)
        engine.tick(15 * minute)
        assertEquals(4, engine.state.value.analytics.breaksCompleted)
        assertEquals(PomodoroPhase.COMPLETED, engine.state.value.phase)
    }

    @Test
    fun recentSessions_captureTagTimingAndExtension() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start(FocusTag.WRITING)
        engine.extendFocus(5)
        engine.tick(30 * minute)

        val sessions = engine.state.value.analytics.recentSessions
        assertEquals(1, sessions.size)
        val session = sessions.single()
        assertEquals(FocusTag.WRITING, session.tag)
        assertEquals(baseTime, session.startedAtMs)
        assertEquals(baseTime, session.completedAtMs)
        assertEquals(30 * minute, session.focusMs)
        assertEquals(5 * minute, session.extendedMs)
        assertEquals(30, session.focusMinutes)
        assertEquals(30, engine.state.value.analytics.totalFocusMinutes)
    }

    @Test
    fun setDailyGoalMinutes_updatesAnalyticsGoalAndValidatesRange() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock, PomodoroConfig(dailyGoalMinutes = 100))
        assertTrue(engine.setDailyGoalMinutes(25))
        assertEquals(25, engine.state.value.analytics.dailyGoalMinutes)
        assertFalse(engine.setDailyGoalMinutes(0))
        assertFalse(engine.setDailyGoalMinutes(1441))
        assertEquals(25, engine.state.value.analytics.dailyGoalMinutes)

        engine.start()
        engine.tick(25 * minute)
        assertEquals(100f, engine.state.value.analytics.dailyGoalProgressPercent, 0.01f)
    }

    // ── JSON persistence ────────────────────────────────────────────────────

    @Test
    fun analyticsJson_roundTripPreservesTotalsStreaksTagsAndSessions() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock, PomodoroConfig(dailyGoalMinutes = 60))
        engine.start(FocusTag.CODING)
        engine.tick(25 * minute)
        engine.abort("switch")

        clock.nowMs += day
        engine.start(FocusTag.WRITING)
        engine.extendFocus(5)
        engine.tick(30 * minute)
        engine.abort("switch")

        clock.nowMs += day
        engine.start(FocusTag.DESIGN)
        engine.tick(10 * minute)
        engine.abort("distracted")

        val exported = engine.exportAnalyticsJson()
        assertTrue(exported.contains("\"totalFocusMs\""))
        assertTrue(exported.contains("coding"))
        assertTrue(exported.contains("writing"))

        val restoredClock = clockAt(clock.nowMs)
        val restored = engineFor(restoredClock, PomodoroConfig(dailyGoalMinutes = 120))
        assertTrue(restored.importAnalyticsJson(exported))

        val before = engine.state.value.analytics
        val after = restored.state.value.analytics
        assertEquals(before.totalFocusMs, after.totalFocusMs)
        assertEquals(before.completedFocusSessions, after.completedFocusSessions)
        assertEquals(before.interruptionCount, after.interruptionCount)
        assertEquals(before.interruptedFocusMs, after.interruptedFocusMs)
        assertEquals(before.currentStreakDays, after.currentStreakDays)
        assertEquals(before.longestStreakDays, after.longestStreakDays)
        assertEquals(before.lastFocusDayIndex, after.lastFocusDayIndex)
        assertEquals(before.todayDayIndex, after.todayDayIndex)
        assertEquals(before.todayFocusMs, after.todayFocusMs)
        assertEquals(before.dailyGoalMinutes, after.dailyGoalMinutes)
        assertEquals(60, after.dailyGoalMinutes)
        assertEquals(before.eyeRestPromptCount, after.eyeRestPromptCount)
        assertEquals(before.breaksCompleted, after.breaksCompleted)
        assertEquals(before.tagStats, after.tagStats)
        assertEquals(before.recentSessions, after.recentSessions)
        assertEquals(55, after.totalFocusMinutes)
        assertEquals(2, after.currentStreakDays)
        assertEquals(1, after.interruptionCount)
        assertEquals(1, after.statsFor(FocusTag.DESIGN).interruptions)
    }

    @Test
    fun analyticsJson_exportEmptyAnalyticsIsValidAndImportable() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        val exported = engine.exportAnalyticsJson()
        assertTrue(exported.trim().startsWith("{"))
        assertTrue(exported.contains("\"completedFocusSessions\": 0"))

        val other = engineFor(clockAt(baseTime))
        assertTrue(other.importAnalyticsJson(exported))
        assertEquals(0, other.state.value.analytics.totalFocusMs.toInt())
        assertEquals(0, other.state.value.analytics.completedFocusSessions)
    }

    @Test
    fun importAnalyticsJson_malformedInputReturnsFalseAndKeepsState() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        engine.start()
        engine.tick(25 * minute)
        val before = engine.state.value.analytics

        assertFalse(engine.importAnalyticsJson("not json at all"))
        assertFalse(engine.importAnalyticsJson(""))
        assertFalse(engine.importAnalyticsJson("   "))
        assertEquals(before, engine.state.value.analytics)
    }

    @Test
    fun importAnalyticsJson_sanitizesOutOfRangeValuesUnknownTagsAndDayState() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        val raw = """{"totalFocusMs":-50,"completedFocusSessions":-2,"interruptionCount":-1,"interruptedFocusMs":-5,"currentStreakDays":-3,"longestStreakDays":4,"lastFocusDayIndex":100,"todayDayIndex":100,"todayFocusMs":-9,"dailyGoalMinutes":0,"eyeRestPromptCount":-1,"breaksCompleted":-2,"tagStats":{"coding":{"focusMs":-10,"completedSessions":-1,"interruptions":-2},"unknown_tag":{"focusMs":50,"completedSessions":1},"writing":{"focusMs":120000,"completedSessions":1,"interruptions":0}},"recentSessions":[{"tag":"coding","startedAtMs":10,"completedAtMs":5,"focusMs":-1,"extendedMs":-1}]}"""
        assertTrue(engine.importAnalyticsJson(raw))

        val analytics = engine.state.value.analytics
        assertEquals(0L, analytics.totalFocusMs)
        assertEquals(0, analytics.completedFocusSessions)
        assertEquals(0, analytics.interruptionCount)
        assertEquals(0L, analytics.interruptedFocusMs)
        assertEquals(0, analytics.currentStreakDays)
        assertEquals(4, analytics.longestStreakDays)
        assertEquals(0L, analytics.todayFocusMs)
        assertEquals(1, analytics.dailyGoalMinutes)
        assertEquals(0, analytics.eyeRestPromptCount)
        assertEquals(0, analytics.breaksCompleted)
        assertEquals(120_000L, analytics.statsFor(FocusTag.WRITING).focusMs)
        assertEquals(0L, analytics.statsFor(FocusTag.CODING).focusMs)
        assertFalse(analytics.tagStats.containsKey("unknown_tag"))
        assertTrue(analytics.recentSessions.isEmpty())
        assertFalse(analytics.todayDayIndex == 100L)
    }

    // ── Config normalization + eye-rest message ─────────────────────────────

    @Test
    fun configNormalization_clampsValuesNormalizesPackagesAndPrompt() {
        val config = PomodoroConfig(
            cadence = FocusCadence.custom(0, 0, 0, 0),
            focusDimmingLevel = 9,
            blockedAppPackages = listOf(" Com.Discord ", "com.discord", "  "),
            allowlistedAppPackages = listOf(" COM.DISCORD "),
            dailyGoalMinutes = 5000,
            eyeRestPromptMessage = "   ",
        ).normalized()

        assertEquals(1, config.cadence.focusMinutes)
        assertEquals(1, config.cadence.shortBreakMinutes)
        assertEquals(1, config.cadence.longBreakMinutes)
        assertEquals(1, config.cadence.longBreakEvery)
        assertEquals(5, config.focusDimmingLevel)
        assertEquals(listOf("com.discord"), config.blockedAppPackages)
        assertEquals(listOf("com.discord"), config.allowlistedAppPackages)
        assertTrue(config.effectiveBlockedPackages().isEmpty())
        assertEquals(1440, config.dailyGoalMinutes)
        assertEquals(EyeRestPrompt.DEFAULT_MESSAGE, config.eyeRestPromptMessage)

        val low = PomodoroConfig(
            focusDimmingLevel = -4,
            dailyGoalMinutes = 0,
            eyeRestPromptMessage = "Stare far away",
        ).normalized()
        assertEquals(0, low.focusDimmingLevel)
        assertEquals(1, low.dailyGoalMinutes)
        assertEquals("Stare far away", low.eyeRestPromptMessage)
    }

    @Test
    fun engine_appliesNormalizedInitialConfig() {
        val clock = clockAt(baseTime)
        val engine = engineFor(
            clock,
            PomodoroConfig(focusDimmingLevel = 99, dailyGoalMinutes = 0),
        )
        val state = engine.state.value
        assertEquals(5, state.focusDimmingLevel)
        assertEquals(1, state.analytics.dailyGoalMinutes)
        assertEquals(25 * minute, state.remainingMs)
        assertEquals(PomodoroPhase.IDLE, state.phase)
    }

    @Test
    fun eyeRestPrompt_usesCustomConfiguredMessageOnBreak() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock, PomodoroConfig(eyeRestPromptMessage = "  Stare at the horizon!  "))
        engine.start()
        engine.tick(25 * minute)

        val prompt = engine.state.value.activeEyeRestPrompt!!
        assertEquals("Stare at the horizon!", prompt.message)
        assertEquals(20, prompt.distanceFeet)
        assertEquals(20, prompt.durationSeconds)
        assertEquals("Stare at the horizon!", engine.state.value.eyeRestPromptText)
        assertEquals("Stare at the horizon!", engine.state.value.lastAutomation!!.eyeRestPrompt!!.message)
    }

    @Test
    fun stateFlowExposesSameInstanceAndUpdatesImmediately() {
        val clock = clockAt(baseTime)
        val engine = engineFor(clock)
        assertNotNull(engine.state)
        assertTrue(engine.state.value.phase == PomodoroPhase.IDLE)
        engine.start()
        assertEquals(PomodoroPhase.FOCUS, engine.state.value.phase)
        assertEquals(engine.state.value, engine.currentState)
    }
}
