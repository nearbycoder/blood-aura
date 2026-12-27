package com.bloodaura.core.optics

import kotlin.math.floor
import kotlin.math.max
import kotlinx.serialization.Serializable

/**
 * Which optical assembly / panel a warp-mesh query targets.
 *
 * XREAL Aura renders to two independent 1920 × 1200 Sony Micro-OLED panels
 * through the 70° X Prism combiner, one per eye. [index] is handy when
 * uploading the flat meshes into a stereo GPU buffer (`left` = 0, `right` = 1).
 */
enum class WarpEye(val index: Int) {
    LEFT(0),
    RIGHT(1),
}

/**
 * Inputs describing one pre-distortion / lateral-chromatic-aberration warp LUT
 * for the Aura dual-Micro-OLED optics.
 *
 * Geometry anchors:
 *  - per-eye panel: 1920 × 1200 (16:10), 70° diagonal FOV (61.4° H × 40.7° V)
 *  - IPD: 54 .. 74 mm, nominal 63 mm
 *  - eye relief: 12 .. 24 mm, nominal 18 mm
 *
 * Each colour channel uses the radial Brown-Conrady polynomial
 *
 *     r_src = r * (1 + k1 * r² + k2 * r⁴)
 *
 * with `r` measured in normalised panel coordinates around the optical axis
 * `(0.5, 0.5)`. Coefficients are ordered `red < green < blue` by default so the
 * blue channel carries the strongest lateral chromatic displacement, matching
 * the higher dispersion of short wavelengths through the X Prism waveguide.
 *
 * IPD and eye relief apply a per-eye radial scale (positive IPD delta expands
 * the right eye's sampling radius and contracts the left eye's; larger eye
 * relief pulls both eyes' samples inward). Because the scale multiplies an
 * offset from the optical axis, the centre sample stays exactly at `(0.5, 0.5)`
 * for every legal configuration.
 *
 * Use [sanitized] before feeding a draft slider value to the renderer.
 */
