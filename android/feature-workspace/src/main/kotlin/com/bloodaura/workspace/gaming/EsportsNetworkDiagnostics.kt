package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

// ── Gaming MOS / E-Model quality grades ─────────────────────────────────────

/**
 * Esports quality grade derived from the ITU-T E-Model gaming MOS score.
 * Thresholds are deliberately stricter than voice MOS because 120 Hz cloud
 * gaming punishes latency and jitter far more than a VoIP call.
 */
enum class GamingMosGrade(
    val wire: String,
    val label: String,
    val minMos: Float,
) {
    S_TOURNAMENT("s_tournament", "S · Tournament", 4.1f),
    A_COMPETITIVE("a_competitive", "A · Competitive", 3.6f),
    B_PLAYABLE("b_playable", "B · Playable", 3.1f),
    C_DEGRADED("c_degraded", "C · Degraded", 2.4f),
    F_UNSTABLE("f_unstable", "F · Unstable", 1.0f),
    ;

    companion object {
        /** Maps any MOS (clamped to 1.0..5.0) onto the esports grade ladder. */
        fun fromMos(mos: Float): GamingMosGrade {
            val clamped = if (mos.isFinite()) mos.coerceIn(1f, 5f) else 1f
            return entries.firstOrNull { clamped >= it.minMos } ?: F_UNSTABLE
        }
    }
}

// ── Bufferbloat grading ─────────────────────────────────────────────────────

/** Bufferbloat severity from the loaded-vs-baseline RTT latency penalty. */
enum class BufferbloatGrade(
    val wire: String,
    val label: String,
    val minPenaltyMs: Float,
) {
    NONE("none", "None", 0f),
    MINOR("minor", "Minor", 5f),
    MODERATE("moderate", "Moderate", 30f),
    SEVERE("severe", "Severe", 80f),
    ;

    companion object {
        fun fromPenalty(penaltyMs: Float): BufferbloatGrade {
            val penalty = if (penaltyMs.isFinite()) penaltyMs.coerceAtLeast(0f) else 0f
            return entries.lastOrNull { penalty >= it.minPenaltyMs } ?: NONE
        }
    }
}

/** Snapshot of the unloaded-vs-loaded RTT comparison for router SQM/QoS advice. */
data class BufferbloatReport(
    val baselineRttMs: Float = 0f,
    val loadedRttMs: Float = 0f,
    val latencyPenaltyMs: Float = 0f,
    val throughputMbps: Float = 0f,
    val grade: BufferbloatGrade = BufferbloatGrade.NONE,
    val bufferbloatDetected: Boolean = false,
    val sqmRecommended: Boolean = false,
    val hasBaseline: Boolean = false,
    val hasLoaded: Boolean = false,
    val recommendation: String = "Run a baseline probe, then stream at load to measure bufferbloat",
) {
    /** Penalty relative to the baseline RTT, as a percentage. */
    val latencyPenaltyPercent: Float
        get() = if (baselineRttMs > 0.01f) (latencyPenaltyMs / baselineRttMs) * 100f else 0f

    /** True when the queue buildup warrants enabling router SQM/QoS (CAKE/fq_codel). */
    val isRouterSqmIssue: Boolean get() = sqmRecommended
}

/**
 * Fixed-window bufferbloat detector. Keeps the last [capacity] unloaded
 * baseline RTT probes and loaded RTT + throughput probes in primitive rings so
 * the hot path never allocates, then averages each side to estimate queueing
 * delay under stream load.
 */
