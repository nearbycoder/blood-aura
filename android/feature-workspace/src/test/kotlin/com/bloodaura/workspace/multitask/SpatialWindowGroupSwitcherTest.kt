package com.bloodaura.workspace.multitask

import com.bloodaura.core.protocol.SpatialPose
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 14 Agent W14-16 coverage: virtual spatial window-group switcher — up to
 * 8 named rooms with per-room window poses/curves/z-order, dimming, refresh
 * rate and focus, instant + cyclic gesture switching, window moves between
 * rooms, sticky across-all-rooms widgets, and JSON persistence.
 */
class SpatialWindowGroupSwitcherTest {

    private fun pose(
        yawDeg: Float = 0f,
        elevationDeg: Float = 0f,
        radiusMeters: Float = 2.1f,
        curveDeg: Float = 24f,
        widthMeters: Float = 0.68f,
    ): SpatialPose = SpatialPose.fromSpherical(
        yawDeg = yawDeg,
        elevationDeg = elevationDeg,
        radiusMeters = radiusMeters,
        widthMeters = widthMeters,
        aspectRatio = 16f / 10f,
        curveDeg = curveDeg,
        scale = 1f,
    )

    private fun switcher(clock: () -> Long = { 1_000L }): SpatialWindowGroupSwitcher =
        SpatialWindowGroupSwitcher(clock = clock)

    // ── Defaults & initialisation ───────────────────────────────────────────

    @Test
    fun defaults_seedFourNamedRoomsWithTunedSettings() {
        val sw = switcher()
        assertEquals(listOf("work", "cinema", "gaming", "travel"), sw.rooms.map { it.id })
        assertEquals(listOf("Work", "Cinema", "Gaming", "Travel"), sw.rooms.map { it.name })
        assertEquals("work", sw.activeRoomId)
        assertEquals(0, sw.activeRoomIndex)
        assertEquals(sw.rooms[0], sw.activeRoom)
        assertEquals(0, sw.state.value.switchCount)
        assertNull(sw.state.value.lastSwitchedAtMillis)
        assertTrue(sw.stickyWidgets.isEmpty())
        assertNull(sw.activeFocusWindowId)
        assertTrue(sw.canAddRoom)

        val byId = sw.rooms.associateBy { it.id }
        assertEquals(2, byId.getValue("work").dimmingLevel)
        assertEquals(90, byId.getValue("work").refreshRateHz)
        assertEquals(5, byId.getValue("cinema").dimmingLevel)
        assertEquals(90, byId.getValue("cinema").refreshRateHz)
        assertEquals(4, byId.getValue("gaming").dimmingLevel)
        assertEquals(120, byId.getValue("gaming").refreshRateHz)
        assertEquals(1, byId.getValue("travel").dimmingLevel)
        assertEquals(90, byId.getValue("travel").refreshRateHz)
        assertTrue(sw.rooms.all { it.windows.isEmpty() && it.focusedWindowId == null })
    }

    @Test
    fun initialization_sanitizesRoomsDuplicatesAndStoredValues() {
        val rooms = (1..10).map { i ->
            WindowGroupRoom(
                id = " room-$i ",
                name = if (i == 1) "   " else "Room $i",
                windows = listOf(
                    WindowGroupPlacement(
                        windowId = "w-$i",
                        pose = pose(curveDeg = 10f),
                        curveDeg = 180f,
                        zOrder = -5,
                        sticky = true,
                    ),
                    WindowGroupPlacement("w-$i", pose(), curveDeg = 5f, zOrder = 4),
                    WindowGroupPlacement("  ", pose()),
                    WindowGroupPlacement("bad-pose", SpatialPose(x = Float.NaN), curveDeg = 5f),
                ),
                dimmingLevel = if (i == 1) 99 else -3,
                refreshRateHz = if (i == 1) 200 else 10,
                focusedWindowId = if (i == 1) "missing" else "w-$i",
            )
        } + WindowGroupRoom(id = "room-1", name = "Duplicate")

        val sw = SpatialWindowGroupSwitcher(
            initialRooms = rooms,
            initialActiveRoomId = "does-not-exist",
            initialStickyWidgets = listOf(
                StickyRoomWidget(
                    widgetId = "clock",
                    label = "  Clock  ",
                    pose = pose(curveDeg = 5f),
                    curveDeg = 90f,
                    zOrder = -1,
                ),
                StickyRoomWidget("clock", label = "Duplicate"),
                StickyRoomWidget("bad", pose = SpatialPose(y = Float.POSITIVE_INFINITY)),
            ),
            clock = { 10L },
        )

        assertEquals(8, sw.rooms.size)
        assertEquals((1..8).map { "room-$it" }, sw.rooms.map { it.id })
        assertEquals("room-1", sw.activeRoomId)
        assertEquals(0, sw.activeRoomIndex)

        val room = sw.rooms[0]
        assertEquals("room-1", room.name)
        assertEquals(listOf("w-1"), room.windowIds)
        val placement = room.windows.single()
        assertEquals(60f, placement.curveDeg, 0f)
        assertEquals(60f, placement.pose.curveDeg, 0f)
        assertEquals(0, placement.zOrder)
        assertFalse(placement.sticky)
        assertEquals("w-1", placement.windowId)
        assertEquals("w-1", room.focusedWindowId)
        assertEquals(5, room.dimmingLevel)
        assertEquals(120, room.refreshRateHz)

        val second = sw.rooms[1]
        assertEquals(0, second.dimmingLevel)
        assertEquals(72, second.refreshRateHz)
        assertEquals("w-2", second.focusedWindowId)

        assertEquals(1, sw.stickyWidgets.size)
        val sticky = sw.stickyWidgets.single()
        assertEquals("clock", sticky.widgetId)
        assertEquals("Clock", sticky.label)
        assertEquals(60f, sticky.curveDeg, 0f)
        assertEquals(60f, sticky.pose.curveDeg, 0f)
        assertEquals(0, sticky.zOrder)
    }