@Serializable
data class OpticalWarpConfig(
    /** Inter-pupillary distance in millimetres, clamped to 54 .. 74. */
    val ipdMm: Float = IPD_NOMINAL_MM,

    /** Eye relief in millimetres, clamped to 12 .. 24. */
    val eyeReliefMm: Float = EYE_RELIEF_NOMINAL_MM,

    /** Number of LUT vertices along each axis (N × N grid). */
    val gridResolution: Int = DEFAULT_GRID_RESOLUTION,

    /** Brown-Conrady first-order radial coefficient for red. */
    val k1Red: Float = DEFAULT_K1_RED,

    /** Brown-Conrady first-order radial coefficient for green. */
    val k1Green: Float = DEFAULT_K1_GREEN,

    /** Brown-Conrady first-order radial coefficient for blue. */
    val k1Blue: Float = DEFAULT_K1_BLUE,

    /** Brown-Conrady second-order radial coefficient for red. */
    val k2Red: Float = DEFAULT_K2_RED,

    /** Brown-Conrady second-order radial coefficient for green. */
    val k2Green: Float = DEFAULT_K2_GREEN,

    /** Brown-Conrady second-order radial coefficient for blue. */
    val k2Blue: Float = DEFAULT_K2_BLUE,

    /** Quantisation step used for the IPD cache bucket in millimetres. */
    val ipdBucketStepMm: Float = DEFAULT_BUCKET_STEP_MM,

    /** Quantisation step used for the eye-relief cache bucket in millimetres. */
    val eyeReliefBucketStepMm: Float = DEFAULT_BUCKET_STEP_MM,
) {
    /** Returns a copy with every field finite and clamped to its legal band. */
    fun sanitized(): OpticalWarpConfig = OpticalWarpConfig(
        ipdMm = sanitizeRange(ipdMm, IPD_NOMINAL_MM, IPD_MIN_MM, IPD_MAX_MM),
        eyeReliefMm = sanitizeRange(
            eyeReliefMm,
            EYE_RELIEF_NOMINAL_MM,
            EYE_RELIEF_MIN_MM,
            EYE_RELIEF_MAX_MM,
        ),
        gridResolution = gridResolution.coerceIn(MIN_GRID_RESOLUTION, MAX_GRID_RESOLUTION),
        k1Red = sanitizeCoefficient(k1Red, DEFAULT_K1_RED),
        k1Green = sanitizeCoefficient(k1Green, DEFAULT_K1_GREEN),
        k1Blue = sanitizeCoefficient(k1Blue, DEFAULT_K1_BLUE),
        k2Red = sanitizeCoefficient(k2Red, DEFAULT_K2_RED),
        k2Green = sanitizeCoefficient(k2Green, DEFAULT_K2_GREEN),
        k2Blue = sanitizeCoefficient(k2Blue, DEFAULT_K2_BLUE),
        ipdBucketStepMm = sanitizeBucketStep(ipdBucketStepMm),
        eyeReliefBucketStepMm = sanitizeBucketStep(eyeReliefBucketStepMm),
    )

    companion object {
        const val IPD_MIN_MM: Float = 54f
        const val IPD_MAX_MM: Float = 74f
        const val IPD_NOMINAL_MM: Float = 63f

        const val EYE_RELIEF_MIN_MM: Float = 12f
        const val EYE_RELIEF_MAX_MM: Float = 24f
        const val EYE_RELIEF_NOMINAL_MM: Float = 18f

        const val DEFAULT_GRID_RESOLUTION: Int = 33
        const val MIN_GRID_RESOLUTION: Int = 2
        const val MAX_GRID_RESOLUTION: Int = 129

        /**
         * Per-channel radial coefficients. The green channel is the reference
         * sharpness plane; red is pulled least and blue most at the edge of
         * the 61.4° × 40.7° field of view.
         */
        const val DEFAULT_K1_RED: Float = 0.060f
        const val DEFAULT_K1_GREEN: Float = 0.080f
        const val DEFAULT_K1_BLUE: Float = 0.105f
        const val DEFAULT_K2_RED: Float = 0.010f
        const val DEFAULT_K2_GREEN: Float = 0.015f
        const val DEFAULT_K2_BLUE: Float = 0.022f

        const val MAX_ABS_COEFFICIENT: Float = 1f

        const val DEFAULT_BUCKET_STEP_MM: Float = 0.5f
        const val MIN_BUCKET_STEP_MM: Float = 0.1f
        const val MAX_BUCKET_STEP_MM: Float = 4f

        internal fun sanitizeRange(
            value: Float,
            fallback: Float,
            min: Float,
            max: Float,
        ): Float = if (value.isFinite()) value.coerceIn(min, max) else fallback

        internal fun sanitizeCoefficient(value: Float, fallback: Float): Float =
            if (value.isFinite()) value.coerceIn(-MAX_ABS_COEFFICIENT, MAX_ABS_COEFFICIENT) else fallback

        internal fun sanitizeBucketStep(value: Float): Float = if (value.isFinite()) {
            value.coerceIn(MIN_BUCKET_STEP_MM, MAX_BUCKET_STEP_MM)
        } else {
            DEFAULT_BUCKET_STEP_MM
        }

        /**
         * Quantises [value] onto the nearest [step]-millimetre bucket and
         * clamps the representative bucket value back into `[min, max]`.
         */
        internal fun quantizeBucket(
            value: Float,
            fallback: Float,
            min: Float,
            max: Float,
            step: Float,
        ): Float {
            val clampedValue = sanitizeRange(value, fallback, min, max)
            val safeStep = sanitizeBucketStep(step)
            val bucketIndex = floor(clampedValue / safeStep + 0.5f).toInt()
            return (bucketIndex * safeStep).coerceIn(min, max)
        }
    }
}

/**
 * Immutable snapshots of cache activity for a [OpticalWarpLutCache].
 *
 * [hits] / [misses] count explicit LUT requests through
 * [OpticalWarpLutCache.getOrBuild] (and its aliases), which is the path the
 * IPD slider uses when it re-quantises into buckets. Sampling an already active
 * LUT never touches the cache lock.
 */
