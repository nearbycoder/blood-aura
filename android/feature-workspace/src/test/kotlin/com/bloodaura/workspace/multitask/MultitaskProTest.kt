package com.bloodaura.workspace.multitask

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.hypot

/**
 * Wave 2 Agent 03 coverage: virtual spatial rooms, magnetic edge snapping,
 * tab stacks + tear-out, corner PiP pinning, universal clipboard ring buffer +
 * drag/drop handoff, and the Focus/Pomodoro spatial ring timer.
 */
class MultitaskProTest {

    // ── Shared helpers ──────────────────────────────────────────────────────

    private fun spatialPose(
        yawDeg: Float = 0f,
        elevationDeg: Float = 0f,
        radiusMeters: Float = 2.1f,
        widthMeters: Float = 0.68f,
        aspectRatio: Float = 16f / 10f,
        scale: Float = 1f,
    ): SpatialPose = SpatialPose.fromSpherical(
        yawDeg = yawDeg,
        elevationDeg = elevationDeg,
        radiusMeters = radiusMeters,
        widthMeters = widthMeters,
        aspectRatio = aspectRatio,
        curveDeg = 24f,
        scale = scale,
    )

    private fun tabManager(clock: () -> Long = { 1_000L }): SpatialTabGroupManager {
        val tabCounter = AtomicInteger(0)
        val stackCounter = AtomicInteger(0)
        val floatCounter = AtomicInteger(0)
        val pipCounter = AtomicInteger(0)
        return SpatialTabGroupManager(
            clock = clock,
            tabIdGenerator = { "tab-${tabCounter.incrementAndGet()}" },
            stackIdGenerator = { "stack-${stackCounter.incrementAndGet()}" },
            windowIdGenerator = { "float-${floatCounter.incrementAndGet()}" },
            pipIdGenerator = { "pip-${pipCounter.incrementAndGet()}" },
        )
    }

    // ── 1. Virtual Spatial Rooms ────────────────────────────────────────────

    @Test
    fun virtualRooms_builtInsDefaultsAndUnlimitedCustomRooms() {
        val mgr = SpatialRoomManager(clock = { 1_000L })
        assertEquals(4, mgr.rooms.size)
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, mgr.activeRoomId)
        assertEquals("Work Room", mgr.activeRoom?.label)

        val work = mgr.rooms.first { it.id == SpatialRoomManager.WORK_ROOM_ID }
        assertEquals("Work Room", work.label)
        assertEquals(AuraMode.COMMAND_CENTER, work.mode)
        assertEquals(WorkspaceLayout.PANORAMIC_ARC, work.layout)
        assertEquals(2, work.dimmingLevel)
        assertEquals("Command Center", work.dimmingLabel)
        assertEquals(2.1f, work.layoutRadiusMeters, 0.001f)
        assertEquals(24f, work.layoutCurvatureDeg, 0.001f)
        assertEquals(90, work.targetRefreshHz)
        assertFalse(work.custom)

        val media = mgr.rooms.first { it.id == SpatialRoomManager.MEDIA_LOUNGE_ID }
        assertEquals("Media Lounge", media.label)
        assertEquals(AuraMode.IMAX_CINEMA, media.mode)
        assertEquals(WorkspaceLayout.CINEMA_HERO, media.layout)
        assertEquals(5, media.dimmingLevel)
        assertEquals("Cinema Blackout", media.dimmingLabel)
        assertEquals(3.2f, media.layoutRadiusMeters, 0.001f)
        assertEquals(42f, media.layoutCurvatureDeg, 0.001f)

        val gaming = mgr.rooms.first { it.id == SpatialRoomManager.GAMING_DEN_ID }
        assertEquals("Gaming Den", gaming.label)
        assertEquals(AuraMode.HYPER_GAMING, gaming.mode)
        assertEquals(WorkspaceLayout.GAMING_COCKPIT, gaming.layout)
        assertEquals(4, gaming.dimmingLevel)
        assertEquals(120, gaming.targetRefreshHz)

        val dev = mgr.rooms.first { it.id == SpatialRoomManager.DEV_LAB_ID }
        assertEquals("Dev Lab", dev.label)
        assertEquals(AuraMode.COMMAND_CENTER, dev.mode)
        assertEquals(WorkspaceLayout.TIERED_WALL, dev.layout)
        assertEquals(2.4f, dev.layoutRadiusMeters, 0.001f)
        assertEquals(18f, dev.layoutCurvatureDeg, 0.001f)
        assertTrue(mgr.customRooms.isEmpty())

        // Custom room inherits mode ergonomics unless overridden.
        val lab = mgr.createRoom(
            label = "  Research Cave  ",
            mode = AuraMode.FOCUS_POD,
            nowMillis = 1_500L,
        )!!
        assertEquals("research-cave", lab.id)
        assertEquals("Research Cave", lab.label)
        assertTrue(lab.custom)
        assertEquals(AuraMode.FOCUS_POD, lab.mode)
        assertEquals(WorkspaceLayout.STACKED_FOCUS, lab.layout)
        assertEquals(3, lab.dimmingLevel)
        assertEquals(1.7f, lab.layoutRadiusMeters, 0.001f)
        assertEquals(12f, lab.layoutCurvatureDeg, 0.001f)
        assertEquals(1_500L, lab.createdAtMillis)
        assertEquals("Custom desktop", lab.subtitle)

        // Duplicate labels receive unique auto slugs.
        val second = mgr.createRoom("Research Cave")!!
        assertEquals("research-cave-2", second.id)
        assertEquals(2, mgr.customRooms.size)

        // Unlimited custom rooms.
        val extras = (1..12).map { mgr.createRoom("Custom $it", mode = AuraMode.SPATIAL_PARTY)!! }
        assertEquals(12, extras.map { it.id }.toSet().size)
        assertEquals(4 + 2 + 12, mgr.rooms.size)
        assertTrue(extras.all { it.custom && it.layout == WorkspaceLayout.CAROUSEL_RING })

