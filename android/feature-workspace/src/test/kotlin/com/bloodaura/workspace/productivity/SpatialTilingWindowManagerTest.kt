package com.bloodaura.workspace.productivity

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Wave 8 Agent W8-15 coverage: 4 deterministic 3D tiling algorithms,
 * non-overlapping cylindrical projection, directional focus/swap, master ratio
 * clamping, monocle IMAX maximize, floating windows and StateFlow state.
 */
class SpatialTilingWindowManagerTest {

    private fun manager(
        algorithm: TilingAlgorithm,
        count: Int = 0,
        ratio: Float = 0.55f,
        projection: TilingProjectionConfig = TilingProjectionConfig(),
    ): SpatialTilingWindowManager {
        val wm = SpatialTilingWindowManager(
            initialAlgorithm = algorithm,
            initialMasterRatio = ratio,
            projection = projection,
        )
        for (index in 1..count) {
            assertTrue(wm.insertWindow("w$index", "Window $index"))
        }
        return wm
    }

    private fun assertZeroOverlap(algorithm: TilingAlgorithm, count: Int) {
        val wm = manager(algorithm, count)
        val state = wm.state.value
        assertEquals(count, state.windows.size)
        assertEquals(count, state.layoutPoses.size)
        assertEquals(count, state.panelPoses.size)
        assertEquals(count, state.tiledPoses.size)
        assertNotNull(state.focusedWindowId)
        val focusedPanels = state.layoutPoses.filter { it.isFocused }
        assertEquals(1, focusedPanels.size)
        assertEquals(state.focusedWindowId, focusedPanels.first().windowId)

        for (pose in state.tiledPoses) {
            assertTrue("${algorithm.name} rect width > 0", pose.rect.w > 0f)
            assertTrue("${algorithm.name} rect height > 0", pose.rect.h > 0f)
            assertTrue(pose.rect.u >= -1e-5f)
            assertTrue(pose.rect.v >= -1e-5f)
            assertTrue(pose.rect.right <= 1f + 1e-5f)
            assertTrue(pose.rect.bottom <= 1f + 1e-5f)
            assertTrue("${algorithm.name} pose must face viewer", pose.inwardFacing)
            assertTrue(pose.isInFront)
            assertTrue("${algorithm.name} pose must fit FOV", pose.fitsFov)
            assertTrue(pose.angularWidthDeg > 0f)
            assertTrue(pose.angularHeightDeg > 0f)
            assertEquals(pose.azimuthDeg, pose.yawDeg, 1e-3f)
            assertEquals(-pose.elevationDeg, pose.pitchDeg, 1e-3f)
        }
        for (i in state.tiledPoses.indices) {
            for (j in i + 1 until state.tiledPoses.size) {
                val a = state.tiledPoses[i]
                val b = state.tiledPoses[j]
                assertFalse(
                    "${algorithm.name} n=$count rect overlap ${a.windowId}/${b.windowId}",
                    a.rect.overlaps(b.rect, 1e-5f),
                )
                assertFalse(
                    "${algorithm.name} n=$count angular overlap ${a.windowId}/${b.windowId}",
                    a.angularlyOverlaps(b, 1e-4f),
                )
            }
        }
    }

    // ── Zero overlap: MASTER_STACK, 1..12 windows ───────────────────────────

