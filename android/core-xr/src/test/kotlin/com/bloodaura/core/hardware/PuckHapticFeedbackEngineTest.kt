package com.bloodaura.core.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class PuckHapticFeedbackEngineTest {

    private fun engine(
        intensity: Float = 1f,
        battery: Float = 100f,
        dnd: Boolean = false,
        allowBoundary: Boolean = true,
        cooldownMs: Long = PuckHapticFeedbackEngine.DEFAULT_MIN_INTER_PULSE_COOLDOWN_MS,
    ): PuckHapticFeedbackEngine = PuckHapticFeedbackEngine(
        initialIntensity = intensity,
        initialBatteryPercent = battery,
        initialDndEnabled = dnd,
        allowBoundaryBumpInDnd = allowBoundary,
        minInterPulseCooldownMs = cooldownMs,
    )

    private fun assertClose(expected: Float, actual: Float, delta: Float = 1e-4f) {
        assertEquals(expected, actual, delta)
    }

    private fun amplitudesOf(segments: List<HapticSegment>): List<Int> = segments.map { it.amplitude }

    // ───────────────────────────────────────────────────────────────────────
    // Pattern catalogue & raw LRA waveforms
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun patterns_containAllSevenCuesInDeclaredOrder() {
        assertEquals(
            listOf(
                HapticPattern.PINCH_CONFIRM,
                HapticPattern.WINDOW_SNAP,
                HapticPattern.DIMMER_TICK,
                HapticPattern.RADIAL_DETENT,
                HapticPattern.VOICE_WAKE,
                HapticPattern.BOUNDARY_BUMP,
                HapticPattern.ERROR_DOUBLE_TAP,
            ),
            HapticPattern.entries.toList(),
        )
    }

    @Test
    fun typealiasPuckHapticPattern_resolvesToSameEnum() {
        val alias: PuckHapticPattern = HapticPattern.PINCH_CONFIRM
        assertEquals(HapticPattern.PINCH_CONFIRM, alias)
    }

    @Test
    fun rawWaveforms_matchCueDesign() {
        assertEquals(
            listOf(
                HapticSegment(16, 220, 190),
                HapticSegment(12, 150, 170),
            ),
            HapticPattern.PINCH_CONFIRM.segments,
        )
        assertEquals(
            listOf(
                HapticSegment(22, 245, 165),
                HapticSegment(10, 120, 145),
            ),
            HapticPattern.WINDOW_SNAP.segments,
        )
        assertEquals(
            listOf(HapticSegment(8, 110, 200)),
            HapticPattern.DIMMER_TICK.segments,
        )
        assertEquals(
            listOf(HapticSegment(10, 150, 180)),
            HapticPattern.RADIAL_DETENT.segments,
        )
        assertEquals(
            listOf(
                HapticSegment(24, 140, 155),
                HapticSegment(32, 215, 185),
            ),
            HapticPattern.VOICE_WAKE.segments,
        )
        assertEquals(
            listOf(
                HapticSegment(24, 240, 140),
                HapticSegment(18, 0, 140),
                HapticSegment(24, 240, 140),
            ),
            HapticPattern.BOUNDARY_BUMP.segments,
        )
        assertEquals(
            listOf(
                HapticSegment(26, 250, 195),
                HapticSegment(34, 0, 195),
                HapticSegment(26, 250, 195),
            ),
            HapticPattern.ERROR_DOUBLE_TAP.segments,
        )
    }

    @Test
    fun everyPattern_hasValidTimedSegmentsWithinLraLimits() {
        for (pattern in HapticPattern.entries) {
            assertTrue("${pattern.name} must have segments", pattern.segments.isNotEmpty())
            for (segment in pattern.segments) {
                assertTrue("${pattern.name} duration must be positive", segment.durationMs > 0)
                assertTrue(
                    "${pattern.name} amplitude ${segment.amplitude} out of 0..255",
                    segment.amplitude in PuckHapticFeedbackEngine.AMPLITUDE_MIN..PuckHapticFeedbackEngine.AMPLITUDE_MAX,
                )
                assertTrue(
                    "${pattern.name} frequency ${segment.frequencyHz} outside LRA band",
                    segment.frequencyHz in PuckHapticFeedbackEngine.MIN_FREQUENCY_HZ..PuckHapticFeedbackEngine.MAX_FREQUENCY_HZ,
                )
            }
            assertEquals(
                pattern.segments.sumOf { it.durationMs },
                pattern.totalDurationMs,
            )
            assertEquals(
                pattern.segments.maxOf { it.amplitude },
                pattern.peakAmplitude,
            )
            assertEquals(
                pattern.segments.count { it.amplitude > 0 },
                pattern.activePulseCount,
            )
            assertTrue("${pattern.name} must drive the LRA at least once", pattern.activePulseCount >= 1)
            assertTrue("${pattern.name} peak must be positive", pattern.peakAmplitude > 0)
            assertTrue("${pattern.name} must stay short", pattern.totalDurationMs <= 250)
        }
    }

    @Test
    fun lraConstants_matchComputePuckDriverLimits() {
        assertEquals(0, PuckHapticFeedbackEngine.AMPLITUDE_MIN)
        assertEquals(255, PuckHapticFeedbackEngine.AMPLITUDE_MAX)
        assertEquals(100, PuckHapticFeedbackEngine.MIN_FREQUENCY_HZ)
        assertEquals(250, PuckHapticFeedbackEngine.MAX_FREQUENCY_HZ)
        assertTrue(
            PuckHapticFeedbackEngine.RESONANT_FREQUENCY_HZ in
                PuckHapticFeedbackEngine.MIN_FREQUENCY_HZ..PuckHapticFeedbackEngine.MAX_FREQUENCY_HZ,
        )
        assertEquals(15f, PuckHapticFeedbackEngine.BATTERY_SAVER_THRESHOLD_PERCENT, 0f)
        assertEquals(0.60f, PuckHapticFeedbackEngine.BATTERY_SAVER_AMPLITUDE_SCALE, 0f)
        assertEquals(50L, PuckHapticFeedbackEngine.DEFAULT_MIN_INTER_PULSE_COOLDOWN_MS)
    }

    @Test
    fun everyPattern_hasUniqueNonBlankDisplayName() {
        val names = HapticPattern.entries.map { it.displayName }
        for (name in names) {
            assertTrue(name.isNotBlank())
        }
        assertEquals(HapticPattern.entries.size, names.toSet().size)
    }

    @Test
    fun onlyBoundaryBump_isMarkedAsSafetyCue() {
        val safetyCues = HapticPattern.entries.filter { it.isSafetyCue }
        assertEquals(listOf(HapticPattern.BOUNDARY_BUMP), safetyCues)
        for (pattern in HapticPattern.entries) {
            assertEquals(pattern == HapticPattern.BOUNDARY_BUMP, pattern.isSafetyCue)
        }
    }

    @Test
    fun pinchConfirm_isTwoStageCrispCue() {
        val pattern = HapticPattern.PINCH_CONFIRM
        assertEquals(2, pattern.segments.size)
        assertEquals(28, pattern.totalDurationMs)
        assertEquals(220, pattern.peakAmplitude)
        assertTrue(pattern.segments[1].amplitude < pattern.segments[0].amplitude)
    }

    @Test
    fun windowSnap_isStrongerAndLongerThanPinchConfirm() {
        assertTrue(HapticPattern.WINDOW_SNAP.peakAmplitude > HapticPattern.PINCH_CONFIRM.peakAmplitude)
        assertTrue(HapticPattern.WINDOW_SNAP.totalDurationMs > HapticPattern.PINCH_CONFIRM.totalDurationMs)
        assertEquals(32, HapticPattern.WINDOW_SNAP.totalDurationMs)
    }

    @Test
    fun singlePulseCues_dimmerTickAndRadialDetent() {
        val tick = HapticPattern.DIMMER_TICK
        val detent = HapticPattern.RADIAL_DETENT
        assertEquals(1, tick.segments.size)
        assertEquals(1, detent.segments.size)
        assertEquals(1, tick.activePulseCount)
        assertEquals(1, detent.activePulseCount)
        assertTrue(tick.totalDurationMs <= 12)
        assertTrue(detent.totalDurationMs <= 12)
        assertTrue(tick.peakAmplitude < detent.peakAmplitude)
        assertTrue(tick.totalDurationMs < detent.totalDurationMs)
    }

    @Test
    fun voiceWake_risesInAmplitudeAndFrequency() {
        val segments = HapticPattern.VOICE_WAKE.segments
        assertEquals(2, segments.size)
        assertTrue(segments[1].amplitude > segments[0].amplitude)
        assertTrue(segments[1].frequencyHz > segments[0].frequencyHz)
        assertTrue(segments[1].durationMs > segments[0].durationMs)
        assertEquals(56, HapticPattern.VOICE_WAKE.totalDurationMs)
    }

    @Test
    fun errorDoubleTap_containsTwoActivePulsesSeparatedBySilentGap() {
        val pattern = HapticPattern.ERROR_DOUBLE_TAP
        assertEquals(3, pattern.segments.size)
        assertEquals(2, pattern.activePulseCount)
        assertEquals(86, pattern.totalDurationMs)
        assertTrue(pattern.segments[0].isGap.not())
        assertTrue(pattern.segments[1].isGap)
        assertTrue(pattern.segments[2].isGap.not())
        assertEquals(pattern.segments[0].amplitude, pattern.segments[2].amplitude)
        assertEquals(pattern.segments[0].durationMs, pattern.segments[2].durationMs)
        assertEquals(0, pattern.segments[1].amplitude)
        assertEquals(34, pattern.segments[1].durationMs)
        assertEquals(250, pattern.peakAmplitude)
    }

    @Test
    fun boundaryBump_containsTwoMatchedActivePulsesSeparatedByGap() {
        val pattern = HapticPattern.BOUNDARY_BUMP
        assertEquals(3, pattern.segments.size)
        assertEquals(2, pattern.activePulseCount)
        assertEquals(66, pattern.totalDurationMs)
        assertEquals(pattern.segments[0], pattern.segments[2])
        assertTrue(pattern.segments[1].isGap)
        assertEquals(18, pattern.segments[1].durationMs)
        assertEquals(240, pattern.peakAmplitude)
    }

    @Test
    fun hapticSegment_isGapOnlyWhenAmplitudeIsZero() {
        assertTrue(HapticSegment(durationMs = 5, amplitude = 0, frequencyHz = 175).isGap)
        assertFalse(HapticSegment(durationMs = 5, amplitude = 1, frequencyHz = 175).isGap)
        assertFalse(HapticSegment(durationMs = 5, amplitude = 255, frequencyHz = 175).isGap)
    }

    @Test
    fun waveform_returnsPatternSegments() {
        val engine = engine()
        for (pattern in HapticPattern.entries) {
            assertEquals(pattern.segments, engine.waveform(pattern))
        }
    }

    // ───────────────────────────────────────────────────────────────────────
    // State, defaults & sanitisation
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun newEngine_exposesCalmFullStrengthDefaults() {
        val engine = engine()
        assertEquals(PuckHapticState(), engine.state.value)
        assertEquals(1f, engine.intensity, 0f)
        assertEquals(100f, engine.batteryPercent, 0f)
        assertFalse(engine.dndEnabled)
        assertTrue(engine.allowBoundaryBumpInDnd)
        assertFalse(engine.batterySaverActive)
        assertEquals(1f, engine.amplitudeScale, 0f)
        assertEquals(50L, engine.minInterPulseCooldownMs)
        assertNull(engine.lastCueEndMillis)
    }

    @Test
    fun constructor_sanitizesOutOfRangeInitialValues() {
        val engine = engine(intensity = 2.5f, battery = -12f, dnd = true, allowBoundary = false)
        assertEquals(1f, engine.intensity, 0f)
        assertEquals(0f, engine.batteryPercent, 0f)
        assertTrue(engine.batterySaverActive)
        assertEquals(0.60f, engine.amplitudeScale, 1e-4f)
        assertTrue(engine.dndEnabled)
        assertFalse(engine.allowBoundaryBumpInDnd)
    }

    @Test
    fun constructor_mapsNaNInitialValuesToSafeSilentState() {
        val engine = engine(intensity = Float.NaN, battery = Float.NaN)
        assertEquals(0f, engine.intensity, 0f)
        assertEquals(0f, engine.batteryPercent, 0f)
        assertTrue(engine.batterySaverActive)
        assertEquals(0f, engine.amplitudeScale, 0f)
        val cue = engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertEquals(HapticCueStatus.SUPPRESSED_SILENT, cue.status)
    }

    @Test
    fun setIntensity_clampsToUnitRangeAndHandlesNaN() {
        val engine = engine()
        assertEquals(0.4f, engine.setIntensity(0.4f), 0f)
        assertEquals(0.4f, engine.intensity, 0f)
        assertEquals(1f, engine.setIntensity(1.8f), 0f)
        assertEquals(1f, engine.intensity, 0f)
        assertEquals(0f, engine.setIntensity(-0.3f), 0f)
        assertEquals(0f, engine.intensity, 0f)
        assertEquals(0f, engine.setIntensity(Float.NaN), 0f)
        assertEquals(0f, engine.intensity, 0f)
        assertEquals(1f, engine.setIntensity(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun setBatteryPercent_clampsToZeroHundredAndHandlesNaN() {
        val engine = engine()
        assertEquals(42f, engine.setBatteryPercent(42f), 0f)
        assertEquals(42f, engine.batteryPercent, 0f)
        assertFalse(engine.batterySaverActive)

        assertEquals(0f, engine.setBatteryPercent(-5f), 0f)
        assertEquals(0f, engine.batteryPercent, 0f)
        assertTrue(engine.batterySaverActive)

        assertEquals(100f, engine.setBatteryPercent(140f), 0f)
        assertEquals(100f, engine.batteryPercent, 0f)
        assertFalse(engine.batterySaverActive)

        assertEquals(100f, engine.setBatteryPercent(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, engine.setBatteryPercent(Float.NaN), 0f)
        assertEquals(0f, engine.batteryPercent, 0f)
        assertTrue(engine.batterySaverActive)

        assertEquals(0f, engine.setBatteryPercent(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun stateFlow_reflectsAllMutationsAndDerivedAmplitudeScale() {
        val engine = engine()
        engine.setIntensity(0.35f)
        engine.setBatteryPercent(12f)
        engine.setDndEnabled(true)
        engine.setAllowBoundaryBumpInDnd(false)

        assertEquals(
            PuckHapticState(
                intensity = 0.35f,
                batteryPercent = 12f,
                dndEnabled = true,
                allowBoundaryBumpInDnd = false,
            ),
            engine.state.value,
        )
        assertTrue(engine.batterySaverActive)
        assertClose(0.35f * 0.60f, engine.amplitudeScale)

        engine.configureDnd(enabled = false, allowBoundaryBump = true)
        assertFalse(engine.dndEnabled)
        assertTrue(engine.allowBoundaryBumpInDnd)

        engine.setBatteryPercent(15f)
        assertFalse(engine.batterySaverActive)
        assertClose(0.35f, engine.amplitudeScale)
    }

    @Test
    fun stateDerivedProperties_areSafeForUnsanitisedValues() {
        assertFalse(PuckHapticState(batteryPercent = Float.NaN).batterySaverActive)
        assertEquals(0f, PuckHapticState(intensity = Float.NaN).amplitudeScale, 0f)
        assertEquals(1f, PuckHapticState(intensity = 3f).amplitudeScale, 0f)
        assertEquals(0f, PuckHapticState(intensity = -3f).amplitudeScale, 0f)
        assertEquals(0.60f, PuckHapticState(intensity = 1f, batteryPercent = 10f).amplitudeScale, 1e-4f)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Intensity & battery-saver amplitude scaling
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun fullIntensity_emitsRawWaveformForEveryPattern() {
        val engine = engine(intensity = 1f, battery = 100f)
        for (pattern in HapticPattern.entries) {
            val cue = engine.play(pattern, pattern.ordinal * 1_000L)
            assertEquals(HapticCueStatus.EMITTED, cue.status)
            assertEquals(pattern.segments, cue.segments)
            assertEquals(pattern.totalDurationMs, cue.totalDurationMs)
            assertEquals(1f, cue.amplitudeScale, 0f)
            assertFalse(cue.batterySaverActive)
        }
    }

    @Test
    fun halfIntensity_scalesEveryActiveAmplitudeAndPreservesTimingAndFrequency() {
        val engine = engine(intensity = 0.5f)
        val scaled = engine.scaledSegments(HapticPattern.PINCH_CONFIRM)
        assertEquals(
            listOf(
                HapticSegment(16, 110, 190),
                HapticSegment(12, 75, 170),
            ),
            scaled,
        )
        for (raw in HapticPattern.PINCH_CONFIRM.segments) {
            val match = scaled.single { it.durationMs == raw.durationMs }
            assertEquals(raw.frequencyHz, match.frequencyHz)
        }
        val cue = engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertEquals(scaled, cue.segments)
        assertEquals(0.5f, cue.amplitudeScale, 0f)
        assertEquals(28, cue.totalDurationMs)
        assertFalse(cue.batterySaverActive)
    }

    @Test
    fun quarterIntensity_roundsHalfwayAmplitudesToNearestDacStep() {
        val engine = engine(intensity = 0.25f)
        assertEquals(listOf(28), amplitudesOf(engine.scaledSegments(HapticPattern.DIMMER_TICK)))
        assertEquals(listOf(38), amplitudesOf(engine.scaledSegments(HapticPattern.RADIAL_DETENT)))
        assertEquals(listOf(55, 38), amplitudesOf(engine.scaledSegments(HapticPattern.PINCH_CONFIRM)))
        assertEquals(
            listOf(63, 0, 63),
            amplitudesOf(engine.scaledSegments(HapticPattern.ERROR_DOUBLE_TAP)),
        )
        // Document the exact rounding operator used by the engine.
        assertEquals((250 * 0.25f).roundToInt(), 63)
    }

    @Test
    fun zeroIntensity_producesNoSegmentsAndSuppressesSilentlyForEveryPattern() {
        val engine = engine(intensity = 0f)
        for (pattern in HapticPattern.entries) {
            assertTrue(engine.scaledSegments(pattern).all { it.amplitude == 0 })
            val cue = engine.play(pattern, pattern.ordinal * 1_000L)
            assertEquals(pattern, cue.pattern)
            assertEquals(HapticCueStatus.SUPPRESSED_SILENT, cue.status)
            assertTrue(cue.suppressed)
            assertFalse(cue.emitted)
            assertTrue(cue.segments.isEmpty())
            assertEquals(0, cue.totalDurationMs)
            assertEquals(0f, cue.amplitudeScale, 0f)
        }
        assertNull(engine.lastCueEndMillis)
    }

    @Test
    fun tinyIntensity_roundsEveryActivePulseToZeroAndReportsSilent() {
        val engine = engine(intensity = 0.001f)
        val cue = engine.play(HapticPattern.ERROR_DOUBLE_TAP, 0L)
        assertEquals(HapticCueStatus.SUPPRESSED_SILENT, cue.status)
        assertTrue(cue.segments.isEmpty())
        assertNull(engine.lastCueEndMillis)
    }

    @Test
    fun scaledSegments_isPurePreviewUnaffectedByDndAndCooldown() {
        val engine = engine(dnd = true)
        val preview = engine.scaledSegments(HapticPattern.PINCH_CONFIRM)
        assertEquals(HapticPattern.PINCH_CONFIRM.segments, preview)
        assertNull(engine.lastCueEndMillis)

        val suppressed = engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertEquals(HapticCueStatus.SUPPRESSED_DND, suppressed.status)
        assertNull(engine.lastCueEndMillis)

        engine.setDndEnabled(false)
        engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        // Preview still ignores cooldown and never mutates lastCueEndMillis.
        val before = engine.lastCueEndMillis
        assertEquals(preview, engine.scaledSegments(HapticPattern.PINCH_CONFIRM))
        assertEquals(before, engine.lastCueEndMillis)
    }

    @Test
    fun scaling_neverMutatesRawPatternSegments() {
        val rawBefore = HapticPattern.ERROR_DOUBLE_TAP.segments.toList()
        val engine = engine(intensity = 0.3f, battery = 9f)
        engine.play(HapticPattern.ERROR_DOUBLE_TAP, 0L)
        assertEquals(rawBefore, HapticPattern.ERROR_DOUBLE_TAP.segments)
    }

    @Test
    fun scaling_staysInsideAmplitudeBoundsAcrossIntensityAndBatterySweep() {
        val engine = engine()
        for (intensity in listOf(0f, 0.1f, 0.33f, 0.5f, 0.75f, 1f)) {
            engine.setIntensity(intensity)
            for (battery in listOf(100f, 14.9f, 0f)) {
                engine.setBatteryPercent(battery)
                for (pattern in HapticPattern.entries) {
                    val scaled = engine.scaledSegments(pattern)
                    assertEquals(pattern.segments.size, scaled.size)
                    for (index in scaled.indices) {
                        val raw = pattern.segments[index]
                        val seg = scaled[index]
                        assertEquals(raw.durationMs, seg.durationMs)
                        assertEquals(raw.frequencyHz, seg.frequencyHz)
                        assertTrue(seg.amplitude in 0..255)
                        assertTrue(seg.amplitude <= raw.amplitude)
                        if (raw.amplitude == 0) assertEquals(0, seg.amplitude)
                        if (raw.amplitude > 0) assertTrue(seg.amplitude >= 0)
                    }
                }
            }
        }
    }

    @Test
    fun amplitudeScaling_isMonotonicInUserIntensity() {
        val engine = engine()
        val intensities = listOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f)
        for (pattern in HapticPattern.entries) {
            var previousPeak = -1
            for (intensity in intensities) {
                engine.setIntensity(intensity)
                val peak = engine.scaledSegments(pattern).maxOf { it.amplitude }
                assertTrue("peak should not decrease for ${pattern.name}", peak >= previousPeak)
                previousPeak = peak
            }
            assertEquals(pattern.peakAmplitude, previousPeak)
        }
    }

    @Test
    fun batterySaver_activatesStrictlyBelowFifteenPercent() {
        val engine = engine()
        val expectations = listOf(
            100f to false,
            15.01f to false,
            15f to false,
            14.99f to true,
            14f to true,
            0f to true,
        )
        for ((percent, expectedSaver) in expectations) {
            engine.setBatteryPercent(percent)
            assertEquals("saver state at $percent%", expectedSaver, engine.batterySaverActive)
            assertEquals(if (expectedSaver) 0.60f else 1f, engine.amplitudeScale, 1e-4f)
        }
    }

    @Test
    fun batterySaver_throttlesAmplitudeToSixtyPercent() {
        val engine = engine(battery = 10f)
        val cue = engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertTrue(cue.batterySaverActive)
        assertEquals(0.60f, cue.amplitudeScale, 1e-4f)
        assertEquals(
            listOf(
                HapticSegment(16, 132, 190),
                HapticSegment(12, 90, 170),
            ),
            cue.segments,
        )
        assertEquals(cue.segments, engine.scaledSegments(HapticPattern.PINCH_CONFIRM))
        assertEquals(28, cue.totalDurationMs)
    }

    @Test
    fun batterySaver_combinesMultiplicativelyWithUserIntensity() {
        val engine = engine(intensity = 0.5f, battery = 5f)
        assertClose(0.30f, engine.amplitudeScale)
        assertEquals(
            listOf(75, 0, 75),
            amplitudesOf(engine.scaledSegments(HapticPattern.ERROR_DOUBLE_TAP)),
        )
        assertEquals(
            listOf(72, 0, 72),
            amplitudesOf(engine.scaledSegments(HapticPattern.BOUNDARY_BUMP)),
        )
        assertEquals(
            listOf(66, 45),
            amplitudesOf(engine.scaledSegments(HapticPattern.PINCH_CONFIRM)),
        )
        val cue = engine.play(HapticPattern.ERROR_DOUBLE_TAP, 0L)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertTrue(cue.batterySaverActive)
        assertClose(0.30f, cue.amplitudeScale)
    }

    @Test
    fun exactlyFifteenPercent_doesNotThrottle() {
        val engine = engine(battery = 15f)
        assertFalse(engine.batterySaverActive)
        assertEquals(HapticPattern.PINCH_CONFIRM.segments, engine.scaledSegments(HapticPattern.PINCH_CONFIRM))
        val cue = engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertFalse(cue.batterySaverActive)
        assertEquals(1f, cue.amplitudeScale, 0f)
    }

    @Test
    fun batterySaver_preservesSegmentTimingAndFrequencyForEveryPattern() {
        val engine = engine(battery = 8f)
        for (pattern in HapticPattern.entries) {
            val scaled = engine.scaledSegments(pattern)
            assertEquals(pattern.segments.size, scaled.size)
            for (index in scaled.indices) {
                val raw = pattern.segments[index]
                val seg = scaled[index]
                assertEquals(raw.durationMs, seg.durationMs)
                assertEquals(raw.frequencyHz, seg.frequencyHz)
                assertEquals((raw.amplitude * 0.60f).roundToInt(), seg.amplitude)
                if (raw.amplitude == 0) assertEquals(0, seg.amplitude)
                else assertTrue(seg.amplitude > 0)
            }
            assertEquals(pattern.totalDurationMs, scaled.sumOf { it.durationMs })
        }
    }

    @Test
    fun chargingBackAboveFifteenPercent_restoresFullAmplitude() {
        val engine = engine(battery = 10f)
        val throttled = engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertEquals(132, throttled.segments.maxOf { it.amplitude })

        engine.setBatteryPercent(20f)
        assertFalse(engine.batterySaverActive)
        val full = engine.play(HapticPattern.PINCH_CONFIRM, 1_000L)
        assertEquals(HapticCueStatus.EMITTED, full.status)
        assertEquals(220, full.segments.maxOf { it.amplitude })
        assertFalse(full.batterySaverActive)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Do Not Disturb suppression
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun dnd_suppressesEveryNonSafetyPattern() {
        val engine = engine(dnd = true)
        for (pattern in HapticPattern.entries) {
            if (pattern == HapticPattern.BOUNDARY_BUMP) continue
            val cue = engine.play(pattern, 0L)
            assertEquals(pattern, cue.pattern)
            assertEquals(HapticCueStatus.SUPPRESSED_DND, cue.status)
            assertTrue(cue.suppressed)
            assertFalse(cue.emitted)
            assertTrue(cue.segments.isEmpty())
            assertEquals(0, cue.totalDurationMs)
            assertNull("DND rejection must not reserve cooldown", engine.lastCueEndMillis)
        }
    }

    @Test
    fun dnd_allowsBoundaryBumpSafetyCueByDefault() {
        val engine = engine(dnd = true)
        val cue = engine.play(HapticPattern.BOUNDARY_BUMP, 0L)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertTrue(cue.emitted)
        assertEquals(HapticPattern.BOUNDARY_BUMP.segments, cue.segments)
        assertEquals(66, cue.totalDurationMs)
        assertEquals(66L, engine.lastCueEndMillis)
    }

    @Test
    fun dnd_suppressesBoundaryBumpWhenSafetyOverrideDisabled() {
        val engine = engine(dnd = true, allowBoundary = false)
        val cue = engine.play(HapticPattern.BOUNDARY_BUMP, 0L)
        assertEquals(HapticCueStatus.SUPPRESSED_DND, cue.status)
        assertTrue(cue.segments.isEmpty())
        assertNull(engine.lastCueEndMillis)
    }

    @Test
    fun boundaryBumpOverride_canBeToggledAtRuntimeUnderDnd() {
        val engine = engine(dnd = true, allowBoundary = false)
        assertEquals(HapticCueStatus.SUPPRESSED_DND, engine.play(HapticPattern.BOUNDARY_BUMP, 0L).status)
        assertNull(engine.lastCueEndMillis)

        engine.setAllowBoundaryBumpInDnd(true)
        val cue = engine.play(HapticPattern.BOUNDARY_BUMP, 0L)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertEquals(66L, engine.lastCueEndMillis)
    }

    @Test
    fun disallowingBoundaryBumpOverride_hasNoEffectOutsideDnd() {
        val engine = engine(dnd = false, allowBoundary = false)
        for (pattern in HapticPattern.entries) {
            val cue = engine.play(pattern, pattern.ordinal * 1_000L)
            assertEquals("${pattern.name} should emit outside DND", HapticCueStatus.EMITTED, cue.status)
            assertEquals(pattern.segments, cue.segments)
        }
    }

    @Test
    fun dndSuppression_takesPrecedenceOverZeroIntensity() {
        val engine = engine(intensity = 0f, dnd = true)
        val suppressed = engine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertEquals(HapticCueStatus.SUPPRESSED_DND, suppressed.status)
        assertEquals(0f, suppressed.amplitudeScale, 0f)

        // Boundary bump is allowed through DND, so it then hits the silence check.
        val silentSafety = engine.play(HapticPattern.BOUNDARY_BUMP, 0L)
        assertEquals(HapticCueStatus.SUPPRESSED_SILENT, silentSafety.status)
        assertNull(engine.lastCueEndMillis)
    }

    @Test
    fun dndBoundaryBump_stillRespectsIntensityAndBatterySaver() {
        val engine = engine(intensity = 0.5f, battery = 10f, dnd = true)
        val cue = engine.play(HapticPattern.BOUNDARY_BUMP, 0L)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertTrue(cue.batterySaverActive)
        assertClose(0.30f, cue.amplitudeScale)
        assertEquals(
            listOf(
                HapticSegment(24, 72, 140),
                HapticSegment(18, 0, 140),
                HapticSegment(24, 72, 140),
            ),
            cue.segments,
        )
    }

    @Test
    fun dndSuppressedCues_doNotConsumeOrAffectCooldown() {
        val engine = engine(dnd = true)
        assertEquals(HapticCueStatus.SUPPRESSED_DND, engine.play(HapticPattern.PINCH_CONFIRM, 1_000L).status)
        assertNull(engine.lastCueEndMillis)

        engine.setDndEnabled(false)
        val emitted = engine.play(HapticPattern.PINCH_CONFIRM, 1_000L)
        assertEquals(HapticCueStatus.EMITTED, emitted.status)
        assertEquals(1_028L, engine.lastCueEndMillis)

        engine.setDndEnabled(true)
        val suppressedDuringCooldown = engine.play(HapticPattern.PINCH_CONFIRM, 1_030L)
        // DND is reported before cooldown.
        assertEquals(HapticCueStatus.SUPPRESSED_DND, suppressedDuringCooldown.status)
        assertEquals(1_028L, engine.lastCueEndMillis)

        engine.setDndEnabled(false)
        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, engine.play(HapticPattern.PINCH_CONFIRM, 1_030L).status)
        assertEquals(1_028L, engine.lastCueEndMillis)
    }

    @Test
    fun dnd_suppressesBoundaryBumpWithZeroIntensityAsDndWhenDisallowed() {
        val engine = engine(intensity = 0f, dnd = true, allowBoundary = false)
        assertEquals(HapticCueStatus.SUPPRESSED_DND, engine.play(HapticPattern.BOUNDARY_BUMP, 0L).status)
    }

    @Test
    fun dnd_flagCanBeToggledOffToRestoreAllCues() {
        val engine = engine(dnd = true)
        assertEquals(HapticCueStatus.SUPPRESSED_DND, engine.play(HapticPattern.WINDOW_SNAP, 0L).status)
        engine.setDndEnabled(false)
        assertFalse(engine.dndEnabled)
        val cue = engine.play(HapticPattern.WINDOW_SNAP, 0L)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertEquals(32L, engine.lastCueEndMillis)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Minimum inter-pulse cooldown
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun firstCue_isNeverCooldownSuppressed() {
        val engine = engine()
        assertNull(engine.lastCueEndMillis)
        assertEquals(0L, engine.cooldownRemainingMillis(0L))
        val cue = engine.play(HapticPattern.DIMMER_TICK, 0L)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertEquals(8L, engine.lastCueEndMillis)
        assertEquals(8, cue.totalDurationMs)
    }

    @Test
    fun cooldown_blocksCueUntilFullRecoveryGapAfterPreviousEnd() {
        val engine = engine(cooldownMs = 50L)
        val first = engine.play(HapticPattern.DIMMER_TICK, 1_000L)
        assertEquals(HapticCueStatus.EMITTED, first.status)
        assertEquals(1_008L, engine.lastCueEndMillis)

        // 49 ms after previous cue end: still inside cooldown.
        val tooEarly = engine.play(HapticPattern.RADIAL_DETENT, 1_057L)
        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, tooEarly.status)
        assertTrue(tooEarly.suppressed)
        assertTrue(tooEarly.segments.isEmpty())
        assertEquals(0, tooEarly.totalDurationMs)
        assertEquals(1_008L, engine.lastCueEndMillis)

        // Exactly 50 ms after previous cue end: allowed.
        val onTime = engine.play(HapticPattern.RADIAL_DETENT, 1_058L)
        assertEquals(HapticCueStatus.EMITTED, onTime.status)
        assertEquals(HapticPattern.RADIAL_DETENT.segments, onTime.segments)
        assertEquals(1_068L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldown_usesConfiguredLength() {
        val engine = engine(cooldownMs = 120L)
        assertEquals(120L, engine.minInterPulseCooldownMs)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.DIMMER_TICK, 0L).status)
        assertEquals(8L, engine.lastCueEndMillis)
        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, engine.play(HapticPattern.DIMMER_TICK, 127L).status)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.DIMMER_TICK, 128L).status)
        assertEquals(136L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldown_isMeasuredFromCueEndNotCueStart() {
        val engine = engine(cooldownMs = 25L)
        val voice = engine.play(HapticPattern.VOICE_WAKE, 100L)
        assertEquals(HapticCueStatus.EMITTED, voice.status)
        assertEquals(156L, engine.lastCueEndMillis) // 100 + 56 ms

        val oneMsEarly = engine.play(HapticPattern.DIMMER_TICK, 180L) // gap 24
        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, oneMsEarly.status)
        val onTime = engine.play(HapticPattern.DIMMER_TICK, 181L) // gap 25
        assertEquals(HapticCueStatus.EMITTED, onTime.status)
        assertEquals(189L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldown_rejectedAttemptsNeverExtendOrShortenWindow() {
        val engine = engine(cooldownMs = 50L)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.WINDOW_SNAP, 0L).status)
        assertEquals(32L, engine.lastCueEndMillis) // deadline 82

        for (attempt in listOf(1L, 31L, 32L, 50L, 60L, 81L)) {
            val rejected = engine.play(HapticPattern.DIMMER_TICK, attempt)
            assertEquals("attempt at $attempt", HapticCueStatus.SUPPRESSED_COOLDOWN, rejected.status)
            assertEquals(32L, engine.lastCueEndMillis)
        }

        val accepted = engine.play(HapticPattern.DIMMER_TICK, 82L)
        assertEquals(HapticCueStatus.EMITTED, accepted.status)
        assertEquals(90L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldown_blocksOverlappingCueStartBeforePreviousCueEnds() {
        val engine = engine(cooldownMs = 0L)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.WINDOW_SNAP, 500L).status)
        assertEquals(532L, engine.lastCueEndMillis)

        // Even with zero cooldown, the next cue may not overlap the current one.
        val overlapping = engine.play(HapticPattern.DIMMER_TICK, 531L)
        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, overlapping.status)
        assertTrue(overlapping.segments.isEmpty())
        assertEquals(532L, engine.lastCueEndMillis)

        // Zero cooldown permits back-to-back start exactly at previous end.
        val backToBack = engine.play(HapticPattern.DIMMER_TICK, 532L)
        assertEquals(HapticCueStatus.EMITTED, backToBack.status)
        assertEquals(540L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldown_clockMovingBackwardsIsTreatedAsInCooldown() {
        val engine = engine(cooldownMs = 50L)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.DIMMER_TICK, 1_000L).status)
        assertEquals(1_008L, engine.lastCueEndMillis)

        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, engine.play(HapticPattern.DIMMER_TICK, 999L).status)
        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, engine.play(HapticPattern.DIMMER_TICK, 0L).status)
        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, engine.play(HapticPattern.DIMMER_TICK, -5_000L).status)
        assertEquals(1_008L, engine.lastCueEndMillis)

        val recovered = engine.play(HapticPattern.DIMMER_TICK, 1_058L)
        assertEquals(HapticCueStatus.EMITTED, recovered.status)
        assertEquals(1_066L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldownRemainingMillis_tracksRecoveryDeadline() {
        val engine = engine(cooldownMs = 50L)
        assertEquals(0L, engine.cooldownRemainingMillis(1_000L))

        engine.play(HapticPattern.DIMMER_TICK, 1_000L) // ends 1008, deadline 1058
        assertEquals(58L, engine.cooldownRemainingMillis(1_000L))
        assertEquals(57L, engine.cooldownRemainingMillis(1_001L))
        assertEquals(38L, engine.cooldownRemainingMillis(1_020L))
        assertEquals(1L, engine.cooldownRemainingMillis(1_057L))
        assertEquals(0L, engine.cooldownRemainingMillis(1_058L))
        assertEquals(0L, engine.cooldownRemainingMillis(2_000L))
    }

    @Test
    fun cooldown_doesNotStartUntilCueActuallyEmits() {
        val engine = engine(intensity = 0f, cooldownMs = 50L)
        assertEquals(HapticCueStatus.SUPPRESSED_SILENT, engine.play(HapticPattern.PINCH_CONFIRM, 1_000L).status)
        assertNull(engine.lastCueEndMillis)

        engine.setIntensity(1f)
        val emitted = engine.play(HapticPattern.PINCH_CONFIRM, 1_000L)
        assertEquals(HapticCueStatus.EMITTED, emitted.status)
        assertEquals(1_028L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldown_silentCueIsReportedAsSilentBeforeCooldown() {
        val engine = engine(cooldownMs = 50L)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.PINCH_CONFIRM, 1_000L).status)
        assertEquals(1_028L, engine.lastCueEndMillis)

        engine.setIntensity(0f)
        val cue = engine.play(HapticPattern.PINCH_CONFIRM, 1_010L)
        assertEquals(HapticCueStatus.SUPPRESSED_SILENT, cue.status)
        assertTrue(cue.segments.isEmpty())
        // Silent call must not alter the outstanding cooldown.
        assertEquals(1_028L, engine.lastCueEndMillis)
        assertEquals(68L, engine.cooldownRemainingMillis(1_010L))
    }

    @Test
    fun cooldown_boundaryBumpInDndObeysRecoveryWindow() {
        val engine = engine(dnd = true, cooldownMs = 50L)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.BOUNDARY_BUMP, 0L).status)
        assertEquals(66L, engine.lastCueEndMillis)

        assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, engine.play(HapticPattern.BOUNDARY_BUMP, 115L).status)
        assertEquals(66L, engine.lastCueEndMillis)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.BOUNDARY_BUMP, 116L).status)
        assertEquals(182L, engine.lastCueEndMillis)
    }

    @Test
    fun cooldown_negativeConfigurationIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            PuckHapticFeedbackEngine(minInterPulseCooldownMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PuckHapticFeedbackEngine(minInterPulseCooldownMs = Long.MIN_VALUE)
        }
        // Zero is valid.
        assertEquals(0L, PuckHapticFeedbackEngine(minInterPulseCooldownMs = 0L).minInterPulseCooldownMs)
    }

    @Test
    fun reset_clearsCooldownHistoryButKeepsPreferences() {
        val engine = engine(intensity = 0.6f, battery = 50f, dnd = false, cooldownMs = 50L)
        assertEquals(HapticCueStatus.EMITTED, engine.play(HapticPattern.PINCH_CONFIRM, 100L).status)
        assertEquals(128L, engine.lastCueEndMillis)
        assertEquals(78L, engine.cooldownRemainingMillis(100L))

        engine.reset()
        assertNull(engine.lastCueEndMillis)
        assertEquals(0L, engine.cooldownRemainingMillis(100L))
        assertEquals(0.6f, engine.intensity, 0f)
        assertEquals(50f, engine.batteryPercent, 0f)
        assertFalse(engine.dndEnabled)

        val immediate = engine.play(HapticPattern.DIMMER_TICK, 100L)
        assertEquals(HapticCueStatus.EMITTED, immediate.status)
        assertEquals(108L, engine.lastCueEndMillis)
    }

    @Test
    fun reset_alsoClearsCooldownWhenDndAndBatterySaverAreActive() {
        val engine = engine(battery = 10f, dnd = true, cooldownMs = 50L)
        engine.setIntensity(0.5f)
        engine.play(HapticPattern.BOUNDARY_BUMP, 0L)
        assertEquals(66L, engine.lastCueEndMillis)
        engine.reset()
        assertNull(engine.lastCueEndMillis)
        assertTrue(engine.dndEnabled)
        assertTrue(engine.batterySaverActive)
        assertClose(0.30f, engine.amplitudeScale)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Cue payload & status semantics
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun emittedCue_carriesScaledSegmentsDurationAndMetadata() {
        val engine = engine(intensity = 0.5f, battery = 100f)
        val cue = engine.play(HapticPattern.VOICE_WAKE, 10L)
        assertEquals(HapticPattern.VOICE_WAKE, cue.pattern)
        assertEquals(HapticCueStatus.EMITTED, cue.status)
        assertTrue(cue.emitted)
        assertFalse(cue.suppressed)
        assertEquals(
            listOf(
                HapticSegment(24, 70, 155),
                HapticSegment(32, 108, 185), // 215 * 0.5 = 107.5 -> 108
            ),
            cue.segments,
        )
        assertEquals(56, cue.totalDurationMs)
        assertEquals(0.5f, cue.amplitudeScale, 0f)
        assertFalse(cue.batterySaverActive)
        assertEquals(66L, engine.lastCueEndMillis)
    }

    @Test
    fun cueStatus_flagsSuppressedStatesCorrectly() {
        assertFalse(HapticCueStatus.EMITTED.isSuppressed)
        assertTrue(HapticCueStatus.SUPPRESSED_DND.isSuppressed)
        assertTrue(HapticCueStatus.SUPPRESSED_COOLDOWN.isSuppressed)
        assertTrue(HapticCueStatus.SUPPRESSED_SILENT.isSuppressed)
        assertEquals(4, HapticCueStatus.entries.size)
    }

    @Test
    fun suppressedCue_neverCarriesPlayableSegments() {
        val dndEngine = engine(dnd = true)
        val dndCue = dndEngine.play(HapticPattern.PINCH_CONFIRM, 0L)
        assertTrue(dndCue.segments.isEmpty())
        assertEquals(0, dndCue.totalDurationMs)

        val cooldownEngine = engine(cooldownMs = 50L)
        cooldownEngine.play(HapticPattern.PINCH_CONFIRM, 0L)
        val cooldownCue = cooldownEngine.play(HapticPattern.WINDOW_SNAP, 10L)
        assertTrue(cooldownCue.segments.isEmpty())
        assertEquals(0, cooldownCue.totalDurationMs)

        val silentEngine = engine(intensity = 0f)
        val silentCue = silentEngine.play(HapticPattern.WINDOW_SNAP, 0L)
        assertTrue(silentCue.segments.isEmpty())
        assertEquals(0, silentCue.totalDurationMs)
    }

    @Test
    fun fullMultiPatternBurst_emitsOnlyCuesOutsideRecoveryWindow() {
        val engine = engine(intensity = 0.8f, battery = 50f, cooldownMs = 40L)
        var now = 0L
        val emitted = mutableListOf<HapticPattern>()
        val suppressed = mutableListOf<HapticPattern>()

        // Rapid-fire every cue 10 ms apart: only the first can fit in each window.
        for (pattern in HapticPattern.entries) {
            val cue = engine.play(pattern, now)
            if (cue.emitted) {
                emitted += pattern
                assertNotNull(engine.lastCueEndMillis)
            } else {
                suppressed += pattern
                assertEquals(HapticCueStatus.SUPPRESSED_COOLDOWN, cue.status)
            }
            now += 10L
        }

        assertEquals(listOf(HapticPattern.PINCH_CONFIRM), emitted)
        assertEquals(6, suppressed.size)

        // After enough quiet time the next cue is accepted and scaled correctly.
        now = engine.lastCueEndMillis!! + 40L
        val next = engine.play(HapticPattern.ERROR_DOUBLE_TAP, now)
        assertEquals(HapticCueStatus.EMITTED, next.status)
        assertEquals(listOf(200, 0, 200), amplitudesOf(next.segments)) // 250 * 0.8
    }
}
