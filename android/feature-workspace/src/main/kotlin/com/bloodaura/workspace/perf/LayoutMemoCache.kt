package com.bloodaura.workspace.perf

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlin.math.abs
import kotlin.math.exp

/**
 * Identity of one window as far as the layout solver is concerned.
 *
 * [pinnedPose] is part of the key only when [pinned] is true: a pinned panel
 * preserves its world pose across layout passes, so moving it must produce a
 * different cache entry.
 */
data class LayoutWindowKey(
    val id: String,
    val aspectRatio: Float = AuraHardwareProfile.DEFAULT_ASPECT_RATIO,
    val widthMeters: Float = AuraHardwareProfile.DEFAULT_WINDOW_WIDTH_METERS,
    val pinned: Boolean = false,
    val curveDeg: Float? = null,
    val pinnedPose: SpatialPose? = null,
) {
    companion object {
        fun fromWindow(window: com.bloodaura.core.protocol.SpatialWindow): LayoutWindowKey =
            LayoutWindowKey(
                id = window.id,
                aspectRatio = window.pose.aspectRatio,
                widthMeters = window.pose.widthMeters,
                pinned = window.pinned,
                curveDeg = window.pose.curveDeg,
                pinnedPose = if (window.pinned) window.pose else null,
            )
    }
}

/**
 * Full memoization key for a computed layout (`windowId -> SpatialPose`).
 *
 * A key changes whenever any layout input changes: layout mode, focused
 * window, radius, curvature, or any window's identity/dimensions/pinned state.
 * Window ordering is preserved because focus rotation and slot assignment
 * depend on it.
 */
data class LayoutCacheKey(
    val layout: WorkspaceLayout,
    val windows: List<LayoutWindowKey> = emptyList(),
    val radiusMeters: Float = layout.defaultRadiusMeters,
    val curvatureDeg: Float = layout.defaultCurvatureDeg,
    val focusedWindowId: String? = null,
) {
    /** True when the layout result for this key depends on [windowId]. */
    fun dependsOnWindow(windowId: String): Boolean = windows.any { it.id == windowId }

    val windowIds: Set<String> get() = windows.map { it.id }.toSet()

    companion object {
        /** Builds a memoization key directly from observable workspace state. */
        fun fromState(state: AuraWorkspaceState): LayoutCacheKey = LayoutCacheKey(
            layout = state.layout,
            windows = state.windows.map { LayoutWindowKey.fromWindow(it) },
            radiusMeters = state.layoutRadiusMeters,
            curvatureDeg = state.layoutCurvatureDeg,
            focusedWindowId = state.focusedWindow?.id,
        )
    }
}

/** Snapshot of memoization counters and current occupancy. */
data class LayoutCacheStats(
    val hits: Long,
    val misses: Long,
    val evictions: Long,
    val size: Int,
    val capacity: Int,
) {
    val lookups: Long get() = hits + misses

    val hitRatio: Float
        get() = if (lookups == 0L) 0f else hits.toFloat() / lookups.toFloat()

    val missRatio: Float
        get() = if (lookups == 0L) 0f else misses.toFloat() / lookups.toFloat()
}

/**
 * Bounded LRU memoization cache for solved spatial layouts.
 *
 * Entries are keyed by [LayoutCacheKey] and store a computed
 * `Map<String, SpatialPose>` keyed by window id. Lookups update hit/miss
 * counters and refresh LRU recency; inserting beyond [maxEntries] evicts the
 * least-recently-used entry. Invalidation can remove only the entries that
 * depend on changed windows/layouts so unaffected layouts remain warm.
 *
 * All members are synchronized; safe to share between UI and layout threads.
 */
