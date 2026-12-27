package com.bloodaura.core.hardware

import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class DpInCaptureScalerTest {

    // ───────────────────────────────────────────────────────────────────────
    // EDID test fixtures
    // ───────────────────────────────────────────────────────────────────────

    private fun encodePnp(pnp: String): Pair<Int, Int> {
        require(pnp.length == 3)
        val a = pnp[0].uppercaseChar() - 'A' + 1
        val b = pnp[1].uppercaseChar() - 'A' + 1
        val c = pnp[2].uppercaseChar() - 'A' + 1
        val raw = (a shl 10) or (b shl 5) or c
        return (raw shr 8) to (raw and 0xFF)
    }

    private fun dtd(
        pixelClockKhz: Int,
        width: Int,
        height: Int,
        refreshHz: Int = 60,
        interlaced: Boolean = false,
        hBlank: Int = when {
            width >= 2560 -> 560
            height > 1080 -> 160
            else -> 280
        },
    ): ByteArray {
        val targetTotal = pixelClockKhz.toDouble() * 1000.0 / refreshHz
        val hTotal = width + hBlank
        val vTotal = (targetTotal / hTotal).roundToInt()
        require(vTotal > height) { "Cannot build DTD ${width}x${height}@${refreshHz}: vTotal=$vTotal" }
        val vBlank = vTotal - height
        val raw = ByteArray(18)
        val clockRaw = pixelClockKhz / 10
        raw[0] = (clockRaw and 0xFF).toByte()
        raw[1] = ((clockRaw shr 8) and 0xFF).toByte()
        raw[2] = (width and 0xFF).toByte()
        raw[3] = (hBlank and 0xFF).toByte()
        raw[4] = ((((width shr 8) and 0x0F) shl 4) or ((hBlank shr 8) and 0x0F)).toByte()
        raw[5] = (height and 0xFF).toByte()
        raw[6] = (vBlank and 0xFF).toByte()
        raw[7] = ((((height shr 8) and 0x0F) shl 4) or ((vBlank shr 8) and 0x0F)).toByte()
        raw[17] = (if (interlaced) 0x80 else 0x00).toByte()
        return raw
    }

    private fun dataBlock(tag: Int, payload: ByteArray): ByteArray =
        byteArrayOf((((tag and 0x07) shl 5) or (payload.size and 0x1F)).toByte()) + payload

    private fun audioSad(formatCode: Int, channels: Int, ratesMask: Int = 0x07): ByteArray =
        byteArrayOf(
            (((formatCode and 0x0F) shl 3) or ((channels - 1) and 0x07)).toByte(),
            ratesMask.toByte(),
            0x00,
        )

    private fun hdrStaticMetadataBlock(
        eotfFlags: Int,
        smdId: Int = 0,
    ): ByteArray = dataBlock(7, byteArrayOf(0x06, eotfFlags.toByte(), smdId.toByte(), 0x00, 0x00))

    private fun checksumBlock(block: ByteArray) {
        var sum = 0
        for (i in 0 until 127) sum = (sum + (block[i].toInt() and 0xFF)) and 0xFF
        block[127] = ((256 - sum) and 0xFF).toByte()
    }

    private fun buildEdid(
        pnp: String = "DEL",
        productCode: Int = 0x0A1B,
        serialNumber: Long = 0x0A0B0C0DL,
        versionMajor: Int = 1,
        versionMinor: Int = 4,
        dtds: List<ByteArray> = listOf(dtd(148500, 1920, 1080, 60)),
        ctaDataBlocks: List<ByteArray>? = null,
        ctaDataBytesOverride: ByteArray? = null,
        ctaDtds: List<ByteArray> = emptyList(),
        ctaRevision: Int = 3,
        corruptBaseChecksum: Boolean = false,
        corruptCtaChecksum: Boolean = false,
        headerOverride: ByteArray? = null,
        pnpBytesOverride: Pair<Int, Int>? = null,
        extensionCountOverride: Int? = null,
    ): ByteArray {
        val base = ByteArray(128)
        val header = byteArrayOf(
            0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00,
        )
        headerOverride?.copyInto(base) ?: header.copyInto(base)

        val pnpBytes = pnpBytesOverride ?: encodePnp(pnp)
        base[8] = pnpBytes.first.toByte()
        base[9] = pnpBytes.second.toByte()
        base[10] = (productCode and 0xFF).toByte()
        base[11] = ((productCode shr 8) and 0xFF).toByte()
        for (i in 0 until 4) {
            base[12 + i] = ((serialNumber shr (8 * i)) and 0xFF).toByte()
        }
        base[17] = (2024 - 1990).toByte()
        base[18] = versionMajor.toByte()
        base[19] = versionMinor.toByte()
        base[20] = 0x80.toByte()
        base[21] = 52
        base[22] = 32
        base[23] = 120
        for (i in 38 until 54) base[i] = 0x01

        for ((slot, timing) in dtds.take(4).withIndex()) {
            timing.copyInto(base, 54 + slot * 18)
        }

        val dataBytes = ctaDataBytesOverride ?: ctaDataBlocks?.fold(ByteArray(0)) { acc, b -> acc + b }
        val hasExtension = dataBytes != null || ctaDtds.isNotEmpty()
        val extensionCount = extensionCountOverride ?: if (hasExtension) 1 else 0
        base[126] = extensionCount.toByte()
        checksumBlock(base)
        if (corruptBaseChecksum) {
            base[127] = (base[127].toInt() xor 0x55).toByte()
        }

        if (!hasExtension) return base

        val ext = ByteArray(128)
        ext[0] = 0x02
        ext[1] = ctaRevision.toByte()
        val blocks = dataBytes ?: ByteArray(0)
        val dtdOffset = 4 + blocks.size
        require(dtdOffset <= 127) { "CTA data blocks too large for one extension" }
        ext[2] = dtdOffset.toByte()
        ext[3] = 0
        blocks.copyInto(ext, 4)
        for ((index, timing) in ctaDtds.withIndex()) {
            val offset = dtdOffset + index * 18
            require(offset + 18 <= 127) { "CTA DTDs overflow extension block" }
            timing.copyInto(ext, offset)
        }
        checksumBlock(ext)
        if (corruptCtaChecksum) {
            ext[127] = (ext[127].toInt() xor 0x55).toByte()
        }
        return base + ext
    }

    private fun parseOk(bytes: ByteArray): EdidInfo {
        val result = EdidParser.parse(bytes)
        assertTrue("Expected parse success but got $result", result is EdidParseResult.Success)
        return (result as EdidParseResult.Success).edid
    }

    private fun parseFail(bytes: ByteArray): String {
        val result = EdidParser.parse(bytes)
        assertTrue("Expected parse failure but got $result", result is EdidParseResult.Failure)
        return (result as EdidParseResult.Failure).reason
    }

    // ───────────────────────────────────────────────────────────────────────
    // EDID 1.4 / CTA-861 tests
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun edidParsesHeaderPnpProductSerialAndVersion() {
        val edid = parseOk(
            buildEdid(pnp = "DEL", productCode = 0x0A1B, serialNumber = 0x0A0B0C0DL),
        )
        assertEquals("DEL", edid.manufacturerPnpId)
        assertEquals(0x0A1B, edid.productCode)
        assertEquals(0x0A0B0C0DL, edid.serialNumber)
        assertEquals(1, edid.versionMajor)
        assertEquals(4, edid.versionMinor)
        assertEquals(0, edid.extensionCount)
        assertFalse(edid.hasCta861Extension)
        assertFalse(edid.hdrStaticMetadata)
        assertFalse(edid.lpcmSupported)
        assertFalse(edid.surroundAudioSupported)
    }

    @Test
    fun edidParsesPreferredDetailedTiming() {
        val edid = parseOk(buildEdid())
        val timing = edid.preferredTiming
        assertNotNull(timing)
        timing!!
        assertEquals(148500, timing.pixelClockKhz)
        assertEquals(1920, timing.width)
        assertEquals(1080, timing.height)
        assertEquals(60, timing.refreshHz)
        assertFalse(timing.interlaced)
        assertEquals(148.5, timing.pixelClockMhz, 1e-9)
        assertEquals(16.0 / 9.0, timing.aspectRatio, 1e-9)
        assertEquals("1920x1080@60Hz", timing.label)
        assertEquals(1, edid.timings.size)
    }

    @Test
    fun edidParses1920x1200At120HzTiming() {
        val bytes = buildEdid(dtds = listOf(dtd(308000, 1920, 1200, 120)))
        val timing = parseOk(bytes).preferredTiming!!
        assertEquals(1920, timing.width)
        assertEquals(1200, timing.height)
        assertEquals(120, timing.refreshHz)
        assertEquals(308000, timing.pixelClockKhz)
    }

    @Test
    fun edidParses3840x1080SbsTiming() {
        val bytes = buildEdid(dtds = listOf(dtd(297000, 3840, 1080, 60)))
        val timing = parseOk(bytes).preferredTiming!!
        assertEquals(3840, timing.width)
        assertEquals(1080, timing.height)
        assertEquals(60, timing.refreshHz)
        assertEquals(297000, timing.pixelClockKhz)
    }

    @Test
    fun decodePnpIdDecodesCompressedFiveBitAscii() {
        // "DEL" packed as 00100 00101 01100 = 0x10AC stored big-endian.
        val del = byteArrayOf(0x10, 0xAC.toByte())
        assertEquals("DEL", EdidParser.decodePnpId(del, 0))
        assertEquals("DEL", EdidParser.decodePnpId(buildEdid(pnp = "DEL"), 8))

        val sny = encodePnp("SNY")
        assertEquals("SNY", EdidParser.decodePnpId(byteArrayOf(sny.first.toByte(), sny.second.toByte()), 0))
        val vlv = encodePnp("VLV")
        assertEquals("VLV", EdidParser.decodePnpId(byteArrayOf(vlv.first.toByte(), vlv.second.toByte()), 0))
        val app = encodePnp("APP")
        assertEquals("APP", EdidParser.decodePnpId(byteArrayOf(app.first.toByte(), app.second.toByte()), 0))
    }

    @Test
    fun decodePnpIdRejectsInvalidLettersAndShortInput() {
        assertNull(EdidParser.decodePnpId(byteArrayOf(0x00)))
        // Zero 5-bit groups are invalid.
        assertNull(EdidParser.decodePnpId(byteArrayOf(0x00, 0x00)))
        // Group value 27 is out of A..Z range.
        val raw = (27 shl 10) or (1 shl 5) or 1
        assertNull(EdidParser.decodePnpId(byteArrayOf((raw shr 8).toByte(), raw.toByte())))
        // Reserved bit 15 set.
        val reserved = 0x8000 or (encodePnp("DEL").let { (it.first shl 8) or it.second })
        assertNull(EdidParser.decodePnpId(byteArrayOf((reserved shr 8).toByte(), reserved.toByte())))
    }

    @Test
    fun edidRejectsCorruptHeader() {
        val badHeader = byteArrayOf(0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        val reason = parseFail(buildEdid(headerOverride = badHeader))
        assertTrue(reason.contains("header"))
    }

    @Test
    fun edidRejectsBadBaseChecksum() {
        val reason = parseFail(buildEdid(corruptBaseChecksum = true))
        assertTrue(reason.contains("checksum"))
    }

    @Test
    fun edidRejectsTruncatedBlob() {
        val reason = parseFail(ByteArray(64))
        assertTrue(reason.contains("too short"))
    }

    @Test
    fun edidRejectsNonMultipleOf128Length() {
        val bytes = buildEdid() + byteArrayOf(0x00)
        val reason = parseFail(bytes)
        assertTrue(reason.contains("multiple of 128"))
    }

    @Test
    fun edidRejectsUnsupportedVersion() {
        val reason = parseFail(buildEdid(versionMajor = 2, versionMinor = 0))
        assertTrue(reason.contains("Unsupported EDID version"))
    }

    @Test
    fun edidRejectsInvalidPnpId() {
        val reason = parseFail(buildEdid(pnpBytesOverride = 0x00 to 0x00))
        assertTrue(reason.contains("PNP"))
    }

    @Test
    fun edidRejectsMissingDeclaredCtaExtension() {
        val full = buildEdid(ctaDataBlocks = listOf(hdrStaticMetadataBlock(0x04)))
        val baseOnly = full.copyOfRange(0, 128)
        val reason = parseFail(baseOnly)
        assertTrue(reason.contains("declares 1 extension"))
    }

    @Test
    fun edidRejectsCorruptCtaExtensionChecksum() {
        val bytes = buildEdid(
            ctaDataBlocks = listOf(hdrStaticMetadataBlock(0x04)),
            corruptCtaChecksum = true,
        )
        val reason = parseFail(bytes)
        assertTrue(reason.contains("extension block 1 checksum"))
    }

    @Test
    fun edidParsesHdrStaticMetadataBlockWithPqHlgAndHdr10() {
        val bytes = buildEdid(
            ctaDataBlocks = listOf(
                hdrStaticMetadataBlock(
                    eotfFlags = EdidInfo.EOTF_TRADITIONAL_GAMMA_SDR or
                        EdidInfo.EOTF_PQ or EdidInfo.EOTF_HLG,
                    smdId = 0,
                ),
            ),
        )
        val edid = parseOk(bytes)
        assertTrue(edid.hasCta861Extension)
        assertTrue(edid.hdrStaticMetadata)
        assertTrue(edid.supportsPq)
        assertTrue(edid.supportsHlg)
        assertTrue(edid.supportsHdr)
        assertTrue(edid.supportsHdr10)
        assertEquals(0, edid.hdrStaticMetadataDescriptorId)
        assertEquals(
            EdidInfo.EOTF_TRADITIONAL_GAMMA_SDR or EdidInfo.EOTF_PQ or EdidInfo.EOTF_HLG,
            edid.hdrEotfFlags,
        )
        assertFalse(edid.supportsDolbyVision)
    }

    @Test
    fun edidHdrBlockWithOnlyPqIsHdr10ButNotHlg() {
        val edid = parseOk(buildEdid(ctaDataBlocks = listOf(hdrStaticMetadataBlock(0x04))))
        assertTrue(edid.hdrStaticMetadata)
        assertTrue(edid.supportsPq)
        assertFalse(edid.supportsHlg)
        assertTrue(edid.supportsHdr)
        assertTrue(edid.supportsHdr10)
    }

    @Test
    fun edidParsesCtaAudioLpcmStereoBlock() {
        val bytes = buildEdid(
            ctaDataBlocks = listOf(
                dataBlock(1, audioSad(formatCode = 1, channels = 2, ratesMask = 0b0000100)),
            ),
        )
        val edid = parseOk(bytes)
        assertTrue(edid.lpcmSupported)
        assertEquals(2, edid.lpcmMaxChannels)
        assertEquals(setOf(48000), edid.lpcmSampleRatesKhz)
        assertEquals(setOf(1), edid.audioFormatCodes)
        assertFalse(edid.surroundAudioSupported)
    }

    @Test
    fun edidParsesSurroundAudioFormats() {
        val payload = audioSad(2, 6) + // AC-3
            audioSad(7, 6) + // DTS
            audioSad(10, 8) + // E-AC-3
            audioSad(11, 8) + // DTS-HD
            audioSad(12, 8) // MAT / TrueHD
        val bytes = buildEdid(ctaDataBlocks = listOf(dataBlock(1, payload)))
        val edid = parseOk(bytes)
        assertFalse(edid.lpcmSupported)
        assertEquals(0, edid.lpcmMaxChannels)
        assertEquals(setOf(2, 7, 10, 11, 12), edid.audioFormatCodes)
        assertTrue(edid.surroundAudioSupported)
    }

    @Test
    fun edidParsesMultichannelLpcmAsSurround() {
        val bytes = buildEdid(
            ctaDataBlocks = listOf(
                dataBlock(
                    1,
                    audioSad(formatCode = 1, channels = 8, ratesMask = 0b00010100), // 48k + 96k
                ),
            ),
        )
        val edid = parseOk(bytes)
        assertTrue(edid.lpcmSupported)
        assertEquals(8, edid.lpcmMaxChannels)
        assertEquals(setOf(48000, 96000), edid.lpcmSampleRatesKhz)
        assertTrue(edid.surroundAudioSupported)
    }

    @Test
    fun edidParsesMultipleAudioBlocksAndSampleRates() {
        val payload = audioSad(1, 2, 0b1111111) + audioSad(6, 2) // LPCM + AAC
        val edid = parseOk(buildEdid(ctaDataBlocks = listOf(dataBlock(1, payload))))
        assertTrue(edid.lpcmSupported)
        assertEquals(
            setOf(32000, 44100, 48000, 88200, 96000, 176400, 192000),
            edid.lpcmSampleRatesKhz,
        )
        assertTrue(edid.audioFormatCodes.containsAll(setOf(1, 6)))
        assertFalse(edid.surroundAudioSupported)
    }

    @Test
    fun edidParsesCtaLocalDtdInAdditionToBaseDtd() {
        val bytes = buildEdid(
            dtds = listOf(dtd(308000, 1920, 1200, 120)),
            ctaDataBlocks = listOf(hdrStaticMetadataBlock(0x04)),
            ctaDtds = listOf(dtd(297000, 1920, 1080, 120)),
        )
        val edid = parseOk(bytes)
        assertEquals(2, edid.timings.size)
        assertEquals("1920x1200@120Hz", edid.preferredTiming!!.label)
        assertEquals("1920x1080@120Hz", edid.timings[1].label)
    }

    @Test
    fun edidSkipsMonitorDescriptorAndUsesNextDtdAsPreferred() {
        val bytes = buildEdid(
            dtds = listOf(ByteArray(18), dtd(297000, 3840, 1080, 60)),
        )
        val edid = parseOk(bytes)
        assertEquals(1, edid.timings.size)
        assertEquals(3840, edid.preferredTiming!!.width)
        assertEquals(1080, edid.preferredTiming!!.height)
    }

    @Test
    fun edidParsesInterlacedFlagAndRefresh() {
        val bytes = buildEdid(
            dtds = listOf(dtd(148500, 1920, 1080, 60, interlaced = true)),
        )
        val timing = parseOk(bytes).preferredTiming!!
        assertTrue(timing.interlaced)
        assertEquals(60, timing.refreshHz)
    }

    @Test
    fun edidRejectsMalformedCtaDataBlockLength() {
        // Header claims an audio block 31 bytes long but the collection ends after it.
        val bytes = buildEdid(ctaDataBytesOverride = byteArrayOf(0x3F))
        val reason = parseFail(bytes)
        assertTrue(reason.contains("Malformed CTA-861 data block"))
    }

    @Test
    fun edidRejectsCtaRevisionZero() {
        val bytes = buildEdid(
            ctaDataBlocks = listOf(hdrStaticMetadataBlock(0x04)),
            ctaRevision = 0,
        )
        val reason = parseFail(bytes)
        assertTrue(reason.contains("revision"))
    }

    // ───────────────────────────────────────────────────────────────────────
    // DP Alt Mode bandwidth & negotiator tests
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun dp14Hbr3LaneBandwidthMatchesKnownEffectiveRates() {
        assertEquals(12.96, DpLinkBudget.effectiveBandwidthGbps(2, 8.1), 1e-9)
        assertEquals(25.92, DpLinkBudget.effectiveBandwidthGbps(4, 8.1), 1e-9)
        assertEquals(12.96, DpLinkBudget.TWO_LANE_HBR3_GBPS, 1e-9)
        assertEquals(25.92, DpLinkBudget.FOUR_LANE_HBR3_GBPS, 1e-9)
        assertEquals(
            12.96,
            DpLinkCapabilities.DP14_TWO_LANE_HBR3.effectiveBandwidthGbps,
            1e-9,
        )
        assertEquals(
            25.92,
            DpLinkCapabilities.DP14_FOUR_LANE_HBR3.effectiveBandwidthGbps,
            1e-9,
        )
    }

    @Test
    fun dpLinkRatesAccountForEightB10bEncoding() {
        assertEquals(0.8, DpLinkBudget.ENCODING_EFFICIENCY, 1e-9)
        assertEquals(17.28, DpLinkCapabilities.DP14_FOUR_LANE_HBR2.effectiveBandwidthGbps, 1e-9)
        assertEquals(8.64, DpLinkCapabilities.DP14_TWO_LANE_HBR2.effectiveBandwidthGbps, 1e-9)
        assertEquals(4.32, DpLinkCapabilities.DP14_TWO_LANE_HBR.effectiveBandwidthGbps, 1e-9)
        assertEquals(1.296, DpLinkCapabilities.DEPRECATED_ONE_LANE_RBR.effectiveBandwidthGbps, 1e-9)
        assertEquals(
            17.28,
            DpLinkConfig(DpLaneCount.FOUR, DpLinkRate.HBR2).effectiveBandwidthGbps,
            1e-9,
        )
    }

    @Test
    fun commonPixelClocksMatchCtaTimings() {
        assertEquals(148.5, DpVideoTiming(1920, 1080, 60).pixelClockMhz, 1e-9)
        assertEquals(297.0, DpVideoTiming(1920, 1080, 120).pixelClockMhz, 1e-9)
        assertEquals(154.0, DpVideoTiming(1920, 1200, 60).pixelClockMhz, 1e-9)
        assertEquals(308.0, DpVideoTiming(1920, 1200, 120).pixelClockMhz, 1e-9)
        assertEquals(297.0, DpVideoTiming(3840, 1080, 60).pixelClockMhz, 1e-9)
        assertEquals(594.0, DpVideoTiming(3840, 2160, 60).pixelClockMhz, 1e-9)
        assertEquals(1188.0, DpVideoTiming(3840, 2160, 120).pixelClockMhz, 1e-9)
    }

    @Test
    fun native1920x1200At120HdrFitsTwoLaneHbr3WithoutDsc() {
        val negotiator = DpLinkNegotiator()
        val plan = negotiator.plan(
            timing = DpVideoTiming.AURA_NATIVE_1200P_120,
            hdr = true,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
            dscEnabled = false,
        )
        assertEquals(30.0, DpLinkBudget.bitsPerPixel(hdr = true, dsc = false), 1e-9)
        assertEquals(9.24, plan.requiredBandwidthGbps, 1e-9)
        assertEquals(12.96, plan.effectiveBandwidthGbps, 1e-9)
        assertEquals(9.24 / 12.96, plan.utilization, 1e-9)
        assertTrue(plan.fits)
        assertTrue(plan.headroomGbps > 0.0)
        assertFalse(plan.dscEnabled)
    }

    @Test
    fun hd1080p120HdrFitsTwoLaneHbr3WithCorrectUtilization() {
        val plan = DpLinkNegotiator().plan(
            timing = DpVideoTiming.AURA_1080P_120,
            hdr = true,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
        )
        assertEquals(8.91, plan.requiredBandwidthGbps, 1e-9)
        assertEquals(0.6875, plan.utilization, 1e-9)
        assertTrue(plan.fits)
    }

    @Test
    fun stereo3dSbs60HdrFitsTwoLaneHbr3() {
        val plan = DpLinkNegotiator().plan(
            timing = DpVideoTiming.AURA_STEREO_3D_SBS_60,
            hdr = true,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
        )
        assertEquals(8.91, plan.requiredBandwidthGbps, 1e-9)
        assertTrue(plan.fits)
    }

    @Test
    fun fourK60OnTwoLaneHbr3RequiresDsc() {
        val negotiator = DpLinkNegotiator()
        val uncompressed = negotiator.plan(
            timing = DpVideoTiming.UHD_4K_60,
            hdr = false,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
            dscEnabled = false,
        )
        assertEquals(14.256, uncompressed.requiredBandwidthGbps, 1e-9)
        assertFalse(uncompressed.fits)
        assertTrue(uncompressed.requiredBandwidthGbps > uncompressed.effectiveBandwidthGbps)

        val compressed = negotiator.plan(
            timing = DpVideoTiming.UHD_4K_60,
            hdr = false,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
            dscEnabled = true,
        )
        assertEquals(8.0, DpLinkBudget.bitsPerPixel(hdr = false, dsc = true), 1e-9)
        assertEquals(4.752, compressed.requiredBandwidthGbps, 1e-9)
        assertTrue(compressed.dscEnabled)
        assertTrue(compressed.fits)
    }

    @Test
    fun fourK60HdrFitsFourLaneHbr3Uncompressed() {
        val plan = DpLinkNegotiator().plan(
            timing = DpVideoTiming.UHD_4K_60,
            hdr = true,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
        )
        assertEquals(17.82, plan.requiredBandwidthGbps, 1e-9)
        assertEquals(25.92, plan.effectiveBandwidthGbps, 1e-9)
        assertTrue(plan.fits)
        assertFalse(plan.dscEnabled)
    }

    @Test
    fun fourK120HdrRequiresDscEvenOnFourLaneHbr3() {
        val negotiator = DpLinkNegotiator()
        val uncompressed = negotiator.plan(
            timing = DpVideoTiming.UHD_4K_120,
            hdr = true,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            dscEnabled = false,
        )
        assertEquals(35.64, uncompressed.requiredBandwidthGbps, 1e-9)
        assertFalse(uncompressed.fits)

        val compressed = negotiator.bestPlan(
            timing = DpVideoTiming.UHD_4K_120,
            hdr = true,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            hostDscCapable = true,
        )
        assertNotNull(compressed)
        assertTrue(compressed!!.dscEnabled)
        assertTrue(compressed.fits)
        assertEquals(9.504, compressed.requiredBandwidthGbps, 1e-9)
    }

    @Test
    fun bestPlanReturnsNullWhenLinkAndHostCannotCompress() {
        val best = DpLinkNegotiator().bestPlan(
            timing = DpVideoTiming.UHD_4K_60,
            hdr = false,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
            hostDscCapable = false,
        )
        assertNull(best)
    }

    @Test
    fun hostProfilesDetectFromPnpIds() {
        assertEquals(DpHostKind.STEAM_DECK, DpHostProfile.fromPnpId("VLV").kind)
        assertEquals(DpHostKind.PS5, DpHostProfile.fromPnpId("SNY").kind)
        assertEquals(DpHostKind.XBOX_SERIES_X, DpHostProfile.fromPnpId("MSF").kind)
        assertEquals(DpHostKind.NINTENDO_SWITCH, DpHostProfile.fromPnpId("NIN").kind)
        assertEquals(DpHostKind.ROG_ALLY, DpHostProfile.fromPnpId("AUS").kind)
        assertEquals(DpHostKind.MACBOOK_OR_PC, DpHostProfile.fromPnpId("APP").kind)
        assertEquals(DpHostKind.UNKNOWN, DpHostProfile.fromPnpId("ZZZ").kind)
        assertEquals(DpHostKind.UNKNOWN, DpHostProfile.fromPnpId(null).kind)

        val edid = parseOk(buildEdid(pnp = "SNY"))
        assertEquals(DpHostKind.PS5, DpHostProfile.detect(edid).kind)
        assertEquals(8, DpHostProfile.ALL_PRESETS.size)
    }

    @Test
    fun negotiatePs5Picks1080p120HdrOnFourLaneHbr3() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.PS5,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
        )
        assertTrue(result is DpNegotiationResult.Success)
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_1080P_120, stream.timing)
        assertTrue(stream.hdr)
        assertFalse(stream.dscEnabled)
        assertTrue(stream.stereo3d.not())
        assertEquals(ScalingMode.FIT_LETTERBOX, stream.scalingMode)
        assertEquals(DpLaneCount.FOUR, stream.link.laneCount)
        assertEquals(DpLinkRate.HBR3, stream.link.linkRate)
        assertEquals(8.91, stream.requiredBandwidthGbps, 1e-9)
        assertEquals(25.92, stream.effectiveBandwidthGbps, 1e-9)
        assertTrue(stream.utilization < 1.0)
    }

    @Test
    fun negotiateSteamDeckPicksNative1200p120Hdr() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.STEAM_DECK,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(1920, stream.timing.width)
        assertEquals(1200, stream.timing.height)
        assertEquals(120, stream.timing.refreshHz)
        assertTrue(stream.hdr)
        assertFalse(stream.dscEnabled)
    }

    @Test
    fun negotiateSwitchOneFallsBackTo1080p60Sdr() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.NINTENDO_SWITCH,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_1080P_60, stream.timing)
        assertFalse(stream.hdr)
        assertFalse(stream.dscEnabled)
    }

    @Test
    fun negotiateSwitchTwoPicks1080p120Hdr() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.NINTENDO_SWITCH_2,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_1080P_120, stream.timing)
        assertTrue(stream.hdr)
        assertFalse(stream.dscEnabled)
        assertEquals(8.91, stream.requiredBandwidthGbps, 1e-9)
    }

    @Test
    fun negotiatePcWithStereoPreferencePicks3840x1080Sbs60() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.MACBOOK_OR_PC,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            prefer3dSbs = true,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_STEREO_3D_SBS_60, stream.timing)
        assertTrue(stream.stereo3d)
        assertEquals(ScalingMode.STEREO_3D_SBS_SPLIT, stream.scalingMode)
        assertTrue(stream.hdr)
    }

    @Test
    fun negotiateSwitchOneIgnoresStereoPreferenceAndFallsBackTo1080p60() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.NINTENDO_SWITCH,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            prefer3dSbs = true,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_1080P_60, stream.timing)
        assertFalse(stream.stereo3d)
        assertFalse(stream.hdr)
    }

    @Test
    fun negotiateHdrHostOnTwoLaneHbr2UsesDscForHdrNative() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.MACBOOK_OR_PC,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR2.copy(dscSupported = true),
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_NATIVE_1200P_120, stream.timing)
        assertTrue(stream.hdr)
        assertTrue(stream.dscEnabled)
        assertEquals(2.464, stream.requiredBandwidthGbps, 1e-9)
        assertEquals(8.64, stream.effectiveBandwidthGbps, 1e-9)
        assertNotNull(stream.fallbackReason)
        assertTrue(stream.fallbackReason!!.contains("DSC"))
    }

    @Test
    fun negotiateNonDscHostOnTwoLaneHbr2DropsHdrButKeepsNativeTiming() {
        val noDscPc = DpHostProfile.MACBOOK_OR_PC.copy(dscCapable = false)
        val result = DpLinkNegotiator().negotiate(
            host = noDscPc,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR2,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_NATIVE_1200P_120, stream.timing)
        assertFalse(stream.hdr)
        assertFalse(stream.dscEnabled)
        assertEquals(7.392, stream.requiredBandwidthGbps, 1e-9)
        assertTrue(stream.requiredBandwidthGbps <= stream.effectiveBandwidthGbps)
    }

    @Test
    fun negotiateDscCapablePcOnTwoLaneHbrUsesDscToKeepNative1200p120Hdr() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.MACBOOK_OR_PC,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR.copy(dscSupported = true),
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_NATIVE_1200P_120, stream.timing)
        assertTrue(stream.hdr)
        assertTrue(stream.dscEnabled)
        assertEquals(2.464, stream.requiredBandwidthGbps, 1e-9)
        assertEquals(4.32, stream.effectiveBandwidthGbps, 1e-9)
    }

    @Test
    fun negotiatePs5OnTwoLaneHbrDropsTo1080p60Sdr() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.PS5,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_1080P_60, stream.timing)
        assertFalse(stream.hdr)
        assertFalse(stream.dscEnabled)
        assertEquals(3.564, stream.requiredBandwidthGbps, 1e-9)
    }

    @Test
    fun negotiateEdidWithoutHdrGatesOffHdr() {
        val edidSdr = parseOk(buildEdid(pnp = "SNY"))
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.PS5,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            edid = edidSdr,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_1080P_120, stream.timing)
        assertFalse(stream.hdr)
    }

    @Test
    fun negotiateEdidWithHdrBlockAllowsHdr() {
        val edidHdr = parseOk(
            buildEdid(
                pnp = "SNY",
                ctaDataBlocks = listOf(hdrStaticMetadataBlock(EdidInfo.EOTF_PQ)),
            ),
        )
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.PS5,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            edid = edidHdr,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertTrue(stream.hdr)
    }

    @Test
    fun negotiatePreferHdrFalseSelectsSdrEvenOnFourLaneHbr3() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.PS5,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            preferHdr = false,
        )
        val stream = (result as DpNegotiationResult.Success).stream
        assertEquals(DpVideoTiming.AURA_1080P_120, stream.timing)
        assertFalse(stream.hdr)
        assertEquals(7.128, stream.requiredBandwidthGbps, 1e-9)
    }

    @Test
    fun negotiateFailsWhenNoTimingFitsLegacyOneLaneRbr() {
        val result = DpLinkNegotiator().negotiate(
            host = DpHostProfile.UNKNOWN,
            link = DpLinkCapabilities.DEPRECATED_ONE_LANE_RBR,
        )
        assertTrue(result is DpNegotiationResult.Failure)
        assertTrue((result as DpNegotiationResult.Failure).reason.contains("No Aura-supported timing"))
    }

    @Test
    fun negotiateXboxSeriesXPicks1080p120HdrAndRogAllyAlso() {
        val xbox = DpLinkNegotiator().negotiate(
            host = DpHostProfile.XBOX_SERIES_X,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
        ) as DpNegotiationResult.Success
        assertEquals(DpVideoTiming.AURA_1080P_120, xbox.stream.timing)
        assertTrue(xbox.stream.hdr)

        val ally = DpLinkNegotiator().negotiate(
            host = DpHostProfile.ROG_ALLY,
            link = DpLinkCapabilities.DP14_TWO_LANE_HBR3,
        ) as DpNegotiationResult.Success
        assertEquals(DpVideoTiming.AURA_1080P_120, ally.stream.timing)
        assertTrue(ally.stream.hdr)
        assertFalse(ally.stream.dscEnabled)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Low-latency scaling & aspect fit tests
    // ───────────────────────────────────────────────────────────────────────

    private val scaler = LowLatencyScaler()

    @Test
    fun fitLetterboxCenters1080pInside1200pPanel() {
        val solution = scaler.solve(1920, 1080, ScalingMode.FIT_LETTERBOX)
        assertEquals(PixelRect(0, 60, 1920, 1080), solution.dest)
        assertEquals(PixelRect(0, 0, 1920, 1080), solution.sourceCrop)
        assertEquals(60, solution.letterboxTop)
        assertEquals(60, solution.letterboxBottom)
        assertEquals(0, solution.pillarboxLeft)
        assertEquals(0, solution.pillarboxRight)
        assertEquals(1.0, solution.scaleX, 1e-9)
        assertEquals(1.0, solution.scaleY, 1e-9)
        assertNull(solution.integerScale)
        assertFalse(solution.fillsPanel)
        assertTrue(solution.aspectDeviationPercent < 1e-6)
    }

    @Test
    fun fitLetterboxPillarboxes4By3Content() {
        val solution = scaler.solve(640, 480, ScalingMode.FIT_LETTERBOX)
        assertEquals(PixelRect(160, 0, 1600, 1200), solution.dest)
        assertEquals(0, solution.letterboxTop)
        assertEquals(0, solution.letterboxBottom)
        assertEquals(160, solution.pillarboxLeft)
        assertEquals(160, solution.pillarboxRight)
        assertEquals(2.5, solution.scaleX, 1e-9)
        assertEquals(2.5, solution.scaleY, 1e-9)
    }

    @Test
    fun fitLetterboxHandlesUltrawideSource() {
        val solution = scaler.solve(2560, 1080, ScalingMode.FIT_LETTERBOX)
        assertEquals(PixelRect(0, 195, 1920, 810), solution.dest)
        assertEquals(195, solution.letterboxTop)
        assertEquals(195, solution.letterboxBottom)
    }

    @Test
    fun fillCropCropsSidesOf16By9SourceInto16By10Panel() {
        val solution = scaler.solve(1920, 1080, ScalingMode.FILL_CROP)
        assertEquals(PixelRect(0, 0, 1920, 1200), solution.dest)
        assertEquals(PixelRect(96, 0, 1728, 1080), solution.sourceCrop)
        assertEquals(1920.0 / 1728.0, solution.scaleX, 1e-9)
        assertEquals(1200.0 / 1080.0, solution.scaleY, 1e-9)
        assertEquals(solution.scaleX, solution.scaleY, 1e-9)
        assertTrue(solution.fillsPanel)
        assertTrue(solution.aspectDeviationPercent < 1e-6)
    }

    @Test
    fun fillCropCropsTopBottomOf4By3Source() {
        val solution = scaler.solve(640, 480, ScalingMode.FILL_CROP)
        assertEquals(PixelRect(0, 0, 1920, 1200), solution.dest)
        assertEquals(PixelRect(0, 40, 640, 400), solution.sourceCrop)
        assertEquals(3.0, solution.scaleX, 1e-9)
        assertEquals(3.0, solution.scaleY, 1e-9)
    }

    @Test
    fun integerSharpUpscales640x480ByTwo() {
        val solution = scaler.solve(640, 480, ScalingMode.INTEGER_SHARP)
        assertEquals(2, solution.integerScale)
        assertEquals(PixelRect(320, 120, 1280, 960), solution.dest)
        assertEquals(2.0, solution.scaleX, 1e-9)
        assertEquals(2.0, solution.scaleY, 1e-9)
        assertEquals(120, solution.letterboxTop)
        assertEquals(120, solution.letterboxBottom)
        assertEquals(320, solution.pillarboxLeft)
        assertEquals(320, solution.pillarboxRight)
    }

    @Test
    fun integerSharpUpscales320x240ByFive() {
        val solution = scaler.solve(320, 240, ScalingMode.INTEGER_SHARP)
        assertEquals(5, solution.integerScale)
        assertEquals(PixelRect(160, 0, 1600, 1200), solution.dest)
        assertEquals(5.0, solution.scaleX, 1e-9)
    }

    @Test
    fun integerSharpKeeps1080pAtNative1xWithLetterbox() {
        val solution = scaler.solve(1920, 1080, ScalingMode.INTEGER_SHARP)
        assertEquals(1, solution.integerScale)
        assertEquals(PixelRect(0, 60, 1920, 1080), solution.dest)
        assertEquals(1.0, solution.scaleX, 1e-9)
    }

    @Test
    fun integerSharpFallsBackToFractionalScaleWhenDownscaling() {
        val solution = scaler.solve(2560, 1440, ScalingMode.INTEGER_SHARP)
        assertNull(solution.integerScale)
        assertEquals(PixelRect(0, 60, 1920, 1080), solution.dest)
        assertEquals(0.75, solution.scaleX, 1e-9)
        assertEquals(0.75, solution.scaleY, 1e-9)
    }

    @Test
    fun anamorphic219Fits2560x1080IntoBand() {
        val bandHeight = (1920 * 9.0 / 21.0).roundToInt()
        assertEquals(823, bandHeight)
        val solution = scaler.solve(2560, 1080, ScalingMode.ANAMORPHIC_21_9)
        assertEquals(ScalingMode.ANAMORPHIC_21_9, solution.mode)
        assertEquals(PixelRect(0, 195, 1920, 810), solution.dest)
        assertTrue(solution.dest.height <= bandHeight)
        assertEquals(0.75, solution.scaleX, 1e-9)
        assertEquals(0.75, solution.scaleY, 1e-9)
        assertEquals(195, solution.letterboxTop)
        assertEquals(195, solution.letterboxBottom)
    }

    @Test
    fun anamorphic219Centers1920x800MoviePresentation() {
        val solution = scaler.solve(1920, 800, ScalingMode.ANAMORPHIC_21_9)
        assertEquals(PixelRect(0, 200, 1920, 800), solution.dest)
        assertEquals(1.0, solution.scaleX, 1e-9)
        assertEquals(1.0, solution.scaleY, 1e-9)
    }

    @Test
    fun anamorphic219Letterboxes16By9SourceToBandWidth() {
        val solution = scaler.solve(1920, 1080, ScalingMode.ANAMORPHIC_21_9)
        assertEquals(823, solution.dest.height)
        assertTrue(solution.dest.width < 1920)
        assertEquals(1200, solution.dest.top + solution.dest.height + solution.letterboxBottom)
        assertTrue(abs(solution.scaleX - solution.scaleY) < 0.002)
    }

    @Test
    fun stereo3dSbsSplits3840x1080IntoPerEyeViewports() {
        val solution = scaler.solve(3840, 1080, ScalingMode.STEREO_3D_SBS_SPLIT)
        assertTrue(solution.isStereo3d)
        assertEquals(PixelRect(0, 0, 1920, 1080), solution.stereoLeftEye)
        assertEquals(PixelRect(1920, 0, 1920, 1080), solution.stereoRightEye)
        assertEquals(PixelRect(0, 60, 1920, 1080), solution.dest)
        assertEquals(solution.dest, solution.stereoDestLeftEye)
        assertEquals(solution.dest, solution.stereoDestRightEye)
        assertEquals(PixelRect(0, 0, 1920, 1080), solution.sourceCrop)
        assertEquals(1.0, solution.scaleX, 1e-9)
        assertEquals(1, solution.integerScale)
        assertEquals(60, solution.letterboxTop)
    }

    @Test
    fun stereo3dSbsUpscales2560x720IntoPerEyeViewports() {
        val solution = scaler.solve(2560, 720, ScalingMode.STEREO_3D_SBS_SPLIT)
        assertEquals(PixelRect(0, 0, 1280, 720), solution.stereoLeftEye)
        assertEquals(PixelRect(1280, 0, 1280, 720), solution.stereoRightEye)
        assertEquals(PixelRect(0, 60, 1920, 1080), solution.dest)
        assertEquals(1.5, solution.scaleX, 1e-9)
        assertEquals(1.5, solution.scaleY, 1e-9)
    }

    @Test
    fun scalerHandlesTimingOverload() {
        val solution = scaler.solve(DpVideoTiming.AURA_STEREO_3D_SBS_60, ScalingMode.STEREO_3D_SBS_SPLIT)
        assertEquals(PixelRect(0, 60, 1920, 1080), solution.dest)
        assertEquals(ScalingMode.STEREO_3D_SBS_SPLIT, solution.mode)
    }

    @Test
    fun scalerRejectsInvalidDimensionsAndTinySbs() {
        assertThrows(IllegalArgumentException::class.java) {
            scaler.solve(0, 1080, ScalingMode.FIT_LETTERBOX)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scaler.solve(1920, -1, ScalingMode.FIT_LETTERBOX)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scaler.solve(1, 1080, ScalingMode.STEREO_3D_SBS_SPLIT)
        }
    }

    // ───────────────────────────────────────────────────────────────────────
    // Latency pipeline budget tests
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun default1080pSdrPipelineBudgetIsUnderGlassToPhotonTarget() {
        val budget = scaler.budgetFor(1920, 1080, hdr = false, dscEnabled = false)
        assertEquals(1.22, budget.captureMs, 1e-9)
        assertEquals(0.45, budget.colorConvertMs, 1e-9)
        assertEquals(3.0, budget.x1sWarpMs, 1e-9)
        assertEquals(4.67, budget.totalMs, 1e-9)
        assertTrue(budget.withinBudget())
        assertEquals(5.5 - 4.67, budget.headroomMs, 1e-9)
    }

    @Test
    fun hdrDscStereoSbsBudgetStaysUnderFivePointFiveMs() {
        val budget = scaler.budgetFor(
            timing = DpVideoTiming.AURA_STEREO_3D_SBS_60,
            hdr = true,
            dscEnabled = true,
            mode = ScalingMode.STEREO_3D_SBS_SPLIT,
        )
        assertEquals(1.64, budget.captureMs, 1e-9)
        assertEquals(0.75, budget.colorConvertMs, 1e-9)
        assertEquals(3.0, budget.x1sWarpMs, 1e-9)
        assertEquals(5.39, budget.totalMs, 1e-9)
        assertTrue(budget.withinBudget())
        assertTrue(budget.headroomMs > 0.0)
    }

    @Test
    fun native1200p120HdrBudgetIsUnderTarget() {
        val budget = scaler.budgetFor(
            timing = DpVideoTiming.AURA_NATIVE_1200P_120,
            hdr = true,
            dscEnabled = false,
        )
        assertEquals(LatencyPipelineBudget.DEFAULT_COLOR_CONVERT_HDR_MS, budget.colorConvertMs, 1e-9)
        assertTrue(budget.totalMs <= LatencyPipelineBudget.GLASS_TO_PHOTON_BUDGET_MS)
        assertTrue(budget.withinBudget())
    }

    @Test
    fun fourKSourceBudgetStillFitsPipelinedCeiling() {
        val budget = scaler.budgetFor(DpVideoTiming.UHD_4K_60, hdr = true, dscEnabled = true)
        assertEquals(1.59, budget.captureMs, 1e-9)
        assertEquals(5.34, budget.totalMs, 1e-9)
        assertTrue(budget.withinBudget())
    }

    @Test
    fun slowWarpScalerExceedsBudgetAndReportsFailure() {
        val slow = LowLatencyScaler(x1sWarpMs = 4.0)
        val budget = slow.budgetFor(1920, 1080, hdr = false, dscEnabled = false)
        assertEquals(5.67, budget.totalMs, 1e-9)
        assertFalse(budget.withinBudget())
        assertTrue(budget.headroomMs < 0.0)

        val manual = LatencyPipelineBudget(captureMs = 2.0, colorConvertMs = 1.0, x1sWarpMs = 3.0)
        assertEquals(6.0, manual.totalMs, 1e-9)
        assertFalse(manual.withinBudget())
        assertTrue(manual.withinBudget(limitMs = 6.0))
    }

    @Test
    fun latencyBudgetBoundaryAndValidation() {
        val exact = LatencyPipelineBudget(1.5, 1.0, 3.0)
        assertEquals(5.5, exact.totalMs, 1e-9)
        assertTrue(exact.withinBudget())
        assertEquals(0.0, exact.headroomMs, 1e-9)

        val defaultBudget = LatencyPipelineBudget.DEFAULT
        assertEquals(4.67, defaultBudget.totalMs, 1e-9)
        assertTrue(defaultBudget.withinBudget())

        assertThrows(IllegalArgumentException::class.java) {
            LatencyPipelineBudget(-0.1, 1.0, 3.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LatencyPipelineBudget(1.0, Double.NaN, 3.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LowLatencyScaler(x1sWarpMs = -1.0)
        }
    }

    // ───────────────────────────────────────────────────────────────────────
    // Cadence lock / VRR tests
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun sixtyHzConsoleInside120HzPanelGetsExact2To2CadenceLock() {
        val cadence = CadenceLockResolver.resolve(sourceRefreshHz = 60, panelRefreshHz = 120)
        assertEquals(CadenceLockKind.REPEATED, cadence.kind)
        assertEquals(2, cadence.displayFramesPerSourceFrame)
        assertEquals(2, cadence.ratioNumerator)
        assertEquals(1, cadence.ratioDenominator)
        assertEquals(120, cadence.effectivePanelRefreshHz)
        assertTrue(cadence.exactCadence)
        assertTrue(cadence.mismatch)
        assertFalse(cadence.vrrRequired)
        assertEquals("2:2 cadence lock", cadence.cadenceLabel)
        assertEquals(60, cadence.sourceRefreshHz)
        assertEquals(120, cadence.panelRefreshHz)
    }

    @Test
    fun native120HzSourceHasNoMismatch() {
        val cadence = CadenceLockResolver.resolve(120, 120)
        assertEquals(CadenceLockKind.NATIVE, cadence.kind)
        assertEquals(1, cadence.displayFramesPerSourceFrame)
        assertFalse(cadence.mismatch)
        assertFalse(cadence.vrrRequired)
        assertTrue(cadence.exactCadence)
        assertEquals("1:1 native", cadence.cadenceLabel)
    }

    @Test
    fun thirtyAnd24HzGetFourAndFiveFrameCadenceLocks() {
        val thirty = CadenceLockResolver.resolve(30, 120)
        assertEquals(CadenceLockKind.REPEATED, thirty.kind)
        assertEquals(4, thirty.displayFramesPerSourceFrame)
        assertEquals("4:4 cadence lock", thirty.cadenceLabel)
        assertFalse(thirty.vrrRequired)

        val twentyFour = CadenceLockResolver.resolve(24, 120)
        assertEquals(CadenceLockKind.REPEATED, twentyFour.kind)
        assertEquals(5, twentyFour.displayFramesPerSourceFrame)
        assertEquals("5:5 cadence lock", twentyFour.cadenceLabel)
        assertFalse(twentyFour.vrrRequired)
    }

    @Test
    fun ninetyHzCanSwitchPanelToNative90HzWhenAllowed() {
        val cadence = CadenceLockResolver.resolve(90, 120, allowPanelRateSwitch = true)
        assertEquals(CadenceLockKind.NATIVE, cadence.kind)
        assertEquals(90, cadence.effectivePanelRefreshHz)
        assertTrue(cadence.panelRefreshSwitched)
        assertFalse(cadence.mismatch)
        assertFalse(cadence.vrrRequired)
        assertEquals("1:1 native", cadence.cadenceLabel)
    }

    @Test
    fun ninetyHzInsideForced120HzIsFractionalVrr4To3() {
        val cadence = CadenceLockResolver.resolve(90, 120, allowPanelRateSwitch = false)
        assertEquals(CadenceLockKind.FRACTIONAL_VRR, cadence.kind)
        assertEquals(4, cadence.ratioNumerator)
        assertEquals(3, cadence.ratioDenominator)
        assertEquals(0, cadence.displayFramesPerSourceFrame)
        assertTrue(cadence.vrrRequired)
        assertFalse(cadence.exactCadence)
        assertEquals("4:3 VRR cadence", cadence.cadenceLabel)
    }

    @Test
    fun hundredHzInside120HzIsFractionalVrr6To5() {
        val cadence = CadenceLockResolver.resolve(100, 120)
        assertEquals(CadenceLockKind.FRACTIONAL_VRR, cadence.kind)
        assertEquals(6, cadence.ratioNumerator)
        assertEquals(5, cadence.ratioDenominator)
        assertTrue(cadence.vrrRequired)
        assertTrue(cadence.mismatch)
        assertEquals("6:5 VRR cadence", cadence.cadenceLabel)
    }

    @Test
    fun fortyEightHzInside120HzNeedsVrr5To2() {
        val cadence = CadenceLockResolver.resolve(48, 120)
        assertEquals(CadenceLockKind.FRACTIONAL_VRR, cadence.kind)
        assertEquals(5, cadence.ratioNumerator)
        assertEquals(2, cadence.ratioDenominator)
        assertTrue(cadence.vrrRequired)
    }

    @Test
    fun cadenceResolverRejectsNonPositiveRates() {
        assertThrows(IllegalArgumentException::class.java) {
            CadenceLockResolver.resolve(0, 120)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CadenceLockResolver.resolve(60, 0)
        }
    }

    // ───────────────────────────────────────────────────────────────────────
    // HDCP / signal loss state machine tests
    // ───────────────────────────────────────────────────────────────────────

    private fun controller(
        debounce: Long = 0,
        settle: Long = 0,
        timeout: Long = 800,
        clock: () -> Long = { 0L },
    ): DpInCaptureScaler = DpInCaptureScaler(
        clock = clock,
        hotPlugDebounceMs = debounce,
        handshakeSettleMs = settle,
        handshakeTimeoutMs = timeout,
    )

    @Test
    fun initialStateIsDisconnectedWithEmptyStream() {
        val scaler = DpInCaptureScaler()
        val flow: StateFlow<DpInCaptureState> = scaler.state
        val state = flow.value
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        assertFalse(state.isConnected)
        assertFalse(state.isStreaming)
        assertNull(state.host)
        assertNull(state.timing)
        assertNull(state.scaling)
        assertNull(state.cadence)
        assertNull(state.latencyBudget)
        assertFalse(state.withinLatencyBudget)
        assertFalse(state.vrrRequired)
        assertFalse(state.vrrActive)
        assertEquals("Disconnected", state.statusLabel)
    }

    @Test
    fun fullLifecycleFromHotPlugThroughHdcpAndSignalLossToUnplug() {
        val edid = buildEdid(pnp = "SNY")
        val ctrl = controller(debounce = 100, settle = 20, timeout = 500)

        var state = ctrl.onHotPlugDetected(
            edidBytes = edid,
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            hostHint = DpHostProfile.PS5,
            nowMs = 10,
        )
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        assertEquals(10L, state.hotPlugPendingSinceMs)

        state = ctrl.tick(109)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)

        state = ctrl.tick(110)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        assertEquals("Handshaking", state.statusLabel)

        state = ctrl.tick(129)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)

        state = ctrl.tick(130)
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(DpLinkStatus.LOCKED, ctrl.state.value.status)
        assertEquals(DpHostProfile.PS5, state.host)
        assertEquals(DpVideoTiming.AURA_1080P_120, state.timing)
        assertEquals(ScalingMode.FIT_LETTERBOX, state.scalingMode)
        assertEquals(PixelRect(0, 60, 1920, 1080), state.scaling!!.dest)
        assertEquals(CadenceLockKind.NATIVE, state.cadence!!.kind)
        assertTrue(state.isStreaming)
        assertTrue(state.withinLatencyBudget)
        assertFalse(state.hdr) // EDID fixture has no HDR block
        assertFalse(state.dscEnabled)
        assertEquals(130L, state.lastTransitionAtMillis)

        state = ctrl.onHdcpProtected(140)
        assertEquals(DpLinkStatus.HDCP_PROTECTED, state.status)
        assertTrue(state.hdcpRequired)
        assertTrue(state.hdcpAuthenticated)
        assertTrue(state.isStreaming)
        assertEquals("HDCP Protected", state.statusLabel)

        state = ctrl.onHdcpStatus(required = true, authenticated = false, nowMs = 150)
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertFalse(state.isStreaming)
        assertEquals("HDCP authentication failed", state.signalLostReason)
        assertEquals("HDCP authentication failed", state.lastError)
        assertTrue(state.hdcpRequired)
        assertFalse(state.hdcpAuthenticated)

        state = ctrl.retryHandshake(160)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        state = ctrl.tick(180)
        assertEquals(DpLinkStatus.LOCKED, state.status)

        state = ctrl.onSignalLost("Cable glitch", 190)
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertEquals("Cable glitch", state.signalLostReason)

        state = ctrl.onUnplug(200)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        assertNull(state.host)
        assertNull(state.edid)
        assertNull(state.timing)
        assertNull(state.link)
        assertNull(state.scaling)
        assertNull(state.cadence)
        assertNull(state.latencyBudget)
        assertNull(state.lastError)
        assertNull(state.signalLostReason)
        assertEquals(200L, state.lastTransitionAtMillis)
    }

    @Test
    fun hotPlugDebounceIgnoresTransientBounce() {
        val edid = buildEdid()
        var now = 0L
        val ctrl = controller(debounce = 120, settle = 20, timeout = 800) { now }

        ctrl.onHotPlugDetected(edid, nowMs = 0)
        ctrl.onUnplug(nowMs = 50)
        now = 500
        val state = ctrl.tick(now)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        assertNull(state.hotPlugPendingSinceMs)
    }

    @Test
    fun repeatedHotPlugEventRestartsDebounceWindow() {
        val edid = buildEdid()
        val ctrl = controller(debounce = 120, settle = 20, timeout = 800)
        ctrl.onHotPlugDetected(edid, nowMs = 0)
        ctrl.onHotPlugDetected(edid, nowMs = 90)
        var state = ctrl.tick(150)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        assertEquals(90L, state.hotPlugPendingSinceMs)
        state = ctrl.tick(209)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        state = ctrl.tick(210)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        state = ctrl.tick(230)
        assertEquals(DpLinkStatus.LOCKED, state.status)
    }

    @Test
    fun zeroDebounceAndZeroSettleLockImmediatelyOnHotPlug() {
        val ctrl = controller(debounce = 0, settle = 0, timeout = 100)
        val state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(pnp = "VLV"),
            hostHint = DpHostProfile.STEAM_DECK,
            nowMs = 5,
        )
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(DpHostProfile.STEAM_DECK, state.host)
        assertEquals(DpVideoTiming.AURA_NATIVE_1200P_120, state.timing)
        assertEquals(5L, state.lastTransitionAtMillis)
    }

    @Test
    fun handshakeTimeoutTransitionsToSignalLost() {
        val ctrl = controller(debounce = 0, settle = 300, timeout = 300)
        var state = ctrl.onHotPlugDetected(buildEdid(), hostHint = DpHostProfile.PS5, nowMs = 0)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        state = ctrl.tick(299)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        state = ctrl.tick(300)
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertEquals("Handshake timeout", state.signalLostReason)
    }

    @Test
    fun completeHandshakeLocksSynchronously() {
        val ctrl = controller(debounce = 0, settle = 100, timeout = 500)
        var state = ctrl.onHotPlugDetected(buildEdid(pnp = "SNY"), hostHint = DpHostProfile.PS5, nowMs = 0)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        state = ctrl.completeHandshake(nowMs = 10)
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(DpHostProfile.PS5, state.host)
    }

    @Test
    fun corruptEdidDuringHandshakeEndsInSignalLost() {
        val ctrl = controller(debounce = 0, settle = 0)
        val state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(corruptBaseChecksum = true),
            hostHint = DpHostProfile.PS5,
            nowMs = 0,
        )
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertTrue(state.signalLostReason!!.contains("EDID parse failed"))
        assertFalse(state.isStreaming)
    }

    @Test
    fun negotiationFailureDuringHandshakeEndsInSignalLost() {
        val ctrl = controller(debounce = 0, settle = 0)
        val state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(),
            link = DpLinkCapabilities.DEPRECATED_ONE_LANE_RBR,
            hostHint = DpHostProfile.UNKNOWN,
            nowMs = 0,
        )
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertTrue(state.signalLostReason!!.contains("No Aura-supported timing"))
    }

    @Test
    fun switchOneLocks1080p60WithExact2To2CadenceAndNoVrr() {
        val ctrl = controller(debounce = 0, settle = 0)
        val state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(pnp = "NIN"),
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            hostHint = DpHostProfile.NINTENDO_SWITCH,
            nowMs = 0,
        )
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(DpVideoTiming.AURA_1080P_60, state.timing)
        assertEquals(CadenceLockKind.REPEATED, state.cadence!!.kind)
        assertEquals(2, state.cadence!!.displayFramesPerSourceFrame)
        assertEquals("2:2 cadence lock", state.cadence!!.cadenceLabel)
        assertTrue(state.cadence!!.mismatch)
        assertFalse(state.vrrRequired)
        assertFalse(state.vrrActive)
        assertTrue(state.withinLatencyBudget)
        assertEquals(ScalingMode.FIT_LETTERBOX, state.scalingMode)
        assertEquals(PixelRect(0, 60, 1920, 1080), state.scaling!!.dest)
    }

    @Test
    fun stereo3dSbsHotPlugLocksWithSplitScalingAnd60HzCadence() {
        val ctrl = controller(debounce = 0, settle = 0)
        val state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(pnp = "APP"),
            link = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
            hostHint = DpHostProfile.MACBOOK_OR_PC,
            prefer3dSbs = true,
            nowMs = 0,
        )
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(DpVideoTiming.AURA_STEREO_3D_SBS_60, state.timing)
        assertEquals(ScalingMode.STEREO_3D_SBS_SPLIT, state.scalingMode)
        val scaling = state.scaling!!
        assertTrue(scaling.isStereo3d)
        assertEquals(PixelRect(0, 0, 1920, 1080), scaling.stereoLeftEye)
        assertEquals(PixelRect(1920, 0, 1920, 1080), scaling.stereoRightEye)
        assertEquals(CadenceLockKind.REPEATED, state.cadence!!.kind)
        assertEquals(2, state.cadence!!.displayFramesPerSourceFrame)
        assertNotNull(state.latencyBudget)
        assertTrue(state.withinLatencyBudget)
    }

    @Test
    fun hdcpStatusIgnoredWhileDisconnectedAndCanDropBackToLocked() {
        val ctrl = controller(debounce = 0, settle = 0)
        var state = ctrl.onHdcpStatus(required = true, authenticated = true, nowMs = 1)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)

        state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(pnp = "SNY"),
            hostHint = DpHostProfile.PS5,
            nowMs = 2,
        )
        state = ctrl.onHdcpStatus(required = true, authenticated = true, nowMs = 3)
        assertEquals(DpLinkStatus.HDCP_PROTECTED, state.status)

        state = ctrl.onHdcpStatus(required = false, authenticated = false, nowMs = 4)
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertFalse(state.hdcpRequired)
        assertFalse(state.hdcpAuthenticated)
    }

    @Test
    fun uhdHdcpRequiredWithoutAuthDropsLockedStream() {
        val ctrl = controller(debounce = 0, settle = 0)
        var state = ctrl.onHotPlugDetected(buildEdid(pnp = "SNY"), hostHint = DpHostProfile.PS5, nowMs = 0)
        assertEquals(DpLinkStatus.LOCKED, state.status)
        state = ctrl.onHdcpStatus(required = true, authenticated = false, nowMs = 5)
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertEquals("HDCP authentication failed", state.signalLostReason)
    }

    @Test
    fun setScalingModeUpdatesStreamingViewportAndIgnoresDisconnected() {
        val ctrl = controller(debounce = 0, settle = 0)
        var state = ctrl.setScalingMode(ScalingMode.FILL_CROP)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        assertNull(state.scaling)

        state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(pnp = "SNY"),
            hostHint = DpHostProfile.PS5,
            nowMs = 0,
        )
        assertEquals(ScalingMode.FIT_LETTERBOX, state.scalingMode)
        assertEquals(PixelRect(0, 60, 1920, 1080), state.scaling!!.dest)

        state = ctrl.setScalingMode(ScalingMode.FILL_CROP)
        assertEquals(ScalingMode.FILL_CROP, state.scalingMode)
        assertEquals(PixelRect(0, 0, 1920, 1200), state.scaling!!.dest)
        assertEquals(PixelRect(96, 0, 1728, 1080), state.scaling!!.sourceCrop)
        assertTrue(state.scaling!!.fillsPanel)
        assertTrue(state.withinLatencyBudget)

        state = ctrl.setScalingMode(ScalingMode.INTEGER_SHARP)
        assertEquals(ScalingMode.INTEGER_SHARP, state.scalingMode)
        assertEquals(1, state.scaling!!.integerScale)

        // Once signal is lost the viewport controls stop responding.
        ctrl.onSignalLost("lost", nowMs = 10)
        state = ctrl.setScalingMode(ScalingMode.ANAMORPHIC_21_9, nowMs = 11)
        assertEquals(ScalingMode.INTEGER_SHARP, state.scalingMode)
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
    }

    @Test
    fun retryHandshakeDoesNothingWithoutPriorPlugOrWhenNotSignalLost() {
        val ctrl = controller(debounce = 0, settle = 20, timeout = 500)
        assertEquals(DpLinkStatus.DISCONNECTED, ctrl.retryHandshake(10).status)

        ctrl.onHotPlugDetected(buildEdid(), hostHint = DpHostProfile.PS5, nowMs = 0)
        assertEquals(DpLinkStatus.HANDSHAKING, ctrl.state.value.status)
        // Not SIGNAL_LOST yet -> retry is a no-op.
        assertEquals(DpLinkStatus.HANDSHAKING, ctrl.retryHandshake(5).status)

        ctrl.tick(20)
        assertEquals(DpLinkStatus.LOCKED, ctrl.state.value.status)
        assertEquals(DpLinkStatus.LOCKED, ctrl.retryHandshake(30).status)
    }

    @Test
    fun signalLossPreservesTimingForDiagnosticsAndUnplugClearsIt() {
        val ctrl = controller(debounce = 0, settle = 0)
        var state = ctrl.onHotPlugDetected(buildEdid(pnp = "SNY"), hostHint = DpHostProfile.PS5, nowMs = 0)
        val timing = state.timing
        val host = state.host
        state = ctrl.onSignalLost("source sleep", nowMs = 15)
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertEquals(timing, state.timing)
        assertEquals(host, state.host)
        assertFalse(state.isStreaming)
        assertTrue(state.isConnected)

        state = ctrl.onUnplug(20)
        assertEquals(DpLinkStatus.DISCONNECTED, state.status)
        assertNull(state.timing)
        assertNull(state.host)
    }

    @Test
    fun linkTrainingFailureEndsInSignalLost() {
        val ctrl = controller(debounce = 0, settle = 100, timeout = 500)
        ctrl.onHotPlugDetected(buildEdid(), hostHint = DpHostProfile.PS5, nowMs = 0)
        assertEquals(DpLinkStatus.HANDSHAKING, ctrl.state.value.status)
        val state = ctrl.onLinkTrainingFailed("Lane 2 training failed", nowMs = 10)
        assertEquals(DpLinkStatus.SIGNAL_LOST, state.status)
        assertEquals("Lane 2 training failed", state.signalLostReason)
    }

    @Test
    fun hotPlugDuringLockedStreamRehandshakesAfterDebounce() {
        var now = 0L
        val ctrl = controller(debounce = 100, settle = 20, timeout = 500) { now }
        var state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(pnp = "SNY"),
            hostHint = DpHostProfile.PS5,
            nowMs = 0,
        )
        now = 120
        state = ctrl.tick(now)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        now = 140
        state = ctrl.tick(now)
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(DpVideoTiming.AURA_1080P_120, state.timing)

        // A new source is plugged in while the old stream is locked.
        now = 200
        state = ctrl.onHotPlugDetected(
            edidBytes = buildEdid(pnp = "NIN"),
            hostHint = DpHostProfile.NINTENDO_SWITCH,
            nowMs = now,
        )
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(200L, state.hotPlugPendingSinceMs)

        now = 300
        state = ctrl.tick(now)
        assertEquals(DpLinkStatus.HANDSHAKING, state.status)
        now = 320
        state = ctrl.tick(now)
        assertEquals(DpLinkStatus.LOCKED, state.status)
        assertEquals(DpHostProfile.NINTENDO_SWITCH, state.host)
        assertEquals(DpVideoTiming.AURA_1080P_60, state.timing)
        assertEquals("2:2 cadence lock", state.cadence!!.cadenceLabel)
    }

    @Test
    fun constructorRejectsInvalidTimingConfiguration() {
        assertThrows(IllegalArgumentException::class.java) {
            DpInCaptureScaler(hotPlugDebounceMs = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DpInCaptureScaler(handshakeSettleMs = 100, handshakeTimeoutMs = 50)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DpInCaptureScaler(targetPanelRefreshHz = 0)
        }
    }
}
