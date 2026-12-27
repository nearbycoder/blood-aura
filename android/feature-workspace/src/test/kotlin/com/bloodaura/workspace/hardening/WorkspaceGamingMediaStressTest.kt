package com.bloodaura.workspace.hardening

import com.bloodaura.core.input.OpenTrackHeadPose
import com.bloodaura.core.input.OpenTrackHeadTracker
import com.bloodaura.core.input.OpenTrackPacketCodec
import com.bloodaura.workspace.gaming.EncodedChunk
import com.bloodaura.workspace.gaming.InstantReplayRingBuffer
import com.bloodaura.workspace.gaming.ReplayRetention
import com.bloodaura.workspace.gaming.ReplayTrackKind
import com.bloodaura.workspace.gaming.SpatialStreamDeckEngine
import com.bloodaura.workspace.gaming.StreamDeckGrid
import com.bloodaura.workspace.gaming.StreamDeckKey
import com.bloodaura.workspace.gaming.StreamDeckPage
import com.bloodaura.workspace.gaming.StreamDeckPageIds
import com.bloodaura.workspace.gaming.StreamDeckProfile
import com.bloodaura.workspace.gaming.ToggleStateAction
import com.bloodaura.workspace.media.DriftController
import com.bloodaura.workspace.media.DriftCorrectionMode
import com.bloodaura.workspace.media.WatchPartySyncEngine
import com.bloodaura.workspace.productivity.RemoteDeskPreset
import com.bloodaura.workspace.productivity.RemoteDeskState
import com.bloodaura.workspace.productivity.RemoteHostConfig
import com.bloodaura.workspace.productivity.RemoteMonitorPanel
import com.bloodaura.workspace.productivity.RemoteMultiMonitorClient
import com.bloodaura.workspace.productivity.RemoteProtocol
import com.bloodaura.workspace.productivity.RemoteStreamTier
import com.bloodaura.workspace.productivity.SpatialTilingWindowManager
import com.bloodaura.workspace.productivity.TiledPanelPose
import com.bloodaura.workspace.productivity.TilingAlgorithm
import com.bloodaura.workspace.productivity.TilingDirection
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 11 hardening soak & invariant suite for gaming/media/productivity
 * engines. Every case is deterministic and bounded so the full suite stays
 * well under a few seconds on CI.
 */
class WorkspaceGamingMediaStressTest {

    // ── 1. Instant replay ring buffer soak ──────────────────────────────────

    @Test
    fun instantReplayRingBuffer_soak3000ChunksEnforcesRamCapAndCapturesIdrAlignedClips() {
        val capBytes = InstantReplayRingBuffer.MIN_MAX_RAM_BYTES
        assertEquals(64L * 1024L * 1024L, capBytes)
        val retention = ReplayRetention.SEC_120
        val buffer = InstantReplayRingBuffer(retention = retention, maxRamBytes = capBytes)

        val stepUs = 50_000L
        val totalChunks = 3_000
        val keyframeEvery = 40 // 2 seconds at 50 ms steps
        var captures = 0

        for (i in 0 until totalChunks) {
            val ptsUs = i * stepUs
            val isVideoKey = i % keyframeEvery == 0
            val track = if (isVideoKey) {
                ReplayTrackKind.VIDEO
            } else if (i % 5 == 0) {
                ReplayTrackKind.AUDIO_GAME
            } else {
                ReplayTrackKind.VIDEO
            }
            val sizeBytes = when {
                isVideoKey -> 96_000
                track == ReplayTrackKind.AUDIO_GAME -> 4_000
                else -> 44_000
            }
            val chunk = EncodedChunk(
                ptsUs = ptsUs,
                durationUs = stepUs,
                sizeBytes = sizeBytes,
                isKeyFrame = isVideoKey,
                trackKind = track,
                sequenceNumber = i.toLong(),
            )

            buffer.append(chunk)

            val bytes = buffer.totalBytes
            assertTrue("RAM invariant violated at chunk $i: $bytes > $capBytes", bytes <= capBytes)
            assertTrue("Total bytes must stay non-negative", bytes >= 0L)
            assertEquals("Latest PTS must track newest chunk", ptsUs, buffer.latestPtsUs)
            assertEquals("Latest end must track newest chunk end", ptsUs + stepUs, buffer.latestEndUs)

            // Capture clips while the buffer is actively evicting under RAM pressure.
            if (i >= 600 && i % 150 == 0) {
                val bytesBeforeCapture = buffer.totalBytes
                val clip = buffer.captureLastSeconds(30, id = "soak-$i")
                assertNotNull("Expected a replay clip at step $i", clip)
                clip!!
                assertTrue("Clip must be IDR aligned", clip.keyframeAligned)
                assertTrue("Clip must start on a keyframe", clip.containsKeyframeAtStart)
                assertTrue("Clip must contain chunks", clip.chunks.isNotEmpty())
                assertEquals("Clip start must be leading keyframe PTS", clip.chunks.first().ptsUs, clip.startUs)
                assertTrue("Leading chunk must be a video keyframe", clip.chunks.first().isVideoKeyFrame)
                assertTrue("Clip start must not exceed requested start", clip.startUs <= clip.requestedStartUs)
                assertTrue("Clip end must be past start", clip.endUs > clip.startUs)
                assertTrue("Clip must have positive size", clip.totalBytes > 0L)
                assertTrue(
                    "All clip chunks must lie inside [start, end)",
                    clip.chunks.all { it.ptsUs >= clip.startUs && it.ptsUs < clip.endUs },
                )
                assertEquals("Capture must not mutate RAM accounting", bytesBeforeCapture, buffer.totalBytes)
                assertTrue(buffer.totalBytes <= capBytes)
                captures++
            }
        }
        assertTrue("Expected multiple under-pressure captures", captures >= 10)

        val snap = buffer.snapshot()
        assertTrue("Eviction must have dropped older chunks", 3_000 - snap.size > 500)
        assertTrue("Buffer must retain a useful tail", snap.size > 40)
        assertEquals("Buffer byte accounting must match snapshot", snap.sumOf { it.sizeBytes.toLong() }, buffer.totalBytes)
        assertTrue("Snapshot must stay sorted by PTS", snap.zipWithNext().all { (a, b) -> a.ptsUs <= b.ptsUs })
        assertEquals("Oldest retained chunk must be a video keyframe", true, snap.first().isVideoKeyFrame)

        val expectedLastPts = (totalChunks - 1) * stepUs
        assertEquals("Newest chunk point", expectedLastPts, snap.last().ptsUs)
        assertEquals("Newest chunk sequence", (totalChunks - 1).toLong(), snap.last().sequenceNumber)
        assertEquals("Latest media end spans 150 seconds", 150_000_000L, buffer.latestEndUs)

        // Retention invariant: earliest retained chunk cannot be older than the
        // window plus the one preceding anchor GOP kept for rollback.
        val cutoffFloor = buffer.latestEndUs - retention.windowUs - 2_000_000L
        assertTrue("Retention window exceeded", snap.first().ptsUs >= cutoffFloor)

        // Latest GOP invariant: newest keyframe and every chunk after it remain.
        val lastKeyIndex = snap.indexOfLast { it.isVideoKeyFrame }
        assertTrue("Latest GOP must retain its keyframe", lastKeyIndex >= 0)
        val newestKeyPts = snap[lastKeyIndex].ptsUs
        assertEquals("Latest keyframe must be the final GOP boundary", 2_960 * stepUs, newestKeyPts)
        assertEquals("Newest GOP must be complete through the tail", 40, snap.size - lastKeyIndex)
        assertTrue(
            "All chunks after latest keyframe must belong to that GOP",
            snap.subList(lastKeyIndex, snap.size).all { it.ptsUs >= newestKeyPts && it.ptsUs <= expectedLastPts },
        )

        // A final capture still succeeds and is IDR aligned.
        val finalClip = buffer.captureLastSeconds(30, id = "final")
        assertNotNull(finalClip)
        assertTrue(finalClip!!.keyframeAligned)
        assertTrue(finalClip.containsKeyframeAtStart)
        assertEquals(finalClip.chunks.first().ptsUs, finalClip.startUs)
        assertTrue(finalClip.chunks.first().isVideoKeyFrame)
    }

