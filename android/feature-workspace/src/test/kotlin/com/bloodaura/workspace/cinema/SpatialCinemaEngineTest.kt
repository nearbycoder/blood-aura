package com.bloodaura.workspace.cinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialCinemaEngineTest {

    @Test
    fun initialState_usesLocalMediaDefaultsAndAutoLevelFiveBlackout() {
        val now = 1_000L
        val engine = SpatialCinemaEngine(nowMillis = { now })
        val state = engine.state.value

        assertEquals(CinemaSourcePreset.LOCAL_MEDIA, state.sourcePreset)
        assertEquals(CinemaAspectRatio.ULTRA_WIDE_21_9, state.aspectRatio)
        assertFalse(state.isPlaying)
        assertEquals(0.0, state.positionSec, 0.0)
        assertEquals(42f, state.curvatureDeg, 0.001f)
        assertEquals(3.2f, state.seatDistanceMeters, 0.001f)
        assertEquals(140f, state.screenSizeInches, 0.001f)
        assertEquals(TheaterEnvironment.BLACKOUT_VOID, state.environment)
        assertTrue(state.autoDimming)
        assertEquals(5, state.dimmingLevel)
        assertEquals("Cinema Blackout", state.dimmingLabel)
        assertTrue(state.ambientGlowEnabled)
        assertTrue(state.backlight.hasSignal)
        assertTrue(state.subtitlesEnabled)
        assertTrue(state.subtitlePlacement.inComfortCone)
        assertEquals(12, state.speakers.size)
        assertEquals(MediaChapter.DEFAULT_CHAPTERS, state.chapters)
        assertEquals(0, state.currentChapterIndex)
        assertTrue(state.screenGeometry.fitsFov)
        assertTrue(state.screenGeometry.fitsSeventyDegreeFov)
        assertEquals(0L, state.revision)
        assertEquals(1_000L, state.updatedAtMillis)
    }

    @Test
    fun geometry_flatScreen_hasPlanarVerticesAndExactVirtualDiagonal() {
        val geometry = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.STANDARD_16_9,
            virtualDiagonalInches = 150f,
            curvatureDeg = 0f,
            seatDistanceMeters = 3f,
            segments = 16,
        )

        assertEquals(16, geometry.segments)
        assertEquals(17, geometry.vertices.size)
        assertEquals(17, geometry.topVertices.size)
        assertEquals(17, geometry.bottomVertices.size)
        assertEquals(17, geometry.normals.size)
        assertEquals(150f, geometry.virtualDiagonalInches, 0.001f)
        assertEquals(0f, geometry.curvatureDeg, 0.001f)
        assertEquals(0f, geometry.arcRadiusMeters, 0.001f)
        assertEquals(0f, geometry.edgeWrapDepthMeters, 0.001f)
        assertEquals(0f, geometry.stereoConvergenceOffsetMeters, 0.001f)
        assertEquals(0f, geometry.arcSpanDeg, 0.001f)

        val expectedDiagonalMeters = 150f * 0.0254f
        val physicalDiagonal = sqrt(
            geometry.widthMeters * geometry.widthMeters +
                geometry.heightMeters * geometry.heightMeters,
        )
        assertEquals(expectedDiagonalMeters, physicalDiagonal, 0.002f)
        assertEquals(16f / 9f, geometry.widthMeters / geometry.heightMeters, 0.001f)

        geometry.vertices.forEach { vertex ->
            assertEquals(3f, vertex.z, 0.0001f)
            assertEquals(0f, vertex.y, 0.0001f)
        }
        assertEquals(-geometry.widthMeters / 2f, geometry.leftEdge.x, 0.001f)
        assertEquals(geometry.widthMeters / 2f, geometry.rightEdge.x, 0.001f)
        assertEquals(geometry.leftEdge, geometry.vertices.first())
        assertEquals(geometry.rightEdge, geometry.vertices.last())
        assertEquals(0f, geometry.screenCenter.x, 0.001f)
        assertEquals(3f, geometry.screenCenter.z, 0.001f)

        geometry.normals.forEach { normal ->
            assertEquals(0f, normal.x, 0.0001f)
            assertEquals(0f, normal.y, 0.0001f)
            assertEquals(-1f, normal.z, 0.0001f)
        }
        geometry.topVertices.forEach { vertex ->
            assertEquals(geometry.heightMeters / 2f, vertex.y, 0.001f)
        }
        geometry.bottomVertices.forEach { vertex ->
            assertEquals(-geometry.heightMeters / 2f, vertex.y, 0.001f)
        }

        val expectedFlatSpan = Math.toDegrees(
            2.0 * atan((geometry.widthMeters / 2f / 3f).toDouble()),
        ).toFloat()
        assertEquals(expectedFlatSpan, geometry.angularSpanDeg, 0.05f)
        assertTrue(geometry.fitsFov)
        assertTrue(geometry.fitsSeventyDegreeFov)
    }

    @Test
    fun geometry_curvedScreen_wrapsEdgesTowardViewerWithUnitNormals() {
        val flat = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
            virtualDiagonalInches = 160f,
            curvatureDeg = 0f,
            seatDistanceMeters = 3.1f,
            segments = 32,
        )
        val curved = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
            virtualDiagonalInches = 160f,
            curvatureDeg = 42f,
            seatDistanceMeters = 3.1f,
            segments = 32,
        )

        assertEquals(33, curved.vertices.size)
        val center = curved.vertices[16]
        assertEquals(0f, center.x, 0.001f)
        assertEquals(3.1f, center.z, 0.001f)
        assertEquals(3.1f, curved.screenCenter.z, 0.001f)
        assertEquals(0f, curved.vertices.first().y, 0.0001f)

        val left = curved.leftEdge
        val right = curved.rightEdge
        assertTrue(left.z < center.z)
        assertTrue(right.z < center.z)
        assertEquals(-right.x, left.x, 0.001f)
        assertEquals(left.z, right.z, 0.001f)
        assertTrue(curved.edgeWrapDepthMeters > 0f)
        assertEquals(center.z - left.z, curved.edgeWrapDepthMeters, 0.001f)
        assertTrue(curved.arcRadiusMeters > 0f)
        assertEquals(curved.widthMeters, curved.arcLengthMeters, 0.001f)
        assertEquals(curved.vertices.size, curved.normals.size)
        assertEquals(curved.vertices.size, curved.topVertices.size)
        assertEquals(curved.vertices.size, curved.bottomVertices.size)

        val expectedRadius = curved.widthMeters / Math.toRadians(42.0).toFloat()
        assertEquals(expectedRadius, curved.arcRadiusMeters, 0.002f)

        curved.normals.forEach { normal ->
            assertEquals(1f, normal.magnitude(), 0.001f)
            assertTrue(normal.z < 0f)
        }
        assertEquals(curved.heightMeters / 2f, curved.topVertices[16].y, 0.001f)
        assertEquals(-curved.heightMeters / 2f, curved.bottomVertices[16].y, 0.001f)

        val firstStep = curved.vertices[1].distanceTo(curved.vertices[0])
        val middleStep = curved.vertices[17].distanceTo(curved.vertices[16])
        assertEquals(firstStep, middleStep, 0.001f)

        // More curvature increases wrap depth and horizontal angular span.
        assertTrue(curved.edgeWrapDepthMeters > flat.edgeWrapDepthMeters)
        assertTrue(curved.angularSpanDeg > flat.angularSpanDeg)
        assertTrue(curved.horizontalFovFill > flat.horizontalFovFill)
        assertEquals(0f, flat.arcRadiusMeters, 0.0001f)
        assertEquals(0f, flat.edgeWrapDepthMeters, 0.0001f)
    }

    @Test
    fun virtualDiagonalCurvatureSeatAndSegments_areClamped() {
        val tiny = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.STANDARD_16_9,
            virtualDiagonalInches = 20f,
            curvatureDeg = 42f,
            seatDistanceMeters = 3f,
        )
        val huge = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.STANDARD_16_9,
            virtualDiagonalInches = 900f,
            curvatureDeg = 42f,
            seatDistanceMeters = 3f,
        )

        assertEquals(100f, tiny.virtualDiagonalInches, 0.001f)
        assertEquals(320f, huge.virtualDiagonalInches, 0.001f)
        assertEquals(100, tiny.positionInches)
        assertEquals(320, huge.positionInches)
        assertTrue(huge.widthMeters > tiny.widthMeters)
        assertTrue(huge.heightMeters > tiny.heightMeters)

        assertEquals(55f, CurvedScreenCalculator.clampCurvatureDeg(120f), 0.001f)
        assertEquals(0f, CurvedScreenCalculator.clampCurvatureDeg(-20f), 0.001f)
        assertEquals(1.5f, CurvedScreenCalculator.clampSeatDistanceMeters(0.2f), 0.001f)
        assertEquals(4.5f, CurvedScreenCalculator.clampSeatDistanceMeters(99f), 0.001f)
        assertEquals(100f, CurvedScreenCalculator.clampVirtualDiagonalInches(Float.NaN), 0.001f)

        val flatSegments = CurvedScreenCalculator.segmentsForCurvature(0f)
        val maxSegments = CurvedScreenCalculator.segmentsForCurvature(55f)
        assertTrue(flatSegments in 16..48)
        assertTrue(maxSegments in 16..48)
        assertTrue(maxSegments > flatSegments)
        assertEquals(CurvedScreenCalculator.MAX_SEGMENTS, CurvedScreenCalculator.clampSegments(9999))
        assertEquals(CurvedScreenCalculator.MIN_SEGMENTS, CurvedScreenCalculator.clampSegments(1))
    }

    @Test
    fun fovMath_fitsSeventyDegreeOpticsAndComputesComfortableSeatDistance() {
        val recommended = CurvedScreenCalculator.recommendedSeatDistanceMeters(
            virtualDiagonalInches = 140f,
            aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
            curvatureDeg = 42f,
        )
        assertTrue(recommended in 1.5f..4.5f)
        assertTrue(recommended > 3.0f)

        val fitted = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
            virtualDiagonalInches = 140f,
            curvatureDeg = 42f,
            seatDistanceMeters = recommended,
        )
        assertTrue(fitted.fitsFov)
        assertTrue(fitted.fitsSeventyDegreeFov)
        assertTrue(fitted.horizontalFovFill <= 0.921f)
        assertTrue(fitted.diagonalFovFill <= 0.921f)
        assertEquals(fitted.recommendedSeatDistanceMeters, recommended, 0.001f)

        val huge = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.IMAX_1_43,
            virtualDiagonalInches = 320f,
            curvatureDeg = 55f,
            seatDistanceMeters = 1.5f,
        )
        assertFalse(huge.fitsFov)
        assertFalse(huge.fitsSeventyDegreeFov)
        assertTrue(huge.angularDiagonalDeg > 70f)
        assertEquals(
            4.5f,
            CurvedScreenCalculator.recommendedSeatDistanceMeters(
                virtualDiagonalInches = 320f,
                aspectRatio = CinemaAspectRatio.IMAX_1_43,
                curvatureDeg = 55f,
            ),
            0.001f,
        )

        val small = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.STANDARD_16_9,
            virtualDiagonalInches = 100f,
            curvatureDeg = 0f,
            seatDistanceMeters = 4.5f,
        )
        assertTrue(small.fitsFov)
        assertTrue(small.fitsComfortCone)
        assertTrue(small.horizontalFovFill < 0.5f)
    }

    @Test
    fun maxVirtualDiagonalForSeat_staysWithinRangeAndRespectsFovFraction() {
        val fitInches = CurvedScreenCalculator.maxVirtualDiagonalForSeat(
            seatDistanceMeters = 3.2f,
            aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
            curvatureDeg = 42f,
        )
        assertTrue(fitInches in 100f..320f)

        val geometry = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
            virtualDiagonalInches = fitInches,
            curvatureDeg = 42f,
            seatDistanceMeters = 3.2f,
        )
        assertTrue(geometry.fitsFov)
        assertTrue(geometry.diagonalFovFill <= 0.925f)
        assertTrue(geometry.horizontalFovFill <= 0.925f)

        val over = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
            virtualDiagonalInches = fitInches + 10f,
            curvatureDeg = 42f,
            seatDistanceMeters = 3.2f,
        )
        assertTrue(over.horizontalFovFill > 0.92f || over.diagonalFovFill > 0.92f || !over.fitsFov)

        val cramped = CurvedScreenCalculator.maxVirtualDiagonalForSeat(
            seatDistanceMeters = 1.5f,
            aspectRatio = CinemaAspectRatio.IMAX_1_43,
            curvatureDeg = 55f,
        )
        assertEquals(100f, cramped, 0.001f)
    }

    @Test
    fun stereo3d_aspectModesPackFramesAndRestoreLast2dAspect() {
        val engine = SpatialCinemaEngine()
        engine.setAspectRatio(CinemaAspectRatio.ANAMORPHIC_2_39)
        var state = engine.setAspectRatio(CinemaAspectRatio.STEREO_3D_SBS)

        assertTrue(state.stereo3dEnabled)
        assertTrue(state.isStereo3dActive)
        assertEquals(Stereo3DLayout.SIDE_BY_SIDE, state.stereoLayout)
        assertEquals(32f / 9f, state.screenGeometry.physicalAspectRatio, 0.01f)
        assertEquals(16f / 9f, state.screenGeometry.perEyeAspectRatio, 0.001f)
        assertTrue(state.screenGeometry.stereoConvergenceOffsetMeters < 0f)
        assertTrue(abs(state.screenGeometry.stereoConvergenceOffsetMeters) <= 0.02f)
        assertEquals(CinemaAspectRatio.ANAMORPHIC_2_39, state.last2dAspectRatio)
        assertTrue(state.screenGeometry.fitsFov)

        val flat = CurvedScreenCalculator.computeGeometry(
            aspectRatio = CinemaAspectRatio.STANDARD_16_9,
            virtualDiagonalInches = state.screenSizeInches,
            curvatureDeg = state.curvatureDeg,
            seatDistanceMeters = state.seatDistanceMeters,
        )
        val sbsWidth = state.screenGeometry.widthMeters
        val sbsHeight = state.screenGeometry.heightMeters
        assertEquals(flat.widthMeters * 2f, sbsWidth, 0.01f)
        assertEquals(flat.heightMeters, sbsHeight, 0.01f)
        assertEquals(flat.widthMeters, sbsWidth / 2f, 0.01f)
        assertEquals(16f / 9f, sbsWidth / 2f / sbsHeight, 0.01f)

        state = engine.setAspectRatio(CinemaAspectRatio.STEREO_3D_OU)
        assertEquals(Stereo3DLayout.OVER_UNDER, state.stereoLayout)
        assertEquals(8f / 9f, state.screenGeometry.physicalAspectRatio, 0.01f)
        assertEquals(flat.widthMeters, state.screenGeometry.widthMeters, 0.01f)
        assertEquals(flat.heightMeters * 2f, state.screenGeometry.heightMeters, 0.01f)
        assertTrue(state.screenGeometry.stereoConvergenceOffsetMeters < 0f)
        assertTrue(state.screenGeometry.fitsFov)

        // Turning stereo off restores the last 2D aspect (2.39).
        state = engine.setStereo3dEnabled(false)
        assertFalse(state.stereo3dEnabled)
        assertFalse(state.isStereo3dActive)
        assertEquals(CinemaAspectRatio.ANAMORPHIC_2_39, state.aspectRatio)
        assertEquals(0f, state.screenGeometry.stereoConvergenceOffsetMeters, 0.0001f)

        // Toggling stereo on with an explicit layout packs over-under.
        state = engine.setStereo3dEnabled(true, Stereo3DLayout.OVER_UNDER)
        assertTrue(state.isStereo3dActive)
        assertEquals(CinemaAspectRatio.STEREO_3D_OU, state.aspectRatio)
        assertEquals(Stereo3DLayout.OVER_UNDER, state.stereoLayout)
        state = engine.setStereoLayout(Stereo3DLayout.SIDE_BY_SIDE)
        assertEquals(CinemaAspectRatio.STEREO_3D_SBS, state.aspectRatio)
        state = engine.setStereoLayout(Stereo3DLayout.NONE)
        assertFalse(state.stereo3dEnabled)
        assertEquals(CinemaAspectRatio.ANAMORPHIC_2_39, state.aspectRatio)
    }

    @Test
    fun stereoConvergenceOffset_isZeroAtScreenPlaneAndClampsAtExtremes() {
        assertEquals(
            0f,
            CurvedScreenCalculator.stereoConvergenceOffsetMeters(3.2f, 3.2f),
            0.0001f,
        )
        val inFront = CurvedScreenCalculator.stereoConvergenceOffsetMeters(3.2f, 3.2f * 0.92f)
        assertTrue(inFront < 0f)
        assertTrue(abs(inFront) < 0.02f)

        val beyond = CurvedScreenCalculator.stereoConvergenceOffsetMeters(3.2f, 6.4f)
        assertTrue(beyond > 0f)
        assertEquals(
            0.02f,
            CurvedScreenCalculator.stereoConvergenceOffsetMeters(3.2f, 6.4f, 0.2f),
            0.0001f,
        )
        assertEquals(
            -0.02f,
            CurvedScreenCalculator.stereoConvergenceOffsetMeters(4.5f, 0.5f),
            0.0001f,
        )
        assertEquals(
            0f,
            CurvedScreenCalculator.stereoConvergenceOffsetMeters(3f, Float.NaN),
            0.0001f,
        )
    }

    @Test
    fun tuningControls_clampCurvatureSeatAndScreenSize() {
        val engine = SpatialCinemaEngine()

        var state = engine.setCurvatureDeg(-15f)
        assertEquals(0f, state.curvatureDeg, 0.001f)
        assertEquals(0f, state.screenGeometry.curvatureDeg, 0.001f)

        state = engine.setCurvatureDeg(180f)
        assertEquals(55f, state.curvatureDeg, 0.001f)
        assertEquals(55f, state.screenGeometry.curvatureDeg, 0.001f)
        assertEquals(55f, state.screenGeometry.arcSpanDeg, 0.001f)

        state = engine.setSeatDistanceMeters(0.1f)
        assertEquals(1.5f, state.seatDistanceMeters, 0.001f)
        assertEquals(1.5f, state.screenGeometry.seatDistanceMeters, 0.001f)

        state = engine.setSeatDistanceMeters(99f)
        assertEquals(4.5f, state.seatDistanceMeters, 0.001f)
        assertEquals(4.5f, state.screenGeometry.seatDistanceMeters, 0.001f)

        state = engine.setVirtualScreenSizeInches(10f)
        assertEquals(100f, state.screenSizeInches, 0.001f)
        assertEquals(100f, state.screenGeometry.virtualDiagonalInches, 0.001f)

        state = engine.setVirtualScreenSizeInches(999f)
        assertEquals(320f, state.screenSizeInches, 0.001f)
        assertEquals(320f, state.screenGeometry.virtualDiagonalInches, 0.001f)
        assertEquals(state.seatDistanceMeters, state.screenGeometry.seatDistanceMeters, 0.001f)
        assertTrue(state.subtitlePlacement.distanceMeters < state.seatDistanceMeters)
        assertEquals(12, state.speakers.size)
    }

    @Test
    fun autoDimming_drivesLevelFiveBlackoutAndManualOverrides() {
        val applied = mutableListOf<Pair<Int, Boolean>>()
        var now = 500L
        val engine = SpatialCinemaEngine(
            onDimmingChanged = { level, auto -> applied += level to auto },
            nowMillis = { now },
        )

        assertEquals(5, engine.state.value.dimmingLevel)
        assertTrue(engine.state.value.autoDimming)

        var state = engine.setDimmingLevel(2)
        assertEquals(2, state.dimmingLevel)
        assertEquals("Command Center", state.dimmingLabel)
        assertFalse(state.autoDimming)
        assertEquals(listOf(2 to false), applied)

        state = engine.setAutoDimming(true)
        assertEquals(5, state.dimmingLevel)
        assertTrue(state.autoDimming)
        assertEquals("Cinema Blackout", state.dimmingLabel)
        assertEquals(listOf(2 to false, 5 to true), applied)

        now = 900L
        state = engine.onAmbientLuxChanged(12_000f)
        assertEquals(12_000f, state.ambientLux, 0.01f)
        assertEquals(5, state.dimmingLevel)
        assertTrue(state.autoDimming)
        assertEquals(900L, state.updatedAtMillis)
        assertEquals(2, applied.size)

        state = engine.onAmbientLuxChanged(-50f)
        assertEquals(0f, state.ambientLux, 0.01f)

        state = engine.setAutoDimming(false)
        assertFalse(state.autoDimming)
        assertEquals(5, state.dimmingLevel)

        state = engine.setDimmingLevel(99)
        assertEquals(5, state.dimmingLevel)
        assertFalse(state.autoDimming)

        state = engine.setDimmingLevel(-4)
        assertEquals(0, state.dimmingLevel)
        assertEquals("Clear Passthrough", state.dimmingLabel)
        assertTrue(applied.contains(0 to false))
        assertFalse(applied.contains(3 to true))
    }

    @Test
    fun environmentSwitch_retunesBacklightAmbientLuxAndScene() {
        var now = 100L
        val engine = SpatialCinemaEngine(nowMillis = { now })
        val neon = TheaterEnvironment.DRIVE_IN_NEON

        now = 250L
        var state = engine.setEnvironment(neon)
        assertEquals(neon, state.environment)
        assertEquals(neon.ambientLux, state.ambientLux, 0.01f)
        assertEquals(250L, state.backlight.sampledAtMillis)
        assertTrue(state.backlight.hasSignal)
        assertTrue(state.backlight.isActive)
        assertTrue(state.backlight.top.red > state.backlight.top.blue)
        assertTrue(state.backlight.bottom.blue > state.backlight.bottom.red)
        assertTrue(state.backlight.peakChannel <= 0.96f * state.backlight.intensity + 0.001f)
        assertEquals(5, state.dimmingLevel)
        assertTrue(state.autoDimming)

        // Disabling glow kills the rim without losing the stored stage samples.
        state = engine.setAmbientGlowEnabled(false)
        assertFalse(state.ambientGlowEnabled)
        assertFalse(state.backlight.hasSignal)
        assertEquals(0f, state.backlight.peakChannel, 0.0001f)
        assertEquals(250L, state.backlight.sampledAtMillis)

        // Re-enabling restores the stored stage samples.
        state = engine.setAmbientGlowEnabled(true)
        assertTrue(state.ambientGlowEnabled)
        assertTrue(state.backlight.hasSignal)
        assertTrue(state.backlight.top.red > state.backlight.top.blue)

        // Switching environment with glow off keeps the frame dark.
        state = engine.setAmbientGlowEnabled(false)
        state = engine.setEnvironment(TheaterEnvironment.STARFIELD_DOME)
        assertEquals(TheaterEnvironment.STARFIELD_DOME, state.environment)
        assertFalse(state.backlight.hasSignal)
        state = engine.setAmbientGlowEnabled(true)
        assertTrue(state.backlight.hasSignal)
        assertTrue(state.backlight.top.blue > state.backlight.top.red)
    }

    @Test
    fun ambientBacklight_tuningClampsSamplesForAdditiveOptics() {
        val samples = AmbientRimSamples(
            top = RgbColor(2.5f, -1f, 0.4f),
            bottom = RgbColor(Float.NaN, 0.5f, 0.25f),
            left = RgbColor(0.8f, 0.2f, 0.1f),
            right = RgbColor(0.2f, 0.2f, 0.2f),
        )

        val frame = AmbientBacklightFrame.tuned(
            samples = samples,
            intensity = 4f,
            sampledAtMillis = 77L,
        )
        assertEquals(1f, frame.intensity, 0.0001f)
        assertEquals(77L, frame.sampledAtMillis)
        assertTrue(frame.isActive)
        assertTrue(frame.hasSignal)
        listOf(frame.top, frame.bottom, frame.left, frame.right).forEach { color ->
            assertTrue(color.red in 0f..1f)
            assertTrue(color.green in 0f..1f)
            assertTrue(color.blue in 0f..1f)
            assertTrue(color.peakChannel <= 0.96f + 0.001f)
        }
        assertTrue(frame.top.red > frame.top.blue)
        assertTrue(frame.bottom.green > frame.bottom.red)
        assertTrue(frame.left.red > frame.left.green)
        assertEquals(0f, frame.bottom.red, 0.0001f)

        // Zero intensity, NaN intensity and black frames stay transparent.
        val dark = AmbientBacklightFrame.tuned(samples, intensity = 0f, sampledAtMillis = 5L)
        assertFalse(dark.isActive)
        assertFalse(dark.hasSignal)
        assertEquals(0f, dark.peakChannel, 0.0001f)
        assertEquals(5L, dark.sampledAtMillis)

        val black = AmbientBacklightFrame.tuned(
            samples = AmbientRimSamples.BLACK,
            intensity = 0.8f,
            sampledAtMillis = 9L,
        )
        assertFalse(black.isActive)
        assertEquals(0f, black.intensity, 0.0001f)

        val nanIntensity = AmbientBacklightFrame.tuned(
            samples = samples,
            intensity = Float.NaN,
            sampledAtMillis = 11L,
        )
        assertFalse(nanIntensity.isActive)
        assertEquals(0f, nanIntensity.intensity, 0.0001f)

        // Native tuning preserves hue while normalizing peak luminance.
        val single = RgbColor(0.2f, 0.05f, 0.05f).tunedForAdditiveOptics(0.5f)
        assertTrue(single.red > single.green)
        assertEquals(0.48f, single.red, 0.002f)
        assertEquals(0f, RgbColor.Black.tunedForAdditiveOptics(1f).peakChannel, 0.0001f)
        assertEquals(0.96f, RgbColor.White.tunedForAdditiveOptics(1f).red, 0.0001f)
        assertEquals(0xFF000000L, RgbColor.Black.toArgb())
        assertEquals(0xFFFF3B5CL, RgbColor.Crimson.toArgb())

        val engine = SpatialCinemaEngine(nowMillis = { 33L })
        var state = engine.sampleAmbientBacklight(
            top = RgbColor.Crimson,
            bottom = RgbColor.Cyan,
            left = RgbColor.Violet,
            right = RgbColor.Amber,
            intensity = 0.55f,
            sampledAtMillis = 42L,
        )
        assertEquals(42L, state.backlight.sampledAtMillis)
        assertEquals(0.55f, state.backlight.intensity, 0.0001f)
        assertTrue(state.backlight.hasSignal)

        state = engine.sampleAmbientBacklight(samples, intensity = 0.4f, sampledAtMillis = 43L)
        assertEquals(43L, state.backlight.sampledAtMillis)
        assertEquals(0.4f, state.backlight.intensity, 0.0001f)

        state = engine.clearAmbientBacklight(sampledAtMillis = 44L)
        assertFalse(state.backlight.hasSignal)
        assertEquals(44L, state.backlight.sampledAtMillis)
    }

    @Test
    fun bose714SpeakerMatrix_buildsTwelveSpatiallyBalancedChannels() {
        val layout = BoseSpeakerMatrix.layout(
            seatDistanceMeters = 3.2f,
            screenWidthMeters = 3.27f,
        )

        assertEquals(12, layout.size)
        assertEquals(BoseSpeakerMatrix.CHANNEL_COUNT, layout.size)
        assertEquals(12, layout.map { it.id }.distinct().size)
        assertEquals(
            setOf("fl", "fr", "c", "lfe", "sl", "sr", "rl", "rr", "tfl", "tfr", "trl", "trr"),
            layout.map { it.id }.toSet(),
        )
        assertEquals(4, layout.count { it.isHeightChannel })
        assertEquals(1, layout.count { it.isLfe })
        assertEquals(8, layout.count { !it.isHeightChannel })

        val fl = BoseSpeakerMatrix.channel("fl", layout)
        val fr = BoseSpeakerMatrix.channel("fr", layout)
        val center = BoseSpeakerMatrix.channel("c", layout)
        val lfe = BoseSpeakerMatrix.channel("lfe", layout)
        val sl = BoseSpeakerMatrix.channel("sl", layout)
        val sr = BoseSpeakerMatrix.channel("sr", layout)
        val rl = BoseSpeakerMatrix.channel("rl", layout)
        val rr = BoseSpeakerMatrix.channel("rr", layout)
        val tfl = BoseSpeakerMatrix.channel("tfl", layout)
        assertNotNull(fl)
        assertNotNull(fr)
        assertNotNull(center)
        assertNotNull(lfe)
        assertNotNull(sl)
        assertNotNull(sr)
        assertNotNull(rl)
        assertNotNull(rr)
        assertNotNull(tfl)
        fl!!
        fr!!
        center!!
        lfe!!
        sl!!
        sr!!
        rl!!
        rr!!
        tfl!!

        assertEquals(-fr.azimuthDeg, fl.azimuthDeg, 0.001f)
        assertTrue(abs(fl.azimuthDeg) in 22f..36f)
        assertEquals(0f, center.azimuthDeg, 0.001f)
        assertEquals(0f, center.elevationDeg, 0.001f)
        assertEquals(0f, lfe.azimuthDeg, 0.001f)
        assertTrue(lfe.gainDb > center.gainDb)
        assertEquals(-90f, sl.azimuthDeg, 0.001f)
        assertEquals(90f, sr.azimuthDeg, 0.001f)
        assertEquals(-140f, rl.azimuthDeg, 0.001f)
        assertEquals(140f, rr.azimuthDeg, 0.001f)
        assertEquals(45f, tfl.elevationDeg, 0.001f)
        assertEquals(
            tfl.distanceMeters * sin(Math.toRadians(45.0)).toFloat(),
            tfl.position.y,
            0.001f,
        )
        assertTrue(fl.toPose().isInFront)
        assertTrue(tfl.toPose().isInFront)
        assertTrue(rr.position.z < 0f)
        assertTrue(abs(sl.position.z) < 0.001f)

        layout.forEach { channel ->
            assertTrue(channel.distanceMeters > 0.5f)
            assertTrue(abs(channel.azimuthDeg) <= 180f)
            assertTrue(channel.elevationDeg in -30f..70f)
            assertTrue(channel.linearGain > 0f)
            assertEquals(channel.distanceMeters, channel.position.magnitude(), 0.001f)
        }

        val loud = BoseSpeakerMatrix.withStrength(layout, 1.4f)
        val loudTfl = BoseSpeakerMatrix.channel("tfl", loud)
        assertNotNull(loudTfl)
        assertTrue(loudTfl!!.elevationDeg > tfl.elevationDeg)
        assertTrue(loudTfl.gainDb > tfl.gainDb)
        assertEquals(layout, BoseSpeakerMatrix.withStrength(layout, 1f))
    }

    @Test
    fun subtitlePlacement_floatsInFrontOfScreenInsideComfortCone() {
        val engine = SpatialCinemaEngine()
        var state = engine.state.value

        val subtitle = state.subtitlePlacement
        assertTrue(subtitle.enabled)
        assertTrue(subtitle.isFloating)
        assertTrue(subtitle.inComfortCone)
        assertEquals(0f, subtitle.azimuthDeg, 0.001f)
        assertTrue(subtitle.distanceMeters < state.seatDistanceMeters)
        assertTrue(subtitle.distanceMeters >= 1f)
        assertTrue(subtitle.depthPopMeters > 0f)
        assertEquals(
            state.seatDistanceMeters - subtitle.distanceMeters,
            subtitle.depthPopMeters,
            0.001f,
        )
        assertTrue(subtitle.elevationDeg in -17f..-3f)
        assertEquals(1.6f, subtitle.angularHeightDeg, 0.001f)

        val pose = subtitle.toPose()
        assertTrue(pose.isInFront)
        assertTrue(pose.azimuthDeg in -27f..27f)
        assertTrue(pose.elevationDeg in -17f..17f)

        state = engine.setSubtitlesEnabled(false)
        assertFalse(state.subtitlesEnabled)
        assertFalse(state.subtitlePlacement.enabled)
        assertFalse(state.subtitlePlacement.isFloating)
        assertTrue(state.subtitlePlacement.distanceMeters < state.seatDistanceMeters)

        state = engine.setSubtitlesEnabled(true)
        assertTrue(state.subtitlePlacement.enabled)
        assertTrue(state.subtitlePlacement.isFloating)

        // Extreme IMAX framing still keeps subtitles inside the comfort cone.
        state = engine.setAspectRatio(CinemaAspectRatio.IMAX_1_43)
        state = engine.setVirtualScreenSizeInches(320f)
        state = engine.setSeatDistanceMeters(1.5f)
        val extreme = state.subtitlePlacement
        assertTrue(extreme.inComfortCone)
        assertTrue(extreme.elevationDeg in -17f..-3f)
        assertTrue(extreme.distanceMeters < state.seatDistanceMeters)
        assertTrue(extreme.distanceMeters >= 1f)
        assertEquals(1.5f, state.screenGeometry.seatDistanceMeters, 0.001f)
    }

    @Test
    fun chaptersAndTransport_seekAdvanceAndClampAtBoundaries() {
        var now = 100L
        val engine = SpatialCinemaEngine(nowMillis = { now })
        var state = engine.state.value

        assertEquals(6, state.chapters.size)
        assertTrue(MediaChapter.validateContiguous(state.chapters))
        assertEquals(0, state.currentChapterIndex)
        assertEquals("Opening Titles", state.currentChapter?.title)
        assertTrue(state.currentChapter?.isIntro == true)
        assertEquals(MediaChapter.DEFAULT_DURATION_SEC, state.durationSec, 0.001)

        state = engine.play()
        assertTrue(state.isPlaying)
        now = 200L
        state = engine.advancePlayback(130.0)
        assertEquals(130.0, state.positionSec, 0.001)
        assertEquals(1, state.currentChapterIndex)
        assertEquals("Act I — The Signal", state.currentChapter?.title)
        assertTrue(state.currentChapterProgress > 0f)
        assertEquals(200L, state.updatedAtMillis)

        state = engine.nextChapter()
        assertEquals(1620.0, state.positionSec, 0.001)
        assertEquals(2, state.currentChapterIndex)

        state = engine.advancePlayback(50.0)
        state = engine.previousChapter()
        // More than 5s into a chapter restarts the current chapter.
        assertEquals(1620.0, state.positionSec, 0.001)
        state = engine.previousChapter()
        // At the chapter start, jump back to the previous chapter.
        assertEquals(120.0, state.positionSec, 0.001)
        assertEquals(1, state.currentChapterIndex)

        state = engine.seekTo(999_999.0)
        assertEquals(MediaChapter.DEFAULT_DURATION_SEC, state.positionSec, 0.001)
        assertEquals(1.0, state.progressFraction, 0.0001)
        assertEquals(0.0, state.remainingSeconds, 0.001)
        assertEquals(5, state.currentChapterIndex)

        state = engine.seekBy(-300.0)
        assertEquals(6180.0, state.positionSec, 0.001)
        state = engine.seekBy(-999_999.0)
        assertEquals(0.0, state.positionSec, 0.001)
        assertEquals(0, state.currentChapterIndex)

        // Advancing through the end pauses playback.
        state = engine.seekTo(6470.0)
        assertTrue(state.isPlaying)
        state = engine.advancePlayback(60.0)
        assertEquals(6480.0, state.positionSec, 0.001)
        assertFalse(state.isPlaying)

        state = engine.selectChapter(2)
        assertEquals(1620.0, state.positionSec, 0.001)
        assertEquals(2, state.currentChapterIndex)
        state = engine.selectChapter(99)
        assertEquals(5, state.currentChapterIndex)
        state = engine.selectChapter(-10)
        assertEquals(0, state.currentChapterIndex)
        assertEquals(0.0, state.positionSec, 0.001)

        state = engine.loadMedia(
            title = "Blood Aura: The Cut",
            chapters = listOf(
                MediaChapter(
                    index = 0,
                    title = "Cold Open",
                    startSeconds = 0.0,
                    endSeconds = 60.0,
                    isIntro = true,
                ),
                MediaChapter(
                    index = 1,
                    title = "Feature",
                    startSeconds = 60.0,
                    endSeconds = 660.0,
                ),
            ),
            autoplay = true,
        )
        assertEquals("Blood Aura: The Cut", state.title)
        assertEquals(660.0, state.durationSec, 0.001)
        assertTrue(state.isPlaying)
        assertEquals(2, state.chapters.size)
        state = engine.nextChapter()
        assertEquals(60.0, state.positionSec, 0.001)
        assertEquals(1, state.currentChapterIndex)
        state = engine.togglePlayback()
        assertFalse(state.isPlaying)
    }

    @Test
    fun sourcePresets_applyGeometryEnvironmentChaptersAndBlackout() {
        val engine = SpatialCinemaEngine()
        val expectedAspects = mapOf(
            CinemaSourcePreset.PLEX to CinemaAspectRatio.ULTRA_WIDE_21_9,
            CinemaSourcePreset.JELLYFIN to CinemaAspectRatio.ULTRA_WIDE_21_9,
            CinemaSourcePreset.YOUTUBE to CinemaAspectRatio.STANDARD_16_9,
            CinemaSourcePreset.NETFLIX to CinemaAspectRatio.ANAMORPHIC_2_39,
            CinemaSourcePreset.LOCAL_MEDIA to CinemaAspectRatio.ULTRA_WIDE_21_9,
        )

        assertEquals(5, CinemaSourcePreset.entries.size)
        for (preset in CinemaSourcePreset.entries) {
            engine.play()
            val state = engine.applySourcePreset(preset)
            assertEquals(preset, state.sourcePreset)
            assertEquals(preset.defaultTitle, state.title)
            assertEquals(expectedAspects.getValue(preset), state.aspectRatio)
            assertEquals(preset.defaultEnvironment, state.environment)
            assertEquals(preset.defaultCurvatureDeg, state.curvatureDeg, 0.001f)
            assertEquals(preset.defaultSeatDistanceMeters, state.seatDistanceMeters, 0.001f)
            assertEquals(preset.defaultVirtualDiagonalInches, state.screenSizeInches, 0.001f)
            assertTrue(state.autoDimming)
            assertEquals(5, state.dimmingLevel)
            assertFalse(state.isPlaying)
            assertEquals(0.0, state.positionSec, 0.001)
            assertEquals(preset.defaultEnvironment.ambientLux, state.ambientLux, 0.01f)
            assertTrue(state.backlight.hasSignal)
            assertTrue(state.screenGeometry.fitsFov)
            assertTrue(state.screenGeometry.fitsSeventyDegreeFov)
            assertTrue(state.chapters.isNotEmpty())
            assertTrue(MediaChapter.validateContiguous(state.chapters))
            assertEquals(state.chapters.last().endSeconds, state.durationSec, 0.001)
            assertEquals(0, state.currentChapterIndex)
            assertEquals(12, state.speakers.size)
        }

        assertEquals(900.0, MediaChapter.durationFor(CinemaSourcePreset.YOUTUBE), 0.001)
        assertEquals(4, MediaChapter.chaptersFor(CinemaSourcePreset.YOUTUBE).size)
        assertEquals(
            6900.0,
            engine.applySourcePreset(CinemaSourcePreset.PLEX).durationSec,
            0.001,
        )
        assertEquals(
            CinemaSourcePreset.NETFLIX,
            CinemaSourcePreset.fromWire("netflix"),
        )
        assertEquals(
            CinemaAspectRatio.IMAX_1_43,
            CinemaAspectRatio.fromWire("imax_1_43"),
        )
        assertEquals(
            TheaterEnvironment.ROOFTOP_TWILIGHT,
            TheaterEnvironment.fromWire("rooftop-twilight"),
        )
    }

    @Test
    fun stateFlow_revisionCallbacksAndImaxPreset() {
        val emissions = mutableListOf<CinemaSessionState>()
        var now = 10L
        val engine = SpatialCinemaEngine(
            onStateChanged = { emissions += it },
            nowMillis = { now },
        )
        assertEquals(0L, engine.state.value.revision)
        assertEquals(0, emissions.size)

        now = 20L
        var state = engine.setAspectRatio(CinemaAspectRatio.IMAX_1_43)
        assertEquals(CinemaAspectRatio.IMAX_1_43, state.aspectRatio)
        assertEquals(1L, state.revision)
        assertFalse(state.stereo3dEnabled)
        assertFalse(state.isStereo3dActive)
        assertEquals(20L, state.updatedAtMillis)
        assertEquals(1, emissions.size)
        assertTrue(state.screenGeometry.widthMeters > state.screenGeometry.heightMeters)
        assertEquals(1.43f, state.screenGeometry.physicalAspectRatio, 0.01f)

        now = 30L
        state = engine.togglePlayback()
        assertTrue(state.isPlaying)
        assertEquals(2L, state.revision)

        now = 40L
        state = engine.applyImaxPreset()
        assertTrue(state.isPlaying)
        assertEquals(CinemaAspectRatio.ULTRA_WIDE_21_9, state.aspectRatio)
        assertEquals(42f, state.curvatureDeg, 0.001f)
        assertEquals(3.2f, state.seatDistanceMeters, 0.001f)
        assertEquals(140f, state.screenSizeInches, 0.001f)
        assertEquals(TheaterEnvironment.BLACKOUT_VOID, state.environment)
        assertTrue(state.autoDimming)
        assertEquals(5, state.dimmingLevel)
        assertTrue(state.screenGeometry.fitsFov)
        assertEquals(40L, state.updatedAtMillis)
        assertEquals(3, emissions.size)
        assertEquals(state, engine.state.value)

        state = engine.setSpatialAudioStrength(1.4f)
        val heightChannel = state.speakerById("tfl")
        assertNotNull(heightChannel)
        assertTrue(heightChannel!!.elevationDeg > 45f)
        assertTrue(heightChannel.gainDb > -1f)
        assertEquals(12, state.speakers.size)

        state = engine.setSubtitlesEnabled(false)
        assertFalse(state.subtitlePlacement.isFloating)
        assertFalse(state.subtitlePlacement.enabled)
        state = engine.toggleSubtitles()
        assertTrue(state.subtitlesEnabled)
        assertTrue(state.subtitlePlacement.enabled)
    }

    @Test
    fun autoFit_screenAndSeatKeepGeometryTuned() {
        val engine = SpatialCinemaEngine()
        engine.setSeatDistanceMeters(4.5f)
        var state = engine.autoFitScreenToSeat()
        assertTrue(state.screenSizeInches in 100f..320f)
        assertTrue(state.screenGeometry.fitsFov)
        assertTrue(state.screenGeometry.diagonalFovFill <= 0.93f)
        assertTrue(state.screenGeometry.horizontalFovFill <= 0.93f)
        assertEquals(state.screenGeometry.virtualDiagonalInches, state.screenSizeInches, 0.001f)

        state = engine.setVirtualScreenSizeInches(320f)
        state = engine.autoFitSeatDistance()
        assertTrue(state.seatDistanceMeters in 1.5f..4.5f)
        assertEquals(state.screenGeometry.seatDistanceMeters, state.seatDistanceMeters, 0.001f)
        assertTrue(state.subtitlePlacement.distanceMeters < state.seatDistanceMeters)
        assertEquals(12, state.speakers.size)
    }
}
