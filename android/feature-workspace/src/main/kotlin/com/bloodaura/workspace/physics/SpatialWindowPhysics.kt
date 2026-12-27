package com.bloodaura.workspace.physics

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Position and momentum of a spatial window simulated by [SpatialWindowPhysicsEngine].
 *
 * Positions are in meters and angular values are in degrees. Timing is supplied
 * by the engine's fixed simulation rate (72 / 90 / 120 Hz).
 *
 * The physics comfort volume uses `-Z` as forward from the user's head: a body is
 * comfortable while `farComfortZ <= z <= nearComfortZ` (default `-4.5f..-0.6f`).
 * It must never drift into the user's face (`z > -0.6f`) nor out of arm's reach
 * (`z < -4.5f`).
 *
 * The physics coordinate frame matches the comfort bounds below: `+X` is
 * right, `+Y` is up, and `-Z` is forward away from the user's face.
 * `yawDeg = 0` is directly in front (`-Z`), positive values orbit to the
 * user's right (`+X`).
 *
 * @property windowId stable identifier of the owning spatial window.
 * @property x lateral offset in meters, `+` = right.
 * @property y vertical offset in meters, `+` = up.
 * @property z depth offset in meters, `-` = forward.
 * @property vx linear velocity along X in m/s.
 * @property vy linear velocity along Y in m/s.
 * @property vz linear velocity along Z in m/s.
 * @property yawDeg orbital heading around the user's vertical axis; 0 = front (-Z), + = right.
 * @property angularVelDeg orbital angular velocity around the user's 360° ring (deg/s, + = right).
 * @property curveDeg horizontal curvature of the panel (degrees); preserved across steps.
 * @property sleeping true when the body is at rest and excluded from simulation.
 */
data class WindowPhysicsBody(
    val windowId: String,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = DEFAULT_Z,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val vz: Float = 0f,
    val yawDeg: Float = 0f,
    val angularVelDeg: Float = 0f,
    val curveDeg: Float = DEFAULT_CURVE_DEG,
    val sleeping: Boolean = false,
) {
    /** Scalar speed of the linear velocity vector in m/s. */
    val linearSpeed: Float get() = sqrt(vx * vx + vy * vy + vz * vz)

    /** Alias for [linearSpeed] matching the throw/gesture vocabulary. */
    val speedMetersPerSecond: Float get() = linearSpeed

    /** Magnitude of orbital angular velocity in deg/s. */
    val angularSpeedDeg: Float get() = abs(angularVelDeg)

    /** Horizontal distance from the user's head to the window center. */
    val horizontalRadiusMeters: Float get() = hypot(x, z)

    /** Compass heading of the body around the user, 0 = front (-Z), `+` = right, degrees. */
    val azimuthDeg: Float
        get() = Math.toDegrees(atan2(x.toDouble(), -z.toDouble())).toFloat()

    /** True when either linear or angular motion is still above zero. */
    val isMoving: Boolean get() = vx != 0f || vy != 0f || vz != 0f || angularVelDeg != 0f

    companion object {
        const val DEFAULT_Z: Float = -2.1f
        const val DEFAULT_CURVE_DEG: Float = 24f
    }
}

/** Gesture intent derived from a released window's flick velocity. */
enum class FlickGesture {
    /** Release velocity is below the flick threshold: ordinary release. */
    NONE,

    /** Moderate flick: park the window on the orbital ring / dock. */
    PARK,

    /** Sharp, fast flick: close the window. */
    CLOSE,
}

/**
 * Tunable constants for [SpatialWindowPhysicsEngine].
 *
 * All rates are per second, positions are meters, angles are degrees. The
 * defaults target a 90 Hz XREAL Aura session with comfortable reach bounds.
 */
