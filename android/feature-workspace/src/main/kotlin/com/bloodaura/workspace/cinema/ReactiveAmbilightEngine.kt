package com.bloodaura.workspace.cinema

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Tuning parameters for [ReactiveAmbilightEngine].
 *
 * All values are sanitized in [ReactiveAmbilightEngine]'s constructor so invalid
 * caller input (NaN, negative time constants, impossible crop fractions) can
 * never destabilize the per-frame hot path.
 */
data class AmbilightConfig(
    /** Maximum linear luminance emitted by any zone after additive-optics shaping. */
    val maxLuminance: Float = DEFAULT_MAX_LUMINANCE,
    /** Maximum HSV saturation emitted by any zone; high-chroma video is pulled toward luma. */
    val maxSaturation: Float = DEFAULT_MAX_SATURATION,
    /** Slow exponential time constant (seconds) used while a zone brightens. */
    val attackTimeConstantSec: Float = DEFAULT_ATTACK_TIME_CONSTANT_SEC,
    /** Faster exponential time constant (seconds) used while a zone darkens. */
    val releaseTimeConstantSec: Float = DEFAULT_RELEASE_TIME_CONSTANT_SEC,
    /** Halo attenuation applied per electrochromic dimming step (0..5). */
    val dimmingAttenuationPerLevel: Float = DEFAULT_DIMMING_ATTENUATION_PER_LEVEL,
    /** Per-channel ceiling (0..1) still considered black for bar detection. */
    val blackBarThreshold: Float = DEFAULT_BLACK_BAR_THRESHOLD,
    /** Fraction of a row/column that must be black before it is treated as a bar. */
    val blackBarCoverage: Float = DEFAULT_BLACK_BAR_COVERAGE,
    /** Maximum fraction of each side that may be cropped as letterbox/pillarbox. */
    val maxBarFraction: Float = DEFAULT_MAX_BAR_FRACTION,
) {
    fun sanitized(): AmbilightConfig = copy(
        maxLuminance = sanitizeFloat(maxLuminance, DEFAULT_MAX_LUMINANCE, 0.01f, 1f),
        maxSaturation = sanitizeFloat(maxSaturation, DEFAULT_MAX_SATURATION, 0f, 1f),
        attackTimeConstantSec = sanitizeFloat(attackTimeConstantSec, DEFAULT_ATTACK_TIME_CONSTANT_SEC, 0.001f, 10f),
        releaseTimeConstantSec = sanitizeFloat(releaseTimeConstantSec, DEFAULT_RELEASE_TIME_CONSTANT_SEC, 0.001f, 10f),
        dimmingAttenuationPerLevel = sanitizeFloat(
            dimmingAttenuationPerLevel,
            DEFAULT_DIMMING_ATTENUATION_PER_LEVEL,
            0f,
            0.2f,
        ),
        blackBarThreshold = sanitizeFloat(blackBarThreshold, DEFAULT_BLACK_BAR_THRESHOLD, 0f, 0.25f),
        blackBarCoverage = sanitizeFloat(blackBarCoverage, DEFAULT_BLACK_BAR_COVERAGE, 0.5f, 1f),
        maxBarFraction = sanitizeFloat(maxBarFraction, DEFAULT_MAX_BAR_FRACTION, 0f, 0.49f),
    )

    companion object {
        const val DEFAULT_MAX_LUMINANCE: Float = 0.72f
        const val DEFAULT_MAX_SATURATION: Float = 0.85f
        const val DEFAULT_ATTACK_TIME_CONSTANT_SEC: Float = 0.18f
        const val DEFAULT_RELEASE_TIME_CONSTANT_SEC: Float = 0.08f
        const val DEFAULT_DIMMING_ATTENUATION_PER_LEVEL: Float = 0.10f
        const val DEFAULT_BLACK_BAR_THRESHOLD: Float = 0.05f
        const val DEFAULT_BLACK_BAR_COVERAGE: Float = 0.98f
        const val DEFAULT_MAX_BAR_FRACTION: Float = 0.45f
    }
}

