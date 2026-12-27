package com.bloodaura.workspace.displays

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpatialScreenShareReceiverTest {

    private fun request(
        sessionId: String = "session-1",
        sourceAddress: String = "192.168.1.25",
        hostId: String = "host-1",
        presenterId: String = "presenter-a",
        offered: List<ScreenShareCodec> = ScreenShareCodec.preferenceOrder,
        preferred: ScreenShareCodec? = null,
        widthPx: Int = 1920,
        heightPx: Int = 1080,
        refreshHz: Int = 60,
        bitrateKbps: Int = 12_000,
        window: ScreenShareWindowSpec? = null,
    ) = ScreenShareRequest(
        sessionId = sessionId,
        sourceAddress = sourceAddress,
        hostId = hostId,
        hostName = "Studio Mac",
        presenterId = presenterId,
        offeredCodecs = offered,
        preferredCodec = preferred,
        widthPx = widthPx,
        heightPx = heightPx,
        refreshHz = refreshHz,
        bitrateKbps = bitrateKbps,
        window = window,
    )

    private fun started(
        receiver: SpatialScreenShareReceiver = SpatialScreenShareReceiver(),
        request: ScreenShareRequest = request(),
    ): ScreenShareSessionState {
        val result = receiver.acceptIncoming(request)
        assertTrue("expected acceptance, got ${result.rejection}", result.accepted)
        return result.state
    }

    // ── RFC-1918 LAN source validation ──────────────────────────────────────

    @Test
    fun rfc1918_acceptsAllThreePrivateRanges() {
        val valid = listOf(
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.20.10.5",
            "172.31.255.254",
            "192.168.0.1",
            "192.168.1.25",
            "192.168.255.254",
            "  192.168.1.42  ",
        )
        valid.forEach { address ->
            assertTrue("Should accept $address", SpatialScreenShareReceiver.isRfc1918LanAddress(address))
        }
    }

    @Test
    fun rfc1918_rejectsPublicLoopbackLinkLocalMalformedAndLeadingZeros() {
        val invalid = listOf(
            null,
            "",
            "   ",
            "8.8.8.8",
            "1.1.1.1",
            "172.15.255.255",
            "172.32.0.1",
            "192.167.1.1",
            "192.169.1.1",
            "127.0.0.1",
            "169.254.1.1",
            "0.0.0.0",
            "255.255.255.255",
            "192.168.01.1",
            "10.0.0.256",
            "10.0.0",
            "10.0.0.1.2",
            "10.0.0.-1",
            "10.0.0.a",
            "::1",
            "fe80::1",
            "c0a8:0101",
        )
        invalid.forEach { address ->
            assertFalse("Should reject ${address ?: "null"}", SpatialScreenShareReceiver.isRfc1918LanAddress(address))
        }
    }

    @Test
    fun acceptIncoming_rejectsNonRfc1918SourceWithoutMutatingState() {
        val receiver = SpatialScreenShareReceiver()
        val before = receiver.current
        val result = receiver.acceptIncoming(request(sourceAddress = "8.8.8.8"))
        assertFalse(result.accepted)
        assertEquals(ScreenShareRejection.SOURCE_NOT_RFC1918, result.rejection)
        assertEquals(before, receiver.current)
        assertEquals(ScreenShareStatus.IDLE, receiver.current.status)
        assertFalse(receiver.current.active)
    }

    // ── Codec negotiation ───────────────────────────────────────────────────

    @Test
    fun codecNegotiation_prefersAv1ThenHevcThenH264() {
        val receiver = SpatialScreenShareReceiver()

        val av1 = receiver.acceptIncoming(
            request(offered = listOf(ScreenShareCodec.H264, ScreenShareCodec.HEVC, ScreenShareCodec.AV1)),
        )
        assertTrue(av1.accepted)
        assertEquals(ScreenShareCodec.AV1, av1.state.codec)
        assertEquals(listOf(ScreenShareCodec.H264, ScreenShareCodec.HEVC, ScreenShareCodec.AV1), av1.state.offeredCodecs)

        val hevcReceiver = SpatialScreenShareReceiver()
        val hevc = hevcReceiver.acceptIncoming(
            request(offered = listOf(ScreenShareCodec.HEVC, ScreenShareCodec.H264)),
        )
        assertEquals(ScreenShareCodec.HEVC, hevc.state.codec)

        val h264Receiver = SpatialScreenShareReceiver()
        val h264 = h264Receiver.acceptIncoming(request(offered = listOf(ScreenShareCodec.H264)))
        assertEquals(ScreenShareCodec.H264, h264.state.codec)
    }

    @Test
    fun codecNegotiation_honorsExplicitPreferredCodecWhenSupported() {
        val receiver = SpatialScreenShareReceiver()
        val result = receiver.acceptIncoming(
            request(
                offered = listOf(ScreenShareCodec.AV1, ScreenShareCodec.HEVC, ScreenShareCodec.H264),
                preferred = ScreenShareCodec.HEVC,
            ),
        )
        assertTrue(result.accepted)
        assertEquals(ScreenShareCodec.HEVC, result.state.codec)

        val fallback = SpatialScreenShareReceiver().acceptIncoming(
            request(
                offered = listOf(ScreenShareCodec.H264),
                preferred = ScreenShareCodec.AV1,
            ),
        )
        assertEquals(ScreenShareCodec.H264, fallback.state.codec)
    }

    @Test
    fun codecNegotiation_respectsReceiverSupportedSubsetAndCustomPreference() {
        val receiver = SpatialScreenShareReceiver(
            supportedCodecs = listOf(ScreenShareCodec.HEVC, ScreenShareCodec.H264),
            codecPreference = listOf(ScreenShareCodec.H264, ScreenShareCodec.HEVC),
        )
        val result = receiver.acceptIncoming(
            request(offered = listOf(ScreenShareCodec.AV1, ScreenShareCodec.HEVC, ScreenShareCodec.H264)),
        )
        assertTrue(result.accepted)
        assertEquals(ScreenShareCodec.H264, result.state.codec)

        val noCommon = SpatialScreenShareReceiver(
            supportedCodecs = listOf(ScreenShareCodec.AV1),
        ).acceptIncoming(request(offered = listOf(ScreenShareCodec.H264)))
        assertFalse(noCommon.accepted)
        assertEquals(ScreenShareRejection.UNSUPPORTED_CODEC, noCommon.rejection)
    }

    @Test
    fun codecMetadata_isCompleteAndOrderedByEfficiency() {
        assertEquals(3, ScreenShareCodec.entries.size)
        assertEquals(
            listOf(ScreenShareCodec.AV1, ScreenShareCodec.HEVC, ScreenShareCodec.H264),
            ScreenShareCodec.preferenceOrder,
        )
        ScreenShareCodec.entries.forEach { codec ->
            assertTrue(codec.wireName.isNotBlank())
            assertTrue(codec.displayName.isNotBlank())
            assertTrue(codec.mimeType.startsWith("video/"))
            assertTrue(codec.bitrateEfficiency > 0f)
        }
    }

    // ── Session acceptance & validation ────────────────────────────────────

    @Test
    fun acceptIncoming_populatesStreamingStateAndDefaultsPresenterToHost() {
        val receiver = SpatialScreenShareReceiver(
            initialWindow = ScreenShareWindowSpec(id = "curved-main", title = "Main Share"),
        )
        val result = receiver.acceptIncoming(
            request(
                sessionId = "  sess-9 ",
                hostId = " host-a ",
                presenterId = "   ",
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 90,
                bitrateKbps = 20_000,
            ),
        )
        assertTrue(result.accepted)
        val state = result.state
        assertEquals(state, receiver.current)
        assertEquals(state, receiver.state.value)
        assertEquals(ScreenShareStatus.STREAMING, state.status)
        assertTrue(state.active)
        assertEquals("sess-9", state.sessionId)
        assertEquals("host-a", state.hostId)
        assertEquals("Studio Mac", state.hostName)
        assertEquals("host-a", state.presenterId)
        assertEquals(listOf("host-a"), state.presenterHistory)
        assertEquals("192.168.1.25", state.sourceAddress)
        assertEquals(ScreenShareCodec.AV1, state.codec)
        assertEquals("curved-main", state.window.id)
        assertTrue(state.ladder.isNotEmpty())
        assertNotNull(state.currentRung)
        assertEquals(state.currentRung!!.widthPx, state.resolutionWidthPx)
        assertEquals(state.currentRung!!.heightPx, state.resolutionHeightPx)
        assertEquals(state.currentRung!!.refreshHz, state.refreshHz)
        assertEquals(state.currentRung!!.bitrateKbps, state.bitrateKbps)
        assertEquals(1, state.generation)
    }

    @Test
    fun acceptIncoming_rejectsInvalidRequestsAndActiveSecondSession() {
        val receiver = SpatialScreenShareReceiver()

        assertEquals(
            ScreenShareRejection.INVALID_SESSION_ID,
            receiver.acceptIncoming(request(sessionId = "  ")).rejection,
        )
        assertEquals(
            ScreenShareRejection.UNAUTHORIZED_HOST,
            receiver.acceptIncoming(request(hostId = " ")).rejection,
        )
        assertEquals(
            ScreenShareRejection.INVALID_RESOLUTION,
            receiver.acceptIncoming(request(widthPx = 0)).rejection,
        )
        assertEquals(
            ScreenShareRejection.INVALID_RESOLUTION,
            receiver.acceptIncoming(request(heightPx = -1)).rejection,
        )
        assertEquals(
            ScreenShareRejection.INVALID_REFRESH_RATE,
            receiver.acceptIncoming(request(refreshHz = 0)).rejection,
        )
        assertEquals(
            ScreenShareRejection.INVALID_BITRATE,
            receiver.acceptIncoming(request(bitrateKbps = 0)).rejection,
        )
        assertEquals(
            ScreenShareRejection.UNSUPPORTED_CODEC,
            receiver.acceptIncoming(request(offered = emptyList())).rejection,
        )

        assertTrue(receiver.acceptIncoming(request()).accepted)
        val second = receiver.acceptIncoming(request(sessionId = "session-2"))
        assertFalse(second.accepted)
        assertEquals(ScreenShareRejection.ALREADY_STREAMING, second.rejection)
        assertEquals("session-1", receiver.current.sessionId)
    }

    @Test
    fun acceptIncoming_enforcesAuthorizedHostAllowListWhenConfigured() {
        val receiver = SpatialScreenShareReceiver(
            authorizedHostIds = setOf(" host-1 ", "host-2"),
        )
        val denied = receiver.acceptIncoming(request(hostId = "host-3"))
        assertFalse(denied.accepted)
        assertEquals(ScreenShareRejection.UNAUTHORIZED_HOST, denied.rejection)

        val allowed = receiver.acceptIncoming(request(hostId = "host-2"))
        assertTrue(allowed.accepted)
        assertEquals("host-2", allowed.state.hostId)
    }

    // ── Adaptive bitrate / FPS ladder ──────────────────────────────────────

    @Test
    fun ladder_reaches4K120AndClampsHigherRequests() {
        val receiver = SpatialScreenShareReceiver()
        val state = started(
            receiver = receiver,
            request = request(widthPx = 7680, heightPx = 4320, refreshHz = 240, bitrateKbps = 60_000),
        )
        val top = state.ladder.first()
        assertEquals(3840, top.widthPx)
        assertEquals(2160, top.heightPx)
        assertEquals(120, top.refreshHz)
        assertEquals(48_000, top.bitrateKbps)
        assertEquals(top, state.currentRung)
        assertEquals(3840, state.resolutionWidthPx)
        assertEquals(2160, state.resolutionHeightPx)
        assertEquals(120, state.refreshHz)
        assertTrue(state.ladder.size > 1)
        assertTrue(state.ladder.all { it.widthPx <= 3840 && it.heightPx <= 2160 && it.refreshHz <= 120 })
        for (i in 0 until state.ladder.size - 1) {
            assertTrue(state.ladder[i].pixelRate >= state.ladder[i + 1].pixelRate)
            assertTrue(state.ladder[i].bitrateKbps > state.ladder[i + 1].bitrateKbps)
        }
    }

    @Test
    fun ladder_filtersToRequestedResolutionFpsAndBitrateCeiling() {
        val receiver = SpatialScreenShareReceiver()
        val state = started(
            receiver = receiver,
            request = request(widthPx = 1920, heightPx = 1080, refreshHz = 60, bitrateKbps = 7_000),
        )
        assertEquals(1920, state.ladder.first().widthPx)
        assertEquals(1080, state.ladder.first().heightPx)
        assertEquals(60, state.ladder.first().refreshHz)
        assertTrue(state.ladder.all { it.widthPx <= 1920 && it.heightPx <= 1080 })
        assertTrue(state.ladder.all { it.refreshHz <= 60 })
        assertTrue(state.ladder.all { it.bitrateKbps <= 7_000 })
        assertTrue(state.ladder.any { it.refreshHz == 30 })
        assertFalse(state.ladder.any { it.widthPx == 3840 })
    }

    @Test
    fun ladder_usesSynthesizedRungWhenNoCanonicalRungFitsLowBudget() {
        val receiver = SpatialScreenShareReceiver()
        val state = started(
            receiver = receiver,
            request = request(widthPx = 640, heightPx = 360, refreshHz = 24, bitrateKbps = 450),
        )
        assertEquals(1, state.ladder.size)
        val rung = state.ladder.single()
        assertEquals(640, rung.widthPx)
        assertEquals(360, rung.heightPx)
        assertEquals(24, rung.refreshHz)
        assertEquals(450, rung.bitrateKbps)
        assertEquals(rung, state.currentRung)
    }

    @Test
    fun ladder_respectsReceiverConfiguredMaxima() {
        val receiver = SpatialScreenShareReceiver(
            maxWidthPx = 1920,
            maxHeightPx = 1080,
            maxFps = 60,
        )
        val ladder = receiver.buildLadder(3840, 2160, 120, 60_000)
        assertTrue(ladder.isNotEmpty())
        assertTrue(ladder.all { it.widthPx <= 1920 && it.heightPx <= 1080 && it.refreshHz <= 60 })
        assertEquals(1920, ladder.first().widthPx)
        assertEquals(1080, ladder.first().heightPx)
        assertEquals(60, ladder.first().refreshHz)
        assertTrue(receiver.buildLadder(0, 1080, 60, 10_000).isEmpty())
        assertTrue(receiver.buildLadder(1920, 0, 60, 10_000).isEmpty())
        assertTrue(receiver.buildLadder(1920, 1080, 0, 10_000).isEmpty())
        assertTrue(receiver.buildLadder(1920, 1080, 60, 0).isEmpty())
    }

    // ── Packet loss, PLI & adaptive rung changes ────────────────────────────

    @Test
    fun reportPacketLoss_triggersPliWithCooldownAndDrain() {
        val receiver = SpatialScreenShareReceiver(pliCooldownMs = 750L)
        val state = started(receiver)
        assertEquals("session-1", state.sessionId)

        val low = receiver.reportPacketLoss(0.5f, nowMs = 1_000L)
        assertTrue(low.accepted)
        assertFalse(low.pliRequested)
        assertEquals(0, low.state.pliRequestCount)
        assertNull(low.keyframeRequest)
        assertTrue(receiver.drainKeyframeRequests().isEmpty())

        val first = receiver.reportPacketLoss(3.0f, nowMs = 2_000L)
        assertTrue(first.accepted)
        assertTrue(first.pliRequested)
        assertEquals(1, first.state.pliRequestCount)
        assertEquals(2_000L, first.state.lastPliAtMs)
        val request = first.keyframeRequest
        assertNotNull(request)
        assertEquals("session-1", request!!.sessionId)
        assertEquals(ScreenShareCodec.AV1, request.codec)
        assertTrue(request.reason.contains("packet-loss"))
        assertEquals(2_000L, request.requestedAtMs)
        assertEquals(first.state.lastKeyframeRequest, request)
        val drained = receiver.drainKeyframeRequests()
        assertEquals(1, drained.size)
        assertEquals(request, drained.single())
        assertTrue(receiver.drainKeyframeRequests().isEmpty())

        // Still inside the 750 ms cooldown window.
        val suppressed = receiver.reportPacketLoss(4.0f, nowMs = 2_500L)
        assertFalse(suppressed.pliRequested)
        assertEquals(1, suppressed.state.pliRequestCount)
        assertTrue(receiver.drainKeyframeRequests().isEmpty())

        // Exactly at cooldown expiry triggers a fresh PLI.
        val second = receiver.reportPacketLoss(3.0f, nowMs = 2_750L)
        assertTrue(second.pliRequested)
        assertEquals(2, second.state.pliRequestCount)
        assertEquals(2_750L, second.state.lastPliAtMs)
        assertEquals(1, receiver.drainKeyframeRequests().size)
    }

    @Test
    fun reportPacketLoss_degradesStepsAndRecoversWithCooldown() {
        val receiver = SpatialScreenShareReceiver(recoveryCooldownMs = 2_000L)
        val initial = started(
            receiver,
            request(widthPx = 3840, heightPx = 2160, refreshHz = 120, bitrateKbps = 60_000),
        )
        assertEquals(0, initial.ladderIndex)
        assertEquals(120, initial.refreshHz)

        // Moderate loss drops exactly one rung and requests a PLI.
        val moderate = receiver.reportPacketLoss(5.0f, nowMs = 1_000L)
        assertTrue(moderate.accepted)
        assertTrue(moderate.rungChanged)
        assertTrue(moderate.pliRequested)
        assertEquals(1, moderate.state.ladderIndex)
        assertEquals(moderate.state.ladder[1], moderate.rung)
        assertEquals(moderate.rung!!.refreshHz, moderate.state.refreshHz)
        assertEquals(moderate.rung!!.bitrateKbps, moderate.state.bitrateKbps)
        assertEquals(90, moderate.state.refreshHz)

        // Low loss before recovery cooldown holds the current rung.
        val early = receiver.reportPacketLoss(0.2f, nowMs = 2_000L)
        assertTrue(early.accepted)
        assertFalse(early.rungChanged)
        assertEquals(1, early.state.ladderIndex)

        // Low loss after cooldown recovers one rung toward the ceiling.
        val recovered = receiver.reportPacketLoss(0.2f, nowMs = 3_000L)
        assertTrue(recovered.rungChanged)
        assertEquals(0, recovered.state.ladderIndex)
        assertEquals(120, recovered.state.refreshHz)
        assertTrue(recovered.state.atHighestRung)

        // Severe loss steps down two rungs at once.
        val severe = receiver.reportPacketLoss(20.0f, nowMs = 4_000L)
        assertTrue(severe.rungChanged)
        assertEquals(2, severe.state.ladderIndex)
        assertEquals(severe.state.ladder[2], severe.rung)
    }

    @Test
    fun reportPacketLoss_clampsAtLowestRungAndUpdatesEma() {
        val receiver = SpatialScreenShareReceiver(pliCooldownMs = 100L)
        val initial = started(
            receiver,
            request(widthPx = 1920, heightPx = 1080, refreshHz = 60, bitrateKbps = 7_000),
        )
        var state = initial
        var now = 1_000L
        repeat(12) {
            val result = receiver.reportPacketLoss(30.0f, nowMs = now)
            assertTrue(result.accepted)
            state = result.state
            now += 200L
        }
        assertTrue(state.atLowestRung)
        assertEquals(state.ladder.lastIndex, state.ladderIndex)
        val lowest = state.ladder.last()
        assertEquals(lowest, state.currentRung)
        assertEquals(lowest.refreshHz, state.refreshHz)
        assertEquals(lowest.bitrateKbps, state.bitrateKbps)

        // A further severe-loss report at the floor does not change rung.
        val atFloor = receiver.reportPacketLoss(20.0f, nowMs = now)
        assertFalse(atFloor.rungChanged)
        assertEquals(state.ladder.lastIndex, atFloor.state.ladderIndex)
        assertTrue(atFloor.state.packetLossEmaPercent > 0f)
        assertTrue(atFloor.state.packetLossEmaPercent <= 100f)
        assertEquals(20f, atFloor.packetLossPercent, 0.001f)
    }

    @Test
    fun reportPacketLoss_rejectsInactiveSessionInvalidLossAndNormalizesOutOfRange() {
        val idle = SpatialScreenShareReceiver()
        val inactive = idle.reportPacketLoss(5f, nowMs = 1_000L)
        assertFalse(inactive.accepted)
        assertEquals(ScreenShareRejection.NO_SESSION_ACTIVE, inactive.rejection)

        val receiver = SpatialScreenShareReceiver()
        started(receiver)
        val nan = receiver.reportPacketLoss(Float.NaN, nowMs = 1_000L)
        assertFalse(nan.accepted)
        assertEquals(ScreenShareRejection.INVALID_PACKET_LOSS, nan.rejection)
        val infinite = receiver.reportPacketLoss(Float.POSITIVE_INFINITY, nowMs = 1_000L)
        assertFalse(infinite.accepted)
        assertEquals(ScreenShareRejection.INVALID_PACKET_LOSS, infinite.rejection)

        val clampedHigh = receiver.reportPacketLoss(250f, nowMs = 1_000L)
        assertTrue(clampedHigh.accepted)
        assertEquals(100f, clampedHigh.packetLossPercent, 0.001f)

        val clampedLow = receiver.reportPacketLoss(-5f, nowMs = 2_000L)
        assertTrue(clampedLow.accepted)
        assertEquals(0f, clampedLow.packetLossPercent, 0.001f)
    }

    // ── Laser-pointer projection onto curved screen ─────────────────────────

    @Test
    fun laserProjection_centerMapsToOriginAndOutwardEdgesAreSymmetric() {
        val receiver = SpatialScreenShareReceiver()
        val window = ScreenShareWindowSpec(
            widthMeters = 2f,
            heightMeters = 1.125f,
            distanceMeters = 2f,
            curveDeg = 24f,
        )
        assertTrue(window.isCurved)

        val center = receiver.projectLaserPointer(0.5f, 0.5f, window)!!
        assertEquals(0.5f, center.normalizedX, 1e-5f)
        assertEquals(0.5f, center.normalizedY, 1e-5f)
        assertEquals(0f, center.xMeters, 1e-4f)
        assertEquals(0f, center.yMeters, 1e-4f)
        assertEquals(-2f, center.zMeters, 1e-4f)
        assertEquals(0f, center.yawDeg, 1e-3f)
        assertEquals(0f, center.pitchDeg, 1e-3f)
        assertTrue(center.withinScreen)

        val left = receiver.projectLaserPointer(0f, 0.5f, window)!!
        val right = receiver.projectLaserPointer(1f, 0.5f, window)!!
        assertTrue(left.withinScreen)
        assertTrue(right.withinScreen)
        assertTrue(left.xMeters < 0f)
        assertTrue(right.xMeters > 0f)
        assertEquals(abs(left.xMeters), abs(right.xMeters), 1e-4f)
        assertEquals(abs(left.yawDeg), abs(right.yawDeg), 1e-3f)
        assertTrue(left.yawDeg < 0f)
        assertTrue(right.yawDeg > 0f)
        assertEquals(left.zMeters, right.zMeters, 1e-4f)
        // Concave curved edges wrap toward the viewer (greater z than center).
        assertTrue(left.zMeters > center.zMeters)
        assertTrue(right.zMeters > center.zMeters)
        assertEquals(-left.yawDeg, right.yawDeg, 1e-3f)
    }

    @Test
    fun laserProjection_verticalAxisAndFlatWindowGeometry() {
        val receiver = SpatialScreenShareReceiver()
        val curved = ScreenShareWindowSpec(widthMeters = 2f, heightMeters = 1f, distanceMeters = 2f, curveDeg = 30f)
        val top = receiver.projectLaserPointer(0.5f, 0f, curved)!!
        val bottom = receiver.projectLaserPointer(0.5f, 1f, curved)!!
        assertEquals(0f, top.xMeters, 1e-4f)
        assertEquals(0.5f, top.yMeters, 1e-4f)
        assertEquals(0f, bottom.xMeters, 1e-4f)
        assertEquals(-0.5f, bottom.yMeters, 1e-4f)
        assertTrue(top.pitchDeg > 0f)
        assertTrue(bottom.pitchDeg < 0f)
        assertEquals(abs(top.pitchDeg), abs(bottom.pitchDeg), 1e-3f)

        val flat = ScreenShareWindowSpec(widthMeters = 2f, heightMeters = 1f, distanceMeters = 2f, curveDeg = 0f)
        assertFalse(flat.isCurved)
        assertEquals(0f, flat.curvatureRadiusMeters, 0f)
        val flatLeft = receiver.projectLaserPointer(0f, 0.5f, flat)!!
        val flatRight = receiver.projectLaserPointer(1f, 0.5f, flat)!!
        val flatCenter = receiver.projectLaserPointer(0.5f, 0.5f, flat)!!
        assertEquals(-1f, flatLeft.xMeters, 1e-4f)
        assertEquals(1f, flatRight.xMeters, 1e-4f)
        assertEquals(-2f, flatLeft.zMeters, 1e-4f)
        assertEquals(-2f, flatRight.zMeters, 1e-4f)
        assertEquals(flatCenter.zMeters, flatLeft.zMeters, 1e-4f)
        assertEquals(26.565f, flatRight.yawDeg, 0.01f)
    }

    @Test
    fun laserProjection_clampsOutOfRangeAndRejectsNonFinite() {
        val receiver = SpatialScreenShareReceiver()
        val window = ScreenShareWindowSpec()

        val clampedRight = receiver.projectLaserPointer(1.6f, 0.5f, window)!!
        assertEquals(1f, clampedRight.normalizedX, 1e-5f)
        assertFalse(clampedRight.withinScreen)
        val clampedTopLeft = receiver.projectLaserPointer(-0.4f, -2f, window)!!
        assertEquals(0f, clampedTopLeft.normalizedX, 1e-5f)
        assertEquals(0f, clampedTopLeft.normalizedY, 1e-5f)
        assertFalse(clampedTopLeft.withinScreen)

        assertNull(receiver.projectLaserPointer(Float.NaN, 0.5f, window))
        assertNull(receiver.projectLaserPointer(0.5f, Float.POSITIVE_INFINITY, window))
    }

    @Test
    fun laserProjection_raycastInvertsNormalizedProjectionAndMissesOutsidePanel() {
        val receiver = SpatialScreenShareReceiver()
        val curved = ScreenShareWindowSpec(widthMeters = 2f, heightMeters = 1.125f, distanceMeters = 2f, curveDeg = 30f)
        val center = receiver.raycastLaserPointer(0f, 0f, curved)!!
        assertEquals(0.5f, center.normalizedX, 1e-3f)
        assertEquals(0.5f, center.normalizedY, 1e-3f)
        assertTrue(center.withinScreen)

        val right = receiver.raycastLaserPointer(12f, 0f, curved)!!
        assertTrue(right.normalizedX > 0.5f)
        assertEquals(0.5f, right.normalizedY, 1e-2f)

        val top = receiver.raycastLaserPointer(0f, 8f, curved)!!
        assertEquals(0.5f, top.normalizedX, 1e-2f)
        assertTrue(top.normalizedY < 0.5f)

        // Round-trip a normalized edge point through the raycast direction.
        val edge = receiver.projectLaserPointer(0.8f, 0.3f, curved)!!
        val roundTrip = receiver.raycastLaserPointer(edge.yawDeg, edge.pitchDeg, curved)!!
        assertEquals(0.8f, roundTrip.normalizedX, 1e-3f)
        assertEquals(0.3f, roundTrip.normalizedY, 1e-3f)

        assertNull(receiver.raycastLaserPointer(80f, 0f, curved))
        assertNull(receiver.raycastLaserPointer(0f, Float.NaN, curved))

        val flat = ScreenShareWindowSpec(widthMeters = 2f, heightMeters = 1f, distanceMeters = 2f, curveDeg = 0f)
        val flatCenter = receiver.raycastLaserPointer(0f, 0f, flat)!!
        assertEquals(0.5f, flatCenter.normalizedX, 1e-4f)
        assertEquals(0.5f, flatCenter.normalizedY, 1e-4f)
        assertNull(receiver.raycastLaserPointer(60f, 0f, flat))
    }

    @Test
    fun updateLaserPointer_requiresActiveSessionAndTracksState() {
        val receiver = SpatialScreenShareReceiver()
        assertNull(receiver.updateLaserPointer(0.5f, 0.5f))
        assertNull(receiver.current.lastLaserPointer)
        assertEquals(0, receiver.current.laserPointerUpdates)

        started(receiver)
        val projection = receiver.updateLaserPointer(0.25f, 0.75f)
        assertNotNull(projection)
        assertEquals(projection, receiver.current.lastLaserPointer)
        assertEquals(1, receiver.current.laserPointerUpdates)
        assertTrue(projection!!.withinScreen)

        assertNull(receiver.updateLaserPointer(Float.NaN, 0.5f))
        assertEquals(1, receiver.current.laserPointerUpdates)
    }

    @Test
    fun normalizeWindow_clampsGeometryToAuraBounds() {
        val normalized = SpatialScreenShareReceiver.normalizeWindow(
            ScreenShareWindowSpec(
                id = "  ",
                title = " ",
                widthMeters = 99f,
                heightMeters = 0.01f,
                distanceMeters = 99f,
                curveDeg = 120f,
            ),
        )
        assertEquals("share-window", normalized.id)
        assertEquals("Screen Share", normalized.title)
        assertEquals(com.bloodaura.core.hardware.AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS, normalized.widthMeters, 1e-4f)
        assertEquals(com.bloodaura.core.hardware.AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS, normalized.heightMeters, 1e-4f)
        assertEquals(com.bloodaura.core.hardware.AuraHardwareProfile.MAX_RADIUS_METERS, normalized.distanceMeters, 1e-4f)
        assertEquals(com.bloodaura.core.hardware.AuraHardwareProfile.MAX_CURVE_DEG, normalized.curveDeg, 1e-4f)

        val fallback = SpatialScreenShareReceiver.normalizeWindow(
            ScreenShareWindowSpec(
                widthMeters = Float.NaN,
                heightMeters = Float.NaN,
                distanceMeters = Float.NaN,
                curveDeg = Float.NaN,
            ),
        )
        assertEquals(ScreenShareWindowSpec.DEFAULT_WIDTH_METERS, fallback.widthMeters, 1e-4f)
        assertEquals(ScreenShareWindowSpec.DEFAULT_HEIGHT_METERS, fallback.heightMeters, 1e-4f)
        assertEquals(ScreenShareWindowSpec.DEFAULT_DISTANCE_METERS, fallback.distanceMeters, 1e-4f)
        assertEquals(ScreenShareWindowSpec.DEFAULT_CURVE_DEG, fallback.curveDeg, 1e-4f)
    }

    // ── Presenter handoff & host authorization ──────────────────────────────

    @Test
    fun presenterHandoff_requiresHostAuthorizationAndMatchingSession() {
        val receiver = SpatialScreenShareReceiver()
        started(receiver, request(presenterId = "presenter-a"))

        val idle = SpatialScreenShareReceiver().requestPresenterHandoff(
            PresenterHandoffRequest("session-1", "host-1", "presenter-b", hostAuthorized = true),
            nowMs = 1_000L,
        )
        assertFalse(idle.accepted)
        assertEquals(ScreenShareRejection.NO_SESSION_ACTIVE, idle.rejection)

        val wrongSession = receiver.requestPresenterHandoff(
            PresenterHandoffRequest("other-session", "host-1", "presenter-b", hostAuthorized = true),
            nowMs = 1_000L,
        )
        assertFalse(wrongSession.accepted)
        assertEquals(ScreenShareRejection.SESSION_MISMATCH, wrongSession.rejection)

        val wrongHost = receiver.requestPresenterHandoff(
            PresenterHandoffRequest("session-1", "host-2", "presenter-b", hostAuthorized = true),
            nowMs = 1_000L,
        )
        assertFalse(wrongHost.accepted)
        assertEquals(ScreenShareRejection.UNAUTHORIZED_HOST, wrongHost.rejection)

        val unapproved = receiver.requestPresenterHandoff(
            PresenterHandoffRequest("session-1", "host-1", "presenter-b", hostAuthorized = false),
            nowMs = 1_000L,
        )
        assertFalse(unapproved.accepted)
        assertEquals(ScreenShareRejection.HOST_AUTHORIZATION_REQUIRED, unapproved.rejection)
        assertEquals("presenter-a", receiver.current.presenterId)
        assertEquals(0, receiver.current.handoffCount)
        assertNull(receiver.current.lastHandoff)
    }

    @Test
    fun presenterHandoff_validatesTargetPresenterAndSourceAddress() {
        val receiver = SpatialScreenShareReceiver()
        started(receiver, request(presenterId = "presenter-a"))

        val blank = receiver.requestPresenterHandoff(
            PresenterHandoffRequest("session-1", "host-1", "  ", hostAuthorized = true),
            nowMs = 1_000L,
        )
        assertEquals(ScreenShareRejection.INVALID_PRESENTER, blank.rejection)

        val same = receiver.requestPresenterHandoff(
            PresenterHandoffRequest("session-1", "host-1", "presenter-a", hostAuthorized = true),
            nowMs = 1_000L,
        )
        assertEquals(ScreenShareRejection.SAME_PRESENTER, same.rejection)

        val publicTarget = receiver.requestPresenterHandoff(
            PresenterHandoffRequest(
                sessionId = "session-1",
                hostId = "host-1",
                newPresenterId = "presenter-b",
                newPresenterSourceAddress = "8.8.8.8",
                hostAuthorized = true,
            ),
            nowMs = 1_000L,
        )
        assertFalse(publicTarget.accepted)
        assertEquals(ScreenShareRejection.SOURCE_NOT_RFC1918, publicTarget.rejection)
    }

    @Test
    fun presenterHandoff_authorizedRequestTransfersControlAndUpdatesHistory() {
        val receiver = SpatialScreenShareReceiver(authorizedHostIds = setOf("host-1"))
        started(receiver, request(presenterId = "presenter-a"))

        val result = receiver.requestPresenterHandoff(
            PresenterHandoffRequest(
                sessionId = "session-1",
                hostId = "host-1",
                newPresenterId = " presenter-b ",
                newPresenterSourceAddress = "10.0.0.42",
                hostAuthorized = true,
                reason = "handoff to tablet",
            ),
            nowMs = 5_000L,
        )
        assertTrue(result.accepted)
        val handoff = result.handoff
        assertNotNull(handoff)
        assertEquals("presenter-a", handoff!!.fromPresenterId)
        assertEquals("presenter-b", handoff.toPresenterId)
        assertEquals("host-1", handoff.hostId)
        assertEquals(5_000L, handoff.approvedAtMs)
        assertEquals("handoff to tablet", handoff.reason)
        val state = receiver.current
        assertEquals("presenter-b", state.presenterId)
        assertEquals(listOf("presenter-a", "presenter-b"), state.presenterHistory)
        assertEquals(1, state.handoffCount)
        assertEquals(handoff, state.lastHandoff)
        assertEquals(2, state.generation)

        val second = receiver.requestPresenterHandoff(
            PresenterHandoffRequest(
                sessionId = "session-1",
                hostId = "host-1",
                newPresenterId = "presenter-c",
                hostAuthorized = true,
            ),
            nowMs = 6_000L,
        )
        assertTrue(second.accepted)
        assertEquals("presenter-b", second.handoff!!.fromPresenterId)
        assertEquals("presenter-c", second.state.presenterId)
        assertEquals(listOf("presenter-a", "presenter-b", "presenter-c"), second.state.presenterHistory)
        assertEquals(2, second.state.handoffCount)
    }

    // ── Lifecycle, serialization & concurrency-friendly snapshots ───────────

    @Test
    fun endSession_endsActiveShareAllowsReconnectAndClearsQueue() {
        val receiver = SpatialScreenShareReceiver()
        assertFalse(receiver.endSession())

        val first = started(receiver)
        assertEquals(1, first.generation)
        assertTrue(receiver.reportPacketLoss(10f, nowMs = 1_000L).pliRequested)
        assertEquals(1, receiver.drainKeyframeRequests().size)
        assertTrue(receiver.endSession())
        assertEquals(ScreenShareStatus.ENDED, receiver.current.status)
        assertFalse(receiver.current.active)
        assertFalse(receiver.endSession())

        val second = receiver.acceptIncoming(request(sessionId = "session-2"))
        assertTrue(second.accepted)
        assertEquals(0, second.state.pliRequestCount)
        assertNull(second.state.lastKeyframeRequest)
        assertEquals(0, receiver.drainKeyframeRequests().size)
        // New session resets per-session counters and history.
        assertEquals(listOf("presenter-a"), second.state.presenterHistory)
        assertEquals(4, second.state.generation)
        assertTrue(second.state.atHighestRung)
        // Fresh PLI is allowed immediately in the new session.
        assertTrue(receiver.reportPacketLoss(5f, nowMs = 100L).pliRequested)
    }

    @Test
    fun sessionState_roundTripsThroughJsonWithAllFields() {
        val receiver = SpatialScreenShareReceiver()
        started(
            receiver,
            request(
                offered = listOf(ScreenShareCodec.HEVC, ScreenShareCodec.H264),
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 90,
                bitrateKbps = 20_000,
                window = ScreenShareWindowSpec(id = "share-1", title = "Boardroom", curveDeg = 30f),
            ),
        )
        receiver.reportPacketLoss(6f, nowMs = 1_000L)
        receiver.updateLaserPointer(0.3f, 0.6f)
        val handoff = receiver.requestPresenterHandoff(
            PresenterHandoffRequest(
                sessionId = "session-1",
                hostId = "host-1",
                newPresenterId = "presenter-b",
                newPresenterSourceAddress = "192.168.1.77",
                hostAuthorized = true,
                reason = "swap",
            ),
            nowMs = 2_000L,
        )
        assertTrue(handoff.accepted)
        val state = receiver.current
        val json = Json.encodeToString(state)
        val decoded = Json.decodeFromString<ScreenShareSessionState>(json)
        assertEquals(state, decoded)
        assertEquals(ScreenShareCodec.HEVC, decoded.codec)
        assertNotNull(decoded.lastLaserPointer)
        assertNotNull(decoded.lastHandoff)
        assertNotNull(decoded.lastKeyframeRequest)
        assertEquals("presenter-b", decoded.presenterId)
        assertTrue(decoded.active)
    }

    @Test
    fun stateFlow_exposesLatestSnapshotAfterEachMutation() {
        val receiver = SpatialScreenShareReceiver()
        assertTrue(receiver.state.value.ladder.isEmpty())
        assertEquals(ScreenShareStatus.IDLE, receiver.state.value.status)

        started(receiver)
        assertTrue(receiver.state.value.active)
        assertTrue(receiver.state.value.ladder.isNotEmpty())

        receiver.reportPacketLoss(8f, nowMs = 1_000L)
        assertEquals(1, receiver.state.value.ladderIndex)
        receiver.updateLaserPointer(0.5f, 0.5f)
        assertNotNull(receiver.state.value.lastLaserPointer)
        receiver.endSession()
        assertEquals(ScreenShareStatus.ENDED, receiver.state.value.status)
    }
}