data class SpatialWindowPhysicsConfig(
    /** Fixed simulation rate. Must be one of [SUPPORTED_STEP_RATES_HZ]. */
    val refreshRateHz: Int = 90,
    /** Exponential air-drag coefficient applied to linear velocity (1/s). */
    val linearDragPerSecond: Float = 1.5f,
    /** Exponential air-drag coefficient applied to orbital angular velocity (1/s). */
    val angularDragPerSecond: Float = 1.1f,
    /** Closest comfortable depth: windows may never have `z > nearComfortZ`. */
    val nearComfortZ: Float = DEFAULT_NEAR_COMFORT_Z,
    /** Furthest comfortable depth: windows may never have `z < farComfortZ`. */
    val farComfortZ: Float = DEFAULT_FAR_COMFORT_Z,
    /** Soft spring stiffness used to cushion boundary penetration (1/s²). */
    val boundaryStiffness: Float = 60f,
    /** Soft spring damping applied against outward boundary velocity (1/s). */
    val boundaryDamping: Float = 10f,
    /** Elastic energy retained when a boundary is struck (0 = inelastic, 1 = perfect). */
    val restitution: Float = 0.55f,
    /** Linear speed at or below which a body is eligible to sleep (m/s). */
    val sleepLinearEpsilon: Float = 0.02f,
    /** Angular speed at or below which a body is eligible to sleep (deg/s). */
    val sleepAngularEpsilon: Float = 1.5f,
    /** Minimum release speed for a park flick (m/s). */
    val parkFlickSpeed: Float = 1.6f,
    /** Minimum release speed for a close flick (m/s). Must exceed [parkFlickSpeed]. */
    val closeFlickSpeed: Float = 3.2f,
) {
    init {
        require(refreshRateHz in SUPPORTED_STEP_RATES_HZ) {
            "refreshRateHz must be one of $SUPPORTED_STEP_RATES_HZ, was $refreshRateHz"
        }
        require(linearDragPerSecond.isFinite() && linearDragPerSecond >= 0f) {
            "linearDragPerSecond must be finite and >= 0"
        }
        require(angularDragPerSecond.isFinite() && angularDragPerSecond >= 0f) {
            "angularDragPerSecond must be finite and >= 0"
        }
        require(nearComfortZ.isFinite() && farComfortZ.isFinite() && nearComfortZ > farComfortZ) {
            "nearComfortZ must be finite and greater than farComfortZ"
        }
        require(boundaryStiffness.isFinite() && boundaryStiffness >= 0f) {
            "boundaryStiffness must be finite and >= 0"
        }
        require(boundaryDamping.isFinite() && boundaryDamping >= 0f) {
            "boundaryDamping must be finite and >= 0"
        }
        require(restitution.isFinite() && restitution in 0f..1f) {
            "restitution must be within 0..1"
        }
        require(sleepLinearEpsilon.isFinite() && sleepLinearEpsilon > 0f) {
            "sleepLinearEpsilon must be finite and > 0"
        }
        require(sleepAngularEpsilon.isFinite() && sleepAngularEpsilon > 0f) {
            "sleepAngularEpsilon must be finite and > 0"
        }
        require(parkFlickSpeed.isFinite() && parkFlickSpeed > 0f) {
            "parkFlickSpeed must be finite and > 0"
        }
        require(closeFlickSpeed.isFinite() && closeFlickSpeed > parkFlickSpeed) {
            "closeFlickSpeed must be finite and greater than parkFlickSpeed"
        }
    }

    /** Exact fixed timestep derived from [refreshRateHz]. */
    val fixedDeltaSeconds: Float get() = 1f / refreshRateHz.toFloat()

    companion object {
        /** Simulation rates supported by the XREAL Aura display pipeline. */
        val SUPPORTED_STEP_RATES_HZ: List<Int> = listOf(72, 90, 120)

        const val DEFAULT_NEAR_COMFORT_Z: Float = -0.6f
        const val DEFAULT_FAR_COMFORT_Z: Float = -4.5f
    }
}

