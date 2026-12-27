package com.bloodaura.workspace.productivity

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Deterministic 3D tiling algorithms supported by [SpatialTilingWindowManager].
 *
 * Every algorithm works on normalized 2D tile cells `(u, v, w, h)` inside the
 * `[0, 1] × [0, 1]` layout plane. The cells are later projected onto Aura's
 * curved optical cylinder without ever overlapping.
 */
enum class TilingAlgorithm(val label: String) {
    /** Hero master panel plus a vertical stack of remaining windows. */
    MASTER_STACK("Master + Stack"),

    /** Recursive binary space partition alternating vertical / horizontal splits. */
    BSP_BINARY_SPLIT("BSP Binary Split"),

    /** Equal-width vertical columns wrapped along the cylindrical arc. */
    PANORAMIC_COLUMNS("Panoramic Columns"),

    /** Balanced cols × rows matrix that maximizes readable angular size. */
    GRID_AUTO("Auto Grid"),
}

/** Direction used by directional focus and swap operations. */
enum class TilingDirection(val label: String) {
    LEFT("Left"),
    RIGHT("Right"),
    UP("Up"),
    DOWN("Down"),
}

/**
 * Normalized tile rectangle in the `[0, 1] × [0, 1]` tiling plane.
 * `u` grows to the right and `v` grows downward.
 */
data class TileRect(
    val u: Float,
    val v: Float,
    val w: Float,
    val h: Float,
) {
    val left: Float get() = u
    val top: Float get() = v
    val right: Float get() = u + w
    val bottom: Float get() = v + h
    val centerU: Float get() = u + w / 2f
    val centerV: Float get() = v + h / 2f
    val area: Float get() = if (w <= 0f || h <= 0f) 0f else w * h

    /** True when the interiors of both rectangles overlap by more than [tolerance]. */
    fun overlaps(other: TileRect, tolerance: Float = 1e-5f): Boolean {
        val overlapW = min(right, other.right) - kotlin.math.max(left, other.left)
        val overlapH = min(bottom, other.bottom) - kotlin.math.max(top, other.top)
        return overlapW > tolerance && overlapH > tolerance
    }

    companion object {
        fun full(): TileRect = TileRect(0f, 0f, 1f, 1f)
    }
}

/**
 * Parameters of the cylindrical projection used for every tiled panel.
 *
 * The horizontal axis is an angular arc (`horizontalArcDeg`) wrapped around a
 * cylinder of [radiusMeters]. The vertical axis spans [verticalSpanMeters] in
 * physical meters at the cylinder surface, converted to an equivalent vertical
 * angular span. [gapDeg] is the angular breathing gap inserted between cells.
 */
data class TilingProjectionConfig(
    val radiusMeters: Float = DEFAULT_RADIUS_METERS,
    val horizontalArcDeg: Float = DEFAULT_HORIZONTAL_ARC_DEG,
    val verticalSpanMeters: Float = DEFAULT_VERTICAL_SPAN_METERS,
    val gapDeg: Float = DEFAULT_GAP_DEG,
) {
    /** Vertical angular extent subtended by [verticalSpanMeters] at [radiusMeters]. */
    val verticalArcDeg: Float
        get() {
            val r = if (radiusMeters.isNaN() || radiusMeters <= 0f) {
                DEFAULT_RADIUS_METERS
            } else {
                radiusMeters.coerceIn(MIN_RADIUS_METERS, MAX_RADIUS_METERS)
            }
            val span = if (verticalSpanMeters.isNaN() || verticalSpanMeters <= 0f) {
                0f
            } else {
                verticalSpanMeters
            }
            return Math.toDegrees(2.0 * atan((span / (2f * r)).toDouble())).toFloat()
        }

    /** Returns a safe copy clamped to Aura's physical optical envelope. */
    fun sanitized(): TilingProjectionConfig {
        val r = finiteOr(radiusMeters, DEFAULT_RADIUS_METERS)
            .coerceIn(MIN_RADIUS_METERS, MAX_RADIUS_METERS)
        val h = finiteOr(horizontalArcDeg, DEFAULT_HORIZONTAL_ARC_DEG)
            .coerceIn(MIN_HORIZONTAL_ARC_DEG, AuraHardwareProfile.FOV_HORIZONTAL_DEG)
        val maxSpan = AuraHardwareProfile.widthForDegrees(
            AuraHardwareProfile.FOV_VERTICAL_DEG,
            r,
        )
        val v = finiteOr(verticalSpanMeters, DEFAULT_VERTICAL_SPAN_METERS)
            .coerceIn(MIN_VERTICAL_SPAN_METERS, maxSpan)
        val g = finiteOr(gapDeg, DEFAULT_GAP_DEG).coerceIn(0f, MAX_GAP_DEG)
        return TilingProjectionConfig(
            radiusMeters = r,
            horizontalArcDeg = h,
            verticalSpanMeters = v,
            gapDeg = g,
        )
    }

    companion object {
        const val DEFAULT_RADIUS_METERS: Float = 2.1f
        const val DEFAULT_HORIZONTAL_ARC_DEG: Float = 60f
        const val DEFAULT_VERTICAL_SPAN_METERS: Float = 1.5f
        const val DEFAULT_GAP_DEG: Float = 1.2f

        const val MIN_RADIUS_METERS: Float = 1.0f
        const val MAX_RADIUS_METERS: Float = 4.5f
        const val MIN_HORIZONTAL_ARC_DEG: Float = 5f
        const val MIN_VERTICAL_SPAN_METERS: Float = 0.05f
        const val MAX_GAP_DEG: Float = 15f

        private fun finiteOr(value: Float, fallback: Float): Float =
            if (value.isNaN() || value.isInfinite()) fallback else value
    }
}

