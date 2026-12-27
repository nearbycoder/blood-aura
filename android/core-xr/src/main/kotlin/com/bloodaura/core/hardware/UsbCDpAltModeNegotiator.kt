package com.bloodaura.core.hardware

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.roundToInt

// ───────────────────────────────────────────────────────────────────────────
// USB-C DisplayPort Alt-Mode link model
// ───────────────────────────────────────────────────────────────────────────

/**
 * DisplayPort link rates supported over USB-C DP Alt Mode.
 * Payload bandwidth after 8b/10b line coding is `rawGbpsPerLane * 0.8`.
 */
@Serializable
enum class UsbCDpLinkRate(
    val rawGbpsPerLane: Double,
    val label: String,
) {
    RBR(1.62, "RBR"),
    HBR(2.70, "HBR"),
    HBR2(5.40, "HBR2"),
    HBR3(8.10, "HBR3");

    /** Effective per-lane payload bandwidth (Gbps) after 8b/10b encoding. */
    val effectiveGbpsPerLane: Double get() = rawGbpsPerLane * ENCODING_EFFICIENCY

    fun rawBandwidthGbps(lanes: Int): Double = rawGbpsPerLane * lanes.coerceAtLeast(0)

    fun effectiveBandwidthGbps(lanes: Int): Double =
        effectiveGbpsPerLane * lanes.coerceAtLeast(0)

    fun effectiveBandwidthMbps(lanes: Int): Double = effectiveBandwidthGbps(lanes) * 1000.0

    companion object {
        /** 8b/10b encoding efficiency for all DisplayPort link rates. */
        const val ENCODING_EFFICIENCY: Double = 0.8
    }
}

/**
 * A display timing that XREAL Aura can consume over USB-C DP Alt Mode.
 * Stereo 3D SBS timings carry two 1920×1200 eye views in one 3840×1200 frame.
 */
@Serializable
data class UsbCDpVideoMode(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val stereo3dSbs: Boolean = false,
) {
    val pixelsPerFrame: Long get() = width.toLong() * height.toLong()

    val pixelsPerSecond: Long get() = pixelsPerFrame * refreshHz.coerceAtLeast(0).toLong()

    val label: String
        get() = buildString {
            append("${width}×${height} @ ${refreshHz}Hz")
            if (stereo3dSbs) append(" Stereo 3D SBS")
        }

    val isAuraMode: Boolean get() = this in AURA_MODES

    companion object {
        val AURA_1920x1200_72 = UsbCDpVideoMode(1920, 1200, 72)
        val AURA_1920x1200_90 = UsbCDpVideoMode(1920, 1200, 90)
        val AURA_1920x1200_120 = UsbCDpVideoMode(1920, 1200, 120)
        val AURA_STEREO_3840x1200_60 =
            UsbCDpVideoMode(3840, 1200, 60, stereo3dSbs = true)
        val AURA_STEREO_3840x1200_90 =
            UsbCDpVideoMode(3840, 1200, 90, stereo3dSbs = true)

        /** All five native XREAL Aura DP-in timings. */
        val AURA_MODES: List<UsbCDpVideoMode> = listOf(
            AURA_1920x1200_72,
            AURA_1920x1200_90,
            AURA_1920x1200_120,
            AURA_STEREO_3840x1200_60,
            AURA_STEREO_3840x1200_90,
        )

        val AURA_2D_MODES: List<UsbCDpVideoMode> = AURA_MODES.filterNot { it.stereo3dSbs }
        val AURA_STEREO3D_MODES: List<UsbCDpVideoMode> = AURA_MODES.filter { it.stereo3dSbs }
    }
}