@Serializable
data class OpticalWarpStats(
    val hits: Long = 0L,
    val misses: Long = 0L,
    val evictions: Long = 0L,
    val builds: Long = 0L,
    val entries: Int = 0,
    val capacity: Int = 0,
    val lastKeyIpdMmBucket: Float = 0f,
    val lastKeyEyeReliefMmBucket: Float = 0f,
    val lastKeyGridResolution: Int = 0,
    val lastBuildNanos: Long = 0L,
) {
    val cacheHits: Long get() = hits
    val cacheMisses: Long get() = misses
    val cacheEvictions: Long get() = evictions
    val cachedEntries: Int get() = entries
    val buildCount: Long get() = builds
    val lookupCount: Long get() = hits + misses
    val hitRate: Float
        get() = if (lookupCount == 0L) 0f else hits.toFloat() / lookupCount.toFloat()
}

/**
 * Precomputed stereo warp LUT for one quantised optical configuration.
 *
 * Each eye has a flat `N × N × 6` [FloatArray] where every grid vertex stores
 * six consecutive values:
 *
 *     [redU, redV, greenU, greenV, blueU, blueV]
 *
 * Grid coordinates are normalised panel UVs in `[0, 1]`, with `(0, 0)` at the
 * top-left of the 1920 × 1200 panel and `(0.5, 0.5)` at the optical axis.
 * Meshes are fully clamped to `[0, 1]`, so a bilinear tap can never sample
 * outside the panel or produce a non-finite coordinate.
 */
class OpticalWarpLut internal constructor(
    /** Quantised IPD bucket the mesh was built for, in millimetres. */
    val ipdMmBucket: Float,
    /** Quantised eye-relief bucket the mesh was built for, in millimetres. */
    val eyeReliefMmBucket: Float,
    /** Vertices per axis of the square LUT grid. */
    val gridResolution: Int,
    /** Flat interleaved RGB mesh for the left eye (6 floats per vertex). */
    val leftMesh: FloatArray,
    /** Flat interleaved RGB mesh for the right eye (6 floats per vertex). */
    val rightMesh: FloatArray,
    internal val k1Red: Float,
    internal val k1Green: Float,
    internal val k1Blue: Float,
    internal val k2Red: Float,
    internal val k2Green: Float,
    internal val k2Blue: Float,
) {
    /** Vertices in one eye's square mesh. */
    val vertexCount: Int get() = gridResolution * gridResolution

    /** Float count of one eye's flat mesh (`vertexCount * 6`). */
    val floatsPerEye: Int get() = vertexCount * 6

    /** Returns the flat mesh for [eye] without copying. */
    fun meshFor(eye: WarpEye): FloatArray = if (eye == WarpEye.LEFT) leftMesh else rightMesh

    /**
     * Bilinearly samples the precomputed RGB warp at panel UV ([u], [v]).
     *
     * Writes six floats into [out6Floats]:
     * `[redU, redV, greenU, greenV, blueU, blueV]`.
     * Does not allocate; returns [out6Floats] for convenient call chaining.
     */
    fun sampleRgbUv(
        eye: WarpEye,
        u: Float,
        v: Float,
        out6Floats: FloatArray = FloatArray(6),
    ): FloatArray = OpticalWarpSampler.sampleMesh(meshFor(eye), gridResolution, u, v, out6Floats)

    internal fun matchesCoefficients(
        k1Red: Float,
        k1Green: Float,
        k1Blue: Float,
        k2Red: Float,
        k2Green: Float,
        k2Blue: Float,
    ): Boolean = this.k1Red == k1Red &&
        this.k1Green == k1Green &&
        this.k1Blue == k1Blue &&
        this.k2Red == k2Red &&
        this.k2Green == k2Green &&
        this.k2Blue == k2Blue
}

/**
 * Allocation-free bilinear sampler shared by the cache and individual LUTs.
 */
internal object OpticalWarpSampler {