/**
 * 32-zone reactive Ambilight halo engine for the curved XREAL Aura cinema screen.
 *
 * Feed it a downsampled thumbnail ([IntArray] of ARGB pixels) and it emits 32
 * perimeter zone colors laid out as:
 *
 * - zones `0..9`: top edge, left to right (10 zones)
 * - zones `10..19`: bottom edge, left to right (10 zones)
 * - zones `20..25`: left edge, top to bottom (6 zones)
 * - zones `26..31`: right edge, top to bottom (6 zones)
 *
 * Hot-path guarantees:
 * - [sampleFrame] performs zero allocations: all state lives in one preallocated
 *   `FloatArray(96)` and letterbox bounds are primitive fields.
 * - Letterbox/pillarbox black bars are detected per frame from edge-row/column
 *   black coverage, so a 2.39:1 movie in a 16:9 container samples real pixels.
 * - Colors are shaped (luminance + saturation clamp) for additive waveguide
 *   optics before temporal smoothing.
 * - Temporal smoothing is frame-rate independent exponential smoothing with
 *   asymmetric attack (slower, flash-safe) and release (faster) constants.
 * - Halo output is coupled to the electrochromic dimming level `0..5`: brighter
 *   in clear mode, attenuated in blackout to avoid dark-room halation.
 */