/**
 * A projected spatial panel on Aura's curved cylinder.
 *
 * The panel sits at `(x, y, z)` and faces the viewer when `yawDeg == azimuthDeg`
 * and `pitchDeg == -elevationDeg`. Angular bounds are half-open intervals in
 * degrees around the viewer; disjoint angular intervals imply zero 3D overlap.
 */
data class TiledPanelPose(
    val windowId: String,
    val rect: TileRect,
    val x: Float,
    val y: Float,
    val z: Float,
    val yawDeg: Float,
    val pitchDeg: Float,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val angularWidthDeg: Float,
    val angularHeightDeg: Float,
    val widthMeters: Float,
    val heightMeters: Float,
    val radiusMeters: Float,
    val curveDeg: Float,
    val isFloating: Boolean = false,
    val isFocused: Boolean = false,
    val isMonocle: Boolean = false,
) {
    /** Alias used by UI layers that refer to a panel's tile. */
    val tile: TileRect get() = rect

    val distanceMeters: Float get() = sqrt(x * x + y * y + z * z)

    /** True when the panel normal points back toward the viewer. */
    val inwardFacing: Boolean
        get() = abs(yawDeg - azimuthDeg) <= 1e-3f && abs(pitchDeg + elevationDeg) <= 1e-3f

    val isInFront: Boolean get() = z > 0.01f

    val angularLeftDeg: Float get() = azimuthDeg - angularWidthDeg / 2f
    val angularRightDeg: Float get() = azimuthDeg + angularWidthDeg / 2f
    val angularBottomDeg: Float get() = elevationDeg - angularHeightDeg / 2f
    val angularTopDeg: Float get() = elevationDeg + angularHeightDeg / 2f

    /** True when the whole panel fits inside Aura's 61.4° × 40.7° FOV. */
    val fitsFov: Boolean
        get() = abs(azimuthDeg) + angularWidthDeg / 2f <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f + 1e-3f &&
            abs(elevationDeg) + angularHeightDeg / 2f <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f + 1e-3f

    /** True when two panels overlap in angular space by more than [toleranceDeg]. */
    fun angularlyOverlaps(other: TiledPanelPose, toleranceDeg: Float = 1e-4f): Boolean {
        val overlapW = min(angularRightDeg, other.angularRightDeg) -
            kotlin.math.max(angularLeftDeg, other.angularLeftDeg)
        val overlapH = min(angularTopDeg, other.angularTopDeg) -
            kotlin.math.max(angularBottomDeg, other.angularBottomDeg)
        return overlapW > toleranceDeg && overlapH > toleranceDeg
    }
}

/** A window tracked by the tiling manager. */
data class TilingWindow(
    val id: String,
    val title: String = id,
    val floating: Boolean = false,
    val floatingRect: TileRect? = null,
)

/**
 * Immutable observable state of [SpatialTilingWindowManager].
 *
 * [layoutPoses] is always the underlying multi-window layout (including the
 * remembered layout while monocle is active). [panelPoses] is what should be
 * rendered now: the full tiled + floating layout, or only the focused IMAX hero
 * when [monocleMaximized] is true.
 */
