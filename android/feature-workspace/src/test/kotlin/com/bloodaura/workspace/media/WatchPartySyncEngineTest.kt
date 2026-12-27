package com.bloodaura.workspace.media

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class WatchPartySyncEngineTest {

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun sample(
        t0: Long,
        upDelay: Long = 50,
        hostDelay: Long = 10,
        downDelay: Long = 50,
        hostOffset: Long = 200,
    ): ClockSyncSample {
        val t1 = t0 + upDelay + hostOffset
        val t2 = t1 + hostDelay
        val t3 = t0 + upDelay + hostDelay + downDelay
        return ClockSyncSample(t0, t1, t2, t3)
    }

    private fun pong(
        t0: Long,
        t1: Long,
        t2: Long,
        positionMs: Long,
        playing: Boolean = true,
        rate: Float = 1f,
        revision: Long = 1L,
    ): SyncHeartbeat = SyncHeartbeat(
        senderId = "host",
        sequence = 1L,
        clientSentAtMillis = t0,
        hostReceivedAtMillis = t1,
        hostSentAtMillis = t2,
        isPong = true,
        playbackPositionMs = positionMs,
        playbackPlaying = playing,
        playbackRate = rate,
        revision = revision,
    )

    // -----------------------------------------------------------------------
    // NTP clock offset estimator
    // -----------------------------------------------------------------------

    @Test
    fun ntpEstimator_symmetricExchange_estimatesExactOffsetAndRtt() {
        val estimator = NtpClockOffsetEstimator()
        assertFalse(estimator.hasEstimate)

        val accepted = estimator.addSample(sample(t0 = 1_000L))
        assertTrue(accepted)
        assertTrue(estimator.hasEstimate)
        assertEquals(200.0, estimator.estimatedOffsetMs, 1e-6)
        assertEquals(100.0, estimator.estimatedRoundTripMs, 1e-6)
        assertEquals(1, estimator.sampleCount)
        val estimate = estimator.estimate()
        assertEquals(1, estimate.usedSamples)
        assertEquals(1, estimate.bufferedSamples)
    }

    @Test
    fun ntpEstimator_negativeOffset_handlesHostBehindClient() {
        val estimator = NtpClockOffsetEstimator()
        val s = sample(t0 = 5_000L, hostOffset = -350L)
        assertTrue(estimator.addSample(s))
        assertEquals(-350.0, estimator.estimatedOffsetMs, 1e-6)
        assertEquals(100.0, estimator.estimatedRoundTripMs, 1e-6)
    }

    @Test
    fun ntpEstimator_medianFilterRejectsRttSpikeAndOutlierOffset() {
        val estimator = NtpClockOffsetEstimator(windowSize = 9)
        repeat(5) { index ->
            assertTrue(estimator.addSample(sample(t0 = 10_000L + index * 1_000L, hostOffset = 120L)))
        }
        // Congestion spike: huge RTT and wildly wrong offset.
        assertTrue(
            estimator.addSample(
                sample(
                    t0 = 20_000L,
                    upDelay = 400L,
                    downDelay = 400L,
                    hostOffset = 900L,
                ),
            ),
        )
        assertEquals(6, estimator.sampleCount)
        assertEquals(120.0, estimator.estimatedOffsetMs, 1e-6)
        assertEquals(100.0, estimator.estimatedRoundTripMs, 1e-6)
        assertEquals(5, estimator.estimate().usedSamples)
    }

    @Test
    fun ntpEstimator_evenSampleMedianAveragesMiddleValues() {
        val estimator = NtpClockOffsetEstimator(windowSize = 4)
        assertTrue(estimator.addSample(sample(t0 = 1_000L, hostOffset = 100L)))
        assertTrue(estimator.addSample(sample(t0 = 2_000L, hostOffset = 200L)))
        assertEquals(150.0, estimator.estimatedOffsetMs, 1e-6)
    }

    @Test
    fun ntpEstimator_rejectsInvalidTimestampSamples() {
        val estimator = NtpClockOffsetEstimator()
        // t3 < t0
        assertFalse(estimator.addSample(ClockSyncSample(1_000L, 1_000L, 1_000L, 900L)))
        // t2 < t1
        assertFalse(estimator.addSample(ClockSyncSample(1_000L, 1_100L, 1_050L, 1_200L)))
        // Negative round-trip time: (200) - (300) = -100
        assertFalse(estimator.addSample(ClockSyncSample(1_000L, 1_100L, 1_400L, 1_200L)))
        assertFalse(estimator.hasEstimate)
        assertEquals(0, estimator.sampleCount)
    }

    @Test
    fun ntpEstimator_windowEvictsOldestSamplesAndResetClears() {
        val estimator = NtpClockOffsetEstimator(windowSize = 2)
        assertTrue(estimator.addSample(sample(t0 = 1_000L, hostOffset = 100L)))
        assertTrue(estimator.addSample(sample(t0 = 2_000L, hostOffset = 200L)))
        assertTrue(estimator.addSample(sample(t0 = 3_000L, hostOffset = 300L)))
        assertEquals(2, estimator.sampleCount)
        assertEquals(250.0, estimator.estimatedOffsetMs, 1e-6)

        estimator.reset()
        assertFalse(estimator.hasEstimate)
        assertEquals(0, estimator.sampleCount)
        assertEquals(0.0, estimator.estimatedOffsetMs, 0.0)
    }

    @Test
    fun ntpEstimator_addFromHeartbeat_onlyAcceptsCompletePongs() {
        val estimator = NtpClockOffsetEstimator()
        val ping = SyncHeartbeat(senderId = "guest", sequence = 7L, clientSentAtMillis = 1_000L, isPong = false)
        assertFalse(estimator.add(ping, clientReceivedAtMillis = 1_100L))
        assertNull(ping.toClockSample(1_100L))

        val missingHostStamp = ping.copy(isPong = true, hostReceivedAtMillis = 1_050L)
        assertFalse(estimator.add(missingHostStamp, clientReceivedAtMillis = 1_100L))

        val validPong = pong(t0 = 1_000L, t1 = 1_250L, t2 = 1_260L, positionMs = 0L)
        assertNotNull(validPong.toClockSample(1_110L))
        assertTrue(estimator.add(validPong, clientReceivedAtMillis = 1_110L))
        assertEquals(200.0, estimator.estimatedOffsetMs, 1e-6)
    }

    // -----------------------------------------------------------------------
    // Drift controller
    // -----------------------------------------------------------------------

    @Test
    fun driftController_withinTolerance_locksRateToOne() {
        listOf(0.0, 1.0, -1.0, 20.0, 39.9, -39.9).forEach { drift ->
            val correction = DriftController.correct(driftMs = drift, targetPositionMs = 10_000L, isPlaying = true)
            assertEquals(DriftCorrectionMode.LOCKED, correction.mode)
            assertEquals(1f, correction.targetPlaybackRate, 0f)
            assertNull(correction.seekToPositionMs)
            assertEquals(10_000L, correction.targetPositionMs)
            assertTrue(correction.isWithinTolerance)
        }
    }

    @Test
    fun driftController_smallPositiveDrift_slowsSmoothly() {
        val correction = DriftController.correct(driftMs = 100.0, targetPositionMs = 5_000L, isPlaying = true)
        assertEquals(DriftCorrectionMode.RATE_NUDGE, correction.mode)
        assertEquals(0.975f, correction.targetPlaybackRate, 1e-5f)
        assertTrue(correction.targetPlaybackRate < 1f)
        assertNull(correction.seekToPositionMs)
    }

    @Test
    fun driftController_smallNegativeDrift_speedsUp() {
        val correction = DriftController.correct(driftMs = -100.0, targetPositionMs = 5_000L, isPlaying = true)
        assertEquals(DriftCorrectionMode.RATE_NUDGE, correction.mode)
        assertEquals(1.025f, correction.targetPlaybackRate, 1e-5f)
        assertTrue(correction.targetPlaybackRate > 1f)
    }

    @Test
    fun driftController_rateNudgeClampedToRange() {
        val ahead = DriftController.correct(driftMs = 499.0, targetPositionMs = 1_000L, isPlaying = true)
        assertEquals(DriftCorrectionMode.RATE_NUDGE, ahead.mode)
        assertEquals(DriftController.MIN_PLAYBACK_RATE, ahead.targetPlaybackRate, 0f)
        assertEquals(0.97f, ahead.targetPlaybackRate, 0f)

        val behind = DriftController.correct(driftMs = -499.0, targetPositionMs = 1_000L, isPlaying = true)
        assertEquals(DriftCorrectionMode.RATE_NUDGE, behind.mode)
        assertEquals(DriftController.MAX_PLAYBACK_RATE, behind.targetPlaybackRate, 0f)
        assertEquals(1.03f, behind.targetPlaybackRate, 0f)

        val atTolerance = DriftController.correct(driftMs = 40.0, targetPositionMs = 1_000L, isPlaying = true)
        assertEquals(DriftCorrectionMode.RATE_NUDGE, atTolerance.mode)
        assertEquals(0.99f, atTolerance.targetPlaybackRate, 1e-5f)
        assertFalse(atTolerance.isWithinTolerance)

        val justOverTolerance = DriftController.correct(driftMs = 40.5, targetPositionMs = 1_000L, isPlaying = true)
        assertEquals(DriftCorrectionMode.RATE_NUDGE, justOverTolerance.mode)
        assertTrue(justOverTolerance.targetPlaybackRate in 0.97f..1.03f)
    }

    @Test
    fun driftController_largeDrift_requestsHardSeekAtThreshold() {
        val positive = DriftController.correct(driftMs = 500.0, targetPositionMs = 12_345L, isPlaying = true)
        assertEquals(DriftCorrectionMode.HARD_SEEK, positive.mode)
        assertEquals(12_345L, positive.seekToPositionMs)
        assertEquals(1f, positive.targetPlaybackRate, 0f)
        assertFalse(positive.isWithinTolerance)

        val negative = DriftController.correct(driftMs = -500.0, targetPositionMs = 8_000L, isPlaying = true)
        assertEquals(DriftCorrectionMode.HARD_SEEK, negative.mode)
        assertEquals(8_000L, negative.seekToPositionMs)

        val huge = DriftController.correct(driftMs = 5_000.0, targetPositionMs = 1L, isPlaying = true)
        assertEquals(DriftCorrectionMode.HARD_SEEK, huge.mode)
        assertEquals(1L, huge.seekToPositionMs)
    }

    @Test
    fun driftController_pausedPlayback_doesNotRateNudge() {
        val small = DriftController.correct(driftMs = 200.0, targetPositionMs = 4_000L, isPlaying = false)
        assertEquals(DriftCorrectionMode.LOCKED, small.mode)
        assertEquals(1f, small.targetPlaybackRate, 0f)
        assertNull(small.seekToPositionMs)

        val big = DriftController.correct(driftMs = -600.0, targetPositionMs = 4_000L, isPlaying = false)
        assertEquals(DriftCorrectionMode.HARD_SEEK, big.mode)
        assertEquals(4_000L, big.seekToPositionMs)
        assertEquals(1f, big.targetPlaybackRate, 0f)
    }

    @Test
    fun driftController_nonFiniteDriftAndNegativeTarget_areSanitized() {
        val nan = DriftController.correct(driftMs = Double.NaN, targetPositionMs = -100L, isPlaying = true)
        assertEquals(DriftCorrectionMode.LOCKED, nan.mode)
        assertEquals(0.0, nan.driftMs, 0.0)
        assertEquals(0L, nan.targetPositionMs)
        assertEquals(0L, nan.seekToPositionMs ?: 0L)

        val inf = DriftController.correct(driftMs = Double.POSITIVE_INFINITY, targetPositionMs = 50L, isPlaying = true)
        assertEquals(DriftCorrectionMode.LOCKED, inf.mode)
        assertEquals(1f, inf.targetPlaybackRate, 0f)
    }

    // -----------------------------------------------------------------------
    // Rooms, peers and host playback
    // -----------------------------------------------------------------------

    @Test
    fun createRoom_initializesHostPeerAndRoomCode() {
        val engine = WatchPartySyncEngine(clock = { 1_000L })
        val room = engine.createRoom(
            roomId = "movie-night",
            title = "Friday Horror",
            hostPeerId = "alice",
            hostDisplayName = "Alice",
            mediaId = "film-42",
            nowMillis = 2_500L,
        )

        assertEquals("movie-night", room.roomId)
        assertEquals("Friday Horror", room.title)
        assertEquals("film-42", room.mediaId)
        assertEquals("alice", room.hostPeerId)
        assertEquals(6, room.roomCode.length)
        assertTrue(room.roomCode.all { it.isDigit() || it in 'A'..'F' })
        assertEquals(1, room.peers.size)
        val host = room.peers.single()
        assertEquals("alice", host.peerId)
        assertEquals("Alice", host.displayName)
        assertEquals(WatchPartyRole.HOST, host.role)
        assertTrue(host.isHost)
        assertTrue(host.isOnline)
        assertTrue(host.isReady)
        assertEquals(2_500L, host.joinedAtMillis)
        assertEquals(1L, room.revision)
        assertEquals(2_500L, room.createdAtMillis)
        assertEquals(2_500L, room.updatedAtMillis)
        assertFalse(room.isPlaying)
        assertEquals(0L, room.positionMs)
        assertEquals(1f, room.playbackRate, 0f)
        assertNull(room.proposal)
        assertEquals(room, engine.room("movie-night"))
        assertEquals("movie-night", engine.state.value.activeRoomId)
        assertEquals("alice", engine.state.value.localPeerId)
    }

    @Test
    fun joinPeer_addsGuestAndIdempotentlyReconnects() {
        val engine = WatchPartySyncEngine(clock = { 100L })
        engine.createRoom("r1", hostPeerId = "alice", nowMillis = 100L)

        val joined = engine.joinPeer("r1", "bob", "Bob", nowMillis = 200L)
        assertNotNull(joined)
        assertEquals(2, joined!!.peers.size)
        val bob = joined.peer("bob")!!
        assertEquals(WatchPartyRole.GUEST, bob.role)
        assertTrue(bob.isOnline)
        assertFalse(bob.isReady)
        assertEquals(200L, bob.joinedAtMillis)
        assertEquals(2L, joined.revision)

        val again = engine.joinPeer("r1", "bob", "Bobby", nowMillis = 300L)!!
        assertEquals(2, again.peers.size)
        assertEquals("Bobby", again.peer("bob")!!.displayName)
        assertEquals(200L, again.peer("bob")!!.joinedAtMillis)
        assertEquals(300L, again.peer("bob")!!.lastSeenAtMillis)

        assertNull(engine.joinPeer("missing", "bob"))
    }

    @Test
    fun setPeerReady_updatesOnlyMemberAndRejectsUnknown() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice")
        engine.joinPeer("r1", "bob")
        assertNull(engine.setPeerReady("r1", "ghost", true))
        assertNull(engine.setPeerReady("r0", "bob", true))

        val room = engine.setPeerReady("r1", "bob", true, nowMillis = 500L)!!
        assertTrue(room.peer("bob")!!.isReady)
        assertEquals(500L, room.peer("bob")!!.lastSeenAtMillis)
    }

    @Test
    fun hostPlayback_extrapolatesAndFreezesCorrectly() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice", nowMillis = 0L)

        // Non-host cannot command playback.
        assertNull(engine.hostUpdatePlayback("r1", "bob", true, 1_000L))
        assertNull(engine.hostSeek("r1", "bob", 5_000L))
        assertNull(engine.hostSetPlaying("r1", "bob", true))

        val playing = engine.hostUpdatePlayback(
            roomId = "r1",
            hostPeerId = "alice",
            isPlaying = true,
            positionMs = 10_000L,
            playbackRate = 1f,
            nowMillis = 1_000L,
        )!!
        assertTrue(playing.isPlaying)
        assertEquals(10_000L, playing.positionMs)
        assertEquals(1_000L, playing.anchorHostMillis)
        assertEquals(10_000L, playing.hostPositionAt(999L))
        assertEquals(10_500L, playing.hostPositionAt(1_500L))

        val authoritativeRate = engine.hostUpdatePlayback(
            "r1", "alice", isPlaying = true, positionMs = 10_000L, playbackRate = 1.5f, nowMillis = 2_000L,
        )!!
        assertEquals(10_750L, authoritativeRate.hostPositionAt(2_500L))

        val sought = engine.hostSeek("r1", "alice", 60_000L, nowMillis = 3_000L)!!
        assertEquals(60_000L, sought.positionMs)
        assertEquals(61_500L, sought.hostPositionAt(4_000L))
        assertEquals(63_000L, sought.hostPositionAt(4_000L + 1_000L))

        val paused = engine.hostSetPlaying("r1", "alice", isPlaying = false, nowMillis = 5_000L)!!
        assertFalse(paused.isPlaying)
        assertEquals(63_000L, paused.positionMs)
        assertEquals(1f, paused.playbackRate, 0f)
        assertEquals(63_000L, paused.hostPositionAt(50_000L))

        val resumed = engine.hostSetPlaying("r1", "alice", isPlaying = true, nowMillis = 7_000L)!!
        assertTrue(resumed.isPlaying)
        assertEquals(63_000L, resumed.positionMs)
        assertEquals(64_000L, resumed.hostPositionAt(8_000L))
    }

    @Test
    fun hostUpdatePlayback_sanitizesRateAndNegativePosition() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice")

        val fast = engine.hostUpdatePlayback("r1", "alice", true, -500L, playbackRate = 99f)!!
        assertEquals(0L, fast.positionMs)
        assertEquals(4f, fast.playbackRate, 0f)

        val slow = engine.hostUpdatePlayback("r1", "alice", true, 10L, playbackRate = 0.01f)!!
        assertEquals(0.25f, slow.playbackRate, 0f)

        val nan = engine.hostUpdatePlayback("r1", "alice", true, 10L, playbackRate = Float.NaN)!!
        assertEquals(1f, nan.playbackRate, 0f)

        val seekNegative = engine.hostSeek("r1", "alice", -42L)!!
        assertEquals(0L, seekNegative.positionMs)
    }

    @Test
    fun hostSeek_reanchorsWithoutChangingPlayingState() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice")
        engine.hostUpdatePlayback("r1", "alice", isPlaying = true, positionMs = 1_000L, nowMillis = 100L)
        val room = engine.hostSeek("r1", "alice", 25_000L, nowMillis = 500L)!!
        assertTrue(room.isPlaying)
        assertEquals(25_000L, room.positionMs)
        assertEquals(500L, room.anchorHostMillis)
        assertEquals(26_000L, room.hostPositionAt(1_500L))
    }

    @Test
    fun room_peerHelpersAndQuorum() {
        val room = WatchPartyRoom(
            roomId = "r",
            hostPeerId = "a",
            peers = listOf(
                WatchPartyPeer("a", "A", WatchPartyRole.HOST, isOnline = true),
                WatchPartyPeer("b", "B", WatchPartyRole.GUEST, isOnline = true),
                WatchPartyPeer("c", "C", WatchPartyRole.GUEST, isOnline = false),
            ),
        )
        assertEquals("a", room.host?.peerId)
        assertEquals(2, room.onlinePeers.size)
        assertEquals(2, room.guestCount)
        assertEquals(2, room.majorityQuorum)
        assertTrue(room.hasPeer("c"))
        assertNull(room.peer(null))
        assertNull(room.peer("zzz"))

        val singleton = WatchPartyRoom(roomId = "s", hostPeerId = "a", peers = listOf(WatchPartyPeer("a", "A", WatchPartyRole.HOST)))
        assertEquals(1, singleton.majorityQuorum)

        val four = room.copy(peers = listOf("a", "b", "c", "d").map { WatchPartyPeer(it, it, isOnline = true) })
        assertEquals(3, four.majorityQuorum)
    }

    // -----------------------------------------------------------------------
    // Pause / resume consensus
    // -----------------------------------------------------------------------

    private fun threePeerRoom(): WatchPartySyncEngine {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice", nowMillis = 0L)
        engine.joinPeer("r1", "bob", nowMillis = 10L)
        engine.joinPeer("r1", "carol", nowMillis = 20L)
        engine.hostUpdatePlayback("r1", "alice", isPlaying = true, positionMs = 10_000L, nowMillis = 1_000L)
        return engine
    }

    @Test
    fun consensus_pauseRequiresMajorityAndFreezesExtrapolatedPosition() {
        val engine = threePeerRoom()
        val proposal = engine.proposePlaybackChange("r1", "bob", targetPlaying = false, nowMillis = 2_000L)!!
        assertEquals(ConsensusStatus.OPEN, proposal.status)
        assertEquals(2, proposal.quorum)
        assertEquals(listOf("bob"), proposal.approvals)
        assertTrue(proposal.isOpen)
        assertEquals(1, proposal.totalVotes)

        // Still playing before quorum.
        assertTrue(engine.room("r1")!!.isPlaying)
        val openRoom = engine.room("r1")!!
        assertEquals(proposal, openRoom.proposal)
        assertEquals(11_000L, openRoom.hostPositionAt(2_000L))

        // Duplicate / invalid votes do nothing.
        assertNull(engine.castVote("r1", "bob", proposal.proposalId, true, nowMillis = 2_100L))
        assertNull(engine.castVote("r1", "ghost", proposal.proposalId, true, nowMillis = 2_100L))
        assertNull(engine.castVote("r1", "carol", "wrong-id", true, nowMillis = 2_100L))

        val resolved = engine.castVote("r1", "carol", proposal.proposalId, approve = true, nowMillis = 2_500L)!!
        assertEquals(ConsensusStatus.APPROVED, resolved.status)
        assertEquals(listOf("bob", "carol"), resolved.approvals)
        assertFalse(resolved.isOpen)

        val room = engine.room("r1")!!
        assertFalse(room.isPlaying)
        assertEquals(11_500L, room.positionMs)
        assertEquals(2_500L, room.anchorHostMillis)
        assertEquals(1f, room.playbackRate, 0f)
        assertEquals(11_500L, room.hostPositionAt(99_000L))
        assertEquals(ConsensusStatus.APPROVED, room.proposal?.status)

        // Voting on a resolved proposal returns it unchanged.
        val late = engine.castVote("r1", "alice", proposal.proposalId, approve = true, nowMillis = 3_000L)!!
        assertEquals(ConsensusStatus.APPROVED, late.status)
    }

    @Test
    fun consensus_resumeVoteAnchorsFrozenPositionToNow() {
        val engine = threePeerRoom()
        val pause = engine.proposePlaybackChange("r1", "alice", targetPlaying = false, nowMillis = 2_000L)!!
        engine.castVote("r1", "bob", pause.proposalId, approve = true, nowMillis = 2_400L)
        val paused = engine.room("r1")!!
        assertFalse(paused.isPlaying)
        assertEquals(11_400L, paused.positionMs)

        val resume = engine.proposePlaybackChange("r1", "carol", targetPlaying = true, nowMillis = 5_000L)!!
        assertEquals(ConsensusStatus.OPEN, resume.status)
        assertEquals("carol", resume.proposerId)
        val approved = engine.castVote("r1", "alice", resume.proposalId, approve = true, nowMillis = 5_500L)!!
        assertEquals(ConsensusStatus.APPROVED, approved.status)

        val resumed = engine.room("r1")!!
        assertTrue(resumed.isPlaying)
        assertEquals(11_400L, resumed.positionMs)
        assertEquals(5_500L, resumed.anchorHostMillis)
        assertEquals(12_400L, resumed.hostPositionAt(6_500L))
    }

    @Test
    fun consensus_rejectionLeavesPlaybackUntouched() {
        val engine = threePeerRoom()
        val proposal = engine.proposePlaybackChange("r1", "bob", targetPlaying = false, nowMillis = 2_000L)!!
        val firstReject = engine.castVote("r1", "alice", proposal.proposalId, approve = false, nowMillis = 2_200L)!!
        assertEquals(ConsensusStatus.OPEN, firstReject.status)
        assertEquals(listOf("alice"), firstReject.rejections)
        val rejected = engine.castVote("r1", "carol", proposal.proposalId, approve = false, nowMillis = 2_300L)!!
        assertEquals(ConsensusStatus.REJECTED, rejected.status)
        assertEquals(listOf("alice", "carol"), rejected.rejections)
        assertEquals(1, rejected.approvals.size)

        val room = engine.room("r1")!!
        assertTrue(room.isPlaying)
        assertEquals(10_000L, room.positionMs)
        assertEquals(1_000L, room.anchorHostMillis)
        assertEquals(11_000L, room.hostPositionAt(2_000L))

        // A resolved proposal can be followed by a fresh ballot.
        val next = engine.proposePlaybackChange("r1", "bob", targetPlaying = false, nowMillis = 3_000L)!!
        assertTrue(next.isOpen)
    }

    @Test
    fun consensus_openProposalBlocksAnotherUntilExpired() {
        val engine = threePeerRoom()
        val first = engine.proposePlaybackChange("r1", "bob", targetPlaying = false, nowMillis = 2_000L, ttlMs = 5_000L)!!
        assertNull(engine.proposePlaybackChange("r1", "carol", targetPlaying = true, nowMillis = 2_500L))

        // At expiry, a vote expires the ballot and does not flip playback.
        val expired = engine.castVote("r1", "carol", first.proposalId, approve = true, nowMillis = 7_000L)!!
        assertEquals(ConsensusStatus.EXPIRED, expired.status)
        assertTrue(engine.room("r1")!!.isPlaying)

        // Expired proposal no longer blocks a fresh one.
        val second = engine.proposePlaybackChange("r1", "carol", targetPlaying = false, nowMillis = 7_100L)!!
        assertEquals(ConsensusStatus.OPEN, second.status)
        assertNotNull(second)
    }

    @Test
    fun consensus_expireProposalHonorsTtl() {
        val engine = threePeerRoom()
        val proposal = engine.proposePlaybackChange("r1", "bob", false, nowMillis = 2_000L, ttlMs = 1_000L)!!
        assertEquals(ConsensusStatus.OPEN, engine.expireProposal("r1", nowMillis = 2_999L)!!.status)
        val expired = engine.expireProposal("r1", nowMillis = 3_000L)!!
        assertEquals(ConsensusStatus.EXPIRED, expired.status)
        assertTrue(engine.room("r1")!!.isPlaying)
        assertEquals(ConsensusStatus.EXPIRED, engine.expireProposal("r1", nowMillis = 4_000L)!!.status)
        assertNull(engine.expireProposal("missing"))
    }

    @Test
    fun consensus_singlePeerAutoApprovesImmediately() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("solo", hostPeerId = "alice", nowMillis = 0L)
        val proposal = engine.proposePlaybackChange("solo", "alice", targetPlaying = false, nowMillis = 100L)!!
        assertEquals(ConsensusStatus.APPROVED, proposal.status)
        assertEquals(1, proposal.quorum)
        assertFalse(engine.room("solo")!!.isPlaying)
    }

    @Test
    fun consensus_validationRejectsOutsidersOfflinePeersAndUnknownRooms() {
        val engine = threePeerRoom()
        engine.disconnectPeer("r1", "carol", nowMillis = 1_500L)
        assertNull(engine.proposePlaybackChange("missing", "bob", false))
        assertNull(engine.proposePlaybackChange("r1", "ghost", false))
        assertNull(engine.proposePlaybackChange("r1", "carol", false))

        // With carol offline, quorum is 2 of 2 online peers (strict majority).
        val proposal = engine.proposePlaybackChange("r1", "bob", false, nowMillis = 2_000L)!!
        assertEquals(2, proposal.quorum)

        // Offline carol cannot vote.
        assertNull(engine.castVote("r1", "carol", proposal.proposalId, true, nowMillis = 2_100L))
        // Host alice as second online peer casts the deciding vote.
        val approved = engine.castVote("r1", "alice", proposal.proposalId, true, nowMillis = 2_200L)!!
        assertEquals(ConsensusStatus.APPROVED, approved.status)
        assertFalse(engine.room("r1")!!.isPlaying)
    }

    // -----------------------------------------------------------------------
    // Host handoff / election
    // -----------------------------------------------------------------------

    @Test
    fun handoffHost_transfersAuthorityAndFreezesRunningPosition() {
        val engine = threePeerRoom()
        assertNull(engine.handoffHost("r1", "bob", "carol"))
        assertNull(engine.handoffHost("r1", "alice", "alice"))
        assertNull(engine.handoffHost("r1", "alice", "ghost"))
        assertNull(engine.handoffHost("missing", "alice", "bob"))

        val handedOff = engine.handoffHost("r1", "alice", "carol", nowMillis = 3_000L)!!
        assertEquals("carol", handedOff.hostPeerId)
        assertEquals(WatchPartyRole.HOST, handedOff.peer("carol")!!.role)
        assertEquals(WatchPartyRole.GUEST, handedOff.peer("alice")!!.role)
        assertEquals(WatchPartyRole.GUEST, handedOff.peer("bob")!!.role)
        assertEquals(12_000L, handedOff.positionMs)
        assertEquals(3_000L, handedOff.anchorHostMillis)
        assertEquals(1f, handedOff.playbackRate, 0f)
        assertTrue(handedOff.isPlaying)

        // Old host lost command authority; new host gained it.
        assertNull(engine.hostUpdatePlayback("r1", "alice", false, 0L))
        val updated = engine.hostUpdatePlayback("r1", "carol", false, 12_000L, nowMillis = 3_500L)!!
        assertFalse(updated.isPlaying)
        assertEquals("carol", updated.hostPeerId)
    }

    @Test
    fun handoffHost_rejectsOfflineTarget() {
        val engine = threePeerRoom()
        engine.disconnectPeer("r1", "carol", nowMillis = 1_500L)
        assertNull(engine.handoffHost("r1", "alice", "carol", nowMillis = 2_000L))
    }

    @Test
    fun disconnectPeer_hostElectionPicksEarliestOnlinePeerWithDeterministicTieBreak() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice", nowMillis = 0L)
        engine.joinPeer("r1", "dave", nowMillis = 100L)
        engine.joinPeer("r1", "bob", nowMillis = 100L)
        engine.joinPeer("r1", "carol", nowMillis = 50L)
        engine.disconnectPeer("r1", "carol", nowMillis = 200L)

        val after = engine.disconnectPeer("r1", "alice", nowMillis = 300L)!!
        // Carol (earliest) is offline; bob/dave joined at 100 => bob wins on peerId.
        assertEquals("bob", after.hostPeerId)
        assertEquals(WatchPartyRole.HOST, after.peer("bob")!!.role)
        assertEquals(WatchPartyRole.GUEST, after.peer("dave")!!.role)
        assertEquals(WatchPartyRole.GUEST, after.peer("alice")!!.role)
        assertFalse(after.peer("alice")!!.isOnline)
        assertFalse(after.peer("carol")!!.isOnline)
    }

    @Test
    fun disconnectPeer_nonHostNoElectionAndLastPeerLeavesNoHost() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice", nowMillis = 0L)
        engine.joinPeer("r1", "bob", nowMillis = 10L)

        val afterGuest = engine.disconnectPeer("r1", "bob", nowMillis = 20L)!!
        assertEquals("alice", afterGuest.hostPeerId)
        assertFalse(afterGuest.peer("bob")!!.isOnline)

        val afterHost = engine.disconnectPeer("r1", "alice", nowMillis = 30L)!!
        assertEquals("", afterHost.hostPeerId)
        assertEquals(WatchPartyRole.GUEST, afterHost.peer("alice")!!.role)
        assertNull(afterHost.host)

        assertNull(engine.disconnectPeer("r1", "ghost", nowMillis = 40L))
        assertNull(engine.disconnectPeer("missing", "alice", nowMillis = 40L))
    }

    // -----------------------------------------------------------------------
    // Heartbeats, NTP sync and drift loop
    // -----------------------------------------------------------------------

    @Test
    fun createPing_incrementsSequence() {
        val engine = WatchPartySyncEngine(clock = { 5_000L })
        val first = engine.createPing("guest", localNowMillis = 5_000L)
        val second = engine.createPing("guest")
        assertEquals(1L, first.sequence)
        assertFalse(first.isPong)
        assertEquals(5_000L, first.clientSentAtMillis)
        assertEquals("guest", first.senderId)
        assertEquals(2L, second.sequence)
        assertEquals(5_000L, second.clientSentAtMillis)
        assertEquals(3L, engine.state.value.nextSequence)
    }

    @Test
    fun respondToPing_onlyCurrentHostAnswersRealPings() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice", nowMillis = 0L)
        engine.joinPeer("r1", "bob", nowMillis = 0L)
        engine.hostUpdatePlayback("r1", "alice", isPlaying = true, positionMs = 5_000L, nowMillis = 1_000L)
        val ping = engine.createPing("bob", localNowMillis = 1_100L)

        assertNull(engine.respondToPing("missing", "alice", ping))
        assertNull(engine.respondToPing("r1", "bob", ping))

        val reply = engine.respondToPing("r1", "alice", ping, nowMillis = 1_250L, processingDelayMs = 30L)!!
        assertTrue(reply.isPong)
        assertEquals("alice", reply.senderId)
        assertEquals(ping.sequence, reply.sequence)
        assertEquals(ping.clientSentAtMillis, reply.clientSentAtMillis)
        assertEquals(1_250L, reply.hostReceivedAtMillis)
        assertEquals(1_280L, reply.hostSentAtMillis)
        assertEquals(5_280L, reply.playbackPositionMs)
        assertEquals(true, reply.playbackPlaying)
        assertEquals(1f, reply.playbackRate)
        assertEquals(engine.room("r1")!!.revision, reply.revision)

        // A pong cannot be answered as a ping.
        assertNull(engine.respondToPing("r1", "alice", reply, nowMillis = 1_300L))
    }

    @Test
    fun applyHeartbeatPong_estimatesOffsetTargetAndRateNudge() {
        val hostEngine = WatchPartySyncEngine(clock = { 0L })
        hostEngine.createRoom("r1", hostPeerId = "host", nowMillis = 10_000L)
        hostEngine.joinPeer("r1", "guest", nowMillis = 10_000L)
        hostEngine.hostUpdatePlayback("r1", "host", isPlaying = true, positionMs = 5_000L, nowMillis = 10_000L)

        val guestEngine = WatchPartySyncEngine(clock = { 0L })
        guestEngine.createRoom("r1", hostPeerId = "host", nowMillis = 10_000L)
        guestEngine.joinPeer("r1", "guest", nowMillis = 10_000L)
        guestEngine.setLocalPlayback("r1", isPlaying = true, positionMs = 5_000L, localNowMillis = 10_000L)

        // Host clock is local + 200ms. Up delay 50, host processing 10, down 50.
        // local t0=10000 -> host t1=10250, t2=10260 -> local t3=10110.
        val ping = guestEngine.createPing("guest", localNowMillis = 10_000L)
        val reply = hostEngine.respondToPing("r1", "host", ping, nowMillis = 10_250L, processingDelayMs = 10L)!!
        val result = guestEngine.applyHeartbeatPong(
            roomId = "r1",
            localPeerId = "guest",
            pong = reply,
            localReceivedAtMillis = 10_110L,
        )!!

        assertEquals(200.0, result.clockOffsetMs, 1e-6)
        assertEquals(100.0, result.roundTripMs, 1e-6)
        assertEquals(10_310L, result.estimatedHostTimeMs)
        assertEquals(5_310L, result.hostTargetPositionMs)
        assertEquals(5_110L, result.localPositionMs)
        assertEquals(-200.0, result.driftMs, 1e-6)
        assertEquals(DriftCorrectionMode.RATE_NUDGE, result.correction.mode)
        assertEquals(1.03f, result.correction.targetPlaybackRate, 1e-5f)

        // Peer telemetry and synced room snapshot updated.
        val guestPeer = result.room.peer("guest")!!
        assertEquals(200.0, guestPeer.clockOffsetMs, 1e-6)
        assertEquals(100.0, guestPeer.roundTripMs, 1e-6)
        assertEquals(-200.0, guestPeer.driftMs, 1e-6)
        assertTrue(result.room.isPlaying)
        assertEquals(5_260L, result.room.positionMs)
        assertEquals(10_260L, result.room.anchorHostMillis)
        assertEquals(5_310L, result.room.hostPositionAt(10_310L))

        // Local player now runs at the nudge rate from the measured position.
        val local = guestEngine.state.value.localPlayback["r1"]!!
        assertTrue(local.isPlaying)
        assertEquals(5_110L, local.positionMs)
        assertEquals(1.03f, local.playbackRate, 1e-5f)
        assertEquals(10_110L, local.anchorLocalMillis)
        assertEquals(5_110L + 103L, guestEngine.localPositionAt("r1", 10_210L))
        assertEquals(200.0, guestEngine.clockOffsetMs, 1e-6)
        assertEquals(100.0, guestEngine.roundTripMs, 1e-6)
        assertEquals(result.correction, guestEngine.state.value.lastDriftCorrection)
    }

    @Test
    fun applyHeartbeatPong_largeDriftHardSeeksLocalPlayer() {
        val hostEngine = WatchPartySyncEngine(clock = { 0L })
        hostEngine.createRoom("r1", hostPeerId = "host", nowMillis = 10_000L)
        hostEngine.joinPeer("r1", "guest", nowMillis = 10_000L)
        hostEngine.hostUpdatePlayback("r1", "host", isPlaying = true, positionMs = 5_000L, nowMillis = 10_000L)

        val guestEngine = WatchPartySyncEngine(clock = { 0L })
        guestEngine.createRoom("r1", hostPeerId = "host", nowMillis = 10_000L)
        guestEngine.joinPeer("r1", "guest", nowMillis = 10_000L)
        // Guest is 900ms ahead of the host position at receive time.
        guestEngine.setLocalPlayback("r1", isPlaying = true, positionMs = 5_000L, localNowMillis = 9_200L)

        val ping = guestEngine.createPing("guest", localNowMillis = 10_000L)
        val reply = hostEngine.respondToPing("r1", "host", ping, nowMillis = 10_250L, processingDelayMs = 10L)!!
        val result = guestEngine.applyHeartbeatPong("r1", "guest", reply, localReceivedAtMillis = 10_110L)!!

        assertEquals(5_910L, result.localPositionMs)
        assertEquals(5_310L, result.hostTargetPositionMs)
        assertEquals(600.0, result.driftMs, 1e-6)
        assertEquals(DriftCorrectionMode.HARD_SEEK, result.correction.mode)
        assertEquals(5_310L, result.correction.seekToPositionMs)
        assertEquals(1f, result.correction.targetPlaybackRate, 0f)

        val local = guestEngine.state.value.localPlayback["r1"]!!
        assertEquals(5_310L, local.positionMs)
        assertEquals(10_110L, local.anchorLocalMillis)
        assertEquals(1f, local.playbackRate, 0f)
        assertTrue(local.isPlaying)
    }

    @Test
    fun applyHeartbeatPong_smallDriftStaysLockedAndSleepingHostFreezes() {
        val guestEngine = WatchPartySyncEngine(clock = { 0L })
        guestEngine.createRoom("r1", hostPeerId = "host", nowMillis = 10_000L)
        guestEngine.joinPeer("r1", "guest", nowMillis = 10_000L)

        // Host paused at 5,000ms.
        val reply = pong(
            t0 = 10_000L,
            t1 = 10_050L,
            t2 = 10_060L,
            positionMs = 5_000L,
            playing = false,
            revision = guestEngine.room("r1")!!.revision,
        )
        guestEngine.setLocalPlayback("r1", isPlaying = false, positionMs = 5_020L, localNowMillis = 10_000L)
        val result = guestEngine.applyHeartbeatPong("r1", "guest", reply, localReceivedAtMillis = 10_110L)!!

        assertEquals(0.0, result.clockOffsetMs, 1e-6)
        assertEquals(5_000L, result.hostTargetPositionMs)
        assertEquals(5_020L, result.localPositionMs)
        assertEquals(20.0, result.driftMs, 1e-6)
        assertEquals(DriftCorrectionMode.LOCKED, result.correction.mode)
        assertEquals(1f, result.correction.targetPlaybackRate, 0f)
        assertFalse(result.room.isPlaying)
        assertEquals(5_000L, result.room.positionMs)
        assertFalse(guestEngine.state.value.localPlayback["r1"]!!.isPlaying)
    }

    @Test
    fun applyHeartbeatPong_rejectsInvalidInputsWithoutMutatingClock() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "host", nowMillis = 0L)
        engine.joinPeer("r1", "guest", nowMillis = 0L)

        val ping = engine.createPing("guest", localNowMillis = 1_000L)
        assertNull(engine.applyHeartbeatPong("missing", "guest", pong(1_000L, 1_050L, 1_060L, 0L), 1_100L))
        assertNull(engine.applyHeartbeatPong("r1", "guest", ping, 1_100L))
        // Negative RTT sample.
        assertNull(engine.applyHeartbeatPong("r1", "guest", pong(1_000L, 1_300L, 1_500L, 0L), 1_100L))
        assertNull(engine.applyHeartbeatPong("r1", "guest", ping.copy(isPong = true), 1_100L))
        assertFalse(engine.state.value.let { it.clockOffsetMs != 0.0 || it.roundTripMs != 0.0 })
    }

    @Test
    fun driftLoop_convergesSubFortyMillisecondsWithoutHardSeek() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "host", nowMillis = 10_000L)
        engine.joinPeer("r1", "guest", nowMillis = 10_000L)
        val roomRevision = engine.room("r1")!!.revision

        // Host starts at 0 at t=10s; guest starts 200ms ahead.
        engine.setLocalPlayback("r1", isPlaying = true, positionMs = 200L, localNowMillis = 10_000L)

        var lastResult: HeartbeatSyncResult? = null
        var hardSeeks = 0
        var localNow = 10_055L
        repeat(150) { step ->
            // Symmetric 25ms link + 5ms host processing => RTT 50ms, offset 0.
            val t3 = localNow
            val t0 = t3 - 55L
            val t1 = t0 + 25L
            val t2 = t1 + 5L
            val hostPositionAtT2 = (t2 - 10_000L).coerceAtLeast(0L)
            val reply = pong(
                t0 = t0,
                t1 = t1,
                t2 = t2,
                positionMs = hostPositionAtT2,
                playing = true,
                revision = roomRevision,
            )
            val result = engine.applyHeartbeatPong("r1", "guest", reply, localReceivedAtMillis = t3)!!
            lastResult = result
            if (result.correction.mode == DriftCorrectionMode.HARD_SEEK) hardSeeks++
            localNow += 100L
        }

        assertEquals(0, hardSeeks)
        val finalResult = lastResult!!
        assertEquals(0.0, finalResult.clockOffsetMs, 1e-6)
        assertEquals(50.0, finalResult.roundTripMs, 1e-6)
        assertTrue(
            "expected sub-40ms drift, was ${finalResult.driftMs}",
            abs(finalResult.driftMs) < DriftController.DRIFT_TOLERANCE_MS,
        )
        assertTrue(finalResult.correction.isWithinTolerance)
        assertEquals(DriftCorrectionMode.LOCKED, finalResult.correction.mode)
        assertEquals(1f, finalResult.correction.targetPlaybackRate, 0f)
    }

    @Test
    fun resetClockEstimator_clearsOffsetAndRoundTrip() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "host", nowMillis = 0L)
        engine.joinPeer("r1", "guest", nowMillis = 0L)
        val reply = pong(1_000L, 1_250L, 1_260L, 0L)
        assertNotNull(engine.applyHeartbeatPong("r1", "guest", reply, 1_110L))
        assertEquals(200.0, engine.clockOffsetMs, 1e-6)

        engine.resetClockEstimator()
        assertEquals(0.0, engine.clockOffsetMs, 0.0)
        assertEquals(0.0, engine.roundTripMs, 0.0)
        assertNull(engine.state.value.lastDriftCorrection)
    }

    // -----------------------------------------------------------------------
    // Spatial reactions
    // -----------------------------------------------------------------------

    @Test
    fun sendReaction_buildsSpatialBurstAndDeduplicates() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "alice", hostDisplayName = "Alice", nowMillis = 0L)
        engine.joinPeer("r1", "bob", "Bob", nowMillis = 0L)

        assertNull(engine.sendReaction("missing", "bob", ReactionKind.HEART))
        assertNull(engine.sendReaction("r1", "ghost", ReactionKind.HEART))
        engine.disconnectPeer("r1", "bob", nowMillis = 10L)
        assertNull(engine.sendReaction("r1", "bob", ReactionKind.HEART, nowHostMillis = 20L))
        engine.joinPeer("r1", "bob", "Bob", nowMillis = 30L)

        val burst = engine.sendReaction(
            roomId = "r1",
            senderId = "bob",
            kind = ReactionKind.POPCORN,
            nowHostMillis = 1_000L,
            ttlMs = 2_400L,
            count = 3,
            yawDeg = 120f,
            pitchDeg = -80f,
            distanceMeters = 9f,
            intensity = 2f,
        )!!
        assertEquals("r1-rx-1", burst.id)
        assertEquals("r1", burst.roomId)
        assertEquals("bob", burst.senderId)
        assertEquals("Bob", burst.senderDisplayName)
        assertEquals(ReactionKind.POPCORN, burst.kind)
        assertEquals(ReactionKind.POPCORN.glyph, burst.glyph)
        assertEquals(3, burst.count)
        assertEquals(1f, burst.intensity, 0f)
        assertEquals(70f, burst.anchorYawDeg, 0f)
        assertEquals(-45f, burst.anchorPitchDeg, 0f)
        assertEquals(4f, burst.anchorDistanceMeters, 0f)
        assertEquals(1_000L, burst.emittedAtHostMillis)
        assertEquals(3_400L, burst.expiresAtHostMillis)
        assertEquals(1L, burst.sequence)

        assertEquals(listOf(burst), engine.activeReactions("r1", localNowMillis = 1_000L))
        // Duplicate ingestion does not add a second burst.
        assertTrue(engine.ingestReaction(burst, localNowMillis = 1_000L))
        assertEquals(1, engine.activeReactions("r1", localNowMillis = 1_000L).size)
        assertEquals(0, engine.activeReactions("other", localNowMillis = 1_000L).size)
        // Blank-id burst ignored.
        assertFalse(engine.ingestReaction(burst.copy(id = ""), localNowMillis = 1_000L))

        val second = engine.sendReaction("r1", "alice", ReactionKind.FIRE, nowHostMillis = 1_100L)!!
        assertEquals("r1-rx-2", second.id)
        assertEquals(2L, second.sequence)
        assertEquals(3L, engine.state.value.nextReactionSequence)
        assertEquals(2, engine.activeReactions("r1", localNowMillis = 1_100L).size)
    }

    @Test
    fun reactions_expireAfterTtlAndRespectClockOffset() {
        val engine = WatchPartySyncEngine(clock = { 0L })
        engine.createRoom("r1", hostPeerId = "host", nowMillis = 0L)
        engine.joinPeer("r1", "guest", nowMillis = 0L)

        // Learn host offset = +200ms.
        val reply = pong(1_000L, 1_250L, 1_260L, 0L)
        assertNotNull(engine.applyHeartbeatPong("r1", "guest", reply, 1_110L))
        assertEquals(200.0, engine.clockOffsetMs, 1e-6)

        // Local clock is host - 200. Host time 5,000 => local 4,800.
        val burst = engine.sendReaction("r1", "host", ReactionKind.HEART, nowHostMillis = 5_000L, ttlMs = 1_000L)!!
        assertEquals(1, engine.activeReactions("r1", localNowMillis = 4_800L).size)
        assertEquals(1, engine.activeReactions("r1", localNowMillis = 5_799L).size)
        assertEquals(0, engine.activeReactions("r1", localNowMillis = 5_800L).size)

        // Ingesting after expiry is rejected.
        val late = burst.copy(id = "late", emittedAtHostMillis = 1_000L, expiresAtHostMillis = 2_000L)
        assertFalse(engine.ingestReaction(late, localNowMillis = 4_800L))
        // Ingesting a fresh remote reaction stores it in host-time order.
        val fresh = burst.copy(id = "remote", emittedAtHostMillis = 6_000L, expiresAtHostMillis = 7_000L)
        assertTrue(engine.ingestReaction(fresh, localNowMillis = 5_800L))
        assertEquals(listOf("remote"), engine.activeReactions("r1", localNowMillis = 5_800L).map { it.id })
    }

    // -----------------------------------------------------------------------
    // JSON message codec + serialization
    // -----------------------------------------------------------------------

    private fun fullRoom(): WatchPartyRoom {
        val engine = threePeerRoom()
        val proposal = engine.proposePlaybackChange("r1", "bob", targetPlaying = false, nowMillis = 2_000L)!!
        return engine.room("r1")!!.copy(proposal = proposal)
    }

    @Test
    fun codec_roundTripsEveryMessageType() {
        val room = fullRoom()
        val heartbeat = SyncHeartbeat(
            senderId = "host",
            sequence = 4L,
            clientSentAtMillis = 1_000L,
            hostReceivedAtMillis = 1_250L,
            hostSentAtMillis = 1_270L,
            isPong = true,
            playbackPositionMs = 9_000L,
            playbackPlaying = true,
            playbackRate = 1.01f,
            revision = 7L,
        )
        val reaction = SpatialReactionBurst(
            id = "r1-rx-9",
            roomId = "r1",
            senderId = "bob",
            senderDisplayName = "Bob",
            kind = ReactionKind.SPARKLE,
            glyph = ReactionKind.SPARKLE.glyph,
            intensity = 0.8f,
            count = 2,
            emittedAtHostMillis = 5_000L,
            expiresAtHostMillis = 7_400L,
            anchorYawDeg = -12f,
            anchorPitchDeg = 8f,
            anchorDistanceMeters = 2.1f,
            sequence = 9L,
        )
        val proposal = room.proposal!!
        val messages: List<WatchPartyMessage> = listOf(
            HeartbeatMessage(roomId = "r1", senderId = "host", heartbeat = heartbeat),
            RoomStateMessage(roomId = "r1", senderId = "host", room = room, sentAtHostMillis = 8_000L),
            PlaybackCommandMessage(
                roomId = "r1",
                senderId = "host",
                isPlaying = true,
                positionMs = 12_345L,
                playbackRate = 1.02f,
                sentAtHostMillis = 8_100L,
                revision = 9L,
            ),
            ConsensusProposalMessage(roomId = "r1", senderId = "bob", proposal = proposal),
            ConsensusVoteMessage(
                roomId = "r1",
                senderId = "carol",
                proposalId = proposal.proposalId,
                approve = true,
                sentAtHostMillis = 8_200L,
            ),
            HostHandoffMessage(
                roomId = "r1",
                senderId = "alice",
                fromHostId = "alice",
                toHostId = "carol",
                effectiveAtHostMillis = 8_300L,
                revision = 10L,
            ),
            ReactionMessage(roomId = "r1", senderId = "bob", reaction = reaction),
        )

        messages.forEach { message ->
            val encoded = WatchPartyMessageCodec.encode(message)
            assertTrue(encoded.contains("\"kind\":"))
            val decoded = WatchPartyMessageCodec.decode(encoded)
            assertEquals(message, decoded)
            assertEquals(message::class, decoded::class)
        }
        assertEquals(messages.size, messages.map { it::class }.toSet().size)
    }

    @Test
    fun codec_encodesDiscriminatorDefaultsAndToleratesUnknownKeys() {
        val message = HeartbeatMessage(
            roomId = "r1",
            senderId = "host",
            heartbeat = SyncHeartbeat(senderId = "host", sequence = 1L),
        )
        val encoded = WatchPartyMessageCodec.encode(message)
        assertTrue(encoded.contains("\"kind\":\"heartbeat\""))
        // encodeDefaults = true keeps defaulted fields present for strict peers.
        assertTrue(encoded.contains("\"isPong\":false"))
        assertTrue(encoded.contains("\"playbackRate\"") || encoded.contains("\"sequence\":1"))

        val withExtra = encoded.dropLast(1) + ",\"futureField\":{\"nested\":[1,2,3]}}"
        assertEquals(message, WatchPartyMessageCodec.decode(withExtra))

        assertNull(WatchPartyMessageCodec.decodeOrNull("not json"))
        assertNull(WatchPartyMessageCodec.decodeOrNull("{}"))
        assertNull(WatchPartyMessageCodec.decodeOrNull("{\"kind\":\"unknown_type\"}"))
    }

    @Test
    fun codec_serializesModelsDirectlyWithStableWireNames() {
        val room = fullRoom()
        val roomJson = WatchPartyMessageCodec.json.encodeToString(room)
        val decodedRoom = WatchPartyMessageCodec.json.decodeFromString<WatchPartyRoom>(roomJson)
        assertEquals(room, decodedRoom)
        assertTrue(roomJson.contains("\"roomId\":\"r1\""))
        assertTrue(roomJson.contains("\"role\":\"host\"") || roomJson.contains("\"role\":\"guest\""))

        val peerJson = WatchPartyMessageCodec.json.encodeToString(
            WatchPartyPeer(peerId = "p", displayName = "P", role = WatchPartyRole.HOST),
        )
        assertTrue(peerJson.contains("\"role\":\"host\""))
        val decodedPeer = WatchPartyMessageCodec.json.decodeFromString<WatchPartyPeer>(peerJson)
        assertEquals(WatchPartyRole.HOST, decodedPeer.role)

        val burstJson = WatchPartyMessageCodec.json.encodeToString(
            SpatialReactionBurst(id = "x", kind = ReactionKind.SPARKLE),
        )
        assertTrue(burstJson.contains("\"kind\":\"sparkle\""))
        val decodedBurst = WatchPartyMessageCodec.json.decodeFromString<SpatialReactionBurst>(burstJson)
        assertEquals(ReactionKind.SPARKLE, decodedBurst.kind)
        assertEquals(ReactionKind.SPARKLE.glyph, decodedBurst.glyph)

        val proposalJson = WatchPartyMessageCodec.json.encodeToString(
            PauseConsensusProposal(proposalId = "p", status = ConsensusStatus.OPEN),
        )
        assertTrue(proposalJson.contains("\"status\":\"open\""))
        val decodedProposal = WatchPartyMessageCodec.json.decodeFromString<PauseConsensusProposal>(proposalJson)
        assertEquals(ConsensusStatus.OPEN, decodedProposal.status)
    }

    @Test
    fun wireEnums_parseFromWireTokens() {
        assertEquals(WatchPartyRole.HOST, WatchPartyRole.fromWire("host"))
        assertEquals(WatchPartyRole.GUEST, WatchPartyRole.fromWire(" GUEST "))
        assertNull(WatchPartyRole.fromWire("admin"))
        assertNull(WatchPartyRole.fromWire(null))

        assertEquals(ConsensusStatus.APPROVED, ConsensusStatus.fromWire("approved"))
        assertEquals(ConsensusStatus.EXPIRED, ConsensusStatus.fromWire("EXPIRED"))
        assertNull(ConsensusStatus.fromWire("pending"))

        assertEquals(ReactionKind.POPCORN, ReactionKind.fromWire("popcorn"))
        assertEquals(ReactionKind.FIRE, ReactionKind.fromWire("FIRE"))
        assertNull(ReactionKind.fromWire("clap"))
        assertNull(ReactionKind.fromWire(null))

        assertTrue(WatchPartyRole.HOST.isHost)
        assertFalse(WatchPartyRole.GUEST.isHost)
        assertTrue(ConsensusStatus.OPEN.isOpen)
        assertTrue(ConsensusStatus.REJECTED.isResolved)
        assertEquals("hard_seek", DriftCorrectionMode.HARD_SEEK.wire)
    }
}
