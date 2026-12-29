package com.bloodaura.workspace

import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class SpatialWindowManagerTest {

    private fun manager(
        maxResident: Int = 5,
        reducedAllowance: Int = 3,
    ): Pair<SpatialWindowManager, AtomicInteger> {
        val counter = AtomicInteger(0)
        val mgr = SpatialWindowManager(
            idGenerator = { "win-${counter.incrementAndGet()}" },
            clock = { 10_000L + counter.get() * 10L },
            maxResidentWindows = maxResident,
            reducedWindowAllowance = reducedAllowance,
        )
        return mgr to counter
    }

    private fun openApp(
        mgr: SpatialWindowManager,
        index: Int,
        now: Long,
        kind: WindowKind = WindowKind.ANDROID_APP,
        slot: WindowSlot = WindowSlot.AUTO,
    ) = mgr.openWindow(
        OpenWindowRequest(
            title = "App $index",
            kind = kind,
            target = "com.example.app$index",
            slot = slot,
        ),
        nowMillis = now,
    )

    @Test
    fun openWindow_sixteenPlusSimultaneousWindows() {
        val (mgr, _) = manager(maxResident = 5, reducedAllowance = 3)
        var now = 1_000L
        val opened = (1..18).map { i ->
            now += 10
            openApp(mgr, i, now)
        }
        val state = mgr.state.value
        assertEquals(18, state.windows.size)
        assertEquals(18, state.windows.map { it.id }.toSet().size)
        assertEquals("win-18", state.focusedWindowId)
        assertEquals("App 18", state.focusedWindow?.title)
        assertEquals(18, opened.map { it.title }.toSet().size)

        // The newly opened window is auto-focused at dead centre of the FOV.
        val focused = state.windows.first { it.id == state.focusedWindowId }
        assertTrue(focused.focused)
        assertTrue(focused.audioFocus)
        assertEquals(0f, focused.pose.azimuthDeg, 0.01f)
        assertEquals(0f, focused.pose.elevationDeg, 0.01f)
        assertEquals(WindowLod.FULL, focused.lod)

        // Thermal budget: at most 5 full-rate + 3 reduced-rate windows stay resident.
        val full = state.windows.count { it.lod == WindowLod.FULL }
        val reduced = state.windows.count { it.lod == WindowLod.REDUCED }
        val hibernated = state.windows.count { it.lod == WindowLod.HIBERNATED }
        assertTrue("full=$full", full <= 5)
        assertTrue("resident=${full + reduced}", full + reduced <= 8)
        assertEquals(18, full + reduced + hibernated)
        assertTrue("most off-FOV apps should be hibernated, got $hibernated", hibernated >= 12)

        // No hibernated window is focused; all windows have valid keeper poses.
        assertTrue(state.windows.filter { it.lod == WindowLod.HIBERNATED }.none { it.focused })
        assertTrue(state.windows.all { it.pose.distanceMeters > 1.0f && it.pose.distanceMeters < 4.6f })
        // Each window reports a sensible refresh cap.
        assertEquals(120, focused.refreshCapHz)
        assertEquals(0, state.windows.first { it.lod == WindowLod.HIBERNATED }.refreshCapHz)
    }

    @Test
    fun focusWindow_bringsPanelToCenterAndKeepsItLive() {
        val (mgr, _) = manager()
        var now = 2_000L
        val opened = (1..6).map { i ->
            now += 10
            openApp(mgr, i, now)
        }
        val target = opened[1]
        mgr.refreshPowerStates(now + 10)
        val focused = mgr.focusWindow(target.id, now + 20)
        assertNotNull(focused)
        assertEquals(target.id, mgr.state.value.focusedWindowId)
        assertEquals(0f, focused!!.pose.x, 0.001f)
        assertEquals(0f, focused.pose.y, 0.001f)
        assertEquals(0f, focused.pose.yawDeg, 0.001f)
        assertEquals(0f, focused.pose.pitchDeg, 0.001f)
        assertTrue(focused.pose.z >= 1.2f)
        assertEquals(WindowLod.FULL, focused.lod)
        assertTrue(focused.focused && focused.audioFocus)
        // Exactly one focused window, and it ends up live.
        assertEquals(1, mgr.state.value.windows.count { it.focused })
        assertTrue(mgr.state.value.windows.count { it.lod == WindowLod.FULL } <= 5)
        // Unknown id is a no-op returning null.
        assertNull(mgr.focusWindow("does-not-exist", now + 30))
    }

    @Test
    fun pinWindow_isNeverHibernatedAndSurvivesLayouts() {
        val (mgr, _) = manager()
        var now = 3_000L
        val opened = (1..8).map { i ->
            now += 10
            openApp(mgr, i, now)
        }
        // Window 3 sits far off-FOV after opening 8 panels.
        val offAxis = opened[2]
        val beforePose = mgr.state.value.windows.first { it.id == offAxis.id }.pose
        val pinned = mgr.pinWindow(offAxis.id, AnchorMode.WORLD_6DOF, now + 5)!!
        assertTrue(pinned.pinned)
        assertEquals(AnchorMode.WORLD_6DOF, pinned.anchorMode)
        assertNotEquals(WindowLod.HIBERNATED, pinned.lod)
        assertTrue(pinned.isResident)
        assertEquals(beforePose, pinned.pose)

        // Arranging keeps a pinned world panel exactly where the user anchored it.
        val outcome = mgr.arrangeWorkspace(WorkspaceLayout.TIERED_WALL, nowMillis = now + 10)
        assertTrue(outcome.skippedPinnedIds.contains(offAxis.id))
        assertTrue(outcome.arrangedCount == 7)
        val afterArrange = mgr.state.value.windows.first { it.id == offAxis.id }
        assertEquals(beforePose, afterArrange.pose)
        assertTrue(afterArrange.pinned)
        assertNotEquals(WindowLod.HIBERNATED, afterArrange.lod)

        // Even when the pinned panel is minimized it is hibernated, not when visible.
        val unpinned = mgr.unpinWindow(offAxis.id, now + 20)!!
        assertFalse(unpinned.pinned)
        assertEquals(AnchorMode.WORLD_6DOF, unpinned.anchorMode)
        mgr.arrangeWorkspace(WorkspaceLayout.TIERED_WALL, nowMillis = now + 30)
        val afterUnpin = mgr.state.value.windows.first { it.id == offAxis.id }
        assertNotEquals(beforePose, afterUnpin.pose)
        // Unknown id returns null.
        assertNull(mgr.pinWindow("nope", AnchorMode.BODY_FOLLOW, now + 40))
    }

    @Test
    fun bodyFollowAndHeadHudPins_areKeptByArrange() {
        val (mgr, _) = manager()
        var now = 4_000L
        val a = openApp(mgr, 1, now)
        val b = openApp(mgr, 2, now + 10)
        mgr.moveResizeWindow(a.id, x = 1.0f, y = 0.2f, z = 2.0f, nowMillis = now + 20)
        val movedPose = mgr.state.value.windows.first { it.id == a.id }.pose
        mgr.pinWindow(a.id, AnchorMode.HEAD_HUD, now + 30)
        assertEquals(AnchorMode.HEAD_HUD, mgr.state.value.windows.first { it.id == a.id }.anchorMode)
        mgr.moveResizeWindow(b.id, x = -1.5f, y = -0.3f, z = 2.2f, nowMillis = now + 40)
        mgr.pinWindow(b.id, AnchorMode.BODY_FOLLOW, now + 50)
        assertEquals(AnchorMode.BODY_FOLLOW, mgr.state.value.windows.first { it.id == b.id }.anchorMode)
        mgr.arrangeWorkspace(WorkspaceLayout.PANORAMIC_ARC, nowMillis = now + 60)
        // Both pinned windows keep their poses because arrange preserves pinned anchors.
        assertEquals(movedPose, mgr.state.value.windows.first { it.id == a.id }.pose)
        assertEquals(2, mgr.state.value.windows.count { it.pinned })
    }

    @Test
    fun closeOperations_handleIdsTitlesAndPinnedProtection() {
        val (mgr, _) = manager()
        var now = 5_000L
        val chrome = mgr.openWindow(
            OpenWindowRequest("Google Chrome", WindowKind.ANDROID_APP, "com.android.chrome"),
            now,
        )
        val youtube = mgr.openWindow(
            OpenWindowRequest("YouTube", WindowKind.ANDROID_APP, "com.google.android.youtube"),
            now + 10,
        )
        val maps = mgr.openWindow(
            OpenWindowRequest("Google Maps", WindowKind.WEB_PANEL, "https://maps.google.com"),
            now + 20,
        )
        mgr.closeByTitleMatch("chrome", now + 30)
        assertEquals(listOf(youtube.id, maps.id), mgr.state.value.windows.map { it.id })
        assertEquals(maps.id, mgr.state.value.focusedWindowId)

        mgr.pinWindow(youtube.id, AnchorMode.WORLD_6DOF, now + 40)
        val closed = mgr.closeAllNonPinned(now + 50)
        assertEquals(listOf(maps.id), closed.map { it.id })
        assertEquals(listOf(youtube.id), mgr.state.value.windows.map { it.id })
        assertEquals(youtube.id, mgr.state.value.focusedWindowId)
        assertTrue(mgr.closeAllNonPinned(now + 60).isEmpty())
        assertTrue(mgr.closeByTitleMatch("   ").isEmpty())
        assertNull(mgr.closeWindow("missing", now + 70))

        val removed = mgr.closeWindow(youtube.id, now + 80)
        assertEquals(youtube.id, removed?.id)
        assertTrue(mgr.state.value.windows.isEmpty())
        assertNull(mgr.state.value.focusedWindowId)
    }

    @Test
    fun focusAfterClose_picksMostRecentlyFocusedRemainingWindow() {
        val (mgr, _) = manager()
        var now = 6_000L
        val a = openApp(mgr, 1, now)
        val b = openApp(mgr, 2, now + 10)
        val c = openApp(mgr, 3, now + 20)
        mgr.focusWindow(a.id, now + 100)
        mgr.focusWindow(b.id, now + 200)
        mgr.focusWindow(c.id, now + 300)
        mgr.closeWindow(c.id, now + 400)
        assertEquals(b.id, mgr.state.value.focusedWindowId)
        mgr.closeWindow(b.id, now + 500)
        assertEquals(a.id, mgr.state.value.focusedWindowId)
    }

    @Test
    fun moveResizeWindow_clampsScaleCurveAndFacesUser() {
        val (mgr, _) = manager()
        val w = openApp(mgr, 1, 7_000L)
        val moved = mgr.moveResizeWindow(
            windowId = w.id,
            x = 1.0f,
            y = 0.5f,
            z = 2.5f,
            scale = 9f,
            curveDeg = 99f,
            nowMillis = 7_010L,
        )!!
        assertEquals(1.0f, moved.pose.x, 0.001f)
        assertEquals(0.5f, moved.pose.y, 0.001f)
        assertEquals(2.5f, moved.pose.z, 0.001f)
        assertEquals(3.0f, moved.pose.scale, 0.001f)
        assertEquals(60f, moved.pose.curveDeg, 0.001f)
        // Re-aimed to face the user: yaw = atan2(x, z), pitch = -atan2(y, horizontalDist).
        assertEquals(Math.toDegrees(kotlin.math.atan2(1.0, 2.5)).toFloat(), moved.pose.yawDeg, 0.05f)
        assertEquals(
            -Math.toDegrees(kotlin.math.atan2(0.5, kotlin.math.hypot(1.0, 2.5))).toFloat(),
            moved.pose.pitchDeg,
            0.05f,
        )
        val shrunk = mgr.moveResizeWindow(w.id, scale = 0.01f, nowMillis = 7_020L)!!
        assertEquals(0.4f, shrunk.pose.scale, 0.001f)
        assertEquals(1.0f, shrunk.pose.x, 0.001f) // unchanged
        assertEquals(0f, mgr.moveResizeWindow(w.id, curveDeg = -20f, nowMillis = 7_030L)!!.pose.curveDeg, 0.001f)
        assertNull(mgr.moveResizeWindow("missing", x = 1f, nowMillis = 7_040L))
    }

    @Test
    fun openWindow_honorsSlotOverrideAndDimensionClamps() {
        val (mgr, _) = manager()
        openApp(mgr, 1, 8_000L)
        val right = openApp(mgr, 2, 8_010L, slot = WindowSlot.RIGHT)
        assertEquals(20f, right.pose.azimuthDeg, 0.05f)
        val upper = mgr.openWindow(
            OpenWindowRequest(
                title = "Upper",
                kind = WindowKind.WEB_PANEL,
                target = "https://example.com",
                slot = WindowSlot.UPPER,
                widthMeters = 99f,
                aspectRatio = 0.01f,
                curveDeg = -5f,
            ),
            8_020L,
        )
        assertEquals(12f, upper.pose.elevationDeg, 0.05f)
        assertEquals(4.0f, upper.pose.widthMeters, 0.001f)
        assertEquals(0.5f, upper.pose.aspectRatio, 0.001f)
        assertEquals(0f, upper.pose.curveDeg, 0.001f)
        val lower = openApp(mgr, 3, 8_030L, slot = WindowSlot.LOWER)
        assertEquals(-12f, lower.pose.elevationDeg, 0.05f)
        val center = openApp(mgr, 4, 8_040L, slot = WindowSlot.CENTER)
        assertEquals(0f, center.pose.azimuthDeg, 0.01f)
        assertEquals(0f, center.pose.elevationDeg, 0.01f)
    }

    @Test
    fun hibernation_keepsTwelveInFovPanelsWithinThermalBudget() {
        val (mgr, _) = manager(maxResident = 4, reducedAllowance = 2)
        var now = 9_000L
        repeat(12) { i ->
            now += 10
            openApp(mgr, i + 1, now)
        }
        mgr.arrangeWorkspace(WorkspaceLayout.TIERED_WALL, nowMillis = now + 10)
        val state = mgr.state.value
        assertEquals(12, state.windows.size)
        val full = state.windows.count { it.lod == WindowLod.FULL }
        val reduced = state.windows.count { it.lod == WindowLod.REDUCED }
        val hibernated = state.windows.count { it.lod == WindowLod.HIBERNATED }
        assertEquals(4, full)
        assertEquals(2, reduced)
        assertEquals(6, hibernated)
        assertEquals(6, state.windows.count { it.isResident })
        // Focused window is still live.
        assertEquals(WindowLod.FULL, state.focusedWindow!!.lod)

        // Focusing a hibernated panel wakes it (FULL) while respecting the budget.
        val sleeping = state.windows.first { it.lod == WindowLod.HIBERNATED }
        val woken = mgr.focusWindow(sleeping.id, now + 20)!!
        assertEquals(WindowLod.FULL, woken.lod)
        val after = mgr.state.value
        assertEquals(4, after.windows.count { it.lod == WindowLod.FULL })
        assertEquals(6, after.windows.count { it.isResident })
        assertEquals(1, after.windows.count { it.focused })
    }

    @Test
    fun minimize_hibernatesAndFocusRestores() {
        val (mgr, _) = manager()
        var now = 10_000L
        val a = openApp(mgr, 1, now)
        val b = openApp(mgr, 2, now + 10)
        val c = openApp(mgr, 3, now + 20)
        val minimized = mgr.setMinimized(a.id, true, now + 30)!!
        assertTrue(minimized.minimized)
        assertEquals(WindowLod.HIBERNATED, minimized.lod)
        assertNotEquals(a.id, mgr.state.value.focusedWindowId)
        assertNotNull(mgr.state.value.focusedWindow)

        val restored = mgr.focusWindow(a.id, now + 40)!!
        assertFalse(restored.minimized)
        assertEquals(WindowLod.FULL, restored.lod)
        assertEquals(a.id, mgr.state.value.focusedWindowId)
        assertNull(mgr.setMinimized("missing", true, now + 50))
    }

    @Test
    fun parkingUnfocusedWindow_leavesFocusedWindowRecordAndRecencyUntouched() {
        val (mgr, _) = manager()
        val a = openApp(mgr, 1, 20_000L)
        val b = openApp(mgr, 2, 20_010L)
        val c = openApp(mgr, 3, 20_020L)
        mgr.focusWindow(b.id, 20_030L)
        val focusedBefore = mgr.state.value.windows.first { it.id == b.id }
        assertEquals(20_030L, focusedBefore.lastFocusedAtMillis)

        val parked = mgr.setMinimized(c.id, true, 20_040L)!!
        assertTrue(parked.minimized)
        assertEquals(WindowLod.HIBERNATED, parked.lod)
        assertEquals(b.id, mgr.state.value.focusedWindowId)
        val focusedAfter = mgr.state.value.windows.first { it.id == b.id }
        assertSame(focusedBefore, focusedAfter)
        assertEquals(20_030L, focusedAfter.lastFocusedAtMillis)
        assertTrue(focusedAfter.focused && focusedAfter.audioFocus)
        assertEquals(1, mgr.state.value.windows.count { it.focused })

        // Parking an already parked window is also a no-op for the active record.
        val parkedAgain = mgr.setMinimized(c.id, true, 20_050L)!!
        assertSame(parked, parkedAgain)
        assertSame(focusedBefore, mgr.state.value.windows.first { it.id == b.id })

        // Restoring the parked window moves focus and stamps only the restored window.
        val restored = mgr.setMinimized(c.id, false, 20_060L)!!
        assertFalse(restored.minimized)
        assertTrue(restored.focused && restored.audioFocus)
        assertEquals(20_060L, restored.lastFocusedAtMillis)
        assertEquals(c.id, mgr.state.value.focusedWindowId)
        assertEquals(1, mgr.state.value.windows.count { it.focused })
        assertFalse(mgr.state.value.windows.first { it.id == b.id }.focused)
        assertFalse(mgr.state.value.windows.first { it.id == a.id }.focused)
    }

    @Test
    fun recenter_respectsPinnedFlagAndMovesFloatingPanels() {
        val (mgr, _) = manager()
        var now = 11_000L
        val a = openApp(mgr, 1, now)
        val b = openApp(mgr, 2, now + 10)
        val c = openApp(mgr, 3, now + 20)
        mgr.moveResizeWindow(a.id, x = 1.8f, y = 0.3f, z = 2.2f, nowMillis = now + 30)
        mgr.moveResizeWindow(b.id, x = -1.6f, y = -0.4f, z = 2.4f, nowMillis = now + 40)
        mgr.pinWindow(a.id, AnchorMode.WORLD_6DOF, now + 50)
        mgr.arrangeWorkspace(WorkspaceLayout.PANORAMIC_ARC, nowMillis = now + 60)
        mgr.moveResizeWindow(a.id, x = 2.0f, y = 0.0f, z = 2.0f, nowMillis = now + 70)
        // Push an unpinned panel far off the layout so recenter has work to do.
        mgr.moveResizeWindow(b.id, x = -2.0f, y = 0.2f, z = 1.0f, nowMillis = now + 75)
        val pinnedPose = mgr.state.value.windows.first { it.id == a.id }.pose
        assertEquals(2.0f, pinnedPose.x, 0.001f)

        // Recenter leaves world-pinned panels untouched.
        val movedWithoutPinned = mgr.recenter(includePinned = false, nowMillis = now + 80)
        assertTrue(movedWithoutPinned >= 1)
        assertEquals(pinnedPose, mgr.state.value.windows.first { it.id == a.id }.pose)
        // Focused window (c) is now dead centre.
        val focused = mgr.state.value.focusedWindow!!
        assertEquals(c.id, focused.id)
        assertEquals(0f, focused.pose.azimuthDeg, 0.01f)
        assertEquals(0f, focused.pose.elevationDeg, 0.01f)

        // Recenter including pinned re-seats the pinned panel in the layout.
        val movedWithPinned = mgr.recenter(includePinned = true, nowMillis = now + 90)
        assertTrue(movedWithPinned >= 1)
        assertNotEquals(pinnedPose, mgr.state.value.windows.first { it.id == a.id }.pose)
        assertTrue(mgr.state.value.windows.first { it.id == a.id }.pinned)
    }

    @Test
    fun arrangeWorkspace_allSixLayoutsAndErrorRanges() {
        val (mgr, _) = manager()
        var now = 12_000L
        repeat(6) { i ->
            now += 10
            openApp(mgr, i + 1, now)
        }
        for (layout in WorkspaceLayout.entries) {
            val outcome = mgr.arrangeWorkspace(layout, nowMillis = now + 10)
            assertEquals(layout, outcome.layout)
            assertEquals(layout.defaultRadiusMeters, outcome.radiusMeters, 0.001f)
            assertEquals(layout.defaultCurvatureDeg, outcome.curvatureDeg, 0.001f)
            assertEquals(6, outcome.arrangedCount)
            val state = mgr.state.value
            assertEquals(layout, state.layout)
            assertEquals(6, state.windows.size)
            val focused = state.focusedWindow!!
            assertEquals(0f, focused.pose.azimuthDeg, 0.02f)
            assertEquals(WindowLod.FULL, focused.lod)
            assertEquals(layout.defaultCurvatureDeg, focused.pose.curveDeg, 0.01f)
            assertTrue(
                "$layout curve out of bounds",
                state.windows.all { it.pose.curveDeg <= layout.defaultCurvatureDeg + 0.01f },
            )
        }
        // Explicit radius / curvature overrides are clamped into protocol bounds.
        val clamped = mgr.arrangeWorkspace(
            WorkspaceLayout.PANORAMIC_ARC,
            radiusMeters = 99f,
            curvatureDeg = 999f,
            nowMillis = now + 20,
        )
        assertEquals(4.5f, clamped.radiusMeters, 0.001f)
        assertEquals(60f, clamped.curvatureDeg, 0.001f)
        assertEquals(4.5f, mgr.state.value.layoutRadiusMeters, 0.001f)
        assertEquals(60f, mgr.state.value.layoutCurvatureDeg, 0.001f)
    }

    @Test
    fun restore_snapshotKeepsWindowsAndPoses() {
        val (mgr, _) = manager()
        var now = 13_000L
        val a = openApp(mgr, 1, now)
        now += 10
        val b = openApp(mgr, 2, now)
        mgr.moveResizeWindow(a.id, x = 0.8f, y = 0.1f, z = 2.3f, scale = 1.2f, curveDeg = 30f, nowMillis = now + 10)
        mgr.pinWindow(b.id, AnchorMode.WORLD_6DOF, now + 20)
        mgr.arrangeWorkspace(WorkspaceLayout.TIERED_WALL, nowMillis = now + 30)
        val saved = mgr.snapshotState()
        val (fresh, _) = manager()
        fresh.restore(saved, now + 100)
        assertEquals(saved.windows.size, fresh.state.value.windows.size)
        assertEquals(saved.windows.map { it.id }, fresh.state.value.windows.map { it.id })
        assertEquals(saved.windows.map { it.pose }, fresh.state.value.windows.map { it.pose })
        assertEquals(saved.layout, fresh.state.value.layout)
        assertEquals(saved.focusedWindowId, fresh.state.value.focusedWindowId)
        assertEquals(saved.activeWorldId, fresh.state.value.activeWorldId)
    }

    @Test
    fun openWindow_defaultKindDimensionsAndTitles() {
        val (mgr, _) = manager()
        val dp = mgr.openWindow(
            OpenWindowRequest("USB-C DP-In", WindowKind.DP_IN_STREAM, "dp_in"),
            nowMillis = 14_000L,
        )
        assertEquals(1.6f, dp.pose.widthMeters, 0.001f)
        assertEquals(16f / 9f, dp.pose.aspectRatio, 0.001f)
        val xr = mgr.openWindow(
            OpenWindowRequest("Blood Hunt", WindowKind.BLOOD_XR_WORLD, "blood-hunt", worldId = "blood-hunt", immersive = true),
            nowMillis = 14_010L,
        )
        assertEquals("blood-hunt", xr.worldId)
        assertTrue(xr.immersive)
        assertEquals("blood-hunt", mgr.state.value.activeWorldId)
        val media = mgr.openWindow(
            OpenWindowRequest("Cinema", WindowKind.MEDIA_PLAYER, "media:cinema"),
            nowMillis = 14_020L,
        )
        assertEquals(0.92f, media.pose.widthMeters, 0.001f)
        // Closing the world window clears the active world id.
        mgr.closeWindow(xr.id, 14_030L)
        assertNull(mgr.state.value.activeWorldId)
    }
}
