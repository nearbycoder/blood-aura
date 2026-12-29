package com.bloodaura.workspace

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialWindowManagerHotPathTest {

    private fun manager(maxResident: Int = 5): SpatialWindowManager {
        var nextId = 0
        var nextClock = 10_000L
        return SpatialWindowManager(
            clock = { nextClock += 10L; nextClock },
            idGenerator = { "win-${++nextId}" },
            maxResidentWindows = maxResident,
        )
    }

    private fun openApp(
        mgr: SpatialWindowManager,
        title: String,
        now: Long,
        kind: WindowKind = WindowKind.ANDROID_APP,
        worldId: String? = null,
    ) = mgr.openWindow(
        OpenWindowRequest(
            title = title,
            kind = kind,
            target = "target-$title",
            worldId = worldId,
        ),
        nowMillis = now,
    )

    private fun openWorld(
        mgr: SpatialWindowManager,
        worldId: String,
        now: Long,
    ) = openApp(
        mgr = mgr,
        title = "World $worldId",
        now = now,
        kind = WindowKind.BLOOD_XR_WORLD,
        worldId = worldId,
    )

    @Test
    fun restoringAlreadyVisibleWindow_doesNotStealFocusOrRecency() {
        val mgr = manager()
        val a = openApp(mgr, "A", 1_000L)
        val b = openApp(mgr, "B", 1_010L)
        openApp(mgr, "C", 1_020L)
        mgr.focusWindow(a.id, 1_100L)

        val focusedBefore = mgr.state.value.windows.first { it.id == a.id }
        val visibleBefore = mgr.state.value.windows.first { it.id == b.id }
        val returned = mgr.setMinimized(b.id, minimized = false, nowMillis = 1_200L)!!

        assertFalse(returned.minimized)
        assertEquals(a.id, mgr.state.value.focusedWindowId)
        assertEquals(1_100L, mgr.state.value.windows.first { it.id == a.id }.lastFocusedAtMillis)
        assertTrue(mgr.state.value.windows.first { it.id == a.id }.focused)
        assertSame(visibleBefore, returned)
        assertSame(focusedBefore, mgr.state.value.windows.first { it.id == a.id })
    }

    @Test
    fun closingActiveWorld_fallsBackToMostRecentlyFocusedRemainingWorld() {
        val mgr = manager()
        val a = openWorld(mgr, "world-a", 2_000L)
        val b = openWorld(mgr, "world-b", 2_010L)
        openWorld(mgr, "world-c", 2_020L)
        mgr.focusWindow(b.id, 2_100L)
        mgr.setActiveWorldId("world-a")

        mgr.closeWindow(a.id, 2_200L)

        assertEquals("world-b", mgr.state.value.activeWorldId)
        assertEquals(b.id, mgr.state.value.focusedWindowId)
    }

    @Test
    fun closeAllNonPinned_fallsBackToRemainingPinnedWorld() {
        val mgr = manager()
        val worldA = openWorld(mgr, "world-a", 3_000L)
        val worldB = openWorld(mgr, "world-b", 3_010L)
        openApp(mgr, "Notes", 3_020L)
        mgr.pinWindow(worldB.id, AnchorMode.WORLD_6DOF, 3_030L)
        mgr.setActiveWorldId("world-a")

        val closed = mgr.closeAllNonPinned(3_100L)

        assertTrue(closed.any { it.id == worldA.id })
        assertEquals(listOf(worldB.id), mgr.state.value.windows.map { it.id })
        assertEquals("world-b", mgr.state.value.activeWorldId)
    }

    @Test
    fun largeRoomNoOpParkAndPowerRefresh_keepSnapshotIdentity() {
        val mgr = manager(maxResident = 4)
        var now = 4_000L
        val windows = (1..24).map { index ->
            now += 10L
            openApp(mgr, "App $index", now)
        }
        val parkedId = windows.first().id
        mgr.setMinimized(parkedId, minimized = true, nowMillis = now + 10L)
        val snapshotBefore = mgr.snapshotState()
        val parkedBefore = snapshotBefore.windows.first { it.id == parkedId }
        assertEquals(WindowLod.HIBERNATED, parkedBefore.lod)

        val parkedAgain = mgr.setMinimized(parkedId, minimized = true, nowMillis = now + 20L)!!
        assertSame(parkedBefore, parkedAgain)
        assertSame(snapshotBefore, mgr.snapshotState())

        mgr.refreshPowerStates(nowMillis = now + 30L)
        assertSame(snapshotBefore, mgr.snapshotState())
    }

    @Test
    fun noOpPinImmersiveAndUnpin_keepSnapshotIdentity() {
        val mgr = manager()
        val a = openApp(mgr, "A", 5_000L)
        openApp(mgr, "B", 5_010L)

        mgr.pinWindow(a.id, AnchorMode.WORLD_6DOF, 5_020L)
        val pinnedSnapshot = mgr.snapshotState()
        mgr.pinWindow(a.id, AnchorMode.WORLD_6DOF, 5_030L)
        assertSame(pinnedSnapshot, mgr.snapshotState())

        mgr.setImmersive(a.id, immersive = true)
        val immersiveSnapshot = mgr.snapshotState()
        mgr.setImmersive(a.id, immersive = true)
        assertSame(immersiveSnapshot, mgr.snapshotState())

        mgr.unpinWindow(a.id, 5_040L)
        val unpinnedSnapshot = mgr.snapshotState()
        mgr.unpinWindow(a.id, 5_050L)
        assertSame(unpinnedSnapshot, mgr.snapshotState())
    }

    @Test
    fun closeByTitleMatch_publishesOneBatchUpdateAndKeepsFocus() = runBlocking {
        val mgr = manager()
        val firstMatch = openApp(mgr, "Match One", 6_000L)
        val keep = openApp(mgr, "Keep Me", 6_010L)
        openApp(mgr, "Match Two", 6_020L)
        mgr.focusWindow(firstMatch.id, 6_100L)

        val emissions = mutableListOf<WindowManagerState>()
        val job = launch(Dispatchers.Unconfined) {
            mgr.state.collect { emissions += it }
        }
        assertEquals(1, emissions.size)

        val closed = mgr.closeByTitleMatch("match", 6_200L)

        assertEquals(2, closed.size)
        assertEquals(listOf(keep.id), mgr.state.value.windows.map { it.id })
        assertEquals(keep.id, mgr.state.value.focusedWindowId)
        assertEquals(2, emissions.size)
        job.cancel()
    }

    @Test
    fun invalidOverridesCannotEscapeTheSolverOrPoisonSubsequentSnapshots() {
        val mgr = manager()
        val app = mgr.openWindow(
            OpenWindowRequest("Player", WindowKind.ANDROID_APP, "media", widthMeters = Float.NaN,
                aspectRatio = Float.NaN, curveDeg = Float.NaN),
        )
        assertTrue(app.pose.curveDeg.isFinite())
        val resized = mgr.moveResizeWindow(app.id, scale = Float.NaN, curveDeg = Float.NaN)!!
        assertEquals(app.pose.scale, resized.pose.scale)
        assertEquals(app.pose.curveDeg, resized.pose.curveDeg)
        val layout = WorkspaceLayout.CINEMA_HERO
        val result = mgr.arrangeWorkspace(layout, Float.NaN, Float.NaN)
        assertEquals(layout.defaultRadiusMeters, result.radiusMeters)
        assertEquals(layout.defaultCurvatureDeg, mgr.snapshotState().layoutCurvatureDeg)
    }

    @Test
    fun residentSelectionMatchesStableSortAcrossTiesPinsAndParkedWindows() {
        val random = kotlin.random.Random(731)
        for ((maxFull, reduced) in listOf(1 to 0, 5 to 3, 3 to Int.MAX_VALUE, 12 to 6)) {
            val mgr = SpatialWindowManager(maxResidentWindows = maxFull, reducedWindowAllowance = reduced)
            repeat(80) { round ->
                val windows = List(5 + round) { i ->
                    SpatialWindow(
                        id = "w$i", title = "Window $i", kind = WindowKind.ANDROID_APP, target = "app$i",
                        pinned = random.nextInt(8) == 0, minimized = random.nextInt(5) == 0,
                        lastFocusedAtMillis = random.nextLong(4), createdAtMillis = random.nextLong(5),
                        pose = SpatialPose(x = random.nextInt(-5, 6) / 2f, y = random.nextInt(-3, 4) / 2f,
                            z = if (random.nextBoolean()) 2f else -1f),
                    )
                }
                val focus = windows.firstOrNull { !it.minimized }
                mgr.restore(WindowManagerState(windows = windows, focusedWindowId = focus?.id))
                val expected = windows.associate { it.id to WindowLod.HIBERNATED }.toMutableMap()
                var full = 0
                var live = 0
                fun assign(window: SpatialWindow, lod: WindowLod) {
                    expected[window.id] = lod
                    if (lod == WindowLod.FULL) full++
                    live++
                }
                if (focus != null) assign(focus, WindowLod.FULL)
                val rest = windows.filter { it !== focus && !it.minimized }
                for (pin in rest.filter { it.pinned }) {
                    val visible = !AuraHardwareProfile.isPanelOutsideFov(pin.pose, 0f)
                    assign(pin, if (visible && full < maxFull) WindowLod.FULL else WindowLod.REDUCED)
                }
                val candidates = rest.filter { !it.pinned && !AuraHardwareProfile.isPanelOutsideFov(it.pose, 0f) }
                    .sortedWith(compareByDescending<SpatialWindow> { it.lastFocusedAtMillis }
                        .thenByDescending { it.createdAtMillis })
                for (candidate in candidates) when {
                    full < maxFull -> assign(candidate, WindowLod.FULL)
                    live < maxFull.toLong() + reduced -> assign(candidate, WindowLod.REDUCED)
                    else -> break
                }
                assertEquals("budget $maxFull + $reduced, round $round", expected, mgr.windows.associate { it.id to it.lod })
                assertEquals(listOfNotNull(focus?.id), mgr.windows.filter { it.focused }.map { it.id })
                assertEquals(listOfNotNull(focus?.id), mgr.windows.filter { it.audioFocus }.map { it.id })
            }
        }
    }
}
