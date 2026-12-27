package com.bloodaura.core.gestures

import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class MicroGestureType {
    SELECT,
    BACK,
    SUMMON_VOICE_ORB,
    TOGGLE_DIMMING_WHEEL,
    PRECISION_SCROLL,
}

sealed interface MicroGestureEvent {
    val timestampMillis: Long
    val type: MicroGestureType
    val hand: HandSide

    /** Index-thumb quick tap. */
    data class Select(
        override val timestampMillis: Long,
        override val hand: HandSide,
        val position: Vec3,
    ) : MicroGestureEvent {
        override val type: MicroGestureType get() = MicroGestureType.SELECT
    }

    /** Middle-thumb snap. */
    data class Back(
        override val timestampMillis: Long,
        override val hand: HandSide,
        val position: Vec3,
    ) : MicroGestureEvent {
        override val type: MicroGestureType get() = MicroGestureType.BACK
    }

    /** Ring-thumb double-tap. */
    data class SummonVoiceOrb(
        override val timestampMillis: Long,
        override val hand: HandSide,
        val position: Vec3,
    ) : MicroGestureEvent {
        override val type: MicroGestureType get() = MicroGestureType.SUMMON_VOICE_ORB
    }

    /** Pinky-thumb long hold. */
    data class ToggleDimmingWheel(
        override val timestampMillis: Long,
        override val hand: HandSide,
        val position: Vec3,
    ) : MicroGestureEvent {
        override val type: MicroGestureType get() = MicroGestureType.TOGGLE_DIMMING_WHEEL
    }

    /**
     * Continuous scroll while the thumb slides along the index finger.
     * Positive [delta] is motion toward the index fingertip, negative toward
     * the knuckle; values are already scaled by [MicroGestureConfig.scrollGain].
     */
    data class PrecisionScroll(
        override val timestampMillis: Long,
        override val hand: HandSide,
        val delta: Float,
        val cumulativeDelta: Float,
        val position: Vec3,
    ) : MicroGestureEvent {
        override val type: MicroGestureType get() = MicroGestureType.PRECISION_SCROLL
    }

    /** Emitted when a precision-scroll contact ends or the hand is lost. */
    data class PrecisionScrollEnded(
        override val timestampMillis: Long,
        override val hand: HandSide,
        val totalDelta: Float,
    ) : MicroGestureEvent {
        override val type: MicroGestureType get() = MicroGestureType.PRECISION_SCROLL
    }
}

data class MicroGestureConfig(
    /** Thumb-to-finger contact enters when gap / palm length <= this. */
    val contactEnterRatio: Float = 0.30f,
    /** Contact releases when gap / palm length rises above this (hysteresis). */
    val contactExitRatio: Float = 0.46f,
    /** Maximum contact duration for a quick tap / snap. */
    val tapMaxMillis: Long = 260L,
    /** Maximum contact duration for a middle-thumb snap. */
    val middleSnapMaxMillis: Long = 220L,
    /** Minimum thumb-middle separation speed (m/s) at release for a snap. */
    val snapMinVelocityMetersPerSec: Float = 0.45f,
    /** Maximum delay between two ring-thumb taps. */
    val doubleTapWindowMillis: Long = 420L,
    /** How long the pinky-thumb contact must be held. */
    val pinkyHoldMillis: Long = 420L,
    /** Travel along the index finger (meters) before a contact becomes a scroll. */
    val scrollActivationMeters: Float = 0.008f,
    /** Scroll units emitted per meter of thumb travel along the index finger. */
    val scrollGain: Float = 300f,
    /** Deltas below this magnitude are suppressed. */
    val scrollStepEpsilon: Float = 1e-4f,
    val minPalmScaleMeters: Float = 0.02f,
)

data class MicroGestureState(
    val trackedHands: Set<HandSide> = emptySet(),
    val activeScrollHand: HandSide? = null,
    val lastGesture: MicroGestureType? = null,
    val lastEventAtMillis: Long = 0L,
)

