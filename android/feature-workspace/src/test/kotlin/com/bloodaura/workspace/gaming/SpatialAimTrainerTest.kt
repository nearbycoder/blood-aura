package com.bloodaura.workspace.gaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

class SpatialAimTrainerTest {

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun engine(
        config: AimTrainerConfig = AimTrainerConfig(),
        seed: Long = config.seed,
    ): SpatialAimTrainerEngine = SpatialAimTrainerEngine(config = config, seed = seed)

    private fun aimAt(target: AimTarget): AimRay = AimRay.toward(target.yawDeg, target.pitchDeg)

    private fun offsetRay(
        target: AimTarget,
        offsetDeg: Float,
        bearingDeg: Float = 0f,
    ): AimRay = AimRay.along(
        AimGeometry.offsetDirection(target.yawDeg, target.pitchDeg, offsetDeg, bearingDeg),
    )

    private fun awayRay(): AimRay = AimRay.toward(65f, 0f)

    private fun stepUntil(
        engine: SpatialAimTrainerEngine,
        maxSteps: Int = 1200,
        dtSec: Float = 1f / 120f,
        predicate: (AimTrainerState) -> Boolean,
    ): AimTrainerState {
        var guard = 0
        while (guard++ < maxSteps && !predicate(engine.current)) {
            engine.step(dtSec, AimRay())
        }
        return engine.current
    }

    private fun hitCurrentTarget(
        engine: SpatialAimTrainerEngine,
        dtSec: Float = 0.05f,
    ): AimTrainerState {
        val target = engine.current.activeTargets.first()
        engine.step(dtSec, aimAt(target))
        return engine.fire(engine.current.elapsedMs)
    }

    // ── AimRng ───────────────────────────────────────────────────────────────

    @Test
    fun aimRng_sameSeedProducesIdenticalSequence() {
        val a = AimRng(123456789L)
        val b = AimRng(123456789L)
        val seqA = List(32) { a.nextLong() }
        val seqB = List(32) { b.nextLong() }
        assertEquals(seqA, seqB)
    }

    @Test
    fun aimRng_differentSeedsProduceDifferentSequences() {
        val a = AimRng(1L)
        val b = AimRng(2L)
        val seqA = List(16) { a.nextLong() }
        val seqB = List(16) { b.nextLong() }
        assertNotEquals(seqA, seqB)
    }

    @Test
    fun aimRng_reseedRestartsSameStream() {
        val rng = AimRng(999L)
        val first = List(8) { rng.nextLong() }
        rng.reseed(999L)
        val second = List(8) { rng.nextLong() }
        assertEquals(first, second)
    }

    @Test
    fun aimRng_zeroSeedIsValidAndDeterministic() {
        val a = AimRng(0L)
        val b = AimRng(0L)
        val seqA = List(8) { a.nextLong() }
        val seqB = List(8) { b.nextLong() }
        assertEquals(seqA, seqB)
        assertTrue(seqA.any { it != 0L })
    }

    @Test
    fun aimRng_floatRangeStaysWithinBounds() {
        val rng = AimRng(42L)
        var sawLow = false
        var sawHigh = false
        repeat(500) {
            val v = rng.range(-5f, 7f)
            assertTrue(v >= -5f && v <= 7f)
            if (v < 0f) sawLow = true
            if (v > 2f) sawHigh = true
        }
        assertTrue(sawLow)
        assertTrue(sawHigh)
        assertEquals(3.5f, rng.range(3.5f, 3.5f), 0f)
    }

    @Test
    fun aimRng_intRangeIsInclusiveAndHandlesSingleton() {
        val rng = AimRng(77L)
        val seen = mutableSetOf<Int>()
        repeat(200) {
            val v = rng.range(1, 3)
            assertTrue(v in 1..3)
            seen += v
        }
        assertEquals(setOf(1, 2, 3), seen)
        assertEquals(5, rng.range(5, 5))
        assertEquals(-2, rng.range(-2, -2))
    }

    @Test
    fun aimRng_longRangeStaysWithinBounds() {
        val rng = AimRng(88L)
        repeat(200) {
            val v = rng.nextLongInRange(-2L, 2L)
            assertTrue(v in -2L..2L)
        }
        assertEquals(7L, rng.nextLongInRange(7L, 7L))
    }

    @Test
    fun aimRng_nextBooleanProducesBothValues() {
        val rng = AimRng(5L)
        val values = List(100) { rng.nextBoolean() }.toSet()
        assertEquals(setOf(true, false), values)
    }

    // ── Spherical geometry & ray-sphere intersection ────────────────────────

    @Test
    fun aimDirection_zeroAnglesPointForward() {
        val dir = AimGeometry.aimDirection(0f, 0f)
        assertEquals(0f, dir.x, 1e-5f)
        assertEquals(0f, dir.y, 1e-5f)
        assertEquals(-1f, dir.z, 1e-5f)
        assertEquals(1f, dir.length(), 1e-5f)
    }

    @Test
    fun aimDirection_cardinalYawAndPitch() {
        val right = AimGeometry.aimDirection(90f, 0f)
        assertEquals(1f, right.x, 1e-5f)
        assertEquals(0f, right.y, 1e-5f)
        assertEquals(0f, right.z, 1e-5f)

        val left = AimGeometry.aimDirection(-90f, 0f)
        assertEquals(-1f, left.x, 1e-5f)

        val up = AimGeometry.aimDirection(0f, 90f)
        assertEquals(0f, up.x, 1e-5f)
        assertEquals(1f, up.y, 1e-5f)
        assertEquals(0f, up.z, 1e-5f)
    }

    @Test
    fun sphericalPosition_liesAtConfiguredDepth() {
        val p = AimGeometry.sphericalPosition(10f, 5f, 2f)
        assertEquals(2f, p.length(), 1e-4f)
        assertEquals(-2f, AimGeometry.sphericalPosition(0f, 0f, 2f).z, 1e-5f)
    }

    @Test
    fun directionToAngles_roundTripsYawAndPitch() {
        val samples = listOf(
            0f to 0f,
            22f to 14f,
            -22f to -14f,
            15f to -7.5f,
            -9f to 11f,
        )
        samples.forEach { (yaw, pitch) ->
            val (outYaw, outPitch) = AimGeometry.directionToAngles(AimGeometry.aimDirection(yaw, pitch))
            assertEquals(yaw, outYaw, 1e-3f)
            assertEquals(pitch, outPitch, 1e-3f)
        }
    }

    @Test
    fun angularDistanceDeg_matchesKnownAngles() {
        val forward = AimVec3.FORWARD
        assertEquals(0f, AimGeometry.angularDistanceDeg(forward, forward), 1e-4f)
        assertEquals(
            90f,
            AimGeometry.angularDistanceDeg(forward, AimVec3(1f, 0f, 0f)),
            1e-3f,
        )
        assertEquals(
            180f,
            AimGeometry.angularDistanceDeg(forward, AimVec3(0f, 0f, 1f)),
            1e-3f,
        )
        val sep = AimGeometry.angularSeparationDeg(10f, 0f, 10f, 9f)
        assertEquals(9f, sep, 1e-2f)
    }

