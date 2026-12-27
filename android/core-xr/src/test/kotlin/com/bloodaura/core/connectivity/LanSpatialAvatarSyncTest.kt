package com.bloodaura.core.connectivity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

class LanSpatialAvatarSyncTest {

    private val statsJson = Json { encodeDefaults = true }

    private class MutableClock(var nowMs: Long = 1_000L) {
        fun reader(): () -> Long = { nowMs }

        fun advance(deltaMs: Long) {
            nowMs += deltaMs
        }
    }

    private fun sync(
        localPeerId: String = "aura-1",
        clock: MutableClock = MutableClock(),
        maxPeers: Int = LanSpatialAvatarSync.MAX_PEERS,
        staleTimeoutMs: Long = LanSpatialAvatarSync.DEFAULT_STALE_TIMEOUT_MS,
        maxExtrapolationMs: Long = LanSpatialAvatarSync.DEFAULT_MAX_EXTRAPOLATION_MS,
        sampleHistorySize: Int = LanSpatialAvatarSync.DEFAULT_SAMPLE_HISTORY,
        maxExtrapolationSpeed: Float = LanSpatialAvatarSync.DEFAULT_MAX_EXTRAPOLATION_SPEED,
        targetHz: Int = LanSpatialAvatarSync.TARGET_SEND_RATE_HZ,
    ): LanSpatialAvatarSync = LanSpatialAvatarSync(
        localPeerId = localPeerId,
        maxPeers = maxPeers,
        staleTimeoutMs = staleTimeoutMs,
        maxExtrapolationMs = maxExtrapolationMs,
        sampleHistorySize = sampleHistorySize,
        maxExtrapolationSpeed = maxExtrapolationSpeed,
        targetHz = targetHz,
        now = clock.reader(),
    )

    private fun packet(
        peerId: String = "peer-1",
        sequenceNum: Int = 1,
        timestampMs: Long = 1_000L,
        headPosition: AvatarVec3 = AvatarVec3(0f, 1.6f, 0f),
        headRotation: AvatarQuaternion = AvatarQuaternion.IDENTITY,
        leftHandPosition: AvatarVec3 = AvatarVec3(-0.2f, 1.1f, -0.4f),
        leftPinch: Float = 0f,
        rightHandPosition: AvatarVec3 = AvatarVec3(0.2f, 1.1f, -0.4f),
        rightPinch: Float = 0f,
        speaking: Boolean = false,
        muted: Boolean = false,
        mode: AvatarSyncMode = AvatarSyncMode.FULL_AVATAR,
    ): AvatarPosePacket = AvatarPosePacket(
        peerId = peerId,
        sequenceNum = sequenceNum,
        timestampMs = timestampMs,
        headPosition = headPosition,
        headRotation = headRotation,
        leftHandPosition = leftHandPosition,
        leftPinch = leftPinch,
        rightHandPosition = rightHandPosition,
        rightPinch = rightPinch,
        speaking = speaking,
        muted = muted,
        mode = mode,
    )

    private fun rotY(degrees: Float): AvatarQuaternion {
        val half = Math.toRadians(degrees.toDouble()) / 2.0
        return AvatarQuaternion(0f, sin(half).toFloat(), 0f, kotlin.math.cos(half).toFloat())
    }