class BufferbloatDetector(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val baselineSamples = FloatArray(capacity)
    private val loadedSamples = FloatArray(capacity)
    private val throughputSamples = FloatArray(capacity)
    private var baselineWrite = 0
    private var baselineCount = 0
    private var loadedWrite = 0
    private var loadedCount = 0

    /** Records an unloaded (idle link) RTT probe in ms. */
    fun recordBaseline(rttMs: Float): Boolean {
        if (!rttMs.isFinite() || rttMs < 0f) return false
        baselineSamples[baselineWrite] = rttMs
        baselineWrite = (baselineWrite + 1) % capacity
        if (baselineCount < capacity) baselineCount++
        return true
    }

    /** Records an RTT probe taken while the stream is pushing [throughputMbps]. */
    fun recordLoaded(rttMs: Float, throughputMbps: Float = 0f): Boolean {
        if (!rttMs.isFinite() || rttMs < 0f) return false
        loadedSamples[loadedWrite] = rttMs
        throughputSamples[loadedWrite] =
            if (throughputMbps.isFinite() && throughputMbps > 0f) throughputMbps else 0f
        loadedWrite = (loadedWrite + 1) % capacity
        if (loadedCount < capacity) loadedCount++
        return true
    }

    val hasBaseline: Boolean get() = baselineCount > 0

    val hasLoaded: Boolean get() = loadedCount > 0

    /** Compares the mean loaded RTT against the mean unloaded baseline RTT. */
    fun report(): BufferbloatReport {
        val baseline = average(baselineSamples, baselineCount)
        val loaded = average(loadedSamples, loadedCount)
        val throughput = positiveAverage(throughputSamples, loadedCount)
        if (baselineCount == 0 || loadedCount == 0) {
            return BufferbloatReport(
                baselineRttMs = baseline,
                loadedRttMs = loaded,
                throughputMbps = throughput,
                hasBaseline = baselineCount > 0,
                hasLoaded = loadedCount > 0,
            )
        }
        val penalty = max(0f, loaded - baseline)
        val grade = BufferbloatGrade.fromPenalty(penalty)
        val detected = grade != BufferbloatGrade.NONE
        val sqm = grade == BufferbloatGrade.MODERATE || grade == BufferbloatGrade.SEVERE
        val penaltyRounded = penalty.roundToInt()
        val throughputRounded = throughput.roundToInt()
        val recommendation = when (grade) {
            BufferbloatGrade.NONE ->
                "No bufferbloat detected — router queue stays responsive under load"
            BufferbloatGrade.MINOR ->
                "Minor queueing (+$penaltyRounded ms under load) — enable router SQM/QoS (CAKE/fq_codel) to keep 120Hz Moonlight smooth"
            BufferbloatGrade.MODERATE ->
                "Router bufferbloat +$penaltyRounded ms under $throughputRounded Mbps load — enable SQM/QoS (CAKE/fq_codel) and cap WAN to ~90%"
            BufferbloatGrade.SEVERE ->
                "Severe router bufferbloat +$penaltyRounded ms under $throughputRounded Mbps load — enable CAKE/fq_codel SQM and limit upload to ~90% of line rate"
        }
        return BufferbloatReport(
            baselineRttMs = baseline,
            loadedRttMs = loaded,
            latencyPenaltyMs = penalty,
            throughputMbps = throughput,
            grade = grade,
            bufferbloatDetected = detected,
            sqmRecommended = sqm,
            hasBaseline = true,
            hasLoaded = true,
            recommendation = recommendation,
        )
    }

    fun reset() {
        baselineWrite = 0
        baselineCount = 0
        loadedWrite = 0
        loadedCount = 0
    }

    private fun average(values: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0f
        for (i in 0 until count) sum += values[i]
        return sum / count
    }

    private fun positiveAverage(values: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0f
        var positive = 0
        for (i in 0 until count) {
            val value = values[i]
            if (value > 0f) {
                sum += value
                positive++
            }
        }
        return if (positive > 0) sum / positive else 0f
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 32
        const val DETECTED_THRESHOLD_MS: Float = 5f
        const val SQM_RECOMMENDED_THRESHOLD_MS: Float = 30f
        const val SEVERE_THRESHOLD_MS: Float = 80f
    }
}

// ── Wi-Fi 7 / 6E / 5 GHz / USB-C tether link analyzer ──────────────────────

enum class LinkBand(val label: String, val centerFrequencyMhz: Int) {
    BAND_2_4_GHZ("2.4 GHz", 2437),
    BAND_5_GHZ("5 GHz", 5180),
    BAND_6_GHZ("6 GHz", 5955),
    WIRED("Wired", 0),
}

enum class LinkTransport(
    val wire: String,
    val label: String,
) {
    WIFI_7("wifi_7", "Wi-Fi 7"),
    WIFI_6E("wifi_6e", "Wi-Fi 6E"),
    WIFI_5GHZ("wifi_5ghz", "Wi-Fi 5 GHz"),
    WIFI_2_4GHZ("wifi_2_4ghz", "Wi-Fi 2.4 GHz"),
    USB_C_TETHER("usb_c_tether", "USB-C Tether"),
    ;

    val isWifi: Boolean get() = this != USB_C_TETHER

    companion object {
        /** Infers the PHY generation from band, channel width and negotiated PHY rate. */
        fun infer(band: LinkBand, channelWidthMhz: Int, linkSpeedMbps: Int): LinkTransport = when (band) {
            LinkBand.BAND_2_4_GHZ -> WIFI_2_4GHZ
            LinkBand.BAND_5_GHZ -> WIFI_5GHZ
            LinkBand.BAND_6_GHZ -> if (channelWidthMhz >= 320 || linkSpeedMbps >= 2882) WIFI_7 else WIFI_6E
            LinkBand.WIRED -> USB_C_TETHER
        }
    }
}

/**
 * Radio/wired link telemetry for the headset's active uplink. RSSI is dBm
 * (negative; closer to 0 is stronger), link speed is the negotiated PHY rate
 * in Mbps, channel width is MHz and [band]/[frequencyMhz] identify the channel.
 */