    // ── 2. OpenTrack 120 Hz head tracking soak ──────────────────────────────

    @Test
    fun openTrackHeadTracker_5000PosesAt120HzIncludingNaNAndGimbalLockProduceFinitePackets() {
        val tracker = OpenTrackHeadTracker()
        val packet = ByteArray(OpenTrackHeadTracker.PACKET_SIZE_BYTES)
        val decodedAxes = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
        val packetSize = 48
        val stepNs = 1_000_000_000L / 120L
        var expectedValid = 0
        var expectedRejected = 0
        var lastGoodPacket: ByteArray? = null

        for (i in 0 until 5_000) {
            val timestampNs = 1_000_000_000L + i * stepNs
            val anglePhase = i * 0.017453292519943295
            var pose = OpenTrackHeadPose(
                xCm = 8.0 * sin(anglePhase),
                yCm = 4.0 * cos(anglePhase * 0.7),
                zCm = 2.0 * sin(anglePhase * 0.3),
                yawDeg = 75.0 * sin(anglePhase),
                pitchDeg = 45.0 * sin(anglePhase * 1.3),
                rollDeg = 35.0 * cos(anglePhase * 0.9),
            )

            when {
                i % 1000 == 0 -> {
                    pose = pose.copy(xCm = Double.NaN)
                    expectedRejected++
                }
                i % 1000 == 250 -> {
                    pose = pose.copy(pitchDeg = Double.NaN)
                    expectedRejected++
                }
                i % 1000 == 500 -> {
                    pose = pose.copy(yawDeg = Double.POSITIVE_INFINITY)
                    expectedRejected++
                }
                i % 1000 == 750 -> {
                    pose = pose.copy(rollDeg = Double.NEGATIVE_INFINITY)
                    expectedRejected++
                }
                else -> {
                    // Inject exact gimbal-lock / wraparound angles.
                    when {
                        i % 53 == 0 -> pose = pose.copy(pitchDeg = -90.0)
                        i % 41 == 0 -> pose = pose.copy(pitchDeg = 90.0)
                        i % 37 == 0 -> pose = pose.copy(yawDeg = 180.0, rollDeg = -180.0)
                        i % 29 == 0 -> pose = pose.copy(yawDeg = -180.0, rollDeg = 180.0)
                        i % 19 == 0 -> pose = pose.copy(pitchDeg = 89.999999, yawDeg = -179.999999)
                    }
                    expectedValid++
                }
            }

            if (!pose.isFinite()) {
                // Sentinel: rejected input must not write a corrupt/NaN packet.
                packet.fill(0x5A)
                val beforeRejected = tracker.packetsRejected
                val accepted = tracker.processHeadPose(pose, timestampNs, packet)
                assertFalse("Non-finite pose must be rejected", accepted)
                assertEquals("Rejected count must increment", beforeRejected + 1L, tracker.packetsRejected)
                assertTrue("Rejected packet buffer must stay untouched", packet.all { it == 0x5A.toByte() })
            } else {
                val accepted = tracker.processHeadPose(pose, timestampNs, packet)
                assertTrue("Finite pose must produce a packet (step $i)", accepted)
                assertEquals("Packet size must be 48 bytes", packetSize, packet.size)

                // Independently decode six little-endian IEEE-754 doubles.
                for (axis in 0 until OpenTrackPacketCodec.AXIS_COUNT) {
                    var bits = 0L
                    for (byteIndex in 0 until 8) {
                        bits = bits or ((packet[axis * 8 + byteIndex].toLong() and 0xFFL) shl (byteIndex * 8))
                    }
                    val value = java.lang.Double.longBitsToDouble(bits)
                    assertTrue("Axis $axis must be finite at step $i: $value", value.isFinite())
                    decodedAxes[axis] = value
                }

                val decodedPose = OpenTrackPacketCodec.decode(packet)
                assertNotNull(decodedPose)
                decodedPose!!
                assertEquals(decodedAxes[0], decodedPose.xCm, 0.0)
                assertEquals(decodedAxes[1], decodedPose.yCm, 0.0)
                assertEquals(decodedAxes[2], decodedPose.zCm, 0.0)
                assertEquals(decodedAxes[3], decodedPose.yawDeg, 0.0)
                assertEquals(decodedAxes[4], decodedPose.pitchDeg, 0.0)
                assertEquals(decodedAxes[5], decodedPose.rollDeg, 0.0)
                assertEquals("Decoded axes must satisfy isFinite", true, decodedPose.isFinite())

                // Round-trip the encoded bytes byte-for-byte.
                val mirror = ByteArray(packetSize)
                assertTrue(OpenTrackPacketCodec.encode(decodedPose, mirror))
                assertArrayEquals("Packet must round-trip through the codec", packet, mirror)

                lastGoodPacket = packet.copyOf()
            }
        }

        assertEquals("Valid pose count", 5_000 - 20, expectedValid)
        assertEquals("Rejected pose count", 20, expectedRejected)
        assertEquals("Emitted packets must equal valid poses", expectedValid.toLong(), tracker.packetsEmitted)
        assertEquals("Rejected packets must equal invalid poses", expectedRejected.toLong(), tracker.packetsRejected)
        assertNotNull(lastGoodPacket)
        val lastState = tracker.state.value.lastOutputPose
        assertNotNull(lastState)
        assertTrue("Final output pose must be finite", lastState!!.isFinite())
        assertEquals(expectedValid.toLong(), tracker.state.value.packetsEmitted)
    }

