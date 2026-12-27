package com.bloodaura.core.gestures

import com.bloodaura.core.hardware.GazeRay
import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max

/**
 * A billboarded UI target on a distant panel (e.g. a 3 m cinema or browser
 * panel). [right] and [up] are unit axes in Aura's head-relative frame; the
 * rectangle spans ±[halfWidthMeters] along [right] and ±[halfHeightMeters]
 * along [up] around [center].
 */
data class GazeTarget(
    val id: String,
    val panelId: String? = null,
    val center: Vec3,
    val halfWidthMeters: Float = 0.02f,
    val halfHeightMeters: Float = 0.02f,
    val right: Vec3 = Vec3(1f, 0f, 0f),
    val up: Vec3 = Vec3(0f, 1f, 0f),
    /** Scales the magnetic capture radius for this target. */
    val magneticScale: Float = 1f,
    val enabled: Boolean = true,
)

data class GazeFusionConfig(
    val minCutoffHz: Float = 1.0f,
    val beta: Float = 0.7f,
    val derivativeCutoffHz: Float = 1.0f,
    /** Blend weight of the eye ray versus the head ray when both are supplied. */
    val eyeWeight: Float = 0.65f,
    /** Base magnetic capture radius in degrees around a target. */
    val magneticRadiusDeg: Float = 0.9f,
    /** Extra capture margin and switching stickiness for the anchored target. */
    val magneticHysteresisDeg: Float = 0.35f,
    /** How long a target must remain candidate before it locks focus. */
    val dwellMillis: Long = 140L,
    /** Grace period before a locked target is released when no target is eligible. */
    val releaseGraceMillis: Long = 120L,
    val maxDistanceMeters: Float = 6f,
    val pinchStartRatio: Float = 0.30f,
    val pinchReleaseRatio: Float = 0.46f,
    val minPalmScaleMeters: Float = 0.02f,
    val preferredHand: HandSide? = null,
)

data class GazeFusionSample(
    val timestampMillis: Long,
    val headRay: GazeRay? = null,
    val eyeRay: GazeRay? = null,
    val handFrame: HandFrame? = null,
)

sealed interface GazeFusionEvent {
    val timestampMillis: Long

    /** Locked focus changed (acquired, switched, or released when [targetId] is null). */
    data class FocusChanged(
        override val timestampMillis: Long,
        val previousTargetId: String?,
        val targetId: String?,
        val panelId: String?,
        val gazePoint: Vec3?,
        val distanceMeters: Float?,
    ) : GazeFusionEvent

    /** A subtle pinch confirmed the currently focused target. */
    data class PinchSelected(
        override val timestampMillis: Long,
        val targetId: String,
        val panelId: String?,
        val hand: HandSide,
        val gazeOrigin: Vec3,
        val gazeDirection: Vec3,
        val gazePoint: Vec3,
        val distanceMeters: Float,
        val locked: Boolean,
    ) : GazeFusionEvent
}

data class GazeFusionState(
    val filteredRay: GazeRay? = null,
    val candidateTargetId: String? = null,
    val candidatePanelId: String? = null,
    val lockedTargetId: String? = null,
    val lockedPanelId: String? = null,
    val gazePoint: Vec3? = null,
    val distanceMeters: Float? = null,
    val dwellProgress: Float = 0f,
    val pinchActive: Boolean = false,
    val pinchingHand: HandSide? = null,
    val lastEventAtMillis: Long = 0L,
)

/**
 * Gaze + pinch fusion engine for distant 3 m cinema/browser panels.
 *
 * Pipeline per frame:
 *  1. Blend head and eye rays (eye weighted by [GazeFusionConfig.eyeWeight]).
 *  2. Smooth the blended direction with a 3D [OneEuroFilter3D] so micro
 *     head-tracking jitter never shakes the cursor.
 *  3. Find the best magnetic target: an exact 3D quad hit or a target within
 *     [GazeFusionConfig.magneticRadiusDeg] of the ray.
 *  4. Apply dwell + hysteresis: a candidate must stay targeted for
 *     [GazeFusionConfig.dwellMillis] before it locks, and an already anchored
 *     target gets a sticky margin before another target can take over.
 *  5. A subtle thumb-index pinch on the locked target emits [PinchSelected]
 *     (once per pinch, on pinch start), making tiny distant buttons easy to hit.
 */
