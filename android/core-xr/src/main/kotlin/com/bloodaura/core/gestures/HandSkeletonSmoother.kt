package com.bloodaura.core.gestures

import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Per-hand smoother for the full 26-joint OpenXR hand skeleton.
 *
 * The smoother keeps a flat, zero-allocation working set of `FloatArray(26 * 3)`
 * buffers (raw, filtered, derivative and bone-reference lengths) and runs an
 * adaptive 1-Euro low-pass filter on every joint:
 *
 *  - When fingers are steady, the cutoff stays at [minCutoffHz] (~1.2 Hz), which
 *    removes hand-tracking jitter so pinches aimed at a 2.5 m panel stay rock
 *    solid.
 *  - When a joint moves quickly (flick/quick grab), the speed-adaptive cutoff
 *    `minCutoffHz + beta * speed` opens up so the filtered pose follows with
 *    near-zero lag.
 *
 * Validation runs before filtering:
 *  - Non-finite (`NaN` / `Inf`) joint coordinates are rejected.
 *  - A joint that jumps more than [maxJumpMeters] from its last accepted
 *    position in a single frame is treated as a tracking teleport and rejected.
 *  - Bone lengths are learned from the first valid pose; a joint whose distance
 *    to its accepted parent leaves the reference bone length by more than
 *    [boneLengthTolerance] is rejected as anatomically implausible.
 *
 * Rejected joints keep their last valid filtered position and increment
 * [droppedJoints]. If no joint in a frame is usable, the whole frame falls back
 * to the last valid pose and increments [droppedFrames].
 *
 * One instance is intended per hand (`HandSide`); pass [side] to reject
 * snapshots belonging to the other hand. Use the flat
 * [smoothInto] / [currentPoseInto] APIs to stay allocation-free on hot paths,
 * or [smooth] for an immutable [HandSnapshot].
 */