    @Test
    fun initialization_emptyOrAllInvalidRoomsFallBackToDefaults() {
        val empty = SpatialWindowGroupSwitcher(initialRooms = emptyList())
        assertEquals(4, empty.rooms.size)
        assertEquals("work", empty.activeRoomId)

        val invalid = SpatialWindowGroupSwitcher(
            initialRooms = listOf(WindowGroupRoom(id = "   ", name = "Blank")),
        )
        assertEquals(4, invalid.rooms.size)
        assertEquals("work", invalid.activeRoomId)
    }

    // ── Room CRUD & cap ─────────────────────────────────────────────────────

    @Test
    fun addRoom_enforcesCapUniqueIdsAndSanitizesWindows() {
        val sw = switcher()
        val studio = sw.addRoom(
            name = "Reading",
            dimmingLevel = 3,
            refreshRateHz = 73,
            windows = listOf(
                WindowGroupPlacement("book", pose(yawDeg = -15f), curveDeg = 35f, zOrder = 2, title = " Book "),
                WindowGroupPlacement("notes", pose(yawDeg = 15f), curveDeg = 20f, zOrder = 7),
                WindowGroupPlacement("book", pose(), zOrder = 9),
                WindowGroupPlacement("bad", pose = SpatialPose(z = Float.NaN)),
            ),
        )
        assertNotNull(studio)
        val room = studio!!
        assertEquals("reading", room.id)
        assertEquals("Reading", room.name)
        assertEquals(3, room.dimmingLevel)
        assertEquals(72, room.refreshRateHz)
        assertEquals(listOf("book", "notes"), room.windowIds)
        assertEquals("Book", room.window("book")?.title)
        assertEquals("notes", room.focusedWindowId) // frontmost z-order wins
        assertEquals(5, sw.rooms.size)
        assertTrue(sw.rooms.any { it.id == "reading" })

        // Explicit ids are slugified.
        val explicit = sw.addRoom(name = "Night Desk", id = "Night Desk 2")
        assertEquals("night-desk-2", explicit?.id)
        // Duplicate explicit id rejected.
        assertNull(sw.addRoom(name = "Another", id = "reading"))
        // Missing id derives a unique suffix from the name.
        val anotherReading = sw.addRoom(name = "Reading")
        assertEquals("reading-2", anotherReading?.id)
        assertEquals(7, sw.rooms.size)

        // Blank name / blank explicit id rejected.
        assertNull(sw.addRoom(name = "   "))
        assertNull(sw.addRoom(name = "No Id", id = "   "))

        // Fill to the 8-room cap, then reject further additions.
        val eighth = sw.addRoom(name = "Eighth")
        assertNotNull(eighth)
        assertEquals(8, sw.rooms.size)
        assertFalse(sw.canAddRoom)
        assertNull(sw.addRoom(name = "Ninth"))
        assertNull(sw.addRoom(name = "Slot", id = "slot"))
        assertEquals(8, sw.rooms.size)
    }

    @Test
    fun updateRoom_clampsDimmingNormalizesRefreshAndRenames() {
        val sw = switcher()
        val updated = sw.updateRoom(
            roomId = "gaming",
            name = "  Esports Arena ",
            dimmingLevel = 99,
            refreshRateHz = 100,
        )
        assertNotNull(updated)
        assertEquals("gaming", updated?.id)
        assertEquals("Esports Arena", updated?.name)
        assertEquals(5, updated?.dimmingLevel)
        assertEquals(90, updated?.refreshRateHz)
        assertEquals(updated, sw.rooms.first { it.id == "gaming" })

        // Individual setters with clamping / snapping.
        assertEquals(0, sw.setDimmingLevel(-7, "gaming")?.dimmingLevel)
        assertEquals(5, sw.setDimmingLevel(12, "gaming")?.dimmingLevel)
        assertEquals(120, sw.setRefreshRate(200, "gaming")?.refreshRateHz)
        assertEquals(72, sw.setRefreshRate(50, "gaming")?.refreshRateHz)
        assertEquals(72, sw.setRefreshRate(72, "gaming")?.refreshRateHz)
        assertEquals(90, sw.setRefreshRate(90, "gaming")?.refreshRateHz)
        assertEquals(120, sw.setRefreshRate(120, "gaming")?.refreshRateHz)
        assertEquals(72, sw.setRefreshRate(73, "gaming")?.refreshRateHz)
        assertEquals(120, sw.setRefreshRate(111, "gaming")?.refreshRateHz)
        assertEquals(120, sw.setRefreshRate(Int.MAX_VALUE, "gaming")?.refreshRateHz)
        assertEquals(72, sw.setRefreshRate(Int.MIN_VALUE, "gaming")?.refreshRateHz)

        // Setters default to the active room; blank rename is ignored.
        sw.switchRoom("work")
        assertEquals(0, sw.setDimmingLevel(0)?.dimmingLevel)
        assertEquals(120, sw.setRefreshRate(120)?.refreshRateHz)
        assertEquals("work", sw.activeRoomId)
        assertEquals("Work", sw.updateRoom(name = "   ", dimmingLevel = 3)?.name)
        assertEquals(3, sw.activeRoom?.dimmingLevel)
        assertEquals(120, sw.activeRoom?.refreshRateHz)

        // Unknown rooms rejected.
        assertNull(sw.updateRoom(roomId = "missing", dimmingLevel = 3))
        assertNull(sw.setDimmingLevel(3, "missing"))
        assertNull(sw.setRefreshRate(90, "missing"))
    }