/**
 * 6DoF spatial window physics for grabbed and thrown panels.
 *
 * The engine integrates every awake (grabbed or thrown) [WindowPhysicsBody]
 * with a fixed 72 / 90 / 120 Hz substep and applies:
 *
 *  - **Throw inertia** — linear velocity moves the panel in 3D while
 *    exponential air drag (`v *= exp(-k·dt)`) bleeds off momentum.
 *  - **Orbital flick** — angular velocity rotates the panel around the user's
 *    vertical axis on the 360° ring, keeping its horizontal radius and updating
 *    `yawDeg` so the panel keeps facing the user. Angular momentum decays under
 *    its own exponential drag and yaw wraps into `[-180, 180)`. The comfort
 *    bounds still win near the user: an orbit that would cross `z = -0.6 m` is
 *    clamped and bounced like any other motion (configure [SpatialWindowPhysicsConfig]
 *    bounds to model a full unclipped ring).
 *  - **Elastic comfort bounds** — a soft spring cushions the panel before it
 *    can enter the user's face (`z > -0.6 m`) or escape reach (`z < -4.5 m`),
 *    followed by a hard non-penetration clamp and elastic restitution.
 *  - **Flick-to-gesture detection** — release speed is classified as
 *    [FlickGesture.PARK] or [FlickGesture.CLOSE] using velocity thresholds.
 *  - **Automatic sleep** — once linear and angular speed drop to their sleep
 *    epsilons (and the body is not grabbed) velocities are zeroed and the body
 *    is marked [WindowPhysicsBody.sleeping] so it is skipped by future steps.
 *
 * The engine is single-threaded and deterministic; call [step] once per XR
 * frame with the elapsed frame time (defaulting to the configured fixed step).
 */
