package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdditiveHdrToneMapperTest {

    private val blackArgb: Int = 0xFF000000L.toInt()

    private fun mapper(
        preset: CinemaLutPreset = CinemaLutPreset.REFERENCE_D65,
        dimming: Int = 5,
        transfer: HdrTransferFunction = HdrTransferFunction.PQ_ST2084,
        curve: ToneMappingCurve = ToneMappingCurve.ACES_FILMIC,
    ): AdditiveHdrToneMapper = AdditiveHdrToneMapper(
        ToneMapSettings(
            transfer = transfer,
            curve = curve,
            dimmingLevel = dimming,
            preset = preset,
        ),
    )

    private fun encodedLuma(color: DisplayColor): Double =
        HdrColorScience.REC709_LUMA_R * color.r +
            HdrColorScience.REC709_LUMA_G * color.g +
            HdrColorScience.REC709_LUMA_B * color.b

    private fun linearLuminance(color: DisplayColor): Double =
        HdrColorScience.REC709_LUMA_R * HdrColorScience.srgbEotf(color.r.toDouble()) +
            HdrColorScience.REC709_LUMA_G * HdrColorScience.srgbEotf(color.g.toDouble()) +
            HdrColorScience.REC709_LUMA_B * HdrColorScience.srgbEotf(color.b.toDouble())

    private fun encodedChroma(color: DisplayColor): Double =
        maxOf(color.r, color.g, color.b).toDouble() - minOf(color.r, color.g, color.b).toDouble()

    // ── Hardware profile & defaults ─────────────────────────────────────────

    @Test
    fun defaultsTargetXrealAuraPeakAndAdditiveOptics() {
        assertTrue(AuraHardwareProfile.ADDITIVE_OPTICS)
        assertEquals(1050, AuraHardwareProfile.PEAK_NITS)
        assertEquals(5, AuraHardwareProfile.DIMMING_MAX_LEVEL)

        val settings = ToneMapSettings()
        assertEquals(1050.0, settings.peakNits, 0.0)
        assertEquals(AuraHardwareProfile.PEAK_NITS.toDouble(), ToneMapSettings.DEFAULT_PEAK_NITS, 0.0)
        assertEquals(1000.0, settings.hlgPeakNits, 0.0)
        assertEquals(0.90, settings.kneeStart, 0.0)
        assertEquals(2, settings.dimmingLevel)
        assertEquals(HdrTransferFunction.PQ_ST2084, settings.transfer)
        assertEquals(ToneMappingCurve.ACES_FILMIC, settings.curve)
        assertEquals(CinemaLutPreset.REFERENCE_D65, settings.preset)

        val engine = AdditiveHdrToneMapper()
        assertEquals(settings, engine.settings)
    }

    // ── SMPTE ST 2084 PQ ────────────────────────────────────────────────────

    @Test
    fun pqEotfMatchesStandardAnchorPoints() {
        assertEquals(0.0, HdrColorScience.pqEotfNits(0.0), 0.0)
        assertEquals(92.2457, HdrColorScience.pqEotfNits(0.5), 1e-3)
        assertEquals(100.0, HdrColorScience.pqEotfNits(0.508078422), 0.05)
        assertEquals(1000.0, HdrColorScience.pqEotfNits(0.751827096), 0.5)
        assertEquals(10000.0, HdrColorScience.pqEotfNits(1.0), 1e-4)
        assertEquals(1.0, HdrColorScience.pqEotfNormalized(1.0), 1e-9)
        assertEquals(0.0, HdrColorScience.pqEotfNormalized(0.0), 0.0)
    }

    @Test
    fun pqOetfMatchesStandardAnchorsAndRoundTrips() {
        assertEquals(0.0, HdrColorScience.pqOetfFromNits(0.0), 0.0)
        assertEquals(0.149945732, HdrColorScience.pqOetfFromNits(1.0), 1e-6)
        assertEquals(0.299699092, HdrColorScience.pqOetfFromNits(10.0), 1e-6)
        assertEquals(0.508078422, HdrColorScience.pqOetfFromNits(100.0), 1e-6)
        assertEquals(0.580688881, HdrColorScience.pqOetfFromNits(203.0), 1e-6)
        assertEquals(0.751827096, HdrColorScience.pqOetfFromNits(1000.0), 1e-6)
        assertEquals(1.0, HdrColorScience.pqOetfFromNits(10000.0), 1e-6)
        assertEquals(1.0, HdrColorScience.pqOetfNormalized(1.0), 1e-6)

        val nits = listOf(0.0, 0.1, 1.0, 10.0, 100.0, 203.0, 1000.0, 4000.0, 10000.0)
        for (target in nits) {
            val signal = HdrColorScience.pqOetfFromNits(target)
            val decoded = HdrColorScience.pqEotfNits(signal)
            assertEquals("round-trip $target nits", target, decoded, maxOf(1e-6, target * 1e-5))
        }
    }

    @Test
    fun pqCurvesAreMonotonicAndClamped() {
        var previous = -1.0
        var signal = 0.0
        while (signal <= 1.0000001) {
            val nits = HdrColorScience.pqEotfNits(signal)
            assertTrue("PQ EOTF must be monotonic at $signal", nits >= previous)
            assertTrue(nits >= 0.0 && nits <= HdrColorScience.PQ_MAX_NITS)
            previous = nits
            signal += 0.01
        }

        var prevSignal = -1.0
        var value = 0.0
        while (value <= 10001.0) {
            val s = HdrColorScience.pqOetfFromNits(value)
            assertTrue("PQ OETF must be monotonic at $value", s >= prevSignal)
            assertTrue(s >= 0.0 && s <= 1.0)
            prevSignal = s
            value += 100.0
        }
    }

    @Test
    fun pqHandlesNonFiniteAndOutOfRangeInputs() {
        assertEquals(0.0, HdrColorScience.pqEotfNits(Double.NaN), 0.0)
        assertEquals(0.0, HdrColorScience.pqEotfNits(-0.5), 0.0)
        assertEquals(10000.0, HdrColorScience.pqEotfNits(2.0), 0.0)
        assertEquals(10000.0, HdrColorScience.pqEotfNits(Double.POSITIVE_INFINITY), 0.0)

        assertEquals(0.0, HdrColorScience.pqOetfFromNits(Double.NaN), 0.0)
        assertEquals(0.0, HdrColorScience.pqOetfFromNits(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(0.0, HdrColorScience.pqOetfFromNits(-10.0), 0.0)
        assertEquals(1.0, HdrColorScience.pqOetfFromNits(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(1.0, HdrColorScience.pqOetfFromNits(50000.0), 0.0)
    }

    // ── ARIB STD-B67 HLG ────────────────────────────────────────────────────

    @Test
    fun hlgOetfAndInverseOetfAreExactInverses() {
        assertEquals(0.0, HdrColorScience.hlgOetf(0.0), 0.0)
        assertEquals(0.5, HdrColorScience.hlgOetf(1.0 / 12.0), 1e-12)
        assertEquals(1.0, HdrColorScience.hlgOetf(1.0), 1e-7)
        assertEquals(0.0, HdrColorScience.hlgOetf(-1.0), 0.0)
        assertEquals(1.0, HdrColorScience.hlgOetf(5.0), 1e-7)

        assertEquals(1.0 / 12.0, HdrColorScience.hlgInverseOetf(0.5), 1e-12)
        assertEquals(0.0208333333, HdrColorScience.hlgInverseOetf(0.25), 1e-9)
        assertEquals(1.0, HdrColorScience.hlgInverseOetf(1.0), 1e-6)
        assertEquals(0.0, HdrColorScience.hlgInverseOetf(0.0), 0.0)

        val signals = listOf(0.0, 0.1, 0.2499, 0.25, 0.4, 0.4999, 0.5, 0.5001, 0.6, 0.75, 0.9, 1.0)
        for (signal in signals) {
            val roundTrip = HdrColorScience.hlgOetf(HdrColorScience.hlgInverseOetf(signal))
            assertEquals("HLG round-trip at $signal", signal, roundTrip, 1e-6)
        }
        // Continuity across the log branch seam at 0.5.
        val justBelow = HdrColorScience.hlgInverseOetf(0.5)
        val justAbove = HdrColorScience.hlgInverseOetf(0.500001)
        assertEquals(justBelow, justAbove, 1e-5)
    }

    @Test
    fun hlgEotfAppliesBt2100OotfAndReturnsNits() {
        val white = HdrColorScience.hlgEotfNits(1.0, 1.0, 1.0)
        assertEquals(1000.0, white.r, 0.05)
        assertEquals(1000.0, white.g, 0.05)
        assertEquals(1000.0, white.b, 0.05)

        val mid = HdrColorScience.hlgEotfNits(0.5, 0.5, 0.5)
        assertEquals(50.697, mid.r, 0.02)
        assertEquals(50.697, mid.g, 0.02)
        assertEquals(50.697, mid.b, 0.02)

        val threeQuarter = HdrColorScience.hlgEotfNits(0.75, 0.75, 0.75)
        assertEquals(203.152, threeQuarter.r, 0.05)

        val customPeak = HdrColorScience.hlgEotfNits(1.0, 1.0, 1.0, peakNits = 2000.0)
        assertEquals(2000.0, customPeak.r, 0.1)

        val black = HdrColorScience.hlgEotfNits(0.0, 0.0, 0.0)
        assertEquals(LinearRgb.BLACK, black)
    }

    @Test
    fun hlgSignalFromNitsRoundTripsThroughEotf() {
        val graySamples = listOf(10.0, 50.697, 203.152, 1000.0)
        for (nits in graySamples) {
            val signal = HdrColorScience.hlgSignalFromNits(nits, nits, nits)
            val decoded = HdrColorScience.hlgEotfNits(signal.r, signal.g, signal.b)
            assertEquals("HLG gray $nits nits", nits, decoded.r, 0.02)
            assertEquals(signal.r, signal.g, 1e-6)
            assertEquals(signal.g, signal.b, 1e-6)
        }

        val colorNits = LinearRgb(75.323, 31.386, 7.846)
        val colorSignal = HdrColorScience.hlgSignalFromNits(colorNits.r, colorNits.g, colorNits.b)
        val decoded = HdrColorScience.hlgEotfNits(colorSignal.r, colorSignal.g, colorSignal.b)
        assertEquals(colorNits.r, decoded.r, 0.05)
        assertEquals(colorNits.g, decoded.g, 0.05)
        assertEquals(colorNits.b, decoded.b, 0.05)
        assertEquals(0.0, HdrColorScience.hlgSignalFromNits(0.0, 0.0, 0.0).r, 0.0)
    }

    // ── BT.2020 → sRGB gamut mapping & sRGB transfer ────────────────────────

    @Test
    fun bt2020ToSrgbMatrixMatchesComposedPrimaries() {
        val white = HdrColorScience.bt2020ToSrgbLinear(1.0, 1.0, 1.0)
        assertEquals(1.0, white.r, 1e-9)
        assertEquals(1.0, white.g, 1e-9)
        assertEquals(1.0, white.b, 1e-9)

        val red = HdrColorScience.bt2020ToSrgbLinear(1.0, 0.0, 0.0)
        assertEquals(1.6604910, red.r, 1e-7)
        assertEquals(-0.1245505, red.g, 1e-7)
        assertEquals(-0.0181508, red.b, 1e-7)

        val green = HdrColorScience.bt2020ToSrgbLinear(0.0, 1.0, 0.0)
        assertEquals(-0.5876411, green.r, 1e-7)
        assertEquals(1.1328999, green.g, 1e-7)
        assertEquals(-0.1005789, green.b, 1e-7)

        val blue = HdrColorScience.bt2020ToSrgbLinear(0.0, 0.0, 1.0)
        assertEquals(-0.0728499, blue.r, 1e-7)
        assertEquals(-0.0083494, blue.g, 1e-7)
        assertEquals(1.1187297, blue.b, 1e-7)

        assertEquals(LinearRgb.BLACK, HdrColorScience.bt2020ToSrgbLinear(0.0, 0.0, 0.0))
    }

    @Test
    fun gamutMappingCompressesOutOfGamutColoursPreservingLuminance() {
        val samples = listOf(
            Triple(1.0, 0.0, 0.0),
            Triple(0.0, 1.0, 0.0),
            Triple(0.0, 0.0, 1.0),
            Triple(1.0, 1.0, 0.0),
            Triple(0.0, 1.0, 1.0),
            Triple(1.0, 0.0, 1.0),
            Triple(0.8, 0.3, 0.1),
        )
        for ((r, g, b) in samples) {
            val raw = HdrColorScience.bt2020ToSrgbLinear(r, g, b)
            val mapped = HdrColorScience.gamutMapToSrgbLinear(r, g, b)
            assertTrue(mapped.r >= 0.0 && mapped.g >= 0.0 && mapped.b >= 0.0)
            assertEquals(
                "luminance preserved for ($r,$g,$b)",
                HdrColorScience.rec709Luminance(raw.r, raw.g, raw.b),
                HdrColorScience.rec709Luminance(mapped.r, mapped.g, mapped.b),
                1e-9,
            )
            if (minOf(raw.r, raw.g, raw.b) < 0.0) {
                assertTrue(minOf(mapped.r, mapped.g, mapped.b) >= 0.0)
                assertNotEquals(raw, mapped)
            }
        }

        val white = HdrColorScience.gamutMapToSrgbLinear(1.0, 1.0, 1.0)
        assertEquals(1.0, white.r, 1e-9)
        assertEquals(1.0, white.g, 1e-9)
        assertEquals(1.0, white.b, 1e-9)
        assertEquals(LinearRgb.BLACK, HdrColorScience.gamutMapToSrgbLinear(0.0, 0.0, 0.0))
    }

    @Test
    fun srgbTransferMatchesStandardAnchorsAndRoundTrips() {
        assertEquals(0.0, HdrColorScience.srgbOetf(0.0), 0.0)
        assertEquals(0.0, HdrColorScience.srgbOetf(-1.0), 0.0)
        assertEquals(1.0, HdrColorScience.srgbOetf(1.0), 1e-6)
        assertEquals(1.0, HdrColorScience.srgbOetf(2.0), 1e-6)
        assertEquals(0.5, HdrColorScience.srgbOetf(0.2140411405), 1e-6)
        assertEquals(0.04045, HdrColorScience.srgbOetf(0.0031308), 1e-5)

        assertEquals(0.0, HdrColorScience.srgbEotf(0.0), 0.0)
        assertEquals(0.2140411405, HdrColorScience.srgbEotf(0.5), 1e-6)
        assertEquals(0.0031308, HdrColorScience.srgbEotf(0.04045), 1e-6)
        assertEquals(1.0, HdrColorScience.srgbEotf(1.0), 1e-9)

        val linearValues = listOf(0.0, 0.001, 0.01, 0.05, 0.214, 0.5, 0.9, 1.0)
        for (linear in linearValues) {
            val encoded = HdrColorScience.srgbOetf(linear)
            assertEquals(linear, HdrColorScience.srgbEotf(encoded), 1e-6)
        }
    }

    // ── Tone curves and 1050-nit knee ───────────────────────────────────────

    @Test
    fun toneCurvesHaveExpectedAnchors() {
        assertEquals(0.0, HdrColorScience.acesFilmic(0.0), 0.0)
        assertEquals(0.803797468, HdrColorScience.acesFilmic(1.0), 1e-6)
        assertEquals(0.0, HdrColorScience.acesFilmicNormalized(0.0), 0.0)
        assertEquals(1.0, HdrColorScience.acesFilmicNormalized(1.0), 1e-9)
        assertEquals(0.0, HdrColorScience.reinhardNormalized(0.0), 0.0)
        assertEquals(1.0, HdrColorScience.reinhardNormalized(1.0), 1e-9)
        assertEquals(2.0, HdrColorScience.reinhardNormalized(1.0e6), 1e-3)

        assertEquals(0.0, HdrColorScience.reinhard(0.0, whitePoint = 2.0), 0.0)
        assertEquals(0.625, HdrColorScience.reinhard(1.0, whitePoint = 2.0), 1e-9)
        assertEquals(1.0, HdrColorScience.reinhard(2.0, whitePoint = 2.0), 1e-9)
        assertEquals(1.0, HdrColorScience.reinhard(5.0, whitePoint = 2.0), 1e-9)
    }

    @Test
    fun softShoulderIsContinuousMonotonicAndBounded() {
        val knee = 0.9
        assertEquals(0.5, HdrColorScience.softShoulder(0.5, knee), 0.0)
        assertEquals(knee, HdrColorScience.softShoulder(knee, knee), 0.0)
        val above = HdrColorScience.softShoulder(knee + 0.2, knee)
        assertTrue(above > knee && above < 1.0)
        assertTrue(HdrColorScience.softShoulder(1000.0, knee) <= 1.0)
        assertTrue(HdrColorScience.softShoulder(1000.0, knee) > 0.9999)

        val slopeBelow = (HdrColorScience.softShoulder(knee, knee) - HdrColorScience.softShoulder(knee - 1e-4, knee)) / 1e-4
        val slopeAbove = (HdrColorScience.softShoulder(knee + 1e-4, knee) - HdrColorScience.softShoulder(knee, knee)) / 1e-4
        assertEquals(1.0, slopeBelow, 1e-3)
        assertEquals(1.0, slopeAbove, 1e-3)

        var previous = -1.0
        var x = 0.0
        while (x <= 4.0) {
            val v = HdrColorScience.softShoulder(x, knee)
            assertTrue(v >= previous)
            assertTrue(v in 0.0..1.0)
            previous = v
            x += 0.01
        }
    }

    @Test
    fun toneMapNitsTargetsPeakWithoutExceedingIt() {
        val peak = 1050.0
        assertEquals(0.0, HdrColorScience.toneMapNits(0.0, peak), 0.0)
        assertEquals(0.0, HdrColorScience.toneMapNits(-10.0, peak), 0.0)
        assertEquals(1006.0, HdrColorScience.toneMapNits(1000.0, peak, ToneMappingCurve.ACES_FILMIC), 3.0)
        assertEquals(1000.7, HdrColorScience.toneMapNits(1000.0, peak, ToneMappingCurve.REINHARD), 3.0)

        val inputs = listOf(0.0, 1.0, 10.0, 50.0, 100.0, 203.0, 500.0, 1000.0, 1050.0, 2000.0, 4000.0, 10000.0, 100000.0)
        for (curve in ToneMappingCurve.values()) {
            var previous = -1.0
            for (nits in inputs) {
                val mapped = HdrColorScience.toneMapNits(nits, peak, curve)
                assertTrue("$curve must be monotonic at $nits", mapped >= previous)
                assertTrue("$curve bounded at $nits", mapped >= 0.0 && mapped <= peak)
                previous = mapped
            }
            val fourK = HdrColorScience.toneMapNits(4000.0, peak, curve)
            val tenK = HdrColorScience.toneMapNits(10000.0, peak, curve)
            assertTrue("$curve 4000 nits near peak: $fourK", fourK in 1000.0..peak)
            assertTrue("$curve 10k nits near peak: $tenK", tenK in 1000.0..peak)
            assertTrue(tenK >= fourK)
        }
    }

    @Test
    fun toneMapNitsHandlesCustomPeakKneeAndExtremeInputs() {
        val halfPeak = HdrColorScience.toneMapNits(500.0, 500.0)
        assertTrue(halfPeak in 450.0..500.0)
        val huge = HdrColorScience.toneMapNits(1_000_000.0, 500.0)
        assertTrue(huge > 495.0 && huge <= 500.0)

        val kneeHi = HdrColorScience.toneMapNits(1000.0, 1050.0, kneeStart = 0.98)
        val kneeLo = HdrColorScience.toneMapNits(1000.0, 1050.0, kneeStart = 0.5)
        assertTrue(kneeHi >= kneeLo)

        // Invalid peak falls back to Aura's 1050 nits.
        val fallback = HdrColorScience.toneMapNits(1000.0, -5.0)
        assertEquals(1006.0, fallback, 3.0)

        // Extreme values never produce NaN or overflow the peak.
        val infinite = HdrColorScience.toneMapNits(Double.POSITIVE_INFINITY, 1050.0)
        assertTrue(infinite.isFinite())
        assertTrue(infinite <= 1050.0 && infinite > 1030.0)
        assertEquals(0.0, HdrColorScience.toneMapNits(Double.NaN, 1050.0), 0.0)
        assertEquals(0.0, HdrColorScience.toneMapNits(Double.NEGATIVE_INFINITY, 1050.0), 0.0)
    }

    // ── Additive ambient floor & electrochromic dimming ─────────────────────

    @Test
    fun ambientFloorsFollowElectrochromicDimmingLevels() {
        assertEquals(18.0, HdrColorScience.ambientFloorNits(0), 0.0)
        assertEquals(0.0, HdrColorScience.ambientFloorNits(5), 0.0)

        var previous = Double.POSITIVE_INFINITY
        for (level in 0..5) {
            val floor = HdrColorScience.ambientFloorNits(level)
            assertTrue("floor must decrease at level $level", floor <= previous)
            assertTrue(floor >= 0.0)
            previous = floor
        }

        assertEquals(HdrColorScience.ambientFloorNits(0), HdrColorScience.ambientFloorNits(-3), 0.0)
        assertEquals(HdrColorScience.ambientFloorNits(5), HdrColorScience.ambientFloorNits(99), 0.0)
    }

    @Test
    fun ambientFloorLiftsOnlyNonZeroShadows() {
        assertEquals(0.0, HdrColorScience.applyAmbientFloor(0.0, 18.0), 0.0)
        assertEquals(0.0, HdrColorScience.applyAmbientFloor(-5.0, 18.0), 0.0)
        assertEquals(0.0, HdrColorScience.applyAmbientFloor(Double.NaN, 18.0), 0.0)

        val lifted = HdrColorScience.applyAmbientFloor(1.0, 18.0)
        assertTrue(lifted > 1.0 && lifted < 19.0)
        assertEquals(5.0, HdrColorScience.applyAmbientFloor(5.0, 0.0), 0.0)
        assertEquals(32.0, HdrColorScience.applyAmbientFloor(32.0, 18.0), 0.0)
        assertEquals(40.0, HdrColorScience.applyAmbientFloor(40.0, 18.0), 0.0)

        val low = HdrColorScience.applyAmbientFloor(2.0, 18.0)
        val high = HdrColorScience.applyAmbientFloor(20.0, 18.0)
        assertTrue(low > high - 18.0)
        assertEquals(2.0 + 18.0 * (1.0 - 2.0 / 10.0) * (1.0 - 2.0 / 10.0), HdrColorScience.applyAmbientFloor(2.0, 18.0, 10.0), 1e-9)
    }

    @Test
    fun dimmingLevelLiftsDarkContentAndLeavesBrightContentAlone() {
        val dark = HdrColor(0.2f, 0.2f, 0.2f) // ~2.4 nits PQ
        val bright = HdrColor(0.751827f, 0.751827f, 0.751827f) // 1000 nits

        var previous = Double.POSITIVE_INFINITY
        for (level in 0..5) {
            val out = mapper(dimming = level).map(dark)
            val luma = encodedLuma(out)
            assertTrue("dark output should drop as dimming rises at level $level", luma <= previous + 1e-6)
            assertTrue(luma > 0.0)
            previous = luma
        }
        val clear = mapper(dimming = 0).map(dark)
        val blackout = mapper(dimming = 5).map(dark)
        assertTrue(encodedLuma(clear) > encodedLuma(blackout) + 0.05)

        val brightRef = mapper(dimming = 5).map(bright)
        for (level in 0..5) {
            val out = mapper(dimming = level).map(bright)
            assertEquals(brightRef.r, out.r, 1e-5f)
            assertEquals(brightRef.g, out.g, 1e-5f)
            assertEquals(brightRef.b, out.b, 1e-5f)
        }

        // Black stays pure transparent at every dimming level.
        for (level in 0..5) {
            val out = mapper(dimming = level).map(HdrColor.BLACK)
            assertTrue(out.isPureBlack)
            assertEquals(blackArgb, out.toArgb())
        }
    }

    // ── Cinema LUT presets ──────────────────────────────────────────────────

    @Test
    fun fiveCinemaLutPresetsArePresentAndDocumented() {
        assertEquals(
            listOf(
                "REFERENCE_D65",
                "IMAX_VIVID",
                "WARM_NIGHT",
                "DAYLIGHT_PUNCH",
                "MONOCHROME_NOIR",
            ),
            CinemaLutPreset.values().map { it.name },
        )
        for (preset in CinemaLutPreset.values()) {
            assertTrue(preset.displayName.isNotBlank())
            assertTrue(preset.description.isNotBlank())
            assertEquals(LinearRgb.BLACK, preset.grade(LinearRgb.BLACK))
        }
        assertTrue(CinemaLutPreset.REFERENCE_D65.isNeutral)
        for (preset in CinemaLutPreset.values()) {
            if (preset != CinemaLutPreset.REFERENCE_D65) {
                assertFalse("${preset.name} should be a creative grade", preset.isNeutral)
            }
        }
    }

    @Test
    fun referenceD65GradeIsExactIdentity() {
        val sample = LinearRgb(0.2, 0.45, 0.8)
        assertEquals(sample, CinemaLutPreset.REFERENCE_D65.grade(sample))

        // Reference preset at dimming 5 equals the raw colour-science pipeline.
        val input = HdrColor(0.58f, 0.58f, 0.58f)
        val out = mapper(preset = CinemaLutPreset.REFERENCE_D65, dimming = 5).map(input)
        val nits = HdrColorScience.pqEotfNits(input.r.toDouble())
        val linear = HdrColorScience.gamutMapToSrgbLinear(nits, nits, nits)
        val expected = HdrColorScience.srgbOetf(
            HdrColorScience.toneMapNits(linear.r, 1050.0) / 1050.0,
        ).toFloat()
        assertEquals(expected, out.r, 1e-6f)
        assertEquals(expected, out.g, 1e-6f)
        assertEquals(expected, out.b, 1e-6f)
    }

    @Test
    fun warmNightShiftsWarmAndDarkensRelativeToReference() {
        val gray = HdrColor(0.58f, 0.58f, 0.58f)
        val reference = mapper(preset = CinemaLutPreset.REFERENCE_D65, dimming = 5).map(gray)
        val warm = mapper(preset = CinemaLutPreset.WARM_NIGHT, dimming = 5).map(gray)

        assertEquals(reference.r, reference.g, 1e-5f)
        assertEquals(reference.g, reference.b, 1e-5f)
        assertTrue("warm red must exceed green", warm.r > warm.g)
        assertTrue("warm green must exceed blue", warm.g > warm.b)
        assertTrue("warm night is dimmer than reference", encodedLuma(warm) < encodedLuma(reference))
        assertTrue(warm.r in 0f..1f && warm.g in 0f..1f && warm.b in 0f..1f)
    }

    @Test
    fun daylightPunchBrightensAndCoolsRelativeToReference() {
        val gray = HdrColor(0.58f, 0.58f, 0.58f)
        val reference = mapper(preset = CinemaLutPreset.REFERENCE_D65, dimming = 5).map(gray)
        val day = mapper(preset = CinemaLutPreset.DAYLIGHT_PUNCH, dimming = 5).map(gray)

        assertTrue("daylight punch is brighter than reference", encodedLuma(day) > encodedLuma(reference) + 0.03)
        assertTrue("daylight punch is cooler (blue > red)", day.b > day.r)
        assertTrue(day.r in 0f..1f && day.g in 0f..1f && day.b in 0f..1f)

        // Exposure boost on 10 000-nit white must stay within peak (no overflow).
        val white = mapper(preset = CinemaLutPreset.DAYLIGHT_PUNCH, dimming = 5).map(HdrColor.WHITE)
        assertTrue(white.r in 0f..1f && white.g in 0f..1f && white.b in 0f..1f)
        assertTrue(white.r.isFinite() && white.g.isFinite() && white.b.isFinite())
        assertTrue(encodedLuma(white) > 0.9)
    }

    @Test
    fun imaxVividBoostsSaturationRelativeToReference() {
        val color = HdrColor(0.45f, 0.42f, 0.38f)
        val reference = mapper(preset = CinemaLutPreset.REFERENCE_D65, dimming = 5).map(color)
        val vivid = mapper(preset = CinemaLutPreset.IMAX_VIVID, dimming = 5).map(color)

        assertTrue(encodedChroma(reference) > 0.05)
        assertTrue(
            "IMAX vivid chroma ${encodedChroma(vivid)} must exceed ${encodedChroma(reference)}",
            encodedChroma(vivid) > encodedChroma(reference) + 0.01,
        )
        assertTrue(vivid.r >= vivid.g && vivid.g >= vivid.b)
    }

    @Test
    fun monochromeNoirProducesCoolSilverMonochrome() {
        val color = HdrColor(0.45f, 0.42f, 0.38f)
        val reference = mapper(preset = CinemaLutPreset.REFERENCE_D65, dimming = 5).map(color)
        val noir = mapper(preset = CinemaLutPreset.MONOCHROME_NOIR, dimming = 5).map(color)

        assertEquals("monochrome red == green", noir.r, noir.g, 1e-5f)
        assertTrue("cool silver has blue >= red", noir.b >= noir.r)
        assertTrue("monochrome chroma is tiny", encodedChroma(noir) < 0.01)
        assertTrue(encodedChroma(reference) > 0.1)

        val gray = HdrColor(0.58f, 0.58f, 0.58f)
        val grayRef = mapper(preset = CinemaLutPreset.REFERENCE_D65, dimming = 5).map(gray)
        val grayNoir = mapper(preset = CinemaLutPreset.MONOCHROME_NOIR, dimming = 5).map(gray)
        assertTrue("noir midtone is darker than reference", encodedLuma(grayNoir) < encodedLuma(grayRef))
    }

    @Test
    fun allPresetsProduceBoundedFiniteDisplayColors() {
        val inputs = listOf(
            HdrColor(0.58f, 0.58f, 0.58f),
            HdrColor.WHITE,
            HdrColor(1f, 0f, 0f),
            HdrColor(0f, 1f, 0f),
            HdrColor(0f, 0f, 1f),
            HdrColor(0.3f, 0.6f, 0.2f),
        )
        for (preset in CinemaLutPreset.values()) {
            for (transfer in HdrTransferFunction.values()) {
                val engine = mapper(preset = preset, dimming = 2, transfer = transfer)
                for (input in inputs) {
                    val out = engine.map(input)
                    assertTrue(out.r.isFinite() && out.g.isFinite() && out.b.isFinite())
                    assertTrue(out.r in 0f..1f && out.g in 0f..1f && out.b in 0f..1f)
                    assertFalse("non-zero input must stay visible", out.isPureBlack)
                }
            }
        }
    }

    // ── Full mapper pipeline & additive transparency ────────────────────────

    @Test
    fun pureBlackRemainsExactlyTransparentAcrossEveryConfiguration() {
        for (transfer in HdrTransferFunction.values()) {
            for (curve in ToneMappingCurve.values()) {
                for (preset in CinemaLutPreset.values()) {
                    for (dimming in 0..5) {
                        val engine = AdditiveHdrToneMapper(
                            ToneMapSettings(
                                transfer = transfer,
                                curve = curve,
                                preset = preset,
                                dimmingLevel = dimming,
                            ),
                        )
                        val out = engine.map(HdrColor.BLACK)
                        assertEquals(DisplayColor.BLACK, out)
                        assertEquals(0f, out.r, 0.0f)
                        assertEquals(0f, out.g, 0.0f)
                        assertEquals(0f, out.b, 0.0f)
                        assertTrue(out.isPureBlack)
                        assertEquals(blackArgb, out.toArgb())
                        assertEquals("#000000", out.toHex())

                        val rawOverload = engine.map(0f, 0f, 0f)
                        assertEquals(DisplayColor.BLACK, rawOverload)
                        assertEquals(0f, rawOverload.r, 0.0f)
                    }
                }
            }
        }
    }

    @Test
    fun nonFiniteAndNegativeInputsAreSanitisedSafely() {
        val engine = mapper(dimming = 2)
        assertEquals(DisplayColor.BLACK, engine.map(Float.NaN, 0f, 0f))
        assertEquals(DisplayColor.BLACK, engine.map(-1f, -0.5f, -0.01f))
        assertEquals(DisplayColor.BLACK, engine.map(Float.NEGATIVE_INFINITY, Float.NaN, -2f))

        val overflow = engine.map(Float.POSITIVE_INFINITY, 0f, 0f)
        assertTrue(overflow.r.isFinite() && overflow.r in 0f..1f)
        assertFalse(overflow.isPureBlack)

        val clampedHigh = engine.map(2f, 2f, 2f)
        val white = engine.map(1f, 1f, 1f)
        assertEquals(white.r, clampedHigh.r, 1e-6f)
        assertEquals(white.g, clampedHigh.g, 1e-6f)
        assertEquals(white.b, clampedHigh.b, 1e-6f)
    }

    @Test
    fun hlgWhiteAndGrayMatchPqAtEquivalentLuminance() {
        val pqWhite1000 = mapper(dimming = 5, transfer = HdrTransferFunction.PQ_ST2084)
            .map(0.7518271f, 0.7518271f, 0.7518271f)
        val hlgWhite = mapper(dimming = 5, transfer = HdrTransferFunction.HLG_ARIB_B67)
            .map(1f, 1f, 1f)
        assertEquals(pqWhite1000.r, hlgWhite.r, 0.005f)
        assertEquals(pqWhite1000.g, hlgWhite.g, 0.005f)
        assertEquals(pqWhite1000.b, hlgWhite.b, 0.005f)

        val hlgGray = mapper(dimming = 5, transfer = HdrTransferFunction.HLG_ARIB_B67)
            .map(0.5f, 0.5f, 0.5f)
        assertEquals(hlgGray.r, hlgGray.g, 1e-5f)
        assertEquals(hlgGray.g, hlgGray.b, 1e-5f)
        assertTrue(hlgGray.r > 0f)
        assertTrue(encodedLuma(hlgWhite) > encodedLuma(hlgGray))
    }

    @Test
    fun pqGrayHdrGradesFollowMonotonicCurve() {
        val engine = mapper(dimming = 5, preset = CinemaLutPreset.REFERENCE_D65)
        var previousLuma = -1.0
        var previousLinear = -1.0
        var signal = 0.0
        while (signal <= 1.0001) {
            val out = engine.map(signal.toFloat(), signal.toFloat(), signal.toFloat())
            val luma = encodedLuma(out)
            val linear = linearLuminance(out)
            assertTrue("encoded luma monotonic at $signal", luma >= previousLuma - 1e-6)
            assertTrue("linear luminance monotonic at $signal", linear >= previousLinear - 1e-6)
            previousLuma = luma
            previousLinear = linear
            signal += 0.05
        }
        // 10 000-nit PQ white is tone-mapped close to but never over 1050 nits.
        val peakOut = engine.map(HdrColor.WHITE)
        val outputNits = linearLuminance(peakOut) * 1050.0
        assertTrue("output luminance $outputNits nits", outputNits <= 1050.01)
        assertTrue("output luminance $outputNits nits", outputNits > 950.0)
    }

    @Test
    fun maxLuminanceIsClampedToAuraPeakForBothCurves() {
        for (curve in ToneMappingCurve.values()) {
            val engine = mapper(dimming = 5, curve = curve)
            val white = engine.map(HdrColor.WHITE)
            val nits = linearLuminance(white) * 1050.0
            assertTrue("$curve output $nits nits", nits in 950.0..1050.01)
            assertEquals(white.r, white.g, 1e-5f)
            assertEquals(white.g, white.b, 1e-5f)
        }
    }

    // ── DisplayColor packing ───────────────────────────────────────────────

    @Test
    fun displayColorPacksArgbsAndHexCorrectly() {
        assertEquals(blackArgb, DisplayColor.BLACK.toArgb())
        assertEquals("#000000", DisplayColor.BLACK.toHex())
        assertTrue(DisplayColor.BLACK.isPureBlack)

        val white = DisplayColor(1f, 1f, 1f)
        assertEquals(0xFFFFFFFFL.toInt(), white.toArgb())
        assertEquals("#FFFFFF", white.toHex())

        val red = DisplayColor(1f, 0f, 0f)
        assertEquals(0xFFFF0000L.toInt(), red.toArgb())
        assertEquals("#FF0000", red.toHex())

        val orange = DisplayColor(1f, 0.5f, 0f)
        assertEquals(0xFFFF8000L.toInt(), orange.toArgb())
        assertEquals("#FF8000", orange.toHex())
        assertFalse(orange.isPureBlack)

        val outOfRange = DisplayColor(2f, -1f, Float.NaN)
        assertEquals(0xFFFF0000L.toInt(), outOfRange.toArgb())
        assertEquals("#FF0000", outOfRange.toHex())
    }

    @Test
    fun packedArgbMappingMatchesDisplayColorAndKeepsBlackTransparent() {
        val engine = mapper(preset = CinemaLutPreset.IMAX_VIVID, dimming = 3)
        assertEquals(blackArgb, engine.mapToArgb(HdrColor.BLACK))
        assertEquals(blackArgb, engine.mapToArgb(HdrColor(0f, 0f, 0f)))

        val color = HdrColor(0.55f, 0.48f, 0.4f)
        val display = engine.map(color)
        assertEquals(display.toArgb(), engine.mapToArgb(color))
        assertEquals(display.toArgb(), engine.map(color.r, color.g, color.b).toArgb())
        assertTrue((engine.mapToArgb(color) ushr 24) == 0xFF)
    }

    // ── Configuration lifecycle ─────────────────────────────────────────────

    @Test
    fun settingsClampToSupportedRanges() {
        val extreme = ToneMapSettings(
            dimmingLevel = 99,
            peakNits = 99_999.0,
            kneeStart = 0.1,
            hlgPeakNits = Double.NaN,
        ).clamped()
        assertEquals(5, extreme.dimmingLevel)
        assertEquals(4000.0, extreme.peakNits, 0.0)
        assertEquals(0.5, extreme.kneeStart, 0.0)
        assertEquals(1000.0, extreme.hlgPeakNits, 0.0)

        val low = ToneMapSettings(
            dimmingLevel = -7,
            peakNits = 5.0,
            kneeStart = 0.999,
            hlgPeakNits = -20.0,
        ).clamped()
        assertEquals(0, low.dimmingLevel)
        assertEquals(100.0, low.peakNits, 0.0)
        assertEquals(0.98, low.kneeStart, 0.0)
        assertEquals(100.0, low.hlgPeakNits, 0.0)

        val nonFinite = ToneMapSettings(
            peakNits = Double.POSITIVE_INFINITY,
            kneeStart = Double.NaN,
            hlgPeakNits = Double.NEGATIVE_INFINITY,
        ).clamped()
        assertEquals(1050.0, nonFinite.peakNits, 0.0)
        assertEquals(0.90, nonFinite.kneeStart, 0.0)
        assertEquals(1000.0, nonFinite.hlgPeakNits, 0.0)
    }

    @Test
    fun mapperSettersAndUpdateClampAndAffectMapping() {
        val engine = AdditiveHdrToneMapper(
            ToneMapSettings(dimmingLevel = 12, peakNits = 10.0, kneeStart = 0.1),
        )
        assertEquals(5, engine.settings.dimmingLevel)
        assertEquals(100.0, engine.settings.peakNits, 0.0)
        assertEquals(0.5, engine.settings.kneeStart, 0.0)

        engine.setDimmingLevel(-3)
        assertEquals(0, engine.settings.dimmingLevel)
        engine.setDimmingLevel(99)
        assertEquals(5, engine.settings.dimmingLevel)

        engine.update { it.copy(preset = CinemaLutPreset.WARM_NIGHT, dimmingLevel = 2) }
        assertEquals(CinemaLutPreset.WARM_NIGHT, engine.settings.preset)
        assertEquals(2, engine.settings.dimmingLevel)

        val gray = HdrColor(0.58f, 0.58f, 0.58f)
        val pqOut = mapper(dimming = 5, transfer = HdrTransferFunction.PQ_ST2084).map(gray)
        val hlgOut = mapper(dimming = 5, transfer = HdrTransferFunction.HLG_ARIB_B67).map(gray)
        assertTrue(
            "PQ 0.58 (~202 nits) must be brighter than HLG 0.58 (~70 nits)",
            encodedLuma(pqOut) > encodedLuma(hlgOut) + 0.03,
        )

        val acesOut = mapper(dimming = 5, curve = ToneMappingCurve.ACES_FILMIC).map(gray)
        val reinhardOut = mapper(dimming = 5, curve = ToneMappingCurve.REINHARD).map(gray)
        assertNotEquals(acesOut.r.toDouble(), reinhardOut.r.toDouble(), 1e-4)

        val switching = mapper(dimming = 5)
        switching.setTransfer(HdrTransferFunction.HLG_ARIB_B67)
        assertEquals(HdrTransferFunction.HLG_ARIB_B67, switching.settings.transfer)
        assertEquals(hlgOut.r, switching.map(gray).r, 1e-5f)
        assertEquals(hlgOut.r, switching.map(gray, HdrTransferFunction.HLG_ARIB_B67).r, 1e-5f)
        // Explicit transfer parameter overrides the configured default.
        assertEquals(pqOut.r, switching.map(gray, HdrTransferFunction.PQ_ST2084).r, 1e-5f)

        switching.setToneCurve(ToneMappingCurve.REINHARD)
        assertEquals(ToneMappingCurve.REINHARD, switching.settings.curve)
        switching.setPreset(CinemaLutPreset.MONOCHROME_NOIR)
        assertEquals(CinemaLutPreset.MONOCHROME_NOIR, switching.settings.preset)
    }
}
