package com.bloodaura.core.hardware

import com.bloodaura.core.protocol.PalmMenuHand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Lightweight immutable 3D vector (meters) for hardware math and JVM tests. */
data class Vec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)

    operator fun times(scalar: Float): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)

    operator fun div(scalar: Float): Vec3 =
        if (abs(scalar) < 1e-6f) ZERO else Vec3(x / scalar, y / scalar, z / scalar)

    fun dot(other: Vec3): Float = x * other.x + y * other.y + z * other.z

    fun cross(other: Vec3): Vec3 = Vec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x,
    )

    fun length(): Float = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 {
        val len = length()
        return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else ZERO
    }

    fun distanceTo(other: Vec3): Float = (this - other).length()

    val isFinite: Boolean get() = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val FORWARD = Vec3(0f, 0f, 1f)
    }
}

/** The 26 OpenXR hand joints tracked by XREAL Aura's corner cameras. */
enum class HandJointType {
    WRIST,
    PALM,
    THUMB_METACARPAL,
    THUMB_PROXIMAL,
    THUMB_DISTAL,
    THUMB_TIP,
    INDEX_METACARPAL,
    INDEX_PROXIMAL,
    INDEX_INTERMEDIATE,
    INDEX_DISTAL,
    INDEX_TIP,
    MIDDLE_METACARPAL,
    MIDDLE_PROXIMAL,
    MIDDLE_INTERMEDIATE,
    MIDDLE_DISTAL,
    MIDDLE_TIP,
    RING_METACARPAL,
    RING_PROXIMAL,
    RING_INTERMEDIATE,
    RING_DISTAL,
    RING_TIP,
    LITTLE_METACARPAL,
    LITTLE_PROXIMAL,
    LITTLE_INTERMEDIATE,
    LITTLE_DISTAL,
    LITTLE_TIP,
    ;

