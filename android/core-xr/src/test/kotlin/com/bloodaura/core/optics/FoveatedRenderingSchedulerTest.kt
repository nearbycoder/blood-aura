package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.ThermalBand
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoveatedRenderingSchedulerTest {

    private val scheduler = FoveatedRenderingScheduler()
    private val json = Json { encodeDefaults = true }

    private val panelRect = PixelRect(0, 0, 1920, 1200)

    private fun planForTier(tier: FoveationTier): FoveationPlan = when (tier) {
        FoveationTier.OFF -> scheduler.computePlan(FoveationPreset.OFF)
        FoveationTier.LIGHT -> scheduler.computePlan(FoveationPreset.BALANCED)
        FoveationTier.MODERATE -> scheduler.computePlan(FoveationPreset.PERFORMANCE_120HZ)
        FoveationTier.AGGRESSIVE -> scheduler.computePlan(FoveationPreset.THERMAL_SAVER)
    }

    private fun assertClose(
        expected: Float,
        actual: Float,
        delta: Float = 1e-3f,
        message: String = "",
    ) {
        assertEquals(message, expected, actual, delta)
    }

    private fun assertZonePartition(plan: FoveationPlan) {
        assertEquals("plan must expose exactly three zones", 3, plan.zones.size)
        assertEquals(
            listOf(
                FoveationZone.INNER_GAZE,
                FoveationZone.MID_RING,
                FoveationZone.OUTER_PERIPHERY,
            ),
            plan.zones.map { it.zone },
        )

        var totalArea = 0L
        for (zone in plan.zones) {
            assertTrue("zone ${zone.zone} must have at least one rect", zone.rects.isNotEmpty())

            var zoneArea = 0L
            for (rect in zone.rects) {
                assertFalse("zone ${zone.zone} contains an empty rect", rect.isEmpty)
                assertTrue("left in bounds: $rect", rect.left >= panelRect.left)
                assertTrue("top in bounds: $rect", rect.top >= panelRect.top)
                assertTrue("right in bounds: $rect", rect.right <= panelRect.right)
                assertTrue("bottom in bounds: $rect", rect.bottom <= panelRect.bottom)
                assertEquals("tile aligned left: $rect", 0, rect.left % 16)
                assertEquals("tile aligned top: $rect", 0, rect.top % 16)
                assertEquals("tile aligned right: $rect", 0, rect.right % 16)
                assertEquals("tile aligned bottom: $rect", 0, rect.bottom % 16)
                zoneArea += rect.areaPixels
            }
            assertEquals(
                "zone ${zone.zone} area must equal sum of its rects",
                zone.areaPixelsPerEye,
                zoneArea,
            )

            for (i in zone.rects.indices) {
                for (j in i + 1 until zone.rects.size) {
                    assertFalse(
                        "rects within ${zone.zone} overlap: ${zone.rects[i]} / ${zone.rects[j]}",
                        zone.rects[i].intersects(zone.rects[j]),
                    )
                }
            }

            assertEquals(
                "zone ${zone.zone} shaded pixels must be area / divisor",
                zone.areaPixelsPerEye / zone.shadingRate.divisor.toLong(),
                zone.shadedPixelsPerEye,
            )
            assertClose(zone.shadingRate.shadedFraction, zone.shadedFraction, 1e-6f)
            assertEquals(zone.areaPixelsPerEye * 2L, zone.areaPixelsTotal)
            assertEquals(zone.shadedPixelsPerEye * 2L, zone.shadedPixelsTotal)

            totalArea += zone.areaPixelsPerEye
        }

        val allRects = plan.zones.flatMap { it.rects }
        for (i in allRects.indices) {
            for (j in i + 1 until allRects.size) {
                assertFalse(
                    "rects across zones overlap: ${allRects[i]} / ${allRects[j]}",
                    allRects[i].intersects(allRects[j]),
                )
            }
        }

        assertEquals("zones must cover the whole panel", panelRect.areaPixels, totalArea)
        assertEquals(AuraHardwareProfile.PIXELS_PER_EYE.toLong(), totalArea)
        assertEquals(totalArea, plan.fullRatePixelsPerEye)
        assertEquals(totalArea * 2L, plan.fullRatePixelsTotal)
        assertEquals(AuraHardwareProfile.PIXELS_TOTAL.toLong(), plan.fullRatePixelsTotal)

        val shadedSum = plan.zones.sumOf { it.shadedPixelsPerEye }
        assertEquals(shadedSum, plan.shadedPixelsPerEye)
        assertEquals(shadedSum * 2L, plan.shadedPixelsTotal)
        assertEquals(plan.fullRatePixelsPerEye - plan.shadedPixelsPerEye, plan.savedPixelsPerEye)
        assertEquals(plan.fullRatePixelsTotal - plan.shadedPixelsTotal, plan.savedPixelsTotal)

        val expectedSavings =
            ((plan.fullRatePixelsPerEye - plan.shadedPixelsPerEye).toDouble() * 100.0 /
                plan.fullRatePixelsPerEye.toDouble()).toFloat()
        assertClose(expectedSavings, plan.savingsPercent, 1e-4f)
        assertClose(
            plan.shadedPixelsPerEye.toFloat() / plan.fullRatePixelsPerEye.toFloat(),
            plan.shadedFraction,
            1e-6f,
        )

        // Inner zone is always a single rectangle; rings are bounded by the
        // next-larger rectangle and sit inside the panel.
        val inner = plan.innerZone!!
        val mid = plan.midZone!!
        val outer = plan.outerZone!!
        assertEquals(1, inner.rects.size)
        assertNotNull(mid.rects.firstOrNull())
        assertNotNull(outer.rects.firstOrNull())

        val innerRect = inner.rects.single()
        val midLeft = mid.rects.minOf { it.left }
        val midTop = mid.rects.minOf { it.top }
        val midRight = mid.rects.maxOf { it.right }
        val midBottom = mid.rects.maxOf { it.bottom }
        assertTrue("inner left >= mid left", innerRect.left >= midLeft)
        assertTrue("inner top >= mid top", innerRect.top >= midTop)
        assertTrue("inner right <= mid right", innerRect.right <= midRight)
        assertTrue("inner bottom <= mid bottom", innerRect.bottom <= midBottom)
    }

    // ── Enum, rate and hardware contract ───────────────────────────────────

    @Test
    fun presetContractsMatchDocumentedTargetsAndEnvelopes() {
        assertEquals("Off", FoveationPreset.OFF.label)
        assertEquals(90, FoveationPreset.OFF.targetRefreshHz)
        assertEquals(FoveationTier.OFF, FoveationPreset.OFF.baseTier)
        assertEquals(FoveationTier.OFF, FoveationPreset.OFF.minTier)
        assertEquals(FoveationTier.OFF, FoveationPreset.OFF.maxTier)

        assertEquals("Balanced", FoveationPreset.BALANCED.label)
        assertEquals(90, FoveationPreset.BALANCED.targetRefreshHz)
        assertEquals(FoveationTier.LIGHT, FoveationPreset.BALANCED.baseTier)
        assertEquals(FoveationTier.LIGHT, FoveationPreset.BALANCED.minTier)
        assertEquals(FoveationTier.AGGRESSIVE, FoveationPreset.BALANCED.maxTier)

        assertEquals("Performance 120 Hz", FoveationPreset.PERFORMANCE_120HZ.label)
        assertEquals(120, FoveationPreset.PERFORMANCE_120HZ.targetRefreshHz)
        assertEquals(FoveationTier.MODERATE, FoveationPreset.PERFORMANCE_120HZ.baseTier)
        assertEquals(FoveationTier.LIGHT, FoveationPreset.PERFORMANCE_120HZ.minTier)
        assertEquals(FoveationTier.AGGRESSIVE, FoveationPreset.PERFORMANCE_120HZ.maxTier)

        assertEquals("Thermal Saver", FoveationPreset.THERMAL_SAVER.label)
        assertEquals(72, FoveationPreset.THERMAL_SAVER.targetRefreshHz)
        assertEquals(FoveationTier.AGGRESSIVE, FoveationPreset.THERMAL_SAVER.baseTier)
        assertEquals(FoveationTier.MODERATE, FoveationPreset.THERMAL_SAVER.minTier)
        assertEquals(FoveationTier.AGGRESSIVE, FoveationPreset.THERMAL_SAVER.maxTier)

        assertEquals(listOf(0, 1, 2, 3), FoveationTier.entries.map { it.level })
        assertClose(0f, FoveationTier.OFF.aggressiveness, 0f)
        assertClose(1f / 3f, FoveationTier.LIGHT.aggressiveness, 0f)
        assertClose(2f / 3f, FoveationTier.MODERATE.aggressiveness, 0f)
        assertClose(1f, FoveationTier.AGGRESSIVE.aggressiveness, 0f)
    }

    @Test
    fun shadingRateArithmetic() {
        assertEquals("1x1", VrsShadingRate.RATE_1X1.code)
        assertEquals(1, VrsShadingRate.RATE_1X1.horizontalPixels)
        assertEquals(1, VrsShadingRate.RATE_1X1.verticalPixels)
        assertEquals(1, VrsShadingRate.RATE_1X1.divisor)
        assertClose(1f, VrsShadingRate.RATE_1X1.shadedFraction, 0f)
        assertClose(1f, VrsShadingRate.RATE_1X1.linearScaleX, 0f)
        assertClose(1f, VrsShadingRate.RATE_1X1.linearScaleY, 0f)

        assertEquals("2x1", VrsShadingRate.RATE_2X1.code)
        assertEquals(2, VrsShadingRate.RATE_2X1.divisor)
        assertClose(0.5f, VrsShadingRate.RATE_2X1.shadedFraction, 0f)
        assertClose(0.5f, VrsShadingRate.RATE_2X1.linearScaleX, 0f)
        assertClose(1f, VrsShadingRate.RATE_2X1.linearScaleY, 0f)

        assertEquals("2x2", VrsShadingRate.RATE_2X2.code)
        assertEquals(4, VrsShadingRate.RATE_2X2.divisor)
        assertClose(0.25f, VrsShadingRate.RATE_2X2.shadedFraction, 0f)
        assertClose(0.5f, VrsShadingRate.RATE_2X2.linearScaleX, 0f)
        assertClose(0.5f, VrsShadingRate.RATE_2X2.linearScaleY, 0f)

        assertEquals("4x2", VrsShadingRate.RATE_4X2.code)
        assertEquals(8, VrsShadingRate.RATE_4X2.divisor)
        assertClose(0.125f, VrsShadingRate.RATE_4X2.shadedFraction, 0f)
        assertClose(0.25f, VrsShadingRate.RATE_4X2.linearScaleX, 0f)
        assertClose(0.5f, VrsShadingRate.RATE_4X2.linearScaleY, 0f)
    }

    @Test
    fun panelConstantsMatchAuraHardwareProfile() {
        assertEquals(1920, FoveatedRenderingScheduler.PANEL_WIDTH_PX)
        assertEquals(1200, FoveatedRenderingScheduler.PANEL_HEIGHT_PX)
        assertEquals(AuraHardwareProfile.RESOLUTION_PER_EYE_W, FoveatedRenderingScheduler.PANEL_WIDTH_PX)
        assertEquals(AuraHardwareProfile.RESOLUTION_PER_EYE_H, FoveatedRenderingScheduler.PANEL_HEIGHT_PX)
        assertEquals(2_304_000, FoveatedRenderingScheduler.PANEL_PIXELS_PER_EYE)
        assertEquals(AuraHardwareProfile.PIXELS_PER_EYE, FoveatedRenderingScheduler.PANEL_PIXELS_PER_EYE)
        assertEquals(4_608_000, FoveatedRenderingScheduler.PANEL_PIXELS_TOTAL)
        assertEquals(AuraHardwareProfile.PIXELS_TOTAL, FoveatedRenderingScheduler.PANEL_PIXELS_TOTAL)
        assertEquals(16, FoveatedRenderingScheduler.VRS_TILE_SIZE_PX)
        assertEquals(2L, FoveatedRenderingScheduler.EYE_COUNT)
        assertClose(0.20f, FoveatedRenderingScheduler.NOMINAL_HEADROOM_FRACTION, 0f)
        assertClose(0.25f, FoveatedRenderingScheduler.COMFORTABLE_HEADROOM_FRACTION, 0f)
        assertClose(0.10f, FoveatedRenderingScheduler.HEALTHY_HEADROOM_FRACTION, 0f)
        assertClose(0.15f, FoveatedRenderingScheduler.OVER_BUDGET_PRESSURE_FRACTION, 0f)

        assertEquals(120 * 16, FoveatedRenderingScheduler.PANEL_WIDTH_PX)
        assertEquals(75 * 16, FoveatedRenderingScheduler.PANEL_HEIGHT_PX)
    }

    @Test
    fun targetFrameTimeMatchesRefreshBudgets() {
        assertClose(1000f / 90f, scheduler.targetFrameTimeMs(FoveationPreset.OFF))
        assertClose(1000f / 90f, scheduler.targetFrameTimeMs(FoveationPreset.BALANCED))
        assertClose(1000f / 120f, scheduler.targetFrameTimeMs(FoveationPreset.PERFORMANCE_120HZ))
        assertClose(1000f / 72f, scheduler.targetFrameTimeMs(FoveationPreset.THERMAL_SAVER))

        for (preset in FoveationPreset.entries) {
            val plan = scheduler.computePlan(preset)
            assertEquals(preset, plan.preset)
            assertEquals(preset.targetRefreshHz, plan.targetRefreshHz)
            assertClose(1000f / preset.targetRefreshHz.toFloat(), plan.targetFrameTimeMs, 1e-4f)
            assertClose(scheduler.targetFrameTimeMs(preset), plan.targetFrameTimeMs, 1e-4f)
        }
    }

    // ── Gaze sanitisation & clamping ────────────────────────────────────────

    @Test
    fun sanitizeGazeClampsFiniteValuesAndCentresNonFiniteOnes() {
        assertEquals(0.5f, FoveatedRenderingScheduler.sanitizeGaze(0.5f), 0f)
        assertEquals(0.25f, FoveatedRenderingScheduler.sanitizeGaze(0.25f), 0f)
        assertEquals(0f, FoveatedRenderingScheduler.sanitizeGaze(0f), 0f)
        assertEquals(1f, FoveatedRenderingScheduler.sanitizeGaze(1f), 0f)
        assertEquals(0f, FoveatedRenderingScheduler.sanitizeGaze(-0.001f), 0f)
        assertEquals(1f, FoveatedRenderingScheduler.sanitizeGaze(1.001f), 0f)
        assertEquals(0f, FoveatedRenderingScheduler.sanitizeGaze(-1000f), 0f)
        assertEquals(1f, FoveatedRenderingScheduler.sanitizeGaze(1000f), 0f)
        assertEquals(0.5f, FoveatedRenderingScheduler.sanitizeGaze(Float.NaN), 0f)
        assertEquals(0.5f, FoveatedRenderingScheduler.sanitizeGaze(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0.5f, FoveatedRenderingScheduler.sanitizeGaze(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun planClampsOutOfRangeGazeCoordinates() {
        val leftTop = scheduler.computePlan(
            preset = FoveationPreset.BALANCED,
            gazeX = -3f,
            gazeY = -0.5f,
        )
        assertEquals(0f, leftTop.gazeX, 0f)
        assertEquals(0f, leftTop.gazeY, 0f)

        val rightBottom = scheduler.computePlan(
            preset = FoveationPreset.BALANCED,
            gazeX = 4f,
            gazeY = 12f,
        )
        assertEquals(1f, rightBottom.gazeX, 0f)
        assertEquals(1f, rightBottom.gazeY, 0f)

        val nanPlan = scheduler.computePlan(
            preset = FoveationPreset.BALANCED,
            gazeX = Float.NaN,
            gazeY = Float.POSITIVE_INFINITY,
        )
        assertEquals(0.5f, nanPlan.gazeX, 0f)
        assertEquals(0.5f, nanPlan.gazeY, 0f)

        assertZonePartition(leftTop)
        assertZonePartition(rightBottom)
        assertZonePartition(nanPlan)
    }

    // ── Exact zone geometry, rates and shaded-pixel savings ────────────────

    @Test
    fun lightTierGeometryRatesAndExactSavings() {
        val plan = scheduler.computePlan(FoveationPreset.BALANCED)
        assertEquals(FoveationTier.LIGHT, plan.tier)
        assertTrue(plan.isEnabled)
        assertEquals(FoveationPreset.BALANCED, plan.preset)
        assertEquals(ThermalBand.NOMINAL, plan.thermalBand)
        assertClose(32f, plan.innerPpd, 0f)
        assertEquals(AuraHardwareProfile.PPD, plan.innerPpd, 0f)
        assertZonePartition(plan)

        val inner = plan.innerZone!!
        val mid = plan.midZone!!
        val outer = plan.outerZone!!
        assertEquals(VrsShadingRate.RATE_1X1, inner.shadingRate)
        assertEquals(VrsShadingRate.RATE_2X1, mid.shadingRate)
        assertEquals(VrsShadingRate.RATE_2X2, outer.shadingRate)
        assertClose(1.0f, inner.multiResolutionScale, 0f)
        assertClose(0.75f, mid.multiResolutionScale, 0f)
        assertClose(0.5f, outer.multiResolutionScale, 0f)

        // 82×51 tiles inner, 108×68 tiles mid, remainder outer.
        val innerRect = inner.rects.single()
        assertEquals(82 * 16, innerRect.width)
        assertEquals(51 * 16, innerRect.height)
        assertEquals(4182L * 256L, inner.areaPixelsPerEye)
        assertEquals(1_070_592L, inner.areaPixelsPerEye)
        assertEquals(1_070_592L, inner.shadedPixelsPerEye)

        assertEquals(7344L * 256L, mid.areaPixelsPerEye + inner.areaPixelsPerEye)
        assertEquals(1_880_064L, mid.areaPixelsPerEye + inner.areaPixelsPerEye)
        assertEquals(3162L * 256L, mid.areaPixelsPerEye)
        assertEquals(809_472L, mid.areaPixelsPerEye)
        assertEquals(404_736L, mid.shadedPixelsPerEye)

        assertEquals(1656L * 256L, outer.areaPixelsPerEye)
        assertEquals(423_936L, outer.areaPixelsPerEye)
        assertEquals(105_984L, outer.shadedPixelsPerEye)

        assertEquals(1_581_312L, plan.shadedPixelsPerEye)
        assertEquals(3_162_624L, plan.shadedPixelsTotal)
        assertEquals(2_304_000L, plan.fullRatePixelsPerEye)
        assertEquals(4_608_000L, plan.fullRatePixelsTotal)
        assertEquals(722_688L, plan.savedPixelsPerEye)
        assertEquals(1_445_376L, plan.savedPixelsTotal)
        assertClose(31.366667f, plan.savingsPercent, 0.001f)
        assertTrue(plan.savingsPercent in 30f..48f)
        assertClose(1f / 3f, plan.aggressiveness, 0f)
        assertClose(0.6863333f, plan.shadedFraction, 1e-5f)
    }

    @Test
    fun moderateTierGeometryRatesAndExactSavings() {
        val plan = scheduler.computePlan(FoveationPreset.PERFORMANCE_120HZ)
        assertEquals(FoveationTier.MODERATE, plan.tier)
        assertTrue(plan.isEnabled)
        assertClose(32f, plan.innerPpd, 0f)
        assertZonePartition(plan)

        val inner = plan.innerZone!!
        val mid = plan.midZone!!
        val outer = plan.outerZone!!
        assertEquals(VrsShadingRate.RATE_1X1, inner.shadingRate)
        assertEquals(VrsShadingRate.RATE_2X2, mid.shadingRate)
        assertEquals(VrsShadingRate.RATE_2X2, outer.shadingRate)
        assertClose(1.0f, inner.multiResolutionScale, 0f)
        assertClose(0.75f, mid.multiResolutionScale, 0f)
        assertClose(0.5f, outer.multiResolutionScale, 0f)

        // 79×50 tiles inner, 110×69 tiles mid, remainder outer.
        val innerRect = inner.rects.single()
        assertEquals(79 * 16, innerRect.width)
        assertEquals(50 * 16, innerRect.height)
        assertEquals(1_011_200L, inner.areaPixelsPerEye)
        assertEquals(1_011_200L, inner.shadedPixelsPerEye)

        assertEquals(7590L * 256L, mid.areaPixelsPerEye + inner.areaPixelsPerEye)
        assertEquals(1_943_040L, mid.areaPixelsPerEye + inner.areaPixelsPerEye)
        assertEquals(3640L * 256L, mid.areaPixelsPerEye)
        assertEquals(931_840L, mid.areaPixelsPerEye)
        assertEquals(232_960L, mid.shadedPixelsPerEye)

        assertEquals(1410L * 256L, outer.areaPixelsPerEye)
        assertEquals(360_960L, outer.areaPixelsPerEye)
        assertEquals(90_240L, outer.shadedPixelsPerEye)

        assertEquals(1_334_400L, plan.shadedPixelsPerEye)
        assertEquals(2_668_800L, plan.shadedPixelsTotal)
        assertEquals(969_600L, plan.savedPixelsPerEye)
        assertClose(42.083333f, plan.savingsPercent, 0.001f)
        assertTrue(plan.savingsPercent in 30f..48f)
        assertClose(2f / 3f, plan.aggressiveness, 0f)
    }

    @Test
    fun aggressiveTierGeometryRatesAndExactSavings() {
        val plan = scheduler.computePlan(FoveationPreset.THERMAL_SAVER)
        assertEquals(FoveationTier.AGGRESSIVE, plan.tier)
        assertTrue(plan.isEnabled)
        assertClose(32f, plan.innerPpd, 0f)
        assertZonePartition(plan)

        val inner = plan.innerZone!!
        val mid = plan.midZone!!
        val outer = plan.outerZone!!
        assertEquals(VrsShadingRate.RATE_1X1, inner.shadingRate)
        assertEquals(VrsShadingRate.RATE_2X2, mid.shadingRate)
        assertEquals(VrsShadingRate.RATE_4X2, outer.shadingRate)
        assertClose(1.0f, inner.multiResolutionScale, 0f)
        assertClose(0.75f, mid.multiResolutionScale, 0f)
        assertClose(0.5f, outer.multiResolutionScale, 0f)

        // 79×50 tiles inner, 113×71 tiles mid, remainder outer.
        val innerRect = inner.rects.single()
        assertEquals(79 * 16, innerRect.width)
        assertEquals(50 * 16, innerRect.height)
        assertEquals(1_011_200L, inner.areaPixelsPerEye)
        assertEquals(1_011_200L, inner.shadedPixelsPerEye)

        assertEquals(8023L * 256L, mid.areaPixelsPerEye + inner.areaPixelsPerEye)
        assertEquals(2_053_888L, mid.areaPixelsPerEye + inner.areaPixelsPerEye)
        assertEquals(4073L * 256L, mid.areaPixelsPerEye)
        assertEquals(1_042_688L, mid.areaPixelsPerEye)
        assertEquals(260_672L, mid.shadedPixelsPerEye)

        assertEquals(977L * 256L, outer.areaPixelsPerEye)
        assertEquals(250_112L, outer.areaPixelsPerEye)
        assertEquals(31_264L, outer.shadedPixelsPerEye)

        assertEquals(1_303_136L, plan.shadedPixelsPerEye)
        assertEquals(2_606_272L, plan.shadedPixelsTotal)
        assertEquals(1_000_864L, plan.savedPixelsPerEye)
        assertClose(43.440277f, plan.savingsPercent, 0.001f)
        assertTrue(plan.savingsPercent in 30f..48f)
        assertClose(1f, plan.aggressiveness, 0f)
    }

    @Test
    fun savingsStrictlyIncreaseAcrossNonOffTiersAndStayInExpectedBand() {
        val light = planForTier(FoveationTier.LIGHT)
        val moderate = planForTier(FoveationTier.MODERATE)
        val aggressive = planForTier(FoveationTier.AGGRESSIVE)

        assertTrue(light.savingsPercent < moderate.savingsPercent)
        assertTrue(moderate.savingsPercent < aggressive.savingsPercent)
        assertTrue(light.shadedPixelsPerEye > moderate.shadedPixelsPerEye)
        assertTrue(moderate.shadedPixelsPerEye > aggressive.shadedPixelsPerEye)
        assertTrue(light.savedPixelsPerEye < moderate.savedPixelsPerEye)
        assertTrue(moderate.savedPixelsPerEye < aggressive.savedPixelsPerEye)

        for (tier in listOf(FoveationTier.LIGHT, FoveationTier.MODERATE, FoveationTier.AGGRESSIVE)) {
            val plan = planForTier(tier)
            assertTrue("$tier savings below 30%", plan.savingsPercent >= 30f)
            assertTrue("$tier savings above 48%", plan.savingsPercent <= 48f)
            assertZonePartition(plan)
            assertEquals(VrsShadingRate.RATE_1X1, plan.innerZone!!.shadingRate)
            assertClose(32f, plan.innerPpd, 0f)
            assertEquals(1, plan.innerZone!!.rects.size)
        }
    }

    @Test
    fun offPresetNeverFoveatesAcrossInputs() {
        val target = 1000f / 90f
        val frameTimes = listOf(
            Float.NaN,
            0f,
            -5f,
            100f,
            target * 0.5f,
            target,
            target * 2f,
        )
        for (frameTime in frameTimes) {
            for (gaze in listOf(-1f, 0f, 0.5f, 1f, Float.NaN)) {
                for (thermal in ThermalBand.entries) {
                    val plan = scheduler.computePlan(
                        preset = FoveationPreset.OFF,
                        gazeX = gaze,
                        gazeY = gaze,
                        frameTimeMs = frameTime,
                        thermalBand = thermal,
                    )
                    assertEquals(FoveationTier.OFF, plan.tier)
                    assertFalse(plan.isEnabled)
                    assertClose(0f, plan.savingsPercent, 0f)
                    assertClose(1f, plan.shadedFraction, 0f)
                    assertClose(0f, plan.aggressiveness, 0f)
                    assertEquals(plan.fullRatePixelsPerEye, plan.shadedPixelsPerEye)
                    assertEquals(plan.fullRatePixelsTotal, plan.shadedPixelsTotal)
                    assertEquals(0L, plan.savedPixelsPerEye)
                    assertEquals(0L, plan.savedPixelsTotal)
                    assertEquals(32f, plan.innerPpd, 0f)
                    assertEquals(thermal, plan.thermalBand)
                    for (zone in plan.zones) {
                        assertEquals(VrsShadingRate.RATE_1X1, zone.shadingRate)
                        assertClose(1.0f, zone.multiResolutionScale, 0f)
                        assertEquals(zone.areaPixelsPerEye, zone.shadedPixelsPerEye)
                    }
                    assertZonePartition(plan)
                }
            }
        }
    }

    // ── Geometry behaviour with gaze ────────────────────────────────────────

    @Test
    fun zoneAreasAndSavingsAreGazeIndependentWhileZonesFollowGaze() {
        val gazes = listOf(
            -1f to -1f,
            0f to 0f,
            0.25f to 0.75f,
            0.5f to 0.5f,
            0.75f to 0.25f,
            1f to 1f,
            2f to 2f,
            Float.NaN to Float.NaN,
        )
        for (preset in FoveationPreset.entries) {
            val plans = gazes.map { (x, y) -> scheduler.computePlan(preset, gazeX = x, gazeY = y) }
            val baseline = plans.first()
            for (plan in plans) {
                assertEquals(baseline.tier, plan.tier)
                assertClose(baseline.savingsPercent, plan.savingsPercent, 1e-4f)
                assertEquals(baseline.shadedPixelsPerEye, plan.shadedPixelsPerEye)
                assertEquals(baseline.fullRatePixelsPerEye, plan.fullRatePixelsPerEye)
                for (i in baseline.zones.indices) {
                    assertEquals(
                        baseline.zones[i].areaPixelsPerEye,
                        plan.zones[i].areaPixelsPerEye,
                    )
                    assertEquals(
                        baseline.zones[i].shadedPixelsPerEye,
                        plan.zones[i].shadedPixelsPerEye,
                    )
                    assertEquals(baseline.zones[i].shadingRate, plan.zones[i].shadingRate)
                }
                assertZonePartition(plan)
            }
        }

        // Gaze left vs right must move the zones monotonically.
        val left = scheduler.computePlan(FoveationPreset.BALANCED, gazeX = 0.1f, gazeY = 0.3f)
        val right = scheduler.computePlan(FoveationPreset.BALANCED, gazeX = 0.9f, gazeY = 0.3f)
        val leftInner = left.innerZone!!.rects.single()
        val rightInner = right.innerZone!!.rects.single()
        assertTrue(leftInner.left < rightInner.left)
        assertTrue(leftInner.right < rightInner.right)
        assertTrue(left.midZone!!.rects.minOf { it.left } < right.midZone!!.rects.minOf { it.left })
        assertEquals(leftInner.top, rightInner.top)
        assertEquals(leftInner.bottom, rightInner.bottom)

        val top = scheduler.computePlan(FoveationPreset.BALANCED, gazeX = 0.5f, gazeY = 0.1f)
        val bottom = scheduler.computePlan(FoveationPreset.BALANCED, gazeX = 0.5f, gazeY = 0.9f)
        assertTrue(top.innerZone!!.rects.single().top < bottom.innerZone!!.rects.single().top)
        assertTrue(top.innerZone!!.rects.single().bottom < bottom.innerZone!!.rects.single().bottom)
        assertEquals(top.innerZone!!.rects.single().left, bottom.innerZone!!.rects.single().left)
    }

    @Test
    fun extremeGazeClampsZoneRectanglesInsidePanelWithoutShrinkingInnerZone() {
        for (preset in FoveationPreset.entries) {
            val center = scheduler.computePlan(preset, gazeX = 0.5f, gazeY = 0.5f)
            val innerWidth = center.innerZone!!.rects.single().width
            val innerHeight = center.innerZone!!.rects.single().height

            val leftTop = scheduler.computePlan(preset, gazeX = 0f, gazeY = 0f)
            val leftInner = leftTop.innerZone!!.rects.single()
            assertEquals(0, leftInner.left)
            assertEquals(0, leftInner.top)
            assertEquals(innerWidth, leftInner.width)
            assertEquals(innerHeight, leftInner.height)
            assertEquals(0, leftTop.midZone!!.rects.minOf { it.left })
            assertEquals(0, leftTop.midZone!!.rects.minOf { it.top })
            assertZonePartition(leftTop)

            val rightBottom = scheduler.computePlan(preset, gazeX = 1f, gazeY = 1f)
            val rightInner = rightBottom.innerZone!!.rects.single()
            assertEquals(1920, rightInner.right)
            assertEquals(1200, rightInner.bottom)
            assertEquals(innerWidth, rightInner.width)
            assertEquals(innerHeight, rightInner.height)
            assertEquals(1920, rightBottom.midZone!!.rects.maxOf { it.right })
            assertEquals(1200, rightBottom.midZone!!.rects.maxOf { it.bottom })
            assertZonePartition(rightBottom)
        }
    }

    @Test
    fun centeredBalancedPlanUsesExpectedTileAlignedRects() {
        val plan = scheduler.computePlan(FoveationPreset.BALANCED, gazeX = 0.5f, gazeY = 0.5f)
        assertEquals(FoveationTier.LIGHT, plan.tier)

        val innerRect = plan.innerZone!!.rects.single()
        assertEquals(PixelRect(304, 192, 1616, 1008), innerRect)

        val midRects = plan.midZone!!.rects
        assertEquals(96, midRects.minOf { it.left })
        assertEquals(64, midRects.minOf { it.top })
        assertEquals(1824, midRects.maxOf { it.right })
        assertEquals(1152, midRects.maxOf { it.bottom })
        assertEquals(4, midRects.size)

        val outerRects = plan.outerZone!!.rects
        assertEquals(0, outerRects.minOf { it.left })
        assertEquals(0, outerRects.minOf { it.top })
        assertEquals(1920, outerRects.maxOf { it.right })
        assertEquals(1200, outerRects.maxOf { it.bottom })
        assertEquals(4, outerRects.size)
    }

    // ── Dynamic adaptation: presets, frame-time headroom & thermal ─────────

    @Test
    fun headroomPressureThresholds() {
        val s = FoveatedRenderingScheduler
        assertEquals(-1, s.pressureForHeadroom(0.75f))
        assertEquals(-1, s.pressureForHeadroom(0.25f))
        assertEquals(0, s.pressureForHeadroom(0.249f))
        assertEquals(0, s.pressureForHeadroom(0.20f))
        assertEquals(0, s.pressureForHeadroom(0.10f))
        assertEquals(1, s.pressureForHeadroom(0.099f))
        assertEquals(1, s.pressureForHeadroom(0.0f))
        assertEquals(2, s.pressureForHeadroom(-0.001f))
        assertEquals(2, s.pressureForHeadroom(-0.15f))
        assertEquals(3, s.pressureForHeadroom(-0.1501f))
        assertEquals(3, s.pressureForHeadroom(-0.50f))
        assertEquals(3, s.pressureForHeadroom(-10f))
        assertEquals(0, s.pressureForHeadroom(Float.NaN))
        assertEquals(0, s.pressureForHeadroom(Float.POSITIVE_INFINITY))
        assertEquals(0, s.pressureForHeadroom(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun thermalPressureMapping() {
        assertEquals(0, FoveatedRenderingScheduler.pressureForThermal(ThermalBand.NOMINAL))
        assertEquals(1, FoveatedRenderingScheduler.pressureForThermal(ThermalBand.WARM))
        assertEquals(2, FoveatedRenderingScheduler.pressureForThermal(ThermalBand.HOT))
        assertEquals(3, FoveatedRenderingScheduler.pressureForThermal(ThermalBand.CRITICAL))
    }

    @Test
    fun balancedPresetAdaptsFromHeadroomAndThermal() {
        val target = 1000f / 90f
        fun planAt(frameTime: Float, thermal: ThermalBand = ThermalBand.NOMINAL) =
            scheduler.computePlan(
                preset = FoveationPreset.BALANCED,
                frameTimeMs = frameTime,
                thermalBand = thermal,
            )

        // Comfortable headroom: still floors at LIGHT because it is the preset minimum.
        assertEquals(FoveationTier.LIGHT, planAt(target * 0.5f).tier)
        assertClose(31.366667f, planAt(target * 0.5f).savingsPercent, 0.001f)
        // Healthy 20 % default headroom -> LIGHT.
        assertEquals(FoveationTier.LIGHT, planAt(target * 0.8f).tier)
        // Tight (< 10 % headroom) -> MODERATE.
        val tight = planAt(target * 0.95f)
        assertEquals(FoveationTier.MODERATE, tight.tier)
        assertClose(42.083333f, tight.savingsPercent, 0.001f)
        // Exactly on budget also counts as tight (zero headroom).
        val onBudget = planAt(target)
        assertEquals(FoveationTier.MODERATE, onBudget.tier)
        assertClose(0f, onBudget.headroomFraction, 1e-5f)
        // Over budget -> AGGRESSIVE.
        val over = planAt(target * 1.05f)
        assertEquals(FoveationTier.AGGRESSIVE, over.tier)
        assertClose(43.440277f, over.savingsPercent, 0.001f)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 1.15f).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 1.30f).tier)

        // Thermal escalation at nominal headroom.
        assertEquals(FoveationTier.LIGHT, planAt(target * 0.8f, ThermalBand.NOMINAL).tier)
        assertEquals(FoveationTier.MODERATE, planAt(target * 0.8f, ThermalBand.WARM).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.8f, ThermalBand.HOT).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.8f, ThermalBand.CRITICAL).tier)

        // Thermal stress dominates comfortable frame time so cooling never lowers fidelity.
        assertEquals(
            FoveationTier.MODERATE,
            scheduler.selectTier(FoveationPreset.BALANCED, 0.5f, ThermalBand.WARM),
        )
        assertEquals(
            FoveationTier.AGGRESSIVE,
            scheduler.selectTier(FoveationPreset.BALANCED, 0.5f, ThermalBand.HOT),
        )
        assertEquals(
            FoveationTier.AGGRESSIVE,
            scheduler.selectTier(FoveationPreset.BALANCED, 0.5f, ThermalBand.CRITICAL),
        )

        // Boundary checks for the preset envelope.
        assertEquals(FoveationTier.LIGHT, scheduler.selectTier(FoveationPreset.BALANCED, 0.25f))
        assertEquals(FoveationTier.LIGHT, scheduler.selectTier(FoveationPreset.BALANCED, 0.10f))
        assertEquals(FoveationTier.MODERATE, scheduler.selectTier(FoveationPreset.BALANCED, 0.099f))
        assertEquals(FoveationTier.MODERATE, scheduler.selectTier(FoveationPreset.BALANCED, 0f))
        assertEquals(FoveationTier.AGGRESSIVE, scheduler.selectTier(FoveationPreset.BALANCED, -0.001f))
        assertEquals(FoveationTier.AGGRESSIVE, scheduler.selectTier(FoveationPreset.BALANCED, -0.15f))
        assertEquals(FoveationTier.AGGRESSIVE, scheduler.selectTier(FoveationPreset.BALANCED, -0.151f))
    }

    @Test
    fun performance120PresetAdaptsFromHeadroomAndThermal() {
        val target = 1000f / 120f
        fun planAt(frameTime: Float, thermal: ThermalBand = ThermalBand.NOMINAL) =
            scheduler.computePlan(
                preset = FoveationPreset.PERFORMANCE_120HZ,
                frameTimeMs = frameTime,
                thermalBand = thermal,
            )

        // Base MODERATE at nominal headroom.
        val base = planAt(target * 0.8f)
        assertEquals(FoveationTier.MODERATE, base.tier)
        assertClose(42.083333f, base.savingsPercent, 0.001f)
        assertEquals(120, base.targetRefreshHz)
        assertClose(target, base.targetFrameTimeMs, 1e-4f)
        assertEquals(target * 0.8f, base.frameTimeMs, 1e-4f)

        // Ample headroom (> 25 %) relaxes 120 Hz to LIGHT.
        assertEquals(FoveationTier.LIGHT, planAt(target * 0.5f).tier)
        assertEquals(FoveationTier.LIGHT, planAt(target * 0.70f).tier)
        assertClose(31.366667f, planAt(target * 0.70f).savingsPercent, 0.001f)
        // 20 % headroom stays at base MODERATE.
        assertEquals(FoveationTier.MODERATE, planAt(target * 0.8f).tier)
        // Tight / on-budget frame pushes to AGGRESSIVE.
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.95f).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target).tier)
        // Over budget stays clamped at AGGRESSIVE.
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 1.5f).tier)
        assertClose(43.440277f, planAt(target * 1.5f).savingsPercent, 0.001f)

        // Thermal stress at nominal frame time.
        assertEquals(FoveationTier.MODERATE, planAt(target * 0.8f, ThermalBand.NOMINAL).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.8f, ThermalBand.WARM).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.8f, ThermalBand.HOT).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.8f, ThermalBand.CRITICAL).tier)

        // WARM overrides comfortable frame time; it never relaxes below MODERATE.
        assertEquals(
            FoveationTier.AGGRESSIVE,
            scheduler.selectTier(FoveationPreset.PERFORMANCE_120HZ, 0.5f, ThermalBand.WARM),
        )
        assertEquals(
            FoveationTier.LIGHT,
            scheduler.selectTier(FoveationPreset.PERFORMANCE_120HZ, 0.25f, ThermalBand.NOMINAL),
        )
        assertEquals(
            FoveationTier.MODERATE,
            scheduler.selectTier(FoveationPreset.PERFORMANCE_120HZ, 0.24f, ThermalBand.NOMINAL),
        )
    }

    @Test
    fun thermalSaverPresetAdaptsFromHeadroomAndThermal() {
        val target = 1000f / 72f
        fun planAt(frameTime: Float, thermal: ThermalBand = ThermalBand.NOMINAL) =
            scheduler.computePlan(
                preset = FoveationPreset.THERMAL_SAVER,
                frameTimeMs = frameTime,
                thermalBand = thermal,
            )

        // Base AGGRESSIVE at nominal headroom.
        val base = planAt(target * 0.8f)
        assertEquals(FoveationTier.AGGRESSIVE, base.tier)
        assertClose(43.440277f, base.savingsPercent, 0.001f)
        assertEquals(72, base.targetRefreshHz)
        assertClose(target, base.targetFrameTimeMs, 1e-4f)

        // Only fully comfortable nominal conditions relax to MODERATE (the floor).
        val relaxed = planAt(target * 0.5f)
        assertEquals(FoveationTier.MODERATE, relaxed.tier)
        assertClose(42.083333f, relaxed.savingsPercent, 0.001f)
        assertEquals(FoveationTier.MODERATE, planAt(target * 0.70f).tier)
        // Healthy or tighter stays AGGRESSIVE.
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.8f).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.95f).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 1.5f).tier)

        // Any thermal stress keeps it AGGRESSIVE even with ample headroom.
        assertEquals(FoveationTier.MODERATE, planAt(target * 0.5f, ThermalBand.NOMINAL).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.5f, ThermalBand.WARM).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.5f, ThermalBand.HOT).tier)
        assertEquals(FoveationTier.AGGRESSIVE, planAt(target * 0.5f, ThermalBand.CRITICAL).tier)
        assertEquals(
            FoveationTier.AGGRESSIVE,
            scheduler.selectTier(FoveationPreset.THERMAL_SAVER, 0.5f, ThermalBand.WARM),
        )
    }

    @Test
    fun invalidFrameTimesUseNominalHeadroomAndPresetBaseTier() {
        val invalidValues = listOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            0f,
            -0.001f,
            -16.67f,
        )
        for (preset in FoveationPreset.entries) {
            val target = scheduler.targetFrameTimeMs(preset)
            for (frameTime in invalidValues) {
                val plan = scheduler.computePlan(
                    preset = preset,
                    frameTimeMs = frameTime,
                    thermalBand = ThermalBand.NOMINAL,
                )
                assertEquals("$preset should use base tier", preset.baseTier, plan.tier)
                assertEquals(preset, plan.preset)
                assertClose(target * 0.8f, plan.frameTimeMs, 1e-3f)
                assertClose(target * 0.2f, plan.headroomMs, 1e-3f)
                assertClose(0.2f, plan.headroomFraction, 1e-4f)
                assertZonePartition(plan)
            }
        }

        // A valid, tiny positive frame time is treated as measured, not invalid.
        val fast = scheduler.computePlan(
            preset = FoveationPreset.PERFORMANCE_120HZ,
            frameTimeMs = 0.0001f,
        )
        assertEquals(FoveationTier.LIGHT, fast.tier)
        assertEquals(0.0001f, fast.frameTimeMs, 0f)
        assertTrue(fast.headroomFraction > 0.99f)
        assertTrue(fast.headroomMs > 0f)
    }

    @Test
    fun tierStaysWithinPresetEnvelopeAndRisesWithStress() {
        val headrooms = listOf(0.75f, 0.5f, 0.25f, 0.2f, 0.1f, 0.0f, -0.05f, -0.15f, -0.3f)
        for (preset in FoveationPreset.entries) {
            val target = 1000f / preset.targetRefreshHz.toFloat()
            var previousLevel = -1
            var previousSavings = -1f
            var previousShaded = Long.MAX_VALUE
            for (headroom in headrooms) {
                val frameTime = target * (1f - headroom)
                val plan = scheduler.computePlan(
                    preset = preset,
                    frameTimeMs = frameTime,
                    thermalBand = ThermalBand.NOMINAL,
                )
                assertTrue(
                    "$preset tier ${plan.tier} outside ${preset.minTier}..${preset.maxTier}",
                    plan.tier.level >= preset.minTier.level &&
                        plan.tier.level <= preset.maxTier.level,
                )
                assertTrue(
                    "$preset tier regressed as headroom shrank at $headroom",
                    plan.tier.level >= previousLevel,
                )
                assertTrue(
                    "$preset savings regressed as headroom shrank at $headroom",
                    plan.savingsPercent >= previousSavings - 1e-4f,
                )
                assertTrue(
                    "$preset shaded pixels increased as headroom shrank at $headroom",
                    plan.shadedPixelsPerEye <= previousShaded,
                )
                previousLevel = plan.tier.level
                previousSavings = plan.savingsPercent
                previousShaded = plan.shadedPixelsPerEye
                assertZonePartition(plan)
            }

            // Thermal stress never lowers the tier or increases shading work.
            var thermalLevel = -1
            var thermalSavings = -1f
            for (thermal in ThermalBand.entries) {
                val plan = scheduler.computePlan(
                    preset = preset,
                    frameTimeMs = target * 0.8f,
                    thermalBand = thermal,
                )
                assertTrue(
                    "$preset thermal tier regressed at $thermal",
                    plan.tier.level >= thermalLevel,
                )
                assertTrue(
                    "$preset thermal savings regressed at $thermal",
                    plan.savingsPercent >= thermalSavings - 1e-4f,
                )
                thermalLevel = plan.tier.level
                thermalSavings = plan.savingsPercent
                assertZonePartition(plan)
            }
        }
    }

    @Test
    fun everyPresetStaysWithinTierEnvelopeForEveryThermalAndExtremeHeadroom() {
        val headrooms = listOf(0.9f, 0.5f, 0.25f, 0.1f, 0f, -0.15f, -0.9f, -100f)
        for (preset in FoveationPreset.entries) {
            val target = 1000f / preset.targetRefreshHz.toFloat()
            for (thermal in ThermalBand.entries) {
                for (headroom in headrooms) {
                    val frameTime = target * (1f - headroom)
                    val plan = scheduler.computePlan(
                        preset = preset,
                        frameTimeMs = frameTime,
                        thermalBand = thermal,
                    )
                    assertTrue(
                        "$preset/$thermal/$headroom -> ${plan.tier} outside envelope",
                        plan.tier.level in preset.minTier.level..preset.maxTier.level,
                    )
                }
            }
        }
    }

    @Test
    fun frameTimeAndHeadroomTelemetryIsReportedAccurately() {
        val target = 1000f / 120f
        val frameTime = target * 1.25f
        val plan = scheduler.computePlan(
            preset = FoveationPreset.PERFORMANCE_120HZ,
            frameTimeMs = frameTime,
            thermalBand = ThermalBand.HOT,
        )
        assertEquals(120, plan.targetRefreshHz)
        assertClose(target, plan.targetFrameTimeMs, 1e-4f)
        assertEquals(frameTime, plan.frameTimeMs, 0f)
        assertClose(target - frameTime, plan.headroomMs, 1e-4f)
        assertClose(-0.25f, plan.headroomFraction, 1e-4f)
        assertEquals(ThermalBand.HOT, plan.thermalBand)
        assertEquals(FoveationTier.AGGRESSIVE, plan.tier)
        assertZonePartition(plan)
    }

    // ── PixelRect primitives ────────────────────────────────────────────────

    @Test
    fun pixelRectAreaAndIntersectionBehaviour() {
        val rect = PixelRect(16, 32, 144, 96)
        assertEquals(128, rect.width)
        assertEquals(64, rect.height)
        assertEquals(8192L, rect.areaPixels)
        assertFalse(rect.isEmpty)

        val empty = PixelRect(10, 10, 10, 20)
        assertTrue(empty.isEmpty)
        assertEquals(0L, empty.areaPixels)
        assertTrue(PixelRect.EMPTY.isEmpty)

        val other = PixelRect(100, 64, 200, 128)
        assertEquals(PixelRect(100, 64, 144, 96), rect.intersection(other))
        assertTrue(rect.intersects(other))

        // Touching edges do not count as intersection.
        val touching = PixelRect(144, 32, 200, 96)
        assertFalse(rect.intersects(touching))
        assertTrue(rect.intersection(touching).isEmpty)
        assertEquals(PixelRect.EMPTY, rect.intersection(touching))

        val disjoint = PixelRect(500, 500, 600, 600)
        assertFalse(rect.intersects(disjoint))
        assertTrue(rect.intersection(disjoint).isEmpty)
    }

    // ── Serialization & singleton ───────────────────────────────────────────

    @Test
    fun plansRoundTripThroughJsonSerialization() {
        val plans = listOf(
            scheduler.computePlan(FoveationPreset.OFF),
            scheduler.computePlan(FoveationPreset.BALANCED, gazeX = 0.25f, gazeY = 0.75f),
            scheduler.computePlan(
                preset = FoveationPreset.BALANCED,
                gazeX = Float.NaN,
                frameTimeMs = 1000f / 90f * 1.2f,
                thermalBand = ThermalBand.HOT,
            ),
            scheduler.computePlan(
                preset = FoveationPreset.PERFORMANCE_120HZ,
                frameTimeMs = 1000f / 120f * 0.5f,
            ),
            scheduler.computePlan(
                preset = FoveationPreset.THERMAL_SAVER,
                thermalBand = ThermalBand.CRITICAL,
            ),
        )

        for (plan in plans) {
            val encoded = json.encodeToString(plan)
            assertTrue(encoded.contains("\"preset\":\"${plan.preset.name}\""))
            assertTrue(encoded.contains("\"tier\":\"${plan.tier.name}\""))
            assertTrue(encoded.contains("\"thermalBand\":\"${plan.thermalBand.name}\""))
            assertTrue(encoded.contains("\"zones\":["))
            val decoded = json.decodeFromString<FoveationPlan>(encoded)
            assertEquals(plan, decoded)
            assertEquals(plan.zones, decoded.zones)
            assertEquals(plan.savingsPercent, decoded.savingsPercent, 0f)
            assertEquals(plan.shadedPixelsPerEye, decoded.shadedPixelsPerEye)
            assertEquals(plan.fullRatePixelsTotal, decoded.fullRatePixelsTotal)
            assertZonePartition(decoded)
        }
    }

    @Test
    fun defaultSingletonMatchesFreshScheduler() {
        val fresh = FoveatedRenderingScheduler()
        val args = listOf(
            Triple(FoveationPreset.BALANCED, 0.3f, ThermalBand.NOMINAL),
            Triple(FoveationPreset.PERFORMANCE_120HZ, 0.5f, ThermalBand.WARM),
            Triple(FoveationPreset.THERMAL_SAVER, 0.8f, ThermalBand.HOT),
            Triple(FoveationPreset.OFF, 0.5f, ThermalBand.CRITICAL),
        )
        for ((preset, gaze, thermal) in args) {
            val a = FoveatedRenderingScheduler.DEFAULT.computePlan(
                preset = preset,
                gazeX = gaze,
                gazeY = 1f - gaze,
                frameTimeMs = 1000f / preset.targetRefreshHz.toFloat() * 0.9f,
                thermalBand = thermal,
            )
            val b = fresh.computePlan(
                preset = preset,
                gazeX = gaze,
                gazeY = 1f - gaze,
                frameTimeMs = 1000f / preset.targetRefreshHz.toFloat() * 0.9f,
                thermalBand = thermal,
            )
            assertEquals(b, a)
        }
        assertClose(1000f / 90f, FoveatedRenderingScheduler.DEFAULT.targetFrameTimeMs(FoveationPreset.BALANCED))
    }
}
