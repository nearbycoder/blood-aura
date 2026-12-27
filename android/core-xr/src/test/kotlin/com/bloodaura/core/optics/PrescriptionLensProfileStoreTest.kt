package com.bloodaura.core.optics

import kotlin.math.abs
import kotlin.math.round
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrescriptionLensProfileStoreTest {

    private fun profile(
        leftSphere: Float = 0f,
        leftCylinder: Float = 0f,
        leftAxis: Float = 0f,
        rightSphere: Float = 0f,
        rightCylinder: Float = 0f,
        rightAxis: Float = 0f,
        ipdMm: Float = 63f,
        eyeReliefOffsetMm: Float = 0f,
        insertAttached: Boolean = false,
        displayName: String = "",
    ): UserPrescriptionProfile = UserPrescriptionProfile(
        displayName = displayName,
        leftEye = EyeRxSpec(
            sphereDiopters = leftSphere,
            cylinderDiopters = leftCylinder,
            axisDegrees = leftAxis,
        ),
        rightEye = EyeRxSpec(
            sphereDiopters = rightSphere,
            cylinderDiopters = rightCylinder,
            axisDegrees = rightAxis,
        ),
        ipdMm = ipdMm,
        eyeReliefOffsetMm = eyeReliefOffsetMm,
        insertAttached = insertAttached,
    )

    private fun profileJson(
        leftSphere: String = "-4.0",
        leftCylinder: String = "0.0",
        leftAxis: String = "0.0",
        rightSphere: String = "0.0",
        rightCylinder: String = "0.0",
        rightAxis: String = "0.0",
        ipd: String = "63.0",
        offset: String = "0.0",
        attached: Boolean = true,
        displayName: String = "Alice",
    ): String = """{"displayName":"$displayName","leftEye":{"sphereDiopters":$leftSphere,"cylinderDiopters":$leftCylinder,"axisDegrees":$leftAxis},"rightEye":{"sphereDiopters":$rightSphere,"cylinderDiopters":$rightCylinder,"axisDegrees":$rightAxis},"ipdMm":$ipd,"eyeReliefOffsetMm":$offset,"insertAttached":$attached}"""

    private fun bundleWithProfileJson(profileJson: String): String =
        """{"schemaVersion":1,"activeProfileId":"alice","profiles":{"alice":$profileJson}}"""

    private fun assertImportFailure(
        store: PrescriptionLensProfileStore,
        payload: String,
        expectedFragment: String? = null,
    ): PrescriptionImportResult.Failure {
        val result = store.importJson(payload)
        assertTrue("Expected import failure but got $result", result is PrescriptionImportResult.Failure)
        val failure = result as PrescriptionImportResult.Failure
        assertTrue("Expected at least one error", failure.errors.isNotEmpty())
        if (expectedFragment != null) {
            assertTrue(
                "Expected an error containing '$expectedFragment', got ${failure.errors}",
                failure.errors.any { it.contains(expectedFragment) },
            )
        }
        return failure
    }

    // ── EyeRxSpec: ranges, steps, sanitisation, validation ─────────────────

    @Test
    fun eyeRxSpecDefaultsAndConstants() {
        val spec = EyeRxSpec()
        assertEquals(0f, spec.sphereDiopters, 0f)
        assertEquals(0f, spec.cylinderDiopters, 0f)
        assertEquals(0f, spec.axisDegrees, 0f)
        assertEquals(spec, spec.sanitized())
        assertFalse(spec.hasCorrection)
        assertFalse(spec.isHighPrescription)
        assertEquals(0f, spec.sphericalEquivalentDiopters, 0f)

        assertEquals(-12f, EyeRxSpec.SPHERE_MIN_DIPTERS, 0f)
        assertEquals(6f, EyeRxSpec.SPHERE_MAX_DIPTERS, 0f)
        assertEquals(0.25f, EyeRxSpec.SPHERE_STEP_DIPTERS, 0f)
        assertEquals(-6f, EyeRxSpec.CYLINDER_MIN_DIPTERS, 0f)
        assertEquals(0f, EyeRxSpec.CYLINDER_MAX_DIPTERS, 0f)
        assertEquals(0f, EyeRxSpec.AXIS_MIN_DEGREES, 0f)
        assertEquals(180f, EyeRxSpec.AXIS_MAX_DEGREES, 0f)
        assertEquals(4f, EyeRxSpec.HIGH_PRESCRIPTION_THRESHOLD_DIPTERS, 0f)
    }

    @Test
    fun eyeRxSpecSanitizesSphereRangeAndQuarterDiopterSteps() {
        assertEquals(-12f, EyeRxSpec(sphereDiopters = -20f).sanitized().sphereDiopters, 0f)
        assertEquals(6f, EyeRxSpec(sphereDiopters = 20f).sanitized().sphereDiopters, 0f)
        assertEquals(1.25f, EyeRxSpec(sphereDiopters = 1.37f).sanitized().sphereDiopters, 0f)
        assertEquals(-1.25f, EyeRxSpec(sphereDiopters = -1.37f).sanitized().sphereDiopters, 0f)
        assertEquals(0.25f, EyeRxSpec(sphereDiopters = 0.13f).sanitized().sphereDiopters, 0f)
        assertEquals(-0.25f, EyeRxSpec(sphereDiopters = -0.13f).sanitized().sphereDiopters, 0f)
        assertEquals(2.0f, EyeRxSpec(sphereDiopters = 2.11f).sanitized().sphereDiopters, 0f)
        assertEquals(2.25f, EyeRxSpec(sphereDiopters = 2.14f).sanitized().sphereDiopters, 0f)
        assertEquals(-2.25f, EyeRxSpec(sphereDiopters = -2.14f).sanitized().sphereDiopters, 0f)
        assertEquals(0f, EyeRxSpec(sphereDiopters = Float.NaN).sanitized().sphereDiopters, 0f)
        assertEquals(
            0f,
            EyeRxSpec(sphereDiopters = Float.POSITIVE_INFINITY).sanitized().sphereDiopters,
            0f,
        )
        assertEquals(
            0f,
            EyeRxSpec(sphereDiopters = Float.NEGATIVE_INFINITY).sanitized().sphereDiopters,
            0f,
        )

        for (raw in listOf(-11.9f, -7.1f, -0.6f, 0.37f, 3.88f, 5.99f)) {
            val sanitized = EyeRxSpec(sphereDiopters = raw).sanitized().sphereDiopters
            assertEquals(0f, abs(sanitized / 0.25f - round(sanitized / 0.25f)), 0f)
            assertTrue(sanitized >= -12f && sanitized <= 6f)
        }
    }

    @Test
    fun eyeRxSpecSanitizesCylinderAndAxis() {
        assertEquals(-6f, EyeRxSpec(cylinderDiopters = -9f).sanitized().cylinderDiopters, 0f)
        assertEquals(0f, EyeRxSpec(cylinderDiopters = 2f).sanitized().cylinderDiopters, 0f)
        assertEquals(
            -1.25f,
            EyeRxSpec(cylinderDiopters = -1.25f).sanitized().cylinderDiopters,
            0f,
        )
        assertEquals(
            0f,
            EyeRxSpec(cylinderDiopters = Float.NaN).sanitized().cylinderDiopters,
            0f,
        )
        assertEquals(
            0f,
            EyeRxSpec(cylinderDiopters = Float.POSITIVE_INFINITY).sanitized().cylinderDiopters,
            0f,
        )

        assertEquals(0f, EyeRxSpec(axisDegrees = -5f).sanitized().axisDegrees, 0f)
        assertEquals(180f, EyeRxSpec(axisDegrees = 200f).sanitized().axisDegrees, 0f)
        assertEquals(90f, EyeRxSpec(axisDegrees = 90f).sanitized().axisDegrees, 0f)
        assertEquals(0f, EyeRxSpec(axisDegrees = Float.NaN).sanitized().axisDegrees, 0f)
        assertEquals(
            0f,
            EyeRxSpec(axisDegrees = Float.NEGATIVE_INFINITY).sanitized().axisDegrees,
            0f,
        )
    }

    @Test
    fun eyeRxSpecValidationAcceptsBoundariesAndReportsErrors() {
        assertTrue(
            EyeRxSpec(
                sphereDiopters = -12f,
                cylinderDiopters = -6f,
                axisDegrees = 180f,
            ).validationErrors().isEmpty(),
        )
        assertTrue(
            EyeRxSpec(
                sphereDiopters = 6f,
                cylinderDiopters = 0f,
                axisDegrees = 0f,
            ).validationErrors().isEmpty(),
        )
        assertTrue(
            EyeRxSpec(
                sphereDiopters = -0.25f,
                cylinderDiopters = -2.5f,
                axisDegrees = 90f,
            ).validationErrors().isEmpty(),
        )

        val lower = EyeRxSpec(
            sphereDiopters = -12.25f,
            cylinderDiopters = -6.25f,
            axisDegrees = -1f,
        ).validationErrors("left")
        assertTrue(lower.any { it.contains("left.sphereDiopters") && it.contains("-12.00..+6.00") })
        assertTrue(lower.any { it.contains("left.cylinderDiopters") })
        assertTrue(lower.any { it.contains("left.axisDegrees") })

        val upper = EyeRxSpec(
            sphereDiopters = 6.25f,
            cylinderDiopters = 0.25f,
            axisDegrees = 181f,
        ).validationErrors("right")
        assertTrue(upper.any { it.contains("right.sphereDiopters") })
        assertTrue(upper.any { it.contains("right.cylinderDiopters") })
        assertTrue(upper.any { it.contains("right.axisDegrees") })

        val offStep = EyeRxSpec(sphereDiopters = 1.1f).validationErrors("eye")
        assertTrue(offStep.any { it.contains("eye.sphereDiopters") && it.contains("0.25 D step") })
        assertTrue(
            EyeRxSpec(sphereDiopters = -3.85f).validationErrors()
                .any { it.contains("0.25 D step") },
        )

        val nonFinite = EyeRxSpec(
            sphereDiopters = Float.NaN,
            cylinderDiopters = Float.POSITIVE_INFINITY,
            axisDegrees = Float.NaN,
        ).validationErrors("x")
        assertEquals(3, nonFinite.size)
        assertTrue(nonFinite.all { it.contains("must be finite") })
    }

    @Test
    fun sphericalEquivalentAndCorrectionFlags() {
        val astigmatic = EyeRxSpec(
            sphereDiopters = -4f,
            cylinderDiopters = -2f,
            axisDegrees = 180f,
        )
        assertEquals(-5f, astigmatic.sphericalEquivalentDiopters, 0f)
        assertEquals(
            1.5f,
            EyeRxSpec(
                sphereDiopters = 2f,
                cylinderDiopters = -1f,
                axisDegrees = 45f,
            ).sphericalEquivalentDiopters,
            0f,
        )
        assertEquals(-12f, EyeRxSpec(sphereDiopters = -20f).sphericalEquivalentDiopters, 0f)

        assertTrue(EyeRxSpec(sphereDiopters = 0.25f).hasCorrection)
        assertTrue(EyeRxSpec(cylinderDiopters = -0.25f).hasCorrection)
        assertFalse(EyeRxSpec(axisDegrees = 90f).hasCorrection)
    }

    @Test
    fun highPrescriptionThresholdMatchesAbsSphereBoundary() {
        assertFalse(EyeRxSpec(sphereDiopters = 3.75f).isHighPrescription)
        assertFalse(EyeRxSpec(sphereDiopters = -3.75f).isHighPrescription)
        assertTrue(EyeRxSpec(sphereDiopters = 4f).isHighPrescription)
        assertTrue(EyeRxSpec(sphereDiopters = -4f).isHighPrescription)
        assertTrue(EyeRxSpec(sphereDiopters = 4.25f).isHighPrescription)
        assertTrue(EyeRxSpec(sphereDiopters = -6f).isHighPrescription)
        assertFalse(EyeRxSpec(sphereDiopters = 0f, cylinderDiopters = -6f).isHighPrescription)
        // 3.90 D snaps to 4.00 D on the quarter-diopter grid.
        assertTrue(EyeRxSpec(sphereDiopters = 3.9f).isHighPrescription)
        // 3.70 D snaps down to 3.75 D, below the threshold.
        assertFalse(EyeRxSpec(sphereDiopters = 3.7f).isHighPrescription)
    }

    // ── UserPrescriptionProfile: sanitisation & validation ─────────────────

    @Test
    fun profileDefaultsAndSanitization() {
        val defaults = UserPrescriptionProfile()
        assertEquals("", defaults.displayName)
        assertEquals(63f, defaults.ipdMm, 0f)
        assertEquals(0f, defaults.eyeReliefOffsetMm, 0f)
        assertFalse(defaults.insertAttached)
        assertFalse(defaults.hasRefractiveCorrection)
        assertFalse(defaults.isHighPrescription)
        assertEquals(defaults.leftEye, defaults.eye(EyeSide.LEFT))
        assertEquals(defaults.rightEye, defaults.eye(EyeSide.RIGHT))
        assertEquals(defaults, defaults.sanitized())

        val raw = UserPrescriptionProfile(
            displayName = "  " + "x".repeat(50) + "  ",
            leftEye = EyeRxSpec(
                sphereDiopters = 1.37f,
                cylinderDiopters = -9f,
                axisDegrees = 200f,
            ),
            rightEye = EyeRxSpec(
                sphereDiopters = Float.NaN,
                cylinderDiopters = 2f,
                axisDegrees = -5f,
            ),
            ipdMm = 100f,
            eyeReliefOffsetMm = -99f,
            insertAttached = true,
        )
        val clean = raw.sanitized()
        assertEquals("x".repeat(40), clean.displayName)
        assertEquals(1.25f, clean.leftEye.sphereDiopters, 0f)
        assertEquals(-6f, clean.leftEye.cylinderDiopters, 0f)
        assertEquals(180f, clean.leftEye.axisDegrees, 0f)
        assertEquals(0f, clean.rightEye.sphereDiopters, 0f)
        assertEquals(0f, clean.rightEye.cylinderDiopters, 0f)
        assertEquals(0f, clean.rightEye.axisDegrees, 0f)
        assertEquals(74f, clean.ipdMm, 0f)
        assertEquals(-6f, clean.eyeReliefOffsetMm, 0f)
        assertTrue(clean.insertAttached)

        val low = raw.copy(ipdMm = 10f, eyeReliefOffsetMm = 99f)
        assertEquals(54f, low.sanitized().ipdMm, 0f)
        assertEquals(6f, low.sanitized().eyeReliefOffsetMm, 0f)

        val nonFinite = raw.copy(ipdMm = Float.NaN, eyeReliefOffsetMm = Float.NaN)
        assertEquals(63f, nonFinite.sanitized().ipdMm, 0f)
        assertEquals(0f, nonFinite.sanitized().eyeReliefOffsetMm, 0f)

        val trimmed = raw.copy(displayName = "   Alice   ")
        assertEquals("Alice", trimmed.sanitized().displayName)
    }

    @Test
    fun profileValidationAcceptsBoundariesAndReportsFieldErrors() {
        val valid = profile(
            leftSphere = -12f,
            leftCylinder = -6f,
            leftAxis = 180f,
            rightSphere = 6f,
            rightCylinder = 0f,
            rightAxis = 0f,
            ipdMm = 54f,
            eyeReliefOffsetMm = -6f,
            displayName = "x".repeat(40),
        )
        assertEquals(emptyList<String>(), valid.validationErrors())

        val validOther = profile(ipdMm = 74f, eyeReliefOffsetMm = 6f)
        assertEquals(emptyList<String>(), validOther.validationErrors())

        val invalid = profile(
            leftSphere = -12.25f,
            leftCylinder = 0.25f,
            leftAxis = 181f,
            rightSphere = 1.1f,
            rightCylinder = -6.25f,
            rightAxis = -0.5f,
            ipdMm = 75f,
            eyeReliefOffsetMm = 7f,
            displayName = "x".repeat(41),
        )
        val errors = invalid.validationErrors()
        assertTrue(errors.any { it.startsWith("profile.displayName") })
        assertTrue(errors.any { it.startsWith("profile.leftEye.sphereDiopters") })
        assertTrue(errors.any { it.startsWith("profile.leftEye.cylinderDiopters") })
        assertTrue(errors.any { it.startsWith("profile.leftEye.axisDegrees") })
        assertTrue(
            errors.any {
                it.startsWith("profile.rightEye.sphereDiopters") && it.contains("0.25 D step")
            },
        )
        assertTrue(errors.any { it.startsWith("profile.rightEye.cylinderDiopters") })
        assertTrue(errors.any { it.startsWith("profile.rightEye.axisDegrees") })
        assertTrue(errors.any { it.startsWith("profile.ipdMm") })
        assertTrue(errors.any { it.startsWith("profile.eyeReliefOffsetMm") })

        val low = profile(ipdMm = 53f, eyeReliefOffsetMm = -6.25f)
        assertTrue(low.validationErrors().any { it.startsWith("profile.ipdMm") })
        assertTrue(low.validationErrors().any { it.startsWith("profile.eyeReliefOffsetMm") })

        val nonFinite = profile(
            leftSphere = Float.NaN,
            ipdMm = Float.NaN,
            eyeReliefOffsetMm = Float.NaN,
        )
        val nonFiniteErrors = nonFinite.validationErrors()
        assertTrue(
            nonFiniteErrors.any {
                it.startsWith("profile.leftEye.sphereDiopters") && it.contains("finite")
            },
        )
        assertTrue(
            nonFiniteErrors.any {
                it.startsWith("profile.ipdMm") && it.contains("finite")
            },
        )
        assertTrue(
            nonFiniteErrors.any {
                it.startsWith("profile.eyeReliefOffsetMm") && it.contains("finite")
            },
        )
    }

    // ── Optics maths: vertex distance, magnification, warnings ─────────────

    @Test
    fun effectiveVertexDistanceReflectsInsertAndEyeReliefOffset() {
        assertEquals(
            12f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(profile()),
            0f,
        )
        assertEquals(
            15.5f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(
                profile(insertAttached = true),
            ),
            0f,
        )
        assertEquals(
            12.5f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(
                profile(insertAttached = true, eyeReliefOffsetMm = -3f),
            ),
            0f,
        )
        // 12 - 6 = 6 mm clamps up to the 8 mm minimum.
        assertEquals(
            8f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(
                profile(insertAttached = false, eyeReliefOffsetMm = -6f),
            ),
            0f,
        )
        assertEquals(
            9.5f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(
                profile(insertAttached = true, eyeReliefOffsetMm = -6f),
            ),
            0f,
        )
        assertEquals(
            18f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(
                profile(insertAttached = false, eyeReliefOffsetMm = 6f),
            ),
            0f,
        )
        // 12 + 6 + 3.5 = 21.5 mm clamps down to the 20 mm maximum.
        assertEquals(
            20f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(
                profile(insertAttached = true, eyeReliefOffsetMm = 6f),
            ),
            0f,
        )
        assertEquals(
            15.5f,
            PrescriptionLensProfileStore.effectiveVertexDistanceMm(
                profile(insertAttached = true, eyeReliefOffsetMm = Float.NaN),
            ),
            0f,
        )
    }

    @Test
    fun detachedInsertHasNeutralCompensation() {
        val detached = profile(leftSphere = -6f, rightSphere = 4f, insertAttached = false)
        assertEquals(
            1f,
            PrescriptionLensProfileStore.magnificationCompensationScale(
                detached,
                EyeSide.LEFT,
            ),
            0f,
        )
        assertEquals(
            1f,
            PrescriptionLensProfileStore.magnificationCompensationScale(
                detached,
                EyeSide.RIGHT,
            ),
            0f,
        )
        assertEquals(
            1f,
            PrescriptionLensProfileStore.magnificationCompensationScale(detached),
            0f,
        )
        assertEquals(
            1f,
            PrescriptionLensProfileStore.spectacleMagnification(detached, EyeSide.LEFT),
            0f,
        )

        val assessment = PrescriptionLensProfileStore.assess(detached)
        assertEquals(1f, assessment.effectiveCompensationScale, 0f)
        assertEquals(1f, assessment.leftSpectacleMagnification, 0f)
        assertEquals(1f, assessment.rightSpectacleMagnification, 0f)
        assertTrue(assessment.highPrescription)
        assertTrue(assessment.hasVertexDistanceWarning)
        assertTrue(assessment.vertexDistanceWarning!!.contains("magnetic insert not attached"))
    }

    @Test
    fun attachedInsertComputesCompensationAndSpectacleMagnification() {
        val attached = profile(leftSphere = -6f, rightSphere = 4f, insertAttached = true)
        assertEquals(15.5f, PrescriptionLensProfileStore.effectiveVertexDistanceMm(attached), 0f)

        val leftComp = PrescriptionLensProfileStore.magnificationCompensationScale(
            attached,
            EyeSide.LEFT,
        )
        val rightComp = PrescriptionLensProfileStore.magnificationCompensationScale(
            attached,
            EyeSide.RIGHT,
        )
        assertEquals(1.093f, leftComp, 1e-4f)
        assertEquals(0.938f, rightComp, 1e-4f)
        assertEquals(
            1.0155f,
            PrescriptionLensProfileStore.magnificationCompensationScale(attached),
            1e-4f,
        )

        val leftMag = PrescriptionLensProfileStore.spectacleMagnification(attached, EyeSide.LEFT)
        val rightMag = PrescriptionLensProfileStore.spectacleMagnification(attached, EyeSide.RIGHT)
        assertEquals(1f / 1.093f, leftMag, 1e-4f)
        assertEquals(1f / 0.938f, rightMag, 1e-4f)
        assertEquals(1f, leftComp * leftMag, 1e-5f)
        assertEquals(1f, rightComp * rightMag, 1e-5f)

        val assessment = PrescriptionLensProfileStore.assess(attached)
        assertEquals(attached.sanitized(), assessment.profile)
        assertEquals(15.5f, assessment.effectiveVertexDistanceMm, 1e-4f)
        assertEquals(leftComp, assessment.leftCompensationScale, 0f)
        assertEquals(rightComp, assessment.rightCompensationScale, 0f)
        assertEquals(1.0155f, assessment.effectiveCompensationScale, 1e-4f)
        assertEquals(leftMag, assessment.leftSpectacleMagnification, 0f)
        assertEquals(rightMag, assessment.rightSpectacleMagnification, 0f)
        assertTrue(assessment.highPrescription)
        assertTrue(assessment.hasVertexDistanceWarning)
        assertNotNull(assessment.vertexDistanceWarning)
    }

    @Test
    fun compensationUsesSphericalEquivalentForAstigmatism() {
        val astigmatic = profile(
            leftSphere = -4f,
            leftCylinder = -2f,
            leftAxis = 180f,
            rightSphere = 0f,
            insertAttached = true,
        )
        assertEquals(-5f, astigmatic.leftEye.sphericalEquivalentDiopters, 0f)
        val leftComp = PrescriptionLensProfileStore.magnificationCompensationScale(
            astigmatic,
            EyeSide.LEFT,
        )
        val rightComp = PrescriptionLensProfileStore.magnificationCompensationScale(
            astigmatic,
            EyeSide.RIGHT,
        )
        assertEquals(1.0775f, leftComp, 1e-4f)
        assertEquals(1f, rightComp, 0f)
        assertEquals(
            (1.0775f + 1f) / 2f,
            PrescriptionLensProfileStore.magnificationCompensationScale(astigmatic),
            1e-4f,
        )
    }

    @Test
    fun compensationAccountsForEyeReliefOffset() {
        val base = profile(leftSphere = -4f, insertAttached = true)
        val shiftedOut = profile(
            leftSphere = -4f,
            insertAttached = true,
            eyeReliefOffsetMm = 4f,
        )
        val shiftedIn = profile(
            leftSphere = -4f,
            insertAttached = true,
            eyeReliefOffsetMm = -4f,
        )

        val baseComp = PrescriptionLensProfileStore.magnificationCompensationScale(
            base,
            EyeSide.LEFT,
        )
        val outComp = PrescriptionLensProfileStore.magnificationCompensationScale(
            shiftedOut,
            EyeSide.LEFT,
        )
        val inComp = PrescriptionLensProfileStore.magnificationCompensationScale(
            shiftedIn,
            EyeSide.LEFT,
        )
        assertEquals(1.062f, baseComp, 1e-4f)
        assertEquals(1.078f, outComp, 1e-4f)
        assertEquals(1.046f, inComp, 1e-4f)
        assertTrue(outComp > baseComp)
        assertTrue(baseComp > inComp)
    }

    @Test
    fun vertexDistanceWarningOnlyForHighSpherePrescriptions() {
        val low = profile(
            leftSphere = 3.75f,
            rightSphere = -3.75f,
            insertAttached = true,
        )
        assertFalse(PrescriptionLensProfileStore.requiresVertexDistanceWarning(low))
        assertNull(PrescriptionLensProfileStore.vertexDistanceWarning(low))
        val lowAssessment = PrescriptionLensProfileStore.assess(low)
        assertFalse(lowAssessment.highPrescription)
        assertFalse(lowAssessment.hasVertexDistanceWarning)
        assertNull(lowAssessment.vertexDistanceWarning)

        val boundary = profile(leftSphere = -4f, insertAttached = true)
        assertTrue(PrescriptionLensProfileStore.requiresVertexDistanceWarning(boundary))
        val warning = PrescriptionLensProfileStore.vertexDistanceWarning(boundary)!!
        assertTrue(warning.contains("High prescription"))
        assertTrue(warning.contains("left eye"))
        assertFalse(warning.contains("right eye"))
        assertTrue(warning.contains("15.5 mm"))
        assertTrue(warning.contains("magnetic insert attached"))

        val rightOnly = profile(rightSphere = 4f, insertAttached = true)
        assertTrue(PrescriptionLensProfileStore.requiresVertexDistanceWarning(rightOnly))
        val rightWarning = PrescriptionLensProfileStore.vertexDistanceWarning(rightOnly)!!
        assertTrue(rightWarning.contains("right eye"))
        assertFalse(rightWarning.contains("left eye"))

        val both = profile(
            leftSphere = -4.25f,
            rightSphere = 6f,
            insertAttached = false,
            eyeReliefOffsetMm = -6f,
        )
        val bothWarning = PrescriptionLensProfileStore.vertexDistanceWarning(both)!!
        assertTrue(bothWarning.contains("left+right eye"))
        assertTrue(bothWarning.contains("8.0 mm"))
        assertTrue(bothWarning.contains("magnetic insert not attached"))

        val cylinderOnly = profile(
            leftCylinder = -6f,
            rightCylinder = -6f,
            insertAttached = true,
        )
        assertFalse(PrescriptionLensProfileStore.requiresVertexDistanceWarning(cylinderOnly))
        assertNull(PrescriptionLensProfileStore.vertexDistanceWarning(cylinderOnly))
    }

    // ── Store: multi-user vault & handoff ──────────────────────────────────

    @Test
    fun emptyStoreStartsWithNoActiveProfile() {
        val store = PrescriptionLensProfileStore()
        assertTrue(store.state.value.isEmpty)
        assertNull(store.state.value.activeProfileId)
        assertNull(store.activeProfile)
        assertNull(store.assessActiveProfile())
        assertTrue(store.profileIds().isEmpty())
        assertNull(store.profile("nobody"))
        assertNull(store.profile(""))
        assertNull(store.profile("   "))
        assertFalse(store.removeProfile("nobody"))
        assertFalse(store.switchProfile("nobody"))
        assertFalse(store.setInsertAttached("nobody", true))
    }

    @Test
    fun saveProfileActivatesFirstUserAndKeepsActiveOnUpsert() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile("alice", profile(displayName = "Alice"))
        assertEquals("alice", store.state.value.activeProfileId)
        assertEquals("Alice", store.activeProfile!!.displayName)
        assertNotNull(store.state.value.lastMessage)

        val updated = store.saveProfile(
            "alice",
            profile(leftSphere = -2.5f, displayName = "Alice Updated"),
        )
        assertEquals("Alice Updated", store.activeProfile!!.displayName)
        assertEquals(-2.5f, store.activeProfile!!.leftEye.sphereDiopters, 0f)
        assertEquals(1, store.state.value.profiles.size)
        assertEquals(updated, store.activeProfile)

        store.saveProfile("bob", profile(displayName = "Bob"))
        assertEquals("alice", store.state.value.activeProfileId)
        assertEquals(listOf("alice", "bob"), store.profileIds())
        assertEquals("Bob", store.profile("  bob  ")!!.displayName)
    }

    @Test
    fun saveProfileSanitizesAndValidatesUserId() {
        val store = PrescriptionLensProfileStore()
        val raw = UserPrescriptionProfile(
            displayName = "  Alice  ",
            leftEye = EyeRxSpec(
                sphereDiopters = 1.37f,
                cylinderDiopters = -9f,
                axisDegrees = 200f,
            ),
            rightEye = EyeRxSpec(sphereDiopters = -20f),
            ipdMm = 100f,
            eyeReliefOffsetMm = -99f,
            insertAttached = true,
        )
        val saved = store.saveProfile("  alice  ", raw)
        assertEquals("alice", store.state.value.activeProfileId)
        assertEquals("alice", store.state.value.profiles.keys.single())
        assertEquals("Alice", saved.displayName)
        assertEquals(1.25f, saved.leftEye.sphereDiopters, 0f)
        assertEquals(-6f, saved.leftEye.cylinderDiopters, 0f)
        assertEquals(180f, saved.leftEye.axisDegrees, 0f)
        assertEquals(-12f, saved.rightEye.sphereDiopters, 0f)
        assertEquals(74f, saved.ipdMm, 0f)
        assertEquals(-6f, saved.eyeReliefOffsetMm, 0f)
        assertTrue(saved.insertAttached)
        assertEquals(saved, store.profile("alice"))
        assertEquals(saved, store.activeProfile)

        assertThrows(IllegalArgumentException::class.java) {
            store.saveProfile("   ", raw)
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.saveProfile("u".repeat(65), raw)
        }
        assertEquals(listOf("alice"), store.profileIds())
    }

    @Test
    fun constructorSanitizesProfilesAndChoosesActive() {
        val initial = linkedMapOf(
            " alice " to profile(leftSphere = 1.37f, ipdMm = 100f, displayName = "  Alice  "),
            "bob" to profile(rightSphere = -20f),
            "   " to profile(),
        )
        val store = PrescriptionLensProfileStore(initial, "bob")
        assertEquals(listOf("alice", "bob"), store.profileIds())
        assertEquals(2, store.state.value.profiles.size)
        assertEquals("bob", store.state.value.activeProfileId)

        val alice = store.profile("alice")!!
        assertEquals(1.25f, alice.leftEye.sphereDiopters, 0f)
        assertEquals(74f, alice.ipdMm, 0f)
        assertEquals("Alice", alice.displayName)
        val bob = store.profile("bob")!!
        assertEquals(-12f, bob.rightEye.sphereDiopters, 0f)

        assertEquals("alice", PrescriptionLensProfileStore(initial, "ghost").state.value.activeProfileId)
        assertEquals("alice", PrescriptionLensProfileStore(initial).state.value.activeProfileId)

        val empty = PrescriptionLensProfileStore(
            initialProfiles = emptyMap(),
            initialActiveProfileId = "ghost",
        )
        assertTrue(empty.state.value.isEmpty)
        assertNull(empty.state.value.activeProfileId)
        assertNull(empty.activeProfile)
    }

    @Test
    fun switchProfileHandlesMultiUserHandoff() {
        val store = PrescriptionLensProfileStore()
        val alice = profile(
            leftSphere = -6f,
            rightSphere = -5f,
            ipdMm = 59f,
            eyeReliefOffsetMm = 1f,
            insertAttached = true,
            displayName = "Alice",
        )
        val bob = profile(
            leftSphere = 1.5f,
            rightSphere = 1.5f,
            ipdMm = 66f,
            eyeReliefOffsetMm = -2f,
            insertAttached = false,
            displayName = "Bob",
        )
        store.saveProfile("alice", alice)
        store.saveProfile("bob", bob)
        assertEquals("alice", store.state.value.activeProfileId)

        assertTrue(store.switchProfile("bob"))
        assertEquals("bob", store.state.value.activeProfileId)
        assertEquals("Bob", store.activeProfile!!.displayName)
        val bobAssessment = store.assessActiveProfile()!!
        assertEquals(1f, bobAssessment.effectiveCompensationScale, 1e-6f)
        assertFalse(bobAssessment.highPrescription)
        assertNull(bobAssessment.vertexDistanceWarning)

        assertTrue(store.switchProfile("alice"))
        assertEquals("alice", store.state.value.activeProfileId)
        assertEquals("Alice", store.activeProfile!!.displayName)
        val aliceAssessment = store.assessActiveProfile()!!
        assertTrue(aliceAssessment.highPrescription)
        assertNotNull(aliceAssessment.vertexDistanceWarning)
        assertTrue(aliceAssessment.effectiveCompensationScale > 1f)
        // 16.5 mm vertex distance: left -6 D -> 1.099, right -5 D -> 1.0825.
        assertEquals(1.099f, aliceAssessment.leftCompensationScale, 1e-4f)
        assertEquals(1.0825f, aliceAssessment.rightCompensationScale, 1e-4f)

        assertTrue(store.switchProfile("alice"))
        assertEquals("alice", store.state.value.activeProfileId)

        val before = store.state.value
        assertFalse(store.switchProfile("ghost"))
        assertFalse(store.switchProfile("   "))
        assertEquals(before, store.state.value)
    }

    @Test
    fun removeProfileMaintainsValidActiveSelection() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile("alice", profile(displayName = "Alice"))
        store.saveProfile("bob", profile(displayName = "Bob"))
        store.saveProfile("carol", profile(displayName = "Carol"))
        assertEquals("alice", store.state.value.activeProfileId)

        assertTrue(store.removeProfile("bob"))
        assertEquals("alice", store.state.value.activeProfileId)
        assertEquals(listOf("alice", "carol"), store.profileIds())

        assertTrue(store.removeProfile("alice"))
        assertEquals("carol", store.state.value.activeProfileId)
        assertEquals("Carol", store.activeProfile!!.displayName)

        assertTrue(store.removeProfile("carol"))
        assertNull(store.state.value.activeProfileId)
        assertNull(store.activeProfile)
        assertTrue(store.state.value.isEmpty)

        assertFalse(store.removeProfile("carol"))
        assertFalse(store.removeProfile(""))
    }

    @Test
    fun setInsertAttachedUpdatesProfileAndCompensation() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile("alice", profile(leftSphere = -5f, insertAttached = false))

        val before = store.profile("alice")!!
        assertEquals(
            1f,
            PrescriptionLensProfileStore.magnificationCompensationScale(before),
            1e-6f,
        )
        val beforeAssessment = store.assessActiveProfile()!!
        assertTrue(beforeAssessment.highPrescription)
        assertTrue(beforeAssessment.vertexDistanceWarning!!.contains("magnetic insert not attached"))

        assertTrue(store.setInsertAttached("alice", true))
        val after = store.profile("alice")!!
        assertTrue(after.insertAttached)
        assertEquals("alice", store.state.value.activeProfileId)
        assertEquals(15.5f, PrescriptionLensProfileStore.effectiveVertexDistanceMm(after), 0f)
        val comp = PrescriptionLensProfileStore.magnificationCompensationScale(
            after,
            EyeSide.LEFT,
        )
        assertEquals(1f - 0.0155f * -5f, comp, 1e-5f)
        assertTrue(store.assessActiveProfile()!!.vertexDistanceWarning!!.contains("magnetic insert attached"))

        assertTrue(store.setInsertAttached("alice", true))
        assertTrue(store.setInsertAttached("alice", false))
        assertFalse(store.profile("alice")!!.insertAttached)
        assertFalse(store.setInsertAttached("ghost", true))
        assertFalse(store.setInsertAttached("", true))
    }

    @Test
    fun assessActiveProfileMatchesDirectAssessment() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile(
            "alice",
            profile(leftSphere = -6f, rightSphere = -4f, insertAttached = true),
        )
        val assessment = store.assessActiveProfile()!!
        assertEquals(store.activeProfile, assessment.profile)
        assertEquals(PrescriptionLensProfileStore.assess(store.activeProfile!!), assessment)
        assertTrue(assessment.highPrescription)
        assertEquals(15.5f, assessment.effectiveVertexDistanceMm, 0f)
        assertEquals(1.093f, assessment.leftCompensationScale, 1e-4f)
        assertEquals(1.062f, assessment.rightCompensationScale, 1e-4f)
        assertEquals(1.0775f, assessment.effectiveCompensationScale, 1e-4f)
    }

    @Test
    fun clearRemovesAllProfiles() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile("alice", profile(displayName = "Alice"))
        store.saveProfile("bob", profile(displayName = "Bob"))
        store.clear()
        assertTrue(store.state.value.isEmpty)
        assertNull(store.state.value.activeProfileId)
        assertNull(store.activeProfile)
        assertNull(store.profile("alice"))
        assertNotNull(store.state.value.lastMessage)
    }

    // ── JSON export / validated import ─────────────────────────────────────

    @Test
    fun exportJsonRoundTripsAllProfilesAndActiveSelection() {
        val source = PrescriptionLensProfileStore()
        source.saveProfile(
            "alice",
            profile(
                leftSphere = -6f,
                leftCylinder = -1.5f,
                leftAxis = 90f,
                rightSphere = -5.5f,
                rightCylinder = -0.75f,
                rightAxis = 180f,
                ipdMm = 60.5f,
                eyeReliefOffsetMm = 1.25f,
                insertAttached = true,
                displayName = "Alice",
            ),
        )
        source.saveProfile(
            "bob",
            profile(
                leftSphere = 1.25f,
                rightSphere = 1.5f,
                ipdMm = 66f,
                eyeReliefOffsetMm = -1f,
                insertAttached = false,
                displayName = "  Bob  ",
            ),
        )
        assertTrue(source.switchProfile("bob"))

        val exported = source.exportJson()
        assertTrue(exported.contains("\"schemaVersion\": 1"))
        assertTrue(exported.contains("\"activeProfileId\": \"bob\""))
        assertTrue(exported.contains("\"alice\""))
        assertTrue(exported.contains("\"bob\""))
        assertTrue(exported.contains("\"insertAttached\""))
        assertFalse(exported.contains("NaN"))

        val target = PrescriptionLensProfileStore()
        val result = target.importJson(exported)
        assertTrue("Expected success but got $result", result is PrescriptionImportResult.Success)
        val success = result as PrescriptionImportResult.Success
        assertEquals(2, success.importedProfileCount)
        assertEquals("bob", success.activeProfileId)
        assertEquals("bob", target.state.value.activeProfileId)
        assertEquals(source.state.value.profiles, target.state.value.profiles)
        assertEquals("Bob", target.profile("bob")!!.displayName)
        assertEquals(source.exportJson(), target.exportJson())
    }

    @Test
    fun emptyVaultExportImportsCleanly() {
        val source = PrescriptionLensProfileStore()
        val exported = source.exportJson()
        assertTrue(exported.contains("\"schemaVersion\": 1"))

        val target = PrescriptionLensProfileStore()
        target.saveProfile("old", profile(displayName = "Old"))
        val result = target.importJson(exported)
        assertTrue("Expected success but got $result", result is PrescriptionImportResult.Success)
        val success = result as PrescriptionImportResult.Success
        assertEquals(0, success.importedProfileCount)
        assertEquals("", success.activeProfileId)
        assertTrue(target.state.value.isEmpty)
        assertNull(target.state.value.activeProfileId)
        assertNull(target.activeProfile)

        val manual = target.importJson(
            """{"schemaVersion":1,"activeProfileId":"","profiles":{}}""",
        )
        assertTrue(manual is PrescriptionImportResult.Success)
        assertTrue(target.state.value.isEmpty)
    }

    @Test
    fun importRejectsMalformedJsonWithoutMutatingState() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile(
            "alice",
            profile(leftSphere = -4f, insertAttached = true, displayName = "Alice"),
        )
        val before = store.state.value
        val malformed = listOf(
            "",
            "   ",
            "not json",
            "[]",
            """{"schemaVersion":1,"activeProfileId":"alice","profiles":{"alice":{"ipdMm":"wide"}}}""",
            """{"schemaVersion":1,"activeProfileId":"alice","profiles":{"alice":{"leftEye":{"sphereDiopters":"zero"}}}}""",
        )
        for (payload in malformed) {
            assertImportFailure(store, payload)
            assertEquals("State changed after failed import: $payload", before, store.state.value)
        }
    }

    @Test
    fun importRejectsStructuralSchemaErrors() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile("keeper", profile(displayName = "Keeper"))
        val before = store.state.value

        assertImportFailure(
            store,
            """{"schemaVersion":2,"activeProfileId":"","profiles":{}}""",
            "schemaVersion",
        )
        assertImportFailure(
            store,
            """{"schemaVersion":0,"activeProfileId":"","profiles":{}}""",
            "schemaVersion",
        )
        assertImportFailure(
            store,
            """{"schemaVersion":1,"activeProfileId":"alice","profiles":{}}""",
            "activeProfileId",
        )
        assertImportFailure(
            store,
            """{"schemaVersion":1,"activeProfileId":"","profiles":{"alice":{}}}""",
            "activeProfileId",
        )
        assertImportFailure(
            store,
            """{"schemaVersion":1,"activeProfileId":"ghost","profiles":{"alice":{}}}""",
            "does not match",
        )
        assertImportFailure(
            store,
            """{"schemaVersion":1,"activeProfileId":"","profiles":{"":{}}}""",
            "blank userId",
        )
        assertImportFailure(
            store,
            """{"schemaVersion":1,"activeProfileId":" alice ","profiles":{" alice ":{}}}""",
            "whitespace",
        )
        val longKey = "u".repeat(65)
        assertImportFailure(
            store,
            """{"schemaVersion":1,"activeProfileId":"$longKey","profiles":{"$longKey":{}}}""",
            "at most 64",
        )
        assertEquals(before, store.state.value)
    }

    @Test
    fun importRejectsInvalidPrescriptionValues() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile("keeper", profile(displayName = "Keeper"))
        val before = store.state.value

        val cases = listOf(
            profileJson(leftSphere = "-12.25") to "profiles.alice.leftEye.sphereDiopters",
            profileJson(leftSphere = "6.25") to "profiles.alice.leftEye.sphereDiopters",
            profileJson(leftSphere = "1.1") to "0.25 D step",
            profileJson(leftCylinder = "-6.25") to "profiles.alice.leftEye.cylinderDiopters",
            profileJson(leftCylinder = "0.25") to "profiles.alice.leftEye.cylinderDiopters",
            profileJson(leftAxis = "-1.0") to "profiles.alice.leftEye.axisDegrees",
            profileJson(leftAxis = "181.0") to "profiles.alice.leftEye.axisDegrees",
            profileJson(rightSphere = "NaN") to "Malformed",
            profileJson(rightAxis = "181.0") to "profiles.alice.rightEye.axisDegrees",
            profileJson(ipd = "53.0") to "profiles.alice.ipdMm",
            profileJson(ipd = "75.0") to "profiles.alice.ipdMm",
            profileJson(offset = "-6.5") to "profiles.alice.eyeReliefOffsetMm",
            profileJson(offset = "6.5") to "profiles.alice.eyeReliefOffsetMm",
            profileJson(displayName = "x".repeat(41)) to "profiles.alice.displayName",
        )
        for ((profilePayload, expected) in cases) {
            assertImportFailure(store, bundleWithProfileJson(profilePayload), expected)
            assertEquals(before, store.state.value)
        }
    }

    @Test
    fun importIsAtomicWhenOneProfileInBundleIsInvalid() {
        val store = PrescriptionLensProfileStore()
        store.saveProfile("keeper", profile(displayName = "Keeper"))
        val before = store.state.value
        val payload = """{"schemaVersion":1,"activeProfileId":"good","profiles":{"good":{"ipdMm":63.0},"bad":{"ipdMm":99.0}}}"""
        val failure = assertImportFailure(store, payload, "profiles.bad.ipdMm")
        assertTrue(failure.errors.none { it.contains("profiles.good") })
        assertEquals(before, store.state.value)
        assertNull(store.profile("good"))
        assertNotNull(store.profile("keeper"))
    }

    @Test
    fun importAcceptsBoundaryValuesDefaultsAndUnknownKeys() {
        val store = PrescriptionLensProfileStore()
        val payload = """
            {
              "schemaVersion": 1,
              "activeProfileId": "edge",
              "futureTopLevel": "ignored",
              "profiles": {
                "edge": {
                  "displayName": "  Edge User  ",
                  "leftEye": { "sphereDiopters": -12.0, "cylinderDiopters": -6.0, "axisDegrees": 180.0, "extraEye": 1 },
                  "rightEye": { "sphereDiopters": 6.0, "cylinderDiopters": 0.0, "axisDegrees": 0.0 },
                  "ipdMm": 74.0,
                  "eyeReliefOffsetMm": 6.0,
                  "insertAttached": true,
                  "extraProfile": true
                }
              }
            }
        """.trimIndent()
        val result = store.importJson(payload)
        assertTrue("Expected success but got $result", result is PrescriptionImportResult.Success)
        val success = result as PrescriptionImportResult.Success
        assertEquals(1, success.importedProfileCount)
        assertEquals("edge", success.activeProfileId)
        assertEquals("edge", store.state.value.activeProfileId)

        val stored = store.activeProfile!!
        assertEquals("Edge User", stored.displayName)
        assertEquals(-12f, stored.leftEye.sphereDiopters, 0f)
        assertEquals(-6f, stored.leftEye.cylinderDiopters, 0f)
        assertEquals(180f, stored.leftEye.axisDegrees, 0f)
        assertEquals(6f, stored.rightEye.sphereDiopters, 0f)
        assertEquals(0f, stored.rightEye.cylinderDiopters, 0f)
        assertEquals(0f, stored.rightEye.axisDegrees, 0f)
        assertEquals(74f, stored.ipdMm, 0f)
        assertEquals(6f, stored.eyeReliefOffsetMm, 0f)
        assertTrue(stored.insertAttached)
        assertEquals(20f, PrescriptionLensProfileStore.effectiveVertexDistanceMm(stored), 0f)

        val defaultsResult = store.importJson(
            """{"schemaVersion":1,"activeProfileId":"guest","profiles":{"guest":{}}}""",
        )
        assertTrue(defaultsResult is PrescriptionImportResult.Success)
        assertEquals(UserPrescriptionProfile(), store.profile("guest"))
        assertEquals("guest", store.state.value.activeProfileId)
        assertEquals(1, store.state.value.profiles.size)
    }

    @Test
    fun validateBundleAcceptsValidAndFlagsMultipleErrors() {
        val valid = PrescriptionProfileBundle(
            schemaVersion = 1,
            activeProfileId = "alice",
            profiles = mapOf("alice" to profile(leftSphere = -4f)),
        )
        assertEquals(emptyList<String>(), PrescriptionLensProfileStore.validateBundle(valid))

        val invalid = PrescriptionProfileBundle(
            schemaVersion = 9,
            activeProfileId = "ghost",
            profiles = mapOf(
                "alice" to profile(ipdMm = 99f),
                " bad " to profile(leftSphere = 1.1f),
            ),
        )
        val errors = PrescriptionLensProfileStore.validateBundle(invalid)
        assertTrue(errors.any { it.contains("schemaVersion") })
        assertTrue(errors.any { it.contains("profiles.alice.ipdMm") })
        assertTrue(errors.any { it.contains("profiles. bad .leftEye.sphereDiopters") })
        assertTrue(errors.any { it.contains("whitespace") })
        assertTrue(errors.any { it.contains("does not match") })
    }
}