class HandSkeletonSmoother(
    val side: HandSide? = null,
    val minCutoffHz: Float = 1.2f,
    val beta: Float = 12f,
    val derivativeCutoffHz: Float = 6f,
    val maxJumpMeters: Float = 0.20f,
    val minConfidenceWeight: Float = 0.15f,
    val boneLengthTolerance: Float = 0.5f,
    val pinchStartRatio: Float = 0.30f,
    val pinchReleaseRatio: Float = 0.46f,
    val minPalmScaleMeters: Float = 0.02f,
) {
    init {
        require(minCutoffHz > 0f && minCutoffHz.isFinite()) {
            "minCutoffHz must be > 0"
        }
        require(beta >= 0f && beta.isFinite()) { "beta must be >= 0" }
        require(derivativeCutoffHz > 0f && derivativeCutoffHz.isFinite()) {
            "derivativeCutoffHz must be > 0"
        }
        require(maxJumpMeters > 0f && maxJumpMeters.isFinite()) {
            "maxJumpMeters must be > 0"
        }
        require(minConfidenceWeight in 0f..1f && minConfidenceWeight.isFinite()) {
            "minConfidenceWeight must be in [0, 1]"
        }
        require(boneLengthTolerance in 0f..0.95f) {
            "boneLengthTolerance must be in [0, 0.95]"
        }
        require(pinchStartRatio > 0f && pinchStartRatio.isFinite()) {
            "pinchStartRatio must be > 0"
        }
        require(pinchReleaseRatio > pinchStartRatio && pinchReleaseRatio.isFinite()) {
            "pinchReleaseRatio must be > pinchStartRatio"
        }
        require(minPalmScaleMeters > 0f && minPalmScaleMeters.isFinite()) {
            "minPalmScaleMeters must be > 0"
        }
    }

    // ── Flat per-joint state (no per-frame allocation) ──────────────────────

    /** Last accepted raw joint positions, 26 × xyz. */
    private val lastRaw = FloatArray(JOINT_COUNT * 3)

    /** Current filtered / last-valid output joint positions, 26 × xyz. */
    private val filtered = FloatArray(JOINT_COUNT * 3)

    /** Low-passed derivative (speed estimate) per joint axis, 26 × xyz. */
    private val derivative = FloatArray(JOINT_COUNT * 3)

    /** Scratch buffer for the current snapshot's finite joint positions. */
    private val rawInput = FloatArray(JOINT_COUNT * 3)

    private val rawPresent = BooleanArray(JOINT_COUNT)
    private val candidateAccepted = BooleanArray(JOINT_COUNT)
    private val jointSeen = BooleanArray(JOINT_COUNT)

    /** Reference bone length per joint (distance to parent), 0 = not learned yet. */
    private val boneReferenceLength = FloatArray(JOINT_COUNT)

    private val lastJointTimestampSeconds = DoubleArray(JOINT_COUNT)

    private var hasFrameTimestamp = false
    private var lastFrameTimestampSeconds = 0.0

    // ── Public state / diagnostics ─────────────────────────────────────────

    /** Number of full frames rejected and replaced with the last valid pose. */
    var droppedFrames: Int = 0
        private set

    /** Number of individual joint samples rejected (bad value, teleport, bone). */
    var droppedJoints: Int = 0
        private set

    /** Total combined drop counter (frames + joints). */
    val dropCount: Int
        get() = droppedFrames + droppedJoints

    /** Number of frames that contributed at least one joint sample. */
    var acceptedFrames: Int = 0
        private set

    /** Total frames inspected (accepted + fully dropped). */
    var processedFrames: Int = 0
        private set

    /** True once a valid pose has been accepted. */
    val isInitialized: Boolean
        get() = acceptedFrames > 0

    /** Whether the most recently inspected frame was accepted. */
    var lastFrameAccepted: Boolean = false
        private set

    private var lastConfidence: Float = 0f
    private var poseSide: HandSide? = side

    /** Pinch hysteresis latch, updated by [computeStabilizedPinchStrength]. */
    val isPinching: Boolean
        get() = pinchLatched

    /** Last stabilized pinch strength in [0, 1]. */
    val currentPinchStrength: Float
        get() = lastPinchStrength

    private var pinchLatched = false
    private var lastPinchStrength = 0f

    // ── Pose smoothing ─────────────────────────────────────────────────────

    /**
     * Runs one tracking frame through validation + 1-Euro smoothing.
     *
     * @return true if at least one joint was accepted; false if the frame was
     * dropped (or ignored because its timestamp did not advance).
     */
    fun processFrame(snapshot: HandSnapshot, timestampMillis: Long): Boolean {
        val now = timestampMillis / 1000.0
        if (hasFrameTimestamp && now <= lastFrameTimestampSeconds) {
            lastFrameAccepted = false
            return false
        }
        hasFrameTimestamp = true
        lastFrameTimestampSeconds = now
        processedFrames++

        if (side != null && snapshot.side != side) {
            droppedFrames++
            lastFrameAccepted = false
            return false
        }
        if (!snapshot.isValid) {
            droppedFrames++
            lastFrameAccepted = false
            return false
        }

        // 1. Gather finite joint samples into the flat input buffer.
        var providedFinite = 0
        for (i in 0 until JOINT_COUNT) {
            val raw = snapshot.joints[JOINT_TYPES[i]]
            if (raw != null && raw.isFinite) {
                val base = i * 3
                rawInput[base] = raw.x
                rawInput[base + 1] = raw.y
                rawInput[base + 2] = raw.z
                rawPresent[i] = true
                providedFinite++
            } else {
                rawPresent[i] = false
                if (raw != null) {
                    // Present but NaN / Inf: count as a dropped joint sample.
                    droppedJoints++
                }
            }
        }
        if (providedFinite == 0) {
            droppedFrames++
            lastFrameAccepted = false
            return false
        }

        // 2. Validate jumps / bone lengths in parent-before-child ordinal order.
        candidateAccepted.fill(false)
        var acceptedAny = false
        for (i in 0 until JOINT_COUNT) {
            if (!rawPresent[i]) continue
            val base = i * 3
            val rx = rawInput[base]
            val ry = rawInput[base + 1]
            val rz = rawInput[base + 2]

            if (jointSeen[i]) {
                val dx = rx - lastRaw[base]
                val dy = ry - lastRaw[base + 1]
                val dz = rz - lastRaw[base + 2]
                val jump = sqrt(dx * dx + dy * dy + dz * dz)
                if (!jump.isFinite() || jump > maxJumpMeters) {
                    droppedJoints++
                    continue
                }
            }

            val parent = PARENT_INDEX[i]
            if (parent >= 0 && candidateAccepted[parent]) {
                val pBase = parent * 3
                val px = rx - rawInput[pBase]
                val py = ry - rawInput[pBase + 1]
                val pz = rz - rawInput[pBase + 2]
                val boneLength = sqrt(px * px + py * py + pz * pz)
                if (!boneLength.isFinite()) {
                    droppedJoints++
                    continue
                }
                val reference = boneReferenceLength[i]
                if (reference > 0f) {
                    val minLength = reference * (1f - boneLengthTolerance)
                    val maxLength = reference * (1f + boneLengthTolerance)
                    if (boneLength < minLength || boneLength > maxLength) {
                        droppedJoints++
                        continue
                    }
                } else if (boneLength > 1e-4f) {
                    boneReferenceLength[i] = boneLength
                }
            }

            candidateAccepted[i] = true
            acceptedAny = true
        }

        if (!acceptedAny) {
            droppedFrames++
            lastFrameAccepted = false
            return false
        }

        // 3. 1-Euro filter every accepted joint into the flat output buffer.
        val confidence = sanitizeConfidence(snapshot.confidence)
        val confidenceWeight = minConfidenceWeight +
            (1f - minConfidenceWeight) * confidence
        for (i in 0 until JOINT_COUNT) {
            if (!candidateAccepted[i]) continue
            val base = i * 3
            val rx = rawInput[base]
            val ry = rawInput[base + 1]
            val rz = rawInput[base + 2]

            if (!jointSeen[i]) {
                filtered[base] = rx
                filtered[base + 1] = ry
                filtered[base + 2] = rz
                lastRaw[base] = rx
                lastRaw[base + 1] = ry
                lastRaw[base + 2] = rz
                derivative[base] = 0f
                derivative[base + 1] = 0f
                derivative[base + 2] = 0f
                jointSeen[i] = true
                lastJointTimestampSeconds[i] = now
                continue
            }

            val dtDouble = now - lastJointTimestampSeconds[i]
            if (!dtDouble.isFinite() || dtDouble <= 1e-9) {
                // Do not advance filter history on a degenerate delta; still
                // accept the raw position as the new reference if it passed
                // validation so a stuck joint can recover.
                lastRaw[base] = rx
                lastRaw[base + 1] = ry
                lastRaw[base + 2] = rz
                lastJointTimestampSeconds[i] = now
                continue
            }
            val dt = dtDouble.toFloat()

            // Low-pass the derivative to estimate joint speed in m/s.
            val inverseDt = 1.0 / dtDouble
            val rawDx = ((rx - lastRaw[base]) * inverseDt).toFloat()
            val rawDy = ((ry - lastRaw[base + 1]) * inverseDt).toFloat()
            val rawDz = ((rz - lastRaw[base + 2]) * inverseDt).toFloat()
            val derivativeAlpha = smoothingFactor(derivativeCutoffHz, dt)
            val dx = derivative[base] + (rawDx - derivative[base]) * derivativeAlpha
            val dy = derivative[base + 1] +
                (rawDy - derivative[base + 1]) * derivativeAlpha
            val dz = derivative[base + 2] +
                (rawDz - derivative[base + 2]) * derivativeAlpha
            derivative[base] = dx
            derivative[base + 1] = dy
            derivative[base + 2] = dz

            val speed = sqrt(dx * dx + dy * dy + dz * dz)
            val cutoffHz = (minCutoffHz + beta * speed).coerceAtLeast(1e-4f)
            val signalAlpha = smoothingFactor(cutoffHz, dt) * confidenceWeight
            val clampedAlpha = signalAlpha.coerceIn(0f, 1f)

            filtered[base] += (rx - filtered[base]) * clampedAlpha
            filtered[base + 1] += (ry - filtered[base + 1]) * clampedAlpha
            filtered[base + 2] += (rz - filtered[base + 2]) * clampedAlpha

            lastRaw[base] = rx
            lastRaw[base + 1] = ry
            lastRaw[base + 2] = rz
            lastJointTimestampSeconds[i] = now
        }

        lastConfidence = confidence
        poseSide = snapshot.side
        acceptedFrames++
        lastFrameAccepted = true
        return true
    }

    /**
     * Allocation-free smoothing entry point: updates internal state and copies
     * the current filtered pose (26 joints × xyz, joint index = enum ordinal)
     * into [outJoints].
     *
     * @return true if the frame was accepted; false if dropped / stale. When a
     * valid pose exists, [outJoints] always receives the last valid pose.
     */
    fun smoothInto(
        snapshot: HandSnapshot,
        timestampMillis: Long,
        outJoints: FloatArray,
    ): Boolean {
        require(outJoints.size >= JOINT_COUNT * 3) {
            "outJoints must hold at least ${JOINT_COUNT * 3} floats"
        }
        val accepted = processFrame(snapshot, timestampMillis)
        filtered.copyInto(outJoints, destinationOffset = 0, endIndex = JOINT_COUNT * 3)
        return accepted
    }

    /** Copies the current filtered pose into [outJoints] without allocating. */
    fun currentPoseInto(outJoints: FloatArray): Boolean {
        require(outJoints.size >= JOINT_COUNT * 3) {
            "outJoints must hold at least ${JOINT_COUNT * 3} floats"
        }
        filtered.copyInto(outJoints, destinationOffset = 0, endIndex = JOINT_COUNT * 3)
        return isInitialized
    }

    /** Returns a copy of the current filtered pose in flat 26 × xyz order. */
    fun currentPoseCopy(): FloatArray =
        filtered.copyOf(JOINT_COUNT * 3)

    /**
     * Convenience wrapper returning an immutable [HandSnapshot] of the filtered
     * pose. Rejected / stale frames return the last valid pose unchanged; before
     * any valid pose exists an untracked empty snapshot is returned.
     */
    fun smooth(snapshot: HandSnapshot, timestampMillis: Long): HandSnapshot {
        processFrame(snapshot, timestampMillis)
        if (!isInitialized) {
            return HandSnapshot(
                side = snapshot.side,
                joints = emptyMap(),
                tracked = false,
                confidence = 0f,
            )
        }
        return buildSnapshot(poseSide ?: snapshot.side, lastConfidence)
    }

    private fun buildSnapshot(snapshotSide: HandSide, confidence: Float): HandSnapshot {
        val joints = LinkedHashMap<HandJointType, Vec3>(JOINT_COUNT)
        for (i in 0 until JOINT_COUNT) {
            if (!jointSeen[i]) continue
            val base = i * 3
            val x = filtered[base]
            val y = filtered[base + 1]
            val z = filtered[base + 2]
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) continue
            joints[JOINT_TYPES[i]] = Vec3(x, y, z)
        }
        if (joints.isEmpty()) {
            return HandSnapshot(snapshotSide, emptyMap(), tracked = false, confidence = 0f)
        }
        return HandSnapshot(
            side = snapshotSide,
            joints = joints,
            tracked = true,
            confidence = confidence,
        )
    }

    // ── Stabilized pinch hysteresis ────────────────────────────────────────

    /**
     * Computes a stabilized thumb-index pinch strength in [0, 1] with
     * hysteresis:
     *
     *  - A pinch only latches when `distance / palmScale <= pinchStartRatio`.
     *  - Once latched it stays latched (and strength stays elevated at ≥ 0.5)
     *    until `distance / palmScale >= pinchReleaseRatio`.
     *  - The result is confidence-weighted: low confidence blends slowly
     *    toward the new target instead of snapping.
     *  - Non-finite inputs or an invalid palm scale leave the previous
     *    strength / latch state unchanged.
     */
    fun computeStabilizedPinchStrength(
        thumbTip: Vec3,
        indexTip: Vec3,
        palmScaleMeters: Float,
        confidence: Float = 1f,
    ): Float {
        if (!thumbTip.isFinite || !indexTip.isFinite) return lastPinchStrength
        if (!palmScaleMeters.isFinite() || palmScaleMeters <= 1e-5f) {
            return lastPinchStrength
        }
        val ratio = thumbTip.distanceTo(indexTip) / palmScaleMeters
        if (!ratio.isFinite()) return lastPinchStrength

        if (!pinchLatched && ratio <= pinchStartRatio) {
            pinchLatched = true
        } else if (pinchLatched && ratio >= pinchReleaseRatio) {
            pinchLatched = false
        }

        val band = pinchReleaseRatio - pinchStartRatio
        val openness = ((ratio - pinchStartRatio) / band).coerceIn(0f, 1f)
        val target = if (pinchLatched) {
            // Latched: 1 at the start threshold, easing only to 0.5 at release.
            1f - 0.5f * openness
        } else {
            // Unlatched: 0 when open, at most 0.5 approaching the start threshold.
            0.5f * (1f - openness)
        }
        val weight = sanitizeConfidence(confidence)
        lastPinchStrength += (target - lastPinchStrength) * weight
        lastPinchStrength = lastPinchStrength.coerceIn(0f, 1f)
        return lastPinchStrength
    }

    /**
     * Convenience overload extracting thumb tip, index tip and palm scale from
     * [snapshot] (typically the output of [smooth]). Missing or invalid joints
     * leave the previous pinch state untouched.
     */
    fun computeStabilizedPinchStrength(
        snapshot: HandSnapshot,
        confidence: Float = snapshot.confidence,
    ): Float {
        if (!snapshot.isValid) return lastPinchStrength
        val thumbTip = snapshot[HandJointType.THUMB_TIP] ?: return lastPinchStrength
        val indexTip = snapshot[HandJointType.INDEX_TIP] ?: return lastPinchStrength
        val wrist = snapshot[HandJointType.WRIST] ?: return lastPinchStrength
        val anchor = snapshot[HandJointType.MIDDLE_PROXIMAL]
            ?: snapshot[HandJointType.INDEX_PROXIMAL]
            ?: snapshot[HandJointType.PALM]
            ?: wrist
        val palmScale = max(wrist.distanceTo(anchor), minPalmScaleMeters)
        return computeStabilizedPinchStrength(thumbTip, indexTip, palmScale, confidence)
    }

    /** Clears pose history, learned bone lengths, counters and pinch state. */
    fun reset() {
        lastRaw.fill(0f)
        filtered.fill(0f)
        derivative.fill(0f)
        rawInput.fill(0f)
        boneReferenceLength.fill(0f)
        lastJointTimestampSeconds.fill(0.0)
        rawPresent.fill(false)
        candidateAccepted.fill(false)
        jointSeen.fill(false)
        hasFrameTimestamp = false
        lastFrameTimestampSeconds = 0.0
        droppedFrames = 0
        droppedJoints = 0
        acceptedFrames = 0
        processedFrames = 0
        lastFrameAccepted = false
        lastConfidence = 0f
        poseSide = side
        pinchLatched = false
        lastPinchStrength = 0f
    }

    private fun sanitizeConfidence(confidence: Float): Float =
        if (confidence.isFinite()) confidence.coerceIn(0f, 1f) else 0f

    companion object {
        /** Number of OpenXR hand joints (26 per hand). */
        const val JOINT_COUNT: Int = 26

        /** Total floats in a flat hand pose. */
        const val POSE_FLOAT_COUNT: Int = JOINT_COUNT * 3

        private val JOINT_TYPES: Array<HandJointType> =
            HandJointType.entries.toTypedArray()

        /**
         * Parent joint ordinal for each joint, or -1 for the wrist root. Parents
         * always have a smaller ordinal than their children so a single forward
         * pass validates the hierarchy.
         */
        private val PARENT_INDEX: IntArray = intArrayOf(
            -1, // WRIST
            0, // PALM
            0, // THUMB_METACARPAL
            2, // THUMB_PROXIMAL
            3, // THUMB_DISTAL
            4, // THUMB_TIP
            0, // INDEX_METACARPAL
            6, // INDEX_PROXIMAL
            7, // INDEX_INTERMEDIATE
            8, // INDEX_DISTAL
            9, // INDEX_TIP
            0, // MIDDLE_METACARPAL
            11, // MIDDLE_PROXIMAL
            12, // MIDDLE_INTERMEDIATE
            13, // MIDDLE_DISTAL
            14, // MIDDLE_TIP
            0, // RING_METACARPAL
            16, // RING_PROXIMAL
            17, // RING_INTERMEDIATE
            18, // RING_DISTAL
            19, // RING_TIP
            0, // LITTLE_METACARPAL
            21, // LITTLE_PROXIMAL
            22, // LITTLE_INTERMEDIATE
            23, // LITTLE_DISTAL
            24, // LITTLE_TIP
        )

        /** Exponential smoothing factor for a cutoff frequency and frame delta. */
        fun smoothingFactor(cutoffHz: Float, dtSeconds: Float): Float {
            if (dtSeconds <= 0f) return 1f
            val cutoff = cutoffHz.coerceAtLeast(1e-4f)
            val tau = 1f / (2f * PI.toFloat() * cutoff)
            return 1f / (1f + tau / dtSeconds)
        }
    }
}
