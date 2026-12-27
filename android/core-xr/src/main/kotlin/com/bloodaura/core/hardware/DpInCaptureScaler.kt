package com.bloodaura.core.hardware

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ───────────────────────────────────────────────────────────────────────────
// EDID 1.4 / CTA-861 parser
// ───────────────────────────────────────────────────────────────────────────

/** A single 18-byte Detailed Timing Descriptor decoded from an EDID block. */
data class EdidDetailedTiming(
    val pixelClockKhz: Int,
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val interlaced: Boolean,
    val prefersReducedBlanking: Boolean = false,
) {
    val pixelClockMhz: Double get() = pixelClockKhz / 1000.0
    val aspectRatio: Double get() = if (height > 0) width.toDouble() / height.toDouble() else 0.0
    val label: String get() = "${width}x${height}@${refreshHz}Hz"
}

/** Decoded EDID / CTA-861 sink description. */
data class EdidInfo(
    val manufacturerPnpId: String,
    val productCode: Int,
    val serialNumber: Long,
    val versionMajor: Int,
    val versionMinor: Int,
    val preferredTiming: EdidDetailedTiming?,
    val timings: List<EdidDetailedTiming>,
    val hdrStaticMetadata: Boolean,
    val hdrEotfFlags: Int,
    val hdrStaticMetadataDescriptorId: Int?,
    val audioFormatCodes: Set<Int>,
    val lpcmSupported: Boolean,
    val lpcmMaxChannels: Int,
    val lpcmSampleRatesKhz: Set<Int>,
    val surroundAudioSupported: Boolean,
    val hasCta861Extension: Boolean,
    val extensionCount: Int,
) {
    val supportsPq: Boolean get() = hdrStaticMetadata && (hdrEotfFlags and EOTF_PQ) != 0
    val supportsHlg: Boolean get() = hdrStaticMetadata && (hdrEotfFlags and EOTF_HLG) != 0
    val supportsHdr: Boolean
        get() = hdrStaticMetadata &&
            ((hdrEotfFlags and (EOTF_PQ or EOTF_HLG or EOTF_TRADITIONAL_GAMMA_HDR)) != 0)
    val supportsHdr10: Boolean
        get() = supportsPq && hdrStaticMetadataDescriptorId == 0
    val supportsDolbyVision: Boolean
        get() = false // Dolby Vision is carried in a vendor-specific block; not decoded here.

    companion object {
        const val EOTF_TRADITIONAL_GAMMA_SDR = 1 shl 0
        const val EOTF_TRADITIONAL_GAMMA_HDR = 1 shl 1
        const val EOTF_PQ = 1 shl 2
        const val EOTF_HLG = 1 shl 3
    }
}

/** Result of parsing an EDID blob; corrupt input is reported instead of thrown. */
sealed class EdidParseResult {
    data class Success(val edid: EdidInfo) : EdidParseResult()
    data class Failure(val reason: String) : EdidParseResult()
}

/**
 * Incremental EDID 1.4 / CTA-861 parser for the USB-C DP-In puck.
 *
 * Parses the 128-byte base block (manufacturer 5-bit PNP ID, product code,
 * serial number, preferred DTD) plus any CTA-861 extension blocks (HDR static
 * metadata and audio LPCM / surround capability flags).
 */
object EdidParser {
    const val BASE_BLOCK_SIZE: Int = 128
    private const val CTA_EXTENSION_TAG: Int = 0x02
    private const val AUDIO_DATA_BLOCK_TAG: Int = 1
    private const val EXTENDED_TAG: Int = 7
    private const val HDR_STATIC_METADATA_EXT_TAG: Int = 0x06

    private val HEADER = byteArrayOf(
        0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00,
    )

    private val LPCM_SAMPLE_RATES = intArrayOf(
        32000, 44100, 48000, 88200, 96000, 176400, 192000,
    )

    fun parse(bytes: ByteArray): EdidParseResult {
        if (bytes.size < BASE_BLOCK_SIZE) {
            return EdidParseResult.Failure("EDID block too short: ${bytes.size} bytes")
        }
        if (bytes.size % BASE_BLOCK_SIZE != 0) {
            return EdidParseResult.Failure("EDID length ${bytes.size} is not a multiple of 128")
        }
        for (i in HEADER.indices) {
            if (bytes[i] != HEADER[i]) {
                return EdidParseResult.Failure("Invalid EDID base block header")
            }
        }
        if (!isValidChecksum(bytes, 0)) {
            return EdidParseResult.Failure("Invalid EDID base block checksum")
        }

        val versionMajor = bytes[18].toInt() and 0xFF
        val versionMinor = bytes[19].toInt() and 0xFF
        if (versionMajor != 1 || versionMinor < 3) {
            return EdidParseResult.Failure("Unsupported EDID version $versionMajor.$versionMinor")
        }

        val pnpId = decodePnpId(bytes, 8)
            ?: return EdidParseResult.Failure("Invalid manufacturer PNP ID")

        val productCode = u16le(bytes, 10)
        val serialNumber = u32le(bytes, 12)
        val extensionCount = bytes[126].toInt() and 0xFF
        val declaredBlocks = 1 + extensionCount
        if (bytes.size < declaredBlocks * BASE_BLOCK_SIZE) {
            return EdidParseResult.Failure(
                "EDID declares $extensionCount extension block(s) but only ${bytes.size} bytes supplied",
            )
        }

        val baseTimings = ArrayList<EdidDetailedTiming>(4)
        for (slot in 0 until 4) {
            val offset = 54 + slot * 18
            parseDetailedTiming(bytes, offset)?.let { baseTimings.add(it) }
        }

        var hasCta = false
        var hdrBlock = false
        var hdrFlags = 0
        var hdrSmdId: Int? = null
        val audioFormats = LinkedHashSet<Int>()
        var lpcmSupported = false
        var lpcmChannels = 0
        val lpcmRates = LinkedHashSet<Int>()
        val allTimings = ArrayList(baseTimings)

        for (extIndex in 0 until extensionCount) {
            val blockOffset = (extIndex + 1) * BASE_BLOCK_SIZE
            if (!isValidChecksum(bytes, blockOffset)) {
                return EdidParseResult.Failure(
                    "Invalid EDID extension block ${extIndex + 1} checksum",
                )
            }
            val tag = bytes[blockOffset].toInt() and 0xFF
            if (tag == CTA_EXTENSION_TAG) {
                hasCta = true
                val error = parseCtaBlock(
                    bytes = bytes,
                    blockOffset = blockOffset,
                    timings = allTimings,
                    onAudio = { formatCode, channels, ratesMask ->
                        audioFormats.add(formatCode)
                        if (formatCode == 1) {
                            lpcmSupported = true
                            lpcmChannels = max(lpcmChannels, channels)
                            for (bit in LPCM_SAMPLE_RATES.indices) {
                                if ((ratesMask and (1 shl bit)) != 0) {
                                    lpcmRates.add(LPCM_SAMPLE_RATES[bit])
                                }
                            }
                        }
                    },
                    onHdr = { eotfFlags, smdId ->
                        hdrBlock = true
                        hdrFlags = eotfFlags
                        hdrSmdId = smdId
                    },
                )
                if (error != null) return EdidParseResult.Failure(error)
            }
        }

        val surround = lpcmChannels > 2 || audioFormats.any { it in SURROUND_FORMAT_CODES }

        return EdidParseResult.Success(
            EdidInfo(
                manufacturerPnpId = pnpId,
                productCode = productCode,
                serialNumber = serialNumber,
                versionMajor = versionMajor,
                versionMinor = versionMinor,
                preferredTiming = baseTimings.firstOrNull(),
                timings = allTimings,
                hdrStaticMetadata = hdrBlock,
                hdrEotfFlags = hdrFlags,
                hdrStaticMetadataDescriptorId = hdrSmdId,
                audioFormatCodes = audioFormats,
                lpcmSupported = lpcmSupported,
                lpcmMaxChannels = lpcmChannels,
                lpcmSampleRatesKhz = lpcmRates,
                surroundAudioSupported = surround,
                hasCta861Extension = hasCta,
                extensionCount = extensionCount,
            ),
        )
    }

