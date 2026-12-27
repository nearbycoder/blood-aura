package com.bloodaura.workspace.gaming

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RacingDeltaGhostOverlayTest {

    private fun referenceSamples(): List<GhostSplineSample> = listOf(
        GhostSplineSample(0f, 0f),
        GhostSplineSample(0.25f, 22.5f),
        GhostSplineSample(0.5f, 45f),
        GhostSplineSample(0.75f, 67.5f),
        GhostSplineSample(1f, 90f),
    )

    private fun overlayWithReference(): RacingDeltaGhostOverlay =
        RacingDeltaGhostOverlay().also { overlay ->
            assertTrue(overlay.setReferenceSamples(referenceSamples()))
        }

    // ── Serialization + default layout ──────────────────────────────────────

    @Test
    fun snapshot_serializationRoundTrip() {
        val snapshot = RacingDeltaSnapshot(
            referenceAvailable = true,
            referenceSampleCount = 5,
            referenceLapSeconds = 90f,
            lapNumber = 3,
            trackProgress = 0.5f,
            elapsedSeconds = 44.5f,
            liveDeltaSeconds = -0.5f,
            predictedLapSeconds = 89.5f,
            deltaText = "-0.500",
            currentSectorIndex = 1,
            sectorDeltasSeconds = listOf(-0.2f, 0f, 0f),
            sectorSplits = listOf(
                GhostSectorSplit(
                    index = 0,
                    progressEnd = 1f / 3f,
                    sectorSeconds = 29.8f,
                    referenceSeconds = 30f,
                    deltaSeconds = -0.2f,
                    verdict = GhostSectorVerdict.PURPLE,
                    completed = true,
                ),
                GhostSectorSplit(index = 1, progressEnd = 2f / 3f),
                GhostSectorSplit(index = 2, progressEnd = 1f),
            ),
            tireCorners = listOf(
                GhostTireCornerState(GhostTireCorner.FL, 85f, 0.4f, GhostTireThermalBand.OPTIMAL, GhostTireWearBand.SCRUBBED),
                GhostTireCornerState(GhostTireCorner.FR, 100f, 0.7f, GhostTireThermalBand.HOT, GhostTireWearBand.WORN),
                GhostTireCornerState(GhostTireCorner.RL, 60f, 0.1f, GhostTireThermalBand.COLD, GhostTireWearBand.FRESH),
                GhostTireCornerState(GhostTireCorner.RR, 120f, 0.9f, GhostTireThermalBand.OVERHEATING, GhostTireWearBand.CRITICAL),
            ),
            shiftBar = GhostShiftBar(
                ledCount = 12,
                ledsLit = 12,
                stage = GhostShiftStage.CRIMSON_FLASH,
                rpmFraction = 0.96f,
                flashOn = true,
                redline = true,
            ),
            shiftBarAnchor = GhostHudAnchor.TOP_BROW,
            cornerDeltaAnchor = GhostHudAnchor.CORNERS,
            centerVisionClear = true,
            updatedAtMillis = 1234L,
        )

        val encoded = Json.encodeToString(snapshot)
        val decoded = Json.decodeFromString<RacingDeltaSnapshot>(encoded)
        assertEquals(snapshot, decoded)
        assertEquals(GhostSectorVerdict.PURPLE, decoded.sectorSplits[0].verdict)
        assertEquals(GhostTireThermalBand.OVERHEATING, decoded.tireCorners[3].thermalBand)
        assertEquals(GhostShiftStage.CRIMSON_FLASH, decoded.shiftBar.stage)
        assertTrue(decoded.isAheadOfReference)
        assertFalse(decoded.isBehindReference)
        assertTrue(decoded.anyOverheatingTire)
        assertTrue(decoded.anyCriticalWear)
        assertTrue(decoded.flashingRedline)
    }

    @Test
    fun defaultSnapshot_keepsCenterVisionClearAndUsesTopBrowPlusCorners() {
        val snapshot = RacingDeltaSnapshot()
        assertTrue(snapshot.centerVisionClear)
        assertEquals(GhostHudAnchor.TOP_BROW, snapshot.shiftBarAnchor)
        assertEquals(GhostHudAnchor.CORNERS, snapshot.cornerDeltaAnchor)
        assertFalse(snapshot.referenceAvailable)
        assertEquals(0f, snapshot.liveDeltaSeconds, 0f)
        assertEquals(0f, snapshot.predictedLapSeconds, 0f)
        assertEquals("0.000", snapshot.deltaText)
        assertEquals(4, snapshot.tireCorners.size)
        assertEquals(listOf("FL", "FR", "RL", "RR"), snapshot.tireCorners.map { it.corner.label })
        assertEquals(12, snapshot.shiftBar.ledCount)
        assertEquals(GhostShiftStage.OFF, snapshot.shiftBar.stage)
        assertEquals(3, snapshot.sectorSplits.size)
        assertEquals(listOf(0f, 0f, 0f), snapshot.sectorDeltasSeconds)
        assertFalse(snapshot.flashingRedline)
    }

    // ── Reference spline ────────────────────────────────────────────────────

    @Test
    fun spline_interpolatesLinearlyAcrossNormedProgress() {
        val spline = GhostReferenceSpline.fromSamples(referenceSamples())
        assertNotNull(spline)
        spline!!
        assertTrue(spline.isValid)
        assertEquals(5, spline.pointCount)
        assertEquals(90f, spline.lapTimeSeconds, 0.0001f)

        assertEquals(0f, spline.timeAt(0f), 0.0001f)
        assertEquals(11.25f, spline.timeAt(0.125f), 0.0001f)
        assertEquals(45f, spline.timeAt(0.5f), 0.0001f)
        assertEquals(67.5f, spline.timeAt(0.75f), 0.0001f)
        assertEquals(90f, spline.timeAt(1f), 0.0001f)

        // Clamps outside the normalized progress domain.
        assertEquals(0f, spline.timeAt(-0.5f), 0.0001f)
        assertEquals(90f, spline.timeAt(1.5f), 0.0001f)
        assertEquals(0f, spline.timeAt(Float.NaN), 0.0001f)

        assertEquals(-0.25f, spline.deltaAt(0.125f, 11.0f), 0.0001f)
        assertEquals(0.5f, spline.deltaAt(0.5f, 45.5f), 0.0001f)
    }

    @Test
    fun spline_sanitizesUnsortedDuplicateInvalidAndNonMonotonicSamples() {
        val samples = listOf(
            GhostSplineSample(0.75f, 68f),
            GhostSplineSample(0.25f, 20f),
            GhostSplineSample(-0.2f, 1f), // invalid progress
            GhostSplineSample(0.5f, 50f),
            GhostSplineSample(0.5f, 45f), // duplicate progress: last wins
            GhostSplineSample(1f, Float.NaN), // invalid time
            GhostSplineSample(1f, 40f), // backwards elapsed -> clamped to previous
            GhostSplineSample(0f, 0f),
        )
        val spline = GhostReferenceSpline.fromSamples(samples)
        assertNotNull(spline)
        spline!!
        assertEquals(5, spline.pointCount)
        assertEquals(listOf(0f, 0.25f, 0.5f, 0.75f, 1f), spline.samples.map { it.progress })
        assertEquals(20f, spline.timeAt(0.25f), 0.0001f)
        assertEquals(45f, spline.timeAt(0.5f), 0.0001f)
        assertEquals(68f, spline.timeAt(0.75f), 0.0001f)
        assertEquals(68f, spline.timeAt(1f), 0.0001f)
    }

    @Test
    fun spline_rejectsInsufficientOrZeroDurationSamples() {
        assertNull(GhostReferenceSpline.fromSamples(emptyList()))
        assertNull(GhostReferenceSpline.fromSamples(listOf(GhostSplineSample(0f, 0f))))
        assertNull(
            GhostReferenceSpline.fromSamples(
                listOf(GhostSplineSample(0f, 0f), GhostSplineSample(1f, 0f)),
            ),
        )
        assertNull(
            GhostReferenceSpline.fromSamples(
                listOf(GhostSplineSample(2f, 0f), GhostSplineSample(3f, 10f)),
            ),
        )
    }

    @Test
    fun spline_segmentSecondsMeasuresReferenceDurationBetweenProgressPoints() {
        val spline = GhostReferenceSpline.fromSamples(referenceSamples())!!
        assertEquals(90f, spline.segmentSeconds(0f, 1f), 0.001f)
        assertEquals(45f, spline.segmentSeconds(0f, 0.5f), 0.001f)
        assertEquals(45f, spline.segmentSeconds(0.5f, 1f), 0.001f)
        assertEquals(0f, spline.segmentSeconds(0.5f, 0.2f), 0f)
    }

    // ── Recording lifecycle ─────────────────────────────────────────────────

    @Test
    fun recording_buffersMonotonicSamplesAndCommitsReferenceLap() {
        val overlay = RacingDeltaGhostOverlay()
        assertFalse(overlay.recordReferenceSample(0f, 0f))

        assertTrue(overlay.startReferenceRecording())
        assertFalse(overlay.recordReferenceSample(-0.1f, 1f))
        assertFalse(overlay.recordReferenceSample(0f, Float.NaN))

        assertTrue(overlay.recordReferenceSample(0f, 0f))
        assertTrue(overlay.recordReferenceSample(0.25f, 22.5f))
        assertFalse(overlay.recordReferenceSample(0.2f, 20f)) // progress regressed
        assertTrue(overlay.recordReferenceSample(0.5f, 45f))
        assertFalse(overlay.recordReferenceSample(0.5f, 46f)) // progress must advance
        assertFalse(overlay.recordReferenceSample(0.75f, 44f)) // elapsed regressed
        assertTrue(overlay.recordReferenceSample(0.75f, 67.5f))
        assertTrue(overlay.recordReferenceSample(1f, 90f))

        assertTrue(overlay.commitReferenceRecording())
        assertFalse(overlay.commitReferenceRecording()) // already committed
        assertFalse(overlay.recordReferenceSample(1f, 95f)) // recording ended

        val state = overlay.state.value
        assertTrue(state.referenceAvailable)
        assertEquals(5, state.referenceSampleCount)
        assertEquals(90f, state.referenceLapSeconds, 0.001f)
        assertEquals(90f, overlay.referenceLapTimeSeconds, 0.001f)
    }

    @Test
    fun recording_rejectsPartialOrTooShortLaps() {
        val overlay = RacingDeltaGhostOverlay()
        overlay.startReferenceRecording()
        overlay.recordReferenceSample(0f, 0f)
        overlay.recordReferenceSample(0.5f, 45f)
        assertFalse(overlay.commitReferenceRecording()) // does not reach lap end
        assertFalse(overlay.state.value.referenceAvailable)

        overlay.startReferenceRecording()
        overlay.recordReferenceSample(0.4f, 40f)
        overlay.recordReferenceSample(1f, 90f)
        assertFalse(overlay.commitReferenceRecording()) // does not start at line
        assertFalse(overlay.state.value.referenceAvailable)

        overlay.startReferenceRecording()
        overlay.recordReferenceSample(0f, 0f)
        assertFalse(overlay.commitReferenceRecording()) // only one sample
        assertFalse(overlay.state.value.referenceAvailable)
    }

    @Test
    fun referenceInstallationAndClear_resetLapStateAndExposeReference() {
        val overlay = overlayWithReference()
        assertTrue(overlay.state.value.referenceAvailable)
        assertEquals(90f, overlay.state.value.referenceLapSeconds, 0.001f)
        assertEquals(5, overlay.state.value.referenceSampleCount)

        overlay.update(lapProgress = 0.5f, elapsedSeconds = 44f)
        assertEquals(1, overlay.state.value.lapNumber)
        val cleared = overlay.clearReference()
        assertFalse(cleared.referenceAvailable)
        assertEquals(0, cleared.referenceSampleCount)
        assertEquals(0f, cleared.referenceLapSeconds, 0f)
        assertEquals(0f, cleared.liveDeltaSeconds, 0f)
        assertEquals(0f, cleared.predictedLapSeconds, 0f)
        assertEquals(1, cleared.lapNumber)

        assertFalse(overlay.setReferenceSamples(emptyList()))
        assertFalse(overlay.state.value.referenceAvailable)
        assertTrue(overlay.setReferenceSamples(referenceSamples()))
        assertTrue(overlay.state.value.referenceAvailable)
    }

    // ── Live delta + predicted lap ──────────────────────────────────────────

    @Test
    fun liveDelta_interpolatesAndPredictsLapTimeInRealTime() {
        val overlay = overlayWithReference()

        val ahead = overlay.update(lapProgress = 0.5f, elapsedSeconds = 44f)
        assertTrue(ahead.referenceAvailable)
        assertEquals(-1f, ahead.liveDeltaSeconds, 0.001f)
        assertEquals(89f, ahead.predictedLapSeconds, 0.001f)
        assertTrue(ahead.isAheadOfReference)
        assertFalse(ahead.isBehindReference)
        assertEquals("-1.000", ahead.deltaText)

        val behind = overlay.update(lapProgress = 0.5f, elapsedSeconds = 45.5f)
        assertEquals(0.5f, behind.liveDeltaSeconds, 0.001f)
        assertEquals(90.5f, behind.predictedLapSeconds, 0.001f)
        assertFalse(behind.isAheadOfReference)
        assertTrue(behind.isBehindReference)
        assertEquals("+0.500", behind.deltaText)

        // Interpolated sub-segment progress.
        val interpolated = overlay.update(lapProgress = 0.125f, elapsedSeconds = 11f)
        assertEquals(-0.25f, interpolated.liveDeltaSeconds, 0.001f)
        assertEquals(89.75f, interpolated.predictedLapSeconds, 0.001f)
        assertEquals("-0.250", interpolated.deltaText)

        // Inputs are clamped/sanitized.
        val clamped = overlay.update(lapProgress = 1.8f, elapsedSeconds = 91f)
        assertEquals(1f, clamped.trackProgress, 0f)
        assertEquals(1f, clamped.liveDeltaSeconds, 0.001f)
        assertEquals(91f, clamped.predictedLapSeconds, 0.001f)

        val sanitized = overlay.update(lapProgress = Float.NaN, elapsedSeconds = -5f)
        assertEquals(0f, sanitized.trackProgress, 0f)
        assertEquals(0f, sanitized.elapsedSeconds, 0f)
        assertEquals(90f, sanitized.predictedLapSeconds, 0.001f)
    }

    @Test
    fun withoutReference_deltaAndPredictionRemainNeutral() {
        val overlay = RacingDeltaGhostOverlay()
        val snapshot = overlay.update(
            lapProgress = 0.4f,
            elapsedSeconds = 35f,
            rpm = 5000f,
            maxRpm = 10000f,
        )
        assertFalse(snapshot.referenceAvailable)
        assertEquals(0f, snapshot.liveDeltaSeconds, 0f)
        assertEquals(0f, snapshot.predictedLapSeconds, 0f)
        assertEquals("0.000", snapshot.deltaText)
        assertEquals(0.4f, snapshot.trackProgress, 0f)
        assertEquals(35f, snapshot.elapsedSeconds, 0f)
        assertEquals(6, snapshot.shiftBar.ledsLit)
        assertEquals(GhostShiftStage.GREEN, snapshot.shiftBar.stage)
    }

    // ── Sector splits ───────────────────────────────────────────────────────

    @Test
    fun sectors_matchingReferenceAreGreenWithZeroDelta() {
        val overlay = overlayWithReference()

        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 30f)
        var state = overlay.state.value
        assertEquals(1, state.currentSectorIndex)
        val s0 = state.sectorSplits[0]
        assertTrue(s0.completed)
        assertEquals(GhostSectorVerdict.GREEN, s0.verdict)
        assertEquals(30f, s0.sectorSeconds!!, 0.001f)
        assertEquals(30f, s0.referenceSeconds!!, 0.001f)
        assertEquals(0f, s0.deltaSeconds!!, 0.001f)
        assertEquals(0f, state.sectorDeltasSeconds[0], 0.001f)

        overlay.update(lapProgress = 2f / 3f, elapsedSeconds = 60f)
        state = overlay.state.value
        assertEquals(2, state.currentSectorIndex)
        assertEquals(GhostSectorVerdict.GREEN, state.sectorSplits[1].verdict)
        assertEquals(30f, state.sectorSplits[1].sectorSeconds!!, 0.001f)

        overlay.update(lapProgress = 1f, elapsedSeconds = 90f)
        state = overlay.state.value
        assertEquals(3, state.currentSectorIndex)
        assertTrue(state.sectorSplits.all { it.completed })
        assertTrue(state.sectorSplits.all { it.verdict == GhostSectorVerdict.GREEN })
        assertTrue(state.sectorSplits.all { kotlin.math.abs(it.deltaSeconds!!) < 0.001f })
    }

    @Test
    fun sectors_awardPurpleGreenAndAmberCorrectly() {
        // Faster than reference -> purple.
        val faster = overlayWithReference()
        faster.update(lapProgress = 1f / 3f, elapsedSeconds = 29f)
        val purple = faster.state.value.sectorSplits[0]
        assertEquals(GhostSectorVerdict.PURPLE, purple.verdict)
        assertEquals(-1f, purple.deltaSeconds!!, 0.01f)
        assertEquals(-1f, faster.state.value.sectorDeltasSeconds[0], 0.01f)

        // Within tolerance of reference -> green.
        val matching = overlayWithReference()
        matching.update(lapProgress = 1f / 3f, elapsedSeconds = 30.004f)
        assertEquals(GhostSectorVerdict.GREEN, matching.state.value.sectorSplits[0].verdict)

        // Slower than reference -> amber.
        val slower = overlayWithReference()
        slower.update(lapProgress = 1f / 3f, elapsedSeconds = 30.4f)
        val amber = slower.state.value.sectorSplits[0]
        assertEquals(GhostSectorVerdict.AMBER, amber.verdict)
        assertEquals(0.4f, slower.state.value.sectorDeltasSeconds[0], 0.01f)
        // Sector 2 is active at the boundary with zero live time; sector 3 is still empty.
        assertEquals(0f, slower.state.value.sectorSplits[1].sectorSeconds!!, 0.001f)
        assertNull(slower.state.value.sectorSplits[2].sectorSeconds)
        assertFalse(slower.state.value.sectorSplits[2].completed)
    }

    @Test
    fun sectors_sessionBestTracksPurpleThenGreenThenAmber() {
        val overlay = overlayWithReference()

        // Sector 1 in 29s -> new session best (purple).
        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 29f)
        assertEquals(GhostSectorVerdict.PURPLE, overlay.state.value.sectorSplits[0].verdict)

        // Complete the rest of the lap.
        overlay.update(lapProgress = 2f / 3f, elapsedSeconds = 59.5f)
        overlay.update(lapProgress = 1f, elapsedSeconds = 90f)

        // New lap: sector 1 in 29.5s is better than reference but not the 29s session best -> green.
        overlay.update(lapProgress = 0.01f, elapsedSeconds = 0.2f)
        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 29.5f)
        var state = overlay.state.value
        assertEquals(2, state.lapNumber)
        assertEquals(GhostSectorVerdict.GREEN, state.sectorSplits[0].verdict)

        // Sector 2 slowed more than reference -> amber.
        overlay.update(lapProgress = 2f / 3f, elapsedSeconds = 60.5f)
        state = overlay.state.value
        assertEquals(GhostSectorVerdict.AMBER, state.sectorSplits[1].verdict)
        assertEquals(1f, state.sectorDeltasSeconds[1], 0.05f)
    }

    @Test
    fun withoutReference_firstSectorIsPurpleThenComparedToSessionBest() {
        val overlay = RacingDeltaGhostOverlay()
        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 32f)
        assertEquals(GhostSectorVerdict.PURPLE, overlay.state.value.sectorSplits[0].verdict)
        assertEquals(32f, overlay.state.value.sectorSplits[0].sectorSeconds!!, 0.001f)
        assertNull(overlay.state.value.sectorSplits[0].referenceSeconds)
        assertNull(overlay.state.value.sectorSplits[0].deltaSeconds)

        // Lap wraps; next sector 1 is slower -> amber.
        overlay.update(lapProgress = 0.99f, elapsedSeconds = 95f)
        overlay.update(lapProgress = 0.05f, elapsedSeconds = 1f)
        assertEquals(2, overlay.state.value.lapNumber)
        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 33f)
        assertEquals(GhostSectorVerdict.AMBER, overlay.state.value.sectorSplits[0].verdict)

        // Next lap faster -> purple again.
        overlay.update(lapProgress = 0.99f, elapsedSeconds = 95f)
        overlay.update(lapProgress = 0.05f, elapsedSeconds = 1f)
        assertEquals(3, overlay.state.value.lapNumber)
        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 31.5f)
        assertEquals(GhostSectorVerdict.PURPLE, overlay.state.value.sectorSplits[0].verdict)
    }

    @Test
    fun inProgressSector_exposesLivePartialSplitAndReferenceDuration() {
        val overlay = overlayWithReference()
        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 30f)
        val state = overlay.update(lapProgress = 0.5f, elapsedSeconds = 44f)
        assertEquals(1, state.currentSectorIndex)
        val active = state.sectorSplits[1]
        assertFalse(active.completed)
        assertEquals(GhostSectorVerdict.NONE, active.verdict)
        assertEquals(30f, active.referenceSeconds!!, 0.01f)
        // Sector 2 started at 1/3 (ref 30s); live elapsed 44s, reference at 0.5 is 45s.
        assertEquals(14f, active.sectorSeconds!!, 0.01f)
        assertEquals(-1f, active.deltaSeconds!!, 0.01f)

        // Future sector stays empty until entered.
        val future = state.sectorSplits[2]
        assertFalse(future.completed)
        assertNull(future.sectorSeconds)
        assertNull(future.deltaSeconds)
        assertEquals(30f, future.referenceSeconds!!, 0.01f)
    }

    @Test
    fun lapWrap_resetsSectorsAndIncrementsLapNumber() {
        val overlay = overlayWithReference()
        overlay.update(lapProgress = 1f / 3f, elapsedSeconds = 30f)
        overlay.update(lapProgress = 2f / 3f, elapsedSeconds = 60f)
        overlay.update(lapProgress = 1f, elapsedSeconds = 90f)
        assertEquals(3, overlay.state.value.currentSectorIndex)

        val nextLap = overlay.update(lapProgress = 0.02f, elapsedSeconds = 0.4f)
        assertEquals(2, nextLap.lapNumber)
        assertEquals(0, nextLap.currentSectorIndex)
        assertEquals(listOf(0f, 0f, 0f), nextLap.sectorDeltasSeconds)
        assertTrue(nextLap.sectorSplits.none { it.completed })
        assertTrue(nextLap.sectorSplits.all { it.verdict == GhostSectorVerdict.NONE })
        assertEquals(0.4f, nextLap.sectorSplits[0].sectorSeconds!!, 0.001f)
        assertNull(nextLap.sectorSplits[1].sectorSeconds)
        assertNull(nextLap.sectorSplits[2].sectorSeconds)
        assertEquals(-1.4f, nextLap.liveDeltaSeconds, 0.01f)
    }

    @Test
    fun lapWrapWithoutCrossingFinishLine_stillStartsFreshLap() {
        val overlay = overlayWithReference()
        overlay.update(lapProgress = 0.34f, elapsedSeconds = 30.6f)
        overlay.update(lapProgress = 0.67f, elapsedSeconds = 60.2f)
        overlay.update(lapProgress = 0.99f, elapsedSeconds = 89.5f)
        assertEquals(2, overlay.state.value.currentSectorIndex)

        val wrapped = overlay.update(lapProgress = 0.02f, elapsedSeconds = 0.2f)
        assertEquals(2, wrapped.lapNumber)
        assertEquals(0, wrapped.currentSectorIndex)
        assertTrue(wrapped.sectorSplits.none { it.completed })
        assertEquals(0.2f, wrapped.elapsedSeconds, 0.001f)
    }

    @Test
    fun customSectorBoundaries_areHonoredAndInvalidFallBackToDefault() {
        val custom = RacingDeltaGhostOverlay(
            sectorBoundaries = listOf(0.25f, 0.5f, 1f),
        )
        custom.setReferenceSamples(referenceSamples())
        custom.update(lapProgress = 0.25f, elapsedSeconds = 22.5f)
        val split = custom.state.value.sectorSplits[0]
        assertTrue(split.completed)
        assertEquals(0.25f, split.progressEnd, 0f)
        assertEquals(22.5f, split.sectorSeconds!!, 0.001f)
        assertEquals(GhostSectorVerdict.GREEN, split.verdict)
        assertEquals(0.5f, custom.state.value.sectorSplits[1].progressEnd, 0f)

        val fallback = RacingDeltaGhostOverlay(
            sectorBoundaries = listOf(0.9f, 0.2f, 1f), // non-monotonic -> defaults
        )
        fallback.update(lapProgress = 1f / 3f, elapsedSeconds = 30f)
        assertEquals(1f / 3f, fallback.state.value.sectorSplits[0].progressEnd, 0.0001f)
    }

    // ── Tire thermal / wear bands ───────────────────────────────────────────

    @Test
    fun tireThermalClassification_coversAllBands() {
        assertEquals(GhostTireThermalBand.COLD, GhostTireThermalEvaluator.classifyTemperature(69.9f))
        assertEquals(GhostTireThermalBand.OPTIMAL, GhostTireThermalEvaluator.classifyTemperature(70f))
        assertEquals(GhostTireThermalBand.OPTIMAL, GhostTireThermalEvaluator.classifyTemperature(95f))
        assertEquals(GhostTireThermalBand.HOT, GhostTireThermalEvaluator.classifyTemperature(95.1f))
        assertEquals(GhostTireThermalBand.HOT, GhostTireThermalEvaluator.classifyTemperature(112f))
        assertEquals(GhostTireThermalBand.OVERHEATING, GhostTireThermalEvaluator.classifyTemperature(112.1f))
        assertEquals(GhostTireThermalBand.COLD, GhostTireThermalEvaluator.classifyTemperature(Float.NaN))
        assertEquals(GhostTireThermalBand.COLD, GhostTireThermalEvaluator.classifyTemperature(-20f))
    }

    @Test
    fun tireWearClassification_coversAllBands() {
        assertEquals(GhostTireWearBand.FRESH, GhostTireThermalEvaluator.classifyWear(0f))
        assertEquals(GhostTireWearBand.FRESH, GhostTireThermalEvaluator.classifyWear(0.19f))
        assertEquals(GhostTireWearBand.SCRUBBED, GhostTireThermalEvaluator.classifyWear(0.20f))
        assertEquals(GhostTireWearBand.SCRUBBED, GhostTireThermalEvaluator.classifyWear(0.50f))
        assertEquals(GhostTireWearBand.WORN, GhostTireThermalEvaluator.classifyWear(0.51f))
        assertEquals(GhostTireWearBand.WORN, GhostTireThermalEvaluator.classifyWear(0.80f))
        assertEquals(GhostTireWearBand.CRITICAL, GhostTireThermalEvaluator.classifyWear(0.81f))
        assertEquals(GhostTireWearBand.CRITICAL, GhostTireThermalEvaluator.classifyWear(1f))
        assertEquals(GhostTireWearBand.FRESH, GhostTireThermalEvaluator.classifyWear(-0.5f))
        assertEquals(GhostTireWearBand.FRESH, GhostTireThermalEvaluator.classifyWear(Float.NaN))
    }

    @Test
    fun tireEvaluator_producesFourCornersInOrderAndHandlesMissingValues() {
        val corners = GhostTireThermalEvaluator.evaluate(
            tempsC = listOf(80f, 100f, 115f),
            wearFractions = listOf(0.1f, 0.6f, 0.9f, 2f),
        )
        assertEquals(4, corners.size)
        assertEquals(listOf(GhostTireCorner.FL, GhostTireCorner.FR, GhostTireCorner.RL, GhostTireCorner.RR), corners.map { it.corner })

        assertEquals(GhostTireThermalBand.OPTIMAL, corners[0].thermalBand)
        assertEquals(GhostTireWearBand.FRESH, corners[0].wearBand)
        assertEquals(GhostTireThermalBand.HOT, corners[1].thermalBand)
        assertEquals(GhostTireWearBand.WORN, corners[1].wearBand)
        assertEquals(GhostTireThermalBand.OVERHEATING, corners[2].thermalBand)
        assertEquals(GhostTireWearBand.CRITICAL, corners[2].wearBand)
        assertEquals(GhostTireThermalBand.COLD, corners[3].thermalBand)
        assertEquals(1f, corners[3].wearFraction, 0f)
        assertEquals(GhostTireWearBand.CRITICAL, corners[3].wearBand)

        val defaults = GhostTireThermalEvaluator.evaluate(emptyList(), emptyList())
        assertEquals(4, defaults.size)
        assertTrue(defaults.all { it.thermalBand == GhostTireThermalBand.COLD && it.wearBand == GhostTireWearBand.FRESH })
        assertTrue(defaults.all { it.wearFraction == 0f && it.temperatureC == 0f })
    }

    @Test
    fun update_projectsCornerTireBandsIntoScalarSnapshot() {
        val overlay = overlayWithReference()
        val state = overlay.update(
            lapProgress = 0.3f,
            elapsedSeconds = 27f,
            tireTempsC = listOf(65f, 82f, 100f, 118f),
            tireWear = listOf(0.05f, 0.35f, 0.65f, 0.95f),
        )
        assertEquals(4, state.tireCorners.size)
        assertEquals(GhostTireThermalBand.COLD, state.tireCorners[0].thermalBand)
        assertEquals(GhostTireThermalBand.OPTIMAL, state.tireCorners[1].thermalBand)
        assertEquals(GhostTireThermalBand.HOT, state.tireCorners[2].thermalBand)
        assertEquals(GhostTireThermalBand.OVERHEATING, state.tireCorners[3].thermalBand)
        assertEquals(GhostTireWearBand.FRESH, state.tireCorners[0].wearBand)
        assertEquals(GhostTireWearBand.SCRUBBED, state.tireCorners[1].wearBand)
        assertEquals(GhostTireWearBand.WORN, state.tireCorners[2].wearBand)
        assertEquals(GhostTireWearBand.CRITICAL, state.tireCorners[3].wearBand)
        assertTrue(state.anyOverheatingTire)
        assertTrue(state.anyCriticalWear)
        assertTrue(state.centerVisionClear)
    }

    // ── 12-LED shift bar ────────────────────────────────────────────────────

    @Test
    fun shiftBar_isOffForInvalidOrZeroRpm() {
        listOf(
            GhostShiftBarEvaluator.evaluate(0f, 10000f, 0L),
            GhostShiftBarEvaluator.evaluate(5000f, 0f, 0L),
            GhostShiftBarEvaluator.evaluate(-100f, 10000f, 0L),
            GhostShiftBarEvaluator.evaluate(Float.NaN, 10000f, 0L),
            GhostShiftBarEvaluator.evaluate(5000f, Float.POSITIVE_INFINITY, 0L),
        ).forEach { bar ->
            assertEquals(12, bar.ledCount)
            assertEquals(0, bar.ledsLit)
            assertEquals(GhostShiftStage.OFF, bar.stage)
            assertFalse(bar.flashOn)
            assertFalse(bar.redline)
            assertEquals(0f, bar.rpmFraction, 0f)
        }
    }

    @Test
    fun shiftBar_progressesGreenToAmberThenRedlineFlash() {
        val low = GhostShiftBarEvaluator.evaluate(rpm = 2000f, maxRpm = 10000f, nowMillis = 0L)
        assertEquals(0.2f, low.rpmFraction, 0.0001f)
        assertEquals(2, low.ledsLit)
        assertEquals(GhostShiftStage.GREEN, low.stage)
        assertFalse(low.flashOn)

        val mid = GhostShiftBarEvaluator.evaluate(rpm = 5000f, maxRpm = 10000f, nowMillis = 0L)
        assertEquals(6, mid.ledsLit)
        assertEquals(GhostShiftStage.GREEN, mid.stage)
        assertEquals(0xFF34D399L, mid.accentArgb)

        val amber = GhostShiftBarEvaluator.evaluate(rpm = 8000f, maxRpm = 10000f, nowMillis = 0L)
        assertEquals(9, amber.ledsLit)
        assertEquals(GhostShiftStage.AMBER, amber.stage)
        assertEquals(0xFFF5B942L, amber.accentArgb)
        assertFalse(amber.redline)

        // Redline starts at 92% and flashes on the 90 ms period.
        val justBefore = GhostShiftBarEvaluator.evaluate(rpm = 9199f, maxRpm = 10000f, nowMillis = 0L)
        assertEquals(GhostShiftStage.AMBER, justBefore.stage)
        assertEquals(11, justBefore.ledsLit)

        val redlineOn = GhostShiftBarEvaluator.evaluate(rpm = 9200f, maxRpm = 10000f, nowMillis = 0L)
        assertEquals(GhostShiftStage.CRIMSON_FLASH, redlineOn.stage)
        assertEquals(12, redlineOn.ledsLit)
        assertTrue(redlineOn.flashOn)
        assertTrue(redlineOn.redline)
        assertEquals(0xFFFF3B5CL, redlineOn.accentArgb)

        val redlineOff = GhostShiftBarEvaluator.evaluate(rpm = 9200f, maxRpm = 10000f, nowMillis = 90L)
        assertEquals(GhostShiftStage.CRIMSON_FLASH, redlineOff.stage)
        assertFalse(redlineOff.flashOn)
        assertEquals(90f, GhostShiftBarEvaluator.FLASH_PERIOD_MS.toFloat(), 0f)

        val redlineOnAgain = GhostShiftBarEvaluator.evaluate(rpm = 9200f, maxRpm = 10000f, nowMillis = 180L)
        assertTrue(redlineOnAgain.flashOn)

        // Over-rev clamps to 100% and remains capped at 12 LEDs.
        val overRev = GhostShiftBarEvaluator.evaluate(rpm = 15000f, maxRpm = 10000f, nowMillis = 0L)
        assertEquals(1f, overRev.rpmFraction, 0f)
        assertEquals(12, overRev.ledsLit)
        assertEquals(GhostShiftStage.CRIMSON_FLASH, overRev.stage)
    }

    @Test
    fun shiftBar_respectsCustomLedCountAndRedlineFraction() {
        val nineLed = GhostShiftBarEvaluator.evaluate(
            rpm = 7000f,
            maxRpm = 10000f,
            nowMillis = 0L,
            redlineFraction = 0.90f,
            ledCount = 9,
        )
        assertEquals(9, nineLed.ledCount)
        assertEquals(6, nineLed.ledsLit)
        assertEquals(GhostShiftStage.GREEN, nineLed.stage)
        assertFalse(nineLed.redline)

        val redlined = GhostShiftBarEvaluator.evaluate(
            rpm = 9000f,
            maxRpm = 10000f,
            nowMillis = 0L,
            redlineFraction = 0.90f,
            ledCount = 9,
        )
        assertEquals(9, redlined.ledsLit)
        assertEquals(GhostShiftStage.CRIMSON_FLASH, redlined.stage)
        assertTrue(redlined.redline)
    }

    @Test
    fun update_drivesShiftBarInSnapshotAndRespectsOverlayRedlineSetting() {
        val overlay = RacingDeltaGhostOverlay(redlineFraction = 0.85f)
        val state = overlay.update(
            lapProgress = 0.2f,
            elapsedSeconds = 18f,
            rpm = 8600f,
            maxRpm = 10000f,
            nowMillis = 270L,
        )
        assertEquals(12, state.shiftBar.ledCount)
        assertEquals(12, state.shiftBar.ledsLit)
        assertEquals(GhostShiftStage.CRIMSON_FLASH, state.shiftBar.stage)
        assertFalse(state.shiftBar.flashOn) // 270 / 90 = 3 (odd)
        assertFalse(state.flashingRedline)
        assertEquals(GhostHudAnchor.TOP_BROW, state.shiftBarAnchor)
        assertEquals(GhostHudAnchor.CORNERS, state.cornerDeltaAnchor)
        assertTrue(state.centerVisionClear)
        assertEquals(270L, state.updatedAtMillis)
    }

    // ── Reset + state flow + formatting ─────────────────────────────────────

    @Test
    fun resetLap_keepsReferenceWhileReset_clearsEverything() {
        val overlay = overlayWithReference()
        overlay.update(
            lapProgress = 1f / 3f,
            elapsedSeconds = 30f,
            rpm = 9200f,
            maxRpm = 10000f,
            tireTempsC = listOf(80f, 80f, 80f, 80f),
            tireWear = listOf(0.3f, 0.3f, 0.3f, 0.3f),
        )
        val afterResetLap = overlay.resetLap()
        assertTrue(afterResetLap.referenceAvailable)
        assertEquals(1, afterResetLap.lapNumber)
        assertEquals(0, afterResetLap.currentSectorIndex)
        assertTrue(afterResetLap.sectorSplits.none { it.completed })
        assertEquals(0f, afterResetLap.liveDeltaSeconds, 0f)
        assertEquals(0f, afterResetLap.trackProgress, 0f)

        val afterReset = overlay.reset()
        assertFalse(afterReset.referenceAvailable)
        assertEquals(0, afterReset.referenceSampleCount)
        assertEquals(1, afterReset.lapNumber)
        assertEquals(0, afterReset.currentSectorIndex)
        assertEquals(GhostShiftStage.OFF, afterReset.shiftBar.stage)
        assertEquals(0, afterReset.shiftBar.ledsLit)
        assertEquals(0L, afterReset.updatedAtMillis)
        assertTrue(afterReset.tireCorners.all { it.thermalBand == GhostTireThermalBand.COLD })
        assertTrue(afterReset.tireCorners.all { it.wearBand == GhostTireWearBand.FRESH })
        assertEquals(afterReset, overlay.state.value)
    }

    @Test
    fun stateFlow_emitsLatestSnapshotAfterEveryUpdate() {
        val overlay = overlayWithReference()
        val first = overlay.update(lapProgress = 0.25f, elapsedSeconds = 22f)
        assertEquals(first, overlay.state.value)
        val second = overlay.update(lapProgress = 0.5f, elapsedSeconds = 44f)
        assertEquals(second, overlay.state.value)
        assertEquals(-1f, overlay.state.value.liveDeltaSeconds, 0.001f)
        assertEquals("-1.000", overlay.state.value.deltaText)
    }

    @Test
    fun formatDeltaSeconds_handlesSignsRoundingAndNonFiniteValues() {
        assertEquals("0.000", RacingDeltaGhostOverlay.formatDeltaSeconds(0f))
        assertEquals("0.000", RacingDeltaGhostOverlay.formatDeltaSeconds(0.0004f))
        assertEquals("0.000", RacingDeltaGhostOverlay.formatDeltaSeconds(-0.0004f))
        assertEquals("+0.500", RacingDeltaGhostOverlay.formatDeltaSeconds(0.5f))
        assertEquals("-0.500", RacingDeltaGhostOverlay.formatDeltaSeconds(-0.5f))
        assertEquals("+1.234", RacingDeltaGhostOverlay.formatDeltaSeconds(1.2344f))
        assertEquals("-2.500", RacingDeltaGhostOverlay.formatDeltaSeconds(-2.5f))
        assertEquals("+65.432", RacingDeltaGhostOverlay.formatDeltaSeconds(65.432f))
        assertEquals("0.000", RacingDeltaGhostOverlay.formatDeltaSeconds(Float.NaN))
        assertEquals("0.000", RacingDeltaGhostOverlay.formatDeltaSeconds(Float.POSITIVE_INFINITY))
    }

    @Test
    fun enumsExposeStableLabelsAndAccents() {
        assertEquals(listOf("NONE", "PURPLE", "GREEN", "AMBER"), GhostSectorVerdict.entries.map { it.name })
        assertEquals(listOf("FL", "FR", "RL", "RR"), GhostTireCorner.entries.map { it.label })
        assertEquals(4, GhostTireThermalBand.entries.size)
        assertEquals(4, GhostTireWearBand.entries.size)
        assertEquals(listOf("OFF", "GREEN", "AMBER", "CRIMSON_FLASH"), GhostShiftStage.entries.map { it.name })
        assertEquals(3, GhostHudAnchor.entries.size)
        assertEquals(0xFFB57BFFL, GhostSectorVerdict.PURPLE.accentArgb)
        assertEquals(0xFF34D399L, GhostSectorVerdict.GREEN.accentArgb)
        assertEquals(0xFFF5B942L, GhostSectorVerdict.AMBER.accentArgb)
        assertEquals(0x00000000L, GhostSectorVerdict.NONE.accentArgb)
        // Off stage has no accent.
        assertEquals(0x00000000L, GhostShiftBar().accentArgb)
    }
}
