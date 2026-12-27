package com.bloodaura.core.connectivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.acos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Raised when a spatial avatar packet violates the fixed binary wire format. */
class AvatarPacketFormatException(message: String) : IllegalArgumentException(message)

/** Immutable 3D vector (metres for positions, metres/second for velocities). */
data class AvatarVec3(
    val x: Float,
    val y: Float,
    val z: Float,
) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    fun length(): Float = sqrt(x * x + y * y + z * z)

    operator fun plus(other: AvatarVec3): AvatarVec3 =
        AvatarVec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: AvatarVec3): AvatarVec3 =
        AvatarVec3(x - other.x, y - other.y, z - other.z)

    operator fun times(scalar: Float): AvatarVec3 =
        AvatarVec3(x * scalar, y * scalar, z * scalar)

    fun normalizedOrNull(): AvatarVec3? {
        if (!isFinite()) return null
        val len = length()
        if (len < NORM_EPSILON) return null
        return AvatarVec3(x / len, y / len, z / len)
    }

    companion object {
        private const val NORM_EPSILON = 1e-6f

        val ZERO: AvatarVec3 = AvatarVec3(0f, 0f, 0f)

        fun lerp(from: AvatarVec3, to: AvatarVec3, alpha: Float): AvatarVec3 {
            val t = alpha.coerceIn(0f, 1f)
            return AvatarVec3(
                x = from.x + (to.x - from.x) * t,
                y = from.y + (to.y - from.y) * t,
                z = from.z + (to.z - from.z) * t,
            )
        }
    }
}

/** Immutable unit-quaternion orientation `(x, y, z, w)`. */
data class AvatarQuaternion(
    val x: Float,
    val y: Float,
    val z: Float,
    val w: Float = 1f,
) {
    fun isFinite(): Boolean =
        x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()

    fun norm(): Float = sqrt(x * x + y * y + z * z + w * w)

    fun normalizedOrNull(): AvatarQuaternion? {
        if (!isFinite()) return null
        val len = norm()
        if (len < NORM_EPSILON) return null
        return AvatarQuaternion(x / len, y / len, z / len, w / len)
    }

    fun conjugate(): AvatarQuaternion = AvatarQuaternion(-x, -y, -z, w)

    fun dot(other: AvatarQuaternion): Float =
        x * other.x + y * other.y + z * other.z + w * other.w

    companion object {
        private const val NORM_EPSILON = 1e-6f
        private const val PARALLEL_DOT = 0.9995f

        val IDENTITY: AvatarQuaternion = AvatarQuaternion(0f, 0f, 0f, 1f)

        fun dot(a: AvatarQuaternion, b: AvatarQuaternion): Float = a.dot(b)

        /**
         * Spherical linear interpolation along the shortest arc.
         * Inputs are normalised; [t] may exceed `1` for bounded dead-reckoning
         * extrapolation. Invalid quaternions fall back gracefully.
         */
        fun slerp(from: AvatarQuaternion, to: AvatarQuaternion, t: Float): AvatarQuaternion {
            val a = from.normalizedOrNull() ?: IDENTITY
            val bNorm = to.normalizedOrNull() ?: a
            var bx = bNorm.x
            var by = bNorm.y
            var bz = bNorm.z
            var bw = bNorm.w
            var dot = a.x * bx + a.y * by + a.z * bz + a.w * bw
            if (dot < 0f) {
                dot = -dot
                bx = -bx
                by = -by
                bz = -bz
                bw = -bw
            }
            if (dot > PARALLEL_DOT) {
                val rx = a.x + (bx - a.x) * t
                val ry = a.y + (by - a.y) * t
                val rz = a.z + (bz - a.z) * t
                val rw = a.w + (bw - a.w) * t
                return AvatarQuaternion(rx, ry, rz, rw).normalizedOrNull() ?: a
            }
            val clampedDot = dot.coerceIn(-1f, 1f)
            val theta0 = acos(clampedDot)
            val sinTheta0 = sin(theta0)
            if (!sinTheta0.isFinite() || abs(sinTheta0) < NORM_EPSILON) {
                return if (t < 0.5f) a else bNorm
            }
            val theta = theta0 * t
            val sinTheta = sin(theta)
            val scaleA = cos(theta) - clampedDot * sinTheta / sinTheta0
            val scaleB = sinTheta / sinTheta0
            val rx = a.x * scaleA + bx * scaleB
            val ry = a.y * scaleA + by * scaleB
            val rz = a.z * scaleA + bz * scaleB
            val rw = a.w * scaleA + bw * scaleB
            return AvatarQuaternion(rx, ry, rz, rw).normalizedOrNull() ?: bNorm
        }
    }
}

/** Avatar representation / presence mode carried in the 2-bit mode flag field. */
enum class AvatarSyncMode(val code: Int, val wire: String) {
    FULL_AVATAR(0, "full_avatar"),
    HOLOGRAM(1, "hologram"),
    AUDIO_ONLY(2, "audio_only"),
    HIDDEN(3, "hidden");