    @Test
    fun removeRoom_keepsAtLeastOneReassignsActiveAndFreesCapacity() {
        val sw = switcher()
        sw.saveWindowPlacement("work-win", pose())
        sw.switchRoom("cinema")
        sw.saveWindowPlacement("cinema-win", pose())

        // Remove a non-active room.
        assertEquals("work", sw.removeRoom("work")?.id)
        assertEquals("cinema", sw.activeRoomId)
        assertEquals(3, sw.rooms.size)
        assertNull(sw.removeRoom("missing"))

        // Remove the active room -> next room at the same ring position.
        sw.switchRoom("gaming")
        sw.saveWindowPlacement("game", pose())
        assertEquals("gaming", sw.removeRoom("gaming")?.id)
        assertEquals(listOf("cinema", "travel"), sw.rooms.map { it.id })
        assertEquals("travel", sw.activeRoomId)
        assertNull(sw.activeFocusWindowId)

        // Removing the active last room wraps to the first remaining room.
        sw.saveWindowPlacement("travel-win", pose())
        assertEquals("travel", sw.removeRoom("travel")?.id)
        assertEquals("cinema", sw.activeRoomId)
        assertEquals("cinema-win", sw.activeFocusWindowId)

        // Final room cannot be removed, and removing frees room cap capacity.
        assertNull(sw.removeRoom("cinema"))
        assertEquals(1, sw.rooms.size)
        assertTrue(sw.canAddRoom)
        assertNotNull(sw.addRoom("Fresh Start"))
        assertEquals(2, sw.rooms.size)
    }

    // ── Switching ───────────────────────────────────────────────────────────

    @Test
    fun switchRoom_isInstantTracksMetadataAndIgnoresUnknownRooms() {
        var now = 100L
        val sw = switcher { now }
        assertEquals("cinema", sw.switchRoom("cinema")?.id)
        assertEquals("cinema", sw.activeRoomId)
        assertEquals(1, sw.activeRoomIndex)
        assertEquals(1, sw.state.value.switchCount)
        assertEquals(100L, sw.state.value.lastSwitchedAtMillis)

        // Re-selecting the active room is a metadata no-op.
        now = 250L
        assertEquals("cinema", sw.switchRoom("cinema")?.id)
        assertEquals(1, sw.state.value.switchCount)
        assertEquals(100L, sw.state.value.lastSwitchedAtMillis)

        // Trimmed ids are accepted.
        assertEquals("gaming", sw.switchRoom(" gaming ")?.id)
        assertEquals(2, sw.state.value.switchCount)
        assertEquals(250L, sw.state.value.lastSwitchedAtMillis)
        assertEquals("travel", sw.switchRoom("travel")?.id)

        // Unknown room returns null without changing state.
        assertNull(sw.switchRoom("nonexistent"))
        assertEquals("travel", sw.activeRoomId)
        assertEquals(3, sw.state.value.switchCount)
        assertEquals(250L, sw.state.value.lastSwitchedAtMillis)
    }

    @Test
    fun nextAndPreviousRoom_cycleAndWrapAround() {
        val sw = switcher()
        assertEquals("cinema", sw.nextRoom()?.id)
        assertEquals("gaming", sw.nextRoom()?.id)
        assertEquals("travel", sw.nextRoom()?.id)
        assertEquals("work", sw.nextRoom()?.id) // wrap forward
        assertEquals("travel", sw.previousRoom()?.id) // wrap backward
        assertEquals("gaming", sw.previousRoom()?.id)
        assertEquals("cinema", sw.previousRoom()?.id)
        assertEquals("work", sw.previousRoom()?.id)
        assertEquals(8, sw.state.value.switchCount)
        assertEquals("work", sw.activeRoomId)
    }

    @Test
    fun nextAndPreviousRoom_withSingleRoomRemainAndDoNotCountSwitch() {
        val sw = switcher()
        assertNotNull(sw.removeRoom("cinema"))
        assertNotNull(sw.removeRoom("gaming"))
        assertNotNull(sw.removeRoom("travel"))
        assertEquals(1, sw.rooms.size)
        assertEquals("work", sw.nextRoom()?.id)
        assertEquals("work", sw.previousRoom()?.id)
        assertEquals(0, sw.state.value.switchCount)
        assertNull(sw.state.value.lastSwitchedAtMillis)
    }

    @Test
    fun gestureSwipe_mapsHorizontalDeltaToCyclicSwitching() {
        var now = 10L
        val sw = switcher { now }
        // Content moves left (negative delta) -> next room.
        assertEquals("cinema", sw.onGestureSwipe(-0.35f)?.id)
        now = 20L
        assertEquals("gaming", sw.onGestureSwipe(-0.05f)?.id)
        // Content moves right -> previous room.
        now = 30L
        assertEquals("cinema", sw.onGestureSwipe(0.4f)?.id)

        // Tiny / non-finite deltas are ignored.
        assertNull(sw.onGestureSwipe(0.0004f))
        assertNull(sw.onGestureSwipe(-0.0004f))
        assertNull(sw.onGestureSwipe(0f))
        assertNull(sw.onGestureSwipe(Float.NaN))
        assertNull(sw.onGestureSwipe(Float.POSITIVE_INFINITY))
        assertEquals("cinema", sw.activeRoomId)
        assertEquals(3, sw.state.value.switchCount)
        assertEquals(30L, sw.state.value.lastSwitchedAtMillis)

        // Right swipe from the first room wraps backward to the last.
        assertEquals("work", sw.switchRoom("work")?.id)
        now = 40L
        assertEquals("travel", sw.onGestureSwipe(0.2f)?.id)
        assertEquals("travel", sw.activeRoomId)
        assertEquals(40L, sw.state.value.lastSwitchedAtMillis)
    }

    // ── Window placements & focus ───────────────────────────────────────────