data class TilingWmState(
    val algorithm: TilingAlgorithm = TilingAlgorithm.MASTER_STACK,
    val windows: List<TilingWindow> = emptyList(),
    val focusedWindowId: String? = null,
    val masterRatio: Float = TilingLayoutEngine.DEFAULT_MASTER_RATIO,
    val monocleMaximized: Boolean = false,
    val projection: TilingProjectionConfig = TilingProjectionConfig(),
    val layoutPoses: List<TiledPanelPose> = emptyList(),
    val panelPoses: List<TiledPanelPose> = emptyList(),
    val bspNodeRatios: Map<String, Float> = emptyMap(),
    val revision: Long = 0L,
    val lastOperation: String? = null,
) {
    val tiledWindows: List<TilingWindow> get() = windows.filter { !it.floating }
    val floatingWindows: List<TilingWindow> get() = windows.filter { it.floating }
    val tiledWindowIds: List<String> get() = tiledWindows.map { it.id }
    val floatingWindowIds: List<String> get() = floatingWindows.map { it.id }
    val masterWindowId: String? get() = tiledWindows.firstOrNull()?.id

    val focusedWindow: TilingWindow? get() = windows.firstOrNull { it.id == focusedWindowId }
    val focusedPanel: TiledPanelPose? get() = panelPoses.firstOrNull { it.windowId == focusedWindowId }

    /** Rendering aliases for UI consumers. */
    val poses: List<TiledPanelPose> get() = panelPoses
    val panels: List<TiledPanelPose> get() = panelPoses
    val focusedId: String? get() = focusedWindowId
    val isMonocleMaximized: Boolean get() = monocleMaximized

    val tiledPoses: List<TiledPanelPose> get() = layoutPoses.filter { !it.isFloating }
    val floatingPoses: List<TiledPanelPose> get() = layoutPoses.filter { it.isFloating }

    fun panelFor(windowId: String): TiledPanelPose? =
        panelPoses.firstOrNull { it.windowId == windowId }

    fun layoutPanelFor(windowId: String): TiledPanelPose? =
        layoutPoses.firstOrNull { it.windowId == windowId }

    fun layoutRects(): Map<String, TileRect> =
        layoutPoses.associate { it.windowId to it.rect }
}

/**
 * Pure deterministic tiling + cylindrical projection math shared by the manager
 * and by previews/tests.
 */
object TilingLayoutEngine {
    const val DEFAULT_MASTER_RATIO: Float = 0.55f
    const val MIN_MASTER_RATIO: Float = 0.35f
    const val MAX_MASTER_RATIO: Float = 0.75f

    const val DEFAULT_BSP_RATIO: Float = 0.5f
    const val MIN_BSP_RATIO: Float = 0.25f
    const val MAX_BSP_RATIO: Float = 0.75f
    const val BSP_ROOT_PATH: String = "root"

    fun clampMasterRatio(value: Float): Float =
        if (value.isNaN()) DEFAULT_MASTER_RATIO else value.coerceIn(MIN_MASTER_RATIO, MAX_MASTER_RATIO)

    fun clampBspRatio(value: Float): Float =
        if (value.isNaN()) DEFAULT_BSP_RATIO else value.coerceIn(MIN_BSP_RATIO, MAX_BSP_RATIO)

    /** Computes normalized, pairwise-disjoint tile rectangles for [count] windows. */
    fun rectsFor(
        algorithm: TilingAlgorithm,
        count: Int,
        masterRatio: Float = DEFAULT_MASTER_RATIO,
        projection: TilingProjectionConfig = TilingProjectionConfig(),
        bspNodeRatios: Map<String, Float> = emptyMap(),
    ): List<TileRect> {
        if (count <= 0) return emptyList()
        val spec = projection.sanitized()
        return when (algorithm) {
            TilingAlgorithm.MASTER_STACK -> masterStackRects(count, clampMasterRatio(masterRatio))
            TilingAlgorithm.BSP_BINARY_SPLIT -> {
                val out = ArrayList<TileRect>(count)
                bspRects(
                    count = count,
                    region = TileRect.full(),
                    depth = 0,
                    path = BSP_ROOT_PATH,
                    ratios = bspNodeRatios,
                    out = out,
                )
                out
            }
            TilingAlgorithm.PANORAMIC_COLUMNS -> panoramicColumnRects(count)
            TilingAlgorithm.GRID_AUTO -> gridRects(count, spec)
        }
    }