    // ── 3. Spatial stream deck hysteresis, cooldown & folders ───────────────

    private fun deckProfile() = StreamDeckProfile(
        id = "stress-deck",
        name = "Stress Deck",
        grid = StreamDeckGrid.CLASSIC_3X5,
        pages = listOf(
            StreamDeckPage(
                id = "stress-root",
                title = "Root",
                keys = listOf(
                    StreamDeckKey(
                        slotIndex = 0,
                        label = "Instant",
                        action = ToggleStateAction(
                            stateKey = "stress-toggle-instant",
                            onLabel = "ON",
                            offLabel = "OFF",
                        ),
                        cooldownMs = 0L,
                    ),
                    StreamDeckKey(
                        slotIndex = 1,
                        label = "Cooling",
                        action = ToggleStateAction(
                            stateKey = "stress-toggle-cooling",
                            onLabel = "ON",
                            offLabel = "OFF",
                        ),
                        cooldownMs = 500L,
                    ),
                ),
            ),
        ),
    )

    @Test
    fun spatialStreamDeck_hysteresisOscillationCooldownAndNestedFolderCyclesStayConsistent() {
        // ── Hysteresis oscillation around press/release boundary ──
        var nowMs = 0L
        val deck = SpatialStreamDeckEngine(
            initialProfile = deckProfile(),
            clock = { nowMs },
        )
        val centerSlot0 = deck.slotCenter(0)
        assertNotNull(centerSlot0)
        val (x0, y0, _) = centerSlot0!!

        val pokeZ = -0.020f
        val releaseZ = 0.030f
        val jitterZs = floatArrayOf(-0.0101f, -0.020f, -0.0099f, 0.0f, 0.010f, 0.0249f)
        var triggers = 0
        var releases = 0

        repeat(200) { cycle ->
            val press = deck.hitTestFingerPoke(
                localX = x0,
                localY = y0,
                localZ = pokeZ,
                timestampMs = 1_000L + cycle * 20L,
            )
            assertTrue("Cycle $cycle must trigger a poke", press.pressTriggered)
            assertTrue("Cycle $cycle must fire a poke-through", press.pokeThrough)
            assertTrue("Cycle $cycle must emit an event", press.events.isNotEmpty())
            triggers++
            assertTrue(deck.current.isPressing)

            // Oscillate near both boundaries without ever retracting past release.
            jitterZs.forEachIndexed { index, z ->
                val jitter = deck.hitTestFingerPoke(
                    localX = x0,
                    localY = y0,
                    localZ = z,
                    timestampMs = 1_001L + cycle * 20L + index,
                )
                assertFalse("Jitter $index in cycle $cycle must not re-trigger", jitter.pressTriggered)
                assertFalse("Jitter $index in cycle $cycle must not release latch", jitter.released)
                assertEquals("Jitter must emit no action", 0, jitter.events.size)
                assertTrue("Press latch must stay armed", deck.current.pressLatched)
            }

            val release = deck.hitTestFingerPoke(
                localX = x0,
                localY = y0,
                localZ = releaseZ,
                timestampMs = 1_010L + cycle * 20L,
            )
            assertTrue("Retract must release latch", release.released)
            assertFalse("Release must not trigger", release.pressTriggered)
            assertFalse("Latch must clear after release", deck.current.pressLatched)
            releases++
        }
        assertEquals("Every oscillation cycle must trigger exactly once", 200, triggers)
        assertEquals(200, releases)
        assertEquals(0, deck.cooldownRemainingMs(0, nowMs))

        // ── Cooldown enforcement on a 500 ms key ──
        val centerSlot1 = deck.slotCenter(1)
        assertNotNull(centerSlot1)
        val (x1, y1, _) = centerSlot1!!

        val first = deck.hitTestFingerPoke(x1, y1, pokeZ, timestampMs = 10_000L)
        assertTrue(first.pressTriggered)
        assertTrue(deck.isOnCooldown(1, 10_000L))
        assertEquals(500L, deck.cooldownRemainingMs(1, 10_000L))

        val rel1 = deck.hitTestFingerPoke(x1, y1, releaseZ, timestampMs = 10_010L)
        assertTrue(rel1.released)

        val blocked = deck.hitTestFingerPoke(x1, y1, pokeZ, timestampMs = 10_200L)
        assertFalse("Cooldown must block trigger", blocked.pressTriggered)
        assertTrue("Blocked press must report cooldown", blocked.cooldownActive)
        assertEquals(300L, blocked.cooldownRemainingMs)
        assertEquals(0, blocked.events.size)
        assertTrue(blocked.pressedSlotIndex == 1)
        assertTrue(deck.current.pressLatched)

        val rel2 = deck.hitTestFingerPoke(x1, y1, releaseZ, timestampMs = 10_210L)
        assertTrue(rel2.released)

        val stillBlocked = deck.hitTestFingerPoke(x1, y1, pokeZ, timestampMs = 10_350L)
        assertFalse(stillBlocked.pressTriggered)
        assertTrue(stillBlocked.cooldownActive)
        assertEquals(150L, stillBlocked.cooldownRemainingMs)

        val rel3 = deck.hitTestFingerPoke(x1, y1, releaseZ, timestampMs = 10_360L)
        assertTrue(rel3.released)

        val allowed = deck.hitTestFingerPoke(x1, y1, pokeZ, timestampMs = 10_500L)
        assertTrue("Cooldown expiry must allow trigger", allowed.pressTriggered)
        assertFalse(allowed.cooldownActive)
        assertEquals(0L, allowed.cooldownRemainingMs)
        assertTrue("Allowed trigger starts a fresh cooldown", deck.isOnCooldown(1, 10_500L))
        assertEquals(500L, deck.cooldownRemainingMs(1, 10_500L))
        assertFalse("Fresh cooldown expires 500 ms later", deck.isOnCooldown(1, 11_000L))
        assertTrue(allowed.events.isNotEmpty())

        // ── 100 nested folder push/pop cycles ──
        val folderDeck = SpatialStreamDeckEngine(initialProfile = StreamDeckProfile.DEFAULT)
        val home = StreamDeckPageIds.GAMER_COCKPIT
        assertEquals(listOf(home), folderDeck.current.navStack)
        assertEquals(1, folderDeck.current.navigationDepth)

        repeat(100) { cycle ->
            assertTrue(
                "Cycle $cycle: enter calibration",
                folderDeck.enterFolder(StreamDeckPageIds.GAMER_CALIBRATION),
            )
            assertEquals(
                listOf(home, StreamDeckPageIds.GAMER_CALIBRATION),
                folderDeck.current.navStack,
            )
            assertEquals(StreamDeckPageIds.GAMER_CALIBRATION, folderDeck.current.currentPageId)

            assertTrue(
                "Cycle $cycle: enter nested advanced folder",
                folderDeck.enterFolder(StreamDeckPageIds.GAMER_ADVANCED),
            )
            assertEquals(
                listOf(
                    home,
                    StreamDeckPageIds.GAMER_CALIBRATION,
                    StreamDeckPageIds.GAMER_ADVANCED,
                ),
                folderDeck.current.navStack,
            )
            assertEquals(StreamDeckPageIds.GAMER_ADVANCED, folderDeck.current.currentPageId)
            assertEquals(3, folderDeck.current.navigationDepth)

            // Duplicate / unknown folder pushes must be rejected without mutating the stack.
            assertFalse(folderDeck.enterFolder(StreamDeckPageIds.GAMER_ADVANCED))
            assertFalse(folderDeck.enterFolder("missing-folder"))
            assertEquals(3, folderDeck.current.navStack.size)

            assertTrue("Cycle $cycle: pop advanced", folderDeck.navigateBack())
            assertEquals(
                listOf(home, StreamDeckPageIds.GAMER_CALIBRATION),
                folderDeck.current.navStack,
            )
            assertEquals(StreamDeckPageIds.GAMER_CALIBRATION, folderDeck.current.currentPageId)

            assertTrue("Cycle $cycle: pop calibration", folderDeck.navigateBack())
            assertEquals(listOf(home), folderDeck.current.navStack)
            assertEquals(StreamDeckPageIds.GAMER_COCKPIT, folderDeck.current.currentPageId)

            assertFalse("Root cannot be popped", folderDeck.navigateBack())
            assertEquals(1, folderDeck.current.navStack.size)
            assertFalse(folderDeck.current.canNavigateBack)
        }
        assertEquals(listOf(home), folderDeck.current.navStack)
        assertEquals(1, folderDeck.current.navStack.count { it == home })
    }