/** One mode advertised by the host's EDID capability list. */
@Serializable
data class UsbCDpHostMode(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val stereo3dSbs: Boolean = false,
    val maxBitsPerChannel: Int = 8,
    val hdr10: Boolean = false,
) {
    val videoMode: UsbCDpVideoMode
        get() = UsbCDpVideoMode(width, height, refreshHz, stereo3dSbs)

    val pixelsPerSecond: Long get() = videoMode.pixelsPerSecond

    fun normalized(): UsbCDpHostMode = copy(maxBitsPerChannel = maxBitsPerChannel.coerceIn(8, 10))

    companion object {
        fun of(
            mode: UsbCDpVideoMode,
            hdr10: Boolean = false,
            maxBitsPerChannel: Int = if (hdr10) 10 else 8,
        ): UsbCDpHostMode = UsbCDpHostMode(
            width = mode.width,
            height = mode.height,
            refreshHz = mode.refreshHz,
            stereo3dSbs = mode.stereo3dSbs,
            maxBitsPerChannel = maxBitsPerChannel,
            hdr10 = hdr10,
        )

        /** Convenience capability list advertising all five Aura timings. */
        fun auraAll(hdr10: Boolean = false): List<UsbCDpHostMode> =
            UsbCDpVideoMode.AURA_MODES.map { of(it, hdr10 = hdr10) }

        /** Convenience capability list advertising only the 2D Aura timings. */
        fun aura2d(hdr10: Boolean = false): List<UsbCDpHostMode> =
            UsbCDpVideoMode.AURA_2D_MODES.map { of(it, hdr10 = hdr10) }
    }
}

/** A trained DP Alt Mode link: lane count (2 or 4) and per-lane link rate. */
@Serializable
data class UsbCDpLinkConfig(
    val rate: UsbCDpLinkRate,
    val laneCount: Int,
) {
    val rawBandwidthGbps: Double get() = rate.rawBandwidthGbps(laneCount)

    val capacityMbps: Double get() = rate.effectiveBandwidthMbps(laneCount)

    val label: String get() = "${laneCount}-lane ${rate.label}"
}

/** Decoded CVT-RB (Coordinated Video Timings — Reduced Blanking) timing. */
@Serializable
data class UsbCDpCvtRbTiming(
    val mode: UsbCDpVideoMode,
    val pixelClockKhz: Int,
    val hTotal: Int,
    val vTotal: Int,
    val hBlank: Int,
    val vBlank: Int,
) {
    val pixelClockMhz: Double get() = pixelClockKhz / 1000.0
}

/** Result of validating a mode's CVT-RB pixel clock. */
@Serializable
data class UsbCDpCvtRbValidation(
    val valid: Boolean,
    val timing: UsbCDpCvtRbTiming? = null,
    val error: String? = null,
)

/** Outcome of the USB-PD reverse-charging guard. */
@Serializable
data class UsbCDpReverseChargeGuard(
    val allowed: Boolean = false,
    val requestedWatts: Double = 0.0,
    val grantedWatts: Double = 0.0,
    val availableSurplusWatts: Double = 0.0,
    val batteryPercent: Double = 100.0,
    val reason: String = "",
)

/** Reasons negotiation can fail after the host advertises modes. */
@Serializable
enum class UsbCDpNegotiationFailure {
    NONE,
    EDID_EMPTY,
    CABLE_LANE_LIMIT,
    BANDWIDTH_EXCEEDED,
    PIXEL_CLOCK_INVALID,
    THERMAL_LIMIT,
    PD_INSUFFICIENT,
    NO_SUPPORTED_MODE,
}

/**
 * Inputs used for a single USB-C DP Alt Mode negotiation pass.
 *
 * Cable and host limits are applied together (the stricter limit wins). When
 * [preferTwoLaneUsbData] is true, 2-lane links are preferred whenever they
 * carry the requested timing so the remaining SuperSpeed pairs can stay with
 * USB 3.x data; otherwise 4-lane links are tried first.
 */
@Serializable
data class UsbCDpAltModeRequest(
    val hostMaxLinkRate: UsbCDpLinkRate = UsbCDpLinkRate.HBR3,
    val hostMaxLanes: Int = 4,
    val cableMaxLinkRate: UsbCDpLinkRate = UsbCDpLinkRate.HBR3,
    val cableMaxLanes: Int = 4,
    val preferTwoLaneUsbData: Boolean = true,
    val thermalMaxRefreshHz: Int = 120,
    val thermalStereo3dAllowed: Boolean = true,
    val thermalMaxPixelsPerSecond: Long? = null,
    val allowHdr10: Boolean = true,
    val preferStereo3d: Boolean = false,
    val pdContractValid: Boolean = true,
    val pdInputWatts: Double = UsbCDpPowerModel.MAX_PD_WATTS,
    val puckBatteryPercent: Double = 100.0,
    val reverseChargeRequested: Boolean = false,
    val reverseChargeRequestedWatts: Double = 0.0,
)

/**
 * Serialized outcome of USB-C DP Alt Mode negotiation for XREAL Aura.
 * [negotiated] is true only when a mode and link configuration were selected.
 */