data class LinkTransportProfile(
    val transport: LinkTransport = LinkTransport.WIFI_6E,
    val rssiDbm: Int = -55,
    val linkSpeedMbps: Int = 2401,
    val channelWidthMhz: Int = 160,
    val band: LinkBand = LinkBand.BAND_6_GHZ,
    val frequencyMhz: Int = band.centerFrequencyMhz,
    val targetBitrateMbps: Int = 80,
    val targetRefreshHz: Int = 120,
) {
    val isTether: Boolean get() = transport == LinkTransport.USB_C_TETHER

    /** 0..100 signal strength mapped from the -100..-30 dBm Wi-Fi range. */
    val signalPercent: Int
        get() = if (isTether) 100 else ((rssiDbm + 100).coerceIn(0, 70) * 100 / 70)

    val bandwidthLabel: String
        get() = if (isTether) {
            "$linkSpeedMbps Mbps wired"
        } else {
            "$linkSpeedMbps Mbps · ${channelWidthMhz} MHz · ${band.label}"
        }

    companion object {
        /** Builds a Wi-Fi profile and infers the matching PHY generation. */
        fun wifi(
            band: LinkBand,
            rssiDbm: Int,
            linkSpeedMbps: Int,
            channelWidthMhz: Int,
            targetBitrateMbps: Int = 80,
            targetRefreshHz: Int = 120,
        ): LinkTransportProfile {
            val inferred = if (band == LinkBand.WIRED) {
                LinkTransport.USB_C_TETHER
            } else {
                LinkTransport.infer(band, channelWidthMhz, linkSpeedMbps)
            }
            return LinkTransportProfile(
                transport = inferred,
                rssiDbm = rssiDbm,
                linkSpeedMbps = linkSpeedMbps,
                channelWidthMhz = channelWidthMhz,
                band = band,
                frequencyMhz = band.centerFrequencyMhz,
                targetBitrateMbps = targetBitrateMbps,
                targetRefreshHz = targetRefreshHz,
            )
        }

        /** Builds a wired USB-C tether profile (no radio metrics). */
        fun usbCTether(
            linkSpeedMbps: Int = 1000,
            targetBitrateMbps: Int = 80,
            targetRefreshHz: Int = 120,
        ): LinkTransportProfile = LinkTransportProfile(
            transport = LinkTransport.USB_C_TETHER,
            rssiDbm = 0,
            linkSpeedMbps = linkSpeedMbps,
            channelWidthMhz = 0,
            band = LinkBand.WIRED,
            frequencyMhz = 0,
            targetBitrateMbps = targetBitrateMbps,
            targetRefreshHz = targetRefreshHz,
        )
    }
}

/** Actionable spatial-HUD verdict for the current link transport. */
data class LinkAnalysis(
    val profile: LinkTransportProfile,
    val qualityScore: Int,
    val latencyEstimateMs: Float,
    val supports120HzMoonlight: Boolean,
    val recommendedTransport: LinkTransport,
    val tips: List<String>,
) {
    val gradeLabel: String
        get() = when {
            qualityScore >= 85 -> "TOURNAMENT"
            qualityScore >= 70 -> "COMPETITIVE"
            qualityScore >= 50 -> "PLAYABLE"
            qualityScore >= 30 -> "DEGRADED"
            else -> "UNSTABLE"
        }

    val primaryTip: String
        get() = tips.firstOrNull() ?: "Link is ready for 120Hz Moonlight"
}

object LinkTransportAnalyzer {
    const val RSSI_MIN_DBM: Int = -68
    const val TETHER_MIN_MBPS: Int = 100
    const val SQM_RECOMMENDATION_DB: Int = -70