    @Test fun masterStack_zeroOverlap_1() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 1)
    @Test fun masterStack_zeroOverlap_2() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 2)
    @Test fun masterStack_zeroOverlap_3() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 3)
    @Test fun masterStack_zeroOverlap_4() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 4)
    @Test fun masterStack_zeroOverlap_5() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 5)
    @Test fun masterStack_zeroOverlap_6() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 6)
    @Test fun masterStack_zeroOverlap_7() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 7)
    @Test fun masterStack_zeroOverlap_8() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 8)
    @Test fun masterStack_zeroOverlap_9() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 9)
    @Test fun masterStack_zeroOverlap_10() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 10)
    @Test fun masterStack_zeroOverlap_11() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 11)
    @Test fun masterStack_zeroOverlap_12() = assertZeroOverlap(TilingAlgorithm.MASTER_STACK, 12)

    // ── Zero overlap: BSP_BINARY_SPLIT, 1..12 windows ───────────────────────

    @Test fun bsp_zeroOverlap_1() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 1)
    @Test fun bsp_zeroOverlap_2() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 2)
    @Test fun bsp_zeroOverlap_3() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 3)
    @Test fun bsp_zeroOverlap_4() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 4)
    @Test fun bsp_zeroOverlap_5() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 5)
    @Test fun bsp_zeroOverlap_6() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 6)
    @Test fun bsp_zeroOverlap_7() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 7)
    @Test fun bsp_zeroOverlap_8() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 8)
    @Test fun bsp_zeroOverlap_9() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 9)
    @Test fun bsp_zeroOverlap_10() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 10)
    @Test fun bsp_zeroOverlap_11() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 11)
    @Test fun bsp_zeroOverlap_12() = assertZeroOverlap(TilingAlgorithm.BSP_BINARY_SPLIT, 12)

    // ── Zero overlap: PANORAMIC_COLUMNS, 1..12 windows ──────────────────────

    @Test fun columns_zeroOverlap_1() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 1)
    @Test fun columns_zeroOverlap_2() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 2)
    @Test fun columns_zeroOverlap_3() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 3)
    @Test fun columns_zeroOverlap_4() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 4)
    @Test fun columns_zeroOverlap_5() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 5)
    @Test fun columns_zeroOverlap_6() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 6)
    @Test fun columns_zeroOverlap_7() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 7)
    @Test fun columns_zeroOverlap_8() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 8)
    @Test fun columns_zeroOverlap_9() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 9)
    @Test fun columns_zeroOverlap_10() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 10)
    @Test fun columns_zeroOverlap_11() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 11)
    @Test fun columns_zeroOverlap_12() = assertZeroOverlap(TilingAlgorithm.PANORAMIC_COLUMNS, 12)

    // ── Zero overlap: GRID_AUTO, 1..12 windows ──────────────────────────────

    @Test fun grid_zeroOverlap_1() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 1)
    @Test fun grid_zeroOverlap_2() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 2)
    @Test fun grid_zeroOverlap_3() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 3)
    @Test fun grid_zeroOverlap_4() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 4)
    @Test fun grid_zeroOverlap_5() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 5)
    @Test fun grid_zeroOverlap_6() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 6)
    @Test fun grid_zeroOverlap_7() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 7)
    @Test fun grid_zeroOverlap_8() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 8)
    @Test fun grid_zeroOverlap_9() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 9)
    @Test fun grid_zeroOverlap_10() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 10)
    @Test fun grid_zeroOverlap_11() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 11)
    @Test fun grid_zeroOverlap_12() = assertZeroOverlap(TilingAlgorithm.GRID_AUTO, 12)

    // ── Algorithm layout geometry ───────────────────────────────────────────

    @Test
    fun masterStack_singleWindowFillsLayout() {
        val rect = manager(TilingAlgorithm.MASTER_STACK, 1).state.value.tiledPoses.single().rect
        assertEquals(0f, rect.u, 1e-5f)
        assertEquals(0f, rect.v, 1e-5f)
        assertEquals(1f, rect.w, 1e-5f)
        assertEquals(1f, rect.h, 1e-5f)
    }

    @Test
    fun masterStack_masterAndStackGeometryRespectsRatio() {
        val poses = manager(TilingAlgorithm.MASTER_STACK, 3, ratio = 0.6f).state.value.tiledPoses
        val master = poses[0].rect
        assertEquals(0f, master.u, 1e-5f)
        assertEquals(0.6f, master.w, 1e-5f)
        assertEquals(1f, master.h, 1e-5f)

        val top = poses[1].rect
        assertEquals(0.6f, top.u, 1e-5f)
        assertEquals(0f, top.v, 1e-5f)
        assertEquals(0.4f, top.w, 1e-5f)
        assertEquals(0.5f, top.h, 1e-5f)

        val bottom = poses[2].rect
        assertEquals(0.6f, bottom.u, 1e-5f)
        assertEquals(0.5f, bottom.v, 1e-5f)
        assertEquals(0.4f, bottom.w, 1e-5f)
        assertEquals(0.5f, bottom.h, 1e-5f)
    }

    @Test
    fun masterStack_initialRatioIsClamped() {
        val high = SpatialTilingWindowManager(
            initialAlgorithm = TilingAlgorithm.MASTER_STACK,
            initialMasterRatio = 0.99f,
        )
        val low = SpatialTilingWindowManager(
            initialAlgorithm = TilingAlgorithm.MASTER_STACK,
            initialMasterRatio = 0.01f,
        )
        assertEquals(0.75f, high.state.value.masterRatio, 1e-5f)
        assertEquals(0.35f, low.state.value.masterRatio, 1e-5f)
    }

    @Test
    fun bsp_alternatesVerticalAndHorizontalSplits() {
        val poses = manager(TilingAlgorithm.BSP_BINARY_SPLIT, 4).state.value.tiledPoses
        assertRect(poses[0].rect, 0f, 0f, 0.5f, 0.5f)
        assertRect(poses[1].rect, 0f, 0.5f, 0.5f, 0.5f)
        assertRect(poses[2].rect, 0.5f, 0f, 0.5f, 0.5f)
        assertRect(poses[3].rect, 0.5f, 0.5f, 0.5f, 0.5f)
    }

    @Test
    fun bsp_perNodeSplitRatiosShapeTree() {
        val wm = SpatialTilingWindowManager(
            initialAlgorithm = TilingAlgorithm.BSP_BINARY_SPLIT,
            bspNodeRatios = mapOf("root" to 0.7f, "root.0" to 0.3f),
        )
        repeat(4) { index -> assertTrue(wm.insertWindow("w${index + 1}")) }
        val poses = wm.state.value.tiledPoses
        assertRect(poses[0].rect, 0f, 0f, 0.7f, 0.3f)
        assertRect(poses[1].rect, 0f, 0.3f, 0.7f, 0.7f)
        assertRect(poses[2].rect, 0.7f, 0f, 0.3f, 0.5f)
        assertRect(poses[3].rect, 0.7f, 0.5f, 0.3f, 0.5f)
    }

    @Test
    fun bsp_setNodeRatioUpdatesRootSplit() {
        val wm = manager(TilingAlgorithm.BSP_BINARY_SPLIT, 2)
        assertEquals(0.6f, wm.setBspNodeRatio("", 0.6f), 1e-5f)
        val state = wm.state.value
        assertEquals(0.6f, state.bspNodeRatios["root"] ?: -1f, 1e-5f)
        assertEquals(0.6f, state.tiledPoses[0].rect.w, 1e-5f)
        assertEquals(0.4f, state.tiledPoses[1].rect.w, 1e-5f)
    }

    @Test
    fun bsp_nodeRatioIsClamped() {
        val wm = manager(TilingAlgorithm.BSP_BINARY_SPLIT, 4)
        assertEquals(0.75f, wm.setBspNodeRatio("root", 9f), 1e-5f)
        assertEquals(0.25f, wm.setBspNodeRatio("root.0", -4f), 1e-5f)
        assertEquals(0.5f, wm.setBspNodeRatio("root.1", Float.NaN), 1e-5f)
        val state = wm.state.value
        assertEquals(0.75f, state.tiledPoses[0].rect.w, 1e-5f)
        assertEquals(0.25f, state.tiledPoses[0].rect.h, 1e-5f)
        assertEquals(0.75f, state.tiledPoses[2].rect.u, 1e-5f)
        assertEquals(0.5f, state.tiledPoses[2].rect.h, 1e-5f)
    }

    @Test
    fun panoramicColumns_equalWidthsAndFullHeight() {
        val poses = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 5).state.value.tiledPoses
        assertEquals(5, poses.size)
        for (index in poses.indices) {
            val rect = poses[index].rect
            assertEquals(index / 5f, rect.u, 1e-5f)
            assertEquals(0.2f, rect.w, 1e-5f)
            assertEquals(0f, rect.v, 1e-5f)
            assertEquals(1f, rect.h, 1e-5f)
        }
    }

    @Test
    fun panoramicColumns_curveSymmetricallyAlongArc() {
        val poses = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 3).state.value.tiledPoses
        val left = poses[0]
        val center = poses[1]
        val right = poses[2]
        assertEquals(0f, center.azimuthDeg, 1e-3f)
        assertTrue(left.azimuthDeg < 0f)
        assertTrue(right.azimuthDeg > 0f)
        assertEquals(-right.azimuthDeg, left.azimuthDeg, 1e-3f)
        assertEquals(right.angularWidthDeg, left.angularWidthDeg, 1e-3f)
        assertTrue(left.x < 0f)
        assertTrue(right.x > 0f)
        assertEquals(right.z, left.z, 1e-3f)
        assertTrue(left.inwardFacing && center.inwardFacing && right.inwardFacing)
    }

    @Test
    fun gridAuto_picksBalancedColsRowsMatrix() {
        assertEquals(2 to 1, gridShape(2))
        assertEquals(3 to 1, gridShape(3))
        assertEquals(2 to 2, gridShape(4))
        assertEquals(3 to 2, gridShape(5))
        assertEquals(3 to 2, gridShape(6))
        assertEquals(4 to 2, gridShape(7))
        assertEquals(4 to 2, gridShape(8))
        assertEquals(3 to 3, gridShape(9))
        assertEquals(4 to 3, gridShape(10))
        assertEquals(4 to 3, gridShape(11))
        assertEquals(4 to 3, gridShape(12))
    }

    private fun gridShape(count: Int): Pair<Int, Int> {
        val poses = manager(TilingAlgorithm.GRID_AUTO, count).state.value.tiledPoses
        val cols = poses.map { it.rect.u }.distinct().size
        val rows = poses.map { it.rect.v }.distinct().size
        return cols to rows
    }

    @Test
    fun gridAuto_exactGridCoversWholeLayout() {
        val poses = manager(TilingAlgorithm.GRID_AUTO, 4).state.value.tiledPoses
        assertRect(poses[0].rect, 0f, 0f, 0.5f, 0.5f)
        assertRect(poses[1].rect, 0.5f, 0f, 0.5f, 0.5f)
        assertRect(poses[2].rect, 0f, 0.5f, 0.5f, 0.5f)
        assertRect(poses[3].rect, 0.5f, 0.5f, 0.5f, 0.5f)
        val totalArea = poses.sumOf { it.rect.area.toDouble() }.toFloat()
        assertEquals(1f, totalArea, 1e-5f)
    }

    @Test
    fun gridAuto_partialLastRowStaysInsideLayout() {
        val poses = manager(TilingAlgorithm.GRID_AUTO, 5).state.value.tiledPoses
        val fifth = poses[4].rect
        assertEquals(1f / 3f, fifth.u, 1e-5f)
        assertEquals(0.5f, fifth.v, 1e-5f)
        assertTrue(fifth.right <= 1f + 1e-5f)
        assertTrue(fifth.bottom <= 1f + 1e-5f)
    }

    @Test
    fun gridAuto_maximizesReadableAngularSize() {
        for (count in 4..12) {
            val poses = manager(TilingAlgorithm.GRID_AUTO, count).state.value.tiledPoses
            for (pose in poses) {
                val minAngular = min(pose.angularWidthDeg, pose.angularHeightDeg)
                assertTrue(
                    "n=$count window=${pose.windowId} minAngular=$minAngular",
                    minAngular > 11.5f,
                )
            }
        }
    }

    @Test
    fun gridAuto_centersWithinAuraFov() {
        val poses = manager(TilingAlgorithm.GRID_AUTO, 6).state.value.tiledPoses
        val minAz = poses.minOf { it.angularLeftDeg }
        val maxAz = poses.maxOf { it.angularRightDeg }
        assertEquals(-maxAz, minAz, 1e-2f)
        for (pose in poses) {
            assertTrue(pose.fitsFov)
            assertTrue(abs(pose.azimuthDeg) <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f)
            assertTrue(abs(pose.elevationDeg) <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f)
        }
    }

    // ── Cylindrical projection ──────────────────────────────────────────────

    @Test
    fun projection_gapCreatesExactAngularGapBetweenColumns() {
        val config = TilingProjectionConfig(gapDeg = 2f)
        val poses = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 2, projection = config)
            .state.value.tiledPoses
        val left = poses[0]
        val right = poses[1]
        val gap = right.angularLeftDeg - left.angularRightDeg
        assertEquals(2f, gap, 1e-2f)
    }

    @Test
    fun projection_zeroGapTouchesButDoesNotOverlap() {
        val config = TilingProjectionConfig(gapDeg = 0f)
        val poses = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 2, projection = config)
            .state.value.tiledPoses
        val left = poses[0]
        val right = poses[1]
        assertEquals(right.angularLeftDeg, left.angularRightDeg, 1e-3f)
        assertFalse(left.angularlyOverlaps(right))
        assertFalse(left.rect.overlaps(right.rect))
    }

    @Test
    fun projection_verticalGapBetweenStackRows() {
        val config = TilingProjectionConfig(gapDeg = 1.2f)
        val poses = manager(TilingAlgorithm.MASTER_STACK, 3, ratio = 0.5f, projection = config)
            .state.value.tiledPoses
        val top = poses[1]
        val bottom = poses[2]
        val verticalGap = top.angularBottomDeg - bottom.angularTopDeg
        assertEquals(1.2f, verticalGap, 1e-2f)
    }

    @Test
    fun projection_largeGapStillProducesZeroOverlap() {
        val config = TilingProjectionConfig(gapDeg = TilingProjectionConfig.MAX_GAP_DEG)
        for (algorithm in TilingAlgorithm.entries) {
            val wm = manager(algorithm, 12, projection = config)
            val tiled = wm.state.value.tiledPoses
            for (i in tiled.indices) {
                assertTrue(tiled[i].angularWidthDeg > 0f)
                assertTrue(tiled[i].angularHeightDeg > 0f)
                for (j in i + 1 until tiled.size) {
                    assertFalse(tiled[i].angularlyOverlaps(tiled[j]))
                    assertFalse(tiled[i].rect.overlaps(tiled[j].rect))
                }
            }
        }
    }

    @Test
    fun projection_configSanitizesOutOfRangeValues() {
        val config = TilingProjectionConfig(
            radiusMeters = 99f,
            horizontalArcDeg = 200f,
            verticalSpanMeters = 50f,
            gapDeg = 99f,
        ).sanitized()
        assertEquals(TilingProjectionConfig.MAX_RADIUS_METERS, config.radiusMeters, 1e-5f)
        assertEquals(AuraHardwareProfile.FOV_HORIZONTAL_DEG, config.horizontalArcDeg, 1e-5f)
        assertEquals(TilingProjectionConfig.MAX_GAP_DEG, config.gapDeg, 1e-5f)
        assertTrue(config.verticalArcDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG + 1e-3f)
    }

    @Test
    fun projection_configSanitizesNegativeAndNaNSafely() {
        val negative = TilingProjectionConfig(
            radiusMeters = -3f,
            horizontalArcDeg = -10f,
            verticalSpanMeters = -1f,
            gapDeg = -5f,
        ).sanitized()
        assertEquals(TilingProjectionConfig.MIN_RADIUS_METERS, negative.radiusMeters, 1e-5f)
        assertEquals(TilingProjectionConfig.MIN_HORIZONTAL_ARC_DEG, negative.horizontalArcDeg, 1e-5f)
        assertEquals(0f, negative.gapDeg, 1e-5f)
        assertTrue(negative.verticalArcDeg > 0f)

        val nan = TilingProjectionConfig(Float.NaN, Float.NaN, Float.NaN, Float.NaN).sanitized()
        assertEquals(TilingProjectionConfig.DEFAULT_RADIUS_METERS, nan.radiusMeters, 1e-5f)
        assertEquals(TilingProjectionConfig.DEFAULT_HORIZONTAL_ARC_DEG, nan.horizontalArcDeg, 1e-5f)
        assertEquals(TilingProjectionConfig.DEFAULT_GAP_DEG, nan.gapDeg, 1e-5f)
        assertTrue(nan.verticalArcDeg > 0f)
    }

    @Test
    fun projection_verticalSpanRespectsVerticalFovAtEveryRadius() {
        for (radius in listOf(1f, 1.5f, 2.1f, 3f, 4.5f)) {
            val config = TilingProjectionConfig(
                radiusMeters = radius,
                verticalSpanMeters = 10f,
            ).sanitized()
            assertTrue(config.verticalArcDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG + 1e-3f)
            val poses = manager(
                TilingAlgorithm.PANORAMIC_COLUMNS,
                2,
                projection = config,
            ).state.value.tiledPoses
            for (pose in poses) {
                assertTrue(pose.fitsFov)
            }
        }
    }

    @Test
    fun projection_posesLieOnConfiguredCylinder() {
        val config = TilingProjectionConfig(
            radiusMeters = 2.6f,
            horizontalArcDeg = 52f,
            verticalSpanMeters = 1.4f,
            gapDeg = 1.5f,
        )
        val state = manager(TilingAlgorithm.GRID_AUTO, 6, projection = config).state.value
        for (pose in state.tiledPoses) {
            assertEquals(config.radiusMeters, pose.radiusMeters, 1e-5f)
            val horizontalRadius = hypot(pose.x, pose.z)
            assertEquals(config.radiusMeters, horizontalRadius, 1e-3f)
            val recoveredAz = Math.toDegrees(atan2(pose.x.toDouble(), pose.z.toDouble())).toFloat()
            val recoveredEl = Math.toDegrees(atan2(pose.y.toDouble(), horizontalRadius.toDouble())).toFloat()
            assertEquals(pose.azimuthDeg, recoveredAz, 1e-2f)
            assertEquals(pose.elevationDeg, recoveredEl, 1e-2f)
            assertTrue(pose.inwardFacing)
        }
    }

    @Test
    fun projection_panelWidthAndHeightMatchAngularSize() {
        val config = TilingProjectionConfig(radiusMeters = 2.3f, gapDeg = 1f)
        val state = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 3, projection = config).state.value
        for (pose in state.tiledPoses) {
            val expectedWidth = 2f * config.radiusMeters *
                kotlin.math.tan(Math.toRadians((pose.angularWidthDeg / 2f).toDouble())).toFloat()
            val expectedHeight = 2f * config.radiusMeters *
                kotlin.math.tan(Math.toRadians((pose.angularHeightDeg / 2f).toDouble())).toFloat()
            assertEquals(expectedWidth, pose.widthMeters, 1e-3f)
            assertEquals(expectedHeight, pose.heightMeters, 1e-3f)
            assertTrue(pose.curveDeg >= 0f)
            assertTrue(pose.curveDeg <= AuraHardwareProfile.MAX_CURVE_DEG)
        }
    }

    @Test
    fun projection_outOfBoundsRectIsClamped() {
        val pose = TilingLayoutEngine.poseFor(
            windowId = "edge",
            rect = TileRect(0.8f, 0.8f, 0.5f, 0.5f),
        )
        assertEquals(0.8f, pose.rect.u, 1e-5f)
        assertEquals(0.8f, pose.rect.v, 1e-5f)
        assertEquals(0.2f, pose.rect.w, 1e-5f)
        assertEquals(0.2f, pose.rect.h, 1e-5f)
        assertTrue(pose.fitsFov)
        assertTrue(pose.inwardFacing)
    }

    @Test
    fun projection_nanRectProducesFinitePose() {
        val pose = TilingLayoutEngine.poseFor(
            windowId = "nan",
            rect = TileRect(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
        )
        assertEquals(0f, pose.rect.u, 1e-5f)
        assertEquals(0f, pose.rect.v, 1e-5f)
        assertEquals(0f, pose.rect.w, 1e-5f)
        assertEquals(0f, pose.rect.h, 1e-5f)
        assertFalse(pose.x.isNaN())
        assertFalse(pose.y.isNaN())
        assertFalse(pose.z.isNaN())
        assertFalse(pose.angularWidthDeg.isNaN())
        assertFalse(pose.angularHeightDeg.isNaN())
    }

    // ── Insert / remove / promote / focus ───────────────────────────────────

    @Test
    fun insert_rejectsBlankAndDuplicateIds() {
        val wm = manager(TilingAlgorithm.MASTER_STACK)
        assertTrue(wm.insertWindow("w1", "One"))
        assertFalse(wm.insertWindow("w1", "Duplicate"))
        assertFalse(wm.insertWindow("   "))
        assertEquals(1, wm.state.value.windows.size)
        assertEquals("w1", wm.state.value.focusedWindowId)
    }

    @Test
    fun insert_focusOptionControlsFocusTransfer() {
        val wm = manager(TilingAlgorithm.PANORAMIC_COLUMNS)
        assertTrue(wm.insertWindow("a"))
        assertTrue(wm.insertWindow("b", focus = false))
        assertEquals("a", wm.state.value.focusedWindowId)
        assertTrue(wm.insertWindow("c", focus = true))
        assertEquals("c", wm.state.value.focusedWindowId)
    }

    @Test
    fun insert_initialWindowsAreSanitizedForDuplicatesAndBlankIds() {
        val wm = SpatialTilingWindowManager(
            initialWindows = listOf(
                TilingWindow("a", "Alpha"),
                TilingWindow("a", "Duplicate"),
                TilingWindow("  "),
                TilingWindow("b", ""),
            ),
            initialAlgorithm = TilingAlgorithm.GRID_AUTO,
        )
        val state = wm.state.value
        assertEquals(listOf("a", "b"), state.windows.map { it.id })
        assertEquals("b", state.windows[1].title)
        assertEquals("a", state.focusedWindowId)
        assertEquals(2, state.panelPoses.size)
    }

    @Test
    fun insert_floatingWindowGetsFloatingPose() {
        val wm = manager(TilingAlgorithm.MASTER_STACK)
        assertTrue(wm.insertWindow("a"))
        assertTrue(wm.insertWindow("b", "Float", floating = true))
        val state = wm.state.value
        assertEquals(listOf("a"), state.tiledWindowIds)
        assertEquals(listOf("b"), state.floatingWindowIds)
        assertEquals(2, state.layoutPoses.size)
        assertEquals(2, state.panelPoses.size)
        val floating = state.layoutPanelFor("b")
        assertNotNull(floating)
        assertTrue(floating!!.isFloating)
        assertTrue(floating.fitsFov)
    }

    @Test
    fun insert_customFloatingWindowRectPreserved() {
        val customRect = TileRect(0.6f, 0.1f, 0.3f, 0.3f)
        val wm = SpatialTilingWindowManager(
            initialWindows = listOf(
                TilingWindow("f", "Floating", floating = true, floatingRect = customRect),
            ),
        )
        val pose = wm.state.value.panelFor("f")
        assertNotNull(pose)
        assertTrue(pose!!.isFloating)
        assertEquals(customRect.u, pose.rect.u, 1e-5f)
        assertEquals(customRect.v, pose.rect.v, 1e-5f)
        assertEquals(customRect.w, pose.rect.w, 1e-5f)
        assertEquals(customRect.h, pose.rect.h, 1e-5f)
        assertEquals(0, wm.state.value.tiledPoses.size)
    }

    @Test
    fun remove_transfersFocusToNeighborAndClearsWhenEmpty() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 3)
        assertEquals("w3", wm.state.value.focusedWindowId)
        assertTrue(wm.removeWindow("w3"))
        assertEquals("w2", wm.state.value.focusedWindowId)
        assertTrue(wm.removeWindow("w1"))
        assertEquals("w2", wm.state.value.focusedWindowId)
        assertTrue(wm.removeWindow("w2"))
        assertNull(wm.state.value.focusedWindowId)
        assertTrue(wm.state.value.windows.isEmpty())
        assertTrue(wm.state.value.panelPoses.isEmpty())
    }

    @Test
    fun remove_middleFocusedPicksSameIndexSuccessor() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 3)
        assertTrue(wm.focusWindow("w2"))
        assertTrue(wm.removeWindow("w2"))
        assertEquals(listOf("w1", "w3"), wm.state.value.windows.map { it.id })
        assertEquals("w3", wm.state.value.focusedWindowId)
    }

    @Test
    fun remove_missingWindowReturnsFalse() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 2)
        assertFalse(wm.removeWindow("missing"))
        assertEquals(2, wm.state.value.windows.size)
    }

    @Test
    fun remove_lastWindowClearsMonocle() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 1)
        assertTrue(wm.toggleMonocleMaximize())
        assertTrue(wm.state.value.monocleMaximized)
        assertTrue(wm.removeWindow("w1"))
        assertFalse(wm.state.value.monocleMaximized)
        assertTrue(wm.state.value.panelPoses.isEmpty())
    }

    @Test
    fun promote_movesWindowToMasterAndFocusesIt() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 4)
        assertTrue(wm.promoteToMaster("w3"))
        val state = wm.state.value
        assertEquals(listOf("w3", "w1", "w2", "w4"), state.tiledWindowIds)
        assertEquals("w3", state.masterWindowId)
        assertEquals("w3", state.focusedWindowId)
        assertTrue(state.tiledPoses.first().isFocused)
        assertEquals(0f, state.tiledPoses.first().rect.u, 1e-5f)
    }

    @Test
    fun promote_floatingWindowUnfloatsIt() {
        val wm = manager(TilingAlgorithm.MASTER_STACK)
        assertTrue(wm.insertWindow("a"))
        assertTrue(wm.insertWindow("b", floating = true))
        assertTrue(wm.promoteToMaster("b"))
        val state = wm.state.value
        assertEquals(listOf("b", "a"), state.windows.map { it.id })
        assertTrue(state.floatingWindowIds.isEmpty())
        assertEquals("b", state.masterWindowId)
        assertEquals("b", state.focusedWindowId)
        assertFalse(state.panelFor("b")!!.isFloating)
    }

    @Test
    fun promote_missingReturnsFalse() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 2)
        assertFalse(wm.promoteToMaster("nope"))
    }

    @Test
    fun focusWindow_unknownReturnsFalseKnownChangesFocus() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 3)
        assertFalse(wm.focusWindow("missing"))
        assertTrue(wm.focusWindow("w1"))
        assertEquals("w1", wm.state.value.focusedWindowId)
        assertTrue(wm.state.value.panelFor("w1")!!.isFocused)
    }

    // ── Directional focus & swap ────────────────────────────────────────────

    @Test
    fun focusDirection_gridNavigatesLeftRightUpDown() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 4)
        assertEquals("w4", wm.state.value.focusedWindowId)
        assertTrue(wm.focusDirection(TilingDirection.LEFT))
        assertEquals("w3", wm.state.value.focusedWindowId)
        assertFalse(wm.focusDirection(TilingDirection.LEFT))
        assertEquals("w3", wm.state.value.focusedWindowId)
        assertTrue(wm.focusDirection(TilingDirection.UP))
        assertEquals("w1", wm.state.value.focusedWindowId)
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        assertEquals("w2", wm.state.value.focusedWindowId)
        assertTrue(wm.focusDirection(TilingDirection.DOWN))
        assertEquals("w4", wm.state.value.focusedWindowId)
    }

    @Test
    fun focusDirection_boundariesDoNotMoveFocus() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 4)
        assertTrue(wm.focusWindow("w1"))
        assertFalse(wm.focusDirection(TilingDirection.LEFT))
        assertFalse(wm.focusDirection(TilingDirection.UP))
        assertEquals("w1", wm.state.value.focusedWindowId)
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        assertTrue(wm.focusDirection(TilingDirection.DOWN))
        assertFalse(wm.focusDirection(TilingDirection.RIGHT))
        assertFalse(wm.focusDirection(TilingDirection.DOWN))
        assertEquals("w4", wm.state.value.focusedWindowId)
    }

    @Test
    fun focusDirection_masterStackMovesBetweenMasterAndStack() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 3)
        assertTrue(wm.focusWindow("w1"))
        assertFalse(wm.focusDirection(TilingDirection.LEFT))
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        assertEquals("w2", wm.state.value.focusedWindowId)
        assertTrue(wm.focusDirection(TilingDirection.DOWN))
        assertEquals("w3", wm.state.value.focusedWindowId)
        assertTrue(wm.focusDirection(TilingDirection.LEFT))
        assertEquals("w1", wm.state.value.focusedWindowId)
    }

    @Test
    fun focusDirection_columnsWalkAlongArc() {
        val wm = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 4)
        assertTrue(wm.focusWindow("w1"))
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        assertEquals("w4", wm.state.value.focusedWindowId)
        assertFalse(wm.focusDirection(TilingDirection.RIGHT))
        assertTrue(wm.focusDirection(TilingDirection.LEFT))
        assertEquals("w3", wm.state.value.focusedWindowId)
    }

    @Test
    fun focusDirection_findsFloatingPanelsWhenNotMonocle() {
        val wm = SpatialTilingWindowManager(initialAlgorithm = TilingAlgorithm.MASTER_STACK)
        assertTrue(wm.insertWindow("a"))
        assertTrue(
            wm.insertWindow(
                TilingWindow(
                    id = "b",
                    title = "Float",
                    floating = true,
                    floatingRect = TileRect(0.7f, 0.3f, 0.2f, 0.3f),
                ),
            ),
        )
        assertTrue(wm.focusWindow("a"))
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        assertEquals("b", wm.state.value.focusedWindowId)
    }

    @Test
    fun focusDirection_noWindowsReturnsFalse() {
        val wm = manager(TilingAlgorithm.MASTER_STACK)
        assertFalse(wm.focusDirection(TilingDirection.RIGHT))
    }

    @Test
    fun swapWithDirection_masterRightSwapsWithTopStackSlot() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 3)
        assertTrue(wm.focusWindow("w1"))
        assertTrue(wm.swapWithDirection(TilingDirection.RIGHT))
        val state = wm.state.value
        assertEquals(listOf("w2", "w1", "w3"), state.tiledWindowIds)
        assertEquals("w2", state.masterWindowId)
        assertEquals("w1", state.focusedWindowId)
        val moved = state.panelFor("w1")!!
        assertEquals(0.55f, moved.rect.u, 1e-5f)
        assertEquals(0f, moved.rect.v, 1e-5f)
        assertTrue(moved.isFocused)
    }

    @Test
    fun swapWithDirection_stackLeftMovesFocusedIntoMasterSlot() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 3)
        assertTrue(wm.focusWindow("w2"))
        assertTrue(wm.swapWithDirection(TilingDirection.LEFT))
        val state = wm.state.value
        assertEquals(listOf("w2", "w1", "w3"), state.tiledWindowIds)
        assertEquals("w2", state.masterWindowId)
        assertEquals("w2", state.focusedWindowId)
        val moved = state.panelFor("w2")!!
        assertEquals(0f, moved.rect.u, 1e-5f)
        assertEquals(0.55f, moved.rect.w, 1e-5f)
    }

    @Test
    fun swapWithDirection_gridUpThenLeftMovesFocusedTile() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 4)
        assertEquals("w4", wm.state.value.focusedWindowId)
        assertTrue(wm.swapWithDirection(TilingDirection.UP))
        var state = wm.state.value
        assertEquals(listOf("w1", "w4", "w3", "w2"), state.tiledWindowIds)
        assertEquals("w4", state.focusedWindowId)
        var pose = state.panelFor("w4")!!
        assertTrue(pose.azimuthDeg > 0f)
        assertTrue(pose.elevationDeg > 0f)

        assertTrue(wm.swapWithDirection(TilingDirection.LEFT))
        state = wm.state.value
        assertEquals(listOf("w4", "w1", "w3", "w2"), state.tiledWindowIds)
        assertEquals("w4", state.focusedWindowId)
        pose = state.panelFor("w4")!!
        assertTrue(pose.azimuthDeg < 0f)
        assertTrue(pose.elevationDeg > 0f)
    }

    @Test
    fun swapWithDirection_boundsAndMissingNeighborReturnFalse() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 4)
        assertTrue(wm.focusWindow("w1"))
        assertFalse(wm.swapWithDirection(TilingDirection.LEFT))
        assertFalse(wm.swapWithDirection(TilingDirection.UP))
        assertTrue(wm.swapWithDirection(TilingDirection.DOWN))
        assertEquals("w1", wm.state.value.focusedWindowId)
        assertFalse(wm.swapWithDirection(TilingDirection.DOWN))
        assertTrue(wm.swapWithDirection(TilingDirection.RIGHT))
        assertEquals("w1", wm.state.value.focusedWindowId)
        assertFalse(wm.swapWithDirection(TilingDirection.RIGHT))
    }

    @Test
    fun swapWithDirection_floatingFocusedWindowReturnsFalse() {
        val wm = manager(TilingAlgorithm.MASTER_STACK)
        assertTrue(wm.insertWindow("a"))
        assertTrue(wm.insertWindow("b", floating = true))
        assertFalse(wm.swapWithDirection(TilingDirection.LEFT))
        assertEquals(listOf("a", "b"), wm.state.value.windows.map { it.id })
    }

    @Test
    fun swapWithDirection_emptyManagerReturnsFalse() {
        val wm = manager(TilingAlgorithm.MASTER_STACK)
        assertFalse(wm.swapWithDirection(TilingDirection.RIGHT))
        assertFalse(wm.swapWithDirection(TilingDirection.DOWN))
    }

    // ── Master ratio ────────────────────────────────────────────────────────

    @Test
    fun adjustMasterRatio_updatesAndClampsBothEnds() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 2, ratio = 0.55f)
        assertEquals(0.65f, wm.adjustMasterRatio(0.1f), 1e-5f)
        assertEquals(0.65f, wm.state.value.masterRatio, 1e-5f)
        assertEquals(0.35f, wm.adjustMasterRatio(-0.9f), 1e-5f)
        assertEquals(0.35f, wm.state.value.masterRatio, 1e-5f)
        assertEquals(0.75f, wm.adjustMasterRatio(5f), 1e-5f)
        assertEquals(0.75f, wm.state.value.masterRatio, 1e-5f)
    }

    @Test
    fun adjustMasterRatio_nanAndInfinityAreIgnored() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 2, ratio = 0.55f)
        val revision = wm.state.value.revision
        assertEquals(0.55f, wm.adjustMasterRatio(Float.NaN), 1e-5f)
        assertEquals(0.55f, wm.adjustMasterRatio(Float.POSITIVE_INFINITY), 1e-5f)
        assertEquals(0.55f, wm.adjustMasterRatio(Float.NEGATIVE_INFINITY), 1e-5f)
        assertEquals(revision, wm.state.value.revision)
        assertEquals(0.55f, wm.state.value.masterRatio, 1e-5f)
    }

    @Test
    fun adjustMasterRatio_movesBoundaryWithoutOverlap() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 5, ratio = 0.55f)
        assertEquals(0.7f, wm.adjustMasterRatio(0.15f), 1e-5f)
        val poses = wm.state.value.tiledPoses
        assertEquals(0.7f, poses[0].rect.w, 1e-5f)
        for (index in 1 until poses.size) {
            assertEquals(0.7f, poses[index].rect.u, 1e-5f)
            assertEquals(0.3f, poses[index].rect.w, 1e-5f)
        }
        for (i in poses.indices) {
            for (j in i + 1 until poses.size) {
                assertFalse(poses[i].rect.overlaps(poses[j].rect))
                assertFalse(poses[i].angularlyOverlaps(poses[j]))
            }
        }
    }

    @Test
    fun adjustMasterRatio_clampsEvenFromExtremeInitialRatio() {
        val wm = SpatialTilingWindowManager(
            initialWindows = listOf(TilingWindow("a"), TilingWindow("b")),
            initialAlgorithm = TilingAlgorithm.MASTER_STACK,
            initialMasterRatio = 0.35f,
        )
        assertEquals(0.35f, wm.adjustMasterRatio(-0.1f), 1e-5f)
        assertEquals(0.75f, wm.adjustMasterRatio(1f), 1e-5f)
        assertEquals(0.35f, wm.adjustMasterRatio(-1f), 1e-5f)
    }

    @Test
    fun adjustMasterRatio_zeroDeltaKeepsRatio() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 2, ratio = 0.55f)
        val revision = wm.state.value.revision
        assertEquals(0.55f, wm.adjustMasterRatio(0f), 1e-5f)
        assertEquals(revision, wm.state.value.revision)
    }

    // ── Monocle IMAX maximize ───────────────────────────────────────────────

    @Test
    fun monocle_zoomsFocusedToFullHeroAndRestoresLayout() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 4)
        assertTrue(wm.focusWindow("w2"))
        val before = wm.state.value.layoutPoses
        assertTrue(wm.toggleMonocleMaximize())
        val active = wm.state.value
        assertTrue(active.monocleMaximized)
        assertEquals(1, active.panelPoses.size)
        val hero = active.panelPoses.single()
        assertEquals("w2", hero.windowId)
        assertTrue(hero.isMonocle)
        assertTrue(hero.isFocused)
        assertFalse(hero.isFloating)
        assertRect(hero.rect, 0f, 0f, 1f, 1f)
        assertTrue(hero.fitsFov)
        assertTrue(hero.inwardFacing)
        assertEquals(before, active.layoutPoses)
        assertEquals(4, active.layoutPoses.size)

        assertFalse(wm.toggleMonocleMaximize())
        val restored = wm.state.value
        assertFalse(restored.monocleMaximized)
        assertEquals(4, restored.panelPoses.size)
        assertEquals(before, restored.panelPoses)
    }

    @Test
    fun monocle_toggleOnEmptyManagerReturnsFalse() {
        val wm = manager(TilingAlgorithm.GRID_AUTO)
        assertFalse(wm.toggleMonocleMaximize())
        assertFalse(wm.state.value.monocleMaximized)
        assertTrue(wm.state.value.panelPoses.isEmpty())
    }

    @Test
    fun monocle_cannotActivateWhileFocusedWindowIsFloating() {
        val wm = manager(TilingAlgorithm.MASTER_STACK)
        assertTrue(wm.insertWindow("a"))
        assertTrue(wm.insertWindow("b", floating = true))
        assertFalse(wm.toggleMonocleMaximize())
        assertFalse(wm.state.value.monocleMaximized)
        assertTrue(wm.focusWindow("a"))
        assertTrue(wm.toggleMonocleMaximize())
        assertEquals("a", wm.state.value.panelPoses.single().windowId)
    }

    @Test
    fun monocle_focusDirectionSwitchesHeroWindow() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 4)
        assertEquals("w4", wm.state.value.focusedWindowId)
        assertTrue(wm.toggleMonocleMaximize())
        assertEquals("w4", wm.state.value.panelPoses.single().windowId)
        assertTrue(wm.focusDirection(TilingDirection.LEFT))
        val state = wm.state.value
        assertTrue(state.monocleMaximized)
        assertEquals("w3", state.focusedWindowId)
        assertEquals(1, state.panelPoses.size)
        assertEquals("w3", state.panelPoses.single().windowId)
        assertTrue(state.panelPoses.single().isMonocle)
        assertRect(state.panelPoses.single().rect, 0f, 0f, 1f, 1f)
        assertEquals(4, state.layoutPoses.size)

        assertFalse(wm.toggleMonocleMaximize())
        assertEquals(4, wm.state.value.panelPoses.size)
    }

    @Test
    fun monocle_removeFocusedWindowMovesHeroToSuccessor() {
        val wm = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 3)
        assertEquals("w3", wm.state.value.focusedWindowId)
        assertTrue(wm.toggleMonocleMaximize())
        assertTrue(wm.removeWindow("w3"))
        val state = wm.state.value
        assertEquals("w2", state.focusedWindowId)
        assertTrue(state.monocleMaximized)
        assertEquals("w2", state.panelPoses.single().windowId)
        assertTrue(state.panelPoses.single().isMonocle)
    }

    @Test
    fun monocle_togglingFocusedWindowFloatingExitsMonocle() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 2)
        assertEquals("w2", wm.state.value.focusedWindowId)
        assertTrue(wm.toggleMonocleMaximize())
        assertTrue(wm.toggleFloating("w2"))
        val state = wm.state.value
        assertFalse(state.monocleMaximized)
        assertEquals(2, state.panelPoses.size)
        assertTrue(state.panelFor("w2")!!.isFloating)
        assertTrue(wm.toggleFloating("w2"))
        assertFalse(wm.state.value.monocleMaximized)
        assertEquals(2, wm.state.value.tiledPoses.size)
    }

    @Test
    fun monocle_swapWorksUsingRememberedLayout() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 3)
        assertTrue(wm.focusWindow("w1"))
        assertTrue(wm.toggleMonocleMaximize())
        assertTrue(wm.swapWithDirection(TilingDirection.RIGHT))
        val state = wm.state.value
        assertEquals(listOf("w2", "w1", "w3"), state.tiledWindowIds)
        assertTrue(state.monocleMaximized)
        assertEquals("w1", state.panelPoses.single().windowId)
        assertTrue(state.panelPoses.single().isMonocle)
        assertFalse(wm.toggleMonocleMaximize())
        val restored = wm.state.value.panelFor("w1")!!
        assertEquals(0.55f, restored.rect.u, 1e-5f)
        assertEquals(0f, restored.rect.v, 1e-5f)
    }

    @Test
    fun monocle_promoteChangesFocusedHero() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 4)
        assertTrue(wm.toggleMonocleMaximize())
        assertTrue(wm.promoteToMaster("w3"))
        val state = wm.state.value
        assertTrue(state.monocleMaximized)
        assertEquals("w3", state.panelPoses.single().windowId)
        assertTrue(state.panelPoses.single().isMonocle)
        assertEquals("w3", state.masterWindowId)
    }

    // ── Floating windows ────────────────────────────────────────────────────

    @Test
    fun toggleFloating_excludesFloatingFromTiledLayout() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 5)
        assertTrue(wm.toggleFloating("w2"))
        val state = wm.state.value
        assertEquals(listOf("w1", "w3", "w4", "w5"), state.tiledWindowIds)
        assertEquals(listOf("w2"), state.floatingWindowIds)
        assertEquals(4, state.tiledPoses.size)
        assertTrue(state.layoutPanelFor("w2")!!.isFloating)
        assertEquals(5, state.panelPoses.size)
        for (i in state.tiledPoses.indices) {
            for (j in i + 1 until state.tiledPoses.size) {
                assertFalse(state.tiledPoses[i].rect.overlaps(state.tiledPoses[j].rect))
                assertFalse(state.tiledPoses[i].angularlyOverlaps(state.tiledPoses[j]))
            }
        }
    }

    @Test
    fun toggleFloating_backRestoresTiledOrderAndZeroOverlap() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 5)
        assertTrue(wm.toggleFloating("w2"))
        assertEquals(listOf("w1", "w3", "w4", "w5"), wm.state.value.tiledWindowIds)
        assertTrue(wm.toggleFloating("w2"))
        val state = wm.state.value
        assertEquals(listOf("w1", "w2", "w3", "w4", "w5"), state.tiledWindowIds)
        assertTrue(state.floatingWindowIds.isEmpty())
        val tiled = state.tiledPoses
        assertEquals(5, tiled.size)
        for (i in tiled.indices) {
            for (j in i + 1 until tiled.size) {
                assertFalse(tiled[i].rect.overlaps(tiled[j].rect))
                assertFalse(tiled[i].angularlyOverlaps(tiled[j]))
            }
        }
    }

    @Test
    fun toggleFloating_unknownWindowReturnsFalse() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 2)
        assertFalse(wm.toggleFloating("missing"))
    }

    @Test
    fun toggleFloating_defaultRectStaysInsideLayoutAndFov() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 3)
        for (id in listOf("w1", "w2", "w3")) {
            assertTrue(wm.toggleFloating(id))
        }
        val state = wm.state.value
        assertEquals(3, state.floatingPoses.size)
        for (pose in state.floatingPoses) {
            assertTrue(pose.isFloating)
            assertTrue(pose.rect.u >= 0f && pose.rect.v >= 0f)
            assertTrue(pose.rect.right <= 1f + 1e-5f && pose.rect.bottom <= 1f + 1e-5f)
            assertTrue(pose.rect.w > 0f && pose.rect.h > 0f)
            assertTrue(pose.fitsFov)
            assertTrue(pose.inwardFacing)
        }
    }

    @Test
    fun toggleFloating_allWindowsFloatingLeavesNoTiledPoses() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 2)
        assertTrue(wm.toggleFloating("w1"))
        assertTrue(wm.toggleFloating("w2"))
        val state = wm.state.value
        assertTrue(state.tiledPoses.isEmpty())
        assertEquals(2, state.floatingPoses.size)
        assertEquals(2, state.panelPoses.size)
        assertEquals(1, state.panelPoses.count { it.isFocused })
    }

    // ── StateFlow, algorithm switching, projection updates ──────────────────

    @Test
    fun stateFlow_exposesStateAndEmitsMonotonicRevisions() {
        val wm = SpatialTilingWindowManager(initialAlgorithm = TilingAlgorithm.MASTER_STACK)
        val flow: StateFlow<TilingWmState> = wm.state
        assertEquals(0L, flow.value.revision)
        assertTrue(wm.insertWindow("a"))
        assertTrue(wm.insertWindow("b"))
        val afterInserts = flow.value.revision
        assertTrue(afterInserts > 0L)
        assertFalse(wm.insertWindow("b"))
        assertEquals(afterInserts, flow.value.revision)
        assertTrue(wm.focusWindow("a"))
        val afterFocus = flow.value.revision
        assertTrue(afterFocus > afterInserts)
        assertTrue(wm.focusDirection(TilingDirection.RIGHT))
        val afterDirection = flow.value.revision
        assertTrue(afterDirection > afterFocus)
        wm.adjustMasterRatio(0.05f)
        val afterRatio = flow.value.revision
        assertTrue(afterRatio > afterDirection)
        assertTrue(wm.toggleMonocleMaximize())
        val afterMonocle = flow.value.revision
        assertTrue(afterMonocle > afterRatio)
        assertTrue(wm.toggleFloating("b"))
        assertTrue(flow.value.revision > afterMonocle)
        assertEquals("toggleFloating", flow.value.lastOperation)
    }

    @Test
    fun setAlgorithm_switchesAndRecomputesPoses() {
        val wm = manager(TilingAlgorithm.MASTER_STACK, 4)
        val revisions = ArrayList<Long>()
        for (algorithm in TilingAlgorithm.entries) {
            wm.setAlgorithm(algorithm)
            val state = wm.state.value
            assertEquals(algorithm, state.algorithm)
            assertEquals(4, state.panelPoses.size)
            assertTrue(state.panelPoses.all { it.inwardFacing && it.fitsFov })
            revisions.add(state.revision)
        }
        for (i in 1 until revisions.size) {
            assertTrue(revisions[i] > revisions[i - 1])
        }
        val beforeSame = wm.state.value.revision
        wm.setAlgorithm(TilingAlgorithm.GRID_AUTO)
        assertEquals(beforeSame, wm.state.value.revision)
    }

    @Test
    fun setAlgorithm_sameAlgorithmIsNoOp() {
        val wm = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 3)
        val revision = wm.state.value.revision
        wm.setAlgorithm(TilingAlgorithm.PANORAMIC_COLUMNS)
        assertEquals(revision, wm.state.value.revision)
    }

    @Test
    fun setProjection_updatesRadiusArcAndPoses() {
        val wm = manager(TilingAlgorithm.PANORAMIC_COLUMNS, 2)
        val before = wm.state.value.revision
        val next = TilingProjectionConfig(
            radiusMeters = 3f,
            horizontalArcDeg = 50f,
            verticalSpanMeters = 1.2f,
            gapDeg = 2f,
        )
        wm.setProjection(next)
        val state = wm.state.value
        assertTrue(state.revision > before)
        assertEquals(3f, state.projection.radiusMeters, 1e-5f)
        assertEquals(50f, state.projection.horizontalArcDeg, 1e-5f)
        assertEquals(1.2f, state.projection.verticalSpanMeters, 1e-5f)
        assertEquals(2f, state.projection.gapDeg, 1e-5f)
        val left = state.tiledPoses[0]
        val right = state.tiledPoses[1]
        assertEquals(3f, left.radiusMeters, 1e-5f)
        assertEquals(50f / 4f, right.azimuthDeg, 1e-3f)
        assertEquals(-50f / 4f, left.azimuthDeg, 1e-3f)
        assertEquals(2f, right.angularLeftDeg - left.angularRightDeg, 1e-2f)
        assertTrue(left.inwardFacing && right.inwardFacing && left.fitsFov && right.fitsFov)
    }

    @Test
    fun setProjection_sanitizesInvalidValues() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 2)
        wm.setProjection(
            TilingProjectionConfig(
                radiusMeters = 100f,
                horizontalArcDeg = 100f,
                verticalSpanMeters = 100f,
                gapDeg = 100f,
            ),
        )
        val projection = wm.state.value.projection
        assertEquals(TilingProjectionConfig.MAX_RADIUS_METERS, projection.radiusMeters, 1e-5f)
        assertEquals(AuraHardwareProfile.FOV_HORIZONTAL_DEG, projection.horizontalArcDeg, 1e-5f)
        assertEquals(TilingProjectionConfig.MAX_GAP_DEG, projection.gapDeg, 1e-5f)
        assertTrue(wm.state.value.panelPoses.all { it.fitsFov && it.inwardFacing })
    }

    @Test
    fun setProjection_sameSanitizedConfigIsNoOp() {
        val wm = manager(TilingAlgorithm.GRID_AUTO, 2)
        val revision = wm.state.value.revision
        wm.setProjection(wm.state.value.projection)
        assertEquals(revision, wm.state.value.revision)
    }

    @Test
    fun setBspNodeRatio_persistsAndClamps() {
        val wm = manager(TilingAlgorithm.BSP_BINARY_SPLIT, 4)
        assertEquals(0.7f, wm.setBspNodeRatio("root", 0.7f), 1e-5f)
        assertEquals(0.75f, wm.setBspNodeRatio("root", 3f), 1e-5f)
        assertEquals(0.5f, wm.setBspNodeRatio("root.1", Float.NaN), 1e-5f)
        val state = wm.state.value
        assertEquals(0.75f, state.bspNodeRatios["root"] ?: -1f, 1e-5f)
        assertEquals(0.5f, state.bspNodeRatios["root.1"] ?: -1f, 1e-5f)
        assertEquals(0.75f, state.tiledPoses[0].rect.w, 1e-5f)
    }

    @Test
    fun operations_areDeterministicAcrossIdenticalManagers() {
        val first = manager(TilingAlgorithm.MASTER_STACK, 6)
        val second = manager(TilingAlgorithm.MASTER_STACK, 6)
        val run = listOf(
            { wm: SpatialTilingWindowManager -> wm.setAlgorithm(TilingAlgorithm.BSP_BINARY_SPLIT) },
            { wm: SpatialTilingWindowManager -> wm.setBspNodeRatio("root", 0.62f) },
            { wm: SpatialTilingWindowManager -> wm.adjustMasterRatio(0.05f) },
            { wm: SpatialTilingWindowManager -> wm.promoteToMaster("w3") },
            { wm: SpatialTilingWindowManager -> wm.focusDirection(TilingDirection.LEFT) },
            { wm: SpatialTilingWindowManager -> wm.swapWithDirection(TilingDirection.UP) },
            { wm: SpatialTilingWindowManager -> wm.toggleFloating("w5") },
            { wm: SpatialTilingWindowManager -> wm.toggleFloating("w2") },
            { wm: SpatialTilingWindowManager -> wm.toggleMonocleMaximize() },
        )
        for (operation in run) {
            operation(first)
            operation(second)
        }
        val a = first.state.value
        val b = second.state.value
        assertEquals(a.algorithm, b.algorithm)
        assertEquals(a.windows, b.windows)
        assertEquals(a.focusedWindowId, b.focusedWindowId)
        assertEquals(a.masterRatio, b.masterRatio, 0f)
        assertEquals(a.monocleMaximized, b.monocleMaximized)
        assertEquals(a.projection, b.projection)
        assertEquals(a.bspNodeRatios, b.bspNodeRatios)
        assertEquals(a.revision, b.revision)
        assertEquals(a.layoutPoses, b.layoutPoses)
        assertEquals(a.panelPoses, b.panelPoses)
    }

    // ── Cross-algorithm invariants ──────────────────────────────────────────

    @Test
    fun allAlgorithms_singleWindowProducesFullHero() {
        for (algorithm in TilingAlgorithm.entries) {
            val state = manager(algorithm, 1).state.value
            assertEquals(algorithm, state.algorithm)
            val pose = state.panelPoses.single()
            assertRect(pose.rect, 0f, 0f, 1f, 1f)
            assertTrue(pose.isFocused)
            assertTrue(pose.inwardFacing)
            assertTrue(pose.fitsFov)
            assertEquals(0f, pose.azimuthDeg, 1e-4f)
            assertEquals(0f, pose.elevationDeg, 1e-4f)
        }
    }

    @Test
    fun allAlgorithms_panelCountMatchesTiledWindowCount() {
        for (algorithm in TilingAlgorithm.entries) {
            for (count in 1..12) {
                val state = manager(algorithm, count).state.value
                assertEquals(count, state.panelPoses.size)
                assertEquals(count, state.layoutPoses.size)
                assertEquals(count, state.tiledPoses.size)
            }
        }
    }

    @Test
    fun allAlgorithms_tiledRectAreasNeverExceedLayoutArea() {
        for (algorithm in TilingAlgorithm.entries) {
            for (count in 1..12) {
                val poses = manager(algorithm, count).state.value.tiledPoses
                val total = poses.fold(0f) { acc, pose -> acc + pose.rect.area }
                assertTrue("$algorithm n=$count total=$total", total <= 1.0001f)
                if (algorithm != TilingAlgorithm.GRID_AUTO) {
                    assertEquals("$algorithm n=$count", 1f, total, 1e-3f)
                }
            }
        }
    }

    @Test
    fun allAlgorithms_allRectsStayWithinUnitLayout() {
        for (algorithm in TilingAlgorithm.entries) {
            for (count in 1..12) {
                val poses = manager(algorithm, count).state.value.tiledPoses
                for (pose in poses) {
                    val rect = pose.rect
                    assertTrue(rect.u >= -1e-5f && rect.v >= -1e-5f)
                    assertTrue(rect.right <= 1f + 1e-5f && rect.bottom <= 1f + 1e-5f)
                    assertTrue(rect.w > 0f && rect.h > 0f)
                }
            }
        }
    }

    @Test
    fun allAlgorithms_focusedFlagExactlyOneWindow() {
        for (algorithm in TilingAlgorithm.entries) {
            val wm = manager(algorithm, 7)
            assertTrue(wm.focusWindow("w4"))
            val state = wm.state.value
            assertEquals("w4", state.focusedWindowId)
            assertEquals(1, state.layoutPoses.count { it.isFocused })
            assertEquals("w4", state.layoutPoses.first { it.isFocused }.windowId)
            assertEquals(1, state.panelPoses.count { it.isFocused })
            assertEquals("w4", state.panelPoses.first { it.isFocused }.windowId)
        }
    }

    @Test
    fun allAlgorithms_removingWindowKeepsLayoutNonOverlapping() {
        for (algorithm in TilingAlgorithm.entries) {
            val wm = manager(algorithm, 8)
            assertTrue(wm.removeWindow("w3"))
            assertTrue(wm.removeWindow("w6"))
            val tiled = wm.state.value.tiledPoses
            assertEquals(6, tiled.size)
            for (i in tiled.indices) {
                assertTrue(tiled[i].inwardFacing && tiled[i].fitsFov)
                for (j in i + 1 until tiled.size) {
                    assertFalse(tiled[i].rect.overlaps(tiled[j].rect))
                    assertFalse(tiled[i].angularlyOverlaps(tiled[j]))
                }
            }
        }
    }

    @Test
    fun allAlgorithms_promotingStackWindowCreatesNonOverlappingMaster() {
        for (algorithm in TilingAlgorithm.entries) {
            val wm = manager(algorithm, 6)
            assertTrue(wm.promoteToMaster("w5"))
            val state = wm.state.value
            assertEquals("w5", state.masterWindowId)
            assertEquals("w5", state.focusedWindowId)
            val tiled = state.tiledPoses
            assertEquals(6, tiled.size)
            for (i in tiled.indices) {
                for (j in i + 1 until tiled.size) {
                    assertFalse(tiled[i].rect.overlaps(tiled[j].rect))
                    assertFalse(tiled[i].angularlyOverlaps(tiled[j]))
                }
            }
        }
    }

    @Test
    fun allAlgorithms_swapKeepsZeroOverlapAndFocus() {
        for (algorithm in TilingAlgorithm.entries) {
            val wm = manager(algorithm, 6)
            assertTrue(wm.focusWindow("w2"))
            wm.swapWithDirection(TilingDirection.RIGHT)
            val state = wm.state.value
            assertEquals("w2", state.focusedWindowId)
            val tiled = state.tiledPoses
            assertEquals(6, tiled.size)
            for (i in tiled.indices) {
                for (j in i + 1 until tiled.size) {
                    assertFalse(tiled[i].rect.overlaps(tiled[j].rect))
                    assertFalse(tiled[i].angularlyOverlaps(tiled[j]))
                }
            }
        }
    }

    @Test
    fun floatingInitialWindowWithoutRectGetsSafeDefault() {
        val wm = SpatialTilingWindowManager(
            initialWindows = listOf(
                TilingWindow("f", "Floating", floating = true),
                TilingWindow("t", "Tiled"),
            ),
        )
        val pose = wm.state.value.layoutPanelFor("f")
        assertNotNull(pose)
        assertTrue(pose!!.isFloating)
        assertTrue(pose.rect.w > 0f && pose.rect.h > 0f)
        assertTrue(pose.rect.u >= 0f && pose.rect.v >= 0f)
        assertTrue(pose.rect.right <= 1f + 1e-5f && pose.rect.bottom <= 1f + 1e-5f)
        assertTrue(pose.fitsFov)
    }

    private fun assertRect(rect: TileRect, u: Float, v: Float, w: Float, h: Float) {
        assertEquals(u, rect.u, 1e-5f)
        assertEquals(v, rect.v, 1e-5f)
        assertEquals(w, rect.w, 1e-5f)
        assertEquals(h, rect.h, 1e-5f)
    }
}
