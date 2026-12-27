package com.bloodaura.workspace.displays

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// ── Codec & session enums ───────────────────────────────────────────────────

/**
 * Video codecs supported by the LAN spatial screen-share receiver.
 *
 * [bitrateEfficiency] expresses relative compression efficiency at equal
 * perceptual quality and is used by callers that calibrate dynamic budgets.
 */
@Serializable
enum class ScreenShareCodec(
    val wireName: String,
    val displayName: String,
    val mimeType: String,
    val bitrateEfficiency: Float,
) {
    AV1(
        wireName = "av1",
        displayName = "AV1",
        mimeType = "video/av01",
        bitrateEfficiency = 1.0f,
    ),
    HEVC(
        wireName = "hevc",
        displayName = "HEVC",
        mimeType = "video/hevc",
        bitrateEfficiency = 0.88f,
    ),
    H264(
        wireName = "h264",
        displayName = "H.264/AVC",
        mimeType = "video/avc",
        bitrateEfficiency = 0.72f,
    ),
    ;

    companion object {
        /** Highest-efficiency-first negotiation order: AV1 → HEVC → H.264. */
        val preferenceOrder: List<ScreenShareCodec> = listOf(AV1, HEVC, H264)
    }
}

@Serializable
enum class ScreenShareStatus {
    IDLE,
    STREAMING,
    ENDED,
}

/** Deterministic rejection reasons for incoming sessions and control messages. */
@Serializable
enum class ScreenShareRejection {
    INVALID_SESSION_ID,
    SOURCE_NOT_RFC1918,
    UNAUTHORIZED_HOST,
    HOST_AUTHORIZATION_REQUIRED,
    UNSUPPORTED_CODEC,
    INVALID_RESOLUTION,
    INVALID_REFRESH_RATE,
    INVALID_BITRATE,
    ALREADY_STREAMING,
    NO_SESSION_ACTIVE,
    SESSION_MISMATCH,
    INVALID_PRESENTER,
    SAME_PRESENTER,
    INVALID_PACKET_LOSS,
}

// ── Window & projection models ──────────────────────────────────────────────

/**
 * Floating curved window in XREAL Aura space that receives the LAN share.
 *
 * [widthMeters] is treated as arc length across [curveDeg] when curved. The
 * window center sits at `(0, 0, -distanceMeters)` relative to the viewer at
 * the origin, curving its edges slightly toward the viewer.
 */
@Serializable
data class ScreenShareWindowSpec(
    val id: String = "share-window",
    val title: String = "Screen Share",
    val widthMeters: Float = DEFAULT_WIDTH_METERS,
    val heightMeters: Float = DEFAULT_HEIGHT_METERS,
    val distanceMeters: Float = DEFAULT_DISTANCE_METERS,
    val curveDeg: Float = DEFAULT_CURVE_DEG,
) {
    val aspectRatio: Float
        get() = if (heightMeters <= 0f) 0f else widthMeters / heightMeters

    /** Cylinder radius of the curved panel in meters; 0 for a flat panel. */
    val curvatureRadiusMeters: Float
        get() {
            val radians = Math.toRadians(curveDeg.coerceAtLeast(0f).toDouble()).toFloat()
            return if (radians <= CURVE_EPSILON_RAD || widthMeters <= 0f) 0f else widthMeters / radians
        }

    val isCurved: Boolean
        get() = curvatureRadiusMeters > 0f

    val angularWidthDeg: Float
        get() = AuraHardwareProfile.angularWidthDeg(widthMeters, distanceMeters)

    val angularHeightDeg: Float
        get() = AuraHardwareProfile.angularHeightDeg(heightMeters, distanceMeters)

    companion object {
        const val DEFAULT_WIDTH_METERS: Float = 2.04f
        const val DEFAULT_HEIGHT_METERS: Float = 1.15f
        const val DEFAULT_DISTANCE_METERS: Float = 2.0f
        const val DEFAULT_CURVE_DEG: Float = 24f
        const val CURVE_EPSILON_RAD: Float = 0.0005f
    }
}

/** Laser-pointer position mapped onto the curved share surface. */
@Serializable
data class LaserPointerProjection(
    /** Clamped horizontal coordinate in `0..1` (0 = left edge). */
    val normalizedX: Float,
    /** Clamped vertical coordinate in `0..1` (0 = top edge). */
    val normalizedY: Float,
    val xMeters: Float,
    val yMeters: Float,
    val zMeters: Float,
    /** Horizontal look angle from the viewer origin; positive = right. */
    val yawDeg: Float,
    /** Vertical look angle from the viewer origin; positive = up. */
    val pitchDeg: Float,
    /** False when the supplied coordinate fell outside `0..1` and was clamped. */
    val withinScreen: Boolean,
)