class LayoutMemoCache(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    private val entries = object : LinkedHashMap<LayoutCacheKey, Map<String, SpatialPose>>(
        minOf(maxEntries, 16).coerceAtLeast(4),
        0.75f,
        true,
    ) {}

    private var hitCount: Long = 0L
    private var missCount: Long = 0L
    private var evictionCount: Long = 0L

    val capacity: Int get() = maxEntries

    val size: Int
        get() = synchronized(this) { entries.size }

    val hits: Long
        get() = synchronized(this) { hitCount }

    val misses: Long
        get() = synchronized(this) { missCount }

    val evictions: Long
        get() = synchronized(this) { evictionCount }

    val lookups: Long
        get() = synchronized(this) { hitCount + missCount }

    /** Hits divided by total `get`/`getOrCompute` lookups (0 when no lookups). */
    val hitRatio: Float
        get() = stats().hitRatio

    /** Misses divided by total `get`/`getOrCompute` lookups (0 when no lookups). */
    val missRatio: Float
        get() = stats().missRatio

    @Synchronized
    fun stats(): LayoutCacheStats = LayoutCacheStats(
        hits = hitCount,
        misses = missCount,
        evictions = evictionCount,
        size = entries.size,
        capacity = maxEntries,
    )

    /** Pure lookup that records a hit or miss and refreshes LRU recency. */
    @Synchronized
    fun get(key: LayoutCacheKey): Map<String, SpatialPose>? {
        val value = entries[key]
        if (value != null) {
            hitCount++
        } else {
            missCount++
        }
        return value
    }

    /**
     * Returns the memoized layout for [key] or computes, stores, and returns it.
     * The returned map is an immutable snapshot of the computed map.
     */
    @Synchronized
    fun getOrCompute(
        key: LayoutCacheKey,
        compute: () -> Map<String, SpatialPose>,
    ): Map<String, SpatialPose> {
        val cached = entries[key]
        if (cached != null) {
            hitCount++
            return cached
        }
        missCount++
        val computed = compute().toMap()
        store(key, computed)
        return computed
    }

    /** Inserts or updates [key] without touching hit/miss counters. */
    @Synchronized
    fun put(key: LayoutCacheKey, value: Map<String, SpatialPose>) {
        store(key, value.toMap())
    }

    /** Non-recency lookup; does not affect hit/miss counters. */
    @Synchronized
    fun peek(key: LayoutCacheKey): Map<String, SpatialPose>? = entries[key]

    @Synchronized
    fun containsKey(key: LayoutCacheKey): Boolean = entries.containsKey(key)

    /**
     * Removes every entry whose key references [windowId]. Returns the number
     * of evicted cache entries (not layout windows).
     */
    @Synchronized
    fun invalidateWindow(windowId: String): Int = invalidateWhere { it.dependsOnWindow(windowId) }

    /** Removes every entry referencing any id in [windowIds]. */
    @Synchronized
    fun invalidateWindows(windowIds: Collection<String>): Int {
        if (windowIds.isEmpty()) return 0
        val ids = windowIds.toSet()
        return invalidateWhere { key -> key.windows.any { it.id in ids } }
    }

    /** Removes every entry solved for [layout]. */
    @Synchronized
    fun invalidateLayout(layout: WorkspaceLayout): Int =
        invalidateWhere { it.layout == layout }

    /**
     * Incremental invalidation: removes only entries matching [predicate].
     * Returns the number of removed entries.
     */
    @Synchronized
    fun invalidateWhere(predicate: (LayoutCacheKey) -> Boolean): Int {
        if (entries.isEmpty()) return 0
        val iterator = entries.entries.iterator()
        var removed = 0
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (predicate(entry.key)) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    /** Drops all cached layouts while preserving lifetime hit/miss counters. */
    @Synchronized
    fun invalidateAll() {
        entries.clear()
    }

    /** Drops all cached layouts and resets counters. */
    @Synchronized
    fun clear() {
        entries.clear()
        hitCount = 0L
        missCount = 0L
        evictionCount = 0L
    }

    /** Keys ordered from least-recently-used to most-recently-used. */
    @Synchronized
    fun keysByRecency(): List<LayoutCacheKey> = entries.keys.toList()

    private fun store(key: LayoutCacheKey, value: Map<String, SpatialPose>) {
        val existed = entries.containsKey(key)
        entries[key] = value
        if (!existed && entries.size > maxEntries) {
            val eldest = entries.keys.firstOrNull()
            if (eldest != null && eldest != key) {
                entries.remove(eldest)
                evictionCount++
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 64
    }
}

/** One scalar sample from the critically-damped spring solver. */
data class SpringSample(
    val value: Float,
    val velocity: Float,
)

/**
 * Analytical 120 Hz-safe critically-damped pose interpolator.
 *
 * Each of the eight continuous pose channels — `x`, `y`, `z`, `yawDeg`,
 * `pitchDeg`, `scale`, `widthMeters`, `curveDeg` — is driven by its own
 * critically-damped harmonic spring with natural frequency
 * [omegaRadPerSec] (rad/s) and damping ratio ζ = 1.
 *
 * Because the step is the closed-form solution
 *
 * ```
 * x(t) = T + (A + (v0 + ωA)t) e^(-ωt)     A = x0 - T
 * v(t) = (v0 - ω(v0 + ωA)t) e^(-ωt)
 * ```
 *
 * it is exact for any frame interval (72/90/120 Hz or irregular), never needs
 * sub-stepping, and composes identically across refresh rates. The effective
 * initial velocity is clamped so the trajectory can never cross the target,
 * guaranteeing zero overshoot even from large initial velocities. Channels
 * snap exactly to their target once within epsilon and nearly at rest.
 *
 * `aspectRatio` is not spring-animated; it follows the target pose so display
 * height updates immediately with the target layout.
 *
 * When [reducedMotion] is true, [setTarget] and [step] teleport directly to
 * the target pose with zero velocity (no animation frames are spent).
 */
class SpringPoseInterpolator(
    initialPose: SpatialPose = SpatialPose(),
    val omegaRadPerSec: Float = DEFAULT_OMEGA_RAD_PER_SEC,
    val positionEpsilonMeters: Float = DEFAULT_POSITION_EPSILON_METERS,
    val angleEpsilonDeg: Float = DEFAULT_ANGLE_EPSILON_DEG,
    val scaleEpsilon: Float = DEFAULT_SCALE_EPSILON,
    var reducedMotion: Boolean = false,
) {
    init {
        require(omegaRadPerSec > 0f && omegaRadPerSec.isFinite()) {
            "omegaRadPerSec must be finite and positive, was $omegaRadPerSec"
        }
        require(positionEpsilonMeters >= 0f) { "positionEpsilonMeters must be >= 0" }
        require(angleEpsilonDeg >= 0f) { "angleEpsilonDeg must be >= 0" }
        require(scaleEpsilon >= 0f) { "scaleEpsilon must be >= 0" }
    }

    private val values = FloatArray(AXIS_COUNT)
    private val velocities = FloatArray(AXIS_COUNT)
    private val targets = FloatArray(AXIS_COUNT)
    private var aspectRatio: Float = initialPose.aspectRatio

    init {
        writePose(initialPose, values)
        writePose(initialPose, targets)
    }

    /** The pose currently being rendered. */
    val current: SpatialPose
        get() = synchronized(this) { buildPose(values) }

    /** The pose the springs are converging toward. */
    val target: SpatialPose
        get() = synchronized(this) { buildPose(targets) }

    /** True when every animated channel has snapped to its target. */
    val isSettled: Boolean
        get() = synchronized(this) {
            for (i in 0 until AXIS_COUNT) {
                if (values[i] != targets[i] || velocities[i] != 0f) return false
            }
            true
        }

    /** Largest absolute spring velocity across all channels (mixed units). */
    val peakVelocity: Float
        get() = synchronized(this) {
            var peak = 0f
            for (i in 0 until AXIS_COUNT) {
                val speed = abs(velocities[i])
                if (speed > peak) peak = speed
            }
            peak
        }

    /**
     * Updates the target pose. In reduced-motion mode (or when [immediate] is
     * true) the pose teleports instantly instead of animating.
     */
    @Synchronized
    fun setTarget(pose: SpatialPose, immediate: Boolean = reducedMotion): SpatialPose {
        writePose(pose, targets)
        aspectRatio = pose.aspectRatio
        if (immediate || reducedMotion) {
            snapInternal()
        } else {
            snapChannelsWithinEpsilon()
        }
        return buildPose(values)
    }

    /** Instantaneously jumps to [pose] with zero velocity. */
    @Synchronized
    fun teleport(pose: SpatialPose): SpatialPose {
        writePose(pose, targets)
        aspectRatio = pose.aspectRatio
        snapInternal()
        return buildPose(values)
    }

    /** Alias for [teleport]. */
    @Synchronized
    fun snapTo(pose: SpatialPose): SpatialPose = teleport(pose)

    /**
     * Advances the springs by [deltaSeconds] and returns the new current pose.
     * When [nextTarget] is supplied it is applied first via [setTarget].
     * In reduced-motion mode this snaps instantly to the target.
     */
    @Synchronized
    fun step(deltaSeconds: Float, nextTarget: SpatialPose? = null): SpatialPose {
        if (nextTarget != null) {
            setTarget(nextTarget)
        }
        if (reducedMotion) {
            snapInternal()
            return buildPose(values)
        }
        if (!(deltaSeconds > 0f) || deltaSeconds.isInfinite()) {
            return buildPose(values)
        }
        for (i in 0 until AXIS_COUNT) {
            val sample = solveCriticallyDamped(
                current = values[i],
                velocity = velocities[i],
                target = targets[i],
                omega = omegaRadPerSec,
                deltaSeconds = deltaSeconds,
            )
            var newValue = sample.value
            var newVelocity = sample.velocity
            val epsilon = epsilonFor(i)
            val velocityEpsilon = omegaRadPerSec * epsilon
            if (abs(newValue - targets[i]) <= epsilon &&
                abs(newVelocity) <= velocityEpsilon
            ) {
                newValue = targets[i]
                newVelocity = 0f
            }
            values[i] = newValue
            velocities[i] = newVelocity
        }
        return buildPose(values)
    }

    /**
     * Convenience helper for frame-locked hosts: steps by `1 / refreshHz`
     * seconds (e.g. 72, 90, or 120 Hz).
     */
    @Synchronized
    fun stepForRefreshRate(
        refreshHz: Int,
        nextTarget: SpatialPose? = null,
    ): SpatialPose = step(1f / refreshHz.coerceAtLeast(1), nextTarget)

    private fun snapInternal() {
        for (i in 0 until AXIS_COUNT) {
            values[i] = targets[i]
            velocities[i] = 0f
        }
    }

    private fun snapChannelsWithinEpsilon() {
        for (i in 0 until AXIS_COUNT) {
            val epsilon = epsilonFor(i)
            val velocityEpsilon = omegaRadPerSec * epsilon
            if (abs(values[i] - targets[i]) <= epsilon &&
                abs(velocities[i]) <= velocityEpsilon
            ) {
                values[i] = targets[i]
                velocities[i] = 0f
            }
        }
    }

    private fun epsilonFor(index: Int): Float = when (index) {
        AXIS_SCALE -> scaleEpsilon
        AXIS_YAW_DEG, AXIS_PITCH_DEG, AXIS_CURVE_DEG -> angleEpsilonDeg
        else -> positionEpsilonMeters
    }

    private fun writePose(pose: SpatialPose, destination: FloatArray) {
        destination[AXIS_X] = pose.x
        destination[AXIS_Y] = pose.y
        destination[AXIS_Z] = pose.z
        destination[AXIS_YAW_DEG] = pose.yawDeg
        destination[AXIS_PITCH_DEG] = pose.pitchDeg
        destination[AXIS_SCALE] = pose.scale
        destination[AXIS_WIDTH_METERS] = pose.widthMeters
        destination[AXIS_CURVE_DEG] = pose.curveDeg
    }

    private fun buildPose(source: FloatArray): SpatialPose = SpatialPose(
        x = source[AXIS_X],
        y = source[AXIS_Y],
        z = source[AXIS_Z],
        yawDeg = source[AXIS_YAW_DEG],
        pitchDeg = source[AXIS_PITCH_DEG],
        scale = source[AXIS_SCALE],
        widthMeters = source[AXIS_WIDTH_METERS],
        aspectRatio = aspectRatio,
        curveDeg = source[AXIS_CURVE_DEG],
    )

    companion object {
        const val DEFAULT_OMEGA_RAD_PER_SEC: Float = 36f
        const val DEFAULT_POSITION_EPSILON_METERS: Float = 0.001f
        const val DEFAULT_ANGLE_EPSILON_DEG: Float = 0.05f
        const val DEFAULT_SCALE_EPSILON: Float = 0.001f

        private const val AXIS_X = 0
        private const val AXIS_Y = 1
        private const val AXIS_Z = 2
        private const val AXIS_YAW_DEG = 3
        private const val AXIS_PITCH_DEG = 4
        private const val AXIS_SCALE = 5
        private const val AXIS_WIDTH_METERS = 6
        private const val AXIS_CURVE_DEG = 7
        private const val AXIS_COUNT = 8

        /**
         * Exact analytical critically-damped step for one scalar channel.
         *
         * The initial velocity is clamped to the critical trajectory so the
         * value never crosses [target]; overshoot is therefore mathematically
         * impossible. With zero initial velocity the step is monotonic and
         * agrees with the unconstrained ODE solution.
         */
        fun solveCriticallyDamped(
            current: Float,
            velocity: Float,
            target: Float,
            omega: Float,
            deltaSeconds: Float,
        ): SpringSample {
            if (!(deltaSeconds > 0f) || !deltaSeconds.isFinite() || omega <= 0f) {
                return SpringSample(current, velocity)
            }
            val offset = current - target
            if (offset == 0f) {
                // Already at target: absorb any outward velocity rather than
                // letting it pull the channel away.
                return SpringSample(target, 0f)
            }
            if (omega * deltaSeconds > 80f) {
                return SpringSample(target, 0f)
            }
            // Critical trajectory: x(t) - T = (A + B t) e^(-ωt), B = v0 + ωA.
            // Clamp B to share A's sign so the channel approaches monotonically.
            val rawB = velocity + omega * offset
            val clampedB = if (offset > 0f) {
                maxOf(rawB, 0f)
            } else {
                minOf(rawB, 0f)
            }
            val effectiveVelocity = clampedB - omega * offset
            val decay = exp(-omega * deltaSeconds)
            val newValue = target + (offset + clampedB * deltaSeconds) * decay
            val newVelocity = (effectiveVelocity - omega * clampedB * deltaSeconds) * decay
            return SpringSample(newValue, newVelocity)
        }
    }
}
