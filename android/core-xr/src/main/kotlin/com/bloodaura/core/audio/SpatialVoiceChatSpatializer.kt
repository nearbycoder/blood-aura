package com.bloodaura.core.audio

import com.bloodaura.core.hardware.Vec3
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

/**
 * Access class for a LAN voice-chat peer's audio stream.
 *
 * - [PUBLIC] peers are spatialized for every listener in the LAN session.
 * - [WHISPER] peers are spatialized and attenuated only for the peer named by
 *   [VoiceChatPeer.whisperTargetPeerId]; everyone else never receives samples.
 * - [PRIVATE] peers are spatialized only for listeners currently tuned to the
 *   same non-blank [VoiceChatPeer.privateChannelId].
 */
enum class VoiceChatChannel {
    PUBLIC,
    WHISPER,
    PRIVATE,
}

/**
 * One LAN voice-chat participant as seen by [SpatialVoiceChatSpatializer].
 *
 * @param peerId stable identifier of the remote peer (must not be blank).
 * @param positionMeters world-space (head-relative room) peer position in meters.
 * @param volume per-peer linear volume, clamped to `[0, maxVolume]`; non-finite values fall back to `1f`.
 * @param muted hard mute; a muted peer never contributes to the stereo mix.
 * @param speaking voice-activity (VAD) indicator from the remote peer. Only exposed for routed peers.
 * @param channel routing class applied before spatialization.
 * @param whisperTargetPeerId listener peer id allowed to hear a [VoiceChatChannel.WHISPER] peer.
 * @param privateChannelId shared secret-less channel key required to hear a [VoiceChatChannel.PRIVATE] peer.
 */
data class VoiceChatPeer(
    val peerId: String,
    val positionMeters: Vec3 = Vec3.ZERO,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val speaking: Boolean = false,
    val channel: VoiceChatChannel = VoiceChatChannel.PUBLIC,
    val whisperTargetPeerId: String? = null,
    val privateChannelId: String? = null,
)

/**
 * Configuration for [SpatialVoiceChatSpatializer].
 *
 * @param sampleRateHz output sample rate used to convert ITD seconds into delay samples.
 * @param minDistanceMeters distance clamp floor for inverse-distance rolloff.
 * @param maxDistanceMeters distance clamp ceiling for inverse-distance rolloff.
 * @param referenceDistanceMeters distance at which attenuation is unity (closer distances are capped at unity).
 * @param maxVolume maximum per-peer linear volume.
 * @param whisperGain linear attenuation applied to whisper-routed audio.
 * @param privateChannelGain linear attenuation applied to private-channel audio.
 * @param limiterCeiling Bose open-ear soft-knee limiter linear ceiling (default `0.95f`).
 * @param limiterKneeDb soft-knee width in dB above the ceiling onset; `0` gives a hard ceiling.
 */
data class VoiceChatSpatializerConfig(
    val sampleRateHz: Int = 48_000,
    val minDistanceMeters: Float = 0.5f,
    val maxDistanceMeters: Float = 12f,
    val referenceDistanceMeters: Float = 1f,
    val maxVolume: Float = 2f,
    val whisperGain: Float = 0.6f,
    val privateChannelGain: Float = 0.85f,
    val limiterCeiling: Float = 0.95f,
    val limiterKneeDb: Float = 4f,
) {
    init {
        require(sampleRateHz in 8_000..192_000) {
            "sampleRateHz must be in 8000..192000, was $sampleRateHz"
        }
        require(minDistanceMeters.isFinite() && minDistanceMeters > 0f) {
            "minDistanceMeters must be finite and > 0, was $minDistanceMeters"
        }
        require(maxDistanceMeters.isFinite() && maxDistanceMeters >= minDistanceMeters) {
            "maxDistanceMeters must be finite and >= minDistanceMeters, was $maxDistanceMeters"
        }
        require(referenceDistanceMeters.isFinite() && referenceDistanceMeters > 0f) {
            "referenceDistanceMeters must be finite and > 0, was $referenceDistanceMeters"
        }
        require(maxVolume.isFinite() && maxVolume > 0f) {
            "maxVolume must be finite and > 0, was $maxVolume"
        }
        require(whisperGain.isFinite() && whisperGain in 0f..1f) {
            "whisperGain must be finite and in 0..1, was $whisperGain"
        }
        require(privateChannelGain.isFinite() && privateChannelGain in 0f..1f) {
            "privateChannelGain must be finite and in 0..1, was $privateChannelGain"
        }
        require(limiterCeiling.isFinite() && limiterCeiling in 0.1f..1f) {
            "limiterCeiling must be finite and in 0.1..1, was $limiterCeiling"
        }
        require(limiterKneeDb.isFinite() && limiterKneeDb in 0f..24f) {
            "limiterKneeDb must be finite and in 0..24, was $limiterKneeDb"
        }
    }
}