    // ── 4. Watch party 200-step drift/jitter convergence across 4 peers ─────

    @Test
    fun watchPartySyncEngine_200StepDriftJitterConvergesAcrossFourPeersWithHardSeekSpike() {
        val roomId = "stress-room"
        val hostId = "host"
        val peerIds = listOf("peer-0", "peer-1", "peer-2", "peer-3")
        val stepMs = 50L
        val steps = 200
        val hostBasePositionMs = 5_000L
        fun hostPositionAt(t: Long): Long = hostBasePositionMs + t

        val host = WatchPartySyncEngine(clock = { 0L })
        host.createRoom(roomId, title = "Stress Party", hostPeerId = hostId, nowMillis = 0L)
        val hostRoom = host.room(roomId)!!
        peerIds.forEach { peerId ->
            host.joinPeer(roomId, peerId, nowMillis = 0L)
        }
        val hostWithPeers = host.room(roomId)!!
        assertEquals(1 + peerIds.size, hostWithPeers.peers.size)
        assertEquals(peerIds.size, hostWithPeers.guestCount)
        assertEquals(hostId, hostRoom.hostPeerId)

        val guests = peerIds.map { peerId ->
            WatchPartySyncEngine(clock = { 0L }).also { guest ->
                guest.createRoom(roomId, title = "Stress Party", hostPeerId = hostId, nowMillis = 0L)
                peerIds.forEach { other -> guest.joinPeer(roomId, other, nowMillis = 0L) }
                guest.setLocalPeerId(peerId)
            }
        }

        // Initial per-peer drift: behind, tiny, ahead, synced (then spike at step 100).
        val initialOffsetsMs = longArrayOf(-180L, 15L, 240L, 0L)
        peerIds.forEachIndexed { index, peerId ->
            // Each guest room tracks all four peers; set local playback for the shared room.
            guests[index].setLocalPlayback(
                roomId = roomId,
                isPlaying = true,
                positionMs = hostPositionAt(0L) + initialOffsetsMs[index],
                playbackRate = 1f,
                localNowMillis = 0L,
            )
        }

        val rateNudgeCounts = IntArray(peerIds.size)
        val hardSeekCounts = IntArray(peerIds.size)
        val lockedCounts = IntArray(peerIds.size)
        var lastDrift = DoubleArray(peerIds.size)
        var lastResults = arrayOfNulls<com.bloodaura.workspace.media.HeartbeatSyncResult>(peerIds.size)
        val trackedPeers = mutableMapOf<String, Int>()

        for (step in 0 until steps) {
            val guestNow = step * stepMs
            host.hostUpdatePlayback(
                roomId = roomId,
                hostPeerId = hostId,
                isPlaying = true,
                positionMs = hostPositionAt(guestNow),
                playbackRate = 1f,
                nowMillis = guestNow,
            )

            peerIds.forEachIndexed { index, peerId ->
                trackedPeers[peerId] = index
                val guest = guests[index]

                // Simulate the large drift spike on peer-3 at step 100.
                if (index == 3 && step == 100) {
                    guest.setLocalPlayback(
                        roomId = roomId,
                        isPlaying = true,
                        positionMs = hostPositionAt(guestNow) + 1_500L,
                        playbackRate = 1f,
                        localNowMillis = guestNow,
                    )
                }

                // Deterministic asymmetric jitter (5..15 ms each direction).
                val upJitter = ((step * 7 + index * 13) % 11).toLong()
                val downJitter = ((step * 5 + index * 17 + 3) % 11).toLong()
                val upDelay = 5L + upJitter
                val downDelay = 5L + downJitter
                val processingDelay = 1L

                val ping = guest.createPing(peerId, localNowMillis = guestNow)
                val hostReceivedAt = guestNow + upDelay
                val reply = host.respondToPing(
                    roomId = roomId,
                    hostPeerId = hostId,
                    ping = ping,
                    nowMillis = hostReceivedAt,
                    processingDelayMs = processingDelay,
                )
                assertNotNull("Host must answer peer $peerId ping", reply)
                val guestReceivedAt = hostReceivedAt + processingDelay + downDelay

                val result = guest.applyHeartbeatPong(
                    roomId = roomId,
                    localPeerId = peerId,
                    pong = reply!!,
                    localReceivedAtMillis = guestReceivedAt,
                )
                assertNotNull("Peer $peerId must ingest pong at step $step", result)
                result!!

                val drift = result.driftMs
                assertTrue("Drift must be finite", drift.isFinite())
                val correction = result.correction
                assertEquals(drift, correction.driftMs, 1e-6)
                assertTrue(
                    "Rate must stay finite and within clamp at step $step",
                    correction.targetPlaybackRate.isFinite() &&
                        correction.targetPlaybackRate in
                        DriftController.MIN_PLAYBACK_RATE..DriftController.MAX_PLAYBACK_RATE,
                )

                when (correction.mode) {
                    DriftCorrectionMode.LOCKED -> {
                        lockedCounts[index]++
                        assertEquals("Locked must use rate 1", 1f, correction.targetPlaybackRate, 0f)
                        assertTrue(
                            "Locked mode must be within tolerance or paused (or non-finite)",
                            abs(drift) < DriftController.DRIFT_TOLERANCE_MS || !correction.isPlaying,
                        )
                    }

                    DriftCorrectionMode.RATE_NUDGE -> {
                        rateNudgeCounts[index]++
                        assertTrue(
                            "Rate nudge drift must stay in (tolerance, hard-seek)",
                            abs(drift) >= DriftController.DRIFT_TOLERANCE_MS &&
                                abs(drift) < DriftController.HARD_SEEK_THRESHOLD_MS,
                        )
                        if (drift > 0.0) {
                            assertTrue("Ahead peer must slow down", correction.targetPlaybackRate <= 1f)
                        } else {
                            assertTrue("Behind peer must speed up", correction.targetPlaybackRate >= 1f)
                        }
                        assertTrue(
                            "Smooth clamp bounds",
                            correction.targetPlaybackRate >= DriftController.MIN_PLAYBACK_RATE &&
                                correction.targetPlaybackRate <= DriftController.MAX_PLAYBACK_RATE,
                        )
                    }

                    DriftCorrectionMode.HARD_SEEK -> {
                        hardSeekCounts[index]++
                        assertEquals("Hard seek resets rate", 1f, correction.targetPlaybackRate, 0f)
                        assertNotNull("Hard seek must target host position", correction.seekToPositionMs)
                        assertEquals(
                            "Hard seek target must be host target",
                            result.hostTargetPositionMs,
                            correction.seekToPositionMs,
                        )
                        val local = guest.state.value.localPlayback[roomId]
                        assertNotNull(local)
                        assertEquals(correction.seekToPositionMs, local!!.positionMs)
                        assertEquals(1f, local.playbackRate, 0f)
                        assertEquals(correction.isPlaying, local.isPlaying)
                    }
                }

                if (index == 3 && step == 100) {
                    assertEquals(
                        "Large spike must snap-resync via hard seek",
                        DriftCorrectionMode.HARD_SEEK,
                        correction.mode,
                    )
                    assertTrue("Spike drift must be large", abs(drift) >= 1_000.0)
                }

                // Telemetry and room playback remain consistent every step.
                assertEquals(reply.hostSentAtMillis!!, result.room.updatedAtMillis)
                val telemetryPeer = result.room.peer(peerId)
                assertNotNull(telemetryPeer)
                assertEquals(drift, telemetryPeer!!.driftMs, 1e-6)
                assertTrue(result.clockOffsetMs.isFinite() && result.roundTripMs.isFinite())
                assertTrue(result.roundTripMs >= 0.0)

                lastDrift[index] = drift
                lastResults[index] = result
            }
        }

        assertTrue("Peer-0 must experience rate nudging", rateNudgeCounts[0] > 0)
        assertTrue("Peer-2 must experience rate nudging", rateNudgeCounts[2] > 0)
        assertEquals("Peer-3 only hard seeks once on the injected spike", 1, hardSeekCounts[3])
        assertEquals("Peer-0 must not hard seek", 0, hardSeekCounts[0])
        assertEquals("Peer-1 must not hard seek", 0, hardSeekCounts[1])
        assertEquals("Peer-2 must not hard seek", 0, hardSeekCounts[2])
        assertEquals(4, trackedPeers.size)

        // All four peers converge inside the 40 ms tolerance by step 200.
        peerIds.forEachIndexed { index, peerId ->
            assertTrue(
                "Peer $peerId failed to converge: drift=${lastDrift[index]}ms",
                abs(lastDrift[index]) < DriftController.DRIFT_TOLERANCE_MS,
            )
            val last = lastResults[index]!!
            assertEquals(
                "Peer $peerId must lock after convergence",
                DriftCorrectionMode.LOCKED,
                last.correction.mode,
            )
            assertTrue(last.correction.isWithinTolerance)
            assertTrue("Peer $peerId must have locked steps", lockedCounts[index] > 0)
        }

        // Direct controller boundary checks for clamp/snap behavior.
        assertEquals(
            DriftCorrectionMode.HARD_SEEK,
            DriftController.correct(DriftController.HARD_SEEK_THRESHOLD_MS, 123L).mode,
        )
        assertEquals(
            DriftCorrectionMode.LOCKED,
            DriftController.correct(DriftController.DRIFT_TOLERANCE_MS - 0.0001, 123L).mode,
        )
        assertEquals(0.0, DriftController.correct(Double.NaN, 50L).driftMs, 0.0)
        assertEquals(DriftCorrectionMode.LOCKED, DriftController.correct(Double.POSITIVE_INFINITY, 50L).mode)

        val pausedModerate = DriftController.correct(-200.0, 0L, isPlaying = false)
        assertEquals(DriftCorrectionMode.LOCKED, pausedModerate.mode)
        assertEquals(1f, pausedModerate.targetPlaybackRate, 0f)
    }