    /** Decodes the compressed 5-bit ASCII 3-letter manufacturer PNP ID (big-endian). */
    fun decodePnpId(bytes: ByteArray, offset: Int = 8): String? {
        if (offset < 0 || offset + 2 > bytes.size) return null
        val raw = ((bytes[offset].toInt() and 0xFF) shl 8) or
            (bytes[offset + 1].toInt() and 0xFF)
        if ((raw and 0x8000) != 0) return null
        val a = (raw shr 10) and 0x1F
        val b = (raw shr 5) and 0x1F
        val c = raw and 0x1F
        if (a !in 1..26 || b !in 1..26 || c !in 1..26) return null
        return buildString(3) {
            append(('A'.code + a - 1).toChar())
            append(('A'.code + b - 1).toChar())
            append(('A'.code + c - 1).toChar())
        }
    }

    /** True when the 128-byte block starting at [offset] sums to 0 mod 256. */
    fun isValidChecksum(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + BASE_BLOCK_SIZE > bytes.size) return false
        var sum = 0
        for (i in offset until offset + BASE_BLOCK_SIZE) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        return sum == 0
    }

    private fun parseCtaBlock(
        bytes: ByteArray,
        blockOffset: Int,
        timings: MutableList<EdidDetailedTiming>,
        onAudio: (formatCode: Int, channels: Int, ratesMask: Int) -> Unit,
        onHdr: (eotfFlags: Int, smdId: Int?) -> Unit,
    ): String? {
        val revision = bytes[blockOffset + 1].toInt() and 0xFF
        if (revision == 0) return "Invalid CTA-861 extension revision 0"
        val dtdOffset = bytes[blockOffset + 2].toInt() and 0xFF
        val dataEnd: Int
        if (dtdOffset == 0) {
            dataEnd = 127
        } else {
            if (dtdOffset < 4 || dtdOffset > 127) {
                return "Invalid CTA-861 DTD offset $dtdOffset"
            }
            dataEnd = dtdOffset
        }

        var cursor = 4
        while (cursor < dataEnd) {
            val header = bytes[blockOffset + cursor].toInt() and 0xFF
            val tag = (header shr 5) and 0x07
            val length = header and 0x1F
            val payloadStart = cursor + 1
            if (payloadStart + length > dataEnd) {
                return "Malformed CTA-861 data block length at offset $cursor"
            }
            when (tag) {
                AUDIO_DATA_BLOCK_TAG -> {
                    var i = payloadStart
                    val end = payloadStart + length
                    while (i + 3 <= end) {
                        val b0 = bytes[blockOffset + i].toInt() and 0xFF
                        val formatCode = (b0 shr 3) and 0x0F
                        val channels = (b0 and 0x07) + 1
                        val ratesMask = bytes[blockOffset + i + 1].toInt() and 0xFF
                        onAudio(formatCode, channels, ratesMask)
                        i += 3
                    }
                }
                EXTENDED_TAG -> {
                    if (length >= 1) {
                        val extTag = bytes[blockOffset + payloadStart].toInt() and 0xFF
                        if (extTag == HDR_STATIC_METADATA_EXT_TAG && length >= 3) {
                            val flags = bytes[blockOffset + payloadStart + 1].toInt() and 0xFF
                            val smdId = bytes[blockOffset + payloadStart + 2].toInt() and 0xFF
                            onHdr(flags, smdId)
                        }
                    }
                }
                else -> Unit
            }
            cursor = payloadStart + length
        }

        if (dtdOffset in 4..126) {
            var p = dtdOffset
            while (p + 18 <= 127) {
                parseDetailedTiming(bytes, blockOffset + p)?.let { timings.add(it) }
                p += 18
            }
        }
        return null
    }

    internal fun parseDetailedTiming(bytes: ByteArray, offset: Int): EdidDetailedTiming? {
        if (offset < 0 || offset + 18 > bytes.size) return null
        val clockRaw = (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        if (clockRaw == 0) return null // monitor descriptor, not a DTD

        val hActive = (bytes[offset + 2].toInt() and 0xFF) or
            ((bytes[offset + 4].toInt() and 0xF0) shl 4)
        val hBlank = (bytes[offset + 3].toInt() and 0xFF) or
            ((bytes[offset + 4].toInt() and 0x0F) shl 8)
        val vActive = (bytes[offset + 5].toInt() and 0xFF) or
            ((bytes[offset + 7].toInt() and 0xF0) shl 4)
        val vBlank = (bytes[offset + 6].toInt() and 0xFF) or
            ((bytes[offset + 7].toInt() and 0x0F) shl 8)
        val hTotal = hActive + hBlank
        val vTotal = vActive + vBlank
        if (hActive <= 0 || vActive <= 0 || hTotal <= 0 || vTotal <= 0) return null
        if (hActive > 16384 || vActive > 16384) return null

        val pixelClockKhz = clockRaw * 10
        val refreshExact = pixelClockKhz * 1000.0 / (hTotal.toDouble() * vTotal.toDouble())
        if (!refreshExact.isFinite() || refreshExact < 1.0) return null
        val flags = bytes[offset + 17].toInt() and 0xFF
        return EdidDetailedTiming(
            pixelClockKhz = pixelClockKhz,
            width = hActive,
            height = vActive,
            refreshHz = refreshExact.roundToInt().coerceAtLeast(1),
            interlaced = (flags and 0x80) != 0,
            prefersReducedBlanking = (flags and 0x18) == 0x10,
        )
    }

    internal fun u16le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private val SURROUND_FORMAT_CODES = setOf(
        2, // AC-3
        7, // DTS
        9, // DSD
        10, // E-AC-3
        11, // DTS-HD
        12, // MAT (Dolby TrueHD / Atmos)
    )
}

// ───────────────────────────────────────────────────────────────────────────
// DP Alt Mode link math & negotiator
// ───────────────────────────────────────────────────────────────────────────

enum class DpLinkRate(val gbpsPerLane: Double, val label: String) {
    RBR(1.62, "RBR"),
    HBR(2.70, "HBR"),
    HBR2(5.40, "HBR2"),
    HBR3(8.10, "HBR3"),
}

enum class DpLaneCount(val lanes: Int) {
    ONE(1),
    TWO(2),
    FOUR(4),
}

/** A trained DisplayPort link configuration. */
data class DpLinkConfig(
    val laneCount: DpLaneCount,
    val linkRate: DpLinkRate,
) {
    /** Effective payload bandwidth after 8b/10b encoding. */
    val effectiveBandwidthGbps: Double
        get() = DpLinkBudget.effectiveBandwidthGbps(laneCount.lanes, linkRate.gbpsPerLane)
}

