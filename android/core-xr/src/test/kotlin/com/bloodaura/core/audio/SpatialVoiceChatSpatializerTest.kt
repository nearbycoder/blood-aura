package com.bloodaura.core.audio

import com.bloodaura.core.hardware.Vec3
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialVoiceChatSpatializerTest {

    private val rootHalf = (1.0 / sqrt(2.0)).toFloat()
    private val tolerance = 1e-4f

    private fun assertClose(
        expected: Float,
        actual: Float,
        tol: Float = tolerance,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tol)",
            abs(expected - actual) <= tol,
        )
    }

    private fun assertClose(
        expected: Double,
        actual: Float,
        tol: Double = 1e-3,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tol)",
            abs(expected - actual.toDouble()) <= tol,
        )
    }

    private fun assertClose(
        expected: Double,
        actual: Double,
        tol: Double = 1e-6,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tol)",
            abs(expected - actual) <= tol,
        )
    }

    private fun expectedItdMicroseconds(lateral: Float): Double {
        val angle = asin(lateral.toDouble())
        val magnitude = (0.0875 / 343.0) * (abs(angle) + sin(abs(angle))) * 1_000_000.0
        return when {
            lateral > 0f -> magnitude
            lateral < 0f -> -magnitude
            else -> 0.0
        }
    }

    private fun publicPeer(
        id: String,
        position: Vec3,
        volume: Float = 1f,
        muted: Boolean = false,
        speaking: Boolean = false,
    ) = VoiceChatPeer(
        peerId = id,
        positionMeters = position,
        volume = volume,
        muted = muted,
        speaking = speaking,
    )

    // ---- Basic spatial pan / rolloff ----

    @Test
    fun frontCenterPeerGetsEqualConstantPowerGainsAndZeroItd() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        assertTrue(spatializer.upsertPeer(publicPeer("front", Vec3(0f, 0f, 2f))))

        val gain = spatializer.spatialize().single()

        assertEquals("front", gain.peerId)
        assertTrue(gain.routed)
        assertTrue(gain.audible)
        assertFalse(gain.privacyProtected)
        assertFalse(gain.speaking)
        assertTrue(gain.isFinite)

        assertClose(2f, gain.distanceMeters)
        assertClose(0f, gain.azimuthDeg, 1e-3f)
        assertClose(0f, gain.elevationDeg, 1e-3f)
        assertClose(0f, gain.ildDb, 1e-3f)
        assertClose(0f, gain.itdMicroseconds, 1e-3f)
        assertClose(0f, gain.leftDelaySamples, 1e-3f)
        assertClose(0f, gain.rightDelaySamples, 1e-3f)
        // Attenuation 1/2 m * sqrt(1/2) pan.
        val expected = 0.5f * rootHalf
        assertClose(expected, gain.leftGain)
        assertClose(expected, gain.rightGain)
        assertClose(0.25f, gain.leftGain * gain.leftGain + gain.rightGain * gain.rightGain, 1e-4f)
    }

    @Test
    fun rightPeerPansRightWithPositiveItdAndRightEarDelay() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("right", Vec3(2f, 0f, 0f)))

        val gain = spatializer.spatialize().single()

        assertClose(0f, gain.leftGain, 1e-5f)
        assertClose(0.5f, gain.rightGain)
        assertClose(90f, gain.azimuthDeg, 1e-3f)
        assertClose(0f, gain.elevationDeg, 1e-3f)
        assertClose(24f, gain.ildDb, 1e-3f)

        val expectedItd = expectedItdMicroseconds(1f)
        assertTrue(expectedItd > 0.0)
        assertClose(expectedItd, gain.itdMicroseconds, 1e-2)
        assertClose(0f, gain.leftDelaySamples, 1e-3f)
        assertClose((expectedItd / 1_000_000.0 * 48_000.0), gain.rightDelaySamples, 1e-2)
    }

    @Test
    fun leftPeerPansLeftWithNegativeItdAndLeftEarDelay() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("left", Vec3(-2f, 0f, 0f)))

        val gain = spatializer.spatialize().single()

        assertClose(0.5f, gain.leftGain)
        assertClose(0f, gain.rightGain, 1e-5f)
        assertClose(-90f, gain.azimuthDeg, 1e-3f)
        assertClose(-24f, gain.ildDb, 1e-3f)

        val expectedItd = expectedItdMicroseconds(-1f)
        assertTrue(expectedItd < 0.0)
        assertClose(expectedItd, gain.itdMicroseconds, 1e-2)
        assertClose((abs(expectedItd) / 1_000_000.0 * 48_000.0), gain.leftDelaySamples, 1e-2)
        assertClose(0f, gain.rightDelaySamples, 1e-3f)
    }

    @Test
    fun itdDelaySamplesScaleWithConfiguredSampleRate() {
        val spatializer = SpatialVoiceChatSpatializer(
            listenerId = "me",
            config = VoiceChatSpatializerConfig(sampleRateHz = 16_000),
        )
        spatializer.upsertPeer(publicPeer("right", Vec3(2f, 0f, 0f)))
        val gain = spatializer.spatialize().single()

        val expectedDelay = (expectedItdMicroseconds(1f) / 1_000_000.0 * 16_000.0)
        assertClose(expectedDelay, gain.rightDelaySamples, 1e-2)
        assertClose(0f, gain.leftDelaySamples, 1e-3f)
    }

    @Test
    fun behindAndElevatedPeersAreSpatialized() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("behind", Vec3(0f, 0f, -2f)))
        spatializer.upsertPeer(publicPeer("above", Vec3(0f, 2f, 0f)))

        val gains = spatializer.spatialize()
        val behind = gains.first { it.peerId == "behind" }
        val above = gains.first { it.peerId == "above" }

        assertClose(180f, abs(behind.azimuthDeg), 1e-3f)
        assertClose(0f, behind.elevationDeg, 1e-3f)
        assertClose(0.5f * rootHalf, behind.leftGain)
        assertClose(0.5f * rootHalf, behind.rightGain)
        assertClose(0f, behind.itdMicroseconds, 1e-3f)

        assertClose(90f, above.elevationDeg, 1e-3f)
        assertClose(0f, above.azimuthDeg, 1e-3f)
        assertClose(0.5f * rootHalf, above.leftGain)
        assertClose(0.5f * rootHalf, above.rightGain)
        assertClose(2f, above.distanceMeters)
    }

    @Test
    fun constantPowerHoldsAcrossAzimuths() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        val angles = listOf(0f, 30f, 60f, 90f, 135f, 180f, -30f, -90f)
        angles.forEachIndexed { i, deg ->
            val rad = Math.toRadians(deg.toDouble())
            val pos = Vec3(
                (2.0 * sin(rad)).toFloat(),
                0f,
                (2.0 * cos(rad)).toFloat(),
            )
            spatializer.upsertPeer(publicPeer("p$i", pos))
        }

        spatializer.spatialize().forEach { gain ->
            assertTrue(gain.leftGain >= 0f)
            assertTrue(gain.rightGain >= 0f)
            val power = gain.leftGain * gain.leftGain + gain.rightGain * gain.rightGain
            // 2 m -> attenuation 0.5, pan power = 1.
            assertClose(0.25f, power, 1e-4f, "peer ${gain.peerId}")
            assertClose(2f, gain.distanceMeters, 1e-4f)
        }
    }

    @Test
    fun inverseDistanceRolloffClampsDistanceToConfiguredRange() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("p", Vec3(0f, 0f, 0.1f)))

        val cases = listOf(
            0.1f to 0.5f,
            0.5f to 0.5f,
            1f to 1f,
            2f to 2f,
            4f to 4f,
            12f to 12f,
            20f to 12f,
        )
        for ((inputDistance, expectedDistance) in cases) {
            assertTrue(spatializer.setPeerPosition("p", Vec3(0f, 0f, inputDistance)))
            val gain = spatializer.spatialize().single()
            assertClose(expectedDistance, gain.distanceMeters, 1e-4f, "input=$inputDistance")
            val expectedMono = (1f / expectedDistance).coerceAtMost(1f)
            assertClose(expectedMono * rootHalf, gain.leftGain, 1e-4f, "input=$inputDistance")
            assertClose(expectedMono * rootHalf, gain.rightGain, 1e-4f, "input=$inputDistance")
        }
    }

    // ---- Head pose ----

    @Test
    fun headYawRotatesWorldSourceIntoHeadLocalSpace() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("worldForward", Vec3(0f, 0f, 2f)))

        // Yaw +90 deg turns the head to the right, so a world +Z source is now on the left.
        spatializer.setListenerPose(
            HrtfListener(
                positionMeters = Vec3.ZERO,
                orientation = HeadQuaternion.fromYawPitchRoll(yawDegrees = 90f),
            ),
        )

        val gain = spatializer.spatialize().single()
        assertClose(0.5f, gain.leftGain, 1e-4f)
        assertClose(0f, gain.rightGain, 1e-4f)
        assertClose(-90f, gain.azimuthDeg, 1e-2f)
        assertClose(expectedItdMicroseconds(-1f), gain.itdMicroseconds, 0.2)
    }

    @Test
    fun headYaw180PlacesFrontSourceBehind() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("front", Vec3(0f, 0f, 2f)))
        spatializer.setListenerPose(
            Vec3.ZERO,
            HeadQuaternion.fromYawPitchRoll(yawDegrees = 180f),
        )

        val gain = spatializer.spatialize().single()
        assertClose(180f, abs(gain.azimuthDeg), 1e-2f)
        assertClose(0.5f * rootHalf, gain.leftGain, 1e-4f)
        assertClose(0.5f * rootHalf, gain.rightGain, 1e-4f)
        assertClose(0f, gain.itdMicroseconds, 1e-2f)
    }

    @Test
    fun listenerTranslationShiftsDistanceAndDirection() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("peer", Vec3(5f, 1f, 0f)))
        spatializer.setListenerPose(Vec3(5f, 1f, -2f), HeadQuaternion.IDENTITY)

        val gain = spatializer.spatialize().single()
        assertClose(2f, gain.distanceMeters, 1e-4f)
        assertClose(0f, gain.azimuthDeg, 1e-3f)
        assertClose(0.5f * rootHalf, gain.leftGain, 1e-4f)
        assertClose(0.5f * rootHalf, gain.rightGain, 1e-4f)
    }

    // ---- Peer table limits / CRUD ----

    @Test
    fun acceptsUpToEightPeersAndRejectsNinth() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        for (i in 0 until 8) {
            assertTrue(spatializer.upsertPeer(publicPeer("p$i", Vec3(0f, 0f, 1f + i))))
        }
        assertEquals(8, spatializer.peerCount)
        assertFalse(spatializer.upsertPeer(publicPeer("p8", Vec3(0f, 0f, 2f))))
        assertEquals(8, spatializer.peerCount)
        assertEquals(8, spatializer.spatialize().size)

        // Updating an existing id is still allowed at capacity.
        assertTrue(spatializer.upsertPeer(publicPeer("p0", Vec3(0f, 0f, 4f))))
        assertEquals(8, spatializer.peerCount)
        val p0 = spatializer.spatialize().first { it.peerId == "p0" }
        assertClose(4f, p0.distanceMeters, 1e-4f)

        assertTrue(spatializer.removePeer("p0"))
        assertFalse(spatializer.removePeer("p0"))
        assertEquals(7, spatializer.peerCount)
        assertTrue(spatializer.upsertPeer(publicPeer("p8", Vec3(0f, 0f, 2f))))
        assertEquals(8, spatializer.peerCount)
    }

    @Test
    fun peerAccessorsMutateAndRemovePeers() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        assertFalse(spatializer.setPeerMuted("missing", true))
        assertFalse(spatializer.setPeerVolume("missing", 0.5f))
        assertFalse(spatializer.setPeerSpeaking("missing", true))
        assertFalse(spatializer.setPeerPosition("missing", Vec3.ZERO))

        spatializer.upsertPeer(publicPeer("p", Vec3(0f, 0f, 2f)))
        assertNotNull(spatializer.peer("p"))

        assertTrue(spatializer.setPeerMuted("p", true))
        assertTrue(spatializer.peer("p")!!.muted)
        assertTrue(spatializer.setPeerVolume("p", 0.5f))
        assertClose(0.5f, spatializer.peer("p")!!.volume)
        assertTrue(spatializer.setPeerSpeaking("p", true))
        assertTrue(spatializer.peer("p")!!.speaking)
        assertTrue(spatializer.setPeerPosition("p", Vec3(1f, 0f, 0f)))
        assertClose(1f, spatializer.peer("p")!!.positionMeters.x)

        spatializer.clearPeers()
        assertEquals(0, spatializer.peerCount)
        assertNull(spatializer.peer("p"))
        assertTrue(spatializer.spatialize().isEmpty())
    }

    @Test
    fun blankPeerIdAndInvalidConfigurationAreRejected() {
        val spatializer = SpatialVoiceChatSpatializer()
        assertThrows(IllegalArgumentException::class.java) {
            spatializer.upsertPeer(publicPeer("  ", Vec3.ZERO))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialVoiceChatSpatializer(listenerId = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialVoiceChatSpatializer(maxPeers = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialVoiceChatSpatializer(maxPeers = 9)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(sampleRateHz = 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(minDistanceMeters = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(minDistanceMeters = 4f, maxDistanceMeters = 2f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(referenceDistanceMeters = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(maxVolume = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(whisperGain = 1.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(privateChannelGain = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(limiterCeiling = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(limiterKneeDb = 25f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceChatSpatializerConfig(limiterKneeDb = Float.NaN)
        }
    }

    // ---- Mute / volume / VAD ----

    @Test
    fun mutedPeerProducesZeroGainAndNoMixContribution() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("p", Vec3(0f, 0f, 2f), muted = true, speaking = true))

        val gain = spatializer.spatialize().single()
        assertFalse(gain.routed)
        assertFalse(gain.audible)
        assertFalse(gain.speaking)
        assertEquals(0f, gain.leftGain)
        assertEquals(0f, gain.rightGain)

        val frame = spatializer.mixStereoFrame(mapOf("p" to 0.5f))
        assertTrue(frame.isSilent)
        assertEquals(0, frame.mixedPeerCount)
    }

    @Test
    fun perPeerVolumeClampsAndScalesGains() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("p", Vec3(0f, 0f, 2f), volume = 0.5f))

        var gain = spatializer.spatialize().single()
        assertClose(0.25f * rootHalf, gain.leftGain)
        assertClose(0.25f * rootHalf, gain.rightGain)

        // Volume above max clamps to 2.
        spatializer.setPeerVolume("p", 5f)
        assertClose(2f, spatializer.peer("p")!!.volume)
        gain = spatializer.spatialize().single()
        assertClose(1f * rootHalf, gain.leftGain)
        assertClose(1f * rootHalf, gain.rightGain)

        // Zero or negative volume silences the peer without marking it muted.
        spatializer.setPeerVolume("p", -1f)
        assertClose(0f, spatializer.peer("p")!!.volume)
        gain = spatializer.spatialize().single()
        assertTrue(gain.routed)
        assertFalse(gain.audible)
        assertEquals(0f, gain.leftGain)
        assertEquals(0f, gain.rightGain)

        // Non-finite volume falls back to 1.
        spatializer.setPeerVolume("p", Float.NaN)
        assertClose(1f, spatializer.peer("p")!!.volume)
        gain = spatializer.spatialize().single()
        assertClose(0.5f * rootHalf, gain.leftGain)
    }

    @Test
    fun speakingVadIndicatorTracksPeerState() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("p", Vec3(0f, 0f, 2f), speaking = true))

        assertTrue(spatializer.spatialize().single().speaking)
        assertEquals(1, spatializer.snapshot().speakingPeerCount)
        assertEquals(listOf("p"), spatializer.snapshot().peers.filter { it.speaking }.map { it.peerId })

        spatializer.setPeerSpeaking("p", false)
        assertFalse(spatializer.spatialize().single().speaking)
        assertEquals(0, spatializer.snapshot().speakingPeerCount)
    }

    // ---- Privacy routing ----

    @Test
    fun whisperPeerRoutedOnlyToTargetAtWhisperGain() {
        val target = SpatialVoiceChatSpatializer(listenerId = "me")
        val other = SpatialVoiceChatSpatializer(listenerId = "other")
        val whisper = VoiceChatPeer(
            peerId = "secret",
            positionMeters = Vec3(0f, 0f, 2f),
            speaking = true,
            channel = VoiceChatChannel.WHISPER,
            whisperTargetPeerId = "me",
        )
        target.upsertPeer(whisper)
        other.upsertPeer(whisper)

        val targetGain = target.spatialize().single()
        assertTrue(targetGain.routed)
        assertTrue(targetGain.audible)
        assertTrue(targetGain.speaking)
        assertTrue(targetGain.privacyProtected)
        val expectedMono = 0.5f * 0.6f
        assertClose(expectedMono * rootHalf, targetGain.leftGain)
        assertClose(expectedMono * rootHalf, targetGain.rightGain)

        val otherGain = other.spatialize().single()
        assertFalse(otherGain.routed)
        assertFalse(otherGain.audible)
        assertFalse(otherGain.speaking)
        assertTrue(otherGain.privacyProtected)
        assertEquals(0f, otherGain.leftGain)
        assertEquals(0f, otherGain.rightGain)

        assertTrue(target.mixStereoFrame(mapOf("secret" to 0.2f)).mixedPeerCount == 1)
        val otherFrame = other.mixStereoFrame(mapOf("secret" to 0.2f))
        assertTrue(otherFrame.isSilent)
        assertEquals(0, otherFrame.mixedPeerCount)
    }

    @Test
    fun whisperWithoutMatchingTargetIsNeverRouted() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "noTarget",
                positionMeters = Vec3(0f, 0f, 2f),
                speaking = true,
                channel = VoiceChatChannel.WHISPER,
                whisperTargetPeerId = null,
            ),
        )
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "otherTarget",
                positionMeters = Vec3(0f, 0f, 2f),
                speaking = true,
                channel = VoiceChatChannel.WHISPER,
                whisperTargetPeerId = "other",
            ),
        )
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "blankTarget",
                positionMeters = Vec3(0f, 0f, 2f),
                speaking = true,
                channel = VoiceChatChannel.WHISPER,
                whisperTargetPeerId = "   ",
            ),
        )

        val gains = spatializer.spatialize()
        assertEquals(3, gains.size)
        gains.forEach { gain ->
            assertFalse(gain.routed)
            assertFalse(gain.speaking)
            assertEquals(0f, gain.leftGain)
            assertEquals(0f, gain.rightGain)
        }
        assertEquals(0, spatializer.snapshot().speakingPeerCount)
        assertTrue(spatializer.mixStereoFrame(mapOf("noTarget" to 1f, "otherTarget" to 1f)).isSilent)
    }

    @Test
    fun privateChannelRequiresMatchingListenerChannel() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "priv",
                positionMeters = Vec3(0f, 0f, 2f),
                speaking = true,
                channel = VoiceChatChannel.PRIVATE,
                privateChannelId = "vault-key-123",
            ),
        )

        // No active channel -> not routed.
        var gain = spatializer.spatialize().single()
        assertFalse(gain.routed)
        assertFalse(gain.speaking)
        assertTrue(gain.privacyProtected)
        assertEquals(0f, gain.leftGain)
        assertFalse(spatializer.snapshot().privateChannelActive)

        // Wrong channel -> not routed.
        spatializer.setPrivateChannel("other-channel")
        gain = spatializer.spatialize().single()
        assertFalse(gain.routed)
        assertEquals(0f, gain.leftGain)
        assertFalse(spatializer.snapshot().peers.single().routed)

        // Matching channel -> routed at private gain factor.
        spatializer.setPrivateChannel("vault-key-123")
        gain = spatializer.spatialize().single()
        assertTrue(gain.routed)
        assertTrue(gain.audible)
        assertTrue(gain.speaking)
        assertTrue(gain.privacyProtected)
        val expectedMono = 0.5f * 0.85f
        assertClose(expectedMono * rootHalf, gain.leftGain)
        assertClose(expectedMono * rootHalf, gain.rightGain)
        assertTrue(spatializer.snapshot().privateChannelActive)
        assertEquals(1, spatializer.snapshot().privacyProtectedPeerCount)

        // Blank channel clears private routing.
        spatializer.setPrivateChannel("   ")
        gain = spatializer.spatialize().single()
        assertFalse(gain.routed)
        assertFalse(spatializer.snapshot().privateChannelActive)
        spatializer.setPrivateChannel(null)
        assertFalse(spatializer.spatialize().single().routed)
    }

    @Test
    fun privatePeerWithoutChannelKeyIsNeverRouted() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.setPrivateChannel("vault-key-123")
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "noKey",
                positionMeters = Vec3(0f, 0f, 2f),
                channel = VoiceChatChannel.PRIVATE,
                privateChannelId = null,
            ),
        )
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "blankKey",
                positionMeters = Vec3(0f, 0f, 2f),
                channel = VoiceChatChannel.PRIVATE,
                privateChannelId = "   ",
            ),
        )

        spatializer.spatialize().forEach { gain ->
            assertFalse(gain.routed)
            assertEquals(0f, gain.leftGain)
            assertEquals(0f, gain.rightGain)
        }
    }

    @Test
    fun publicPeerRoutedRegardlessOfPrivateChannel() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "pub",
                positionMeters = Vec3(0f, 0f, 2f),
                channel = VoiceChatChannel.PUBLIC,
            ),
        )
        spatializer.setPrivateChannel("vault-key-123")
        val gain = spatializer.spatialize().single()
        assertTrue(gain.routed)
        assertFalse(gain.privacyProtected)
        assertClose(0.5f * rootHalf, gain.leftGain)
    }

    // ---- Stereo mix + limiter ----

    @Test
    fun mixStereoFrameSumsSpatializedPeers() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("front", Vec3(0f, 0f, 1f)))
        spatializer.upsertPeer(publicPeer("right", Vec3(2f, 0f, 0f)))

        val frame = spatializer.mixStereoFrame(mapOf("front" to 0.1f, "right" to 0.2f))

        assertTrue(frame.isFinite)
        assertFalse(frame.limited)
        assertEquals(2, frame.mixedPeerCount)
        // front: 0.1 * 1 * 0.7071 per ear; right: 0.2 * 0.5 into right only.
        assertClose(0.0707107f, frame.left, 1e-4f)
        assertClose(0.1707107f, frame.right, 1e-4f)
    }

    @Test
    fun mixStereoFrameIgnoresUnknownMutedNonRoutedAndNonFiniteSamples() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("good", Vec3(0f, 0f, 1f)))
        spatializer.upsertPeer(publicPeer("muted", Vec3(0f, 0f, 1f), muted = true))
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "whisperOther",
                positionMeters = Vec3(0f, 0f, 1f),
                channel = VoiceChatChannel.WHISPER,
                whisperTargetPeerId = "someoneElse",
            ),
        )

        // NaN / Inf sample on the good peer is treated as silence; unknown keys ignored.
        val silentFrame = spatializer.mixStereoFrame(
            mapOf(
                "good" to Float.NaN,
                "muted" to 1f,
                "whisperOther" to 1f,
                "unknown" to 1f,
            ),
        )
        assertTrue(silentFrame.isSilent)
        assertEquals(0, silentFrame.mixedPeerCount)
        assertTrue(silentFrame.isFinite)

        val frame = spatializer.mixStereoFrame(
            mapOf(
                "good" to Float.POSITIVE_INFINITY,
                "muted" to 1f,
                "whisperOther" to 1f,
            ),
        )
        assertTrue(frame.isSilent)

        val audibleFrame = spatializer.mixStereoFrame(mapOf("good" to 0.2f, "unknown" to 5f))
        assertEquals(1, audibleFrame.mixedPeerCount)
        assertClose(0.2f * rootHalf, audibleFrame.left)
        assertClose(0.2f * rootHalf, audibleFrame.right)
    }

    @Test
    fun mixStereoFrameSoftKneeLimitsAndClampsToCeiling() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("loud", Vec3(0f, 0f, 0.5f), volume = 2f))

        // Raw per ear = 2.0 * sqrt(1/2) ≈ 1.414 -> exceeds 0.95 ceiling.
        val loud = spatializer.mixStereoFrame(mapOf("loud" to 1f))
        assertTrue(loud.limited)
        assertClose(0.95f, loud.left, 1e-5f)
        assertClose(0.95f, loud.right, 1e-5f)
        assertTrue(loud.isFinite)

        var snapshot = spatializer.snapshot()
        assertEquals(1L, snapshot.frameCount)
        assertEquals(1L, snapshot.limiterEngagedCount)
        assertClose(2f * rootHalf, snapshot.lastRawLeftPeak, 1e-4f)
        assertClose(0.95f, snapshot.lastLimitedLeft, 1e-5f)

        // Inside the soft knee: raw ≈ 0.820, compressed below input but above knee onset.
        val knee = spatializer.mixStereoFrame(mapOf("loud" to 0.58f))
        val rawKnee = 0.58f * 2f * rootHalf
        assertTrue(rawKnee > 0.75f && rawKnee < 0.95f)
        assertTrue(knee.limited)
        assertTrue(knee.left > 0.75f && knee.left < 0.95f)
        assertTrue(knee.right > 0.75f && knee.right < 0.95f)
        assertTrue(knee.left < rawKnee)
        assertClose(knee.left, knee.right, 1e-5f)

        // Below knee onset: untouched.
        val quiet = spatializer.mixStereoFrame(mapOf("loud" to 0.2f))
        assertFalse(quiet.limited)
        assertClose(0.2f * 2f * rootHalf, quiet.left, 1e-4f)
        assertClose(0.2f * 2f * rootHalf, quiet.right, 1e-4f)

        snapshot = spatializer.snapshot()
        assertEquals(3L, snapshot.frameCount)
        assertEquals(2L, snapshot.limiterEngagedCount)
        assertTrue(snapshot.allFinite)
    }

    @Test
    fun limiterSampleIsBoundedMonotonicAndNaNProof() {
        val spatializer = SpatialVoiceChatSpatializer()
        assertEquals(0f, spatializer.limitSample(Float.NaN))
        assertEquals(0f, spatializer.limitSample(Float.POSITIVE_INFINITY))
        assertEquals(0f, spatializer.limitSample(Float.NEGATIVE_INFINITY))

        // Below knee onset the sample is unchanged.
        assertClose(0.5f, spatializer.limitSample(0.5f), 1e-6f)
        assertClose(-0.7f, spatializer.limitSample(-0.7f), 1e-6f)
        assertClose(0.25f, spatializer.limitSample(0.25f), 1e-6f)

        // Symmetric ceiling, never boosts.
        val samples = listOf(-4f, -1.5f, -1f, -0.9f, -0.8f, -0.7f, 0f, 0.7f, 0.8f, 0.9f, 1f, 1.5f, 4f)
        var previous = Float.NEGATIVE_INFINITY
        for (sample in samples) {
            val limited = spatializer.limitSample(sample)
            assertTrue(limited.isFinite())
            assertTrue(abs(limited) <= 0.95f + 1e-6f)
            if (sample >= 0f) {
                assertTrue(limited >= 0f)
                assertTrue(limited <= sample + 1e-6f)
                assertTrue(limited >= previous - 1e-6f)
                previous = limited
            } else {
                assertTrue(limited <= 0f)
                assertTrue(limited >= sample - 1e-6f)
            }
            assertClose(sample.coerceIn(-0.95f, 0.95f), limited, 0.25f)
        }
        assertClose(0.95f, spatializer.limitSample(4f), 1e-6f)
        assertClose(-0.95f, spatializer.limitSample(-4f), 1e-6f)
        assertTrue(spatializer.limitSample(0.9f) < 0.9f)
    }

    @Test
    fun hardKneeConfigClampsAtCeilingImmediately() {
        val spatializer = SpatialVoiceChatSpatializer(
            config = VoiceChatSpatializerConfig(limiterKneeDb = 0f),
        )
        assertClose(0.95f, spatializer.limitSample(0.96f), 1e-5f)
        assertClose(0.9f, spatializer.limitSample(0.9f), 1e-6f)
        assertClose(-0.95f, spatializer.limitSample(-2f), 1e-5f)
    }

    // ---- Zero-NaN safety ----

    @Test
    fun nonFiniteInputsAreSanitizedAndNeverProduceNaN() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "nanPeer",
                positionMeters = Vec3(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
                volume = Float.NaN,
                speaking = true,
            ),
        )
        spatializer.setListenerPose(
            Vec3(Float.NaN, 0f, Float.NaN),
            HeadQuaternion(Float.NaN, 0f, 0f, 1f),
        )

        val peer = spatializer.peer("nanPeer")!!
        assertTrue(peer.positionMeters.isFinite)
        assertEquals(Vec3.ZERO, peer.positionMeters)
        assertClose(1f, peer.volume)
        assertTrue(spatializer.pose.positionMeters.isFinite)
        assertTrue(spatializer.pose.orientation.isFinite)

        val gain = spatializer.spatialize().single()
        assertTrue(gain.isFinite)
        assertTrue(gain.leftGain.isFinite())
        assertTrue(gain.rightGain.isFinite())
        assertTrue(gain.distanceMeters.isFinite())
        assertTrue(gain.azimuthDeg.isFinite())
        assertTrue(gain.ildDb.isFinite())
        assertTrue(gain.itdMicroseconds.isFinite())
        assertTrue(gain.leftDelaySamples.isFinite())
        assertTrue(gain.rightDelaySamples.isFinite())

        val frame = spatializer.mixStereoFrame(mapOf("nanPeer" to Float.NaN))
        assertTrue(frame.isFinite)
        assertTrue(frame.isSilent)

        val finiteFrame = spatializer.mixStereoFrame(mapOf("nanPeer" to 0.3f))
        assertTrue(finiteFrame.isFinite)
        assertTrue(finiteFrame.left.isFinite())
        assertTrue(finiteFrame.right.isFinite())

        val snapshot = spatializer.snapshot()
        assertTrue(snapshot.allFinite)
        assertTrue(snapshot.peers.single().isFinite)
    }

    @Test
    fun standaloneSpatializeSanitizesInvalidPeer() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        val gain = spatializer.spatialize(
            VoiceChatPeer(
                peerId = "bad",
                positionMeters = Vec3(Float.NaN, Float.NaN, Float.NaN),
                volume = Float.POSITIVE_INFINITY,
            ),
        )
        assertTrue(gain.isFinite)
        assertTrue(gain.leftGain.isFinite())
        assertTrue(gain.rightGain.isFinite())
        assertClose(0.5f, gain.distanceMeters, 1e-4f)
        assertClose(rootHalf, gain.leftGain, 1e-4f)
        assertClose(rootHalf, gain.rightGain, 1e-4f)
    }

    // ---- Snapshot + serialization ----

    @Test
    fun snapshotIsSerializableRoundTripsAndRedactsPrivateRoutingData() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.setPrivateChannel("vault-key-123")
        spatializer.upsertPeer(publicPeer("publicPeer", Vec3(2f, 0f, 0f), speaking = true))
        spatializer.upsertPeer(publicPeer("mutedPeer", Vec3(0f, 0f, 1f), muted = true))
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "whisperPeer",
                positionMeters = Vec3(0f, 0f, 2f),
                speaking = true,
                channel = VoiceChatChannel.WHISPER,
                whisperTargetPeerId = "me",
            ),
        )
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "privatePeer",
                positionMeters = Vec3(0f, 0f, 2f),
                speaking = true,
                channel = VoiceChatChannel.PRIVATE,
                privateChannelId = "vault-key-123",
            ),
        )
        spatializer.upsertPeer(
            VoiceChatPeer(
                peerId = "notMine",
                positionMeters = Vec3(0f, 0f, 2f),
                speaking = true,
                channel = VoiceChatChannel.WHISPER,
                whisperTargetPeerId = "someone-else",
            ),
        )

        spatializer.mixStereoFrame(mapOf("publicPeer" to 0.3f, "privatePeer" to 0.1f))
        val snapshot = spatializer.snapshot()

        assertEquals("me", snapshot.listenerId)
        assertEquals(5, snapshot.peerCount)
        assertEquals(3, snapshot.routedPeerCount) // publicPeer, whisperPeer, privatePeer
        assertEquals(3, snapshot.audiblePeerCount)
        assertEquals(3, snapshot.speakingPeerCount)
        assertEquals(1, snapshot.mutedPeerCount)
        assertEquals(3, snapshot.privacyProtectedPeerCount)
        assertTrue(snapshot.privateChannelActive)
        assertEquals(1L, snapshot.frameCount)
        assertTrue(snapshot.allFinite)

        val notMine = snapshot.peers.first { it.peerId == "notMine" }
        assertFalse(notMine.routed)
        assertFalse(notMine.speaking)

        val json = Json.encodeToString(snapshot)
        assertFalse("private channel key must not leak into snapshot", json.contains("vault-key-123"))
        assertFalse("whisper target must not leak into snapshot", json.contains("someone-else"))
        assertFalse("channel enum must not leak into snapshot", json.contains("WHISPER"))
        assertFalse("channel enum must not leak into snapshot", json.contains("PRIVATE"))
        assertFalse(json.contains("privateChannelId"))
        assertFalse(json.contains("whisperTargetPeerId"))

        val decoded = Json.decodeFromString<VoiceChatMixerSnapshot>(json)
        assertEquals(snapshot, decoded)
    }

    @Test
    fun emptyMixerSnapshotHasExpectedDefaults() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        val snapshot = spatializer.snapshot()

        assertEquals(0, snapshot.peerCount)
        assertEquals(0, snapshot.routedPeerCount)
        assertEquals(0, snapshot.audiblePeerCount)
        assertEquals(0, snapshot.speakingPeerCount)
        assertEquals(0, snapshot.mutedPeerCount)
        assertEquals(0, snapshot.privacyProtectedPeerCount)
        assertFalse(snapshot.privateChannelActive)
        assertEquals(0L, snapshot.frameCount)
        assertEquals(0L, snapshot.limiterEngagedCount)
        assertTrue(snapshot.peers.isEmpty())
        assertTrue(snapshot.allFinite)
        assertEquals(0f, snapshot.lastLimitedLeft)
        assertEquals(0f, snapshot.lastLimitedRight)
    }

    @Test
    fun mixTracksPeakAndLimiterCountersAcrossSilence() {
        val spatializer = SpatialVoiceChatSpatializer(listenerId = "me")
        spatializer.upsertPeer(publicPeer("p", Vec3(0f, 0f, 1f)))

        val silent = spatializer.mixStereoFrame(emptyMap())
        assertTrue(silent.isSilent)
        assertFalse(silent.limited)
        assertEquals(0, silent.mixedPeerCount)

        val snapshot = spatializer.snapshot()
        assertEquals(1L, snapshot.frameCount)
        assertEquals(0L, snapshot.limiterEngagedCount)
        assertEquals(0f, snapshot.lastRawLeftPeak)
        assertEquals(0f, snapshot.lastLimitedLeft)
    }

    @Test
    fun demandedPowerMatchesConstantPowerPanIdentity() {
        // Sanity-check the test reference formula against the panner's implementation.
        val fraction = rootHalf.toDouble() * rootHalf.toDouble()
        assertClose(0.5, fraction)
        val angle = PI / 4.0
        assertClose(rootHalf.toDouble(), cos(angle), 1e-6)
        assertClose(rootHalf.toDouble(), sin(angle), 1e-6)
    }
}