    @Test
    fun saveWindowPlacement_remembersPoseCurveZOrderAndFocusPerRoom() {
        val sw = switcher()
        val draftPose = pose(yawDeg = -25f, elevationDeg = 5f, radiusMeters = 2.4f, curveDeg = 24f)
        val a = sw.saveWindowPlacement(
            windowId = "editor",
            pose = draftPose,
            zOrder = 2,
            curveDeg = 38f,
            title = "  Code Editor ",
        )
        assertNotNull(a)
        val storedA = a!!
        assertEquals("editor", storedA.windowId)
        assertEquals(38f, storedA.curveDeg, 0f)
        assertEquals(38f, storedA.pose.curveDeg, 0f)
        assertEquals(draftPose.copy(curveDeg = 38f), storedA.pose)
        assertEquals(2, storedA.zOrder)
        assertEquals("Code Editor", storedA.title)
        assertFalse(storedA.sticky)

        // First saved window becomes the room focus.
        assertEquals("editor", sw.activeFocusWindowId)
        // A second window does not steal focus.
        val b = sw.saveWindowPlacement("terminal", pose(yawDeg = 28f, curveDeg = 12f), zOrder = 5)
        assertEquals("terminal", b?.windowId)
        assertEquals("editor", sw.activeFocusWindowId)

        // Updating an existing placement replaces in place (no duplicate).
        val updated = sw.saveWindowPlacement(
            windowId = "editor",
            pose = pose(yawDeg = -20f, curveDeg = 24f),
            zOrder = 9,
            curveDeg = 48f,
            title = "IDE",
        )
        assertEquals(2, sw.activeRoom?.windowCount)
        assertEquals(listOf("editor", "terminal"), sw.activeRoom?.windowIds)
        assertEquals(9, sw.activeRoom?.window("editor")?.zOrder)
        assertEquals(48f, sw.activeRoom!!.window("editor")!!.curveDeg, 0f)
        assertEquals(updated, sw.activeRoom?.window("editor"))
        assertEquals("editor", sw.activeFocusWindowId)
        assertEquals(listOf("editor", "terminal"), sw.activeRoom?.orderedWindows?.map { it.windowId })

        // Focus can move to another window and is remembered per room.
        assertNotNull(sw.setFocusedWindow("terminal"))
        assertEquals("terminal", sw.activeFocusWindowId)

        // Switching rooms restores a separate arrangement and focus.
        sw.switchRoom("cinema")
        assertNull(sw.activeFocusWindowId)
        val cinemaEditor = sw.saveWindowPlacement(
            "editor",
            pose(yawDeg = 0f, radiusMeters = 3.2f, curveDeg = 42f),
            zOrder = 1,
            curveDeg = 42f,
            title = "Cinema Editor",
        )
        assertNotNull(cinemaEditor)
        assertEquals("editor", sw.activeFocusWindowId)

        sw.switchRoom("work")
        assertEquals("terminal", sw.activeFocusWindowId)
        assertEquals(48f, sw.activeRoom!!.window("editor")!!.curveDeg, 0f)
        assertEquals(2, sw.activeRoom?.windowCount)
        assertEquals(9, sw.activeRoom?.window("editor")?.zOrder)

        sw.switchRoom("cinema")
        assertEquals("editor", sw.activeFocusWindowId)
        assertEquals(42f, sw.activeRoom!!.window("editor")!!.curveDeg, 0f)
        assertEquals(1, sw.activeRoom?.windowCount)
        assertEquals("Cinema Editor", sw.activeRoom?.window("editor")?.title)

        // Invalid placements are rejected.
        assertNull(sw.saveWindowPlacement("   ", pose()))
        assertNull(sw.saveWindowPlacement("nope", pose(), roomId = "unknown"))
        assertNull(sw.saveWindowPlacement("nan", SpatialPose(x = Float.NaN)))
        assertNull(sw.saveWindowPlacement("nan-curve", pose(), curveDeg = Float.NaN))

        // Curvature and negative z-order are clamped, including pose curve.
        val clamped = sw.saveWindowPlacement("huge", pose(), zOrder = -4, curveDeg = 500f)
        assertNotNull(clamped)
        val clampedPlacement = clamped!!
        assertEquals(60f, clampedPlacement.curveDeg, 0f)
        assertEquals(60f, clampedPlacement.pose.curveDeg, 0f)
        assertEquals(0, clampedPlacement.zOrder)
    }

    @Test
    fun setFocusedWindow_validatesMembershipAndAllowsClearing() {
        val sw = switcher()
        sw.saveWindowPlacement("a", pose(yawDeg = -20f))
        sw.saveWindowPlacement("b", pose(yawDeg = 20f))
        assertEquals("a", sw.activeFocusWindowId)

        assertNotNull(sw.setFocusedWindow("b"))
        assertEquals("b", sw.activeFocusWindowId)
        assertEquals("b", sw.activeRoom?.focusedWindow?.windowId)

        // Unknown window / unknown room rejected, state unchanged.
        assertNull(sw.setFocusedWindow("missing"))
        assertNull(sw.setFocusedWindow("a", roomId = "missing"))
        assertEquals("b", sw.activeFocusWindowId)

        // Explicit clear via null or blank.
        assertNotNull(sw.setFocusedWindow(null))
        assertNull(sw.activeFocusWindowId)
        assertNull(sw.activeRoom?.focusedWindow)

        // Saving while focus is cleared focuses the saved window.
        assertNotNull(sw.saveWindowPlacement("c", pose(yawDeg = 0f)))
        assertEquals("c", sw.activeFocusWindowId)
        sw.setFocusedWindow("a")
        assertEquals("a", sw.activeFocusWindowId)
        assertNotNull(sw.setFocusedWindow("  "))
        assertNull(sw.activeFocusWindowId)

        // Focus is stored independently per room.
        sw.switchRoom("gaming")
        sw.saveWindowPlacement("game", pose())
        assertEquals("game", sw.activeFocusWindowId)
        sw.switchRoom("work")
        assertNull(sw.activeFocusWindowId)
        sw.setFocusedWindow("b")
        sw.switchRoom("gaming")
        assertEquals("game", sw.activeFocusWindowId)
        sw.switchRoom("work")
        assertEquals("b", sw.activeFocusWindowId)
    }