/** Capabilities advertised by the USB-C DP Alt Mode controller / cable. */
data class DpLinkCapabilities(
    val maxLaneCount: DpLaneCount = DpLaneCount.FOUR,
    val maxRate: DpLinkRate = DpLinkRate.HBR3,
    val dscSupported: Boolean = true,
) {
    val bestConfig: DpLinkConfig get() = DpLinkConfig(maxLaneCount, maxRate)
    val effectiveBandwidthGbps: Double get() = bestConfig.effectiveBandwidthGbps

    companion object {
        val DP14_FOUR_LANE_HBR3 = DpLinkCapabilities(DpLaneCount.FOUR, DpLinkRate.HBR3, true)
        val DP14_TWO_LANE_HBR3 = DpLinkCapabilities(DpLaneCount.TWO, DpLinkRate.HBR3, true)
        val DP14_FOUR_LANE_HBR2 = DpLinkCapabilities(DpLaneCount.FOUR, DpLinkRate.HBR2, false)
        val DP14_TWO_LANE_HBR2 = DpLinkCapabilities(DpLaneCount.TWO, DpLinkRate.HBR2, false)
        val DP14_TWO_LANE_HBR = DpLinkCapabilities(DpLaneCount.TWO, DpLinkRate.HBR, false)
        val DEPRECATED_ONE_LANE_RBR = DpLinkCapabilities(DpLaneCount.ONE, DpLinkRate.RBR, false)
    }
}

object DpLinkBudget {
    const val ENCODING_EFFICIENCY: Double = 0.8 // 8b/10b
    const val HBR3_PER_LANE_RAW_GBPS: Double = 8.1
    const val TWO_LANE_HBR3_GBPS: Double = 12.96
    const val FOUR_LANE_HBR3_GBPS: Double = 25.92
    const val BPP_SDR_RGB: Double = 24.0
    const val BPP_HDR_10BIT: Double = 30.0
    const val BPP_DSC: Double = 8.0

    fun effectiveBandwidthGbps(lanes: Int, rateGbpsPerLane: Double): Double {
        require(lanes > 0) { "lanes must be positive" }
        require(rateGbpsPerLane > 0.0) { "rate must be positive" }
        return lanes * rateGbpsPerLane * ENCODING_EFFICIENCY
    }

    fun requiredBandwidthGbps(pixelClockMhz: Double, bitsPerPixel: Double): Double {
        require(pixelClockMhz > 0.0) { "pixelClockMhz must be positive" }
        require(bitsPerPixel > 0.0) { "bitsPerPixel must be positive" }
        return pixelClockMhz * bitsPerPixel / 1000.0
    }

    fun bitsPerPixel(hdr: Boolean, dsc: Boolean): Double = when {
        dsc -> BPP_DSC
        hdr -> BPP_HDR_10BIT
        else -> BPP_SDR_RGB
    }
}

/** A video mode negotiated on the DP-In link. */
data class DpVideoTiming(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val pixelClockMhz: Double = dpPixelClockMhz(width, height, refreshHz),
) {
    init {
        require(width > 0 && height > 0) { "Video timing dimensions must be positive" }
        require(refreshHz > 0) { "Refresh rate must be positive" }
        require(pixelClockMhz.isFinite() && pixelClockMhz > 0.0) {
            "Pixel clock must be positive"
        }
    }

    val aspectRatio: Double get() = width.toDouble() / height.toDouble()
    val pixelCount: Long get() = width.toLong() * height.toLong()
    val label: String get() = "${width}x${height}@${refreshHz}Hz"

    companion object {
        val AURA_NATIVE_1200P_120 = DpVideoTiming(1920, 1200, 120)
        val AURA_1080P_120 = DpVideoTiming(1920, 1080, 120)
        val AURA_1200P_60 = DpVideoTiming(1920, 1200, 60)
        val AURA_1080P_60 = DpVideoTiming(1920, 1080, 60)
        val AURA_720P_60 = DpVideoTiming(1280, 720, 60)
        val AURA_STEREO_3D_SBS_60 = DpVideoTiming(3840, 1080, 60)
        val UHD_4K_60 = DpVideoTiming(3840, 2160, 60)
        val UHD_4K_120 = DpVideoTiming(3840, 2160, 120)
    }
}

/** Common CTA/CVT pixel clocks keyed by active resolution at 60 Hz. */
private val BASE_PIXEL_CLOCK_MHZ_60: Map<Pair<Int, Int>, Double> = mapOf(
    (640 to 480) to 25.2,
    (1024 to 768) to 65.0,
    (1280 to 720) to 74.25,
    (1280 to 800) to 71.1,
    (1280 to 1024) to 108.0,
    (1920 to 1080) to 148.5,
    (1920 to 1200) to 154.0,
    (2560 to 1080) to 198.0,
    (2560 to 1440) to 241.5,
    (2560 to 1600) to 268.5,
    (3440 to 1440) to 319.75,
    (3840 to 1080) to 297.0,
    (3840 to 2160) to 594.0,
)

private fun dpPixelClockMhz(width: Int, height: Int, refreshHz: Int): Double {
    val base = BASE_PIXEL_CLOCK_MHZ_60[width to height]
    if (base != null) return base * refreshHz / 60.0
    // CTA-style blanking fallback: hBlank ~14.6 %, vBlank ~4.17 %.
    val hTotal = width + max(160.0, width * 0.1458)
    val vTotal = height + max(24.0, height * 0.04167)
    return hTotal * vTotal * refreshHz / 1_000_000.0
}

enum class DpHostKind(val label: String) {
    STEAM_DECK("Steam Deck"),
    PS5("PlayStation 5"),
    XBOX_SERIES_X("Xbox Series X"),
    NINTENDO_SWITCH_2("Nintendo Switch 2"),
    NINTENDO_SWITCH("Nintendo Switch"),
    ROG_ALLY("ROG Ally"),
    MACBOOK_OR_PC("MacBook / PC"),
    UNKNOWN("USB-C Source"),
}

/** Capability envelope of a host device attached to the puck's DP-In port. */
data class DpHostProfile(
    val kind: DpHostKind,
    val displayName: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxRefreshHz: Int,
    val hdrCapable: Boolean,
    val dscCapable: Boolean,
    val supports16x10: Boolean = false,
    val supports3dSbs: Boolean = false,
) {
    fun supports(timing: DpVideoTiming): Boolean {
        if (timing.width > maxWidth || timing.height > maxHeight) return false
        if (timing.refreshHz > maxRefreshHz) return false
        val is16x10 = abs(timing.aspectRatio - 16.0 / 10.0) < 0.02
        if (is16x10 && !supports16x10) return false
        val isSbs = timing.width == 3840 && timing.height == 1080
        if (isSbs && !supports3dSbs) return false
        return true
    }

    companion object {
        val STEAM_DECK = DpHostProfile(
            kind = DpHostKind.STEAM_DECK,
            displayName = "Steam Deck",
            maxWidth = 3840,
            maxHeight = 2160,
            maxRefreshHz = 120,
            hdrCapable = true,
            dscCapable = true,
            supports16x10 = true,
            supports3dSbs = true,
        )
        val PS5 = DpHostProfile(
            kind = DpHostKind.PS5,
            displayName = "PlayStation 5",
            maxWidth = 3840,
            maxHeight = 2160,
            maxRefreshHz = 120,
            hdrCapable = true,
            dscCapable = false,
            supports16x10 = false,
            supports3dSbs = false,
        )
        val XBOX_SERIES_X = DpHostProfile(
            kind = DpHostKind.XBOX_SERIES_X,
            displayName = "Xbox Series X",
            maxWidth = 3840,
            maxHeight = 2160,
            maxRefreshHz = 120,
            hdrCapable = true,
            dscCapable = false,
            supports16x10 = false,
            supports3dSbs = false,
        )
        val NINTENDO_SWITCH_2 = DpHostProfile(
            kind = DpHostKind.NINTENDO_SWITCH_2,
            displayName = "Nintendo Switch 2",
            maxWidth = 3840,
            maxHeight = 2160,
            maxRefreshHz = 120,
            hdrCapable = true,
            dscCapable = false,
            supports16x10 = false,
            supports3dSbs = false,
        )
        val NINTENDO_SWITCH = DpHostProfile(
            kind = DpHostKind.NINTENDO_SWITCH,
            displayName = "Nintendo Switch",
            maxWidth = 1920,
            maxHeight = 1080,
            maxRefreshHz = 60,
            hdrCapable = false,
            dscCapable = false,
            supports16x10 = false,
            supports3dSbs = false,
        )
        val ROG_ALLY = DpHostProfile(
            kind = DpHostKind.ROG_ALLY,
            displayName = "ROG Ally",
            maxWidth = 3840,
            maxHeight = 2160,
            maxRefreshHz = 120,
            hdrCapable = true,
            dscCapable = true,
            supports16x10 = false,
            supports3dSbs = true,
        )
        val MACBOOK_OR_PC = DpHostProfile(
            kind = DpHostKind.MACBOOK_OR_PC,
            displayName = "MacBook / PC",
            maxWidth = 3840,
            maxHeight = 2160,
            maxRefreshHz = 120,
            hdrCapable = true,
            dscCapable = true,
            supports16x10 = true,
            supports3dSbs = true,
        )
        val UNKNOWN = DpHostProfile(
            kind = DpHostKind.UNKNOWN,
            displayName = "USB-C Source",
            maxWidth = 1920,
            maxHeight = 1080,
            maxRefreshHz = 60,
            hdrCapable = false,
            dscCapable = false,
            supports16x10 = false,
            supports3dSbs = false,
        )

        val ALL_PRESETS: List<DpHostProfile> = listOf(
            STEAM_DECK, PS5, XBOX_SERIES_X, NINTENDO_SWITCH_2,
            NINTENDO_SWITCH, ROG_ALLY, MACBOOK_OR_PC, UNKNOWN,
        )

        /** Detects the host family from the EDID manufacturer PNP ID. */
        fun detect(edid: EdidInfo): DpHostProfile = fromPnpId(edid.manufacturerPnpId)

        fun fromPnpId(pnpId: String?): DpHostProfile = when (pnpId?.trim()?.uppercase()) {
            "VLV" -> STEAM_DECK
            "SNY" -> PS5
            "MSF", "XBO" -> XBOX_SERIES_X
            "NIN" -> NINTENDO_SWITCH
            "AUS", "ASU" -> ROG_ALLY
            "APP" -> MACBOOK_OR_PC
            else -> UNKNOWN
        }
    }
}