    fun sampleMesh(
        mesh: FloatArray,
        gridResolution: Int,
        u: Float,
        v: Float,
        out6Floats: FloatArray,
    ): FloatArray {
        if (out6Floats.size < 6) {
            throw IllegalArgumentException(
                "out6Floats must hold at least 6 floats, was ${out6Floats.size}",
            )
        }

        val cu = clampUnit(u)
        val cv = clampUnit(v)
        val last = (gridResolution - 1).coerceAtLeast(1)
        val gx = cu * last
        val gy = cv * last

        val x0 = gx.toInt().coerceIn(0, last)
        val y0 = gy.toInt().coerceIn(0, last)
        val x1 = if (x0 < last) x0 + 1 else last
        val y1 = if (y0 < last) y0 + 1 else last

        val fx = gx - x0
        val fy = gy - y0
        val oneMinusFx = 1f - fx
        val oneMinusFy = 1f - fy
        val w00 = oneMinusFx * oneMinusFy
        val w10 = fx * oneMinusFy
        val w01 = oneMinusFx * fy
        val w11 = fx * fy

        val row0 = y0 * gridResolution * 6
        val row1 = y1 * gridResolution * 6
        val i00 = row0 + x0 * 6
        val i10 = row0 + x1 * 6
        val i01 = row1 + x0 * 6
        val i11 = row1 + x1 * 6

        out6Floats[0] = clamp01(
            mesh[i00] * w00 + mesh[i10] * w10 + mesh[i01] * w01 + mesh[i11] * w11,
        )
        out6Floats[1] = clamp01(
            mesh[i00 + 1] * w00 + mesh[i10 + 1] * w10 + mesh[i01 + 1] * w01 + mesh[i11 + 1] * w11,
        )
        out6Floats[2] = clamp01(
            mesh[i00 + 2] * w00 + mesh[i10 + 2] * w10 + mesh[i01 + 2] * w01 + mesh[i11 + 2] * w11,
        )
        out6Floats[3] = clamp01(
            mesh[i00 + 3] * w00 + mesh[i10 + 3] * w10 + mesh[i01 + 3] * w01 + mesh[i11 + 3] * w11,
        )
        out6Floats[4] = clamp01(
            mesh[i00 + 4] * w00 + mesh[i10 + 4] * w10 + mesh[i01 + 4] * w01 + mesh[i11 + 4] * w11,
        )
        out6Floats[5] = clamp01(
            mesh[i00 + 5] * w00 + mesh[i10 + 5] * w10 + mesh[i01 + 5] * w01 + mesh[i11 + 5] * w11,
        )
        return out6Floats
    }

    private fun clampUnit(value: Float): Float {
        if (value.isNaN()) return 0.5f
        return when {
            value < 0f -> 0f
            value > 1f -> 1f
            else -> value
        }
    }

    private fun clamp01(value: Float): Float {
        if (!value.isFinite()) return 0.5f
        return when {
            value < 0f -> 0f
            value > 1f -> 1f
            else -> value
        }
    }
}

/**
 * LRU cache of precomputed optical warp LUTs for XREAL Aura's dual
 * 1920 × 1200 Micro-OLED panels.
 *
 * Generating a warp mesh is pure arithmetic (Brown-Conrady radial distortion
 * plus per-channel chromatic coefficients and IPD/eye-relief scale) over an
 * `N × N × 6` float grid, but re-building it for every pixel or every raw
 * slider sample would stall the render thread. Instead each configuration is
 * quantised into `(ipdMmBucket, eyeReliefMmBucket, gridResolution)` and the
 * resulting [OpticalWarpLut] is kept in an access-ordered LRU map.
 *
 * Hot-path sampling is allocation-free and lock-free:
 *
 * ```
 * cache.sampleRgbUv(eye, u, v, out6Floats)
 * ```
 *
 * reads the most recently prepared LUT through a volatile reference and
 * bilinearly interpolates the six RGB warp coordinates directly into
 * `out6Floats`. Only [getOrBuild] (or the config-aware sample overload on a
 * cache miss) touches the LRU lock.
 */