    /** Analyzes radio/wired telemetry and produces ordered, actionable HUD tips. */
    fun analyze(profile: LinkTransportProfile): LinkAnalysis {
        val isTether = profile.isTether
        val tips = ArrayList<String>(4)
        when (profile.transport) {
            LinkTransport.WIFI_2_4GHZ -> {
                tips += "Switch from 2.4 GHz to 6 GHz / Wi-Fi 7 for 120Hz Moonlight"
                tips += "2.4 GHz shares airtime with Bluetooth controllers — move to 5/6 GHz or USB-C tether"
            }
            LinkTransport.WIFI_5GHZ -> {
                tips += "Upgrade from 5 GHz to Wi-Fi 6E / Wi-Fi 7 (6 GHz) for 120Hz Moonlight"
                if (profile.channelWidthMhz < 80) {
                    tips += "Widen the 5 GHz channel from ${profile.channelWidthMhz} MHz to 80/160 MHz"
                }
            }
            LinkTransport.WIFI_6E -> {
                if (profile.channelWidthMhz < 160) {
                    tips += "Set the 6 GHz channel width to 160 MHz for 120Hz Moonlight"
                }
            }
            LinkTransport.WIFI_7 -> {
                if (profile.channelWidthMhz < 160) {
                    tips += "Enable 160/320 MHz channel width to unlock Wi-Fi 7 throughput"
                }
            }
            LinkTransport.USB_C_TETHER -> {
                if (profile.linkSpeedMbps < TETHER_MIN_MBPS) {
                    tips += "USB-C tether negotiated at ${profile.linkSpeedMbps} Mbps — reseat the hub/adapter for gigabit"
                } else if (profile.linkSpeedMbps < 1000) {
                    tips += "USB-C tether at ${profile.linkSpeedMbps} Mbps — reseat the hub/adapter for gigabit if available"
                }
            }
        }
        if (!isTether && profile.rssiDbm < RSSI_MIN_DBM) {
            tips += "Move closer to the router or add a mesh node — RSSI ${profile.rssiDbm} dBm is below $RSSI_MIN_DBM dBm"
        }
        if (!isTether) {
            val neededForTips = maxOf(300, profile.targetBitrateMbps * 3)
            if (profile.linkSpeedMbps < neededForTips && profile.transport != LinkTransport.WIFI_2_4GHZ) {
                tips += "Link speed ${profile.linkSpeedMbps} Mbps is below the $neededForTips Mbps headroom needed for " +
                    "${profile.targetBitrateMbps} Mbps / ${profile.targetRefreshHz}Hz streaming"
            }
        }
        if (tips.isEmpty()) {
            tips += when (profile.transport) {
                LinkTransport.WIFI_7 ->
                    "Wi-Fi 7 ${profile.band.label} ${profile.channelWidthMhz} MHz is tournament-grade — lock 120Hz Moonlight to this AP"
                LinkTransport.WIFI_6E ->
                    "Wi-Fi 6E ${profile.band.label} ${profile.channelWidthMhz} MHz is tournament-ready — pin 120Hz Moonlight to this AP"
                LinkTransport.USB_C_TETHER ->
                    "USB-C tether is optimal for 120Hz Moonlight — wired beats Wi-Fi for jitter"
                else -> "Link is ready for 120Hz Moonlight"
            }
        }

        val signalOk = isTether || profile.rssiDbm >= RSSI_MIN_DBM
        val linkOk = if (isTether) {
            profile.linkSpeedMbps >= TETHER_MIN_MBPS
        } else {
            profile.linkSpeedMbps >= maxOf(300, profile.targetBitrateMbps * 3)
        }
        val bandOk = isTether || profile.band != LinkBand.BAND_2_4_GHZ
        val supports = signalOk && linkOk && bandOk

        val recommended = when (profile.transport) {
            LinkTransport.WIFI_2_4GHZ, LinkTransport.WIFI_5GHZ -> LinkTransport.WIFI_7
            else -> profile.transport
        }

        return LinkAnalysis(
            profile = profile,
            qualityScore = qualityScore(profile),
            latencyEstimateMs = latencyEstimateMs(profile),
            supports120HzMoonlight = supports,
            recommendedTransport = recommended,
            tips = tips,
        )
    }

    private fun qualityScore(profile: LinkTransportProfile): Int {
        val base = when (profile.transport) {
            LinkTransport.USB_C_TETHER -> 96f
            LinkTransport.WIFI_7 -> 92f
            LinkTransport.WIFI_6E -> 84f
            LinkTransport.WIFI_5GHZ -> 62f
            LinkTransport.WIFI_2_4GHZ -> 24f
        }
        val rssiPenalty = if (profile.isTether) 0f else max(0f, -50f - profile.rssiDbm.toFloat()) * 1.1f
        val widthAdjust = when {
            profile.isTether -> 0f
            profile.channelWidthMhz >= 320 -> 4f
            profile.channelWidthMhz >= 160 -> 2f
            profile.channelWidthMhz >= 80 -> 0f
            profile.channelWidthMhz >= 40 -> -6f
            else -> -10f
        }
        val linkNeeded = if (profile.isTether) 1000 else maxOf(300, profile.targetBitrateMbps * 3)
        val speedPenalty = if (profile.isTether) {
            when {
                profile.linkSpeedMbps < TETHER_MIN_MBPS -> 40f
                profile.linkSpeedMbps < 1000 -> 5f
                else -> 0f
            }
        } else if (profile.linkSpeedMbps < linkNeeded) {
            ((linkNeeded - profile.linkSpeedMbps).toFloat() / linkNeeded.toFloat() * 30f).coerceAtMost(30f)
        } else {
            0f
        }
        return (base - rssiPenalty + widthAdjust - speedPenalty).roundToInt().coerceIn(0, 100)
    }

    private fun latencyEstimateMs(profile: LinkTransportProfile): Float {
        if (profile.isTether) {
            return when {
                profile.linkSpeedMbps >= 1000 -> 0.8f
                profile.linkSpeedMbps >= TETHER_MIN_MBPS -> 1.8f
                else -> 4.5f
            }
        }
        val base = when (profile.transport) {
            LinkTransport.WIFI_7 -> 2.5f
            LinkTransport.WIFI_6E -> 3.5f
            LinkTransport.WIFI_5GHZ -> 5.5f
            LinkTransport.WIFI_2_4GHZ -> 12f
            LinkTransport.USB_C_TETHER -> 0.8f
        }
        val signalPenalty = max(0f, -55f - profile.rssiDbm.toFloat()) * 0.12f
        val widthPenalty = when {
            profile.channelWidthMhz >= 160 -> 0f
            profile.channelWidthMhz >= 80 -> 0.3f
            profile.channelWidthMhz >= 40 -> 1f
            else -> 2f
        }
        return base + signalPenalty + widthPenalty
    }
}