    @Test
    fun removeWindow_updatesFocusToFrontmostRemaining() {
        val sw = switcher()
        assertNull(sw.removeWindow("missing"))

        sw.saveWindowPlacement("low", pose(yawDeg = -30f), zOrder = 1)
        sw.saveWindowPlacement("front", pose(yawDeg = 0f), zOrder = 6)
        sw.saveWindowPlacement("mid", pose(yawDeg = 30f), zOrder = 3)
        sw.setFocusedWindow("front")

        // Removing a non-focused window keeps focus.
        assertEquals("mid", sw.removeWindow("mid")?.windowId)
        assertEquals("front", sw.activeFocusWindowId)

        // Removing the focused window falls back to highest z-order remaining.
        assertEquals("front", sw.removeWindow("front")?.windowId)
        assertEquals("low", sw.activeFocusWindowId)
        assertEquals("low", sw.activeRoom?.focusedWindow?.windowId)

        // Removing the last window clears focus.
        assertEquals("low", sw.removeWindow("low")?.windowId)
        assertNull(sw.activeFocusWindowId)
        assertTrue(sw.activeRoom!!.windows.isEmpty())
        assertNull(sw.removeWindow("low"))

        // Room scoping: removing from another room does not touch active room.
        sw.saveWindowPlacement("work-win", pose())
        sw.switchRoom("cinema")
        sw.saveWindowPlacement("cinema-win", pose())
        assertEquals("cinema-win", sw.removeWindow("cinema-win", roomId = "cinema")?.windowId)
        assertNull(sw.removeWindow("work-win", roomId = "cinema"))
        assertNull(sw.removeWindow("work-win", roomId = "unknown"))

        sw.switchRoom("work")
        assertEquals(listOf("work-win"), sw.activeRoom?.windowIds)
        assertEquals("work-win", sw.activeFocusWindowId)
    }

    @Test
    fun moveWindowToRoom_transfersPlacementAndRepairsFocus() {
        val sw = switcher()
        sw.saveWindowPlacement(
            "a",
            pose(yawDeg = -20f, curveDeg = 24f),
            zOrder = 1,
            curveDeg = 30f,
            title = "A",
        )
        sw.saveWindowPlacement(
            "b",
            pose(yawDeg = 20f, curveDeg = 24f),
            zOrder = 5,
            curveDeg = 40f,
            title = "B",
        )
        sw.setFocusedWindow("b")
        sw.switchRoom("cinema")
        sw.saveWindowPlacement(
            "movie",
            pose(yawDeg = 0f, radiusMeters = 3.2f, curveDeg = 42f),
            zOrder = 2,
        )
        assertEquals("movie", sw.activeFocusWindowId)
        sw.switchRoom("work")

        // Move the focused window work -> cinema; destination keeps its focus.
        val moved = sw.moveWindowToRoom("b", toRoomId = "cinema")
        assertNotNull(moved)
        val movedPlacement = moved!!
        assertEquals("b", movedPlacement.windowId)
        assertEquals(40f, movedPlacement.curveDeg, 0f)
        assertEquals(5, movedPlacement.zOrder)
        assertEquals("B", movedPlacement.title)
        assertFalse(movedPlacement.sticky)
        assertEquals(listOf("a"), sw.activeRoom?.windowIds)
        assertEquals("a", sw.activeFocusWindowId) // source focus repaired

        val cinema = sw.state.value.roomById("cinema")
        assertEquals(listOf("movie", "b"), cinema?.windowIds)
        assertEquals("movie", cinema?.focusedWindowId) // destination focus untouched
        val cinemaRoom = cinema!!
        assertEquals(40f, cinemaRoom.window("b")!!.curveDeg, 0f)
        assertEquals(5, cinemaRoom.window("b")?.zOrder)

        // Destination with no focus adopts the moved window.
        sw.switchRoom("gaming")
        val g = sw.moveWindowToRoom("a", toRoomId = "gaming", fromRoomId = "work")
        assertNotNull(g)
        val movedA = g!!
        assertEquals("a", movedA.windowId)
        assertEquals(30f, movedA.curveDeg, 0f)
        val gaming = sw.state.value.roomById("gaming")
        assertEquals(listOf("a"), gaming?.windowIds)
        assertEquals("a", gaming?.focusedWindowId)
        assertNull(sw.state.value.roomById("work")?.focusedWindowId)
        assertTrue(sw.state.value.roomById("work")!!.windows.isEmpty())
        // Active room stays gaming even though source was work via fromRoomId.
        assertEquals("gaming", sw.activeRoomId)

        // Same room, missing ids and unknown rooms rejected.
        assertNull(sw.moveWindowToRoom("a", toRoomId = "gaming", fromRoomId = "gaming"))
        assertNull(sw.moveWindowToRoom("missing", toRoomId = "cinema", fromRoomId = "gaming"))
        assertNull(sw.moveWindowToRoom("a", toRoomId = "nope", fromRoomId = "gaming"))
        assertNull(sw.moveWindowToRoom("a", toRoomId = "gaming", fromRoomId = "nope"))
        assertNull(sw.moveWindowToRoom("   ", toRoomId = "cinema", fromRoomId = "gaming"))

        // Destination conflict (same window id already in destination) rejected atomically.
        sw.saveWindowPlacement("b", pose(yawDeg = 55f), roomId = "travel")
        val travelBefore = sw.state.value.roomById("travel")
        val cinemaBefore = sw.state.value.roomById("cinema")
        assertNull(sw.moveWindowToRoom("b", toRoomId = "cinema", fromRoomId = "travel"))
        assertEquals(travelBefore, sw.state.value.roomById("travel"))
        assertEquals(cinemaBefore, sw.state.value.roomById("cinema"))

        // Default source is the active room.
        sw.switchRoom("cinema")
        assertEquals("movie", sw.moveWindowToRoom("movie", toRoomId = "travel")?.windowId)
        val cinemaAfter = sw.state.value.roomById("cinema")
        assertEquals(listOf("b"), cinemaAfter?.windowIds)
        assertEquals("b", cinemaAfter?.focusedWindowId)
        val travelAfter = sw.state.value.roomById("travel")
        assertEquals(listOf("b", "movie"), travelAfter?.windowIds)
        assertEquals("b", travelAfter?.focusedWindowId) // existing destination focus kept
        assertEquals("cinema", sw.activeRoomId)
    }