class GazePinchFusionResolver(
    initialTargets: List<GazeTarget> = emptyList(),
    initialConfig: GazeFusionConfig = GazeFusionConfig(),
) {
    var config: GazeFusionConfig = initialConfig
        private set

    private var targets: List<GazeTarget> = initialTargets
    private var filter = OneEuroFilter3D(
        minCutoffHz = initialConfig.minCutoffHz,
        beta = initialConfig.beta,
        derivativeCutoffHz = initialConfig.derivativeCutoffHz,
    )

    private val _state = MutableStateFlow(GazeFusionState())
    val state: StateFlow<GazeFusionState> = _state

    private var candidateId: String? = null
    private var lockedId: String? = null
    private var lockedPanelId: String? = null
    private var lockedEval: TargetEval? = null
    private var dwellStartMs: Long? = null
    private var noCandidateSinceMs: Long? = null
    private var pinchActive: Boolean = false

    fun updateConfig(newConfig: GazeFusionConfig) {
        val filterChanged = newConfig.minCutoffHz != config.minCutoffHz ||
            newConfig.beta != config.beta ||
            newConfig.derivativeCutoffHz != config.derivativeCutoffHz
        config = newConfig
        if (filterChanged) {
            filter = OneEuroFilter3D(
                minCutoffHz = newConfig.minCutoffHz,
                beta = newConfig.beta,
                derivativeCutoffHz = newConfig.derivativeCutoffHz,
            )
        }
    }

    fun setTargets(newTargets: List<GazeTarget>) {
        targets = newTargets
        val activeIds = newTargets.filter { it.enabled }.map { it.id }.toSet()
        if (candidateId != null && candidateId !in activeIds) {
            candidateId = null
            dwellStartMs = null
        }
        if (lockedId != null && lockedId !in activeIds) {
            lockedId = null
            lockedPanelId = null
            lockedEval = null
            _state.value = _state.value.copy(
                lockedTargetId = null,
                lockedPanelId = null,
            )
        }
    }

    fun reset() {
        filter.reset()
        candidateId = null
        lockedId = null
        lockedPanelId = null
        lockedEval = null
        dwellStartMs = null
        noCandidateSinceMs = null
        pinchActive = false
        _state.value = GazeFusionState()
    }

    fun update(sample: GazeFusionSample): List<GazeFusionEvent> =
        updateInternal(sample.timestampMillis, sample.headRay, sample.eyeRay, sample.handFrame)

    fun update(
        timestampMillis: Long,
        headRay: GazeRay?,
        eyeRay: GazeRay? = null,
        handFrame: HandFrame? = null,
    ): List<GazeFusionEvent> =
        updateInternal(timestampMillis, headRay, eyeRay, handFrame)

    private fun updateInternal(
        timestampMillis: Long,
        headRay: GazeRay?,
        eyeRay: GazeRay?,
        handFrame: HandFrame?,
    ): List<GazeFusionEvent> {
        val events = mutableListOf<GazeFusionEvent>()
        val previousState = _state.value

        // 1-2. Blend head/eye rays and stabilise with the One-Euro filter.
        val combined = combineRays(headRay, eyeRay)
        var rayDir: Vec3? = null
        var rayOrigin = Vec3.ZERO
        var filteredRay: GazeRay? = previousState.filteredRay
        if (combined != null) {
            val rawDir = combined.direction.normalized()
            val smoothedDir = filter.filterMillis(rawDir, timestampMillis).normalized()
            val finalDir = if (smoothedDir == Vec3.ZERO) rawDir else smoothedDir
            filteredRay = GazeRay(origin = combined.origin, direction = finalDir)
            rayDir = finalDir
            rayOrigin = combined.origin
        }

        // 3-4. Magnetic target selection with dwell + hysteresis.
        val anchorId = lockedId ?: candidateId
        val chosenEval = if (rayDir != null) {
            chooseTarget(rayOrigin, rayDir, anchorId)
        } else {
            null
        }
        var dwellProgress = previousState.dwellProgress

        if (chosenEval == null) {
            candidateId = null
            dwellStartMs = null
            dwellProgress = 0f
            if (lockedId != null) {
                if (noCandidateSinceMs == null) noCandidateSinceMs = timestampMillis
                val since = noCandidateSinceMs ?: timestampMillis
                if (timestampMillis - since >= config.releaseGraceMillis) {
                    val previousId = lockedId
                    lockedId = null
                    lockedPanelId = null
                    lockedEval = null
                    noCandidateSinceMs = null
                    events += GazeFusionEvent.FocusChanged(
                        timestampMillis = timestampMillis,
                        previousTargetId = previousId,
                        targetId = null,
                        panelId = null,
                        gazePoint = null,
                        distanceMeters = null,
                    )
                }
            } else {
                noCandidateSinceMs = null
            }
        } else {
            noCandidateSinceMs = null
            val chosenId = chosenEval.target.id
            if (candidateId != chosenId) {
                candidateId = chosenId
                dwellStartMs = timestampMillis
                if (lockedId == chosenId) {
                    lockedEval = chosenEval
                    dwellProgress = 1f
                } else if (config.dwellMillis <= 0L) {
                    val previousId = lockedId
                    lockedId = chosenId
                    lockedPanelId = chosenEval.target.panelId
                    lockedEval = chosenEval
                    dwellProgress = 1f
                    events += GazeFusionEvent.FocusChanged(
                        timestampMillis = timestampMillis,
                        previousTargetId = previousId,
                        targetId = chosenId,
                        panelId = chosenEval.target.panelId,
                        gazePoint = chosenEval.hitPoint,
                        distanceMeters = chosenEval.distanceMeters,
                    )
                } else {
                    dwellProgress = 0f
                }
            } else if (lockedId == chosenId) {
                lockedEval = chosenEval
                dwellProgress = 1f
            } else {
                val start = dwellStartMs ?: timestampMillis.also { dwellStartMs = it }
                val elapsed = timestampMillis - start
                if (config.dwellMillis <= 0L || elapsed >= config.dwellMillis) {
                    val previousId = lockedId
                    lockedId = chosenId
                    lockedPanelId = chosenEval.target.panelId
                    lockedEval = chosenEval
                    dwellProgress = 1f
                    events += GazeFusionEvent.FocusChanged(
                        timestampMillis = timestampMillis,
                        previousTargetId = previousId,
                        targetId = chosenId,
                        panelId = chosenEval.target.panelId,
                        gazePoint = chosenEval.hitPoint,
                        distanceMeters = chosenEval.distanceMeters,
                    )
                } else {
                    dwellProgress = (elapsed.toFloat() / config.dwellMillis.toFloat()).coerceIn(0f, 1f)
                }
            }
        }

        // 5. Subtle hand pinch confirms the locked target (or the best candidate).
        var pinchHand: HandSide? = if (pinchActive) previousState.pinchingHand else null
        val snapshot = selectHand(handFrame, config.preferredHand)
        if (snapshot == null) {
            pinchActive = false
            pinchHand = null
        } else {
            val wrist = snapshot[HandJointType.WRIST]
            val thumbTip = snapshot[HandJointType.THUMB_TIP]
            val indexTip = snapshot[HandJointType.INDEX_TIP]
            if (wrist == null || thumbTip == null || indexTip == null) {
                pinchActive = false
                pinchHand = null
            } else {
                val anchor = snapshot[HandJointType.MIDDLE_PROXIMAL]
                    ?: snapshot[HandJointType.INDEX_PROXIMAL]
                    ?: snapshot[HandJointType.PALM]
                    ?: wrist
                val palmScale = max(wrist.distanceTo(anchor), config.minPalmScaleMeters)
                val ratio = thumbTip.distanceTo(indexTip) / palmScale
                if (!pinchActive) {
                    if (ratio <= config.pinchStartRatio) {
                        pinchActive = true
                        pinchHand = snapshot.side
                        val selectionEval = lockedEval ?: chosenEval
                        if (selectionEval != null) {
                            val eventOrigin = filteredRay?.origin ?: rayOrigin
                            val eventDirection = filteredRay?.direction ?: Vec3.FORWARD
                            events += GazeFusionEvent.PinchSelected(
                                timestampMillis = timestampMillis,
                                targetId = selectionEval.target.id,
                                panelId = selectionEval.target.panelId,
                                hand = snapshot.side,
                                gazeOrigin = eventOrigin,
                                gazeDirection = eventDirection,
                                gazePoint = selectionEval.hitPoint,
                                distanceMeters = selectionEval.distanceMeters,
                                locked = lockedId == selectionEval.target.id,
                            )
                        }
                    }
                } else {
                    pinchHand = pinchHand ?: snapshot.side
                    if (ratio >= config.pinchReleaseRatio) {
                        pinchActive = false
                        pinchHand = null
                    }
                }
            }
        }

        val activeEval = if (lockedId != null) lockedEval else chosenEval
        _state.value = GazeFusionState(
            filteredRay = filteredRay,
            candidateTargetId = candidateId,
            candidatePanelId = if (candidateId != null) chosenEval?.target?.panelId else null,
            lockedTargetId = lockedId,
            lockedPanelId = lockedPanelId,
            gazePoint = activeEval?.hitPoint,
            distanceMeters = activeEval?.distanceMeters,
            dwellProgress = dwellProgress,
            pinchActive = pinchActive,
            pinchingHand = if (pinchActive) pinchHand else null,
            lastEventAtMillis = if (events.isNotEmpty()) timestampMillis else previousState.lastEventAtMillis,
        )
        return events
    }

    private data class TargetEval(
        val target: GazeTarget,
        val angularErrorDeg: Float,
        val exactHit: Boolean,
        val distanceMeters: Float,
        val hitPoint: Vec3,
    )

    private fun chooseTarget(origin: Vec3, direction: Vec3, anchorId: String?): TargetEval? {
        val eligible = mutableListOf<TargetEval>()
        for (target in targets) {
            if (!target.enabled) continue
            val eval = evaluateTarget(target, origin, direction) ?: continue
            val baseRadius = config.magneticRadiusDeg *
                target.magneticScale.coerceAtLeast(0.01f)
            val baseEligible = eval.exactHit || eval.angularErrorDeg <= baseRadius
            val anchorEligible = eval.exactHit ||
                eval.angularErrorDeg <= baseRadius + config.magneticHysteresisDeg
            if (target.id == anchorId) {
                if (anchorEligible) eligible += eval
            } else if (baseEligible) {
                eligible += eval
            }
        }
        if (eligible.isEmpty()) return null
        val best = eligible.minByOrNull { it.angularErrorDeg } ?: return null
        if (anchorId != null) {
            val anchor = eligible.firstOrNull { it.target.id == anchorId }
            if (anchor != null) {
                if (anchor === best) return anchor
                if (best.angularErrorDeg + config.magneticHysteresisDeg >= anchor.angularErrorDeg) {
                    return anchor
                }
            }
        }
        return best
    }

    private fun evaluateTarget(target: GazeTarget, origin: Vec3, direction: Vec3): TargetEval? {
        val toCenter = target.center - origin
        val distance = toCenter.length()
        if (distance < 1e-4f || distance > config.maxDistanceMeters) return null
        val centerDir = toCenter / distance
        val cosAngle = direction.dot(centerDir).coerceIn(-1f, 1f)
        if (cosAngle <= 0f) return null
        val angleDeg = Math.toDegrees(acos(cosAngle.toDouble())).toFloat()

        val right = if (target.right.length() > 1e-5f) target.right.normalized() else Vec3(1f, 0f, 0f)
        val up = if (target.up.length() > 1e-5f) target.up.normalized() else Vec3(0f, 1f, 0f)
        val normalRaw = right.cross(up)
        var exactHit = false
        var hitPoint = origin + direction * (toCenter.dot(direction))
        if (normalRaw.length() > 1e-5f) {
            val normal = normalRaw.normalized()
            val denom = direction.dot(normal)
            if (abs(denom) > 1e-5f) {
                val tHit = toCenter.dot(normal) / denom
                if (tHit > 0f) {
                    val intersection = origin + direction * tHit
                    val rel = intersection - target.center
                    if (abs(rel.dot(right)) <= target.halfWidthMeters &&
                        abs(rel.dot(up)) <= target.halfHeightMeters
                    ) {
                        exactHit = true
                        hitPoint = intersection
                    }
                }
            }
        }
        return TargetEval(
            target = target,
            angularErrorDeg = angleDeg,
            exactHit = exactHit,
            distanceMeters = distance,
            hitPoint = hitPoint,
        )
    }

    private fun combineRays(headRay: GazeRay?, eyeRay: GazeRay?): GazeRay? {
        val headDir = headRay?.direction?.normalized()?.takeIf { it != Vec3.ZERO }
        val eyeDir = eyeRay?.direction?.normalized()?.takeIf { it != Vec3.ZERO }
        return when {
            headDir != null && eyeDir != null -> {
                val eyeWeight = config.eyeWeight.coerceIn(0f, 1f)
                val blended = (eyeDir * eyeWeight + headDir * (1f - eyeWeight)).normalized()
                GazeRay(
                    origin = eyeRay?.origin ?: headRay?.origin ?: Vec3.ZERO,
                    direction = if (blended == Vec3.ZERO) eyeDir else blended,
                )
            }
            eyeDir != null -> GazeRay(eyeRay?.origin ?: Vec3.ZERO, eyeDir)
            headDir != null -> GazeRay(headRay?.origin ?: Vec3.ZERO, headDir)
            else -> null
        }
    }

    private fun selectHand(frame: HandFrame?, preferred: HandSide?): HandSnapshot? {
        if (frame == null) return null
        if (preferred != null) {
            val preferredHand = frame.hand(preferred)
            if (preferredHand != null) return preferredHand
        }
        return frame.hands.firstOrNull {
            it.isValid &&
                it[HandJointType.THUMB_TIP] != null &&
                it[HandJointType.INDEX_TIP] != null
        }
    }
}