/**
 * Computed spatialization result for one peer, in the listener's head frame.
 *
 * `+X` is the listener's right ear, `+Y` up, `+Z` forward. Constant-power pan
 * gains satisfy `leftGain^2 + rightGain^2 == (attenuated mono gain)^2` while
 * routed. ITD is signed in microseconds (positive = right ear arrives later)
 * and expressed as per-ear sample delays in [leftDelaySamples] /
 * [rightDelaySamples].
 */
data class VoiceChatPeerGain(
    val peerId: String,
    val routed: Boolean,
    val speaking: Boolean,
    val leftGain: Float,
    val rightGain: Float,
    val distanceMeters: Float,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val ildDb: Float,
    val itdMicroseconds: Float,
    val leftDelaySamples: Float,
    val rightDelaySamples: Float,
    val privacyProtected: Boolean = false,
) {
    val audible: Boolean get() = routed && (leftGain > 0f || rightGain > 0f)

    val isFinite: Boolean
        get() = leftGain.isFinite() && rightGain.isFinite() &&
            distanceMeters.isFinite() && azimuthDeg.isFinite() &&
            elevationDeg.isFinite() && ildDb.isFinite() &&
            itdMicroseconds.isFinite() && leftDelaySamples.isFinite() &&
            rightDelaySamples.isFinite()
}

/** Stereo frame returned by [SpatialVoiceChatSpatializer.mixStereoFrame]. */
data class VoiceChatStereoFrame(
    val left: Float,
    val right: Float,
    val mixedPeerCount: Int,
    val limited: Boolean,
) {
    val isSilent: Boolean get() = left == 0f && right == 0f
    val isFinite: Boolean get() = left.isFinite() && right.isFinite()
}

/**
 * Privacy-preserving per-peer snapshot. Channel keys, whisper targets and
 * private channel identifiers are intentionally omitted so snapshots can be
 * logged or shared with the spatial HUD without leaking routing secrets.
 */
@Serializable
data class VoiceChatPeerSnapshot(
    val peerId: String,
    val routed: Boolean,
    val speaking: Boolean,
    val muted: Boolean,
    val privacyProtected: Boolean,
    val leftGain: Float,
    val rightGain: Float,
    val distanceMeters: Float,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val ildDb: Float,
    val itdMicroseconds: Float,
    val leftDelaySamples: Float,
    val rightDelaySamples: Float,
) {
    val isFinite: Boolean
        get() = leftGain.isFinite() && rightGain.isFinite() &&
            distanceMeters.isFinite() && azimuthDeg.isFinite() &&
            elevationDeg.isFinite() && ildDb.isFinite() &&
            itdMicroseconds.isFinite() && leftDelaySamples.isFinite() &&
            rightDelaySamples.isFinite()
}

/** Serializable mixer snapshot suitable for telemetry, persistence and HUD overlays. */
@Serializable
data class VoiceChatMixerSnapshot(
    val listenerId: String,
    val peerCount: Int,
    val routedPeerCount: Int,
    val audiblePeerCount: Int,
    val speakingPeerCount: Int,
    val mutedPeerCount: Int,
    val privacyProtectedPeerCount: Int,
    val privateChannelActive: Boolean,
    val frameCount: Long,
    val limiterEngagedCount: Long,
    val lastRawLeftPeak: Float,
    val lastRawRightPeak: Float,
    val lastLimitedLeft: Float,
    val lastLimitedRight: Float,
    val peers: List<VoiceChatPeerSnapshot>,
) {
    val allFinite: Boolean
        get() = lastRawLeftPeak.isFinite() && lastRawRightPeak.isFinite() &&
            lastLimitedLeft.isFinite() && lastLimitedRight.isFinite() &&
            peers.all { it.isFinite }
}