    // ── 5. Spatial tiling window manager zero-overlap sweep ─────────────────

    private fun assertNoAngularOverlap(panels: List<TiledPanelPose>, context: String) {
        for (panel in panels) {
            assertTrue("$context: azimuth finite", panel.azimuthDeg.isFinite())
            assertTrue("$context: elevation finite", panel.elevationDeg.isFinite())
            assertTrue("$context: angular width positive", panel.angularWidthDeg > 0f)
            assertTrue("$context: angular height positive", panel.angularHeightDeg > 0f)
            assertTrue("$context: panel in front", panel.isInFront)
            assertTrue("$context: inward facing", panel.inwardFacing)
        }
        for (i in panels.indices) {
            val a = panels[i]
            for (j in i + 1 until panels.size) {
                val b = panels[j]
                assertFalse(
                    "$context: panels ${a.windowId} and ${b.windowId} overlap angularly " +
                        "(${a.azimuthDeg}±${a.angularWidthDeg / 2f} vs ${b.azimuthDeg}±${b.angularWidthDeg / 2f}, " +
                        "${a.elevationDeg}±${a.angularHeightDeg / 2f} vs ${b.elevationDeg}±${b.angularHeightDeg / 2f})",
                    a.angularlyOverlaps(b, 0f),
                )
                assertFalse(
                    "$context: normalized tiles ${a.windowId} and ${b.windowId} overlap",
                    a.rect.overlaps(b.rect, 0f),
                )
            }
        }
    }

