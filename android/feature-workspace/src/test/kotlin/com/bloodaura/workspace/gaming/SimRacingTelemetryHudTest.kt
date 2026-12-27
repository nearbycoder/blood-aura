package com.bloodaura.workspace.gaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

class SimRacingTelemetryHudTest {

    // ── Fixture builders ────────────────────────────────────────────────────

    private fun forzaPacket(
        size: Int = 323,
        isRaceOn: Int = 1,
        maxRpm: Float = 8000f,
        rpm: Float = 4000f,
        accelX: Float = 0.2f,
        accelY: Float = 0.5f,
        accelZ: Float = 0f,
        velX: Float = 30f,
        velY: Float = 0f,
        velZ: Float = 0f,
        tireF: FloatArray = floatArrayOf(122f, 140f, 158f, 176f),
        fuel: Float = 0.8f,
        bestLap: Float = 90f,
        lastLap: Float = 92.5f,
        currentLap: Float = 45.25f,
        lapNumber: Int = 3,
        throttle: Int = 255,
        brake: Int = 0,
        clutch: Int = 0,
        gear: Int = 5,
        steer: Int = 0,
    ): ByteArray {
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, isRaceOn)
        buf.putInt(4, 1000)
        buf.putFloat(8, maxRpm)
        buf.putFloat(12, 800f)
        buf.putFloat(16, rpm)
        buf.putFloat(20, accelX)
        buf.putFloat(24, accelY)
        buf.putFloat(28, accelZ)
        buf.putFloat(32, velX)
        buf.putFloat(36, velY)
        buf.putFloat(40, velZ)
        val dash = if (size >= 323) 244 else 232
        val speedMs = sqrt(velX * velX + velY * velY + velZ * velZ)
        buf.putFloat(dash + 12, speedMs)
        buf.putFloat(dash + 24, tireF[0])
        buf.putFloat(dash + 28, tireF[1])
        buf.putFloat(dash + 32, tireF[2])
        buf.putFloat(dash + 36, tireF[3])
        buf.putFloat(dash + 44, fuel)
        buf.putFloat(dash + 52, bestLap)
        buf.putFloat(dash + 56, lastLap)
        buf.putFloat(dash + 60, currentLap)
        buf.putFloat(dash + 64, 100f)
        buf.putShort(dash + 68, lapNumber.toShort())
        buf.put(dash + 71, throttle.toByte())
        buf.put(dash + 72, brake.toByte())
        buf.put(dash + 73, clutch.toByte())
        buf.put(dash + 75, gear.toByte())
        buf.put(dash + 76, steer.toByte())
        return buf.array()
    }

    private fun acPacket(
        magic: String = "acro",
        speedKmh: Int = 210,
        gear: Int = 4,
        rpm: Int = 6500,
        gas: Float = 0.8f,
        brake: Float = 0.1f,
        clutch: Float = 0f,
        steer: Float = 0.25f,
        lapTimeMs: Int = 45_000,
        lastLapMs: Int = 91_500,
        bestLapMs: Int = 90_000,
        gForceLat: Float = 0.9f,
        gForceLon: Float = -0.4f,
        fuelLiters: Float = 32.5f,
        lapNumber: Int = 4,
        maxRpm: Float? = null,
    ): ByteArray {
        val size = if (maxRpm == null) 60 else 64
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        val m = magic.toByteArray(Charsets.US_ASCII)
        for (i in 0 until 4) buf.put(i, if (i < m.size) m[i] else 0.toByte())
        buf.put(4, 0x3C.toByte())
        buf.put(5, speedKmh.toByte())
        buf.put(6, 0.toByte())
        buf.put(7, 0.toByte())
        buf.putInt(8, gear)
        buf.putInt(12, rpm)
        buf.putFloat(16, gas)
        buf.putFloat(20, brake)
        buf.putFloat(24, clutch)
        buf.putFloat(28, steer)
        buf.putInt(32, lapTimeMs)
        buf.putInt(36, lastLapMs)
        buf.putInt(40, bestLapMs)
        buf.putFloat(44, gForceLat)
        buf.putFloat(48, gForceLon)
        buf.putFloat(52, fuelLiters)
        buf.putInt(56, lapNumber)
        if (maxRpm != null) buf.putFloat(60, maxRpm)
        return buf.array()
    }

    private fun f1Packet(
        packetFormat: Int = 2024,
        gameYear: Int = 24,
        packetId: Int = 6,
        playerIndex: Int = 0,
        carCount: Int = 1,
        speed: Int = 250,
        throttle: Float = 0.8f,
        brake: Float = 0.25f,
        steer: Float = 0.1f,
        clutch: Int = 50,
        gear: Int = 5,
        rpm: Int = 11_000,
        drs: Int = 0,
        revLightsPercent: Int = 80,
        tires: IntArray = intArrayOf(85, 90, 95, 100),
        extraBytes: Int = 0,
    ): ByteArray {
        val buf = ByteBuffer.allocate(29 + carCount * 60 + extraBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, packetFormat.toShort())
        buf.put(2, gameYear.toByte())
        buf.put(3, 1.toByte())
        buf.put(4, 0.toByte())
        buf.put(5, 1.toByte())
        buf.put(6, packetId.toByte())
        buf.putLong(7, 123_456_789L)
        buf.putFloat(15, 100f)
        buf.putInt(19, 500)
        buf.put(23, playerIndex.toByte())
        buf.put(24, 255.toByte())
        for (car in 0 until carCount) {
            val base = 29 + car * 60
            val isPlayer = car == playerIndex
            buf.putShort(base, (if (isPlayer) speed else 50).toShort())
            buf.putFloat(base + 2, if (isPlayer) throttle else 0.1f)
            buf.putFloat(base + 6, if (isPlayer) steer else 0f)
            buf.putFloat(base + 10, if (isPlayer) brake else 0f)
            buf.put(base + 14, (if (isPlayer) clutch else 0).toByte())
            buf.put(base + 15, (if (isPlayer) gear else 1).toByte())
            buf.putShort(base + 16, (if (isPlayer) rpm else 4000).toShort())
            buf.put(base + 18, (if (isPlayer) drs else 0).toByte())
            buf.put(base + 19, (if (isPlayer) revLightsPercent else 10).toByte())
            for (i in 0 until 22) buf.put(base + 22 + i, 0.toByte())
            for (i in 0 until 4) buf.put(base + 30 + i, (if (isPlayer) tires[i] else 50).toByte())
            for (i in 0 until 26) buf.put(base + 34 + i, 0.toByte())
        }
        return buf.array()
    }

    private class Harness(
        tankCapacityLiters: Float = 50f,
        reserveLaps: Float = 2f,
    ) {
        var now: Long = 0L
        val engine = SimRacingTelemetryEngine(
            clock = { now },
            tankCapacityLiters = tankCapacityLiters,
            reserveLaps = reserveLaps,
        )
        val state: SimRacingHudState get() = engine.state.value
    }

    // ── Forza UDP decoder ───────────────────────────────────────────────────

    @Test
    fun forza323_decodesCoreTelemetryFields() {
        val snapshot = ForzaUdpDecoder.decode(forzaPacket())
        assertNotNull(snapshot)
        val s = snapshot!!
        assertEquals(SimTelemetryFormat.FORZA_DATA_OUT, s.format)
        assertTrue(s.isRaceOn)
        assertEquals(4000f, s.rpm, 0.01f)
        assertEquals(8000f, s.maxRpm, 0.01f)
        assertEquals(5, s.gear)
        assertEquals(1f, s.throttle, 0.001f)
        assertEquals(0f, s.brake, 0.001f)
        assertEquals(0.2f, s.gForceLat, 0.001f)
        assertEquals(0.5f, s.gForceLon, 0.001f)
    }

    @Test
    fun forza311_decodesLegacyDashOffset() {
        val snapshot = ForzaUdpDecoder.decode(forzaPacket(size = 311, rpm = 7200f, gear = 4, fuel = 0.5f))
        assertNotNull(snapshot)
        val s = snapshot!!
        assertEquals(7200f, s.rpm, 0.01f)
        assertEquals(4, s.gear)
        assertEquals(25f, s.fuelLiters!!, 0.01f)
        assertEquals(90_000L, s.bestLapMs)
        assertEquals(92_500L, s.lastLapMs)
        assertEquals(45_250L, s.currentLapMs)
        assertEquals(3, s.lapNumber)
    }

    @Test
    fun forzaVelocityVector_convertsToKmhAndMph() {
        val snapshot = ForzaUdpDecoder.decode(forzaPacket(velX = 30f, velY = 0f, velZ = 0f))!!
        assertEquals(108f, snapshot.speedKmh, 0.01f)
        val h = Harness()
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(velX = 30f, velY = 0f, velZ = 0f))
        assertEquals(108f, h.state.speedKmh, 0.01f)
        assertEquals(108f * 0.6213712f, h.state.speedMph, 0.01f)
    }

    @Test
    fun forzaVelocityVector_usesThreeDimensionalMagnitude() {
        val snapshot = ForzaUdpDecoder.decode(forzaPacket(velX = 3f, velY = 4f, velZ = 0f))!!
        assertEquals(18f, snapshot.speedKmh, 0.01f)
    }

    @Test
    fun forzaTireTemps_convertedFahrenheitToCelsius() {
        val snapshot = ForzaUdpDecoder.decode(
            forzaPacket(tireF = floatArrayOf(122f, 140f, 158f, 176f)),
        )!!
        assertEquals(50f, snapshot.tireTempsC[0], 0.01f)
        assertEquals(60f, snapshot.tireTempsC[1], 0.01f)
        assertEquals(70f, snapshot.tireTempsC[2], 0.01f)
        assertEquals(80f, snapshot.tireTempsC[3], 0.01f)
    }

    @Test
    fun forzaPedalsAndSteer_decodeWithCorrectScaling() {
        val snapshot = ForzaUdpDecoder.decode(
            forzaPacket(throttle = 128, brake = 255, clutch = 51, steer = -127),
        )!!
        assertEquals(128f / 255f, snapshot.throttle, 0.001f)
        assertEquals(1f, snapshot.brake, 0.001f)
        assertEquals(51f / 255f, snapshot.clutch, 0.001f)
        assertEquals(-1f, snapshot.steer, 0.001f)
    }

    @Test
    fun forzaLapTimes_secondsConvertedToMilliseconds() {
        val snapshot = ForzaUdpDecoder.decode(
            forzaPacket(bestLap = 88.5f, lastLap = 90.25f, currentLap = 12.5f, lapNumber = 7),
        )!!
        assertEquals(88_500L, snapshot.bestLapMs)
        assertEquals(90_250L, snapshot.lastLapMs)
        assertEquals(12_500L, snapshot.currentLapMs)
        assertEquals(7, snapshot.lapNumber)
    }

    @Test
    fun forzaFuel_respectsTankCapacity() {
        val snapshot = ForzaUdpDecoder.decode(forzaPacket(fuel = 0.75f), tankCapacityLiters = 60f)!!
        assertEquals(45f, snapshot.fuelLiters!!, 0.01f)
    }

    @Test
    fun forzaEmbeddedAtOffset_decodesCorrectly() {
        val packet = forzaPacket(rpm = 7777f, gear = 6)
        val buffer = ByteArray(5 + packet.size)
        System.arraycopy(packet, 0, buffer, 5, packet.size)
        val snapshot = ForzaUdpDecoder.decode(buffer, offset = 5)!!
        assertEquals(7777f, snapshot.rpm, 0.01f)
        assertEquals(6, snapshot.gear)
    }

    @Test
    fun forzaTruncatedPacket_returnsNull() {
        assertNull(ForzaUdpDecoder.decode(ByteArray(0)))
        assertNull(ForzaUdpDecoder.decode(ByteArray(310)))
        assertNull(ForzaUdpDecoder.decode(forzaPacket(size = 311), offset = 1))
        assertNull(ForzaUdpDecoder.decode(forzaPacket(), offset = -1))
    }

    @Test
    fun forzaNonFiniteFloats_areClampedSafely() {
        val snapshot = ForzaUdpDecoder.decode(
            forzaPacket(
                rpm = Float.NaN,
                maxRpm = Float.POSITIVE_INFINITY,
                accelX = Float.NaN,
                velX = Float.NaN,
                tireF = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
                fuel = Float.NaN,
                bestLap = Float.NaN,
            ),
        )!!
        assertEquals(0f, snapshot.rpm, 0f)
        assertEquals(0f, snapshot.maxRpm, 0f)
        assertEquals(0f, snapshot.gForceLat, 0f)
        assertEquals(0f, snapshot.speedKmh, 0f)
        assertEquals(0f, snapshot.fuelLiters!!, 0f)
        assertEquals(0L, snapshot.bestLapMs)
        snapshot.tireTempsC.forEach { assertEquals(0f, it, 0.01f) }
    }

    @Test
    fun forzaRaceOff_isPreserved() {
        val snapshot = ForzaUdpDecoder.decode(forzaPacket(isRaceOn = 0))!!
        assertFalse(snapshot.isRaceOn)
    }

    @Test
    fun gearLabels_mappedPerFormat() {
        assertEquals("R", gearLabelFor(SimTelemetryFormat.FORZA_DATA_OUT, 0))
        assertEquals("R", gearLabelFor(SimTelemetryFormat.FORZA_DATA_OUT, 255))
        assertEquals("N", gearLabelFor(SimTelemetryFormat.FORZA_DATA_OUT, 1))
        assertEquals("1", gearLabelFor(SimTelemetryFormat.FORZA_DATA_OUT, 2))
        assertEquals("4", gearLabelFor(SimTelemetryFormat.FORZA_DATA_OUT, 5))
        assertEquals("R", gearLabelFor(SimTelemetryFormat.ASSETTO_CORSA_UDP, 0))
        assertEquals("N", gearLabelFor(SimTelemetryFormat.ASSETTO_CORSA_UDP, 1))
        assertEquals("1", gearLabelFor(SimTelemetryFormat.ASSETTO_CORSA_UDP, 2))
        assertEquals("5", gearLabelFor(SimTelemetryFormat.ASSETTO_CORSA_UDP, 6))
        assertEquals("N", gearLabelFor(SimTelemetryFormat.F1_EA_UDP, 0))
        assertEquals("1", gearLabelFor(SimTelemetryFormat.F1_EA_UDP, 1))
        assertEquals("8", gearLabelFor(SimTelemetryFormat.F1_EA_UDP, 8))
    }

    // ── Assetto Corsa UDP decoder ───────────────────────────────────────────

    @Test
    fun assettoCorsa_decodesSpeedRpmGearAndPedals() {
        val snapshot = AssettoCorsaUdpDecoder.decode(acPacket())!!
        assertEquals(SimTelemetryFormat.ASSETTO_CORSA_UDP, snapshot.format)
        assertEquals(210f, snapshot.speedKmh, 0.01f)
        assertEquals(6500f, snapshot.rpm, 0.01f)
        assertEquals(4, snapshot.gear)
        assertEquals(0.8f, snapshot.throttle, 0.001f)
        assertEquals(0.1f, snapshot.brake, 0.001f)
        assertEquals(0f, snapshot.clutch, 0.001f)
        assertEquals(0.25f, snapshot.steer, 0.001f)
    }

    @Test
    fun assettoCorsa_decodesLapTimesFuelAndGForces() {
        val snapshot = AssettoCorsaUdpDecoder.decode(acPacket())!!
        assertEquals(45_000L, snapshot.currentLapMs)
        assertEquals(91_500L, snapshot.lastLapMs)
        assertEquals(90_000L, snapshot.bestLapMs)
        assertEquals(4, snapshot.lapNumber)
        assertEquals(32.5f, snapshot.fuelLiters!!, 0.01f)
        assertEquals(0.9f, snapshot.gForceLat, 0.001f)
        assertEquals(-0.4f, snapshot.gForceLon, 0.001f)
    }

    @Test
    fun assettoCorsaGearEncoding_zeroReverseOneNeutralTwoFirst() {
        val reverse = AssettoCorsaUdpDecoder.decode(acPacket(gear = 0))!!
        val neutral = AssettoCorsaUdpDecoder.decode(acPacket(gear = 1))!!
        val first = AssettoCorsaUdpDecoder.decode(acPacket(gear = 2))!!
        assertEquals("R", gearLabelFor(SimTelemetryFormat.ASSETTO_CORSA_UDP, reverse.gear))
        assertEquals("N", gearLabelFor(SimTelemetryFormat.ASSETTO_CORSA_UDP, neutral.gear))
        assertEquals("1", gearLabelFor(SimTelemetryFormat.ASSETTO_CORSA_UDP, first.gear))
    }

    @Test
    fun assettoCorsa_optionalExtendedMaxRpm() {
        val minimal = AssettoCorsaUdpDecoder.decode(acPacket(maxRpm = null))!!
        assertEquals(0f, minimal.maxRpm, 0f)
        val extended = AssettoCorsaUdpDecoder.decode(acPacket(maxRpm = 9000f))!!
        assertEquals(9000f, extended.maxRpm, 0.01f)
    }

    @Test
    fun assettoCorsa_rejectsWrongMagic() {
        assertNull(AssettoCorsaUdpDecoder.decode(acPacket(magic = "acrx")))
        assertNull(AssettoCorsaUdpDecoder.decode(acPacket(magic = "abcd")))
    }

    @Test
    fun assettoCorsa_rejectsTruncatedPackets() {
        assertNull(AssettoCorsaUdpDecoder.decode(ByteArray(59)))
        val truncated = acPacket(maxRpm = 9000f).copyOf(62)
        val snapshot = AssettoCorsaUdpDecoder.decode(truncated)
        assertNotNull(snapshot)
        // 62 bytes is below the 64-byte extension so maxRpm falls back to 0.
        assertEquals(0f, snapshot!!.maxRpm, 0f)
    }

    @Test
    fun assettoCorsaEmbeddedAtOffset_decodesCorrectly() {
        val packet = acPacket(speedKmh = 180, rpm = 7100, gear = 3)
        val buffer = ByteArray(4 + packet.size)
        System.arraycopy(packet, 0, buffer, 4, packet.size)
        val snapshot = AssettoCorsaUdpDecoder.decode(buffer, offset = 4)!!
        assertEquals(180f, snapshot.speedKmh, 0.01f)
        assertEquals(7100f, snapshot.rpm, 0.01f)
        assertEquals(3, snapshot.gear)
    }

    @Test
    fun assettoCorsa_handshakeDetected() {
        assertTrue(AssettoCorsaUdpDecoder.isHandshake("HANDSHAKER".toByteArray()))
        assertTrue(
            AssettoCorsaUdpDecoder.isHandshake(
                """{"type":"handshake","identify":"BloodAura","version":"1.1"}""".toByteArray(),
            ),
        )
        assertFalse(AssettoCorsaUdpDecoder.isHandshake(acPacket()))
        assertFalse(AssettoCorsaUdpDecoder.isHandshake(ByteArray(0)))
    }

    // ── F1 EA UDP decoder ───────────────────────────────────────────────────

    @Test
    fun f1Telemetry_decodesHeaderAndPlayerCar() {
        val snapshot = F1UdpDecoder.decode(f1Packet())!!
        assertEquals(SimTelemetryFormat.F1_EA_UDP, snapshot.format)
        assertEquals(2024, snapshot.packetFormatYear!!)
        assertEquals(24, snapshot.gameYear!!)
        assertEquals(6, snapshot.packetId!!)
        assertEquals(250f, snapshot.speedKmh, 0.01f)
        assertEquals(0.8f, snapshot.throttle, 0.001f)
        assertEquals(0.25f, snapshot.brake, 0.001f)
        assertEquals(0.1f, snapshot.steer, 0.001f)
        assertEquals(0.5f, snapshot.clutch, 0.001f)
        assertEquals(11_000f, snapshot.rpm, 0.01f)
        assertEquals(5, snapshot.gear)
    }

    @Test
    fun f1Telemetry_decodesDrsAndRevLights() {
        val snapshot = F1UdpDecoder.decode(f1Packet(drs = 1, revLightsPercent = 73))!!
        assertTrue(snapshot.drs)
        assertEquals(73, snapshot.revLightsPercent)
    }

    @Test
    fun f1Telemetry_decodesFourCornerTireSurfaceTemps() {
        val snapshot = F1UdpDecoder.decode(
            f1Packet(tires = intArrayOf(82, 88, 97, 110)),
        )!!
        assertEquals(listOf(82f, 88f, 97f, 110f), snapshot.tireTempsC)
    }

    @Test
    fun f1Telemetry_selectsPlayerCarByIndex() {
        val snapshot = F1UdpDecoder.decode(
            f1Packet(playerIndex = 1, carCount = 3, speed = 301, rpm = 12_200, gear = 7),
        )!!
        assertEquals(301f, snapshot.speedKmh, 0.01f)
        assertEquals(12_200f, snapshot.rpm, 0.01f)
        assertEquals(7, snapshot.gear)
    }

    @Test
    fun f1Telemetry_rejectsNonTelemetryPacketId() {
        assertNull(F1UdpDecoder.decode(f1Packet(packetId = 1)))
        assertNull(F1UdpDecoder.decode(f1Packet(packetId = 7)))
    }

    @Test
    fun f1Telemetry_rejectsTruncatedPackets() {
        assertNull(F1UdpDecoder.decode(ByteArray(0)))
        assertNull(F1UdpDecoder.decode(f1Packet().copyOf(70)))
        assertNull(F1UdpDecoder.decode(f1Packet(playerIndex = 1, carCount = 2).copyOf(120)))
        assertNull(F1UdpDecoder.decode(f1Packet(), offset = -1))
    }

    @Test
    fun f1Telemetry_rejectsOutOfRangePlayerIndex() {
        val bytes = f1Packet(playerIndex = 2, carCount = 1)
        assertNull(F1UdpDecoder.decode(bytes))
    }

    @Test
    fun f1Telemetry_decodesAtNonZeroOffset() {
        val packet = f1Packet(speed = 199, rpm = 9800)
        val buffer = ByteArray(3 + packet.size)
        System.arraycopy(packet, 0, buffer, 3, packet.size)
        val snapshot = F1UdpDecoder.decode(buffer, offset = 3)!!
        assertEquals(199f, snapshot.speedKmh, 0.01f)
        assertEquals(9800f, snapshot.rpm, 0.01f)
    }

    // ── Shift-light evaluator ───────────────────────────────────────────────

    @Test
    fun shiftLights_offBelowSixtyPercent() {
        val bar = ShiftLightEvaluator.evaluate(4000f, 8000f)
        assertEquals(ShiftLightStage.OFF, bar.stage)
        assertEquals(0, bar.ledsLit)
        assertEquals(0.5f, bar.rpmFraction, 0.001f)
        assertEquals(15, bar.ledCount)
    }

    @Test
    fun shiftLights_greenAtSixtyPercent() {
        val bar = ShiftLightEvaluator.evaluate(4800f, 8000f)
        assertEquals(ShiftLightStage.GREEN, bar.stage)
        assertEquals(1, bar.ledsLit)
        assertEquals(0xFF34D399L, bar.accentArgb)
    }

    @Test
    fun shiftLights_greenProgressivelyFillsBar() {
        val low = ShiftLightEvaluator.evaluate(5200f, 8000f)
        val mid = ShiftLightEvaluator.evaluate(6000f, 8000f)
        val high = ShiftLightEvaluator.evaluate(6600f, 8000f)
        assertEquals(ShiftLightStage.GREEN, low.stage)
        assertEquals(ShiftLightStage.GREEN, mid.stage)
        assertEquals(ShiftLightStage.GREEN, high.stage)
        assertTrue(low.ledsLit < mid.ledsLit)
        assertTrue(mid.ledsLit < high.ledsLit)
        assertEquals(7, mid.ledsLit)
    }

    @Test
    fun shiftLights_amberAtEightyFivePercent() {
        val bar = ShiftLightEvaluator.evaluate(6800f, 8000f)
        assertEquals(ShiftLightStage.AMBER, bar.stage)
        assertEquals(11, bar.ledsLit)
        assertEquals(0xFFF5B942L, bar.accentArgb)
        val nearRedline = ShiftLightEvaluator.evaluate(7600f, 8000f)
        assertEquals(ShiftLightStage.AMBER, nearRedline.stage)
        assertEquals(14, nearRedline.ledsLit)
    }

    @Test
    fun shiftLights_crimsonFlashAtNinetySixPercent() {
        val atThreshold = ShiftLightEvaluator.evaluate(7680f, 8000f)
        assertEquals(ShiftLightStage.CRIMSON_FLASH, atThreshold.stage)
        assertEquals(15, atThreshold.ledsLit)
        assertTrue(atThreshold.flashOn)
        assertEquals(0xFFFF3B5CL, atThreshold.accentArgb)

        val redline = ShiftLightEvaluator.evaluate(8000f, 8000f)
        assertEquals(ShiftLightStage.CRIMSON_FLASH, redline.stage)
        assertEquals(15, redline.ledsLit)
    }

    @Test
    fun shiftLights_crimsonFlashPhaseHonored() {
        val phaseOff = ShiftLightEvaluator.evaluate(7900f, 8000f, flashPhaseOn = false)
        assertEquals(ShiftLightStage.CRIMSON_FLASH, phaseOff.stage)
        assertFalse(phaseOff.flashOn)
    }

    @Test
    fun shiftLights_offForInvalidRpmOrMaxRpm() {
        assertEquals(ShiftLightStage.OFF, ShiftLightEvaluator.evaluate(0f, 8000f).stage)
        assertEquals(ShiftLightStage.OFF, ShiftLightEvaluator.evaluate(5000f, 0f).stage)
        assertEquals(ShiftLightStage.OFF, ShiftLightEvaluator.evaluate(-100f, 8000f).stage)
        assertEquals(ShiftLightStage.OFF, ShiftLightEvaluator.evaluate(Float.NaN, 8000f).stage)
        assertEquals(ShiftLightStage.OFF, ShiftLightEvaluator.evaluate(5000f, Float.NaN).stage)
    }

    // ── Tire thermal evaluator ──────────────────────────────────────────────

    @Test
    fun tireThermal_coldBelowSeventy() {
        assertEquals(TireThermalState.COLD, TireThermalEvaluator.classify(20f))
        assertEquals(TireThermalState.COLD, TireThermalEvaluator.classify(69.9f))
        assertEquals(TireThermalState.COLD, TireThermalEvaluator.classify(Float.NaN))
    }

    @Test
    fun tireThermal_warmUpBandStillColdBeforeSeventyFive() {
        assertEquals(TireThermalState.COLD, TireThermalEvaluator.classify(70f))
        assertEquals(TireThermalState.COLD, TireThermalEvaluator.classify(74.9f))
    }

    @Test
    fun tireThermal_optimalBetweenSeventyFiveAndNinetyEight() {
        assertEquals(TireThermalState.OPTIMAL, TireThermalEvaluator.classify(75f))
        assertEquals(TireThermalState.OPTIMAL, TireThermalEvaluator.classify(90f))
        assertEquals(TireThermalState.OPTIMAL, TireThermalEvaluator.classify(98f))
    }

    @Test
    fun tireThermal_hotBetweenNinetyEightAndOneTwelve() {
        assertEquals(TireThermalState.HOT, TireThermalEvaluator.classify(98.1f))
        assertEquals(TireThermalState.HOT, TireThermalEvaluator.classify(105f))
        assertEquals(TireThermalState.HOT, TireThermalEvaluator.classify(112f))
    }

    @Test
    fun tireThermal_overheatingAboveOneTwelve() {
        assertEquals(TireThermalState.OVERHEATING, TireThermalEvaluator.classify(112.1f))
        assertEquals(TireThermalState.OVERHEATING, TireThermalEvaluator.classify(145f))
    }

    @Test
    fun tireThermal_classifiesAllFourCorners() {
        val states = TireThermalEvaluator.classifyAll(listOf(60f, 85f, 105f, 120f))
        assertEquals(
            listOf(
                TireThermalState.COLD,
                TireThermalState.OPTIMAL,
                TireThermalState.HOT,
                TireThermalState.OVERHEATING,
            ),
            states,
        )
    }

    // ── Fuel estimator ──────────────────────────────────────────────────────

    @Test
    fun fuelEstimator_firstPacketSetsBaselineOnly() {
        val estimator = FuelEstimator()
        val estimate = estimator.update(1, 40f)
        assertEquals(40f, estimate.fuelLiters!!, 0.01f)
        assertNull(estimate.fuelPerLapLiters)
        assertNull(estimate.lapsRemaining)
        assertFalse(estimate.lowFuelAlert)
    }

    @Test
    fun fuelEstimator_lapIncrementComputesLitersPerLap() {
        val estimator = FuelEstimator()
        estimator.update(1, 40f)
        val estimate = estimator.update(2, 37.5f)
        assertEquals(2.5f, estimate.fuelPerLapLiters!!, 0.001f)
        assertEquals(15f, estimate.lapsRemaining!!, 0.01f)
        assertFalse(estimate.lowFuelAlert)
    }

    @Test
    fun fuelEstimator_emaSmoothsSubsequentLaps() {
        val estimator = FuelEstimator(smoothing = 0.4f)
        estimator.update(1, 40f)
        estimator.update(2, 37.5f) // used 2.5
        val estimate = estimator.update(3, 34.0f) // used 3.5 -> 2.5 + 0.4 * 1.0 = 2.9
        assertEquals(2.9f, estimate.fuelPerLapLiters!!, 0.001f)
        assertEquals(34f / 2.9f, estimate.lapsRemaining!!, 0.01f)
    }

    @Test
    fun fuelEstimator_sameLapFuelBurnDoesNotUpdatePerLap() {
        val estimator = FuelEstimator()
        estimator.update(1, 40f)
        estimator.update(2, 38f)
        val midLap = estimator.update(2, 36f)
        assertEquals(2f, midLap.fuelPerLapLiters!!, 0.001f)
        assertEquals(18f, midLap.lapsRemaining!!, 0.01f)
    }

    @Test
    fun fuelEstimator_lowFuelAlertTriggersAtReserveLaps() {
        val estimator = FuelEstimator(reserveLaps = 2f)
        estimator.update(1, 40f)
        estimator.update(2, 30f)
        val beforeReserve = estimator.update(3, 15f) // perLap 12, 1.25 laps left
        assertTrue(beforeReserve.lowFuelAlert)
        assertEquals(12f, beforeReserve.fuelPerLapLiters!!, 0.001f)
        assertEquals(1.25f, beforeReserve.lapsRemaining!!, 0.01f)
    }

    @Test
    fun fuelEstimator_lowFuelAlertWithoutPerLapUsesLitersThreshold() {
        val estimator = FuelEstimator()
        val estimate = estimator.update(1, 4f)
        assertTrue(estimate.lowFuelAlert)
        assertNull(estimate.lapsRemaining)
    }

    @Test
    fun fuelEstimator_refuelKeepsLearnedConsumption() {
        val estimator = FuelEstimator()
        estimator.update(1, 40f)
        estimator.update(2, 35f) // 5 L/lap
        estimator.update(2, 55f) // refuel mid-race
        val afterRefuel = estimator.update(3, 50f)
        assertEquals(5f, afterRefuel.fuelPerLapLiters!!, 0.001f)
        assertEquals(10f, afterRefuel.lapsRemaining!!, 0.01f)
    }

    @Test
    fun fuelEstimator_sessionResetClearsConsumption() {
        val estimator = FuelEstimator()
        estimator.update(5, 30f)
        estimator.update(6, 28f)
        estimator.update(1, 40f) // lap counter reset
        assertEquals(0f, estimator.fuelPerLapLiters, 0f)
        val next = estimator.update(2, 38f)
        assertEquals(2f, next.fuelPerLapLiters!!, 0.001f)
    }

    @Test
    fun fuelEstimator_missingFuelYieldsNulls() {
        val estimator = FuelEstimator()
        estimator.update(1, 40f)
        estimator.update(2, 38f)
        val missing = estimator.update(3, null)
        assertNull(missing.fuelLiters)
        assertNull(missing.lapsRemaining)
        assertFalse(missing.lowFuelAlert)
        assertEquals(2f, missing.fuelPerLapLiters!!, 0.001f)
    }

    // ── Lap delta tracker ───────────────────────────────────────────────────

    @Test
    fun lapDelta_firstLapSetsPersonalBestWithZeroDelta() {
        val tracker = LapDeltaTracker()
        val result = tracker.recordLap(90_000L)!!
        assertEquals(90_000L, result.personalBestMs)
        assertEquals(0L, result.deltaMs)
        assertTrue(result.isNewPersonalBest)
        assertEquals(0L, tracker.lastLapDeltaMs!!)
    }

    @Test
    fun lapDelta_fasterLapNegativeDeltaAndNewBest() {
        val tracker = LapDeltaTracker()
        tracker.recordLap(90_000L)
        val result = tracker.recordLap(88_500L)!!
        assertEquals(-1_500L, result.deltaMs)
        assertEquals(88_500L, result.personalBestMs)
        assertTrue(result.isNewPersonalBest)
    }

    @Test
    fun lapDelta_slowerLapPositiveDeltaKeepsBest() {
        val tracker = LapDeltaTracker()
        tracker.recordLap(90_000L)
        tracker.recordLap(88_500L)
        val result = tracker.recordLap(90_200L)!!
        assertEquals(1_700L, result.deltaMs)
        assertEquals(88_500L, result.personalBestMs)
        assertFalse(result.isNewPersonalBest)
    }

    @Test
    fun lapDelta_invalidLapIgnored() {
        val tracker = LapDeltaTracker()
        assertNull(tracker.recordLap(0L))
        assertNull(tracker.recordLap(-10L))
        assertEquals(0L, tracker.personalBestLapMs)
    }

    @Test
    fun lapDelta_sectorDeltasAgainstBestSector() {
        val tracker = LapDeltaTracker(maxSectors = 3)
        assertEquals(0L, tracker.recordSector(0, 30_000L)!!)
        assertEquals(-500L, tracker.recordSector(0, 29_500L)!!)
        assertEquals(600L, tracker.recordSector(0, 30_100L)!!)
        assertEquals(listOf(600L, 0L, 0L), tracker.sectorDeltasMs)
    }

    @Test
    fun lapDelta_invalidSectorIgnored() {
        val tracker = LapDeltaTracker(maxSectors = 3)
        assertNull(tracker.recordSector(-1, 30_000L))
        assertNull(tracker.recordSector(3, 30_000L))
        assertNull(tracker.recordSector(0, 0L))
    }

    @Test
    fun lapDelta_syncPersonalBestNeverRegresses() {
        val tracker = LapDeltaTracker()
        tracker.syncPersonalBest(90_000L)
        assertEquals(90_000L, tracker.personalBestLapMs)
        tracker.syncPersonalBest(92_000L)
        assertEquals(90_000L, tracker.personalBestLapMs)
        tracker.syncPersonalBest(85_000L)
        assertEquals(85_000L, tracker.personalBestLapMs)
        tracker.syncPersonalBest(0L)
        assertEquals(85_000L, tracker.personalBestLapMs)
    }

    @Test
    fun lapDelta_resetClearsAllState() {
        val tracker = LapDeltaTracker()
        tracker.recordLap(90_000L)
        tracker.recordSector(0, 30_000L)
        tracker.reset()
        assertEquals(0L, tracker.personalBestLapMs)
        assertNull(tracker.lastLapDeltaMs)
        assertTrue(tracker.sectorDeltasMs.all { it == 0L })
    }

    // ── Generic JSON decoder ────────────────────────────────────────────────

    @Test
    fun genericJson_decodesAllFields() {
        val json = """
            {
              "speedKmh": 123.5,
              "rpm": 6500,
              "maxRpm": 9000,
              "gear": 4,
              "throttle": 0.6,
              "brake": 0.1,
              "clutch": 0.05,
              "steer": -0.2,
              "fuelLiters": 12.5,
              "gForceLat": 0.8,
              "gForceLon": -0.6,
              "tireTempsC": [60, 85, 100, 130],
              "currentLapMs": 45000,
              "lastLapMs": 89500,
              "bestLapMs": 88000,
              "lapNumber": 2,
              "drs": true,
              "revLightsPercent": 55,
              "unknownField": "ignored"
            }
        """.trimIndent()
        val snapshot = GenericJsonTelemetryDecoder.decode(json)!!
        assertEquals(SimTelemetryFormat.GENERIC_JSON, snapshot.format)
        assertEquals(123.5f, snapshot.speedKmh, 0.001f)
        assertEquals(6500f, snapshot.rpm, 0.001f)
        assertEquals(9000f, snapshot.maxRpm, 0.001f)
        assertEquals(4, snapshot.gear)
        assertEquals(0.6f, snapshot.throttle, 0.001f)
        assertEquals(-0.2f, snapshot.steer, 0.001f)
        assertEquals(12.5f, snapshot.fuelLiters!!, 0.001f)
        assertEquals(listOf(60f, 85f, 100f, 130f), snapshot.tireTempsC)
        assertEquals(45_000L, snapshot.currentLapMs)
        assertEquals(89_500L, snapshot.lastLapMs)
        assertEquals(88_000L, snapshot.bestLapMs)
        assertEquals(2, snapshot.lapNumber)
        assertTrue(snapshot.drs)
        assertEquals(55, snapshot.revLightsPercent)
    }

    @Test
    fun genericJson_rejectsMalformedPayload() {
        assertNull(GenericJsonTelemetryDecoder.decode(""))
        assertNull(GenericJsonTelemetryDecoder.decode("   "))
        assertNull(GenericJsonTelemetryDecoder.decode("{not-json"))
        assertNull(GenericJsonTelemetryDecoder.decode("[]"))
    }

    // ── Engine integration ──────────────────────────────────────────────────

    @Test
    fun engine_initialStateIsDisconnectedAndIdle() {
        val h = Harness()
        assertFalse(h.state.connected)
        assertEquals(0L, h.state.packetCount)
        assertEquals(0L, h.state.malformedPacketCount)
        assertEquals(ShiftLightStage.OFF, h.state.shiftLights.stage)
        assertEquals(h.state, h.engine.current)
    }

    @Test
    fun engine_ingestForza_updatesStateAndCounters() {
        val h = Harness()
        h.now = 5_000L
        assertTrue(h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket()))
        val s = h.state
        assertTrue(s.connected)
        assertEquals(SimTelemetryFormat.FORZA_DATA_OUT, s.format)
        assertEquals(1L, s.packetCount)
        assertEquals(0L, s.malformedPacketCount)
        assertEquals(5_000L, s.lastPacketAtMillis!!)
        assertEquals(108f, s.speedKmh, 0.01f)
        assertEquals("4", s.gearLabel)
        assertTrue(s.isRaceOn)
        assertEquals(h.state, h.engine.current)
    }

    @Test
    fun engine_malformedPacketIncrementsCounterWithoutOverwritingTelemetry() {
        val h = Harness()
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(rpm = 6000f, velX = 20f))
        val goodSpeed = h.state.speedKmh
        assertFalse(h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, ByteArray(12)))
        assertEquals(1L, h.state.malformedPacketCount)
        assertEquals(1L, h.state.packetCount)
        assertEquals(goodSpeed, h.state.speedKmh, 0.01f)
        assertEquals(6000f, h.state.rpm, 0.01f)
        assertNotNull(h.state.lastError)
    }

    @Test
    fun engine_assettoCorsaHandshakeAndBinaryPacket() {
        val h = Harness()
        val handshake = """{"type":"handshake","identify":"BloodAura"}""".toByteArray()
        assertTrue(h.engine.ingestPacket(SimTelemetryFormat.ASSETTO_CORSA_UDP, handshake))
        assertTrue(h.state.connected)
        assertTrue(h.state.handshakeReceived)
        assertEquals(1L, h.state.packetCount)

        assertTrue(h.engine.ingestPacket(SimTelemetryFormat.ASSETTO_CORSA_UDP, acPacket(gear = 5, speedKmh = 195)))
        assertEquals(SimTelemetryFormat.ASSETTO_CORSA_UDP, h.state.format)
        assertEquals(195f, h.state.speedKmh, 0.01f)
        assertEquals("4", h.state.gearLabel)
        assertEquals(8000f, h.state.maxRpm, 0.01f)
        assertEquals(6500f / 8000f, h.state.shiftLights.rpmFraction, 0.001f)
        assertEquals(ShiftLightStage.GREEN, h.state.shiftLights.stage)
        assertTrue(h.state.handshakeReceived)
        assertEquals(2L, h.state.packetCount)
    }

    @Test
    fun engine_assettoCorsaExtendedMaxRpmDrivesShiftLights() {
        val h = Harness()
        h.engine.ingestPacket(
            SimTelemetryFormat.ASSETTO_CORSA_UDP,
            acPacket(rpm = 7000, maxRpm = 10_000f),
        )
        assertEquals(10_000f, h.state.maxRpm, 0.01f)
        assertEquals(ShiftLightStage.GREEN, h.state.shiftLights.stage)
    }

    @Test
    fun engine_f1Packet_carriesPacketYearAndFallbackMaxRpm() {
        val h = Harness()
        assertTrue(h.engine.ingestPacket(SimTelemetryFormat.F1_EA_UDP, f1Packet(rpm = 14_000)))
        val s = h.state
        assertEquals(SimTelemetryFormat.F1_EA_UDP, s.format)
        assertEquals(2024, s.packetFormatYear!!)
        assertEquals(24, s.gameYear!!)
        assertEquals(15_000f, s.maxRpm, 0.01f)
        assertEquals(14_000f / 15_000f, s.shiftLights.rpmFraction, 0.001f)
        assertEquals(ShiftLightStage.AMBER, s.shiftLights.stage)
        assertNull(s.fuelLiters)
        assertEquals("5", s.gearLabel)
    }

    @Test
    fun engine_f1HighRpm_triggersCrimsonFlash() {
        val h = Harness()
        h.engine.ingestPacket(SimTelemetryFormat.F1_EA_UDP, f1Packet(rpm = 14_600, drs = 1))
        assertEquals(ShiftLightStage.CRIMSON_FLASH, h.state.shiftLights.stage)
        assertEquals(15, h.state.shiftLights.ledsLit)
        assertTrue(h.state.drs)
        assertTrue(h.state.shiftLights.flashOn)
    }

    @Test
    fun engine_shiftFlashTogglesWithClock() {
        val h = Harness()
        val highRpm = forzaPacket(rpm = 7900f, maxRpm = 8000f)
        h.now = 0L
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, highRpm)
        assertTrue(h.state.shiftLights.flashOn)
        h.now = 90L
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, highRpm)
        assertFalse(h.state.shiftLights.flashOn)
        h.now = 180L
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, highRpm)
        assertTrue(h.state.shiftLights.flashOn)
    }

    @Test
    fun engine_tireStates_fromForzaPacket() {
        val h = Harness()
        // 140F=60C COLD, 176F=80C OPTIMAL, 221F=105C HOT, 248F=120C OVERHEATING
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(tireF = floatArrayOf(140f, 176f, 221f, 248f)),
        )
        val s = h.state
        assertEquals(
            listOf(
                TireThermalState.COLD,
                TireThermalState.OPTIMAL,
                TireThermalState.HOT,
                TireThermalState.OVERHEATING,
            ),
            s.tireStates,
        )
        assertEquals(4, s.tireTempsC.size)
        assertEquals(60f, s.tireTempC(TireCorner.FL)!!, 0.01f)
        assertEquals(120f, s.tireTempC(TireCorner.RR)!!, 0.01f)
        assertEquals(TireThermalState.OPTIMAL, s.tireState(TireCorner.FR)!!)
        assertEquals(2, s.hotTireCount)
        assertTrue(s.hasOverheatingTire)
    }

    @Test
    fun engine_tireStates_fromF1Packet() {
        val h = Harness()
        h.engine.ingestPacket(
            SimTelemetryFormat.F1_EA_UDP,
            f1Packet(tires = intArrayOf(85, 90, 100, 115)),
        )
        val s = h.state
        assertEquals(TireThermalState.OPTIMAL, s.tireState(TireCorner.FL)!!)
        assertEquals(TireThermalState.OPTIMAL, s.tireState(TireCorner.FR)!!)
        assertEquals(TireThermalState.HOT, s.tireState(TireCorner.RL)!!)
        assertEquals(TireThermalState.OVERHEATING, s.tireState(TireCorner.RR)!!)
        assertTrue(s.hasOverheatingTire)
    }

    @Test
    fun engine_gForceBall_computesMagnitudeAndAngle() {
        val h = Harness()
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(accelX = 1f, accelY = -1f),
        )
        val ball = h.state.gForceBall
        assertEquals(1f, ball.lateralG, 0.001f)
        assertEquals(-1f, ball.longitudinalG, 0.001f)
        assertEquals(sqrt(2f), ball.magnitudeG, 0.01f)
        assertEquals(135f, ball.angleDegrees, 0.1f)
    }

    @Test
    fun engine_fuelEstimateTracksLapConsumption() {
        val h = Harness(tankCapacityLiters = 50f)
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 1, fuel = 0.8f, lastLap = 0f, bestLap = 0f),
        )
        assertEquals(40f, h.state.fuelLiters!!, 0.01f)
        assertNull(h.state.fuelPerLapLiters)

        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 2, fuel = 0.74f, lastLap = 92.5f, bestLap = 92.5f),
        )
        assertEquals(37f, h.state.fuelLiters!!, 0.01f)
        assertEquals(3f, h.state.fuelPerLapLiters!!, 0.001f)
        assertEquals(37f / 3f, h.state.lapsRemaining!!, 0.01f)
        assertFalse(h.state.lowFuelAlert)
    }

    @Test
    fun engine_lowFuelAlertIntegratesWithForzaPackets() {
        val h = Harness(tankCapacityLiters = 50f, reserveLaps = 15f)
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 1, fuel = 0.8f, lastLap = 0f, bestLap = 0f),
        )
        // 40L -> 37L over one lap: 3L/lap, ~12.3 laps remaining (reserve = 15 laps).
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 2, fuel = 0.74f, lastLap = 90f, bestLap = 90f),
        )
        assertEquals(3f, h.state.fuelPerLapLiters!!, 0.001f)
        assertEquals(37f / 3f, h.state.lapsRemaining!!, 0.01f)
        assertTrue(h.state.lowFuelAlert)
    }

    @Test
    fun engine_lapDeltaTracksPersonalBestAcrossLaps() {
        val h = Harness()
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 1, lastLap = 0f, bestLap = 0f, currentLap = 0f),
        )
        assertNull(h.state.lapDeltaMs)
        assertEquals(0L, h.state.personalBestLapMs)

        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(lapNumber = 2, lastLap = 92.5f, bestLap = 92.5f, currentLap = 0f))
        assertEquals(0L, h.state.lapDeltaMs!!)
        assertEquals(92_500L, h.state.personalBestLapMs)

        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(lapNumber = 3, lastLap = 91.2f, bestLap = 91.2f, currentLap = 0f))
        assertEquals(-1_300L, h.state.lapDeltaMs!!)
        assertEquals(91_200L, h.state.personalBestLapMs)

        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(lapNumber = 4, lastLap = 93.0f, bestLap = 91.2f, currentLap = 0f))
        assertEquals(1_800L, h.state.lapDeltaMs!!)
        assertEquals(91_200L, h.state.personalBestLapMs)
        assertEquals(4, h.state.lapNumber)
    }

    @Test
    fun engine_lapDeltaFallsBackToPreviousCurrentLapWhenLastLapMissing() {
        val h = Harness()
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 1, lastLap = 0f, bestLap = 0f, currentLap = 0f),
        )
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 1, lastLap = 0f, bestLap = 0f, currentLap = 95.5f),
        )
        h.engine.ingestPacket(
            SimTelemetryFormat.FORZA_DATA_OUT,
            forzaPacket(lapNumber = 2, lastLap = 0f, bestLap = 0f, currentLap = 10f),
        )
        assertEquals(95_500L, h.state.personalBestLapMs)
        assertEquals(0L, h.state.lapDeltaMs!!)
    }

    @Test
    fun engine_genericJsonIngestWorks() {
        val h = Harness()
        val json = """{"speedKmh":200,"rpm":7200,"maxRpm":9000,"gear":4,"tireTempsC":[85,90,100,115],"fuelLiters":15}"""
        assertTrue(h.engine.ingestPacket(SimTelemetryFormat.GENERIC_JSON, json.toByteArray()))
        assertEquals(200f, h.state.speedKmh, 0.01f)
        assertEquals("3", h.state.gearLabel)
        assertEquals(ShiftLightStage.GREEN, h.state.shiftLights.stage)
        assertEquals(15f, h.state.fuelLiters!!, 0.01f)
        assertEquals(4, h.state.tireStates.size)
        assertTrue(h.state.hasOverheatingTire)
    }

    @Test
    fun engine_malformedJsonIncrementsCounter() {
        val h = Harness()
        assertFalse(h.engine.ingestPacket(SimTelemetryFormat.GENERIC_JSON, ByteArray(0)))
        assertFalse(h.engine.ingestPacket(SimTelemetryFormat.GENERIC_JSON, "{broken".toByteArray()))
        assertEquals(2L, h.state.malformedPacketCount)
        assertEquals(0L, h.state.packetCount)
        assertFalse(h.state.connected)
    }

    @Test
    fun engine_resetClearsSnapshotAndTrackers() {
        val h = Harness()
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(lapNumber = 1, fuel = 0.8f))
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(lapNumber = 2, fuel = 0.74f))
        assertTrue(h.state.connected)
        h.engine.reset()
        assertFalse(h.state.connected)
        assertEquals(0L, h.state.packetCount)
        assertNull(h.state.fuelLiters)
        assertEquals(0L, h.state.personalBestLapMs)
        assertEquals(ShiftLightStage.OFF, h.state.shiftLights.stage)
        // After reset, lap 1 is treated as a fresh baseline again.
        h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(lapNumber = 1, fuel = 0.8f, lastLap = 0f, bestLap = 0f))
        assertNull(h.state.lapDeltaMs)
    }

    @Test
    fun engine_forza311And323PacketsBothAccepted() {
        val h = Harness()
        assertTrue(h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(size = 311, rpm = 6500f)))
        assertEquals(6500f, h.state.rpm, 0.01f)
        assertTrue(h.engine.ingestPacket(SimTelemetryFormat.FORZA_DATA_OUT, forzaPacket(size = 323, rpm = 7000f)))
        assertEquals(7000f, h.state.rpm, 0.01f)
        assertEquals(2L, h.state.packetCount)
    }

    @Test
    fun engine_acEmbeddedBinaryOffsetRejectedAtZero() {
        val h = Harness()
        val packet = acPacket()
        val buffer = ByteArray(2 + packet.size)
        System.arraycopy(packet, 0, buffer, 2, packet.size)
        // Engine expects packets at offset 0; malformed buffer must not crash.
        assertFalse(h.engine.ingestPacket(SimTelemetryFormat.ASSETTO_CORSA_UDP, buffer))
        assertEquals(1L, h.state.malformedPacketCount)
    }
}