class OpticalWarpLutCache(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val capacity: Int = max(1, maxEntries)

    private val lock = Any()

    /** Access-order map: iteration starts at the least-recently-used entry. */
    private val lru = LinkedHashMap<BucketKey, OpticalWarpLut>(capacity, 0.75f, true)

    private var hitCount: Long = 0L
    private var missCount: Long = 0L
    private var evictionCount: Long = 0L
    private var buildCount: Long = 0L
    private var lastBuildNanos: Long = 0L
    private var lastKey: BucketKey? = null

    @Volatile
    private var activeLut: OpticalWarpLut? = null

    /**
     * Returns the cached LUT for [config]'s quantised bucket, building and
     * inserting both eye meshes on a miss.
     *
     * The returned [OpticalWarpLut] is immutable and also becomes the active
     * LUT used by the allocation-free `sampleRgbUv(eye, u, v, out)` path.
     */
    fun getOrBuild(config: OpticalWarpConfig): OpticalWarpLut {
        val sanitized = config.sanitized()
        val ipdBucket = OpticalWarpConfig.quantizeBucket(
            value = sanitized.ipdMm,
            fallback = OpticalWarpConfig.IPD_NOMINAL_MM,
            min = OpticalWarpConfig.IPD_MIN_MM,
            max = OpticalWarpConfig.IPD_MAX_MM,
            step = sanitized.ipdBucketStepMm,
        )
        val reliefBucket = OpticalWarpConfig.quantizeBucket(
            value = sanitized.eyeReliefMm,
            fallback = OpticalWarpConfig.EYE_RELIEF_NOMINAL_MM,
            min = OpticalWarpConfig.EYE_RELIEF_MIN_MM,
            max = OpticalWarpConfig.EYE_RELIEF_MAX_MM,
            step = sanitized.eyeReliefBucketStepMm,
        )
        return getOrBuildLocked(
            key = BucketKey(ipdBucket, reliefBucket, sanitized.gridResolution),
            config = sanitized,
        )
    }

    /** Alias for [getOrBuild], useful at render setup boundaries. */
    fun lutFor(config: OpticalWarpConfig): OpticalWarpLut = getOrBuild(config)

    /** Alias for [getOrBuild]. */
    fun prepare(config: OpticalWarpConfig): OpticalWarpLut = getOrBuild(config)

    /** Alias for [getOrBuild]. */
    fun warmUp(config: OpticalWarpConfig): OpticalWarpLut = getOrBuild(config)

    private fun getOrBuildLocked(key: BucketKey, config: OpticalWarpConfig): OpticalWarpLut {
        synchronized(lock) {
            val cached = lru[key]
            if (cached != null && cached.matchesCoefficients(
                    config.k1Red,
                    config.k1Green,
                    config.k1Blue,
                    config.k2Red,
                    config.k2Green,
                    config.k2Blue,
                )
            ) {
                hitCount++
                lastKey = key
                activeLut = cached
                return cached
            }

            if (cached == null && lru.size >= capacity) {
                val iterator = lru.entries.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                    evictionCount++
                }
            }

            missCount++
            val startNanos = System.nanoTime()
            val lut = buildLut(key, config)
            lastBuildNanos = System.nanoTime() - startNanos
            buildCount++
            lru[key] = lut
            lastKey = key
            activeLut = lut
            return lut
        }
    }

    private fun buildLut(key: BucketKey, config: OpticalWarpConfig): OpticalWarpLut {
        val leftMesh = buildEyeMesh(
            eye = WarpEye.LEFT,
            gridResolution = key.gridResolution,
            ipdMmBucket = key.ipdMmBucket,
            eyeReliefMmBucket = key.eyeReliefMmBucket,
            config = config,
        )
        val rightMesh = buildEyeMesh(
            eye = WarpEye.RIGHT,
            gridResolution = key.gridResolution,
            ipdMmBucket = key.ipdMmBucket,
            eyeReliefMmBucket = key.eyeReliefMmBucket,
            config = config,
        )
        return OpticalWarpLut(
            ipdMmBucket = key.ipdMmBucket,
            eyeReliefMmBucket = key.eyeReliefMmBucket,
            gridResolution = key.gridResolution,
            leftMesh = leftMesh,
            rightMesh = rightMesh,
            k1Red = config.k1Red,
            k1Green = config.k1Green,
            k1Blue = config.k1Blue,
            k2Red = config.k2Red,
            k2Green = config.k2Green,
            k2Blue = config.k2Blue,
        )
    }

    /**
     * Allocation-free bilinear sample of the active LUT for [eye] at panel UV
     * ([u], [v]). Writes `[rU, rV, gU, gV, bU, bV]` into [out6Floats].
     *
     * If no LUT has been built yet, the default nominal configuration is
     * warmed once on this call; all subsequent calls take only the volatile
     * read path.
     */
    fun sampleRgbUv(
        eye: WarpEye,
        u: Float,
        v: Float,
        out6Floats: FloatArray = FloatArray(6),
    ): FloatArray {
        val lut = activeLut ?: ensureDefaultLut()
        return lut.sampleRgbUv(eye, u, v, out6Floats)
    }

    /**
     * Convenience overload that samples [config]'s LUT.
     *
     * On a bucket match with the active LUT this stays allocation-free and
     * lock-free; otherwise it falls through to [getOrBuild] (building or
     * promoting the matching cache entry).
     */
    fun sampleRgbUv(
        config: OpticalWarpConfig,
        eye: WarpEye,
        u: Float,
        v: Float,
        out6Floats: FloatArray = FloatArray(6),
    ): FloatArray {
        val ipdBucket = OpticalWarpConfig.quantizeBucket(
            value = config.ipdMm,
            fallback = OpticalWarpConfig.IPD_NOMINAL_MM,
            min = OpticalWarpConfig.IPD_MIN_MM,
            max = OpticalWarpConfig.IPD_MAX_MM,
            step = OpticalWarpConfig.sanitizeBucketStep(config.ipdBucketStepMm),
        )
        val reliefBucket = OpticalWarpConfig.quantizeBucket(
            value = config.eyeReliefMm,
            fallback = OpticalWarpConfig.EYE_RELIEF_NOMINAL_MM,
            min = OpticalWarpConfig.EYE_RELIEF_MIN_MM,
            max = OpticalWarpConfig.EYE_RELIEF_MAX_MM,
            step = OpticalWarpConfig.sanitizeBucketStep(config.eyeReliefBucketStepMm),
        )
        val resolution = config.gridResolution.coerceIn(
            OpticalWarpConfig.MIN_GRID_RESOLUTION,
            OpticalWarpConfig.MAX_GRID_RESOLUTION,
        )
        val k1Red = OpticalWarpConfig.sanitizeCoefficient(config.k1Red, OpticalWarpConfig.DEFAULT_K1_RED)
        val k1Green = OpticalWarpConfig.sanitizeCoefficient(config.k1Green, OpticalWarpConfig.DEFAULT_K1_GREEN)
        val k1Blue = OpticalWarpConfig.sanitizeCoefficient(config.k1Blue, OpticalWarpConfig.DEFAULT_K1_BLUE)
        val k2Red = OpticalWarpConfig.sanitizeCoefficient(config.k2Red, OpticalWarpConfig.DEFAULT_K2_RED)
        val k2Green = OpticalWarpConfig.sanitizeCoefficient(config.k2Green, OpticalWarpConfig.DEFAULT_K2_GREEN)
        val k2Blue = OpticalWarpConfig.sanitizeCoefficient(config.k2Blue, OpticalWarpConfig.DEFAULT_K2_BLUE)

        val active = activeLut
        if (active != null &&
            active.ipdMmBucket == ipdBucket &&
            active.eyeReliefMmBucket == reliefBucket &&
            active.gridResolution == resolution &&
            active.matchesCoefficients(k1Red, k1Green, k1Blue, k2Red, k2Green, k2Blue)
        ) {
            return active.sampleRgbUv(eye, u, v, out6Floats)
        }
        return getOrBuild(config).sampleRgbUv(eye, u, v, out6Floats)
    }

    private fun ensureDefaultLut(): OpticalWarpLut {
        activeLut?.let { return it }
        return getOrBuild(OpticalWarpConfig())
    }

    /** Removes every cached LUT and resets counters and the active pointer. */
    fun clear() {
        synchronized(lock) {
            lru.clear()
            activeLut = null
            hitCount = 0L
            missCount = 0L
            evictionCount = 0L
            buildCount = 0L
            lastBuildNanos = 0L
            lastKey = null
        }
    }

    /** Snapshot of cache counters and the most recently requested bucket. */
    fun stats(): OpticalWarpStats = synchronized(lock) {
        val key = lastKey
        OpticalWarpStats(
            hits = hitCount,
            misses = missCount,
            evictions = evictionCount,
            builds = buildCount,
            entries = lru.size,
            capacity = capacity,
            lastKeyIpdMmBucket = key?.ipdMmBucket ?: 0f,
            lastKeyEyeReliefMmBucket = key?.eyeReliefMmBucket ?: 0f,
            lastKeyGridResolution = key?.gridResolution ?: 0,
            lastBuildNanos = lastBuildNanos,
        )
    }

    /** Alias for [stats]. */
    fun getStats(): OpticalWarpStats = stats()

    /** Current number of resident LUTs. */
    fun entryCount(): Int = synchronized(lock) { lru.size }

    private data class BucketKey(
        val ipdMmBucket: Float,
        val eyeReliefMmBucket: Float,
        val gridResolution: Int,
    )

    private fun buildEyeMesh(
        eye: WarpEye,
        gridResolution: Int,
        ipdMmBucket: Float,
        eyeReliefMmBucket: Float,
        config: OpticalWarpConfig,
    ): FloatArray {
        val mesh = FloatArray(gridResolution * gridResolution * 6)
        val last = (gridResolution - 1).toFloat()
        val eyeSign = if (eye == WarpEye.LEFT) -1f else 1f
        val ipdDeltaMm = ipdMmBucket - OpticalWarpConfig.IPD_NOMINAL_MM
        val reliefDeltaMm = eyeReliefMmBucket - OpticalWarpConfig.EYE_RELIEF_NOMINAL_MM
        val eyeScale = (
            1f +
                eyeSign * ipdDeltaMm * IPD_SCALE_PER_MM +
                reliefDeltaMm * EYE_RELIEF_SCALE_PER_MM
            ).coerceIn(MIN_EYE_SCALE, MAX_EYE_SCALE)

        var dst = 0
        for (y in 0 until gridResolution) {
            val ny = (y.toFloat() / last) * 2f - 1f
            val nySquared = ny * ny
            for (x in 0 until gridResolution) {
                val nx = (x.toFloat() / last) * 2f - 1f
                val rSquared = nx * nx + nySquared
                val rFourth = rSquared * rSquared

                val redFactor = (1f + config.k1Red * rSquared + config.k2Red * rFourth) * eyeScale
                val greenFactor = (1f + config.k1Green * rSquared + config.k2Green * rFourth) * eyeScale
                val blueFactor = (1f + config.k1Blue * rSquared + config.k2Blue * rFourth) * eyeScale

                mesh[dst++] = warpCoordinate(nx, redFactor)
                mesh[dst++] = warpCoordinate(ny, redFactor)
                mesh[dst++] = warpCoordinate(nx, greenFactor)
                mesh[dst++] = warpCoordinate(ny, greenFactor)
                mesh[dst++] = warpCoordinate(nx, blueFactor)
                mesh[dst++] = warpCoordinate(ny, blueFactor)
            }
        }
        return mesh
    }

    private fun warpCoordinate(normalizedOffset: Float, factor: Float): Float {
        val value = 0.5f + 0.5f * normalizedOffset * factor
        return when {
            value.isNaN() -> 0.5f
            value < 0f -> 0f
            value > 1f -> 1f
            else -> value
        }
    }

    companion object {
        /** Default number of quantised warp LUTs kept resident. */
        const val DEFAULT_MAX_ENTRIES: Int = 16

        /**
         * Per-mm IPD scale delta per eye. A 1 mm IPD change moves each eye's
         * sampling radius by 0.6 %, giving roughly 10 × 0.6 % = 6 % at the
         * extents of the 54..74 mm hardware range while keeping centre fixed.
         */
        const val IPD_SCALE_PER_MM: Float = 0.006f

        /**
         * Per-mm eye-relief scale delta. Moving the eye farther from the X
         * Prism (larger relief) shrinks the effective eye box, so samples are
         * pulled inward by 1.2 % per millimetre.
         */
        const val EYE_RELIEF_SCALE_PER_MM: Float = -0.012f

        /** Safety clamp on the combined IPD + eye-relief radial scale. */
        const val MIN_EYE_SCALE: Float = 0.75f
        const val MAX_EYE_SCALE: Float = 1.25f

        // Offsets into the six-float sampleRgbUv output.
        const val OUT_RED_U: Int = 0
        const val OUT_RED_V: Int = 1
        const val OUT_GREEN_U: Int = 2
        const val OUT_GREEN_V: Int = 3
        const val OUT_BLUE_U: Int = 4
        const val OUT_BLUE_V: Int = 5
    }
}
