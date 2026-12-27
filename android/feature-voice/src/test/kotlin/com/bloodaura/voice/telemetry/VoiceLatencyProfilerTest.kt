package com.bloodaura.voice.telemetry

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLatencyProfilerTest {

    private fun fullTurn(
        wake: Double = 18.0,
        stt: Double = 70.0,
        openAi: Double = 260.0,
        chunk: Double = 95.0,
        neuTts: Double = 47.0,
        audio: Double = 8.0,
        tool: Double = 9.0,
        bargeIn: Double = 4.0,
    ): Map<VoicePipelineStage, Double> = mapOf(
        VoicePipelineStage.WAKE_DETECT to wake,
        VoicePipelineStage.STT_ENDPOINT_TO_FINAL to stt,
        VoicePipelineStage.OPENAI_TTFT to openAi,
        VoicePipelineStage.FIRST_SENTENCE_CHUNK to chunk,
        VoicePipelineStage.NEUTTS_TTFA to neuTts,
        VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to audio,
        VoicePipelineStage.TOOL_EXECUTION to tool,
        VoicePipelineStage.BARGE_IN_STOP to bargeIn,
    )

    private fun assertClose(expected: Double, actual: Double, delta: Double = 1e-9) {
        assertEquals(expected, actual, delta)
    }

    // ------------------------------------------------------------------ enum / targets

    @Test
    fun stageEnumContainsExactlyEightOrderedStages() {
        val stages = VoicePipelineStage.entries
        assertEquals(8, stages.size)
        assertEquals(
            listOf(
                "WAKE_DETECT",
                "STT_ENDPOINT_TO_FINAL",
                "OPENAI_TTFT",
                "FIRST_SENTENCE_CHUNK",
                "NEUTTS_TTFA",
                "AUDIO_TRACK_FIRST_PLAY",
                "TOOL_EXECUTION",
                "BARGE_IN_STOP",
            ),
            stages.map { it.name },
        )
    }

    @Test
    fun wakeDetectTargetIs30Ms() {
        assertEquals(30.0, VoicePipelineStage.WAKE_DETECT.targetMs, 0.0)
    }

    @Test
    fun sttEndpointToFinalTargetIs120Ms() {
        assertEquals(120.0, VoicePipelineStage.STT_ENDPOINT_TO_FINAL.targetMs, 0.0)
    }

    @Test
    fun openAiTtftTargetIs450Ms() {
        assertEquals(450.0, VoicePipelineStage.OPENAI_TTFT.targetMs, 0.0)
    }

    @Test
    fun firstSentenceChunkTargetIs180Ms() {
        assertEquals(180.0, VoicePipelineStage.FIRST_SENTENCE_CHUNK.targetMs, 0.0)
    }

    @Test
    fun neuTtsTtfaTargetIs60Ms() {
        assertEquals(60.0, VoicePipelineStage.NEUTTS_TTFA.targetMs, 0.0)
    }

    @Test
    fun audioTrackFirstPlayTargetIs15Ms() {
        assertEquals(15.0, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY.targetMs, 0.0)
    }

    @Test
    fun toolExecutionTargetIs20Ms() {
        assertEquals(20.0, VoicePipelineStage.TOOL_EXECUTION.targetMs, 0.0)
    }

    @Test
    fun bargeInStopTargetIs10Ms() {
        assertEquals(10.0, VoicePipelineStage.BARGE_IN_STOP.targetMs, 0.0)
    }

    @Test
    fun voiceToVoiceStagesAreSttFinalToBoseFirstAudioCore() {
        assertEquals(
            listOf(
                VoicePipelineStage.OPENAI_TTFT,
                VoicePipelineStage.FIRST_SENTENCE_CHUNK,
                VoicePipelineStage.NEUTTS_TTFA,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY,
            ),
            VoicePipelineStage.VOICE_TO_VOICE_STAGES,
        )
        assertTrue(VoicePipelineStage.OPENAI_TTFT.isVoiceToVoiceStage)
        assertFalse(VoicePipelineStage.WAKE_DETECT.isVoiceToVoiceStage)
        assertFalse(VoicePipelineStage.TOOL_EXECUTION.isVoiceToVoiceStage)
        assertFalse(VoicePipelineStage.BARGE_IN_STOP.isVoiceToVoiceStage)
    }

    @Test
    fun voiceToVoiceBudgetIs705MsAndFullWaterfallBudgetIs885Ms() {
        assertEquals(705.0, VoicePipelineStage.VOICE_TO_VOICE_TARGET_MS, 0.0)
        assertEquals(885.0, VoicePipelineStage.FULL_WATERFALL_TARGET_MS, 0.0)
    }

    @Test
    fun slaTargetAliasMatchesTarget() {
        VoicePipelineStage.entries.forEach { stage ->
            assertEquals(stage.targetMs, stage.slaTargetMs, 0.0)
        }
    }

    // ------------------------------------------------------------------ breakdown math

    @Test
    fun fullTurnComputesVoiceToVoiceTtfaExcludingWakeSttToolAndBargeIn() {
        val breakdown = TurnLatencyBreakdown.create("t1", fullTurn(), recordedAtMs = 123L)
        // 260 + 95 + 47 + 8 = 410; excludes wake 18, stt 70, tool 9, bargeIn 4.
        assertEquals(410.0, breakdown.voiceToVoiceTtfaMs!!, 0.0)
        assertEquals(breakdown.voiceToVoiceTtfaMs, breakdown.totalVoiceToVoiceMs)
        assertEquals(breakdown.voiceToVoiceTtfaMs, breakdown.ttfaMs)
        assertEquals(123L, breakdown.recordedAtMs)
    }

    @Test
    fun partialCoreTurnSumsOnlyMeasuredVoiceToVoiceStages() {
        val breakdown = TurnLatencyBreakdown.create(
            "partial",
            mapOf(
                VoicePipelineStage.OPENAI_TTFT to 200.0,
                VoicePipelineStage.NEUTTS_TTFA to 40.0,
                VoicePipelineStage.WAKE_DETECT to 20.0,
            ),
        )
        assertEquals(240.0, breakdown.voiceToVoiceTtfaMs!!, 0.0)
    }

    @Test
    fun turnWithoutCoreStagesHasNullTtfa() {
        val breakdown = TurnLatencyBreakdown.create(
            "wake-only",
            mapOf(VoicePipelineStage.WAKE_DETECT to 20.0),
        )
        assertNull(breakdown.voiceToVoiceTtfaMs)
        assertNull(breakdown.totalVoiceToVoiceMs)
    }

    @Test
    fun emptyTurnGradesWarnAndHasNullBottleneck() {
        val breakdown = TurnLatencyBreakdown.create("empty", emptyMap())
        assertEquals(SlaGrade.WARN, breakdown.grade)
        assertNull(breakdown.bottleneckStage)
        assertNull(breakdown.bottleneckShare)
        assertTrue(breakdown.measuredStages.isEmpty())
    }

    @Test
    fun stagesAreNormalizedInWaterfallOrder() {
        val breakdown = TurnLatencyBreakdown.create(
            "ordered",
            linkedMapOf(
                VoicePipelineStage.BARGE_IN_STOP to 4.0,
                VoicePipelineStage.WAKE_DETECT to 10.0,
                VoicePipelineStage.OPENAI_TTFT to 100.0,
            ),
        )
        assertEquals(
            listOf(
                VoicePipelineStage.WAKE_DETECT,
                VoicePipelineStage.OPENAI_TTFT,
                VoicePipelineStage.BARGE_IN_STOP,
            ),
            breakdown.stageMs.keys.toList(),
        )
    }

    @Test
    fun bottleneckIsHighestBudgetUtilizationNotLargestAbsoluteDuration() {
        // OPENAI is 300 ms (66.7% of 450 ms), BARGE_IN is 9.5 ms (95% of 10 ms).
        val breakdown = TurnLatencyBreakdown.create(
            "bottleneck-ratio",
            mapOf(
                VoicePipelineStage.OPENAI_TTFT to 300.0,
                VoicePipelineStage.BARGE_IN_STOP to 9.5,
            ),
        )
        assertEquals(VoicePipelineStage.BARGE_IN_STOP, breakdown.bottleneckStage)
        assertClose(0.95, breakdown.utilization(VoicePipelineStage.BARGE_IN_STOP)!!)
    }

    @Test
    fun bottleneckTieBreaksByLargerAbsoluteDuration() {
        // Both are at 50% of budget; OPENAI 225 ms beats BARGE_IN 5 ms.
        val breakdown = TurnLatencyBreakdown.create(
            "tie",
            mapOf(
                VoicePipelineStage.OPENAI_TTFT to 225.0,
                VoicePipelineStage.BARGE_IN_STOP to 5.0,
            ),
        )
        assertEquals(VoicePipelineStage.OPENAI_TTFT, breakdown.bottleneckStage)
    }

    @Test
    fun bottleneckShareIsFractionOfTotalMeasuredStageTime() {
        val breakdown = TurnLatencyBreakdown.create(
            "share",
            mapOf(
                VoicePipelineStage.OPENAI_TTFT to 300.0,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 10.0,
            ),
        )
        assertEquals(VoicePipelineStage.OPENAI_TTFT, breakdown.bottleneckStage)
        assertClose(300.0 / 310.0, breakdown.bottleneckShare!!)
    }

    @Test
    fun fastTurnGradesPass() {
        val breakdown = TurnLatencyBreakdown.create("fast", fullTurn())
        assertEquals(SlaGrade.PASS, breakdown.grade)
        assertTrue(breakdown.withinSla)
        assertTrue(breakdown.failedStages.isEmpty())
        assertTrue(breakdown.warningStages.isEmpty())
    }

    @Test
    fun turnAtEightyPercentOfBudgetGradesWarn() {
        // OPENAI 450 * 0.8 = 360.
        val breakdown = TurnLatencyBreakdown.create("warn", fullTurn(openAi = 360.0))
        assertEquals(SlaGrade.WARN, breakdown.grade)
        assertEquals(
            StageBudgetStatus.WARN,
            breakdown.stageStatus(VoicePipelineStage.OPENAI_TTFT),
        )
        assertEquals(listOf(VoicePipelineStage.OPENAI_TTFT), breakdown.warningStages)
    }

    @Test
    fun turnExceedingOneStageBudgetGradesFail() {
        val breakdown = TurnLatencyBreakdown.create("fail", fullTurn(openAi = 450.1))
        assertEquals(SlaGrade.FAIL, breakdown.grade)
        assertFalse(breakdown.withinSla)
        assertEquals(
            StageBudgetStatus.FAIL,
            breakdown.stageStatus(VoicePipelineStage.OPENAI_TTFT),
        )
        assertEquals(listOf(VoicePipelineStage.OPENAI_TTFT), breakdown.failedStages)
    }

    @Test
    fun stageExactlyAtBudgetIsWarnNotFail() {
        val breakdown = TurnLatencyBreakdown.create("edge", fullTurn(bargeIn = 10.0))
        assertEquals(
            StageBudgetStatus.WARN,
            breakdown.stageStatus(VoicePipelineStage.BARGE_IN_STOP),
        )
        assertEquals(SlaGrade.WARN, breakdown.grade)
    }

    @Test
    fun unmeasuredStageReportsNotMeasured() {
        val breakdown = TurnLatencyBreakdown.create(
            "no-barge",
            mapOf(VoicePipelineStage.WAKE_DETECT to 10.0),
        )
        assertEquals(
            StageBudgetStatus.NOT_MEASURED,
            breakdown.stageStatus(VoicePipelineStage.BARGE_IN_STOP),
        )
        assertNull(breakdown.ms(VoicePipelineStage.BARGE_IN_STOP))
        assertNull(breakdown.utilization(VoicePipelineStage.BARGE_IN_STOP))
    }

    @Test
    fun negativeOrNonFiniteStageDurationsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            TurnLatencyBreakdown.create(
                "negative",
                mapOf(VoicePipelineStage.WAKE_DETECT to -0.1),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            TurnLatencyBreakdown.create(
                "nan",
                mapOf(VoicePipelineStage.WAKE_DETECT to Double.NaN),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            TurnLatencyBreakdown.create(
                "infinite",
                mapOf(VoicePipelineStage.WAKE_DETECT to Double.POSITIVE_INFINITY),
            )
        }
    }

    @Test
    fun cacheHitSubMillisecondFlagIsTrueForFastCachedPhrase() {
        val breakdown = TurnLatencyBreakdown.create(
            turnId = "cache",
            stageMs = mapOf(
                VoicePipelineStage.WAKE_DETECT to 0.2,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 0.4,
            ),
            cacheHit = true,
        )
        assertTrue(breakdown.cacheHit)
        assertEquals(0.4, breakdown.voiceToVoiceTtfaMs!!, 0.0)
        assertTrue(breakdown.isSubMillisecondCacheHit)
        assertEquals(SlaGrade.PASS, breakdown.grade)
    }

    @Test
    fun cacheHitFlagFalseOrSlowCacheTurnIsNotSubMillisecondHit() {
        val slow = TurnLatencyBreakdown.create(
            turnId = "slow-cache",
            stageMs = fullTurn(openAi = 5.0, chunk = 1.0, neuTts = 3.0, audio = 1.0),
            cacheHit = true,
        )
        assertFalse(slow.isSubMillisecondCacheHit)

        val uncached = TurnLatencyBreakdown.create(
            turnId = "uncached",
            stageMs = mapOf(VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 0.4),
            cacheHit = false,
        )
        assertFalse(uncached.isSubMillisecondCacheHit)
    }

    @Test
    fun cacheHitWithoutMeasuredTtfaIsNotSubMillisecondHit() {
        val cached = TurnLatencyBreakdown.create(
            turnId = "cache-no-ttfa",
            stageMs = mapOf(VoicePipelineStage.WAKE_DETECT to 0.5),
            cacheHit = true,
        )
        assertTrue(cached.cacheHit)
        assertFalse(cached.isSubMillisecondCacheHit)
    }

    @Test
    fun offlineNluFlagIsPreserved() {
        val breakdown = TurnLatencyBreakdown.create(
            "offline",
            fullTurn(),
            offlineNlu = true,
            cacheHit = true,
        )
        assertTrue(breakdown.offlineNlu)
        assertTrue(breakdown.cacheHit)
    }

    // ------------------------------------------------------------------ profiler lifecycle

    @Test
    fun profilerStartsEmptyWithStateFlowSnapshot() {
        val profiler = VoiceLatencyProfiler(clockMs = { 5_000L })
        val flow: StateFlow<VoiceLatencySnapshot> = profiler.snapshot
        assertEquals(flow, profiler.state)
        assertEquals(0, flow.value.windowTurnCount)
        assertEquals(0L, flow.value.totalTurnsRecorded)
        assertNull(flow.value.lastTurn)
        assertFalse(flow.value.hasRegression)
        assertEquals(100, flow.value.windowLimit)
        assertEquals(5_000L, flow.value.generatedAtMs)
    }

    @Test
    fun markStageMeasuresSequentialBoundariesUsingInjectedClock() {
        var now = 1_000L
        val profiler = VoiceLatencyProfiler(clockMs = { now })
        val id = profiler.startTurn()
        now += 12
        assertClose(12.0, profiler.markStage(id, VoicePipelineStage.WAKE_DETECT))
        now += 45
        assertClose(45.0, profiler.markStage(id, VoicePipelineStage.STT_ENDPOINT_TO_FINAL))
        now += 310
        assertClose(310.0, profiler.markStage(id, VoicePipelineStage.OPENAI_TTFT))
        now += 80
        assertClose(80.0, profiler.markStage(id, VoicePipelineStage.FIRST_SENTENCE_CHUNK))
        now += 47
        assertClose(47.0, profiler.markStage(id, VoicePipelineStage.NEUTTS_TTFA))
        now += 9
        assertClose(9.0, profiler.markStage(id, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY))
        val turn = profiler.finishTurn(id)!!
        assertEquals(12.0, turn.ms(VoicePipelineStage.WAKE_DETECT)!!, 0.0)
        assertEquals(310.0, turn.ms(VoicePipelineStage.OPENAI_TTFT)!!, 0.0)
        assertEquals(310.0 + 80.0 + 47.0 + 9.0, turn.voiceToVoiceTtfaMs!!, 0.0)
        assertEquals(now, turn.recordedAtMs)
    }

    @Test
    fun markStageUsesClockDefaultWhenAtMsOmitted() {
        var now = 1_000L
        val profiler = VoiceLatencyProfiler(clockMs = { now })
        val id = profiler.startTurn(turnId = "clocked")
        now = 1_025L
        assertEquals(25.0, profiler.markStage(id, VoicePipelineStage.WAKE_DETECT), 0.0)
        assertEquals(25.0, profiler.finishTurn(id)!!.ms(VoicePipelineStage.WAKE_DETECT)!!, 0.0)
    }

    @Test
    fun markStageClampsNonMonotonicClockToZero() {
        var now = 100L
        val profiler = VoiceLatencyProfiler(clockMs = { now })
        val id = profiler.startTurn()
        now = 90L
        assertEquals(0.0, profiler.markStage(id, VoicePipelineStage.WAKE_DETECT), 0.0)
        now = 130L
        // Previous boundary stays at 100, so next stage is 30 ms.
        assertEquals(30.0, profiler.markStage(id, VoicePipelineStage.STT_ENDPOINT_TO_FINAL), 0.0)
    }

    @Test
    fun beginStageAndCompleteStageMeasureExplicitWindow() {
        var now = 500L
        val profiler = VoiceLatencyProfiler(clockMs = { now })
        val id = profiler.startTurn(turnId = "tool")
        profiler.beginStage(id, VoicePipelineStage.TOOL_EXECUTION)
        now = 512L
        assertEquals(12.0, profiler.completeStage(id, VoicePipelineStage.TOOL_EXECUTION), 0.0)
        val turn = profiler.finishTurn(id)!!
        assertEquals(12.0, turn.ms(VoicePipelineStage.TOOL_EXECUTION)!!, 0.0)
    }

    @Test
    fun completeStageWithoutBeginThrows() {
        val profiler = VoiceLatencyProfiler(clockMs = { 10L })
        val id = profiler.startTurn()
        assertThrows(IllegalStateException::class.java) {
            profiler.completeStage(id, VoicePipelineStage.BARGE_IN_STOP)
        }
    }

    @Test
    fun recordStageStoresExternallyMeasuredDurationAndReplacesPrevious() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val id = profiler.startTurn()
        profiler.recordStage(id, VoicePipelineStage.NEUTTS_TTFA, 47.5)
        profiler.recordStage(id, VoicePipelineStage.NEUTTS_TTFA, 52.25)
        val turn = profiler.finishTurn(id)!!
        assertEquals(52.25, turn.ms(VoicePipelineStage.NEUTTS_TTFA)!!, 0.0)
    }

    @Test
    fun recordStageRejectsNegativeAndNaN() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val id = profiler.startTurn()
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordStage(id, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY, -1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordStage(id, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY, Double.NaN)
        }
    }

    @Test
    fun recordStageNanosPreservesSubMillisecondPrecision() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val id = profiler.startTurn()
        profiler.recordStageNanos(id, VoicePipelineStage.NEUTTS_TTFA, 47_000_000L)
        profiler.recordStageNanos(id, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY, 450_000L)
        val turn = profiler.finishTurn(id)!!
        assertEquals(47.0, turn.ms(VoicePipelineStage.NEUTTS_TTFA)!!, 0.0)
        assertEquals(0.45, turn.ms(VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY)!!, 1e-9)
        assertEquals(47.45, turn.voiceToVoiceTtfaMs!!, 1e-9)

        val id2 = profiler.startTurn()
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordStageNanos(id2, VoicePipelineStage.WAKE_DETECT, -1L)
        }
    }

    @Test
    fun updateTurnFlagsChangesCacheAndOfflineNlu() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val id = profiler.startTurn(cacheHit = false, offlineNlu = false)
        profiler.updateTurnFlags(id, cacheHit = true, offlineNlu = true)
        val turn = profiler.finishTurn(id)!!
        assertTrue(turn.cacheHit)
        assertTrue(turn.offlineNlu)

        val id2 = profiler.startTurn(cacheHit = true, offlineNlu = true)
        profiler.updateTurnFlags(id2, cacheHit = false)
        val turn2 = profiler.finishTurn(id2)!!
        assertFalse(turn2.cacheHit)
        assertTrue(turn2.offlineNlu)
    }

    @Test
    fun finishTurnPublishesSnapshotImmediately() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val id = profiler.startTurn()
        profiler.recordStage(id, VoicePipelineStage.OPENAI_TTFT, 200.0)
        val turn = profiler.finishTurn(id)!!
        val snap = profiler.snapshot.value
        assertEquals(turn, snap.lastTurn)
        assertEquals(1, snap.windowTurnCount)
        assertEquals(1L, snap.totalTurnsRecorded)
        assertEquals(turn, snap.recentTurns.single())
        assertEquals(200.0, snap.stageStats[VoicePipelineStage.OPENAI_TTFT]!!.p50Ms, 0.0)
    }

    @Test
    fun inFlightTurnDoesNotPublishUntilFinished() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val id = profiler.startTurn()
        profiler.recordStage(id, VoicePipelineStage.WAKE_DETECT, 10.0)
        assertEquals(0, profiler.snapshot.value.windowTurnCount)
        assertNull(profiler.snapshot.value.lastTurn)
    }

    @Test
    fun finishUnknownTurnReturnsNullAndLeavesSnapshotUntouched() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        assertNull(profiler.finishTurn("missing"))
        assertNull(profiler.endTurn("missing"))
        assertNull(profiler.completeTurn("missing"))
        assertEquals(0, profiler.snapshot.value.windowTurnCount)
    }

    @Test
    fun startTurnRejectsDuplicateActiveIdButAllowsReuseAfterFinish() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.startTurn(turnId = "same")
        assertThrows(IllegalArgumentException::class.java) {
            profiler.startTurn(turnId = "same")
        }
        profiler.finishTurn("same")
        // Recording a new turn with the same id after completion is allowed.
        profiler.startTurn(turnId = "same")
        assertNotNull(profiler.finishTurn("same"))
    }

    @Test
    fun generatedTurnIdsAreUnique() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val a = profiler.startTurn()
        val b = profiler.startTurn()
        profiler.finishTurn(a)
        profiler.finishTurn(b)
        val c = profiler.recordTurn(fullTurn()).turnId
        assertTrue(a != b)
        assertTrue(b != c)
        assertTrue(a.startsWith("turn-"))
    }

    @Test
    fun cancelTurnDiscardsActiveTurnWithoutRecording() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        val id = profiler.startTurn()
        profiler.recordStage(id, VoicePipelineStage.WAKE_DETECT, 10.0)
        assertTrue(profiler.cancelTurn(id))
        assertFalse(profiler.cancelTurn(id))
        assertNull(profiler.finishTurn(id))
        assertEquals(0L, profiler.snapshot.value.totalTurnsRecorded)
    }

    @Test
    fun recordTurnDirectlyBuildsBreakdownWithExplicitFlagsAndId() {
        val profiler = VoiceLatencyProfiler(clockMs = { 8_888L })
        val turn = profiler.recordTurn(
            stageMs = fullTurn(),
            cacheHit = true,
            offlineNlu = true,
            turnId = "direct-1",
        )
        assertEquals("direct-1", turn.turnId)
        assertTrue(turn.cacheHit)
        assertTrue(turn.offlineNlu)
        assertEquals(8_888L, turn.recordedAtMs)
        assertEquals(turn, profiler.snapshot.value.lastTurn)
    }

    @Test
    fun profileTurnAndRecordVoiceTurnAliasRecordTurn() {
        val profiler = VoiceLatencyProfiler(clockMs = { 100L })
        val a = profiler.profileTurn(fullTurn(), turnId = "a")
        val b = profiler.recordVoiceTurn(fullTurn(), turnId = "b")
        assertEquals("a", a.turnId)
        assertEquals("b", b.turnId)
        assertEquals(2, profiler.snapshot.value.windowTurnCount)
    }

    // ------------------------------------------------------------------ statistics

    @Test
    fun exactPercentilesUseLinearInterpolation() {
        val samples = (1..10).map { it.toDouble() }
        val stats = LatencyStats.fromSamples(samples, targetMs = 100.0)!!
        assertEquals(10, stats.sampleCount)
        assertEquals(5.5, stats.p50Ms, 1e-9)
        assertEquals(9.55, stats.p95Ms, 1e-9)
        assertEquals(9.91, stats.p99Ms, 1e-9)
        assertEquals(5.5, stats.meanMs, 1e-9)
        assertEquals(1.0, stats.minMs, 0.0)
        assertEquals(10.0, stats.maxMs, 0.0)
    }

    @Test
    fun percentileOnSingleSampleReturnsThatSample() {
        val stats = LatencyStats.fromSamples(listOf(47.0), 60.0)!!
        assertEquals(47.0, stats.p50Ms, 0.0)
        assertEquals(47.0, stats.p95Ms, 0.0)
        assertEquals(47.0, stats.p99Ms, 0.0)
        assertEquals(47.0, stats.meanMs, 0.0)
        assertEquals(47.0, stats.minMs, 0.0)
        assertEquals(47.0, stats.maxMs, 0.0)
    }

    @Test
    fun exactPercentileHandlesUnsortedSamples() {
        val stats = LatencyStats.fromSamples(listOf(9.0, 1.0, 5.0, 3.0), 10.0)!!
        assertEquals(4.0, stats.p50Ms, 0.0)
        assertEquals(8.4, stats.p95Ms, 1e-9)
        assertEquals(8.88, stats.p99Ms, 1e-9)
        assertEquals(4.5, stats.meanMs, 0.0)
        assertEquals(1.0, stats.minMs, 0.0)
        assertEquals(9.0, stats.maxMs, 0.0)
    }

    @Test
    fun percentileFunctionClampsAndRejectsEmpty() {
        assertThrows(IllegalArgumentException::class.java) {
            LatencyStats.percentile(emptyList(), 50.0)
        }
        val sorted = listOf(1.0, 2.0, 3.0)
        assertEquals(1.0, LatencyStats.percentile(sorted, -5.0), 0.0)
        assertEquals(3.0, LatencyStats.percentile(sorted, 150.0), 0.0)
        assertEquals(2.0, LatencyStats.percentile(sorted, 50.0), 0.0)
    }

    @Test
    fun emptySamplesProduceNullStats() {
        assertNull(LatencyStats.fromSamples(emptyList(), 30.0))
    }

    @Test
    fun latencyStatsExposeBudgetAndRegressionProperties() {
        val stats = LatencyStats.fromSamples(listOf(20.0, 26.0, 31.0), 30.0)!!
        assertEquals(30.5, stats.p95Ms, 1e-9)
        assertFalse(stats.meetsSlaAtP95)
        assertEquals(SlaGrade.FAIL, stats.budgetStatus)
        assertFalse(stats.regressionDetected)
        assertClose(30.5 / 30.0, stats.p95Utilization)
        assertClose((30.5 / 30.0 - 1.0) * 100.0, stats.p95ExcessPercent)
    }

    @Test
    fun rollingStatsPerStageAndOverallMatchWindowSamples() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(
            mapOf(
                VoicePipelineStage.OPENAI_TTFT to 200.0,
                VoicePipelineStage.FIRST_SENTENCE_CHUNK to 100.0,
                VoicePipelineStage.NEUTTS_TTFA to 40.0,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 10.0,
            ),
        )
        profiler.recordTurn(
            mapOf(
                VoicePipelineStage.OPENAI_TTFT to 300.0,
                VoicePipelineStage.FIRST_SENTENCE_CHUNK to 120.0,
                VoicePipelineStage.NEUTTS_TTFA to 50.0,
                VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 12.0,
            ),
        )
        val snap = profiler.snapshot.value
        val openAi = snap.stageStats[VoicePipelineStage.OPENAI_TTFT]!!
        assertEquals(2, openAi.sampleCount)
        assertEquals(250.0, openAi.meanMs, 0.0)
        assertEquals(200.0, openAi.minMs, 0.0)
        assertEquals(300.0, openAi.maxMs, 0.0)
        assertEquals(250.0, openAi.p50Ms, 1e-9)
        assertEquals(295.0, openAi.p95Ms, 1e-9)
        assertEquals(299.0, openAi.p99Ms, 1e-9)

        val overall = snap.overallStats!!
        // TTFAs: 350 and 482.
        assertEquals(2, overall.sampleCount)
        assertEquals(416.0, overall.meanMs, 0.0)
        assertEquals(416.0, overall.p50Ms, 1e-9)
        assertEquals(475.4, overall.p95Ms, 1e-9)
        assertEquals(475.4, snap.p95VoiceToVoiceMs!!, 1e-9)
        assertEquals(705.0, overall.targetMs, 0.0)
    }

    @Test
    fun rollingWindowKeepsLast100TurnsByDefault() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        var lastTurnId = ""
        repeat(105) { index ->
            val turn = profiler.recordTurn(
                stageMs = mapOf(VoicePipelineStage.WAKE_DETECT to 5.0 + index),
                turnId = "turn-$index",
            )
            lastTurnId = turn.turnId
        }
        val snap = profiler.snapshot.value
        assertEquals(100, snap.windowTurnCount)
        assertEquals(100, snap.recentTurns.size)
        assertEquals(105L, snap.totalTurnsRecorded)
        assertEquals("turn-5", snap.recentTurns.first().turnId)
        assertEquals(lastTurnId, snap.recentTurns.last().turnId)
        // Last 100 samples are 10..109.
        val stats = snap.stageStats[VoicePipelineStage.WAKE_DETECT]!!
        assertEquals(100, stats.sampleCount)
        assertEquals(10.0, stats.minMs, 0.0)
        assertEquals(109.0, stats.maxMs, 0.0)
        assertEquals(59.5, stats.p50Ms, 1e-9)
    }

    @Test
    fun customWindowSizeIsRespected() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L }, windowSize = 3)
        repeat(5) { i ->
            profiler.recordTurn(
                mapOf(VoicePipelineStage.NEUTTS_TTFA to (40.0 + i)),
                turnId = "t$i",
            )
        }
        val snap = profiler.snapshot.value
        assertEquals(3, snap.windowLimit)
        assertEquals(3, snap.windowTurnCount)
        assertEquals(listOf("t2", "t3", "t4"), snap.recentTurns.map { it.turnId })
        assertEquals(42.0, snap.stageStats[VoicePipelineStage.NEUTTS_TTFA]!!.minMs, 0.0)
        assertEquals(44.0, snap.stageStats[VoicePipelineStage.NEUTTS_TTFA]!!.maxMs, 0.0)
    }

    @Test
    fun snapshotComputesCacheHitAndOfflineNluRatesOverWindow() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(fullTurn(), cacheHit = true, offlineNlu = true)
        profiler.recordTurn(fullTurn(), cacheHit = true, offlineNlu = false)
        profiler.recordTurn(fullTurn(), cacheHit = false, offlineNlu = true)
        profiler.recordTurn(fullTurn(), cacheHit = false, offlineNlu = false)
        val snap = profiler.snapshot.value
        assertEquals(0.5, snap.cacheHitRate, 0.0)
        assertEquals(0.5, snap.offlineNluRate, 0.0)
    }

    @Test
    fun snapshotCountsBottlenecksAcrossWindow() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(fullTurn(openAi = 420.0, neuTts = 30.0)) // OPENAI bottleneck
        profiler.recordTurn(fullTurn(openAi = 430.0, neuTts = 30.0)) // OPENAI bottleneck
        profiler.recordTurn(
            mapOf(
                VoicePipelineStage.OPENAI_TTFT to 50.0,
                VoicePipelineStage.BARGE_IN_STOP to 9.5,
            ),
        )
        val snap = profiler.snapshot.value
        assertEquals(2, snap.bottleneckCounts[VoicePipelineStage.OPENAI_TTFT])
        assertEquals(1, snap.bottleneckCounts[VoicePipelineStage.BARGE_IN_STOP])
        assertEquals(VoicePipelineStage.OPENAI_TTFT, snap.worstStageByP95)
    }

    @Test
    fun incompleteTurnsStillContributeToStageStatsButNotMissingOnes() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(mapOf(VoicePipelineStage.WAKE_DETECT to 12.0))
        profiler.recordTurn(fullTurn() - VoicePipelineStage.BARGE_IN_STOP)
        val snap = profiler.snapshot.value
        assertEquals(2, snap.stageStats[VoicePipelineStage.WAKE_DETECT]!!.sampleCount)
        assertEquals(1, snap.stageStats[VoicePipelineStage.OPENAI_TTFT]!!.sampleCount)
        assertEquals(1, snap.overallStats!!.sampleCount)
        assertNull(snap.stageStats[VoicePipelineStage.BARGE_IN_STOP])
    }

    // ------------------------------------------------------------------ regression detector

    @Test
    fun regressionFlaggedWhenRollingP95ExceedsTargetByMoreThan25Percent() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        // WAKE target 30, threshold 37.5.
        profiler.recordTurn(fullTurn(wake = 38.0))
        val snap = profiler.snapshot.value
        assertTrue(snap.hasRegression)
        assertTrue(snap.regressionDetected)
        val alert = snap.regressions.single { it.stage == VoicePipelineStage.WAKE_DETECT }
        assertEquals(38.0, alert.p95Ms, 0.0)
        assertEquals(30.0, alert.targetMs, 0.0)
        assertEquals(37.5, alert.allowedMaxMs, 0.0)
        assertEquals(((38.0 / 30.0) - 1.0) * 100.0, alert.excessPercent, 1e-9)
        assertEquals(8.0, alert.excessMs, 0.0)
        assertFalse(alert.isOverall)
    }

    @Test
    fun noRegressionFlagAtExactlyTwentyFivePercentOverTarget() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        // WAKE 37.5 is exactly 25% over 30; strict > is required.
        profiler.recordTurn(
            mapOf(
                VoicePipelineStage.WAKE_DETECT to 37.5,
                VoicePipelineStage.OPENAI_TTFT to 100.0,
            ),
        )
        val snap = profiler.snapshot.value
        // OPENAI at 100 is far under its threshold, so only WAKE could alert.
        assertTrue(snap.regressions.none { it.stage == VoicePipelineStage.WAKE_DETECT })
    }

    @Test
    fun overallVoiceToVoiceRegressionIsDetectedWithNullStage() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        // TTFA = 600 + 200 + 70 + 10 = 880? Need > 705 * 1.25 = 881.25.
        profiler.recordTurn(fullTurn(openAi = 600.0, chunk = 200.0, neuTts = 72.0, audio = 10.0))
        val snap = profiler.snapshot.value
        val overallAlert = snap.overallRegression
        assertNotNull(overallAlert)
        assertEquals(null, overallAlert!!.stage)
        assertTrue(overallAlert.isOverall)
        assertEquals(LatencyRegression.OVERALL_TTFA_LABEL, overallAlert.label)
        assertEquals(882.0, overallAlert.p95Ms, 0.0)
        assertEquals(705.0, overallAlert.targetMs, 0.0)
        assertEquals(881.25, overallAlert.allowedMaxMs, 0.0)
    }

    @Test
    fun regressionListOrdersStageAlertsThenOverall() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(fullTurn(openAi = 600.0, chunk = 200.0, neuTts = 72.0, audio = 10.0))
        val regressions = profiler.snapshot.value.regressions
        val stages = regressions.map { it.stage }
        // OPENAI, FIRST_SENTENCE_CHUNK, NEUTTS_TTFA, AUDIO_TRACK_FIRST_PLAY alerts then overall.
        assertEquals(VoicePipelineStage.OPENAI_TTFT, stages.first())
        assertNull(stages.last())
        assertEquals(regressions.size - 1, stages.count { it != null })
    }

    @Test
    fun rollingP95RegressionUsesWindowNotLifetimeAndRecoversWhenSlowSamplesAgeOut() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L }, windowSize = 4)
        // One exceptionally slow turn with 1-sample p95 triggers alert.
        profiler.recordTurn(mapOf(VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 20.0))
        assertTrue(profiler.snapshot.value.hasRegression)
        // Four fast turns push slow sample out of window; alert clears.
        repeat(4) {
            profiler.recordTurn(mapOf(VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY to 5.0))
        }
        val snap = profiler.snapshot.value
        assertFalse(snap.hasRegression)
        assertEquals(5, snap.totalTurnsRecorded)
        assertEquals(5.0, snap.stageStats[VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY]!!.p95Ms, 0.0)
    }

    @Test
    fun bargeInStopRegressionDetectedAbove12Point5Ms() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(fullTurn(bargeIn = 10.0))
        assertTrue(profiler.snapshot.value.regressions.none { it.stage == VoicePipelineStage.BARGE_IN_STOP })
        profiler.recordTurn(fullTurn(bargeIn = 13.0))
        val snap = profiler.snapshot.value
        val alert = snap.regressions.single { it.stage == VoicePipelineStage.BARGE_IN_STOP }
        // p95 over [10, 13] = 10 + 0.95*(3) = 12.85 > 12.5.
        assertEquals(12.85, alert.p95Ms, 1e-9)
    }

    @Test
    fun toolExecutionRegressionDetectedAbove25Ms() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(fullTurn(tool = 25.5))
        val snap = profiler.snapshot.value
        assertTrue(snap.regressedStages.contains(VoicePipelineStage.TOOL_EXECUTION))
        assertFalse(snap.hasRegression.not())
    }

    // ------------------------------------------------------------------ reset / reports

    @Test
    fun resetClearsWindowActiveTurnsAndCounters() {
        val profiler = VoiceLatencyProfiler(clockMs = { 1_000L })
        profiler.recordTurn(fullTurn(), cacheHit = true)
        profiler.startTurn(turnId = "active")
        profiler.reset()
        val snap = profiler.snapshot.value
        assertEquals(0, snap.windowTurnCount)
        assertEquals(0L, snap.totalTurnsRecorded)
        assertNull(snap.lastTurn)
        assertTrue(snap.stageStats.isEmpty())
        assertNull(snap.overallStats)
        assertEquals(0.0, snap.cacheHitRate, 0.0)
        assertNull(profiler.finishTurn("active"))
    }

    @Test
    fun exportJsonProducesParseableReportWithTurnAndRollingData() {
        val profiler = VoiceLatencyProfiler(clockMs = { 9_000L })
        profiler.recordTurn(fullTurn(), cacheHit = true, offlineNlu = true, turnId = "json-turn")
        val json = profiler.exportJson()
        val root = Json.parseToJsonElement(json).jsonObject
        assertEquals(1, root["schemaVersion"]!!.jsonPrimitive.int)
        assertEquals(9_000L, root["generatedAtMs"]!!.jsonPrimitive.double.toLong())
        assertEquals("PASS", root["grade"]!!.jsonPrimitive.content)
        assertFalse(root["regressionDetected"]!!.jsonPrimitive.boolean)
        assertEquals(1.0, root["cacheHitRate"]!!.jsonPrimitive.double, 0.0)
        assertEquals(1.0, root["offlineNluRate"]!!.jsonPrimitive.double, 0.0)
        val window = root["window"]!!.jsonObject
        assertEquals(100, window["limit"]!!.jsonPrimitive.int)
        assertEquals(1, window["size"]!!.jsonPrimitive.int)
        assertEquals(1, window["totalTurnsRecorded"]!!.jsonPrimitive.int)
        val latest = root["latestTurn"]!!.jsonObject
        assertEquals("json-turn", latest["turnId"]!!.jsonPrimitive.content)
        assertEquals(410.0, latest["voiceToVoiceTtfaMs"]!!.jsonPrimitive.double, 0.0)
        assertEquals("NEUTTS_TTFA", latest["bottleneckStage"]!!.jsonPrimitive.content)
        val stage = latest["stages"]!!.jsonObject["NEUTTS_TTFA"]!!.jsonObject
        assertEquals(47.0, stage["ms"]!!.jsonPrimitive.double, 0.0)
        assertEquals(60.0, stage["targetMs"]!!.jsonPrimitive.double, 0.0)
        assertEquals("PASS", stage["status"]!!.jsonPrimitive.content)
        val rolling = root["rolling"]!!.jsonObject
        assertEquals(705.0, rolling["overallTargetMs"]!!.jsonPrimitive.double, 0.0)
        assertEquals(410.0, rolling["overall"]!!.jsonObject["p95Ms"]!!.jsonPrimitive.double, 0.0)
        assertEquals(
            47.0,
            rolling["stages"]!!.jsonObject["NEUTTS_TTFA"]!!.jsonObject["p95Ms"]!!.jsonPrimitive.double,
            0.0,
        )
        assertEquals(1, root["recentTurns"]!!.jsonArray.size)
    }

    @Test
    fun exportJsonIncludesRegressionsAndNullLatestTurnWhenEmpty() {
        val empty = VoiceLatencyProfiler(clockMs = { 10L }).exportJson()
        val emptyRoot = Json.parseToJsonElement(empty).jsonObject
        assertEquals("NONE", emptyRoot["grade"]!!.jsonPrimitive.content)
        assertTrue(emptyRoot["latestTurn"] is kotlinx.serialization.json.JsonNull)

        val profiler = VoiceLatencyProfiler(clockMs = { 20L })
        profiler.recordTurn(fullTurn(openAi = 600.0, chunk = 200.0, neuTts = 72.0, audio = 10.0))
        val root = Json.parseToJsonElement(profiler.exportJson()).jsonObject
        assertTrue(root["regressionDetected"]!!.jsonPrimitive.boolean)
        val alerts = root["regressions"]!!.jsonArray
        assertTrue(alerts.any { it.jsonObject["stage"]!!.jsonPrimitive.content == "OPENAI_TTFT" })
        assertTrue(alerts.any { it.jsonObject["isOverall"]!!.jsonPrimitive.boolean })
    }

    @Test
    fun exportMarkdownContainsHeadersWaterfallTableAndAlertSection() {
        val profiler = VoiceLatencyProfiler(clockMs = { 4_200L })
        profiler.recordTurn(fullTurn(), turnId = "md-turn")
        val markdown = profiler.exportMarkdown()
        assertTrue(markdown.contains("# Voice Latency Waterfall Report"))
        assertTrue(markdown.contains("**Rolling window:** 1/100 turns"))
        assertTrue(markdown.contains("**Latest grade:** PASS"))
        assertTrue(markdown.contains("md-turn"))
        VoicePipelineStage.entries.forEach { stage ->
            assertTrue(markdown.contains("| ${stage.name} |"))
        }
        assertTrue(markdown.contains("| **VOICE_TO_VOICE_TTFA** | 705.00"))
        assertTrue(markdown.contains("## Bottleneck Distribution"))
        assertTrue(markdown.contains("- NEUTTS_TTFA: 1 turn(s)"))
        assertTrue(markdown.contains("## SLA Regression Alerts"))
        assertTrue(markdown.contains("- None detected."))
    }

    @Test
    fun exportMarkdownListsRegressionAlertsWithExcess() {
        val profiler = VoiceLatencyProfiler(clockMs = { 4_200L })
        profiler.recordTurn(fullTurn(wake = 40.0))
        val markdown = profiler.exportMarkdown()
        assertTrue(markdown.contains("| WAKE_DETECT | 40.00 | 30.00 | 37.50 |"))
        assertTrue(markdown.contains("+33.3%"))
    }

    @Test
    fun snapshotExtensionReportHelpersMatchProfilerExporters() {
        val profiler = VoiceLatencyProfiler(clockMs = { 333L })
        profiler.recordTurn(fullTurn())
        val snap = profiler.snapshot.value
        assertEquals(profiler.exportJson(snap), snap.toJsonReport())
        assertEquals(profiler.exportMarkdown(snap), snap.toMarkdownReport())
        assertEquals(profiler.exportJson(), profiler.toJsonReport())
        assertEquals(profiler.exportMarkdown(), profiler.toMarkdownReport())
        assertEquals(snap, profiler.currentSnapshot())
    }

    @Test
    fun defaultClockConstructorIsUsableForLiveTurns() {
        val profiler = VoiceLatencyProfiler()
        val id = profiler.startTurn(cacheHit = true)
        profiler.recordStage(id, VoicePipelineStage.AUDIO_TRACK_FIRST_PLAY, 0.5)
        val turn = profiler.finishTurn(id)!!
        assertTrue(turn.cacheHit)
        assertTrue(turn.isSubMillisecondCacheHit)
        assertEquals(1, profiler.snapshot.value.windowTurnCount)
    }

    @Test
    fun nonPositiveWindowSizeIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            VoiceLatencyProfiler(clockMs = { 0L }, windowSize = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceLatencyProfiler(clockMs = { 0L }, windowSize = -5)
        }
    }
}
