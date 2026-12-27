package com.bloodaura.workspace.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialPhotoGalleryEngineTest {

    // ── Fixtures & helpers ──────────────────────────────────────────────────

    private fun instant(text: String): Long = Instant.parse(text).toEpochMilli()

    private fun photo(
        id: String,
        kind: PhotoKind = PhotoKind.STANDARD_2D,
        takenAt: String? = null,
        location: GeoLocation? = null,
        color: Int = kind.ambientColorArgb,
        intensity: Float = 1f,
        title: String = id,
        width: Int = 0,
        height: Int = 0,
    ): GalleryPhoto = GalleryPhoto(
        id = id,
        title = title,
        kind = kind,
        exif = PhotoExif(
            takenAtMillis = takenAt?.let { instant(it) },
            location = location,
        ),
        pixelWidth = width,
        pixelHeight = height,
        ambientColorArgb = color,
        ambientIntensity = intensity,
    )

    private class Fixture(
        photos: List<GalleryPhoto>,
        selected: String? = null,
        wallConfig: GalleryWallConfig = GalleryWallConfig(),
        ambientSeconds: Float = 1f,
    ) {
        var now: Long = 1_000L
        val photoChanges = mutableListOf<String?>()
        val favoriteChanges = mutableListOf<Pair<String, Boolean>>()
        val revisions = mutableListOf<Long>()
        val engine: SpatialPhotoGalleryEngine = SpatialPhotoGalleryEngine(
            initialPhotos = photos,
            initialSelectedPhotoId = selected,
            wallConfig = wallConfig,
            nowMillis = { now },
            initialAmbientTransitionSeconds = ambientSeconds,
            onPhotoChanged = { photoChanges += it?.id },
            onFavoriteChanged = { id, favorite -> favoriteChanges += id to favorite },
            onStateChanged = { revisions += it.revision },
        )

        val state: SpatialPhotoGalleryState get() = engine.current
    }

    private fun singlePhotoFixture(
        photo: GalleryPhoto = photo("solo"),
        previewWidth: Float? = null,
        previewHeight: Float? = null,
    ): Fixture {
        val fixture = Fixture(listOf(photo))
        if (previewWidth != null && previewHeight != null) {
            fixture.engine.setViewportSize(previewWidth, previewHeight)
        }
        return fixture
    }

    private fun contentPointUnder(
        viewport: PhotoViewportState,
        x: Float,
        y: Float,
    ): Pair<Float, Float> {
        val scale = viewport.fitScale * viewport.zoom
        return Pair(
            (x - viewport.viewportWidthPx / 2f - viewport.panXPx) / scale,
            (y - viewport.viewportHeightPx / 2f - viewport.panYPx) / scale,
        )
    }

    private fun nearestPhotoId(photos: List<GalleryPhoto>, target: Long): String =
        photos.filter { it.exif.takenAtMillis != null }
            .minWithOrNull(
                compareBy<GalleryPhoto> {
                    abs((it.exif.takenAtMillis ?: 0L).toDouble() - target.toDouble())
                }.thenBy { it.exif.takenAtMillis ?: Long.MAX_VALUE }.thenBy { it.id },
            )!!.id

    private fun timelineFixture(): Fixture {
        val tokyo = GeoLocation(35.6762, 139.6503, label = "Tokyo")
        val paris = GeoLocation(48.8566, 2.3522, label = "Paris")
        val london = GeoLocation(51.5074, -0.1278, label = "London")
        val nearParis = GeoLocation(48.8600, 2.3500, label = "Paris 2")
        return Fixture(
            photos = listOf(
                photo("c", takenAt = "2026-03-20T12:00:00Z", location = london),
                photo("e"),
                photo("a", takenAt = "2026-01-10T12:00:00Z", location = paris),
                photo("f", takenAt = "2025-12-31T23:00:00Z", location = tokyo),
                photo("b", takenAt = "2026-02-14T12:00:00Z"),
                photo("d", takenAt = "2026-03-25T12:00:00Z", location = nearParis),
            ),
            selected = "c",
        )
    }

    private val colorA = 0xFF102030.toInt()
    private val colorB = 0xFF405060.toInt()
    private val colorC = 0xFF8090A0.toInt()

    private fun slideshowFixture(ambientSeconds: Float = 1f): Fixture = Fixture(
        photos = listOf(
            photo("A", color = colorA, intensity = 1f),
            photo("B", color = colorB, intensity = 0.5f),
            photo("C", color = colorC, intensity = 2f),
        ),
        selected = "A",
        ambientSeconds = ambientSeconds,
    )

    // ── PhotoKind ───────────────────────────────────────────────────────────

    @Test
    fun photoKind_allFiveFormatsExistWithExpectedEnvelopes() {
        assertEquals(
            listOf(
                "STANDARD_2D",
                "PANORAMA_180",
                "PANORAMA_360",
                "SPATIAL_STEREO_SBS",
                "SPATIAL_MV_HEVC",
            ),
            PhotoKind.entries.map { it.name },
        )
        assertEquals(5, PhotoKind.entries.size)

        assertEquals(60f, PhotoKind.STANDARD_2D.horizontalFovDeg, 0f)
        assertEquals(180f, PhotoKind.PANORAMA_180.horizontalFovDeg, 0f)
        assertEquals(360f, PhotoKind.PANORAMA_360.horizontalFovDeg, 0f)
        assertEquals(70f, PhotoKind.SPATIAL_STEREO_SBS.horizontalFovDeg, 0f)
        assertEquals(70f, PhotoKind.SPATIAL_MV_HEVC.horizontalFovDeg, 0f)

        assertFalse(PhotoKind.STANDARD_2D.isSpatial)
        assertFalse(PhotoKind.STANDARD_2D.isPanoramic)
        assertFalse(PhotoKind.STANDARD_2D.requiresStereoPair)
        assertFalse(PhotoKind.PANORAMA_180.isSpatial)
        assertTrue(PhotoKind.PANORAMA_180.isPanoramic)
        assertTrue(PhotoKind.PANORAMA_360.isPanoramic)
        assertFalse(PhotoKind.PANORAMA_360.isSpatial)
        assertTrue(PhotoKind.SPATIAL_STEREO_SBS.isSpatial)
        assertTrue(PhotoKind.SPATIAL_STEREO_SBS.requiresStereoPair)
        assertTrue(PhotoKind.SPATIAL_MV_HEVC.isSpatial)
        assertTrue(PhotoKind.SPATIAL_MV_HEVC.requiresStereoPair)
        assertFalse(PhotoKind.SPATIAL_MV_HEVC.isPanoramic)

        assertEquals(110f, PhotoKind.STANDARD_2D.defaultWallSpanDeg, 0f)
        assertEquals(180f, PhotoKind.PANORAMA_180.defaultWallSpanDeg, 0f)
        assertEquals(360f, PhotoKind.PANORAMA_360.defaultWallSpanDeg, 0f)
        assertEquals(100f, PhotoKind.SPATIAL_STEREO_SBS.defaultWallSpanDeg, 0f)
        assertEquals(96f, PhotoKind.SPATIAL_MV_HEVC.defaultWallSpanDeg, 0f)
        assertEquals(4f / 3f, PhotoKind.STANDARD_2D.defaultPanelAspectRatio, 1e-6f)
        assertEquals(2f, PhotoKind.PANORAMA_180.defaultPanelAspectRatio, 0f)
        assertEquals(3f, PhotoKind.PANORAMA_360.defaultPanelAspectRatio, 0f)
    }

    @Test
    fun photoKind_ambientColorsAreOpaqueAndDistinct() {
        val colors = PhotoKind.entries.map { it.ambientColorArgb }
        assertEquals(colors.size, colors.toSet().size)
        colors.forEach { color ->
            assertEquals(0xFF, (color ushr 24) and 0xFF)
        }
        PhotoKind.entries.forEach { assertTrue(it.label.isNotBlank()) }
    }

    // ── Curved gallery wall pose generator ──────────────────────────────────

    @Test
    fun wall_defaultStandardLayout_placesFivePanelsOnArc() {
        val radius = 3.2f
        val gapDeg = 2.5f
        val spanDeg = 110f
        val slotDeg = spanDeg / 5f
        val panelArcDeg = slotDeg - gapDeg
        val expectedWidth = radius * Math.toRadians(panelArcDeg.toDouble()).toFloat()
        val expectedHeight = expectedWidth / (4f / 3f)

        val wall = CurvedGalleryWallPoseGenerator.generate(
            config = GalleryWallConfig(),
            kind = PhotoKind.STANDARD_2D,
            photoIds = listOf("p0", "p1", "p2", "p3", "p4"),
        )

        assertEquals(PhotoKind.STANDARD_2D, wall.kind)
        assertEquals(5, wall.panelCount)
        assertEquals(radius, wall.radiusMeters, 1e-4f)
        assertEquals(spanDeg, wall.spanDeg, 1e-4f)
        assertEquals(radius * Math.toRadians(spanDeg.toDouble()).toFloat(), wall.arcLengthMeters, 1e-4f)
        assertFalse(wall.isFullCircle)
        assertEquals(expectedWidth * 5, wall.totalPanelWidthMeters, 1e-4f)

        wall.panels.forEachIndexed { index, panel ->
            val expectedYaw = -spanDeg / 2f + slotDeg / 2f + index * slotDeg
            assertEquals(index, panel.index)
            assertEquals("p$index", panel.photoId)
            assertEquals(PhotoKind.STANDARD_2D, panel.kind)
            assertEquals(expectedYaw, panel.yawDeg, 1e-4f)
            assertEquals(0f, panel.pitchDeg, 0f)
            assertEquals(0f, panel.rollDeg, 0f)
            assertEquals(expectedWidth, panel.widthMeters, 1e-4f)
            assertEquals(expectedHeight, panel.heightMeters, 1e-4f)
            assertEquals(0f, panel.curvatureDeg, 0f)
            assertEquals(0.15f, panel.center.y, 1e-5f)
            assertEquals(radius * sin(Math.toRadians(expectedYaw.toDouble())).toFloat(), panel.center.x, 1e-4f)
            assertEquals(radius * cos(Math.toRadians(expectedYaw.toDouble())).toFloat(), panel.center.z, 1e-4f)
            assertEquals(radius, sqrt(panel.center.x * panel.center.x + panel.center.z * panel.center.z), 1e-3f)
            assertNull(panel.leftEyeCamera)
            assertNull(panel.rightEyeCamera)
            assertEquals(0f, panel.convergenceDistanceMeters, 0f)
            assertEquals(0f, panel.convergenceAngleDeg, 0f)
        }
        assertEquals(0f, wall.panels[2].yawDeg, 1e-5f)
        assertEquals(0f, wall.panels[2].center.x, 1e-5f)
        assertEquals(radius, wall.panels[2].center.z, 1e-4f)
        assertEquals(-wall.panels[0].center.x, wall.panels[4].center.x, 1e-4f)
        assertEquals(wall.panels[0].center.z, wall.panels[4].center.z, 1e-4f)
        assertEquals(-wall.panels[1].yawDeg, wall.panels[3].yawDeg, 1e-4f)
        assertEquals(wall.panels[2], wall.panelForPhoto("p2"))
        assertNull(wall.panelForPhoto("missing"))
    }

    @Test
    fun wall_panelsFaceViewerWithOrthonormalFrames() {
        val radius = 3.2f
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(radiusMeters = radius),
            PhotoKind.PANORAMA_180,
            listOf("a", "b", "c", "d"),
        )
        wall.panels.forEach { panel ->
            val normal = panel.facingNormal
            val right = panel.rightAxis
            assertEquals(1f, normal.length(), 1e-4f)
            assertEquals(1f, right.length(), 1e-4f)
            assertEquals(0f, normal.dot(right), 1e-4f)
            // At pitch 0 the normal points straight at the viewer's origin axis.
            assertEquals(0f, normal.y, 1e-5f)
            assertEquals(-panel.center.x / radius, normal.x, 1e-4f)
            assertEquals(-panel.center.z / radius, normal.z, 1e-4f)
            assertEquals(-radius, normal.dot(panel.center), 1e-3f)
            val tangentDotCenter = right.dot(Vec3(panel.center.x, 0f, panel.center.z))
            assertEquals(0f, tangentDotCenter, 1e-3f)
        }
    }

    @Test
    fun wall_verticalTiltPitchesNormalsAroundPanelRightAxis() {
        val tiltDeg = 20f
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(
                radiusMeters = 3f,
                verticalTiltDeg = tiltDeg,
                centerElevationMeters = 0f,
            ),
            PhotoKind.STANDARD_2D,
            listOf("a", "b", "c"),
        )
        val expectedY = sin(Math.toRadians(tiltDeg.toDouble())).toFloat()
        val cosTilt = cos(Math.toRadians(tiltDeg.toDouble())).toFloat()
        wall.panels.forEach { panel ->
            assertEquals(tiltDeg, panel.pitchDeg, 1e-4f)
            val normal = panel.facingNormal
            assertEquals(1f, normal.length(), 1e-4f)
            assertEquals(expectedY, normal.y, 1e-4f)
            assertEquals(0f, normal.dot(panel.rightAxis), 1e-4f)
            assertEquals(-panel.center.z / 3f * cosTilt, normal.z, 1e-4f)
            // Normal still points at the viewer side, tilted upward.
            assertTrue(normal.dot(Vec3(panel.center.x, 0f, panel.center.z)) < 0f)
        }
    }

    @Test
    fun wall_panorama360_wrapsFullCylinderWithCurvedPanelsAndSeamGap() {
        val radius = 3f
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(radiusMeters = radius, panelGapDeg = 2.5f),
            PhotoKind.PANORAMA_360,
            listOf("n", "e", "s", "w"),
        )
        assertEquals(4, wall.panelCount)
        assertEquals(360f, wall.spanDeg, 1e-4f)
        assertTrue(wall.isFullCircle)
        assertEquals(2f * Math.PI.toFloat() * radius, wall.arcLengthMeters, 1e-3f)

        val expectedSlot = 90f
        val expectedArc = expectedSlot - 2.5f
        val expectedWidth = radius * Math.toRadians(expectedArc.toDouble()).toFloat()
        val expectedYaws = listOf(-135f, -45f, 45f, 135f)
        wall.panels.forEachIndexed { index, panel ->
            assertEquals(expectedYaws[index], panel.yawDeg, 1e-3f)
            assertEquals(expectedArc, panel.curvatureDeg, 1e-4f)
            assertEquals(expectedWidth, panel.widthMeters, 1e-3f)
            assertEquals(expectedWidth / 3f, panel.heightMeters, 1e-3f)
            assertTrue(panel.curvatureDeg > 0f)
            // Each inward normal aims at the viewer.
            assertEquals(-radius, panel.facingNormal.dot(panel.center), 1e-3f)
        }
        // Seam between the last and first panel equals a regular inter-panel gap.
        val seamGap = (wall.panels.first().yawDeg + 360f) - wall.panels.last().yawDeg - expectedArc
        val innerGap = wall.panels[1].yawDeg - wall.panels[0].yawDeg - expectedArc
        assertEquals(2.5f, seamGap, 1e-3f)
        assertEquals(innerGap, seamGap, 1e-3f)
        assertEquals(wall.arcLengthMeters - radius * Math.toRadians(10.0).toFloat(), wall.totalPanelWidthMeters, 1e-2f)
        assertEquals(PhotoKind.PANORAMA_360, wall.kind)
    }

    @Test
    fun wall_panorama180_spansFrontHalfCircleOnly() {
        val radius = 3.2f
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(radiusMeters = radius),
            PhotoKind.PANORAMA_180,
            listOf("l", "c", "r"),
        )
        assertEquals(180f, wall.spanDeg, 1e-4f)
        assertFalse(wall.isFullCircle)
        assertEquals(3, wall.panelCount)
        val expectedArc = 60f - 2.5f
        val expectedWidth = radius * Math.toRadians(expectedArc.toDouble()).toFloat()
        assertEquals(listOf(-60f, 0f, 60f), wall.panels.map { it.yawDeg })
        wall.panels.forEach { panel ->
            assertTrue("panel z must stay in front of the viewer", panel.center.z > 0f)
            assertEquals(expectedArc, panel.curvatureDeg, 1e-4f)
            assertEquals(expectedWidth, panel.widthMeters, 1e-3f)
            assertEquals(expectedWidth / 2f, panel.heightMeters, 1e-3f)
        }
        assertEquals(radius, wall.panels[1].center.z, 1e-3f)
        assertEquals(radius * 0.5f, wall.panels[0].center.z, 1e-3f)
    }

    @Test
    fun wall_spatialFormatsGenerateEyeCamerasAndConvergence() {
        val radius = 3f
        val elevation = 0.2f
        val baseline = 0.064f
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(
                radiusMeters = radius,
                centerElevationMeters = elevation,
                stereoBaselineMeters = baseline,
                panelCount = 1,
            ),
            PhotoKind.SPATIAL_STEREO_SBS,
            listOf("sbs"),
        )
        val panel = wall.panels.single()
        assertEquals(PhotoKind.SPATIAL_STEREO_SBS, panel.kind)
        assertEquals(0f, panel.curvatureDeg, 0f)
        assertEquals(Vec3(-baseline / 2f, 0f, 0f), panel.leftEyeCamera)
        assertEquals(Vec3(baseline / 2f, 0f, 0f), panel.rightEyeCamera)
        val distance = sqrt(radius * radius + elevation * elevation)
        assertEquals(distance, panel.convergenceDistanceMeters, 1e-4f)
        val expectedAngle = Math.toDegrees(2.0 * atan((baseline / 2.0) / distance.toDouble())).toFloat()
        assertEquals(expectedAngle, panel.convergenceAngleDeg, 1e-4f)
        assertTrue(panel.convergenceAngleDeg > 1f && panel.convergenceAngleDeg < 1.5f)
        // Both eye cameras sit on the viewer axis, aimed at the panel centre.
        assertEquals(0f, panel.leftEyeCamera!!.z, 0f)
        assertEquals(0f, panel.rightEyeCamera!!.z, 0f)
        assertEquals(0f, panel.center.x, 1e-5f)
    }

    @Test
    fun wall_mvHevcUsesStereoRigAndKeepsKind() {
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(radiusMeters = 2.5f, stereoBaselineMeters = 0.07f),
            PhotoKind.SPATIAL_MV_HEVC,
            listOf("mv1", "mv2"),
        )
        assertEquals(PhotoKind.SPATIAL_MV_HEVC, wall.kind)
        assertEquals(96f, wall.spanDeg, 1e-4f)
        assertEquals(2, wall.panelCount)
        wall.panels.forEach { panel ->
            assertEquals(PhotoKind.SPATIAL_MV_HEVC, panel.kind)
            assertEquals(Vec3(-0.035f, 0f, 0f), panel.leftEyeCamera)
            assertEquals(Vec3(0.035f, 0f, 0f), panel.rightEyeCamera)
            assertEquals(0f, panel.curvatureDeg, 0f)
            assertTrue(panel.convergenceDistanceMeters > 2.4f)
            assertTrue(panel.convergenceAngleDeg > 0f)
        }
        assertEquals(listOf(-24f, 24f), wall.panels.map { it.yawDeg })
    }

    @Test
    fun wall_photoIdsAndExplicitPanelCountAreHonored() {
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(
                radiusMeters = 2f,
                wallSpanDeg = 120f,
                panelCount = 3,
                panelAspectRatio = 2f,
                panelGapDeg = 0f,
                centerElevationMeters = 0f,
            ),
            PhotoKind.STANDARD_2D,
            listOf("a", "b", "c", "d", "e"),
        )
        assertEquals(3, wall.panelCount)
        assertEquals(listOf("a", "b", "c"), wall.panels.map { it.photoId })
        assertEquals(listOf(-40f, 0f, 40f), wall.panels.map { it.yawDeg })
        val expectedWidth = 2f * Math.toRadians(40.0).toFloat()
        wall.panels.forEach { panel ->
            assertEquals(expectedWidth, panel.widthMeters, 1e-4f)
            assertEquals(expectedWidth / 2f, panel.heightMeters, 1e-4f)
        }
        assertEquals(3f * expectedWidth, wall.totalPanelWidthMeters, 1e-4f)
        assertEquals(2f * Math.toRadians(120.0).toFloat(), wall.arcLengthMeters, 1e-4f)

        val sparse = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(panelCount = 5),
            PhotoKind.STANDARD_2D,
            listOf("only", "two"),
        )
        assertEquals(listOf("only", "two", null, null, null), sparse.panels.map { it.photoId })

        val unassigned = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(),
            PhotoKind.PANORAMA_180,
            emptyList(),
        )
        assertEquals(1, unassigned.panelCount)
        val single = unassigned.panels.single()
        assertNull(single.photoId)
        assertEquals(0f, single.yawDeg, 1e-5f)
        assertEquals(180f - 2.5f, single.curvatureDeg, 1e-4f)
        assertEquals(180f, unassigned.spanDeg, 1e-4f)
    }

    @Test
    fun wall_extremeConfigIsSanitizedAndDeterministic() {
        val wild = GalleryWallConfig(
            radiusMeters = Float.NaN,
            wallSpanDeg = 999f,
            panelCount = 100,
            panelAspectRatio = -3f,
            panelGapDeg = 500f,
            centerElevationMeters = Float.NaN,
            verticalTiltDeg = 200f,
            stereoBaselineMeters = 5f,
        )
        val wall = CurvedGalleryWallPoseGenerator.generate(
            wild,
            PhotoKind.SPATIAL_MV_HEVC,
            listOf("p0", "p1"),
        )
        assertEquals(CurvedGalleryWallPoseGenerator.DEFAULT_RADIUS_METERS, wall.radiusMeters, 0f)
        assertEquals(360f, wall.spanDeg, 0f)
        assertEquals(CurvedGalleryWallPoseGenerator.MAX_PANELS, wall.panelCount)
        assertEquals(85f, wall.panels[0].pitchDeg, 0f)
        assertEquals(0.15f, wall.panels[0].center.y, 1e-5f)
        assertEquals(Vec3(-0.5f, 0f, 0f), wall.panels[0].leftEyeCamera)
        assertEquals(Vec3(0.5f, 0f, 0f), wall.panels[0].rightEyeCamera)
        assertEquals("p0", wall.panels[0].photoId)
        assertEquals("p1", wall.panels[1].photoId)
        assertNull(wall.panels[2].photoId)
        // Aspect fell back to the kind default (4:3).
        assertEquals(4f / 3f, wall.panels[0].widthMeters / wall.panels[0].heightMeters, 1e-4f)
        // Spatial panels stay flat, and the gap is capped at 60% of the 5.625 degree slot.
        val slot = 360f / 64f
        assertEquals(0f, wall.panels[0].curvatureDeg, 0f)
        assertEquals(3.2f * Math.toRadians(slot * 0.4).toFloat(), wall.panels[0].widthMeters, 1e-4f)
        assertTrue(wall.panels[0].widthMeters > 0f)

        val tiny = GalleryWallPoseGeneratorLike.generateTiny()
        assertEquals(CurvedGalleryWallPoseGenerator.MIN_RADIUS_METERS, tiny.radiusMeters, 0f)
        assertEquals(10f, tiny.spanDeg, 0f)
        assertEquals(1, tiny.panelCount)
        assertEquals(10f - 6f, tiny.panels[0].curvatureDeg, 1e-4f)
        assertEquals(6f, CurvedGalleryWallPoseGenerator.MAX_PANEL_GAP_DEG * 0.3f, 1e-4f)

        val stereoZero = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(stereoBaselineMeters = -2f, panelAspectRatio = 100f, verticalTiltDeg = -200f),
            PhotoKind.SPATIAL_STEREO_SBS,
            listOf("z"),
        )
        assertEquals(Vec3(0f, 0f, 0f), stereoZero.panels[0].leftEyeCamera)
        assertEquals(Vec3(0f, 0f, 0f), stereoZero.panels[0].rightEyeCamera)
        assertEquals(0f, stereoZero.panels[0].convergenceAngleDeg, 0f)
        assertEquals(6f, stereoZero.panels[0].widthMeters / stereoZero.panels[0].heightMeters, 1e-4f)
        assertEquals(-85f, stereoZero.panels[0].pitchDeg, 0f)

        val first = CurvedGalleryWallPoseGenerator.generate(GalleryWallConfig(), PhotoKind.PANORAMA_360, listOf("x", "y"))
        val second = CurvedGalleryWallPoseGenerator.generate(GalleryWallConfig(), PhotoKind.PANORAMA_360, listOf("x", "y"))
        assertEquals(first, second)
        assertEquals(PhotoKind.PANORAMA_360, first.kind)
    }

    /** Helper holder so the tiny-config assertions read cleanly. */
    private object GalleryWallPoseGeneratorLike {
        fun generateTiny(): GalleryWallPose = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(
                radiusMeters = -5f,
                wallSpanDeg = 1f,
                panelCount = 0,
                panelAspectRatio = Float.NaN,
                panelGapDeg = 100f,
                centerElevationMeters = 100f,
                verticalTiltDeg = -200f,
            ),
            PhotoKind.PANORAMA_180,
            emptyList(),
        )
    }

    @Test
    fun wall_singleFullPanoramaPanel_spansWholeCircle() {
        val wall = CurvedGalleryWallPoseGenerator.generate(
            GalleryWallConfig(radiusMeters = 2f, panelCount = 1, panelGapDeg = 0f),
            PhotoKind.PANORAMA_360,
            listOf("all"),
        )
        assertEquals(1, wall.panelCount)
        assertTrue(wall.isFullCircle)
        val panel = wall.panels.single()
        assertEquals(360f, panel.curvatureDeg, 1e-4f)
        assertEquals(2f * Math.PI.toFloat() * 2f, panel.widthMeters, 1e-3f)
        assertEquals(panel.widthMeters / 3f, panel.heightMeters, 1e-3f)
        assertEquals(0f, panel.center.x, 1e-5f)
        assertEquals(2f, panel.center.z, 1e-5f)
        assertEquals(-2f, panel.facingNormal.dot(panel.center), 1e-4f)
    }

    // ── Viewport: initial fit, pinch & pan ──────────────────────────────────

    @Test
    fun viewport_initialFitMatchesViewportWhenPhotoHasNoPixelSize() {
        val fixture = singlePhotoFixture()
        val viewport = fixture.state.viewport
        assertEquals(1920f, viewport.viewportWidthPx, 0f)
        assertEquals(1080f, viewport.viewportHeightPx, 0f)
        assertEquals(1920f, viewport.contentWidthPx, 0f)
        assertEquals(1080f, viewport.contentHeightPx, 0f)
        assertEquals(1f, viewport.fitScale, 1e-6f)
        assertEquals(1f, viewport.zoom, 0f)
        assertEquals(0f, viewport.panXPx, 0f)
        assertEquals(0f, viewport.panYPx, 0f)
        assertEquals(0f, viewport.maxPanXPx, 0f)
        assertEquals(0f, viewport.maxPanYPx, 0f)
        assertEquals(1f, viewport.minZoom, 0f)
        assertEquals(8f, viewport.maxZoom, 0f)
        assertNull(viewport.panoramaKind)
        assertFalse(viewport.isPanorama)
        assertFalse(viewport.isPinching)
        assertFalse(viewport.isInertiaActive)
        assertEquals(0, viewport.activePointerCount)
    }

    @Test
    fun viewport_photoPixelSizeDrivesContentDimensionsAndClampBounds() {
        val fixture = singlePhotoFixture(photo("hires", width = 4000, height = 3000))
        val initial = fixture.state.viewport
        assertEquals(4000f, initial.contentWidthPx, 0f)
        assertEquals(3000f, initial.contentHeightPx, 0f)
        // fit = min(1920/4000, 1080/3000) = 0.36
        assertEquals(0.36f, initial.fitScale, 1e-6f)
        assertEquals(1440f, initial.displayWidthPx, 1e-3f)
        assertEquals(1080f, initial.displayHeightPx, 1e-3f)
        assertEquals(0f, initial.maxPanXPx, 1e-4f)
        assertEquals(0f, initial.maxPanYPx, 1e-4f)

        fixture.engine.setViewportZoom(2f)
        val zoomed = fixture.state.viewport
        assertEquals(2f, zoomed.zoom, 0f)
        assertEquals(2880f, zoomed.displayWidthPx, 1e-2f)
        assertEquals(2160f, zoomed.displayHeightPx, 1e-2f)
        assertEquals(480f, zoomed.maxPanXPx, 1e-2f)
        assertEquals(540f, zoomed.maxPanYPx, 1e-2f)
    }

    @Test
    fun viewport_pinchOutScalesWithFingerDistanceAndClampsAtMaxZoom() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.onPointerDown(ViewportPointer(1, 450f, 500f), 0L)
        val afterSecondDown = fixture.engine.onPointerDown(ViewportPointer(2, 550f, 500f), 0L)
        assertTrue(afterSecondDown.viewport.isPinching)
        assertEquals(2, afterSecondDown.viewport.activePointerCount)
        assertEquals(1f, afterSecondDown.viewport.zoom, 0f)

        fixture.engine.onPointerMove(ViewportPointer(1, 400f, 500f), 100L)
        assertEquals(1.5f, fixture.state.viewport.zoom, 1e-4f)
        fixture.engine.onPointerMove(ViewportPointer(2, 600f, 500f), 100L)
        val doubled = fixture.state.viewport
        assertEquals(2f, doubled.zoom, 1e-4f)
        assertEquals(0f, doubled.panXPx, 1e-3f)
        assertEquals(0f, doubled.panYPx, 1e-3f)
        assertEquals(0f, doubled.velocityXPxPerSec, 0f)
        assertTrue(doubled.isPinching)

        // Spread fingers far beyond the 8x ceiling.
        fixture.engine.onPointerMove(ViewportPointer(1, 0f, 500f), 120L)
        fixture.engine.onPointerMove(ViewportPointer(2, 1000f, 500f), 120L)
        assertEquals(8f, fixture.state.viewport.zoom, 0f)
        fixture.engine.onPointerMove(ViewportPointer(1, -1000f, 500f), 140L)
        fixture.engine.onPointerMove(ViewportPointer(2, 2000f, 500f), 140L)
        assertEquals(8f, fixture.state.viewport.zoom, 0f)
        assertEquals(3500f, fixture.state.viewport.maxPanXPx, 1e-2f)
    }

    @Test
    fun viewport_pinchInClampsAtMinZoomAndRecentersPan() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(2f)
        // Drag to the right edge while zoomed 2x.
        fixture.engine.onPointerDown(ViewportPointer(1, 200f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 1000f, 500f), 50L)
        fixture.engine.onPointerUp(1, 50L)
        fixture.engine.cancelGestures()
        assertEquals(500f, fixture.state.viewport.panXPx, 1e-2f)

        fixture.engine.onPointerDown(ViewportPointer(1, 300f, 500f), 100L)
        fixture.engine.onPointerDown(ViewportPointer(2, 700f, 500f), 100L)
        // Distance collapses from 400 -> 100, requesting 0.5x zoom which clamps to 1x.
        fixture.engine.onPointerMove(ViewportPointer(1, 450f, 500f), 150L)
        fixture.engine.onPointerMove(ViewportPointer(2, 550f, 500f), 150L)
        val viewport = fixture.state.viewport
        assertEquals(1f, viewport.zoom, 0f)
        assertEquals(0f, viewport.panXPx, 1e-3f)
        assertEquals(0f, viewport.panYPx, 1e-3f)
        assertEquals(0f, viewport.maxPanXPx, 0f)
        assertEquals(0f, viewport.maxPanYPx, 0f)
    }

    @Test
    fun viewport_pinchAnchorsContentUnderMovingMidpointOnXAxis() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        val startPoint = contentPointUnder(fixture.state.viewport, 350f, 500f)
        fixture.engine.onPointerDown(ViewportPointer(1, 200f, 500f), 0L)
        fixture.engine.onPointerDown(ViewportPointer(2, 500f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 150f, 500f), 50L)
        fixture.engine.onPointerMove(ViewportPointer(2, 550f, 500f), 50L)

        val viewport = fixture.state.viewport
        assertEquals(4f / 3f, viewport.zoom, 1e-4f)
        // Midpoint stayed at x=350: content anchor shifts pan by +50px.
        assertEquals(50f, viewport.panXPx, 1e-3f)
        assertEquals(0f, viewport.panYPx, 1e-3f)
        val endPoint = contentPointUnder(viewport, 350f, 500f)
        assertEquals(startPoint.first, endPoint.first, 1e-3f)
        assertEquals(startPoint.second, endPoint.second, 1e-3f)
    }

    @Test
    fun viewport_pinchAnchorsContentUnderMovingMidpointOnBothAxes() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        val startPoint = contentPointUnder(fixture.state.viewport, 350f, 450f)
        fixture.engine.onPointerDown(ViewportPointer(1, 350f, 400f), 0L)
        fixture.engine.onPointerDown(ViewportPointer(2, 350f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 350f, 350f), 50L)
        fixture.engine.onPointerMove(ViewportPointer(2, 350f, 650f), 50L)

        val viewport = fixture.state.viewport
        assertEquals(3f, viewport.zoom, 1e-4f)
        assertEquals(300f, viewport.panXPx, 1e-2f)
        assertEquals(150f, viewport.panYPx, 1e-2f)
        val endPoint = contentPointUnder(viewport, 350f, 500f)
        assertEquals(startPoint.first, endPoint.first, 1e-2f)
        assertEquals(startPoint.second, endPoint.second, 1e-2f)
        assertEquals(350f, viewport.panXPx + 500f + startPoint.first * 3f, 1e-1f)
    }

    @Test
    fun viewport_twoFingerPinchWithTranslationPansWithoutChangingZoom() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(2f)
        fixture.engine.onPointerDown(ViewportPointer(1, 400f, 500f), 0L)
        fixture.engine.onPointerDown(ViewportPointer(2, 600f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 500f, 500f), 100L)
        fixture.engine.onPointerMove(ViewportPointer(2, 700f, 500f), 100L)
        val viewport = fixture.state.viewport
        assertEquals(2f, viewport.zoom, 1e-4f)
        assertEquals(100f, viewport.panXPx, 1e-2f)
        assertEquals(0f, viewport.panYPx, 1e-3f)
    }

    @Test
    fun viewport_singleFingerDragCannotPanFittedImageAndDoesNotFling() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.onPointerDown(ViewportPointer(1, 500f, 500f), 0L)
        val moved = fixture.engine.onPointerMove(ViewportPointer(1, 800f, 650f), 100L)
        assertEquals(0f, moved.viewport.panXPx, 0f)
        assertEquals(0f, moved.viewport.panYPx, 0f)
        // Velocity is tracked during the drag, then rejected because there is no pan room.
        assertEquals(3000f, moved.viewport.velocityXPxPerSec, 1e-2f)
        val released = fixture.engine.onPointerUp(1, 100L)
        assertFalse(released.viewport.isInertiaActive)
        assertEquals(0f, released.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, released.viewport.velocityYPxPerSec, 0f)
        assertEquals(0, released.viewport.activePointerCount)
        val afterAdvance = fixture.engine.advance(0.1f)
        assertEquals(0f, afterAdvance.viewport.panXPx, 0f)
        assertEquals(0f, afterAdvance.viewport.panYPx, 0f)
    }

    @Test
    fun viewport_singleFingerDragPansZoomedImageAndClampsAtEdges() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(2f)
        fixture.engine.onPointerDown(ViewportPointer(1, 500f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 600f, 520f), 100L)
        assertEquals(100f, fixture.state.viewport.panXPx, 1e-2f)
        assertEquals(20f, fixture.state.viewport.panYPx, 1e-2f)
        assertEquals(1000f, fixture.state.viewport.velocityXPxPerSec, 1e-2f)
        assertEquals(200f, fixture.state.viewport.velocityYPxPerSec, 1e-2f)

        fixture.engine.onPointerMove(ViewportPointer(1, 2000f, 520f), 200L)
        assertEquals(500f, fixture.state.viewport.panXPx, 1e-2f)
        assertEquals(20f, fixture.state.viewport.panYPx, 1e-2f)

        fixture.engine.onPointerMove(ViewportPointer(1, -2000f, -2000f), 300L)
        assertEquals(-500f, fixture.state.viewport.panXPx, 1e-2f)
        assertEquals(-500f, fixture.state.viewport.panYPx, 1e-2f)

        // Releasing exactly at the edge cancels the outward fling on both axes.
        val released = fixture.engine.onPointerUp(1, 300L)
        assertFalse(released.viewport.isInertiaActive)
        assertEquals(0f, released.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, released.viewport.velocityYPxPerSec, 0f)
    }

    @Test
    fun viewport_secondFingerEntersPinchThenLiftsWithoutJumping() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.onPointerDown(ViewportPointer(1, 450f, 500f), 0L)
        fixture.engine.onPointerDown(ViewportPointer(2, 550f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 400f, 500f), 50L)
        fixture.engine.onPointerMove(ViewportPointer(2, 600f, 500f), 50L)
        assertEquals(2f, fixture.state.viewport.zoom, 1e-4f)
        assertTrue(fixture.state.viewport.isPinching)

        // Lift the first finger: the remaining pointer becomes a fresh drag anchor.
        val oneFinger = fixture.engine.onPointerUp(1, 100L)
        assertFalse(oneFinger.viewport.isPinching)
        assertFalse(oneFinger.viewport.isInertiaActive)
        assertEquals(1, oneFinger.viewport.activePointerCount)
        assertEquals(0f, oneFinger.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, oneFinger.viewport.velocityYPxPerSec, 0f)
        assertEquals(0f, oneFinger.viewport.panXPx, 0f)

        // Moving the remaining finger 20px must move the image exactly 20px (no snap).
        fixture.engine.onPointerMove(ViewportPointer(2, 620f, 520f), 150L)
        assertEquals(20f, fixture.state.viewport.panXPx, 1e-2f)
        assertEquals(20f, fixture.state.viewport.panYPx, 1e-2f)
        assertEquals(2f, fixture.state.viewport.zoom, 1e-4f)

        fixture.engine.onPointerUp(2, 150L)
        assertEquals(0, fixture.state.viewport.activePointerCount)
        assertFalse(fixture.state.viewport.isPinching)
    }

    @Test
    fun viewport_liftingBothFingersAfterPinchNeverFling() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.onPointerDown(ViewportPointer(1, 450f, 500f), 0L)
        fixture.engine.onPointerDown(ViewportPointer(2, 550f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 400f, 500f), 100L)
        fixture.engine.onPointerMove(ViewportPointer(2, 600f, 500f), 100L)
        val firstLift = fixture.engine.onPointerUp(1, 110L)
        assertFalse(firstLift.viewport.isInertiaActive)
        val secondLift = fixture.engine.onPointerUp(2, 110L)
        assertFalse(secondLift.viewport.isInertiaActive)
        assertEquals(0f, secondLift.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, secondLift.viewport.velocityYPxPerSec, 0f)
        assertEquals(0, secondLift.viewport.activePointerCount)
        val settled = fixture.engine.advance(0.1f)
        assertFalse(settled.viewport.isInertiaActive)
        assertEquals(secondLift.viewport.panXPx, settled.viewport.panXPx, 0f)
    }

    @Test
    fun viewport_thirdFingerIsTrackedButFirstTwoDrivePinch() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.onPointerDown(ViewportPointer(1, 450f, 500f), 0L)
        fixture.engine.onPointerDown(ViewportPointer(2, 550f, 500f), 0L)
        val three = fixture.engine.onPointerDown(ViewportPointer(3, 700f, 700f), 10L)
        assertEquals(3, three.viewport.activePointerCount)
        assertTrue(three.viewport.isPinching)

        val movedThird = fixture.engine.onPointerMove(ViewportPointer(3, 900f, 900f), 20L)
        assertEquals(1f, movedThird.viewport.zoom, 0f)
        assertEquals(0f, movedThird.viewport.panXPx, 0f)

        // Lifting the third finger rebases the pinch on the remaining pair.
        val afterUp = fixture.engine.onPointerUp(3, 30L)
        assertEquals(2, afterUp.viewport.activePointerCount)
        assertTrue(afterUp.viewport.isPinching)
        fixture.engine.onPointerMove(ViewportPointer(1, 400f, 500f), 40L)
        fixture.engine.onPointerMove(ViewportPointer(2, 600f, 500f), 40L)
        assertEquals(2f, fixture.state.viewport.zoom, 1e-4f)
        assertTrue(fixture.state.viewport.isPinching)
    }

    @Test
    fun viewport_unknownPointersAndInvalidCoordinatesAreIgnored() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        val before = fixture.state
        assertSame(before, fixture.engine.onPointerMove(ViewportPointer(9, 10f, 10f), 0L))
        assertSame(before, fixture.engine.onPointerUp(9, 0L))
        assertSame(before, fixture.engine.onPointerDown(ViewportPointer(1, Float.NaN, 10f), 0L))
        assertSame(before, fixture.engine.onPointerDown(ViewportPointer(1, 10f, Float.POSITIVE_INFINITY), 0L))

        fixture.engine.onPointerDown(ViewportPointer(1, 100f, 100f), 0L)
        val revBefore = fixture.state.revision
        fixture.engine.onPointerMove(ViewportPointer(1, Float.NaN, 200f), 10L)
        assertEquals(revBefore, fixture.state.revision)
        fixture.engine.onPointerMove(ViewportPointer(2, 300f, 300f), 10L)
        assertEquals(revBefore, fixture.state.revision)
    }

    // ── Viewport: inertia ───────────────────────────────────────────────────

    @Test
    fun viewport_flingDeceleratesExponentiallyAndStops() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(4f)
        // At 4x, content is 4000px wide in a 1000px viewport -> maxPan 1500px.
        assertEquals(1500f, fixture.state.viewport.maxPanXPx, 1e-2f)

        fixture.engine.onPointerDown(ViewportPointer(1, 200f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 600f, 500f), 100L)
        assertEquals(400f, fixture.state.viewport.panXPx, 1e-2f)
        val released = fixture.engine.onPointerUp(1, 100L)
        assertTrue(released.viewport.isInertiaActive)
        assertEquals(4000f, released.viewport.velocityXPxPerSec, 1e-2f)

        val first = fixture.engine.advance(0.1f)
        val expectedVelocity = 4000f * exp(-0.45f)
        val expectedPan = 400f + (4000f + expectedVelocity) / 2f * 0.1f
        assertEquals(expectedVelocity, first.viewport.velocityXPxPerSec, 0.5f)
        assertEquals(expectedPan, first.viewport.panXPx, 0.5f)
        assertTrue(first.viewport.isInertiaActive)
        assertTrue(first.viewport.panXPx > 400f)
        assertEquals(0f, first.viewport.panYPx, 0f)
        assertEquals(0f, first.viewport.velocityYPxPerSec, 0f)

        var steps = 0
        while (fixture.state.viewport.isInertiaActive && steps < 300) {
            fixture.engine.advance(0.05f)
            steps++
        }
        val stopped = fixture.state.viewport
        assertFalse(stopped.isInertiaActive)
        assertEquals(0f, stopped.velocityXPxPerSec, 0f)
        assertEquals(0f, stopped.velocityYPxPerSec, 0f)
        assertTrue(steps < 300)
        assertTrue(stopped.panXPx > first.viewport.panXPx)
        assertTrue(stopped.panXPx <= stopped.maxPanXPx + 1e-3f)
    }

    @Test
    fun viewport_inertiaHitsHorizontalEdgeAndZeroesOnlyThatAxis() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(2f)
        fixture.engine.onPointerDown(ViewportPointer(1, 200f, 200f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 450f, 250f), 50L)
        val released = fixture.engine.onPointerUp(1, 50L)
        assertTrue(released.viewport.isInertiaActive)
        assertEquals(5000f, released.viewport.velocityXPxPerSec, 1e-1f)
        assertEquals(1000f, released.viewport.velocityYPxPerSec, 1e-1f)

        val first = fixture.engine.advance(0.05f)
        assertTrue(first.viewport.panXPx < 500f)
        assertTrue(first.viewport.panXPx > 450f)
        assertTrue(first.viewport.isInertiaActive)
        assertTrue(first.viewport.velocityXPxPerSec > 0f)
        assertTrue(first.viewport.velocityYPxPerSec > 0f)

        val second = fixture.engine.advance(0.02f)
        assertEquals(500f, second.viewport.panXPx, 1e-3f)
        assertEquals(0f, second.viewport.velocityXPxPerSec, 0f)
        assertTrue(second.viewport.velocityYPxPerSec > 0f)
        assertTrue(second.viewport.panYPx > first.viewport.panYPx)
        assertTrue(second.viewport.isInertiaActive)

        val frozenX = second.viewport.panXPx
        var steps = 0
        while (fixture.state.viewport.isInertiaActive && steps < 300) {
            fixture.engine.advance(0.03f)
            steps++
        }
        assertFalse(fixture.state.viewport.isInertiaActive)
        assertEquals(frozenX, fixture.state.viewport.panXPx, 0f)
        assertEquals(0f, fixture.state.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, fixture.state.viewport.velocityYPxPerSec, 0f)
        assertTrue(fixture.state.viewport.panYPx <= 500f)
    }

    @Test
    fun viewport_staleReleaseCancelsFling() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(4f)
        fixture.engine.onPointerDown(ViewportPointer(1, 200f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 600f, 500f), 100L)
        // Finger held still for longer than the stale timeout before lifting.
        val released = fixture.engine.onPointerUp(1, 100L + SpatialPhotoGalleryEngine.FLING_STALE_TIMEOUT_MILLIS + 1L)
        assertFalse(released.viewport.isInertiaActive)
        assertEquals(0f, released.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, released.viewport.velocityYPxPerSec, 0f)

        val fresh = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fresh.engine.setViewportZoom(4f)
        fresh.engine.onPointerDown(ViewportPointer(1, 200f, 500f), 0L)
        fresh.engine.onPointerMove(ViewportPointer(1, 600f, 500f), 100L)
        val atBoundary = fresh.engine.onPointerUp(1, 100L + SpatialPhotoGalleryEngine.FLING_STALE_TIMEOUT_MILLIS)
        assertTrue(atBoundary.viewport.isInertiaActive)
    }

    @Test
    fun viewport_slowDragAndZeroDeltaDragDoNotFling() {
        val slow = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        slow.engine.setViewportZoom(4f)
        slow.engine.onPointerDown(ViewportPointer(1, 500f, 500f), 0L)
        slow.engine.onPointerMove(ViewportPointer(1, 510f, 500f), 100L)
        assertEquals(100f, slow.state.viewport.velocityXPxPerSec, 1e-2f)
        val releasedSlow = slow.engine.onPointerUp(1, 100L)
        assertFalse(releasedSlow.viewport.isInertiaActive)
        assertEquals(0f, releasedSlow.viewport.velocityXPxPerSec, 0f)

        val zeroDt = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        zeroDt.engine.setViewportZoom(4f)
        zeroDt.engine.onPointerDown(ViewportPointer(1, 500f, 500f), 0L)
        val moved = zeroDt.engine.onPointerMove(ViewportPointer(1, 650f, 500f), 0L)
        assertEquals(150f, moved.viewport.panXPx, 1e-2f)
        assertEquals(0f, moved.viewport.velocityXPxPerSec, 0f)
        val releasedZero = zeroDt.engine.onPointerUp(1, 0L)
        assertFalse(releasedZero.viewport.isInertiaActive)
    }

    @Test
    fun viewport_cancelGesturesStopsPinchFlingAndFurtherAdvance() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(4f)
        fixture.engine.onPointerDown(ViewportPointer(1, 200f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 600f, 500f), 100L)
        val flinging = fixture.engine.onPointerUp(1, 100L)
        assertTrue(flinging.viewport.isInertiaActive)

        val cancelled = fixture.engine.cancelGestures()
        assertFalse(cancelled.viewport.isInertiaActive)
        assertFalse(cancelled.viewport.isPinching)
        assertEquals(0, cancelled.viewport.activePointerCount)
        assertEquals(0f, cancelled.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, cancelled.viewport.velocityYPxPerSec, 0f)
        val panAfterCancel = cancelled.viewport.panXPx

        val advanced = fixture.engine.advance(0.2f)
        assertEquals(panAfterCancel, advanced.viewport.panXPx, 0f)
        assertSame(cancelled, advanced)
        // No hidden pointer state remains after cancellation.
        assertSame(cancelled, fixture.engine.onPointerMove(ViewportPointer(1, 900f, 900f), 300L))
        val again = fixture.engine.cancelGestures()
        assertSame(cancelled, again)
    }

    // ── Viewport: programmatic zoom, reset, resize ──────────────────────────

    @Test
    fun viewport_setViewportZoomAnchorsAtFocalPointAndClamps() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        val anchoredBefore = contentPointUnder(fixture.state.viewport, 750f, 500f)
        val zoomed = fixture.engine.setViewportZoom(2f, 750f, 500f)
        assertEquals(2f, zoomed.viewport.zoom, 0f)
        assertEquals(-250f, zoomed.viewport.panXPx, 1e-2f)
        assertEquals(0f, zoomed.viewport.panYPx, 1e-3f)
        val anchoredAfter = contentPointUnder(zoomed.viewport, 750f, 500f)
        assertEquals(anchoredBefore.first, anchoredAfter.first, 1e-3f)
        assertEquals(anchoredBefore.second, anchoredAfter.second, 1e-3f)

        fixture.engine.setViewportZoom(50f)
        assertEquals(8f, fixture.state.viewport.zoom, 0f)
        fixture.engine.setViewportZoom(0.01f)
        assertEquals(1f, fixture.state.viewport.zoom, 0f)
        assertEquals(0f, fixture.state.viewport.panXPx, 0f)

        val beforeInvalid = fixture.state
        assertSame(beforeInvalid, fixture.engine.setViewportZoom(Float.NaN))
        fixture.engine.setViewportZoom(4f)
        assertEquals(4f, fixture.state.viewport.zoom, 0f)
        assertEquals(8f, fixture.engine.zoomBy(2f).viewport.zoom, 0f)
        assertEquals(8f, fixture.engine.zoomBy(100f).viewport.zoom, 0f)
        val beforeBadFactor = fixture.state
        assertSame(beforeBadFactor, fixture.engine.zoomBy(0f))
        assertSame(beforeBadFactor, fixture.engine.zoomBy(-2f))
        assertSame(beforeBadFactor, fixture.engine.zoomBy(Float.NaN))
    }

    @Test
    fun viewport_resetViewportRestoresDefaultViewAndClearsInertia() {
        val fixture = singlePhotoFixture(previewWidth = 1000f, previewHeight = 1000f)
        fixture.engine.setViewportZoom(3f, 700f, 400f)
        fixture.engine.onPointerDown(ViewportPointer(1, 400f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 500f, 550f), 50L)
        fixture.engine.onPointerUp(1, 50L)
        assertTrue(fixture.state.viewport.zoom > 1f)

        val reset = fixture.engine.resetViewport()
        assertEquals(1f, reset.viewport.zoom, 0f)
        assertEquals(0f, reset.viewport.panXPx, 0f)
        assertEquals(0f, reset.viewport.panYPx, 0f)
        assertEquals(0f, reset.viewport.yawDeg, 0f)
        assertEquals(0f, reset.viewport.pitchDeg, 0f)
        assertEquals(0f, reset.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, reset.viewport.velocityYPxPerSec, 0f)
        assertFalse(reset.viewport.isInertiaActive)
        assertEquals(0, reset.viewport.activePointerCount)
        assertEquals(1000f, reset.viewport.viewportWidthPx, 0f)
        val again = fixture.engine.resetViewport()
        assertSame(reset, again)
    }

    @Test
    fun viewport_setViewportSizeRefitsClampsAndIgnoresInvalidSizes() {
        val fixture = singlePhotoFixture(photo("hires", width = 4000, height = 3000))
        fixture.engine.setViewportZoom(2f, 900f, 500f)
        val before = fixture.state
        assertSame(before, fixture.engine.setViewportSize(0f, 500f))
        assertSame(before, fixture.engine.setViewportSize(500f, -1f))
        assertSame(before, fixture.engine.setViewportSize(Float.NaN, 500f))
        assertSame(before, fixture.engine.setViewportSize(500f, Float.POSITIVE_INFINITY))

        val resized = fixture.engine.setViewportSize(800f, 600f)
        val viewport = resized.viewport
        assertEquals(800f, viewport.viewportWidthPx, 0f)
        assertEquals(600f, viewport.viewportHeightPx, 0f)
        assertEquals(4000f, viewport.contentWidthPx, 0f)
        assertEquals(3000f, viewport.contentHeightPx, 0f)
        assertEquals(0.2f, viewport.fitScale, 1e-6f)
        assertEquals(2f, viewport.zoom, 1e-5f)
        assertEquals(400f, viewport.maxPanXPx, 1e-2f)
        assertEquals(300f, viewport.maxPanYPx, 1e-2f)
        assertTrue(abs(viewport.panXPx) <= viewport.maxPanXPx + 1e-3f)
        assertTrue(abs(viewport.panYPx) <= viewport.maxPanYPx + 1e-3f)

        // Resize to a portrait viewport; pan stays clamped to the new bounds.
        val portrait = fixture.engine.setViewportSize(600f, 1200f)
        assertEquals(0.15f, portrait.viewport.fitScale, 1e-6f)
        assertTrue(abs(portrait.viewport.panXPx) <= portrait.viewport.maxPanXPx + 1e-3f)
        assertTrue(abs(portrait.viewport.panYPx) <= portrait.viewport.maxPanYPx + 1e-3f)

        // Photo without pixel dims follows the viewport aspect.
        val plain = singlePhotoFixture(previewWidth = 800f, previewHeight = 600f)
        assertEquals(800f, plain.state.viewport.contentWidthPx, 0f)
        assertEquals(600f, plain.state.viewport.contentHeightPx, 0f)
        val changed = plain.engine.setViewportSize(500f, 1000f)
        assertEquals(500f, changed.viewport.contentWidthPx, 0f)
        assertEquals(1000f, changed.viewport.contentHeightPx, 0f)
    }

    // ── Panorama viewport behavior ──────────────────────────────────────────

    @Test
    fun panorama360_dragRotatesYawAndPitchWithFovSensitivity() {
        val fixture = singlePhotoFixture(photo("pano", kind = PhotoKind.PANORAMA_360))
        val initial = fixture.state.viewport
        assertEquals(PhotoKind.PANORAMA_360, initial.panoramaKind)
        assertTrue(initial.isPanorama)

        fixture.engine.onPointerDown(ViewportPointer(1, 500f, 500f), 0L)
        val dragged = fixture.engine.onPointerMove(ViewportPointer(1, 820f, 680f), 100L)
        val viewport = dragged.viewport
        // 90 deg across 1920px -> 0.046875 deg/px; drag right turns the view left.
        assertEquals(-15f, viewport.yawDeg, 1e-3f)
        // 60 deg across 1080px -> 0.055556 deg/px; drag down looks up.
        assertEquals(10f, viewport.pitchDeg, 1e-3f)
        assertEquals(0f, viewport.panXPx, 0f)
        assertEquals(0f, viewport.panYPx, 0f)
        assertEquals(1f, viewport.zoom, 0f)
        assertEquals(3200f, viewport.velocityXPxPerSec, 1e-2f)
        assertEquals(1800f, viewport.velocityYPxPerSec, 1e-2f)

        val released = fixture.engine.onPointerUp(1, 100L)
        assertTrue(released.viewport.isInertiaActive)
        assertEquals(1, dragged.wall.panelCount)
        assertTrue(dragged.wall.panels.all { it.curvatureDeg > 0f })
    }

    @Test
    fun panorama360_yawWrapsAcrossTheSeam() {
        val fixture = singlePhotoFixture(photo("pano", kind = PhotoKind.PANORAMA_360))
        fixture.engine.onPointerDown(ViewportPointer(1, 1000f, 500f), 0L)
        val dragged = fixture.engine.onPointerMove(ViewportPointer(1, -3000f, 500f), 100L)
        // dx = -4000px -> +187.5deg before wrapping into [-180, 180).
        assertEquals(-172.5f, dragged.viewport.yawDeg, 1e-2f)
        assertTrue(dragged.viewport.yawDeg >= -180f && dragged.viewport.yawDeg < 180f)
        assertEquals(0f, dragged.viewport.pitchDeg, 1e-4f)

        // Continue right by 8000px -> -375deg additional; total -547.5deg wraps to +172.5deg.
        fixture.engine.onPointerMove(ViewportPointer(1, 5000f, 500f), 200L)
        assertEquals(172.5f, fixture.state.viewport.yawDeg, 1e-2f)
    }

    @Test
    fun panorama180_yawAndPitchClampToLimits() {
        val fixture = singlePhotoFixture(photo("pano", kind = PhotoKind.PANORAMA_180))
        assertEquals(PhotoKind.PANORAMA_180, fixture.state.viewport.panoramaKind)
        fixture.engine.onPointerDown(ViewportPointer(1, 1000f, 500f), 0L)
        val positive = fixture.engine.onPointerMove(ViewportPointer(1, -3000f, 4500f), 100L)
        assertEquals(90f, positive.viewport.yawDeg, 0f)
        assertEquals(85f, positive.viewport.pitchDeg, 0f)
        // At the hard limits the outward fling is rejected on release.
        val releasedAtMax = fixture.engine.onPointerUp(1, 100L)
        assertFalse(releasedAtMax.viewport.isInertiaActive)
        assertEquals(0f, releasedAtMax.viewport.velocityXPxPerSec, 0f)
        assertEquals(0f, releasedAtMax.viewport.velocityYPxPerSec, 0f)

        val negative = fixture.engine.onPointerDown(ViewportPointer(2, 1000f, 500f), 200L)
            .let { fixture.engine.onPointerMove(ViewportPointer(2, 5000f, -3500f), 300L) }
        assertEquals(-90f, negative.viewport.yawDeg, 0f)
        assertEquals(-85f, negative.viewport.pitchDeg, 0f)
    }

    @Test
    fun panorama_pinchZoomsAndScalesDragSensitivity() {
        val fixture = singlePhotoFixture(photo("pano", kind = PhotoKind.PANORAMA_360))
        fixture.engine.onPointerDown(ViewportPointer(1, 500f, 500f), 0L)
        fixture.engine.onPointerDown(ViewportPointer(2, 700f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 400f, 500f), 50L)
        fixture.engine.onPointerMove(ViewportPointer(2, 800f, 500f), 50L)
        val zoomed = fixture.state.viewport
        assertEquals(2f, zoomed.zoom, 1e-4f)
        assertEquals(0f, zoomed.yawDeg, 0f)
        assertEquals(0f, zoomed.pitchDeg, 0f)
        assertEquals(0f, zoomed.panXPx, 0f)
        assertTrue(zoomed.isPinching)
        fixture.engine.onPointerUp(1, 60L)
        fixture.engine.onPointerUp(2, 60L)

        fixture.engine.onPointerDown(ViewportPointer(3, 500f, 500f), 100L)
        fixture.engine.onPointerMove(ViewportPointer(3, 820f, 500f), 200L)
        // Zoomed 2x halves the degrees-per-pixel sensitivity.
        assertEquals(-7.5f, fixture.state.viewport.yawDeg, 1e-3f)
        assertEquals(2f, fixture.state.viewport.zoom, 1e-4f)
    }

    @Test
    fun panorama_inertiaKeepsRotatingAndClampsPitchAtLimit() {
        val fixture = singlePhotoFixture(photo("pano", kind = PhotoKind.PANORAMA_180))
        fixture.engine.onPointerDown(ViewportPointer(1, 500f, 0f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 500f, 1000f), 200L)
        val dragged = fixture.state.viewport
        assertEquals(1000f * (60f / 1080f), dragged.pitchDeg, 1e-2f)
        assertEquals(5000f, dragged.velocityYPxPerSec, 1e-1f)
        val released = fixture.engine.onPointerUp(1, 200L)
        assertTrue(released.viewport.isInertiaActive)

        var steps = 0
        while (fixture.state.viewport.isInertiaActive && steps < 400) {
            fixture.engine.advance(0.05f)
            steps++
        }
        val stopped = fixture.state.viewport
        assertFalse(stopped.isInertiaActive)
        assertEquals(SpatialPhotoGalleryEngine.PANORAMA_MAX_PITCH_DEG, stopped.pitchDeg, 1e-2f)
        assertEquals(0f, stopped.velocityYPxPerSec, 0f)
        assertEquals(0f, stopped.velocityXPxPerSec, 0f)
        assertTrue(steps < 400)
    }

    @Test
    fun panorama360_inertiaWrapsYawAndEventuallyStops() {
        val fixture = singlePhotoFixture(photo("pano", kind = PhotoKind.PANORAMA_360))
        fixture.engine.onPointerDown(ViewportPointer(1, 1000f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, -3000f, 500f), 100L)
        val yawAtRelease = fixture.state.viewport.yawDeg
        assertTrue(fixture.engine.onPointerUp(1, 100L).viewport.isInertiaActive)

        var steps = 0
        var wrapped = false
        while (fixture.state.viewport.isInertiaActive && steps < 400) {
            fixture.engine.advance(0.05f)
            val yaw = fixture.state.viewport.yawDeg
            assertTrue(yaw >= -180f && yaw < 180f)
            if (yaw > yawAtRelease) wrapped = true
            steps++
        }
        assertFalse(fixture.state.viewport.isInertiaActive)
        assertEquals(0f, fixture.state.viewport.velocityXPxPerSec, 0f)
        assertTrue(wrapped)
        assertTrue(steps < 400)
    }

    // ── EXIF timeline scrubber ──────────────────────────────────────────────

    @Test
    fun timeline_sortsEntriesBuildsMonthlyBucketsAndDateRange() {
        val fixture = timelineFixture()
        val timeline = fixture.state.timeline
        assertEquals(listOf("f", "a", "b", "c", "d", "e"), timeline.entries.map { it.photoId })
        assertNull(timeline.entries.last().takenAtMillis)
        assertEquals(5, timeline.datedCount)
        assertEquals(instant("2025-12-31T23:00:00Z"), timeline.startMillis)
        assertEquals(instant("2026-03-25T12:00:00Z"), timeline.endMillis)
        assertTrue(timeline.hasDateRange)

        assertEquals(listOf("2025-12", "2026-01", "2026-02", "2026-03"), timeline.buckets.map { it.monthKey })
        assertEquals(listOf("Dec 2025", "Jan 2026", "Feb 2026", "Mar 2026"), timeline.buckets.map { it.label })
        assertEquals(listOf(listOf("f"), listOf("a"), listOf("b"), listOf("c", "d")), timeline.buckets.map { it.photoIds })
        assertEquals(listOf(1, 1, 1, 2), timeline.buckets.map { it.photoCount })

        val march = timeline.buckets.last()
        assertEquals(instant("2026-03-01T00:00:00Z"), march.startMillis)
        assertEquals(instant("2026-04-01T00:00:00Z"), march.endMillisExclusive)
        assertTrue(march.hasLocation)
        assertEquals((51.5074 + 48.86) / 2.0, march.centerLatitude!!, 1e-9)
        assertEquals((-0.1278 + 2.35) / 2.0, march.centerLongitude!!, 1e-9)

        val january = timeline.buckets[1]
        assertTrue(january.hasLocation)
        assertEquals(48.8566, january.centerLatitude!!, 1e-9)
        val february = timeline.buckets[2]
        assertFalse(february.hasLocation)
        assertNull(february.centerLatitude)

        // Selected photo "c" snaps the scrubber to its date.
        assertEquals("c", timeline.selectedPhotoId)
        assertEquals(instant("2026-03-20T12:00:00Z"), timeline.selectedDateMillis)
        assertEquals("2026-03", timeline.selectedMonthKey)
        val london = GeoLocation(51.5074, -0.1278, label = "London")
        assertEquals(london, timeline.selectedLocation)
        val expectedProgress = (
            (instant("2026-03-20T12:00:00Z") - instant("2025-12-31T23:00:00Z")).toDouble() /
                (instant("2026-03-25T12:00:00Z") - instant("2025-12-31T23:00:00Z")).toDouble()
            ).toFloat()
        assertEquals(expectedProgress, timeline.scrubProgress, 1e-6f)
        assertEquals(instant("2026-03-20T12:00:00Z"), timeline.scrubTargetMillis)
        assertNull(timeline.locationQuery)
        assertNull(timeline.locationDistanceMeters)
    }

    @Test
    fun timeline_bucketsUseUtcMonthBoundaries() {
        val fixture = Fixture(
            listOf(
                photo("late", takenAt = "2026-03-31T23:30:00Z"),
                photo("early", takenAt = "2026-04-01T00:30:00Z"),
            ),
            selected = "late",
        )
        val timeline = fixture.state.timeline
        assertEquals(listOf("2026-03", "2026-04"), timeline.buckets.map { it.monthKey })
        assertEquals(instant("2026-03-01T00:00:00Z"), timeline.buckets[0].startMillis)
        assertEquals(instant("2026-04-01T00:00:00Z"), timeline.buckets[0].endMillisExclusive)
        assertEquals(timeline.buckets[0].endMillisExclusive, timeline.buckets[1].startMillis)
        assertEquals(listOf("late"), timeline.buckets[0].photoIds)
        assertEquals(listOf("early"), timeline.buckets[1].photoIds)
        assertEquals("early", fixture.engine.scrubToMonth("2026-04").selectedPhotoId)
        assertEquals("late", fixture.engine.scrubToMonth("2026-03").selectedPhotoId)
    }

    @Test
    fun timeline_scrubProgressMapsLinearlyAndSnapsToNearestPhoto() {
        val fixture = timelineFixture()
        val start = instant("2025-12-31T23:00:00Z")
        val end = instant("2026-03-25T12:00:00Z")
        val photos = fixture.state.photos
        val initialRev = fixture.state.revision

        val atStart = fixture.engine.scrubTimeline(0f)
        assertEquals("f", atStart.selectedPhotoId)
        assertEquals(3, atStart.selectedIndex)
        assertEquals(0f, atStart.timeline.scrubProgress, 0f)
        assertEquals(start, atStart.timeline.scrubTargetMillis)
        assertEquals(start, atStart.timeline.selectedDateMillis)
        assertEquals("f", fixture.photoChanges.last())
        assertEquals(initialRev + 1, atStart.revision)

        val atEnd = fixture.engine.scrubTimeline(1f)
        assertEquals("d", atEnd.selectedPhotoId)
        assertEquals(5, atEnd.selectedIndex)
        assertEquals(1f, atEnd.timeline.scrubProgress, 0f)
        assertEquals(end, atEnd.timeline.scrubTargetMillis)
        assertEquals(end, atEnd.timeline.selectedDateMillis)
        assertEquals("2026-03", atEnd.timeline.selectedMonthKey)

        val half = fixture.engine.scrubTimeline(0.5f)
        val halfTarget = start + ((end - start).toDouble() * 0.5).toLong()
        assertEquals(0.5f, half.timeline.scrubProgress, 0f)
        assertEquals(halfTarget, half.timeline.scrubTargetMillis)
        assertEquals(nearestPhotoId(photos, halfTarget), half.selectedPhotoId)
        assertEquals(half.selectedPhotoId, half.timeline.selectedPhotoId)

        val low = fixture.engine.scrubTimeline(-3f)
        assertEquals(0f, low.timeline.scrubProgress, 0f)
        assertEquals("f", low.selectedPhotoId)
        val high = fixture.engine.scrubTimeline(4f)
        assertEquals(1f, high.timeline.scrubProgress, 0f)
        assertEquals("d", high.selectedPhotoId)
    }

    @Test
    fun timeline_scrubInvalidProgressIsIgnored() {
        val fixture = timelineFixture()
        val before = fixture.state
        assertSame(before, fixture.engine.scrubTimeline(Float.NaN))
        assertSame(before, fixture.engine.scrubTimeline(Float.POSITIVE_INFINITY))
        assertSame(before, fixture.engine.scrubTimeline(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun timeline_scrubToDateClampsRangeAndUpdatesProgress() {
        val fixture = timelineFixture()
        val start = instant("2025-12-31T23:00:00Z")
        val end = instant("2026-03-25T12:00:00Z")
        val span = (end - start).toDouble()

        val beforeStart = fixture.engine.scrubToDate(start - 86_400_000L)
        assertEquals(start, beforeStart.timeline.scrubTargetMillis)
        assertEquals(0f, beforeStart.timeline.scrubProgress, 0f)
        assertEquals("f", beforeStart.selectedPhotoId)

        val afterEnd = fixture.engine.scrubToDate(end + 86_400_000L)
        assertEquals(end, afterEnd.timeline.scrubTargetMillis)
        assertEquals(1f, afterEnd.timeline.scrubProgress, 0f)
        assertEquals("d", afterEnd.selectedPhotoId)

        val febDate = instant("2026-02-14T12:00:00Z")
        val feb = fixture.engine.scrubToDate(febDate)
        val expectedProgress = ((febDate - start).toDouble() / span).toFloat()
        assertEquals(febDate, feb.timeline.scrubTargetMillis)
        assertEquals(expectedProgress, feb.timeline.scrubProgress, 1e-6f)
        assertEquals("b", feb.selectedPhotoId)
        assertEquals(febDate, feb.timeline.selectedDateMillis)
        assertEquals("2026-02", feb.timeline.selectedMonthKey)
        assertNull(feb.timeline.selectedLocation)

        val jan = fixture.engine.scrubToDate(instant("2026-01-10T12:00:00Z"))
        assertEquals("a", jan.selectedPhotoId)
        assertEquals(GeoLocation(48.8566, 2.3522, label = "Paris"), jan.timeline.selectedLocation)
    }

    @Test
    fun timeline_scrubTieBreaksTowardEarlierDateThenId() {
        val t0 = instant("2026-01-01T00:00:00Z")
        val photos = listOf(
            photo("p2", takenAt = "2026-01-01T00:00:00.200Z"),
            photo("p0", takenAt = "2026-01-01T00:00:00.000Z"),
            photo("p1", takenAt = "2026-01-01T00:00:00.100Z"),
        )
        val fixture = Fixture(photos, selected = "p0")
        val midpointLower = fixture.engine.scrubToDate(t0 + 50L)
        assertEquals(t0 + 50L, midpointLower.timeline.scrubTargetMillis)
        assertEquals("p0", midpointLower.selectedPhotoId)
        assertEquals(0.25f, midpointLower.timeline.scrubProgress, 1e-6f)

        val midpointUpper = fixture.engine.scrubToDate(t0 + 150L)
        assertEquals("p1", midpointUpper.selectedPhotoId)
        assertEquals(0.75f, midpointUpper.timeline.scrubProgress, 1e-6f)
    }

    @Test
    fun timeline_scrubToLocationSelectsNearestGeotaggedPhoto() {
        val fixture = timelineFixture()
        val london = GeoLocation(51.5074, -0.1278, label = "London")
        val paris = GeoLocation(48.8566, 2.3522, label = "Paris")
        val tokyo = GeoLocation(35.6762, 139.6503, label = "Tokyo")
        val start = instant("2025-12-31T23:00:00Z")
        val end = instant("2026-03-25T12:00:00Z")

        val byLondon = fixture.engine.scrubToLocation(london)
        assertEquals("c", byLondon.selectedPhotoId)
        assertEquals(london, byLondon.timeline.locationQuery)
        assertEquals(0f, byLondon.timeline.locationDistanceMeters!!, 1e-3f)
        assertEquals(london, byLondon.timeline.selectedLocation)
        assertEquals(instant("2026-03-20T12:00:00Z"), byLondon.timeline.scrubTargetMillis)
        val cProgress = ((instant("2026-03-20T12:00:00Z") - start).toDouble() / (end - start).toDouble()).toFloat()
        assertEquals(cProgress, byLondon.timeline.scrubProgress, 1e-6f)

        val byParis = fixture.engine.scrubToLocation(paris)
        assertEquals("a", byParis.selectedPhotoId)
        assertEquals(0f, byParis.timeline.locationDistanceMeters!!, 1e-3f)
        assertEquals(paris, byParis.timeline.selectedLocation)
        assertEquals(instant("2026-01-10T12:00:00Z"), byParis.timeline.scrubTargetMillis)
        val aProgress = ((instant("2026-01-10T12:00:00Z") - start).toDouble() / (end - start).toDouble()).toFloat()
        assertEquals(aProgress, byParis.timeline.scrubProgress, 1e-6f)

        val byTokyo = fixture.engine.scrubToLocation(tokyo, maxDistanceMeters = 500f)
        assertEquals("f", byTokyo.selectedPhotoId)
        assertEquals(0f, byTokyo.timeline.scrubProgress, 0f)
        assertEquals(tokyo, byTokyo.timeline.selectedLocation)

        // Selection via another path clears the location query.
        val cleared = fixture.engine.selectPhoto("b")
        assertEquals("b", cleared.selectedPhotoId)
        assertNull(cleared.timeline.locationQuery)
        assertNull(cleared.timeline.locationDistanceMeters)
        assertNull(cleared.timeline.selectedLocation)
    }

    @Test
    fun timeline_scrubToLocationHonorsMaxDistanceAndRejectsInvalidInput() {
        val fixture = timelineFixture()
        val before = fixture.state
        val ocean = GeoLocation(0.0, 0.0)
        assertSame(before, fixture.engine.scrubToLocation(ocean, maxDistanceMeters = 100_000f))
        assertSame(before, fixture.engine.scrubToLocation(ocean, maxDistanceMeters = 0f))
        assertSame(before, fixture.engine.scrubToLocation(ocean, maxDistanceMeters = -5f))
        assertSame(before, fixture.engine.scrubToLocation(ocean, maxDistanceMeters = Float.NaN))
        assertSame(before, fixture.engine.scrubToLocation(GeoLocation(91.0, 0.0)))
        assertSame(before, fixture.engine.scrubToLocation(GeoLocation(0.0, 181.0)))
        assertSame(before, fixture.engine.scrubToLocation(GeoLocation(Double.NaN, 0.0)))

        val noGeotags = Fixture(
            listOf(
                photo("x", takenAt = "2026-01-01T00:00:00Z", location = GeoLocation(95.0, 0.0)),
                photo("y", takenAt = "2026-01-02T00:00:00Z"),
            ),
            selected = "x",
        )
        val snapshot = noGeotags.state
        assertSame(snapshot, noGeotags.engine.scrubToLocation(GeoLocation(48.8566, 2.3522)))
        assertNull(snapshot.timeline.entries.first().location)
        assertNull(snapshot.timeline.selectedLocation)
    }

    @Test
    fun timeline_scrubToLocationWorksForUndatedGeotaggedPhoto() {
        val paris = GeoLocation(48.8566, 2.3522, label = "Paris")
        val london = GeoLocation(51.5074, -0.1278, label = "London")
        val fixture = Fixture(
            photos = listOf(
                photo("dated", takenAt = "2026-01-10T12:00:00Z", location = paris),
                photo("undated", takenAt = null, location = london),
            ),
            selected = "dated",
        )
        val result = fixture.engine.scrubToLocation(london)
        assertEquals("undated", result.selectedPhotoId)
        assertEquals("undated", fixture.photoChanges.last())
        assertEquals(london, result.timeline.locationQuery)
        assertEquals(0f, result.timeline.locationDistanceMeters!!, 1e-3f)
        assertEquals(london, result.timeline.selectedLocation)
        assertNull(result.timeline.scrubTargetMillis)
        assertNull(result.timeline.selectedDateMillis)
        assertEquals(0f, result.timeline.scrubProgress, 0f)

        val onlyUndated = Fixture(listOf(photo("u", location = london)), selected = "u")
        val picked = onlyUndated.engine.scrubToLocation(london)
        assertEquals("u", picked.selectedPhotoId)
        assertEquals(london, picked.timeline.selectedLocation)
        assertEquals(london, picked.timeline.locationQuery)
        assertNull(picked.timeline.startMillis)
    }

    @Test
    fun timeline_scrubToMonthSelectsEarliestPhotoInMonth() {
        val fixture = timelineFixture()
        val march = fixture.engine.scrubToMonth("2026-03")
        assertEquals("c", march.selectedPhotoId)
        assertEquals(instant("2026-03-20T12:00:00Z"), march.timeline.scrubTargetMillis)
        assertEquals("2026-03", march.timeline.selectedMonthKey)
        assertNull(march.timeline.locationQuery)

        val december = fixture.engine.scrubToMonth("2025-12")
        assertEquals("f", december.selectedPhotoId)
        assertEquals(0f, december.timeline.scrubProgress, 0f)
        assertEquals("2025-12", december.timeline.selectedMonthKey)

        val before = fixture.state
        assertSame(before, fixture.engine.scrubToMonth("2026-04"))
        assertSame(before, fixture.engine.scrubToMonth(""))
    }

    @Test
    fun timeline_singleDatedPhotoHasCollapsedRange() {
        val date = instant("2026-05-05T00:00:00Z")
        val fixture = Fixture(
            photos = listOf(
                photo("x", takenAt = "2026-05-05T00:00:00Z"),
                photo("y"),
            ),
            selected = "x",
        )
        val timeline = fixture.state.timeline
        assertEquals(listOf("x", "y"), timeline.entries.map { it.photoId })
        assertEquals(date, timeline.startMillis)
        assertEquals(date, timeline.endMillis)
        assertEquals(1, timeline.buckets.size)
        assertEquals("2026-05", timeline.buckets.single().monthKey)
        assertEquals(listOf("x"), timeline.buckets.single().photoIds)
        assertEquals(0f, timeline.scrubProgress, 0f)
        assertEquals(date, timeline.scrubTargetMillis)

        val scrubbed = fixture.engine.scrubTimeline(0.7f)
        assertEquals("x", scrubbed.selectedPhotoId)
        assertEquals(0.7f, scrubbed.timeline.scrubProgress, 0f)
        assertEquals(date, scrubbed.timeline.scrubTargetMillis)
        assertTrue(fixture.photoChanges.isEmpty())

        val byDate = fixture.engine.scrubToDate(date + 5000L)
        assertEquals(date, byDate.timeline.scrubTargetMillis)
        assertEquals(0f, byDate.timeline.scrubProgress, 0f)
        assertEquals("x", byDate.selectedPhotoId)

        val byMonth = fixture.engine.scrubToMonth("2026-05")
        assertEquals("x", byMonth.selectedPhotoId)
        assertEquals(0f, byMonth.timeline.scrubProgress, 0f)
    }

    @Test
    fun timeline_withoutDatedPhotosOnlySortsEntries() {
        val fixture = Fixture(
            photos = listOf(
                photo("zebra", takenAt = null),
                photo("alpha", takenAt = null, location = GeoLocation(10.0, 20.0)),
            ),
            selected = "zebra",
        )
        val timeline = fixture.state.timeline
        assertEquals(listOf("alpha", "zebra"), timeline.entries.map { it.photoId })
        assertEquals(0, timeline.datedCount)
        assertTrue(timeline.buckets.isEmpty())
        assertNull(timeline.startMillis)
        assertNull(timeline.endMillis)
        assertFalse(timeline.hasDateRange)
        assertEquals(0f, timeline.scrubProgress, 0f)
        assertNull(timeline.scrubTargetMillis)
        assertNull(timeline.selectedDateMillis)
        assertNull(timeline.selectedMonthKey)
        assertNull(timeline.selectedLocation)
        assertEquals(GeoLocation(10.0, 20.0), timeline.entries.first().location)

        val before = fixture.state
        assertSame(before, fixture.engine.scrubTimeline(0.4f))
        assertSame(before, fixture.engine.scrubToDate(instant("2026-01-01T00:00:00Z")))
        assertSame(before, fixture.engine.scrubToMonth("2026-01"))
        val located = fixture.engine.scrubToLocation(GeoLocation(10.0, 20.0))
        assertEquals("alpha", located.selectedPhotoId)
        assertEquals(GeoLocation(10.0, 20.0), located.timeline.selectedLocation)
        assertNull(located.timeline.startMillis)
    }

    @Test
    fun timeline_selectionNavigationSnapsProgressAndScrubDoesNotMoveViewport() {
        val fixture = timelineFixture()
        val start = instant("2025-12-31T23:00:00Z")
        val end = instant("2026-03-25T12:00:00Z")
        fixture.engine.selectPhoto("f")
        val moved = fixture.engine.nextPhoto()
        // Navigation follows library order (c, e, a, f, b, d), so f is followed by b.
        assertEquals("b", moved.selectedPhotoId)
        val bProgress = ((instant("2026-02-14T12:00:00Z") - start).toDouble() / (end - start).toDouble()).toFloat()
        assertEquals(bProgress, moved.timeline.scrubProgress, 1e-6f)
        assertEquals(instant("2026-02-14T12:00:00Z"), moved.timeline.scrubTargetMillis)

        // Scrub onto the already selected photo: timeline updates, viewport stays put.
        val withViewport = singlePhotoFixture(photo("solo", takenAt = "2026-05-05T00:00:00Z"))
        withViewport.engine.setViewportZoom(3f, 600f, 400f)
        val zoomBefore = withViewport.state.viewport
        val scrubbedSame = withViewport.engine.scrubTimeline(0.4f)
        assertEquals("solo", scrubbedSame.selectedPhotoId)
        assertEquals(0.4f, scrubbedSame.timeline.scrubProgress, 0f)
        assertEquals(zoomBefore.zoom, scrubbedSame.viewport.zoom, 0f)
        assertEquals(zoomBefore.panXPx, scrubbedSame.viewport.panXPx, 0f)
        assertEquals(zoomBefore.panYPx, scrubbedSame.viewport.panYPx, 0f)
    }

    // ── Slideshow & ambient crossfade ───────────────────────────────────────

    @Test
    fun ambientCrossfade_blendsChannelsIntensitiesAndClamps() {
        val start = AmbientCrossfadeState.at(
            fromColorArgb = 0xFF000000.toInt(),
            fromIntensity = 0.5f,
            toColorArgb = 0xFFFFFFFF.toInt(),
            toIntensity = 1.5f,
            progress = 0f,
        )
        assertEquals(0f, start.progress, 0f)
        assertEquals(0xFF000000.toInt(), start.currentColorArgb)
        assertEquals(0.5f, start.currentIntensity, 1e-6f)
        assertFalse(start.isComplete)

        val mid = AmbientCrossfadeState.at(
            fromColorArgb = 0xFF000000.toInt(),
            fromIntensity = 0.5f,
            toColorArgb = 0xFFFFFFFF.toInt(),
            toIntensity = 1.5f,
            progress = 0.5f,
        )
        assertEquals(0xFF808080.toInt(), mid.currentColorArgb)
        assertEquals(1.0f, mid.currentIntensity, 1e-6f)
        assertFalse(mid.isComplete)

        val end = AmbientCrossfadeState.at(
            fromColorArgb = 0xFF000000.toInt(),
            fromIntensity = 0.5f,
            toColorArgb = 0xFFFFFFFF.toInt(),
            toIntensity = 1.5f,
            progress = 3f,
        )
        assertEquals(1f, end.progress, 0f)
        assertEquals(0xFFFFFFFF.toInt(), end.currentColorArgb)
        assertEquals(1.5f, end.currentIntensity, 1e-6f)
        assertTrue(end.isComplete)

        val alphaBlend = AmbientCrossfadeState.at(
            fromColorArgb = 0x40102030,
            fromIntensity = 1f,
            toColorArgb = 0xC0F0E0D0.toInt(),
            toIntensity = 1f,
            progress = 0.5f,
        )
        assertEquals(0x80808080.toInt(), alphaBlend.currentColorArgb)

        val negative = AmbientCrossfadeState.at(0xFF111111.toInt(), 1f, 0xFF222222.toInt(), 1f, -1f)
        assertEquals(0f, negative.progress, 0f)
        assertEquals(0xFF111111.toInt(), negative.currentColorArgb)

        val sanitized = AmbientCrossfadeState.at(
            fromColorArgb = 0xFF101010.toInt(),
            fromIntensity = 99f,
            toColorArgb = 0xFF202020.toInt(),
            toIntensity = Float.NaN,
            progress = Float.NaN,
        )
        assertEquals(0f, sanitized.progress, 0f)
        assertEquals(2f, sanitized.fromIntensity, 0f)
        assertEquals(1f, sanitized.toIntensity, 0f)
        assertEquals(0f, AmbientCrossfadeState.at(0, -3f, 0, 2f, 1f).fromIntensity, 0f)
        assertEquals(2f, AmbientCrossfadeState.at(0, 5f, 0, 2f, 1f).toIntensity, 0f)

        val settled = AmbientCrossfadeState.settled(0xFF123456.toInt(), 0.8f)
        assertTrue(settled.isComplete)
        assertEquals(0xFF123456.toInt(), settled.currentColorArgb)
        assertEquals(0.8f, settled.currentIntensity, 1e-6f)
    }

    @Test
    fun slideshow_startSettlesAmbientAndRequiresTwoPhotos() {
        val single = Fixture(listOf(photo("only")))
        val before = single.state
        assertSame(before, single.engine.startSlideshow())
        assertFalse(single.state.slideshow.isPlaying)

        val empty = Fixture(emptyList())
        val beforeEmpty = empty.state
        assertSame(beforeEmpty, empty.engine.startSlideshow())

        val fixture = slideshowFixture()
        val started = fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        assertTrue(started.slideshow.isPlaying)
        assertEquals(4f, started.slideshow.intervalSeconds, 0f)
        assertEquals(1f, started.slideshow.transitionSeconds, 0f)
        assertEquals(0f, started.slideshow.elapsedSeconds, 0f)
        assertEquals(0f, started.slideshow.transitionProgress, 0f)
        assertEquals(0, started.slideshow.autoAdvanceCount)
        assertTrue(started.slideshow.loop)
        assertEquals(colorA, started.ambient.currentColorArgb)
        assertEquals(1f, started.ambient.currentIntensity, 0f)
        assertTrue(started.ambient.isComplete)
        assertEquals("A", started.selectedPhotoId)

        // Starting again without args keeps the configured interval/transition.
        fixture.engine.advance(1.5f)
        val restarted = fixture.engine.startSlideshow()
        assertTrue(restarted.slideshow.isPlaying)
        assertEquals(4f, restarted.slideshow.intervalSeconds, 0f)
        assertEquals(1f, restarted.slideshow.transitionSeconds, 0f)
        assertEquals(0f, restarted.slideshow.elapsedSeconds, 0f)
        assertEquals(0f, restarted.slideshow.transitionProgress, 0f)
    }

    @Test
    fun slideshow_autoAdvancesAtIntervalWithAmbientCrossfade() {
        val fixture = slideshowFixture()
        fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        assertEquals(1, fixture.state.revision)

        val half = fixture.engine.advance(0.5f)
        assertEquals("A", half.selectedPhotoId)
        assertEquals(0.5f, half.slideshow.elapsedSeconds, 1e-4f)
        assertEquals(0.5f, half.slideshow.transitionProgress, 1e-4f)
        assertTrue(half.slideshow.isTransitioning)
        assertEquals(colorA, half.ambient.currentColorArgb)
        assertEquals(0, half.slideshow.autoAdvanceCount)
        assertTrue(fixture.photoChanges.isEmpty())

        val done = fixture.engine.advance(1.0f)
        assertEquals("A", done.selectedPhotoId)
        assertEquals(1.5f, done.slideshow.elapsedSeconds, 1e-4f)
        assertEquals(1f, done.slideshow.transitionProgress, 1e-4f)
        assertFalse(done.slideshow.isTransitioning)
        assertEquals(colorA, done.ambient.currentColorArgb)

        val held = fixture.engine.advance(2.4f)
        assertEquals("A", held.selectedPhotoId)
        assertEquals(3.9f, held.slideshow.elapsedSeconds, 1e-4f)
        assertTrue(held.slideshow.isPlaying)

        val switched = fixture.engine.advance(0.2f)
        assertEquals("B", switched.selectedPhotoId)
        assertEquals(1, switched.selectedIndex)
        assertEquals(1, switched.slideshow.autoAdvanceCount)
        assertEquals(0.1f, switched.slideshow.elapsedSeconds, 1e-3f)
        assertEquals(0.1f, switched.slideshow.transitionProgress, 1e-3f)
        assertTrue(switched.slideshow.isPlaying)
        assertEquals(listOf("B"), fixture.photoChanges)
        assertEquals(colorA, switched.ambient.fromColorArgb)
        assertEquals(colorB, switched.ambient.toColorArgb)
        assertEquals(0.1f, switched.ambient.progress, 1e-3f)
        val expectedAtSwitch = AmbientCrossfadeState.at(colorA, 1f, colorB, 0.5f, 0.1f)
        assertEquals(expectedAtSwitch.currentColorArgb, switched.ambient.currentColorArgb)
        assertEquals(expectedAtSwitch.currentIntensity, switched.ambient.currentIntensity, 1e-4f)
        // Viewport/timeline reset for the new slide.
        assertEquals(1f, switched.viewport.zoom, 0f)
        assertEquals("B", switched.timeline.selectedPhotoId)

        val fadedIn = fixture.engine.advance(0.9f)
        assertEquals("B", fadedIn.selectedPhotoId)
        assertEquals(1.0f, fadedIn.slideshow.elapsedSeconds, 1e-3f)
        assertEquals(1f, fadedIn.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorB, fadedIn.ambient.currentColorArgb)
        assertEquals(0.5f, fadedIn.ambient.currentIntensity, 1e-3f)

        fixture.engine.advance(2.9f)
        assertEquals("B", fixture.state.selectedPhotoId)
        assertEquals(3.9f, fixture.state.slideshow.elapsedSeconds, 1e-3f)

        val toC = fixture.engine.advance(0.11f)
        assertEquals("C", toC.selectedPhotoId)
        assertEquals(2, toC.slideshow.autoAdvanceCount)
        assertEquals(2, toC.selectedIndex)
        assertTrue(toC.slideshow.elapsedSeconds in 0.005f..0.02f)
        assertEquals(toC.slideshow.elapsedSeconds, toC.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorB, toC.ambient.fromColorArgb)
        assertEquals(colorC, toC.ambient.toColorArgb)
        val expectedToC = AmbientCrossfadeState.at(colorB, 0.5f, colorC, 2f, toC.slideshow.transitionProgress)
        assertEquals(expectedToC.currentColorArgb, toC.ambient.currentColorArgb)
        assertEquals(expectedToC.currentIntensity, toC.ambient.currentIntensity, 1e-3f)

        val cFaded = fixture.engine.advance(1.0f)
        assertEquals("C", cFaded.selectedPhotoId)
        assertEquals(colorC, cFaded.ambient.currentColorArgb)
        assertEquals(2f, cFaded.ambient.currentIntensity, 1e-3f)
        assertEquals(1f, cFaded.slideshow.transitionProgress, 1e-4f)

        val wrapped = fixture.engine.advance(3.1f)
        assertEquals("A", wrapped.selectedPhotoId)
        assertEquals(0, wrapped.selectedIndex)
        assertEquals(3, wrapped.slideshow.autoAdvanceCount)
        assertEquals(colorC, wrapped.ambient.fromColorArgb)
        assertEquals(colorA, wrapped.ambient.toColorArgb)
        assertEquals(wrapped.slideshow.transitionProgress, wrapped.ambient.progress, 1e-4f)
        assertTrue(wrapped.slideshow.isPlaying)
    }

    @Test
    fun slideshow_largeDeltaCrossesMultipleIntervalsAndCarriesRemainder() {
        val fixture = slideshowFixture()
        fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        val jumped = fixture.engine.advance(9.5f)
        // 9.5s = two full intervals -> index 2 ("C"), remainder 1.5s completes the fade.
        assertEquals("C", jumped.selectedPhotoId)
        assertEquals(2, jumped.selectedIndex)
        assertEquals(2, jumped.slideshow.autoAdvanceCount)
        assertEquals(1.5f, jumped.slideshow.elapsedSeconds, 1e-3f)
        assertEquals(1f, jumped.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorC, jumped.ambient.currentColorArgb)
        assertEquals(2f, jumped.ambient.currentIntensity, 1e-3f)
        assertEquals(1, fixture.photoChanges.size)
        assertEquals(listOf("C"), fixture.photoChanges)

        val nextTick = fixture.engine.advance(2.6f)
        assertEquals("A", nextTick.selectedPhotoId)
        assertEquals(3, nextTick.slideshow.autoAdvanceCount)
        assertEquals(0.1f, nextTick.slideshow.elapsedSeconds, 1e-3f)
        assertEquals(0.1f, nextTick.slideshow.transitionProgress, 1e-3f)
        assertEquals(colorC, nextTick.ambient.fromColorArgb)
        assertEquals(colorA, nextTick.ambient.toColorArgb)

        // A delta spanning exactly one full cycle returns to the same photo.
        val fresh = slideshowFixture()
        fresh.engine.startSlideshow(intervalSeconds = 2f, transitionSeconds = 0.5f)
        val cycle = fresh.engine.advance(6f)
        assertEquals("A", cycle.selectedPhotoId)
        assertEquals(3, cycle.slideshow.autoAdvanceCount)
        assertTrue(cycle.slideshow.isPlaying)
        assertEquals(0f, cycle.slideshow.elapsedSeconds, 1e-3f)
        assertTrue(fresh.photoChanges.isEmpty())
    }

    @Test
    fun slideshow_loopDisabledStopsAtLastPhotoAndSettlesAmbient() {
        val fixture = slideshowFixture()
        fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        fixture.engine.setSlideshowLoop(false)
        assertFalse(fixture.state.slideshow.loop)

        val toB = fixture.engine.advance(4f)
        assertEquals("B", toB.selectedPhotoId)
        assertTrue(toB.slideshow.isPlaying)
        assertEquals(1, toB.slideshow.autoAdvanceCount)
        assertEquals(0f, toB.slideshow.elapsedSeconds, 1e-4f)
        assertEquals(0f, toB.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorA, toB.ambient.currentColorArgb)

        val bFaded = fixture.engine.advance(3.5f)
        assertEquals("B", bFaded.selectedPhotoId)
        assertEquals(1f, bFaded.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorB, bFaded.ambient.currentColorArgb)

        val toC = fixture.engine.advance(0.5f)
        assertEquals("C", toC.selectedPhotoId)
        assertTrue(toC.slideshow.isPlaying)
        assertEquals(2, toC.slideshow.autoAdvanceCount)
        assertEquals(0f, toC.slideshow.elapsedSeconds, 1e-4f)
        assertEquals(0f, toC.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorB, toC.ambient.fromColorArgb)
        assertEquals(colorC, toC.ambient.toColorArgb)

        val cFading = fixture.engine.advance(0.6f)
        assertEquals(0.6f, cFading.slideshow.transitionProgress, 1e-4f)
        assertEquals("C", cFading.selectedPhotoId)

        val stopped = fixture.engine.advance(3.5f)
        assertEquals("C", stopped.selectedPhotoId)
        assertFalse(stopped.slideshow.isPlaying)
        assertEquals(4f, stopped.slideshow.elapsedSeconds, 1e-3f)
        assertEquals(1f, stopped.slideshow.transitionProgress, 1e-4f)
        assertEquals(2, stopped.slideshow.autoAdvanceCount)
        assertEquals(colorC, stopped.ambient.currentColorArgb)
        assertEquals(2f, stopped.ambient.currentIntensity, 1e-3f)
        assertEquals(listOf("B", "C"), fixture.photoChanges)

        val afterStop = fixture.engine.advance(5f)
        assertSame(stopped, afterStop)
    }

    @Test
    fun slideshow_loopDisabledLargeJumpStopsOnLastPhoto() {
        val fixture = slideshowFixture()
        fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        fixture.engine.setSlideshowLoop(false)
        val jumped = fixture.engine.advance(12.5f)
        // Three intervals elapsed from A: only two advances are possible before C.
        assertEquals("C", jumped.selectedPhotoId)
        assertEquals(2, jumped.selectedPhotoId?.let { jumped.selectedIndex })
        assertFalse(jumped.slideshow.isPlaying)
        assertEquals(2, jumped.slideshow.autoAdvanceCount)
        assertEquals(4f, jumped.slideshow.elapsedSeconds, 1e-3f)
        assertEquals(1f, jumped.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorC, jumped.ambient.currentColorArgb)
        assertEquals(2f, jumped.ambient.currentIntensity, 1e-3f)
        assertEquals(listOf("C"), fixture.photoChanges)
        assertTrue(fixture.engine.advance(1f).let { it === jumped })
    }

    @Test
    fun slideshow_zeroTransitionSnapsCrossfadeImmediately() {
        val fixture = slideshowFixture()
        val started = fixture.engine.startSlideshow(intervalSeconds = 2f, transitionSeconds = 0f)
        assertEquals(0f, started.slideshow.transitionSeconds, 0f)
        val advanced = fixture.engine.advance(2f)
        assertEquals("B", advanced.selectedPhotoId)
        assertEquals(0f, advanced.slideshow.elapsedSeconds, 1e-4f)
        assertEquals(1f, advanced.slideshow.transitionProgress, 0f)
        assertEquals(colorB, advanced.ambient.currentColorArgb)
        assertEquals(0.5f, advanced.ambient.currentIntensity, 1e-4f)
        assertEquals(1f, advanced.ambient.progress, 0f)
    }

    @Test
    fun slideshow_intervalAndTransitionSettersSanitizeInputs() {
        val fixture = slideshowFixture()
        val initial = fixture.state
        assertSame(initial, fixture.engine.setSlideshowInterval(Float.NaN))
        assertSame(initial, fixture.engine.setSlideshowInterval(Float.POSITIVE_INFINITY))
        assertSame(initial, fixture.engine.setSlideshowTransition(Float.NaN))
        assertSame(initial, fixture.engine.setSlideshowTransition(Float.NEGATIVE_INFINITY))

        val tiny = fixture.engine.setSlideshowInterval(0.2f)
        assertEquals(1f, tiny.slideshow.intervalSeconds, 0f)
        assertEquals(1f, tiny.slideshow.transitionSeconds, 0f)

        val huge = fixture.engine.setSlideshowInterval(5000f)
        assertEquals(120f, huge.slideshow.intervalSeconds, 0f)
        assertEquals(1f, huge.slideshow.transitionSeconds, 0f)

        val longFade = fixture.engine.setSlideshowTransition(500f)
        assertEquals(120f, longFade.slideshow.transitionSeconds, 0f)
        val negative = fixture.engine.setSlideshowTransition(-4f)
        assertEquals(0f, negative.slideshow.transitionSeconds, 0f)

        val started = fixture.engine.startSlideshow(intervalSeconds = 0.2f, transitionSeconds = 999f)
        assertEquals(1f, started.slideshow.intervalSeconds, 0f)
        assertEquals(1f, started.slideshow.transitionSeconds, 0f)
        val started2 = fixture.engine.startSlideshow(intervalSeconds = 10f, transitionSeconds = -3f)
        assertEquals(10f, started2.slideshow.intervalSeconds, 0f)
        assertEquals(0f, started2.slideshow.transitionSeconds, 0f)

        val loopOff = fixture.engine.setSlideshowLoop(false)
        assertFalse(loopOff.slideshow.loop)
        assertSame(loopOff, fixture.engine.setSlideshowLoop(false))
    }

    @Test
    fun slideshow_stopPausesAutoAdvanceAndLetsAmbientFinish() {
        val fixture = slideshowFixture(ambientSeconds = 1f)
        fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        val fading = fixture.engine.advance(4.1f)
        assertEquals("B", fading.selectedPhotoId)
        assertEquals(0.1f, fading.ambient.progress, 1e-3f)
        val midColor = fading.ambient.currentColorArgb
        val midIntensity = fading.ambient.currentIntensity
        assertTrue(midColor != colorB)

        val stopped = fixture.engine.stopSlideshow()
        assertFalse(stopped.slideshow.isPlaying)
        assertEquals(0f, stopped.slideshow.elapsedSeconds, 0f)
        assertEquals(0f, stopped.slideshow.transitionProgress, 0f)
        assertEquals(midColor, stopped.ambient.fromColorArgb)
        assertEquals(colorB, stopped.ambient.toColorArgb)
        assertEquals(0f, stopped.ambient.progress, 0f)
        assertEquals(midColor, stopped.ambient.currentColorArgb)
        assertEquals(midIntensity, stopped.ambient.currentIntensity, 1e-4f)
        assertEquals("B", stopped.selectedPhotoId)

        val paused = fixture.engine.advance(0.5f)
        assertEquals("B", paused.selectedPhotoId)
        assertFalse(paused.slideshow.isPlaying)
        assertEquals(0f, paused.slideshow.elapsedSeconds, 0f)
        assertEquals(0.5f, paused.ambient.progress, 1e-4f)
        assertEquals(
            AmbientCrossfadeState.at(midColor, midIntensity, colorB, 0.5f, 0.5f).currentColorArgb,
            paused.ambient.currentColorArgb,
        )

        val settled = fixture.engine.advance(0.75f)
        assertEquals("B", settled.selectedPhotoId)
        assertEquals(1f, settled.ambient.progress, 0f)
        assertEquals(colorB, settled.ambient.currentColorArgb)
        assertEquals(0.5f, settled.ambient.currentIntensity, 1e-4f)
        assertTrue(settled.ambient.isComplete)

        val still = fixture.engine.advance(10f)
        assertSame(settled, still)
        assertEquals(listOf("B"), fixture.photoChanges)

        // Stopping when not playing is a no-op.
        assertSame(still, fixture.engine.stopSlideshow())
        // Toggle restarts playback.
        val restarted = fixture.engine.toggleSlideshow()
        assertTrue(restarted.slideshow.isPlaying)
        val toggledOff = fixture.engine.toggleSlideshow()
        assertFalse(toggledOff.slideshow.isPlaying)
    }

    @Test
    fun slideshow_manualNextKeepsPlayingAndRestartsSlideTimer() {
        val fixture = slideshowFixture()
        fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        fixture.engine.advance(2.5f)
        assertEquals(2.5f, fixture.state.slideshow.elapsedSeconds, 1e-3f)

        val next = fixture.engine.nextPhoto()
        assertEquals("B", next.selectedPhotoId)
        assertTrue(next.slideshow.isPlaying)
        assertEquals(0f, next.slideshow.elapsedSeconds, 0f)
        assertEquals(0f, next.slideshow.transitionProgress, 0f)
        assertEquals(colorA, next.ambient.fromColorArgb)
        assertEquals(colorB, next.ambient.toColorArgb)
        assertEquals(0f, next.ambient.progress, 0f)

        val resumed = fixture.engine.advance(0.25f)
        assertEquals("B", resumed.selectedPhotoId)
        assertEquals(0.25f, resumed.slideshow.transitionProgress, 1e-4f)
        assertEquals(colorB, resumed.ambient.progress.let { if (it > 0.2f) colorB else colorB })
        val expectedAmbient = AmbientCrossfadeState.at(colorA, 1f, colorB, 0.5f, 0.25f)
        assertEquals(expectedAmbient.currentColorArgb, resumed.ambient.currentColorArgb)
    }

    @Test
    fun slideshow_favoritesOnlyPlaysOnlyFavoritePhotos() {
        val fixture = Fixture(
            photos = listOf(
                photo("A", color = colorA),
                photo("B", color = colorB),
                photo("C", color = colorC),
                photo("D", color = 0xFF102020.toInt(), intensity = 1.5f),
            ),
            selected = "A",
        )
        fixture.engine.addFavorite("B")
        fixture.engine.addFavorite("D")
        val filtered = fixture.engine.setFavoritesOnly(true)
        assertTrue(filtered.favoritesOnly)
        // "A" is hidden by the filter, so selection falls to the first favorite.
        assertEquals("B", filtered.selectedPhotoId)
        assertEquals(0, filtered.selectedIndex)
        assertEquals("B", fixture.photoChanges.last())

        fixture.engine.startSlideshow(intervalSeconds = 2f, transitionSeconds = 0.5f)
        val toD = fixture.engine.advance(2f)
        assertEquals("D", toD.selectedPhotoId)
        assertEquals(1, toD.selectedIndex)
        val toB = fixture.engine.advance(2f)
        assertEquals("B", toB.selectedPhotoId)
        assertEquals(0, toB.selectedIndex)

        // Hiding a non-selected favorite while playing shrinks the loop to one photo,
        // which stops auto-advance.
        fixture.engine.removeFavorite("D")
        assertFalse(fixture.state.slideshow.isPlaying)
        assertEquals("B", fixture.state.selectedPhotoId)
        val after = fixture.engine.advance(5f)
        assertEquals("B", after.selectedPhotoId)
        assertSame(after, fixture.engine.advance(1f))
    }

    // ── Manual ambient crossfade ────────────────────────────────────────────

    @Test
    fun ambient_manualSelectionStartsCrossfadeAndAdvanceCompletesIt() {
        val fixture = slideshowFixture(ambientSeconds = 1f)
        assertEquals(colorA, fixture.state.ambient.currentColorArgb)
        assertTrue(fixture.state.ambient.isComplete)

        val selected = fixture.engine.selectPhoto("B")
        assertEquals("B", selected.selectedPhotoId)
        assertEquals(colorA, selected.ambient.fromColorArgb)
        assertEquals(colorB, selected.ambient.toColorArgb)
        assertEquals(0f, selected.ambient.progress, 0f)
        assertEquals(colorA, selected.ambient.currentColorArgb)
        assertEquals(1f, selected.ambient.fromIntensity, 0f)
        assertEquals(0.5f, selected.ambient.toIntensity, 0f)
        assertFalse(selected.ambient.isComplete)
        assertFalse(selected.slideshow.isPlaying)

        val halfway = fixture.engine.advance(0.5f)
        assertEquals("B", halfway.selectedPhotoId)
        assertEquals(0f, halfway.slideshow.elapsedSeconds, 0f)
        assertEquals(0f, halfway.slideshow.transitionProgress, 0f)
        assertEquals(0.5f, halfway.ambient.progress, 1e-4f)
        val expected = AmbientCrossfadeState.at(colorA, 1f, colorB, 0.5f, 0.5f)
        assertEquals(expected.currentColorArgb, halfway.ambient.currentColorArgb)
        assertEquals(0.75f, halfway.ambient.currentIntensity, 1e-4f)
        assertEquals(listOf("B"), fixture.photoChanges)

        val done = fixture.engine.advance(0.75f)
        assertEquals(1f, done.ambient.progress, 0f)
        assertEquals(colorB, done.ambient.currentColorArgb)
        assertEquals(0.5f, done.ambient.currentIntensity, 1e-4f)
        assertTrue(done.ambient.isComplete)
        assertSame(done, fixture.engine.advance(1f))
        assertEquals(listOf("B"), fixture.photoChanges)
    }

    @Test
    fun ambient_newSelectionMidFadeStartsFromCurrentBlendedColor() {
        val fixture = slideshowFixture(ambientSeconds = 1f)
        fixture.engine.selectPhoto("B")
        val quarter = fixture.engine.advance(0.25f)
        val midColor = quarter.ambient.currentColorArgb
        val midIntensity = quarter.ambient.currentIntensity
        assertTrue(midColor != colorA && midColor != colorB)
        assertEquals(0.875f, midIntensity, 1e-4f)

        val redirect = fixture.engine.selectPhoto("C")
        assertEquals(colorC, redirect.ambient.toColorArgb)
        assertEquals(midColor, redirect.ambient.fromColorArgb)
        assertEquals(midIntensity, redirect.ambient.fromIntensity, 1e-4f)
        assertEquals(0f, redirect.ambient.progress, 0f)
        assertEquals(midColor, redirect.ambient.currentColorArgb)

        val half = fixture.engine.advance(0.5f)
        val expected = AmbientCrossfadeState.at(midColor, midIntensity, colorC, 2f, 0.5f)
        assertEquals(0.5f, half.ambient.progress, 1e-4f)
        assertEquals(expected.currentColorArgb, half.ambient.currentColorArgb)
        assertEquals(expected.currentIntensity, half.ambient.currentIntensity, 1e-4f)
        assertEquals(listOf("B", "C"), fixture.photoChanges)
    }

    @Test
    fun ambient_transitionDurationIsConfigurableAndSanitized() {
        val fixture = slideshowFixture(ambientSeconds = 0f)
        assertEquals(
            SpatialPhotoGalleryEngine.MIN_AMBIENT_TRANSITION_SECONDS,
            fixture.engine.ambientTransitionSeconds,
            0f,
        )
        val fastFade = fixture.engine.selectPhoto("B")
            .let { fixture.engine.advance(SpatialPhotoGalleryEngine.MIN_AMBIENT_TRANSITION_SECONDS) }
        assertEquals(1f, fastFade.ambient.progress, 0f)
        assertEquals(colorB, fastFade.ambient.currentColorArgb)

        val before = fixture.state
        fixture.engine.setAmbientTransitionSeconds(2f)
        assertSame(before, fixture.engine.current)
        assertEquals(2f, fixture.engine.ambientTransitionSeconds, 0f)
        fixture.engine.setAmbientTransitionSeconds(1000f)
        assertEquals(SpatialPhotoGalleryEngine.MAX_AMBIENT_TRANSITION_SECONDS, fixture.engine.ambientTransitionSeconds, 0f)
        fixture.engine.setAmbientTransitionSeconds(Float.NaN)
        assertEquals(SpatialPhotoGalleryEngine.MAX_AMBIENT_TRANSITION_SECONDS, fixture.engine.ambientTransitionSeconds, 0f)

        fixture.engine.setAmbientTransitionSeconds(2f)
        fixture.engine.selectPhoto("C")
        val halfway = fixture.engine.advance(1f)
        assertEquals(0.5f, halfway.ambient.progress, 1e-4f)
        assertEquals(
            AmbientCrossfadeState.at(colorB, 0.5f, colorC, 2f, 0.5f).currentColorArgb,
            halfway.ambient.currentColorArgb,
        )
    }

    @Test
    fun advance_ignoresInvalidDeltas() {
        val fixture = slideshowFixture()
        fixture.engine.startSlideshow(intervalSeconds = 2f, transitionSeconds = 0.5f)
        val before = fixture.state
        assertSame(before, fixture.engine.advance(0f))
        assertSame(before, fixture.engine.advance(-1f))
        assertSame(before, fixture.engine.advance(Float.NaN))
        assertSame(before, fixture.engine.advance(Float.POSITIVE_INFINITY))
        assertSame(before, fixture.engine.advance(Float.NEGATIVE_INFINITY))
        assertEquals(0f, fixture.state.slideshow.elapsedSeconds, 0f)
    }

    // ── Favorites collection ────────────────────────────────────────────────

    @Test
    fun favorites_toggleAddRemoveAndClearEmitCallbacks() {
        val fixture = Fixture(
            photos = listOf(photo("A"), photo("B"), photo("C"), photo("D")),
            selected = "A",
        )
        assertTrue(fixture.state.favorites.isEmpty())
        assertEquals(0, fixture.state.favoriteCount)
        assertFalse(fixture.engine.isFavorite("A"))

        val addedA = fixture.engine.addFavorite("A")
        assertEquals(setOf("A"), addedA.favorites)
        assertEquals(listOf("A" to true), fixture.favoriteChanges)
        assertEquals(1, addedA.favoriteCount)

        val beforeDup = fixture.state
        assertSame(beforeDup, fixture.engine.addFavorite("A"))
        assertEquals(1, fixture.favoriteChanges.size)
        assertSame(beforeDup, fixture.engine.addFavorite("missing"))

        val addedB = fixture.engine.toggleFavorite("B")
        assertEquals(linkedSetOf("A", "B"), addedB.favorites)
        assertEquals(listOf("A", "B"), addedB.favoritePhotos.map { it.id })
        assertEquals(listOf("A" to true, "B" to true), fixture.favoriteChanges)

        val removedA = fixture.engine.toggleFavorite("A")
        assertEquals(setOf("B"), removedA.favorites)
        assertEquals("A" to false, fixture.favoriteChanges.last())
        assertFalse(fixture.engine.isFavorite("A"))
        assertTrue(fixture.engine.isFavorite("B"))

        val removedB = fixture.engine.removeFavorite("B")
        assertTrue(removedB.favorites.isEmpty())
        assertEquals("B" to false, fixture.favoriteChanges.last())
        val beforeRemoveAgain = fixture.state
        assertSame(beforeRemoveAgain, fixture.engine.removeFavorite("B"))
        assertSame(beforeRemoveAgain, fixture.engine.clearFavorites())
        assertSame(beforeRemoveAgain, fixture.engine.toggleFavorite("unknown"))
        assertSame(beforeRemoveAgain, fixture.engine.addFavorite(""))
        assertEquals(4, fixture.favoriteChanges.size)

        fixture.engine.addFavorite("D")
        fixture.engine.addFavorite("B")
        assertEquals(listOf("B", "D"), fixture.engine.favoritePhotos().map { it.id })
        assertEquals(listOf("B", "D"), fixture.state.favoritePhotos.map { it.id })

        val cleared = fixture.engine.clearFavorites()
        assertTrue(cleared.favorites.isEmpty())
        assertEquals(setOf("D", "B"), fixture.favoriteChanges.takeLast(2).map { it.first }.toSet())
        assertTrue(fixture.favoriteChanges.takeLast(2).all { !it.second })
    }

    @Test
    fun favorites_favoritesOnlyFiltersWallTimelineAndSelection() {
        val fixture = Fixture(
            photos = listOf(
                photo("A", takenAt = "2026-01-01T00:00:00Z"),
                photo("B", takenAt = "2026-02-01T00:00:00Z"),
                photo("C", takenAt = "2026-03-01T00:00:00Z"),
                photo("D", takenAt = "2026-04-01T00:00:00Z"),
            ),
            selected = "A",
        )
        assertEquals(listOf("A", "B", "C", "D"), fixture.state.wall.panels.map { it.photoId })
        fixture.engine.addFavorite("D")
        fixture.engine.addFavorite("B")
        fixture.photoChanges.clear()

        val filtered = fixture.engine.setFavoritesOnly(true)
        assertTrue(filtered.favoritesOnly)
        assertEquals(listOf("A", "B", "C", "D"), filtered.photos.map { it.id })
        assertEquals(listOf("B", "D"), filtered.visiblePhotos.map { it.id })
        assertEquals(listOf("B", "D"), filtered.favoritePhotos.map { it.id })
        assertEquals(listOf("B", "D"), filtered.wall.panels.map { it.photoId })
        assertEquals(2, filtered.wall.panelCount)
        assertEquals(listOf("B", "D"), filtered.timeline.entries.map { it.photoId })
        assertEquals(listOf("2026-02", "2026-04"), filtered.timeline.buckets.map { it.monthKey })
        assertEquals(instant("2026-02-01T00:00:00Z"), filtered.timeline.startMillis)
        assertEquals(instant("2026-04-01T00:00:00Z"), filtered.timeline.endMillis)
        // Old selectedIndex was 0; hidden selection falls to the same slot in favorites.
        assertEquals("B", filtered.selectedPhotoId)
        assertEquals(0, filtered.selectedIndex)
        assertEquals(listOf("B"), fixture.photoChanges)
        assertEquals(instant("2026-02-01T00:00:00Z"), filtered.timeline.scrubTargetMillis)

        assertSame(filtered, fixture.engine.setFavoritesOnly(true))

        // Selecting a hidden photo is ignored while filtering.
        assertSame(filtered, fixture.engine.selectPhoto("A"))
        assertSame(filtered, fixture.engine.selectPhotoAt(2))

        // Unfavoriting the selected photo advances to the next favorite.
        val afterUnfavorite = fixture.engine.toggleFavorite("B")
        assertEquals(setOf("D"), afterUnfavorite.favorites)
        assertEquals(listOf("D"), afterUnfavorite.visiblePhotos.map { it.id })
        assertEquals("D", afterUnfavorite.selectedPhotoId)
        assertEquals(0, afterUnfavorite.selectedIndex)
        assertEquals(listOf("D"), afterUnfavorite.wall.panels.map { it.photoId })
        assertEquals(listOf("D"), afterUnfavorite.timeline.entries.map { it.photoId })
        assertEquals("D", fixture.photoChanges.last())
        assertEquals("B" to false, fixture.favoriteChanges.last())

        // Unfavoriting the last favorite leaves an empty collection and wall.
        val emptied = fixture.engine.toggleFavorite("D")
        assertTrue(emptied.favorites.isEmpty())
        assertTrue(emptied.visiblePhotos.isEmpty())
        assertNull(emptied.selectedPhotoId)
        assertEquals(-1, emptied.selectedIndex)
        assertNull(emptied.selectedPhotoOrNull)
        assertTrue(emptied.wall.panels.isEmpty())
        assertEquals(0f, emptied.wall.arcLengthMeters, 0f)
        assertEquals(0f, emptied.wall.totalPanelWidthMeters, 0f)
        assertTrue(emptied.timeline.entries.isEmpty())
        assertFalse(emptied.timeline.hasDateRange)
        assertNull(emptied.timeline.selectedPhotoId)
        assertNull(emptied.timeline.scrubTargetMillis)
        assertEquals(SpatialPhotoGalleryEngine.MIN_ZOOM, emptied.viewport.zoom, 0f)
        assertNull(fixture.photoChanges.last())
        assertEquals(0f, emptied.ambient.toIntensity, 0f)

        // Turning filtering off restores the full collection and selects a visible photo.
        val restored = fixture.engine.setFavoritesOnly(false)
        assertFalse(restored.favoritesOnly)
        assertEquals(listOf("A", "B", "C", "D"), restored.visiblePhotos.map { it.id })
        assertEquals(4, restored.wall.panelCount)
        assertEquals(4, restored.timeline.entries.size)
        assertEquals("A", restored.selectedPhotoId)
        assertEquals(0, restored.selectedIndex)
        assertEquals("A", fixture.photoChanges.last())
    }

    @Test
    fun favorites_onlyWithNoFavoritesStaysEmptyAndStopsSlideshow() {
        val fixture = Fixture(listOf(photo("A"), photo("B"), photo("C")), selected = "A")
        fixture.engine.startSlideshow(intervalSeconds = 2f, transitionSeconds = 0.5f)
        val filtered = fixture.engine.setFavoritesOnly(true)
        assertTrue(filtered.favoritesOnly)
        assertTrue(filtered.visiblePhotos.isEmpty())
        assertNull(filtered.selectedPhotoId)
        assertFalse(filtered.slideshow.isPlaying)
        assertTrue(filtered.wall.panels.isEmpty())
        assertTrue(filtered.timeline.entries.isEmpty())
        assertNull(fixture.photoChanges.last())
        assertSame(filtered, fixture.engine.startSlideshow())
        // Adding the first favorite while filtering selects it (only when it becomes browsable).
        val withFavorite = fixture.engine.addFavorite("C")
        assertEquals("C", withFavorite.selectedPhotoId)
        assertEquals(listOf("C"), withFavorite.visiblePhotos.map { it.id })
        assertEquals(listOf("C"), withFavorite.wall.panels.map { it.photoId })
        assertEquals("C", fixture.photoChanges.last())
        // Adding a non-favorite photo while empty does not surface it under favorites-only.
        val added = fixture.engine.addPhoto(photo("D"))
        assertEquals(listOf("C"), added.visiblePhotos.map { it.id })
        assertEquals("C", added.selectedPhotoId)
    }

    @Test
    fun favorites_togglingNonSelectedFavoriteDoesNotDisturbSlideshowOrAmbient() {
        val fixture = slideshowFixture()
        fixture.engine.startSlideshow(intervalSeconds = 4f, transitionSeconds = 1f)
        val playing = fixture.engine.advance(0.5f)
        assertEquals(0.5f, playing.slideshow.elapsedSeconds, 1e-4f)
        val ambientBefore = playing.ambient

        val favorited = fixture.engine.addFavorite("C")
        assertEquals("A", favorited.selectedPhotoId)
        assertTrue(favorited.slideshow.isPlaying)
        assertEquals(0.5f, favorited.slideshow.elapsedSeconds, 1e-4f)
        assertEquals(0.5f, favorited.slideshow.transitionProgress, 1e-4f)
        assertEquals(ambientBefore, favorited.ambient)
        val resumed = fixture.engine.advance(0.5f)
        assertEquals("A", resumed.selectedPhotoId)
        assertEquals(1.0f, resumed.slideshow.elapsedSeconds, 1e-4f)
        assertEquals(1f, resumed.slideshow.transitionProgress, 1e-4f)
    }

    @Test
    fun favorites_prunedOnRemoveAndReplaceLibrary() {
        val fixture = Fixture(
            photos = listOf(photo("A"), photo("B"), photo("C")),
            selected = "A",
        )
        fixture.engine.addFavorite("A")
        fixture.engine.addFavorite("B")
        fixture.favoriteChanges.clear()

        val removed = fixture.engine.removePhoto("B")
        assertEquals(setOf("A"), removed.favorites)
        assertEquals(listOf("B" to false), fixture.favoriteChanges)
        assertSame(removed, fixture.engine.removePhoto("missing"))
        assertEquals(1, fixture.favoriteChanges.size)

        val replaced = fixture.engine.replaceLibrary(
            listOf(photo("B"), photo("C"), photo("A")),
            selectedPhotoId = "C",
        )
        assertEquals(setOf("A"), replaced.favorites)
        assertTrue(fixture.favoriteChanges.drop(1).isEmpty())
        assertEquals("C", replaced.selectedPhotoId)
        assertEquals(1, replaced.selectedIndex)
        assertEquals(listOf("B", "C", "A"), replaced.photos.map { it.id })
        assertEquals(listOf("B", "C", "A"), replaced.wall.panels.map { it.photoId })
        assertEquals("C", fixture.photoChanges.last())

        // Dropping the favorited photo from the library prunes it and notifies once.
        val pruned = fixture.engine.replaceLibrary(listOf(photo("B"), photo("C")), selectedPhotoId = "C")
        assertTrue(pruned.favorites.isEmpty())
        assertEquals(listOf("A" to false), fixture.favoriteChanges.drop(1))
    }

    // ── Library & selection management ──────────────────────────────────────

    @Test
    fun engine_emptyInitialStateHasNeutralDefaults() {
        val fixture = Fixture(emptyList())
        val state = fixture.state
        assertTrue(state.photos.isEmpty())
        assertNull(state.selectedPhotoId)
        assertNull(state.selectedPhotoOrNull)
        assertEquals(-1, state.selectedIndex)
        assertTrue(state.visiblePhotos.isEmpty())
        assertTrue(state.favoritePhotos.isEmpty())
        assertTrue(state.favorites.isEmpty())
        assertFalse(state.favoritesOnly)

        assertEquals(PhotoKind.STANDARD_2D, state.wall.kind)
        assertTrue(state.wall.panels.isEmpty())
        assertEquals(CurvedGalleryWallPoseGenerator.DEFAULT_RADIUS_METERS, state.wall.radiusMeters, 0f)
        assertEquals(110f, state.wall.spanDeg, 0f)

        assertEquals(1920f, state.viewport.viewportWidthPx, 0f)
        assertEquals(1080f, state.viewport.viewportHeightPx, 0f)
        assertEquals(1f, state.viewport.zoom, 0f)
        assertEquals(SpatialPhotoGalleryEngine.MIN_ZOOM, state.viewport.minZoom, 0f)
        assertEquals(SpatialPhotoGalleryEngine.MAX_ZOOM, state.viewport.maxZoom, 0f)
        assertNull(state.viewport.panoramaKind)

        assertTrue(state.timeline.entries.isEmpty())
        assertTrue(state.timeline.buckets.isEmpty())
        assertFalse(state.timeline.hasDateRange)
        assertNull(state.timeline.selectedPhotoId)
        assertEquals(0f, state.timeline.scrubProgress, 0f)

        assertFalse(state.slideshow.isPlaying)
        assertEquals(5f, state.slideshow.intervalSeconds, 0f)
        assertEquals(1.25f, state.slideshow.transitionSeconds, 0f)
        assertEquals(0f, state.slideshow.elapsedSeconds, 0f)
        assertEquals(0f, state.slideshow.transitionProgress, 0f)
        assertTrue(state.slideshow.loop)
        assertEquals(0, state.slideshow.autoAdvanceCount)

        assertEquals(0xFF0A0A0F.toInt(), state.ambient.currentColorArgb)
        assertEquals(0f, state.ambient.currentIntensity, 0f)
        assertTrue(state.ambient.isComplete)
        assertEquals(0L, state.revision)
        assertEquals(1_000L, state.updatedAtMillis)
        assertTrue(fixture.photoChanges.isEmpty())
        assertTrue(fixture.favoriteChanges.isEmpty())
        assertTrue(fixture.revisions.isEmpty())
        assertSame(state, fixture.engine.state.value)
    }

    @Test
    fun engine_initialSelectionHonorsRequestFallbackAndSanitizesLibrary() {
        val a = photo("A", kind = PhotoKind.STANDARD_2D)
        val b = photo("B", kind = PhotoKind.PANORAMA_360, color = colorC, intensity = 0.5f)
        val duplicate = photo("A", title = "dupe")
        val blank = photo("  ")
        val fixture = Fixture(listOf(blank, a, b, duplicate), selected = "B")
        val state = fixture.state
        assertEquals(listOf("A", "B"), state.photos.map { it.id })
        assertEquals("A", state.photos[0].title)
        assertEquals("B", state.selectedPhotoId)
        assertEquals(1, state.selectedIndex)
        assertEquals("B", state.selectedPhoto?.id)

        // Wall follows the selected photo's kind; the 360 photo wraps the full circle.
        assertEquals(PhotoKind.PANORAMA_360, state.wall.kind)
        assertEquals(360f, state.wall.spanDeg, 0f)
        assertTrue(state.wall.isFullCircle)
        assertEquals(listOf("A", "B"), state.wall.panels.map { it.photoId })
        assertTrue(state.wall.panels.all { it.curvatureDeg > 0f })
        assertEquals(PhotoKind.PANORAMA_360, state.viewport.panoramaKind)
        assertTrue(state.viewport.isPanorama)
        assertEquals(colorC, state.ambient.currentColorArgb)
        assertEquals(0.5f, state.ambient.currentIntensity, 0f)
        assertEquals("B", state.timeline.selectedPhotoId)

        val fallback = Fixture(listOf(a, b), selected = "missing")
        assertEquals("A", fallback.state.selectedPhotoId)
        assertEquals(0, fallback.state.selectedIndex)
        assertEquals(PhotoKind.STANDARD_2D, fallback.state.wall.kind)
        assertEquals(110f, fallback.state.wall.spanDeg, 0f)
        assertNull(fallback.state.viewport.panoramaKind)

        val noInitialSelection = Fixture(listOf(a, b), selected = null)
        assertEquals("A", noInitialSelection.state.selectedPhotoId)
    }

    @Test
    fun engine_revisionTimestampAndStateCallbacksTrackOnlyRealChanges() {
        val fixture = Fixture(listOf(photo("A"), photo("B")), selected = "A")
        assertEquals(0L, fixture.state.revision)
        assertEquals(1_000L, fixture.state.updatedAtMillis)
        assertTrue(fixture.revisions.isEmpty())

        fixture.now = 2_000L
        val selected = fixture.engine.selectPhoto("B")
        assertEquals(1L, selected.revision)
        assertEquals(2_000L, selected.updatedAtMillis)
        assertEquals(listOf(1L), fixture.revisions)
        assertEquals(listOf("B"), fixture.photoChanges)

        fixture.now = 3_000L
        val same = fixture.engine.selectPhoto("B")
        assertSame(selected, same)
        assertEquals(1L, same.revision)
        assertEquals(2_000L, same.updatedAtMillis)
        assertEquals(1, fixture.revisions.size)

        assertSame(selected, fixture.engine.selectPhoto("missing"))
        assertSame(selected, fixture.engine.selectPhotoAt(-1))
        assertSame(selected, fixture.engine.selectPhotoAt(9))
        assertSame(selected, fixture.engine.advance(0f))
        assertSame(selected, fixture.engine.setViewportZoom(Float.NaN))
        assertSame(selected, fixture.engine.resetViewport())

        fixture.now = 4_000L
        val zoomed = fixture.engine.setViewportZoom(2f)
        assertEquals(2L, zoomed.revision)
        assertEquals(4_000L, zoomed.updatedAtMillis)
        assertEquals(listOf(1L, 2L), fixture.revisions)
        assertEquals(listOf(1L, 2L), fixture.revisions)
    }

    @Test
    fun engine_selectNavigationWrapsResetsViewportAndIgnoresWithoutAlternatives() {
        val fixture = Fixture(
            photos = listOf(photo("A"), photo("B"), photo("C")),
            selected = "A",
        )
        fixture.engine.setViewportZoom(3f, 700f, 400f)
        fixture.engine.onPointerDown(ViewportPointer(1, 500f, 500f), 0L)
        fixture.engine.onPointerMove(ViewportPointer(1, 640f, 560f), 50L)
        fixture.engine.onPointerUp(1, 50L)
        fixture.engine.onPointerDown(ViewportPointer(2, 300f, 300f), 60L)
        fixture.engine.onPointerDown(ViewportPointer(3, 500f, 300f), 60L)
        fixture.engine.onPointerMove(ViewportPointer(2, 200f, 300f), 70L)
        assertTrue(fixture.state.viewport.zoom > 1f)

        val prev = fixture.engine.previousPhoto()
        assertEquals("C", prev.selectedPhotoId)
        assertEquals(2, prev.selectedIndex)
        assertEquals(1f, prev.viewport.zoom, 0f)
        assertEquals(0f, prev.viewport.panXPx, 0f)
        assertEquals(0f, prev.viewport.panYPx, 0f)
        assertEquals(0, prev.viewport.activePointerCount)
        assertFalse(prev.viewport.isPinching)
        assertFalse(prev.viewport.isInertiaActive)
        assertEquals(listOf("C"), fixture.photoChanges)
        // Gesture tracking was cleared: stale pointer moves are ignored.
        assertSame(prev, fixture.engine.onPointerMove(ViewportPointer(2, 100f, 100f), 80L))

        val next = fixture.engine.nextPhoto()
        assertEquals("A", next.selectedPhotoId)
        assertEquals(0, next.selectedIndex)
        val nextAgain = fixture.engine.nextPhoto()
        assertEquals("B", nextAgain.selectedPhotoId)
        assertEquals(1, nextAgain.selectedIndex)
        val prevAgain = fixture.engine.previousPhoto()
        assertEquals("A", prevAgain.selectedPhotoId)
        assertEquals(listOf("C", "A", "B", "A"), fixture.photoChanges)

        val single = Fixture(listOf(photo("solo")), selected = "solo")
        val before = single.state
        assertSame(before, single.engine.nextPhoto())
        assertSame(before, single.engine.previousPhoto())
        assertEquals(0, single.state.revision)
    }

    @Test
    fun engine_selectByIndexAndHiddenSelectionRespectFavoritesFilter() {
        val fixture = Fixture(
            photos = listOf(photo("A"), photo("B"), photo("C"), photo("D")),
            selected = "A",
        )
        val atTwo = fixture.engine.selectPhotoAt(2)
        assertEquals("C", atTwo.selectedPhotoId)
        assertEquals(2, atTwo.selectedIndex)
        assertSame(atTwo, fixture.engine.selectPhotoAt(2))
        assertSame(atTwo, fixture.engine.selectPhotoAt(-1))
        assertSame(atTwo, fixture.engine.selectPhotoAt(4))

        fixture.engine.addFavorite("A")
        fixture.engine.addFavorite("D")
        fixture.engine.setFavoritesOnly(true)
        assertEquals("D", fixture.state.selectedPhotoId)
        assertEquals(1, fixture.state.selectedIndex)
        val atZero = fixture.engine.selectPhotoAt(0)
        assertEquals("A", atZero.selectedPhotoId)
        assertEquals(0, atZero.selectedIndex)
    }

    @Test
    fun engine_addPhotoAppendsSelectsFirstWhenEmptyAndRejectsDuplicates() {
        val fixture = Fixture(emptyList())
        val addedA = fixture.engine.addPhoto(photo("A"))
        assertEquals(listOf("A"), addedA.photos.map { it.id })
        assertEquals("A", addedA.selectedPhotoId)
        assertEquals(0, addedA.selectedIndex)
        assertEquals(listOf("A"), addedA.wall.panels.map { it.photoId })
        assertEquals(listOf("A"), addedA.timeline.entries.map { it.photoId })
        assertEquals(listOf("A"), fixture.photoChanges)
        assertEquals(1, addedA.revision)

        val addedB = fixture.engine.addPhoto(photo("B", kind = PhotoKind.PANORAMA_180))
        assertEquals(listOf("A", "B"), addedB.photos.map { it.id })
        assertEquals("A", addedB.selectedPhotoId)
        assertEquals(listOf("A", "B"), addedB.wall.panels.map { it.photoId })
        assertEquals(0, addedB.selectedIndex)
        assertEquals(listOf("A"), fixture.photoChanges)
        assertEquals(2, addedB.revision)

        val beforeDup = fixture.state
        assertSame(beforeDup, fixture.engine.addPhoto(photo("A", title = "duplicate")))
        assertSame(beforeDup, fixture.engine.addPhoto(photo("")))
        assertSame(beforeDup, fixture.engine.addPhoto(photo("   ")))
        assertEquals(2, fixture.state.revision)

        val replaced = fixture.engine.replaceLibrary(emptyList())
        assertTrue(replaced.photos.isEmpty())
        assertNull(replaced.selectedPhotoId)
        assertTrue(replaced.wall.panels.isEmpty())
        assertEquals(listOf("A", null), fixture.photoChanges)

        val sameLibrary = fixture.engine.replaceLibrary(listOf(photo("X"), photo("Y")), selectedPhotoId = "Y")
        val beforeNoop = fixture.state
        val noop = fixture.engine.replaceLibrary(listOf(photo("X"), photo("Y")), selectedPhotoId = "Y")
        assertSame(beforeNoop, noop)
        assertEquals("Y", sameLibrary.selectedPhotoId)
    }

    @Test
    fun engine_removePhotoAdvancesToNeighborOrNullsSelection() {
        val fixture = Fixture(
            photos = listOf(photo("A"), photo("B"), photo("C")),
            selected = "B",
        )
        val removedMiddle = fixture.engine.removePhoto("B")
        assertEquals(listOf("A", "C"), removedMiddle.photos.map { it.id })
        assertEquals("C", removedMiddle.selectedPhotoId)
        assertEquals(1, removedMiddle.selectedIndex)
        assertEquals(listOf("A", "C"), removedMiddle.wall.panels.map { it.photoId })
        assertEquals(listOf("C"), fixture.photoChanges)
        assertEquals(1, removedMiddle.revision)

        // Removing a non-selected photo keeps the selection and fires no photo callback.
        val removedOther = fixture.engine.removePhoto("A")
        assertEquals(listOf("C"), removedOther.photos.map { it.id })
        assertEquals("C", removedOther.selectedPhotoId)
        assertEquals(0, removedOther.selectedIndex)
        assertEquals(listOf("C"), fixture.photoChanges)
        assertEquals(2, removedOther.revision)

        val removedLast = fixture.engine.removePhoto("C")
        assertTrue(removedLast.photos.isEmpty())
        assertNull(removedLast.selectedPhotoId)
        assertEquals(-1, removedLast.selectedIndex)
        assertTrue(removedLast.wall.panels.isEmpty())
        assertNull(removedLast.timeline.selectedPhotoId)
        assertNull(removedLast.selectedPhotoOrNull)
        assertEquals(listOf("C", null), fixture.photoChanges)
        assertEquals(3, fixture.engine.current.revision)
        assertSame(removedLast, fixture.engine.removePhoto("C"))

        // Removing the first of two selects the next photo.
        val two = Fixture(listOf(photo("A"), photo("B")), selected = "A")
        val removedFirst = two.engine.removePhoto("A")
        assertEquals("B", removedFirst.selectedPhotoId)
        assertEquals(0, removedFirst.selectedIndex)
        assertEquals(listOf("B"), two.photoChanges)
    }

    @Test
    fun engine_replaceLibraryPreservesSelectionPrunesFavoritesAndCanDisableFilter() {
        val fixture = Fixture(
            photos = listOf(photo("A"), photo("B"), photo("C")),
            selected = "B",
        )
        fixture.engine.addFavorite("A")
        fixture.engine.addFavorite("B")
        fixture.favoriteChanges.clear()
        fixture.photoChanges.clear()

        val kept = fixture.engine.replaceLibrary(
            listOf(photo("B", title = "Bee"), photo("C"), photo("D", kind = PhotoKind.PANORAMA_360)),
        )
        assertEquals("B", kept.selectedPhotoId)
        assertEquals(0, kept.selectedIndex)
        assertEquals("Bee", kept.selectedPhoto!!.title)
        assertEquals(setOf("B"), kept.favorites)
        assertEquals(listOf("A" to false), fixture.favoriteChanges)
        assertTrue(fixture.photoChanges.isEmpty())
        assertEquals(listOf("B", "C", "D"), kept.wall.panels.map { it.photoId })
        assertEquals(PhotoKind.STANDARD_2D, kept.wall.kind)

        // Removing the selected id via replace picks the fallback index.
        val fallback = fixture.engine.replaceLibrary(listOf(photo("C"), photo("D")))
        assertEquals("C", fallback.selectedPhotoId)
        assertEquals(0, fallback.selectedIndex)
        assertEquals(listOf("C"), fixture.photoChanges)

        // Forcing a selection hidden by favorites-only disables the filter.
        val favoritesOnly = Fixture(
            photos = listOf(photo("A"), photo("B"), photo("C")),
            selected = "A",
        )
        favoritesOnly.engine.addFavorite("A")
        favoritesOnly.engine.setFavoritesOnly(true)
        assertTrue(favoritesOnly.state.favoritesOnly)
        val forced = favoritesOnly.engine.replaceLibrary(
            listOf(photo("A"), photo("B"), photo("C")),
            selectedPhotoId = "B",
        )
        assertFalse(forced.favoritesOnly)
        assertEquals("B", forced.selectedPhotoId)
        assertEquals(1, forced.selectedIndex)
        assertEquals(listOf("A", "B", "C"), forced.visiblePhotos.map { it.id })
        assertEquals(listOf("A"), forced.favoritePhotos.map { it.id })

        // Replacing with an empty library clears selection.
        val emptied = favoritesOnly.engine.replaceLibrary(emptyList())
        assertTrue(emptied.photos.isEmpty())
        assertNull(emptied.selectedPhotoId)
        assertTrue(emptied.favorites.isEmpty())
        assertTrue(emptied.wall.panels.isEmpty())
        assertNull(favoritesOnly.photoChanges.last())
    }

    // ── Wall configuration through the engine ───────────────────────────────

    @Test
    fun engine_configureWallRegeneratesPoseAndKindChangesRebuildWall() {
        val fixture = Fixture(
            photos = listOf(
                photo("std", kind = PhotoKind.STANDARD_2D),
                photo("pano", kind = PhotoKind.PANORAMA_360),
                photo("stereo", kind = PhotoKind.SPATIAL_STEREO_SBS),
            ),
            selected = "std",
        )
        val initialWall = fixture.state.wall
        assertEquals(PhotoKind.STANDARD_2D, initialWall.kind)
        assertEquals(3, initialWall.panelCount)
        assertEquals(3.2f, initialWall.radiusMeters, 0f)
        assertEquals(110f, initialWall.spanDeg, 0f)
        assertTrue(initialWall.panels.all { it.curvatureDeg == 0f && it.leftEyeCamera == null })
        assertEquals(listOf("std", "pano", "stereo"), initialWall.panels.map { it.photoId })

        val selectedPano = fixture.engine.selectPhoto("pano")
        assertEquals(PhotoKind.PANORAMA_360, selectedPano.wall.kind)
        assertEquals(360f, selectedPano.wall.spanDeg, 0f)
        assertTrue(selectedPano.wall.panels.all { it.curvatureDeg > 0f })
        assertEquals(PhotoKind.PANORAMA_360, selectedPano.viewport.panoramaKind)
        assertEquals(3, selectedPano.wall.panelCount)

        val selectedStereo = fixture.engine.selectPhoto("stereo")
        assertEquals(PhotoKind.SPATIAL_STEREO_SBS, selectedStereo.wall.kind)
        assertEquals(100f, selectedStereo.wall.spanDeg, 0f)
        assertTrue(selectedStereo.wall.panels.all { it.leftEyeCamera != null && it.rightEyeCamera != null })
        assertTrue(selectedStereo.wall.panels.all { it.curvatureDeg == 0f })
        assertNull(selectedStereo.viewport.panoramaKind)
        assertEquals(1f, selectedStereo.viewport.zoom, 0f)

        val config = GalleryWallConfig(
            radiusMeters = 4f,
            wallSpanDeg = 120f,
            panelAspectRatio = 2f,
            panelGapDeg = 4f,
            centerElevationMeters = 0.3f,
            verticalTiltDeg = 5f,
            stereoBaselineMeters = 0.07f,
        )
        val configured = fixture.engine.configureWall(config)
        assertSame(config, fixture.engine.wallConfig)
        val wall = configured.wall
        assertEquals(4f, wall.radiusMeters, 0f)
        assertEquals(120f, wall.spanDeg, 0f)
        assertEquals(3, wall.panelCount)
        assertEquals(0.3f, wall.panels[0].center.y, 0f)
        assertEquals(5f, wall.panels[0].pitchDeg, 0f)
        assertEquals(Vec3(-0.035f, 0f, 0f), wall.panels[0].leftEyeCamera)
        assertEquals(Vec3(0.035f, 0f, 0f), wall.panels[0].rightEyeCamera)
        val expectedWidth = 4f * Math.toRadians(40.0 - 4.0).toFloat()
        assertEquals(expectedWidth, wall.panels[0].widthMeters, 1e-3f)
        assertEquals(expectedWidth / 2f, wall.panels[0].heightMeters, 1e-3f)
        assertEquals(listOf("std", "pano", "stereo"), wall.panels.map { it.photoId })

        val again = fixture.engine.configureWall(config)
        assertSame(configured, again)

        // Selecting the standard photo keeps the configured wall geometry but not the kind.
        val backToStd = fixture.engine.selectPhoto("std")
        assertEquals(PhotoKind.STANDARD_2D, backToStd.wall.kind)
        assertEquals(120f, backToStd.wall.spanDeg, 0f)
        assertEquals(4f, backToStd.wall.radiusMeters, 0f)
        assertTrue(backToStd.wall.panels.all { it.leftEyeCamera == null })
        val configuredExplicitCount = fixture.engine.configureWall(config.copy(panelCount = 5))
        assertEquals(5, configuredExplicitCount.wall.panelCount)
        assertEquals(listOf("std", "pano", "stereo", null, null), configuredExplicitCount.wall.panels.map { it.photoId })
    }

    // ── Geometry / EXIF helper models ───────────────────────────────────────

    @Test
    fun vec3_supportsArithmeticAndNormalization() {
        val a = Vec3(3f, 4f, 0f)
        val b = Vec3(1f, -2f, 2f)
        assertEquals(5f, a.length(), 1e-6f)
        assertEquals(Vec3(4f, 2f, 2f), a + b)
        assertEquals(Vec3(2f, 6f, -2f), a - b)
        assertEquals(Vec3(6f, 8f, 0f), a * 2f)
        assertEquals(Vec3(-3f, -4f, 0f), -a)
        assertEquals(-5f, a.dot(b), 1e-6f)
        assertEquals(Vec3(0.6f, 0.8f, 0f), a.normalized())
        assertEquals(Vec3.ZERO, Vec3.ZERO.normalized())
        assertEquals(1f, b.normalized().length(), 1e-6f)
    }

    @Test
    fun geoLocation_distanceIsSymmetricAndRejectsInvalidCoordinates() {
        val paris = GeoLocation(48.8566, 2.3522)
        val london = GeoLocation(51.5074, -0.1278)
        val newYork = GeoLocation(40.7128, -74.0060)
        assertTrue(paris.isValid)
        assertTrue(GeoLocation(90.0, 180.0).isValid)
        assertTrue(GeoLocation(-90.0, -180.0).isValid)
        assertFalse(GeoLocation(90.0001, 0.0).isValid)
        assertFalse(GeoLocation(0.0, -180.0001).isValid)
        assertFalse(GeoLocation(Double.NaN, 0.0).isValid)
        assertFalse(GeoLocation(0.0, Double.POSITIVE_INFINITY).isValid)

        assertEquals(0f, paris.distanceMetersTo(paris), 1e-3f)
        val parisLondon = paris.distanceMetersTo(london)
        assertEquals(343_500f, parisLondon, 2_000f)
        assertEquals(parisLondon, london.distanceMetersTo(paris), 1e-2f)
        val parisNewYork = paris.distanceMetersTo(newYork)
        assertEquals(5_837_000f, parisNewYork, 15_000f)
        assertTrue(GeoLocation(0.0, 0.0).distanceMetersTo(GeoLocation(0.0, 1.0)) > 111_000f)
        assertTrue(GeoLocation(0.0, 0.0).distanceMetersTo(GeoLocation(0.0, 0.0, altitudeMeters = 1000f)) == 0f)
        assertEquals(Float.POSITIVE_INFINITY, paris.distanceMetersTo(GeoLocation(95.0, 0.0)), 0f)

        val exifEmpty = PhotoExif()
        assertFalse(exifEmpty.hasDate)
        assertFalse(exifEmpty.hasLocation)
        val exifValid = PhotoExif(takenAtMillis = 42L, location = paris)
        assertTrue(exifValid.hasDate)
        assertTrue(exifValid.hasLocation)
        assertFalse(PhotoExif(location = GeoLocation(100.0, 0.0)).hasLocation)
    }

    @Test
    fun galleryPhoto_defaultsAmbientColorAndIntensityToKindDefaults() {
        val standard = GalleryPhoto(id = "id", title = "Title", kind = PhotoKind.STANDARD_2D)
        assertEquals(PhotoKind.STANDARD_2D.ambientColorArgb, standard.ambientColorArgb)
        assertEquals(1f, standard.ambientIntensity, 0f)
        assertEquals(PhotoExif(), standard.exif)
        assertEquals("", standard.uri)
        assertEquals(0, standard.pixelWidth)
        assertEquals(0, standard.pixelHeight)

        val pano = GalleryPhoto(id = "p", title = "Pano", kind = PhotoKind.PANORAMA_360)
        assertEquals(PhotoKind.PANORAMA_360.ambientColorArgb, pano.ambientColorArgb)
        assertEquals(PhotoKind.PANORAMA_360.ambientColorArgb, pano.copy().ambientColorArgb)

        // Non-finite or out-of-range ambient intensity is sanitized when blended.
        val fixture = Fixture(
            listOf(
                photo("A", color = colorA, intensity = Float.NaN),
                photo("B", color = colorB, intensity = 99f),
            ),
            selected = "A",
        )
        assertEquals(1f, fixture.state.ambient.currentIntensity, 0f)
        val selected = fixture.engine.selectPhoto("B")
        assertEquals(1f, selected.ambient.fromIntensity, 0f)
        assertEquals(2f, selected.ambient.toIntensity, 0f)
        val finished = fixture.engine.advance(1f)
        assertEquals(2f, finished.ambient.currentIntensity, 0f)
        assertEquals(colorB, finished.ambient.currentColorArgb)
    }
}