/** Bandwidth accounting for one timing/quality combination on a link. */
data class DpBandwidthPlan(
    val timing: DpVideoTiming,
    val hdr: Boolean,
    val link: DpLinkConfig,
    val dscEnabled: Boolean,
    val requiredBandwidthGbps: Double,
    val effectiveBandwidthGbps: Double,
) {
    val fits: Boolean get() = requiredBandwidthGbps <= effectiveBandwidthGbps + 1e-9
    val utilization: Double
        get() = if (effectiveBandwidthGbps > 0.0) requiredBandwidthGbps / effectiveBandwidthGbps else Double.POSITIVE_INFINITY
    val headroomGbps: Double get() = effectiveBandwidthGbps - requiredBandwidthGbps

}

/** Fully negotiated DP-In stream ready for capture and scaling. */
data class DpNegotiatedStream(
    val host: DpHostProfile,
    val timing: DpVideoTiming,
    val hdr: Boolean,
    val link: DpLinkConfig,
    val dscEnabled: Boolean,
    val requiredBandwidthGbps: Double,
    val effectiveBandwidthGbps: Double,
    val utilization: Double,
    val scalingMode: ScalingMode,
    val stereo3d: Boolean,
    val fallbackReason: String? = null,
)

sealed class DpNegotiationResult {
    data class Success(val stream: DpNegotiatedStream) : DpNegotiationResult()
    data class Failure(val reason: String) : DpNegotiationResult()
}

/**
 * Chooses the best stream timing between a host and Aura's micro-OLED panels,
 * falling back through HDR -> DSC -> SDR -> lower resolution as needed.
 */
class DpLinkNegotiator {

    /** Explicit plan for a single timing/quality choice (no fallback). */
    fun plan(
        timing: DpVideoTiming,
        hdr: Boolean,
        link: DpLinkCapabilities,
        dscEnabled: Boolean = false,
    ): DpBandwidthPlan {
        val config = link.bestConfig
        val bpp = DpLinkBudget.bitsPerPixel(hdr = hdr, dsc = dscEnabled)
        val required = DpLinkBudget.requiredBandwidthGbps(timing.pixelClockMhz, bpp)
        return DpBandwidthPlan(
            timing = timing,
            hdr = hdr,
            link = config,
            dscEnabled = dscEnabled,
            requiredBandwidthGbps = required,
            effectiveBandwidthGbps = config.effectiveBandwidthGbps,
        )
    }

    /** Picks no-DSC when it fits, otherwise enables DSC if allowed; null if nothing fits. */
    fun bestPlan(
        timing: DpVideoTiming,
        hdr: Boolean,
        link: DpLinkCapabilities,
        hostDscCapable: Boolean,
    ): DpBandwidthPlan? {
        val uncompressed = plan(timing, hdr, link, dscEnabled = false)
        if (uncompressed.fits) return uncompressed
        if (link.dscSupported && hostDscCapable) {
            val compressed = plan(timing, hdr, link, dscEnabled = true)
            if (compressed.fits) return compressed
        }
        return null
    }

    fun negotiate(
        host: DpHostProfile,
        link: DpLinkCapabilities = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
        edid: EdidInfo? = null,
        preferHdr: Boolean = true,
        prefer3dSbs: Boolean = false,
    ): DpNegotiationResult {
        val hdrAllowed = preferHdr &&
            host.hdrCapable &&
            (edid == null || edid.supportsHdr)

        val candidates = ArrayList<DpVideoTiming>(6)
        if (prefer3dSbs && host.supports3dSbs) {
            candidates.add(DpVideoTiming.AURA_STEREO_3D_SBS_60)
        }
        candidates.add(DpVideoTiming.AURA_NATIVE_1200P_120)
        candidates.add(DpVideoTiming.AURA_1080P_120)
        candidates.add(DpVideoTiming.AURA_1200P_60)
        candidates.add(DpVideoTiming.AURA_1080P_60)
        candidates.add(DpVideoTiming.AURA_720P_60)

        var sawHdrDowngrade = false
        for (timing in candidates) {
            if (!host.supports(timing)) continue
            val stereo3d = prefer3dSbs &&
                timing.width == 3840 && timing.height == 1080 &&
                host.supports3dSbs
            val qualityOptions = if (hdrAllowed) listOf(true, false) else listOf(false)
            for (hdr in qualityOptions) {
                val bandwidthPlan = bestPlan(timing, hdr, link, host.dscCapable)
                if (bandwidthPlan == null) {
                    if (hdr) sawHdrDowngrade = true
                    continue
                }
                val fallbackReason = when {
                    bandwidthPlan.dscEnabled && hdr -> "DSC enabled to fit ${timing.label} HDR"
                    bandwidthPlan.dscEnabled -> "DSC enabled to fit ${timing.label}"
                    preferHdr && host.hdrCapable && hdrAllowed && !hdr && sawHdrDowngrade ->
                        "HDR downgraded to SDR for link budget"
                    else -> null
                }
                return DpNegotiationResult.Success(
                    DpNegotiatedStream(
                        host = host,
                        timing = timing,
                        hdr = hdr,
                        link = bandwidthPlan.link,
                        dscEnabled = bandwidthPlan.dscEnabled,
                        requiredBandwidthGbps = bandwidthPlan.requiredBandwidthGbps,
                        effectiveBandwidthGbps = bandwidthPlan.effectiveBandwidthGbps,
                        utilization = bandwidthPlan.utilization,
                        scalingMode = if (stereo3d) {
                            ScalingMode.STEREO_3D_SBS_SPLIT
                        } else {
                            ScalingMode.FIT_LETTERBOX
                        },
                        stereo3d = stereo3d,
                        fallbackReason = fallbackReason,
                    ),
                )
            }
        }
        return DpNegotiationResult.Failure(
            "No Aura-supported timing fits ${link.bestConfig.laneCount.lanes}-lane " +
                "${link.bestConfig.linkRate.label} (${"%.2f".format(link.effectiveBandwidthGbps)} Gbps) " +
                "for ${host.displayName}",
        )
    }
}

