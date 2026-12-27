package com.bloodaura.workspace.fitness

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialFitnessHudTest {

    // ── Binary fixture builders ─────────────────────────────────────────────

    private fun putU16Le(target: MutableList<Byte>, value: Int) {
        target += (value and 0xFF).toByte()
        target += ((value ushr 8) and 0xFF).toByte()
    }

    private fun putU24Le(target: MutableList<Byte>, value: Int) {
        target += (value and 0xFF).toByte()
        target += ((value ushr 8) and 0xFF).toByte()
        target += ((value ushr 16) and 0xFF).toByte()
    }

    private fun hrPacket(
        bpm: Int,
        uint16: Boolean = false,
        sensorContactBits: Int = 0,
        energyKj: Int? = null,
        rrTicks: List<Int> = emptyList(),
        forceRrFlag: Boolean = false,
    ): ByteArray {
        var flags = 0
        if (uint16) flags = flags or BleHeartRateParser.FLAG_HEART_RATE_UINT16
        flags = flags or ((sensorContactBits and 0x03) shl 1)
        if (energyKj != null) flags = flags or BleHeartRateParser.FLAG_ENERGY_EXPENDED
        if (rrTicks.isNotEmpty() || forceRrFlag) flags = flags or BleHeartRateParser.FLAG_RR_INTERVALS
        val bytes = mutableListOf<Byte>()
        bytes += flags.toByte()
        if (uint16) {
            putU16Le(bytes, bpm)
        } else {
            bytes += (bpm and 0xFF).toByte()
        }
        if (energyKj != null) putU16Le(bytes, energyKj)
        for (tick in rrTicks) putU16Le(bytes, tick)
        return bytes.toByteArray()
    }

    private fun bikePacket(
        speedRaw: Int? = null,
        averageSpeedRaw: Int? = null,
        cadenceRaw: Int? = null,
        averageCadenceRaw: Int? = null,
        totalDistanceMeters: Int? = null,
        resistanceRaw: Int? = null,
        powerWatts: Int? = null,
        averagePowerWatts: Int? = null,
        totalEnergyKcal: Int? = null,
        energyPerHourKcal: Int? = null,
        energyPerMinuteKcal: Int? = null,
        heartRateBpm: Int? = null,
        metabolicEquivalentRaw: Int? = null,
        elapsedTimeSeconds: Int? = null,
        remainingTimeSeconds: Int? = null,
    ): ByteArray {
        var flags = 0
        if (speedRaw == null) flags = flags or BleFtmsParser.FLAG_MORE_DATA
        if (averageSpeedRaw != null) flags = flags or BleFtmsParser.FLAG_AVERAGE_SPEED
        if (cadenceRaw != null) flags = flags or BleFtmsParser.FLAG_INSTANTANEOUS_CADENCE
        if (averageCadenceRaw != null) flags = flags or BleFtmsParser.FLAG_AVERAGE_CADENCE
        if (totalDistanceMeters != null) flags = flags or BleFtmsParser.FLAG_TOTAL_DISTANCE
        if (resistanceRaw != null) flags = flags or BleFtmsParser.FLAG_RESISTANCE_LEVEL
        if (powerWatts != null) flags = flags or BleFtmsParser.FLAG_INSTANTANEOUS_POWER
        if (averagePowerWatts != null) flags = flags or BleFtmsParser.FLAG_AVERAGE_POWER
        if (totalEnergyKcal != null) flags = flags or BleFtmsParser.FLAG_TOTAL_ENERGY
        if (energyPerHourKcal != null) flags = flags or BleFtmsParser.FLAG_ENERGY_PER_HOUR
        if (energyPerMinuteKcal != null) flags = flags or BleFtmsParser.FLAG_ENERGY_PER_MINUTE
        if (heartRateBpm != null) flags = flags or BleFtmsParser.FLAG_HEART_RATE
        if (metabolicEquivalentRaw != null) flags = flags or BleFtmsParser.FLAG_METABOLIC_EQUIVALENT
        if (elapsedTimeSeconds != null) flags = flags or BleFtmsParser.FLAG_ELAPSED_TIME
        if (remainingTimeSeconds != null) flags = flags or BleFtmsParser.FLAG_REMAINING_TIME

        val bytes = mutableListOf<Byte>()
        putU16Le(bytes, flags)
        if (speedRaw != null) putU16Le(bytes, speedRaw)
        if (averageSpeedRaw != null) putU16Le(bytes, averageSpeedRaw)
        if (cadenceRaw != null) putU16Le(bytes, cadenceRaw)
        if (averageCadenceRaw != null) putU16Le(bytes, averageCadenceRaw)
        if (totalDistanceMeters != null) putU24Le(bytes, totalDistanceMeters)
        if (resistanceRaw != null) putU16Le(bytes, resistanceRaw and 0xFFFF)
        if (powerWatts != null) putU16Le(bytes, powerWatts and 0xFFFF)
        if (averagePowerWatts != null) putU16Le(bytes, averagePowerWatts and 0xFFFF)
        if (totalEnergyKcal != null) putU16Le(bytes, totalEnergyKcal)
        if (energyPerHourKcal != null) putU16Le(bytes, energyPerHourKcal)
        if (energyPerMinuteKcal != null) bytes += (energyPerMinuteKcal and 0xFF).toByte()
        if (heartRateBpm != null) bytes += (heartRateBpm and 0xFF).toByte()
        if (metabolicEquivalentRaw != null) bytes += (metabolicEquivalentRaw and 0xFF).toByte()
        if (elapsedTimeSeconds != null) putU16Le(bytes, elapsedTimeSeconds)
        if (remainingTimeSeconds != null) putU16Le(bytes, remainingTimeSeconds)
        return bytes.toByteArray()
    }

    private fun planOf(vararg steps: IntervalStep, name: String = "Test Plan"): IntervalWorkoutPlan =
        IntervalWorkoutPlan(
            name = name,
            steps = steps.toList(),
            ftpWatts = 250,
            maxHeartRateBpm = 190,
        )

    private fun workStep(seconds: Int, watts: Int = 240, label: String = "Work") =
        IntervalStep(IntervalKind.WORK, seconds, targetPowerWatts = watts, label = label)

    // ── BLE 0x2A37 Heart Rate Measurement parser ────────────────────────────

    @Test
    fun hrParser_parses8BitBpmWithoutOptionalFields() {
        val parsed = BleHeartRateParser.parse(hrPacket(bpm = 72))
        assertNotNull(parsed)
        assertEquals(72, parsed!!.bpm)
        assertFalse(parsed.isUint16BpmFormat)
        assertFalse(parsed.sensorContactSupported)
        assertNull(parsed.sensorContactDetected)
        assertNull(parsed.energyExpendedKj)
        assertTrue(parsed.rrIntervalsMs.isEmpty())
        assertNull(parsed.meanRrIntervalMs)
    }

    @Test
    fun hrParser_parses8BitMaximumValue255() {
        val parsed = BleHeartRateParser.parse(byteArrayOf(0x00, 0xFF.toByte()))
        assertEquals(255, parsed!!.bpm)
    }

    @Test
    fun hrParser_parses16BitLittleEndianBpm() {
        val parsed = BleHeartRateParser.parse(hrPacket(bpm = 300, uint16 = true))
        assertNotNull(parsed)
        assertEquals(300, parsed!!.bpm)
        assertTrue(parsed.isUint16BpmFormat)
        assertEquals(0x2C, hrPacket(bpm = 300, uint16 = true)[1].toInt() and 0xFF)
        assertEquals(0x01, hrPacket(bpm = 300, uint16 = true)[2].toInt() and 0xFF)
    }

    @Test
    fun hrParser_decodesSensorContactNotSupported() {
        val parsed = BleHeartRateParser.parse(hrPacket(bpm = 80, sensorContactBits = 1))
        assertFalse(parsed!!.sensorContactSupported)
        assertNull(parsed.sensorContactDetected)
    }

    @Test
    fun hrParser_decodesSensorContactSupportedButNotDetected() {
        val parsed = BleHeartRateParser.parse(hrPacket(bpm = 80, sensorContactBits = 2))
        assertTrue(parsed!!.sensorContactSupported)
        assertEquals(false, parsed.sensorContactDetected)
    }

    @Test
    fun hrParser_decodesSensorContactDetected() {
        val parsed = BleHeartRateParser.parse(hrPacket(bpm = 80, sensorContactBits = 3))
        assertTrue(parsed!!.sensorContactSupported)
        assertEquals(true, parsed.sensorContactDetected)
    }

    @Test
    fun hrParser_decodesEnergyExpendedLittleEndian() {
        val parsed = BleHeartRateParser.parse(hrPacket(bpm = 110, energyKj = 0x1234))
        assertEquals(0x1234, parsed!!.energyExpendedKj)
    }

    @Test
    fun hrParser_convertsRrTicksAt1024HzToMilliseconds() {
        val parsed = BleHeartRateParser.parse(hrPacket(bpm = 90, rrTicks = listOf(1024, 512, 768)))
        assertEquals(3, parsed!!.rrCount)
        assertEquals(1000.0, parsed.rrIntervalsMs[0], 1e-9)
        assertEquals(500.0, parsed.rrIntervalsMs[1], 1e-9)
        assertEquals(750.0, parsed.rrIntervalsMs[2], 1e-9)
        assertEquals(750.0, parsed.meanRrIntervalMs!!, 0.001)
    }

    @Test
    fun hrParser_parsesAllFieldsCombinedAtCorrectOffsets() {
        val packet = hrPacket(
            bpm = 1000,
            uint16 = true,
            sensorContactBits = 3,
            energyKj = 400,
            rrTicks = listOf(1024, 1536),
        )
        val parsed = BleHeartRateParser.parse(packet)!!
        assertEquals(1000, parsed.bpm)
        assertTrue(parsed.sensorContactSupported)
        assertEquals(true, parsed.sensorContactDetected)
        assertEquals(400, parsed.energyExpendedKj)
        assertEquals(listOf(1000.0, 1500.0), parsed.rrIntervalsMs)
    }

    @Test
    fun hrParser_rejectsEmptyAndSingleBytePayloads() {
        assertNull(BleHeartRateParser.parse(ByteArray(0)))
        assertNull(BleHeartRateParser.parse(byteArrayOf(0x00)))
    }

    @Test
    fun hrParser_rejectsTruncated16BitBpm() {
        assertNull(BleHeartRateParser.parse(byteArrayOf(0x01, 0x2C)))
    }

    @Test
    fun hrParser_rejectsTruncatedEnergyField() {
        assertNull(BleHeartRateParser.parse(byteArrayOf(0x08, 0x48, 0x01)))
    }

    @Test
    fun hrParser_rejectsRrFlagWithoutCompletePair() {
        assertNull(BleHeartRateParser.parse(byteArrayOf(0x10, 0x48)))
        assertNull(BleHeartRateParser.parse(byteArrayOf(0x10, 0x48, 0x00, 0x04, 0x01)))
    }

    @Test
    fun hrParser_rejectsRrFlagWithOddTrailingByte() {
        val bytes = byteArrayOf(0x10, 0x48, 0x00, 0x04, 0x01)
        assertNull(BleHeartRateParser.parse(bytes))
    }

    @Test
    fun hrParser_accepts8BitBpmWithExtraTrailingBytesWithoutRrFlag() {
        val parsed = BleHeartRateParser.parse(byteArrayOf(0x00, 0x46, 0x7F))
        assertEquals(70, parsed!!.bpm)
        assertTrue(parsed.rrIntervalsMs.isEmpty())
    }

    // ── BLE 0x2AD2 FTMS Indoor Bike Data parser ─────────────────────────────

    @Test
    fun ftmsParser_parsesInstantaneousSpeedOnly() {
        val parsed = BleFtmsParser.parseIndoorBikeData(bikePacket(speedRaw = 2550))
        assertNotNull(parsed)
        assertEquals(25.5f, parsed!!.instantaneousSpeedKmh!!, 1e-4f)
        assertNull(parsed.instantaneousCadenceRpm)
        assertNull(parsed.instantaneousPowerWatts)
        assertFalse(parsed.moreData)
        assertTrue(parsed.hasInstantaneousSpeed)
    }

    @Test
    fun ftmsParser_moreDataFlagOmitsSpeedField() {
        val parsed = BleFtmsParser.parseIndoorBikeData(byteArrayOf(0x01, 0x00))
        assertNotNull(parsed)
        assertTrue(parsed!!.moreData)
        assertNull(parsed.instantaneousSpeedKmh)
        assertNull(parsed.instantaneousPowerWatts)
        assertNull(parsed.instantaneousCadenceRpm)
    }

    @Test
    fun ftmsParser_parsesCadenceAtHalfRpmResolution() {
        val parsed = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = 2500, cadenceRaw = 181),
        )!!
        assertEquals(25.0f, parsed.instantaneousSpeedKmh!!, 1e-4f)
        assertEquals(90.5f, parsed.instantaneousCadenceRpm!!, 1e-4f)
        assertTrue(parsed.hasCadence)
    }

    @Test
    fun ftmsParser_parsesInstantaneousPowerWatts() {
        val parsed = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = 3000, powerWatts = 240),
        )!!
        assertEquals(240, parsed.instantaneousPowerWatts)
        assertTrue(parsed.hasPower)
        assertNull(parsed.instantaneousCadenceRpm)
    }

    @Test
    fun ftmsParser_parsesCombinedSpeedCadenceAndPower() {
        val parsed = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = 3456, cadenceRaw = 182, powerWatts = 317),
        )!!
        assertEquals(34.56f, parsed.instantaneousSpeedKmh!!, 1e-4f)
        assertEquals(91.0f, parsed.instantaneousCadenceRpm!!, 1e-4f)
        assertEquals(317, parsed.instantaneousPowerWatts)
    }

    @Test
    fun ftmsParser_decodesSignedNegativePower() {
        val parsed = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = 100, powerWatts = -20),
        )!!
        assertEquals(-20, parsed.instantaneousPowerWatts)
    }

    @Test
    fun ftmsParser_decodesResistanceLevelWithSignAndTenths() {
        val positive = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = 100, resistanceRaw = 125),
        )!!
        val negative = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = 100, resistanceRaw = -55),
        )!!
        assertEquals(12.5f, positive.resistanceLevel!!, 1e-4f)
        assertEquals(-5.5f, negative.resistanceLevel!!, 1e-4f)
    }

    @Test
    fun ftmsParser_decodes24BitLittleEndianTotalDistance() {
        val parsed = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = 100, totalDistanceMeters = 0x0ABCDE),
        )!!
        assertEquals(0x0ABCDE, parsed.totalDistanceMeters)
    }

    @Test
    fun ftmsParser_parsesAllFieldsFixture() {
        val parsed = BleFtmsParser.parseIndoorBikeData(
            bikePacket(
                speedRaw = 3210,
                averageSpeedRaw = 2850,
                cadenceRaw = 176,
                averageCadenceRaw = 170,
                totalDistanceMeters = 123456,
                resistanceRaw = 85,
                powerWatts = 240,
                averagePowerWatts = 228,
                totalEnergyKcal = 350,
                energyPerHourKcal = 600,
                energyPerMinuteKcal = 10,
                heartRateBpm = 142,
                metabolicEquivalentRaw = 75,
                elapsedTimeSeconds = 1800,
                remainingTimeSeconds = 600,
            ),
        )!!
        assertEquals(32.10f, parsed.instantaneousSpeedKmh!!, 1e-3f)
        assertEquals(28.50f, parsed.averageSpeedKmh!!, 1e-3f)
        assertEquals(88.0f, parsed.instantaneousCadenceRpm!!, 1e-3f)
        assertEquals(85.0f, parsed.averageCadenceRpm!!, 1e-3f)
        assertEquals(123456, parsed.totalDistanceMeters)
        assertEquals(8.5f, parsed.resistanceLevel!!, 1e-4f)
        assertEquals(240, parsed.instantaneousPowerWatts)
        assertEquals(228, parsed.averagePowerWatts)
        assertEquals(350, parsed.totalEnergyKcal)
        assertEquals(600, parsed.energyPerHourKcal)
        assertEquals(10, parsed.energyPerMinuteKcal)
        assertEquals(142, parsed.heartRateBpm)
        assertEquals(7.5f, parsed.metabolicEquivalent!!, 1e-4f)
        assertEquals(1800, parsed.elapsedTimeSeconds)
        assertEquals(600, parsed.remainingTimeSeconds)
    }

    @Test
    fun ftmsParser_moreDataWithPowerOnlyStillParsesPower() {
        val parsed = BleFtmsParser.parseIndoorBikeData(
            bikePacket(speedRaw = null, cadenceRaw = 160, powerWatts = 180),
        )!!
        assertTrue(parsed.moreData)
        assertNull(parsed.instantaneousSpeedKmh)
        assertEquals(80.0f, parsed.instantaneousCadenceRpm!!, 1e-4f)
        assertEquals(180, parsed.instantaneousPowerWatts)
    }

    @Test
    fun ftmsParser_rejectsEmptyAndSingleBytePayloads() {
        assertNull(BleFtmsParser.parseIndoorBikeData(ByteArray(0)))
        assertNull(BleFtmsParser.parseIndoorBikeData(byteArrayOf(0x00)))
    }

    @Test
    fun ftmsParser_rejectsTruncatedFlaggedFields() {
        // Speed flagged present but only one byte available.
        assertNull(BleFtmsParser.parseIndoorBikeData(byteArrayOf(0x00, 0x00, 0x2C)))
        // Cadence flagged but missing.
        assertNull(BleFtmsParser.parseIndoorBikeData(byteArrayOf(0x04, 0x00, 0x00, 0x00)))
        // Power flagged but missing.
        assertNull(BleFtmsParser.parseIndoorBikeData(byteArrayOf(0x40, 0x00)))
        // Total distance (24-bit) flagged with only two bytes.
        assertNull(
            BleFtmsParser.parseIndoorBikeData(
                byteArrayOf(0x10, 0x00, 0x01, 0x02),
            ),
        )
        // Heart rate byte flagged but absent.
        assertNull(
            BleFtmsParser.parseIndoorBikeData(
                byteArrayOf(0x01, 0x08),
            ),
        )
    }

    @Test
    fun ftmsParser_lowLevelReadersAreBoundsChecked() {
        val data = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        assertEquals(0xFFFFFF, BleFtmsParser.readU24Le(data, 0))
        assertNull(BleFtmsParser.readU24Le(data, 1))
        assertNull(BleFtmsParser.readU16Le(data, 2))
        assertNull(BleFtmsParser.readS16Le(data, 2))
        assertNull(BleFtmsParser.readU8(data, 3))
        assertNull(BleFtmsParser.readU16Le(data, -1))
    }

    // ── Five-zone heart-rate & seven-zone FTP power engine ──────────────────

    @Test
    fun heartRateZones_classifyExactPercentBoundariesAt190Max() {
        assertEquals(HeartRateZone.Z1_RECOVERY, HeartRateZone.forBpm(113, 190))
        assertEquals(HeartRateZone.Z2_ENDURANCE, HeartRateZone.forBpm(114, 190))
        assertEquals(HeartRateZone.Z3_TEMPO, HeartRateZone.forBpm(133, 190))
        assertEquals(HeartRateZone.Z4_THRESHOLD, HeartRateZone.forBpm(152, 190))
        assertEquals(HeartRateZone.Z5_VO2MAX, HeartRateZone.forBpm(171, 190))
        assertEquals(HeartRateZone.Z5_VO2MAX, HeartRateZone.forBpm(205, 190))
    }

    @Test
    fun heartRateZones_supportCustomMaxHeartRate() {
        assertEquals(HeartRateZone.Z1_RECOVERY, HeartRateZone.forBpm(119, 200))
        assertEquals(HeartRateZone.Z2_ENDURANCE, HeartRateZone.forBpm(120, 200))
        assertEquals(HeartRateZone.Z3_TEMPO, HeartRateZone.forBpm(140, 200))
        assertEquals(HeartRateZone.Z4_THRESHOLD, HeartRateZone.forBpm(160, 200))
        assertEquals(HeartRateZone.Z5_VO2MAX, HeartRateZone.forBpm(180, 200))
    }

    @Test
    fun heartRateZones_handleNonPositiveMaxAndBpmSafely() {
        assertEquals(HeartRateZone.Z5_VO2MAX, HeartRateZone.forBpm(120, 0))
        assertEquals(HeartRateZone.Z1_RECOVERY, HeartRateZone.forBpm(-5, 190))
        assertEquals(0f, FitnessZoneEngine.heartRatePercentOfMax(150, 0), 1e-6f)
        assertEquals(50f, FitnessZoneEngine.heartRatePercentOfMax(95, 190), 1e-4f)
    }

    @Test
    fun powerZones_classifyAllSevenCogganBands() {
        assertEquals(PowerZone.Z1_RECOVERY, PowerZone.forWatts(137, 250))
        assertEquals(PowerZone.Z2_ENDURANCE, PowerZone.forWatts(138, 250))
        assertEquals(PowerZone.Z3_TEMPO, PowerZone.forWatts(188, 250))
        assertEquals(PowerZone.Z4_THRESHOLD, PowerZone.forWatts(225, 250))
        assertEquals(PowerZone.Z5_VO2MAX, PowerZone.forWatts(263, 250))
        assertEquals(PowerZone.Z6_ANAEROBIC, PowerZone.forWatts(300, 250))
        assertEquals(PowerZone.Z6_ANAEROBIC, PowerZone.forWatts(374, 250))
        assertEquals(PowerZone.Z7_NEUROMUSCULAR, PowerZone.forWatts(375, 250))
        assertEquals(PowerZone.Z7_NEUROMUSCULAR, PowerZone.forWatts(500, 250))
    }

    @Test
    fun powerZones_boundariesBetweenAdjacentZonesRespectIntegerPercent() {
        assertEquals(PowerZone.Z2_ENDURANCE, PowerZone.forWatts(187, 250))
        assertEquals(PowerZone.Z3_TEMPO, PowerZone.forWatts(188, 250))
        assertEquals(PowerZone.Z3_TEMPO, PowerZone.forWatts(224, 250))
        assertEquals(PowerZone.Z4_THRESHOLD, PowerZone.forWatts(225, 250))
        assertEquals(PowerZone.Z4_THRESHOLD, PowerZone.forWatts(262, 250))
        assertEquals(PowerZone.Z5_VO2MAX, PowerZone.forWatts(263, 250))
        assertEquals(PowerZone.Z5_VO2MAX, PowerZone.forWatts(299, 250))
        assertEquals(PowerZone.Z6_ANAEROBIC, PowerZone.forWatts(300, 250))
    }

    @Test
    fun powerZones_supportCustomFtpAndNegativeWatts() {
        assertEquals(PowerZone.Z1_RECOVERY, PowerZone.forWatts(-30, 250))
        assertEquals(PowerZone.Z1_RECOVERY, PowerZone.forWatts(109, 200))
        assertEquals(PowerZone.Z2_ENDURANCE, PowerZone.forWatts(110, 200))
        assertEquals(PowerZone.Z4_THRESHOLD, PowerZone.forWatts(200, 200))
        assertEquals(PowerZone.Z7_NEUROMUSCULAR, PowerZone.forWatts(300, 200))
        assertEquals(0f, FitnessZoneEngine.powerPercentOfFtp(200, 0), 1e-6f)
        assertEquals(120f, FitnessZoneEngine.powerPercentOfFtp(300, 250), 1e-4f)
    }

    @Test
    fun zoneGlows_useAdditiveOpticsAndZoneAccentColors() {
        val hrGlow = FitnessZoneEngine.heartRateGlow(HeartRateZone.Z5_VO2MAX)
        val powerGlow = FitnessZoneEngine.powerGlow(PowerZone.Z7_NEUROMUSCULAR)
        assertEquals(0xFFFF3B5CL, hrGlow.colorArgb)
        assertEquals(HeartRateZone.Z5_VO2MAX.glowAlpha, hrGlow.alpha, 1e-6f)
        assertEquals(HeartRateZone.Z5_VO2MAX.pulseHz, hrGlow.pulseHz, 1e-6f)
        assertTrue(hrGlow.additive)
        assertEquals(0xFFA78BFAL, powerGlow.colorArgb)
        assertTrue(powerGlow.additive)
        assertTrue(PowerZone.Z7_NEUROMUSCULAR.pulseHz > HeartRateZone.Z1_RECOVERY.pulseHz)
    }

    // ── Engine initial state, overlay & session control ─────────────────────

    @Test
    fun initialState_isIdleWithUpperPeripheralOverlayDefaults() {
        val engine = SpatialFitnessHudEngine()
        val state = engine.state.value
        assertEquals(WorkoutStatus.IDLE, state.status)
        assertEquals(CardioMachine.INDOOR_BIKE, state.machine)
        assertNull(state.plan)
        assertNull(state.summary)
        assertEquals(-1, state.currentStepIndex)
        assertNull(state.currentStep)
        assertNull(state.hrZone)
        assertNull(state.powerZone)
        assertNull(state.heartRateBpm)
        assertNull(state.powerWatts)
        assertEquals(0f, state.totalDistanceMeters, 1e-6f)
        assertEquals(180f, state.overlay.mediaScreenDiagonalInches, 1e-4f)
        assertEquals("16:9", state.overlay.mediaAspectRatio)
        assertEquals(HudAnchor.UPPER_PERIPHERAL, state.overlay.hudAnchor)
        assertTrue(state.overlay.transparentBackground)
        assertTrue(state.overlay.additiveGlowEnabled)
        assertEquals(HeartRateZone.entries.size, state.timeInHrZoneMs.size)
        assertEquals(PowerZone.entries.size, state.timeInPowerZoneMs.size)
        assertTrue(state.voiceCueHistory.isEmpty())
    }

    @Test
    fun startWorkout_defaultHiitBuildsWarmupWorkRestCooldownPlan() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout()
        val state = engine.state.value
        assertEquals(WorkoutStatus.RUNNING, state.status)
        val plan = state.plan!!
        assertEquals("HIIT 30/60 × 4", plan.name)
        assertEquals(10, plan.steps.size)
        assertEquals(IntervalKind.WARMUP, plan.steps.first().kind)
        assertEquals(IntervalKind.COOLDOWN, plan.steps.last().kind)
        assertEquals(4, plan.steps.count { it.kind == IntervalKind.WORK })
        assertEquals(4, plan.steps.count { it.kind == IntervalKind.REST })
        assertEquals(8, plan.steps.count { it.kind == IntervalKind.WORK || it.kind == IntervalKind.REST })
        assertEquals(840_000L, state.totalPlannedMs)
        assertEquals(840_000L, state.totalRemainingMs)
        assertEquals(0, state.currentStepIndex)
        assertEquals(IntervalKind.WARMUP, state.currentIntervalKind)
        assertEquals(300_000L, state.stepRemainingMs)
        val firstCue = state.lastVoiceCue!!
        assertEquals(VoiceCueKind.INTERVAL_START, firstCue.kind)
        assertTrue(firstCue.text.startsWith("Warmup for 300 seconds"))
    }

    @Test
    fun startWorkout_rejectsEmptyPlanAndLeavesEngineIdle() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(IntervalWorkoutPlan(name = "Empty", steps = emptyList()))
        assertEquals(WorkoutStatus.IDLE, engine.state.value.status)
        assertNull(engine.state.value.plan)
        assertTrue(engine.state.value.voiceCueHistory.isEmpty())
    }

    @Test
    fun startWorkout_filtersNonPositiveSteps() {
        val engine = SpatialFitnessHudEngine()
        val plan = IntervalWorkoutPlan(
            name = "Filtered",
            steps = listOf(
                IntervalStep(IntervalKind.WORK, 30, targetPowerWatts = 250),
                IntervalStep(IntervalKind.REST, 0, targetPowerWatts = 100),
                IntervalStep(IntervalKind.REST, -5, targetPowerWatts = 100),
                IntervalStep(IntervalKind.WARMUP, 10, targetPowerWatts = 100),
            ),
        )
        engine.startWorkout(plan)
        val state = engine.state.value
        assertEquals(WorkoutStatus.RUNNING, state.status)
        assertEquals(2, state.plan!!.steps.size)
        assertEquals(40_000L, state.totalPlannedMs)
        assertEquals(IntervalKind.WORK, state.currentStep!!.kind)
    }

    @Test
    fun workIntervalStartEmitsExactNeuTtsPushCue() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout()
        engine.tick(300_000L)
        val state = engine.state.value
        assertEquals(1, state.currentStepIndex)
        assertEquals(IntervalKind.WORK, state.currentStep!!.kind)
        val workCue = state.voiceCueHistory.firstOrNull {
            it.kind == VoiceCueKind.INTERVAL_START && it.text == "30 seconds at 240 watts — push!"
        }
        assertNotNull(workCue)
        assertEquals(1, workCue!!.stepIndex)
        assertEquals(300_000L, workCue.atElapsedMs)
    }

    @Test
    fun pauseAndResumeFreezeAndRestartTheIntervalClock() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.tick(10_000L)
        engine.pauseWorkout()
        assertEquals(WorkoutStatus.PAUSED, engine.state.value.status)
        assertTrue(engine.state.value.isPaused)
        engine.tick(50_000L)
        assertEquals(10_000L, engine.state.value.stepElapsedMs)
        engine.resumeWorkout()
        assertEquals(WorkoutStatus.RUNNING, engine.state.value.status)
        engine.tick(5_000L)
        assertEquals(15_000L, engine.state.value.stepElapsedMs)
        assertEquals(45_000L, engine.state.value.stepRemainingMs)
    }

    @Test
    fun tickIsNoOpWhenIdleOrCompletedOrNonPositiveDelta() {
        val engine = SpatialFitnessHudEngine()
        engine.tick(10_000L)
        assertEquals(WorkoutStatus.IDLE, engine.state.value.status)
        engine.startWorkout(planOf(workStep(5)))
        engine.tick(0L)
        engine.tick(-100L)
        assertEquals(0L, engine.state.value.totalElapsedMs)
        engine.tick(5_000L)
        assertEquals(WorkoutStatus.COMPLETED, engine.state.value.status)
        engine.tick(10_000L)
        assertEquals(5_000L, engine.state.value.totalElapsedMs)
    }

    @Test
    fun finishWorkoutWhenIdleIsNoOpAndWithoutSummary() {
        val engine = SpatialFitnessHudEngine()
        engine.finishWorkout()
        assertEquals(WorkoutStatus.IDLE, engine.state.value.status)
        assertNull(engine.state.value.summary)
    }

    @Test
    fun resetClearsMetricsAndReturnsToIdle() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 3000, cadenceRaw = 180, powerWatts = 240))
        engine.onHeartRateMeasurement(hrPacket(bpm = 150))
        engine.tick(15_000L)
        engine.reset()
        val state = engine.state.value
        assertEquals(WorkoutStatus.IDLE, state.status)
        assertNull(state.plan)
        assertNull(state.summary)
        assertNull(state.heartRateBpm)
        assertNull(state.powerWatts)
        assertEquals(0f, state.totalDistanceMeters, 1e-6f)
        assertEquals(0L, state.totalElapsedMs)
        assertTrue(state.voiceCueHistory.isEmpty())
        assertNull(state.lastVoiceCue)
        assertEquals(0L, state.timeInHrZone(HeartRateZone.Z1_RECOVERY))
    }

    @Test
    fun setMachineUpdatesHudMachineLabel() {
        val engine = SpatialFitnessHudEngine()
        engine.setMachine(CardioMachine.TREADMILL)
        assertEquals(CardioMachine.TREADMILL, engine.state.value.machine)
        assertEquals("Treadmill", engine.state.value.machine.displayName)
        engine.setMachine(CardioMachine.ROWER)
        assertEquals("Rowing", engine.state.value.machine.displayName)
    }

    // ── Engine telemetry ingestion ──────────────────────────────────────────

    @Test
    fun heartRateMeasurementUpdatesBpmZoneGlowAndDetails() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(300)))
        val packet = hrPacket(
            bpm = 160,
            sensorContactBits = 3,
            energyKj = 512,
            rrTicks = listOf(1024, 896),
        )
        val parsed = engine.onHeartRateMeasurement(packet)
        assertNotNull(parsed)
        val state = engine.state.value
        assertEquals(160, state.heartRateBpm)
        assertEquals(HeartRateZone.Z4_THRESHOLD, state.hrZone)
        assertEquals("Z4 Threshold", state.hrZoneLabel)
        assertEquals(0xFFFF8A3DL, state.hrZoneGlow!!.colorArgb)
        assertEquals(true, state.sensorContactDetected)
        assertTrue(state.sensorContactSupported == true)
        assertEquals(512, state.energyExpendedKj)
        assertEquals(listOf(1000.0, 875.0), state.latestRrIntervalsMs)
        assertEquals(1L, state.heartRateSampleCount)
        assertEquals(84.21f, state.heartRatePercentOfMax, 0.05f)
        assertEquals(160, state.maxObservedHeartRateBpm)
        assertEquals(160, state.latestHeartRateMeasurement!!.bpm)
    }

    @Test
    fun heartRateZoneChangesEmitSingleZoneCueOnlyOnTransition() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(300)))
        engine.onHeartRateMeasurement(hrPacket(bpm = 160))
        engine.onHeartRateMeasurement(hrPacket(bpm = 162))
        engine.onHeartRateMeasurement(hrPacket(bpm = 175))
        engine.onHeartRateMeasurement(hrPacket(bpm = 176))
        val zoneCues = engine.state.value.voiceCueHistory.filter { it.kind == VoiceCueKind.ZONE_CHANGE }
        assertEquals(2, zoneCues.size)
        assertEquals("Heart rate Zone 4 — Threshold, 160 bpm.", zoneCues[0].text)
        assertEquals("Heart rate Zone 5 — VO2 Max, 175 bpm.", zoneCues[1].text)
        assertEquals(176, engine.state.value.maxObservedHeartRateBpm)
    }

    @Test
    fun heartRateBeforeStartUpdatesZoneWithoutVoiceCue() {
        val engine = SpatialFitnessHudEngine()
        engine.onHeartRateMeasurement(hrPacket(bpm = 170))
        val state = engine.state.value
        assertEquals(170, state.heartRateBpm)
        assertEquals(HeartRateZone.Z4_THRESHOLD, state.hrZone)
        assertTrue(state.voiceCueHistory.isEmpty())
    }

    @Test
    fun ftmsPacketUpdatesSpeedCadencePowerAndZoneCue() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(300)))
        val parsed = engine.onIndoorBikeData(
            bikePacket(speedRaw = 3456, cadenceRaw = 182, powerWatts = 250),
        )
        assertNotNull(parsed)
        val state = engine.state.value
        assertEquals(34.56f, state.speedKmh, 1e-4f)
        assertEquals(91f, state.cadenceRpm, 1e-4f)
        assertEquals(250, state.powerWatts)
        assertEquals(PowerZone.Z4_THRESHOLD, state.powerZone)
        assertEquals("Z4 Lactate Threshold", state.powerZoneLabel)
        assertEquals(0xFFFB923CL, state.powerZoneGlow!!.colorArgb)
        assertEquals(250, state.maxPowerWatts)
        assertEquals(1L, state.bikeDataSampleCount)
        val powerCue = state.voiceCueHistory.first {
            it.kind == VoiceCueKind.ZONE_CHANGE && it.text.contains("watts")
        }
        assertEquals("Power Zone 4 — Lactate Threshold, 250 watts.", powerCue.text)
    }

    @Test
    fun ftmsMoreDataPacketPreservesPreviousSpeedAndUpdatesPower() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(300)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 3000, cadenceRaw = 180, powerWatts = 200))
        engine.onIndoorBikeData(bikePacket(speedRaw = null, powerWatts = 320))
        val state = engine.state.value
        assertEquals(30f, state.speedKmh, 1e-4f)
        assertEquals(90f, state.cadenceRpm, 1e-4f)
        assertEquals(320, state.powerWatts)
        assertEquals(320, state.maxPowerWatts)
        assertEquals(PowerZone.Z6_ANAEROBIC, state.powerZone)
        assertEquals(2L, state.bikeDataSampleCount)
    }

    @Test
    fun ftmsEmbeddedHeartRateFieldUpdatesHeartRate() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(300)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 200, heartRateBpm = 150))
        val state = engine.state.value
        assertEquals(150, state.heartRateBpm)
        assertEquals(HeartRateZone.Z3_TEMPO, state.hrZone)
        assertEquals(1L, state.heartRateSampleCount)
    }

    @Test
    fun malformedBlePacketsIncrementCounterAndReturnNull() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(300)))
        val hr = engine.onHeartRateMeasurement(byteArrayOf(0x00))
        val bike = engine.onIndoorBikeData(byteArrayOf(0x00, 0x00, 0x01))
        assertNull(hr)
        assertNull(bike)
        val state = engine.state.value
        assertEquals(2L, state.malformedPacketCount)
        assertEquals(0L, state.heartRateSampleCount)
        assertEquals(0L, state.bikeDataSampleCount)
        assertNull(state.heartRateBpm)
        assertNull(state.powerWatts)
    }

    @Test
    fun convenienceUpdatersFeedSamePipelineAsBinaryPackets() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(300)))
        engine.updateBikeMetrics(powerWatts = 280, cadenceRpm = 92f, speedKmh = 32f)
        engine.updateHeartRateBpm(168)
        val state = engine.state.value
        assertEquals(280, state.powerWatts)
        assertEquals(92f, state.cadenceRpm, 1e-4f)
        assertEquals(32f, state.speedKmh, 1e-4f)
        assertEquals(168, state.heartRateBpm)
        assertEquals(HeartRateZone.Z4_THRESHOLD, state.hrZone)
        assertEquals(PowerZone.Z5_VO2MAX, state.powerZone)
    }

    // ── Integration: distance, power, NP, HR, kcal ──────────────────────────

    @Test
    fun tickIntegratesDistanceFromInstantaneousSpeed() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 3600))
        engine.tick(60_000L)
        assertEquals(600f, engine.state.value.totalDistanceMeters, 1e-3f)
        val summary = engine.state.value.summary!!
        assertEquals(600f, summary.totalDistanceMeters, 1e-3f)
        assertEquals(600f, summary.splits.single().distanceMeters, 1e-3f)
    }

    @Test
    fun tickTracksTimeWeightedAveragePowerAcrossChangingEffort() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 100))
        engine.tick(10_000L)
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 300))
        engine.tick(10_000L)
        val state = engine.state.value
        assertEquals(200f, state.averagePowerWatts, 1e-3f)
        assertEquals(300, state.maxPowerWatts)
        val split = state.currentSplit!!
        assertEquals(200f, split.averagePowerWatts, 1e-3f)
        assertEquals(300, split.maxPowerWatts)
    }

    @Test
    fun normalizedPowerEqualsConstantPowerForSteady30SecondEffort() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 200))
        engine.tick(30_000L)
        assertEquals(200f, engine.state.value.normalizedPowerWatts, 0.05f)
    }

    @Test
    fun normalizedPowerExceedsAveragePowerForVariableEffort() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 100))
        engine.tick(30_000L)
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 300))
        engine.tick(30_000L)
        val state = engine.state.value
        assertEquals(200f, state.averagePowerWatts, 1e-2f)
        assertTrue(state.normalizedPowerWatts > state.averagePowerWatts)
        val summary = state.summary!!
        assertTrue(summary.normalizedPowerWatts > summary.averagePowerWatts)
    }

    @Test
    fun normalizedPowerIsZeroWithoutPowerTelemetry() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(30)))
        engine.tick(30_000L)
        assertEquals(0f, engine.state.value.normalizedPowerWatts, 1e-6f)
        assertEquals(0f, engine.state.value.summary!!.normalizedPowerWatts, 1e-6f)
    }

    @Test
    fun tickTracksAverageAndPeakHeartRate() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(20)))
        engine.onHeartRateMeasurement(hrPacket(bpm = 120))
        engine.tick(10_000L)
        engine.onHeartRateMeasurement(hrPacket(bpm = 160))
        engine.tick(10_000L)
        val state = engine.state.value
        assertEquals(140, state.averageHeartRateBpm)
        assertEquals(160, state.maxObservedHeartRateBpm)
        val summary = state.summary!!
        assertEquals(140, summary.averageHeartRateBpm)
        assertEquals(160, summary.maxHeartRateBpm)
    }

    @Test
    fun tickTracksTimeInHeartRateAndPowerZones() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.onHeartRateMeasurement(hrPacket(bpm = 100))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 100))
        engine.tick(10_000L)
        engine.onHeartRateMeasurement(hrPacket(bpm = 160))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 250))
        engine.tick(10_000L)
        val state = engine.state.value
        assertEquals(10_000L, state.timeInHrZone(HeartRateZone.Z1_RECOVERY))
        assertEquals(10_000L, state.timeInHrZone(HeartRateZone.Z4_THRESHOLD))
        assertEquals(10_000L, state.timeInPowerZone(PowerZone.Z1_RECOVERY))
        assertEquals(10_000L, state.timeInPowerZone(PowerZone.Z4_THRESHOLD))
        assertEquals(20_000L, state.timeInHrZoneMs.values.sum())
        assertEquals(20_000L, state.timeInPowerZoneMs.values.sum())
    }

    @Test
    fun tickTracksAverageCadenceFromFtmsPackets() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2000, cadenceRaw = 160))
        engine.tick(10_000L)
        engine.onIndoorBikeData(bikePacket(speedRaw = 2000, cadenceRaw = 200))
        engine.tick(10_000L)
        val state = engine.state.value
        assertEquals(90f, state.averageCadenceRpm, 1e-3f)
        engine.tick(40_000L)
        val summary = engine.state.value.summary!!
        assertEquals(96.667f, summary.averageCadenceRpm, 0.01f)
    }

    @Test
    fun estimatedKcalUsesPowerIntegralAnd24PercentEfficiency() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(3600)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 3000, powerWatts = 200))
        engine.tick(3_600_000L)
        val expected = (200.0 * 3_600_000.0 / 1_004_160.0).toFloat()
        assertEquals(expected, engine.state.value.estimatedKcal, 0.05f)
        assertEquals(expected, engine.state.value.summary!!.estimatedKcal, 0.05f)
        assertTrue(expected in 710f..725f)
    }

    // ── Interval runner, countdown cues, splits & summary ───────────────────

    @Test
    fun tickAdvancesAcrossMultipleIntervalStepsAndBuildsSplits() {
        val plan = planOf(
            workStep(10, watts = 100, label = "Warmup"),
            IntervalStep(IntervalKind.REST, 5, targetPowerWatts = 80, label = "Rest"),
            name = "Two Step",
        )
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(plan)
        engine.onIndoorBikeData(bikePacket(speedRaw = 3600, powerWatts = 100))
        engine.tick(10_000L)
        var state = engine.state.value
        assertEquals(1, state.currentStepIndex)
        assertEquals(IntervalKind.REST, state.currentStep!!.kind)
        assertEquals(1, state.splits.size)
        assertTrue(state.splits[0].completed)
        assertEquals(100f, state.splits[0].averagePowerWatts, 1e-3f)
        engine.onIndoorBikeData(bikePacket(speedRaw = 3600, powerWatts = 80))
        engine.tick(5_000L)
        state = engine.state.value
        assertEquals(WorkoutStatus.COMPLETED, state.status)
        assertEquals(2, state.splits.size)
        assertEquals(15_000L, state.totalElapsedMs)
        assertEquals(0L, state.totalRemainingMs)
        assertEquals(1f, state.totalProgressFraction, 1e-4f)
        assertNull(state.currentStep)
        assertNull(state.currentSplit)
        val summary = state.summary!!
        assertEquals("Two Step", summary.planName)
        assertEquals(2, summary.completedSteps)
        assertEquals(2, summary.totalSteps)
        assertEquals(2, summary.splits.size)
        assertTrue(state.voiceCueHistory.any { it.kind == VoiceCueKind.WORKOUT_COMPLETE })
    }

    @Test
    fun countdownCuesFireAtThirtyTenThreeTwoAndOneSeconds() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60, watts = 240)))
        engine.tick(25_000L)
        assertTrue(engine.state.value.voiceCueHistory.none { it.kind == VoiceCueKind.COUNTDOWN })
        engine.tick(5_000L)
        assertEquals("30 seconds left", engine.state.value.voiceCueHistory.last().text)
        engine.tick(20_000L)
        assertEquals("10 seconds left", engine.state.value.voiceCueHistory.last().text)
        engine.tick(7_000L)
        assertEquals("3 seconds left", engine.state.value.voiceCueHistory.last().text)
        engine.tick(1_000L)
        assertEquals("2 seconds left", engine.state.value.voiceCueHistory.last().text)
        engine.tick(1_000L)
        assertEquals("1 second left", engine.state.value.voiceCueHistory.last().text)
        engine.tick(1_000L)
        assertEquals(WorkoutStatus.COMPLETED, engine.state.value.status)
        val countdownTexts = engine.state.value.voiceCueHistory
            .filter { it.kind == VoiceCueKind.COUNTDOWN }
            .map { it.text }
        assertEquals(
            listOf(
                "30 seconds left",
                "10 seconds left",
                "3 seconds left",
                "2 seconds left",
                "1 second left",
            ),
            countdownTexts,
        )
    }

    @Test
    fun voiceSinkReceivesEveryCueTextInOrder() {
        val spoken = mutableListOf<String>()
        val engine = SpatialFitnessHudEngine(voiceSink = FitnessVoiceSink { spoken += it })
        engine.startWorkout(planOf(workStep(60, watts = 240)))
        engine.onHeartRateMeasurement(hrPacket(bpm = 175))
        engine.onIndoorBikeData(bikePacket(speedRaw = 2500, powerWatts = 240))
        engine.tick(60_000L)
        val history = engine.state.value.voiceCueHistory
        assertEquals(history.map { it.text }, spoken)
        assertTrue(spoken.any { it.contains("240 watts — push!") })
        assertTrue(spoken.any { it.contains("Heart rate Zone 5") })
        assertTrue(spoken.any { it.contains("Power Zone 4") })
        assertTrue(spoken.any { it.startsWith("Workout complete!") })
    }

    @Test
    fun completeWorkoutEmitsWorkoutCompleteCueWithKcalAndDuration() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(600, watts = 200)))
        engine.onIndoorBikeData(bikePacket(speedRaw = 3000, powerWatts = 200))
        engine.tick(600_000L)
        val state = engine.state.value
        assertEquals(WorkoutStatus.COMPLETED, state.status)
        assertTrue(state.isCompleted)
        val cue = state.lastVoiceCue!!
        assertEquals(VoiceCueKind.WORKOUT_COMPLETE, cue.kind)
        assertTrue(cue.text.contains("kilocalories in 10 min"))
        assertNull(cue.stepIndex)
        assertTrue(state.summary!!.estimatedKcal > 0f)
    }

    @Test
    fun earlyFinishFinalizesPartialSplitAndSummary() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60, watts = 240, label = "Sprint")))
        engine.onIndoorBikeData(bikePacket(speedRaw = 3600, powerWatts = 150, cadenceRaw = 180))
        engine.onHeartRateMeasurement(hrPacket(bpm = 150))
        engine.tick(10_000L)
        engine.finishWorkout()
        val state = engine.state.value
        assertEquals(WorkoutStatus.COMPLETED, state.status)
        val split = state.splits.single()
        assertFalse(split.completed)
        assertEquals("Sprint", split.label)
        assertEquals(10_000L, split.actualDurationMs)
        assertEquals(60_000L, split.plannedDurationMs)
        assertEquals(150f, split.averagePowerWatts, 1e-3f)
        assertEquals(90f, split.averageCadenceRpm, 1e-3f)
        assertEquals(150, split.averageHeartRateBpm)
        assertEquals(100f, split.distanceMeters, 1e-2f)
        val summary = state.summary!!
        assertEquals(10_000L, summary.totalDurationMs)
        assertEquals(0, summary.completedSteps)
        assertEquals(1, summary.totalSteps)
        assertEquals(1, summary.splits.size)
        assertNull(state.currentSplit)
        assertTrue(state.lastVoiceCue!!.kind == VoiceCueKind.WORKOUT_COMPLETE)
    }

    @Test
    fun finishWorkoutWhilePausedWorks() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(60)))
        engine.tick(5_000L)
        engine.pauseWorkout()
        engine.finishWorkout()
        assertEquals(WorkoutStatus.COMPLETED, engine.state.value.status)
        assertEquals(5_000L, engine.state.value.summary!!.totalDurationMs)
    }

    @Test
    fun tickingExactlyPlanDurationCompletesWithoutOverrun() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(10), name = "Exact"))
        engine.tick(15_000L)
        val summary = engine.state.value.summary!!
        assertEquals(10_000L, summary.totalDurationMs)
        assertEquals(1, summary.completedSteps)
        assertEquals(10_000L, summary.splits.single().actualDurationMs)
    }

    // ── Summary export (JSON / CSV) ─────────────────────────────────────────

    @Test
    fun exportSummaryJsonReturnsNullBeforeCompletion() {
        val engine = SpatialFitnessHudEngine()
        assertNull(engine.exportSummaryJson())
        assertNull(engine.exportSummaryCsv())
        engine.startWorkout(planOf(workStep(10)))
        assertNull(engine.exportSummaryJson())
    }

    @Test
    fun exportSummaryJsonRoundTripsCompletedWorkout() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(planOf(workStep(30, watts = 240, label = "Threshold"), name = "Round Trip"))
        engine.onIndoorBikeData(bikePacket(speedRaw = 3600, cadenceRaw = 180, powerWatts = 240))
        engine.onHeartRateMeasurement(hrPacket(bpm = 152))
        engine.tick(30_000L)
        val jsonText = engine.exportSummaryJson()!!
        assertTrue(jsonText.contains("\"planName\": \"Round Trip\""))
        assertTrue(jsonText.contains("normalizedPowerWatts"))
        assertTrue(jsonText.contains("hrZoneDurationsMs"))
        val decoded = Json { ignoreUnknownKeys = true }
            .decodeFromString(WorkoutSummary.serializer(), jsonText)
        val summary = engine.state.value.summary!!
        assertEquals(summary.planName, decoded.planName)
        assertEquals(summary.totalDurationMs, decoded.totalDurationMs)
        assertEquals(summary.estimatedKcal, decoded.estimatedKcal, 1e-3f)
        assertEquals(240f, decoded.averagePowerWatts, 0.5f)
        assertEquals(30_000L, decoded.hrZoneDurationsMs[HeartRateZone.Z4_THRESHOLD])
        assertEquals(30_000L, decoded.powerZoneDurationsMs[PowerZone.Z4_THRESHOLD])
        assertEquals(1, decoded.splits.size)
    }

    @Test
    fun exportSummaryCsvContainsSummaryAndSplitSections() {
        val engine = SpatialFitnessHudEngine()
        engine.startWorkout(
            planOf(
                workStep(10, watts = 200, label = "Sprint"),
                IntervalStep(IntervalKind.REST, 10, targetPowerWatts = 100, label = "Recover"),
                name = "CSV Plan",
            ),
        )
        engine.onIndoorBikeData(bikePacket(speedRaw = 1800, cadenceRaw = 176, powerWatts = 200))
        engine.onHeartRateMeasurement(hrPacket(bpm = 152))
        engine.tick(20_000L)
        val csv = engine.exportSummaryCsv()!!
        val lines = csv.split("\n")
        assertTrue(lines[0].startsWith("planName,totalDurationMs,totalDistanceMeters"))
        assertTrue(lines[1].startsWith("CSV Plan,20000,"))
        assertTrue(lines[1].contains("Z1_RECOVERY:"))
        assertTrue(lines.any { it == "splitIndex,kind,label,plannedDurationMs,actualDurationMs,averagePowerWatts,maxPowerWatts,averageHeartRateBpm,maxHeartRateBpm,averageCadenceRpm,distanceMeters,completed" })
        assertTrue(lines.any { it.startsWith("0,WORK,Sprint,10000,10000,200.00,200,152,152,88.00,") })
        assertTrue(lines.any { it.startsWith("1,REST,Recover,10000,10000,") && it.endsWith(",true") })
    }

    @Test
    fun csvExporterEscapesCommasAndQuotesInPlanAndLabels() {
        val summary = WorkoutSummary(
            planName = "Hard, \"HIIT\" Plan",
            totalDurationMs = 1000L,
            totalDistanceMeters = 10f,
            averagePowerWatts = 100f,
            normalizedPowerWatts = 100f,
            maxPowerWatts = 100,
            averageHeartRateBpm = 100,
            maxHeartRateBpm = 100,
            averageCadenceRpm = 80f,
            estimatedKcal = 1f,
            hrZoneDurationsMs = HeartRateZone.entries.associateWith { 0L },
            powerZoneDurationsMs = PowerZone.entries.associateWith { 0L },
            splits = listOf(
                IntervalSplit(
                    index = 0,
                    kind = IntervalKind.WORK,
                    label = "Sprint, \"all out\"",
                    targetPowerWatts = 200,
                    targetHrZone = null,
                    plannedDurationMs = 1000L,
                    actualDurationMs = 1000L,
                    averagePowerWatts = 100f,
                    maxPowerWatts = 100,
                    averageHeartRateBpm = 100,
                    maxHeartRateBpm = 100,
                    averageCadenceRpm = 80f,
                    distanceMeters = 10f,
                    completed = true,
                ),
            ),
            completedSteps = 1,
            totalSteps = 1,
        )
        val csv = WorkoutSummaryExporter.toCsv(summary)
        assertTrue(csv.contains("\"Hard, \"\"HIIT\"\" Plan\""))
        assertTrue(csv.contains("\"Sprint, \"\"all out\"\"\""))
        val json = WorkoutSummaryExporter.toJson(summary)
        assertTrue(json.contains("Hard, \\\"HIIT\\\" Plan"))
    }

    @Test
    fun defaultHiitPlanFactoryHonoursCustomRoundsAndDurations() {
        val plan = IntervalWorkoutPlan.defaultHiit(
            ftpWatts = 300,
            maxHeartRateBpm = 195,
            warmupSeconds = 60,
            workSeconds = 20,
            restSeconds = 40,
            rounds = 3,
            cooldownSeconds = 30,
        )
        assertEquals(300, plan.ftpWatts)
        assertEquals(195, plan.maxHeartRateBpm)
        assertEquals(8, plan.steps.size)
        assertEquals(60_000L + 3 * 60_000L + 30_000L, plan.totalDurationMs)
        assertTrue(plan.isValid)
        assertFalse(IntervalWorkoutPlan(name = "Bad", steps = listOf(workStep(0))).isValid)
    }
}