    /** Projects a normalized tile rectangle onto Aura's curved cylinder. */
    fun poseFor(
        windowId: String,
        rect: TileRect,
        projection: TilingProjectionConfig = TilingProjectionConfig(),
        isFloating: Boolean = false,
        isFocused: Boolean = false,
        isMonocle: Boolean = false,
    ): TiledPanelPose {
        val spec = projection.sanitized()
        val left = finiteClamp(rect.u, 0f, 1f)
        val top = finiteClamp(rect.v, 0f, 1f)
        val rawRight = if (rect.u.isNaN() || rect.w.isNaN()) left else (rect.u + rect.w).coerceIn(left, 1f)
        val rawBottom = if (rect.v.isNaN() || rect.h.isNaN()) top else (rect.v + rect.h).coerceIn(top, 1f)
        val width = (rawRight - left).coerceAtLeast(0f)
        val height = (rawBottom - top).coerceAtLeast(0f)
        val safeRect = TileRect(left, top, width, height)

        val horizontalArc = spec.horizontalArcDeg
        val verticalArc = spec.verticalArcDeg
        val centerU = left + width / 2f
        val centerV = top + height / 2f

        val azimuthDeg = (centerU - 0.5f) * horizontalArc
        val elevationDeg = (0.5f - centerV) * verticalArc

        val cellWidthDeg = width * horizontalArc
        val cellHeightDeg = height * verticalArc
        val halfGap = spec.gapDeg / 2f
        // Each cell shrinks inside its own boundary, so disjoint cells can never overlap.
        val insetAzimuth = min(halfGap, cellWidthDeg * 0.45f)
        val insetElevation = min(halfGap, cellHeightDeg * 0.45f)
        val angularWidthDeg = (cellWidthDeg - 2f * insetAzimuth).coerceAtLeast(0f)
        val angularHeightDeg = (cellHeightDeg - 2f * insetElevation).coerceAtLeast(0f)

        val azRad = Math.toRadians(azimuthDeg.toDouble())
        val elRad = Math.toRadians(elevationDeg.toDouble())
        val radius = spec.radiusMeters
        // Cylinder of radius R around the vertical axis; elevation is the angle
        // from the viewer at the horizontal cylinder surface distance R.
        val x = (radius * sin(azRad)).toFloat()
        val z = (radius * cos(azRad)).toFloat()
        val y = (radius * tan(elRad)).toFloat()

        val widthMeters = (2.0 * radius * tan(Math.toRadians(angularWidthDeg / 2.0))).toFloat()
        val heightMeters = (2.0 * radius * tan(Math.toRadians(angularHeightDeg / 2.0))).toFloat()
        val curveDeg = (angularWidthDeg * 0.45f).coerceIn(0f, AuraHardwareProfile.MAX_CURVE_DEG)

        return TiledPanelPose(
            windowId = windowId,
            rect = safeRect,
            x = x,
            y = y,
            z = z,
            yawDeg = azimuthDeg,
            pitchDeg = -elevationDeg,
            azimuthDeg = azimuthDeg,
            elevationDeg = elevationDeg,
            angularWidthDeg = angularWidthDeg,
            angularHeightDeg = angularHeightDeg,
            widthMeters = widthMeters,
            heightMeters = heightMeters,
            radiusMeters = radius,
            curveDeg = curveDeg,
            isFloating = isFloating,
            isFocused = isFocused,
            isMonocle = isMonocle,
        )
    }

    private fun finiteClamp(value: Float, low: Float, high: Float): Float =
        if (value.isNaN() || value.isInfinite()) low else value.coerceIn(low, high)

    private fun masterStackRects(count: Int, ratio: Float): List<TileRect> {
        if (count == 1) return listOf(TileRect.full())
        val result = ArrayList<TileRect>(count)
        result.add(TileRect(0f, 0f, ratio, 1f))
        val stackCount = count - 1
        val stackWidth = 1f - ratio
        for (index in 0 until stackCount) {
            val top = index.toFloat() / stackCount.toFloat()
            val bottom = (index + 1).toFloat() / stackCount.toFloat()
            result.add(TileRect(ratio, top, stackWidth, bottom - top))
        }
        return result
    }

    private fun bspRects(
        count: Int,
        region: TileRect,
        depth: Int,
        path: String,
        ratios: Map<String, Float>,
        out: MutableList<TileRect>,
    ) {
        if (count <= 0) return
        if (count == 1) {
            out.add(region)
            return
        }
        val firstCount = count / 2
        val secondCount = count - firstCount
        val rawRatio = ratios[path] ?: if (path == BSP_ROOT_PATH) ratios[""] else null
        val ratio = clampBspRatio(rawRatio ?: DEFAULT_BSP_RATIO)
        val verticalSplit = depth % 2 == 0
        val first: TileRect
        val second: TileRect
        if (verticalSplit) {
            val firstWidth = region.w * ratio
            first = TileRect(region.u, region.v, firstWidth, region.h)
            second = TileRect(region.u + firstWidth, region.v, region.w - firstWidth, region.h)
        } else {
            val firstHeight = region.h * ratio
            first = TileRect(region.u, region.v, region.w, firstHeight)
            second = TileRect(region.u, region.v + firstHeight, region.w, region.h - firstHeight)
        }
        bspRects(firstCount, first, depth + 1, "$path.0", ratios, out)
        bspRects(secondCount, second, depth + 1, "$path.1", ratios, out)
    }

    private fun panoramicColumnRects(count: Int): List<TileRect> {
        val result = ArrayList<TileRect>(count)
        for (index in 0 until count) {
            val left = index.toFloat() / count.toFloat()
            val right = (index + 1).toFloat() / count.toFloat()
            result.add(TileRect(left, 0f, right - left, 1f))
        }
        return result
    }

    private fun gridRects(count: Int, projection: TilingProjectionConfig): List<TileRect> {
        val (cols, rows) = chooseGrid(count, projection)
        val result = ArrayList<TileRect>(count)
        for (index in 0 until count) {
            val row = index / cols
            val col = index % cols
            val left = col.toFloat() / cols.toFloat()
            val right = (col + 1).toFloat() / cols.toFloat()
            val top = row.toFloat() / rows.toFloat()
            val bottom = (row + 1).toFloat() / rows.toFloat()
            result.add(TileRect(left, top, right - left, bottom - top))
        }
        return result
    }