// ── Zero-allocation rolling probe window ───────────────────────────────────

/**
 * Fixed-capacity ring buffer of the last [capacity] network probes.
 *
 * The hot path ([record]) only touches preallocated primitive arrays and never
 * allocates. Each slot stores RTT (ms), the RFC 3550 smoothed interarrival
 * jitter at that sample (ms), packet sequence number and arrival timestamp.
 *
 * Jitter follows RFC 3550 §6.4.1:
 *   D(i) = |RTT(i) - RTT(i-1)|                       (transit-time delta, ms)
 *   J(i) = J(i-1) + (|D(i)| - J(i-1)) / 16
 *
 * Sequence tracking detects duplicates (same seq still inside the 120-sample
 * window), out-of-order arrivals (unique seq below the highest seen) and losses
 * (gaps ahead of the highest seen, recovered when a late packet arrives within
 * the window). [burstLossMaxStreak] is the largest consecutive missing run.
 */
class RollingProbeWindow(
    val capacity: Int = EsportsNetworkDiagnostics.WINDOW_CAPACITY,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val rttSamples = FloatArray(capacity)
    private val jitterSamples = FloatArray(capacity)
    private val sequenceSamples = IntArray(capacity)
    private val arrivalSamples = LongArray(capacity)
    private val sortScratch = FloatArray(capacity)
    private val missingSeq = IntArray(capacity) { NO_SEQ }

    private var writeIndex = 0

    var count: Int = 0
        private set

    var receivedPackets: Int = 0
        private set

    var lostPackets: Int = 0
        private set

    var duplicatePackets: Int = 0
        private set

    var outOfOrderPackets: Int = 0
        private set

    var burstLossMaxStreak: Int = 0
        private set

    var currentJitterMs: Float = 0f
        private set

    private var hasLastRtt = false
    private var lastRttMs = 0f
    private var hasSeq = false
    private var highestSeq = 0

    /**
     * Records one probe. Returns false (and leaves the window untouched) for
     * non-finite or negative RTTs.
     */
    fun record(rttMs: Float, seq: Int, arrivalMs: Long = 0L): Boolean {
        if (!rttMs.isFinite() || rttMs < 0f) return false
        val rtt = rttMs.coerceAtMost(EsportsNetworkDiagnostics.MAX_RTT_MS)

        // RFC 3550 interarrival jitter from consecutive RTT transit deltas.
        if (hasLastRtt) {
            val delta = abs(rtt - lastRttMs)
            currentJitterMs += (delta - currentJitterMs) / 16f
        }
        lastRttMs = rtt
        hasLastRtt = true

        trackSequence(seq)

        rttSamples[writeIndex] = rtt
        jitterSamples[writeIndex] = currentJitterMs
        sequenceSamples[writeIndex] = seq
        arrivalSamples[writeIndex] = arrivalMs
        writeIndex = (writeIndex + 1) % capacity
        if (count < capacity) count++
        return true
    }

    private fun trackSequence(seq: Int) {
        // Duplicate = same sequence still present in the rolling sample window.
        var duplicate = false
        for (i in 0 until count) {
            if (sequenceSamples[i] == seq) {
                duplicate = true
                break
            }
        }
        if (duplicate) {
            duplicatePackets++
            return
        }
        val seqLong = seq.toLong()
        if (!hasSeq) {
            hasSeq = true
            highestSeq = seq
            receivedPackets++
            return
        }
        when {
            seq > highestSeq -> {
                val gap = seqLong - highestSeq.toLong() - 1L
                if (gap > 0L) {
                    lostPackets = (lostPackets.toLong() + gap).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    val markStart = if (gap > capacity) {
                        seqLong - capacity.toLong()
                    } else {
                        highestSeq.toLong() + 1L
                    }
                    var missing = markStart
                    while (missing < seqLong) {
                        missingSeq[slotOf(missing.toInt())] = missing.toInt()
                        missing++
                    }
                    val gapInt = gap.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    if (gapInt > burstLossMaxStreak) burstLossMaxStreak = gapInt
                }
                highestSeq = seq
                receivedPackets++
            }
            seq == highestSeq -> {
                // Highest seq already scrolled out of the sample window: still a dup.
                duplicatePackets++
            }
            else -> {
                outOfOrderPackets++
                receivedPackets++
                val slot = slotOf(seq)
                if (missingSeq[slot] == seq) {
                    missingSeq[slot] = NO_SEQ
                    if (lostPackets > 0) lostPackets--
                }
            }
        }
    }

    private fun slotOf(seq: Int): Int {
        val mod = seq % capacity
        return if (mod < 0) mod + capacity else mod
    }

    fun currentRttMs(): Float {
        if (count == 0) return 0f
        val index = ((writeIndex - 1) % capacity + capacity) % capacity
        return rttSamples[index]
    }

    fun averageRttMs(): Float = averageOf(rttSamples)

    fun minRttMs(): Float {
        if (count == 0) return 0f
        var result = rttSamples[0]
        for (i in 1 until count) {
            if (rttSamples[i] < result) result = rttSamples[i]
        }
        return result
    }

    fun maxRttMs(): Float {
        if (count == 0) return 0f
        var result = rttSamples[0]
        for (i in 1 until count) {
            if (rttSamples[i] > result) result = rttSamples[i]
        }
        return result
    }

    fun averageJitterMs(): Float = averageOf(jitterSamples)

    fun maxJitterMs(): Float {
        if (count == 0) return 0f
        var result = jitterSamples[0]
        for (i in 1 until count) {
            if (jitterSamples[i] > result) result = jitterSamples[i]
        }
        return result
    }

    /**
     * Nearest-rank RTT percentile in ms (p50 / p95 / p99). Uses the preallocated
     * [sortScratch] buffer so it allocates nothing.
     */
    fun percentileRtt(percentile: Float): Float {
        if (count == 0) return 0f
        for (i in 0 until count) sortScratch[i] = rttSamples[i]
        Arrays.sort(sortScratch, 0, count)
        val p = if (percentile.isFinite()) percentile.coerceIn(0f, 100f) else 0f
        val rank = ceil((p.toDouble() * count) / 100.0 - 1e-9).toInt().coerceIn(1, count)
        return sortScratch[rank - 1]
    }

    /** Lost packets as a fraction of expected (received unique + lost) packets. */
    fun packetLossPercent(): Float {
        val total = receivedPackets.toLong() + lostPackets.toLong()
        if (total <= 0L) return 0f
        return (lostPackets.toDouble() / total.toDouble() * 100.0).toFloat()
    }

    /**
     * Builds an oldest→newest min-max normalized (0..1) sparkline of the most
     * recent [points] samples. A flat series is centered at 0.5; empty windows
     * or non-positive [points] return an empty array.
     */
    fun sparkline(points: Int, useJitter: Boolean = false): FloatArray {
        if (points <= 0 || count == 0) return FloatArray(0)
        val n = minOf(points, count)
        val out = FloatArray(n)
        val source = if (useJitter) jitterSamples else rttSamples
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        for (k in 0 until n) {
            val value = source[ringIndex(writeIndex - n + k)]
            out[k] = value
            if (value < min) min = value
            if (value > max) max = value
        }
        val range = max - min
        if (range <= 1e-6f) {
            out.fill(0.5f)
            return out
        }
        for (k in 0 until n) {
            out[k] = ((out[k] - min) / range).coerceIn(0f, 1f)
        }
        return out
    }

    private fun ringIndex(offset: Int): Int {
        val mod = offset % capacity
        return if (mod < 0) mod + capacity else mod
    }

    private fun averageOf(values: FloatArray): Float {
        if (count == 0) return 0f
        var sum = 0f
        for (i in 0 until count) sum += values[i]
        return sum / count
    }

    fun reset() {
        writeIndex = 0
        count = 0
        receivedPackets = 0
        lostPackets = 0
        duplicatePackets = 0
        outOfOrderPackets = 0
        burstLossMaxStreak = 0
        currentJitterMs = 0f
        hasLastRtt = false
        lastRttMs = 0f
        hasSeq = false
        highestSeq = 0
        missingSeq.fill(NO_SEQ)
    }

    private companion object {
        const val NO_SEQ: Int = Int.MIN_VALUE
    }
}

