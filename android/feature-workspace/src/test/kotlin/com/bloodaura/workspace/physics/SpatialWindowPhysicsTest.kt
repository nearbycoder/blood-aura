package com.bloodaura.workspace.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit coverage for the 6DoF spatial window physics engine:
 *  - constructor/body kinematics,
 *  - 72 / 90 / 120 Hz fixed-step timing and substepping,
 *  - exponential air drag on throws,
 *  - orbital angular-momentum flicks around the user's 360° ring (with wrap),
 *  - soft elastic comfort bounds (`z > -0.6 m` and `z < -4.5 m` forbidden),
 *  - flick-velocity park / close gesture thresholds,
 *  - automatic sleep and awake-body filtering.
 */
class SpatialWindowPhysicsTest {

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertEquals(expected.toDouble(), actual.toDouble(), tolerance.toDouble())
    }

    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw AssertionError(
                "Expected ${T::class.java.simpleName} but got ${error::class.java.simpleName}: ${error.message}",
                error,
            )
        }
        throw AssertionError("Expected ${T::class.java.simpleName} to be thrown")
    }

    private fun freeMotionConfig(
        refreshRateHz: Int = 90,
        nearZ: Float = SpatialWindowPhysicsConfig.DEFAULT_NEAR_COMFORT_Z,
        farZ: Float = SpatialWindowPhysicsConfig.DEFAULT_FAR_COMFORT_Z,
        spring: Float = 60f,
        damping: Float = 10f,
        restitution: Float = 0.55f,
    ): SpatialWindowPhysicsConfig = SpatialWindowPhysicsConfig(
        refreshRateHz = refreshRateHz,
        linearDragPerSecond = 0f,
        angularDragPerSecond = 0f,
        nearComfortZ = nearZ,
        farComfortZ = farZ,
        boundaryStiffness = spring,
        boundaryDamping = damping,
        restitution = restitution,
    )

    // ── 1. Body model ───────────────────────────────────────────────────────

    @Test
    fun bodyConstructor_hasRequiredFieldOrderDefaultsAndKinematics() {
        // Positional construction matching the documented field order.
        val positional = WindowPhysicsBody(
            "win-1", 1f, 2f, -2f, 3f, 4f, 5f, 10f, 20f, 30f, true,
        )
        assertEquals("win-1", positional.windowId)
        assertClose(1f, positional.x, 0f)
        assertClose(2f, positional.y, 0f)
        assertClose(-2f, positional.z, 0f)
        assertClose(3f, positional.vx, 0f)
        assertClose(4f, positional.vy, 0f)
        assertClose(5f, positional.vz, 0f)
        assertClose(10f, positional.yawDeg, 0f)
        assertClose(20f, positional.angularVelDeg, 0f)
        assertClose(30f, positional.curveDeg, 0f)
        assertTrue(positional.sleeping)

        val defaults = WindowPhysicsBody("win-2")
        assertClose(0f, defaults.x, 0f)
        assertClose(0f, defaults.y, 0f)
        assertClose(WindowPhysicsBody.DEFAULT_Z, defaults.z, 0f)
        assertClose(-2.1f, defaults.z, 0f)
        assertClose(0f, defaults.vx, 0f)
        assertClose(0f, defaults.vy, 0f)
        assertClose(0f, defaults.vz, 0f)
        assertClose(0f, defaults.yawDeg, 0f)
        assertClose(0f, defaults.angularVelDeg, 0f)
        assertClose(WindowPhysicsBody.DEFAULT_CURVE_DEG, defaults.curveDeg, 0f)
        assertClose(24f, defaults.curveDeg, 0f)
        assertFalse(defaults.sleeping)
        assertFalse(defaults.isMoving)

        val moving = WindowPhysicsBody(
            "win-3", x = 1f, y = 2f, z = -2f, vx = 3f, vy = 4f, vz = 0f, angularVelDeg = -45f,
        )
        assertClose(5f, moving.linearSpeed, 1e-5f)
        assertClose(5f, moving.speedMetersPerSecond, 1e-5f)
        assertClose(45f, moving.angularSpeedDeg, 1e-5f)
        assertClose(sqrt(5f), moving.horizontalRadiusMeters, 1e-5f)
        assertClose(
            Math.toDegrees(kotlin.math.atan2(1.0, 2.0)).toFloat(),
            moving.azimuthDeg,
            1e-3f,
        )
        assertClose(0f, WindowPhysicsBody("front", z = -2.1f).azimuthDeg, 1e-3f)
        assertTrue(moving.isMoving)
    }

    // ── 2. Timing: 72 / 90 / 120 Hz + substepping ──────────────────────────

    @Test
    fun config_supports72_90_120HzWithExactFixedTimesteps() {
        assertEquals(listOf(72, 90, 120), SpatialWindowPhysicsConfig.SUPPORTED_STEP_RATES_HZ)
        assertEquals(
            listOf(72, 90, 120),
            SpatialWindowPhysicsEngine.SUPPORTED_STEP_RATES_HZ,
        )

        val defaultConfig = SpatialWindowPhysicsConfig()
        assertEquals(90, defaultConfig.refreshRateHz)
        assertClose(-0.6f, defaultConfig.nearComfortZ, 0f)
        assertClose(-4.5f, defaultConfig.farComfortZ, 0f)
        assertClose(-0.6f, SpatialWindowPhysicsConfig.DEFAULT_NEAR_COMFORT_Z, 0f)
        assertClose(-4.5f, SpatialWindowPhysicsConfig.DEFAULT_FAR_COMFORT_Z, 0f)
        assertClose(1.6f, defaultConfig.parkFlickSpeed, 0f)
        assertClose(3.2f, defaultConfig.closeFlickSpeed, 0f)

        for (hz in listOf(72, 90, 120)) {
            val engine = SpatialWindowPhysicsEngine(
                SpatialWindowPhysicsConfig(
                    refreshRateHz = hz,
                    linearDragPerSecond = 0f,
                    angularDragPerSecond = 0f,
                ),
            )
            assertEquals(hz, engine.refreshRateHz)
            assertClose(1f / hz.toFloat(), engine.fixedDeltaSeconds, 1e-7f)

            engine.addWindow(WindowPhysicsBody("w-$hz", z = -2.5f, vx = 1f, vy = 0.5f))
            val after = engine.step().single()
            assertClose(1f / hz.toFloat(), after.x, 1e-6f)
            assertClose(0.5f / hz.toFloat(), after.y, 1e-6f)
            assertClose(-2.5f, after.z, 1e-6f)
            assertFalse(after.sleeping)
        }
    }

    @Test
    fun step_substepsLargeFrameDeltasAndKeepsAccurateDuration() {
        // At 90 Hz a 1/72 s frame needs two substeps, but with zero drag the
        // exact elapsed time must still be integrated.
        val engine = SpatialWindowPhysicsEngine(
            freeMotionConfig(refreshRateHz = 90),
        )
        engine.addWindow(WindowPhysicsBody("sub", z = -2.5f, vx = 1f, vy = -0.25f))
        val afterFrame = engine.step(1f / 72f).single()
        assertClose(1f / 72f, afterFrame.x, 1e-5f)
        assertClose(-0.25f / 72f, afterFrame.y, 1e-5f)

        val at120 = SpatialWindowPhysicsEngine(freeMotionConfig(refreshRateHz = 120))
        at120.addWindow(WindowPhysicsBody("sub", z = -2.5f, vx = 2f))
        val afterHalfSecond = at120.step(0.5f).single()
        assertClose(1f, afterHalfSecond.x, 1e-4f)

        // Zero delta is a no-op; invalid deltas are rejected.
        val before = at120.body("sub")!!
        at120.step(0f)
        assertEquals(before, at120.body("sub"))
        expectThrows<IllegalArgumentException> { at120.step(-1f / 90f) }
        expectThrows<IllegalArgumentException> { at120.step(Float.NaN) }
        expectThrows<IllegalArgumentException> { at120.step(Float.POSITIVE_INFINITY) }
    }

    @Test
    fun config_rejectsUnsupportedRatesAndInvalidParameters() {
        expectThrows<IllegalArgumentException> { SpatialWindowPhysicsConfig(refreshRateHz = 60) }
        expectThrows<IllegalArgumentException> { SpatialWindowPhysicsConfig(refreshRateHz = 144) }
        expectThrows<IllegalArgumentException> { SpatialWindowPhysicsConfig(refreshRateHz = 0) }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(nearComfortZ = -4.5f, farComfortZ = -0.6f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(nearComfortZ = -2f, farComfortZ = -2f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(linearDragPerSecond = -0.1f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(angularDragPerSecond = Float.NaN)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(boundaryStiffness = -1f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(boundaryDamping = -1f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(restitution = 1.2f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(sleepLinearEpsilon = 0f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(sleepAngularEpsilon = 0f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(parkFlickSpeed = 0f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(parkFlickSpeed = 2f, closeFlickSpeed = 2f)
        }
        expectThrows<IllegalArgumentException> {
            SpatialWindowPhysicsConfig(parkFlickSpeed = 2f, closeFlickSpeed = 1f)
        }
    }

    // ── 3. Throw inertia + exponential air drag ─────────────────────────────

    @Test
    fun linearThrow_decaysExponentiallyAtClosedFormDragRate() {
        val drag = 0.5f
        val engine = SpatialWindowPhysicsEngine(
            SpatialWindowPhysicsConfig(
                refreshRateHz = 90,
                linearDragPerSecond = drag,
                angularDragPerSecond = 0f,
            ),
        )
        val initialSpeed = 4f
        engine.addWindow(
            WindowPhysicsBody("throw", x = 0f, y = 0f, z = -2.5f, vx = initialSpeed),
        )

        val seconds = 0.5f
        val steps = 45 // 45 * (1/90) = 0.5 s
        repeat(steps) { engine.step() }

        val after = engine.body("throw")!!
        val expectedVx = initialSpeed * exp(-drag * seconds)
        // One-step lag of symmetric semi-implicit integration: each step
        // retreats vx by exp(-drag·dt) before integrating x.
        val dt = 1f / 90f
        val decayPerStep = exp(-drag * dt)
        val expectedX = initialSpeed * dt * decayPerStep *
            (1f - exp(-drag * steps * dt)) / (1f - decayPerStep)

        assertClose(expectedVx, after.vx, 2e-3f)
        assertClose(expectedX, after.x, 2e-3f)
        assertClose(
            initialSpeed * (1f - exp(-drag * seconds)) / drag,
            after.x,
            6e-3f, // within 0.35% of continuous closed form
        )
        assertClose(0f, after.vy, 0f)
        assertClose(0f, after.vz, 0f)
        assertClose(0f, after.y, 0f)
        assertClose(-2.5f, after.z, 0f)
        assertFalse(after.sleeping)
        assertEquals(WindowPhysicsBody.DEFAULT_CURVE_DEG, after.curveDeg, 0f)
    }

    @Test
    fun zeroDrag_movesAtConstantVelocityAndPreservesOrientation() {
        val engine = SpatialWindowPhysicsEngine(freeMotionConfig())
        engine.addWindow(
            WindowPhysicsBody(
                "ballistic",
                x = -0.2f,
                y = 0.3f,
                z = -2.2f,
                vx = 1.5f,
                vy = -0.4f,
                vz = -0.6f,
                yawDeg = 12f,
                angularVelDeg = 0f,
                curveDeg = 32f,
            ),
        )
        repeat(90) { engine.step() }

        val after = engine.body("ballistic")!!
        assertClose(-0.2f + 1.5f, after.x, 1e-3f)
        assertClose(0.3f - 0.4f, after.y, 1e-3f)
        assertClose(-2.2f - 0.6f, after.z, 1e-3f)
        assertClose(1.5f, after.vx, 1e-4f)
        assertClose(-0.4f, after.vy, 1e-4f)
        assertClose(-0.6f, after.vz, 1e-4f)
        assertClose(12f, after.yawDeg, 0f)
        assertClose(32f, after.curveDeg, 0f)
        assertFalse(after.sleeping)
    }

    @Test
    fun dragIsIsotropicAcrossAllThreeAxes() {
        val engine = SpatialWindowPhysicsEngine(
            SpatialWindowPhysicsConfig(
                linearDragPerSecond = 2f,
                angularDragPerSecond = 0f,
                refreshRateHz = 90,
            ),
        )
        engine.addWindow(
            WindowPhysicsBody("iso", z = -2.5f, vx = 1f, vy = 1f, vz = -1f),
        )
        repeat(90) { engine.step() } // 1 second
        val after = engine.body("iso")!!
        val decay = exp(-2f)
        assertClose(decay, after.vx, 2e-3f)
        assertClose(decay, after.vy, 2e-3f)
        assertClose(-decay, after.vz, 2e-3f)
    }

    // ── 4. Orbital flick around the 360° ring ───────────────────────────────

    @Test
    fun orbitalFlick_rotatesAroundUserKeepingRadiusAndFacingUser() {
        val radius = 2.1f
        val engine = SpatialWindowPhysicsEngine(freeMotionConfig(refreshRateHz = 90))
        engine.addWindow(
            WindowPhysicsBody(
                "orbit",
                x = 0f,
                y = 0.2f,
                z = -radius,
                yawDeg = 0f,
                angularVelDeg = 15f, // 15° over one second
            ),
        )

        val after = engine.step(1f).single()
        val angleRad = Math.toRadians(15.0)
        assertClose((radius * sin(angleRad)).toFloat(), after.x, 2e-3f)
        assertClose((-radius * cos(angleRad)).toFloat(), after.z, 2e-3f)
        assertClose(radius, after.horizontalRadiusMeters, 2e-3f)
        assertClose(15f, after.yawDeg, 2e-3f)
        assertClose(0.2f, after.y, 0f)
        assertClose(15f, after.angularVelDeg, 0f)
        assertClose(0f, after.linearSpeed, 0f)
        // Still far outside the face comfort plane, so no boundary response.
        assertTrue(after.z < -0.6f)
        assertFalse(after.sleeping)
    }

    @Test
    fun orbitalFlick_negativeAngularVelocityOrbitsOppositeDirection() {
        val radius = 2.1f
        val engine = SpatialWindowPhysicsEngine(freeMotionConfig(refreshRateHz = 90))
        engine.addWindow(
            WindowPhysicsBody("orbit-neg", z = -radius, yawDeg = 0f, angularVelDeg = -15f),
        )
        val after = engine.step(1f).single()
        val angleRad = Math.toRadians(-15.0)
        assertClose((radius * sin(angleRad)).toFloat(), after.x, 2e-3f)
        assertClose((-radius * cos(angleRad)).toFloat(), after.z, 2e-3f)
        assertClose(-15f, after.yawDeg, 2e-3f)
        assertClose(radius, after.horizontalRadiusMeters, 2e-3f)
    }

    @Test
    fun orbitalFlick_angularMomentumDecaysExponentiallyUnderAngularDrag() {
        val angularDrag = 1.1f
        val initialAngularVel = 90f
        val hz = 90
        val engine = SpatialWindowPhysicsEngine(
            SpatialWindowPhysicsConfig(
                refreshRateHz = hz,
                linearDragPerSecond = 0f,
                angularDragPerSecond = angularDrag,
            ),
        )
        engine.addWindow(
            WindowPhysicsBody("spin", z = -2.1f, angularVelDeg = initialAngularVel),
        )

        val after = engine.step().single()
        val expectedAngularVel = initialAngularVel * exp(-angularDrag / hz)
        val expectedDeltaYaw = expectedAngularVel / hz
        val angleRad = Math.toRadians(expectedDeltaYaw.toDouble())

        assertClose(expectedAngularVel, after.angularVelDeg, 1e-3f)
        assertClose(expectedDeltaYaw, after.yawDeg, 1e-3f)
        assertClose((2.1f * sin(angleRad)).toFloat(), after.x, 1e-3f)
        assertClose((-2.1f * cos(angleRad)).toFloat(), after.z, 1e-3f)
    }

    @Test
    fun orbitalFlick_wrapsAcross360DegreesAndContinuousOrbit() {
        // Relax the near comfort plane for this test so the full 360° ring can
        // be traversed without the face boundary clipping the orbit.
        val radius = 2.1f
        val startYaw = 170f
        val startRad = Math.toRadians(startYaw.toDouble())
        val engine = SpatialWindowPhysicsEngine(
            freeMotionConfig(refreshRateHz = 90, nearZ = 2.5f, farZ = -4.5f),
        )
        engine.addWindow(
            WindowPhysicsBody(
                "wrap",
                x = (radius * sin(startRad)).toFloat(),
                z = (-radius * cos(startRad)).toFloat(),
                yawDeg = startYaw,
                angularVelDeg = 20f, // +20° -> 190° == -170°
            ),
        )

        val after = engine.step(1f).single()
        val endRad = Math.toRadians(190.0)
        assertClose(-170f, after.yawDeg, 2e-3f)
        assertClose((radius * sin(endRad)).toFloat(), after.x, 3e-3f)
        assertClose((-radius * cos(endRad)).toFloat(), after.z, 3e-3f)
        assertClose(radius, after.horizontalRadiusMeters, 3e-3f)
        assertTrue(after.z in -4.5f..2.5f)
    }

    @Test
    fun normalizeYawDegrees_wrapsIntoHalfOpenRange() {
        assertClose(0f, SpatialWindowPhysicsEngine.normalizeYawDegrees(0f), 0f)
        assertClose(10f, SpatialWindowPhysicsEngine.normalizeYawDegrees(370f), 0f)
        assertClose(-10f, SpatialWindowPhysicsEngine.normalizeYawDegrees(-370f), 0f)
        assertClose(0f, SpatialWindowPhysicsEngine.normalizeYawDegrees(360f), 0f)
        assertClose(0f, SpatialWindowPhysicsEngine.normalizeYawDegrees(-360f), 0f)
        assertClose(0f, SpatialWindowPhysicsEngine.normalizeYawDegrees(720f), 0f)
        assertClose(-180f, SpatialWindowPhysicsEngine.normalizeYawDegrees(180f), 0f)
        assertClose(-180f, SpatialWindowPhysicsEngine.normalizeYawDegrees(-180f), 0f)
        assertClose(179f, SpatialWindowPhysicsEngine.normalizeYawDegrees(-181f), 0f)
        assertClose(-179f, SpatialWindowPhysicsEngine.normalizeYawDegrees(181f), 0f)
        assertClose(-180f, SpatialWindowPhysicsEngine.normalizeYawDegrees(540f), 0f)
        assertClose(0f, SpatialWindowPhysicsEngine.normalizeYawDegrees(Float.NaN), 0f)
        assertClose(0f, SpatialWindowPhysicsEngine.normalizeYawDegrees(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun orbitalFlick_leavesAlreadyWrappedYawAndCurveUntouchedWhenNoAngularVelocity() {
        val engine = SpatialWindowPhysicsEngine(freeMotionConfig())
        engine.addWindow(
            WindowPhysicsBody("still", z = -2.2f, yawDeg = -45f, curveDeg = 28f, vx = 0.5f),
        )
        val after = engine.step().single()
        assertClose(-45f, after.yawDeg, 0f)
        assertClose(28f, after.curveDeg, 0f)
    }

    // ── 5. Elastic comfort bounds ───────────────────────────────────────────

    @Test
    fun nearBoundary_clampsAtFacePlaneAndBouncesAway() {
        val engine = SpatialWindowPhysicsEngine()
        engine.addWindow(WindowPhysicsBody("near", z = -0.65f, vz = 6f))
        val first = engine.step().single()

        assertClose(-0.6f, first.z, 1e-5f)
        assertTrue("must bounce away from face, vz=${first.vz}", first.vz < 0f)
        assertTrue("elastic bounce loses energy", kotlin.math.abs(first.vz) < 6f)
        assertFalse(first.sleeping)

        var body = first
        repeat(700) {
            engine.step()
            body = engine.body("near")!!
            assertTrue("z=${body.z} must stay <= -0.6", body.z <= -0.6f + 1e-5f)
            assertTrue("z=${body.z} must stay >= -4.5", body.z >= -4.5f - 1e-5f)
        }
        assertTrue("should eventually sleep after bouncing", body.sleeping)
        assertTrue(body.z in -4.5f..-0.6f)
    }

    @Test
    fun farBoundary_clampsAtReachLimitAndBouncesBack() {
        val engine = SpatialWindowPhysicsEngine()
        engine.addWindow(WindowPhysicsBody("far", z = -4.43f, vz = -8f))
        val first = engine.step().single()

        assertClose(-4.5f, first.z, 1e-5f)
        assertTrue("must bounce back from far wall, vz=${first.vz}", first.vz > 0f)
        assertTrue(kotlin.math.abs(first.vz) < 8f)

        var body = first
        repeat(700) {
            engine.step()
            body = engine.body("far")!!
            assertTrue("z=${body.z} must stay <= -0.6", body.z <= -0.6f + 1e-5f)
            assertTrue("z=${body.z} must stay >= -4.5", body.z >= -4.5f - 1e-5f)
        }
        assertTrue(body.sleeping)
        assertTrue(body.z in -4.5f..-0.6f)
    }

    @Test
    fun comfortBounds_repelBodiesStartingOutsideTheComfortVolume() {
        val nearEngine = SpatialWindowPhysicsEngine()
        nearEngine.addWindow(WindowPhysicsBody("in-face", z = 0.4f))
        val clampedNear = nearEngine.step().single()
        assertClose(-0.6f, clampedNear.z, 1e-5f)
        assertTrue(clampedNear.vz < 0f)
        assertFalse(clampedNear.sleeping)

        repeat(40) {
            nearEngine.step()
            val body = nearEngine.body("in-face")!!
            assertTrue(body.z <= -0.6f + 1e-5f)
            assertTrue(body.z >= -4.5f - 1e-5f)
        }
        assertTrue(nearEngine.body("in-face")!!.z < -0.65f)

        val farEngine = SpatialWindowPhysicsEngine()
        farEngine.addWindow(WindowPhysicsBody("unreachable", z = -6f))
        val clampedFar = farEngine.step().single()
        assertClose(-4.5f, clampedFar.z, 1e-5f)
        assertTrue(clampedFar.vz > 0f)
        repeat(40) {
            farEngine.step()
            val body = farEngine.body("unreachable")!!
            assertTrue(body.z >= -4.5f - 1e-5f)
            assertTrue(body.z <= -0.6f + 1e-5f)
        }
        assertTrue(farEngine.body("unreachable")!!.z > -4.45f)
    }

    @Test
    fun elasticBounds_applyConfiguredRestitutionExactlyAtBothWalls() {
        val nearConfig = freeMotionConfig(
            refreshRateHz = 90,
            spring = 0f,
            damping = 0f,
            restitution = 0.5f,
        )
        val nearEngine = SpatialWindowPhysicsEngine(nearConfig)
        nearEngine.addWindow(WindowPhysicsBody("near", z = -0.62f, vz = 2f))
        val nearBounce = nearEngine.step().single()
        assertClose(-0.6f, nearBounce.z, 1e-5f)
        assertClose(-1f, nearBounce.vz, 1e-4f)
        assertFalse(nearBounce.sleeping)

        val farEngine = SpatialWindowPhysicsEngine(nearConfig)
        farEngine.addWindow(WindowPhysicsBody("far", z = -4.49f, vz = -2f))
        val farBounce = farEngine.step().single()
        assertClose(-4.5f, farBounce.z, 1e-5f)
        assertClose(1f, farBounce.vz, 1e-4f)
        assertFalse(farBounce.sleeping)
    }

    @Test
    fun softSpring_cushionsBoundaryImpactBeforeElasticRebound() {
        val base = freeMotionConfig(
            refreshRateHz = 90,
            spring = 60f,
            damping = 10f,
            restitution = 0.55f,
        )
        val withSpring = SpatialWindowPhysicsEngine(base)
        withSpring.addWindow(WindowPhysicsBody("spring", z = -0.65f, vz = 6f))
        val springAfter = withSpring.step().single()

        val hard = SpatialWindowPhysicsEngine(base.copy(boundaryStiffness = 0f, boundaryDamping = 0f))
        hard.addWindow(WindowPhysicsBody("hard", z = -0.65f, vz = 6f))
        val hardAfter = hard.step().single()

        // Hard-wall rebound keeps restitution * incoming speed (3.3 m/s).
        assertClose(-3.3f, hardAfter.vz, 1e-4f)
        // Soft spring + damper removes extra momentum before restitution (≈ -2.93 m/s).
        assertClose(-((6f - 61f / 90f) * 0.55f), springAfter.vz, 1e-3f)
        assertTrue(kotlin.math.abs(springAfter.vz) < kotlin.math.abs(hardAfter.vz))
        assertTrue(springAfter.vz < 0f)
        assertClose(-0.6f, springAfter.z, 1e-5f)
        assertClose(-0.6f, hardAfter.z, 1e-5f)
    }

    @Test
    fun inelasticBoundary_stopsAtWallAndGoesToSleep() {
        val engine = SpatialWindowPhysicsEngine(
            freeMotionConfig(refreshRateHz = 90, spring = 0f, damping = 0f, restitution = 0f),
        )
        engine.addWindow(WindowPhysicsBody("thud", z = -0.6f, vz = 2f))
        val after = engine.step().single()
        assertClose(-0.6f, after.z, 1e-5f)
        assertClose(0f, after.vz, 0f)
        assertTrue(after.sleeping)
    }

    @Test
    fun fastThrowsAtAllRates_neverTunnelOutsideComfortBoundsAndEventuallySleep() {
        for (hz in listOf(72, 90, 120)) {
            val engine = SpatialWindowPhysicsEngine(
                SpatialWindowPhysicsConfig(refreshRateHz = hz),
            )
            engine.addWindow(
                WindowPhysicsBody(
                    "bounce-$hz",
                    z = -2.5f,
                    vx = 3f,
                    vy = 0.4f,
                    vz = -40f,
                    angularVelDeg = 120f,
                ),
            )

            var steps = 0
            var body = engine.body("bounce-$hz")!!
            while (!body.sleeping && steps < 3000) {
                engine.step()
                steps++
                body = engine.body("bounce-$hz")!!
                assertTrue(
                    "rate $hz step $steps z=${body.z} escaped near bound",
                    body.z <= -0.6f + 1e-5f,
                )
                assertTrue(
                    "rate $hz step $steps z=${body.z} escaped far bound",
                    body.z >= -4.5f - 1e-5f,
                )
            }
            assertTrue("rate $hz did not settle within 3000 steps", body.sleeping)
            assertTrue(body.z in -4.5f..-0.6f)
            assertClose(0f, body.vx, 0f)
            assertClose(0f, body.vy, 0f)
            assertClose(0f, body.vz, 0f)
            assertClose(0f, body.angularVelDeg, 0f)

            // Once asleep the exact state is frozen.
            val sleepingState = body
            repeat(50) { engine.step() }
            assertEquals(sleepingState, engine.body("bounce-$hz"))
        }
    }

    // ── 6. Flick-velocity park / close detection ────────────────────────────

    @Test
    fun flickThresholds_classifyNoneParkAndClose() {
        val engine = SpatialWindowPhysicsEngine()

        assertEquals(FlickGesture.NONE, engine.classifyFlickSpeed(0f))
        assertEquals(FlickGesture.NONE, engine.classifyFlickSpeed(1.599f))
        assertEquals(FlickGesture.PARK, engine.classifyFlickSpeed(1.6f))
        assertEquals(FlickGesture.PARK, engine.classifyFlickSpeed(2.5f))
        assertEquals(FlickGesture.PARK, engine.classifyFlickSpeed(3.199f))
        assertEquals(FlickGesture.CLOSE, engine.classifyFlickSpeed(3.2f))
        assertEquals(FlickGesture.CLOSE, engine.classifyFlickSpeed(12f))
        // Magnitude is used, so opposite directions classify identically.
        assertEquals(FlickGesture.PARK, engine.classifyFlickSpeed(-2f))
        assertEquals(FlickGesture.CLOSE, engine.classifyFlickSpeed(-4f))

        // Vector magnitude, not a single axis.
        assertEquals(FlickGesture.PARK, engine.classifyFlickVelocity(1.2f, 1.0f, 0.5f))
        assertEquals(FlickGesture.NONE, engine.classifyFlickVelocity(0.5f, 0.5f, 0.5f))
        assertEquals(FlickGesture.CLOSE, engine.classifyFlickVelocity(0f, 0f, -3.2f))

        val body = WindowPhysicsBody("flick", z = -2.5f, vx = 2f, vy = 0f, vz = 0f)
        assertEquals(FlickGesture.PARK, engine.classifyFlick(body))
        assertEquals(
            FlickGesture.CLOSE,
            engine.classifyFlick(body.copy(vx = 3.2f, vy = 0f, vz = 0f)),
        )
    }

    @Test
    fun releaseWindow_returnsDetectedGestureAndAppliesReleaseMomentum() {
        val engine = SpatialWindowPhysicsEngine()
        engine.addWindow(WindowPhysicsBody("flick", z = -2.5f))

        engine.grabWindow("flick")
        assertEquals(FlickGesture.PARK, engine.releaseWindow("flick", vx = 2f))
        assertFalse("flick" in engine.grabbedIds)
        var released = engine.body("flick")!!
        assertClose(2f, released.vx, 0f)
        assertClose(0f, released.vy, 0f)
        assertClose(0f, released.vz, 0f)
        assertFalse(released.sleeping)

        engine.grabWindow("flick")
        assertEquals(FlickGesture.CLOSE, engine.throwWindow("flick", 0f, 0f, -3.5f))
        released = engine.body("flick")!!
        assertClose(-3.5f, released.vz, 0f)
        assertFalse(released.sleeping)

        engine.grabWindow("flick")
        assertEquals(FlickGesture.NONE, engine.releaseWindow("flick", 0.2f, 0f, 0f))
        released = engine.body("flick")!!
        assertClose(0.2f, released.vx, 0f)

        // Angular-only flick is orbital, not a park/close velocity gesture.
        engine.grabWindow("flick")
        assertEquals(
            FlickGesture.NONE,
            engine.releaseWindow("flick", angularVelDeg = 90f),
        )
        assertEquals(90f, engine.body("flick")!!.angularVelDeg, 0f)
    }

    @Test
    fun flickThresholds_areConfigurable() {
        val engine = SpatialWindowPhysicsEngine(
            SpatialWindowPhysicsConfig(
                parkFlickSpeed = 0.5f,
                closeFlickSpeed = 1.0f,
            ),
        )
        assertEquals(FlickGesture.NONE, engine.classifyFlickSpeed(0.49f))
        assertEquals(FlickGesture.PARK, engine.classifyFlickSpeed(0.5f))
        assertEquals(FlickGesture.PARK, engine.classifyFlickSpeed(0.99f))
        assertEquals(FlickGesture.CLOSE, engine.classifyFlickSpeed(1.0f))
    }

    // ── 7. Automatic sleep + active-body filtering ──────────────────────────

    @Test
    fun automaticSleep_kicksInWhenLinearAndAngularSpeedDropBelowEpsilon() {
        val engine = SpatialWindowPhysicsEngine()
        engine.addWindow(
            WindowPhysicsBody("slow", x = 0f, z = -2.5f, vx = 0.5f, angularVelDeg = 5f),
        )

        repeat(10) { engine.step() }
        val moving = engine.body("slow")!!
        assertFalse(moving.sleeping)
        assertClose(0.5f * exp(-1.5f * 10f / 90f), moving.vx, 1e-3f)
        assertClose(5f * exp(-1.1f * 10f / 90f), moving.angularVelDeg, 1e-3f)

        var frames = 10
        while (!engine.body("slow")!!.sleeping && frames < 400) {
            engine.step()
            frames++
        }
        val asleep = engine.body("slow")!!
        assertTrue("expected auto-sleep, frames=$frames", asleep.sleeping)
        assertTrue("slept too early at frame $frames", frames > 100)
        assertTrue("should sleep once drag wins, frames=$frames", frames < 400)
        assertClose(0f, asleep.vx, 0f)
        assertClose(0f, asleep.vy, 0f)
        assertClose(0f, asleep.vz, 0f)
        assertClose(0f, asleep.angularVelDeg, 0f)
        assertTrue(asleep.z in -4.5f..-0.6f)

        val sleepingState = asleep
        repeat(60) { engine.step() }
        assertEquals(sleepingState, engine.body("slow"))
        assertEquals(setOf("slow"), engine.sleepingIds)
        assertTrue(engine.activeIds.isEmpty())
    }

    @Test
    fun sleepEpsilon_evaluatedOnLinearAndAngularThresholds() {
        val zeroDrag = SpatialWindowPhysicsConfig(
            refreshRateHz = 90,
            linearDragPerSecond = 0f,
            angularDragPerSecond = 0f,
            sleepLinearEpsilon = 0.02f,
            sleepAngularEpsilon = 1.5f,
        )

        // Exactly at the linear epsilon -> sleeps; just above -> awake.
        val linearAt = SpatialWindowPhysicsEngine(zeroDrag)
        linearAt.addWindow(WindowPhysicsBody("at", z = -2.5f, vx = 0.02f))
        val atAfter = linearAt.step().single()
        assertTrue(atAfter.sleeping)
        assertClose(0f, atAfter.vx, 0f)

        val linearAbove = SpatialWindowPhysicsEngine(zeroDrag)
        linearAbove.addWindow(WindowPhysicsBody("above", z = -2.5f, vx = 0.0201f))
        val aboveAfter = linearAbove.step().single()
        assertFalse(aboveAfter.sleeping)
        assertClose(0.0201f, aboveAfter.vx, 1e-6f)

        // Angular epsilon: slow spin sleeps and stops, fast spin stays awake.
        val angularAt = SpatialWindowPhysicsEngine(zeroDrag)
        angularAt.addWindow(WindowPhysicsBody("spin-at", z = -2.5f, angularVelDeg = 1.5f))
        val spinAtAfter = angularAt.step().single()
        assertTrue(spinAtAfter.sleeping)
        assertClose(0f, spinAtAfter.angularVelDeg, 0f)

        val angularAbove = SpatialWindowPhysicsEngine(zeroDrag)
        angularAbove.addWindow(
            WindowPhysicsBody("spin-above", z = -2.5f, angularVelDeg = 1.51f),
        )
        val spinAboveAfter = angularAbove.step().single()
        assertFalse(spinAboveAfter.sleeping)
        assertClose(1.51f, spinAboveAfter.angularVelDeg, 1e-5f)
        assertClose(1.51f / 90f, spinAboveAfter.yawDeg, 1e-5f)
    }

    @Test
    fun sleepingBodies_areSkippedWhileAwakeAndGrabbedBodiesAreStepped() {
        val engine = SpatialWindowPhysicsEngine(
            SpatialWindowPhysicsConfig(
                linearDragPerSecond = 0f,
                angularDragPerSecond = 0f,
            ),
        )
        // A sleeping body is frozen even if it carries stale non-zero velocity.
        val sleeping = WindowPhysicsBody("asleep", x = 1f, z = -2.5f, vx = 5f, sleeping = true)
        val awake = WindowPhysicsBody("awake", z = -2.5f, vx = 1f)
        engine.addWindows(listOf(sleeping, awake))

        assertEquals(setOf("awake"), engine.activeIds)
        val after = engine.step()
        assertEquals(sleeping, after.first { it.windowId == "asleep" })
        val awakeAfter = after.first { it.windowId == "awake" }
        assertClose(1f / 90f, awakeAfter.x, 1e-6f)
        assertFalse(awakeAfter.sleeping)
    }

    // ── 8. Grab / drag / release workflow + registry behavior ───────────────

    @Test
    fun grabDragRelease_workflowStopsMomentumClampsDragAndHoldsWindowAwake() {
        val engine = SpatialWindowPhysicsEngine()
        engine.addWindow(
            WindowPhysicsBody(
                "drag",
                x = 0f,
                y = 0f,
                z = -2.5f,
                vx = 1f,
                vy = 2f,
                vz = -3f,
                angularVelDeg = 40f,
                sleeping = true,
            ),
        )

        val grabbed = engine.grabWindow("drag")
        assertFalse(grabbed.sleeping)
        assertClose(0f, grabbed.vx, 0f)
        assertClose(0f, grabbed.vy, 0f)
        assertClose(0f, grabbed.vz, 0f)
        assertClose(0f, grabbed.angularVelDeg, 0f)
        assertEquals(setOf("drag"), engine.grabbedIds)
        assertEquals(setOf("drag"), engine.activeIds)
        assertTrue(engine.sleepingIds.isEmpty())

        // Dragging beyond either comfort plane clamps to the safe volume.
        val draggedFar = engine.dragWindow("drag", 0.5f, 0.2f, -9f)
        assertClose(0.5f, draggedFar.x, 0f)
        assertClose(0.2f, draggedFar.y, 0f)
        assertClose(-4.5f, draggedFar.z, 1e-5f)

        val draggedNear = engine.dragWindow("drag", -0.3f, -0.1f, 0.4f)
        assertClose(-0.6f, draggedNear.z, 1e-5f)

        // Held with zero velocity: stepped every frame but never auto-sleeps.
        repeat(30) { engine.step() }
        assertEquals(draggedNear, engine.body("drag"))
        assertFalse(engine.body("drag")!!.sleeping)

        assertEquals(FlickGesture.PARK, engine.releaseWindow("drag", vx = 1.6f))
        assertTrue(engine.grabbedIds.isEmpty())
        val released = engine.body("drag")!!
        assertClose(1.6f, released.vx, 0f)
        assertFalse(released.sleeping)

        // Now that it is released, it moves and eventually sleeps.
        engine.step()
        assertTrue(engine.body("drag")!!.x > draggedNear.x)
        repeat(500) { engine.step() }
        assertTrue(engine.body("drag")!!.sleeping)
    }

    @Test
    fun multiWindowRegistry_stepsEachBodyIndependentlyAndRemovesCleanly() {
        val engine = SpatialWindowPhysicsEngine()
        val a = WindowPhysicsBody("a", z = -2.5f, vx = 1f)
        val b = WindowPhysicsBody("b", z = -2.5f, vz = -1f)
        val asleep = WindowPhysicsBody("asleep", x = 1f, z = -2.5f, sleeping = true)
        engine.addWindows(listOf(a, b, asleep))

        assertEquals(listOf("a", "b", "asleep"), engine.bodies.map { it.windowId })
        assertEquals(setOf("a", "b", "asleep"), engine.bodiesById.keys)
        assertEquals(setOf("a", "b"), engine.activeIds)
        assertTrue(engine.body("asleep")!!.sleeping)

        val after = engine.step().associateBy { it.windowId }
        assertEquals(3, after.size)
        assertTrue(after.getValue("a").x > 0f)
        assertTrue(after.getValue("b").z < -2.5f)
        assertEquals(asleep, after.getValue("asleep"))
        assertClose(0f, after.getValue("a").vz, 0f)
        assertClose(0f, after.getValue("b").vx, 0f)

        // Replacing an existing body by id does not duplicate it.
        engine.addWindow(WindowPhysicsBody("a", z = -2.5f))
        assertEquals(3, engine.bodies.size)
        assertNull(engine.body("missing"))

        assertEquals(asleep, engine.removeWindow("asleep"))
        assertNull(engine.body("asleep"))
        assertEquals(listOf("a", "b"), engine.bodies.map { it.windowId })

        // Removing a grabbed body also releases grab state.
        engine.grabWindow("a")
        assertTrue("a" in engine.grabbedIds)
        assertNotNull(engine.removeWindow("a"))
        assertFalse("a" in engine.grabbedIds)
        assertTrue(engine.bodies.map { it.windowId } == listOf("b"))

        engine.clear()
        assertTrue(engine.bodies.isEmpty())
        assertTrue(engine.bodiesById.isEmpty())
        assertTrue(engine.grabbedIds.isEmpty())
        assertTrue(engine.sleepingIds.isEmpty())
        assertTrue(engine.activeIds.isEmpty())
        engine.step() // stepping an empty engine is a no-op
    }

    @Test
    fun invalidOperations_throwIllegalArgumentException() {
        val engine = SpatialWindowPhysicsEngine()
        expectThrows<IllegalArgumentException> { engine.grabWindow("missing") }
        expectThrows<IllegalArgumentException> { engine.dragWindow("missing", 0f, 0f, -2f) }
        expectThrows<IllegalArgumentException> { engine.releaseWindow("missing") }
        expectThrows<IllegalArgumentException> { engine.wakeWindow("missing") }

        engine.addWindow(WindowPhysicsBody("w", z = -2.5f))
        expectThrows<IllegalArgumentException> { engine.dragWindow("w", Float.NaN, 0f, -2f) }
        expectThrows<IllegalArgumentException> { engine.dragWindow("w", 0f, 0f, Float.NaN) }
        expectThrows<IllegalArgumentException> { engine.releaseWindow("w", vx = Float.NaN) }
        expectThrows<IllegalArgumentException> { engine.releaseWindow("w", angularVelDeg = Float.POSITIVE_INFINITY) }
        expectThrows<IllegalArgumentException> { engine.throwWindow("w", 0f, Float.NaN, 0f) }
    }
}