// ───────────────────────────────────────────────────────────────────────────
// Low-latency scaling & aspect fit solver
// ───────────────────────────────────────────────────────────────────────────

enum class ScalingMode(val label: String) {
    FIT_LETTERBOX("Fit (Letterbox)"),
    FILL_CROP("Fill (Crop)"),
    INTEGER_SHARP("Integer Sharp"),
    ANAMORPHIC_21_9("Anamorphic 21:9"),
    STEREO_3D_SBS_SPLIT("Stereo 3D SBS Split"),
}

/** Integer pixel rectangle with top-left origin. */
data class PixelRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
    val area: Long get() = width.toLong() * height.toLong()
}

/** Complete viewport transform produced by [LowLatencyScaler]. */
data class ScalingSolution(
    val mode: ScalingMode,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    /** Destination rectangle on Aura's per-eye panel. For SBS this is the per-eye rect. */
    val dest: PixelRect,
    /** Source region sampled (smaller than source for FILL_CROP / SBS eyes). */
    val sourceCrop: PixelRect,
    val scaleX: Double,
    val scaleY: Double,
    val integerScale: Int?,
    val letterboxTop: Int,
    val letterboxBottom: Int,
    val pillarboxLeft: Int,
    val pillarboxRight: Int,
    val stereoLeftEye: PixelRect? = null,
    val stereoRightEye: PixelRect? = null,
    val stereoDestLeftEye: PixelRect? = null,
    val stereoDestRightEye: PixelRect? = null,
) {
    val isStereo3d: Boolean get() = mode == ScalingMode.STEREO_3D_SBS_SPLIT
    val fillsPanel: Boolean
        get() = dest.left == 0 && dest.top == 0 &&
            dest.width == targetWidth && dest.height == targetHeight
    val aspectDeviationPercent: Double
        get() = if (scaleY != 0.0) abs(scaleX - scaleY) / scaleY * 100.0 else 0.0
}

/** Glass-to-photon latency decomposition for the DP-In pipeline. */
data class LatencyPipelineBudget(
    val captureMs: Double,
    val colorConvertMs: Double,
    val x1sWarpMs: Double,
) {
    init {
        require(captureMs.isFinite() && captureMs >= 0.0) { "captureMs must be >= 0" }
        require(colorConvertMs.isFinite() && colorConvertMs >= 0.0) { "colorConvertMs must be >= 0" }
        require(x1sWarpMs.isFinite() && x1sWarpMs >= 0.0) { "x1sWarpMs must be >= 0" }
    }

    val totalMs: Double get() = captureMs + colorConvertMs + x1sWarpMs
    val headroomMs: Double get() = GLASS_TO_PHOTON_BUDGET_MS - totalMs
    fun withinBudget(limitMs: Double = GLASS_TO_PHOTON_BUDGET_MS): Boolean =
        totalMs <= limitMs + 1e-9

    companion object {
        const val GLASS_TO_PHOTON_BUDGET_MS: Double = 5.5
        const val DEFAULT_CAPTURE_MS: Double = 1.22
        const val DEFAULT_COLOR_CONVERT_SDR_MS: Double = 0.45
        const val DEFAULT_COLOR_CONVERT_HDR_MS: Double = 0.75
        const val DEFAULT_X1S_WARP_MS: Double = 3.0
        const val DSC_DECODE_MS: Double = 0.15

        val DEFAULT: LatencyPipelineBudget = LatencyPipelineBudget(
            captureMs = DEFAULT_CAPTURE_MS,
            colorConvertMs = DEFAULT_COLOR_CONVERT_SDR_MS,
            x1sWarpMs = DEFAULT_X1S_WARP_MS,
        )
    }
}

/**
 * Computes exact viewport fits for Aura's 1920x1200 per-eye panel and the
 * sub-millisecond capture / color-convert / X1S warp latency budget.
 */