/**
 * 3D spatializer for up to [MAX_PEERS] LAN voice-chat peers on the XREAL Aura
 * Bose open-ear speakers.
 *
 * Spatialization pipeline per peer:
 *  1. Transform the peer position into the listener's head frame using the
 *     current [HrtfListener] pose (world -> head-local via the inverse head quaternion).
 *  2. Clamp the distance to `[minDistanceMeters, maxDistanceMeters]` (defaults
 *     `0.5 m .. 12 m`) and apply inverse-distance rolloff relative to
 *     `referenceDistanceMeters`, capped at unity for very close peers.
 *  3. Compute a constant-power stereo pan from the lateral azimuth
 *     (`left = cos((pan + 1) * PI / 4)`, `right = sin((pan + 1) * PI / 4)`),
 *     accompanied by a Woodworth ITD cue (head radius 87.5 mm, speed 343 m/s)
 *     and an ILD value derived from the pan gains.
 *  4. Multiply by per-peer clamped volume and the channel routing factor
 *     (public = 1, whisper = [VoiceChatSpatializerConfig.whisperGain],
 *     private = [VoiceChatSpatializerConfig.privateChannelGain]).
 *
 * Privacy routing is enforced before audio reaches the mix or snapshot:
 * whisper peers are only routed when `whisperTargetPeerId == listenerId`, and
 * private-channel peers only when the listener's active private channel matches
 * a non-blank channel key. Muted peers and non-routed peers contribute zero
 * gain. Snapshot entries never carry channel keys, whisper targets or private
 * channel identifiers, and non-routed peers never expose a speaking indicator.
 *
 * [mixStereoFrame] sums the routed peers' mono samples through their L/R gains
 * and terminates in a stateless soft-knee limiter with ceiling `0.95` so the
 * open-ear speakers never receive clipping or non-finite samples.
 *
 * All externally supplied floats are sanitized: NaN/Inf positions fall back to
 * a zero delta, non-finite volumes fall back to `1f`, non-finite mono samples
 * are treated as silence, and every output is finite. Not thread-safe.
 */