    @Test
    fun raySphere_centerRayHitsAtNearSurfaceDistance() {
        val center = AimVec3(0f, 0f, -2f)
        val t = AimGeometry.raySphereIntersection(AimRay(), center, 0.1f)
        assertNotNull(t)
        assertEquals(1.9f, t!!, 1e-4f)
    }

    @Test
    fun raySphere_missReturnsNull() {
        val center = AimVec3(0f, 0f, -2f)
        val ray = AimRay.toward(20f, 0f)
        assertNull(AimGeometry.raySphereIntersection(ray, center, 0.1f))
    }

    @Test
    fun raySphere_insideAngularRadiusHitsAndOutsideMisses() {
        val target = AimTarget(
            id = 1L,
            yawDeg = 0f,
            pitchDeg = 0f,
            angularRadiusDeg = 2.5f,
            depthMeters = 2f,
        )
        val insideDir = AimGeometry.offsetDirection(0f, 0f, 2.2f, 45f)
        val outsideDir = AimGeometry.offsetDirection(0f, 0f, 2.8f, 45f)
        assertTrue(target.containsRay(AimRay.along(insideDir)))
        assertFalse(target.containsRay(AimRay.along(outsideDir)))
    }

    @Test
    fun raySphere_targetBehindRayReturnsNull() {
        val center = AimVec3(0f, 0f, -2f)
        val backwardRay = AimRay(AimVec3.ZERO, AimVec3(0f, 0f, 1f))
        assertNull(AimGeometry.raySphereIntersection(backwardRay, center, 0.2f))

        val originPastTarget = AimRay(AimVec3(0f, 0f, -5f), AimVec3.FORWARD)
        assertNull(AimGeometry.raySphereIntersection(originPastTarget, center, 0.2f))
    }

    @Test
    fun raySphere_handlesNonUnitDirectionAndOffsetOrigin() {
        val center = AimVec3(0f, 0f, -4f)
        val ray = AimRay(origin = AimVec3(0f, 0f, -2f), direction = AimVec3(0f, 0f, -5f))
        val t = AimGeometry.raySphereIntersection(ray, center, 0.5f)
        assertNotNull(t)
        assertEquals(1.5f, t!!, 1e-4f)
    }

    @Test
    fun raySphere_degenerateRayReturnsNull() {
        val center = AimVec3(0f, 0f, -2f)
        assertNull(AimGeometry.raySphereIntersection(AimRay(AimVec3.ZERO, AimVec3.ZERO), center, 0.5f))
        assertNull(AimGeometry.raySphereIntersection(AimRay(AimVec3.ZERO, AimVec3(Float.NaN, 0f, -1f)), center, 0.5f))
        assertNull(AimGeometry.raySphereIntersection(AimRay(), center, 0f))
    }

    @Test
    fun raySphere_unnormalizedRayNormalizesInternally() {
        val center = AimVec3(0f, 0f, -2f)
        val ray = AimRay(AimVec3.ZERO, AimVec3(0f, 0f, -4f))
        assertEquals(1.9f, AimGeometry.raySphereIntersection(ray, center, 0.1f)!!, 1e-4f)
        assertEquals(1.9f, ray.normalized().let { AimGeometry.raySphereIntersection(it, center, 0.1f) }!!, 1e-4f)
    }

    @Test
    fun angularRadiusConversion_roundTrips() {
        listOf(0.8f, 1.0f, 1.5f, 2.6f, 4f).forEach { deg ->
            val meters = AimGeometry.angularRadiusToMeters(deg, 2f)
            val back = AimGeometry.metersToAngularRadiusDeg(meters, 2f)
            assertEquals(deg, back, 1e-3f)
        }
        assertEquals(2f * kotlin.math.sin(Math.toRadians(1.0)).toFloat(), AimGeometry.angularRadiusToMeters(1f, 2f), 1e-5f)
    }

    @Test
    fun offsetDirection_subtendsExactOffsetFromBase() {
        val base = AimGeometry.aimDirection(8f, -4f)
        listOf(0f, 37f, 90f, 180f, 275f).forEach { bearing ->
            val offset = AimGeometry.offsetDirection(8f, -4f, 5f, bearing)
            assertEquals(5f, AimGeometry.angularDistanceDeg(base, offset), 1e-2f)
        }
    }