    /**
     * Picks `cols × rows` maximizing the minimum readable angular tile dimension,
     * then tile area, then occupancy, then proximity to Aura's FOV aspect ratio.
     */
    private fun chooseGrid(
        count: Int,
        projection: TilingProjectionConfig,
    ): Pair<Int, Int> {
        val horizontal = projection.horizontalArcDeg.coerceAtLeast(1f)
        val vertical = projection.verticalArcDeg.coerceAtLeast(1f)
        val fovAspect = horizontal / vertical
        var bestCols = 1
        var bestRows = count
        var bestMinDim = -1f
        var bestArea = -1f
        var bestOccupancy = -1f
        var bestAspectError = Float.MAX_VALUE

        for (cols in 1..count) {
            val rows = (count + cols - 1) / cols
            val cellWidth = horizontal / cols.toFloat()
            val cellHeight = vertical / rows.toFloat()
            val minDim = min(cellWidth, cellHeight)
            val area = cellWidth * cellHeight
            val occupancy = count.toFloat() / (cols * rows).toFloat()
            val aspectError = abs((cols.toFloat() / rows.toFloat()) - fovAspect)

            val better = when {
                minDim > bestMinDim + 1e-4f -> true
                minDim < bestMinDim - 1e-4f -> false
                area > bestArea + 1e-4f -> true
                area < bestArea - 1e-4f -> false
                occupancy > bestOccupancy + 1e-4f -> true
                occupancy < bestOccupancy - 1e-4f -> false
                aspectError < bestAspectError - 1e-4f -> true
                else -> false
            }
            if (better) {
                bestCols = cols
                bestRows = rows
                bestMinDim = minDim
                bestArea = area
                bestOccupancy = occupancy
                bestAspectError = aspectError
            }
        }
        return bestCols to bestRows
    }
}

/**
 * i3 / Hyprland-style 3D tiling window manager tailored for XREAL Aura's
 * cylindrical spatial canvas.
 *
 * Supports four deterministic algorithms, directional focus/swap, master ratio
 * control, monocle IMAX maximize (remembering the underlying layout), and
 * floating windows excluded from the tiling tree.
 */
