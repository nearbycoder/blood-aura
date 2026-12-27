package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlin.math.max
import kotlin.math.roundToInt

// ── Stream codecs + providers ────────────────────────────────────────────────

/** Video codecs negotiated by cloud gaming apps, ordered most→least efficient. */
@Serializable
enum class CloudStreamCodec(
    val wire: String,
    val label: String,
    val bitrateEfficiency: Float,
) {
    AV1("av1", "AV1", 1.25f),
    HEVC("hevc", "HEVC / H.265", 1.10f),
    H264("h264", "H.264", 1.00f),
    ;

    companion object {
        fun fromWire(raw: String?): CloudStreamCodec? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/**
 * The five major cloud / remote gaming ecosystems supported by Blood Aura.
 *
 * Each provider carries its own stream ceiling (up to the Aura native
 * 1920×1200 @ 120 Hz panel), HDR10 support, codec preference order, app
 * deep-link URI, install package and PWA web fallback when the native app is
 * unavailable on the XREAL Aura Android XR device.
 */
@Serializable
enum class CloudGamingProvider(
    val wire: String,
    val label: String,
    val shortLabel: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Int,
    val hdr10Supported: Boolean,
    val supportedCodecs: List<CloudStreamCodec>,
    val deepLinkUri: String,
    val pwaFallbackUrl: String,
    val packageName: String,
    val accentArgb: Long,
    val planLabel: String,
    val maxBitrateKbps: Int,
    val latencyBudgetMs: Int,
    val queueSlotSeconds: Int,
    val idleTimeoutSeconds: Int,
    val directConnect: Boolean = false,
) {
    XBOX_CLOUD_GAMING(
        wire = "xbox_cloud_gaming",
        label = "Xbox Cloud Gaming",
        shortLabel = "xCloud",
        maxWidth = 1920,
        maxHeight = 1080,
        maxFps = 60,
        hdr10Supported = true,
        supportedCodecs = listOf(CloudStreamCodec.HEVC, CloudStreamCodec.H264),
        deepLinkUri = "xboxcloud://play/launch",
        pwaFallbackUrl = "https://www.xbox.com/play",
        packageName = "com.microsoft.xcloud",
        accentArgb = 0xFF107C10L,
        planLabel = "Game Pass Ultimate",
        maxBitrateKbps = 45_000,
        latencyBudgetMs = 25,
        queueSlotSeconds = 45,
        idleTimeoutSeconds = 600,
    ),
    GEFORCE_NOW_ULTIMATE(
        wire = "geforce_now_ultimate",
        label = "NVIDIA GeForce NOW Ultimate",
        shortLabel = "GeForce NOW",
        maxWidth = 1920,
        maxHeight = 1200,
        maxFps = 120,
        hdr10Supported = true,
        supportedCodecs = listOf(CloudStreamCodec.AV1, CloudStreamCodec.HEVC, CloudStreamCodec.H264),
        deepLinkUri = "geforcenow://launch",
        pwaFallbackUrl = "https://play.geforcenow.com",
        packageName = "com.nvidia.geforcenow",
        accentArgb = 0xFF76B900L,
        planLabel = "Ultimate · RTX 4080 · 120Hz",
        maxBitrateKbps = 75_000,
        latencyBudgetMs = 15,
        queueSlotSeconds = 30,
        idleTimeoutSeconds = 600,
    ),
    STEAM_LINK(
        wire = "steam_link",
        label = "Steam Link",
        shortLabel = "Steam Link",
        maxWidth = 1920,
        maxHeight = 1200,
        maxFps = 120,
        hdr10Supported = true,
        supportedCodecs = listOf(CloudStreamCodec.HEVC, CloudStreamCodec.H264),
        deepLinkUri = "steamlink://connect",
        pwaFallbackUrl = "https://store.steampowered.com/steamlink/about/",
        packageName = "com.valvesoftware.steamlink",
        accentArgb = 0xFF38BDF8L,
        planLabel = "Local / Remote Play · Direct",
        maxBitrateKbps = 100_000,
        latencyBudgetMs = 8,
        queueSlotSeconds = 0,
        idleTimeoutSeconds = 900,
        directConnect = true,
    ),
    PS_REMOTE_PLAY(
        wire = "ps_remote_play",
        label = "PlayStation Remote Play",
        shortLabel = "PS Remote Play",
        maxWidth = 1920,
        maxHeight = 1080,
        maxFps = 60,
        hdr10Supported = true,
        supportedCodecs = listOf(CloudStreamCodec.HEVC, CloudStreamCodec.H264),
        deepLinkUri = "psremoteplay://launch",
        pwaFallbackUrl = "https://remoteplay.dl.playstation.net/portal/en/",
        packageName = "com.playstation.psremoteplay",
        accentArgb = 0xFF0070D1L,
        planLabel = "PS5 / PS4 · Direct",
        maxBitrateKbps = 50_000,
        latencyBudgetMs = 20,
        queueSlotSeconds = 0,
        idleTimeoutSeconds = 900,
        directConnect = true,
    ),
    AMAZON_LUNA(
        wire = "amazon_luna",
        label = "Amazon Luna",
        shortLabel = "Luna",
        maxWidth = 1920,
        maxHeight = 1080,
        maxFps = 60,
        hdr10Supported = false,
        supportedCodecs = listOf(CloudStreamCodec.HEVC, CloudStreamCodec.H264),
        deepLinkUri = "amazonluna://launch",
        pwaFallbackUrl = "https://luna.amazon.com",
        packageName = "com.amazon.luna",
        accentArgb = 0xFF8B5CF6L,
        planLabel = "Luna+ · Cloud Direct",
        maxBitrateKbps = 40_000,
        latencyBudgetMs = 22,
        queueSlotSeconds = 40,
        idleTimeoutSeconds = 600,
    ),
    ;

    val preferredCodec: CloudStreamCodec get() = supportedCodecs.first()

    val maxResolutionLabel: String get() = "${maxWidth}×${maxHeight} @ ${maxFps}Hz"

    val maxBitrateMbps: Int get() = (maxBitrateKbps / 1000f).roundToInt()

    val hasQueue: Boolean get() = !directConnect && queueSlotSeconds > 0

    /** True when the requested stream fits inside this provider's ceiling. */
    fun supports(width: Int, height: Int, fps: Int): Boolean =
        width > 0 && height > 0 && fps > 0 &&
            width <= maxWidth && height <= maxHeight && fps <= maxFps

    fun supportsCodec(codec: CloudStreamCodec): Boolean = codec in supportedCodecs

    /** Picks the best codec this provider can use at the given link quality. */
    fun codecFor(quality: CloudLinkQuality): CloudStreamCodec = when (quality) {
        CloudLinkQuality.EXCELLENT, CloudLinkQuality.GOOD -> preferredCodec
        CloudLinkQuality.FAIR ->
            supportedCodecs.firstOrNull { it != CloudStreamCodec.AV1 } ?: supportedCodecs.last()
        CloudLinkQuality.POOR ->
            supportedCodecs.firstOrNull { it == CloudStreamCodec.H264 } ?: supportedCodecs.last()
    }

    companion object {
        fun fromWire(raw: String?): CloudGamingProvider? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

// ── Regional datacenter catalog ──────────────────────────────────────────────

/**
 * One cloud gaming datacenter / relay endpoint. [baseRttMs] is the provider
 * backbone offset on top of the local access link RTT, and [capacityLoadPercent]
 * models queuing pressure that also feeds the queue ETA estimator.
 */
@Serializable
data class CloudRegion(
    val id: String,
    val provider: CloudGamingProvider,
    val city: String,
    val countryCode: String,
    val endpointHost: String,
    val baseRttMs: Int = 10,
    val healthy: Boolean = true,
    val capacityLoadPercent: Int = 35,
) {
    val displayLabel: String get() = "$city · $countryCode"

    val isSaturated: Boolean get() = capacityLoadPercent >= 90

    fun normalized(): CloudRegion = copy(
        id = id.trim(),
        city = city.trim(),
        countryCode = countryCode.trim().uppercase(),
        endpointHost = endpointHost.trim().lowercase(),
        baseRttMs = baseRttMs.coerceIn(0, 500),
        capacityLoadPercent = capacityLoadPercent.coerceIn(0, 100),
    )
}

/** Built-in regional server catalog covering all five providers. */
object CloudRegionCatalog {
    val REGIONS: List<CloudRegion> = listOf(
        // Xbox Cloud Gaming
        CloudRegion("xcloud-us-east", CloudGamingProvider.XBOX_CLOUD_GAMING, "Ashburn", "US", "eastus.xcloud.microsoft.com", baseRttMs = 18, capacityLoadPercent = 40),
        CloudRegion("xcloud-us-west", CloudGamingProvider.XBOX_CLOUD_GAMING, "San Jose", "US", "westus.xcloud.microsoft.com", baseRttMs = 32, capacityLoadPercent = 35),
        CloudRegion("xcloud-eu-west", CloudGamingProvider.XBOX_CLOUD_GAMING, "Amsterdam", "NL", "westeurope.xcloud.microsoft.com", baseRttMs = 82, capacityLoadPercent = 45),
        CloudRegion("xcloud-jp-east", CloudGamingProvider.XBOX_CLOUD_GAMING, "Tokyo", "JP", "japaneast.xcloud.microsoft.com", baseRttMs = 128, capacityLoadPercent = 30),

        // NVIDIA GeForce NOW Ultimate
        CloudRegion("gfn-us-east", CloudGamingProvider.GEFORCE_NOW_ULTIMATE, "Newark", "US", "us-east-1.geforcenow.nvidia.com", baseRttMs = 15, capacityLoadPercent = 40),
        CloudRegion("gfn-us-central", CloudGamingProvider.GEFORCE_NOW_ULTIMATE, "Dallas", "US", "us-central-1.geforcenow.nvidia.com", baseRttMs = 22, capacityLoadPercent = 35),
        CloudRegion("gfn-us-west", CloudGamingProvider.GEFORCE_NOW_ULTIMATE, "San Jose", "US", "us-west-1.geforcenow.nvidia.com", baseRttMs = 30, capacityLoadPercent = 50),
        CloudRegion("gfn-eu-central", CloudGamingProvider.GEFORCE_NOW_ULTIMATE, "Frankfurt", "DE", "eu-central-1.geforcenow.nvidia.com", baseRttMs = 78, capacityLoadPercent = 45),
        CloudRegion("gfn-ap-northeast", CloudGamingProvider.GEFORCE_NOW_ULTIMATE, "Tokyo", "JP", "ap-northeast-1.geforcenow.nvidia.com", baseRttMs = 122, capacityLoadPercent = 30),

        // Steam Link (local host first, remote relays as failover)
        CloudRegion("steam-link-lan", CloudGamingProvider.STEAM_LINK, "Local PC", "LAN", "steamlink.local", baseRttMs = 2, capacityLoadPercent = 15),
        CloudRegion("steam-link-relay-us-east", CloudGamingProvider.STEAM_LINK, "Relay US-East", "US", "relay-usea.steamlink.valve.net", baseRttMs = 24, capacityLoadPercent = 30),
        CloudRegion("steam-link-relay-eu-west", CloudGamingProvider.STEAM_LINK, "Relay EU-West", "NL", "relay-euw.steamlink.valve.net", baseRttMs = 68, capacityLoadPercent = 25),

        // PlayStation Remote Play
        CloudRegion("psrp-us-east", CloudGamingProvider.PS_REMOTE_PLAY, "New York", "US", "useast.remoteplay.playstation.net", baseRttMs = 20, capacityLoadPercent = 35),
        CloudRegion("psrp-us-west", CloudGamingProvider.PS_REMOTE_PLAY, "Los Angeles", "US", "uswest.remoteplay.playstation.net", baseRttMs = 28, capacityLoadPercent = 30),
        CloudRegion("psrp-eu-west", CloudGamingProvider.PS_REMOTE_PLAY, "London", "GB", "euwest.remoteplay.playstation.net", baseRttMs = 76, capacityLoadPercent = 40),
        CloudRegion("psrp-jp-east", CloudGamingProvider.PS_REMOTE_PLAY, "Tokyo", "JP", "jp.remoteplay.playstation.net", baseRttMs = 118, capacityLoadPercent = 25),

        // Amazon Luna
        CloudRegion("luna-us-east", CloudGamingProvider.AMAZON_LUNA, "N. Virginia", "US", "useast.luna.amazon.com", baseRttMs = 16, capacityLoadPercent = 35),
        CloudRegion("luna-us-west", CloudGamingProvider.AMAZON_LUNA, "Oregon", "US", "uswest.luna.amazon.com", baseRttMs = 30, capacityLoadPercent = 30),
        CloudRegion("luna-eu-west", CloudGamingProvider.AMAZON_LUNA, "Dublin", "IE", "euwest.luna.amazon.com", baseRttMs = 72, capacityLoadPercent = 40),
        CloudRegion("luna-ap-northeast", CloudGamingProvider.AMAZON_LUNA, "Tokyo", "JP", "apnortheast.luna.amazon.com", baseRttMs = 116, capacityLoadPercent = 35),
    )

    fun regionsFor(provider: CloudGamingProvider): List<CloudRegion> =
        REGIONS.filter { it.provider == provider }

    fun byId(regionId: String?): CloudRegion? =
        REGIONS.firstOrNull { it.id == regionId }

    fun idsFor(provider: CloudGamingProvider): List<String> =
        regionsFor(provider).map { it.id }
}

// ── Network readiness + quality scoring ──────────────────────────────────────

/** Snapshot of the current access-link quality in front of the cloud session. */
@Serializable
data class CloudLinkMetrics(
    val rttMs: Float = 20f,
    val jitterMs: Float = 2f,
    val packetLossPct: Float = 0f,
    val downlinkMbps: Float = 100f,
) {
    /** Clamps non-finite / out-of-range input into safe physical bounds. */
    fun normalized(): CloudLinkMetrics = copy(
        rttMs = rttMs.clampFinite(20f, 0f, 2000f),
        jitterMs = jitterMs.clampFinite(2f, 0f, 1000f),
        packetLossPct = packetLossPct.clampFinite(0f, 0f, 100f),
        downlinkMbps = downlinkMbps.clampFinite(100f, 0f, 10_000f),
    )
}

@Serializable
enum class CloudLinkQuality(val label: String) {
    EXCELLENT("Excellent"),
    GOOD("Good"),
    FAIR("Fair"),
    POOR("Poor"),
}

/** Provider-aware recommendation produced by [CloudLinkScorer]. */
@Serializable
data class CloudLinkAssessment(
    val quality: CloudLinkQuality,
    val score: Int,
    val recommendedFps: Int,
    val recommendedBitrateKbps: Int,
    val recommendedDimming: Int,
    val recommendedCodec: CloudStreamCodec,
    val recommendedWidth: Int,
    val recommendedHeight: Int,
    val hdrRecommended: Boolean,
    val latencyBudgetMet: Boolean,
    val headline: String,
) {
    val recommendedResolutionLabel: String get() = "${recommendedWidth}×${recommendedHeight}"
}

/**
 * Turns raw link metrics into an actionable quality grade plus the exact
 * stream profile Blood Aura should negotiate (FPS, bitrate, codec, resolution,
 * HDR and electrochromic dimming level).
 */
object CloudLinkScorer {
    const val SCORE_EXCELLENT: Int = 80
    const val SCORE_GOOD: Int = 60
    const val SCORE_FAIR: Int = 30

    const val DIMMING_EXCELLENT: Int = 4
    const val DIMMING_GOOD: Int = 4
    const val DIMMING_FAIR: Int = 3
    const val DIMMING_POOR: Int = 2

    fun assess(
        provider: CloudGamingProvider,
        rawMetrics: CloudLinkMetrics,
    ): CloudLinkAssessment {
        val metrics = rawMetrics.normalized()
        val rttPenalty = max(0f, metrics.rttMs - 15f) * 0.6f
        val jitterPenalty = max(0f, metrics.jitterMs - 2f) * 0.8f
        val lossPenalty = max(0f, metrics.packetLossPct - 0.2f) * 6f
        val targetDownlinkMbps = provider.maxBitrateKbps / 1000f * 0.35f
        val bandwidthPenalty = if (targetDownlinkMbps <= 0f) {
            0f
        } else {
            val deficit = max(0f, targetDownlinkMbps - metrics.downlinkMbps)
            (deficit / targetDownlinkMbps) * 80f
        }
        val score = (100f - rttPenalty - jitterPenalty - lossPenalty - bandwidthPenalty)
            .roundToInt()
            .coerceIn(0, 100)

        val quality = when {
            score >= SCORE_EXCELLENT -> CloudLinkQuality.EXCELLENT
            score >= SCORE_GOOD -> CloudLinkQuality.GOOD
            score >= SCORE_FAIR -> CloudLinkQuality.FAIR
            else -> CloudLinkQuality.POOR
        }

        val fps = when (quality) {
            CloudLinkQuality.EXCELLENT -> provider.maxFps
            CloudLinkQuality.GOOD -> minOf(provider.maxFps, 90)
            CloudLinkQuality.FAIR, CloudLinkQuality.POOR -> minOf(provider.maxFps, 60)
        }.coerceAtLeast(1)

        val bitrateFactor = when (quality) {
            CloudLinkQuality.EXCELLENT -> 1.0f
            CloudLinkQuality.GOOD -> 0.75f
            CloudLinkQuality.FAIR -> 0.50f
            CloudLinkQuality.POOR -> 0.30f
        }
        val desiredBitrate = (provider.maxBitrateKbps * bitrateFactor).roundToInt()
        val downlinkCap = (metrics.downlinkMbps * 800f).roundToInt()
        val rawBitrate = minOf(desiredBitrate, downlinkCap).coerceAtLeast(0)
        val bitrateKbps = when {
            rawBitrate <= 0 -> 0
            rawBitrate < 500 -> 500
            else -> (rawBitrate / 500) * 500
        }

        val dimming = when (quality) {
            CloudLinkQuality.EXCELLENT -> DIMMING_EXCELLENT
            CloudLinkQuality.GOOD -> DIMMING_GOOD
            CloudLinkQuality.FAIR -> DIMMING_FAIR
            CloudLinkQuality.POOR -> DIMMING_POOR
        }

        val codec = provider.codecFor(quality)

        val width: Int
        val height: Int
        when (quality) {
            CloudLinkQuality.EXCELLENT, CloudLinkQuality.GOOD -> {
                width = provider.maxWidth
                height = provider.maxHeight
            }
            CloudLinkQuality.FAIR -> {
                width = minOf(provider.maxWidth, 1920)
                height = minOf(provider.maxHeight, 1080)
            }
            CloudLinkQuality.POOR -> {
                width = minOf(provider.maxWidth, 1280)
                height = minOf(provider.maxHeight, 720)
            }
        }

        val hdrRecommended = provider.hdr10Supported &&
            (quality == CloudLinkQuality.EXCELLENT || quality == CloudLinkQuality.GOOD) &&
            codec != CloudStreamCodec.H264

        val headline = "${provider.shortLabel} · ${quality.label} · ${fps} FPS · ${bitrateKbps} Kbps · ${codec.label}"

        return CloudLinkAssessment(
            quality = quality,
            score = score,
            recommendedFps = fps,
            recommendedBitrateKbps = bitrateKbps,
            recommendedDimming = dimming,
            recommendedCodec = codec,
            recommendedWidth = width,
            recommendedHeight = height,
            hdrRecommended = hdrRecommended,
            latencyBudgetMet = metrics.rttMs <= provider.latencyBudgetMs,
            headline = headline,
        )
    }
}

// ── Multi-region ranker + failover ───────────────────────────────────────────

/** Ranked datacenter candidate with estimated end-to-end RTT and health. */
@Serializable
data class CloudRegionRoute(
    val region: CloudRegion,
    val estimatedRttMs: Int,
    val score: Int,
    val healthy: Boolean,
)

/** Latency-aware datacenter ranker that exclusively fails over to healthy pops. */
object CloudRegionRanker {
    fun estimateRttMs(metrics: CloudLinkMetrics, region: CloudRegion): Int {
        val normalized = metrics.normalized()
        val loadPenaltyMs = region.capacityLoadPercent.coerceIn(0, 100) / 10
        return normalized.rttMs.roundToInt() + region.baseRttMs.coerceAtLeast(0) + loadPenaltyMs
    }

    fun rank(
        provider: CloudGamingProvider,
        metrics: CloudLinkMetrics,
        regions: List<CloudRegion>,
        excludeRegionIds: Set<String> = emptySet(),
        includeUnhealthy: Boolean = true,
    ): List<CloudRegionRoute> {
        val candidates = regions
            .filter { it.provider == provider && it.id !in excludeRegionIds }
            .filter { includeUnhealthy || it.healthy }
            .map { region ->
                val rtt = estimateRttMs(metrics, region)
                val score = (100f - rtt * 0.8f - region.capacityLoadPercent.coerceIn(0, 100) * 0.2f)
                    .roundToInt()
                    .coerceIn(0, 100)
                CloudRegionRoute(
                    region = region,
                    estimatedRttMs = rtt,
                    score = score,
                    healthy = region.healthy,
                )
            }
        return candidates.sortedWith(
            compareByDescending<CloudRegionRoute> { it.healthy }
                .thenBy { it.estimatedRttMs }
                .thenBy { it.region.capacityLoadPercent }
                .thenBy { it.region.id },
        )
    }

    /** Lowest-RTT healthy datacenter, or null when every pop is unhealthy. */
    fun best(
        provider: CloudGamingProvider,
        metrics: CloudLinkMetrics,
        regions: List<CloudRegion>,
        excludeRegionIds: Set<String> = emptySet(),
    ): CloudRegionRoute? = rank(
        provider = provider,
        metrics = metrics,
        regions = regions,
        excludeRegionIds = excludeRegionIds,
        includeUnhealthy = false,
    ).firstOrNull()

    /**
     * Picks the best healthy pop other than [currentRegionId], modelling
     * automatic failover when the active datacenter degrades.
     */
    fun failover(
        provider: CloudGamingProvider,
        metrics: CloudLinkMetrics,
        regions: List<CloudRegion>,
        currentRegionId: String?,
        extraExcludeIds: Set<String> = emptySet(),
    ): CloudRegionRoute? {
        val exclude = extraExcludeIds.toMutableSet()
        if (currentRegionId != null) exclude += currentRegionId
        return best(provider, metrics, regions, exclude)
    }
}

// ── Queue estimation + session tickets ───────────────────────────────────────

/** Deterministic wait-time estimator based on queue position and pop load. */
object CloudQueueEstimator {
    fun estimateWaitSeconds(
        provider: CloudGamingProvider,
        position: Int,
        region: CloudRegion? = null,
    ): Int {
        if (!provider.hasQueue || position <= 0) return 0
        val loadBonusSeconds = (region?.capacityLoadPercent ?: 40).coerceIn(0, 100) / 12
        return position * provider.queueSlotSeconds + loadBonusSeconds
    }

    /** Formats seconds as `m:ss` for ticket ETA badges. */
    fun formatEta(seconds: Int): String {
        val safe = seconds.coerceAtLeast(0)
        val minutes = safe / 60
        val remainder = safe % 60
        return "%d:%02d".format(minutes, remainder)
    }
}

@Serializable
enum class CloudTicketStatus(val label: String) {
    QUEUED("Queued"),
    READY("Ready"),
    ACTIVE("Active"),
    IDLE_WARNING("Idle warning"),
    DISCONNECTED("Disconnected"),
}

/**
 * Lifecycle of one cloud gaming launch: queue position + ETA → ready → active
 * stream → idle keep-alive warning → auto-disconnect (or user cancel).
 */
@Serializable
data class CloudSessionTicket(
    val id: String,
    val provider: CloudGamingProvider,
    val gameId: String,
    val gameTitle: String,
    val regionId: String,
    val status: CloudTicketStatus = CloudTicketStatus.QUEUED,
    val queuePosition: Int = 0,
    val initialQueuePosition: Int = 0,
    val etaSeconds: Int = 0,
    val initialEtaSeconds: Int = 0,
    val createdAtMillis: Long = 0L,
    val readyAtMillis: Long? = null,
    val startedAtMillis: Long? = null,
    val lastInputAtMillis: Long? = null,
    val idleWarningAtMillis: Long? = null,
    val disconnectedAtMillis: Long? = null,
    val disconnectReason: String? = null,
    val idleTimeoutSeconds: Int = 600,
    val keepAliveWarningLeadSeconds: Int = 60,
    val linkQuality: CloudLinkQuality = CloudLinkQuality.GOOD,
    val recommendedFps: Int = 60,
    val recommendedBitrateKbps: Int = 0,
    val recommendedDimming: Int = 4,
    val recommendedCodec: CloudStreamCodec = CloudStreamCodec.H264,
) {
    val isLive: Boolean
        get() = status == CloudTicketStatus.READY ||
            status == CloudTicketStatus.ACTIVE ||
            status == CloudTicketStatus.IDLE_WARNING

    val isTerminal: Boolean get() = status == CloudTicketStatus.DISCONNECTED

    val isQueued: Boolean get() = status == CloudTicketStatus.QUEUED

    val etaLabel: String get() = CloudQueueEstimator.formatEta(etaSeconds)

    val statusLabel: String
        get() = when (status) {
            CloudTicketStatus.QUEUED -> "Queued #$queuePosition · ETA $etaLabel"
            CloudTicketStatus.READY -> "Ready to launch"
            CloudTicketStatus.ACTIVE -> "Streaming · ${recommendedFps} FPS · ${recommendedCodec.label}"
            CloudTicketStatus.IDLE_WARNING -> "Still playing? Auto-disconnect in ${keepAliveRemainingSeconds()}s"
            CloudTicketStatus.DISCONNECTED -> disconnectReason ?: "Disconnected"
        }

    /** Seconds until the idle auto-disconnect deadline at [nowMillis]. */
    fun idleRemainingSeconds(nowMillis: Long): Int {
        val lastInput = lastInputAtMillis ?: startedAtMillis ?: return idleTimeoutSeconds
        val deadline = lastInput + idleTimeoutSeconds.coerceAtLeast(30) * 1000L
        return ((deadline - nowMillis) / 1000L).coerceAtLeast(0L).toInt()
    }

    /** Seconds left on the keep-alive warning countdown while in IDLE_WARNING. */
    fun keepAliveRemainingSeconds(): Int {
        val lastInput = lastInputAtMillis ?: return idleTimeoutSeconds
        val deadline = lastInput + idleTimeoutSeconds.coerceAtLeast(30) * 1000L
        val now = idleWarningAtMillis ?: return idleTimeoutSeconds
        return ((deadline - now) / 1000L).coerceAtLeast(0L).toInt()
    }

    /** Millis at which the idle warning should fire after the last input. */
    fun idleWarningAtDeadlineMillis(): Long? {
        val lastInput = lastInputAtMillis ?: startedAtMillis ?: return null
        val timeoutMs = idleTimeoutSeconds.coerceAtLeast(30) * 1000L
        val leadMs = keepAliveWarningLeadSeconds.coerceIn(1, idleTimeoutSeconds.coerceAtLeast(30) - 1) * 1000L
        return lastInput + (timeoutMs - leadMs)
    }

    /** Millis at which auto-disconnect should occur after the last input. */
    fun idleExpireAtMillis(): Long? {
        val lastInput = lastInputAtMillis ?: startedAtMillis ?: return null
        return lastInput + idleTimeoutSeconds.coerceAtLeast(30) * 1000L
    }
}

// ── Favorites, recents and launch plans ──────────────────────────────────────

/** A game in the quick-launch / favorites library. */
@Serializable
data class CloudGame(
    val id: String,
    val title: String,
    val provider: CloudGamingProvider,
    val genre: String = "",
    val deepLinkPath: String? = null,
    val lastPlayedAtMillis: Long? = null,
    val accentArgb: Long = provider.accentArgb,
) {
    fun normalized(): CloudGame = copy(
        id = id.trim(),
        title = title.trim().ifEmpty { id.trim() },
        genre = genre.trim(),
        deepLinkPath = deepLinkPath?.trim()?.takeIf { it.isNotEmpty() },
    )
}

/** Completed session summary kept in the recent-sessions carousel. */
@Serializable
data class CloudRecentSession(
    val ticketId: String,
    val provider: CloudGamingProvider,
    val gameId: String,
    val gameTitle: String,
    val regionId: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val durationSeconds: Long,
    val quality: CloudLinkQuality,
    val recommendedFps: Int,
    val recommendedBitrateKbps: Int,
)

/** Record of an automatic region failover. */
@Serializable
data class CloudFailoverEvent(
    val timestampMillis: Long,
    val provider: CloudGamingProvider,
    val fromRegionId: String?,
    val toRegionId: String,
    val reason: String,
)

/**
 * Serialisable quick-launch recipe that can be turned into protocol commands
 * ([SwitchModeCommand], [OpenAppCommand], refresh lock, dimming, gaming profile).
 */
@Serializable
data class CloudQuickLaunchPlan(
    val provider: CloudGamingProvider,
    val gameId: String,
    val gameTitle: String,
    val regionId: String?,
    val targetUri: String,
    val pwaFallbackUrl: String,
    val usePwaFallback: Boolean,
    val windowKind: WindowKind,
    val slot: WindowSlot,
    val widthMeters: Float,
    val aspectRatio: Float,
    val curveDeg: Float,
    val mode: AuraMode,
    val targetWidth: Int,
    val targetHeight: Int,
    val targetFps: Int,
    val targetRefreshHz: Int,
    val recommendedBitrateKbps: Int,
    val recommendedCodec: CloudStreamCodec,
    val recommendedDimming: Int,
    val hdrRecommended: Boolean,
) {
    /** Builds the ordered command batch to launch the game in Hyper Gaming. */
    fun toCommands(): List<AuraCommand> = listOf(
        SwitchModeCommand(mode = mode),
        OpenAppCommand(
            target = targetUri,
            kind = windowKind,
            slot = slot,
            widthMeters = widthMeters,
            aspectRatio = aspectRatio,
            curveDeg = curveDeg,
        ),
        SetRefreshRateCommand(hz = targetRefreshHz),
        SetElectrochromicDimmingCommand(level = recommendedDimming, auto = false),
        GamingProfileCommand(
            dpInEnabled = true,
            lowLatencyMode = true,
            fpsOverlay = true,
            crosshairHud = false,
        ),
    )

    val targetLabel: String
        get() = "${targetWidth}×${targetHeight} @ ${targetFps} FPS · ${recommendedCodec.label}"
}

// ── Hub state ────────────────────────────────────────────────────────────────

/** Observable state of the multi-provider cloud gaming hub. */
@Serializable
data class CloudHubState(
    val preferredProvider: CloudGamingProvider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
    val linkMetrics: CloudLinkMetrics = CloudLinkMetrics(),
    val linkAssessment: CloudLinkAssessment = CloudLinkScorer.assess(
        CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
        CloudLinkMetrics(),
    ),
    val favoriteGames: List<CloudGame> = emptyList(),
    val recentSessions: List<CloudRecentSession> = emptyList(),
    val tickets: List<CloudSessionTicket> = emptyList(),
    val latestTicketId: String? = null,
    val activeTicketId: String? = null,
    val idleWarningTicketId: String? = null,
    val selectedRegionByProvider: Map<String, String> = emptyMap(),
    val lastFailover: CloudFailoverEvent? = null,
    val lastLaunchPlan: CloudQuickLaunchPlan? = null,
    val defaultIdleTimeoutSeconds: Int = DEFAULT_IDLE_TIMEOUT_SECONDS,
    val keepAliveLeadSeconds: Int = DEFAULT_KEEP_ALIVE_LEAD_SECONDS,
) {
    val latestTicket: CloudSessionTicket?
        get() = tickets.firstOrNull { it.id == latestTicketId }

    val activeTicket: CloudSessionTicket?
        get() = tickets.firstOrNull { it.id == activeTicketId }

    val idleWarningTicket: CloudSessionTicket?
        get() = tickets.firstOrNull { it.id == idleWarningTicketId }

    val queuedTickets: List<CloudSessionTicket>
        get() = tickets.filter { it.status == CloudTicketStatus.QUEUED }

    val liveTickets: List<CloudSessionTicket>
        get() = tickets.filter { it.isLive }

    val favoriteCount: Int get() = favoriteGames.size

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_SECONDS: Int = 600
        const val DEFAULT_KEEP_ALIVE_LEAD_SECONDS: Int = 60
        const val MAX_RECENT_SESSIONS: Int = 20
        const val MAX_TICKET_HISTORY: Int = 32
    }
}

// ── Session hub ──────────────────────────────────────────────────────────────

/**
 * Multi-Provider Cloud Gaming Session Hub.
 *
 * Owns provider selection for xCloud / GeForce NOW Ultimate / Steam Link /
 * PS Remote Play / Amazon Luna, network quality scoring, regional latency
 * ranking with automatic failover, queue tickets with ETA tracking, idle
 * keep-alive warnings, the favorites + recent-sessions library, quick-launch
 * command generation and JSON persistence.
 */
class CloudGamingSessionHub(
    private val clock: () -> Long = { System.currentTimeMillis() },
    regionCatalog: List<CloudRegion> = CloudRegionCatalog.REGIONS,
    initialMetrics: CloudLinkMetrics = CloudLinkMetrics(),
    preferredProvider: CloudGamingProvider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
    initialIdleTimeoutSeconds: Int = CloudHubState.DEFAULT_IDLE_TIMEOUT_SECONDS,
    initialKeepAliveLeadSeconds: Int = CloudHubState.DEFAULT_KEEP_ALIVE_LEAD_SECONDS,
) {
    private val regions: MutableList<CloudRegion> =
        (regionCatalog.ifEmpty { CloudRegionCatalog.REGIONS }).map { it.normalized() }.toMutableList()

    private var ticketSequence: Long = 0L

    private val _state = MutableStateFlow(
        run {
            val normalizedMetrics = initialMetrics.normalized()
            val (timeout, lead) = normalizeIdlePolicy(initialIdleTimeoutSeconds, initialKeepAliveLeadSeconds)
            val bestRegion = CloudRegionRanker.best(preferredProvider, normalizedMetrics, regions)
            CloudHubState(
                preferredProvider = preferredProvider,
                linkMetrics = normalizedMetrics,
                linkAssessment = CloudLinkScorer.assess(preferredProvider, normalizedMetrics),
                selectedRegionByProvider = bestRegion?.let { mapOf(preferredProvider.wire to it.region.id) } ?: emptyMap(),
                defaultIdleTimeoutSeconds = timeout,
                keepAliveLeadSeconds = lead,
            )
        },
    )

    val state: StateFlow<CloudHubState> = _state

    val current: CloudHubState get() = _state.value

    /** Snapshot of the live regional catalog including health updates. */
    val regionCatalog: List<CloudRegion> get() = regions.toList()

    private fun update(transform: (CloudHubState) -> CloudHubState): CloudHubState {
        val next = transform(_state.value)
        _state.value = next
        return next
    }

    private fun normalizeIdlePolicy(timeoutSeconds: Int, leadSeconds: Int): Pair<Int, Int> {
        val timeout = timeoutSeconds.coerceIn(MIN_IDLE_TIMEOUT_SECONDS, MAX_IDLE_TIMEOUT_SECONDS)
        val lead = leadSeconds.coerceIn(MIN_KEEP_ALIVE_LEAD_SECONDS, timeout - MIN_KEEP_ALIVE_LEAD_SECONDS)
        return timeout to lead
    }

    // ── Network quality + provider preference ───────────────────────────────

    fun assessLink(
        provider: CloudGamingProvider = _state.value.preferredProvider,
        metrics: CloudLinkMetrics = _state.value.linkMetrics,
    ): CloudLinkAssessment = CloudLinkScorer.assess(provider, metrics)

    fun updateLinkMetrics(metrics: CloudLinkMetrics): CloudHubState = update { state ->
        val normalized = metrics.normalized()
        state.copy(
            linkMetrics = normalized,
            linkAssessment = CloudLinkScorer.assess(state.preferredProvider, normalized),
        )
    }

    fun setPreferredProvider(provider: CloudGamingProvider): CloudHubState = update { state ->
        val selected = state.selectedRegionByProvider.toMutableMap()
        val currentId = selected[provider.wire]
        val currentHealthy = regions.any { it.id == currentId && it.provider == provider && it.healthy }
        if (!currentHealthy) {
            val best = CloudRegionRanker.best(provider, state.linkMetrics, regions)
            if (best != null) selected[provider.wire] = best.region.id
        }
        state.copy(
            preferredProvider = provider,
            linkAssessment = CloudLinkScorer.assess(provider, state.linkMetrics),
            selectedRegionByProvider = selected,
        )
    }

    fun setIdlePolicy(timeoutSeconds: Int, leadSeconds: Int): CloudHubState {
        val (timeout, lead) = normalizeIdlePolicy(timeoutSeconds, leadSeconds)
        return update { it.copy(defaultIdleTimeoutSeconds = timeout, keepAliveLeadSeconds = lead) }
    }

    // ── Regional ranking + failover ─────────────────────────────────────────

    fun regionsFor(provider: CloudGamingProvider): List<CloudRegion> =
        regions.filter { it.provider == provider }

    fun rankRegions(
        provider: CloudGamingProvider = _state.value.preferredProvider,
        metrics: CloudLinkMetrics = _state.value.linkMetrics,
        excludeRegionIds: Set<String> = emptySet(),
        includeUnhealthy: Boolean = true,
    ): List<CloudRegionRoute> = CloudRegionRanker.rank(
        provider = provider,
        metrics = metrics,
        regions = regions,
        excludeRegionIds = excludeRegionIds,
        includeUnhealthy = includeUnhealthy,
    )

    fun selectRegion(
        provider: CloudGamingProvider = _state.value.preferredProvider,
        regionId: String? = null,
    ): CloudRegionRoute? {
        val state = _state.value
        val route = if (regionId == null) {
            CloudRegionRanker.best(provider, state.linkMetrics, regions)
        } else {
            val candidate = regions.filter { it.id == regionId && it.provider == provider }
            CloudRegionRanker.best(provider, state.linkMetrics, candidate)
        } ?: return null
        update { currentState ->
            currentState.copy(
                selectedRegionByProvider = currentState.selectedRegionByProvider + (provider.wire to route.region.id),
            )
        }
        return route
    }

    /**
     * Marks a datacenter healthy/unhealthy. If the degraded pop was selected
     * or serving a live/queued ticket, the hub automatically fails over to the
     * lowest-RTT healthy alternative and re-points affected tickets.
     */
    fun reportRegionHealth(
        regionId: String,
        healthy: Boolean,
        reason: String = if (healthy) "Region recovered" else "Region unhealthy",
        now: Long = clock(),
    ): CloudHubState {
        val index = regions.indexOfFirst { it.id == regionId }
        if (index < 0) return _state.value
        val previous = regions[index]
        if (previous.healthy == healthy) return _state.value
        regions[index] = previous.copy(healthy = healthy)
        if (healthy) return _state.value

        val provider = previous.provider
        val state = _state.value
        val selectedId = state.selectedRegionByProvider[provider.wire]
        val affectedTickets = state.tickets.filter {
            it.provider == provider && it.regionId == regionId && it.status != CloudTicketStatus.DISCONNECTED
        }
        if (selectedId != regionId && affectedTickets.isEmpty()) return _state.value

        val exclude = buildSet {
            add(regionId)
            if (selectedId != null && selectedId != regionId) add(selectedId)
        }
        val replacement = CloudRegionRanker.best(provider, state.linkMetrics, regions, exclude)
        if (replacement == null) {
            // No healthy pop left for this provider; keep tickets but mark region degraded.
            return _state.value
        }
        val event = CloudFailoverEvent(
            timestampMillis = now,
            provider = provider,
            fromRegionId = regionId,
            toRegionId = replacement.region.id,
            reason = reason,
        )
        val updatedTickets = state.tickets.map { ticket ->
            if (ticket.provider == provider && ticket.regionId == regionId && ticket.status != CloudTicketStatus.DISCONNECTED) {
                ticket.copy(regionId = replacement.region.id)
            } else {
                ticket
            }
        }
        val current = _state.value
        _state.value = current.copy(
            selectedRegionByProvider = current.selectedRegionByProvider + (provider.wire to replacement.region.id),
            tickets = updatedTickets,
            lastFailover = event,
        )
        return _state.value
    }

    /**
     * Explicitly moves [provider] to the next best healthy pop, optionally
     * excluding extra region IDs (e.g. user-blocked pops).
     */
    fun failoverActiveRegion(
        provider: CloudGamingProvider = _state.value.preferredProvider,
        excludeRegionIds: Set<String> = emptySet(),
        reason: String = "Manual failover",
        now: Long = clock(),
    ): CloudRegionRoute? {
        val state = _state.value
        val currentRegionId = state.selectedRegionByProvider[provider.wire]
        val route = CloudRegionRanker.failover(
            provider = provider,
            metrics = state.linkMetrics,
            regions = regions,
            currentRegionId = currentRegionId,
            extraExcludeIds = excludeRegionIds,
        ) ?: return null
        val event = CloudFailoverEvent(
            timestampMillis = now,
            provider = provider,
            fromRegionId = currentRegionId,
            toRegionId = route.region.id,
            reason = reason,
        )
        val updatedTickets = state.tickets.map { ticket ->
            if (ticket.provider == provider &&
                ticket.status != CloudTicketStatus.DISCONNECTED &&
                ticket.regionId != route.region.id
            ) {
                ticket.copy(regionId = route.region.id)
            } else {
                ticket
            }
        }
        _state.value = state.copy(
            selectedRegionByProvider = state.selectedRegionByProvider + (provider.wire to route.region.id),
            tickets = updatedTickets,
            lastFailover = event,
        )
        return route
    }

    // ── Queue + session lifecycle ───────────────────────────────────────────

    /**
     * Creates a [CloudSessionTicket] for [game] on [provider]. Direct-connect
     * providers (Steam Link, PS Remote Play) become READY immediately; cloud
     * providers start QUEUED with position + ETA unless [queuePosition] is 0.
     */
    fun enqueueSession(
        provider: CloudGamingProvider,
        game: CloudGame,
        regionId: String? = null,
        queuePosition: Int = 1,
        estimatedWaitSeconds: Int? = null,
        idleTimeoutSeconds: Int = _state.value.defaultIdleTimeoutSeconds,
        keepAliveLeadSeconds: Int = _state.value.keepAliveLeadSeconds,
        now: Long = clock(),
    ): CloudSessionTicket? {
        val state = _state.value
        val requestedRegion = regionId?.let { id -> regions.firstOrNull { it.id == id && it.provider == provider } }
        val requestedHealthy = requestedRegion?.healthy == true
        val chosen = if (requestedHealthy) requestedRegion else {
            CloudRegionRanker.best(provider, state.linkMetrics, regions)?.region
        } ?: return null

        val assessment = CloudLinkScorer.assess(provider, state.linkMetrics)
        val (timeout, lead) = normalizeIdlePolicy(idleTimeoutSeconds, keepAliveLeadSeconds)
        val queued = provider.hasQueue && queuePosition > 0
        val initialPosition = if (queued) queuePosition.coerceAtLeast(1) else 0
        val waitSeconds = when {
            !queued -> 0
            estimatedWaitSeconds != null -> estimatedWaitSeconds.coerceAtLeast(0)
            else -> CloudQueueEstimator.estimateWaitSeconds(provider, initialPosition, chosen)
        }
        val status = if (queued && waitSeconds > 0) CloudTicketStatus.QUEUED else CloudTicketStatus.READY
        val ticketId = "cloud-${provider.wire}-$now-${++ticketSequence}"
        val ticket = CloudSessionTicket(
            id = ticketId,
            provider = provider,
            gameId = game.id,
            gameTitle = game.title,
            regionId = chosen.id,
            status = status,
            queuePosition = if (status == CloudTicketStatus.QUEUED) initialPosition else 0,
            initialQueuePosition = initialPosition,
            etaSeconds = if (status == CloudTicketStatus.QUEUED) waitSeconds else 0,
            initialEtaSeconds = waitSeconds,
            createdAtMillis = now,
            readyAtMillis = if (status == CloudTicketStatus.READY) now else null,
            idleTimeoutSeconds = timeout,
            keepAliveWarningLeadSeconds = lead,
            linkQuality = assessment.quality,
            recommendedFps = assessment.recommendedFps,
            recommendedBitrateKbps = assessment.recommendedBitrateKbps,
            recommendedDimming = assessment.recommendedDimming,
            recommendedCodec = assessment.recommendedCodec,
        )

        val failoverEvent = if (regionId != null && requestedRegion != null && !requestedHealthy) {
            CloudFailoverEvent(
                timestampMillis = now,
                provider = provider,
                fromRegionId = regionId,
                toRegionId = chosen.id,
                reason = "Requested region unhealthy",
            )
        } else {
            state.lastFailover
        }
        val trimmedTickets = (state.tickets + ticket).takeLast(CloudHubState.MAX_TICKET_HISTORY)
        _state.value = state.copy(
            tickets = trimmedTickets,
            latestTicketId = ticket.id,
            selectedRegionByProvider = state.selectedRegionByProvider + (provider.wire to chosen.id),
            lastFailover = failoverEvent,
        )
        return ticket
    }

    /** Manual queue update from the provider service (position ≤ 0 → READY). */
    fun updateQueue(
        ticketId: String,
        queuePosition: Int,
        etaSeconds: Int,
        now: Long = clock(),
    ): CloudSessionTicket? {
        val state = _state.value
        val ticket = state.tickets.firstOrNull { it.id == ticketId } ?: return null
        if (ticket.status != CloudTicketStatus.QUEUED && ticket.status != CloudTicketStatus.READY) return null
        val updated = if (queuePosition <= 0 || etaSeconds <= 0) {
            ticket.copy(
                status = CloudTicketStatus.READY,
                queuePosition = 0,
                etaSeconds = 0,
                readyAtMillis = ticket.readyAtMillis ?: now,
            )
        } else {
            ticket.copy(
                status = CloudTicketStatus.QUEUED,
                queuePosition = queuePosition.coerceAtLeast(1),
                etaSeconds = etaSeconds.coerceAtLeast(0),
            )
        }
        replaceTicket(updated)
        return updated
    }

    /**
     * Advances all QUEUED tickets with elapsed time (proportional position
     * decay to READY at ETA), raises IDLE_WARNING before the timeout and
     * auto-disconnects overdue ACTIVE/IDLE_WARNING sessions.
     */
    fun tick(now: Long = clock()): CloudHubState {
        val state = _state.value
        if (state.tickets.isEmpty()) return state
        val recents = state.recentSessions.toMutableList()
        val updated = state.tickets.map { ticket ->
            when (ticket.status) {
                CloudTicketStatus.QUEUED -> advanceQueuedTicket(ticket, now)
                CloudTicketStatus.ACTIVE, CloudTicketStatus.IDLE_WARNING -> advanceLiveTicket(ticket, now, recents)
                CloudTicketStatus.READY, CloudTicketStatus.DISCONNECTED -> ticket
            }
        }
        val activeId = updated.firstOrNull {
            it.id == state.activeTicketId &&
                (it.status == CloudTicketStatus.ACTIVE || it.status == CloudTicketStatus.IDLE_WARNING)
        }?.id
        val warningId = updated.firstOrNull { it.status == CloudTicketStatus.IDLE_WARNING }?.id
        val next = state.copy(
            tickets = updated,
            recentSessions = recents.take(CloudHubState.MAX_RECENT_SESSIONS),
            activeTicketId = activeId,
            idleWarningTicketId = warningId,
        )
        _state.value = next
        return next
    }

    private fun advanceQueuedTicket(ticket: CloudSessionTicket, now: Long): CloudSessionTicket {
        val elapsedMs = (now - ticket.createdAtMillis).coerceAtLeast(0L)
        val totalMs = ticket.initialEtaSeconds.coerceAtLeast(0) * 1000L
        if (elapsedMs >= totalMs) {
            return ticket.copy(
                status = CloudTicketStatus.READY,
                queuePosition = 0,
                etaSeconds = 0,
                readyAtMillis = ticket.createdAtMillis + totalMs,
            )
        }
        val elapsedSeconds = (elapsedMs / 1000L).toInt()
        val remainingEta = (ticket.initialEtaSeconds - elapsedSeconds).coerceAtLeast(1)
        val initialPosition = ticket.initialQueuePosition.coerceAtLeast(1)
        val projectedPosition = if (ticket.initialEtaSeconds <= 0) {
            1
        } else {
            val numerator = remainingEta.toLong() * initialPosition
            ((numerator + ticket.initialEtaSeconds - 1) / ticket.initialEtaSeconds)
                .toInt()
                .coerceIn(1, initialPosition)
        }
        return ticket.copy(queuePosition = projectedPosition, etaSeconds = remainingEta)
    }

    private fun advanceLiveTicket(
        ticket: CloudSessionTicket,
        now: Long,
        recents: MutableList<CloudRecentSession>,
    ): CloudSessionTicket {
        val lastInput = ticket.lastInputAtMillis ?: ticket.startedAtMillis ?: ticket.createdAtMillis
        val timeoutSeconds = ticket.idleTimeoutSeconds.coerceAtLeast(MIN_IDLE_TIMEOUT_SECONDS)
        val leadSeconds = ticket.keepAliveWarningLeadSeconds
            .coerceIn(MIN_KEEP_ALIVE_LEAD_SECONDS, timeoutSeconds - MIN_KEEP_ALIVE_LEAD_SECONDS)
        val expireAt = lastInput + timeoutSeconds * 1000L
        val warnAt = lastInput + (timeoutSeconds - leadSeconds) * 1000L
        return when {
            now >= expireAt -> {
                recents.add(0, buildRecentSession(ticket, now))
                ticket.copy(
                    status = CloudTicketStatus.DISCONNECTED,
                    disconnectedAtMillis = now,
                    disconnectReason = "Idle timeout",
                )
            }
            now >= warnAt && ticket.status != CloudTicketStatus.IDLE_WARNING -> {
                ticket.copy(
                    status = CloudTicketStatus.IDLE_WARNING,
                    idleWarningAtMillis = now,
                )
            }
            else -> ticket
        }
    }

    /** Moves a READY ticket to ACTIVE and begins idle tracking. */
    fun startSession(ticketId: String, now: Long = clock()): CloudSessionTicket? {
        val state = _state.value
        val ticket = state.tickets.firstOrNull { it.id == ticketId } ?: return null
        if (ticket.status != CloudTicketStatus.READY) return null
        val regionHealthy = regions.any { it.id == ticket.regionId && it.healthy }
        val targetRegionId = if (regionHealthy) {
            ticket.regionId
        } else {
            CloudRegionRanker.best(ticket.provider, state.linkMetrics, regions)?.region?.id ?: ticket.regionId
        }
        val recents = state.recentSessions.toMutableList()
        val updatedTickets = state.tickets.map { existing ->
            when {
                existing.id == ticketId -> existing.copy(
                    status = CloudTicketStatus.ACTIVE,
                    regionId = targetRegionId,
                    startedAtMillis = now,
                    lastInputAtMillis = now,
                    idleWarningAtMillis = null,
                )
                existing.provider == ticket.provider &&
                    (existing.status == CloudTicketStatus.ACTIVE || existing.status == CloudTicketStatus.IDLE_WARNING) -> {
                    recents.add(0, buildRecentSession(existing, now))
                    existing.copy(
                        status = CloudTicketStatus.DISCONNECTED,
                        disconnectedAtMillis = now,
                        disconnectReason = "Replaced by new session",
                    )
                }
                else -> existing
            }
        }
        val warningId = updatedTickets.firstOrNull { it.status == CloudTicketStatus.IDLE_WARNING }?.id
        _state.value = state.copy(
            tickets = updatedTickets,
            activeTicketId = ticketId,
            idleWarningTicketId = warningId,
            recentSessions = recents.take(CloudHubState.MAX_RECENT_SESSIONS),
            selectedRegionByProvider = state.selectedRegionByProvider + (ticket.provider.wire to targetRegionId),
        )
        return updatedTickets.firstOrNull { it.id == ticketId }
    }

    /** Resets the idle timer; clears IDLE_WARNING and returns to ACTIVE. */
    fun heartbeat(ticketId: String, now: Long = clock()): CloudSessionTicket? {
        val state = _state.value
        val ticket = state.tickets.firstOrNull { it.id == ticketId } ?: return null
        if (ticket.status != CloudTicketStatus.ACTIVE && ticket.status != CloudTicketStatus.IDLE_WARNING) {
            return null
        }
        val updated = ticket.copy(
            status = CloudTicketStatus.ACTIVE,
            lastInputAtMillis = now,
            idleWarningAtMillis = null,
        )
        val updatedTickets = state.tickets.map { if (it.id == ticketId) updated else it }
        val warningId = updatedTickets.firstOrNull { it.status == CloudTicketStatus.IDLE_WARNING }?.id
        _state.value = state.copy(
            tickets = updatedTickets,
            activeTicketId = ticketId,
            idleWarningTicketId = warningId,
        )
        return updated
    }

    /** Alias for [heartbeat] used by the keep-alive prompt UI. */
    fun acknowledgeIdleWarning(ticketId: String, now: Long = clock()): CloudSessionTicket? =
        heartbeat(ticketId, now)

    /** Alias for [heartbeat] used by controller / input telemetry. */
    fun recordInput(ticketId: String, now: Long = clock()): CloudSessionTicket? =
        heartbeat(ticketId, now)

    /** Ends a session, cancels a queue ticket, or dismisses a READY launch. */
    fun disconnectSession(
        ticketId: String,
        reason: String = "User disconnected",
        now: Long = clock(),
    ): CloudSessionTicket? {
        val state = _state.value
        val ticket = state.tickets.firstOrNull { it.id == ticketId } ?: return null
        if (ticket.status == CloudTicketStatus.DISCONNECTED) return ticket
        val recents = state.recentSessions.toMutableList()
        if (ticket.startedAtMillis != null) {
            recents.add(0, buildRecentSession(ticket, now))
        }
        val updated = ticket.copy(
            status = CloudTicketStatus.DISCONNECTED,
            disconnectedAtMillis = now,
            disconnectReason = reason,
        )
        val updatedTickets = state.tickets.map { if (it.id == ticketId) updated else it }
        val activeId = updatedTickets.firstOrNull {
            it.id == state.activeTicketId &&
                (it.status == CloudTicketStatus.ACTIVE || it.status == CloudTicketStatus.IDLE_WARNING)
        }?.id
        val warningId = updatedTickets.firstOrNull { it.status == CloudTicketStatus.IDLE_WARNING }?.id
        _state.value = state.copy(
            tickets = updatedTickets,
            activeTicketId = activeId,
            idleWarningTicketId = warningId,
            recentSessions = recents.take(CloudHubState.MAX_RECENT_SESSIONS),
        )
        return updated
    }

    fun cancelTicket(ticketId: String, now: Long = clock()): CloudSessionTicket? =
        disconnectSession(ticketId, reason = "Cancelled", now = now)

    fun ticket(ticketId: String): CloudSessionTicket? =
        _state.value.tickets.firstOrNull { it.id == ticketId }

    private fun replaceTicket(updated: CloudSessionTicket) {
        val state = _state.value
        _state.value = state.copy(
            tickets = state.tickets.map { if (it.id == updated.id) updated else it },
        )
    }

    private fun buildRecentSession(
        ticket: CloudSessionTicket,
        endedAtMillis: Long,
    ): CloudRecentSession {
        val startedAt = ticket.startedAtMillis ?: ticket.createdAtMillis
        val durationSeconds = ((endedAtMillis - startedAt) / 1000L).coerceAtLeast(0L)
        return CloudRecentSession(
            ticketId = ticket.id,
            provider = ticket.provider,
            gameId = ticket.gameId,
            gameTitle = ticket.gameTitle,
            regionId = ticket.regionId,
            startedAtMillis = startedAt,
            endedAtMillis = endedAtMillis,
            durationSeconds = durationSeconds,
            quality = ticket.linkQuality,
            recommendedFps = ticket.recommendedFps,
            recommendedBitrateKbps = ticket.recommendedBitrateKbps,
        )
    }

    // ── Favorites + recent library ──────────────────────────────────────────

    fun addFavoriteGame(game: CloudGame): CloudHubState = update { state ->
        val clean = game.normalized()
        if (clean.id.isEmpty()) return@update state
        val existingIndex = state.favoriteGames.indexOfFirst { it.id == clean.id }
        val list = if (existingIndex >= 0) {
            state.favoriteGames.toMutableList().also { it[existingIndex] = clean }
        } else {
            state.favoriteGames + clean
        }
        state.copy(favoriteGames = list)
    }

    fun removeFavoriteGame(gameId: String): CloudHubState = update { state ->
        state.copy(favoriteGames = state.favoriteGames.filterNot { it.id == gameId.trim() })
    }

    fun toggleFavoriteGame(game: CloudGame): CloudHubState {
        val clean = game.normalized()
        val exists = _state.value.favoriteGames.any { it.id == clean.id }
        return if (exists) removeFavoriteGame(clean.id) else addFavoriteGame(clean)
    }

    fun isFavorite(gameId: String): Boolean =
        _state.value.favoriteGames.any { it.id == gameId.trim() }

    fun clearRecentSessions(): CloudHubState = update { it.copy(recentSessions = emptyList()) }

    // ── Quick-launch command builder ────────────────────────────────────────

    fun buildQuickLaunchPlan(
        provider: CloudGamingProvider,
        game: CloudGame,
        regionId: String? = null,
        usePwaFallback: Boolean = false,
        metrics: CloudLinkMetrics = _state.value.linkMetrics,
    ): CloudQuickLaunchPlan {
        val assessment = CloudLinkScorer.assess(provider, metrics)
        val healthyRegion = regionId
            ?.let { id -> regions.firstOrNull { it.id == id && it.provider == provider && it.healthy } }
            ?: CloudRegionRanker.best(provider, metrics, regions)?.region
            ?: regions.firstOrNull { it.provider == provider }
        val clean = game.normalized()
        val path = clean.deepLinkPath?.trim()?.trimStart('/').orEmpty()
        val appTarget = when {
            path.isEmpty() -> provider.deepLinkUri
            path.contains("://") -> path
            else -> provider.deepLinkUri.trimEnd('/') + "/" + path
        }
        val webTarget = when {
            path.isEmpty() -> provider.pwaFallbackUrl
            path.contains("://") -> path
            else -> provider.pwaFallbackUrl.trimEnd('/') + "/" + path
        }
        val windowKind = if (usePwaFallback) WindowKind.WEB_PANEL else WindowKind.DP_IN_STREAM
        val targetWidth = assessment.recommendedWidth
        val targetHeight = assessment.recommendedHeight
        val targetRefreshHz = when {
            assessment.recommendedFps >= 120 -> 120
            assessment.recommendedFps >= 90 -> 90
            else -> 72
        }
        return CloudQuickLaunchPlan(
            provider = provider,
            gameId = clean.id,
            gameTitle = clean.title,
            regionId = healthyRegion?.id,
            targetUri = if (usePwaFallback) webTarget else appTarget,
            pwaFallbackUrl = provider.pwaFallbackUrl,
            usePwaFallback = usePwaFallback,
            windowKind = windowKind,
            slot = WindowSlot.CENTER,
            widthMeters = windowKind.defaultWidthMeters,
            aspectRatio = targetWidth.toFloat() / targetHeight.coerceAtLeast(1).toFloat(),
            curveDeg = HYPER_GAMING_CURVE_DEG,
            mode = AuraMode.HYPER_GAMING,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            targetFps = assessment.recommendedFps,
            targetRefreshHz = targetRefreshHz,
            recommendedBitrateKbps = assessment.recommendedBitrateKbps,
            recommendedCodec = assessment.recommendedCodec,
            recommendedDimming = assessment.recommendedDimming,
            hdrRecommended = assessment.hdrRecommended,
        )
    }

    /**
     * Builds and remembers the quick-launch plan, updates the favorite's
     * last-played timestamp and returns the protocol command batch.
     */
    fun quickLaunch(
        game: CloudGame,
        provider: CloudGamingProvider = game.provider,
        regionId: String? = null,
        usePwaFallback: Boolean = false,
        now: Long = clock(),
    ): List<AuraCommand> {
        val plan = buildQuickLaunchPlan(
            provider = provider,
            game = game,
            regionId = regionId,
            usePwaFallback = usePwaFallback,
        )
        update { state ->
            val updatedFavorites = state.favoriteGames.map { favorite ->
                if (favorite.id == plan.gameId) favorite.copy(lastPlayedAtMillis = now) else favorite
            }
            val launchRegionId = plan.regionId
            val selected = if (launchRegionId != null) {
                state.selectedRegionByProvider + (provider.wire to launchRegionId)
            } else {
                state.selectedRegionByProvider
            }
            state.copy(
                favoriteGames = updatedFavorites,
                lastLaunchPlan = plan,
                selectedRegionByProvider = selected,
            )
        }
        return plan.toCommands()
    }

    // ── JSON persistence ────────────────────────────────────────────────────

    /** Encodes the full hub state (favorites, recents, tickets, plan) as JSON. */
    fun snapshotJson(prettyPrint: Boolean = false): String =
        (if (prettyPrint) AuraJson.pretty else AuraJson.state).encodeToString(_state.value)

    /**
     * Restores state from a JSON snapshot. Invalid payloads are ignored and
     * return null without mutating the hub.
     */
    fun restoreJson(json: String): CloudHubState? {
        val decoded = decodeState(json) ?: return null
        val sanitized = sanitizeRestoredState(decoded)
        _state.value = sanitized
        return sanitized
    }

    private fun sanitizeRestoredState(decoded: CloudHubState): CloudHubState {
        val (timeout, lead) = normalizeIdlePolicy(
            decoded.defaultIdleTimeoutSeconds,
            decoded.keepAliveLeadSeconds,
        )
        val latestId = decoded.latestTicketId?.takeIf { id -> decoded.tickets.any { it.id == id } }
        val activeId = decoded.activeTicketId?.takeIf { id ->
            decoded.tickets.any {
                it.id == id && (it.status == CloudTicketStatus.ACTIVE || it.status == CloudTicketStatus.IDLE_WARNING)
            }
        }
        val warningId = decoded.tickets.firstOrNull { it.status == CloudTicketStatus.IDLE_WARNING }?.id
        val maxSequence = decoded.tickets.mapNotNull { ticket ->
            ticket.id.substringAfterLast('-').toLongOrNull()
        }.maxOrNull() ?: 0L
        ticketSequence = maxOf(ticketSequence, maxSequence)
        return decoded.copy(
            linkMetrics = decoded.linkMetrics.normalized(),
            linkAssessment = CloudLinkScorer.assess(decoded.preferredProvider, decoded.linkMetrics),
            tickets = decoded.tickets.takeLast(CloudHubState.MAX_TICKET_HISTORY),
            recentSessions = decoded.recentSessions.take(CloudHubState.MAX_RECENT_SESSIONS),
            latestTicketId = latestId,
            activeTicketId = activeId,
            idleWarningTicketId = warningId,
            defaultIdleTimeoutSeconds = timeout,
            keepAliveLeadSeconds = lead,
        )
    }

    companion object {
        const val MIN_IDLE_TIMEOUT_SECONDS: Int = 30
        const val MAX_IDLE_TIMEOUT_SECONDS: Int = 3600
        const val MIN_KEEP_ALIVE_LEAD_SECONDS: Int = 5
        const val HYPER_GAMING_CURVE_DEG: Float = 18f

        /** Creates a hub pre-loaded from a JSON snapshot (or blank on failure). */
        fun fromJson(
            json: String,
            clock: () -> Long = { System.currentTimeMillis() },
            regionCatalog: List<CloudRegion> = CloudRegionCatalog.REGIONS,
        ): CloudGamingSessionHub {
            val hub = CloudGamingSessionHub(clock = clock, regionCatalog = regionCatalog)
            hub.restoreJson(json)
            return hub
        }

        private val SNAPSHOT_KEYS = setOf(
            "preferredProvider",
            "linkMetrics",
            "favoriteGames",
            "recentSessions",
            "tickets",
            "lastLaunchPlan",
        )

        fun decodeState(json: String): CloudHubState? = runCatching {
            val element = AuraJson.state.parseToJsonElement(json)
            val obj = element.jsonObject
            if (obj.keys.none { it in SNAPSHOT_KEYS }) return@runCatching null
            AuraJson.state.decodeFromString<CloudHubState>(json)
        }.getOrNull()
    }
}