/**
 * Low-fatigue "lap level" micro-gesture recogniser for XREAL Aura's 26-joint
 * bare-hand tracking. All gestures use tiny thumb-to-finger contacts near the
 * lap so the user never needs to raise an arm:
 *
 *  - index-thumb quick tap → [MicroGestureEvent.Select]
 *  - middle-thumb snap → [MicroGestureEvent.Back]
 *  - ring-thumb double-tap → [MicroGestureEvent.SummonVoiceOrb]
 *  - pinky-thumb hold → [MicroGestureEvent.ToggleDimmingWheel]
 *  - thumb slide along index finger → continuous [MicroGestureEvent.PrecisionScroll]
 *
 * Pure Kotlin and deterministic for JVM unit tests.
 */
class MicroGestureRecognizer(
    initialConfig: MicroGestureConfig = MicroGestureConfig(),
) {
    var config: MicroGestureConfig = initialConfig
        private set

    private val _state = MutableStateFlow(MicroGestureState())
    val state: StateFlow<MicroGestureState> = _state

    private val trackers = mutableMapOf<HandSide, HandTracker>()

    fun updateConfig(newConfig: MicroGestureConfig) {
        config = newConfig
    }

    fun reset() {
        trackers.clear()
        _state.value = MicroGestureState()
    }

    fun onHandFrame(frame: HandFrame): List<MicroGestureEvent> = process(frame)

    /** Feeds one hand-tracking frame and returns every micro-gesture event it produced. */
    fun process(frame: HandFrame): List<MicroGestureEvent> {
        val t = frame.timestampMillis
        val events = mutableListOf<MicroGestureEvent>()
        val hands: Map<HandSide, HandSnapshot> = frame.hands
            .filter { it.isValid }
            .associateBy { it.side }

        val lostSides = trackers.keys.filter { it !in hands }
        for (side in lostSides) {
            val tracker = trackers.remove(side) ?: continue
            resetHand(tracker, t, events)
        }

        for ((_, snapshot) in hands) {
            val tracker = trackers.getOrPut(snapshot.side) { HandTracker(snapshot.side) }
            processHand(tracker, snapshot, t, events)
        }

        val previous = _state.value
        val activeScroll = trackers.values.firstOrNull {
            it.indexScrollActive && it.indexGate.engaged
        }?.side
        _state.value = MicroGestureState(
            trackedHands = hands.keys.toSet(),
            activeScrollHand = activeScroll,
            lastGesture = events.lastOrNull()?.type ?: previous.lastGesture,
            lastEventAtMillis = if (events.isNotEmpty()) t else previous.lastEventAtMillis,
        )
        return events
    }

    // ── Per-hand state machine ──────────────────────────────────────────────

    private fun processHand(
        tracker: HandTracker,
        snapshot: HandSnapshot,
        t: Long,
        events: MutableList<MicroGestureEvent>,
    ) {
        val side = tracker.side
        val wrist = snapshot[HandJointType.WRIST]
        val thumbTip = snapshot[HandJointType.THUMB_TIP]
        val indexTip = snapshot[HandJointType.INDEX_TIP]
        val middleTip = snapshot[HandJointType.MIDDLE_TIP]
        val ringTip = snapshot[HandJointType.RING_TIP]
        val littleTip = snapshot[HandJointType.LITTLE_TIP]
        if (wrist == null || thumbTip == null || indexTip == null ||
            middleTip == null || ringTip == null || littleTip == null
        ) {
            resetHand(tracker, t, events)
            return
        }

        val anchor = snapshot[HandJointType.MIDDLE_PROXIMAL]
            ?: snapshot[HandJointType.MIDDLE_METACARPAL]
            ?: snapshot[HandJointType.INDEX_PROXIMAL]
            ?: snapshot[HandJointType.PALM]
            ?: wrist
        val palmScale = max(wrist.distanceTo(anchor), config.minPalmScaleMeters)

        val indexChain = listOfNotNull(
            snapshot[HandJointType.INDEX_PROXIMAL],
            snapshot[HandJointType.INDEX_INTERMEDIATE],
            snapshot[HandJointType.INDEX_DISTAL],
            indexTip,
        )
        val indexChainGap = minDistanceToPolyline(thumbTip, indexChain)
        val indexTipGap = thumbTip.distanceTo(indexTip)
        val middleGap = thumbTip.distanceTo(middleTip)
        val ringGap = thumbTip.distanceTo(ringTip)
        val littleGap = thumbTip.distanceTo(littleTip)

        val indexEligible = indexChainGap <= min(middleGap, min(ringGap, littleGap)) + 1e-5f
        val middleEligible = middleGap <= min(indexChainGap, min(ringGap, littleGap)) + 1e-5f &&
            middleGap <= indexTipGap + 1e-5f
        val ringEligible = ringGap <= min(indexChainGap, min(middleGap, littleGap)) + 1e-5f
        val littleEligible = littleGap <= min(indexChainGap, min(middleGap, ringGap)) + 1e-5f

        // Index-thumb contact: tap OR slide along the index finger.
        val indexAxisBase = snapshot[HandJointType.INDEX_PROXIMAL] ?: indexChain.firstOrNull() ?: indexTip
        val rawAxis = (indexTip - indexAxisBase).normalized()
        val indexAxis = if (rawAxis == Vec3.ZERO) Vec3.FORWARD else rawAxis
        processIndex(
            tracker = tracker,
            side = side,
            thumbTip = thumbTip,
            indexTip = indexTip,
            indexChainGap = indexChainGap,
            indexTipGap = indexTipGap,
            palmScale = palmScale,
            indexAxis = indexAxis,
            eligible = indexEligible,
            t = t,
            events = events,
        )
        processMiddle(
            tracker = tracker,
            side = side,
            thumbTip = thumbTip,
            middleGap = middleGap,
            palmScale = palmScale,
            eligible = middleEligible,
            t = t,
            events = events,
        )
        processRing(
            tracker = tracker,
            side = side,
            thumbTip = thumbTip,
            ringGap = ringGap,
            palmScale = palmScale,
            eligible = ringEligible,
            t = t,
            events = events,
        )
        processLittle(
            tracker = tracker,
            side = side,
            thumbTip = thumbTip,
            littleGap = littleGap,
            palmScale = palmScale,
            eligible = littleEligible,
            t = t,
            events = events,
        )
    }

    private fun processIndex(
        tracker: HandTracker,
        side: HandSide,
        thumbTip: Vec3,
        indexTip: Vec3,
        indexChainGap: Float,
        indexTipGap: Float,
        palmScale: Float,
        indexAxis: Vec3,
        eligible: Boolean,
        t: Long,
        events: MutableList<MicroGestureEvent>,
    ) {
        val ratio = indexChainGap / palmScale
        val wasEngaged = tracker.indexGate.engaged
        val engaged = tracker.indexGate.update(
            ratio = ratio,
            eligible = eligible,
            enterRatio = config.contactEnterRatio,
            exitRatio = config.contactExitRatio,
        )

        if (engaged && wasEngaged) {
            val lastThumb = tracker.indexLastThumb
            val along = if (lastThumb != null) (thumbTip - lastThumb).dot(indexAxis) else 0f
            tracker.indexScrollTravel += along
            if (!tracker.indexScrollActive) {
                if (abs(tracker.indexScrollTravel) >= config.scrollActivationMeters) {
                    tracker.indexScrollActive = true
                    tracker.indexCumulativeScroll = tracker.indexScrollTravel
                    val delta = tracker.indexScrollTravel * config.scrollGain
                    if (abs(delta) > config.scrollStepEpsilon) {
                        events += MicroGestureEvent.PrecisionScroll(
                            timestampMillis = t,
                            hand = side,
                            delta = delta,
                            cumulativeDelta = tracker.indexCumulativeScroll * config.scrollGain,
                            position = thumbTip,
                        )
                    }
                }
            } else {
                tracker.indexCumulativeScroll += along
                val delta = along * config.scrollGain
                if (abs(delta) > config.scrollStepEpsilon) {
                    events += MicroGestureEvent.PrecisionScroll(
                        timestampMillis = t,
                        hand = side,
                        delta = delta,
                        cumulativeDelta = tracker.indexCumulativeScroll * config.scrollGain,
                        position = thumbTip,
                    )
                }
            }
            tracker.indexLastThumb = thumbTip
        } else if (engaged) {
            tracker.indexContactStartMs = t
            tracker.indexStartedNearTip = (indexTipGap / palmScale) <= config.contactEnterRatio
            tracker.indexScrollActive = false
            tracker.indexScrollTravel = 0f
            tracker.indexCumulativeScroll = 0f
            tracker.indexLastThumb = thumbTip
        } else if (wasEngaged) {
            if (tracker.indexScrollActive) {
                events += MicroGestureEvent.PrecisionScrollEnded(
                    timestampMillis = t,
                    hand = side,
                    totalDelta = tracker.indexCumulativeScroll * config.scrollGain,
                )
            } else if (tracker.indexStartedNearTip &&
                t - tracker.indexContactStartMs <= config.tapMaxMillis &&
                abs(tracker.indexScrollTravel) < config.scrollActivationMeters
            ) {
                events += MicroGestureEvent.Select(
                    timestampMillis = t,
                    hand = side,
                    position = thumbTip,
                )
            }
            tracker.clearIndex()
        } else {
            tracker.indexLastThumb = null
        }
    }

    private fun processMiddle(
        tracker: HandTracker,
        side: HandSide,
        thumbTip: Vec3,
        middleGap: Float,
        palmScale: Float,
        eligible: Boolean,
        t: Long,
        events: MutableList<MicroGestureEvent>,
    ) {
        val ratio = middleGap / palmScale
        val wasEngaged = tracker.middleGate.engaged
        val engaged = tracker.middleGate.update(
            ratio = ratio,
            eligible = eligible,
            enterRatio = config.contactEnterRatio,
            exitRatio = config.contactExitRatio,
        )

        if (engaged && !wasEngaged) {
            tracker.middleContactStartMs = t
            tracker.middleLastGapMeters = middleGap
            tracker.middleLastGapAtMs = t
        } else if (engaged) {
            tracker.middleLastGapMeters = middleGap
            tracker.middleLastGapAtMs = t
        } else if (wasEngaged) {
            val dtMillis = (t - tracker.middleLastGapAtMs).coerceAtLeast(1L)
            val velocity = (middleGap - tracker.middleLastGapMeters) / (dtMillis / 1000f)
            val duration = t - tracker.middleContactStartMs
            if (duration <= config.middleSnapMaxMillis &&
                velocity >= config.snapMinVelocityMetersPerSec
            ) {
                events += MicroGestureEvent.Back(
                    timestampMillis = t,
                    hand = side,
                    position = thumbTip,
                )
            }
            tracker.middleLastGapMeters = middleGap
            tracker.middleLastGapAtMs = t
        }
    }

    private fun processRing(
        tracker: HandTracker,
        side: HandSide,
        thumbTip: Vec3,
        ringGap: Float,
        palmScale: Float,
        eligible: Boolean,
        t: Long,
        events: MutableList<MicroGestureEvent>,
    ) {
        if (tracker.ringPendingTap && !tracker.ringGate.engaged &&
            t - tracker.ringLastTapReleaseMs > config.doubleTapWindowMillis
        ) {
            tracker.ringPendingTap = false
        }

        val ratio = ringGap / palmScale
        val wasEngaged = tracker.ringGate.engaged
        val engaged = tracker.ringGate.update(
            ratio = ratio,
            eligible = eligible,
            enterRatio = config.contactEnterRatio,
            exitRatio = config.contactExitRatio,
        )

        if (engaged && !wasEngaged) {
            tracker.ringContactStartMs = t
        } else if (!engaged && wasEngaged) {
            val duration = t - tracker.ringContactStartMs
            if (duration <= config.tapMaxMillis) {
                if (tracker.ringPendingTap &&
                    t - tracker.ringLastTapReleaseMs <= config.doubleTapWindowMillis
                ) {
                    tracker.ringPendingTap = false
                    tracker.ringLastTapReleaseMs = Long.MIN_VALUE / 4
                    events += MicroGestureEvent.SummonVoiceOrb(
                        timestampMillis = t,
                        hand = side,
                        position = thumbTip,
                    )
                } else {
                    tracker.ringPendingTap = true
                    tracker.ringLastTapReleaseMs = t
                }
            } else if (tracker.ringPendingTap &&
                t - tracker.ringLastTapReleaseMs > config.doubleTapWindowMillis
            ) {
                tracker.ringPendingTap = false
            }
        }
    }

    private fun processLittle(
        tracker: HandTracker,
        side: HandSide,
        thumbTip: Vec3,
        littleGap: Float,
        palmScale: Float,
        eligible: Boolean,
        t: Long,
        events: MutableList<MicroGestureEvent>,
    ) {
        val ratio = littleGap / palmScale
        val wasEngaged = tracker.littleGate.engaged
        val engaged = tracker.littleGate.update(
            ratio = ratio,
            eligible = eligible,
            enterRatio = config.contactEnterRatio,
            exitRatio = config.contactExitRatio,
        )

        if (engaged && !wasEngaged) {
            tracker.littleContactStartMs = t
            tracker.littleHoldTriggered = false
        } else if (engaged) {
            if (!tracker.littleHoldTriggered &&
                t - tracker.littleContactStartMs >= config.pinkyHoldMillis
            ) {
                tracker.littleHoldTriggered = true
                events += MicroGestureEvent.ToggleDimmingWheel(
                    timestampMillis = t,
                    hand = side,
                    position = thumbTip,
                )
            }
        } else if (wasEngaged) {
            tracker.littleHoldTriggered = false
        }
    }

    private fun resetHand(
        tracker: HandTracker,
        timestampMillis: Long,
        events: MutableList<MicroGestureEvent>,
    ) {
        if (tracker.indexScrollActive && tracker.indexGate.engaged) {
            events += MicroGestureEvent.PrecisionScrollEnded(
                timestampMillis = timestampMillis,
                hand = tracker.side,
                totalDelta = tracker.indexCumulativeScroll * config.scrollGain,
            )
        }
        tracker.indexGate.reset()
        tracker.clearIndex()
        tracker.middleGate.reset()
        tracker.middleLastGapMeters = 0f
        tracker.middleLastGapAtMs = 0L
        tracker.ringGate.reset()
        tracker.ringPendingTap = false
        tracker.ringLastTapReleaseMs = Long.MIN_VALUE / 4
        tracker.littleGate.reset()
        tracker.littleHoldTriggered = false
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private class ContactGate {
        var engaged: Boolean = false

        fun update(ratio: Float, eligible: Boolean, enterRatio: Float, exitRatio: Float): Boolean {
            if (!eligible) {
                engaged = false
                return false
            }
            if (engaged) {
                if (ratio > exitRatio) engaged = false
            } else if (ratio <= enterRatio) {
                engaged = true
            }
            return engaged
        }

        fun reset() {
            engaged = false
        }
    }

    private class HandTracker(val side: HandSide) {
        val indexGate = ContactGate()
        var indexContactStartMs: Long = 0L
        var indexStartedNearTip: Boolean = false
        var indexScrollActive: Boolean = false
        var indexScrollTravel: Float = 0f
        var indexCumulativeScroll: Float = 0f
        var indexLastThumb: Vec3? = null

        val middleGate = ContactGate()
        var middleContactStartMs: Long = 0L
        var middleLastGapMeters: Float = 0f
        var middleLastGapAtMs: Long = 0L

        val ringGate = ContactGate()
        var ringContactStartMs: Long = 0L
        var ringPendingTap: Boolean = false
        var ringLastTapReleaseMs: Long = Long.MIN_VALUE / 4

        val littleGate = ContactGate()
        var littleContactStartMs: Long = 0L
        var littleHoldTriggered: Boolean = false

        fun clearIndex() {
            indexStartedNearTip = false
            indexScrollActive = false
            indexScrollTravel = 0f
            indexCumulativeScroll = 0f
            indexLastThumb = null
        }
    }

    private fun minDistanceToPolyline(point: Vec3, points: List<Vec3>): Float {
        if (points.isEmpty()) return Float.MAX_VALUE
        if (points.size == 1) return point.distanceTo(points[0])
        var best = Float.MAX_VALUE
        for (i in 0 until points.size - 1) {
            val d = distanceToSegment(point, points[i], points[i + 1])
            if (d < best) best = d
        }
        return best
    }

    private fun distanceToSegment(point: Vec3, a: Vec3, b: Vec3): Float {
        val ab = b - a
        val lenSq = ab.dot(ab)
        if (lenSq < 1e-10f) return point.distanceTo(a)
        val fraction = ((point - a).dot(ab) / lenSq).coerceIn(0f, 1f)
        val projection = a + ab * fraction
        return point.distanceTo(projection)
    }
}