class SpatialTilingWindowManager(
    initialWindows: List<TilingWindow> = emptyList(),
    initialAlgorithm: TilingAlgorithm = TilingAlgorithm.MASTER_STACK,
    initialMasterRatio: Float = TilingLayoutEngine.DEFAULT_MASTER_RATIO,
    projection: TilingProjectionConfig = TilingProjectionConfig(),
    bspNodeRatios: Map<String, Float> = emptyMap(),
) {
    constructor(algorithm: TilingAlgorithm) : this(
        initialWindows = emptyList(),
        initialAlgorithm = algorithm,
    )

    private val lock = Any()
    private val _state: MutableStateFlow<TilingWmState>
    val state: StateFlow<TilingWmState> get() = _state

    init {
        val cleanWindows = sanitizeInitialWindows(initialWindows)
        val spec = projection.sanitized()
        val ratios = sanitizeRatioMap(bspNodeRatios)
        val focus = cleanWindows.firstOrNull()?.id
        _state = MutableStateFlow(
            buildTilingState(
                algorithm = initialAlgorithm,
                windows = cleanWindows,
                focusedWindowId = focus,
                masterRatio = TilingLayoutEngine.clampMasterRatio(initialMasterRatio),
                monocleMaximized = false,
                projection = spec,
                bspNodeRatios = ratios,
                revision = 0L,
                lastOperation = null,
            ),
        )
    }

    /** Inserts a new tiled or floating window. Returns false for blank/duplicate ids. */
    fun insertWindow(
        windowId: String,
        title: String = windowId,
        floating: Boolean = false,
        focus: Boolean = true,
    ): Boolean {
        if (windowId.isBlank()) return false
        synchronized(lock) {
            val current = _state.value
            if (current.windows.any { it.id == windowId }) return false
            val floatingCount = current.windows.count { it.floating }
            val window = TilingWindow(
                id = windowId,
                title = title.ifBlank { windowId },
                floating = floating,
                floatingRect = if (floating) defaultFloatingRect(floatingCount) else null,
            )
            return insertWindowInternal(current, window, focus)
        }
    }

    /** Inserts a pre-built [TilingWindow]. */
    fun insertWindow(window: TilingWindow, focus: Boolean = true): Boolean {
        if (window.id.isBlank()) return false
        synchronized(lock) {
            val current = _state.value
            if (current.windows.any { it.id == window.id }) return false
            val floatingCount = current.windows.count { it.floating }
            val normalized = window.copy(
                title = window.title.ifBlank { window.id },
                floatingRect = when {
                    !window.floating -> null
                    window.floatingRect != null -> window.floatingRect
                    else -> defaultFloatingRect(floatingCount)
                },
            )
            return insertWindowInternal(current, normalized, focus)
        }
    }

    private fun insertWindowInternal(
        current: TilingWmState,
        window: TilingWindow,
        focus: Boolean,
    ): Boolean {
        val windows = current.windows + window
        val newFocus = if (focus || current.focusedWindowId == null) {
            window.id
        } else {
            current.focusedWindowId
        }
        publish(current, windows = windows, focusedWindowId = newFocus, operation = "insertWindow")
        return true
    }

    /** Removes a window, transferring focus to its neighbor when needed. */
    fun removeWindow(windowId: String): Boolean {
        synchronized(lock) {
            val current = _state.value
            val index = current.windows.indexOfFirst { it.id == windowId }
            if (index < 0) return false
            val remaining = current.windows.toMutableList()
            remaining.removeAt(index)
            val newFocus = if (current.focusedWindowId == windowId) {
                if (remaining.isEmpty()) {
                    null
                } else {
                    remaining.getOrNull(index.coerceAtMost(remaining.lastIndex))?.id
                        ?: remaining.last().id
                }
            } else {
                current.focusedWindowId
            }
            publish(
                current,
                windows = remaining,
                focusedWindowId = newFocus,
                monocleMaximized = if (remaining.isEmpty()) false else current.monocleMaximized,
                operation = "removeWindow",
            )
            return true
        }
    }

    /** Moves [windowId] to the front of the tiling order (master slot) and focuses it. */
    fun promoteToMaster(windowId: String): Boolean {
        synchronized(lock) {
            val current = _state.value
            val index = current.windows.indexOfFirst { it.id == windowId }
            if (index < 0) return false
            val promoted = current.windows[index].copy(floating = false, floatingRect = null)
            val updated = current.windows.toMutableList()
            updated.removeAt(index)
            updated.add(0, promoted)
            publish(
                current,
                windows = updated,
                focusedWindowId = windowId,
                operation = "promoteToMaster",
            )
            return true
        }
    }

    /** Explicitly focuses a tracked window. */
    fun focusWindow(windowId: String): Boolean {
        synchronized(lock) {
            val current = _state.value
            if (current.windows.none { it.id == windowId }) return false
            if (current.focusedWindowId == windowId) return true
            publish(current, focusedWindowId = windowId, operation = "focusWindow")
            return true
        }
    }

    /**
     * Swaps the focused tiled window with the nearest tile in [direction].
     * Focus stays on the same window, which now occupies the neighbor's slot.
     */
    fun swapWithDirection(direction: TilingDirection): Boolean {
        synchronized(lock) {
            val current = _state.value
            val focusedId = current.focusedWindowId ?: return false
            val focusedWindow = current.windows.firstOrNull { it.id == focusedId } ?: return false
            if (focusedWindow.floating) return false
            val tiledPoses = current.layoutPoses.filter { !it.isFloating }
            val focusPose = tiledPoses.firstOrNull { it.windowId == focusedId } ?: return false
            val neighbor = findDirectionalNeighbor(focusPose, tiledPoses, direction) ?: return false
            val fromIndex = current.windows.indexOfFirst { it.id == focusedId }
            val toIndex = current.windows.indexOfFirst { it.id == neighbor.windowId }
            if (fromIndex < 0 || toIndex < 0) return false
            val updated = current.windows.toMutableList()
            val tmp = updated[fromIndex]
            updated[fromIndex] = updated[toIndex]
            updated[toIndex] = tmp
            publish(
                current,
                windows = updated,
                focusedWindowId = focusedId,
                operation = "swapWithDirection",
            )
            return true
        }
    }

    /** Moves focus to the nearest panel in [direction]. */
    fun focusDirection(direction: TilingDirection): Boolean {
        synchronized(lock) {
            val current = _state.value
            val focusedId = current.focusedWindowId ?: return false
            val focusPose = current.layoutPoses.firstOrNull { it.windowId == focusedId } ?: return false
            val candidates = if (current.monocleMaximized) {
                current.layoutPoses.filter { !it.isFloating }
            } else {
                current.layoutPoses
            }
            val neighbor = findDirectionalNeighbor(focusPose, candidates, direction) ?: return false
            if (neighbor.windowId == focusedId) return false
            publish(current, focusedWindowId = neighbor.windowId, operation = "focusDirection")
            return true
        }
    }

    /** Adds [delta] to the master ratio and returns the clamped result. */
    fun adjustMasterRatio(delta: Float): Float {
        synchronized(lock) {
            val current = _state.value
            if (delta.isNaN() || delta.isInfinite()) return current.masterRatio
            val updated = TilingLayoutEngine.clampMasterRatio(current.masterRatio + delta)
            if (updated == current.masterRatio) return updated
            publish(current, masterRatio = updated, operation = "adjustMasterRatio")
            return updated
        }
    }

    /**
     * Toggles monocle maximization: the focused tiled window becomes a full
     * IMAX hero while [TilingWmState.layoutPoses] remembers the exact layout.
     * Returns the new monocle state.
     */
    fun toggleMonocleMaximize(): Boolean {
        synchronized(lock) {
            val current = _state.value
            if (current.monocleMaximized) {
                publish(current, monocleMaximized = false, operation = "toggleMonocleMaximize")
                return false
            }
            val focused = current.windows.firstOrNull { it.id == current.focusedWindowId }
            if (focused == null || focused.floating) return false
            publish(current, monocleMaximized = true, operation = "toggleMonocleMaximize")
            return true
        }
    }

    /** Toggles a window between tiled and floating mode. */
    fun toggleFloating(windowId: String): Boolean {
        synchronized(lock) {
            val current = _state.value
            val index = current.windows.indexOfFirst { it.id == windowId }
            if (index < 0) return false
            val window = current.windows[index]
            val floatingCount = current.windows.count { it.floating }
            val updatedWindow = if (window.floating) {
                window.copy(floating = false, floatingRect = null)
            } else {
                window.copy(
                    floating = true,
                    floatingRect = window.floatingRect ?: defaultFloatingRect(floatingCount),
                )
            }
            val updatedWindows = current.windows.toMutableList()
            updatedWindows[index] = updatedWindow
            publish(
                current,
                windows = updatedWindows,
                operation = "toggleFloating",
            )
            return true
        }
    }

    /** Switches the active tiling algorithm, recomputing every panel pose. */
    fun setAlgorithm(algorithm: TilingAlgorithm) {
        synchronized(lock) {
            val current = _state.value
            if (current.algorithm == algorithm) return
            publish(current, algorithm = algorithm, operation = "setAlgorithm")
        }
    }

    /** Replaces the cylindrical projection configuration (sanitized). */
    fun setProjection(config: TilingProjectionConfig) {
        synchronized(lock) {
            val current = _state.value
            val sanitized = config.sanitized()
            if (current.projection == sanitized) return
            publish(current, projection = sanitized, operation = "setProjection")
        }
    }

    /**
     * Sets a per-node BSP split ratio. Paths are `"root"`, `"root.0"`,
     * `"root.1"`, `"root.0.1"`, …; blank paths target the root node.
     */
    fun setBspNodeRatio(path: String, ratio: Float): Float {
        synchronized(lock) {
            val current = _state.value
            val key = if (path.isBlank()) TilingLayoutEngine.BSP_ROOT_PATH else path
            val clamped = TilingLayoutEngine.clampBspRatio(ratio)
            val updated = current.bspNodeRatios.toMutableMap()
            updated[key] = clamped
            publish(current, bspNodeRatios = updated, operation = "setBspNodeRatio")
            return clamped
        }
    }

    private fun publish(
        current: TilingWmState,
        algorithm: TilingAlgorithm = current.algorithm,
        windows: List<TilingWindow> = current.windows,
        focusedWindowId: String? = current.focusedWindowId,
        masterRatio: Float = current.masterRatio,
        monocleMaximized: Boolean = current.monocleMaximized,
        projection: TilingProjectionConfig = current.projection,
        bspNodeRatios: Map<String, Float> = current.bspNodeRatios,
        operation: String?,
    ): TilingWmState {
        val next = buildTilingState(
            algorithm = algorithm,
            windows = windows,
            focusedWindowId = focusedWindowId,
            masterRatio = masterRatio,
            monocleMaximized = monocleMaximized,
            projection = projection,
            bspNodeRatios = bspNodeRatios,
            revision = current.revision + 1L,
            lastOperation = operation,
        )
        _state.value = next
        return next
    }
}