class SpatialWindowPhysicsEngine(
    val config: SpatialWindowPhysicsConfig = SpatialWindowPhysicsConfig(),
) {
    private val bodyMap = LinkedHashMap<String, WindowPhysicsBody>()
    private val grabbedWindowIds = LinkedHashSet<String>()

    /** Configured fixed simulation rate in Hz (72, 90 or 120). */
    val refreshRateHz: Int get() = config.refreshRateHz

    /** Exact fixed simulation timestep in seconds. */
    val fixedDeltaSeconds: Float get() = config.fixedDeltaSeconds

    /** Snapshot of all registered bodies in insertion order. */
    val bodies: List<WindowPhysicsBody> get() = bodyMap.values.toList()

    /** Snapshot of all registered bodies keyed by window id. */
    val bodiesById: Map<String, WindowPhysicsBody> get() = LinkedHashMap(bodyMap)

    /** Ids of windows currently held by the user. */
    val grabbedIds: Set<String> get() = LinkedHashSet(grabbedWindowIds)

    /** Ids of windows currently at rest. */
    val sleepingIds: Set<String>
        get() = bodyMap.values.asSequence().filter { it.sleeping }.map { it.windowId }.toSet()

    /** Ids of windows the engine still simulates (awake or grabbed). */
    val activeIds: Set<String>
        get() = bodyMap.values.asSequence()
            .filter { !it.sleeping || it.windowId in grabbedWindowIds }
            .map { it.windowId }
            .toCollection(LinkedHashSet())

    /** Returns the body registered for [windowId], or null when unknown. */
    fun body(windowId: String): WindowPhysicsBody? = bodyMap[windowId]

    /** Registers or replaces a body. Does not change grab state. */
    fun addWindow(body: WindowPhysicsBody): WindowPhysicsBody {
        bodyMap[body.windowId] = body
        return body
    }

    /** Registers or replaces several bodies. */
    fun addWindows(newBodies: Iterable<WindowPhysicsBody>) {
        for (body in newBodies) addWindow(body)
    }

    /** Removes a body and clears any grab state for it. */
    fun removeWindow(windowId: String): WindowPhysicsBody? {
        grabbedWindowIds.remove(windowId)
        return bodyMap.remove(windowId)
    }

    /** Removes every body and grab state. */
    fun clear() {
        bodyMap.clear()
        grabbedWindowIds.clear()
    }

    /**
     * Grabs a window: stops its current momentum, wakes it and marks it held so
     * it is always stepped and never auto-sleeps while held.
     */
    fun grabWindow(windowId: String): WindowPhysicsBody {
        val existing = requireWindow(windowId)
        grabbedWindowIds += windowId
        val grabbed = existing.copy(
            vx = 0f,
            vy = 0f,
            vz = 0f,
            angularVelDeg = 0f,
            sleeping = false,
        )
        bodyMap[windowId] = grabbed
        return grabbed
    }

    /**
     * Moves a grabbed window to a new hand-tracked position. The depth is
     * clamped inside the elastic comfort bounds and momentum is cleared so the
     * release velocity is supplied explicitly by [releaseWindow].
     */
    fun dragWindow(windowId: String, x: Float, y: Float, z: Float): WindowPhysicsBody {
        require(x.isFinite() && y.isFinite() && z.isFinite()) {
            "drag position must be finite"
        }
        val existing = requireWindow(windowId)
        grabbedWindowIds += windowId
        val dragged = existing.copy(
            x = x,
            y = y,
            z = z.coerceIn(config.farComfortZ, config.nearComfortZ),
            vx = 0f,
            vy = 0f,
            vz = 0f,
            angularVelDeg = 0f,
            sleeping = false,
        )
        bodyMap[windowId] = dragged
        return dragged
    }

    /**
     * Releases a grabbed window with the given throw velocity and orbital
     * angular velocity, returning the detected [FlickGesture].
     */
    fun releaseWindow(
        windowId: String,
        vx: Float = 0f,
        vy: Float = 0f,
        vz: Float = 0f,
        angularVelDeg: Float = 0f,
    ): FlickGesture {
        require(vx.isFinite() && vy.isFinite() && vz.isFinite() && angularVelDeg.isFinite()) {
            "release velocities must be finite"
        }
        val existing = requireWindow(windowId)
        grabbedWindowIds.remove(windowId)
        val released = existing.copy(
            vx = vx,
            vy = vy,
            vz = vz,
            angularVelDeg = angularVelDeg,
            sleeping = false,
        )
        bodyMap[windowId] = released
        return classifyFlickSpeed(released.linearSpeed)
    }

    /** Throws a window; alias of [releaseWindow] with throw-oriented naming. */
    fun throwWindow(
        windowId: String,
        vx: Float,
        vy: Float,
        vz: Float,
        angularVelDeg: Float = 0f,
    ): FlickGesture = releaseWindow(windowId, vx, vy, vz, angularVelDeg)

    /** Wakes a sleeping body without changing its position or orientation. */
    fun wakeWindow(windowId: String): WindowPhysicsBody {
        val existing = requireWindow(windowId)
        if (!existing.sleeping) return existing
        val awake = existing.copy(sleeping = false)
        bodyMap[windowId] = awake
        return awake
    }

    /**
     * Classifies a release speed into a flick gesture. Values equal to a
     * threshold count as reaching it.
     */
    fun classifyFlickSpeed(speedMetersPerSecond: Float): FlickGesture {
        val speed = abs(speedMetersPerSecond)
        return when {
            speed >= config.closeFlickSpeed -> FlickGesture.CLOSE
            speed >= config.parkFlickSpeed -> FlickGesture.PARK
            else -> FlickGesture.NONE
        }
    }

    /** Classifies the current linear velocity of [body]. */
    fun classifyFlick(body: WindowPhysicsBody): FlickGesture =
        classifyFlickSpeed(body.linearSpeed)

    /** Classifies a velocity vector by its magnitude. */
    fun classifyFlickVelocity(vx: Float, vy: Float, vz: Float): FlickGesture =
        classifyFlickSpeed(sqrt(vx * vx + vy * vy + vz * vz))

    /**
     * Advances the simulation by [deltaSeconds] using substeps no larger than
     * the configured fixed timestep (`1 / refreshRateHz`). Passing the default
     * advances exactly one fixed step at 72, 90 or 120 Hz.
     *
     * @return snapshot of all bodies after stepping.
     */
    fun step(deltaSeconds: Float = fixedDeltaSeconds): List<WindowPhysicsBody> {
        require(deltaSeconds.isFinite() && deltaSeconds >= 0f) {
            "deltaSeconds must be finite and >= 0"
        }
        if (deltaSeconds == 0f || bodyMap.isEmpty()) return bodies

        val fixed = fixedDeltaSeconds
        val substeps = ceil(deltaSeconds / fixed - SUBSTEP_ROUNDING_EPSILON)
            .toInt()
            .coerceAtLeast(1)
        val dt = deltaSeconds / substeps
        repeat(substeps) { stepOnce(dt) }
        return bodies
    }

    /** Alias of [step] emphasizing that every awake body is advanced. */
    fun stepAll(deltaSeconds: Float = fixedDeltaSeconds): List<WindowPhysicsBody> =
        step(deltaSeconds)

    private fun requireWindow(windowId: String): WindowPhysicsBody =
        bodyMap[windowId] ?: throw IllegalArgumentException("Unknown windowId: $windowId")

    private fun stepOnce(dt: Float) {
        val linearDecay = exp(-config.linearDragPerSecond * dt)
        val angularDecay = exp(-config.angularDragPerSecond * dt)

        for ((id, original) in bodyMap.toList()) {
            val grabbed = id in grabbedWindowIds
            if (original.sleeping && !grabbed) continue

            var x = original.x
            var y = original.y
            var z = original.z
            var vx = original.vx * linearDecay
            var vy = original.vy * linearDecay
            var vz = original.vz * linearDecay
            var yaw = original.yawDeg
            var angularVel = original.angularVelDeg * angularDecay

            // Orbital flick: rotate (x, z) around the user's vertical axis on the
            // 360° ring while keeping horizontal radius and facing the user.
            if (angularVel != 0f) {
                val deltaYaw = angularVel * dt
                val deltaRad = Math.toRadians(deltaYaw.toDouble())
                val cosDelta = cos(deltaRad).toFloat()
                val sinDelta = sin(deltaRad).toFloat()
                // In the -Z-forward frame, a positive heading step moves a
                // front panel toward +X (the user's right): x' = x·cos - z·sin,
                // z' = x·sin + z·cos.
                val rotatedX = x * cosDelta - z * sinDelta
                val rotatedZ = x * sinDelta + z * cosDelta
                x = rotatedX
                z = rotatedZ
                yaw += deltaYaw
            }
            yaw = normalizeYawDegrees(yaw)

            // Soft elastic comfort bounds: predict the linear Z move, apply a
            // spring-damper cushion when it would cross a comfort plane, then
            // integrate and guarantee non-penetration with restitution.
            val predictedZ = z + vz * dt
            if (predictedZ > config.nearComfortZ) {
                val penetration = predictedZ - config.nearComfortZ
                val damping = config.boundaryDamping * max(vz, 0f)
                val acceleration = -(config.boundaryStiffness * penetration + damping)
                vz += acceleration * dt
            } else if (predictedZ < config.farComfortZ) {
                val penetration = config.farComfortZ - predictedZ
                val damping = config.boundaryDamping * max(-vz, 0f)
                val acceleration = config.boundaryStiffness * penetration + damping
                vz += acceleration * dt
            }

            x += vx * dt
            y += vy * dt
            z += vz * dt

            if (z > config.nearComfortZ) {
                z = config.nearComfortZ
                if (vz > 0f) vz = -vz * config.restitution
            } else if (z < config.farComfortZ) {
                z = config.farComfortZ
                if (vz < 0f) vz = -vz * config.restitution
            }

            val linearSpeed = sqrt(vx * vx + vy * vy + vz * vz)
            val belowSleepEpsilon =
                linearSpeed <= config.sleepLinearEpsilon &&
                    abs(angularVel) <= config.sleepAngularEpsilon
            val fallingAsleep = belowSleepEpsilon && !grabbed

            val stepped = if (fallingAsleep) {
                original.copy(
                    x = x,
                    y = y,
                    z = z,
                    vx = 0f,
                    vy = 0f,
                    vz = 0f,
                    yawDeg = yaw,
                    angularVelDeg = 0f,
                    sleeping = true,
                )
            } else {
                original.copy(
                    x = x,
                    y = y,
                    z = z,
                    vx = vx,
                    vy = vy,
                    vz = vz,
                    yawDeg = yaw,
                    angularVelDeg = angularVel,
                    sleeping = false,
                )
            }
            if (stepped != original) bodyMap[id] = stepped
        }
    }

    companion object {
        /** Simulation rates supported by the engine. */
        val SUPPORTED_STEP_RATES_HZ: List<Int> get() = SpatialWindowPhysicsConfig.SUPPORTED_STEP_RATES_HZ

        private const val SUBSTEP_ROUNDING_EPSILON = 1e-4f

        /**
         * Wraps an angle in degrees into `[-180, 180)` so orbital heading keeps
         * wrapping seamlessly across the full 360° ring.
         */
        fun normalizeYawDegrees(degrees: Float): Float {
            if (!degrees.isFinite()) return 0f
            var wrapped = degrees % 360f
            if (wrapped >= 180f) wrapped -= 360f
            if (wrapped < -180f) wrapped += 360f
            return wrapped
        }
    }
}