    companion object {
        val ALL: List<HandJointType> = entries.toList()

        fun fromOpenXrName(name: String): HandJointType? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

enum class HandSide { LEFT, RIGHT }

enum class FlickDirection { LEFT, RIGHT, UP, DOWN, FORWARD, BACK }

enum class GestureType { NONE, HOVER, PINCH_DRAG, TWO_HAND_TRANSFORM, PALM_MENU, WRIST_FLICK, DISTANT_CLICK }

/** One tracked hand: joint positions in meters in Aura's head-relative frame (+Z forward). */
data class HandSnapshot(
    val side: HandSide,
    val joints: Map<HandJointType, Vec3>,
    val tracked: Boolean = true,
    val confidence: Float = 1f,
) {
    val isValid: Boolean get() = tracked && joints.isNotEmpty()

    operator fun get(type: HandJointType): Vec3? = joints[type]

    fun withJoint(type: HandJointType, position: Vec3): HandSnapshot =
        copy(joints = joints + (type to position))
}

/** A single timestamped hand-tracking frame (left/right hands may be absent). */
data class HandFrame(
    val timestampMillis: Long,
    val hands: List<HandSnapshot>,
) {
    fun hand(side: HandSide): HandSnapshot? = hands.firstOrNull { it.side == side && it.isValid }
}

/** Gaze ray used for gaze + pinch distant clicks. */
data class GazeRay(
    val origin: Vec3 = Vec3.ZERO,
    val direction: Vec3 = Vec3.FORWARD,
) {
    fun pointAt(distanceMeters: Float): Vec3 = origin + direction.normalized() * distanceMeters
}

data class HandGestureConfig(
    /** Pinch engages when thumb-tip↔index-tip distance / palm length <= this. */
    val pinchStartRatio: Float = 0.30f,
    /** Pinch releases when the ratio rises above this (hysteresis). */
    val pinchReleaseRatio: Float = 0.46f,
    /** Minimum midpoint motion (meters) between frames to emit a drag. */
    val dragEpsilonMeters: Float = 0.0008f,
    /** How long a palm-up pose must be held before blooming the radial wheel. */
    val palmDwellMillis: Long = 320L,
    /** Minimum palm normal Y component (1 = facing straight up). */
    val palmUpNormalThreshold: Float = 0.60f,
    /** How long a wrist motion history window is used for flick detection. */
    val flickHistoryMillis: Long = 120L,
    /** Minimum wrist speed (m/s) to register a flick. */
    val flickVelocityMetersPerSec: Float = 1.6f,
    /** Cooldown between flick events per hand. */
    val flickCooldownMillis: Long = 450L,
    /** Dominant-axis share required to classify a flick direction. */
    val flickAxisThreshold: Float = 0.55f,
    /** Which hand(s) may bloom the radial menu. */
    val palmMenuHand: PalmMenuHand = PalmMenuHand.LEFT,
    val distantPinchEnabled: Boolean = true,
    val twoHandTransformEnabled: Boolean = true,
) {
    fun allowsPalmMenu(side: HandSide): Boolean = when (palmMenuHand) {
        PalmMenuHand.LEFT -> side == HandSide.LEFT
        PalmMenuHand.RIGHT -> side == HandSide.RIGHT
        PalmMenuHand.BOTH -> true
    }
}

sealed interface GestureEvent {
    val timestampMillis: Long

    data class PinchStarted(
        override val timestampMillis: Long,
        val hand: HandSide,
        val midpoint: Vec3,
        val targetWindowId: String? = null,
    ) : GestureEvent

    data class PinchDrag(
        override val timestampMillis: Long,
        val hand: HandSide,
        val delta: Vec3,
        val midpoint: Vec3,
        val yawDeltaDeg: Float,
        val pitchDeltaDeg: Float,
        val targetWindowId: String? = null,
    ) : GestureEvent

    data class PinchEnded(
        override val timestampMillis: Long,
        val hand: HandSide,
        val targetWindowId: String? = null,
    ) : GestureEvent

    /** Gaze + pinch selection of a distant cinema/wall panel. */
    data class DistantPinchClick(
        override val timestampMillis: Long,
        val hand: HandSide,
        val gazeOrigin: Vec3,
        val gazeDirection: Vec3,
        val targetWindowId: String?,
    ) : GestureEvent

    /** Live two-hand pinch + pull/twist: per-frame deltas for scale and curvature. */
    data class TwoHandTransform(
        override val timestampMillis: Long,
        val scaleDelta: Float,
        val curveDeltaDeg: Float,
        val twistDeg: Float,
    ) : GestureEvent

    data class TwoHandTransformEnded(
        override val timestampMillis: Long,
    ) : GestureEvent

    data class PalmMenuOpened(
        override val timestampMillis: Long,
        val hand: HandSide,
        val anchor: Vec3,
    ) : GestureEvent

    data class PalmMenuClosed(
        override val timestampMillis: Long,
        val hand: HandSide,
    ) : GestureEvent

    data class WristFlick(
        override val timestampMillis: Long,
        val hand: HandSide,
        val direction: FlickDirection,
        val speedMetersPerSec: Float,
    ) : GestureEvent

    data class HandLost(
        override val timestampMillis: Long,
        val hand: HandSide,
    ) : GestureEvent
}

data class HandGestureState(
    val trackedHands: Set<HandSide> = emptySet(),
    val activeGesture: GestureType = GestureType.NONE,
    val pinchActive: Boolean = false,
    val pinchHand: HandSide? = null,
    val pinchMidpoint: Vec3? = null,
    val pinchTargetWindowId: String? = null,
    val twoHandActive: Boolean = false,
    val palmMenuVisible: Boolean = false,
    val palmMenuHand: HandSide? = null,
    val palmMenuAnchor: Vec3? = null,
    val lastFlickDirection: FlickDirection? = null,
    val lastEventAtMillis: Long = 0L,
)

/**
 * Deterministic 26-joint bare-hand gesture state machine for XREAL Aura.
 *
 * Supported gestures:
 *  - Pinch + Drag (top bar repositioning) → [GestureEvent.PinchStarted], [GestureEvent.PinchDrag], [GestureEvent.PinchEnded]
 *  - Two-hand pinch + pull/twist → [GestureEvent.TwoHandTransform] (scale + curvature deltas)
 *  - Left palm-up dwell → [GestureEvent.PalmMenuOpened] / [GestureEvent.PalmMenuClosed]
 *  - Quick wrist flick → [GestureEvent.WristFlick] (park / close)
 *  - Gaze + pinch → [GestureEvent.DistantPinchClick]
 *
 * The engine is pure Kotlin (no Android dependencies) so it runs in JVM tests
 * and is fed by the ARCore for Jetpack XR hand-tracking adapter in `:app`.
 */
class AuraHandGestureEngine(
    initialConfig: HandGestureConfig = HandGestureConfig(),
) {
    var config: HandGestureConfig = initialConfig
        private set

    private val _state = MutableStateFlow(HandGestureState())
    val state: StateFlow<HandGestureState> = _state

    private class HandTracker(val side: HandSide) {
        var pinching: Boolean = false
        var distantClick: Boolean = false
        var pinchTarget: String? = null
        var lastMidpoint: Vec3? = null
        var palmUpSince: Long? = null
        var palmMenuOwned: Boolean = false
        val wristHistory = ArrayDeque<Pair<Long, Vec3>>()
        var lastFlickAtMillis: Long = Long.MIN_VALUE / 2
    }

    private val trackers = mutableMapOf<HandSide, HandTracker>()
    private var twoHandActive: Boolean = false
    private var twoHandLastDistance: Float = 0f
    private var twoHandLastAngleDeg: Float = 0f
    private var currentPalmMenuHand: HandSide? = null
    private var currentPalmMenuAnchor: Vec3? = null
    private var lastFrameTimestampMillis: Long? = null

    /** Updates which hand may bloom the radial menu (from `toggle_hand_rays`). */
    fun setPalmMenuHands(hand: PalmMenuHand) {
        config = config.copy(palmMenuHand = hand)
    }

    fun updateConfig(newConfig: HandGestureConfig) {
        config = newConfig
    }

    /** Clears all transient gesture state (e.g. when entering a new mode). */
    fun reset() {
        clearTransientState()
        lastFrameTimestampMillis = null
    }

    private fun clearTransientState() {
        trackers.clear()
        twoHandActive = false
        twoHandLastDistance = 0f
        twoHandLastAngleDeg = 0f
        currentPalmMenuHand = null
        currentPalmMenuAnchor = null
        _state.value = HandGestureState()
    }

    /**
     * A long timestamp jump or clock rollback means the tracking session was
     * paused/recreated (the XR controller simply stops emitting frames). End
     * gestures owned by the old session so they cannot leak a stale pinch,
     * palm menu, or two-hand baseline into the first frame of the new session.
     */
    private fun endStaleSessionState(t: Long, visibleSides: Set<HandSide>): List<GestureEvent> {
        val events = mutableListOf<GestureEvent>()
        for ((side, tracker) in trackers) {
            if (tracker.pinching && !tracker.distantClick) {
                events += GestureEvent.PinchEnded(t, side, tracker.pinchTarget)
            }
            if (currentPalmMenuHand == side) {
                events += GestureEvent.PalmMenuClosed(t, side)
            }
            if (side !in visibleSides) {
                events += GestureEvent.HandLost(t, side)
            }
        }
        if (twoHandActive) {
            events += GestureEvent.TwoHandTransformEnded(t)
        }
        clearTransientState()
        return events
    }

    fun onHandFrame(
        frame: HandFrame,
        gaze: GazeRay? = null,
        gazeTargetWindowId: String? = null,
        nearTargetWindowId: String? = null,
    ): List<GestureEvent> = process(frame, gaze, gazeTargetWindowId, nearTargetWindowId)

    /**
     * Feeds a hand-tracking frame (+ optional gaze ray / gaze-hit window id /
     * near-hand hovered window id) and returns every gesture event produced at
     * this timestamp.
     */
    fun process(
        frame: HandFrame,
        gaze: GazeRay? = null,
        gazeTargetWindowId: String? = null,
        nearTargetWindowId: String? = null,
    ): List<GestureEvent> {
        val t = frame.timestampMillis
        val events = mutableListOf<GestureEvent>()
        val hands: Map<HandSide, HandSnapshot> = frame.hands
            .filter { it.isValid }
            .associateBy { it.side }

        val previousFrameAt = lastFrameTimestampMillis
        if (previousFrameAt != null &&
            (t < previousFrameAt || t - previousFrameAt > SESSION_GAP_MILLIS)
        ) {
            events += endStaleSessionState(t, hands.keys)
        }
        lastFrameTimestampMillis = t

        // 1. Clean up hands that dropped out of tracking.
        val lostSides = trackers.keys.filter { it !in hands }
        for (side in lostSides) {
            val tracker = trackers.remove(side) ?: continue
            if (tracker.pinching && !tracker.distantClick) {
                events += GestureEvent.PinchEnded(t, side, tracker.pinchTarget)
            }
            if (currentPalmMenuHand == side) {
                events += GestureEvent.PalmMenuClosed(t, side)
                currentPalmMenuHand = null
                currentPalmMenuAnchor = null
                tracker.palmMenuOwned = false
            }
            events += GestureEvent.HandLost(t, side)
        }
        if (twoHandActive && (HandSide.LEFT !in hands || HandSide.RIGHT !in hands)) {
            twoHandActive = false
            events += GestureEvent.TwoHandTransformEnded(t)
        }

        // Ensure trackers exist for visible hands.
        for (side in hands.keys) {
            trackers.getOrPut(side) { HandTracker(side) }
        }

        // 2. Per-hand pinch state transitions.
        data class PendingDrag(val hand: HandSide, val delta: Vec3, val midpoint: Vec3)

        val pendingDrags = mutableListOf<PendingDrag>()
        val pinchMetrics = mutableMapOf<HandSide, Pair<Vec3, Float>>()

        for ((side, snapshot) in hands) {
            val tracker = trackers.getValue(side)
            val thumbTip = snapshot[HandJointType.THUMB_TIP]
            val indexTip = snapshot[HandJointType.INDEX_TIP]
            val wrist = snapshot[HandJointType.WRIST]
            val middleMcp = snapshot[HandJointType.MIDDLE_PROXIMAL]
            val middleMeta = snapshot[HandJointType.MIDDLE_METACARPAL]
            val indexMcp = snapshot[HandJointType.INDEX_PROXIMAL]
            val palm = snapshot[HandJointType.PALM] ?: middleMcp ?: wrist
            if (thumbTip == null || indexTip == null || wrist == null || palm == null) {
                if (tracker.pinching && !tracker.distantClick) {
                    events += GestureEvent.PinchEnded(t, side, tracker.pinchTarget)
                    tracker.pinching = false
                }
                continue
            }
            val palmScale = max(
                wrist.distanceTo(middleMcp ?: middleMeta ?: indexMcp ?: palm),
                0.02f,
            )
            val midpoint = (thumbTip + indexTip) * 0.5f
            val ratio = thumbTip.distanceTo(indexTip) / palmScale
            pinchMetrics[side] = midpoint to ratio

            if (!tracker.pinching && ratio <= config.pinchStartRatio) {
                tracker.pinching = true
                tracker.lastMidpoint = midpoint
                val target = if (config.distantPinchEnabled && gazeTargetWindowId != null) gazeTargetWindowId else null
                if (target != null) {
                    tracker.distantClick = true
                    tracker.pinchTarget = target
                    events += GestureEvent.DistantPinchClick(
                        timestampMillis = t,
                        hand = side,
                        gazeOrigin = gaze?.origin ?: Vec3.ZERO,
                        gazeDirection = gaze?.direction ?: Vec3.FORWARD,
                        targetWindowId = target,
                    )
                } else {
                    tracker.distantClick = false
                    tracker.pinchTarget = nearTargetWindowId
                    events += GestureEvent.PinchStarted(t, side, midpoint, nearTargetWindowId)
                }
            } else if (tracker.pinching && ratio >= config.pinchReleaseRatio) {
                if (!tracker.distantClick) {
                    events += GestureEvent.PinchEnded(t, side, tracker.pinchTarget)
                }
                tracker.pinching = false
                tracker.distantClick = false
                tracker.pinchTarget = null
                tracker.lastMidpoint = null
            } else if (tracker.pinching && !tracker.distantClick) {
                val previous = tracker.lastMidpoint
                if (previous != null) {
                    val delta = midpoint - previous
                    if (delta.length() > config.dragEpsilonMeters) {
                        pendingDrags += PendingDrag(side, delta, midpoint)
                    }
                }
                tracker.lastMidpoint = midpoint
            }
        }

        // 3. Two-hand pinch + pull/twist → scale and curvature.
        val left = trackers[HandSide.LEFT]
        val right = trackers[HandSide.RIGHT]
        val twoHandNow = config.twoHandTransformEnabled &&
            left != null && right != null &&
            left.pinching && right.pinching &&
            !left.distantClick && !right.distantClick &&
            pinchMetrics[HandSide.LEFT] != null && pinchMetrics[HandSide.RIGHT] != null

        if (twoHandNow) {
            val leftMid = pinchMetrics.getValue(HandSide.LEFT).first
            val rightMid = pinchMetrics.getValue(HandSide.RIGHT).first
            val distance = leftMid.distanceTo(rightMid)
            val angleDeg = Math.toDegrees(
                atan2((rightMid.y - leftMid.y).toDouble(), (rightMid.x - leftMid.x).toDouble()),
            ).toFloat()
            if (!twoHandActive) {
                twoHandActive = true
                twoHandLastDistance = distance
                twoHandLastAngleDeg = angleDeg
            } else {
                val scaleDelta = if (twoHandLastDistance > 0.01f) distance / twoHandLastDistance else 1f
                val twist = normalizeDegrees(angleDeg - twoHandLastAngleDeg)
                events += GestureEvent.TwoHandTransform(
                    timestampMillis = t,
                    scaleDelta = scaleDelta.coerceIn(0.4f, 2.5f),
                    curveDeltaDeg = twist.coerceIn(-30f, 30f),
                    twistDeg = twist,
                )
                twoHandLastDistance = distance
                twoHandLastAngleDeg = angleDeg
            }
        } else if (twoHandActive) {
            twoHandActive = false
            events += GestureEvent.TwoHandTransformEnded(t)
        }

        // 4. Single-hand drags (suppressed while two-hand manipulating).
        if (!twoHandActive) {
            for (drag in pendingDrags) {
                val tracker = trackers[drag.hand] ?: continue
                val dist = max(drag.midpoint.length(), 0.15f)
                val yawDelta = Math.toDegrees(atan2(drag.delta.x.toDouble(), dist.toDouble())).toFloat()
                val pitchDelta = Math.toDegrees(atan2(drag.delta.y.toDouble(), dist.toDouble())).toFloat()
                events += GestureEvent.PinchDrag(
                    timestampMillis = t,
                    hand = drag.hand,
                    delta = drag.delta,
                    midpoint = drag.midpoint,
                    yawDeltaDeg = yawDelta,
                    pitchDeltaDeg = pitchDelta,
                    targetWindowId = tracker.pinchTarget,
                )
            }
        }

        // 5. Palm-up radial menu bloom (dwell + hysteresis).
        val palmUpHands = mutableSetOf<HandSide>()
        for ((side, snapshot) in hands) {
            val tracker = trackers.getValue(side)
            val palmUp = isPalmUp(side, snapshot) && isFingersExtended(snapshot) && !tracker.pinching
            if (palmUp) palmUpHands += side
            if (tracker.palmMenuOwned && (tracker.pinching || !palmUp)) {
                events += GestureEvent.PalmMenuClosed(t, side)
                tracker.palmMenuOwned = false
                if (currentPalmMenuHand == side) {
                    currentPalmMenuHand = null
                    currentPalmMenuAnchor = null
                }
            }
            val eligible = config.allowsPalmMenu(side) && !tracker.pinching && !twoHandActive
            if (eligible && palmUp) {
                val since = tracker.palmUpSince ?: t.also { tracker.palmUpSince = t }
                if (!tracker.palmMenuOwned && currentPalmMenuHand == null &&
                    t - since >= config.palmDwellMillis
                ) {
                    val anchor = snapshot[HandJointType.PALM] ?: snapshot[HandJointType.WRIST] ?: Vec3.ZERO
                    tracker.palmMenuOwned = true
                    currentPalmMenuHand = side
                    currentPalmMenuAnchor = anchor
                    events += GestureEvent.PalmMenuOpened(t, side, anchor)
                }
            } else {
                tracker.palmUpSince = null
            }
        }

        // 6. Wrist flick detection (park / close).
        for ((side, snapshot) in hands) {
            val tracker = trackers.getValue(side)
            val wrist = snapshot[HandJointType.WRIST] ?: continue
            val unavailable = tracker.pinching || twoHandActive ||
                side in palmUpHands || tracker.palmMenuOwned || currentPalmMenuHand == side
            if (unavailable) {
                tracker.wristHistory.clear()
                continue
            }
            tracker.wristHistory.addLast(t to wrist)
            while (tracker.wristHistory.isNotEmpty() && t - tracker.wristHistory.first().first > config.flickHistoryMillis) {
                tracker.wristHistory.removeFirst()
            }
            if (tracker.wristHistory.size >= 2) {
                val oldest = tracker.wristHistory.first()
                val newest = tracker.wristHistory.last()
                val dtSeconds = (newest.first - oldest.first) / 1000f
                if (dtSeconds >= 0.03f) {
                    val velocity = (newest.second - oldest.second) / dtSeconds
                    val speed = velocity.length()
                    if (speed >= config.flickVelocityMetersPerSec &&
                        t - tracker.lastFlickAtMillis >= config.flickCooldownMillis
                    ) {
                        val direction = classifyFlick(velocity, speed)
                        if (direction != null) {
                            tracker.lastFlickAtMillis = t
                            tracker.wristHistory.clear()
                            events += GestureEvent.WristFlick(t, side, direction, speed)
                        }
                    }
                }
            }
        }

        // 7. Publish consolidated gesture state.
        val trackedSides = hands.keys.toSet()
        val pinchHand = trackers.values.firstOrNull { it.pinching && !it.distantClick }?.side
        val pinchTracker = pinchHand?.let { trackers[it] }
        val currentPinchMidpoint = pinchHand?.let { pinchMetrics[it]?.first ?: pinchTracker?.lastMidpoint }
        val distantActive = trackers.values.any { it.pinching && it.distantClick }
        val flickEvent = events.filterIsInstance<GestureEvent.WristFlick>().lastOrNull()
        val activeGesture = when {
            twoHandActive -> GestureType.TWO_HAND_TRANSFORM
            currentPalmMenuHand != null -> GestureType.PALM_MENU
            distantActive -> GestureType.DISTANT_CLICK
            pinchHand != null -> GestureType.PINCH_DRAG
            flickEvent != null -> GestureType.WRIST_FLICK
            trackedSides.isNotEmpty() -> GestureType.HOVER
            else -> GestureType.NONE
        }
        val previous = _state.value
        _state.value = HandGestureState(
            trackedHands = trackedSides,
            activeGesture = activeGesture,
            pinchActive = pinchHand != null,
            pinchHand = pinchHand,
            pinchMidpoint = currentPinchMidpoint,
            pinchTargetWindowId = pinchTracker?.pinchTarget,
            twoHandActive = twoHandActive,
            palmMenuVisible = currentPalmMenuHand != null,
            palmMenuHand = currentPalmMenuHand,
            palmMenuAnchor = currentPalmMenuAnchor,
            lastFlickDirection = flickEvent?.direction ?: previous.lastFlickDirection,
            lastEventAtMillis = if (events.isNotEmpty()) t else previous.lastEventAtMillis,
        )
        return events
    }

    private fun isPalmUp(side: HandSide, snapshot: HandSnapshot): Boolean {
        val wrist = snapshot[HandJointType.WRIST] ?: return false
        val middleMcp = snapshot[HandJointType.MIDDLE_PROXIMAL] ?: return false
        val indexMcp = snapshot[HandJointType.INDEX_PROXIMAL] ?: return false
        val littleMcp = snapshot[HandJointType.LITTLE_PROXIMAL] ?: return false
        val fingerDir = (middleMcp - wrist).normalized()
        val across = (indexMcp - littleMcp).normalized()
        if (fingerDir == Vec3.ZERO || across == Vec3.ZERO) return false
        val normal = if (side == HandSide.LEFT) fingerDir.cross(across) else across.cross(fingerDir)
        return normal.normalized().y >= config.palmUpNormalThreshold
    }

    private fun isFingersExtended(snapshot: HandSnapshot): Boolean {
        val wrist = snapshot[HandJointType.WRIST] ?: return false
        val fingers = listOf(
            HandJointType.INDEX_PROXIMAL to HandJointType.INDEX_TIP,
            HandJointType.MIDDLE_PROXIMAL to HandJointType.MIDDLE_TIP,
            HandJointType.RING_PROXIMAL to HandJointType.RING_TIP,
            HandJointType.LITTLE_PROXIMAL to HandJointType.LITTLE_TIP,
        )
        var checked = 0
        for ((mcpType, tipType) in fingers) {
            val mcp = snapshot[mcpType] ?: continue
            val tip = snapshot[tipType] ?: continue
            checked++
            val mcpDist = max(wrist.distanceTo(mcp), 0.005f)
            if (wrist.distanceTo(tip) < mcpDist * 1.28f) return false
        }
        return checked >= 2
    }

    private fun classifyFlick(velocity: Vec3, speed: Float): FlickDirection? {
        val ax = abs(velocity.x)
        val ay = abs(velocity.y)
        val az = abs(velocity.z)
        val dominant = max(ax, max(ay, az))
        if (dominant < config.flickAxisThreshold * speed) return null
        return when {
            dominant == ax -> if (velocity.x < 0f) FlickDirection.LEFT else FlickDirection.RIGHT
            dominant == ay -> if (velocity.y < 0f) FlickDirection.DOWN else FlickDirection.UP
            else -> if (velocity.z >= 0f) FlickDirection.FORWARD else FlickDirection.BACK
        }
    }

    private fun normalizeDegrees(angle: Float): Float {
        var value = angle
        while (value > 180f) value -= 360f
        while (value < -180f) value += 360f
        return value
    }

    private companion object {
        /** A gap this long between frames means the XR session likely paused/restarted. */
        const val SESSION_GAP_MILLIS = 500L
    }
}