    @Test
    fun spatialTilingWindowManager_zeroAngularOverlapAcrossAllAlgorithmsAndWindowCounts1to16() {
        for (algorithm in TilingAlgorithm.entries) {
            for (count in 1..16) {
                val wm = SpatialTilingWindowManager(algorithm)
                val ids = (0 until count).map { "w$it" }

                ids.forEach { id ->
                    assertTrue(
                        "$algorithm/$count: insert $id",
                        wm.insertWindow(id, title = "Window $id"),
                    )
                }
                var state = wm.state.value
                assertEquals(algorithm, state.algorithm)
                assertEquals(count, state.windows.size)
                assertEquals(count, state.tiledWindows.size)
                assertEquals(count, state.panelPoses.size)
                assertEquals(count, state.layoutPoses.size)
                assertNoAngularOverlap(state.panelPoses, "$algorithm/$count initial")
                assertNoAngularOverlap(state.layoutPoses, "$algorithm/$count initial layout")

                // Duplicate insertion must be rejected without changing layout.
                val duplicate = wm.insertWindow("w0")
                assertFalse("$algorithm/$count: duplicate id rejected", duplicate)
                assertEquals(count, wm.state.value.panelPoses.size)

                // Sweep focus/swap in all four directions.
                val focusId = ids[count / 2]
                assertTrue(wm.focusWindow(focusId))
                TilingDirection.entries.forEach { direction ->
                    val beforeIds = wm.state.value.windows.map { it.id }
                    val swapped = wm.swapWithDirection(direction)
                    val after = wm.state.value
                    assertEquals("$algorithm/$count swap must preserve window set", beforeIds.toSet(), after.windows.map { it.id }.toSet())
                    assertEquals(count, after.windows.size)
                    assertEquals(count, after.panelPoses.size)
                    assertEquals("$algorithm/$count swap must keep focus on same window", focusId, after.focusedWindowId)
                    if (swapped) {
                        assertNoAngularOverlap(after.panelPoses, "$algorithm/$count swap $direction")
                        assertNoAngularOverlap(after.layoutPoses, "$algorithm/$count swap $direction layout")
                    }
                }

                // Monocle maximize: single full hero in panelPoses, layout preserved.
                assertTrue(wm.focusWindow(focusId))
                val maximized = wm.toggleMonocleMaximize()
                assertTrue("$algorithm/$count: monocle toggle on", maximized)
                state = wm.state.value
                assertTrue(state.monocleMaximized)
                assertEquals("$algorithm/$count: monocle presents one hero", 1, state.panelPoses.size)
                assertTrue(state.panelPoses[0].isMonocle)
                assertEquals(focusId, state.panelPoses[0].windowId)
                assertEquals("$algorithm/$count: monocle keeps layout", count, state.layoutPoses.size)
                assertNoAngularOverlap(state.panelPoses, "$algorithm/$count monocle panels")
                assertNoAngularOverlap(state.layoutPoses, "$algorithm/$count monocle layout")

                val restored = wm.toggleMonocleMaximize()
                assertFalse("$algorithm/$count: monocle toggle off", restored)
                state = wm.state.value
                assertFalse(state.monocleMaximized)
                assertEquals(count, state.panelPoses.size)
                assertNoAngularOverlap(state.panelPoses, "$algorithm/$count restored")

                // Remove one, reinsert it, then drain every window verifying invariants.
                assertTrue(wm.removeWindow("w0"))
                assertEquals(count - 1, wm.state.value.tiledWindows.size)
                assertNoAngularOverlap(wm.state.value.panelPoses, "$algorithm/$count after remove")
                assertTrue(wm.insertWindow("w0", title = "Window w0"))
                assertEquals(count, wm.state.value.panelPoses.size)
                assertNoAngularOverlap(wm.state.value.panelPoses, "$algorithm/$count after reinsert")

                val removalOrder = wm.state.value.windows.map { it.id }.reversed()
                removalOrder.forEach { id ->
                    assertTrue("$algorithm/$count: remove $id", wm.removeWindow(id))
                    val remaining = wm.state.value
                    assertNoAngularOverlap(
                        remaining.panelPoses,
                        "$algorithm/$count remaining after removing $id",
                    )
                    assertNoAngularOverlap(
                        remaining.layoutPoses,
                        "$algorithm/$count remaining layout after removing $id",
                    )
                    val tiledIds = remaining.tiledWindows.map { it.id }.toSet()
                    assertEquals(
                        "panelPoses must match tiled windows",
                        tiledIds,
                        remaining.panelPoses.map { it.windowId }.toSet(),
                    )
                }
                val empty = wm.state.value
                assertEquals(0, empty.windows.size)
                assertEquals(0, empty.panelPoses.size)
                assertFalse(empty.monocleMaximized)
                assertFalse(wm.removeWindow("does-not-exist"))
            }
        }
    }

