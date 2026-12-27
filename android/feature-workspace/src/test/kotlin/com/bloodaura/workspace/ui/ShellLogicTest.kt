package com.bloodaura.workspace.ui

import android.view.InputDevice
import androidx.compose.ui.geometry.Offset
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Everything the shell decides before it draws. */
class ShellLogicTest {
    private fun window(id: String, x: Float = 0f, minimized: Boolean = false, lod: WindowLod = WindowLod.FULL, aspect: Float = 16f / 9f) =
        SpatialWindow(
            id = id, title = id, kind = WindowKind.ANDROID_APP, target = id,
            pose = SpatialPose(x = x, z = 1.5f, aspectRatio = aspect), minimized = minimized, lod = lod,
        )

    private fun StagePlan.side(id: String) = placed.first { it.window.id == id }.side

    @Test fun windowsNeverOverlapOrLeaveTheStage() {
        val sizes = listOf(1232f to 600f, 1232f to 420f, 850f to 230f, 600f to 900f, 400f to 300f)
        for ((width, height) in sizes) for (count in 1..8) for (mode in AuraMode.entries) for (focus in 0 until count) {
            val windows = List(count) { window("w$it", x = (it % 5 - 2) * 0.7f, aspect = listOf(0.6f, 1.6f, 2.39f)[it % 3]) }
            val plan = StageLayout.plan(windows, "w$focus", mode, width, height)
            val where = "$count windows, $mode, ${width}x$height"
            assertEquals(where, windows.map { it.id }.toSet(), (plan.placed.map { it.window.id } + plan.shelf.map { it.id }).toSet())
            assertEquals(where, count, plan.placed.size + plan.shelf.size)
            assertEquals(where, "w$focus", plan.hero?.id)
            plan.placed.forEach {
                assertTrue("$where: ${it.bounds}", it.bounds.left >= -0.5f && it.bounds.top >= -0.5f && it.bounds.right <= width + 0.5f && it.bounds.bottom <= height + 0.5f)
            }
            plan.placed.forEachIndexed { i, a ->
                plan.placed.drop(i + 1).forEach { b -> assertFalse("$where: ${a.bounds} and ${b.bounds}", a.bounds.deflate(0.5f).overlaps(b.bounds.deflate(0.5f))) }
            }
        }
    }

    @Test fun shortScreensKeepRoomForTheTitle() {
        val plan = StageLayout.plan(listOf(window("mid"), window("other", 1f)), "mid", AuraMode.IMAX_CINEMA, 850f, 140f)
        assertTrue("${plan.placed.single().bounds}", plan.placed.single().bounds.width >= 400f)
    }

    @Test fun sidesFollowTheRoom() {
        val plan = StageLayout.plan(listOf(window("left", -1f), window("mid"), window("right", 1f)), "mid", AuraMode.COMMAND_CENTER, 1232f, 600f)
        assertEquals(StagePlan.Side.LEFT, plan.side("left"))
        assertEquals(StagePlan.Side.CENTER, plan.side("mid"))
        assertEquals(StagePlan.Side.RIGHT, plan.side("right"))
    }

    @Test fun parkedWindowsWaitOnTheShelfAndSleepingOnesGetWhatIsFree() {
        val sleeping = window("sleeping", 1f, lod = WindowLod.HIBERNATED)
        val plan = StageLayout.plan(listOf(window("mid"), window("parked", 1f, minimized = true), sleeping), "mid", AuraMode.COMMAND_CENTER, 1232f, 600f)
        assertEquals(listOf("parked"), plan.shelf.map { it.id })
        assertEquals(StagePlan.Side.RIGHT, plan.side("sleeping"))

        val crowded = StageLayout.plan(listOf(sleeping, window("a", 0.5f), window("b", 0.8f), window("mid")), "mid", AuraMode.COMMAND_CENTER, 1232f, 600f)
        assertEquals(listOf("sleeping"), crowded.shelf.map { it.id })
    }

    @Test fun aParkedWindowIsNeverTheHero() {
        val plan = StageLayout.plan(listOf(window("a", minimized = true), window("b")), "a", AuraMode.COMMAND_CENTER, 1232f, 600f)
        assertEquals("b", plan.hero?.id)
        assertNull(StageLayout.plan(listOf(window("a", minimized = true)), "a", AuraMode.COMMAND_CENTER, 1232f, 600f).hero)
    }

    @Test fun watchingShowsOnlyOneWindow() {
        val plan = StageLayout.plan(listOf(window("a"), window("b", 1f)), "a", AuraMode.IMAX_CINEMA, 1232f, 600f)
        assertEquals(1, plan.placed.size)
        assertEquals(listOf("b"), plan.shelf.map { it.id })
    }