// ── Negotiation, ladder & control models ────────────────────────────────────

@Serializable
data class ScreenShareRequest(
    val sessionId: String,
    val sourceAddress: String,
    val hostId: String,
    val hostName: String = "",
    val presenterId: String = "",
    val offeredCodecs: List<ScreenShareCodec> = ScreenShareCodec.preferenceOrder,
    val preferredCodec: ScreenShareCodec? = null,
    val widthPx: Int = 1920,
    val heightPx: Int = 1080,
    val refreshHz: Int = 60,
    val bitrateKbps: Int = 12_000,
    val window: ScreenShareWindowSpec? = null,
)

/** One adaptive bitrate/FPS ladder rung, maxing out at 4K @ 120 Hz. */
@Serializable
data class ScreenShareStreamRung(
    val label: String,
    val widthPx: Int,
    val heightPx: Int,
    val refreshHz: Int,
    val bitrateKbps: Int,
) {
    val pixelRate: Long
        get() = widthPx.toLong().coerceAtLeast(0L) *
            heightPx.toLong().coerceAtLeast(0L) *
            refreshHz.coerceAtLeast(0).toLong()
}

/** PLI (Picture Loss Indication) keyframe request queued for the host. */
@Serializable
data class KeyframeRequest(
    val sessionId: String,
    val codec: ScreenShareCodec?,
    val reason: String,
    val requestedAtMs: Long,
)

@Serializable
data class PresenterHandoffRequest(
    val sessionId: String,
    val hostId: String,
    val newPresenterId: String,
    val newPresenterSourceAddress: String = "",
    val hostAuthorized: Boolean = false,
    val reason: String = "",
    val requestedAtMs: Long = 0L,
)

@Serializable
data class PresenterHandoff(
    val fromPresenterId: String,
    val toPresenterId: String,
    val hostId: String,
    val approvedAtMs: Long,
    val reason: String = "",
)

// ── Serializable session state ───────────────────────────────────────────────

@Serializable
data class ScreenShareSessionState(
    val status: ScreenShareStatus = ScreenShareStatus.IDLE,
    val sessionId: String = "",
    val hostId: String = "",
    val hostName: String = "",
    val sourceAddress: String = "",
    val codec: ScreenShareCodec? = null,
    val offeredCodecs: List<ScreenShareCodec> = emptyList(),
    val window: ScreenShareWindowSpec = ScreenShareWindowSpec(),
    val resolutionWidthPx: Int = 0,
    val resolutionHeightPx: Int = 0,
    val refreshHz: Int = 0,
    val bitrateKbps: Int = 0,
    val ladder: List<ScreenShareStreamRung> = emptyList(),
    val ladderIndex: Int = 0,
    val presenterId: String = "",
    val presenterHistory: List<String> = emptyList(),
    val handoffCount: Int = 0,
    val lastHandoff: PresenterHandoff? = null,
    val packetLossEmaPercent: Float = 0f,
    val lastPacketLossPercent: Float = 0f,
    val pliRequestCount: Int = 0,
    val lastPliAtMs: Long? = null,
    val lastKeyframeRequest: KeyframeRequest? = null,
    val lastLaserPointer: LaserPointerProjection? = null,
    val laserPointerUpdates: Int = 0,
    val generation: Int = 0,
) {
    val active: Boolean
        get() = status == ScreenShareStatus.STREAMING

    val currentRung: ScreenShareStreamRung?
        get() = ladder.getOrNull(ladderIndex)

    val atLowestRung: Boolean
        get() = ladder.isNotEmpty() && ladderIndex >= ladder.lastIndex

    val atHighestRung: Boolean
        get() = ladderIndex <= 0
}

// ── Operation results ────────────────────────────────────────────────────────

data class ScreenShareSessionResult(
    val accepted: Boolean,
    val state: ScreenShareSessionState,
    val rejection: ScreenShareRejection? = null,
)

data class PresenterHandoffResult(
    val accepted: Boolean,
    val state: ScreenShareSessionState,
    val handoff: PresenterHandoff? = null,
    val rejection: ScreenShareRejection? = null,
)

data class StreamFeedbackResult(
    val accepted: Boolean,
    val state: ScreenShareSessionState,
    val packetLossPercent: Float = 0f,
    val packetLossEmaPercent: Float = 0f,
    val rungChanged: Boolean = false,
    val rung: ScreenShareStreamRung? = null,
    val pliRequested: Boolean = false,
    val keyframeRequest: KeyframeRequest? = null,
    val rejection: ScreenShareRejection? = null,
)