    // ── Sticky across-all-rooms widgets ─────────────────────────────────────

    @Test
    fun stickyWidgets_appearInEveryRoomAndCanBeUnpinned() {
        val sw = switcher()
        sw.saveWindowPlacement("editor", pose(yawDeg = -20f), zOrder = 500)
        sw.saveWindowPlacement("clock", pose(yawDeg = 40f, curveDeg = 10f), zOrder = 20)

        val clock = sw.pinStickyWidget(
            widgetId = " clock ",
            label = "  Clock  ",
            pose = pose(yawDeg = 45f, curveDeg = 24f),
            curveDeg = 180f,
            zOrder = 1200,
        )
        assertNotNull(clock)
        val storedClock = clock!!
        assertEquals("clock", storedClock.widgetId)
        assertEquals("Clock", storedClock.label)
        assertEquals(60f, storedClock.curveDeg, 0f)
        assertEquals(60f, storedClock.pose.curveDeg, 0f)
        assertEquals(1200, storedClock.zOrder)
        assertTrue(sw.isSticky("clock"))
        assertEquals(storedClock, sw.stickyWidget("clock"))
        assertFalse(sw.isSticky("agenda"))
        assertNull(sw.stickyWidget("agenda"))

        val agenda = sw.pinStickyWidget(
            "agenda",
            label = "Agenda",
            pose = pose(yawDeg = -45f),
            curveDeg = 18f,
            zOrder = 1200,
        )
        assertNotNull(agenda)

        // Duplicate / invalid pins rejected.
        assertNull(sw.pinStickyWidget("clock", label = "Again"))
        assertNull(sw.pinStickyWidget("   ", label = "Blank"))
        assertNull(sw.pinStickyWidget("bad", pose = SpatialPose(z = Float.NaN)))
        assertNull(sw.pinStickyWidget("bad-curve", curveDeg = Float.NaN))
        assertEquals(2, sw.stickyWidgets.size)

        // Sticky widgets are visible in active room and every other room.
        val activeVisible = sw.placementsForRoom()
        assertEquals(activeVisible, sw.placementsForRoom("work"))
        assertEquals(listOf("agenda", "clock"), sw.placementsForRoom("cinema").map { it.windowId })
        assertEquals(sw.placementsForRoom("cinema"), sw.placementsForRoom("travel"))

        val workPlacements = sw.placementsForRoom("work")
        // Sticky widget replaces a room placement sharing the same id.
        assertEquals(1, workPlacements.count { it.windowId == "clock" })
        val stickyClock = workPlacements.single { it.windowId == "clock" }
        assertTrue(stickyClock.sticky)
        assertEquals(1200, stickyClock.zOrder)
        assertEquals(60f, stickyClock.curveDeg, 0f)
        assertEquals("Clock", stickyClock.title)

        // Sticky widgets (z=1200) render above normal windows (editor z=500).
        assertEquals(listOf("agenda", "clock", "editor"), workPlacements.map { it.windowId })
        assertTrue(workPlacements.single { it.windowId == "agenda" }.sticky)
        assertFalse(workPlacements.single { it.windowId == "editor" }.sticky)

        // Every room — including rooms created later — shows sticky widgets.
        sw.switchRoom("travel")
        assertEquals(listOf("agenda", "clock"), sw.placementsForRoom().map { it.windowId })

        val studio = sw.addRoom(
            name = "Studio",
            windows = listOf(WindowGroupPlacement("canvas", pose(), zOrder = 1300)),
        )
        assertNotNull(studio)
        val studioRoom = studio!!
        assertEquals(
            listOf("canvas", "agenda", "clock"),
            sw.placementsForRoom(studioRoom.id).map { it.windowId },
        )
        assertEquals(
            listOf("canvas"),
            sw.placementsForRoom(studioRoom.id, includeSticky = false).map { it.windowId },
        )
        assertTrue(sw.placementsForRoom("nope").isEmpty())

        // Unpinning removes the widget from every room.
        assertEquals(agenda, sw.unpinStickyWidget("agenda"))
        assertFalse(sw.isSticky("agenda"))
        assertNull(sw.unpinStickyWidget("agenda"))
        assertEquals(listOf("clock", "editor"), sw.placementsForRoom("work").map { it.windowId })
        assertEquals(listOf("canvas", "clock"), sw.placementsForRoom(studioRoom.id).map { it.windowId })
        assertEquals(listOf("clock"), sw.placementsForRoom("cinema").map { it.windowId })
        assertEquals(listOf("clock"), sw.placementsForRoom("travel").map { it.windowId })
    }