// ── Diagnostics snapshot + engine ───────────────────────────────────────────

/** Immutable telemetry snapshot emitted by [EsportsNetworkDiagnostics.state]. */
data class NetworkDiagnosticsSnapshot(
    val sampleCount: Int = 0,
    val windowCapacity: Int = EsportsNetworkDiagnostics.WINDOW_CAPACITY,
    val currentRttMs: Float = 0f,
    val avgRttMs: Float = 0f,
    val minRttMs: Float = 0f,
    val maxRttMs: Float = 0f,
    val p50RttMs: Float = 0f,
    val p95RttMs: Float = 0f,
    val p99RttMs: Float = 0f,
    val smoothedJitterMs: Float = 0f,
    val avgJitterMs: Float = 0f,
    val maxJitterMs: Float = 0f,
    val receivedPackets: Int = 0,
    val lostPackets: Int = 0,
    val duplicatePackets: Int = 0,
    val outOfOrderPackets: Int = 0,
    val packetLossPercent: Float = 0f,
    val burstLossMaxStreak: Int = 0,
    val mos: Float = 1f,
    val grade: GamingMosGrade = GamingMosGrade.F_UNSTABLE,
    val bufferbloat: BufferbloatReport = BufferbloatReport(),
    val link: LinkAnalysis? = null,
    val streamThroughputMbps: Float = 0f,
    val updatedAtMillis: Long = 0L,
) {
    val hasSamples: Boolean get() = sampleCount > 0

    val isTournamentReady: Boolean
        get() = sampleCount > 0 &&
            grade == GamingMosGrade.S_TOURNAMENT &&
            !bufferbloat.bufferbloatDetected

    val lossPercentLabel: String get() = "${(packetLossPercent * 10f).roundToInt() / 10f}%"
}