class LowLatencyScaler(
    private val targetWidth: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_W,
    private val targetHeight: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_H,
    private val x1sWarpMs: Double = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS.toDouble(),
) {
    init {
        require(targetWidth > 0 && targetHeight > 0) { "Target panel size must be positive" }
        require(x1sWarpMs.isFinite() && x1sWarpMs >= 0.0) { "X1S warp latency must be >= 0" }
    }

    fun solve(timing: DpVideoTiming, mode: ScalingMode): ScalingSolution =
        solve(timing.width, timing.height, mode)

    fun solve(sourceWidth: Int, sourceHeight: Int, mode: ScalingMode): ScalingSolution {
        require(sourceWidth > 0 && sourceHeight > 0) {
            "Source dimensions must be positive: ${sourceWidth}x$sourceHeight"
        }
        return when (mode) {
            ScalingMode.FIT_LETTERBOX -> solveFit(sourceWidth, sourceHeight, mode)
            ScalingMode.FILL_CROP -> solveFillCrop(sourceWidth, sourceHeight)
            ScalingMode.INTEGER_SHARP -> solveIntegerSharp(sourceWidth, sourceHeight)
            ScalingMode.ANAMORPHIC_21_9 -> solveAnamorphic(sourceWidth, sourceHeight)
            ScalingMode.STEREO_3D_SBS_SPLIT -> solveStereoSbs(sourceWidth, sourceHeight)
        }
    }

    private fun solveFit(sourceWidth: Int, sourceHeight: Int, mode: ScalingMode): ScalingSolution {
        val scale = min(
            targetWidth.toDouble() / sourceWidth,
            targetHeight.toDouble() / sourceHeight,
        )
        val destW = (sourceWidth * scale).roundToInt().coerceIn(1, targetWidth)
        val destH = (sourceHeight * scale).roundToInt().coerceIn(1, targetHeight)
        val x = (targetWidth - destW) / 2
        val y = (targetHeight - destH) / 2
        return ScalingSolution(
            mode = mode,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            dest = PixelRect(x, y, destW, destH),
            sourceCrop = PixelRect(0, 0, sourceWidth, sourceHeight),
            scaleX = destW.toDouble() / sourceWidth,
            scaleY = destH.toDouble() / sourceHeight,
            integerScale = null,
            letterboxTop = y,
            letterboxBottom = targetHeight - y - destH,
            pillarboxLeft = x,
            pillarboxRight = targetWidth - x - destW,
        )
    }

    private fun solveFillCrop(sourceWidth: Int, sourceHeight: Int): ScalingSolution {
        val scale = max(
            targetWidth.toDouble() / sourceWidth,
            targetHeight.toDouble() / sourceHeight,
        )
        val cropW = (targetWidth / scale).roundToInt().coerceIn(1, sourceWidth)
        val cropH = (targetHeight / scale).roundToInt().coerceIn(1, sourceHeight)
        val cropX = (sourceWidth - cropW) / 2
        val cropY = (sourceHeight - cropH) / 2
        return ScalingSolution(
            mode = ScalingMode.FILL_CROP,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            dest = PixelRect(0, 0, targetWidth, targetHeight),
            sourceCrop = PixelRect(cropX, cropY, cropW, cropH),
            scaleX = targetWidth.toDouble() / cropW,
            scaleY = targetHeight.toDouble() / cropH,
            integerScale = null,
            letterboxTop = 0,
            letterboxBottom = 0,
            pillarboxLeft = 0,
            pillarboxRight = 0,
        )
    }

    private fun solveIntegerSharp(sourceWidth: Int, sourceHeight: Int): ScalingSolution {
        val rawScale = min(
            targetWidth.toDouble() / sourceWidth,
            targetHeight.toDouble() / sourceHeight,
        )
        val factor = floor(rawScale).toInt()
        val scale = if (factor >= 1) factor.toDouble() else rawScale
        val destW = (sourceWidth * scale).roundToInt().coerceIn(1, targetWidth)
        val destH = (sourceHeight * scale).roundToInt().coerceIn(1, targetHeight)
        val x = (targetWidth - destW) / 2
        val y = (targetHeight - destH) / 2
        return ScalingSolution(
            mode = ScalingMode.INTEGER_SHARP,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            dest = PixelRect(x, y, destW, destH),
            sourceCrop = PixelRect(0, 0, sourceWidth, sourceHeight),
            scaleX = destW.toDouble() / sourceWidth,
            scaleY = destH.toDouble() / sourceHeight,
            integerScale = if (factor >= 1) factor else null,
            letterboxTop = y,
            letterboxBottom = targetHeight - y - destH,
            pillarboxLeft = x,
            pillarboxRight = targetWidth - x - destW,
        )
    }

    private fun solveAnamorphic(sourceWidth: Int, sourceHeight: Int): ScalingSolution {
        val bandHeight = (targetWidth * 9.0 / 21.0).roundToInt().coerceIn(1, targetHeight)
        val scale = min(
            targetWidth.toDouble() / sourceWidth,
            bandHeight.toDouble() / sourceHeight,
        )
        val destW = (sourceWidth * scale).roundToInt().coerceIn(1, targetWidth)
        val destH = (sourceHeight * scale).roundToInt().coerceIn(1, bandHeight)
        val x = (targetWidth - destW) / 2
        val y = (targetHeight - destH) / 2
        return ScalingSolution(
            mode = ScalingMode.ANAMORPHIC_21_9,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            dest = PixelRect(x, y, destW, destH),
            sourceCrop = PixelRect(0, 0, sourceWidth, sourceHeight),
            scaleX = destW.toDouble() / sourceWidth,
            scaleY = destH.toDouble() / sourceHeight,
            integerScale = null,
            letterboxTop = y,
            letterboxBottom = targetHeight - y - destH,
            pillarboxLeft = x,
            pillarboxRight = targetWidth - x - destW,
        )
    }

    private fun solveStereoSbs(sourceWidth: Int, sourceHeight: Int): ScalingSolution {
        require(sourceWidth >= 2) { "SBS 3D source must be at least 2 pixels wide" }
        val halfWidth = sourceWidth / 2
        val rightWidth = sourceWidth - halfWidth
        val scale = min(
            targetWidth.toDouble() / halfWidth,
            targetHeight.toDouble() / sourceHeight,
        )
        val destW = (halfWidth * scale).roundToInt().coerceIn(1, targetWidth)
        val destH = (sourceHeight * scale).roundToInt().coerceIn(1, targetHeight)
        val x = (targetWidth - destW) / 2
        val y = (targetHeight - destH) / 2
        val eyeDest = PixelRect(x, y, destW, destH)
        val leftEye = PixelRect(0, 0, halfWidth, sourceHeight)
        val rightEye = PixelRect(halfWidth, 0, rightWidth, sourceHeight)
        val exactFactor = floor(scale).toInt().takeIf { it >= 1 && abs(scale - it) < 1e-9 }
        return ScalingSolution(
            mode = ScalingMode.STEREO_3D_SBS_SPLIT,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            dest = eyeDest,
            sourceCrop = leftEye,
            scaleX = destW.toDouble() / halfWidth,
            scaleY = destH.toDouble() / sourceHeight,
            integerScale = exactFactor,
            letterboxTop = y,
            letterboxBottom = targetHeight - y - destH,
            pillarboxLeft = x,
            pillarboxRight = targetWidth - x - destW,
            stereoLeftEye = leftEye,
            stereoRightEye = rightEye,
            stereoDestLeftEye = eyeDest,
            stereoDestRightEye = eyeDest,
        )
    }

    fun budgetFor(
        sourceWidth: Int,
        sourceHeight: Int,
        hdr: Boolean,
        dscEnabled: Boolean,
        mode: ScalingMode = ScalingMode.FIT_LETTERBOX,
    ): LatencyPipelineBudget {
        require(sourceWidth > 0 && sourceHeight > 0) { "Source dimensions must be positive" }
        val pixels = sourceWidth.toDouble() * sourceHeight
        val pixelFactor = min(2.0, pixels / (1920.0 * 1080.0))
        val modeOverhead = when (mode) {
            ScalingMode.STEREO_3D_SBS_SPLIT -> 0.05
            ScalingMode.ANAMORPHIC_21_9 -> 0.03
            else -> 0.0
        }
        val captureMs = 1.0 +
            0.22 * pixelFactor +
            (if (dscEnabled) LatencyPipelineBudget.DSC_DECODE_MS else 0.0) +
            modeOverhead
        val colorMs = if (hdr) {
            LatencyPipelineBudget.DEFAULT_COLOR_CONVERT_HDR_MS
        } else {
            LatencyPipelineBudget.DEFAULT_COLOR_CONVERT_SDR_MS
        }
        return LatencyPipelineBudget(
            captureMs = captureMs,
            colorConvertMs = colorMs,
            x1sWarpMs = x1sWarpMs,
        )
    }

    fun budgetFor(
        timing: DpVideoTiming,
        hdr: Boolean,
        dscEnabled: Boolean,
        mode: ScalingMode = ScalingMode.FIT_LETTERBOX,
    ): LatencyPipelineBudget = budgetFor(timing.width, timing.height, hdr, dscEnabled, mode)
}

// ───────────────────────────────────────────────────────────────────────────
// VRR / frame-rate cadence solver
// ───────────────────────────────────────────────────────────────────────────

enum class CadenceLockKind {
    NATIVE,
    REPEATED,
    FRACTIONAL_VRR,
}

/**
 * Frame cadence mapping a source refresh onto Aura's panel refresh.
 *
 * 60 Hz inside a 120 Hz panel yields an exact 2:2 cadence lock (each source
 * frame scanned twice); 100 Hz inside 120 Hz requires VRR / 6:5 pulldown.
 */
data class CadenceLock(
    val sourceRefreshHz: Int,
    val panelRefreshHz: Int,
    val effectivePanelRefreshHz: Int,
    val kind: CadenceLockKind,
    val displayFramesPerSourceFrame: Int,
    val ratioNumerator: Int,
    val ratioDenominator: Int,
    val vrrRequired: Boolean,
    val exactCadence: Boolean,
    val mismatch: Boolean,
    val panelRefreshSwitched: Boolean = false,
) {
    val cadenceLabel: String
        get() = when (kind) {
            CadenceLockKind.NATIVE -> "1:1 native"
            CadenceLockKind.REPEATED -> "$displayFramesPerSourceFrame:$displayFramesPerSourceFrame cadence lock"
            CadenceLockKind.FRACTIONAL_VRR -> "$ratioNumerator:$ratioDenominator VRR cadence"
        }
}