class SpatialVoiceChatSpatializer(
    val listenerId: String = DEFAULT_LISTENER_ID,
    val config: VoiceChatSpatializerConfig = VoiceChatSpatializerConfig(),
    private val maxPeers: Int = MAX_PEERS,
) {
    init {
        require(listenerId.isNotBlank()) { "listenerId must not be blank" }
        require(maxPeers in 1..MAX_PEERS) { "maxPeers must be in 1..$MAX_PEERS, was $maxPeers" }
    }

    private val peerMap = LinkedHashMap<String, VoiceChatPeer>(MAX_PEERS * 2)
    private var listenerPose: HrtfListener = HrtfListener()
    private var activePrivateChannelId: String? = null

    private var frameCount: Long = 0L
    private var limiterEngagedCount: Long = 0L
    private var lastRawLeftPeak: Float = 0f
    private var lastRawRightPeak: Float = 0f
    private var lastLimitedLeft: Float = 0f
    private var lastLimitedRight: Float = 0f

    private val limiterCeiling: Float = config.limiterCeiling.coerceIn(0.1f, 1f)
    private val limiter: SoftKneeLimiter = SoftKneeLimiter(
        thresholdDb = (20.0 * log10(limiterCeiling.toDouble())).toFloat().coerceIn(-24f, 0f),
        kneeDb = config.limiterKneeDb.coerceIn(0f, 24f),
    )

    /** All peers in insertion order. */
    val peers: List<VoiceChatPeer> get() = peerMap.values.toList()

    /** Number of peer slots currently occupied. */
    val peerCount: Int get() = peerMap.size

    /** Current listener head pose (sanitized). */
    val pose: HrtfListener get() = listenerPose

    /**
     * Adds a peer or replaces the existing peer with the same id.
     *
     * Returns `false` without modifying state when the table is full and
     * [peer] is a new id. Inputs are sanitized before storage.
     */
    fun upsertPeer(peer: VoiceChatPeer): Boolean {
        require(peer.peerId.isNotBlank()) { "peerId must not be blank" }
        val existing = peerMap.containsKey(peer.peerId)
        if (!existing && peerMap.size >= maxPeers) return false
        peerMap[peer.peerId] = sanitizePeer(peer)
        return true
    }

    fun removePeer(peerId: String): Boolean = peerMap.remove(peerId) != null

    fun clearPeers() {
        peerMap.clear()
    }

    fun peer(peerId: String): VoiceChatPeer? = peerMap[peerId]

    fun setPeerMuted(peerId: String, muted: Boolean): Boolean =
        updatePeer(peerId) { it.copy(muted = muted) }

    fun setPeerVolume(peerId: String, volume: Float): Boolean =
        updatePeer(peerId) { it.copy(volume = sanitizeVolume(volume)) }

    fun setPeerSpeaking(peerId: String, speaking: Boolean): Boolean =
        updatePeer(peerId) { it.copy(speaking = speaking) }

    fun setPeerPosition(peerId: String, positionMeters: Vec3): Boolean =
        updatePeer(peerId) { it.copy(positionMeters = sanitizePosition(positionMeters)) }

    private fun updatePeer(peerId: String, transform: (VoiceChatPeer) -> VoiceChatPeer): Boolean {
        val current = peerMap[peerId] ?: return false
        peerMap[peerId] = transform(current)
        return true
    }

    /** Sets the listener head pose used for all subsequent spatialization. */
    fun setListenerPose(pose: HrtfListener) {
        listenerPose = sanitizePose(pose)
    }

    fun setListenerPose(
        positionMeters: Vec3,
        orientation: HeadQuaternion = HeadQuaternion.IDENTITY,
    ) {
        listenerPose = sanitizePose(HrtfListener(positionMeters, orientation))
    }

    /** Sets the listener's active private channel; blank/null disables private routing. */
    fun setPrivateChannel(channelId: String?) {
        activePrivateChannelId = channelId?.takeIf { it.isNotBlank() }
    }

    /** Computes spatialization gains for every tracked peer in insertion order. */
    fun spatialize(): List<VoiceChatPeerGain> {
        val result = ArrayList<VoiceChatPeerGain>(peerMap.size)
        for (peer in peerMap.values) {
            result.add(spatializePeer(peer))
        }
        return result
    }

    /** Spatializes a single peer against the current listener pose. */
    fun spatialize(peer: VoiceChatPeer): VoiceChatPeerGain = spatializePeer(sanitizePeer(peer))

    /**
     * Mixes one mono sample per peer into a stereo frame and runs the Bose
     * soft-knee limiter.
     *
     * Only routed peers (privacy channel allowed, not muted) contribute.
     * Missing map entries and non-finite samples are treated as silence.
     */
    fun mixStereoFrame(peerSamples: Map<String, Float>): VoiceChatStereoFrame {
        var left = 0f
        var right = 0f
        var mixed = 0
        for (peer in peerMap.values) {
            val gain = spatializePeer(peer)
            if (!gain.routed) continue
            val sample = sanitizeSample(peerSamples[peer.peerId])
            if (sample == 0f) continue
            if (gain.leftGain == 0f && gain.rightGain == 0f) continue
            left += sample * gain.leftGain
            right += sample * gain.rightGain
            mixed++
        }
        if (!left.isFinite()) left = 0f
        if (!right.isFinite()) right = 0f
        lastRawLeftPeak = abs(left)
        lastRawRightPeak = abs(right)
        val limitedLeft = limitSample(left)
        val limitedRight = limitSample(right)
        val limited = limitedLeft != left || limitedRight != right
        lastLimitedLeft = limitedLeft
        lastLimitedRight = limitedRight
        frameCount++
        if (limited) limiterEngagedCount++
        return VoiceChatStereoFrame(
            left = limitedLeft,
            right = limitedRight,
            mixedPeerCount = mixed,
            limited = limited,
        )
    }

    /**
     * Stateless open-ear soft-knee limiter with symmetric ceiling
     * `[-limiterCeiling, +limiterCeiling]` (default `[-0.95f, 0.95f]`).
     *
     * Delegates to the shared [SoftKneeLimiter]: non-finite samples return
     * `0f`, samples below the knee onset pass through unchanged, and every
     * finite output is bounded by `±limiterCeiling`.
     */
    fun limitSample(sample: Float): Float {
        if (!sample.isFinite()) return 0f
        return limiter.limit(sample).coerceIn(-limiterCeiling, limiterCeiling)
    }

    /** Captures a serializable, privacy-redacted mixer snapshot. */
    fun snapshot(): VoiceChatMixerSnapshot {
        val gains = spatialize()
        val peerSnapshots = gains.map { gain ->
            val peer = peerMap.getValue(gain.peerId)
            VoiceChatPeerSnapshot(
                peerId = gain.peerId,
                routed = gain.routed,
                speaking = gain.speaking,
                muted = peer.muted,
                privacyProtected = gain.privacyProtected,
                leftGain = gain.leftGain,
                rightGain = gain.rightGain,
                distanceMeters = gain.distanceMeters,
                azimuthDeg = gain.azimuthDeg,
                elevationDeg = gain.elevationDeg,
                ildDb = gain.ildDb,
                itdMicroseconds = gain.itdMicroseconds,
                leftDelaySamples = gain.leftDelaySamples,
                rightDelaySamples = gain.rightDelaySamples,
            )
        }
        return VoiceChatMixerSnapshot(
            listenerId = listenerId,
            peerCount = peerSnapshots.size,
            routedPeerCount = gains.count { it.routed },
            audiblePeerCount = gains.count { it.audible },
            speakingPeerCount = gains.count { it.speaking },
            mutedPeerCount = peerMap.values.count { it.muted },
            privacyProtectedPeerCount = gains.count { it.privacyProtected },
            privateChannelActive = activePrivateChannelId != null,
            frameCount = frameCount,
            limiterEngagedCount = limiterEngagedCount,
            lastRawLeftPeak = lastRawLeftPeak,
            lastRawRightPeak = lastRawRightPeak,
            lastLimitedLeft = lastLimitedLeft,
            lastLimitedRight = lastLimitedRight,
            peers = peerSnapshots,
        )
    }

    private fun spatializePeer(peer: VoiceChatPeer): VoiceChatPeerGain {
        val poseSanitized = listenerPose
        val delta = peer.positionMeters - poseSanitized.positionMeters
        val safeDelta = if (delta.isFinite) delta else Vec3.ZERO
        val orientation = poseSanitized.orientation
        val localRaw = orientation.inverseRotate(safeDelta)
        val local = if (localRaw.isFinite) localRaw else Vec3.ZERO

        val rawDistance = local.length()
        val safeRawDistance = if (rawDistance.isFinite()) rawDistance else config.maxDistanceMeters
        val distance = safeRawDistance.coerceIn(
            config.minDistanceMeters,
            config.maxDistanceMeters,
        )

        val horizontal = hypot(local.x, local.z)
        val lateral = if (horizontal > 1e-4f && horizontal.isFinite()) {
            (local.x / horizontal).coerceIn(-1f, 1f)
        } else {
            0f
        }
        val panAngle = ((lateral + 1f) * 0.25f * PI.toFloat())
        val leftPan = cos(panAngle).coerceIn(0f, 1f)
        val rightPan = sin(panAngle).coerceIn(0f, 1f)

        val elevationRad = if (safeRawDistance > 1e-4f) {
            asin((local.y / safeRawDistance).coerceIn(-1f, 1f))
        } else {
            0f
        }
        val azimuthRad = if (safeRawDistance > 1e-4f) {
            atan2(local.x, local.z)
        } else {
            0f
        }
        val azimuthDeg = Math.toDegrees(azimuthRad.toDouble()).toFloat().sanitize(0f)
        val elevationDeg = Math.toDegrees(elevationRad.toDouble()).toFloat().sanitize(0f)

        // ITD: Woodworth spherical-head model. Positive => source on right => right ear delayed.
        val lateralAngle = asin(lateral)
        val itdSeconds = HEAD_RADIUS_METERS / SOUND_SPEED_MPS *
            (abs(lateralAngle) + sin(abs(lateralAngle))) *
            if (lateral > 0f) 1f else if (lateral < 0f) -1f else 0f
        val itdMicroseconds = (itdSeconds * 1_000_000f).sanitize(0f)
        val sampleRate = config.sampleRateHz.toFloat()
        val leftDelaySamples = (max(-itdSeconds, 0f) * sampleRate).sanitize(0f)
        val rightDelaySamples = (max(itdSeconds, 0f) * sampleRate).sanitize(0f)

        val ildDb = when {
            leftPan <= 1e-5f -> MAX_ILD_DB
            rightPan <= 1e-5f -> -MAX_ILD_DB
            else -> (20.0 * log10((rightPan / leftPan).toDouble()))
                .coerceIn(-MAX_ILD_DB.toDouble(), MAX_ILD_DB.toDouble())
                .toFloat()
                .sanitize(0f)
        }

        val channelAllowed = when (peer.channel) {
            VoiceChatChannel.PUBLIC -> true
            VoiceChatChannel.WHISPER ->
                peer.whisperTargetPeerId != null && peer.whisperTargetPeerId == listenerId
            VoiceChatChannel.PRIVATE -> {
                val key = peer.privateChannelId
                key != null && key.isNotBlank() && key == activePrivateChannelId
            }
        }
        val routed = channelAllowed && !peer.muted
        val channelFactor = when (peer.channel) {
            VoiceChatChannel.PUBLIC -> 1f
            VoiceChatChannel.WHISPER -> config.whisperGain
            VoiceChatChannel.PRIVATE -> config.privateChannelGain
        }

        val attenuation = if (routed) {
            (config.referenceDistanceMeters / distance).coerceIn(0f, 1f).sanitize(0f)
        } else {
            0f
        }
        val monoGain = if (routed) {
            (attenuation * peer.volume * channelFactor).sanitize(0f)
        } else {
            0f
        }
        val leftGain = (monoGain * leftPan).sanitize(0f).coerceAtLeast(0f)
        val rightGain = (monoGain * rightPan).sanitize(0f).coerceAtLeast(0f)

        return VoiceChatPeerGain(
            peerId = peer.peerId,
            routed = routed,
            speaking = peer.speaking && routed,
            leftGain = leftGain,
            rightGain = rightGain,
            distanceMeters = distance.sanitize(config.maxDistanceMeters),
            azimuthDeg = azimuthDeg,
            elevationDeg = elevationDeg,
            ildDb = ildDb,
            itdMicroseconds = itdMicroseconds,
            leftDelaySamples = leftDelaySamples,
            rightDelaySamples = rightDelaySamples,
            privacyProtected = peer.channel != VoiceChatChannel.PUBLIC,
        )
    }

    private fun sanitizePeer(peer: VoiceChatPeer): VoiceChatPeer = peer.copy(
        positionMeters = sanitizePosition(peer.positionMeters),
        volume = sanitizeVolume(peer.volume),
        whisperTargetPeerId = peer.whisperTargetPeerId?.takeIf { it.isNotBlank() },
        privateChannelId = peer.privateChannelId?.takeIf { it.isNotBlank() },
    )

    private fun sanitizeVolume(volume: Float): Float =
        if (volume.isFinite()) volume.coerceIn(0f, config.maxVolume) else 1f

    private fun sanitizeSample(sample: Float?): Float =
        if (sample != null && sample.isFinite()) sample else 0f

    private fun sanitizePose(pose: HrtfListener): HrtfListener = HrtfListener(
        positionMeters = sanitizePosition(pose.positionMeters),
        orientation = if (pose.orientation.isFinite) pose.orientation else HeadQuaternion.IDENTITY,
    )

    private fun sanitizePosition(position: Vec3): Vec3 =
        if (position.isFinite) position else Vec3.ZERO

    private fun Float.sanitize(fallback: Float): Float = if (isFinite()) this else fallback

    companion object {
        const val MAX_PEERS: Int = 8
        const val DEFAULT_LISTENER_ID: String = "local"
        const val HEAD_RADIUS_METERS: Float = 0.0875f
        const val SOUND_SPEED_MPS: Float = 343f
        const val LIMITER_CEILING: Float = 0.95f
        const val LIMITER_KNEE_DB: Float = 4f
        private const val MAX_ILD_DB: Float = 24f
    }
}
