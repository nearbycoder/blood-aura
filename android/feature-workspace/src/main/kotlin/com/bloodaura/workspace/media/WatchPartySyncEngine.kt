package com.bloodaura.workspace.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

// ---------------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------------

/** Authority role inside a watch-party room. */
@Serializable
enum class WatchPartyRole(val wire: String) {
    @SerialName("host")
    HOST("host"),

    @SerialName("guest")
    GUEST("guest"),
    ;

    val isHost: Boolean get() = this == HOST

    companion object {
        fun fromWire(raw: String?): WatchPartyRole? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * One XREAL Aura headset participating in a watch party.
 *
 * [clockOffsetMs] is the NTP-style estimate of `hostClock - localClock`,
 * [roundTripMs] is the median-filtered round-trip latency, and [driftMs] is
 * the last measured `localPlayback - hostPlayback` error.
 */
@Serializable
data class WatchPartyPeer(
    val peerId: String = "",
    val displayName: String = "",
    val role: WatchPartyRole = WatchPartyRole.GUEST,
    val deviceLabel: String = "XREAL Aura",
    val isOnline: Boolean = true,
    val isReady: Boolean = false,
    val joinedAtMillis: Long = 0L,
    val lastSeenAtMillis: Long = 0L,
    val clockOffsetMs: Double = 0.0,
    val roundTripMs: Double = 0.0,
    val driftMs: Double = 0.0,
) {
    val isHost: Boolean get() = role.isHost
}

/** Status of a pause/resume consensus ballot. */
@Serializable
enum class ConsensusStatus(val wire: String) {
    @SerialName("open")
    OPEN("open"),

    @SerialName("approved")
    APPROVED("approved"),

    @SerialName("rejected")
    REJECTED("rejected"),

    @SerialName("expired")
    EXPIRED("expired"),
    ;

    val isOpen: Boolean get() = this == OPEN
    val isResolved: Boolean get() = this != OPEN

    companion object {
        fun fromWire(raw: String?): ConsensusStatus? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * A pause ([targetPlaying] = false) or resume (true) ballot that must gather a
 * strict majority of online peers before playback flips.
 */
@Serializable
data class PauseConsensusProposal(
    val proposalId: String = "",
    val roomId: String = "",
    val proposerId: String = "",
    val targetPlaying: Boolean = false,
    val quorum: Int = 1,
    val approvals: List<String> = emptyList(),
    val rejections: List<String> = emptyList(),
    val status: ConsensusStatus = ConsensusStatus.OPEN,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
    val expiresAtMillis: Long = 0L,
) {
    val isOpen: Boolean get() = status.isOpen

    val totalVotes: Int get() = approvals.size + rejections.size

    fun hasVoted(peerId: String): Boolean = peerId in approvals || peerId in rejections

    fun isExpiredAt(nowMillis: Long): Boolean = expiresAtMillis > 0L && nowMillis >= expiresAtMillis
}

/**
 * Shared watch-party room snapshot. Playback is anchored as
 * [positionMs] at [anchorHostMillis] on the host clock; clients extrapolate
 * `positionMs + (hostNow - anchorHostMillis) * playbackRate` while playing.
 */
@Serializable
data class WatchPartyRoom(
    val roomId: String = "",
    val roomCode: String = "",
    val title: String = "Watch Party",
    val mediaId: String = "",
    val hostPeerId: String = "",
    val peers: List<WatchPartyPeer> = emptyList(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val anchorHostMillis: Long = 0L,
    val playbackRate: Float = 1f,
    val proposal: PauseConsensusProposal? = null,
    val revision: Long = 0L,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val host: WatchPartyPeer? get() = peer(hostPeerId)

    val onlinePeers: List<WatchPartyPeer> get() = peers.filter { it.isOnline }

    val guestCount: Int get() = peers.count { it.role == WatchPartyRole.GUEST }

    val majorityQuorum: Int get() = max(1, onlinePeers.size / 2 + 1)

    fun peer(peerId: String?): WatchPartyPeer? = if (peerId == null) null else peers.firstOrNull { it.peerId == peerId }

    fun hasPeer(peerId: String): Boolean = peers.any { it.peerId == peerId }

    /** Extrapolated playback position on the host timeline. Never negative. */
    fun hostPositionAt(hostNowMillis: Long): Long {
        val base = positionMs.coerceAtLeast(0L)
        if (!isPlaying) return base
        val elapsed = (hostNowMillis - anchorHostMillis).coerceAtLeast(0L)
        val advance = (elapsed.toDouble() * playbackRate.toDouble()).roundToLong()
        return (base + advance).coerceAtLeast(0L)
    }
}

/**
 * NTP-style four-timestamp sync exchange. A ping fills [clientSentAtMillis];
 * the host turns it into a pong by stamping [hostReceivedAtMillis] and
 * [hostSentAtMillis] and echoing its current playback position.
 */
@Serializable
data class SyncHeartbeat(
    val senderId: String = "",
    val sequence: Long = 0L,
    val clientSentAtMillis: Long = 0L,
    val hostReceivedAtMillis: Long? = null,
    val hostSentAtMillis: Long? = null,
    val isPong: Boolean = false,
    val playbackPositionMs: Long? = null,
    val playbackPlaying: Boolean? = null,
    val playbackRate: Float? = null,
    val revision: Long = 0L,
) {
    fun toClockSample(clientReceivedAtMillis: Long): ClockSyncSample? {
        if (!isPong) return null
        val t1 = hostReceivedAtMillis ?: return null
        val t2 = hostSentAtMillis ?: return null
        return ClockSyncSample(
            clientSentAtMillis = clientSentAtMillis,
            hostReceivedAtMillis = t1,
            hostSentAtMillis = t2,
            clientReceivedAtMillis = clientReceivedAtMillis,
        )
    }
}

/** Glyph shown in a spatial reaction burst floating in the theater. */
@Serializable
enum class ReactionKind(val wire: String, val glyph: String, val label: String) {
    @SerialName("heart")
    HEART("heart", "\u2764\uFE0F", "Love it"),

    @SerialName("laugh")
    LAUGH("laugh", "\uD83D\uDE02", "Laugh"),

    @SerialName("fire")
    FIRE("fire", "\uD83D\uDD25", "Fire"),

    @SerialName("shock")
    SHOCK("shock", "\uD83D\uDE31", "Shock"),

    @SerialName("popcorn")
    POPCORN("popcorn", "\uD83C\uDF7F", "Popcorn"),

    @SerialName("sparkle")
    SPARKLE("sparkle", "\u2728", "Sparkle"),
    ;

    companion object {
        fun fromWire(raw: String?): ReactionKind? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** A synchronized spatial emoji burst anchored in the viewer's theater. */
@Serializable
data class SpatialReactionBurst(
    val id: String = "",
    val roomId: String = "",
    val senderId: String = "",
    val senderDisplayName: String = "",
    val kind: ReactionKind = ReactionKind.HEART,
    val glyph: String = kind.glyph,
    val intensity: Float = 1f,
    val count: Int = 1,
    val emittedAtHostMillis: Long = 0L,
    val expiresAtHostMillis: Long = 0L,
    val anchorYawDeg: Float = 0f,
    val anchorPitchDeg: Float = 0f,
    val anchorDistanceMeters: Float = 2.4f,
    val sequence: Long = 0L,
) {
    fun isActiveAtHostMillis(hostNowMillis: Long): Boolean =
        hostNowMillis >= emittedAtHostMillis && (expiresAtHostMillis <= 0L || hostNowMillis < expiresAtHostMillis)
}

// ---------------------------------------------------------------------------
// NTP-style clock offset estimator
// ---------------------------------------------------------------------------

/** One four-timestamp NTP exchange. Timestamps 0/3 are local, 1/2 are host. */
data class ClockSyncSample(
    val clientSentAtMillis: Long,
    val hostReceivedAtMillis: Long,
    val hostSentAtMillis: Long,
    val clientReceivedAtMillis: Long,
) {
    /** `(t3 - t0) - (t2 - t1)`: total network + host processing time. */
    val roundTripMs: Double
        get() = ((clientReceivedAtMillis - clientSentAtMillis) - (hostSentAtMillis - hostReceivedAtMillis)).toDouble()

    /** NTP offset `hostClock - localClock = ((t1 - t0) + (t2 - t3)) / 2`. */
    val offsetMs: Double
        get() = ((hostReceivedAtMillis - clientSentAtMillis).toDouble() +
            (hostSentAtMillis - clientReceivedAtMillis).toDouble()) / 2.0

    val isValid: Boolean
        get() = clientReceivedAtMillis >= clientSentAtMillis &&
            hostSentAtMillis >= hostReceivedAtMillis &&
            roundTripMs >= 0.0
}

/** Result of filtering buffered NTP exchanges. */
data class ClockOffsetEstimate(
    val offsetMs: Double = 0.0,
    val roundTripMs: Double = 0.0,
    val usedSamples: Int = 0,
    val bufferedSamples: Int = 0,
) {
    val hasEstimate: Boolean get() = usedSamples > 0
}

/**
 * Robust NTP-style clock-offset estimator.
 *
 * Samples with invalid timestamp ordering or negative RTT are dropped. The
 * remaining window is median-filtered on RTT first (spike samples above the
 * median RTT are discarded), then the offset is the median of the surviving
 * low-latency samples. This rejects congestion spikes without being pulled by
 * a single outlier.
 */
class NtpClockOffsetEstimator(private val windowSize: Int = DEFAULT_WINDOW_SIZE) {
    private val samples = ArrayDeque<ClockSyncSample>()
    private var latestEstimate: ClockOffsetEstimate = ClockOffsetEstimate()

    init {
        require(windowSize > 0) { "windowSize must be positive" }
    }

    val estimatedOffsetMs: Double get() = latestEstimate.offsetMs

    val estimatedRoundTripMs: Double get() = latestEstimate.roundTripMs

    val hasEstimate: Boolean get() = latestEstimate.hasEstimate

    val sampleCount: Int get() = samples.size

    fun addSample(sample: ClockSyncSample): Boolean {
        if (!sample.isValid) return false
        samples.addLast(sample)
        while (samples.size > windowSize) samples.removeFirst()
        latestEstimate = computeEstimate()
        return true
    }

    fun addSample(
        clientSentAtMillis: Long,
        hostReceivedAtMillis: Long,
        hostSentAtMillis: Long,
        clientReceivedAtMillis: Long,
    ): Boolean = addSample(
        ClockSyncSample(
            clientSentAtMillis = clientSentAtMillis,
            hostReceivedAtMillis = hostReceivedAtMillis,
            hostSentAtMillis = hostSentAtMillis,
            clientReceivedAtMillis = clientReceivedAtMillis,
        ),
    )

    fun add(pong: SyncHeartbeat, clientReceivedAtMillis: Long): Boolean {
        val sample = pong.toClockSample(clientReceivedAtMillis) ?: return false
        return addSample(sample)
    }

    fun estimate(): ClockOffsetEstimate = latestEstimate

    fun reset() {
        samples.clear()
        latestEstimate = ClockOffsetEstimate()
    }

    private fun computeEstimate(): ClockOffsetEstimate {
        if (samples.isEmpty()) return ClockOffsetEstimate()
        val rtts = samples.map { it.roundTripMs }
        val medianRtt = median(rtts)
        val filtered = samples.filter { it.roundTripMs <= medianRtt + 1e-6 }
        val usable = if (filtered.isEmpty()) samples.toList() else filtered
        val medianOffset = median(usable.map { it.offsetMs })
        val filteredRtt = median(usable.map { it.roundTripMs })
        return ClockOffsetEstimate(
            offsetMs = medianOffset,
            roundTripMs = filteredRtt,
            usedSamples = usable.size,
            bufferedSamples = samples.size,
        )
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE: Int = 11

        internal fun median(values: List<Double>): Double {
            if (values.isEmpty()) return 0.0
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }
}

// ---------------------------------------------------------------------------
// Drift controller
// ---------------------------------------------------------------------------

@Serializable
enum class DriftCorrectionMode(val wire: String) {
    @SerialName("locked")
    LOCKED("locked"),

    @SerialName("rate_nudge")
    RATE_NUDGE("rate_nudge"),

    @SerialName("hard_seek")
    HARD_SEEK("hard_seek"),
}

/** Decision returned by [DriftController.correct]. */
data class DriftCorrection(
    val driftMs: Double = 0.0,
    val mode: DriftCorrectionMode = DriftCorrectionMode.LOCKED,
    val targetPlaybackRate: Float = 1f,
    val seekToPositionMs: Long? = null,
    val targetPositionMs: Long = 0L,
    val isPlaying: Boolean = true,
) {
    val isWithinTolerance: Boolean get() = abs(driftMs) < DriftController.DRIFT_TOLERANCE_MS
}

/**
 * Sub-40 ms sync controller.
 *
 * - `|drift| < 40 ms`: locked, playback rate 1.0.
 * - `40 ms < |drift| < 500 ms`: smooth rate nudge clamped to `0.97..1.03`
 *   (ahead => slower, behind => faster), converging within a few seconds.
 * - `|drift| >= 500 ms`: hard seek to the host target, rate 1.0.
 *
 * Drift is signed `localPosition - hostPosition`. Rate nudging only applies
 * while playing; a paused stream that is within 500 ms is simply locked.
 */
object DriftController {
    const val DRIFT_TOLERANCE_MS: Double = 40.0
    const val HARD_SEEK_THRESHOLD_MS: Double = 500.0
    const val MIN_PLAYBACK_RATE: Float = 0.97f
    const val MAX_PLAYBACK_RATE: Float = 1.03f
    const val RATE_CONVERGENCE_WINDOW_MS: Double = 4_000.0

    fun correct(
        driftMs: Double,
        targetPositionMs: Long = 0L,
        isPlaying: Boolean = true,
    ): DriftCorrection {
        val safeTarget = targetPositionMs.coerceAtLeast(0L)
        if (driftMs.isNaN() || driftMs.isInfinite()) {
            return DriftCorrection(
                driftMs = 0.0,
                mode = DriftCorrectionMode.LOCKED,
                targetPlaybackRate = 1f,
                targetPositionMs = safeTarget,
                isPlaying = isPlaying,
            )
        }
        val magnitude = abs(driftMs)
        if (magnitude >= HARD_SEEK_THRESHOLD_MS) {
            return DriftCorrection(
                driftMs = driftMs,
                mode = DriftCorrectionMode.HARD_SEEK,
                targetPlaybackRate = 1f,
                seekToPositionMs = safeTarget,
                targetPositionMs = safeTarget,
                isPlaying = isPlaying,
            )
        }
        if (magnitude < DRIFT_TOLERANCE_MS || !isPlaying) {
            return DriftCorrection(
                driftMs = driftMs,
                mode = DriftCorrectionMode.LOCKED,
                targetPlaybackRate = 1f,
                targetPositionMs = safeTarget,
                isPlaying = isPlaying,
            )
        }
        val rawRate = 1.0 - (driftMs / RATE_CONVERGENCE_WINDOW_MS)
        val clamped = rawRate.coerceIn(MIN_PLAYBACK_RATE.toDouble(), MAX_PLAYBACK_RATE.toDouble()).toFloat()
        return DriftCorrection(
            driftMs = driftMs,
            mode = DriftCorrectionMode.RATE_NUDGE,
            targetPlaybackRate = clamped,
            targetPositionMs = safeTarget,
            isPlaying = isPlaying,
        )
    }
}

// ---------------------------------------------------------------------------
// Wire protocol
// ---------------------------------------------------------------------------

/** Typed wire messages exchanged between watch-party peers. */
@Serializable
sealed class WatchPartyMessage {
    abstract val roomId: String
    abstract val senderId: String
}

@Serializable
@SerialName("heartbeat")
data class HeartbeatMessage(
    override val roomId: String,
    override val senderId: String,
    val heartbeat: SyncHeartbeat,
) : WatchPartyMessage()

@Serializable
@SerialName("room_state")
data class RoomStateMessage(
    override val roomId: String,
    override val senderId: String,
    val room: WatchPartyRoom,
    val sentAtHostMillis: Long = 0L,
) : WatchPartyMessage()

@Serializable
@SerialName("playback_command")
data class PlaybackCommandMessage(
    override val roomId: String,
    override val senderId: String,
    val isPlaying: Boolean,
    val positionMs: Long,
    val playbackRate: Float = 1f,
    val sentAtHostMillis: Long = 0L,
    val revision: Long = 0L,
) : WatchPartyMessage()

@Serializable
@SerialName("consensus_proposal")
data class ConsensusProposalMessage(
    override val roomId: String,
    override val senderId: String,
    val proposal: PauseConsensusProposal,
) : WatchPartyMessage()

@Serializable
@SerialName("consensus_vote")
data class ConsensusVoteMessage(
    override val roomId: String,
    override val senderId: String,
    val proposalId: String,
    val approve: Boolean,
    val sentAtHostMillis: Long = 0L,
) : WatchPartyMessage()

@Serializable
@SerialName("host_handoff")
data class HostHandoffMessage(
    override val roomId: String,
    override val senderId: String,
    val fromHostId: String,
    val toHostId: String,
    val effectiveAtHostMillis: Long = 0L,
    val revision: Long = 0L,
) : WatchPartyMessage()

@Serializable
@SerialName("reaction")
data class ReactionMessage(
    override val roomId: String,
    override val senderId: String,
    val reaction: SpatialReactionBurst,
) : WatchPartyMessage()

/** JSON codec for [WatchPartyMessage] envelopes. */
object WatchPartyMessageCodec {
    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = false
        classDiscriminator = "kind"
    }

    fun encode(message: WatchPartyMessage): String = json.encodeToString(message)

    fun decode(raw: String): WatchPartyMessage = json.decodeFromString(raw)

    fun decodeOrNull(raw: String): WatchPartyMessage? =
        runCatching { decode(raw) }.getOrNull()
}

// ---------------------------------------------------------------------------
// Engine
// ---------------------------------------------------------------------------

/** Local player state controlled by the drift loop on this device. */
data class LocalPlaybackState(
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val anchorLocalMillis: Long = 0L,
    val playbackRate: Float = 1f,
) {
    fun positionAt(localNowMillis: Long): Long {
        val base = positionMs.coerceAtLeast(0L)
        if (!isPlaying) return base
        val elapsed = (localNowMillis - anchorLocalMillis).coerceAtLeast(0L)
        return (base + (elapsed.toDouble() * playbackRate.toDouble()).roundToLong()).coerceAtLeast(0L)
    }
}

/** Observable snapshot of the sync engine. */
data class WatchPartySyncState(
    val rooms: Map<String, WatchPartyRoom> = emptyMap(),
    val activeRoomId: String? = null,
    val localPeerId: String = "",
    val localPlayback: Map<String, LocalPlaybackState> = emptyMap(),
    val activeReactions: List<SpatialReactionBurst> = emptyList(),
    val clockOffsetMs: Double = 0.0,
    val roundTripMs: Double = 0.0,
    val lastDriftCorrection: DriftCorrection? = null,
    val nextSequence: Long = 1L,
    val nextReactionSequence: Long = 1L,
) {
    val activeRoom: WatchPartyRoom? get() = activeRoomId?.let { rooms[it] }
}

/** Outcome of feeding a host pong into the drift loop. */
data class HeartbeatSyncResult(
    val clockOffsetMs: Double,
    val roundTripMs: Double,
    val estimatedHostTimeMs: Long,
    val hostTargetPositionMs: Long,
    val localPositionMs: Long,
    val driftMs: Double,
    val correction: DriftCorrection,
    val room: WatchPartyRoom,
)

/**
 * Multi-user spatial watch-party sync engine for XREAL Aura.
 *
 * Owns watch-party rooms, NTP-style clock estimation, heartbeat ping/pong
 * handling, the sub-40 ms drift loop, majority-vote pause/resume consensus,
 * host handoff + disconnect election, spatial reaction bursts and JSON wire
 * encoding.
 */
class WatchPartySyncEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val estimator = NtpClockOffsetEstimator()
    private val mutableState = MutableStateFlow(WatchPartySyncState())

    val state: StateFlow<WatchPartySyncState> get() = mutableState.asStateFlow()

    val clockOffsetMs: Double get() = estimator.estimatedOffsetMs

    val roundTripMs: Double get() = estimator.estimatedRoundTripMs

    fun room(roomId: String): WatchPartyRoom? = mutableState.value.rooms[roomId]

    // -- Room membership -----------------------------------------------------

    fun createRoom(
        roomId: String,
        title: String = "Watch Party",
        hostPeerId: String,
        hostDisplayName: String = hostPeerId,
        mediaId: String = "",
        nowMillis: Long = clock(),
    ): WatchPartyRoom {
        val host = WatchPartyPeer(
            peerId = hostPeerId,
            displayName = hostDisplayName,
            role = WatchPartyRole.HOST,
            isOnline = true,
            isReady = true,
            joinedAtMillis = nowMillis,
            lastSeenAtMillis = nowMillis,
        )
        val room = WatchPartyRoom(
            roomId = roomId,
            roomCode = roomCodeFor(roomId),
            title = title,
            mediaId = mediaId,
            hostPeerId = hostPeerId,
            peers = listOf(host),
            revision = 1L,
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        )
        mutateState { current ->
            current.copy(
                rooms = current.rooms + (roomId to room),
                activeRoomId = current.activeRoomId ?: roomId,
                localPeerId = current.localPeerId.ifBlank { hostPeerId },
            )
        }
        return room
    }

    fun joinPeer(
        roomId: String,
        peerId: String,
        displayName: String = peerId,
        nowMillis: Long = clock(),
    ): WatchPartyRoom? {
        val current = room(roomId) ?: return null
        val existing = current.peer(peerId)
        val updatedPeer = if (existing != null) {
            existing.copy(
                displayName = displayName.ifBlank { existing.displayName },
                isOnline = true,
                lastSeenAtMillis = nowMillis,
            )
        } else {
            WatchPartyPeer(
                peerId = peerId,
                displayName = displayName,
                role = WatchPartyRole.GUEST,
                isOnline = true,
                joinedAtMillis = nowMillis,
                lastSeenAtMillis = nowMillis,
            )
        }
        val peers = if (existing != null) {
            current.peers.map { if (it.peerId == peerId) updatedPeer else it }
        } else {
            current.peers + updatedPeer
        }
        return putRoom(
            current.copy(
                peers = peers,
                revision = current.revision + 1,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    fun setPeerReady(
        roomId: String,
        peerId: String,
        ready: Boolean,
        nowMillis: Long = clock(),
    ): WatchPartyRoom? {
        val current = room(roomId) ?: return null
        if (!current.hasPeer(peerId)) return null
        val peers = current.peers.map { peer ->
            if (peer.peerId == peerId) peer.copy(isReady = ready, lastSeenAtMillis = nowMillis) else peer
        }
        return putRoom(
            current.copy(
                peers = peers,
                revision = current.revision + 1,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    fun setLocalPeerId(peerId: String) {
        mutateState { it.copy(localPeerId = peerId) }
    }

    fun setActiveRoom(roomId: String?): Boolean {
        if (roomId != null && room(roomId) == null) return false
        mutateState { it.copy(activeRoomId = roomId) }
        return true
    }

    // -- Host playback commands ---------------------------------------------

    fun hostUpdatePlayback(
        roomId: String,
        hostPeerId: String,
        isPlaying: Boolean,
        positionMs: Long,
        playbackRate: Float = 1f,
        nowMillis: Long = clock(),
    ): WatchPartyRoom? {
        val current = room(roomId) ?: return null
        if (current.hostPeerId != hostPeerId) return null
        val rate = sanitizePlaybackRate(playbackRate)
        return putRoom(
            current.copy(
                isPlaying = isPlaying,
                positionMs = positionMs.coerceAtLeast(0L),
                anchorHostMillis = nowMillis,
                playbackRate = rate,
                revision = current.revision + 1,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    fun hostSeek(
        roomId: String,
        hostPeerId: String,
        positionMs: Long,
        nowMillis: Long = clock(),
    ): WatchPartyRoom? {
        val current = room(roomId) ?: return null
        if (current.hostPeerId != hostPeerId) return null
        return putRoom(
            current.copy(
                positionMs = positionMs.coerceAtLeast(0L),
                anchorHostMillis = nowMillis,
                revision = current.revision + 1,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    fun hostSetPlaying(
        roomId: String,
        hostPeerId: String,
        isPlaying: Boolean,
        nowMillis: Long = clock(),
    ): WatchPartyRoom? {
        val current = room(roomId) ?: return null
        if (current.hostPeerId != hostPeerId) return null
        val frozenPosition = current.hostPositionAt(nowMillis)
        return putRoom(
            current.copy(
                isPlaying = isPlaying,
                positionMs = frozenPosition,
                anchorHostMillis = nowMillis,
                playbackRate = 1f,
                revision = current.revision + 1,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    // -- Pause / resume consensus -------------------------------------------

    /**
     * Opens a pause/resume ballot. The proposer auto-approves. If a lone peer
     * already satisfies quorum the state flips immediately.
     */
    fun proposePlaybackChange(
        roomId: String,
        proposerId: String,
        targetPlaying: Boolean,
        nowMillis: Long = clock(),
        ttlMs: Long = DEFAULT_PROPOSAL_TTL_MS,
    ): PauseConsensusProposal? {
        val current = room(roomId) ?: return null
        val proposer = current.peer(proposerId) ?: return null
        if (!proposer.isOnline) return null

        var base = current
        val existing = base.proposal
        if (existing != null && existing.isOpen) {
            if (!existing.isExpiredAt(nowMillis)) return null
            base = base.copy(proposal = existing.copy(status = ConsensusStatus.EXPIRED, updatedAtMillis = nowMillis))
        }

        val quorum = base.majorityQuorum
        val proposal = PauseConsensusProposal(
            proposalId = "$roomId-p-${base.revision + 1}-$nowMillis",
            roomId = roomId,
            proposerId = proposerId,
            targetPlaying = targetPlaying,
            quorum = quorum,
            approvals = listOf(proposerId),
            rejections = emptyList(),
            status = ConsensusStatus.OPEN,
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
            expiresAtMillis = nowMillis + ttlMs.coerceAtLeast(0L),
        )
        val resolved = if (proposal.approvals.size >= proposal.quorum) {
            proposal.copy(status = ConsensusStatus.APPROVED, updatedAtMillis = nowMillis)
        } else {
            proposal
        }
        val withProposal = base.copy(
            proposal = resolved,
            revision = base.revision + 1,
            updatedAtMillis = nowMillis,
        )
        val result = if (resolved.status == ConsensusStatus.APPROVED) {
            applyPlaybackDecision(withProposal, resolved.targetPlaying, nowMillis)
        } else {
            withProposal
        }
        putRoom(result)
        return resolved
    }

    /**
     * Casts a ballot on an open proposal. Returns the updated proposal, or
     * null when the room/voter/ballot is invalid or the voter already voted.
     * An expired proposal is returned with [ConsensusStatus.EXPIRED].
     */
    fun castVote(
        roomId: String,
        voterId: String,
        proposalId: String,
        approve: Boolean,
        nowMillis: Long = clock(),
    ): PauseConsensusProposal? {
        val current = room(roomId) ?: return null
        val proposal = current.proposal ?: return null
        if (proposal.proposalId != proposalId) return null
        if (!proposal.isOpen) return proposal
        val voter = current.peer(voterId) ?: return null
        if (!voter.isOnline) return null
        if (proposal.hasVoted(voterId)) return null

        if (proposal.isExpiredAt(nowMillis)) {
            val expired = proposal.copy(status = ConsensusStatus.EXPIRED, updatedAtMillis = nowMillis)
            putRoom(current.copy(proposal = expired, revision = current.revision + 1, updatedAtMillis = nowMillis))
            return expired
        }

        val approvals = if (approve) proposal.approvals + voterId else proposal.approvals
        val rejections = if (!approve) proposal.rejections + voterId else proposal.rejections
        val newStatus = when {
            approvals.size >= proposal.quorum -> ConsensusStatus.APPROVED
            rejections.size >= proposal.quorum -> ConsensusStatus.REJECTED
            else -> ConsensusStatus.OPEN
        }
        val updated = proposal.copy(
            approvals = approvals,
            rejections = rejections,
            status = newStatus,
            updatedAtMillis = nowMillis,
        )
        val withProposal = current.copy(
            proposal = updated,
            revision = current.revision + 1,
            updatedAtMillis = nowMillis,
        )
        val result = if (newStatus == ConsensusStatus.APPROVED) {
            applyPlaybackDecision(withProposal, updated.targetPlaying, nowMillis)
        } else {
            withProposal
        }
        putRoom(result)
        return updated
    }

    fun expireProposal(roomId: String, nowMillis: Long = clock()): PauseConsensusProposal? {
        val current = room(roomId) ?: return null
        val proposal = current.proposal ?: return null
        if (!proposal.isOpen) return proposal
        if (!proposal.isExpiredAt(nowMillis)) return proposal
        val expired = proposal.copy(status = ConsensusStatus.EXPIRED, updatedAtMillis = nowMillis)
        putRoom(current.copy(proposal = expired, revision = current.revision + 1, updatedAtMillis = nowMillis))
        return expired
    }

    private fun applyPlaybackDecision(
        room: WatchPartyRoom,
        targetPlaying: Boolean,
        nowMillis: Long,
    ): WatchPartyRoom {
        val position = if (targetPlaying) {
            room.positionMs.coerceAtLeast(0L)
        } else {
            room.hostPositionAt(nowMillis)
        }
        return room.copy(
            isPlaying = targetPlaying,
            positionMs = position,
            anchorHostMillis = nowMillis,
            playbackRate = 1f,
            revision = room.revision + 1,
            updatedAtMillis = nowMillis,
        )
    }

    // -- Host handoff --------------------------------------------------------

    /** Explicit host transfer; only the current host may hand off to an online peer. */
    fun handoffHost(
        roomId: String,
        fromPeerId: String,
        toPeerId: String,
        nowMillis: Long = clock(),
    ): WatchPartyRoom? {
        val current = room(roomId) ?: return null
        if (current.hostPeerId != fromPeerId) return null
        if (fromPeerId == toPeerId) return null
        val target = current.peer(toPeerId) ?: return null
        if (!target.isOnline) return null
        val currentPos = current.hostPositionAt(nowMillis)
        val peers = current.peers.map { peer ->
            when (peer.peerId) {
                fromPeerId -> peer.copy(role = WatchPartyRole.GUEST, lastSeenAtMillis = nowMillis)
                toPeerId -> peer.copy(role = WatchPartyRole.HOST, isReady = true, lastSeenAtMillis = nowMillis)
                else -> peer
            }
        }
        return putRoom(
            current.copy(
                hostPeerId = toPeerId,
                peers = peers,
                positionMs = currentPos,
                anchorHostMillis = nowMillis,
                playbackRate = 1f,
                revision = current.revision + 1,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    /**
     * Marks a peer offline. If it was the host, the next host is elected
     * deterministically: earliest joined online peer, ties broken by peerId.
     */
    fun disconnectPeer(
        roomId: String,
        peerId: String,
        nowMillis: Long = clock(),
    ): WatchPartyRoom? {
        val current = room(roomId) ?: return null
        if (!current.hasPeer(peerId)) return null
        var peers = current.peers.map { peer ->
            if (peer.peerId == peerId) peer.copy(isOnline = false, lastSeenAtMillis = nowMillis) else peer
        }
        val needsElection = current.hostPeerId == peerId
        var newHostId = current.hostPeerId
        if (needsElection) {
            val successor = peers
                .filter { it.isOnline }
                .sortedWith(compareBy<WatchPartyPeer> { it.joinedAtMillis }.thenBy { it.peerId })
                .firstOrNull()
            newHostId = successor?.peerId ?: ""
            peers = peers.map { peer ->
                when {
                    successor == null -> peer.copy(role = WatchPartyRole.GUEST)
                    peer.peerId == successor.peerId -> peer.copy(role = WatchPartyRole.HOST)
                    else -> peer.copy(role = WatchPartyRole.GUEST)
                }
            }
        }
        return putRoom(
            current.copy(
                hostPeerId = newHostId,
                peers = peers,
                revision = current.revision + 1,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    // -- Heartbeats + NTP clock sync + drift loop ---------------------------

    /** Creates a client ping stamped with the local send time. */
    fun createPing(
        localPeerId: String,
        localNowMillis: Long = clock(),
    ): SyncHeartbeat {
        var sequence = 0L
        mutateState { current ->
            sequence = current.nextSequence
            current.copy(nextSequence = current.nextSequence + 1L)
        }
        return SyncHeartbeat(
            senderId = localPeerId,
            sequence = sequence,
            clientSentAtMillis = localNowMillis,
            isPong = false,
        )
    }

    /** Host reply: stamps t1/t2 and returns its playback anchor at [nowMillis]. */
    fun respondToPing(
        roomId: String,
        hostPeerId: String,
        ping: SyncHeartbeat,
        nowMillis: Long = clock(),
        processingDelayMs: Long = 0L,
    ): SyncHeartbeat? {
        val current = room(roomId) ?: return null
        if (current.hostPeerId != hostPeerId) return null
        if (ping.isPong) return null
        val receivedAt = nowMillis
        val sentAt = nowMillis + processingDelayMs.coerceAtLeast(0L)
        return SyncHeartbeat(
            senderId = hostPeerId,
            sequence = ping.sequence,
            clientSentAtMillis = ping.clientSentAtMillis,
            hostReceivedAtMillis = receivedAt,
            hostSentAtMillis = sentAt,
            isPong = true,
            playbackPositionMs = current.hostPositionAt(sentAt),
            playbackPlaying = current.isPlaying,
            playbackRate = current.playbackRate,
            revision = current.revision,
        )
    }

    /**
     * Guest-side pong ingestion: feeds the NTP estimator, computes target
     * playback on the host timeline, measures drift against local playback,
     * runs the drift controller and applies the correction locally.
     */
    fun applyHeartbeatPong(
        roomId: String,
        localPeerId: String,
        pong: SyncHeartbeat,
        localReceivedAtMillis: Long = clock(),
        localPositionOverrideMs: Long? = null,
    ): HeartbeatSyncResult? {
        val current = room(roomId) ?: return null
        if (!pong.isPong) return null
        val sample = pong.toClockSample(localReceivedAtMillis) ?: return null
        if (!estimator.addSample(sample)) return null

        val offset = estimator.estimatedOffsetMs
        val rtt = estimator.estimatedRoundTripMs
        val hostT2 = pong.hostSentAtMillis ?: return null
        val estimatedHostTime = localReceivedAtMillis + offset
        val hostNow = estimatedHostTime.roundToLong()

        val playing = pong.playbackPlaying ?: current.isPlaying
        val rate = sanitizePlaybackRate(pong.playbackRate ?: current.playbackRate)
        val pongPosition = (pong.playbackPositionMs ?: current.positionMs).coerceAtLeast(0L)
        val elapsedSinceHostSend = hostNow - hostT2
        val hostTarget = if (playing) {
            (pongPosition + (elapsedSinceHostSend.toDouble() * rate.toDouble()).roundToLong()).coerceAtLeast(0L)
        } else {
            pongPosition
        }

        val snapshot = mutableState.value
        val localPlayback = snapshot.localPlayback[roomId]
        val localPosition = localPositionOverrideMs
            ?: localPlayback?.positionAt(localReceivedAtMillis)
            ?: current.hostPositionAt(hostNow)
        val driftMs = localPosition.toDouble() - hostTarget.toDouble()
        val correction = DriftController.correct(driftMs, hostTarget, playing)

        val correctedLocal = when (correction.mode) {
            DriftCorrectionMode.HARD_SEEK -> LocalPlaybackState(
                isPlaying = playing,
                positionMs = correction.seekToPositionMs ?: hostTarget,
                anchorLocalMillis = localReceivedAtMillis,
                playbackRate = 1f,
            )

            DriftCorrectionMode.RATE_NUDGE,
            DriftCorrectionMode.LOCKED,
            -> LocalPlaybackState(
                isPlaying = playing,
                positionMs = localPosition.coerceAtLeast(0L),
                anchorLocalMillis = localReceivedAtMillis,
                playbackRate = correction.targetPlaybackRate,
            )
        }

        val revisedRoom = if (pong.revision >= current.revision) {
            current.copy(
                isPlaying = playing,
                positionMs = pongPosition,
                anchorHostMillis = hostT2,
                playbackRate = rate,
                revision = maxOf(current.revision, pong.revision),
                updatedAtMillis = hostT2,
            )
        } else {
            current
        }
        val updatedPeers = revisedRoom.peers.map { peer ->
            if (peer.peerId == localPeerId) {
                peer.copy(
                    clockOffsetMs = offset,
                    roundTripMs = rtt,
                    driftMs = driftMs,
                    lastSeenAtMillis = localReceivedAtMillis,
                )
            } else {
                peer
            }
        }
        val updatedRoom = revisedRoom.copy(peers = updatedPeers)

        mutateState { state ->
            state.copy(
                rooms = state.rooms + (roomId to updatedRoom),
                localPlayback = state.localPlayback + (roomId to correctedLocal),
                clockOffsetMs = offset,
                roundTripMs = rtt,
                lastDriftCorrection = correction,
            )
        }
        return HeartbeatSyncResult(
            clockOffsetMs = offset,
            roundTripMs = rtt,
            estimatedHostTimeMs = hostNow,
            hostTargetPositionMs = hostTarget,
            localPositionMs = localPosition,
            driftMs = driftMs,
            correction = correction,
            room = updatedRoom,
        )
    }

    fun setLocalPlayback(
        roomId: String,
        isPlaying: Boolean,
        positionMs: Long,
        playbackRate: Float = 1f,
        localNowMillis: Long = clock(),
    ) {
        mutateState { state ->
            state.copy(
                localPlayback = state.localPlayback + (
                    roomId to LocalPlaybackState(
                        isPlaying = isPlaying,
                        positionMs = positionMs.coerceAtLeast(0L),
                        anchorLocalMillis = localNowMillis,
                        playbackRate = sanitizePlaybackRate(playbackRate),
                    )
                    ),
            )
        }
    }

    fun localPositionAt(roomId: String, localNowMillis: Long = clock()): Long? =
        mutableState.value.localPlayback[roomId]?.positionAt(localNowMillis)

    fun resetClockEstimator() {
        estimator.reset()
        mutateState { it.copy(clockOffsetMs = 0.0, roundTripMs = 0.0, lastDriftCorrection = null) }
    }

    // -- Spatial reaction bursts --------------------------------------------

    fun sendReaction(
        roomId: String,
        senderId: String,
        kind: ReactionKind,
        nowHostMillis: Long = clock(),
        ttlMs: Long = DEFAULT_REACTION_TTL_MS,
        count: Int = 1,
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        distanceMeters: Float = 2.4f,
        intensity: Float = 1f,
    ): SpatialReactionBurst? {
        val current = room(roomId) ?: return null
        val sender = current.peer(senderId) ?: return null
        if (!sender.isOnline) return null
        var sequence = 0L
        mutateState { state ->
            sequence = state.nextReactionSequence
            state.copy(nextReactionSequence = state.nextReactionSequence + 1L)
        }
        val ttl = ttlMs.coerceAtLeast(1L)
        val burst = SpatialReactionBurst(
            id = "$roomId-rx-$sequence",
            roomId = roomId,
            senderId = senderId,
            senderDisplayName = sender.displayName,
            kind = kind,
            glyph = kind.glyph,
            intensity = sanitizeUnit(intensity, default = 1f, min = 0.1f, max = 1f),
            count = count.coerceIn(1, 99),
            emittedAtHostMillis = nowHostMillis,
            expiresAtHostMillis = nowHostMillis + ttl,
            anchorYawDeg = yawDeg.coerceIn(-70f, 70f),
            anchorPitchDeg = pitchDeg.coerceIn(-45f, 45f),
            anchorDistanceMeters = if (distanceMeters.isNaN()) 2.4f else distanceMeters.coerceIn(1.2f, 4.0f),
            sequence = sequence,
        )
        ingestReaction(burst, localNowMillis = (nowHostMillis - estimator.estimatedOffsetMs).roundToLong())
        return burst
    }

    /** Adds a remote (or local) reaction burst, deduplicating by id and pruning expiry. */
    fun ingestReaction(
        burst: SpatialReactionBurst,
        localNowMillis: Long = clock(),
    ): Boolean {
        if (burst.id.isBlank()) return false
        val hostNow = (localNowMillis + estimator.estimatedOffsetMs).roundToLong()
        mutateState { current ->
            val pruned = current.activeReactions.filter { it.isActiveAtHostMillis(hostNow) }
            if (pruned.any { it.id == burst.id }) {
                current.copy(activeReactions = pruned)
            } else if (burst.isActiveAtHostMillis(hostNow)) {
                current.copy(activeReactions = pruned + burst)
            } else {
                current.copy(activeReactions = pruned)
            }
        }
        return mutableState.value.activeReactions.any { it.id == burst.id }
    }

    fun activeReactions(
        roomId: String? = mutableState.value.activeRoomId,
        localNowMillis: Long = clock(),
    ): List<SpatialReactionBurst> {
        val hostNow = (localNowMillis + estimator.estimatedOffsetMs).roundToLong()
        val stale = mutableState.value.activeReactions.filterNot { it.isActiveAtHostMillis(hostNow) }
        if (stale.isNotEmpty()) {
            mutateState { state ->
                state.copy(activeReactions = state.activeReactions.filter { it.isActiveAtHostMillis(hostNow) })
            }
        }
        return mutableState.value.activeReactions.filter { it.isActiveAtHostMillis(hostNow) && (roomId == null || it.roomId == roomId) }
    }

    // -- Internals -----------------------------------------------------------

    private fun putRoom(room: WatchPartyRoom): WatchPartyRoom {
        mutateState { state -> state.copy(rooms = state.rooms + (room.roomId to room)) }
        return room
    }

    private fun mutateState(transform: (WatchPartySyncState) -> WatchPartySyncState) {
        mutableState.value = transform(mutableState.value)
    }

    private fun roomCodeFor(roomId: String): String {
        val hash = roomId.hashCode().toUInt() and 0xFFFFFFu
        return hash.toString(16).uppercase().padStart(6, '0')
    }

    private fun sanitizePlaybackRate(rate: Float): Float =
        if (rate.isNaN() || rate.isInfinite()) 1f else rate.coerceIn(0.25f, 4f)

    private fun sanitizeUnit(value: Float, default: Float, min: Float, max: Float): Float =
        if (value.isNaN() || value.isInfinite()) default else value.coerceIn(min, max)

    companion object {
        const val DEFAULT_PROPOSAL_TTL_MS: Long = 15_000L
        const val DEFAULT_REACTION_TTL_MS: Long = 2_400L
    }
}