private const val DIRECTION_EPSILON_DEG: Float = 1e-4f

private fun buildTilingState(
    algorithm: TilingAlgorithm,
    windows: List<TilingWindow>,
    focusedWindowId: String?,
    masterRatio: Float,
    monocleMaximized: Boolean,
    projection: TilingProjectionConfig,
    bspNodeRatios: Map<String, Float>,
    revision: Long,
    lastOperation: String?,
): TilingWmState {
    val spec = projection.sanitized()
    val ratio = TilingLayoutEngine.clampMasterRatio(masterRatio)
    val resolvedFocus = if (
        focusedWindowId != null && windows.any { it.id == focusedWindowId }
    ) {
        focusedWindowId
    } else {
        windows.firstOrNull()?.id
    }

    val tiledIds = windows.filter { !it.floating }.map { it.id }
    val rects = TilingLayoutEngine.rectsFor(
        algorithm = algorithm,
        count = tiledIds.size,
        masterRatio = ratio,
        projection = spec,
        bspNodeRatios = bspNodeRatios,
    )
    val rectById = HashMap<String, TileRect>(tiledIds.size)
    for (index in tiledIds.indices) {
        if (index < rects.size) rectById[tiledIds[index]] = rects[index]
    }

    val layoutPoses = ArrayList<TiledPanelPose>(windows.size)
    var floatingOrdinal = 0
    for (window in windows) {
        val focused = window.id == resolvedFocus
        if (window.floating) {
            val rect = window.floatingRect ?: defaultFloatingRect(floatingOrdinal)
            floatingOrdinal += 1
            layoutPoses.add(
                TilingLayoutEngine.poseFor(
                    windowId = window.id,
                    rect = rect,
                    projection = spec,
                    isFloating = true,
                    isFocused = focused,
                ),
            )
        } else {
            val rect = rectById[window.id] ?: continue
            layoutPoses.add(
                TilingLayoutEngine.poseFor(
                    windowId = window.id,
                    rect = rect,
                    projection = spec,
                    isFloating = false,
                    isFocused = focused,
                ),
            )
        }
    }

    val focusedTiled = windows.firstOrNull { it.id == resolvedFocus && !it.floating }
    val effectiveMonocle = monocleMaximized && focusedTiled != null
    val panelPoses = if (monocleMaximized && focusedTiled != null) {
        listOf(
            TilingLayoutEngine.poseFor(
                windowId = focusedTiled.id,
                rect = TileRect.full(),
                projection = spec,
                isFloating = false,
                isFocused = true,
                isMonocle = true,
            ),
        )
    } else {
        layoutPoses
    }

    return TilingWmState(
        algorithm = algorithm,
        windows = windows,
        focusedWindowId = resolvedFocus,
        masterRatio = ratio,
        monocleMaximized = effectiveMonocle,
        projection = spec,
        layoutPoses = layoutPoses,
        panelPoses = panelPoses,
        bspNodeRatios = bspNodeRatios,
        revision = revision,
        lastOperation = lastOperation,
    )
}