class ReactiveAmbilightEngine(
    configuration: AmbilightConfig = AmbilightConfig(),
    private val nowNanos: () -> Long = { System.nanoTime() },
) {
    val config: AmbilightConfig = configuration.sanitized()

    /** Current hardware electrochromic dimming level (0 clear .. 5 blackout). */
    var dimmingLevel: Int = DEFAULT_DIMMING_LEVEL
        set(value) {
            field = value.coerceIn(MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL)
        }

    /** Whether at least one valid frame has been sampled since construction/reset. */
    var hasFrame: Boolean = false
        private set

    /** Detected bar sizes for the most recently sampled frame, in thumbnail pixels. */
    var topBarRows: Int = 0
        private set
    var bottomBarRows: Int = 0
        private set
    var leftBarColumns: Int = 0
        private set
    var rightBarColumns: Int = 0
        private set

    /** Active content bounds (exclusive right/bottom) after bar removal. */
    var contentLeft: Int = 0
        private set
    var contentTop: Int = 0
        private set
    var contentRight: Int = 0
        private set
    var contentBottom: Int = 0
        private set

    val contentWidth: Int get() = contentRight - contentLeft
    val contentHeight: Int get() = contentBottom - contentTop
    val hasLetterboxBars: Boolean get() = topBarRows > 0 || bottomBarRows > 0
    val hasPillarboxBars: Boolean get() = leftBarColumns > 0 || rightBarColumns > 0
    val hasAnyBars: Boolean get() = hasLetterboxBars || hasPillarboxBars

    /** Latest frame timestamp in nanoseconds (0 before the first frame). */
    var lastTimestampNanos: Long = 0L
        private set

    val zoneCount: Int get() = ZONE_COUNT

    /** Dim-level gain currently applied to freshly sampled zone targets. */
    val currentDimmingScale: Float get() = dimmingScaleFor(dimmingLevel)

    /** True when any smoothed zone carries non-black light. */
    val hasSignal: Boolean
        get() {
            for (i in smoothed.indices) {
                if (smoothed[i] > BLACK_EPSILON) return true
            }
            return false
        }

    // One allocation for the entire engine lifetime: 32 zones * RGB.
    private val smoothed = FloatArray(ZONE_COUNT * 3)

    /**
     * Returns the halo intensity multiplier for electrochromic [level] (`0..5`).
     * Level 0 (clear optics) = 1.0; each level attenuates by
     * [AmbilightConfig.dimmingAttenuationPerLevel] (default 0.10), so Level 5
     * blackout runs at 0.5 to prevent halation in a dark room.
     */
    fun dimmingScaleFor(level: Int): Float = dimmingScaleFor(level, config.dimmingAttenuationPerLevel)

    /**
     * Samples one ARGB thumbnail frame, updating all 32 zones in place.
     *
     * @param frame ARGB pixels (row-major, `0xAARRGGBB`) of length >= width*height.
     * @param width thumbnail width in pixels.
     * @param height thumbnail height in pixels.
     * @param dimmingLevel electrochromic dimming level `0..5` (clamped).
     * @param timestampNanos monotonic frame timestamp in nanoseconds.
     * @return true if the resulting smoothed halo has non-black signal.
     */
    fun sampleFrame(
        frame: IntArray,
        width: Int,
        height: Int,
        dimmingLevel: Int,
        timestampNanos: Long = nowNanos(),
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        if (width.toLong() * height.toLong() > frame.size.toLong()) return false

        detectContentBounds(frame, width, height)

        val dimScale = dimmingScaleFor(dimmingLevel)
        val firstFrame = !hasFrame
        var attackAlpha = 1f
        var releaseAlpha = 1f
        if (!firstFrame) {
            val elapsedNanos = timestampNanos - lastTimestampNanos
            if (elapsedNanos > 0L) {
                val dtSeconds = min(elapsedNanos.toDouble() / NANOS_PER_SECOND, MAX_FRAME_DELTA_SECONDS)
                attackAlpha = alphaFor(dtSeconds, config.attackTimeConstantSec)
                releaseAlpha = alphaFor(dtSeconds, config.releaseTimeConstantSec)
            } else {
                attackAlpha = 0f
                releaseAlpha = 0f
            }
        }

        val cw = contentWidth
        val ch = contentHeight
        val bandRows = max(1, ch / 10).coerceAtMost(ch)
        val bandCols = max(1, cw / 16).coerceAtMost(cw)

        val topEnd = contentTop + bandRows
        val bottomStart = contentBottom - bandRows

        // Top edge: 10 zones left -> right.
        for (zone in 0 until TOP_ZONE_COUNT) {
            var x0 = contentLeft + (cw * zone) / TOP_ZONE_COUNT
            var x1 = contentLeft + (cw * (zone + 1)) / TOP_ZONE_COUNT
            if (x0 >= contentRight) x0 = contentRight - 1
            if (x1 <= x0) x1 = min(x0 + 1, contentRight)
            sampleAndProcessZone(
                zone = TOP_ZONE_START + zone,
                frame = frame,
                width = width,
                x0 = x0,
                y0 = contentTop,
                x1 = x1,
                y1 = topEnd,
                dimScale = dimScale,
                attackAlpha = attackAlpha,
                releaseAlpha = releaseAlpha,
                firstFrame = firstFrame,
            )
        }

        // Bottom edge: 10 zones left -> right.
        for (zone in 0 until BOTTOM_ZONE_COUNT) {
            var x0 = contentLeft + (cw * zone) / BOTTOM_ZONE_COUNT
            var x1 = contentLeft + (cw * (zone + 1)) / BOTTOM_ZONE_COUNT
            if (x0 >= contentRight) x0 = contentRight - 1
            if (x1 <= x0) x1 = min(x0 + 1, contentRight)
            sampleAndProcessZone(
                zone = BOTTOM_ZONE_START + zone,
                frame = frame,
                width = width,
                x0 = x0,
                y0 = bottomStart,
                x1 = x1,
                y1 = contentBottom,
                dimScale = dimScale,
                attackAlpha = attackAlpha,
                releaseAlpha = releaseAlpha,
                firstFrame = firstFrame,
            )
        }

        // Side zones sample the vertical interior so corner pixels are not double counted.
        val sideTop: Int
        val sideBottom: Int
        if (contentBottom - bandRows > contentTop + bandRows) {
            sideTop = contentTop + bandRows
            sideBottom = contentBottom - bandRows
        } else {
            sideTop = contentTop
            sideBottom = contentBottom
        }
        val sideSpan = sideBottom - sideTop

        // Left edge: 6 zones top -> bottom.
        val leftBandStart = contentLeft
        val leftBandEnd = min(contentLeft + bandCols, contentRight)
        for (zone in 0 until LEFT_ZONE_COUNT) {
            var y0 = sideTop + (sideSpan * zone) / LEFT_ZONE_COUNT
            var y1 = sideTop + (sideSpan * (zone + 1)) / LEFT_ZONE_COUNT
            if (y0 >= sideBottom) y0 = sideBottom - 1
            if (y1 <= y0) y1 = min(y0 + 1, sideBottom)
            sampleAndProcessZone(
                zone = LEFT_ZONE_START + zone,
                frame = frame,
                width = width,
                x0 = leftBandStart,
                y0 = y0,
                x1 = leftBandEnd,
                y1 = y1,
                dimScale = dimScale,
                attackAlpha = attackAlpha,
                releaseAlpha = releaseAlpha,
                firstFrame = firstFrame,
            )
        }

        // Right edge: 6 zones top -> bottom.
        val rightBandEnd = contentRight
        val rightBandStart = max(contentRight - bandCols, contentLeft)
        for (zone in 0 until RIGHT_ZONE_COUNT) {
            var y0 = sideTop + (sideSpan * zone) / RIGHT_ZONE_COUNT
            var y1 = sideTop + (sideSpan * (zone + 1)) / RIGHT_ZONE_COUNT
            if (y0 >= sideBottom) y0 = sideBottom - 1
            if (y1 <= y0) y1 = min(y0 + 1, sideBottom)
            sampleAndProcessZone(
                zone = RIGHT_ZONE_START + zone,
                frame = frame,
                width = width,
                x0 = rightBandStart,
                y0 = y0,
                x1 = rightBandEnd,
                y1 = y1,
                dimScale = dimScale,
                attackAlpha = attackAlpha,
                releaseAlpha = releaseAlpha,
                firstFrame = firstFrame,
            )
        }

        hasFrame = true
        lastTimestampNanos = timestampNanos
        return hasSignal
    }

    /** Overload that couples to the engine's current [dimmingLevel] property. */
    fun sampleFrame(
        frame: IntArray,
        width: Int,
        height: Int,
        timestampNanos: Long = nowNanos(),
    ): Boolean = sampleFrame(frame, width, height, dimmingLevel, timestampNanos)

    /**
     * Returns the latest smoothed zone color as packed `0xFFRRGGBB` ARGB.
     * @throws IllegalArgumentException if [index] is outside `0..31`.
     */
    fun zoneArgb(index: Int): Int {
        require(index in 0 until ZONE_COUNT) { "zone index $index out of 0..${ZONE_COUNT - 1}" }
        val base = index * 3
        return packArgb(smoothed[base], smoothed[base + 1], smoothed[base + 2])
    }

    /**
     * Writes all 32 smoothed zone colors into [destination] as packed
     * `0xFFRRGGBB` ARGB without allocating. Returns the number of zones written.
     */
    fun writeZonesArgb(destination: IntArray): Int {
        require(destination.size >= ZONE_COUNT) {
            "destination must hold at least $ZONE_COUNT zones, found ${destination.size}"
        }
        for (zone in 0 until ZONE_COUNT) {
            val base = zone * 3
            destination[zone] = packArgb(smoothed[base], smoothed[base + 1], smoothed[base + 2])
        }
        return ZONE_COUNT
    }

    /** Copies one smoothed zone's linear RGB (0..1) into [destination] at [offset]. */
    fun zoneRgb(index: Int, destination: FloatArray, offset: Int = 0) {
        require(index in 0 until ZONE_COUNT) { "zone index $index out of 0..${ZONE_COUNT - 1}" }
        require(offset >= 0 && offset + 3 <= destination.size) {
            "destination too small for RGB at offset $offset"
        }
        val base = index * 3
        destination[offset] = smoothed[base]
        destination[offset + 1] = smoothed[base + 1]
        destination[offset + 2] = smoothed[base + 2]
    }

    /** Linear luminance of a smoothed zone (0..1). */
    fun zoneLuminance(index: Int): Float {
        require(index in 0 until ZONE_COUNT) { "zone index $index out of 0..${ZONE_COUNT - 1}" }
        val base = index * 3
        return lumaOf(smoothed[base], smoothed[base + 1], smoothed[base + 2])
    }

    /** HSV saturation of a smoothed zone (0..1). */
    fun zoneSaturation(index: Int): Float {
        require(index in 0 until ZONE_COUNT) { "zone index $index out of 0..${ZONE_COUNT - 1}" }
        val base = index * 3
        val r = smoothed[base]
        val g = smoothed[base + 1]
        val b = smoothed[base + 2]
        val highest = max(r, max(g, b))
        if (highest <= 1e-6f) return 0f
        val lowest = min(r, min(g, b))
        return (highest - lowest) / highest
    }

    /**
     * Clears temporal history and bar bounds. Preserves [dimmingLevel] and config.
     * The next valid frame snaps directly to its target without fading.
     */
    fun reset() {
        smoothed.fill(0f)
        hasFrame = false
        lastTimestampNanos = 0L
        topBarRows = 0
        bottomBarRows = 0
        leftBarColumns = 0
        rightBarColumns = 0
        contentLeft = 0
        contentTop = 0
        contentRight = 0
        contentBottom = 0
    }

    // ── Exact zero-allocation frame pipeline ─────────────────────────────────

    private fun sampleAndProcessZone(
        zone: Int,
        frame: IntArray,
        width: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        dimScale: Float,
        attackAlpha: Float,
        releaseAlpha: Float,
        firstFrame: Boolean,
    ) {
        var sumR = 0
        var sumG = 0
        var sumB = 0
        var count = 0
        if (x1 > x0 && y1 > y0) {
            var y = y0
            while (y < y1) {
                val rowOffset = y * width
                var idx = rowOffset + x0
                val end = rowOffset + x1
                while (idx < end) {
                    val argb = frame[idx]
                    sumR += (argb shr 16) and 0xFF
                    sumG += (argb shr 8) and 0xFF
                    sumB += argb and 0xFF
                    idx++
                    count++
                }
                y++
            }
        }

        if (count <= 0) {
            // Extremely defensive: no pixels in zone means black target.
            updateZone(zone, 0f, 0f, 0f, attackAlpha, releaseAlpha, firstFrame)
            return
        }

        val inverseScale = 1f / (count * 255f)
        var r = sumR * inverseScale
        var g = sumG * inverseScale
        var b = sumB * inverseScale

        // 1) Luminance clamp: scale channels down to the additive-optics ceiling.
        val maxLuma = config.maxLuminance
        var luma = lumaOf(r, g, b)
        if (luma > maxLuma && luma > 1e-6f) {
            val k = maxLuma / luma
            r *= k
            g *= k
            b *= k
            luma = maxLuma
        }

        // 2) Saturation clamp: preserve luma while limiting HSV saturation.
        val maxSat = config.maxSaturation
        val highest = max(r, max(g, b))
        if (highest > 1e-6f) {
            val lowest = min(r, min(g, b))
            val span = highest - lowest
            if (span > 1e-6f) {
                val saturation = span / highest
                if (saturation > maxSat) {
                    val denominator = span - maxSat * (highest - luma)
                    if (denominator > 1e-6f) {
                        val k = (maxSat * luma / denominator).coerceIn(0f, 1f)
                        r = luma + (r - luma) * k
                        g = luma + (g - luma) * k
                        b = luma + (b - luma) * k
                    } else {
                        r = luma
                        g = luma
                        b = luma
                    }
                }
            }
        }

        // 3) Couple to electrochromic dimming, then clamp to legal linear range.
        val targetR = (r * dimScale).coerceIn(0f, 1f)
        val targetG = (g * dimScale).coerceIn(0f, 1f)
        val targetB = (b * dimScale).coerceIn(0f, 1f)
        updateZone(zone, targetR, targetG, targetB, attackAlpha, releaseAlpha, firstFrame)
    }

    private fun updateZone(
        zone: Int,
        targetR: Float,
        targetG: Float,
        targetB: Float,
        attackAlpha: Float,
        releaseAlpha: Float,
        firstFrame: Boolean,
    ) {
        val base = zone * 3
        if (firstFrame) {
            smoothed[base] = targetR
            smoothed[base + 1] = targetG
            smoothed[base + 2] = targetB
            return
        }
        val currentR = smoothed[base]
        val currentG = smoothed[base + 1]
        val currentB = smoothed[base + 2]
        val currentLuma = lumaOf(currentR, currentG, currentB)
        val targetLuma = lumaOf(targetR, targetG, targetB)
        val alpha = if (targetLuma >= currentLuma) attackAlpha else releaseAlpha
        if (alpha <= 0f) return
        val inverse = 1f - alpha
        smoothed[base] = currentR * inverse + targetR * alpha
        smoothed[base + 1] = currentG * inverse + targetG * alpha
        smoothed[base + 2] = currentB * inverse + targetB * alpha
    }

    // ── Letterbox / pillarbox detection (allocation-free) ────────────────────

    private fun detectContentBounds(frame: IntArray, width: Int, height: Int) {
        var left = 0
        var top = 0
        var right = width
        var bottom = height

        val maxBarFraction = config.maxBarFraction
        if (width >= 4 && height >= 4 && maxBarFraction > 0f) {
            val blackCeiling = (config.blackBarThreshold * 255f + 0.5f).toInt().coerceIn(0, 255)
            val coveragePermille = (config.blackBarCoverage * 1000f).toInt().coerceIn(1, 1000)

            val maxVerticalBar = (height * maxBarFraction).toInt().coerceAtMost((height - 1) / 2)
            val maxHorizontalBar = (width * maxBarFraction).toInt().coerceAtMost((width - 1) / 2)

            var t = 0
            while (t < maxVerticalBar && rowIsBar(frame, width, t, blackCeiling, coveragePermille)) {
                t++
            }
            var b = height
            while (height - b < maxVerticalBar && b - 1 > t &&
                rowIsBar(frame, width, b - 1, blackCeiling, coveragePermille)
            ) {
                b--
            }
            top = t
            bottom = b

            var l = 0
            while (l < maxHorizontalBar &&
                columnIsBar(frame, width, l, top, bottom, blackCeiling, coveragePermille)
            ) {
                l++
            }
            var r = width
            while (width - r < maxHorizontalBar && r - 1 > l &&
                columnIsBar(frame, width, r - 1, top, bottom, blackCeiling, coveragePermille)
            ) {
                r--
            }
            left = l
            right = r

            // An all-black frame has no content to crop to; keep full bounds.
            if (!regionHasContent(frame, width, left, top, right, bottom, blackCeiling)) {
                left = 0
                top = 0
                right = width
                bottom = height
            }
        }

        contentLeft = left
        contentTop = top
        contentRight = right
        contentBottom = bottom
        topBarRows = top
        bottomBarRows = height - bottom
        leftBarColumns = left
        rightBarColumns = width - right
    }

    private fun regionHasContent(
        frame: IntArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        blackCeiling: Int,
    ): Boolean {
        var y = top
        while (y < bottom) {
            val rowOffset = y * width
            var x = left
            while (x < right) {
                if (!isBlackPixel(frame[rowOffset + x], blackCeiling)) return true
                x++
            }
            y++
        }
        return false
    }

    private fun rowIsBar(
        frame: IntArray,
        width: Int,
        y: Int,
        blackCeiling: Int,
        coveragePermille: Int,
    ): Boolean {
        val requiredBlack = (width * coveragePermille + 999) / 1000
        val maxNonBlack = width - requiredBlack
        var nonBlack = 0
        val rowOffset = y * width
        var x = 0
        while (x < width) {
            if (!isBlackPixel(frame[rowOffset + x], blackCeiling)) {
                nonBlack++
                if (nonBlack > maxNonBlack) return false
            }
            x++
        }
        return true
    }

    private fun columnIsBar(
        frame: IntArray,
        width: Int,
        x: Int,
        top: Int,
        bottom: Int,
        blackCeiling: Int,
        coveragePermille: Int,
    ): Boolean {
        val height = bottom - top
        if (height <= 0) return false
        val requiredBlack = (height * coveragePermille + 999) / 1000
        val maxNonBlack = height - requiredBlack
        var nonBlack = 0
        var y = top
        while (y < bottom) {
            if (!isBlackPixel(frame[y * width + x], blackCeiling)) {
                nonBlack++
                if (nonBlack > maxNonBlack) return false
            }
            y++
        }
        return true
    }

    private fun isBlackPixel(argb: Int, blackCeiling: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return r <= blackCeiling && g <= blackCeiling && b <= blackCeiling
    }

    companion object {
        const val ZONE_COUNT: Int = 32
        const val TOP_ZONE_COUNT: Int = 10
        const val BOTTOM_ZONE_COUNT: Int = 10
        const val LEFT_ZONE_COUNT: Int = 6
        const val RIGHT_ZONE_COUNT: Int = 6

        const val TOP_ZONE_START: Int = 0
        const val BOTTOM_ZONE_START: Int = TOP_ZONE_START + TOP_ZONE_COUNT
        const val LEFT_ZONE_START: Int = BOTTOM_ZONE_START + BOTTOM_ZONE_COUNT
        const val RIGHT_ZONE_START: Int = LEFT_ZONE_START + LEFT_ZONE_COUNT

        const val MIN_DIMMING_LEVEL: Int = 0
        const val MAX_DIMMING_LEVEL: Int = 5
        const val DEFAULT_DIMMING_LEVEL: Int = MAX_DIMMING_LEVEL

        private const val BLACK_EPSILON: Float = 0.002f
        private const val NANOS_PER_SECOND: Double = 1_000_000_000.0
        private const val MAX_FRAME_DELTA_SECONDS: Double = 1.0

        /**
         * Pure dim-level gain lookup. Level is clamped to `0..5`; attenuation is
         * clamped to `0..0.2`, so the result is always within `0..1`.
         */
        fun dimmingScaleFor(
            level: Int,
            attenuationPerLevel: Float = AmbilightConfig.DEFAULT_DIMMING_ATTENUATION_PER_LEVEL,
        ): Float {
            val safeLevel = level.coerceIn(MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL)
            val safeAttenuation = if (attenuationPerLevel.isFinite()) {
                attenuationPerLevel.coerceIn(0f, 0.2f)
            } else {
                AmbilightConfig.DEFAULT_DIMMING_ATTENUATION_PER_LEVEL
            }
            return (1f - safeAttenuation * safeLevel).coerceIn(0f, 1f)
        }
    }
}

private fun sanitizeFloat(value: Float, fallback: Float, minimum: Float, maximum: Float): Float {
    val safe = if (value.isFinite()) value else fallback
    return safe.coerceIn(minimum, maximum)
}

private fun lumaOf(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

private fun alphaFor(deltaSeconds: Double, timeConstantSeconds: Float): Float {
    if (deltaSeconds <= 0.0) return 0f
    val value = 1.0 - exp(-deltaSeconds / timeConstantSeconds.toDouble())
    return value.coerceIn(0.0, 1.0).toFloat()
}

private fun packArgb(r: Float, g: Float, b: Float): Int {
    val red = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
    val green = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
    val blue = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
}