@Serializable
data class DpLinkState(
    val negotiated: Boolean = false,
    val mode: UsbCDpVideoMode? = null,
    val linkRate: UsbCDpLinkRate? = null,
    val laneCount: Int = 0,
    val bitsPerChannel: Int = 0,
    val hdr: Boolean = false,
    val pixelClockKhz: Int = 0,
    val requiredBandwidthMbps: Double = 0.0,
    val linkCapacityMbps: Double = 0.0,
    val bandwidthUtilization: Double = 0.0,
    val requiredInputWatts: Double = 0.0,
    val availablePdWatts: Double = 0.0,
    val reverseChargeAllowed: Boolean = false,
    val reverseChargeGrantedWatts: Double = 0.0,
    val reverseChargeReason: String = "",
    val thermalLimited: Boolean = false,
    val fallbackReasons: List<String> = emptyList(),
    val failure: UsbCDpNegotiationFailure = UsbCDpNegotiationFailure.NONE,
    val message: String = "",
    val updatedAtMillis: Long = 0L,
) {
    val linkConfig: UsbCDpLinkConfig?
        get() {
            val rate = linkRate ?: return null
            return if (laneCount > 0) UsbCDpLinkConfig(rate, laneCount) else null
        }

    val label: String
        get() = if (negotiated && mode != null && linkRate != null) {
            buildString {
                append(mode.label)
                append(" · ")
                append("${laneCount}-lane ${linkRate.label}")
                if (hdr) append(" · HDR10")
            }
        } else {
            message.ifBlank { "No USB-C DP Alt Mode link" }
        }

    val summary: String get() = label
}

/**
 * Power model for the Aura glasses + compute puck when driven over USB-C
 * DP Alt Mode, plus the USB-PD reverse-charging safety guard.
 */
object UsbCDpPowerModel {
    const val MAX_PD_WATTS: Double = 57.0
    const val MIN_PD_INPUT_WATTS: Double = 5.0
    const val PD_SAFETY_MARGIN: Double = 1.10

    const val PUCK_BASE_WATTS: Double = 2.80
    const val PANEL_BASE_WATTS: Double = 1.80
    const val PANEL_FULL_REFRESH_EXTRA_WATTS: Double = 2.40
    const val STEREO3D_SCALER_WATTS: Double = 0.40
    const val LINK_RECEIVER_BASE_WATTS: Double = 0.30
    const val LINK_WATTS_PER_RAW_GBPS: Double = 0.05

    const val REVERSE_CHARGE_MIN_BATTERY_PERCENT: Double = 20.0
    const val REVERSE_CHARGE_MAX_WATTS: Double = 15.0
    const val MAX_PANEL_REFRESH_HZ: Double = 120.0

    /** Panel + stereo scaler draw for [mode] in watts. */
    fun panelWatts(mode: UsbCDpVideoMode): Double {
        val refreshFactor = mode.refreshHz.coerceAtLeast(0).toDouble() / MAX_PANEL_REFRESH_HZ
        val stereo = if (mode.stereo3dSbs) STEREO3D_SCALER_WATTS else 0.0
        return PANEL_BASE_WATTS + PANEL_FULL_REFRESH_EXTRA_WATTS * refreshFactor + stereo
    }

    /** DisplayPort PHY / receiver draw for [config] in watts. */
    fun linkWatts(config: UsbCDpLinkConfig): Double =
        LINK_RECEIVER_BASE_WATTS + config.rawBandwidthGbps * LINK_WATTS_PER_RAW_GBPS

    /** Raw instantaneous draw before the USB-PD safety margin. */
    fun rawDrawWatts(mode: UsbCDpVideoMode, config: UsbCDpLinkConfig): Double =
        PUCK_BASE_WATTS + panelWatts(mode) + linkWatts(config)

    /** USB-PD input wattage required to safely sustain [mode] on [config]. */
    fun requiredInputWatts(mode: UsbCDpVideoMode, config: UsbCDpLinkConfig): Double =
        rawDrawWatts(mode, config) * PD_SAFETY_MARGIN

