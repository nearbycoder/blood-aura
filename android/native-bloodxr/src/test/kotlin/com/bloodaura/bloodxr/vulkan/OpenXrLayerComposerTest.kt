package com.bloodaura.bloodxr.vulkan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenXrLayerComposerTest {

    private fun validLayer(
        id: Int,
        type: CompositorLayerType = CompositorLayerType.QUAD_APP_PANEL,
        focused: Boolean = false,
        depthM: Float = 1.5f,
        widthM: Float = 0.5f,
        heightM: Float = 0.5f,
        radiusM: Float = 1.0f,
        centralAngleRad: Float = 1.0f,
        aspectRatio: Float = 1.0f,
        textureWidth: Int = 1024,
        textureHeight: Int = 1024,
        luminanceNits: Float = 100f,
        opacity: Float = 1f,
        tint: LinearColor = LinearColor.PREMULTIPLIED_WHITE,
        clearColor: LinearColor = LinearColor.ADDITIVE_TRANSPARENT_CLEAR,
        blendMode: CompositorBlendMode = CompositorBlendMode.ADDITIVE,
        premultipliedAlpha: Boolean = true,
        visible: Boolean = true,
    ): CompositorLayer {
        val pose = when (type) {
            CompositorLayerType.CYLINDER_IMAX -> CompositorLayerPose(
                depthM = depthM,
                radiusM = radiusM,
                centralAngleRad = centralAngleRad,
                aspectRatio = aspectRatio,
            )
            CompositorLayerType.PROJECTION_3D -> CompositorLayerPose(depthM = depthM)
            CompositorLayerType.QUAD_APP_PANEL,
            CompositorLayerType.HUD_HEAD_LOCKED,
            -> CompositorLayerPose(depthM = depthM, widthM = widthM, heightM = heightM)
        }
        return CompositorLayer(
            id = id,
            type = type,
            focused = focused,
            blendMode = blendMode,
            premultipliedAlpha = premultipliedAlpha,
            tint = tint,
            clearColor = clearColor,
            pose = pose,
            textureWidth = textureWidth,
            textureHeight = textureHeight,
            luminanceNits = luminanceNits,
            opacity = opacity,
            visible = visible,
        )
    }

    // ---------------------------------------------------------------------
    // Constants, ladder normalization and additive color floor
    // ---------------------------------------------------------------------

    @Test
    fun constants_matchAuraPanelGeometryAndLayerCap() {
        assertEquals(16, MAX_LAYERS)
        assertEquals(16, MAX_COMPOSITOR_LAYERS)
        assertEquals(64, MAX_REGISTERED_COMPOSITOR_LAYERS)
        assertEquals(1920, AURA_EYE_WIDTH_PX)
        assertEquals(1200, AURA_EYE_HEIGHT_PX)
        assertEquals(32.0f, AURA_PIXELS_PER_DEGREE, 0f)
        assertEquals(60.0f, AURA_PANEL_WIDTH_DEG, 1e-5f)
        assertEquals(37.5f, AURA_PANEL_HEIGHT_DEG, 1e-5f)
        assertEquals(AURA_EYE_WIDTH_PX, (AURA_PANEL_WIDTH_DEG * AURA_PIXELS_PER_DEGREE).toInt())
        assertEquals(AURA_EYE_HEIGHT_PX, (AURA_PANEL_HEIGHT_DEG * AURA_PIXELS_PER_DEGREE).toInt())
    }

    @Test
    fun dimmingLadder_hasSixLevelsFromFullClearToCinemaBlackout() {
        assertEquals(0, normalizeDimmingLevel(0))
        assertEquals(5, normalizeDimmingLevel(5))
        assertEquals(5, normalizeDimmingLevel(6))
        assertEquals(5, normalizeDimmingLevel(99))
        assertEquals(0, normalizeDimmingLevel(-3))
        assertEquals(listOf(1.0f, 0.9f, 0.8f, 0.7f, 0.6f, 0.5f), ELECTROCHROMIC_DIMMING_LUMINANCE_SCALE)
        assertEquals(6, ELECTROCHROMIC_DIMMING_LUMINANCE_SCALE.size)
        for (level in 0..5) {
            assertEquals(ELECTROCHROMIC_DIMMING_LUMINANCE_SCALE[level], dimmingLuminanceScale(level), 0f)
            assertEquals(
                600f * ELECTROCHROMIC_DIMMING_LUMINANCE_SCALE[level],
                luminanceBudgetNits(level),
                1e-4f,
            )
        }
        assertEquals(600f, luminanceBudgetNits(0), 0f)
        assertEquals(300f, luminanceBudgetNits(5), 0f)
        assertEquals(300f, luminanceBudgetNits(42), 0f)
    }

    @Test
    fun refreshLadder_normalizesAllRatesTo72_90_120() {
        assertEquals(120, normalizeCompositorRefreshHz(144))
        assertEquals(120, normalizeCompositorRefreshHz(120))
        assertEquals(120, normalizeCompositorRefreshHz(105))
        assertEquals(90, normalizeCompositorRefreshHz(104))
        assertEquals(90, normalizeCompositorRefreshHz(90))
        assertEquals(90, normalizeCompositorRefreshHz(80))
        assertEquals(72, normalizeCompositorRefreshHz(79))
        assertEquals(72, normalizeCompositorRefreshHz(72))
        assertEquals(72, normalizeCompositorRefreshHz(1))
        assertEquals(listOf(72, 90, 120), SUPPORTED_COMPOSITOR_REFRESH_RATES_HZ)
        assertTrue(isSupportedCompositorRefreshHz(72))
        assertTrue(isSupportedCompositorRefreshHz(90))
        assertTrue(isSupportedCompositorRefreshHz(120))
        assertFalse(isSupportedCompositorRefreshHz(60))
        assertFalse(isSupportedCompositorRefreshHz(144))
    }

    @Test
    fun srgbTransferFunctions_matchIecCurveAndHandleEdgeCases() {
        assertEquals(0f, linearToSrgb(0f), 0f)
        assertEquals(1f, linearToSrgb(1f), 0f)
        assertEquals(0f, linearToSrgb(-1f), 0f)
        assertEquals(0f, linearToSrgb(Float.NaN), 0f)
        assertEquals(1f, linearToSrgb(2f), 0f)
        assertEquals(0f, srgbToLinear(0f), 0f)
        assertEquals(1f, srgbToLinear(1f), 0f)
        assertEquals(0f, srgbToLinear(-1f), 0f)
        assertEquals(0f, srgbToLinear(Float.NaN), 0f)
        val mid = 0.5f
        assertEquals(mid, srgbToLinear(linearToSrgb(mid)), 1e-4f)
        assertEquals(mid, linearToSrgb(srgbToLinear(mid)), 1e-4f)
        assertTrue(linearToSrgb(0.2140f) > 0.49f && linearToSrgb(0.2140f) < 0.51f)
        assertTrue(srgbToLinear(0.7353f) > 0.49f && srgbToLinear(0.7353f) < 0.51f)
    }

    @Test
    fun additiveClearColor_isPureBlackWithinDeltaE() {
        assertTrue(isPureAdditiveBlack(LinearColor(0f, 0f, 0f, 0f)))
        assertTrue(isPureAdditiveBlack(LinearColor(0.0001f, 0f, 0f, 0f)))
        assertFalse(isPureAdditiveBlack(LinearColor(0.05f, 0f, 0f, 0f)))
        assertFalse(isPureAdditiveBlack(LinearColor(0f, 0f, 0f, 0.01f)))
        assertFalse(isPureAdditiveBlack(LinearColor(-0.01f, 0f, 0f, 0f)))
        assertFalse(isPureAdditiveBlack(LinearColor(Float.NaN, 0f, 0f, 0f)))
        assertFalse(isPureAdditiveBlack(LinearColor(0f, Float.POSITIVE_INFINITY, 0f, 0f)))
        assertFalse(isPureAdditiveBlack(LinearColor(0f, 0f, 0f, 0f), maxDeltaE = 0f))
        assertFalse(isPureAdditiveBlack(LinearColor(0f, 0f, 0f, 0f), maxDeltaE = Float.NaN))
    }

    @Test
    fun colorLabConversion_blackAtOriginAndWhiteNearL100() {
        val black = linearRgbToLab(LinearColor(0f, 0f, 0f, 1f))
        assertEquals(0f, black.l, 1e-4f)
        assertEquals(0f, black.a, 1e-4f)
        assertEquals(0f, black.b, 1e-4f)
        assertEquals(0f, deltaE76(black, black), 0f)

        val white = linearRgbToLab(LinearColor(1f, 1f, 1f, 1f))
        assertEquals(100f, white.l, 0.05f)
        assertEquals(0f, white.a, 0.05f)
        assertEquals(0f, white.b, 0.05f)
        assertEquals(0f, srgbDeltaE(LinearColor.PREMULTIPLIED_WHITE, LinearColor.PREMULTIPLIED_WHITE), 0f)
        assertTrue(srgbDeltaE(LinearColor(0f, 0f, 0f, 1f), LinearColor(1f, 1f, 1f, 1f)) > 90f)
    }

    @Test
    fun premultipliedValidation_enforcesRgbAtOrBelowAlpha() {
        assertTrue(isValidPremultipliedColor(LinearColor(1f, 1f, 1f, 1f)))
        assertTrue(isValidPremultipliedColor(LinearColor(0.5f, 0.2f, 0.1f, 0.5f)))
        assertTrue(isValidPremultipliedColor(LinearColor(0f, 0f, 0f, 0f)))
        assertFalse(isValidPremultipliedColor(LinearColor(0.6f, 0.2f, 0.1f, 0.5f)))
        assertFalse(isValidPremultipliedColor(LinearColor(0.1f, 0.6f, 0.1f, 0.5f)))
        assertFalse(isValidPremultipliedColor(LinearColor(0.1f, 0.1f, 0.6f, 0.5f)))
        assertFalse(isValidPremultipliedColor(LinearColor(0.1f, 0.1f, 0.1f, 1.2f)))
        assertFalse(isValidPremultipliedColor(LinearColor(-0.1f, 0f, 0f, 0.5f)))
        assertFalse(isValidPremultipliedColor(LinearColor(Float.NaN, 0f, 0f, 0.5f)))
        assertFalse(isValidPremultipliedColor(LinearColor(0.5f, 0.5f, 0.5f, 0.5f), epsilon = -1f))
    }

    @Test
    fun additiveBlackFloor_requiresTransparentPixelsToBeBlack() {
        assertTrue(satisfiesAdditiveBlackFloor(LinearColor(0f, 0f, 0f, 0f)))
        assertTrue(satisfiesAdditiveBlackFloor(LinearColor(0.2f, 0.1f, 0.05f, 0.5f)))
        assertTrue(satisfiesAdditiveBlackFloor(LinearColor(0f, 0f, 0f, 1f)))
        assertFalse(satisfiesAdditiveBlackFloor(LinearColor(0.05f, 0f, 0f, 0f)))
        assertFalse(satisfiesAdditiveBlackFloor(LinearColor(0f, 0f, 0.2f, 0f)))
        assertFalse(satisfiesAdditiveBlackFloor(LinearColor(-0.1f, 0f, 0f, 0.5f)))
        assertFalse(satisfiesAdditiveBlackFloor(LinearColor(0.5f, 0.5f, 0.5f, 1.5f)))
        assertFalse(satisfiesAdditiveBlackFloor(LinearColor(Float.NaN, 0f, 0f, 0.5f)))
    }

    // ---------------------------------------------------------------------
    // Layer validation
    // ---------------------------------------------------------------------

    @Test
    fun validQuadLayer_passesAllInvariants() {
        val layer = validLayer(1)
        assertTrue(validateCompositorLayer(layer).isEmpty())
        assertEquals(CompositorPriority.PERIPHERAL_PANELS, effectiveCompositorPriority(layer))
    }

    @Test
    fun alphaBlendLayer_isRejectedAtComposition() {
        val layer = validLayer(1, blendMode = CompositorBlendMode.ALPHA_BLEND)
        assertEquals(
            setOf(CompositorViolation.UNSUPPORTED_BLEND_MODE),
            validateCompositorLayer(layer),
        )
        val composer = OpenXrLayerComposer()
        assertTrue(composer.registerLayer(layer))
        val frame = composer.compose()
        assertEquals(0, frame.stats.layerCount)
        assertEquals(1, frame.stats.rejectedCount)
        assertEquals(0, frame.stats.fallbackMergedCount)
        assertTrue(frame.stats.allAdditive)
    }

    @Test
    fun nonPremultipliedDeclaration_isRejected() {
        val layer = validLayer(1, premultipliedAlpha = false)
        assertTrue(
            CompositorViolation.NOT_PREMULTIPLIED_DECLARED in validateCompositorLayer(layer),
        )
        val composer = OpenXrLayerComposer()
        composer.registerLayer(layer)
        assertEquals(1, composer.compose().stats.rejectedCount)
    }

    @Test
    fun nonPremultipliedTint_isRejected() {
        val layer = validLayer(1, tint = LinearColor(0.9f, 0.2f, 0.1f, 0.5f))
        val violations = validateCompositorLayer(layer)
        assertTrue(CompositorViolation.INVALID_PREMULTIPLIED_COLOR in violations)
        assertFalse(CompositorViolation.BLACK_FLOOR_VIOLATION in violations)
    }

    @Test
    fun negativeOrColoredTransparentTint_violatesBlackFloor() {
        val negative = validLayer(1, tint = LinearColor(-0.1f, 0f, 0f, 1f))
        assertTrue(CompositorViolation.INVALID_PREMULTIPLIED_COLOR in validateCompositorLayer(negative))
        assertTrue(CompositorViolation.BLACK_FLOOR_VIOLATION in validateCompositorLayer(negative))

        val coloredTransparent = validLayer(2, tint = LinearColor(0.1f, 0f, 0f, 0f))
        assertTrue(
            CompositorViolation.INVALID_PREMULTIPLIED_COLOR in validateCompositorLayer(coloredTransparent),
        )
        assertTrue(
            CompositorViolation.BLACK_FLOOR_VIOLATION in validateCompositorLayer(coloredTransparent),
        )
    }

    @Test
    fun nonBlackOrNonTransparentClearColor_isRejected() {
        val tintedClear = validLayer(1, clearColor = LinearColor(0.1f, 0f, 0f, 0f))
        assertEquals(
            setOf(CompositorViolation.INVALID_CLEAR_COLOR),
            validateCompositorLayer(tintedClear),
        )
        val opaqueClear = validLayer(2, clearColor = LinearColor(0f, 0f, 0f, 0.2f))
        assertEquals(
            setOf(CompositorViolation.INVALID_CLEAR_COLOR),
            validateCompositorLayer(opaqueClear),
        )
    }

    @Test
    fun zeroOrNegativeTextureDimensions_areRejected() {
        assertTrue(
            CompositorViolation.INVALID_DIMENSIONS in
                validateCompositorLayer(validLayer(1, textureWidth = 0)),
        )
        assertTrue(
            CompositorViolation.INVALID_DIMENSIONS in
                validateCompositorLayer(validLayer(2, textureWidth = -8)),
        )
        assertTrue(
            CompositorViolation.INVALID_DIMENSIONS in
                validateCompositorLayer(validLayer(3, textureHeight = 0)),
        )
        assertTrue(
            CompositorViolation.INVALID_DIMENSIONS in
                validateCompositorLayer(validLayer(4, textureHeight = -1)),
        )
    }

    @Test
    fun invalidPoseValues_areRejected() {
        val nanPosition = validLayer(1).copy(
            pose = CompositorLayerPose(positionX = Float.NaN),
        )
        assertTrue(CompositorViolation.INVALID_POSE in validateCompositorLayer(nanPosition))

        val negativeDepth = validLayer(2, depthM = -0.5f)
        assertTrue(CompositorViolation.INVALID_POSE in validateCompositorLayer(negativeDepth))

        val zeroQuat = validLayer(3).copy(
            pose = CompositorLayerPose(orientationX = 0f, orientationY = 0f, orientationZ = 0f, orientationW = 0f),
        )
        assertTrue(CompositorViolation.INVALID_POSE in validateCompositorLayer(zeroQuat))

        val infiniteWidth = validLayer(4).copy(
            pose = CompositorLayerPose(widthM = Float.POSITIVE_INFINITY),
        )
        assertTrue(CompositorViolation.INVALID_POSE in validateCompositorLayer(infiniteWidth))
    }

    @Test
    fun quadGeometry_requiresPositiveWidthAndHeight() {
        val zeroWidth = validLayer(1, widthM = 0f, heightM = 1f)
        assertEquals(setOf(CompositorViolation.INVALID_GEOMETRY), validateCompositorLayer(zeroWidth))
        val negativeHeight = validLayer(2, widthM = 1f, heightM = -1f)
        assertEquals(setOf(CompositorViolation.INVALID_GEOMETRY), validateCompositorLayer(negativeHeight))
        val zeroHeight = validLayer(3, widthM = 1f, heightM = 0f)
        assertEquals(setOf(CompositorViolation.INVALID_GEOMETRY), validateCompositorLayer(zeroHeight))
    }

    @Test
    fun cylinderGeometry_requiresRadiusAngleAndAspect() {
        val valid = validLayer(1, type = CompositorLayerType.CYLINDER_IMAX, radiusM = 2f, centralAngleRad = 1.2f)
        assertTrue(validateCompositorLayer(valid).isEmpty())

        val zeroRadius = validLayer(2, type = CompositorLayerType.CYLINDER_IMAX, radiusM = 0f)
        assertEquals(setOf(CompositorViolation.INVALID_GEOMETRY), validateCompositorLayer(zeroRadius))

        val zeroAngle = validLayer(3, type = CompositorLayerType.CYLINDER_IMAX, centralAngleRad = 0f)
        assertEquals(setOf(CompositorViolation.INVALID_GEOMETRY), validateCompositorLayer(zeroAngle))

        val overFullTurn = validLayer(4, type = CompositorLayerType.CYLINDER_IMAX, centralAngleRad = 7f)
        assertEquals(setOf(CompositorViolation.INVALID_GEOMETRY), validateCompositorLayer(overFullTurn))

        val zeroAspect = validLayer(5, type = CompositorLayerType.CYLINDER_IMAX, aspectRatio = 0f)
        assertEquals(setOf(CompositorViolation.INVALID_GEOMETRY), validateCompositorLayer(zeroAspect))
    }

    @Test
    fun projectionLayer_doesNotNeedQuadOrCylinderGeometry() {
        val projection = validLayer(1, type = CompositorLayerType.PROJECTION_3D).copy(
            pose = CompositorLayerPose(widthM = 0f, heightM = 0f, radiusM = 0f, centralAngleRad = 0f),
        )
        assertTrue(validateCompositorLayer(projection).isEmpty())

        val hud = validLayer(2, type = CompositorLayerType.HUD_HEAD_LOCKED, widthM = 0.4f, heightM = 0.2f)
        assertTrue(validateCompositorLayer(hud).isEmpty())
    }

    @Test
    fun invalidOpacityAndLuminance_areRejected() {
        assertTrue(
            CompositorViolation.INVALID_OPACITY in validateCompositorLayer(validLayer(1, opacity = 1.2f)),
        )
        assertTrue(
            CompositorViolation.INVALID_OPACITY in validateCompositorLayer(validLayer(2, opacity = -0.1f)),
        )
        assertTrue(
            CompositorViolation.INVALID_OPACITY in validateCompositorLayer(validLayer(3, opacity = Float.NaN)),
        )
        assertTrue(
            CompositorViolation.INVALID_LUMINANCE in
                validateCompositorLayer(validLayer(4, luminanceNits = -1f)),
        )
        assertTrue(
            CompositorViolation.INVALID_LUMINANCE in
                validateCompositorLayer(validLayer(5, luminanceNits = Float.NaN)),
        )
        assertTrue(
            CompositorViolation.INVALID_LUMINANCE in
                validateCompositorLayer(validLayer(6, luminanceNits = Float.POSITIVE_INFINITY)),
        )
        // Opacity 0 and luminance 0 are valid (never negative).
        assertTrue(validateCompositorLayer(validLayer(7, opacity = 0f, luminanceNits = 0f)).isEmpty())
    }

    @Test
    fun invisibleLayer_isNeitherSubmittedNorRejected() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, visible = false))
        composer.registerLayer(validLayer(2, visible = true))
        val frame = composer.compose()
        assertEquals(1, frame.stats.layerCount)
        assertEquals(1, frame.stats.invisibleCount)
        assertEquals(0, frame.stats.rejectedCount)
        assertEquals(listOf(2), frame.hardwareLayers.map { it.id })
    }

    // ---------------------------------------------------------------------
    // Priority, depth sorting and 16-layer hardware cap
    // ---------------------------------------------------------------------

    @Test
    fun priorityRanks_matchHudFocusedProjectionPeripheralOrder() {
        assertTrue(CompositorPriority.HUD_HEAD_LOCKED.rank > CompositorPriority.FOCUSED_PANEL.rank)
        assertTrue(CompositorPriority.FOCUSED_PANEL.rank > CompositorPriority.PROJECTION_3D.rank)
        assertTrue(CompositorPriority.PROJECTION_3D.rank > CompositorPriority.PERIPHERAL_PANELS.rank)

        assertEquals(
            CompositorPriority.PROJECTION_3D,
            effectiveCompositorPriority(validLayer(1, type = CompositorLayerType.PROJECTION_3D)),
        )
        assertEquals(
            CompositorPriority.PERIPHERAL_PANELS,
            effectiveCompositorPriority(validLayer(2, focused = false)),
        )
        assertEquals(
            CompositorPriority.FOCUSED_PANEL,
            effectiveCompositorPriority(validLayer(3, focused = true)),
        )
        assertEquals(
            CompositorPriority.PROJECTION_3D,
            effectiveCompositorPriority(validLayer(4, type = CompositorLayerType.CYLINDER_IMAX)),
        )
        assertEquals(
            CompositorPriority.FOCUSED_PANEL,
            effectiveCompositorPriority(validLayer(5, type = CompositorLayerType.CYLINDER_IMAX, focused = true)),
        )
        assertEquals(
            CompositorPriority.HUD_HEAD_LOCKED,
            effectiveCompositorPriority(
                validLayer(6, type = CompositorLayerType.HUD_HEAD_LOCKED, focused = false),
            ),
        )
    }

    @Test
    fun projectionLayer_isAlwaysSubmittedFirst() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, depthM = 0.5f))
        composer.registerLayer(validLayer(2, type = CompositorLayerType.PROJECTION_3D, depthM = 80f))
        composer.registerLayer(validLayer(3, depthM = 3f))
        val frame = composer.compose()
        assertEquals(listOf(2, 3, 1), frame.hardwareLayers.map { it.id })
        assertEquals(1, frame.stats.hardwareProjectionCount)
    }

    @Test
    fun depthSort_ordersQuadAndCylinderLayersFarToNear() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, depthM = 0.5f))
        composer.registerLayer(validLayer(2, type = CompositorLayerType.CYLINDER_IMAX, depthM = 4.0f))
        composer.registerLayer(validLayer(3, depthM = 2.0f))
        composer.registerLayer(validLayer(4, type = CompositorLayerType.HUD_HEAD_LOCKED, depthM = 0.2f))
        val frame = composer.compose()
        assertEquals(listOf(2, 3, 1, 4), frame.hardwareLayers.map { it.id })
    }

    @Test
    fun equalDepth_drawsLowerPriorityFirstSoHudEndsOnTop() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(
            validLayer(1, type = CompositorLayerType.HUD_HEAD_LOCKED, depthM = 1.0f),
        )
        composer.registerLayer(validLayer(2, focused = true, depthM = 1.0f))
        composer.registerLayer(validLayer(3, focused = false, depthM = 1.0f))
        val frame = composer.compose()
        assertEquals(listOf(3, 2, 1), frame.hardwareLayers.map { it.id })
    }

    @Test
    fun equalDepthAndPriority_breaksTiesByIdAscending() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(5, depthM = 2.0f))
        composer.registerLayer(validLayer(2, depthM = 2.0f))
        composer.registerLayer(validLayer(9, depthM = 2.0f))
        val frame = composer.compose()
        assertEquals(listOf(2, 5, 9), frame.hardwareLayers.map { it.id })
    }

    @Test
    fun sixteenLayerCap_splitsHardwareLayersFromProjectionFallback() {
        val composer = OpenXrLayerComposer()
        for (id in 1..20) {
            composer.registerLayer(validLayer(id, depthM = 0.5f + id * 0.1f))
        }
        val frame = composer.compose()
        assertEquals(16, frame.stats.layerCount)
        assertEquals(16, frame.hardwareLayers.size)
        assertEquals(16, frame.stats.hardwareQuadCount)
        assertEquals(4, frame.stats.fallbackMergedCount)
        assertEquals(4, frame.fallbackLayerIds.size)
        assertEquals(20, frame.stats.registeredLayerCount)
        assertEquals(0, frame.stats.rejectedCount)
        val hardwareIds = frame.hardwareLayers.map { it.id }.toSet()
        val fallbackSet = frame.fallbackLayerIds.toSet()
        assertTrue(hardwareIds.intersect(fallbackSet).isEmpty())
        assertEquals((1..20).toSet(), hardwareIds + fallbackSet)
    }

    @Test
    fun priorityEviction_keepsHudFocusedAndProjectionOverPeripheralPanels() {
        val composer = OpenXrLayerComposer()
        // 14 peripheral + 1 projection + 1 focused + 1 HUD = 17 layers.
        composer.registerLayer(validLayer(100, type = CompositorLayerType.HUD_HEAD_LOCKED))
        composer.registerLayer(validLayer(101, focused = true))
        composer.registerLayer(validLayer(102, type = CompositorLayerType.PROJECTION_3D))
        for (id in 1..14) {
            composer.registerLayer(validLayer(id, focused = false))
        }
        val frame = composer.compose()
        assertEquals(16, frame.stats.layerCount)
        assertEquals(1, frame.stats.fallbackMergedCount)
        val kept = frame.hardwareLayers.map { it.id }.toSet()
        assertTrue(100 in kept)
        assertTrue(101 in kept)
        assertTrue(102 in kept)
        assertTrue(frame.fallbackLayerIds.single() in 1..14)
    }

    @Test
    fun priorityEviction_evictsPeripheralPanelsBeforeAnyHigherPriorityLayer() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(500, type = CompositorLayerType.HUD_HEAD_LOCKED, depthM = 9f))
        composer.registerLayer(validLayer(501, focused = true, depthM = 8f))
        composer.registerLayer(validLayer(502, type = CompositorLayerType.PROJECTION_3D, depthM = 90f))
        for (id in 1..16) {
            composer.registerLayer(validLayer(id, depthM = 1f + id * 0.01f))
        }
        val frame = composer.compose()
        assertEquals(16, frame.stats.layerCount)
        assertEquals(3, frame.stats.fallbackMergedCount)
        assertEquals(1, frame.stats.hardwareProjectionCount)
        assertEquals(15, frame.stats.hardwareQuadCount)
        val kept = frame.hardwareLayers.map { it.id }.toSet()
        assertTrue(500 in kept)
        assertTrue(501 in kept)
        assertTrue(502 in kept)
        assertEquals(3, frame.fallbackLayerIds.count { it in 1..16 })
        // Among same-priority peripheral quads, the three farthest are evicted.
        assertEquals(setOf(14, 15, 16), frame.fallbackLayerIds.toSet())
    }

    @Test
    fun multipleHudLayers_areNeverEvictedByPeripheralOverflow() {
        val composer = OpenXrLayerComposer()
        for (id in 1..4) {
            composer.registerLayer(validLayer(id, type = CompositorLayerType.HUD_HEAD_LOCKED))
        }
        for (id in 10..22) {
            composer.registerLayer(validLayer(id))
        }
        val frame = composer.compose()
        assertEquals(16, frame.stats.layerCount)
        assertEquals(16, frame.stats.hardwareQuadCount)
        assertEquals(1, frame.stats.fallbackMergedCount)
        val kept = frame.hardwareLayers.map { it.id }.toSet()
        assertEquals(setOf(1, 2, 3, 4), kept.filter { it in 1..4 }.toSet())
        assertEquals(1, frame.fallbackLayerIds.count { it in 10..22 })
        assertEquals(12, kept.count { it in 10..22 })
    }

    @Test
    fun focusedCylinder_isKeptAheadOfPeripheralQuads() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(
            validLayer(900, type = CompositorLayerType.CYLINDER_IMAX, focused = true, depthM = 30f),
        )
        for (id in 1..20) {
            composer.registerLayer(validLayer(id, depthM = id * 0.1f))
        }
        val frame = composer.compose()
        assertEquals(16, frame.stats.layerCount)
        assertEquals(1, frame.stats.hardwareCylinderCount)
        assertEquals(15, frame.stats.hardwareQuadCount)
        assertEquals(5, frame.stats.fallbackMergedCount)
        assertTrue(frame.hardwareLayers.any { it.id == 900 })
        assertTrue(frame.fallbackLayerIds.none { it == 900 })
    }

    @Test
    fun hardwareCounts_trackQuadCylinderAndProjectionLayers() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, type = CompositorLayerType.PROJECTION_3D))
        composer.registerLayer(validLayer(2, type = CompositorLayerType.CYLINDER_IMAX))
        composer.registerLayer(validLayer(3, focused = true))
        composer.registerLayer(validLayer(4, type = CompositorLayerType.HUD_HEAD_LOCKED))
        val frame = composer.compose()
        assertEquals(4, frame.stats.layerCount)
        assertEquals(2, frame.stats.hardwareQuadCount)
        assertEquals(1, frame.stats.hardwareCylinderCount)
        assertEquals(1, frame.stats.hardwareProjectionCount)
        assertEquals(0, frame.stats.fallbackMergedCount)
        assertEquals(listOf(1, 2, 3, 4), frame.hardwareLayers.map { it.id })
    }

    // ---------------------------------------------------------------------
    // Luminance coupling to electrochromic dimming
    // ---------------------------------------------------------------------

    @Test
    fun dimmingLevel_scalesEmittedLuminanceDownToBudget() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, luminanceNits = 800f))
        val clear = composer.compose(0)
        assertEquals(0, clear.stats.dimmingLevel)
        assertEquals(1.0f, clear.stats.luminanceBudgetScale, 0f)
        assertEquals(600f, clear.stats.luminanceBudgetNits, 0f)
        assertEquals(800f, clear.stats.requestedLuminanceNits, 0f)
        assertEquals(0.75f, clear.stats.appliedLuminanceScale, 1e-5f)
        assertEquals(600f, clear.stats.emittedLuminanceNits, 1e-3f)

        val blackout = composer.compose(5)
        assertEquals(5, blackout.stats.dimmingLevel)
        assertEquals(0.5f, blackout.stats.luminanceBudgetScale, 0f)
        assertEquals(300f, blackout.stats.luminanceBudgetNits, 0f)
        assertEquals(800f, blackout.stats.requestedLuminanceNits, 0f)
        assertEquals(0.375f, blackout.stats.appliedLuminanceScale, 1e-5f)
        assertEquals(300f, blackout.stats.emittedLuminanceNits, 1e-3f)
    }

    @Test
    fun dimmingLevel_doesNotBrightenOrScaleWhenUnderBudget() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, luminanceNits = 100f))
        for (level in 0..5) {
            val frame = composer.compose(level)
            assertEquals(level, frame.stats.dimmingLevel)
            assertEquals(1.0f, frame.stats.appliedLuminanceScale, 0f)
            assertEquals(100f, frame.stats.emittedLuminanceNits, 0f)
        }
    }

    @Test
    fun dimmingLevel_aboveFiveClampsToCinemaBlackoutBudget() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, luminanceNits = 900f))
        val level5 = composer.compose(5).stats
        val level99 = composer.compose(99).stats
        assertEquals(5, level99.dimmingLevel)
        assertEquals(level5.luminanceBudgetScale, level99.luminanceBudgetScale, 0f)
        assertEquals(level5.luminanceBudgetNits, level99.luminanceBudgetNits, 0f)
        assertEquals(level5.appliedLuminanceScale, level99.appliedLuminanceScale, 0f)
        assertEquals(300f, level99.emittedLuminanceNits, 1e-3f)
    }

    @Test
    fun dimmingLuminance_accountsForOpacityAndMultipleLayers() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, luminanceNits = 400f, opacity = 0.5f))
        composer.registerLayer(validLayer(2, luminanceNits = 250f, opacity = 1f))
        val frame = composer.compose(0)
        // 400 * 0.5 + 250 = 450 nits requested against 600 budget.
        assertEquals(450f, frame.stats.requestedLuminanceNits, 1e-4f)
        assertEquals(1.0f, frame.stats.appliedLuminanceScale, 0f)
        assertEquals(450f, frame.stats.emittedLuminanceNits, 1e-4f)

        composer.registerLayer(validLayer(3, luminanceNits = 300f))
        val richer = composer.compose(5)
        // 750 requested against 300 budget at dimming 5.
        assertEquals(750f, richer.stats.requestedLuminanceNits, 1e-4f)
        assertEquals(0.4f, richer.stats.appliedLuminanceScale, 1e-5f)
        assertEquals(300f, richer.stats.emittedLuminanceNits, 1e-3f)
    }

    @Test
    fun dimmingLuminance_includesFallbackMergedLayers() {
        val composer = OpenXrLayerComposer()
        for (id in 1..17) {
            composer.registerLayer(validLayer(id, luminanceNits = 100f, depthM = id * 0.1f))
        }
        val frame = composer.compose(0)
        assertEquals(16, frame.stats.layerCount)
        assertEquals(1, frame.stats.fallbackMergedCount)
        // Every valid visible layer still emits light, including the fallback merge.
        assertEquals(1700f, frame.stats.requestedLuminanceNits, 1e-3f)
        assertEquals(600f / 1700f, frame.stats.appliedLuminanceScale, 1e-5f)
        assertEquals(600f, frame.stats.emittedLuminanceNits, 1e-3f)
    }

    // ---------------------------------------------------------------------
    // 32-PPD crisp text detection
    // ---------------------------------------------------------------------

    @Test
    fun crispTextDetection_requiresAtLeast32PixelsPerDegree() {
        val crispQuad = validLayer(1, depthM = 1.5f, widthM = 0.5f, textureWidth = 1024, textureHeight = 1024)
        assertTrue(layerPixelsPerDegree(crispQuad) >= 32f)
        assertTrue(isCrispTextLayer(crispQuad))

        val blurryQuad = validLayer(2, depthM = 1.5f, widthM = 0.5f, textureWidth = 256, textureHeight = 256)
        assertTrue(layerPixelsPerDegree(blurryQuad) < 32f)
        assertFalse(isCrispTextLayer(blurryQuad))

        val crispCylinder = validLayer(
            3,
            type = CompositorLayerType.CYLINDER_IMAX,
            centralAngleRad = 1.0f,
            textureWidth = 2048,
            textureHeight = 1024,
        )
        assertTrue(layerPixelsPerDegree(crispCylinder) >= 32f)
        assertTrue(isCrispTextLayer(crispCylinder))

        val blurryCylinder = validLayer(
            4,
            type = CompositorLayerType.CYLINDER_IMAX,
            centralAngleRad = 1.0f,
            textureWidth = 512,
            textureHeight = 512,
        )
        assertFalse(isCrispTextLayer(blurryCylinder))

        val projection = validLayer(5, type = CompositorLayerType.PROJECTION_3D)
        assertEquals(0f, layerPixelsPerDegree(projection), 0f)
        assertFalse(isCrispTextLayer(projection))
    }

    @Test
    fun crispTextStats_countsOnlySubmittedNativeCrispLayers() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, type = CompositorLayerType.PROJECTION_3D, textureWidth = 4096))
        composer.registerLayer(validLayer(2, textureWidth = 1024, textureHeight = 1024))
        composer.registerLayer(validLayer(3, textureWidth = 256, textureHeight = 256))
        composer.registerLayer(
            validLayer(4, type = CompositorLayerType.HUD_HEAD_LOCKED, widthM = 0.2f, depthM = 1.0f, textureWidth = 1024),
        )
        val frame = composer.compose()
        assertEquals(4, frame.stats.layerCount)
        // Crisp: quad 2 (54 PPD) and HUD 4 (2*atan(0.1)*... -> huge PPD). Blurry quad 3 excluded.
        assertEquals(2, frame.stats.crispTextLayerCount)
    }

    @Test
    fun hudWithSmallAngularSize_needsFewerPixelsToStayCrisp() {
        // 0.2 m wide at 1.0 m depth -> 11.4 deg angular width; 512 px gives ~45 PPD.
        val hud = validLayer(
            1,
            type = CompositorLayerType.HUD_HEAD_LOCKED,
            widthM = 0.2f,
            depthM = 1.0f,
            textureWidth = 512,
            textureHeight = 256,
        )
        assertTrue(layerPixelsPerDegree(hud) >= 32f)
        assertTrue(isCrispTextLayer(hud))
    }

    // ---------------------------------------------------------------------
    // Bandwidth telemetry
    // ---------------------------------------------------------------------

    @Test
    fun bandwidth_emptyFrame_isScanoutOfBothEyes() {
        val composer = OpenXrLayerComposer()
        val frame = composer.compose()
        val expectedBytes = 1920.0 * 1200.0 * 4.0 * 2.0 // 18,432,000
        assertEquals(expectedBytes, frame.stats.frameBytes, 1e-6)
        assertEquals(expectedBytes * 72.0 / 1e6, frame.stats.bandwidth72MBps, 1e-6)
        assertEquals(expectedBytes * 90.0 / 1e6, frame.stats.bandwidth90MBps, 1e-6)
        assertEquals(expectedBytes * 120.0 / 1e6, frame.stats.bandwidth120MBps, 1e-6)
        assertEquals(frame.stats.bandwidth120MBps, frame.stats.estimatedBandwidthMBps, 1e-6)
        assertEquals(1327.104, frame.stats.bandwidth72MBps, 1e-3)
        assertEquals(1658.88, frame.stats.bandwidth90MBps, 1e-3)
        assertEquals(2211.84, frame.stats.bandwidth120MBps, 1e-3)
    }

    @Test
    fun bandwidth_addsQuadSampleAndDoubleStereoProjectionSample() {
        val composer = OpenXrLayerComposer()
        val baseBytes = 1920.0 * 1200.0 * 4.0 * 2.0
        composer.registerLayer(validLayer(1, textureWidth = 1024, textureHeight = 1024))
        val quadFrame = composer.compose()
        assertEquals(baseBytes + 1024.0 * 1024.0 * 4.0, quadFrame.stats.frameBytes, 1e-6)

        composer.registerLayer(
            validLayer(2, type = CompositorLayerType.PROJECTION_3D, textureWidth = 1920, textureHeight = 1200),
        )
        val stereoFrame = composer.compose()
        assertEquals(
            baseBytes + 1024.0 * 1024.0 * 4.0 + 1920.0 * 1200.0 * 4.0 * 2.0,
            stereoFrame.stats.frameBytes,
            1e-6,
        )
    }

    @Test
    fun bandwidth_atRequestedRefreshTracksNormalizedLadder() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1))
        val at120 = composer.compose(dimmingLevel = 0, refreshHz = 120).stats
        val at144 = composer.compose(dimmingLevel = 0, refreshHz = 144).stats
        val at90 = composer.compose(dimmingLevel = 0, refreshHz = 90).stats
        val at100 = composer.compose(dimmingLevel = 0, refreshHz = 100).stats
        val at60 = composer.compose(dimmingLevel = 0, refreshHz = 60).stats
        assertEquals(120, at120.refreshHz)
        assertEquals(120, at144.refreshHz)
        assertEquals(at120.estimatedBandwidthMBps, at144.estimatedBandwidthMBps, 1e-9)
        assertEquals(at120.bandwidth120MBps, at144.estimatedBandwidthMBps, 1e-9)
        assertEquals(90, at90.refreshHz)
        assertEquals(90, at100.refreshHz)
        assertEquals(at90.bandwidth90MBps, at100.estimatedBandwidthMBps, 1e-9)
        assertEquals(72, at60.refreshHz)
        assertEquals(at60.bandwidth72MBps, at60.estimatedBandwidthMBps, 1e-9)
        assertEquals(at60.bandwidth72MBps, at60.bandwidthMBpsAt(72), 1e-9)
        assertEquals(at90.bandwidth90MBps, at60.bandwidthMBpsAt(90), 1e-9)
        assertEquals(at120.bandwidth120MBps, at60.bandwidthMBpsAt(120), 1e-9)
        assertEquals(at120.bandwidth120MBps, at60.bandwidthMBpsAt(119), 1e-9)
        assertEquals(at60.bandwidth72MBps, composer.compose(0, 72).bandwidthMBpsAt(30), 1e-9)
    }

    @Test
    fun bandwidthFallbackLayers_doNotAddCompositorSampleReads() {
        val composer = OpenXrLayerComposer()
        for (id in 1..20) {
            composer.registerLayer(validLayer(id, textureWidth = 512, textureHeight = 512, depthM = id * 0.1f))
        }
        val frame = composer.compose()
        val baseBytes = 1920.0 * 1200.0 * 4.0 * 2.0
        // Only 16 submitted layers are sampled by the hardware compositor.
        assertEquals(baseBytes + 16.0 * 512.0 * 512.0 * 4.0, frame.stats.frameBytes, 1e-6)
        assertEquals(4, frame.stats.fallbackMergedCount)
    }

    @Test
    fun bandwidthEstimate_handlesNonPositiveAndNonFiniteInputs() {
        assertEquals(0.0, estimateCompositorBandwidthMbps(0.0, 120), 0.0)
        assertEquals(0.0, estimateCompositorBandwidthMbps(-100.0, 120), 0.0)
        assertEquals(0.0, estimateCompositorBandwidthMbps(Double.NaN, 120), 0.0)
        assertEquals(0.0, estimateCompositorBandwidthMbps(Double.POSITIVE_INFINITY, 120), 0.0)
        assertEquals(72.0, estimateCompositorBandwidthMbps(1_000_000.0, 72), 1e-9)
        assertEquals(120.0, estimateCompositorBandwidthMbps(1_000_000.0, 128), 1e-9)
    }

    // ---------------------------------------------------------------------
    // Registration, request handling and limits
    // ---------------------------------------------------------------------

    @Test
    fun registration_upsertsRemovesFindsAndClears() {
        val composer = OpenXrLayerComposer()
        assertTrue(composer.registerLayer(validLayer(1, luminanceNits = 100f)))
        assertTrue(composer.registerLayer(validLayer(2)))
        assertEquals(2, composer.registeredLayerCount)
        assertEquals(listOf(1, 2), composer.registeredLayerIds)
        assertNotNull(composer.findLayer(1))
        assertNull(composer.findLayer(99))

        // Same id replaces in place.
        assertTrue(composer.upsertLayer(validLayer(1, luminanceNits = 250f)))
        assertEquals(2, composer.registeredLayerCount)
        assertEquals(250f, composer.findLayer(1)!!.luminanceNits, 0f)
        assertEquals(listOf(1, 2), composer.registeredLayerIds)

        assertTrue(composer.removeLayer(1))
        assertFalse(composer.removeLayer(1))
        assertEquals(1, composer.registeredLayerCount)
        assertNull(composer.findLayer(1))
        assertNotNull(composer.findLayer(2))

        composer.clear()
        assertEquals(0, composer.registeredLayerCount)
        assertEquals(0, composer.compose().stats.layerCount)
    }

    @Test
    fun registration_enforcesSixtyFourLayerTableCapacity() {
        val composer = OpenXrLayerComposer()
        for (id in 1..MAX_REGISTERED_COMPOSITOR_LAYERS) {
            assertTrue(composer.registerLayer(validLayer(id)))
        }
        assertEquals(MAX_REGISTERED_COMPOSITOR_LAYERS, composer.registeredLayerCount)
        assertFalse(composer.registerLayer(validLayer(MAX_REGISTERED_COMPOSITOR_LAYERS + 1)))
        // Replacing an existing id still works at capacity.
        assertTrue(composer.upsertLayer(validLayer(10, luminanceNits = 321f)))
        assertEquals(321f, composer.findLayer(10)!!.luminanceNits, 0f)
        assertEquals(MAX_REGISTERED_COMPOSITOR_LAYERS, composer.registeredLayerCount)
        // 64 registered -> 16 hardware + 48 fallback.
        val frame = composer.compose()
        assertEquals(16, frame.stats.layerCount)
        assertEquals(48, frame.stats.fallbackMergedCount)
    }

    @Test
    fun zeroHardwareCap_sendsEveryValidLayerToFallback() {
        val composer = OpenXrLayerComposer()
        for (id in 1..3) {
            composer.registerLayer(validLayer(id))
        }
        val frame = composer.compose(CompositorRequest(maxHardwareLayers = 0))
        assertEquals(0, frame.stats.layerCount)
        assertEquals(3, frame.stats.fallbackMergedCount)
        assertEquals(setOf(1, 2, 3), frame.fallbackLayerIds.toSet())
        assertEquals(1920.0 * 1200.0 * 4.0 * 2.0, frame.stats.frameBytes, 1e-6)
    }

    @Test
    fun hardwareCapAboveSixteen_isClampedToOpenXrLimit() {
        val composer = OpenXrLayerComposer()
        for (id in 1..20) {
            composer.registerLayer(validLayer(id))
        }
        val frame = composer.compose(CompositorRequest(maxHardwareLayers = 99))
        assertEquals(16, frame.stats.layerCount)
        assertEquals(4, frame.stats.fallbackMergedCount)
    }

    @Test
    fun invalidLayers_doNotConsumeHardwareOrFallbackSlots() {
        val composer = OpenXrLayerComposer()
        for (id in 1..15) {
            composer.registerLayer(validLayer(id))
        }
        for (id in 100..104) {
            composer.registerLayer(
                validLayer(id, blendMode = CompositorBlendMode.ALPHA_BLEND),
            )
        }
        val frame = composer.compose()
        assertEquals(15, frame.stats.layerCount)
        assertEquals(5, frame.stats.rejectedCount)
        assertEquals(0, frame.stats.fallbackMergedCount)
        assertTrue(frame.hardwareLayers.all { it.blendMode == CompositorBlendMode.ADDITIVE })
    }

    @Test
    fun composeRequestAndPositionalOverloads_produceIdenticalFrames() {
        val composer = OpenXrLayerComposer()
        for (id in 1..18) {
            composer.registerLayer(validLayer(id, focused = id <= 4, depthM = id * 0.25f))
        }
        val viaRequest = composer.compose(
            CompositorRequest(dimmingLevel = 3, refreshHz = 90, maxHardwareLayers = 12),
        )
        val viaArguments = composer.compose(dimmingLevel = 3, refreshHz = 90, maxHardwareLayers = 12)
        assertEquals(viaRequest, viaArguments)
        assertEquals(12, viaRequest.stats.layerCount)
        assertEquals(6, viaRequest.stats.fallbackMergedCount)
        assertEquals(3, viaRequest.stats.dimmingLevel)
        assertEquals(90, viaRequest.stats.refreshHz)
    }

    @Test
    fun defaultCompose_hasEmptyHardwareSetAndAllAdditive() {
        val composer = OpenXrLayerComposer()
        val frame = composer.compose()
        assertEquals(0, frame.stats.layerCount)
        assertEquals(0, frame.hardwareLayers.size)
        assertEquals(0, frame.fallbackLayerIds.size)
        assertEquals(0, frame.stats.fallbackMergedCount)
        assertEquals(0, frame.stats.rejectedCount)
        assertTrue(frame.stats.allAdditive)
        assertEquals(0, frame.stats.dimmingLevel)
        assertEquals(120, frame.stats.refreshHz)
        assertEquals(1.0f, frame.stats.appliedLuminanceScale, 0f)
        assertEquals(0f, frame.stats.emittedLuminanceNits, 0f)
    }

    @Test
    fun allAdditiveInvariant_holdsForEverySubmittedLayer() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(1, type = CompositorLayerType.PROJECTION_3D))
        composer.registerLayer(validLayer(2, type = CompositorLayerType.CYLINDER_IMAX))
        composer.registerLayer(validLayer(3, focused = true))
        composer.registerLayer(validLayer(4, type = CompositorLayerType.HUD_HEAD_LOCKED))
        composer.registerLayer(validLayer(5, blendMode = CompositorBlendMode.ALPHA_BLEND))
        val frame = composer.compose()
        assertTrue(frame.stats.allAdditive)
        assertTrue(frame.hardwareLayers.all { it.blendMode == CompositorBlendMode.ADDITIVE })
        assertTrue(frame.hardwareLayers.all { validateCompositorLayer(it).isEmpty() })
        assertEquals(1, frame.stats.rejectedCount)
    }

    @Test
    fun depthSorting_isStableWithMixedDepthsAndPriorities() {
        val composer = OpenXrLayerComposer()
        composer.registerLayer(validLayer(10, type = CompositorLayerType.PROJECTION_3D, depthM = 50f))
        composer.registerLayer(validLayer(11, focused = true, depthM = 2f))
        composer.registerLayer(validLayer(12, depthM = 2f))
        composer.registerLayer(validLayer(13, type = CompositorLayerType.HUD_HEAD_LOCKED, depthM = 2f))
        composer.registerLayer(validLayer(14, depthM = 5f))
        composer.registerLayer(validLayer(15, type = CompositorLayerType.CYLINDER_IMAX, depthM = 5f))
        val frame = composer.compose()
        // Projection 10 first. Depth 5 far->near: 14 and 15 tie; lower
        // priority rank (peripheral 0) draws before projection rank 1, so 14
        // then 15. Depth 2: peripheral 12, focused 11, HUD 13.
        assertEquals(listOf(10, 14, 15, 12, 11, 13), frame.hardwareLayers.map { it.id })
    }
}
