package com.bloodaura.workspace.cinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

class ReactiveAmbilightEngineTest {

    // ── Layout & constants ───────────────────────────────────────────────────

    @Test
    fun zoneLayout_partitionsThirtyTwoPerimeterZones() {
        assertEquals(32, ReactiveAmbilightEngine.ZONE_COUNT)
        assertEquals(10, ReactiveAmbilightEngine.TOP_ZONE_COUNT)
        assertEquals(10, ReactiveAmbilightEngine.BOTTOM_ZONE_COUNT)
        assertEquals(6, ReactiveAmbilightEngine.LEFT_ZONE_COUNT)
        assertEquals(6, ReactiveAmbilightEngine.RIGHT_ZONE_COUNT)
        assertEquals(0, ReactiveAmbilightEngine.TOP_ZONE_START)
        assertEquals(10, ReactiveAmbilightEngine.BOTTOM_ZONE_START)
        assertEquals(20, ReactiveAmbilightEngine.LEFT_ZONE_START)
        assertEquals(26, ReactiveAmbilightEngine.RIGHT_ZONE_START)

        val engine = ReactiveAmbilightEngine()
        assertEquals(32, engine.zoneCount)
        assertEquals(32, engine.zoneCount)
        assertEquals(
            ReactiveAmbilightEngine.TOP_ZONE_COUNT +
                ReactiveAmbilightEngine.BOTTOM_ZONE_COUNT +
                ReactiveAmbilightEngine.LEFT_ZONE_COUNT +
                ReactiveAmbilightEngine.RIGHT_ZONE_COUNT,
            ReactiveAmbilightEngine.ZONE_COUNT,
        )
    }