    /**
     * Guards against reverse-charging a USB-C host from the Aura puck battery.
     *
     * Reverse charging is only granted from *surplus* USB-PD input left over
     * after the active display link has been allocated with its safety margin.
     * It is refused below 20 % battery or when no valid PD input is present.
     */
    fun reverseChargeGuard(
        request: UsbCDpAltModeRequest,
        mode: UsbCDpVideoMode? = null,
        config: UsbCDpLinkConfig? = null,
    ): UsbCDpReverseChargeGuard {
        val battery = request.puckBatteryPercent.coerceIn(0.0, 100.0)
        val requested = request.reverseChargeRequestedWatts
        if (!request.reverseChargeRequested ||
            !requested.isFinite() ||
            requested <= 0.0
        ) {
            return UsbCDpReverseChargeGuard(
                allowed = false,
                requestedWatts = 0.0,
                grantedWatts = 0.0,
                availableSurplusWatts = 0.0,
                batteryPercent = battery,
                reason = "No reverse-charge request",
            )
        }

        if (battery < REVERSE_CHARGE_MIN_BATTERY_PERCENT) {
            return UsbCDpReverseChargeGuard(
                allowed = false,
                requestedWatts = requested,
                grantedWatts = 0.0,
                availableSurplusWatts = 0.0,
                batteryPercent = battery,
                reason = "Battery below ${REVERSE_CHARGE_MIN_BATTERY_PERCENT.roundToInt()}% reverse-charge floor",
            )
        }

        if (!request.pdContractValid ||
            !request.pdInputWatts.isFinite() ||
            request.pdInputWatts < MIN_PD_INPUT_WATTS
        ) {
            return UsbCDpReverseChargeGuard(
                allowed = false,
                requestedWatts = requested,
                grantedWatts = 0.0,
                availableSurplusWatts = 0.0,
                batteryPercent = battery,
                reason = "No valid USB-PD input contract for reverse charging",
            )
        }

        val linkRequired = if (mode != null && config != null) {
            requiredInputWatts(mode, config)
        } else {
            PUCK_BASE_WATTS * PD_SAFETY_MARGIN
        }
        val surplus = (request.pdInputWatts - linkRequired).coerceAtLeast(0.0)
        if (surplus <= 0.01) {
            return UsbCDpReverseChargeGuard(
                allowed = false,
                requestedWatts = requested,
                grantedWatts = 0.0,
                availableSurplusWatts = 0.0,
                batteryPercent = battery,
                reason = "USB-PD input fully allocated to active display link",
            )
        }

        val granted = minOf(requested, surplus, REVERSE_CHARGE_MAX_WATTS)
        val capped = granted + 0.01 < requested
        return UsbCDpReverseChargeGuard(
            allowed = true,
            requestedWatts = requested,
            grantedWatts = granted,
            availableSurplusWatts = surplus,
            batteryPercent = battery,
            reason = if (capped) {
                "Reverse charging capped by USB-PD surplus"
            } else {
                "Reverse charging within USB-PD surplus"
            },
        )
    }
}

/**
 * USB-C DisplayPort Alt-Mode negotiator for XREAL Aura.
 *
 * Negotiates 2-lane / 4-lane HBR2 & HBR3 links, validates CVT-RB pixel clocks
 * for 1920×1200 @ 72/90/120 Hz and Stereo 3D SBS 3840×1200 @ 60/90 Hz, selects
 * the best host-EDID mode, and falls back gracefully under bandwidth, cable
 * lane, thermal and USB-PD wattage limits.
 */
