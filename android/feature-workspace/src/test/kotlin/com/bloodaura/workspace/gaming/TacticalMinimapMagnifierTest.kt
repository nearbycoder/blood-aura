package com.bloodaura.workspace.gaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TacticalMinimapMagnifierTest {

    private class Harness(
        width: Int = 1920,
        height: Int = 1080,
    ) {
        var now: Long = 50_000L
        val engine = TacticalMinimapEngine(
            clock = { now },
            initialSurfaceWidth = width,
            initialSurfaceHeight = height,
        )
        val state: MinimapMagnifierState get() = engine.state.value
    }

    // ── NormalizedCropRect ──────────────────────────────────────────────────

    @Test
    fun crop_normalizedClampsOutOfRangeCoordinates() {
        val crop = NormalizedCropRect(-0.4f, -1f, 1.8f, 2f).normalized()
        assertEquals(0f, crop.left, 0.0001f)
        assertEquals(0f, crop.top, 0.0001f)
        assertEquals(1f, crop.right, 0.0001f)
        assertEquals(1f, crop.bottom, 0.0001f)
    }

    @Test
    fun crop_normalizedHandlesNaNWithSafeDefaults() {
        val crop = NormalizedCropRect(Float.NaN, Float.NaN, Float.NaN, Float.NaN).normalized()
        assertEquals(0.25f, crop.left, 0.0001f)
        assertEquals(0.25f, crop.top, 0.0001f)
        assertEquals(0.75f, crop.right, 0.0001f)
        assertEquals(0.75f, crop.bottom, 0.0001f)
    }

    @Test
    fun crop_normalizedEnforcesMinimumSpanOnDegenerateCrop() {
        val crop = NormalizedCropRect(0.5f, 0.6f, 0.5f, 0.6f).normalized()
        assertTrue(crop.width >= NormalizedCropRect.MIN_SPAN - 0.0001f)
        assertTrue(crop.height >= NormalizedCropRect.MIN_SPAN - 0.0001f)
        assertTrue(crop.left >= 0f && crop.right <= 1f)
        assertTrue(crop.top >= 0f && crop.bottom <= 1f)
    }

    @Test
    fun crop_normalizedPullsEdgeCropInsideBounds() {
        val crop = NormalizedCropRect(0.999f, 0.0f, 1.0f, 0.005f).normalized()
        assertEquals(1f, crop.right, 0.0001f)
        assertEquals(1f - NormalizedCropRect.MIN_SPAN, crop.left, 0.0001f)
        assertEquals(0f, crop.top, 0.0001f)
        assertEquals(NormalizedCropRect.MIN_SPAN, crop.bottom, 0.0001f)
    }

    @Test
    fun crop_derivedGeometryMatchesInput() {
        val crop = NormalizedCropRect(0.25f, 0.1f, 0.75f, 0.9f)
        assertEquals(0.5f, crop.width, 0.0001f)
        assertEquals(0.8f, crop.height, 0.0001f)
        assertEquals(0.5f, crop.centerU, 0.0001f)
        assertEquals(0.5f, crop.centerV, 0.0001f)
        assertEquals(0.4f, crop.area, 0.0001f)
    }

    @Test
    fun crop_containsPointRespectsEdges() {
        val crop = NormalizedCropRect(0.1f, 0.2f, 0.6f, 0.7f)
        assertTrue(crop.contains(0.1f, 0.2f))
        assertTrue(crop.contains(0.35f, 0.45f))
        assertTrue(crop.contains(0.6f, 0.7f))
        assertFalse(crop.contains(0.09f, 0.45f))
        assertFalse(crop.contains(0.35f, 0.71f))
    }

    @Test
    fun crop_pixelAspectHandles16By9And21By9() {
        val squareUv = NormalizedCropRect(0f, 0f, 0.5f, 0.5f)
        assertEquals(16f / 9f, squareUv.pixelAspectRatio(1920, 1080), 0.001f)
        assertEquals(21f / 9f, squareUv.pixelAspectRatio(2520, 1080), 0.001f)
    }

    @Test
    fun crop_pixelAspectClampsDegenerateCrop() {
        val degenerate = NormalizedCropRect(0.5f, 0.5f, 0.5f, 0.5f)
        assertEquals(1f, degenerate.pixelAspectRatio(0, 0), 0.0001f)
    }

    // ── Source pixel crop calculator ────────────────────────────────────────

    @Test
    fun pixelRect_quarterCropOn1080p() {
        val rect = NormalizedCropRect(0.25f, 0.25f, 0.75f, 0.75f)
            .computeSourcePixelRect(1920, 1080)
        assertEquals(480, rect.left)
        assertEquals(270, rect.top)
        assertEquals(960, rect.width)
        assertEquals(540, rect.height)
        assertEquals(1440, rect.right)
        assertEquals(810, rect.bottom)
    }

    @Test
    fun pixelRect_topLeftRadarOn21By9Surface() {
        val rect = MinimapPreset.TOP_LEFT_FPS_RADAR.defaultCrop
            .computeSourcePixelRect(2560, 1080)
        assertEquals((0.008f * 2560).toInt(), rect.left)
        assertEquals((0.018f * 1080).toInt(), rect.top)
        assertTrue(rect.right <= 2560)
        assertTrue(rect.bottom <= 1080)
        assertTrue(rect.width > 400)
        assertTrue(rect.height > 300)
    }

    @Test
    fun pixelRect_fullCropCoversEntireSurface() {
        val rect = NormalizedCropRect.full().computeSourcePixelRect(1920, 1200)
        assertEquals(0, rect.left)
        assertEquals(0, rect.top)
        assertEquals(1920, rect.width)
        assertEquals(1200, rect.height)
        assertEquals(rect.area, 1920 * 1200)
    }

    @Test
    fun pixelRect_isAlwaysAtLeastOnePixelInsideSurface() {
        val rect = NormalizedCropRect(0.999999f, 0.999999f, 1f, 1f)
            .computeSourcePixelRect(1280, 720)
        assertTrue(rect.width >= 1)
        assertTrue(rect.height >= 1)
        assertEquals(1280, rect.right)
        assertEquals(720, rect.bottom)
        assertTrue(rect.left < 1280)
        assertTrue(rect.top < 720)
    }

    @Test
    fun pixelRect_handlesTinySurfaceAndContainsPixel() {
        val rect = NormalizedCropRect(0f, 0f, 1f, 1f).computeSourcePixelRect(0, -5)
        assertEquals(1, rect.width)
        assertEquals(1, rect.height)
        assertTrue(rect.containsPixel(0, 0))
        assertFalse(rect.containsPixel(1, 0))
    }

    @Test
    fun pixelRect_widgetHelperMatchesCropExtension() {
        val widget = MinimapCropWidget.fromPreset(MinimapPreset.BOTTOM_RIGHT_MOBA)
        val expected = widget.crop.computeSourcePixelRect(3840, 2160)
        assertEquals(expected, widget.sourcePixelRect(3840, 2160))
    }

    // ── Mask geometry ───────────────────────────────────────────────────────

    @Test
    fun mask_circularGeometryHas32VerticesAndPointTest() {
        val geometry = computeMaskGeometry(MinimapMaskShape.CIRCULAR, edgeInsetFraction = 0f)
        assertEquals(MinimapMaskShape.CIRCULAR, geometry.shape)
        assertEquals(0, geometry.polygonSides)
        assertEquals(32, geometry.vertexCount)
        assertTrue(geometry.containsPoint(0f, 0f))
        assertTrue(geometry.containsPoint(0.99f, 0f))
        assertFalse(geometry.containsPoint(0.8f, 0.8f))
    }

    @Test
    fun mask_octagonalGeometryHas8VerticesAndFlatSides() {
        val geometry = computeMaskGeometry(MinimapMaskShape.OCTAGONAL, edgeInsetFraction = 0f)
        assertEquals(8, geometry.polygonSides)
        assertEquals(8, geometry.vertexCount)
        assertTrue(geometry.containsPoint(0.9f, 0f))
        assertTrue(geometry.containsPoint(0.5f, 0.5f))
        assertFalse(geometry.containsPoint(0.95f, 0.95f))
        assertTrue(geometry.vertices.all { abs(it.x) <= 1f && abs(it.y) <= 1f })
    }

    @Test
    fun mask_roundedRectRespectsCornerRadius() {
        val sharp = computeMaskGeometry(
            MinimapMaskShape.ROUNDED_RECT,
            cornerRadiusFraction = 0.02f,
            edgeInsetFraction = 0f,
        )
        val round = computeMaskGeometry(
            MinimapMaskShape.ROUNDED_RECT,
            cornerRadiusFraction = 0.25f,
            edgeInsetFraction = 0f,
        )
        assertEquals(20, sharp.vertexCount)
        assertTrue(sharp.containsPoint(0.98f, 0.98f))
        assertFalse(round.containsPoint(0.98f, 0.98f))
        assertTrue(round.containsPoint(0f, 0.98f))
        assertTrue(round.vertices.all { abs(it.x) <= 1f && abs(it.y) <= 1f })
    }

    @Test
    fun mask_geometryClampsTuningParameters() {
        val geometry = computeMaskGeometry(
            MinimapMaskShape.OCTAGONAL,
            cornerRadiusFraction = 5f,
            edgeInsetFraction = -1f,
            edgeSoftness = 0f,
            hologramBorderFraction = 9f,
            cutoutThreshold = 4f,
        )
        assertEquals(0.5f, geometry.cornerRadiusFraction, 0.0001f)
        assertEquals(0f, geometry.edgeInsetFraction, 0.0001f)
        assertEquals(0.001f, geometry.edgeSoftness, 0.0001f)
        assertEquals(0.25f, geometry.hologramBorderFraction, 0.0001f)
        assertEquals(0.95f, geometry.cutoutThreshold, 0.0001f)
    }

    @Test
    fun mask_edgeInsetShrinksMaskCoverage() {
        val geometry = computeMaskGeometry(MinimapMaskShape.CIRCULAR, edgeInsetFraction = 0.1f)
        assertFalse(geometry.containsPoint(0.95f, 0f))
        assertTrue(geometry.containsPoint(0.85f, 0f))
    }

    @Test
    fun mask_shapeFromWireParsesAliases() {
        assertEquals(MinimapMaskShape.CIRCULAR, MinimapMaskShape.fromWire("circular"))
        assertEquals(MinimapMaskShape.OCTAGONAL, MinimapMaskShape.fromWire("OCTAGONAL"))
        assertEquals(MinimapMaskShape.ROUNDED_RECT, MinimapMaskShape.fromWire("rounded-rect"))
        assertNull(MinimapMaskShape.fromWire("hexagon"))
        assertNull(MinimapMaskShape.fromWire(null))
    }

    // ── Additive dark-background cutout ─────────────────────────────────────

    @Test
    fun cutout_rec709LuminanceMatchesKnownPrimaries() {
        assertEquals(1f, AdditiveCutout.luminance(1f, 1f, 1f), 0.0001f)
        assertEquals(0f, AdditiveCutout.luminance(0f, 0f, 0f), 0.0001f)
        assertEquals(0.7152f, AdditiveCutout.luminance(0f, 1f, 0f), 0.0001f)
        assertEquals(0.2126f, AdditiveCutout.luminance(1f, 0f, 0f), 0.0001f)
    }

    @Test
    fun cutout_blackFramePixelIsTransparent() {
        assertEquals(0f, AdditiveCutout.coverage(0f), 0.0001f)
        assertEquals(0f, AdditiveCutout.coverage(0.14f), 0.0001f)
        assertTrue(AdditiveCutout.isCutOut(0.05f))
        assertTrue(AdditiveCutout.isCutOut(AdditiveCutout.luminance(0x00000000L)))
    }

    @Test
    fun cutout_brightHudPixelRemainsOpaque() {
        assertEquals(1f, AdditiveCutout.coverage(0.5f), 0.0001f)
        assertEquals(1f, AdditiveCutout.coverage(1f), 0.0001f)
        assertFalse(AdditiveCutout.isCutOut(0.8f))
    }

    @Test
    fun cutout_smoothstepFeathersThresholdBand() {
        val low = AdditiveCutout.coverage(0.15f, darkThreshold = 0.14f, softness = 0.08f)
        val mid = AdditiveCutout.coverage(0.18f, darkThreshold = 0.14f, softness = 0.08f)
        val high = AdditiveCutout.coverage(0.21f, darkThreshold = 0.14f, softness = 0.08f)
        assertTrue(low > 0f && low < 0.1f)
        assertEquals(0.5f, mid, 0.001f)
        assertTrue(high > 0.9f && high < 1f)
        assertTrue(low < mid && mid < high)
    }

    @Test
    fun cutout_applyToMapsArrayAndHonorsOutBuffer() {
        val input = floatArrayOf(0f, 0.18f, 0.9f)
        val out = FloatArray(3)
        val result = AdditiveCutout.applyTo(input, 0.14f, 0.08f, out)
        assertTrue(result === out)
        assertEquals(0f, out[0], 0.0001f)
        assertEquals(0.5f, out[1], 0.001f)
        assertEquals(1f, out[2], 0.0001f)
    }

    @Test
    fun cutout_luminanceFromPackedArgb() {
        assertEquals(1f, AdditiveCutout.luminance(0xFFFFFFFFL), 0.0001f)
        assertEquals(0f, AdditiveCutout.luminance(0xFF000000L), 0.0001f)
        assertTrue(AdditiveCutout.luminance(0xFFFF3B5CL) > 0.2f)
    }

    // ── Presets ─────────────────────────────────────────────────────────────

    @Test
    fun presets_allSixExistWithUniqueWiresAndValidCrops() {
        assertEquals(6, MinimapPreset.entries.size)
        assertEquals(6, MinimapPreset.entries.map { it.wire }.toSet().size)
        for (preset in MinimapPreset.entries) {
            val crop = preset.defaultCrop.normalized()
            assertEquals(preset.defaultCrop, crop)
            assertTrue(preset.defaultCrop.width > 0.1f)
            assertTrue(preset.defaultCrop.height > 0.05f)
            assertTrue(preset.label.isNotBlank())
            assertTrue(preset.gameExamples.isNotBlank())
            assertEquals(0xFF000000L, preset.accentArgb and 0xFF000000L)
        }
    }

    @Test
    fun presets_coverExpectedGameCategories() {
        assertTrue(MinimapPreset.TOP_LEFT_FPS_RADAR.gameExamples.contains("Valorant"))
        assertTrue(MinimapPreset.BOTTOM_LEFT_OPEN_WORLD.gameExamples.contains("Elden Ring"))
        assertTrue(MinimapPreset.BOTTOM_RIGHT_MOBA.gameExamples.contains("Dota 2"))
        assertTrue(MinimapPreset.TOP_RIGHT_BR_MAP.gameExamples.contains("Warzone"))
        assertEquals(MinimapMaskShape.CIRCULAR, MinimapPreset.TOP_LEFT_FPS_RADAR.maskShape)
        assertEquals(MinimapMaskShape.OCTAGONAL, MinimapPreset.BOTTOM_RIGHT_MOBA.maskShape)
        assertTrue(MinimapPreset.BOTTOM_CENTER_SPEEDO.defaultCrop.centerU in 0.49f..0.51f)
        assertFalse(MinimapPreset.CUSTOM.isCornerPreset)
    }

    @Test
    fun presets_fromWireParsesAllEntries() {
        for (preset in MinimapPreset.entries) {
            assertEquals(preset, MinimapPreset.fromWire(preset.wire))
            assertEquals(preset, MinimapPreset.fromWire(preset.wire.replace('_', ' ')))
            assertEquals(preset, MinimapPreset.fromWire(preset.name))
        }
        assertNull(MinimapPreset.fromWire("unknown_preset"))
        assertNull(MinimapPreset.fromWire(null))
    }

    @Test
    fun presets_forGameTitleResolvesExpectedLists() {
        assertEquals(
            listOf(MinimapPreset.TOP_LEFT_FPS_RADAR, MinimapPreset.BOTTOM_CENTER_SPEEDO),
            MinimapPreset.forGameTitle("Counter-Strike 2"),
        )
        assertTrue(MinimapPreset.forGameTitle("Cyberpunk 2077").contains(MinimapPreset.BOTTOM_LEFT_OPEN_WORLD))
        assertTrue(MinimapPreset.forGameTitle("League of Legends").contains(MinimapPreset.BOTTOM_RIGHT_MOBA))
        assertTrue(MinimapPreset.forGameTitle("Apex Legends").contains(MinimapPreset.TOP_RIGHT_BR_MAP))
        assertTrue(MinimapPreset.forGameTitle("Forza").contains(MinimapPreset.BOTTOM_CENTER_SPEEDO))
        assertTrue(MinimapPreset.forGameTitle("Unknown").isNotEmpty())
    }

    // ── Camera FOV + comfort-zone placement solver ──────────────────────────

    @Test
    fun fov_exposesAuraBinocularFovAndComfortBand() {
        assertEquals(61.4f, ComfortZonePlacementSolver.AURA_HORIZONTAL_FOV_DEGREES, 0.0001f)
        assertEquals(40.7f, ComfortZonePlacementSolver.AURA_VERTICAL_FOV_DEGREES, 0.0001f)
        assertEquals(22.104f, ComfortZonePlacementSolver.comfortHalfYawDegrees, 0.001f)
        assertEquals(13.431f, ComfortZonePlacementSolver.comfortHalfPitchDegrees, 0.001f)
    }

    @Test
    fun placement_topLeftCropLandsLeftAndAboveCenter() {
        val placement = ComfortZonePlacementSolver.solve(MinimapPreset.TOP_LEFT_FPS_RADAR.defaultCrop)
        assertTrue(placement.yawDegrees < -10f)
        assertTrue(placement.pitchDegrees > 5f)
        assertTrue(placement.withinComfortCone)
        assertTrue(placement.withinFov)
        assertTrue(placement.widthMeters > 0.2f)
        assertTrue(placement.heightMeters > 0.2f)
    }

    @Test
    fun placement_bottomLeftCropLandsLeftAndBelowCenter() {
        val placement = ComfortZonePlacementSolver.solve(MinimapPreset.BOTTOM_LEFT_OPEN_WORLD.defaultCrop)
        assertTrue(placement.yawDegrees < -10f)
        assertTrue(placement.pitchDegrees < -5f)
        assertTrue(placement.withinComfortCone)
    }

    @Test
    fun placement_bottomRightCropLandsRightAndBelowCenter() {
        val placement = ComfortZonePlacementSolver.solve(MinimapPreset.BOTTOM_RIGHT_MOBA.defaultCrop)
        assertTrue(placement.yawDegrees > 10f)
        assertTrue(placement.pitchDegrees < -5f)
        assertTrue(placement.withinComfortCone)
    }

    @Test
    fun placement_topRightCropLandsRightAndAboveCenter() {
        val placement = ComfortZonePlacementSolver.solve(MinimapPreset.TOP_RIGHT_BR_MAP.defaultCrop)
        assertTrue(placement.yawDegrees > 10f)
        assertTrue(placement.pitchDegrees > 5f)
        assertTrue(placement.withinComfortCone)
    }

    @Test
    fun placement_bottomCenterSpeedoCropStaysOnCenterAxis() {
        val placement = ComfortZonePlacementSolver.solve(MinimapPreset.BOTTOM_CENTER_SPEEDO.defaultCrop)
        assertEquals(0f, placement.yawDegrees, 0.001f)
        assertTrue(placement.pitchDegrees < -8f)
        assertTrue(placement.withinComfortCone)
    }

    @Test
    fun placement_centerCropSitsOnOpticalAxis() {
        val centered = NormalizedCropRect(0.25f, 0.25f, 0.75f, 0.75f)
        val placement = ComfortZonePlacementSolver.solve(centered)
        assertEquals(0f, placement.yawDegrees, 0.0001f)
        assertEquals(0f, placement.pitchDegrees, 0.0001f)
        assertTrue(placement.withinComfortCone)
    }

    @Test
    fun placement_gazeZoomEnlargesPanelAngularAndMetricSize() {
        val crop = MinimapPreset.TOP_LEFT_FPS_RADAR.defaultCrop
        val base = ComfortZonePlacementSolver.solve(crop, magnification = 1f)
        val zoomed = ComfortZonePlacementSolver.solve(crop, magnification = 1.35f)
        assertEquals(base.angularHeightDegrees * 1.35f, zoomed.angularHeightDegrees, 0.01f)
        assertEquals(base.angularWidthDegrees * 1.35f, zoomed.angularWidthDegrees, 0.01f)
        assertTrue(zoomed.widthMeters > base.widthMeters)
        assertTrue(zoomed.heightMeters > base.heightMeters)
        assertEquals(base.yawDegrees, zoomed.yawDegrees, 0.0001f)
        assertEquals(base.pitchDegrees, zoomed.pitchDegrees, 0.0001f)
    }

    @Test
    fun placement_distanceScalesMetersNotAngles() {
        val crop = MinimapPreset.BOTTOM_LEFT_OPEN_WORLD.defaultCrop
        val near = ComfortZonePlacementSolver.solve(crop, distanceMeters = 1.0f)
        val far = ComfortZonePlacementSolver.solve(crop, distanceMeters = 2.5f)
        assertEquals(near.angularWidthDegrees, far.angularWidthDegrees, 0.0001f)
        assertEquals(near.angularHeightDegrees, far.angularHeightDegrees, 0.0001f)
        assertEquals(2.5f, far.widthMeters / near.widthMeters, 0.001f)
        assertEquals(2.5f, far.heightMeters / near.heightMeters, 0.001f)
    }

    @Test
    fun placement_clampsNonFiniteAndExtremeTuning() {
        val crop = NormalizedCropRect(0.4f, 0.4f, 0.6f, 0.6f)
        val clamped = ComfortZonePlacementSolver.solve(
            crop,
            magnification = 999f,
            baseAngularHeightDegrees = 999f,
            distanceMeters = Float.NaN,
        )
        assertEquals(ComfortZonePlacementSolver.DEFAULT_DISTANCE_METERS, clamped.distanceMeters, 0.0001f)
        assertTrue(clamped.angularHeightDegrees <= ComfortZonePlacementSolver.MAX_ANGULAR_HEIGHT_DEGREES)
        assertTrue(clamped.angularWidthDegrees <= ComfortZonePlacementSolver.MAX_ANGULAR_WIDTH_DEGREES)
        assertTrue(clamped.withinComfortCone)

        val tooClose = ComfortZonePlacementSolver.solve(crop, distanceMeters = 0.01f)
        assertEquals(ComfortZonePlacementSolver.MIN_DISTANCE_METERS, tooClose.distanceMeters, 0.0001f)
        val tooFar = ComfortZonePlacementSolver.solve(crop, distanceMeters = 99f)
        assertEquals(ComfortZonePlacementSolver.MAX_DISTANCE_METERS, tooFar.distanceMeters, 0.0001f)
    }

    @Test
    fun placement_widerAspectSurfaceProducesWiderPanel() {
        val crop = MinimapPreset.BOTTOM_LEFT_OPEN_WORLD.defaultCrop
        val on16By9 = ComfortZonePlacementSolver.solve(crop, 1920, 1080)
        val on21By9 = ComfortZonePlacementSolver.solve(crop, 2560, 1080)
        assertEquals(on16By9.angularHeightDegrees, on21By9.angularHeightDegrees, 0.0001f)
        assertTrue(on21By9.angularWidthDegrees > on16By9.angularWidthDegrees)
    }

    @Test
    fun placement_containsGazeWithPadding() {
        val placement = ComfortZonePlacementSolver.solve(MinimapPreset.TOP_LEFT_FPS_RADAR.defaultCrop)
        assertTrue(placement.containsGaze(placement.yawDegrees, placement.pitchDegrees))
        val edgeYaw = placement.yawDegrees - placement.angularWidthDegrees * 0.5f - 0.5f
        assertTrue(placement.containsGaze(edgeYaw, placement.pitchDegrees))
        assertFalse(
            placement.containsGaze(
                placement.yawDegrees - placement.angularWidthDegrees * 0.5f - 3f,
                placement.pitchDegrees,
            ),
        )
        assertTrue(placement.centerAngularDistanceDegrees > 0f)
    }

    @Test
    fun gaze_uvMapsToYawAndPitchWithinAuraFov() {
        assertEquals(0f, ComfortZonePlacementSolver.gazeYawDegrees(0.5f), 0.0001f)
        assertEquals(0f, ComfortZonePlacementSolver.gazePitchDegrees(0.5f), 0.0001f)
        assertEquals(30.7f, ComfortZonePlacementSolver.gazeYawDegrees(1f), 0.001f)
        assertEquals(-30.7f, ComfortZonePlacementSolver.gazeYawDegrees(0f), 0.001f)
        assertEquals(20.35f, ComfortZonePlacementSolver.gazePitchDegrees(0f), 0.001f)
        assertEquals(-20.35f, ComfortZonePlacementSolver.gazePitchDegrees(1f), 0.001f)
    }

    // ── Gaze guard + resolver ───────────────────────────────────────────────

    @Test
    fun gaze_crosshairGuardActiveAtCenterOnly() {
        assertTrue(GazeZoomResolver.isCrosshairGuardActive(0.5f, 0.5f))
        assertTrue(GazeZoomResolver.isCrosshairGuardActive(0.52f, 0.48f))
        assertFalse(GazeZoomResolver.isCrosshairGuardActive(0.9f, 0.9f))
        assertFalse(GazeZoomResolver.isCrosshairGuardActive(0.1f, 0.1f))
    }

    @Test
    fun gaze_resolverReturnsNullWhenGuardActiveEvenOverPanel() {
        val centeredWidget = ActiveMinimapWidget(
            config = MinimapCropWidget.fromPreset(MinimapPreset.CUSTOM, "center"),
            sourcePixelRect = SourcePixelRect(0, 0, 10, 10),
            maskGeometry = computeMaskGeometry(MinimapMaskShape.ROUNDED_RECT),
            placement = ComfortZonePlacementSolver.solve(MinimapCropRectCenter),
            currentMagnification = 1f,
            currentOpacity = 0.6f,
            gazeBlend = 0f,
            gazeEngaged = false,
        )
        assertNull(GazeZoomResolver.resolveTarget(0.5f, 0.5f, listOf(centeredWidget)))
        assertNotNull(GazeZoomResolver.resolveTarget(0.56f, 0.44f, listOf(centeredWidget)))
    }

    private val MinimapCropRectCenter: NormalizedCropRect
        get() = NormalizedCropRect(0.35f, 0.35f, 0.65f, 0.65f)

    // ── Widget normalization ────────────────────────────────────────────────

    @Test
    fun widget_normalizedClampsMagnificationOpacityAndCutout() {
        val raw = MinimapCropWidget(
            id = "  radar  ",
            preset = MinimapPreset.TOP_LEFT_FPS_RADAR,
            baseMagnification = 9f,
            gazeMagnification = 0.1f,
            baseOpacity = -2f,
            gazeOpacity = 4f,
            darkCutoutThreshold = 5f,
            cutoutSoftness = -1f,
            cornerRadiusFraction = 2f,
            accentArgb = 0x0038BDF8L,
            label = " ",
        ).normalized()
        assertEquals("radar", raw.id)
        assertEquals(MinimapCropWidget.MAX_MAGNIFICATION, raw.baseMagnification, 0.0001f)
        assertTrue(raw.gazeMagnification >= raw.baseMagnification)
        assertEquals(MinimapCropWidget.MIN_OPACITY, raw.baseOpacity, 0.0001f)
        assertEquals(1f, raw.gazeOpacity, 0.0001f)
        assertEquals(0.95f, raw.darkCutoutThreshold, 0.0001f)
        assertEquals(0.001f, raw.cutoutSoftness, 0.0001f)
        assertTrue(raw.cornerRadiusFraction <= 0.5f)
        assertEquals(0xFF38BDF8L, raw.accentArgb)
        assertEquals("FPS Radar", raw.label)
    }

    @Test
    fun widget_fromPresetCarriesShapeAccentAndAngularHeight() {
        val widget = MinimapCropWidget.fromPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        assertEquals(MinimapPreset.TOP_LEFT_FPS_RADAR.defaultCrop, widget.crop)
        assertEquals(MinimapMaskShape.CIRCULAR, widget.maskShape)
        assertEquals(MinimapPreset.TOP_LEFT_FPS_RADAR.accentArgb, widget.accentArgb)
        assertEquals(MinimapPreset.TOP_LEFT_FPS_RADAR.defaultAngularHeightDegrees, widget.baseAngularHeightDegrees, 0.0001f)
        assertEquals(MinimapCropWidget.GAZE_MAGNIFICATION, widget.gazeMagnification, 0.0001f)
    }

    // ── Engine: configuration ───────────────────────────────────────────────

    @Test
    fun engine_initialStateIsEmptyAndEnabled() {
        val h = Harness()
        val s = h.state
        assertTrue(s.enabled)
        assertFalse(s.hasActiveWidgets)
        assertEquals(0, s.widgetCount)
        assertFalse(s.isAtCapacity)
        assertFalse(s.isHudVisible)
        assertNull(s.focusedWidgetId)
        assertNull(s.lastGazeU)
        assertEquals(1920, s.surfaceWidth)
        assertEquals(1080, s.surfaceHeight)
        assertEquals(0f, s.gazeBlend, 0.0001f)
        assertFalse(s.gazeGuardActive)
    }

    @Test
    fun engine_addPresetProjectsActiveWidgetWithPixelRectAndMask() {
        val h = Harness()
        assertTrue(h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR))
        val s = h.state
        assertEquals(1, s.widgetCount)
        assertTrue(s.isHudVisible)
        val widget = s.widget(MinimapPreset.TOP_LEFT_FPS_RADAR.wire)
        assertNotNull(widget)
        widget!!
        assertEquals(MinimapPreset.TOP_LEFT_FPS_RADAR, widget.preset)
        assertEquals(widget.crop.computeSourcePixelRect(1920, 1080), widget.sourcePixelRect)
        assertEquals(MinimapMaskShape.CIRCULAR, widget.maskGeometry.shape)
        assertEquals(32, widget.maskGeometry.vertexCount)
        assertEquals(1f, widget.currentMagnification, 0.0001f)
        assertEquals(widget.config.baseOpacity, widget.currentOpacity, 0.0001f)
        assertFalse(widget.gazeEngaged)
        assertTrue(widget.placement.withinComfortCone)
        assertEquals(50_000L, s.lastUpdatedAtMillis)
    }

    @Test
    fun engine_rejectsDuplicateBlankAndOverCapacityWidgets() {
        val h = Harness()
        assertFalse(h.engine.addWidget(MinimapCropWidget(id = "   ")))
        assertTrue(h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR))
        assertFalse(h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR))
        assertTrue(h.engine.addPreset(MinimapPreset.BOTTOM_LEFT_OPEN_WORLD))
        assertTrue(h.engine.addPreset(MinimapPreset.BOTTOM_RIGHT_MOBA))
        assertTrue(h.engine.addPreset(MinimapPreset.TOP_RIGHT_BR_MAP))
        assertTrue(h.state.isAtCapacity)
        assertEquals(4, h.state.widgetCount)
        assertFalse(h.engine.addPreset(MinimapPreset.BOTTOM_CENTER_SPEEDO))
        assertEquals(4, h.state.widgetCount)
    }

    @Test
    fun engine_configurePresetsRespectsCapacityAndDeduplicates() {
        val h = Harness()
        val added = h.engine.configurePresets(
            listOf(
                MinimapPreset.TOP_LEFT_FPS_RADAR,
                MinimapPreset.TOP_LEFT_FPS_RADAR,
                MinimapPreset.BOTTOM_CENTER_SPEEDO,
                MinimapPreset.BOTTOM_RIGHT_MOBA,
                MinimapPreset.TOP_RIGHT_BR_MAP,
                MinimapPreset.BOTTOM_LEFT_OPEN_WORLD,
            ),
        )
        assertEquals(4, added)
        assertEquals(4, h.state.widgetCount)
        assertNotNull(h.state.widgetForPreset(MinimapPreset.BOTTOM_CENTER_SPEEDO))
        assertNull(h.state.widgetForPreset(MinimapPreset.BOTTOM_LEFT_OPEN_WORLD))

        val second = h.engine.configurePresets(listOf(MinimapPreset.CUSTOM))
        assertEquals(1, second)
        assertEquals(1, h.state.widgetCount)
        assertEquals(MinimapPreset.CUSTOM, h.state.activeWidgets.first().preset)
    }

    @Test
    fun engine_initialWidgetsPopulateStateUpToCapacity() {
        val widgets = MinimapPreset.entries.map { MinimapCropWidget.fromPreset(it) }
        val engine = TacticalMinimapEngine(initialWidgets = widgets)
        assertEquals(4, engine.state.value.widgetCount)
        val ids = engine.state.value.activeWidgets.map { it.id }
        assertEquals(MinimapPreset.entries.take(4).map { it.wire }, ids)
    }

    @Test
    fun engine_setWidgetCropUpdatesPixelRectAndPlacement() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.CUSTOM, "custom")
        val newCrop = NormalizedCropRect(0.5f, 0.5f, 0.75f, 0.75f)
        assertTrue(h.engine.setWidgetCrop("custom", newCrop))
        val widget = h.state.widget("custom")!!
        assertEquals(newCrop, widget.crop)
        assertEquals(SourcePixelRect(960, 540, 480, 270), widget.sourcePixelRect)
        assertTrue(widget.placement.yawDegrees > 0f)
        assertTrue(widget.placement.pitchDegrees < 0f)
        assertFalse(h.engine.setWidgetCrop("missing", newCrop))
    }

    @Test
    fun engine_setWidgetMaskShapeUpdatesGeometryWithShapeDefaultRadius() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        val id = MinimapPreset.TOP_LEFT_FPS_RADAR.wire
        assertTrue(h.engine.setWidgetMaskShape(id, MinimapMaskShape.OCTAGONAL))
        val widget = h.state.widget(id)!!
        assertEquals(MinimapMaskShape.OCTAGONAL, widget.maskGeometry.shape)
        assertEquals(8, widget.maskGeometry.vertexCount)
        assertEquals(0.29f, widget.config.cornerRadiusFraction, 0.0001f)
        assertFalse(h.engine.setWidgetMaskShape("nope", MinimapMaskShape.CIRCULAR))
    }

    @Test
    fun engine_cutoutThresholdAndEnabledPropagateToWidget() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.BOTTOM_RIGHT_MOBA)
        val id = MinimapPreset.BOTTOM_RIGHT_MOBA.wire
        assertTrue(h.engine.setDarkCutoutThreshold(id, 0.3f))
        val widget = h.state.widget(id)!!
        assertEquals(0.3f, widget.darkCutoutThreshold, 0.0001f)
        assertEquals(0.3f, widget.maskGeometry.cutoutThreshold, 0.0001f)
        assertTrue(h.engine.setWidgetEnabled(id, false))
        assertEquals(0, h.state.widgetCount)
        assertTrue(h.engine.setWidgetEnabled(id, true))
        assertEquals(1, h.state.widgetCount)
        assertFalse(h.engine.setWidgetEnabled("missing", false))
    }

    @Test
    fun engine_removeWidgetAndClearRestoreEmptyState() {
        val h = Harness()
        h.engine.configurePresets(
            listOf(MinimapPreset.TOP_LEFT_FPS_RADAR, MinimapPreset.BOTTOM_RIGHT_MOBA),
        )
        assertTrue(h.engine.removeWidget(MinimapPreset.TOP_LEFT_FPS_RADAR.wire))
        assertEquals(1, h.state.widgetCount)
        assertNull(h.state.widget(MinimapPreset.TOP_LEFT_FPS_RADAR.wire))
        assertFalse(h.engine.removeWidget("missing"))
        h.engine.clearWidgets()
        assertEquals(0, h.state.widgetCount)
        assertNull(h.state.lastGazeU)
        assertFalse(h.state.hasActiveWidgets)
    }

    @Test
    fun engine_setSurfaceSizeReprojectsPixelRects() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.BOTTOM_CENTER_SPEEDO)
        val before = h.state.activeWidgets.first().sourcePixelRect
        h.engine.setSurfaceSize(2560, 1080)
        val s = h.state
        assertEquals(2560, s.surfaceWidth)
        assertEquals(1080, s.surfaceHeight)
        val after = s.activeWidgets.first().sourcePixelRect
        assertTrue(after.width > before.width)
        assertEquals(
            MinimapPreset.BOTTOM_CENTER_SPEEDO.defaultCrop.computeSourcePixelRect(2560, 1080),
            after,
        )
        h.engine.setSurfaceSize(0, -10)
        assertEquals(1, h.state.surfaceWidth)
        assertEquals(1, h.state.surfaceHeight)
    }

    @Test
    fun engine_updateWidgetRenamePreservesGazeBlend() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR, "radar")
        val (u, v) = GazeZoomResolver.gazeUvForWidget(h.state.widget("radar")!!)
        h.engine.snapGaze(u, v)
        assertEquals(1f, h.state.widget("radar")!!.gazeBlend, 0.0001f)
        assertTrue(h.engine.updateWidget("radar") { it.copy(id = "radar-renamed") })
        val renamed = h.state.widget("radar-renamed")!!
        assertEquals(1f, renamed.gazeBlend, 0.0001f)
        assertNull(h.state.widget("radar"))
        assertFalse(h.engine.updateWidget("radar") { it.copy(id = "x") })
        assertFalse(h.engine.updateWidget("radar-renamed") { it.copy(id = "   ") })
    }

    // ── Engine: gaze zoom + crosshair guard ─────────────────────────────────

    @Test
    fun engine_glanceAtWidgetSnapsToGazeMagnificationAndOpacity() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        val id = MinimapPreset.TOP_LEFT_FPS_RADAR.wire
        val state = h.engine.glanceAtWidget(id)
        val widget = state.widget(id)!!
        assertEquals(1.35f, widget.currentMagnification, 0.0001f)
        assertEquals(widget.config.gazeOpacity, widget.currentOpacity, 0.0001f)
        assertEquals(1f, widget.gazeBlend, 0.0001f)
        assertTrue(widget.gazeEngaged)
        assertEquals(id, state.focusedWidgetId)
        assertEquals(1f, state.gazeBlend, 0.0001f)
        assertFalse(state.gazeGuardActive)
        assertEquals(widget.panelWidthMeters, widget.placement.widthMeters, 0.0001f)
    }

    @Test
    fun engine_glanceAtWidgetUnknownIdIsNoOp() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        val before = h.state
        val after = h.engine.glanceAtWidget("does-not-exist")
        assertTrue(before === after)
        assertEquals(0f, h.state.gazeBlend, 0.0001f)
    }

    @Test
    fun engine_lookingAtCrosshairActivatesGuardAndReleasesZoom() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        val id = MinimapPreset.TOP_LEFT_FPS_RADAR.wire
        h.engine.glanceAtWidget(id)
        val released = h.engine.glanceAtCrosshair()
        assertTrue(released.gazeGuardActive)
        assertNull(released.focusedWidgetId)
        assertTrue(released.widget(id)!!.currentMagnification < 1.35f)
        assertTrue(released.widget(id)!!.currentMagnification > 1f)
    }

    @Test
    fun engine_gazeZoomReturnsToBaseAfterSustainedCrosshairLook() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.BOTTOM_RIGHT_MOBA)
        val id = MinimapPreset.BOTTOM_RIGHT_MOBA.wire
        h.engine.glanceAtWidget(id)
        repeat(120) { h.engine.glanceAtCrosshair(1f / 60f) }
        val widget = h.state.widget(id)!!
        assertEquals(1f, widget.currentMagnification, 0.002f)
        assertEquals(widget.config.baseOpacity, widget.currentOpacity, 0.002f)
        assertEquals(0f, widget.gazeBlend, 0.002f)
        assertFalse(widget.gazeEngaged)
        assertTrue(h.state.zoomedWidgets.isEmpty())
    }

    @Test
    fun engine_zoomInRampsFasterThanZoomOut() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        val id = MinimapPreset.TOP_LEFT_FPS_RADAR.wire
        val widget = h.state.widget(id)!!
        val (u, v) = GazeZoomResolver.gazeUvForWidget(widget)
        val firstIn = h.engine.updateGaze(u, v, 1f / 60f).widget(id)!!.gazeBlend
        assertTrue(firstIn > 0.1f && firstIn < 0.3f)
        repeat(90) { h.engine.updateGaze(u, v, 1f / 60f) }
        assertEquals(1f, h.state.widget(id)!!.gazeBlend, 0.002f)
        val firstOut = h.engine.glanceAtCrosshair(1f / 60f).widget(id)!!.gazeBlend
        assertTrue(firstOut < 1f)
        assertTrue((1f - firstOut) < firstIn)
    }

    @Test
    fun engine_updateGazeTargetsCorrectWidgetAmongFour() {
        val h = Harness()
        h.engine.configurePresets(
            listOf(
                MinimapPreset.TOP_LEFT_FPS_RADAR,
                MinimapPreset.BOTTOM_LEFT_OPEN_WORLD,
                MinimapPreset.BOTTOM_RIGHT_MOBA,
                MinimapPreset.TOP_RIGHT_BR_MAP,
            ),
        )
        val target = h.state.widget(MinimapPreset.BOTTOM_RIGHT_MOBA.wire)!!
        val (u, v) = GazeZoomResolver.gazeUvForWidget(target)
        val state = h.engine.snapGaze(u, v)
        assertEquals(MinimapPreset.BOTTOM_RIGHT_MOBA.wire, state.focusedWidgetId)
        assertEquals(1f, state.widget(MinimapPreset.BOTTOM_RIGHT_MOBA.wire)!!.gazeBlend, 0.0001f)
        assertEquals(0f, state.widget(MinimapPreset.TOP_LEFT_FPS_RADAR.wire)!!.gazeBlend, 0.0001f)
        assertEquals(1, state.zoomedWidgets.size)
        assertEquals(target.id, state.focusedWidget?.id)
    }

    @Test
    fun engine_gazeBetweenPanelsEngagesNothing() {
        val h = Harness()
        h.engine.configurePresets(listOf(MinimapPreset.TOP_LEFT_FPS_RADAR, MinimapPreset.BOTTOM_RIGHT_MOBA))
        val state = h.engine.snapGaze(0.4f, 0.4f)
        assertNull(state.focusedWidgetId)
        assertEquals(0f, state.gazeBlend, 0.0001f)
        assertTrue(state.zoomedWidgets.isEmpty())
        assertFalse(state.gazeGuardActive)
    }

    @Test
    fun engine_disabledHidesWidgetsAndDoesNotZoom() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        val id = MinimapPreset.TOP_LEFT_FPS_RADAR.wire
        val (u, v) = GazeZoomResolver.gazeUvForWidget(h.state.widget(id)!!)
        h.engine.setEnabled(false)
        assertFalse(h.state.enabled)
        assertEquals(0, h.state.widgetCount)
        assertFalse(h.state.isHudVisible)
        val state = h.engine.snapGaze(u, v)
        assertEquals(0f, state.gazeBlend, 0.0001f)
        assertNull(state.focusedWidgetId)
        h.engine.setEnabled(true)
        assertEquals(1, h.state.widgetCount)
        assertTrue(h.state.isHudVisible)
    }

    @Test
    fun engine_disabledWidgetIsSkippedByGazeResolver() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.TOP_LEFT_FPS_RADAR)
        val id = MinimapPreset.TOP_LEFT_FPS_RADAR.wire
        val (u, v) = GazeZoomResolver.gazeUvForWidget(h.state.widget(id)!!)
        h.engine.setWidgetEnabled(id, false)
        val state = h.engine.snapGaze(u, v)
        assertEquals(0, state.widgetCount)
        assertNull(state.focusedWidgetId)
    }

    @Test
    fun engine_nonSnapshotGazeGlanceAtWidgetSmooths() {
        val h = Harness()
        h.engine.addPreset(MinimapPreset.BOTTOM_LEFT_OPEN_WORLD)
        val id = MinimapPreset.BOTTOM_LEFT_OPEN_WORLD.wire
        val first = h.engine.glanceAtWidget(id, snap = false)
        val widget = first.widget(id)!!
        assertTrue(widget.currentMagnification > 1f)
        assertTrue(widget.currentMagnification < 1.35f)
        assertTrue(widget.currentOpacity > widget.config.baseOpacity)
        assertTrue(widget.currentOpacity < widget.config.gazeOpacity)
        assertEquals(id, first.focusedWidgetId)
    }

    @Test
    fun engine_lerpHelperInterpolatesAndClamps() {
        assertEquals(1f, TacticalMinimapEngine.lerp(1f, 1.35f, 0f), 0.0001f)
        assertEquals(1.35f, TacticalMinimapEngine.lerp(1f, 1.35f, 1f), 0.0001f)
        assertEquals(1.175f, TacticalMinimapEngine.lerp(1f, 1.35f, 0.5f), 0.0001f)
        assertEquals(1f, TacticalMinimapEngine.lerp(1f, 1.35f, -5f), 0.0001f)
        assertEquals(1.35f, TacticalMinimapEngine.lerp(1f, 1.35f, 5f), 0.0001f)
    }

    @Test
    fun engine_gazeUvForWidgetRoundTripsToFocusedWidget() {
        val h = Harness()
        h.engine.configurePresets(
            listOf(
                MinimapPreset.TOP_LEFT_FPS_RADAR,
                MinimapPreset.BOTTOM_LEFT_OPEN_WORLD,
                MinimapPreset.BOTTOM_RIGHT_MOBA,
                MinimapPreset.TOP_RIGHT_BR_MAP,
            ),
        )
        for (widget in h.state.activeWidgets) {
            val (u, v) = GazeZoomResolver.gazeUvForWidget(widget)
            val state = h.engine.snapGaze(u, v)
            assertEquals(widget.id, state.focusedWidgetId)
            assertEquals(1.35f, state.widget(widget.id)!!.currentMagnification, 0.0001f)
        }
    }
}
