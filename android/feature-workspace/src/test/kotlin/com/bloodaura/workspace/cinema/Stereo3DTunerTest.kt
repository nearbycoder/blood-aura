package com.bloodaura.workspace.cinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Stereo3DTunerTest {

    // ── Format taxonomy ─────────────────────────────────────────────────────

    @Test
    fun packingFormats_exposeExpectedPackingGeometry() {
        assertEquals(6, StereoPackingFormat.entries.size)
        assertFalse(StereoPackingFormat.MONO.isStereo)
        assertEquals(1, StereoPackingFormat.MONO.horizontalPacking)
        assertEquals(1, StereoPackingFormat.MONO.verticalPacking)

        val formats: List<StereoPackingFormat> = listOf(
            StereoPackingFormat.FULL_SBS,
            StereoPackingFormat.HALF_SBS,
            StereoPackingFormat.FULL_OU,
            StereoPackingFormat.HALF_OU,
            StereoPackingFormat.MV_HEVC_DUAL,
        )
        formats.forEach { format -> assertTrue("${format.name} must be stereo", format.isStereo) }

        assertEquals(2, StereoPackingFormat.FULL_SBS.horizontalPacking)
        assertEquals(1, StereoPackingFormat.FULL_SBS.verticalPacking)
        assertTrue(StereoPackingFormat.FULL_SBS.isSideBySide)
        assertFalse(StereoPackingFormat.FULL_SBS.isHalfResolution)
        assertFalse(StereoPackingFormat.FULL_SBS.isMultiViewStream)
        assertEquals(3840, StereoPackingFormat.FULL_SBS.packedWidthPx)
        assertEquals(1200, StereoPackingFormat.FULL_SBS.packedHeightPx)

        assertEquals(2, StereoPackingFormat.HALF_SBS.horizontalPacking)
        assertTrue(StereoPackingFormat.HALF_SBS.isHalfResolution)
        assertTrue(StereoPackingFormat.HALF_SBS.isSideBySide)
        assertEquals(1, StereoPackingFormat.HALF_SBS.streamCount)

        assertEquals(1, StereoPackingFormat.FULL_OU.horizontalPacking)
        assertEquals(2, StereoPackingFormat.FULL_OU.verticalPacking)
        assertTrue(StereoPackingFormat.FULL_OU.isOverUnder)
        assertFalse(StereoPackingFormat.FULL_OU.isHalfResolution)
        assertEquals(1920, StereoPackingFormat.FULL_OU.packedWidthPx)
        assertEquals(2400, StereoPackingFormat.FULL_OU.packedHeightPx)

        assertTrue(StereoPackingFormat.HALF_OU.isHalfResolution)
        assertTrue(StereoPackingFormat.HALF_OU.isOverUnder)

        assertTrue(StereoPackingFormat.MV_HEVC_DUAL.isMultiViewStream)
        assertEquals(2, StereoPackingFormat.MV_HEVC_DUAL.streamCount)
        assertFalse(StereoPackingFormat.MV_HEVC_DUAL.isHalfResolution)
        assertEquals(1, StereoPackingFormat.MV_HEVC_DUAL.horizontalPacking)
        assertEquals(1, StereoPackingFormat.MV_HEVC_DUAL.verticalPacking)
    }

    @Test
    fun panelConstants_matchAuraDualMicroOledHardware() {
        assertEquals(1920, Stereo3DTuner.PER_EYE_WIDTH_PX)
        assertEquals(1200, Stereo3DTuner.PER_EYE_HEIGHT_PX)
        assertEquals(1920f / 61.4f, Stereo3DTuner.HORIZONTAL_PPD, 0.001f)
        assertEquals(37.524f, Stereo3DTuner.maxComfortParallaxPixels(), 0.05f)
        assertEquals(1.2f, Stereo3DTuner.degreesToPixels(Stereo3DTuner.pixelsToDegrees(1.2f)), 1e-4f)
    }

    // ── Calibration defaults and sanitization ───────────────────────────────

    @Test
    fun calibration_defaultsMatchTunerSpec() {
        val calibration = StereoCalibration()
        assertEquals(63f, calibration.ipdMm, 0f)
        assertEquals(3.2f, calibration.convergenceMeters, 0f)
        assertEquals(1f, calibration.depthGain, 0f)
        assertFalse(calibration.swapEyes)
        assertEquals(0.35f, calibration.subtitlePopoutMeters, 0f)
        assertEquals(0.063f, calibration.ipdMeters, 1e-5f)
    }

    @Test
    fun calibration_namedConstructorArgumentsAreHonored() {
        val calibration = StereoCalibration(
            ipdMm = 63f,
            convergenceMeters = 2.4f,
            depthGain = 0.75f,
            swapEyes = true,
            subtitlePopoutMeters = 0.5f,
        )
        assertEquals(2.4f, calibration.convergenceMeters, 0f)
        assertEquals(0.75f, calibration.depthGain, 0f)
        assertTrue(calibration.swapEyes)
        assertEquals(0.5f, calibration.subtitlePopoutMeters, 0f)
    }

    @Test
    fun sanitizeCalibration_clampsAndRecoversFromNaNs() {
        val clamped = Stereo3DTuner.sanitizeCalibration(
            StereoCalibration(
                ipdMm = 10f,
                convergenceMeters = 99f,
                depthGain = 8f,
                swapEyes = true,
                subtitlePopoutMeters = 9f,
            ),
        )
        assertEquals(Stereo3DTuner.MIN_IPD_MM, clamped.ipdMm, 0f)
        assertEquals(Stereo3DTuner.MAX_CONVERGENCE_METERS, clamped.convergenceMeters, 0f)
        assertEquals(Stereo3DTuner.MAX_DEPTH_GAIN, clamped.depthGain, 0f)
        assertTrue(clamped.swapEyes)
        assertEquals(Stereo3DTuner.MAX_SUBTITLE_POPOUT_METERS, clamped.subtitlePopoutMeters, 0f)

        val recovered = Stereo3DTuner.sanitizeCalibration(
            StereoCalibration(
                ipdMm = Float.NaN,
                convergenceMeters = Float.NaN,
                depthGain = Float.NaN,
                subtitlePopoutMeters = Float.NaN,
            ),
        )
        assertEquals(Stereo3DTuner.DEFAULT_IPD_MM, recovered.ipdMm, 0f)
        assertEquals(Stereo3DTuner.DEFAULT_CONVERGENCE_METERS, recovered.convergenceMeters, 0f)
        assertEquals(Stereo3DTuner.DEFAULT_DEPTH_GAIN, recovered.depthGain, 0f)
        assertEquals(Stereo3DTuner.DEFAULT_SUBTITLE_POPOUT_METERS, recovered.subtitlePopoutMeters, 0f)

        assertEquals(78f, Stereo3DTuner.clampIpdMm(200f), 0f)
        assertEquals(0f, Stereo3DTuner.clampDepthGain(-3f), 0f)
        assertEquals(0f, Stereo3DTuner.clampSubtitlePopoutMeters(-1f), 0f)
        assertEquals(
            Stereo3DTuner.DEFAULT_SCREEN_DISTANCE_METERS,
            Stereo3DTuner.clampScreenDistanceMeters(Float.NaN),
            0f,
        )
    }

    // ── UV / pixel crops ────────────────────────────────────────────────────

    @Test
    fun uvCrop_monoAndMultiViewReturnFullFrameForBothEyes() {
        for (format in listOf(StereoPackingFormat.MONO, StereoPackingFormat.MV_HEVC_DUAL)) {
            for (eye in StereoEye.entries) {
                val rect = Stereo3DTuner.uvCrop(format, eye)
                assertEquals(0f, rect.left, 0f)
                assertEquals(0f, rect.top, 0f)
                assertEquals(1f, rect.right, 0f)
                assertEquals(1f, rect.bottom, 0f)
                assertEquals(1f, rect.width, 0f)
                assertEquals(1f, rect.height, 0f)
                assertEquals(0.5f, rect.centerU, 0f)
                assertEquals(0.5f, rect.centerV, 0f)
            }
        }
    }

    @Test
    fun uvCrop_sideBySideSplitsLeftRightHalves() {
        for (format in listOf(StereoPackingFormat.FULL_SBS, StereoPackingFormat.HALF_SBS)) {
            val left = Stereo3DTuner.uvCrop(format, StereoEye.LEFT)
            assertEquals(0f, left.left, 0f)
            assertEquals(0f, left.top, 0f)
            assertEquals(0.5f, left.right, 0f)
            assertEquals(1f, left.bottom, 0f)
            assertEquals(0.5f, left.width, 0f)
            assertEquals(1f, left.height, 0f)
            assertEquals(0.25f, left.centerU, 0f)

            val right = Stereo3DTuner.uvCrop(format, StereoEye.RIGHT)
            assertEquals(0.5f, right.left, 0f)
            assertEquals(0f, right.top, 0f)
            assertEquals(1f, right.right, 0f)
            assertEquals(1f, right.bottom, 0f)
            assertEquals(0.5f, right.width, 0f)
            assertEquals(1f, right.height, 0f)
            assertEquals(0.75f, right.centerU, 0f)
        }
    }

    @Test
    fun uvCrop_overUnderSplitsTopLeftAndBottomRight() {
        for (format in listOf(StereoPackingFormat.FULL_OU, StereoPackingFormat.HALF_OU)) {
            val left = Stereo3DTuner.uvCrop(format, StereoEye.LEFT)
            assertEquals(0f, left.left, 0f)
            assertEquals(0f, left.top, 0f)
            assertEquals(1f, left.right, 0f)
            assertEquals(0.5f, left.bottom, 0f)
            assertEquals(1f, left.width, 0f)
            assertEquals(0.5f, left.height, 0f)
            assertEquals(0.25f, left.centerV, 0f)

            val right = Stereo3DTuner.uvCrop(format, StereoEye.RIGHT)
            assertEquals(0f, right.left, 0f)
            assertEquals(0.5f, right.top, 0f)
            assertEquals(1f, right.right, 0f)
            assertEquals(1f, right.bottom, 0f)
            assertEquals(0.5f, right.height, 0f)
            assertEquals(0.75f, right.centerV, 0f)
        }
    }

    @Test
    fun uvCrop_swapEyesExchangesEyeHalves() {
        val leftNormal = Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_SBS, StereoEye.LEFT, swapEyes = false)
        val leftSwapped = Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_SBS, StereoEye.LEFT, swapEyes = true)
        val rightNormal = Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_SBS, StereoEye.RIGHT, swapEyes = false)
        assertEquals(rightNormal, leftSwapped)
        assertEquals(leftNormal, Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_SBS, StereoEye.RIGHT, swapEyes = true))

        val ouTop = Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_OU, StereoEye.LEFT, swapEyes = false)
        val ouBottom = Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_OU, StereoEye.RIGHT, swapEyes = false)
        assertEquals(ouBottom, Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_OU, StereoEye.LEFT, swapEyes = true))
        assertEquals(ouTop, Stereo3DTuner.uvCrop(StereoPackingFormat.FULL_OU, StereoEye.RIGHT, swapEyes = true))

        val monoLeft = Stereo3DTuner.uvCrop(StereoPackingFormat.MONO, StereoEye.LEFT, swapEyes = true)
        assertEquals(StereoUvRect.Full, monoLeft)
    }

    @Test
    fun uvCropPair_usesCalibrationSwapFlag() {
        val normal = Stereo3DTuner.uvCropPair(StereoPackingFormat.FULL_SBS, StereoCalibration(swapEyes = false))
        assertEquals(0f, normal.left.left, 0f)
        assertEquals(0.5f, normal.right.left, 0f)

        val swapped = Stereo3DTuner.uvCropPair(StereoPackingFormat.FULL_SBS, StereoCalibration(swapEyes = true))
        assertEquals(0.5f, swapped.left.left, 0f)
        assertEquals(0f, swapped.right.left, 0f)
        assertEquals(normal.right, swapped.left)
        assertEquals(normal.left, swapped.right)

        val defaultPair = Stereo3DTuner.uvCropPair(StereoPackingFormat.FULL_OU)
        assertEquals(0f, defaultPair.left.top, 0f)
        assertEquals(0.5f, defaultPair.right.top, 0f)
    }

    @Test
    fun streamIndexFor_multiViewDualStreamsRespectEyeSwap() {
        val format = StereoPackingFormat.MV_HEVC_DUAL
        assertEquals(0, Stereo3DTuner.streamIndexFor(format, StereoEye.LEFT, swapEyes = false))
        assertEquals(1, Stereo3DTuner.streamIndexFor(format, StereoEye.RIGHT, swapEyes = false))
        assertEquals(1, Stereo3DTuner.streamIndexFor(format, StereoEye.LEFT, swapEyes = true))
        assertEquals(0, Stereo3DTuner.streamIndexFor(format, StereoEye.RIGHT, swapEyes = true))

        assertEquals(0, Stereo3DTuner.streamIndexFor(StereoPackingFormat.FULL_SBS, StereoEye.RIGHT))
        assertEquals(0, Stereo3DTuner.streamIndexFor(StereoPackingFormat.MONO, StereoEye.LEFT))
    }

    @Test
    fun pixelCrop_matchesFullAndHalfPackedRasters() {
        val fullSbsLeft = Stereo3DTuner.pixelCrop(
            StereoPackingFormat.FULL_SBS,
            StereoEye.LEFT,
            sourceWidth = 3840,
            sourceHeight = 1200,
        )
        assertEquals(0, fullSbsLeft.left)
        assertEquals(0, fullSbsLeft.top)
        assertEquals(1920, fullSbsLeft.width)
        assertEquals(1200, fullSbsLeft.height)
        assertEquals(1920, fullSbsLeft.right)

        val fullSbsRight = Stereo3DTuner.pixelCrop(
            StereoPackingFormat.FULL_SBS,
            StereoEye.RIGHT,
            3840,
            1200,
        )
        assertEquals(1920, fullSbsRight.left)
        assertEquals(1920, fullSbsRight.width)
        assertEquals(1200, fullSbsRight.height)

        val halfSbs = Stereo3DTuner.pixelCrop(
            StereoPackingFormat.HALF_SBS,
            StereoEye.RIGHT,
            sourceWidth = 1920,
            sourceHeight = 1200,
        )
        assertEquals(960, halfSbs.left)
        assertEquals(960, halfSbs.width)
        assertEquals(1200, halfSbs.height)

        val fullOuLeft = Stereo3DTuner.pixelCrop(
            StereoPackingFormat.FULL_OU,
            StereoEye.LEFT,
            sourceWidth = 1920,
            sourceHeight = 2400,
        )
        assertEquals(0, fullOuLeft.top)
        assertEquals(1920, fullOuLeft.width)
        assertEquals(1200, fullOuLeft.height)

        val fullOuRight = Stereo3DTuner.pixelCrop(
            StereoPackingFormat.FULL_OU,
            StereoEye.RIGHT,
            sourceWidth = 1920,
            sourceHeight = 2400,
        )
        assertEquals(1200, fullOuRight.top)
        assertEquals(1200, fullOuRight.height)
        assertEquals(2400, fullOuRight.bottom)

        val halfOu = Stereo3DTuner.pixelCrop(
            StereoPackingFormat.HALF_OU,
            StereoEye.LEFT,
            sourceWidth = 1920,
            sourceHeight = 1200,
        )
        assertEquals(0, halfOu.top)
        assertEquals(1920, halfOu.width)
        assertEquals(600, halfOu.height)

        val swapped = Stereo3DTuner.pixelCrop(
            StereoPackingFormat.FULL_SBS,
            StereoEye.LEFT,
            sourceWidth = 3840,
            sourceHeight = 1200,
            swapEyes = true,
        )
        assertEquals(1920, swapped.left)
        assertEquals(1920, swapped.width)
    }

    @Test
    fun pixelCrop_invalidSourceReturnsEmptyRect() {
        val rect = Stereo3DTuner.pixelCrop(StereoPackingFormat.FULL_SBS, StereoEye.LEFT, 0, 1200)
        assertEquals(0, rect.left)
        assertEquals(0, rect.top)
        assertEquals(0, rect.width)
        assertEquals(0, rect.height)
        assertEquals(0, rect.right)
        assertEquals(0, rect.bottom)
    }

    // ── Vergence geometry ───────────────────────────────────────────────────

    @Test
    fun vergenceAngle_matchesPhysicalBinocularGeometry() {
        val angle32 = Stereo3DTuner.vergenceAngleDeg(3.2f, 63f)
        assertEquals(1.127974f, angle32, 0.0005f)

        val angle25 = Stereo3DTuner.vergenceAngleDeg(2.5f, 63f)
        assertEquals(1.443777f, angle25, 0.0005f)

        assertTrue(angle25 > angle32)
        assertTrue(Stereo3DTuner.vergenceAngleDeg(0.5f) > Stereo3DTuner.vergenceAngleDeg(5f))

        val wideIpd = Stereo3DTuner.vergenceAngleDeg(3.2f, 70f)
        assertTrue(wideIpd > Stereo3DTuner.vergenceAngleDeg(3.2f, 60f))

        val roundTrip = Stereo3DTuner.depthForVergenceAngleDeg(angle32, 63f)
        assertEquals(3.2f, roundTrip, 0.002f)
        assertTrue(Stereo3DTuner.depthForVergenceAngleDeg(0f, 63f).isInfinite())
        assertTrue(Stereo3DTuner.depthForVergenceAngleDeg(-1f, 63f).isInfinite())
    }

    @Test
    fun angularDisparity_isZeroAtScreenAndSignedByDepth() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 1f)
        val atScreen = Stereo3DTuner.angularDisparityDeg(calibration, 3.2f, 3.2f)
        assertEquals(0f, atScreen, 1e-4f)
        assertEquals(StereoDisparityDirection.ZERO, Stereo3DTuner.validateComfort(calibration, 3.2f, 3.2f).direction)

        val near = Stereo3DTuner.angularDisparityDeg(calibration, 2.0f, 3.2f)
        assertTrue("near content must have crossed (positive) disparity", near > 0f)
        assertEquals(1.804668f - 1.127974f, near, 0.0005f)

        val far = Stereo3DTuner.angularDisparityDeg(calibration, 10f, 3.2f)
        assertTrue("far content must have uncrossed (negative) disparity", far < 0f)
        assertEquals(0.360962f - 1.127974f, far, 0.0005f)
    }

    @Test
    fun angularDisparity_depthGainScalesAndZeroFlattens() {
        val base = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 1f)
        val half = base.copy(depthGain = 0.5f)
        val double = base.copy(depthGain = 2f)
        val flat = base.copy(depthGain = 0f)

        val baseDisparity = Stereo3DTuner.angularDisparityDeg(base, 2.0f, 3.2f)
        val halfDisparity = Stereo3DTuner.angularDisparityDeg(half, 2.0f, 3.2f)
        val doubleDisparity = Stereo3DTuner.angularDisparityDeg(double, 2.0f, 3.2f)
        val flatDisparity = Stereo3DTuner.angularDisparityDeg(flat, 2.0f, 3.2f)

        assertEquals(baseDisparity * 0.5f, halfDisparity, 1e-4f)
        assertEquals(baseDisparity * 2f, doubleDisparity, 1e-4f)
        assertEquals(0f, flatDisparity, 1e-4f)
    }

    @Test
    fun angularDisparity_swapEyesInvertsDepthAroundConvergence() {
        val base = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 1f)
        val swapped = base.copy(swapEyes = true)
        val normalNear = Stereo3DTuner.angularDisparityDeg(base, 2.0f, 3.2f)
        val swappedNear = Stereo3DTuner.angularDisparityDeg(swapped, 2.0f, 3.2f)
        assertEquals(-normalNear, swappedNear, 1e-4f)
        assertTrue(swappedNear < 0f)

        val normalFar = Stereo3DTuner.angularDisparityDeg(base, 8.0f, 3.2f)
        val swappedFar = Stereo3DTuner.angularDisparityDeg(swapped, 8.0f, 3.2f)
        assertEquals(-normalFar, swappedFar, 1e-4f)
        assertTrue(swappedFar > 0f)
    }

    @Test
    fun angularDisparity_convergenceAnchorsZeroParallax() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 2.5f, depthGain = 1f)
        val atConvergence = Stereo3DTuner.angularDisparityDeg(calibration, 2.5f, 3.2f)
        assertEquals(0f, atConvergence, 1e-4f)
        assertEquals(StereoDisparityDirection.ZERO, Stereo3DTuner.validateComfort(calibration, 2.5f, 3.2f).direction)

        val atScreen = Stereo3DTuner.angularDisparityDeg(calibration, 3.2f, 3.2f)
        assertEquals(1.127974f - 1.443777f, atScreen, 0.0005f)
        assertTrue(atScreen < 0f)

        val nearerThanConvergence = Stereo3DTuner.angularDisparityDeg(calibration, 2.0f, 3.2f)
        assertEquals(1.804668f - 1.443777f, nearerThanConvergence, 0.0005f)
        assertTrue(nearerThanConvergence > 0f)

        val flat = calibration.copy(depthGain = 0f)
        assertEquals(0f, Stereo3DTuner.angularDisparityDeg(flat, 3.2f, 3.2f), 1e-4f)
    }

    // ── Comfort validation ──────────────────────────────────────────────────

    @Test
    fun validateComfort_rejectsExcessiveCrossedDisparity() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 1f)
        val validation = Stereo3DTuner.validateComfort(calibration, 1.0f, 3.2f)

        assertFalse(validation.isComfortable)
        assertEquals(StereoDisparityDirection.CROSSED, validation.direction)
        assertEquals(3.608441f - 1.127974f, validation.signedDisparityDeg, 0.001f)
        assertEquals(validation.absoluteDisparityDeg, validation.signedDisparityDeg, 1e-4f)
        assertEquals(1.2f, validation.comfortLimitDeg, 0f)
        assertEquals(validation.absoluteDisparityDeg - 1.2f, validation.excessDeg, 1e-4f)
        assertTrue(validation.excessDeg > 1.2f)
        assertEquals(1.127974f, validation.accommodationAngleDeg, 0.001f)
        assertTrue(validation.suggestedDepthGain < calibration.depthGain)
    }

    @Test
    fun validateComfort_acceptsModerateUncrossedDisparity() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 1f)
        val validation = Stereo3DTuner.validateComfort(calibration, 5.0f, 3.2f)

        assertTrue(validation.isComfortable)
        assertEquals(StereoDisparityDirection.UNCROSSED, validation.direction)
        assertEquals(0.721917f - 1.127974f, validation.signedDisparityDeg, 0.001f)
        assertEquals(0f, validation.excessDeg, 1e-5f)
        assertEquals(calibration.depthGain, validation.suggestedDepthGain, 0f)
        assertTrue(Stereo3DTuner.isWithinComfortZone(calibration, 5.0f, 3.2f))
    }

    @Test
    fun comfortZone_honorsPlusMinusOnePointTwoDegreeBudget() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 2.5f, depthGain = 1f)
        val zone = Stereo3DTuner.comfortZone(calibration, screenDistanceMeters = 2.5f)

        assertFalse(zone.isEmpty)
        assertEquals(1.36509f, zone.nearMeters, 0.005f)
        assertEquals(14.8071f, zone.farMeters, 0.05f)
        assertFalse(zone.isUnboundedFar)
        assertTrue(zone.contains(2.5f))
        assertFalse(zone.contains(1.0f))
        assertFalse(zone.contains(30f))

        val nearValidation = Stereo3DTuner.validateComfort(calibration, zone.nearMeters, 2.5f)
        assertTrue(nearValidation.absoluteDisparityDeg <= 1.2005f)
        assertEquals(1.2f, nearValidation.absoluteDisparityDeg, 0.002f)

        val farValidation = Stereo3DTuner.validateComfort(calibration, zone.farMeters, 2.5f)
        assertEquals(-1.2f, farValidation.signedDisparityDeg, 0.002f)

        val closerValidation = Stereo3DTuner.validateComfort(calibration, 1.0f, 2.5f)
        assertFalse(closerValidation.isComfortable)
        assertEquals(3.608441f - 1.443777f, closerValidation.signedDisparityDeg, 0.002f)
    }

    @Test
    fun comfortZone_wideScreenHasUnboundedFarAtDefaultIpd() {
        val calibration = StereoCalibration()
        val zone = Stereo3DTuner.comfortZone(calibration, screenDistanceMeters = 3.2f)
        assertEquals(1.55033f, zone.nearMeters, 0.005f)
        assertTrue(zone.isUnboundedFar)
        assertTrue(zone.farMeters.isInfinite())
        assertTrue(zone.contains(100f))
        assertFalse(zone.contains(1.2f))
    }

    @Test
    fun clampDepthGainToComfort_bringsPopoutUnderBudget() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 1f)
        val target = 0.5f
        val before = Stereo3DTuner.validateComfort(calibration, target, 3.2f)
        assertFalse(before.isComfortable)
        assertEquals(6.081766f, before.signedDisparityDeg, 0.002f)

        val clamped = Stereo3DTuner.clampDepthGainToComfort(calibration, target, 3.2f)
        assertTrue(clamped.depthGain > 0.19f)
        assertTrue(clamped.depthGain < 0.20f)
        val after = Stereo3DTuner.validateComfort(clamped, target, 3.2f)
        assertTrue(after.isComfortable)
        assertTrue(after.absoluteDisparityDeg <= 1.2f)
        assertEquals(1.2f, after.absoluteDisparityDeg, 0.01f)
        assertEquals(0.1973f, clamped.depthGain, 0.003f)
    }

    @Test
    fun clampDepthGainToComfort_leavesComfortableCalibrationUntouched() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 0.4f)
        val result = Stereo3DTuner.clampDepthGainToComfort(calibration, 1.0f, 3.2f)
        assertTrue(Stereo3DTuner.isWithinComfortZone(result, 1.0f, 3.2f))
        assertEquals(calibration, result)
    }

    @Test
    fun enforceComfort_clampsConvergenceGainAndSubtitlePopout() {
        val wild = StereoCalibration(
            ipdMm = 63f,
            convergenceMeters = 0.8f,
            depthGain = 2f,
            swapEyes = false,
            subtitlePopoutMeters = 2.2f,
        )
        val screen = 3.2f
        val safe = Stereo3DTuner.enforceComfort(wild, screen, targetDepthMeters = 0.5f)

        assertEquals(0.8f, safe.convergenceMeters, 0f)
        assertTrue(Stereo3DTuner.isWithinComfortZone(safe, safe.convergenceMeters, screen))
        assertTrue(Stereo3DTuner.isWithinComfortZone(safe, 0.5f, screen))
        assertTrue(Stereo3DTuner.validateSubtitleComfort(safe, screen).isComfortable)
        assertTrue(safe.depthGain <= wild.depthGain)
        assertTrue(Stereo3DTuner.maxComfortableSubtitlePopoutMeters(safe, screen) > 0f)

        val popoutOnly = Stereo3DTuner.enforceComfort(
            StereoCalibration(convergenceMeters = 3.2f, depthGain = 1f, subtitlePopoutMeters = 2.2f),
            screen,
        )
        assertTrue(popoutOnly.subtitlePopoutMeters < 2.2f)
        assertEquals(1.64967f, popoutOnly.subtitlePopoutMeters, 0.02f)
        assertTrue(Stereo3DTuner.validateSubtitleComfort(popoutOnly, screen).isComfortable)
    }

    @Test
    fun enforceComfort_swapEyesStillProducesComfortableResult() {
        val wild = StereoCalibration(
            ipdMm = 63f,
            convergenceMeters = 2.0f,
            depthGain = 1.5f,
            swapEyes = true,
            subtitlePopoutMeters = 0.9f,
        )
        val screen = 2.5f
        val safe = Stereo3DTuner.enforceComfort(wild, screen, targetDepthMeters = 4.0f)
        assertTrue(Stereo3DTuner.isWithinComfortZone(safe, 4.0f, screen))
        assertTrue(Stereo3DTuner.validateSubtitleComfort(safe, screen).isComfortable)
        assertTrue(safe.swapEyes)
    }

    @Test
    fun sourceComfortRange_mapsContentDepthsIntoApparentWindow() {
        val screen = 2.5f
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 2.5f, depthGain = 1f)
        val apparent = Stereo3DTuner.comfortZone(calibration, screen)
        val source = Stereo3DTuner.sourceComfortRange(calibration)

        assertEquals(apparent.nearMeters, source.nearMeters, 0.01f)
        assertEquals(apparent.farMeters, source.farMeters, 0.05f)

        val gentle = calibration.copy(depthGain = 0.5f)
        val gentleRange = Stereo3DTuner.sourceComfortRange(gentle)
        assertTrue(gentleRange.nearMeters < apparent.nearMeters)
        assertTrue(gentleRange.farMeters >= apparent.farMeters)
        assertEquals(0.939f, gentleRange.nearMeters, 0.02f)
    }

    @Test
    fun sourceComfortRange_tracksConvergenceDepthAndWidensAtFlatGain() {
        val broken = StereoCalibration(ipdMm = 63f, convergenceMeters = 0.8f, depthGain = 1f)
        val range = Stereo3DTuner.sourceComfortRange(broken)
        assertFalse(range.isEmpty)
        assertTrue(range.contains(0.8f))
        assertFalse(range.contains(5.0f))
        assertTrue(range.contains(0.8f))
        assertEquals(0.632f, range.nearMeters, 0.02f)
        assertEquals(1.090f, range.farMeters, 0.02f)

        val flat = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 0f)
        val flatRange = Stereo3DTuner.sourceComfortRange(flat)
        assertFalse(flatRange.isEmpty)
        assertEquals(Stereo3DTuner.MIN_TARGET_DISTANCE_METERS, flatRange.nearMeters, 0f)
        assertTrue(flatRange.isUnboundedFar)
    }

    // ── Subtitle pop-out ────────────────────────────────────────────────────

    @Test
    fun subtitleComfort_defaultPopoutIsFusable() {
        val calibration = StereoCalibration()
        assertEquals(2.85f, Stereo3DTuner.subtitleDepthMeters(calibration, 3.2f), 0.001f)
        val validation = Stereo3DTuner.validateSubtitleComfort(calibration, 3.2f)
        assertTrue(validation.isComfortable)
        assertEquals(0.138512f, validation.signedDisparityDeg, 0.002f)
        assertEquals(0.35f, Stereo3DTuner.safeSubtitlePopoutMeters(calibration, 3.2f), 0.001f)
    }

    @Test
    fun subtitlePopout_excessiveDepthIsClampedToComfortMaximum() {
        val calibration = StereoCalibration(subtitlePopoutMeters = 2.0f)
        val screen = 3.2f
        val before = Stereo3DTuner.validateSubtitleComfort(calibration, screen)
        assertFalse(before.isComfortable)

        val maxPopout = Stereo3DTuner.maxComfortableSubtitlePopoutMeters(calibration, screen)
        assertEquals(3.2f - 1.55033f, maxPopout, 0.01f)
        assertTrue(maxPopout > 1.5f && maxPopout < 1.8f)

        val safePopout = Stereo3DTuner.safeSubtitlePopoutMeters(calibration, screen)
        assertEquals(maxPopout, safePopout, 0.001f)
        val clampedCalibration = calibration.copy(subtitlePopoutMeters = safePopout)
        val after = Stereo3DTuner.validateSubtitleComfort(clampedCalibration, screen)
        assertTrue(after.isComfortable)
        assertEquals(1.2f, after.signedDisparityDeg, 0.02f)
    }

    @Test
    fun subtitleDepth_neverCloserThanMinimumTargetDistance() {
        val calibration = StereoCalibration(subtitlePopoutMeters = 2.5f)
        val depth = Stereo3DTuner.subtitleDepthMeters(calibration, screenDistanceMeters = 1.5f)
        assertEquals(Stereo3DTuner.MIN_TARGET_DISTANCE_METERS, depth, 0f)
    }

    // ── Auto format detection ───────────────────────────────────────────────

    @Test
    fun detectFormat_recognizesExplicitHalfFullFilenameMarkers() {
        val hsbs = Stereo3DTuner.detectFormat(fileName = "Dune.Part.Two.2024.1080p.HSBS.DTS.mkv")
        assertEquals(StereoPackingFormat.HALF_SBS, hsbs.format)
        assertTrue(hsbs.confidence > 0.9f)

        val fsbs = Stereo3DTuner.detectFormat(fileName = "Avatar.2022.Full-SBS.2160p.mkv")
        assertEquals(StereoPackingFormat.FULL_SBS, fsbs.format)
        assertTrue(fsbs.confidence > 0.9f)

        val hou = Stereo3DTuner.detectFormat(fileName = "Movie.HOU.mkv")
        assertEquals(StereoPackingFormat.HALF_OU, hou.format)
        val fou = Stereo3DTuner.detectFormat(fileName = "Movie_FOU_1080p.mkv")
        assertEquals(StereoPackingFormat.FULL_OU, fou.format)
        assertTrue(fou.confidence > 0.9f)
    }

    @Test
    fun detectFormat_genericSbsDisambiguatedByResolution() {
        val half = Stereo3DTuner.detectFormat(
            fileName = "Movie.2024.1080p.SBS.mkv",
            width = 1920,
            height = 1200,
        )
        assertEquals(StereoPackingFormat.HALF_SBS, half.format)
        assertTrue(half.confidence >= 0.8f)

        val full = Stereo3DTuner.detectFormat(
            fileName = "Movie.2024.1080p.SBS.mkv",
            width = 3840,
            height = 1200,
        )
        assertEquals(StereoPackingFormat.FULL_SBS, full.format)
        assertTrue(full.confidence >= 0.8f)

        val unknown = Stereo3DTuner.detectFormat(fileName = "Movie.SBS.mkv")
        assertEquals(StereoPackingFormat.FULL_SBS, unknown.format)
        assertEquals(0.6f, unknown.confidence, 0.001f)

        val sideBySide = Stereo3DTuner.detectFormat(
            fileName = "Movie.Side.By.Side.1080p.mkv",
            width = 1920,
            height = 1080,
        )
        assertEquals(StereoPackingFormat.HALF_SBS, sideBySide.format)
    }

    @Test
    fun detectFormat_genericOuDisambiguatedByResolution() {
        val half = Stereo3DTuner.detectFormat(
            fileName = "Movie.2024.OU.mkv",
            width = 1920,
            height = 1200,
        )
        assertEquals(StereoPackingFormat.HALF_OU, half.format)

        val full = Stereo3DTuner.detectFormat(
            fileName = "Movie.2024.OU.mkv",
            width = 1920,
            height = 2400,
        )
        assertEquals(StereoPackingFormat.FULL_OU, full.format)

        val unknown = Stereo3DTuner.detectFormat(fileName = "Movie.OU.mkv")
        assertEquals(StereoPackingFormat.FULL_OU, unknown.format)
        assertEquals(0.6f, unknown.confidence, 0.001f)

        val overUnder = Stereo3DTuner.detectFormat(
            fileName = "Feature.Over-Under.2160p.mkv",
            width = 1920,
            height = 2160,
        )
        assertEquals(StereoPackingFormat.FULL_OU, overUnder.format)

        val topBottom = Stereo3DTuner.detectFormat(
            fileName = "Feature.Top.Bottom.mkv",
            width = 1920,
            height = 1200,
        )
        assertEquals(StereoPackingFormat.HALF_OU, topBottom.format)
    }

    @Test
    fun detectFormat_resolutionOnlyMetadataInfersPacking() {
        val fullSbs = Stereo3DTuner.detectFormat(width = 3840, height = 1200)
        assertEquals(StereoPackingFormat.FULL_SBS, fullSbs.format)
        assertEquals(0.8f, fullSbs.confidence, 0.001f)

        val fullSbsUhd = Stereo3DTuner.detectFormat(width = 3840, height = 1080)
        assertEquals(StereoPackingFormat.FULL_SBS, fullSbsUhd.format)

        val fullOu = Stereo3DTuner.detectFormat(width = 1920, height = 2400)
        assertEquals(StereoPackingFormat.FULL_OU, fullOu.format)
        assertEquals(0.8f, fullOu.confidence, 0.001f)

        val fullOuUhd = Stereo3DTuner.detectFormat(width = 1920, height = 2160)
        assertEquals(StereoPackingFormat.FULL_OU, fullOuUhd.format)

        val mono = Stereo3DTuner.detectFormat(width = 1920, height = 1200)
        assertEquals(StereoPackingFormat.MONO, mono.format)
        assertEquals(0.7f, mono.confidence, 0.001f)
    }

    @Test
    fun detectFormat_multiViewHevcMetadataWins() {
        val byFlag = Stereo3DTuner.detectFormat(
            fileName = "Movie.2024.1080p.SBS.mkv",
            width = 1920,
            height = 1080,
            multiViewHevc = true,
        )
        assertEquals(StereoPackingFormat.MV_HEVC_DUAL, byFlag.format)
        assertEquals(1f, byFlag.confidence, 0f)

        val byName = Stereo3DTuner.detectFormat(fileName = "Apple.Immersive.MV-HEVC.2160p.mov")
        assertEquals(StereoPackingFormat.MV_HEVC_DUAL, byName.format)
        assertTrue(byName.confidence > 0.9f)

        val byMultiView = Stereo3DTuner.detectFormat(fileName = "Movie_MULTIVIEW_1080p.mkv")
        assertEquals(StereoPackingFormat.MV_HEVC_DUAL, byMultiView.format)
    }

    @Test
    fun detectFormat_monoMarkersAndDefaults() {
        val mono = Stereo3DTuner.detectFormat(fileName = "Documentary.3D.MONO.1080p.mkv", width = 1920, height = 1200)
        assertEquals(StereoPackingFormat.MONO, mono.format)
        assertTrue(mono.confidence > 0.9f)

        val plain2d = Stereo3DTuner.detectFormat(fileName = "Movie.2D.2024.mkv")
        assertEquals(StereoPackingFormat.MONO, plain2d.format)

        val nothing = Stereo3DTuner.detectFormat()
        assertEquals(StereoPackingFormat.MONO, nothing.format)
        assertEquals(0.4f, nothing.confidence, 0.001f)

        val blank = Stereo3DTuner.detectFormatFromText("   ")
        assertEquals(StereoPackingFormat.MONO, blank.format)

        val ordinary = Stereo3DTuner.detectFormat(fileName = "Movie.Top.Gun.Maverick.2022.1080p.mkv", width = 1920, height = 1080)
        assertEquals(StereoPackingFormat.MONO, ordinary.format)
    }

    @Test
    fun detectFormat_parsesEmbeddedResolutionAndTextMetadata() {
        assertEquals(3840 to 1200, Stereo3DTuner.parseResolutionMetadata("3840x1200"))
        assertEquals(1920 to 1080, Stereo3DTuner.parseResolutionMetadata("1920×1080"))
        assertEquals(3840 to 1200, Stereo3DTuner.parseResolutionMetadata("Dune.2024.3840x1200.HSBS.mkv"))
        assertNull(Stereo3DTuner.parseResolutionMetadata("no resolution here"))
        assertNull(Stereo3DTuner.parseResolutionMetadata(null))
        assertNull(Stereo3DTuner.parseResolutionMetadata(""))

        val embedded = Stereo3DTuner.detectFormat(fileName = "Clip.3840x1200.mkv")
        assertEquals(StereoPackingFormat.FULL_SBS, embedded.format)

        val rawSbs = Stereo3DTuner.detectFormatFromText("3840x1200")
        assertEquals(StereoPackingFormat.FULL_SBS, rawSbs.format)

        val rawOu = Stereo3DTuner.detectFormatFromText("1920x2400")
        assertEquals(StereoPackingFormat.FULL_OU, rawOu.format)

        val rawMono = Stereo3DTuner.detectFormatFromText("1920x1200")
        assertEquals(StereoPackingFormat.MONO, rawMono.format)

        val combined = Stereo3DTuner.detectFormatFromText("Movie.3840x1200.HSBS.mkv")
        assertEquals(StereoPackingFormat.HALF_SBS, combined.format)

        val ouText = Stereo3DTuner.detectFormatFromText("Feature.1920x1200.OU.mkv")
        assertEquals(StereoPackingFormat.HALF_OU, ouText.format)
    }

    @Test
    fun detectFormat_multiViewFilenameWithDisplayResolutionStillDualStream() {
        val detection = Stereo3DTuner.detectFormatFromText("Apple.Immersive.MVHEVC.1920x1200.mov")
        assertEquals(StereoPackingFormat.MV_HEVC_DUAL, detection.format)
        assertNotNull(detection.reason)
        assertTrue(detection.reason.contains("multi-view", ignoreCase = true))
    }

    @Test
    fun comfortValidation_directionBoundaryAndTolerance() {
        val calibration = StereoCalibration(ipdMm = 63f, convergenceMeters = 3.2f, depthGain = 1f)
        val nearLimit = Stereo3DTuner.comfortZone(calibration, 3.2f).nearMeters
        val atLimit = Stereo3DTuner.validateComfort(calibration, nearLimit, 3.2f)
        assertTrue(atLimit.isComfortable)
        assertTrue(abs(atLimit.signedDisparityDeg - 1.2f) < 0.002f)
        assertTrue(atLimit.excessDeg <= 0.002f)

        val slightlyInside = Stereo3DTuner.validateComfort(calibration, nearLimit + 0.05f, 3.2f)
        assertTrue(slightlyInside.isComfortable)
        assertTrue(slightlyInside.signedDisparityDeg < 1.2f)

        val slightlyOutside = Stereo3DTuner.validateComfort(calibration, nearLimit - 0.05f, 3.2f)
        assertFalse(slightlyOutside.isComfortable)
        assertTrue(slightlyOutside.signedDisparityDeg > 1.2f)
        assertTrue(slightlyOutside.excessDeg > 0f)
    }
}
