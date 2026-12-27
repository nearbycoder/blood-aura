package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OpticalCalibrationWizardTest {

    private fun profile(
        ipdMm: Float = 63f,
        insert: Boolean = false,
        eyeReliefMm: Float = 18f,
        leftOffset: Float = 0f,
        rightOffset: Float = 0f,
        vergenceDeg: Float = 0f,
    ): OpticalCalibrationProfile = OpticalCalibrationProfile(
        ipdMm = ipdMm,
        prescriptionInsertEnabled = insert,
        eyeReliefMm = eyeReliefMm,
        verticalOffsetPxLeft = leftOffset,
        verticalOffsetPxRight = rightOffset,
        horizontalVergenceTrimDeg = vergenceDeg,
    )

    // ── Profile defaults & sanitisation ─────────────────────────────────────

    @Test
    fun defaultProfileMatchesNominalAuraOptics() {
        val p = OpticalCalibrationProfile()
        assertEquals(63f, p.ipdMm, 0f)
        assertFalse(p.prescriptionInsertEnabled)
        assertEquals(0f, p.leftSphereDiopters, 0f)
        assertEquals(0f, p.rightSphereDiopters, 0f)
        assertEquals(0f, p.leftCylinderDiopters, 0f)
        assertEquals(0f, p.rightCylinderDiopters, 0f)
        assertEquals(0f, p.leftAxisDeg, 0f)
        assertEquals(0f, p.rightAxisDeg, 0f)
        assertEquals(0f, p.verticalOffsetPxLeft, 0f)
        assertEquals(0f, p.verticalOffsetPxRight, 0f)
        assertEquals(0f, p.horizontalVergenceTrimDeg, 0f)
        assertEquals(18f, p.eyeReliefMm, 0f)
        assertTrue(p.chromaticFringeCorrectionRgb.isNeutral)
        assertFalse(p.hasRefractiveCorrection)
        assertFalse(p.hasLeftAstigmatism)
        assertFalse(p.hasRightAstigmatism)
        assertEquals(p, p.sanitized())
    }

    @Test
    fun sanitizeClampsIpdToHardwareRange() {
        assertEquals(78f, OpticalCalibrationProfile(ipdMm = 120f).sanitized().ipdMm, 0f)
        assertEquals(52f, OpticalCalibrationProfile(ipdMm = 30f).sanitized().ipdMm, 0f)
        assertEquals(52f, OpticalCalibrationProfile(ipdMm = 52f).sanitized().ipdMm, 0f)
        assertEquals(78f, OpticalCalibrationProfile(ipdMm = 78f).sanitized().ipdMm, 0f)
    }

    @Test
    fun sanitizeClampsSpheresAndCylinders() {
        val p = OpticalCalibrationProfile(
            leftSphereDiopters = -25f,
            rightSphereDiopters = 20f,
            leftCylinderDiopters = -15f,
            rightCylinderDiopters = 15f,
        ).sanitized()
        assertEquals(-10f, p.leftSphereDiopters, 0f)
        assertEquals(6f, p.rightSphereDiopters, 0f)
        assertEquals(-6f, p.leftCylinderDiopters, 0f)
        assertEquals(6f, p.rightCylinderDiopters, 0f)
    }

    @Test
    fun sanitizeNormalisesCylinderAxis() {
        val p = OpticalCalibrationProfile(
            leftAxisDeg = -10f,
            rightAxisDeg = 190f,
        ).sanitized()
        assertEquals(170f, p.leftAxisDeg, 1e-4f)
        assertEquals(10f, p.rightAxisDeg, 1e-4f)
        assertEquals(0f, OpticalCalibrationProfile(leftAxisDeg = 180f).sanitized().leftAxisDeg, 1e-4f)
        assertEquals(90f, OpticalCalibrationProfile(leftAxisDeg = 450f).sanitized().leftAxisDeg, 1e-4f)
    }

    @Test
    fun sanitizeClampsVerticalOffsetsVergenceAndEyeRelief() {
        val p = OpticalCalibrationProfile(
            verticalOffsetPxLeft = 200f,
            verticalOffsetPxRight = -200f,
            horizontalVergenceTrimDeg = 9f,
            eyeReliefMm = 99f,
        ).sanitized()
        assertEquals(40f, p.verticalOffsetPxLeft, 0f)
        assertEquals(-40f, p.verticalOffsetPxRight, 0f)
        assertEquals(1.5f, p.horizontalVergenceTrimDeg, 0f)
        assertEquals(24f, p.eyeReliefMm, 0f)

        val low = OpticalCalibrationProfile(
            verticalOffsetPxLeft = -200f,
            horizontalVergenceTrimDeg = -9f,
            eyeReliefMm = 1f,
        ).sanitized()
        assertEquals(-40f, low.verticalOffsetPxLeft, 0f)
        assertEquals(-1.5f, low.horizontalVergenceTrimDeg, 0f)
        assertEquals(12f, low.eyeReliefMm, 0f)
    }

    @Test
    fun sanitizeReplacesNonFiniteValuesWithDefaults() {
        val p = OpticalCalibrationProfile(
            ipdMm = Float.NaN,
            leftSphereDiopters = Float.POSITIVE_INFINITY,
            rightSphereDiopters = Float.NEGATIVE_INFINITY,
            leftCylinderDiopters = Float.NaN,
            rightCylinderDiopters = Float.NaN,
            leftAxisDeg = Float.NaN,
            rightAxisDeg = Float.POSITIVE_INFINITY,
            verticalOffsetPxLeft = Float.NaN,
            verticalOffsetPxRight = Float.NEGATIVE_INFINITY,
            horizontalVergenceTrimDeg = Float.NaN,
            eyeReliefMm = Float.NaN,
        ).sanitized()
        assertEquals(63f, p.ipdMm, 0f)
        assertEquals(0f, p.leftSphereDiopters, 0f)
        assertEquals(0f, p.rightSphereDiopters, 0f)
        assertEquals(0f, p.leftCylinderDiopters, 0f)
        assertEquals(0f, p.rightCylinderDiopters, 0f)
        assertEquals(0f, p.leftAxisDeg, 0f)
        assertEquals(0f, p.rightAxisDeg, 0f)
        assertEquals(0f, p.verticalOffsetPxLeft, 0f)
        assertEquals(0f, p.verticalOffsetPxRight, 0f)
        assertEquals(0f, p.horizontalVergenceTrimDeg, 0f)
        assertEquals(18f, p.eyeReliefMm, 0f)
    }

    @Test
    fun chromaticCorrectionSanitisesEachChannel() {
        val raw = ChromaticFringeCorrectionRgb(redScale = 2f, greenScale = 0.1f, blueScale = Float.NaN)
        val clean = raw.sanitized()
        assertEquals(1.10f, clean.redScale, 1e-4f)
        assertEquals(0.90f, clean.greenScale, 1e-4f)
        assertEquals(1f, clean.blueScale, 0f)
        assertFalse(clean.isNeutral)
    }

    @Test
    fun chromaticCorrectionExposesNamedChannelScale() {
        val correction = ChromaticFringeCorrectionRgb(0.98f, 1.0f, 1.02f)
        assertEquals(0.98f, correction.scaleFor("r"), 0f)
        assertEquals(1.0f, correction.scaleFor("green"), 0f)
        assertEquals(1.02f, correction.scaleFor("blue"), 0f)
        assertEquals(1.0f, correction.scaleFor("alpha"), 0f)
        assertTrue(ChromaticFringeCorrectionRgb.NEUTRAL.isNeutral)
    }

    @Test
    fun prescriptionFlagsReflectInsertAndPower() {
        val off = OpticalCalibrationProfile(
            prescriptionInsertEnabled = false,
            leftSphereDiopters = -3f,
            rightCylinderDiopters = -1.5f,
        )
        assertFalse(off.hasRefractiveCorrection)
        assertFalse(off.hasRightAstigmatism)

        val on = OpticalCalibrationProfile(
            prescriptionInsertEnabled = true,
            leftSphereDiopters = -3f,
            rightCylinderDiopters = -1.5f,
            rightAxisDeg = 90f,
        )
        assertTrue(on.hasRefractiveCorrection)
        assertTrue(on.hasRightAstigmatism)
        assertFalse(on.hasLeftAstigmatism)
    }

    // ── Step state machine enum ─────────────────────────────────────────────

    @Test
    fun calibrationStepChainMatchesFiveStepFlow() {
        assertEquals(
            listOf(
                "WELCOME_FIT",
                "NOSEPAD_VERTICAL",
                "IPD_VERNIER",
                "EDGE_SHARPNESS_PADDING",
                "COMFORT_VERIFY",
                "COMPLETE",
            ),
            CalibrationStep.entries.map { it.name },
        )
        assertEquals(6, CalibrationStep.STATE_COUNT)
        assertEquals(5, CalibrationStep.INTERACTIVE_STEP_COUNT)
        assertEquals(CalibrationStep.NOSEPAD_VERTICAL, CalibrationStep.WELCOME_FIT.next)
        assertEquals(CalibrationStep.IPD_VERNIER, CalibrationStep.NOSEPAD_VERTICAL.next)
        assertEquals(CalibrationStep.EDGE_SHARPNESS_PADDING, CalibrationStep.IPD_VERNIER.next)
        assertEquals(CalibrationStep.COMFORT_VERIFY, CalibrationStep.EDGE_SHARPNESS_PADDING.next)
        assertEquals(CalibrationStep.COMPLETE, CalibrationStep.COMFORT_VERIFY.next)
        assertNull(CalibrationStep.COMPLETE.next)
        assertNull(CalibrationStep.WELCOME_FIT.previous)
        assertEquals(CalibrationStep.WELCOME_FIT, CalibrationStep.NOSEPAD_VERTICAL.previous)
    }

    @Test
    fun calibrationStepProgressAndFlags() {
        assertEquals(0f, CalibrationStep.WELCOME_FIT.progressFraction, 1e-6f)
        assertEquals(0.2f, CalibrationStep.NOSEPAD_VERTICAL.progressFraction, 1e-6f)
        assertEquals(0.4f, CalibrationStep.IPD_VERNIER.progressFraction, 1e-6f)
        assertEquals(0.6f, CalibrationStep.EDGE_SHARPNESS_PADDING.progressFraction, 1e-6f)
        assertEquals(0.8f, CalibrationStep.COMFORT_VERIFY.progressFraction, 1e-6f)
        assertEquals(1f, CalibrationStep.COMPLETE.progressFraction, 1e-6f)
        assertTrue(CalibrationStep.COMPLETE.isCompletion)
        assertFalse(CalibrationStep.WELCOME_FIT.isCompletion)
        assertFalse(CalibrationStep.WELCOME_FIT.canRetreat)
        assertTrue(CalibrationStep.WELCOME_FIT.canAdvance)
        assertFalse(CalibrationStep.COMPLETE.canAdvance)
        assertTrue(CalibrationStep.COMPLETE.canRetreat)
        assertTrue(CalibrationStep.entries.all { it.displayName.isNotBlank() && it.instruction.isNotBlank() })
    }

    @Test
    fun calibrationStepFromNameIsTolerant() {
        assertEquals(CalibrationStep.IPD_VERNIER, CalibrationStep.fromName("IPD_VERNIER"))
        assertEquals(CalibrationStep.IPD_VERNIER, CalibrationStep.fromName(" ipd_vernier "))
        assertNull(CalibrationStep.fromName("NOT_A_STEP"))
    }

    // ── Optical math: eye box ───────────────────────────────────────────────

    @Test
    fun opticalConstantsMatchAuraPanelGeometry() {
        assertEquals(1920f, OpticalCalibrationMath.PANEL_WIDTH_PX, 0f)
        assertEquals(1200f, OpticalCalibrationMath.PANEL_HEIGHT_PX, 0f)
        assertEquals(32f, OpticalCalibrationMath.PPD, 0f)
        assertEquals(AuraHardwareProfile.FOV_HORIZONTAL_DEG, OpticalCalibrationMath.FOV_HORIZONTAL_DEG, 0f)
        assertEquals(AuraHardwareProfile.FOV_VERTICAL_DEG, OpticalCalibrationMath.FOV_VERTICAL_DEG, 0f)
        assertEquals(50.93f, OpticalCalibrationMath.PX_PER_MM, 0.05f)
    }

    @Test
    fun eyeBoxShiftIsZeroAtNominalIpd() {
        val shift = OpticalCalibrationMath.eyeBoxShift(profile(ipdMm = 63f))
        assertEquals(0f, shift.totalShiftPx, 0f)
        assertEquals(0f, shift.leftEyeShiftPx, 0f)
        assertEquals(0f, shift.rightEyeShiftPx, 0f)
        assertTrue(shift.isNeutral)
    }

    @Test
    fun eyeBoxShiftFollowsLinearIpdDelta() {
        val pxPerMm = OpticalCalibrationMath.PX_PER_MM
        val wide = OpticalCalibrationMath.effectiveEyeBoxShiftPx(profile(ipdMm = 73f))
        assertEquals(10f * pxPerMm, wide, 1e-3f)
        val narrow = OpticalCalibrationMath.effectiveEyeBoxShiftPx(profile(ipdMm = 55f))
        assertEquals(-8f * pxPerMm, narrow, 1e-3f)
        assertTrue(wide > 0f)
        assertTrue(narrow < 0f)
    }

    @Test
    fun eyeBoxShiftIsAntisymmetricPerEye() {
        val shift = OpticalCalibrationMath.eyeBoxShift(profile(ipdMm = 70f))
        assertEquals(-shift.totalShiftPx / 2f, shift.leftEyeShiftPx, 1e-4f)
        assertEquals(shift.totalShiftPx / 2f, shift.rightEyeShiftPx, 1e-4f)
        assertEquals(-shift.rightEyeShiftPx, shift.leftEyeShiftPx, 1e-4f)
        assertFalse(shift.isNeutral)
    }

    @Test
    fun eyeBoxShiftClampsOutOfRangeIpd() {
        val extreme = OpticalCalibrationMath.effectiveEyeBoxShiftPx(profile(ipdMm = 999f))
        val max = OpticalCalibrationMath.effectiveEyeBoxShiftPx(profile(ipdMm = 78f))
        assertEquals(max, extreme, 1e-3f)
    }

    @Test
    fun verticalAlignmentDeltaAndTolerance() {
        assertEquals(0f, OpticalCalibrationMath.verticalAlignmentDeltaPx(profile()), 0f)
        assertTrue(OpticalCalibrationMath.isVerticallyAligned(profile(leftOffset = 10f, rightOffset = 10.5f)))
        assertEquals(
            -5f,
            OpticalCalibrationMath.verticalAlignmentDeltaPx(profile(leftOffset = 10f, rightOffset = 15f)),
            0f,
        )
        assertFalse(OpticalCalibrationMath.isVerticallyAligned(profile(leftOffset = 10f, rightOffset = 15f)))
    }

    @Test
    fun vergenceTrimPxScalesWithPpd() {
        assertEquals(0f, OpticalCalibrationMath.vergenceTrimPx(profile(vergenceDeg = 0f)), 0f)
        assertEquals(32f, OpticalCalibrationMath.vergenceTrimPx(profile(vergenceDeg = 1f)), 1e-3f)
        assertEquals(-48f, OpticalCalibrationMath.vergenceTrimPx(profile(vergenceDeg = -1.5f)), 1e-3f)
        assertEquals(48f, OpticalCalibrationMath.vergenceTrimPx(profile(vergenceDeg = 9f)), 1e-3f)
    }

    // ── Optical math: safe HUD viewport ──────────────────────────────────────

    @Test
    fun safeViewportDefaultsMatchComfortConeMargins() {
        val rect = OpticalCalibrationMath.safeHudViewport(profile())
        assertEquals(115.70f, rect.left, 0.05f)
        assertEquals(115.70f, 1920f - rect.right, 0.05f)
        assertEquals(98.77f, rect.top, 0.05f)
        assertEquals(98.77f, 1200f - rect.bottom, 0.05f)
        assertTrue(rect.isValid)
        assertTrue(rect.contains(960f, 600f))
        assertEquals(960f, rect.centerX, 1e-3f)
        assertEquals(600f, rect.centerY, 1e-3f)
    }

    @Test
    fun increasedEyeReliefShrinksSafeViewport() {
        val near = OpticalCalibrationMath.safeHudViewport(profile(eyeReliefMm = 18f))
        val far = OpticalCalibrationMath.safeHudViewport(profile(eyeReliefMm = 24f))
        assertTrue(far.left > near.left)
        assertTrue(far.right < near.right)
        assertTrue(far.top > near.top)
        assertTrue(far.bottom < near.bottom)
        assertTrue(far.width < near.width)
        assertTrue(far.height < near.height)
        assertEquals(6f * OpticalCalibrationMath.EXTRA_MARGIN_X_PX_PER_MM, far.left - near.left, 1e-3f)
        assertEquals(6f * OpticalCalibrationMath.EXTRA_MARGIN_Y_PX_PER_MM, far.top - near.top, 1e-3f)
    }

    @Test
    fun eyeReliefBelowNominalFloorsAtBaseMargin() {
        val nominal = OpticalCalibrationMath.safeHudViewport(profile(eyeReliefMm = 18f))
        val short = OpticalCalibrationMath.safeHudViewport(profile(eyeReliefMm = 12f))
        assertEquals(nominal, short)
        assertEquals(OpticalCalibrationMath.BASE_MARGIN_X_PX, OpticalCalibrationMath.horizontalEdgePaddingPx(profile(eyeReliefMm = 12f)), 1e-4f)
        assertEquals(OpticalCalibrationMath.BASE_MARGIN_Y_PX, OpticalCalibrationMath.verticalEdgePaddingPx(profile(eyeReliefMm = 12f)), 1e-4f)
    }

    @Test
    fun prescriptionInsertAddsThicknessAndShrinksViewport() {
        val without = profile(insert = false, eyeReliefMm = 18f)
        val with = profile(insert = true, eyeReliefMm = 18f)
        assertEquals(18f, OpticalCalibrationMath.effectiveEyeReliefMm(without), 0f)
        assertEquals(21.5f, OpticalCalibrationMath.effectiveEyeReliefMm(with), 1e-4f)

        val a = OpticalCalibrationMath.safeHudViewport(without)
        val b = OpticalCalibrationMath.safeHudViewport(with)
        assertTrue(b.left > a.left)
        assertTrue(b.top > a.top)
        assertEquals(3.5f * OpticalCalibrationMath.EXTRA_MARGIN_X_PX_PER_MM, b.left - a.left, 1e-3f)
        assertEquals(3.5f * OpticalCalibrationMath.EXTRA_MARGIN_Y_PX_PER_MM, b.top - a.top, 1e-3f)
    }

    @Test
    fun verticalOffsetsReserveWorstCaseMargin() {
        val base = OpticalCalibrationMath.safeHudViewport(profile())
        val down = OpticalCalibrationMath.safeHudViewport(profile(leftOffset = 10f, rightOffset = 30f))
        assertEquals(base.top, down.top, 1e-3f)
        assertEquals(base.bottom - 30f, down.bottom, 1e-3f)
        assertEquals(base.left, down.left, 1e-3f)
        assertEquals(base.right, down.right, 1e-3f)

        val mixed = OpticalCalibrationMath.safeHudViewport(profile(leftOffset = -20f, rightOffset = 5f))
        assertEquals(base.top + 20f, mixed.top, 1e-3f)
        assertEquals(base.bottom - 5f, mixed.bottom, 1e-3f)
    }

    @Test
    fun safeViewportStaysValidAtExtremeSettings() {
        val extreme = profile(insert = true, eyeReliefMm = 24f, leftOffset = 40f, rightOffset = -40f)
        val rect = OpticalCalibrationMath.safeHudViewport(extreme)
        assertTrue(rect.isValid)
        assertTrue(rect.left >= 0f)
        assertTrue(rect.top >= 0f)
        assertTrue(rect.right <= 1920f)
        assertTrue(rect.bottom <= 1200f)
        assertTrue(rect.width >= 480f)
        assertTrue(rect.height >= 300f)
        assertTrue(rect.contains(rect.centerX, rect.centerY))
    }

    // ── Optical math: stereo frusta ─────────────────────────────────────────

    @Test
    fun neutralProfileProducesSymmetricFrusta() {
        val pair = OpticalCalibrationMath.stereoFrustumPair(profile())
        val left = pair.leftEye
        val right = pair.rightEye
        assertEquals(0f, left.centerX, 1e-5f)
        assertEquals(0f, left.centerY, 1e-5f)
        assertEquals(0f, right.centerX, 1e-5f)
        assertFalse(left.isAsymmetric)
        assertFalse(right.isAsymmetric)
        assertEquals(left, right)
        assertTrue(pair.leftEye.left < 0f)
        assertTrue(pair.leftEye.right > 0f)
        assertTrue(pair.leftEye.top > 0f)
        assertTrue(pair.leftEye.bottom < 0f)
    }

    @Test
    fun frustumFovMatchesHardwareAngles() {
        val pair = OpticalCalibrationMath.stereoFrustumPair(profile())
        assertEquals(OpticalCalibrationMath.FOV_HORIZONTAL_DEG, pair.leftEye.horizontalFovDeg, 0.01f)
        assertEquals(OpticalCalibrationMath.FOV_HORIZONTAL_DEG, pair.rightEye.horizontalFovDeg, 0.01f)
        assertEquals(OpticalCalibrationMath.FOV_VERTICAL_DEG, pair.leftEye.verticalFovDeg, 0.01f)
        assertEquals(OpticalCalibrationMath.FOV_VERTICAL_DEG, pair.rightEye.verticalFovDeg, 0.01f)
    }

    @Test
    fun ipdMismatchShiftsEyesInOppositeDirections() {
        val neutral = OpticalCalibrationMath.stereoFrustumPair(profile(ipdMm = 63f))
        val wide = OpticalCalibrationMath.stereoFrustumPair(profile(ipdMm = 73f))
        assertTrue(wide.leftEye.centerX < 0f)
        assertTrue(wide.rightEye.centerX > 0f)
        assertEquals(-wide.leftEye.centerX, wide.rightEye.centerX, 1e-5f)
        assertEquals(wide.leftEye.width, neutral.leftEye.width, 1e-5f)
        assertTrue(wide.leftEye.isAsymmetric)
        assertTrue(wide.rightEye.isAsymmetric)
        assertNotEquals(wide.leftEye.centerX, neutral.leftEye.centerX)

        val narrow = OpticalCalibrationMath.stereoFrustumPair(profile(ipdMm = 55f))
        assertTrue(narrow.leftEye.centerX > 0f)
        assertTrue(narrow.rightEye.centerX < 0f)
    }

    @Test
    fun vergenceTrimMovesBothFrustaTowardNoseOrTemple() {
        val converge = OpticalCalibrationMath.stereoFrustumPair(profile(vergenceDeg = 1f))
        assertEquals(0.017455f, converge.leftEye.centerX, 1e-4f)
        assertEquals(-0.017455f, converge.rightEye.centerX, 1e-4f)

        val diverge = OpticalCalibrationMath.stereoFrustumPair(profile(vergenceDeg = -1f))
        assertEquals(-0.017455f, diverge.leftEye.centerX, 1e-4f)
        assertEquals(0.017455f, diverge.rightEye.centerX, 1e-4f)
    }

    @Test
    fun verticalOffsetsShiftEachEyeFrustumIndependently() {
        val pair = OpticalCalibrationMath.stereoFrustumPair(profile(leftOffset = 20f, rightOffset = -20f))
        assertTrue(pair.leftEye.centerY < 0f)
        assertTrue(pair.rightEye.centerY > 0f)
        assertEquals(pair.leftEye.centerY, -pair.rightEye.centerY, 1e-5f)
        assertEquals(pair.leftEye.centerX, 0f, 1e-5f)
    }

    @Test
    fun frustumBoundsStayOrderedAtExtremes() {
        val extremes = listOf(
            profile(ipdMm = 52f, vergenceDeg = -1.5f, leftOffset = -40f, rightOffset = 40f),
            profile(ipdMm = 78f, vergenceDeg = 1.5f, leftOffset = 40f, rightOffset = -40f),
        )
        for (p in extremes) {
            val pair = OpticalCalibrationMath.stereoFrustumPair(p)
            for (eye in listOf(pair.leftEye, pair.rightEye)) {
                assertTrue(eye.left < eye.right)
                assertTrue(eye.bottom < eye.top)
                assertTrue(eye.width > 0f)
                assertTrue(eye.height > 0f)
                assertTrue(abs(eye.centerX) < 1f)
                assertTrue(abs(eye.centerY) < 1f)
            }
        }
    }

    @Test
    fun metricsAggregateEveryDerivedQuantity() {
        val p = OpticalCalibrationProfile(
            ipdMm = 68f,
            verticalOffsetPxLeft = 6f,
            verticalOffsetPxRight = -2f,
            horizontalVergenceTrimDeg = 0.5f,
            eyeReliefMm = 20f,
            prescriptionInsertEnabled = true,
        )
        val metrics = OpticalCalibrationMetrics.from(p)
        assertEquals(OpticalCalibrationMath.eyeBoxShift(p), metrics.eyeBox)
        assertEquals(OpticalCalibrationMath.effectiveEyeReliefMm(p), metrics.effectiveEyeReliefMm, 0f)
        assertEquals(OpticalCalibrationMath.safeHudViewport(p), metrics.safeViewport)
        assertEquals(OpticalCalibrationMath.stereoFrustumPair(p), metrics.stereoFrustum)
        assertEquals(8f, metrics.verticalAlignmentDeltaPx, 0f)
        assertEquals(16f, metrics.vergenceTrimPx, 1e-4f)
        assertEquals(23.5f, metrics.effectiveEyeReliefMm, 1e-4f)
    }

    // ── Built-in profiles ───────────────────────────────────────────────────

    @Test
    fun defaultProfileSetContainsThreeNamedSlots() {
        val defaults = OpticalCalibrationProfiles.defaultProfiles()
        assertEquals(
            listOf("Without Contacts", "With Prescription Insert", "Guest"),
            defaults.keys.toList(),
        )
        assertEquals(3, defaults.size)
        assertFalse(defaults.getValue("Without Contacts").prescriptionInsertEnabled)
        assertTrue(defaults.getValue("With Prescription Insert").prescriptionInsertEnabled)
        assertFalse(defaults.getValue("Guest").prescriptionInsertEnabled)
        assertEquals(defaults.getValue("Without Contacts"), defaults.getValue("Guest"))
        assertEquals("Without Contacts", OpticalCalibrationProfiles.DEFAULT_PROFILE_NAME)
        assertEquals(3, OpticalCalibrationProfiles.DEFAULT_NAMES.size)
        assertEquals(
            OpticalCalibrationProfile(),
            OpticalCalibrationProfiles.defaultProfileFor("Unknown"),
        )
    }

    @Test
    fun sanitizeProfilesTrimsNamesAndRejectsBlanks() {
        val raw = linkedMapOf(
            "  Travel  " to OpticalCalibrationProfile(ipdMm = 99f),
            "   " to OpticalCalibrationProfile(ipdMm = 60f),
        )
        val cleaned = OpticalCalibrationProfiles.sanitizeProfiles(raw)
        assertEquals(listOf("Travel"), cleaned.keys.toList())
        assertEquals(78f, cleaned.getValue("Travel").ipdMm, 0f)
        assertEquals(3, OpticalCalibrationProfiles.sanitizeProfiles(emptyMap()).size)
    }

    @Test
    fun profileNameValidationRules() {
        assertTrue(OpticalCalibrationProfiles.isValidProfileName("Desk Setup"))
        assertFalse(OpticalCalibrationProfiles.isValidProfileName("   "))
        assertFalse(OpticalCalibrationProfiles.isValidProfileName("x".repeat(49)))
        assertTrue(OpticalCalibrationProfiles.isValidProfileName("x".repeat(48)))
    }

    // ── Wizard state machine ────────────────────────────────────────────────

    @Test
    fun wizardStartsAtWelcomeWithDefaultProfile() {
        val wizard = OpticalCalibrationWizard()
        val flow: StateFlow<OpticalCalibrationState> = wizard.state
        val s = flow.value
        assertEquals(CalibrationStep.WELCOME_FIT, s.step)
        assertEquals(OpticalCalibrationProfile(), s.profile)
        assertEquals("Without Contacts", s.activeProfileName)
        assertEquals(3, s.profiles.size)
        assertTrue(s.completedSteps.isEmpty())
        assertFalse(s.isDirty)
        assertNull(s.lastMessage)
        assertFalse(s.isComplete)
        assertTrue(s.canAdvance)
        assertFalse(s.canRetreat)
        assertEquals(0f, s.progressFraction, 0f)
        assertNotNull(s.savedProfile)
    }

    @Test
    fun wizardAdvancesThroughAllFiveInteractiveSteps() {
        val wizard = OpticalCalibrationWizard()
        val visited = mutableListOf<CalibrationStep>()
        repeat(5) {
            visited += wizard.advance()
        }
        assertEquals(
            listOf(
                CalibrationStep.NOSEPAD_VERTICAL,
                CalibrationStep.IPD_VERNIER,
                CalibrationStep.EDGE_SHARPNESS_PADDING,
                CalibrationStep.COMFORT_VERIFY,
                CalibrationStep.COMPLETE,
            ),
            visited,
        )
        val s = wizard.state.value
        assertEquals(CalibrationStep.COMPLETE, s.step)
        assertTrue(s.isComplete)
        assertFalse(s.canAdvance)
        assertTrue(s.canRetreat)
        assertEquals(1f, s.progressFraction, 0f)
        assertEquals(
            setOf(
                CalibrationStep.WELCOME_FIT,
                CalibrationStep.NOSEPAD_VERTICAL,
                CalibrationStep.IPD_VERNIER,
                CalibrationStep.EDGE_SHARPNESS_PADDING,
                CalibrationStep.COMFORT_VERIFY,
            ),
            s.completedSteps,
        )
        assertFalse(s.completedSteps.contains(CalibrationStep.COMPLETE))
    }

    @Test
    fun advancingAtCompleteIsIdempotent() {
        val wizard = OpticalCalibrationWizard()
        repeat(5) { wizard.advance() }
        val before = wizard.state.value
        assertEquals(CalibrationStep.COMPLETE, wizard.advance())
        assertEquals(before, wizard.state.value)
    }

    @Test
    fun completingFlowAutoSavesDraftIntoActiveProfile() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(67f)
        wizard.setEyeReliefMm(21f)
        wizard.setPrescriptionInsertEnabled(true)
        assertTrue(wizard.state.value.isDirty)
        repeat(5) { wizard.advance() }

        val s = wizard.state.value
        assertFalse(s.isDirty)
        val saved = s.profiles.getValue("Without Contacts")
        assertEquals(67f, saved.ipdMm, 0f)
        assertEquals(21f, saved.eyeReliefMm, 0f)
        assertTrue(saved.prescriptionInsertEnabled)
        assertEquals(saved, s.profile)
        assertNotNull(s.lastMessage)
    }

    @Test
    fun retreatWalksBackAndStopsAtWelcome() {
        val wizard = OpticalCalibrationWizard()
        assertEquals(CalibrationStep.WELCOME_FIT, wizard.retreat())
        repeat(5) { wizard.advance() }
        assertEquals(CalibrationStep.COMFORT_VERIFY, wizard.retreat())
        assertEquals(CalibrationStep.EDGE_SHARPNESS_PADDING, wizard.retreat())
        assertEquals(CalibrationStep.IPD_VERNIER, wizard.retreat())
        assertEquals(CalibrationStep.NOSEPAD_VERTICAL, wizard.retreat())
        assertEquals(CalibrationStep.WELCOME_FIT, wizard.retreat())
        assertEquals(CalibrationStep.WELCOME_FIT, wizard.retreat())
    }

    @Test
    fun jumpToStepNavigatesDirectlyAndCommitsOnComplete() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(65f)
        assertEquals(CalibrationStep.IPD_VERNIER, wizard.jumpToStep(CalibrationStep.IPD_VERNIER))
        assertEquals(CalibrationStep.IPD_VERNIER, wizard.state.value.step)
        assertEquals(CalibrationStep.COMPLETE, wizard.jumpToStep(CalibrationStep.COMPLETE))
        val s = wizard.state.value
        assertFalse(s.isDirty)
        assertEquals(65f, s.profiles.getValue("Without Contacts").ipdMm, 0f)
    }

    @Test
    fun restartDiscardsDraftEditsAndResetsProgress() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(70f)
        repeat(3) { wizard.advance() }
        val restarted = wizard.restart()
        assertEquals(CalibrationStep.WELCOME_FIT, restarted.step)
        assertEquals(63f, restarted.profile.ipdMm, 0f)
        assertTrue(restarted.completedSteps.isEmpty())
        assertFalse(restarted.isDirty)
        assertEquals(63f, wizard.state.value.profile.ipdMm, 0f)
    }

    @Test
    fun discardChangesRevertsDraftButKeepsStep() {
        val wizard = OpticalCalibrationWizard()
        wizard.jumpToStep(CalibrationStep.EDGE_SHARPNESS_PADDING)
        wizard.setEyeReliefMm(22f)
        assertTrue(wizard.state.value.isDirty)
        val s = wizard.discardChanges()
        assertEquals(CalibrationStep.EDGE_SHARPNESS_PADDING, s.step)
        assertEquals(18f, s.profile.eyeReliefMm, 0f)
        assertFalse(s.isDirty)
    }

    // ── Wizard editing & clamping ───────────────────────────────────────────

    @Test
    fun updateProfileSanitisesAndMarksDirty() {
        val wizard = OpticalCalibrationWizard()
        wizard.updateProfile(OpticalCalibrationProfile(ipdMm = 200f, eyeReliefMm = 2f))
        val s = wizard.state.value
        assertEquals(78f, s.profile.ipdMm, 0f)
        assertEquals(12f, s.profile.eyeReliefMm, 0f)
        assertTrue(s.isDirty)
        assertEquals(63f, s.profiles.getValue("Without Contacts").ipdMm, 0f)
    }

    @Test
    fun transformProfileAppliesAndSanitisesEdit() {
        val wizard = OpticalCalibrationWizard()
        wizard.transformProfile { it.copy(horizontalVergenceTrimDeg = 4f, leftSphereDiopters = -20f) }
        val p = wizard.state.value.profile
        assertEquals(1.5f, p.horizontalVergenceTrimDeg, 0f)
        assertEquals(-10f, p.leftSphereDiopters, 0f)
        assertTrue(wizard.state.value.isDirty)
    }

    @Test
    fun convenienceSettersClampToLegalRanges() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(10f)
        assertEquals(52f, wizard.state.value.profile.ipdMm, 0f)
        wizard.adjustIpdMm(100f)
        assertEquals(78f, wizard.state.value.profile.ipdMm, 0f)
        wizard.adjustIpdMm(-100f)
        assertEquals(52f, wizard.state.value.profile.ipdMm, 0f)

        wizard.setVerticalOffsetLeftPx(100f)
        wizard.setVerticalOffsetRightPx(-100f)
        assertEquals(40f, wizard.state.value.profile.verticalOffsetPxLeft, 0f)
        assertEquals(-40f, wizard.state.value.profile.verticalOffsetPxRight, 0f)
        wizard.adjustVerticalOffsetLeftPx(20f)
        assertEquals(40f, wizard.state.value.profile.verticalOffsetPxLeft, 0f)
        wizard.adjustVerticalOffsetRightPx(15f)
        assertEquals(-25f, wizard.state.value.profile.verticalOffsetPxRight, 0f)

        wizard.setHorizontalVergenceTrimDeg(-4f)
        assertEquals(-1.5f, wizard.state.value.profile.horizontalVergenceTrimDeg, 0f)
        wizard.setEyeReliefMm(99f)
        assertEquals(24f, wizard.state.value.profile.eyeReliefMm, 0f)
        wizard.setVerticalOffsetsPx(12f, -8f)
        assertEquals(12f, wizard.state.value.profile.verticalOffsetPxLeft, 0f)
        assertEquals(-8f, wizard.state.value.profile.verticalOffsetPxRight, 0f)
    }

    @Test
    fun prescriptionAndChromaticSettersUpdateDraft() {
        val wizard = OpticalCalibrationWizard()
        wizard.setPrescriptionInsertEnabled(true)
        wizard.setLeftSphereDiopters(-4.25f)
        wizard.setRightSphereDiopters(-3.75f)
        wizard.setLeftCylinderDiopters(-1.25f)
        wizard.setRightCylinderDiopters(-0.75f)
        wizard.setLeftAxisDeg(180f)
        wizard.setRightAxisDeg(95f)
        wizard.setChromaticFringeCorrection(ChromaticFringeCorrectionRgb(0.97f, 1f, 1.03f))

        val p = wizard.state.value.profile
        assertTrue(p.prescriptionInsertEnabled)
        assertEquals(-4.25f, p.leftSphereDiopters, 0f)
        assertEquals(-3.75f, p.rightSphereDiopters, 0f)
        assertEquals(-1.25f, p.leftCylinderDiopters, 0f)
        assertEquals(-0.75f, p.rightCylinderDiopters, 0f)
        assertEquals(0f, p.leftAxisDeg, 1e-4f)
        assertEquals(95f, p.rightAxisDeg, 0f)
        assertEquals(0.97f, p.chromaticFringeCorrectionRgb.redScale, 0f)
        assertEquals(1.03f, p.chromaticFringeCorrectionRgb.blueScale, 0f)
        assertTrue(p.hasRefractiveCorrection)
        assertTrue(p.hasLeftAstigmatism)
        assertTrue(p.hasRightAstigmatism)
    }

    @Test
    fun stateMetricsTrackCurrentDraft() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(73f)
        val s = wizard.state.value
        assertEquals(OpticalCalibrationMath.metrics(s.profile), s.metrics)
        assertEquals(OpticalCalibrationMath.metrics(profile(ipdMm = 73f)), wizard.currentMetrics())
        assertTrue(s.metrics.eyeBox.totalShiftPx > 0f)
        assertTrue(s.metrics.stereoFrustum.leftEye.centerX < 0f)
    }

    // ── Multi-profile management ────────────────────────────────────────────

    @Test
    fun selectProfileLoadsStoredSettingsAndRestartsWizard() {
        val wizard = OpticalCalibrationWizard()
        wizard.jumpToStep(CalibrationStep.IPD_VERNIER)
        wizard.setIpdMm(70f)
        assertTrue(wizard.selectProfile("With Prescription Insert"))
        val s = wizard.state.value
        assertEquals("With Prescription Insert", s.activeProfileName)
        assertEquals(CalibrationStep.WELCOME_FIT, s.step)
        assertTrue(s.profile.prescriptionInsertEnabled)
        assertEquals(63f, s.profile.ipdMm, 0f)
        assertFalse(s.isDirty)
        assertTrue(s.completedSteps.isEmpty())
    }

    @Test
    fun selectUnknownProfileFailsWithoutMutation() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(66f)
        val before = wizard.state.value
        assertFalse(wizard.selectProfile("No Such Profile"))
        assertEquals(before, wizard.state.value)
    }

    @Test
    fun saveActiveProfileUnderNewNameAddsSlot() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(68f)
        wizard.setEyeReliefMm(20f)
        assertTrue(wizard.saveActiveProfile("Travel"))
        val s = wizard.state.value
        assertEquals("Travel", s.activeProfileName)
        assertEquals(4, s.profiles.size)
        assertEquals(68f, s.profiles.getValue("Travel").ipdMm, 0f)
        assertEquals(20f, s.profiles.getValue("Travel").eyeReliefMm, 0f)
        assertFalse(s.isDirty)
        assertNotNull(s.lastMessage)
    }

    @Test
    fun saveActiveProfileOverwritesExistingSlot() {
        val wizard = OpticalCalibrationWizard()
        wizard.selectProfile("Guest")
        wizard.setIpdMm(59f)
        assertTrue(wizard.saveActiveProfile())
        assertEquals(3, wizard.state.value.profiles.size)
        assertEquals(59f, wizard.state.value.profiles.getValue("Guest").ipdMm, 0f)
        assertFalse(wizard.state.value.isDirty)
    }

    @Test
    fun saveActiveProfileRejectsBlankAndOverlongNames() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(66f)
        val before = wizard.state.value
        assertFalse(wizard.saveActiveProfile("   "))
        assertEquals(before.profiles, wizard.state.value.profiles)
        assertNotNull(wizard.state.value.lastMessage)

        assertFalse(wizard.saveActiveProfile("x".repeat(49)))
        assertEquals(before.profiles, wizard.state.value.profiles)
        assertEquals(63f, wizard.state.value.profiles.getValue("Without Contacts").ipdMm, 0f)
        assertTrue(wizard.state.value.isDirty)
    }

    @Test
    fun deleteInactiveProfileKeepsActiveSelection() {
        val wizard = OpticalCalibrationWizard()
        assertTrue(wizard.deleteProfile("Guest"))
        val s = wizard.state.value
        assertEquals(listOf("Without Contacts", "With Prescription Insert"), s.profileNames)
        assertEquals("Without Contacts", s.activeProfileName)
        assertFalse(s.isDirty)
    }

    @Test
    fun deleteActiveProfileSwitchesToFirstRemaining() {
        val wizard = OpticalCalibrationWizard()
        wizard.jumpToStep(CalibrationStep.IPD_VERNIER)
        assertTrue(wizard.deleteProfile("Without Contacts"))
        val s = wizard.state.value
        assertEquals("With Prescription Insert", s.activeProfileName)
        assertEquals(CalibrationStep.WELCOME_FIT, s.step)
        assertTrue(s.profile.prescriptionInsertEnabled)
        assertEquals(2, s.profiles.size)
        assertFalse(s.profiles.containsKey("Without Contacts"))
    }

    @Test
    fun deleteUnknownOrLastProfileIsRejected() {
        val solo = OpticalCalibrationWizard(
            initialProfiles = mapOf("Solo" to OpticalCalibrationProfile()),
            initialProfileName = "Solo",
        )
        assertFalse(solo.deleteProfile("Solo"))
        assertEquals(listOf("Solo"), solo.state.value.profileNames)
        assertFalse(solo.deleteProfile("Missing"))
        assertTrue(solo.state.value.lastMessage != null)
    }

    @Test
    fun restoreDefaultProfilesResetsEverything() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(75f)
        wizard.saveActiveProfile("Custom")
        wizard.deleteProfile("Guest")
        wizard.restoreDefaultProfiles()
        val s = wizard.state.value
        assertEquals(3, s.profiles.size)
        assertEquals("Without Contacts", s.activeProfileName)
        assertEquals(CalibrationStep.WELCOME_FIT, s.step)
        assertEquals(OpticalCalibrationProfile(), s.profile)
        assertFalse(s.isDirty)
        assertTrue(s.completedSteps.isEmpty())
    }

    @Test
    fun constructorSanitisesInitialStateAndFallsBackToFirstProfile() {
        val wizard = OpticalCalibrationWizard(
            initialProfiles = mapOf("  Rig  " to OpticalCalibrationProfile(ipdMm = 200f)),
            initialProfileName = "Missing",
            initialStep = CalibrationStep.COMFORT_VERIFY,
        )
        val s = wizard.state.value
        assertEquals("Rig", s.activeProfileName)
        assertEquals(78f, s.profile.ipdMm, 0f)
        assertEquals(CalibrationStep.COMFORT_VERIFY, s.step)
        assertFalse(s.isDirty)
    }

    // ── JSON codec & import/export ──────────────────────────────────────────

    @Test
    fun profileJsonRoundTripsAndSanitises() {
        val original = OpticalCalibrationProfile(
            ipdMm = 66.5f,
            prescriptionInsertEnabled = true,
            leftSphereDiopters = -4f,
            rightSphereDiopters = -3.5f,
            leftCylinderDiopters = -1f,
            rightCylinderDiopters = -0.5f,
            leftAxisDeg = 90f,
            rightAxisDeg = 175f,
            verticalOffsetPxLeft = 8f,
            verticalOffsetPxRight = -6f,
            horizontalVergenceTrimDeg = 0.75f,
            chromaticFringeCorrectionRgb = ChromaticFringeCorrectionRgb(0.98f, 1f, 1.02f),
            eyeReliefMm = 20f,
        )
        val json = OpticalCalibrationCodec.encodeProfile(original)
        assertTrue(json.contains("\"ipdMm\""))
        assertTrue(json.contains("\"chromaticFringeCorrectionRgb\""))
        assertEquals(original, OpticalCalibrationCodec.decodeProfile(json))
        assertNull(OpticalCalibrationCodec.decodeProfile("{not valid json"))
        assertNull(OpticalCalibrationCodec.decodeProfile(""))
    }

    @Test
    fun bundleJsonRoundTripsProfilesAndActiveName() {
        val bundle = CalibrationProfileBundle(
            schemaVersion = 1,
            activeProfileName = "Travel",
            profiles = linkedMapOf(
                "Travel" to OpticalCalibrationProfile(ipdMm = 68f, eyeReliefMm = 20f),
                "Home" to OpticalCalibrationProfile(ipdMm = 62f),
            ),
        )
        val json = OpticalCalibrationCodec.encodeBundle(bundle)
        assertTrue(json.contains("\"schemaVersion\""))
        assertTrue(json.contains("Travel"))
        val decoded = OpticalCalibrationCodec.decodeBundle(json)
        assertNotNull(decoded)
        assertEquals("Travel", decoded!!.activeProfileName)
        assertEquals(bundle.profiles, decoded.profiles)
        assertEquals(1, OpticalCalibrationCodec.sanitizeBundle(bundle).schemaVersion)
    }

    @Test
    fun decodeAnyFallsBackToSingleProfileAndBareMap() {
        val singleJson = OpticalCalibrationCodec.encodeProfile(OpticalCalibrationProfile(ipdMm = 65f))
        val singleBundle = OpticalCalibrationCodec.decodeAny(singleJson)
        assertNotNull(singleBundle)
        assertEquals(listOf("Guest"), singleBundle!!.profiles.keys.toList())
        assertEquals(65f, singleBundle.profiles.getValue("Guest").ipdMm, 0f)

        val mapJson = """{"Rig A":{"ipdMm":64.0},"Rig B":{"ipdMm":70.0,"eyeReliefMm":22.0}}"""
        val mapBundle = OpticalCalibrationCodec.decodeAny(mapJson)
        assertNotNull(mapBundle)
        assertEquals(listOf("Rig A", "Rig B"), mapBundle!!.profiles.keys.toList())
        assertEquals(70f, mapBundle.profiles.getValue("Rig B").ipdMm, 0f)
        assertEquals("Rig A", mapBundle.activeProfileName)

        assertNull(OpticalCalibrationCodec.decodeAny(""))
        assertNull(OpticalCalibrationCodec.decodeAny("{{{"))
        assertNull(OpticalCalibrationCodec.decodeAny("{}"))
    }

    @Test
    fun sanitizeBundleFallsBackWhenActiveNameIsMissingOrBlank() {
        val bundle = CalibrationProfileBundle(
            activeProfileName = "Missing",
            profiles = mapOf(
                "  " to OpticalCalibrationProfile(),
                "Valid" to OpticalCalibrationProfile(ipdMm = 100f),
            ),
        )
        val clean = OpticalCalibrationCodec.sanitizeBundle(bundle)
        assertEquals("Valid", clean.activeProfileName)
        assertEquals(listOf("Valid"), clean.profiles.keys.toList())
        assertEquals(78f, clean.profiles.getValue("Valid").ipdMm, 0f)
    }

    @Test
    fun wizardExportImportRoundTripPreservesProfiles() {
        val source = OpticalCalibrationWizard()
        source.setIpdMm(67.5f)
        source.setVerticalOffsetsPx(12f, -9f)
        source.setChromaticFringeCorrection(ChromaticFringeCorrectionRgb(0.99f, 1f, 1.01f))
        assertTrue(source.saveActiveProfile("Travel"))
        source.selectProfile("With Prescription Insert")
        source.setIpdMm(61f)
        assertTrue(source.saveActiveProfile())
        source.selectProfile("Travel")

        val json = source.exportProfilesJson()

        val target = OpticalCalibrationWizard()
        assertTrue(target.importProfilesJson(json))
        val s = target.state.value
        assertEquals(4, s.profiles.size)
        assertEquals("Travel", s.activeProfileName)
        assertEquals(CalibrationStep.WELCOME_FIT, s.step)
        assertFalse(s.isDirty)
        assertEquals(67.5f, s.profile.ipdMm, 0f)
        assertEquals(12f, s.profile.verticalOffsetPxLeft, 0f)
        assertEquals(-9f, s.profile.verticalOffsetPxRight, 0f)
        assertEquals(0.99f, s.profile.chromaticFringeCorrectionRgb.redScale, 0f)
        assertEquals(61f, s.profiles.getValue("With Prescription Insert").ipdMm, 0f)
        assertTrue(s.profiles.getValue("With Prescription Insert").prescriptionInsertEnabled)
    }

    @Test
    fun wizardExportOnlyIncludesCommittedProfiles() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(70f)
        assertTrue(wizard.state.value.isDirty)
        val json = wizard.exportProfilesJson()
        val decoded = OpticalCalibrationCodec.decodeBundle(json)
        assertNotNull(decoded)
        assertEquals(63f, decoded!!.profiles.getValue("Without Contacts").ipdMm, 0f)

        val activeJson = wizard.exportActiveProfileJson()
        assertEquals(70f, OpticalCalibrationCodec.decodeProfile(activeJson)!!.ipdMm, 0f)
    }

    @Test
    fun importRejectsMalformedJsonWithoutMutatingState() {
        val wizard = OpticalCalibrationWizard()
        wizard.setIpdMm(66f)
        wizard.jumpToStep(CalibrationStep.IPD_VERNIER)
        val before = wizard.state.value
        assertFalse(wizard.importProfilesJson("{broken"))
        val after = wizard.state.value
        assertEquals(before.profile, after.profile)
        assertEquals(before.profiles, after.profiles)
        assertEquals(before.step, after.step)
        assertEquals(before.isDirty, after.isDirty)
        assertTrue(after.isDirty)
        assertNotNull(after.lastMessage)
    }

    @Test
    fun importSingleProfileAndBareMapThroughWizard() {
        val single = OpticalCalibrationCodec.encodeProfile(
            OpticalCalibrationProfile(ipdMm = 64f, prescriptionInsertEnabled = true, rightSphereDiopters = -2f),
        )
        val wizard = OpticalCalibrationWizard()
        assertTrue(wizard.importProfilesJson(single))
        val s = wizard.state.value
        assertEquals("Guest", s.activeProfileName)
        assertEquals(64f, s.profile.ipdMm, 0f)
        assertTrue(s.profile.prescriptionInsertEnabled)
        assertEquals(-2f, s.profile.rightSphereDiopters, 0f)
        assertEquals(CalibrationStep.WELCOME_FIT, s.step)

        val bareMap = """{"Studio":{"ipdMm":71.0,"eyeReliefMm":21.0},"Cafe":{"ipdMm":60.0}}"""
        assertTrue(wizard.importProfilesJson(bareMap))
        val m = wizard.state.value
        assertEquals(listOf("Studio", "Cafe"), m.profileNames)
        assertEquals("Studio", m.activeProfileName)
        assertEquals(71f, m.profile.ipdMm, 0f)
        assertEquals(21f, m.profile.eyeReliefMm, 0f)
    }

    @Test
    fun importSanitisesOutOfRangeProfileFields() {
        val raw = """{"profiles":{"Bad":{"ipdMm":999.0,"eyeReliefMm":1.0,"verticalOffsetPxLeft":200.0}}}"""
        val wizard = OpticalCalibrationWizard()
        assertTrue(wizard.importProfilesJson(raw))
        val p = wizard.state.value.profile
        assertEquals("Bad", wizard.state.value.activeProfileName)
        assertEquals(78f, p.ipdMm, 0f)
        assertEquals(12f, p.eyeReliefMm, 0f)
        assertEquals(40f, p.verticalOffsetPxLeft, 0f)
    }

    @Test
    fun stateFlowReflectsEveryMutation() {
        val wizard = OpticalCalibrationWizard()
        val flow = wizard.state
        assertEquals(63f, flow.value.profile.ipdMm, 0f)
        wizard.setIpdMm(71f)
        assertEquals(71f, flow.value.profile.ipdMm, 0f)
        wizard.advance()
        assertEquals(CalibrationStep.NOSEPAD_VERTICAL, flow.value.step)
        wizard.saveActiveProfile("New Rig")
        assertEquals("New Rig", flow.value.activeProfileName)
        wizard.selectProfile("Guest")
        assertEquals("Guest", flow.value.activeProfileName)
        assertEquals(63f, flow.value.profile.ipdMm, 0f)
    }

    @Test
    fun profileEqualityDetectsEveryFieldChange() {
        val base = OpticalCalibrationProfile()
        assertNotEquals(base, base.copy(ipdMm = 64f))
        assertNotEquals(base, base.copy(prescriptionInsertEnabled = true))
        assertNotEquals(base, base.copy(leftSphereDiopters = -1f))
        assertNotEquals(base, base.copy(rightSphereDiopters = -1f))
        assertNotEquals(base, base.copy(leftCylinderDiopters = -1f))
        assertNotEquals(base, base.copy(rightCylinderDiopters = -1f))
        assertNotEquals(base, base.copy(leftAxisDeg = 10f))
        assertNotEquals(base, base.copy(verticalOffsetPxLeft = 1f))
        assertNotEquals(base, base.copy(verticalOffsetPxRight = 1f))
        assertNotEquals(base, base.copy(horizontalVergenceTrimDeg = 0.5f))
        assertNotEquals(base, base.copy(chromaticFringeCorrectionRgb = ChromaticFringeCorrectionRgb(redScale = 0.99f)))
        assertNotEquals(base, base.copy(eyeReliefMm = 19f))
    }
}
