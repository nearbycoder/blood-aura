package com.bloodaura.core.input

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OpenTrackHeadTrackerTest {

    private val eps = 1e-9

    private fun pose(
        x: Double = 0.0,
        y: Double = 0.0,
        z: Double = 0.0,
        yaw: Double = 0.0,
        pitch: Double = 0.0,
        roll: Double = 0.0,
    ): OpenTrackHeadPose = OpenTrackHeadPose(x, y, z, yaw, pitch, roll)

    private fun newTracker(
        profile: SimTrackProfile = SimTrackProfile.RAW_1_TO_1,
        host: String = "127.0.0.1",
        port: Int = 4242,
        smoothing: AccelaSmoothingConfig? = null,
    ): OpenTrackHeadTracker = OpenTrackHeadTracker(
        initialProfile = profile,
        targetHost = host,
        targetPort = port,
        smoothingConfig = smoothing,
    )

    private fun processAndDecode(
        tracker: OpenTrackHeadTracker,
        pose: OpenTrackHeadPose,
        timestampNs: Long = 1_000_000_000L,
    ): OpenTrackHeadPose {
        val out = ByteArray(OpenTrackPacketCodec.PACKET_SIZE_BYTES)
        assertTrue(tracker.processHeadPose(pose, timestampNs, out))
        val decoded = OpenTrackPacketCodec.decode(out)
        assertNotNull(decoded)
        return decoded!!
    }

    private fun assertPoseEquals(
        expected: OpenTrackHeadPose,
        actual: OpenTrackHeadPose,
        delta: Double = 1e-9,
    ) {
        assertEquals("xCm", expected.xCm, actual.xCm, delta)
        assertEquals("yCm", expected.yCm, actual.yCm, delta)
        assertEquals("zCm", expected.zCm, actual.zCm, delta)
        assertEquals("yawDeg", expected.yawDeg, actual.yawDeg, delta)
        assertEquals("pitchDeg", expected.pitchDeg, actual.pitchDeg, delta)
        assertEquals("rollDeg", expected.rollDeg, actual.rollDeg, delta)
    }

    private inline fun assertIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    // ------------------------------------------------------------------
    // Packet codec: exact 48-byte little-endian IEEE 754 wire format
    // ------------------------------------------------------------------

    @Test
    fun packetSizeIs48BytesAndDefaultPortIs4242() {
        assertEquals(48, OpenTrackPacketCodec.PACKET_SIZE_BYTES)
        assertEquals(48, OpenTrackHeadTracker.PACKET_SIZE_BYTES)
        assertEquals(4242, OpenTrackPacketCodec.DEFAULT_PORT)
        assertEquals(4242, OpenTrackHeadTracker.DEFAULT_TARGET_PORT)
        assertEquals(6, OpenTrackPacketCodec.AXIS_COUNT)
    }

    @Test
    fun encodeZeroPoseProducesExactly48ZeroBytes() {
        val out = ByteArray(48) { 0x7F }
        assertTrue(OpenTrackPacketCodec.encode(OpenTrackHeadPose.ZERO, out))
        assertArrayEquals(ByteArray(48), out)
    }

    @Test
    fun encodeWritesLittleEndianIeee754DoublesByteForByte() {
        val out = ByteArray(48)
        val pose = pose(
            x = 0.1, y = 1.0, z = -1.0,
            yaw = 25.0, pitch = -10.5, roll = 180.0,
        )
        assertTrue(OpenTrackPacketCodec.encode(pose, out))

        // 0.1 = 0x3FB999999999999A little-endian
        val expected01 = byteArrayOf(
            0x9A.toByte(), 0x99.toByte(), 0x99.toByte(), 0x99.toByte(),
            0x99.toByte(), 0x99.toByte(), 0xB9.toByte(), 0x3F,
        )
        assertArrayEquals(expected01, out.copyOfRange(0, 8))

        // 1.0 = 0x3FF0000000000000 little-endian
        val expected1 = byteArrayOf(
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xF0.toByte(), 0x3F,
        )
        assertArrayEquals(expected1, out.copyOfRange(8, 16))

        // -1.0 = 0xBFF0000000000000 little-endian
        val expectedNeg1 = byteArrayOf(
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xF0.toByte(), 0xBF.toByte(),
        )
        assertArrayEquals(expectedNeg1, out.copyOfRange(16, 24))

        // 25.0 = 0x4039000000000000 little-endian
        val expected25 = byteArrayOf(
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x39, 0x40,
        )
        assertArrayEquals(expected25, out.copyOfRange(24, 32))

        // 180.0 = 0x4066800000000000 little-endian
        val expected180 = byteArrayOf(
            0x00, 0x00, 0x00, 0x00, 0x00, 0x80.toByte(), 0x66, 0x40,
        )
        assertArrayEquals(expected180, out.copyOfRange(40, 48))
    }

    @Test
    fun encodeIsLittleEndianNotBigEndianForEachAxis() {
        val out = ByteArray(48)
        val value = 1.0
        assertTrue(OpenTrackPacketCodec.encode(pose(x = value), out))
        // Most significant byte of 1.0 is 0x3F and must be last in its 8-byte word.
        assertEquals(0x3F.toByte(), out[7])
        assertEquals(0x00.toByte(), out[0])
        // Big-endian would put 0x3F first; ensure the whole packet is not big-endian.
        assertFalse(out[0] == 0x3F.toByte())
    }

    @Test
    fun encodeRoundTripsAllSixAxesBitExactly() {
        val out = ByteArray(48)
        val source = pose(
            x = 1.25, y = -3.5, z = 9.0,
            yaw = -25.5, pitch = 12.75, roll = 3.125,
        )
        assertTrue(OpenTrackPacketCodec.encode(source, out))
        val decoded = OpenTrackPacketCodec.decode(out)
        assertNotNull(decoded)
        assertEquals(source, decoded)
    }

    @Test
    fun encodeDecodePreservesNonBinaryFractionBitsExactly() {
        val out = ByteArray(48)
        val source = pose(0.1, 0.2, 0.3, 0.4, 0.5, 0.6)
        assertTrue(OpenTrackPacketCodec.encode(source, out))
        val decoded = OpenTrackPacketCodec.decode(out)!!
        assertEquals(source.xCm.toRawBits(), decoded.xCm.toRawBits())
        assertEquals(source.yCm.toRawBits(), decoded.yCm.toRawBits())
        assertEquals(source.zCm.toRawBits(), decoded.zCm.toRawBits())
        assertEquals(source.yawDeg.toRawBits(), decoded.yawDeg.toRawBits())
        assertEquals(source.pitchDeg.toRawBits(), decoded.pitchDeg.toRawBits())
        assertEquals(source.rollDeg.toRawBits(), decoded.rollDeg.toRawBits())
    }

    @Test
    fun encodeAtOffsetWritesOnlyThe48ByteSlice() {
        val out = ByteArray(60) { 0x5A }
        val source = pose(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
        assertTrue(OpenTrackPacketCodec.encode(source, out, offset = 5))
        for (i in 0 until 5) assertEquals(0x5A.toByte(), out[i])
        for (i in 53 until 60) assertEquals(0x5A.toByte(), out[i])
        val decoded = OpenTrackPacketCodec.decode(out, offset = 5)
        assertEquals(source, decoded)
    }

    @Test
    fun encodeRejectsUndersizedBufferAndLeavesItUntouched() {
        val out = ByteArray(47) { 0x33 }
        assertFalse(OpenTrackPacketCodec.encode(OpenTrackHeadPose.ZERO, out))
        assertArrayEquals(ByteArray(47) { 0x33 }, out)

        val offsetOut = ByteArray(50) { 0x44 }
        assertFalse(OpenTrackPacketCodec.encode(OpenTrackHeadPose.ZERO, offsetOut, offset = 3))
        assertArrayEquals(ByteArray(50) { 0x44 }, offsetOut)
        assertFalse(OpenTrackPacketCodec.encode(OpenTrackHeadPose.ZERO, offsetOut, offset = -1))
    }

    @Test
    fun encodeRejectsNonFinitePoseWithoutTouchingBuffer() {
        val out = ByteArray(48) { 0x77 }
        val sentinel = out.copyOf()
        assertFalse(OpenTrackPacketCodec.encode(pose(yaw = Double.NaN), out))
        assertArrayEquals(sentinel, out)
        assertFalse(OpenTrackPacketCodec.encode(pose(x = Double.POSITIVE_INFINITY), out))
        assertArrayEquals(sentinel, out)
        assertFalse(OpenTrackPacketCodec.encode(pose(roll = Double.NEGATIVE_INFINITY), out))
        assertArrayEquals(sentinel, out)
    }

    @Test
    fun encodeAxesMatchesEncodePose() {
        val axes = doubleArrayOf(1.5, -2.5, 3.5, -4.5, 5.5, -6.5)
        val fromAxes = ByteArray(48)
        val fromPose = ByteArray(48)
        assertTrue(OpenTrackPacketCodec.encodeAxes(axes, fromAxes))
        assertTrue(
            OpenTrackPacketCodec.encode(
                OpenTrackHeadPose(1.5, -2.5, 3.5, -4.5, 5.5, -6.5),
                fromPose,
            )
        )
        assertArrayEquals(fromPose, fromAxes)
    }

    @Test
    fun encodeAxesRejectsShortArraysNonFiniteAndUndersizedBuffer() {
        val out = ByteArray(48) { 0x21 }
        val sentinel = out.copyOf()
        assertFalse(OpenTrackPacketCodec.encodeAxes(DoubleArray(5), out))
        assertArrayEquals(sentinel, out)
        val bad = doubleArrayOf(0.0, 0.0, 0.0, Double.NaN, 0.0, 0.0)
        assertFalse(OpenTrackPacketCodec.encodeAxes(bad, out))
        assertArrayEquals(sentinel, out)
        assertFalse(OpenTrackPacketCodec.encodeAxes(DoubleArray(6), ByteArray(47)))
    }

    @Test
    fun decodeShortBufferReturnsNull() {
        assertNull(OpenTrackPacketCodec.decode(ByteArray(0)))
        assertNull(OpenTrackPacketCodec.decode(ByteArray(47)))
        assertNull(OpenTrackPacketCodec.decode(ByteArray(50), offset = 3))
        assertNull(OpenTrackPacketCodec.decode(ByteArray(48), offset = -1))
    }

    @Test
    fun decodeIntoReusesPreallocatedDoubleArray() {
        val out = ByteArray(48)
        val source = pose(-1.5, 2.5, -3.5, 4.5, -5.5, 6.5)
        assertTrue(OpenTrackPacketCodec.encode(source, out))
        val axes = DoubleArray(6)
        val identity = axes
        assertTrue(OpenTrackPacketCodec.decodeInto(out, axes))
        assertTrue(identity === axes)
        assertEquals(-1.5, axes[0], 0.0)
        assertEquals(2.5, axes[1], 0.0)
        assertEquals(-3.5, axes[2], 0.0)
        assertEquals(4.5, axes[3], 0.0)
        assertEquals(-5.5, axes[4], 0.0)
        assertEquals(6.5, axes[5], 0.0)
        assertFalse(OpenTrackPacketCodec.decodeInto(out, DoubleArray(5)))
        assertFalse(OpenTrackPacketCodec.decodeInto(ByteArray(47), axes))
    }

    @Test
    fun encodeReusesSamePreallocatedBufferAcrossFrames() {
        val tracker = newTracker()
        val buffer = ByteArray(48)
        val identity = buffer
        assertTrue(tracker.processHeadPose(pose(yaw = 10.0), 1_000_000_000L, buffer))
        assertEquals(10.0, OpenTrackPacketCodec.readDoubleLittleEndian(buffer, 24), eps)
        assertTrue(tracker.processHeadPose(pose(yaw = 20.0), 1_016_666_667L, buffer))
        assertTrue(identity === buffer)
        assertEquals(20.0, OpenTrackPacketCodec.readDoubleLittleEndian(buffer, 24), eps)
        assertEquals(48, buffer.size)
    }

    @Test
    fun lowLevelDoubleLittleEndianHelpersMatchReference() {
        val buffer = ByteArray(8)
        OpenTrackPacketCodec.writeDoubleLittleEndian(-123.456, buffer, 0)
        assertEquals((-123.456).toRawBits(), java.lang.Double.doubleToRawLongBits(
            OpenTrackPacketCodec.readDoubleLittleEndian(buffer, 0)
        ))
    }

    @Test
    fun headPoseIsFiniteChecksAllAxes() {
        assertTrue(OpenTrackHeadPose.ZERO.isFinite())
        assertTrue(pose(1.0, 2.0, 3.0, 4.0, 5.0, 6.0).isFinite())
        assertFalse(pose(x = Double.NaN).isFinite())
        assertFalse(pose(y = Double.POSITIVE_INFINITY).isFinite())
        assertFalse(pose(z = Double.NEGATIVE_INFINITY).isFinite())
        assertFalse(pose(yaw = Double.NaN).isFinite())
        assertFalse(pose(pitch = Double.NaN).isFinite())
        assertFalse(pose(roll = Double.NaN).isFinite())
    }

    @Test
    fun headPoseTranslatedShiftsOnlyTranslations() {
        val base = pose(1.0, 2.0, 3.0, 10.0, 20.0, 30.0)
        val moved = base.translated(0.5, -1.0, 2.0)
        assertEquals(1.5, moved.xCm, 0.0)
        assertEquals(1.0, moved.yCm, 0.0)
        assertEquals(5.0, moved.zCm, 0.0)
        assertEquals(10.0, moved.yawDeg, 0.0)
        assertEquals(20.0, moved.pitchDeg, 0.0)
        assertEquals(30.0, moved.rollDeg, 0.0)
    }

    // ------------------------------------------------------------------
    // AxisResponseCurve
    // ------------------------------------------------------------------

    @Test
    fun defaultCurveIsIdentityUpToClamp() {
        val curve = AxisResponseCurve()
        assertEquals(0.0, curve.map(0.0), 0.0)
        assertEquals(25.0, curve.map(25.0), eps)
        assertEquals(-45.0, curve.map(-45.0), eps)
        assertEquals(100.0, curve.map(100.0), eps)
        assertEquals(180.0, curve.map(250.0), eps)
        assertEquals(-180.0, curve.map(-250.0), eps)
    }

    @Test
    fun deadzoneSuppressesSmallInputAndStartsMappingAtZero() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 2.0,
            positivePoints = listOf(ResponseCurvePoint(12.0, 20.0)),
            outputClampDeg = 90.0,
        )
        assertEquals(0.0, curve.map(0.0), 0.0)
        assertEquals(0.0, curve.map(1.0), 0.0)
        assertEquals(0.0, curve.map(2.0), 0.0)
        assertEquals(0.0, curve.map(-2.0), 0.0)
        assertEquals(10.0, curve.map(7.0), eps)
        assertEquals(-10.0, curve.map(-7.0), eps)
        assertEquals(20.0, curve.map(12.0), eps)
    }

    @Test
    fun piecewiseLinearInterpolatesBetweenPositivePoints() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 20.0),
                ResponseCurvePoint(20.0, 60.0),
                ResponseCurvePoint(40.0, 120.0),
            ),
            outputClampDeg = 180.0,
        )
        assertEquals(10.0, curve.map(5.0), eps)
        assertEquals(40.0, curve.map(15.0), eps)
        assertEquals(90.0, curve.map(30.0), eps)
        assertEquals(-40.0, curve.map(-15.0), eps)
    }

    @Test
    fun asymmetricNegativeCurveUsesItsOwnPoints() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(ResponseCurvePoint(10.0, 20.0)),
            negativePoints = listOf(ResponseCurvePoint(10.0, 40.0)),
            outputClampDeg = 200.0,
        )
        assertEquals(20.0, curve.map(10.0), eps)
        assertEquals(10.0, curve.map(5.0), eps)
        assertEquals(-40.0, curve.map(-10.0), eps)
        assertEquals(-20.0, curve.map(-5.0), eps)
    }

    @Test
    fun negativeFallsBackToMirroredPositiveWhenNegativePointsEmpty() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 1.0,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 25.0),
                ResponseCurvePoint(20.0, 70.0),
            ),
            outputClampDeg = 140.0,
        )
        assertEquals(curve.map(15.0), -curve.map(-15.0), 0.0)
        assertEquals(curve.map(20.0), -curve.map(-20.0), 0.0)
    }

    @Test
    fun outputClampSaturatesHighInput() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 20.0),
                ResponseCurvePoint(20.0, 100.0),
            ),
            outputClampDeg = 60.0,
        )
        assertEquals(60.0, curve.map(20.0), eps)
        assertEquals(60.0, curve.map(80.0), eps)
        assertEquals(-60.0, curve.map(-80.0), eps)
    }

    @Test
    fun invertFlipsSignAndKeepsClamp() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(ResponseCurvePoint(10.0, 20.0)),
            outputClampDeg = 50.0,
            invert = true,
        )
        assertEquals(-20.0, curve.map(10.0), eps)
        assertEquals(-10.0, curve.map(5.0), eps)
        assertEquals(20.0, curve.map(-10.0), eps)
        assertEquals(-50.0, curve.map(100.0), eps)
        assertEquals(50.0, curve.map(-100.0), eps)
    }

    @Test
    fun curveExtrapolatesLastSegmentThenSaturatesAtClamp() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(ResponseCurvePoint(10.0, 20.0)),
            outputClampDeg = 100.0,
        )
        assertEquals(20.0, curve.map(10.0), eps)
        assertEquals(40.0, curve.map(20.0), eps)
        assertEquals(80.0, curve.map(40.0), eps)
        assertEquals(100.0, curve.map(60.0), eps)
        assertEquals(100.0, curve.map(500.0), eps)
    }

    @Test
    fun hermiteCurveMatchesNodesAndDiffersFromLinearMidpoint() {
        val points = listOf(
            ResponseCurvePoint(10.0, 10.0),
            ResponseCurvePoint(20.0, 40.0),
            ResponseCurvePoint(30.0, 90.0),
        )
        val linear = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = points,
            outputClampDeg = 180.0,
            hermite = false,
        )
        val hermite = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = points,
            outputClampDeg = 180.0,
            hermite = true,
        )
        assertEquals(25.0, linear.map(15.0), eps)
        // Monotone Hermite tangent smoothing gives 22.1875 at the midpoint.
        assertEquals(22.1875, hermite.map(15.0), 1e-9)
        assertEquals(10.0, hermite.map(10.0), eps)
        assertEquals(40.0, hermite.map(20.0), eps)
        assertEquals(90.0, hermite.map(30.0), eps)
        assertEquals(0.0, hermite.map(0.0), 0.0)
    }

    @Test
    fun hermiteCurveIsMonotonicAcrossInterval() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 10.0),
                ResponseCurvePoint(25.0, 80.0),
                ResponseCurvePoint(40.0, 100.0),
            ),
            outputClampDeg = 180.0,
            hermite = true,
        )
        var previous = curve.map(0.0)
        var x = 0.5
        while (x <= 45.0) {
            val current = curve.map(x)
            assertTrue("Curve must be non-decreasing at $x", current >= previous - 1e-9)
            previous = current
            x += 0.5
        }
    }

    @Test
    fun curveNonFiniteInputReturnsZero() {
        val curve = AxisResponseCurve(
            positivePoints = listOf(ResponseCurvePoint(10.0, 20.0)),
        )
        assertEquals(0.0, curve.map(Double.NaN), 0.0)
        assertEquals(0.0, curve.map(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, curve.map(Double.NEGATIVE_INFINITY), 0.0)
    }

    @Test
    fun curveRejectsInvalidConfiguration() {
        assertIllegalArgument { AxisResponseCurve(deadzoneDeg = -0.1) }
        assertIllegalArgument { AxisResponseCurve(deadzoneDeg = Double.NaN) }
        assertIllegalArgument { AxisResponseCurve(outputClampDeg = 0.0) }
        assertIllegalArgument { AxisResponseCurve(outputClampDeg = -10.0) }
        assertIllegalArgument { AxisResponseCurve(outputClampDeg = Double.POSITIVE_INFINITY) }
    }

    @Test
    fun curveIgnoresPointsInsideDeadzoneAndHandlesDuplicateInputs() {
        val curve = AxisResponseCurve(
            deadzoneDeg = 5.0,
            positivePoints = listOf(
                ResponseCurvePoint(3.0, 100.0),
                ResponseCurvePoint(15.0, 30.0),
                ResponseCurvePoint(15.0, 60.0),
                ResponseCurvePoint(25.0, 120.0),
            ),
            outputClampDeg = 180.0,
        )
        assertEquals(0.0, curve.map(5.0), 0.0)
        assertEquals(60.0, curve.map(15.0), eps)
        assertEquals(30.0, curve.map(10.0), eps)
        assertEquals(120.0, curve.map(25.0), eps)
    }

    // ------------------------------------------------------------------
    // Neck pivot model
    // ------------------------------------------------------------------

    @Test
    fun neckModelDefaultEyeOffsetIsAnatomicallyInRange() {
        val model = NeckPivotModel()
        assertTrue(model.enabled)
        assertTrue(model.eyeForwardCm >= 8.0 && model.eyeForwardCm <= 10.0)
        assertEquals(9.0, model.eyeForwardCm, 0.0)
    }

    @Test
    fun neckCompensationIsZeroAtNeutralPose() {
        val model = NeckPivotModel(eyeForwardCm = 9.0, eyeUpCm = 2.0)
        val out = DoubleArray(6)
        model.compensateComponents(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, out)
        for (i in 0 until 6) assertEquals(0.0, out[i], eps)
    }

    @Test
    fun neckCompensationCancelsEyeArcAtYaw90() {
        val model = NeckPivotModel(eyeForwardCm = 9.0)
        val out = DoubleArray(6)
        // At +90 deg yaw the eye orbits from (0,0,9) to (9,0,0): delta = (9,0,-9).
        model.compensateComponents(9.0, 0.0, -9.0, 90.0, 0.0, 0.0, out)
        assertEquals(0.0, out[0], eps)
        assertEquals(0.0, out[1], eps)
        assertEquals(0.0, out[2], eps)
        assertEquals(90.0, out[3], 0.0)
    }

    @Test
    fun neckCompensationAppliesInverseArcOnlyToTranslation() {
        val model = NeckPivotModel(eyeForwardCm = 9.0)
        val out = DoubleArray(6)
        model.compensateComponents(1.0, 2.0, 3.0, 90.0, 0.0, 0.0, out)
        assertEquals(1.0 - 9.0, out[0], eps)
        assertEquals(2.0, out[1], eps)
        assertEquals(3.0 + 9.0, out[2], eps)
        assertEquals(90.0, out[3], 0.0)
        assertEquals(0.0, out[4], 0.0)
        assertEquals(0.0, out[5], 0.0)
    }

    @Test
    fun neckCompensationUsesEyeUpOffsetForPitchAndRoll() {
        val model = NeckPivotModel(eyeForwardCm = 9.0, eyeUpCm = 5.0)
        // Pitch +90: o=(0,5,9) -> (0,9,-5), delta=(0,4,-14).
        val pitchOut = DoubleArray(6)
        model.compensateComponents(0.0, 4.0, -14.0, 0.0, 90.0, 0.0, pitchOut)
        assertEquals(0.0, pitchOut[0], eps)
        assertEquals(0.0, pitchOut[1], eps)
        assertEquals(0.0, pitchOut[2], eps)

        // Roll +90: o=(0,5,9) -> (-5,0,9), delta=(-5,-5,0).
        val rollOut = DoubleArray(6)
        model.compensateComponents(-5.0, -5.0, 0.0, 0.0, 0.0, 90.0, rollOut)
        assertEquals(0.0, rollOut[0], eps)
        assertEquals(0.0, rollOut[1], eps)
        assertEquals(0.0, rollOut[2], eps)
    }

    @Test
    fun disabledNeckModelLeavesPoseUnchanged() {
        val model = NeckPivotModel(eyeForwardCm = 9.0, enabled = false)
        val input = pose(1.0, 2.0, 3.0, 45.0, -10.0, 5.0)
        assertEquals(input, model.compensate(input))
        val out = DoubleArray(6)
        model.compensateComponents(1.0, 2.0, 3.0, 45.0, -10.0, 5.0, out)
        assertEquals(1.0, out[0], 0.0)
        assertEquals(2.0, out[1], 0.0)
        assertEquals(3.0, out[2], 0.0)
        assertEquals(45.0, out[3], 0.0)
        assertEquals(-10.0, out[4], 0.0)
        assertEquals(5.0, out[5], 0.0)
    }

    // ------------------------------------------------------------------
    // Accela velocity-adaptive smoothing
    // ------------------------------------------------------------------

    @Test
    fun disabledSmootherPassesTargetThroughExactly() {
        val smoother = HeadSmoother(AccelaSmoothingConfig.DISABLED)
        val out = DoubleArray(6)
        val target = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
        smoother.processInto(target, 1.0 / 90.0, out)
        assertArrayEquals(target, out, 0.0)
        assertTrue(smoother.isInitialized)
    }

    @Test
    fun smootherFirstFrameSnapsToTarget() {
        val smoother = HeadSmoother(
            AccelaSmoothingConfig(
                enabled = true,
                baseCutoffHz = 3.0,
                maxCutoffHz = 20.0,
                velocityGainHzPerUnit = 0.1,
            )
        )
        val out = DoubleArray(6)
        val target = doubleArrayOf(5.0, -2.0, 1.0, 30.0, -15.0, 8.0)
        smoother.processInto(target, 1.0 / 90.0, out)
        assertArrayEquals(target, out, 1e-12)
    }

    @Test
    fun accelaSmoothingFiltersSlowMovementMoreThanFastMovement() {
        val config = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 4.0,
            maxCutoffHz = 40.0,
            velocityGainHzPerUnit = 0.5,
        )
        val zero = DoubleArray(6)
        val slow = DoubleArray(6).apply { this[3] = 0.05 }
        val fast = DoubleArray(6).apply { this[3] = 10.0 }
        val out = DoubleArray(6)
        val dt = 1.0 / 60.0

        val slowSmoother = HeadSmoother(config)
        slowSmoother.processInto(zero, 0.0, out)
        slowSmoother.processInto(slow, dt, out)
        val slowFraction = out[3] / slow[3]

        val fastSmoother = HeadSmoother(config)
        fastSmoother.processInto(zero, 0.0, out)
        fastSmoother.processInto(fast, dt, out)
        val fastFraction = out[3] / fast[3]

        assertTrue("Slow movement should be filtered", slowFraction < 0.7)
        assertTrue("Fast movement should track nearly 1:1", fastFraction > 0.9)
        assertTrue("Accela must be velocity-adaptive", fastFraction > slowFraction + 0.2)
    }

    @Test
    fun constantTargetConvergesMonotonicallyWithoutOvershoot() {
        val smoother = HeadSmoother(
            AccelaSmoothingConfig(
                enabled = true,
                baseCutoffHz = 10.0,
                maxCutoffHz = 10.0,
                velocityGainHzPerUnit = 0.0,
            )
        )
        val zero = DoubleArray(6)
        val target = DoubleArray(6).apply { this[0] = 4.0 }
        val out = DoubleArray(6)
        smoother.processInto(zero, 0.0, out)
        var previous = out[0]
        repeat(60) {
            smoother.processInto(target, 1.0 / 60.0, out)
            assertTrue(out[0] >= previous - 1e-12)
            assertTrue(out[0] <= target[0] + 1e-12)
            previous = out[0]
        }
        assertEquals(4.0, out[0], 0.02)
    }

    @Test
    fun nonPositiveOrNonFiniteDtHoldsCurrentValue() {
        val smoother = HeadSmoother(
            AccelaSmoothingConfig(
                enabled = true,
                baseCutoffHz = 5.0,
                maxCutoffHz = 30.0,
                velocityGainHzPerUnit = 0.3,
            )
        )
        val out = DoubleArray(6)
        smoother.processInto(DoubleArray(6), 0.0, out)
        val target = DoubleArray(6).apply { this[3] = 10.0 }
        smoother.processInto(target, 1.0 / 60.0, out)
        val held = out[3]
        assertTrue(held > 0.0 && held < 10.0)

        val next = DoubleArray(6).apply { this[3] = 25.0 }
        smoother.processInto(next, 0.0, out)
        assertEquals(held, out[3], 0.0)
        smoother.processInto(next, -0.5, out)
        assertEquals(held, out[3], 0.0)
        smoother.processInto(next, Double.NaN, out)
        assertEquals(held, out[3], 0.0)

        smoother.processInto(next, 1.0 / 60.0, out)
        assertTrue(out[3] > held)
    }

    @Test
    fun smootherResetMakesNextFrameSnapAndCurrentIntoZeroesWhenUninitialized() {
        val smoother = HeadSmoother(
            AccelaSmoothingConfig(
                enabled = true,
                baseCutoffHz = 3.0,
                maxCutoffHz = 30.0,
                velocityGainHzPerUnit = 0.2,
            )
        )
        val out = DoubleArray(6)
        smoother.currentInto(out)
        for (i in 0 until 6) assertEquals(0.0, out[i], 0.0)
        assertFalse(smoother.isInitialized)

        smoother.processInto(DoubleArray(6), 0.0, out)
        smoother.processInto(DoubleArray(6).apply { this[3] = 8.0 }, 1.0 / 60.0, out)
        val partial = out[3]
        assertTrue(partial > 0.0 && partial < 8.0)
        smoother.currentInto(out)
        assertEquals(partial, out[3], 0.0)

        smoother.reset()
        assertFalse(smoother.isInitialized)
        val jump = DoubleArray(6).apply { this[3] = 40.0 }
        smoother.processInto(jump, 1.0 / 60.0, out)
        assertEquals(40.0, out[3], 0.0)
    }

    @Test
    fun smootherPoseOverloadMatchesArrayOverloadAndPreallocScratch() {
        val config = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 6.0,
            maxCutoffHz = 36.0,
            velocityGainHzPerUnit = 0.4,
        )
        val arraySmoother = HeadSmoother(config)
        val poseSmoother = HeadSmoother(config)
        val outArray = DoubleArray(6)
        val outPose = DoubleArray(6)
        val targetPose = pose(1.0, 2.0, 3.0, 25.0, -5.0, 4.0)

        arraySmoother.processInto(DoubleArray(6), 0.0, outArray)
        poseSmoother.processInto(DoubleArray(6), 0.0, outPose)
        arraySmoother.processInto(
            doubleArrayOf(1.0, 2.0, 3.0, 25.0, -5.0, 4.0),
            1.0 / 90.0,
            outArray,
        )
        poseSmoother.processInto(targetPose, 1.0 / 90.0, outPose)
        assertArrayEquals(outArray, outPose, 1e-12)

        val convenience = HeadSmoother(config).let { fresh ->
            fresh.process(OpenTrackHeadPose.ZERO, 0.0)
            fresh.process(targetPose, 1.0 / 90.0)
        }
        assertEquals(outPose[0], convenience.xCm, 1e-12)
        assertEquals(outPose[2], convenience.zCm, 1e-12)
        assertEquals(outPose[3], convenience.yawDeg, 1e-12)
        assertEquals(outPose[4], convenience.pitchDeg, 1e-12)
    }

    @Test
    fun smoothingConfigRejectsInvalidValues() {
        assertIllegalArgument {
            AccelaSmoothingConfig(baseCutoffHz = -1.0, maxCutoffHz = 10.0)
        }
        assertIllegalArgument {
            AccelaSmoothingConfig(baseCutoffHz = 10.0, maxCutoffHz = 5.0)
        }
        assertIllegalArgument {
            AccelaSmoothingConfig(baseCutoffHz = 4.0, maxCutoffHz = 40.0, velocityGainHzPerUnit = -0.1)
        }
        assertIllegalArgument {
            AccelaSmoothingConfig(baseCutoffHz = Double.NaN, maxCutoffHz = 10.0)
        }
    }

    // ------------------------------------------------------------------
    // SimTrackProfile presets
    // ------------------------------------------------------------------

    @Test
    fun allFiveSimPresetsExistWithNamesAndClampedCurves() {
        val profiles = SimTrackProfile.entries
        assertEquals(5, profiles.size)
        assertTrue(profiles.any { it == SimTrackProfile.FLIGHT_COMBAT_DCS })
        assertTrue(profiles.any { it == SimTrackProfile.CIVIL_FLIGHT_MSFS })
        assertTrue(profiles.any { it == SimTrackProfile.SIM_RACING_APEX })
        assertTrue(profiles.any { it == SimTrackProfile.SPACE_SIM_ELITE })
        assertTrue(profiles.any { it == SimTrackProfile.RAW_1_TO_1 })
        for (profile in profiles) {
            assertTrue(profile.displayName.isNotBlank())
            assertTrue(profile.neckPivot.eyeForwardCm >= 0.0)
            val yaw = profile.yawCurve.map(80.0)
            assertTrue(yaw <= profile.yawCurve.outputClampDeg + 1e-9)
            assertTrue(yaw >= -profile.yawCurve.outputClampDeg - 1e-9)
        }
    }

    @Test
    fun flightDcsPresetAmplifiesYawFourPointFiveTimesAt25Degrees() {
        val curve = SimTrackProfile.FLIGHT_COMBAT_DCS.yawCurve
        assertEquals(112.5, curve.map(25.0), 1e-9)
        assertEquals(-112.5, curve.map(-25.0), 1e-9)
        assertTrue(SimTrackProfile.FLIGHT_COMBAT_DCS.lateralTranslationGain == 1.0)
        assertTrue(SimTrackProfile.FLIGHT_COMBAT_DCS.verticalTranslationGain == 1.0)
        assertTrue(SimTrackProfile.FLIGHT_COMBAT_DCS.longitudinalTranslationGain == 1.0)
    }

    @Test
    fun civilFlightPresetUsesSmoothThreeTimesYawAt25Degrees() {
        val curve = SimTrackProfile.CIVIL_FLIGHT_MSFS.yawCurve
        assertEquals(75.0, curve.map(25.0), 1e-9)
        assertEquals(-75.0, curve.map(-25.0), 1e-9)
    }

    @Test
    fun civilFlightPresetAmplifiesInstrumentLookDownMoreThanLookUp() {
        val pitch = SimTrackProfile.CIVIL_FLIGHT_MSFS.pitchCurve
        val lookUp = pitch.map(12.0)
        val lookDown = pitch.map(-12.0)
        assertTrue(lookUp > 0.0)
        assertTrue(lookDown < 0.0)
        assertTrue("Look-down gain should be higher", kotlin.math.abs(lookDown) > lookUp * 1.5)
        assertEquals(-32.0, pitch.map(-12.0), 1e-9)
    }

    @Test
    fun racingPresetAddsSlightRollCouplingToApexFromYaw() {
        val profile = SimTrackProfile.SIM_RACING_APEX
        assertEquals(0.10, profile.rollCouplingPerYawDeg, 0.0)
        val yawOutput = profile.yawCurve.map(25.0)
        assertTrue(yawOutput > 50.0)
        assertEquals(yawOutput * 0.10, profile.rollCurve.map(0.0) + yawOutput * profile.rollCouplingPerYawDeg, eps)
    }

    @Test
    fun racingPresetDampsPitchAndLongitudinalTranslationComparedToFlight() {
        val racing = SimTrackProfile.SIM_RACING_APEX
        val flight = SimTrackProfile.FLIGHT_COMBAT_DCS
        assertTrue(racing.pitchCurve.map(20.0) < flight.pitchCurve.map(20.0) / 2.0)
        assertTrue(racing.longitudinalTranslationGain < flight.longitudinalTranslationGain / 2.0)
        assertTrue(racing.verticalTranslationGain < 0.5)
    }

    @Test
    fun spaceSimPresetHasWideVerticalPitchForOverheadCanopy() {
        val pitch = SimTrackProfile.SPACE_SIM_ELITE.pitchCurve
        assertEquals(128.0, pitch.map(40.0), 1e-9)
        assertTrue(pitch.map(45.0) > 120.0)
        assertTrue(pitch.map(55.0) > 150.0)
        assertEquals(-105.0, pitch.map(-40.0), 1e-9)
        assertTrue(SimTrackProfile.SPACE_SIM_ELITE.yawCurve.map(25.0) > 80.0)
    }

    @Test
    fun rawPresetMapsOneToOneWithoutSmoothingOrNeckCompensation() {
        val raw = SimTrackProfile.RAW_1_TO_1
        assertEquals(25.0, raw.yawCurve.map(25.0), eps)
        assertEquals(-40.0, raw.pitchCurve.map(-40.0), eps)
        assertEquals(12.5, raw.rollCurve.map(12.5), eps)
        assertFalse(raw.smoothing.enabled)
        assertFalse(raw.neckPivot.enabled)
        assertEquals(0.0, raw.rollCouplingPerYawDeg, 0.0)
    }

    // ------------------------------------------------------------------
    // Head tracker hot path, state, tare, pause, targets
    // ------------------------------------------------------------------

    @Test
    fun trackerInitialStateReflectsConfiguration() {
        val tracker = newTracker(
            profile = SimTrackProfile.FLIGHT_COMBAT_DCS,
            host = "192.168.1.40",
            port = 4243,
        )
        val state = tracker.state.value
        assertEquals(SimTrackProfile.FLIGHT_COMBAT_DCS, state.profile)
        assertEquals("192.168.1.40", state.targetHost)
        assertEquals(4243, state.targetPort)
        assertFalse(state.paused)
        assertFalse(state.hasTare)
        assertEquals(0L, state.packetsEmitted)
        assertEquals(0L, state.packetsRejected)
        assertNull(state.lastOutputPose)
        assertEquals(SimTrackProfile.FLIGHT_COMBAT_DCS.smoothing, state.smoothing)
    }

    @Test
    fun trackerRawProfileEncodesPoseOneToOneAndUpdatesState() {
        val tracker = newTracker()
        val out = ByteArray(48)
        val input = pose(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
        assertTrue(tracker.processHeadPose(input, 123_000_000L, out))
        val decoded = OpenTrackPacketCodec.decode(out)
        assertPoseEquals(input, decoded!!)
        assertEquals(1L, tracker.packetsEmitted)
        assertEquals(0L, tracker.packetsRejected)
        val state = tracker.state.value
        assertEquals(1L, state.packetsEmitted)
        assertEquals(123_000_000L, state.lastTimestampNs)
        assertPoseEquals(input, tracker.state.value.lastOutputPose!!)
    }

    @Test
    fun trackerProcessRejectsUndersizedBufferAndCountsRejected() {
        val tracker = newTracker()
        val out = ByteArray(47) { 0x11 }
        assertFalse(tracker.processHeadPose(pose(yaw = 10.0), 1L, out))
        assertArrayEquals(ByteArray(47) { 0x11 }, out)
        assertEquals(0L, tracker.packetsEmitted)
        assertEquals(1L, tracker.packetsRejected)
        assertEquals(1L, tracker.state.value.packetsRejected)
    }

    @Test
    fun trackerProcessRejectsNonFinitePoseWithoutTouchingBuffer() {
        val tracker = newTracker()
        val out = ByteArray(48) { 0x22 }
        val sentinel = out.copyOf()
        assertFalse(tracker.processHeadPose(pose(yaw = Double.NaN), 1L, out))
        assertArrayEquals(sentinel, out)
        assertEquals(0L, tracker.packetsEmitted)
        assertEquals(1L, tracker.packetsRejected)
        assertNull(tracker.state.value.lastOutputPose)
    }

    @Test
    fun trackerDcsProfileProducesAmplifiedYawPacket() {
        val tracker = newTracker(SimTrackProfile.FLIGHT_COMBAT_DCS)
        val decoded = processAndDecode(tracker, pose(yaw = 25.0))
        assertEquals(112.5, decoded.yawDeg, eps)
        assertTrue(tracker.state.value.lastOutputPose!!.yawDeg > 100.0)
    }

    @Test
    fun trackerMsfsProfileUsesInstrumentLookDownCurveAndYawGain() {
        val tracker = newTracker(SimTrackProfile.CIVIL_FLIGHT_MSFS)
        val down = processAndDecode(tracker, pose(yaw = 25.0, pitch = -12.0))
        assertEquals(75.0, down.yawDeg, eps)
        assertEquals(-32.0, down.pitchDeg, eps)

        val upTracker = newTracker(SimTrackProfile.CIVIL_FLIGHT_MSFS)
        val up = processAndDecode(upTracker, pose(pitch = 12.0))
        assertTrue(kotlin.math.abs(down.pitchDeg) > up.pitchDeg)
    }

    @Test
    fun trackerRacingProfileCouplesYawIntoRollAndDampsTranslation() {
        val translationTracker = newTracker(SimTrackProfile.SIM_RACING_APEX)
        val translation = processAndDecode(translationTracker, pose(x = 10.0, y = 10.0, z = 10.0))
        assertEquals(5.5, translation.xCm, eps)
        assertEquals(3.5, translation.yCm, eps)
        assertEquals(3.0, translation.zCm, eps)

        val rotationTracker = newTracker(SimTrackProfile.SIM_RACING_APEX)
        val racing = processAndDecode(rotationTracker, pose(yaw = 25.0))
        val expectedYaw = SimTrackProfile.SIM_RACING_APEX.yawCurve.map(25.0)
        assertEquals(expectedYaw, racing.yawDeg, eps)
        assertEquals(expectedYaw * 0.10, racing.rollDeg, eps)
        assertTrue(racing.pitchDeg == 0.0)
    }

    @Test
    fun trackerSpaceProfileSupportsOverheadPitchAndClampsRoll() {
        val tracker = newTracker(SimTrackProfile.SPACE_SIM_ELITE)
        val decoded = processAndDecode(tracker, pose(yaw = 25.0, pitch = 45.0, roll = 80.0))
        assertEquals(92.0, decoded.yawDeg, eps)
        assertTrue(decoded.pitchDeg > 120.0)
        assertEquals(120.0, decoded.rollDeg, eps)
    }

    @Test
    fun trackerRecenterZeroesCurrentPoseAndWritesAllZeroBytes() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1)
        val neutral = pose(1.0, 2.0, 3.0, 10.0, -5.0, 7.0)
        tracker.recenter(neutral)
        assertTrue(tracker.hasTare)
        assertTrue(tracker.state.value.hasTare)
        assertEquals(neutral, tracker.tarePose)

        val out = ByteArray(48) { 0x7F }
        assertTrue(tracker.processHeadPose(neutral, 1_000_000_000L, out))
        assertArrayEquals(ByteArray(48), out)
        val decoded = OpenTrackPacketCodec.decode(out)!!
        assertPoseEquals(OpenTrackHeadPose.ZERO, decoded)
    }

    @Test
    fun trackerRecenterMakesSubsequentPosesRelativeToTarePose() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1)
        tracker.recenter(pose(yaw = 10.0, pitch = 5.0, x = 2.0))
        val decoded = processAndDecode(tracker, pose(x = 3.0, yaw = 30.0, pitch = 15.0))
        assertEquals(1.0, decoded.xCm, eps)
        assertEquals(20.0, decoded.yawDeg, eps)
        assertEquals(10.0, decoded.pitchDeg, eps)
    }

    @Test
    fun trackerRecenterResetsSmootherSoCurrentPoseSnapsToZero() {
        val smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 4.0,
            maxCutoffHz = 40.0,
            velocityGainHzPerUnit = 0.5,
        )
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1, smoothing = smoothing)
        val out = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = 0.0), 0L, out))
        assertTrue(tracker.processHeadPose(pose(yaw = 10.0), 16_666_667L, out))
        val partial = OpenTrackPacketCodec.readDoubleLittleEndian(out, 24)
        assertTrue(partial > 9.0 && partial < 10.0)

        tracker.recenter(pose(yaw = 10.0))
        assertTrue(tracker.processHeadPose(pose(yaw = 10.0), 33_333_334L, out))
        assertEquals(0.0, OpenTrackPacketCodec.readDoubleLittleEndian(out, 24), 1e-12)
    }

    @Test
    fun trackerRecenterIgnoresNonFinitePose() {
        val tracker = newTracker()
        tracker.recenter(pose(yaw = 5.0))
        tracker.recenter(pose(yaw = Double.NaN))
        assertEquals(5.0, tracker.tarePose!!.yawDeg, 0.0)
    }

    @Test
    fun trackerClearTareRestoresAbsoluteInputAndState() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1)
        tracker.recenter(pose(yaw = 10.0))
        assertEquals(10.0, processAndDecode(tracker, pose(yaw = 20.0)).yawDeg, eps)

        tracker.clearTare()
        assertFalse(tracker.hasTare)
        assertFalse(tracker.state.value.hasTare)
        assertNull(tracker.tarePose)
        assertEquals(20.0, processAndDecode(tracker, pose(yaw = 20.0)).yawDeg, eps)
    }

    @Test
    fun trackerPauseLockReemitsFrozenCockpitPoseWhileIgnoringNewHeadMotion() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1)
        val first = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(x = 1.0, z = 2.0, yaw = 12.0, pitch = -3.0), 1_000_000_000L, first))
        val frozen = first.copyOf()

        tracker.setPaused(true)
        assertTrue(tracker.isPaused)
        assertTrue(tracker.state.value.paused)
        assertEquals(12.0, tracker.lockedOutputPose!!.yawDeg, eps)

        val second = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(x = -5.0, z = 9.0, yaw = 60.0, pitch = 40.0), 1_016_666_667L, second))
        assertArrayEquals(frozen, second)
        assertEquals(2L, tracker.packetsEmitted)

        val third = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = -45.0), 1_033_333_334L, third))
        assertArrayEquals(frozen, third)
        assertEquals(3L, tracker.packetsEmitted)
        assertEquals(3L, tracker.state.value.packetsEmitted)
        assertPoseEquals(
            pose(1.0, 0.0, 2.0, 12.0, -3.0, 0.0),
            tracker.state.value.lastOutputPose!!,
        )
    }

    @Test
    fun trackerPauseBeforeAnyFrameLocksNeutralPose() {
        val tracker = newTracker(SimTrackProfile.FLIGHT_COMBAT_DCS)
        tracker.setPaused(true)
        val out = ByteArray(48) { 0x55 }
        assertTrue(tracker.processHeadPose(pose(yaw = 30.0), 1_000_000_000L, out))
        assertArrayEquals(ByteArray(48), out)
    }

    @Test
    fun trackerPauseCanBeToggledAndResumeRestoresTracking() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1)
        assertFalse(tracker.isPaused)
        assertTrue(tracker.togglePause())
        assertTrue(tracker.state.value.paused)
        assertFalse(tracker.togglePause())
        assertFalse(tracker.state.value.paused)

        val locked = processAndDecode(tracker, pose(yaw = 12.0))
        assertEquals(12.0, locked.yawDeg, eps)

        assertTrue(tracker.togglePause())
        processAndDecode(tracker, pose(yaw = 50.0))
        assertFalse(tracker.togglePause())
        val resumed = processAndDecode(tracker, pose(yaw = 30.0))
        assertEquals(30.0, resumed.yawDeg, eps)
    }

    @Test
    fun trackerPauseLockFreezesSmoothedOutputAndResumeSnapsToCurrentPose() {
        val smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 4.0,
            maxCutoffHz = 40.0,
            velocityGainHzPerUnit = 0.5,
        )
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1, smoothing = smoothing)
        val out = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = 0.0), 0L, out))
        assertTrue(tracker.processHeadPose(pose(yaw = 10.0), 16_666_667L, out))
        val smoothedYaw = OpenTrackPacketCodec.readDoubleLittleEndian(out, 24)
        assertTrue(smoothedYaw > 9.0 && smoothedYaw < 10.0)
        val frozenPacket = out.copyOf()

        tracker.setPaused(true)
        assertTrue(tracker.processHeadPose(pose(yaw = 40.0), 33_333_334L, out))
        assertArrayEquals(frozenPacket, out)
        assertEquals(smoothedYaw, tracker.lockedOutputPose!!.yawDeg, 0.0)

        tracker.setPaused(false)
        assertTrue(tracker.processHeadPose(pose(yaw = 25.0), 50_000_001L, out))
        assertEquals(25.0, OpenTrackPacketCodec.readDoubleLittleEndian(out, 24), 1e-12)
    }

    @Test
    fun trackerProfileSwitchUpdatesStateAndClearsSmoothing() {
        val tracker = newTracker(SimTrackProfile.FLIGHT_COMBAT_DCS)
        val out = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = 0.0), 0L, out))
        assertTrue(tracker.processHeadPose(pose(yaw = 10.0), 16_666_667L, out))

        tracker.setProfile(SimTrackProfile.SIM_RACING_APEX)
        assertEquals(SimTrackProfile.SIM_RACING_APEX, tracker.profile)
        assertEquals(SimTrackProfile.SIM_RACING_APEX, tracker.state.value.profile)
        assertEquals(SimTrackProfile.SIM_RACING_APEX.smoothing, tracker.smoothingConfig)
        assertEquals(SimTrackProfile.SIM_RACING_APEX.smoothing, tracker.state.value.smoothing)

        // First frame after profile switch snaps to the new curve mapping.
        assertTrue(tracker.processHeadPose(pose(yaw = 25.0), 33_333_334L, out))
        val decoded = OpenTrackPacketCodec.decode(out)!!
        val expectedYaw = SimTrackProfile.SIM_RACING_APEX.yawCurve.map(25.0)
        assertEquals(expectedYaw, decoded.yawDeg, eps)
        assertEquals(expectedYaw * 0.10, decoded.rollDeg, eps)
    }

    @Test
    fun trackerCustomSmoothingOverrideAndResetToProfileDefault() {
        val custom = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 1.0,
            maxCutoffHz = 10.0,
            velocityGainHzPerUnit = 0.0,
        )
        val tracker = newTracker(SimTrackProfile.FLIGHT_COMBAT_DCS, smoothing = custom)
        assertEquals(custom, tracker.smoothingConfig)
        assertEquals(custom, tracker.state.value.smoothing)

        tracker.setSmoothingConfig(null)
        assertEquals(SimTrackProfile.FLIGHT_COMBAT_DCS.smoothing, tracker.smoothingConfig)
        assertEquals(SimTrackProfile.FLIGHT_COMBAT_DCS.smoothing, tracker.state.value.smoothing)

        tracker.setSmoothingConfig(custom)
        assertEquals(custom, tracker.smoothingConfig)
        tracker.setProfile(SimTrackProfile.RAW_1_TO_1)
        assertEquals(custom, tracker.smoothingConfig)
    }

    @Test
    fun trackerSmoothingFiltersSlowJitterButTracksFastLookWithLowLatency() {
        val smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 4.0,
            maxCutoffHz = 40.0,
            velocityGainHzPerUnit = 0.5,
        )
        val slowTracker = newTracker(SimTrackProfile.RAW_1_TO_1, smoothing = smoothing)
        val slowOut = ByteArray(48)
        assertTrue(slowTracker.processHeadPose(pose(yaw = 0.0), 0L, slowOut))
        assertTrue(slowTracker.processHeadPose(pose(yaw = 0.05), 16_666_667L, slowOut))
        val slowYaw = OpenTrackPacketCodec.readDoubleLittleEndian(slowOut, 24)
        assertTrue(slowYaw > 0.0)
        assertTrue(slowYaw < 0.05 * 0.7)

        val fastTracker = newTracker(SimTrackProfile.RAW_1_TO_1, smoothing = smoothing)
        val fastOut = ByteArray(48)
        assertTrue(fastTracker.processHeadPose(pose(yaw = 0.0), 0L, fastOut))
        assertTrue(fastTracker.processHeadPose(pose(yaw = 10.0), 16_666_667L, fastOut))
        val fastYaw = OpenTrackPacketCodec.readDoubleLittleEndian(fastOut, 24)
        assertTrue(fastYaw > 9.0)
        assertTrue(fastYaw <= 10.0)
        assertTrue(fastYaw / 10.0 > slowYaw / 0.05 + 0.2)
    }

    @Test
    fun trackerTranslationGainsScaleEachAxisPerProfile() {
        val dcs = processAndDecode(
            newTracker(SimTrackProfile.FLIGHT_COMBAT_DCS),
            pose(x = 10.0, y = 10.0, z = 10.0),
        )
        assertEquals(10.0, dcs.xCm, eps)
        assertEquals(10.0, dcs.yCm, eps)
        assertEquals(10.0, dcs.zCm, eps)

        val racing = processAndDecode(
            newTracker(SimTrackProfile.SIM_RACING_APEX),
            pose(x = 10.0, y = 10.0, z = 10.0),
        )
        assertEquals(5.5, racing.xCm, eps)
        assertEquals(3.5, racing.yCm, eps)
        assertEquals(3.0, racing.zCm, eps)
    }

    @Test
    fun trackerAppliesNeckPivotCompensationBeforeProfileMapping() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1, smoothing = AccelaSmoothingConfig.DISABLED)
        // RAW disables neck compensation, so enable neck via a custom profile? Instead test
        // that RAW passes translation untouched, then verify DCS applies the 9 cm neck arc.
        val raw = processAndDecode(tracker, pose(x = 9.0, y = 0.0, z = -9.0, yaw = 90.0))
        assertEquals(9.0, raw.xCm, eps)
        assertEquals(-9.0, raw.zCm, eps)

        val dcs = processAndDecode(
            newTracker(SimTrackProfile.FLIGHT_COMBAT_DCS),
            pose(x = 9.0, y = 0.0, z = -9.0, yaw = 90.0),
        )
        // Neck pivot removes the 9 cm eye arc; yaw curve clamps at 170 deg.
        assertEquals(0.0, dcs.xCm, eps)
        assertEquals(0.0, dcs.zCm, eps)
        assertEquals(170.0, dcs.yawDeg, eps)
    }

    @Test
    fun trackerUpdateTargetValidatesHostAndPortAndUpdatesState() {
        val tracker = newTracker()
        tracker.updateTarget(" 192.168.0.25 ", 4250)
        assertEquals("192.168.0.25", tracker.targetHost)
        assertEquals(4250, tracker.targetPort)
        assertEquals("192.168.0.25", tracker.state.value.targetHost)
        assertEquals(4250, tracker.state.value.targetPort)

        assertIllegalArgument { tracker.updateTarget("   ", 4242) }
        assertIllegalArgument { tracker.updateTarget("127.0.0.1", 0) }
        assertIllegalArgument { tracker.updateTarget("127.0.0.1", 65536) }
        assertIllegalArgument { tracker.updateTarget("127.0.0.1", -1) }
        assertEquals("192.168.0.25", tracker.targetHost)
        assertEquals(4250, tracker.targetPort)
    }

    @Test
    fun trackerConstructorRejectsInvalidTargetConfiguration() {
        assertIllegalArgument { OpenTrackHeadTracker(targetHost = "  ") }
        assertIllegalArgument { OpenTrackHeadTracker(targetPort = 0) }
        assertIllegalArgument { OpenTrackHeadTracker(targetPort = 70000) }
    }

    @Test
    fun trackerStateFlowUpdatesOnEachEmittedPacket() {
        val tracker = newTracker(SimTrackProfile.FLIGHT_COMBAT_DCS)
        val out = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = 25.0), 1_000_000_000L, out))
        val firstState = tracker.state.value
        assertEquals(1L, firstState.packetsEmitted)
        assertEquals(1_000_000_000L, firstState.lastTimestampNs)

        assertTrue(tracker.processHeadPose(pose(yaw = 25.0, pitch = 10.0), 1_011_111_111L, out))
        val secondState = tracker.state.value
        assertEquals(2L, secondState.packetsEmitted)
        assertEquals(1_011_111_111L, secondState.lastTimestampNs)
        assertTrue(secondState.lastOutputPose!!.pitchDeg > 0.0)
        assertEquals(112.5, secondState.lastOutputPose!!.yawDeg, 1e-6)
    }

    @Test
    fun trackerPausedRejectsNothingAndContinuesToCountPackets() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1)
        val out = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = 5.0), 1L, out))
        tracker.setPaused(true)
        repeat(4) { i ->
            assertTrue(tracker.processHeadPose(pose(yaw = 50.0 + i), 2L + i, out))
        }
        assertEquals(5L, tracker.packetsEmitted)
        assertEquals(0L, tracker.packetsRejected)
        assertEquals(5L, tracker.state.value.packetsEmitted)
        assertTrue(tracker.state.value.paused)
    }

    @Test
    fun trackerPausedLockPreservedWhenSwitchingProfile() {
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1)
        val out = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = 15.0), 1L, out))
        val frozen = out.copyOf()
        tracker.setPaused(true)
        tracker.setProfile(SimTrackProfile.SPACE_SIM_ELITE)
        assertTrue(tracker.processHeadPose(pose(yaw = 40.0, pitch = 30.0), 2L, out))
        assertArrayEquals(frozen, out)
        assertEquals(15.0, tracker.lockedOutputPose!!.yawDeg, eps)
    }

    @Test
    fun trackerDuplicateTimestampHoldsSmoothedValue() {
        val smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 4.0,
            maxCutoffHz = 40.0,
            velocityGainHzPerUnit = 0.5,
        )
        val tracker = newTracker(SimTrackProfile.RAW_1_TO_1, smoothing = smoothing)
        val out = ByteArray(48)
        assertTrue(tracker.processHeadPose(pose(yaw = 0.0), 1_000_000_000L, out))
        assertTrue(tracker.processHeadPose(pose(yaw = 10.0), 1_016_666_667L, out))
        val smoothed = OpenTrackPacketCodec.readDoubleLittleEndian(out, 24)
        assertTrue(smoothed > 9.0 && smoothed < 10.0)

        // Same timestamp -> zero dt -> hold current value, no jump.
        assertTrue(tracker.processHeadPose(pose(yaw = 60.0), 1_016_666_667L, out))
        assertEquals(smoothed, OpenTrackPacketCodec.readDoubleLittleEndian(out, 24), 0.0)
    }

    @Test
    fun trackerRollCouplingIsClampedToRollCurveOutputClamp() {
        val profile = SimTrackProfile.SIM_RACING_APEX
        val tracker = newTracker(profile)
        // yaw curve clamps at 120 deg -> coupling adds 12 deg roll, within 65 deg clamp.
        val decoded = processAndDecode(tracker, pose(yaw = 80.0, roll = 80.0))
        assertEquals(120.0, decoded.yawDeg, eps)
        assertEquals(65.0, decoded.rollDeg, eps)
    }
}
