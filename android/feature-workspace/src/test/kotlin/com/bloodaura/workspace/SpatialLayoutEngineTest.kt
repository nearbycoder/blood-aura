package com.bloodaura.workspace

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class SpatialLayoutEngineTest {

    private val engine = SpatialLayoutEngine()

    @Test
    fun hardwareProfile_matchesXrealAuraSpec() {
        assertEquals(70f, AuraHardwareProfile.FOV_DIAGONAL_DEG, 0.001f)
        assertEquals(1920, AuraHardwareProfile.RESOLUTION_PER_EYE_W)
        assertEquals(1200, AuraHardwareProfile.RESOLUTION_PER_EYE_H)
        assertEquals(4_608_000, AuraHardwareProfile.PIXELS_TOTAL)
        assertEquals(32f, AuraHardwareProfile.PPD, 0.001f)
        assertEquals(1050, AuraHardwareProfile.PEAK_NITS)
        assertEquals(120, AuraHardwareProfile.MAX_REFRESH_HZ)
        assertEquals(0..5, AuraHardwareProfile.DIMMING_LEVELS)
        assertTrue(AuraHardwareProfile.ADDITIVE_OPTICS)
        assertEquals(54f, AuraHardwareProfile.COMFORT_CONE_H_DEG, 0.001f)
        assertEquals(34f, AuraHardwareProfile.COMFORT_CONE_V_DEG, 0.001f)
        assertEquals(48, AuraHardwareProfile.SNAPDRAGON_TOPS)
        assertEquals(26, AuraHardwareProfile.HAND_JOINT_COUNT)
        // A 70° diagonal on a 16:10 panel yields ~61.4° horizontal × 40.7° vertical.
        assertEquals(61.4f, AuraHardwareProfile.FOV_HORIZONTAL_DEG, 0.1f)
        assertEquals(40.7f, AuraHardwareProfile.FOV_VERTICAL_DEG, 0.1f)
        // Width that fills the full horizontal FOV at 2 m.
        assertEquals(2.376f, AuraHardwareProfile.fovWidthMetersAt(2f), 0.01f)
        // 32 PPD means 10° spans 320 px.
        assertEquals(320, AuraHardwareProfile.pixelsForDegrees(10f))
        // 18.4° panel at 2.1 m -> ~18.4° angular width.
        assertEquals(18.4f, AuraHardwareProfile.angularWidthDeg(0.68f, 2.1f), 0.1f)
    }

    @Test
    fun emptyInput_returnsEmptySolution() {
        val solution = engine.solve(WorkspaceLayout.PANORAMIC_ARC, 0)
        assertTrue(solution.placements.isEmpty())
        assertTrue(solution.poses.isEmpty())
        assertEquals(0, solution.comfortCount)
        assertEquals(0, solution.fullyInFovCount)
    }

    @Test
    fun panoramicArc_threeWindows_fitInsideComfortCone() {
        val solution = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            count = 3,
            radiusMeters = 2.1f,
        )
        assertEquals(3, solution.placements.size)
        // Radius grows just enough to fit 3 windows + gaps inside the 54° cone.
        assertTrue("radius should expand for a 3-up comfort fit", solution.radiusMeters > 2.1f)
        assertEquals(24f, solution.curvatureDeg, 0.001f)
        assertEquals(3, solution.comfortCount)
        assertEquals(3, solution.fullyInFovCount)

        val sorted = solution.placements.sortedBy { it.yawOffsetDeg }
        // Focused window (index 0) takes the centre slot.
        assertEquals(0, sorted[1].index)
        assertEquals(0f, sorted[1].yawOffsetDeg, 0.01f)
        assertTrue(sorted[0].yawOffsetDeg < -5f)
        assertTrue(sorted[2].yawOffsetDeg > 5f)
        assertEquals(-sorted[0].yawOffsetDeg, sorted[2].yawOffsetDeg, 0.05f)
        // Everything stays inside the central 54° comfort cone.
        for (placement in sorted) {
            assertTrue(
                "comfort edge exceeded: ${placement.yawOffsetDeg} + ${placement.angularWidthDeg / 2f}",
                abs(placement.yawOffsetDeg) + placement.angularWidthDeg / 2f <= AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f + 0.05f,
            )
            assertEquals(0f, placement.elevationDeg, 0.001f)
            assertEquals(solution.radiusMeters, placement.pose.distanceMeters, 0.02f)
            assertEquals(24f, placement.pose.curveDeg, 0.001f)
            assertEquals(1f, placement.pose.scale, 0.001f)
            // Panels face the user: yaw equals azimuth relative to origin.
            assertEquals(placement.pose.azimuthDeg, placement.pose.yawDeg, 0.01f)
            assertEquals(0f, placement.pose.pitchDeg, 0.001f)
        }
    }

    @Test
    fun panoramicArc_focusedIndexRotatesToCenter() {
        val solution = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            count = 5,
            radiusMeters = 2.1f,
            focusedIndex = 2,
        )
        assertEquals(5, solution.placements.size)
        val byIndex = solution.placements.associateBy { it.index }
        val focused = byIndex.getValue(2)
        assertEquals(0f, focused.yawOffsetDeg, 0.01f)
        assertTrue(focused.inComfortCone)
        assertTrue(focused.fullyInFov)
        // Immediate neighbours sit inside the 70° FOV with a gap of ~2.5°.
        val left = byIndex.getValue(1)
        val right = byIndex.getValue(3)
        assertEquals(-right.yawOffsetDeg, left.yawOffsetDeg, 0.01f)
        assertTrue(left.fullyInFov)
        assertTrue(right.fullyInFov)
        // Furthest windows fall outside the FOV (parked/hibernated).
        val farLeft = byIndex.getValue(0)
        val farRight = byIndex.getValue(4)
        assertFalse(farLeft.fullyInFov)
        assertFalse(farRight.fullyInFov)
        // Sorted output is in original window order.
        assertEquals(listOf(0, 1, 2, 3, 4), solution.placements.map { it.index })
    }

    @Test
    fun panoramicArc_unlimitedWindowsWrapAroundFullRing() {
        val solution = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            count = 40,
            radiusMeters = 2.1f,
            focusedIndex = 10,
        )
        assertEquals(40, solution.placements.size)
        assertEquals(0f, solution.placements.first { it.index == 10 }.yawOffsetDeg, 0.01f)
        // Angles cover the whole circle with no duplicates.
        val roundedAngles = solution.placements.map { Math.round(it.yawOffsetDeg).toInt() % 360 }.toSet()
        assertEquals(40, roundedAngles.size)
        assertTrue(solution.maxAbsYawDeg > 170f)
        for (placement in solution.placements) {
            assertEquals(2.1f, placement.pose.distanceMeters, 0.02f)
            assertTrue(placement.yawOffsetDeg in -180f..180f)
        }
    }

    @Test
    fun panoramicArc_largeWindowsPushRadiusOut() {
        val solution = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            count = 3,
            radiusMeters = 2.1f,
            widthMeters = 1.2f,
        )
        assertTrue(solution.radiusMeters > 3.0f)
        assertTrue(solution.placements.all { it.fullyInFov })
        // Radius never exceeds the protocol maximum of 4.5 m.
        val huge = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            count = 3,
            radiusMeters = 4.5f,
            widthMeters = 4.0f,
        )
        assertEquals(4.5f, huge.radiusMeters, 0.001f)
    }

    @Test
    fun cinemaHero_centersHeroAndTucksAuxBelow() {
        val windows = List(4) { LayoutWindowSpec(widthMeters = 0.68f, aspectRatio = 1.6f) }
        val solution = engine.solve(
            layout = WorkspaceLayout.CINEMA_HERO,
            windows = windows,
            focusedIndex = 0,
        )
        assertEquals(4, solution.placements.size)
        assertEquals(42f, solution.curvatureDeg, 0.001f)
        val hero = solution.placements.first { it.index == 0 }
        assertEquals(0f, hero.yawOffsetDeg, 0.01f)
        assertEquals(-2f, hero.elevationDeg, 0.01f)
        // A panel below eye line tilts its face up toward the user.
        assertEquals(2f, hero.pose.pitchDeg, 0.01f)
        assertTrue(hero.pose.widthMeters >= 2.4f)
        assertTrue(hero.fullyInFov)
        assertTrue(hero.inComfortCone)
        assertEquals(42f, hero.pose.curveDeg, 0.001f)

        val aux = solution.placements.filter { it.index != 0 }
        assertEquals(3, aux.size)
        for (placement in aux) {
            assertTrue(placement.elevationDeg < hero.elevationDeg - 5f)
            assertTrue(placement.pose.widthMeters <= hero.pose.widthMeters * 0.45f + 0.001f)
            assertTrue(placement.inFov)
            assertTrue(placement.elevationDeg in -17f..-10f)
        }
        // Aux panels are symmetrically arranged around the hero.
        assertEquals(-aux.last().yawOffsetDeg, aux.first().yawOffsetDeg, 0.01f)
        val centerAux = aux.first { it.index == 2 }
        assertEquals(0f, centerAux.yawOffsetDeg, 0.01f)
    }

    @Test
    fun cinemaHero_focusedWindowCanBeAuxIndex() {
        val solution = engine.solve(
            layout = WorkspaceLayout.CINEMA_HERO,
            count = 3,
            focusedIndex = 2,
        )
        val hero = solution.placements.first { it.index == 2 }
        assertEquals(0f, hero.yawOffsetDeg, 0.01f)
        assertTrue(hero.pose.widthMeters >= 2.4f)
        assertTrue(solution.placements.first { it.index == 0 }.elevationDeg < -10f)
    }

    @Test
    fun tieredWall_sixWindows_gridFitsFovAcrossThreeColumns() {
        val solution = engine.solve(
            layout = WorkspaceLayout.TIERED_WALL,
            count = 6,
            radiusMeters = 2.4f,
        )
        assertEquals(6, solution.placements.size)
        assertEquals(18f, solution.curvatureDeg, 0.001f)
        assertEquals(6, solution.fullyInFovCount)
        // Focused window is the top-row centre cell.
        val focused = solution.placements.first { it.index == 0 }
        assertEquals(0f, focused.yawOffsetDeg, 0.01f)
        assertTrue(focused.elevationDeg > 0f)
        assertTrue(focused.inComfortCone)
        // 3 columns × 2 rows. Only two windows share x = 0 (centre column).
        val centreColumn = solution.placements.filter { abs(it.pose.x) < 0.001f }
        assertEquals(2, centreColumn.size)
        // Lower row sits further back (tiered depth) and below eye line.
        val lowerRow = solution.placements.filter { it.pose.y < 0f }
        val upperRow = solution.placements.filter { it.pose.y > 0f }
        assertEquals(3, lowerRow.size)
        assertEquals(3, upperRow.size)
        assertTrue(lowerRow.all { it.pose.z > upperRow.first().pose.z })
        // Every panel faces the user.
        for (placement in solution.placements) {
            assertEquals(placement.pose.azimuthDeg, placement.pose.yawDeg, 0.01f)
            assertEquals(-placement.elevationDeg, placement.pose.pitchDeg, 0.01f)
        }
    }

    @Test
    fun tieredWall_twelveWindows_bumpsRadiusAndKeepsCentersInFov() {
        val solution = engine.solve(
            layout = WorkspaceLayout.TIERED_WALL,
            count = 12,
            radiusMeters = 2.4f,
        )
        assertEquals(12, solution.placements.size)
        assertTrue("5-column grid needs more distance", solution.radiusMeters > 2.4f)
        assertTrue(solution.placements.all { it.inFov })
        // 5 columns × 3 rows, all 12 positions distinct; focused sits on the centre line.
        val positions = solution.placements.map { Triple(Math.round(it.pose.x * 100), Math.round(it.pose.y * 100), Math.round(it.pose.z * 100)) }
        assertEquals(12, positions.toSet().size)
        val rows = solution.placements.map { Math.round(it.pose.z * 100) }.toSet()
        assertEquals(3, rows.size)
        assertTrue(solution.comfortCount >= 6)
    }

    @Test
    fun carouselRing_evenlySpacedAndFocusedAtFront() {
        val solution = engine.solve(
            layout = WorkspaceLayout.CAROUSEL_RING,
            count = 8,
            radiusMeters = 2.0f,
            focusedIndex = 0,
        )
        assertEquals(8, solution.placements.size)
        assertEquals(20f, solution.curvatureDeg, 0.001f)
        val byIndex = solution.placements.associateBy { it.index }
        assertEquals(0f, byIndex.getValue(0).yawOffsetDeg, 0.01f)
        assertTrue(byIndex.getValue(0).pose.z > 1.9f)
        // 45° steps around the full 360° ring.
        val yaws = solution.placements.map { Math.round(it.yawOffsetDeg).toInt() }.sorted()
        assertEquals(listOf(-135, -90, -45, 0, 45, 90, 135, 180), yaws)
        for (placement in solution.placements) {
            assertEquals(2.0f, placement.pose.distanceMeters, 0.02f)
            assertEquals(0f, placement.elevationDeg, 0.001f)
        }
        // Rear panels have negative Z.
        assertTrue(byIndex.getValue(4).pose.z < 0f)
        // Only the front panel centre sits inside the 70° FOV; the rear panels wrap behind.
        assertEquals(1, solution.placements.count { it.inFov })
        assertEquals(1, solution.placements.count { it.fullyInFov })
    }

    @Test
    fun carouselRing_capsPanelWidthToChord() {
        val solution = engine.solve(
            layout = WorkspaceLayout.CAROUSEL_RING,
            count = 24,
            radiusMeters = 1.8f,
            widthMeters = 1.2f,
        )
        assertEquals(24, solution.placements.size)
        val chord = 2f * 1.8f * kotlin.math.sin(Math.toRadians(360.0 / 24.0 / 2.0)).toFloat()
        val maxAllowed = chord * 0.82f
        assertTrue(solution.placements.all { it.pose.widthMeters <= maxAllowed + 0.001f })
        assertTrue(solution.placements.first { it.index == 0 }.fullyInFov)
    }

    @Test
    fun gamingCockpit_mainScreenLargestAndAuxTuckedAround() {
        val solution = engine.solve(
            layout = WorkspaceLayout.GAMING_COCKPIT,
            count = 5,
            radiusMeters = 1.8f,
            focusedIndex = 0,
        )
        assertEquals(5, solution.placements.size)
        assertEquals(30f, solution.curvatureDeg, 0.001f)
        val main = solution.placements.first { it.index == 0 }
        assertEquals(0f, main.yawOffsetDeg, 0.01f)
        assertEquals(1f, main.elevationDeg, 0.01f)
        assertTrue(main.pose.widthMeters >= 1.45f)
        assertEquals(16f / 9f, main.pose.aspectRatio, 0.001f)
        assertTrue(main.fullyInFov)
        assertTrue(main.inComfortCone)
        // Main is wider than every auxiliary panel.
        assertTrue(solution.placements.filter { it.index != 0 }.all { it.pose.widthMeters < main.pose.widthMeters })
        // First two aux panels form the lower dash (below the main screen).
        val dashLeft = solution.placements.first { it.index == 1 }
        val dashRight = solution.placements.first { it.index == 2 }
        assertTrue(dashLeft.yawOffsetDeg < -10f)
        assertTrue(dashRight.yawOffsetDeg > 10f)
        assertTrue(dashLeft.elevationDeg < -8f)
        assertTrue(dashRight.elevationDeg < -8f)
        assertTrue(dashLeft.inFov && dashRight.inFov)
    }

    @Test
    fun stackedFocus_primaryCenteredAndAuxLayeredBehind() {
        val solution = engine.solve(
            layout = WorkspaceLayout.STACKED_FOCUS,
            count = 5,
            radiusMeters = 1.7f,
            focusedIndex = 0,
        )
        assertEquals(5, solution.placements.size)
        assertEquals(12f, solution.curvatureDeg, 0.001f)
        val main = solution.placements.first { it.index == 0 }
        assertEquals(0f, main.yawOffsetDeg, 0.01f)
        assertEquals(0f, main.elevationDeg, 0.01f)
        assertTrue(main.pose.widthMeters >= 0.95f)
        assertTrue(main.fullyInFov)
        assertTrue(main.inComfortCone)
        // Aux windows are pushed further back into layered depth and out to the sides.
        val aux = solution.placements.filter { it.index != 0 }
        assertEquals(4, aux.size)
        assertTrue(aux.all { it.pose.distanceMeters > main.pose.distanceMeters + 0.3f })
        assertTrue(aux.all { abs(it.yawOffsetDeg) >= 21f })
        assertTrue(aux.all { it.pose.widthMeters < main.pose.widthMeters })
    }

    @Test
    fun allLayouts_keepFocusedWindowInsideComfortConeAndFov() {
        for (layout in WorkspaceLayout.entries) {
            val solution = engine.solve(layout = layout, count = 6, focusedIndex = 0)
            assertEquals(layout, solution.layout)
            val focused = solution.placements.first { it.index == 0 }
            assertTrue("$layout focused not in FOV", focused.fullyInFov)
            assertTrue("$layout focused not in comfort cone", focused.inComfortCone)
            // Every layout rotates the focused window to the centre line.
            assertEquals("$layout focused x-axis yaw", 0f, focused.yawOffsetDeg, 0.01f)
            assertTrue("$layout radius should stay in protocol bounds", solution.radiusMeters in 1.0f..4.5f)
            assertTrue("$layout curvature should stay in protocol bounds", solution.curvatureDeg in 0f..60f)
            assertEquals(layout.defaultCurvatureDeg, solution.curvatureDeg, 0.001f)
        }
    }

    @Test
    fun radiusAndCurvature_areClampedToProtocolLimits() {
        val clampedLow = engine.solve(
            layout = WorkspaceLayout.CAROUSEL_RING,
            count = 4,
            radiusMeters = 0.1f,
            curvatureDeg = 999f,
        )
        assertEquals(1.0f, clampedLow.radiusMeters, 0.001f)
        assertEquals(60f, clampedLow.curvatureDeg, 0.001f)
        assertEquals(60f, clampedLow.placements.first().pose.curveDeg, 0.001f)

        val clampedHigh = engine.solve(
            layout = WorkspaceLayout.STACKED_FOCUS,
            count = 2,
            radiusMeters = 99f,
            curvatureDeg = -10f,
        )
        assertEquals(4.5f, clampedHigh.radiusMeters, 0.001f)
        assertEquals(0f, clampedHigh.curvatureDeg, 0.001f)
    }

    @Test
    fun perWindowCurveOverride_isHonored() {
        val windows = listOf(
            LayoutWindowSpec(widthMeters = 0.68f, curveDeg = 35f),
            LayoutWindowSpec(widthMeters = 0.68f, curveDeg = 5f),
            LayoutWindowSpec(widthMeters = 0.68f),
        )
        val solution = engine.solve(WorkspaceLayout.PANORAMIC_ARC, windows, curvatureDeg = 22f)
        assertEquals(35f, solution.placements.first { it.index == 0 }.pose.curveDeg, 0.001f)
        assertEquals(5f, solution.placements.first { it.index == 1 }.pose.curveDeg, 0.001f)
        assertEquals(22f, solution.placements.first { it.index == 2 }.pose.curveDeg, 0.001f)
    }

    @Test
    fun pinnedWindows_keepTheirWorldPoseWhenPreserved() {
        val pinnedPose = SpatialPose(x = 1.5f, y = 0.4f, z = 2.0f, yawDeg = 36.87f, pitchDeg = -10.3f, scale = 1.2f, widthMeters = 0.9f, aspectRatio = 1.5f, curveDeg = 10f)
        val windows = listOf(
            LayoutWindowSpec(widthMeters = 0.68f),
            LayoutWindowSpec(widthMeters = 0.68f, pinned = true, kind = WindowKind.WEB_PANEL),
            LayoutWindowSpec(widthMeters = 0.68f),
        )
        val current = listOf(SpatialPose(), pinnedPose, SpatialPose())
        val preserved = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            windows = windows,
            radiusMeters = 2.1f,
            focusedIndex = 0,
            preservePinned = true,
            currentPoses = current,
        )
        assertEquals(pinnedPose, preserved.placements.first { it.index == 1 }.pose)
        assertNotEquals(pinnedPose, preserved.placements.first { it.index == 0 }.pose)

        val free = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            windows = windows,
            radiusMeters = 2.1f,
            focusedIndex = 0,
            preservePinned = false,
            currentPoses = current,
        )
        assertNotEquals(pinnedPose, free.placements.first { it.index == 1 }.pose)
        assertTrue(free.placements.first { it.index == 1 }.fullyInFov)
    }

    @Test
    fun sphericalPose_roundTripsAngles() {
        val pose = SpatialPose.fromSpherical(
            yawDeg = 25f,
            elevationDeg = 10f,
            radiusMeters = 2.0f,
            widthMeters = 0.7f,
            aspectRatio = 1.6f,
            curveDeg = 30f,
        )
        assertEquals(25f, pose.azimuthDeg, 0.01f)
        assertEquals(10f, pose.elevationDeg, 0.01f)
        assertEquals(-10f, pose.pitchDeg, 0.01f)
        assertEquals(2.0f, pose.distanceMeters, 0.001f)
        assertEquals(0.4375f, pose.heightMeters, 0.001f)
        assertEquals(0.7f * 1.2f, pose.copy(scale = 1.2f).effectiveWidthMeters, 0.001f)
        // +X = right, +Y = up, +Z = forward
        assertTrue(pose.x > 0f && pose.y > 0f && pose.z > 0f)
        assertEquals(2.0f, sqrt(pose.x * pose.x + pose.y * pose.y + pose.z * pose.z), 0.001f)
    }
}