    private fun putFloatAt(bytes: ByteArray, offset: Int, value: Float) {
        ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).putFloat(offset, value)
    }

    private fun putIntAt(bytes: ByteArray, offset: Int, value: Int) {
        ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).putInt(offset, value)
    }

    private fun putLongAt(bytes: ByteArray, offset: Int, value: Long) {
        ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).putLong(offset, value)
    }

    private fun assertVecEquals(expected: AvatarVec3, actual: AvatarVec3, delta: Float = 1e-4f) {
        assertEquals(expected.x, actual.x, delta)
        assertEquals(expected.y, actual.y, delta)
        assertEquals(expected.z, actual.z, delta)
    }

    private fun assertQuatEquals(
        expected: AvatarQuaternion,
        actual: AvatarQuaternion,
        delta: Float = 1e-3f,
    ) {
        assertEquals(expected.x, actual.x, delta)
        assertEquals(expected.y, actual.y, delta)
        assertEquals(expected.z, actual.z, delta)
        assertEquals(expected.w, actual.w, delta)
    }

    // ── Constants & wire layout ──────────────────────────────────────────

    @Test
    fun constants_matchSixtyHertzEightPeerFixedFrameSpec() {
        assertEquals(60, LanSpatialAvatarSync.TARGET_SEND_RATE_HZ)
        assertEquals(16.6667, LanSpatialAvatarSync.FRAME_PERIOD_MS, 0.001)
        assertEquals(8, LanSpatialAvatarSync.MAX_PEERS)
        assertEquals(92, LanSpatialAvatarSync.PACKET_SIZE_BYTES)
        assertEquals(16, LanSpatialAvatarSync.PEER_ID_BYTES)
        assertEquals(1_000L, LanSpatialAvatarSync.DEFAULT_STALE_TIMEOUT_MS)
        assertEquals(200L, LanSpatialAvatarSync.DEFAULT_MAX_EXTRAPOLATION_MS)
    }

    @Test
    fun encodedPacket_isFixedSizeWithMagicHeaderVersionAndBigEndianFields() {
        val p = packet(
            peerId = "peer-7",
            sequenceNum = 0x01020304,
            timestampMs = 0x0102030405060708L,
            speaking = true,
            muted = false,
            mode = AvatarSyncMode.HOLOGRAM,
        )
        val bytes = LanSpatialAvatarSync.encodePacket(p)

        assertEquals(92, bytes.size)
        assertEquals(0xBA.toByte(), bytes[0])
        assertEquals(0x5A.toByte(), bytes[1])
        assertEquals(1.toByte(), bytes[2])
        // speaking bit 0 + hologram code 1 at bits 2..3 => 0b0101
        assertEquals(0b0101.toByte(), bytes[3])
        assertEquals(0x01020304, ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).getInt(4))
        assertEquals(
            0x0102030405060708L,
            ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).getLong(8),
        )
        assertArrayEqualsAscii("peer-7", bytes, 16)
    }

    private fun assertArrayEqualsAscii(text: String, bytes: ByteArray, offset: Int) {
        val encoded = text.toByteArray(Charsets.UTF_8)
        for (i in 0 until LanSpatialAvatarSync.PEER_ID_BYTES) {
            val expected = if (i < encoded.size) encoded[i] else 0.toByte()
            assertEquals("byte at peerId offset $i", expected, bytes[offset + i])
        }
    }

    // ── Codec round-trip ─────────────────────────────────────────────────

    @Test
    fun encodeDecode_roundTripsAllFieldsAndFlags() {
        val p = AvatarPosePacket(
            peerId = "laptop-01",
            sequenceNum = 42,
            timestampMs = 123_456_789L,
            headPosition = AvatarVec3(1.25f, -2.5f, 3.75f),
            headRotation = AvatarQuaternion(0.1f, 0.2f, 0.3f, 0.9f),
            leftHandPosition = AvatarVec3(-0.5f, 1.0f, -1.5f),
            leftPinch = 0.75f,
            rightHandPosition = AvatarVec3(0.5f, 1.0f, -1.5f),
            rightPinch = 0.25f,
            speaking = true,
            muted = false,
            mode = AvatarSyncMode.HOLOGRAM,
        )
        val encoded = LanSpatialAvatarSync.encodePacket(p)
        val decoded = LanSpatialAvatarSync.decodePacket(encoded)

        assertEquals(92, encoded.size)
        assertEquals(p, decoded)
        assertTrue(decoded.hasFiniteFields())
        assertTrue(decoded.encodedSizeBytes == 92)
    }

    @Test
    fun encodeDecode_preservesEveryModeAndBooleanCombination() {
        var seq = 0
        for (mode in AvatarSyncMode.entries) {
            for (speaking in listOf(false, true)) {
                for (muted in listOf(false, true)) {
                    seq++
                    val p = packet(
                        sequenceNum = seq,
                        timestampMs = 1_000L + seq,
                        speaking = speaking,
                        muted = muted,
                        mode = mode,
                    )
                    val decoded = LanSpatialAvatarSync.decodePacket(
                        LanSpatialAvatarSync.encodePacket(p),
                    )
                    assertEquals(p, decoded)
                    assertEquals(mode, decoded.mode)
                    assertEquals(speaking, decoded.speaking)
                    assertEquals(muted, decoded.muted)
                }
            }
        }
        assertEquals(AvatarSyncMode.FULL_AVATAR, AvatarSyncMode.fromCode(0))
        assertEquals(AvatarSyncMode.HOLOGRAM, AvatarSyncMode.fromCode(1))
        assertEquals(AvatarSyncMode.AUDIO_ONLY, AvatarSyncMode.fromCode(2))
        assertEquals(AvatarSyncMode.HIDDEN, AvatarSyncMode.fromCode(3))
        assertNull(AvatarSyncMode.fromCode(4))
        assertEquals(AvatarSyncMode.HIDDEN, AvatarSyncMode.fromWire("hidden"))
        assertNull(AvatarSyncMode.fromWire("nope"))
    }

    @Test
    fun encode_rejectsNaNAndInfinityAcrossEveryNumericField() {
        val bad = listOf(
            packet(headPosition = AvatarVec3(Float.NaN, 0f, 0f)),
            packet(headPosition = AvatarVec3(0f, Float.POSITIVE_INFINITY, 0f)),
            packet(headPosition = AvatarVec3(0f, 0f, Float.NEGATIVE_INFINITY)),
            packet(headRotation = AvatarQuaternion(Float.NaN, 0f, 0f, 1f)),
            packet(headRotation = AvatarQuaternion(0f, Float.POSITIVE_INFINITY, 0f, 1f)),
            packet(leftHandPosition = AvatarVec3(0f, Float.NaN, 0f)),
            packet(rightHandPosition = AvatarVec3(Float.NEGATIVE_INFINITY, 0f, 0f)),
            packet(leftPinch = Float.NaN),
            packet(rightPinch = Float.POSITIVE_INFINITY),
        )
        for (p in bad) {
            assertFalse(p.hasFiniteFields())
            assertThrows(AvatarPacketFormatException::class.java) {
                LanSpatialAvatarSync.encodePacket(p)
            }
        }
    }

    @Test
    fun encode_rejectsInvalidPeerIdRangesAndQuaternion() {
        val invalidPackets = listOf(
            packet(peerId = ""),
            packet(peerId = "   "),
            packet(peerId = "x".repeat(17)),
            packet(peerId = "pe\u0000er"),
            packet(peerId = "é".repeat(9)), // 18 UTF-8 bytes
            packet(sequenceNum = -1),
            packet(timestampMs = -1L),
            packet(headPosition = AvatarVec3(10_001f, 0f, 0f)),
            packet(leftHandPosition = AvatarVec3(0f, -10_001f, 0f)),
            packet(headRotation = AvatarQuaternion(0f, 0f, 0f, 0f)),
            packet(leftPinch = -0.01f),
            packet(leftPinch = 1.01f),
            packet(rightPinch = Float.NaN),
        )
        for (p in invalidPackets) {
            assertNotNull(LanSpatialAvatarSync.validationErrorOrNull(p))
            assertThrows(IllegalArgumentException::class.java) {
                LanSpatialAvatarSync.encodePacket(p)
            }
        }
        // 16-byte multi-byte UTF-8 peer id is accepted.
        val maxUtf8 = "é".repeat(8)
        assertEquals(16, maxUtf8.toByteArray(Charsets.UTF_8).size)
        assertEquals(
            maxUtf8,
            LanSpatialAvatarSync.decodePacket(
                LanSpatialAvatarSync.encodePacket(packet(peerId = maxUtf8)),
            ).peerId,
        )
    }

    // ── Decode rejection ─────────────────────────────────────────────────

    @Test
    fun decode_rejectsWrongLengthBadMagicBadVersionAndReservedFlags() {
        val valid = LanSpatialAvatarSync.encodePacket(packet())

        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(ByteArray(0))
        }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(valid.copyOf(valid.size - 1))
        }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(valid + byteArrayOf(0))
        }

        val badMagic = valid.copyOf()
        badMagic[0] = 0x00
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(badMagic)
        }

        val badVersion = valid.copyOf()
        badVersion[2] = 2
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(badVersion)
        }

        val reservedFlag = valid.copyOf()
        reservedFlag[3] = (reservedFlag[3].toInt() or 0x10).toByte()
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(reservedFlag)
        }
    }

    @Test
    fun decode_rejectsNaNAndInfinityFromWireBytes() {
        val valid = LanSpatialAvatarSync.encodePacket(packet())

        val nanHead = valid.copyOf().also { putFloatAt(it, 32, Float.NaN) }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(nanHead)
        }
        assertNull(LanSpatialAvatarSync.decodePacketOrNull(nanHead))

        val infQuat = valid.copyOf().also { putFloatAt(it, 48, Float.POSITIVE_INFINITY) }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(infQuat)
        }

        val nanHand = valid.copyOf().also { putFloatAt(it, 76, Float.NaN) }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(nanHand)
        }

        val outOfRangePinch = valid.copyOf().also { putFloatAt(it, 72, 1.5f) }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(outOfRangePinch)
        }

        val zeroQuat = valid.copyOf().also { bytes ->
            for (offset in 44 until 60) bytes[offset] = 0
        }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(zeroQuat)
        }

        val negativeSeq = valid.copyOf().also { putIntAt(it, 4, -1) }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(negativeSeq)
        }

        val negativeTs = valid.copyOf().also { putLongAt(it, 8, -1L) }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(negativeTs)
        }
    }

    @Test
    fun decode_rejectsCorruptPeerIdEncodings() {
        val valid = LanSpatialAvatarSync.encodePacket(packet(peerId = "ab"))

        val allZero = valid.copyOf().also { bytes ->
            for (offset in 16 until 32) bytes[offset] = 0
        }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(allZero)
        }

        val nonZeroAfterPadding = valid.copyOf().also { bytes ->
            for (offset in 16 until 32) bytes[offset] = 0
            bytes[16] = 'a'.code.toByte()
            bytes[18] = 'b'.code.toByte()
        }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(nonZeroAfterPadding)
        }

        val invalidUtf8 = valid.copyOf().also { bytes ->
            for (offset in 16 until 32) bytes[offset] = 0
            bytes[16] = 0xFF.toByte()
        }
        assertThrows(AvatarPacketFormatException::class.java) {
            LanSpatialAvatarSync.decodePacket(invalidUtf8)
        }
    }

    @Test
    fun decodePacketOrNull_returnsNullForGarbageAndPacketForValidBytes() {
        assertNull(LanSpatialAvatarSync.decodePacketOrNull(ByteArray(92)))
        val p = packet()
        assertEquals(p, LanSpatialAvatarSync.decodePacketOrNull(LanSpatialAvatarSync.encodePacket(p)))
    }

    // ── LAN peer validation ──────────────────────────────────────────────

    @Test
    fun lanPeerValidation_acceptsRfc1918AndLoopbackOnly() {
        assertTrue(LanSpatialAvatarSync.isLanPeer("192.168.1.20"))
        assertTrue(LanSpatialAvatarSync.isLanPeer("10.0.0.7"))
        assertTrue(LanSpatialAvatarSync.isLanPeer("172.16.0.9"))
        assertTrue(LanSpatialAvatarSync.isLanPeer("172.31.255.254"))
        assertTrue(LanSpatialAvatarSync.isLanPeer("127.0.0.1"))

        assertFalse(LanSpatialAvatarSync.isLanPeer(null))
        assertFalse(LanSpatialAvatarSync.isLanPeer(""))
        assertFalse(LanSpatialAvatarSync.isLanPeer("8.8.8.8"))
        assertFalse(LanSpatialAvatarSync.isLanPeer("172.15.0.1"))
        assertFalse(LanSpatialAvatarSync.isLanPeer("172.32.0.1"))
        assertFalse(LanSpatialAvatarSync.isLanPeer("192.169.1.1"))
        assertFalse(LanSpatialAvatarSync.isLanPeer("127.0.0.2"))
        assertFalse(LanSpatialAvatarSync.isLanPeer("192.168.1.256"))
        assertFalse(LanSpatialAvatarSync.isLanPeer("example.com"))
        assertFalse(LanSpatialAvatarSync.isLanPeer("::1"))
    }

    @Test
    fun receiveEncoded_rejectsNonLanSenderAndCountsRejections() {
        val engine = sync()
        val bytes = LanSpatialAvatarSync.encodePacket(packet())
        val now = 1_000L

        assertNull(engine.receiveEncoded(bytes, "8.8.8.8", nowMs = now))
        assertNull(engine.receiveEncoded(bytes, "172.32.0.5", nowMs = now))
        assertNull(engine.receiveEncoded(bytes, "not-an-ip", nowMs = now))
        assertNull(engine.receiveEncoded(bytes, null, nowMs = now))

        val stats = engine.stats
        assertEquals(4L, stats.nonLanRejections)
        assertEquals(4L, stats.rejectedPackets)
        assertEquals(0L, stats.acceptedPackets)
        assertEquals(0, stats.peerCount)
        assertTrue(engine.peersSnapshot().isEmpty())

        assertNotNull(engine.receiveEncoded(bytes, "192.168.1.20", nowMs = now))
        val followUp = LanSpatialAvatarSync.encodePacket(packet(sequenceNum = 2, timestampMs = now + 16L))
        assertNotNull(engine.receiveEncoded(followUp, "127.0.0.1", nowMs = now + 16L))
    }

    @Test
    fun receiveEncoded_rejectsMalformedWireBytesWithoutTouchingPeers() {
        val engine = sync()
        val corrupt = LanSpatialAvatarSync.encodePacket(packet()).also {
            putFloatAt(it, 32, Float.NaN)
        }
        assertNull(engine.receiveEncoded(corrupt, "192.168.1.20", nowMs = 1_000L))
        assertNull(engine.receiveEncoded(ByteArray(4), "192.168.1.20", nowMs = 1_000L))

        val stats = engine.stats
        assertEquals(2L, stats.malformedPackets)
        assertEquals(2L, stats.rejectedPackets)
        assertEquals(0L, stats.acceptedPackets)
        assertEquals(0, stats.peerCount)

        val good = LanSpatialAvatarSync.encodePacket(packet())
        val accepted = engine.receiveEncoded(good, "192.168.1.20", nowMs = 1_000L)
        assertNotNull(accepted)
        assertEquals(1L, engine.stats.acceptedPackets)
        assertEquals(1, engine.peerCount)
    }

    // ── Ingest, sequence & capacity ──────────────────────────────────────

    @Test
    fun receiveEncoded_acceptsValidPacketTracksPeerAndUpdatesStatsFlow() {
        val clock = MutableClock(5_000L)
        val engine = sync(clock = clock)
        val p = packet(
            peerId = "phone-1",
            sequenceNum = 7,
            timestampMs = 4_900L,
            headPosition = AvatarVec3(1f, 2f, 3f),
            headRotation = rotY(30f),
            leftPinch = 0.4f,
            rightPinch = 0.9f,
            speaking = true,
            mode = AvatarSyncMode.AUDIO_ONLY,
        )
        val bytes = LanSpatialAvatarSync.encodePacket(p)
        val accepted = engine.receiveEncoded(bytes, " 192.168.1.33 ", nowMs = 5_000L)

        assertEquals(p, accepted)
        assertEquals(1L, engine.stats.acceptedPackets)
        assertEquals(0L, engine.stats.rejectedPackets)
        assertEquals(5_000L, engine.stats.lastAcceptedAtMs)
        assertEquals(1, engine.stats.peerCount)
        assertEquals(engine.stats, engine.statsFlow.value)

        val snap = engine.peerSnapshot("phone-1")
        assertNotNull(snap)
        assertEquals("phone-1", snap!!.peerId)
        assertEquals("192.168.1.33", snap.ipAddress)
        assertEquals(5_000L, snap.lastReceivedAtMs)
        assertEquals(7, snap.lastSequenceNum)
        assertEquals(4_900L, snap.lastTimestampMs)
        assertEquals(1, snap.bufferedSamples)
        assertNull(engine.peerSnapshot("missing"))
    }

    @Test
    fun receivePacket_rejectsSelfEchoPackets() {
        val engine = sync(localPeerId = "aura-1")
        val echo = packet(peerId = "aura-1")
        assertFalse(engine.receivePacket(echo, "192.168.1.20", nowMs = 1_000L))
        assertTrue(engine.peersSnapshot().isEmpty())
        assertEquals(1L, engine.stats.selfEchoDrops)
        assertEquals(1L, engine.stats.rejectedPackets)
        assertEquals(0L, engine.stats.acceptedPackets)
    }

    @Test
    fun receivePacket_rejectsMalformedDecodedPackets() {
        val engine = sync()
        val nan = packet(headPosition = AvatarVec3(Float.NaN, 0f, 0f))
        assertFalse(engine.receivePacket(nan, "192.168.1.20", nowMs = 1_000L))
        assertFalse(engine.receivePacket(packet(leftPinch = 2f), "192.168.1.20", nowMs = 1_000L))
        assertFalse(engine.receivePacket(packet(peerId = " "), "192.168.1.20", nowMs = 1_000L))
        assertEquals(3L, engine.stats.malformedPackets)
        assertEquals(3L, engine.stats.rejectedPackets)
        assertEquals(0, engine.peerCount)
    }

    @Test
    fun roomCapacity_enforcesEightPeersAndAdmitsExistingPeers() {
        val engine = sync()
        for (i in 1..8) {
            val p = packet(peerId = "peer-$i", sequenceNum = 1, timestampMs = 1_000L + i)
            assertTrue(engine.receivePacket(p, "192.168.1.$i", nowMs = 1_000L))
        }
        assertEquals(8, engine.peerCount)
        assertEquals(8L, engine.stats.acceptedPackets)

        val ninth = packet(peerId = "peer-9", sequenceNum = 1, timestampMs = 1_010L)
        assertFalse(engine.receivePacket(ninth, "192.168.1.9", nowMs = 1_010L))
        assertEquals(1L, engine.stats.roomFullRejections)
        assertEquals(1L, engine.stats.rejectedPackets)
        assertNull(engine.peerSnapshot("peer-9"))

        // Existing peers can still send updates while the room is full.
        val update = packet(peerId = "peer-1", sequenceNum = 2, timestampMs = 1_020L)
        assertTrue(engine.receivePacket(update, "192.168.1.1", nowMs = 1_020L))
        assertEquals(9L, engine.stats.acceptedPackets)
        assertEquals(8, engine.peerCount)
    }

    @Test
    fun roomCapacity_evictsStalePeerBeforeAdmittingNewPeer() {
        val engine = sync(maxPeers = 1, staleTimeoutMs = 1_000L)
        assertTrue(
            engine.receivePacket(packet(peerId = "old-peer"), "192.168.1.2", nowMs = 1_000L),
        )
        assertFalse(
            engine.receivePacket(
                packet(peerId = "new-peer", timestampMs = 1_100L),
                "192.168.1.3",
                nowMs = 1_100L,
            ),
        )
        assertEquals(1L, engine.stats.roomFullRejections)

        // At exactly staleTimeoutMs the old peer is evicted, freeing the slot.
        assertTrue(
            engine.receivePacket(
                packet(peerId = "new-peer", timestampMs = 1_200L),
                "192.168.1.3",
                nowMs = 2_000L,
            ),
        )
        assertEquals(1, engine.peerCount)
        assertNull(engine.peerSnapshot("old-peer"))
        assertNotNull(engine.peerSnapshot("new-peer"))
        assertEquals(1L, engine.stats.evictedStalePeers)
    }

    @Test
    fun sequenceNumbers_mustStrictlyIncreasePerPeer() {
        val engine = sync()
        assertTrue(engine.receivePacket(packet(sequenceNum = 5, timestampMs = 1_000L), "192.168.1.2", 1_000L))
        assertFalse(engine.receivePacket(packet(sequenceNum = 5, timestampMs = 1_020L), "192.168.1.2", 1_020L))
        assertFalse(engine.receivePacket(packet(sequenceNum = 4, timestampMs = 1_040L), "192.168.1.2", 1_040L))
        assertEquals(2L, engine.stats.staleSequenceDrops)
        assertEquals(1L, engine.stats.acceptedPackets)

        // Another peer has an independent sequence space.
        assertTrue(
            engine.receivePacket(
                packet(peerId = "peer-2", sequenceNum = 1, timestampMs = 500L),
                "192.168.1.3",
                1_040L,
            ),
        )
        assertTrue(engine.receivePacket(packet(sequenceNum = 6, timestampMs = 1_060L), "192.168.1.2", 1_060L))
        assertEquals(3L, engine.stats.acceptedPackets)
    }

    @Test
    fun timestamps_mustBeStrictlyMonotonicPerPeer() {
        val engine = sync()
        assertTrue(engine.receivePacket(packet(sequenceNum = 1, timestampMs = 1_000L), "192.168.1.2", 1_000L))
        assertFalse(engine.receivePacket(packet(sequenceNum = 2, timestampMs = 1_000L), "192.168.1.2", 1_016L))
        assertFalse(engine.receivePacket(packet(sequenceNum = 3, timestampMs = 999L), "192.168.1.2", 1_016L))
        assertEquals(2L, engine.stats.nonMonotonicTimestampDrops)
        assertEquals(1L, engine.stats.acceptedPackets)

        assertTrue(engine.receivePacket(packet(sequenceNum = 4, timestampMs = 1_016L), "192.168.1.2", 1_016L))
        assertEquals(2L, engine.stats.acceptedPackets)
    }

    @Test
    fun sixtyHertzStream_overOneSecondIsAcceptedForEightPeers() {
        val engine = sync()
        var accepted = 0L
        for (frame in 0 until 60) {
            val ts = 10_000L + frame * 16L
            for (peer in 1..8) {
                val p = packet(
                    peerId = "peer-$peer",
                    sequenceNum = frame + 1,
                    timestampMs = ts,
                    headPosition = AvatarVec3(frame * 0.01f, 1.6f, 0f),
                )
                if (engine.receivePacket(p, "192.168.1.$peer", nowMs = ts + 4L)) {
                    accepted++
                }
            }
        }
        assertEquals(60L * 8L, accepted)
        assertEquals(60L * 8L, engine.stats.acceptedPackets)
        assertEquals(8, engine.peerCount)
    }

    // ── Interpolation ────────────────────────────────────────────────────

    @Test
    fun samplePeerPose_linearInterpolatesPositionsAndPinches() {
        val engine = sync()
        val a = packet(
            peerId = "peer-1",
            sequenceNum = 1,
            timestampMs = 1_000L,
            headPosition = AvatarVec3(0f, 0f, 0f),
            headRotation = AvatarQuaternion.IDENTITY,
            leftHandPosition = AvatarVec3(0f, 0f, 0f),
            leftPinch = 0f,
            rightHandPosition = AvatarVec3(2f, 0f, 0f),
            rightPinch = 0.2f,
            speaking = false,
            mode = AvatarSyncMode.FULL_AVATAR,
        )
        val b = packet(
            peerId = "peer-1",
            sequenceNum = 2,
            timestampMs = 1_100L,
            headPosition = AvatarVec3(10f, 20f, 30f),
            headRotation = AvatarQuaternion.IDENTITY,
            leftHandPosition = AvatarVec3(1f, 2f, 3f),
            leftPinch = 1f,
            rightHandPosition = AvatarVec3(4f, 2f, 0f),
            rightPinch = 0.8f,
            speaking = true,
            muted = true,
            mode = AvatarSyncMode.HOLOGRAM,
        )
        assertTrue(engine.receivePacket(a, "192.168.1.2", nowMs = 1_000L))
        assertTrue(engine.receivePacket(b, "192.168.1.2", nowMs = 1_100L))

        val mid = engine.samplePeerPose("peer-1", 1_050L)
        assertNotNull(mid)
        assertEquals("peer-1", mid!!.peerId)
        assertFalse(mid.deadReckoned)
        assertVecEquals(AvatarVec3(5f, 10f, 15f), mid.headPosition)
        assertVecEquals(AvatarVec3(0.5f, 1f, 1.5f), mid.leftHandPosition)
        assertVecEquals(AvatarVec3(3f, 1f, 0f), mid.rightHandPosition)
        assertEquals(0.5f, mid.leftPinch, 1e-4f)
        assertEquals(0.5f, mid.rightPinch, 1e-4f)
        assertTrue(mid.speaking)
        assertTrue(mid.muted)
        assertEquals(AvatarSyncMode.HOLOGRAM, mid.mode)
        assertEquals(2, mid.sequenceNum)
        assertEquals(1_050L, mid.timestampMs)

        val quarter = engine.samplePeerPose("peer-1", 1_025L)!!
        assertVecEquals(AvatarVec3(2.5f, 5f, 7.5f), quarter.headPosition)
        assertEquals(0.25f, quarter.leftPinch, 1e-4f)
        assertEquals(1, quarter.sequenceNum)

        // Exact sample timestamps return the sample itself.
        val atFirst = engine.samplePeerPose("peer-1", 1_000L)!!
        assertVecEquals(AvatarVec3(0f, 0f, 0f), atFirst.headPosition)
        assertFalse(atFirst.speaking)
        assertEquals(AvatarSyncMode.FULL_AVATAR, atFirst.mode)

        val atLast = engine.samplePeerPose("peer-1", 1_100L)!!
        assertVecEquals(AvatarVec3(10f, 20f, 30f), atLast.headPosition)
        assertFalse(atLast.deadReckoned)

        assertEquals(2L, engine.stats.interpolatedSamples)
    }

    @Test
    fun samplePeerPose_slerpsHeadRotationAlongShortestArc() {
        val engine = sync()
        val a = packet(sequenceNum = 1, timestampMs = 1_000L, headRotation = AvatarQuaternion.IDENTITY)
        val b = packet(sequenceNum = 2, timestampMs = 1_100L, headRotation = rotY(90f))
        assertTrue(engine.receivePacket(a, "192.168.1.2", nowMs = 1_000L))
        assertTrue(engine.receivePacket(b, "192.168.1.2", nowMs = 1_100L))

        val mid = engine.samplePeerPose("peer-1", 1_050L)!!
        val expected = rotY(45f)
        assertQuatEquals(expected, mid.headRotation)
        assertEquals(1f, mid.headRotation.norm(), 1e-4f)

        // Negated destination quaternion represents the same rotation; shortest arc
        // must produce the same positive-hemisphere interpolation result.
        val direct = AvatarQuaternion(0f, rotY(90f).y, 0f, rotY(90f).w)
        val negated = AvatarQuaternion(0f, -direct.y, 0f, -direct.w)
        assertQuatEquals(expected, AvatarQuaternion.slerp(AvatarQuaternion.IDENTITY, negated, 0.5f))
        assertQuatEquals(AvatarQuaternion.IDENTITY, AvatarQuaternion.slerp(AvatarQuaternion.IDENTITY, direct, 0f))
        assertQuatEquals(direct, AvatarQuaternion.slerp(AvatarQuaternion.IDENTITY, direct, 1f), 1e-5f)
    }

    @Test
    fun samplePeerPose_clampsBeforeFirstSample() {
        val engine = sync()
        val first = packet(
            sequenceNum = 1,
            timestampMs = 5_000L,
            headPosition = AvatarVec3(1f, 2f, 3f),
            headRotation = rotY(90f),
        )
        assertTrue(engine.receivePacket(first, "192.168.1.2", nowMs = 5_000L))

        val pose = engine.samplePeerPose("peer-1", 4_000L)
        assertNotNull(pose)
        assertFalse(pose!!.deadReckoned)
        assertVecEquals(AvatarVec3(1f, 2f, 3f), pose.headPosition)
        assertQuatEquals(rotY(90f), pose.headRotation)
        assertEquals(1L, engine.stats.clampedSamples)
    }

    @Test
    fun samplePeerPose_unknownPeerReturnsNull() {
        val engine = sync()
        assertNull(engine.samplePeerPose("ghost", 1_000L))
        assertTrue(engine.sampleAllPeers(1_000L).isEmpty())
    }

    // ── Dead reckoning ───────────────────────────────────────────────────

    @Test
    fun samplePeerPose_deadReckonsPastLastSampleUsingRecentVelocity() {
        val engine = sync(maxExtrapolationSpeed = 100f)
        val a = packet(
            sequenceNum = 1,
            timestampMs = 1_000L,
            headPosition = AvatarVec3(0f, 1.6f, 0f),
            headRotation = AvatarQuaternion.IDENTITY,
            leftHandPosition = AvatarVec3(0f, 0f, 0f),
            rightHandPosition = AvatarVec3(0f, 0f, 0f),
        )
        val b = packet(
            sequenceNum = 2,
            timestampMs = 1_016L,
            headPosition = AvatarVec3(0.16f, 1.6f, 0f),
            headRotation = rotY(90f),
            leftHandPosition = AvatarVec3(0f, 0.16f, 0f),
            rightHandPosition = AvatarVec3(0f, 0f, 0.16f),
        )
        assertTrue(engine.receivePacket(a, "192.168.1.2", nowMs = 1_000L))
        assertTrue(engine.receivePacket(b, "192.168.1.2", nowMs = 1_016L))

        // 16 ms after the newest sample: one more inter-sample displacement.
        val pose = engine.samplePeerPose("peer-1", 1_032L)!!
        assertTrue(pose.deadReckoned)
        assertVecEquals(AvatarVec3(0.32f, 1.6f, 0f), pose.headPosition)
        assertVecEquals(AvatarVec3(0f, 0.32f, 0f), pose.leftHandPosition)
        assertVecEquals(AvatarVec3(0f, 0f, 0.32f), pose.rightHandPosition)
        assertQuatEquals(AvatarQuaternion(0f, 1f, 0f, 0f), pose.headRotation)
        assertEquals(2, pose.sequenceNum)
        assertEquals(1_032L, pose.timestampMs)
        assertEquals(1L, engine.stats.deadReckonedSamples)
    }

    @Test
    fun samplePeerPose_deadReckoningCapsExtrapolationTime() {
        val engine = sync(
            staleTimeoutMs = 60_000L,
            maxExtrapolationMs = 200L,
            maxExtrapolationSpeed = 100f,
        )
        assertTrue(
            engine.receivePacket(
                packet(sequenceNum = 1, timestampMs = 1_000L, headPosition = AvatarVec3(0f, 0f, 0f)),
                "192.168.1.2",
                1_000L,
            ),
        )
        assertTrue(
            engine.receivePacket(
                packet(sequenceNum = 2, timestampMs = 1_016L, headPosition = AvatarVec3(0.016f, 0f, 0f)),
                "192.168.1.2",
                1_016L,
            ),
        )

        val farFuture = engine.samplePeerPose("peer-1", 10_000L)!!
        assertTrue(farFuture.deadReckoned)
        // Velocity 1 m/s * 0.2 s cap = 0.2 m past the latest sample (0.016).
        assertEquals(0.216f, farFuture.headPosition.x, 1e-4f)
        assertEquals(1_016L + 200L, farFuture.timestampMs)

        val nearFuture = engine.samplePeerPose("peer-1", 1_116L)!!
        assertEquals(0.116f, nearFuture.headPosition.x, 1e-4f)
    }

    @Test
    fun samplePeerPose_deadReckoningCapsVelocityToPreventTeleporting() {
        val engine = sync(maxExtrapolationMs = 200L, maxExtrapolationSpeed = 25f)
        assertTrue(
            engine.receivePacket(
                packet(sequenceNum = 1, timestampMs = 1_000L, headPosition = AvatarVec3(0f, 0f, 0f)),
                "192.168.1.2",
                1_000L,
            ),
        )
        assertTrue(
            engine.receivePacket(
                packet(sequenceNum = 2, timestampMs = 1_016L, headPosition = AvatarVec3(100f, 0f, 0f)),
                "192.168.1.2",
                1_016L,
            ),
        )

        val pose = engine.samplePeerPose("peer-1", 1_216L)!!
        assertTrue(pose.deadReckoned)
        // Max displacement over 200 ms at 25 m/s = 5 m from the last sample.
        assertEquals(105f, pose.headPosition.x, 1e-3f)
        val displacement = pose.headPosition - AvatarVec3(100f, 0f, 0f)
        assertEquals(5f, displacement.length(), 1e-3f)
    }

    @Test
    fun samplePeerPose_withSingleSampleHoldsPoseInsteadOfExtrapolating() {
        val engine = sync()
        assertTrue(
            engine.receivePacket(
                packet(sequenceNum = 1, timestampMs = 1_000L, headPosition = AvatarVec3(1f, 2f, 3f)),
                "192.168.1.2",
                1_000L,
            ),
        )
        val pose = engine.samplePeerPose("peer-1", 1_050L)!!
        assertFalse(pose.deadReckoned)
        assertVecEquals(AvatarVec3(1f, 2f, 3f), pose.headPosition)
        assertEquals(1L, engine.stats.clampedSamples)
    }

    // ── Stale eviction & lifecycle ───────────────────────────────────────

    @Test
    fun stalePeer_isAutoEvictedAtTimeoutBoundary() {
        val engine = sync(staleTimeoutMs = 1_000L)
        assertTrue(engine.receivePacket(packet(sequenceNum = 1, timestampMs = 1_000L), "192.168.1.2", 1_000L))

        // Just before timeout the peer is still alive.
        assertNotNull(engine.samplePeerPose("peer-1", 1_999L))
        assertEquals(1, engine.peerCount)

        // At the exact stale timeout it is evicted during sampling.
        assertNull(engine.samplePeerPose("peer-1", 2_000L))
        assertEquals(0, engine.peerCount)
        assertEquals(1L, engine.stats.evictedStalePeers)
        assertNull(engine.peerSnapshot("peer-1"))
        assertNull(engine.samplePeerPose("peer-1", 2_001L))
    }

    @Test
    fun freshPacket_refreshesStaleTimer() {
        val engine = sync(staleTimeoutMs = 1_000L)
        assertTrue(engine.receivePacket(packet(sequenceNum = 1, timestampMs = 1_000L), "192.168.1.2", 1_000L))
        assertTrue(
            engine.receivePacket(
                packet(sequenceNum = 2, timestampMs = 1_600L),
                "192.168.1.2",
                nowMs = 1_600L,
            ),
        )
        assertNotNull(engine.samplePeerPose("peer-1", 2_599L))
        assertNull(engine.samplePeerPose("peer-1", 2_600L))
        assertEquals(1L, engine.stats.evictedStalePeers)
    }

    @Test
    fun pruneStalePeers_returnsEvictedCountAndUpdatesStats() {
        val engine = sync(staleTimeoutMs = 1_000L)
        assertTrue(engine.receivePacket(packet(peerId = "peer-1"), "192.168.1.2", 1_000L))
        assertTrue(engine.receivePacket(packet(peerId = "peer-2"), "192.168.1.3", 1_500L))
        assertTrue(engine.receivePacket(packet(peerId = "peer-3"), "192.168.1.4", 1_900L))

        assertEquals(0, engine.pruneStalePeers(1_500L))
        assertEquals(1, engine.pruneStalePeers(2_000L))
        assertEquals(2, engine.peerCount)
        assertNull(engine.peerSnapshot("peer-1"))
        assertNotNull(engine.peerSnapshot("peer-2"))
        assertNotNull(engine.peerSnapshot("peer-3"))
        assertEquals(1L, engine.stats.evictedStalePeers)
        assertEquals(0, engine.pruneStalePeers(2_100L))
    }

    @Test
    fun removePeerAndClear_updatePeerSetAndStats() {
        val engine = sync()
        assertTrue(engine.receivePacket(packet(peerId = "peer-1"), "192.168.1.2", 1_000L))
        assertTrue(engine.receivePacket(packet(peerId = "peer-2"), "192.168.1.3", 1_000L))

        assertTrue(engine.removePeer("peer-1"))
        assertFalse(engine.removePeer("peer-1"))
        assertEquals(1, engine.peerCount)
        assertNull(engine.peerSnapshot("peer-1"))

        assertEquals(1, engine.clear())
        assertEquals(0, engine.peerCount)
        assertEquals(0, engine.clear())
        assertEquals(0, engine.stats.peerCount)
    }

    @Test
    fun sampleAllPeers_returnsInterpolatedPosesSortedByPeerId() {
        val engine = sync()
        for ((index, id) in listOf("peer-c", "peer-a", "peer-b").withIndex()) {
            assertTrue(
                engine.receivePacket(
                    packet(
                        peerId = id,
                        sequenceNum = 1,
                        timestampMs = 1_000L,
                        headPosition = AvatarVec3(index.toFloat(), 0f, 0f),
                    ),
                    "192.168.1.${10 + index}",
                    1_000L,
                ),
            )
            assertTrue(
                engine.receivePacket(
                    packet(
                        peerId = id,
                        sequenceNum = 2,
                        timestampMs = 1_100L,
                        headPosition = AvatarVec3(index + 1f, 0f, 0f),
                    ),
                    "192.168.1.${10 + index}",
                    1_100L,
                ),
            )
        }
        val poses = engine.sampleAllPeers(1_050L)
        assertEquals(listOf("peer-a", "peer-b", "peer-c"), poses.map { it.peerId })
        // peer-a started at index 1 -> head x interpolates 1.5
        assertEquals(1.5f, poses[0].headPosition.x, 1e-4f)
        assertEquals(2.5f, poses[1].headPosition.x, 1e-4f)
        assertEquals(0.5f, poses[2].headPosition.x, 1e-4f)
    }

    @Test
    fun peerSnapshot_tracksLatestPacketAddressAndCapsSampleHistory() {
        val engine = sync(sampleHistorySize = 3)
        for (i in 1..5) {
            assertTrue(
                engine.receivePacket(
                    packet(
                        peerId = "peer-1",
                        sequenceNum = i,
                        timestampMs = 1_000L + i * 16L,
                    ),
                    "192.168.1.$i",
                    nowMs = 1_000L + i * 16L,
                ),
            )
        }
        val snap = engine.peerSnapshot("peer-1")!!
        assertEquals("192.168.1.5", snap.ipAddress)
        assertEquals(5, snap.lastSequenceNum)
        assertEquals(1_080L, snap.lastTimestampMs)
        assertEquals(3, snap.bufferedSamples)
        assertEquals(listOf("peer-1"), engine.peersSnapshot().map { it.peerId })
    }

    @Test
    fun ingestAliasBehavesLikeReceivePacket() {
        val engine = sync()
        val p = packet()
        assertTrue(engine.ingestPacket(p, "10.0.0.8", 1_000L))
        val encoded = LanSpatialAvatarSync.encodePacket(packet(sequenceNum = 2, timestampMs = 1_016L))
        assertNotNull(engine.ingestEncoded(encoded, "10.0.0.8", 1_016L))
        assertEquals(2L, engine.stats.acceptedPackets)
        assertEquals(1, engine.peerCount)
    }

    // ── Local publishing & stats ─────────────────────────────────────────

    @Test
    fun nextLocalPacket_incrementsSequenceUsesClockAndValidatesPose() {
        val clock = MutableClock(10_000L)
        val engine = sync(localPeerId = "aura-1", clock = clock)
        val first = engine.nextLocalPacket(
            headPosition = AvatarVec3(0f, 1.6f, 0f),
            headRotation = rotY(15f),
            speaking = true,
            mode = AvatarSyncMode.HOLOGRAM,
        )
        assertEquals("aura-1", first.peerId)
        assertEquals(1, first.sequenceNum)
        assertEquals(10_000L, first.timestampMs)
        assertTrue(first.speaking)
        assertEquals(AvatarSyncMode.HOLOGRAM, first.mode)

        clock.advance(16L)
        val second = engine.nextLocalPacket(
            headPosition = AvatarVec3(0.1f, 1.6f, 0f),
            headRotation = rotY(16f),
            timestampMs = 10_016L,
        )
        assertEquals(2, second.sequenceNum)
        assertEquals(2L, engine.currentLocalSequenceNum)
        assertEquals(2L, engine.stats.localSequenceNum)

        val before = engine.stats.localSequenceNum
        assertThrows(AvatarPacketFormatException::class.java) {
            engine.nextLocalPacket(
                headPosition = AvatarVec3(Float.NaN, 0f, 0f),
                headRotation = AvatarQuaternion.IDENTITY,
            )
        }
        assertEquals(before, engine.stats.localSequenceNum)
    }

    @Test
    fun encodeOutgoing_countsPacketsAndRoundTripsThroughReceiver() {
        val sender = sync(localPeerId = "aura-1")
        val receiver = sync(localPeerId = "phone-1")
        val local = sender.nextLocalPacket(
            headPosition = AvatarVec3(1f, 1.5f, -2f),
            headRotation = rotY(20f),
            leftPinch = 0.6f,
            rightPinch = 0.1f,
            muted = true,
            mode = AvatarSyncMode.AUDIO_ONLY,
        )
        val bytes = sender.encodeOutgoing(local)
        assertEquals(1L, sender.stats.encodedPackets)
        assertEquals(92, bytes.size)
        assertEquals(local, sender.decodePacket(bytes))

        val received = receiver.receiveEncoded(bytes, "192.168.1.40", nowMs = 1_000L)
        assertNotNull(received)
        val pose = receiver.samplePeerPose("aura-1", 1_000L)!!
        assertVecEquals(AvatarVec3(1f, 1.5f, -2f), pose.headPosition)
        assertEquals(0.6f, pose.leftPinch, 1e-4f)
        assertEquals(0.1f, pose.rightPinch, 1e-4f)
        assertTrue(pose.muted)
        assertFalse(pose.speaking)
        assertEquals(AvatarSyncMode.AUDIO_ONLY, pose.mode)
        assertEquals(1, pose.sequenceNum)
    }

    @Test
    fun avatarSyncStats_serializesRoundTripAndReportsConfiguration() {
        val engine = sync(
            maxPeers = 4,
            staleTimeoutMs = 500L,
            targetHz = 60,
        )
        assertTrue(engine.receivePacket(packet(peerId = "peer-1"), "192.168.1.2", 1_000L))
        assertFalse(engine.receivePacket(packet(peerId = "peer-1", sequenceNum = 1, timestampMs = 1_016L), "192.168.1.2", 1_016L))
        engine.samplePeerPose("peer-1", 1_020L)

        val stats = engine.stats
        assertEquals(1, stats.peerCount)
        assertEquals(4, stats.maxPeers)
        assertEquals(1L, stats.acceptedPackets)
        assertEquals(1L, stats.rejectedPackets)
        assertEquals(1L, stats.staleSequenceDrops)
        assertEquals(92, stats.packetSizeBytes)
        assertEquals(60, stats.targetHz)

        val json = statsJson.encodeToString(stats)
        val decoded = statsJson.decodeFromString<AvatarSyncStats>(json)
        assertEquals(stats, decoded)
        assertTrue(json.contains("\"packetSizeBytes\":92"))
        assertTrue(json.contains("\"acceptedPackets\":1"))
        assertTrue(json.contains("\"staleSequenceDrops\":1"))
    }

    // ── Constructor validation & helper math ─────────────────────────────

    @Test
    fun constructor_rejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "x".repeat(17))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", maxPeers = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", maxPeers = 9)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", staleTimeoutMs = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", maxExtrapolationMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", sampleHistorySize = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", sampleHistorySize = 9)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", maxExtrapolationSpeed = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", maxExtrapolationSpeed = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", targetHz = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanSpatialAvatarSync(localPeerId = "aura-1", targetHz = 241)
        }
    }

    @Test
    fun quaternionHelpers_normalizeAndHandleDegenerateInputs() {
        val scaled = AvatarQuaternion(0f, 0f, 0f, 2f)
        assertQuatEquals(AvatarQuaternion.IDENTITY, scaled.normalizedOrNull()!!)
        assertNull(AvatarQuaternion(0f, 0f, 0f, 0f).normalizedOrNull())
        assertNull(AvatarQuaternion(Float.NaN, 0f, 0f, 1f).normalizedOrNull())

        val q90 = rotY(90f)
        assertQuatEquals(q90, AvatarQuaternion.slerp(AvatarQuaternion.IDENTITY, q90, 1f))
        assertQuatEquals(AvatarQuaternion.IDENTITY, AvatarQuaternion.slerp(AvatarQuaternion.IDENTITY, q90, 0f))
        val halfway = AvatarQuaternion.slerp(AvatarQuaternion.IDENTITY, q90, 0.5f)
        assertEquals(1f, halfway.norm(), 1e-4f)
        assertQuatEquals(rotY(45f), halfway)

        val invalid = AvatarQuaternion(Float.NaN, 0f, 0f, 0f)
        assertQuatEquals(rotY(45f), AvatarQuaternion.slerp(invalid, q90, 0.5f))

        val v = AvatarVec3(3f, 4f, 0f)
        assertEquals(5f, v.length(), 1e-5f)
        assertVecEquals(AvatarVec3(0.6f, 0.8f, 0f), v.normalizedOrNull()!!)
        assertNull(AvatarVec3(0f, 0f, 0f).normalizedOrNull())
        assertFalse(AvatarVec3(Float.NaN, 0f, 0f).isFinite())
        assertVecEquals(AvatarVec3(5f, 10f, 15f), AvatarVec3.lerp(AvatarVec3.ZERO, AvatarVec3(10f, 20f, 30f), 0.5f))
    }

    @Test
    fun validationErrorOrNull_acceptsValidAndRejectsInvalidPackets() {
        assertNull(LanSpatialAvatarSync.validationErrorOrNull(packet()))
        assertNotNull(LanSpatialAvatarSync.validationErrorOrNull(packet(headRotation = AvatarQuaternion(0f, 0f, 0f, 0f))))
        assertNotNull(LanSpatialAvatarSync.validationErrorOrNull(packet(peerId = "")))
        assertEquals(packet(), LanSpatialAvatarSync.validatePacket(packet()))
    }
}
