package com.bloodaura.core.gestures

import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class HandSkeletonSmootherTest {

    // ── Fixtures ────────────────────────────────────────────────────────────

    private companion object {
        const val FRAME_MS = 1000.0 / 120.0

        /**
         * Realistic 26-joint OpenXR hand skeleton (meters, +Z forward) with
         * constant, anatomically plausible bone lengths for every joint pair.
         */
        fun canonicalJoints(): Map<HandJointType, Vec3> = linkedMapOf(
            HandJointType.WRIST to Vec3(0f, 0f, 0f),
            HandJointType.PALM to Vec3(0f, 0f, 0.050f),
            HandJointType.THUMB_METACARPAL to Vec3(0.025f, 0f, 0.025f),
            HandJointType.THUMB_PROXIMAL to Vec3(0.050f, 0f, 0.040f),
            HandJointType.THUMB_DISTAL to Vec3(0.070f, 0f, 0.055f),
            HandJointType.THUMB_TIP to Vec3(0.085f, 0f, 0.070f),
            HandJointType.INDEX_METACARPAL to Vec3(0.020f, 0f, 0.030f),
            HandJointType.INDEX_PROXIMAL to Vec3(0.030f, 0f, 0.065f),
            HandJointType.INDEX_INTERMEDIATE to Vec3(0.032f, 0f, 0.095f),
            HandJointType.INDEX_DISTAL to Vec3(0.033f, 0f, 0.120f),
            HandJointType.INDEX_TIP to Vec3(0.034f, 0f, 0.143f),
            HandJointType.MIDDLE_METACARPAL to Vec3(0f, 0f, 0.030f),
            HandJointType.MIDDLE_PROXIMAL to Vec3(0f, 0f, 0.070f),
            HandJointType.MIDDLE_INTERMEDIATE to Vec3(0f, 0f, 0.105f),
            HandJointType.MIDDLE_DISTAL to Vec3(0f, 0f, 0.135f),
            HandJointType.MIDDLE_TIP to Vec3(0f, 0f, 0.163f),
            HandJointType.RING_METACARPAL to Vec3(-0.018f, 0f, 0.030f),
            HandJointType.RING_PROXIMAL to Vec3(-0.028f, 0f, 0.065f),
            HandJointType.RING_INTERMEDIATE to Vec3(-0.031f, 0f, 0.092f),
            HandJointType.RING_DISTAL to Vec3(-0.033f, 0f, 0.116f),
            HandJointType.RING_TIP to Vec3(-0.034f, 0f, 0.138f),
            HandJointType.LITTLE_METACARPAL to Vec3(-0.034f, 0f, 0.032f),
            HandJointType.LITTLE_PROXIMAL to Vec3(-0.050f, 0f, 0.060f),
            HandJointType.LITTLE_INTERMEDIATE to Vec3(-0.055f, 0f, 0.082f),
            HandJointType.LITTLE_DISTAL to Vec3(-0.058f, 0f, 0.102f),
            HandJointType.LITTLE_TIP to Vec3(-0.060f, 0f, 0.121f),
        )

        fun snapshot(
            joints: Map<HandJointType, Vec3>,
            side: HandSide = HandSide.RIGHT,
            confidence: Float = 1f,
            tracked: Boolean = true,
        ): HandSnapshot = HandSnapshot(
            side = side,
            joints = joints,
            tracked = tracked,
            confidence = confidence,
        )

        fun shifted(
            joints: Map<HandJointType, Vec3>,
            delta: Vec3,
        ): Map<HandJointType, Vec3> =
            joints.mapValues { (_, p) -> p + delta }

        /** Rigidly rotates around Y then translates, preserving bone lengths. */
        fun transformed(
            joints: Map<HandJointType, Vec3>,
            yawRadians: Float,
            translation: Vec3,
        ): Map<HandJointType, Vec3> {
            val c = cos(yawRadians)
            val s = sin(yawRadians)
            return joints.mapValues { (_, p) ->
                Vec3(
                    x = p.x * c + p.z * s + translation.x,
                    y = p.y + translation.y,
                    z = -p.x * s + p.z * c + translation.z,
                )
            }
        }

        fun flat(raw: Map<HandJointType, Vec3>): FloatArray {
            val out = FloatArray(HandSkeletonSmoother.POSE_FLOAT_COUNT)
            for (i in 0 until HandSkeletonSmoother.JOINT_COUNT) {
                val p = raw[HandJointType.entries[i]] ?: Vec3.ZERO
                out[i * 3] = p.x
                out[i * 3 + 1] = p.y
                out[i * 3 + 2] = p.z
            }
            return out
        }

        fun flat(snapshot: HandSnapshot): FloatArray {
            val out = FloatArray(HandSkeletonSmoother.POSE_FLOAT_COUNT)
            for (i in 0 until HandSkeletonSmoother.JOINT_COUNT) {
                val p = snapshot[HandJointType.entries[i]] ?: Vec3.ZERO
                out[i * 3] = p.x
                out[i * 3 + 1] = p.y
                out[i * 3 + 2] = p.z
            }
            return out
        }

        fun timestamp(frame: Int): Long = (frame * 1000L) / 120L

        fun jointIndex(type: HandJointType): Int = type.ordinal
    }

    // ── 1. Jitter reduction across all 26 joints ────────────────────────────

    @Test
    fun staticHandJitterVarianceDropsOverSeventyPercentAcrossAll26Joints() {
        val smoother = HandSkeletonSmoother()
        val random = Random(1337)
        val base = canonicalJoints()
        val frameCount = 420
        val warmup = 20

        val rawSamples = ArrayList<FloatArray>(frameCount)
        val filteredSamples = ArrayList<FloatArray>(frameCount)

        for (f in 0 until frameCount) {
            val noisy = base.mapValues { (_, p) ->
                Vec3(
                    p.x + (random.nextFloat() - 0.5f) * 0.003f,
                    p.y + (random.nextFloat() - 0.5f) * 0.003f,
                    p.z + (random.nextFloat() - 0.5f) * 0.003f,
                )
            }
            rawSamples.add(flat(noisy))
            val out = smoother.smooth(snapshot(noisy), timestamp(f))
            assertEquals("all 26 joints must be present", 26, out.joints.size)
            filteredSamples.add(flat(out))
        }

        val rawVariance = aggregateVariance(rawSamples, warmup)
        val filteredVariance = aggregateVariance(filteredSamples, warmup)
        val reduction = 1f - filteredVariance / rawVariance

        assertTrue(
            "aggregate 26-joint variance reduction was $reduction (filtered=$filteredVariance, raw=$rawVariance)",
            reduction > 0.70f,
        )

        // Also check the index tip specifically (the pinch ray anchor joint).
        val idx = jointIndex(HandJointType.INDEX_TIP) * 3
        val rawTipVar = channelVariance(rawSamples, warmup, idx, idx + 3)
        val filteredTipVar = channelVariance(filteredSamples, warmup, idx, idx + 3)
        assertTrue(
            "index tip variance should drop > 70%",
            filteredTipVar / rawTipVar < 0.30f,
        )
        assertEquals(0, smoother.droppedFrames)
        assertEquals(0, smoother.droppedJoints)
        assertEquals(frameCount, smoother.acceptedFrames)
    }

    private fun aggregateVariance(samples: List<FloatArray>, warmup: Int): Float {
        var total = 0.0
        for (c in 0 until HandSkeletonSmoother.POSE_FLOAT_COUNT) {
            total += channelVariance(samples, warmup, c, c + 1)
        }
        return total.toFloat()
    }

    private fun channelVariance(
        samples: List<FloatArray>,
        warmup: Int,
        fromChannel: Int,
        toChannelExclusive: Int,
    ): Float {
        val n = samples.size - warmup
        var varianceSum = 0.0
        for (c in fromChannel until toChannelExclusive) {
            var sum = 0.0
            for (i in warmup until samples.size) sum += samples[i][c]
            val mean = sum / n
            var squares = 0.0
            for (i in warmup until samples.size) {
                val d = samples[i][c] - mean
                squares += d * d
            }
            varianceSum += squares / n
        }
        return varianceSum.toFloat()
    }

    // ── 2. Fast motion responsiveness ───────────────────────────────────────

    @Test
    fun fastMotionOpensCutoffAndTracksWithLowLag() {
        val smoother = HandSkeletonSmoother()
        val base = canonicalJoints()
        val velocity = 0.9f // m/s
        var t = 0L

        // Settle on the static hand.
        for (f in 0 until 20) {
            smoother.smooth(snapshot(base), t)
            t += 8L
        }

        val motionFrames = 90
        var lastRawPosition: Vec3? = null
        val lags = ArrayList<Float>()

        for (f in 0 until motionFrames) {
            // Use exact fractional time to avoid integer-ms jitter in the ramp.
            val elapsedSeconds = f * (1f / 120f)
            val moving = shifted(base, Vec3(velocity * elapsedSeconds, 0f, 0f))
            val out = smoother.smooth(snapshot(moving), timestamp(21 + f))
            val rawTip = moving[HandJointType.INDEX_TIP]!!
            val filteredTip = out[HandJointType.INDEX_TIP]!!
            lags.add(rawTip.distanceTo(filteredTip))
            lastRawPosition = rawTip
        }

        // Steady-state lag during constant-velocity motion should stay small
        // (static-filter behaviour would lag by several centimetres).
        val steadyLag = lags.drop(20).average().toFloat()
        assertTrue(
            "fast-motion steady lag was $steadyLag m, expected < 0.025 m",
            steadyLag < 0.025f,
        )
        assertTrue("lag samples missing", lags.size == motionFrames)

        // After motion stops the output converges tightly to the final pose.
        val finalJoints = shifted(base, Vec3(velocity * (motionFrames - 1) / 120f, 0f, 0f))
        var stopTime = timestamp(21 + motionFrames)
        var lastOut = smoother.smooth(snapshot(finalJoints), stopTime)
        for (f in 0 until 40) {
            stopTime += 8L
            lastOut = smoother.smooth(snapshot(finalJoints), stopTime)
        }
        val settleError = finalJoints[HandJointType.INDEX_TIP]!!
            .distanceTo(lastOut[HandJointType.INDEX_TIP]!!)
        assertTrue("post-motion settle error was $settleError m", settleError < 0.003f)

        // Verify the output actually moved with the hand, not frozen.
        val totalTravel = lastRawPosition!!.x - base[HandJointType.INDEX_TIP]!!.x
        assertTrue(totalTravel > 0.4f)
        assertEquals(0, smoother.droppedFrames)
    }

    // ── 3. NaN / Infinity / teleport rejection ──────────────────────────────

    @Test
    fun nanAndInfiniteJointsFallBackToLastValidPose() {
        val smoother = HandSkeletonSmoother()
        val base = canonicalJoints()
        val first = smoother.smooth(snapshot(base), 0L)
        val firstTip = first[HandJointType.INDEX_TIP]!!
        val firstThumb = first[HandJointType.THUMB_TIP]!!

        // Two bad joints in an otherwise valid frame.
        val badJoints = base.toMutableMap()
        badJoints[HandJointType.THUMB_TIP] = Vec3(Float.NaN, 0f, 0f)
        badJoints[HandJointType.INDEX_TIP] = Vec3(0f, Float.POSITIVE_INFINITY, 0f)
        val fallback = smoother.smooth(snapshot(badJoints), 100L)

        assertEquals(first[HandJointType.THUMB_TIP], fallback[HandJointType.THUMB_TIP])
        assertEquals(first[HandJointType.INDEX_TIP], fallback[HandJointType.INDEX_TIP])
        assertEquals(firstTip, fallback[HandJointType.INDEX_TIP])
        assertEquals(firstThumb, fallback[HandJointType.THUMB_TIP])
        assertEquals(2, smoother.droppedJoints)
        assertEquals(0, smoother.droppedFrames)
        assertTrue(smoother.lastFrameAccepted)
        assertEquals(2, smoother.acceptedFrames)

        // Entire frame non-finite -> whole frame drops and pose is preserved.
        val allBad = base.mapValues { (_, p) -> Vec3(p.x, Float.NaN, p.z) }
        val dropped = smoother.smooth(snapshot(allBad), 200L)
        assertEquals(1, smoother.droppedFrames)
        assertEquals(2 + 26, smoother.droppedJoints)
        assertFalse(smoother.lastFrameAccepted)
        assertEquals(fallback.joints, dropped.joints)

        // Recovery: the next finite frame is accepted again.
        val recovered = smoother.smooth(snapshot(shifted(base, Vec3(0.01f, 0f, 0f))), 300L)
        assertTrue(smoother.lastFrameAccepted)
        assertTrue(recovered[HandJointType.INDEX_TIP]!!.x > firstTip.x)
        assertEquals(1, smoother.droppedFrames)
    }

    @Test
    fun singleJointTeleportOverMaxJumpIsRejectedAndCounted() {
        val smoother = HandSkeletonSmoother(maxJumpMeters = 0.08f)
        val base = canonicalJoints()
        val initial = smoother.smooth(snapshot(base), 0L)
        val previousTip = initial[HandJointType.INDEX_TIP]!!

        // One-frame 0.5 m spike on a single joint.
        val spiked = base.toMutableMap()
        spiked[HandJointType.INDEX_TIP] = previousTip + Vec3(0.5f, 0f, 0f)
        val afterSpike = smoother.smooth(snapshot(spiked), 8L)

        assertEquals(previousTip, afterSpike[HandJointType.INDEX_TIP])
        assertEquals(1, smoother.droppedJoints)
        assertEquals(0, smoother.droppedFrames)
        assertTrue(smoother.lastFrameAccepted)

        // A frame where every joint teleports by 1 m drops as a whole frame.
        val wholeTeleport = shifted(base, Vec3(1f, 0f, 0f))
        val afterWhole = smoother.smooth(snapshot(wholeTeleport), 16L)
        assertEquals(initial.joints, afterWhole.joints)
        assertEquals(1, smoother.droppedFrames)
        assertEquals(1 + 26, smoother.droppedJoints)
        assertFalse(smoother.lastFrameAccepted)

        // Subsequent legitimate small motion is accepted normally.
        val moved = shifted(base, Vec3(0.004f, 0f, 0f))
        val next = smoother.smooth(snapshot(moved), 24L)
        assertTrue(smoother.lastFrameAccepted)
        assertTrue(next[HandJointType.INDEX_TIP]!!.x > previousTip.x)
        assertTrue(next[HandJointType.INDEX_TIP]!!.x < previousTip.x + 0.004f)
        assertEquals(1, smoother.droppedFrames)
    }

    @Test
    fun anatomicalBoneLengthViolationIsRejected() {
        val smoother = HandSkeletonSmoother(maxJumpMeters = 0.25f, boneLengthTolerance = 0.5f)
        val base = canonicalJoints()
        val initial = smoother.smooth(snapshot(base), 0L)
        val previousTip = initial[HandJointType.INDEX_TIP]!!

        // 5 cm move is below maxJump (0.25 m), but stretches the 2.3 cm distal
        // phalanx far beyond the learned reference bone length.
        val stretched = base.toMutableMap()
        stretched[HandJointType.INDEX_TIP] = previousTip + Vec3(0.05f, 0f, 0f)
        val out = smoother.smooth(snapshot(stretched), 8L)

        assertEquals(previousTip, out[HandJointType.INDEX_TIP])
        assertEquals(1, smoother.droppedJoints)
        assertEquals(0, smoother.droppedFrames)

        // A joint moving within anatomical tolerance is still accepted.
        val flexed = base.toMutableMap()
        flexed[HandJointType.INDEX_TIP] = previousTip + Vec3(0.006f, 0f, 0f)
        val accepted = smoother.smooth(snapshot(flexed), 16L)
        assertTrue(smoother.lastFrameAccepted)
        assertTrue(accepted[HandJointType.INDEX_TIP]!!.x > previousTip.x)
        assertEquals(1, smoother.droppedJoints)
    }

    // ── 4. Pinch hysteresis + confidence weighting ──────────────────────────

    @Test
    fun pinchStrengthHysteresisLatchesAndReleases() {
        val smoother = HandSkeletonSmoother()
        val thumb = Vec3.ZERO
        val palmScale = 0.10f
        fun call(ratio: Float, confidence: Float = 1f): Float =
            smoother.computeStabilizedPinchStrength(
                thumbTip = thumb,
                indexTip = Vec3(ratio * palmScale, 0f, 0f),
                palmScaleMeters = palmScale,
                confidence = confidence,
            )

        // Open hand: strength 0, not latched.
        assertEquals(0f, call(0.90f), 1e-4f)
        assertFalse(smoother.isPinching)

        // Entering the hysteresis band without crossing start threshold does
        // not latch: strength stays low.
        val inBandUnlatched = call(0.38f)
        assertFalse(smoother.isPinching)
        assertTrue("in-band unlatched strength $inBandUnlatched", inBandUnlatched < 0.3f)

        // Crossing the start threshold latches and gives full strength.
        val pinched = call(0.25f)
        assertTrue(smoother.isPinching)
        assertEquals(1f, pinched, 1e-4f)

        // Relaxing into the hysteresis band keeps the latch and elevated
        // strength (0.75 at ratio 0.38) instead of dropping like unlatched.
        val bandLatched = call(0.38f)
        assertTrue(smoother.isPinching)
        assertEquals(0.75f, bandLatched, 1e-3f)
        assertTrue(bandLatched > inBandUnlatched)

        // Still latched just below release ratio.
        val nearRelease = call(0.44f)
        assertTrue(smoother.isPinching)
        assertTrue(nearRelease >= 0.5f)

        // Crossing release threshold unlatches and returns to 0.
        val released = call(0.47f)
        assertFalse(smoother.isPinching)
        assertEquals(0f, released, 1e-4f)

        // Re-binding into the band stays unlatched.
        val reopened = call(0.38f)
        assertFalse(smoother.isPinching)
        assertTrue(reopened < 0.5f)
    }

    @Test
    fun pinchStrengthIsConfidenceWeightedAndIgnoresInvalidInput() {
        val smoother = HandSkeletonSmoother()
        val thumb = Vec3.ZERO
        val palmScale = 0.10f
        val pinchedTip = Vec3(0.02f, 0f, 0f) // ratio 0.20 -> full target 1

        val firstLow = smoother.computeStabilizedPinchStrength(
            thumb, pinchedTip, palmScale, confidence = 0.2f,
        )
        assertEquals(0.2f, firstLow, 1e-4f)
        assertTrue(smoother.isPinching)

        val secondLow = smoother.computeStabilizedPinchStrength(
            thumb, pinchedTip, palmScale, confidence = 0.2f,
        )
        assertEquals(0.36f, secondLow, 1e-4f)
        assertTrue(secondLow > firstLow)

        val fullConfidence = smoother.computeStabilizedPinchStrength(
            thumb, pinchedTip, palmScale, confidence = 1f,
        )
        assertEquals(1f, fullConfidence, 1e-4f)

        // NaN / Inf inputs and invalid palm scale must not corrupt state.
        val before = smoother.currentPinchStrength
        val withNaN = smoother.computeStabilizedPinchStrength(
            Vec3(Float.NaN, 0f, 0f), pinchedTip, palmScale, 1f,
        )
        assertEquals(before, withNaN, 0f)
        val withInf = smoother.computeStabilizedPinchStrength(
            thumb, Vec3(Float.POSITIVE_INFINITY, 0f, 0f), palmScale, 1f,
        )
        assertEquals(before, withInf, 0f)
        val badScale = smoother.computeStabilizedPinchStrength(
            thumb, pinchedTip, 0f, 1f,
        )
        assertEquals(before, badScale, 0f)

        // Zero confidence holds the strength exactly while still latching.
        smoother.reset()
        val held = smoother.computeStabilizedPinchStrength(
            thumb, pinchedTip, palmScale, confidence = 0f,
        )
        assertEquals(0f, held, 0f)
        assertTrue(smoother.isPinching)
    }

    @Test
    fun pinchStrengthSnapshotOverloadExtractsTipsAndPalmScale() {
        val smoother = HandSkeletonSmoother()
        val openHand = snapshot(canonicalJoints())
        val openStrength = smoother.computeStabilizedPinchStrength(openHand)
        assertFalse(smoother.isPinching)
        assertEquals(0f, openStrength, 1e-4f)

        val pinchedJoints = canonicalJoints().toMutableMap()
        val indexTip = pinchedJoints[HandJointType.INDEX_TIP]!!
        pinchedJoints[HandJointType.THUMB_TIP] = indexTip + Vec3(0.003f, 0f, 0f)
        val pinched = snapshot(pinchedJoints)
        val strength = smoother.computeStabilizedPinchStrength(pinched, confidence = 0.5f)
        assertTrue(smoother.isPinching)
        assertEquals(0.5f, strength, 1e-4f)

        // Missing joints leave state untouched.
        val incomplete = snapshot(mapOf(HandJointType.THUMB_TIP to Vec3.ZERO))
        assertEquals(strength, smoother.computeStabilizedPinchStrength(incomplete), 0f)
    }

    @Test
    fun lowConfidenceSmoothsPoseResponseMoreStrongly() {
        val high = HandSkeletonSmoother(minConfidenceWeight = 0.1f)
        val low = HandSkeletonSmoother(minConfidenceWeight = 0.1f)
        val base = canonicalJoints()
        high.smooth(snapshot(base, confidence = 1f), 0L)
        low.smooth(snapshot(base, confidence = 1f), 0L)

        val moved = shifted(base, Vec3(0.01f, 0f, 0f))
        val highOut = high.smooth(snapshot(moved, confidence = 1f), 8L)
        val lowOut = low.smooth(snapshot(moved, confidence = 0f), 8L)

        val highDelta = highOut[HandJointType.WRIST]!!.x
        val lowDelta = lowOut[HandJointType.WRIST]!!.x
        assertTrue("high-confidence response should move", highDelta > 0.0005f)
        assertTrue("low-confidence response should move less", lowDelta > 0f)
        assertTrue(
            "low-confidence response ($lowDelta) should be much smaller than high ($highDelta)",
            highDelta > lowDelta * 4f,
        )
        assertTrue(highDelta < 0.01f && lowDelta < 0.01f)

        // Confidence naively outside [0,1] or NaN is sanitized.
        val nanConfidence = high.smooth(snapshot(shifted(base, Vec3(0.002f, 0f, 0f)), confidence = Float.NaN), 16L)
        assertTrue(nanConfidence[HandJointType.WRIST]!!.isFinite)
        assertEquals(0, high.droppedFrames)
    }

    // ── 5. Edge cases: partial snapshots, side, timestamps, reset ───────────

    @Test
    fun partialSnapshotMissingJointsAreNotCountedAsDrops() {
        val smoother = HandSkeletonSmoother()
        val partial = mapOf(
            HandJointType.WRIST to Vec3(0f, 0f, 0f),
            HandJointType.INDEX_TIP to Vec3(0.034f, 0f, 0.143f),
        )
        val out = smoother.smooth(snapshot(partial), 0L)
        assertEquals(2, out.joints.size)
        assertTrue(out.joints.values.all { it.isFinite })
        assertEquals(0, smoother.droppedJoints)
        assertEquals(0, smoother.droppedFrames)
        assertEquals(1, smoother.acceptedFrames)

        // Missing joints on later frames continue to be ignored, not dropped.
        smoother.smooth(snapshot(partial), 8L)
        assertEquals(0, smoother.droppedJoints)
        assertEquals(2, smoother.acceptedFrames)
    }

    @Test
    fun sideMismatchAndStaleTimestampsAreHandledCleanly() {
        val smoother = HandSkeletonSmoother(side = HandSide.LEFT)
        val base = canonicalJoints()

        // Wrong hand is rejected and counted as a dropped frame.
        val wrong = smoother.smooth(snapshot(base, side = HandSide.RIGHT), 0L)
        assertFalse(wrong.tracked)
        assertTrue(wrong.joints.isEmpty())
        assertEquals(1, smoother.droppedFrames)
        assertFalse(smoother.isInitialized)

        // Correct hand initializes.
        val accepted = smoother.smooth(snapshot(shifted(base, Vec3(0f, 0f, 0.2f)), side = HandSide.LEFT), 100L)
        assertTrue(accepted.tracked)
        assertEquals(1, smoother.acceptedFrames)
        val wristBefore = accepted[HandJointType.WRIST]

        // Duplicate timestamp: ignored, not counted as a drop, pose unchanged.
        val duplicate = smoother.smooth(snapshot(shifted(base, Vec3(0f, 0f, 0.4f)), side = HandSide.LEFT), 100L)
        assertEquals(wristBefore, duplicate[HandJointType.WRIST])
        assertEquals(2, smoother.processedFrames)
        assertEquals(1, smoother.acceptedFrames)
        assertEquals(1, smoother.droppedFrames)
        assertEquals(0, smoother.dropCount - smoother.droppedFrames)

        // Backwards timestamp likewise ignored.
        val backwards = smoother.smooth(snapshot(base, side = HandSide.LEFT), 50L)
        assertEquals(wristBefore, backwards[HandJointType.WRIST])
        assertEquals(2, smoother.processedFrames)
    }

    @Test
    fun resetClearsPoseAndCountersAndUntrackedFramesStayEmpty() {
        val smoother = HandSkeletonSmoother()
        val base = canonicalJoints()

        // Invalid first frame before any pose exists.
        val bad = base.mapValues { (_, p) -> Vec3(Float.NaN, p.y, p.z) }
        val empty = smoother.smooth(snapshot(bad), 0L)
        assertFalse(empty.tracked)
        assertTrue(empty.joints.isEmpty())
        assertEquals(1, smoother.droppedFrames)
        assertEquals(0, smoother.processedFrames - smoother.droppedFrames)

        // Valid frame, plus pinch latch.
        smoother.smooth(snapshot(base), 100L)
        smoother.computeStabilizedPinchStrength(
            Vec3.ZERO, Vec3(0.01f, 0f, 0f), 0.1f, 1f,
        )
        assertTrue(smoother.isInitialized)
        assertTrue(smoother.isPinching)

        smoother.reset()
        assertFalse(smoother.isInitialized)
        assertFalse(smoother.isPinching)
        assertEquals(0f, smoother.currentPinchStrength, 0f)
        assertEquals(0, smoother.droppedFrames)
        assertEquals(0, smoother.droppedJoints)
        assertEquals(0, smoother.acceptedFrames)
        assertEquals(0, smoother.processedFrames)

        // After reset the smoother accepts a fresh pose at an earlier timestamp.
        val fresh = smoother.smooth(snapshot(base), 0L)
        assertTrue(fresh.tracked)
        assertEquals(1, smoother.acceptedFrames)
    }

    @Test
    fun smoothIntoUsesFlatBufferWithoutAllocationHooks() {
        val smoother = HandSkeletonSmoother()
        val base = canonicalJoints()
        val out = FloatArray(HandSkeletonSmoother.POSE_FLOAT_COUNT)

        val accepted = smoother.smoothInto(snapshot(base), 0L, out)
        assertTrue(accepted)
        val wristBase = jointIndex(HandJointType.WRIST) * 3
        assertEquals(0f, out[wristBase], 0f)
        assertEquals(0.143f, out[jointIndex(HandJointType.INDEX_TIP) * 3 + 2], 1e-5f)

        // Dropped teleport frame returns false but still copies the last valid pose.
        val teleported = shifted(base, Vec3(1f, 0f, 0f))
        val acceptedAfterTeleport = smoother.smoothInto(snapshot(teleported), 8L, out)
        assertFalse(acceptedAfterTeleport)
        assertEquals(0.143f, out[jointIndex(HandJointType.INDEX_TIP) * 3 + 2], 1e-5f)

        val copy = FloatArray(HandSkeletonSmoother.POSE_FLOAT_COUNT)
        assertTrue(smoother.currentPoseInto(copy))
        assertTrue(copy.contentEquals(out))
        assertTrue(smoother.currentPoseCopy().contentEquals(out))
    }

    // ── 6. 1,000-frame 120 Hz soak ──────────────────────────────────────────

    @Test
    fun thousandFrame120HzSoakMaintainsFiniteStablePoseAndCounters() {
        val smoother = HandSkeletonSmoother()
        val base = canonicalJoints()
        val random = Random(20261227)
        val out = FloatArray(HandSkeletonSmoother.POSE_FLOAT_COUNT)
        val frames = 1000

        var wholeDrops = 0
        var singleJointDrops = 0
        var pinchLatchTransitions = 0
        var lastPinchLatched = false

        for (f in 0 until frames) {
            val tSeconds = f / 120.0
            val translation = Vec3(
                x = 0.12f * sin(2.0 * Math.PI * 0.5 * tSeconds).toFloat(),
                y = 0.04f * sin(2.0 * Math.PI * 0.8 * tSeconds).toFloat(),
                z = 0.05f * sin(2.0 * Math.PI * 0.3 * tSeconds).toFloat(),
            )
            val yaw = (0.25 * sin(2.0 * Math.PI * 0.4 * tSeconds)).toFloat()
            var joints = transformed(base, yaw, translation)
                .mapValues { (_, p) ->
                    Vec3(
                        p.x + (random.nextFloat() - 0.5f) * 0.001f,
                        p.y + (random.nextFloat() - 0.5f) * 0.001f,
                        p.z + (random.nextFloat() - 0.5f) * 0.001f,
                    )
                }

            // Deterministic corruptions injected into the soak.
            if (f == 300 || f == 600) {
                joints = shifted(joints, Vec3(1f, 0f, 0f)) // whole-hand teleport
                wholeDrops++
            } else if (f == 450) {
                val m = joints.toMutableMap()
                m[HandJointType.RING_INTERMEDIATE] = Vec3(0f, Float.NaN, 0f)
                joints = m
                singleJointDrops++
            } else if (f == 700) {
                val m = joints.toMutableMap()
                val p = m[HandJointType.MIDDLE_TIP]!!
                m[HandJointType.MIDDLE_TIP] = p + Vec3(0f, 0.5f, 0f)
                joints = m
                singleJointDrops++
            }

            val accepted = smoother.smoothInto(
                snapshot(joints, confidence = if (f % 97 == 0) 0.4f else 1f),
                timestamp(f),
                out,
            )
            if (f == 300 || f == 600) {
                assertFalse("frame $f should be dropped", accepted)
            } else {
                assertTrue("frame $f should be accepted", accepted)
            }

            // Every output channel must remain finite and bounded.
            for (i in out.indices) {
                assertTrue("non-finite output at frame $f channel $i", out[i].isFinite())
                assertTrue("implausible output at frame $f channel $i", abs(out[i]) < 5f)
            }
            val wristZ = out[jointIndex(HandJointType.WRIST) * 3 + 2]
            val tipZ = out[jointIndex(HandJointType.INDEX_TIP) * 3 + 2]
            assertTrue("index tip should stay ahead of wrist", tipZ - wristZ > 0.10f)

            // Cycle pinch strength via the deterministic helper throughout soak.
            val ratio = 0.38f + 0.24f * sin(2.0 * Math.PI * f / 80.0).toFloat()
            val strength = smoother.computeStabilizedPinchStrength(
                thumbTip = Vec3.ZERO,
                indexTip = Vec3(ratio * 0.1f, 0f, 0f),
                palmScaleMeters = 0.1f,
                confidence = 1f,
            )
            assertTrue("pinch strength out of range: $strength", strength in 0f..1f)
            if (smoother.isPinching) {
                assertTrue("latched pinch strength should stay >= 0.5", strength >= 0.5f - 1e-4f)
            }
            if (smoother.isPinching != lastPinchLatched) {
                pinchLatchTransitions++
                lastPinchLatched = smoother.isPinching
            }
        }

        assertEquals(frames, smoother.processedFrames)
        assertEquals(frames, smoother.acceptedFrames + smoother.droppedFrames)
        assertEquals(wholeDrops, smoother.droppedFrames)
        assertEquals(frames - wholeDrops, smoother.acceptedFrames)
        // Each whole-hand teleport rejects all 26 joints; single-joint
        // corruptions reject one joint each.
        assertEquals(wholeDrops * 26 + singleJointDrops, smoother.droppedJoints)
        assertEquals(
            smoother.droppedFrames + smoother.droppedJoints,
            smoother.dropCount,
        )
        assertTrue("pinch should cycle during soak", pinchLatchTransitions >= 4)
        assertTrue(smoother.isInitialized)
    }
}