class UsbCDpAltModeNegotiator(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onChange: (DpLinkState) -> Unit = {},
) {
    private val _state = MutableStateFlow(DpLinkState())
    val state: StateFlow<DpLinkState> = _state

    val current: DpLinkState get() = _state.value
    val isNegotiated: Boolean get() = _state.value.negotiated

    /**
     * Selects the best supported mode from [hostEdid], applying link, thermal
     * and USB-PD constraints, then publishes and returns the resulting state.
     */
    fun negotiate(
        hostEdid: List<UsbCDpHostMode>,
        request: UsbCDpAltModeRequest = UsbCDpAltModeRequest(),
    ): DpLinkState {
        val fallback = mutableListOf<String>()
        val now = clock()

        fun fail(failure: UsbCDpNegotiationFailure, message: String): DpLinkState {
            val next = DpLinkState(
                negotiated = false,
                availablePdWatts = if (request.pdInputWatts.isFinite()) request.pdInputWatts else 0.0,
                fallbackReasons = fallback.toList(),
                failure = failure,
                message = message,
                updatedAtMillis = now,
            )
            publish(next)
            return next
        }

        if (hostEdid.isEmpty()) {
            return fail(UsbCDpNegotiationFailure.EDID_EMPTY, "Host EDID advertises no modes")
        }

        val validHostModes = hostEdid
            .filter { it.width > 0 && it.height > 0 && it.refreshHz > 0 }
            .map { it.normalized() }
        if (validHostModes.isEmpty()) {
            return fail(
                UsbCDpNegotiationFailure.NO_SUPPORTED_MODE,
                "Host EDID contains no valid timing descriptors",
            )
        }

        if (!request.pdContractValid ||
            !request.pdInputWatts.isFinite() ||
            request.pdInputWatts < UsbCDpPowerModel.MIN_PD_INPUT_WATTS
        ) {
            return fail(
                UsbCDpNegotiationFailure.PD_INSUFFICIENT,
                "USB-PD input ${fmt(request.pdInputWatts)} W is below the " +
                    "${fmt(UsbCDpPowerModel.MIN_PD_INPUT_WATTS)} W minimum",
            )
        }

        val hostMaxLanes = normalizeLaneCount(request.hostMaxLanes)
        val cableMaxLanes = normalizeLaneCount(request.cableMaxLanes)
        val maxLanes = minOf(hostMaxLanes, cableMaxLanes)
        val hostMaxRate = request.hostMaxLinkRate
        val cableMaxRate = request.cableMaxLinkRate
        val maxRate = if (hostMaxRate.effectiveGbpsPerLane <= cableMaxRate.effectiveGbpsPerLane) {
            hostMaxRate
        } else {
            cableMaxRate
        }
        val cableConstrained = cableMaxLanes < hostMaxLanes ||
            cableMaxRate.effectiveGbpsPerLane < hostMaxRate.effectiveGbpsPerLane

        if (maxLanes < MIN_LANES) {
            return fail(
                UsbCDpNegotiationFailure.CABLE_LANE_LIMIT,
                "USB-C DP Alt Mode requires at least 2 high-speed lanes " +
                    "(host=${request.hostMaxLanes}, cable=${request.cableMaxLanes})",
            )
        }

        val ranked = validHostModes
            .distinctBy {
                listOf(it.width, it.height, it.refreshHz, it.stereo3dSbs, it.hdr10, it.maxBitsPerChannel)
            }
            .sortedWith(
                compareByDescending<UsbCDpHostMode> { desirability(it, request.preferStereo3d) }
                    .thenByDescending { it.refreshHz }
                    .thenByDescending { it.stereo3dSbs },
            )

        var sawThermal = false
        var sawPixelClock = false
        var sawBandwidth = false
        var sawPd = false

        for (host in ranked) {
            val mode = host.videoMode

            if (mode.refreshHz > request.thermalMaxRefreshHz) {
                sawThermal = true
                fallback.add("Thermal cap ${request.thermalMaxRefreshHz}Hz: skipped ${mode.label}")
                continue
            }
            if (mode.stereo3dSbs && !request.thermalStereo3dAllowed) {
                sawThermal = true
                fallback.add("Thermal stereo cap: skipped ${mode.label}")
                continue
            }
            val pixelCap = request.thermalMaxPixelsPerSecond
            if (pixelCap != null && mode.pixelsPerSecond > pixelCap) {
                sawThermal = true
                fallback.add("Thermal pixel-rate cap: skipped ${mode.label}")
                continue
            }

            val validation = validateCvtRbMode(mode)
            val timing = validation.timing
            if (!validation.valid || timing == null) {
                sawPixelClock = true
                fallback.add("CVT-RB invalid for ${mode.label}: ${validation.error ?: "unknown error"}")
                continue
            }

            val bpcOptions = buildList {
                val capBits = host.maxBitsPerChannel.coerceIn(8, 10)
                if (request.allowHdr10 && host.hdr10 && capBits >= 10) add(10)
                add(8)
            }.distinct()

            for (bpc in bpcOptions) {
                val requiredMbps = requiredBandwidthMbps(timing.pixelClockKhz, bpc)
                val config = selectLinkConfig(requiredMbps, request)
                if (config == null) {
                    sawBandwidth = true
                    val maxCapacity = maxRate.effectiveBandwidthMbps(maxLanes)
                    fallback.add(
                        "Bandwidth: ${mode.label} ${bpc}bpc needs ${fmt(requiredMbps)} Mbps " +
                            "> ${fmt(maxCapacity)} Mbps (${maxLanes}-lane ${maxRate.label})",
                    )
                    continue
                }

                val requiredWatts = UsbCDpPowerModel.requiredInputWatts(mode, config)
                if (requiredWatts > request.pdInputWatts + 1e-6) {
                    sawPd = true
                    fallback.add(
                        "USB-PD: ${mode.label} needs ${fmt(requiredWatts)} W " +
                            "> ${fmt(request.pdInputWatts)} W",
                    )
                    continue
                }

                val capacityMbps = config.capacityMbps
                val guard = UsbCDpPowerModel.reverseChargeGuard(request, mode, config)
                val hdr = bpc >= 10 && host.hdr10
                val next = DpLinkState(
                    negotiated = true,
                    mode = mode,
                    linkRate = config.rate,
                    laneCount = config.laneCount,
                    bitsPerChannel = bpc,
                    hdr = hdr,
                    pixelClockKhz = timing.pixelClockKhz,
                    requiredBandwidthMbps = requiredMbps,
                    linkCapacityMbps = capacityMbps,
                    bandwidthUtilization = if (capacityMbps > 0.0) requiredMbps / capacityMbps else 0.0,
                    requiredInputWatts = requiredWatts,
                    availablePdWatts = request.pdInputWatts,
                    reverseChargeAllowed = guard.allowed,
                    reverseChargeGrantedWatts = guard.grantedWatts,
                    reverseChargeReason = guard.reason,
                    thermalLimited = sawThermal,
                    fallbackReasons = fallback.toList(),
                    failure = UsbCDpNegotiationFailure.NONE,
                    message = "${mode.label} over ${config.label} @ ${bpc}bpc · " +
                        "${fmt(requiredMbps)}/${fmt(capacityMbps)} Mbps",
                    updatedAtMillis = now,
                )
                publish(next)
                return next
            }
        }

        val failure = when {
            sawThermal && !sawBandwidth && !sawPixelClock && !sawPd ->
                UsbCDpNegotiationFailure.THERMAL_LIMIT
            sawPd && !sawBandwidth && !sawPixelClock && !sawThermal ->
                UsbCDpNegotiationFailure.PD_INSUFFICIENT
            sawPixelClock && !sawBandwidth && !sawPd && !sawThermal ->
                UsbCDpNegotiationFailure.PIXEL_CLOCK_INVALID
            sawBandwidth && cableConstrained ->
                UsbCDpNegotiationFailure.CABLE_LANE_LIMIT
            sawBandwidth ->
                UsbCDpNegotiationFailure.BANDWIDTH_EXCEEDED
            sawPd ->
                UsbCDpNegotiationFailure.PD_INSUFFICIENT
            sawThermal ->
                UsbCDpNegotiationFailure.THERMAL_LIMIT
            else ->
                UsbCDpNegotiationFailure.NO_SUPPORTED_MODE
        }
        val message = when (failure) {
            UsbCDpNegotiationFailure.THERMAL_LIMIT ->
                "No host EDID mode fits the current thermal limit"
            UsbCDpNegotiationFailure.PD_INSUFFICIENT ->
                "USB-PD input cannot safely sustain any host EDID mode"
            UsbCDpNegotiationFailure.PIXEL_CLOCK_INVALID ->
                "No host EDID mode has a valid CVT-RB pixel clock"
            UsbCDpNegotiationFailure.CABLE_LANE_LIMIT ->
                "Cable lane/rate limit cannot carry any host EDID mode"
            UsbCDpNegotiationFailure.BANDWIDTH_EXCEEDED ->
                "Link bandwidth cannot carry any host EDID mode"
            else ->
                "No host EDID mode is supported"
        }
        return fail(failure, message)
    }

    /** Negotiates using the host EDID decoded by [EdidParser]. */
    fun negotiate(
        edid: EdidInfo,
        request: UsbCDpAltModeRequest = UsbCDpAltModeRequest(),
    ): DpLinkState = negotiate(hostModesFromEdid(edid), request)

    /** Simulates a USB-C unplug, clearing the negotiated link state. */
    fun disconnect(): DpLinkState {
        val next = DpLinkState(updatedAtMillis = clock())
        publish(next)
        return next
    }

    /** Restores a previously serialized link state (e.g. after process death). */
    fun restore(state: DpLinkState) {
        publish(state)
    }

    private fun publish(next: DpLinkState) {
        _state.value = next
        onChange(next)
    }

    companion object {
        const val MIN_LANES: Int = 2
        const val MAX_LANES: Int = 4

        /** VESA CVT-RB minimum horizontal blanking in pixels. */
        const val CVT_RB_MIN_HBLANK_PX: Int = 160

        /** VESA CVT-RB minimum vertical blanking time in microseconds. */
        const val CVT_RB_VBLANK_US: Double = 460.0

        const val MIN_REFRESH_HZ: Int = 24
        const val MAX_REFRESH_HZ: Int = 240

        /** DP 1.4 HBR3 4-lane 8bpc payload ceiling: 25.92 Gbps / 24 bpp. */
        const val MAX_PIXEL_CLOCK_KHZ: Int = 1_080_000

        /** Framing / audio / control-stream overhead applied on top of RGB data. */
        const val STREAM_OVERHEAD_FACTOR: Double = 1.03

        /** Effective payload bandwidth of a link in Mbps after 8b/10b. */
        fun linkCapacityMbps(rate: UsbCDpLinkRate, laneCount: Int): Double =
            rate.effectiveBandwidthMbps(laneCount)

        /**
         * VESA CVT-RB timing generator: fixed 160 px horizontal blanking and a
         * 460 µs minimum vertical blanking interval, rounded up to 1 kHz.
         */
        fun cvtRbTiming(mode: UsbCDpVideoMode): UsbCDpCvtRbTiming {
            require(mode.width > 0) { "width must be positive" }
            require(mode.height > 0) { "height must be positive" }
            require(mode.refreshHz > 0) { "refreshHz must be positive" }
            val frameUs = 1_000_000.0 / mode.refreshHz
            val activeUs = (frameUs - CVT_RB_VBLANK_US).coerceAtLeast(frameUs * 0.5)
            val hBlank = CVT_RB_MIN_HBLANK_PX
            val hTotal = mode.width + hBlank
            val hPeriodUs = activeUs / mode.height
            val pixelClockKhz = ceil((hTotal / hPeriodUs) * 1000.0).toInt()
            val vTotal = ceil(frameUs / hPeriodUs).toInt()
                .coerceAtLeast(mode.height + 6)
            return UsbCDpCvtRbTiming(
                mode = mode,
                pixelClockKhz = pixelClockKhz,
                hTotal = hTotal,
                vTotal = vTotal,
                hBlank = hBlank,
                vBlank = vTotal - mode.height,
            )
        }

        /** Validates that [mode] has a legal CVT-RB pixel clock. */
        fun validateCvtRbMode(
            mode: UsbCDpVideoMode,
            maxPixelClockKhz: Int = MAX_PIXEL_CLOCK_KHZ,
        ): UsbCDpCvtRbValidation {
            if (mode.width <= 0 || mode.height <= 0) {
                return UsbCDpCvtRbValidation(false, null, "Mode dimensions must be positive")
            }
            if (mode.refreshHz < MIN_REFRESH_HZ || mode.refreshHz > MAX_REFRESH_HZ) {
                return UsbCDpCvtRbValidation(
                    false,
                    null,
                    "Refresh ${mode.refreshHz}Hz outside ${MIN_REFRESH_HZ}..${MAX_REFRESH_HZ}Hz",
                )
            }
            val timing = cvtRbTiming(mode)
            if (timing.pixelClockKhz > maxPixelClockKhz) {
                return UsbCDpCvtRbValidation(
                    false,
                    timing,
                    "Pixel clock ${fmt(timing.pixelClockKhz / 1000.0)} MHz exceeds " +
                        "${fmt(maxPixelClockKhz / 1000.0)} MHz",
                )
            }
            if (timing.vBlank < 6) {
                return UsbCDpCvtRbValidation(
                    false,
                    timing,
                    "Vertical blanking ${timing.vBlank} lines below CVT-RB minimum",
                )
            }
            return UsbCDpCvtRbValidation(true, timing, null)
        }

        /**
         * Required link bandwidth in Mbps for a timing, including RGB bits per
         * pixel (3 channels × [bitsPerChannel]) and stream overhead.
         */
        fun requiredBandwidthMbps(
            pixelClockKhz: Int,
            bitsPerChannel: Int,
            streamOverheadFactor: Double = STREAM_OVERHEAD_FACTOR,
        ): Double {
            if (pixelClockKhz <= 0 || bitsPerChannel <= 0) return 0.0
            val bitsPerPixel = 3.0 * bitsPerChannel
            return (pixelClockKhz / 1000.0) * bitsPerPixel * streamOverheadFactor
        }

        fun requiredBandwidthMbps(
            mode: UsbCDpVideoMode,
            bitsPerChannel: Int,
        ): Double = requiredBandwidthMbps(cvtRbTiming(mode).pixelClockKhz, bitsPerChannel)

        /** Normalizes a host/cable lane claim to the 2 or 4 lanes DP Alt Mode allows. */
        fun normalizeLaneCount(lanes: Int): Int = when {
            lanes >= MAX_LANES -> MAX_LANES
            lanes >= MIN_LANES -> MIN_LANES
            else -> 0
        }

        /** Effective per-lane rate allowed by both host and cable. */
        fun constrainedMaxRate(request: UsbCDpAltModeRequest): UsbCDpLinkRate {
            val host = request.hostMaxLinkRate
            val cable = request.cableMaxLinkRate
            return if (host.effectiveGbpsPerLane <= cable.effectiveGbpsPerLane) host else cable
        }

        /**
         * Picks the lowest-power link configuration that carries [requiredMbps]
         * while respecting host/cable lane and rate limits. Prefers 2 lanes
         * (preserving USB 3.x data) when [UsbCDpAltModeRequest.preferTwoLaneUsbData]
         * is set, otherwise prefers 4 lanes.
         */
        fun selectLinkConfig(
            requiredMbps: Double,
            request: UsbCDpAltModeRequest,
        ): UsbCDpLinkConfig? {
            if (!requiredMbps.isFinite() || requiredMbps <= 0.0) return null
            val maxLanes = minOf(
                normalizeLaneCount(request.hostMaxLanes),
                normalizeLaneCount(request.cableMaxLanes),
            )
            if (maxLanes < MIN_LANES) return null
            val maxRate = constrainedMaxRate(request)
            val allowedRates = UsbCDpLinkRate.entries.filter {
                it.effectiveGbpsPerLane <= maxRate.effectiveGbpsPerLane + 1e-9
            }
            if (allowedRates.isEmpty()) return null

            val laneOrders = when {
                maxLanes >= MAX_LANES && request.preferTwoLaneUsbData -> listOf(2, 4)
                maxLanes >= MAX_LANES -> listOf(4, 2)
                else -> listOf(2)
            }
            for (lanes in laneOrders) {
                for (rate in allowedRates) {
                    if (rate.effectiveBandwidthMbps(lanes) + 1e-6 >= requiredMbps) {
                        return UsbCDpLinkConfig(rate, lanes)
                    }
                }
            }
            return null
        }

        /** Maps decoded host EDID timings into negotiable modes. */
        fun hostModesFromEdid(edid: EdidInfo): List<UsbCDpHostMode> {
            val hdr = edid.supportsHdr10
            val bpc = if (hdr) 10 else 8
            val allTimings = ArrayList<EdidDetailedTiming>()
            edid.preferredTiming?.let { allTimings.add(it) }
            allTimings.addAll(edid.timings)
            return allTimings
                .filter { it.width > 0 && it.height > 0 && it.refreshHz > 0 }
                .map { timing ->
                    UsbCDpHostMode(
                        width = timing.width,
                        height = timing.height,
                        refreshHz = timing.refreshHz,
                        stereo3dSbs = timing.width == 3840 && timing.height == 1200,
                        maxBitsPerChannel = bpc,
                        hdr10 = hdr,
                    )
                }
                .distinctBy {
                    listOf(it.width, it.height, it.refreshHz, it.stereo3dSbs, it.hdr10, it.maxBitsPerChannel)
                }
        }

        private fun desirability(mode: UsbCDpHostMode, preferStereo3d: Boolean): Long {
            val pixelRate = mode.pixelsPerSecond
            return if (preferStereo3d && mode.stereo3dSbs) pixelRate * 2L else pixelRate
        }

        private fun fmt(value: Double): String {
            if (!value.isFinite()) return value.toString()
            return ((value * 100.0).roundToInt() / 100.0).toString()
        }
    }
}
