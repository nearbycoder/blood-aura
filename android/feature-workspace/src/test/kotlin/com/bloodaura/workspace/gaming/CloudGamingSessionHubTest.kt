package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudGamingSessionHubTest {

    private class Harness(
        initialMetrics: CloudLinkMetrics = CloudLinkMetrics(),
        regionCatalog: List<CloudRegion> = CloudRegionCatalog.REGIONS,
    ) {
        var now: Long = 100_000L
        val hub = CloudGamingSessionHub(
            clock = { now },
            regionCatalog = regionCatalog,
            initialMetrics = initialMetrics,
        )
        val state: CloudHubState get() = hub.state.value
    }

    private val excellentMetrics = CloudLinkMetrics(
        rttMs = 8f,
        jitterMs = 1f,
        packetLossPct = 0f,
        downlinkMbps = 300f,
    )
    private val goodMetrics = CloudLinkMetrics(
        rttMs = 42f,
        jitterMs = 8f,
        packetLossPct = 0.8f,
        downlinkMbps = 100f,
    )
    private val fairMetrics = CloudLinkMetrics(
        rttMs = 70f,
        jitterMs = 15f,
        packetLossPct = 2f,
        downlinkMbps = 45f,
    )
    private val poorMetrics = CloudLinkMetrics(
        rttMs = 180f,
        jitterMs = 50f,
        packetLossPct = 9f,
        downlinkMbps = 5f,
    )

    private fun game(
        provider: CloudGamingProvider,
        id: String = "game-1",
        title: String = "Test Game",
        path: String? = null,
    ) = CloudGame(
        id = id,
        title = title,
        provider = provider,
        genre = "Action",
        deepLinkPath = path,
    )

    private fun providerCatalogOnly(
        provider: CloudGamingProvider,
        healthy: Boolean = true,
    ): List<CloudRegion> = CloudRegionCatalog.regionsFor(provider).mapIndexed { index, region ->
        region.copy(id = "${provider.wire}-r$index", healthy = healthy, baseRttMs = 10 + index * 10)
    }

    // ── Providers + capabilities ────────────────────────────────────────────

    @Test
    fun allFiveCloudProvidersExistWithUniqueWires() {
        assertEquals(5, CloudGamingProvider.entries.size)
        val wires = CloudGamingProvider.entries.map { it.wire }
        assertEquals(wires.size, wires.toSet().size)
        assertTrue(wires.containsAll(listOf("xbox_cloud_gaming", "geforce_now_ultimate", "steam_link", "ps_remote_play", "amazon_luna")))
    }

    @Test
    fun providerFromWireResolvesCaseInsensitiveAndUnknown() {
        assertEquals(CloudGamingProvider.XBOX_CLOUD_GAMING, CloudGamingProvider.fromWire("xbox_cloud_gaming"))
        assertEquals(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, CloudGamingProvider.fromWire("GEFORCE-NOW-ULTIMATE"))
        assertEquals(CloudGamingProvider.STEAM_LINK, CloudGamingProvider.fromWire(" steam link "))
        assertEquals(CloudGamingProvider.AMAZON_LUNA, CloudGamingProvider.fromWire("AMAZON_LUNA"))
        assertNull(CloudGamingProvider.fromWire("stadia"))
        assertNull(CloudGamingProvider.fromWire(null))
    }

    @Test
    fun providerCapabilitiesRespectAuraNativeCeiling() {
        CloudGamingProvider.entries.forEach { provider ->
            assertTrue(provider.maxWidth in 1..1920)
            assertTrue(provider.maxHeight in 1..1200)
            assertTrue(provider.maxFps in listOf(60, 90, 120))
            assertTrue(provider.maxBitrateKbps > 0)
            assertTrue(provider.supportSummaryValid())
        }
        assertEquals(1920, CloudGamingProvider.GEFORCE_NOW_ULTIMATE.maxWidth)
        assertEquals(1200, CloudGamingProvider.GEFORCE_NOW_ULTIMATE.maxHeight)
        assertEquals(120, CloudGamingProvider.GEFORCE_NOW_ULTIMATE.maxFps)
        assertTrue(CloudGamingProvider.GEFORCE_NOW_ULTIMATE.hdr10Supported)
        assertTrue(CloudGamingProvider.STEAM_LINK.maxFps == 120)
        assertTrue(CloudGamingProvider.XBOX_CLOUD_GAMING.maxFps == 60)
        assertTrue(CloudGamingProvider.PS_REMOTE_PLAY.maxFps == 60)
        assertTrue(CloudGamingProvider.AMAZON_LUNA.maxFps == 60)
    }

    private fun CloudGamingProvider.supportSummaryValid(): Boolean =
        deepLinkUri.contains("://") &&
            pwaFallbackUrl.startsWith("https://") &&
            packageName.isNotBlank() &&
            label.isNotBlank() &&
            shortenedLabel().isNotBlank() &&
            maxResolutionLabel.contains("@")

    private fun CloudGamingProvider.shortenedLabel(): String = shortLabel

    @Test
    fun eachProviderExposesDeepLinkPwaFallbackAndPackage() {
        CloudGamingProvider.entries.forEach { provider ->
            assertTrue("${provider.name} deep link", provider.deepLinkUri.contains("://"))
            assertTrue("${provider.name} pwa url", provider.pwaFallbackUrl.startsWith("https://"))
            assertTrue("${provider.name} package", provider.packageName.contains("."))
            assertTrue("${provider.name} codecs", provider.supportedCodecs.isNotEmpty())
            assertTrue("${provider.name} accent opaque", (provider.accentArgb ushr 24) == 0xFFL)
        }
    }

    @Test
    fun codecPreferenceOrderAndQualityFallback() {
        assertEquals(CloudStreamCodec.AV1, CloudGamingProvider.GEFORCE_NOW_ULTIMATE.preferredCodec)
        assertEquals(
            listOf(CloudStreamCodec.AV1, CloudStreamCodec.HEVC, CloudStreamCodec.H264),
            CloudGamingProvider.GEFORCE_NOW_ULTIMATE.supportedCodecs,
        )
        assertEquals(CloudStreamCodec.HEVC, CloudGamingProvider.XBOX_CLOUD_GAMING.preferredCodec)
        assertEquals(CloudStreamCodec.HEVC, CloudGamingProvider.XBOX_CLOUD_GAMING.codecFor(CloudLinkQuality.EXCELLENT))
        assertEquals(CloudStreamCodec.H264, CloudGamingProvider.GEFORCE_NOW_ULTIMATE.codecFor(CloudLinkQuality.POOR))
        assertEquals(CloudStreamCodec.HEVC, CloudGamingProvider.GEFORCE_NOW_ULTIMATE.codecFor(CloudLinkQuality.FAIR))
        assertFalse(CloudGamingProvider.XBOX_CLOUD_GAMING.supportsCodec(CloudStreamCodec.AV1))
        assertEquals(CloudStreamCodec.HEVC, CloudStreamCodec.fromWire("hevc"))
        assertEquals(CloudStreamCodec.AV1, CloudStreamCodec.fromWire("AV1"))
        assertNull(CloudStreamCodec.fromWire("vp9"))
    }

    @Test
    fun providerSupportsResolutionsAndFrameRates() {
        val gfn = CloudGamingProvider.GEFORCE_NOW_ULTIMATE
        assertTrue(gfn.supports(1920, 1200, 120))
        assertTrue(gfn.supports(1920, 1080, 60))
        assertFalse(gfn.supports(2560, 1440, 60))
        assertFalse(gfn.supports(1920, 1080, 144))
        assertFalse(gfn.supports(0, 1080, 60))
        assertEquals(75, gfn.maxBitrateMbps)
    }

    @Test
    fun regionCatalogCoversAllProvidersWithUniqueIds() {
        assertEquals(CloudGamingProvider.entries.size, CloudRegionCatalog.REGIONS.map { it.provider }.toSet().size)
        CloudGamingProvider.entries.forEach { provider ->
            val regions = CloudRegionCatalog.regionsFor(provider)
            assertTrue("${provider.name} needs at least 2 pops", regions.size >= 2)
            regions.forEach { region ->
                assertEquals(provider, region.provider)
                assertTrue(region.id.isNotBlank())
                assertTrue(region.endpointHost.contains("."))
                assertTrue(region.baseRttMs in 0..500)
                assertTrue(region.capacityLoadPercent in 0..100)
            }
        }
        val ids = CloudRegionCatalog.REGIONS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun regionNormalizationClampsAndUppercases() {
        val region = CloudRegion(
            id = "  gfn-test ",
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            city = " Test City ",
            countryCode = "us",
            endpointHost = "  Test.Example.COM ",
            baseRttMs = 900,
            capacityLoadPercent = -20,
        ).normalized()
        assertEquals("gfn-test", region.id)
        assertEquals("Test City", region.city)
        assertEquals("US", region.countryCode)
        assertEquals("test.example.com", region.endpointHost)
        assertEquals(500, region.baseRttMs)
        assertEquals(0, region.capacityLoadPercent)
        assertEquals("Test City · US", region.displayLabel)
        assertFalse(region.isSaturated)
    }

    // ── Network readiness + quality scoring ─────────────────────────────────

    @Test
    fun excellentMetricsRecommend120FpsAv1AndFullResolution() {
        val assessment = CloudLinkScorer.assess(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, excellentMetrics)
        assertEquals(CloudLinkQuality.EXCELLENT, assessment.quality)
        assertTrue(assessment.score >= 90)
        assertEquals(120, assessment.recommendedFps)
        assertEquals(75_000, assessment.recommendedBitrateKbps)
        assertEquals(4, assessment.recommendedDimming)
        assertEquals(CloudStreamCodec.AV1, assessment.recommendedCodec)
        assertEquals(1920, assessment.recommendedWidth)
        assertEquals(1200, assessment.recommendedHeight)
        assertTrue(assessment.hdrRecommended)
        assertTrue(assessment.latencyBudgetMet)
        assertTrue(assessment.headline.contains("GeForce NOW"))
        assertTrue(assessment.headline.contains("120 FPS"))
        assertEquals("1920×1200", assessment.recommendedResolutionLabel)
    }

    @Test
    fun goodMetricsRecommend90FpsAndScaledBitrate() {
        val assessment = CloudLinkScorer.assess(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, goodMetrics)
        assertEquals(CloudLinkQuality.GOOD, assessment.quality)
        assertTrue(assessment.score in 60..79)
        assertEquals(90, assessment.recommendedFps)
        assertEquals(56_000, assessment.recommendedBitrateKbps)
        assertEquals(4, assessment.recommendedDimming)
        assertEquals(CloudStreamCodec.AV1, assessment.recommendedCodec)
        assertTrue(assessment.hdrRecommended)
        assertFalse(assessment.latencyBudgetMet)
    }

    @Test
    fun fairMetricsRecommend60FpsHevcAnd1080p() {
        val assessment = CloudLinkScorer.assess(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, fairMetrics)
        assertEquals(CloudLinkQuality.FAIR, assessment.quality)
        assertTrue(assessment.score in 30..59)
        assertEquals(60, assessment.recommendedFps)
        assertEquals(3, assessment.recommendedDimming)
        assertEquals(CloudStreamCodec.HEVC, assessment.recommendedCodec)
        assertEquals(1920, assessment.recommendedWidth)
        assertEquals(1080, assessment.recommendedHeight)
        assertFalse(assessment.hdrRecommended)
        assertEquals(36_000, assessment.recommendedBitrateKbps)
    }

    @Test
    fun poorMetricsRecommendLowestProfileAndH264() {
        val assessment = CloudLinkScorer.assess(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, poorMetrics)
        assertEquals(CloudLinkQuality.POOR, assessment.quality)
        assertEquals(0, assessment.score)
        assertEquals(60, assessment.recommendedFps)
        assertEquals(2, assessment.recommendedDimming)
        assertEquals(CloudStreamCodec.H264, assessment.recommendedCodec)
        assertEquals(1280, assessment.recommendedWidth)
        assertEquals(720, assessment.recommendedHeight)
        assertEquals(4_000, assessment.recommendedBitrateKbps)
        assertFalse(assessment.hdrRecommended)
        assertFalse(assessment.latencyBudgetMet)
    }

    @Test
    fun xboxCloudCapsAt60FpsEvenOnExcellentLink() {
        val assessment = CloudLinkScorer.assess(CloudGamingProvider.XBOX_CLOUD_GAMING, excellentMetrics)
        assertEquals(CloudLinkQuality.EXCELLENT, assessment.quality)
        assertEquals(60, assessment.recommendedFps)
        assertEquals(45_000, assessment.recommendedBitrateKbps)
        assertEquals(CloudStreamCodec.HEVC, assessment.recommendedCodec)
        assertEquals(1920, assessment.recommendedWidth)
        assertEquals(1080, assessment.recommendedHeight)
        assertTrue(assessment.hdrRecommended)
        assertTrue(assessment.latencyBudgetMet)
    }

    @Test
    fun amazonLunaNeverRecommendsHdr10() {
        val assessment = CloudLinkScorer.assess(CloudGamingProvider.AMAZON_LUNA, excellentMetrics)
        assertEquals(CloudLinkQuality.EXCELLENT, assessment.quality)
        assertFalse(assessment.hdrRecommended)
        assertEquals(60, assessment.recommendedFps)
        assertEquals(40_000, assessment.recommendedBitrateKbps)
    }

    @Test
    fun metricsNormalizationHandlesNonFiniteAndOutOfRangeValues() {
        val normalized = CloudLinkMetrics(
            rttMs = Float.NaN,
            jitterMs = -5f,
            packetLossPct = 250f,
            downlinkMbps = Float.POSITIVE_INFINITY,
        ).normalized()
        assertTrue(normalized.rttMs.isFinite())
        assertEquals(20f, normalized.rttMs)
        assertEquals(0f, normalized.jitterMs)
        assertEquals(100f, normalized.packetLossPct)
        assertEquals(100f, normalized.downlinkMbps)

        val huge = CloudLinkMetrics(rttMs = 9999f, jitterMs = 9999f, packetLossPct = 999f, downlinkMbps = -10f).normalized()
        assertEquals(2000f, huge.rttMs)
        assertEquals(1000f, huge.jitterMs)
        assertEquals(100f, huge.packetLossPct)
        assertEquals(0f, huge.downlinkMbps)
    }

    @Test
    fun latencyBudgetBoundaryMatchesProviderBudget() {
        assertTrue(CloudLinkScorer.assess(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, CloudLinkMetrics(rttMs = 15f)).latencyBudgetMet)
        assertFalse(CloudLinkScorer.assess(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, CloudLinkMetrics(rttMs = 15.1f)).latencyBudgetMet)
        assertTrue(CloudLinkScorer.assess(CloudGamingProvider.STEAM_LINK, CloudLinkMetrics(rttMs = 8f)).latencyBudgetMet)
        assertFalse(CloudLinkScorer.assess(CloudGamingProvider.STEAM_LINK, CloudLinkMetrics(rttMs = 9f)).latencyBudgetMet)
        assertTrue(CloudLinkScorer.assess(CloudGamingProvider.XBOX_CLOUD_GAMING, CloudLinkMetrics(rttMs = 25f)).latencyBudgetMet)
        assertTrue(CloudLinkScorer.assess(CloudGamingProvider.PS_REMOTE_PLAY, CloudLinkMetrics(rttMs = 20f)).latencyBudgetMet)
        assertTrue(CloudLinkScorer.assess(CloudGamingProvider.AMAZON_LUNA, CloudLinkMetrics(rttMs = 22f)).latencyBudgetMet)
    }

    @Test
    fun qualityScoreDegradesMonotonicallyAsRttRises() {
        val provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE
        val scores = listOf(10f, 30f, 60f, 120f, 250f).map { rtt ->
            CloudLinkScorer.assess(
                provider,
                CloudLinkMetrics(rttMs = rtt, jitterMs = 2f, packetLossPct = 0f, downlinkMbps = 100f),
            ).score
        }
        scores.zipWithNext().forEach { (previous, next) ->
            assertTrue("expected monotonic drop: $scores", next <= previous)
        }
        assertTrue(scores.first() > scores.last())
    }

    @Test
    fun lowBandwidthCapsBitrateToDownlink() {
        val assessment = CloudLinkScorer.assess(
            CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            CloudLinkMetrics(rttMs = 10f, jitterMs = 1f, packetLossPct = 0f, downlinkMbps = 10f),
        )
        assertEquals(CloudLinkQuality.FAIR, assessment.quality)
        assertEquals(8_000, assessment.recommendedBitrateKbps)
        assertTrue(assessment.recommendedBitrateKbps <= 8_000)
    }

    // ── Region ranking + failover ───────────────────────────────────────────

    @Test
    fun rankRegionsSortsHealthyByEstimatedRtt() {
        val hub = CloudGamingSessionHub(clock = { 1_000L })
        val routes = hub.rankRegions(CloudGamingProvider.GEFORCE_NOW_ULTIMATE)
        assertEquals(5, routes.size)
        assertTrue(routes.all { it.healthy })
        routes.zipWithNext().forEach { (a, b) ->
            assertTrue(a.estimatedRttMs <= b.estimatedRttMs)
        }
        assertEquals("gfn-us-east", routes.first().region.id)
        assertEquals("gfn-ap-northeast", routes.last().region.id)
        val expectedFirstRtt = CloudLinkMetrics().rttMs.toInt() + 15 + 40 / 10
        assertEquals(expectedFirstRtt, routes.first().estimatedRttMs)
    }

    @Test
    fun unhealthyRegionsRankBelowHealthyAndAreSkippedByBest() {
        val catalog = CloudRegionCatalog.regionsFor(CloudGamingProvider.GEFORCE_NOW_ULTIMATE).map {
            if (it.id == "gfn-us-east") it.copy(healthy = false) else it
        }
        val routes = CloudRegionRanker.rank(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            metrics = CloudLinkMetrics(),
            regions = catalog,
        )
        assertTrue(routes.first().healthy)
        assertNotEquals("gfn-us-east", routes.first().region.id)
        assertFalse(routes.last().healthy)
        assertTrue(routes.last().region.id == "gfn-us-east")
        assertEquals("gfn-us-central", CloudRegionRanker.best(
            CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            CloudLinkMetrics(),
            catalog,
        )?.region?.id)
        assertTrue(CloudRegionRanker.best(
            CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            CloudLinkMetrics(),
            catalog,
            excludeRegionIds = setOf("gfn-us-central"),
        )?.region?.id == "gfn-us-west")
    }

    @Test
    fun hubInitialStateSelectsBestHealthyRegionAndAssessment() {
        val h = Harness()
        assertEquals(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, h.state.preferredProvider)
        assertEquals(CloudLinkQuality.EXCELLENT, h.state.linkAssessment.quality)
        assertEquals("gfn-us-east", h.state.selectedRegionByProvider[CloudGamingProvider.GEFORCE_NOW_ULTIMATE.wire])
        assertTrue(h.state.favoriteGames.isEmpty())
        assertTrue(h.state.recentSessions.isEmpty())
        assertTrue(h.state.tickets.isEmpty())
        assertNull(h.state.latestTicket)
        assertNull(h.state.activeTicket)
        assertNull(h.state.lastFailover)
        assertNull(h.state.lastLaunchPlan)
        assertEquals(600, h.state.defaultIdleTimeoutSeconds)
        assertEquals(60, h.state.keepAliveLeadSeconds)
    }

    @Test
    fun failoverActiveRegionPicksNextHealthyPop() {
        val h = Harness()
        var route: CloudRegionRoute? = null
        h.now = 5_000L
        route = h.hub.failoverActiveRegion(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            reason = "Packet loss spike",
        )
        assertNotNull(route)
        assertEquals("gfn-us-central", route!!.region.id)
        assertEquals("gfn-us-central", h.state.selectedRegionByProvider[CloudGamingProvider.GEFORCE_NOW_ULTIMATE.wire])
        val event = h.state.lastFailover
        assertNotNull(event)
        assertEquals("gfn-us-east", event!!.fromRegionId)
        assertEquals("gfn-us-central", event.toRegionId)
        assertEquals("Packet loss spike", event.reason)
        assertEquals(5_000L, event.timestampMillis)
    }

    @Test
    fun failoverRespectsExtraExcludedRegionIds() {
        val h = Harness()
        val route = h.hub.failoverActiveRegion(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            excludeRegionIds = setOf("gfn-us-central"),
        )
        assertNotNull(route)
        assertEquals("gfn-us-west", route!!.region.id)
    }

    @Test
    fun reportRegionHealthTriggersAutomaticFailoverAndRepointsTickets() {
        val h = Harness()
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            game = game(CloudGamingProvider.GEFORCE_NOW_ULTIMATE),
            regionId = "gfn-us-east",
            queuePosition = 2,
        )
        assertNotNull(ticket)
        assertEquals("gfn-us-east", ticket!!.regionId)

        h.now = 7_000L
        h.hub.reportRegionHealth("gfn-us-east", healthy = false, reason = "PoP outage")

        assertEquals("gfn-us-central", h.state.tickets.first().regionId)
        assertEquals("gfn-us-central", h.state.selectedRegionByProvider[CloudGamingProvider.GEFORCE_NOW_ULTIMATE.wire])
        assertEquals("gfn-us-east", h.state.lastFailover?.fromRegionId)
        assertEquals("gfn-us-central", h.state.lastFailover?.toRegionId)
        assertEquals("PoP outage", h.state.lastFailover?.reason)
        assertEquals(7_000L, h.state.lastFailover?.timestampMillis)
        assertFalse(h.hub.regionCatalog.first { it.id == "gfn-us-east" }.healthy)
    }

    @Test
    fun reportRegionHealthOnUnusedRegionDoesNotChangeSelection() {
        val h = Harness()
        h.hub.reportRegionHealth("gfn-ap-northeast", healthy = false)
        assertEquals("gfn-us-east", h.state.selectedRegionByProvider[CloudGamingProvider.GEFORCE_NOW_ULTIMATE.wire])
        assertNull(h.state.lastFailover)
        assertFalse(h.hub.regionCatalog.first { it.id == "gfn-ap-northeast" }.healthy)
    }

    @Test
    fun regionRecoveryMarksHealthyAgainAndCanBeReselected() {
        val h = Harness()
        h.hub.reportRegionHealth("gfn-us-east", healthy = false)
        h.hub.reportRegionHealth("gfn-us-east", healthy = true)
        assertTrue(h.hub.regionCatalog.first { it.id == "gfn-us-east" }.healthy)
        val selected = h.hub.selectRegion(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, "gfn-us-east")
        assertNotNull(selected)
        assertEquals("gfn-us-east", selected!!.region.id)
        assertEquals("gfn-us-east", h.state.selectedRegionByProvider[CloudGamingProvider.GEFORCE_NOW_ULTIMATE.wire])
    }

    @Test
    fun enqueueWithUnhealthyRequestedRegionFailsOverAutomatically() {
        val h = Harness()
        h.hub.reportRegionHealth("gfn-us-east", healthy = false)
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            game = game(CloudGamingProvider.GEFORCE_NOW_ULTIMATE),
            regionId = "gfn-us-east",
        )
        assertNotNull(ticket)
        assertEquals("gfn-us-central", ticket!!.regionId)
        assertEquals("gfn-us-east", h.state.lastFailover?.fromRegionId)
        assertEquals("gfn-us-central", h.state.lastFailover?.toRegionId)
    }

    @Test
    fun allRegionsUnhealthyBlocksRankAndEnqueue() {
        val catalog = providerCatalogOnly(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, healthy = false)
        val h = Harness(regionCatalog = catalog)
        assertTrue(h.hub.rankRegions(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, includeUnhealthy = false).isEmpty())
        assertNull(h.hub.enqueueSession(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            game = game(CloudGamingProvider.GEFORCE_NOW_ULTIMATE),
        ))
        assertNull(h.hub.failoverActiveRegion(CloudGamingProvider.GEFORCE_NOW_ULTIMATE))
        assertTrue(h.state.tickets.isEmpty())
    }

    @Test
    fun setPreferredProviderSwitchesAssessmentAndRegion() {
        val h = Harness()
        h.hub.setPreferredProvider(CloudGamingProvider.XBOX_CLOUD_GAMING)
        assertEquals(CloudGamingProvider.XBOX_CLOUD_GAMING, h.state.preferredProvider)
        assertEquals(60, h.state.linkAssessment.recommendedFps)
        assertEquals("xcloud-us-east", h.state.selectedRegionByProvider[CloudGamingProvider.XBOX_CLOUD_GAMING.wire])
        assertEquals(CloudLinkScorer.assess(CloudGamingProvider.XBOX_CLOUD_GAMING, h.state.linkMetrics), h.state.linkAssessment)
    }

    @Test
    fun updateLinkMetricsUpdatesStateAndAssessment() {
        val h = Harness()
        val before = h.state.linkAssessment.score
        h.hub.updateLinkMetrics(goodMetrics)
        assertEquals(goodMetrics, h.state.linkMetrics)
        assertEquals(CloudLinkScorer.assess(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, goodMetrics), h.state.linkAssessment)
        assertTrue(h.state.linkAssessment.score < before)
        assertEquals(CloudLinkQuality.GOOD, h.state.linkAssessment.quality)
        h.hub.updateLinkMetrics(poorMetrics)
        assertEquals(CloudLinkQuality.POOR, h.state.linkAssessment.quality)
    }

    // ── Queue + ticket lifecycle ────────────────────────────────────────────

    @Test
    fun directConnectProvidersBecomeReadyImmediately() {
        val h = Harness()
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.STEAM_LINK,
            game = game(CloudGamingProvider.STEAM_LINK),
            queuePosition = 5,
        )
        assertNotNull(ticket)
        assertEquals(CloudTicketStatus.READY, ticket!!.status)
        assertEquals(0, ticket.queuePosition)
        assertEquals(0, ticket.etaSeconds)
        assertEquals(0, ticket.initialQueuePosition)
        assertEquals(h.now, ticket.readyAtMillis)
        assertEquals(ticket.id, h.state.latestTicketId)
        assertFalse(CloudGamingProvider.STEAM_LINK.hasQueue)
        assertFalse(CloudGamingProvider.PS_REMOTE_PLAY.hasQueue)
        assertTrue(CloudGamingProvider.XBOX_CLOUD_GAMING.hasQueue)
        assertTrue(CloudGamingProvider.AMAZON_LUNA.hasQueue)
    }

    @Test
    fun queuedTicketContainsPositionEtaAndRecommendations() {
        val h = Harness()
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.XBOX_CLOUD_GAMING,
            game = game(CloudGamingProvider.XBOX_CLOUD_GAMING, id = "halo", title = "Halo Infinite"),
            queuePosition = 3,
        )
        assertNotNull(ticket)
        ticket!!
        assertEquals(CloudTicketStatus.QUEUED, ticket.status)
        assertEquals(3, ticket.queuePosition)
        assertEquals(3, ticket.initialQueuePosition)
        assertEquals(138, ticket.etaSeconds)
        assertEquals("2:18", ticket.etaLabel)
        assertTrue(ticket.isQueued)
        assertFalse(ticket.isLive)
        assertTrue(ticket.statusLabel.contains("#3"))
        assertEquals(CloudLinkQuality.EXCELLENT, ticket.linkQuality)
        assertEquals(60, ticket.recommendedFps)
        assertEquals(45_000, ticket.recommendedBitrateKbps)
        assertEquals(4, ticket.recommendedDimming)
        assertEquals(CloudStreamCodec.HEVC, ticket.recommendedCodec)
        assertEquals("xcloud-us-east", ticket.regionId)
        assertEquals(600, ticket.idleTimeoutSeconds)
        assertEquals(60, ticket.keepAliveWarningLeadSeconds)
    }

    @Test
    fun queueEstimatorScalesWithPositionLoadAndFormatting() {
        val lowLoad = CloudRegion("r1", CloudGamingProvider.XBOX_CLOUD_GAMING, "A", "US", "a.example.com", capacityLoadPercent = 0)
        val highLoad = lowLoad.copy(id = "r2", capacityLoadPercent = 96)
        val near = CloudQueueEstimator.estimateWaitSeconds(CloudGamingProvider.XBOX_CLOUD_GAMING, 1, lowLoad)
        val far = CloudQueueEstimator.estimateWaitSeconds(CloudGamingProvider.XBOX_CLOUD_GAMING, 4, lowLoad)
        assertEquals(45, near)
        assertEquals(180, far)
        assertTrue(CloudQueueEstimator.estimateWaitSeconds(CloudGamingProvider.XBOX_CLOUD_GAMING, 4, highLoad) > far)
        assertEquals(0, CloudQueueEstimator.estimateWaitSeconds(CloudGamingProvider.STEAM_LINK, 4, lowLoad))
        assertEquals(0, CloudQueueEstimator.estimateWaitSeconds(CloudGamingProvider.XBOX_CLOUD_GAMING, 0, lowLoad))
        assertEquals("0:00", CloudQueueEstimator.formatEta(0))
        assertEquals("2:05", CloudQueueEstimator.formatEta(125))
        assertEquals("0:00", CloudQueueEstimator.formatEta(-5))
    }

    @Test
    fun tickAdvancesQueueProportionallyThenMarksReady() {
        val h = Harness()
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.XBOX_CLOUD_GAMING,
            game = game(CloudGamingProvider.XBOX_CLOUD_GAMING),
            queuePosition = 4,
        )!!
        assertEquals(CloudTicketStatus.QUEUED, ticket.status)
        assertEquals(4, ticket.queuePosition)
        assertEquals(183, ticket.etaSeconds)

        h.now += 30_000L
        h.hub.tick()
        val midway = h.hub.ticket(ticket.id)!!
        assertEquals(CloudTicketStatus.QUEUED, midway.status)
        assertEquals(153, midway.etaSeconds)
        assertEquals(4, midway.queuePosition)

        h.now += 90_000L
        h.hub.tick()
        val further = h.hub.ticket(ticket.id)!!
        assertEquals(CloudTicketStatus.QUEUED, further.status)
        assertEquals(63, further.etaSeconds)
        assertEquals(2, further.queuePosition)

        h.now = ticket.createdAtMillis + ticket.initialEtaSeconds * 1000L - 1L
        h.hub.tick()
        assertEquals(CloudTicketStatus.QUEUED, h.hub.ticket(ticket.id)!!.status)

        h.now = ticket.createdAtMillis + ticket.initialEtaSeconds * 1000L
        h.hub.tick()
        val ready = h.hub.ticket(ticket.id)!!
        assertEquals(CloudTicketStatus.READY, ready.status)
        assertEquals(0, ready.queuePosition)
        assertEquals(0, ready.etaSeconds)
        assertEquals(ticket.createdAtMillis + ticket.initialEtaSeconds * 1000L, ready.readyAtMillis)
        assertTrue(ready.statusLabel.contains("Ready"))
    }

    @Test
    fun manualQueueUpdateMovesToReadyAndIgnoresActiveTickets() {
        val h = Harness()
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.AMAZON_LUNA,
            game = game(CloudGamingProvider.AMAZON_LUNA),
            queuePosition = 2,
        )!!
        val moved = h.hub.updateQueue(ticket.id, queuePosition = 1, etaSeconds = 25)
        assertNotNull(moved)
        assertEquals(1, moved!!.queuePosition)
        assertEquals(25, moved.etaSeconds)

        h.now = 123_456L
        val ready = h.hub.updateQueue(ticket.id, queuePosition = 0, etaSeconds = 0)
        assertNotNull(ready)
        assertEquals(CloudTicketStatus.READY, ready!!.status)
        assertEquals(123_456L, ready.readyAtMillis)
        assertNull(h.hub.updateQueue("missing-ticket", 1, 10))

        val started = h.hub.startSession(ticket.id)!!
        assertEquals(CloudTicketStatus.ACTIVE, started.status)
        assertNull(h.hub.updateQueue(ticket.id, 1, 10))
    }

    @Test
    fun startSessionRequiresReadyTicket() {
        val h = Harness()
        val queued = h.hub.enqueueSession(
            provider = CloudGamingProvider.XBOX_CLOUD_GAMING,
            game = game(CloudGamingProvider.XBOX_CLOUD_GAMING),
            queuePosition = 1,
        )!!
        assertNull(h.hub.startSession(queued.id))
        h.now = queued.createdAtMillis + queued.initialEtaSeconds * 1000L
        h.hub.tick()
        val started = h.hub.startSession(queued.id)
        assertNotNull(started)
        assertEquals(CloudTicketStatus.ACTIVE, started!!.status)
        assertEquals(h.now, started.startedAtMillis)
        assertEquals(h.now, started.lastInputAtMillis)
        assertEquals(queued.id, h.state.activeTicketId)
        assertTrue(started.isLive)
        assertFalse(started.isTerminal)
        assertEquals(CloudTicketStatus.ACTIVE, h.state.activeTicket?.status)
    }

    @Test
    fun startSessionReplacesPreviousActiveSessionForSameProvider() {
        val h = Harness()
        val first = h.hub.enqueueSession(
            provider = CloudGamingProvider.STEAM_LINK,
            game = game(CloudGamingProvider.STEAM_LINK, id = "first", title = "First"),
        )!!
        h.now = 110_000L
        h.hub.startSession(first.id)

        val second = h.hub.enqueueSession(
            provider = CloudGamingProvider.STEAM_LINK,
            game = game(CloudGamingProvider.STEAM_LINK, id = "second", title = "Second"),
        )!!
        h.now = 125_000L
        val startedSecond = h.hub.startSession(second.id)
        assertNotNull(startedSecond)
        assertEquals(second.id, h.state.activeTicketId)

        val old = h.hub.ticket(first.id)!!
        assertEquals(CloudTicketStatus.DISCONNECTED, old.status)
        assertEquals("Replaced by new session", old.disconnectReason)
        assertEquals(125_000L, old.disconnectedAtMillis)
        assertEquals(1, h.state.recentSessions.size)
        assertEquals("first", h.state.recentSessions.first().gameId)
        assertEquals(15L, h.state.recentSessions.first().durationSeconds)
    }

    // ── Idle warning + keep-alive ───────────────────────────────────────────

    private fun Harness.startDirectSession(
        provider: CloudGamingProvider = CloudGamingProvider.PS_REMOTE_PLAY,
        timeoutSeconds: Int = 120,
        leadSeconds: Int = 30,
    ): CloudSessionTicket {
        val ticket = hub.enqueueSession(
            provider = provider,
            game = game(provider),
            idleTimeoutSeconds = timeoutSeconds,
            keepAliveLeadSeconds = leadSeconds,
        )!!
        return hub.startSession(ticket.id)!!
    }

    @Test
    fun idleWarningFiresBeforeAutoDisconnectDeadline() {
        val h = Harness()
        val active = h.startDirectSession(timeoutSeconds = 120, leadSeconds = 30)
        val start = active.startedAtMillis!!
        assertEquals(start + 90_000L, active.idleWarningAtDeadlineMillis())
        assertEquals(start + 120_000L, active.idleExpireAtMillis())

        h.now = start + 89_999L
        h.hub.tick()
        assertEquals(CloudTicketStatus.ACTIVE, h.hub.ticket(active.id)!!.status)
        assertNull(h.state.idleWarningTicketId)

        h.now = start + 90_000L
        h.hub.tick()
        val warning = h.hub.ticket(active.id)!!
        assertEquals(CloudTicketStatus.IDLE_WARNING, warning.status)
        assertEquals(h.now, warning.idleWarningAtMillis)
        assertEquals(active.id, h.state.idleWarningTicketId)
        assertEquals(active.id, h.state.activeTicketId)
        assertEquals(warning, h.state.idleWarningTicket)
        assertTrue(warning.statusLabel.contains("Still playing"))
        assertEquals(30, warning.idleRemainingSeconds(h.now))
        assertEquals(30, warning.keepAliveRemainingSeconds())
    }

    @Test
    fun heartbeatClearsWarningAndExtendsIdleDeadline() {
        val h = Harness()
        val active = h.startDirectSession(timeoutSeconds = 120, leadSeconds = 30)
        h.now = active.startedAtMillis!! + 95_000L
        h.hub.tick()
        assertEquals(CloudTicketStatus.IDLE_WARNING, h.hub.ticket(active.id)!!.status)

        val acknowledged = h.hub.acknowledgeIdleWarning(active.id)
        assertNotNull(acknowledged)
        assertEquals(CloudTicketStatus.ACTIVE, acknowledged!!.status)
        assertEquals(h.now, acknowledged.lastInputAtMillis)
        assertNull(acknowledged.idleWarningAtMillis)
        assertNull(h.state.idleWarningTicketId)
        assertNull(h.state.idleWarningTicket)

        // After the keep-alive at 95s the new warning deadline is 95s + 90s.
        h.now = acknowledged.lastInputAtMillis!! + 89_999L
        h.hub.tick()
        assertEquals(CloudTicketStatus.ACTIVE, h.hub.ticket(active.id)!!.status)

        h.now += 1L
        h.hub.tick()
        assertEquals(CloudTicketStatus.IDLE_WARNING, h.hub.ticket(active.id)!!.status)
    }

    @Test
    fun idleTimeoutAutoDisconnectsAndRecordsRecentSession() {
        val h = Harness()
        val active = h.startDirectSession(timeoutSeconds = 120, leadSeconds = 30)
        h.now = active.startedAtMillis!! + 120_000L
        val next = h.hub.tick()
        val expired = h.hub.ticket(active.id)!!
        assertEquals(CloudTicketStatus.DISCONNECTED, expired.status)
        assertEquals("Idle timeout", expired.disconnectReason)
        assertEquals(h.now, expired.disconnectedAtMillis)
        assertTrue(expired.isTerminal)
        assertFalse(expired.isLive)
        assertNull(h.state.activeTicketId)
        assertNull(h.state.idleWarningTicketId)
        assertEquals(1, next.recentSessions.size)
        val recent = next.recentSessions.first()
        assertEquals(active.id, recent.ticketId)
        assertEquals("PlayStation Remote Play", recent.provider.label)
        assertEquals(120L, recent.durationSeconds)
        assertEquals(active.linkQuality, recent.quality)
        assertEquals(active.recommendedFps, recent.recommendedFps)
    }

    @Test
    fun recordInputResetsTimerAndUnknownTicketReturnsNull() {
        val h = Harness()
        assertNull(h.hub.heartbeat("missing"))
        assertNull(h.hub.recordInput("missing"))
        val active = h.startDirectSession()
        h.now += 10_000L
        val updated = h.hub.recordInput(active.id)
        assertNotNull(updated)
        assertEquals(h.now, updated!!.lastInputAtMillis)
        assertEquals(CloudTicketStatus.ACTIVE, updated.status)
    }

    @Test
    fun idlePolicyClampsValuesIntoSupportedRange() {
        val h = Harness()
        h.hub.setIdlePolicy(timeoutSeconds = 5, leadSeconds = 100)
        assertEquals(30, h.state.defaultIdleTimeoutSeconds)
        assertEquals(25, h.state.keepAliveLeadSeconds)
        h.hub.setIdlePolicy(timeoutSeconds = 99_999, leadSeconds = 1)
        assertEquals(3600, h.state.defaultIdleTimeoutSeconds)
        assertEquals(5, h.state.keepAliveLeadSeconds)
        h.hub.setIdlePolicy(timeoutSeconds = 300, leadSeconds = 45)
        assertEquals(300, h.state.defaultIdleTimeoutSeconds)
        assertEquals(45, h.state.keepAliveLeadSeconds)
    }

    @Test
    fun disconnectCancelsQueuedTicketWithoutRecordingRecent() {
        val h = Harness()
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.XBOX_CLOUD_GAMING,
            game = game(CloudGamingProvider.XBOX_CLOUD_GAMING),
            queuePosition = 2,
        )!!
        val cancelled = h.hub.cancelTicket(ticket.id)
        assertNotNull(cancelled)
        assertEquals(CloudTicketStatus.DISCONNECTED, cancelled!!.status)
        assertEquals("Cancelled", cancelled.disconnectReason)
        assertTrue(h.state.recentSessions.isEmpty())
        assertNull(h.hub.disconnectSession("missing"))
        val alreadyEnded = h.hub.disconnectSession(ticket.id)
        assertNotNull(alreadyEnded)
        assertEquals(CloudTicketStatus.DISCONNECTED, alreadyEnded!!.status)
        assertTrue(h.state.recentSessions.isEmpty())
    }

    @Test
    fun disconnectActiveSessionRecordsRecentWithReason() {
        val h = Harness()
        val active = h.startDirectSession(provider = CloudGamingProvider.STEAM_LINK)
        h.now += 42_000L
        val ended = h.hub.disconnectSession(active.id, reason = "User exited to workspace")
        assertNotNull(ended)
        assertEquals(CloudTicketStatus.DISCONNECTED, ended!!.status)
        assertEquals("User exited to workspace", ended.disconnectReason)
        assertEquals("User exited to workspace", h.hub.ticket(active.id)?.statusLabel)
        assertEquals(1, h.state.recentSessions.size)
        assertEquals(42L, h.state.recentSessions.first().durationSeconds)
        assertNull(h.state.activeTicketId)
    }

    // ── Favorites + recent library ──────────────────────────────────────────

    @Test
    fun favoritesAddUpdateDedupeToggleAndRemove() {
        val h = Harness()
        val game = CloudGame(
            id = "  fortnite ",
            title = "  Fortnite  ",
            provider = CloudGamingProvider.XBOX_CLOUD_GAMING,
            genre = " Battle Royale ",
            deepLinkPath = " fortnite ",
        )
        h.hub.addFavoriteGame(game)
        assertEquals(1, h.state.favoriteCount)
        val stored = h.state.favoriteGames.first()
        assertEquals("fortnite", stored.id)
        assertEquals("Fortnite", stored.title)
        assertEquals("Battle Royale", stored.genre)
        assertEquals("fortnite", stored.deepLinkPath)
        assertEquals(game.provider.accentArgb, stored.accentArgb)

        h.hub.addFavoriteGame(stored.copy(title = "Fortnite Chapter 6"))
        assertEquals(1, h.state.favoriteGames.size)
        assertEquals("Fortnite Chapter 6", h.state.favoriteGames.first().title)

        h.hub.addFavoriteGame(CloudGame(id = "   ", title = "Ignored", provider = CloudGamingProvider.STEAM_LINK))
        assertEquals(1, h.state.favoriteGames.size)
        assertTrue(h.hub.isFavorite(" fortnite "))
        assertFalse(h.hub.isFavorite("halo"))

        h.hub.toggleFavoriteGame(stored.copy(id = "halo", title = "Halo Infinite", provider = CloudGamingProvider.XBOX_CLOUD_GAMING))
        assertEquals(2, h.state.favoriteGames.size)
        h.hub.toggleFavoriteGame(stored)
        assertEquals(1, h.state.favoriteGames.size)
        assertFalse(h.hub.isFavorite("fortnite"))
        h.hub.removeFavoriteGame("halo")
        assertEquals(0, h.state.favoriteGames.size)
    }

    @Test
    fun gameNormalizationFallsBackToIdForBlankTitle() {
        val game = CloudGame(id = "  minecraft ", title = "  ", provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE)
        val normalized = game.normalized()
        assertEquals("minecraft", normalized.id)
        assertEquals("minecraft", normalized.title)
        assertNull(normalized.deepLinkPath)
    }

    @Test
    fun recentSessionsKeepNewestTwentyAndCanBeCleared() {
        val h = Harness()
        repeat(25) { index ->
            h.now = 200_000L + index * 2_000L
            val provider = CloudGamingProvider.STEAM_LINK
            val ticket = h.hub.enqueueSession(
                provider = provider,
                game = game(provider, id = "game-$index", title = "Game $index"),
            )!!
            h.hub.startSession(ticket.id)
            h.now += 1_000L
            h.hub.disconnectSession(ticket.id)
        }
        assertEquals(CloudHubState.MAX_RECENT_SESSIONS, h.state.recentSessions.size)
        assertEquals("game-24", h.state.recentSessions.first().gameId)
        assertEquals("game-5", h.state.recentSessions.last().gameId)
        h.hub.clearRecentSessions()
        assertTrue(h.state.recentSessions.isEmpty())
    }

    // ── Quick-launch command builder ────────────────────────────────────────

    @Test
    fun quickLaunchBuildsHyperGamingCommandBatch() {
        val h = Harness()
        val fortnite = game(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            id = "fortnite",
            title = "Fortnite",
            path = "fortnite",
        )
        val commands = h.hub.quickLaunch(fortnite)
        assertEquals(5, commands.size)

        val mode = commands[0] as SwitchModeCommand
        assertEquals(AuraMode.HYPER_GAMING, mode.mode)

        val open = commands[1] as OpenAppCommand
        assertEquals("geforcenow://launch/fortnite", open.target)
        assertEquals(WindowKind.DP_IN_STREAM, open.kind)
        assertEquals(WindowSlot.CENTER, open.slot)
        assertEquals(WindowKind.DP_IN_STREAM.defaultWidthMeters, open.widthMeters!!, 0f)
        assertEquals(1.6f, open.aspectRatio!!, 0.0001f)
        assertEquals(CloudGamingSessionHub.HYPER_GAMING_CURVE_DEG, open.curveDeg!!, 0f)

        val refresh = commands[2] as SetRefreshRateCommand
        assertEquals(120, refresh.hz)

        val dimming = commands[3] as SetElectrochromicDimmingCommand
        assertEquals(4, dimming.level)
        assertEquals(false, dimming.auto)

        val profile = commands[4] as GamingProfileCommand
        assertEquals(true, profile.dpInEnabled)
        assertEquals(true, profile.lowLatencyMode)
        assertEquals(true, profile.fpsOverlay)
        assertEquals(false, profile.crosshairHud)
        assertEquals("open_app", open.name)
        assertEquals("switch_mode", mode.name)
    }

    @Test
    fun pwaFallbackUsesWebPanelAndHttpsTarget() {
        val h = Harness()
        val fortnite = game(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            id = "fortnite",
            title = "Fortnite",
            path = "fortnite",
        )
        val plan = h.hub.buildQuickLaunchPlan(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            game = fortnite,
            usePwaFallback = true,
        )
        assertTrue(plan.usePwaFallback)
        assertEquals(WindowKind.WEB_PANEL, plan.windowKind)
        assertEquals("https://play.geforcenow.com/fortnite", plan.targetUri)
        assertEquals("https://play.geforcenow.com", plan.pwaFallbackUrl)
        assertEquals(WindowKind.WEB_PANEL.defaultWidthMeters, plan.widthMeters, 0f)
        assertEquals(WindowSlot.CENTER, plan.slot)
        val open = plan.toCommands()[1] as OpenAppCommand
        assertEquals(WindowKind.WEB_PANEL, open.kind)
        assertEquals("https://play.geforcenow.com/fortnite", open.target)
    }

    @Test
    fun quickLaunchFor60FpsProviderUses72HzRefreshAndDeepLink() {
        val h = Harness(initialMetrics = excellentMetrics)
        val halo = game(
            provider = CloudGamingProvider.XBOX_CLOUD_GAMING,
            id = "halo-infinite",
            title = "Halo Infinite",
            path = "halo-infinite",
        )
        val plan = h.hub.buildQuickLaunchPlan(CloudGamingProvider.XBOX_CLOUD_GAMING, halo)
        assertEquals("xboxcloud://play/launch/halo-infinite", plan.targetUri)
        assertEquals(60, plan.targetFps)
        assertEquals(72, plan.targetRefreshHz)
        assertEquals(1920, plan.targetWidth)
        assertEquals(1080, plan.targetHeight)
        assertEquals(CloudStreamCodec.HEVC, plan.recommendedCodec)
        assertTrue(plan.hdrRecommended)
        assertEquals(4, plan.recommendedDimming)
        assertEquals(AuraMode.HYPER_GAMING, plan.mode)
        assertTrue(plan.targetLabel.contains("60 FPS"))
        val commands = plan.toCommands()
        assertEquals(72, (commands[2] as SetRefreshRateCommand).hz)
    }

    @Test
    fun quickLaunchAdaptsRefreshAndResolutionToLinkQuality() {
        val h = Harness(initialMetrics = goodMetrics)
        val gameGfn = game(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, id = "cyberpunk", title = "Cyberpunk 2077")
        val goodPlan = h.hub.buildQuickLaunchPlan(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, gameGfn)
        assertEquals(90, goodPlan.targetFps)
        assertEquals(90, goodPlan.targetRefreshHz)
        assertEquals(56_000, goodPlan.recommendedBitrateKbps)
        assertEquals(CloudStreamCodec.AV1, goodPlan.recommendedCodec)

        h.hub.updateLinkMetrics(fairMetrics)
        val fairPlan = h.hub.buildQuickLaunchPlan(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, gameGfn)
        assertEquals(60, fairPlan.targetFps)
        assertEquals(72, fairPlan.targetRefreshHz)
        assertEquals(1920, fairPlan.targetWidth)
        assertEquals(1080, fairPlan.targetHeight)
        assertEquals(CloudStreamCodec.HEVC, fairPlan.recommendedCodec)
        assertEquals(3, fairPlan.recommendedDimming)
        assertFalse(fairPlan.hdrRecommended)

        h.hub.updateLinkMetrics(poorMetrics)
        val poorPlan = h.hub.buildQuickLaunchPlan(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, gameGfn)
        assertEquals(1280, poorPlan.targetWidth)
        assertEquals(720, poorPlan.targetHeight)
        assertEquals(CloudStreamCodec.H264, poorPlan.recommendedCodec)
        assertEquals(2, poorPlan.recommendedDimming)
        assertEquals(1.7777f, poorPlan.aspectRatio, 0.01f)
    }

    @Test
    fun quickLaunchWithoutPathUsesProviderBaseUris() {
        val h = Harness()
        val gfnGame = game(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, id = "lib", title = "Library")
        val plan = h.hub.buildQuickLaunchPlan(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, gfnGame)
        assertEquals("geforcenow://launch", plan.targetUri)
        assertEquals("gfn-us-east", plan.regionId)

        val absolutePath = game(
            CloudGamingProvider.AMAZON_LUNA,
            id = "luna",
            title = "Luna",
            path = "https://luna.amazon.com/game/luna",
        )
        val absolutePlan = h.hub.buildQuickLaunchPlan(
            CloudGamingProvider.AMAZON_LUNA,
            absolutePath,
            regionId = "luna-us-east",
        )
        assertEquals("https://luna.amazon.com/game/luna", absolutePlan.targetUri)
        assertEquals("luna-us-east", absolutePlan.regionId)
    }

    @Test
    fun quickLaunchStoresPlanAndMarksFavoriteLastPlayed() {
        val h = Harness()
        val fortnite = game(
            CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            id = "fortnite",
            title = "Fortnite",
            path = "fortnite",
        )
        h.hub.addFavoriteGame(fortnite)
        h.now = 555_000L
        val commands = h.hub.quickLaunch(fortnite)
        assertTrue(commands.size >= 2)
        val plan = h.state.lastLaunchPlan
        assertNotNull(plan)
        assertEquals("fortnite", plan!!.gameId)
        assertEquals(CloudGamingProvider.GEFORCE_NOW_ULTIMATE, plan.provider)
        assertEquals("gfn-us-east", plan.regionId)
        assertEquals("gfn-us-east", h.state.selectedRegionByProvider[CloudGamingProvider.GEFORCE_NOW_ULTIMATE.wire])
        assertEquals(555_000L, h.state.favoriteGames.first().lastPlayedAtMillis)
    }

    // ── JSON persistence ────────────────────────────────────────────────────

    @Test
    fun snapshotJsonRoundTripsFavoritesTicketsRecentsAndPlan() {
        val h = Harness()
        val gameGfn = game(
            CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            id = "cyberpunk",
            title = "Cyberpunk 2077",
            path = "cyberpunk",
        )
        h.hub.addFavoriteGame(gameGfn)
        val ticket = h.hub.enqueueSession(
            provider = CloudGamingProvider.GEFORCE_NOW_ULTIMATE,
            game = gameGfn,
            queuePosition = 2,
            estimatedWaitSeconds = 90,
        )!!
        h.now = 100_000L + 90_000L
        h.hub.tick()
        h.now += 5_000L
        h.hub.startSession(ticket.id)
        h.hub.quickLaunch(gameGfn)
        val json = h.hub.snapshotJson()
        assertTrue(json.contains("\"favoriteGames\""))
        assertTrue(json.contains("\"lastLaunchPlan\""))
        assertTrue(json.contains("cyberpunk"))

        val restored = CloudGamingSessionHub(clock = { h.now })
        val state = restored.restoreJson(json)
        assertNotNull(state)
        assertEquals(1, state!!.favoriteGames.size)
        assertEquals("Cyberpunk 2077", state.favoriteGames.first().title)
        assertEquals(1, state.tickets.size)
        assertEquals(CloudTicketStatus.ACTIVE, state.tickets.first().status)
        assertEquals("cyberpunk", state.lastLaunchPlan?.gameId)
        assertEquals("cyberpunk", restored.state.value.lastLaunchPlan?.gameId)
        assertNotNull(restored.ticket(ticket.id))

        val pretty = h.hub.snapshotJson(prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        val fromJson = CloudGamingSessionHub.fromJson(pretty, clock = { h.now })
        assertEquals(1, fromJson.state.value.favoriteGames.size)
    }

    @Test
    fun restoreJsonRejectsInvalidPayloadAndLeavesStateUntouched() {
        val h = Harness()
        h.hub.addFavoriteGame(game(CloudGamingProvider.STEAM_LINK))
        val before = h.state

        assertNull(h.hub.restoreJson("not json at all"))
        assertNull(h.hub.restoreJson("""{"definitely":"wrong"}"""))
        assertEquals(before, h.state)
        assertNull(CloudGamingSessionHub.decodeState("{broken"))
        assertNotNull(CloudGamingSessionHub.decodeState(h.hub.snapshotJson()))
    }

    @Test
    fun restoredStateSanitizesDerivedIdsAndClampsPolicy() {
        val h = Harness()
        val active = h.startDirectSession(timeoutSeconds = 120, leadSeconds = 30)
        val json = h.hub.snapshotJson()
        val tampered = json
            .replace("\"activeTicketId\":\"${active.id}\"", "\"activeTicketId\":\"ghost\"")
            .replace("\"latestTicketId\":\"${active.id}\"", "\"latestTicketId\":\"phantom\"")
        val target = CloudGamingSessionHub(clock = { h.now })
        val restored = target.restoreJson(tampered)
        assertNotNull(restored)
        restored!!
        assertNull(restored.activeTicketId)
        assertNull(restored.latestTicketId)
        assertNull(restored.idleWarningTicketId)
        assertEquals(1, restored.tickets.size)
        assertEquals(active.id, restored.tickets.first().id)
        assertEquals(CloudLinkScorer.assess(restored.preferredProvider, restored.linkMetrics), restored.linkAssessment)
    }
}