    @Test
    fun comfortCone_clampsAndValidatesBounds() {
        val (yaw, pitch) = AimGeometry.clampToComfortCone(40f, -30f)
        assertEquals(AimGeometry.COMFORT_YAW_LIMIT_DEG, yaw, 0f)
        assertEquals(-AimGeometry.COMFORT_PITCH_LIMIT_DEG, pitch, 0f)
        assertEquals(22f, AimGeometry.COMFORT_YAW_LIMIT_DEG, 0f)
        assertEquals(14f, AimGeometry.COMFORT_PITCH_LIMIT_DEG, 0f)
        assertTrue(AimGeometry.isInComfortCone(22f, 14f))
        assertTrue(AimGeometry.isInComfortCone(-22f, -14f))
        assertFalse(AimGeometry.isInComfortCone(22.1f, 0f))
        assertFalse(AimGeometry.isInComfortCone(0f, 14.1f))
        val (nanYaw, nanPitch) = AimGeometry.clampToComfortCone(Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(0f, nanYaw, 0f)
        assertEquals(0f, nanPitch, 0f)
    }

    @Test
    fun aimTarget_exposesSphericalPositionAndRadius() {
        val target = AimTarget(
            id = 7L,
            yawDeg = 10f,
            pitchDeg = 5f,
            angularRadiusDeg = 2f,
            depthMeters = 2f,
        )
        assertEquals(2f, target.position.length(), 1e-4f)
        assertEquals(1f, target.direction.length(), 1e-4f)
        assertEquals(AimGeometry.angularRadiusToMeters(2f, 2f), target.radiusMeters, 1e-6f)
        assertEquals(
            AimGeometry.angularDistanceDeg(target.direction, target.position),
            0f,
            1e-4f,
        )
        assertNotNull(target.intersectionDistance(aimAt(target)))
    }

    // ── Drill modes, config and ranks ───────────────────────────────────────

    @Test
    fun drillModes_exposeFourSpecifiedDrills() {
        assertEquals(4, AimDrillMode.entries.size)
        assertEquals(
            listOf("GRIDSHOT_3", "MICROFLICK_PRECISION", "STRAFE_TRACKING", "REACTION_FLASH"),
            AimDrillMode.entries.map { it.name },
        )
        AimDrillMode.entries.forEach { mode ->
            assertTrue(mode.label.isNotBlank())
            assertTrue(mode.description.isNotBlank())
            assertTrue(mode.defaultDurationMs > 0L)
            assertTrue(mode.baseScore > 0)
            assertEquals(mode, AimDrillMode.fromWire(mode.wire))
            assertEquals(mode, AimDrillMode.fromWire(mode.name.lowercase()))
        }
        assertEquals(AimDrillMode.GRIDSHOT_3, AimDrillMode.fromWire("gridshot-3"))
        assertNull(AimDrillMode.fromWire("unknown"))
        assertNull(AimDrillMode.fromWire(null))
    }

    @Test
    fun config_comboMultiplierScalesAndCaps() {
        val config = AimTrainerConfig()
        assertEquals(1, config.comboMultiplierFor(0))
        assertEquals(1, config.comboMultiplierFor(4))
        assertEquals(2, config.comboMultiplierFor(5))
        assertEquals(2, config.comboMultiplierFor(9))
        assertEquals(3, config.comboMultiplierFor(10))
        assertEquals(4, config.comboMultiplierFor(15))
        assertEquals(5, config.comboMultiplierFor(20))
        assertEquals(5, config.comboMultiplierFor(100))
        assertTrue(config.durationMsFor(AimDrillMode.GRIDSHOT_3) >= 100L)
    }

    @Test
    fun rank_thresholdsMapToSixBadgeTiers() {
        assertEquals(6, AimRank.entries.size)
        assertEquals(
            listOf("BRONZE", "SILVER", "GOLD", "PLATINUM", "DIAMOND", "RADIANT_AURA"),
            AimRank.entries.map { it.name },
        )
        assertEquals(AimRank.BRONZE, AimRank.fromScore(-100))
        assertEquals(AimRank.BRONZE, AimRank.fromScore(0))
        assertEquals(AimRank.BRONZE, AimRank.fromScore(499))
        assertEquals(AimRank.SILVER, AimRank.fromScore(500))
        assertEquals(AimRank.SILVER, AimRank.fromScore(1_499))
        assertEquals(AimRank.GOLD, AimRank.fromScore(1_500))
        assertEquals(AimRank.GOLD, AimRank.fromScore(2_999))
        assertEquals(AimRank.PLATINUM, AimRank.fromScore(3_000))
        assertEquals(AimRank.PLATINUM, AimRank.fromScore(4_999))
        assertEquals(AimRank.DIAMOND, AimRank.fromScore(5_000))
        assertEquals(AimRank.DIAMOND, AimRank.fromScore(7_999))
        assertEquals(AimRank.RADIANT_AURA, AimRank.fromScore(8_000))
        assertEquals(AimRank.RADIANT_AURA, AimRank.fromScore(99_999))
        assertEquals(AimRank.GOLD, AimRank.forScore(2_000))
        assertEquals(6, AimRank.entries.map { it.accentArgb }.toSet().size)
    }

    @Test
    fun idleEngine_ignoresStepAndFireUntilStarted() {
        val engine = engine()
        val initial = engine.current
        assertEquals(AimTrainerStatus.IDLE, initial.status)
        assertFalse(initial.isRunning)
        assertTrue(initial.activeTargets.isEmpty())

        engine.step(0.1f, AimRay.toward(5f, 2f))
        engine.fire(100L)
        val after = engine.current
        assertEquals(AimTrainerStatus.IDLE, after.status)
        assertEquals(0L, after.elapsedMs)
        assertEquals(0, after.hits)
        assertEquals(0, after.misses)
        assertTrue(after.activeTargets.isEmpty())
        assertEquals(5f, after.crosshairYawDeg, 1e-2f)
    }

    // ── Gridshot 3 ───────────────────────────────────────────────────────────

    @Test
    fun gridshot_spawnsThreeTargetsInsideComfortCone() {
        val engine = engine()
        val start = engine.startDrill(AimDrillMode.GRIDSHOT_3)
        assertEquals(AimTrainerStatus.RUNNING, start.status)
        assertTrue(start.isRunning)
        assertEquals(AimDrillMode.GRIDSHOT_3, start.mode)
        assertEquals(3, start.activeTargets.size)
        assertEquals(3, start.activeTargets.map { it.id }.toSet().size)
        start.activeTargets.forEach { target ->
            assertEquals(AimTargetRole.GRID, target.role)
            assertEquals(2.6f, target.angularRadiusDeg, 1e-4f)
            assertEquals(2f, target.depthMeters, 1e-4f)
            assertEquals(0L, target.spawnedAtMs)
            assertTrue(
                "target (${target.yawDeg}, ${target.pitchDeg}) must be in comfort cone",
                AimGeometry.isInComfortCone(target.yawDeg, target.pitchDeg),
            )
            assertEquals(2f, target.position.length(), 1e-3f)
        }
    }

    @Test
    fun gridshot_layoutIsDeterministicForSeed() {
        val a = engine(seed = 424242L).startDrill(AimDrillMode.GRIDSHOT_3)
        val b = engine(seed = 424242L).startDrill(AimDrillMode.GRIDSHOT_3)
        assertEquals(a.activeTargets, b.activeTargets)

        val c = engine(seed = 434343L).startDrill(AimDrillMode.GRIDSHOT_3)
        assertNotEquals(a.activeTargets, c.activeTargets)
    }

    @Test
    fun gridshot_hitRegistersHitAndSpawnsInstantReplacement() {
        val engine = engine()
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        val original = engine.current.activeTargets.first()

        engine.step(1f / 120f, aimAt(original))
        val after = engine.fire(engine.current.elapsedMs)

        assertEquals(1, after.hits)
        assertEquals(0, after.misses)
        assertEquals(1, after.combo)
        assertEquals(1, after.comboMultiplier)
        assertEquals(100, after.score)
        assertEquals(AimFeedbackKind.HIT, after.lastFeedback?.kind)
        assertEquals(original.id, after.lastFeedback?.targetId)
        assertEquals(3, after.activeTargets.size)
        assertTrue(after.activeTargets.none { it.id == original.id })
        assertEquals(1, after.activeTargets.count { it.spawnedAtMs == after.elapsedMs })
        assertEquals(after.elapsedMs.toFloat(), after.shotOutcomes.last().timeToKillMs, 1e-3f)
        assertTrue(after.shotOutcomes.last().hit)
    }

    @Test
    fun gridshot_missIncrementsMissesResetsComboAndKeepsTargets() {
        val engine = engine()
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        hitCurrentTarget(engine)
        val afterHit = engine.current
        assertEquals(1, afterHit.combo)
        assertEquals(100, afterHit.score)
        val idsBefore = afterHit.activeTargets.map { it.id }.toSet()

        engine.step(0.05f, awayRay())
        val afterMiss = engine.fire(engine.current.elapsedMs)

        assertEquals(1, afterMiss.hits)
        assertEquals(1, afterMiss.misses)
        assertEquals(0, afterMiss.combo)
        assertEquals(1, afterMiss.comboMultiplier)
        assertEquals(100, afterMiss.score)
        assertEquals(0, afterMiss.overshoots)
        assertEquals(AimFeedbackKind.MISS, afterMiss.lastFeedback?.kind)
        assertEquals(idsBefore, afterMiss.activeTargets.map { it.id }.toSet())
        assertFalse(afterMiss.shotOutcomes.last().hit)
        assertTrue(afterMiss.shotOutcomes.last().angularErrorDeg > 10f)
    }

    @Test
    fun gridshot_comboMultiplierRampsAndCapsAtFive() {
        val engine = engine()
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        val points = mutableListOf<Int>()
        repeat(21) {
            val state = hitCurrentTarget(engine, dtSec = 0.05f)
            points += state.shotOutcomes.last().pointsAwarded
        }
        assertEquals(100, points[0])
        assertEquals(100, points[3])
        assertEquals(200, points[4])
        assertEquals(300, points[9])
        assertEquals(400, points[14])
        assertEquals(500, points[19])
        assertEquals(500, points[20])
        assertEquals(21, engine.current.hits)
        assertEquals(21, engine.current.combo)
        assertEquals(5, engine.current.comboMultiplier)
        assertEquals(21, engine.current.maxCombo)
        assertEquals(5_900, engine.current.score)
    }

    @Test
    fun gridshot_invalidStepDeltasAreSafe() {
        val engine = engine()
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        engine.step(-1f, AimRay())
        engine.step(Float.NaN, AimRay())
        engine.step(Float.POSITIVE_INFINITY, AimRay())
        engine.step(0f, AimRay(AimVec3.ZERO, AimVec3.ZERO))
        assertEquals(0L, engine.current.elapsedMs)
        engine.step(Float.NaN, AimRay(AimVec3(Float.NaN, 0f, 0f), AimVec3(0f, Float.NaN, -1f)))
        assertEquals(0L, engine.current.elapsedMs)
        engine.step(0.1f, AimRay())
        assertEquals(100L, engine.current.elapsedMs)
    }

    @Test
    fun gridshot_autoCompletesAtDurationAndFreezesState() {
        val config = AimTrainerConfig(gridshotDurationMs = 500L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        hitCurrentTarget(engine)
        engine.step(0.2f, AimRay())
        assertEquals(AimTrainerStatus.RUNNING, engine.current.status)
        assertEquals(250L, engine.current.elapsedMs)
        engine.step(0.25f, AimRay())
        val done = engine.current
        assertEquals(AimTrainerStatus.COMPLETED, done.status)
        assertTrue(done.isCompleted)
        assertFalse(done.isRunning)
        assertEquals(500L, done.elapsedMs)
        assertEquals(0L, done.remainingMs)
        assertEquals(1f, done.progress, 1e-4f)
        val report = done.lastReport
        assertNotNull(report)
        assertEquals(1, report!!.hits)
        assertEquals(500L, report.elapsedMs)
        assertEquals(AimDrillMode.GRIDSHOT_3, report.mode)

        val snapshot = engine.current
        engine.step(0.5f, awayRay())
        engine.fire(999L)
        assertEquals(snapshot, engine.current)
    }

    @Test
    fun startDrill_resetsRunAndReplaysDeterministicLayout() {
        val engine = engine(seed = 55L)
        val initial = engine.startDrill(AimDrillMode.GRIDSHOT_3)
        hitCurrentTarget(engine)
        assertTrue(engine.current.hits == 1 && engine.current.score > 0)

        val restarted = engine.startDrill(AimDrillMode.GRIDSHOT_3)
        assertEquals(0, restarted.hits)
        assertEquals(0, restarted.misses)
        assertEquals(0, restarted.score)
        assertEquals(0L, restarted.elapsedMs)
        assertEquals(initial.activeTargets, restarted.activeTargets)
        assertTrue(restarted.shotOutcomes.isEmpty())

        engine.startDrill(AimDrillMode.GRIDSHOT_3, seed = 9090L)
        val report = engine.finishDrill()
        assertEquals(9090L, report!!.seed)
    }

    @Test
    fun reset_returnsEngineToIdleSnapshot() {
        val engine = engine()
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        hitCurrentTarget(engine)
        val reset = engine.reset()
        assertEquals(AimTrainerStatus.IDLE, reset.status)
        assertEquals(0L, reset.elapsedMs)
        assertEquals(0, reset.score)
        assertEquals(0, reset.hits)
        assertTrue(reset.activeTargets.isEmpty())
        assertNull(reset.lastReport)
    }

    // ── Microflick Precision ─────────────────────────────────────────────────

    @Test
    fun microflick_startsWithTinyCenterTarget() {
        val engine = engine()
        val start = engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        assertEquals(1, start.activeTargets.size)
        val target = start.activeTargets.single()
        assertEquals(AimTargetRole.MICRO_CENTER, target.role)
        assertEquals(0f, target.yawDeg, 0f)
        assertEquals(0f, target.pitchDeg, 0f)
        assertTrue(target.angularRadiusDeg in 0.8f..1.5f)
        assertTrue(AimGeometry.isInComfortCone(target.yawDeg, target.pitchDeg))
    }

    @Test
    fun microflick_hitAlternatesCenterAndPeripheral() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        val centerId = engine.current.activeTargets.single().id

        val afterCenterHit = hitCurrentTarget(engine)
        assertEquals(1, afterCenterHit.hits)
        assertEquals(150, afterCenterHit.score)
        val peripheral = afterCenterHit.activeTargets.single()
        assertEquals(AimTargetRole.MICRO_PERIPHERAL, peripheral.role)
        assertTrue(peripheral.id != centerId)
        assertTrue(AimGeometry.isInComfortCone(peripheral.yawDeg, peripheral.pitchDeg))
        assertTrue(
            "peripheral target should sit away from center",
            AimGeometry.angularSeparationDeg(peripheral.yawDeg, peripheral.pitchDeg, 0f, 0f) >= 8f,
        )

        val afterPeripheralHit = hitCurrentTarget(engine)
        val center = afterPeripheralHit.activeTargets.single()
        assertEquals(AimTargetRole.MICRO_CENTER, center.role)
        assertEquals(0f, center.yawDeg, 0f)
        assertEquals(0f, center.pitchDeg, 0f)
        assertEquals(2, afterPeripheralHit.hits)
        assertEquals(300, afterPeripheralHit.score)
    }

    @Test
    fun microflick_radiusStaysInConfiguredRangeAcrossSpawns() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        repeat(10) {
            val target = engine.current.activeTargets.single()
            assertTrue("radius ${target.angularRadiusDeg}", target.angularRadiusDeg in 0.8f..1.5f)
            assertTrue(AimGeometry.isInComfortCone(target.yawDeg, target.pitchDeg))
            hitCurrentTarget(engine)
        }
        assertEquals(10, engine.current.hits)
        assertTrue(engine.current.activeTargets.single().angularRadiusDeg in 0.8f..1.5f)
    }

