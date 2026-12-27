package com.bloodaura.core.hardware

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbCDpAltModeNegotiatorTest {

    private val eps = 0.01

    private val mode72 = UsbCDpVideoMode.AURA_1920x1200_72
    private val mode90 = UsbCDpVideoMode.AURA_1920x1200_90
    private val mode120 = UsbCDpVideoMode.AURA_1920x1200_120
    private val sbs60 = UsbCDpVideoMode.AURA_STEREO_3840x1200_60
    private val sbs90 = UsbCDpVideoMode.AURA_STEREO_3840x1200_90

    private fun edid(
        preferred: EdidDetailedTiming? = null,
        timings: List<EdidDetailedTiming> = emptyList(),
        hdr10: Boolean = false,
    ) = EdidInfo(
        manufacturerPnpId = "AUS",
        productCode = 0x1234,
        serialNumber = 1L,
        versionMajor = 1,
        versionMinor = 4,
        preferredTiming = preferred,
        timings = timings,
        hdrStaticMetadata = hdr10,
        hdrEotfFlags = if (hdr10) EdidInfo.EOTF_PQ else 0,
        hdrStaticMetadataDescriptorId = if (hdr10) 0 else null,
        audioFormatCodes = emptySet(),
        lpcmSupported = false,
        lpcmMaxChannels = 0,
        lpcmSampleRatesKhz = emptySet(),
        surroundAudioSupported = false,
        hasCta861Extension = hdr10,
        extensionCount = if (hdr10) 1 else 0,
    )

    private fun detailed(mode: UsbCDpVideoMode) = EdidDetailedTiming(
        pixelClockKhz = UsbCDpAltModeNegotiator.cvtRbTiming(mode).pixelClockKhz,
        width = mode.width,
        height = mode.height,
        refreshHz = mode.refreshHz,
        interlaced = false,
        prefersReducedBlanking = true,
    )

    // ───────────────────────────────────────────────────────────────────────
    // Link rate / bandwidth constants
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun linkRatesMatchDisplayPortEncodingMath() {
        assertEquals(1.62, UsbCDpLinkRate.RBR.rawGbpsPerLane, eps)
        assertEquals(2.70, UsbCDpLinkRate.HBR.rawGbpsPerLane, eps)
        assertEquals(5.40, UsbCDpLinkRate.HBR2.rawGbpsPerLane, eps)
        assertEquals(8.10, UsbCDpLinkRate.HBR3.rawGbpsPerLane, eps)
        assertEquals(1.296, UsbCDpLinkRate.RBR.effectiveGbpsPerLane, eps)
        assertEquals(2.16, UsbCDpLinkRate.HBR.effectiveGbpsPerLane, eps)
        assertEquals(4.32, UsbCDpLinkRate.HBR2.effectiveGbpsPerLane, eps)
        assertEquals(6.48, UsbCDpLinkRate.HBR3.effectiveGbpsPerLane, eps)
    }

    @Test
    fun twoAndFourLaneHbr2Hbr3BandwidthsAreExact() {
        assertEquals(8_640.0, UsbCDpAltModeNegotiator.linkCapacityMbps(UsbCDpLinkRate.HBR2, 2), eps)
        assertEquals(17_280.0, UsbCDpAltModeNegotiator.linkCapacityMbps(UsbCDpLinkRate.HBR2, 4), eps)
        assertEquals(12_960.0, UsbCDpAltModeNegotiator.linkCapacityMbps(UsbCDpLinkRate.HBR3, 2), eps)
        assertEquals(25_920.0, UsbCDpAltModeNegotiator.linkCapacityMbps(UsbCDpLinkRate.HBR3, 4), eps)
        assertEquals(8_640.0, UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2).capacityMbps, eps)
        assertEquals(25_920.0, UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 4).capacityMbps, eps)
    }

    @Test
    fun auraModeCatalogContainsFiveNativeTimings() {
        assertEquals(5, UsbCDpVideoMode.AURA_MODES.size)
        assertEquals(3, UsbCDpVideoMode.AURA_2D_MODES.size)
        assertEquals(2, UsbCDpVideoMode.AURA_STEREO3D_MODES.size)
        assertTrue(UsbCDpVideoMode.AURA_MODES.all { it.isAuraMode })
        assertFalse(mode72.stereo3dSbs)
        assertTrue(sbs90.stereo3dSbs)
        assertTrue(mode72.label.contains("1920×1200"))
        assertTrue(mode72.label.contains("72Hz"))
        assertTrue(sbs90.label.contains("Stereo 3D SBS"))
    }

    // ───────────────────────────────────────────────────────────────────────
    // CVT-RB timing validation
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun cvtRbPixelClocksMatchVesaReducedBlanking() {
        assertEquals(185_868, UsbCDpAltModeNegotiator.cvtRbTiming(mode72).pixelClockKhz)
        assertEquals(234_342, UsbCDpAltModeNegotiator.cvtRbTiming(mode90).pixelClockKhz)
        assertEquals(317_020, UsbCDpAltModeNegotiator.cvtRbTiming(mode120).pixelClockKhz)
        assertEquals(296_175, UsbCDpAltModeNegotiator.cvtRbTiming(sbs60).pixelClockKhz)
        assertEquals(450_658, UsbCDpAltModeNegotiator.cvtRbTiming(sbs90).pixelClockKhz)
    }

    @Test
    fun cvtRbTotalsUse160PixelHBlankAnd460MicrosecondVBlank() {
        val t120 = UsbCDpAltModeNegotiator.cvtRbTiming(mode120)
        assertEquals(160, t120.hBlank)
        assertEquals(2080, t120.hTotal)
        assertEquals(1200 + t120.vBlank, t120.vTotal)
        assertEquals(1271, t120.vTotal)
        assertTrue(t120.vBlank >= 6)

        val tSbs60 = UsbCDpAltModeNegotiator.cvtRbTiming(sbs60)
        assertEquals(160, tSbs60.hBlank)
        assertEquals(4000, tSbs60.hTotal)
        assertEquals(1235, tSbs60.vTotal)
    }

    @Test
    fun allAuraModesPassCvtRbPixelClockValidation() {
        for (mode in UsbCDpVideoMode.AURA_MODES) {
            val result = UsbCDpAltModeNegotiator.validateCvtRbMode(mode)
            assertTrue("${mode.label} should validate", result.valid)
            assertNotNull(result.timing)
            assertNull(result.error)
            assertTrue(result.timing!!.pixelClockKhz < UsbCDpAltModeNegotiator.MAX_PIXEL_CLOCK_KHZ)
        }
    }

    @Test
    fun invalidDimensionsFailCvtRbValidation() {
        val zeroWidth = UsbCDpAltModeNegotiator.validateCvtRbMode(UsbCDpVideoMode(0, 1200, 90))
        assertFalse(zeroWidth.valid)
        assertNull(zeroWidth.timing)
        assertNotNull(zeroWidth.error)

        val negativeHeight = UsbCDpAltModeNegotiator.validateCvtRbMode(UsbCDpVideoMode(1920, -1, 90))
        assertFalse(negativeHeight.valid)
    }

    @Test
    fun refreshRateOutsideSupportedRangeFailsValidation() {
        val tooLow = UsbCDpAltModeNegotiator.validateCvtRbMode(UsbCDpVideoMode(1920, 1200, 20))
        assertFalse(tooLow.valid)
        assertTrue(tooLow.error!!.contains("Refresh"))

        val tooHigh = UsbCDpAltModeNegotiator.validateCvtRbMode(UsbCDpVideoMode(1920, 1200, 480))
        assertFalse(tooHigh.valid)
    }

    @Test
    fun pixelClockAboveDp14CeilingFailsValidation() {
        val huge = UsbCDpAltModeNegotiator.validateCvtRbMode(UsbCDpVideoMode(7680, 4320, 120))
        assertFalse(huge.valid)
        assertNotNull(huge.timing)
        assertTrue(huge.timing!!.pixelClockKhz > UsbCDpAltModeNegotiator.MAX_PIXEL_CLOCK_KHZ)
        assertTrue(huge.error!!.contains("Pixel clock"))

        val sbs240 = UsbCDpAltModeNegotiator.validateCvtRbMode(
            UsbCDpVideoMode(3840, 1200, 240, stereo3dSbs = true),
        )
        assertFalse(sbs240.valid)
    }

    @Test
    fun requiredBandwidthScalesWithBitsPerChannelAndStreamOverhead() {
        val pclk = 317_020
        val sdr = UsbCDpAltModeNegotiator.requiredBandwidthMbps(pclk, 8)
        val hdr = UsbCDpAltModeNegotiator.requiredBandwidthMbps(pclk, 10)
        assertEquals(7_836.73, sdr, 0.05)
        assertEquals(9_795.92, hdr, 0.05)
        assertTrue(hdr > sdr)
        assertEquals(sdr * 1.25, hdr, 0.05)
        assertEquals(
            sdr,
            UsbCDpAltModeNegotiator.requiredBandwidthMbps(pclk, 8, 1.03),
            1e-6,
        )
        assertEquals(0.0, UsbCDpAltModeNegotiator.requiredBandwidthMbps(0, 8), 1e-9)
        assertEquals(0.0, UsbCDpAltModeNegotiator.requiredBandwidthMbps(pclk, 0), 1e-9)
    }

    @Test
    fun requiredBandwidthForAuraModesMatchesKnownValues() {
        assertEquals(4_594.66, UsbCDpAltModeNegotiator.requiredBandwidthMbps(mode72, 8), 0.05)
        assertEquals(5_792.93, UsbCDpAltModeNegotiator.requiredBandwidthMbps(mode90, 8), 0.05)
        assertEquals(7_836.73, UsbCDpAltModeNegotiator.requiredBandwidthMbps(mode120, 8), 0.05)
        assertEquals(7_321.45, UsbCDpAltModeNegotiator.requiredBandwidthMbps(sbs60, 8), 0.05)
        assertEquals(11_140.27, UsbCDpAltModeNegotiator.requiredBandwidthMbps(sbs90, 8), 0.05)
        assertEquals(13_925.33, UsbCDpAltModeNegotiator.requiredBandwidthMbps(sbs90, 10), 0.05)
    }

    @Test
    fun sbs90EightBitFitsTwoLaneHbr3ButTenBitNeedsFourLaneHbr2() {
        val req8 = UsbCDpAltModeNegotiator.requiredBandwidthMbps(sbs90, 8)
        val req10 = UsbCDpAltModeNegotiator.requiredBandwidthMbps(sbs90, 10)
        assertTrue(req8 <= UsbCDpLinkRate.HBR3.effectiveBandwidthMbps(2))
        assertTrue(req8 > UsbCDpLinkRate.HBR2.effectiveBandwidthMbps(2))
        assertTrue(req10 > UsbCDpLinkRate.HBR3.effectiveBandwidthMbps(2))
        assertTrue(req10 <= UsbCDpLinkRate.HBR2.effectiveBandwidthMbps(4))
    }

    // ───────────────────────────────────────────────────────────────────────
    // Link config selection
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun selectsTwoLaneHbr2For2d120WithUsbDataPreserved() {
        val req = UsbCDpAltModeNegotiator.requiredBandwidthMbps(mode120, 8)
        val config = UsbCDpAltModeNegotiator.selectLinkConfig(req, UsbCDpAltModeRequest())
        assertEquals(UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2), config)
    }

    @Test
    fun selectsTwoLaneHbr3AboveTwoLaneHbr2Capacity() {
        val config = UsbCDpAltModeNegotiator.selectLinkConfig(9_000.0, UsbCDpAltModeRequest())
        assertEquals(UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 2), config)
    }

    @Test
    fun spillsToFourLaneHbr2AboveTwoLaneHbr3Capacity() {
        val config = UsbCDpAltModeNegotiator.selectLinkConfig(13_000.0, UsbCDpAltModeRequest())
        assertEquals(UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 4), config)
    }

    @Test
    fun selectsFourLaneHbr3ForMaximumPayload() {
        val config = UsbCDpAltModeNegotiator.selectLinkConfig(25_900.0, UsbCDpAltModeRequest())
        assertEquals(UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 4), config)
        assertNull(UsbCDpAltModeNegotiator.selectLinkConfig(25_921.0, UsbCDpAltModeRequest()))
    }

    @Test
    fun fourLaneFirstPolicyPicksLowestPowerFourLaneLink() {
        val request = UsbCDpAltModeRequest(preferTwoLaneUsbData = false)
        assertEquals(
            UsbCDpLinkConfig(UsbCDpLinkRate.RBR, 4),
            UsbCDpAltModeNegotiator.selectLinkConfig(4_000.0, request),
        )
        assertEquals(
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR, 4),
            UsbCDpAltModeNegotiator.selectLinkConfig(6_000.0, request),
        )
        assertEquals(
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 4),
            UsbCDpAltModeNegotiator.selectLinkConfig(9_000.0, request),
        )
    }

    @Test
    fun cableLaneLimitBlocksFourLaneConfigs() {
        val request = UsbCDpAltModeRequest(cableMaxLanes = 2)
        val config = UsbCDpAltModeNegotiator.selectLinkConfig(13_000.0, request)
        assertNull(config)
        assertEquals(
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 2),
            UsbCDpAltModeNegotiator.selectLinkConfig(12_960.0, request),
        )
    }

    @Test
    fun hostAndCableRateLimitsBothApply() {
        val hostHbr2 = UsbCDpAltModeRequest(hostMaxLinkRate = UsbCDpLinkRate.HBR2)
        // 9 Gbps exceeds 2-lane HBR2 but still fits 4-lane HBR2.
        assertEquals(
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 4),
            UsbCDpAltModeNegotiator.selectLinkConfig(9_000.0, hostHbr2),
        )
        assertNull(UsbCDpAltModeNegotiator.selectLinkConfig(17_281.0, hostHbr2))
        assertEquals(
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 4),
            UsbCDpAltModeNegotiator.selectLinkConfig(9_000.0, hostHbr2.copy(preferTwoLaneUsbData = false)),
        )

        val cableHbr2 = UsbCDpAltModeRequest(cableMaxLinkRate = UsbCDpLinkRate.HBR2, cableMaxLanes = 2)
        assertNull(UsbCDpAltModeNegotiator.selectLinkConfig(9_000.0, cableHbr2))
        assertEquals(UsbCDpLinkRate.HBR2, UsbCDpAltModeNegotiator.constrainedMaxRate(cableHbr2))
    }

    @Test
    fun laneNormalizationAcceptsOnlyTwoOrFourLanes() {
        assertEquals(0, UsbCDpAltModeNegotiator.normalizeLaneCount(0))
        assertEquals(0, UsbCDpAltModeNegotiator.normalizeLaneCount(1))
        assertEquals(2, UsbCDpAltModeNegotiator.normalizeLaneCount(2))
        assertEquals(2, UsbCDpAltModeNegotiator.normalizeLaneCount(3))
        assertEquals(4, UsbCDpAltModeNegotiator.normalizeLaneCount(4))
        assertEquals(4, UsbCDpAltModeNegotiator.normalizeLaneCount(8))
    }

    @Test
    fun invalidBandwidthRequestsReturnNullConfig() {
        assertNull(UsbCDpAltModeNegotiator.selectLinkConfig(0.0, UsbCDpAltModeRequest()))
        assertNull(UsbCDpAltModeNegotiator.selectLinkConfig(-100.0, UsbCDpAltModeRequest()))
        assertNull(UsbCDpAltModeNegotiator.selectLinkConfig(Double.NaN, UsbCDpAltModeRequest()))
        assertNull(UsbCDpAltModeNegotiator.selectLinkConfig(Double.POSITIVE_INFINITY, UsbCDpAltModeRequest()))
    }

    // ───────────────────────────────────────────────────────────────────────
    // Power model
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun panelAndLinkPowerScaleWithRefreshStereoAndRate() {
        assertEquals(4.20, UsbCDpPowerModel.panelWatts(mode120), eps)
        assertEquals(3.60, UsbCDpPowerModel.panelWatts(mode90), eps)
        assertEquals(3.24, UsbCDpPowerModel.panelWatts(mode72), eps)
        assertEquals(4.00, UsbCDpPowerModel.panelWatts(sbs90), eps)
        assertEquals(3.40, UsbCDpPowerModel.panelWatts(sbs60), eps)

        val twoLaneHbr2 = UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2)
        val fourLaneHbr3 = UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 4)
        assertEquals(0.84, UsbCDpPowerModel.linkWatts(twoLaneHbr2), eps)
        assertEquals(1.92, UsbCDpPowerModel.linkWatts(fourLaneHbr3), eps)
    }

    @Test
    fun requiredInputWattsIncludeTenPercentSafetyMargin() {
        val config = UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2)
        assertEquals(7.84, UsbCDpPowerModel.rawDrawWatts(mode120, config), eps)
        assertEquals(8.624, UsbCDpPowerModel.requiredInputWatts(mode120, config), eps)
        assertEquals(7.964, UsbCDpPowerModel.requiredInputWatts(mode90, config), eps)
        assertEquals(7.568, UsbCDpPowerModel.requiredInputWatts(mode72, config), eps)
        assertEquals(7.744, UsbCDpPowerModel.requiredInputWatts(sbs60, config), eps)

        val hbr3TwoLane = UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 2)
        assertEquals(8.701, UsbCDpPowerModel.requiredInputWatts(sbs90, hbr3TwoLane), 0.005)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Negotiation from host EDID
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun emptyEdidFailsGracefully() {
        val negotiator = UsbCDpAltModeNegotiator()
        val state = negotiator.negotiate(emptyList())
        assertFalse(state.negotiated)
        assertNull(state.mode)
        assertNull(state.linkRate)
        assertEquals(UsbCDpNegotiationFailure.EDID_EMPTY, state.failure)
        assertTrue(state.message.isNotBlank())
        assertFalse(negotiator.isNegotiated)
    }

    @Test
    fun invalidEdidDescriptorsFailGracefully() {
        val negotiator = UsbCDpAltModeNegotiator()
        val state = negotiator.negotiate(
            listOf(
                UsbCDpHostMode(0, 1200, 90),
                UsbCDpHostMode(1920, 1200, 0),
            ),
        )
        assertFalse(state.negotiated)
        assertEquals(UsbCDpNegotiationFailure.NO_SUPPORTED_MODE, state.failure)
    }

    @Test
    fun selectsBest2dModeAt120HzOnTwoLaneHbr2() {
        val negotiator = UsbCDpAltModeNegotiator()
        val state = negotiator.negotiate(UsbCDpHostMode.aura2d())
        assertTrue(state.negotiated)
        assertEquals(mode120, state.mode)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(2, state.laneCount)
        assertEquals(8, state.bitsPerChannel)
        assertFalse(state.hdr)
        assertEquals(317_020, state.pixelClockKhz)
        assertEquals(8_640.0, state.linkCapacityMbps, eps)
        assertEquals(7_836.73, state.requiredBandwidthMbps, 0.05)
        assertEquals(0.907, state.bandwidthUtilization, 0.005)
        assertEquals(8.624, state.requiredInputWatts, eps)
        assertEquals(57.0, state.availablePdWatts, eps)
        assertTrue(state.fallbackReasons.isEmpty())
        assertFalse(state.thermalLimited)
        assertEquals(UsbCDpNegotiationFailure.NONE, state.failure)
        assertEquals(state, negotiator.state.value)
    }

    @Test
    fun selectsStereo3dSbs90AsHighestPixelRateModeWhenAvailable() {
        val negotiator = UsbCDpAltModeNegotiator()
        val state = negotiator.negotiate(UsbCDpHostMode.auraAll())
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertEquals(UsbCDpLinkRate.HBR3, state.linkRate)
        assertEquals(2, state.laneCount)
        assertEquals(8, state.bitsPerChannel)
        assertFalse(state.hdr)
        assertEquals(450_658, state.pixelClockKhz)
        assertEquals(11_140.27, state.requiredBandwidthMbps, 0.05)
        assertEquals(12_960.0, state.linkCapacityMbps, eps)
        assertEquals(8.701, state.requiredInputWatts, 0.005)
        assertTrue(state.fallbackReasons.isEmpty())
    }

    @Test
    fun preferStereo3dCanBoostStereoModeOverHigherRefresh2d() {
        // Default: 1920x1200@120 (276.5M px/s) beats SBS 60 (230.4M px/s).
        val edidModes = listOf(
            UsbCDpHostMode.of(mode120),
            UsbCDpHostMode.of(sbs60),
        )
        val normal = UsbCDpAltModeNegotiator().negotiate(edidModes)
        assertEquals(mode120, normal.mode)

        val stereoTuned = UsbCDpAltModeNegotiator().negotiate(
            edidModes,
            UsbCDpAltModeRequest(preferStereo3d = true),
        )
        assertEquals(sbs60, stereoTuned.mode)
        assertEquals(UsbCDpLinkRate.HBR2, stereoTuned.linkRate)
        assertEquals(2, stereoTuned.laneCount)
    }

    @Test
    fun hdr10CapableHostNegotiatesTenBitSbs90OnFourLaneHbr2() {
        val negotiator = UsbCDpAltModeNegotiator()
        val state = negotiator.negotiate(UsbCDpHostMode.auraAll(hdr10 = true))
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertEquals(10, state.bitsPerChannel)
        assertTrue(state.hdr)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(4, state.laneCount)
        assertEquals(13_925.33, state.requiredBandwidthMbps, 0.05)
        assertEquals(17_280.0, state.linkCapacityMbps, eps)
        assertEquals(0.806, state.bandwidthUtilization, 0.005)
        assertEquals(8.998, state.requiredInputWatts, 0.005)
    }

    @Test
    fun allowHdr10DisabledKeepsEightBitLink() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(hdr10 = true),
            UsbCDpAltModeRequest(allowHdr10 = false),
        )
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertEquals(8, state.bitsPerChannel)
        assertFalse(state.hdr)
        assertEquals(UsbCDpLinkRate.HBR3, state.linkRate)
        assertEquals(2, state.laneCount)
    }

    @Test
    fun hdrFallsBackToEightBitWhenTenBitExceedsCableBandwidth() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(mode120, hdr10 = true)),
            UsbCDpAltModeRequest(cableMaxLanes = 2, cableMaxLinkRate = UsbCDpLinkRate.HBR2),
        )
        assertTrue(state.negotiated)
        assertEquals(mode120, state.mode)
        assertEquals(8, state.bitsPerChannel)
        assertFalse(state.hdr)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(2, state.laneCount)
        assertTrue(state.fallbackReasons.any { it.contains("Bandwidth") })
        assertFalse(state.thermalLimited)
    }

    @Test
    fun hdrFallsBackToEightBitWhenTenBitExceedsPdBudget() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(mode120, hdr10 = true)),
            UsbCDpAltModeRequest(pdInputWatts = 8.70),
        )
        assertTrue(state.negotiated)
        assertEquals(mode120, state.mode)
        assertEquals(8, state.bitsPerChannel)
        assertFalse(state.hdr)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(2, state.laneCount)
        assertTrue(state.fallbackReasons.any { it.contains("USB-PD") })
    }

    @Test
    fun twoLaneCableCapsHdrSbs90AtEightBit() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(sbs90, hdr10 = true)),
            UsbCDpAltModeRequest(cableMaxLanes = 2),
        )
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertEquals(8, state.bitsPerChannel)
        assertFalse(state.hdr)
        assertEquals(UsbCDpLinkRate.HBR3, state.linkRate)
        assertEquals(2, state.laneCount)
        assertTrue(state.fallbackReasons.any { it.contains("Bandwidth") })
    }

    @Test
    fun bandwidthFallbackPicksLowerModeUnderTwoLaneHbr2Cable() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(cableMaxLanes = 2, cableMaxLinkRate = UsbCDpLinkRate.HBR2),
        )
        assertTrue(state.negotiated)
        assertEquals(mode120, state.mode)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(2, state.laneCount)
        assertTrue(state.fallbackReasons.any { it.contains("3840×1200 @ 90Hz") })
        assertFalse(state.thermalLimited)
    }

    @Test
    fun cableLaneLimitReportsFailureWhenNoModeFits() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(sbs90)),
            UsbCDpAltModeRequest(cableMaxLanes = 2, cableMaxLinkRate = UsbCDpLinkRate.HBR2),
        )
        assertFalse(state.negotiated)
        assertNull(state.mode)
        assertEquals(UsbCDpNegotiationFailure.CABLE_LANE_LIMIT, state.failure)
        assertFalse(state.fallbackReasons.isEmpty())
    }

    @Test
    fun hostRateCapFallsBackToFourLaneHbr2ForSbs90() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(sbs90)),
            UsbCDpAltModeRequest(hostMaxLinkRate = UsbCDpLinkRate.HBR2),
        )
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(4, state.laneCount)
        assertTrue(state.fallbackReasons.isEmpty())
    }

    @Test
    fun hostLaneCapFailureIsBandwidthExceededNotCableLimit() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(sbs90)),
            UsbCDpAltModeRequest(hostMaxLanes = 2, hostMaxLinkRate = UsbCDpLinkRate.HBR2),
        )
        assertFalse(state.negotiated)
        assertEquals(UsbCDpNegotiationFailure.BANDWIDTH_EXCEEDED, state.failure)
    }

    @Test
    fun fourLanePreferredPolicyUsesFourLaneHbr2ForHdrSbs90() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(sbs90, hdr10 = true)),
            UsbCDpAltModeRequest(preferTwoLaneUsbData = false),
        )
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertEquals(10, state.bitsPerChannel)
        assertTrue(state.hdr)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(4, state.laneCount)
    }

    @Test
    fun thermalCap90FallsBackTo90Hz2dMode() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.aura2d(),
            UsbCDpAltModeRequest(thermalMaxRefreshHz = 90),
        )
        assertTrue(state.negotiated)
        assertEquals(mode90, state.mode)
        assertTrue(state.thermalLimited)
        assertTrue(state.fallbackReasons.any { it.contains("Thermal cap 90Hz") })
    }

    @Test
    fun thermalCap72WithStereoDisabledFallsBackTo72Hz2dMode() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(
                thermalMaxRefreshHz = 72,
                thermalStereo3dAllowed = false,
            ),
        )
        assertTrue(state.negotiated)
        assertEquals(mode72, state.mode)
        assertTrue(state.thermalLimited)
        assertEquals(4, state.fallbackReasons.size)
        assertTrue(state.fallbackReasons.any { it.contains("Thermal stereo cap") })
    }

    @Test
    fun thermalPixelRateCapSkipsHeavyStereoMode() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(thermalMaxPixelsPerSecond = 300_000_000L),
        )
        assertTrue(state.negotiated)
        assertEquals(mode120, state.mode)
        assertTrue(state.thermalLimited)
        assertTrue(state.fallbackReasons.any { it.contains("Thermal pixel-rate cap") })
    }

    @Test
    fun thermalLimitWithNoEligibleModeFailsWithThermalLimit() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.aura2d(),
            UsbCDpAltModeRequest(thermalMaxRefreshHz = 60),
        )
        assertFalse(state.negotiated)
        assertNull(state.mode)
        assertEquals(UsbCDpNegotiationFailure.THERMAL_LIMIT, state.failure)
        assertFalse(state.fallbackReasons.isEmpty())
    }

    @Test
    fun lowPdWattsFallsBackToLowerRefresh2dMode() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.aura2d(),
            UsbCDpAltModeRequest(pdInputWatts = 8.0),
        )
        assertTrue(state.negotiated)
        assertEquals(mode90, state.mode)
        assertEquals(7.964, state.requiredInputWatts, eps)
        assertEquals(8.0, state.availablePdWatts, eps)
        assertEquals(1, state.fallbackReasons.size)
        assertTrue(state.fallbackReasons.all { it.contains("USB-PD") })
    }

    @Test
    fun lowerPdBudgetFallsBackTo72HzAcrossAllModes() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(pdInputWatts = 7.70),
        )
        assertTrue(state.negotiated)
        assertEquals(mode72, state.mode)
        assertEquals(7.568, state.requiredInputWatts, eps)
        assertTrue(state.fallbackReasons.any { it.contains("Stereo 3D SBS") })
    }

    @Test
    fun pdBudgetPicksHighestAffordableStereoMode() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(pdInputWatts = 8.0),
        )
        assertTrue(state.negotiated)
        assertEquals(sbs60, state.mode)
        assertEquals(7.744, state.requiredInputWatts, eps)
        assertEquals(2, state.fallbackReasons.size)
    }

    @Test
    fun insufficientPdFailsWithPdInsufficient() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.aura2d(),
            UsbCDpAltModeRequest(pdInputWatts = 6.0),
        )
        assertFalse(state.negotiated)
        assertNull(state.mode)
        assertEquals(UsbCDpNegotiationFailure.PD_INSUFFICIENT, state.failure)
        assertTrue(state.fallbackReasons.all { it.contains("USB-PD") })
    }

    @Test
    fun pdBelowMinimumContractRejectedImmediately() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(pdInputWatts = 4.9),
        )
        assertFalse(state.negotiated)
        assertEquals(UsbCDpNegotiationFailure.PD_INSUFFICIENT, state.failure)
        assertTrue(state.message.contains("minimum"))
    }

    @Test
    fun invalidPdContractRejectedImmediately() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(pdInputWatts = 57.0, pdContractValid = false),
        )
        assertFalse(state.negotiated)
        assertEquals(UsbCDpNegotiationFailure.PD_INSUFFICIENT, state.failure)
    }

    @Test
    fun pdBudgetBoundaryAllowsExactRequiredWattage() {
        val exact = UsbCDpPowerModel.requiredInputWatts(
            mode120,
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2),
        )
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(mode120)),
            UsbCDpAltModeRequest(pdInputWatts = exact),
        )
        assertTrue(state.negotiated)
        assertEquals(mode120, state.mode)
        assertEquals(exact, state.requiredInputWatts, 1e-9)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Reverse-charging guard
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun noReverseChargeRequestYieldsBlockedGuard() {
        val guard = UsbCDpPowerModel.reverseChargeGuard(UsbCDpAltModeRequest())
        assertFalse(guard.allowed)
        assertEquals(0.0, guard.grantedWatts, 1e-9)
        assertTrue(guard.reason.contains("No reverse-charge"))
    }

    @Test
    fun reverseChargeGrantedFromPdSurplus() {
        val request = UsbCDpAltModeRequest(
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 10.0,
        )
        val guard = UsbCDpPowerModel.reverseChargeGuard(request, sbs90, UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 2))
        assertTrue(guard.allowed)
        assertEquals(10.0, guard.grantedWatts, eps)
        assertEquals(57.0 - 8.701, guard.availableSurplusWatts, 0.01)
        assertTrue(guard.reason.contains("within"))
    }

    @Test
    fun reverseChargeCappedAtFifteenWatts() {
        val request = UsbCDpAltModeRequest(
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 20.0,
        )
        val guard = UsbCDpPowerModel.reverseChargeGuard(request, mode90, UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2))
        assertTrue(guard.allowed)
        assertEquals(UsbCDpPowerModel.REVERSE_CHARGE_MAX_WATTS, guard.grantedWatts, eps)
        assertTrue(guard.reason.contains("capped"))
    }

    @Test
    fun reverseChargeCappedByTightPdBudget() {
        val request = UsbCDpAltModeRequest(
            pdInputWatts = 12.0,
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 10.0,
        )
        val guard = UsbCDpPowerModel.reverseChargeGuard(request, sbs90, UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 2))
        assertTrue(guard.allowed)
        assertEquals(12.0 - 8.701, guard.grantedWatts, 0.01)
        assertTrue(guard.reason.contains("capped"))
    }

    @Test
    fun reverseChargeBlockedWhenPdFullyAllocatedToLink() {
        val config = UsbCDpLinkConfig(UsbCDpLinkRate.HBR3, 2)
        val exact = UsbCDpPowerModel.requiredInputWatts(sbs90, config)
        val request = UsbCDpAltModeRequest(
            pdInputWatts = exact,
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 5.0,
        )
        val guard = UsbCDpPowerModel.reverseChargeGuard(request, sbs90, config)
        assertFalse(guard.allowed)
        assertEquals(0.0, guard.grantedWatts, 1e-9)
        assertTrue(guard.reason.contains("fully allocated"))
    }

    @Test
    fun reverseChargeBlockedBelowBatteryFloor() {
        val request = UsbCDpAltModeRequest(
            puckBatteryPercent = 19.9,
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 5.0,
        )
        val guard = UsbCDpPowerModel.reverseChargeGuard(request, mode90, UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2))
        assertFalse(guard.allowed)
        assertEquals(0.0, guard.grantedWatts, 1e-9)
        assertTrue(guard.reason.contains("Battery"))

        val atFloor = request.copy(puckBatteryPercent = 20.0)
        assertTrue(UsbCDpPowerModel.reverseChargeGuard(atFloor, mode90, UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2)).allowed)
    }

    @Test
    fun reverseChargeBlockedWithoutValidPdContract() {
        val base = UsbCDpAltModeRequest(
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 5.0,
        )
        val noContract = UsbCDpPowerModel.reverseChargeGuard(
            base.copy(pdContractValid = false),
            mode90,
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2),
        )
        assertFalse(noContract.allowed)
        assertTrue(noContract.reason.contains("No valid USB-PD"))

        val tooLow = UsbCDpPowerModel.reverseChargeGuard(
            base.copy(pdInputWatts = 4.9),
            mode90,
            UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2),
        )
        assertFalse(tooLow.allowed)
    }

    @Test
    fun reverseChargeWithoutActiveLinkUsesBasePuckDraw() {
        val request = UsbCDpAltModeRequest(
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 4.0,
        )
        val guard = UsbCDpPowerModel.reverseChargeGuard(request)
        assertTrue(guard.allowed)
        assertEquals(4.0, guard.grantedWatts, eps)
        assertEquals(57.0 - 2.8 * 1.1, guard.availableSurplusWatts, 0.01)
    }

    @Test
    fun reverseChargeZeroOrNegativeRequestTreatedAsNoRequest() {
        val base = UsbCDpAltModeRequest(reverseChargeRequested = true)
        assertFalse(UsbCDpPowerModel.reverseChargeGuard(base.copy(reverseChargeRequestedWatts = 0.0)).allowed)
        assertFalse(UsbCDpPowerModel.reverseChargeGuard(base.copy(reverseChargeRequestedWatts = -5.0)).allowed)
        assertFalse(UsbCDpPowerModel.reverseChargeGuard(base.copy(reverseChargeRequestedWatts = Double.NaN)).allowed)
        assertFalse(
            UsbCDpPowerModel.reverseChargeGuard(
                UsbCDpAltModeRequest(reverseChargeRequested = false, reverseChargeRequestedWatts = 10.0),
            ).allowed,
        )
    }

    @Test
    fun negotiationIntegratesReverseChargeGuardIntoState() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(
                reverseChargeRequested = true,
                reverseChargeRequestedWatts = 10.0,
            ),
        )
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertTrue(state.reverseChargeAllowed)
        assertEquals(10.0, state.reverseChargeGrantedWatts, eps)
        assertTrue(state.reverseChargeReason.contains("within"))
    }

    @Test
    fun negotiationStateBlocksReverseChargeAtLowBatteryButKeepsLink() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            listOf(UsbCDpHostMode.of(mode90)),
            UsbCDpAltModeRequest(
                puckBatteryPercent = 15.0,
                reverseChargeRequested = true,
                reverseChargeRequestedWatts = 10.0,
            ),
        )
        assertTrue(state.negotiated)
        assertEquals(mode90, state.mode)
        assertFalse(state.reverseChargeAllowed)
        assertEquals(0.0, state.reverseChargeGrantedWatts, 1e-9)
        assertTrue(state.reverseChargeReason.contains("Battery"))
    }

    @Test
    fun negotiationCapsReverseChargeUnderTightPdBudget() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(
                pdInputWatts = 12.0,
                reverseChargeRequested = true,
                reverseChargeRequestedWatts = 10.0,
            ),
        )
        assertTrue(state.negotiated)
        assertEquals(sbs90, state.mode)
        assertTrue(state.reverseChargeAllowed)
        assertEquals(12.0 - 8.701, state.reverseChargeGrantedWatts, 0.01)
        assertTrue(state.reverseChargeReason.contains("capped"))
    }

    // ───────────────────────────────────────────────────────────────────────
    // EDID parsing bridge
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun hostModesFromEdidMapsPreferredAndTimingsWithDedup() {
        val edid = edid(
            preferred = detailed(mode120),
            timings = listOf(
                detailed(mode120),
                detailed(mode90),
                detailed(sbs90),
                EdidDetailedTiming(0, 0, 0, 0, false),
            ),
            hdr10 = true,
        )
        val modes = UsbCDpAltModeNegotiator.hostModesFromEdid(edid)
        assertEquals(3, modes.size)
        val sbs = modes.first { it.width == 3840 && it.height == 1200 }
        assertTrue(sbs.stereo3dSbs)
        assertEquals(90, sbs.refreshHz)
        assertEquals(10, sbs.maxBitsPerChannel)
        assertTrue(sbs.hdr10)
        val twoD = modes.first { it.width == 1920 && it.refreshHz == 120 }
        assertFalse(twoD.stereo3dSbs)
        assertEquals(10, twoD.maxBitsPerChannel)
    }

    @Test
    fun hostModesFromEdidWithoutHdrAdvertisesEightBitOnly() {
        val edid = edid(preferred = detailed(mode72))
        val modes = UsbCDpAltModeNegotiator.hostModesFromEdid(edid)
        assertEquals(1, modes.size)
        assertEquals(8, modes[0].maxBitsPerChannel)
        assertFalse(modes[0].hdr10)
    }

    @Test
    fun negotiateOverloadAcceptsDecodedEdidInfo() {
        val negotiator = UsbCDpAltModeNegotiator()
        val edid = edid(
            preferred = detailed(mode120),
            timings = listOf(detailed(mode120), detailed(mode90)),
        )
        val state = negotiator.negotiate(edid)
        assertTrue(state.negotiated)
        assertEquals(mode120, state.mode)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
        assertEquals(2, state.laneCount)
        assertFalse(state.hdr)
    }

    @Test
    fun negotiateOverloadWithHdrEdidSelectsHdrWhenFeasible() {
        val edid = edid(
            preferred = detailed(mode90),
            timings = listOf(detailed(mode90)),
            hdr10 = true,
        )
        val state = UsbCDpAltModeNegotiator().negotiate(edid)
        assertTrue(state.negotiated)
        assertEquals(mode90, state.mode)
        assertEquals(10, state.bitsPerChannel)
        assertTrue(state.hdr)
        // 90Hz 10bpc needs 7.24 Gbps, which still fits 2-lane HBR2 (8.64 Gbps).
        assertEquals(2, state.laneCount)
        assertEquals(UsbCDpLinkRate.HBR2, state.linkRate)
    }

    // ───────────────────────────────────────────────────────────────────────
    // State flow / lifecycle / serialization
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun stateFlowAndCallbackTrackNegotiationAndDisconnect() {
        var now = 1_000L
        val seen = mutableListOf<DpLinkState>()
        val negotiator = UsbCDpAltModeNegotiator(clock = { now }, onChange = { seen.add(it) })
        assertFalse(negotiator.state.value.negotiated)

        val connected = negotiator.negotiate(UsbCDpHostMode.aura2d())
        assertEquals(1_000L, connected.updatedAtMillis)
        assertEquals(connected, negotiator.state.value)
        assertEquals(1, seen.size)

        now = 2_500L
        val disconnected = negotiator.disconnect()
        assertFalse(disconnected.negotiated)
        assertNull(disconnected.mode)
        assertNull(disconnected.linkRate)
        assertEquals(2_500L, disconnected.updatedAtMillis)
        assertEquals(UsbCDpNegotiationFailure.NONE, disconnected.failure)
        assertEquals(disconnected, negotiator.state.value)
        assertEquals(2, seen.size)
    }

    @Test
    fun restorePublishesSerializedState() {
        val seen = mutableListOf<DpLinkState>()
        val negotiator = UsbCDpAltModeNegotiator(onChange = { seen.add(it) })
        val restored = DpLinkState(
            negotiated = true,
            mode = mode120,
            linkRate = UsbCDpLinkRate.HBR2,
            laneCount = 2,
            bitsPerChannel = 8,
            pixelClockKhz = 317_020,
            requiredBandwidthMbps = 7_836.73,
            linkCapacityMbps = 8_640.0,
            bandwidthUtilization = 0.907,
            requiredInputWatts = 8.624,
            availablePdWatts = 57.0,
            message = "restored",
            updatedAtMillis = 42L,
        )
        negotiator.restore(restored)
        assertEquals(restored, negotiator.state.value)
        assertTrue(negotiator.isNegotiated)
        assertEquals(listOf(restored), seen)
        assertEquals(UsbCDpLinkConfig(UsbCDpLinkRate.HBR2, 2), restored.linkConfig)
    }

    @Test
    fun negotiatedDpLinkStateSerializesAndDeserializes() {
        val original = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(hdr10 = true),
            UsbCDpAltModeRequest(
                pdInputWatts = 30.0,
                reverseChargeRequested = true,
                reverseChargeRequestedWatts = 7.5,
            ),
        )
        val json = Json.encodeToString(original)
        val decoded = Json.decodeFromString<DpLinkState>(json)
        assertEquals(original, decoded)
        assertTrue(decoded.negotiated)
        assertEquals(sbs90, decoded.mode)
        assertEquals(10, decoded.bitsPerChannel)
        assertTrue(decoded.hdr)
        assertEquals(7.5, decoded.reverseChargeGrantedWatts, eps)
    }

    @Test
    fun fallbackDpLinkStateSerializesAndDeserializes() {
        val original = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(cableMaxLanes = 2, cableMaxLinkRate = UsbCDpLinkRate.HBR2),
        )
        val decoded = Json.decodeFromString<DpLinkState>(Json.encodeToString(original))
        assertEquals(original, decoded)
    }

    @Test
    fun requestAndGuardSerializeRoundTrip() {
        val request = UsbCDpAltModeRequest(
            hostMaxLanes = 2,
            hostMaxLinkRate = UsbCDpLinkRate.HBR2,
            cableMaxLanes = 2,
            cableMaxLinkRate = UsbCDpLinkRate.HBR2,
            thermalMaxRefreshHz = 90,
            thermalStereo3dAllowed = false,
            thermalMaxPixelsPerSecond = 300_000_000L,
            allowHdr10 = false,
            preferStereo3d = true,
            pdInputWatts = 30.0,
            puckBatteryPercent = 55.0,
            reverseChargeRequested = true,
            reverseChargeRequestedWatts = 5.0,
        )
        val decodedRequest = Json.decodeFromString<UsbCDpAltModeRequest>(Json.encodeToString(request))
        assertEquals(request, decodedRequest)

        val guard = UsbCDpPowerModel.reverseChargeGuard(request)
        val decodedGuard = Json.decodeFromString<UsbCDpReverseChargeGuard>(Json.encodeToString(guard))
        assertEquals(guard, decodedGuard)
    }

    @Test
    fun linkStateLabelAndSummaryAreInformative() {
        val state = UsbCDpAltModeNegotiator().negotiate(
            UsbCDpHostMode.auraAll(hdr10 = true),
        )
        assertTrue(state.label.contains("3840×1200"))
        assertTrue(state.label.contains("90Hz"))
        assertTrue(state.label.contains("4-lane HBR2"))
        assertTrue(state.label.contains("HDR10"))
        assertEquals(state.label, state.summary)
        assertEquals("No USB-C DP Alt Mode link", DpLinkState().label)
    }

    @Test
    fun repeatedNegotiationsReplacePreviousState() {
        val negotiator = UsbCDpAltModeNegotiator()
        val first = negotiator.negotiate(UsbCDpHostMode.auraAll())
        assertEquals(sbs90, first.mode)

        val second = negotiator.negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(thermalMaxRefreshHz = 72, thermalStereo3dAllowed = false),
        )
        assertEquals(mode72, second.mode)
        assertEquals(second, negotiator.state.value)

        val failed = negotiator.negotiate(
            UsbCDpHostMode.auraAll(),
            UsbCDpAltModeRequest(thermalMaxRefreshHz = 60, thermalStereo3dAllowed = false),
        )
        assertFalse(failed.negotiated)
        assertEquals(failed, negotiator.state.value)
    }
}
