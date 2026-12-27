package com.bloodaura.core.audio

import com.bloodaura.core.hardware.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class HeadTrackedHrtfPannerTest {

    private val panner = HeadTrackedHrtfPanner()
    private val halfSqrt2 = (1.0 / sqrt(2.0)).toFloat()

    private fun assertClose(
        expected: Float,
        actual: Float,
        tolerance: Float = 1e-3f,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun assertClose(
        expected: Double,
        actual: Double,
        tolerance: Double = 1e-3,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun assertClose(
        expected: Double,
        actual: Float,
        tolerance: Double = 1e-3,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual.toDouble()) <= tolerance,
        )
    }

    private fun assertVecClose(expected: Vec3, actual: Vec3, tolerance: Float = 1e-4f) {
        assertClose(expected.x, actual.x, tolerance, "x")
        assertClose(expected.y, actual.y, tolerance, "y")
        assertClose(expected.z, actual.z, tolerance, "z")
    }

    private fun expectedItdMicroseconds(
        lateralAngleDeg: Float,
        radiusMeters: Double = 0.0875,
        speed: Double = 343.0,
    ): Double {
        val rad = Math.toRadians(lateralAngleDeg.toDouble())
        return radiusMeters / speed * (abs(rad) + sin(abs(rad))) * 1_000_000.0
    }

    private fun expectedIldDb(
        frequencyHz: Double,
        unitX: Double,
        maxIldDb: Double = 14.0,
        cornerHz: Double = 2_400.0,
    ): Double {
        val ratio = frequencyHz / cornerHz
        val shadow = (ratio * ratio) / (1.0 + ratio * ratio)
        return maxIldDb * shadow * unitX
    }

    private fun dbOf(gain: Float): Double = 20.0 * log10(gain.toDouble())

    private fun flatPanner(): HeadTrackedHrtfPanner = HeadTrackedHrtfPanner(
        HrtfPannerConfig(
            frontHighShelfDb = 0f,
            rearHighShelfDb = 0f,
            elevationHighShelfDb = 0f,
            rearLowShelfDb = 0f,
        ),
    )

    @Test
    fun frontCenterSourceHasNoItdIldAndFrontPinnaCue() {
        val frame = panner.pan(
            HrtfListener(),
            HrtfSoundSource("front", Vec3(0f, 0f, 2f)),
        )

        assertTrue(frame.isValid)
        assertFalse(frame.isSilent)
        assertEquals("front", frame.sourceId)
        assertVecClose(Vec3.FORWARD, frame.localDirection)
        assertClose(0f, frame.azimuthDeg, 1e-4f)
        assertClose(0f, frame.elevationDeg, 1e-4f)
        assertClose(0f, frame.lateralAngleDeg, 1e-4f)
        assertClose(2f, frame.distanceMeters, 1e-5f)
        assertClose(2f, frame.effectiveDistanceMeters, 1e-5f)

        assertClose(0f, frame.itdMicroseconds, 1e-4f)
        assertClose(0f, frame.itdSamples, 1e-4f)
        assertClose(0f, frame.leftDelaySamples, 1e-4f)
        assertClose(0f, frame.rightDelaySamples, 1e-4f)
        assertClose(0f, frame.ildLowDb, 1e-4f)
        assertClose(0f, frame.ildMidDb, 1e-4f)
        assertClose(0f, frame.ildHighDb, 1e-4f)

        val pinna = frame.pinna
        assertClose(0f, pinna.lowShelfGainDb, 1e-4f)
        assertClose(0f, pinna.elevationHighShelfDb, 1e-4f)
        assertClose(1f, pinna.frontBackHighShelfDb, 1e-4f)
        assertClose(1f, pinna.highShelfGainDb, 1e-4f)
        assertClose(7_500f, pinna.notchFrequencyHz, 1e-3f)
        assertClose(-6f, pinna.notchDepthDb, 1e-4f)

        val inv = 20.0 * log10(1.0 / 2.0)
        assertClose(inv, frame.inverseDistanceGainDb, 1e-3)
        assertClose(-0.01f, frame.airAbsorptionLowDb, 1e-5f)
        assertClose(-0.06f, frame.airAbsorptionMidDb, 1e-5f)
        assertClose(-0.30f, frame.airAbsorptionHighDb, 1e-5f)

        val lowGain = 10.0.pow((inv - 0.01) / 20.0).toFloat()
        val midGain = 10.0.pow((inv - 0.06) / 20.0).toFloat()
        val highGain = 10.0.pow((inv - 0.30 + 1.0) / 20.0).toFloat()
        assertClose(lowGain, frame.lowLeftGain, 1e-5f)
        assertClose(lowGain, frame.lowRightGain, 1e-5f)
        assertClose(midGain, frame.midLeftGain, 1e-5f)
        assertClose(midGain, frame.midRightGain, 1e-5f)
        assertClose(highGain, frame.highLeftGain, 1e-5f)
        assertClose(highGain, frame.highRightGain, 1e-5f)
        assertClose(lowGain, frame.leftGain(HrtfFrequencyBand.LOW), 1e-5f)
        assertClose(midGain, frame.rightGain(HrtfFrequencyBand.MID), 1e-5f)
    }

    @Test
    fun rightLateralSourceProducesWoodworthSchlosbergItd() {
        val frame = panner.pan(
            HrtfListener(),
            HrtfSoundSource("right", Vec3(2f, 0f, 0f)),
        )

        assertTrue(frame.isValid)
        assertClose(90f, frame.azimuthDeg, 1e-4f)
        assertClose(0f, frame.elevationDeg, 1e-4f)
        assertClose(90f, frame.lateralAngleDeg, 1e-4f)

        val expectedUs = expectedItdMicroseconds(90f)
        val expectedSamples = expectedUs * 1e-6 * 48_000.0
        assertClose(expectedUs, frame.itdMicroseconds, 1e-2)
        assertClose(expectedSamples, frame.itdSamples, 1e-3)
        // Woodworth-Schlosberg maximum at 48 kHz for a 0.0875 m head is ~31.5 samples.
        assertClose(655.84f, frame.itdMicroseconds, 0.05f)
        assertClose(31.48f, frame.itdSamples, 0.01f)

        // Positive ITD: right hemisphere source reaches the right ear first.
        assertClose(frame.itdSamples, frame.leftDelaySamples, 1e-4f)
        assertClose(0f, frame.rightDelaySamples, 1e-4f)

        // Positive ILD: right ear louder than left ear in every band.
        assertTrue(frame.ildLowDb > 0f)
        assertTrue(frame.ildMidDb > frame.ildLowDb)
        assertTrue(frame.ildHighDb > frame.ildMidDb)
        assertTrue(frame.lowRightGain > frame.lowLeftGain)
        assertTrue(frame.midRightGain > frame.midLeftGain)
        assertTrue(frame.highRightGain > frame.highLeftGain)
        assertClose(frame.ildLowDb.toDouble(), dbOf(frame.lowRightGain / frame.lowLeftGain), 1e-2)
        assertClose(frame.ildMidDb.toDouble(), dbOf(frame.midRightGain / frame.midLeftGain), 1e-2)
        assertClose(frame.ildHighDb.toDouble(), dbOf(frame.highRightGain / frame.highLeftGain), 1e-2)
        assertClose(
            expectedIldDb(500.0, 1.0),
            frame.ildLowDb,
            1e-3,
        )
        assertClose(expectedIldDb(2_000.0, 1.0), frame.ildMidDb, 1e-3)
        assertClose(expectedIldDb(8_000.0, 1.0), frame.ildHighDb, 1e-3)
    }

    @Test
    fun leftLateralSourceIsMirrorSymmetricToRight() {
        val left = panner.pan(HrtfListener(), HrtfSoundSource("left", Vec3(-2f, 0f, 0f)))
        val right = panner.pan(HrtfListener(), HrtfSoundSource("right", Vec3(2f, 0f, 0f)))

        assertClose(-90f, left.azimuthDeg, 1e-4f)
        assertClose(-90f, left.lateralAngleDeg, 1e-4f)
        assertClose(-right.itdMicroseconds, left.itdMicroseconds, 1e-3f)
        assertClose(-right.itdSamples, left.itdSamples, 1e-4f)
        assertClose(0f, left.leftDelaySamples, 1e-4f)
        assertClose(-left.itdSamples, left.rightDelaySamples, 1e-4f)
        assertTrue(left.ildLowDb < 0f)
        assertTrue(left.ildMidDb < left.ildLowDb)
        assertTrue(left.ildHighDb < left.ildMidDb)
        assertClose(-right.ildLowDb, left.ildLowDb, 1e-4f)
        assertClose(-right.ildMidDb, left.ildMidDb, 1e-4f)
        assertClose(-right.ildHighDb, left.ildHighDb, 1e-4f)

        assertTrue(left.lowLeftGain > left.lowRightGain)
        assertTrue(left.midLeftGain > left.midRightGain)
        assertTrue(left.highLeftGain > left.highRightGain)
        assertClose(left.lowLeftGain, right.lowRightGain, 1e-6f)
        assertClose(left.highRightGain, right.highLeftGain, 1e-6f)
    }

    @Test
    fun ildIsFrequencyDependentAndZeroOnMedianPlane() {
        val rightDir = Vec3(1f, 0f, 0f)
        val freqs = floatArrayOf(250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f)
        var previous = 0f
        for (freq in freqs) {
            val ild = panner.computeIldDb(freq, rightDir)
            assertClose(expectedIldDb(freq.toDouble(), 1.0), ild, 1e-3)
            assertTrue("ILD should increase with frequency at $freq Hz", ild > previous)
            previous = ild
        }

        assertClose(0f, panner.computeIldDb(0f, rightDir), 1e-5f)
        assertClose(0f, panner.computeIldDb(-100f, rightDir), 1e-5f)
        assertClose(0f, panner.computeIldDb(Float.NaN, rightDir), 1e-5f)
        assertClose(0f, panner.computeIldDb(2_000f, Vec3(0f, 0f, 1f)), 1e-5f)
        assertClose(0f, panner.computeIldDb(2_000f, Vec3(0f, 0f, -1f)), 1e-5f)
        assertClose(0f, panner.computeIldDb(2_000f, Vec3.ZERO), 1e-5f)
        assertClose(
            -panner.computeIldDb(2_000f, rightDir),
            panner.computeIldDb(2_000f, Vec3(-1f, 0f, 0f)),
            1e-4f,
        )

        // 45 degrees right: x = sin(45 deg) scales the ILD.
        val diag = panner.pan(
            HrtfListener(),
            HrtfSoundSource("diag", Vec3(1f, 0f, 1f)),
        )
        assertClose(45f, diag.azimuthDeg, 1e-3f)
        assertClose(halfSqrt2, diag.localDirection.x, 1e-4f)
        assertClose(expectedIldDb(8_000.0, halfSqrt2.toDouble()), diag.ildHighDb, 1e-3)

        // Elevation reduces the horizontal component, hence reduces lateral angle and ILD.
        val elevated = panner.pan(
            HrtfListener(),
            HrtfSoundSource("elevated", Vec3(0f, 1f, 0f)),
        )
        assertClose(0f, elevated.ildHighDb, 1e-4f)
        assertClose(0f, elevated.itdMicroseconds, 1e-4f)
    }

    @Test
    fun woodworthSchlosbergItdIsMonotonicWithLateralAngle() {
        var previous = 0f
        for (angleDeg in intArrayOf(0, 15, 30, 45, 60, 75, 90)) {
            val rad = Math.toRadians(angleDeg.toDouble())
            val dir = Vec3(sin(rad).toFloat(), 0f, kotlin.math.cos(rad).toFloat())
            val itd = panner.computeItdMicroseconds(dir)
            assertClose(expectedItdMicroseconds(angleDeg.toFloat()), itd, 1e-2)
            if (angleDeg > 0) {
                assertTrue("ITD should increase with lateral angle", itd > previous)
            }
            previous = itd
        }
        // Non-normalized input is normalised before computing the lateral angle.
        assertClose(
            panner.computeItdMicroseconds(Vec3(1f, 0f, 0f)),
            panner.computeItdMicroseconds(Vec3(7f, 0f, 0f)),
            1e-3f,
        )
        assertClose(0f, panner.computeItdMicroseconds(Vec3.ZERO), 1e-5f)
        assertClose(0f, panner.computeItdMicroseconds(Vec3(0f, 0f, -1f)), 1e-5f)
    }

    @Test
    fun elevationAndFrontBackPinnaSpectralShelfCues() {
        val above = panner.pan(HrtfListener(), HrtfSoundSource("above", Vec3(0f, 2f, 0f)))
        assertClose(0f, above.azimuthDeg, 1e-4f)
        assertClose(90f, above.elevationDeg, 1e-4f)
        assertClose(0f, above.lateralAngleDeg, 1e-4f)
        assertClose(4f, above.pinna.elevationHighShelfDb, 1e-4f)
        assertClose(0f, above.pinna.frontBackHighShelfDb, 1e-4f)
        assertClose(4f, above.pinna.highShelfGainDb, 1e-4f)
        assertClose(0f, above.pinna.lowShelfGainDb, 1e-4f)
        assertClose(10_500f, above.pinna.notchFrequencyHz, 1e-3f)
        assertClose(-6f, above.pinna.notchDepthDb, 1e-4f)
        assertTrue(above.highLeftGain > above.lowLeftGain)

        val below = panner.pan(HrtfListener(), HrtfSoundSource("below", Vec3(0f, -2f, 0f)))
        assertClose(-90f, below.elevationDeg, 1e-4f)
        assertClose(-4f, below.pinna.elevationHighShelfDb, 1e-4f)
        assertClose(-4f, below.pinna.highShelfGainDb, 1e-4f)
        assertClose(4_500f, below.pinna.notchFrequencyHz, 1e-3f)
        assertTrue(below.highLeftGain < below.lowLeftGain)

        val behind = panner.pan(HrtfListener(), HrtfSoundSource("behind", Vec3(0f, 0f, -2f)))
        assertClose(180f, behind.azimuthDeg, 1e-4f)
        assertClose(0f, behind.elevationDeg, 1e-4f)
        assertClose(0f, behind.lateralAngleDeg, 1e-4f)
        assertClose(-4.5f, behind.pinna.frontBackHighShelfDb, 1e-4f)
        assertClose(-4.5f, behind.pinna.highShelfGainDb, 1e-4f)
        assertClose(1.8f, behind.pinna.lowShelfGainDb, 1e-4f)
        assertClose(7_500f, behind.pinna.notchFrequencyHz, 1e-3f)
        assertClose(0f, behind.itdMicroseconds, 1e-4f)
        assertClose(0f, behind.ildHighDb, 1e-4f)
        assertTrue(behind.highLeftGain < behind.lowLeftGain)

        val behindAbove = panner.pan(
            HrtfListener(),
            HrtfSoundSource("behindAbove", Vec3(0f, halfSqrt2, -halfSqrt2)),
        )
        assertClose(45f, behindAbove.elevationDeg, 1e-3f)
        assertClose(180f, behindAbove.azimuthDeg, 1e-3f)
        assertClose(4f * halfSqrt2, behindAbove.pinna.elevationHighShelfDb, 1e-3f)
        assertClose(-4.5f * halfSqrt2, behindAbove.pinna.frontBackHighShelfDb, 1e-3f)
        assertClose(-0.5f * halfSqrt2, behindAbove.pinna.highShelfGainDb, 1e-3f)
        assertClose(1.8f * halfSqrt2, behindAbove.pinna.lowShelfGainDb, 1e-3f)
        assertClose(7_500f + 3_000f * halfSqrt2, behindAbove.pinna.notchFrequencyHz, 1e-2f)
    }

    @Test
    fun frontAndRearSourcesShareItdAndIldButDifferInPinnaShelves() {
        val front = panner.pan(HrtfListener(), HrtfSoundSource("front", Vec3(1f, 0f, 1f)))
        val rear = panner.pan(HrtfListener(), HrtfSoundSource("rear", Vec3(1f, 0f, -1f)))

        assertClose(45f, front.azimuthDeg, 1e-3f)
        assertClose(135f, rear.azimuthDeg, 1e-3f)
        assertClose(front.lateralAngleDeg, rear.lateralAngleDeg, 1e-4f)
        assertClose(front.itdMicroseconds, rear.itdMicroseconds, 1e-3f)
        assertClose(front.itdSamples, rear.itdSamples, 1e-4f)
        assertClose(front.ildLowDb, rear.ildLowDb, 1e-4f)
        assertClose(front.ildMidDb, rear.ildMidDb, 1e-4f)
        assertClose(front.ildHighDb, rear.ildHighDb, 1e-4f)
        assertClose(front.pinna.notchFrequencyHz, rear.pinna.notchFrequencyHz, 1e-4f)
        assertClose(front.distanceMeters, rear.distanceMeters, 1e-5f)

        assertClose(1f * halfSqrt2, front.pinna.frontBackHighShelfDb, 1e-3f)
        assertClose(-4.5f * halfSqrt2, rear.pinna.frontBackHighShelfDb, 1e-3f)
        assertClose(0f, front.pinna.lowShelfGainDb, 1e-4f)
        assertClose(1.8f * halfSqrt2, rear.pinna.lowShelfGainDb, 1e-3f)
        assertTrue(front.highLeftGain > rear.highLeftGain)
        assertTrue(rear.lowLeftGain > front.lowLeftGain)

        val expectedFrontBackDeltaDb = (1f * halfSqrt2) - (-4.5f * halfSqrt2)
        assertClose(
            expectedFrontBackDeltaDb.toDouble(),
            dbOf(front.highLeftGain / rear.highLeftGain),
            1e-2,
        )
        assertClose(
            (1.8f * halfSqrt2).toDouble(),
            dbOf(rear.lowLeftGain / front.lowLeftGain),
            1e-2,
        )
    }

    @Test
    fun azimuthAndElevationMappingConventions() {
        val right = panner.pan(HrtfListener(), HrtfSoundSource("r", Vec3(1f, 0f, 0f)))
        assertClose(90f, right.azimuthDeg, 1e-4f)
        assertClose(0f, right.elevationDeg, 1e-4f)

        val left = panner.pan(HrtfListener(), HrtfSoundSource("l", Vec3(-1f, 0f, 0f)))
        assertClose(-90f, left.azimuthDeg, 1e-4f)

        val back = panner.pan(HrtfListener(), HrtfSoundSource("b", Vec3(0f, 0f, -1f)))
        assertClose(180f, back.azimuthDeg, 1e-4f)

        val diagonal = panner.pan(HrtfListener(), HrtfSoundSource("d", Vec3(1f, 1f, 1f)))
        assertClose(45f, diagonal.azimuthDeg, 1e-3f)
        assertClose(Math.toDegrees(atan2(1.0, sqrt(2.0))).toFloat(), diagonal.elevationDeg, 1e-3f)
        assertClose(Math.toDegrees(asin(1.0 / sqrt(3.0))).toFloat(), diagonal.lateralAngleDeg, 1e-3f)
        assertClose(35.2644f, diagonal.elevationDeg, 1e-2f)

        val downLeftBack = panner.pan(HrtfListener(), HrtfSoundSource("dlb", Vec3(-1f, -1f, -1f)))
        assertClose(-135f, downLeftBack.azimuthDeg, 1e-2f)
        assertClose(-35.2644f, downLeftBack.elevationDeg, 1e-2f)
        assertClose(-35.2644f, downLeftBack.lateralAngleDeg, 1e-2f)
    }

    @Test
    fun headYawInverseRotationMovesSourceToOppositeEar() {
        val facingRight = HeadQuaternion.fromYawPitchRoll(90f, 0f, 0f)
        val listener = HrtfListener(orientation = facingRight)

        // World-anchored source straight ahead (+Z). Head turned right (+X) -> source is on the left.
        val frame = panner.pan(listener, HrtfSoundSource("ahead", Vec3(0f, 0f, 2f)))
        assertTrue(frame.isValid)
        assertVecClose(Vec3(-1f, 0f, 0f), frame.localDirection)
        assertClose(-90f, frame.azimuthDeg, 1e-3f)
        assertClose(0f, frame.elevationDeg, 1e-3f)
        assertTrue(frame.itdMicroseconds < 0f)
        assertClose(0f, frame.leftDelaySamples, 1e-4f)
        assertTrue(frame.rightDelaySamples > 0f)
        assertClose(-frame.itdSamples, frame.rightDelaySamples, 1e-4f)
        assertTrue(frame.ildHighDb < 0f)
        assertTrue(frame.lowLeftGain > frame.lowRightGain)

        val facingLeft = HrtfListener(orientation = HeadQuaternion.fromYawPitchRoll(-90f, 0f, 0f))
        val leftFrame = panner.pan(facingLeft, HrtfSoundSource("ahead", Vec3(0f, 0f, 2f)))
        assertClose(90f, leftFrame.azimuthDeg, 1e-3f)
        assertTrue(leftFrame.itdMicroseconds > 0f)
        assertTrue(leftFrame.leftDelaySamples > 0f)
        assertClose(0f, leftFrame.rightDelaySamples, 1e-4f)
        assertClose(frame.itdMicroseconds, -leftFrame.itdMicroseconds, 1e-3f)
    }

    @Test
    fun headYaw180TurnsFrontSourceBehindWithRearPinnaCue() {
        val listener = HrtfListener(orientation = HeadQuaternion.fromYawPitchRoll(180f, 0f, 0f))
        val frame = panner.pan(listener, HrtfSoundSource("ahead", Vec3(0f, 0f, 2f)))

        assertVecClose(Vec3(0f, 0f, -1f), frame.localDirection)
        assertClose(180f, frame.azimuthDeg, 1e-3f)
        assertClose(-4.5f, frame.pinna.frontBackHighShelfDb, 1e-3f)
        assertClose(1.8f, frame.pinna.lowShelfGainDb, 1e-3f)
        assertClose(7_500f, frame.pinna.notchFrequencyHz, 1e-3f)
        assertClose(0f, frame.itdMicroseconds, 1e-4f)
        assertClose(0f, frame.ildHighDb, 1e-4f)
    }

    @Test
    fun headPitchAndRollInverseRotationsProduceElevationCues() {
        val lookingUp = HeadQuaternion.fromYawPitchRoll(0f, 90f, 0f)
        assertVecClose(Vec3(0f, 1f, 0f), lookingUp.rotate(Vec3.FORWARD), 1e-3f)

        // Head tilted back 90 deg: a source straight above the world is straight ahead in head-local space.
        val overhead = panner.pan(
            HrtfListener(orientation = lookingUp),
            HrtfSoundSource("overhead", Vec3(0f, 2f, 0f)),
        )
        assertVecClose(Vec3(0f, 0f, 1f), overhead.localDirection, 1e-3f)
        assertClose(0f, overhead.azimuthDeg, 1e-3f)
        assertClose(0f, overhead.elevationDeg, 1e-3f)
        assertClose(0f, overhead.itdMicroseconds, 1e-3f)

        // The same head pose sees a world-forward source below the head.
        val forward = panner.pan(
            HrtfListener(orientation = lookingUp),
            HrtfSoundSource("forward", Vec3(0f, 0f, 2f)),
        )
        assertVecClose(Vec3(0f, -1f, 0f), forward.localDirection, 1e-3f)
        assertClose(-90f, forward.elevationDeg, 1e-3f)
        assertClose(-4f, forward.pinna.elevationHighShelfDb, 1e-3f)
        assertClose(4_500f, forward.pinna.notchFrequencyHz, 1e-3f)

        val rolledRight = HeadQuaternion.fromYawPitchRoll(0f, 0f, 90f)
        assertVecClose(Vec3(1f, 0f, 0f), rolledRight.rotate(Vec3.UP), 1e-3f)
        // Head rolled right: world +X (right) is now up in head-local space.
        val rightOfHead = panner.pan(
            HrtfListener(orientation = rolledRight),
            HrtfSoundSource("worldRight", Vec3(1f, 0f, 0f)),
        )
        assertVecClose(Vec3(0f, 1f, 0f), rightOfHead.localDirection, 1e-3f)
        assertClose(90f, rightOfHead.elevationDeg, 1e-3f)
        assertClose(4f, rightOfHead.pinna.elevationHighShelfDb, 1e-3f)
    }

    @Test
    fun listenerTranslationChangesDistanceAndDirection() {
        val movedListener = HrtfListener(positionMeters = Vec3(0f, 0f, 5f))
        val behind = panner.pan(movedListener, HrtfSoundSource("src", Vec3(0f, 0f, 2f)))
        assertClose(3f, behind.distanceMeters, 1e-4f)
        assertVecClose(Vec3(0f, 0f, -1f), behind.localDirection)
        assertClose(180f, behind.azimuthDeg, 1e-3f)
        assertTrue(behind.pinna.frontBackHighShelfDb < 0f)

        val sideways = panner.pan(movedListener, HrtfSoundSource("src", Vec3(3f, 0f, 5f)))
        assertClose(3f, sideways.distanceMeters, 1e-4f)
        assertClose(90f, sideways.azimuthDeg, 1e-3f)
        assertTrue(sideways.itdMicroseconds > 0f)

        // Combined 6DoF pose: translated & yawed right 90 deg; world +Z lies to head-left.
        val combined = HrtfListener(
            positionMeters = Vec3(1f, 2f, 3f),
            orientation = HeadQuaternion.fromYawPitchRoll(90f, 0f, 0f),
        )
        val frame = panner.pan(combined, HrtfSoundSource("src", Vec3(1f, 2f, 8f)))
        assertClose(5f, frame.distanceMeters, 1e-4f)
        assertVecClose(Vec3(-1f, 0f, 0f), frame.localDirection)
        assertClose(-90f, frame.azimuthDeg, 1e-3f)
    }

    @Test
    fun distanceRolloffAndAirAbsorptionAreFrequencyDependent() {
        val flat = flatPanner()
        val listener = HrtfListener()

        val atReference = flat.pan(listener, HrtfSoundSource("s", Vec3(0f, 0f, 1f)))
        assertClose(0f, atReference.inverseDistanceGainDb, 1e-4f)
        assertClose(0f, atReference.airAbsorptionLowDb, 1e-5f)
        assertClose(0f, atReference.airAbsorptionMidDb, 1e-5f)
        assertClose(0f, atReference.airAbsorptionHighDb, 1e-5f)
        assertClose(1f, atReference.lowLeftGain, 1e-4f)
        assertClose(1f, atReference.midLeftGain, 1e-4f)
        assertClose(1f, atReference.highLeftGain, 1e-4f)

        val atTwo = flat.pan(listener, HrtfSoundSource("s", Vec3(0f, 0f, 2f)))
        val inv2 = 20.0 * log10(0.5)
        assertClose(inv2, atTwo.inverseDistanceGainDb, 1e-3)
        assertClose(-0.01f, atTwo.airAbsorptionLowDb, 1e-5f)
        assertClose(-0.06f, atTwo.airAbsorptionMidDb, 1e-5f)
        assertClose(-0.30f, atTwo.airAbsorptionHighDb, 1e-5f)
        assertClose(10.0.pow((inv2 - 0.01) / 20.0).toFloat(), atTwo.lowLeftGain, 1e-4f)
        assertClose(10.0.pow((inv2 - 0.06) / 20.0).toFloat(), atTwo.midLeftGain, 1e-4f)
        assertClose(10.0.pow((inv2 - 0.30) / 20.0).toFloat(), atTwo.highLeftGain, 1e-4f)
        assertTrue(atTwo.highLeftGain < atTwo.midLeftGain)
        assertTrue(atTwo.midLeftGain < atTwo.lowLeftGain)

        val atTen = flat.pan(listener, HrtfSoundSource("s", Vec3(0f, 0f, 10f)))
        val inv10 = 20.0 * log10(0.1)
        assertClose(inv10, atTen.inverseDistanceGainDb, 1e-3)
        assertClose(-0.09f, atTen.airAbsorptionLowDb, 1e-4f)
        assertClose(-0.54f, atTen.airAbsorptionMidDb, 1e-4f)
        assertClose(-2.70f, atTen.airAbsorptionHighDb, 1e-3f)
        assertClose(HrtfPannerConfig().airAbsorptionHighDbPerMeter, 0.30f, 1e-6f)
        assertTrue(atTen.highLeftGain < atTen.lowLeftGain)
        assertClose(
            -2.61,
            dbOf(atTen.highLeftGain / atTen.lowLeftGain),
            1e-2,
        )
    }

    @Test
    fun distanceIsClampedToMinAndMaxBounds() {
        val flat = flatPanner()
        val tooClose = flat.pan(HrtfListener(), HrtfSoundSource("near", Vec3(0f, 0f, 0.05f)))
        assertClose(0.05f, tooClose.distanceMeters, 1e-5f)
        assertClose(0.25f, tooClose.effectiveDistanceMeters, 1e-5f)
        val invNear = 20.0 * log10(1.0 / 0.25)
        assertClose(invNear, tooClose.inverseDistanceGainDb, 1e-3)
        assertClose(4f, tooClose.lowLeftGain, 1e-3f)
        assertClose(0f, tooClose.airAbsorptionHighDb, 1e-5f)

        val tooFar = flat.pan(HrtfListener(), HrtfSoundSource("far", Vec3(0f, 0f, 200f)))
        assertClose(200f, tooFar.distanceMeters, 1e-3f)
        assertClose(100f, tooFar.effectiveDistanceMeters, 1e-3f)
        assertClose(-40f, tooFar.inverseDistanceGainDb, 1e-3f)
        assertClose(-0.99f, tooFar.airAbsorptionLowDb, 1e-3f)
        assertClose(-5.94f, tooFar.airAbsorptionMidDb, 1e-3f)
        assertClose(-29.70f, tooFar.airAbsorptionHighDb, 1e-2f)
        assertClose(
            10.0.pow((-40.0 - 0.99) / 20.0).toFloat(),
            tooFar.lowLeftGain,
            1e-4f,
        )
        assertClose(
            10.0.pow((-40.0 - 29.70) / 20.0).toFloat(),
            tooFar.highLeftGain,
            1e-4f,
        )
    }

    @Test
    fun coincidentSourceDefaultsToForwardAndClampsDistance() {
        val listener = HrtfListener(positionMeters = Vec3(1f, 2f, 3f))
        val frame = panner.pan(listener, HrtfSoundSource("same", Vec3(1f, 2f, 3f)))

        assertTrue(frame.isValid)
        assertClose(0f, frame.distanceMeters, 1e-5f)
        assertClose(0.25f, frame.effectiveDistanceMeters, 1e-5f)
        assertVecClose(Vec3.FORWARD, frame.localDirection)
        assertClose(0f, frame.azimuthDeg, 1e-4f)
        assertClose(0f, frame.elevationDeg, 1e-4f)
        assertClose(0f, frame.itdMicroseconds, 1e-4f)
        assertClose(0f, frame.ildHighDb, 1e-4f)
        assertClose(1f, frame.pinna.frontBackHighShelfDb, 1e-4f)
        assertClose(20.0 * log10(4.0), frame.inverseDistanceGainDb, 1e-3)
    }

    @Test
    fun sourceGainMuteAndInvalidGainAreHandled() {
        val listener = HrtfListener()
        val base = panner.pan(listener, HrtfSoundSource("s", Vec3(1f, 0f, 2f), gain = 1f))
        val half = panner.pan(listener, HrtfSoundSource("s", Vec3(1f, 0f, 2f), gain = 0.5f))

        assertClose(base.lowLeftGain * 0.5f, half.lowLeftGain, 1e-5f)
        assertClose(base.midRightGain * 0.5f, half.midRightGain, 1e-5f)
        assertClose(base.highLeftGain * 0.5f, half.highLeftGain, 1e-5f)
        assertClose(base.itdMicroseconds, half.itdMicroseconds, 1e-5f)

        val muted = panner.pan(listener, HrtfSoundSource("s", Vec3(1f, 0f, 2f), gain = 1f, muted = true))
        assertTrue(muted.isValid)
        assertTrue(muted.isSilent)
        assertClose(0f, muted.lowLeftGain, 1e-6f)
        assertClose(0f, muted.midRightGain, 1e-6f)
        assertClose(0f, muted.highRightGain, 1e-6f)
        assertClose(base.itdMicroseconds, muted.itdMicroseconds, 1e-4f)
        assertClose(base.pinna.highShelfGainDb, muted.pinna.highShelfGainDb, 1e-4f)

        val negative = panner.pan(listener, HrtfSoundSource("s", Vec3(1f, 0f, 2f), gain = -3f))
        assertTrue(negative.isValid)
        assertTrue(negative.isSilent)

        val nanGain = panner.pan(listener, HrtfSoundSource("s", Vec3(1f, 0f, 2f), gain = Float.NaN))
        assertTrue(nanGain.isValid)
        assertTrue(nanGain.isSilent)

        val huge = panner.pan(listener, HrtfSoundSource("s", Vec3(1f, 0f, 2f), gain = 100f))
        assertTrue(huge.isValid)
        assertClose(HeadTrackedHrtfPanner.MAX_SOURCE_GAIN * base.midLeftGain, huge.midLeftGain, 1e-4f)
    }

    @Test
    fun invalidGeometryProducesSilentInvalidFrame() {
        val listener = HrtfListener()

        val nanSource = panner.pan(
            listener,
            HrtfSoundSource("bad", Vec3(Float.NaN, 0f, 1f)),
        )
        assertFalse(nanSource.isValid)
        assertTrue(nanSource.isSilent)
        assertEquals("bad", nanSource.sourceId)
        assertVecClose(Vec3.ZERO, nanSource.localDirection)
        assertClose(0f, nanSource.itdMicroseconds, 1e-6f)
        assertClose(0f, nanSource.highRightGain, 1e-6f)

        val infSource = panner.pan(
            listener,
            HrtfSoundSource("inf", Vec3(Float.POSITIVE_INFINITY, 0f, 1f)),
        )
        assertFalse(infSource.isValid)
        assertTrue(infSource.isSilent)

        val badListenerPos = panner.pan(
            HrtfListener(positionMeters = Vec3(0f, Float.NaN, 0f)),
            HrtfSoundSource("s", Vec3(0f, 0f, 1f)),
        )
        assertFalse(badListenerPos.isValid)
        assertTrue(badListenerPos.isSilent)

        val badOrientation = panner.pan(
            HrtfListener(orientation = HeadQuaternion(Float.NaN, 0f, 0f, 1f)),
            HrtfSoundSource("s", Vec3(0f, 0f, 1f)),
        )
        assertFalse(badOrientation.isValid)
        assertTrue(badOrientation.isSilent)

        val zeroQuaternion = panner.pan(
            HrtfListener(orientation = HeadQuaternion(0f, 0f, 0f, 0f)),
            HrtfSoundSource("s", Vec3(0f, 0f, 1f)),
        )
        assertFalse(zeroQuaternion.isValid)
        assertTrue(zeroQuaternion.isSilent)
    }

    @Test
    fun quaternionMathRotatesAndInverseRotatesConsistently() {
        val q = HeadQuaternion.fromAxisAngle(Vec3.UP, (PI / 2.0).toFloat())
        assertClose(1f, q.length(), 1e-5f)
        assertVecClose(Vec3(1f, 0f, 0f), q.rotate(Vec3.FORWARD), 1e-4f)
        assertVecClose(Vec3(0f, 0f, -1f), q.rotate(Vec3(1f, 0f, 0f)), 1e-4f)
        assertVecClose(Vec3.FORWARD, q.inverseRotate(Vec3(1f, 0f, 0f)), 1e-4f)
        assertVecClose(Vec3(1f, 0f, 0f), q.inverseRotate(q.rotate(Vec3(1f, 0f, 0f))), 1e-4f)

        val v = Vec3(0.3f, -0.7f, 1.1f)
        val rotated = q.rotate(v)
        assertClose(v.length(), rotated.length(), 1e-4f)
        assertVecClose(v, q.inverseRotate(rotated), 1e-4f)
        assertVecClose(v, q.conjugate().rotate(rotated), 1e-4f)
        assertVecClose(v, q.inverse().rotate(rotated), 1e-4f)

        val identity = q * q.inverse()
        assertClose(0f, identity.x, 1e-4f)
        assertClose(0f, identity.y, 1e-4f)
        assertClose(0f, identity.z, 1e-4f)
        assertClose(1f, identity.w, 1e-4f)

        val nonUnit = HeadQuaternion(0f, 5f, 0f, 5f)
        assertClose(1f, nonUnit.normalized().length(), 1e-5f)
        assertVecClose(
            HeadQuaternion.fromAxisAngle(Vec3.UP, (PI / 2.0).toFloat()).rotate(Vec3.FORWARD),
            nonUnit.rotate(Vec3.FORWARD),
            1e-4f,
        )

        val pitch = HeadQuaternion.fromAxisAngle(Vec3(1f, 0f, 0f), (-PI / 2.0).toFloat())
        val yawThenPitch = q * pitch
        assertVecClose(
            q.rotate(pitch.rotate(v)),
            yawThenPitch.rotate(v),
            1e-4f,
        )
        assertVecClose(Vec3(0f, 1f, 0f), pitch.rotate(Vec3.FORWARD), 1e-4f)
        assertVecClose(Vec3.FORWARD, HeadQuaternion.IDENTITY.rotate(Vec3.FORWARD), 1e-5f)
        assertVecClose(Vec3(1f, 2f, 3f), HeadQuaternion.IDENTITY.inverseRotate(Vec3(1f, 2f, 3f)), 1e-5f)

        val zero = HeadQuaternion(0f, 0f, 0f, 0f)
        assertEquals(HeadQuaternion.IDENTITY, zero.normalized())
        assertVecClose(Vec3.FORWARD, zero.rotate(Vec3.FORWARD), 1e-5f)
        assertEquals(HeadQuaternion.IDENTITY, HeadQuaternion.fromAxisAngle(Vec3.ZERO, 1f))
        assertEquals(
            HeadQuaternion.IDENTITY,
            HeadQuaternion.fromAxisAngle(Vec3.UP, Float.NaN),
        )
        assertEquals(
            HeadQuaternion.IDENTITY,
            HeadQuaternion.fromYawPitchRoll(Float.NaN, 0f, 0f),
        )
    }

    @Test
    fun yawPitchRollBuilderMatchesAxisAngleComposition() {
        val yaw = HeadQuaternion.fromYawPitchRoll(90f, 0f, 0f)
        assertVecClose(
            Vec3(1f, 0f, 0f),
            yaw.rotate(Vec3.FORWARD),
            1e-3f,
        )
        val pitchUp = HeadQuaternion.fromYawPitchRoll(0f, 90f, 0f)
        assertVecClose(Vec3(0f, 1f, 0f), pitchUp.rotate(Vec3.FORWARD), 1e-3f)
        val rollRight = HeadQuaternion.fromYawPitchRoll(0f, 0f, 90f)
        assertVecClose(Vec3(1f, 0f, 0f), rollRight.rotate(Vec3.UP), 1e-3f)

        val combined = HeadQuaternion.fromYawPitchRoll(90f, 45f, -30f)
        assertClose(1f, combined.length(), 1e-5f)
        val v = Vec3(0.2f, 0.4f, -0.9f)
        assertClose(v.length(), combined.rotate(v).length(), 1e-4f)
        assertVecClose(v, combined.inverseRotate(combined.rotate(v)), 1e-3f)
    }

    @Test
    fun customConfigChangesHeadRadiusSampleRateAndIld() {
        val custom = HeadTrackedHrtfPanner(
            HrtfPannerConfig(
                sampleRateHz = 44_100,
                headRadiusMeters = 0.1f,
                speedOfSoundMetersPerSecond = 340f,
                maxIldDb = 20f,
                ildCornerHz = 2_500f,
            ),
        )
        val frame = custom.pan(HrtfListener(), HrtfSoundSource("r", Vec3(1f, 0f, 0f)))
        val expectedUs = expectedItdMicroseconds(90f, radiusMeters = 0.1, speed = 340.0)
        assertClose(expectedUs, frame.itdMicroseconds, 1e-2)
        assertClose(expectedUs * 1e-6 * 44_100.0, frame.itdSamples, 1e-3)
        assertClose(
            expectedIldDb(500.0, 1.0, maxIldDb = 20.0, cornerHz = 2_500.0),
            frame.ildLowDb,
            1e-3,
        )
        assertClose(
            expectedIldDb(8_000.0, 1.0, maxIldDb = 20.0, cornerHz = 2_500.0),
            frame.ildHighDb,
            1e-3,
        )

        // Sample rate changes sample delay but never the physical microsecond ITD.
        val sameAt96k = HeadTrackedHrtfPanner(
            HrtfPannerConfig(sampleRateHz = 96_000),
        ).pan(HrtfListener(), HrtfSoundSource("r", Vec3(1f, 0f, 0f)))
        val sameAt48k = panner.pan(HrtfListener(), HrtfSoundSource("r", Vec3(1f, 0f, 0f)))
        assertClose(sameAt48k.itdMicroseconds, sameAt96k.itdMicroseconds, 1e-3f)
        assertClose(sameAt48k.itdSamples * 2f, sameAt96k.itdSamples, 1e-3f)
    }

    @Test
    fun defaultConfigMatches48kAuraSettings() {
        assertEquals(48_000, panner.config.sampleRateHz)
        assertEquals(48_000, HeadTrackedHrtfPanner.DEFAULT_SAMPLE_RATE_HZ)
        assertClose(0.0875f, panner.config.headRadiusMeters, 1e-6f)
        assertClose(343f, panner.config.speedOfSoundMetersPerSecond, 1e-4f)
        assertEquals(HeadQuaternion(0f, 0f, 0f, 1f), HeadQuaternion.IDENTITY)
        assertEquals(48_000, HrtfPannerConfig().sampleRateHz)
    }

    @Test
    fun configValidationRejectsInvalidParameters() {
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(sampleRateHz = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(headRadiusMeters = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(speedOfSoundMetersPerSecond = -1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(referenceDistanceMeters = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(minDistanceMeters = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(minDistanceMeters = 5f, maxDistanceMeters = 2f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(maxIldDb = -1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(ildCornerHz = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(pinnaNotchMinHz = 9_000f, pinnaNotchMaxHz = 6_000f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(pinnaNotchDepthDb = -2f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(airAbsorptionHighDbPerMeter = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HrtfPannerConfig(headRadiusMeters = Float.NaN)
        }
    }

    @Test
    fun panAllPreservesOrderIdsAndMatchesIndividualPan() {
        val listener = HrtfListener(
            positionMeters = Vec3(0.5f, 0f, 0f),
            orientation = HeadQuaternion.fromYawPitchRoll(25f, -10f, 5f),
        )
        val sources = listOf(
            HrtfSoundSource("left", Vec3(-2f, 1f, 1f)),
            HrtfSoundSource("front", Vec3(0.5f, 0f, 3f)),
            HrtfSoundSource("rightRear", Vec3(4f, -1f, -2f), gain = 0.75f),
            HrtfSoundSource("muted", Vec3(1f, 0f, 1f), muted = true),
        )

        val frames = panner.panAll(listener, sources)
        assertEquals(4, frames.size)
        assertEquals(listOf("left", "front", "rightRear", "muted"), frames.map { it.sourceId })
        for (i in sources.indices) {
            val individual = panner.pan(listener, sources[i])
            assertEquals(individual, frames[i])
        }
        assertTrue(frames[0].isValid && !frames[0].isSilent)
        assertTrue(frames[3].isValid && frames[3].isSilent)
        assertTrue(frames[1].distanceMeters > 0f)
        assertTrue(panner.panAll(listener, emptyList()).isEmpty())
    }

    @Test
    fun spatialFrameHelpersReadBandValuesConsistently() {
        val frame = panner.pan(
            HrtfListener(),
            HrtfSoundSource("s", Vec3(-1f, 0.5f, -2f)),
        )
        for (band in HrtfFrequencyBand.values()) {
            val left = frame.leftGain(band)
            val right = frame.rightGain(band)
            assertTrue(left > 0f)
            assertTrue(right > 0f)
            assertClose(frame.ildDb(band).toDouble(), dbOf(right / left), 1e-2)
            assertTrue(frame.airAbsorptionDb(band) <= 0f)
        }
        assertClose(500f, HrtfFrequencyBand.LOW.centerFrequencyHz, 1e-3f)
        assertClose(2_000f, HrtfFrequencyBand.MID.centerFrequencyHz, 1e-3f)
        assertClose(8_000f, HrtfFrequencyBand.HIGH.centerFrequencyHz, 1e-3f)
        assertFalse(frame.isSilent)
    }
}
