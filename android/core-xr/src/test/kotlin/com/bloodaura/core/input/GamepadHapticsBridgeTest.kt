package com.bloodaura.core.input

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.voice.VoiceState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadHapticsBridgeTest {

    private class RecordingSink : HapticTransportSink {
        val frames = mutableListOf<HapticFrame>()
        val ledUpdates = mutableListOf<ControllerLedState>()
        val triggerUpdates = mutableListOf<Pair<AdaptiveTriggerEffect, AdaptiveTriggerEffect>>()
        val batteryAlerts = mutableListOf<Pair<BatteryAlertLevel, ControllerBatteryInfo>>()
        val thermalUpdates = mutableListOf<ControllerThermalInfo>()

        override fun onHapticFrame(frame: HapticFrame) {
            frames += frame
        }

        override fun onLedUpdate(state: ControllerLedState) {
            ledUpdates += state
        }

        override fun onAdaptiveTriggers(left: AdaptiveTriggerEffect, right: AdaptiveTriggerEffect) {
            triggerUpdates += left to right
        }

        override fun onBatteryAlert(alert: BatteryAlertLevel, battery: ControllerBatteryInfo) {
            batteryAlerts += alert to battery
        }

        override fun onThermalState(thermal: ControllerThermalInfo) {
            thermalUpdates += thermal
        }
    }

    private fun assertBytes(expected: IntArray, actual: ByteArray) {
        assertEquals(11, actual.size)
        assertArrayEquals(expected, IntArray(actual.size) { actual[it].toInt() and 0xFF })
    }

    private fun assertClose(expected: Float, actual: Float, delta: Float = 1e-4f) {
        assertEquals(expected, actual, delta)
    }

    private val offBytes = intArrayOf(0x05, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)

    // ── DualSense adaptive trigger: 11-byte HID encoding ────────────────────

    @Test
    fun trigger_offEncodesMode0x05AndTenZeroBytes() {
        val effect = AdaptiveTriggerEffect.OFF
        assertTrue(effect.isOff)
        assertBytes(offBytes, effect.encode())
    }

    @Test
    fun trigger_everyVariantAlwaysProducesElevenByteBlock() {
        val effects = listOf(
            AdaptiveTriggerEffect.OFF,
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(0, 1),
            AdaptiveTriggerEffect.SECTION_RESISTANCE(0, 9, 8),
            AdaptiveTriggerEffect.WEAPON_BREAKPOINT(2, 5, 6),
            AdaptiveTriggerEffect.VIBRATION(4, 5, 50),
        )
        for (effect in effects) {
            assertEquals(11, effect.encode().size)
            val destination = ByteArray(16)
            effect.encodeInto(destination, 3)
            for (index in 0 until 3) assertEquals(0, destination[index].toInt())
            for (index in 14 until 16) assertEquals(0, destination[index].toInt())
        }
        assertEquals(11, AdaptiveTriggerEffect.BLOCK_SIZE)
        assertEquals(11, AdaptiveTriggerEffect.BLOCK_SIZE)
        assertEquals(10, DualSenseTriggerMode.ZONE_COUNT)
        assertEquals(0x05, DualSenseTriggerMode.OFF)
        assertEquals(0x21, DualSenseTriggerMode.FEEDBACK)
        assertEquals(0x25, DualSenseTriggerMode.WEAPON)
        assertEquals(0x26, DualSenseTriggerMode.VIBRATION)
    }

    @Test
    fun continuousResistance_zoneZeroForceOne_encodesExactBlock() {
        val effect = AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 0, force = 1)
        assertFalse(effect.isOff)
        assertBytes(
            intArrayOf(0x21, 0xFF, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun continuousResistance_zoneThreeForceEight_encodesExactBlock() {
        val effect = AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 3, force = 8)
        assertBytes(
            intArrayOf(0x21, 0xF8, 0x03, 0x00, 0xFE, 0xFF, 0x3F, 0x00, 0x00, 0x00, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun continuousResistance_fromZoneNine_onlyBitNineIsActive() {
        val effect = AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 9, force = 2)
        assertBytes(
            intArrayOf(0x21, 0x00, 0x02, 0x00, 0x00, 0x00, 0x08, 0x00, 0x00, 0x00, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun continuousResistance_zeroForceEncodesAsOfficialOffBlock() {
        val effect = AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 4, force = 0)
        assertTrue(effect.isOff)
        assertBytes(offBytes, effect.encode())
    }

    @Test
    fun continuousResistance_clampsOutOfRangePositionAndForce() {
        val clamped = AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = -7, force = 99)
        assertBytes(
            intArrayOf(0x21, 0xFF, 0x03, 0xFF, 0xFF, 0xFF, 0x3F, 0x00, 0x00, 0x00, 0x00),
            clamped.encode(),
        )
        val negativeForce = AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 2, force = -3)
        assertTrue(negativeForce.isOff)
        assertBytes(offBytes, negativeForce.encode())
    }

    @Test
    fun sectionResistance_zonesTwoThroughFive_encodesExactBlock() {
        val effect = AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 2, endPos = 5, force = 4)
        assertFalse(effect.isOff)
        assertBytes(
            intArrayOf(0x21, 0x3C, 0x00, 0xC0, 0xB6, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun sectionResistance_onlyGatesZonesInsideSection() {
        val bytes = AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 2, endPos = 5, force = 4).encode().toInts()
        val activeZones = bytes[1] or (bytes[2] shl 8)
        assertEquals(0b00_0011_1100, activeZones)
        // Zones 6..9 live from bit 18 upward, i.e. the top bits of bytes[5..6].
        assertEquals(0, (bytes[5] ushr 2) and 0x3F)
        assertEquals(0, bytes[6])
    }

    @Test
    fun sectionResistance_fullRangeIsIdenticalToContinuousResistance() {
        assertArrayEquals(
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 4, force = 6).encode(),
            AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 4, endPos = 9, force = 6).encode(),
        )
        assertArrayEquals(
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 0, force = 8).encode(),
            AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 0, endPos = 9, force = 8).encode(),
        )
    }

    @Test
    fun sectionResistance_zeroForceOrInvertedRangeEncodesAsOff() {
        val zeroForce = AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 2, endPos = 6, force = 0)
        val inverted = AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 7, endPos = 3, force = 5)
        assertTrue(zeroForce.isOff)
        assertTrue(inverted.isOff)
        assertBytes(offBytes, zeroForce.encode())
        assertBytes(offBytes, inverted.encode())
    }

    @Test
    fun sectionResistance_clampsEndZoneToNine() {
        val effect = AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 8, endPos = 42, force = 2)
        assertBytes(
            intArrayOf(0x21, 0x00, 0x03, 0x00, 0x00, 0x00, 0x09, 0x00, 0x00, 0x00, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun weaponBreakpoint_startTwoEndFiveForceSix_encodesExactBlock() {
        val effect = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = 2, endPos = 5, force = 6)
        assertFalse(effect.isOff)
        assertBytes(
            intArrayOf(0x25, 0x24, 0x00, 0x05, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun weaponBreakpoint_packsStrengthMinusOneInByteThree() {
        val forceOne = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = 3, endPos = 6, force = 1).encode()
        assertEquals(0x48, forceOne[1].toInt() and 0xFF) // bits 3 and 6
        assertEquals(0x00, forceOne[3].toInt() and 0xFF)

        val forceEight = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = 3, endPos = 6, force = 8).encode()
        assertEquals(0x48, forceEight[1].toInt() and 0xFF)
        assertEquals(0x07, forceEight[3].toInt() and 0xFF)
        for (index in intArrayOf(4, 5, 6, 7, 8, 9, 10)) {
            assertEquals(0, forceEight[index].toInt())
        }
    }

    @Test
    fun weaponBreakpoint_zeroForceEncodesAsOff() {
        val effect = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = 2, endPos = 5, force = 0)
        assertTrue(effect.isOff)
        assertBytes(offBytes, effect.encode())
    }

    @Test
    fun weaponBreakpoint_clampsToHardwareValidWindow() {
        val wide = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = -5, endPos = 99, force = 4).encode()
        // start clamps to 2, end clamps to 8 -> bitmask 0x104, strength 3.
        assertEquals(0x25, wide[0].toInt() and 0xFF)
        assertEquals(0x04, wide[1].toInt() and 0xFF)
        assertEquals(0x01, wide[2].toInt() and 0xFF)
        assertEquals(0x03, wide[3].toInt() and 0xFF)

        val highStart = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = 9, endPos = 9, force = 4).encode()
        // start clamps to 7, end clamps to 8 -> bitmask 0x180.
        assertEquals(0x80, highStart[1].toInt() and 0xFF)
        assertEquals(0x01, highStart[2].toInt() and 0xFF)
    }

    @Test
    fun weaponBreakpoint_equalStartAndEndClampsEndToStartPlusOne() {
        val bytes = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = 5, endPos = 5, force = 4).encode()
        // start 5, end forced to 6 -> bitmask 0b0110_0000 = 0x60.
        assertEquals(0x60, bytes[1].toInt() and 0xFF)
        assertEquals(0x00, bytes[2].toInt() and 0xFF)
    }

    @Test
    fun vibration_zoneFourAmplitudeFiveFrequency50_encodesExactBlock() {
        val effect = AdaptiveTriggerEffect.VIBRATION(startPos = 4, amplitude = 5, frequencyHz = 50)
        assertFalse(effect.isOff)
        assertBytes(
            intArrayOf(0x26, 0xF0, 0x03, 0x00, 0x40, 0x92, 0x24, 0x00, 0x00, 0x32, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun vibration_zoneZeroAmplitudeEightFrequency255_encodesExactBlock() {
        val effect = AdaptiveTriggerEffect.VIBRATION(startPos = 0, amplitude = 8, frequencyHz = 255)
        assertBytes(
            intArrayOf(0x26, 0xFF, 0x03, 0xFF, 0xFF, 0xFF, 0x3F, 0x00, 0x00, 0xFF, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun vibration_zoneNineAmplitudeOneFrequencyOne_encodesExactBlock() {
        val effect = AdaptiveTriggerEffect.VIBRATION(startPos = 9, amplitude = 1, frequencyHz = 1)
        assertBytes(
            intArrayOf(0x26, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00),
            effect.encode(),
        )
    }

    @Test
    fun vibration_zeroAmplitudeOrZeroFrequencyEncodesAsOff() {
        val zeroAmplitude = AdaptiveTriggerEffect.VIBRATION(startPos = 1, amplitude = 0, frequencyHz = 80)
        val zeroFrequency = AdaptiveTriggerEffect.VIBRATION(startPos = 1, amplitude = 5, frequencyHz = 0)
        val negativeFrequency = AdaptiveTriggerEffect.VIBRATION(startPos = 1, amplitude = 5, frequencyHz = -10)
        assertTrue(zeroAmplitude.isOff)
        assertTrue(zeroFrequency.isOff)
        assertTrue(negativeFrequency.isOff)
        assertBytes(offBytes, zeroAmplitude.encode())
        assertBytes(offBytes, zeroFrequency.encode())
    }

    @Test
    fun vibration_clampsStartZoneAmplitudeAndFrequency() {
        val effect = AdaptiveTriggerEffect.VIBRATION(startPos = 99, amplitude = 9, frequencyHz = 999)
        val bytes = effect.encode().toInts()
        assertEquals(0x26, bytes[0])
        // Only zone 9 is active -> mask 0x200.
        assertEquals(0x00, bytes[1])
        assertEquals(0x02, bytes[2])
        // Strength 8 -> packed 7 at zone 9 (bits 27..29) = 0x38000000.
        assertEquals(0x38, bytes[6])
        assertEquals(0xFF, bytes[9])
        assertEquals(0x00, bytes[10])
    }

    @Test
    fun trigger_encodeIntoWritesAtOffsetWithoutTouchingNeighbours() {
        val destination = ByteArray(20) { 0x7F }
        val effect = AdaptiveTriggerEffect.VIBRATION(startPos = 4, amplitude = 5, frequencyHz = 50)
        effect.encodeInto(destination, offset = 4)

        for (index in 0 until 4) assertEquals(0x7F, destination[index].toInt())
        for (index in 15 until 20) assertEquals(0x7F, destination[index].toInt())
        val copied = destination.copyOfRange(4, 15)
        assertBytes(
            intArrayOf(0x26, 0xF0, 0x03, 0x00, 0x40, 0x92, 0x24, 0x00, 0x00, 0x32, 0x00),
            copied,
        )
    }

    @Test
    fun trigger_encodeIntoOverwritesDirtyDestinationCompletely() {
        val destination = ByteArray(11) { 0xFF.toByte() }
        AdaptiveTriggerEffect.OFF.encodeInto(destination, 0)
        assertBytes(offBytes, destination)

        val dirty = ByteArray(11) { 0xFF.toByte() }
        AdaptiveTriggerEffect.SECTION_RESISTANCE(2, 5, 4).encodeInto(dirty, 0)
        assertBytes(
            intArrayOf(0x21, 0x3C, 0x00, 0xC0, 0xB6, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00),
            dirty,
        )
    }

    @Test
    fun trigger_encodeIntoRejectsDestinationThatIsTooSmall() {
        assertThrows(IllegalArgumentException::class.java) {
            AdaptiveTriggerEffect.OFF.encodeInto(ByteArray(10), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdaptiveTriggerEffect.OFF.encodeInto(ByteArray(11), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdaptiveTriggerEffect.OFF.encodeInto(ByteArray(11), -1)
        }
        // Exactly fitting tail offset is accepted.
        AdaptiveTriggerEffect.OFF.encodeInto(ByteArray(15), 4)
    }

    @Test
    fun trigger_companionFactoriesAndEncodingHelpersWork() {
        assertSame(AdaptiveTriggerEffect.OFF, AdaptiveTriggerEffect.off())
        assertEquals(
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(2, 5),
            AdaptiveTriggerEffect.continuousResistance(2, 5),
        )
        assertEquals(
            AdaptiveTriggerEffect.SECTION_RESISTANCE(2, 5, 4),
            AdaptiveTriggerEffect.sectionResistance(2, 5, 4),
        )
        assertEquals(
            AdaptiveTriggerEffect.WEAPON_BREAKPOINT(2, 5, 4),
            AdaptiveTriggerEffect.weaponBreakpoint(2, 5, 4),
        )
        assertEquals(
            AdaptiveTriggerEffect.VIBRATION(2, 5, 60),
            AdaptiveTriggerEffect.vibration(2, 5, 60),
        )

        val destination = ByteArray(11)
        AdaptiveTriggerEffect.encodeInto(AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(3, 8), destination)
        assertArrayEquals(AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(3, 8).encode(), destination)
        assertArrayEquals(
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(3, 8).encode(),
            AdaptiveTriggerEffect.encode(AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(3, 8)),
        )
    }

    @Test
    fun trigger_isOffFlagAgreesWithEncodedModeByte() {
        val effects = listOf(
            AdaptiveTriggerEffect.OFF,
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(1, 0),
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(1, 3),
            AdaptiveTriggerEffect.SECTION_RESISTANCE(1, 4, 0),
            AdaptiveTriggerEffect.SECTION_RESISTANCE(5, 2, 4),
            AdaptiveTriggerEffect.SECTION_RESISTANCE(1, 4, 4),
            AdaptiveTriggerEffect.WEAPON_BREAKPOINT(2, 5, 0),
            AdaptiveTriggerEffect.WEAPON_BREAKPOINT(2, 5, 7),
            AdaptiveTriggerEffect.VIBRATION(1, 0, 90),
            AdaptiveTriggerEffect.VIBRATION(1, 4, 0),
            AdaptiveTriggerEffect.VIBRATION(1, 4, 90),
        )
        for (effect in effects) {
            val isEncodedOff = (effect.encode()[0].toInt() and 0xFF) == DualSenseTriggerMode.OFF
            assertEquals(effect.isOff, isEncodedOff)
        }
    }

    @Test
    fun trigger_repeatedEncodingIsDeterministic() {
        val effects = listOf(
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(4, 7),
            AdaptiveTriggerEffect.SECTION_RESISTANCE(1, 6, 3),
            AdaptiveTriggerEffect.WEAPON_BREAKPOINT(3, 7, 8),
            AdaptiveTriggerEffect.VIBRATION(2, 6, 120),
        )
        for (effect in effects) {
            assertArrayEquals(effect.encode(), effect.encode())
        }
    }

    // ── Haptic patterns / envelope scheduler ────────────────────────────────

    @Test
    fun patterns_exposeAllSixSemanticWaveforms() {
        assertEquals(
            listOf(
                HapticPattern.PULSE,
                HapticPattern.IMPACT,
                HapticPattern.ENGINE_IDLE,
                HapticPattern.HEARTBEAT,
                HapticPattern.UI_PINCH_TICK,
                HapticPattern.EXPLOSION_DECAY,
            ),
            HapticPattern.entries.toList(),
        )
        for (pattern in HapticPattern.entries) {
            assertTrue("${pattern.name} must have positive duration", pattern.durationMillis > 0L)
            assertTrue(pattern.baseLowIntensity in 0f..1f)
            assertTrue(pattern.baseHighIntensity in 0f..1f)
            assertEquals(pattern.baseLowIntensity, pattern.baseLowFrequency)
            assertEquals(pattern.baseHighIntensity, pattern.baseHighFrequency)
        }
    }

    @Test
    fun pulseEnvelope_risesToMidpointThenFallsToZero() {
        val expected = floatArrayOf(0f, 0.7071f, 1f, 0.7071f, 0f)
        val progress = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        for (index in progress.indices) {
            assertClose(expected[index], HapticPattern.PULSE.envelopeAt(progress[index]), 2e-4f)
        }
        assertTrue(HapticPattern.PULSE.envelopeShape == HapticEnvelopeShape.SINE_PULSE)
    }

    @Test
    fun impactEnvelope_startsAtPeakAndDecaysQuadratically() {
        assertClose(1f, HapticPattern.IMPACT.envelopeAt(0f))
        assertClose(0.5625f, HapticPattern.IMPACT.envelopeAt(0.25f))
        assertClose(0.25f, HapticPattern.IMPACT.envelopeAt(0.5f))
        assertClose(0.0625f, HapticPattern.IMPACT.envelopeAt(0.75f))
        assertClose(0f, HapticPattern.IMPACT.envelopeAt(1f))
        assertClose(0f, HapticPattern.IMPACT.envelopeAt(1.25f)) // clamped to 1.0
        assertClose(1f, HapticPattern.IMPACT.envelopeAt(-0.5f)) // clamped to 0.0
    }

    @Test
    fun explosionDecayEnvelope_isLongAndDeep() {
        val explosion = HapticPattern.EXPLOSION_DECAY
        assertEquals(900L, explosion.durationMillis)
        assertClose(1f, explosion.envelopeAt(0f))
        assertClose(0.5014f, explosion.envelopeAt(0.25f), 5e-4f)
        assertClose(0.1895f, explosion.envelopeAt(0.5f), 5e-4f)
        assertClose(0.0359f, explosion.envelopeAt(0.75f), 5e-4f)
        assertClose(0f, explosion.envelopeAt(1f))
        assertTrue(explosion.durationMillis > HapticPattern.IMPACT.durationMillis)
    }

    @Test
    fun heartbeatEnvelope_hasTwoDistinctBeatsSeparatedByGap() {
        val hb = HapticPattern.HEARTBEAT
        assertClose(0f, hb.envelopeAt(0f))
        assertClose(1f, hb.envelopeAt(0.15f), 2e-3f) // first "lub"
        assertClose(0f, hb.envelopeAt(0.34f), 2e-3f) // gap
        assertClose(0.72f, hb.envelopeAt(0.54f), 2e-3f) // second "dub"
        assertClose(0f, hb.envelopeAt(0.72f), 2e-3f)
        assertTrue(hb.envelopeAt(0.15f) > hb.envelopeAt(0.54f))
        assertTrue(hb.envelopeAt(0.54f) > hb.envelopeAt(0.34f))
    }

    @Test
    fun engineIdleEnvelope_fadesInOutWithTremolo() {
        val idle = HapticPattern.ENGINE_IDLE
        assertClose(0f, idle.envelopeAt(0f))
        assertClose(0.4716f, idle.envelopeAt(0.04f), 3e-3f)
        assertClose(0.82f, idle.envelopeAt(0.5f), 3e-3f)
        assertClose(1f, idle.envelopeAt(0.75f), 3e-3f)
        assertClose(0f, idle.envelopeAt(1f))
        assertTrue(idle.envelopeAt(0.25f) in 0f..1f)
        assertTrue(idle.envelopeAt(0.8f) in 0f..1f)
    }

    @Test
    fun uiPinchTick_isShortAndHighFrequencyDominant() {
        val tick = HapticPattern.UI_PINCH_TICK
        assertEquals(30L, tick.durationMillis)
        assertTrue(tick.baseHighIntensity > tick.baseLowIntensity)
        assertClose(1f, tick.envelopeAt(0f))
        assertClose(0.125f, tick.envelopeAt(0.5f))
        assertClose(0f, tick.envelopeAt(1f))
        assertTrue(tick.durationMillis < HapticPattern.PULSE.durationMillis)
    }

    @Test
    fun scheduler_envelopeAtMatchesPatternAtSameProgress() {
        val scheduler = HapticWaveformScheduler()
        for (pattern in HapticPattern.entries) {
            val midpoint = pattern.durationMillis / 2
            assertClose(pattern.envelopeAt(0.5f), scheduler.envelopeAt(pattern, midpoint), 1e-4f)
            assertClose(0f, scheduler.envelopeAt(pattern, pattern.durationMillis))
            assertClose(0f, scheduler.envelopeAt(pattern, pattern.durationMillis * 3))
        }
    }

    @Test
    fun scheduler_isFinishedBoundaryAtPatternDuration() {
        val scheduler = HapticWaveformScheduler()
        val impact = HapticPattern.IMPACT
        assertFalse(scheduler.isFinished(impact, impact.durationMillis - 1))
        assertTrue(scheduler.isFinished(impact, impact.durationMillis))
        assertTrue(scheduler.isFinished(impact, impact.durationMillis + 1))
    }

    @Test
    fun sample_impactAtZeroUsesBaseIntensities() {
        val frame = HapticWaveformScheduler().sample(HapticPattern.IMPACT, elapsedMillis = 0L)
        assertEquals(HapticPattern.IMPACT, frame.pattern)
        assertTrue(frame.active)
        assertClose(0.95f, frame.lowFrequency)
        assertClose(0.80f, frame.highFrequency)
        assertClose(1f, frame.envelope)
        assertClose(0f, frame.progress)
        assertEquals(0L, frame.elapsedMillis)
        assertEquals(140L, frame.durationMillis)
        assertClose(0.95f, frame.lowMotorIntensity)
        assertClose(0.80f, frame.highFrequencyIntensity)
        assertFalse(frame.batterySaverActive)
    }

    @Test
    fun sample_scalesLowAndHighByIntensityAndMasterScale() {
        val scheduler = HapticWaveformScheduler()
        val frame = scheduler.sample(
            pattern = HapticPattern.IMPACT,
            elapsedMillis = 70L, // progress 0.5 -> envelope 0.25
            intensity = 0.5f,
            masterScale = 0.8f,
        )
        assertClose(0.25f, frame.envelope)
        assertClose(0.095f, frame.lowFrequency) // 0.95 * 0.25 * 0.5 * 0.8
        assertClose(0.080f, frame.highFrequency) // 0.80 * 0.25 * 0.5 * 0.8
        assertClose(0.5f, frame.intensity)
        assertClose(0.8f, frame.masterScale)
        assertEquals(70L, frame.elapsedMillis)
        assertClose(0.5f, frame.progress)
    }

    @Test
    fun sample_clampsIntensityAndMasterScaleToUnitInterval() {
        val scheduler = HapticWaveformScheduler()
        val loud = scheduler.sample(
            pattern = HapticPattern.IMPACT,
            elapsedMillis = 0L,
            intensity = 9f,
            masterScale = 12f,
        )
        assertClose(1f, loud.intensity)
        assertClose(1f, loud.masterScale)
        assertClose(0.95f, loud.lowFrequency)
        assertClose(0.80f, loud.highFrequency)

        val silent = scheduler.sample(
            pattern = HapticPattern.IMPACT,
            elapsedMillis = 0L,
            intensity = -4f,
            masterScale = -2f,
        )
        assertClose(0f, silent.intensity)
        assertClose(0f, silent.masterScale)
        assertClose(0f, silent.lowFrequency)
        assertClose(0f, silent.highFrequency)
        assertTrue(silent.active)

        val nan = scheduler.sample(
            pattern = HapticPattern.IMPACT,
            elapsedMillis = 0L,
            intensity = Float.NaN,
            masterScale = Float.NaN,
        )
        assertClose(0f, nan.lowFrequency)
        assertClose(0f, nan.highFrequency)
    }

    @Test
    fun sample_batterySaverAppliesExactHalfScale() {
        val scheduler = HapticWaveformScheduler()
        val full = scheduler.sample(HapticPattern.IMPACT, elapsedMillis = 0L, batterySaverActive = false)
        val saved = scheduler.sample(HapticPattern.IMPACT, elapsedMillis = 0L, batterySaverActive = true)
        assertTrue(saved.batterySaverActive)
        assertClose(full.lowFrequency * 0.5f, saved.lowFrequency)
        assertClose(full.highFrequency * 0.5f, saved.highFrequency)
        assertClose(0.475f, saved.lowFrequency)
        assertClose(0.400f, saved.highFrequency)
        assertClose(full.envelope, saved.envelope)
    }

    @Test
    fun sample_atOrAfterDurationIsInactiveAndSilent() {
        val scheduler = HapticWaveformScheduler()
        val atEnd = scheduler.sample(HapticPattern.IMPACT, elapsedMillis = 140L)
        assertFalse(atEnd.active)
        assertNull(atEnd.pattern)
        assertClose(0f, atEnd.lowFrequency)
        assertClose(0f, atEnd.highFrequency)
        assertClose(0f, atEnd.envelope)
        assertClose(1f, atEnd.progress)
        assertEquals(140L, atEnd.elapsedMillis)
        assertEquals(140L, atEnd.durationMillis)
        assertTrue(atEnd.isSilent)

        val wayPast = scheduler.sample(HapticPattern.IMPACT, elapsedMillis = 500L)
        assertFalse(wayPast.active)
        assertEquals(500L, wayPast.elapsedMillis)
        assertClose(0f, wayPast.lowFrequency)
    }

    @Test
    fun sample_negativeElapsedIsClampedToZero() {
        val frame = HapticWaveformScheduler().sample(HapticPattern.IMPACT, elapsedMillis = -50L)
        assertEquals(0L, frame.elapsedMillis)
        assertClose(0f, frame.progress)
        assertTrue(frame.active)
        assertClose(0.95f, frame.lowFrequency)
    }

    @Test
    fun sample_pulseMidpointReachesFullBaseIntensity() {
        val frame = HapticWaveformScheduler().sample(HapticPattern.PULSE, elapsedMillis = 30L)
        assertClose(1f, frame.envelope, 2e-4f)
        assertClose(0.65f, frame.lowFrequency, 2e-4f)
        assertClose(0.35f, frame.highFrequency, 2e-4f)
    }

    @Test
    fun sample_uiPinchTickIsHighFrequencyLedAtAttack() {
        val frame = HapticWaveformScheduler().sample(HapticPattern.UI_PINCH_TICK, elapsedMillis = 0L)
        assertClose(0.18f, frame.lowFrequency)
        assertClose(0.65f, frame.highFrequency)
        assertTrue(frame.highFrequency > frame.lowFrequency)
    }

    @Test
    fun hapticFrame_idleFactorySetsTimestampOnly() {
        val idle = HapticFrame.idle(123L)
        assertEquals(HapticFrame.IDLE, idle.copy(timestampMillis = 0L))
        assertEquals(123L, idle.timestampMillis)
        assertFalse(idle.active)
        assertTrue(idle.isSilent)
    }

    // ── Bridge: deterministic playback / dispatch ───────────────────────────

    @Test
    fun bridge_initialStateIsIdleAndMirrorsModeAndBattery() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(
            sink = sink,
            initialMode = AuraMode.HYPER_GAMING,
            initialBattery = ControllerBatteryInfo(levelPercent = 80),
        )
        val state = bridge.state.value
        assertNull(state.activePattern)
        assertFalse(state.isHapticActive)
        assertClose(0f, state.rumbleLow)
        assertClose(0f, state.rumbleHigh)
        assertEquals(AuraMode.HYPER_GAMING, state.auraMode)
        assertEquals(ControllerLedColor.CRIMSON, state.ledColor)
        assertFalse(state.ledPulsing)
        assertEquals(ControllerLedState.PLAYER_LEDS_ALL, state.playerLedsMask)
        assertEquals(80, state.battery.levelPercent)
        assertEquals(BatteryAlertLevel.NONE, state.batteryAlert)
        assertFalse(state.batterySaverActive)
        assertSame(AdaptiveTriggerEffect.OFF, state.leftTrigger)
        assertSame(AdaptiveTriggerEffect.OFF, state.rightTrigger)
        assertEquals(ControllerThermalState.NOMINAL, state.thermal.state)
        assertTrue(sink.frames.isEmpty())
        assertTrue(sink.ledUpdates.isEmpty())
    }

    @Test
    fun bridge_playUpdatesStateImmediatelyWithoutDispatching() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        val frame = bridge.play(HapticPattern.IMPACT, intensity = 0.5f, startMillis = 100L)

        val state = bridge.state.value
        assertEquals(HapticPattern.IMPACT, state.activePattern)
        assertTrue(state.isHapticActive)
        assertClose(0.475f, state.rumbleLow) // 0.95 * 1 * 0.5
        assertClose(0.400f, state.rumbleHigh) // 0.80 * 1 * 0.5
        assertClose(1f, state.envelope)
        assertEquals(0L, state.elapsedMillis)
        assertEquals(140L, state.durationMillis)
        assertEquals(100L, state.lastTickMillis)
        assertClose(0.475f, frame.lowFrequency)
        assertTrue(sink.frames.isEmpty())
    }

    @Test
    fun bridge_tickDispatchesFrameAtDeterministicElapsedTime() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.IMPACT, intensity = 1f, startMillis = 1_000L)
        val frame = bridge.tick(1_035L)

        assertEquals(1, sink.frames.size)
        assertEquals(frame, sink.frames.single())
        assertEquals(HapticPattern.IMPACT, frame.pattern)
        assertTrue(frame.active)
        assertEquals(35L, frame.elapsedMillis)
        assertClose(0.25f, frame.progress)
        assertClose(0.5625f, frame.envelope)
        assertClose(0.534375f, frame.lowFrequency)
        assertClose(0.450f, frame.highFrequency)
        assertEquals(1_035L, frame.timestampMillis)

        val state = bridge.state.value
        assertClose(0.534375f, state.rumbleLow)
        assertClose(0.450f, state.rumbleHigh)
        assertClose(0.5625f, state.envelope)
        assertEquals(35L, state.elapsedMillis)
        assertEquals(1_035L, state.lastTickMillis)
    }

    @Test
    fun bridge_tickSamplesDecayingExplosionEnvelope() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.EXPLOSION_DECAY, intensity = 1f, startMillis = 0L)

        val first = bridge.tick(0L)
        val second = bridge.tick(225L)
        val third = bridge.tick(450L)

        assertClose(1f, first.lowFrequency)
        assertClose(0.5014f, second.envelope, 5e-4f)
        assertClose(0.5014f, second.lowFrequency, 5e-4f)
        assertClose(0.4513f, second.highFrequency, 5e-4f)
        assertClose(0.1895f, third.envelope, 5e-4f)
        assertClose(0.1895f, third.lowFrequency, 5e-4f)
        assertTrue(first.lowFrequency > second.lowFrequency)
        assertTrue(second.lowFrequency > third.lowFrequency)
        assertTrue(first.highFrequency > second.highFrequency)
        assertTrue(second.highFrequency > third.highFrequency)
        assertEquals(3, sink.frames.size)
        assertTrue(sink.frames.all { it.active })
    }

    @Test
    fun bridge_tickAtPatternEndClearsActiveAndEmitsFinalZeroFrame() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.IMPACT, intensity = 1f, startMillis = 0L)
        bridge.tick(100L)
        val finalFrame = bridge.tick(140L)

        assertFalse(finalFrame.active)
        assertNull(finalFrame.pattern)
        assertClose(0f, finalFrame.lowFrequency)
        assertClose(0f, finalFrame.highFrequency)
        assertClose(0f, finalFrame.envelope)
        assertEquals(140L, finalFrame.elapsedMillis)
        assertEquals(140L, finalFrame.durationMillis)
        assertClose(1f, finalFrame.progress)
        assertEquals(2, sink.frames.size)
        assertFalse(sink.frames.last().active)
        assertTrue(sink.frames.last().isSilent)

        val state = bridge.state.value
        assertNull(state.activePattern)
        assertFalse(state.isHapticActive)
        assertClose(0f, state.rumbleLow)
        assertClose(0f, state.rumbleHigh)
        assertClose(0f, state.envelope)
        assertEquals(140L, state.elapsedMillis)
        assertEquals(140L, state.durationMillis)
        assertEquals(140L, state.lastTickMillis)
    }

    @Test
    fun bridge_tickAfterCompletionDoesNotDispatchAgain() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.IMPACT, startMillis = 0L)
        bridge.tick(140L)
        assertEquals(1, sink.frames.size)

        val idle = bridge.tick(250L)
        assertEquals(1, sink.frames.size)
        assertFalse(idle.active)
        assertTrue(idle.isSilent)
        assertEquals(250L, idle.timestampMillis)
        assertEquals(250L, bridge.state.value.lastTickMillis)
        assertEquals(140L, bridge.state.value.elapsedMillis)
    }

    @Test
    fun bridge_playRetriggersReplacingPreviousPattern() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.IMPACT, startMillis = 0L)
        bridge.tick(50L)
        assertEquals(1, sink.frames.size)

        bridge.play(HapticPattern.PULSE, intensity = 0.5f, startMillis = 60L)
        val state = bridge.state.value
        assertEquals(HapticPattern.PULSE, state.activePattern)
        assertEquals(0L, state.elapsedMillis)
        assertEquals(60L, state.durationMillis)
        assertEquals(60L, state.lastTickMillis)
        assertEquals(1, sink.frames.size)

        // Pulse midpoint: elapsed = 30ms -> full envelope, half intensity.
        val frame = bridge.tick(90L)
        assertEquals(2, sink.frames.size)
        assertTrue(frame.active)
        assertClose(0.325f, frame.lowFrequency)
        assertClose(0.175f, frame.highFrequency)
    }

    @Test
    fun bridge_stopEmitsSilentFrameAndClearsState() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.IMPACT, startMillis = 0L)
        bridge.tick(40L)
        val stopped = bridge.stopHaptics(60L)

        assertFalse(stopped.active)
        assertNull(stopped.pattern)
        assertClose(0f, stopped.lowFrequency)
        assertClose(0f, stopped.highFrequency)
        assertEquals(60L, stopped.elapsedMillis)
        assertEquals(140L, stopped.durationMillis)
        assertEquals(60L, stopped.timestampMillis)
        assertEquals(2, sink.frames.size)
        assertSame(stopped, sink.frames.last())

        val state = bridge.state.value
        assertNull(state.activePattern)
        assertFalse(state.isHapticActive)
        assertClose(0f, state.rumbleLow)
        assertEquals(60L, state.lastTickMillis)
    }

    @Test
    fun bridge_stopWhenIdleStillCommandsMotorsOff() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        val frame = bridge.stop(25L)
        assertFalse(frame.active)
        assertEquals(0L, frame.elapsedMillis)
        assertEquals(25L, frame.timestampMillis)
        assertEquals(1, sink.frames.size)
        assertTrue(sink.frames.single().isSilent)
        assertEquals(25L, bridge.state.value.lastTickMillis)
    }

    @Test
    fun bridge_dispatchIsDeterministicAliasForTick() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.PULSE, startMillis = 0L)
        val frame = bridge.dispatch(30L)
        val expected = HapticWaveformScheduler().sample(
            pattern = HapticPattern.PULSE,
            elapsedMillis = 30L,
            intensity = 1f,
            masterScale = 1f,
            batterySaverActive = false,
            timestampMillis = 30L,
        )
        assertEquals(expected, frame)
        assertEquals(1, sink.frames.size)
    }

    @Test
    fun bridge_tickBeforeExplicitStartClampsElapsedToZero() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.PULSE, startMillis = 500L)
        val early = bridge.tick(400L)
        assertTrue(early.active)
        assertEquals(0L, early.elapsedMillis)
        assertClose(0f, early.envelope)
        assertTrue(sink.frames.size == 1)

        val later = bridge.tick(530L)
        assertEquals(30L, later.elapsedMillis)
        assertClose(1f, later.envelope, 2e-4f)
        assertClose(0.65f, later.lowFrequency, 2e-4f)
    }

    @Test
    fun bridge_masterScaleScalesPlaybackAndClampsToUnitRange() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.IMPACT, startMillis = 0L)

        bridge.setMasterScale(2.5f)
        assertClose(1f, bridge.state.value.masterScale)
        assertClose(0.95f, bridge.tick(0L).lowFrequency)

        bridge.setMasterScale(-1f)
        assertClose(0f, bridge.state.value.masterScale)
        assertClose(0f, bridge.state.value.rumbleLow)
        assertClose(0f, bridge.tick(10L).lowFrequency)

        bridge.setMasterScale(0.5f)
        assertClose(0.5f, bridge.state.value.masterScale)
        val frame = bridge.tick(10L)
        val expectedEnvelope = HapticPattern.IMPACT.envelopeAt(10f / 140f)
        assertClose(0.95f * expectedEnvelope * 0.5f, frame.lowFrequency)
        assertClose(0.80f * expectedEnvelope * 0.5f, frame.highFrequency)
        assertClose(frame.lowFrequency, bridge.state.value.rumbleLow)
    }

    @Test
    fun bridge_masterScaleWhileIdleStoresScaleAndTreatsNaNAsZero() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.setMasterScale(0.25f)
        assertClose(0.25f, bridge.state.value.masterScale)
        assertTrue(sink.frames.isEmpty())

        bridge.setMasterScale(Float.NaN)
        assertClose(0f, bridge.state.value.masterScale)
        assertTrue(sink.frames.isEmpty())
    }

    @Test
    fun bridge_tickUpdatesLastTickEvenWhenIdle() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        val frame = bridge.tick(1_234L)
        assertFalse(frame.active)
        assertTrue(frame.isSilent)
        assertEquals(1_234L, frame.timestampMillis)
        assertEquals(1_234L, bridge.state.value.lastTickMillis)
        assertTrue(sink.frames.isEmpty())
    }

    @Test
    fun bridge_startHapticHelperPlaysAtCurrentTime() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.tick(100L)
        val frame = bridge.startHaptic(HapticPattern.PULSE, intensity = 0.5f)
        assertEquals(HapticPattern.PULSE, bridge.state.value.activePattern)
        assertEquals(100L, bridge.state.value.lastTickMillis)
        assertClose(0f, frame.lowFrequency) // pulse envelope starts at zero
        assertTrue(sink.frames.isEmpty())
    }

    @Test
    fun bridge_heartbeatProducesTwoRumblePeaksSeparatedBySilence() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.HEARTBEAT, startMillis = 0L)

        val firstBeat = bridge.tick(54L) // progress 0.15
        val gap = bridge.tick(137L) // progress ~0.38
        val secondBeat = bridge.tick(194L) // progress ~0.539
        val tail = bridge.tick(270L) // progress 0.75

        assertClose(0.80f, firstBeat.lowFrequency, 2e-3f)
        assertClose(0.22f, firstBeat.highFrequency, 2e-3f)
        assertTrue(gap.lowFrequency < 0.01f)
        assertTrue(secondBeat.lowFrequency > 0.55f)
        assertTrue(secondBeat.lowFrequency < firstBeat.lowFrequency)
        assertTrue(secondBeat.highFrequency > 0.14f)
        assertTrue(tail.lowFrequency < 0.001f)
        assertTrue(secondBeat.lowFrequency > gap.lowFrequency)
        assertEquals(4, sink.frames.size)
    }

    @Test
    fun bridge_engineIdleSustainsRumbleAcrossMidPattern() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.ENGINE_IDLE, startMillis = 0L)

        val attack = bridge.tick(0L)
        val early = bridge.tick(48L) // fade-in complete at 8%
        val middle = bridge.tick(300L) // 50%
        val finish = bridge.tick(600L)

        assertClose(0f, attack.lowFrequency)
        assertTrue(attack.active)
        assertTrue(early.lowFrequency in 0.35f..0.40f)
        assertTrue(middle.lowFrequency in 0.28f..0.36f)
        assertTrue(middle.highFrequency in 0.12f..0.18f)
        assertFalse(finish.active)
        assertClose(0f, finish.lowFrequency)
        assertEquals(4, sink.frames.size)
    }

    // ── Battery telemetry / throttling ──────────────────────────────────────

    @Test
    fun battery_alertThresholdsAreLowAt15AndCriticalAt5() {
        val healthy = ControllerBatteryInfo(levelPercent = 16)
        assertEquals(BatteryAlertLevel.NONE, healthy.alertLevel)
        assertEquals(BatteryAlertLevel.NONE, healthy.alert)
        assertFalse(healthy.isLowBattery)
        assertFalse(healthy.isCriticalBattery)

        val low = ControllerBatteryInfo(levelPercent = 15)
        assertEquals(BatteryAlertLevel.LOW, low.alertLevel)
        assertTrue(low.isLowBattery)
        assertFalse(low.isCriticalBattery)
        assertEquals(BatteryAlertLevel.LOW, ControllerBatteryInfo(levelPercent = 6).alertLevel)

        val critical = ControllerBatteryInfo(levelPercent = 5)
        assertEquals(BatteryAlertLevel.CRITICAL, critical.alertLevel)
        assertTrue(critical.isLowBattery)
        assertTrue(critical.isCriticalBattery)
        assertEquals(BatteryAlertLevel.CRITICAL, ControllerBatteryInfo(levelPercent = 0).alertLevel)
    }

    @Test
    fun battery_estimatedRemainingMinutesDefaultsForDischargeAndCharge() {
        assertEquals(480, ControllerBatteryInfo(levelPercent = 100).estimatedRemainingMinutes)
        assertEquals(240, ControllerBatteryInfo(levelPercent = 50).estimatedRemainingMinutes)
        assertEquals(72, ControllerBatteryInfo(levelPercent = 15).estimatedRemainingMinutes)
        assertEquals(0, ControllerBatteryInfo(levelPercent = 0).estimatedRemainingMinutes)

        assertEquals(45, ControllerBatteryInfo(levelPercent = 50, charging = true).estimatedRemainingMinutes)
        assertEquals(18, ControllerBatteryInfo(levelPercent = 80, charging = true).estimatedRemainingMinutes)
        assertEquals(0, ControllerBatteryInfo(levelPercent = 100, charging = true).estimatedRemainingMinutes)
        assertEquals(240, ControllerBatteryInfo.estimateRemainingMinutes(50, charging = false))
        assertEquals(45, ControllerBatteryInfo.estimateRemainingMinutes(50, charging = true))
        assertEquals(240, estimateControllerRemainingMinutes(levelPercent = 50, charging = false))
    }

    @Test
    fun battery_explicitEstimateAndChargeStateAreExposed() {
        val measured = ControllerBatteryInfo(
            levelPercent = 50,
            charging = false,
            estimatedRemainingMinutes = 33,
        )
        assertEquals(33, measured.estimatedRemainingMinutes)
        assertEquals(BatteryChargeState.DISCHARGING, measured.chargeState)
        assertFalse(measured.isCharging)
        assertEquals("50% · 33 min", measured.statusLabel)

        val charging = ControllerBatteryInfo(levelPercent = 80, charging = true)
        assertEquals(BatteryChargeState.CHARGING, charging.chargeState)
        assertTrue(charging.isCharging)
        assertEquals(18, charging.estimatedRemainingMinutes)
        assertEquals("Charging 80%", charging.statusLabel)

        val fullWhileCharging = ControllerBatteryInfo(levelPercent = 100, charging = true)
        assertEquals(BatteryChargeState.FULL, fullWhileCharging.chargeState)
        assertTrue(fullWhileCharging.isFull)
        assertEquals("Full 100%", fullWhileCharging.statusLabel)

        val fullIdle = ControllerBatteryInfo(levelPercent = 100, charging = false)
        assertTrue(fullIdle.isFull)
        assertEquals("Full 100%", fullIdle.statusLabel)
    }

    @Test
    fun battery_rejectsOutOfRangeConstruction() {
        assertThrows(IllegalArgumentException::class.java) { ControllerBatteryInfo(levelPercent = -1) }
        assertThrows(IllegalArgumentException::class.java) { ControllerBatteryInfo(levelPercent = 101) }
        assertThrows(IllegalArgumentException::class.java) {
            ControllerBatteryInfo(levelPercent = 50, estimatedRemainingMinutes = -5)
        }
    }

    @Test
    fun battery_saverRecommendationEngagesBelow20WhileNotCharging() {
        assertFalse(ControllerBatteryInfo(levelPercent = 20).batterySaverRecommended)
        assertFalse(ControllerBatteryInfo(levelPercent = 20).belowBatterySaverThreshold)
        assertTrue(ControllerBatteryInfo(levelPercent = 19).belowBatterySaverThreshold)
        assertTrue(ControllerBatteryInfo(levelPercent = 19).batterySaverRecommended)
        assertTrue(ControllerBatteryInfo(levelPercent = 15).batterySaverRecommended)
        assertFalse(ControllerBatteryInfo(levelPercent = 15, charging = true).batterySaverRecommended)
    }

    @Test
    fun bridge_updateBatteryClampsOutOfRangeReadings() {
        val bridge = GamepadHapticsBridge()
        val high = bridge.updateBattery(levelPercent = 150)
        assertEquals(100, high.levelPercent)
        assertEquals(100, bridge.state.value.battery.levelPercent)
        assertEquals(BatteryAlertLevel.NONE, bridge.state.value.batteryAlert)

        val low = bridge.updateBattery(levelPercent = -25)
        assertEquals(0, low.levelPercent)
        assertEquals(0, bridge.state.value.battery.levelPercent)
        assertEquals(BatteryAlertLevel.CRITICAL, bridge.state.value.batteryAlert)

        val prepared = ControllerBatteryInfo(levelPercent = 42, charging = true, estimatedRemainingMinutes = 54)
        val applied = bridge.updateBattery(prepared)
        assertSame(prepared, applied)
        assertEquals(prepared, bridge.state.value.battery)
        assertEquals(BatteryAlertLevel.NONE, bridge.state.value.batteryAlert)
        assertTrue(bridge.state.value.battery.isCharging)
    }

    @Test
    fun bridge_batteryAlertsEmitOnlyOnSeverityTransitions() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)

        bridge.updateBattery(levelPercent = 100)
        assertTrue(sink.batteryAlerts.isEmpty())

        bridge.updateBattery(levelPercent = 15)
        bridge.updateBattery(levelPercent = 14)
        bridge.updateBattery(levelPercent = 15)
        bridge.updateBattery(levelPercent = 6)
        assertEquals(listOf(BatteryAlertLevel.LOW), sink.batteryAlerts.map { it.first })
        assertEquals(15, sink.batteryAlerts.single().second.levelPercent)

        bridge.updateBattery(levelPercent = 5)
        bridge.updateBattery(levelPercent = 0)
        bridge.updateBattery(levelPercent = 4)
        assertEquals(
            listOf(BatteryAlertLevel.LOW, BatteryAlertLevel.CRITICAL),
            sink.batteryAlerts.map { it.first },
        )
        assertEquals(5, sink.batteryAlerts.last().second.levelPercent)

        bridge.updateBattery(levelPercent = 30)
        bridge.updateBattery(levelPercent = 16)
        bridge.updateBattery(levelPercent = 80)
        assertEquals(
            listOf(BatteryAlertLevel.LOW, BatteryAlertLevel.CRITICAL, BatteryAlertLevel.NONE),
            sink.batteryAlerts.map { it.first },
        )
        assertEquals(30, sink.batteryAlerts.last().second.levelPercent)
    }

    @Test
    fun bridge_batterySaverEngagesOnlyBelow20OnBattery() {
        val bridge = GamepadHapticsBridge()
        bridge.updateBattery(levelPercent = 20)
        assertFalse(bridge.state.value.batterySaverActive)
        assertFalse(bridge.state.value.batterySaverEngaged)

        bridge.updateBattery(levelPercent = 19)
        assertTrue(bridge.state.value.batterySaverActive)
        assertTrue(bridge.state.value.batterySaverEngaged)

        bridge.updateBattery(levelPercent = 15)
        assertTrue(bridge.state.value.batterySaverActive)

        bridge.updateBattery(levelPercent = 10, charging = true)
        assertFalse(bridge.state.value.batterySaverActive)
        assertTrue(bridge.state.value.isBatteryLow)

        bridge.updateBattery(levelPercent = 10, charging = false)
        assertTrue(bridge.state.value.batterySaverActive)
    }

    @Test
    fun bridge_lowBatteryHalvesActiveRumbleWhilePlaying() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.play(HapticPattern.IMPACT, intensity = 1f, startMillis = 0L)
        assertClose(0.95f, bridge.tick(0L).lowFrequency)

        bridge.updateBattery(levelPercent = 15, charging = false)
        val saved = bridge.tick(10L)
        val envelope = HapticPattern.IMPACT.envelopeAt(10f / 140f)
        assertClose(envelope, saved.envelope)
        assertClose(0.95f * envelope * 0.5f, saved.lowFrequency)
        assertClose(0.80f * envelope * 0.5f, saved.highFrequency)
        assertTrue(saved.batterySaverActive)
    }

    @Test
    fun bridge_batteryUpdateRefreshesActiveStateBeforeNextTick() {
        val bridge = GamepadHapticsBridge()
        bridge.play(HapticPattern.IMPACT, intensity = 1f, startMillis = 0L)
        assertClose(0.95f, bridge.state.value.rumbleLow)

        bridge.updateBattery(levelPercent = 10)
        assertClose(0.475f, bridge.state.value.rumbleLow)
        assertClose(0.400f, bridge.state.value.rumbleHigh)
        assertTrue(bridge.state.value.batterySaverActive)

        bridge.updateBattery(levelPercent = 10, charging = true)
        assertClose(0.95f, bridge.state.value.rumbleLow)
        assertFalse(bridge.state.value.batterySaverActive)
    }

    @Test
    fun bridge_batterySaverCanBeDisabledAndReenabled() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.updateBattery(levelPercent = 10)
        assertTrue(bridge.isBatterySaverEnabled)
        assertTrue(bridge.state.value.batterySaverActive)

        bridge.setBatterySaverEnabled(false)
        assertFalse(bridge.isBatterySaverEnabled)
        assertFalse(bridge.batterySaverEnabled)
        assertFalse(bridge.state.value.batterySaverActive)

        bridge.play(HapticPattern.IMPACT, startMillis = 100L)
        assertClose(0.95f, bridge.tick(100L).lowFrequency)

        bridge.setBatterySaverEnabled(true)
        assertTrue(bridge.state.value.batterySaverActive)
        assertClose(0.475f, bridge.tick(100L).lowFrequency)

        // Idempotent setter does not disturb state.
        val alertsBefore = sink.batteryAlerts.size
        bridge.setBatterySaverEnabled(true)
        assertEquals(alertsBefore, sink.batteryAlerts.size)
    }

    @Test
    fun bridge_canStartWithLowBatteryAlreadyInSaverMode() {
        val bridge = GamepadHapticsBridge(
            initialBattery = ControllerBatteryInfo(levelPercent = 12),
        )
        val state = bridge.state.value
        assertTrue(state.batterySaverActive)
        assertEquals(BatteryAlertLevel.LOW, state.batteryAlert)
        assertTrue(state.isBatteryLow)
        assertFalse(state.isBatteryCritical)
        assertClose(0.475f, bridge.play(HapticPattern.IMPACT, startMillis = 0L).lowFrequency)
    }

    // ── Lightbar / player LED sync ──────────────────────────────────────────

    @Test
    fun led_paletteMirrorsEveryAuraMode() {
        assertEquals(ControllerLedColor.PRISM_CYAN, ControllerLedColor.forMode(AuraMode.COMMAND_CENTER))
        assertEquals(ControllerLedColor.DIM_AMBER, ControllerLedColor.forMode(AuraMode.IMAX_CINEMA))
        assertEquals(ControllerLedColor.CRIMSON, ControllerLedColor.forMode(AuraMode.HYPER_GAMING))
        assertEquals(ControllerLedColor.FOCUS_VIOLET, ControllerLedColor.forMode(AuraMode.FOCUS_POD))
        assertEquals(ControllerLedColor.PARTY_MAGENTA, ControllerLedColor.forMode(AuraMode.SPATIAL_PARTY))
        assertEquals(5, AuraMode.entries.size)

        assertEquals(ControllerLedColor(0xFF, 0x3B, 0x5C), ControllerLedColor.CRIMSON)
        assertEquals(ControllerLedColor(0x38, 0xBD, 0xF8), ControllerLedColor.PRISM_CYAN)
        assertEquals(ControllerLedColor(0xB4, 0x6A, 0x1E), ControllerLedColor.DIM_AMBER)
        assertEquals(ControllerLedColor(0x22, 0xD3, 0xEE), ControllerLedColor.PULSING_CYAN)
        assertEquals(ControllerLedColor.PULSING_CYAN, ControllerLedColor.VOICE_CYAN)
    }

    @Test
    fun led_colorHelpersConvertBetweenHexRgbAndBytes() {
        assertEquals("#FF3B5C", ControllerLedColor.CRIMSON.toHex())
        assertEquals(0xFF3B5C, ControllerLedColor.CRIMSON.toRgbInt())
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0x3B, 0x5C),
            ControllerLedColor.CRIMSON.toByteArray(),
        )
        assertEquals(ControllerLedColor.CRIMSON, ControllerLedColor.fromHex("#FF3B5C"))
        assertEquals(ControllerLedColor.PRISM_CYAN, ControllerLedColor.fromHex("38bdf8"))
        assertEquals(ControllerLedColor.OFF, ControllerLedColor.fromHex(" #000000 "))

        assertThrows(IllegalArgumentException::class.java) { ControllerLedColor.fromHex("#FFF") }
        assertThrows(IllegalArgumentException::class.java) { ControllerLedColor.fromHex("#GGGGGG") }
        assertThrows(IllegalArgumentException::class.java) { ControllerLedColor(-1, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { ControllerLedColor(0, 256, 0) }
        assertThrows(IllegalArgumentException::class.java) { ControllerLedColor(0, 0, 999) }
    }

    @Test
    fun led_colorScalingRoundsAndClampsBrightness() {
        assertEquals(ControllerLedColor(128, 30, 46), ControllerLedColor.CRIMSON.scaled(0.5f))
        assertEquals(ControllerLedColor.OFF, ControllerLedColor.CRIMSON.scaled(0f))
        assertEquals(ControllerLedColor.OFF, ControllerLedColor.CRIMSON.scaled(-3f))
        assertEquals(ControllerLedColor.CRIMSON, ControllerLedColor.CRIMSON.scaled(2f))
        assertEquals(ControllerLedColor.OFF, ControllerLedColor.CRIMSON.scaled(Float.NaN))
    }

    @Test
    fun bridge_initialLedMatchesInitialMode() {
        val crimsonBridge = GamepadHapticsBridge(initialMode = AuraMode.HYPER_GAMING)
        assertEquals(ControllerLedColor.CRIMSON, crimsonBridge.state.value.ledColor)
        assertFalse(crimsonBridge.state.value.ledPulsing)
        assertClose(1f, crimsonBridge.state.value.ledBrightness, 0f)
        assertEquals(ControllerLedState.PLAYER_LEDS_ALL, crimsonBridge.state.value.playerLedsMask)
        assertEquals(ControllerLedColor.CRIMSON, crimsonBridge.state.value.effectiveLedColor)

        val cinemaBridge = GamepadHapticsBridge(initialMode = AuraMode.IMAX_CINEMA)
        assertEquals(ControllerLedColor.DIM_AMBER, cinemaBridge.state.value.ledColor)
        assertFalse(cinemaBridge.state.value.ledPulsing)
    }

    @Test
    fun bridge_setModeSyncsLedColorAndDispatchesOnlyOnChange() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink, initialMode = AuraMode.COMMAND_CENTER)

        bridge.setMode(AuraMode.HYPER_GAMING)
        assertEquals(AuraMode.HYPER_GAMING, bridge.state.value.auraMode)
        assertEquals(ControllerLedColor.CRIMSON, bridge.state.value.ledColor)
        assertFalse(bridge.state.value.ledPulsing)
        assertEquals(1, sink.ledUpdates.size)
        assertEquals(ControllerLedColor.CRIMSON, sink.ledUpdates.single().color)

        // Same mode -> identical LED state -> no redundant dispatch.
        bridge.setMode(AuraMode.HYPER_GAMING)
        assertEquals(1, sink.ledUpdates.size)

        bridge.setMode(AuraMode.IMAX_CINEMA)
        assertEquals(ControllerLedColor.DIM_AMBER, bridge.state.value.ledColor)
        assertEquals(2, sink.ledUpdates.size)
        assertEquals(ControllerLedColor.DIM_AMBER, sink.ledUpdates.last().color)

        bridge.setMode(AuraMode.FOCUS_POD)
        assertEquals(ControllerLedColor.FOCUS_VIOLET, bridge.state.value.ledColor)
        bridge.setMode(AuraMode.SPATIAL_PARTY)
        assertEquals(ControllerLedColor.PARTY_MAGENTA, bridge.state.value.ledColor)
        assertEquals(4, sink.ledUpdates.size)
    }

    @Test
    fun bridge_voiceListeningOverridesLedWithPulsingCyan() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink, initialMode = AuraMode.HYPER_GAMING)
        bridge.setVoiceListening(listening = true, atMillis = 1_000L)

        val state = bridge.state.value
        assertTrue(state.voiceListening)
        assertEquals(ControllerLedColor.PULSING_CYAN, state.ledColor)
        assertTrue(state.ledPulsing)
        assertClose(0f, state.ledPulsePhase, 0f)
        assertClose(0.30f, state.ledBrightness)
        assertEquals(ControllerLedColor.PULSING_CYAN.scaled(0.30f), state.effectiveLedColor)

        assertEquals(1, sink.ledUpdates.size)
        val dispatched = sink.ledUpdates.single()
        assertTrue(dispatched.pulsing)
        assertEquals(ControllerLedColor.PULSING_CYAN, dispatched.color)
        assertClose(0.30f, dispatched.brightness)
    }

    @Test
    fun bridge_voicePulseBrightnessOscillatesWithTicks() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink, initialMode = AuraMode.COMMAND_CENTER)
        bridge.setVoiceListening(true, atMillis = 1_000L)
        val initialDispatches = sink.ledUpdates.size

        bridge.tick(1_300L) // 300ms -> phase 0.25 -> brightness 0.65
        assertClose(0.25f, bridge.state.value.ledPulsePhase)
        assertClose(0.65f, bridge.state.value.ledBrightness)
        assertEquals(ControllerLedColor.PULSING_CYAN.scaled(0.65f), bridge.state.value.effectiveLedColor)

        bridge.tick(1_600L) // 600ms -> phase 0.5 -> full brightness
        assertClose(0.5f, bridge.state.value.ledPulsePhase)
        assertClose(1.0f, bridge.state.value.ledBrightness)

        bridge.tick(1_900L) // 900ms -> phase 0.75 -> brightness 0.65
        assertClose(0.75f, bridge.state.value.ledPulsePhase)
        assertClose(0.65f, bridge.state.value.ledBrightness)

        bridge.tick(2_200L) // 1200ms -> phase wraps to 0 -> minimum brightness
        assertClose(0f, bridge.state.value.ledPulsePhase)
        assertClose(0.30f, bridge.state.value.ledBrightness)

        assertTrue(sink.ledUpdates.size >= initialDispatches + 4)
        assertEquals(bridge.state.value.led, sink.ledUpdates.last())
    }

    @Test
    fun bridge_voiceStopRestoresActiveModeColorAfterModeChange() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink, initialMode = AuraMode.HYPER_GAMING)
        bridge.setVoiceListening(true, atMillis = 1_000L)
        bridge.setMode(AuraMode.IMAX_CINEMA)

        // Mode changed underneath, but the voice override keeps pulsing cyan.
        assertEquals(AuraMode.IMAX_CINEMA, bridge.state.value.auraMode)
        assertEquals(ControllerLedColor.PULSING_CYAN, bridge.state.value.ledColor)
        assertTrue(bridge.state.value.ledPulsing)
        assertEquals(1, sink.ledUpdates.size)

        bridge.tick(1_300L)
        bridge.setVoiceListening(false, atMillis = 1_500L)

        val state = bridge.state.value
        assertFalse(state.voiceListening)
        assertEquals(ControllerLedColor.DIM_AMBER, state.ledColor)
        assertFalse(state.ledPulsing)
        assertClose(0f, state.ledPulsePhase, 0f)
        assertClose(1f, state.ledBrightness, 0f)
        assertEquals(ControllerLedColor.DIM_AMBER, state.effectiveLedColor)
        assertEquals(state.led, sink.ledUpdates.last())
    }

    @Test
    fun bridge_voiceListeningIsIdempotentUntilStateFlips() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.setVoiceListening(true, atMillis = 1_000L)
        bridge.tick(1_300L)
        val updatesBefore = sink.ledUpdates.size
        assertClose(0.25f, bridge.state.value.ledPulsePhase)

        // Repeating true is a no-op and does not restart the pulse.
        bridge.setVoiceListening(true, atMillis = 1_400L)
        assertEquals(updatesBefore, sink.ledUpdates.size)
        assertClose(0.25f, bridge.state.value.ledPulsePhase)

        bridge.setVoiceListening(false)
        bridge.setVoiceListening(true, atMillis = 2_000L)
        assertClose(0f, bridge.state.value.ledPulsePhase)
        assertClose(0.30f, bridge.state.value.ledBrightness)
        assertEquals(updatesBefore + 2, sink.ledUpdates.size)
    }

    @Test
    fun bridge_syncVoiceStateMapsOnlyListeningToPulse() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink, initialMode = AuraMode.COMMAND_CENTER)

        bridge.syncVoiceState(VoiceState.LISTENING, atMillis = 500L)
        assertTrue(bridge.state.value.voiceListening)
        assertEquals(ControllerLedColor.PULSING_CYAN, bridge.state.value.ledColor)
        assertTrue(bridge.state.value.ledPulsing)

        bridge.syncVoiceState(VoiceState.THINKING, atMillis = 600L)
        assertFalse(bridge.state.value.voiceListening)
        assertEquals(ControllerLedColor.PRISM_CYAN, bridge.state.value.ledColor)
        assertFalse(bridge.state.value.ledPulsing)

        bridge.syncVoiceState(VoiceState.SPEAKING, atMillis = 700L)
        bridge.syncVoiceState(VoiceState.CLONING, atMillis = 800L)
        bridge.syncVoiceState(VoiceState.IDLE, atMillis = 900L)
        assertEquals(2, sink.ledUpdates.size)
    }

    @Test
    fun bridge_ledStateRejectsOversizedPlayerLedMask() {
        assertThrows(IllegalArgumentException::class.java) {
            ControllerLedState(color = ControllerLedColor.CRIMSON, playerLedsMask = 0x20)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControllerLedState(color = ControllerLedColor.CRIMSON, playerLedsMask = -1)
        }
        val solid = ControllerLedState.solid(ControllerLedColor.CRIMSON)
        assertEquals(ControllerLedState.PLAYER_LEDS_ALL, solid.playerLedsMask)
        assertFalse(solid.pulsing)
        assertClose(1f, solid.brightness, 0f)
        assertTrue(solid.isVisible)
        assertFalse(ControllerLedState.solid(ControllerLedColor.OFF).isVisible)
    }

    // ── Bridge: adaptive-trigger dispatch ───────────────────────────────────

    @Test
    fun bridge_setAdaptiveTriggersStoresAndDispatchesPair() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        val left = AdaptiveTriggerEffect.VIBRATION(startPos = 2, amplitude = 5, frequencyHz = 40)
        val right = AdaptiveTriggerEffect.WEAPON_BREAKPOINT(startPos = 2, endPos = 5, force = 6)

        bridge.setAdaptiveTriggers(left, right)

        assertSame(left, bridge.state.value.leftTrigger)
        assertSame(right, bridge.state.value.rightTrigger)
        assertEquals(listOf(left to right), sink.triggerUpdates)
        assertBytes(
            intArrayOf(0x25, 0x24, 0x00, 0x05, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            bridge.state.value.rightTrigger.encode(),
        )
    }

    @Test
    fun bridge_leftAndRightTriggersUpdateIndependently() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        val left = AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(startPos = 2, force = 5)
        val right = AdaptiveTriggerEffect.SECTION_RESISTANCE(startPos = 3, endPos = 7, force = 4)

        bridge.setLeftTrigger(left)
        assertSame(left, bridge.state.value.leftTrigger)
        assertSame(AdaptiveTriggerEffect.OFF, bridge.state.value.rightTrigger)
        assertEquals(left to AdaptiveTriggerEffect.OFF, sink.triggerUpdates[0])

        bridge.setRightTrigger(right)
        assertSame(left, bridge.state.value.leftTrigger)
        assertSame(right, bridge.state.value.rightTrigger)
        assertEquals(left to right, sink.triggerUpdates[1])
        assertEquals(2, sink.triggerUpdates.size)
    }

    @Test
    fun bridge_clearAdaptiveTriggersResetsBothToHardwareOff() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)
        bridge.setAdaptiveTriggers(
            AdaptiveTriggerEffect.CONTINUOUS_RESISTANCE(0, 8),
            AdaptiveTriggerEffect.VIBRATION(1, 8, 255),
        )
        bridge.clearAdaptiveTriggers()

        assertSame(AdaptiveTriggerEffect.OFF, bridge.state.value.leftTrigger)
        assertSame(AdaptiveTriggerEffect.OFF, bridge.state.value.rightTrigger)
        assertTrue(bridge.state.value.leftTrigger.isOff)
        assertTrue(bridge.state.value.rightTrigger.isOff)
        assertEquals(
            AdaptiveTriggerEffect.OFF to AdaptiveTriggerEffect.OFF,
            sink.triggerUpdates.last(),
        )
        assertBytes(offBytes, bridge.state.value.leftTrigger.encode())
        assertBytes(offBytes, bridge.state.value.rightTrigger.encode())
    }

    // ── Thermal telemetry ───────────────────────────────────────────────────

    @Test
    fun thermal_thresholdsClassifyTemperatureIntoFourStates() {
        assertEquals(ControllerThermalState.NOMINAL, controllerThermalStateFor(32f))
        assertEquals(ControllerThermalState.NOMINAL, controllerThermalStateFor(44.9f))
        assertEquals(ControllerThermalState.WARM, controllerThermalStateFor(45f))
        assertEquals(ControllerThermalState.WARM, controllerThermalStateFor(54.9f))
        assertEquals(ControllerThermalState.HOT, controllerThermalStateFor(55f))
        assertEquals(ControllerThermalState.HOT, controllerThermalStateFor(64.9f))
        assertEquals(ControllerThermalState.THROTTLED, controllerThermalStateFor(65f))
        assertEquals(ControllerThermalState.THROTTLED, controllerThermalStateFor(95f))
        assertEquals(ControllerThermalState.NOMINAL, controllerThermalStateFor(Float.NaN))

        assertEquals(ControllerThermalState.WARM, ControllerThermalInfo(temperatureCelsius = 50f).state)
        assertEquals(ControllerThermalInfo.DEFAULT_TEMPERATURE_CELSIUS, ControllerThermalInfo().temperatureCelsius)
        assertThrows(IllegalArgumentException::class.java) { ControllerThermalInfo(Float.NaN) }
    }

    @Test
    fun bridge_updateThermalDispatchesOnlyOnStateChange() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)

        val same = bridge.updateThermal(33f)
        assertEquals(ControllerThermalState.NOMINAL, same.state)
        assertTrue(sink.thermalUpdates.isEmpty())

        val warm = bridge.updateThermal(50f)
        assertEquals(ControllerThermalState.WARM, warm.state)
        assertEquals(50f, bridge.state.value.thermal.temperatureCelsius)
        assertEquals(1, sink.thermalUpdates.size)
        assertEquals(ControllerThermalState.WARM, sink.thermalUpdates.single().state)

        bridge.updateThermal(51f)
        assertEquals(1, sink.thermalUpdates.size)

        bridge.updateThermal(70f)
        assertEquals(ControllerThermalState.THROTTLED, bridge.state.value.thermal.state)
        assertEquals(2, sink.thermalUpdates.size)

        bridge.updateThermal(ControllerThermalInfo(30f))
        assertEquals(ControllerThermalState.NOMINAL, bridge.state.value.thermal.state)
        assertEquals(3, sink.thermalUpdates.size)
        assertEquals(listOf(
            ControllerThermalState.WARM,
            ControllerThermalState.THROTTLED,
            ControllerThermalState.NOMINAL,
        ), sink.thermalUpdates.map { it.state })
    }

    @Test
    fun bridge_updateThermalClampsRangeAndSanitizesNaN() {
        val sink = RecordingSink()
        val bridge = GamepadHapticsBridge(sink = sink)

        val hot = bridge.updateThermal(500f)
        assertEquals(ControllerThermalInfo.MAX_TEMPERATURE_CELSIUS, hot.temperatureCelsius, 0f)
        assertEquals(ControllerThermalState.THROTTLED, hot.state)

        val cold = bridge.updateThermal(-500f)
        assertEquals(ControllerThermalInfo.MIN_TEMPERATURE_CELSIUS, cold.temperatureCelsius, 0f)
        assertEquals(ControllerThermalState.NOMINAL, cold.state)

        val sanitized = bridge.updateThermal(Float.NaN)
        assertEquals(ControllerThermalInfo.DEFAULT_TEMPERATURE_CELSIUS, sanitized.temperatureCelsius, 0f)
        assertEquals(ControllerThermalState.NOMINAL, sanitized.state)
        assertEquals(2, sink.thermalUpdates.size)
    }

    // ── Sink / state conveniences ───────────────────────────────────────────

    @Test
    fun sink_noOpInstanceAcceptsEveryCallback() {
        val sink = HapticTransportSink.NONE
        assertSame(sink, HapticTransportSink.noOp())
        sink.onHapticFrame(HapticFrame.idle(5L))
        sink.onLedUpdate(ControllerLedState.solid(ControllerLedColor.CRIMSON))
        sink.onAdaptiveTriggers(AdaptiveTriggerEffect.OFF, AdaptiveTriggerEffect.OFF)
        sink.onBatteryAlert(BatteryAlertLevel.LOW, ControllerBatteryInfo(levelPercent = 15))
        sink.onThermalState(ControllerThermalInfo(50f))
    }

    @Test
    fun state_exposesConvenienceAliasesForMotorIntensityLedAndBattery() {
        val led = ControllerLedState(
            color = ControllerLedColor.PRISM_CYAN,
            pulsing = true,
            pulsePhase = 0.5f,
            brightness = 0.8f,
        )
        val state = HapticsBridgeState(
            activePattern = HapticPattern.PULSE,
            rumbleLow = 0.3f,
            rumbleHigh = 0.2f,
            isHapticActive = true,
            battery = ControllerBatteryInfo(levelPercent = 10),
            batterySaverActive = true,
            batteryAlert = BatteryAlertLevel.LOW,
            led = led,
        )
        assertClose(0.3f, state.lowMotorIntensity, 0f)
        assertClose(0.2f, state.highFrequencyIntensity, 0f)
        assertClose(0.3f, state.lowFrequencyIntensity, 0f)
        assertClose(0.2f, state.highMotorIntensity, 0f)
        assertTrue(state.rumbleActive)
        assertTrue(state.batterySaverEngaged)
        assertTrue(state.isBatteryLow)
        assertFalse(state.isBatteryCritical)
        assertEquals(BatteryAlertLevel.LOW, state.batteryAlert)
        assertTrue(state.ledPulsing)
        assertClose(0.5f, state.ledPulsePhase, 0f)
        assertClose(0.8f, state.ledBrightness, 0f)
        assertEquals(ControllerLedColor.PRISM_CYAN.scaled(0.8f), state.effectiveLedColor)
        assertNotNull(state.led)
    }
}

private fun ByteArray.toInts(): IntArray = IntArray(size) { this[it].toInt() and 0xFF }
