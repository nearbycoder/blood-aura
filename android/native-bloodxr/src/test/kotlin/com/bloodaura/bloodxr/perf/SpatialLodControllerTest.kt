package com.bloodaura.bloodxr.perf

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialLodControllerTest {

    private val defaultCamera = LodCamera()

    private fun objectAtAngleDeg(
        angleDeg: Float,
        offsetDeg: Float = 0f,
        entityId: Int = 1,
        radius: Float = 1f,
        baseTriangles: Int = DEFAULT_LOD_BASE_TRIANGLES,
    ): LodObject {
        val halfRad = Math.toRadians(angleDeg.toDouble() / 2.0)
        val distance = radius.toDouble() / tan(halfRad)
        val offsetRad = Math.toRadians(offsetDeg.toDouble())
        val center = LodVec3(
            x = (distance * sin(offsetRad)).toFloat(),
            y = 0f,
            z = (-distance * cos(offsetRad)).toFloat(),
        )
        return LodObject(
            entityId = entityId,
            center = center,
            radius = radius,
            baseTriangles = baseTriangles,
        )
    }

    private fun evaluateAngle(
        controller: SpatialLodController,
        angleDeg: Float,
        offsetDeg: Float = 0f,
        entityId: Int = 1,
        thermal: ThermalLodTier = ThermalLodTier.NOMINAL,
    ): LodSelection = controller.evaluate(
        defaultCamera,
        objectAtAngleDeg(angleDeg, offsetDeg, entityId),
        thermal,
    )

    // ------------------------------------------------------------------
    // Constants, enums and config validation
    // ------------------------------------------------------------------

    @Test
    fun constants_matchAuraDisplayProfile() {
        assertEquals(70f, AURA_LOD_FOV_DEG, 0f)
        assertEquals(1920f, AURA_LOD_EYE_WIDTH_PX, 0f)
        assertEquals(1200f, AURA_LOD_EYE_HEIGHT_PX, 0f)
        assertEquals(32f, AURA_LOD_PIXELS_PER_DEGREE, 0f)
        assertEquals(120, AURA_LOD_REFRESH_HZ)
        assertEquals(20f, AURA_LOD_FOVEAL_FULL_CONE_DEG, 0f)
        assertEquals(10f, AURA_LOD_FOVEAL_HALF_ANGLE_DEG, 0f)
        assertEquals(0.15f, AURA_LOD_SUBPIXEL_ANGLE_DEG, 0f)
        assertEquals(5f, AURA_LOD_SUBPIXEL_PIXELS, 0f)
        assertEquals(0.12f, AURA_LOD_HYSTERESIS_FRACTION, 0f)
        assertEquals(256, MAX_LOD_BATCH_OBJECTS)
    }

    @Test
    fun lodTiers_orderFromHeroToCulled() {
        assertEquals(
            listOf(
                LodTier.LOD0_HERO,
                LodTier.LOD1_HIGH,
                LodTier.LOD2_MEDIUM,
                LodTier.LOD3_IMPOSTOR,
                LodTier.CULLED_SUBPIXEL,
            ),
            LodTier.entries,
        )
        assertTrue(LodTier.LOD0_HERO.isVisible)
        assertTrue(LodTier.LOD1_HIGH.isVisible)
        assertTrue(LodTier.LOD2_MEDIUM.isVisible)
        assertTrue(LodTier.LOD3_IMPOSTOR.isVisible)
        assertFalse(LodTier.CULLED_SUBPIXEL.isVisible)
        for (i in 0 until LodTier.entries.lastIndex) {
            assertTrue(LodTier.entries[i].ordinal < LodTier.entries[i + 1].ordinal)
        }
        assertEquals(LodTier.LOD2_MEDIUM, LodTier.fromIndex(2))
        assertEquals(LodTier.LOD0_HERO, LodTier.fromIndex(-5))
        assertEquals(LodTier.CULLED_SUBPIXEL, LodTier.fromIndex(99))
    }

    @Test
    fun config_defaults_matchAuraProfile() {
        val config = LodSelectorConfig()
        assertEquals(32f, config.pixelsPerDegree, 0f)
        assertEquals(10f, config.fovealHalfAngleDeg, 0f)
        assertEquals(0.12f, config.hysteresisFraction, 0f)
        assertEquals(0.15f, config.subpixelAngleDeg, 0f)
        assertEquals(5f, config.subpixelPixels, 0f)
        assertEquals(listOf(12f, 4f, 1f), config.lodThresholdsDeg)
        assertEquals(listOf(1f, 1.4f, 1.9f, 2.6f), config.thermalThresholdScales)
        assertEquals(1, config.fovealLodBias)
        assertEquals(listOf(100, 40, 15, 5, 0), config.trianglePercentByTier)
        assertTrue(config.foveationEnabled)
    }

    @Test
    fun config_rejectsInvalidPixelDensity() {
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(pixelsPerDegree = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(pixelsPerDegree = -32f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(pixelsPerDegree = Float.NaN)
        }
    }

    @Test
    fun config_rejectsInvalidFovealHalfAngle() {
        for (bad in listOf(-1f, 0f, 91f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                LodSelectorConfig(fovealHalfAngleDeg = bad)
            }
        }
    }

    @Test
    fun config_rejectsInvalidHysteresis() {
        for (bad in listOf(-0.1f, 1f, 1.5f, Float.NaN)) {
            assertThrows(IllegalArgumentException::class.java) {
                LodSelectorConfig(hysteresisFraction = bad)
            }
        }
    }

    @Test
    fun config_rejectsInvalidSubpixelFloors() {
        for (bad in listOf(-0.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                LodSelectorConfig(subpixelAngleDeg = bad)
            }
            assertThrows(IllegalArgumentException::class.java) {
                LodSelectorConfig(subpixelPixels = bad)
            }
        }
    }

    @Test
    fun config_rejectsInvalidThresholds() {
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(lodThresholdsDeg = listOf(12f, 4f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(lodThresholdsDeg = listOf(4f, 12f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(lodThresholdsDeg = listOf(12f, 12f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(lodThresholdsDeg = listOf(12f, 4f, 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(lodThresholdsDeg = listOf(12f, 4f, Float.NaN))
        }
    }

    @Test
    fun config_rejectsInvalidThermalScales() {
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(thermalThresholdScales = listOf(1f, 1.4f, 1.9f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(thermalThresholdScales = listOf(1f, 0f, 1.9f, 2.6f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(thermalThresholdScales = listOf(1f, 1.4f, Float.NaN, 2.6f))
        }
    }

    @Test
    fun config_rejectsInvalidFovealBias() {
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(fovealLodBias = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(fovealLodBias = 4)
        }
    }

    @Test
    fun config_rejectsInvalidTrianglePercentages() {
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(trianglePercentByTier = listOf(100, 40, 15, 5))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(trianglePercentByTier = listOf(100, 40, 15, 5, 101))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LodSelectorConfig(trianglePercentByTier = listOf(100, 40, -1, 5, 0))
        }
    }

    // ------------------------------------------------------------------
    // Angular math mirror
    // ------------------------------------------------------------------

    @Test
    fun angularDiameter_knownValues() {
        assertEquals(90f, SpatialLodController.projectedAngularDiameterDeg(1f, 1f), 1e-3f)
        assertEquals(11.4212f, SpatialLodController.projectedAngularDiameterDeg(1f, 10f), 1e-2f)
        // 1 / (1 / tan(5 deg)) subtends 10 degrees.
        val distanceForTenDeg = (1.0 / tan(Math.toRadians(5.0))).toFloat()
        assertEquals(10f, SpatialLodController.projectedAngularDiameterDeg(1f, distanceForTenDeg), 1e-2f)
        assertEquals(60f, SpatialLodController.projectedAngularDiameterDeg(1f, 1.7320508f), 0.05f)
    }

    @Test
    fun angularDiameter_handlesDegenerateInputs() {
        assertEquals(0f, SpatialLodController.projectedAngularDiameterDeg(0f, 10f), 0f)
        assertEquals(0f, SpatialLodController.projectedAngularDiameterDeg(-1f, 10f), 0f)
        assertEquals(0f, SpatialLodController.projectedAngularDiameterDeg(Float.NaN, 10f), 0f)
        assertEquals(0f, SpatialLodController.projectedAngularDiameterDeg(1f, Float.NaN), 0f)
        assertEquals(0f, SpatialLodController.projectedAngularDiameterDeg(Float.POSITIVE_INFINITY, 10f), 0f)
    }

    @Test
    fun angularDiameter_cameraInsideSphereIsFullHemisphere() {
        assertEquals(180f, SpatialLodController.projectedAngularDiameterDeg(1f, 0f), 0f)
        assertEquals(180f, SpatialLodController.projectedAngularDiameterDeg(1f, -2f), 0f)
        assertEquals(180f, SpatialLodController.projectedAngularDiameterDeg(100f, 0f), 0f)
    }

    @Test
    fun angularDiameter_smallAnglesAreLinear() {
        val near = SpatialLodController.projectedAngularDiameterDeg(0.001f, 10f)
        val doubleRadius = SpatialLodController.projectedAngularDiameterDeg(0.002f, 10f)
        val halfDistance = SpatialLodController.projectedAngularDiameterDeg(0.001f, 5f)
        assertEquals(0.011459f, near, 1e-5f)
        assertEquals(near * 2f, doubleRadius, 1e-5f)
        assertEquals(near * 2f, halfDistance, 1e-5f)
    }

    @Test
    fun pixelCoverage_atAuraPpd() {
        assertEquals(32f, SpatialLodController.pixelCoverage(1f), 0f)
        assertEquals(384f, SpatialLodController.pixelCoverage(12f), 0f)
        assertEquals(128f, SpatialLodController.pixelCoverage(4f), 0f)
        assertEquals(4.8f, SpatialLodController.pixelCoverage(0.15f), 1e-4f)
        assertEquals(2240f, SpatialLodController.pixelCoverage(70f), 0f)
        assertEquals(20f, SpatialLodController.pixelCoverage(1f, 20f), 0f)
    }

    @Test
    fun pixelCoverage_invalidInputsReturnZero() {
        assertEquals(0f, SpatialLodController.pixelCoverage(0f), 0f)
        assertEquals(0f, SpatialLodController.pixelCoverage(-1f), 0f)
        assertEquals(0f, SpatialLodController.pixelCoverage(Float.NaN), 0f)
        assertEquals(0f, SpatialLodController.pixelCoverage(1f, 0f), 0f)
        assertEquals(0f, SpatialLodController.pixelCoverage(1f, -3f), 0f)
    }

    @Test
    fun angularOffset_zeroOnGazeAxis() {
        val offset = SpatialLodController.angularOffsetDeg(defaultCamera, LodVec3(0f, 0f, -10f))
        assertEquals(0f, offset, 1e-4f)
    }

    @Test
    fun angularOffset_matchesOffAxisAngle() {
        for (degrees in listOf(5f, 10f, 30f, 45f, 75f, 120f)) {
            val rad = Math.toRadians(degrees.toDouble())
            val center = LodVec3(
                x = (10.0 * sin(rad)).toFloat(),
                y = 0f,
                z = (-10.0 * cos(rad)).toFloat(),
            )
            assertEquals(
                degrees,
                SpatialLodController.angularOffsetDeg(defaultCamera, center),
                0.02f,
            )
        }
    }

    @Test
    fun angularOffset_respectsCustomCameraOrientation() {
        val camera = LodCamera(
            position = LodVec3(1f, 2f, 3f),
            forward = LodVec3(0f, 1f, 0f),
        )
        assertEquals(
            0f,
            SpatialLodController.angularOffsetDeg(camera, LodVec3(1f, 5f, 3f)),
            1e-4f,
        )
        assertEquals(
            90f,
            SpatialLodController.angularOffsetDeg(camera, LodVec3(4f, 2f, 3f)),
            1e-3f,
        )
        assertEquals(
            180f,
            SpatialLodController.angularOffsetDeg(camera, LodVec3(1f, -5f, 3f)),
            0.05f,
        )
    }

    @Test
    fun angularOffset_degenerateInputsFallbackToZero() {
        assertEquals(
            0f,
            SpatialLodController.angularOffsetDeg(
                LodCamera(forward = LodVec3(0f, 0f, 0f)),
                LodVec3(0f, 0f, -10f),
            ),
            0f,
        )
        assertEquals(
            0f,
            SpatialLodController.angularOffsetDeg(defaultCamera, LodVec3(0f, 0f, 0f)),
            0f,
        )
        assertEquals(
            0f,
            SpatialLodController.angularOffsetDeg(
                LodCamera(forward = LodVec3(Float.NaN, 0f, 0f)),
                LodVec3(0f, 0f, -10f),
            ),
            0f,
        )
    }

    // ------------------------------------------------------------------
    // Nominal classification
    // ------------------------------------------------------------------

    @Test
    fun classify_lod0Hero() {
        val controller = SpatialLodController()
        val selection = evaluateAngle(controller, 20f)
        assertTrue(selection.valid)
        assertEquals(LodTier.LOD0_HERO, selection.tier)
        assertEquals(LodTier.LOD0_HERO, selection.rawTier)
        assertEquals(20f, selection.angularDeg, 0.05f)
        assertEquals(640f, selection.pixelCoverage, 1f)
        assertTrue(selection.foveated)
        assertFalse(selection.hysteresisHeld)
    }

    @Test
    fun classify_lod1High() {
        val selection = evaluateAngle(SpatialLodController(), 6f)
        assertEquals(LodTier.LOD1_HIGH, selection.tier)
        assertEquals(LodTier.LOD1_HIGH, selection.rawTier)
        assertEquals(192f, selection.pixelCoverage, 1f)
    }

    @Test
    fun classify_lod2Medium() {
        val selection = evaluateAngle(SpatialLodController(), 2f)
        assertEquals(LodTier.LOD2_MEDIUM, selection.tier)
        assertEquals(64f, selection.pixelCoverage, 0.5f)
    }

    @Test
    fun classify_lod3Impostor() {
        val selection = evaluateAngle(SpatialLodController(), 0.5f)
        assertEquals(LodTier.LOD3_IMPOSTOR, selection.tier)
        assertEquals(16f, selection.pixelCoverage, 0.1f)
        assertTrue(selection.valid)
    }

    @Test
    fun classify_cullsSubpixel() {
        val selection = evaluateAngle(SpatialLodController(), 0.1f)
        assertEquals(LodTier.CULLED_SUBPIXEL, selection.tier)
        assertEquals(LodTier.CULLED_SUBPIXEL, selection.rawTier)
        assertEquals(3.2f, selection.pixelCoverage, 0.05f)
        assertTrue(selection.valid)
        assertFalse(selection.tier.isVisible)
    }

    @Test
    fun classify_pixelFloorAloneCulls() {
        val config = LodSelectorConfig(subpixelAngleDeg = 0f)
        val culled = evaluateAngle(SpatialLodController(config), 0.15f)
        assertEquals(LodTier.CULLED_SUBPIXEL, culled.tier)
        assertEquals(4.8f, culled.pixelCoverage, 0.01f)

        val visible = evaluateAngle(SpatialLodController(config), 0.16f)
        assertEquals(LodTier.LOD3_IMPOSTOR, visible.tier)
        assertEquals(5.12f, visible.pixelCoverage, 0.02f)
    }

    @Test
    fun classify_angularFloorAloneCulls() {
        val config = LodSelectorConfig(subpixelPixels = 0f)
        val culled = evaluateAngle(SpatialLodController(config), 0.14f)
        assertEquals(LodTier.CULLED_SUBPIXEL, culled.tier)

        val visible = evaluateAngle(SpatialLodController(config), 0.16f)
        assertEquals(LodTier.LOD3_IMPOSTOR, visible.tier)
    }

    @Test
    fun classify_boundaryAngles() {
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(SpatialLodController(), 12.3f).tier)
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(SpatialLodController(), 11.8f).tier)
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(SpatialLodController(), 4.2f).tier)
        assertEquals(LodTier.LOD2_MEDIUM, evaluateAngle(SpatialLodController(), 3.8f).tier)
        assertEquals(LodTier.LOD2_MEDIUM, evaluateAngle(SpatialLodController(), 1.1f).tier)
        assertEquals(LodTier.LOD3_IMPOSTOR, evaluateAngle(SpatialLodController(), 0.9f).tier)
    }

    @Test
    fun classify_zeroRadiusCulledValid() {
        val controller = SpatialLodController()
        val selection = controller.evaluate(
            defaultCamera,
            LodObject(entityId = 7, center = LodVec3(0f, 0f, -5f), radius = 0f),
        )
        assertTrue(selection.valid)
        assertEquals(LodTier.CULLED_SUBPIXEL, selection.tier)
        assertEquals(0f, selection.angularDeg, 0f)
        assertEquals(0f, selection.pixelCoverage, 0f)
        assertEquals(LodTier.CULLED_SUBPIXEL, controller.rawTierFor(7))
    }

    @Test
    fun classify_cameraInsideSphereIsLod0() {
        val selection = SpatialLodController().evaluate(
            defaultCamera,
            LodObject(entityId = 1, center = LodVec3(0f, 0f, 0f), radius = 1f),
        )
        assertEquals(180f, selection.angularDeg, 0f)
        assertEquals(LodTier.LOD0_HERO, selection.tier)
        assertTrue(selection.foveated)
    }

    @Test
    fun classify_radiusAffectsTierAtFixedDistance() {
        val camera = defaultCamera
        val small = SpatialLodController().evaluate(
            camera,
            LodObject(1, LodVec3(0f, 0f, -10f), radius = 0.01f),
        )
        val medium = SpatialLodController().evaluate(
            camera,
            LodObject(2, LodVec3(0f, 0f, -10f), radius = 0.5f),
        )
        val large = SpatialLodController().evaluate(
            camera,
            LodObject(3, LodVec3(0f, 0f, -10f), radius = 5f),
        )
        assertEquals(LodTier.CULLED_SUBPIXEL, small.tier)
        assertEquals(LodTier.LOD1_HIGH, medium.tier)
        assertEquals(LodTier.LOD0_HERO, large.tier)
    }

    // ------------------------------------------------------------------
    // Foveated bias
    // ------------------------------------------------------------------

    @Test
    fun foveal_insideConeNoBias() {
        val selection = evaluateAngle(SpatialLodController(), 20f, offsetDeg = 5f)
        assertTrue(selection.foveated)
        assertEquals(5f, selection.angularOffsetDeg, 0.05f)
        assertEquals(LodTier.LOD0_HERO, selection.rawTier)
        assertEquals(LodTier.LOD0_HERO, selection.tier)
    }

    @Test
    fun foveal_outsideConeShiftsDownOneTier() {
        val selection = evaluateAngle(SpatialLodController(), 20f, offsetDeg = 15f)
        assertFalse(selection.foveated)
        assertEquals(15f, selection.angularOffsetDeg, 0.05f)
        assertEquals(LodTier.LOD0_HERO, selection.rawTier)
        assertEquals(LodTier.LOD1_HIGH, selection.tier)
    }

    @Test
    fun foveal_shiftsEachTierByOneAndClampsAtImpostor() {
        val high = evaluateAngle(SpatialLodController(), 6f, offsetDeg = 30f)
        assertEquals(LodTier.LOD1_HIGH, high.rawTier)
        assertEquals(LodTier.LOD2_MEDIUM, high.tier)

        val medium = evaluateAngle(SpatialLodController(), 2f, offsetDeg = 30f)
        assertEquals(LodTier.LOD2_MEDIUM, medium.rawTier)
        assertEquals(LodTier.LOD3_IMPOSTOR, medium.tier)

        val impostor = evaluateAngle(SpatialLodController(), 0.5f, offsetDeg = 30f)
        assertEquals(LodTier.LOD3_IMPOSTOR, impostor.rawTier)
        assertEquals(LodTier.LOD3_IMPOSTOR, impostor.tier)
    }

    @Test
    fun foveal_coneBoundarySitsAtTenDegrees() {
        val inside = evaluateAngle(SpatialLodController(), 20f, offsetDeg = 9.5f)
        assertTrue(inside.foveated)
        assertEquals(LodTier.LOD0_HERO, inside.tier)

        val outside = evaluateAngle(SpatialLodController(), 20f, offsetDeg = 10.5f)
        assertFalse(outside.foveated)
        assertEquals(LodTier.LOD1_HIGH, outside.tier)
    }

    @Test
    fun foveal_disabledNoBias() {
        val controller = SpatialLodController(LodSelectorConfig(foveationEnabled = false))
        val selection = evaluateAngle(controller, 20f, offsetDeg = 40f)
        assertFalse(selection.foveated)
        assertEquals(LodTier.LOD0_HERO, selection.rawTier)
        assertEquals(LodTier.LOD0_HERO, selection.tier)
    }

    @Test
    fun foveal_customBiasAndConeAngle() {
        val config = LodSelectorConfig(fovealLodBias = 2, fovealHalfAngleDeg = 5f)
        val outside = evaluateAngle(SpatialLodController(config), 20f, offsetDeg = 8f)
        assertFalse(outside.foveated)
        assertEquals(LodTier.LOD0_HERO, outside.rawTier)
        assertEquals(LodTier.LOD2_MEDIUM, outside.tier)

        val inside = evaluateAngle(SpatialLodController(config), 20f, offsetDeg = 4f)
        assertTrue(inside.foveated)
        assertEquals(LodTier.LOD0_HERO, inside.tier)
    }

    @Test
    fun foveal_zeroBiasDoesNotShift() {
        val controller = SpatialLodController(LodSelectorConfig(fovealLodBias = 0))
        val selection = evaluateAngle(controller, 20f, offsetDeg = 35f)
        assertFalse(selection.foveated)
        assertEquals(LodTier.LOD0_HERO, selection.tier)
    }

    @Test
    fun foveal_culledObjectStaysCulled() {
        val selection = evaluateAngle(SpatialLodController(), 0.1f, offsetDeg = 40f)
        assertFalse(selection.foveated)
        assertEquals(LodTier.CULLED_SUBPIXEL, selection.rawTier)
        assertEquals(LodTier.CULLED_SUBPIXEL, selection.tier)
    }

    @Test
    fun foveal_biasDoesNotCorruptHysteresisState() {
        val controller = SpatialLodController()
        val outside = evaluateAngle(controller, 20f, offsetDeg = 30f, entityId = 3)
        assertEquals(LodTier.LOD0_HERO, outside.rawTier)
        assertEquals(LodTier.LOD1_HIGH, outside.tier)
        assertEquals(LodTier.LOD0_HERO, controller.rawTierFor(3))

        // Now shrink to 11 deg inside the fovea: hysteresis holds raw LOD0.
        val shrunk = evaluateAngle(controller, 11f, offsetDeg = 0f, entityId = 3)
        assertTrue(shrunk.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, shrunk.rawTier)
        assertEquals(LodTier.LOD0_HERO, shrunk.tier)
    }

    // ------------------------------------------------------------------
    // Hysteresis
    // ------------------------------------------------------------------

    @Test
    fun hysteresis_firstEvaluationUsesNominalThresholds() {
        assertEquals(
            LodTier.LOD1_HIGH,
            evaluateAngle(SpatialLodController(), 11f, entityId = 1).tier,
        )
        assertEquals(
            LodTier.LOD0_HERO,
            evaluateAngle(SpatialLodController(), 13f, entityId = 1).tier,
        )
    }

    @Test
    fun hysteresis_holdsLod0WithinDeadband() {
        val controller = SpatialLodController()
        val first = evaluateAngle(controller, 13f)
        assertEquals(LodTier.LOD0_HERO, first.tier)
        assertFalse(first.hysteresisHeld)

        val held = evaluateAngle(controller, 11f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, held.rawTier)
        assertEquals(LodTier.LOD0_HERO, held.tier)

        val dropped = evaluateAngle(controller, 10.3f)
        assertFalse(dropped.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, dropped.rawTier)
        assertEquals(LodTier.LOD1_HIGH, dropped.tier)
    }

    @Test
    fun hysteresis_holdsLod1WithinDeadband() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(controller, 6f).tier)

        val held = evaluateAngle(controller, 3.8f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, held.tier)

        val dropped = evaluateAngle(controller, 3.3f)
        assertFalse(dropped.hysteresisHeld)
        assertEquals(LodTier.LOD2_MEDIUM, dropped.tier)
    }

    @Test
    fun hysteresis_holdsLod2WithinDeadband() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD2_MEDIUM, evaluateAngle(controller, 2f).tier)

        val held = evaluateAngle(controller, 0.92f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD2_MEDIUM, held.tier)

        val dropped = evaluateAngle(controller, 0.82f)
        assertFalse(dropped.hysteresisHeld)
        assertEquals(LodTier.LOD3_IMPOSTOR, dropped.tier)
    }

    @Test
    fun hysteresis_holdsLod3WithinDeadband() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD3_IMPOSTOR, evaluateAngle(controller, 0.5f).tier)

        val held = evaluateAngle(controller, 0.145f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD3_IMPOSTOR, held.tier)

        val dropped = evaluateAngle(controller, 0.13f)
        assertFalse(dropped.hysteresisHeld)
        assertEquals(LodTier.CULLED_SUBPIXEL, dropped.tier)
    }

    @Test
    fun hysteresis_holdsCulledWithinDeadband() {
        val controller = SpatialLodController()
        assertEquals(LodTier.CULLED_SUBPIXEL, evaluateAngle(controller, 0.1f).tier)

        val held = evaluateAngle(controller, 0.16f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.CULLED_SUBPIXEL, held.tier)

        val promoted = evaluateAngle(controller, 0.19f)
        assertFalse(promoted.hysteresisHeld)
        assertEquals(LodTier.LOD3_IMPOSTOR, promoted.tier)
    }

    @Test
    fun hysteresis_upgradeLod1ToLod0RequiresUpperBand() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(controller, 5f).tier)

        val held = evaluateAngle(controller, 13f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, held.rawTier)
        assertEquals(LodTier.LOD1_HIGH, held.tier)

        val promoted = evaluateAngle(controller, 13.7f)
        assertFalse(promoted.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, promoted.tier)
    }

    @Test
    fun hysteresis_upgradeLod2ToLod1RequiresUpperBand() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD2_MEDIUM, evaluateAngle(controller, 2f).tier)

        val held = evaluateAngle(controller, 4.2f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD2_MEDIUM, held.tier)

        val promoted = evaluateAngle(controller, 4.7f)
        assertFalse(promoted.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, promoted.tier)
    }

    @Test
    fun hysteresis_upgradeLod3ToLod2RequiresUpperBand() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD3_IMPOSTOR, evaluateAngle(controller, 0.5f).tier)

        val held = evaluateAngle(controller, 1.05f)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD3_IMPOSTOR, held.tier)

        val promoted = evaluateAngle(controller, 1.18f)
        assertFalse(promoted.hysteresisHeld)
        assertEquals(LodTier.LOD2_MEDIUM, promoted.tier)
    }

    @Test
    fun hysteresis_microSwayAroundHeroBoundaryNeverPops() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(controller, 12.5f).tier)
        for (angle in listOf(11.5f, 12.3f, 11.8f, 12.1f, 11.6f, 12.4f, 11.2f)) {
            val selection = evaluateAngle(controller, angle)
            assertEquals(LodTier.LOD0_HERO, selection.tier)
        }

        val highController = SpatialLodController()
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(highController, 11f).tier)
        for (angle in listOf(12.5f, 11.8f, 12.6f, 12.0f, 12.4f, 11.5f)) {
            val selection = evaluateAngle(highController, angle)
            assertEquals(LodTier.LOD1_HIGH, selection.tier)
        }
    }

    @Test
    fun hysteresis_zeroFractionDisablesDeadband() {
        val controller = SpatialLodController(LodSelectorConfig(hysteresisFraction = 0f))
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(controller, 13f).tier)
        val dropped = evaluateAngle(controller, 11.9f)
        assertFalse(dropped.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, dropped.tier)
        val promoted = evaluateAngle(controller, 12.1f)
        assertFalse(promoted.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, promoted.tier)
    }

    @Test
    fun hysteresis_heldFlagFalseWhenCandidateMatchesPrevious() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(controller, 15f).tier)
        val same = evaluateAngle(controller, 14f)
        assertFalse(same.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, same.tier)
    }

    @Test
    fun hysteresis_stateIsIndependentPerEntity() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(controller, 13f, entityId = 1).tier)
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(controller, 11f, entityId = 2).tier)

        val entity1 = evaluateAngle(controller, 11f, entityId = 1)
        assertTrue(entity1.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, entity1.tier)
        assertEquals(LodTier.LOD0_HERO, controller.rawTierFor(1))

        val entity2 = evaluateAngle(controller, 13f, entityId = 2)
        assertTrue(entity2.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, entity2.tier)
        assertEquals(LodTier.LOD1_HIGH, controller.rawTierFor(2))
    }

    // ------------------------------------------------------------------
    // Thermal bias
    // ------------------------------------------------------------------

    @Test
    fun thermal_moderateShiftsThresholdsSmoothly() {
        val config = LodSelectorConfig()
        val nominal = evaluateAngle(
            SpatialLodController(config),
            15f,
            thermal = ThermalLodTier.NOMINAL,
        )
        assertEquals(LodTier.LOD0_HERO, nominal.tier)

        val moderate = evaluateAngle(
            SpatialLodController(config),
            15f,
            thermal = ThermalLodTier.MODERATE,
        )
        assertEquals(LodTier.LOD1_HIGH, moderate.tier)

        val moderateHero = evaluateAngle(
            SpatialLodController(config),
            17.5f,
            thermal = ThermalLodTier.MODERATE,
        )
        assertEquals(LodTier.LOD0_HERO, moderateHero.tier)
    }

    @Test
    fun thermal_scalingIsMonotonicAcrossThermalTiers() {
        val thermalOrder = ThermalLodTier.entries
        assertEquals(
            listOf(
                ThermalLodTier.NOMINAL,
                ThermalLodTier.MODERATE,
                ThermalLodTier.ELEVATED,
                ThermalLodTier.CRITICAL,
            ),
            thermalOrder,
        )
        for (angle in listOf(0.5f, 2f, 6f, 15f, 20f, 30f)) {
            var previousOrdinal = -1
            for (thermal in thermalOrder) {
                val selection = evaluateAngle(
                    SpatialLodController(),
                    angle,
                    thermal = thermal,
                )
                assertTrue(selection.tier.ordinal >= previousOrdinal)
                previousOrdinal = selection.tier.ordinal
            }
        }
    }

    @Test
    fun thermal_criticalCullsLargerSpheres() {
        val nominal = evaluateAngle(
            SpatialLodController(),
            0.3f,
            thermal = ThermalLodTier.NOMINAL,
        )
        assertEquals(LodTier.LOD3_IMPOSTOR, nominal.tier)

        val critical = evaluateAngle(
            SpatialLodController(),
            0.3f,
            thermal = ThermalLodTier.CRITICAL,
        )
        assertEquals(LodTier.CULLED_SUBPIXEL, critical.tier)
    }

    @Test
    fun thermal_biasTakesEffectAndReleasesWithoutCorruptingState() {
        val controller = SpatialLodController()
        assertEquals(
            LodTier.LOD0_HERO,
            evaluateAngle(controller, 15f, thermal = ThermalLodTier.NOMINAL).tier,
        )
        val critical = evaluateAngle(controller, 15f, thermal = ThermalLodTier.CRITICAL)
        assertEquals(LodTier.LOD1_HIGH, critical.tier)
        assertEquals(LodTier.LOD1_HIGH, controller.rawTierFor(1))

        val released = evaluateAngle(controller, 15f, thermal = ThermalLodTier.NOMINAL)
        assertEquals(LodTier.LOD0_HERO, released.tier)
        assertEquals(LodTier.LOD0_HERO, controller.rawTierFor(1))
    }

    // ------------------------------------------------------------------
    // Triangle budget estimation
    // ------------------------------------------------------------------

    @Test
    fun estimateTriangles_defaultPercentages() {
        val config = LodSelectorConfig()
        assertEquals(10_000, SpatialLodController.estimateTriangles(10_000, LodTier.LOD0_HERO, config))
        assertEquals(4_000, SpatialLodController.estimateTriangles(10_000, LodTier.LOD1_HIGH, config))
        assertEquals(1_500, SpatialLodController.estimateTriangles(10_000, LodTier.LOD2_MEDIUM, config))
        assertEquals(500, SpatialLodController.estimateTriangles(10_000, LodTier.LOD3_IMPOSTOR, config))
        assertEquals(0, SpatialLodController.estimateTriangles(10_000, LodTier.CULLED_SUBPIXEL, config))
    }

    @Test
    fun estimateTriangles_nonPositiveBaseReturnsZero() {
        assertEquals(0, SpatialLodController.estimateTriangles(0, LodTier.LOD0_HERO))
        assertEquals(0, SpatialLodController.estimateTriangles(-500, LodTier.LOD0_HERO))
        assertEquals(0, SpatialLodController.estimateTriangles(-500, LodTier.LOD3_IMPOSTOR))
    }

    @Test
    fun estimateTriangles_truncatesIntegerPercentage() {
        assertEquals(333, SpatialLodController.estimateTriangles(333, LodTier.LOD0_HERO))
        assertEquals(133, SpatialLodController.estimateTriangles(333, LodTier.LOD1_HIGH))
        assertEquals(49, SpatialLodController.estimateTriangles(333, LodTier.LOD2_MEDIUM))
        assertEquals(16, SpatialLodController.estimateTriangles(333, LodTier.LOD3_IMPOSTOR))
    }

    @Test
    fun estimateTriangles_customPercentages() {
        val config = LodSelectorConfig(trianglePercentByTier = listOf(50, 25, 10, 0, 0))
        assertEquals(500, SpatialLodController.estimateTriangles(1_000, LodTier.LOD0_HERO, config))
        assertEquals(250, SpatialLodController.estimateTriangles(1_000, LodTier.LOD1_HIGH, config))
        assertEquals(100, SpatialLodController.estimateTriangles(1_000, LodTier.LOD2_MEDIUM, config))
        assertEquals(0, SpatialLodController.estimateTriangles(1_000, LodTier.LOD3_IMPOSTOR, config))
        assertEquals(0, SpatialLodController.estimateTriangles(1_000, LodTier.CULLED_SUBPIXEL, config))
    }

    @Test
    fun estimateTriangles_largeBaseDoesNotOverflowInt() {
        val base = 1_000_000_000
        assertEquals(400_000_000, SpatialLodController.estimateTriangles(base, LodTier.LOD1_HIGH))
        assertEquals(150_000_000, SpatialLodController.estimateTriangles(base, LodTier.LOD2_MEDIUM))
        assertEquals(1_000_000_000, SpatialLodController.estimateTriangles(base, LodTier.LOD0_HERO))
    }

    // ------------------------------------------------------------------
    // Batch evaluation and controller state
    // ------------------------------------------------------------------

    @Test
    fun batch_evaluatesAllObjectsAndCountsTiers() {
        val controller = SpatialLodController()
        val objects = listOf(
            objectAtAngleDeg(20f, entityId = 1),
            objectAtAngleDeg(6f, entityId = 2),
            objectAtAngleDeg(2f, entityId = 3),
            objectAtAngleDeg(0.5f, entityId = 4),
            objectAtAngleDeg(0.1f, entityId = 5),
        )
        val result = controller.evaluateBatch(defaultCamera, objects)

        assertEquals(5, result.evaluatedCount)
        assertEquals(5, result.requestedCount)
        assertEquals(5, result.selections.size)
        assertFalse(result.truncated)
        assertEquals(LodTier.LOD0_HERO, result.selections[0].tier)
        assertEquals(LodTier.LOD1_HIGH, result.selections[1].tier)
        assertEquals(LodTier.LOD2_MEDIUM, result.selections[2].tier)
        assertEquals(LodTier.LOD3_IMPOSTOR, result.selections[3].tier)
        assertEquals(LodTier.CULLED_SUBPIXEL, result.selections[4].tier)
        for (tier in LodTier.entries) {
            assertEquals(1, result.count(tier))
        }
        assertEquals(16_000L, result.estimatedTriangles)
        assertEquals(5, controller.trackedEntityCount)
    }

    @Test
    fun batch_emptyReturnsZeros() {
        val result = SpatialLodController().evaluateBatch(defaultCamera, emptyList())
        assertEquals(0, result.evaluatedCount)
        assertEquals(0, result.requestedCount)
        assertTrue(result.selections.isEmpty())
        assertFalse(result.truncated)
        assertEquals(0L, result.estimatedTriangles)
        assertEquals(5, result.tierCounts.size)
        for (tier in LodTier.entries) {
            assertEquals(0, result.count(tier))
        }
    }

    @Test
    fun batch_clampsTo256Objects() {
        val controller = SpatialLodController()
        val objects = (0 until 300).map { index ->
            objectAtAngleDeg(20f, entityId = index)
        }
        val result = controller.evaluateBatch(defaultCamera, objects)

        assertTrue(result.truncated)
        assertEquals(300, result.requestedCount)
        assertEquals(256, result.evaluatedCount)
        assertEquals(256, result.selections.size)
        assertEquals(256, result.count(LodTier.LOD0_HERO))
        assertEquals(256L * 10_000L, result.estimatedTriangles)
        assertEquals(256, controller.trackedEntityCount)
        assertNull(controller.rawTierFor(256))
        assertNotNull(controller.rawTierFor(255))
    }

    @Test
    fun batch_exactly256ObjectsIsNotTruncated() {
        val controller = SpatialLodController()
        val objects = (0 until 256).map { index ->
            objectAtAngleDeg(0.1f, entityId = index)
        }
        val result = controller.evaluateBatch(defaultCamera, objects)
        assertFalse(result.truncated)
        assertEquals(256, result.evaluatedCount)
        assertEquals(256, result.count(LodTier.CULLED_SUBPIXEL))
        assertEquals(0L, result.estimatedTriangles)
    }

    @Test
    fun batch_preservesPerEntityHysteresisAcrossCalls() {
        val controller = SpatialLodController()
        val first = controller.evaluateBatch(
            defaultCamera,
            listOf(
                objectAtAngleDeg(13f, entityId = 1),
                objectAtAngleDeg(11f, entityId = 2),
            ),
        )
        assertEquals(LodTier.LOD0_HERO, first.selections[0].tier)
        assertEquals(LodTier.LOD1_HIGH, first.selections[1].tier)
        assertEquals(14_000L, first.estimatedTriangles)

        val second = controller.evaluateBatch(
            defaultCamera,
            listOf(
                objectAtAngleDeg(11f, entityId = 1),
                objectAtAngleDeg(13f, entityId = 2),
            ),
        )
        assertEquals(LodTier.LOD0_HERO, second.selections[0].tier)
        assertTrue(second.selections[0].hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, second.selections[1].tier)
        assertTrue(second.selections[1].hysteresisHeld)
    }

    @Test
    fun batch_invalidObjectsCountAsCulledWithoutTracking() {
        val controller = SpatialLodController()
        val objects = listOf(
            objectAtAngleDeg(20f, entityId = 1),
            LodObject(2, LodVec3(0f, 0f, -5f), radius = -1f),
            LodObject(3, LodVec3(Float.NaN, 0f, -5f), radius = 1f),
        )
        val result = controller.evaluateBatch(defaultCamera, objects)
        assertEquals(3, result.evaluatedCount)
        assertTrue(result.selections[0].valid)
        assertFalse(result.selections[1].valid)
        assertFalse(result.selections[2].valid)
        assertEquals(2, result.count(LodTier.CULLED_SUBPIXEL))
        assertEquals(1, result.count(LodTier.LOD0_HERO))
        assertEquals(10_000L, result.estimatedTriangles)
        assertEquals(1, controller.trackedEntityCount)
        assertNull(controller.rawTierFor(2))
        assertNull(controller.rawTierFor(3))
    }

    @Test
    fun batch_appliesFovealBiasPerObject() {
        val result = SpatialLodController().evaluateBatch(
            defaultCamera,
            listOf(
                objectAtAngleDeg(20f, offsetDeg = 0f, entityId = 1),
                objectAtAngleDeg(20f, offsetDeg = 30f, entityId = 2),
            ),
        )
        assertEquals(LodTier.LOD0_HERO, result.selections[0].tier)
        assertEquals(LodTier.LOD1_HIGH, result.selections[1].tier)
        assertEquals(10_000L + 4_000L, result.estimatedTriangles)
    }

    @Test
    fun controller_resetClearsStateAndHysteresis() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(controller, 13f, entityId = 1).tier)
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(controller, 5f, entityId = 2).tier)
        assertEquals(2, controller.trackedEntityCount)

        controller.reset()
        assertEquals(0, controller.trackedEntityCount)
        assertNull(controller.rawTierFor(1))
        assertNull(controller.rawTierFor(2))

        // Fresh state: 11 deg is now classified nominally as LOD1, not held at LOD0.
        val fresh = evaluateAngle(controller, 11f, entityId = 1)
        assertFalse(fresh.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, fresh.tier)
    }

    @Test
    fun controller_removeEntityClearsOnlyThatEntity() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(controller, 13f, entityId = 1).tier)
        assertEquals(LodTier.LOD1_HIGH, evaluateAngle(controller, 5f, entityId = 2).tier)
        assertEquals(2, controller.trackedEntityCount)

        assertTrue(controller.removeEntity(1))
        assertFalse(controller.removeEntity(1))
        assertEquals(1, controller.trackedEntityCount)
        assertNull(controller.rawTierFor(1))
        assertNotNull(controller.rawTierFor(2))

        // Re-evaluating entity 1 starts from fresh nominal thresholds.
        val reevaluated = evaluateAngle(controller, 11f, entityId = 1)
        assertFalse(reevaluated.hysteresisHeld)
        assertEquals(LodTier.LOD1_HIGH, reevaluated.tier)
    }

    @Test
    fun controller_invalidObjectDoesNotMutateExistingState() {
        val controller = SpatialLodController()
        assertEquals(LodTier.LOD0_HERO, evaluateAngle(controller, 13f, entityId = 1).tier)
        assertEquals(1, controller.trackedEntityCount)

        val invalid = controller.evaluate(
            defaultCamera,
            LodObject(1, LodVec3(Float.NaN, 0f, -5f), radius = 1f),
        )
        assertEquals(LodSelection.INVALID, invalid)
        assertFalse(invalid.valid)
        assertEquals(LodTier.CULLED_SUBPIXEL, invalid.tier)
        assertEquals(1, controller.trackedEntityCount)
        assertEquals(LodTier.LOD0_HERO, controller.rawTierFor(1))

        // Existing entity still holds LOD0 at 11 deg.
        val held = evaluateAngle(controller, 11f, entityId = 1)
        assertTrue(held.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, held.tier)

        // Invalid new entity is not tracked.
        val invalidNew = controller.evaluate(
            defaultCamera,
            LodObject(99, LodVec3(0f, 0f, -5f), radius = -2f),
        )
        assertFalse(invalidNew.valid)
        assertNull(controller.rawTierFor(99))
        assertEquals(1, controller.trackedEntityCount)
    }

    @Test
    fun controller_rawTierForReflectsPreBiasTier() {
        val controller = SpatialLodController()
        val selection = evaluateAngle(controller, 20f, offsetDeg = 25f, entityId = 42)
        assertEquals(LodTier.LOD0_HERO, selection.rawTier)
        assertEquals(LodTier.LOD1_HIGH, selection.tier)
        assertEquals(LodTier.LOD0_HERO, controller.rawTierFor(42))
        assertFalse(selection.foveated)
    }

    @Test
    fun controller_tierIsMonotonicInRadius() {
        val radii = listOf(0.05f, 0.5f, 5f)
        val tiers = radii.map { radius ->
            SpatialLodController().evaluate(
                defaultCamera,
                LodObject(1, LodVec3(0f, 0f, -10f), radius = radius),
            ).tier
        }
        assertEquals(
            listOf(LodTier.LOD3_IMPOSTOR, LodTier.LOD1_HIGH, LodTier.LOD0_HERO),
            tiers,
        )
        for (i in 0 until tiers.lastIndex) {
            assertTrue(tiers[i].ordinal >= tiers[i + 1].ordinal)
        }
    }

    @Test
    fun controller_auraPpdPixelBudgetMatchesTierLadder() {
        val expectations = listOf(
            12f to (384f to LodTier.LOD0_HERO),
            4f to (128f to LodTier.LOD1_HIGH),
            1f to (32f to LodTier.LOD2_MEDIUM),
            0.5f to (16f to LodTier.LOD3_IMPOSTOR),
            0.1f to (3.2f to LodTier.CULLED_SUBPIXEL),
        )
        for ((angle, expected) in expectations) {
            val selection = evaluateAngle(SpatialLodController(), angle)
            assertEquals(expected.first, selection.pixelCoverage, 0.5f)
            assertEquals(expected.second, selection.tier)
        }
    }

    @Test
    fun controller_defaultThermalTierIsNominal() {
        val implicit = evaluateAngle(SpatialLodController(), 15f)
        val explicit = evaluateAngle(
            SpatialLodController(),
            15f,
            thermal = ThermalLodTier.NOMINAL,
        )
        assertEquals(explicit, implicit)
    }

    @Test
    fun controller_switchingFoveaDoesNotChangeRawHysteresisTier() {
        val controller = SpatialLodController()
        val inside = evaluateAngle(controller, 20f, offsetDeg = 0f, entityId = 5)
        assertEquals(LodTier.LOD0_HERO, inside.tier)
        assertEquals(LodTier.LOD0_HERO, controller.rawTierFor(5))

        val outside = evaluateAngle(controller, 20f, offsetDeg = 30f, entityId = 5)
        assertEquals(LodTier.LOD0_HERO, outside.rawTier)
        assertEquals(LodTier.LOD1_HIGH, outside.tier)
        assertFalse(outside.hysteresisHeld)
        assertEquals(LodTier.LOD0_HERO, controller.rawTierFor(5))

        val backInside = evaluateAngle(controller, 20f, offsetDeg = 0f, entityId = 5)
        assertEquals(LodTier.LOD0_HERO, backInside.rawTier)
        assertEquals(LodTier.LOD0_HERO, backInside.tier)
    }
}