    @Test
    fun initialStickyWidgets_areSanitizedAndVisible() {
        val sw = SpatialWindowGroupSwitcher(
            initialStickyWidgets = listOf(
                StickyRoomWidget("agenda", "Agenda", pose(yawDeg = 30f, curveDeg = 18f), curveDeg = 18f, zOrder = 900),
                StickyRoomWidget("", "Blank"),
                StickyRoomWidget("agenda", "Duplicate"),
                StickyRoomWidget("bad", pose = SpatialPose(curveDeg = Float.NaN)),
            ),
        )
        assertEquals(listOf("agenda"), sw.stickyWidgets.map { it.widgetId })
        val visible = sw.placementsForRoom("cinema")
        assertEquals(1, visible.size)
        assertEquals("agenda", visible.single().windowId)
        assertTrue(visible.single().sticky)
        assertEquals("Agenda", visible.single().title)
        assertEquals(900, visible.single().zOrder)
        assertEquals(18f, visible.single().curveDeg, 0f)
    }

    // ── JSON persistence ────────────────────────────────────────────────────

    @Test
    fun jsonSerialization_roundTripPreservesAllSwitcherState() {
        val sw = switcher()
        sw.saveWindowPlacement(
            "editor",
            pose(yawDeg = -24f, elevationDeg = 4f, curveDeg = 24f),
            zOrder = 2,
            curveDeg = 33f,
            title = "Editor",
        )
        sw.saveWindowPlacement(
            "terminal",
            pose(yawDeg = 27f, elevationDeg = -3f, curveDeg = 18f),
            zOrder = 6,
            curveDeg = 18f,
            title = "Terminal",
        )
        sw.setFocusedWindow("terminal")
        sw.updateRoom(roomId = "work", name = "Deep Work", dimmingLevel = 1, refreshRateHz = 72)
        sw.addRoom("Studio", id = "studio", dimmingLevel = 3, refreshRateHz = 120)
        sw.saveWindowPlacement(
            "canvas",
            pose(yawDeg = 0f, radiusMeters = 2.6f, curveDeg = 42f),
            zOrder = 1,
            curveDeg = 42f,
            title = "Canvas",
            roomId = "studio",
        )
        sw.pinStickyWidget(
            "clock",
            label = "Clock",
            pose = pose(yawDeg = 44f, curveDeg = 20f),
            curveDeg = 20f,
            zOrder = 1200,
        )
        sw.pinStickyWidget(
            "agenda",
            label = "Agenda",
            pose = pose(yawDeg = -44f, curveDeg = 16f),
            curveDeg = 16f,
            zOrder = 1200,
        )
        sw.switchRoom("gaming", nowMillis = 500L)
        assertEquals(1, sw.state.value.switchCount)

        val json = sw.toJson()
        assertTrue(json.contains("\"schemaVersion\":1"))
        assertTrue(json.contains("\"name\":\"Deep Work\""))
        assertTrue(json.contains("\"widgetId\":\"clock\""))
        assertTrue(json.contains("\"windowId\":\"canvas\""))

        val restored = SpatialWindowGroupSwitcher.fromJson(json, clock = { 999L })
        assertNotNull(restored)
        val r = restored!!
        assertEquals(sw.rooms, r.rooms)
        assertEquals(sw.activeRoomId, r.activeRoomId)
        assertEquals(sw.stickyWidgets, r.stickyWidgets)
        assertEquals(sw.state.value.switchCount, r.state.value.switchCount)
        assertEquals(sw.state.value.lastSwitchedAtMillis, r.state.value.lastSwitchedAtMillis)
        assertEquals(sw.placementsForRoom("work"), r.placementsForRoom("work"))
        assertEquals(sw.placementsForRoom("studio"), r.placementsForRoom("studio"))
        assertEquals(sw.activeFocusWindowId, r.activeFocusWindowId)
        assertEquals("terminal", r.state.value.roomById("work")?.focusedWindowId)
        assertEquals(72, r.state.value.roomById("work")?.refreshRateHz)
        assertEquals(1, r.state.value.roomById("work")?.dimmingLevel)
        assertEquals("Deep Work", r.state.value.roomById("work")?.name)

        // Restored switcher is live and uses the injected clock.
        val expectedNext = sw.rooms[(sw.activeRoomIndex + 1) % sw.rooms.size].id
        assertEquals(expectedNext, r.nextRoom(nowMillis = 10L)?.id)
        assertEquals(sw.state.value.switchCount + 1, r.state.value.switchCount)
        assertEquals(10L, r.state.value.lastSwitchedAtMillis)

        // importJson restores the earlier snapshot exactly.
        assertTrue(r.importJson(json))
        assertEquals(json, r.toJson())
        assertEquals(500L, r.state.value.lastSwitchedAtMillis)
    }

    @Test
    fun jsonSerialization_importRejectsCorruptPayloadsAndKeepsState() {
        val sw = switcher()
        sw.switchRoom("cinema")
        val before = sw.toJson()

        assertFalse(sw.importJson(""))
        assertFalse(sw.importJson("not json"))
        assertFalse(sw.importJson("{}"))
        assertFalse(sw.importJson("""{"rooms":[]}"""))
        assertFalse(sw.importJson("""{"schemaVersion":1,"rooms":[{"id":"   ","name":"Blank"}]}"""))
        assertEquals(before, sw.toJson())

        assertNull(SpatialWindowGroupSwitcher.fromJson("{"))
        assertNull(SpatialWindowGroupSwitcher.fromJson("""{"rooms":[]}"""))

        // Unknown fields are tolerated; omitted optional fields use defaults;
        // an unknown active room falls back to the first room.
        val tolerant = SpatialWindowGroupSwitcher.fromJson(
            """{"schemaVersion":1,"activeRoomId":"ghost","extra":true,"rooms":[{"id":"alpha","name":"Alpha","windows":[{"windowId":"w","zOrder":2,"futureField":42}]},{"id":"beta"}]}""",
        )
        assertNotNull(tolerant)
        val t = tolerant!!
        assertEquals(listOf("alpha", "beta"), t.rooms.map { it.id })
        assertEquals(listOf("Alpha", "beta"), t.rooms.map { it.name })
        assertEquals("alpha", t.activeRoomId)
        val placement = t.rooms[0].windows.single()
        assertEquals("w", placement.windowId)
        assertEquals(2, placement.zOrder)
        assertEquals(24f, placement.curveDeg, 0f)
        assertEquals(24f, placement.pose.curveDeg, 0f)
        assertEquals(90, t.rooms[0].refreshRateHz)
        assertEquals(2, t.rooms[0].dimmingLevel)
        assertEquals(0, t.state.value.switchCount)
        assertNull(t.state.value.lastSwitchedAtMillis)
    }