    @Test
    fun solidFrame_extractsUniformColorAcrossAllZonesOnFirstFrame() {
        val engine = ReactiveAmbilightEngine()
        val width = 160
        val height = 90
        val color = argb(102, 77, 77) // linear ~(0.4, 0.302, 0.302), low sat, low luma
        val frame = solidFrame(width, height, color)

        val hasSignal = engine.sampleFrame(frame, width, height, 0, 1_000L)

        assertTrue(hasSignal)
        assertTrue(engine.hasFrame)
        assertEquals(1_000L, engine.lastTimestampNanos)
        assertEquals(0, engine.topBarRows)
        assertEquals(0, engine.bottomBarRows)
        assertEquals(0, engine.leftBarColumns)
        assertEquals(0, engine.rightBarColumns)
        assertEquals(0, engine.contentLeft)
        assertEquals(0, engine.contentTop)
        assertEquals(width, engine.contentRight)
        assertEquals(height, engine.contentBottom)
        assertEquals(width, engine.contentWidth)
        assertEquals(height, engine.contentHeight)
        assertFalse(engine.hasAnyBars)

        val rgb = FloatArray(3)
        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals(color, engine.zoneArgb(zone))
            engine.zoneRgb(zone, rgb)
            assertEquals(102f / 255f, rgb[0], 0.002f)
            assertEquals(77f / 255f, rgb[1], 0.002f)
            assertEquals(77f / 255f, rgb[2], 0.002f)
            assertEquals(luma(rgb[0], rgb[1], rgb[2]), engine.zoneLuminance(zone), 1e-4f)
            assertTrue(engine.zoneSaturation(zone) <= AmbilightConfig.DEFAULT_MAX_SATURATION + 1e-4f)
        }
    }

    // ── Zone geometry / orientation ──────────────────────────────────────────

    @Test
    fun topAndBottomZones_scanLeftToRightAndSampleHorizontalSplit() {
        val engine = ReactiveAmbilightEngine()
        val width = 320
        val height = 180
        val leftColor = argb(140, 100, 80)
        val rightColor = argb(80, 130, 100)
        val frame = IntArray(width * height) { i ->
            val x = i % width
            if (x < width / 2) leftColor else rightColor
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))

        // Top: zones 0..4 left color, 5..9 right color.
        for (zone in 0 until 5) {
            assertEquals("top zone $zone", leftColor, engine.zoneArgb(ReactiveAmbilightEngine.TOP_ZONE_START + zone))
        }
        for (zone in 5 until 10) {
            assertEquals("top zone $zone", rightColor, engine.zoneArgb(ReactiveAmbilightEngine.TOP_ZONE_START + zone))
        }

        // Bottom: zones 0..4 left color, 5..9 right color.
        for (zone in 0 until 5) {
            assertEquals(
                "bottom zone $zone",
                leftColor,
                engine.zoneArgb(ReactiveAmbilightEngine.BOTTOM_ZONE_START + zone),
            )
        }
        for (zone in 5 until 10) {
            assertEquals(
                "bottom zone $zone",
                rightColor,
                engine.zoneArgb(ReactiveAmbilightEngine.BOTTOM_ZONE_START + zone),
            )
        }

        // Side columns sit inside the left/right halves.
        for (zone in 0 until ReactiveAmbilightEngine.LEFT_ZONE_COUNT) {
            assertEquals(leftColor, engine.zoneArgb(ReactiveAmbilightEngine.LEFT_ZONE_START + zone))
            assertEquals(rightColor, engine.zoneArgb(ReactiveAmbilightEngine.RIGHT_ZONE_START + zone))
        }
    }

    @Test
    fun leftAndRightZones_scanTopToBottomAndSampleVerticalSplit() {
        val engine = ReactiveAmbilightEngine()
        val width = 320
        val height = 180
        val topColor = argb(80, 100, 140)
        val bottomColor = argb(140, 120, 90)
        val frame = IntArray(width * height) { i ->
            val y = i / width
            if (y < height / 2) topColor else bottomColor
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))

        // Top edge samples the top band (top color), bottom edge the bottom band.
        for (zone in 0 until ReactiveAmbilightEngine.TOP_ZONE_COUNT) {
            assertEquals(topColor, engine.zoneArgb(ReactiveAmbilightEngine.TOP_ZONE_START + zone))
        }
        for (zone in 0 until ReactiveAmbilightEngine.BOTTOM_ZONE_COUNT) {
            assertEquals(bottomColor, engine.zoneArgb(ReactiveAmbilightEngine.BOTTOM_ZONE_START + zone))
        }

        // Side zones: 3 top-half zones then 3 bottom-half zones, top -> bottom.
        for (zone in 0 until 3) {
            assertEquals(topColor, engine.zoneArgb(ReactiveAmbilightEngine.LEFT_ZONE_START + zone))
            assertEquals(topColor, engine.zoneArgb(ReactiveAmbilightEngine.RIGHT_ZONE_START + zone))
        }
        for (zone in 3 until 6) {
            assertEquals(bottomColor, engine.zoneArgb(ReactiveAmbilightEngine.LEFT_ZONE_START + zone))
            assertEquals(bottomColor, engine.zoneArgb(ReactiveAmbilightEngine.RIGHT_ZONE_START + zone))
        }
    }

    @Test
    fun tinyFrames_coverEveryZoneWithoutCrashing() {
        for ((width, height) in listOf(1 to 1, 2 to 2, 3 to 5, 17 to 9, 5 to 17)) {
            val engine = ReactiveAmbilightEngine()
            val color = argb(100, 110, 120)
            val frame = solidFrame(width, height, color)
            val hasSignal = engine.sampleFrame(frame, width, height, 0, 0L)
            assertTrue("${width}x$height", hasSignal)
            assertEquals(width, engine.contentWidth)
            assertEquals(height, engine.contentHeight)
            for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
                assertEquals("${width}x$height zone $zone", color, engine.zoneArgb(zone))
                assertTrue(engine.zoneLuminance(zone) >= 0f)
                assertTrue(engine.zoneLuminance(zone) <= 1f)
            }
        }
    }

    // ── Letterbox / pillarbox detection ──────────────────────────────────────

    @Test
    fun letterbox239_detectsBarsAndSamplesRealMoviePixels() {
        val engine = ReactiveAmbilightEngine()
        val width = 320
        val height = 180
        val contentHeight = 134 // 320 / 134 ~= 2.388 (2.39:1)
        val topBar = (height - contentHeight) / 2 // 23
        val bottomStart = topBar + contentHeight // 157
        val movieColor = argb(200, 80, 40)
        val frame = IntArray(width * height) { i ->
            val y = i / width
            if (y in topBar until bottomStart) movieColor else 0x000000
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))

        assertTrue(engine.hasLetterboxBars)
        assertFalse(engine.hasPillarboxBars)
        assertEquals(topBar, engine.topBarRows)
        assertEquals(height - bottomStart, engine.bottomBarRows)
        assertEquals(0, engine.leftBarColumns)
        assertEquals(0, engine.rightBarColumns)
        assertEquals(topBar, engine.contentTop)
        assertEquals(bottomStart, engine.contentBottom)
        assertEquals(contentHeight, engine.contentHeight)
        assertEquals(width, engine.contentWidth)
        assertEquals(2.39f, engine.contentWidth.toFloat() / engine.contentHeight.toFloat(), 0.02f)

        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals("zone $zone should ignore bars", movieColor, engine.zoneArgb(zone))
        }
    }

    @Test
    fun letterbox239_withEdgesOfDifferentColors_samplesContentNotBars() {
        val engine = ReactiveAmbilightEngine()
        val width = 240
        val height = 135
        val contentHeight = 100 // 240 / 100 = 2.4
        val topBar = (height - contentHeight) / 2 // 17
        val bottomStart = topBar + contentHeight // 117
        val topColor = argb(120, 80, 90)
        val bottomColor = argb(70, 100, 130)
        val frame = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            when {
                y < topBar || y >= bottomStart -> 0xFF000000.toInt()
                y < topBar + contentHeight / 2 -> topColor
                else -> bottomColor
            }
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))
        assertEquals(topBar, engine.topBarRows)
        assertEquals(contentHeight, engine.contentHeight)
        // Top band should come from the top content half, bottom band from the bottom half.
        assertEquals(topColor, engine.zoneArgb(ReactiveAmbilightEngine.TOP_ZONE_START))
        assertEquals(topColor, engine.zoneArgb(ReactiveAmbilightEngine.TOP_ZONE_START + 9))
        assertEquals(bottomColor, engine.zoneArgb(ReactiveAmbilightEngine.BOTTOM_ZONE_START))
        assertEquals(bottomColor, engine.zoneArgb(ReactiveAmbilightEngine.BOTTOM_ZONE_START + 9))
        // Left/right vertical interior spans both halves: top zones topColor, bottom zones bottomColor.
        assertEquals(topColor, engine.zoneArgb(ReactiveAmbilightEngine.LEFT_ZONE_START))
        assertEquals(bottomColor, engine.zoneArgb(ReactiveAmbilightEngine.LEFT_ZONE_START + 5))
        assertEquals(topColor, engine.zoneArgb(ReactiveAmbilightEngine.RIGHT_ZONE_START))
        assertEquals(bottomColor, engine.zoneArgb(ReactiveAmbilightEngine.RIGHT_ZONE_START + 5))
    }

    @Test
    fun pillarbox_detectsSideBarsAndSamplesContent() {
        val engine = ReactiveAmbilightEngine()
        val width = 320
        val height = 180
        val contentWidth = 240
        val sideBar = (width - contentWidth) / 2 // 40
        val movieColor = argb(100, 140, 120)
        val frame = IntArray(width * height) { i ->
            val x = i % width
            if (x in sideBar until sideBar + contentWidth) movieColor else 0x000000
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))
        assertFalse(engine.hasLetterboxBars)
        assertTrue(engine.hasPillarboxBars)
        assertEquals(sideBar, engine.leftBarColumns)
        assertEquals(sideBar, engine.rightBarColumns)
        assertEquals(contentWidth, engine.contentWidth)
        assertEquals(height, engine.contentHeight)

        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals(movieColor, engine.zoneArgb(zone))
        }
    }

    @Test
    fun combinedLetterboxAndPillarbox_samplesOnlyPictureArea() {
        val engine = ReactiveAmbilightEngine()
        val width = 320
        val height = 180
        val contentWidth = 240
        val contentHeight = 100
        val sideBar = (width - contentWidth) / 2 // 40
        val topBar = (height - contentHeight) / 2 // 40
        val movieColor = argb(90, 110, 160)
        val frame = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val inPicture = x in sideBar until sideBar + contentWidth &&
                y in topBar until topBar + contentHeight
            if (inPicture) movieColor else 0x000000
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))
        assertEquals(topBar, engine.topBarRows)
        assertEquals(40, engine.bottomBarRows)
        assertEquals(sideBar, engine.leftBarColumns)
        assertEquals(sideBar, engine.rightBarColumns)
        assertEquals(contentWidth, engine.contentWidth)
        assertEquals(contentHeight, engine.contentHeight)
        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals(movieColor, engine.zoneArgb(zone))
        }
    }

    @Test
    fun darkSceneWithHighlights_isNotMistakenForBlackBars() {
        val engine = ReactiveAmbilightEngine()
        val width = 320
        val height = 180
        val frame = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            if ((x + y) % 10 == 0) argb(120, 120, 120) else argb(4, 4, 4)
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))
        assertFalse(engine.hasAnyBars)
        assertEquals(0, engine.topBarRows)
        assertEquals(0, engine.bottomBarRows)
        assertEquals(width, engine.contentWidth)
        assertEquals(height, engine.contentHeight)
        // Sparse highlights keep perimeter zones above pure black.
        assertTrue(engine.zoneLuminance(ReactiveAmbilightEngine.TOP_ZONE_START) > 0.01f)
        assertTrue(engine.zoneLuminance(ReactiveAmbilightEngine.BOTTOM_ZONE_START) > 0.01f)
    }

    @Test
    fun pureBlackFrame_hasNoSignalAndKeepsFullBounds() {
        val engine = ReactiveAmbilightEngine()
        val width = 64
        val height = 36
        val frame = IntArray(width * height) { 0xFF000000.toInt() }

        val hasSignal = engine.sampleFrame(frame, width, height, 0, 0L)

        assertFalse(hasSignal)
        assertFalse(engine.hasSignal)
        assertFalse(engine.hasAnyBars)
        assertEquals(width, engine.contentWidth)
        assertEquals(height, engine.contentHeight)
        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals(0xFF000000.toInt(), engine.zoneArgb(zone))
        }
    }

    @Test
    fun letterboxDetection_toleratesSparseCompressionNoiseInBars() {
        val engine = ReactiveAmbilightEngine()
        val width = 200
        val height = 112
        val contentHeight = 84 // 200 / 84 ~= 2.38
        val topBar = (height - contentHeight) / 2 // 14
        val bottomStart = topBar + contentHeight // 98
        val movieColor = argb(110, 90, 70)
        val frame = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            when {
                y < topBar || y >= bottomStart -> if ((x + y) % 150 == 0) argb(26, 26, 26) else 0xFF000000.toInt()
                else -> movieColor
            }
        }

        assertTrue(engine.sampleFrame(frame, width, height, 0, 0L))
        assertEquals(topBar, engine.topBarRows)
        assertEquals(height - bottomStart, engine.bottomBarRows)
        assertEquals(contentHeight, engine.contentHeight)
        assertEquals(movieColor, engine.zoneArgb(ReactiveAmbilightEngine.TOP_ZONE_START))
    }

    // ── Additive optics saturation / luminance clamps ────────────────────────

    @Test
    fun additiveShaping_clampsBrightWhiteLuminance() {
        val engine = ReactiveAmbilightEngine()
        val frame = solidFrame(80, 45, argb(255, 255, 255))

        engine.sampleFrame(frame, 80, 45, 0, 0L)

        val rgb = FloatArray(3)
        engine.zoneRgb(ReactiveAmbilightEngine.TOP_ZONE_START, rgb)
        val maxLum = AmbilightConfig.DEFAULT_MAX_LUMINANCE
        assertTrue(engine.zoneLuminance(ReactiveAmbilightEngine.TOP_ZONE_START) <= maxLum + 1e-4f)
        assertEquals(maxLum, engine.zoneLuminance(ReactiveAmbilightEngine.TOP_ZONE_START), 1e-3f)
        assertEquals(rgb[0], rgb[1], 1e-5f)
        assertEquals(rgb[1], rgb[2], 1e-5f)
        assertEquals(0f, engine.zoneSaturation(ReactiveAmbilightEngine.TOP_ZONE_START), 1e-5f)
        assertTrue(rgb[0] in 0f..1f)
    }

    @Test
    fun additiveShaping_clampsSaturationWhilePreservingHueAndLuminance() {
        val maxSat = AmbilightConfig.DEFAULT_MAX_SATURATION
        val cases = listOf(
            Triple(255, 0, 0),
            Triple(0, 0, 255),
            Triple(255, 255, 0),
        )
        for ((r, g, b) in cases) {
            val originalLuma = luma(r / 255f, g / 255f, b / 255f)
            val engine = ReactiveAmbilightEngine()
            val frame = solidFrame(32, 18, argb(r, g, b))
            engine.sampleFrame(frame, 32, 18, 0, 0L)

            val zone = ReactiveAmbilightEngine.LEFT_ZONE_START
            val rgb = FloatArray(3)
            engine.zoneRgb(zone, rgb)
            val outLuma = engine.zoneLuminance(zone)
            val outSat = engine.zoneSaturation(zone)

            assertTrue("sat $outSat for $r,$g,$b", outSat <= maxSat + 1e-4f)
            assertEquals("saturation clamps to max", maxSat, outSat, 1e-3f)
            assertTrue("luma capped", outLuma <= AmbilightConfig.DEFAULT_MAX_LUMINANCE + 1e-4f)
            if (originalLuma <= AmbilightConfig.DEFAULT_MAX_LUMINANCE) {
                // Saturation clamp is luma preserving when no luma clamp was needed.
                assertEquals(originalLuma, outLuma, 1e-3f)
            }
            assertTrue(rgb.all { it in 0f..1f })
        }

        // Saturated yellow needs both clamps (raw luma ~0.927 > 0.72).
        val yellowEngine = ReactiveAmbilightEngine()
        yellowEngine.sampleFrame(solidFrame(32, 18, argb(255, 255, 0)), 32, 18, 0, 0L)
        val yellowRgb = FloatArray(3)
        yellowEngine.zoneRgb(0, yellowRgb)
        assertTrue(yellowRgb[0] > yellowRgb[2])
        assertEquals(yellowRgb[0], yellowRgb[1], 1e-4f)
    }

    @Test
    fun additiveShaping_midToneLowSaturationColorPassesUntouched() {
        val engine = ReactiveAmbilightEngine()
        val color = argb(128, 96, 90)
        engine.sampleFrame(solidFrame(64, 36, color), 64, 36, 0, 0L)
        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals(color, engine.zoneArgb(zone))
        }
    }

    // ── Temporal exponential smoothing ───────────────────────────────────────

    @Test
    fun temporalSmoothing_attackIsSlowerThanReleaseAndPreventsFlash() {
        val config = AmbilightConfig(
            maxLuminance = 1f,
            maxSaturation = 1f,
            attackTimeConstantSec = 0.20f,
            releaseTimeConstantSec = 0.05f,
        )
        val engine = ReactiveAmbilightEngine(config)
        val dark = solidFrame(32, 18, argb(51, 51, 51)) // 0.2
        val bright = solidFrame(32, 18, argb(204, 204, 204)) // 0.8

        engine.sampleFrame(dark, 32, 18, 0, 0L)
        val rgb = FloatArray(3)
        engine.zoneRgb(0, rgb)
        assertEquals(0.2f, rgb[0], 1e-3f)

        engine.sampleFrame(bright, 32, 18, 0, 16_000_000L)
        engine.zoneRgb(0, rgb)
        val attackAlpha = (1.0 - exp(-0.016 / 0.20)).toFloat()
        val expectedAttack = 0.2f + (0.8f - 0.2f) * attackAlpha
        assertEquals(expectedAttack, rgb[0], 2e-3f)
        // A single bright flash is heavily attenuated (not full target).
        assertTrue(rgb[0] > 0.2f)
        assertTrue(rgb[0] < 0.35f)

        // Release from the raised value with a dark frame is faster.
        engine.sampleFrame(dark, 32, 18, 0, 32_000_000L)
        engine.zoneRgb(0, rgb)
        val releaseAlpha = (1.0 - exp(-0.016 / 0.05)).toFloat()
        val expectedRelease = 0.2f + (expectedAttack - 0.2f) * (1f - releaseAlpha)
        assertEquals(expectedRelease, rgb[0], 2e-3f)
        assertEquals(rgb[1], rgb[0], 1e-5f)
        assertEquals(rgb[2], rgb[0], 1e-5f)
    }

    @Test
    fun temporalSmoothing_convergesAfterSustainedMotion() {
        val engine = ReactiveAmbilightEngine(
            AmbilightConfig(
                maxLuminance = 1f,
                maxSaturation = 1f,
                attackTimeConstantSec = 0.10f,
            ),
        )
        engine.sampleFrame(solidFrame(32, 18, argb(0, 0, 0)), 32, 18, 0, 0L)
        val bright = solidFrame(32, 18, argb(200, 200, 200))
        var timestamp = 0L
        repeat(120) {
            timestamp += 16_000_000L
            engine.sampleFrame(bright, 32, 18, 0, timestamp)
        }
        val rgb = FloatArray(3)
        engine.zoneRgb(0, rgb)
        assertEquals(200f / 255f, rgb[0], 0.005f)
    }

    @Test
    fun temporalSmoothing_isFrameRateIndependent() {
        val config = AmbilightConfig(
            maxLuminance = 1f,
            maxSaturation = 1f,
            attackTimeConstantSec = 0.15f,
            releaseTimeConstantSec = 0.07f,
        )
        val dark = solidFrame(24, 14, argb(40, 40, 40))
        val bright = solidFrame(24, 14, argb(220, 220, 220))

        val singleStep = ReactiveAmbilightEngine(config)
        singleStep.sampleFrame(dark, 24, 14, 0, 0L)
        singleStep.sampleFrame(bright, 24, 14, 0, 32_000_000L)

        val twoSteps = ReactiveAmbilightEngine(config)
        twoSteps.sampleFrame(dark, 24, 14, 0, 0L)
        twoSteps.sampleFrame(bright, 24, 14, 0, 16_000_000L)
        twoSteps.sampleFrame(bright, 24, 14, 0, 32_000_000L)

        val a = FloatArray(3)
        val b = FloatArray(3)
        singleStep.zoneRgb(0, a)
        twoSteps.zoneRgb(0, b)
        assertEquals(a[0], b[0], 1e-4f)
        assertEquals(a[1], b[1], 1e-4f)
        assertEquals(a[2], b[2], 1e-4f)
    }

    @Test
    fun temporalSmoothing_holdsValueOnZeroOrBackwardTimestamps() {
        val engine = ReactiveAmbilightEngine(
            AmbilightConfig(maxLuminance = 1f, maxSaturation = 1f),
        )
        val dark = solidFrame(24, 14, argb(60, 60, 60))
        val bright = solidFrame(24, 14, argb(200, 200, 200))
        engine.sampleFrame(dark, 24, 14, 0, 100_000_000L)
        val before = FloatArray(3)
        engine.zoneRgb(0, before)

        engine.sampleFrame(bright, 24, 14, 0, 100_000_000L)
        val same = FloatArray(3)
        engine.zoneRgb(0, same)
        assertEquals(before[0], same[0], 0f)

        engine.sampleFrame(bright, 24, 14, 0, 50_000_000L)
        val backward = FloatArray(3)
        engine.zoneRgb(0, backward)
        assertEquals(before[0], backward[0], 0f)
        // Bounds still update from the latest frame.
        assertEquals(24, engine.contentWidth)
        assertEquals(14, engine.contentHeight)
    }

    // ── Dim-level coupling ───────────────────────────────────────────────────

    @Test
    fun dimmingScale_mapsLevelsZeroThroughFiveAndClampsOutOfRange() {
        assertEquals(1.0f, ReactiveAmbilightEngine.dimmingScaleFor(0), 1e-6f)
        assertEquals(0.9f, ReactiveAmbilightEngine.dimmingScaleFor(1), 1e-6f)
        assertEquals(0.8f, ReactiveAmbilightEngine.dimmingScaleFor(2), 1e-6f)
        assertEquals(0.7f, ReactiveAmbilightEngine.dimmingScaleFor(3), 1e-6f)
        assertEquals(0.6f, ReactiveAmbilightEngine.dimmingScaleFor(4), 1e-6f)
        assertEquals(0.5f, ReactiveAmbilightEngine.dimmingScaleFor(5), 1e-6f)
        assertEquals(1.0f, ReactiveAmbilightEngine.dimmingScaleFor(-7), 1e-6f)
        assertEquals(0.5f, ReactiveAmbilightEngine.dimmingScaleFor(99), 1e-6f)
        assertEquals(0.0f, ReactiveAmbilightEngine.dimmingScaleFor(5, 0.2f), 1e-6f)
        assertEquals(0.5f, ReactiveAmbilightEngine.dimmingScaleFor(5, Float.NaN), 1e-6f)

        val engine = ReactiveAmbilightEngine()
        assertEquals(5, engine.dimmingLevel)
        assertEquals(0.5f, engine.currentDimmingScale, 1e-6f)
        engine.dimmingLevel = 12
        assertEquals(5, engine.dimmingLevel)
        engine.dimmingLevel = -4
        assertEquals(0, engine.dimmingLevel)
        assertEquals(1f, engine.currentDimmingScale, 1e-6f)
    }

    @Test
    fun dimLevelCoupling_attenuatesZoneOutputMonotonically() {
        val width = 32
        val height = 18
        val color = argb(160, 128, 96)
        val frame = solidFrame(width, height, color)
        var previousLuma = Float.MAX_VALUE
        val automated = ReactiveAmbilightEngine()
        for (level in 0..5) {
            val engine = ReactiveAmbilightEngine()
            engine.sampleFrame(frame, width, height, level, 0L)
            val rgb = FloatArray(3)
            engine.zoneRgb(ReactiveAmbilightEngine.TOP_ZONE_START, rgb)
            val expectedScale = 1f - 0.1f * level
            assertEquals((160f / 255f) * expectedScale, rgb[0], 2e-3f)
            assertEquals((128f / 255f) * expectedScale, rgb[1], 2e-3f)
            assertEquals((96f / 255f) * expectedScale, rgb[2], 2e-3f)
            val zoneLuma = engine.zoneLuminance(0)
            assertTrue(zoneLuma < previousLuma)
            previousLuma = zoneLuma

            // Property-based overload matches explicit-level overload.
            automated.dimmingLevel = level
            automated.reset()
            automated.sampleFrame(frame, width, height, 0L)
            assertEquals(engine.zoneArgb(0), automated.zoneArgb(0))
        }
    }

    @Test
    fun dimLevelCoupling_respectsCustomAttenuation() {
        val engine = ReactiveAmbilightEngine(
            AmbilightConfig(dimmingAttenuationPerLevel = 0.2f, maxLuminance = 0.9f, maxSaturation = 0.95f),
        )
        val frame = solidFrame(32, 18, argb(100, 80, 60))
        engine.sampleFrame(frame, 32, 18, 5, 0L)
        assertEquals(0f, engine.zoneLuminance(0), 0f)
        assertEquals(0xFF000000.toInt(), engine.zoneArgb(0))
        assertFalse(engine.hasSignal)
    }

    // ── Buffers, validation, reset ───────────────────────────────────────────

    @Test
    fun writeZonesArgb_matchesZoneAccessorsAndPacksOpaqueAlpha() {
        val engine = ReactiveAmbilightEngine()
        val frame = IntArray(64 * 36) { i ->
            val x = i % 64
            val y = i / 64
            argb(60 + x * 2, 80 + y * 2, 100)
        }
        engine.sampleFrame(frame, 64, 36, 2, 0L)

        val out = IntArray(ReactiveAmbilightEngine.ZONE_COUNT)
        val written = engine.writeZonesArgb(out)
        assertEquals(ReactiveAmbilightEngine.ZONE_COUNT, written)
        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals(engine.zoneArgb(zone), out[zone])
            assertEquals(0xFF, (out[zone] ushr 24) and 0xFF)
            val rgb = FloatArray(3)
            engine.zoneRgb(zone, rgb)
            val expected = argb(
                (rgb[0] * 255f + 0.5f).toInt().coerceIn(0, 255),
                (rgb[1] * 255f + 0.5f).toInt().coerceIn(0, 255),
                (rgb[2] * 255f + 0.5f).toInt().coerceIn(0, 255),
            )
            assertEquals(expected, out[zone])
        }
    }

    @Test
    fun bufferAndIndexValidation_rejectInvalidArguments() {
        val engine = ReactiveAmbilightEngine()
        assertThrows(IllegalArgumentException::class.java) { engine.zoneArgb(-1) }
        assertThrows(IllegalArgumentException::class.java) { engine.zoneArgb(32) }
        assertThrows(IllegalArgumentException::class.java) { engine.zoneArgb(100) }
        assertThrows(IllegalArgumentException::class.java) { engine.writeZonesArgb(IntArray(31)) }
        assertThrows(IllegalArgumentException::class.java) { engine.zoneLuminance(32) }
        assertThrows(IllegalArgumentException::class.java) { engine.zoneSaturation(-1) }
        assertThrows(IllegalArgumentException::class.java) {
            engine.zoneRgb(0, FloatArray(2), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.zoneRgb(0, FloatArray(3), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.zoneRgb(31, FloatArray(3), -1)
        }
    }

    @Test
    fun invalidFrames_areRejectedWithoutMutatingState() {
        val engine = ReactiveAmbilightEngine()
        assertFalse(engine.sampleFrame(IntArray(0), 0, 10, 0, 0L))
        assertFalse(engine.sampleFrame(IntArray(0), 10, 0, 0, 0L))
        assertFalse(engine.sampleFrame(IntArray(0), -4, -4, 0, 0L))
        assertFalse(engine.sampleFrame(IntArray(99), 10, 10, 0, 0L))
        assertFalse(engine.hasFrame)
        assertEquals(0, engine.contentWidth)
        assertEquals(0, engine.contentHeight)

        engine.sampleFrame(solidFrame(8, 4, argb(90, 90, 90)), 8, 4, 0, 5L)
        assertTrue(engine.hasFrame)
        assertEquals(8, engine.contentWidth)
        // Invalid later call must not clobber bounds or history.
        assertFalse(engine.sampleFrame(IntArray(5), 4, 4, 0, 6L))
        assertEquals(8, engine.contentWidth)
        assertEquals(4, engine.contentHeight)
        assertEquals(5L, engine.lastTimestampNanos)
    }

    @Test
    fun configSanitization_handlesNonFiniteAndOutOfRangeValues() {
        val raw = AmbilightConfig(
            maxLuminance = Float.NaN,
            maxSaturation = -2f,
            attackTimeConstantSec = 0f,
            releaseTimeConstantSec = Float.POSITIVE_INFINITY,
            dimmingAttenuationPerLevel = 5f,
            blackBarThreshold = -1f,
            blackBarCoverage = 0f,
            maxBarFraction = 9f,
        )
        val engine = ReactiveAmbilightEngine(raw)
        val clean = engine.config
        assertEquals(AmbilightConfig.DEFAULT_MAX_LUMINANCE, clean.maxLuminance, 0f)
        assertEquals(0f, clean.maxSaturation, 0f)
        assertEquals(0.001f, clean.attackTimeConstantSec, 0f)
        assertEquals(AmbilightConfig.DEFAULT_RELEASE_TIME_CONSTANT_SEC, clean.releaseTimeConstantSec, 0f)
        assertEquals(0.2f, clean.dimmingAttenuationPerLevel, 0f)
        assertEquals(0f, clean.blackBarThreshold, 0f)
        assertEquals(0.5f, clean.blackBarCoverage, 0f)
        assertEquals(0.49f, clean.maxBarFraction, 0f)

        val frame = solidFrame(32, 18, argb(120, 100, 90))
        engine.sampleFrame(frame, 32, 18, 0, 0L)
        engine.sampleFrame(frame, 32, 18, 0, 16_000_000L)
        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertTrue(engine.zoneLuminance(zone) >= 0f)
            assertTrue(engine.zoneLuminance(zone) <= 1f)
            assertTrue(engine.zoneSaturation(zone) <= 1f)
        }
    }

    @Test
    fun reset_clearsHistoryBarsAndSignalAndSnapsNextFrame() {
        val engine = ReactiveAmbilightEngine()
        val width = 80
        val height = 45
        val letterboxed = IntArray(width * height) { i ->
            val y = i / width
            if (y in 10 until 35) argb(100, 120, 140) else 0xFF000000.toInt()
        }
        engine.dimmingLevel = 2
        engine.sampleFrame(letterboxed, width, height, 0L)
        assertTrue(engine.hasFrame)
        assertTrue(engine.hasLetterboxBars)
        assertTrue(engine.hasSignal)

        engine.reset()
        assertFalse(engine.hasFrame)
        assertFalse(engine.hasSignal)
        assertFalse(engine.hasAnyBars)
        assertEquals(0, engine.contentWidth)
        assertEquals(0, engine.contentHeight)
        assertEquals(0L, engine.lastTimestampNanos)
        // Dim level survives reset.
        assertEquals(2, engine.dimmingLevel)
        for (zone in 0 until ReactiveAmbilightEngine.ZONE_COUNT) {
            assertEquals(0xFF000000.toInt(), engine.zoneArgb(zone))
        }

        val next = solidFrame(width, height, argb(160, 120, 100))
        engine.sampleFrame(next, width, height, 0L)
        assertTrue(engine.hasSignal)
        assertFalse(engine.hasLetterboxBars)
        val rgb = FloatArray(3)
        engine.zoneRgb(0, rgb)
        assertEquals((160f / 255f) * 0.8f, rgb[0], 2e-3f)
        assertEquals((120f / 255f) * 0.8f, rgb[1], 2e-3f)
        assertEquals((100f / 255f) * 0.8f, rgb[2], 2e-3f)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun solidFrame(width: Int, height: Int, color: Int): IntArray =
        IntArray(width * height) { color }

    private fun luma(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b
}