// ── Receiver ─────────────────────────────────────────────────────────────────

/**
 * Receives LAN screen-share streams into floating curved XREAL Aura windows.
 *
 * Responsibilities:
 *  - Strict RFC-1918 source validation (`10/8`, `172.16/12`, `192.168/16`).
 *  - Codec negotiation across AV1 / HEVC / H.264.
 *  - Adaptive bitrate/FPS ladder capped at 4K @ 120 Hz with loss-driven
 *    degrade/recovery hysteresis.
 *  - Packet-loss PLI keyframe requests with cooldown to avoid flooding.
 *  - Normalized `0..1` laser-pointer projection onto the curved screen.
 *  - Presenter handoff gated by host match and explicit host authorization.
 */
class SpatialScreenShareReceiver(
    initialWindow: ScreenShareWindowSpec = ScreenShareWindowSpec(),
    private val supportedCodecs: List<ScreenShareCodec> = ScreenShareCodec.preferenceOrder,
    codecPreference: List<ScreenShareCodec> = ScreenShareCodec.preferenceOrder,
    authorizedHostIds: Set<String> = emptySet(),
    maxWidthPx: Int = MAX_WIDTH_PX,
    maxHeightPx: Int = MAX_HEIGHT_PX,
    maxFps: Int = MAX_FPS,
    private val pliCooldownMs: Long = PLI_COOLDOWN_MS,
    private val recoveryCooldownMs: Long = RECOVERY_COOLDOWN_MS,
) {
    private val supportedCodecOrder: List<ScreenShareCodec> =
        supportedCodecs.distinct().ifEmpty { ScreenShareCodec.preferenceOrder }

    private val priorityOrder: List<ScreenShareCodec> =
        (codecPreference.distinct() + ScreenShareCodec.preferenceOrder).distinct()
            .filter { it in supportedCodecOrder }

    private val authorizedHosts: Set<String> =
        authorizedHostIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private val cappedWidthPx: Int = maxWidthPx.coerceIn(1, MAX_WIDTH_PX)
    private val cappedHeightPx: Int = maxHeightPx.coerceIn(1, MAX_HEIGHT_PX)
    private val cappedFps: Int = maxFps.coerceIn(1, MAX_FPS)

    private val _state = MutableStateFlow(
        ScreenShareSessionState(
            status = ScreenShareStatus.IDLE,
            window = normalizeWindow(initialWindow),
        ),
    )
    val state: StateFlow<ScreenShareSessionState> = _state.asStateFlow()

    /** Synchronous snapshot of [state] for imperative callers. */
    val current: ScreenShareSessionState get() = _state.value

    private val pendingKeyframeRequests = ArrayDeque<KeyframeRequest>()
    private var lastRungChangeAtMs: Long? = null

    // ── Incoming session acceptance ─────────────────────────────────────────

    /**
     * Accepts an incoming LAN share if its source is RFC-1918, a codec can be
     * negotiated, and the host is authorized (all RFC-1918 hosts when no
     * allow-list was configured).
     */
    fun acceptIncoming(request: ScreenShareRequest): ScreenShareSessionResult {
        val current = _state.value
        if (current.active) {
            return rejected(current, ScreenShareRejection.ALREADY_STREAMING)
        }
        val sessionId = request.sessionId.trim()
        if (sessionId.isEmpty()) {
            return rejected(current, ScreenShareRejection.INVALID_SESSION_ID)
        }
        val source = request.sourceAddress.trim()
        if (!isRfc1918LanAddress(source)) {
            return rejected(current, ScreenShareRejection.SOURCE_NOT_RFC1918)
        }
        val hostId = request.hostId.trim()
        if (hostId.isEmpty()) {
            return rejected(current, ScreenShareRejection.UNAUTHORIZED_HOST)
        }
        if (authorizedHosts.isNotEmpty() && hostId !in authorizedHosts) {
            return rejected(current, ScreenShareRejection.UNAUTHORIZED_HOST)
        }
        if (request.widthPx <= 0 || request.heightPx <= 0) {
            return rejected(current, ScreenShareRejection.INVALID_RESOLUTION)
        }
        if (request.refreshHz <= 0) {
            return rejected(current, ScreenShareRejection.INVALID_REFRESH_RATE)
        }
        if (request.bitrateKbps <= 0) {
            return rejected(current, ScreenShareRejection.INVALID_BITRATE)
        }
        val codec = negotiateCodec(request.offeredCodecs, request.preferredCodec)
            ?: return rejected(current, ScreenShareRejection.UNSUPPORTED_CODEC)

        val ladder = buildLadder(
            requestedWidthPx = request.widthPx,
            requestedHeightPx = request.heightPx,
            requestedFps = request.refreshHz,
            requestedBitrateKbps = request.bitrateKbps,
        )
        if (ladder.isEmpty()) {
            return rejected(current, ScreenShareRejection.INVALID_RESOLUTION)
        }
        val initial = ladder.first()
        val presenterId = request.presenterId.trim().ifEmpty { hostId }
        val window = normalizeWindow(request.window ?: current.window)

        pendingKeyframeRequests.clear()
        lastRungChangeAtMs = null
        val next = current.copy(
            status = ScreenShareStatus.STREAMING,
            sessionId = sessionId,
            hostId = hostId,
            hostName = request.hostName.trim().ifEmpty { hostId },
            sourceAddress = source,
            codec = codec,
            offeredCodecs = request.offeredCodecs.distinct(),
            window = window,
            resolutionWidthPx = initial.widthPx,
            resolutionHeightPx = initial.heightPx,
            refreshHz = initial.refreshHz,
            bitrateKbps = initial.bitrateKbps,
            ladder = ladder,
            ladderIndex = 0,
            presenterId = presenterId,
            presenterHistory = listOf(presenterId),
            handoffCount = 0,
            lastHandoff = null,
            packetLossEmaPercent = 0f,
            lastPacketLossPercent = 0f,
            pliRequestCount = 0,
            lastPliAtMs = null,
            lastKeyframeRequest = null,
            lastLaserPointer = null,
            laserPointerUpdates = 0,
            generation = current.generation + 1,
        )
        _state.value = next
        return ScreenShareSessionResult(
            accepted = true,
            state = next,
        )
    }

    /** Ends the active share, preserving summary fields for serialization. */
    fun endSession(): Boolean {
        val current = _state.value
        if (!current.active) return false
        pendingKeyframeRequests.clear()
        lastRungChangeAtMs = null
        _state.value = current.copy(
            status = ScreenShareStatus.ENDED,
            generation = current.generation + 1,
        )
        return true
    }

    // ── Codec negotiation ───────────────────────────────────────────────────

    /**
     * Picks [preferred] when both sides support it, otherwise the first common
     * codec in receiver preference order.
     */
    fun negotiateCodec(
        offered: List<ScreenShareCodec>,
        preferred: ScreenShareCodec? = null,
    ): ScreenShareCodec? {
        val common = offered.distinct().filter { it in supportedCodecOrder }
        if (common.isEmpty()) return null
        if (preferred != null && preferred in common) return preferred
        return priorityOrder.firstOrNull { it in common }
            ?: common.firstOrNull()
    }

    // ── Adaptive bitrate / FPS ladder ───────────────────────────────────────

    /**
     * Builds the descending adaptive ladder for the requested ceiling. Values
     * above Aura's 4K @ 120 Hz maximum are clamped before filtering.
     */
    fun buildLadder(
        requestedWidthPx: Int,
        requestedHeightPx: Int,
        requestedFps: Int,
        requestedBitrateKbps: Int,
    ): List<ScreenShareStreamRung> {
        if (requestedWidthPx <= 0 || requestedHeightPx <= 0 ||
            requestedFps <= 0 || requestedBitrateKbps <= 0
        ) {
            return emptyList()
        }
        val widthCap = minOf(cappedWidthPx, MAX_WIDTH_PX)
        val heightCap = minOf(cappedHeightPx, MAX_HEIGHT_PX)
        val fpsCap = minOf(cappedFps, MAX_FPS)
        val width = requestedWidthPx.coerceAtMost(widthCap)
        val height = requestedHeightPx.coerceAtMost(heightCap)
        val fps = requestedFps.coerceAtMost(fpsCap)
        val bitrate = requestedBitrateKbps

        val filtered = CANONICAL_LADDER.filter { rung ->
            rung.widthPx <= width &&
                rung.heightPx <= height &&
                rung.refreshHz <= fps &&
                rung.bitrateKbps <= bitrate
        }
        if (filtered.isNotEmpty()) return filtered
        return listOf(
            ScreenShareStreamRung(
                label = "${height}P@${fps}",
                widthPx = width,
                heightPx = height,
                refreshHz = fps,
                bitrateKbps = bitrate,
            ),
        )
    }

    // ── Packet loss, PLI & adaptation ───────────────────────────────────────

    /**
     * Applies packet-loss feedback: updates the EMA, triggers a PLI keyframe
     * request (with cooldown) when loss crosses [PLI_LOSS_THRESHOLD_PERCENT],
     * and steps the adaptive ladder down under loss or up after recovery.
     */
    fun reportPacketLoss(packetLossPercent: Float, nowMs: Long): StreamFeedbackResult {
        val current = _state.value
        if (!current.active) {
            return StreamFeedbackResult(
                accepted = false,
                state = current,
                rejection = ScreenShareRejection.NO_SESSION_ACTIVE,
            )
        }
        if (!packetLossPercent.isFinite()) {
            return StreamFeedbackResult(
                accepted = false,
                state = current,
                rejection = ScreenShareRejection.INVALID_PACKET_LOSS,
            )
        }
        val loss = packetLossPercent.coerceIn(0f, 100f)
        val ema = (loss * EMA_ALPHA) + (current.packetLossEmaPercent * (1f - EMA_ALPHA))

        val lastPli = current.lastPliAtMs
        val pliAllowed = lastPli == null || nowMs - lastPli >= pliCooldownMs
        var pliRequested = false
        var keyframeRequest: KeyframeRequest? = null
        var pliCount = current.pliRequestCount
        var nextLastPli = lastPli
        if (loss >= PLI_LOSS_THRESHOLD_PERCENT && pliAllowed) {
            val request = KeyframeRequest(
                sessionId = current.sessionId,
                codec = current.codec,
                reason = "packet-loss-${formatLoss(loss)}%",
                requestedAtMs = nowMs,
            )
            pendingKeyframeRequests.addLast(request)
            keyframeRequest = request
            pliRequested = true
            pliCount += 1
            nextLastPli = nowMs
        }

        val ladder = current.ladder
        var index = current.ladderIndex.coerceIn(0, (ladder.size - 1).coerceAtLeast(0))
        var rungChanged = false
        if (ladder.isNotEmpty()) {
            val sinceChange = lastRungChangeAtMs?.let { nowMs - it }
            val delta = when {
                loss >= SEVERE_LOSS_PERCENT -> 2
                loss >= DEGRADE_LOSS_PERCENT -> 1
                loss <= RECOVERY_LOSS_PERCENT &&
                    index > 0 &&
                    (sinceChange == null || sinceChange >= recoveryCooldownMs) -> -1
                else -> 0
            }
            if (delta != 0) {
                val nextIndex = (index + delta).coerceIn(0, ladder.lastIndex)
                if (nextIndex != index) {
                    index = nextIndex
                    rungChanged = true
                    lastRungChangeAtMs = nowMs
                }
            }
        }
        val rung = ladder.getOrNull(index)
        val next = current.copy(
            packetLossEmaPercent = ema,
            lastPacketLossPercent = loss,
            ladderIndex = index,
            resolutionWidthPx = rung?.widthPx ?: current.resolutionWidthPx,
            resolutionHeightPx = rung?.heightPx ?: current.resolutionHeightPx,
            refreshHz = rung?.refreshHz ?: current.refreshHz,
            bitrateKbps = rung?.bitrateKbps ?: current.bitrateKbps,
            pliRequestCount = pliCount,
            lastPliAtMs = nextLastPli,
            lastKeyframeRequest = keyframeRequest ?: current.lastKeyframeRequest,
            generation = current.generation + 1,
        )
        _state.value = next
        return StreamFeedbackResult(
            accepted = true,
            state = next,
            packetLossPercent = loss,
            packetLossEmaPercent = ema,
            rungChanged = rungChanged,
            rung = rung,
            pliRequested = pliRequested,
            keyframeRequest = keyframeRequest,
        )
    }

    /** Returns and clears all queued PLI keyframe requests. */
    fun drainKeyframeRequests(): List<KeyframeRequest> {
        if (pendingKeyframeRequests.isEmpty()) return emptyList()
        val drained = pendingKeyframeRequests.toList()
        pendingKeyframeRequests.clear()
        return drained
    }

    // ── Presenter handoff ───────────────────────────────────────────────────

    /**
     * Transfers presenter control to another LAN participant. Requires the
     * active session, the session's host id, explicit host authorization, and
     * an RFC-1918 target presenter address.
     */
    fun requestPresenterHandoff(
        request: PresenterHandoffRequest,
        nowMs: Long = request.requestedAtMs,
    ): PresenterHandoffResult {
        val current = _state.value
        if (!current.active) {
            return handoffRejected(current, ScreenShareRejection.NO_SESSION_ACTIVE)
        }
        if (request.sessionId.trim() != current.sessionId) {
            return handoffRejected(current, ScreenShareRejection.SESSION_MISMATCH)
        }
        val hostId = request.hostId.trim()
        if (hostId.isEmpty() || hostId != current.hostId) {
            return handoffRejected(current, ScreenShareRejection.UNAUTHORIZED_HOST)
        }
        if (authorizedHosts.isNotEmpty() && hostId !in authorizedHosts) {
            return handoffRejected(current, ScreenShareRejection.UNAUTHORIZED_HOST)
        }
        if (!request.hostAuthorized) {
            return handoffRejected(current, ScreenShareRejection.HOST_AUTHORIZATION_REQUIRED)
        }
        val newPresenterId = request.newPresenterId.trim()
        if (newPresenterId.isEmpty()) {
            return handoffRejected(current, ScreenShareRejection.INVALID_PRESENTER)
        }
        if (newPresenterId == current.presenterId) {
            return handoffRejected(current, ScreenShareRejection.SAME_PRESENTER)
        }
        val targetSource = request.newPresenterSourceAddress.trim().ifEmpty { current.sourceAddress }
        if (!isRfc1918LanAddress(targetSource)) {
            return handoffRejected(current, ScreenShareRejection.SOURCE_NOT_RFC1918)
        }
        val handoff = PresenterHandoff(
            fromPresenterId = current.presenterId,
            toPresenterId = newPresenterId,
            hostId = hostId,
            approvedAtMs = nowMs,
            reason = request.reason.trim(),
        )
        val next = current.copy(
            presenterId = newPresenterId,
            presenterHistory = current.presenterHistory + newPresenterId,
            handoffCount = current.handoffCount + 1,
            lastHandoff = handoff,
            generation = current.generation + 1,
        )
        _state.value = next
        return PresenterHandoffResult(
            accepted = true,
            state = next,
            handoff = handoff,
        )
    }

    // ── Laser-pointer projection ────────────────────────────────────────────

    /**
     * Pure normalized (`0..1`) projection onto [window]'s curved surface.
     * Coordinates outside `0..1` are clamped and flagged via `withinScreen`.
     * Returns null only for non-finite input.
     */
    fun projectLaserPointer(
        normalizedX: Float,
        normalizedY: Float,
        window: ScreenShareWindowSpec = current.window,
    ): LaserPointerProjection? = projectToCurvedWindow(normalizedX, normalizedY, normalizeWindow(window))

    /**
     * Pure inverse projection: casts a viewer yaw/pitch laser ray onto the
     * curved window. Returns null when the ray misses the panel rectangle.
     */
    fun raycastLaserPointer(
        yawDeg: Float,
        pitchDeg: Float,
        window: ScreenShareWindowSpec = current.window,
    ): LaserPointerProjection? = raycastCurvedWindow(yawDeg, pitchDeg, normalizeWindow(window))

    /**
     * Session-aware laser update. Requires an active session, projects onto
     * the current window, and records the latest pointer in [state].
     */
    fun updateLaserPointer(normalizedX: Float, normalizedY: Float): LaserPointerProjection? {
        val current = _state.value
        if (!current.active) return null
        val projection = projectToCurvedWindow(normalizedX, normalizedY, current.window) ?: return null
        _state.value = current.copy(
            lastLaserPointer = projection,
            laserPointerUpdates = current.laserPointerUpdates + 1,
            generation = current.generation + 1,
        )
        return projection
    }

    // ── Validation helpers ──────────────────────────────────────────────────

    private fun rejected(
        state: ScreenShareSessionState,
        reason: ScreenShareRejection,
    ): ScreenShareSessionResult = ScreenShareSessionResult(
        accepted = false,
        state = state,
        rejection = reason,
    )

    private fun handoffRejected(
        state: ScreenShareSessionState,
        reason: ScreenShareRejection,
    ): PresenterHandoffResult = PresenterHandoffResult(
        accepted = false,
        state = state,
        rejection = reason,
    )

    companion object {
        const val MAX_FPS: Int = 120
        const val MAX_WIDTH_PX: Int = 3840
        const val MAX_HEIGHT_PX: Int = 2160

        const val PLI_LOSS_THRESHOLD_PERCENT: Float = 2f
        const val PLI_COOLDOWN_MS: Long = 750L
        const val DEGRADE_LOSS_PERCENT: Float = 4f
        const val SEVERE_LOSS_PERCENT: Float = 12f
        const val RECOVERY_LOSS_PERCENT: Float = 1f
        const val RECOVERY_COOLDOWN_MS: Long = 2_000L
        const val EMA_ALPHA: Float = 0.35f

        /** Canonical ladder sorted from highest pixel-rate to lowest. */
        val CANONICAL_LADDER: List<ScreenShareStreamRung> = listOf(
            ScreenShareStreamRung("4K@120", 3840, 2160, 120, 48_000),
            ScreenShareStreamRung("4K@90", 3840, 2160, 90, 36_000),
            ScreenShareStreamRung("4K@60", 3840, 2160, 60, 24_000),
            ScreenShareStreamRung("1440p@120", 2560, 1440, 120, 22_000),
            ScreenShareStreamRung("1080p@120", 1920, 1080, 120, 14_000),
            ScreenShareStreamRung("1440p@60", 2560, 1440, 60, 12_000),
            ScreenShareStreamRung("1080p@90", 1920, 1080, 90, 10_500),
            ScreenShareStreamRung("1080p@60", 1920, 1080, 60, 7_000),
            ScreenShareStreamRung("720p@120", 1280, 720, 120, 6_000),
            ScreenShareStreamRung("1080p@30", 1920, 1080, 30, 3_500),
            ScreenShareStreamRung("720p@60", 1280, 720, 60, 3_000),
            ScreenShareStreamRung("720p@30", 1280, 720, 30, 1_800),
            ScreenShareStreamRung("480p@30", 854, 480, 30, 1_000),
        )

        /**
         * Strict RFC-1918 LAN source check:
         *  - `10.0.0.0/8`
         *  - `172.16.0.0/12` (172.16–172.31)
         *  - `192.168.0.0/16`
         *
         * Rejects loopback, link-local, public, IPv6, malformed and
         * leading-zero/ambiguous IPv4 literals.
         */
        fun isRfc1918LanAddress(address: String?): Boolean {
            if (address == null) return false
            val host = address.trim()
            if (host.isEmpty()) return false
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = IntArray(4)
            for (i in 0 until 4) {
                val part = parts[i]
                if (part.isEmpty() || part.length > 3) return false
                if (!part.all { it in '0'..'9' }) return false
                if (part.length > 1 && part[0] == '0') return false
                val value = part.toIntOrNull() ?: return false
                if (value !in 0..255) return false
                octets[i] = value
            }
            return when (octets[0]) {
                10 -> true
                172 -> octets[1] in 16..31
                192 -> octets[1] == 168
                else -> false
            }
        }

        /** Clamps a window spec to Aura ergonomic geometry bounds. */
        fun normalizeWindow(spec: ScreenShareWindowSpec): ScreenShareWindowSpec {
            val width = if (spec.widthMeters.isFinite() && spec.widthMeters > 0f) {
                spec.widthMeters
            } else {
                ScreenShareWindowSpec.DEFAULT_WIDTH_METERS
            }
            val height = if (spec.heightMeters.isFinite() && spec.heightMeters > 0f) {
                spec.heightMeters
            } else {
                ScreenShareWindowSpec.DEFAULT_HEIGHT_METERS
            }
            val distance = if (spec.distanceMeters.isFinite() && spec.distanceMeters > 0f) {
                spec.distanceMeters
            } else {
                ScreenShareWindowSpec.DEFAULT_DISTANCE_METERS
            }
            val curve = if (spec.curveDeg.isFinite()) {
                spec.curveDeg
            } else {
                ScreenShareWindowSpec.DEFAULT_CURVE_DEG
            }
            return spec.copy(
                id = spec.id.trim().ifEmpty { "share-window" },
                title = spec.title.trim().ifEmpty { "Screen Share" },
                widthMeters = width.coerceIn(
                    AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
                    AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
                ),
                heightMeters = height.coerceIn(
                    AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
                    AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
                ),
                distanceMeters = distance.coerceIn(
                    AuraHardwareProfile.MIN_RADIUS_METERS,
                    AuraHardwareProfile.MAX_RADIUS_METERS,
                ),
                curveDeg = curve.coerceIn(
                    AuraHardwareProfile.MIN_CURVE_DEG,
                    AuraHardwareProfile.MAX_CURVE_DEG,
                ),
            )
        }

        /** Projects normalized `0..1` coordinates onto the curved screen. */
        fun projectToCurvedWindow(
            normalizedX: Float,
            normalizedY: Float,
            window: ScreenShareWindowSpec,
        ): LaserPointerProjection? {
            if (!normalizedX.isFinite() || !normalizedY.isFinite()) return null
            val within = normalizedX in 0f..1f && normalizedY in 0f..1f
            val u = normalizedX.coerceIn(0f, 1f)
            val v = normalizedY.coerceIn(0f, 1f)
            val width = window.widthMeters
            val height = window.heightMeters
            val distance = window.distanceMeters
            val y = (0.5f - v) * height
            val x: Float
            val z: Float
            val radius = window.curvatureRadiusMeters
            if (radius > 0f) {
                val curveRad = Math.toRadians(window.curveDeg.toDouble()).toFloat()
                val theta = (u - 0.5f) * curveRad
                x = radius * sin(theta)
                z = -distance + radius * (1f - cos(theta))
            } else {
                x = (u - 0.5f) * width
                z = -distance
            }
            val horizontalForward = (-z).coerceAtLeast(0.0001f)
            val yaw = Math.toDegrees(atan2(x, horizontalForward).toDouble()).toFloat()
            val pitch = Math.toDegrees(
                atan2(y.toDouble(), sqrt(x * x + z * z).coerceAtLeast(0.0001f).toDouble()),
            ).toFloat()
            return LaserPointerProjection(
                normalizedX = u,
                normalizedY = v,
                xMeters = x,
                yMeters = y,
                zMeters = z,
                yawDeg = yaw,
                pitchDeg = pitch,
                withinScreen = within,
            )
        }

        /** Casts a viewer ray onto the curved screen, or null on miss. */
        fun raycastCurvedWindow(
            yawDeg: Float,
            pitchDeg: Float,
            window: ScreenShareWindowSpec,
        ): LaserPointerProjection? {
            if (!yawDeg.isFinite() || !pitchDeg.isFinite()) return null
            val yaw = Math.toRadians(yawDeg.toDouble())
            val pitch = Math.toRadians(pitchDeg.toDouble())
            val dx = (sin(yaw) * cos(pitch)).toFloat()
            val dy = sin(pitch).toFloat()
            val dz = (-cos(yaw) * cos(pitch)).toFloat()
            if (dz >= 0f) return null

            val radius = window.curvatureRadiusMeters
            val distance = window.distanceMeters
            val width = window.widthMeters
            val height = window.heightMeters
            val hitX: Float
            val hitY: Float
            val hitZ: Float
            val u: Float
            val v: Float
            if (radius > 0f) {
                val zc = -distance + radius
                val a = dx * dx + dz * dz
                if (a <= 0.000001f) return null
                val b = -2f * dz * zc
                val c = zc * zc - radius * radius
                val disc = b * b - 4f * a * c
                if (disc < 0f) return null
                val sqrtDisc = sqrt(disc)
                val t1 = (-b - sqrtDisc) / (2f * a)
                val t2 = (-b + sqrtDisc) / (2f * a)
                val t = when {
                    t1 > 0f && t2 > 0f -> minOf(t1, t2)
                    t1 > 0f -> t1
                    t2 > 0f -> t2
                    else -> return null
                }
                hitX = t * dx
                hitY = t * dy
                hitZ = t * dz
                val curveRad = Math.toRadians(window.curveDeg.toDouble()).toFloat()
                val theta = atan2(hitX, zc - hitZ)
                u = theta / curveRad + 0.5f
                v = 0.5f - hitY / height
                if (u !in 0f..1f || v !in 0f..1f) return null
            } else {
                val t = -distance / dz
                if (t <= 0f) return null
                hitX = t * dx
                hitY = t * dy
                hitZ = t * dz
                u = hitX / width + 0.5f
                v = 0.5f - hitY / height
                if (u !in 0f..1f || v !in 0f..1f) return null
            }
            val within = u in 0f..1f && v in 0f..1f
            val horizontalForward = (-hitZ).coerceAtLeast(0.0001f)
            val outYaw = Math.toDegrees(atan2(hitX, horizontalForward).toDouble()).toFloat()
            val outPitch = Math.toDegrees(
                atan2(hitY.toDouble(), sqrt(hitX * hitX + hitZ * hitZ).coerceAtLeast(0.0001f).toDouble()),
            ).toFloat()
            return LaserPointerProjection(
                normalizedX = u,
                normalizedY = v,
                xMeters = hitX,
                yMeters = hitY,
                zMeters = hitZ,
                yawDeg = outYaw,
                pitchDeg = outPitch,
                withinScreen = within,
            )
        }

        private fun formatLoss(loss: Float): String {
            val rounded = Math.round(loss * 10f) / 10f
            return rounded.toString()
        }
    }
}