object CadenceLockResolver {
    fun resolve(
        sourceRefreshHz: Int,
        panelRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
        allowPanelRateSwitch: Boolean = true,
    ): CadenceLock {
        require(sourceRefreshHz > 0) { "Source refresh must be positive" }
        require(panelRefreshHz > 0) { "Panel refresh must be positive" }

        if (sourceRefreshHz == panelRefreshHz) {
            return CadenceLock(
                sourceRefreshHz = sourceRefreshHz,
                panelRefreshHz = panelRefreshHz,
                effectivePanelRefreshHz = panelRefreshHz,
                kind = CadenceLockKind.NATIVE,
                displayFramesPerSourceFrame = 1,
                ratioNumerator = 1,
                ratioDenominator = 1,
                vrrRequired = false,
                exactCadence = true,
                mismatch = false,
            )
        }

        if (allowPanelRateSwitch && sourceRefreshHz in AuraHardwareProfile.REFRESH_RATES) {
            return CadenceLock(
                sourceRefreshHz = sourceRefreshHz,
                panelRefreshHz = panelRefreshHz,
                effectivePanelRefreshHz = sourceRefreshHz,
                kind = CadenceLockKind.NATIVE,
                displayFramesPerSourceFrame = 1,
                ratioNumerator = 1,
                ratioDenominator = 1,
                vrrRequired = false,
                exactCadence = true,
                mismatch = false,
                panelRefreshSwitched = true,
            )
        }

        if (panelRefreshHz % sourceRefreshHz == 0) {
            val repeats = panelRefreshHz / sourceRefreshHz
            return CadenceLock(
                sourceRefreshHz = sourceRefreshHz,
                panelRefreshHz = panelRefreshHz,
                effectivePanelRefreshHz = panelRefreshHz,
                kind = CadenceLockKind.REPEATED,
                displayFramesPerSourceFrame = repeats,
                ratioNumerator = repeats,
                ratioDenominator = 1,
                vrrRequired = false,
                exactCadence = true,
                mismatch = true,
            )
        }

        val divisor = gcd(panelRefreshHz, sourceRefreshHz)
        val numerator = panelRefreshHz / divisor
        val denominator = sourceRefreshHz / divisor
        return CadenceLock(
            sourceRefreshHz = sourceRefreshHz,
            panelRefreshHz = panelRefreshHz,
            effectivePanelRefreshHz = panelRefreshHz,
            kind = CadenceLockKind.FRACTIONAL_VRR,
            displayFramesPerSourceFrame = 0,
            ratioNumerator = numerator,
            ratioDenominator = denominator,
            vrrRequired = true,
            exactCadence = false,
            mismatch = true,
        )
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = abs(a)
        var y = abs(b)
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return if (x == 0) 1 else x
    }
}

// ───────────────────────────────────────────────────────────────────────────
// HDCP / signal-loss state machine + StateFlow facade
// ───────────────────────────────────────────────────────────────────────────

enum class DpLinkStatus {
    DISCONNECTED,
    HANDSHAKING,
    LOCKED,
    HDCP_PROTECTED,
    SIGNAL_LOST,
}

/**
 * State snapshot for the DP-In capture pipeline. Named to avoid colliding with
 * the legacy [DpInState] in DisplayPortInManager.kt.
 */
data class DpInCaptureState(
    val status: DpLinkStatus = DpLinkStatus.DISCONNECTED,
    val host: DpHostProfile? = null,
    val edid: EdidInfo? = null,
    val timing: DpVideoTiming? = null,
    val link: DpLinkConfig? = null,
    val hdr: Boolean = false,
    val dscEnabled: Boolean = false,
    val scalingMode: ScalingMode = ScalingMode.FIT_LETTERBOX,
    val scaling: ScalingSolution? = null,
    val cadence: CadenceLock? = null,
    val latencyBudget: LatencyPipelineBudget? = null,
    val hdcpRequired: Boolean = false,
    val hdcpAuthenticated: Boolean = false,
    val signalLostReason: String? = null,
    val lastError: String? = null,
    val lastTransitionAtMillis: Long? = null,
    val hotPlugPendingSinceMs: Long? = null,
) {
    val isStreaming: Boolean
        get() = status == DpLinkStatus.LOCKED || status == DpLinkStatus.HDCP_PROTECTED
    val isConnected: Boolean get() = status != DpLinkStatus.DISCONNECTED
    val vrrRequired: Boolean get() = cadence?.vrrRequired ?: false
    val vrrActive: Boolean get() = vrrRequired && isStreaming
    val withinLatencyBudget: Boolean get() = latencyBudget?.withinBudget() ?: false
    val statusLabel: String
        get() = when (status) {
            DpLinkStatus.DISCONNECTED -> "Disconnected"
            DpLinkStatus.HANDSHAKING -> "Handshaking"
            DpLinkStatus.LOCKED -> "Locked"
            DpLinkStatus.HDCP_PROTECTED -> "HDCP Protected"
            DpLinkStatus.SIGNAL_LOST -> "Signal Lost"
        }
}

/**
 * End-to-end USB-C DP Alt Mode capture controller: hot-plug debounce, EDID
 * handshake, link negotiation, scaling solve, VRR cadence lock and HDCP state.
 */
