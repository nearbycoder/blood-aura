package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Hdr10ToneMapCalibrationTest {

    private val blackArgb: Int = 0xFF000000L.toInt()

    private fun profile(
        peakNits: Float = 1050f,
        blackFloor: Float = 0.0001f,
        dimmingLevel: Int = 2,
        ambientLux: Float = 100f,
        transfer: HdrTransferFunction = HdrTransferFunction.PQ_ST2084,
        curve: ToneMappingCurve = ToneMappingCurve.ACES_FILMIC,
        hlgPeakNits: Float = 1000f,
        kneeStart: Float = 0.90f,
    ): HdrCalibrationProfile = HdrCalibrationProfile(
        peakNits = peakNits,
        blackFloor = blackFloor,
        dimmingLevel = dimmingLevel,
        ambientLux = ambientLux,
        transfer = transfer,
        curve = curve,
        hlgPeakNits = hlgPeakNits,
        kneeStart = kneeStart,
    )

    // ── Hardware profile & defaults ─────────────────────────────────────────

    @Test
    fun defaultsTargetXrealAuraPeakAndAdditiveOptics() {
        assertTrue(AuraHardwareProfile.ADDITIVE_OPTICS)
        assertEquals(1050, AuraHardwareProfile.PEAK_NITS)
        assertEquals(5, AuraHardwareProfile.DIMMING_MAX_LEVEL)
        assertEquals(0, AuraHardwareProfile.DIMMING_LEVELS.first)
        assertEquals(5, AuraHardwareProfile.DIMMING_LEVELS.last)

        val defaults = HdrCalibrationProfile.DEFAULT
        assertEquals(1050f, defaults.peakNits, 0f)
        assertEquals(0.0001f, defaults.blackFloor, 0f)
        assertEquals(2, defaults.dimmingLevel)
        assertEquals(2, defaults.electrochromicLevel)
        assertEquals(100f, defaults.ambientLux, 0f)
        assertEquals(HdrTransferFunction.PQ_ST2084, defaults.transfer)
        assertEquals(ToneMappingCurve.ACES_FILMIC, defaults.curve)
        assertEquals(1000f, defaults.hlgPeakNits, 0f)
        assertEquals(0.90f, defaults.kneeStart, 0f)

        assertEquals(256, HdrCalibrationProfile.LUT_SIZE)
        assertEquals(256, Hdr10ToneMapCalibration.DEFAULT_LUT_SIZE)

        val calibration = Hdr10ToneMapCalibration()
        assertEquals(defaults, calibration.profile)
        assertEquals(0.0001f, calibration.effectiveBlackFloor, 0f)
        assertTrue(calibration.effectivePeakNits <= 1050f)
        assertTrue(calibration.effectivePeakNits >= 1050f * 0.55f - 1e-3f)
        assertTrue(calibration.effectiveKneeStart in 0.65f..0.97f)
        assertTrue(calibration.adaptationLoad in 0f..1f)
    }

    // ── SMPTE ST 2084 PQ ────────────────────────────────────────────────────

    @Test
    fun pqEotfMatchesSt2084AnchorPoints() {
        assertEquals(0.0, Hdr10ToneMapCalibration.pqEotfNits(0.0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.pqEotfNormalized(0.0), 0.0)
        assertEquals(92.2457, Hdr10ToneMapCalibration.pqEotfNits(0.5), 1e-3)
        assertEquals(100.0, Hdr10ToneMapCalibration.pqEotfNits(0.508078422), 0.05)
        assertEquals(1000.0, Hdr10ToneMapCalibration.pqEotfNits(0.751827096), 0.5)
        assertEquals(10000.0, Hdr10ToneMapCalibration.pqEotfNits(1.0), 1e-4)
        assertEquals(1.0, Hdr10ToneMapCalibration.pqEotfNormalized(1.0), 1e-9)

        // Out-of-range / non-finite inputs are sanitised, never NaN.
        assertEquals(0.0, Hdr10ToneMapCalibration.pqEotfNits(-1.0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.pqEotfNits(Double.NaN), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.pqEotfNits(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(10000.0, Hdr10ToneMapCalibration.pqEotfNits(2.5), 1e-4)
        assertEquals(10000.0, Hdr10ToneMapCalibration.pqEotfNits(Double.POSITIVE_INFINITY), 1e-4)
    }

    @Test
    fun pqOetfMatchesSt2084AnchorsAndRoundTrips() {
        assertEquals(0.0, Hdr10ToneMapCalibration.pqOetfFromNits(0.0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.pqOetfFromNits(-10.0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.pqOetfFromNits(Double.NaN), 0.0)
        assertEquals(0.149945732, Hdr10ToneMapCalibration.pqOetfFromNits(1.0), 1e-6)
        assertEquals(0.299699092, Hdr10ToneMapCalibration.pqOetfFromNits(10.0), 1e-6)
        assertEquals(0.508078422, Hdr10ToneMapCalibration.pqOetfFromNits(100.0), 1e-6)
        assertEquals(0.751827096, Hdr10ToneMapCalibration.pqOetfFromNits(1000.0), 1e-6)
        assertEquals(1.0, Hdr10ToneMapCalibration.pqOetfFromNits(10000.0), 1e-6)
        assertEquals(1.0, Hdr10ToneMapCalibration.pqOetfFromNits(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.pqOetfNormalized(0.0), 0.0)
        assertEquals(1.0, Hdr10ToneMapCalibration.pqOetfNormalized(1.0), 1e-9)

        val signals = doubleArrayOf(0.05, 0.1, 0.25, 0.5, 0.6, 0.75, 0.9, 1.0)
        for (signal in signals) {
            val nits = Hdr10ToneMapCalibration.pqEotfNits(signal)
            val roundTrip = Hdr10ToneMapCalibration.pqOetfFromNits(nits)
            assertEquals("PQ round-trip at $signal", signal, roundTrip, 1e-6)
        }
    }

    // ── ARIB STD-B67 / BT.2100 HLG ──────────────────────────────────────────

    @Test
    fun hlgOetfMatchesStandardAnchorsAndIsContinuous() {
        assertEquals(0.0, Hdr10ToneMapCalibration.hlgOetf(0.0), 0.0)
        assertEquals(0.5, Hdr10ToneMapCalibration.hlgOetf(1.0 / 12.0), 1e-12)
        assertEquals(0.871643471, Hdr10ToneMapCalibration.hlgOetf(0.5), 1e-6)
        assertEquals(1.0, Hdr10ToneMapCalibration.hlgOetf(1.0), 1e-8)
        assertEquals(0.0, Hdr10ToneMapCalibration.hlgOetf(Double.NaN), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.hlgOetf(-0.5), 0.0)

        val below = Hdr10ToneMapCalibration.hlgOetf(1.0 / 12.0 - 1e-9)
        val above = Hdr10ToneMapCalibration.hlgOetf(1.0 / 12.0 + 1e-9)
        assertEquals(0.5, below, 1e-4)
        assertEquals(0.5, above, 1e-4)
        assertTrue(above >= below)
    }

    @Test
    fun hlgInverseOetfAndEotfRoundTrip() {
        assertEquals(0.0, Hdr10ToneMapCalibration.hlgInverseOetf(0.0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.hlgInverseOetf(Double.NaN), 0.0)
        assertEquals(1.0 / 12.0, Hdr10ToneMapCalibration.hlgInverseOetf(0.5), 1e-9)
        assertEquals(1.0, Hdr10ToneMapCalibration.hlgInverseOetf(1.0), 1e-9)
        assertEquals(1.0, Hdr10ToneMapCalibration.hlgInverseOetf(2.0), 1e-9)

        val scene = doubleArrayOf(0.0, 1.0 / 12.0, 0.2, 0.5, 0.85, 1.0)
        for (linear in scene) {
            val encoded = Hdr10ToneMapCalibration.hlgOetf(linear)
            val decoded = Hdr10ToneMapCalibration.hlgInverseOetf(encoded)
            assertEquals("HLG round-trip at $linear", linear, decoded, 1e-6)
        }

        assertEquals(0.0, Hdr10ToneMapCalibration.hlgEotfNits(0.0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.hlgEotfNits(Double.NaN), 0.0)
        assertEquals(50.697028, Hdr10ToneMapCalibration.hlgEotfNits(0.5), 0.05)
        assertEquals(203.152, Hdr10ToneMapCalibration.hlgEotfNits(0.75), 0.5)
        assertEquals(1000.0, Hdr10ToneMapCalibration.hlgEotfNits(1.0), 1e-3)
        assertEquals(400.0, Hdr10ToneMapCalibration.hlgEotfNits(1.0, peakNits = 400.0), 1e-3)

        // HLG OETF inverse from absolute nits.
        assertEquals(0.0, Hdr10ToneMapCalibration.hlgSignalFromNits(0.0), 0.0)
        assertEquals(1.0, Hdr10ToneMapCalibration.hlgSignalFromNits(1000.0), 1e-6)
        assertEquals(
            0.75,
            Hdr10ToneMapCalibration.hlgSignalFromNits(
                Hdr10ToneMapCalibration.hlgEotfNits(0.75),
            ),
            1e-6,
        )
    }

    // ── Roll-off curves & soft shoulder ─────────────────────────────────────

    @Test
    fun acesAndReinhardCurvesMatchReferenceValues() {
        assertEquals(0.0, Hdr10ToneMapCalibration.acesFilmic(0.0), 0.0)
        assertEquals(0.803797468, Hdr10ToneMapCalibration.acesFilmic(1.0), 1e-6)
        assertEquals(0.0, Hdr10ToneMapCalibration.acesFilmicNormalized(0.0), 0.0)
        assertEquals(1.0, Hdr10ToneMapCalibration.acesFilmicNormalized(1.0), 1e-9)
        assertTrue(Hdr10ToneMapCalibration.acesFilmicNormalized(0.5) > Hdr10ToneMapCalibration.acesFilmic(0.5))

        assertEquals(0.0, Hdr10ToneMapCalibration.reinhardExtended(0.0, 2.0), 0.0)
        assertEquals(0.625, Hdr10ToneMapCalibration.reinhardExtended(1.0, 2.0), 1e-9)
        assertEquals(1.0, Hdr10ToneMapCalibration.reinhardExtended(2.0, 2.0), 1e-9)
        assertEquals(1.0, Hdr10ToneMapCalibration.reinhardExtendedNormalized(1.0), 1e-9)
        assertEquals(
            Hdr10ToneMapCalibration.reinhardExtended(0.5, 2.0),
            Hdr10ToneMapCalibration.reinhard(0.5, 2.0),
            0.0,
        )
        assertEquals(
            Hdr10ToneMapCalibration.reinhardExtendedNormalized(0.7),
            Hdr10ToneMapCalibration.reinhardNormalized(0.7),
            0.0,
        )

        // Both normalized curves are monotonic and finite.
        var previousAces = -1.0
        var previousReinhard = -1.0
        var x = 0.0
        while (x <= 4.0) {
            val aces = Hdr10ToneMapCalibration.acesFilmicNormalized(x)
            val reinhard = Hdr10ToneMapCalibration.reinhardExtendedNormalized(x)
            assertTrue(aces.isFinite() && aces >= 0.0)
            assertTrue(reinhard.isFinite() && reinhard >= 0.0)
            assertTrue(aces >= previousAces)
            assertTrue(reinhard >= previousReinhard)
            previousAces = aces
            previousReinhard = reinhard
            x += 0.01
        }
    }

    @Test
    fun softShoulderIsContinuousAndAsymptoticToOne() {
        assertEquals(0.5, Hdr10ToneMapCalibration.softShoulder(0.5, 0.9), 0.0)
        assertEquals(0.9, Hdr10ToneMapCalibration.softShoulder(0.9, 0.9), 0.0)
        val justAbove = Hdr10ToneMapCalibration.softShoulder(0.90001, 0.9)
        assertTrue(justAbove >= 0.9)
        assertTrue(justAbove < 0.90002)

        val compressed = Hdr10ToneMapCalibration.softShoulder(1.5, 0.9)
        assertTrue(compressed > 0.9)
        assertTrue(compressed < 1.0)
        assertEquals(1.0, Hdr10ToneMapCalibration.softShoulder(1000.0, 0.9), 1e-6)

        var previous = -1.0
        var v = 0.0
        while (v <= 5.0) {
            val mapped = Hdr10ToneMapCalibration.softShoulder(v, 0.85)
            assertTrue(mapped.isFinite())
            assertTrue(mapped in 0.0..1.0)
            assertTrue(mapped >= previous)
            previous = mapped
            v += 0.01
        }
    }

    @Test
    fun srgbTransferRoundTripsAndKeepsZeroExact() {
        assertEquals(0.0, Hdr10ToneMapCalibration.srgbOetf(0.0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.srgbEotf(0.0), 0.0)
        assertEquals(1.0, Hdr10ToneMapCalibration.srgbOetf(1.0), 1e-9)
        assertEquals(1.0, Hdr10ToneMapCalibration.srgbEotf(1.0), 1e-9)
        val linearValues = doubleArrayOf(0.0, 0.001, 0.01, 0.1, 0.25, 0.5, 0.75, 1.0)
        for (linear in linearValues) {
            val encoded = Hdr10ToneMapCalibration.srgbOetf(linear)
            val decoded = Hdr10ToneMapCalibration.srgbEotf(encoded)
            assertEquals("sRGB round-trip at $linear", linear, decoded, 1e-6)
        }
    }

    // ── Serializable profile ────────────────────────────────────────────────

    @Test
    fun profileSanitizesOutOfRangeAndNonFiniteFields() {
        val dirty = HdrCalibrationProfile(
            peakNits = -5f,
            blackFloor = -1f,
            dimmingLevel = 99,
            ambientLux = Float.NaN,
            transfer = HdrTransferFunction.HLG_ARIB_B67,
            curve = ToneMappingCurve.REINHARD,
            hlgPeakNits = Float.POSITIVE_INFINITY,
            kneeStart = 2f,
        )
        val safe = dirty.sanitized()
        assertEquals(100f, safe.peakNits, 0f)
        assertEquals(0f, safe.blackFloor, 0f)
        assertEquals(5, safe.dimmingLevel)
        assertEquals(100f, safe.ambientLux, 0f)
        assertEquals(HdrTransferFunction.HLG_ARIB_B67, safe.transfer)
        assertEquals(ToneMappingCurve.REINHARD, safe.curve)
        assertEquals(1000f, safe.hlgPeakNits, 0f)
        assertEquals(0.98f, safe.kneeStart, 0f)

        val other = HdrCalibrationProfile(
            peakNits = 99_999f,
            blackFloor = 5f,
            dimmingLevel = -3,
            ambientLux = -50f,
            hlgPeakNits = 99_999f,
            kneeStart = -1f,
        ).sanitized()
        assertEquals(4000f, other.peakNits, 0f)
        assertEquals(HdrCalibrationProfile.MAX_BLACK_FLOOR, other.blackFloor, 0f)
        assertEquals(0, other.dimmingLevel)
        assertEquals(0.1f, other.ambientLux, 0f)
        assertEquals(4000f, other.hlgPeakNits, 0f)
        assertEquals(0.5f, other.kneeStart, 0f)

        val nanProfile = HdrCalibrationProfile(
            peakNits = Float.NaN,
            blackFloor = Float.NaN,
            ambientLux = Float.NEGATIVE_INFINITY,
            hlgPeakNits = Float.NaN,
            kneeStart = Float.NaN,
        ).sanitized()
        assertTrue(nanProfile.peakNits.isFinite())
        assertTrue(nanProfile.blackFloor.isFinite())
        assertTrue(nanProfile.ambientLux.isFinite())
        assertTrue(nanProfile.hlgPeakNits.isFinite())
        assertTrue(nanProfile.kneeStart.isFinite())
        assertEquals(1050f, nanProfile.peakNits, 0f)
        assertEquals(0.0001f, nanProfile.blackFloor, 0f)
        assertEquals(100f, nanProfile.ambientLux, 0f)
        assertEquals(1000f, nanProfile.hlgPeakNits, 0f)
        assertEquals(0.90f, nanProfile.kneeStart, 0f)
    }

    @Test
    fun profileSerializesAndDeserializesAsJson() {
        val profile = HdrCalibrationProfile(
            peakNits = 1000f,
            blackFloor = 0.005f,
            dimmingLevel = 4,
            ambientLux = 2500f,
            transfer = HdrTransferFunction.HLG_ARIB_B67,
            curve = ToneMappingCurve.REINHARD,
            hlgPeakNits = 1200f,
            kneeStart = 0.85f,
        )
        val json = Json.encodeToString(profile)
        assertTrue(json.contains("HLG_ARIB_B67"))
        assertTrue(json.contains("REINHARD"))
        assertTrue(json.contains("peakNits"))

        val decoded = Json.decodeFromString<HdrCalibrationProfile>(json)
        assertEquals(profile, decoded)
        assertEquals(profile.sanitized(), decoded.sanitized())

        val defaultDecoded = Json.decodeFromString<HdrCalibrationProfile>(
            Json.encodeToString(HdrCalibrationProfile.DEFAULT),
        )
        assertEquals(HdrCalibrationProfile.DEFAULT, defaultDecoded)
    }

    // ── Additive pure black preservation ────────────────────────────────────

    @Test
    fun pureBlackMapsToExactZeroForEveryCalibrationState() {
        val dimmings = 0..5
        val luxes = floatArrayOf(0.1f, 100f, 100_000f)
        val curves = ToneMappingCurve.entries
        val transfers = HdrTransferFunction.entries
        val blackFloors = floatArrayOf(0f, 0.0001f, 0.02f)

        for (dimming in dimmings) {
            for (lux in luxes) {
                for (curve in curves) {
                    for (transfer in transfers) {
                        for (floor in blackFloors) {
                            val p = profile(
                                dimmingLevel = dimming,
                                ambientLux = lux,
                                transfer = transfer,
                                curve = curve,
                                blackFloor = floor,
                            )
                            val calibration = Hdr10ToneMapCalibration(p)
                            val label = "dim=$dimming lux=$lux $curve $transfer floor=$floor"

                            assertEquals(label, 0f, calibration.toneMap(0f), 0f)
                            assertEquals(label, 0f, calibration.toneMap(floor), 0f)
                            assertEquals(label, 0f, calibration.toneMap(-0.5f), 0f)
                            assertEquals(label, 0f, calibration.toneMap(Float.NaN), 0f)
                            assertEquals(label, 0f, calibration.toneMap(Float.NEGATIVE_INFINITY), 0f)
                            assertEquals(label, 0f, calibration.toneMapLinear(0f), 0f)
                            assertEquals(label, 0f, calibration.toneMapNits(0f), 0f)
                            assertEquals(label, 0f, calibration.sampleLut(0f), 0f)
                            assertEquals(label, 0f, calibration.sampleLut(floor), 0f)

                            val lut = calibration.buildToneMapLut()
                            assertEquals(label, 0f, lut[0], 0f)

                            val rgb = calibration.mapRgb(0f, 0f, 0f)
                            assertEquals(label, 0f, rgb[0], 0f)
                            assertEquals(label, 0f, rgb[1], 0f)
                            assertEquals(label, 0f, rgb[2], 0f)
                            assertEquals(label, blackArgb, calibration.mapToArgb(0f, 0f, 0f))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun blackFloorCrushesBelowThresholdAndLetsAboveThrough() {
        val p = profile(blackFloor = 0.05f)
        val calibration = Hdr10ToneMapCalibration(p)
        assertEquals(0f, calibration.toneMap(0f), 0f)
        assertEquals(0f, calibration.toneMap(0.05f), 0f)
        assertEquals(0f, calibration.toneMap(0.0499f), 0f)
        assertEquals(0f, calibration.sampleLut(0.04f), 0f)
        assertTrue(calibration.toneMap(0.06f) > 0f)
        assertTrue(calibration.sampleLut(0.06f) > 0f)

        val lut = calibration.buildToneMapLut()
        for (i in 0..12) {
            assertEquals("LUT entry $i should be crushed", 0f, lut[i], 0f)
        }
        assertTrue(lut[13] > 0f)

        // A zero floor still keeps exact zero black.
        val zeroFloor = Hdr10ToneMapCalibration(profile(blackFloor = 0f))
        assertEquals(0f, zeroFloor.toneMap(0f), 0f)
        assertEquals(0.0, zeroFloor.toneMap(0f).toDouble(), 0.0)
        assertTrue(zeroFloor.toneMap(0.001f) > 0f)

        // Extreme floor up to the sanitisation cap still preserves black.
        val highFloor = Hdr10ToneMapCalibration(profile(blackFloor = 0.5f))
        assertEquals(0f, highFloor.toneMap(0.5f), 0f)
        assertTrue(highFloor.toneMap(0.51f) > 0f)
    }

    // ── 256-entry LUT ───────────────────────────────────────────────────────

    @Test
    fun lutIs256EntriesFiniteBoundedAndMonotonic() {
        val configs = listOf(
            profile(),
            profile(dimmingLevel = 0, ambientLux = 100_000f, curve = ToneMappingCurve.REINHARD),
            profile(dimmingLevel = 5, ambientLux = 0.1f, curve = ToneMappingCurve.REINHARD),
            profile(dimmingLevel = 3, ambientLux = 10_000f, transfer = HdrTransferFunction.HLG_ARIB_B67),
            profile(dimmingLevel = 1, ambientLux = 1f, transfer = HdrTransferFunction.HLG_ARIB_B67, curve = ToneMappingCurve.REINHARD),
        )

        for (p in configs) {
            val calibration = Hdr10ToneMapCalibration(p)
            val lut = calibration.buildToneMapLut()
            assertEquals(256, lut.size)
            assertEquals(0f, lut.first(), 0f)
            assertTrue("LUT tail should approach peak", lut.last() > 0.90f)
            assertTrue(lut.last() <= 1f)

            var previous = -1f
            for (i in lut.indices) {
                val value = lut[i]
                assertTrue("LUT[$i] must be finite", value.isFinite())
                assertTrue("LUT[$i]=$value out of range", value in 0f..1f)
                assertTrue("LUT[$i]=$value < LUT[${i - 1}]=$previous", value >= previous)
                previous = value
            }

            // Deterministic rebuild and copy isolation.
            val rebuilt = calibration.buildToneMapLut()
            assertArrayEquals(lut, rebuilt, 0f)
            rebuilt[0] = 0.5f
            assertEquals(0f, calibration.buildToneMapLut()[0], 0f)
            assertEquals(0f, Hdr10ToneMapCalibration.buildToneMapLut(p)[0], 0f)

            // Grid entries match exact per-channel evaluation.
            for (i in lut.indices) {
                val input = i.toFloat() / (lut.size - 1).toFloat()
                assertEquals("LUT[$i] mismatch", calibration.toneMap(input), lut[i], 1e-6f)
            }
        }
    }

    @Test
    fun lutSupportsCustomSizeAndEnforcesMonotonicity() {
        val p = profile(dimmingLevel = 1, ambientLux = 1000f)
        val calibration = Hdr10ToneMapCalibration(p)
        val small = Hdr10ToneMapCalibration.buildToneMapLut(p, 64)
        assertEquals(64, small.size)
        assertEquals(0f, small[0], 0f)
        var previous = -1f
        for (value in small) {
            assertTrue(value.isFinite() && value in 0f..1f)
            assertTrue(value >= previous)
            previous = value
        }
        assertTrue(small.last() > 0.90f)

        val tooSmall = Hdr10ToneMapCalibration.buildToneMapLut(p, 1)
        assertEquals(2, tooSmall.size)
        assertEquals(0f, tooSmall[0], 0f)
        assertTrue(tooSmall[1] >= 0f)

        assertEquals(256, calibration.buildToneMapLut().size)
    }

    @Test
    fun lutSamplingInterpolatesAndStaysMonotonic() {
        val calibration = Hdr10ToneMapCalibration(profile())
        val lut = calibration.buildToneMapLut()

        assertEquals(0f, calibration.sampleLut(0f), 0f)
        assertEquals(0f, calibration.sampleLut(-1f), 0f)
        assertEquals(0f, calibration.sampleLut(Float.NaN), 0f)
        assertEquals(lut.last(), calibration.sampleLut(1f), 1e-6f)
        assertEquals(lut.last(), calibration.sampleLut(2f), 1e-6f)
        assertEquals(lut.last(), calibration.sampleLut(Float.POSITIVE_INFINITY), 1e-6f)

        // Midpoint between two LUT grid entries should interpolate linearly.
        val lower = 10
        val midpointInput = (lower + 0.5f) / 255f
        val expectedMid = (lut[lower] + lut[lower + 1]) * 0.5f
        assertEquals(expectedMid, calibration.sampleLut(midpointInput), 2e-3f)

        // LUT sampling agrees closely with exact evaluation away from the toe.
        val probe = 0.6f
        assertEquals(calibration.toneMap(probe), calibration.sampleLut(probe), 0.02f)

        var previous = -1f
        var i = 0
        while (i <= 400) {
            val input = i / 400f
            val sampled = calibration.sampleLut(input)
            assertTrue(sampled.isFinite() && sampled in 0f..1f)
            assertTrue(sampled >= previous)
            previous = sampled
            i += 1
        }
    }

    // ── Exact tone map behaviour ────────────────────────────────────────────

    @Test
    fun toneMapIsMonotonicBoundedAndHighlightsRollOff() {
        val dimmings = intArrayOf(0, 2, 5)
        val luxes = floatArrayOf(0.1f, 100f, 100_000f)
        val curves = ToneMappingCurve.entries
        val transfers = HdrTransferFunction.entries

        for (dimming in dimmings) {
            for (lux in luxes) {
                for (curve in curves) {
                    for (transfer in transfers) {
                        val calibration = Hdr10ToneMapCalibration(
                            profile(
                                dimmingLevel = dimming,
                                ambientLux = lux,
                                curve = curve,
                                transfer = transfer,
                            ),
                        )
                        val label = "dim=$dimming lux=$lux $curve $transfer"
                        assertTrue("$label peak sanity", calibration.effectivePeakNits in 100f..1050f)

                        var previous = -1f
                        var i = 0
                        while (i <= 512) {
                            val input = i / 512f
                            val output = calibration.toneMap(input)
                            assertTrue("$label output finite", output.isFinite())
                            assertTrue("$label output range $output", output in 0f..1f)
                            assertTrue("$label non-monotonic at $input: $output < $previous", output >= previous)
                            previous = output
                            i += 1
                        }

                        assertTrue("$label low signal should be dark", calibration.toneMap(0.1f) < 0.2f)
                        assertTrue(
                            "$label highlight order",
                            calibration.toneMap(1f) >= calibration.toneMap(0.75f),
                        )
                        assertTrue(
                            "$label highlight order 2",
                            calibration.toneMap(0.75f) > calibration.toneMap(0.5f),
                        )
                        assertTrue(
                            "$label highlight order 3",
                            calibration.toneMap(0.65f) > calibration.toneMap(0.5f),
                        )
                        assertTrue("$label peak should roll off near 1", calibration.toneMap(1f) > 0.90f)
                        assertEquals(
                            "$label +Inf clamps to signal 1",
                            calibration.toneMap(1f),
                            calibration.toneMap(Float.POSITIVE_INFINITY),
                            0f,
                        )
                    }
                }
            }
        }

        val calibration = Hdr10ToneMapCalibration(profile())
        assertTrue(calibration.toneMapLinear(0.75f) <= 1f)
        assertTrue(calibration.toneMapLinear(0.75f) >= calibration.toneMapLinear(0.5f))
        assertTrue(calibration.toneMapNits(0.75f) <= calibration.effectivePeakNits + 1e-3f)
        assertTrue(calibration.toneMapNits(0.75f) > calibration.toneMapNits(0.5f))
    }

    @Test
    fun acesAndReinhardRollOffsAreDistinctButBounded() {
        val aces = Hdr10ToneMapCalibration(profile(curve = ToneMappingCurve.ACES_FILMIC))
        val reinhard = Hdr10ToneMapCalibration(profile(curve = ToneMappingCurve.REINHARD))

        val acesHighlight = aces.toneMap(0.75f)
        val reinhardHighlight = reinhard.toneMap(0.75f)
        assertTrue(acesHighlight in 0.5f..1f)
        assertTrue(reinhardHighlight in 0.5f..1f)
        assertNotEquals(acesHighlight, reinhardHighlight, 1e-4f)

        assertTrue(aces.toneMap(1f) > 0.9f)
        assertTrue(reinhard.toneMap(1f) <= 1f && reinhard.toneMap(1f) > 0.95f)
        assertEquals(0f, aces.toneMap(0f), 0f)
        assertEquals(0f, reinhard.toneMap(0f), 0f)
        assertFalse(aces.buildToneMapLut().contentEquals(reinhard.buildToneMapLut()))
    }

    @Test
    fun hlgPathDecodesAndToneMapsCorrectly() {
        val p = profile(transfer = HdrTransferFunction.HLG_ARIB_B67, hlgPeakNits = 1000f)
        val calibration = Hdr10ToneMapCalibration(p)

        assertEquals(0.0, calibration.decodeNits(0f), 0.0)
        assertEquals(50.697028, calibration.decodeNits(0.5f), 0.05)
        assertEquals(1000.0, calibration.decodeNits(1f), 1e-3)
        assertEquals(0.0, calibration.decodeNits(0f, HdrTransferFunction.PQ_ST2084), 0.0)
        assertEquals(92.2457, calibration.decodeNits(0.5f, HdrTransferFunction.PQ_ST2084), 1e-3)

        assertEquals(0f, calibration.toneMap(0f), 0f)
        assertEquals(0f, calibration.toneMapHlg(0f), 0f)
        assertTrue(calibration.toneMap(0.5f) > 0f)
        assertTrue(calibration.toneMap(1f) > 0.90f)
        assertTrue(calibration.toneMap(1f) <= 1f)
        assertEquals(calibration.toneMap(0.6f), calibration.toneMapHlg(0.6f), 0f)

        // Forcing the HLG path on a PQ profile matches an HLG profile.
        val pqProfile = Hdr10ToneMapCalibration(profile(transfer = HdrTransferFunction.PQ_ST2084, hlgPeakNits = 1000f))
        assertEquals(calibration.toneMap(0.75f), pqProfile.toneMapHlg(0.75f), 1e-6f)
        assertEquals(
            Hdr10ToneMapCalibration.toneMapHlg(0.75f, p),
            calibration.toneMap(0.75f),
            1e-6f,
        )

        // hlgPeakNits changes the OOTF-referred highlight energy.
        val lowHlgPeak = Hdr10ToneMapCalibration(profile(transfer = HdrTransferFunction.HLG_ARIB_B67, hlgPeakNits = 400f))
        assertNotEquals(calibration.toneMap(0.9f), lowHlgPeak.toneMap(0.9f), 1e-4f)
    }

    // ── Electrochromic & ambient adaptation ─────────────────────────────────

    @Test
    fun electrochromicTransmissionAndLuxMappingMatchHardwareModel() {
        val expected = doubleArrayOf(1.0, 0.62, 0.36, 0.18, 0.08, 0.03)
        for (level in 0..5) {
            assertEquals(expected[level], Hdr10ToneMapCalibration.electrochromicTransmission(level), 0.0)
        }
        assertEquals(1.0, Hdr10ToneMapCalibration.electrochromicTransmission(-4), 0.0)
        assertEquals(0.03, Hdr10ToneMapCalibration.electrochromicTransmission(99), 0.0)

        assertEquals(0.0, Hdr10ToneMapCalibration.normalizedLogLux(0.1), 0.0)
        assertEquals(1.0, Hdr10ToneMapCalibration.normalizedLogLux(100_000.0), 1.0)
        assertEquals(0.5, Hdr10ToneMapCalibration.normalizedLogLux(100.0), 1e-9)
        assertEquals(0.0, Hdr10ToneMapCalibration.normalizedLogLux(-50.0), 0.0)
        assertEquals(1.0, Hdr10ToneMapCalibration.normalizedLogLux(1e9), 1.0)
        assertEquals(0.1, Hdr10ToneMapCalibration.sanitizeLux(Double.NaN), 0.0)

        assertEquals(1.0, Hdr10ToneMapCalibration.dimmingLoad(0), 0.0)
        assertEquals(0.0, Hdr10ToneMapCalibration.dimmingLoad(5), 0.0)
        assertEquals(0.6, Hdr10ToneMapCalibration.dimmingLoad(2), 1e-9)
    }

    @Test
    fun dimmingAndAmbientAdaptPeakDriveAndHighlightCompression() {
        // Brighter ambient -> higher effective peak and stronger compression.
        val luxes = floatArrayOf(0.1f, 10f, 100f, 1000f, 100_000f)
        for (dimming in 0..5) {
            var previousPeak = -1.0
            var previousKnee = 2.0
            for (lux in luxes) {
                val peak = Hdr10ToneMapCalibration.adaptivePeakNits(1050.0, dimming, lux.toDouble())
                val knee = Hdr10ToneMapCalibration.adaptiveKneeStart(0.90, dimming, lux.toDouble())
                assertTrue(peak > previousPeak)
                assertTrue(peak <= 1050.0 + 1e-9)
                assertTrue(peak >= 1050.0 * 0.55 - 1e-9)
                assertTrue(knee <= previousKnee)
                assertTrue(knee in 0.65..0.97)
                previousPeak = peak
                previousKnee = knee
            }
        }

        // More electrochromic blackout -> lower peak drive and gentler knee.
        for (lux in floatArrayOf(0.1f, 100f, 100_000f)) {
            var previousPeak = Double.MAX_VALUE
            var previousKnee = -1.0
            for (dimming in 0..5) {
                val peak = Hdr10ToneMapCalibration.adaptivePeakNits(1050.0, dimming, lux.toDouble())
                val knee = Hdr10ToneMapCalibration.adaptiveKneeStart(0.90, dimming, lux.toDouble())
                assertTrue(peak < previousPeak)
                assertTrue(knee > previousKnee)
                assertTrue(knee in 0.65..0.97)
                previousPeak = peak
                previousKnee = knee
            }
        }

        // Highlight compression strength is highest for bright, clear visor.
        val brightClear = Hdr10ToneMapCalibration.highlightCompressionStrength(0, 100_000.0)
        val darkBlackout = Hdr10ToneMapCalibration.highlightCompressionStrength(5, 0.1)
        assertTrue(brightClear > darkBlackout)
        assertTrue(brightClear in 0.0..1.0)
        assertTrue(darkBlackout in 0.0..1.0)

        val brightClearCal = Hdr10ToneMapCalibration(profile(dimmingLevel = 0, ambientLux = 100_000f))
        val darkBlackoutCal = Hdr10ToneMapCalibration(profile(dimmingLevel = 5, ambientLux = 0.1f))
        assertTrue(brightClearCal.effectivePeakNits > darkBlackoutCal.effectivePeakNits)
        assertTrue(brightClearCal.effectiveKneeStart < darkBlackoutCal.effectiveKneeStart)
        assertTrue(brightClearCal.adaptationLoad > darkBlackoutCal.adaptationLoad)
        assertNotEquals(brightClearCal.effectivePeakNits, darkBlackoutCal.effectivePeakNits, 1f)
        assertNotEquals(brightClearCal.effectiveKneeStart, darkBlackoutCal.effectiveKneeStart, 1e-4f)

        // LUTs and absolute output nits reflect the adaptive state.
        val diffs = brightClearCal.buildToneMapLut().indices.count { i ->
            kotlin.math.abs(
                brightClearCal.buildToneMapLut()[i] - darkBlackoutCal.buildToneMapLut()[i],
            ) > 0.001f
        }
        assertTrue("Adaptive LUTs should differ across states", diffs > 8)
        assertTrue(
            "Bright ambient drives higher absolute highlight nits",
            brightClearCal.toneMapNits(0.85f) > darkBlackoutCal.toneMapNits(0.85f),
        )

        // Out-of-range dimming/lux clamp cleanly in profile helpers.
        assertEquals(
            Hdr10ToneMapCalibration.adaptivePeakNits(1050.0, 0, 100_000.0),
            Hdr10ToneMapCalibration.adaptivePeakNits(1050.0, -99, 1e9),
            1e-9,
        )
        assertEquals(
            Hdr10ToneMapCalibration.adaptiveKneeStart(0.90, 5, 0.1),
            Hdr10ToneMapCalibration.adaptiveKneeStart(0.90, 99, 0.01),
            1e-9,
        )
    }

    // ── RGB / ARGB mapping & static helpers ─────────────────────────────────

    @Test
    fun rgbMappingPreservesChannelIndependenceAndAdditiveBlack() {
        val calibration = Hdr10ToneMapCalibration(profile())
        val mapped = calibration.mapRgb(0f, 0.5f, 0.8f)
        assertEquals(3, mapped.size)
        assertEquals(0f, mapped[0], 0f)
        assertTrue(mapped[1] > 0f)
        assertTrue(mapped[2] > mapped[1])

        val gray = calibration.mapRgb(0.6f, 0.6f, 0.6f)
        assertEquals(gray[0], gray[1], 0f)
        assertEquals(gray[1], gray[2], 0f)
        assertEquals(calibration.toneMap(0.6f), gray[0], 0f)

        val black = calibration.mapToArgb(0f, 0f, 0f)
        assertEquals(blackArgb, black)
        assertEquals(0xFF, (black ushr 24) and 0xFF)
        assertEquals(0, black and 0xFFFFFF)

        val greenOnly = calibration.mapToArgb(0f, 1f, 0f)
        assertEquals(0xFF, (greenOnly ushr 24) and 0xFF)
        assertEquals(0, (greenOnly ushr 16) and 0xFF)
        assertEquals(0, greenOnly and 0xFF)
        assertTrue(((greenOnly ushr 8) and 0xFF) > 0)

        val white = calibration.mapToArgb(1f, 1f, 1f)
        assertEquals(0xFFFFFFFFL.toInt(), white)

        // Explicit transfer override on RGB mapping.
        val pqCal = Hdr10ToneMapCalibration(profile(transfer = HdrTransferFunction.PQ_ST2084))
        val hlgCal = Hdr10ToneMapCalibration(profile(transfer = HdrTransferFunction.HLG_ARIB_B67))
        assertEquals(
            hlgCal.toneMap(0.5f),
            pqCal.mapRgb(0.5f, 0.5f, 0.5f, HdrTransferFunction.HLG_ARIB_B67)[0],
            1e-6f,
        )
    }

    @Test
    fun staticApiMatchesInstanceCalibration() {
        val p = profile(dimmingLevel = 4, ambientLux = 800f, curve = ToneMappingCurve.REINHARD)
        val calibration = Hdr10ToneMapCalibration(p)

        assertArrayEquals(
            calibration.buildToneMapLut(),
            Hdr10ToneMapCalibration.buildToneMapLut(p),
            0f,
        )
        assertArrayEquals(
            Hdr10ToneMapCalibration().buildToneMapLut(),
            Hdr10ToneMapCalibration.buildToneMapLut(),
            0f,
        )
        assertEquals(
            calibration.toneMapPq(0.6f),
            Hdr10ToneMapCalibration.toneMapPq(0.6f, p),
            0f,
        )
        assertEquals(
            calibration.toneMapHlg(0.6f),
            Hdr10ToneMapCalibration.toneMapHlg(0.6f, p),
            0f,
        )
        assertEquals(0f, Hdr10ToneMapCalibration.toneMapPq(0f, p), 0f)
        assertEquals(0f, Hdr10ToneMapCalibration.toneMapHlg(0f, p), 0f)

        val factory = Hdr10ToneMapCalibration.calibrate(p)
        assertNotNull(factory)
        assertEquals(p.sanitized(), factory.profile)
        assertEquals(calibration.effectivePeakNits, factory.effectivePeakNits, 0f)
        assertEquals(calibration.effectiveKneeStart, factory.effectiveKneeStart, 0f)
        assertEquals(
            Hdr10ToneMapCalibration.adaptivePeakNits(p),
            factory.effectivePeakNits.toDouble(),
            1e-3,
        )
        assertEquals(
            Hdr10ToneMapCalibration.adaptiveKneeStart(p),
            factory.effectiveKneeStart.toDouble(),
            1e-6,
        )
    }
}