    @Test fun droppingFocusesMovesOrDoesNothing() {
        val plan = StageLayout.plan(listOf(window("mid"), window("side", 1f)), "mid", AuraMode.COMMAND_CENTER, 1232f, 600f)
        val side = plan.placed.first { it.window.id == "side" }.bounds.center
        val hero = plan.placed.first { it.window.id == "mid" }.bounds.center
        fun drop(id: String, at: Offset) = StageLayout.drop(plan, id, at, 1232f, 600f)
        assertEquals(StageDrop.Stay, drop("side", side + Offset(8f, 8f)))
        assertEquals(StageDrop.Focus, drop("side", hero))
        assertEquals(StageDrop.Stay, drop("missing", hero))
        val left = drop("mid", Offset(60f, 300f)) as StageDrop.Move
        assertTrue(left.x < 0f)
        val up = drop("mid", Offset(616f, 20f)) as StageDrop.Move
        assertTrue(up.y > 0f)
        assertEquals(0f, up.x, 0.01f)
        val far = drop("mid", Offset(9000f, 300f)) as StageDrop.Move
        assertTrue("stays in view: ${far.x}", far.x.isFinite() && far.x < 2f)
    }

    @Test fun wheelHitsMatchWhereLabelsAre() {
        repeat(WheelGeometry.SLICES) { index ->
            val at = WheelGeometry.labelOffset(index)
            assertEquals(WheelGeometry.Hit.Slice(index), WheelGeometry.hit(230f + at.x * 230f, 230f + at.y * 230f, 460f))
        }
        assertEquals(WheelGeometry.Hit.Hub, WheelGeometry.hit(230f, 230f, 460f))
        assertEquals(WheelGeometry.Hit.Outside, WheelGeometry.hit(2f, 2f, 460f))
        assertEquals(WheelGeometry.SLICES, wheelSlices(AuraWorkspaceState()).size)
    }

    @Test fun wheelOffersTheOppositeOfNow() {
        val state = AuraWorkspaceState()
        assertTrue(wheelSlices(state).any { it.label == "Mute" })
        assertTrue(wheelSlices(state.copy(audio = state.audio.copy(muted = true))).any { it.label == "Unmute" })
        assertTrue(wheelSlices(state.copy(hardware = state.hardware.copy(dimmingLevel = 5))).any { it.label == "Tint: Clear" })
    }

    @Test fun launcherSearchLooksEverywhereAndRanksTitles() {
        val items = launcherItems(AuraLauncherDefaults.installedApps)
        assertEquals(items.size, items.map { it.id }.toSet().size)
        LauncherTab.entries.forEach { tab ->
            val shown = filterLauncher(items, tab, " ")
            assertTrue(tab.name, shown.isNotEmpty() && shown.all { it.tab == tab })
        }
        val hits = filterLauncher(items, LauncherTab.WORLDS, "YOU")
        assertTrue(hits.first().title.startsWith("You"))
        assertEquals("Steam Deck is found by what it plugs into", "USB-C input", filterLauncher(items, LauncherTab.APPS, "steam deck").single().title)
        assertTrue(filterLauncher(items, LauncherTab.APPS, "zzz").isEmpty())
    }

    @Test fun feedbackOnlyWhenThereIsSomethingToSay() {
        fun ok(summary: String = "done") = AuraCommandResult(true, summary)
        assertNull(feedbackFor(FocusWindowCommand("w"), ok()))
        assertEquals(Feedback("No such window", true), feedbackFor(FocusWindowCommand("w"), AuraCommandResult(false, "No such window")))
        assertEquals(Feedback("Saved “Desk”", false), feedbackFor(SaveWorkspaceSnapshotCommand(" Desk "), ok()))
        val missing = feedbackFor(OpenAppCommand("com.x"), ok("Opened X (placeholder panel; app launch unavailable)"))
        assertTrue(missing!!.problem)
    }

    @Test fun plainWords() {
        assertEquals("github.com", siteName("https://www.github.com/login?x=1"))
        assertEquals("Nothing open yet", openSummary(AuraWorkspaceState()))
        assertEquals("2 open, 1 parked", openSummary(AuraWorkspaceState(windows = listOf(window("a"), window("b", minimized = true)))))
        assertEquals("0:00", formatPlaybackClock(-4.0))
        assertEquals("9:05", formatPlaybackClock(545.9))
        assertEquals("1:02:03", formatPlaybackClock(3723.0))
        val cable = window("c").copy(kind = WindowKind.DP_IN_STREAM)
        assertEquals("USB-C input", cable.copy(title = "USB-C DP-In").displayTitle)
        assertEquals("Steam Deck", cable.copy(title = "DP-In · Steam Deck").displayTitle)
        assertEquals((0..5).toSet().size, (0..5).map(::dimmingName).toSet().size)
    }

    @Test fun onlyRealControllersCount() {
        assertTrue(isGameController(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK))
        assertFalse(isGameController(InputDevice.SOURCE_KEYBOARD))
        assertFalse(isGameController(InputDevice.SOURCE_MOUSE))
        assertFalse(isGameController(InputDevice.SOURCE_TOUCHSCREEN))
    }
}