    @Test
    fun jsonSerialization_sanitizesOutOfRangeValuesAndExcessRooms() {
        val rooms = (1..10).map { i ->
            WindowGroupRoom(
                id = "room-$i",
                name = "Room $i",
                windows = listOf(
                    WindowGroupPlacement("dup", pose(curveDeg = 10f), curveDeg = 200f, zOrder = -9),
                    WindowGroupPlacement("dup", pose(curveDeg = 30f), curveDeg = 30f, zOrder = 1),
                    WindowGroupPlacement("ok", SpatialPose(x = Float.NaN)),
                ),
                dimmingLevel = 77,
                refreshRateHz = 111,
                focusedWindowId = "ghost",
            )
        }
        val snapshot = WindowGroupSwitcherSnapshot(
            rooms = rooms,
            activeRoomId = "room-10",
            stickyWidgets = listOf(
                StickyRoomWidget("clock", "Clock", pose(curveDeg = 5f), curveDeg = 999f, zOrder = -10),
            ),
            switchCount = -5,
            lastSwitchedAtMillis = 77L,
        )
        val raw = snapshotJson.encodeToString(snapshot)

        val sw = SpatialWindowGroupSwitcher.fromJson(raw)
        assertNotNull(sw)
        val restored = sw!!
        assertEquals(8, restored.rooms.size)
        assertEquals((1..8).map { "room-$it" }, restored.rooms.map { it.id })
        assertEquals("room-1", restored.activeRoomId) // dropped room-10 -> first room
        assertEquals(0, restored.state.value.switchCount)
        assertEquals(77L, restored.state.value.lastSwitchedAtMillis)

        val first = restored.rooms[0]
        assertEquals(5, first.dimmingLevel)
        assertEquals(120, first.refreshRateHz)
        assertEquals(listOf("dup"), first.windowIds)
        val dup = first.windows.single()
        assertEquals(60f, dup.curveDeg, 0f)
        assertEquals(60f, dup.pose.curveDeg, 0f)
        assertEquals(0, dup.zOrder)
        assertEquals("dup", first.focusedWindowId) // invalid focus falls back to frontmost

        val sticky = restored.stickyWidgets.single()
        assertEquals("clock", sticky.widgetId)
        assertEquals(60f, sticky.curveDeg, 0f)
        assertEquals(60f, sticky.pose.curveDeg, 0f)
        assertEquals(0, sticky.zOrder)
    }

    @Test
    fun importJson_replacesCurrentStateWithSanitizedSnapshot() {
        val source = switcher()
        source.switchRoom("travel")
        source.saveWindowPlacement("map", pose(yawDeg = 10f), zOrder = 4, curveDeg = 30f, title = "Map")
        source.updateRoom(roomId = "travel", dimmingLevel = 4, refreshRateHz = 120)
        val json = source.toJson()

        val target = switcher()
        target.saveWindowPlacement("old", pose())
        assertEquals("old", target.activeFocusWindowId)

        assertTrue(target.importJson(json))
        assertEquals(source.rooms, target.rooms)
        assertEquals("travel", target.activeRoomId)
        assertEquals("map", target.activeFocusWindowId)
        assertEquals(source.activeFocusWindowId, target.activeFocusWindowId)
        assertEquals(30f, target.activeRoom!!.window("map")!!.curveDeg, 0f)
        assertEquals(4, target.activeRoom?.dimmingLevel)
        assertEquals(120, target.activeRoom?.refreshRateHz)
        assertNull(target.state.value.roomById("work")?.windows?.firstOrNull())
        assertNull(target.state.value.roomById("work")?.focusedWindowId)

        // Importing the same payload is idempotent.
        assertTrue(target.importJson(json))
        assertEquals(json, target.toJson())
    }

    // ── StateFlow ───────────────────────────────────────────────────────────

    @Test
    fun stateFlow_reflectsEveryMutation() {
        val sw = switcher()
        assertEquals(sw.rooms, sw.state.value.rooms)
        assertEquals(sw.activeRoomId, sw.state.value.activeRoomId)
        assertNull(sw.state.value.roomById("missing"))

        sw.switchRoom("gaming")
        assertEquals("gaming", sw.state.value.activeRoomId)
        assertEquals(2, sw.state.value.activeRoomIndex)
        assertEquals("gaming", sw.state.value.activeRoom?.id)
        assertEquals("gaming", sw.state.value.roomById("gaming")?.id)

        sw.pinStickyWidget("clock", label = "Clock")
        assertEquals(listOf("clock"), sw.state.value.stickyWidgets.map { it.widgetId })

        sw.saveWindowPlacement("game", pose())
        assertEquals("game", sw.state.value.activeFocusWindowId)
        sw.setFocusedWindow(null)
        assertNull(sw.state.value.activeFocusWindowId)
        assertEquals(sw.state.value, sw.state.value)
    }

    private companion object {
        val snapshotJson: Json = Json {
            encodeDefaults = true
            allowSpecialFloatingPointValues = true
        }
    }
}
