package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FightingFrameDataHudTest {

    private val expectedNs = 1_000_000_000L

    private fun sampleMove(
        id: String = "test_move",
        name: String = "Test Move",
        notation: String = "5X",
        startup: Int = 4,
        active: Int = 2,
        recovery: Int = 10,
        onHit: Int = 3,
        onBlock: Int = -2,
        damage: Int = 40,
        cancelType: String = "NONE",
        guardHeight: GuardHeight = GuardHeight.MID,
    ) = MoveFrameData(
        id = id,
        name = name,
        notation = notation,
        startupFrames = startup,
        activeFrames = active,
        recoveryFrames = recovery,
        onHitAdvantage = onHit,
        onBlockAdvantage = onBlock,
        damage = damage,
        cancelType = cancelType,
        guardHeight = guardHeight,
    )

    // ── Models + serialization ──────────────────────────────────────────────

    @Test
    fun serialization_roundTripsMoveFrameData() {
        val move = sampleMove(
            id = "super",
            name = "Super Art",
            notation = "236236P",
            startup = 7,
            active = 3,
            recovery = 30,
            onHit = 6,
            onBlock = -8,
            damage = 180,
            cancelType = "NONE",
            guardHeight = GuardHeight.UNBLOCKABLE,
        )
        val encoded = Json.encodeToString(move)
        val decoded = Json.decodeFromString<MoveFrameData>(encoded)
        assertEquals(move, decoded)
        assertEquals(GuardHeight.UNBLOCKABLE, decoded.guardHeight)
        assertEquals("NONE", decoded.cancelType)
        assertEquals(180, decoded.damage)
        assertEquals(-8, decoded.onBlockAdvantage)
    }

    @Test
    fun serialization_roundTripsGuardHeightEnumValues() {
        val heights = GuardHeight.entries
        assertEquals(5, heights.size)
        assertEquals(
            listOf("HIGH", "MID", "LOW", "OVERHEAD", "UNBLOCKABLE"),
            heights.map { it.name },
        )
        heights.forEach { height ->
            val move = sampleMove(guardHeight = height)
            val decoded = Json.decodeFromString<MoveFrameData>(Json.encodeToString(move))
            assertEquals(height, decoded.guardHeight)
        }
    }

    @Test
    fun moveFrameData_validatesAndComputesDerivedFields() {
        val valid = sampleMove(startup = 4, active = 2, recovery = 8, onHit = 4, onBlock = -2)
        assertTrue(valid.isValid())
        assertEquals(14, valid.totalFrames)
        assertEquals(14 * 1000.0 / 60.0, valid.totalDurationMs, 0.0001)
        assertTrue(valid.isMinusOnBlock)
        assertFalse(valid.isPlusOnBlock)
        assertTrue(valid.isSafeOnBlock)

        val plus = valid.copy(onBlockAdvantage = 5)
        assertTrue(plus.isPlusOnBlock)
        assertFalse(plus.isMinusOnBlock)
        assertTrue(plus.isSafeOnBlock)

        val unsafe = valid.copy(onBlockAdvantage = -4)
        assertFalse(unsafe.isSafeOnBlock)

        assertFalse(valid.copy(id = " ").isValid())
        assertFalse(valid.copy(name = "").isValid())
        assertFalse(valid.copy(startupFrames = 0).isValid())
        assertFalse(valid.copy(activeFrames = 0).isValid())
        assertFalse(valid.copy(recoveryFrames = -1).isValid())
        assertFalse(valid.copy(damage = -5).isValid())
        assertTrue(valid.copy(recoveryFrames = 0, damage = 0).isValid())
    }

    @Test
    fun shotoMoves_coverAllGuardHeightsAndAreValid() {
        val moves = ShotoArchetypeMoves.moves
        assertEquals(14, moves.size)
        assertEquals(moves, ShotoArchetypeMoves.toList())
        assertTrue(moves.all { it.isValid() })
        assertEquals(moves.size, moves.map { it.id }.toSet().size)
        assertEquals(GuardHeight.entries.toSet(), moves.map { it.guardHeight }.toSet())
        assertTrue(moves.any { it.notation == "5LP" && it.startupFrames == 4 })
        assertTrue(moves.any { it.notation == "2MK" && it.guardHeight == GuardHeight.LOW })
        assertTrue(moves.any { it.notation == "6MK" && it.guardHeight == GuardHeight.OVERHEAD })
        assertTrue(moves.any { it.guardHeight == GuardHeight.UNBLOCKABLE })
        assertTrue(moves.any { it.cancelType.contains("SUPER") })
    }

    @Test
    fun shotoMoves_lookupHelpers() {
        assertEquals("Shoryuken", ShotoArchetypeMoves.find("shoryuken")?.name)
        assertNull(ShotoArchetypeMoves.find("does_not_exist"))
        assertEquals(14, ShotoArchetypeMoves.byId.size)
        assertEquals("5LP", ShotoArchetypeMoves.byId.getValue("5lp").notation)
        assertEquals("5LP", ShotoArchetypeMoves.first().notation)
    }

    // ── Frame timing ────────────────────────────────────────────────────────

    @Test
    fun frameTiming_maps60FpsTicksTo120HzSubframes() {
        assertEquals(60, FrameTiming.GAME_FPS)
        assertEquals(120, FrameTiming.DISPLAY_HZ)
        assertEquals(2, FrameTiming.SUBFRAMES_PER_FRAME)
        assertEquals(16.666666, FrameTiming.FRAME_MS_60, 0.0001)
        assertEquals(8.333333, FrameTiming.SUBFRAME_MS_120, 0.0001)
        assertEquals(16.666666, FrameTiming.ticksToMs(1), 0.0001)
        assertEquals(100.0, FrameTiming.ticksToMs(6), 0.0001)
        assertEquals(16.666666, FrameTiming.ticksToMs(1.0), 0.0001)
        assertEquals(8.333333, FrameTiming.subframesToMs(1), 0.0001)
        assertEquals(16.666666, FrameTiming.subframesToMs(2), 0.0001)
        assertEquals(2, FrameTiming.ticksToSubframes(1))
        assertEquals(24, FrameTiming.ticksToSubframes(12))
        assertEquals(0, FrameTiming.subframesToTicks(1))
        assertEquals(1, FrameTiming.subframesToTicks(2))
        assertEquals(6, FrameTiming.subframesToTicks(12))
        assertEquals(14, FrameTiming.ticksToSubframeIndex(7))
    }

    @Test
    fun frameTiming_nsConversions() {
        assertEquals(1.0, FrameTiming.nsToTicks(1_000_000_000L / 60L), 0.001)
        assertEquals(2.0, FrameTiming.nsToSubframes(1_000_000_000L / 60L), 0.001)
        assertEquals(16.666666, FrameTiming.FRAME_NS_60 / 1_000_000.0, 0.0001)
        assertEquals(8.333333, FrameTiming.SUBFRAME_NS_120 / 1_000_000.0, 0.0001)
        assertEquals(2.0 * FrameTiming.SUBFRAME_NS_120, FrameTiming.FRAME_NS_60, 0.001)
    }

    // ── Frame-bar strip generator ───────────────────────────────────────────

    @Test
    fun frameBarGenerator_buildsStartupActiveRecoveryCells() {
        val move = sampleMove(startup = 4, active = 2, recovery = 8, onBlock = 0)
        val strip = FrameBarGenerator.generate(move)
        assertEquals(move.id, strip.moveId)
        assertEquals(14, strip.totalFrames60)
        assertEquals(14, strip.cells60.size)
        assertEquals(0, strip.advantageFrames)
        assertNull(strip.advantageKind)
        assertEquals(
            List(4) { FrameCellKind.STARTUP } +
                List(2) { FrameCellKind.ACTIVE } +
                List(8) { FrameCellKind.RECOVERY },
            strip.cells60.map { it.kind },
        )
        assertTrue(strip.cells60.all { it.rateHz == 60 })
        assertEquals(0.0, strip.cells60.first().startMs, 0.0001)
        assertEquals(14 * 1000.0 / 60.0, strip.cells60.last().endMs, 0.0001)
        assertEquals(strip.cells60.last().endMs, strip.totalDurationMs, 0.0001)
        for (i in strip.cells60.indices) {
            val cell = strip.cells60[i]
            assertEquals(i, cell.tick60)
            assertEquals(i * 2, cell.subframe120)
            assertEquals(i * 1000.0 / 60.0, cell.startMs, 0.0001)
            assertEquals((i + 1) * 1000.0 / 60.0, cell.endMs, 0.0001)
        }
    }

    @Test
    fun frameBarGenerator_splitsEveryTickIntoTwo120HzSubframes() {
        val move = sampleMove(startup = 4, active = 2, recovery = 8, onBlock = 0)
        val strip = FrameBarGenerator.generate(move)
        assertEquals(28, strip.totalSubframes120)
        assertEquals(28, strip.cells120.size)
        assertTrue(strip.cells120.all { it.rateHz == 120 })
        for (tick in strip.cells60.indices) {
            val first = strip.cells120[tick * 2]
            val second = strip.cells120[tick * 2 + 1]
            assertEquals(tick, first.tick60)
            assertEquals(tick, second.tick60)
            assertEquals(tick * 2, first.subframe120)
            assertEquals(tick * 2 + 1, second.subframe120)
            assertEquals(strip.cells60[tick].kind, first.kind)
            assertEquals(strip.cells60[tick].kind, second.kind)
            assertEquals(1000.0 / 120.0, first.durationMs, 0.0001)
            assertEquals(1000.0 / 120.0, second.durationMs, 0.0001)
            assertEquals(first.endMs, second.startMs, 0.0001)
        }
        assertEquals(1000.0 / 120.0, strip.cells120[0].endMs, 0.0001)
        assertEquals(1000.0 / 60.0, strip.cells120[2].startMs, 0.0001)
        assertEquals(28 * 1000.0 / 120.0, strip.totalDurationMs, 0.0001)
    }

    @Test
    fun frameBarGenerator_emitsPlusAdvantageFromHit() {
        val move = sampleMove(startup = 4, active = 2, recovery = 8, onHit = 4, onBlock = 0)
        val strip = FrameBarGenerator.generate(move, useBlockAdvantage = false)
        assertEquals(4, strip.advantageFrames)
        assertEquals(FrameCellKind.ADVANTAGE_PLUS, strip.advantageKind)
        assertEquals(18, strip.totalFrames60)
        assertEquals(18, strip.cells60.size)
        assertEquals(36, strip.cells120.size)
        assertEquals(List(4) { FrameCellKind.ADVANTAGE_PLUS }, strip.cells60.takeLast(4).map { it.kind })
        assertEquals(FrameCellKind.RECOVERY, strip.cells60[13].kind)
        assertEquals(FrameCellKind.ADVANTAGE_PLUS, strip.cells60[14].kind)
    }

    @Test
    fun frameBarGenerator_emitsMinusAdvantageFromBlock() {
        val move = ShotoArchetypeMoves.find("shoryuken")!!
        val strip = FrameBarGenerator.generate(move)
        assertEquals(-22, strip.advantageFrames)
        assertEquals(FrameCellKind.ADVANTAGE_MINUS, strip.advantageKind)
        assertEquals(62, strip.totalFrames60)
        assertEquals(62, strip.cells60.size)
        assertEquals(124, strip.cells120.size)
        assertEquals(List(22) { FrameCellKind.ADVANTAGE_MINUS }, strip.cells60.takeLast(22).map { it.kind })
        assertEquals(FrameCellKind.RECOVERY, strip.cells60[39].kind)
        assertEquals(FrameCellKind.ADVANTAGE_MINUS, strip.cells60[40].kind)
    }

    @Test
    fun frameBarGenerator_zeroAdvantageEmitsNoTail() {
        val move = sampleMove(startup = 4, active = 2, recovery = 8, onHit = 0, onBlock = 0)
        val strip = FrameBarGenerator.generate(move)
        assertEquals(0, strip.advantageFrames)
        assertNull(strip.advantageKind)
        assertEquals(14, strip.totalFrames60)
        assertTrue(strip.cells60.none { it.kind == FrameCellKind.ADVANTAGE_PLUS || it.kind == FrameCellKind.ADVANTAGE_MINUS })
        assertEquals(28, strip.cells120.size)
    }

    @Test
    fun frameBarGenerator_advantageSourceSelectsHitVsBlock() {
        val move = sampleMove(startup = 4, active = 2, recovery = 8, onHit = 5, onBlock = -3)
        val blockStrip = FrameBarGenerator.generate(move)
        val hitStrip = FrameBarGenerator.generate(move, useBlockAdvantage = false)
        assertEquals(-3, blockStrip.advantageFrames)
        assertEquals(FrameCellKind.ADVANTAGE_MINUS, blockStrip.advantageKind)
        assertEquals(17, blockStrip.totalFrames60)
        assertEquals(5, hitStrip.advantageFrames)
        assertEquals(FrameCellKind.ADVANTAGE_PLUS, hitStrip.advantageKind)
        assertEquals(19, hitStrip.totalFrames60)
    }

    @Test
    fun frameBarGenerator_cellLookupByMsSubframeAndTick() {
        val move = sampleMove(startup = 4, active = 2, recovery = 8, onBlock = 0)
        val strip = FrameBarGenerator.generate(move)
        assertEquals(FrameCellKind.STARTUP, strip.cellAtMs(0.0)?.kind)
        assertEquals(0, strip.cellAtMs(0.0)!!.subframe120)
        assertEquals(0, strip.cellAtMs(8.0)!!.subframe120)
        assertEquals(1, strip.cellAtMs(8.34)!!.subframe120)
        assertEquals(1, strip.cellAtMs(10.0)!!.subframe120)
        assertEquals(8, strip.cellAtMs(4 * 1000.0 / 60.0 + 0.1)!!.subframe120)
        assertEquals(FrameCellKind.ACTIVE, strip.cellAtMs(4 * 1000.0 / 60.0 + 0.1)?.kind)
        assertNull(strip.cellAtMs(-0.1))
        assertNull(strip.cellAtMs(strip.totalDurationMs))
        assertNull(strip.cellAtMs(strip.totalDurationMs + 5.0))
        assertEquals(FrameCellKind.RECOVERY, strip.cellAtSubframe(27)?.kind)
        assertEquals(13, strip.cellAtSubframe(27)!!.tick60)
        assertNull(strip.cellAtSubframe(28))
        assertNull(strip.cellAtSubframe(-1))
        assertEquals(FrameCellKind.ACTIVE, strip.cellAtTick(4)?.kind)
        assertEquals(FrameCellKind.RECOVERY, strip.cellAtTick(13)?.kind)
        assertNull(strip.cellAtTick(14))
        assertNull(strip.cellAtTick(-1))
        assertFalse(strip.isEmpty)
    }

    @Test
    fun frameBarGenerator_allFiveCellKindsHaveDistinctColors() {
        val kinds = FrameCellKind.entries
        assertEquals(5, kinds.size)
        assertEquals(
            listOf(
                FrameCellKind.STARTUP,
                FrameCellKind.ACTIVE,
                FrameCellKind.RECOVERY,
                FrameCellKind.ADVANTAGE_PLUS,
                FrameCellKind.ADVANTAGE_MINUS,
            ),
            kinds.toList(),
        )
        assertEquals(5, kinds.map { it.colorArgb }.toSet().size)
        assertTrue(kinds.all { (it.colorArgb and 0xFF000000L) == 0xFF000000L })
        assertTrue(kinds.all { it.label.isNotBlank() })
    }

    // ── Punish solver ───────────────────────────────────────────────────────

    @Test
    fun punishSolver_ranksGuaranteedPunishesByDamage() {
        val options = PunishSolver.findPunishes(-7, ShotoArchetypeMoves)
        assertEquals(
            listOf("shinku_hadoken", "shoryuken", "5mp", "2mk", "2lp", "5lp"),
            options.map { it.moveId },
        )
        assertEquals(listOf(180, 110, 60, 60, 30, 30), options.map { it.damage })
        assertTrue(options.all { it.isGuaranteed })
        assertTrue(options.all { it.startupFrames <= 7 })
        assertEquals(7, options.first().punishWindowFrames)
        assertEquals(0, options.first().spareFrames)
        assertEquals(3, options[1].spareFrames)
        assertEquals(-7, options.first().blockedAdvantage)
    }

    @Test
    fun punishSolver_boundaryStartupEqualsWindowIsGuaranteed() {
        val moves = listOf(
            sampleMove(id = "exact", startup = 7, damage = 50),
            sampleMove(id = "too_slow", startup = 8, damage = 99),
            sampleMove(id = "faster", startup = 6, damage = 40),
        )
        val options = PunishSolver.findPunishes(-7, moves)
        assertEquals(listOf("exact", "faster"), options.map { it.moveId })
        assertEquals(0, options.first().spareFrames)
        assertEquals(1, options[1].spareFrames)
    }

    @Test
    fun punishSolver_noPunishWhenAdvantageIsZeroOrPositive() {
        assertTrue(PunishSolver.findPunishes(0, ShotoArchetypeMoves).isEmpty())
        assertTrue(PunishSolver.findPunishes(5, ShotoArchetypeMoves).isEmpty())
        assertTrue(PunishSolver.findPunishes(-0, ShotoArchetypeMoves).isEmpty())
        assertNull(PunishSolver.bestPunish(3, ShotoArchetypeMoves))
    }

    @Test
    fun punishSolver_overloadTakingBlockedMove() {
        val blocked = ShotoArchetypeMoves.find("tatsu")!!
        assertEquals(-7, blocked.onBlockAdvantage)
        val fromMove = PunishSolver.findPunishes(blocked, ShotoArchetypeMoves)
        val fromValue = PunishSolver.findPunishes(-7, ShotoArchetypeMoves)
        assertEquals(fromValue, fromMove)

        val blocked2hp = ShotoArchetypeMoves.find("2hp")!!
        val options = PunishSolver.findPunishes(blocked2hp, ShotoArchetypeMoves)
        assertEquals(-9, options.first().blockedAdvantage)
        assertTrue(options.any { it.moveId == "2hp" })
        assertTrue(options.any { it.moveId == "5hp" })
        assertTrue(options.any { it.moveId == "2hk" })
        assertTrue(options.none { it.moveId == "hadoken" })
    }

    @Test
    fun punishSolver_bestPunishAndEmptyMoves() {
        val best = PunishSolver.bestPunish(-7, ShotoArchetypeMoves)
        assertNotNull(best)
        assertEquals("shinku_hadoken", best!!.moveId)
        assertEquals(180, best.damage)
        assertEquals("236236P", best.move.notation)

        assertTrue(PunishSolver.findPunishes(-7, emptyList()).isEmpty())
        assertNull(PunishSolver.bestPunish(-7, emptyList()))
    }

    @Test
    fun punishSolver_tieBreaksByStartupThenId() {
        val moves = listOf(
            sampleMove(id = "b", startup = 6, damage = 50),
            sampleMove(id = "a", startup = 6, damage = 50),
            sampleMove(id = "c", startup = 4, damage = 50),
            sampleMove(id = "d", startup = 5, damage = 60),
        )
        val options = PunishSolver.findPunishes(-10, moves)
        assertEquals(listOf("d", "c", "a", "b"), options.map { it.moveId })
        assertEquals(listOf(60, 50, 50, 50), options.map { it.damage })
    }

    // ── Frame-trap classification ───────────────────────────────────────────

    @Test
    fun frameTrap_zeroOrNegativeGapIsTrueBlockstring() {
        val zero = FrameTrapCalculator.classify(0)
        assertEquals(ChainClassification.TRUE_BLOCKSTRING, zero.classification)
        assertTrue(zero.isTrueBlockstring)
        assertFalse(zero.isFrameTrap)
        assertFalse(zero.canBeInterruptedByJab)
        assertEquals(0, zero.gapFrames)

        val negative = FrameTrapCalculator.classify(-2)
        assertEquals(ChainClassification.TRUE_BLOCKSTRING, negative.classification)
        assertEquals(0, negative.gapFrames)
    }

    @Test
    fun frameTrap_gapsOneToThreeAreFrameTraps() {
        for (gap in 1..3) {
            val result = FrameTrapCalculator.classify(gap)
            assertEquals("gap=$gap", ChainClassification.FRAME_TRAP, result.classification)
            assertTrue(result.isFrameTrap)
            assertFalse(result.isTrueBlockstring)
            assertFalse(result.canBeInterruptedByJab)
            assertEquals(gap, result.gapFrames)
            assertEquals(4, result.opponentJabStartupFrames)
        }
    }

    @Test
    fun frameTrap_gapFourIsInterruptibleByJab() {
        val result = FrameTrapCalculator.classify(4)
        assertEquals(ChainClassification.INTERRUPTIBLE, result.classification)
        assertTrue(result.canBeInterruptedByJab)
        assertFalse(result.isFrameTrap)
        assertTrue(result.summary.contains("4f gap"))
        assertTrue(result.summary.contains("4f jab"))

        val large = FrameTrapCalculator.classify(9)
        assertEquals(ChainClassification.INTERRUPTIBLE, large.classification)
    }

    @Test
    fun frameTrap_customJabStartupChangesThreshold() {
        val gapFourVsFiveJab = FrameTrapCalculator.classify(4, opponentJabStartupFrames = 5)
        assertEquals(ChainClassification.FRAME_TRAP, gapFourVsFiveJab.classification)
        assertEquals(5, gapFourVsFiveJab.opponentJabStartupFrames)
        assertTrue(gapFourVsFiveJab.summary.contains("5f jab"))

        val gapFiveVsFiveJab = FrameTrapCalculator.classify(5, opponentJabStartupFrames = 5)
        assertEquals(ChainClassification.INTERRUPTIBLE, gapFiveVsFiveJab.classification)

        // Invalid jab startup is clamped to at least 1f.
        val clamped = FrameTrapCalculator.classify(1, opponentJabStartupFrames = 0)
        assertEquals(1, clamped.opponentJabStartupFrames)
        assertEquals(ChainClassification.INTERRUPTIBLE, clamped.classification)
    }

    @Test
    fun frameTrap_moveOverloadAttachesNamesAndSummary() {
        val first = ShotoArchetypeMoves.find("5mp")!!
        val second = ShotoArchetypeMoves.find("2mk")!!
        val trap = FrameTrapCalculator.classify(first, second, 2)
        assertEquals(ChainClassification.FRAME_TRAP, trap.classification)
        assertEquals("5MP", trap.firstMoveName)
        assertEquals("2MK", trap.secondMoveName)
        assertTrue(trap.summary.contains("5MP → 2MK"))
        assertTrue(trap.summary.contains("2f gap"))

        val string = FrameTrapCalculator.classify(first, second, 0)
        assertEquals("True Blockstring", string.classification.label)
        assertTrue(string.summary.contains("0f gap"))

        val interruptible = FrameTrapCalculator.classify(first, second, 5)
        assertEquals(ChainClassification.INTERRUPTIBLE, interruptible.classification)
        assertTrue(interruptible.summary.contains("5f gap"))
    }

    @Test
    fun frameTrap_engineUpdatesLastFrameTrap() {
        val engine = FightingFrameDataEngine()
        assertNull(engine.current.lastFrameTrap)

        val result = engine.evaluateFrameTrap("5mp", "2mk", 1)
        assertNotNull(result)
        assertEquals(ChainClassification.FRAME_TRAP, result!!.classification)
        assertEquals("5MP", result.firstMoveName)
        assertEquals("2MK", result.secondMoveName)
        assertEquals(result, engine.current.lastFrameTrap)

        val gapResult = engine.classifyGap(4)
        assertEquals(ChainClassification.INTERRUPTIBLE, gapResult.classification)
        assertEquals(gapResult, engine.state.value.lastFrameTrap)

        val trueString = engine.evaluateFrameTrap("5lp", "2lp", -1)
        assertEquals(ChainClassification.TRUE_BLOCKSTRING, trueString!!.classification)
        assertEquals(0, trueString.gapFrames)
    }

    @Test
    fun frameTrap_engineMissingMoveReturnsNull() {
        val engine = FightingFrameDataEngine()
        assertNull(engine.evaluateFrameTrap("missing", "2mk", 2))
        assertNull(engine.evaluateFrameTrap("5mp", "missing", 2))
        assertNull(engine.current.lastFrameTrap)
    }

    // ── Combo link timing trainer ───────────────────────────────────────────

    @Test
    fun linkTrainer_perfectWithinHalfFrame() {
        val trainer = ComboLinkTrainer()
        val exact = trainer.gradeLink(expectedNs, expectedNs, label = "5MP > 2MK", sequenceIndex = 7)
        assertEquals(LinkGrade.PERFECT_1F, exact.grade)
        assertEquals(0.0, exact.errorMs, 0.0001)
        assertEquals(0.0, exact.errorFrames, 0.0001)
        assertEquals(0L, exact.errorNs)
        assertEquals("5MP > 2MK", exact.label)
        assertEquals(7, exact.sequenceIndex)
        assertTrue(exact.isPerfect)
        assertTrue(exact.isSuccess)
        assertEquals(expectedNs, exact.expectedTimeNs)
        assertEquals(expectedNs, exact.actualTimeNs)

        val near = trainer.gradeLink(expectedNs, expectedNs + 5_000_000L)
        assertEquals(LinkGrade.PERFECT_1F, near.grade)
        assertEquals(5.0, near.errorMs, 0.0001)
        assertEquals(0.3, near.errorFrames, 0.0001)
        assertEquals(5_000_000L, near.errorNs)

        val earlyNear = trainer.gradeLink(expectedNs, expectedNs - 5_000_000L)
        assertEquals(LinkGrade.PERFECT_1F, earlyNear.grade)
        assertEquals(-5.0, earlyNear.errorMs, 0.0001)
        assertEquals(-0.3, earlyNear.errorFrames, 0.0001)
    }

    @Test
    fun linkTrainer_earlyAndLateSignedErrors() {
        val trainer = ComboLinkTrainer()
        val early = trainer.gradeLink(expectedNs, expectedNs - 40_000_000L)
        assertEquals(LinkGrade.EARLY, early.grade)
        assertEquals(-40.0, early.errorMs, 0.0001)
        assertEquals(-2.4, early.errorFrames, 0.0001)
        assertEquals(-40_000_000L, early.errorNs)
        assertTrue(early.isSuccess)
        assertFalse(early.isPerfect)

        val late = trainer.gradeLink(expectedNs, expectedNs + 40_000_000L)
        assertEquals(LinkGrade.LATE, late.grade)
        assertEquals(40.0, late.errorMs, 0.0001)
        assertEquals(2.4, late.errorFrames, 0.0001)
        assertEquals(40_000_000L, late.errorNs)
        assertTrue(late.isSuccess)
    }

    @Test
    fun linkTrainer_droppedWhenMissingOrOutsideWindow() {
        val trainer = ComboLinkTrainer()
        val missing = trainer.gradeLink(expectedNs, null, label = "missed")
        assertEquals(LinkGrade.DROPPED, missing.grade)
        assertNull(missing.actualTimeNs)
        assertEquals(0L, missing.errorNs)
        assertEquals(0.0, missing.errorMs, 0.0001)
        assertEquals(0.0, missing.errorFrames, 0.0001)
        assertFalse(missing.isSuccess)
        assertFalse(missing.isPerfect)

        val tooEarly = trainer.gradeLink(expectedNs, expectedNs - 60_000_000L)
        assertEquals(LinkGrade.DROPPED, tooEarly.grade)
        assertEquals(-3.6, tooEarly.errorFrames, 0.0001)

        val tooLate = trainer.gradeLink(expectedNs, expectedNs + 60_000_000L)
        assertEquals(LinkGrade.DROPPED, tooLate.grade)
        assertEquals(3.6, tooLate.errorFrames, 0.0001)
    }

    @Test
    fun linkTrainer_boundaryTolerances() {
        val trainer = ComboLinkTrainer()
        val halfFrame = (FrameTiming.FRAME_NS_60 / 2.0).toLong()
        assertEquals(LinkGrade.PERFECT_1F, trainer.gradeLink(expectedNs, expectedNs + halfFrame).grade)

        val threeFrames = (3.0 * FrameTiming.FRAME_NS_60).toLong()
        assertEquals(LinkGrade.EARLY, trainer.gradeLink(expectedNs, expectedNs - threeFrames).grade)
        assertEquals(LinkGrade.LATE, trainer.gradeLink(expectedNs, expectedNs + threeFrames).grade)
        assertEquals(LinkGrade.DROPPED, trainer.gradeLink(expectedNs, expectedNs - threeFrames - 500_000L).grade)
        assertEquals(LinkGrade.DROPPED, trainer.gradeLink(expectedNs, expectedNs + threeFrames + 500_000L).grade)
    }

    @Test
    fun linkTrainer_recordIncrementsSequence() {
        val trainer = ComboLinkTrainer()
        val first = trainer.record(expectedNs, expectedNs, "a")
        val second = trainer.record(expectedNs, expectedNs + 40_000_000L, "b")
        val third = trainer.record(expectedNs, null, "c")
        assertEquals(1, first.sequenceIndex)
        assertEquals(2, second.sequenceIndex)
        assertEquals(3, third.sequenceIndex)
        assertEquals(3, trainer.attempts.size)
        assertEquals(listOf(LinkGrade.PERFECT_1F, LinkGrade.LATE, LinkGrade.DROPPED), trainer.attempts.map { it.grade })
        assertEquals(listOf("a", "b", "c"), trainer.attempts.map { it.label })
    }

    @Test
    fun linkTrainer_armPressGradesAndDisarms() {
        val trainer = ComboLinkTrainer()
        assertFalse(trainer.isArmed)
        trainer.arm(expectedNs, "5HP > Shoryuken")
        assertTrue(trainer.isArmed)
        assertEquals(expectedNs, trainer.armedExpectedNs)
        assertEquals("5HP > Shoryuken", trainer.armedLabel)

        val attempt = trainer.press(expectedNs + 2_000_000L)
        assertNotNull(attempt)
        assertEquals(LinkGrade.PERFECT_1F, attempt!!.grade)
        assertEquals("5HP > Shoryuken", attempt.label)
        assertEquals(1, attempt.sequenceIndex)
        assertEquals(1, trainer.attempts.size)
        assertFalse(trainer.isArmed)
        assertNull(trainer.armedExpectedNs)
        assertEquals("", trainer.armedLabel)
    }

    @Test
    fun linkTrainer_pressWithoutArmReturnsNull() {
        val trainer = ComboLinkTrainer()
        assertNull(trainer.press(expectedNs))
        assertTrue(trainer.attempts.isEmpty())
        trainer.arm(expectedNs)
        trainer.disarm()
        assertNull(trainer.press(expectedNs))
        assertTrue(trainer.attempts.isEmpty())
    }

    @Test
    fun linkTrainer_recordDropMarksDropped() {
        val trainer = ComboLinkTrainer()
        assertNull(trainer.recordDrop())
        trainer.arm(expectedNs, "dropped link")
        val dropped = trainer.recordDrop()
        assertNotNull(dropped)
        assertEquals(LinkGrade.DROPPED, dropped!!.grade)
        assertNull(dropped.actualTimeNs)
        assertEquals("dropped link", dropped.label)
        assertEquals(1, dropped.sequenceIndex)
        assertFalse(trainer.isArmed)
        assertNull(trainer.recordDrop())
        assertEquals(1, trainer.attempts.size)
    }

    @Test
    fun linkTrainer_rollingSuccessAndPerfectRates() {
        val trainer = ComboLinkTrainer(rollingWindowSize = 4)
        assertEquals(0.0, trainer.successRatePercent(), 0.0001)
        assertEquals(0.0, trainer.perfectRatePercent(), 0.0001)
        assertEquals(0.0, trainer.averageErrorMs(), 0.0001)

        trainer.record(expectedNs, expectedNs + 2_000_000L)
        trainer.record(expectedNs, expectedNs - 40_000_000L)
        trainer.record(expectedNs, expectedNs + 40_000_000L)
        trainer.record(expectedNs, null)

        assertEquals(75.0, trainer.successRatePercent(), 0.0001)
        assertEquals(25.0, trainer.perfectRatePercent(), 0.0001)
        assertEquals(50.0, trainer.successRatePercent(window = 2), 0.0001)
        assertEquals(0.0, trainer.successRatePercent(window = 1), 0.0001)
        assertEquals(0.0, trainer.perfectRatePercent(window = 1), 0.0001)
    }

    @Test
    fun linkTrainer_rollingWindowDropsOldAttempts() {
        val trainer = ComboLinkTrainer(rollingWindowSize = 4)
        trainer.record(expectedNs, expectedNs)
        trainer.record(expectedNs, expectedNs - 40_000_000L)
        trainer.record(expectedNs, expectedNs + 40_000_000L)
        trainer.record(expectedNs, null)

        // Fifth attempt pushes the first PERFECT out of the 4-attempt window.
        trainer.record(expectedNs, expectedNs + 2_000_000L)
        assertEquals(75.0, trainer.successRatePercent(), 0.0001)
        assertEquals(25.0, trainer.perfectRatePercent(), 0.0001)

        // Sixth attempt pushes the EARLY out: window = LATE, DROPPED, PERFECT, PERFECT.
        trainer.record(expectedNs, expectedNs + 2_000_000L)
        assertEquals(75.0, trainer.successRatePercent(), 0.0001)
        assertEquals(50.0, trainer.perfectRatePercent(), 0.0001)
        assertEquals(6, trainer.attempts.size)
    }

    @Test
    fun linkTrainer_averageErrorMsIgnoresDropped() {
        val trainer = ComboLinkTrainer(rollingWindowSize = 10)
        trainer.record(expectedNs, expectedNs + 5_000_000L)
        trainer.record(expectedNs, expectedNs - 40_000_000L)
        trainer.record(expectedNs, expectedNs + 40_000_000L)
        trainer.record(expectedNs, null)
        assertEquals(5.0 / 3.0, trainer.averageErrorMs(), 0.0001)

        trainer.record(expectedNs, expectedNs + 60_000_000L)
        assertEquals(5.0 / 3.0, trainer.averageErrorMs(), 0.0001)
        assertEquals(0.0, trainer.averageErrorMs(window = 1), 0.0001)
    }

    @Test
    fun linkTrainer_resetClearsHistoryAndArm() {
        val trainer = ComboLinkTrainer()
        trainer.record(expectedNs, expectedNs)
        trainer.record(expectedNs, expectedNs - 40_000_000L)
        trainer.arm(expectedNs, "armed")
        trainer.reset()
        assertTrue(trainer.attempts.isEmpty())
        assertFalse(trainer.isArmed)
        assertNull(trainer.armedExpectedNs)
        assertEquals("", trainer.armedLabel)
        assertEquals(0.0, trainer.successRatePercent(), 0.0001)
        assertEquals(0.0, trainer.perfectRatePercent(), 0.0001)
        assertEquals(0.0, trainer.averageErrorMs(), 0.0001)
        // Sequence numbering restarts after reset.
        val next = trainer.record(expectedNs, expectedNs)
        assertEquals(1, next.sequenceIndex)
    }

    // ── Engine ──────────────────────────────────────────────────────────────

    @Test
    fun engine_initialStateExposesDefaults() {
        val engine = FightingFrameDataEngine()
        val flow: StateFlow<FrameDataHudState> = engine.state
        val state = flow.value
        assertEquals(state, engine.current)
        assertTrue(state.enabled)
        assertEquals(ShotoArchetypeMoves.moves, state.moves)
        assertEquals("5lp", state.selectedMove?.id)
        assertEquals("5lp", state.frameBar?.moveId)
        assertEquals(-7, state.blockedAdvantage)
        assertEquals(
            listOf("shinku_hadoken", "shoryuken", "5mp", "2mk", "2lp", "5lp"),
            state.punishOptions.map { it.moveId },
        )
        assertEquals("shinku_hadoken", state.bestPunish?.moveId)
        assertTrue(state.hasPunish)
        assertNull(state.lastFrameTrap)
        assertNull(state.lastAttempt)
        assertTrue(state.recentAttempts.isEmpty())
        assertEquals(0.0, state.rollingSuccessRatePercent, 0.0001)
        assertEquals(0.0, state.rollingPerfectRatePercent, 0.0001)
        assertNull(state.armedExpectedNs)
        assertEquals("", state.armedLabel)
        assertFalse(state.customMovelistLoaded)
        assertTrue(state.statusMessage.contains("Shoto"))
    }

    @Test
    fun engine_selectMoveUpdatesFrameBar() {
        val engine = FightingFrameDataEngine()
        val selected = engine.selectMove("shoryuken")
        assertEquals("shoryuken", selected.selectedMove?.id)
        assertEquals("shoryuken", selected.frameBar?.moveId)
        assertEquals(FrameCellKind.ADVANTAGE_MINUS, selected.frameBar?.advantageKind)
        assertEquals(62, selected.frameBar?.totalFrames60)
        assertTrue(selected.statusMessage.contains("623P"))
        assertEquals(selected, engine.state.value)

        val shinku = engine.selectMove("shinku_hadoken")
        assertEquals(48, shinku.frameBar?.totalFrames60)
        assertEquals(FrameCellKind.ADVANTAGE_MINUS, shinku.frameBar?.advantageKind)
    }

    @Test
    fun engine_selectUnknownMoveKeepsSelection() {
        val engine = FightingFrameDataEngine()
        val state = engine.selectMove("not_a_move")
        assertEquals("5lp", state.selectedMove?.id)
        assertEquals("5lp", state.frameBar?.moveId)
        assertTrue(state.statusMessage.contains("Move not found"))
    }

    @Test
    fun engine_setBlockedAdvantageRecomputesPunishes() {
        val engine = FightingFrameDataEngine()
        val minusNine = engine.setBlockedAdvantage(-9)
        assertEquals(-9, minusNine.blockedAdvantage)
        assertEquals("shinku_hadoken", minusNine.bestPunish?.moveId)
        assertTrue(minusNine.punishOptions.any { it.moveId == "2hp" })
        assertTrue(minusNine.punishOptions.any { it.moveId == "5hp" })
        assertTrue(minusNine.punishOptions.any { it.moveId == "2hk" })
        assertTrue(minusNine.punishOptions.any { it.moveId == "tatsu" })
        assertTrue(minusNine.punishOptions.none { it.moveId == "hadoken" })
        assertTrue(minusNine.statusMessage.contains("9f"))

        val plus = engine.setBlockedAdvantage(2)
        assertTrue(plus.punishOptions.isEmpty())
        assertNull(plus.bestPunish)
        assertFalse(plus.hasPunish)
        assertTrue(plus.statusMessage.contains("0f"))
    }

    @Test
    fun engine_evaluateBlockedMoveUsesMoveData() {
        val engine = FightingFrameDataEngine()
        val state = engine.evaluateBlockedMove("shoryuken")
        assertEquals(-22, state.blockedAdvantage)
        assertEquals(ShotoArchetypeMoves.size, state.punishOptions.size)
        assertTrue(state.punishOptions.any { it.moveId == "6mk" })
        assertTrue(state.statusMessage.contains("-22"))

        val missing = engine.evaluateBlockedMove("missing")
        assertEquals(-22, missing.blockedAdvantage)
        assertTrue(missing.statusMessage.contains("Move not found"))
    }

    @Test
    fun engine_generateFrameBarSupportsHitAdvantage() {
        val engine = FightingFrameDataEngine()
        val hitBar = engine.generateFrameBar("5lp", useBlockAdvantage = false)
        assertNotNull(hitBar)
        assertEquals(FrameCellKind.ADVANTAGE_PLUS, hitBar!!.advantageKind)
        assertEquals(4, hitBar.advantageFrames)
        assertEquals(18, hitBar.totalFrames60)

        val blockBar = engine.generateFrameBar("5lp")
        assertNotNull(blockBar)
        assertNull(blockBar!!.advantageKind)
        assertEquals(14, blockBar.totalFrames60)
        assertNull(engine.generateFrameBar("missing"))
    }

    @Test
    fun engine_hudVisibilityToggles() {
        val engine = FightingFrameDataEngine()
        assertTrue(engine.current.enabled)
        assertFalse(engine.setHudVisible(false).enabled)
        assertTrue(engine.toggleHud().enabled)
        assertFalse(engine.toggleHud().enabled)
        assertFalse(engine.state.value.enabled)
    }

    @Test
    fun engine_armLinkFromNowUsesClockAndGradesPress() {
        val now = 2_000_000_000L
        val engine = FightingFrameDataEngine(clockNs = { now })
        val expected = now + (6 * FrameTiming.FRAME_NS_60).toLong()
        val armed = engine.armLinkFromNow(delayFrames = 6, label = "5MP > 2MK")
        assertEquals(expected, armed.armedExpectedNs)
        assertEquals("5MP > 2MK", armed.armedLabel)
        assertTrue(engine.trainer.isArmed)

        val attempt = engine.recordPress(expected + 4_000_000L)
        assertNotNull(attempt)
        assertEquals(LinkGrade.PERFECT_1F, attempt!!.grade)
        assertEquals("5MP > 2MK", attempt.label)
        assertEquals(100.0, engine.current.rollingSuccessRatePercent, 0.0001)
        assertEquals(100.0, engine.current.rollingPerfectRatePercent, 0.0001)
        assertNull(engine.current.armedExpectedNs)
        assertEquals("", engine.current.armedLabel)

        // Unarmed press is ignored.
        assertNull(engine.recordPress(expected))
        assertEquals(1, engine.current.recentAttempts.size)
    }

    @Test
    fun engine_recordLinkAttemptUpdatesRollingState() {
        val engine = FightingFrameDataEngine()
        val perfect = engine.recordLinkAttempt(expectedNs, expectedNs + 5_000_000L, "link 1")
        assertEquals(LinkGrade.PERFECT_1F, perfect.grade)
        assertEquals(perfect, engine.current.lastAttempt)
        assertEquals(1, engine.current.recentAttempts.size)
        assertEquals(100.0, engine.current.rollingSuccessRatePercent, 0.0001)
        assertEquals(100.0, engine.current.rollingPerfectRatePercent, 0.0001)

        val dropped = engine.recordLinkAttempt(expectedNs, null, "link 2")
        assertEquals(LinkGrade.DROPPED, dropped.grade)
        assertEquals(2, engine.current.recentAttempts.size)
        assertEquals(50.0, engine.current.rollingSuccessRatePercent, 0.0001)
        assertEquals(50.0, engine.current.rollingPerfectRatePercent, 0.0001)

        val late = engine.recordLinkAttempt(expectedNs, expectedNs + 40_000_000L, "link 3")
        assertEquals(LinkGrade.LATE, late.grade)
        assertEquals(3, engine.current.recentAttempts.size)
        assertEquals(2.0 / 3.0 * 100.0, engine.current.rollingSuccessRatePercent, 0.0001)
        assertEquals(1.0 / 3.0 * 100.0, engine.current.rollingPerfectRatePercent, 0.0001)
    }

    @Test
    fun engine_recordDropAndResetTraining() {
        val engine = FightingFrameDataEngine()
        assertNull(engine.recordDrop())
        engine.armLink(expectedNs, "missed")
        assertEquals(expectedNs, engine.current.armedExpectedNs)
        val dropped = engine.recordDrop()
        assertNotNull(dropped)
        assertEquals(LinkGrade.DROPPED, dropped!!.grade)
        assertEquals(1, engine.current.recentAttempts.size)
        assertEquals(0.0, engine.current.rollingSuccessRatePercent, 0.0001)
        assertNull(engine.current.armedExpectedNs)

        engine.recordLinkAttempt(expectedNs, expectedNs)
        val reset = engine.resetTrainingStats()
        assertNull(reset.lastAttempt)
        assertTrue(reset.recentAttempts.isEmpty())
        assertEquals(0.0, reset.rollingSuccessRatePercent, 0.0001)
        assertEquals(0.0, reset.rollingPerfectRatePercent, 0.0001)
        assertNull(reset.armedExpectedNs)
        assertFalse(engine.trainer.isArmed)
        assertTrue(engine.trainer.attempts.isEmpty())
    }

    // ── JSON movelist codec + engine import/export ──────────────────────────

    @Test
    fun jsonCodec_roundTripsEnvelopeAndBareList() {
        val moves = listOf(
            sampleMove(id = "custom_a", name = "Custom A", notation = "5A", guardHeight = GuardHeight.OVERHEAD),
            sampleMove(id = "custom_b", name = "Custom B", notation = "2B", guardHeight = GuardHeight.LOW),
        )
        val envelope = MovelistJson.encode(moves, "Test Team")
        assertTrue(envelope.contains("\"schemaVersion\":1"))
        assertTrue(envelope.contains("\"name\":\"Test Team\""))
        assertTrue(envelope.contains("\"moves\""))
        assertEquals(moves, MovelistJson.decode(envelope))

        val bare = MovelistJson.encodeList(moves)
        assertTrue(bare.trim().startsWith("["))
        assertEquals(moves, MovelistJson.decode(bare))
        assertEquals(moves, MovelistJson.decodeOrNull(envelope))
        assertEquals(moves, MovelistJson.decodeOrNull("  $bare  "))
    }

    @Test
    fun jsonCodec_rejectsInvalidJsonDuplicatesAndInvalidMoves() {
        val move = sampleMove(id = "dup")
        val duplicates = MovelistJson.encodeList(listOf(move, move))
        assertNull(MovelistJson.decodeOrNull(duplicates))
        assertNull(MovelistJson.decodeOrNull(MovelistJson.encode(listOf(move, move))))

        val invalid = MovelistJson.encodeList(listOf(move.copy(startupFrames = 0)))
        assertNull(MovelistJson.decodeOrNull(invalid))
        val blankId = MovelistJson.encodeList(listOf(move.copy(id = " ")))
        assertNull(MovelistJson.decodeOrNull(blankId))

        assertNull(MovelistJson.decodeOrNull(""))
        assertNull(MovelistJson.decodeOrNull("   "))
        assertNull(MovelistJson.decodeOrNull("not json"))
        assertNull(MovelistJson.decodeOrNull("{"))
        assertTrue(MovelistJson.decodeOrNull("{}")?.isEmpty() == true)
        assertNull(MovelistJson.decodeOrNull("{\"moves\":[{\"id\":\"x\"}]}"))
    }

    @Test
    fun jsonCodec_ignoresUnknownKeys() {
        val raw = """
            [{
              "id": "x",
              "name": "Move X",
              "notation": "5X",
              "startupFrames": 5,
              "activeFrames": 2,
              "recoveryFrames": 10,
              "onHitAdvantage": 1,
              "onBlockAdvantage": -3,
              "damage": 40,
              "extraFutureField": "ignored"
            }]
        """.trimIndent()
        val decoded = MovelistJson.decodeOrNull(raw)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.size)
        assertEquals("x", decoded.single().id)
        assertEquals("NONE", decoded.single().cancelType)
        assertEquals(GuardHeight.MID, decoded.single().guardHeight)

        val envelopeWithExtra = """
            {"schemaVersion": 1, "unknown": true, "moves": ${MovelistJson.encodeList(listOf(sampleMove()))}}
        """.trimIndent()
        assertEquals(1, MovelistJson.decodeOrNull(envelopeWithExtra)?.size)
    }

    @Test
    fun engine_importCustomMovelistUpdatesState() {
        val engine = FightingFrameDataEngine()
        engine.setBlockedAdvantage(-4)
        val custom = listOf(
            sampleMove(id = "a", name = "A", notation = "5A", startup = 4, damage = 45, onBlock = -3),
            sampleMove(id = "b", name = "B", notation = "5B", startup = 7, damage = 80, onBlock = -7),
            sampleMove(id = "c", name = "C", notation = "2C", startup = 9, damage = 120, onBlock = -12),
        )
        val imported = engine.importCustomMovelist(MovelistJson.encode(custom, "Custom"))
        assertTrue(imported)
        val state = engine.current
        assertEquals(custom, state.moves)
        assertEquals("a", state.selectedMove?.id)
        assertEquals("a", state.frameBar?.moveId)
        assertTrue(state.customMovelistLoaded)
        assertTrue(state.statusMessage.contains("Imported 3"))
        assertEquals(-4, state.blockedAdvantage)
        assertEquals(listOf("a"), state.punishOptions.map { it.moveId })
        assertEquals(45, state.bestPunish?.damage)
    }

    @Test
    fun engine_importInvalidMovelistReturnsFalseAndKeepsMoves() {
        val engine = FightingFrameDataEngine()
        val before = engine.current

        assertFalse(engine.importCustomMovelist("not json"))
        assertEquals(before.moves, engine.current.moves)
        assertFalse(engine.current.customMovelistLoaded)
        assertTrue(engine.current.statusMessage.contains("Invalid"))

        assertFalse(engine.importCustomMovelist("[]"))
        assertEquals(before.moves, engine.current.moves)
        assertFalse(engine.current.customMovelistLoaded)
        assertTrue(engine.current.statusMessage.contains("no moves"))

        val duplicate = MovelistJson.encodeList(listOf(sampleMove(id = "dup"), sampleMove(id = "dup")))
        assertFalse(engine.importCustomMovelist(duplicate))
        assertEquals(before.moves, engine.current.moves)
        assertEquals(before.punishOptions, engine.current.punishOptions)
    }

    @Test
    fun engine_exportAndReimportRoundTrip() {
        val custom = listOf(
            sampleMove(id = "rush", name = "Rush", notation = "214K", startup = 8, damage = 70, onBlock = -7),
            sampleMove(id = "grab", name = "Grab", notation = "63214P", startup = 6, damage = 130, guardHeight = GuardHeight.UNBLOCKABLE),
        )
        val source = FightingFrameDataEngine()
        assertTrue(source.importCustomMovelist(MovelistJson.encode(custom, "Source")))
        val exported = source.exportCustomMovelist("Exported Team")
        assertTrue(exported.contains("\"name\":\"Exported Team\""))
        assertTrue(exported.contains("\"rush\""))

        val target = FightingFrameDataEngine()
        assertTrue(target.importCustomMovelist(exported))
        assertEquals(custom, target.current.moves)
        assertTrue(target.current.customMovelistLoaded)
        assertEquals(listOf("grab"), target.current.punishOptions.map { it.moveId })
    }

    @Test
    fun engine_resetToSampleMovelistRestoresDefaults() {
        val engine = FightingFrameDataEngine()
        engine.setBlockedAdvantage(-4)
        val custom = listOf(sampleMove(id = "only", name = "Only", notation = "5O", startup = 4, damage = 10))
        assertTrue(engine.importCustomMovelist(MovelistJson.encodeList(custom)))
        assertEquals(1, engine.current.moves.size)
        assertTrue(engine.current.customMovelistLoaded)

        val reset = engine.resetToSampleMovelist()
        assertEquals(ShotoArchetypeMoves.moves, reset.moves)
        assertFalse(reset.customMovelistLoaded)
        assertEquals("5lp", reset.selectedMove?.id)
        assertEquals("5lp", reset.frameBar?.moveId)
        assertTrue(reset.statusMessage.contains("Shoto"))
        assertEquals(-4, reset.blockedAdvantage)
        assertEquals(
            PunishSolver.findPunishes(-4, ShotoArchetypeMoves.moves),
            reset.punishOptions,
        )
        assertEquals(listOf("shoryuken", "2lp", "5lp"), reset.punishOptions.map { it.moveId })
    }

    @Test
    fun engine_setMovesSanitizesInvalidAndDuplicates() {
        val engine = FightingFrameDataEngine()
        val validA = sampleMove(id = "a", name = "A", startup = 5, damage = 30)
        val invalid = sampleMove(id = "bad", name = "Bad", startup = 0, damage = 999)
        val duplicateA = sampleMove(id = "a", name = "A Duplicate", startup = 5, damage = 500)
        val validB = sampleMove(id = "b", name = "B", startup = 8, damage = 90)

        val state = engine.setMoves(listOf(validA, invalid, duplicateA, validB))
        assertEquals(listOf("a", "b"), state.moves.map { it.id })
        assertEquals("A", state.moves.first().name)
        assertEquals(30, state.moves.first().damage)
        assertEquals("a", state.selectedMove?.id)
        assertEquals("a", state.frameBar?.moveId)
        assertTrue(state.customMovelistLoaded)
        assertTrue(state.statusMessage.contains("Loaded 2"))
        assertEquals(listOf("a"), state.punishOptions.map { it.moveId })

        // Invalid selection falls back to the first move; a valid id is preserved.
        engine.selectMove("b")
        val second = engine.setMoves(listOf(validA, validB, sampleMove(id = "c", name = "C", startup = 6, damage = 55)))
        assertEquals("b", second.selectedMove?.id)
        assertEquals("b", second.frameBar?.moveId)

        val empty = engine.setMoves(emptyList())
        assertTrue(empty.moves.isEmpty())
        assertNull(empty.selectedMove)
        assertNull(empty.frameBar)
        assertTrue(empty.punishOptions.isEmpty())
        assertNull(empty.bestPunish)
    }
}
