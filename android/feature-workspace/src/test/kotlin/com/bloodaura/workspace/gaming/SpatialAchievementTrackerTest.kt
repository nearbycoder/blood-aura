package com.bloodaura.workspace.gaming

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialAchievementTrackerTest {

    private companion object {
        const val DAY_MS = 86_400_000L
        const val MINUTE_MS = 60_000L
        const val BASE_TIME = 1_700_000_000_000L

        val SNAPSHOT_JSON = Json {
            encodeDefaults = true
            explicitNulls = false
        }
    }

    private var now: Long = BASE_TIME

    private fun tracker(): SpatialAchievementTracker = SpatialAchievementTracker(clock = { now })

    private fun dayTime(day: Long): Long = day * DAY_MS + 1_000L

    private fun XrAchievementTrackerState.unlockedIds(): List<String> =
        unlockedAchievements.map { it.id }

    // ── Catalog ─────────────────────────────────────────────────────────────

    @Test
    fun worldCatalog_containsAllTwelveBloodWasmXrWorlds() {
        val worlds = XrWorldCatalog.ALL
        assertEquals(12, worlds.size)
        assertEquals(XrWorldCatalog.WORLD_COUNT, worlds.size)
        assertEquals(
            listOf(
                "blood-aura",
                "aura-pulse",
                "aura-beats",
                "aura-tabletop",
                "aura-earth",
                "aura-synth",
                "aura-studio3d",
                "aura-cinema",
                "aura-zen",
                "aura-solar",
                "aura-whiteboard",
                "aura-cyberdeck",
            ),
            worlds.map { it.id },
        )
        assertEquals(worlds.size, worlds.map { it.id }.toSet().size)
        assertEquals(worlds.size, worlds.map { it.wasmFile }.toSet().size)
        assertEquals(worlds.size, worlds.map { it.achievementId }.toSet().size)
        assertTrue(worlds.all { it.wasmFile.endsWith(".wasm") })
        assertTrue(worlds.all { it.targetHz == 90 || it.targetHz == 120 })
        assertEquals(120, XrWorldCatalog.AURA_PULSE.targetHz)
        assertEquals(90, XrWorldCatalog.AURA_EARTH.targetHz)
        assertEquals("Aura Studio 3D", XrWorldCatalog.AURA_STUDIO3D.displayName)
    }

    @Test
    fun worldCatalog_resolvesAliasesDisplayNamesAndWasmFiles() {
        assertEquals("aura-pulse", XrWorldCatalog.find("  Aura Pulse ")?.id)
        assertEquals("aura-pulse", XrWorldCatalog.find("AURA-PULSE.WASM")?.id)
        assertEquals("blood-aura", XrWorldCatalog.find("blood_aura_stage")?.id)
        assertEquals("blood-aura", XrWorldCatalog.find("Blood Aura Stage")?.id)
        assertEquals("aura-studio3d", XrWorldCatalog.find("aura-studio-3d")?.id)
        assertEquals("aura-studio3d", XrWorldCatalog.find("Aura Studio 3D")?.id)
        assertEquals("aura-cyberdeck", XrWorldCatalog.find("cyberdeck")?.id)
        assertEquals("aura-whiteboard", XrWorldCatalog.find("aura_whiteboard")?.id)

        assertNull(XrWorldCatalog.find("aura-unknown"))
        assertNull(XrWorldCatalog.find(""))
        assertNull(XrWorldCatalog.find(null))
        assertFalse(XrWorldCatalog.isKnown("not-a-world"))
        assertTrue(XrWorldCatalog.isKnown("zen"))
        assertEquals("aura-zen", XrWorldCatalog.normalizeId("Aura Zen"))
    }

    @Test
    fun achievementCatalog_hasTwelveCuratedAchievementsCoveringEveryWorld() {
        val achievements = XrWorldAchievementCatalog.builtInAchievements()
        assertEquals(12, achievements.size)
        assertEquals(12, XrWorldAchievementCatalog.ACHIEVEMENT_COUNT)
        assertEquals(SpatialAchievementTracker.ACHIEVEMENT_COUNT, achievements.size)
        assertEquals(achievements.size, achievements.map { it.id }.toSet().size)
        assertEquals(achievements.size, achievements.map { it.worldId }.toSet().size)
        assertEquals(
            XrWorldCatalog.ALL.map { it.id }.toSet(),
            achievements.map { it.worldId }.toSet(),
        )
        XrWorldCatalog.ALL.forEach { world ->
            assertEquals(world.achievementId, XrWorldAchievementCatalog.find(world.achievementId)?.id)
            assertEquals(world.id, XrWorldAchievementCatalog.find(world.achievementId)?.worldId)
        }

        val titles = achievements.map { it.title }
        assertTrue(titles.contains("World Explorer"))
        assertTrue(titles.contains("120Hz Reflex"))
        assertTrue(titles.contains("Beat Architect"))
        assertTrue(titles.contains("Grandmaster"))
        assertTrue(titles.contains("Orbital Navigator"))
        assertTrue(titles.contains("Patch Wizard"))
        assertTrue(titles.contains("Voxel Sculptor"))

        val explorer = XrWorldAchievementCatalog.find(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)!!
        assertEquals(XrAchievementGoal.WORLDS_VISITED, explorer.goal)
        assertEquals(12, explorer.target)
        assertEquals("World Explorer", explorer.title)

        // Fresh copies every call.
        val copy = XrWorldAchievementCatalog.builtInAchievements()
        assertEquals(achievements, copy)
        assertFalse(achievements.first() === copy.first())
    }

    // ── Initial state & reset ───────────────────────────────────────────────

    @Test
    fun initialState_isEmptyAndHasAllAchievementsLocked() {
        val state = tracker().state.value
        assertEquals(0, state.totalSessions)
        assertEquals(0L, state.totalMinutes)
        assertEquals(0L, state.totalScore)
        assertTrue(state.highScores.isEmpty())
        assertTrue(state.sessionsByWorld.isEmpty())
        assertTrue(state.visitedWorldIds.isEmpty())
        assertEquals(0, state.visitedWorldCount)
        assertEquals(0, state.unlockedCount)
        assertEquals(0f, state.completionPercent, 0f)
        assertFalse(state.isComplete)
        assertEquals(0, state.currentStreakDays)
        assertEquals(0, state.longestStreakDays)
        assertEquals(12, state.achievements.size)
        assertTrue(state.unlockedAchievements.isEmpty())
        assertEquals(12, state.lockedAchievements.size)
        assertTrue(state.toastHistory.isEmpty())
        assertEquals(0, state.highScore("aura-pulse"))
        assertEquals(0, state.sessionsInWorld("aura-pulse"))
        assertEquals(0L, state.minutesInWorld("aura-pulse"))
        assertNull(state.achievement("does_not_exist"))
    }

    @Test
    fun reset_clearsStatsAchievementsAndToastHistory() {
        val tracker = tracker()
        tracker.recordSessionMinutes("aura-cinema", 90, playedAtMs = dayTime(0))
        assertEquals(1, tracker.state.value.unlockedCount)

        val fresh = tracker.reset()
        assertEquals(0, fresh.totalSessions)
        assertEquals(0, fresh.unlockedCount)
        assertTrue(fresh.toastHistory.isEmpty())
        assertEquals(fresh, tracker.state.value)
        assertNull(tracker.activeSessionSnapshot)
    }

    // ── Session, score, minutes & visit tracking ────────────────────────────

    @Test
    fun recordSession_updatesSessionsMinutesScoresAndVisitedWorlds() {
        val tracker = tracker()
        val first = tracker.recordSession(
            worldId = "Aura Pulse",
            durationMs = 90_000L,
            score = 100,
            playedAtMs = dayTime(0),
        )
        assertTrue(first.accepted)
        assertEquals("aura-pulse", first.worldId)
        assertTrue(first.newlyUnlocked.isEmpty())

        var state = tracker.state.value
        assertEquals(1, state.totalSessions)
        assertEquals(90_000L, state.totalDurationMs)
        assertEquals(1L, state.totalMinutes)
        assertEquals(100L, state.totalScore)
        assertEquals(100, state.highScores["aura-pulse"])
        assertEquals(100, state.highScore("Aura Pulse"))
        assertEquals(1, state.sessionsByWorld["aura-pulse"])
        assertEquals(1, state.sessionsInWorld("pulse"))
        assertEquals(1, state.visitedWorldCount)
        assertEquals(setOf("aura-pulse"), state.visitedWorldIds)
        assertEquals(1L, state.minutesInWorld("aura-pulse"))
        assertEquals(1, state.achievement(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)?.progress)

        val second = tracker.recordSession(
            worldId = "aura-pulse.wasm",
            durationMs = 30_000L,
            score = 50,
            playedAtMs = dayTime(0),
        )
        assertTrue(second.accepted)
        assertEquals("aura-pulse", second.worldId)
        state = tracker.state.value
        assertEquals(2, state.totalSessions)
        assertEquals(120_000L, state.totalDurationMs)
        assertEquals(2L, state.totalMinutes)
        assertEquals(150L, state.totalScore)
        assertEquals(2, state.sessionsByWorld["aura-pulse"])
        assertEquals(100, state.highScores["aura-pulse"])
        assertEquals(1, state.visitedWorldCount)
        assertEquals(1, state.achievement(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)?.progress)
    }

    @Test
    fun recordSession_rejectsUnknownWorldWithoutMutatingState() {
        val tracker = tracker()
        tracker.recordSessionMinutes("aura-zen", 5, playedAtMs = dayTime(0))
        val before = tracker.state.value

        val result = tracker.recordSession(
            worldId = "aura-not-a-world",
            durationMs = 60_000L,
            score = 99_999,
            playedAtMs = dayTime(1),
        )
        assertFalse(result.accepted)
        assertNull(result.worldId)
        assertTrue(result.newlyUnlocked.isEmpty())
        assertEquals(before, tracker.state.value)
        assertTrue(tracker.state.value.toastHistory.isEmpty())
    }

    @Test
    fun recordSession_clampsNegativeValuesAndAllowsZeroDurationOrScore() {
        val tracker = tracker()
        val result = tracker.recordSession(
            worldId = "aura-solar",
            durationMs = -5_000L,
            score = -25,
            playedAtMs = dayTime(0),
        )
        assertTrue(result.accepted)
        val state = tracker.state.value
        assertEquals(1, state.totalSessions)
        assertEquals(0L, state.totalDurationMs)
        assertEquals(0L, state.totalScore)
        assertEquals(0, state.highScore("aura-solar"))
        assertTrue(state.highScores.isEmpty())
        assertTrue(state.durationMsByWorld.isEmpty())
        assertEquals(1, state.sessionsByWorld["aura-solar"])
        assertEquals(1, state.visitedWorldCount)
    }

    @Test
    fun recordSessionMinutes_convertsMinutesToMilliseconds() {
        val tracker = tracker()
        val result = tracker.recordSessionMinutes(
            worldId = "aura-synth",
            minutes = 12,
            score = 400,
            playedAtMs = dayTime(0),
        )
        assertTrue(result.accepted)
        val state = tracker.state.value
        assertEquals(12L * MINUTE_MS, state.totalDurationMs)
        assertEquals(12L, state.totalMinutes)
        assertEquals(12L, state.minutesInWorld("aura-synth"))
        assertEquals(400, state.highScore("aura-synth"))

        tracker.recordSessionMinutes("aura-synth", -3, playedAtMs = dayTime(0))
        assertEquals(2, tracker.state.value.totalSessions)
        assertEquals(12L, tracker.state.value.totalMinutes)
    }

    @Test
    fun recordHighScore_tracksBestScorePerWorldIndependently() {
        val tracker = tracker()
        tracker.recordHighScore("aura-beats", 8_500, playedAtMs = dayTime(0))
        tracker.recordHighScore("aura-beats", 1_200, playedAtMs = dayTime(0))
        tracker.recordHighScore("aura-earth", 2_000, playedAtMs = dayTime(0))

        val state = tracker.state.value
        assertEquals(8_500, state.highScore("aura-beats"))
        assertEquals(2_000, state.highScore("aura-earth"))
        assertEquals(3, state.totalSessions)
        assertEquals(2, state.sessionsByWorld["aura-beats"])
        assertEquals(0L, state.totalMinutes)
        assertEquals(11_700L, state.totalScore)
    }

    // ── Achievement unlocking ───────────────────────────────────────────────

    @Test
    fun pulseReflex_unlocksAtExactScoreThresholdOnce() {
        val tracker = tracker()
        val atThreshold = dayTime(0) + 10_000L
        val below = tracker.recordHighScore("aura-pulse", 11_999, playedAtMs = dayTime(0))
        assertTrue(below.newlyUnlocked.isEmpty())
        assertNull(
            tracker.state.value.achievement(XrWorldAchievementCatalog.ID_120HZ_REFLEX)?.unlockedAtMs,
        )

        val unlocked = tracker.recordHighScore("aura-pulse", 12_000, playedAtMs = atThreshold)
        assertTrue(unlocked.accepted)
        assertEquals(1, unlocked.newlyUnlocked.size)
        val toast = unlocked.newlyUnlocked.single()
        assertEquals(XrWorldAchievementCatalog.ID_120HZ_REFLEX, toast.achievementId)
        assertEquals("120Hz Reflex", toast.title)
        assertEquals("aura-pulse", toast.worldId)
        assertEquals(atThreshold, toast.unlockedAtMs)
        assertEquals(100f / 12f, toast.completionPercent, 1e-4f)

        var state = tracker.state.value
        val achievement = state.achievement(XrWorldAchievementCatalog.ID_120HZ_REFLEX)!!
        assertTrue(achievement.unlocked)
        assertEquals(12_000, achievement.progress)
        assertEquals(12_000, achievement.target)
        assertEquals(atThreshold, achievement.unlockedAtMs)
        assertEquals(1f, achievement.progressFraction, 0f)
        assertEquals(1, state.unlockedCount)
        assertEquals(100f / 12f, state.completionPercent, 1e-4f)
        assertEquals(1, state.toastHistory.size)

        // Higher or repeated scores must never re-emit the toast.
        val again = tracker.recordHighScore("aura-pulse", 25_000, playedAtMs = dayTime(1))
        assertTrue(again.newlyUnlocked.isEmpty())
        state = tracker.state.value
        assertEquals(1, state.unlockedCount)
        assertEquals(1, state.toastHistory.size)
        assertEquals(atThreshold, state.achievement(XrWorldAchievementCatalog.ID_120HZ_REFLEX)?.unlockedAtMs)
    }

    @Test
    fun worldExplorer_unlocksOnlyAfterTryingAllTwelveWorlds() {
        val tracker = tracker()
        val worlds = XrWorldCatalog.ALL
        worlds.dropLast(1).forEachIndexed { index, world ->
            val result = tracker.recordSessionMinutes(
                worldId = world.id,
                minutes = 1,
                playedAtMs = dayTime(0),
            )
            assertTrue(result.accepted)
            val state = tracker.state.value
            assertEquals(index + 1, state.visitedWorldCount)
            assertEquals(
                index + 1,
                state.achievement(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)?.progress,
            )
            assertFalse(state.achievement(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)!!.unlocked)
            assertTrue(result.newlyUnlocked.none { it.achievementId == XrWorldAchievementCatalog.ID_WORLD_EXPLORER })
        }

        // Replaying an already visited world does not advance the counter.
        val replay = tracker.recordSessionMinutes("aura-cinema", 1, playedAtMs = dayTime(0))
        assertEquals(
            11,
            tracker.state.value.achievement(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)?.progress,
        )
        assertTrue(replay.newlyUnlocked.none { it.achievementId == XrWorldAchievementCatalog.ID_WORLD_EXPLORER })

        val lastWorld = worlds.last()
        val finalResult = tracker.recordSessionMinutes(
            worldId = lastWorld.id,
            minutes = 1,
            playedAtMs = dayTime(1),
        )
        val state = tracker.state.value
        assertEquals(12, state.visitedWorldCount)
        val explorer = state.achievement(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)!!
        assertTrue(explorer.unlocked)
        assertEquals(12, explorer.progress)
        assertEquals(1, finalResult.newlyUnlocked.count {
            it.achievementId == XrWorldAchievementCatalog.ID_WORLD_EXPLORER
        })
    }

    @Test
    fun eachWorldAchievement_unlocksAtItsOwnThreshold() {
        val tracker = tracker()
        val expectations = listOf(
            Triple("aura-beats", 8_000, XrWorldAchievementCatalog.ID_BEAT_ARCHITECT),
            Triple("aura-tabletop", 9_000, XrWorldAchievementCatalog.ID_GRANDMASTER),
            Triple("aura-earth", 6_000, XrWorldAchievementCatalog.ID_ORBITAL_NAVIGATOR),
            Triple("aura-synth", 7_500, XrWorldAchievementCatalog.ID_PATCH_WIZARD),
            Triple("aura-studio3d", 5_000, XrWorldAchievementCatalog.ID_VOXEL_SCULPTOR),
            Triple("aura-solar", 4_000, XrWorldAchievementCatalog.ID_SOLAR_CARTOGRAPHER),
            Triple("aura-cyberdeck", 10_000, XrWorldAchievementCatalog.ID_DECK_RUNNER),
        )
        expectations.forEachIndexed { index, (worldId, target, achievementId) ->
            val day = dayTime(index.toLong() * 3L)
            val before = tracker.recordHighScore(worldId, target - 1, playedAtMs = day)
            assertTrue("$achievementId should stay locked", before.newlyUnlocked.isEmpty())
            val after = tracker.recordHighScore(worldId, target, playedAtMs = day + 1)
            assertEquals(1, after.newlyUnlocked.size)
            assertEquals(achievementId, after.newlyUnlocked.single().achievementId)
            val achievement = tracker.state.value.achievement(achievementId)!!
            assertTrue(achievement.unlocked)
            assertEquals(target, achievement.progress)
            assertEquals(target, achievement.target)
            assertEquals(day + 1, achievement.unlockedAtMs)
        }

        assertEquals(7, tracker.state.value.unlockedCount)
        assertEquals(7f * 100f / 12f, tracker.state.value.completionPercent, 1e-4f)
    }

    @Test
    fun totalMinutesAchievements_trackCumulativeTimeAcrossSessions() {
        val tracker = tracker()
        // Aura Cinema: 90 minutes.
        tracker.recordSessionMinutes("aura-cinema", 59, playedAtMs = dayTime(0))
        tracker.recordSessionMinutes("aura-cinema", 30, playedAtMs = dayTime(0))
        assertFalse(tracker.state.value.achievement(XrWorldAchievementCatalog.ID_PROJECTIONIST)!!.unlocked)
        assertEquals(89, tracker.state.value.achievement(XrWorldAchievementCatalog.ID_PROJECTIONIST)!!.progress)

        val cinema = tracker.recordSessionMinutes("aura-cinema", 1, playedAtMs = dayTime(1))
        assertEquals(1, cinema.newlyUnlocked.size)
        assertEquals(XrWorldAchievementCatalog.ID_PROJECTIONIST, cinema.newlyUnlocked.single().achievementId)
        assertTrue(tracker.state.value.achievement(XrWorldAchievementCatalog.ID_PROJECTIONIST)!!.unlocked)
        assertEquals(90L, tracker.state.value.minutesInWorld("aura-cinema"))

        // Aura Whiteboard: 45 minutes.
        tracker.recordSession("aura-whiteboard", 44L * MINUTE_MS + 59_999L, playedAtMs = dayTime(2))
        assertEquals(
            44,
            tracker.state.value.achievement(XrWorldAchievementCatalog.ID_AIR_SCULPTOR)?.progress,
        )
        assertFalse(tracker.state.value.achievement(XrWorldAchievementCatalog.ID_AIR_SCULPTOR)!!.unlocked)
        val whiteboard = tracker.recordSession("aura-whiteboard", 1_000L, playedAtMs = dayTime(2))
        assertEquals(1, whiteboard.newlyUnlocked.size)
        assertEquals(XrWorldAchievementCatalog.ID_AIR_SCULPTOR, whiteboard.newlyUnlocked.single().achievementId)
    }

    @Test
    fun allTwelveAchievementsCanUnlockAndCompleteTracker() {
        val tracker = tracker()
        val scores = mapOf(
            "aura-pulse" to 12_000,
            "aura-beats" to 8_000,
            "aura-tabletop" to 9_000,
            "aura-earth" to 6_000,
            "aura-synth" to 7_500,
            "aura-studio3d" to 5_000,
            "aura-solar" to 4_000,
            "aura-cyberdeck" to 10_000,
        )
        val minutes = mapOf(
            "aura-cinema" to 90,
            "aura-whiteboard" to 45,
        )
        XrWorldCatalog.ALL.forEachIndexed { index, world ->
            val result = tracker.recordSessionMinutes(
                worldId = world.id,
                minutes = minutes[world.id] ?: 1,
                score = scores[world.id] ?: 0,
                playedAtMs = dayTime(index.toLong()),
            )
            assertTrue(result.accepted)
        }

        val state = tracker.state.value
        assertEquals(12, state.visitedWorldCount)
        assertEquals(12, state.unlockedCount)
        assertEquals(12, state.toastHistory.size)
        assertEquals(12, state.toastHistory.map { it.achievementId }.toSet().size)
        assertEquals(100f, state.completionPercent, 0f)
        assertTrue(state.isComplete)
        assertTrue(state.lockedAchievements.isEmpty())
        assertEquals(12, state.unlockedAchievements.size)
        assertTrue(state.achievements.all { it.unlocked && it.progress == it.target })
        assertTrue(state.achievements.all { it.unlockedAtMs != null })
        assertEquals(12, state.longestStreakDays)
        assertTrue(state.achievement(XrWorldAchievementCatalog.ID_ZEN_MASTER)!!.unlocked)
        assertTrue(state.achievement(XrWorldAchievementCatalog.ID_WORLD_EXPLORER)!!.unlocked)

        // Any further session unlocks nothing.
        val extra = tracker.recordHighScore("aura-pulse", 99_999, playedAtMs = dayTime(30))
        assertTrue(extra.newlyUnlocked.isEmpty())
        assertEquals(12, tracker.state.value.toastHistory.size)
        assertEquals(100f, tracker.completionPercent, 0f)
    }

    // ── Streaks ─────────────────────────────────────────────────────────────

    @Test
    fun streakCalculator_handlesGapsDuplicatesAndUnsortedDays() {
        assertTrue(XrPlayStreakCalculator.epochDay(0L) == 0L)
        assertEquals(0L, XrPlayStreakCalculator.epochDay(DAY_MS - 1L))
        assertEquals(1L, XrPlayStreakCalculator.epochDay(DAY_MS))
        assertEquals(0, XrPlayStreakCalculator.longestStreak(emptyList()))
        assertEquals(0, XrPlayStreakCalculator.currentStreak(emptyList()))

        val days = listOf(5L, 0L, 1L, 2L, 4L, 5L, 2L)
        assertEquals(3, XrPlayStreakCalculator.longestStreak(days))
        assertEquals(2, XrPlayStreakCalculator.currentStreak(days))
        // Fill the gaps to create a 6-day run.
        val filled = days + listOf(3L)
        assertEquals(6, XrPlayStreakCalculator.longestStreak(filled))
        assertEquals(6, XrPlayStreakCalculator.currentStreak(filled))
    }

    @Test
    fun streakTracking_handlesOutOfOrderDaysAndUnlocksZenMasterOnDaySeven() {
        val tracker = tracker()
        listOf(0L, 1L, 2L, 4L).forEach { day ->
            tracker.recordHighScore("aura-zen", 10, playedAtMs = dayTime(day))
        }
        var state = tracker.state.value
        assertEquals(3, state.longestStreakDays)
        assertEquals(1, state.currentStreakDays) // latest isolated day 4

        // Insert day 3 out of order to bridge into a 5-day streak ending at day 4.
        tracker.recordHighScore("aura-zen", 10, playedAtMs = dayTime(3))
        state = tracker.state.value
        assertEquals(5, state.longestStreakDays)
        assertEquals(5, state.currentStreakDays)
        assertEquals(5, state.achievement(XrWorldAchievementCatalog.ID_ZEN_MASTER)?.progress)
        assertFalse(state.achievement(XrWorldAchievementCatalog.ID_ZEN_MASTER)!!.unlocked)

        // Repeating the same day never inflates the streak.
        tracker.recordHighScore("aura-zen", 10, playedAtMs = dayTime(4) + 5_000L)
        state = tracker.state.value
        assertEquals(5, state.longestStreakDays)
        assertEquals(5, state.playedDayEpochs.size)

        tracker.recordHighScore("aura-zen", 10, playedAtMs = dayTime(5))
        val unlock = tracker.recordHighScore("aura-zen", 10, playedAtMs = dayTime(6))
        state = tracker.state.value
        assertEquals(7, state.longestStreakDays)
        assertEquals(1, unlock.newlyUnlocked.count {
            it.achievementId == XrWorldAchievementCatalog.ID_ZEN_MASTER
        })
        assertTrue(state.achievement(XrWorldAchievementCatalog.ID_ZEN_MASTER)!!.unlocked)

        // A later gap resets the current streak without losing the longest streak.
        tracker.recordHighScore("aura-zen", 10, playedAtMs = dayTime(10))
        state = tracker.state.value
        assertEquals(1, state.currentStreakDays)
        assertEquals(7, state.longestStreakDays)
    }

    // ── Live sessions ───────────────────────────────────────────────────────

    @Test
    fun startFinishSession_recordsElapsedDurationAndScore() {
        val tracker = tracker()
        assertFalse(tracker.startSession("unknown-world", 1_000L))
        assertNull(tracker.finishSession())

        assertTrue(tracker.startSession("Aura Pulse", 1_000L))
        assertEquals(XrActivePlaySession("aura-pulse", 1_000L), tracker.activeSessionSnapshot)
        assertFalse(tracker.startSession("aura-zen", 2_000L))

        val result = tracker.finishSession(score = 500, endedAtMs = 61_000L)
        assertNotNull(result)
        assertTrue(result!!.accepted)
        assertEquals("aura-pulse", result.worldId)
        assertNull(tracker.activeSessionSnapshot)
        val state = tracker.state.value
        assertEquals(1, state.totalSessions)
        assertEquals(60_000L, state.totalDurationMs)
        assertEquals(1L, state.totalMinutes)
        assertEquals(500, state.highScore("aura-pulse"))
        assertNull(tracker.finishSession(score = 1, endedAtMs = 100_000L))
    }

    @Test
    fun finishSession_clampsEndBeforeStartAndCancelSessionDiscardsIt() {
        val tracker = tracker()
        assertTrue(tracker.startSession("aura-solar", 50_000L))
        val result = tracker.finishSession(score = 0, endedAtMs = 10_000L)
        assertEquals(0L, result!!.state.totalDurationMs)
        assertEquals(1, result.state.totalSessions)

        assertTrue(tracker.startSession("aura-solar", 20_000L))
        assertTrue(tracker.cancelSession())
        assertFalse(tracker.cancelSession())
        assertNull(tracker.activeSessionSnapshot)
        assertEquals(1, tracker.state.value.totalSessions)
    }

    // ── Toast event flow ────────────────────────────────────────────────────

    @Test
    fun toastEvents_emitsEachNewUnlockExactlyOnce() = runTest {
        val tracker = tracker()
        // Visit 11 worlds first so the final Aura Pulse session unlocks two at once.
        XrWorldCatalog.ALL.filter { it.id != "aura-pulse" }.forEach { world ->
            tracker.recordSessionMinutes(world.id, 1, playedAtMs = dayTime(0))
        }
        assertTrue(tracker.state.value.toastHistory.isEmpty())

        val received = async(start = CoroutineStart.UNDISPATCHED) {
            tracker.toastEvents.take(2).toList()
        }
        val result = tracker.recordHighScore("aura-pulse", 12_000, playedAtMs = dayTime(1))
        assertEquals(2, result.newlyUnlocked.size)
        assertEquals(
            setOf(
                XrWorldAchievementCatalog.ID_120HZ_REFLEX,
                XrWorldAchievementCatalog.ID_WORLD_EXPLORER,
            ),
            result.newlyUnlocked.map { it.achievementId }.toSet(),
        )
        assertEquals(2, received.await().size)

        // Further qualifying actions emit nothing more.
        assertTrue(tracker.recordHighScore("aura-pulse", 50_000, playedAtMs = dayTime(2)).newlyUnlocked.isEmpty())
        assertEquals(2, tracker.state.value.toastHistory.size)
        assertEquals(2, tracker.state.value.toastHistory.map { it.achievementId }.toSet().size)
    }

    @Test
    fun toastEvents_singleUnlockEmitsOneToastWithCompletionPercent() = runTest {
        val tracker = tracker()
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            tracker.toastEvents.take(1).toList()
        }
        val result = tracker.recordSessionMinutes("aura-cinema", 90, playedAtMs = dayTime(0))
        assertEquals(1, result.newlyUnlocked.size)
        val event = received.await().single()
        assertEquals(XrWorldAchievementCatalog.ID_PROJECTIONIST, event.achievementId)
        assertEquals("Projectionist", event.title)
        assertEquals("aura-cinema", event.worldId)
        assertEquals(dayTime(0), event.unlockedAtMs)
        assertEquals(100f / 12f, event.completionPercent, 1e-4f)
        assertEquals(event, tracker.state.value.toastHistory.single())
    }

    // ── JSON save/restore ───────────────────────────────────────────────────

    @Test
    fun jsonRoundTrip_preservesStatsStreaksAndUnlockTimestampsWithoutReEmittingToasts() {
        val tracker = tracker()
        tracker.recordSessionMinutes("aura-pulse", 12, score = 12_000, playedAtMs = dayTime(0))
        tracker.recordSessionMinutes("aura-cinema", 90, score = 250, playedAtMs = dayTime(1))
        tracker.recordSessionMinutes("aura-zen", 5, score = 0, playedAtMs = dayTime(2))
        val original = tracker.state.value
        assertEquals(3, original.totalSessions)
        assertTrue(original.unlockedCount >= 2)

        now = BASE_TIME + 5_000L
        val json = tracker.exportJson()
        assertTrue(json.contains("\"schemaVersion\":1"))
        assertTrue(json.contains("\"state\""))
        assertFalse(json.contains("toastHistory"))
        assertEquals(emptyList<String>(), SpatialAchievementTracker.validateSnapshotJson(json))

        val pretty = tracker.saveJson(prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertEquals(emptyList<String>(), tracker.validateJson(pretty))

        val restoredTracker = SpatialAchievementTracker(clock = { now })
        val restored = restoredTracker.restoreJson(json)
        assertNotNull(restored)
        restored!!
        assertEquals(original.totalSessions, restored.totalSessions)
        assertEquals(original.totalDurationMs, restored.totalDurationMs)
        assertEquals(original.totalMinutes, restored.totalMinutes)
        assertEquals(original.totalScore, restored.totalScore)
        assertEquals(original.highScores, restored.highScores)
        assertEquals(original.sessionsByWorld, restored.sessionsByWorld)
        assertEquals(original.durationMsByWorld, restored.durationMsByWorld)
        assertEquals(original.playedDayEpochs, restored.playedDayEpochs)
        assertEquals(original.achievements, restored.achievements)
        assertEquals(original.unlockedCount, restored.unlockedCount)
        assertEquals(original.completionPercent, restored.completionPercent, 0f)
        assertEquals(original.longestStreakDays, restored.longestStreakDays)
        assertEquals(original.currentStreakDays, restored.currentStreakDays)
        assertTrue(restored.toastHistory.isEmpty())
        assertTrue(restoredTracker.state.value.toastHistory.isEmpty())
        assertNull(restoredTracker.activeSessionSnapshot)

        val prettyRestored = SpatialAchievementTracker.fromJson(pretty, clock = { now })
        assertNotNull(prettyRestored)
        assertEquals(restored, prettyRestored!!.state.value)

        // After restore, already unlocked achievements do not toast again.
        val again = restoredTracker.recordHighScore("aura-pulse", 20_000, playedAtMs = dayTime(3))
        assertTrue(again.newlyUnlocked.isEmpty())
        assertEquals(original.unlockedCount, restoredTracker.unlockedCount)
    }

    @Test
    fun constructor_loadsValidInitialSnapshotAndIgnoresInvalidOne() {
        val source = tracker()
        source.recordSessionMinutes("aura-beats", 10, score = 8_000, playedAtMs = dayTime(0))
        val json = source.exportJson()

        val loaded = SpatialAchievementTracker(clock = { now }, initialSnapshotJson = json)
        assertEquals(source.state.value.achievements, loaded.state.value.achievements)
        assertEquals(1, loaded.unlockedCount)

        val invalid = SpatialAchievementTracker(clock = { now }, initialSnapshotJson = "{not-json")
        assertEquals(0, invalid.state.value.totalSessions)
        assertEquals(0, invalid.unlockedCount)
        assertTrue(invalid.state.value.toastHistory.isEmpty())
    }

    @Test
    fun validateAndRestore_rejectMalformedUnsupportedAndTamperedSnapshots() {
        assertTrue(SpatialAchievementTracker.validateSnapshotJson("").isNotEmpty())
        assertTrue(SpatialAchievementTracker.validateSnapshotJson("   ").isNotEmpty())
        assertTrue(SpatialAchievementTracker.validateSnapshotJson("not json").isNotEmpty())
        assertTrue(SpatialAchievementTracker.validateSnapshotJson("[]").isNotEmpty())
        assertTrue(SpatialAchievementTracker.validateSnapshotJson("{}").isNotEmpty())
        assertTrue(SpatialAchievementTracker.validateSnapshotJson("{\"schemaVersion\":1}").isNotEmpty())
        assertNull(SpatialAchievementTracker.fromJson("{not-json"))

        val source = tracker()
        source.recordSessionMinutes("aura-cinema", 90, score = 200, playedAtMs = dayTime(0))
        val validState = tracker()
        validState.restoreJson(source.exportJson())!!
        val validSnapshot = XrAchievementSnapshot(
            schemaVersion = SpatialAchievementTracker.CURRENT_SCHEMA_VERSION,
            savedAtMs = 123L,
            state = validState.state.value.copy(toastHistory = emptyList()),
        )
        assertEquals(emptyList<String>(), SpatialAchievementTracker.validateSnapshotJson(SNAPSHOT_JSON.encodeToString(validSnapshot)))

        fun assertRejected(
            snapshot: XrAchievementSnapshot,
            expectedFragment: String,
        ) {
            val encoded = SNAPSHOT_JSON.encodeToString(snapshot)
            val errors = SpatialAchievementTracker.validateSnapshotJson(encoded)
            assertTrue(
                "Expected error containing '$expectedFragment' but got $errors",
                errors.any { it.contains(expectedFragment) },
            )
            assertNull(SpatialAchievementTracker.fromJson(encoded))

            val target = tracker()
            target.recordHighScore("aura-pulse", 500, playedAtMs = dayTime(0))
            val before = target.state.value
            assertNull(target.restoreJson(encoded))
            assertEquals(before, target.state.value)
            assertTrue(target.state.value.toastHistory.isEmpty())
        }

        assertRejected(validSnapshot.copy(schemaVersion = 2), "Unsupported schemaVersion")
        assertRejected(validSnapshot.copy(savedAtMs = -1L), "savedAtMs")
        assertRejected(
            validSnapshot.copy(state = validSnapshot.state.copy(totalSessions = -1)),
            "totalSessions must be non-negative",
        )
        assertRejected(
            validSnapshot.copy(state = validSnapshot.state.copy(totalDurationMs = -1L)),
            "totalDurationMs must be non-negative",
        )
        assertRejected(
            validSnapshot.copy(
                state = validSnapshot.state.copy(sessionsByWorld = mapOf("aura-unknown" to 1)),
            ),
            "Unknown world id",
        )
        assertRejected(
            validSnapshot.copy(
                state = validSnapshot.state.copy(highScores = mapOf("aura-cinema" to -5)),
            ),
            "must be positive",
        )
        assertRejected(
            validSnapshot.copy(state = validSnapshot.state.copy(totalSessions = 99)),
            "totalSessions does not equal",
        )
        assertRejected(
            validSnapshot.copy(state = validSnapshot.state.copy(totalDurationMs = 1L)),
            "totalDurationMs does not equal",
        )
        assertRejected(
            validSnapshot.copy(
                state = validSnapshot.state.copy(highScores = mapOf("aura-pulse" to 200)),
            ),
            "without a recorded session",
        )
        assertRejected(
            validSnapshot.copy(
                state = validSnapshot.state.copy(totalScore = 10L),
            ),
            "lower than the highest world score",
        )
        assertRejected(
            validSnapshot.copy(
                state = validSnapshot.state.copy(playedDayEpochs = listOf(1L, 0L)),
            ),
            "sorted ascending",
        )
        assertRejected(
            validSnapshot.copy(
                state = validSnapshot.state.copy(playedDayEpochs = listOf(0L, 0L)),
            ),
            "duplicates",
        )
        assertRejected(
            validSnapshot.copy(
                state = validSnapshot.state.copy(playedDayEpochs = listOf(-1L)),
            ),
            "non-negative",
        )

        // Missing/extra/duplicate/forged achievements.
        val state = validSnapshot.state
        assertRejected(
            validSnapshot.copy(state = state.copy(achievements = state.achievements.dropLast(1))),
            "Expected 12 achievements",
        )
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements + state.achievements.first(),
                ),
            ),
            "Duplicate achievement id",
        )
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements.mapIndexed { index, achievement ->
                        if (index == 0) achievement.copy(id = "unknown_achievement") else achievement
                    },
                ),
            ),
            "Unknown achievement id",
        )
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements.mapIndexed { index, achievement ->
                        if (index == 0) achievement.copy(
                            unlocked = true,
                            progress = achievement.target,
                            unlockedAtMs = 123L,
                        ) else achievement
                    },
                ),
            ),
            "unlocked without meeting its target",
        )
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements.mapIndexed { index, achievement ->
                        if (index == 0) achievement.copy(
                            unlocked = true,
                            progress = achievement.target,
                            unlockedAtMs = null,
                        ) else achievement
                    },
                ),
            ),
            "missing unlockedAtMs",
        )
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements.mapIndexed { index, achievement ->
                        if (index == 0) achievement.copy(unlocked = true, progress = achievement.target, unlockedAtMs = 5L)
                        else achievement
                    },
                ),
            ),
            "unlocked without meeting its target",
        )

        val lockedFirst = state.achievements.first()
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements.mapIndexed { index, achievement ->
                        if (index == 0) achievement.copy(progress = 11) else achievement
                    },
                ),
            ),
            "does not match tracked stats",
        )
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements.mapIndexed { index, achievement ->
                        if (index == 0) achievement.copy(target = lockedFirst.target + 1) else achievement
                    },
                ),
            ),
            "wrong target",
        )
        val unlocked = state.achievements.first { it.unlocked }
        assertRejected(
            validSnapshot.copy(
                state = state.copy(
                    achievements = state.achievements.map { achievement ->
                        if (achievement.id == unlocked.id) achievement.copy(worldId = "aura-pulse")
                        else achievement
                    },
                ),
            ),
            "wrong worldId",
        )
    }

    @Test
    fun restoreJson_acceptsCanonicalSnapshotWithUnknownJsonFieldsIgnored() {
        val source = tracker()
        source.recordSessionMinutes("aura-earth", 30, score = 6_000, playedAtMs = dayTime(0))
        val json = source.exportJson()
        val withExtra = json.dropLast(1) + ",\"futureField\":{\"version\":2}}"
        assertEquals(emptyList<String>(), SpatialAchievementTracker.validateSnapshotJson(withExtra))

        val restored = tracker().restoreJson(withExtra)
        assertNotNull(restored)
        assertTrue(restored!!.achievement(XrWorldAchievementCatalog.ID_ORBITAL_NAVIGATOR)!!.unlocked)
        assertEquals(6_000, restored.highScore("aura-earth"))
        assertEquals(30L, restored.minutesInWorld("aura-earth"))
    }
}