/**
 * Esports Network Diagnostics, Jitter & Bufferbloat Telemetry Engine for the
 * XREAL Aura additive-optics HUD.
 *
 * Owns:
 *  - a zero-allocation 120-sample rolling probe window (RTT, RFC 3550 jitter,
 *    sequence tracking with loss / out-of-order / duplicate detection),
 *  - exact nearest-rank p50/p95/p99 RTT percentiles, packet-loss % and burst
 *    loss streak,
 *  - ITU-T E-Model derived Gaming MOS (1.0..5.0) and esports grade,
 *  - unloaded-vs-loaded bufferbloat detection with router SQM/QoS advice,
 *  - Wi-Fi 7 / 6E / 5 GHz / USB-C tether link analysis with HUD tips,
 *  - min-max normalized sparkline builder for the additive HUD overlay.
 */
class EsportsNetworkDiagnostics(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val windowCapacity: Int = WINDOW_CAPACITY,
    private val loadedThroughputThresholdMbps: Float = LOADED_THROUGHPUT_THRESHOLD_MBPS,
) {
    private val window = RollingProbeWindow(windowCapacity)
    private val bufferbloatDetector = BufferbloatDetector()
    private var linkAnalysis: LinkAnalysis? = null
    private var streamThroughputMbps = 0f

    private val _state = MutableStateFlow(NetworkDiagnosticsSnapshot(windowCapacity = windowCapacity))
    val state: StateFlow<NetworkDiagnosticsSnapshot> = _state

    val current: NetworkDiagnosticsSnapshot get() = _state.value

    val probeWindow: RollingProbeWindow get() = window

    /**
     * Records a probe with hardware timestamp [atMillis] (defaults to [clock]).
     * When [throughputMbps] is supplied it is also routed into the bufferbloat
     * detector: >= [loadedThroughputThresholdMbps] counts as loaded, otherwise
     * as an unloaded baseline.
     */
    fun recordProbe(
        rttMs: Float,
        seq: Int,
        throughputMbps: Float = 0f,
        atMillis: Long = clock(),
    ): NetworkDiagnosticsSnapshot = synchronized(this) {
        if (!window.record(rttMs, seq, atMillis)) {
            current
        } else {
            val throughput = if (throughputMbps.isFinite() && throughputMbps > 0f) throughputMbps else 0f
            if (throughput > 0f) {
                streamThroughputMbps = if (streamThroughputMbps <= 0f) {
                    throughput
                } else {
                    streamThroughputMbps * 0.7f + throughput * 0.3f
                }
                val clampedRtt = rttMs.coerceAtMost(MAX_RTT_MS)
                if (throughput >= loadedThroughputThresholdMbps) {
                    bufferbloatDetector.recordLoaded(clampedRtt, throughput)
                } else {
                    bufferbloatDetector.recordBaseline(clampedRtt)
                }
            }
            publish(atMillis)
        }
    }

    /** Records an explicit unloaded baseline RTT sample for bufferbloat detection. */
    fun recordBaselineRtt(
        rttMs: Float,
        atMillis: Long = clock(),
    ): NetworkDiagnosticsSnapshot = synchronized(this) {
        bufferbloatDetector.recordBaseline(rttMs)
        publish(atMillis)
    }

    /** Records an explicit loaded RTT sample + throughput for bufferbloat detection. */
    fun recordLoadedRtt(
        rttMs: Float,
        throughputMbps: Float,
        atMillis: Long = clock(),
    ): NetworkDiagnosticsSnapshot = synchronized(this) {
        if (bufferbloatDetector.recordLoaded(rttMs, throughputMbps)) {
            val throughput = if (throughputMbps.isFinite() && throughputMbps > 0f) throughputMbps else 0f
            if (throughput > 0f) {
                streamThroughputMbps = if (streamThroughputMbps <= 0f) {
                    throughput
                } else {
                    streamThroughputMbps * 0.7f + throughput * 0.3f
                }
            }
        }
        publish(atMillis)
    }

    /** Pure link analysis without mutating engine state. */
    fun analyzeLink(profile: LinkTransportProfile): LinkAnalysis =
        LinkTransportAnalyzer.analyze(profile)

    /** Analyzes the active link profile and publishes the verdict to [state]. */
    fun updateLinkProfile(
        profile: LinkTransportProfile,
        atMillis: Long = clock(),
    ): LinkAnalysis = synchronized(this) {
        val analysis = LinkTransportAnalyzer.analyze(profile)
        linkAnalysis = analysis
        publish(atMillis)
        analysis
    }

    fun clearLinkProfile(atMillis: Long = clock()): NetworkDiagnosticsSnapshot = synchronized(this) {
        linkAnalysis = null
        publish(atMillis)
    }

    /**
     * Builds an oldest→newest min-max normalized (0..1) RTT sparkline of the
     * most recent [points] probes for the additive-optics HUD overlay.
     */
    fun sparklineNormalized(points: Int = DEFAULT_SPARKLINE_POINTS): FloatArray = synchronized(this) {
        window.sparkline(points, useJitter = false)
    }

    /** Same as [sparklineNormalized] but over the smoothed jitter series. */
    fun jitterSparklineNormalized(points: Int = DEFAULT_SPARKLINE_POINTS): FloatArray = synchronized(this) {
        window.sparkline(points, useJitter = true)
    }

    fun reset(atMillis: Long = clock()): NetworkDiagnosticsSnapshot = synchronized(this) {
        window.reset()
        bufferbloatDetector.reset()
        streamThroughputMbps = 0f
        linkAnalysis = null
        val snapshot = buildSnapshot(atMillis)
        _state.value = snapshot
        snapshot
    }

    private fun publish(atMillis: Long): NetworkDiagnosticsSnapshot {
        val snapshot = buildSnapshot(atMillis)
        _state.value = snapshot
        return snapshot
    }

    private fun buildSnapshot(atMillis: Long): NetworkDiagnosticsSnapshot {
        val sampleCount = window.count
        val p95 = if (sampleCount == 0) 0f else window.percentileRtt(95f)
        val p50 = if (sampleCount == 0) 0f else window.percentileRtt(50f)
        val p99 = if (sampleCount == 0) 0f else window.percentileRtt(99f)
        val jitter = window.currentJitterMs
        val lossPercent = window.packetLossPercent()
        val mos = if (sampleCount == 0) {
            1f
        } else {
            computeGamingMos(p95, jitter, lossPercent)
        }
        return NetworkDiagnosticsSnapshot(
            sampleCount = sampleCount,
            windowCapacity = windowCapacity,
            currentRttMs = window.currentRttMs(),
            avgRttMs = window.averageRttMs(),
            minRttMs = window.minRttMs(),
            maxRttMs = window.maxRttMs(),
            p50RttMs = p50,
            p95RttMs = p95,
            p99RttMs = p99,
            smoothedJitterMs = jitter,
            avgJitterMs = window.averageJitterMs(),
            maxJitterMs = window.maxJitterMs(),
            receivedPackets = window.receivedPackets,
            lostPackets = window.lostPackets,
            duplicatePackets = window.duplicatePackets,
            outOfOrderPackets = window.outOfOrderPackets,
            packetLossPercent = lossPercent,
            burstLossMaxStreak = window.burstLossMaxStreak,
            mos = mos,
            grade = GamingMosGrade.fromMos(mos),
            bufferbloat = bufferbloatDetector.report(),
            link = linkAnalysis,
            streamThroughputMbps = streamThroughputMbps,
            updatedAtMillis = atMillis,
        )
    }

    companion object {
        const val WINDOW_CAPACITY: Int = 120
        const val DEFAULT_SPARKLINE_POINTS: Int = 40
        const val LOADED_THROUGHPUT_THRESHOLD_MBPS: Float = 10f
        const val MAX_RTT_MS: Float = 10_000f

        /**
         * Gaming MOS from the ITU-T E-Model (G.107):
         *   d_eff = 3·p95Rtt + 4·jitter + 10 ms   (esports-weighted interactive delay)
         *   Id    = 0.024·d_eff + 0.11·max(0, d_eff - 177.3)
         *   Ie    = 30·ln(1 + 10·loss)
         *   Ij    = 0.04·jitter
         *   R     = clamp(93.2 - Id - Ie - Ij, 0, 100)
         *   MOS   = 1 + 0.035R + 7e-6·R·(R-60)·(100-R), clamped to 1.0..5.0
         *
         * The standard E-Model tops out at 4.5 at R=100; the clamp keeps the
         * Gaming MOS contract inside 1.0..5.0 for extreme/sparse inputs.
         */
        fun computeGamingMos(p95RttMs: Float, jitterMs: Float, lossPercent: Float): Float {
            val rtt = if (p95RttMs.isFinite()) p95RttMs.coerceIn(0f, MAX_RTT_MS) else 0f
            val jitter = if (jitterMs.isFinite()) jitterMs.coerceIn(0f, MAX_RTT_MS) else 0f
            val loss = if (lossPercent.isFinite()) lossPercent.coerceIn(0f, 100f) else 0f
            val effectiveDelayMs = rtt * 3f + jitter * 4f + 10f
            val id = 0.024f * effectiveDelayMs + 0.11f * max(0f, effectiveDelayMs - 177.3f)
            val lossFraction = loss / 100f
            val ie = 30f * ln(1f + 10f * lossFraction)
            val ij = 0.04f * jitter
            val r = (93.2f - id - ie - ij).coerceIn(0f, 100f)
            val mos = when {
                r <= 0f -> 1f
                r >= 100f -> 4.5f
                else -> 1f + 0.035f * r + r * (r - 60f) * (100f - r) * 7e-6f
            }
            return mos.coerceIn(1f, 5f)
        }

        fun gradeForMos(mos: Float): GamingMosGrade = GamingMosGrade.fromMos(mos)
    }
}