        // Invalid creations.
        assertNull(mgr.createRoom("   "))
        assertNull(mgr.createRoom("Duplicate built-in id", id = SpatialRoomManager.WORK_ROOM_ID))
        assertNull(mgr.createRoom("Symbols only", id = "!!!"))
        assertEquals(18, mgr.rooms.size)
    }

    @Test
    fun roomSwitching_puckSwipeVoiceAndHudPills() {
        val mgr = SpatialRoomManager(clock = { 2_000L })

        // HUD pill.
        val hud = mgr.handleHudPill(SpatialRoomManager.MEDIA_LOUNGE_ID, 2_100L)!!
        assertTrue(hud.switched)
        assertEquals(SpatialRoomManager.MEDIA_LOUNGE_ID, hud.room.id)
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, hud.previousRoom?.id)
        assertEquals(RoomSwitchSource.HUD_PILL, hud.source)
        assertEquals(2_100L, hud.switchedAtMillis)
        assertEquals(1, mgr.state.value.switchCount)
        assertEquals(RoomSwitchSource.HUD_PILL, mgr.state.value.lastSwitchSource)
        assertEquals(2_100L, mgr.state.value.lastSwitchedAtMillis)
        assertNull(mgr.handleHudPill("no-such-room", 2_150L))

        // Re-activating the active room is a no-op switch.
        val same = mgr.switchRoom(SpatialRoomManager.MEDIA_LOUNGE_ID, RoomSwitchSource.API, 2_200L)!!
        assertFalse(same.switched)
        assertEquals(1, mgr.state.value.switchCount)

        // Puck swipe left advances, right goes back.
        val next = mgr.onPuckThreeFingerSwipe(RoomSwipeDirection.LEFT, 2_300L)!!
        assertEquals(SpatialRoomManager.GAMING_DEN_ID, next.room.id)
        assertEquals(SpatialRoomManager.MEDIA_LOUNGE_ID, next.previousRoom?.id)
        assertEquals(RoomSwitchSource.PUCK_SWIPE, next.source)
        assertTrue(next.switched)
        val prev = mgr.onPuckThreeFingerSwipe(RoomSwipeDirection.RIGHT, 2_310L)!!
        assertEquals(SpatialRoomManager.MEDIA_LOUNGE_ID, prev.room.id)
        assertEquals(3, mgr.state.value.switchCount)

        // Swipes wrap both directions around the room ring.
        mgr.handleHudPill(SpatialRoomManager.WORK_ROOM_ID, 2_320L)
        val wrappedBack = mgr.onPuckThreeFingerSwipe(RoomSwipeDirection.RIGHT, 2_330L)!!
        assertEquals(SpatialRoomManager.DEV_LAB_ID, wrappedBack.room.id)
        val wrappedForward = mgr.onPuckThreeFingerSwipe(-80f, 2_340L)!!
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, wrappedForward.room.id)
        val deltaBack = mgr.onPuckThreeFingerSwipe(80f, 2_350L)!!
        assertEquals(SpatialRoomManager.DEV_LAB_ID, deltaBack.room.id)
        assertNull(mgr.onPuckThreeFingerSwipe(0f, 2_360L))
        assertNull(mgr.onPuckThreeFingerSwipe(Float.NaN, 2_365L))
        assertEquals(SpatialRoomManager.DEV_LAB_ID, mgr.activeRoomId)

        // Voice direct commands.
        val voiceMedia = mgr.handleVoiceCommand("Hey Aura, switch to the Media Lounge", 2_400L)!!
        assertEquals(SpatialRoomManager.MEDIA_LOUNGE_ID, voiceMedia.room.id)
        assertEquals(RoomSwitchSource.VOICE, voiceMedia.source)
        val voiceDev = mgr.handleVoiceCommand("Open Dev Lab please", 2_410L)!!
        assertEquals(SpatialRoomManager.DEV_LAB_ID, voiceDev.room.id)
        val voiceWork = mgr.handleVoiceCommand("go back to work room", 2_420L)!!
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, voiceWork.room.id)

        // Voice relative commands.
        assertEquals(
            SpatialRoomManager.MEDIA_LOUNGE_ID,
            mgr.handleVoiceCommand("next room", 2_430L)?.room?.id,
        )
        assertEquals(
            SpatialRoomManager.WORK_ROOM_ID,
            mgr.handleVoiceCommand("previous room", 2_440L)?.room?.id,
        )
        assertEquals(
            SpatialRoomManager.DEV_LAB_ID,
            mgr.handleVoiceCommand("switch to the previous workspace", 2_445L)?.room?.id,
        )
        mgr.handleVoiceCommand("work room", 2_448L)
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, mgr.activeRoomId)

        // Non-matching utterances do not switch (and avoid substring traps).
        assertNull(mgr.handleVoiceCommand("open network settings", 2_450L))
        assertNull(mgr.handleVoiceCommand("   ", 2_460L))
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, mgr.activeRoomId)

        // Custom room voice switching.
        val custom = mgr.createRoom("Chill Zone", nowMillis = 2_500L)!!
        val customSwitch = mgr.handleVoiceCommand("take me to the chill zone", 2_510L)!!
        assertEquals(custom.id, customSwitch.room.id)
        assertEquals(RoomSwitchSource.VOICE, customSwitch.source)

        // Query resolution prefers longest alias match.
        assertEquals(SpatialRoomManager.MEDIA_LOUNGE_ID, mgr.findRoomByQuery("cinema")?.id)
        assertNull(mgr.findRoomByQuery("   "))
    }

    @Test
    fun roomSwitching_remembersWindowsAndRoomConfiguration() {
        val mgr = SpatialRoomManager(clock = { 3_000L })

        // Active room remembers window ids (distinct, order preserved).
        assertEquals(
            listOf("win-1", "win-2"),
            mgr.rememberActiveRoomWindows(listOf("win-1", "win-2", "win-1"))?.windowIds,
        )
        assertEquals(listOf("win-1", "win-2"), mgr.windowsForRoom(SpatialRoomManager.WORK_ROOM_ID))

        // Switching checkpoints the outgoing room's windows in one call.
        val toMedia = mgr.switchRoom(
            roomId = SpatialRoomManager.MEDIA_LOUNGE_ID,
            source = RoomSwitchSource.HUD_PILL,
            nowMillis = 3_100L,
            outgoingWindowIds = listOf("win-3", "win-4", "win-3"),
        )!!
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, toMedia.previousRoom?.id)
        assertEquals(listOf("win-3", "win-4"), mgr.windowsForRoom(SpatialRoomManager.WORK_ROOM_ID))
        assertTrue(mgr.windowsForRoom(SpatialRoomManager.MEDIA_LOUNGE_ID).isEmpty())

        // Media Lounge collects its own windows.
        assertEquals(listOf("win-5"), mgr.rememberWindow("win-5")?.windowIds)
        assertEquals(listOf("win-5"), mgr.rememberWindow("win-5")?.windowIds) // idempotent
        assertNull(mgr.rememberWindow("   "))
        mgr.rememberActiveRoomWindows(listOf("win-5", "win-6"))

        // Switching back restores the Work Room window set and checkpoints media.
        val backToWork = mgr.switchRoom(
            roomId = SpatialRoomManager.WORK_ROOM_ID,
            source = RoomSwitchSource.PUCK_SWIPE,
            nowMillis = 3_200L,
            outgoingWindowIds = listOf("win-5", "win-6", "win-7"),
        )!!
        assertEquals(listOf("win-3", "win-4"), backToWork.room.windowIds)
        assertEquals(listOf("win-5", "win-6", "win-7"), mgr.windowsForRoom(SpatialRoomManager.MEDIA_LOUNGE_ID))

        // A third room has independent memory; forgetting a window updates all rooms.
        mgr.switchRoom(SpatialRoomManager.GAMING_DEN_ID, nowMillis = 3_300L)
        mgr.rememberActiveRoomWindows(listOf("win-4", "win-8"))
        assertEquals(2, mgr.forgetWindow("win-4"))
        assertEquals(listOf("win-3"), mgr.windowsForRoom(SpatialRoomManager.WORK_ROOM_ID))
        assertEquals(listOf("win-5", "win-6", "win-7"), mgr.windowsForRoom(SpatialRoomManager.MEDIA_LOUNGE_ID))
        assertEquals(listOf("win-8"), mgr.windowsForRoom(SpatialRoomManager.GAMING_DEN_ID))
        assertEquals(0, mgr.forgetWindow("missing-window"))
        assertTrue(mgr.windowsForRoom("missing-room").isEmpty())

        // Updating appearance/layout keeps remembered windows and room identity.
        val mediaUpdated = mgr.updateRoom(
            roomId = SpatialRoomManager.MEDIA_LOUNGE_ID,
            dimmingLevel = 3,
            layout = WorkspaceLayout.PANORAMIC_ARC,
        )!!
        assertEquals(SpatialRoomManager.MEDIA_LOUNGE_ID, mediaUpdated.id)
        assertEquals("Media Lounge", mediaUpdated.label)
        assertEquals(3, mediaUpdated.dimmingLevel)
        assertEquals(WorkspaceLayout.PANORAMIC_ARC, mediaUpdated.layout)
        assertEquals(2.1f, mediaUpdated.layoutRadiusMeters, 0.001f)
        assertEquals(24f, mediaUpdated.layoutCurvatureDeg, 0.001f)
        assertEquals(listOf("win-5", "win-6", "win-7"), mediaUpdated.windowIds)
        // Switching between rooms never leaks window ids across rooms.
        mgr.switchRoom(SpatialRoomManager.MEDIA_LOUNGE_ID, nowMillis = 3_400L)
        assertEquals(listOf("win-5", "win-6", "win-7"), mgr.activeRoom?.windowIds)
        assertEquals(listOf("win-3"), mgr.windowsForRoom(SpatialRoomManager.WORK_ROOM_ID))
        assertEquals(listOf("win-8"), mgr.windowsForRoom(SpatialRoomManager.GAMING_DEN_ID))
    }

    @Test
    fun roomCrud_clampsConfigurationAndProtectsBuiltIns() {
        val mgr = SpatialRoomManager(clock = { 4_000L })

        val studio = mgr.createRoom(
            label = "Studio",
            mode = AuraMode.COMMAND_CENTER,
            dimmingLevel = 99,
            layout = WorkspaceLayout.TIERED_WALL,
            layoutRadiusMeters = 99f,
            layoutCurvatureDeg = 999f,
            accentHex = "#ABCDEF",
            nowMillis = 4_100L,
        )!!
        assertEquals("studio", studio.id)
        assertEquals(5, studio.dimmingLevel)
        assertEquals(4.5f, studio.layoutRadiusMeters, 0.001f)
        assertEquals(60f, studio.layoutCurvatureDeg, 0.001f)
        assertEquals("#ABCDEF", studio.accentHex)
        assertEquals(WorkspaceLayout.TIERED_WALL, studio.layout)

        val dim = mgr.createRoom(
            label = "Dim Dungeon",
            dimmingLevel = -10,
            layoutRadiusMeters = 0f,
            layoutCurvatureDeg = -3f,
        )!!
        assertEquals(0, dim.dimmingLevel)
        assertEquals("Clear Passthrough", dim.dimmingLabel)
        assertEquals(1.0f, dim.layoutRadiusMeters, 0.001f)
        assertEquals(0f, dim.layoutCurvatureDeg, 0.001f)

        // Mode change adopts the mode's default layout/ergonomics when not overridden.
        val modeUpdated = mgr.updateRoom(studio.id, mode = AuraMode.IMAX_CINEMA)!!
        assertEquals(studio.id, modeUpdated.id)
        assertEquals("Studio", modeUpdated.label)
        assertEquals(AuraMode.IMAX_CINEMA, modeUpdated.mode)
        assertEquals(WorkspaceLayout.CINEMA_HERO, modeUpdated.layout)
        assertEquals(5, modeUpdated.dimmingLevel)
        assertEquals(3.2f, modeUpdated.layoutRadiusMeters, 0.001f)
        assertEquals(42f, modeUpdated.layoutCurvatureDeg, 0.001f)
        assertTrue(modeUpdated.custom)

        // Explicit updates are clamped into hardware bounds.
        val clamped = mgr.updateRoom(
            roomId = studio.id,
            label = "  Studio Pro  ",
            dimmingLevel = -5,
            layoutRadiusMeters = 100f,
            layoutCurvatureDeg = -10f,
            accentHex = "  #123456 ",
        )!!
        assertEquals("Studio Pro", clamped.label)
        assertEquals(0, clamped.dimmingLevel)
        assertEquals(4.5f, clamped.layoutRadiusMeters, 0.001f)
        assertEquals(0f, clamped.layoutCurvatureDeg, 0.001f)
        assertEquals("#123456", clamped.accentHex)
        assertNull(mgr.updateRoom("missing-room", label = "X"))

        // Built-in rooms cannot be deleted; custom rooms can.
        assertNull(mgr.deleteRoom(SpatialRoomManager.WORK_ROOM_ID))
        mgr.switchRoom(studio.id, nowMillis = 4_500L)
        assertEquals(studio.id, mgr.activeRoomId)
        val deletedActive = mgr.deleteRoom(studio.id)
        assertNotNull(deletedActive)
        assertEquals(studio.id, deletedActive?.id)
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, mgr.activeRoomId)
        assertNull(mgr.deleteRoom(studio.id))

        // Deleting a non-active custom room keeps the active room.
        val temp = mgr.createRoom("Temp")!!
        mgr.switchRoom(SpatialRoomManager.WORK_ROOM_ID, nowMillis = 4_600L)
        assertNotNull(mgr.deleteRoom(temp.id))
        assertEquals(SpatialRoomManager.WORK_ROOM_ID, mgr.activeRoomId)
        assertEquals(5, mgr.rooms.size)
        assertEquals(1, mgr.customRooms.size)
    }

    // ── 2. Magnetic Snapping Engine ─────────────────────────────────────────

    @Test
    fun magneticSnap_snapsToAllFourNeighborEdgesWithGap() {
        val solver = MagneticSnapSolver()
        val neighbor = SnapNeighbor("center", spatialPose())
        val neighborRect = solver.rectOf(neighbor.pose)
        val gap = MagneticSnapConfig.DEFAULT_GAP_DEG

        // Dragged panel is a different size than its neighbor.
        val draggedWidthMeters = 0.5f
        val draggedRect = solver.rectOf(spatialPose(widthMeters = draggedWidthMeters))
        val draggedWidth = draggedRect.widthDeg
        val draggedHeight = draggedRect.heightDeg

        // Left of neighbor: dragged RIGHT edge locks to neighbor LEFT edge.
        val rawLeft = spatialPose(
            yawDeg = neighborRect.leftDeg - gap - draggedWidth / 2f - 0.4f,
            elevationDeg = -0.9f,
            widthMeters = draggedWidthMeters,
        )
        val left = solver.snap("dragged", rawLeft, listOf(neighbor))
        assertTrue(left.snapped)
        assertEquals("center", left.targetId)
        assertEquals(SnapDockSide.LEFT_OF, left.dockSide)
        assertEquals(SnapEdge.RIGHT, left.draggedEdge)
        assertEquals(SnapEdge.LEFT, left.neighborEdge)
        assertEquals(neighborRect.leftDeg - gap, left.rect.rightDeg, 0.02f)
        assertEquals(neighborRect.centerElevationDeg, left.rect.centerElevationDeg, 0.02f)
        assertEquals(gap, left.gapDeg, 0.001f)
        assertEquals(hypot(0.4f, 0.9f), left.pullDistanceDeg, 0.05f)
        assertEquals(0, left.resolvedOverlapCount)
        assertFalse(left.clampedToFov)
        // Pose metadata is preserved and re-aimed at the user.
        assertEquals(draggedWidthMeters, left.pose.widthMeters, 0.001f)
        assertEquals(2.1f, left.pose.distanceMeters, 0.02f)
        assertEquals(24f, left.pose.curveDeg, 0.001f)
        assertEquals(left.pose.azimuthDeg, left.pose.yawDeg, 0.05f)

        // Right of neighbor: dragged LEFT edge locks to neighbor RIGHT edge.
        val rawRight = spatialPose(
            yawDeg = neighborRect.rightDeg + gap + draggedWidth / 2f + 0.5f,
            elevationDeg = 1.1f,
            widthMeters = draggedWidthMeters,
        )
        val right = solver.snap("dragged", rawRight, listOf(neighbor))
        assertTrue(right.snapped)
        assertEquals(SnapDockSide.RIGHT_OF, right.dockSide)
        assertEquals(SnapEdge.LEFT, right.draggedEdge)
        assertEquals(SnapEdge.RIGHT, right.neighborEdge)
        assertEquals(neighborRect.rightDeg + gap, right.rect.leftDeg, 0.02f)
        assertEquals(neighborRect.centerElevationDeg, right.rect.centerElevationDeg, 0.02f)
        assertEquals(hypot(0.5f, 1.1f), right.pullDistanceDeg, 0.05f)

        // Above neighbor: dragged BOTTOM edge locks to neighbor TOP edge.
        val rawAbove = spatialPose(
            yawDeg = 0.7f,
            elevationDeg = neighborRect.topDeg + gap + draggedHeight / 2f + 0.3f,
            widthMeters = draggedWidthMeters,
        )
        val above = solver.snap("dragged", rawAbove, listOf(neighbor))
        assertTrue(above.snapped)
        assertEquals(SnapDockSide.ABOVE, above.dockSide)
        assertEquals(SnapEdge.BOTTOM, above.draggedEdge)
        assertEquals(SnapEdge.TOP, above.neighborEdge)
        assertEquals(neighborRect.topDeg + gap, above.rect.bottomDeg, 0.02f)
        assertEquals(neighborRect.centerYawDeg, above.rect.centerYawDeg, 0.02f)
        assertEquals(hypot(0.7f, 0.3f), above.pullDistanceDeg, 0.05f)

        // Below neighbor: dragged TOP edge locks to neighbor BOTTOM edge.
        val rawBelow = spatialPose(
            yawDeg = -0.6f,
            elevationDeg = neighborRect.bottomDeg - gap - draggedHeight / 2f - 0.25f,
            widthMeters = draggedWidthMeters,
        )
        val below = solver.snap("dragged", rawBelow, listOf(neighbor))
        assertTrue(below.snapped)
        assertEquals(SnapDockSide.BELOW, below.dockSide)
        assertEquals(SnapEdge.TOP, below.draggedEdge)
        assertEquals(SnapEdge.BOTTOM, below.neighborEdge)
        assertEquals(neighborRect.bottomDeg - gap, below.rect.topDeg, 0.02f)
        assertEquals(neighborRect.centerYawDeg, below.rect.centerYawDeg, 0.02f)
        assertEquals(hypot(0.6f, 0.25f), below.pullDistanceDeg, 0.05f)

        // Slow drag beyond threshold never snaps.
        val far = solver.snap(
            "dragged",
            spatialPose(
                yawDeg = neighborRect.rightDeg + gap + draggedWidth / 2f + 6f,
                elevationDeg = 0f,
                widthMeters = draggedWidthMeters,
            ),
            listOf(neighbor),
        )
        assertFalse(far.snapped)
        assertNull(far.targetId)
    }

    @Test
    fun magneticSnap_farDragStaysPutOrClampsInsideFov() {
        val solver = MagneticSnapSolver()
        val farNeighbor = SnapNeighbor("far", spatialPose(yawDeg = -20f, elevationDeg = 0f))

        // Free space inside the arc: position is preserved untouched.
        val freeRaw = spatialPose(yawDeg = 10f, elevationDeg = 2f)
        val free = solver.snap("dragged", freeRaw, listOf(farNeighbor))
        assertFalse(free.snapped)
        assertNull(free.targetId)
        assertNull(free.dockSide)
        assertFalse(free.clampedToFov)
        assertEquals(0, free.resolvedOverlapCount)
        assertEquals(10f, free.pose.azimuthDeg, 0.05f)
        assertEquals(2f, free.pose.elevationDeg, 0.05f)
        assertEquals(2.1f, free.pose.distanceMeters, 0.02f)

        // Drag way outside the 70° arc: clamped fully inside FOV with margin.
        val outRaw = spatialPose(yawDeg = 55f, elevationDeg = 25f)
        val clamped = solver.snap("dragged", outRaw, listOf(farNeighbor))
        assertFalse(clamped.snapped)
        assertNull(clamped.targetId)
        assertTrue(clamped.clampedToFov)
        assertEquals(0, clamped.resolvedOverlapCount)
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(clamped.pose))
        val rect = solver.rectOf(clamped.pose)
        val maxYaw = AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f - 0.4f - rect.widthDeg / 2f
        val maxElevation = AuraHardwareProfile.FOV_VERTICAL_DEG / 2f - 0.4f - rect.heightDeg / 2f
        assertEquals(maxYaw, clamped.pose.azimuthDeg, 0.05f)
        assertEquals(maxElevation, clamped.pose.elevationDeg, 0.05f)

        // Clamping can be disabled for free-space debugging.
        val unclamped = solver.snap(
            "dragged",
            outRaw,
            listOf(farNeighbor),
            MagneticSnapConfig(clampToFov = false),
        )
        assertFalse(unclamped.snapped)
        assertFalse(unclamped.clampedToFov)
        assertEquals(55f, unclamped.pose.azimuthDeg, 0.05f)
        assertEquals(25f, unclamped.pose.elevationDeg, 0.05f)

        // A dragged panel id is excluded from neighbor consideration.
        val selfNeighbor = solver.snap(
            draggedId = "same",
            dragged = spatialPose(yawDeg = 5f, elevationDeg = 1f),
            neighbors = listOf(SnapNeighbor("same", spatialPose(yawDeg = 5f, elevationDeg = 1f))),
        )
        assertFalse(selfNeighbor.snapped)
        assertEquals(5f, selfNeighbor.pose.azimuthDeg, 0.05f)
    }

    @Test
    fun magneticSnap_resolvesCollisionsAndRejectsBlockedSnaps() {
        val solver = MagneticSnapSolver()
        val narrow = 0.5f

        // Dragged panel lands squarely on top of two neighbors -> push out cleanly.
        val leftNeighbor = SnapNeighbor("left", spatialPose(yawDeg = -8f, widthMeters = narrow))
        val rightNeighbor = SnapNeighbor("right", spatialPose(yawDeg = 8f, widthMeters = narrow))
        val rawOverlap = spatialPose(yawDeg = 0.5f, elevationDeg = 0f, widthMeters = narrow)
        val resolved = solver.snap("dragged", rawOverlap, listOf(leftNeighbor, rightNeighbor))
        assertFalse(resolved.snapped)
        assertNull(resolved.targetId)
        assertTrue(resolved.resolvedOverlapCount >= 1)
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(resolved.pose))
        assertEquals(narrow, resolved.pose.widthMeters, 0.001f)
        assertFalse(resolved.rect.overlaps(solver.rectOf(leftNeighbor.pose), 0.05f))
        assertFalse(resolved.rect.overlaps(solver.rectOf(rightNeighbor.pose), 0.05f))

        // A would-be magnetic snap that collides with a third panel is rejected.
        val center = SnapNeighbor("center", spatialPose())
        val blocker = SnapNeighbor("blocker", spatialPose(yawDeg = 19.2f))
        val rawNearEdge = spatialPose(yawDeg = 19.5f, elevationDeg = 0.5f)
        val blocked = solver.snap("dragged", rawNearEdge, listOf(center, blocker))
        assertFalse(blocked.snapped)
        assertNull(blocked.targetId)
        assertNull(blocked.dockSide)
        assertTrue(blocked.resolvedOverlapCount >= 1)
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(blocked.pose))
        assertFalse(blocked.rect.overlaps(solver.rectOf(center.pose), 0.05f))
        assertFalse(blocked.rect.overlaps(solver.rectOf(blocker.pose), 0.05f))

        // Map overload agrees with the list overload.
        val viaMap = solver.snap(
            dragged = spatialPose(yawDeg = 10f, elevationDeg = 2f),
            neighbors = mapOf("far" to spatialPose(yawDeg = -20f)),
        )
        assertFalse(viaMap.snapped)
        // Single-neighbor overload snaps when in range.
        val single = solver.snap(
            dragged = spatialPose(yawDeg = 19.0f, elevationDeg = 0.2f),
            neighborId = "center",
            neighbor = spatialPose(),
        )
        assertTrue(single.snapped)
        assertEquals("center", single.targetId)
        assertEquals(SnapDockSide.RIGHT_OF, single.dockSide)
    }

    @Test
    fun magneticSnap_formsBalancedSplitScreenPairs() {
        val solver = MagneticSnapSolver()
        val first = spatialPose(yawDeg = -8f, elevationDeg = -1f)
        val second = spatialPose(yawDeg = 9f, elevationDeg = 2f)
        val firstWidth = solver.rectOf(first).widthDeg
        val secondWidth = solver.rectOf(second).widthDeg

        val pair = solver.formSplitScreenPair(first, second)
        assertEquals(0.8f, pair.gapDeg, 0.0001f)
        assertEquals(0.5f, pair.dividerYawDeg, 0.05f) // midpoint of -8 and +9
        assertEquals(0.5f, pair.sharedElevationDeg, 0.05f)
        assertEquals(0.5f, pair.splitRatio, 0.005f)
        assertEquals(firstWidth, pair.leftWidthDeg, 0.05f)
        assertEquals(secondWidth, pair.rightWidthDeg, 0.05f)
        assertEquals(pair.leftWidthDeg + 0.8f + pair.rightWidthDeg, pair.totalWidthDeg, 0.001f)

        val leftRect = solver.rectOf(pair.left)
        val rightRect = solver.rectOf(pair.right)
        assertEquals(0.8f, rightRect.leftDeg - leftRect.rightDeg, 0.03f)
        assertEquals(pair.sharedElevationDeg, leftRect.centerElevationDeg, 0.02f)
        assertEquals(pair.sharedElevationDeg, rightRect.centerElevationDeg, 0.02f)
        assertEquals(pair.leftWidthDeg, leftRect.widthDeg, 0.05f)
        assertEquals(pair.rightWidthDeg, rightRect.widthDeg, 0.05f)
        assertEquals(2.1f, pair.left.distanceMeters, 0.02f)
        assertEquals(2.1f, pair.right.distanceMeters, 0.02f)
        assertEquals(0.68f, pair.left.widthMeters, 0.002f)
        assertEquals(24f, pair.left.curveDeg, 0.001f)
        assertTrue(solver.isSideBySide(pair.left, pair.right))
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(pair.left))
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(pair.right))

        // Split ratio redistributes the combined angular width.
        val weighted = solver.formSplitScreenPair(first, second, splitRatio = 0.7f)
        assertEquals(0.7f, weighted.splitRatio, 0.005f)
        assertEquals(
            0.7f,
            weighted.leftWidthDeg / (weighted.leftWidthDeg + weighted.rightWidthDeg),
            0.005f,
        )
        assertEquals(firstWidth + secondWidth, weighted.leftWidthDeg + weighted.rightWidthDeg, 0.1f)
        assertEquals(
            0.8f,
            solver.rectOf(weighted.right).leftDeg - solver.rectOf(weighted.left).rightDeg,
            0.05f,
        )
        assertEquals(0.5f, weighted.dividerYawDeg, 0.05f)
        assertTrue(solver.isSideBySide(weighted.left, weighted.right))
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(weighted.left))
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(weighted.right))

        // Wide panels are scaled down together to stay inside the usable arc.
        val wideA = spatialPose(yawDeg = -12f, widthMeters = 2.0f, aspectRatio = 16f / 9f)
        val wideB = spatialPose(yawDeg = 14f, widthMeters = 2.0f, aspectRatio = 16f / 9f)
        val widePair = solver.formSplitScreenPair(wideA, wideB)
        assertEquals(0f, widePair.dividerYawDeg, 0.05f)
        assertEquals(60.6f, widePair.totalWidthDeg, 0.1f)
        assertEquals(0.5f, widePair.splitRatio, 0.02f)
        assertTrue(solver.isSideBySide(widePair.left, widePair.right))
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(widePair.left))
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(widePair.right))

        // Unrelated panels are not reported as a split pair.
        assertFalse(solver.isSideBySide(spatialPose(yawDeg = -25f), spatialPose(yawDeg = 25f)))
    }

    // ── 3. Spatial Tab Groups, Tear-out & PiP ───────────────────────────────

    @Test
    fun tabGrouping_groupsDedupesAndCyclesTabs() {
        val mgr = tabManager()
        assertTrue(mgr.stacks.isEmpty())

        val stack = mgr.createStack("Research", pose = spatialPose(yawDeg = -5f))
        assertEquals("stack-1", stack.id)
        assertEquals("Research", stack.title)
        assertEquals(0, stack.tabCount)
        assertTrue(stack.isEmpty)
        assertNull(stack.activeTabId)
        assertEquals(-5f, stack.pose.azimuthDeg, 0.05f)

        val chrome = mgr.addTab(
            stack.id,
            SpatialTabRequest(
                title = "Chrome",
                kind = WindowKind.ANDROID_APP,
                target = "com.android.chrome",
                windowId = "win-chrome",
            ),
        )!!
        assertEquals("tab-1", chrome.id)
        assertEquals("Chrome", chrome.title)
        assertEquals("com.android.chrome", chrome.target)
        assertEquals("win-chrome", chrome.windowId)
        var stored = mgr.state.value.stackById(stack.id)!!
        assertEquals(listOf("tab-1"), stored.tabIds)
        assertEquals("tab-1", stored.activeTabId)
        assertFalse(stored.isEmpty)

        val docs = mgr.addTab(
            stack.id,
            SpatialTabRequest("Docs", WindowKind.WEB_PANEL, "https://docs.google.com"),
        )!!
        assertEquals("tab-2", docs.id)
        val gmail = mgr.addTab(
            stack.id,
            SpatialTabRequest("Gmail", WindowKind.WEB_PANEL, "https://mail.google.com", activate = false),
        )!!
        assertEquals("tab-3", gmail.id)
        stored = mgr.state.value.stackById(stack.id)!!
        assertEquals(listOf("tab-1", "tab-2", "tab-3"), stored.tabIds)
        assertEquals("tab-2", stored.activeTabId) // activate=false kept Docs active

        // Re-adding the same kind + target in the same stack focuses it, no duplicate.
        val duplicate = mgr.addTab(
            stack.id,
            SpatialTabRequest("Docs again", WindowKind.WEB_PANEL, "  https://docs.google.com  "),
        )!!
        assertEquals("tab-2", duplicate.id)
        assertEquals(3, mgr.tabs.size)
        assertEquals(3, mgr.state.value.stackById(stack.id)!!.tabCount)
        assertEquals("tab-2", mgr.state.value.stackById(stack.id)!!.activeTabId)

        mgr.selectTab(stack.id, "tab-1")
        assertEquals("tab-1", mgr.state.value.stackById(stack.id)!!.activeTabId)
        val reActivated = mgr.addTab(
            stack.id,
            SpatialTabRequest("Docs", WindowKind.WEB_PANEL, "https://docs.google.com"),
        )!!
        assertEquals("tab-2", reActivated.id)
        assertEquals("tab-2", mgr.state.value.stackById(stack.id)!!.activeTabId)

        // Same target under a different kind is a distinct tab.
        val docsApp = mgr.addTab(
            stack.id,
            SpatialTabRequest("Docs App", WindowKind.ANDROID_APP, "https://docs.google.com", activate = false),
        )!!
        assertEquals("tab-4", docsApp.id)
        assertEquals(4, mgr.tabs.size)

        // Selection & relative cycling with wrap-around.
        assertEquals("tab-3", mgr.selectTab(stack.id, "tab-3")?.activeTabId)
        assertEquals("tab-4", mgr.selectRelativeTab(stack.id, 1)?.activeTabId)
        assertEquals("tab-1", mgr.selectRelativeTab(stack.id, 1)?.activeTabId)
        assertEquals("tab-4", mgr.selectRelativeTab(stack.id, -1)?.activeTabId)
        assertEquals(listOf("tab-1", "tab-2", "tab-3", "tab-4"), mgr.state.value.stackById(stack.id)!!.tabIds)
        assertNull(mgr.selectTab(stack.id, "tab-999"))
        assertNull(mgr.selectTab("stack-999", "tab-1"))
        assertNull(mgr.selectRelativeTab("stack-999", 1))

        // Invalid adds.
        assertNull(mgr.addTab("stack-999", SpatialTabRequest("Orphan", target = "com.orphan")))
        assertNull(mgr.addTab(stack.id, SpatialTabRequest("Blank", target = "   ")))

        // Seeded stack: blank title defaults, blank tab title falls back to target.
        val seeded = mgr.createStack(
            "   ",
            initialTab = SpatialTabRequest(title = "", kind = WindowKind.WEB_PANEL, target = "https://example.com"),
        )
        assertEquals("stack-2", seeded.id)
        assertEquals("Stack", seeded.title)
        assertEquals(1, seeded.tabCount)
        assertEquals("tab-5", seeded.activeTabId)
        assertEquals("https://example.com", mgr.state.value.tabById("tab-5")?.title)

        // Empty stacks cannot cycle.
        val empty = mgr.createStack("Empty")
        assertNull(mgr.selectRelativeTab(empty.id, 1))
        assertEquals(3, mgr.stacks.size)
        assertEquals(5, mgr.tabs.size)
    }

    @Test
    fun tabTearOut_floatsTabAndKeepsRemainingStackFocused() {
        val mgr = tabManager()
        val stack = mgr.createStack(
            "Daily",
            initialTab = SpatialTabRequest("Inbox", WindowKind.ANDROID_APP, "com.google.android.gm"),
        )
        val inbox = stack.activeTabId!!
        assertEquals("tab-1", inbox)
        val calendar = mgr.addTab(
            stack.id,
            SpatialTabRequest("Calendar", WindowKind.ANDROID_APP, "com.google.android.calendar"),
        )!!
        val maps = mgr.addTab(
            stack.id,
            SpatialTabRequest("Maps", WindowKind.WEB_PANEL, "https://maps.google.com"),
        )!!
        assertEquals("tab-2", calendar.id)
        assertEquals("tab-3", maps.id)
        assertEquals("tab-3", mgr.state.value.stackById(stack.id)!!.activeTabId)

        // Tear out a non-active tab: the active tab stays focused.
        val floatPose = spatialPose(yawDeg = 12f, elevationDeg = 4f)
        val tearCalendar = mgr.tearOutTab(calendar.id, floatPose, nowMillis = 2_000L)!!
        assertEquals("tab-2", tearCalendar.tab.id)
        assertEquals("float-1", tearCalendar.floatingWindow.id)
        assertEquals("tab-2", tearCalendar.floatingWindow.tabId)
        assertEquals(floatPose, tearCalendar.floatingWindow.pose)
        assertEquals(2_000L, tearCalendar.floatingWindow.createdAtMillis)
        assertEquals(stack.id, tearCalendar.sourceStackId)
        assertEquals("tab-3", tearCalendar.sourceStackActiveTabId)
        assertFalse(tearCalendar.sourceStackRemoved)
        var stored = mgr.state.value.stackById(stack.id)!!
        assertEquals(listOf("tab-1", "tab-3"), stored.tabIds)
        assertEquals("tab-3", stored.activeTabId)
        assertEquals(1, mgr.floatingWindows.size)
        assertEquals(3, mgr.tabs.size) // floating tab still exists as a tab
        assertEquals(stack.id, mgr.state.value.stackForTab("tab-1")?.id)
        assertNull(mgr.state.value.stackForTab("tab-2"))
        assertEquals("float-1", mgr.state.value.floatingForTab("tab-2")?.id)

        // Tear out the active (last) tab: previous/remaining neighbor takes focus.
        val tearMaps = mgr.tearOutActiveTab(stack.id, spatialPose(yawDeg = -10f), nowMillis = 2_100L)!!
        assertEquals("tab-3", tearMaps.tab.id)
        assertEquals("float-2", tearMaps.floatingWindow.id)
        assertEquals("tab-1", tearMaps.sourceStackActiveTabId)
        assertFalse(tearMaps.sourceStackRemoved)
        stored = mgr.state.value.stackById(stack.id)!!
        assertEquals(listOf("tab-1"), stored.tabIds)
        assertEquals("tab-1", stored.activeTabId)

        // Tear out the final tab: the empty source stack is removed.
        val tearInbox = mgr.tearOutTab("tab-1", spatialPose(yawDeg = -20f), nowMillis = 2_200L)!!
        assertEquals("float-3", tearInbox.floatingWindow.id)
        assertTrue(tearInbox.sourceStackRemoved)
        assertNull(tearInbox.sourceStackActiveTabId)
        assertNull(mgr.state.value.stackById(stack.id))
        assertEquals(3, mgr.floatingWindows.size)
        assertTrue(mgr.stacks.isEmpty())

        // Already-floating or unknown tabs cannot be torn out again.
        assertNull(mgr.tearOutTab("tab-1", spatialPose(yawDeg = 1f)))
        assertNull(mgr.tearOutTab("missing-tab", spatialPose()))
        assertNull(mgr.tearOutActiveTab(stack.id))
        assertNull(mgr.tearOutActiveTab("stack-404"))

        // Dock a floating window with no target -> new stack at the floating pose.
        val docked = mgr.dockFloatingWindow("float-1", nowMillis = 2_300L)!!
        assertEquals("tab-2", docked.id)
        assertEquals(2, mgr.floatingWindows.size)
        val newStack = mgr.stacks.first { it.id == "stack-2" }
        assertEquals("Calendar", newStack.title)
        assertEquals(listOf("tab-2"), newStack.tabIds)
        assertEquals("tab-2", newStack.activeTabId)
        assertEquals(floatPose, newStack.pose)

        // Dock another floating window into an existing stack.
        val dockedAgain = mgr.dockFloatingWindow("float-2", newStack.id, nowMillis = 2_400L)!!
        assertEquals("tab-3", dockedAgain.id)
        val grown = mgr.state.value.stackById(newStack.id)!!
        assertEquals(listOf("tab-2", "tab-3"), grown.tabIds)
        assertEquals("tab-3", grown.activeTabId)
        assertEquals(1, mgr.floatingWindows.size)

        assertNull(mgr.dockFloatingWindow("float-404"))
        assertNull(mgr.dockFloatingWindow("float-2")) // already docked
    }

    @Test
    fun pipPinning_placesCornerMicroPanelsAndCleansUpWithTabs() {
        val mgr = tabManager()
        val stack = mgr.createStack(
            "Work",
            initialTab = SpatialTabRequest("Mail", WindowKind.ANDROID_APP, "com.mail"),
        )
        val mailTab = stack.activeTabId!!
        val chat = mgr.addTab(stack.id, SpatialTabRequest("Chat", WindowKind.ANDROID_APP, "com.chat"))!!
        val torn = mgr.tearOutTab(chat.id, spatialPose(yawDeg = 6f))!!
        assertEquals("float-1", torn.floatingWindow.id)

        // Pin a stacked tab to the top-right corner.
        val pipMail = mgr.pinTabToPip(mailTab, PipCorner.TOP_RIGHT, nowMillis = 3_000L)!!
        assertEquals("pip-1", pipMail.id)
        assertEquals(mailTab, pipMail.tabId)
        assertEquals("Mail", pipMail.title)
        assertEquals(WindowKind.ANDROID_APP, pipMail.kind)
        assertEquals("com.mail", pipMail.target)
        assertEquals(PipCorner.TOP_RIGHT, pipMail.corner)
        assertEquals(3_000L, pipMail.pinnedAtMillis)
        assertNull(pipMail.windowId)
        assertEquals(SpatialTabGroupManager.PIP_DEFAULT_WIDTH_METERS, pipMail.pose.widthMeters, 0.001f)
        assertTrue(pipMail.isMicroPanel)
        assertEquals(21f, pipMail.pose.azimuthDeg, 0.05f)
        assertEquals(11f, pipMail.pose.elevationDeg, 0.05f)
        assertEquals(1.8f, pipMail.pose.distanceMeters, 0.02f)
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(pipMail.pose))
        assertEquals(1, mgr.pipPanels.size)

        // Re-pinning the same tab moves the existing PiP instead of duplicating.
        val movedViaPin = mgr.pinTabToPip(mailTab, PipCorner.BOTTOM_LEFT, nowMillis = 3_100L)!!
        assertEquals("pip-1", movedViaPin.id)
        assertEquals(PipCorner.BOTTOM_LEFT, movedViaPin.corner)
        assertEquals(-21f, movedViaPin.pose.azimuthDeg, 0.05f)
        assertEquals(-11f, movedViaPin.pose.elevationDeg, 0.05f)
        assertEquals(3_000L, movedViaPin.pinnedAtMillis)
        assertEquals(1, mgr.pipPanels.size)

        // Pin a torn-out floating window to the bottom-right corner.
        val pipChat = mgr.pinWindowToPip(torn.floatingWindow.id, PipCorner.BOTTOM_RIGHT, nowMillis = 3_200L)!!
        assertEquals("pip-2", pipChat.id)
        assertEquals(chat.id, pipChat.tabId)
        assertEquals(torn.floatingWindow.id, pipChat.windowId)
        assertEquals("Chat", pipChat.title)
        assertEquals(PipCorner.BOTTOM_RIGHT, pipChat.corner)
        assertEquals(21f, pipChat.pose.azimuthDeg, 0.05f)
        assertEquals(-11f, pipChat.pose.elevationDeg, 0.05f)
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(pipChat.pose))
        assertEquals(2, mgr.pipPanels.size)

        // Re-pinning the same floating window updates it in place.
        val movedChat = mgr.pinWindowToPip(torn.floatingWindow.id, PipCorner.TOP_LEFT, nowMillis = 3_300L)!!
        assertEquals("pip-2", movedChat.id)
        assertEquals(PipCorner.TOP_LEFT, movedChat.corner)
        assertEquals(-21f, movedChat.pose.azimuthDeg, 0.05f)
        assertEquals(11f, movedChat.pose.elevationDeg, 0.05f)
        assertEquals(2, mgr.pipPanels.size)

        // Unknown sources / PiP ids are safe no-ops.
        assertNull(mgr.pinTabToPip("tab-404"))
        assertNull(mgr.pinWindowToPip("float-404"))
        assertNull(mgr.movePipToCorner("pip-404", PipCorner.TOP_RIGHT))
        assertNull(mgr.unpinPip("pip-404"))

        // Manual corner moves update pose and keep dimensions.
        val movedMail = mgr.movePipToCorner("pip-1", PipCorner.TOP_LEFT)!!
        assertEquals("pip-1", movedMail.id)
        assertEquals(PipCorner.TOP_LEFT, movedMail.corner)
        assertEquals(-21f, movedMail.pose.azimuthDeg, 0.05f)
        assertEquals(11f, movedMail.pose.elevationDeg, 0.05f)
        assertEquals(pipMail.pose.widthMeters, movedMail.pose.widthMeters, 0.001f)

        // Custom radius is clamped to hardware bounds; re-pinning tab from floating keeps link.
        val bigPip = mgr.pinTabToPip(
            tabId = chat.id,
            corner = PipCorner.BOTTOM_RIGHT,
            radiusMeters = 99f,
            widthMeters = 0.5f,
            nowMillis = 3_400L,
        )!!
        assertEquals("pip-2", bigPip.id)
        assertEquals(4.5f, bigPip.pose.distanceMeters, 0.01f)
        assertEquals(0.5f, bigPip.pose.widthMeters, 0.001f)
        assertTrue(bigPip.isMicroPanel)
        assertEquals(torn.floatingWindow.id, bigPip.windowId)
        assertEquals(PipCorner.BOTTOM_RIGHT, bigPip.corner)

        val unpinned = mgr.unpinPip("pip-2")!!
        assertEquals("pip-2", unpinned.id)
        assertEquals(1, mgr.pipPanels.size)

        // Removing a tab cleans up its PiP and empties/closes its stack.
        assertNotNull(mgr.removeTab(mailTab))
        assertTrue(mgr.stacks.isEmpty())
        assertTrue(mgr.pipPanels.isEmpty())
        // Removing the floating tab also removes its floating window.
        assertNotNull(mgr.removeTab(chat.id))
        assertTrue(mgr.floatingWindows.isEmpty())
        assertTrue(mgr.tabs.isEmpty())
        assertNull(mgr.removeTab(chat.id))
        assertTrue(mgr.stacks.isEmpty())
        assertTrue(mgr.floatingWindows.isEmpty())
        assertTrue(mgr.pipPanels.isEmpty())
        assertTrue(mgr.tabs.isEmpty())

        // closeFloatingWindow removes the window and its window-linked PiP.
        val second = mgr.createStack("Close Me", initialTab = SpatialTabRequest("One", target = "com.one"))
        val one = second.tabIds.first()
        val two = mgr.addTab(second.id, SpatialTabRequest("Two", target = "com.two"))!!
        val tornTwo = mgr.tearOutTab(two.id, spatialPose())!!
        val floatId = tornTwo.floatingWindow.id
        assertNotNull(mgr.pinWindowToPip(floatId))
        assertEquals(1, mgr.pipPanels.size)
        assertEquals(1, mgr.floatingWindows.size)
        val closedFloat = mgr.closeFloatingWindow(floatId)
        assertNotNull(closedFloat)
        assertTrue(mgr.floatingWindows.isEmpty())
        assertTrue(mgr.pipPanels.isEmpty())
        assertNull(mgr.closeFloatingWindow(floatId))
        // The torn tab still exists as a record; remove it before the closeStack check.
        assertNotNull(mgr.removeTab(two.id))

        // closeStack removes every stacked tab and its PiP panel.
        val three = mgr.addTab(second.id, SpatialTabRequest("Three", target = "com.three"))!!
        assertNotNull(mgr.pinTabToPip(one, PipCorner.TOP_RIGHT))
        assertNotNull(mgr.pinTabToPip(three.id, PipCorner.BOTTOM_LEFT))
        assertEquals(2, mgr.pipPanels.size)
        val closed = mgr.closeStack(second.id)!!
        assertEquals(second.id, closed.id)
        assertTrue(mgr.stacks.isEmpty())
        assertTrue(mgr.tabs.isEmpty())
        assertTrue(mgr.floatingWindows.isEmpty())
        assertTrue(mgr.pipPanels.isEmpty())
        assertNull(mgr.closeStack(second.id))
        assertNull(mgr.closeStack("stack-404"))
    }

    // ── 4. Universal Spatial Clipboard & Focus Timer ────────────────────────

    @Test
    fun clipboard_detectsPayloadTypesAndDedupesHistory() {
        val ids = AtomicInteger(0)
        val clipboard = UniversalSpatialClipboard(
            clock = { 1_000L },
            idGenerator = { "clip-${ids.incrementAndGet()}" },
        )

        val text = clipboard.copyText(
            text = "hello spatial world",
            sourceWindowId = "win-notes",
            label = "  Greeting  ",
            nowMillis = 1_010L,
        )!!
        assertEquals("clip-1", text.id)
        assertEquals(ClipboardPayloadType.TEXT, text.type)
        assertEquals("hello spatial world", text.content)
        assertEquals("win-notes", text.sourceWindowId)
        assertEquals("Greeting", text.label)
        assertEquals(1_010L, text.createdAtMillis)
        assertEquals("hello spatial world", text.preview)
        assertEquals(19, text.length)

        // URLs are auto-detected.
        val url = clipboard.copy("https://example.com/docs?q=1#top", sourceWindowId = "win-browser")!!
        assertEquals("clip-2", url.id)
        assertEquals(ClipboardPayloadType.URL, url.type)
        assertTrue(url.isUrl)
        assertFalse(text.isUrl)

        // Code snippets preserve exact whitespace and newlines.
        val codeSource = "fun main() {\n    println(\"hi\")\n}"
        val code = clipboard.copyCode(codeSource, sourceWindowId = "win-ide", label = "Kotlin")!!
        assertEquals("clip-3", code.id)
        assertEquals(ClipboardPayloadType.CODE, code.type)
        assertEquals(codeSource, code.content)
        assertEquals("fun main() { println(\"hi\") }", code.preview)

        // Long previews are truncated to 64 chars + ellipsis.
        val longText = clipboard.copyText("x".repeat(90))!!
        assertEquals("x".repeat(64) + "...", longText.preview)

        // Image URIs (explicit + auto-detected forms).
        val image = clipboard.copyImageUri("content://media/external/images/media/42", sourceWindowId = "win-photos")!!
        assertEquals(ClipboardPayloadType.IMAGE_URI, image.type)
        assertEquals("content://media/external/images/media/42", image.content)
        assertEquals(ClipboardPayloadType.IMAGE_URI, clipboard.copy("image://library/sunset")!!.type)
        assertEquals(ClipboardPayloadType.IMAGE_URI, clipboard.copy("file:///sdcard/DCIM/Cat.JPG?size=large")!!.type)
        assertEquals(ClipboardPayloadType.IMAGE_URI, clipboard.copy("data:image/png;base64,AAAA")!!.type)
        // URLs win even when they point at an image file.
        assertEquals(ClipboardPayloadType.URL, clipboard.copy("https://cdn.example.com/cat.png")!!.type)
        // Plain content falls back to text.
        assertEquals(ClipboardPayloadType.TEXT, clipboard.copy("plain note")!!.type)
        assertEquals(ClipboardPayloadType.TEXT, UniversalSpatialClipboard.detectPayloadType("   "))

        // Blank payloads are rejected.
        assertNull(clipboard.copy("   "))
        assertNull(clipboard.copyText(""))
        assertNull(clipboard.copyCode("\n\t "))

        assertEquals(10, clipboard.size)
        assertEquals("plain note", clipboard.latest?.content)
        assertEquals("plain note", clipboard.latestOfType(ClipboardPayloadType.TEXT)?.content)
        assertEquals(codeSource, clipboard.latestOfType(ClipboardPayloadType.CODE)?.content)
        assertEquals("clip-3", clipboard.items.first { it.type == ClipboardPayloadType.CODE }.id)

        // Copying identical type + content again promotes it without duplicating.
        val promoted = clipboard.copyText("hello spatial world", sourceWindowId = "win-notes", nowMillis = 1_200L)!!
        assertEquals("clip-11", promoted.id)
        assertEquals(10, clipboard.size)
        assertEquals("hello spatial world", clipboard.latest?.content)
        assertEquals(1, clipboard.items.count { it.content == "hello spatial world" })
        assertFalse(clipboard.items.any { it.id == "clip-1" })
        assertFalse(clipboard.removeItem("clip-1"))

        // find/remove/clear.
        assertNull(clipboard.itemById("clip-1"))
        assertEquals("hello spatial world", clipboard.itemById("clip-11")?.content)
        assertFalse(clipboard.removeItem("does-not-exist"))
        assertTrue(clipboard.removeItem("clip-11"))
        assertEquals(9, clipboard.size)
        assertFalse(clipboard.removeItem("clip-11"))
        clipboard.clearHistory()
        assertEquals(0, clipboard.size)
        assertNull(clipboard.latest)
        assertNull(clipboard.latestOfType(ClipboardPayloadType.URL))
    }

    @Test
    fun clipboard_ringBufferKeepsLastTwentyItems() {
        val ids = AtomicInteger(0)
        val clipboard = UniversalSpatialClipboard(
            clock = { 6_000L },
            idGenerator = { "c-${ids.incrementAndGet()}" },
        )
        assertEquals(20, clipboard.ringCapacity)
        val created = (1..25).map { i ->
            clipboard.copyText("item-$i", nowMillis = 6_000L + i)!!
        }
        assertEquals(25, created.map { it.id }.toSet().size)
        assertEquals(20, clipboard.size)
        assertEquals(20, clipboard.items.size)
        assertEquals("item-25", clipboard.latest?.content)
        assertEquals((25 downTo 6).map { "item-$it" }, clipboard.items.map { it.content })
        assertEquals(20, clipboard.items.map { it.id }.toSet().size)
        assertEquals("item-25", clipboard.latestOfType(ClipboardPayloadType.TEXT)?.content)
        assertFalse(clipboard.items.any { it.content == "item-5" })

        // Re-copying a surviving item promotes it without duplicating;
        // the freed slot means the oldest item is not evicted.
        val promoted = clipboard.copyText("item-10", nowMillis = 7_000L)!!
        assertEquals("item-10", clipboard.latest?.content)
        assertEquals(promoted.id, clipboard.latest?.id)
        assertEquals(20, clipboard.size)
        assertEquals(1, clipboard.items.count { it.content == "item-10" })
        assertEquals("item-6", clipboard.items.last().content)

        // A new distinct entry (same content, different type) evicts the oldest.
        clipboard.copyCode("item-25", nowMillis = 7_100L)
        assertEquals("item-25", clipboard.latest?.content)
        assertEquals(ClipboardPayloadType.CODE, clipboard.latest?.type)
        assertEquals(20, clipboard.size)
        assertEquals(2, clipboard.items.count { it.content == "item-25" })
        assertFalse(clipboard.items.any { it.content == "item-6" })
        assertEquals("item-7", clipboard.items.last().content)

        // Removing the latest CODE copy shifts the window; the promoted TEXT copy is on top.
        val latestId = clipboard.latest!!.id
        assertTrue(clipboard.removeItem(latestId))
        assertEquals(19, clipboard.size)
        assertEquals("item-10", clipboard.latest?.content)
        assertEquals(ClipboardPayloadType.TEXT, clipboard.latest?.type)
        assertEquals(1, clipboard.items.count { it.content == "item-25" })
        assertFalse(clipboard.removeItem(latestId))

        // Custom capacity is honored and clamped to at least one.
        val small = UniversalSpatialClipboard(maxHistory = 3, idGenerator = { "s-${ids.incrementAndGet()}" })
        (1..5).forEach { small.copyText("n-$it") }
        assertEquals(3, small.size)
        assertEquals(listOf("n-5", "n-4", "n-3"), small.items.map { it.content })
        val single = UniversalSpatialClipboard(maxHistory = 0, idGenerator = { "t-${ids.incrementAndGet()}" })
        assertEquals(1, single.ringCapacity)
        single.copyText("first")
        single.copyText("second")
        assertEquals(listOf("second"), single.items.map { it.content })
    }

    @Test
    fun clipboard_dragAndDropHandsOffPayloadBetweenWindows() {
        val ids = AtomicInteger(0)
        val clipboard = UniversalSpatialClipboard(
            clock = { 8_000L },
            idGenerator = { "d-${ids.incrementAndGet()}" },
        )

        // Capability registry.
        assertTrue(clipboard.registerDropTarget("win-editor", setOf(ClipboardPayloadType.TEXT, ClipboardPayloadType.CODE)))
        assertTrue(clipboard.registerDropTarget("win-browser", setOf(ClipboardPayloadType.URL, ClipboardPayloadType.IMAGE_URI)))
        assertTrue(clipboard.registerDropTarget("win-any"))
        assertFalse(clipboard.registerDropTarget("   "))
        assertTrue(clipboard.isDropTarget("win-editor"))
        assertEquals(ClipboardPayloadType.entries.toSet(), clipboard.acceptedTypesFor("win-any"))
        assertTrue(clipboard.unregisterDropTarget("win-any"))
        assertFalse(clipboard.unregisterDropTarget("win-any"))
        assertFalse(clipboard.isDropTarget("win-any"))
        assertNull(clipboard.dropOn("win-editor", 8_050L)) // no active drag

        // Blank drag content is rejected and starts no session.
        assertNull(clipboard.beginDrag("win-notes", "   ", nowMillis = 8_100L))
        assertNull(clipboard.dragSession.value)

        // Start a drag: payload is not in history until a drop succeeds.
        val session = clipboard.beginDrag(
            sourceWindowId = "win-notes",
            content = "drag me",
            type = ClipboardPayloadType.TEXT,
            label = "Note",
            nowMillis = 8_200L,
        )!!
        assertEquals("win-notes", session.sourceWindowId)
        assertEquals("drag me", session.payload.content)
        assertEquals(ClipboardPayloadType.TEXT, session.payload.type)
        assertEquals("Note", session.payload.label)
        assertEquals(8_200L, session.startedAtMillis)
        assertNull(session.hoveredWindowId)
        assertNotNull(clipboard.dragSession.value)
        assertNull(clipboard.latest)
        assertEquals("win-editor", clipboard.updateDragHover("win-editor")?.hoveredWindowId)
        assertEquals("win-editor", clipboard.dragSession.value?.hoveredWindowId)
        assertNull(clipboard.updateDragHover(null)?.hoveredWindowId)

        // Rejected: source window itself.
        val sameWindow = clipboard.dropOn("win-notes", 8_300L)!!
        assertFalse(sameWindow.accepted)
        assertEquals("win-notes", sameWindow.targetWindowId)
        assertNotNull(sameWindow.reason)
        assertEquals(8_300L, sameWindow.droppedAtMillis)
        assertNotNull(clipboard.dragSession.value)
        assertNull(clipboard.latest)
        assertEquals(sameWindow, clipboard.lastDrop.value)

        // Rejected: unregistered target.
        val unknown = clipboard.dropOn("win-ghost", 8_310L)!!
        assertFalse(unknown.accepted)
        assertTrue(unknown.reason!!.contains("not a registered"))
        assertNotNull(clipboard.dragSession.value)

        // Rejected: target does not accept this payload type.
        val wrongType = clipboard.dropOn("win-browser", 8_320L)!!
        assertFalse(wrongType.accepted)
        assertTrue(wrongType.reason!!.contains("does not accept"))
        assertNotNull(clipboard.dragSession.value)
        assertEquals("win-browser", clipboard.dragSession.value?.hoveredWindowId)
        assertNull(clipboard.latest)

        // Accepted drop hands off the payload and records it in history.
        val accepted = clipboard.dropOn("win-editor", 8_400L)!!
        assertTrue(accepted.accepted)
        assertNull(accepted.reason)
        assertEquals("drag me", accepted.payload.content)
        assertEquals("win-notes", accepted.sourceWindowId)
        assertEquals("win-editor", accepted.targetWindowId)
        assertEquals(8_400L, accepted.droppedAtMillis)
        assertEquals("win-notes", accepted.payload.sourceWindowId)
        assertEquals(8_400L, accepted.payload.createdAtMillis)
        assertNull(clipboard.dragSession.value)
        assertEquals(accepted, clipboard.lastDrop.value)
        assertEquals(1, clipboard.size)
        assertEquals("drag me", clipboard.latest?.content)
        assertEquals(ClipboardPayloadType.TEXT, clipboard.latest?.type)
        assertEquals("win-notes", clipboard.latest?.sourceWindowId)
        assertNull(clipboard.dropOn("win-editor", 8_450L)) // session cleared

        // URL drag auto-detects and is accepted by the browser target.
        val urlSession = clipboard.beginDrag("win-notes", "https://blood.aura/docs", nowMillis = 8_500L)!!
        assertEquals(ClipboardPayloadType.URL, urlSession.payload.type)
        val urlDrop = clipboard.dropOn("win-browser", 8_600L)!!
        assertTrue(urlDrop.accepted)
        assertEquals(ClipboardPayloadType.URL, clipboard.latest?.type)
        assertEquals("https://blood.aura/docs", clipboard.latest?.content)

        // Image URI drag auto-detects and is accepted by the browser target.
        val imageSession = clipboard.beginDrag("win-photos", "image://gallery/sunset", nowMillis = 8_700L)!!
        assertEquals(ClipboardPayloadType.IMAGE_URI, imageSession.payload.type)
        val imageDrop = clipboard.dropOn("win-browser", 8_750L)!!
        assertTrue(imageDrop.accepted)
        assertEquals(ClipboardPayloadType.IMAGE_URI, clipboard.latest?.type)

        // Cancelling drops the in-flight payload without touching history.
        val beforeCancel = clipboard.size
        val cancelled = clipboard.beginDrag("win-notes", "do not record", nowMillis = 8_800L)!!
        assertEquals(cancelled, clipboard.cancelDrag())
        assertNull(clipboard.dragSession.value)
        assertNull(clipboard.dropOn("win-editor", 8_850L))
        assertEquals(beforeCancel, clipboard.size)
        assertFalse(clipboard.items.any { it.content == "do not record" })
        assertNull(clipboard.cancelDrag())

        // Explicit payload item handoff to the code-aware editor.
        val item = SpatialClipboardItem(
            id = "item-77",
            type = ClipboardPayloadType.CODE,
            content = "val x = 1",
            sourceWindowId = "win-ide",
            label = "Kotlin",
            createdAtMillis = 100L,
        )
        val codeSession = clipboard.beginDrag("win-ide", item, nowMillis = 9_000L)
        assertEquals("item-77", codeSession.payload.id)
        val codeDrop = clipboard.dropOn("win-editor", 9_100L)!!
        assertTrue(codeDrop.accepted)
        assertEquals("item-77", clipboard.latest?.id)
        assertEquals("val x = 1", clipboard.latest?.content)
        assertEquals(ClipboardPayloadType.CODE, clipboard.latest?.type)
        assertEquals("Kotlin", clipboard.latest?.label)
        assertEquals("win-ide", clipboard.latest?.sourceWindowId)
        assertEquals(9_100L, clipboard.latest?.createdAtMillis)
        assertEquals(beforeCancel + 1, clipboard.size)
    }

    // ── 5. Focus / Pomodoro Spatial Ring Timer ──────────────────────────────

    @Test
    fun focusTimer_pomodoroCyclesProgressAndOverflow() {
        val config = PomodoroConfig(
            focusSeconds = 10,
            shortBreakSeconds = 4,
            longBreakSeconds = 7,
            focusSessionsPerLongBreak = 2,
            autoAdvance = true,
        )
        val timer = SpatialFocusTimer(config = config, clock = { 1_000L })

        var s = timer.current
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(10, s.remainingSeconds)
        assertEquals(10, s.totalSeconds)
        assertFalse(s.running)
        assertEquals(0, s.completedFocusSessions)
        assertEquals(0, s.cycleIndex)
        assertEquals(0f, s.progress, 0.0001f)
        assertEquals(0f, s.ringArcDegrees, 0.0001f)
        assertEquals("00:10", s.formattedRemaining)
        assertFalse(s.isFinished)
        assertNull(s.lastTickAtMillis)
        assertEquals(0f, timer.progress, 0.0001f)

        // Paused timer ignores both step and wall-clock ticks.
        assertEquals(10, timer.tickSeconds(3, nowMillis = 1_100L).remainingSeconds)
        assertEquals(10, timer.tick(nowMillis = 5_000L).remainingSeconds)

        s = timer.start(nowMillis = 1_000L)
        assertTrue(s.running)
        assertEquals(1_000L, s.lastTickAtMillis)

        s = timer.tickSeconds(3, nowMillis = 1_003L)
        assertEquals(7, s.remainingSeconds)
        assertEquals(0.3f, s.progress, 0.0001f)
        assertEquals(108f, s.ringArcDegrees, 0.01f)
        assertEquals("00:07", s.formattedRemaining)
        assertEquals(1_003L, s.lastTickAtMillis)

        // Wall-clock tick: 2.5s elapsed advances 2 whole seconds and keeps the remainder.
        s = timer.tick(nowMillis = 3_503L)
        assertEquals(5, s.remainingSeconds)
        assertEquals(3_003L, s.lastTickAtMillis)
        assertEquals(0.5f, s.progress, 0.0001f)
        assertEquals(180f, s.ringArcDegrees, 0.01f)

        s = timer.tick(nowMillis = 3_900L) // only 0.9s since anchor
        assertEquals(5, s.remainingSeconds)
        assertEquals(3_003L, s.lastTickAtMillis)

        s = timer.tick(nowMillis = 4_003L) // now 1.0s since anchor
        assertEquals(4, s.remainingSeconds)
        assertEquals(4_003L, s.lastTickAtMillis)

        // Pause freezes time.
        s = timer.pause()
        assertFalse(s.running)
        assertNull(s.lastTickAtMillis)
        assertEquals(4, s.remainingSeconds)
        assertEquals(4, timer.tickSeconds(5, nowMillis = 5_000L).remainingSeconds)
        assertEquals(4, timer.tick(nowMillis = 9_999L).remainingSeconds)

        // Resume; finishing focus #1 auto-starts a short break.
        s = timer.start(nowMillis = 5_000L)
        assertTrue(s.running)
        s = timer.tickSeconds(4, nowMillis = 5_004L)
        assertEquals(FocusPhase.SHORT_BREAK, s.phase)
        assertEquals(4, s.remainingSeconds)
        assertEquals(4, s.totalSeconds)
        assertEquals(1, s.completedFocusSessions)
        assertEquals(1, s.cycleIndex)
        assertTrue(s.running)
        assertEquals(0f, s.progress, 0.0001f)
        assertEquals("00:04", s.formattedRemaining)

        // Short break completes -> next focus.
        s = timer.tickSeconds(4, nowMillis = 5_008L)
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(10, s.remainingSeconds)
        assertEquals(10, s.totalSeconds)
        assertEquals(1, s.completedFocusSessions)
        assertEquals(1, s.cycleIndex)
        assertTrue(s.running)

        // Focus #2 completes -> long break (2 sessions per long break).
        s = timer.tickSeconds(10, nowMillis = 5_018L)
        assertEquals(FocusPhase.LONG_BREAK, s.phase)
        assertEquals(7, s.remainingSeconds)
        assertEquals(7, s.totalSeconds)
        assertEquals(2, s.completedFocusSessions)
        assertEquals(0, s.cycleIndex)
        assertTrue(s.running)

        // Long break completes -> focus.
        s = timer.tickSeconds(7, nowMillis = 5_025L)
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(10, s.remainingSeconds)
        assertEquals(2, s.completedFocusSessions)
        assertEquals(0, s.cycleIndex)

        // Overflow: 12 seconds finishes the 10s focus and consumes 2s of the short break.
        s = timer.tickSeconds(12, nowMillis = 5_037L)
        assertEquals(FocusPhase.SHORT_BREAK, s.phase)
        assertEquals(2, s.remainingSeconds)
        assertEquals(4, s.totalSeconds)
        assertEquals(3, s.completedFocusSessions)
        assertEquals(1, s.cycleIndex)
        assertTrue(s.running)
        assertEquals(0.5f, s.progress, 0.0001f)
        assertEquals(180f, s.ringArcDegrees, 0.01f)

        // Skip advances the phase without counting a completed focus.
        s = timer.skip(nowMillis = 5_100L)
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(10, s.remainingSeconds)
        assertEquals(3, s.completedFocusSessions)
        assertTrue(s.running)
        assertEquals(5_100L, s.lastTickAtMillis)

        // Non-positive tick is a no-op while running.
        assertEquals(10, timer.tickSeconds(0, nowMillis = 5_200L).remainingSeconds)
        assertEquals(10, timer.tickSeconds(-3, nowMillis = 5_200L).remainingSeconds)

        // Reset clears the whole cycle.
        s = timer.reset()
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(10, s.remainingSeconds)
        assertEquals(10, s.totalSeconds)
        assertFalse(s.running)
        assertEquals(0, s.completedFocusSessions)
        assertEquals(0, s.cycleIndex)
        assertNull(s.lastTickAtMillis)
        assertEquals(0f, s.progress, 0.0001f)
        assertEquals("00:10", s.formattedRemaining)
    }

    @Test
    fun focusTimer_manualAdvanceAndDefaults() {
        val config = PomodoroConfig(
            focusSeconds = 5,
            shortBreakSeconds = 3,
            longBreakSeconds = 6,
            focusSessionsPerLongBreak = 2,
            autoAdvance = false,
        )
        val timer = SpatialFocusTimer(config = config, clock = { 2_000L })

        var s = timer.start(nowMillis = 2_000L)
        assertTrue(s.running)
        s = timer.tickSeconds(5, nowMillis = 2_005L)
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(0, s.remainingSeconds)
        assertFalse(s.running)
        assertTrue(s.isFinished)
        assertEquals(1f, s.progress, 0.0001f)
        assertEquals(360f, s.ringArcDegrees, 0.01f)
        assertEquals("00:00", s.formattedRemaining)
        assertEquals(1, s.completedFocusSessions)
        assertEquals(1, s.cycleIndex)
        assertNull(s.lastTickAtMillis)

        // Frozen at zero until explicitly started again.
        assertEquals(0, timer.tickSeconds(4, nowMillis = 2_100L).remainingSeconds)
        assertEquals(0, timer.tick(nowMillis = 2_150L).remainingSeconds)

        // Starting a finished timer rolls into the short break.
        s = timer.start(nowMillis = 2_100L)
        assertEquals(FocusPhase.SHORT_BREAK, s.phase)
        assertEquals(3, s.remainingSeconds)
        assertEquals(3, s.totalSeconds)
        assertTrue(s.running)
        s = timer.tickSeconds(3, nowMillis = 2_103L)
        assertEquals(FocusPhase.SHORT_BREAK, s.phase)
        assertEquals(0, s.remainingSeconds)
        assertFalse(s.running)
        assertEquals(1, s.completedFocusSessions)

        // Starting again rolls into focus.
        s = timer.start(nowMillis = 2_200L)
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(5, s.remainingSeconds)
        assertTrue(s.running)

        // Skip while paused stays paused; skip while running stays running.
        timer.pause()
        s = timer.skip(nowMillis = 2_300L)
        assertEquals(FocusPhase.SHORT_BREAK, s.phase)
        assertEquals(3, s.remainingSeconds)
        assertFalse(s.running)
        assertNull(s.lastTickAtMillis)
        s = timer.start(nowMillis = 2_400L)
        s = timer.skip(nowMillis = 2_410L)
        assertEquals(FocusPhase.FOCUS, s.phase)
        assertEquals(5, s.remainingSeconds)
        assertTrue(s.running)
        assertEquals(2_410L, s.lastTickAtMillis)

        // toggle() flips running state.
        s = timer.toggle(nowMillis = 2_500L)
        assertFalse(s.running)
        s = timer.toggle(nowMillis = 2_510L)
        assertTrue(s.running)
        // First tick after start anchors the clock when lastTickAtMillis was null.
        timer.pause()
        timer.start(nowMillis = 2_600L)
        assertEquals(5, timer.tick(nowMillis = 2_600L).remainingSeconds)
        assertEquals(4, timer.tick(nowMillis = 3_600L).remainingSeconds)

        // Default 25-minute timer + spatial ring anchor pose inside the FOV.
        val standard = SpatialFocusTimer(clock = { 3_000L })
        assertEquals(FocusPhase.FOCUS, standard.current.phase)
        assertEquals(25 * 60, standard.current.totalSeconds)
        assertEquals("25:00", standard.current.formattedRemaining)
        assertFalse(standard.current.running)
        val ring = SpatialFocusTimer.ringAnchorPose()
        assertTrue(AuraHardwareProfile.isPanelFullyInFov(ring))
        assertEquals(-9f, ring.elevationDeg, 0.05f)
        assertTrue(ring.y < 0f)
        assertEquals(0f, ring.yawDeg, 0.05f)
        assertEquals(12f, ring.curveDeg, 0.001f)

        // Degenerate configuration durations clamp to at least one second.
        val degenerate = PomodoroConfig(
            focusSeconds = 0,
            shortBreakSeconds = -5,
            longBreakSeconds = 0,
            focusSessionsPerLongBreak = 0,
        )
        assertEquals(1, degenerate.durationFor(FocusPhase.FOCUS))
        assertEquals(1, degenerate.durationFor(FocusPhase.SHORT_BREAK))
        assertEquals(1, degenerate.durationFor(FocusPhase.LONG_BREAK))
        assertEquals(1, degenerate.normalizedSessionsPerLongBreak())
    }
}