    // ── 6. Remote multi-monitor bitrate conservation ────────���───────────────

    private fun customPanels(count: Int): List<RemoteMonitorPanel> {
        val spread = 14f
        return (0 until count).map { index ->
            val centered = index - (count - 1) / 2f
            RemoteMonitorPanel(
                id = "custom-${index + 1}",
                index = index + 1,
                widthPx = 1920,
                heightPx = 1080,
                refreshHz = if (index == 0) 120 else 60,
                dpiScale = 1f,
                physicalWidthMeters = 0.68f,
                azimuthDeg = centered * spread,
                elevationDeg = 0f,
                distanceMeters = 2f,
                curvatureDeg = 16f,
                label = "Custom ${index + 1}",
            )
        }
    }

    private fun assertBitrateConserved(state: RemoteDeskState, context: String) {
        val total = state.totalBitrateKbps
        assertTrue(
            "$context: total bitrate within bounds",
            total in RemoteMultiMonitorClient.MIN_TOTAL_BITRATE_KBPS..
                RemoteMultiMonitorClient.MAX_TOTAL_BITRATE_KBPS,
        )
        if (state.panels.isEmpty()) {
            assertEquals("$context: no panels => no allocations", 0, state.allocations.size)
            assertEquals("$context: no panels => zero allocation", 0, state.totalAllocatedBitrateKbps)
            return
        }
        assertEquals("$context: one allocation per panel", state.panels.size, state.allocations.size)
        assertEquals(
            "$context: allocations match panel ids",
            state.panels.map { it.id }.toSet(),
            state.allocations.map { it.monitorId }.toSet(),
        )
        val allocatedSum = state.allocations.sumOf { it.bitrateKbps }
        assertEquals("$context: allocation sum equals total", total, allocatedSum)
        assertEquals("$context: state total allocated equals total", total, state.totalAllocatedBitrateKbps)
        assertTrue(
            "$context: every allocation non-negative and within total",
            state.allocations.all { it.bitrateKbps >= 0 && it.bitrateKbps <= total },
        )
        assertTrue(
            "$context: allocation shares finite and positive",
            state.allocations.all { it.bitrateShare.isFinite() && it.bitrateShare > 0f },
        )
        assertTrue(
            "$context: refresh within protocol cap",
            state.allocations.all { it.refreshHz in 1..state.protocol.maxRefreshHz },
        )
        val gazed = state.gazedMonitorId
        assertNotNull("$context: gazed monitor present", gazed)
        assertTrue("$context: gazed monitor exists", state.panels.any { it.id == gazed })
        val gazedAllocations = state.allocations.filter { it.isGazed }
        assertEquals("$context: exactly one gazed allocation", 1, gazedAllocations.size)
        assertEquals("$context: gazed allocation matches gaze", gazed, gazedAllocations.single().monitorId)
        assertEquals(
            "$context: gazed tier is hero",
            RemoteStreamTier.GAZE_HERO,
            gazedAllocations.single().tier,
        )
        val expectedFocused = if (state.panels.size == 1) {
            total
        } else {
            (total.toLong() * RemoteMultiMonitorClient.GAZE_BITRATE_SHARE_PERCENT / 100L).toInt()
        }
        assertEquals("$context: gaze hero receives 60% budget share", expectedFocused, gazedAllocations.single().bitrateKbps)
    }

