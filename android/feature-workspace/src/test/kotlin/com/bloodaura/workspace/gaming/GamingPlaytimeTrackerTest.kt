package com.bloodaura.workspace.gaming

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamingPlaytimeTrackerTest {

    private val minuteMs = 60_000L
    private val hourMs = 3_600_000L
    private val dayMs = 86_400_000L

    private class Harness(
        startNow: Long = 1_000_000L,
        initialSessions: List<PlaySessionRecord> = emptyList(),
        breakMinutes: Int = 60,
        breakEnabled: Boolean = true,
    ) {
        var now: Long = startNow
        val tracker = GamingPlaytimeTracker(
            clock = { now },
            initialSessions = initialSessions,
            initialBreakReminderMinutes = breakMinutes,
            initialBreakReminderEnabled = breakEnabled,
        )
        val state: PlaytimeTrackerState get() = tracker.state.value
    }

    private fun dayAt(day: Long, hour: Int = 12): Long = day * dayMs + hour * hourMs

    private fun record(
        sessionId: String,
        gameId: String = "game",
        title: String = gameId,
        source: GamingSource = GamingSource.ANDROID_NATIVE,
        startedAtMs: Long,
        activeDurationMs: Long,
        endedAtMs: Long = startedAtMs + activeDurationMs,
        avgFps: Float = 60f,
        p99FrameMs: Float = 16.7f,
        avgDimmingLevel: Int = 0,
        batteryDeltaPct: Int = 0,
    ) = PlaySessionRecord(
        sessionId = sessionId,
        gameId = gameId,
        title = title,
        source = source,
        startedAtMs = startedAtMs,
        endedAtMs = endedAtMs,
        activeDurationMs = activeDurationMs,
        avgFps = avgFps,
        p99FrameMs = p99FrameMs,
        avgDimmingLevel = avgDimmingLevel,
        batteryDeltaPct = batteryDeltaPct,
    )

    private fun completeSession(
        h: Harness,
        gameId: String,
        source: GamingSource = GamingSource.ANDROID_NATIVE,
        durationMs: Long,
        title: String = gameId,
        fps: Int = 120,
        frametimeMs: Float = 8.3f,
        dimming: Int = 0,
        batteryStart: Int? = null,
        batteryEnd: Int? = null,
        recordTelemetry: Boolean = true,
    ): PlaySessionRecord {
        val started = h.now
        val active = h.tracker.startSession(
            gameId = gameId,
            title = title,
            source = source,
            startedAtMs = started,
            batteryPercent = batteryStart,
        )
        assertNotNull(active)
        if (recordTelemetry) {
            h.tracker.recordFrame(
                fps = fps,
                frametimeMs = frametimeMs,
                dimmingLevel = dimming,
                atMs = started,
            )
        }
        h.now = started + durationMs
        val finished = h.tracker.finishSession(endedAtMs = h.now, batteryEndPercent = batteryEnd)
        assertNotNull(finished)
        return finished!!
    }

    private fun achievement(h: Harness, id: String): SpatialAchievement =
        h.state.achievement(id) ?: error("missing achievement $id")

    // ── Sources + initial state ─────────────────────────────────────────────

    @Test
    fun gamingSource_coversAllSixSourcesAndWireLookup() {
        assertEquals(6, GamingSource.entries.size)
        assertEquals(6, GamingSource.entries.map { it.wire }.toSet().size)
        assertTrue(GamingSource.entries.all { it.label.isNotBlank() })
        assertEquals(GamingSource.ANDROID_NATIVE, GamingSource.fromWire("android_native"))
        assertEquals(GamingSource.BLOOD_XR, GamingSource.fromWire("Blood XR"))
        assertEquals(GamingSource.BLOOD_XR, GamingSource.fromWire("blood-xr"))
        assertEquals(GamingSource.MOONLIGHT_PC, GamingSource.fromWire("moonlight_pc"))
        assertEquals(GamingSource.CLOUD_GAMING, GamingSource.fromWire("CLOUD GAMING"))
        assertEquals(GamingSource.USB_C_DP_IN, GamingSource.fromWire("USB-C DP-In"))
        assertEquals(GamingSource.RETRO_CRT, GamingSource.fromWire("retro_crt"))
        assertNull(GamingSource.fromWire("stadia"))
        assertNull(GamingSource.fromWire(null))
        assertNull(GamingSource.fromWire("   "))
    }

    @Test
    fun initialState_defaultsAreEmptyWithTwelveLockedAchievements() {
        val h = Harness()
        val state = h.state
        assertTrue(state.sessions.isEmpty())
        assertNull(state.activeSession)
        assertEquals(0L, state.global.totalActiveMs)
        assertEquals(0, state.global.sessionCount)
        assertEquals(0L, state.global.longestSessionMs)
        assertNull(state.global.favoriteSource)
        assertTrue(state.perGame.isEmpty())
        assertTrue(state.leaderboard.isEmpty())
        assertEquals(12, state.achievements.size)
        assertEquals(12, state.achievements.map { it.id }.toSet().size)
        assertEquals(0, state.unlockedAchievementCount)
        assertTrue(state.unlockedAchievements.isEmpty())
        assertTrue(state.achievements.all { it.progress == 0 && !it.unlocked && it.target > 0 })
        assertEquals(60, state.breakReminderIntervalMinutes)
        assertTrue(state.breakReminderEnabled)
        assertFalse(state.breakReminderDue)
        assertNull(state.lastBreakReminderAtMs)
        assertNull(state.lastBreakReminderDismissedAtMs)
        assertEquals(0L, state.totalPlaytimeMs)
        assertEquals(0L, state.longestSessionMs)
        assertEquals(0L, state.activePlaytimeMs)
        assertNull(state.achievement("missing"))
        assertEquals(GamingPlaytimeTracker.DEFAULT_BREAK_REMINDER_MINUTES, 60)
        assertEquals(listOf(45, 60, 90), GamingPlaytimeTracker.ALLOWED_BREAK_INTERVALS)
    }

    @Test
    fun builtInAchievements_includeAllRequiredMilestonesAndUniqueTargets() {
        val builtIns = SpatialAchievement.builtInAchievements()
        assertEquals(12, builtIns.size)
        val titles = builtIns.map { it.title }.toSet()
        assertTrue("120Hz Purist" in titles)
        assertTrue("IMAX Marathon" in titles)
        assertTrue("Zero-Hands Voice Master" in titles)
        assertTrue("Retro CRT Connoisseur" in titles)
        assertTrue("Sim Pit Ace" in titles)
        assertTrue("Couch Co-Op Host" in titles)
        assertTrue("Blood XR Explorer" in titles)
        assertTrue("Night Owl Dimming-5" in titles)
        assertTrue(builtIns.all { it.target > 0 && it.description.isNotBlank() && it.title.isNotBlank() })
        assertNotSame(builtIns.first(), SpatialAchievement.builtInAchievements().first())
    }

    private fun assertNotSame(unexpected: Any, actual: Any) {
        assertFalse(unexpected === actual)
    }

    // ── Live session lifecycle ──────────────────────────────────────────────

    @Test
    fun startSession_createsActiveSessionSnapshotWithBatteryAndReminderSchedule() {
        val h = Harness(startNow = 5_000L)
        val active = h.tracker.startSession(
            gameId = "  blood-hunt ",
            title = "  Blood Hunt ",
            source = GamingSource.BLOOD_XR,
            batteryPercent = 85,
            sessionId = "custom-id",
        )
        assertNotNull(active)
        active!!
        assertEquals("custom-id", active.sessionId)
        assertEquals("blood-hunt", active.gameId)
        assertEquals("Blood Hunt", active.title)
        assertEquals(GamingSource.BLOOD_XR, active.source)
        assertEquals(5_000L, active.startedAtMs)
        assertEquals(0L, active.activeDurationMs)
        assertFalse(active.paused)
        assertNull(active.pausedAtMs)
        assertEquals(0, active.pauseCount)
        assertEquals(85, active.batteryStartPct)
        assertEquals(0, active.frameSampleCount)
        assertEquals(0, active.remindersFired)
        assertEquals(5_000L + 60L * minuteMs, active.nextBreakReminderAtMs)
        assertTrue(active.isRunning)
        assertEquals(active, h.state.activeSession)
        assertEquals(0L, h.state.activePlaytimeMs)
        assertTrue(h.state.sessions.isEmpty())
    }

    @Test
    fun startSession_blankGameIdOrConcurrentSessionIsRejected() {
        val h = Harness()
        assertNull(h.tracker.startSession("   ", title = "Nope"))
        assertNull(h.state.activeSession)

        val first = h.tracker.startSession("game-a", title = "")
        assertNotNull(first)
        assertEquals("game-a", first!!.title)
        assertNull(h.tracker.startSession("game-b"))
        assertEquals("game-a", h.state.activeSession?.gameId)
        assertTrue(h.tracker.discardActiveSession())
        assertFalse(h.tracker.discardActiveSession())
        assertNull(h.state.activeSession)
        assertTrue(h.state.sessions.isEmpty())
    }

    @Test
    fun startSession_generatesUniqueSessionIdsForSameTimestamp() {
        val h = Harness(startNow = 2_000L)
        val ids = mutableSetOf<String>()
        repeat(5) {
            val active = h.tracker.startSession("game", startedAtMs = 2_000L)
            assertNotNull(active)
            ids += active!!.sessionId
            val finished = h.tracker.finishSession(endedAtMs = 2_000L)
            assertNotNull(finished)
        }
        assertEquals(5, ids.size)
        assertEquals(5, h.state.sessions.size)
        assertEquals(5, h.state.sessions.map { it.sessionId }.toSet().size)
    }

    @Test
    fun pauseAndResume_excludeAfkBreakFromActivePlaytime() {
        val h = Harness(startNow = 0L)
        h.tracker.startSession("game", startedAtMs = 0L)
        h.now = 10L * minuteMs
        assertTrue(h.tracker.pauseSession())
        var active = h.state.activeSession!!
        assertTrue(active.paused)
        assertEquals(10L * minuteMs, active.pausedAtMs)
        assertEquals(1, active.pauseCount)
        assertEquals(10L * minuteMs, active.activeDurationMs)
        assertNull(active.nextBreakReminderAtMs)

        h.now = 3L * hourMs
        val ticked = h.tracker.tick()
        assertEquals(10L * minuteMs, ticked.activeSession!!.activeDurationMs)
        assertTrue(ticked.activeSession!!.paused)

        assertTrue(h.tracker.resumeSession())
        active = h.state.activeSession!!
        assertFalse(active.paused)
        assertNull(active.pausedAtMs)
        assertEquals(1, active.pauseCount)
        assertEquals(10L * minuteMs, active.activeDurationMs)

        h.now = 3L * hourMs + 25L * minuteMs
        val finished = h.tracker.finishSession()!!
        assertEquals(35L * minuteMs, finished.activeDurationMs)
        assertEquals(3L * hourMs + 25L * minuteMs, finished.endedAtMs)
        assertEquals(35L * minuteMs, h.state.global.totalActiveMs)
        assertNull(h.state.activeSession)
    }

    @Test
    fun pauseAndResume_ignoreInvalidTransitions() {
        val h = Harness()
        assertFalse(h.tracker.pauseSession())
        assertFalse(h.tracker.resumeSession())
        h.tracker.startSession("game")
        assertFalse(h.tracker.resumeSession())
        assertTrue(h.tracker.pauseSession())
        assertFalse(h.tracker.pauseSession())
        assertTrue(h.tracker.resumeSession())
        assertFalse(h.tracker.resumeSession())
        assertTrue(h.tracker.pauseSession())
        assertNotNull(h.tracker.finishSession())
        assertFalse(h.tracker.pauseSession())
        assertFalse(h.tracker.resumeSession())
    }

    @Test
    fun finishSession_withPauseAndBatteryTracksActiveDurationAndDelta() {
        val h = Harness(startNow = 0L)
        h.tracker.startSession(
            gameId = "race",
            title = "   ",
            source = GamingSource.RETRO_CRT,
            startedAtMs = 0L,
            batteryPercent = 80,
        )
        h.now = 15L * minuteMs
        assertTrue(h.tracker.pauseSession())
        h.now = 2L * hourMs
        assertTrue(h.tracker.resumeSession())
        h.now = 2L * hourMs + 45L * minuteMs
        val finished = h.tracker.finishSession(batteryEndPercent = 55)!!
        assertEquals("race", finished.title)
        assertEquals(GamingSource.RETRO_CRT, finished.source)
        assertEquals(60L * minuteMs, finished.activeDurationMs)
        assertEquals(-25, finished.batteryDeltaPct)
        assertTrue(finished.endedAtMs > finished.startedAtMs)
        assertEquals(60, finished.activeMinutes)
        assertEquals(1, h.state.sessions.size)
        assertEquals(finished, h.state.sessions.single())
        assertNull(h.state.activeSession)
        assertEquals(60L * minuteMs, h.state.global.longestSessionMs)
    }

    @Test
    fun finishSession_noActiveReturnsNullAndBatteryClampsAndDefaultsToZero() {
        val h = Harness(startNow = 0L)
        assertNull(h.tracker.finishSession())

        h.tracker.startSession("g", batteryPercent = 150)
        assertEquals(100, h.state.activeSession!!.batteryStartPct)
        h.now = 5L * minuteMs
        val charged = h.tracker.finishSession(batteryEndPercent = 60)!!
        assertEquals(-40, charged.batteryDeltaPct)

        h.tracker.startSession("g2", batteryPercent = -20)
        assertEquals(0, h.state.activeSession!!.batteryStartPct)
        h.now += 5L * minuteMs
        val noEnd = h.tracker.finishSession()!!
        assertEquals(0, noEnd.batteryDeltaPct)

        h.tracker.startSession("g3", batteryPercent = 40)
        h.now += 2L * minuteMs
        val up = h.tracker.finishSession(batteryEndPercent = 100)!!
        assertEquals(60, up.batteryDeltaPct)
    }

    @Test
    fun finishSession_clampsActiveDurationToWallClockOnBackwardsClock() {
        val h = Harness(startNow = 10L * minuteMs)
        h.tracker.startSession("game", startedAtMs = 10L * minuteMs)
        // Finish earlier than start: clamped to zero wall/active duration.
        val finished = h.tracker.finishSession(endedAtMs = 5L * minuteMs)!!
        assertEquals(10L * minuteMs, finished.endedAtMs)
        assertEquals(0L, finished.activeDurationMs)
    }

    @Test
    fun discardActiveSession_dropsWithoutCreatingRecord() {
        val h = Harness(startNow = 0L)
        h.tracker.startSession("game", startedAtMs = 0L)
        h.now = 30L * minuteMs
        assertTrue(h.tracker.discardActiveSession())
        assertNull(h.state.activeSession)
        assertTrue(h.state.sessions.isEmpty())
        assertEquals(0L, h.state.global.totalActiveMs)
        assertFalse(h.tracker.discardActiveSession())
    }

    // ── Telemetry / record frame ────────────────────────────────────────────

    @Test
    fun recordFrame_updatesLiveAverageFpsP99FrametimeAndDimming() {
        val h = Harness(startNow = 0L)
        h.tracker.startSession("game", startedAtMs = 0L)
        for (i in 1..100) {
            val snapshot = h.tracker.recordFrame(
                fps = 60,
                frametimeMs = i.toFloat(),
                dimmingLevel = 4,
                atMs = 0L,
            )
            assertNotNull(snapshot)
            assertEquals(i, snapshot!!.frameSampleCount)
        }
        val live = h.state.activeSession!!
        assertEquals(60f, live.avgFps, 0.001f)
        assertEquals(99f, live.p99FrameMs, 0.001f)
        assertEquals(4, live.avgDimmingLevel)
        assertEquals(100, live.frameSampleCount)

        h.now = 10L * minuteMs
        val finished = h.tracker.finishSession()!!
        assertEquals(60f, finished.avgFps, 0.001f)
        assertEquals(99f, finished.p99FrameMs, 0.001f)
        assertEquals(4, finished.avgDimmingLevel)
        assertEquals(10L * minuteMs, finished.activeDurationMs)
    }

    @Test
    fun recordFrame_defaultFrametimeDerivedAndRoundingOfDimming() {
        val h = Harness(startNow = 0L)
        h.tracker.startSession("game", startedAtMs = 0L)
        h.tracker.recordFrame(fps = 120, dimmingLevel = 5, atMs = 0L)
        h.tracker.recordFrame(fps = 120, dimmingLevel = 6, atMs = 0L)
        val live = h.state.activeSession!!
        assertEquals(120f, live.avgFps, 0.001f)
        assertEquals(1_000f / 120f, live.p99FrameMs, 0.01f)
        assertEquals(6, live.avgDimmingLevel)
        h.now = minuteMs
        val finished = h.tracker.finishSession()!!
        assertEquals(6, finished.avgDimmingLevel)
        assertEquals(120f, finished.avgFps, 0.001f)
    }

    @Test
    fun recordFrame_sanitizesOutOfRangeValues() {
        val h = Harness(startNow = 0L)
        h.tracker.startSession("game", startedAtMs = 0L)
        val high = h.tracker.recordFrame(
            fps = 999,
            frametimeMs = Float.NaN,
            dimmingLevel = 99,
            atMs = 0L,
        )!!
        assertEquals(360f, high.avgFps, 0.001f)
        assertEquals(1_000f / 360f, high.p99FrameMs, 0.01f)
        assertEquals(10, high.avgDimmingLevel)

        val low = h.tracker.recordFrame(
            fps = -5,
            frametimeMs = -3f,
            dimmingLevel = -4,
            atMs = 0L,
        )!!
        assertEquals(180f, low.avgFps, 0.001f)
        assertEquals(1_000f / 360f, low.p99FrameMs, 0.01f)
        assertEquals(5, low.avgDimmingLevel)
    }

    @Test
    fun recordFrame_isIgnoredWhilePausedAndReturnsNullWithoutSession() {
        val h = Harness(startNow = 0L)
        assertNull(h.tracker.recordFrame(fps = 120))
        h.tracker.startSession("game", startedAtMs = 0L)
        h.tracker.recordFrame(fps = 60, frametimeMs = 16f, dimmingLevel = 2, atMs = 0L)
        h.tracker.pauseSession()
        val ignored = h.tracker.recordFrame(fps = 120, frametimeMs = 4f, dimmingLevel = 9, atMs = 0L)
        assertNotNull(ignored)
        assertEquals(1, ignored!!.frameSampleCount)
        assertEquals(60f, ignored.avgFps, 0.001f)
        assertEquals(2, ignored.avgDimmingLevel)
        assertTrue(ignored.paused)
    }

    @Test
    fun recordFrame_capsRollingFrameWindowAtSixHundredSamples() {
        val h = Harness(startNow = 0L)
        h.tracker.startSession("game", startedAtMs = 0L)
        repeat(650) { index ->
            h.tracker.recordFrame(fps = 60, frametimeMs = (index + 1).toFloat(), atMs = 0L)
        }
        val live = h.state.activeSession!!
        assertEquals(650, live.frameSampleCount)
        // Oldest 50 samples evicted, so p99 comes from the retained 51..650 window.
        assertEquals(644f, live.p99FrameMs, 0.001f)
    }

    // ── Aggregates ──────────────────────────────────────────────────────────

    @Test
    fun aggregates_globalTotalsAveragesFavoriteSourceAndBounds() {
        val now = dayAt(100L, 12)
        val sessions = listOf(
            record(
                sessionId = "a",
                gameId = "blood-hunt",
                source = GamingSource.BLOOD_XR,
                startedAtMs = now - 5L * hourMs,
                activeDurationMs = 60L * minuteMs,
                avgFps = 120f,
                p99FrameMs = 8f,
                avgDimmingLevel = 2,
                batteryDeltaPct = -10,
            ),
            record(
                sessionId = "b",
                gameId = "veinshot",
                source = GamingSource.ANDROID_NATIVE,
                startedAtMs = now - hourMs,
                activeDurationMs = 30L * minuteMs,
                avgFps = 60f,
                p99FrameMs = 16f,
                avgDimmingLevel = 6,
                batteryDeltaPct = -5,
            ),
        )
        val h = Harness(startNow = now, initialSessions = sessions)
        val global = h.state.global
        assertEquals(90L * minuteMs, global.totalActiveMs)
        assertEquals(90L, global.totalActiveMinutes)
        assertEquals(1.5f, global.totalActiveHours, 0.001f)
        assertEquals(2, global.sessionCount)
        assertEquals(60L * minuteMs, global.longestSessionMs)
        assertEquals(100f, global.averageFps, 0.01f)
        assertEquals((8f * 2f + 16f) / 3f, global.averageP99FrameMs, 0.02f)
        assertEquals((2f * 2f + 6f) / 3f, global.averageDimmingLevel, 0.02f)
        assertEquals(-15, global.totalBatteryDeltaPct)
        assertEquals(GamingSource.BLOOD_XR, global.favoriteSource)
        assertEquals(now - 5L * hourMs, global.firstPlayedAtMs)
        assertEquals(now - 30L * minuteMs, global.lastPlayedAtMs)
        assertTrue(global.hasPlaytime)
        assertNull(global.gameId)
        assertEquals("All Games", global.title)
    }

    @Test
    fun aggregates_perGameAndTopPlayedLeaderboardOrdering() {
        val now = dayAt(50L, 18)
        val sessions = listOf(
            record("a1", "game-a", "Arena", GamingSource.BLOOD_XR, now - 10L * hourMs, 30L * minuteMs, avgFps = 120f),
            record("a2", "game-a", "Arena Remaster", GamingSource.BLOOD_XR, now - 5L * hourMs, 20L * minuteMs, avgFps = 60f),
            record("b1", "game-b", "Racer", GamingSource.USB_C_DP_IN, now - 4L * hourMs, 40L * minuteMs, avgFps = 90f),
            record("c1", "game-c", "Retro", GamingSource.RETRO_CRT, now - 3L * hourMs, 10L * minuteMs),
            record("c2", "game-c", "Retro", GamingSource.RETRO_CRT, now - 2L * hourMs, 10L * minuteMs),
            record("c3", "game-c", "Retro", GamingSource.RETRO_CRT, now - hourMs, 10L * minuteMs),
        )
        val h = Harness(startNow = now, initialSessions = sessions)
        val state = h.state
        assertEquals(listOf("game-a", "game-b", "game-c"), state.leaderboard.map { it.gameId })
        assertEquals(listOf("game-a", "game-b", "game-c"), state.perGame.keys.toList())

        val gameA = state.perGame.getValue("game-a")
        assertEquals(50L * minuteMs, gameA.totalActiveMs)
        assertEquals(2, gameA.sessionCount)
        assertEquals(30L * minuteMs, gameA.longestSessionMs)
        assertEquals("Arena Remaster", gameA.title)
        assertEquals(96f, gameA.averageFps, 0.01f)
        assertEquals(GamingSource.BLOOD_XR, gameA.favoriteSource)
        // Weighted average: (120*30 + 60*20) / 50 = 96.
        assertEquals(96f, gameA.averageFps, 0.01f)

        val gameC = state.perGame.getValue("game-c")
        assertEquals(30L * minuteMs, gameC.totalActiveMs)
        assertEquals(3, gameC.sessionCount)
        assertEquals(GamingSource.RETRO_CRT, gameC.favoriteSource)
        assertEquals(120L * minuteMs, state.global.totalActiveMs)
        assertEquals(6, state.global.sessionCount)
        assertEquals(GamingSource.BLOOD_XR, state.global.favoriteSource)
    }

    @Test
    fun aggregates_leaderboardTieBreaksBySessionCountThenGameId() {
        val now = dayAt(20L, 12)
        val sessions = listOf(
            record("z1", "game-z", startedAtMs = now - 4L * hourMs, activeDurationMs = 15L * minuteMs),
            record("z2", "game-z", startedAtMs = now - 3L * hourMs, activeDurationMs = 15L * minuteMs),
            record("a1", "game-a", startedAtMs = now - 2L * hourMs, activeDurationMs = 30L * minuteMs),
            record("b1", "game-b", startedAtMs = now - hourMs, activeDurationMs = 15L * minuteMs),
            record("b2", "game-b", startedAtMs = now - 30L * minuteMs, activeDurationMs = 15L * minuteMs),
        )
        val h = Harness(startNow = now, initialSessions = sessions)
        assertEquals(listOf("game-b", "game-z", "game-a"), h.state.leaderboard.map { it.gameId })
    }

    @Test
    fun aggregates_averageFallsBackToUnweightedWhenAllDurationsAreZero() {
        val now = dayAt(10L, 12)
        val sessions = listOf(
            record("a", "g", startedAtMs = now, activeDurationMs = 0L, avgFps = 120f, p99FrameMs = 8f, avgDimmingLevel = 4),
            record("b", "g", startedAtMs = now, activeDurationMs = 0L, avgFps = 60f, p99FrameMs = 16f, avgDimmingLevel = 8),
        )
        val h = Harness(startNow = now, initialSessions = sessions)
        assertEquals(90f, h.state.global.averageFps, 0.01f)
        assertEquals(12f, h.state.global.averageP99FrameMs, 0.01f)
        assertEquals(6f, h.state.global.averageDimmingLevel, 0.01f)
    }

    @Test
    fun aggregates_dailyStreakCountsConsecutiveDaysAndAllowsYesterday() {
        val now = dayAt(100L, 12)
        val sessions = listOf(
            record("a", startedAtMs = dayAt(99L), activeDurationMs = minuteMs),
            record("b", startedAtMs = dayAt(100L), activeDurationMs = minuteMs),
        )
        val h = Harness(startNow = now, initialSessions = sessions)
        assertEquals(2, h.state.global.currentDailyStreak)
        assertEquals(2, h.state.global.longestDailyStreak)

        val yesterdayOnly = Harness(
            startNow = now,
            initialSessions = listOf(record("c", startedAtMs = dayAt(99L), activeDurationMs = minuteMs)),
        )
        assertEquals(1, yesterdayOnly.state.global.currentDailyStreak)
        assertEquals(1, yesterdayOnly.state.global.longestDailyStreak)
    }

    @Test
    fun aggregates_dailyStreakBreaksWhenGapExceedsOneDayButKeepsLongest() {
        val now = dayAt(10L, 12)
        val h = Harness(
            startNow = now,
            initialSessions = listOf(
                record("a", startedAtMs = dayAt(1L), activeDurationMs = minuteMs),
                record("b", startedAtMs = dayAt(2L), activeDurationMs = minuteMs),
                record("c", startedAtMs = dayAt(3L), activeDurationMs = minuteMs),
            ),
        )
        assertEquals(0, h.state.global.currentDailyStreak)
        assertEquals(3, h.state.global.longestDailyStreak)
    }

    @Test
    fun aggregates_weeklyStreakCountsConsecutiveWeeksAndAllowsPreviousWeek() {
        // Day 67 is a Monday (week index 10 under Monday-start weeks).
        val now = dayAt(67L, 12)
        val h = Harness(
            startNow = now,
            initialSessions = listOf(
                record("a", startedAtMs = dayAt(46L), activeDurationMs = minuteMs),
                record("b", startedAtMs = dayAt(53L), activeDurationMs = minuteMs),
                record("c", startedAtMs = dayAt(60L), activeDurationMs = minuteMs),
                record("d", startedAtMs = dayAt(67L), activeDurationMs = minuteMs),
            ),
        )
        assertEquals(4, h.state.global.currentWeeklyStreak)
        assertEquals(4, h.state.global.longestWeeklyStreak)
        assertEquals(1, h.state.global.currentDailyStreak)
        assertEquals(1, h.state.global.longestDailyStreak)

        val gap = Harness(
            startNow = now,
            initialSessions = listOf(
                record("e", startedAtMs = dayAt(4L), activeDurationMs = minuteMs),
                record("f", startedAtMs = dayAt(11L), activeDurationMs = minuteMs),
            ),
        )
        assertEquals(0, gap.state.global.currentWeeklyStreak)
        assertEquals(2, gap.state.global.longestWeeklyStreak)
    }

    @Test
    fun aggregates_sessionsAreSortedChronologicallyAndFavorMostPlayedSource() {
        val now = dayAt(30L, 12)
        val sessions = listOf(
            record("late", "g", source = GamingSource.RETRO_CRT, startedAtMs = now - hourMs, activeDurationMs = 10L * minuteMs),
            record("early", "g", source = GamingSource.RETRO_CRT, startedAtMs = now - 4L * hourMs, activeDurationMs = 20L * minuteMs),
            record("mid", "g", source = GamingSource.BLOOD_XR, startedAtMs = now - 3L * hourMs, activeDurationMs = 15L * minuteMs),
        )
        val h = Harness(startNow = now, initialSessions = sessions)
        assertEquals(listOf("early", "mid", "late"), h.state.sessions.map { it.sessionId })
        assertEquals(GamingSource.RETRO_CRT, h.state.global.favoriteSource)
        assertEquals(3, h.state.perGame.getValue("g").sessionCount)
    }

    // ── Achievements ────────────────────────────────────────────────────────

    @Test
    fun achievement_120hzPuristTracksIncrementalProgressAndEmitsOnce() = runBlocking {
        val h = Harness(startNow = 0L)
        val events = mutableListOf<AchievementUnlockedEvent>()
        val job = launch(Dispatchers.Unconfined) {
            h.tracker.achievementEvents.collect { events += it }
        }
        completeSession(h, "game-a", source = GamingSource.ANDROID_NATIVE, durationMs = 60L * minuteMs, fps = 120)
        var a = achievement(h, SpatialAchievement.ID_120HZ_PURIST)
        assertEquals(60, a.progress)
        assertEquals(120, a.target)
        assertFalse(a.unlocked)
        assertTrue(events.isEmpty())

        completeSession(h, "game-b", source = GamingSource.ANDROID_NATIVE, durationMs = 60L * minuteMs, fps = 120)
        a = achievement(h, SpatialAchievement.ID_120HZ_PURIST)
        assertTrue(a.unlocked)
        assertEquals(120, a.progress)
        assertEquals(120, a.target)
        assertNotNull(a.unlockedAtMs)
        assertEquals(1, events.size)
        val event = events.single()
        assertEquals(SpatialAchievement.ID_120HZ_PURIST, event.achievementId)
        assertEquals("120Hz Purist", event.title)
        assertEquals(120, event.progress)
        assertEquals(120, event.target)
        assertEquals(a.unlockedAtMs, event.unlockedAtMs)
        val unlockedAt = a.unlockedAtMs

        completeSession(h, "game-c", source = GamingSource.ANDROID_NATIVE, durationMs = 15L * minuteMs, fps = 120)
        a = achievement(h, SpatialAchievement.ID_120HZ_PURIST)
        assertTrue(a.unlocked)
        assertEquals(120, a.progress)
        assertEquals(unlockedAt, a.unlockedAtMs)
        assertEquals(1, events.size)
        assertEquals(1, h.state.unlockedAchievementCount)
        job.cancel()
    }

    @Test
    fun achievement_120hzPuristDoesNotCreditSub120FpsSessions() {
        val now = dayAt(10L, 12)
        val h = Harness(
            startNow = now,
            initialSessions = listOf(
                record("a", startedAtMs = now - 3L * hourMs, activeDurationMs = 100L * minuteMs, avgFps = 119.9f),
                record("b", startedAtMs = now - hourMs, activeDurationMs = 50L * minuteMs, avgFps = 120f),
            ),
        )
        val a = achievement(h, SpatialAchievement.ID_120HZ_PURIST)
        assertEquals(50, a.progress)
        assertFalse(a.unlocked)
    }

    @Test
    fun achievement_imaxMarathonUnlocksOnLongestSingleSession() {
        val h = Harness(startNow = 0L)
        completeSession(h, "g", durationMs = 179L * minuteMs)
        var a = achievement(h, SpatialAchievement.ID_IMAX_MARATHON)
        assertEquals(179, a.progress)
        assertEquals(180, a.target)
        assertFalse(a.unlocked)

        completeSession(h, "g", durationMs = 180L * minuteMs)
        a = achievement(h, SpatialAchievement.ID_IMAX_MARATHON)
        assertTrue(a.unlocked)
        assertEquals(180, a.progress)
        assertEquals("IMAX Marathon", a.title)
    }

    @Test
    fun achievement_retroCrtBloodXrAndCloudNomadAccumulateAcrossSources() {
        val h = Harness(startNow = 0L)
        completeSession(h, "retro", source = GamingSource.RETRO_CRT, durationMs = 60L * minuteMs)
        assertTrue(achievement(h, SpatialAchievement.ID_RETRO_CRT_CONNOISSEUR).unlocked)
        assertEquals(60, achievement(h, SpatialAchievement.ID_RETRO_CRT_CONNOISSEUR).progress)

        completeSession(h, "xr", source = GamingSource.BLOOD_XR, durationMs = 70L * minuteMs)
        assertFalse(achievement(h, SpatialAchievement.ID_BLOOD_XR_EXPLORER).unlocked)
        assertEquals(70, achievement(h, SpatialAchievement.ID_BLOOD_XR_EXPLORER).progress)
        completeSession(h, "xr2", source = GamingSource.BLOOD_XR, durationMs = 50L * minuteMs)
        assertTrue(achievement(h, SpatialAchievement.ID_BLOOD_XR_EXPLORER).unlocked)
        assertEquals(120, achievement(h, SpatialAchievement.ID_BLOOD_XR_EXPLORER).progress)

        completeSession(h, "cloud", source = GamingSource.CLOUD_GAMING, durationMs = 45L * minuteMs)
        assertEquals(45, achievement(h, SpatialAchievement.ID_CLOUD_NOMAD).progress)
        assertFalse(achievement(h, SpatialAchievement.ID_CLOUD_NOMAD).unlocked)
        completeSession(h, "moon", source = GamingSource.MOONLIGHT_PC, durationMs = 45L * minuteMs)
        assertTrue(achievement(h, SpatialAchievement.ID_CLOUD_NOMAD).unlocked)
        assertEquals(90, achievement(h, SpatialAchievement.ID_CLOUD_NOMAD).progress)
    }

    @Test
    fun achievement_simPitAceAndCouchCoopHostCountSourceSessions() {
        val h = Harness(startNow = 0L)
        repeat(9) {
            completeSession(h, "sim", source = GamingSource.USB_C_DP_IN, durationMs = minuteMs)
            if (it < 8) {
                assertFalse(achievement(h, SpatialAchievement.ID_SIM_PIT_ACE).unlocked)
            }
        }
        var sim = achievement(h, SpatialAchievement.ID_SIM_PIT_ACE)
        assertEquals(9, sim.progress)
        assertFalse(sim.unlocked)
        completeSession(h, "sim", source = GamingSource.USB_C_DP_IN, durationMs = minuteMs)
        sim = achievement(h, SpatialAchievement.ID_SIM_PIT_ACE)
        assertEquals(10, sim.progress)
        assertTrue(sim.unlocked)
        assertEquals("Sim Pit Ace", sim.title)

        repeat(4) {
            completeSession(h, "couch", source = GamingSource.ANDROID_NATIVE, durationMs = minuteMs)
        }
        var couch = achievement(h, SpatialAchievement.ID_COUCH_COOP_HOST)
        assertEquals(4, couch.progress)
        assertFalse(couch.unlocked)
        completeSession(h, "couch", source = GamingSource.ANDROID_NATIVE, durationMs = minuteMs)
        couch = achievement(h, SpatialAchievement.ID_COUCH_COOP_HOST)
        assertTrue(couch.unlocked)
        assertEquals(5, couch.progress)
        assertEquals("Couch Co-Op Host", couch.title)
    }

    @Test
    fun achievement_nightOwlDimming5RequiresLateNightAndDimmingLevelFive() {
        val nightDay = dayAt(20_000L, 23)
        val unlocked = Harness(
            startNow = nightDay + 2L * hourMs,
            initialSessions = listOf(
                record(
                    sessionId = "night",
                    startedAtMs = nightDay,
                    activeDurationMs = 30L * minuteMs,
                    avgDimmingLevel = 5,
                ),
            ),
        )
        val a = achievement(unlocked, SpatialAchievement.ID_NIGHT_OWL_DIMMING_5)
        assertTrue(a.unlocked)
        assertEquals(30, a.progress)
        assertEquals("Night Owl Dimming-5", a.title)

        val earlyMorning = Harness(
            startNow = dayAt(20_001L, 3),
            initialSessions = listOf(
                record(
                    sessionId = "dawn",
                    startedAtMs = dayAt(20_001L, 2),
                    activeDurationMs = 30L * minuteMs,
                    avgDimmingLevel = 6,
                ),
            ),
        )
        assertTrue(achievement(earlyMorning, SpatialAchievement.ID_NIGHT_OWL_DIMMING_5).unlocked)

        val lowDimming = Harness(
            startNow = nightDay + 2L * hourMs,
            initialSessions = listOf(
                record(
                    sessionId = "dim4",
                    startedAtMs = nightDay,
                    activeDurationMs = 30L * minuteMs,
                    avgDimmingLevel = 4,
                ),
            ),
        )
        assertEquals(0, achievement(lowDimming, SpatialAchievement.ID_NIGHT_OWL_DIMMING_5).progress)
        assertFalse(achievement(lowDimming, SpatialAchievement.ID_NIGHT_OWL_DIMMING_5).unlocked)

        val daytime = Harness(
            startNow = dayAt(20_000L, 14),
            initialSessions = listOf(
                record(
                    sessionId = "day",
                    startedAtMs = dayAt(20_000L, 13),
                    activeDurationMs = 30L * minuteMs,
                    avgDimmingLevel = 8,
                ),
            ),
        )
        assertEquals(0, achievement(daytime, SpatialAchievement.ID_NIGHT_OWL_DIMMING_5).progress)
    }

    @Test
    fun achievement_dailyDevotionUnlocksAfterSevenConsecutiveDays() {
        val now = dayAt(100L, 12)
        val sessions = (94L..100L).map { day ->
            record("d$day", startedAtMs = dayAt(day), activeDurationMs = minuteMs)
        }
        val h = Harness(startNow = now, initialSessions = sessions)
        val daily = achievement(h, SpatialAchievement.ID_DAILY_DEVOTION)
        assertTrue(daily.unlocked)
        assertEquals(7, daily.progress)
        assertEquals(7, daily.target)
        assertEquals("Daily Devotion", daily.title)
        assertFalse(achievement(h, SpatialAchievement.ID_WEEKLY_WARRIOR).unlocked)
    }

    @Test
    fun achievement_weeklyWarriorUnlocksAfterFourConsecutiveWeeks() {
        val now = dayAt(67L, 12)
        val sessions = listOf(46L, 53L, 60L, 67L).map { day ->
            record("w$day", startedAtMs = dayAt(day), activeDurationMs = minuteMs)
        }
        val h = Harness(startNow = now, initialSessions = sessions)
        val weekly = achievement(h, SpatialAchievement.ID_WEEKLY_WARRIOR)
        assertTrue(weekly.unlocked)
        assertEquals(4, weekly.progress)
        assertEquals(4, weekly.target)
        assertEquals("Weekly Warrior", weekly.title)
    }

    @Test
    fun achievement_voiceMasterAndCenturyUseSessionCountAndTotalMinutes() {
        val now = dayAt(500L, 12)
        val voiceSessions = (1..25).map { index ->
            record("v$index", startedAtMs = now - (30L - index) * minuteMs, activeDurationMs = 30_000L)
        }
        val voiceTracker = Harness(startNow = now, initialSessions = voiceSessions)
        val voice = achievement(voiceTracker, SpatialAchievement.ID_ZERO_HANDS_VOICE_MASTER)
        assertTrue(voice.unlocked)
        assertEquals(25, voice.progress)
        assertEquals(25, voice.target)
        assertEquals("Zero-Hands Voice Master", voice.title)

        val centuryTracker = Harness(
            startNow = now,
            initialSessions = listOf(
                record("long", startedAtMs = now - 6_000L * minuteMs, activeDurationMs = 6_000L * minuteMs),
                record("over", startedAtMs = now - 10L * minuteMs, activeDurationMs = 10L * minuteMs),
            ),
        )
        val century = achievement(centuryTracker, SpatialAchievement.ID_BLOOD_AURA_CENTURY)
        assertTrue(century.unlocked)
        assertEquals(6_000, century.progress)
        assertEquals(6_000, century.target)
        assertEquals("Blood Aura Century", century.title)
    }

    @Test
    fun achievement_progressFractionAndNormalizationStayInRange() {
        val partial = SpatialAchievement(
            id = "x",
            title = "X",
            description = "Desc",
            target = 10,
            progress = 4,
        )
        assertEquals(0.4f, partial.progressFraction, 0.0001f)
        assertFalse(partial.unlocked)
        val over = partial.copy(progress = 99).normalized()
        assertEquals(10, over.progress)
        assertTrue(over.unlocked)
        assertEquals(1f, over.progressFraction, 0.0001f)
        val unlockedLow = partial.copy(unlocked = true, progress = 2).normalized()
        assertTrue(unlockedLow.unlocked)
        assertEquals(10, unlockedLow.progress)
        val badTarget = partial.copy(target = 0, progress = 5).normalized()
        assertEquals(1, badTarget.target)
        assertTrue(badTarget.unlocked)
    }

    // ── Healthy break reminders ─────────────────────────────────────────────

    @Test
    fun breakReminder_firesAt45MinutesWithToastPayloadAndDismiss() = runBlocking {
        val h = Harness(startNow = 0L, breakMinutes = 45)
        val events = mutableListOf<BreakReminderEvent>()
        val job = launch(Dispatchers.Unconfined) {
            h.tracker.breakReminderEvents.collect { events += it }
        }
        h.tracker.startSession("game", title = "Blood Hunt", startedAtMs = 0L)

        h.now = 44L * minuteMs
        assertFalse(h.tracker.tick().breakReminderDue)
        assertTrue(events.isEmpty())

        h.now = 45L * minuteMs
        val due = h.tracker.tick()
        assertTrue(due.breakReminderDue)
        assertEquals(45L * minuteMs, due.lastBreakReminderAtMs)
        assertEquals(1, due.activeSession!!.remindersFired)
        assertEquals(1, events.size)
        val event = events.single()
        assertEquals("game", event.gameId)
        assertEquals("Blood Hunt", event.title)
        assertEquals(45, event.intervalMinutes)
        assertEquals(45L * minuteMs, event.activeDurationMs)
        assertEquals(5, event.recommendedBreakMinutes)
        assertEquals(45L * minuteMs, event.atMs)
        assertEquals(due.activeSession!!.sessionId, event.sessionId)

        h.now = 46L * minuteMs
        val dismissed = h.tracker.dismissBreakReminder()
        assertFalse(dismissed.breakReminderDue)
        assertEquals(46L * minuteMs, dismissed.lastBreakReminderDismissedAtMs)
        assertTrue(h.tracker.acknowledgeBreakReminder().let { !it.breakReminderDue })
        job.cancel()
    }

    @Test
    fun breakReminder_triggersFromRecordFrameAndPauseBoundaries() {
        val frameHarness = Harness(startNow = 0L, breakMinutes = 60)
        frameHarness.tracker.startSession("game", startedAtMs = 0L)
        frameHarness.now = 60L * minuteMs
        val snapshot = frameHarness.tracker.recordFrame(fps = 120, atMs = frameHarness.now)
        assertNotNull(snapshot)
        assertTrue(frameHarness.state.breakReminderDue)
        assertEquals(60L * minuteMs, frameHarness.state.lastBreakReminderAtMs)

        val pauseHarness = Harness(startNow = 0L, breakMinutes = 45)
        pauseHarness.tracker.startSession("game", startedAtMs = 0L)
        pauseHarness.now = 45L * minuteMs
        assertTrue(pauseHarness.tracker.pauseSession())
        assertTrue(pauseHarness.state.breakReminderDue)
        assertTrue(pauseHarness.state.activeSession!!.paused)
        assertEquals(45L * minuteMs, pauseHarness.state.activeSession!!.activeDurationMs)
    }

    @Test
    fun breakReminder_excludesPausedAfkTimeFromSessionAlerts() {
        val h = Harness(startNow = 0L, breakMinutes = 45)
        h.tracker.startSession("game", startedAtMs = 0L)
        h.now = 30L * minuteMs
        assertTrue(h.tracker.pauseSession())
        assertFalse(h.state.breakReminderDue)

        h.now = 5L * hourMs
        assertFalse(h.tracker.tick().breakReminderDue)
        assertTrue(h.tracker.resumeSession())

        h.now = 5L * hourMs + 14L * minuteMs
        assertFalse(h.tracker.tick().breakReminderDue)
        h.now = 5L * hourMs + 15L * minuteMs
        assertTrue(h.tracker.tick().breakReminderDue)
        assertEquals(45L * minuteMs, h.state.activeSession!!.activeDurationMs)

        val finished = h.tracker.finishSession()!!
        assertEquals(45L * minuteMs, finished.activeDurationMs)
        assertFalse(h.state.breakReminderDue)
    }

    @Test
    fun breakReminder_validatesAllowedIntervalsAndRejectsOthers() {
        val h = Harness(startNow = 0L)
        assertFalse(h.tracker.setBreakReminderInterval(30))
        assertFalse(h.tracker.setBreakReminderInterval(44))
        assertFalse(h.tracker.setBreakReminderInterval(46))
        assertFalse(h.tracker.setBreakReminderInterval(89))
        assertFalse(h.tracker.setBreakReminderInterval(91))
        assertFalse(h.tracker.setBreakReminderInterval(0))
        assertEquals(60, h.state.breakReminderIntervalMinutes)

        assertTrue(h.tracker.setBreakReminderInterval(45))
        assertEquals(45, h.state.breakReminderIntervalMinutes)
        assertTrue(h.tracker.setBreakReminderIntervalMinutes(90))
        assertEquals(90, h.state.breakReminderIntervalMinutes)
        assertTrue(h.tracker.setBreakReminderInterval(60))
        assertEquals(60, h.state.breakReminderIntervalMinutes)
    }

    @Test
    fun breakReminder_repeatsEveryIntervalAndSkipsMultipleAnnouncements() = runBlocking {
        val h = Harness(startNow = 0L, breakMinutes = 45)
        val events = mutableListOf<BreakReminderEvent>()
        val job = launch(Dispatchers.Unconfined) {
            h.tracker.breakReminderEvents.collect { events += it }
        }
        h.tracker.startSession("game", startedAtMs = 0L)
        h.now = 45L * minuteMs
        assertTrue(h.tracker.tick().breakReminderDue)
        h.tracker.dismissBreakReminder()
        h.now = 89L * minuteMs
        assertFalse(h.tracker.tick().breakReminderDue)
        h.now = 90L * minuteMs
        val second = h.tracker.tick()
        assertTrue(second.breakReminderDue)
        assertEquals(2, second.activeSession!!.remindersFired)
        assertEquals(2, events.size)
        assertEquals(90L * minuteMs, events.last().activeDurationMs)
        h.tracker.dismissBreakReminder()

        // A huge jump emits a single reminder, then waits for the next multiple.
        h.now = 230L * minuteMs
        assertTrue(h.tracker.tick().breakReminderDue)
        assertEquals(3, events.size)
        assertEquals(230L * minuteMs, events.last().activeDurationMs)
        h.tracker.dismissBreakReminder()
        assertFalse(h.tracker.tick().breakReminderDue)
        h.now = 270L * minuteMs
        assertTrue(h.tracker.tick().breakReminderDue)
        assertEquals(4, events.size)
        job.cancel()
    }

    @Test
    fun breakReminder_intervalChangeMidSessionRecalculatesNextAlert() = runBlocking {
        val h = Harness(startNow = 0L, breakMinutes = 60)
        val events = mutableListOf<BreakReminderEvent>()
        val job = launch(Dispatchers.Unconfined) {
            h.tracker.breakReminderEvents.collect { events += it }
        }
        h.tracker.startSession("game", startedAtMs = 0L)
        h.now = 50L * minuteMs
        assertFalse(h.tracker.tick().breakReminderDue)
        assertTrue(h.tracker.setBreakReminderInterval(45))
        assertTrue(h.state.breakReminderDue)
        assertEquals(1, events.size)
        assertEquals(45, events.single().intervalMinutes)
        h.tracker.dismissBreakReminder()
        h.now = 90L * minuteMs
        assertTrue(h.tracker.tick().breakReminderDue)
        assertEquals(2, events.size)
        job.cancel()
    }

    @Test
    fun breakReminder_disableSuppressesThenEnableCatchesUpAndResetsOnNewSession() = runBlocking {
        val h = Harness(startNow = 0L, breakMinutes = 45)
        val events = mutableListOf<BreakReminderEvent>()
        val job = launch(Dispatchers.Unconfined) {
            h.tracker.breakReminderEvents.collect { events += it }
        }
        h.tracker.startSession("game", startedAtMs = 0L)
        h.now = 60L * minuteMs
        val disabled = h.tracker.setBreakReminderEnabled(false)
        assertFalse(disabled.breakReminderDue)
        assertFalse(disabled.breakReminderEnabled)
        assertTrue(events.isEmpty())

        h.now = 120L * minuteMs
        assertFalse(h.tracker.tick().breakReminderDue)
        assertTrue(events.isEmpty())

        val enabled = h.tracker.setBreakReminderEnabled(true)
        assertTrue(enabled.breakReminderEnabled)
        assertTrue(enabled.breakReminderDue)
        assertEquals(1, events.size)
        assertEquals(120L * minuteMs, events.single().activeDurationMs)
        h.tracker.dismissBreakReminder()

        assertTrue(h.tracker.finishSession() != null)
        assertFalse(h.state.breakReminderDue)
        val next = h.tracker.startSession("game-2", startedAtMs = h.now)!!
        assertDoesNotExist(h.state.lastBreakReminderAtMs)
        assertEquals(0, next.remindersFired)
        assertEquals(h.now + 45L * minuteMs, next.nextBreakReminderAtMs)
        job.cancel()
    }

    private fun assertDoesNotExist(value: Any?) {
        assertNull(value)
    }

    // ── Archive export / import ─────────────────────────────────────────────

    @Test
    fun archive_exportImportRoundTripPreservesSessionsAggregatesAchievementsAndSettings() {
        val h = Harness(startNow = 0L)
        completeSession(
            h,
            gameId = "blood-hunt",
            source = GamingSource.BLOOD_XR,
            durationMs = 70L * minuteMs,
            title = "Blood Hunt",
            fps = 120,
            frametimeMs = 8.2f,
            dimming = 3,
            batteryStart = 90,
            batteryEnd = 70,
        )
        completeSession(
            h,
            gameId = "veinshot",
            source = GamingSource.MOONLIGHT_PC,
            durationMs = 50L * minuteMs,
            title = "VeinShot",
            fps = 120,
            frametimeMs = 8.3f,
            dimming = 5,
            batteryStart = 80,
            batteryEnd = 65,
        )
        assertTrue(h.tracker.setBreakReminderInterval(90))
        h.tracker.setBreakReminderEnabled(false)

        val original = h.state
        assertTrue(achievement(h, SpatialAchievement.ID_120HZ_PURIST).unlocked)
        val prettyJson = h.tracker.exportArchive()
        val compactJson = h.tracker.exportArchive(prettyPrint = false)
        assertTrue(prettyJson.contains("\n"))
        assertFalse(compactJson.contains("\n"))
        assertTrue(compactJson.contains("\"schemaVersion\":1"))
        assertTrue(compactJson.contains("blood-hunt"))
        assertTrue(compactJson.contains("120Hz Purist"))

        val restored = Harness(startNow = h.now)
        val importedState = restored.tracker.importArchive(compactJson)
        assertNotNull(importedState)
        importedState!!
        assertEquals(original.sessions, importedState.sessions)
        assertEquals(original.global, importedState.global)
        assertEquals(original.perGame, importedState.perGame)
        assertEquals(original.leaderboard, importedState.leaderboard)
        assertEquals(original.achievements, importedState.achievements)
        assertEquals(original.unlockedAchievementCount, importedState.unlockedAchievementCount)
        assertEquals(90, importedState.breakReminderIntervalMinutes)
        assertFalse(importedState.breakReminderEnabled)
        assertNull(importedState.activeSession)
        assertEquals(original.unlockedAchievements.map { it.unlockedAtMs }, importedState.unlockedAchievements.map { it.unlockedAtMs })

        // Pretty export also imports cleanly.
        val prettyRestored = Harness(startNow = h.now)
        assertNotNull(prettyRestored.tracker.importArchive(prettyJson))
        assertEquals(original.sessions, prettyRestored.state.sessions)
    }

    @Test
    fun archive_importReplaceClearsActiveSessionAndReplacesHistory() {
        val now = dayAt(10L, 12)
        val h = Harness(startNow = now, initialSessions = listOf(record("old", startedAtMs = now, activeDurationMs = minuteMs)))
        h.tracker.startSession("live", startedAtMs = now)
        val source = Harness(startNow = now)
        completeSession(source, "new-game", durationMs = 5L * minuteMs)
        val json = source.tracker.exportArchive()

        val state = h.tracker.importArchive(json, merge = false, atMs = now)!!
        assertNull(state.activeSession)
        assertEquals(1, state.sessions.size)
        assertEquals("new-game", state.sessions.single().gameId)
        assertEquals(5L * minuteMs, state.global.totalActiveMs)
    }

    @Test
    fun archive_importMergeUpsertsByIdKeepsActiveSessionAndCombinesAchievements() {
        val now = dayAt(10L, 12)
        val h = Harness(
            startNow = now,
            initialSessions = listOf(
                record("shared", gameId = "game-a", startedAtMs = now, activeDurationMs = 10L * minuteMs, avgFps = 120f),
            ),
        )
        h.tracker.startSession("live", startedAtMs = now)

        val source = Harness(startNow = now)
        source.tracker.startSession(
            gameId = "game-a",
            startedAtMs = now,
            sessionId = "shared",
        )
        source.tracker.recordFrame(fps = 120, frametimeMs = 8.3f, atMs = now)
        source.now = now + 60L * minuteMs
        source.tracker.finishSession(endedAtMs = source.now)
        completeSession(source, "game-b", durationMs = 20L * minuteMs, fps = 120)
        val json = source.tracker.exportArchive()

        val merged = h.tracker.importArchive(json, merge = true, atMs = now)!!
        assertEquals(listOf("game-a", "game-b"), merged.sessions.map { it.gameId }.sorted())
        assertEquals(2, merged.sessions.size)
        assertEquals("shared", merged.sessions.first { it.gameId == "game-a" }.sessionId)
        assertEquals(60L * minuteMs, merged.sessions.first { it.gameId == "game-a" }.activeDurationMs)
        assertEquals("live", merged.activeSession?.gameId)
        // The upserted shared session is 60 minutes at 120 FPS, plus 20 more from game-b.
        assertEquals(80, achievement(h, SpatialAchievement.ID_120HZ_PURIST).progress)
        assertFalse(achievement(h, SpatialAchievement.ID_120HZ_PURIST).unlocked)
        assertEquals(
            source.state.achievement(SpatialAchievement.ID_120HZ_PURIST)?.progress,
            achievement(source, SpatialAchievement.ID_120HZ_PURIST).progress,
        )
    }

    @Test
    fun archive_importRejectsInvalidJsonBadSchemaAndWrongTypes() {
        val h = Harness()
        assertNull(h.tracker.importArchive(""))
        assertNull(h.tracker.importArchive("   "))
        assertNull(h.tracker.importArchive("not json"))
        assertNull(h.tracker.importArchive("{"))
        assertNull(h.tracker.importArchive("{\"schemaVersion\":2,\"sessions\":[]}"))
        assertNull(h.tracker.importArchive("{\"schemaVersion\":0,\"sessions\":[]}"))
        assertNull(h.tracker.importArchive("{\"schemaVersion\":1,\"sessions\":\"oops\"}"))
        assertTrue(h.state.sessions.isEmpty())

        val minimal = h.tracker.importArchive("{\"schemaVersion\":1}")
        assertNotNull(minimal)
        assertTrue(minimal!!.sessions.isEmpty())
        assertEquals(60, minimal.breakReminderIntervalMinutes)
    }

    @Test
    fun archive_importSanitizesMalformedRecordsAndNormalizesSettings() {
        val start = 1_000_000L
        val archive = PlaytimeArchive(
            schemaVersion = 1,
            exportedAtMs = 0L,
            sessions = listOf(
                record(
                    sessionId = "  valid  ",
                    gameId = "  game  ",
                    title = "   ",
                    source = GamingSource.BLOOD_XR,
                    startedAtMs = start,
                    activeDurationMs = -50L,
                    endedAtMs = start + 10L * minuteMs,
                    avgFps = 999f,
                    p99FrameMs = -4f,
                    avgDimmingLevel = 99,
                    batteryDeltaPct = 200,
                ),
                record(
                    sessionId = "bad-times",
                    gameId = "game",
                    startedAtMs = start + 100L,
                    activeDurationMs = 0L,
                    endedAtMs = start,
                ),
                record(sessionId = "  ", gameId = "game", startedAtMs = start, activeDurationMs = minuteMs),
                record(sessionId = "blank-game", gameId = "   ", startedAtMs = start, activeDurationMs = minuteMs),
            ),
            achievements = emptyList(),
            breakReminderIntervalMinutes = 30,
            breakReminderEnabled = false,
        )
        val raw = Json { encodeDefaults = true }.encodeToString(PlaytimeArchive.serializer(), archive)
        val h = Harness()
        val state = h.tracker.importArchive(raw)!!
        assertEquals(1, state.sessions.size)
        val imported = state.sessions.single()
        assertEquals("valid", imported.sessionId)
        assertEquals("game", imported.gameId)
        assertEquals("game", imported.title)
        assertEquals(0L, imported.activeDurationMs)
        assertEquals(360f, imported.avgFps, 0.001f)
        assertEquals(0f, imported.p99FrameMs, 0.001f)
        assertEquals(10, imported.avgDimmingLevel)
        assertEquals(100, imported.batteryDeltaPct)
        // 30 minutes is closest to the allowed 45-minute interval.
        assertEquals(45, state.breakReminderIntervalMinutes)
        assertFalse(state.breakReminderEnabled)
    }

    @Test
    fun archive_importPreservesSeedProgressAndUnlockedTimestamps() {
        val archive = PlaytimeArchive(
            schemaVersion = 1,
            sessions = emptyList(),
            achievements = SpatialAchievement.builtInAchievements().map { def ->
                when (def.id) {
                    SpatialAchievement.ID_120HZ_PURIST -> def.copy(progress = 55, unlocked = false)
                    SpatialAchievement.ID_RETRO_CRT_CONNOISSEUR -> def.copy(
                        progress = def.target,
                        unlocked = true,
                        unlockedAtMs = 123_456L,
                    )
                    else -> def
                }
            },
            breakReminderIntervalMinutes = 90,
            breakReminderEnabled = true,
        )
        val raw = Json { encodeDefaults = true }.encodeToString(PlaytimeArchive.serializer(), archive)
        val h = Harness(startNow = 9_999_999L)
        val state = h.tracker.importArchive(raw)!!
        val purist = state.achievement(SpatialAchievement.ID_120HZ_PURIST)!!
        assertEquals(55, purist.progress)
        assertFalse(purist.unlocked)
        assertNull(purist.unlockedAtMs)
        val retro = state.achievement(SpatialAchievement.ID_RETRO_CRT_CONNOISSEUR)!!
        assertTrue(retro.unlocked)
        assertEquals(60, retro.progress)
        assertEquals(123_456L, retro.unlockedAtMs)
        assertEquals(1, state.unlockedAchievementCount)
        assertEquals(90, state.breakReminderIntervalMinutes)
    }

    // ── StateFlow + lifecycle settings ──────────────────────────────────────

    @Test
    fun stateFlow_emitsLiveLifecycleAnalyticsAndConfigUpdates() = runBlocking {
        val flow: StateFlow<PlaytimeTrackerState> = Harness(startNow = 0L).let { it.tracker.state }
        assertEquals(12, flow.value.achievements.size)

        val h = Harness(startNow = 0L)
        val seen = mutableListOf<PlaytimeTrackerState>()
        val job = launch(Dispatchers.Unconfined) {
            h.tracker.state.collect { seen += it }
        }
        h.tracker.startSession("game", startedAtMs = 0L)
        assertNotNull(h.tracker.state.value.activeSession)
        h.tracker.pauseSession()
        assertTrue(h.tracker.state.value.activeSession!!.paused)
        h.tracker.resumeSession()
        assertFalse(h.tracker.state.value.activeSession!!.paused)
        h.tracker.recordFrame(fps = 120, atMs = 0L)
        h.now = 10L * minuteMs
        h.tracker.finishSession()
        assertEquals(1, h.tracker.state.value.sessions.size)
        assertNull(h.tracker.state.value.activeSession)
        h.tracker.setBreakReminderInterval(90)
        assertEquals(90, h.tracker.state.value.breakReminderIntervalMinutes)
        assertTrue(seen.size >= 7)
        assertEquals(h.tracker.state.value, seen.last())
        job.cancel()
    }

    @Test
    fun clearHistory_resetsSessionsAndAchievementsWithOptionalSettingsRetention() {
        val h = Harness(startNow = 0L, breakMinutes = 90)
        completeSession(h, "retro", source = GamingSource.RETRO_CRT, durationMs = 60L * minuteMs)
        assertTrue(achievement(h, SpatialAchievement.ID_RETRO_CRT_CONNOISSEUR).unlocked)
        assertTrue(h.tracker.setBreakReminderInterval(90))

        val cleared = h.tracker.clearHistory(keepSettings = true)
        assertTrue(cleared.sessions.isEmpty())
        assertNull(cleared.activeSession)
        assertEquals(0L, cleared.global.totalActiveMs)
        assertEquals(0, cleared.unlockedAchievementCount)
        assertTrue(cleared.achievements.all { it.progress == 0 && !it.unlocked && it.unlockedAtMs == null })
        assertEquals(90, cleared.breakReminderIntervalMinutes)
        assertFalse(cleared.breakReminderDue)

        h.tracker.setBreakReminderEnabled(false)
        val resetAll = h.tracker.clearHistory(keepSettings = false)
        assertEquals(60, resetAll.breakReminderIntervalMinutes)
        assertTrue(resetAll.breakReminderEnabled)
    }

    @Test
    fun perGameAggregate_exposesStreaksAndPerGameTotals() {
        val now = dayAt(100L, 12)
        val sessions = listOf(
            record("a1", "game-a", startedAtMs = dayAt(99L), activeDurationMs = 20L * minuteMs, batteryDeltaPct = -10),
            record("a2", "game-a", startedAtMs = dayAt(100L), activeDurationMs = 30L * minuteMs, batteryDeltaPct = -5),
            record("b1", "game-b", startedAtMs = dayAt(100L), activeDurationMs = 10L * minuteMs, batteryDeltaPct = -1),
        )
        val h = Harness(startNow = now, initialSessions = sessions)
        val gameA = h.state.perGame.getValue("game-a")
        assertEquals(50L * minuteMs, gameA.totalActiveMs)
        assertEquals(2, gameA.sessionCount)
        assertEquals(2, gameA.currentDailyStreak)
        assertEquals(2, gameA.longestDailyStreak)
        assertEquals(-15, gameA.totalBatteryDeltaPct)
        assertEquals(dayAt(99L), gameA.firstPlayedAtMs)
        assertEquals(dayAt(100L) + 30L * minuteMs, gameA.lastPlayedAtMs)
        assertEquals(1, h.state.perGame.getValue("game-b").currentDailyStreak)
        assertEquals(1, h.state.perGame.getValue("game-b").sessionCount)
    }

    @Test
    fun record_normalizedClampsAllNumericFieldsAndTitle() {
        val raw = PlaySessionRecord(
            sessionId = " id ",
            gameId = " game ",
            title = "  ",
            source = GamingSource.USB_C_DP_IN,
            startedAtMs = 1_000L,
            endedAtMs = 500L,
            activeDurationMs = 999_999L,
            avgFps = 1_000f,
            p99FrameMs = 5_000f,
            avgDimmingLevel = -5,
            batteryDeltaPct = -500,
        )
        val normalized = raw.normalized()
        assertEquals("id", normalized.sessionId)
        assertEquals("game", normalized.gameId)
        assertEquals("game", normalized.title)
        assertEquals(1_000L, normalized.endedAtMs)
        assertEquals(0L, normalized.activeDurationMs)
        assertEquals(0L, normalized.wallDurationMs)
        assertEquals(360f, normalized.avgFps, 0.001f)
        assertEquals(1_000f, normalized.p99FrameMs, 0.001f)
        assertEquals(0, normalized.avgDimmingLevel)
        assertEquals(-100, normalized.batteryDeltaPct)
    }
}
