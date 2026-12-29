package com.bloodaura.workspace

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialLayoutEngineNonFiniteTest {

    private val engine = SpatialLayoutEngine()

    @Test
    fun stackedFocusKeepsBothSidesInFrontOfTheViewerInLargeRooms() {
        val solution = engine.solve(WorkspaceLayout.STACKED_FOCUS, count = 129)
        for ((left, right) in solution.placements.drop(1).chunked(2)) {
            assertTrue(left.pose.isInFront && right.pose.isInFront)
            assertTrue(left.yawOffsetDeg in -80.01f..0f)
            assertEquals(-left.yawOffsetDeg, right.yawOffsetDeg, 0.01f)
        }
    }

    @Test
    fun nonFiniteInputsAndUnboundedAngles_stayFiniteAcrossAllLayouts() {
        for (layout in WorkspaceLayout.entries) {
            val solution = engine.solve(
                layout = layout,
                count = 6,
                radiusMeters = Float.NaN,
                widthMeters = Float.NaN,
                aspectRatio = Float.NaN,
                curvatureDeg = Float.NaN,
                focusedIndex = 0,
            )
            assertEquals(layout.toString(), 6, solution.placements.size)
            assertTrue("$layout radius finite", solution.radiusMeters.isFinite())
            assertTrue(
                "$layout radius bounds",
                solution.radiusMeters in AuraHardwareProfile.MIN_RADIUS_METERS..AuraHardwareProfile.MAX_RADIUS_METERS,
            )
            assertTrue("$layout curve finite", solution.curvatureDeg.isFinite())
            assertTrue(
                "$layout curve bounds",
                solution.curvatureDeg in AuraHardwareProfile.MIN_CURVE_DEG..AuraHardwareProfile.MAX_CURVE_DEG,
            )
            for (placement in solution.placements) {
                assertFinitePlacement("$layout default/${placement.index}", placement)
            }

            val mixed = listOf(
                LayoutWindowSpec(widthMeters = Float.NaN, aspectRatio = Float.NaN, curveDeg = Float.NaN),
                LayoutWindowSpec(
                    widthMeters = Float.POSITIVE_INFINITY,
                    aspectRatio = Float.NEGATIVE_INFINITY,
                    curveDeg = Float.POSITIVE_INFINITY,
                ),
                LayoutWindowSpec(
                    widthMeters = Float.NEGATIVE_INFINITY,
                    aspectRatio = Float.POSITIVE_INFINITY,
                    curveDeg = Float.NEGATIVE_INFINITY,
                ),
                LayoutWindowSpec(
                    widthMeters = Float.MAX_VALUE,
                    aspectRatio = Float.MAX_VALUE,
                    curveDeg = Float.MAX_VALUE,
                ),
            )
            val finiteSolution = engine.solve(
                layout = layout,
                windows = mixed,
                radiusMeters = Float.NEGATIVE_INFINITY,
                curvatureDeg = Float.POSITIVE_INFINITY,
                focusedIndex = 2,
            )
            assertEquals(layout.toString(), mixed.size, finiteSolution.placements.size)
            assertTrue("$layout mixed radius", finiteSolution.radiusMeters.isFinite())
            assertTrue("$layout mixed curve", finiteSolution.curvatureDeg.isFinite())
            for (placement in finiteSolution.placements) {
                assertFinitePlacement("$layout mixed/${placement.index}", placement)
            }
        }

        val pinnedSpec = LayoutWindowSpec(widthMeters = 0.68f, pinned = true)
        val pinnedSolution = engine.solve(
            layout = WorkspaceLayout.PANORAMIC_ARC,
            windows = List(3) { pinnedSpec },
            radiusMeters = 2.1f,
            preservePinned = true,
            currentPoses = listOf(
                SpatialPose(x = Float.NaN, z = 2f),
                SpatialPose(y = Float.POSITIVE_INFINITY, z = 2f),
                SpatialPose(x = 1.5f, y = 0.4f, z = 2f, widthMeters = Float.NaN),
            ),
        )
        for (placement in pinnedSolution.placements) {
            assertFinitePlacement("pinned/${placement.index}", placement)
        }

        assertEquals(0f, SpatialLayoutEngine.wrapAngle(Float.NaN), 0f)
        assertEquals(0f, SpatialLayoutEngine.wrapAngle(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, SpatialLayoutEngine.wrapAngle(Float.NEGATIVE_INFINITY), 0f)
        for (angle in listOf(1e9f, -1e9f, 540f, -540f, 200f, -200f)) {
            val wrapped = SpatialLayoutEngine.wrapAngle(angle)
            assertTrue("wrapAngle($angle) = $wrapped", wrapped.isFinite())
            assertTrue("wrapAngle($angle) = $wrapped", wrapped > -180f && wrapped <= 180f)
        }
        assertEquals(0f, SpatialLayoutEngine.angularWidthDeg(Float.NaN, 2f), 0f)
        assertTrue(SpatialLayoutEngine.angularWidthDeg(0.68f, Float.POSITIVE_INFINITY).isFinite())
        assertEquals(-1, SpatialLayoutEngine.wrapSlot(Int.MAX_VALUE, 4))
        assertEquals(2, SpatialLayoutEngine.wrapSlot(Int.MIN_VALUE, 5))
        assertEquals(-2, SpatialLayoutEngine.wrapSlot(13, 5))
        assertEquals(2, SpatialLayoutEngine.wrapSlot(-13, 5))
    }

    private fun assertFinitePlacement(context: String, placement: WindowPlacement) {
        val pose = placement.pose
        val fields = listOf(
            "x" to pose.x,
            "y" to pose.y,
            "z" to pose.z,
            "yawDeg" to pose.yawDeg,
            "pitchDeg" to pose.pitchDeg,
            "scale" to pose.scale,
            "widthMeters" to pose.widthMeters,
            "aspectRatio" to pose.aspectRatio,
            "curveDeg" to pose.curveDeg,
        )
        for ((name, value) in fields) {
            assertTrue("$context pose.$name = $value", value.isFinite())
        }
        assertTrue("$context distance = ${pose.distanceMeters}", pose.distanceMeters.isFinite())
        assertTrue("$context yaw = ${placement.yawOffsetDeg}", placement.yawOffsetDeg.isFinite())
        assertTrue("$context elev = ${placement.elevationDeg}", placement.elevationDeg.isFinite())
        assertTrue("$context angularWidth = ${placement.angularWidthDeg}", placement.angularWidthDeg.isFinite())
        assertTrue("$context angularHeight = ${placement.angularHeightDeg}", placement.angularHeightDeg.isFinite())
        assertTrue("$context angularWidth > 0", placement.angularWidthDeg > 0f)
        assertTrue("$context angularHeight > 0", placement.angularHeightDeg > 0f)
    }
}