    @Test
    fun microflick_missDoesNotReplaceTarget() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        val before = engine.current.activeTargets.single()
        engine.step(0.05f, awayRay())
        val after = engine.fire(engine.current.elapsedMs)
        assertEquals(0, after.hits)
        assertEquals(1, after.misses)
        assertEquals(0, after.combo)
        assertEquals(0, after.score)
        assertEquals(AimFeedbackKind.MISS, after.lastFeedback?.kind)
        assertEquals(before, after.activeTargets.single())
    }

    @Test
    fun microflick_overshootWithinSlackIsDetected() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        val target = engine.current.activeTargets.single()
        val offset = target.angularRadiusDeg + 1f
        engine.step(0.05f, offsetRay(target, offset, bearingDeg = 35f))
        val after = engine.fire(engine.current.elapsedMs)
        assertEquals(0, after.hits)
        assertEquals(1, after.misses)
        assertEquals(1, after.overshoots)
        assertEquals(AimFeedbackKind.OVERSHOOT, after.lastFeedback?.kind)
        assertTrue(after.lastFeedback!!.overshoot)
        assertEquals(offset, after.shotOutcomes.last().angularErrorDeg, 0.05f)
        assertTrue(after.shotOutcomes.last().overshoot)
        assertEquals(target, after.activeTargets.single())
    }

    @Test
    fun microflick_missBeyondSlackIsNotOvershoot() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        val target = engine.current.activeTargets.single()
        engine.step(0.05f, offsetRay(target, target.angularRadiusDeg + 3.5f, bearingDeg = 90f))
        val after = engine.fire(engine.current.elapsedMs)
        assertEquals(1, after.misses)
        assertEquals(0, after.overshoots)
        assertEquals(AimFeedbackKind.MISS, after.lastFeedback?.kind)
        assertFalse(after.lastFeedback!!.overshoot)
        assertFalse(after.shotOutcomes.last().overshoot)
    }

    @Test
    fun microflick_hitMeasuresAngularErrorFromRayOffset() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        val target = engine.current.activeTargets.single()
        val offset = target.angularRadiusDeg * 0.4f
        engine.step(0.05f, offsetRay(target, offset, bearingDeg = 60f))
        val after = engine.fire(engine.current.elapsedMs)
        assertEquals(1, after.hits)
        val outcome = after.shotOutcomes.last()
        assertTrue(outcome.hit)
        assertEquals(offset, outcome.angularErrorDeg, 0.05f)
        assertEquals(outcome.angularErrorDeg, after.lastFeedback!!.angularErrorDeg, 1e-4f)

        engine.finishDrill()
        assertEquals(offset, engine.current.lastReport!!.meanAngularErrorDeg, 0.05f)
    }

    @Test
    fun microflick_timeToKillUsesTargetSpawnTimestamp() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        val target = engine.current.activeTargets.single()
        engine.step(0.2f, aimAt(target))
        val after = engine.fire(200L)
        assertEquals(200f, after.shotOutcomes.last().timeToKillMs, 0.5f)
        assertEquals(200f, after.lastFeedback!!.timeToKillMs, 0.5f)
    }

    // ── Strafe Tracking ──────────────────────────────────────────────────────

    @Test
    fun tracking_targetMovesSmoothlyWithinComfortCone() {
        val config = AimTrainerConfig(strafeDurationMs = 10_000L)
        val engine = engine(config)
        val start = engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        val initial = start.activeTargets.single()
        assertEquals(AimTargetRole.TRACKING, initial.role)
        assertEquals(2.5f, initial.angularRadiusDeg, 1e-4f)
        assertTrue(AimGeometry.isInComfortCone(initial.yawDeg, initial.pitchDeg))

        var previous = initial
        var maxStepDelta = 0f
        repeat(240) {
            engine.step(1f / 120f, AimRay())
            val current = engine.current.activeTargets.single()
            assertTrue(AimGeometry.isInComfortCone(current.yawDeg, current.pitchDeg))
            val delta = AimGeometry.angularSeparationDeg(
                previous.yawDeg, previous.pitchDeg, current.yawDeg, current.pitchDeg,
            )
            maxStepDelta = maxOf(maxStepDelta, delta)
            previous = current
        }
        assertTrue("target should move over 2 seconds", maxStepDelta > 0.01f)
        assertTrue("per-step movement at 120Hz should stay smooth, was $maxStepDelta", maxStepDelta < 1.5f)
        val moved = AimGeometry.angularSeparationDeg(
            initial.yawDeg, initial.pitchDeg, previous.yawDeg, previous.pitchDeg,
        )
        assertTrue("target should have displaced, moved $moved deg", moved > 1f)
    }

    @Test
    fun tracking_trajectoryIsDeterministicForSameSeed() {
        val config = AimTrainerConfig(strafeDurationMs = 10_000L)
        val a = engine(config, seed = 31337L)
        val b = engine(config, seed = 31337L)
        a.startDrill(AimDrillMode.STRAFE_TRACKING)
        b.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(600) {
            a.step(1f / 120f, AimRay())
            b.step(1f / 120f, AimRay())
            if (it % 25 == 0) {
                assertEquals(a.current.activeTargets, b.current.activeTargets)
            }
        }
        assertEquals(a.current.activeTargets, b.current.activeTargets)
        assertEquals(a.current.trackingCoveragePercent, b.current.trackingCoveragePercent, 0f)
    }

    @Test
    fun tracking_randomizedDirectionChangesProduceCurvedPath() {
        val config = AimTrainerConfig(strafeDurationMs = 12_000L)
        val engine = engine(config, seed = 2024L)
        val start = engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        val positions = mutableListOf(start.activeTargets.single() to 0)
        repeat(1_200) { index ->
            engine.step(1f / 120f, AimRay())
            if (index % 12 == 11) {
                positions += engine.current.activeTargets.single() to (index + 1)
            }
        }
        val headings = positions.zipWithNext().map { (prev, next) ->
            val dx = next.first.yawDeg - prev.first.yawDeg
            val dy = next.first.pitchDeg - prev.first.pitchDeg
            Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        }
        var maxHeadingDelta = 0f
        for (i in 1 until headings.size) {
            var delta = abs(headings[i] - headings[i - 1])
            if (delta > 180f) delta = 360f - delta
            maxHeadingDelta = maxOf(maxHeadingDelta, delta)
        }
        assertTrue("expected randomized turns, max heading delta $maxHeadingDelta", maxHeadingDelta > 20f)
        assertTrue(headings.any { it > 90f || it < -90f })
    }

    @Test
    fun tracking_fullCoverageWhenAimingAtTargetAt120Hz() {
        val config = AimTrainerConfig(strafeDurationMs = 2_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(120) {
            val target = engine.current.activeTargets.single()
            engine.step(1f / 120f, aimAt(target))
        }
        val state = engine.current
        assertTrue(state.isRunning)
        assertTrue(state.trackingOnTarget)
        assertEquals(100f, state.trackingCoveragePercent, 0.01f)
        assertEquals(state.trackingTotalMs, state.trackingOnTargetMs, 0.01f)
        assertEquals(1_000f, state.trackingTotalMs, 1f)
    }

    @Test
    fun tracking_zeroCoverageWhenAimingAway() {
        val config = AimTrainerConfig(strafeDurationMs = 2_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(120) {
            engine.step(1f / 120f, awayRay())
        }
        val state = engine.current
        assertFalse(state.trackingOnTarget)
        assertEquals(0f, state.trackingCoveragePercent, 0.01f)
        assertEquals(0f, state.trackingOnTargetMs, 0.01f)
        assertEquals(0, state.score)
        assertEquals(0, state.combo)
        assertEquals(0f, state.kpm, 0.001f)
    }

    @Test
    fun tracking_partialCoverageMatchesOnTargetTime() {
        val config = AimTrainerConfig(strafeDurationMs = 2_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(60) {
            val target = engine.current.activeTargets.single()
            engine.step(1f / 120f, aimAt(target))
        }
        repeat(60) {
            engine.step(1f / 120f, awayRay())
        }
        val state = engine.current
        assertEquals(50f, state.trackingCoveragePercent, 0.2f)
        assertEquals(500f, state.trackingOnTargetMs, 2f)
        assertEquals(1_000f, state.trackingTotalMs, 2f)
        assertTrue(state.score > 0)
    }

    @Test
    fun tracking_sustainedCoverageBuildsComboAndScore() {
        val config = AimTrainerConfig(strafeDurationMs = 3_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(240) {
            val target = engine.current.activeTargets.single()
            engine.step(1f / 120f, aimAt(target))
        }
        val state = engine.current
        assertTrue(state.combo >= 1)
        assertTrue(state.maxCombo >= 1)
        assertTrue(state.comboMultiplier >= 1)
        assertTrue(state.score >= 180)
        assertEquals(100f, state.trackingCoveragePercent, 0.01f)
    }

    @Test
    fun tracking_fireOnTargetScoresWithoutRemovingTarget() {
        val config = AimTrainerConfig(strafeDurationMs = 2_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        val target = engine.current.activeTargets.single()
        engine.step(1f / 120f, aimAt(target))
        val afterHit = engine.fire(engine.current.elapsedMs)
        assertEquals(1, afterHit.hits)
        assertEquals(0, afterHit.misses)
        assertEquals(AimFeedbackKind.HIT, afterHit.lastFeedback?.kind)
        assertEquals(target.id, afterHit.activeTargets.single().id)
        assertTrue(afterHit.score >= 100)

        val scoreAfterHit = afterHit.score
        engine.step(1f / 120f, awayRay())
        val afterMiss = engine.fire(engine.current.elapsedMs)
        assertEquals(1, afterMiss.hits)
        assertEquals(1, afterMiss.misses)
        assertEquals(target.id, afterMiss.activeTargets.single().id)
        assertEquals(scoreAfterHit, afterMiss.score)
    }

    @Test
    fun tracking_reportTracksCoverageAndPersistsPersonalBest() {
        val config = AimTrainerConfig(strafeDurationMs = 1_000L)
        val engine = engine(config)

        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(120) {
            val target = engine.current.activeTargets.single()
            engine.step(1f / 120f, aimAt(target))
        }
        val first = engine.current
        assertEquals(AimTrainerStatus.COMPLETED, first.status)
        val firstReport = first.lastReport!!
        assertEquals(100f, firstReport.trackingCoveragePercent, 0.05f)
        assertEquals(100f, firstReport.personalBestTrackingPercent, 0.05f)
        assertEquals(100f, firstReport.personalBestTracking, 0.05f)
        assertEquals(100f, first.personalBestTrackingPercent, 0.05f)
        assertTrue(firstReport.score > 0)
        assertTrue(firstReport.hasData)

        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(120) {
            engine.step(1f / 120f, awayRay())
        }
        val second = engine.current
        val secondReport = second.lastReport!!
        assertEquals(0f, secondReport.trackingCoveragePercent, 0.05f)
        assertEquals(100f, secondReport.personalBestTrackingPercent, 0.05f)
        assertEquals(100f, second.personalBestTrackingPercent, 0.05f)
    }

    // ── Reaction Flash ───────────────────────────────────────────────────────

    @Test
    fun reaction_startsWaitingWithRandomizedDelayAndCrimsonCue() {
        val engine = engine()
        val start = engine.startDrill(AimDrillMode.REACTION_FLASH)
        assertEquals(AimTrainerStatus.RUNNING, start.status)
        assertEquals(ReactionPhase.WAITING, start.reactionPhase)
        assertTrue("delay ${start.reactionDelayMs}", start.reactionDelayMs in 1_200L..3_500L)
        assertEquals(start.reactionDelayMs, start.flashOnsetMs)
        assertEquals(CrosshairConfig.NEON_CRIMSON, start.flashColorArgb)
        assertTrue(start.flashIntensity > 0f)
        assertTrue(start.activeTargets.isEmpty())
        assertNull(start.lastReactionMs)
    }

    @Test
    fun reaction_delayIsReproducibleForSeed() {
        val delays = mutableSetOf<Long>()
        repeat(8) { i ->
            val seed = 1000L + i
            val a = engine(seed = seed).startDrill(AimDrillMode.REACTION_FLASH)
            val b = engine(seed = seed).startDrill(AimDrillMode.REACTION_FLASH)
            assertEquals(a.reactionDelayMs, b.reactionDelayMs)
            assertTrue(a.reactionDelayMs in 1_200L..3_500L)
            delays += a.reactionDelayMs
        }
        assertTrue("PRNG should vary reaction delays across seeds", delays.size > 1)
    }

    @Test
    fun reaction_transitionsToCyanFlashAfterDelay() {
        val engine = engine(seed = 2025L)
        val start = engine.startDrill(AimDrillMode.REACTION_FLASH)
        val delay = start.reactionDelayMs
        var previous = start
        var guard = 0
        while (engine.current.reactionPhase == ReactionPhase.WAITING && guard++ < 600) {
            previous = engine.current
            engine.step(1f / 120f, AimRay())
        }
        val flash = engine.current
        assertEquals(ReactionPhase.FLASH_ACTIVE, flash.reactionPhase)
        assertTrue(flash.isFlashActive)
        assertEquals(ReactionPhase.WAITING, previous.reactionPhase)
        assertTrue(previous.elapsedMs <= delay)
        assertEquals(delay, flash.flashOnsetMs)
        assertEquals(CrosshairConfig.NEON_CYAN, flash.flashColorArgb)
        assertTrue(flash.elapsedMs >= delay && flash.elapsedMs <= delay + 20L)
        assertTrue(flash.flashIntensity > 0f)
        assertEquals(CrosshairConfig.NEON_CRIMSON, start.flashColorArgb)
    }

    @Test
    fun reaction_fireBeforeFlashIsFalseStartWithPenalty() {
        val engine = engine(seed = 900L)
        val start = engine.startDrill(AimDrillMode.REACTION_FLASH)
        engine.step(0.4f, AimRay())
        val after = engine.fire(400L)
        assertEquals(0, after.hits)
        assertEquals(1, after.misses)
        assertEquals(1, after.falseStarts)
        assertEquals(0, after.score)
        assertEquals(AimFeedbackKind.FALSE_START, after.lastFeedback?.kind)
        assertTrue(after.shotOutcomes.last().falseStart)
        assertFalse(after.shotOutcomes.last().hit)
        assertEquals(ReactionPhase.WAITING, after.reactionPhase)
        assertEquals(CrosshairConfig.NEON_CRIMSON, after.flashColorArgb)
        assertTrue(after.flashOnsetMs!! >= 1600L)
        assertTrue(after.flashOnsetMs!! != start.flashOnsetMs)
    }

    @Test
    fun reaction_falseStartPenaltySubtractsFromExistingScore() {
        val config = AimTrainerConfig(
            reactionMinDelayMs = 300L,
            reactionMaxDelayMs = 300L,
            reactionDurationMs = 10_000L,
        )
        val engine = engine(config)
        engine.startDrill(AimDrillMode.REACTION_FLASH)
        val flash = stepUntil(engine) { it.reactionPhase == ReactionPhase.FLASH_ACTIVE }
        assertEquals(ReactionPhase.FLASH_ACTIVE, flash.reactionPhase)
        val onset = flash.flashOnsetMs!!
        assertEquals(300L, onset)

        val scored = engine.fire(onset + 250L)
        assertEquals(1, scored.hits)
        assertEquals(275, scored.score)
        assertEquals(ReactionPhase.WAITING, scored.reactionPhase)

        val penalized = engine.fire(onset + 260L)
        assertEquals(1, penalized.falseStarts)
        assertEquals(1, penalized.misses)
        assertEquals(200, penalized.score)
        assertEquals(AimFeedbackKind.FALSE_START, penalized.lastFeedback?.kind)
        assertEquals(ReactionPhase.WAITING, penalized.reactionPhase)
    }

    @Test
    fun reaction_validFireRecordsReactionTimeAndScores() {
        val config = AimTrainerConfig(
            reactionMinDelayMs = 1_000L,
            reactionMaxDelayMs = 1_000L,
        )
        val engine = engine(config)
        engine.startDrill(AimDrillMode.REACTION_FLASH)
        val flash = stepUntil(engine) { it.reactionPhase == ReactionPhase.FLASH_ACTIVE }
        val onset = flash.flashOnsetMs!!
        assertEquals(1_000L, onset)

        val after = engine.fire(onset + 220L)
        assertEquals(1, after.hits)
        assertEquals(0, after.misses)
        assertEquals(0, after.falseStarts)
        assertEquals(220L, after.lastReactionMs)
        assertEquals(listOf(220L), after.reactionTimesMs)
        assertEquals(AimFeedbackKind.REACTION, after.lastFeedback?.kind)
        assertEquals(220L, after.lastFeedback?.reactionTimeMs)
        assertEquals(284, after.score) // 200 base + (500 - 220) * 0.3
        assertEquals(1, after.combo)
        assertEquals(ReactionPhase.WAITING, after.reactionPhase)
        assertTrue(after.flashOnsetMs!! > after.elapsedMs)
        assertTrue(after.reactionDelayMs in 1_000L..1_000L)
    }

    @Test
    fun reaction_fastResponseScoresHigherThanSlowResponse() {
        val config = AimTrainerConfig(
            reactionMinDelayMs = 500L,
            reactionMaxDelayMs = 500L,
        )
        val fastEngine = engine(config, seed = 11L)
        val slowEngine = engine(config, seed = 11L)
        fastEngine.startDrill(AimDrillMode.REACTION_FLASH)
        slowEngine.startDrill(AimDrillMode.REACTION_FLASH)
        val fastFlash = stepUntil(fastEngine) { it.reactionPhase == ReactionPhase.FLASH_ACTIVE }
        val slowFlash = stepUntil(slowEngine) { it.reactionPhase == ReactionPhase.FLASH_ACTIVE }

        val fast = fastEngine.fire(fastFlash.flashOnsetMs!! + 150L)
        val slow = slowEngine.fire(slowFlash.flashOnsetMs!! + 450L)
        assertEquals(150L, fast.lastReactionMs)
        assertEquals(450L, slow.lastReactionMs)
        assertEquals(305, fast.score)
        assertEquals(215, slow.score)
        assertTrue(fast.score > slow.score)
    }

    @Test
    fun reaction_timeoutRegistersMissAndRearmsTrial() {
        val config = AimTrainerConfig(
            reactionMinDelayMs = 400L,
            reactionMaxDelayMs = 400L,
            reactionWindowMs = 500L,
            reactionDurationMs = 5_000L,
        )
        val engine = engine(config)
        engine.startDrill(AimDrillMode.REACTION_FLASH)
        val flash = stepUntil(engine) { it.reactionPhase == ReactionPhase.FLASH_ACTIVE }
        assertEquals(ReactionPhase.FLASH_ACTIVE, flash.reactionPhase)
        assertEquals(400L, flash.flashOnsetMs)

        engine.step(0.5f, AimRay())
        val after = engine.current
        assertEquals(0, after.hits)
        assertEquals(1, after.misses)
        assertEquals(0, after.combo)
        assertEquals(0, after.score)
        assertEquals(AimFeedbackKind.REACTION_TIMEOUT, after.lastFeedback?.kind)
        assertEquals(ReactionPhase.WAITING, after.reactionPhase)
        assertTrue(after.flashOnsetMs!! > after.elapsedMs)
        assertEquals(CrosshairConfig.NEON_CRIMSON, after.flashColorArgb)
    }

    @Test
    fun reaction_reportAggregatesMeanAndBestReactionTimes() {
        val config = AimTrainerConfig(
            reactionMinDelayMs = 1_000L,
            reactionMaxDelayMs = 1_000L,
            reactionDurationMs = 8_000L,
        )
        val engine = engine(config)
        engine.startDrill(AimDrillMode.REACTION_FLASH)

        val firstFlash = stepUntil(engine) { it.reactionPhase == ReactionPhase.FLASH_ACTIVE }
        engine.fire(firstFlash.flashOnsetMs!! + 250L)

        val secondFlash = stepUntil(engine) { it.reactionPhase == ReactionPhase.FLASH_ACTIVE }
        engine.fire(secondFlash.flashOnsetMs!! + 350L)

        val report = engine.finishDrill()!!
        assertEquals(AimDrillMode.REACTION_FLASH, report.mode)
        assertEquals(2, report.hits)
        assertEquals(0, report.misses)
        assertEquals(100f, report.accuracyPercent, 1e-4f)
        assertEquals(300f, report.meanReactionMs, 1e-3f)
        assertEquals(250f, report.bestReactionMs, 1e-3f)
        assertEquals(300f, report.meanTimeToKillMs, 1e-3f)
        assertEquals(300f, report.medianTimeToKillMs, 1e-3f)
        assertEquals(350f, report.p95TimeToKillMs, 1e-3f)
        assertEquals(300f, report.meanReactionMs, 1e-3f)
        assertEquals(0f, report.meanAngularErrorDeg, 0f)
        assertEquals(AimRank.fromScore(report.score), report.rank)
        assertEquals(report.rank, report.rankBadge)
        assertEquals(2, engine.current.reactionTimesMs.size)
    }

    @Test
    fun reaction_stepThroughWaitingStaysWaitingUntilDelay() {
        val config = AimTrainerConfig(
            reactionMinDelayMs = 2_000L,
            reactionMaxDelayMs = 2_000L,
            reactionDurationMs = 5_000L,
        )
        val engine = engine(config)
        engine.startDrill(AimDrillMode.REACTION_FLASH)
        engine.step(1.0f, AimRay())
        assertEquals(AimTrainerStatus.RUNNING, engine.current.status)
        assertEquals(ReactionPhase.WAITING, engine.current.reactionPhase)
        assertEquals(CrosshairConfig.NEON_CRIMSON, engine.current.flashColorArgb)
        engine.step(1.0f, AimRay())
        assertEquals(ReactionPhase.FLASH_ACTIVE, engine.current.reactionPhase)
        assertEquals(CrosshairConfig.NEON_CYAN, engine.current.flashColorArgb)
    }

    // ── Reports & analytics ──────────────────────────────────────────────────

    @Test
    fun report_computesAccuracyKpmAndRankAfterHitsAndMiss() {
        val config = AimTrainerConfig(gridshotDurationMs = 1_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        repeat(4) {
            val target = engine.current.activeTargets.maxByOrNull { it.spawnedAtMs }!!
            engine.step(0.1f, aimAt(target))
            engine.fire(engine.current.elapsedMs)
        }
        engine.step(0.1f, awayRay())
        engine.fire(engine.current.elapsedMs)

        val report = engine.finishDrill()!!
        assertEquals(500L, report.elapsedMs)
        assertEquals(1_000L, report.durationMs)
        assertEquals(4, report.hits)
        assertEquals(1, report.misses)
        assertEquals(5, report.shots)
        assertEquals(80f, report.accuracyPercent, 1e-3f)
        assertEquals(480f, report.kpm, 1e-2f)
        assertEquals(100f, report.meanTimeToKillMs, 0.1f)
        assertEquals(100f, report.medianTimeToKillMs, 0.1f)
        assertEquals(100f, report.p95TimeToKillMs, 0.1f)
        assertTrue(report.meanAngularErrorDeg > 1f)
        assertEquals(400, report.score)
        assertEquals(AimRank.BRONZE, report.rank)
        assertEquals(0f, report.trackingCoveragePercent, 0f)
        assertEquals(0f, report.meanReactionMs, 0f)
        assertEquals(0f, report.bestReactionMs, 0f)
        assertEquals(0, report.overshoots)
        assertEquals(0, report.falseStarts)
        assertEquals(4, report.maxCombo)
        assertTrue(report.hasData)
    }

    @Test
    fun report_computesMeanMedianAndP95Ttk() {
        val config = AimTrainerConfig(gridshotDurationMs = 10_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        val steps = listOf(0.1f, 0.15f, 0.2f, 0.4f, 1.0f)
        steps.forEach { dt ->
            val target = engine.current.activeTargets.maxByOrNull { it.spawnedAtMs }!!
            engine.step(dt, aimAt(target))
            engine.fire(engine.current.elapsedMs)
        }
        val report = engine.finishDrill()!!
        assertEquals(5, report.hits)
        assertEquals(370f, report.meanTimeToKillMs, 0.5f)
        assertEquals(200f, report.medianTimeToKillMs, 0.5f)
        assertEquals(1_000f, report.p95TimeToKillMs, 0.5f)
        assertEquals(1_850L, report.elapsedMs)
        assertEquals(5f * 60_000f / 1_850f, report.kpm, 0.05f)
    }

    @Test
    fun report_evenSampleMedianAveragesTwoMiddleValues() {
        val config = AimTrainerConfig(gridshotDurationMs = 5_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.GRIDSHOT_3)
        val target = engine.current.activeTargets.first()
        engine.step(0.1f, aimAt(target))
        engine.fire(engine.current.elapsedMs)
        val next = engine.current.activeTargets.maxByOrNull { it.spawnedAtMs }!!
        engine.step(0.3f, aimAt(next))
        engine.fire(engine.current.elapsedMs)

        val report = engine.finishDrill()!!
        assertEquals(2, report.hits)
        assertEquals(200f, report.meanTimeToKillMs, 0.5f)
        assertEquals(200f, report.medianTimeToKillMs, 0.5f)
        assertEquals(300f, report.p95TimeToKillMs, 0.5f)
    }

    @Test
    fun report_emptyEarlyFinishIsSafeAndZeroed() {
        val engine = engine()
        engine.startDrill(AimDrillMode.MICROFLICK_PRECISION)
        val report = engine.finishDrill()
        assertNotNull(report)
        report!!
        assertEquals(0, report.hits)
        assertEquals(0, report.misses)
        assertEquals(0, report.score)
        assertEquals(0f, report.accuracyPercent, 0f)
        assertEquals(0f, report.kpm, 0f)
        assertEquals(0f, report.meanTimeToKillMs, 0f)
        assertEquals(0f, report.medianTimeToKillMs, 0f)
        assertEquals(0f, report.p95TimeToKillMs, 0f)
        assertEquals(0f, report.meanAngularErrorDeg, 0f)
        assertEquals(0f, report.trackingCoveragePercent, 0f)
        assertEquals(AimRank.BRONZE, report.rank)
        assertFalse(report.hasData)
        assertEquals(report, engine.finishDrill())
    }

    @Test
    fun report_negativeScoreRankClampsToBronze() {
        val config = AimTrainerConfig(
            reactionMinDelayMs = 300L,
            reactionMaxDelayMs = 300L,
            falseStartPenalty = 500,
            reactionDurationMs = 5_000L,
        )
        val engine = engine(config)
        engine.startDrill(AimDrillMode.REACTION_FLASH)
        engine.fire(100L)
        val report = engine.finishDrill()!!
        assertEquals(0, report.score)
        assertEquals(AimRank.BRONZE, report.rank)
    }

    @Test
    fun state_liveDerivedMetricsMatchCounters() {
        val config = AimTrainerConfig(strafeDurationMs = 2_000L)
        val engine = engine(config)
        engine.startDrill(AimDrillMode.STRAFE_TRACKING)
        repeat(120) {
            val target = engine.current.activeTargets.single()
            engine.step(1f / 120f, aimAt(target))
        }
        engine.fire(engine.current.elapsedMs)
        val state = engine.current
        assertEquals(state.hits + state.misses, state.shots)
        assertEquals(100f, state.accuracyPercent, 0.01f)
        assertEquals(state.hits * 60_000f / state.elapsedMs.coerceAtLeast(1L), state.kpm, 0.01f)
        assertEquals(0.5f, state.progress, 0.01f)
        assertTrue(abs(state.remainingMs - 1_000L) <= 2L)
    }

    @Test
    fun geometry_hasNoNaNForExtremeInputs() {
        val weird = AimGeometry.aimDirection(720f, -450f)
        assertTrue(weird.isFinite())
        assertEquals(1f, weird.length(), 1e-4f)
        val target = AimTarget(id = 1L, yawDeg = 0f, pitchDeg = 0f, angularRadiusDeg = 1f)
        assertEquals(0f, AimGeometry.angularDistanceDeg(AimVec3.ZERO, AimVec3.ZERO), 0f)
        assertNull(target.intersectionDistance(AimRay(AimVec3.ZERO, AimVec3.ZERO)))
        assertTrue(sqrt(target.position.x * target.position.x + target.position.z * target.position.z) > 0f)
        assertTrue(PI > 3.0)
    }
}