private fun findDirectionalNeighbor(
    focus: TiledPanelPose,
    candidates: List<TiledPanelPose>,
    direction: TilingDirection,
): TiledPanelPose? {
    var best: TiledPanelPose? = null
    var bestScore = Float.MAX_VALUE
    for (candidate in candidates) {
        if (candidate.windowId == focus.windowId) continue
        val deltaAzimuth = candidate.azimuthDeg - focus.azimuthDeg
        val deltaElevation = candidate.elevationDeg - focus.elevationDeg
        val valid = when (direction) {
            TilingDirection.LEFT -> -deltaAzimuth > DIRECTION_EPSILON_DEG
            TilingDirection.RIGHT -> deltaAzimuth > DIRECTION_EPSILON_DEG
            TilingDirection.UP -> deltaElevation > DIRECTION_EPSILON_DEG
            TilingDirection.DOWN -> -deltaElevation > DIRECTION_EPSILON_DEG
        }
        if (!valid) continue
        val primary = when (direction) {
            TilingDirection.LEFT -> -deltaAzimuth
            TilingDirection.RIGHT -> deltaAzimuth
            TilingDirection.UP -> deltaElevation
            TilingDirection.DOWN -> -deltaElevation
        }
        val perpendicular = if (
            direction == TilingDirection.LEFT || direction == TilingDirection.RIGHT
        ) {
            abs(deltaElevation)
        } else {
            abs(deltaAzimuth)
        }
        val score = primary + perpendicular * 2f
        if (score < bestScore - 1e-4f) {
            bestScore = score
            best = candidate
        }
    }
    return best
}

private fun defaultFloatingRect(ordinal: Int): TileRect {
    val step = (ordinal % 5).toFloat() * 0.045f
    val width = 0.38f
    val height = 0.5f
    val u = (0.31f + step).coerceAtMost(1f - width - 0.02f)
    val v = (0.2f + step * 0.8f).coerceAtMost(1f - height - 0.02f)
    return TileRect(u, v, width, height)
}

private fun sanitizeInitialWindows(raw: List<TilingWindow>): List<TilingWindow> {
    val seen = HashSet<String>()
    val result = ArrayList<TilingWindow>(raw.size)
    var floatingOrdinal = 0
    for (window in raw) {
        if (window.id.isBlank() || !seen.add(window.id)) continue
        val floating = window.floating
        result.add(
            window.copy(
                title = window.title.ifBlank { window.id },
                floatingRect = when {
                    !floating -> null
                    window.floatingRect != null -> window.floatingRect
                    else -> defaultFloatingRect(floatingOrdinal++)
                },
            ),
        )
        if (floating && window.floatingRect != null) floatingOrdinal += 1
    }
    return result
}

private fun sanitizeRatioMap(raw: Map<String, Float>): Map<String, Float> {
    val result = LinkedHashMap<String, Float>()
    for ((path, ratio) in raw) {
        val key = if (path.isBlank()) TilingLayoutEngine.BSP_ROOT_PATH else path
        result[key] = TilingLayoutEngine.clampBspRatio(ratio)
    }
    return result
}