class DpInCaptureScaler(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val hotPlugDebounceMs: Long = DEFAULT_HOT_PLUG_DEBOUNCE_MS,
    private val handshakeSettleMs: Long = DEFAULT_HANDSHAKE_SETTLE_MS,
    private val handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
    private val targetPanelRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
    private val scaler: LowLatencyScaler = LowLatencyScaler(),
    private val negotiator: DpLinkNegotiator = DpLinkNegotiator(),
) {
    init {
        require(hotPlugDebounceMs >= 0) { "hotPlugDebounceMs must be >= 0" }
        require(handshakeSettleMs >= 0) { "handshakeSettleMs must be >= 0" }
        require(handshakeTimeoutMs >= handshakeSettleMs) {
            "handshakeTimeoutMs must be >= handshakeSettleMs"
        }
        require(targetPanelRefreshHz > 0) { "targetPanelRefreshHz must be positive" }
    }

    private data class PendingPlug(
        val edidBytes: ByteArray,
        val link: DpLinkCapabilities,
        val hostHint: DpHostProfile?,
        val preferHdr: Boolean,
        val prefer3dSbs: Boolean,
        val receivedAtMs: Long,
    )

    private var pendingPlug: PendingPlug? = null
    private var activeHandshake: PendingPlug? = null
    private var lastPlug: PendingPlug? = null
    private var handshakeStartedAtMs: Long = 0L

    private val _state = MutableStateFlow(DpInCaptureState())
    val state: StateFlow<DpInCaptureState> = _state

    /**
     * Registers a USB-C hot-plug event. The source must remain stable for
     * [hotPlugDebounceMs] before the handshake begins.
     */
    fun onHotPlugDetected(
        edidBytes: ByteArray,
        link: DpLinkCapabilities = DpLinkCapabilities.DP14_FOUR_LANE_HBR3,
        hostHint: DpHostProfile? = null,
        preferHdr: Boolean = true,
        prefer3dSbs: Boolean = false,
        nowMs: Long = clock(),
    ): DpInCaptureState {
        val pending = PendingPlug(
            edidBytes = edidBytes.copyOf(),
            link = link,
            hostHint = hostHint,
            preferHdr = preferHdr,
            prefer3dSbs = prefer3dSbs,
            receivedAtMs = nowMs,
        )
        if (hotPlugDebounceMs == 0L) {
            pendingPlug = null
            beginHandshake(pending, nowMs)
            if (handshakeSettleMs == 0L) finalizeHandshake(nowMs)
        } else {
            pendingPlug = pending
            _state.value = _state.value.copy(hotPlugPendingSinceMs = nowMs)
        }
        return _state.value
    }

    /** Advances debounce and handshake timers using the caller's clock. */
    fun tick(nowMs: Long = clock()): DpInCaptureState {
        val current = _state.value
        if (current.status == DpLinkStatus.HANDSHAKING) {
            val elapsed = nowMs - handshakeStartedAtMs
            if (elapsed >= handshakeTimeoutMs) {
                activeHandshake = null
                transitionSignalLost("Handshake timeout", nowMs)
                return _state.value
            }
            if (elapsed >= handshakeSettleMs) {
                finalizeHandshake(nowMs)
            }
            return _state.value
        }

        val pending = pendingPlug
        if (pending != null) {
            val elapsed = nowMs - pending.receivedAtMs
            if (elapsed >= hotPlugDebounceMs) {
                pendingPlug = null
                beginHandshake(pending, nowMs)
                if (handshakeSettleMs == 0L) finalizeHandshake(nowMs)
            }
        }
        return _state.value
    }

    /** Immediately completes an in-flight handshake (used by sync callers). */
    fun completeHandshake(nowMs: Long = clock()): DpInCaptureState {
        if (_state.value.status == DpLinkStatus.HANDSHAKING) {
            finalizeHandshake(nowMs)
        }
        return _state.value
    }

    /** USB-C unplug: cancels any pending debounce/handshake and resets state. */
    fun onUnplug(nowMs: Long = clock()): DpInCaptureState {
        pendingPlug = null
        activeHandshake = null
        lastPlug = null
        handshakeStartedAtMs = 0L
        _state.value = DpInCaptureState(
            status = DpLinkStatus.DISCONNECTED,
            lastTransitionAtMillis = nowMs,
        )
        return _state.value
    }

    /** Marks the stream lost (cable wiggle, source sleep, mode switch glitch). */
    fun onSignalLost(
        reason: String = "Signal lost",
        nowMs: Long = clock(),
    ): DpInCaptureState {
        if (_state.value.status == DpLinkStatus.DISCONNECTED) {
            return _state.value
        }
        activeHandshake = null
        pendingPlug = null
        transitionSignalLost(reason, nowMs)
        return _state.value
    }

    /** Explicit link-training failure while handshaking. */
    fun onLinkTrainingFailed(
        reason: String = "Link training failed",
        nowMs: Long = clock(),
    ): DpInCaptureState {
        activeHandshake = null
        pendingPlug = null
        transitionSignalLost(reason, nowMs)
        return _state.value
    }

    /**
     * HDCP outcome for a locked stream. Authenticated protected content moves
     * to [DpLinkStatus.HDCP_PROTECTED]; failed auth drops the link.
     */
    fun onHdcpStatus(
        required: Boolean,
        authenticated: Boolean,
        nowMs: Long = clock(),
    ): DpInCaptureState {
        val current = _state.value
        if (current.status != DpLinkStatus.LOCKED &&
            current.status != DpLinkStatus.HDCP_PROTECTED
        ) {
            return current
        }
        if (required && !authenticated) {
            transitionSignalLost("HDCP authentication failed", nowMs, hdcpRequired = true)
            return _state.value
        }
        if (required && authenticated) {
            _state.value = current.copy(
                status = DpLinkStatus.HDCP_PROTECTED,
                hdcpRequired = true,
                hdcpAuthenticated = true,
                signalLostReason = null,
                lastError = null,
                lastTransitionAtMillis = nowMs,
            )
        } else {
            _state.value = current.copy(
                status = DpLinkStatus.LOCKED,
                hdcpRequired = false,
                hdcpAuthenticated = false,
                lastTransitionAtMillis = nowMs,
            )
        }
        return _state.value
    }

    /** Convenience when HDCP auth succeeds for protected content. */
    fun onHdcpProtected(nowMs: Long = clock()): DpInCaptureState =
        onHdcpStatus(required = true, authenticated = true, nowMs = nowMs)

    /** Re-attempts handshake after [DpLinkStatus.SIGNAL_LOST]. */
    fun retryHandshake(nowMs: Long = clock()): DpInCaptureState {
        val current = _state.value
        if (current.status != DpLinkStatus.SIGNAL_LOST) return current
        val plug = lastPlug ?: return current
        beginHandshake(plug, nowMs)
        if (handshakeSettleMs == 0L) finalizeHandshake(nowMs)
        return _state.value
    }

    /** Updates scaling fit mode while streaming; ignored when not streaming. */
    fun setScalingMode(mode: ScalingMode, nowMs: Long = clock()): DpInCaptureState {
        val current = _state.value
        val timing = current.timing
        if (!current.isStreaming || timing == null) return current
        val solution = scaler.solve(timing, mode)
        val budget = scaler.budgetFor(timing, current.hdr, current.dscEnabled, mode)
        _state.value = current.copy(
            scalingMode = mode,
            scaling = solution,
            latencyBudget = budget,
        )
        return _state.value
    }

    private fun beginHandshake(pending: PendingPlug, nowMs: Long) {
        activeHandshake = pending
        lastPlug = pending
        handshakeStartedAtMs = nowMs
        _state.value = _state.value.copy(
            status = DpLinkStatus.HANDSHAKING,
            host = null,
            edid = null,
            timing = null,
            link = null,
            hdr = false,
            dscEnabled = false,
            scaling = null,
            cadence = null,
            latencyBudget = null,
            hdcpRequired = false,
            hdcpAuthenticated = false,
            signalLostReason = null,
            lastError = null,
            lastTransitionAtMillis = nowMs,
            hotPlugPendingSinceMs = null,
        )
    }

    private fun finalizeHandshake(nowMs: Long) {
        val plug = activeHandshake ?: return
        activeHandshake = null
        val parsed = EdidParser.parse(plug.edidBytes)
        if (parsed is EdidParseResult.Failure) {
            transitionSignalLost("EDID parse failed: ${parsed.reason}", nowMs)
            return
        }
        val edid = (parsed as EdidParseResult.Success).edid
        val host = plug.hostHint ?: DpHostProfile.detect(edid)
        val negotiation = negotiator.negotiate(
            host = host,
            link = plug.link,
            edid = edid,
            preferHdr = plug.preferHdr,
            prefer3dSbs = plug.prefer3dSbs,
        )
        if (negotiation is DpNegotiationResult.Failure) {
            transitionSignalLost(negotiation.reason, nowMs, edid = edid, host = host)
            return
        }
        val stream = (negotiation as DpNegotiationResult.Success).stream
        val mode = stream.scalingMode
        val solution = scaler.solve(stream.timing, mode)
        val cadence = CadenceLockResolver.resolve(stream.timing.refreshHz, targetPanelRefreshHz)
        val budget = scaler.budgetFor(stream.timing, stream.hdr, stream.dscEnabled, mode)
        _state.value = DpInCaptureState(
            status = DpLinkStatus.LOCKED,
            host = host,
            edid = edid,
            timing = stream.timing,
            link = stream.link,
            hdr = stream.hdr,
            dscEnabled = stream.dscEnabled,
            scalingMode = mode,
            scaling = solution,
            cadence = cadence,
            latencyBudget = budget,
            hdcpRequired = false,
            hdcpAuthenticated = false,
            signalLostReason = null,
            lastError = null,
            lastTransitionAtMillis = nowMs,
        )
    }

    private fun transitionSignalLost(
        reason: String,
        nowMs: Long,
        edid: EdidInfo? = _state.value.edid,
        host: DpHostProfile? = _state.value.host,
        hdcpRequired: Boolean = _state.value.hdcpRequired,
    ) {
        _state.value = _state.value.copy(
            status = DpLinkStatus.SIGNAL_LOST,
            edid = edid,
            host = host,
            hdcpRequired = hdcpRequired,
            hdcpAuthenticated = false,
            signalLostReason = reason,
            lastError = reason,
            lastTransitionAtMillis = nowMs,
            hotPlugPendingSinceMs = null,
        )
    }

    companion object {
        const val DEFAULT_HOT_PLUG_DEBOUNCE_MS: Long = 120L
        const val DEFAULT_HANDSHAKE_SETTLE_MS: Long = 40L
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS: Long = 800L
    }
}