    @Test
    fun remoteMultiMonitorClient_spawn1to5AllPresetsAndRapidGazeSwitchesConserveBitrateBudget() {
        // 1..5 monitor spawning through explicit panels.
        for (count in 1..5) {
            val client = RemoteMultiMonitorClient(RemoteHostConfig(totalBitrateKbps = 240_000))
            val result = client.spawnPanels(customPanels(count))
            assertTrue("Custom $count spawn must be accepted", result.accepted)
            assertTrue("Custom $count validation must pass", result.validation.valid)
            assertNotNull("Custom $count plan", result.plan)
            assertEquals(count, client.current.monitorCount)
            assertEquals(count, client.current.panels.size)
            assertBitrateConserved(client.current, "custom-$count")
            assertTrue("Custom $count clear succeeds", !client.current.panels.isEmpty())
            client.clearDesk()
            assertEquals(0, client.current.monitorCount)
            assertBitrateConserved(client.current, "custom-$count-cleared")
        }

        // Incremental add/remove 1..5 monitors.
        val incremental = RemoteMultiMonitorClient(RemoteHostConfig(totalBitrateKbps = 180_000))
        val panels = customPanels(5)
        for (index in 0 until 5) {
            val added = incremental.addPanel(panels[index])
            assertTrue("Add monitor ${index + 1} accepted", added.accepted)
            assertEquals(index + 1, incremental.current.monitorCount)
            assertBitrateConserved(incremental.current, "incremental-add-${index + 1}")
        }
        for (index in 4 downTo 0) {
            assertTrue(incremental.removePanel(panels[index].id))
            assertEquals(index, incremental.current.monitorCount)
            assertBitrateConserved(incremental.current, "incremental-remove-${index + 1}")
        }

        // All presets across all protocols.
        for (preset in RemoteDeskPreset.entries) {
            for (protocol in RemoteProtocol.entries) {
                val client = RemoteMultiMonitorClient(
                    RemoteHostConfig(
                        protocol = protocol,
                        totalBitrateKbps = 240_000,
                        gazeJumpEnabled = true,
                    ),
                )
                val result = client.spawnPreset(preset)
                assertTrue("${preset.name}/${protocol.name} accepted", result.accepted)
                assertTrue("${preset.name}/${protocol.name} validation", result.validation.valid)
                assertNotNull("${preset.name}/${protocol.name} plan", result.plan)
                assertEquals(preset.monitorCount, client.current.monitorCount)
                assertEquals(preset.monitorCount, result.panels.size)
                assertBitrateConserved(client.current, "${preset.name}/${protocol.name}")

                // Protocol switch and bitrate rewrites preserve conservation.
                for (newProtocol in RemoteProtocol.entries) {
                    val switched = client.setProtocol(newProtocol)
                    assertBitrateConserved(switched, "${preset.name} switch ${newProtocol.name}")
                    assertEquals(preset.monitorCount, switched.monitorCount)
                }
            }
        }

        // Rapid gaze switching across every preset.
        for (preset in RemoteDeskPreset.entries) {
            val client = RemoteMultiMonitorClient(RemoteHostConfig(totalBitrateKbps = 240_000))
            assertTrue(client.spawnPreset(preset).accepted)
            val ids = client.current.panels.map { it.id }
            assertEquals(preset.monitorCount, ids.size)

            repeat(80) { step ->
                val target = ids[(step * 37 + 11) % ids.size]
                assertTrue("gazeAt $target must succeed", client.gazeAt(target))
                assertEquals(target, client.current.gazedMonitorId)
                assertBitrateConserved(client.current, "${preset.name} rapid gaze $step")

                if (step % 13 == 0) {
                    val next = client.cycleGaze(if (step % 2 == 0) 1 else -1)
                    assertNotNull("cycleGaze must return a panel", next)
                    assertTrue(ids.contains(next))
                    assertEquals(next, client.current.gazedMonitorId)
                    assertBitrateConserved(client.current, "${preset.name} cycle gaze $step")
                } else {
                    val gazed = client.current.gazedMonitor
                    assertNotNull(gazed)
                    val selected = client.gazeAtAngles(gazed!!.azimuthDeg, gazed.elevationDeg)
                    assertNotNull(selected)
                    assertEquals(gazed.id, selected!!.id)
                    assertBitrateConserved(client.current, "${preset.name} angle gaze $step")
                }
            }
        }

        // Extreme bitrate updates clamp into bounds while conserving the budget.
        val extremes = RemoteMultiMonitorClient(RemoteHostConfig(totalBitrateKbps = 240_000))
        assertTrue(extremes.spawnPreset(RemoteDeskPreset.PENTA_COMMAND_BRIDGE).accepted)
        val attempts = listOf(
            Int.MIN_VALUE,
            -1,
            0,
            RemoteMultiMonitorClient.MIN_TOTAL_BITRATE_KBPS - 1,
            RemoteMultiMonitorClient.MIN_TOTAL_BITRATE_KBPS,
            123_456,
            RemoteMultiMonitorClient.MAX_TOTAL_BITRATE_KBPS,
            RemoteMultiMonitorClient.MAX_TOTAL_BITRATE_KBPS + 1,
            Int.MAX_VALUE,
        )
        for (attempt in attempts) {
            val state = extremes.setTotalBitrateKbps(attempt)
            assertEquals(
                "Bitrate must clamp into supported bounds",
                attempt.coerceIn(
                    RemoteMultiMonitorClient.MIN_TOTAL_BITRATE_KBPS,
                    RemoteMultiMonitorClient.MAX_TOTAL_BITRATE_KBPS,
                ),
                state.totalBitrateKbps,
            )
            assertBitrateConserved(state, "extreme bitrate $attempt")
        }
    }
}