    companion object {
        fun fromCode(code: Int): AvatarSyncMode? = entries.firstOrNull { it.code == code }

        fun fromWire(raw: String?): AvatarSyncMode? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * One 60 Hz 6DoF avatar pose packet.
 *
 * Contains head position + orientation quaternion, both hand positions and
 * pinch strengths (0..1) and discrete presence flags (speaking, muted, mode).
 * The encoded form is a fixed [LanSpatialAvatarSync.PACKET_SIZE_BYTES]-byte
 * big-endian frame.
 */
data class AvatarPosePacket(
    val peerId: String,
    val sequenceNum: Int,
    val timestampMs: Long,
    val headPosition: AvatarVec3 = AvatarVec3.ZERO,
    val headRotation: AvatarQuaternion = AvatarQuaternion.IDENTITY,
    val leftHandPosition: AvatarVec3 = AvatarVec3.ZERO,
    val leftPinch: Float = 0f,
    val rightHandPosition: AvatarVec3 = AvatarVec3.ZERO,
    val rightPinch: Float = 0f,
    val speaking: Boolean = false,
    val muted: Boolean = false,
    val mode: AvatarSyncMode = AvatarSyncMode.FULL_AVATAR,
) {
    val encodedSizeBytes: Int get() = LanSpatialAvatarSync.PACKET_SIZE_BYTES

    fun hasFiniteFields(): Boolean =
        headPosition.isFinite() &&
            headRotation.isFinite() &&
            leftHandPosition.isFinite() &&
            rightHandPosition.isFinite() &&
            leftPinch.isFinite() &&
            rightPinch.isFinite()
}

/** Interpolated / dead-reckoned avatar pose ready for rendering. */
data class AvatarPose(
    val peerId: String,
    val sequenceNum: Int,
    val timestampMs: Long,
    val headPosition: AvatarVec3,
    val headRotation: AvatarQuaternion,
    val leftHandPosition: AvatarVec3,
    val leftPinch: Float,
    val rightHandPosition: AvatarVec3,
    val rightPinch: Float,
    val speaking: Boolean,
    val muted: Boolean,
    val mode: AvatarSyncMode,
    val deadReckoned: Boolean = false,
)

/** Read-only snapshot of a tracked LAN peer. */
data class AvatarPeerSnapshot(
    val peerId: String,
    val ipAddress: String,
    val lastReceivedAtMs: Long,
    val lastSequenceNum: Int,
    val lastTimestampMs: Long,
    val bufferedSamples: Int,
)

/** Serializable telemetry for the spatial avatar sync engine. */
@Serializable
data class AvatarSyncStats(
    val peerCount: Int = 0,
    val maxPeers: Int = LanSpatialAvatarSync.MAX_PEERS,
    val acceptedPackets: Long = 0L,
    val rejectedPackets: Long = 0L,
    val malformedPackets: Long = 0L,
    val nonLanRejections: Long = 0L,
    val selfEchoDrops: Long = 0L,
    val staleSequenceDrops: Long = 0L,
    val nonMonotonicTimestampDrops: Long = 0L,
    val roomFullRejections: Long = 0L,
    val evictedStalePeers: Long = 0L,
    val interpolatedSamples: Long = 0L,
    val deadReckonedSamples: Long = 0L,
    val clampedSamples: Long = 0L,
    val encodedPackets: Long = 0L,
    val localSequenceNum: Long = 0L,
    val packetSizeBytes: Int = LanSpatialAvatarSync.PACKET_SIZE_BYTES,
    val targetHz: Int = LanSpatialAvatarSync.TARGET_SEND_RATE_HZ,
    val lastAcceptedAtMs: Long? = null,
)

/**
 * 60 Hz LAN 6DoF spatial co-presence avatar pose synchronizer.
 *
 * Up to [MAX_PEERS] (8) remote peers per room are tracked. Incoming packets
 * must come from an RFC-1918 private LAN address or loopback `127.0.0.1`
 * (validated via [LanPeerGuard]), carry strictly increasing sequence numbers
 * and strictly monotonic timestamps per peer, and contain only finite values.
 *
 * Rendering samples are produced with [samplePeerPose] using linear
 * interpolation for positions/pinches and shortest-arc SLERP for orientation.
 * When the render clock runs past the newest packet, bounded dead-reckoning
 * extrapolates from the last two samples up to [maxExtrapolationMs]. Peers
 * silent for [staleTimeoutMs] are automatically evicted.
 */
class LanSpatialAvatarSync(
    val localPeerId: String,
    val maxPeers: Int = MAX_PEERS,
    val staleTimeoutMs: Long = DEFAULT_STALE_TIMEOUT_MS,
    val maxExtrapolationMs: Long = DEFAULT_MAX_EXTRAPOLATION_MS,
    val sampleHistorySize: Int = DEFAULT_SAMPLE_HISTORY,
    val maxExtrapolationSpeed: Float = DEFAULT_MAX_EXTRAPOLATION_SPEED,
    val targetHz: Int = TARGET_SEND_RATE_HZ,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    init {
        require(peerIdError(localPeerId) == null) {
            peerIdError(localPeerId) ?: "Invalid localPeerId"
        }
        require(maxPeers in 1..MAX_PEERS) { "maxPeers must be in 1..$MAX_PEERS" }
        require(staleTimeoutMs > 0L) { "staleTimeoutMs must be positive" }
        require(maxExtrapolationMs >= 0L) { "maxExtrapolationMs must not be negative" }
        require(sampleHistorySize in 2..MAX_SAMPLE_HISTORY) {
            "sampleHistorySize must be in 2..$MAX_SAMPLE_HISTORY"
        }
        require(maxExtrapolationSpeed.isFinite() && maxExtrapolationSpeed > 0f) {
            "maxExtrapolationSpeed must be finite and positive"
        }
        require(targetHz in 1..240) { "targetHz must be in 1..240" }
    }

    private class PeerState(
        var peerId: String,
        var ipAddress: String,
        var lastReceivedAtMs: Long,
    ) {
        var lastSequenceNum: Int = -1
        var lastTimestampMs: Long = -1L
        val samples: ArrayList<AvatarPosePacket> = ArrayList()
    }

    private val lock = Any()
    private val peers = LinkedHashMap<String, PeerState>()

    private var localSequence: Long = 0L
    private var lastNowMs: Long = 0L

    private var acceptedPackets: Long = 0L
    private var rejectedPackets: Long = 0L
    private var malformedPackets: Long = 0L
    private var nonLanRejections: Long = 0L
    private var selfEchoDrops: Long = 0L
    private var staleSequenceDrops: Long = 0L
    private var nonMonotonicTimestampDrops: Long = 0L
    private var roomFullRejections: Long = 0L
    private var evictedStalePeers: Long = 0L
    private var interpolatedSamples: Long = 0L
    private var deadReckonedSamples: Long = 0L
    private var clampedSamples: Long = 0L
    private var encodedPackets: Long = 0L
    private var lastAcceptedAtMs: Long? = null

    private val _stats = MutableStateFlow(buildStatsLocked())

    /** Observable telemetry snapshot. */
    val statsFlow: StateFlow<AvatarSyncStats> = _stats.asStateFlow()

    /** Latest telemetry snapshot. */
    val stats: AvatarSyncStats get() = synchronized(lock) { buildStatsLocked() }

    val currentLocalSequenceNum: Long get() = synchronized(lock) { localSequence }

    /** Current tracked peer count (stale peers are pruned on demand). */
    val peerCount: Int get() = synchronized(lock) { peers.size }

    // ── Codec (instance convenience delegates) ───────────────────────────

    /** Encodes [packet] into its fixed-size wire frame. */
    fun encodePacket(packet: AvatarPosePacket): ByteArray = Companion.encodePacket(packet)

    /** Decodes a wire frame, throwing [AvatarPacketFormatException] when invalid. */
    fun decodePacket(bytes: ByteArray): AvatarPosePacket = Companion.decodePacket(bytes)

    /** Encodes [packet] and increments telemetry. */
    fun encodeOutgoing(packet: AvatarPosePacket): ByteArray = synchronized(lock) {
        val bytes = Companion.encodePacket(packet)
        encodedPackets++
        emitStatsLocked()
        bytes
    }

    /**
     * Builds the next local avatar packet, incrementing the local sequence
     * number. Throws if any pose field is non-finite or out of range.
     */
    fun nextLocalPacket(
        headPosition: AvatarVec3,
        headRotation: AvatarQuaternion,
        leftHandPosition: AvatarVec3 = AvatarVec3.ZERO,
        leftPinch: Float = 0f,
        rightHandPosition: AvatarVec3 = AvatarVec3.ZERO,
        rightPinch: Float = 0f,
        speaking: Boolean = false,
        muted: Boolean = false,
        mode: AvatarSyncMode = AvatarSyncMode.FULL_AVATAR,
        timestampMs: Long = now(),
    ): AvatarPosePacket = synchronized(lock) {
        val nextSequence = localSequence + 1L
        if (nextSequence > Int.MAX_VALUE) {
            throw IllegalStateException("Local sequence space exhausted")
        }
        val packet = AvatarPosePacket(
            peerId = localPeerId,
            sequenceNum = nextSequence.toInt(),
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
        val error = validationError(packet)
        if (error != null) throw AvatarPacketFormatException(error)
        localSequence = nextSequence
        emitStatsLocked()
        packet
    }

    // ── Ingest ───────────────────────────────────────────────────────────

    /**
     * Decodes [bytes] and ingests the resulting packet from [senderIp].
     * Returns the accepted packet or null when rejected (malformed frame,
     * non-LAN source, self echo, stale sequence/timestamp or room full).
     */
    fun receiveEncoded(
        bytes: ByteArray,
        senderIp: String?,
        nowMs: Long = now(),
    ): AvatarPosePacket? {
        val packet = try {
            Companion.decodePacket(bytes)
        } catch (_: IllegalArgumentException) {
            synchronized(lock) {
                lastNowMs = maxOf(lastNowMs, nowMs)
                malformedPackets++
                rejectedPackets++
                emitStatsLocked()
            }
            return null
        }
        return if (receivePacket(packet, senderIp, nowMs)) packet else null
    }

    /** Alias for [receiveEncoded] matching inbound-transport naming. */
    fun ingestEncoded(
        bytes: ByteArray,
        senderIp: String?,
        nowMs: Long = now(),
    ): AvatarPosePacket? = receiveEncoded(bytes, senderIp, nowMs)

    /**
     * Validates and ingests an already-decoded [packet] received from
     * [senderIp] at local time [nowMs]. Returns true when accepted.
     */
    fun receivePacket(
        packet: AvatarPosePacket,
        senderIp: String?,
        nowMs: Long = now(),
    ): Boolean = synchronized(lock) {
        lastNowMs = maxOf(lastNowMs, nowMs)
        pruneStaleLocked(nowMs)
        if (!LanPeerGuard.isLanAddress(senderIp)) {
            nonLanRejections++
            rejectLocked()
            return@synchronized false
        }
        val error = validationError(packet)
        if (error != null) {
            malformedPackets++
            rejectLocked()
            return@synchronized false
        }
        if (packet.peerId == localPeerId) {
            selfEchoDrops++
            rejectLocked()
            return@synchronized false
        }
        val existing = peers[packet.peerId]
        if (existing == null && peers.size >= maxPeers) {
            roomFullRejections++
            rejectLocked()
            return@synchronized false
        }
        if (existing != null) {
            if (packet.sequenceNum <= existing.lastSequenceNum) {
                staleSequenceDrops++
                rejectLocked()
                return@synchronized false
            }
            if (packet.timestampMs <= existing.lastTimestampMs) {
                nonMonotonicTimestampDrops++
                rejectLocked()
                return@synchronized false
            }
        }
        val state = existing ?: PeerState(
            peerId = packet.peerId,
            ipAddress = senderIp!!.trim(),
            lastReceivedAtMs = nowMs,
        ).also { peers[packet.peerId] = it }
        state.ipAddress = senderIp!!.trim()
        state.lastReceivedAtMs = nowMs
        state.lastSequenceNum = packet.sequenceNum
        state.lastTimestampMs = packet.timestampMs
        state.samples.add(packet)
        while (state.samples.size > sampleHistorySize) {
            state.samples.removeAt(0)
        }
        acceptedPackets++
        lastAcceptedAtMs = nowMs
        emitStatsLocked()
        true
    }

    /**
     * Alias accepting an already-decoded packet; returns true when accepted.
     */
    fun ingestPacket(
        packet: AvatarPosePacket,
        senderIp: String?,
        nowMs: Long = now(),
    ): Boolean = receivePacket(packet, senderIp, nowMs)

    // ── Sampling / interpolation ─────────────────────────────────────────

    /**
     * Samples the rendered avatar pose of [peerId] at local render time
     * [renderTimeMs] (same monotonic millisecond domain as packet timestamps).
     *
     * - Between two samples: linear interpolation for positions/pinches and
     *   shortest-arc SLERP for the head rotation.
     * - Before the first sample: clamped to the first sample.
     * - After the newest sample: bounded dead-reckoning extrapolation using
     *   the last two samples, capped at [maxExtrapolationMs] and
     *   [maxExtrapolationSpeed].
     * - Stale peers (silent for at least [staleTimeoutMs]) are evicted and
     *   this returns null.
     */
    fun samplePeerPose(peerId: String, renderTimeMs: Long): AvatarPose? = synchronized(lock) {
        val referenceNow = maxOf(lastNowMs, renderTimeMs)
        val evicted = pruneStaleLocked(referenceNow)
        val state = peers[peerId]
        if (state == null || state.samples.isEmpty()) {
            if (evicted > 0) emitStatsLocked()
            return@synchronized null
        }
        val samples = state.samples
        val pose: AvatarPose = when {
            renderTimeMs <= samples.first().timestampMs -> {
                if (renderTimeMs < samples.first().timestampMs) clampedSamples++
                poseFromPacket(samples.first(), deadReckoned = false)
            }
            renderTimeMs >= samples.last().timestampMs -> sampleExtrapolated(samples, renderTimeMs)
            else -> {
                var lower = samples.first()
                var upper = samples.last()
                for (i in 0 until samples.size - 1) {
                    val a = samples[i]
                    val b = samples[i + 1]
                    if (renderTimeMs >= a.timestampMs && renderTimeMs <= b.timestampMs) {
                        lower = a
                        upper = b
                        break
                    }
                }
                val span = upper.timestampMs - lower.timestampMs
                val alpha = if (span <= 0L) {
                    0f
                } else {
                    ((renderTimeMs - lower.timestampMs).toDouble() / span.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                }
                interpolatedSamples++
                interpolatePackets(lower, upper, alpha)
            }
        }
        emitStatsLocked()
        pose
    }

    /** Samples every tracked peer at [renderTimeMs], sorted by peer id. */
    fun sampleAllPeers(renderTimeMs: Long): List<AvatarPose> = synchronized(lock) {
        val referenceNow = maxOf(lastNowMs, renderTimeMs)
        val evicted = pruneStaleLocked(referenceNow)
        val ids = peers.keys.sorted()
        val poses = ids.mapNotNull { id -> samplePeerPose(id, renderTimeMs) }
        if (evicted > 0) emitStatsLocked()
        poses
    }

    // ── Peer lifecycle ───────────────────────────────────────────────────

    /**
     * Evicts every peer whose last accepted packet is at least
     * [staleTimeoutMs] old relative to [nowMs]. Returns the number evicted.
     */
    fun pruneStalePeers(nowMs: Long = now()): Int = synchronized(lock) {
        lastNowMs = maxOf(lastNowMs, nowMs)
        val removed = pruneStaleLocked(nowMs)
        if (removed > 0) emitStatsLocked()
        removed
    }

    fun removePeer(peerId: String): Boolean = synchronized(lock) {
        val removed = peers.remove(peerId) != null
        if (removed) emitStatsLocked()
        removed
    }

    /** Removes every tracked peer and returns how many were removed. */
    fun clear(): Int = synchronized(lock) {
        val count = peers.size
        peers.clear()
        if (count > 0) emitStatsLocked()
        count
    }

    fun peerSnapshot(peerId: String): AvatarPeerSnapshot? = synchronized(lock) {
        peers[peerId]?.toSnapshot()
    }

    fun peersSnapshot(): List<AvatarPeerSnapshot> = synchronized(lock) {
        peers.values.map { it.toSnapshot() }.sortedBy { it.peerId }
    }

    private fun PeerState.toSnapshot(): AvatarPeerSnapshot = AvatarPeerSnapshot(
        peerId = peerId,
        ipAddress = ipAddress,
        lastReceivedAtMs = lastReceivedAtMs,
        lastSequenceNum = lastSequenceNum,
        lastTimestampMs = lastTimestampMs,
        bufferedSamples = samples.size,
    )

    // ── Internal sampling helpers ────────────────────────────────────────

    private fun sampleExtrapolated(
        samples: List<AvatarPosePacket>,
        renderTimeMs: Long,
    ): AvatarPose {
        val last = samples.last()
        if (renderTimeMs <= last.timestampMs) {
            return poseFromPacket(last, deadReckoned = false)
        }
        val previous = if (samples.size >= 2) samples[samples.size - 2] else null
        val dtMs = if (previous != null) last.timestampMs - previous.timestampMs else 0L
        if (previous == null || dtMs <= 0L || maxExtrapolationMs <= 0L) {
            clampedSamples++
            return poseFromPacket(last, deadReckoned = false)
        }
        val extrapolationMs = minOf(renderTimeMs - last.timestampMs, maxExtrapolationMs)
        if (extrapolationMs <= 0L) {
            return poseFromPacket(last, deadReckoned = false)
        }
        val factor = extrapolationMs.toDouble() / dtMs.toDouble()
        val maxDisplacement = maxExtrapolationSpeed * (extrapolationMs.toFloat() / 1000f)

        val headPosition = extrapolateVec3(
            previous = previous.headPosition,
            last = last.headPosition,
            factor = factor,
            maxDisplacement = maxDisplacement,
        )
        val leftHandPosition = extrapolateVec3(
            previous = previous.leftHandPosition,
            last = last.leftHandPosition,
            factor = factor,
            maxDisplacement = maxDisplacement,
        )
        val rightHandPosition = extrapolateVec3(
            previous = previous.rightHandPosition,
            last = last.rightHandPosition,
            factor = factor,
            maxDisplacement = maxDisplacement,
        )
        val headRotation = AvatarQuaternion.slerp(
            from = previous.headRotation,
            to = last.headRotation,
            t = (1.0 + factor).toFloat(),
        )
        deadReckonedSamples++
        return AvatarPose(
            peerId = last.peerId,
            sequenceNum = last.sequenceNum,
            timestampMs = last.timestampMs + extrapolationMs,
            headPosition = headPosition,
            headRotation = headRotation,
            leftHandPosition = leftHandPosition,
            leftPinch = last.leftPinch.coerceIn(0f, 1f),
            rightHandPosition = rightHandPosition,
            rightPinch = last.rightPinch.coerceIn(0f, 1f),
            speaking = last.speaking,
            muted = last.muted,
            mode = last.mode,
            deadReckoned = true,
        )
    }

    private fun extrapolateVec3(
        previous: AvatarVec3,
        last: AvatarVec3,
        factor: Double,
        maxDisplacement: Float,
    ): AvatarVec3 {
        val delta = last - previous
        var displacement = delta * factor.toFloat()
        if (!displacement.isFinite()) {
            return clampCoordinate(last)
        }
        val length = displacement.length()
        if (length > maxDisplacement && length > 0f) {
            displacement = displacement * (maxDisplacement / length)
        }
        return clampCoordinate(last + displacement)
    }

    private fun clampCoordinate(vector: AvatarVec3): AvatarVec3 = AvatarVec3(
        x = vector.x.coerceIn(-MAX_COORDINATE, MAX_COORDINATE),
        y = vector.y.coerceIn(-MAX_COORDINATE, MAX_COORDINATE),
        z = vector.z.coerceIn(-MAX_COORDINATE, MAX_COORDINATE),
    )

    private fun interpolatePackets(
        from: AvatarPosePacket,
        to: AvatarPosePacket,
        alpha: Float,
    ): AvatarPose {
        val span = to.timestampMs - from.timestampMs
        val interpolatedTimestamp = if (span <= 0L) {
            to.timestampMs
        } else {
            from.timestampMs + (span.toDouble() * alpha.toDouble()).toLong()
        }
        return AvatarPose(
            peerId = to.peerId,
            sequenceNum = if (alpha < 0.5f) from.sequenceNum else to.sequenceNum,
            timestampMs = interpolatedTimestamp,
            headPosition = AvatarVec3.lerp(from.headPosition, to.headPosition, alpha),
            headRotation = AvatarQuaternion.slerp(from.headRotation, to.headRotation, alpha),
            leftHandPosition = AvatarVec3.lerp(from.leftHandPosition, to.leftHandPosition, alpha),
            leftPinch = lerpClamped(from.leftPinch, to.leftPinch, alpha),
            rightHandPosition = AvatarVec3.lerp(from.rightHandPosition, to.rightHandPosition, alpha),
            rightPinch = lerpClamped(from.rightPinch, to.rightPinch, alpha),
            speaking = to.speaking,
            muted = to.muted,
            mode = to.mode,
            deadReckoned = false,
        )
    }

    private fun lerpClamped(from: Float, to: Float, alpha: Float): Float =
        (from + (to - from) * alpha.coerceIn(0f, 1f)).coerceIn(0f, 1f)

    private fun poseFromPacket(packet: AvatarPosePacket, deadReckoned: Boolean): AvatarPose =
        AvatarPose(
            peerId = packet.peerId,
            sequenceNum = packet.sequenceNum,
            timestampMs = packet.timestampMs,
            headPosition = clampCoordinate(packet.headPosition),
            headRotation = packet.headRotation.normalizedOrNull() ?: AvatarQuaternion.IDENTITY,
            leftHandPosition = clampCoordinate(packet.leftHandPosition),
            leftPinch = packet.leftPinch.coerceIn(0f, 1f),
            rightHandPosition = clampCoordinate(packet.rightHandPosition),
            rightPinch = packet.rightPinch.coerceIn(0f, 1f),
            speaking = packet.speaking,
            muted = packet.muted,
            mode = packet.mode,
            deadReckoned = deadReckoned,
        )

    // ── Internal bookkeeping ─────────────────────────────────────────────

    private fun pruneStaleLocked(referenceNowMs: Long): Int {
        if (peers.isEmpty()) return 0
        var removed = 0
        val iterator = peers.values.iterator()
        while (iterator.hasNext()) {
            val state = iterator.next()
            if (referenceNowMs - state.lastReceivedAtMs >= staleTimeoutMs) {
                iterator.remove()
                removed++
            }
        }
        if (removed > 0) evictedStalePeers += removed
        return removed
    }

    private fun rejectLocked() {
        rejectedPackets++
        emitStatsLocked()
    }

    private fun emitStatsLocked() {
        _stats.value = buildStatsLocked()
    }

    private fun buildStatsLocked(): AvatarSyncStats = AvatarSyncStats(
        peerCount = peers.size,
        maxPeers = maxPeers,
        acceptedPackets = acceptedPackets,
        rejectedPackets = rejectedPackets,
        malformedPackets = malformedPackets,
        nonLanRejections = nonLanRejections,
        selfEchoDrops = selfEchoDrops,
        staleSequenceDrops = staleSequenceDrops,
        nonMonotonicTimestampDrops = nonMonotonicTimestampDrops,
        roomFullRejections = roomFullRejections,
        evictedStalePeers = evictedStalePeers,
        interpolatedSamples = interpolatedSamples,
        deadReckonedSamples = deadReckonedSamples,
        clampedSamples = clampedSamples,
        encodedPackets = encodedPackets,
        localSequenceNum = localSequence,
        packetSizeBytes = PACKET_SIZE_BYTES,
        targetHz = targetHz,
        lastAcceptedAtMs = lastAcceptedAtMs,
    )

    companion object {
        const val TARGET_SEND_RATE_HZ: Int = 60
        const val FRAME_PERIOD_MS: Double = 1000.0 / TARGET_SEND_RATE_HZ

        const val MAX_PEERS: Int = 8
        const val DEFAULT_STALE_TIMEOUT_MS: Long = 1_000L
        const val DEFAULT_MAX_EXTRAPOLATION_MS: Long = 200L
        const val DEFAULT_SAMPLE_HISTORY: Int = 4
        const val MAX_SAMPLE_HISTORY: Int = 8
        const val DEFAULT_MAX_EXTRAPOLATION_SPEED: Float = 25f

        const val MAGIC: Int = 0xBA5A
        const val PROTOCOL_VERSION: Int = 1
        const val PEER_ID_BYTES: Int = 16
        const val PACKET_SIZE_BYTES: Int = 92
        const val MAX_COORDINATE: Float = 10_000f
        const val QUATERNION_MIN_NORM: Float = 1e-4f
        const val QUATERNION_MAX_NORM: Float = 1_000f

        const val FLAG_SPEAKING: Int = 1 shl 0
        const val FLAG_MUTED: Int = 1 shl 1
        const val MODE_SHIFT: Int = 2
        const val MODE_MASK: Int = 0b11 shl MODE_SHIFT
        const val RESERVED_FLAGS_MASK: Int = 0xF0

        /** LAN guard for accepted peers: RFC-1918 private subnets + `127.0.0.1`. */
        fun isLanPeer(address: String?): Boolean = LanPeerGuard.isLanAddress(address)

        /** Validates [packet] and throws [AvatarPacketFormatException] on any violation. */
        fun validatePacket(packet: AvatarPosePacket): AvatarPosePacket {
            val error = validationError(packet)
            if (error != null) throw AvatarPacketFormatException(error)
            return packet
        }

        /** Returns a human-readable error for [packet], or null when valid. */
        fun validationErrorOrNull(packet: AvatarPosePacket): String? = validationError(packet)

        private fun validationError(packet: AvatarPosePacket): String? {
            peerIdError(packet.peerId)?.let { return it }
            if (packet.sequenceNum < 0) return "sequenceNum must be >= 0"
            if (packet.timestampMs < 0L) return "timestampMs must be >= 0"
            vec3Error(packet.headPosition, "headPosition")?.let { return it }
            quaternionError(packet.headRotation, "headRotation")?.let { return it }
            vec3Error(packet.leftHandPosition, "leftHandPosition")?.let { return it }
            vec3Error(packet.rightHandPosition, "rightHandPosition")?.let { return it }
            pinchError(packet.leftPinch, "leftPinch")?.let { return it }
            pinchError(packet.rightPinch, "rightPinch")?.let { return it }
            if (packet.mode.code !in 0..3) return "Invalid avatar sync mode code: ${packet.mode.code}"
            return null
        }

        private fun peerIdError(peerId: String): String? {
            if (peerId.isBlank()) return "peerId must not be blank"
            if (peerId.any { it == '\u0000' }) return "peerId must not contain NUL"
            val bytes = peerId.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty()) return "peerId must not be empty"
            if (bytes.size > PEER_ID_BYTES) {
                return "peerId must be at most $PEER_ID_BYTES UTF-8 bytes"
            }
            return null
        }

        private fun vec3Error(vector: AvatarVec3, name: String): String? {
            if (!vector.isFinite()) return "$name must contain only finite values"
            if (abs(vector.x) > MAX_COORDINATE ||
                abs(vector.y) > MAX_COORDINATE ||
                abs(vector.z) > MAX_COORDINATE
            ) {
                return "$name exceeds max coordinate $MAX_COORDINATE"
            }
            return null
        }

        private fun quaternionError(quaternion: AvatarQuaternion, name: String): String? {
            if (!quaternion.isFinite()) return "$name must contain only finite values"
            val norm = quaternion.norm()
            if (!norm.isFinite() || norm < QUATERNION_MIN_NORM) {
                return "$name must be a non-zero quaternion"
            }
            if (norm > QUATERNION_MAX_NORM) return "$name norm is implausibly large"
            return null
        }

        private fun pinchError(pinch: Float, name: String): String? {
            if (!pinch.isFinite()) return "$name must be finite"
            if (pinch < 0f || pinch > 1f) return "$name must be in 0..1"
            return null
        }

        /**
         * Encodes [packet] into a fixed [PACKET_SIZE_BYTES]-byte big-endian
         * frame. Rejects NaN/Infinity, out-of-range pinches, invalid peer ids
         * and negative sequence/timestamps.
         */
        fun encodePacket(packet: AvatarPosePacket): ByteArray {
            validationError(packet)?.let { throw AvatarPacketFormatException(it) }
            val buffer = ByteBuffer.allocate(PACKET_SIZE_BYTES).order(ByteOrder.BIG_ENDIAN)
            buffer.putShort(MAGIC.toShort())
            buffer.put(PROTOCOL_VERSION.toByte())
            var flags = 0
            if (packet.speaking) flags = flags or FLAG_SPEAKING
            if (packet.muted) flags = flags or FLAG_MUTED
            flags = flags or ((packet.mode.code shl MODE_SHIFT) and MODE_MASK)
            buffer.put(flags.toByte())
            buffer.putInt(packet.sequenceNum)
            buffer.putLong(packet.timestampMs)
            buffer.put(encodePeerId(packet.peerId))
            putVec3(buffer, packet.headPosition)
            putQuaternion(buffer, packet.headRotation)
            putVec3(buffer, packet.leftHandPosition)
            buffer.putFloat(packet.leftPinch)
            putVec3(buffer, packet.rightHandPosition)
            buffer.putFloat(packet.rightPinch)
            return buffer.array()
        }

        /**
         * Decodes a fixed-size wire frame. Throws [AvatarPacketFormatException]
         * for bad magic/version/length, reserved flag bits, invalid UTF-8 peer
         * ids and any non-finite or out-of-range numeric field.
         */
        fun decodePacket(bytes: ByteArray): AvatarPosePacket {
            if (bytes.size != PACKET_SIZE_BYTES) {
                throw AvatarPacketFormatException(
                    "Avatar packet must be exactly $PACKET_SIZE_BYTES bytes, got ${bytes.size}",
                )
            }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val magic = buffer.short.toInt() and 0xFFFF
            if (magic != MAGIC) {
                throw AvatarPacketFormatException(
                    "Bad avatar packet magic: 0x${magic.toString(16)}",
                )
            }
            val version = buffer.get().toInt() and 0xFF
            if (version != PROTOCOL_VERSION) {
                throw AvatarPacketFormatException("Unsupported avatar packet version: $version")
            }
            val flags = buffer.get().toInt() and 0xFF
            if ((flags and RESERVED_FLAGS_MASK) != 0) {
                throw AvatarPacketFormatException("Reserved avatar flag bits must be zero")
            }
            val mode = AvatarSyncMode.fromCode((flags and MODE_MASK) ushr MODE_SHIFT)
                ?: throw AvatarPacketFormatException("Unknown avatar mode bits")
            val sequenceNum = buffer.int
            val timestampMs = buffer.long
            val peerIdBytes = ByteArray(PEER_ID_BYTES)
            buffer.get(peerIdBytes)
            val peerId = decodePeerId(peerIdBytes)
            val headPosition = readVec3(buffer)
            val headRotation = readQuaternion(buffer)
            val leftHandPosition = readVec3(buffer)
            val leftPinch = buffer.float
            val rightHandPosition = readVec3(buffer)
            val rightPinch = buffer.float
            val packet = AvatarPosePacket(
                peerId = peerId,
                sequenceNum = sequenceNum,
                timestampMs = timestampMs,
                headPosition = headPosition,
                headRotation = headRotation,
                leftHandPosition = leftHandPosition,
                leftPinch = leftPinch,
                rightHandPosition = rightHandPosition,
                rightPinch = rightPinch,
                speaking = (flags and FLAG_SPEAKING) != 0,
                muted = (flags and FLAG_MUTED) != 0,
                mode = mode,
            )
            validationError(packet)?.let { throw AvatarPacketFormatException(it) }
            return packet
        }

        /** Decodes [bytes], returning null instead of throwing on malformed input. */
        fun decodePacketOrNull(bytes: ByteArray): AvatarPosePacket? =
            runCatching { decodePacket(bytes) }.getOrNull()

        private fun encodePeerId(peerId: String): ByteArray {
            val encoded = peerId.toByteArray(Charsets.UTF_8)
            val out = ByteArray(PEER_ID_BYTES)
            System.arraycopy(encoded, 0, out, 0, encoded.size)
            return out
        }

        private fun decodePeerId(raw: ByteArray): String {
            var length = raw.size
            var sawPadding = false
            for (i in raw.indices) {
                if (raw[i] == 0.toByte()) {
                    if (!sawPadding) {
                        length = i
                        sawPadding = true
                    }
                } else if (sawPadding) {
                    throw AvatarPacketFormatException("Non-zero byte after peerId padding")
                }
            }
            if (length == 0) throw AvatarPacketFormatException("peerId is empty")
            val text = String(raw, 0, length, Charsets.UTF_8)
            val roundTrip = text.toByteArray(Charsets.UTF_8)
            if (roundTrip.size != length || !roundTrip.contentEquals(raw.copyOf(length))) {
                throw AvatarPacketFormatException("peerId is not valid UTF-8")
            }
            peerIdError(text)?.let { throw AvatarPacketFormatException(it) }
            return text
        }

        private fun putVec3(buffer: ByteBuffer, vector: AvatarVec3) {
            buffer.putFloat(vector.x)
            buffer.putFloat(vector.y)
            buffer.putFloat(vector.z)
        }

        private fun putQuaternion(buffer: ByteBuffer, quaternion: AvatarQuaternion) {
            buffer.putFloat(quaternion.x)
            buffer.putFloat(quaternion.y)
            buffer.putFloat(quaternion.z)
            buffer.putFloat(quaternion.w)
        }

        private fun readVec3(buffer: ByteBuffer): AvatarVec3 =
            AvatarVec3(buffer.float, buffer.float, buffer.float)

        private fun readQuaternion(buffer: ByteBuffer): AvatarQuaternion =
            AvatarQuaternion(buffer.float, buffer.float, buffer.float, buffer.float)

        /** Convenience SLERP exposed for callers/tests. */
        fun slerp(
            from: AvatarQuaternion,
            to: AvatarQuaternion,
            alpha: Float,
        ): AvatarQuaternion = AvatarQuaternion.slerp(from, to, alpha)
    }
}
